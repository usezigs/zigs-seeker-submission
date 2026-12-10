package app.zigs.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun TorWalletConnectScreen(
    status: TorWalletConnectionState,
    connect: (TorWalletMode, String, String) -> Unit,
    cancel: () -> Unit,
    leave: () -> Unit,
) {
    var relay by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(status.mode) }
    val busy = status.step != null
    val mainnet = mode == TorWalletMode.MainnetSetup
    BackHandler(enabled = busy, onBack = cancel)

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            val wide = maxWidth >= 740.dp
            Column(Modifier.widthIn(max = if (wide) 920.dp else 560.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                ScreenTitle(mode.title)
                val connection: @Composable () -> Unit = {
                    SettingsPanel("Connect this device") {
                        if (!busy) {
                            WalletChoices(listOf("Testnet wallet", "Mainnet setup"), mode.ordinal, enabled = true) {
                                mode = TorWalletMode.entries[it]
                                password = ""
                            }
                            WalletField(relay, { relay = it }, "Tor wallet relay address", false, KeyboardType.Uri)
                            WalletField(password, { password = it }, if (mainnet) "Setup relay password" else "Password, if required", false,
                                KeyboardType.Password, secret = true)
                        }
                        status.step?.let { step ->
                            val steps = if (mainnet) TorCheckStep.entries else listOf(TorCheckStep.Connect, TorCheckStep.Exit, TorCheckStep.Zcash)
                            for (check in steps) {
                                WalletFact(check.label, when {
                                    check.ordinal == step.ordinal -> "Checking"
                                    check.ordinal < step.ordinal -> "Checked"
                                    else -> "Waiting"
                                })
                            }
                        }
                        status.error?.takeIf { status.mode == mode }?.let { ErrorMessage(it) }
                        if (busy) WalletAction("Cancel connection", primary = false, action = cancel)
                        else WalletAction("Connect through Tor", enabled = relay.isNotBlank() && (!mainnet || password.isNotBlank())) {
                            connect(mode, relay, password)
                        }
                    }
                }
                val details: @Composable () -> Unit = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        WalletFact("Network", mode.network.label)
                        QuietText("Use the dedicated relay from your invitation or setup instructions. Each signing device connects separately.")
                        if (mainnet) {
                            QuietText("Create and verify Zcash and private Solana signing shares, then save an encrypted recovery file. Setup uses no funds.")
                        } else QuietText("Tor wallets are stored separately. The relay coordinates approvals and your device sends approved payments to Zcash.")
                        WalletAction("Return to standard wallet", primary = false, action = leave)
                    }
                }
                if (wide) Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.weight(3f)) { connection() }
                    Column(Modifier.weight(2f)) { details() }
                } else {
                    connection()
                    details()
                }
            }
        }
    }
}

@Composable
internal fun TorWalletRouteDetails(mode: TorWalletMode, relay: String, reconnect: (() -> Unit)?, leave: (() -> Unit)?) {
    ScreenTitle("Tor wallet connection")
    SettingsPanel("Network") {
        WalletFact("Chain", mode.network.label)
        WalletFact("Wallet relay", relay)
        if (mode == TorWalletMode.MainnetSetup) QuietText("This relay carries encrypted setup records. Setup uses no funds.")
        else QuietText("Your Tor wallets use this relay and the Zcash testnet chain service.")
        reconnect?.let { WalletAction("Reconnect through Tor", action = it) }
        leave?.let { WalletAction("Return to standard wallet", primary = false, action = it) }
    }
}
