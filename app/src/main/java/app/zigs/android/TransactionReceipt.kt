package app.zigs.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

internal val zcashTxId = Regex("[a-fA-F0-9]{64}")
private val solanaSignature = Regex("[1-9A-HJ-NP-Za-km-z]{64,88}")

internal enum class TransactionExplorer(val host: String, private val id: Regex, private val query: String = "") {
    ZcashMainnet("zecblock.com", zcashTxId),
    ZcashTestnet("testnet.zecblock.com", zcashTxId),
    SolanaMainnet("explorer.solana.com", solanaSignature),
    SolanaDevnet("explorer.solana.com", solanaSignature, "?cluster=devnet");

    fun link(txId: String): String? = txId.takeIf(id::matches)?.let { "https://$host/tx/$it$query" }

    companion object {
        fun zcash(network: WalletNetwork) = if (network == WalletNetwork.Mainnet) ZcashMainnet else ZcashTestnet
        fun solana(network: WalletNetwork) = if (network == WalletNetwork.Mainnet) SolanaMainnet else SolanaDevnet
    }
}

@Composable
internal fun TransactionReceipt(
    txId: String, explorer: TransactionExplorer? = null, walletUsesTor: Boolean = false,
    busy: Boolean = false, loadRawReceipt: (suspend () -> RawZecReceipt)? = null,
) {
    val url = explorer?.link(txId)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Transaction ID", style = MaterialTheme.typography.labelLarge)
        ExactText(txId)
        CopyAction(txId, "Copy transaction ID", sensitive = true, enabled = !busy,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp))
        if (url != null && explorer != null) {
            val browser = LocalUriHandler.current
            var error by remember(url) { mutableStateOf(false) }
            QuietText("${explorer.host} can see this transaction ID and your IP address when you open it.")
            if (walletUsesTor) QuietText("Your browser opens outside this wallet’s Tor connection.")
            WalletAction("View in explorer", primary = false, enabled = !busy) {
                error = try {
                    browser.openUri(url)
                    false
                } catch (_: IllegalArgumentException) {
                    true
                } catch (_: SecurityException) {
                    true
                }
            }
            if (error) StatusText("Could not open your browser. You can still copy the transaction ID.")
        }
        if (loadRawReceipt != null) {
            var rawExpanded by remember(txId) { mutableStateOf(false) }
            SettingsLink("Raw transaction", { rawExpanded = !rawExpanded },
                description = "May request this ID from your Zcash chain service".takeUnless { rawExpanded },
                open = rawExpanded)
            if (rawExpanded) RawTransactionContent(loadRawReceipt, busy)
        }
    }
}

@Composable
private fun RawTransactionContent(load: suspend () -> RawZecReceipt, busy: Boolean) {
    var attempt by remember { mutableIntStateOf(0) }
    var raw by remember { mutableStateOf<RawZecReceipt?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        failed = false
        try {
            raw = load()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
        }
    }
    val value = raw
    when {
        failed -> {
            StatusText("Could not verify the raw transaction.")
            WalletAction("Try again", primary = false, enabled = !busy) { attempt++ }
        }
        value == null -> StatusText("Loading raw transaction…")
        else -> {
            QuietText(if (value.fromChain) "${value.bytes} bytes from your Zcash chain service"
                else "${value.bytes} bytes from the original submission")
            RawTransactionHex(value.hex)
            CopyAction(value.hex, "Copy hex", sensitive = true, enabled = !busy,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp))
        }
    }
}

@Composable
private fun RawTransactionHex(hex: String) {
    val columns = 24
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 144.dp).clip(RoundedCornerShape(8.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp)) {
        items((hex.length + columns - 1) / columns) { line ->
            val start = line * columns
            Text(hex.substring(start, minOf(start + columns, hex.length)),
                fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
}
