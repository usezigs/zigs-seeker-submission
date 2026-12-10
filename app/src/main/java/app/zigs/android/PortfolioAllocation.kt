package app.zigs.android

import java.math.BigDecimal
import java.math.MathContext
import java.text.NumberFormat
import java.util.Locale

internal enum class PortfolioChain(val label: String) { Zcash("Zcash"), Solana("Solana") }

internal data class PortfolioAssetRow(
    val asset: OverviewAsset,
    val chain: PortfolioChain,
    val amount: BigDecimal?,
    val price: BigDecimal?,
    val value: BigDecimal?,
    val isPrivate: Boolean,
    val tracked: Boolean,
    val current: Boolean,
) {
    val funded get() = current && amount?.signum() == 1
    val amountText get() = amount?.let { "${it.stripTrailingZeros().toPlainString()} ${asset.symbol}" }
}

internal data class PortfolioChainAllocation(
    val chain: PortfolioChain, val rows: List<PortfolioAssetRow>, val value: BigDecimal?, val share: BigDecimal?,
) {
    val funded get() = rows.count { it.funded }
}

internal class PortfolioAllocation(val assets: List<PortfolioAssetRow>, val mainnet: Boolean) {
    val tracked = assets.filter { it.tracked }
    val valued = tracked.filter { it.value != null }
    val complete = tracked.isNotEmpty() && tracked.size == valued.size
    val balancesCurrent = tracked.isNotEmpty() && tracked.all { it.current }
    val value = sumValues(valued)
    val funded = assets.count { it.funded }
    val privateShare = share(sumValues(valued.filter { it.isPrivate }) ?: BigDecimal.ZERO)
    val chains = PortfolioChain.entries.map { chain ->
        val rows = assets.filter { it.chain == chain }
        val amount = sumValues(rows)
        PortfolioChainAllocation(chain, rows, amount, share(amount))
    }
    val fundedChains = chains.count { it.funded > 0 }

    fun share(amount: BigDecimal?): BigDecimal? =
        if (complete && value?.signum() == 1) amount?.divide(value, MathContext.DECIMAL128) else null

    private fun sumValues(rows: List<PortfolioAssetRow>): BigDecimal? =
        rows.mapNotNull { it.value }.reduceOrNull(BigDecimal::add)
}

internal fun portfolioAllocation(page: WalletPage, now: Long = nowMillis()): PortfolioAllocation {
    val mainnet = page.rules.network == WalletNetwork.Mainnet
    val publicSolana = page.solanaMode == SolanaSetupMode.Public
    val holdings = portfolioHoldings(page).associateBy { it.asset }
    val prices = page.portfolio?.prices.orEmpty()
    val assets = OverviewAsset.entries.map { asset ->
        val isZec = asset == OverviewAsset.Zec
        val chain = if (isZec) PortfolioChain.Zcash else PortfolioChain.Solana
        val holding = holdings[asset]
        val amount = holding?.amount?.takeIf { it.signum() >= 0 }
        val current = amount != null && portfolioFresh(holding?.at, now, portfolioBalanceFreshMs)
        val price = prices[asset]?.takeIf {
            mainnet && it.usd.signum() > 0 && portfolioFresh(it.at, now, portfolioPriceFreshMs)
        }?.usd
        val value = when {
            !mainnet || !current -> null
            amount?.signum() == 0 -> BigDecimal.ZERO
            else -> amount?.let { units -> price?.multiply(units) }
        }
        PortfolioAssetRow(asset, chain, amount, price, value, isZec || !publicSolana,
            tracked = holding != null, current = current)
    }
    return PortfolioAllocation(assets, mainnet)
}

internal fun portfolioShare(value: BigDecimal?): String = value?.let {
    NumberFormat.getPercentInstance(Locale.US).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
    }.format(it)
} ?: "—"
