package app.zigs.android

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val maxSharedPaymentText = 12_000

// One in-memory link can follow the user into the Tor wallet activity. The link never goes into
// a wallet record or saved instance state. A newer share invalidates buttons for the older one.
internal class SharedPaymentInbox {
    private val pending = MutableStateFlow<SharedPaymentLink?>(null)
    val link = pending.asStateFlow()

    fun receive(intent: Intent): Boolean {
        val raw = when (intent.action) {
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return false
                if (uri.scheme !in setOf("zcash", "solana") && !(uri.scheme == "zigs" && uri.host == "pay")) return false
                intent.dataString
            }
            Intent.ACTION_SEND -> {
                if (intent.type != "text/plain") return false
                runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) }.getOrNull()
            }
            else -> return false
        }
        pending.value = SharedPaymentLink(raw?.takeIf { it.length in 1..maxSharedPaymentText }?.toString()?.trim())
        return true
    }

    fun consume(link: SharedPaymentLink): Boolean = pending.compareAndSet(link, null)
}

internal class SharedPaymentLink(val text: String?)
