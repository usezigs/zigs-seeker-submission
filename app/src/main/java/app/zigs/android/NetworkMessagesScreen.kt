package app.zigs.android

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun NetworkMessagesScreen(
    page: WalletPage, wallet: WalletViewModel, open: () -> Unit, chat: () -> Unit,
    fundFromWallet: (ZcashPaymentRequest.Ready) -> Unit,
) {
    WalletChoices(listOf("Chat", "Network messages"), 1, !page.busy, Role.Tab) { if (it == 0) chat() }
    val account = page.networkMessages
    val selected = account?.contacts?.firstOrNull { it.contact.index == page.networkMessageContact }
    if (!page.networkMessagesLoaded) {
        ScreenTitle("Zcash messaging account")
        if (page.error == null) StatusText("Opening the messaging account…")
        else WalletAction("Try again", primary = false, enabled = !page.busy, action = open)
    } else if (account == null) {
        NetworkMessageSetup(page.busy, wallet::createNetworkMessageAccount, wallet::restoreNetworkMessageAccount)
    } else if (selected != null) {
        NetworkMessageConversation(page, account, selected, wallet)
    } else {
        ScreenTitle("Zcash messaging account", account.network.label)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 700.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        NetworkMessageAccountDetails(page, account, wallet, fundFromWallet)
                    }
                    Column(Modifier.weight(1f)) { NetworkMessageInbox(page, account, wallet) }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    NetworkMessageAccountDetails(page, account, wallet, fundFromWallet)
                    NetworkMessageInbox(page, account, wallet)
                }
            }
        }
    }
}

@Composable
private fun NetworkMessageSetup(
    busy: Boolean, create: (WalletNetwork) -> Unit, restore: (Uri, String) -> Unit,
) {
    var network by remember { mutableStateOf(WalletNetwork.Testnet) }
    var selected by remember { mutableStateOf<Uri?>(null) }
    var passphrase by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selected = it }
    ScreenTitle("A separate account for your messages",
        "Network messages use shielded Zcash memos. This account pays their network fees.")
    SettingsPanel("Zcash messaging account") {
        QuietText("This account uses one signing key. Whoever can use that key can spend its funds. Save an encrypted recovery file before funding it.")
        ChooseNetwork(network) { network = it }
        if (network == WalletNetwork.Mainnet) StatusText("Zcash Mainnet uses real funds and network fees.")
        WalletAction("Create account", enabled = !busy) { create(network) }
        WalletAction("Restore messaging account", enabled = !busy, primary = false) { picker.launch(arrayOf("*/*")) }
        selected?.let { file ->
            WalletField(passphrase, { passphrase = it }, "Recovery file passphrase", busy,
                KeyboardType.Password, secret = true)
            WalletAction("Open recovery file", enabled = !busy && passphrase.isNotEmpty()) { restore(file, passphrase) }
        }
    }
}

@Composable
private fun NetworkMessageAccountDetails(
    page: WalletPage, account: NetworkMessagesView, wallet: WalletViewModel,
    fundFromWallet: (ZcashPaymentRequest.Ready) -> Unit,
) {
    SettingsPanel("Account & funding") {
        QuietText("This account pays its own fees and uses one key on this device.")
        WalletFact("Available for fees", account.spendable?.let(::formatZec) ?: "Waiting for sync")
        account.pending?.takeIf { it > 0 }?.let { WalletFact("Awaiting confirmations", formatZec(it)) }
        account.spendable?.takeIf { it > 1_000_000 }?.let {
            StatusText("The account holds more than 0.01 ZEC. Whoever controls this device can spend it.")
        }
        WalletFact("Sync", account.scan)
        WalletAction("Refresh account", enabled = !page.busy, primary = false, action = wallet::refreshNetworkMessages)
        SettingsDisclosure("Public account address") {
            ExactText(account.publicAddress)
            ReceiveQr(account.publicAddress, "Messaging account address QR code")
            CopyAction(account.publicAddress, "Copy account address", sensitive = false)
            QuietText("Anyone who knows this address can pay it or write to it. Its memos appear under Other messages.")
        }
        NetworkMessageFunding(page, account, wallet, fundFromWallet)
    }
    SettingsPanel("Backup & privacy") {
        NetworkMessageBackup(page, account, wallet)
        SettingsDisclosure("Incoming message retrieval", if (account.readMemos) "On" else "Off") {
            QuietText("To read messages, Zigs asks the chain service for each full paying transaction. The service learns which transactions pay this account. Turning retrieval off keeps memos already downloaded.")
            WalletAction(if (account.readMemos) "Turn off message retrieval" else "Enable message retrieval",
                enabled = !page.busy, primary = false) { wallet.setNetworkMessageMemoReading(!account.readMemos) }
        }
        RemoveNetworkMessageAccount(page, account, wallet::removeNetworkMessageAccount)
    }
}

@Composable
private fun NetworkMessageFunding(page: WalletPage, account: NetworkMessagesView, wallet: WalletViewModel,
    fundFromWallet: (ZcashPaymentRequest.Ready) -> Unit) {
    SettingsDisclosure("Fund the account") {
        var amount by remember(account.publicAddress) { mutableStateOf("0.003") }
        WalletField(amount, { amount = it; wallet.clearNetworkMessageFunding() },
            "Amount in ZEC", page.busy, KeyboardType.Decimal)
        QuietText("The funding request uses three outputs so different notes can pay separate message fees. Incoming funds need three confirmations.")
        WalletAction("Create funding request", enabled = !page.busy && amount.isNotBlank(), primary = false) {
            wallet.prepareNetworkMessageFunding(amount)
        }
        page.networkMessageFunding?.let { uri ->
            CopyAction(uri, "Copy funding request", sensitive = false)
            val request = readZcashPaymentRequest(uri, account.network) as? ZcashPaymentRequest.Ready
            if (request != null && request.reviewBlocker(page) == null) {
                WalletAction("Review in Send", enabled = !page.busy) { fundFromWallet(request) }
            } else QuietText("Pay the request from a wallet on ${account.network.label}.")
        }
    }
}

@Composable
private fun NetworkMessageBackup(page: WalletPage, account: NetworkMessagesView, wallet: WalletViewModel) {
    SettingsDisclosure("Back up account", if (account.backupSaved) "Recovery file saved" else "Save a recovery file") {
        var passphrase by remember { mutableStateOf("") }
        var repeated by remember { mutableStateOf("") }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { file ->
            if (file != null) wallet.saveNetworkMessageArchive(file) else wallet.clearNetworkMessageArchive()
        }
        QuietText("The encrypted file holds this account’s key and contacts. Keep its passphrase separately.")
        if (page.networkMessageArchive == null) {
            WalletField(passphrase, { passphrase = it }, "New passphrase", page.busy, KeyboardType.Password, secret = true)
            WalletField(repeated, { repeated = it }, "Repeat passphrase", page.busy, KeyboardType.Password, secret = true)
            WalletAction("Prepare encrypted file", enabled = !page.busy && passphrase.length >= 12 && passphrase == repeated) {
                wallet.prepareNetworkMessageArchive(passphrase)
                passphrase = ""
                repeated = ""
            }
        } else WalletAction("Save recovery file", enabled = !page.busy) {
            picker.launch("zigs-personal-${account.network.wire}.zigsbackup")
        }
    }
}

@Composable
private fun RemoveNetworkMessageAccount(page: WalletPage, account: NetworkMessagesView, remove: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    WalletAction("Remove account", enabled = !page.busy, primary = false) { confirm = true }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Remove this messaging account?") },
        text = { Text(if (account.backupSaved) "Use the encrypted recovery file and passphrase to regain access."
            else "There is no recorded backup. Removing the account can permanently lose access to its funds and messages.") },
        confirmButton = { TextButton(onClick = { confirm = false; remove() }) { Text("Remove account") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

@Composable
private fun NetworkMessageInbox(page: WalletPage, account: NetworkMessagesView, wallet: WalletViewModel) {
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(page.networkMessageContact) {
        if (page.networkMessageContact != null) adding = false
    }
    SettingsPanel("Network messages") {
        QuietText("Memos are permanent on the network. A reply address shows where a message arrived. Anyone who knows it can write to it.")
        for (address in account.contacts) {
            PaymentListRow(address.contact.name, "Unverified contact", !page.busy) {
                wallet.selectNetworkMessageContact(address.contact.index)
            }
        }
        if (page.networkMessageAccess == NetworkMessageAccess.Allowed) {
            WalletAction("Add contact", enabled = !page.busy && account.scan == "Up to date") { adding = true }
            if (account.scan != "Up to date") QuietText("Wait for the account to finish syncing before adding a contact.")
        } else NetworkMessageAccessNote(page, wallet::refreshNetworkMessageAccess)
        val contacts = account.contacts.mapTo(hashSetOf()) { it.contact.index }
        SettingsDisclosure("Other messages") {
            NetworkMessageRows(account.inbox.filter { it.index !in contacts })
        }
        if (!account.readMemos && account.inbox.isEmpty()) QuietText("Enable message retrieval to read incoming memos.")
    }
    if (adding) NewNetworkMessageContact(page, { adding = false }, wallet::addNetworkMessageContact)
}

@Composable
internal fun NetworkMessageRows(rows: List<NetworkMessage>) {
    if (rows.isEmpty()) QuietText("No messages yet.")
    for (row in rows.take(50)) {
        SelectionContainer { Text(row.text ?: "Memo is not text", style = MaterialTheme.typography.bodyMedium) }
        QuietText(if (row.confirmed) "Unverified sender · Block ${row.height}" else "Unverified sender · Awaiting confirmations")
    }
}
