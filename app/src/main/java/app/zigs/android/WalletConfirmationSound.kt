package app.zigs.android

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

private enum class ConfirmationSource { Zcash, PublicSolana, PrivateSolana }

internal class WalletConfirmationTracker {
    private var wallet: String? = null
    private val previouslyConfirmed = mutableMapOf<ConfirmationSource, Set<String>>()

    fun observe(page: WalletPage): Boolean {
        val group = page.walletGroup?.takeIf { page.protection != DeviceProtection.Locked }
        if (group != wallet) {
            wallet = group
            previouslyConfirmed.clear()
        }
        if (group == null) return false
        val current = confirmationSnapshots(page)
        previouslyConfirmed.keys.retainAll(current.keys)
        var newConfirmation = false
        current.forEach { (source, ids) ->
            val prior = previouslyConfirmed.put(source, ids)
            if (prior != null && ids.any { it !in prior }) newConfirmation = true
        }
        return newConfirmation
    }

    private fun confirmationSnapshots(page: WalletPage): Map<ConfirmationSource, Set<String>> = buildMap {
        if (page.connectionError != null) return@buildMap
        if (page.zcashHistoryCurrent) {
            val ids = buildSet {
                page.received.filter { it.confirmed }.mapTo(this) { it.txid }
                page.payments.filter { it.status == "Confirmed on chain" }.mapTo(this) { it.review.txid }
                listOfNotNull(page.publicZecSend, page.zecMove)
                    .filter { it.status == PublicZecPaymentStatus.Confirmed }.mapTo(this) { it.review.txId }
            }
            put(ConfirmationSource.Zcash, ids)
        }
        if (page.solanaHistoryRead && page.solanaPaymentError == null) {
            put(ConfirmationSource.PublicSolana, page.solanaPayments.asSequence()
                .filter { it.status == "Confirmed on chain" && it.kind in setOf(
                    SolanaPaymentKind.Sol, SolanaPaymentKind.Usdc, SolanaPaymentKind.Shield,
                ) }.mapNotNull { it.txId }.toSet())
        }
        if (page.privateSolanaHistoryRead && page.privateSolanaApprovalError == null) {
            put(ConfirmationSource.PrivateSolana, page.privateSolanaReceipts.asSequence()
                .filter { it.status == PrivateSolanaSettlement.Confirmed }.map { it.txId }.toSet())
        }
    }
}

private const val sampleRate = 24_000
private val confirmationPulse by lazy {
    ShortArray(sampleRate * 65 / 1000) { sample ->
        val elapsed = sample.toDouble() / sampleRate
        val attack = (elapsed / 0.003).coerceIn(0.0, 1.0)
        (sin(2 * PI * 880 * elapsed) * attack * exp(-elapsed * 92) * Short.MAX_VALUE * 0.08).toInt().toShort()
    }
}

internal suspend fun playWalletConfirmation() = withContext(Dispatchers.IO) {
    val tick = confirmationPulse
    val track = try {
        AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(tick.size * Short.SIZE_BYTES).build()
    } catch (_: IllegalArgumentException) {
        return@withContext
    } catch (_: UnsupportedOperationException) {
        return@withContext
    }
    try {
        if (track.write(tick, 0, tick.size) == tick.size) {
            track.play()
            delay(110)
        }
    } catch (_: IllegalStateException) {
        // The device may have no available audio output.
    } finally {
        track.release()
    }
}
