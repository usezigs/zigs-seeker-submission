package app.zigs.android.seeker

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.compositionLocalOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

// Distinct haptic signatures for Seeker-native interactions (#19).
internal object SeekerHaptics {
    fun frameTick(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun qrComplete(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    fun verified(view: View) {
        val code = if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
        view.performHapticFeedback(code)
    }

    fun finalized(view: View, scope: CoroutineScope) {
        scope.launch {
            verified(view)
            delay(110)
            verified(view)
        }
    }
}

// Broadcasts hardware volume-button presses when an air-gap review opts into physical confirm (#8).
internal class HardwareConfirmBus {
    @Volatile var armed: Boolean = false
    val events = MutableSharedFlow<Int>(extraBufferCapacity = 8)
}

internal val LocalHardwareConfirm = compositionLocalOf<HardwareConfirmBus?> { null }
