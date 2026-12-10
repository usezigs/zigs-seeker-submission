package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TorNetworkScreen(defaultNetwork: WalletNetwork, openTorWallet: (() -> Unit)? = null,
    permission: ProToolPermission? = null, openPlans: (() -> Unit)? = null, recheckPlan: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reader = remember(context) { TorReader(context) }
    var network by rememberSaveable { mutableStateOf(defaultNetwork) }
    var stage by remember { mutableStateOf<TorCheckStep?>(null) }
    var checked by remember { mutableStateOf<TorCheckedRoute?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var active by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(reader) {
        onDispose {
            active?.cancel()
            reader.close()
        }
    }

    ScreenTitle("Privacy & network")
    openTorWallet?.let { open ->
        SettingsPanel("Tor wallet") {
            QuietText("Open a Zcash testnet wallet or set up mainnet signing devices through Tor.")
            val access = permission?.access()
            if (recheckPlan == null || access == ProToolAccess.Allowed) {
                WalletAction("Open Tor wallet", enabled = active == null) {
                    if (recheckPlan == null || permission?.access() == ProToolAccess.Allowed) open()
                }
            } else ProToolAccessNotice(access, "Opening the Tor wallet from Settings is part of Pro.",
                active != null, openPlans, recheckPlan)
        }
    }
    val checkPanel: @Composable () -> Unit = {
        TorCheckPanel(network, stage, checked, error, active != null, select = {
            network = it
            checked = null
            stage = null
            error = null
        }, runCheck = {
            if (active == null) active = scope.launch {
                checked = null
                error = null
                try {
                    checked = reader.check(network) { stage = it }
                } catch (_: TimeoutCancellationException) {
                    error = "The Tor check timed out at ${stage?.label?.lowercase() ?: "connection"}. Try again."
                } catch (failure: CancellationException) {
                    throw failure
                } catch (_: Exception) {
                    error = "Zigs could not complete this check: ${stage?.label ?: "Connect this device"}."
                } finally {
                    active = null
                }
            }
        }, cancel = {
            reader.close()
            active?.cancel()
            stage = null
        })
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 700.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(3f)) { checkPanel() }
                Column(Modifier.weight(2f)) { TorPrivacyDetails() }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                checkPanel()
                TorPrivacyDetails()
            }
        }
    }
}

@Composable
internal fun TorCheckPanel(
    network: WalletNetwork, stage: TorCheckStep?, checked: TorCheckedRoute?, error: String?, busy: Boolean,
    select: (WalletNetwork) -> Unit, runCheck: () -> Unit, cancel: () -> Unit,
) {
    SettingsPanel("Check Tor route") {
        QuietText("Open a temporary Tor connection and verify the exit and both chain networks.")
        if (!busy) ChooseNetwork(network, select)
        else WalletFact("Network", network.label)
        if (stage != null) {
            for (step in listOf(TorCheckStep.Connect, TorCheckStep.Exit, TorCheckStep.Zcash, TorCheckStep.Solana)) {
                val value = when {
                    checked != null || step.ordinal < stage.ordinal -> "Checked"
                    step == stage && error != null -> "Unavailable"
                    step == stage && busy -> "Checking"
                    else -> "Waiting"
                }
                WalletFact(step.label, value)
            }
        }
        if (checked != null) {
            Text("Tor route verified", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleMedium)
            WalletFact("Zcash block height", checked.zcashHeight.toString())
            QuietText("The test connection closed. Your wallet keeps its existing connection.")
        }
        error?.let { StatusText(it) }
        if (busy) WalletAction("Cancel check", primary = false, action = cancel)
        else WalletAction(if (checked != null || error != null) "Check again" else "Check connection through Tor", action = runCheck)
    }
}

@Composable
private fun TorPrivacyDetails() {
    SettingsPanel("What the connection reveals") {
        QuietText("Wallet and chain services can see your IP address on a standard connection. The services in this Tor check see a Tor exit address.")
        QuietText("A Tor connection changes what services see about your network. Shielded payments change what the public chain records.")
        SettingsDisclosure("What this check shares") {
            QuietText("The Tor Project checks the exit address. Zigs asks the chain services for a Zcash block height and the Solana network. These requests contain no wallet addresses, balances or keys.")
            QuietText("The first Tor relay sees this device’s network address. Your network provider can see the connection to Tor.")
        }
    }
}
