package app.zigs.android

import org.json.JSONObject

internal const val individualWalletPrice = "100000000"
internal const val individualCreationField = "individualWalletSetup"
private const val freeWalletLimit = 10_000L

internal data class WalletSetupOffer(val price: String? = null, val billingReady: Boolean = false,
    val legacy: Boolean = false, val error: String? = null, val needsPassword: Boolean = false) {
    companion object {
        fun read(data: JSONObject): WalletSetupOffer {
            val claimed = data.whole("claimed") ?: invalidSetupOffer()
            val reserved = data.whole("reserved") ?: invalidSetupOffer()
            if (data.opt("available") != true || claimed !in 0..freeWalletLimit ||
                reserved !in 0..(freeWalletLimit - claimed) || data.whole("limit") != freeWalletLimit ||
                data.whole("remaining") != freeWalletLimit - claimed - reserved || data.opt("billingReady") !is Boolean) {
                invalidSetupOffer()
            }
            if (claimed < freeWalletLimit && claimed + reserved == freeWalletLimit)
                return WalletSetupOffer(error = "The final free openings are being confirmed. Check again shortly.")
            return WalletSetupOffer(if (claimed + reserved < freeWalletLimit) "0" else individualWalletPrice,
                data.opt("billingReady") == true)
        }
    }
}

private fun invalidSetupOffer(): Nothing = throw WalletFlowError("The wallet setup price could not be verified.")

internal enum class IndividualClaim(val wire: String) {
    Draft("draft"), Reserved("reserved"), PaymentPending("payment-pending"),
    PaymentConfirmed("payment-confirmed"), Confirmed("confirmed");
    val canOpen: Boolean get() = this == Reserved || this == PaymentConfirmed || this == Confirmed
}

internal data class IndividualSetup(
    val id: String, val price: String, val addPro: Boolean, val claim: IndividualClaim = IndividualClaim.Draft,
    val started: Boolean = false, val invoice: JSONObject? = null,
) {
    fun store(): JSONObject = doc("id" to id, "price" to price, "addPro" to addPro,
        "claim" to claim.wire, "started" to started).apply { invoice?.let { put("invoice", it) } }

    companion object {
        fun read(row: JSONObject): IndividualSetup {
            val id = row.text("id")?.takeIf(businessIdPattern::matches) ?: mismatch()
            val price = row.text("price")?.takeIf { it == "0" || it == individualWalletPrice || it == "200000000" } ?: mismatch()
            val claim = IndividualClaim.entries.firstOrNull { it.wire == row.text("claim") } ?: mismatch()
            val started = row.opt("started") == true
            if (started && !claim.canOpen) mismatch()
            return IndividualSetup(id, price, row.opt("addPro") == true, claim, started, row.optJSONObject("invoice"))
        }
    }
}

internal fun JSONObject.individualSetup(): IndividualSetup? =
    optJSONObject("local")?.optJSONObject(individualCreationField)?.let(IndividualSetup::read)

internal data class IndividualCheckout(
    val wallet: String, val name: String, val price: String, val invoice: WalletPlanInvoice? = null,
    val updatedOffer: WalletSetupOffer? = null, val error: String? = null,
    val authorized: Boolean = false,
)

private fun mismatch(): Nothing = throw WalletFlowError("The plan service returned different wallet setup terms.")

internal class IndividualWalletPlan(private val service: BusinessClient, private val actor: BusinessIdentity, private val wallet: String) {
    suspend fun reserve(draft: IndividualSetup): IndividualSetup {
        val response = command("creation.reserve", draft, doc("expectedPriceLamports" to draft.price))
        val claim = readClaim(response, draft)
        val newInvoice = response.optJSONObject("invoice")?.let { readInvoice(it, draft) }
        val claimInvoice = response.getJSONObject("claim").text("invoiceId")
        if (draft.price == "0") {
            if (claim !in setOf(IndividualClaim.Reserved, IndividualClaim.Confirmed) || newInvoice != null ||
                claimInvoice != null) mismatch()
        } else {
            if (newInvoice == null || claimInvoice != newInvoice.terms.id ||
                (claim == IndividualClaim.PaymentPending && newInvoice.status != BusinessInvoiceStatus.Pending) ||
                (claim in setOf(IndividualClaim.PaymentConfirmed, IndividualClaim.Confirmed) && !newInvoice.paid) ||
                claim !in setOf(IndividualClaim.PaymentPending, IndividualClaim.PaymentConfirmed, IndividualClaim.Confirmed)) mismatch()
        }
        val old = invoice(draft)
        if (old != null && (newInvoice?.terms != old.terms || old.paid && newInvoice?.paid != true)) mismatch()
        return draft.copy(claim = claim, invoice = newInvoice?.copy(receipt = if (newInvoice.paid)
            BusinessReceiptStatus.Paid else old?.receipt)?.store())
    }

    suspend fun checkReceipt(draft: IndividualSetup, input: String, save: (IndividualSetup) -> Unit): IndividualSetup {
        val old = invoice(draft)?.takeUnless { it.paid } ?: mismatch()
        val hint = input.trim()
        require(hint.length in 1..2048) { "Paste the private receipt reference from your sending wallet." }
        save(draft.copy(invoice = old.copy(receipt = BusinessReceiptStatus.Unknown).store()))
        val result = try {
            service.planCommand(actor, doc("type" to "billing.confirm", "invoiceId" to old.terms.id, "receiptHint" to hint))
        } catch (error: BusinessServiceError) {
            val receipt = when {
                error.code in setOf("invalid_receipt", "payment_not_verified", "payment_reused") -> BusinessReceiptStatus.Unverified
                error.status >= 500 || error.status in setOf(409, 429) -> BusinessReceiptStatus.Unknown
                else -> throw error
            }
            return draft.copy(invoice = old.copy(receipt = receipt).store()).also(save)
        }
        val next = readInvoice(result.optJSONObject("invoice") ?: mismatch(), draft)
        if (next.terms != old.terms) mismatch()
        val receipt = when {
            next.paid -> BusinessReceiptStatus.Paid
            result.opt("pending") == true -> BusinessReceiptStatus.Pending
            else -> BusinessReceiptStatus.Unknown
        }
        return draft.copy(claim = if (next.paid) IndividualClaim.PaymentConfirmed else draft.claim,
            invoice = next.copy(receipt = receipt).store()).also(save)
    }

    suspend fun confirm(draft: IndividualSetup): IndividualSetup {
        val claim = readClaim(command("creation.confirm", draft), draft)
        if (claim != IndividualClaim.Confirmed) mismatch()
        return draft.copy(claim = claim)
    }

    fun invoice(draft: IndividualSetup): WalletPlanInvoice? = draft.invoice?.let { saved ->
        val receipt = BusinessReceiptStatus.entries.firstOrNull { it.name == saved.text("receiptCheck") }
        readInvoice(saved, draft).copy(receipt = receipt)
    }

    private fun readInvoice(data: JSONObject, draft: IndividualSetup): WalletPlanInvoice =
        WalletPlanInvoice.read(data, wallet, actor.publicKey, draft.id, draft.price)

    private suspend fun command(type: String, draft: IndividualSetup, fields: JSONObject = JSONObject()): JSONObject =
        service.planCommand(actor, fields.put("type", type).put("walletId", wallet).put("creationId", draft.id))

    private fun readClaim(data: JSONObject, draft: IndividualSetup): IndividualClaim {
        val claim = data.optJSONObject("claim") ?: mismatch()
        if (claim.text("walletId") != wallet || claim.text("creationId") != draft.id ||
            claim.text("actor") != actor.publicKey || claim.text("priceLamports") != draft.price) mismatch()
        return IndividualClaim.entries.firstOrNull { it != IndividualClaim.Draft && it.wire == claim.text("status") }
            ?: mismatch()
    }
}
