package app.zigs.android

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

private const val walletOpeningTimeoutMs = 1500L

internal class WalletOpeningTilePress {
    private var releasedAt: Long? = null
    private var bounds: Rect? = null

    fun modifier(): Modifier = Modifier.onGloballyPositioned { bounds = it.boundsInRoot() }.pointerInput(this) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            releasedAt = null
            do {
                val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                val pointer = changes.firstOrNull { it.id == down.id } ?: break
                // Surface owns the click. We only mark its pointer activation, even if Surface consumes the gesture.
                if (pointer.changedToUpIgnoreConsumed()) releasedAt = SystemClock.elapsedRealtime()
            } while (pointer.pressed)
        }
    }

    fun consume(): Rect? {
        val whenReleased = releasedAt ?: return null
        releasedAt = null
        return bounds.takeIf { SystemClock.elapsedRealtime() - whenReleased in 0..120 }
    }
}

internal data class WalletOpeningRequest(
    val wallet: String, val identity: WalletArtIdentity, val source: Rect, val viewport: Rect, val expiresAt: Long,
)

internal class WalletOpeningSelection {
    var viewport by mutableStateOf(Rect.Zero)
    var request by mutableStateOf<WalletOpeningRequest?>(null)
        private set

    fun select(wallet: SavedWallet, source: Rect) {
        val identity = wallet.artwork ?: return
        if (wallet.individualPending || wallet.businessCreation?.attached == false ||
            !source.overlaps(viewport) || source.width <= 0f || source.height <= 0f) return
        request = WalletOpeningRequest(wallet.id, identity, source.translate(-viewport.topLeft), viewport,
            SystemClock.elapsedRealtime() + walletOpeningTimeoutMs)
    }

    fun clear(expected: WalletOpeningRequest? = request) {
        if (request === expected) request = null
    }
}

internal val LocalWalletOpening = staticCompositionLocalOf<WalletOpeningSelection?> { null }

@Composable
internal fun WalletOpeningHost(page: WalletPage, overview: Boolean, inFlow: Boolean, blocked: Boolean,
    content: @Composable () -> Unit,
) {
    val motion = walletMotionEnabled()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val stage by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val enabled = motion && stage.isAtLeast(Lifecycle.State.RESUMED) && inFlow && !blocked
    val selection = remember { WalletOpeningSelection() }
    val request = selection.request
    val wrongWallet = request != null && page.walletGroup != null && page.walletGroup != request.wallet
    val valid = enabled && !wrongWallet && request != null && selection.viewport == request.viewport
    val ready = valid && overview && !page.loading && page.walletGroup == request?.wallet &&
        page.setupArtIdentity() == request?.identity
    val assets = LocalContext.current.assets
    var artwork by remember(request) { mutableStateOf<WalletOpeningArtwork?>(null) }

    LaunchedEffect(request, valid) {
        val opening = request ?: return@LaunchedEffect
        if (!valid) selection.clear(opening)
        else {
            delay((opening.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            if (artwork == null) selection.clear(opening)
        }
    }
    LaunchedEffect(request, ready) {
        if (request != null && ready && artwork == null) {
            val drawn = loadWalletOpeningArtwork(assets, request.identity)
            if (drawn == null || SystemClock.elapsedRealtime() > request.expiresAt) selection.clear(request)
            else artwork = drawn
        }
    }
    val scene = artwork.takeIf { ready }
    LaunchedEffect(request, ready, artwork) {
        if (artwork != null && !ready) selection.clear(request)
    }
    BackHandler(enabled = scene != null) { selection.clear(request) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { selection.viewport = it.boundsInRoot() }.onPreviewKeyEvent {
        if (scene == null) false
        else {
            selection.clear(request)
            true
        }
    }) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalWalletOpening provides selection.takeIf { enabled }) { content() }
        }
        if (request != null && scene != null) {
            WalletOpeningScene(request.source, scene) { selection.clear(request) }
        }
    }
}
