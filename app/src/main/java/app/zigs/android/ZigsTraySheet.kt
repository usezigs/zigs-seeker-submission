package app.zigs.android

import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Standardized 5-level mobile haptic grammar across Zigs:
 * - [tick]: keypad press, chart scrubber point, pull-to-refresh release
 * - [select]: tab switch, pill toggle, vault card snap
 * - [confirm]: slide-to-confirm lock, approval sign-off
 * - [success]: double-pulse celebration on broadcast / confirmed action
 * - [warning]: invalid input, low health factor, or blocked action
 */
internal object ZigsHapticGrammar {
    fun tick(view: View) {
        val code = if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.TEXT_HANDLE_MOVE
        else HapticFeedbackConstants.CLOCK_TICK
        runCatching { view.performHapticFeedback(code) }
    }

    fun select(view: View) {
        val code = if (Build.VERSION.SDK_INT >= 23) HapticFeedbackConstants.CONTEXT_CLICK
        else HapticFeedbackConstants.CLOCK_TICK
        runCatching { view.performHapticFeedback(code) }
    }

    fun confirm(view: View) {
        val code = if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
        else HapticFeedbackConstants.LONG_PRESS
        runCatching { view.performHapticFeedback(code) }
    }

    fun success(view: View, scope: CoroutineScope) {
        scope.launch {
            confirm(view)
            delay(105)
            confirm(view)
        }
    }

    fun warning(view: View) {
        val code = if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT
        else HapticFeedbackConstants.LONG_PRESS
        runCatching { view.performHapticFeedback(code) }
    }
}

/**
 * Spring-physics morphing bottom-sheet tray (Family Wallet pattern).
 * Dynamically animates height as multi-step content changes inside the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ZigsTraySheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = 0.82f,
                        stiffness = 380f,
                    ),
                ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}

/**
 * Physical Slide-to-Confirm gesture pill with progressive haptic ticks and accessibility fallback.
 */
@Composable
internal fun ZigsSlideToConfirm(
    label: String,
    confirmedLabel: String = "Confirmed",
    enabled: Boolean = true,
    accentColor: Color = Color(0xFF14F195),
    onConfirm: () -> Unit,
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val thumbSize = 48.dp
    val trackHeight = 56.dp
    val pad = 4.dp

    val dragX = remember { Animatable(0f) }
    var confirmed by remember { mutableStateOf(false) }
    var crossedMidpoint by remember { mutableStateOf(false) }

    LaunchedEffect(enabled) {
        if (!enabled && !confirmed) dragX.snapTo(0f)
    }

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(trackHeight)
            .clip(CircleShape)
            .background(
                if (confirmed) accentColor.copy(alpha = 0.22f)
                else MaterialTheme.colorScheme.surfaceContainerHigh,
            )
            .semantics {
                role = Role.Button
                contentDescription = label
                if (enabled && !confirmed) {
                    onClick(label = label) {
                        confirmed = true
                        ZigsHapticGrammar.confirm(view)
                        onConfirm()
                        true
                    }
                }
            },
    ) {
        val maxDragPx = with(density) { (maxWidth - thumbSize - pad * 2).toPx().coerceAtLeast(1f) }
        val progress = (dragX.value / maxDragPx).coerceIn(0f, 1f)

        // Progressive fill trail behind thumb
        Box(
            Modifier
                .fillMaxWidth(fraction = (0.12f + progress * 0.88f).coerceIn(0f, 1f))
                .height(trackHeight)
                .background(
                    Brush.horizontalGradient(
                        listOf(accentColor.copy(alpha = 0.14f), accentColor.copy(alpha = 0.34f)),
                    ),
                ),
        )

        // Track label fades as thumb approaches completion
        Text(
            text = if (confirmed) confirmedLabel else label,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (confirmed) accentColor else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .align(Alignment.Center)
                .alpha(if (confirmed) 1f else (1f - progress * 1.15f).coerceIn(0.15f, 1f)),
        )

        // Draggable thumb
        Surface(
            shape = CircleShape,
            color = if (enabled) accentColor else MaterialTheme.colorScheme.outlineVariant,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = pad)
                .offset { IntOffset(dragX.value.roundToInt(), 0) }
                .size(thumbSize)
                .draggable(
                    enabled = enabled && !confirmed,
                    orientation = Orientation.Horizontal,
                    state = rememberDraggableState { delta ->
                        val next = (dragX.value + delta).coerceIn(0f, maxDragPx)
                        scope.launch { dragX.snapTo(next) }
                        val ratio = next / maxDragPx
                        if (ratio >= 0.5f && !crossedMidpoint) {
                            crossedMidpoint = true
                            ZigsHapticGrammar.tick(view)
                        } else if (ratio < 0.45f && crossedMidpoint) {
                            crossedMidpoint = false
                        }
                    },
                    onDragStopped = {
                        if (dragX.value / maxDragPx >= 0.86f) {
                            confirmed = true
                            ZigsHapticGrammar.confirm(view)
                            scope.launch {
                                dragX.animateTo(
                                    maxDragPx,
                                    spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 420f),
                                )
                            }
                            onConfirm()
                        } else {
                            crossedMidpoint = false
                            scope.launch {
                                dragX.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 420f))
                            }
                        }
                    },
                ),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Glyph(
                    if (confirmed) R.drawable.zigs_approvals else R.drawable.zigs_chevronright,
                    tint = Color(0xFF09090B),
                )
            }
        }
    }
}

/**
 * Phase 16: Lightweight pulsing skeleton placeholder that honors system reduced-motion settings.
 */
@Composable
internal fun ZigsSkeletonBox(
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 16.dp,
    cornerRadius: androidx.compose.ui.unit.Dp = 8.dp,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val reducedMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
    val alpha = if (reducedMotion) {
        0.38f
    } else {
        val pulse = rememberInfiniteTransition(label = "zigs-skeleton")
        pulse.animateFloat(
            initialValue = 0.25f,
            targetValue = 0.58f,
            animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
            label = "zigs-skeleton-alpha",
        ).value
    }
    Box(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(cornerRadius))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = alpha)),
    )
}

@Composable
internal fun ZigsSkeletonCard(lines: Int = 3) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (i in 0 until lines) {
                val frac = when (i) {
                    0 -> 0.45f
                    lines - 1 -> 0.7f
                    else -> 1f
                }
                ZigsSkeletonBox(
                    modifier = Modifier.fillMaxWidth(frac),
                    height = if (i == 0) 18.dp else 14.dp,
                )
            }
        }
    }
}
