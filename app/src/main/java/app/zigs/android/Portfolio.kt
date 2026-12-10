package app.zigs.android

import java.math.BigDecimal
import java.math.MathContext
import java.text.NumberFormat
import java.util.Locale

internal const val portfolioBalanceFreshMs = 120_000L
internal const val portfolioPriceFreshMs = 300_000L
internal const val portfolioHistoryLimit = 10_000
private const val dayMs = 86_400_000L

internal enum class PortfolioRange(val label: String, val periodMs: Long) {
    Day("1D", dayMs), Week("1W", 7 * dayMs), Month("1M", 30 * dayMs),
    Quarter("3M", 90 * dayMs), Year("1Y", 365 * dayMs), All("ALL", Long.MAX_VALUE),
}

internal data class PortfolioHolding(val asset: OverviewAsset, val amount: BigDecimal?, val at: Long?)
internal data class PortfolioPrice(val usd: BigDecimal, val at: Long)
internal data class PortfolioPosition(val asset: OverviewAsset, val amount: BigDecimal, val usd: BigDecimal,
    val balanceAt: Long, val priceAt: Long)

internal data class PortfolioObservation(val at: Long, val positions: List<PortfolioPosition>) {
    val value = positions.fold(BigDecimal.ZERO) { total, part -> total.add(part.amount.multiply(part.usd)) }
    fun sameHoldings(other: PortfolioObservation): Boolean = positions.size == other.positions.size &&
        positions.zip(other.positions).all { (a, b) -> a.asset == b.asset && a.amount.compareTo(b.amount) == 0 }
}

internal data class PortfolioPoint(val observation: PortfolioObservation, val breakBefore: Boolean)
internal data class PortfolioValuation(val observation: PortfolioObservation?, val missing: List<OverviewAsset>)
internal data class WalletPortfolioPage(val at: Long, val value: PortfolioValuation, val history: List<PortfolioObservation>,
    val marketSource: String?, val marketUnavailable: Boolean, val historyNotice: String? = null,
    val prices: Map<OverviewAsset, PortfolioPrice> = emptyMap())

internal fun portfolioFresh(at: Long?, now: Long, interval: Long): Boolean =
    at != null && at > 0 && at <= now + 10_000 && now - at <= interval

internal fun portfolioHoldings(page: WalletPage): List<PortfolioHolding> {
    val availableZec = page.balance?.whole("spendable")
    val zec = if (availableZec != null && page.zcashHistoryCurrent) {
        BigDecimal.valueOf(availableZec, 8).add(BigDecimal.valueOf(page.balance.whole("pending") ?: 0L, 8))
    } else null
    val zecHolding = PortfolioHolding(OverviewAsset.Zec, zec, page.zcashBalanceAt)
    if (page.solanaNotConfigured) return listOf(zecHolding)
    if (page.solanaMode == SolanaSetupMode.Public) {
        return listOf(zecHolding) + portfolioPublicSolanaHoldings(page)
    }
    val balance = page.privateSolanaFunds?.balance
    return listOf(zecHolding,
        PortfolioHolding(OverviewAsset.Sol, balance?.sol?.toBigDecimalOrNull(), page.privateSolanaBalanceAt),
        PortfolioHolding(OverviewAsset.Usdc, balance?.usdc?.toBigDecimalOrNull(), page.privateSolanaBalanceAt))
}

internal fun portfolioPublicSolanaHoldings(page: WalletPage): List<PortfolioHolding> {
    val balance = page.publicSolanaBalance
    val at = page.publicSolanaBalanceAt
    val usdc = balance?.takeIf { it.usdcError == null }?.let { it.usdc ?: "0" }
    return listOf(PortfolioHolding(OverviewAsset.Sol, balance?.sol?.toBigDecimalOrNull(), at),
        PortfolioHolding(OverviewAsset.Usdc, usdc?.toBigDecimalOrNull(), at))
}

internal fun valuePortfolio(holdings: List<PortfolioHolding>, prices: Map<OverviewAsset, PortfolioPrice>,
    now: Long,
): PortfolioValuation {
    val positions = holdings.mapNotNull { holding ->
        val amount = holding.amount ?: return@mapNotNull null
        val at = holding.at ?: return@mapNotNull null
        if (amount.signum() < 0 || !portfolioFresh(at, now, portfolioBalanceFreshMs)) return@mapNotNull null
        val price = if (amount.signum() == 0) PortfolioPrice(BigDecimal.ZERO, now) else prices[holding.asset]
        if (price == null || !portfolioFresh(price.at, now, portfolioPriceFreshMs) ||
            (amount.signum() > 0 && price.usd.signum() <= 0)) return@mapNotNull null
        PortfolioPosition(holding.asset, amount, price.usd, at, price.at)
    }
    val priced = positions.mapTo(mutableSetOf()) { it.asset }
    val missing = holdings.map { it.asset }.filterNot(priced::contains)
    val observation = if (positions.isNotEmpty() && missing.isEmpty()) PortfolioObservation(now, positions) else null
    return PortfolioValuation(observation, missing)
}

internal fun appendPortfolioObservation(history: List<PortfolioObservation>, next: PortfolioObservation): List<PortfolioObservation> {
    val previous = history.lastOrNull()
    if (previous != null && (next.at <= previous.at ||
            (next.at - previous.at < 60_000 && previous.sameHoldings(next)))) return history
    return (history + next).filter { next.at - it.at <= 400 * dayMs }.takeLast(portfolioHistoryLimit)
}

internal fun portfolioPoints(history: List<PortfolioObservation>, range: PortfolioRange, now: Long): List<PortfolioPoint> {
    val inRange = history.filter { it.at in (now - range.periodMs)..now }
    return inRange.mapIndexed { index, point ->
        val prev = inRange.getOrNull(index - 1)
        PortfolioPoint(point, prev == null || point.at - prev.at > 180_000 || !prev.sameHoldings(point))
    }
}

internal fun samplePortfolio(points: List<PortfolioPoint>): List<PortfolioPoint> {
    if (points.size <= 240) return points
    val keep = sortedSetOf(0, points.lastIndex)
    val bucket = (points.size + 59) / 60
    for (start in points.indices step bucket) {
        val end = minOf(start + bucket, points.size)
        val indices = start until end
        keep.addAll(listOf(start, end - 1, indices.minBy { points[it].observation.value },
            indices.maxBy { points[it].observation.value }))
    }
    var previous = -1
    return keep.map { index ->
        val crossedGap = (previous + 1..index).any { points[it].breakBefore }
        previous = index
        points[index].copy(breakBefore = crossedGap)
    }
}

internal fun portfolioMoney(value: BigDecimal): String = NumberFormat.getCurrencyInstance(Locale.US).format(value)

internal fun portfolioChange(start: BigDecimal, end: BigDecimal): String {
    val change = end.subtract(start)
    val sign = when (change.signum()) {
        -1 -> "−"
        0 -> ""
        else -> "+"
    }
    val ratio = if (start.signum() == 0) "" else {
        val percent = NumberFormat.getPercentInstance(Locale.US).apply {
            minimumFractionDigits = 2
            maximumFractionDigits = 2
        }.format(change.abs().divide(start, MathContext.DECIMAL128))
        " ($sign$percent)"
    }
    return "$sign${portfolioMoney(change.abs())}$ratio"
}
