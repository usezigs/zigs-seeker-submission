package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun PairedSolanaScreen(page: WalletPage, wallet: WalletViewModel, deposit: () -> Unit,
    showDeposit: (String) -> Unit, openHistory: (WalletActivityRecord) -> Unit, approvals: () -> Unit) {
    val identity = page.privateSolana?.privateIdentity
    ScreenTitle("Private Solana", "Solana Mainnet · Tor")
    if (identity == null) {
        var key by remember { mutableStateOf("") }
        QuietText("Enter your Solana provider key to read shielded balances. The provider can link requests made with this key.")
        WalletField(key, { key = it }, "Solana provider key", page.busy, KeyboardType.Password, secret = true)
        WalletAction(if (page.busy) "Checking provider…" else "Connect Private Solana",
            enabled = !page.busy && key.isNotBlank()) {
            wallet.connectPairedSolana(key.trim())
            key = ""
        }
        return
    }
    PrivateSolanaBalances(page.privateSolanaFunds)
    if (page.privateSolanaPrograms == SolanaProgramStatus.Unavailable) {
        StatusText("The provider could not verify the Solana programs for deposits and payments.")
        WalletAction("Check Solana network", primary = false, enabled = !page.busy, action = wallet::checkPairedSolanaPrograms)
    }
    PrivateSolanaDepositActions(page, deposit, showDeposit)
    if (page.privateSolanaPayments.any { !it.state.historyOnly }) {
        WalletAction("View approvals", primary = false, enabled = !page.busy, action = approvals)
    }
    WalletAction("Sync balances", primary = false, enabled = !page.busy && page.privateSolanaFunds !is PrivateSolanaFunds.Reading,
        action = wallet::readPrivateSolanaBalance)
    AssetContext("Shielded SOL and USDC", "Solana Mainnet")
    ReceivingAddress(identity.address, "Private Solana address")
    page.privateSolanaProving?.let {
        PrivateSolanaProvingPanel(it, page.busy, wallet::checkPrivateSolanaProving, wallet::enablePrivateSolanaProving)
    }
    WalletAction("Disconnect Solana provider", primary = false, enabled = !page.busy, action = wallet::disconnectPairedSolana)
    PrivateSolanaPaymentHistory(page, openHistory)
}

@Composable
internal fun PrivateSolanaScreen(
    page: WalletPage, wallet: WalletViewModel, recovery: () -> Unit,
    deposit: () -> Unit, showDeposit: (String) -> Unit, openHistory: (WalletActivityRecord) -> Unit, approvals: () -> Unit,
) {
    val mode = SolanaSetupMode.privateMode(page.rules.network)
    val setup = page.privateSolana
    ScreenTitle("Private Solana", mode.networkLabel)
    if (mode == SolanaSetupMode.PrivateDevnet) QuietText("Use Devnet SOL for testing.")
    QuietText("Required approvals: ${page.rules.summary}.")
    if (mode == SolanaSetupMode.PrivateMainnet) {
        QuietText("The Zigs owner holds a program upgrade key that can replace the program and move private wallet funds. The wallet’s approval rule does not restrict this key.")
    } else {
        QuietText("The pool’s upgrade and pause authorities operate separately from this wallet’s approval rule.")
    }
    QuietText("Private payments hide the amount. Deposits from a fee address show the sender and amount on chain.")
    StatusText(setup?.status ?: "Reading private Solana setup…")
    setup?.action?.let {
        WalletAction(it, enabled = !page.busy, action = wallet::enablePrivateSolana)
    }
    val identity = setup?.privateIdentity ?: return
    PrivateSolanaBalances(page.privateSolanaFunds)
    if (page.publicSolana?.identity != null) PrivateSolanaMoveActions(page, wallet, approvals)
    PrivateSolanaDepositActions(page, deposit, showDeposit)
    WalletAction("Sync balances", primary = false, enabled = !page.busy && page.privateSolanaFunds !is PrivateSolanaFunds.Reading,
        action = wallet::readPrivateSolanaBalance)
    VerifiedPrivateSolanaReceive(page, identity, wallet::checkPrivateSolanaPrograms) {
        QuietText("Share this address for private SOL payments.")
        ReceivingAddress(identity.address, "Private Solana address")
    }
    WalletFact("This device’s fee address", identity.feeAddress)
    page.privateSolanaProving?.let {
        PrivateSolanaProvingPanel(it, page.busy, wallet::checkPrivateSolanaProving, wallet::enablePrivateSolanaProving)
    }
    WalletAction("Back up this device", primary = false, enabled = !page.busy, action = recovery)
    PrivateSolanaPaymentHistory(page, openHistory)
}

private const val historyPageSize = 12

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PrivateSolanaPaymentHistory(page: WalletPage, open: (WalletActivityRecord) -> Unit) {
    val records = remember(page.privateSolanaPayments, page.privateSolanaReceipts, page.privateSolanaSendProgress,
        page.rules.network, page.publicSolana?.identity) { privateSolanaActivity(page) }
    var requested by rememberSaveable(page.walletGroup) { mutableStateOf(0) }
    val last = ((records.size - 1) / historyPageSize).coerceAtLeast(0)
    val index = requested.coerceIn(0, last)
    val start = index * historyPageSize
    val items = records.drop(start).take(historyPageSize)
    Text("Payment history", style = MaterialTheme.typography.titleLarge)
    if (!page.privateSolanaHistoryRead) StatusText("Reading private Solana receipts…")
    if (items.isEmpty()) {
        if (page.privateSolanaHistoryRead) QuietText("No private Solana payments yet.")
        return
    }
    if (last > 0) {
        QuietText("Payments ${start + 1}–${start + items.size} of ${records.size} · Page ${index + 1} of ${last + 1}")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val padding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
            WalletAction("Newer payments", Modifier.wrapContentWidth(), primary = false,
                enabled = index > 0, contentPadding = padding) { requested = index - 1 }
            WalletAction("Older payments", Modifier.wrapContentWidth(), primary = false,
                enabled = index < last, contentPadding = padding) { requested = index + 1 }
        }
    }
    WalletPanel {
        Column {
            items.forEachIndexed { offset, item ->
                if (offset > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ActivityLedgerRow(item, enabled = !page.busy) { open(item) }
            }
        }
    }
}

@Composable
private fun PrivateSolanaDepositActions(page: WalletPage, deposit: () -> Unit, showDeposit: (String) -> Unit) {
    val pending = page.privateSolanaDeposits.firstOrNull { it.status.pending }
    if (pending == null) {
        WalletAction("Add SOL", enabled = !page.busy && page.privateSolanaPrograms == SolanaProgramStatus.Verified,
            action = deposit)
    }
    (pending ?: page.privateSolanaDeposits.firstOrNull())?.let {
        StatusText(it.status.label)
        WalletAction("View SOL deposit", primary = false, enabled = !page.busy) { showDeposit(it.txId) }
    }
}

@Composable
private fun PrivateSolanaMoveActions(page: WalletPage, wallet: WalletViewModel, approvals: () -> Unit) {
    val status = page.privateSolanaRequest.takeIf { page.privateSolanaMoveRequest }
    status?.let { StatusText(it.text) }
    if (status == PrivateSolanaRequestStatus.Checking) {
        WalletAction("Check proposal", enabled = !page.busy, action = wallet::checkPrivateSolanaRequest)
        return
    }
    if (status == PrivateSolanaRequestStatus.Ready) WalletAction("Open approvals", primary = false, enabled = !page.busy, action = approvals)
    var show by remember(page.walletGroup) { mutableStateOf(false) }
    var reviewing by remember(page.walletGroup) { mutableStateOf(false) }
    val ready = page.privateSolanaProving?.enabled == true
    WalletAction("Make SOL public", enabled = ready && !page.busy, primary = false) {
        reviewing = false
        show = true
        if (page.publicSolanaBalance == null) wallet.readPublicSolanaBalance()
    }
    if (show) BalanceMoveDialog(BalanceMoveDirection.ToPublic, page.walletName, page.publicSolanaBalance?.sol,
        page.privateSolanaFunds?.balance?.sol, page.busy, { show = false }, page.error.takeIf { reviewing }) { amount ->
        reviewing = true
        wallet.prepareSolanaMakePublic(amount)
    }
}

@Composable
internal fun PrivateSolanaProvingPanel(
    state: PrivateSolanaProvingState, busy: Boolean, check: () -> Unit, enable: () -> Unit,
) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("Local proving", style = MaterialTheme.typography.titleMedium)
            QuietText("This wallet makes private payment proofs on its devices.")
            if (state.enabled) StatusText("On for this wallet")
            when {
                state.checking -> StatusText("Making a test proof…")
                state.checkedMillis != null -> {
                    StatusText("This device made a verified test proof.")
                    if (!state.enabled) {
                        WalletAction("Turn on local proving", primary = false, enabled = !busy) { confirm = true }
                    }
                }
                else -> {
                    QuietText("The first check downloads a 7 MB proving key.")
                    WalletAction("Check this device", primary = false, enabled = !busy, action = check)
                }
            }
        }
    }
    if (confirm && !state.enabled && state.checkedMillis != null) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Turn on local proving?") },
            text = { Text("This applies to every device in this wallet. It can’t be turned off.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    confirm = false
                    enable()
                }) { Text("Turn on") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun PrivateSolanaBalances(funds: PrivateSolanaFunds?) {
    val balance = funds?.balance
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WalletFact("Shielded SOL", balance?.let { "${it.sol} SOL" } ?: "—")
            WalletFact("Shielded USDC", balance?.let { "${it.usdc} USDC" } ?: "—")
            when (funds) {
                null, is PrivateSolanaFunds.Reading -> StatusText("Reading shielded balances…")
                is PrivateSolanaFunds.Unavailable -> StatusText("Private Solana balances could not be refreshed.")
                is PrivateSolanaFunds.Ready -> Unit
            }
            balance?.let {
                QuietText("Last checked at Solana slot ${it.slot}")
                if (it.legacySol != "0") WalletFact("Legacy private balance", "${it.legacySol} SOL")
            }
        }
    }
}

@Composable
internal fun PrivateSolanaReceive(page: WalletPage, asset: ReceiveAsset, openSetup: () -> Unit,
    checkPrograms: () -> Unit, openDeposit: (() -> Unit)? = null,
) {
    val identity = page.privateSolana?.privateIdentity
    val mode = SolanaSetupMode.privateMode(page.rules.network)
    val title = "Private ${asset.label}"
    if (identity == null || page.requestWalletAddress == null || identity.mode != mode ||
        !isPrivateSolanaReceiveAddress(identity.address, mode.network)) {
        AssetContext(title, mode.networkLabel)
        StatusText(if (identity == null) page.privateSolana?.status ?: "Wait for the devices to verify the private address."
            else "The private address could not be verified on ${mode.networkLabel}.")
        WalletAction("Open Private Solana", primary = false, enabled = !page.busy, action = openSetup)
        return
    }
    if (page.privateSolanaPrograms != SolanaProgramStatus.Verified) {
        AssetContext(title, mode.networkLabel)
    }
    VerifiedPrivateSolanaReceive(page, identity, checkPrograms) {
        if (asset == ReceiveAsset.Sol && openDeposit != null) {
            if (page.privateSolanaDeposits.any { it.status.pending }) {
                WalletAction("View pending deposit", primary = false, enabled = !page.busy, action = openSetup)
            } else {
                WalletAction("Add SOL from a public wallet", primary = false, enabled = !page.busy,
                    action = openDeposit)
            }
        }
        ReceiveAddressPanel(asset, "$title address", mode.networkLabel, identity.address,
            "Copy private ${asset.label} address", "Only send from a compatible private Solana wallet.",
            "The amount is hidden. The owner key and fee addresses are public.", page.busy, mode.network)
    }
}

@Composable
private fun VerifiedPrivateSolanaReceive(page: WalletPage, identity: PrivateSolanaIdentity, checkPrograms: () -> Unit,
    content: @Composable () -> Unit,
) {
    LaunchedEffect(identity, page.busy, page.privateSolanaPrograms) {
        if (!page.busy && page.privateSolanaPrograms == null) checkPrograms()
    }
    when (page.privateSolanaPrograms) {
        SolanaProgramStatus.Verified -> content()
        SolanaProgramStatus.Unavailable -> {
            StatusText("The private Solana programs could not be verified. Check the connection and try again.")
            WalletAction("Check Solana network", primary = false, enabled = !page.busy, action = checkPrograms)
        }
        else -> StatusText("Checking the private Solana programs…")
    }
}
