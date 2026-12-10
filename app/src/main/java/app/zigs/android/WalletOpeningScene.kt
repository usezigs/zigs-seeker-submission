package app.zigs.android

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

internal const val walletOpeningDurationMs = 1180
private val centerCurve = CubicBezierEasing(.42f, 0f, .58f, 1f)
private val exitCurve = CubicBezierEasing(.2f, .8f, .2f, 1f)

internal class WalletOpeningGeometry(source: Rect, size: Size, density: Float) {
    val viewport = Rect(Offset.Zero, size)
    private val width = minOf(size.width * .86f, size.height * 1.15f, maxOf(540f * density, source.width * 1.08f))
    private val scale = width / 640f
    private val height = 288f * scale
    private val hero = Rect(Offset((size.width - width) / 2f, size.height * .55f - height / 2f), Size(width, height))
    private val rise = minOf(width * .35f, size.height * .30f)
    private val card = Rect(hero.topLeft + Offset(35f, 25f) * scale, Size(573f, 214f) * scale)
    private val raised = card.translate(0f, -rise)
    private val origin = source

    fun leather(ms: Float): Rect =
        blend(origin, hero, beat(ms, 0, 320)).translate(0f, height * .03f * beat(ms, 550, 810, exitCurve))

    fun pocket(ms: Float): Rect {
        val rect = blend(origin, hero, beat(ms, 0, 320))
        val dip = .04f * beat(ms, 320, 550) + .02f * beat(ms, 550, 810, exitCurve)
        val compression = .03f * beat(ms, 320, 550)
        return Rect(rect.topLeft + Offset(0f, dip * height), Size(rect.width, rect.height * (1f - compression)))
    }

    fun metal(ms: Float): Rect = leather(ms).translate(0f, -height * .35f * beat(ms, 193, 538))

    fun sheet(ms: Float): Rect = if (ms < 521f) {
        blend(card.translate(0f, -rise * .5f), raised, beat(ms, 361, 521))
    } else blend(raised, viewport, beat(ms, 521, 875))
}

private fun beat(ms: Float, start: Int, end: Int, curve: CubicBezierEasing = centerCurve): Float =
    curve.transform(((ms - start) / (end - start)).coerceIn(0f, 1f))

private fun blend(start: Rect, end: Rect, progress: Float): Rect {
    fun mix(a: Float, b: Float) = a + (b - a) * progress
    return Rect(mix(start.left, end.left), mix(start.top, end.top),
        mix(start.right, end.right), mix(start.bottom, end.bottom))
}

@Composable
internal fun WalletOpeningScene(source: Rect, artwork: WalletOpeningArtwork, finish: () -> Unit) {
    val progress = remember { Animatable(0f) }
    val currentFinish by rememberUpdatedState(finish)
    var skipping by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(Unit) {
        progress.animateTo(walletOpeningDurationMs.toFloat(), tween(walletOpeningDurationMs, easing = LinearEasing))
        if (!skipping) currentFinish()
    }
    Box(Modifier.fillMaxSize().semantics { hideFromAccessibility() }.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown().consume()
            skipping = true
            do {
                val event = awaitPointerEvent()
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            currentFinish()
        }
    }) {
        if (!skipping) Canvas(Modifier.matchParentSize().graphicsLayer {
            alpha = 1f - beat(progress.value, 875, walletOpeningDurationMs)
        }) {
            val ms = progress.value
            val geometry = WalletOpeningGeometry(source, size, density)
            drawRect(colors.background)
            drawRect(Color(0xff100e0d), alpha = .66f * beat(ms, 0, 286))
            val seekerGlow = beat(ms, 60, 420) * (1f - beat(ms, 580, 900, exitCurve))
            if (seekerGlow > 0.01f) {
                val r = size.minDimension * 0.58f
                drawCircle(
                    Brush.radialGradient(listOf(Color(0xFF9945FF).copy(alpha = 0.28f * seekerGlow), Color.Transparent),
                        center = Offset(size.width * 0.34f, size.height * 0.42f), radius = r),
                    radius = r, center = Offset(size.width * 0.34f, size.height * 0.42f),
                )
                drawCircle(
                    Brush.radialGradient(listOf(Color(0xFF14F195).copy(alpha = 0.24f * seekerGlow), Color.Transparent),
                        center = Offset(size.width * 0.66f, size.height * 0.56f), radius = r),
                    radius = r, center = Offset(size.width * 0.66f, size.height * 0.56f),
                )
            }
            val leatherAlpha = 1f - beat(ms, 550, 810, exitCurve)
            drawWalletLayer(artwork.back, geometry.leather(ms), leatherAlpha)
            drawWalletLayer(artwork.card, geometry.metal(ms), leatherAlpha)
            val sheetAlpha = beat(ms, 361, 521)
            if (sheetAlpha > 0) drawWalletOpeningPreview(geometry.sheet(ms), sheetAlpha,
                1f - beat(ms, 875, 1035, exitCurve), colors.background, colors.surfaceVariant, colors.onSurface)
            drawWalletLayer(artwork.front, geometry.pocket(ms), leatherAlpha)
        }
    }
}

private fun DrawScope.drawWalletLayer(bitmap: ImageBitmap, rect: Rect, alpha: Float) {
    if (alpha <= 0f) return
    drawImage(bitmap, dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
        dstSize = IntSize(rect.width.roundToInt().coerceAtLeast(1), rect.height.roundToInt().coerceAtLeast(1)), alpha = alpha)
}

// Only illustrative shapes are drawn over the real Overview. Wallet amounts and controls stay underneath.
private fun DrawScope.drawWalletOpeningPreview(rect: Rect, alpha: Float, content: Float, paper: Color,
    panel: Color, ink: Color,
) {
    val radius = minOf(rect.width, rect.height) * .045f
    drawRoundRect(paper, rect.topLeft, rect.size, CornerRadius(radius), alpha = alpha)
    if (content <= 0f) return
    val w = size.width
    val h = size.height
    clipRect(rect.left, rect.top, rect.right, rect.bottom) {
        translate(rect.left, rect.top) {
            scale(rect.width / w, rect.height / h, Offset.Zero) {
                val a = alpha * content
                drawRoundRect(ink, Offset(w * .065f, h * .073f), Size(w * .34f, h * .022f),
                    CornerRadius(h * .007f), alpha = a * .74f)
                drawRoundRect(panel, Offset(w * .06f, h * .13f), Size(w * .88f, h * .305f),
                    CornerRadius(h * .019f), alpha = a)
                drawRoundRect(ink, Offset(w * .105f, h * .185f), Size(w * .27f, h * .047f),
                    CornerRadius(h * .009f), alpha = a * .70f)
                drawLine(ink, Offset(w * .105f, h * .318f), Offset(w * .895f, h * .318f),
                    strokeWidth = h * .002f, alpha = a * .4f)
                repeat(3) { column ->
                    val x = w * (.105f + column * .274f)
                    drawRoundRect(ink, Offset(x, h * .35f), Size(w * .241f, h * .05f),
                        CornerRadius(h * .009f), alpha = a * if (column == 0) .75f else .20f)
                }
                repeat(3) { row ->
                    val y = h * (.52f + row * .103f)
                    drawRoundRect(panel, Offset(w * .06f, y), Size(w * .88f, h * .085f),
                        CornerRadius(h * .012f), alpha = a)
                    drawCircle(ink, radius = h * .016f, center = Offset(w * .132f, y + h * .042f), alpha = a * .35f)
                    drawRoundRect(ink, Offset(w * .201f, y + h * .035f), Size(w * .21f, h * .014f),
                        CornerRadius(h * .004f), alpha = a * .42f)
                }
            }
        }
    }
}
