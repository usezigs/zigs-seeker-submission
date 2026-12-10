package app.zigs.android

import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.Instant
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

internal enum class SwapAsset(val symbol: String, val network: String, val decimals: Int, val wire: String,
    val providerId: String) {
    Zec("ZEC", "Zcash", 8, "zec", "nep141:zec.omft.near"),
    Sol("SOL", "Solana", 9, "sol", "nep141:sol.omft.near"),
    Usdc("USDC", "Solana", 6, "usdc", "nep141:sol-5ce3bf3a31af18be40ba30f721101b4341690186.omft.near");

    fun format(atomic: String): String = "${decimal(atomic).stripTrailingZeros().toPlainString()} $symbol"
    fun decimal(atomic: String): BigDecimal = BigDecimal(BigInteger(atomic), decimals)
}

internal val swapSlippage = listOf(50, 100, 200)
internal const val swapEstimateLifetime = 60_000L
internal val swapAtomicAmount = Regex("[1-9][0-9]{0,39}")

internal data class SwapQuoteInput(val from: SwapAsset, val to: SwapAsset, val amount: String, val slippageBps: Int) {
    fun validated(): SwapQuoteRequest {
        require(from != to) { "Choose different assets." }
        require(slippageBps in swapSlippage) { "Choose an available slippage limit." }
        val entered = amount.trim()
        require(entered.length <= 60 && swapAmountPattern.matches(entered) &&
            entered.substringAfter('.', "").length <= from.decimals) {
            "Enter an amount with up to ${from.decimals} decimal places."
        }
        val value = BigDecimal(entered)
        require(value.signum() > 0) { "Enter an amount greater than zero." }
        require(value <= BigDecimal("1000000000")) { "Enter a smaller amount." }
        return SwapQuoteRequest(from, to, value.movePointRight(from.decimals).toBigIntegerExact().toString(), slippageBps)
    }

    private companion object {
        val swapAmountPattern = Regex("(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")
    }
}

internal data class SwapQuoteRequest(val from: SwapAsset, val to: SwapAsset, val amount: String, val slippageBps: Int)

internal data class SwapEstimate(
    val request: SwapQuoteRequest, val output: String, val minimum: String,
    val quotedAt: Instant?, val durationSeconds: Long?,
) {
    fun rate(): String {
        val input = request.from.decimal(request.amount)
        val rate = request.to.decimal(output).divide(input, 12, RoundingMode.DOWN).stripTrailingZeros()
        return "1 ${request.from.symbol} ≈ ${rate.toPlainString()} ${request.to.symbol}"
    }
}

internal class SwapQuotes(
    client: OkHttpClient, private val relay: HttpUrl, private val gate: (Request.Builder) -> Unit = {},
) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    suspend fun estimate(ask: SwapQuoteRequest): SwapEstimate {
        // The gateway accepts four estimate fields. Wallet and address records stay local.
        val fields = doc("from" to ask.from.wire, "to" to ask.to.wire, "amount" to ask.amount,
            "slippageBps" to ask.slippageBps)
        return request("/near/quote", fields) { parse(it, ask) }
    }

    suspend fun <T> request(path: String, fields: JSONObject? = null, parse: (Response) -> T): T =
        request(checkNotNull(relay.resolve(path)), fields, parse)

    private suspend fun <T> request(url: HttpUrl, fields: JSONObject?, parse: (Response) -> T): T =
        suspendCancellableCoroutine { result ->
            require(url.scheme == relay.scheme && url.host == relay.host && url.port == relay.port)
            val builder = Request.Builder().url(url).cacheControl(uncached)
            gate(builder)
            fields?.let { builder.post(it.toString().toRequestBody(json)) }
            val call = client.newCall(builder.build())
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    result.resumeWithException(WalletFlowError("NEAR Intents is unavailable. Try again."))
                }

                override fun onResponse(call: Call, response: Response) {
                    val quote = runCatching { response.use(parse) }
                    quote.fold(result::resume) {
                        result.resumeWithException(it as? WalletFlowError
                            ?: WalletFlowError("The swap service returned an unreadable response."))
                    }
                }
            })
        }

    private fun parse(response: Response, ask: SwapQuoteRequest): SwapEstimate {
        if (response.code == 429) throw WalletFlowError("Too many quote requests. Wait a minute and try again.")
        val bytes = response.body?.byteStream()?.readNBytes(16_385)
        if (bytes == null || bytes.size > 16_384) throw WalletFlowError(unavailable)
        val body = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
        if (!response.isSuccessful) throw refusal(body, ask)
        val output = body.text("amountOut")?.takeIf(swapAtomicAmount::matches)
        val minimum = body.text("minAmountOut")?.takeIf(swapAtomicAmount::matches)
        if (body.text("amountIn") != ask.amount || output == null || minimum == null ||
            BigInteger(minimum) > BigInteger(output)) throw WalletFlowError(unavailable)
        val quoted = body.text("quotedAt")?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val duration = (body.opt("timeEstimate") as? Number)?.toDouble()
            ?.takeIf { it.isFinite() && it >= 0 && it <= Long.MAX_VALUE.toDouble() }?.let(Math::round)
        return SwapEstimate(ask, output, minimum, quoted, duration)
    }

    private fun refusal(body: JSONObject, ask: SwapQuoteRequest): WalletFlowError {
        val min = body.text("minAmount")?.takeIf(swapAtomicAmount::matches)
        val message = when {
            body.text("error") == "too-low" && min != null -> "This route needs at least ${ask.from.format(min)}."
            body.text("error") == "no-route" -> "NEAR Intents has no route for this pair and amount."
            else -> unavailable
        }
        return WalletFlowError(message)
    }

    private companion object {
        const val unavailable = "NEAR Intents could not provide an estimate. Try again."
        val json = "application/json".toMediaType()
        val uncached = CacheControl.Builder().noCache().noStore().build()
    }
}
