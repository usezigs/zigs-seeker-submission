package app.zigs.android

import java.math.BigInteger
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeFormatterBuilder

internal data class PrivateSolSwapMark(
    val wire: String, val route: LiveSwapRoute, val deposit: String, val deadline: Instant, val routing: String,
    val recipient: String? = null, val output: String? = null, val minimum: String? = null,
) {
    val approvalCutoff: Instant get() = deadline.minusSeconds(1_800)

    companion object {
        private val date = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
        private const val address = "[1-9A-HJ-NP-Za-km-z]{32,44}"
        private const val amount = "[1-9][0-9]{0,19}"
        private val zec = Regex("""near-private-sol-zec ($address) (\S+) (public|basic)""")
        private val usdc = Regex("""near-private-sol-usdc ($address) (\S+) public ($address) ($amount) ($amount)""")

        fun read(wire: String): PrivateSolSwapMark? {
            zec.matchEntire(wire)?.let {
                val (deposit, end, routing) = it.destructured
                val deadline = deadline(end) ?: return null
                return PrivateSolSwapMark(wire, LiveSwapRoute.SolToZec, deposit, deadline, routing)
            }
            val (deposit, end, recipient, output, minimum) = usdc.matchEntire(wire)?.destructured ?: return null
            val deadline = deadline(end) ?: return null
            if (output.toULongOrNull() == null || minimum.toULongOrNull() == null ||
                BigInteger(minimum) > BigInteger(output) || deposit == recipient) return null
            return PrivateSolSwapMark(wire, LiveSwapRoute.PrivateSolToUsdc, deposit, deadline, "public",
                recipient, output, minimum)
        }

        fun from(quote: LiveSwapQuote): PrivateSolSwapMark {
            val end = date.format(quote.cutoff)
            val mark = when (quote.request.route) {
                LiveSwapRoute.SolToZec -> "near-private-sol-zec ${quote.deposit} $end ${quote.request.routing}"
                LiveSwapRoute.PrivateSolToUsdc -> "near-private-sol-usdc ${quote.deposit} $end public " +
                    "${quote.request.addresses.recipient} ${quote.output} ${quote.minimum}"
                LiveSwapRoute.ZecToSol -> throw WalletFlowError("This swap uses a Zcash deposit.")
            }
            return read(mark) ?: throw WalletFlowError("The swap deposit terms could not be verified.")
        }

        private fun deadline(value: String): Instant? = runCatching { Instant.parse(value) }.getOrNull()
            ?.takeIf { date.format(it) == value }
    }
}

internal data class PrivateSolSwapTerms(
    val mark: PrivateSolSwapMark, val units: String, val payout: String, val refund: String,
    val output: String, val minimum: String, val slippageBps: Int,
) {
    fun fingerprint(): String = MessageDigest.getInstance("SHA-256").digest(doc(
        "swap" to mark.wire, "amount" to units, "payout" to payout, "refund" to refund,
        "output" to output, "minimum" to minimum, "slippageBps" to slippageBps,
    ).toString().encodeToByteArray()).hex()

    fun matches(quote: LiveSwapQuote): Boolean = mark == PrivateSolSwapMark.from(quote) &&
        units == quote.request.estimate.amount && payout == quote.request.addresses.recipient &&
        refund == quote.request.addresses.refund && output == quote.output && minimum == quote.minimum &&
        slippageBps == quote.request.estimate.slippageBps
}

internal class PrivateSolSwapFunding(
    private val mode: SolanaSetupMode, private val provider: LiveSwapQuotes, private val zecAddress: () -> String?,
    private val now: () -> Instant = Instant::now,
) {
    fun expiry(mark: PrivateSolSwapMark): Long = minOf(now().plusSeconds(23 * 3_600), mark.approvalCutoff).epochSecond

    fun withinWindow(mark: PrivateSolSwapMark): Boolean = now() < mark.approvalCutoff

    suspend fun check(mark: PrivateSolSwapMark, units: String, refund: String, expiry: Long): PrivateSolSwapTerms {
        require(mode == SolanaSetupMode.PrivateMainnet) { "Private SOL swaps use Mainnet." }
        require(withinWindow(mark) && now().epochSecond < expiry && expiry <= mark.approvalCutoff.epochSecond) {
            "The swap approval window closed or the withdrawal has the wrong expiry."
        }
        val payout = mark.recipient ?: zecAddress() ?: throw WalletFlowError("Verify this wallet’s Zcash receiving address.")
        val own = LiveSwapAddresses(mark.route, payout, refund, "Proposing device’s SOL refund address")
        val terms = provider.privateSolFundingTerms(mark, units, own)
        require((mark.recipient != null || payout == zecAddress()) && withinWindow(mark) && now().epochSecond < expiry) {
            "Review the swap again to check the latest terms."
        }
        return terms
    }
}
