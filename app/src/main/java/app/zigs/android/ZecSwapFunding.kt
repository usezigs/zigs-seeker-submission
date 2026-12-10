package app.zigs.android

import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeFormatterBuilder

internal sealed interface ZecSwapMarker {
    data class Tagged(val cutoff: Instant, val routing: String) : ZecSwapMarker {
        fun note(): String = "Zigs swap ZEC-SOL $routing until ${swapDate.format(cutoff)}."
    }

    data object Unrecognized : ZecSwapMarker
}

private val swapDate = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
private val currentSwapNote = Regex("""Zigs swap ZEC-SOL (public|basic) until (.+)\.""")
private val oldSwapNote = Regex("""ZEC to SOL swap through NEAR Intents\. Pay before (.+)\.""")
private val swapWords = Regex("""\b(swap|near\s*intents|1click)\b""", RegexOption.IGNORE_CASE)
private const val walletPaymentMargin = 30 * 60L

internal fun zecSwapMarker(note: String?, recipients: List<PaymentRecipient>): ZecSwapMarker? {
    if (note == null) return null
    val current = currentSwapNote.matchEntire(note)
    val old = oldSwapNote.matchEntire(note)
    val date = current?.groupValues?.get(2) ?: old?.groupValues?.get(1)
    if (date != null) {
        val parsed = runCatching { Instant.parse(date) }.getOrNull()
        if (parsed != null && swapDate.format(parsed) == date) {
            return ZecSwapMarker.Tagged(parsed, current?.groupValues?.get(1) ?: "basic")
        }
        return ZecSwapMarker.Unrecognized
    }
    return ZecSwapMarker.Unrecognized.takeIf {
        note.startsWith("Zigs swap ZEC-SOL ") || note.startsWith("ZEC to SOL swap through NEAR Intents.") ||
            (swapWords.containsMatchIn(note) && recipients.any { it.to.startsWith('t') })
    }
}

internal data class CheckedZecSwapPayment(val payment: PaymentReview, val terms: ZecSwapTerms)

internal data class ZecSwapTerms(
    val deposit: String, val amount: Long, val payout: String, val refund: String, val output: String,
    val minimum: String, val slippageBps: Int, val marker: ZecSwapMarker.Tagged,
) {
    fun fingerprint(): String {
        val reviewed = doc("deposit" to deposit, "amount" to amount, "payout" to payout,
            "refund" to refund, "output" to output, "minimum" to minimum, "slippageBps" to slippageBps,
            "note" to marker.note())
        return MessageDigest.getInstance("SHA-256").digest(reviewed.toString().encodeToByteArray()).hex()
    }

    fun matches(quote: LiveSwapQuote): Boolean =
        quote.request.route == LiveSwapRoute.ZecToSol && quote.deposit == deposit &&
            quote.request.estimate.amount == amount.toString() && quote.request.addresses.recipient == payout &&
            quote.request.addresses.refund == refund && quote.output == output && quote.minimum == minimum &&
            quote.request.estimate.slippageBps == slippageBps && quote.cutoff == marker.cutoff &&
            quote.request.routing == marker.routing
}

internal class ZecSwapFunding(
    private val network: WalletNetwork, private val provider: LiveSwapQuotes,
    private val addresses: () -> LiveSwapAddresses?, private val now: () -> Instant = Instant::now,
) {
    fun problem(review: PaymentReview): String? {
        val marker = review.swap ?: return null
        if (marker !is ZecSwapMarker.Tagged || review.recipients.singleOrNull()?.let { recipient ->
                recipient.memo.isEmpty() && (recipient.to.startsWith("t1") || recipient.to.startsWith("t3"))
            } != true) return "This payment needs a verified ZEC-to-SOL swap quote."
        if (network != WalletNetwork.Mainnet) return "ZEC-to-SOL swaps use Mainnet."
        if (addresses() == null) return "Verify this wallet’s Solana and public Zcash addresses."
        if (now().plusSeconds(walletPaymentMargin) > marker.cutoff) {
            return "This swap has less than 30 minutes left before its deposit closes."
        }
        return null
    }

    suspend fun check(review: PaymentReview): ZecSwapTerms {
        problem(review)?.let { throw WalletFlowError(it) }
        val marker = review.swap as? ZecSwapMarker.Tagged ?: throw WalletFlowError("The swap payment is unavailable.")
        val own = addresses() ?: throw WalletFlowError("Verify the wallet’s swap addresses.")
        val deposit = review.recipients.single()
        val terms = provider.zecFundingTerms(deposit.to, deposit.amount, marker, own)
        require(own == addresses()) { "The wallet’s swap addresses changed. Review the swap again." }
        problem(review)?.let { throw WalletFlowError(it) }
        return terms
    }
}
