package app.zigs.android

import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

internal data class EarnStrategyItem(
    val id: String,
    val label: String,
    val assetSymbol: String,
    val estApyPct: Double,
    val summary: String,
    val tvlLabel: String? = null,
    val exitLiquidityLabel: String? = null,
    val badge: String? = null,
)

internal data class EarnVaultMarket(
    val id: String,
    val title: String,
    val subtitle: String,
    val asset: OverviewAsset,
    val status: String,
    val live: Boolean,
    val headlineRatePct: Double?,
    val rateLabel: String,
    val privacyBadge: String,
    val riskScore: Int,
    val riskLabel: String,
    val riskNote: String,
    val yieldTitle: String,
    val yieldNote: String,
    val privacyNote: String,
    val flowTitle: String,
    val flowSteps: List<Pair<String, String>>,
    val strategies: List<EarnStrategyItem>,
    val presets: List<Double>,
    val quantizedBuckets: Boolean,
)

internal data class EarnHorizon(val id: String, val label: String, val days: Int)

internal val earnHorizons = listOf(
    EarnHorizon("30d", "30D", 30),
    EarnHorizon("90d", "90D", 90),
    EarnHorizon("1y", "1Y", 365),
    EarnHorizon("3y", "3Y", 1095),
)

internal fun estimateEarnReturn(principal: Double, apyPct: Double?, days: Int): Double? {
    if (principal <= 0.0 || apyPct == null || !apyPct.isFinite() || apyPct <= 0.0) return null
    val rate = apyPct / 100.0
    return principal * ((1.0 + rate).pow(days / 365.0) - 1.0)
}

internal fun formatEarnRate(pct: Double?): String {
    if (pct == null || !pct.isFinite()) return "Live —"
    if (pct > 0.0 && pct < 0.01) return "<0.01%"
    return String.format(Locale.US, "%.2f%%", pct)
}

internal fun formatCompactDollar(usd: Double?): String {
    if (usd == null || !usd.isFinite()) return "—"
    return when {
        usd >= 1_000_000.0 -> String.format(Locale.US, "$%.2fM", usd / 1_000_000.0)
        usd >= 1_000.0 -> String.format(Locale.US, "$%.1fK", usd / 1_000.0)
        else -> String.format(Locale.US, "$%,.0f", usd)
    }
}

internal fun formatCompactSol(sol: Double?): String {
    if (sol == null || !sol.isFinite()) return "—"
    return when {
        sol >= 1_000_000.0 -> String.format(Locale.US, "%.2fM SOL", sol / 1_000_000.0)
        sol >= 1_000.0 -> String.format(Locale.US, "%.1fK SOL", sol / 1_000.0)
        else -> String.format(Locale.US, "%,.1f SOL", sol)
    }
}

internal fun defaultEarnMarkets(): List<EarnVaultMarket> = listOf(
    EarnVaultMarket(
        id = "zigs-zec-yield",
        title = "Shielded ZEC Yield",
        subtitle = "Native Zcash Vault · Instant Exit",
        asset = OverviewAsset.Zec,
        status = "live",
        live = false,
        headlineRatePct = 1.85,
        rateLabel = "LIVE VARIABLE YIELD",
        privacyBadge = "Zero Main-Wallet Linkage",
        riskScore = 2,
        riskLabel = "Low–Moderate Risk",
        riskNote = "Smart-contract and utilization risk. High borrowing demand can briefly delay instant exits.",
        yieldTitle = "Variable Native ZEC Yield",
        yieldNote = "Compounds continuously from live borrowing demand with instant withdrawal whenever liquidity is available.",
        privacyNote = "Funds leave your shielded balance through your device approval rule into an isolated vault.",
        flowTitle = "Confidential yield flow",
        flowSteps = listOf(
            "Shielded Wallet" to "Approved locally by your devices",
            "Private Routing" to "Breaks link to your main wallet",
            "Isolated Vault" to "Earns native ZEC with instant exit",
        ),
        strategies = emptyList(),
        presets = listOf(5.0, 25.0, 100.0),
        quantizedBuckets = false,
    ),
    EarnVaultMarket(
        id = "zigs-zec-credit",
        title = "Private Dollar Credit",
        subtitle = "ZEC Collateral · Isolated Line",
        asset = OverviewAsset.Zec,
        status = "live",
        live = false,
        headlineRatePct = 8.50,
        rateLabel = "ISOLATED BORROW APR",
        privacyBadge = "Isolated Position",
        riskScore = 3,
        riskLabel = "Moderate Risk (Liquidation)",
        riskNote = "If ZEC drops near your liquidation price, collateral may be liquidated to cover debt.",
        yieldTitle = "Unlock Private Dollars Without Selling ZEC",
        yieldNote = "Keep ZEC upside while routing private USD directly to your Private Solana balance or Zigs Cards.",
        privacyNote = "Isolated per-position vault keeps your main Zigs balance and spending history private.",
        flowTitle = "Confidential credit flow",
        flowSteps = listOf(
            "Shielded ZEC Collateral" to "Approved locally by your devices",
            "Isolated Credit Vault" to "Zero pooled contagion across users",
            "Private USD Settlement" to "Hold privately or fund Zigs Cards",
        ),
        strategies = emptyList(),
        presets = listOf(10.0, 25.0, 100.0),
        quantizedBuckets = false,
    ),
    EarnVaultMarket(
        id = "zigs-zec-composable",
        title = "Composable Yield Vault",
        subtitle = "Automated Multi-Strategy · Isolated",
        asset = OverviewAsset.Zec,
        status = "live",
        live = false,
        headlineRatePct = 6.80,
        rateLabel = "EST. COMPOSABLE APY",
        privacyBadge = "Disposable Sub-Account",
        riskScore = 4,
        riskLabel = "Elevated Risk",
        riskNote = "Cross-chain bridge, smart-contract, and liquidity-pool impermanent loss risk.",
        yieldTitle = "4.2% – 9.8% Multi-Strategy Yield",
        yieldNote = "Captures deeper cross-chain lending and liquidity-pool returns via isolated sub-accounts.",
        privacyNote = "Each position runs in a disposable sub-account so your main Zigs wallet stays unlinked.",
        flowTitle = "Isolated composable flow",
        flowSteps = listOf(
            "Shielded ZEC Input" to "Approved locally by your devices",
            "Disposable Sub-Account" to "Single-use isolated strategy account",
            "Automated Yield Exit" to "Returns privately to a fresh address",
        ),
        strategies = listOf(
            EarnStrategyItem("conservative-lend", "Conservative Lending", "ZEC", 4.20, "Overcollateralized ZEC lending pool."),
            EarnStrategyItem("balanced-lp", "Balanced Liquidity", "ZEC", 6.80, "Automated multi-pool ZEC liquidity."),
            EarnStrategyItem("active-vault", "Active Yield Strategy", "ZEC", 9.80, "Dynamic liquidity + fee compounding."),
        ),
        presets = listOf(5.0, 25.0, 100.0),
        quantizedBuckets = false,
    ),
    EarnVaultMarket(
        id = "zigs-sol-yield",
        title = "Shielded SOL Yield",
        subtitle = "Private Ring Staking · Zero Claim Pings",
        asset = OverviewAsset.Sol,
        status = "live",
        live = false,
        headlineRatePct = 6.52,
        rateLabel = "LIVE SHIELDED STAKING APY",
        privacyBadge = "Ring-Shielded Accrual",
        riskScore = 2,
        riskLabel = "Low–Moderate Risk",
        riskNote = "Validator slashing, staking pool smart-contract, and secondary-market exit-spread risk.",
        yieldTitle = "5.9% – 6.5% Native SOL Staking",
        yieldNote = "Appreciating liquid-staking balance compounds validator and MEV rewards with zero claim pings.",
        privacyNote = "Quantized SOL exits your Private Ring via a disposable keypair and re-enters encrypted.",
        flowTitle = "Ring-to-Ring private staking flow",
        flowSteps = listOf(
            "Private Ring Exit" to "Quantized SOL leaves via disposable keypair",
            "Atomic Staking" to "Converts in one tx with zero claim pings",
            "Re-Shielded Accrual" to "Yield-bearing token compounds inside your Ring",
        ),
        strategies = listOf(
            EarnStrategyItem("sol-basket", "Multi-Validator Basket", "SOL", 6.52, "Diversified validator basket compounding silently."),
            EarnStrategyItem("sol-core", "Core Liquid Stake", "SOL", 6.10, "Deepest Solana staking liquidity with MEV rewards."),
            EarnStrategyItem("sol-zerofee", "Zero-Fee Validator Pool", "SOL", 5.88, "0%-commission staking pool with zero claim pings."),
        ),
        presets = listOf(1.0, 5.0, 10.0, 25.0),
        quantizedBuckets = true,
    ),
    EarnVaultMarket(
        id = "zigs-sol-usd",
        title = "Private Dollar Yield",
        subtitle = "Solana USDC Vaults · Live Exit Liquidity",
        asset = OverviewAsset.Usdc,
        status = "live",
        live = false,
        headlineRatePct = 4.34,
        rateLabel = "30-DAY REALIZED DOLLAR APY",
        privacyBadge = "Ring-Shielded Shares",
        riskScore = 2,
        riskLabel = "Low–Moderate Risk",
        riskNote = "Borrower utilization can temporarily cap instant withdrawals; check live exit liquidity first.",
        yieldTitle = "4.3% – 5.4% Private Dollar Yield",
        yieldNote = "Overcollateralized USDC vaults compound continuously into an appreciating receipt share.",
        privacyNote = "Quantized USDC deposits via a disposable account and re-enters encrypted as vault shares.",
        flowTitle = "Ring-shielded dollar vault flow",
        flowSteps = listOf(
            "Quantized Dollar Exit" to "Standard USDC bucket exits via disposable account",
            "Vault Share Mint" to "Mints appreciating dollar vault shares in one tx",
            "Ring-Shielded Shares" to "Vault shares re-enter encrypted with live liquidity",
        ),
        strategies = listOf(
            EarnStrategyItem("usd-prime", "Core Prime Dollar", "USDC", 4.34, "Overcollateralized prime USDC lending vault."),
            EarnStrategyItem("usd-balanced", "Balanced Dollar Vault", "USDC", 4.85, "Multi-reserve curated USDC lending pool."),
            EarnStrategyItem("usd-rwa", "Treasury & Credit Dollar", "USDC", 5.40, "Diversified credit and treasury-backed USDC vault."),
        ),
        presets = listOf(100.0, 500.0, 1000.0, 5000.0),
        quantizedBuckets = true,
    ),
    EarnVaultMarket(
        id = "zigs-sol-confidential",
        title = "Confidential Vaults",
        subtitle = "Encrypted State · Zero Public Hop",
        asset = OverviewAsset.Sol,
        status = "preview",
        live = false,
        headlineRatePct = 6.52,
        rateLabel = "BENCHMARK CONFIDENTIAL APY",
        privacyBadge = "Zero Public Hop",
        riskScore = 3,
        riskLabel = "Audit-Gated Preview",
        riskNote = "Emerging ZK and MPC vault contracts carry novel cryptography risk; locked pending formal audits.",
        yieldTitle = "4.3% – 6.5% Encrypted Benchmark",
        yieldNote = "Targets native staking and dollar yield directly inside encrypted on-chain state.",
        privacyNote = "No plaintext conversion hop: deposit size, share balance, and yield stay encrypted end-to-end.",
        flowTitle = "End-to-end encrypted vault flow",
        flowSteps = listOf(
            "Local ZK Proof" to "Devices prove balance without revealing amount",
            "Encrypted Vault State" to "Yield accrues inside ciphertext with 0 public hops",
            "Silent Private Exit" to "Principal and yield return inside your Private Ring",
        ),
        strategies = listOf(
            EarnStrategyItem("conf-ring-escrow", "Private Ring Escrow Stake", "SOL", 6.52, "Programmable Ring escrow stakes SOL inside encrypted state.", badge = "Audit Gate"),
            EarnStrategyItem("conf-mpc-dollar", "Encrypted MPC Dollar Vault", "USDC", 4.34, "Multi-party encrypted vault accounting with hidden size.", badge = "Mainnet Preview"),
            EarnStrategyItem("conf-stream-vault", "Confidential Streaming Vault", "USDC", 4.79, "Native confidential-transfer vault shares.", badge = "Protocol Audit"),
        ),
        presets = listOf(1.0, 5.0, 10.0, 25.0),
        quantizedBuckets = true,
    ),
)

internal class EarnMarketsClient(
    client: OkHttpClient = OkHttpClient(),
    private val endpoint: String = "https://app.zigs.app/earn/markets",
) {
    private val http = client.newBuilder()
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun fetchMarkets(): List<EarnVaultMarket> {
        val defaults = defaultEarnMarkets()
        return try {
            val req = Request.Builder().url(endpoint).header("X-Zigs-Client", "mobile").get().build()
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return defaults
                val body = res.body?.string() ?: return defaults
                parseMarkets(body, defaults)
            }
        } catch (_: Exception) {
            defaults
        }
    }

    internal fun parseMarkets(jsonText: String, defaults: List<EarnVaultMarket>): List<EarnVaultMarket> {
        val root = JSONObject(jsonText)
        val arr = root.optJSONArray("markets") ?: return defaults
        val byId = HashMap<String, JSONObject>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id", "")
            if (id.isNotEmpty()) byId[id] = obj
        }
        return defaults.map { base ->
            val remote = byId[base.id] ?: return@map base
            val metrics = remote.optJSONObject("metrics")
            val rate = when (base.id) {
                "zigs-zec-yield" -> optFinite(metrics, "supplyApyPct")
                "zigs-zec-credit" -> optFinite(metrics, "borrowAprPct")
                else -> optFinite(metrics, "defaultApyPct")
            } ?: base.headlineRatePct
            val strategies = parseStrategies(metrics?.optJSONArray("strategies"), base)
            base.copy(
                status = remote.optString("status", base.status),
                live = remote.optBoolean("live", false),
                headlineRatePct = rate,
                strategies = strategies,
            )
        }
    }

    private fun parseStrategies(arr: JSONArray?, base: EarnVaultMarket): List<EarnStrategyItem> {
        if (arr == null || arr.length() == 0) return base.strategies
        val out = ArrayList<EarnStrategyItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val tvlSol = optFinite(o, "tvlSol")
            val tvlUsd = optFinite(o, "tvlUsd")
            val availUsd = optFinite(o, "availableUsd")
            val tvlLabel = when {
                tvlSol != null -> formatCompactSol(tvlSol)
                tvlUsd != null -> formatCompactDollar(tvlUsd)
                else -> null
            }
            out += EarnStrategyItem(
                id = o.optString("id", "strat-$i"),
                label = o.optString("label", base.title),
                assetSymbol = o.optString("asset", base.asset.symbol),
                estApyPct = optFinite(o, "estApyPct") ?: (base.headlineRatePct ?: 0.0),
                summary = o.optString("summary", ""),
                tvlLabel = tvlLabel,
                exitLiquidityLabel = availUsd?.let(::formatCompactDollar),
                badge = o.optString("readinessLabel", "").ifBlank { null },
            )
        }
        return if (out.isEmpty()) base.strategies else out
    }

    private fun optFinite(obj: JSONObject?, key: String): Double? {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return null
        val v = obj.optDouble(key, Double.NaN)
        return if (v.isFinite()) v else null
    }
}
