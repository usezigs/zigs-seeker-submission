package app.zigs.android

import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val light = lightColorScheme(
    background = Color(0xFFF5F4F1), onBackground = Color(0xFF202020),
    surface = Color.White, onSurface = Color(0xFF202020),
    surfaceVariant = Color(0xFFF4F3EF), onSurfaceVariant = Color(0xFF565654),
    surfaceContainer = Color(0xFFEEEDE8), surfaceContainerHigh = Color(0xFFEEEDE8),
    outline = Color(0xFF777773), outlineVariant = Color(0xFFDCDAD6),
    primary = Color(0xFF202020), onPrimary = Color.White,
    secondaryContainer = Color(0xFFE2E1DD), onSecondaryContainer = Color(0xFF202020),
    error = Color(0xFFA52D37),
)
// #17: True Seeker AMOLED OLED dark palette (#000000 backdrop, #09090B obsidian surface, subtle mint/lavender accents).
private val dark = darkColorScheme(
    background = Color(0xFF050508), onBackground = Color(0xFFF4F3F0),
    surface = Color(0xFF0D0D14), onSurface = Color(0xFFF4F3F0),
    surfaceVariant = Color(0xFF0E0E16), onSurfaceVariant = Color(0xFFA9A9B8),
    surfaceContainer = Color(0xFF08080D), surfaceContainerHigh = Color(0xFF151520),
    outline = Color(0x24FFFFFF), outlineVariant = Color(0x13FFFFFF),
    primary = Color(0xFFF3F2EE), onPrimary = Color(0xFF09090B),
    secondary = Color(0xFFECE4FD), onSecondary = Color(0xFF09090B),
    secondaryContainer = Color(0xFF191A26), onSecondaryContainer = Color(0xFFF4F3F0),
    tertiary = Color(0xFFCFE6E4), onTertiary = Color(0xFF09090B),
    error = Color(0xFFF5A1A9),
)

@OptIn(ExperimentalTextApi::class)
private val brandFont = FontFamily(listOf(400, 500, 600, 700).map { weight ->
    Font(R.font.zigs_manrope, weight = FontWeight(weight),
        variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
})

private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, tracking: Double = 0.0) =
    TextStyle(fontFamily = brandFont, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight,
        letterSpacing = tracking.sp, platformStyle = PlatformTextStyle(includeFontPadding = false),
        fontFeatureSettings = "tnum")

private val typography = Typography(
    displayMedium = type(42, 46, FontWeight.SemiBold, tracking = -0.84),
    displaySmall = type(38, 44, FontWeight.SemiBold, tracking = -0.76),
    headlineMedium = type(28, 36, FontWeight.Medium, -0.45),
    titleLarge = type(20, 28, FontWeight.SemiBold, -0.2),
    titleMedium = type(17, 24, FontWeight.SemiBold, -0.1),
    bodyLarge = type(15, 24, tracking = 0.09),
    bodyMedium = type(14, 22, tracking = 0.08),
    bodySmall = type(13, 20, tracking = 0.08),
    labelLarge = type(14, 20, FontWeight.SemiBold, 0.05),
    labelMedium = type(13, 18, FontWeight.Medium, 0.05),
    labelSmall = type(12, 16, FontWeight.Medium, 0.05),
)

@Composable
internal fun ZigsTheme(appearance: WalletAppearance = WalletAppearance.System, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (appearance.dark(isSystemInDarkTheme())) dark else light,
        typography = typography, content = content)
}

@Composable
internal fun BrandImage(
    asset: String, modifier: Modifier, contentScale: ContentScale = ContentScale.Fit, tint: Color? = null,
) {
    val context = LocalContext.current
    val image = remember(context, asset) {
        context.assets.open(asset).use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = if (asset == "rail-zebra.png") 1 else 2 })
                ?.asImageBitmap()
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        image?.let { Image(it, contentDescription = null, modifier = Modifier.matchParentSize(),
            contentScale = contentScale, colorFilter = tint?.let { ColorFilter.tint(it) }) }
    }
}

@Composable
internal fun Glyph(@DrawableRes drawable: Int, description: String? = null, tint: Color? = null) {
    Icon(painterResource(drawable), contentDescription = description, modifier = Modifier.size(20.dp),
        tint = tint ?: androidx.compose.material3.LocalContentColor.current)
}

@Composable
internal fun ScreenTitle(text: String, description: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
        description?.let { QuietText(it) }
    }
}

@Composable
internal fun QuietText(text: String, modifier: Modifier = Modifier) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium, modifier = modifier)
}

@Composable
internal fun ExactText(value: String) {
    SelectionContainer { Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
}

@Composable
internal fun StatusText(text: String) {
    QuietText(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
internal fun WalletPanel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.25f
    val shape = RoundedCornerShape(20.dp)
    val border = if (isDark) {
        BorderStroke(
            1.dp,
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = 0.11f),
                    Color.White.copy(alpha = 0.075f),
                    Color.White.copy(alpha = 0.05f),
                ),
            ),
        )
    } else {
        BorderStroke(1.dp, scheme.outlineVariant)
    }
    Surface(
        modifier = modifier,
        shape = shape,
        color = if (isDark) Color(0xFF0C0C10) else scheme.surface,
        border = border,
    ) {
        Box(
            Modifier.background(
                if (isDark) {
                    Brush.verticalGradient(
                        listOf(Color(0xFF13131A), Color(0xFF0B0B0F)),
                    )
                } else {
                    Brush.verticalGradient(listOf(scheme.surface, scheme.surface))
                },
            ),
        ) {
            content()
        }
    }
}

@Composable
internal fun SeekerEdgeDivider(modifier: Modifier = Modifier) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.25f
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(
                Brush.horizontalGradient(
                    listOf(
                        Color.Transparent,
                        if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.10f),
                        Color.Transparent,
                    ),
                ),
            ),
    )
}

@Composable
internal fun SeekerShimmerBar(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "seeker-shimmer")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Reverse),
        label = "shimmer-phase",
    )
    val base = MaterialTheme.colorScheme.surfaceContainerHigh
    val highlight = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.22f)
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                Brush.horizontalGradient(
                    listOf(
                        base,
                        highlight.copy(alpha = 0.14f + 0.18f * phase),
                        base,
                    ),
                ),
            ),
    )
}

@Composable
internal fun WalletAction(
    text: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    enabled: Boolean = true,
    primary: Boolean = true,
    @DrawableRes icon: Int? = null,
    contentPadding: PaddingValues? = null,
    action: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.25f
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.975f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy),
        label = "action-scale",
    )
    val target = modifier
        .heightIn(min = 50.dp)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
    val shape = RoundedCornerShape(14.dp)
    val label: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            icon?.let { Glyph(it) }
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
    if (primary) {
        Button(
            onClick = action,
            modifier = target,
            enabled = enabled,
            shape = shape,
            interactionSource = interaction,
            contentPadding = contentPadding ?: ButtonDefaults.ButtonWithIconContentPadding,
        ) { label() }
    } else {
        val border = if (enabled && isDark) {
            BorderStroke(
                1.dp,
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.18f), Color(0xFF2D2D3A)),
                ),
            )
        } else {
            BorderStroke(1.dp, if (enabled) scheme.outline else scheme.outlineVariant)
        }
        OutlinedButton(
            onClick = action,
            modifier = target,
            enabled = enabled,
            shape = shape,
            interactionSource = interaction,
            border = border,
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = if (isDark) Color(0xFF111117) else Color.Transparent,
                contentColor = scheme.onSurface,
            ),
            contentPadding = contentPadding ?: ButtonDefaults.ContentPadding,
        ) { label() }
    }
}

@Composable
internal fun WalletField(
    value: String,
    change: (String) -> Unit,
    label: String,
    busy: Boolean,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    trailing: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.25f
    OutlinedTextField(
        value, change, Modifier.fillMaxWidth(), enabled = !busy, singleLine = singleLine,
        maxLines = maxLines,
        label = { Text(label) }, shape = RoundedCornerShape(14.dp),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        trailingIcon = trailing,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedBorderColor = if (isDark) Color(0xFF2A2A36) else scheme.outline,
            focusedBorderColor = if (isDark) Color(0xFFCBB6FF) else scheme.primary,
            unfocusedContainerColor = if (isDark) Color(0xFF0C0C11) else scheme.surfaceVariant,
            focusedContainerColor = if (isDark) Color(0xFF101018) else scheme.surfaceVariant,
        ),
    )
}
