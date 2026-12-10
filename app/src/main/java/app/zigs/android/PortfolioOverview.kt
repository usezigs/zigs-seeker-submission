package app.zigs.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.zigs.android.seeker.CoinGeckoAttribution
import java.math.BigDecimal
import java.math.MathContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToLong

@Composable
internal fun PortfolioOverview(page: WalletPortfolioPage?, retry: () -> Unit, engraved: Boolean = true) {
    var range by rememberSaveable { mutableStateOf(PortfolioRange.Month) }
    var details by remember { mutableStateOf(false) }
    val history = page?.history.orEmpty()
    val live = remember(history, range, page?.at) { portfolioPoints(history, range, page?.at ?: 0L) }
    var inspection by remember(range) { mutableStateOf<List<PortfolioPoint>?>(null) }
    var selectedAt by remember(range) { mutableStateOf<Long?>(null) }
    val points = inspection ?: live
    val selected = selectedAt?.let { time -> points.find { it.observation.at == time }?.observation }
    val current = page?.value?.observation
    val last = points.lastOrNull()?.observation.takeIf { current == null && selected == null }
    val shown = selected ?: current ?: last
    val title = when {
        selected != null -> "Recorded portfolio value"
        last != null -> "Last recorded portfolio value"
        page == null -> "Estimated portfolio value"
        current == null -> "Portfolio value unavailable"
        else -> "Estimated portfolio value"
    }
    val reset = { selectedAt = null; inspection = null }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth()) {
            if (engraved) BrandImage("portfolio-fluted-zebra.png", Modifier.align(Alignment.TopEnd)
                .size(width = 116.dp, height = 68.dp).clip(RoundedCornerShape(8.dp)).alpha(.1f), ContentScale.Crop)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(title, modifier = Modifier.weight(1f).semantics {
                        heading()
                        contentDescription = title
                    }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("USD", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(shown?.let { portfolioMoney(it.value) } ?: "—",
                    style = MaterialTheme.typography.displaySmall.copy(fontSize = 32.sp, lineHeight = 38.sp))
            }
        }
        val first = points.firstOrNull()?.observation
        if (shown != null && first != null && points.size > 1 &&
            shown.positions.map { it.asset } == first.positions.map { it.asset } && last == null) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(portfolioChange(first.value, shown.value), style = MaterialTheme.typography.labelLarge)
                Text("Value change since ${shortPortfolioDate(first.at)}", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        when {
            selected != null -> Unit
            last != null -> QuietText("Last recorded · ${portfolioDate(last.at)}")
            page == null -> StatusText("Reading balances and prices…")
            page.value.missing.isNotEmpty() -> StatusText("Missing current values for ${page.value.missing.joinToString { it.symbol }}.")
        }
        Box(Modifier.fillMaxWidth()) {
            Column {
                PortfolioPlot(points, selected, select = { next ->
                    if (inspection == null) inspection = live
                    selectedAt = next.at
                }, clear = reset)
            }
            if (selected != null) Text(portfolioDate(selected.at), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.TopEnd)
                    .background(MaterialTheme.colorScheme.surface).padding(horizontal = 4.dp, vertical = 2.dp))
        }
        when {
            history.isEmpty() && current != null -> QuietText("History starts with the first complete valuation on this device.")
            history.isNotEmpty() && points.isEmpty() -> QuietText("No observations in this range.")
            points.drop(1).any { it.breakBefore } -> Text("Gaps mark periods without comparable observations.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (history.isNotEmpty()) PortfolioRanges(range) { range = it }
        page?.historyNotice?.let { StatusText(it) }
        if (page?.marketUnavailable == true) StatusText("Market prices could not be refreshed.")
        if (page != null) Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (selected == null) {
                TextButton(onClick = { details = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text("About portfolio value", style = MaterialTheme.typography.labelMedium)
                }
            }
            if (selected != null) TextButton(onClick = reset) { Text("Current balance") }
            else if (page?.marketUnavailable == true) TextButton(onClick = retry) { Text("Try again") }
        }
        if (page?.marketSource == "coingecko") CoinGeckoAttribution()
    }
    if (details) PortfolioMethod(page?.marketSource) { details = false }
}

@Composable
private fun PortfolioRanges(selected: PortfolioRange, switch: (PortfolioRange) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (range in PortfolioRange.entries) {
            val active = range == selected
            Column(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                .background(if (active) scheme.secondaryContainer else Color.Transparent)
                .selectable(active, role = Role.Tab) { switch(range) },
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(range.label, style = MaterialTheme.typography.labelSmall,
                    color = if (active) scheme.onSecondaryContainer else scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PortfolioPlot(points: List<PortfolioPoint>, selected: PortfolioObservation?,
    select: (PortfolioObservation) -> Unit, clear: () -> Unit,
) {
    val current by rememberUpdatedState(points)
    val pick by rememberUpdatedState(select)
    val reset by rememberUpdatedState(clear)
    val sampled = remember(points) { samplePortfolio(points) }
    val activeIndex = selected?.let { point -> points.binarySearchBy(point.at) { it.observation.at } } ?: -1
    fun step(offset: Int): Boolean {
        if (points.isEmpty()) return false
        val next = if (activeIndex == -1) points.lastIndex else (activeIndex + offset).coerceIn(points.indices)
        select(points[next].observation)
        return true
    }
    val scheme = MaterialTheme.colorScheme
    val semantics = if (points.isEmpty()) Modifier else Modifier.semantics {
        contentDescription = "Explore portfolio history"
        stateDescription = selected?.let { "${portfolioMoney(it.value)}, ${portfolioDate(it.at)}" }
            ?: "${points.size} observations"
        customActions = listOf(CustomAccessibilityAction("Previous observation") { step(-1) },
            CustomAccessibilityAction("Next observation") { step(1) },
            CustomAccessibilityAction("Current balance") { clear(); true })
    }.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) false else when (event.key) {
            Key.DirectionLeft -> step(-1)
            Key.DirectionRight -> step(1)
            Key.MoveHome -> { select(points.first().observation); true }
            Key.MoveEnd -> { select(points.last().observation); true }
            Key.Escape -> { clear(); true }
            else -> false
        }
    }.focusable()
    Canvas(Modifier.fillMaxWidth().height(if (points.isEmpty()) 42.dp else 82.dp).then(semantics)
        .pointerInput(Unit) {
            detectTapGestures { point ->
                nearestPortfolioPoint(current, (point.x - 6.dp.toPx()) / (size.width - 12.dp.toPx()))?.let(pick)
            }
        }
        .pointerInput(Unit) {
            detectHorizontalDragGestures(onDragEnd = { reset() }, onDragCancel = { reset() }) { change, _ ->
                nearestPortfolioPoint(current, (change.position.x - 6.dp.toPx()) /
                    (size.width - 12.dp.toPx()))?.let(pick)
            }
        }) {
        drawPortfolio(sampled, selected, scheme.primary, scheme.outlineVariant, scheme.surface)
    }
    if (points.isNotEmpty()) {
        val first = points.first().observation.at
        val last = points.last().observation.at
        val zone = ZoneId.systemDefault()
        val sameDay = Instant.ofEpochMilli(first).atZone(zone).toLocalDate() ==
            Instant.ofEpochMilli(last).atZone(zone).toLocalDate()
        val format = DateTimeFormatter.ofPattern(if (sameDay) "HH:mm" else "MMM d").withZone(zone)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(format.format(Instant.ofEpochMilli(first)), style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant)
            if (points.size > 1) Text(format.format(Instant.ofEpochMilli(last)),
                style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
    }
}

internal fun nearestPortfolioPoint(points: List<PortfolioPoint>, fraction: Float): PortfolioObservation? {
    if (points.isEmpty()) return null
    val first = points.first().observation.at
    val last = points.last().observation.at
    val target = first + ((last - first) * fraction.toDouble().coerceIn(0.0, 1.0)).roundToLong()
    val index = points.binarySearchBy(target) { it.observation.at }
    if (index >= 0) return points[index].observation
    val next = -index - 1
    val lower = points.getOrNull(next - 1)?.observation ?: return points.first().observation
    val upper = points.getOrNull(next)?.observation ?: return lower
    return if (target - lower.at <= upper.at - target) lower else upper
}

private fun DrawScope.drawPortfolio(points: List<PortfolioPoint>, selected: PortfolioObservation?, ink: Color,
    line: Color, panel: Color,
) {
    val left = 6.dp.toPx()
    val top = 7.dp.toPx()
    val bottom = size.height - top
    if (points.isEmpty()) {
        drawLine(line, Offset(left, bottom), Offset(size.width - left, bottom), 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx())))
        return
    }
    val min = points.minOf { it.observation.value }
    val span = points.maxOf { it.observation.value }.subtract(min)
    val start = points.first().observation.at
    val duration = points.last().observation.at - start
    fun coordinates(point: PortfolioObservation): Offset {
        val x = if (duration > 0) ((point.at - start).toDouble() / duration).toFloat() else .5f
        val y = if (span.signum() > 0) point.value.subtract(min).divide(span, MathContext.DECIMAL32).toFloat() else .5f
        return Offset(left + x * (size.width - left * 2), bottom - y * (bottom - top))
    }
    val chunks = mutableListOf<MutableList<Offset>>()
    points.forEach { point ->
        if (point.breakBefore || chunks.isEmpty()) chunks.add(mutableListOf())
        chunks.last().add(coordinates(point.observation))
    }
    for (segment in chunks) {
        if (segment.size == 1) {
            drawCircle(ink, 3.dp.toPx(), segment.first())
            continue
        }
        val path = Path().apply {
            moveTo(segment.first().x, segment.first().y)
            segment.drop(1).forEach { lineTo(it.x, it.y) }
        }
        val area = Path().apply {
            addPath(path)
            lineTo(segment.last().x, bottom)
            lineTo(segment.first().x, bottom)
            close()
        }
        drawPath(area, Brush.verticalGradient(listOf(ink.copy(alpha = .14f), ink.copy(alpha = .02f)), top, bottom))
        drawPath(path, ink, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    }
    if (selected != null) {
        val point = coordinates(selected)
        drawLine(ink.copy(alpha = .4f), Offset(point.x, top), Offset(point.x, bottom), 1.dp.toPx())
        drawCircle(ink, 4.dp.toPx(), point)
        drawCircle(panel, 2.dp.toPx(), point)
    } else drawCircle(ink, 3.dp.toPx(), coordinates(points.last().observation))
}

private fun shortPortfolioDate(at: Long): String = DateTimeFormatter.ofPattern("MMM d")
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(at))

private fun portfolioDate(at: Long): String = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(at))

@Composable
private fun PortfolioMethod(source: String?, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("Portfolio value") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("The value uses private ZEC and this wallet’s private Solana balances. A public-only Solana wallet uses its public SOL and USDC.")
            Text("Value changes include transfers and fees. History records complete valuations from this device and keeps them encrypted here.")
            when (source) {
                "coingecko" -> Text("Data provided by CoinGecko.")
                "kraken" -> Text("Data provided by Kraken.")
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Done") } })
}
