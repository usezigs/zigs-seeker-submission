package app.zigs.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun WalletModalSheet(
    title: String, closeLabel: String, busy: Boolean, dismiss: () -> Unit,
    name: String = "", expanded: Boolean = false, trailing: Boolean = false, centerOnWide: Boolean = false,
    context: (@Composable () -> Unit)? = null, footer: (@Composable () -> Unit)? = null,
    centerMaxWidth: Dp = 720.dp,
    content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        if (!busy) Box(Modifier.fillMaxSize().pointerInput(dismiss) { detectTapGestures { dismiss() } })
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            val colors = MaterialTheme.colorScheme
            val centered = centerOnWide && maxWidth >= 900.dp && maxHeight >= 480.dp
            val placement = when {
                centered -> Modifier.align(Alignment.Center).widthIn(max = centerMaxWidth).heightIn(max = maxHeight - 48.dp)
                trailing -> Modifier.align(Alignment.CenterEnd).fillMaxHeight().widthIn(max = 500.dp)
                else -> Modifier.align(Alignment.BottomCenter).widthIn(max = 540.dp)
                    .heightIn(max = (maxHeight - if (expanded) 16.dp else 0.dp).coerceAtLeast(0.dp))
            }
            val corners = when {
                centered -> RoundedCornerShape(22.dp)
                trailing -> RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp)
                else -> RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
            }
            Surface(placement.fillMaxWidth().semantics { paneTitle = title }, shape = corners,
                color = colors.surface, border = BorderStroke(1.dp, colors.outlineVariant),
                shadowElevation = 12.dp) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    WalletSheetHeading(title, name, closeLabel, busy, dismiss)
                    context?.invoke()
                    HorizontalDivider(Modifier.padding(bottom = 14.dp))
                    Column(Modifier.weight(1f, fill = expanded || trailing).fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp), content = { content() })
                    if (footer != null) {
                        HorizontalDivider(Modifier.padding(vertical = 10.dp))
                        footer()
                    }
                }
            }
        }
    }
}

@Composable
private fun WalletSheetHeading(title: String, name: String, closeLabel: String, busy: Boolean, dismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            if (name.isNotBlank()) Surface(shape = RoundedCornerShape(12.dp),
                color = colors.surfaceVariant, border = BorderStroke(1.dp, colors.outlineVariant)) {
                Text(name, Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Surface(shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, colors.outlineVariant)) {
            IconButton(onClick = dismiss, enabled = !busy) {
                Glyph(R.drawable.zigs_close, closeLabel)
            }
        }
    }
}
