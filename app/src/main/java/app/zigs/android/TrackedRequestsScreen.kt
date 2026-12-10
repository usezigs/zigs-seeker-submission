package app.zigs.android

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

private val requestButtonPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

internal data class TrackedRequestActions(
    val load: () -> Unit,
    val save: (TrackedZcashRequest) -> Unit,
    val receive: (TrackedZcashRequest?) -> Unit,
    val review: (TrackedZcashRequest) -> Unit,
    val chooseWallet: (SavedWallet) -> Unit,
    val receipt: (String) -> Unit,
    val readMemos: (Boolean) -> Unit = {},
)

@Composable
internal fun TrackedRequestsScreen(page: WalletPage, incoming: TrackedZcashRequest?, actions: TrackedRequestActions,
    openingPayer: String? = null,
) {
    ScreenTitle("Payment requests")
    if (incoming == null) OpenSharedRequest(page.busy, actions.receive)
    else IncomingSharedRequest(page, incoming, actions, openingPayer)
    val address = page.requestWalletAddress
    if (address == null) {
        QuietText("Open a verified wallet to create and track requests.")
        return
    }
    val composer: @Composable () -> Unit = {
        if (page.replacement == null) TrackedRequestComposer(page, address, actions.save)
        else StatusText("Use the replacement wallet to create new ZEC requests.")
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 700.dp
        if (wide) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) { composer() }
                Column(Modifier.weight(1f)) { SavedTrackedRequests(page, actions) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                composer()
                SavedTrackedRequests(page, actions)
            }
        }
    }
}

@Composable
private fun OpenSharedRequest(busy: Boolean, open: (TrackedZcashRequest) -> Unit) {
    var pasting by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    WalletAction(if (pasting) "Hide link field" else "Open a request link", Modifier.wrapContentWidth(),
        primary = false, enabled = !busy, contentPadding = requestButtonPadding) {
        pasting = !pasting
    }
    if (pasting) {
        WalletField(link, {
            link = it
            error = null
        }, "Payment request link", busy, KeyboardType.Uri)
        error?.let { StatusText(it) }
        WalletAction("Read request link", enabled = !busy && link.isNotBlank()) {
            runCatching { TrackedZcashRequest.fromLink(link).apply { requireShieldedAddress() } }
                .onSuccess(open)
                .onFailure { error = it.message ?: "This payment request could not be read." }
        }
    }
}

@Composable
private fun IncomingSharedRequest(page: WalletPage, request: TrackedZcashRequest, actions: TrackedRequestActions,
    openingPayer: String?,
) {
    RequestPanel("Received payment request") {
        WalletFact("Amount", formatZec(request.amount))
        WalletFact("Network", request.network.label)
        QuietText("Private Zcash address")
        ExactText(request.address)
        QuietText("Confirm the sender before paying.")
        val walletAddress = page.requestWalletAddress
        val own = remember(walletAddress) { walletAddress?.let(::canonicalRequestAddress) }
        val destination = remember(request) { canonicalRequestAddress(request.address) }
        val why = when {
            destination == null || !destination.startsWith(request.network.addressPrefix) ->
                "The request needs a private address on ${request.network.label}."
            openingPayer != null -> "Opening $openingPayer…"
            page.started && page.rules.network != request.network -> "Choose a wallet on ${request.network.label}."
            own == null && page.started -> "Waiting for wallet details before you can review this request."
            own == null -> "Choose a verified wallet to review this request."
            own == destination -> "A wallet cannot pay itself."
            page.replacement != null -> "Choose another wallet to review this request."
            else -> null
        }
        WalletFact("Payer wallet", openingPayer ?: if (page.started) page.walletName else "Choose a wallet")
        why?.let { StatusText(it) }
        page.wallets.filter {
            it.id != page.walletGroup && it.rules.network == request.network && it.canSwitchDirectly
        }.forEach { saved ->
            WalletAction("Open ${saved.name}", primary = false, enabled = !page.busy && openingPayer == null,
                contentPadding = requestButtonPadding) { actions.chooseWallet(saved) }
        }
        WalletAction("Review request in Send", enabled = why == null && !page.busy,
            contentPadding = requestButtonPadding) { actions.review(request) }
        WalletAction("Close received request", primary = false, enabled = !page.busy && openingPayer == null,
            contentPadding = requestButtonPadding) { actions.receive(null) }
        key(page.walletGroup, request.network, request.id) {
            ZcashVisibilityPreview(ZcashVisibilityRoute.Shielded, forRequest = true)
        }
    }
}

@Composable
private fun TrackedRequestComposer(page: WalletPage, address: String, save: (TrackedZcashRequest) -> Unit) {
    var amount by remember(address) { mutableStateOf("") }
    var acknowledged by remember(address, amount) { mutableStateOf(false) }
    var attempted by remember(address, amount) { mutableStateOf<TrackedZcashRequest?>(null) }
    var error by remember(address, amount) { mutableStateOf<String?>(null) }
    LaunchedEffect(page.trackedRequests?.saved) {
        if (attempted?.id != null && attempted?.id == page.trackedRequests?.saved) {
            amount = ""
        }
    }
    RequestPanel("Create a shielded Zcash request") {
        WalletFact("Pay to", page.walletName)
        WalletFact("Network", page.rules.network.label)
        WalletField(amount, { amount = it }, "Amount in ZEC", page.busy, KeyboardType.Decimal)
        key(page.walletGroup, page.rules.network) {
            ZcashVisibilityPreview(ZcashVisibilityRoute.Shielded, forRequest = true)
        }
        QuietText("Anyone with the link or QR can read the amount, receiving address, network and reference.")
        QuietText("Wallet members can read the saved request and check for a matching payment.")
        QuietText("Keep wallet invites and secrets out of the request.")
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(acknowledged, enabled = !page.busy, role = Role.Checkbox) { acknowledged = it },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Checkbox(checked = acknowledged, onCheckedChange = null, enabled = !page.busy)
            Text("I reviewed the fields visible before sharing", style = MaterialTheme.typography.bodyMedium)
        }
        error?.let { StatusText(it) }
        WalletAction("Create request link and QR", enabled = !page.busy && acknowledged && amount.isNotBlank(),
            contentPadding = requestButtonPadding) {
            runCatching {
                attempted ?: TrackedZcashRequest(randomBytes(16).hex(), page.rules.network, address, zatoshi(amount))
            }.onSuccess {
                attempted = it
                save(it)
            }.onFailure { error = it.message ?: "Enter a valid ZEC amount." }
        }
    }
}

@Composable
private fun SavedTrackedRequests(page: WalletPage, actions: TrackedRequestActions) {
    val saved = page.trackedRequests
    val syncAt = page.zcashBalanceAt
    val current = page.zcashHistoryCurrent && page.connectionError == null && syncAt != null &&
        nowMillis() - syncAt in 0L..60_000L
    var visible by remember(page.walletGroup) { mutableIntStateOf(20) }
    RequestPanel("Saved requests") {
        WalletAction(if (saved == null) "Load saved requests" else "Refresh saved requests",
            Modifier.wrapContentWidth(), primary = false, enabled = !page.busy,
            contentPadding = requestButtonPadding, action = actions.load)
        if (saved == null) {
            QuietText(if (page.busy) "Loading saved requests…" else "Load the requests for this wallet.")
        } else {
            val reading = page.incomingMemoScope != IncomingMemoScope.Off
            if (page.incomingMemoReading) QuietText("Incoming payment memos are enabled in Settings.")
            else {
                QuietText("Checking payment memos asks your chain service for transactions that match saved request amounts.")
                WalletAction(if (page.trackedMemoReading) "Turn off memo retrieval" else "Enable memo retrieval",
                    Modifier.wrapContentWidth(), primary = false, enabled = !page.busy, contentPadding = requestButtonPadding) {
                    actions.readMemos(!page.trackedMemoReading)
                }
            }
            if (saved.unreadable > 0) StatusText("Some request records could not be verified.")
            if (saved.requests.isEmpty() && saved.unreadable == 0) StatusText("No payment requests")
            saved.requests.take(visible).forEach { request ->
                androidx.compose.runtime.key(request.id) {
                    val settlement = request.settlement(page.received, current && reading)
                    SavedTrackedRequest(request, settlement, reading,
                        request.link(saved.origin), actions.receipt)
                }
            }
            if (saved.requests.size > visible) WalletAction("Show more requests", primary = false) { visible += 20 }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SavedTrackedRequest(
    request: TrackedZcashRequest, settlement: TrackedRequestSettlement, memoReading: Boolean,
    link: String, receipt: (String) -> Unit,
) {
    var qr by remember { mutableStateOf(false) }
    var fullLink by remember { mutableStateOf(false) }
    val context = LocalContext.current
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${formatZec(request.amount)} request", style = MaterialTheme.typography.titleMedium)
            StatusText(if (memoReading) settlement.status.label else "Payment status is unavailable while memo retrieval is off.")
            settlement.txId?.let {
                WalletAction("View receipt", Modifier.wrapContentWidth(), primary = false,
                    contentPadding = requestButtonPadding) {
                    receipt(it)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WalletAction(if (qr) "Hide QR code" else "Show QR code", Modifier.wrapContentWidth(),
                    primary = false, contentPadding = requestButtonPadding) { qr = !qr }
                CopyAction(link, "Copy link", sensitive = true, modifier = Modifier.wrapContentWidth(),
                    contentPadding = requestButtonPadding)
                WalletAction("Share link", Modifier.wrapContentWidth(), primary = false,
                    contentPadding = requestButtonPadding) {
                    val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                    context.startActivity(Intent.createChooser(share, null))
                }
                WalletAction(if (fullLink) "Hide full link" else "Show full link", Modifier.wrapContentWidth(),
                    primary = false, contentPadding = requestButtonPadding) { fullLink = !fullLink }
            }
            if (qr) ReceiveQr(link, description = "Payment request QR code")
            if (fullLink) ExactText(link)
        }
    }
}

@Composable
private fun RequestPanel(title: String, content: @Composable () -> Unit) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}
