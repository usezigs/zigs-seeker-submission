package app.zigs.android

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.math.BigDecimal
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

internal data class PortfolioMarket(val prices: Map<OverviewAsset, PortfolioPrice> = emptyMap(),
    val source: String? = null, val unavailable: Boolean = false)

internal class PortfolioPrices(client: OkHttpClient, server: HttpUrl) {
    private val http = client.newBuilder().callTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private val seekerEndpoint = "${BuildConfig.SEEKER_API}api/market/prices".toHttpUrlOrNull()
    private val endpoint = server.newBuilder().encodedPath("/portfolio/prices").query(null).fragment(null).build()
    private var requestedAt: Long? = null
    private var market = PortfolioMarket()

    @Synchronized
    fun read(now: Long, retry: Boolean = false): PortfolioMarket {
        val interval = if (retry && market.unavailable) 3_000L else 60_000L
        if (requestedAt?.let { now - it in 0 until interval } == true) return market
        requestedAt = now
        val sources = listOfNotNull(seekerEndpoint, endpoint).distinct()
        val fresh = sources.firstNotNullOfOrNull { url -> runCatching { fetch(url, now) }.getOrNull() }
        market = fresh ?: market.copy(unavailable = true)
        return market
    }

    private fun fetch(url: HttpUrl, now: Long): PortfolioMarket {
        val request = Request.Builder().url(url).header("Accept", "application/json")
            .header("Cache-Control", "no-store").get().build()
        return http.newCall(request).execute().use { response ->
            check(response.isSuccessful)
            val json = response.peekBody(16_385L).bytes()
            require(json.size <= 16_384)
            val body = JSONObject(json.decodeToString(throwOnInvalidSequence = true))
            val source = body.text("source") ?: "coingecko"
            require(source in setOf("coingecko", "kraken"))
            val entries = body.getJSONObject("prices")
            val prices = OverviewAsset.entries.mapNotNull { asset ->
                val row = entries.optJSONObject(asset.name.lowercase()) ?: return@mapNotNull null
                val usd = (row.opt("usd") as? Number)?.toString()?.portfolioDecimal() ?: return@mapNotNull null
                val at = row.whole("at") ?: return@mapNotNull null
                if (usd.signum() <= 0 || !portfolioFresh(at, now, portfolioPriceFreshMs)) return@mapNotNull null
                asset to PortfolioPrice(usd, at)
            }.toMap()
            require(prices.isNotEmpty())
            PortfolioMarket(prices, source)
        }
    }
}

internal class PortfolioHistory(directory: File, group: String, private val secret: String, scope: String,
    now: Long,
) {
    private val context = "portfolio-android-v1\nmainnet-$scope\n$group"
    private val file = AtomicFile(directory.resolve("portfolio-${MessageDigest.getInstance("SHA-256")
        .digest(context.encodeToByteArray()).hex()}.sealed"))
    private var unreadable = false
    var notice: String? = null
        private set
    var observations = load(now)
        private set

    fun record(observation: PortfolioObservation?) {
        if (observation == null) return
        val next = appendPortfolioObservation(observations, observation)
        if (next === observations) return
        observations = next
        if (unreadable) return
        try {
            val body = doc("version" to 1, "observations" to JSONArray(next.map(::encodeObservation)))
            val sealed = RustEngine.call("secretSeal", secret, context, body.toString())
            val output = file.startWrite()
            try {
                output.write(sealed.encodeToByteArray())
                file.finishWrite(output)
            } catch (error: Exception) {
                file.failWrite(output)
                throw error
            }
            notice = null
        } catch (_: Exception) {
            notice = "History is available this session. This device could not save it."
        }
    }

    private fun load(now: Long): List<PortfolioObservation> = try {
        val limit = 12 * 1_024 * 1_024
        val sealed = file.openRead().use { it.readNBytes(limit + 1) }
        require(sealed.size <= limit)
        val body = RustEngine.document("secretOpen", secret, context, sealed.decodeToString(throwOnInvalidSequence = true))
        require(body.whole("version") == 1L)
        val saved = body.getJSONArray("observations")
        (maxOf(0, saved.length() - portfolioHistoryLimit) until saved.length())
            .mapNotNull { index -> saved.optJSONObject(index)?.let { decodeObservation(it, now) } }
            .distinctBy { it.at }.sortedBy { it.at }
    } catch (_: FileNotFoundException) {
        emptyList()
    } catch (_: Exception) {
        unreadable = true
        notice = "Saved history could not be read. Its encrypted copy has been kept."
        emptyList()
    }
}

private fun encodeObservation(row: PortfolioObservation) = doc("at" to row.at,
    "holdings" to JSONArray(row.positions.map { part ->
        doc("asset" to part.asset.symbol, "amount" to part.amount.toPlainString(), "usd" to part.usd.toPlainString(),
            "balanceAt" to part.balanceAt, "priceAt" to part.priceAt)
    }))

private fun decodeObservation(row: JSONObject, now: Long): PortfolioObservation? {
    val at = row.whole("at")?.takeIf { it in 1..now && now - it <= 34_560_000_000L } ?: return null
    val raw = row.optJSONArray("holdings")?.takeIf { it.length() in 1..3 } ?: return null
    val positions = (0 until raw.length()).map { index ->
        val item = raw.optJSONObject(index) ?: return null
        val asset = OverviewAsset.entries.firstOrNull { it.symbol == item.text("asset") } ?: return null
        val amount = item.text("amount")?.portfolioDecimal() ?: return null
        val usd = item.text("usd")?.portfolioDecimal() ?: return null
        val balanceAt = item.whole("balanceAt") ?: return null
        val priceAt = item.whole("priceAt") ?: return null
        if (amount.signum() < 0 || usd.signum() < 0 || (amount.signum() > 0 && usd.signum() == 0) ||
            !portfolioFresh(balanceAt, at, portfolioBalanceFreshMs) || !portfolioFresh(priceAt, at, portfolioPriceFreshMs)) return null
        PortfolioPosition(asset, amount, usd, balanceAt, priceAt)
    }
    val assets = positions.map { it.asset }.toSet()
    if (assets.size != positions.size || (assets != setOf(OverviewAsset.Zec) && assets != OverviewAsset.entries.toSet())) return null
    return PortfolioObservation(at, positions.sortedBy { it.asset.ordinal })
}

private fun String.portfolioDecimal(): BigDecimal? = takeIf { length <= 80 }?.toBigDecimalOrNull()
    ?.takeIf { it.precision() <= 50 && it.scale() in -20..30 }
