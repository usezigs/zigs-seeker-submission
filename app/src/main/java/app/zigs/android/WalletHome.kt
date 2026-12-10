package app.zigs.android

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import app.zigs.android.seeker.PebbledLeatherGrain
import app.zigs.android.seeker.SeekerHaptics
import app.zigs.android.seeker.TokenMedallion
import app.zigs.android.seeker.ZebraShimmerSweepOverlay
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.zigs.android.seeker.LocalSeeker
import app.zigs.android.seeker.SeekerColors

internal data class OverviewDetailsActions(
    val approvals: () -> Unit,
    val solanaApproval: (String) -> Unit,
    val publicZecApproval: (PublicZecKind) -> Unit,
    val showActivity: () -> Unit,
    val activity: (WalletActivityRecord) -> Unit,
    val manageDevices: () -> Unit,
)

internal data class OverviewReviewQueue(
    val zcash: List<PaymentState>,
    val privateSolana: List<PrivateSolanaPaymentRow>,
    val publicZec: List<PublicZecPaymentState>,
    val publicSolana: List<SolanaPaymentRow>,
) {
    val count get() = zcash.size + privateSolana.size + publicZec.size + publicSolana.size
}

internal fun WalletPage.overviewReviewQueue() = OverviewReviewQueue(
    payments.filter { it.canApprove },
    privateSolanaPayments.filter { payment ->
        payment.state == PrivateSolanaApprovalState.Review && privateSolanaReceipts.none {
            it.id == payment.id && it.status != PrivateSolanaSettlement.Failed
        }
    },
    listOfNotNull(zecMove, publicZecSend).filter { it.canApprove },
    solanaPayments.filter { it.needsApproval && it.canReview },
)

@Composable
internal fun Overview(
    page: WalletPage, receive: () -> Unit, send: () -> Unit, open: (String) -> Unit, solana: () -> Unit,
    privateSolana: () -> Unit, openPrivatePayment: (String) -> Unit, swap: (() -> Unit)? = null,
    moveSolana: ((BalanceMoveDirection, String) -> Unit)? = null, makeZecPrivate: (() -> Unit)? = null,
    refreshPublicBalances: (() -> Unit)? = null,
    makeZecPublic: ((String, String) -> Unit)? = null,
    retryPortfolio: (() -> Unit)? = null,
    openPortfolio: (() -> Unit)? = null,
    zcashOnly: Boolean = false,
    details: OverviewDetailsActions? = null,
    replacementActions: ReplacementWalletActions? = null,
) {
    val assets = overviewAssets(page).let { if (zcashOnly) it.take(1) else it }
    val website = page.websiteAccess.reservedOrigin
    if (website != null && page.publicSolana?.identity == null) {
        SettingsPanel("Finish website wallet setup") {
            ExactText(website)
            QuietText(page.publicSolana?.status ?: "Checking public Solana device setup.")
            WalletAction("Open Solana setup", enabled = !page.busy, primary = false, action = solana)
        }
    }
    if (!zcashOnly && replacementActions != null) ReplacementWalletPanels(page, open, replacementActions)
    val zec = assets.first()
    val pending = page.balance?.whole("pending") ?: 0L
    val canSend = page.zcashHistoryCurrent && (page.balance?.whole("spendable") ?: 0L) > 0L
    val showPortfolio = page.rules.network == WalletNetwork.Mainnet && (page.portfolio != null || retryPortfolio != null)
    var hideBalances by rememberSaveable { mutableStateOf(false) }
    WalletPanel(Modifier.fillMaxWidth()) {
        Box {
            BrandImage("portfolio-fluted-zebra.png", Modifier.matchParentSize().alpha(.22f), ContentScale.Crop)
            PebbledLeatherGrain(Modifier.matchParentSize(), alpha = 0.06f)
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0x269945FF), Color(0x1614F195), Color(0xCC0A0A0E)),
                        ),
                    ),
            )
            ZebraShimmerSweepOverlay(page.balance, Modifier.matchParentSize())
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF14F195)),
                        )
                        Text(
                            "PRIVATE VAULT · ${page.rules.summary.uppercase()}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            letterSpacing = 1.2.sp,
                            color = Color(0xFFCFE6E4),
                        )
                    }
                    val homeView = LocalView.current
                    Surface(
                        onClick = {
                            ZigsHapticGrammar.tick(homeView)
                            hideBalances = !hideBalances
                        },
                        shape = CircleShape,
                        color = Color(0xFF161622),
                        border = BorderStroke(1.dp, Color(0x44ECE4FD)),
                    ) {
                        Text(
                            if (hideBalances) "SHOW" else "HIDE",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            letterSpacing = 1.sp,
                            color = Color(0xFFECE4FD),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                val balanceTapView = LocalView.current
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            ZigsHapticGrammar.tick(balanceTapView)
                            hideBalances = !hideBalances
                        },
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (hideBalances) {
                        QuietText("Private vault balance")
                        Text("••••••", style = MaterialTheme.typography.displaySmall, color = Color(0xFFF4F3F0))
                        QuietText("Balances masked for privacy · tap to reveal")
                    } else if (showPortfolio) key(page.walletGroup, page.solanaMode == SolanaSetupMode.Public) {
                        PortfolioOverview(page.portfolio, retryPortfolio ?: {}, engraved = false)
                        OverviewWalletSplit(overviewWalletSplit(page))
                    } else {
                        QuietText(if (zec.total == null) "Private ZEC balance" else "Total ZEC balance")
                        Text((zec.totalText ?: zec.privateText)?.removeSuffix(" ZEC") ?: "—",
                            style = MaterialTheme.typography.displaySmall)
                        QuietText(page.rules.network.label)
                        OverviewBalanceSplit(zec)
                        if (zec.privateSaved) QuietText("Saved private balance")
                        if (pending > 0) QuietText("${formatZec(pending)} awaiting confirmation")
                    }
                }
                if (!hideBalances) IncomingZcashPreview(page)
                SeekerEdgeDivider()
                OverviewPaymentActions(canSend, !page.busy, send, receive, swap)
            }
        }
    }
    val knownZec = zec.total ?: zec.privateAmount
    val anyFunded = assets.any { (it.total?.signum() ?: 0) > 0 || (it.privateAmount?.signum() ?: 0) > 0 || (it.publicAmount?.signum() ?: 0) > 0 }
    val isZeroBalance = knownZec != null && knownZec.signum() == 0 && pending == 0L && !canSend && !anyFunded
    if (isZeroBalance && !page.loading) {
        GuidedZeroBalanceCard(
            onFund = receive,
            onExplore = openPortfolio,
        )
    }
    val queue = page.overviewReviewQueue()
    val needsApproval = if (details != null) queue.count > 0 else queue.zcash.isNotEmpty() || queue.privateSolana.isNotEmpty()
    if (needsApproval) {
        OverviewHeading("Needs your approval", "View all approvals", details?.approvals)
        if (queue.zcash.isNotEmpty()) PaymentRows(page, queue.zcash.take(1), open)
        if (queue.privateSolana.isNotEmpty()) {
            PrivateSolanaApprovalRows(page, queue.privateSolana.take(1), openPrivatePayment)
        }
        if (details != null) OverviewPublicApprovals(page, queue.publicZec.take(1), queue.publicSolana.take(1), details)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OverviewHeading("Your assets", "Portfolio", openPortfolio)
        OverviewAssetRows(page, assets, moveSolana, makeZecPrivate, makeZecPublic, hideBalances = hideBalances)
        if (refreshPublicBalances != null && (page.publicZecFunds == PublicZecFunds.Unavailable ||
                page.publicSolanaBalanceRead == PublicSolanaBalanceRead.Unavailable)) {
            WalletAction("Refresh public balances", primary = false, enabled = !page.busy, action = refreshPublicBalances)
        }
        val shared = page.privateSolana?.privateIdentity != null
        if (shared || (page.rules.network == WalletNetwork.Mainnet && page.solanaMode?.isPrivate != true)) {
            WalletAction("Public Solana", primary = false, enabled = !page.busy, action = solana)
        }
        if (!zcashOnly && (shared || (page.solanaMode != SolanaSetupMode.Public && page.publicSolana?.identity == null))) {
            WalletAction("Private Solana", primary = false, enabled = !page.busy, action = privateSolana)
        }
    }
    if (details != null) {
        val unavailable = page.connectionError != null || page.solanaPaymentError != null ||
            page.privateSolanaApprovalError != null || page.publicZecSendError != null || page.zecMoveError != null
        if (!needsApproval && unavailable) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OverviewHeading("Approvals", "View all approvals", details.approvals)
            OverviewNotice("Approval status is unavailable", "Open Approvals to check your wallet.",
                R.drawable.zigs_approvals)
        }
        OverviewRecentActivity(page, 5, details.showActivity, details.activity)
        OverviewDevices(page, details.manageDevices)
    }
}

@Composable
private fun GuidedZeroBalanceCard(
    onFund: () -> Unit,
    onExplore: (() -> Unit)?,
) {
    val view = LocalView.current
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "GET STARTED · PRIVATE VAULT",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                letterSpacing = 1.2.sp,
                color = MaterialTheme.colorScheme.primary,
            )
            Text("Your vault is ready", style = MaterialTheme.typography.titleMedium)
            QuietText("Fund with shielded ZEC or private SOL to unlock instant private transfers, swaps, and yield.")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                WalletAction("Add funds", modifier = Modifier.weight(1f)) {
                    ZigsHapticGrammar.select(view)
                    onFund()
                }
                if (onExplore != null) {
                    WalletAction("Portfolio", primary = false, modifier = Modifier.weight(1f)) {
                        ZigsHapticGrammar.select(view)
                        onExplore()
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplacementWalletPanels(page: WalletPage, openPayment: (String) -> Unit, actions: ReplacementWalletActions) {
    page.pendingReplacement?.let { pending ->
        SettingsPanel("Replacement setup pending") {
            WalletFact("Replacement wallet", pending.name)
            if (page.replacement == null || page.replacement.id == pending.id) {
                QuietText("Resume setup to finish linking this saved wallet.")
                WalletAction("Resume replacement setup", enabled = !page.busy) { actions.resume(pending.id) }
            } else QuietText("The original wallet is linked to a different replacement.")
            WalletAction("Cancel pending link", primary = false, enabled = !page.busy) {
                actions.cancel(pending.id, pending.name)
            }
        }
    }
    page.replacement?.let { target -> ReplacementWalletPanel(page, target, openPayment, actions) }
    page.replacementSource?.let { original ->
        SettingsPanel("Original wallet") {
            if (original.name == null) QuietText("This wallet was created as a replacement. Open the original wallet to review the ZEC move.")
            else {
                WalletFact("Created to replace", original.name)
                WalletAction("Open original wallet", primary = false, enabled = !page.busy) { actions.open(original.id) }
            }
        }
    }
}

@Composable
private fun ReplacementWalletPanel(page: WalletPage, target: WalletReplacement,
    openPayment: (String) -> Unit, actions: ReplacementWalletActions,
) {
    val current = page.payments.lastOrNull { it.review.replacementId == target.id && it.pending }
    val ready = target.checkedAddress != null && page.zcashHistoryCurrent && page.connectionError == null
    val movable = page.balance?.whole("max_send") ?: 0L
    val pending = page.balance?.whole("pending") ?: 0L
    val complete = page.payments.lastOrNull { it.review.replacementId == target.id && it.status == "Confirmed on chain" }
        .takeIf { ready && movable <= 0L && pending <= 0L }
    val expired = page.payments.filter { it.review.replacementId == target.id && it.canProposeAgain }
        .maxByOrNull { it.createdAt ?: 0L }
    SettingsPanel("Replacement wallet") {
        target.name?.let { WalletFact("To", it) }
        QuietText(when {
            current != null -> current.status
            target.checkedAddress == null -> "Open and verify the replacement wallet before moving ZEC."
            !ready -> "Waiting for this wallet’s ZEC balance to sync."
            complete != null -> "The ZEC move is confirmed."
            movable <= 0 -> "No confirmed ZEC is available to move."
            expired != null -> "The earlier ZEC move expired. Review it to propose the move again."
            else -> "Review a move of the confirmed shielded ZEC."
        })
        if (current != null) WalletAction("Review wallet move", enabled = !page.busy) { openPayment(current.review.id) }
        else if (complete != null) WalletAction("View move receipt", enabled = !page.busy) { openPayment(complete.review.id) }
        else if (ready && movable > 0) {
            if (expired != null) WalletAction("Review expired move", enabled = !page.busy) {
                openPayment(expired.review.id)
            }
            else WalletAction("Review ZEC move", enabled = !page.busy, action = actions.review)
        }
        if (target.name != null) {
            WalletAction("Open replacement wallet", primary = false, enabled = !page.busy) { actions.open(target.id) }
        }
        if (current == null && page.pendingReplacement?.id != target.id) {
            WalletAction("Cancel replacement link", primary = false, enabled = !page.busy) {
                actions.cancel(target.id, target.name)
            }
        }
    }
}

// #54: Circular neobank quick-action row (Receive, Send, Swap, Seeker).
@Composable
private fun OverviewPaymentActions(canSend: Boolean, enabled: Boolean, send: () -> Unit, receive: () -> Unit,
    swap: (() -> Unit)?,
) {
    val seeker = LocalSeeker.current
    val view = LocalView.current
    val actions = buildList {
        if (canSend) {
            add(Triple("Send", R.drawable.zigs_send, send))
            add(Triple("Receive", R.drawable.zigs_receive, receive))
        } else {
            add(Triple("Receive", R.drawable.zigs_receive, receive))
            add(Triple("Send", R.drawable.zigs_send, send))
        }
        if (swap != null) add(Triple("Swap", R.drawable.zigs_swap, swap))
        if (seeker != null) add(Triple("Seeker", R.drawable.zigs_security) { seeker.open() })
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        actions.forEachIndexed { index, (label, icon, onClick) ->
            val primary = index == 0
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    onClick = {
                        SeekerHaptics.frameTick(view)
                        onClick()
                    },
                    enabled = enabled,
                    shape = CircleShape,
                    color = if (primary) Color(0xFFF4F3F0) else Color(0xFF161620),
                    border = if (primary) null else BorderStroke(1.dp, Color(0x44ECE4FD)),
                    modifier = Modifier.size(48.dp).semantics { contentDescription = label },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Glyph(icon, description = label, tint = if (primary) Color(0xFF09090B) else Color(0xFFF4F3F0))
                    }
                }
                Text(label, style = MaterialTheme.typography.labelSmall, color = Color(0xFFD5D4DC))
            }
        }
    }
}

@Composable
private fun OverviewPublicApprovals(page: WalletPage, zec: List<PublicZecPaymentState>, solana: List<SolanaPaymentRow>,
    details: OverviewDetailsActions,
) {
    if (zec.isEmpty() && solana.isEmpty()) return
    WalletPanel(Modifier.fillMaxWidth()) {
        Column {
            zec.forEachIndexed { index, payment ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                PaymentListRow(payment.review.kind.title, formatZec(payment.review.value), enabled = !page.busy) {
                    details.publicZecApproval(payment.review.kind)
                }
            }
            solana.forEachIndexed { index, payment ->
                if (index > 0 || zec.isNotEmpty()) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                PaymentListRow(payment.title, "${payment.amount} · ${payment.status}", enabled = !page.busy) {
                    details.solanaApproval(payment.id)
                }
            }
        }
    }
}

internal data class PairedOverviewActions(
    val receive: () -> Unit,
    val send: () -> Unit,
    val zcashPayment: (String) -> Unit,
    val solanaPayment: (String) -> Unit,
    val privateSolana: () -> Unit,
    val approvals: () -> Unit,
    val showActivity: () -> Unit,
    val activity: (WalletActivityRecord) -> Unit,
    val manageDevices: () -> Unit,
)

@Composable
internal fun PairedWalletContext(page: WalletPage) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(8.dp)) {
            WalletArtwork(page.setupArtIdentity(), WalletArtworkSize.Mark, Modifier.size(42.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(page.walletName, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            QuietText("Mainnet · Tor")
        }
    }
}

@Composable
internal fun PairedWalletOverview(page: WalletPage, actions: PairedOverviewActions) {
    val assets = overviewAssets(page).let { if (page.privateSolana?.privateIdentity == null) it.take(1) else it }
    PairedBalance(page, assets.first(), actions)

    val zcashApprovals = page.payments.filter { it.canApprove }
    val solanaApprovals = page.privateSolanaPayments.filter { it.state == PrivateSolanaApprovalState.Review }
    val needsApproval = zcashApprovals.isNotEmpty() || solanaApprovals.isNotEmpty()
    if (needsApproval) {
        OverviewHeading("Needs your approval", "View all approvals", actions.approvals)
        if (zcashApprovals.isNotEmpty()) PaymentRows(page, zcashApprovals.take(2), actions.zcashPayment)
        if (solanaApprovals.isNotEmpty()) {
            PrivateSolanaApprovalRows(page, solanaApprovals.take(2), actions.solanaPayment)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OverviewHeading("Your assets")
        WalletPanel(Modifier.fillMaxWidth()) {
            Column {
                assets.forEachIndexed { index, asset ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    if (asset.asset == OverviewAsset.Zec) PairedAssetRow(asset)
                    else Surface(onClick = actions.privateSolana, enabled = !page.busy) { PairedAssetRow(asset, true) }
                }
            }
        }
    }

    if (!needsApproval) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OverviewHeading("Approvals", "View all approvals", actions.approvals)
        OverviewNotice("No approvals waiting here", "Import the other device’s wallet update to check for new approvals.",
            R.drawable.zigs_approvals)
    }

    OverviewRecentActivity(page, 2, actions.showActivity, actions.activity)
    OverviewDevices(page, actions.manageDevices)
}

@Composable
private fun OverviewRecentActivity(page: WalletPage, limit: Int, showAll: () -> Unit, open: (WalletActivityRecord) -> Unit) {
    val hasPublicSolana = page.publicSolana?.identity != null || page.solanaPayments.isNotEmpty()
    val incomplete = !page.zcashHistoryCurrent || hasPublicSolana && !page.solanaHistoryRead
    val failed = page.connectionError != null || page.solanaPaymentError != null
    val activity = walletActivity(page).take(limit)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OverviewHeading("Recent activity", "View all activity", showAll)
        if (activity.isNotEmpty()) WalletPanel(Modifier.fillMaxWidth()) {
            Column {
                activity.forEachIndexed { index, record ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ActivityLedgerRow(record, enabled = !page.busy) { open(record) }
                }
            }
        } else {
            val label = when {
                failed -> "Activity is unavailable"
                incomplete -> "Checking activity…"
                else -> "No recent transactions"
            }
            OverviewNotice(label, if (!failed && !incomplete) "Your wallet’s transactions will appear here." else null,
                R.drawable.zigs_activity)
        }
        if (activity.isNotEmpty() && (incomplete || failed)) QuietText("Some activity may still be missing.")
    }
}

@Composable
private fun QuorumAvatarCluster(approvals: Int, devices: Int, localSeat: Int?) {
    val shown = minOf(devices, 4)
    val extra = devices - shown
    val scheme = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
            for (idx in 1..shown) {
                val req = idx <= approvals
                val local = idx == localSeat
                val border = when {
                    local -> Color(0xFF66C399)
                    req -> scheme.onSurface.copy(alpha = 0.34f)
                    else -> scheme.outline
                }
                Surface(
                    shape = CircleShape,
                    color = if (req) scheme.surfaceContainerHighest else scheme.surfaceContainerHigh,
                    border = BorderStroke(1.5.dp, border),
                    modifier = Modifier.size(24.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(idx.toString(), style = MaterialTheme.typography.labelSmall,
                            color = if (req) scheme.onSurface else scheme.onSurfaceVariant)
                    }
                }
            }
            if (extra > 0) {
                Surface(
                    shape = CircleShape,
                    color = scheme.surfaceContainerHigh,
                    border = BorderStroke(1.5.dp, scheme.outline),
                    modifier = Modifier.size(24.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("+$extra", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                    }
                }
            }
        }
        Surface(
            shape = CircleShape,
            color = scheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, scheme.outlineVariant),
        ) {
            Text("$approvals-of-$devices quorum",
                Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun OverviewDevices(page: WalletPage, manage: () -> Unit) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OverviewHeading("How this wallet works", "Manage devices", manage)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            QuorumAvatarCluster(page.rules.approvals, page.rules.devices, page.walletSigningSeat)
            val rule = when {
                page.rules.devices == 1 -> "This device approves each payment"
                page.rules.approvals == 1 -> "Any one device approves each payment"
                else -> "${page.rules.summary} approve each payment"
            }
            Text(rule, style = MaterialTheme.typography.titleMedium)
            QuietText(if (page.rules.devices == 1) "Signing access is on this device" else "Shared between your devices")
            val seekerState = LocalSeeker.current?.state?.collectAsStateWithLifecycle()?.value
            page.walletSigningSeat?.let { device ->
                val isSeeker = seekerState?.certified == true
                Surface(shape = RoundedCornerShape(14.dp),
                    color = if (isSeeker) SeekerColors.lavender else MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Text(if (isSeeker) "Device $device · Seeker Seed Vault" else "Device $device",
                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        color = if (isSeeker) SeekerColors.ink else MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun PairedBalance(page: WalletPage, zec: OverviewAssetBalance, actions: PairedOverviewActions) {
    val colors = MaterialTheme.colorScheme
    val funded = page.walletSigningSeat == 1 && page.zcashHistoryCurrent &&
        (page.balance?.whole("spendable") ?: 0L) > 0L
    val pending = page.balance?.whole("pending") ?: 0L
    WalletPanel(Modifier.fillMaxWidth()) {
        Column {
            Box(Modifier.fillMaxWidth()) {
                BrandImage("portfolio-fluted-zebra.png", Modifier.matchParentSize().alpha(.2f), ContentScale.Crop)
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietText("Total balance")
                    Text(zec.privateText ?: "—", style = MaterialTheme.typography.displaySmall)
                    QuietText("Private ZEC · ${zec.network}")
                    if (zec.privateAmount?.signum() == 1) QuietText("Everything is private")
                    if (zec.privateSaved) QuietText("Saved private balance")
                    if (!page.zcashHistoryCurrent && page.connectionError == null) QuietText("Syncing private ZEC…")
                    if (pending > 0) QuietText("${formatZec(pending)} awaiting confirmation")
                    IncomingZcashPreview(page)
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Box(Modifier.padding(12.dp)) { OverviewPaymentActions(funded, !page.busy, actions.send, actions.receive, null) }
        }
    }
}

private val overviewActionPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)

@Composable
private fun IncomingZcashPreview(page: WalletPage) {
    val amount = page.pendingZcashReceipts().sumOf { it.amount }
    if (amount > 0) StatusText("Not in a block yet: ${formatZec(amount)}")
}

@Composable
private fun PairedAssetRow(balance: OverviewAssetBalance, opensDetails: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TokenMedallion(balance.asset.symbol, size = 38.dp)
        Column(Modifier.weight(1f)) {
            Text(balance.asset.symbol, style = MaterialTheme.typography.titleMedium)
            QuietText(balance.network)
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            val privateLabel = balance.privateText
            if (privateLabel != null) {
                Text(privateLabel, textAlign = TextAlign.End, style = MaterialTheme.typography.titleMedium)
            } else {
                SeekerShimmerBar(Modifier.size(width = 76.dp, height = 18.dp))
            }
            QuietText(if (balance.privateSaved) "Saved private balance" else "Private")
        }
        if (opensDetails) Glyph(R.drawable.zigs_chevronright)
    }
}

@Composable
private fun OverviewHeading(title: String, actionLabel: String? = null, action: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        if (actionLabel != null && action != null) {
            TextButton(onClick = action, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(actionLabel, style = MaterialTheme.typography.labelMedium)
                    Glyph(R.drawable.zigs_chevronright)
                }
            }
        }
    }
}

@Composable
private fun OverviewNotice(title: String, description: String?, icon: Int) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth()) {
            BrandImage(
                "rail-zebra.png",
                Modifier.size(110.dp).align(Alignment.CenterEnd).alpha(0.05f),
                ContentScale.Fit,
                tint = Color.White,
            )
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(icon, tint = Color(0xFFCFE6E4))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    description?.let { QuietText(it) }
                }
            }
        }
    }
}

internal data class RecipientForm(val address: String = "", val amount: String = "", val memo: String = "", val name: String? = null)

@Composable
internal fun FullReceivingAddress(address: String, preview: Boolean, showLabel: String = "View full address") {
    val long = preview && address.length > 64
    var expanded by rememberSaveable(address) { mutableStateOf(false) }
    if (!long || expanded) {
        ExactText(address)
    } else {
        Text(address.take(22) + "…" + address.takeLast(10), fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall)
    }
    if (long) TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "Hide full address" else showLabel)
    }
}

@Composable
internal fun ReceivingAddress(address: String, label: String) {
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            FullReceivingAddress(address, preview = true)
        }
    }
    var showQr by remember(address) { mutableStateOf(false) }
    WalletAction(if (showQr) "Hide QR code" else "Show QR code", primary = false) { showQr = !showQr }
    if (showQr) ReceiveQr(address)
    CopyAction(address, "Copy ${label.replaceFirstChar { it.lowercase() }}", sensitive = false)
    val context = LocalContext.current
    WalletAction("Share address", primary = false) {
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, address)
        context.startActivity(Intent.createChooser(share, null))
    }
}

@Composable
private fun PrivateSolanaApprovalRows(
    page: WalletPage, rows: List<PrivateSolanaPaymentRow>, open: (String) -> Unit,
) {
    WalletPanel {
        Column {
            rows.forEachIndexed { index, payment ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                PaymentListRow(payment.title, page.privateSolanaStatus(payment.id) ?: payment.state.label,
                    enabled = !page.busy) {
                    open(payment.id)
                }
            }
        }
    }
}

@Composable
private fun PaymentRows(page: WalletPage, items: List<PaymentState>, open: (String) -> Unit) {
    WalletPanel {
        Column {
            items.forEachIndexed { index, payment ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val amount = formatZec(payment.review.amount)
                val move = page.isZecWalletMove(payment.review)
                val title = if (move) BalanceMoveDirection.ToPublic.title("ZEC") else payment.walletNote ?: amount
                val detail = if (move || payment.walletNote != null) "$amount · ${payment.status}" else payment.status
                val unread = page.activeWalletUnread.payments[payment.review.id] ?: 0
                PaymentListRow(title, if (unread > 0) "$detail · ${unreadMessagesLabel(unread)}" else detail) {
                    open(payment.review.id)
                }
            }
        }
    }
}

@Composable
internal fun PaymentListRow(title: String, detail: String, enabled: Boolean = true, open: () -> Unit) {
    Surface(onClick = open, enabled = enabled, modifier = Modifier.fillMaxWidth().semantics { role = Role.Button }) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (detail.isNotEmpty()) QuietText(detail)
            }
            Glyph(R.drawable.zigs_chevronright)
        }
    }
}
