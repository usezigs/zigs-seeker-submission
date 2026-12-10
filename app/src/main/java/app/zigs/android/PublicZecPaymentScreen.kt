package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun PublicZecDraftScreen(page: WalletPage, draft: PublicZecDraft, confirm: () -> Unit) {
    PublicZecTerms(draft.review, page.rules)
    WalletAction("Request approvals", enabled = !page.busy && page.publicZec?.identity != null, action = confirm)
}

@Composable
internal fun PublicZecPaymentScreen(page: WalletPage, kind: PublicZecKind, wallet: WalletViewModel) {
    val sending = kind == PublicZecKind.Send
    val payment = if (sending) page.publicZecSend else page.zecMove
    val error = if (sending) page.publicZecSendError else page.zecMoveError
    if (payment == null) {
        ScreenTitle(kind.title)
        StatusText(error ?: "Reading the public ZEC request…")
        return
    }
    val review = payment.review
    PublicZecTerms(review, page.rules, payment.status.label)
    error?.let { StatusText(it) }
    QuietText("${payment.approvals.coerceAtMost(page.rules.approvals)} of ${page.rules.approvals} required approvals")
    val canAct = page.publicZec?.identity != null && !page.busy
    if (payment.canApprove) {
        WalletAction(if (sending) "Approve payment" else "Approve move", enabled = canAct && error == null) {
            wallet.approvePublicZec(review)
        }
    }
    if (payment.canSend) {
        val action = if (!sending) "Prove and send move" else if (review.shielded) "Prove and send payment" else "Send payment"
        WalletAction(if (page.busy) "Finishing and sending…" else action, enabled = canAct && error == null) {
            wallet.sendPublicZec(review, retry = false)
        }
    }
    if (payment.canRetry) {
        WalletAction(if (sending) "Retry same payment" else "Retry same move", primary = false, enabled = canAct) {
            wallet.sendPublicZec(review, retry = true)
        }
    }
    if (payment.status in observedStatuses) {
        val explorer = TransactionExplorer.zcash(page.rules.network)
            .takeUnless { payment.status == PublicZecPaymentStatus.Unverified }
        TransactionReceipt(review.txId, explorer, walletUsesTor = wallet.isTorWallet || page.pairedZcash, busy = page.busy)
        WalletAction("Check transaction", primary = false, enabled = canAct) { wallet.checkPublicZecStatus(kind) }
    }
}

private val observedStatuses = setOf(PublicZecPaymentStatus.Unverified, PublicZecPaymentStatus.Reported,
    PublicZecPaymentStatus.Submitted, PublicZecPaymentStatus.OnChain, PublicZecPaymentStatus.Confirmed,
    PublicZecPaymentStatus.ChainReported, PublicZecPaymentStatus.ChainReportedConfirmed)

@Composable
private fun PublicZecTerms(review: PublicZecReview, rules: WalletRules, status: String? = null) {
    val sending = review.kind == PublicZecKind.Send
    ScreenTitle(review.kind.title, rules.network.label)
    status?.let { StatusText(it) }
    QuietText(if (sending) "This payment spends from your public balance. Any change returns to the same public address."
        else "Move funds to this wallet’s private ZEC address. The amount leaving the public balance is visible on chain.")
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("From public balance", formatZec(review.total))
            WalletFact("Network fee", formatZec(review.fee))
            WalletFact(if (sending) "Recipient receives" else "To private balance", formatZec(review.value))
            if (sending) WalletFact("Change to public balance", formatZec(review.change))
            WalletFact("Required approvals", rules.summary)
            Text("Public address", style = MaterialTheme.typography.labelLarge)
            ExactText(review.source)
            val destination = if (!sending) "Private address" else if (review.shielded) "Private recipient" else "Public recipient"
            Text(destination, style = MaterialTheme.typography.labelLarge)
            ExactText(review.destination)
            if (review.memo.isNotEmpty()) {
                Text("Memo", style = MaterialTheme.typography.labelLarge)
                ExactText(review.memo)
            }
        }
    }
}
