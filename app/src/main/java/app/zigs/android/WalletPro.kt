package app.zigs.android

import android.os.SystemClock
import org.json.JSONObject

internal const val walletProPrice = "1000000000"
private const val walletProNotice = 7 * 24 * 60 * 60_000L
private const val jsonMaxWhole = 9_007_199_254_740_991L

internal data class WalletProPeriod(val start: Long, val end: Long, val revision: Long, val renews: Boolean)

internal data class WalletProStatus(
    val serverTime: Long, val billingReady: Boolean, val period: WalletProPeriod?,
    private val observedAt: Long = SystemClock.elapsedRealtime(),
    val canAttach: Boolean = false, val atWalletLimit: Boolean = false, val canDetach: Boolean = false,
) {
    fun now(): Long = serverTime + (SystemClock.elapsedRealtime() - observedAt).coerceAtLeast(0)
    fun active(now: Long = now()): Boolean = period?.let { it.end > now } == true
    fun canRenew(now: Long = now()): Boolean =
        period == null || !period.renews || period.end - now <= walletProNotice

    companion object {
        fun read(data: JSONObject): WalletProStatus {
            val time = data.whole("serverTime")?.takeIf { it in 1..jsonMaxWhole } ?: unverifiedPlan()
            require(data.text("priceLamports") == walletProPrice && data.opt("automaticDebits") == false &&
                data.opt("billingReady") is Boolean && data.has("pro")) { "Review the current Pro terms again." }
            val period = if (data.isNull("pro")) null else readPeriod(data.optJSONObject("pro") ?: unverifiedPlan())
            return WalletProStatus(time, data.opt("billingReady") == true, period,
                canAttach = data.optBoolean("canAttach"), atWalletLimit = data.optBoolean("atWalletLimit"),
                canDetach = data.optBoolean("canDetach"))
        }

        private fun readPeriod(data: JSONObject): WalletProPeriod {
            val start = data.whole("periodStart")?.takeIf { it in 1 until jsonMaxWhole } ?: unverifiedPlan()
            val end = data.whole("periodEnd")?.takeIf { it in (start + 1)..jsonMaxWhole } ?: unverifiedPlan()
            val revision = data.whole("revision")?.takeIf { it in 1..jsonMaxWhole } ?: unverifiedPlan()
            val renews = when (data.text("status")) {
                "active" -> true
                "cancelled" -> false
                else -> unverifiedPlan()
            }
            return WalletProPeriod(start, end, revision, renews)
        }
    }
}

internal data class WalletPlanInvoiceTerms(
    val wallet: String, val id: String, val actor: String, val revision: Long,
    val network: BusinessBillingNetwork, val receiver: String, val createdAt: Long, val expiresAt: Long,
    val creation: String? = null,
    val amount: String = if (creation == null) walletProPrice else individualWalletPrice,
) {

    fun record(status: BusinessInvoiceStatus, paidAt: Long?): JSONObject {
        val kind = if (creation == null) "wallet-pro" else "individual"
        val binding = doc("version" to 1, "invoiceId" to id, "kind" to kind, "actor" to actor,
            "amountLamports" to amount, "network" to network.wire, "route" to "zolana-private",
            "receiverHash" to receiverHash(receiver), "createdAt" to createdAt, "expiresAt" to expiresAt,
            "walletId" to wallet, "purpose" to if (creation == null) "wallet-pro-month" else "individual-wallet")
        if (creation != null) binding.put("creationId", creation)
        else binding.put("proRevision", revision).put("periodStart", "on-confirmed-payment")
        return doc("id" to id, "kind" to kind, "status" to status.wire, "amountLamports" to amount,
            "network" to network.wire, "route" to "zolana-private", "receiver" to receiver, "createdAt" to createdAt,
            "expiresAt" to expiresAt, "binding" to binding).apply { paidAt?.let { put("paidAt", it) } }
    }
}

internal data class WalletPlanInvoice(val terms: WalletPlanInvoiceTerms, val status: BusinessInvoiceStatus, val paidAt: Long? = null,
    val receipt: BusinessReceiptStatus? = null) {
    val paid: Boolean get() = status == BusinessInvoiceStatus.Paid
    fun expired(now: Long): Boolean = now >= terms.expiresAt
    fun canPay(now: Long): Boolean = status == BusinessInvoiceStatus.Pending && !expired(now) && receipt == null
    fun canReplace(now: Long): Boolean = !paid && expired(now) &&
        receipt != BusinessReceiptStatus.Pending && receipt != BusinessReceiptStatus.Unknown
    fun store(): JSONObject = terms.record(status, paidAt).apply { receipt?.let { put("receiptCheck", it.name) } }

    companion object {
        fun read(data: JSONObject, wallet: String, actor: String, creation: String? = null,
                 expectedAmount: String = if (creation == null) walletProPrice else individualWalletPrice): WalletPlanInvoice {
            val binding = data.optJSONObject("binding") ?: unverifiedPlan()
            val network = BusinessBillingNetwork.entries.firstOrNull { it.wire == data.text("network") } ?: unverifiedPlan()
            val id = data.text("id")?.takeIf(businessIdPattern::matches) ?: unverifiedPlan()
            val revision = if (creation != null) 0 else binding.whole("proRevision")?.takeIf { it in 0..jsonMaxWhole }
                ?: unverifiedPlan()
            val recipient = Regex("solana-${network.wire}:[a-f0-9]{198}")
            val receiver = data.text("receiver")?.takeIf(recipient::matches) ?: unverifiedPlan()
            val created = data.whole("createdAt")?.takeIf { it in 1..jsonMaxWhole - invoiceDuration } ?: unverifiedPlan()
            val expires = data.whole("expiresAt")?.takeIf { it == created + invoiceDuration } ?: unverifiedPlan()
            val status = BusinessInvoiceStatus.entries.firstOrNull { it.wire == data.text("status") } ?: unverifiedPlan()
            val paidAt = data.whole("paidAt")
            val terms = WalletPlanInvoiceTerms(wallet, id, actor, revision, network, receiver, created, expires, creation, expectedAmount)
            if (!matchesInvoice(data, terms.record(status, paidAt)) ||
                (status == BusinessInvoiceStatus.Paid && (paidAt == null || paidAt !in created..expires)) ||
                (status != BusinessInvoiceStatus.Paid && data.has("paidAt"))) unverifiedPlan()
            return WalletPlanInvoice(terms, status, paidAt)
        }
    }
}

private fun matchesInvoice(actual: JSONObject, expected: JSONObject): Boolean = expected.keys().asSequence().all { name ->
    when (val value = expected.get(name)) {
        is JSONObject -> actual.optJSONObject(name)?.let { matchesInvoice(it, value) } == true
        is Number -> actual.whole(name) == value.toLong()
        else -> actual.opt(name) == value
    }
}

private fun unverifiedPlan(): Nothing = throw WalletFlowError("The service returned different Pro terms. Check the original invoice.")

internal data class WalletProPage(
    val status: WalletProStatus? = null, val invoice: WalletPlanInvoice? = null,
    val available: Boolean = true, val business: Boolean = false, val error: String? = null,
)

internal class WalletPro(private val client: BusinessClient, private val library: WalletLibrary, private val wallet: String) {
    private val actor = library.messagingPlanIdentity()

    suspend fun open(): WalletProPage {
        if (!client.available()) return WalletProPage(available = false)
        val current = try {
            refresh()
        } catch (error: BusinessServiceError) {
            if (error.code == "plan_changed") return WalletProPage(business = true)
            throw error
        }
        val saved = saved()
        return WalletProPage(current, saved?.takeUnless { it.paid })
    }

    suspend fun request(replace: String?, attachOnly: Boolean = false): WalletProPage {
        val status = refresh()
        val previous = saved()
        if (replace != null) require(previous?.terms?.id == replace && previous.canReplace(status.now())) {
            "Check the original invoice before requesting another."
        }
        if (replace == null && previous != null && !previous.paid) return WalletProPage(status, previous)
        if (attachOnly || status.canAttach) {
            command("pro.attach")
            return WalletProPage(refresh())
        }
        require(status.billingReady && status.canRenew()) { "Review the current Pro terms again." }
        val result = command("pro.invoice", doc("expectedPriceLamports" to walletProPrice,
            "expectedRevision" to (status.period?.revision ?: 0), "replaceExpired" to (replace != null)))
        val latest = WalletProStatus.read(result)
        val invoice = readInvoice(result)
        if (invoice.terms.revision != (latest.period?.revision ?: 0L) ||
            invoice.status != BusinessInvoiceStatus.Pending || invoice.terms.createdAt > latest.serverTime ||
            (invoice.terms.id == previous?.terms?.id && invoice.terms != previous.terms)) unverifiedPlan()
        save(invoice)
        return WalletProPage(latest, invoice)
    }

    suspend fun check(expected: String, reference: String): WalletPlanInvoice {
        val original = saved()?.takeIf { it.terms.id == expected && !it.paid } ?: unverifiedPlan()
        val hint = reference.trim()
        require(hint.length in 1..2048) { "Paste the private receipt reference from your sending wallet." }
        val started = original.copy(receipt = BusinessReceiptStatus.Unknown)
        save(started)
        val response = try {
            client.planCommand(actor, doc("type" to "billing.confirm", "invoiceId" to expected, "receiptHint" to hint))
        } catch (error: BusinessServiceError) {
            val receipt = when (error.code) {
                "invalid_receipt", "payment_not_verified", "payment_reused" -> BusinessReceiptStatus.Unverified
                else -> if (error.status == 409 || error.status == 429 || error.status >= 500) BusinessReceiptStatus.Unknown
                    else throw error
            }
            return original.copy(receipt = receipt).also(::save)
        }
        val verified = readInvoice(response, original.terms.amount)
        if (verified.terms != original.terms) unverifiedPlan()
        val receipt = when {
            verified.paid -> BusinessReceiptStatus.Paid
            response.opt("pending") == true -> BusinessReceiptStatus.Pending
            else -> BusinessReceiptStatus.Unknown
        }
        return verified.copy(receipt = receipt).also(::save)
    }

    suspend fun detach(): WalletProPage {
        command("pro.detach")
        return open()
    }

    suspend fun stop(): WalletProStatus = WalletProStatus.read(command("pro.cancel")).also {
        if (it.period?.renews != false) unverifiedPlan()
    }

    suspend fun refresh(): WalletProStatus = WalletProStatus.read(client.walletPro(actor, wallet))

    private suspend fun command(type: String, fields: JSONObject = JSONObject()): JSONObject =
        client.planCommand(actor, fields.put("type", type).put("walletId", wallet))

    private fun readInvoice(response: JSONObject, amount: String = walletProPrice): WalletPlanInvoice =
        WalletPlanInvoice.read(response.optJSONObject("invoice") ?: unverifiedPlan(), wallet, actor.publicKey, expectedAmount = amount)

    private fun saved(): WalletPlanInvoice? = library.walletProInvoice(client.origin, wallet)?.let { row ->
        val receipt = BusinessReceiptStatus.entries.firstOrNull { it.name == row.text("receiptCheck") }
        val amount = row.text("amountLamports")?.takeIf {
            it == walletProPrice || it == "200000000" || it == "500000000"
        } ?: unverifiedPlan()
        WalletPlanInvoice.read(row, wallet, actor.publicKey, expectedAmount = amount).copy(receipt = receipt)
    }

    private fun save(invoice: WalletPlanInvoice) = library.saveWalletPlanInvoice(client.origin, wallet, invoice.store())
}
