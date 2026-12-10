package app.zigs.android

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class EarnPreferences(context: Context) {
    private val preferences = context.getSharedPreferences("zigs-earn", Context.MODE_PRIVATE)

    fun selected(): Set<OverviewAsset> = OverviewAsset.entries.filterTo(mutableSetOf()) { asset ->
        preferences.getBoolean(asset.name, false)
    }

    fun set(asset: OverviewAsset, selected: Boolean) {
        preferences.edit().putBoolean(asset.name, selected).apply()
    }

    fun isAuditAlertSaved(): Boolean = preferences.getBoolean("conf-audit-alert", false)

    fun setAuditAlertSaved(saved: Boolean) {
        preferences.edit().putBoolean("conf-audit-alert", saved).apply()
    }
}

private fun accentForVault(id: String): Color = when (id) {
    "zigs-zec-yield" -> Color(0xFF34D399)
    "zigs-zec-credit" -> Color(0xFFA78BFA)
    "zigs-zec-composable" -> Color(0xFF38BDF8)
    "zigs-sol-yield" -> Color(0xFFF59E0B)
    "zigs-sol-usd" -> Color(0xFF14B8A6)
    else -> Color(0xFF818CF8)
}

@Composable
internal fun EarnScreen(page: WalletPage, portfolio: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { EarnPreferences(context) }
    val client = remember { EarnMarketsClient() }
    var markets by remember { mutableStateOf(defaultEarnMarkets()) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableStateOf(0) }
    var activeId by remember { mutableStateOf("zigs-zec-yield") }
    var activeHorizon by remember { mutableStateOf(earnHorizons[2]) }
    var selectedStrategyId by remember { mutableStateOf<String?>(null) }
    var simAmount by remember { mutableDoubleStateOf(25.0) }
    var routeNotice by remember { mutableStateOf<String?>(null) }
    var auditAlert by remember(preferences) { mutableStateOf(preferences.isAuditAlertSaved()) }

    LaunchedEffect(refreshTick) {
        refreshing = true
        markets = withContext(Dispatchers.IO) { client.fetchMarkets() }
        refreshing = false
    }

    val active = markets.find { it.id == activeId } ?: markets.first()
    val strategy = active.strategies.find { it.id == selectedStrategyId } ?: active.strategies.firstOrNull()
    val ratePct = strategy?.estApyPct ?: active.headlineRatePct
    val unitSymbol = strategy?.assetSymbol ?: active.asset.symbol
    val displayAsset = when (unitSymbol) {
        "USDC" -> OverviewAsset.Usdc
        "SOL" -> OverviewAsset.Sol
        else -> OverviewAsset.Zec
    }
    val holdings = portfolioHoldings(page).associateBy { it.asset }
    val holding = holdings[displayAsset]?.takeIf {
        displayAsset == OverviewAsset.Zec || page.solanaMode?.isPrivate == true
    }

    EarnHeaderPanel(refreshing, { refreshTick += 1 }, portfolio)
    EarnVaultGrid(markets, active.id) { picked ->
        activeId = picked.id
        selectedStrategyId = picked.strategies.firstOrNull()?.id
        simAmount = picked.presets.getOrElse(1) { picked.presets.firstOrNull() ?: 10.0 }
        routeNotice = null
    }
    EarnCockpitPanel(
        market = active,
        strategy = strategy,
        ratePct = ratePct,
        unitSymbol = unitSymbol,
        horizon = activeHorizon,
        simAmount = simAmount,
        holding = holding,
        routeNotice = routeNotice,
        auditAlert = auditAlert,
        onHorizon = { activeHorizon = it },
        onStrategy = {
            selectedStrategyId = it.id
            simAmount = if (it.assetSymbol == "USDC") 1000.0 else active.presets.getOrElse(1) { 10.0 }
            routeNotice = null
        },
        onPreset = {
            simAmount = it
            routeNotice = null
        },
        onVerifyRoute = {
            routeNotice = if (active.id == "zigs-sol-usd") {
                "Verified Private USDC Ring routing activates once staging audit completes. Unverified transfers are blocked."
            } else {
                "Verified route quote required before deploying funds. Zigs blocks unverified transfers so funds cannot leave without a bound route."
            }
        },
        onToggleAuditAlert = {
            val next = !auditAlert
            auditAlert = next
            preferences.setAuditAlertSaved(next)
        },
    )
    EarnProfileMatrix(active)
    EarnFlowPanel(active)
}

@Composable
private fun EarnHeaderPanel(refreshing: Boolean, onRefresh: () -> Unit, portfolio: () -> Unit) {
    WalletPanel(Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(16.dp)) {
            if (maxWidth >= 640.dp) Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) { EarnHeaderCopy() }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WalletAction(if (refreshing) "Syncing…" else "Refresh", Modifier.wrapContentWidth(),
                        primary = false, enabled = !refreshing, action = onRefresh)
                    WalletAction("Portfolio", Modifier.wrapContentWidth(), primary = false,
                        icon = R.drawable.zigs_portfolio, action = portfolio)
                }
            } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                EarnHeaderCopy()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WalletAction(if (refreshing) "Syncing…" else "Refresh", Modifier.weight(1f),
                        primary = false, enabled = !refreshing, action = onRefresh)
                    WalletAction("Portfolio", Modifier.weight(1f), primary = false,
                        icon = R.drawable.zigs_portfolio, action = portfolio)
                }
            }
        }
    }
}

@Composable
private fun EarnHeaderCopy() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        QuietText("Zigs Private Yield & Credit")
        ScreenTitle(
            "Put private Zcash & Solana to work",
            "Simulate shielded yield, private credit, or encrypted vaults and verify your privacy boundary.",
        )
    }
}

@Composable
private fun EarnVaultGrid(
    markets: List<EarnVaultMarket>,
    activeId: String,
    onSelect: (EarnVaultMarket) -> Unit,
) {
    val view = LocalView.current
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(markets, key = { it.id }) { m ->
            EarnVaultTile(m, m.id == activeId, Modifier.width(168.dp)) {
                ZigsHapticGrammar.select(view)
                onSelect(m)
            }
        }
    }
}

@Composable
private fun EarnVaultTile(
    market: EarnVaultMarket,
    isActive: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val accent = accentForVault(market.id)
    val colors = MaterialTheme.colorScheme
    val border = if (isActive) accent else colors.outlineVariant
    val badge = when (market.status) {
        "live" -> "Live"
        "preview" -> "Audit Gate"
        else -> "Syncing"
    }
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .semantics {
                selected = isActive
                contentDescription = "${market.title}, ${formatEarnRate(market.headlineRatePct)}, $badge"
            },
        shape = RoundedCornerShape(14.dp),
        color = if (isActive) colors.surfaceVariant.copy(alpha = 0.72f) else colors.surface,
        border = BorderStroke(if (isActive) 1.5.dp else 1.dp, border),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(market.title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(formatEarnRate(market.headlineRatePct), style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold)
                QuietText(badge)
            }
        }
    }
}

@Composable
private fun EarnCockpitPanel(
    market: EarnVaultMarket,
    strategy: EarnStrategyItem?,
    ratePct: Double?,
    unitSymbol: String,
    horizon: EarnHorizon,
    simAmount: Double,
    holding: PortfolioHolding?,
    routeNotice: String?,
    auditAlert: Boolean,
    onHorizon: (EarnHorizon) -> Unit,
    onStrategy: (EarnStrategyItem) -> Unit,
    onPreset: (Double) -> Unit,
    onVerifyRoute: () -> Unit,
    onToggleAuditAlert: () -> Unit,
) {
    val view = LocalView.current
    val accent = accentForVault(market.id)
    val earned = estimateEarnReturn(simAmount, ratePct, horizon.days)
    val fmtAmt: (Double) -> String = { v ->
        if (unitSymbol == "USDC") String.format(Locale.US, "$%,.2f", v)
        else String.format(Locale.US, "%.4f %s", v, unitSymbol)
    }
    val curve = remember(market.id, simAmount, ratePct, horizon.days) {
        val r = ratePct ?: return@remember emptyList()
        if (market.id == "zigs-zec-credit" || r <= 0.0 || simAmount <= 0.0) emptyList()
        else List(24) { idx ->
            val day = ((horizon.days * idx) / 23)
            simAmount + (estimateEarnReturn(simAmount, r, day) ?: 0.0)
        }
    }
    var scrubIdx by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(market.id, horizon.id, simAmount, ratePct) { scrubIdx = null }
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    QuietText(market.rateLabel)
                    Text(formatEarnRate(ratePct), style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold, color = accent)
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = accent.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                ) {
                    Text(market.privacyBadge, Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall, color = accent)
                }
            }

            if (curve.size >= 2) {
                val activeIdx = (scrubIdx ?: curve.lastIndex).coerceIn(0, curve.lastIndex)
                val dayAt = ((horizon.days * activeIdx) / (curve.size - 1)).toInt()
                val valAt = curve[activeIdx]
                val gainAt = (valAt - simAmount).coerceAtLeast(0.0)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        QuietText("Projected balance · Day $dayAt")
                        Text(
                            "${fmtAmt(valAt)} (+${fmtAmt(gainAt)})",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                        )
                    }
                    ZigsScrubChart(
                        values = curve,
                        accentColor = accent,
                        scrubIndex = scrubIdx,
                        onScrubIndex = { scrubIdx = it },
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                earnHorizons.forEach { h ->
                    val on = h.id == horizon.id
                    Surface(
                        Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable {
                            ZigsHapticGrammar.tick(view)
                            onHorizon(h)
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = if (on) accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, if (on) accent else MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Text(h.label, style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (on) FontWeight.Bold else FontWeight.Medium)
                        }
                    }
                }
            }

            if (market.strategies.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    market.strategies.forEach { s ->
                        val picked = s.id == strategy?.id
                        Surface(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onStrategy(s) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (picked) accent.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, if (picked) accent else MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(s.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text(formatEarnRate(s.estApyPct), style = MaterialTheme.typography.titleSmall,
                                        color = accent, fontWeight = FontWeight.Bold)
                                }
                                QuietText(s.summary)
                            }
                        }
                    }
                }
            }

            val presets = if (unitSymbol == "USDC") listOf(100.0, 500.0, 1000.0, 5000.0) else market.presets
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                presets.forEach { n ->
                    val on = simAmount == n
                    val lbl = if (unitSymbol == "USDC") String.format(Locale.US, "$%,.0f", n)
                    else "${n.toInt()} $unitSymbol"
                    Surface(
                        Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable { onPreset(n) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (on) accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, if (on) accent else MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Text(lbl, style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (on) FontWeight.Bold else FontWeight.Medium)
                        }
                    }
                }
            }

            if (market.quantizedBuckets) {
                Text("Quantized privacy bucket · reduces amount-correlation across Ring exits.",
                    style = MaterialTheme.typography.bodySmall, color = accent)
            }

            val isCredit = market.id == "zigs-zec-credit"
            WalletFact(if (isCredit) "Simulated ZEC collateral" else "Simulated deposit", fmtAmt(simAmount))
            if (isCredit) {
                WalletFact("Est. borrow cost (${horizon.label})", ratePct?.let {
                    String.format(Locale.US, "%.2f%% APR (variable)", it)
                } ?: "—")
                WalletFact("Max LTV / Liquidation", "66.7% / 71.4%")
            } else {
                WalletFact("Projected (${horizon.label})", earned?.let { "+${fmtAmt(it)}" } ?: "—")
                WalletFact("Est. ending balance", earned?.let { fmtAmt(simAmount + it) } ?: "—")
            }
            strategy?.exitLiquidityLabel?.let { WalletFact("Instant exit liquidity", it) }
            strategy?.tvlLabel?.let { WalletFact("Vault TVL", it) }
            val bal = holding?.amount?.let { "${it.stripTrailingZeros().toPlainString()} $unitSymbol" } ?: "—"
            WalletFact("Available private $unitSymbol", bal)

            routeNotice?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            if (market.status == "preview") {
                WalletAction(
                    if (auditAlert) "Activation Alert Saved Locally" else "Notify Me When Audit Gate Opens",
                    Modifier.fillMaxWidth(),
                    primary = !auditAlert,
                    action = onToggleAuditAlert,
                )
            } else {
                WalletAction(
                    "Verify Route & Deploy ${fmtAmt(simAmount)}",
                    Modifier.fillMaxWidth(),
                    primary = true,
                    action = onVerifyRoute,
                )
            }
        }
    }
}

@Composable
private fun EarnProfileMatrix(market: EarnVaultMarket) {
    val accent = accentForVault(market.id)
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Yield, Risk & Privacy Breakdown", style = MaterialTheme.typography.titleMedium)
            WalletFact("Expected yield", "${market.yieldTitle} — ${market.yieldNote}")
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Risk profile · ${market.riskLabel}", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (i in 1..5) {
                            Box(
                                Modifier.size(width = 14.dp, height = 5.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(if (i <= market.riskScore) accent else Color.Gray.copy(alpha = 0.25f)),
                            )
                        }
                    }
                }
                QuietText(market.riskNote)
            }
            WalletFact("Privacy boundary (${market.privacyBadge})", market.privacyNote)
        }
    }
}

@Composable
private fun EarnFlowPanel(market: EarnVaultMarket) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(market.flowTitle, style = MaterialTheme.typography.titleMedium)
            QuietText("Zero custody · Zero wallet linkage")
            market.flowSteps.forEachIndexed { idx, (title, sub) ->
                WalletFact("0${idx + 1} · $title", sub)
            }
        }
    }
}
