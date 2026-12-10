package app.zigs.android

import java.security.MessageDigest
import org.json.JSONObject

internal const val businessProAmount = "1000000000"
internal const val invoiceDuration = 30 * 60_000L

internal enum class BusinessBillingNetwork(val wire: String, val label: String) {
    Mainnet("mainnet", "Solana Mainnet"),
    Devnet("devnet", "Solana Devnet"),
}

internal enum class BusinessInvoiceStatus(val wire: String) {
    Pending("pending"), Paid("paid"), Cancelled("cancelled"),
}

internal enum class BusinessReceiptStatus {
    Pending, Unverified, Unknown, Paid,
}

internal data class BusinessInvoiceTerms(
    val scope: String, val id: String, val actor: String, val network: BusinessBillingNetwork,
    val receiver: String, val createdAt: Long, val expiresAt: Long, val subscriptionRevision: Long,
) {
    fun publicRecord(status: BusinessInvoiceStatus, paidAt: Long?): JSONObject {
        val scopeBinding = doc("version" to 1, "invoiceId" to id, "kind" to "pro", "actor" to actor,
            "amountLamports" to businessProAmount, "network" to network.wire, "route" to "zolana-private",
            "receiverHash" to receiverHash(receiver), "createdAt" to createdAt, "expiresAt" to expiresAt,
            "businessId" to scope, "purpose" to "pro-month", "subscriptionRevision" to subscriptionRevision,
            "periodStart" to "on-confirmed-payment")
        return doc("id" to id, "kind" to "pro", "status" to status.wire, "amountLamports" to businessProAmount,
            "network" to network.wire, "route" to "zolana-private", "receiver" to receiver, "createdAt" to createdAt,
            "expiresAt" to expiresAt, "binding" to scopeBinding).apply { paidAt?.let { put("paidAt", it) } }
    }
}

internal data class BusinessInvoice(
    val terms: BusinessInvoiceTerms, val status: BusinessInvoiceStatus, val paidAt: Long? = null,
    val receiptStarted: Boolean = false,
) {
    val id get() = terms.id

    fun expired(now: Long = nowMillis()) = now >= terms.expiresAt

    fun canPay(now: Long = nowMillis()): Boolean =
        status == BusinessInvoiceStatus.Pending && !receiptStarted && !expired(now)

    fun needsReplacement(now: Long = nowMillis()): Boolean =
        status == BusinessInvoiceStatus.Cancelled || (status == BusinessInvoiceStatus.Pending && expired(now))

    fun store(): JSONObject = terms.publicRecord(status, paidAt).put("receiptStarted", receiptStarted)

    companion object {
        fun read(row: JSONObject, scope: String): BusinessInvoice {
            val binding = row.optJSONObject("binding") ?: invalidInvoice()
            val id = row.text("id")?.takeIf(businessIdPattern::matches) ?: invalidInvoice()
            val actor = binding.text("actor")?.takeIf(businessKeyPattern::matches) ?: invalidInvoice()
            val network = BusinessBillingNetwork.entries.firstOrNull { it.wire == row.text("network") } ?: invalidInvoice()
            val receiver = row.text("receiver") ?: invalidInvoice()
            val recipient = Regex("solana-${network.wire}:[a-f0-9]{198}")
            val createdAt = row.whole("createdAt")?.takeIf { it in 1 until 9_007_199_254_740_991L - invoiceDuration }
                ?: invalidInvoice()
            val expiresAt = row.whole("expiresAt")?.takeIf { it in (createdAt + 1)..(createdAt + invoiceDuration) }
                ?: invalidInvoice()
            val revision = binding.whole("subscriptionRevision")?.takeIf { it >= 0 } ?: invalidInvoice()
            val status = BusinessInvoiceStatus.entries.firstOrNull { it.wire == row.text("status") } ?: invalidInvoice()
            val paidAt = row.whole("paidAt")
            val terms = BusinessInvoiceTerms(scope, id, actor, network, receiver, createdAt, expiresAt, revision)
            if (!businessIdPattern.matches(scope) || !recipient.matches(receiver) ||
                !matchesRecord(row, terms.publicRecord(status, paidAt)) ||
                (status == BusinessInvoiceStatus.Paid && (paidAt == null || paidAt !in createdAt..expiresAt)) ||
                (status != BusinessInvoiceStatus.Paid && row.has("paidAt"))) invalidInvoice()
            return BusinessInvoice(terms, status, paidAt)
        }

        private fun matchesRecord(actual: JSONObject, expected: JSONObject): Boolean = expected.keys().asSequence().all { name ->
            when (val value = expected.get(name)) {
                is JSONObject -> actual.optJSONObject(name)?.let { matchesRecord(it, value) } == true
                is Number -> actual.whole(name) == value.toLong()
                else -> actual.opt(name) == value
            }
        }
    }
}

internal data class BusinessBillingPage(
    val invoice: BusinessInvoice? = null,
    val history: List<BusinessInvoice> = emptyList(),
    val receipt: BusinessReceiptStatus? = null,
)

private fun invalidInvoice(): Nothing = throw BusinessServiceError("invoice_mismatch", 502,
    "The service returned an invoice with different terms. Check the original invoice before paying.")

internal fun receiverHash(receiver: String): String =
    MessageDigest.getInstance("SHA-256").digest(JSONObject.quote(receiver).encodeToByteArray()).hex()

internal class BusinessBilling(
    private val client: BusinessClient,
    private val save: (BusinessProfile) -> Unit,
) {
    suspend fun open(profile: BusinessProfile, scope: BusinessSnapshot, invoiceId: String?): BusinessBillingPage {
        val history = profile.invoiceHistory(scope.id)
        val id = invoiceId ?: history.firstOrNull()?.id ?: return BusinessBillingPage()
        require(businessIdPattern.matches(id)) { "Enter the 32-character invoice reference." }
        val invoice = command(profile, scope, doc("type" to "billing.status", "invoiceId" to id), expectedId = id)
        return record(profile, invoice)
    }

    suspend fun request(profile: BusinessProfile, scope: BusinessSnapshot, replaceId: String?): BusinessBillingPage {
        require(scope.billingReady) { "Private billing is unavailable on this connection." }
        val latest = profile.invoiceHistory(scope.id).firstOrNull()
        if (replaceId != null && latest != null && latest.id != replaceId) return open(profile, scope, latest.id)
        if (latest?.status == BusinessInvoiceStatus.Pending) {
            if (!latest.expired() || latest.id != replaceId) return open(profile, scope, latest.id)
        }
        val invoice = command(profile, scope, doc("type" to "billing.invoice"))
        return record(profile, invoice)
    }

    suspend fun check(profile: BusinessProfile, scope: BusinessSnapshot, expected: BusinessInvoice,
        receiptHint: String): BusinessBillingPage {
        val hint = receiptHint.trim()
        require(hint.length in 1..2048) { "Paste the private receipt reference from your sending wallet." }
        val original = profile.invoices.firstOrNull { it.id == expected.id && it.terms.scope == scope.id }
        require(original == expected && expected.status != BusinessInvoiceStatus.Paid) { "Open the original invoice again." }
        val started = expected.copy(receiptStarted = true)
        val pending = profile.recordInvoice(started)
        save(pending)
        val response = try {
            client.command(profile.identity, scope.id,
                doc("type" to "billing.confirm", "invoiceId" to started.id, "receiptHint" to hint))
        } catch (error: BusinessServiceError) {
            val state = when (error.code) {
                "invalid_receipt", "payment_not_verified", "payment_reused" -> BusinessReceiptStatus.Unverified
                else -> if (error.status == 409 || error.status == 429 || error.status >= 500) BusinessReceiptStatus.Unknown else throw error
            }
            return BusinessBillingPage(started, pending.invoiceHistory(scope.id), state)
        }
        val invoice = responseInvoice(pending, scope, response, started.id)
        val state = when {
            invoice.status == BusinessInvoiceStatus.Paid -> BusinessReceiptStatus.Paid
            response.opt("pending") == true -> BusinessReceiptStatus.Pending
            else -> BusinessReceiptStatus.Unknown
        }
        return record(pending, invoice, state)
    }

    private suspend fun command(profile: BusinessProfile, scope: BusinessSnapshot, fields: JSONObject,
        expectedId: String? = null): BusinessInvoice =
        responseInvoice(profile, scope, client.command(profile.identity, scope.id, fields), expectedId)

    private fun responseInvoice(profile: BusinessProfile, scope: BusinessSnapshot, response: JSONObject,
        expectedId: String?): BusinessInvoice {
        val invoice = BusinessInvoice.read(response.optJSONObject("invoice") ?: invalidInvoice(), scope.id)
        if (expectedId != null && invoice.id != expectedId) invalidInvoice()
        val saved = profile.invoices.firstOrNull { it.id == invoice.id && it.terms.scope == scope.id } ?: return invoice
        if (saved.terms != invoice.terms || (saved.status == BusinessInvoiceStatus.Paid && saved != invoice.copy(
                receiptStarted = saved.receiptStarted))) invalidInvoice()
        return invoice.copy(receiptStarted = saved.receiptStarted)
    }

    private fun record(profile: BusinessProfile, invoice: BusinessInvoice, receipt: BusinessReceiptStatus? = null): BusinessBillingPage {
        val next = profile.recordInvoice(invoice)
        save(next)
        return BusinessBillingPage(invoice, next.invoiceHistory(invoice.terms.scope), receipt)
    }
}
