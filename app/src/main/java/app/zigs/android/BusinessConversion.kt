package app.zigs.android

import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

private const val purpose = "business-conversion"
private const val conversionDraft = "businessConversionDraft"
private const val conversionAssignment = "businessConversionAssignment"
private const val approvalLifetime = 30 * 60_000L

internal data class BusinessConversionBinding(
    val walletId: String, val businessId: String, val operationId: String, val billingAdmin: String,
) {
    val path get() = "plan-conversions/$operationId"

    fun encode(): JSONObject = doc("billingAdmin" to billingAdmin, "businessId" to businessId,
        "operationId" to operationId, "walletId" to walletId)

    fun hash(): String = MessageDigest.getInstance("SHA-256").digest(encode().toString().encodeToByteArray()).hex()

    companion object {
        fun read(data: JSONObject): BusinessConversionBinding? {
            if (data.length() != 4) return null
            val wallet = data.text("walletId")?.takeIf(walletIdPattern::matches) ?: return null
            val business = data.text("businessId")?.takeIf(businessIdPattern::matches) ?: return null
            val operation = data.text("operationId")?.takeIf(businessIdPattern::matches) ?: return null
            val admin = data.text("billingAdmin")?.takeIf(businessKeyPattern::matches) ?: return null
            return BusinessConversionBinding(wallet, business, operation, admin)
        }
    }
}

internal data class BusinessConversionRequest(val binding: BusinessConversionBinding, val signer: Int, val at: Long) {
    fun current(now: Long = nowMillis()): Boolean = freshConversionRecord(at, now)
}

internal data class BusinessConversionReview(val request: BusinessConversionRequest, val approvalTimes: Map<Int, Long>) {
    fun approvedSeats(now: Long): Set<Int> = approvalTimes.filterValues { freshConversionRecord(it, now) }.keys
}

internal data class BusinessConversionPage(
    val workspaces: List<BusinessSnapshot> = emptyList(),
    val reviews: List<BusinessConversionReview> = emptyList(),
    val draft: BusinessConversionBinding? = null,
    val assignment: BusinessConversionBinding? = null,
    val billingActor: String? = null,
    val notice: String? = null,
)

private fun freshConversionRecord(at: Long, now: Long) = at in (now - approvalLifetime)..(now + 5_000L)

internal fun JSONObject.businessConversionAssignment(): BusinessConversionBinding? =
    optJSONObject(conversionAssignment)?.let(BusinessConversionBinding::read)

internal class BusinessConversion(
    private val wallet: SharedWallet, private val service: BusinessClient, private val profile: BusinessProfile?,
) {
    private val local get() = wallet.local
    private val draft get() = local.optJSONObject(conversionDraft)?.let(BusinessConversionBinding::read)
    private val assignment get() = local.businessConversionAssignment()

    suspend fun open(): BusinessConversionPage {
        val records = currentRecords()
        val now = nowMillis()
        val reviews = records.ids("plan-conversions").filter(businessIdPattern::matches)
            .mapNotNull { request(records, it) }.sortedByDescending { it.at }.map { request ->
                BusinessConversionReview(request, approvals(records, request.binding, now).mapValues { (_, document) ->
                    document.getLong("at")
                })
            }
        val choices = profile?.businesses.orEmpty().mapNotNull { id ->
            try {
                snapshot(id)
            } catch (error: BusinessServiceError) {
                if (error.status in setOf(401, 403, 404) || error.status >= 500) null else throw error
            }
        }
        return BusinessConversionPage(choices, reviews, draft, assignment, profile?.identity?.publicKey)
    }

    suspend fun start(businessId: String): BusinessConversionPage {
        require(assignment == null && wallet.businessWalletCreation?.attached != true) {
            "This wallet already has a Business assignment."
        }
        currentRecords()
        val scope = snapshot(businessId)
        require(scope.member.canManage && scope.active()) { "An admin with active Business Pro must start this conversion." }
        val binding = draft ?: BusinessConversionBinding(wallet.group, scope.id, randomBytes(16).hex(), scope.member.id)
        require(binding.walletId == wallet.group && binding.businessId == scope.id && binding.billingAdmin == scope.member.id) {
            "Continue the saved conversion for its original Business."
        }
        wallet.saveLocal(conversionDraft to binding.encode())
        val result = command(binding, doc("type" to "wallet.reserve", "mode" to "conversion",
            "walletId" to wallet.group, "operationId" to binding.operationId)).getJSONObject("reservation")
        require(result.belongsTo(binding)) { "The Business service returned a different wallet reservation." }
        if (result.text("status") == "attached") return assigned(binding, result)
        require(result.text("status") == "reserved" && (result.whole("expiresAt") ?: 0L) > nowMillis()) {
            "This wallet slot has expired. Review the conversion again."
        }
        val current = currentRecords()
        val existing = request(current, binding.operationId)
        require(if (existing == null) !current.hasDocument(binding.path) else existing.binding == binding) {
            "The conversion request changed. Open the saved request."
        }
        val now = nowMillis()
        if (existing?.current(now) != true) {
            wallet.writeSigned(binding.path, doc("binding" to binding.encode(), "purpose" to purpose, "at" to now))
        }
        sign(binding, now)
        return open().copy(notice = "This device approved the conversion. Ask the other signing devices to review it.")
    }

    suspend fun approve(expected: BusinessConversionRequest): BusinessConversionPage {
        require(assignment == null && wallet.businessWalletCreation?.attached != true) {
            "This wallet already has a Business assignment."
        }
        val records = currentRecords()
        val actual = request(records, expected.binding.operationId)
        val now = nowMillis()
        require(actual == expected && expected.current(now)) { "Review the current conversion request again." }
        if (wallet.index !in approvals(records, expected.binding, now)) sign(expected.binding, now)
        return open().copy(notice = "This device approved the conversion.")
    }

    suspend fun complete(expected: BusinessConversionRequest): BusinessConversionPage {
        val records = currentRecords()
        val binding = expected.binding
        require(binding.walletId == wallet.group && binding.billingAdmin == profile?.identity?.publicKey &&
            binding.businessId in profile.businesses && (draft == null || draft == binding) &&
            (assignment == null || assignment == binding)) { "The billing admin for this request must apply the conversion." }
        val current = request(records, binding.operationId)
        require(current == expected) { "Review the current conversion request again." }
        val snapshot = command(binding, doc("type" to "business.snapshot"))
        val scope = BusinessSnapshot.read(snapshot, binding.businessId, binding.billingAdmin)
        require(scope.member.canManage) { "The billing admin for this request must apply the conversion." }
        val prior = snapshot.getJSONArray("wallets").documents().firstOrNull {
            it.belongsTo(binding) && it.text("status") == "attached"
        }
        if (prior != null) return assigned(binding, prior)
        val now = nowMillis()
        require(expected.current(now)) { "The conversion review has expired. Renew the request before applying it." }
        val signatures = approvals(records, binding, now)
        require(signatures.size >= wallet.rules.approvals) { "Wait for the wallet’s required device approvals." }
        val proofs = signatures.map { (seat, document) -> doc("path" to "${binding.operationId}-$seat", "document" to document) }
        val proof = doc("binding" to binding.encode(), "approvals" to JSONArray(proofs))
        val fields = doc("type" to "wallet.attach", "walletId" to wallet.group, "operationId" to binding.operationId,
            "label" to wallet.walletName, "proof" to proof)
        return assigned(binding, command(binding, fields).getJSONObject("wallet"))
    }

    private suspend fun assigned(binding: BusinessConversionBinding, walletRecord: JSONObject): BusinessConversionPage {
        val plan = walletRecord.optJSONObject("plan")
        require(walletRecord.belongsTo(binding) && walletRecord.text("status") == "attached" &&
            plan?.text("kind") == "business" && plan.text("businessId") == binding.businessId &&
            (plan.whole("revision") ?: 0L) > 0) { "The Business service has yet to confirm this conversion." }
        wallet.saveLocal(conversionAssignment to binding.encode(), conversionDraft to null)
        return open().copy(notice = "Wallet converted to Business.")
    }

    private suspend fun snapshot(id: String): BusinessSnapshot {
        val identity = profile?.takeIf { id in it.businesses }?.identity ?: throw WalletFlowError("Open a saved Business workspace.")
        return BusinessSnapshot.read(service.command(identity, id, doc("type" to "business.snapshot")), id, identity.publicKey)
    }

    private suspend fun command(binding: BusinessConversionBinding, fields: JSONObject): JSONObject {
        val identity = profile?.takeIf { binding.businessId in it.businesses }?.identity
            ?: throw WalletFlowError("Open a saved Business workspace.")
        require(binding.billingAdmin == identity.publicKey && binding.walletId == wallet.group) {
            "The original billing admin must finish this conversion."
        }
        return service.command(identity, binding.businessId, fields)
    }

    private suspend fun currentRecords(): WalletRecords {
        require(wallet.fileSetup == null && wallet.index in wallet.rules.seats &&
            local.has("keyPackage") && wallet.pins.text("${wallet.index}") == local.text("signPk")) {
            "Open the verified wallet on one of its existing signing devices."
        }
        wallet.relay.awaitSnapshot()
        return wallet.records()
    }

    private fun request(records: WalletRecords, id: String): BusinessConversionRequest? {
        val path = "plan-conversions/$id"
        val signed = wallet.rules.seats.firstNotNullOfOrNull { seat -> records.read(path, seat) } ?: return null
        if (signed.length() != 5 || signed.text("purpose") != purpose) return null
        val binding = signed.optJSONObject("binding")?.let(BusinessConversionBinding::read) ?: return null
        if (binding.walletId != wallet.group || binding.operationId != id) return null
        val at = signed.whole("at")?.takeIf { it > 0 } ?: return null
        val by = signed.getInt("by")
        return BusinessConversionRequest(binding, by, at)
    }

    private fun approvals(records: WalletRecords, binding: BusinessConversionBinding, now: Long): Map<Int, JSONObject> {
        val hash = binding.hash()
        return wallet.rules.seats.mapNotNull { seat ->
            val signed = records.read("plan-approvals/${binding.operationId}-$seat", seat) ?: return@mapNotNull null
            val at = signed.whole("at") ?: return@mapNotNull null
            if (signed.length() != 5 || signed.text("purpose") != purpose || signed.text("bindingHash") != hash ||
                !freshConversionRecord(at, now)) null else seat to signed
        }.toMap()
    }

    private suspend fun sign(binding: BusinessConversionBinding, at: Long) {
        wallet.writeSigned("plan-approvals/${binding.operationId}-${wallet.index}",
            doc("at" to at, "bindingHash" to binding.hash(), "purpose" to purpose))
    }

    private fun JSONObject.belongsTo(binding: BusinessConversionBinding): Boolean =
        text("mode") == "conversion" && text("id") == binding.walletId && text("operationId") == binding.operationId &&
            text("actor") == binding.billingAdmin
}
