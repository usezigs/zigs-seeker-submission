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

@Composable
internal fun PrivateSolanaDepositScreen(
    page: WalletPage, identity: PrivateSolanaIdentity, amount: String, edit: (String) -> Unit,
    prepare: () -> Unit, submit: (SolanaDepositDraft) -> Unit,
) {
    val draft = page.solanaDepositDraft
    ScreenTitle(if (draft == null) "Add SOL" else "Review SOL deposit", identity.mode.networkLabel)
    if (draft == null) {
        QuietText("Move SOL from this device’s fee address to your shared shielded balance.")
        WalletField(amount, edit, "Amount in SOL", page.busy, KeyboardType.Decimal)
        WalletAction("Review deposit", enabled = !page.busy && amount.isNotBlank(), action = prepare)
        QuietText("Send public SOL to this device’s fee address to fund it. The address and deposit amount are visible on Solana.")
        ReceivingAddress(identity.feeAddress, "Fee address")
    } else {
        DepositTerms(draft.identity, draft.amount, draft.fee)
        WalletAction("Add SOL", enabled = !page.busy) { submit(draft) }
    }
}

@Composable
private fun DepositTerms(identity: PrivateSolanaIdentity, amount: Long, fee: Long, settled: Boolean = false) {
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("To shielded balance", solAmount(amount))
            WalletFact(if (settled) "Reviewed network fee" else "Network fee", solAmount(fee))
            WalletFact("Total from fee address", solAmount(Math.addExact(amount, fee)))
            Text("Fee address", style = MaterialTheme.typography.labelLarge)
            ExactText(identity.feeAddress)
            Text("Your private Solana address", style = MaterialTheme.typography.labelLarge)
            ExactText(identity.address)
        }
    }
    if (!settled) QuietText("This device signs the deposit. The fee address and deposit amount are visible on chain.")
}

@Composable
internal fun PrivateSolanaDepositDetail(
    receipt: SolanaDepositReceipt, busy: Boolean, check: () -> Unit, retry: () -> Unit,
    retryEnabled: Boolean = true,
    walletUsesTor: Boolean = false,
) {
    ScreenTitle("Add SOL", receipt.identity.mode.networkLabel)
    StatusText(receipt.status.label)
    receipt.slot?.let { WalletFact("Finalized slot", it.toString()) }
    TransactionReceipt(receipt.txId, TransactionExplorer.solana(receipt.identity.mode.network), walletUsesTor, busy)
    if (receipt.status != SolanaDepositStatus.Indexed && receipt.status != SolanaDepositStatus.Failed) {
        WalletAction("Check deposit", enabled = !busy, action = check)
    }
    if (receipt.status == SolanaDepositStatus.Unverified) {
        WalletAction("Retry same deposit", primary = false, enabled = !busy && retryEnabled, action = retry)
    }
    DepositTerms(receipt.identity, receipt.amount, receipt.fee, settled = true)
}
