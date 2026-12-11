package app.zigs.android.seeker

import app.zigs.android.BuildConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal class SeekerApiError(val code: String, message: String) : Exception(message)

internal data class SignInChallenge(
    val domain: String, val uri: String, val statement: String, val version: String, val chainId: String,
    val nonce: String, val issuedAt: String, val expirationTime: String,
)

internal data class SeekerGrant(val granted: List<String>, val limit: Int)

internal data class CoinPrice(val usd: Double?, val change24h: Double?, val updatedAt: Long = 0)

internal data class MarketPrices(val sol: CoinPrice, val zec: CoinPrice, val usdc: CoinPrice, val fetchedAt: Long,
    val attribution: String)

// The Seeker Edition API. CoinGecko keys stay on the server; no wallet balances or addresses go upstream.
internal class SeekerApi(private val base: String = BuildConfig.SEEKER_API) {
    private val http = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
    private val jsonType = "application/json".toMediaType()

    suspend fun challenge(): SignInChallenge {
        val p = post("api/seeker/nonce", JSONObject()).getJSONObject("payload")
        return SignInChallenge(p.getString("domain"), p.getString("uri"), p.getString("statement"),
            p.getString("version"), p.getString("chainId"), p.getString("nonce"), p.getString("issuedAt"),
            p.getString("expirationTime"))
    }

    suspend fun verify(challenge: SignInChallenge, address: String, signature: ByteArray, signedMessage: ByteArray,
        walletIds: List<String>): SeekerGrant {
        fun bytes(value: ByteArray) = JSONArray(value.map { it.toInt() and 0xff })
        val result = post("api/seeker/verify", JSONObject()
            .put("nonce", challenge.nonce).put("address", address)
            .put("signature", bytes(signature)).put("signedMessage", bytes(signedMessage))
            .put("walletIds", JSONArray(walletIds)))
        val granted = result.getJSONArray("granted")
        return SeekerGrant(List(granted.length()) { granted.getString(it) }, result.optInt("limit", walletIds.size))
    }

    suspend fun hasSeekerPro(walletId: String): Boolean =
        !get("api/seeker/pro?walletId=$walletId").isNull("pro")

    suspend fun domainFor(address: String): String? = runCatching {
        get("api/seeker/domain/$address").optString("domain").ifEmpty { null }
    }.getOrNull()

    suspend fun resolveDomain(name: String): String {
        val clean = name.trim().lowercase()
        return get("api/seeker/resolve/$clean").optString("address").takeIf { it.isNotEmpty() }
            ?: throw SeekerApiError("not_found", "That .skr name is not registered.")
    }

    suspend fun prices(): MarketPrices {
        val body = get("api/market/prices")
        require(body.optString("source") == "coingecko") { "Unrecognized price source" }
        val prices = body.getJSONObject("prices")
        fun coin(key: String) = prices.optJSONObject(key).let { CoinPrice(it?.number("usd"), it?.number("change24h"), it?.optLong("at") ?: 0L) }
        return MarketPrices(coin("sol"), coin("zec"), coin("usdc"), body.optLong("fetchedAt"), body.getString("attribution"))
    }

    private suspend fun get(path: String) = call(Request.Builder().url(base + path).header("Accept", "application/json").get().build())

    private suspend fun post(path: String, body: JSONObject) =
        call(Request.Builder().url(base + path).post(body.toString().toRequestBody(jsonType)).build())

    private suspend fun call(request: Request): JSONObject = withContext(Dispatchers.IO) {
        val (status, text) = try {
            http.newCall(request).execute().use { it.code to it.body?.string().orEmpty() }
        } catch (_: IOException) {
            throw SeekerApiError("offline", "Zigs could not reach the Seeker service. Check your connection.")
        }
        val json = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
        if (status !in 200..299) {
            val code = json.optString("error", "server_error")
            throw SeekerApiError(code, message(code, json))
        }
        json
    }

    private fun message(code: String, json: JSONObject) = when (code) {
        "no_seeker_token" -> "This wallet does not hold a Seeker Genesis Token. Connect the wallet that came with your Seeker."
        "seeker_wallet_limit" -> "This Seeker already covers ${json.optInt("limit", 10)} wallets, the most it can."
        "nonce_expired" -> "The request expired. Try again."
        "bad_signature" -> "The wallet signature did not match. Try again."
        "rpc_unavailable", "market_unavailable" -> "The service is busy. Try again in a minute."
        "rate_limited" -> "Too many requests. Wait a moment and try again."
        else -> "Something went wrong on the Seeker service. Try again."
    }
}

private fun JSONObject.number(key: String): Double? = when (val v = opt(key)) {
    is Number -> v.toDouble().takeIf(Double::isFinite)
    is String -> v.toDoubleOrNull()?.takeIf(Double::isFinite)
    else -> null
}
