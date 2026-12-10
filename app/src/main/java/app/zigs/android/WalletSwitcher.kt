package app.zigs.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

internal data class WalletSwitchActions(
    val select: (String) -> Unit,
    val reorder: (List<String>, List<String>) -> Unit,
    val showLibrary: () -> Unit,
)

@Composable
internal fun WalletSwitchTrigger(page: WalletPage, actions: WalletSwitchActions?, fallback: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val wallets = page.wallets.filter { it.canSwitchDirectly }
    val canSwitch = actions != null && wallets.any { it.id == page.walletGroup }
    var expanded by remember(page.walletGroup) { mutableStateOf(false) }
    val close = { expanded = false }
    Box(modifier) {
        Surface(onClick = { if (canSwitch) expanded = true else fallback() }, enabled = !page.busy,
            color = MaterialTheme.colorScheme.background, shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().semantics {
                stateDescription = if (expanded) "Wallet switcher open" else "Active wallet"
            }) {
            Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                WalletArtwork(page.setupArtIdentity(), WalletArtworkSize.Mark, Modifier.size(38.dp))
                Column(Modifier.weight(1f, fill = false)) {
                    Text(page.walletName, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                    Text(page.rules.network.label, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box(Modifier.graphicsLayer { rotationZ = if (!canSwitch) 0f else if (expanded) -90f else 90f }) {
                    Glyph(R.drawable.zigs_chevronright, if (canSwitch) "Switch wallet" else null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (actions != null && canSwitch && expanded) {
            SavedWalletMenu(wallets, page.walletGroup, page.busy, actions, close)
        }
    }
}

@Composable
private fun SavedWalletMenu(wallets: List<SavedWallet>, current: String?, busy: Boolean,
    actions: WalletSwitchActions, close: () -> Unit,
) {
    val ids = wallets.map { it.id }
    val gap = with(LocalDensity.current) { 2.dp.roundToPx() }
    val state = remember(gap) { WalletMenuOrder(ids, gap) }
    LaunchedEffect(ids, busy) {
        if (state.order.toSet() != ids.toSet() || !busy && state.drag?.released != false) state.reconcile(ids)
    }
    val scroll = rememberScrollState()
    val motion = walletMotionEnabled()
    FollowWalletDrag(state, scroll, motion)
    val selectedFocus = remember { FocusRequester() }
    val menuFocus = remember { FocusRequester() }
    var focused by remember { mutableStateOf<String?>(null) }
    var announcement by remember { mutableStateOf("") }
    val defaultWidth = minOf(360, (LocalConfiguration.current.screenWidthDp - 24).coerceAtLeast(160)).dp
    val byId = wallets.associateBy { it.id }
    fun commit(before: List<String>, order: List<String>, id: String) {
        val name = byId[id]?.name ?: return
        if (before == order || before.toSet() != order.toSet()) return
        announcement = "$name, position ${order.indexOf(id) + 1} of ${order.size}."
        actions.reorder(before, order)
    }
    fun move(id: String, direction: Int) = commit(ids, moveWalletInOrder(state.order, id, direction), id)
    DropdownMenu(expanded = true, onDismissRequest = close, modifier = Modifier.width(defaultWidth).onPreviewKeyEvent {
        val id = focused ?: current
        if (id == null || busy || state.drag != null || it.type != KeyEventType.KeyDown || !it.isAltPressed) {
            false
        } else when (it.key) {
            Key.DirectionUp -> { move(id, -1); true }
            Key.DirectionDown -> { move(id, 1); true }
            else -> false
        }
    }.focusRequester(menuFocus).focusable(),
        scrollState = scroll, shape = RoundedCornerShape(18.dp), border = BorderStroke(
            1.dp, MaterialTheme.colorScheme.outlineVariant), containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp, shadowElevation = 12.dp) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Your wallets", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = close) { Glyph(R.drawable.zigs_close, "Close wallet switcher") }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp).selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            state.order.forEachIndexed { index, id ->
                val wallet = byId[id] ?: return@forEachIndexed
                key(id) {
                    WalletMenuRow(wallet, id == current, state, index, busy,
                        focus = selectedFocus.takeIf { id == current }, focusChanged = { hasFocus ->
                            if (hasFocus) focused = id
                            else if (focused == id) focused = null
                        }, open = {
                            close()
                            if (id != current) actions.select(id)
                        }, move = { direction -> move(id, direction) }, finishDrag = { commit(ids, state.order, id) })
                }
            }
        }
        if (ids.size > 1) Text(announcement.ifEmpty { "Drag to reorder, or hold Alt and press ↑ or ↓." },
            Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { close(); actions.showLibrary() }, enabled = !busy,
            modifier = Modifier.padding(start = 4.dp)) { Text("Wallet home") }
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(current, windowFocused) {
            if (windowFocused && focused == null) {
                withFrameNanos { }
                if (current !in byId || !selectedFocus.requestFocus()) menuFocus.requestFocus()
            }
        }
    }
}

@Composable
private fun WalletMenuRow(wallet: SavedWallet, selected: Boolean, state: WalletMenuOrder, index: Int, busy: Boolean,
    focus: FocusRequester?, focusChanged: (Boolean) -> Unit, open: () -> Unit, move: (Int) -> Unit, finishDrag: () -> Unit,
) {
    val id = wallet.id
    val colors = MaterialTheme.colorScheme
    val moving = state.drag?.id == id
    val latestFinish by rememberUpdatedState(finishDrag)
    val useFocus = if (focus == null) Modifier else Modifier.focusRequester(focus)
    Surface(Modifier.fillMaxWidth().onSizeChanged { state.heights[id] = it.height }.zIndex(if (moving) 1f else 0f)
        .graphicsLayer { translationY = state.translation(id) },
        shape = RoundedCornerShape(9.dp), color = if (selected || moving) colors.surfaceContainerHigh else colors.surface) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 64.dp).then(useFocus).onFocusChanged {
                focusChanged(it.isFocused)
            }.selectable(selected, enabled = state.drag == null, role = Role.RadioButton, onClick = {
                if (!busy) open()
            })
                .semantics {
                    if (busy) disabled()
                    customActions = buildList {
                        if (!busy && state.drag == null) {
                            if (index > 0) add(CustomAccessibilityAction("Move up") { move(-1); true })
                            if (index < state.order.lastIndex) add(CustomAccessibilityAction("Move down") { move(1); true })
                        }
                    }
                }.padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                WalletArtwork(wallet.artwork, WalletArtworkSize.Mark, Modifier.size(32.dp))
                Column(Modifier.weight(1f)) {
                    Text(wallet.name, style = MaterialTheme.typography.titleSmall)
                    Text(wallet.rules.network.label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    Text(wallet.rules.summary, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (selected) Text("Current", style = MaterialTheme.typography.labelSmall)
            }
            if (state.order.size > 1) Box(Modifier.size(48.dp).pointerInput(id, busy) {
                if (!busy) awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val start = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                        ?: return@awaitEachGesture
                    state.begin(id)
                    // Include the touch slop so the row stays under the finger from where it was grabbed.
                    state.move(start.position.y - down.position.y)
                    val ended = verticalDrag(start.id) { change ->
                        state.move(change.positionChange().y)
                        change.consume()
                    }
                    if (!ended) state.cancel(id) else if (state.release(id)) latestFinish()
                }
            }, contentAlignment = Alignment.Center) {
                Glyph(R.drawable.zigs_grip, "Reorder ${wallet.name}", tint = colors.onSurfaceVariant)
            }
        }
    }
}
