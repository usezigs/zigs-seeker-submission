package app.zigs.android

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun WalletReceiveSheet(name: String, busy: Boolean, dismiss: () -> Unit, content: @Composable () -> Unit) {
    WalletModalSheet("Receive", "Close Receive", busy, dismiss, name = name, centerOnWide = true, content = content)
}

@Composable
internal fun ReceiveAssetTabs(selected: ReceiveAsset, enabled: Boolean, pick: (ReceiveAsset) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, colors.outlineVariant)) {
        Row(Modifier.fillMaxWidth().selectableGroup().padding(3.dp), Arrangement.spacedBy(3.dp)) {
            ReceiveAsset.entries.forEach { asset ->
                val active = asset == selected
                Surface(Modifier.weight(1f), shape = RoundedCornerShape(10.dp),
                    color = if (active) colors.surfaceVariant else colors.surface,
                    border = if (active) BorderStroke(1.dp, colors.outline) else null) {
                    Row(Modifier.selectable(active, enabled, Role.Tab) { pick(asset) }
                        .heightIn(min = 48.dp).padding(horizontal = 4.dp),
                        Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                        Glyph(asset.icon, tint = Color.Unspecified)
                        Text(asset.label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReceiveAddressPanel(
    asset: ReceiveAsset, title: String, network: String, address: String, copyLabel: String,
    guidance: String, explanation: String, busy: Boolean, requestNetwork: WalletNetwork? = null,
) {
    val context = LocalContext.current
    var qrOverride by remember(asset, address, title) { mutableStateOf<Boolean?>(null) }
    WalletPanel(Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.padding(16.dp)) {
            val wide = maxWidth >= 600.dp && LocalDensity.current.fontScale <= 1.3f
            val showQr = qrOverride ?: true
            val view = androidx.compose.ui.platform.LocalView.current
            val shareAddress: () -> Unit = {
                ZigsHapticGrammar.select(view)
                val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, address)
                context.startActivity(Intent.createChooser(share, null))
            }
            val details: @Composable () -> Unit = {
                ReceiveAddressDetails(asset, title, network, address, copyLabel, busy, showQr,
                    preview = wide, toggleQr = {
                        ZigsHapticGrammar.tick(view)
                        qrOverride = !showQr
                    }, onShare = shareAddress)
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (wide && showQr) {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
                        ReceiveAddressCode(address, network)
                        Column(Modifier.weight(1f)) { details() }
                    }
                } else {
                    details()
                    if (showQr) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ReceiveAddressCode(address, network, reveal = qrOverride == true)
                    }
                }
                HorizontalDivider()
                QuietText(guidance)
                SettingsDisclosure("Learn more") {
                    QuietText(explanation)
                    TextButton(enabled = !busy, onClick = {
                        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, address)
                        context.startActivity(Intent.createChooser(share, null))
                    }) { Text("Share address") }
                }
                if (requestNetwork != null) ReceiveRequestAmount(asset, address, requestNetwork, busy)
            }
        }
    }
}

@Composable
private fun ReceiveAddressDetails(
    asset: ReceiveAsset, title: String, network: String, address: String, copyLabel: String,
    busy: Boolean, showQr: Boolean, preview: Boolean, toggleQr: () -> Unit, onShare: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(asset.icon, tint = Color.Unspecified)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                QuietText(network)
            }
            TextButton(enabled = !busy, onClick = toggleQr) {
                Text(if (showQr) "Hide QR" else "Show QR")
            }
        }
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), color = colors.background,
            border = BorderStroke(1.dp, colors.outlineVariant)) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                FullReceivingAddress(address, preview, showLabel = "Show full address")
            }
        }
        val actionPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            CopyAction(address, copyLabel, sensitive = true, enabled = !busy, primary = true,
                modifier = Modifier.weight(1.25f), contentPadding = actionPadding)
            WalletAction("Share", Modifier.weight(0.9f),
                primary = false, enabled = !busy, contentPadding = actionPadding, action = onShare)
        }
    }
}

@Composable
private fun ReceiveAddressCode(address: String, network: String, reveal: Boolean = false) {
    val qr = remember { BringIntoViewRequester() }
    var placed by remember { mutableStateOf(false) }
    Column(Modifier.widthIn(max = 168.dp).bringIntoViewRequester(qr).onGloballyPositioned { placed = true },
        verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        ReceiveQr(address)
        QuietText(network)
    }
    LaunchedEffect(placed, reveal) { if (placed && reveal) qr.bringIntoView() }
}

@Composable
private fun ReceiveRequestAmount(asset: ReceiveAsset, address: String, network: WalletNetwork, busy: Boolean) {
    key(asset, address, network) {
        var amount by remember { mutableStateOf("") }
        SettingsDisclosure("Request an amount") {
            val link = remember(amount, address, network) {
                amount.takeIf(String::isNotBlank)?.let {
                    runCatching {
                        if (asset == ReceiveAsset.Zec) encodeZcashPaymentRequest(address, network, it)
                        else encodePrivateSolanaPaymentRequest(address, network, asset, it)
                    }
                }
            }
            val decimals = when (asset) {
                ReceiveAsset.Zec -> 8
                ReceiveAsset.Sol -> 9
                ReceiveAsset.Usdc -> 6
            }
            ZigsTactileNumpad(
                value = amount,
                symbol = asset.label,
                onValueChange = { amount = it },
                enabled = !busy,
                maxDecimals = decimals,
            )
            WalletField(amount, { amount = it }, "Request amount in ${asset.label}", busy, KeyboardType.Decimal)
            if (link?.isFailure == true) {
                StatusText("Enter a valid ${asset.label} amount with up to $decimals decimal places.")
            }
            link?.getOrNull()?.let {
                ExactText(it)
                CopyAction(it, "Copy request link", sensitive = true, enabled = !busy)
            }
        }
    }
}
