package app.zigs.android.seeker

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DateFormat
import java.util.Date

internal enum class QuoteAge { Missing, Fresh, Stale }

internal fun quoteAge(coin: CoinPrice?, now: Long): QuoteAge {
    val rate = coin?.usd ?: return QuoteAge.Missing
    if (!rate.isFinite() || rate <= 0 || coin.updatedAt <= 0 || coin.updatedAt > now + 30_000)
        return QuoteAge.Missing
    return if (now - coin.updatedAt <= 300_000) QuoteAge.Fresh else QuoteAge.Stale
}

internal fun referenceUsd(amount: String, rate: Double?): String? {
    if (rate == null || !rate.isFinite() || rate <= 0) return null
    if (!amount.matches(Regex("[0-9]{1,12}(\\.[0-9]{1,9})?"))) return null
    val qty = amount.toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: return null
    val value = qty * BigDecimal.valueOf(rate)
    return if (value < BigDecimal("0.01")) "< $0.01" else "$" + value.setScale(2, RoundingMode.HALF_UP).toPlainString()
}

internal fun offlineQuote(prices: MarketPrices?, amount: String, asset: String, now: Long): String {
    val coin = when (asset.uppercase(java.util.Locale.ROOT)) {
        "SOL" -> prices?.sol
        "ZEC" -> prices?.zec
        "USDC" -> prices?.usdc
        else -> null
    }
    val age = quoteAge(coin, now)
    if (coin == null || age == QuoteAge.Missing) return "CoinGecko price unavailable"
    val updated = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.LONG).format(Date(coin.updatedAt))
    if (age == QuoteAge.Stale) return "CoinGecko price expired · $updated"
    val value = referenceUsd(amount.trim(), coin.usd) ?: return "USD estimate unavailable"
    return "≈ $value USD · Cached CoinGecko price · $updated"
}

@Composable
internal fun rememberOfflineQuote(amount: String, asset: String): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prices = remember(context) { MarketWatch(context).last() }
    // Re-evaluate the timestamp while a signer is reading, including after device sleep.
    val now by produceState(System.currentTimeMillis(), prices) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1_000)
        }
    }
    return remember(prices, amount, asset, now) { offlineQuote(prices, amount, asset, now) }
}

internal data class FundingQuote(val coin: CoinPrice?, val now: Long, val loading: Boolean,
    val failed: Boolean, val retry: () -> Unit)

@Composable
internal fun rememberFundingQuote(): FundingQuote {
    val api = remember { SeekerApi() }
    var attempt by remember { mutableIntStateOf(0) }
    var coin by remember { mutableStateOf<CoinPrice?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        while (true) {
            loading = true
            try {
                val next = api.prices().sol
                require(quoteAge(next, System.currentTimeMillis()) != QuoteAge.Missing)
                coin = next
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            } finally {
                now = System.currentTimeMillis()
                loading = false
            }
            delay(60_000)
        }
    }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(5_000) } }
    return FundingQuote(coin, now, loading, failed) { attempt++ }
}

@Composable
internal fun FundingQuoteView(quote: FundingQuote, amount: String, network: SeekerNetwork,
    color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface) {
    val coin = quote.coin
    val age = quoteAge(coin, quote.now)
    if (coin != null && age != QuoteAge.Missing) {
        val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(coin.updatedAt))
        val estimate = referenceUsd(amount, coin.usd)
        Text(if (estimate == null) "Enter a SOL amount for its USD reference."
            else "USD reference  ≈ $estimate", color = color)
        Text("1 SOL ≈ ${referenceUsd("1", coin.usd)} · Updated $time", color = color)
        if (age == QuoteAge.Stale || quote.failed) Text("Last known quote. Check the timestamp before approving.", color = color)
        coin.change24h?.takeIf { it.isFinite() }?.let {
            Text("24-hour price change · " + "%+.2f%%".format(java.util.Locale.US, it),
                style = MaterialTheme.typography.bodySmall)
        }
        CoinGeckoAttribution()
    } else {
        Text(if (quote.loading) "Getting the SOL price from CoinGecko…"
             else "CoinGecko price unavailable. Review the amount in SOL.", color = color)
    }
    if (network == SeekerNetwork.Devnet) Text("Devnet test SOL has no monetary value.", color = color)
    if (!quote.loading && (quote.failed || age != QuoteAge.Fresh))
        TextButton(onClick = quote.retry) { Text("Retry price") }
}
