package app.zigs.android

import java.math.BigInteger
import java.time.Duration
import java.time.Instant
import okhttp3.Response
import org.json.JSONObject

internal enum class LiveSwapRoute(
    val from: SwapAsset, val to: SwapAsset, val path: String, val privacy: String,
) {
    ZecToSol(SwapAsset.Zec, SwapAsset.Sol, "/near/swap-zec", "basic"),
    SolToZec(SwapAsset.Sol, SwapAsset.Zec, "/near/swap-sol-group", "basic"),
    PrivateSolToUsdc(SwapAsset.Sol, SwapAsset.Usdc, "/near/swap-sol-usdc", "public");
}

internal data class LiveSwapAddresses(
    val route: LiveSwapRoute, val recipient: String, val refund: String, val refundLabel: String,
)

internal data class LiveSwapRequest(
    val estimate: SwapQuoteRequest, val addresses: LiveSwapAddresses, val routing: String = addresses.route.privacy,
) {
    val route get() = addresses.route
}

internal data class LiveSwapQuote(
    val request: LiveSwapRequest, val deposit: String, val output: String, val minimum: String,
    val cutoff: Instant, val quotedAt: Instant, val evidence: String,
)

internal enum class LiveSwapStatus(val label: String, val terminal: Boolean = false) {
    Unknown("Provider has yet to confirm this swap"),
    Pending("Waiting for deposit"),
    DepositReported("Deposit reported by NEAR Intents"),
    Incomplete("NEAR Intents reports an incomplete deposit"),
    Processing("NEAR Intents is processing the swap"),
    PayoutReported("NEAR Intents reports the payout was sent", true),
    RefundReported("NEAR Intents reports the refund was sent", true),
    Failed("NEAR Intents reports the swap failed", true),
    Other("NEAR Intents returned an unrecognized status"),
}

internal data class LiveSwapProgress(
    val status: LiveSwapStatus, val originTxs: List<String> = emptyList(),
    val destinationTxs: List<String> = emptyList(),
)

internal data class SwapAvailability(val standard: Boolean, val privateUsdc: Boolean)

internal class LiveSwapQuotes(
    private val gateway: SwapQuotes, private val signature: NearSwapSignature = NearSwapSignature(),
    private val now: () -> Instant = Instant::now,
) {
    suspend fun availability(): SwapAvailability = gateway.request("/") { response ->
        if (!response.isSuccessful) return@request SwapAvailability(false, false)
        val prefix = response.body?.byteStream()?.readNBytes(24_576)?.decodeToString().orEmpty()
        val tag = htmlRoot.find(prefix)?.value.orEmpty()
        val standard = liveFlag.containsMatchIn(tag) && !planFlag.containsMatchIn(tag)
        SwapAvailability(standard, standard && usdcFlag.containsMatchIn(tag))
    }

    suspend fun open(ask: LiveSwapRequest): LiveSwapQuote {
        validate(ask)
        ensure(ask.routing == ask.route.privacy)
        val fields = doc("amount" to ask.estimate.amount, "slippageBps" to ask.estimate.slippageBps,
            "recipient" to ask.addresses.recipient, "refundTo" to ask.addresses.refund,
            "confidentiality" to ask.routing)
        return gateway.request(ask.route.path, fields) { response ->
            val body = json(response)
            if (!response.isSuccessful) throw refusal(response.code, body, ask.estimate)
            authenticate(body, ask, fresh = true)
        }
    }

    fun restore(ask: LiveSwapRequest, evidence: String): LiveSwapQuote {
        validate(ask)
        return authenticate(JSONObject(evidence), ask, fresh = false)
    }

    suspend fun status(quote: LiveSwapQuote): LiveSwapProgress {
        val path = "/near/status?depositAddress=${quote.deposit}"
        return gateway.request(path) { response ->
            val body = json(response)
            if (response.code == 404 && body.text("error") == "unknown") {
                return@request LiveSwapProgress(LiveSwapStatus.Unknown)
            }
            if (!response.isSuccessful) throw WalletFlowError("Swap status is unavailable. Try again.")
            val (checked, progress) = checkedStatus(body, quote.request)
            ensure(checked.deposit == quote.deposit && checked.output == quote.output &&
                checked.minimum == quote.minimum && checked.cutoff == quote.cutoff &&
                checked.quotedAt == quote.quotedAt)
            progress
        }
    }

    suspend fun zecFundingTerms(
        recipient: String, amount: Long, marker: ZecSwapMarker.Tagged, own: LiveSwapAddresses,
    ): ZecSwapTerms {
        ensure(own.route == LiveSwapRoute.ZecToSol && validAddress(SwapAsset.Zec, recipient, transparent = true))
        return gateway.request("/near/status?depositAddress=$recipient") { response ->
            if (!response.isSuccessful) throw WalletFlowError("NEAR Intents could not confirm the swap deposit.")
            val body = json(response)
            val request = body.getJSONObject("signedQuote").getJSONObject("quoteRequest")
            val slippage = swapSlippage.firstOrNull { it.toLong() == request.whole("slippageTolerance") }
                ?: throw unverified()
            val ask = LiveSwapRequest(SwapQuoteRequest(SwapAsset.Zec, SwapAsset.Sol, amount.toString(), slippage),
                own, marker.routing)
            validate(ask)
            val (quote, progress) = checkedStatus(body, ask)
            ensure(quote.deposit == recipient && quote.cutoff == marker.cutoff)
            val deposited = body.text("depositedAmount")
            ensure(progress.status == LiveSwapStatus.Pending && body.optJSONArray("originTxs")?.length() == 0 &&
                (body.isNull("depositedAmount") || deposited?.matches(Regex("0+")) == true))
            ZecSwapTerms(recipient, amount, own.recipient, own.refund, quote.output, quote.minimum, slippage, marker)
        }
    }

    suspend fun solFundingTerms(marker: PublicSolSwapMark, units: String, own: LiveSwapAddresses): SolToZecTerms {
        ensure(own.route == LiveSwapRoute.SolToZec)
        val terms = solFundingQuote(marker.deposit, units, marker.cutoff, marker.routing, own)
        return SolToZecTerms(marker, units, own.recipient, own.refund, terms.output, terms.minimum,
            terms.slippageBps)
    }

    suspend fun privateSolFundingTerms(mark: PrivateSolSwapMark, units: String, own: LiveSwapAddresses): PrivateSolSwapTerms {
        ensure(own.route == mark.route)
        val terms = solFundingQuote(mark.deposit, units, mark.deadline, mark.routing, own)
        if (mark.route == LiveSwapRoute.PrivateSolToUsdc) {
            ensure(own.recipient == mark.recipient && terms.output == mark.output && terms.minimum == mark.minimum)
        }
        return PrivateSolSwapTerms(mark, units, own.recipient, own.refund, terms.output, terms.minimum,
            terms.slippageBps)
    }

    private suspend fun solFundingQuote(deposit: String, units: String, cutoff: Instant,
        routing: String, own: LiveSwapAddresses): FundingQuote {
        ensure(validAddress(SwapAsset.Sol, deposit, transparent = true))
        return gateway.request("/near/status?depositAddress=$deposit") { response ->
            if (!response.isSuccessful) throw WalletFlowError("NEAR Intents could not confirm the swap deposit.")
            val body = json(response)
            val request = body.getJSONObject("signedQuote").getJSONObject("quoteRequest")
            val slippage = swapSlippage.firstOrNull { it.toLong() == request.whole("slippageTolerance") }
                ?: throw unverified()
            val estimate = SwapQuoteRequest(SwapAsset.Sol, own.route.to, units, slippage)
            val ask = LiveSwapRequest(estimate, own, routing)
            validate(ask)
            val (quote, progress) = checkedStatus(body, ask)
            ensure(quote.deposit == deposit && quote.cutoff == cutoff)
            val deposited = body.text("depositedAmount")
            ensure(progress.status == LiveSwapStatus.Pending && body.optJSONArray("originTxs")?.length() == 0 &&
                (body.isNull("depositedAmount") || deposited?.matches(Regex("0+")) == true))
            if (own.route == LiveSwapRoute.PrivateSolToUsdc) {
                ensure(body.getJSONObject("swap").opt("fundingEnabled") == true)
            }
            FundingQuote(quote.output, quote.minimum, slippage)
        }
    }

    private fun checkedStatus(body: JSONObject, ask: LiveSwapRequest): Pair<VerifiedTerms, LiveSwapProgress> {
        val swap = body.getJSONObject("swap")
        val envelope = body.getJSONObject("signedQuote")
        val checked = verified(envelope, ask, fresh = false)
        ensure(swap.opt("plain") == true && swap.text("from") == ask.route.from.wire && swap.text("to") == ask.route.to.wire &&
            swap.text("recipient") == ask.addresses.recipient && swap.text("refundTo") == ask.addresses.refund &&
            swap.text("confidentiality") == ask.routing && swap.text("amountIn") == ask.estimate.amount &&
            swap.text("amountOut") == checked.output && at(swap, "deadline") == checked.cutoff)
        if (ask.route == LiveSwapRoute.PrivateSolToUsdc) ensure(swap.text("minAmountOut") == checked.minimum)
        return checked to LiveSwapProgress(statuses[body.text("status")] ?: LiveSwapStatus.Other,
            hashes(body, "originTxs"), hashes(body, "destinationTxs"))
    }

    private fun authenticate(body: JSONObject, ask: LiveSwapRequest, fresh: Boolean): LiveSwapQuote {
        val verified = verified(body.getJSONObject("signedQuote"), ask, fresh)
        ensure(body.text("depositAddress") == verified.deposit && body.text("recipient") == ask.addresses.recipient &&
            body.text("refundTo") == ask.addresses.refund && body.text("confidentiality") == ask.routing &&
            body.text("amountIn") == ask.estimate.amount && body.text("amountOut") == verified.output &&
            body.text("minAmountOut") == verified.minimum && at(body, "deadline") == verified.cutoff)
        return LiveSwapQuote(ask, verified.deposit, verified.output, verified.minimum, verified.cutoff,
            verified.quotedAt, body.toString())
    }

    private fun verified(envelope: JSONObject, ask: LiveSwapRequest, fresh: Boolean): VerifiedTerms {
        ensure(envelope.toString().length <= 24_576 && signature.authentic(envelope))
        val request = envelope.getJSONObject("quoteRequest")
        val quote = envelope.getJSONObject("quote")
        val route = ask.route
        // The provider signature covers the payment terms. Routing mode is checked on the gateway response.
        val expected = mapOf("dry" to false, "swapType" to "EXACT_INPUT", "depositType" to "ORIGIN_CHAIN",
            "refundType" to "ORIGIN_CHAIN", "recipientType" to "DESTINATION_CHAIN",
            "originAsset" to route.from.providerId, "destinationAsset" to route.to.providerId,
            "amount" to ask.estimate.amount, "refundTo" to ask.addresses.refund,
            "recipient" to ask.addresses.recipient, "confidentiality" to ask.routing)
        ensure(expected.all { (key, value) -> request.opt(key) == value } &&
            request.whole("slippageTolerance") == ask.estimate.slippageBps.toLong() &&
            extras.all { request.isNull(it) && quote.isNull(it) } && plain(request))
        return terms(envelope, quote, request, ask, fresh)
    }

    private fun terms(
        envelope: JSONObject, quote: JSONObject, request: JSONObject, ask: LiveSwapRequest, fresh: Boolean,
    ): VerifiedTerms {
        val quotedAt = at(envelope, "timestamp")
        val cutoff = at(quote, "deadline")
        val refundAt = at(request, "deadline")
        val current = now()
        ensure(cutoff > quotedAt && cutoff <= refundAt && quotedAt <= current.plusSeconds(60))
        if (fresh) ensure(quotedAt >= current.minusSeconds(600) &&
            cutoff >= current.plus(minQuoteWindow).minusSeconds(60))
        val output = amount(quote, "amountOut")
        val minimum = amount(quote, "minAmountOut")
        val deposit = quote.text("depositAddress") ?: throw unverified()
        ensure(amount(quote, "amountIn") == ask.estimate.amount && BigInteger(minimum) <= BigInteger(output))
        ensure(deposit != ask.addresses.refund && deposit != ask.addresses.recipient &&
            validAddress(ask.route.from, deposit, transparent = true))
        if (ask.route == LiveSwapRoute.PrivateSolToUsdc) {
            ensure(listOf(output, minimum).all { it.toULongOrNull() != null } &&
                (quote.isNull("timeWhenInactive") || at(quote, "timeWhenInactive") >= cutoff))
        }
        return VerifiedTerms(deposit, output, minimum, cutoff, quotedAt)
    }

    private fun validate(ask: LiveSwapRequest) {
        val route = ask.route
        val terms = ask.estimate
        ensure((ask.routing == route.privacy || (route != LiveSwapRoute.PrivateSolToUsdc && ask.routing == "public")) &&
            terms.from == route.from && terms.to == route.to && terms.slippageBps in swapSlippage &&
            swapAtomicAmount.matches(terms.amount) && terms.amount.toULongOrNull() != null)
        ensure(validAddress(route.to, ask.addresses.recipient, transparent = false) &&
            validAddress(route.from, ask.addresses.refund, transparent = true) &&
            ask.addresses.recipient != ask.addresses.refund)
    }

    private data class VerifiedTerms(
        val deposit: String, val output: String, val minimum: String, val cutoff: Instant, val quotedAt: Instant,
    )

    private data class FundingQuote(val output: String, val minimum: String, val slippageBps: Int)

    private companion object {
        val minQuoteWindow = Duration.ofHours(4)
        val htmlRoot = Regex("<html\\b[^>]*>", RegexOption.IGNORE_CASE)
        val liveFlag = Regex("""\sdata-near-live\s*=\s*["']1["']""")
        val usdcFlag = Regex("""\sdata-near-sol-usdc\s*=\s*["']1["']""")
        val planFlag = Regex("""\sdata-wallet-plans\s*=\s*["']1["']""")
        val extras = listOf("depositMemo", "customRecipientMsg", "virtualChainRecipient", "virtualChainRefundRecipient")
        val transaction = Regex("[0-9A-Za-z]{16,128}")
        val statuses = mapOf("PENDING_DEPOSIT" to LiveSwapStatus.Pending, "KNOWN_DEPOSIT_TX" to LiveSwapStatus.DepositReported,
            "INCOMPLETE_DEPOSIT" to LiveSwapStatus.Incomplete, "PROCESSING" to LiveSwapStatus.Processing,
            "SUCCESS" to LiveSwapStatus.PayoutReported, "REFUNDED" to LiveSwapStatus.RefundReported,
            "FAILED" to LiveSwapStatus.Failed)
        val reservedSolana = setOf("11111111111111111111111111111111", "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA",
            "ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL", "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v")

        fun validAddress(asset: SwapAsset, text: String, transparent: Boolean): Boolean = runCatching {
            if (asset == SwapAsset.Zec) {
                val prefix = if (transparent) text.startsWith("t1") || text.startsWith("t3") else text.startsWith("u1")
                prefix && text.length <= 400 && RustEngine.call("payeeAddress", text) == text
            } else {
                text !in reservedSolana && NearBase58.decode(text, 32).any { it != 0.toByte() }
            }
        }.getOrDefault(false)
        fun json(response: Response): JSONObject {
            val bytes = response.body?.byteStream()?.readNBytes(32_769)
            if (bytes == null || bytes.size > 32_768) throw unverified()
            return runCatching { JSONObject(bytes.decodeToString(throwOnInvalidSequence = true)) }
                .getOrElse { JSONObject() }
        }
        fun plain(request: JSONObject): Boolean {
            if (!request.isNull("depositMode") && request.text("depositMode") != "SIMPLE") return false
            if (request.isNull("appFees")) return true
            val fees = request.optJSONArray("appFees") ?: return false
            if (fees.length() == 0) return true
            val fee = fees.optJSONObject(0) ?: return false
            return fees.length() == 1 && fee.text("recipient") ==
                "5880ad2b362620fadf759cbceb1cd5737ce8c6ed7fb8e9942881e6731f9247dd" &&
                (fee.whole("fee") ?: -1L) in 0L..20L && fee.isNull("limitOrderId") &&
                fee.keys().asSequence().all { it in setOf("recipient", "fee", "limitOrderId") }
        }
        fun hashes(body: JSONObject, name: String): List<String> {
            val list = body.optJSONArray(name) ?: return emptyList()
            return (0 until minOf(list.length(), 8)).mapNotNull { (list.opt(it) as? String)?.takeIf(transaction::matches) }
        }
        fun refusal(status: Int, body: JSONObject, ask: SwapQuoteRequest): WalletFlowError {
            val min = body.text("minAmount")?.takeIf(swapAtomicAmount::matches)
            val reason = when {
                status == 404 -> "Live swap quotes are unavailable on this connection."
                status == 429 -> "Too many quote requests. Wait a minute and try again."
                body.text("error") in setOf("routing-unavailable", "confidential-unavailable") ->
                    "NEAR Intents could not confirm the requested routing."
                body.text("error") == "too-low" && min != null -> "This route needs at least ${ask.from.format(min)}."
                else -> "NEAR Intents could not provide a live quote. Try again."
            }
            return WalletFlowError(reason)
        }
        fun ensure(verified: Boolean) { if (!verified) throw unverified() }
        fun unverified() = WalletFlowError("The live swap terms could not be verified.")
        fun amount(body: JSONObject, key: String) = body.text(key)?.takeIf(swapAtomicAmount::matches) ?: throw unverified()
        fun at(body: JSONObject, key: String): Instant =
            body.text(key)?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: throw unverified()
    }
}
