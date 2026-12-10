package app.zigs.android

internal const val zecWindowClosed = "Too late to send"

internal data class ZecPaymentWindow(val closed: Boolean, val secondsLeft: Long)

internal data class ZecPaymentDeadline(val window: ZecPaymentWindow, val observedAt: Long) {
    fun remainingSeconds(now: Long): Long =
        (window.secondsLeft - (now - observedAt).coerceAtLeast(0) / 1_000).coerceAtLeast(0)
}

internal fun zecPaymentWindow(network: WalletNetwork, expiry: Long, height: Long): ZecPaymentWindow {
    val state = RustEngine.document("expiryState", network.wire, expiry, height)
    return ZecPaymentWindow(state.getBoolean("expired"), state.getLong("seconds_left"))
}
