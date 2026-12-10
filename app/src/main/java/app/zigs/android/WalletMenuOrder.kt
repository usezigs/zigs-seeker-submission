package app.zigs.android

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

internal fun moveWalletInOrder(ids: List<String>, id: String, direction: Int): List<String> {
    val from = ids.indexOf(id)
    if (from < 0 || direction !in setOf(-1, 1)) return ids
    val to = from + direction
    if (to !in ids.indices) return ids
    return ids.toMutableList().apply { add(to, removeAt(from)) }
}

internal class WalletDrag(val id: String, initial: Float, val before: List<String>) {
    var top by mutableFloatStateOf(initial)
    var released by mutableStateOf(false)
}

internal class WalletMenuOrder(initial: List<String>, private val gap: Int) {
    val heights = mutableMapOf<String, Int>()
    var order by mutableStateOf(initial)
        private set
    var drag by mutableStateOf<WalletDrag?>(null)
        private set

    fun reconcile(ids: List<String>) {
        if (order != ids) {
            order = ids
            drag = null
        }
    }

    fun begin(id: String) {
        if (id in order && heights.containsKey(id)) drag = WalletDrag(id, top(id) + translation(id), order)
    }

    fun move(delta: Float) {
        val active = drag?.takeUnless { it.released } ?: return
        val height = heights[active.id] ?: return
        active.top = (active.top + delta).coerceIn(-height * .25f,
            (order.sumOf { (heights[it] ?: 0) + gap } - height).coerceAtLeast(0) + height * .25f)
        val center = active.top + height / 2f
        val at = order.indexOf(active.id)
        val preceding = order.getOrNull(at - 1)
        val following = order.getOrNull(at + 1)
        val step = when {
            preceding != null && center < center(preceding) -> -1
            following != null && center > center(following) -> 1
            else -> return
        }
        var index = at
        while (index + step in order.indices) {
            val neighbor = order[index + step]
            val distance = center - center(neighbor)
            if (distance * step <= 0f) break
            order = moveWalletInOrder(order, active.id, step)
            index += step
        }
    }

    fun translation(id: String): Float = drag?.takeIf { it.id == id }?.let { it.top - top(id) } ?: 0f

    fun release(id: String): Boolean {
        val active = drag?.takeIf { it.id == id && !it.released } ?: return false
        active.released = true
        return true
    }

    fun cancel(id: String) {
        val active = drag?.takeIf { it.id == id && !it.released } ?: return
        order = active.before
        drag = null
    }

    fun finish(active: WalletDrag) {
        if (drag === active) drag = null
    }

    fun top(id: String): Float = order.takeWhile { it != id }.sumOf { (heights[it] ?: 0) + gap }.toFloat()

    private fun center(id: String): Float = top(id) + (heights[id] ?: 0) / 2f
}

@Composable
internal fun FollowWalletDrag(state: WalletMenuOrder, scroll: ScrollState, motion: Boolean) {
    val drag = state.drag
    val released = drag?.released
    val edge = with(LocalDensity.current) { 48.dp.toPx() }
    val header = with(LocalDensity.current) { 48.dp.toPx() }
    LaunchedEffect(drag, released, motion) {
        if (drag == null) return@LaunchedEffect
        if (released == true) {
            if (motion) {
                val final = state.top(drag.id)
                Animatable(drag.top - final).animateTo(0f, spring(dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow)) { drag.top = final + value }
            }
            state.finish(drag)
        } else {
            while (true) {
                withFrameNanos { }
                val middle = header + drag.top + (state.heights[drag.id] ?: 0) / 2f - scroll.value
                val scrollAmount = when {
                    middle < edge -> ((middle - edge) * .18f).coerceAtLeast(-edge / 3)
                    middle > scroll.viewportSize - edge ->
                        ((middle - scroll.viewportSize + edge) * .18f).coerceAtMost(edge / 3)
                    else -> 0f
                }
                if (scrollAmount != 0f) state.move(scroll.scrollBy(scrollAmount))
            }
        }
    }
}
