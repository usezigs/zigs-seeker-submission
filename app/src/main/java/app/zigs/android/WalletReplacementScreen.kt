package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal data class ReplacementWalletActions(
    val review: () -> Unit, val open: (String) -> Unit,
    val resume: (String) -> Unit, val cancel: (String, String?) -> Unit,
)

@Composable
internal fun ReplacementWalletForm(page: WalletPage, form: WalletForm, update: (WalletForm) -> Unit, review: () -> Unit) {
    ScreenTitle("Change devices", "Create a replacement wallet with a new address and your chosen devices.")
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Original wallet", page.walletName)
            WalletFact("Network", page.rules.network.label)
            WalletField(form.walletName, { update(form.copy(walletName = it)) }, "New wallet name", page.busy)
            WalletField(form.signerName, { update(form.copy(signerName = it)) }, "This device’s label", page.busy)
        }
    }
    ChooseRule(form.rules, false, { update(form.copy(rules = it)) },
        canContinue = !page.busy && form.walletName.isNotBlank() && form.signerName.isNotBlank(), next = review)
}

@Composable
internal fun ReplacementWalletReview(page: WalletPage, form: WalletForm, create: () -> Unit) {
    ScreenTitle("Review replacement wallet")
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Original wallet", page.walletName)
            WalletFact("Replacement wallet", form.walletName)
            WalletFact("Network", page.rules.network.label)
            WalletFact("New approval rule", form.rules.summary)
            WalletFact("Approval rule for the ZEC move", page.rules.summary)
            QuietText("After you verify the new wallet, return to the original wallet to review and approve the ZEC move.")
            QuietText("SOL and USDC stay in the original wallet. Devices left out can still read its history and see the move’s destination.")
        }
    }
    WalletAction(if (page.busy) "Creating replacement…" else "Create replacement wallet",
        enabled = !page.busy, action = create)
}

@Composable
internal fun CancelReplacementDialog(name: String?, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text("Cancel replacement link?") },
        text = { Text("${name ?: "The replacement wallet"} stays saved. You can use the original wallet’s receive address again after the link is removed.") },
        confirmButton = { TextButton(onClick = confirm) { Text("Cancel link") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Keep link") } })
}
