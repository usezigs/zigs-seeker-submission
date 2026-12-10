package app.zigs.android

import android.content.ContentResolver
import android.net.Uri
import org.json.JSONObject

internal const val businessReceiptLimit = 64 * 1024
private const val encodedReceiptLimit = 87_384
private val expenseTextControls = Regex("[\\u0000-\\u0008\\u000b-\\u001f\\u007f\\u202a-\\u202e\\u2066-\\u2069]")
private val expenseAmount = Regex("[1-9][0-9]{0,38}")

internal fun expenseText(value: String): String = value.replace(expenseTextControls, "").trim().take(500)

internal enum class BusinessReceiptType(val mime: String, val label: String, val extension: String) {
    Png("image/png", "PNG", "png"), Jpeg("image/jpeg", "JPEG", "jpg"), Pdf("application/pdf", "PDF", "pdf");
}

internal data class BusinessExpenseReceipt(val type: BusinessReceiptType, private val encoded: String) {
    fun bytes(): ByteArray = encoded.unbase64()
    val size get() = bytes().size

    fun wire(): JSONObject = doc("type" to type.mime, "data" to encoded)

    override fun toString(): String = "BusinessExpenseReceipt(${type.label})"

    companion object {
        fun read(data: JSONObject): BusinessExpenseReceipt {
            val type = BusinessReceiptType.entries.firstOrNull { it.mime == data.text("type") } ?: invalidReceipt()
            val encoded = data.text("data")?.takeIf { it.length in 1..encodedReceiptLimit } ?: invalidReceipt()
            val receipt = BusinessExpenseReceipt(type, encoded)
            val decoded = runCatching { receipt.bytes() }.getOrNull() ?: invalidReceipt()
            if (decoded.size !in 1..businessReceiptLimit) invalidReceipt()
            return receipt
        }
    }
}

internal fun readBusinessExpenseReceipt(resolver: ContentResolver, uri: Uri): BusinessExpenseReceipt {
    val type = BusinessReceiptType.entries.firstOrNull { it.mime == resolver.getType(uri) } ?: invalidReceipt()
    val bytes = resolver.openInputStream(uri)?.use { it.readNBytes(businessReceiptLimit + 1) } ?: invalidReceipt()
    if (bytes.size !in 1..businessReceiptLimit) invalidReceipt()
    return BusinessExpenseReceipt(type, bytes.base64())
}

internal fun writeBusinessExpenseReceipt(resolver: ContentResolver, uri: Uri, receipt: BusinessExpenseReceipt) {
    val output = resolver.openOutputStream(uri, "wt") ?: throw WalletFlowError("Android could not open the receipt destination.")
    output.use { it.write(receipt.bytes()) }
}

private fun invalidReceipt(): Nothing = throw WalletFlowError("Choose a PNG, JPEG, or PDF receipt up to 64 KiB.")

internal enum class BusinessExpenseStatus(val wire: String, val label: String) {
    Submitted("submitted", "Awaiting review"), Returned("returned", "Returned for changes"),
    Approved("approved", "Approved"), Rejected("rejected", "Rejected"),
    ReimbursementPending("reimbursement-pending", "Reimbursement pending"), Reimbursed("reimbursed", "Reimbursed");

    val reimbursable get() = this in setOf(Approved, ReimbursementPending, Reimbursed)
    val reviewAction get() = this in setOf(Returned, Approved, Rejected)
}

internal data class BusinessExpenseInput(val description: String = "", val route: BusinessPaymentRoute = BusinessPaymentRoute.ZecShielded,
    val address: String = "", val amount: String = "", val receipt: BusinessExpenseReceipt? = null) {
    fun terms(): BusinessExpenseTerms {
        require(description.length <= 500) { "Use a description of up to 500 characters." }
        val amountAtomic = BusinessBatchEntry(route = route, address = address, amount = amount)
            .encode(BusinessBatchKind.Payout).getString("amountAtomic")
        return BusinessExpenseTerms(expenseText(description), route, address.trim(), amountAtomic, receipt ?: invalidReceipt())
    }
}

internal data class BusinessExpenseTerms(val description: String, val route: BusinessPaymentRoute, val address: String,
    val amount: String, val receipt: BusinessExpenseReceipt) {
    fun encode(): JSONObject = doc("description" to description, "asset" to route.asset.symbol,
        "route" to route.wire, "address" to address, "amountAtomic" to amount, "receipt" to receipt.wire())

    fun matches(claim: BusinessExpense): Boolean = description == claim.description && route == claim.route &&
        address == claim.address && amount == claim.amount
}

internal data class BusinessExpenseEvent(val status: BusinessExpenseStatus, val at: Long, val reason: String?)

internal data class BusinessExpense(
    val id: String, val wallet: String, val operation: String, val author: String, val status: BusinessExpenseStatus,
    val revision: Long, val description: String, val route: BusinessPaymentRoute, val address: String, val amount: String,
    val hasReceipt: Boolean, val history: List<BusinessExpenseEvent>, val reimbursement: String?, val settlement: String?,
) {
    val title get() = description.ifBlank { "Expense claim" }

    fun draft() = BusinessExpenseInput(description, route, address, route.asset.decimal(amount).stripTrailingZeros().toPlainString())

    fun reimbursementId() = batchHash(doc("expenseId" to id, "walletId" to wallet).toString()).take(32)

    fun sameTerms(claim: BusinessExpense): Boolean = id == claim.id && wallet == claim.wallet && author == claim.author &&
        operation == claim.operation && description == claim.description && route == claim.route &&
        address == claim.address && amount == claim.amount

    companion object {
        fun read(data: JSONObject, wallet: String, receiptExpected: Boolean = false): BusinessExpense {
            val id = data.expenseId("id")
            val operation = data.expenseId("operationId")
            val author = data.text("createdBy")?.takeIf(businessKeyPattern::matches) ?: unverifiedExpense()
            val status = data.expenseStatus("status")
            val revision = data.whole("revision")?.takeIf { it > 0 } ?: unverifiedExpense()
            val route = data.expenseRoute()
            val address = data.text("address")?.takeIf(route::accepts) ?: unverifiedExpense()
            val amount = data.text("amountAtomic")?.takeIf(expenseAmount::matches) ?: unverifiedExpense()
            if (data.text("walletId") != wallet || data.has("receipt")) unverifiedExpense()
            val history = data.getJSONArray("history").documents().map { event ->
                val type = event.expenseStatus("action")
                val time = event.whole("at")?.takeIf { it > 0 } ?: unverifiedExpense()
                if (!type.reviewAction && type != BusinessExpenseStatus.Submitted) unverifiedExpense()
                BusinessExpenseEvent(type, time, event.text("reason")?.takeIf(String::isNotBlank)?.take(500))
            }
            val claim = BusinessExpense(id, wallet, operation, author, status, revision, data.text("description").orEmpty().take(500),
                route, address, amount, receiptExpected || data.opt("hasReceipt") == true, history,
                data.text("reimbursementId"), data.text("settlementId"))
            if (claim.reimbursement != null && claim.reimbursement != claim.reimbursementId()) unverifiedExpense()
            if (status in setOf(BusinessExpenseStatus.ReimbursementPending, BusinessExpenseStatus.Reimbursed) && claim.reimbursement == null) {
                unverifiedExpense()
            }
            return claim
        }
    }
}

internal data class BusinessExpenseChange(val business: String, val wallet: String, val id: String, val operation: String,
    val revision: Long, val terms: BusinessExpenseTerms) {
    fun encode(): JSONObject = terms.encode().apply {
        put("businessId", business); put("walletId", wallet); put("id", id)
        put("operationId", operation); put("expectedRevision", revision)
    }

    companion object {
        fun read(data: JSONObject): BusinessExpenseChange {
            val wallet = data.text("walletId")?.takeIf(walletIdPattern::matches) ?: unverifiedExpense()
            val revision = data.whole("expectedRevision")?.takeIf { it >= 0 } ?: unverifiedExpense()
            val route = data.expenseRoute()
            val address = data.text("address")?.takeIf(route::accepts) ?: unverifiedExpense()
            val amount = data.text("amountAtomic")?.takeIf(expenseAmount::matches) ?: unverifiedExpense()
            val terms = BusinessExpenseTerms(data.getString("description"), route, address, amount,
                BusinessExpenseReceipt.read(data.getJSONObject("receipt")))
            return BusinessExpenseChange(data.expenseId("businessId"), wallet, data.expenseId("id"),
                data.expenseId("operationId"), revision, terms)
        }
    }
}

internal data class BusinessExpenseReceiptView(val claim: BusinessExpense, val receipt: BusinessExpenseReceipt)

internal data class BusinessExpensePage(val rows: List<BusinessExpense>, val cursor: String?, val selected: BusinessExpense? = null,
    val attempt: BusinessExpenseChange? = null, val receipt: BusinessExpenseReceiptView? = null) {
    fun withClaim(claim: BusinessExpense): BusinessExpensePage =
        copy(rows = (listOf(claim) + rows).distinctBy { it.id }, selected = claim, receipt = null)
}

private fun JSONObject.expenseId(key: String) = text(key)?.takeIf(businessIdPattern::matches) ?: unverifiedExpense()
private fun JSONObject.expenseRoute(): BusinessPaymentRoute =
    BusinessPaymentRoute.entries.firstOrNull { it.wire == text("route") && it.asset.symbol == text("asset") } ?: unverifiedExpense()
private fun JSONObject.expenseStatus(key: String): BusinessExpenseStatus =
    BusinessExpenseStatus.entries.firstOrNull { it.wire == text(key) } ?: unverifiedExpense()
internal fun unverifiedExpense(): Nothing = throw WalletFlowError("The expense claim could not be verified. Refresh Expenses.")
