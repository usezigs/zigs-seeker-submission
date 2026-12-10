package app.zigs.android

import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeFormatterBuilder

internal data class PublicSolSwapMark(val wire: String, val deposit: String, val cutoff: Instant, val routing: String) {
    companion object {
        private val date = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
        private val pattern = Regex("""near-sol-zec ([1-9A-HJ-NP-Za-km-z]{32,44}) (\S+)(?: (public|basic))?""")

        fun read(wire: String): PublicSolSwapMark? {
            val match = pattern.matchEntire(wire) ?: return null
            val (deposit, end, routing) = match.destructured
            val cutoff = runCatching { Instant.parse(end) }.getOrNull() ?: return null
            if (date.format(cutoff) != end) return null
            return PublicSolSwapMark(wire, deposit, cutoff, routing.ifEmpty { "basic" })
        }

        fun from(quote: LiveSwapQuote): PublicSolSwapMark {
            require(quote.request.route == LiveSwapRoute.SolToZec)
            return checkNotNull(read("near-sol-zec ${quote.deposit} ${date.format(quote.cutoff)} ${quote.request.routing}"))
        }
    }
}

internal data class SolToZecTerms(
    val mark: PublicSolSwapMark, val units: String, val payout: String, val refund: String,
    val output: String, val minimum: String, val slippageBps: Int,
) {
    fun fingerprint(): String = MessageDigest.getInstance("SHA-256").digest(doc(
        "swap" to mark.wire, "amount" to units, "payout" to payout, "refund" to refund,
        "output" to output, "minimum" to minimum, "slippageBps" to slippageBps,
    ).toString().encodeToByteArray()).hex()

    fun matches(quote: LiveSwapQuote): Boolean = quote.request.route == LiveSwapRoute.SolToZec &&
        mark.deposit == quote.deposit && mark.cutoff == quote.cutoff && mark.routing == quote.request.routing &&
        units == quote.request.estimate.amount && payout == quote.request.addresses.recipient &&
        refund == quote.request.addresses.refund && output == quote.output && minimum == quote.minimum &&
        slippageBps == quote.request.estimate.slippageBps
}

internal class PublicSolSwapFunding(
    private val network: WalletNetwork, private val provider: LiveSwapQuotes, private val zecAddress: () -> String?,
    private val now: () -> Instant = Instant::now,
) {
    fun withinWindow(mark: PublicSolSwapMark): Boolean = now().plusSeconds(1_800) <= mark.cutoff

    suspend fun check(mark: PublicSolSwapMark, review: SolanaWireReview, refund: String): SolToZecTerms {
        require(network == WalletNetwork.Mainnet) { "SOL-to-ZEC swaps use Mainnet." }
        require(review.kind == SolanaPaymentKind.Sol && review.value("recipient") == mark.deposit) {
            "The reviewed payment does not match the swap deposit."
        }
        require(withinWindow(mark)) { "The swap approval window closed 30 minutes before the deposit cutoff." }
        val payout = zecAddress() ?: throw WalletFlowError("Verify this wallet’s Zcash receiving address.")
        val units = review.value("units") ?: throw WalletFlowError("The SOL deposit amount could not be verified.")
        val own = LiveSwapAddresses(LiveSwapRoute.SolToZec, payout, refund, "Public Solana refund address")
        val terms = provider.solFundingTerms(mark, units, own)
        require(payout == zecAddress() && withinWindow(mark)) { "Review the swap again to check the latest terms." }
        return terms
    }
}
