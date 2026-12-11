package app.zigs.android.seeker

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.zigs.android.QuietText
import app.zigs.android.WalletAction
import app.zigs.android.WalletPanel

// #14: Deterministic Genesis Token edition serial art derived from hashed device/wallet identity (never exposes mint).
internal data class SeekerEditionArt(
    val serial: String,
    val primary: Color,
    val secondary: Color,
    val barWeights: List<Float>,
)

internal fun seekerEditionArt(seed: String): SeekerEditionArt {
    val digest = sha256Hex("zigs-seeker-edition-v1:$seed".encodeToByteArray())
    val serial = "EDITION #${digest.take(6).uppercase()}"
    val huePick = digest.substring(6, 8).toInt(16) % 3
    val (p, s) = when (huePick) {
        0 -> Color(0xFF14F195) to Color(0xFF9945FF)
        1 -> Color(0xFFCFE6E4) to Color(0xFF9945FF)
        else -> Color(0xFF14F195) to Color(0xFFECE4FD)
    }
    val bars = (0 until 12).map { i ->
        val byteVal = digest.substring(8 + i * 2, 10 + i * 2).toInt(16)
        0.25f + (byteVal / 255f) * 0.75f
    }
    return SeekerEditionArt(serial, p, s, bars)
}

@Composable
internal fun SeekerEditionSerialStrip(seed: String, modifier: Modifier = Modifier) {
    val art = remember(seed) { seekerEditionArt(seed) }
    Column(
        modifier
            .fillMaxWidth()
            .background(Color(0xFF0E0E12), RoundedCornerShape(12.dp))
            .border(
                width = 1.dp,
                brush = Brush.horizontalGradient(listOf(art.primary.copy(alpha = 0.45f), art.secondary.copy(alpha = 0.45f))),
                shape = RoundedCornerShape(12.dp),
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = "SEEKER GENESIS EDITION",
                color = art.primary,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, letterSpacing = 1.4.sp),
            )
            Text(
                text = art.serial,
                color = art.secondary,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
            )
        }
        Canvas(Modifier.fillMaxWidth().height(18.dp)) {
            val gap = 6f
            val count = art.barWeights.size
            val barW = (size.width - gap * (count - 1)) / count
            art.barWeights.forEachIndexed { i, w ->
                val h = size.height * w
                val x = i * (barW + gap)
                val t = i.toFloat() / (count - 1).coerceAtLeast(1)
                val color = Color(
                    red = art.primary.red * (1f - t) + art.secondary.red * t,
                    green = art.primary.green * (1f - t) + art.secondary.green * t,
                    blue = art.primary.blue * (1f - t) + art.secondary.blue * t,
                    alpha = 0.85f,
                )
                drawRoundRect(
                    color = color,
                    topLeft = Offset(x, (size.height - h) / 2f),
                    size = Size(barW, h),
                    cornerRadius = CornerRadius(3f, 3f),
                )
            }
        }
    }
}

// #11 + #28: Verified Seeker metallic safety-number card with tilt foil shimmer & tap-to-copy checkmark pulse.
@Composable
internal fun SeekerSafetyNumberCard(safetyNumber: String, modifier: Modifier = Modifier) {
    val digits = safetyNumber.filter { it.isDigit() }
    val groups = if (digits.isNotEmpty()) digits.chunked(5) else listOf(safetyNumber)
    val (tx, ty) = rememberTiltOffset()
    val context = LocalContext.current
    val view = LocalView.current
    var copied by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF15151E), Color(0xFF0A0A0E), Color(0xFF12161A)),
                    start = Offset(120f + tx * 160f, 0f),
                    end = Offset(480f - ty * 120f, 380f),
                ),
                shape,
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(listOf(Color(0x999945FF), Color(0x9914F195), Color(0x66ECE4FD))),
                shape = shape,
            )
            .clickable {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Zigs Safety Number", safetyNumber))
                copied = true
                SeekerHaptics.verified(view)
            },
    ) {
        PebbledLeatherGrain(Modifier.matchParentSize(), alpha = 0.06f)
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "001 / SEEKER VERIFIED",
                    color = SeekerColors.mint,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, letterSpacing = 1.5.sp),
                )
                if (copied) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        AnimatedCheckmarkRing(visible = true, size = 18.dp)
                        Text("COPIED", color = SeekerColors.mint, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace))
                    }
                } else {
                    Text(
                        text = "SAFETY NUMBER · TAP TO COPY",
                        color = SeekerColors.lavender,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                groups.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        row.forEach { block ->
                            Text(
                                text = block,
                                color = Color.White,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    letterSpacing = 1.8.sp,
                                ),
                            )
                        }
                    }
                }
            }
            QuietText("Compare this metallic card face-to-face on both phones before approving.")
        }
    }
}

// #12 + #79: One-tap "Seeker + Spare Phone" 2-of-3 onboarding preset card with visual diagram.
@Composable
internal fun SeekerTwoOfThreePresetCard() {
    val expanded = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SeekerLabel(6, "Two approvals")
            Text("Seeker + Spare Phone", style = MaterialTheme.typography.titleMedium)
            SeekerTwoPhoneDiagram()
            QuietText("Set up three signer shares and require any two to approve a payment. Keep each share on a separate device.")
            WalletAction(if (expanded.value) "Hide setup steps" else "How to set up 2-of-3", primary = false) {
                expanded.value = !expanded.value
            }
            if (expanded.value) QuietText("Start a new wallet. Choose Just me, then Any two of three devices. Complete setup on all three devices and compare the safety number before confirming.")
        }
    }
}
