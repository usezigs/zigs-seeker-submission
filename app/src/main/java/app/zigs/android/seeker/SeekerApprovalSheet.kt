package app.zigs.android.seeker

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.zigs.android.QuietText
import app.zigs.android.WalletAction
import app.zigs.android.WalletFact
import app.zigs.android.ZigsHapticGrammar
import app.zigs.android.ZigsSlideToConfirm
import java.util.Locale

// #18: Formats a live CoinGecko USD estimate using locally cached prices (zero extra network calls).
internal fun formatCoinGeckoUsdPreview(prices: MarketPrices?, amount: String, asset: String): String? {
    val qty = amount.trim().toDoubleOrNull() ?: return null
    val unitUsd = prices?.price(asset.lowercase(Locale.US)) ?: return null
    if (!qty.isFinite() || !unitUsd.isFinite() || !(qty * unitUsd).isFinite() || qty <= 0.0 || unitUsd <= 0.0) return null
    return String.format(Locale.US, "≈ $%,.2f USD · CoinGecko", qty * unitUsd)
}

// #2: Hardware attestation pill stamped on Seeker-signed receipts.
@Composable
internal fun SeekerAttestationBadge(hardware: String, modifier: Modifier = Modifier) {
    val isHardware = hardware == "seed_vault"
    val bg = if (isHardware) SeekerColors.mint else SeekerColors.lavender
    val label = when (hardware) {
        "seed_vault" -> "Signed on Seeker Seed Vault"
        "mwa" -> "Signed by connected wallet"
        else -> "Signed with emulator test key"
    }
    Text(
        text = label,
        color = SeekerColors.ink,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        modifier = modifier
            .background(bg, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

// #1 + #18: Full-screen obsidian Seeker approval ritual with animated power-button pulse & CoinGecko USD preview.
@Composable
internal fun SeekerApprovalSheet(
    title: String,
    amount: String,
    asset: String,
    recipient: String,
    network: String,
    digestHex: String? = null,
    isSeedVault: Boolean = true,
    connectedWallet: Boolean = false,
    fundingQuote: (@Composable () -> Unit)? = null,
    onApprove: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val cachedPrices = remember(context) { MarketWatch(context).last() }
    val usdPreview = remember(cachedPrices, amount, asset) { formatCoinGeckoUsdPreview(cachedPrices, amount, asset) }

    val pulse = rememberInfiniteTransition(label = "seekerPulse")
    val ring by pulse.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart),
        label = "ring",
    )

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xF509090B))
                .padding(24.dp),
        ) {
            // Animated power-button pulse on the right edge guiding Seeker's physical double-tap gesture.
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(56.dp)) {
                    val center = Offset(size.width * 0.85f, size.height / 2f)
                    val r = 10f + ring * 26f
                    drawCircle(
                        color = Color(0xFF14F195).copy(alpha = (1f - ring) * 0.65f),
                        radius = r,
                        center = center,
                        style = Stroke(width = 2.5f),
                    )
                    drawCircle(
                        brush = Brush.verticalGradient(listOf(Color(0xFF9945FF), Color(0xFF14F195))),
                        radius = 5f,
                        center = center,
                    )
                }
            }

            Column(
                Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .background(Color(0xFF111114), RoundedCornerShape(20.dp))
                    .border(
                        width = 1.dp,
                        brush = Brush.linearGradient(listOf(Color(0x669945FF), Color(0x6614F195))),
                        shape = RoundedCornerShape(20.dp),
                    )
                    .padding(22.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = if (connectedWallet) "WALLET APPROVAL" else if (isSeedVault) "SEEKER HARDWARE APPROVAL" else "EMULATOR APPROVAL PREVIEW",
                    color = SeekerColors.mint,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 1.6.sp,
                    ),
                )
                Text(title, color = Color.White, style = MaterialTheme.typography.headlineSmall)

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("$amount $asset", color = Color.White, style = MaterialTheme.typography.headlineMedium)
                    if (fundingQuote != null) fundingQuote() else usdPreview?.let {
                        Text(it, color = SeekerColors.mint, style = MaterialTheme.typography.labelMedium)
                    }
                }

                WalletFact("Network", network)
                WalletFact("Recipient", recipient)
                digestHex?.let { WalletFact("SHA-256 digest", it.take(18) + "…") }

                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF1A1A20), RoundedCornerShape(10.dp))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .width(4.dp)
                            .height(28.dp)
                            .background(
                                Brush.verticalGradient(listOf(Color(0xFF9945FF), Color(0xFF14F195))),
                                RoundedCornerShape(2.dp),
                            ),
                    )
                    Spacer(Modifier.width(10.dp))
                    QuietText(
                        if (connectedWallet) "Review the amount, recipient and network in your connected wallet before signing."
                        else if (isSeedVault) "Press Approve, then confirm with fingerprint + power-button double-tap on your Seeker."
                        else "Confirm below to sign with the local emulator test key.",
                    )
                }

                val view = LocalView.current
                val approveLabel = if (connectedWallet) "Continue to wallet" else if (isSeedVault) "Approve on Seed Vault" else "Approve & sign"
                ZigsSlideToConfirm(
                    label = if (connectedWallet) "Slide to open wallet" else if (isSeedVault) "Slide to sign on Seed Vault" else "Slide to approve & sign",
                    onConfirm = onApprove,
                )
                TextButton(
                    onClick = {
                        ZigsHapticGrammar.confirm(view)
                        onApprove()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(approveLabel, color = SeekerColors.mint)
                }
                WalletAction("Cancel", primary = false, action = onCancel)
            }
        }
    }
}
