package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun MainnetTorSetupScreen(
    page: WalletPage, confirm: (String) -> Unit, enableSolana: () -> Unit, recovery: () -> Unit, finish: () -> Unit,
) {
    val solana = page.privateSolana
    val complete = page.setup.wallet != null && solana?.privateIdentity != null
    if (page.setup.wallet == null) SetupScreen(page, confirm, mainnetTor = true)
    else {
        ScreenTitle(if (complete) "Mainnet setup complete" else "Set up private Solana", page.walletName)
        val shares: @Composable () -> Unit = {
            SettingsPanel("Signing shares") {
                WalletFact("Zcash", "Verified")
                WalletFact("Private Solana", if (complete) "Verified" else solana?.status ?: "Checking setup records")
                solana?.action?.let { WalletAction(it, enabled = !page.busy, action = enableSolana) }
            }
        }
        val backup: @Composable () -> Unit = {
            SettingsPanel("Device recovery") {
                QuietText("Save this device’s Zcash and private Solana signing shares together in an encrypted recovery file.")
                page.security?.local?.get(BackupChain.Zcash)?.let { WalletFact("Zcash recovery", it.local) }
                page.security?.local?.get(BackupChain.Solana)?.let { WalletFact("Solana recovery", it.local) }
                WalletAction("Recovery file", enabled = !page.busy, action = recovery)
                WalletAction("Finish setup", primary = false, enabled = !page.busy, action = finish)
            }
        }
        if (!complete) shares()
        else BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 700.dp) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(2f)) { shares() }
                Column(Modifier.weight(3f)) { backup() }
            } else Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                shares()
                backup()
            }
        }
    }
}
