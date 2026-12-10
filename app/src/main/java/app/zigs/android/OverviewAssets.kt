package app.zigs.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.zigs.android.seeker.TokenMedallion
import java.math.BigDecimal
import java.math.MathContext

internal enum class OverviewAsset(val symbol: String, val fullName: String, val drawable: Int) {
    Zec("ZEC", "Zcash", R.drawable.zigs_zec),
    Sol("SOL", "Solana", R.drawable.zigs_sol),
    Usdc("USDC", "USD Coin", R.drawable.zigs_usdc),
}

internal data class OverviewAssetBalance(
    val asset: OverviewAsset,
    val network: String,
    val privateAmount: BigDecimal?,
    val publicAmount: BigDecimal?,
    val publicMinimum: Boolean = false,
    val privateSaved: Boolean = false,
) {
    val total: BigDecimal? get() = privateAmount?.let { private -> publicAmount?.let(private::add) }
    val totalText: String? get() = amountText(total, publicMinimum)
    val privateText: String? get() = amountText(privateAmount)
    val publicText: String? get() = amountText(publicAmount, publicMinimum)

    private fun amountText(amount: BigDecimal?, minimum: Boolean = false): String? = amount?.let {
        val prefix = if (minimum) "At least " else ""
        "$prefix${it.stripTrailingZeros().toPlainString()} ${asset.symbol}"
    }
}

internal fun overviewAssets(page: WalletPage): List<OverviewAssetBalance> {
    val zec = page.balance?.whole("spendable")?.let { spendable ->
        BigDecimal.valueOf(spendable, 8).add(BigDecimal.valueOf(page.balance.whole("pending") ?: 0L, 8))
    }
    val publicZec = (page.publicZecFunds as? PublicZecFunds.Ready)?.takeUnless {
        page.rules.network == WalletNetwork.Mainnet && it.at != null &&
            !portfolioFresh(it.at, nowMillis(), portfolioBalanceFreshMs)
    }?.balance
    val publicSolana = page.publicSolanaBalance
    val privateSolana = page.privateSolanaFunds?.balance
    val noPrivateSolana = page.solanaMode == SolanaSetupMode.Public
    val privateSol = if (noPrivateSolana) BigDecimal.ZERO else privateSolana?.sol?.toBigDecimalOrNull()
    val privateUsdc = if (noPrivateSolana) BigDecimal.ZERO else privateSolana?.usdc?.toBigDecimalOrNull()
    val privateSaved = privateSolana != null && page.privateSolanaFunds !is PrivateSolanaFunds.Ready
    val publicUsdc = publicSolana?.let {
        when {
            it.usdcError != null -> null
            it.usdc == null -> BigDecimal.ZERO
            else -> it.usdc.toBigDecimalOrNull()
        }
    }
    val solanaNetwork = SolanaSetupMode.privateMode(page.rules.network).networkLabel
    return listOf(
        OverviewAssetBalance(OverviewAsset.Zec, page.rules.network.label, zec,
            publicZec?.let { BigDecimal.valueOf(it.total, 8) }, publicMinimum = publicZec?.more == true,
            privateSaved = zec != null && !page.zcashHistoryCurrent),
        OverviewAssetBalance(OverviewAsset.Sol, solanaNetwork, privateSol, publicSolana?.sol?.toBigDecimalOrNull(),
            privateSaved = privateSaved),
        OverviewAssetBalance(OverviewAsset.Usdc, solanaNetwork, privateUsdc, publicUsdc, privateSaved = privateSaved),
    )
}

@Composable
internal fun OverviewAssetRows(
    page: WalletPage,
    assets: List<OverviewAssetBalance>,
    moveSolana: ((BalanceMoveDirection, String) -> Unit)?,
    makeZecPrivate: (() -> Unit)?,
    makeZecPublic: ((String, String) -> Unit)?,
    hideBalances: Boolean = false,
) {
    var direction by remember(page.walletGroup) { mutableStateOf<BalanceMoveDirection?>(null) }
    var zecAddress by remember(page.walletGroup) { mutableStateOf<String?>(null) }
    var reviewing by remember(page.walletGroup) { mutableStateOf(false) }
    var privacyAsset by remember(page.walletGroup, page.rules.network) { mutableStateOf<OverviewAsset?>(null) }
    var inspectedAsset by remember(page.walletGroup, page.rules.network) { mutableStateOf<OverviewAssetBalance?>(null) }
    val privacyAssets = assets.map { it.asset }.filter { overviewPrivacyAvailable(page, it) }
    WalletPanel(Modifier.fillMaxWidth()) {
        Column {
            assets.forEachIndexed { index, balance ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val publicFunded = (balance.publicAmount?.signum() ?: 0) > 0
                val privateFunded = (balance.privateAmount?.signum() ?: 0) > 0
                val showPrivacy = balance.asset in privacyAssets
                OverviewAssetCard(
                    balance = balance,
                    privacy = if (showPrivacy) ({ privacyAsset = balance.asset }) else null,
                    hideBalances = hideBalances,
                    onInspect = { inspectedAsset = balance },
                ) {
                    when (balance.asset) {
                        OverviewAsset.Zec -> page.publicZec?.identity?.let { identity ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (makeZecPrivate != null) {
                                    OverviewMoveAction("private", "ZEC", !page.busy && publicFunded && page.zcashHistoryCurrent &&
                                        page.zecMove?.canReplace != false && page.zecMoveError == null,
                                        Modifier.weight(1f), action = makeZecPrivate)
                                }
                                if (makeZecPublic != null) {
                                    val spendable = page.balance?.whole("spendable") ?: 0L
                                    OverviewMoveAction("public", "ZEC", !page.busy && spendable > 0 && page.zcashHistoryCurrent,
                                        Modifier.weight(1f)) {
                                        reviewing = false
                                        zecAddress = identity.address
                                    }
                                }
                            }
                        }
                        OverviewAsset.Sol -> if (moveSolana != null && page.publicSolana?.identity != null &&
                            page.privateSolana?.privateIdentity != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OverviewMoveAction("private", "SOL", !page.busy && publicFunded, Modifier.weight(1f)) {
                                    reviewing = false
                                    direction = BalanceMoveDirection.ToPrivate
                                }
                                val checkingMove = page.privateSolanaRequest == PrivateSolanaRequestStatus.Checking
                                OverviewMoveAction("public", "SOL", !page.busy && privateFunded && !balance.privateSaved &&
                                    page.privateSolanaProving?.enabled == true && !checkingMove, Modifier.weight(1f)) {
                                    reviewing = false
                                    direction = BalanceMoveDirection.ToPublic
                                }
                            }
                        }
                        OverviewAsset.Usdc -> Unit
                    }
                }
            }
        }
    }
    privacyAsset?.takeIf { it in privacyAssets }
        ?.let { BalancePrivacySheet(it, dismiss = { privacyAsset = null }) }
    LaunchedEffect(privacyAsset, privacyAssets) {
        val selected = privacyAsset ?: return@LaunchedEffect
        if (selected !in privacyAssets) privacyAsset = null
    }
    val selected = direction
    if (selected != null && moveSolana != null) {
        BalanceMoveDialog(selected, page.walletName, page.publicSolanaBalance?.sol,
            page.privateSolanaFunds?.balance?.sol, page.busy, { direction = null }, page.error.takeIf { reviewing }) { amount ->
            reviewing = true
            moveSolana(selected, amount)
        }
    }
    val receivingAddress = zecAddress
    if (receivingAddress != null && makeZecPublic != null) {
        val zec = assets.first()
        BalanceMoveDialog(BalanceMoveDirection.ToPublic, page.walletName,
            zec.publicText?.removeSuffix(" ZEC"), zec.privateText?.removeSuffix(" ZEC"), page.busy,
            { zecAddress = null }, page.error.takeIf { reviewing }, unit = "ZEC", receivingAddress = receivingAddress) { amount ->
            reviewing = true
            makeZecPublic(amount, receivingAddress)
        }
    }
    inspectedAsset?.let { selected ->
        val quote = page.portfolio?.prices?.get(selected.asset)?.usd?.toDouble()
        val historyPrices = page.portfolio?.history?.mapNotNull { obs ->
            obs.positions.firstOrNull { it.asset == selected.asset }?.usd?.toDouble()?.takeIf { it > 0.0 }
        } ?: emptyList()
        val canShieldZec = makeZecPrivate != null && !page.busy && page.zcashHistoryCurrent &&
            page.zecMove?.canReplace != false && page.zecMoveError == null
        val canShieldSol = moveSolana != null && !page.busy && page.solanaMode?.isPrivate == true
        AssetDetailSheet(
            balance = selected,
            spotPriceUsd = quote,
            historyPrices = historyPrices,
            hideBalances = hideBalances,
            onDismiss = { inspectedAsset = null },
            onMakePrivate = when (selected.asset) {
                OverviewAsset.Zec -> if (canShieldZec) makeZecPrivate else null
                OverviewAsset.Sol -> if (canShieldSol) {
                    {
                        reviewing = false
                        direction = BalanceMoveDirection.ToPrivate
                    }
                } else null
                OverviewAsset.Usdc -> null
            },
        )
    }
}

@Composable
private fun OverviewAssetCard(
    balance: OverviewAssetBalance,
    privacy: (() -> Unit)?,
    hideBalances: Boolean = false,
    onInspect: (() -> Unit)? = null,
    actions: @Composable () -> Unit,
) {
    val cardView = androidx.compose.ui.platform.LocalView.current
    Column(
        Modifier
            .fillMaxWidth()
            .then(
                if (onInspect != null) Modifier.clickable {
                    ZigsHapticGrammar.select(cardView)
                    onInspect()
                } else Modifier,
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TokenMedallion(balance.asset.symbol, size = 36.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(balance.asset.symbol, style = MaterialTheme.typography.titleMedium)
                    Text(balance.asset.fullName, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                QuietText(balance.network)
            }
            Text(if (hideBalances) "••••••" else (balance.totalText ?: "—"), Modifier.weight(1.05f),
                fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.End)
        }
        if (privacy != null) BalancePrivacyEntry(balance.asset, privacy)
        if (!hideBalances && balance.privateSaved) QuietText("Saved private balance")
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                if (!hideBalances) {
                    val priv = balance.privateText?.removeSuffix(" ${balance.asset.symbol}") ?: "—"
                    val pub = balance.publicText?.removeSuffix(" ${balance.asset.symbol}") ?: "—"
                    val privAmt = balance.privateAmount
                    val pubAmt = balance.publicAmount
                    val knownExact = privAmt != null && pubAmt != null && !balance.publicMinimum
                    val privNum = privAmt?.toFloat()?.coerceAtLeast(0f) ?: 0f
                    val pubNum = pubAmt?.toFloat()?.coerceAtLeast(0f) ?: 0f
                    val totalNum = privNum + pubNum
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (knownExact && totalNum > 0f) {
                            PrivacyRatioDonut(
                                ratio = (privNum / totalNum).coerceIn(0f, 1f),
                                mixed = privNum > 0f && pubNum > 0f,
                            )
                        }
                        Text("Private $priv · Public $pub",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            actions()
        }
    }
}

@Composable
internal fun OverviewBalanceSplit(balance: OverviewAssetBalance, compact: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            if (!compact) QuietText("Private")
            BalanceSideAmount(balance.privateText, balance.asset.symbol, "Private", compact)
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            if (!compact) QuietText("Public")
            BalanceSideAmount(balance.publicText, balance.asset.symbol, "Public", compact)
        }
    }
}

@Composable
private fun BalanceSideAmount(value: String?, symbol: String, side: String, inlineLabel: Boolean) {
    val display = value?.removeSuffix(" $symbol") ?: "—"
    val description = value?.let { "$side $it" } ?: "$side $symbol balance unavailable"
    Text(if (inlineLabel) "$side $display" else display,
        modifier = Modifier.semantics { contentDescription = description },
        style = if (inlineLabel) MaterialTheme.typography.bodySmall else MaterialTheme.typography.labelLarge,
        color = if (inlineLabel) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun PrivacyRatioDonut(ratio: Float, mixed: Boolean) {
    val active = Color(0xFF66C399)
    val track = if (mixed) Color(0x8CF5A800) else MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.size(12.dp)) {
        val stroke = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
        drawArc(color = track, startAngle = 0f, sweepAngle = 360f, useCenter = false, style = stroke)
        if (ratio > 0f) {
            drawArc(color = active, startAngle = -90f, sweepAngle = 360f * ratio, useCenter = false, style = stroke)
        }
    }
}

@Composable
private fun OverviewMoveAction(direction: String, asset: String, enabled: Boolean, modifier: Modifier = Modifier,
    action: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconRes = if (direction == "private") R.drawable.zigs_security else R.drawable.zigs_unshield
    OutlinedButton(onClick = action, enabled = enabled, contentPadding = PaddingValues(0.dp),
        shape = CircleShape,
        border = BorderStroke(1.dp, if (enabled) scheme.outline else scheme.outlineVariant),
        modifier = Modifier.size(44.dp, 34.dp).semantics { contentDescription = "Make $asset $direction" }) {
        Glyph(iconRes, tint = if (enabled) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.36f))
    }
}
