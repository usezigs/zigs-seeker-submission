package app.zigs.android.seeker

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.zigs.android.BrandImage
import app.zigs.android.Glyph
import app.zigs.android.QuietText
import app.zigs.android.R
import app.zigs.android.WalletAction
import app.zigs.android.WalletPanel

// #50: Respect Android's ANIMATOR_DURATION_SCALE reduced-motion accessibility preference.
@Composable
internal fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
}

// #9 + #29: Lightweight accelerometer/gravity tilt sensor for metallic sheen & 3D leather tilt.
@Composable
internal fun rememberTiltOffset(): Pair<Float, Float> {
    val context = LocalContext.current
    val reduced = rememberReducedMotion()
    var tilt by remember { mutableStateOf(0f to 0f) }
    DisposableEffect(context, reduced) {
        if (reduced) {
            tilt = 0f to 0f
            return@DisposableEffect onDispose {}
        }
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (manager == null || sensor == null) return@DisposableEffect onDispose {}
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val tx = (event.values[0] / 9.81f).coerceIn(-1f, 1f)
                val ty = (event.values[1] / 9.81f).coerceIn(-1f, 1f)
                tilt = tx to ty
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        runCatching { manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI) }
        onDispose { runCatching { manager.unregisterListener(listener) } }
    }
    return tilt
}

// #2: Pebbled leather micro-grain texture overlay for vault hero cards.
@Composable
internal fun PebbledLeatherGrain(modifier: Modifier = Modifier, alpha: Float = 0.07f) {
    BrandImage("pebbled-leather.png", modifier.alpha(alpha), ContentScale.Crop)
}

// #4: Animated zebra-stripe shimmer sweep across hero cards when sync completes.
@Composable
internal fun ZebraShimmerSweepOverlay(triggerKey: Any?, modifier: Modifier = Modifier) {
    val reduced = rememberReducedMotion()
    val sweep = remember { Animatable(-0.4f) }
    LaunchedEffect(triggerKey, reduced) {
        if (reduced || triggerKey == null) return@LaunchedEffect
        sweep.snapTo(-0.4f)
        sweep.animateTo(1.4f, tween(900, easing = FastOutSlowInEasing))
    }
    if (sweep.value in -0.35f..1.35f && !reduced) {
        Canvas(modifier) {
            val x = size.width * sweep.value
            val band = size.width * 0.28f
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color.Transparent, Color(0x22ECE4FD), Color(0x2814F195), Color.Transparent),
                    start = Offset(x - band, 0f),
                    end = Offset(x + band, size.height),
                ),
            )
        }
    }
}

// #86: Subtle uppercase tracked monospace kicker above each group.
@Composable
internal fun TrackedKicker(text: String, modifier: Modifier = Modifier, color: Color = Color(0xFFCFE6E4)) {
    Text(
        text = text.uppercase(),
        fontFamily = FontFamily.Monospace,
        fontSize = 10.sp,
        letterSpacing = 1.4.sp,
        fontWeight = FontWeight.Medium,
        color = color,
        modifier = modifier,
    )
}

// #60 + #87: Semantic color-coded status pills.
internal enum class SeekerChipTone(val bg: Color, val border: Color, val fg: Color) {
    Mint(Color(0x1F14F195), Color(0x6614F195), Color(0xFF14F195)),
    Lavender(Color(0x249945FF), Color(0x66ECE4FD), Color(0xFFECE4FD)),
    Amber(Color(0x24FFB84D), Color(0x66FFB84D), Color(0xFFFFD28A)),
    Coral(Color(0x24F5A1A9), Color(0x66F5A1A9), Color(0xFFF5A1A9)),
}

@Composable
internal fun SeekerStatusChip(label: String, tone: SeekerChipTone, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = tone.bg,
        border = BorderStroke(1.dp, tone.border),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(tone.fg))
            Text(
                label,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                letterSpacing = 0.8.sp,
                color = tone.fg,
            )
        }
    }
}

// #31 + #32: Dedicated branded token medallions (ZEC shielded gold, SOL green-purple prism, USDC clean blue).
@Composable
internal fun TokenMedallion(symbol: String, modifier: Modifier = Modifier, size: Dp = 36.dp) {
    val upper = symbol.uppercase()
    val (drawable, borderBrush, tint, bg) = when {
        upper.contains("ZEC") -> Quad(
            R.drawable.zigs_zec,
            Brush.linearGradient(listOf(Color(0xFFF4B728), Color(0x998C6214))),
            Color(0xFFF7CA5C),
            Color(0xFF1A1508),
        )
        upper.contains("SOL") -> Quad(
            R.drawable.zigs_sol,
            Brush.linearGradient(listOf(Color(0xFF9945FF), Color(0xFF14F195))),
            Color(0xFF14F195),
            Color(0xFF11111B),
        )
        else -> Quad(
            R.drawable.zigs_usdc,
            Brush.linearGradient(listOf(Color(0xFF3E8BFF), Color(0x992056A8))),
            Color(0xFF7CB4FF),
            Color(0xFF0D1522),
        )
    }
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(bg)
            .border(1.2.dp, borderBrush, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(drawable, tint = tint)
    }
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

// #33, #34, #35: Bundled OpenGlass 3D micro-scene banners (ironwood-scene, helius-ring-scene, payment-packet).
@Composable
internal fun SceneBanner(
    asset: String,
    kicker: String,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    WalletPanel(modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth()) {
            BrandImage(asset, Modifier.matchParentSize().alpha(0.32f), ContentScale.Crop)
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xEA09090D), Color(0xB809090D), Color(0x4409090D)),
                        ),
                    ),
            )
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TrackedKicker(kicker)
                Text(title, style = MaterialTheme.typography.titleMedium, color = Color(0xFFF4F3F0))
                QuietText(subtitle)
            }
        }
    }
}

// #5, #40, #96: Zebra-fingerprint watermarked empty state with a single clear primary action.
@Composable
internal fun ZebraEmptyState(
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    WalletPanel(modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth()) {
            BrandImage(
                "rail-zebra.png",
                Modifier.size(160.dp).align(Alignment.CenterEnd).alpha(0.06f),
                ContentScale.Fit,
                tint = Color.White,
            )
            Column(
                Modifier.fillMaxWidth().padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TrackedKicker("ZIGS PRIVATE VAULT")
                Text(title, style = MaterialTheme.typography.titleMedium, color = Color(0xFFF4F3F0))
                QuietText(subtitle)
                if (actionLabel != null && onAction != null) {
                    WalletAction(actionLabel, primary = false, action = onAction)
                }
            }
        }
    }
}

// #6: Embossed metallic zebra emblem stamp for Settings / More / About footer.
@Composable
internal fun EmbossedZebraFooter(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF191922), Color(0xFF0C0C11))))
                .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            BrandImage("rail-zebra.png", Modifier.size(26.dp).alpha(0.85f), tint = Color(0xFFECE4FD))
        }
        Text(
            "ZIGS · SOLANA SEEKER EDITION",
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            letterSpacing = 1.6.sp,
            color = Color(0xFF7B7A88),
            textAlign = TextAlign.Center,
        )
    }
}

// #39: Animated checkmark stroke-draw inside a glowing ring.
@Composable
internal fun AnimatedCheckmarkRing(
    visible: Boolean = true,
    color: Color = Color(0xFF14F195),
    size: Dp = 44.dp,
    modifier: Modifier = Modifier,
) {
    val reduced = rememberReducedMotion()
    val progress = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(visible, reduced) {
        if (!visible) return@LaunchedEffect
        if (reduced) progress.snapTo(1f)
        else {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(520, easing = FastOutSlowInEasing))
        }
    }
    Canvas(modifier.size(size)) {
        val strokeW = 2.6.dp.toPx()
        drawCircle(
            color = color.copy(alpha = 0.16f),
            radius = this.size.minDimension / 2f,
        )
        drawCircle(
            color = color,
            radius = (this.size.minDimension - strokeW) / 2f,
            style = Stroke(width = strokeW),
        )
        val path = Path().apply {
            moveTo(this@Canvas.size.width * 0.28f, this@Canvas.size.height * 0.52f)
            lineTo(this@Canvas.size.width * 0.45f, this@Canvas.size.height * 0.68f)
            lineTo(this@Canvas.size.width * 0.74f, this@Canvas.size.height * 0.36f)
        }
        val out = Path()
        val measure = PathMeasure()
        measure.setPath(path, false)
        measure.getSegment(0f, measure.length * progress.value, out, true)
        drawPath(out, color = color, style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

// #68: Visual Public open-ring <-> Private shielded-iris directional flow graphic.
@Composable
internal fun ShieldingFlowGraphic(toPrivate: Boolean, modifier: Modifier = Modifier) {
    WalletPanel(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (toPrivate) Color(0xFF161622) else Color(0x2214F195))
                        .border(1.5.dp, if (toPrivate) Color(0xFF7B7A88) else Color(0xFF14F195), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (toPrivate) "PUB" else "SHD", fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = Color(0xFFF4F3F0))
                }
                Text(if (toPrivate) "Public" else "Shielded", style = MaterialTheme.typography.labelSmall, color = Color(0xFFB5B4B1))
            }
            Box(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp)
                    .height(2.dp)
                    .background(
                        Brush.horizontalGradient(
                            if (toPrivate) listOf(Color(0xFF5D5D66), Color(0xFF9945FF), Color(0xFF14F195))
                            else listOf(Color(0xFF14F195), Color(0xFF9945FF), Color(0xFF5D5D66)),
                        ),
                    ),
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (toPrivate) Color(0x2214F195) else Color(0xFF161622))
                        .border(1.5.dp, if (toPrivate) Color(0xFF14F195) else Color(0xFFECE4FD), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (toPrivate) "SHD" else "PUB", fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = Color(0xFFF4F3F0))
                }
                Text(if (toPrivate) "Private" else "Public", style = MaterialTheme.typography.labelSmall, color = Color(0xFF14F195))
            }
        }
    }
}

// #79: Side-by-side 2-of-3 Seeker + Spare Phone + Recovery visual diagram.
@Composable
internal fun SeekerTwoPhoneDiagram(modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf(
            Triple("Device 1", "Seeker", Color(0xFF14F195)),
            Triple("Device 2", "Spare Phone", Color(0xFFECE4FD)),
            Triple("Key 3", "Recovery", Color(0xFF8C8B99)),
        ).forEach { (kicker, label, accent) ->
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF12121A))
                    .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                    .padding(vertical = 10.dp, horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(kicker.uppercase(), fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = accent)
                Text(label, style = MaterialTheme.typography.labelMedium, color = Color(0xFFF4F3F0), textAlign = TextAlign.Center)
            }
        }
    }
}

// #20 + #73: Breathing holographic border shimmer for verified Seeker Genesis Edition Pro.
@Composable
internal fun HolographicGenesisBadge(label: String = "SEEKER PRO · LIFETIME", modifier: Modifier = Modifier) {
    val reduced = rememberReducedMotion()
    val transition = rememberInfiniteTransition(label = "genesis-holo")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Reverse),
        label = "holo-phase",
    )
    val p = if (reduced) 0.5f else phase
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = Color(0xFF12121B),
        border = BorderStroke(
            1.2.dp,
            Brush.horizontalGradient(
                listOf(
                    Color(0xFF9945FF).copy(alpha = 0.55f + 0.4f * p),
                    Color(0xFF14F195).copy(alpha = 0.95f - 0.3f * p),
                    Color(0xFFECE4FD).copy(alpha = 0.55f + 0.4f * p),
                ),
            ),
        ),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(Color(0xFF14F195)))
            Text(
                label,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                letterSpacing = 1.2.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFF4F3F0),
            )
        }
    }
}
