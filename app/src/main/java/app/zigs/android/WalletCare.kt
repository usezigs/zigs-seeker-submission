package app.zigs.android

import app.zigs.android.seeker.SeekerLabel
import app.zigs.android.seeker.rememberSeekerRecoveryKey
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MoreScreen(
    rules: WalletRules, wallets: () -> Unit, recovery: () -> Unit, recipients: () -> Unit, chat: () -> Unit,
    protection: () -> Unit, portfolio: () -> Unit, earn: () -> Unit, security: () -> Unit, settings: () -> Unit,
    unreadMessages: Int, zcashOnly: Boolean = false,
) {
    ScreenTitle("More")
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            WalletFact("Network", rules.network.label)
            if (zcashOnly) WalletFact("Connection", "Tor")
            QuietText("Payments need ${rules.summary} to approve.")
        }
    }
    WalletAction("Settings", primary = false, icon = R.drawable.zigs_settings, action = settings)
    if (!zcashOnly) {
        WalletAction("Messages", primary = false, icon = R.drawable.zigs_people, action = chat)
        if (unreadMessages > 0) QuietText(unreadMessagesLabel(unreadMessages))
        WalletAction("Portfolio", primary = false, icon = R.drawable.zigs_portfolio, action = portfolio)
        WalletAction("Earn", primary = false, icon = R.drawable.zigs_earn, action = earn)
    }
    WalletAction("Your wallets", primary = false, action = wallets)
    WalletAction("Address book", primary = false, action = recipients)
    WalletAction("Security & access", primary = false, icon = R.drawable.zigs_security, action = security)
    WalletAction("Recovery", primary = false, action = recovery)
    WalletAction("Device protection", primary = false, action = protection)
}

@Composable
internal fun RecoveryScreen(
    page: WalletPage, prepare: (String) -> Unit, clear: () -> Unit, business: Boolean = false,
    onSaved: ((RecoveryExport) -> Unit)? = null, openCheck: (() -> Unit)? = null,
) {
    var passphrase by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val output = page.recovery
        if (uri != null && output != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        val target = context.contentResolver.openOutputStream(uri, "wt") ?: error("No file")
                        target.use { it.write(output.content.encodeToByteArray()) }
                    }.isSuccess
                }
                status = if (saved) "Recovery file saved" else "The recovery file could not be saved."
                if (saved) {
                    passphrase = ""
                    repeat = ""
                    if (onSaved == null) clear() else onSaved(output)
                }
            }
        }
    }
    if (business) {
        ScreenTitle("Back up Business access", "Save an encrypted copy of this device’s Business identity.")
        QuietText("Keep the passphrase separate. Wallet signing access has its own recovery file.")
    } else {
        ScreenTitle("Recovery", "Save an encrypted copy of this device’s wallet signing access.")
        QuietText("Keep the passphrase separate. You’ll still need enough devices to meet the wallet’s approval rule.")
    }
    val seekerKey = if (business) null else rememberSeekerRecoveryKey({ key ->
        passphrase = key
        repeat = key
        status = "Locked with your Seeker. Keep the file; only this Seeker can open it."
        prepare(key)
    }) { status = it }
    val seekerLocked = passphrase.startsWith("seeker-v1.")
    if (seekerKey != null && page.recovery == null) {
        SeekerLabel(1, "Recover with your Seeker")
        QuietText("Lock the file with Seed Vault instead of a passphrase. The file alone, or the Seeker alone, " +
            "opens nothing.")
        WalletAction("Lock with my Seeker", enabled = !page.busy, action = seekerKey)
    }
    if (!seekerLocked) {
        WalletField(passphrase, { passphrase = it }, "Recovery passphrase", page.busy, KeyboardType.Password, secret = true)
        WalletField(repeat, { repeat = it }, "Repeat passphrase", page.busy, KeyboardType.Password, secret = true)
    }
    if (passphrase.isNotEmpty() && passphrase.length < 12) QuietText("Use at least 12 characters.")
    if (page.recovery == null) {
        WalletAction("Prepare encrypted recovery file",
            enabled = !page.busy && passphrase.length >= 12 && passphrase == repeat) { prepare(passphrase) }
    } else {
        WalletAction("Save recovery file", enabled = !page.busy) {
            saveFile.launch(if (business) "zigs-business-access.zigsbackup" else "zigs-recovery.zigsbackup")
        }
    }
    status?.let { StatusText(it) }
    openCheck?.let {
        WalletAction("Check recovery file", primary = false, enabled = !page.busy && page.setup.wallet != null, action = it)
    }
}

@Composable
internal fun RestoreScreen(page: WalletPage, form: WalletForm, restore: (Uri, String, WalletForm) -> Unit,
    business: Boolean = false) {
    var selected by remember { mutableStateOf<Uri?>(null) }
    var passphrase by remember { mutableStateOf("") }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selected = it }
    if (business) ScreenTitle("Restore Business access", "Choose the encrypted Business access file.")
    else ScreenTitle("Restore from a recovery file", "Choose the encrypted file for the signing device you want to restore.")
    WalletAction(if (selected == null) "Choose a recovery file" else "Choose another file", primary = false,
        enabled = !page.busy) { filePicker.launch(arrayOf("application/octet-stream", "application/json", "*/*")) }
    if (selected != null) StatusText("Recovery file selected")
    val seekerKey = if (business) null else rememberSeekerRecoveryKey({ key ->
        selected?.let { restore(it, key, form) }
    }) { passphrase = "" }
    if (seekerKey != null) {
        WalletAction("Unlock with my Seeker", primary = false, enabled = !page.busy && selected != null, action = seekerKey)
        QuietText("Use this for a file you locked with your Seeker. Otherwise, enter its passphrase.")
    }
    WalletField(passphrase, { passphrase = it }, "Recovery passphrase", page.busy,
        KeyboardType.Password, secret = true)
    WalletAction(if (page.busy) "Checking recovery file…" else if (business) "Restore Business access" else "Restore wallet",
        enabled = !page.busy && selected != null && passphrase.isNotEmpty()) {
        selected?.let { restore(it, passphrase, form) }
    }
}

@Composable
internal fun Conversation(
    page: WalletPage, title: String, send: (String) -> Unit, review: (ZcashPaymentRequest.Ready) -> Unit,
    canRequest: Boolean = false,
) {
    var text by remember { mutableStateOf("") }
    androidx.compose.runtime.LaunchedEffect(page.messagesSent) {
        text = ""
    }
    ScreenTitle(title)
    page.messageError?.let { StatusText(it) }
    if (page.messages.isEmpty()) StatusText("No messages yet")
    else WalletPanel {
        Column {
            page.messages.forEachIndexed { index, message ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(message.sender, style = MaterialTheme.typography.labelLarge)
                    RequestMessageBody(message.text, page, verified = true, review)
                }
            }
        }
    }
    WalletField(text, { text = it }, "Message", page.busy)
    WalletAction("Send message", enabled = !page.busy && text.isNotBlank() && text.length <= conversationTextLimit) {
        send(text)
    }
    if (text.length > conversationTextLimit) StatusText("Enter a message up to 2,000 characters.")
    if (canRequest) {
        ZcashRequestAction(page, enabled = !page.busy && page.messageError == null, page.messagesSent, send)
    }
}
