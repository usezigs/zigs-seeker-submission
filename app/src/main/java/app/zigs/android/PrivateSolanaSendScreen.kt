package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import org.json.JSONObject

@Composable
internal fun PrivateSolanaSend(
    page: WalletPage, mode: SolanaSetupMode, input: PrivateSolanaPaymentInput, change: (PrivateSolanaPaymentInput) -> Unit,
    prepare: () -> Unit, check: () -> Unit, settings: () -> Unit, approvals: () -> Unit,
) {
    AssetContext("Send from private Solana", mode.networkLabel)
    val walletReady = page.privateSolana?.privateIdentity?.mode == mode
    if (!walletReady || page.privateSolanaProving?.enabled != true) {
        StatusText(if (!walletReady && page.pairedZcash) "Connect Private Solana through Tor to send from this wallet."
            else if (!walletReady) "Finish setting up the private Solana wallet."
            else "Turn on local proving to send from this wallet.")
        WalletAction("Open Private Solana", primary = false, enabled = !page.busy, action = settings)
        return
    }
    page.privateSolanaRequest?.let { status ->
        StatusText(status.text)
        if (status == PrivateSolanaRequestStatus.Checking) {
            WalletAction("Check proposal", enabled = !page.busy, action = check)
            return
        }
        if (status == PrivateSolanaRequestStatus.Ready) {
            WalletAction("Open Approvals", primary = false, enabled = !page.busy, action = approvals)
        }
    }
    WalletField(input.recipient, { change(input.copy(recipient = it)) },
        "Solana recipient address", page.busy, KeyboardType.Uri)
    val privateDestination = if (mode.network == WalletNetwork.Testnet) RecipientDestination.SolDevnetPrivate
        else RecipientDestination.SolMainnetPrivate
    val publicDestination = if (mode.network == WalletNetwork.Testnet) RecipientDestination.SolDevnetPublic
        else RecipientDestination.SolMainnetPublic
    val destinations = if (input.asset == "SOL") setOf(privateDestination, publicDestination) else setOf(privateDestination)
    SavedRecipientPicker(page, destinations) { change(input.copy(recipient = it)) }
    WalletField(input.amount, { change(input.copy(amount = it)) },
        "Amount in ${input.asset}", page.busy, KeyboardType.Decimal)
    WalletAction("Review payment", enabled = !page.busy && input.recipient.isNotBlank() && input.amount.isNotBlank(),
        action = prepare)
}

@Composable
internal fun PrivateSolanaDraftReview(
    page: WalletPage, draft: PrivateSolanaPreparedDraft, back: () -> Unit, confirm: () -> Unit,
) {
    val review = JSONObject(draft.review)
    val public = review.getBoolean("public")
    val asset = review.getString("asset")
    val amount = unitAmount(review.getString("amount"), asset)
    val walletMove = draft.walletMove != null
    val title = when {
        draft.business != null -> "Review Business payment"
        draft.swap != null -> "Swap deposit (SOL to ${draft.swap.mark.route.to.symbol})"
        walletMove -> BalanceMoveDirection.ToPublic.title("SOL")
        public -> "Move SOL to a public address"
        else -> "Review private payment"
    }
    ScreenTitle(title)
    draft.swap?.let { PrivateSolSwapDetails(it) }
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Wallet", page.walletName)
            WalletFact("Network", page.solanaMode?.networkLabel.orEmpty())
            if (walletMove) {
                WalletFact("From", "${page.walletName} · Private SOL")
                WalletFact("To", "${page.walletName} · Public SOL")
            }
            draft.business?.let {
                WalletFact("Batch", it.batch.label)
                if (it.row.label.isNotBlank()) WalletFact("Payee", it.row.label)
            }
            if (draft.swap == null) WalletFact("Amount", amount)
            Text(if (draft.swap != null) "Deposit address" else if (walletMove) "Public wallet address"
                else if (public) "Public recipient" else "Private recipient",
                style = MaterialTheme.typography.labelLarge)
            ExactText(draft.business?.row?.address ?: review.getString("recipient"))
            WalletFact("Creation network fee", unitAmount(draft.fee.toString(), "SOL"))
            WalletFact("Proposal account funding", "Up to ${unitAmount(draft.rent.toString(), "SOL")}")
            WalletFact("Pool fee on execution", unitAmount(review.getString("treeFee"), "SOL"))
            WalletFact("Approvals", page.rules.summary)
            if (public) QuietText("The withdrawal address and amount are visible on Solana.")
        }
    }
    WalletAction("Request approvals", enabled = !page.busy, action = confirm)
    WalletAction("Back", primary = false, enabled = !page.busy, action = back)
}

@Composable
internal fun PrivateSolSwapDetails(terms: PrivateSolSwapTerms) {
    val to = terms.mark.route.to
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Exact deposit", SwapAsset.Sol.format(terms.units))
            WalletFact("Quoted payout", to.format(terms.output))
            WalletFact("Minimum payout", to.format(terms.minimum))
            WalletFact("Deposit cutoff", swapUtc.format(terms.mark.deadline))
            WalletFact("Routing", if (terms.mark.routing == "basic") "Confidential NEAR Intents" else "Public NEAR Intents")
            Text(if (to == SwapAsset.Zec) "Zcash receiving address" else "Public USDC recipient",
                style = MaterialTheme.typography.labelLarge)
            ExactText(terms.payout)
            Text("Proposing device’s SOL refund address", style = MaterialTheme.typography.labelLarge)
            ExactText(terms.refund)
            QuietText("Any SOL refund goes to the proposing device. The swap approval window closes 30 minutes before the cutoff.")
        }
    }
}

private fun unitAmount(raw: String, asset: String): String =
    BigDecimal(raw).movePointLeft(if (asset == "SOL") 9 else 6).stripTrailingZeros().toPlainString() + " " + asset
