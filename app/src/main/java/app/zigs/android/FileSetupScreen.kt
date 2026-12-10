package app.zigs.android

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun FileSetupStart(form: WalletForm, join: Boolean, busy: Boolean, edit: (WalletForm) -> Unit,
    chooseJoin: (Boolean) -> Unit, start: () -> Unit) {
    ScreenTitle("Set up with two phones", "Exchange encrypted files to verify a shared Mainnet wallet.")
    WalletChoices(listOf("Create wallet", "Join a wallet"), if (join) 1 else 0, !busy) { chooseJoin(it == 1) }
    if (join) {
        WalletField(form.invite, { edit(form.copy(invite = it)) }, "Private setup invitation", busy, KeyboardType.Uri, secret = true)
        QuietText("Get the invitation and the first setup file from device 1. Keep them separate.")
    } else {
        WalletField(form.walletName, { edit(form.copy(walletName = it)) }, "Wallet name", busy)
    }
    WalletField(form.signerName, { edit(form.copy(signerName = it)) }, "Device name", busy)
    WalletFact("Approvals", "2 of 2 devices")
    WalletAction(if (join) "Join two-phone setup" else "Create two-phone wallet", enabled = !busy &&
        form.signerName.isNotBlank() && (if (join) form.invite.isNotBlank() else form.walletName.isNotBlank()), action = start)
}

@Composable
internal fun FileSetupScreen(page: WalletPage, load: (Uri) -> Unit, save: (Uri) -> Unit,
    confirm: (String) -> Unit, recovery: () -> Unit, wallets: () -> Unit,
    transfer: ((FileTransferDirection) -> Unit)? = null, cancelTransfer: () -> Unit = {},
    openPaired: (() -> Unit)? = null,
) {
    val progress = checkNotNull(page.fileSetup)
    val loadFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(load) }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        it?.let(save)
    }
    ScreenTitle(if (progress.restored) "Recovered two-phone wallet" else "Two-phone setup")
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Signing device", "Device ${progress.seat}")
            WalletFact("Approvals", page.rules.summary)
            WalletFact("Zcash Mainnet", page.setup.title)
            progress.solana?.let { WalletFact("Private Solana Mainnet", it.status) }
            if (progress.restored) QuietText("This wallet is open for viewing. Use an enrolled device to check payment outcomes.")
            else if (page.pairedWalletReady) QuietText("Both devices have verified the wallet. Save a recovery file for each device.")
            if (page.pairedSolanaSetupNeedsPeerFee) {
                QuietText("Import the other device’s latest setup file to verify its Solana fee address.")
            }
        }
    }
    if (page.setup.canConfirm && page.setup.number != null) {
        Text("Compare safety numbers", style = MaterialTheme.typography.titleLarge)
        QuietText("Compare every digit directly with the other device before confirming.")
        ExactText(page.setup.number)
        WalletAction("Safety numbers match", enabled = !page.busy) { confirm(page.setup.number) }
    }
    if (!progress.restored) {
        if (page.pairedWalletReady && openPaired != null) {
            val step = page.pairedConnecting
            if (step != null) StatusText(step.label)
            WalletAction("Open wallet through Tor", enabled = !page.busy, action = openPaired)
        }
        page.invite?.let {
            Text("Private invitation", style = MaterialTheme.typography.titleLarge)
            QuietText("Send the invitation separately from the encrypted setup files.")
            CopyAction(it, "Copy setup invitation", sensitive = true)
        }
        Text("Exchange setup progress", style = MaterialTheme.typography.titleLarge)
        QuietText(when {
            progress.received == 0 && progress.seat == 2 -> "Import the first setup file from device 1."
            progress.acknowledged < progress.local -> "Export a setup file with this device’s latest progress."
            else -> "Import the other device’s next setup file."
        })
        WalletAction("Export setup file", enabled = progress.canExport && !page.busy) {
            saveFile.launch("device-${progress.seat}.zigssetup")
        }
        WalletAction("Import setup file", enabled = !page.busy, primary = false) { loadFile.launch(arrayOf("*/*")) }
        transfer?.let { FileCarrierControls(progress.canExport, page, it, cancelTransfer) }
        page.fileSetupStatus?.let { StatusText(it) }
        if (progress.solana?.privateIdentity != null && page.setup.wallet != null) {
            WalletAction("Save recovery file", enabled = !page.busy, primary = false, action = recovery)
        }
    }
    page.address?.let {
        Text("Zcash receiving address", style = MaterialTheme.typography.titleMedium)
        ExactText(it)
    }
    progress.solana?.privateIdentity?.let {
        Text("Private Solana receiving address", style = MaterialTheme.typography.titleMedium)
        ExactText(it.address)
    }
    WalletAction("Back to wallets", enabled = !page.busy, primary = false, action = wallets)
}

@Composable
private fun FileCarrierControls(canExport: Boolean, page: WalletPage,
    transfer: (FileTransferDirection) -> Unit, cancel: () -> Unit,
) {
    val active = page.fileSetupTor
    BackHandler(enabled = active != null, onBack = cancel)
    if (active != null) {
        Text(active.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium)
        WalletAction("Cancel transfer", primary = false, action = cancel)
    } else SettingsDisclosure("Use a public carrier over Tor") {
        QuietText("Both phones must be online. Choose Send on one and Receive on the other.")
        QuietText("The carrier ppng.io sees the timing and size of encrypted transfers. Share the private invitation separately.")
        WalletAction("Send over Tor", enabled = canExport && !page.busy, primary = false) {
            transfer(FileTransferDirection.Send)
        }
        WalletAction("Receive over Tor", enabled = !page.busy, primary = false) {
            transfer(FileTransferDirection.Receive)
        }
    }
}

@Composable
internal fun PairedWalletExchange(page: WalletPage, wallet: WalletViewModel) {
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(wallet::importPairedUpdate) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        it?.let(wallet::exportPairedUpdate)
    }
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.zigs_phone), contentDescription = null, modifier = Modifier.size(82.dp))
                Text("Exchange wallet approvals", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
            }
            QuietText("Device 1 proposes and submits payments. Both devices exchange wallet updates to review and approve. " +
                "Each device syncs through its own Tor connection.")
            val padding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            WalletAction("Export wallet update", Modifier, enabled = !page.busy, primary = false,
                contentPadding = padding) {
                save.launch("device-${page.walletSigningSeat}.zigswallet")
            }
            WalletAction("Import wallet update", Modifier, enabled = !page.busy, primary = false,
                contentPadding = padding) { load.launch(arrayOf("*/*")) }
            WalletAction("Disconnect Tor", primary = false, enabled = !page.busy, action = wallet::closePairedZcash)
            FileCarrierControls(true, page, wallet::transferFileSetup, wallet::cancelFileSetupTransfer)
            page.fileSetupStatus?.let { StatusText(it) }
        }
    }
}
