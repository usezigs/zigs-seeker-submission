package app.zigs.android

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

internal data class PrivateSolanaSendProgress(val label: String, val canRetry: Boolean = false)

internal class PrivateSolanaExecutionProgress(
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private val attempts = mutableMapOf<String, Attempt>()

    suspend fun advance(
        executions: PrivateSolanaExecutions, canContinue: () -> Boolean,
        publish: (Map<String, PrivateSolanaSendProgress>) -> Unit = {},
    ) {
        val candidates = executions.candidates()
        val byId = candidates.associateBy { it.payment.id }
        attempts.entries.removeAll { (id, attempt) ->
            byId[id]?.payment?.proposalSignature != attempt.proposalSignature
        }
        for ((id, candidate) in byId) {
            val attempt = attempts[id] ?: continue
            if (candidate.submission == PrivateSolanaSettlement.Failed && attempt.used >= maxTries &&
                attempt.status?.canRetry != true) {
                attempts[id] = attempt.copy(status = PrivateSolanaSendProgress("Execution failed on Solana", true))
            }
        }
        val selected = candidates.firstOrNull {
            val tried = attempts[it.payment.id]
            it.canSubmit && (tried == null || (tried.used < maxTries && now() >= tried.next))
        }
        if (selected == null || !canContinue()) {
            publish(statuses())
            return
        }
        val payment = selected.payment
        val before = attempts[payment.id] ?: Attempt(payment.proposalSignature)
        attempts[payment.id] = before.copy(status = PrivateSolanaSendProgress("Submitting to Solana…"))
        publish(statuses())
        val after = try {
            val waiting = executions.submit(payment, canContinue)
            if (waiting == null) before.copy(used = before.used + 1, next = now() + retryMillis, status = null)
            else {
                val wait = when (waiting) {
                    PrivateSolanaExecutionWait.FeeFunds -> 15_000L
                    PrivateSolanaExecutionWait.Settlement -> 20_000L
                    else -> retryMillis
                }
                before.copy(next = now() + wait, status = PrivateSolanaSendProgress(waiting.label))
            }
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) {
                attempts[payment.id] = before
                throw error
            }
            failure(before, "The wallet relay did not respond.")
        } catch (error: Exception) {
            val reason = when (error) {
                is WalletFlowError -> error.message
                is IllegalArgumentException -> error.message?.takeIf { it.endsWith(".") && it.length <= 100 }
                else -> null
            }
            failure(before, reason ?: "The payment could not be submitted. Check the connection.")
        } catch (_: LinkageError) {
            failure(before, "The native proving engine could not be loaded.")
        }
        attempts[payment.id] = after
        publish(statuses())
    }

    fun retry(id: String) {
        if (attempts[id]?.status?.canRetry == true) attempts.remove(id)
    }

    fun clear() = attempts.clear()

    private fun failure(before: Attempt, reason: String): Attempt {
        val used = before.used + 1
        val label = if (used < maxTries) "$reason Retrying automatically." else reason
        return before.copy(used = used, next = now() + retryMillis,
            status = PrivateSolanaSendProgress(label, canRetry = used >= maxTries))
    }

    private fun statuses() = attempts.mapNotNull { (id, attempt) ->
        attempt.status?.let { id to it }
    }.toMap()

    private data class Attempt(
        val proposalSignature: String, val used: Int = 0, val next: Long = 0,
        val status: PrivateSolanaSendProgress? = null,
    )

    private companion object {
        const val maxTries = 3
        const val retryMillis = 5_000L
    }
}
