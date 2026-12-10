package app.zigs.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import okhttp3.Request

internal enum class BusinessTorStep(val label: String) {
    Connect("Connect this device"), Exit("Verify Tor exit"), Read("Read Business access"),
}

internal fun businessTorStep(step: TorCheckStep?): BusinessTorStep = when (step) {
    null -> BusinessTorStep.Read
    TorCheckStep.Connect -> BusinessTorStep.Connect
    else -> BusinessTorStep.Exit
}

internal fun businessAccessSummary(count: Int): String =
    "Your Business identity has access to $count assigned " + (if (count == 1) "wallet." else "wallets.")

internal fun businessTorFailure(error: Exception, stage: BusinessTorStep?): String = when (error) {
    is TimeoutCancellationException -> "The signed read expired. Try again."
    is BusinessTorReadError, is WalletFlowError -> error.message ?: "The service returned an unexpected result."
    else -> "Zigs could not complete this step: ${(stage ?: BusinessTorStep.Connect).label}."
}

// Web offers this read from Treasury on devnet services. Android uses its embedded Tor
// service and the same signed GET. The Business workspace keeps its own connection.
@Composable
internal fun BusinessTorAccessPanel(scope: String, busy: Boolean, offered: suspend (String) -> Boolean,
    request: (String) -> Request) {
    val context = LocalContext.current
    val coroutines = rememberCoroutineScope()
    val reader = remember(context, scope) { TorReader(context) }
    var available by remember(scope) { mutableStateOf(false) }
    var stage by remember(scope) { mutableStateOf<BusinessTorStep?>(null) }
    var count by remember(scope) { mutableStateOf<Int?>(null) }
    var error by remember(scope) { mutableStateOf<String?>(null) }
    var active by remember(scope) { mutableStateOf<Job?>(null) }
    LaunchedEffect(scope) { available = runCatching { offered(scope) }.getOrDefault(false) }
    DisposableEffect(reader) {
        onDispose {
            active?.cancel()
            reader.close()
        }
    }
    if (!available) return
    BusinessPanel("Read Business access through Tor") {
        QuietText("Open a temporary Tor connection for one signed read. This wallet stays on its current connection.")
        stage?.let { current ->
            BusinessTorStep.entries.forEach { step ->
                WalletFact(step.label, when {
                    count != null || step.ordinal < current.ordinal -> "Checked"
                    step == current && error != null -> "Unavailable"
                    step == current && active != null -> "Checking"
                    else -> "Waiting"
                })
            }
        }
        count?.let {
            Text("Business access verified", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleMedium)
            QuietText(businessAccessSummary(it))
            QuietText("This Tor read has ended. The wallet is still on its own connection.")
        }
        error?.let { StatusText(it) }
        if (active != null) {
            WalletAction("Cancel read", primary = false) {
                reader.close()
                active?.cancel()
                active = null
                stage = null
            }
        } else WalletAction(if (count != null || error != null) "Read again" else "Read through Tor", enabled = !busy) {
            active = coroutines.launch {
                count = null
                error = null
                stage = BusinessTorStep.Connect
                try {
                    count = reader.readBusinessAccess({ request(scope) }) { stage = businessTorStep(it) }
                } catch (failure: TimeoutCancellationException) {
                    error = businessTorFailure(failure, stage)
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    error = businessTorFailure(failure, stage)
                } finally {
                    active = null
                }
            }
        }
    }
}
