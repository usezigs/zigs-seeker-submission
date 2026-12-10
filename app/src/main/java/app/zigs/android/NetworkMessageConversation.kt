package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun NetworkMessageAccessNote(page: WalletPage, check: () -> Unit) {
    val access = page.networkMessageAccess ?: NetworkMessageAccess.Unavailable
    StatusText(access.hint)
    WalletAction("Check message access", enabled = !page.busy, primary = false, action = check)
}

@Composable
internal fun NewNetworkMessageContact(page: WalletPage, close: () -> Unit, save: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = { if (!page.busy) close() }, title = { Text("Add a network contact") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                WalletField(name, { name = it }, "Contact name", page.busy)
                WalletField(address, { address = it }, "Shielded Zcash address", page.busy, KeyboardType.Uri)
                QuietText("Check the full address with your contact. Zigs makes a separate reply address to share with them.")
                page.error?.let { StatusText(it) }
            }
        }, dismissButton = { TextButton(onClick = close, enabled = !page.busy) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = { save(name, address) }, enabled = !page.busy && name.isNotBlank() && address.isNotBlank()) {
                Text("Add contact")
            }
        })
}

@Composable
internal fun NetworkMessageConversation(page: WalletPage, account: NetworkMessagesView, entry: NetworkMessageAddress,
    wallet: WalletViewModel) {
    val contact = entry.contact
    var text by remember(contact.index) { mutableStateOf("") }
    LaunchedEffect(page.networkMessagesSent) { text = "" }
    ScreenTitle(contact.name, "${account.network.label} · Unverified contact")
    SettingsPanel("Reply address") {
        QuietText("Share this reply address with your contact. Anyone who knows it can write here.")
        ExactText(entry.reply)
        CopyAction(entry.reply, "Copy reply address", sensitive = false)
        SettingsDisclosure("Contact’s receiving address") {
            ExactText(contact.address)
            CopyAction(contact.address, "Copy contact address", sensitive = false)
        }
        WalletAction("Account & funding", enabled = !page.busy, primary = false) { wallet.selectNetworkMessageContact(null) }
    }
    SettingsPanel("Conversation") {
        NetworkMessageTimeline(account, contact.index)
        if (page.networkMessageAccess != NetworkMessageAccess.Allowed) NetworkMessageAccessNote(page, wallet::refreshNetworkMessageAccess)
        else NetworkMessageComposer(page, account, contact.index, text, { text = it }, wallet::prepareNetworkMessage)
    }
    page.networkMessageReview?.let {
        NetworkMessageReviewDialog(it, page.busy, page.error, wallet::clearNetworkMessageReview, wallet::sendNetworkMessage)
    }
}

private data class NetworkMessageLine(val time: Long, val text: String, val caption: String)

@Composable
private fun NetworkMessageTimeline(account: NetworkMessagesView, index: Long) {
    var shown by rememberSaveable(index) { mutableIntStateOf(100) }
    val incoming = account.inbox.filter { it.index == index }.map {
        NetworkMessageLine(it.estimatedAt ?: 0L, it.text ?: "Memo is not text",
            if (it.confirmed) "Unverified sender · Block ${it.height}" else "Unverified sender · Awaiting confirmations")
    }
    val outgoing = account.sent.filter { it.message.index == index }.map {
        NetworkMessageLine(it.message.recordedAt, it.message.text,
            "From this device · ${it.delivery.label} · Fee ${formatZec(it.message.fee)}")
    }
    val lines = (incoming + outgoing).sortedBy(NetworkMessageLine::time)
    if (lines.isEmpty()) QuietText("No messages yet.")
    if (lines.size > shown) WalletAction("Show earlier messages", primary = false) { shown += 100 }
    for (line in lines.takeLast(shown)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SelectionContainer { Text(line.text, style = MaterialTheme.typography.bodyMedium) }
            QuietText(line.caption)
        }
    }
    if (account.sent.any { it.message.index == index && it.delivery == NetworkMessageDelivery.Unverified }) {
        QuietText("The chain service did not verify submission. The message may still arrive.")
    }
}

@Composable
private fun NetworkMessageComposer(page: WalletPage, account: NetworkMessagesView, index: Long, text: String,
    edit: (String) -> Unit, review: (Long, String) -> Unit) {
    val block = when {
        account.scan != "Up to date" -> "Wait for the account to finish syncing."
        account.sent.any { it.delivery.holdsFunds } -> "A message is waiting for its chain result."
        (account.spendable ?: 0) < 10_000 -> "Available funds must cover the network fee. Incoming funds need three confirmations."
        text.length > conversationTextLimit -> "Use up to 2,000 characters."
        else -> null
    }
    WalletField(text, edit, "Message", page.busy, singleLine = false)
    QuietText("The recipient receives 0 ZEC. The message is permanent and this account pays the fee.")
    block?.let { StatusText(it) }
    WalletAction("Review message and fee", enabled = !page.busy && block == null && text.isNotBlank()) {
        review(index, text)
    }
}

@Composable
internal fun NetworkMessageReviewDialog(review: NetworkMessageReview, busy: Boolean, error: String?, close: () -> Unit,
    send: (NetworkMessageReview) -> Unit) {
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("Review network message") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                NetworkReviewFact("Network", review.network.label)
                NetworkReviewFact("Contact", review.contact.name)
                NetworkReviewFact("Network fee", formatZec(review.fee))
                NetworkReviewFact("Recipient receives", "0 ZEC")
                NetworkReviewFact("Message parts", review.parts.toString())
                QuietText("Recipient address")
                ExactText(review.contact.address)
                Text(review.text)
                QuietText("This device signs with the messaging key. The proof can take about a minute.")
                error?.let { StatusText(it) }
            }
        }, dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("Cancel") } },
        confirmButton = {
            Button(onClick = { send(review) }, enabled = !busy) {
                Text(if (busy) "Sending…" else "Send network message")
            }
        })
}

@Composable
private fun NetworkReviewFact(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End)
    }
}
