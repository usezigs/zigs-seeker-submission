package app.zigs.android

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal data class WalletSecurityActions(
    val refresh: () -> Unit,
    val recovery: () -> Unit,
    val check: () -> Unit,
    val protection: () -> Unit,
    val approvals: () -> Unit,
    val retryReport: () -> Unit,
    val wallets: () -> Unit,
)

@Composable
internal fun WalletSecurityScreen(page: WalletPage, actions: WalletSecurityActions) {
    ScreenTitle("Security & access")
    val security = page.security
    val rosterKnown = security?.rosterKnown == true && page.connectionError == null
    val roster = if (rosterKnown) security?.signers.orEmpty() else emptyList()
    val local = security?.local.orEmpty()
    val complete = local.isNotEmpty() && local.values.all { it == BackupProgress.Checked } && security?.solanaPending == false
    SecurityHealth(page, roster, local.isNotEmpty(), complete, actions)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 710.dp
        if (wide) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SigningDevices(page, security, rosterKnown, actions.refresh)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    RecoveryAccess(page, security, actions)
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SigningDevices(page, security, rosterKnown, actions.refresh)
                RecoveryAccess(page, security, actions)
            }
        }
    }
    DeviceLossCheck(page, security, rosterKnown)
    SecurityPanel("Restore a device") {
        QuietText("Open Zigs on a device that can use the recovery file. You’ll need the separate passphrase and the wallet’s usual approvals.")
        QuietText("To restore a wallet on this phone, choose Recover access from Your wallets.")
        SecurityButton("Return to your wallets", page.busy, actions.wallets)
    }
}

@Composable
private fun SecurityHealth(
    page: WalletPage, roster: List<SecuritySigner>, hasEvidence: Boolean, complete: Boolean, actions: WalletSecurityActions,
) {
    val protected = page.protection == DeviceProtection.Unlocked
    val checks = listOf(protected, complete, roster.size == page.rules.devices).count { it }
    SecurityPanel("Security health", shield = true) {
        Text("$checks of 3 checks complete", style = MaterialTheme.typography.titleMedium)
        LinearProgressIndicator(progress = { checks / 3f }, modifier = Modifier.fillMaxWidth())
        SecurityStatusRow("Device lock", if (protected) "Protected" else "Set up device protection")
        SecurityStatusRow("Recovery files", if (complete) "Checked here" else if (hasEvidence) "Needs a check" else "Reading status…")
        SecurityStatusRow("Signing devices", if (roster.isNotEmpty()) "${roster.size} verified" else "Awaiting verification")
        SecurityButton("Device protection", page.busy, actions.protection)
    }
}

@Composable
private fun SigningDevices(
    page: WalletPage, security: WalletSecurityPage?, known: Boolean, refresh: () -> Unit,
) {
    SecurityPanel("Signing devices") {
        WalletFact("Payment approval rule", page.rules.summary)
        if (!known) {
            StatusText(if (page.connectionError != null) "Signing devices could not be checked."
                else "Waiting for verified device records.")
            SecurityButton("Refresh device records", page.busy, refresh)
        }
        security?.signers.orEmpty().forEach { signer ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text("Device ${signer.seat} · ${signer.label}", style = MaterialTheme.typography.titleMedium)
            QuietText(if (signer.here) "This device" else if (known) "Verified signing share" else "Verification pending")
            if (!signer.here && known) {
                val report = signer.report
                QuietText(if (report == null) "Recovery status not reported"
                    else "Zcash · ${report.getValue(BackupChain.Zcash).reported}")
                report?.get(BackupChain.Solana)?.takeUnless { it == BackupProgress.Missing }?.let {
                    QuietText("Solana · ${it.reported}")
                }
            }
        }
        if (known) {
            if (page.rules.devices > 1) {
                QuietText("Other devices report their own progress. Check their files on the devices that hold those shares.")
            }
            SecurityButton("Refresh device records", page.busy, refresh)
        }
    }
}

@Composable
private fun RecoveryAccess(page: WalletPage, security: WalletSecurityPage?, actions: WalletSecurityActions) {
    SecurityPanel("Recovery access") {
        if (security == null) QuietText("Open the wallet’s recovery tools to save or check a file.")
        security?.local?.forEach { (chain, status) -> SecurityFact(chain.label, status.local) }
        if (security?.solanaPending == true) QuietText("Solana recovery status is waiting for address verification.")
        QuietText("Keep each file and its passphrase separately. A file check shows that the selected copy opens and matches this device’s share.")
        val canCheck = page.setup.wallet != null
        SecurityButton("Save a recovery file", page.busy || !canCheck || page.connectionError != null, actions.recovery)
        SecurityButton("Check recovery file", page.busy || !canCheck, actions.check)
        if (security?.reportFailed == true) {
            StatusText("This device’s backup progress report could not be sent.")
            SecurityButton("Retry progress report", page.busy, actions.retryReport)
        }
        SecurityButton("View payment approvals", page.busy, actions.approvals)
    }
}

@Composable
private fun DeviceLossCheck(page: WalletPage, security: WalletSecurityPage?, known: Boolean) {
    var expanded by remember(page.walletGroup) { mutableStateOf(false) }
    var unavailable by remember(page.walletGroup, page.rules) { mutableStateOf(emptySet<Int>()) }
    SecurityPanel("Device loss") {
        SecurityButton(if (expanded) "Hide device loss check" else "Check after losing a device", false) {
            expanded = !expanded
        }
        if (!expanded) return@SecurityPanel
        if (!known || security == null) {
            StatusText("The estimate resumes when the signing devices can be verified.")
            return@SecurityPanel
        }
        QuietText("Mark unavailable devices. This estimate assumes you can use every remaining device.")
        security.signers.forEach { signer ->
            val selected = signer.seat in unavailable
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .toggleable(selected, role = Role.Checkbox) {
                    unavailable = if (it) unavailable + signer.seat else unavailable - signer.seat
                }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DeviceLossMark(selected)
                Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                    Text("Device ${signer.seat} · ${signer.label}", style = MaterialTheme.typography.bodyMedium)
                    QuietText(if (selected) "Unavailable" else "Available")
                }
            }
        }
        val remaining = checkNotNull(security.remaining(unavailable))
        val required = page.rules.approvals
        StatusText(if (remaining >= required) "The remaining devices could meet the approval rule."
            else "Too few devices to meet the approval rule.")
        QuietText("$remaining available in this scenario · $required required")
        if (remaining < required) QuietText("Restore a share from its recovery file or regain access to another signing device.")
    }
}

@Composable
private fun DeviceLossMark(selected: Boolean) {
    val palette = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(3.dp)
    Box(Modifier.size(20.dp).background(if (selected) palette.primary else Color.Transparent, shape)
        .border(1.dp, if (selected) palette.primary else palette.outline, shape)
        .clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        if (selected) Text("✓", color = palette.onPrimary, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun CheckRecoveryScreen(page: WalletPage, check: (Uri, String) -> Unit, clear: () -> Unit) {
    var selected by remember(page.walletGroup) { mutableStateOf<Uri?>(null) }
    var passphrase by remember(page.walletGroup) { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selected = uri
            passphrase = ""
            clear()
        }
    }
    ScreenTitle("Check recovery file")
    SecurityPanel("Saved recovery file") {
        WalletFact("Wallet", page.walletName)
        WalletFact("Network", page.rules.network.label)
        (page.walletSigningSeat ?: page.fileSetup?.seat)?.let { WalletFact("Signing device", "Device $it") }
        QuietText("Reopen the encrypted file using its separate passphrase. The check compares it with this device’s signing share.")
        if (page.fileSetup == null) QuietText("Other signing devices receive a progress report. Zigs opens the file and passphrase here.")
        SecurityButton(if (selected == null) "Choose a recovery file" else "Choose another file", page.busy) {
            picker.launch(arrayOf("*/*"))
        }
        if (selected != null) StatusText("Recovery file selected")
        WalletField(passphrase, { passphrase = it }, "Recovery passphrase", page.busy, KeyboardType.Password, secret = true)
        WalletAction(if (page.busy) "Checking file…" else "Check saved file",
            enabled = selected != null && passphrase.isNotEmpty() && !page.busy) {
            val file = selected ?: return@WalletAction
            val input = passphrase
            passphrase = ""
            check(file, input)
        }
        if (page.recoveryChecked.isNotEmpty()) {
            StatusText(page.recoveryChecked.joinToString(" and ") { it.label } + " recovery file checked on this device.")
        }
    }
}

@Composable
private fun SecurityPanel(title: String, shield: Boolean = false, content: @Composable () -> Unit) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (shield) Glyph(R.drawable.zigs_security)
                Text(title, style = MaterialTheme.typography.titleLarge)
            }
            content()
        }
    }
}

@Composable
private fun SecurityFact(label: String, value: String) {
    QuietText(label)
    Text(value, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun SecurityStatusRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        QuietText(label, Modifier.weight(1f))
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End)
    }
}

@Composable
private fun SecurityButton(label: String, busy: Boolean, action: () -> Unit) {
    WalletAction(label, primary = false, enabled = !busy, contentPadding = PaddingValues(horizontal = 10.dp), action = action)
}
