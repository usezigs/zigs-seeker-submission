package app.zigs.android

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ContactList(
    page: WalletPage, walletChat: (() -> Unit)?, open: (String) -> Unit, create: () -> Unit, join: () -> Unit,
    openPayment: (String) -> Unit, openWallet: (String) -> Unit,
    networkMessages: (() -> Unit)? = null,
) {
    var search by remember { mutableStateOf("") }
    val query = search.trim()
    val visible = page.contacts.filter { it.title.contains(query, ignoreCase = true) }
    val otherWallets = page.wallets.filter { it.id != page.walletGroup && page.unreadWallets.containsKey(it.id) }
    val wallets = otherWallets.filter { it.name.contains(query, ignoreCase = true) }
    val showActiveWallet = walletChat != null && page.walletName.contains(query, ignoreCase = true)
    ScreenTitle("Messages")
    networkMessages?.let { openNetwork ->
        WalletChoices(listOf("Chat", "Network messages"), 0, !page.busy, Role.Tab) {
            if (it == 1) openNetwork()
        }
    }
    if (page.contacts.isNotEmpty() || otherWallets.isNotEmpty() || walletChat != null) {
        WalletField(search, { search = it }, "Search conversations", page.busy)
    }
    if (wallets.isNotEmpty() || showActiveWallet) {
        Text("Wallet conversations", style = MaterialTheme.typography.titleMedium)
        WalletPanel {
            Column {
                if (walletChat != null && showActiveWallet) {
                    MessageConversationRow(page.walletName, page.activeWalletUnread.wallet, !page.busy, walletChat)
                }
                wallets.forEachIndexed { index, wallet ->
                    if (showActiveWallet || index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    val unread = checkNotNull(page.unreadWallets[wallet.id])
                    MessageConversationRow(wallet.name, unread.wallet + unread.payments.values.sum(), !page.busy) {
                        openWallet(wallet.id)
                    }
                }
            }
        }
    }
    val discussions = page.payments.filter { page.activeWalletUnread.payments.containsKey(it.review.id) }
    if (discussions.isNotEmpty() && query.isEmpty()) {
        Text("Payment discussions", style = MaterialTheme.typography.titleMedium)
        WalletPanel {
            Column {
                discussions.forEachIndexed { index, payment ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    MessageConversationRow(formatZec(payment.review.amount),
                        page.activeWalletUnread.payments[payment.review.id] ?: 0, !page.busy) {
                        openPayment(payment.review.id)
                    }
                }
            }
        }
    }
    Text("Direct chats", style = MaterialTheme.typography.titleMedium)
    if (visible.isEmpty()) StatusText(if (search.isBlank()) "Start a direct chat with a private link."
        else "No matching direct chats.")
    if (visible.isNotEmpty()) WalletPanel {
        Column {
            visible.forEachIndexed { index, contact ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                MessageConversationRow(contact.title, contact.unread, !page.busy) { open(contact.id) }
            }
        }
    }
    page.directError?.let { StatusText(it) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WalletAction("New chat", Modifier.weight(1f), enabled = !page.busy, action = create)
        WalletAction("Join chat", Modifier.weight(1f), enabled = !page.busy, primary = false, action = join)
    }
}

@Composable
private fun MessageConversationRow(title: String, unread: Int, enabled: Boolean, open: () -> Unit) {
    PaymentListRow(title, if (unread > 0) unreadMessagesLabel(unread) else "", enabled, open)
}

@Composable
internal fun ContactEntry(
    joining: Boolean, busy: Boolean, prefilled: String, onContinue: (String, String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var link by remember(prefilled) { mutableStateOf(prefilled) }
    ScreenTitle(if (joining) "Join a chat" else "New direct chat",
        if (joining) "Use the private link your contact shared." else "Create a private link to share with one person.")
    if (joining) WalletField(link, { link = it }, "Contact link", busy, KeyboardType.Uri, secret = true)
    WalletField(name, { name = it }, "Your name (optional)", busy)
    WalletAction(if (joining) "Join chat" else "Create invite link",
        enabled = !busy && (link.isNotBlank() || !joining) && name.length <= 40) {
        onContinue(link, name)
    }
}

@Composable
internal fun ContactConversation(
    page: WalletPage, chat: DirectConversation, send: (String) -> Unit, leave: (String) -> Unit,
    review: (ZcashPaymentRequest.Ready) -> Unit,
) {
    var text by remember(chat.id) { mutableStateOf("") }
    var confirmLeave by remember(chat.id) { mutableStateOf(false) }
    var shown by remember(chat.id) { mutableIntStateOf(100) }
    LaunchedEffect(page.directMessagesSent) { text = "" }
    ScreenTitle(chat.title)
    (page.directError ?: chat.warning)?.let { StatusText(it) }
    chat.invitation?.let { ShareContact(it) }
    if (chat.messages.isEmpty()) {
        if (page.directError == null) StatusText("No messages yet")
    } else {
        if (chat.messages.size > shown) WalletAction("Show earlier messages", primary = false) { shown += 100 }
        ContactMessages(page, chat.messages.takeLast(shown), review)
    }
    val view = LocalView.current
    WalletField(text, { text = it }, "Message", page.busy || !chat.canSend)
    WalletAction("Send message", enabled = !page.busy && chat.canSend && page.directError == null &&
        text.isNotBlank() && text.length <= conversationTextLimit) {
        ZigsHapticGrammar.tick(view)
        send(text)
    }
    if (text.length > conversationTextLimit) StatusText("Enter a message up to 2,000 characters.")
    ZcashRequestAction(page, enabled = !page.busy && chat.canSend && page.directError == null,
        page.directMessagesSent, send)
    TextButton(onClick = { confirmLeave = true }, enabled = !page.busy) { Text("Leave chat") }
    if (confirmLeave) {
        AlertDialog(onDismissRequest = { confirmLeave = false },
            title = { Text("Leave this chat?") },
            text = { Text("This device will lose access. Your contact may still have the conversation.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    leave(chat.id)
                }) { Text("Leave chat") }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Cancel") } })
    }
}

@Composable
private fun ShareContact(invitation: String) {
    val context = LocalContext.current
    Text("Invite your contact", style = MaterialTheme.typography.titleMedium)
    QuietText("Share this link privately. Anyone who has it can access the chat.")
    CopyAction(invitation, "Copy chat link", sensitive = true)
    WalletAction("Share contact link", primary = false) {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, invitation)
        context.startActivity(Intent.createChooser(intent, "Share contact link"))
    }
}

@Composable
private fun ContactMessages(page: WalletPage, messages: List<ContactMessage>, review: (ZcashPaymentRequest.Ready) -> Unit) {
    val timestamps = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        messages.forEach { message ->
            val mine = !message.incoming && message.verified
            val shape = if (mine) {
                RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 4.dp)
            } else {
                RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 4.dp, bottomEnd = 18.dp)
            }
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                Surface(
                    modifier = Modifier.widthIn(max = 310.dp),
                    shape = shape,
                    color = if (mine) colors.primaryContainer.copy(alpha = 0.55f) else colors.surfaceContainerHigh,
                    border = BorderStroke(
                        1.dp,
                        if (mine) colors.primary.copy(alpha = 0.35f) else colors.outlineVariant,
                    ),
                ) {
                    Column(
                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(message.sender, style = MaterialTheme.typography.labelLarge)
                            if (message.verified) {
                                Text(
                                    "✓ Verified",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.primary,
                                )
                            }
                        }
                        RequestMessageBody(message.text, page, message.verified, review)
                        QuietText(timestamps.format(Date(message.at)))
                    }
                }
            }
        }
    }
}
