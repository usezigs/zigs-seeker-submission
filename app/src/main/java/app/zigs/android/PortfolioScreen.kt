package app.zigs.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun PortfolioScreen(page: WalletPage, refreshingPrices: Boolean, refresh: () -> Unit,
    earn: () -> Unit, send: () -> Unit, swap: () -> Unit,
) {
    val read = remember(page.balance, page.zcashHistoryCurrent, page.zcashBalanceAt, page.privateSolanaFunds,
        page.privateSolanaBalanceAt, page.publicSolanaBalance, page.publicSolanaBalanceAt, page.solanaMode,
        page.solanaNotConfigured, page.rules.network, page.portfolio) { portfolioAllocation(page) }
    var historyOpen by remember(page.walletGroup) { mutableStateOf(false) }
    val retry = page.portfolio?.marketUnavailable == true
    val subtitle = if (read.mainnet) "Estimated USD values across Zcash and Solana."
        else "Asset balances on ${page.rules.network.label}."
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 660.dp) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) { ScreenTitle("Portfolio", subtitle) }
            PortfolioHeaderActions(read.mainnet, refreshingPrices, compact = true, refresh, earn)
        } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ScreenTitle("Portfolio", subtitle)
            PortfolioHeaderActions(read.mainnet, refreshingPrices, compact = false, refresh, earn)
        }
    }
    if (retry) StatusText("Market prices could not be refreshed.")
    PortfolioSummary(read)
    val historyAction: (@Composable () -> Unit)? = if (read.mainnet) {
        { TextButton(onClick = { historyOpen = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text("Value history", style = MaterialTheme.typography.labelMedium)
        } }
    } else null
    AnalyticsCard("Allocation by chain", actions = historyAction) {
        if (read.mainnet && !read.complete) QuietText("Allocation needs current balances and prices.")
        else if (read.mainnet && read.value?.signum() == 0) QuietText("Receive funds to see the chain allocation.")
        else if (read.mainnet) PortfolioAllocationBar(read.chains)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth < 480.dp) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                read.chains.forEach { chain -> ChainAllocationCard(chain) }
            } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                read.chains.forEach { chain -> ChainAllocationCard(chain, Modifier.weight(1f)) }
            }
        }
    }
    PortfolioAssetList(read, send, swap)
    if (historyOpen) Dialog(onDismissRequest = { historyOpen = false },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.padding(horizontal = 12.dp).widthIn(max = 480.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState())) {
            AnalyticsCard("Value history") {
                PortfolioOverview(page.portfolio, refresh)
                WalletAction("Done", primary = false) { historyOpen = false }
            }
        }
    }
}

@Composable
private fun PortfolioHeaderActions(mainnet: Boolean, refreshing: Boolean, compact: Boolean,
    refresh: () -> Unit, earn: () -> Unit,
) {
    val padding = PaddingValues(horizontal = if (compact) 14.dp else 4.dp, vertical = 6.dp)
    Row(if (compact) Modifier.wrapContentWidth() else Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (mainnet) WalletAction(if (refreshing) "Refreshing…" else "Refresh prices",
            if (compact) Modifier.wrapContentWidth() else Modifier.weight(1f), enabled = !refreshing,
            primary = false, contentPadding = padding, action = refresh)
        WalletAction("Explore Earn", if (compact) Modifier.wrapContentWidth() else Modifier.weight(1f),
            primary = false, contentPadding = padding, action = earn)
    }
}

@Composable
private fun PortfolioSummary(read: PortfolioAllocation) {
    val valueTitle = if (read.complete) "Total value" else "Known value"
    val priceCoverage = when {
        !read.mainnet -> "USD estimates are available on Mainnet."
        read.complete -> "Estimated in USD"
        else -> "${read.valued.size} of ${read.tracked.size} tracked assets valued"
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 520.dp) 4 else 2
        val chains = if (read.balancesCurrent || read.fundedChains > 0) read.fundedChains.toString() else "—"
        val funded = when {
            read.balancesCurrent -> "${read.funded} / ${read.assets.size}"
            read.funded > 0 -> "${read.funded} confirmed"
            else -> "—"
        }
        val metrics = listOf(valueTitle to read.value.moneyText(), "Private share" to portfolioShare(read.privateShare),
            "Active chains" to chains, "Funded assets" to funded)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in metrics.chunked(columns)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 70.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((label, value) in row) {
                        WalletPanel(Modifier.weight(1f)) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(label, style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(value, style = MaterialTheme.typography.titleLarge)
                            }
                        }
                    }
                }
            }
            QuietText(priceCoverage)
        }
    }
}

@Composable
private fun AnalyticsCard(title: String, actions: (@Composable () -> Unit)? = null, body: @Composable () -> Unit) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (actions == null) Text(title, style = MaterialTheme.typography.titleMedium) else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    actions()
                }
            }
            body()
        }
    }
}

@Composable
private fun PortfolioAllocationBar(chains: List<PortfolioChainAllocation>) {
    val shares = chains.filter { it.share?.signum() == 1 }
    val description = if (shares.isEmpty()) "Chain allocation unavailable" else shares.joinToString { chain ->
        "${chain.chain.label} ${portfolioShare(chain.share)}"
    }
    Row(Modifier.fillMaxWidth().height(9.dp).clip(CircleShape)
        .background(MaterialTheme.colorScheme.surfaceContainerHigh).semantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (chain in shares) {
            Box(Modifier.weight(checkNotNull(chain.share).toFloat().coerceAtLeast(.0001f)).height(9.dp)
                .clip(CircleShape).background(chain.chain.indicatorColor))
        }
    }
}

@Composable
private fun ChainAllocationCard(chain: PortfolioChainAllocation, modifier: Modifier = Modifier.fillMaxWidth()) {
    Surface(modifier, shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(chain.chain.indicatorColor, CircleShape))
                Text(chain.chain.label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                if (chain.share != null) Text(portfolioShare(chain.share), style = MaterialTheme.typography.labelMedium)
            }
            Text(chain.value.moneyText(), style = MaterialTheme.typography.titleLarge)
            val privacy = when {
                chain.chain == PortfolioChain.Zcash -> "Shielded by Ironwood"
                chain.rows.none { it.tracked } -> "Solana setup required"
                chain.rows.any { !it.isPrivate } -> "Public Solana"
                else -> "Confidential by Helius"
            }
            val known = chain.rows.all { !it.tracked || it.current }
            val funds = if (known) "${chain.funded} of ${chain.rows.size} funded" else "Balances incomplete"
            Text("$privacy · $funds", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PortfolioAssetList(read: PortfolioAllocation, send: () -> Unit, swap: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 668.dp
        val header: (@Composable () -> Unit)? = if (wide) ({ AssetActions(true, send, swap) }) else null
        AnalyticsCard("Assets across chains", actions = header) {
            if (!wide) AssetActions(false, send, swap)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (wide) AssetTableHeader()
                read.assets.forEachIndexed { index, asset ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    if (wide) PortfolioWideAsset(asset, read.share(asset.value))
                    else PortfolioCompactAsset(asset, read.share(asset.value), read.mainnet)
                }
            }
        }
    }
}

@Composable
private fun AssetActions(compact: Boolean, send: () -> Unit, swap: () -> Unit) {
    Row(if (compact) Modifier.wrapContentWidth() else Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WalletAction("Send", if (compact) Modifier.wrapContentWidth() else Modifier.weight(1f),
            primary = false, action = send)
        WalletAction("Swap", if (compact) Modifier.wrapContentWidth() else Modifier.weight(1f),
            primary = false, action = swap)
    }
}

@Composable
private fun PortfolioCompactAsset(row: PortfolioAssetRow, share: java.math.BigDecimal?, mainnet: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PortfolioAssetHeading(row)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssetField("Balance", row.amountText ?: "—", Modifier.weight(1f))
            if (mainnet) AssetField("Price", row.price.moneyText(), Modifier.weight(1f))
        }
        if (mainnet) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssetField("Value", row.value.moneyText(), Modifier.weight(1f))
            AssetField("Share", portfolioShare(share), Modifier.weight(1f))
        }
    }
}

@Composable
private fun AssetField(label: String, value: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun AssetTableHeader() {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Asset and privacy", Modifier.weight(2.2f), style = MaterialTheme.typography.labelMedium)
        listOf("Balance", "Price", "Value", "Share").forEach { label ->
            Text(label, Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun PortfolioWideAsset(row: PortfolioAssetRow, share: java.math.BigDecimal?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        PortfolioAssetHeading(row, Modifier.weight(2.2f))
        listOf(row.amountText ?: "—", row.price.moneyText(), row.value.moneyText(), portfolioShare(share)).forEach { value ->
            Text(value, Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun PortfolioAssetHeading(row: PortfolioAssetRow, modifier: Modifier = Modifier.fillMaxWidth()) {
    val name = when (row.asset) {
        OverviewAsset.Zec -> "Private Zcash"
        OverviewAsset.Sol -> "Solana"
        OverviewAsset.Usdc -> "USD Coin"
    }
    val privacy = when {
        row.asset == OverviewAsset.Zec -> "Shielded · Ironwood"
        !row.tracked -> "Solana setup required"
        row.isPrivate -> "Confidential · Helius"
        else -> "Public · Solana"
    }
    val status = when {
        !row.tracked || row.current -> null
        row.amount != null -> "Saved balance"
        else -> "Balance unavailable"
    }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        PortfolioCoin(row.asset)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("$name · ${row.asset.symbol}", style = MaterialTheme.typography.labelLarge)
            Text(privacy, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            status?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
internal fun PortfolioCoin(asset: OverviewAsset) {
    Surface(shape = RoundedCornerShape(9.dp), color = if (asset == OverviewAsset.Sol) Color(0xFF202020)
        else MaterialTheme.colorScheme.surfaceContainerHigh) {
        Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) { Glyph(asset.drawable, tint = Color.Unspecified) }
    }
}

private val PortfolioChain.indicatorColor: Color
    get() = if (this == PortfolioChain.Zcash) Color(0xFFE2B857) else Color(0xFF8B7CFF)

private fun java.math.BigDecimal?.moneyText(): String = this?.let(::portfolioMoney) ?: "—"
