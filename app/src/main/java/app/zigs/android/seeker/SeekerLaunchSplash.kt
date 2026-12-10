package app.zigs.android.seeker

import android.content.Context
import android.content.ContextWrapper
import android.graphics.BitmapFactory
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.zigs.android.walletMotionEnabled
import kotlin.math.roundToInt

private const val revealDurationMs = 2100
private val dramaticCurve = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
private val smoothCurve = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

internal object SolanaSplashColors {
    val green = Color(0xFF14F195)
    val purple = Color(0xFF9945FF)
    val mint = Color(0xFFCFE6E4)
    val lavender = Color(0xFFECE4FD)
    val obsidian = Color(0xFF09090B)
    val ink = Color(0xFF0C0C0E)
}

private fun phase(ms: Float, start: Int, end: Int, curve: CubicBezierEasing = dramaticCurve): Float =
    curve.transform(((ms - start) / (end - start)).coerceIn(0f, 1f))

private tailrec fun Context.findActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

// Cinematic Solana Seeker Edition intro:
// 1. White zebra lines appear on obsidian.
// 2. Solana green & purple highlights take over the zebra lines in a circular converging sweep.
// 3. A luminous flash blooms as the highlights lock in the center.
// 4. Dramatic "Solana Seeker Edition" lockup + Continue CTA that verifies/connects Seeker before entering.
@Composable
internal fun SeekerLaunchSplash(walletIds: List<String>, finish: () -> Unit) {
    val motion = walletMotionEnabled()
    val context = LocalContext.current
    val host = context.findActivity()
    val seeker = LocalSeeker.current
    val state = seeker?.state?.collectAsStateWithLifecycle()?.value
    val zebra = remember(context) {
        runCatching {
            context.assets.open("rail-zebra.png").use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
        }.getOrNull()
    }
    var awaitingVerify by remember { mutableStateOf(false) }

    // Once Continue triggers verification/connection and succeeds, enter the app automatically.
    LaunchedEffect(awaitingVerify, state?.busy, state?.error, state?.verified, state?.address) {
        if (!awaitingVerify || state == null || state.busy) return@LaunchedEffect
        val succeeded = if (walletIds.isNotEmpty()) state.verified else state.address != null
        if (succeeded && state.error == null) {
            awaitingVerify = false
            finish()
        } else if (state.error != null) {
            awaitingVerify = false
        }
    }

    val progress = remember { Animatable(if (motion) 0f else revealDurationMs.toFloat()) }
    val view = LocalView.current
    var flashedHaptic by remember { mutableStateOf(false) }
    LaunchedEffect(motion) {
        if (motion) {
            progress.animateTo(revealDurationMs.toFloat(), tween(revealDurationMs, easing = LinearEasing))
        }
    }
    LaunchedEffect(progress.value >= 1280f) {
        if (motion && !flashedHaptic && progress.value >= 1280f) {
            flashedHaptic = true
            val code = if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
            view.performHapticFeedback(code)
        }
    }

    val ms = progress.value
    val zebraIn = phase(ms, 0, 320, smoothCurve)
    val sweepProgress = phase(ms, 180, 1320, smoothCurve)
    val sweepAngle = -90f + 420f * sweepProgress
    val flashIn = phase(ms, 1220, 1420, smoothCurve)
    val flashOut = 1f - phase(ms, 1420, 1820, dramaticCurve)
    val flash = flashIn * flashOut
    val settledGlow = phase(ms, 1360, 1850, smoothCurve)
    val titleAlpha = phase(ms, 1340, 1880, smoothCurve)
    val titleShift = (1f - phase(ms, 1340, 1880, dramaticCurve)) * 26f
    val ctaAlpha = phase(ms, 1580, revealDurationMs, smoothCurve)
    val ctaShift = (1f - phase(ms, 1580, revealDurationMs, dramaticCurve)) * 20f

    Box(
        Modifier.fillMaxSize().background(SolanaSplashColors.obsidian).safeDrawingPadding(),
    ) {
        // Subtle ambient flash & radial aura behind the zebra
        Canvas(Modifier.fillMaxSize()) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.38f
            val ambientR = size.minDimension * (0.46f + 0.16f * settledGlow)
            if (settledGlow > 0.01f) {
                drawCircle(
                    Brush.radialGradient(
                        listOf(
                            SolanaSplashColors.purple.copy(alpha = 0.24f * settledGlow),
                            Color.Transparent,
                        ),
                        center = Offset(cx - size.minDimension * 0.11f, cy - size.minDimension * 0.06f),
                        radius = ambientR,
                    ),
                    radius = ambientR,
                    center = Offset(cx - size.minDimension * 0.11f, cy - size.minDimension * 0.06f),
                )
                drawCircle(
                    Brush.radialGradient(
                        listOf(
                            SolanaSplashColors.green.copy(alpha = 0.22f * settledGlow),
                            Color.Transparent,
                        ),
                        center = Offset(cx + size.minDimension * 0.11f, cy + size.minDimension * 0.06f),
                        radius = ambientR,
                    ),
                    radius = ambientR,
                    center = Offset(cx + size.minDimension * 0.11f, cy + size.minDimension * 0.06f),
                )
            }
            if (flash > 0.01f) {
                val burstR = size.minDimension * (0.20f + 0.52f * (1f - flashOut))
                drawCircle(
                    Brush.radialGradient(
                        listOf(
                            Color.White.copy(alpha = 0.55f * flash),
                            SolanaSplashColors.green.copy(alpha = 0.35f * flash),
                            SolanaSplashColors.purple.copy(alpha = 0.22f * flash),
                            Color.Transparent,
                        ),
                        center = Offset(cx, cy),
                        radius = burstR,
                    ),
                    radius = burstR,
                    center = Offset(cx, cy),
                )
                drawCircle(
                    Brush.sweepGradient(
                        listOf(
                            SolanaSplashColors.green.copy(alpha = 0.85f * flash),
                            Color.White.copy(alpha = 0.9f * flash),
                            SolanaSplashColors.purple.copy(alpha = 0.85f * flash),
                            SolanaSplashColors.green.copy(alpha = 0.85f * flash),
                        ),
                        center = Offset(cx, cy),
                    ),
                    radius = size.minDimension * (0.18f + 0.24f * (1f - flashOut)),
                    center = Offset(cx, cy),
                    style = Stroke(width = (2.5f * flash + 0.5f).dp.toPx()),
                )
            }
        }

        Column(
            Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Spacer(Modifier.height(24.dp))

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                // Big zebra mark: green & purple highlights sweep circularly INSIDE the zebra lines via SrcIn.
                if (zebra != null) {
                    Canvas(
                        Modifier.size(210.dp).graphicsLayer {
                            compositingStrategy = CompositingStrategy.Offscreen
                            alpha = zebraIn
                            val pop = 1f + 0.055f * flash
                            scaleX = pop
                            scaleY = pop
                        },
                    ) {
                        val side = size.minDimension.roundToInt().coerceAtLeast(1)
                        val center = Offset(size.width / 2f, size.height / 2f)

                        // 1. Draw the crisp white zebra lines as the alpha mask.
                        drawImage(
                            image = zebra,
                            dstOffset = IntOffset.Zero,
                            dstSize = IntSize(side, side),
                            colorFilter = ColorFilter.tint(Color(0xFFF4F3F0)),
                        )

                        // 2. Circular green + purple sweep masked strictly inside the zebra lines.
                        if (sweepProgress > 0.01f) {
                            val takeover = sweepProgress.coerceIn(0f, 1f)
                            val radius = size.minDimension * (0.16f + 0.62f * takeover)
                            rotate(degrees = sweepAngle, pivot = center) {
                                drawCircle(
                                    brush = Brush.sweepGradient(
                                        colorStops = arrayOf(
                                            0.00f to SolanaSplashColors.green.copy(alpha = 0.96f * takeover),
                                            0.24f to Color(0xFF8EFAD0).copy(alpha = 0.92f * takeover),
                                            0.48f to SolanaSplashColors.purple.copy(alpha = 0.96f * takeover),
                                            0.74f to SolanaSplashColors.lavender.copy(alpha = 0.90f * takeover),
                                            1.00f to SolanaSplashColors.green.copy(alpha = 0.96f * takeover),
                                        ),
                                        center = center,
                                    ),
                                    radius = radius,
                                    center = center,
                                    blendMode = BlendMode.SrcIn,
                                )
                            }
                        }

                        // 3. Peak luminous white-mint flash inside the zebra lines as the sweep converges.
                        if (flash > 0.01f) {
                            drawRect(
                                color = Color.White.copy(alpha = 0.88f * flash),
                                blendMode = BlendMode.SrcIn,
                            )
                        }
                    }
                }

                // Cinematic dramatic lockup
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.graphicsLayer {
                        alpha = titleAlpha
                        translationY = titleShift
                    },
                ) {
                    Text(
                        "Z I G S",
                        color = SolanaSplashColors.mint.copy(alpha = 0.85f),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        letterSpacing = 5.sp,
                    )
                    Text(
                        "Solana Seeker\nEdition",
                        color = Color(0xFFF6F5F2),
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontSize = 36.sp,
                            lineHeight = 40.sp,
                            letterSpacing = (-0.8).sp,
                        ),
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        "Hardware-backed threshold security,\nbuilt for your Seeker.",
                        color = Color(0xFFA7A9B2),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            // Bottom verification CTA
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp).graphicsLayer {
                    alpha = ctaAlpha
                    translationY = ctaShift
                },
            ) {
                state?.error?.let { err ->
                    Text(
                        err,
                        color = Color(0xFFFFB4AB),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                val busy = state?.busy == true
                Button(
                    onClick = {
                        if (seeker == null || host == null) {
                            finish()
                        } else if (walletIds.isNotEmpty()) {
                            awaitingVerify = true
                            seeker.verifySeeker(host, walletIds)
                        } else if (state?.address != null) {
                            finish()
                        } else {
                            awaitingVerify = true
                            seeker.connect(host)
                        }
                    },
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFF4F3F0),
                        contentColor = SolanaSplashColors.ink,
                        disabledContainerColor = Color(0x66F4F3F0),
                        disabledContentColor = SolanaSplashColors.ink,
                    ),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = SolanaSplashColors.ink,
                        )
                    } else {
                        Text(
                            if (state?.certified == true) "Continue & verify Seeker" else "Continue",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Text(
                    "Enter without Seeker",
                    color = Color(0xFF7D808A),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .clickable(enabled = !busy) { finish() }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }
}
