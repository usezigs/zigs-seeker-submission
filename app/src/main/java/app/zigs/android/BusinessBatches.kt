package app.zigs.android

import java.math.BigInteger
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal enum class BusinessBatchKind(val wire: String, val label: String, val prepare: BusinessDuty) {
    Payout("payout", "Payout", BusinessDuty.PreparePayout),
    Payroll("payroll", "Private payroll", BusinessDuty.PreparePayroll),
    Template("template", "Reusable batch", BusinessDuty.PreparePayout),
}

internal fun BusinessPaymentRoute.privateBatchRoute() = this == BusinessPaymentRoute.ZecShielded || this == BusinessPaymentRoute.SolPrivate
private val itemId = Regex("[0-9]{1,3}")
private val batchAtomic = Regex("[1-9][0-9]{0,38}")
private val decimalAmount = Regex("(0|[1-9][0-9]*)(\\.[0-9]+)?")
private val batchStatuses = setOf("draft", "reviewed", "template", "approval-pending", "partial", "settled", "reversed")
private val rowStatuses = setOf("draft", "awaiting-wallet-proposal", "approval-pending", "settled", "reversed", "failed-final")

internal data class BusinessBatchEntry(
    val label: String = "", val route: BusinessPaymentRoute = BusinessPaymentRoute.ZecShielded,
    val address: String = "", val amount: String = "", val recipientId: String? = null,
) {
    fun encode(kind: BusinessBatchKind): JSONObject {
        val quantity = amount.trim()
        require(quantity.length <= 50 && decimalAmount.matches(quantity) && quantity.substringAfter('.', "").length <= route.asset.decimals) {
            "Enter a positive amount with up to ${route.asset.decimals} decimal places."
        }
        val atomic = quantity.toBigDecimal().movePointRight(route.asset.decimals).toBigIntegerExact().toString()
        require(batchAtomic.matches(atomic)) { "Enter a positive amount within the supported range." }
        require(route.accepts(address.trim())) { "Check the payment route and full destination." }
        require(kind != BusinessBatchKind.Payroll || route.privateBatchRoute()) { "Payroll requires a private Zcash or Solana destination." }
        require(recipientId == null || businessIdPattern.matches(recipientId)) { "Choose an approved recipient." }
        return doc("label" to label.take(80), "asset" to route.asset.symbol, "route" to route.wire,
            "address" to address.trim(), "amountAtomic" to atomic, "recipientId" to recipientId)
    }
}

internal data class BusinessBatchInput(val label: String = "", val rows: List<BusinessBatchEntry> = listOf(BusinessBatchEntry())) {
    fun encode(kind: BusinessBatchKind): JSONArray {
        require(rows.size in 1..100 && label.length <= 80) { "Use up to 100 rows and a batch label up to 80 characters." }
        val normalized = rows.mapIndexed { index, row ->
            try { row.encode(kind) }
            catch (error: IllegalArgumentException) { throw WalletFlowError("Row ${index + 1}. ${error.message.orEmpty()}") }
        }
        val seen = mutableSetOf<Pair<String, String>>()
        normalized.forEachIndexed { index, row ->
            require(seen.add(row.getString("route") to row.getString("address"))) { "Row ${index + 1} has a duplicate destination." }
        }
        return JSONArray(normalized)
    }
}

internal data class BusinessBatchRow(
    val id: String, val label: String, val route: BusinessPaymentRoute, val address: String, val amount: String,
    val recipientId: String?, val recipientRevision: Long?, val status: String, val attempt: Long,
    val intent: String?, val proposalId: String?, val settlementId: String?, val reversalOf: String?,
    val failureConfirmed: Boolean, val settledAt: Long?,
) {
    val awaitingWallet get() = status in setOf("awaiting-wallet-proposal", "approval-pending")

    fun draft() = BusinessBatchEntry(label, route, address, route.asset.decimal(amount).stripTrailingZeros().toPlainString(), recipientId)

    fun terms(): JSONObject = doc("address" to address, "amountAtomic" to amount, "asset" to route.asset.symbol,
        "id" to id, "recipientId" to recipientId, "recipientRevision" to recipientRevision, "route" to route.wire)

    companion object {
        fun read(row: JSONObject, intentPrefix: String): BusinessBatchRow {
            val id = row.getString("id")
            val route = BusinessPaymentRoute.entries.firstOrNull { it.wire == row.text("route") && it.asset.symbol == row.text("asset") }
                ?: invalidBatch()
            val address = row.getString("address")
            val amount = row.getString("amountAtomic")
            val status = row.getString("status")
            val attempt = row.whole("attempt") ?: invalidBatch()
            val recipient = row.text("recipientId")
            val revision = row.whole("recipientRevision")
            val intent = row.text("intentId")
            if (!itemId.matches(id) || !route.accepts(address) || !batchAtomic.matches(amount) ||
                status !in rowStatuses || attempt < 0 || (recipient != null && !businessIdPattern.matches(recipient)) ||
                (recipient != null && (revision == null || revision < 1)) ||
                (status == "draft" && intent != null) || (status != "draft" && intent != "$intentPrefix:$id:$attempt")) invalidBatch()
            return BusinessBatchRow(id, row.text("label").orEmpty().take(80), route, address, amount, recipient, revision, status,
                attempt, intent, row.text("proposalId"), row.text("settlementId"), row.text("reversalOf"),
                row.opt("failureConfirmed") == true, row.whole("settledAt"))
        }
    }
}

internal data class BusinessBatchReview(val fingerprint: String, val expiry: Long, val actor: String) {
    fun current(now: Long = nowMillis()) = expiry > now
}

internal data class BusinessBatch(
    val business: String, val wallet: String, val id: String, val label: String, val kind: BusinessBatchKind,
    val rows: List<BusinessBatchRow>, val revision: Long, val status: String, val totals: Map<SwapAsset, String>,
    val operationId: String?, val review: BusinessBatchReview?, val submissionId: String?, val retryId: String?,
    val expenseId: String? = null,
) {
    val editable get() = status in setOf("draft", "reviewed", "template")
    val termsEditable get() = editable && expenseId == null
    val queued get() = status in setOf("approval-pending", "partial", "settled", "reversed")
    val hasFailedRows get() = rows.any { it.status == "failed-final" && it.failureConfirmed }

    fun matches(section: BusinessSection) = (kind == BusinessBatchKind.Payroll) == (section == BusinessSection.Payroll)

    companion object {
        fun read(data: JSONObject, scope: String, wallet: String): BusinessBatch {
            val id = data.getString("id")
            val kind = BusinessBatchKind.entries.firstOrNull { it.wire == data.text("kind") } ?: invalidBatch()
            val revision = data.whole("revision")?.takeIf { it > 0 } ?: invalidBatch()
            val status = data.getString("status")
            if (!businessIdPattern.matches(id) || data.text("walletId") != wallet || status !in batchStatuses) invalidBatch()
            val rows = data.getJSONArray("rows").documents().map { BusinessBatchRow.read(it, "$scope:$id") }
            if (rows.size !in 1..100 || rows.distinctBy { it.id }.size != rows.size ||
                (kind == BusinessBatchKind.Payroll && rows.any { !it.route.privateBatchRoute() })) invalidBatch()
            val totals = rows.groupBy { it.route.asset }.mapValues { (_, entries) ->
                entries.fold(BigInteger.ZERO) { sum, row -> sum + row.amount.toBigInteger() }.toString()
            }
            val remoteTotals = data.getJSONObject("totals")
            if (remoteTotals.length() != totals.size || totals.any { (asset, amount) -> remoteTotals.text(asset.symbol) != amount }) invalidBatch()
            val review = if (status == "reviewed") parseReview(data.getJSONObject("review"), kind, wallet, revision, rows) else null
            val expense = data.text("expenseId")
            if (expense != null && (!businessIdPattern.matches(expense) || rows.size != 1 || kind != BusinessBatchKind.Payout ||
                    batchHash(doc("expenseId" to expense, "walletId" to wallet).toString()).take(32) != id)) invalidBatch()
            return BusinessBatch(scope, wallet, id, data.text("label").orEmpty().take(100), kind, rows, revision, status, totals,
                data.text("operationId"), review, data.text("submissionId"), data.text("retryId"), expense)
        }

        private fun parseReview(data: JSONObject, kind: BusinessBatchKind, wallet: String, revision: Long,
            rows: List<BusinessBatchRow>): BusinessBatchReview {
            val terms = data.getJSONObject("terms")
            val plan = terms.whole("planRevision") ?: invalidBatch()
            val policy = terms.whole("policyRevision") ?: invalidBatch()
            val actor = data.text("actor")?.takeIf(businessKeyPattern::matches) ?: invalidBatch()
            val expiry = data.whole("expiresAt")?.takeIf { it > 0 } ?: invalidBatch()
            val received = terms.getJSONArray("rows").documents()
            if (terms.text("kind") != kind.wire || terms.text("walletId") != wallet || terms.whole("revision") != revision ||
                received.size != rows.size || received.indices.any { index ->
                    val planned = rows[index].terms()
                    planned.keys().asSequence().any { key -> wireValue(planned.get(key)) != wireValue(received[index].opt(key)) }
                }) invalidBatch()
            val expected = doc("kind" to kind.wire, "planRevision" to plan, "policyRevision" to policy,
                "revision" to revision, "rows" to JSONArray(rows.map(BusinessBatchRow::terms)), "walletId" to wallet)
            val fingerprint = batchHash(expected.toString())
            if (data.text("fingerprint") != fingerprint) invalidBatch()
            return BusinessBatchReview(fingerprint, expiry, actor)
        }

        private fun wireValue(value: Any?): Any? = if (value is Number) value.toLong() else value
    }
}

internal data class BusinessBatchChange(
    val business: String, val wallet: String, val kind: BusinessBatchKind, val batch: String, val operation: String,
    val revision: Long, val label: String, val rows: String,
) {
    fun encode(): JSONObject = doc("businessId" to business, "walletId" to wallet, "kind" to kind.wire, "id" to batch,
        "operationId" to operation, "expectedRevision" to revision, "label" to label, "rows" to JSONArray(rows))

    companion object {
        fun read(data: JSONObject): BusinessBatchChange {
            val kind = BusinessBatchKind.entries.firstOrNull { it.wire == data.text("kind") } ?: invalidBatch()
            val scope = data.getString("businessId")
            val wallet = data.getString("walletId")
            val id = data.getString("id")
            val operation = data.getString("operationId")
            val revision = data.whole("expectedRevision") ?: invalidBatch()
            require(businessIdPattern.matches(scope) && walletIdPattern.matches(wallet) && businessIdPattern.matches(id) &&
                businessIdPattern.matches(operation) && revision >= 0)
            return BusinessBatchChange(scope, wallet, kind, id, operation, revision, data.getString("label"),
                data.getJSONArray("rows").toString())
        }
    }
}

internal data class BusinessBatchPage(
    val entries: List<BusinessBatch> = emptyList(), val recipients: List<BusinessRecipientRecord> = emptyList(),
    val cursor: String? = null, val selected: BusinessBatch? = null, val attempt: BusinessBatchChange? = null,
    val schedules: BusinessScheduleBook? = null,
)

internal data class BusinessBatchAuthorization(val row: BusinessBatchRow, val proposalId: String)

internal data class BusinessZecDraft(val batch: BusinessBatch, val row: BusinessBatchRow, val proposalId: String) {
    val note get() = "Business payout ${batch.id}/${row.id}"

    fun recipient(): PaymentRecipient {
        require(row.route == BusinessPaymentRoute.ZecShielded) { "Open the shielded Zcash payout." }
        val amount = row.amount.toLongOrNull()?.takeIf { it > 0 } ?: throw WalletFlowError("The Zcash payout amount is unavailable.")
        return PaymentRecipient(RustEngine.call("payeeAddress", row.address), amount)
    }
}

internal fun BusinessBatchRow.privateSolanaProposalId(): String? =
    intent?.takeIf { route == BusinessPaymentRoute.SolPrivate }?.let { batchHash(JSONObject.quote(it)).take(32) }

internal data class BusinessSolanaPayout(val batch: BusinessBatch, val row: BusinessBatchRow, val proposalId: String) {
    init {
        require(batch.queued && batch.rows.any { it.intent == row.intent && it.terms().toString() == row.terms().toString() })
        require(row.privateSolanaProposalId() == proposalId && (row.proposalId == null || row.proposalId == proposalId)) {
            "The Business payout proposal reference could not be verified."
        }
    }

    fun recipient(mode: SolanaSetupMode): String {
        val prefix = if (mode == SolanaSetupMode.PrivateMainnet) "solana-mainnet:" else "solana-devnet:"
        require(mode.isPrivate && row.route.accepts(row.address) && row.address.startsWith(prefix)) {
            "Open the private Solana wallet on this payout’s network."
        }
        return if (mode == SolanaSetupMode.PrivateDevnet) row.address.removePrefix(prefix) else row.address
    }

    fun checkReview(review: JSONObject, mode: SolanaSetupMode) {
        require(review.text("recipient") == recipient(mode) && review.text("amount") == row.amount &&
            review.text("asset") == "SOL" && review.opt("public") == false) { "Review the original Business payout again." }
    }

    fun checkReview(review: PrivateSolanaReview, mode: SolanaSetupMode) {
        require(review.id == proposalId && review.recipient == recipient(mode) && review.amount == SwapAsset.Sol.format(row.amount) &&
            !review.public && review.swap == null) { "The wallet proposal does not match the reviewed Business payout." }
    }
}

internal fun batchHash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).hex()
private fun invalidBatch(): Nothing = throw WalletFlowError("The Business batch could not be verified.")
