package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private const val solanaReviewBalanceWindow = 60_000L

internal data class SolanaReviewModal(val dismiss: () -> Unit, val trailing: Boolean, val expanded: Boolean = true)

internal data class SolanaReviewAction(
    val label: String, val act: () -> Unit, val primary: Boolean = true, val enabled: Boolean = true,
)

@Composable
internal fun SolanaReviewSurface(
    title: String, page: WalletPage, network: String, modal: SolanaReviewModal?,
    actions: List<SolanaReviewAction>, error: String? = null, content: @Composable () -> Unit,
) {
    val controls: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            error?.let { ErrorMessage(it) }
            actions.forEach { WalletAction(it.label, enabled = !page.busy && it.enabled, primary = it.primary, action = it.act) }
        }
    }
    if (modal != null) {
        WalletModalSheet(title, "Close Solana payment", page.busy, modal.dismiss, expanded = modal.expanded,
            trailing = modal.trailing, context = {
                Box(Modifier.padding(top = 4.dp, bottom = 10.dp)) { PaymentReviewScope(page.walletName, network) }
            }, footer = controls.takeIf { actions.isNotEmpty() || error != null }, content = content)
    } else {
        ScreenTitle(title)
        PaymentReviewScope(page.walletName, network)
        content()
        controls()
    }
}

@Composable
internal fun SolanaReviewWaiting(page: WalletPage, network: String, modal: SolanaReviewModal?, message: String) {
    SolanaReviewSurface("Solana payment", page, network, modal, emptyList(), error = page.error) {
        StatusText(if (page.error == null) message else "Verified payment details are unavailable.")
    }
}

@Composable
internal fun SolanaReviewAmount(label: String, amount: String, summary: String? = null) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietText(label)
            Text(amount, style = MaterialTheme.typography.headlineMedium)
            summary?.let { QuietText(it) }
        }
    }
}

@Composable
internal fun SolanaReviewRecipient(label: String, address: String) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietText(label)
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant) {
                Box(Modifier.padding(12.dp)) { ExactText(address) }
            }
            CopyAction(address, "Copy recipient address", sensitive = true, modifier = Modifier.wrapContentWidth())
        }
    }
}

internal fun WalletPage.estimatedSolanaBalanceAfter(amount: String, shielded: Boolean, now: Long): String? {
    val observed = (if (shielded) privateSolanaBalanceAt else publicSolanaBalanceAt) ?: return null
    if (connectionError != null || now - observed !in 0 until solanaReviewBalanceWindow) return null
    val symbol = amount.substringAfterLast(' ')
    if (symbol !in setOf("SOL", "USDC")) return null
    val sent = amount.substringBeforeLast(' ').toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: return null
    val available = if (shielded) {
        val balance = (privateSolanaFunds as? PrivateSolanaFunds.Ready)?.balance
        if (symbol == "SOL") balance?.sol else balance?.usdc
    } else {
        val balance = publicSolanaBalance.takeIf { publicSolanaBalanceRead == null }
        if (symbol == "SOL") balance?.sol else balance?.takeIf { it.usdcError == null }?.usdc
    }
    val remaining = available?.toBigDecimalOrNull()?.subtract(sent)?.takeIf { it.signum() >= 0 } ?: return null
    return "${remaining.stripTrailingZeros().toPlainString()} $symbol"
}

@Composable
internal fun SolanaReviewBalance(page: WalletPage, amount: String, shielded: Boolean) {
    val observedAt = if (shielded) page.privateSolanaBalanceAt else page.publicSolanaBalanceAt
    var now by remember(observedAt) { mutableLongStateOf(nowMillis()) }
    LaunchedEffect(observedAt) {
        val at = observedAt ?: return@LaunchedEffect
        delay((at + solanaReviewBalanceWindow - now).coerceAtLeast(0))
        now = nowMillis()
    }
    val remaining = page.estimatedSolanaBalanceAfter(amount, shielded, now)
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Expected balance changes", style = MaterialTheme.typography.titleMedium)
            WalletFact("Estimated balance after", remaining ?: "Refresh balance to estimate")
            if (remaining != null) QuietText("Other pending payments can change this estimate.")
        }
    }
}
