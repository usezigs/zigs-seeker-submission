package app.zigs.android

import java.math.BigInteger

internal data class SolanaSwapCredit(val txId: String, val slot: Long, val lamports: Long)

internal data class VerifiedZecSwapPayout(val zecTxId: String, val credits: List<SolanaSwapCredit>) {
    val lamports: BigInteger get() = credits.fold(BigInteger.ZERO) { total, entry ->
        total + BigInteger.valueOf(entry.lamports)
    }
}

internal fun LiveSwapQuote.matchesZecDeposit(payment: PaymentReview): Boolean =
    request.route == LiveSwapRoute.ZecToSol &&
        payment.swap == ZecSwapMarker.Tagged(cutoff, request.routing) &&
        payment.recipients.singleOrNull()?.let { it.to == deposit && it.memo.isEmpty() } == true &&
        payment.amount.toString() == request.estimate.amount

internal fun verifyZecSwapPayout(
    quote: LiveSwapQuote, progress: LiveSwapProgress, deposit: PaymentReview,
    scanned: (String) -> Boolean, rpc: PublicSolanaRpc,
): VerifiedZecSwapPayout? {
    if (progress.status != LiveSwapStatus.PayoutReported || !quote.matchesZecDeposit(deposit) ||
        progress.originTxs.none { it.equals(deposit.txid, ignoreCase = true) } || !scanned(deposit.txid)) return null
    val reported = progress.destinationTxs.distinct()
    if (reported.isEmpty()) return null
    rpc.verifyGenesis()
    val credits = reported.map { signature ->
        rpc.finalizedSwapCredit(signature, quote.request.addresses.recipient, quote.quotedAt.epochSecond - 60) ?: return null
    }
    val confirmed = VerifiedZecSwapPayout(deposit.txid, credits)
    return confirmed.takeIf { it.lamports.signum() > 0 }
}
