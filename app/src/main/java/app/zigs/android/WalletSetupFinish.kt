package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal const val walletSetupCompletionField = "setupCompletionPending"

internal data class WalletSetupFinishActions(
    val save: () -> Unit,
    val check: () -> Unit,
    val later: () -> Unit,
    val showArtwork: () -> Unit,
)

@Composable
internal fun WalletSetupBackups(page: WalletPage, actions: WalletSetupFinishActions) {
    var showSkip by rememberSaveable(page.walletGroup) { mutableStateOf(false) }
    val security = page.security
    val progress = security?.local?.values.orEmpty()
    val saved = progress.isNotEmpty() && progress.all { it != BackupProgress.Missing } && security?.solanaPending != true
    val checked = saved && progress.all { it == BackupProgress.Checked }
    TextButton(onClick = actions.later, enabled = !page.busy) { Text("Save and exit") }
    ScreenTitle("Backup & recovery", "Save an encrypted recovery file for the signing share on this device. Keep the file and passphrase apart.")
    if (!showSkip || saved) {
        SettingsPanel(page.walletSigningSeat?.let { "Device $it" } ?: "This device") {
            if (saved) StatusText(if (checked) "Recovery file saved and checked" else "Recovery file saved")
            WalletAction("Save recovery file", primary = false, enabled = !page.busy, action = actions.save)
        }
    }
    SettingsDisclosure("Optional: check saved files") {
        QuietText("Reopen a saved file with its passphrase to check it.")
        WalletAction("Check recovery file", primary = false, enabled = !page.busy, action = actions.check)
    }
    SettingsDisclosure("Recovery progress and limits") {
        QuietText("Each file restores one existing share. You still need ${page.rules.summary} to approve payments.")
        security?.signers?.filterNot { it.here }?.forEach { signer ->
            val summary = signer.report?.values.orEmpty()
            val status = when {
                summary.isEmpty() || BackupProgress.Missing in summary -> "No file reported saved"
                summary.all { it == BackupProgress.Checked } -> "Reported checked"
                else -> "Reported saved"
            }
            WalletFact("Device ${signer.seat}", status)
        }
    }
    if (showSkip && !saved) {
        Text("No recovery file has been saved for all the signing keys on this device. If the device is lost or cleared, you could lose access to its signing share.",
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
        WalletAction("Save recovery file", enabled = !page.busy, action = actions.save)
        WalletAction("Continue anyway", primary = false, enabled = !page.busy, action = actions.showArtwork)
    } else WalletAction("Continue", enabled = !page.busy) {
        if (saved) actions.showArtwork() else showSkip = true
    }
}

@Composable
internal fun WalletIdentityReveal(page: WalletPage, identity: WalletArtIdentity, later: () -> Unit, finish: () -> Unit) {
    val art = remember(identity) { identity.leather() }
    var about by rememberSaveable(page.walletGroup) { mutableStateOf(false) }
    TextButton(onClick = later, enabled = !page.busy) { Text("Save and exit") }
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                WalletArtwork(identity, WalletArtworkSize.Reveal, Modifier.widthIn(max = 240.dp).fillMaxWidth().height(220.dp))
            }
            Text("Meet your new wallet", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Text(page.walletName, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = { about = true }) { Text("${art.tier.label} artwork") }
            }
            WalletAction("Open wallet", enabled = !page.busy, action = finish)
        }
    }
    if (about) WalletModalSheet("Wallet artwork & rarities", "Close artwork details", busy = false,
        dismiss = { about = false }, centerOnWide = true, centerMaxWidth = 528.dp) {
        QuietText("The verified Zcash address and network set the same leather pattern and tier on every device. Renaming the wallet keeps its artwork.")
        LeatherTier.entries.forEach { tier ->
            WalletFact("${tier.label} · ${tier.odds}", if (tier == art.tier) "Your wallet. ${tier.detail}" else tier.detail)
        }
        QuietText("When verifying the wallet, compare the full safety number or address.")
    }
}
