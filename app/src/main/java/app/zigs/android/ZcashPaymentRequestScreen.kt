package app.zigs.android

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun ZcashRequestAction(
    page: WalletPage, enabled: Boolean, sentMessages: Long = 0, send: ((String) -> Unit)? = null,
) {
    val address = page.requestWalletAddress ?: return
    var composing by remember(address) { mutableStateOf(false) }
    WalletAction("Request a payment", primary = false, enabled = enabled) { composing = true }
    if (composing) {
        ZcashRequestComposer(page, enabled, sentMessages, { composing = false }, send)
    }
}

@Composable
private fun ZcashRequestComposer(
    page: WalletPage, enabled: Boolean, sentMessages: Long, dismiss: () -> Unit, send: ((String) -> Unit)?,
) {
    var amount by remember { mutableStateOf("") }
    var memo by remember { mutableStateOf("") }
    var uri by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var awaiting by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(sentMessages, page.busy, page.error) {
        val before = awaiting ?: return@LaunchedEffect
        if (sentMessages > before) dismiss()
        else if (!page.busy && page.error != null) {
            awaiting = null
            error = page.error
        }
    }
    val editing = enabled && awaiting == null
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Request a payment") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                WalletFact("Pay to", page.walletName)
                WalletFact("Network", page.rules.network.label)
                val link = uri
                if (link == null) {
                    WalletField(amount, {
                        amount = it
                        error = null
                    }, "Amount in ZEC, optional", !editing, KeyboardType.Decimal)
                    WalletField(memo, {
                        memo = it
                        error = null
                    }, "Memo, optional", !editing)
                    QuietText("Leave the amount blank to let the payer choose.")
                    QuietText(if (send == null) "Anyone with the request can read the address, amount and memo."
                        else "Anyone with the conversation link can read the address, amount and memo.")
                    error?.let { StatusText(it) }
                } else {
                    WalletFact("Amount", if (amount.isBlank()) "The payer chooses the amount" else formatZec(zatoshi(amount)))
                    CopyAction(link, "Copy request", sensitive = true)
                    val context = LocalContext.current
                    WalletAction("Share request", primary = false) {
                        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                        context.startActivity(Intent.createChooser(share, null))
                    }
                }
            }
        },
        confirmButton = {
            if (uri != null) TextButton(onClick = dismiss) { Text("Done") }
            else TextButton(enabled = editing, onClick = {
                runCatching { createZcashPaymentRequest(page, amount, memo) }.fold(onSuccess = { request ->
                    if (send == null) uri = request
                    else if (request.length <= conversationTextLimit) {
                        awaiting = sentMessages
                        error = null
                        send(request)
                    } else error = "Shorten the memo so the request fits in a message."
                }, onFailure = { error = it.message ?: "The request could not be created." })
            }) { Text(if (send == null) "Create request" else "Send request") }
        },
        dismissButton = { if (uri == null) TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun RequestMessageBody(
    text: String, page: WalletPage, verified: Boolean, review: (ZcashPaymentRequest.Ready) -> Unit,
) {
    val request = remember(text, page.rules.network) { readZcashPaymentRequest(text, page.rules.network) }
    if (request == null) Text(text, style = MaterialTheme.typography.bodyLarge)
    else RequestCard(request, page, verified, inSend = false, review = review)
}

@Composable
internal fun RequestCard(
    request: ZcashPaymentRequest, page: WalletPage, verified: Boolean, inSend: Boolean,
    recipientLimit: Int? = null, replacementNote: String? = null, review: ((ZcashPaymentRequest.Ready) -> Unit)? = null,
) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Payment request", style = MaterialTheme.typography.titleMedium)
            when (request) {
                is ZcashPaymentRequest.Invalid -> StatusText("This request cannot be used. " +
                    request.reason.replaceFirstChar { it.uppercase() }.trimEnd('.') + ".")
                is ZcashPaymentRequest.Ready -> {
                    WalletFact("Network", request.network.label)
                    RequestRecipients(request.recipients)
                    if (request.recipients.any { it.normalized?.startsWith(request.network.addressPrefix) == false }) {
                        QuietText("Public Zcash recipients and their amounts are visible on chain.")
                    }
                    replacementNote?.let { QuietText(it) }
                    if (!verified) QuietText("Check the amount and address with the sender before paying.")
                    val blocked = remember(request, page.requestWalletAddress, page.rules.network,
                        page.publicZec?.identity?.address, recipientLimit) {
                        request.reviewBlocker(page) ?: "A payment can have up to eight recipients."
                            .takeIf { recipientLimit != null && request.recipients.size > recipientLimit }
                    }
                    blocked?.let { StatusText(it) }
                    if (review != null) WalletAction(if (inSend) "Use request details" else "Review in Send",
                        enabled = blocked == null && !page.busy) { review(request) }
                }
            }
            if (!inSend) CopyAction(request.uri, "Copy request", sensitive = true)
        }
    }
}

@Composable
internal fun PastedZcashRequestPreview(
    page: WalletPage, request: ZcashPaymentRequest?, recipientLimit: Int, replacementNote: String,
    apply: ((List<RecipientForm>) -> Unit)? = null,
) {
    if (request == null) StatusText("Paste a complete payment request link.")
    else RequestCard(request, page, verified = false, inSend = true, recipientLimit = recipientLimit,
        replacementNote = replacementNote, review = apply?.let { use -> { parsed ->
            use(parsed.recipients.map(ZcashRequestRecipient::form))
        } })
}

@Composable
private fun RequestRecipients(recipients: List<ZcashRequestRecipient>) {
    if (recipients.size > 1 && recipients.all { it.amount != null }) {
        WalletFact("Total", formatZec(recipients.sumOf { checkNotNull(it.amount) }))
    }
    recipients.forEachIndexed { index, recipient ->
        if (recipients.size > 1) Text("Recipient ${index + 1}", style = MaterialTheme.typography.labelLarge)
        WalletFact("Amount", recipient.amount?.let(::formatZec) ?: "The payer chooses the amount")
        val address = recipient.address
        ExactText(if (address.length > 27) address.take(12) + "…" + address.takeLast(10) else address)
        if (recipient.label != null || recipient.message != null) {
            QuietText("Details from the sender")
            recipient.label?.let { WalletFact("Name", requestDisplayText(it)) }
            recipient.message?.let { WalletFact("Message", requestDisplayText(it)) }
        }
        recipient.memo?.let { WalletFact("Memo", requestDisplayText(it)) }
    }
}

@Composable
internal fun ImportPaymentRequest(
    page: WalletPage, hasZcashDraft: Boolean, useZcash: (ZcashPaymentRequest.Ready) -> Unit,
    solanaDrafts: PrivateSolanaSendFields, useSolana: (PrivateSolanaPaymentInput) -> Unit,
    openLink: ((TrackedZcashRequest) -> Unit)?, acceptsPrivateSolana: Boolean = true,
) {
    var open by remember(page.walletGroup) { mutableStateOf(false) }
    TextButton(onClick = { open = true }, enabled = !page.busy) { Text("Open payment request") }
    if (!open) return
    var input by remember { mutableStateOf("") }
    var zcash by remember { mutableStateOf<ZcashPaymentRequest?>(null) }
    var solana by remember { mutableStateOf<PrivateSolanaPaymentLink?>(null) }
    var error by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { open = false }, title = { Text("Open payment request") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (hasZcashDraft && zcash is ZcashPaymentRequest.Ready) {
                QuietText("This opens a separate payment form. You can return to your saved Send draft later.")
            }
            WalletField(input, {
                input = it
                zcash = null
                solana = null
                error = false
            }, "Payment request link", page.busy, KeyboardType.Uri)
            if (error) StatusText("Paste a complete payment request link.")
            zcash?.let { parsed ->
                RequestCard(parsed, page, verified = false, inSend = true) {
                    useZcash(it)
                    open = false
                }
            }
            solana?.let { parsed ->
                PrivateSolanaRequestCard(parsed, page, solanaDrafts, acceptsPrivateSolana) {
                    useSolana(it)
                    open = false
                }
            }
        }
    }, confirmButton = {
        if (zcash == null && solana == null) TextButton(enabled = input.isNotBlank() && !page.busy, onClick = {
            solana = readPrivateSolanaPaymentRequest(input)
            zcash = readZcashPaymentRequest(input, page.rules.network)
            if (zcash == null && solana == null && openLink != null) {
                runCatching { TrackedZcashRequest.fromLink(input).apply { requireShieldedAddress() } }
                    .onSuccess {
                        open = false
                        openLink(it)
                    }
                    .onFailure { error = true }
            } else if (zcash == null && solana == null) error = true
        }) { Text("Check request") }
    }, dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } })
}

@Composable
internal fun PrivateSolanaRequestCard(request: PrivateSolanaPaymentLink, page: WalletPage,
    drafts: PrivateSolanaSendFields, acceptsPrivateSolana: Boolean, use: (PrivateSolanaPaymentInput) -> Unit,
) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Private Solana payment request", style = MaterialTheme.typography.titleMedium)
            when (request) {
                is PrivateSolanaPaymentLink.Invalid -> StatusText(request.reason)
                is PrivateSolanaPaymentLink.Ready -> PrivateSolanaRequestDetails(request, page, drafts, acceptsPrivateSolana, use)
            }
        }
    }
}

@Composable
private fun PrivateSolanaRequestDetails(request: PrivateSolanaPaymentLink.Ready, page: WalletPage,
    drafts: PrivateSolanaSendFields, acceptsPrivateSolana: Boolean, use: (PrivateSolanaPaymentInput) -> Unit,
) {
    val assets = listOf(ReceiveAsset.Sol, ReceiveAsset.Usdc)
    var chosen by remember(request) { mutableStateOf<ReceiveAsset?>(null) }
    val input = request.input(chosen)
    val blocked = request.reviewBlocker(page) ?: "Open a private Solana wallet on ${request.mode.networkLabel} to review this request."
        .takeUnless { acceptsPrivateSolana }
    WalletFact("Network", request.mode.networkLabel)
    WalletFact("Amount", request.amount + (request.asset ?: chosen)?.let { " ${it.label}" }.orEmpty())
    QuietText("Recipient")
    ExactText(request.receiver.take(12) + "…" + request.receiver.takeLast(10))
    if (request.asset == null) {
        QuietText("This link does not name an asset. Confirm SOL or USDC with the sender.")
        ComposerChoices("Requested asset", assets.map { it.label }, assets.indexOf(chosen), !page.busy) {
            chosen = assets[it]
        }
        if (chosen != null && input == null) StatusText("The amount is invalid for ${chosen?.label}.")
    } else QuietText("Check the amount and address with the sender before paying.")
    if (input != null) {
        val prior = drafts.copy(asset = input.asset).current
        if (prior.recipient.isNotBlank() || prior.amount.isNotBlank()) {
            QuietText("Using these details replaces your current ${input.asset} draft.")
        }
    }
    blocked?.let { StatusText(it) }
    if (input != null) WalletAction("Use request details", enabled = blocked == null && !page.busy) {
        if (acceptsPrivateSolana && request.reviewBlocker(page) == null) use(input)
    }
}
