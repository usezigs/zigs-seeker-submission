package app.zigs.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.delay

@Composable
internal fun BusinessBillingScreen(
    scope: BusinessSnapshot,
    billing: BusinessBillingPage,
    busy: Boolean,
    request: (String?) -> Unit,
    open: (String) -> Unit,
    check: (String, String) -> Unit,
    cancel: () -> Unit,
) {
    val invoice = billing.invoice
    if (invoice == null) {
        BusinessPanel("Monthly Pro payment") {
            WalletFact("Per business, per month", SwapAsset.Sol.format(businessProAmount))
            QuietText("Each renewal requires an authorized private SOL payment.")
            if (scope.billingReady) WalletAction("Review monthly Pro payment", enabled = !busy) { request(null) }
            else StatusText("Private billing is unavailable on this connection.")
        }
    } else {
        val latest = (billing.history.firstOrNull()?.id ?: invoice.id) == invoice.id
        key(invoice.id) { BusinessInvoiceScreen(invoice, billing.receipt, scope.billingReady, latest, busy, check, request) }
    }
    BusinessSubscription(scope)
    if (scope.active() && !scope.cancelAtPeriodEnd) {
        BusinessConfirm("Cancel Pro renewal", "Pro stays active through the current paid period.", busy, cancel)
    }
    BusinessInvoiceHistory(billing, busy, open)
}

@Composable
private fun BusinessInvoiceScreen(
    invoice: BusinessInvoice,
    receipt: BusinessReceiptStatus?,
    ready: Boolean,
    latest: Boolean,
    busy: Boolean,
    check: (String, String) -> Unit,
    request: (String?) -> Unit,
) {
    val terms = invoice.terms
    var clock by remember(terms.expiresAt) { mutableLongStateOf(nowMillis()) }
    var showDestination by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf("") }
    val paid = invoice.status == BusinessInvoiceStatus.Paid
    LaunchedEffect(terms.expiresAt) {
        while (clock < terms.expiresAt) {
            delay((terms.expiresAt - nowMillis()).coerceIn(1, 30_000))
            clock = nowMillis()
        }
    }
    LaunchedEffect(paid) { if (paid) hint = "" }

    BusinessPanel("Private SOL invoice") {
        WalletFact("Per business, per month", SwapAsset.Sol.format(businessProAmount))
        WalletFact("Network", terms.network.label)
        WalletFact("Pay by", businessDate(terms.expiresAt))
        StatusText(paymentStatus(invoice, receipt, clock))
        if (paid) invoice.paidAt?.let { WalletFact("Payment verified", businessDate(it)) }
        QuietText("Invoice reference")
        ExactText(invoice.id)
        CopyAction(invoice.id, "Copy invoice reference", sensitive = true, enabled = !busy)
    }
    if (ready && invoice.canPay(clock)) {
        BusinessPanel("Private payment destination") {
            QuietText("Send exactly 1 SOL as a private SOL transfer. Network fees are separate.")
            if (showDestination) {
                ExactText(terms.receiver)
                CopyAction(terms.receiver, "Copy destination", sensitive = true, enabled = !busy,
                    allowed = { invoice.canPay() })
            } else WalletAction("Show destination", enabled = !busy, primary = false) {
                clock = nowMillis()
                showDestination = invoice.canPay(clock)
            }
        }
    } else if (!ready && !paid) {
        StatusText("Private billing is unavailable on this connection.")
    }

    if (!paid) {
        BusinessPanel("Check a payment") {
            QuietText("Use the private receipt from your sending wallet to check this invoice before paying again.")
            WalletField(hint, { if (it.length <= 2048) hint = it }, "Private receipt reference", busy,
                KeyboardType.Text, secret = true)
            WalletAction("Check private payment", enabled = !busy && hint.isNotBlank()) { check(invoice.id, hint) }
        }
    }

    if (ready && latest && invoice.needsReplacement(clock)) {
        BusinessConfirm("Request a new invoice",
            "Check the original receipt first if you already paid. You can reopen this invoice later.",
            busy) { request(invoice.id) }
    } else if (ready && paid) {
        WalletAction("Review next monthly Pro payment", enabled = !busy, primary = false) { request(null) }
    }
}

@Composable
private fun BusinessInvoiceHistory(billing: BusinessBillingPage, busy: Boolean, open: (String) -> Unit) {
    var entering by remember { mutableStateOf(false) }
    var id by remember { mutableStateOf("") }
    BusinessPanel("Invoices") {
        val history = billing.history.filterNot { it.id == billing.invoice?.id }
        history.forEach { invoice ->
            val summary = paymentStatus(invoice, null, nowMillis())
            WalletAction("${businessDate(invoice.terms.createdAt)} · $summary", primary = false, enabled = !busy) {
                open(invoice.id)
            }
        }
        if (entering) {
            WalletField(id, { if (it.length <= 40) id = it }, "Invoice reference", busy, KeyboardType.Text, secret = true)
            WalletAction("Open invoice", enabled = !busy && businessIdPattern.matches(id.trim().lowercase()), primary = false) {
                open(id)
            }
        } else WalletAction("Open by invoice reference", primary = false, enabled = !busy) { entering = true }
    }
}

private fun paymentStatus(invoice: BusinessInvoice, receipt: BusinessReceiptStatus?, now: Long): String = when {
    invoice.status == BusinessInvoiceStatus.Paid -> "Payment confirmed"
    invoice.status == BusinessInvoiceStatus.Cancelled -> "Invoice cancelled"
    receipt == BusinessReceiptStatus.Pending -> "Awaiting confirmation"
    receipt == BusinessReceiptStatus.Unverified -> "Receipt didn’t verify"
    receipt == BusinessReceiptStatus.Unknown -> "Payment status unknown"
    invoice.expired(now) -> "Payment window expired"
    invoice.receiptStarted -> "Payment check started"
    else -> "Awaiting payment"
}
