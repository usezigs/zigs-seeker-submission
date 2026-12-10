package app.zigs.android

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.MathContext

internal data class WalletBalanceSplit(val privateUsd: BigDecimal?, val publicUsd: BigDecimal?,
    val publicZecNote: String?,
)

internal fun overviewWalletSplit(page: WalletPage, now: Long = nowMillis()): WalletBalanceSplit {
    val prices = page.portfolio?.prices.orEmpty()
    val holdings = portfolioHoldings(page)
    val zec = holdings.first()
    val publicZec = page.publicZecFunds as? PublicZecFunds.Ready
    val publicZecAmount = publicZec?.balance?.takeUnless { it.more }?.let { BigDecimal.valueOf(it.total, 8) }
    val publicZecHolding = PortfolioHolding(OverviewAsset.Zec, publicZecAmount, publicZec?.at)

    val absentSolana = page.solanaNotConfigured && page.solanaMode == null && page.publicSolana?.identity == null
    val publicOnlySolana = page.solanaMode == SolanaSetupMode.Public
    val privateSolana = when {
        absentSolana || publicOnlySolana -> emptyList()
        page.privateSolanaFunds is PrivateSolanaFunds.Ready -> holdings.drop(1)
        else -> unknownSolanaHoldings()
    }
    val publicSolana = when {
        absentSolana -> emptyList()
        page.publicSolana?.identity != null -> portfolioPublicSolanaHoldings(page)
        else -> unknownSolanaHoldings()
    }
    val publicZecNote = when (val funds = page.publicZecFunds) {
        is PublicZecFunds.Ready -> when {
            !portfolioFresh(funds.at, now, portfolioBalanceFreshMs) -> "Public ZEC balance is out of date"
            funds.balance.more -> "Public ZEC balance is incomplete"
            else -> null
        }
        PublicZecFunds.Unavailable -> "Public ZEC balance unavailable"
        PublicZecFunds.Reading, null -> "Reading the public ZEC balance".takeIf { page.publicZec?.identity != null }
    }
    return WalletBalanceSplit(valuePortfolio(listOf(zec) + privateSolana, prices, now).observation?.value,
        valuePortfolio(listOf(publicZecHolding) + publicSolana, prices, now).observation?.value, publicZecNote)
}

private fun unknownSolanaHoldings(): List<PortfolioHolding> =
    listOf(PortfolioHolding(OverviewAsset.Sol, null, null), PortfolioHolding(OverviewAsset.Usdc, null, null))

@Composable
internal fun OverviewWalletSplit(split: WalletBalanceSplit) {
    val private = split.privateUsd
    val public = split.publicUsd
    val message = split.publicZecNote ?: when {
        private == null || public == null -> "Balance split unavailable"
        public.signum() == 0 -> if (private.signum() == 0) return else "Everything is private"
        private.signum() == 0 -> "Everything is public"
        else -> null
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        QuietText("Wallet balance split")
        if (message != null) {
            QuietText(message)
        } else if (private != null && public != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                WalletSplitBar(private, public)
                QuietText("Private ${portfolioMoney(private)} · Public ${portfolioMoney(public)}")
            }
        }
    }
}

@Composable
private fun WalletSplitBar(private: BigDecimal, public: BigDecimal) {
    val colors = MaterialTheme.colorScheme
    val portion = private.divide(private.add(public), MathContext.DECIMAL32).toFloat().coerceIn(.025f, .975f)
    Row(Modifier.width(160.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.weight(portion).height(4.dp).clip(CircleShape).background(colors.onSurface))
        Box(Modifier.weight(1f - portion).height(4.dp).border(1.dp, colors.onSurfaceVariant, CircleShape))
    }
}
