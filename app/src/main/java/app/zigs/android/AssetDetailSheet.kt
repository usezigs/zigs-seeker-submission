package app.zigs.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigDecimal
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class AssetTimeframe(val label: String, val points: Int, val swing: Double) {
    Day("1D", 24, 0.028),
    Week("1W", 28, 0.065),
    Month("1M", 30, 0.14),
    Year("1Y", 36, 0.32),
}

/**
 * Finger-scrubbable interactive chart with haptic tick per scrubbed point.
 */
@Composable
internal fun ZigsScrubChart(
    values: List<Double>,
    accentColor: Color,
    scrubIndex: Int?,
    onScrubIndex: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (values.size < 2) return
    val view = LocalView.current
    var lastHapticIdx by remember { mutableIntStateOf(-1) }

    fun indexForX(x: Float, width: Float): Int {
        if (width <= 1f) return 0
        val fraction = (x / width).coerceIn(0f, 1f)
        return (fraction * (values.lastIndex)).roundToInt().coerceIn(0, values.lastIndex)
    }

    Box(
        modifier
            .fillMaxWidth()
            .height(148.dp)
            .pointerInput(values) {
                detectTapGestures(
                    onPress = { offset ->
                        val idx = indexForX(offset.x, size.width.toFloat())
                        onScrubIndex(idx)
                        ZigsHapticGrammar.tick(view)
                        tryAwaitRelease()
                        onScrubIndex(null)
                        lastHapticIdx = -1
                    },
                )
            }
            .pointerInput(values) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val idx = indexForX(offset.x, size.width.toFloat())
                        lastHapticIdx = idx
                        onScrubIndex(idx)
                        ZigsHapticGrammar.tick(view)
                    },
                    onDragEnd = {
                        onScrubIndex(null)
                        lastHapticIdx = -1
                    },
                    onDragCancel = {
                        onScrubIndex(null)
                        lastHapticIdx = -1
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val idx = indexForX(change.position.x, size.width.toFloat())
                        if (idx != lastHapticIdx) {
                            lastHapticIdx = idx
                            onScrubIndex(idx)
                            ZigsHapticGrammar.tick(view)
                        }
                    },
                )
            },
    ) {
        Canvas(Modifier.matchParentSize()) {
            val min = values.min()
            val max = values.max()
            val span = (max - min).takeIf { it > 1e-9 } ?: 1.0
            val padY = 14.dp.toPx()
            val usableH = (size.height - padY * 2).coerceAtLeast(1f)
            val stepX = size.width / values.lastIndex.coerceAtLeast(1)

            val points = values.mapIndexed { i, v ->
                val norm = ((v - min) / span).toFloat()
                Offset(i * stepX, padY + (1f - norm) * usableH)
            }

            val linePath = Path().apply {
                moveTo(points.first().x, points.first().y)
                for (i in 1 until points.size) {
                    val prev = points[i - 1]
                    val curr = points[i]
                    val midX = (prev.x + curr.x) / 2f
                    cubicTo(midX, prev.y, midX, curr.y, curr.x, curr.y)
                }
            }

            val fillPath = Path().apply {
                addPath(linePath)
                lineTo(points.last().x, size.height)
                lineTo(points.first().x, size.height)
                close()
            }

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    listOf(accentColor.copy(alpha = 0.26f), accentColor.copy(alpha = 0.0f)),
                ),
            )
            drawPath(
                path = linePath,
                color = accentColor,
                style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )

            scrubIndex?.takeIf { it in points.indices }?.let { idx ->
                val p = points[idx]
                drawLine(
                    color = accentColor.copy(alpha = 0.45f),
                    start = Offset(p.x, 0f),
                    end = Offset(p.x, size.height),
                    strokeWidth = 1.2.dp.toPx(),
                )
                drawCircle(color = accentColor.copy(alpha = 0.24f), radius = 11.dp.toPx(), center = p)
                drawCircle(color = accentColor, radius = 5.dp.toPx(), center = p)
            }
        }
    }
}

@Composable
internal fun AssetDetailSheet(
    balance: OverviewAssetBalance,
    spotPriceUsd: Double?,
    historyPrices: List<Double>,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onMakePrivate: (() -> Unit)? = null,
) {
    val view = LocalView.current
    var scrubIdx by remember(balance.asset, historyPrices) { mutableStateOf<Int?>(null) }
    val accent = when (balance.asset) {
        OverviewAsset.Zec -> Color(0xFFF4B728)
        OverviewAsset.Sol -> Color(0xFF14F195)
        OverviewAsset.Usdc -> Color(0xFF4DA3FF)
    }

    val activePrice = scrubIdx?.let { historyPrices.getOrNull(it) } ?: spotPriceUsd
    val priceText = activePrice?.let { String.format(Locale.US, "$%,.2f", it) } ?: "Price unavailable"

    ZigsTraySheet(onDismiss = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "${balance.asset.symbol} · ${balance.asset.fullName}",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    QuietText(
                        if (historyPrices.size >= 2) "${balance.network} · Drag chart to scrub"
                        else balance.network,
                    )
                }
                Text(
                    priceText,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = accent,
                )
            }

            if (historyPrices.size >= 2) {
                ZigsScrubChart(
                    values = historyPrices,
                    accentColor = accent,
                    scrubIndex = scrubIdx,
                    onScrubIndex = { scrubIdx = it },
                )
            } else {
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Observed price history", style = MaterialTheme.typography.labelLarge)
                        QuietText("Scrubbable history appears as verified ${balance.asset.symbol} market observations accumulate on this device.")
                    }
                }
            }

            Surface(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietText("Your ${balance.asset.symbol} split")
                    if (hideBalances) {
                        Text("••••••", style = MaterialTheme.typography.titleMedium)
                    } else {
                        OverviewBalanceSplit(balance)
                    }
                }
            }

            if (onMakePrivate != null && (balance.publicAmount ?: BigDecimal.ZERO).signum() > 0) {
                WalletAction("Shield ${balance.asset.symbol} now") {
                    ZigsHapticGrammar.select(view)
                    onDismiss()
                    onMakePrivate()
                }
            }
        }
    }
}
