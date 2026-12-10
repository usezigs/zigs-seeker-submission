package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private sealed interface SharedPaymentReview {
    val network: WalletNetwork?

    data class Zcash(val request: ZcashPaymentRequest) : SharedPaymentReview {
        override val network get() = (request as? ZcashPaymentRequest.Ready)?.network
    }

    data class PrivateSolana(val request: PrivateSolanaPaymentLink) : SharedPaymentReview {
        override val network get() = (request as? PrivateSolanaPaymentLink.Ready)?.network
    }

    data class Tracked(val request: TrackedZcashRequest) : SharedPaymentReview {
        override val network get() = request.network
    }

    data class Invalid(val reason: String) : SharedPaymentReview {
        override val network: WalletNetwork? = null
    }
}

private fun reviewSharedPayment(link: SharedPaymentLink, network: WalletNetwork): SharedPaymentReview {
    val text = link.text.orEmpty()
    readZcashPaymentRequest(text, network)?.let { return SharedPaymentReview.Zcash(it) }
    readPrivateSolanaPaymentRequest(text)?.let { return SharedPaymentReview.PrivateSolana(it) }
    return runCatching { TrackedZcashRequest.fromLink(text).apply { requireShieldedAddress() } }
        .fold(onSuccess = { SharedPaymentReview.Tracked(it) }, onFailure = {
            SharedPaymentReview.Invalid("Share a complete Zcash, private Solana or Zigs payment request link.")
        })
}

internal class SharedPaymentActions(
    val zcash: (ZcashPaymentRequest.Ready) -> Unit,
    val solana: (PrivateSolanaPaymentInput) -> Unit,
    val tracked: (TrackedZcashRequest) -> Unit,
    val chooseWallet: (String) -> Unit,
    val openTorWallet: (() -> Unit)?,
    val dismiss: () -> Unit,
)

@Composable
internal fun SharedPaymentReviewDialog(
    link: SharedPaymentLink, page: WalletPage, drafts: PrivateSolanaSendFields,
    hasZcashDraft: Boolean, hasOtherDraft: Boolean, acceptsTracked: Boolean, acceptsPrivateSolana: Boolean,
    actions: SharedPaymentActions,
) {
    val review = remember(link, page.rules.network) { reviewSharedPayment(link, page.rules.network) }
    val network = review.network
    val hasWallet = page.requestWalletAddress != null
    val zcash = (review as? SharedPaymentReview.Zcash)?.request as? ZcashPaymentRequest.Ready
    val tracked = (review as? SharedPaymentReview.Tracked)?.request
    AlertDialog(onDismissRequest = actions.dismiss, title = { Text("Review shared payment link") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (network != null) WalletFact("Payer wallet", if (hasWallet) page.walletName else "Choose a wallet")
            when (review) {
                is SharedPaymentReview.Zcash -> RequestCard(review.request, page, verified = false, inSend = true,
                    replacementNote = "This opens a separate payment form. You can return to your saved Send draft later."
                        .takeIf { hasZcashDraft })
                is SharedPaymentReview.PrivateSolana ->
                    PrivateSolanaRequestCard(review.request, page, drafts, acceptsPrivateSolana, actions.solana)
                is SharedPaymentReview.Tracked -> SharedTrackedDetails(review.request, acceptsTracked)
                is SharedPaymentReview.Invalid -> StatusText(review.reason)
            }
            if (network != null) SharedPaymentWallets(page, network, hasZcashDraft || hasOtherDraft, actions)
        }
    }, confirmButton = {
        if (zcash != null && zcash.reviewBlocker(page) == null) {
            TextButton(onClick = { actions.zcash(zcash) }, enabled = !page.busy) {
                Text("Use request details")
            }
        }
        if (tracked != null && acceptsTracked) {
            TextButton(onClick = { actions.tracked(tracked) }, enabled = !page.busy) { Text("Open tracked request") }
        }
    }, dismissButton = { TextButton(onClick = actions.dismiss) { Text("Close request") } })
}

@Composable
private fun SharedTrackedDetails(request: TrackedZcashRequest, acceptsTracked: Boolean) {
    WalletPanel {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WalletFact("Amount", formatZec(request.amount))
            WalletFact("Network", request.network.label)
            QuietText("Recipient")
            ExactText(request.address)
            if (!acceptsTracked) StatusText("Open a standard wallet to review this tracked request.")
        }
    }
}

@Composable
private fun SharedPaymentWallets(page: WalletPage, network: WalletNetwork, hasDraft: Boolean, actions: SharedPaymentActions) {
    val choices = page.wallets.filter {
        it.id != page.walletGroup && it.rules.network == network && it.businessCreation?.attached != false
    }
    if (hasDraft && choices.isNotEmpty()) {
        QuietText("Switching wallets clears unsaved payment details.")
    }
    choices.forEach { saved ->
        WalletAction("Open ${saved.name}", primary = false, enabled = !page.busy) { actions.chooseWallet(saved.id) }
    }
    actions.openTorWallet?.let { WalletAction("Open Tor wallet", primary = false, enabled = !page.busy, action = it) }
}
