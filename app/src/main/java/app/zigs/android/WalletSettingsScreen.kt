package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal data class WalletSettingsActions(
    val appearance: (WalletAppearance) -> Unit,
    val sound: (Boolean) -> Unit,
    val description: (String) -> Unit,
    val memos: (IncomingMemoScope) -> Unit,
    val protection: () -> Unit,
    val security: () -> Unit,
    val recovery: () -> Unit,
    val connection: () -> Unit,
    val solana: (() -> Unit)?,
    val wallets: () -> Unit,
    val messageNotifications: ((Boolean) -> Unit)? = null,
    val help: (() -> Unit)? = null,
    val networkPrivacy: (() -> Unit)? = null,
    val connectedSites: (() -> Unit)? = null,
    val changeDevices: (() -> Unit)? = null,
)

@Composable
internal fun WalletSettingsScreen(page: WalletPage, device: WalletDeviceSettings, actions: WalletSettingsActions) {
    ScreenTitle("Settings")
    val ready = page.started && page.address != null && page.setup.title == "Wallet ready"
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 700.dp) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    DeviceSettingsPanel(page, device, actions)
                    SecuritySettingsPanel(page, ready, actions)
                    SettingsHelpPanel(actions.help)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    WalletSettingsPanel(page, ready, actions)
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                DeviceSettingsPanel(page, device, actions)
                SecuritySettingsPanel(page, ready, actions)
                SettingsHelpPanel(actions.help)
                WalletSettingsPanel(page, ready, actions)
            }
        }
    }
}

@Composable
private fun DeviceSettingsPanel(page: WalletPage, device: WalletDeviceSettings, actions: WalletSettingsActions) {
    val scope = rememberCoroutineScope()
    SettingsPanel("This device") {
        Text("Appearance", style = MaterialTheme.typography.titleMedium)
        WalletChoices(WalletAppearance.entries.map(WalletAppearance::label), device.appearance.ordinal,
            enabled = true, horizontalPadding = 3.dp) {
            actions.appearance(WalletAppearance.entries[it])
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(device.confirmationSound, role = Role.Switch) { enabled ->
                actions.sound(enabled)
                if (enabled) scope.launch { playWalletConfirmation() }
            }, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Confirmation sound", style = MaterialTheme.typography.titleMedium)
                QuietText("Play a soft tick when a payment confirms while the wallet is open.")
            }
            Switch(checked = device.confirmationSound, onCheckedChange = null)
        }
        if (!page.started) SettingsLink("Connection settings", actions.connection)
        if (!page.started) actions.networkPrivacy?.let { SettingsLink("Privacy & network", it, "Check a connection through Tor.") }
        actions.messageNotifications?.let { change ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .toggleable(device.messageNotifications, role = Role.Switch, onValueChange = change),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Message notifications", style = MaterialTheme.typography.titleMedium)
                    QuietText("Get a private alert while Zigs stays running. Manage permission in Android Settings.")
                }
                Switch(checked = device.messageNotifications, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun SecuritySettingsPanel(page: WalletPage, ready: Boolean, actions: WalletSettingsActions) {
    SettingsPanel("Security & recovery") {
        SettingsLink("Device protection", actions.protection,
            if (page.protection == DeviceProtection.Unlocked) "Protected by your Android screen lock."
            else "Protect the wallet with your Android screen lock.")
        if (ready) SettingsLink("Security & access", actions.security, "Signing devices and approval rules.")
        SettingsLink(if (ready) "Recovery files" else "Recover access", actions.recovery,
            if (ready) "Save or check an encrypted device backup." else "Restore a device from an encrypted backup.")
    }
}

@Composable
private fun WalletSettingsPanel(page: WalletPage, ready: Boolean, actions: WalletSettingsActions) {
    if (!ready) {
        SettingsPanel("Wallet") {
            QuietText("Open a verified wallet to see its address, approval rule and privacy settings.")
            SettingsLink("Your wallets", actions.wallets)
        }
        return
    }
    SettingsPanel("Wallet") {
        WalletFact("Name", page.walletName)
        WalletDescriptionEditor(page, actions.description)
        SettingsDisclosure("Wallet details") {
            WalletFact("Network", page.rules.network.label)
            WalletFact("Required approvals", page.rules.summary)
            WalletFact("Devices joined", "${page.setup.joined} of ${page.rules.devices}")
            if (page.connectionError == null) {
                WalletFact("Address checks", "${page.rules.devices} devices checked the wallet address.")
            }
            val address = page.address
            if (page.replacement != null) QuietText("Use the replacement wallet’s Zcash address.")
            else if (address != null) {
                QuietText("Private Zcash address")
                ExactText(address)
                CopyAction(address, "Copy address", sensitive = false)
            }
        }
        actions.solana?.let { SettingsLink("Solana account", it, "Fee accounts and sending setup.") }
        actions.changeDevices?.let { change ->
            SettingsDisclosure("Advanced wallet management") {
                val moving = page.replacement != null || page.pendingReplacement != null
                SettingsLink(if (moving) "Replacement wallet" else "Change devices", change,
                    if (moving) "Open the replacement details on Home." else "Create a wallet with a new address and approval rule.")
            }
        }
        TechnicalWalletDetails(page)
    }
    SettingsPanel("Privacy & data") {
        actions.networkPrivacy?.let { SettingsLink("Privacy & network", it, "Check a connection through Tor.") }
        actions.connectedSites?.let { SettingsLink("Connected sites", it, "Manage website access to this wallet.") }
        if (page.fileSetup == null) SettingsMemoOptions(page, actions.memos)
        SettingsDisclosure("Data providers and privacy") {
            val providers = page.providerHosts
            if (providers != null) {
                WalletFact("Zcash chain service", providers.zcash)
                WalletFact("Coordination relay", providers.relay)
            }
            QuietText("Chain services see connection details. Incoming memo retrieval also reveals which transactions pay this wallet.")
            QuietText("The relay stores encrypted wallet records and can see connection timing. Wallet members can see shared balances and payments.")
        }
    }
}

@Composable
private fun WalletDescriptionEditor(page: WalletPage, save: (String) -> Unit) {
    var editing by remember(page.walletGroup) { mutableStateOf(false) }
    var description by remember(page.walletGroup) { mutableStateOf(page.walletDescription) }
    var submitted by remember(page.walletGroup) { mutableStateOf<String?>(null) }
    LaunchedEffect(page.walletDescription, page.busy, page.error) {
        if (!page.busy && submitted != null && page.error == null && submitted == page.walletDescription) {
            editing = false
            submitted = null
        }
    }
    if (!editing) {
        SettingsLink("Wallet description", {
            description = page.walletDescription
            editing = true
        }, page.walletDescription.ifBlank { "Add a note to recognize this wallet." })
        return
    }
    WalletField(description, { description = it }, "Edit wallet description", page.busy, singleLine = false)
    QuietText("Saved in this phone’s encrypted storage.")
    if (description.length > 280) StatusText("Use up to 280 characters.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = {
            editing = false
            submitted = null
        }, enabled = !page.busy) { Text("Cancel") }
        TextButton(enabled = description.length <= 280 && !page.busy, onClick = {
            val next = description.trim()
            if (next == page.walletDescription) editing = false
            else {
                submitted = next
                save(next)
            }
        }) { Text("Save description") }
    }
}

@Composable
private fun SettingsMemoOptions(page: WalletPage, choose: (IncomingMemoScope) -> Unit) {
    SettingsDisclosure("Incoming payment memos", page.incomingMemoScope.label) {
        QuietText("To read a memo, Zigs asks the chain service for the full paying transaction. The service learns which transactions pay this wallet.")
        QuietText("Already downloaded memos stay on this device when retrieval is turned off.")
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            for (option in IncomingMemoScope.entries) {
                val selected = option == page.incomingMemoScope
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected, enabled = !page.busy, role = Role.RadioButton) { choose(option) },
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected, onClick = null, enabled = !page.busy)
                    Text(if (option == IncomingMemoScope.Off) "Turn off" else option.label,
                        style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        QuietText("Saved requests checks received payments with a matching amount. All payments also checks other incoming Zcash.")
    }
}

@Composable
private fun TechnicalWalletDetails(page: WalletPage) {
    val wallet = page.setup.wallet ?: return
    SettingsDisclosure("Technical wallet details") {
        wallet.whole("birthday")?.let { WalletFact("Created at block", it.toString()) }
        wallet.text("group_verifying_key")?.let {
            QuietText("Wallet verifying key")
            ExactText(it)
        }
        wallet.text("ufvk")?.takeIf { page.connectionError == null }?.let { key ->
            SettingsDisclosure("Viewing key") {
                QuietText("Anyone with this key can read the wallet’s private payment history and balance.")
                var revealed by remember { mutableStateOf(false) }
                WalletAction(if (revealed) "Hide viewing key" else "Show viewing key", primary = false) { revealed = !revealed }
                if (revealed) {
                    ExactText(key)
                    CopyAction(key, "Copy viewing key", sensitive = true)
                }
            }
        }
    }
}

@Composable
internal fun SettingsDisclosure(label: String, description: String? = null, content: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    SettingsLink(label, { open = !open }, description, open = open)
    if (open) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
}

@Composable
internal fun SettingsLink(label: String, action: () -> Unit, description: String? = null, open: Boolean? = null) {
    val state = if (open == null) Modifier else Modifier.semantics {
        stateDescription = if (open) "Expanded" else "Collapsed"
    }
    androidx.compose.material3.Surface(onClick = action, modifier = state, color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(label, style = MaterialTheme.typography.titleMedium)
                description?.let { QuietText(it) }
            }
            Box(Modifier.rotate(if (open == true) 90f else 0f)) {
                Glyph(R.drawable.zigs_chevronright, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun SettingsPanel(title: String, content: @Composable () -> Unit) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

@Composable
private fun SettingsHelpPanel(open: (() -> Unit)?) {
    if (open != null) SettingsPanel("About") {
        SettingsLink("Help & support", open, "Privacy examples, guides and diagnostics.")
    }
}
