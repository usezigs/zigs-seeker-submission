package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal enum class BalanceMoveDirection(val side: String) {
    ToPrivate("private"), ToPublic("public");

    fun title(unit: String): String = "Make $unit $side"
}

@Composable
internal fun BalanceMoveDialog(direction: BalanceMoveDirection, wallet: String, publicBalance: String?, privateBalance: String?, busy: Boolean,
    close: () -> Unit, error: String? = null, unit: String = "SOL", receivingAddress: String? = null,
    review: (String) -> Unit,
) {
    Dialog(onDismissRequest = { if (!busy) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.padding(horizontal = 12.dp).widthIn(max = 460.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState())) {
            BalanceMoveForm(direction, wallet, publicBalance, privateBalance, busy, close, error, unit, receivingAddress, review)
        }
    }
}

@Composable
private fun BalanceMoveForm(direction: BalanceMoveDirection, wallet: String, publicBalance: String?, privateBalance: String?, busy: Boolean,
    close: () -> Unit, error: String?, unit: String, receivingAddress: String?, review: (String) -> Unit,
) {
    var amount by remember { mutableStateOf("") }
    val toPrivate = direction == BalanceMoveDirection.ToPrivate
    val source = if (toPrivate) publicBalance else privateBalance
    val target = if (toPrivate) privateBalance else publicBalance
    BusinessPanel(direction.title(unit)) {
        QuietText(wallet)
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MoveBalance(if (toPrivate) "From public" else "From private", source, unit, Modifier.weight(1f).fillMaxHeight())
            Text("›", modifier = Modifier.clearAndSetSemantics {}, color = MaterialTheme.colorScheme.onSurfaceVariant)
            MoveBalance(if (toPrivate) "To private" else "To public", target, unit, Modifier.weight(1f).fillMaxHeight())
        }
        Text(if (toPrivate) "The move is visible on chain. Later payments can use private destinations."
            else "The amount and receiving address are visible on ${if (unit == "ZEC") "Zcash" else "Solana"}.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (receivingAddress != null) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                QuietText("Public wallet address")
                ExactText(receivingAddress)
            }
        }
        WalletField(amount, { amount = it }, "Amount in $unit", busy, KeyboardType.Decimal)
        error?.let { ErrorMessage(it) }
        WalletAction("Review move", enabled = !busy && amount.isNotBlank()) { review(amount) }
        WalletAction("Cancel", enabled = !busy, primary = false, action = close)
    }
}

@Composable
private fun MoveBalance(label: String, balance: String?, unit: String, modifier: Modifier) {
    WalletPanel(modifier) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(balance?.let { "$it $unit" } ?: "Unavailable", style = MaterialTheme.typography.bodyLarge,
                fontFamily = if (balance == null) null else FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
        }
    }
}
