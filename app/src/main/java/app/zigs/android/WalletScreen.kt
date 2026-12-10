package app.zigs.android

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import app.zigs.android.seeker.LocalSeeker
import app.zigs.android.seeker.SeekerFrame
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal enum class Route {
    Welcome, Menu, ProtectDuringSetup, Ownership, CreatePlan, Rule, Create, CreateReview, IndividualCheckout,
    Join, InviteReview, Connection, Restore, Help,
    GuideLesson, Diagnostics, TorNetwork, FileSetupStart,
    Contacts, ContactCreate, ContactJoin, DirectChat, NetworkMessages,
    Overview, Portfolio, Earn, Send, Receive, Approvals, Activity, More, Cards, Flexa, GiftCards, Draft, Payment, Recovery, Recipients, Chats, Discussion,
    TrackedRequests, TrackedRequestReview, Security, RecoveryCheck, Settings, ConnectedSites,
    Protection, PublicSolana, PrivateSolana, SolanaDraft, SolanaApproval, SolanaActivity, ZcashReceipt,
    PublicZecDraft, PublicZecPayment, PrivateSolanaDeposit, PrivateSolanaDepositReceipt, PrivateSolanaApproval,
    PrivateSolanaDraft, PrivateSolanaExecution, Swap, Business, Enterprise, BusinessBackup, BusinessRestore,
    BusinessWalletOwnership, BusinessWalletRule, BusinessWalletDetails, BusinessWalletReview,
    WalletPlan, BusinessConversion, BusinessZecDraft, SetupArtwork, ChangeDevices, ReplacementReview,
}

private val sections = listOf(Route.Overview, Route.Send, Route.Approvals, Route.Activity, Route.More)
private val mobileTabs = listOf(Route.Overview, Route.Earn, Route.Swap, Route.Activity, Route.Cards)
private val extraNavRoutes = setOf(Route.Cards, Route.Swap)
private val hubHeaderRoutes = setOf(Route.Overview, Route.Earn, Route.Swap, Route.Activity, Route.Cards, Route.Portfolio, Route.Send, Route.Approvals)
private val refreshableRoutes = setOf(Route.Overview, Route.Portfolio)

private fun routeTransition(from: Route, to: Route): ContentTransform {
    val fromTab = mobileTabs.indexOf(from).takeIf { it >= 0 } ?: sections.indexOf(from)
    val toTab = mobileTabs.indexOf(to).takeIf { it >= 0 } ?: sections.indexOf(to)
    val ease = FastOutSlowInEasing
    return when {
        from == to -> fadeIn(tween(150)) togetherWith fadeOut(tween(120))
        fromTab >= 0 && toTab >= 0 -> {
            val dir = if (toTab >= fromTab) 1 else -1
            (slideInHorizontally(tween(220, easing = ease)) { (it * 0.06f * dir).toInt() } +
                fadeIn(tween(200, easing = ease))) togetherWith
                (slideOutHorizontally(tween(180, easing = ease)) { (-it * 0.04f * dir).toInt() } +
                    fadeOut(tween(140, easing = ease)))
        }
        toTab >= 0 -> {
            (slideInHorizontally(tween(240, easing = ease)) { (-it * 0.08f).toInt() } +
                fadeIn(tween(200, easing = ease))) togetherWith
                (slideOutHorizontally(tween(200, easing = ease)) { (it * 0.08f).toInt() } +
                    fadeOut(tween(140, easing = ease)))
        }
        else -> {
            (slideInHorizontally(tween(240, easing = ease)) { (it * 0.08f).toInt() } +
                fadeIn(tween(200, easing = ease))) togetherWith
                (slideOutHorizontally(tween(200, easing = ease)) { (-it * 0.04f).toInt() } +
                    fadeOut(tween(140, easing = ease)))
        }
    }
}
private val pairedRoutes = sections + setOf(Route.Receive, Route.Draft, Route.Payment, Route.Recipients,
    Route.ZcashReceipt, Route.Recovery, Route.RecoveryCheck, Route.PrivateSolana,
    Route.PrivateSolanaDeposit, Route.PrivateSolanaDepositReceipt, Route.PrivateSolanaApproval,
    Route.PrivateSolanaDraft, Route.PrivateSolanaExecution)
private val portfolioRoutes = setOf(Route.Portfolio, Route.Earn)
private val railSections = listOf(Route.Overview, Route.Swap, Route.Send, Route.Earn,
    Route.Cards, Route.Activity, Route.More)
private val contactRoutes = setOf(Route.Contacts, Route.ContactCreate, Route.ContactJoin, Route.DirectChat)
private val businessSetupRoutes = setOf(Route.BusinessWalletOwnership, Route.BusinessWalletRule,
    Route.BusinessWalletDetails, Route.BusinessWalletReview)
private val businessRoutes = businessSetupRoutes + setOf(Route.Business, Route.Enterprise, Route.BusinessBackup, Route.BusinessRestore)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WalletScreen(
    page: WalletPage, incoming: String?, wallet: WalletViewModel,
    exportCsv: (String, List<WalletActivityRecord>) -> Unit = { _, _ -> },
    setMessageNotifications: ((Boolean) -> Unit)? = null,
    openTorWallet: (() -> Unit)? = null,
    reconnectTorWallet: (() -> Unit)? = null,
    leaveTorWallet: (() -> Unit)? = null,
    sharedPaymentInbox: SharedPaymentInbox? = null,
    authenticate: (Boolean) -> Unit,
) {
    var route by rememberSaveable { mutableStateOf(Route.Welcome) }
    var connectionReturn by rememberSaveable { mutableStateOf(Route.Welcome) }
    var protectionReturn by rememberSaveable { mutableStateOf(Route.Welcome) }
    var protectionNext by rememberSaveable { mutableStateOf(Route.Ownership) }
    var paymentReturn by rememberSaveable { mutableStateOf(Route.Approvals) }
    var portfolioReturn by rememberSaveable { mutableStateOf(Route.Overview) }
    var earnReturn by rememberSaveable { mutableStateOf(Route.More) }
    var cardsReturn by rememberSaveable(page.walletGroup) { mutableStateOf(Route.More) }
    var flexaReturn by rememberSaveable(page.walletGroup) { mutableStateOf(Route.More) }
    var giftCardsReturn by rememberSaveable(page.walletGroup) { mutableStateOf(Route.More) }
    var portfolioTransfer by rememberSaveable { mutableStateOf<Route?>(null) }
    var requestReturn by rememberSaveable(page.walletGroup) { mutableStateOf<Route?>(null) }
    var recipientsReturn by rememberSaveable(page.walletGroup) { mutableStateOf(Route.More) }
    var chatRequest by remember(page.walletGroup, route) { mutableStateOf<ZcashPaymentRequest.Ready?>(null) }
    var trackedReturn by rememberSaveable { mutableStateOf(Route.More) }
    var trackedIncoming by remember { mutableStateOf<TrackedZcashRequest?>(null) }
    var trackedPayerWallet by remember { mutableStateOf<SavedWallet?>(null) }
    var receiptReturn by rememberSaveable { mutableStateOf(Route.Activity) }
    var zecDraftReturn by rememberSaveable { mutableStateOf(Route.Send) }
    var solanaApprovalReturn by rememberSaveable { mutableStateOf(Route.Approvals) }
    var solanaApprovalId by rememberSaveable(page.walletGroup) { mutableStateOf<String?>(null) }
    var solanaReviewShown by rememberSaveable(page.walletGroup) { mutableStateOf(false) }
    var solanaActivityReturn by rememberSaveable { mutableStateOf(Route.Activity) }
    var activityFilter by rememberSaveable(page.walletGroup) { mutableStateOf(ActivityFilter.All) }
    var swapReturn by rememberSaveable(page.walletGroup) { mutableStateOf(Route.Overview) }
    var receiveReturn by rememberSaveable(page.walletGroup) { mutableStateOf(Route.Overview) }
    var publicZecReturn by rememberSaveable { mutableStateOf(Route.Receive) }
    var publicZecKind by rememberSaveable { mutableStateOf(PublicZecKind.Move) }
    var recoveryReturn by rememberSaveable { mutableStateOf(Route.More) }
    var restoreReturn by rememberSaveable { mutableStateOf(Route.Welcome) }
    var helpReturn by rememberSaveable { mutableStateOf(Route.Welcome) }
    var networkPrivacyReturn by rememberSaveable { mutableStateOf(Route.Settings) }
    var planReturn by rememberSaveable { mutableStateOf(Route.More) }
    var proCheckoutShown by rememberSaveable(page.walletGroup) { mutableStateOf(false) }
    var proAccessRetry by remember { mutableIntStateOf(0) }
    var lesson by rememberSaveable { mutableStateOf(GuideLesson.PaymentPrivacy) }
    var recoveryCheckReturn by rememberSaveable { mutableStateOf(Route.Recovery) }
    var protectionWalletReturn by rememberSaveable { mutableStateOf(Route.More) }
    var securityReturn by rememberSaveable { mutableStateOf(Route.More) }
    var settingsReturn by rememberSaveable { mutableStateOf(Route.More) }
    var businessReturn by rememberSaveable { mutableStateOf(Route.Welcome) }
    var enterpriseReturn by rememberSaveable { mutableStateOf(Route.Business) }
    var businessInvitation by remember { mutableStateOf("") }
    var publicSolanaReturn by rememberSaveable { mutableStateOf(Route.Overview) }
    var solanaDraftReturn by rememberSaveable { mutableStateOf(Route.Send) }
    var privateSolanaReturn by rememberSaveable { mutableStateOf(Route.Overview) }
    var depositReceiptReturn by rememberSaveable { mutableStateOf(Route.PrivateSolana) }
    var depositReturn by rememberSaveable { mutableStateOf(Route.PrivateSolana) }
    var privateExecutionReturn by rememberSaveable { mutableStateOf(Route.Approvals) }
    var privateSolanaDraftReturn by rememberSaveable { mutableStateOf(Route.Send) }
    var privateSolanaApprovalReturn by rememberSaveable { mutableStateOf(Route.Approvals) }
    var privateSolanaApprovalId by rememberSaveable(page.walletGroup) { mutableStateOf<String?>(null) }
    var privateSolanaReviewShown by rememberSaveable(page.walletGroup) { mutableStateOf(false) }
    val torWallet = wallet.isTorWallet
    val mainnetTor = wallet.mainnetTorSetup
    var form by remember { mutableStateOf(wallet.initialForm) }
    var contactLink by remember { mutableStateOf("") }
    var shared by rememberSaveable { mutableStateOf(false) }
    var replacementOrigin by rememberSaveable { mutableStateOf<String?>(null) }
    var cancelReplacement by remember(page.walletGroup) { mutableStateOf<Pair<String, String?>?>(null) }
    var fileSetupJoin by rememberSaveable { mutableStateOf(false) }
    var ordinaryZcashSend by remember(page.walletGroup) {
        mutableStateOf(page.savedZcashSendDraft?.fields ?: ZcashSendFields())
    }
    var prefilledZcashSend by remember(page.walletGroup) { mutableStateOf<ZcashSendFields?>(null) }
    val zcashSend = prefilledZcashSend ?: ordinaryZcashSend
    val rows = zcashSend.rows
    fun editZcashSend(change: (ZcashSendFields) -> ZcashSendFields) {
        val fields = change(prefilledZcashSend ?: ordinaryZcashSend)
        if (prefilledZcashSend != null) prefilledZcashSend = fields
        else {
            ordinaryZcashSend = fields
            wallet.keepZcashSendDraft(page.walletGroup, fields)
        }
    }
    var renewedZec by remember(page.walletGroup) { mutableStateOf<ZecRenewal?>(null) }
    var renewingReplacement by remember(page.walletGroup) { mutableStateOf(false) }
    var solanaFields by remember(page.walletGroup) { mutableStateOf(SolanaSendFields()) }
    var privateSolanaFields by remember(page.walletGroup) { mutableStateOf(PrivateSolanaSendFields()) }
    var sendSolana by rememberSaveable(page.walletGroup) { mutableStateOf(false) }
    var sendFromPublicSolana by rememberSaveable(page.walletGroup) { mutableStateOf(false) }
    var sendPublicZec by rememberSaveable(page.walletGroup) { mutableStateOf(false) }
    var solanaDepositAmount by rememberSaveable { mutableStateOf("") }
    var publicZecForm by remember { mutableStateOf(RecipientForm()) }
    var receiveAsset by rememberSaveable { mutableStateOf(ReceiveAsset.Zec) }
    var receivePublicZec by rememberSaveable { mutableStateOf(false) }
    var paymentId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingRequest by rememberSaveable(page.walletGroup) { mutableStateOf<String?>(null) }
    var pendingSolanaRequest by rememberSaveable { mutableStateOf(false) }
    var overviewSolanaMove by remember { mutableStateOf<BalanceMoveDirection?>(null) }
    var overviewZecMove by remember { mutableStateOf<BalanceMoveDirection?>(null) }
    var portfolioRetry by remember { mutableStateOf(0) }
    var retryMarket by remember { mutableStateOf(false) }
    var refreshingPortfolio by remember { mutableStateOf(false) }
    var pendingPublicZecRequest by rememberSaveable { mutableStateOf<PublicZecKind?>(null) }
    val walletReady = !mainnetTor && page.started && page.fileSetup == null && page.setup.title == "Wallet ready"
    val setupIdentity = if (walletReady && page.setupCompletionPending) page.setupArtIdentity() else null
    val walletOpen = walletReady && setupIdentity == null
    val paired = page.pairedZcash
    val zcashOnly = torWallet || paired
    val solanaTransferMode = page.transferSolanaMode(zcashOnly = torWallet)
    val locked = page.protection == DeviceProtection.Locked
    val keyboard = LocalSoftwareKeyboardController.current
    val wide = LocalConfiguration.current.screenWidthDp >= 720
    val mobileMore = !wide && walletOpen && !zcashOnly && !locked
    var moreOpen by rememberSaveable(page.walletGroup) { mutableStateOf(false) }
    var moreOrigin by rememberSaveable(page.walletGroup) { mutableStateOf(Route.Overview) }
    var moreSettingsOpen by rememberSaveable(page.walletGroup) { mutableStateOf(false) }
    var morePaymentsOpen by rememberSaveable(page.walletGroup) { mutableStateOf(true) }
    val deviceSettings by wallet.devicePreferences.settings.collectAsStateWithLifecycle()
    val exportState by wallet.activityCsvExport.state.collectAsStateWithLifecycle()
    val activityExport = exportState.phase.takeIf { exportState.wallet == null || page.walletGroup == exportState.wallet }
        ?: ActivityExportPhase.Idle
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sharedPayment = sharedPaymentInbox?.link?.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)?.value
    val portfolioOpen = (route in portfolioRoutes || route == Route.Overview && page.rules.network == WalletNetwork.Mainnet) &&
        walletOpen && !locked
    val includePrices = route != Route.Earn

    LaunchedEffect(lifecycle, portfolioOpen, includePrices, page.walletGroup, portfolioRetry) {
        if (portfolioOpen) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val retry = retryMarket
                retryMarket = false
                if (retry) refreshingPortfolio = true
                try {
                    wallet.refreshPortfolio(retry, includePrices)
                } finally {
                    if (retry) refreshingPortfolio = false
                }
                delay(8_000)
            }
        }
    }

    val previewIncoming = (walletOpen || paired) && page.zcashHistoryCurrent && !locked
    LaunchedEffect(lifecycle, page.walletGroup, previewIncoming) {
        if (previewIncoming) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                wallet.refreshZcashMempool()
                delay(zcashMempoolRefreshMillis)
            }
        }
    }

    LaunchedEffect(route, walletOpen) {
        if (route != Route.Overview) {
            overviewSolanaMove = null
            overviewZecMove = null
        }
        if (route == Route.Swap && walletOpen) wallet.loadLiveSwaps()
        if (route == Route.BusinessConversion && walletOpen) wallet.openBusinessConversion()
    }
    LaunchedEffect(route, walletOpen, zcashOnly) {
        if (route == Route.Cards && walletOpen && !zcashOnly) {
            wallet.page.first { !it.busy }
            wallet.openCards()
        }
    }
    LaunchedEffect(route, page.walletGroup, walletOpen) {
        if (route == Route.WalletPlan && walletOpen) {
            wallet.page.first { !it.busy }
            wallet.openWalletPro()
        }
    }
    LaunchedEffect(route, form.relayUrl) {
        if (route == Route.CreatePlan && !torWallet) {
            wallet.page.first { !it.busy }
            wallet.loadWalletSetupOffer(form)
        }
    }
    LaunchedEffect(page.setupOffer) {
        if (page.setupOffer?.billingReady == false && form.addPro) form = form.copy(addPro = false)
        if (route == Route.CreatePlan && page.setupOffer?.legacy == true) route = Route.Rule
    }
    LaunchedEffect(page.individualCheckout?.wallet, page.started, locked) {
        if (page.individualCheckout != null && !page.started && !locked) route = Route.IndividualCheckout
    }
    LaunchedEffect(route, page.proAfterSetup, page.address, walletOpen, locked) {
        if (route == Route.Overview && page.proAfterSetup && page.address != null && walletOpen && !locked && !proCheckoutShown) {
            proCheckoutShown = true
            planReturn = Route.Overview
            route = Route.WalletPlan
        }
    }
    LaunchedEffect(route, walletOpen) {
        if (route == Route.SetupArtwork && walletOpen) route = Route.Overview
    }
    LaunchedEffect(page.walletGroup, setupIdentity) {
        if (setupIdentity != null && page.security == null) {
            wallet.page.first { !it.busy }
            wallet.loadWalletSecurity()
        }
    }
    val checkBatch = route == Route.Send && walletOpen && !paired && !torWallet && !locked
    val checkTorShortcut = route == Route.TorNetwork && openTorWallet != null && !locked
    LaunchedEffect(lifecycle, page.walletGroup, checkBatch, checkTorShortcut, form.relayUrl, form.password, proAccessRetry) {
        if (checkBatch || checkTorShortcut) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val permission = if (checkBatch) wallet.refreshBatchAccess() else wallet.refreshTorShortcutAccess(form)
                delay(permission?.refreshDelay() ?: 60_000L)
            }
        }
    }
    LaunchedEffect(paired) {
        if (paired) route = Route.Overview
    }
    LaunchedEffect(mobileMore, route) {
        if (!mobileMore || route !in sections && route !in portfolioRoutes &&
            route != Route.TrackedRequests) moreOpen = false
        if (mobileMore && route == Route.More) {
            route = moreOrigin
            moreOpen = true
        }
    }

    LaunchedEffect(page.privateSolana?.privateIdentity, page.privateSolanaFunds == null) {
        if (!paired && page.privateSolana?.privateIdentity != null && page.privateSolanaFunds == null) {
            wallet.readPrivateSolanaBalance()
        }
    }
    LaunchedEffect(route, page.publicZec?.identity) {
        if (route == Route.Overview && page.publicZec?.identity != null) wallet.readPublicZecBalance()
    }
    LaunchedEffect(route, page.publicSolana?.identity) {
        if (route == Route.Overview && page.publicSolana?.identity != null &&
            (page.publicSolanaBalance != null || page.publicSolanaBalanceRead == PublicSolanaBalanceRead.Unavailable)) {
            wallet.readPublicSolanaBalance()
        }
    }
    LaunchedEffect(route, page.publicSolanaBalance == null, page.publicSolanaBalanceRead) {
        if (route == Route.Overview && page.publicSolanaBalance == null && page.publicSolanaBalanceRead == null &&
            page.publicSolana?.identity != null) wallet.readPublicSolanaBalance()
    }

    var previousWallet by remember { mutableStateOf(page.walletGroup) }
    LaunchedEffect(page.started, page.walletGroup) {
        val switchedWallet = previousWallet != null && page.walletGroup != null && previousWallet != page.walletGroup
        previousWallet = page.walletGroup
        val keepingRequest = route == Route.TrackedRequests && trackedIncoming != null &&
            trackedPayerWallet != null && (page.walletGroup == null || page.walletGroup == trackedPayerWallet?.id)
        if (keepingRequest) trackedReturn = Route.Overview
        if (page.started && route.ordinal < Route.Overview.ordinal && route !in contactRoutes &&
                route != Route.NetworkMessages) route = Route.Overview
        if (!page.started || switchedWallet) {
            if (switchedWallet && !keepingRequest) route = Route.Overview
            else if (route.ordinal >= Route.Overview.ordinal && route !in businessRoutes &&
                route !in setOf(Route.TrackedRequests, Route.Settings)) {
                route = Route.Welcome
            }
            portfolioTransfer = null
            requestReturn = null
            if (!keepingRequest) trackedIncoming = null
            portfolioReturn = Route.Overview
            earnReturn = Route.More
            retryMarket = false
            ordinaryZcashSend = page.savedZcashSendDraft?.fields ?: ZcashSendFields()
            prefilledZcashSend = null
            renewedZec = null
            solanaFields = SolanaSendFields()
            privateSolanaFields = PrivateSolanaSendFields()
            sendSolana = false
            sendFromPublicSolana = false
            sendPublicZec = false
            publicZecForm = RecipientForm()
            solanaDepositAmount = ""
            receiveAsset = ReceiveAsset.Zec
            receivePublicZec = false
            activityFilter = ActivityFilter.All
            paymentId = null
            chatRequest = null
            overviewSolanaMove = null
            overviewZecMove = null
            pendingRequest = null
            pendingSolanaRequest = false
            pendingPublicZecRequest = null
        }
    }
    LaunchedEffect(page.websiteWalletSetup) {
        val website = page.websiteWalletSetup ?: return@LaunchedEffect
        form = wallet.initialForm.copy(walletName = "Website wallet", rules = website.rules)
        shared = false
        if (page.setupProtectionReady) route = Route.CreatePlan
        else {
            protectionReturn = Route.Welcome
            protectionNext = Route.CreatePlan
            route = Route.ProtectDuringSetup
        }
    }
    LaunchedEffect(route, page.pendingReplacement, page.busy) {
        if (route == Route.ReplacementReview && page.pendingReplacement != null && !page.busy) route = Route.Overview
    }
    LaunchedEffect(route, page.loading, page.busy, locked) {
        if (route == Route.Business && page.business == null && !page.loading && !page.busy && !locked &&
            page.error == null && page.fileSetup == null) wallet.openBusiness(form)
    }
    LaunchedEffect(route, page.business?.notice, page.busy) {
        if (page.business?.notice == "Business invitation accepted.") businessInvitation = ""
    }
    LaunchedEffect(route, page.business?.restored, page.busy) {
        if (!page.busy && page.business?.restored == true && route in setOf(Route.Restore, Route.BusinessRestore)) {
            wallet.acknowledgeBusinessRestore()
            route = Route.Business
        }
    }
    LaunchedEffect(route, page.business == null, page.businessWalletSetupCompleted, page.loading) {
        if (page.businessWalletSetupCompleted) {
            route = Route.Overview
            wallet.acknowledgeBusinessWalletOpen()
        } else if (route in businessSetupRoutes && page.business == null && !page.loading) {
            route = Route.Business
        }
    }
    LaunchedEffect(incoming, page.loading, page.busy, locked, walletOpen) {
        if (incoming != null && !page.loading && !page.busy && !locked) {
            if (incoming.startsWith("zigs://chat#") && (!page.started || walletOpen)) {
                contactLink = incoming
                route = Route.ContactJoin
                wallet.clearIncomingInvite()
            } else if (!page.started) {
                form = form.copy(invite = incoming)
                fileSetupJoin = incoming.contains("!file1.")
                route = if (fileSetupJoin) Route.FileSetupStart else Route.Join
                wallet.clearIncomingInvite()
            }
        }
    }
    LaunchedEffect(page.direct?.id) {
        if (page.direct != null && route in contactRoutes) {
            contactLink = ""
            route = Route.DirectChat
        } else if (page.direct == null && route == Route.DirectChat) route = Route.Contacts
    }
    val inboxOpening by wallet.openMessageInbox.collectAsStateWithLifecycle()
    LaunchedEffect(inboxOpening, page.loading, page.busy, locked, walletOpen) {
        if (inboxOpening && !page.loading && !page.busy && !locked && (!page.started || walletOpen)) {
            route = Route.Contacts
            wallet.messageInboxOpened()
        }
    }
    val visibleConversation = when {
        locked -> null
        route == Route.DirectChat -> page.direct?.id?.let { "dm:$it" }
        route == Route.Chats -> "wallet"
        route == Route.Discussion -> "pay:$paymentId"
        else -> null
    }
    LaunchedEffect(visibleConversation) {
        wallet.setReadingConversation(visibleConversation)
    }
    LaunchedEffect(route, page.networkMessages?.publicAddress, lifecycle) {
        if (route == Route.NetworkMessages && page.networkMessages != null) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) delay(if (wallet.pollNetworkMessages()) 15_000 else 3_000)
            }
        }
    }
    LaunchedEffect(page.protection, route) {
        if (route == Route.ProtectDuringSetup && page.protection == DeviceProtection.Unlocked) route = protectionNext
    }
    LaunchedEffect(locked) {
        if (locked) {
            form = wallet.initialForm
            contactLink = ""
            businessInvitation = ""
            ordinaryZcashSend = ZcashSendFields()
            prefilledZcashSend = null
            renewedZec = null
            solanaFields = SolanaSendFields()
            privateSolanaFields = PrivateSolanaSendFields()
            sendSolana = false
            sendPublicZec = false
            publicZecForm = RecipientForm()
            receiveAsset = ReceiveAsset.Zec
            receivePublicZec = false
            activityFilter = ActivityFilter.All
            paymentId = null
            pendingRequest = null
            requestReturn = null
            trackedIncoming = null
            trackedPayerWallet = null
            receiptReturn = Route.Activity
            pendingSolanaRequest = false
            pendingPublicZecRequest = null
            route = Route.Welcome
        }
    }
    val walletBusy by rememberUpdatedState(page.busy)
    LaunchedEffect(route, page.walletGroup, page.requestWalletAddress) {
        if (route == Route.TrackedRequests && page.walletGroup != null && page.requestWalletAddress != null) {
            snapshotFlow { walletBusy }.first { !it }
            wallet.loadTrackedRequests()
        }
    }
    LaunchedEffect(route, page.busy, page.loading) {
        if (route != Route.TrackedRequests || !page.busy && !page.loading) trackedPayerWallet = null
    }
    LaunchedEffect(route, page.walletGroup) {
        if (route == Route.Security) wallet.loadWalletSecurity()
    }
    LaunchedEffect(route, page.draft, page.openedTrackedPayment, page.busy) {
        if (page.busy || route !in setOf(Route.TrackedRequests, Route.TrackedRequestReview)) return@LaunchedEffect
        val prior = page.openedTrackedPayment
        if (prior != null) {
            paymentReturn = Route.TrackedRequests
            paymentId = prior
            wallet.acknowledgeTrackedPayment()
            route = Route.Payment
        } else if (page.draft?.trackedRequest != null) {
            route = Route.TrackedRequestReview
        }
    }
    LaunchedEffect(page.invitation) {
        if (route == Route.Join && page.invitation != null) route = Route.InviteReview
    }
    LaunchedEffect(page.draft, route, pendingRequest, page.expiredZecSendReview) {
        val draft = page.draft
        if (draft != null && draft.trackedRequest == null && ((route == Route.Send && draft.publicMove == null) ||
                (route == Route.Swap && draft.review.swap != null) ||
                (route == Route.Overview && draft.review.replacementId != null) ||
                (route == Route.Payment && renewingReplacement && draft.review.replacementId != null &&
                    draft.renewal?.previous?.id == paymentId) ||
                (route == Route.Overview && overviewZecMove == BalanceMoveDirection.ToPublic && draft.publicMove != null))) {
            renewingReplacement = false
            zecDraftReturn = route
            route = Route.Draft
        }
        if (route == Route.Draft && pendingRequest != null && draft == null) {
            val reviewExpired = pendingRequest == page.expiredZecSendReview
            pendingRequest = null
            if (reviewExpired) {
                route = zecDraftReturn
                return@LaunchedEffect
            }
            if (zecDraftReturn == Route.Send) {
                if (prefilledZcashSend == null) ordinaryZcashSend = ZcashSendFields()
                prefilledZcashSend = null
                renewedZec = null
            }
            requestReturn = null
            route = Route.Approvals
        }
    }
    LaunchedEffect(page.businessZecDraft, page.openedBusinessPayment, page.busy) {
        if (!page.busy && route in setOf(Route.Business, Route.BusinessZecDraft)) {
            val id = page.openedBusinessPayment
            if (id != null) {
                paymentReturn = Route.Business
                paymentId = id
                wallet.acknowledgeBusinessPayment()
                route = Route.Payment
            } else if (page.businessZecDraft != null) route = Route.BusinessZecDraft
        }
    }
    LaunchedEffect(page.solanaDraft, route, pendingSolanaRequest) {
        if ((route == Route.Send && page.solanaDraft != null) || (route == Route.Swap && page.solanaDraft?.swap != null) ||
            (route == Route.Overview && overviewSolanaMove == BalanceMoveDirection.ToPrivate &&
                page.solanaDraft?.review?.kind == SolanaPaymentKind.Shield)) {
            solanaDraftReturn = route
            route = Route.SolanaDraft
        }
        if (route == Route.SolanaDraft && pendingSolanaRequest && page.solanaDraft == null) {
            val sent = solanaFields.current
            solanaFields = solanaFields.withCurrent(sent.copy(recipient = "", amount = ""))
            pendingSolanaRequest = false
            route = Route.Approvals
        }
    }
    LaunchedEffect(route, solanaApprovalId, page.solanaReview, page.busy, page.error) {
        if (route != Route.SolanaApproval) return@LaunchedEffect
        val checked = page.solanaReview
        if (checked != null && checked.proposal.id == solanaApprovalId) solanaReviewShown = true
        else if (solanaReviewShown && checked == null && !page.busy && page.error == null) route = solanaApprovalReturn
    }
    LaunchedEffect(route, privateSolanaApprovalId, page.privateSolanaReview, page.busy, page.error) {
        if (route != Route.PrivateSolanaApproval) return@LaunchedEffect
        val checked = page.privateSolanaReview
        if (checked != null && checked.id == privateSolanaApprovalId) privateSolanaReviewShown = true
        else if (privateSolanaReviewShown && checked == null && !page.busy && page.error == null)
            route = privateSolanaApprovalReturn
    }
    LaunchedEffect(route, page.privateSolanaDraft, page.privateSolanaRequest, page.busy) {
        if (page.privateSolanaDraft != null && ((route == Route.Send && page.privateSolanaDraft.business == null &&
                page.privateSolanaDraft.walletMove == null) ||
                (route == Route.Swap && page.privateSolanaDraft.swap != null) ||
                (route == Route.Business && page.privateSolanaDraft.business != null) ||
                (page.privateSolanaDraft.walletMove != null && (route == Route.PrivateSolana ||
                    route == Route.Overview && overviewSolanaMove == BalanceMoveDirection.ToPublic)))) {
            privateSolanaDraftReturn = route
            route = Route.PrivateSolanaDraft
        }
        if (route == Route.PrivateSolanaDraft && page.privateSolanaDraft == null && !page.busy &&
            (page.privateSolanaRequest != null || privateSolanaDraftReturn == Route.Business)) {
            if (privateSolanaDraftReturn == Route.Send) {
                privateSolanaFields = privateSolanaFields.edit(privateSolanaFields.current.copy(recipient = "", amount = ""))
            }
            route = privateSolanaDraftReturn
        }
    }
    LaunchedEffect(page.openedBusinessSourceWallet, page.walletGroup, page.busy, walletOpen, page.started) {
        if (page.openedBusinessSourceWallet && !page.busy) {
            if (walletOpen) {
                wallet.acknowledgeBusinessSourceWallet()
                route = Route.Business
            } else if (!page.started) wallet.acknowledgeBusinessSourceWallet()
        }
    }
    LaunchedEffect(route, page.openedBusinessSolanaPayment, page.busy) {
        if (route == Route.Business && page.openedBusinessSolanaPayment && !page.busy) {
            privateSolanaApprovalReturn = Route.Business
            privateSolanaApprovalId = page.privateSolanaReview?.id
            privateSolanaReviewShown = false
            wallet.acknowledgeBusinessSolanaPayment()
            route = Route.PrivateSolanaApproval
        }
    }
    LaunchedEffect(route, page.publicZecDraft, pendingPublicZecRequest) {
        val draft = page.publicZecDraft
        if (draft != null && ((draft.review.kind == PublicZecKind.Move &&
                (route == Route.Receive || route == Route.Overview && overviewZecMove == BalanceMoveDirection.ToPrivate)) ||
                (draft.review.kind == PublicZecKind.Send && route == Route.Send))) {
            publicZecReturn = route
            route = Route.PublicZecDraft
        }
        val completed = pendingPublicZecRequest
        if (route == Route.PublicZecDraft && completed != null && draft == null) {
            pendingPublicZecRequest = null
            publicZecKind = completed
            if (completed == PublicZecKind.Send) publicZecForm = RecipientForm()
            route = Route.PublicZecPayment
        }
    }
    LaunchedEffect(route, page.solanaDepositResult) {
        val result = page.solanaDepositResult
        if (route == Route.PrivateSolanaDeposit && result != null) {
            solanaDepositAmount = ""
            paymentId = result
            depositReceiptReturn = depositReturn
            route = Route.PrivateSolanaDepositReceipt
        }
    }

    fun goBack() {
        if (page.busy) return
        if (page.websiteWalletSetup != null && (route in setOf(Route.CreatePlan, Route.ProtectDuringSetup) ||
                route == Route.Rule && page.setupOffer?.legacy == true)) {
            wallet.cancelWebsiteWalletSetup()
            form = wallet.initialForm
            route = Route.Welcome
            return
        }
        val destination = when (route) {
            Route.Menu, Route.Join, Route.FileSetupStart -> Route.Welcome
            Route.Help -> helpReturn
            Route.GuideLesson, Route.Diagnostics -> Route.Help
            Route.TorNetwork -> networkPrivacyReturn
            Route.Restore -> restoreReturn
            Route.ProtectDuringSetup -> protectionReturn
            Route.Ownership -> if (page.protection == DeviceProtection.Unprotected &&
                protectionNext == Route.Ownership) Route.ProtectDuringSetup
                else Route.Welcome
            Route.CreatePlan -> Route.Ownership
            Route.Rule -> if (torWallet || page.setupOffer?.legacy == true) Route.Ownership else Route.CreatePlan
            Route.Create -> Route.Rule
            Route.CreateReview -> Route.Create
            Route.ChangeDevices -> Route.Settings
            Route.ReplacementReview -> Route.ChangeDevices
            Route.IndividualCheckout -> {
                wallet.closeIndividualCheckout()
                if (page.websiteWalletSetup != null) form = wallet.initialForm
                Route.Welcome
            }
            Route.InviteReview -> {
                wallet.clearInvitationReview()
                Route.Join
            }
            Route.Connection -> connectionReturn
            Route.Portfolio -> portfolioReturn
            Route.Earn -> earnReturn
            Route.Cards -> cardsReturn
            Route.Flexa -> flexaReturn
            Route.GiftCards -> giftCardsReturn
            Route.Send -> requestReturn?.also { requestReturn = null }
                ?: if (portfolioTransfer == route) {
                    portfolioTransfer = null
                    Route.Portfolio
                } else Route.Overview
            Route.Swap -> if (portfolioTransfer == route) {
                portfolioTransfer = null
                Route.Portfolio
            } else swapReturn.also { swapReturn = Route.Overview }
            Route.Draft -> {
                pendingRequest = null
                wallet.clearPaymentDraft()
                zecDraftReturn
            }
            Route.TrackedRequests -> {
                trackedIncoming = null
                if (page.started && trackedReturn in setOf(Route.More, Route.Receive, Route.Send)) trackedReturn
                else if (page.started) Route.Overview else Route.Menu
            }
            Route.TrackedRequestReview -> {
                wallet.clearPaymentDraft()
                Route.TrackedRequests
            }
            Route.Receive -> receiveReturn
            Route.BusinessZecDraft -> {
                wallet.clearPaymentDraft()
                Route.Business
            }
            Route.SolanaDraft -> {
                pendingSolanaRequest = false
                wallet.closeSolanaReview()
                solanaDraftReturn
            }
            Route.PrivateSolanaDraft -> {
                wallet.closePrivateSolanaDraft()
                privateSolanaDraftReturn
            }
            Route.Payment -> paymentReturn
            Route.Recovery -> {
                wallet.clearRecovery()
                recoveryReturn
            }
            Route.RecoveryCheck -> {
                wallet.clearRecoveryCheck()
                recoveryCheckReturn
            }
            Route.Security -> securityReturn
            Route.Settings -> settingsReturn
            Route.ConnectedSites -> Route.Settings
            Route.ConnectedSites -> Route.Settings
            Route.PublicSolana -> {
                if (page.solanaDraft != null || page.solanaReview != null) {
                    wallet.closeSolanaReview()
                    Route.PublicSolana
                } else {
                    wallet.closePublicSolana()
                    publicSolanaReturn
                }
            }
            Route.PrivateSolana -> privateSolanaReturn
            Route.PrivateSolanaDeposit -> {
                wallet.closePrivateSolanaDeposit()
                if (page.solanaDepositDraft == null) depositReturn else Route.PrivateSolanaDeposit
            }
            Route.PrivateSolanaDepositReceipt -> {
                wallet.closePrivateSolanaDeposit()
                depositReceiptReturn
            }
            Route.Recipients -> recipientsReturn
            Route.Business -> {
                if (page.business?.expenses?.selected != null) {
                    wallet.closeBusinessExpense(receiptOnly = page.business.expenses.receipt != null)
                    Route.Business
                } else if (page.business?.batches?.schedules != null) {
                    wallet.closeBusinessSchedules()
                    Route.Business
                } else if (page.business?.section == BusinessSection.Billing && page.business.snapshot != null) {
                    wallet.selectBusinessSection(BusinessSection.Overview)
                    Route.Business
                } else {
                    businessInvitation = ""
                    wallet.closeBusiness()
                    businessReturn
                }
            }
            Route.BusinessBackup -> {
                wallet.clearBusinessBackup()
                Route.Business
            }
            Route.Enterprise -> enterpriseReturn
            Route.BusinessRestore -> Route.Business
            Route.BusinessWalletOwnership -> Route.Business
            Route.BusinessWalletRule -> Route.BusinessWalletOwnership
            Route.BusinessWalletDetails -> Route.BusinessWalletRule
            Route.BusinessWalletReview -> Route.BusinessWalletDetails
            Route.WalletPlan -> planReturn
            Route.BusinessConversion -> {
                wallet.closeBusinessConversion()
                Route.WalletPlan
            }
            Route.Protection -> protectionWalletReturn
            Route.Contacts -> {
                wallet.closeContact()
                if (page.started) Route.More else Route.Menu
            }
            Route.NetworkMessages -> if (page.networkMessageContact != null) {
                wallet.selectNetworkMessageContact(null)
                Route.NetworkMessages
            } else Route.Contacts
            Route.ContactCreate, Route.ContactJoin, Route.DirectChat -> {
                contactLink = ""
                wallet.closeContact()
                Route.Contacts
            }
            Route.Chats -> {
                wallet.closeConversation()
                Route.Contacts
            }
            Route.Discussion -> {
                wallet.closeConversation()
                Route.Payment
            }
            Route.SolanaApproval -> {
                wallet.closeSolanaReview()
                solanaApprovalReturn
            }
            Route.PrivateSolanaApproval -> {
                wallet.closePrivatePayment()
                privateSolanaApprovalReturn
            }
            Route.PrivateSolanaExecution -> privateExecutionReturn
            Route.ZcashReceipt -> receiptReturn
            Route.SolanaActivity -> solanaActivityReturn
            Route.PublicZecDraft -> {
                pendingPublicZecRequest = null
                wallet.clearPublicZecDraft()
                publicZecReturn
            }
            Route.PublicZecPayment -> publicZecReturn
            else -> if (page.started) Route.Overview else Route.Welcome
        }
        if (destination == Route.More && mobileMore) {
            route = moreOrigin
            moreOpen = true
        } else {
            if (route == Route.Send && destination != Route.Send) {
                prefilledZcashSend = null
                renewedZec = null
            }
            route = destination
        }
    }

    fun openConnection() {
        connectionReturn = route
        route = Route.Connection
    }

    fun chooseProtection(next: Route) {
        protectionReturn = route
        protectionNext = next
        route = Route.ProtectDuringSetup
    }

    fun openReplacementSettings() {
        if (page.replacement != null || page.pendingReplacement != null) {
            route = Route.Overview
            return
        }
        replacementOrigin = page.walletGroup ?: return
        form = wallet.initialForm.copy(rules = page.rules)
        if (page.setupProtectionReady) route = Route.ChangeDevices else chooseProtection(Route.ChangeDevices)
    }

    fun openBusiness() {
        businessReturn = route
        route = Route.Business
        wallet.openBusiness(form)
    }

    fun openPayment(id: String) {
        paymentReturn = route
        paymentId = id
        route = Route.Payment
        page.payments.firstOrNull { it.review.id == id && it.review.swap != null && (it.canApprove || it.finishStep != null) }
            ?.let { wallet.checkZecSwapPayment(it.review) }
    }

    fun openSolanaApproval(id: String) {
        solanaApprovalReturn = route
        solanaApprovalId = id
        solanaReviewShown = false
        wallet.reviewSolanaPayment(id)
        route = Route.SolanaApproval
    }

    fun openSolanaActivity(id: String) {
        solanaActivityReturn = route
        paymentId = id
        route = Route.SolanaActivity
    }

    fun openPrivateSolanaApproval(id: String) {
        val receipt = page.privateSolanaReceipts.firstOrNull { it.id == id }
        val recorded = page.privateSolanaPayments.any { it.id == id && it.state.historyOnly }
        if (recorded || receipt != null && receipt.status != PrivateSolanaSettlement.Failed) {
            paymentId = id
            privateExecutionReturn = route
            route = Route.PrivateSolanaExecution
            return
        }
        privateSolanaApprovalReturn = route
        privateSolanaApprovalId = id
        privateSolanaReviewShown = false
        wallet.reviewPrivatePayment(id)
        route = Route.PrivateSolanaApproval
    }

    fun openActivity(record: WalletActivityRecord) {
        when (record.type) {
            ActivityType.ZcashPayment, ActivityType.ZcashMove -> openPayment(record.id)
            ActivityType.PublicZcashPayment -> {
                publicZecKind = PublicZecKind.Send
                publicZecReturn = route
                route = Route.PublicZecPayment
            }
            ActivityType.ZcashPublicMove -> {
                publicZecKind = PublicZecKind.Move
                publicZecReturn = route
                route = Route.PublicZecPayment
            }
            ActivityType.SolanaPayment, ActivityType.SolanaMove -> openSolanaActivity(record.id)
            ActivityType.ZcashReceipt, ActivityType.ZcashPendingReceipt -> {
                receiptReturn = route
                paymentId = record.id
                route = Route.ZcashReceipt
            }
            ActivityType.SolanaDeposit -> {
                paymentId = record.id
                depositReceiptReturn = route
                route = Route.PrivateSolanaDepositReceipt
            }
            ActivityType.PrivateSolanaExecution, ActivityType.PrivateSolanaMove -> {
                paymentId = record.id
                privateExecutionReturn = route
                route = Route.PrivateSolanaExecution
            }
            ActivityType.PrivateSolanaProposal, ActivityType.PrivateSolanaMoveProposal -> openPrivateSolanaApproval(record.id)
        }
    }

    fun openPublicZec(kind: PublicZecKind) {
        publicZecKind = kind
        publicZecReturn = route
        route = Route.PublicZecPayment
    }

    fun openPublicSolana() {
        publicSolanaReturn = route
        route = Route.PublicSolana
        wallet.openPublicSolana(form.solanaUrl)
    }

    fun openPrivateSolana() {
        privateSolanaReturn = route
        route = Route.PrivateSolana
        if (!paired) wallet.openPrivateSolana(form.solanaUrl)
    }

    fun openPrivateSolanaDeposit() {
        depositReturn = route
        solanaDepositAmount = ""
        route = Route.PrivateSolanaDeposit
    }

    fun preparePrivateSolana() {
        val input = privateSolanaFields.current
        val recipient = input.recipient.trim()
        val shielded = recipient.startsWith("solana-", ignoreCase = true) ||
            recipient.matches(Regex("[a-fA-F0-9]{90,}"))
        wallet.preparePrivateSolanaDraft(input.copy(public = !shielded))
    }

    fun openPortfolio() {
        val source = if (route == Route.Earn) earnReturn else route
        if (source != Route.Portfolio) portfolioReturn = source
        route = Route.Portfolio
    }

    fun openEarn() {
        if (route != Route.Earn) earnReturn = route
        route = Route.Earn
    }

    fun openCards() {
        if (walletOpen && !zcashOnly && route != Route.Cards) {
            cardsReturn = route
            route = Route.Cards
        }
    }

    fun openFlexa() {
        if (walletOpen && route != Route.Flexa) {
            flexaReturn = route
            route = Route.Flexa
        }
    }

    fun openGiftCards() {
        if (walletOpen && route != Route.GiftCards) {
            giftCardsReturn = route
            route = Route.GiftCards
        }
    }

    fun handleFlexaRequest(req: FlexaCheckoutRequest) {
        when (req.asset) {
            FlexaAsset.Sol -> {
                solanaFields = solanaFields.copy(
                    asset = SolanaPaymentKind.Sol,
                    sol = SolanaPaymentInput(SolanaPaymentKind.Sol, req.destinationAddress, req.amount),
                )
                sendSolana = true
                sendFromPublicSolana = true
            }
            FlexaAsset.Usdc -> {
                solanaFields = solanaFields.copy(
                    asset = SolanaPaymentKind.Usdc,
                    usdc = SolanaPaymentInput(SolanaPaymentKind.Usdc, req.destinationAddress, req.amount),
                )
                sendSolana = true
                sendFromPublicSolana = true
            }
            else -> {
                sendSolana = false
                sendPublicZec = false
                prefilledZcashSend = ZcashSendFields(
                    listOf(RecipientForm(req.destinationAddress, req.amount, "", "Flexa · ${req.brandName}")),
                )
            }
        }
        requestReturn = Route.Cards
        route = Route.Send
    }

    fun fundCards(funding: CardsFunding) {
        if (page.busy || page.cards.funding != funding || page.rules.network != WalletNetwork.Mainnet ||
            page.publicSolana?.identity == null) return
        val amount = cardsDecimal(funding.shortfall, 6)
        solanaFields = solanaFields.copy(asset = SolanaPaymentKind.Usdc,
            usdc = SolanaPaymentInput(SolanaPaymentKind.Usdc, funding.payer, amount))
        privateSolanaFields = privateSolanaFields.copy(asset = "USDC")
        sendSolana = true
        sendFromPublicSolana = true
        requestReturn = Route.Cards
        route = Route.Send
    }

    fun openTrackedRequests() {
        if (route != Route.TrackedRequests) trackedReturn = route
        route = Route.TrackedRequests
    }

    fun selectSection(section: Route) {
        if (page.fileSetupTor != null) return
        if (route == Route.Draft && zecDraftReturn == Route.Send && (page.busy || section == Route.Send)) return
        if (route == Route.TrackedRequests && page.busy) return
        if (mobileMore && section == Route.More) {
            if (!moreOpen) {
                keyboard?.hide()
                moreOrigin = route
            }
            moreOpen = !moreOpen
            return
        }
        moreOpen = false
        portfolioTransfer = null
        requestReturn = null
        swapReturn = Route.Overview
        if (route == Route.Send && section != Route.Send) {
            prefilledZcashSend = null
            renewedZec = null
        }
        when (section) {
            Route.Portfolio -> openPortfolio()
            Route.Earn -> openEarn()
            Route.Cards -> openCards()
            Route.TrackedRequests -> openTrackedRequests()
            else -> route = section
        }
    }

    fun refreshPrices() {
        retryMarket = true
        portfolioRetry++
    }

    fun openPortfolioTransfer(destination: Route) {
        portfolioTransfer = destination
        route = destination
    }

    fun openReceive() {
        receiveReturn = route
        receiveAsset = ReceiveAsset.Zec
        receivePublicZec = false
        route = Route.Receive
    }

    fun openRecoveryCheck() {
        recoveryCheckReturn = route
        wallet.clearRecoveryCheck()
        route = Route.RecoveryCheck
    }

    fun openSecurity() {
        securityReturn = route
        route = Route.Security
    }

    fun openSettings() {
        settingsReturn = route
        route = Route.Settings
    }

    fun openHelp() {
        helpReturn = route
        route = Route.Help
    }

    fun openNetworkPrivacy() {
        networkPrivacyReturn = route
        route = Route.TorNetwork
    }

    fun openProtection() {
        protectionWalletReturn = route
        route = Route.Protection
    }

    fun openWalletPlan() {
        planReturn = route
        route = Route.WalletPlan
    }

    fun openAddressBook() {
        recipientsReturn = route
        route = Route.Recipients
    }

    fun openMoreDestination(destination: MoreDestination) {
        moreOpen = false
        if (route == Route.TrackedRequests && destination == MoreDestination.Requests) return
        if (route == Route.Cards && destination == MoreDestination.Cards) return
        if (route == Route.Flexa && destination == MoreDestination.Flexa) return
        if (route == Route.GiftCards && destination == MoreDestination.GiftCards) return
        if (destination !in setOf(MoreDestination.Wallets, MoreDestination.Approvals, MoreDestination.History, MoreDestination.Send)) route = Route.More
        when (destination) {
            MoreDestination.Approvals -> selectSection(Route.Approvals)
            MoreDestination.History -> selectSection(Route.Activity)
            MoreDestination.Send -> selectSection(Route.Send)
            MoreDestination.Portfolio -> openPortfolio()
            MoreDestination.Earn -> openEarn()
            MoreDestination.Cards -> openCards()
            MoreDestination.Flexa -> openFlexa()
            MoreDestination.GiftCards -> openGiftCards()
            MoreDestination.Swap -> {
                selectSection(Route.Swap)
                swapReturn = Route.More
            }
            MoreDestination.Requests -> openTrackedRequests()
            MoreDestination.Settings -> openSettings()
            MoreDestination.Security -> openSecurity()
            MoreDestination.Recovery -> {
                recoveryReturn = Route.More
                route = Route.Recovery
            }
            MoreDestination.Protection -> openProtection()
            MoreDestination.Recipients -> openAddressBook()
            MoreDestination.Messages -> route = Route.Contacts
            MoreDestination.Business -> openBusiness()
            MoreDestination.Plans -> openWalletPlan()
            MoreDestination.Enterprise -> {
                enterpriseReturn = Route.More
                route = Route.Enterprise
            }
            MoreDestination.Wallets -> wallet.showWallets()
        }
    }

    fun openRestore() {
        restoreReturn = route
        route = Route.Restore
    }

    val hasSendDetails = !zcashSend.empty
    fun openRequestSend() {
        if (route != Route.Send) {
            requestReturn = route
            portfolioTransfer = null
        }
        moreOpen = false
        route = Route.Send
    }

    fun fillRequest(request: ZcashPaymentRequest.Ready) {
        if (page.busy || request.reviewBlocker(page) != null) return
        sendSolana = false
        sendPublicZec = false
        prefilledZcashSend = ZcashSendFields(request.recipients.map(ZcashRequestRecipient::form))
        renewedZec = null
        openRequestSend()
    }

    fun proposeZecAgain(payment: PaymentState) {
        if (page.busy || !payment.canProposeAgain) return
        val review = payment.review
        val renewal = ZecRenewal(review, payment.renewalMode ?: return)
        if (review.replacementId != null) {
            renewingReplacement = true
            wallet.prepareReplacementPayment(renewal)
            return
        }
        sendSolana = false
        sendPublicZec = false
        prefilledZcashSend = ZcashSendFields(
            review.recipients.map { RecipientForm(it.to, formatZec(it.amount).removeSuffix(" ZEC"), it.memo, it.name) },
            payment.walletNote.orEmpty(), review.standardFee in 1 until review.fee,
        )
        renewedZec = renewal
        openRequestSend()
    }

    fun fillPrivateSolanaRequest(input: PrivateSolanaPaymentInput) {
        if (page.busy || solanaTransferMode?.isPrivate != true) return
        sendSolana = true
        sendFromPublicSolana = false
        privateSolanaFields = privateSolanaFields.copy(asset = input.asset).edit(input)
        openRequestSend()
    }

    fun reviewChatRequest(request: ZcashPaymentRequest.Ready) {
        if (hasSendDetails) chatRequest = request else fillRequest(request)
    }

    fun showTrackedRequest(request: TrackedZcashRequest) {
        moreOpen = false
        trackedIncoming = request
        openTrackedRequests()
    }

    val importPaymentRequest: @Composable () -> Unit = {
        ImportPaymentRequest(page, hasSendDetails, ::fillRequest, privateSolanaFields, ::fillPrivateSolanaRequest,
            openLink = if (paired) null else ::showTrackedRequest,
            acceptsPrivateSolana = solanaTransferMode?.isPrivate == true)
    }

    val canGoBack = !locked && route !in listOf(Route.Welcome, Route.Overview)
    val showReceiveSheet = route == Route.Receive && !locked && !page.loading && (walletOpen || paired) &&
        receiveReturn in setOf(Route.Overview, Route.Activity)
    val showPaymentSheet = route == Route.Payment && !locked && !page.loading && (walletOpen || paired) &&
        paymentReturn != Route.Payment
    val solanaDetailOrigin = when (route) {
        Route.SolanaApproval -> if (solanaApprovalReturn == Route.SolanaActivity) solanaActivityReturn else solanaApprovalReturn
        Route.SolanaActivity -> solanaActivityReturn
        Route.PrivateSolanaApproval -> privateSolanaApprovalReturn
        Route.PrivateSolanaExecution -> privateExecutionReturn
        else -> null
    }
    val showSolanaSheet = !locked && !page.loading && (walletOpen || paired) &&
        solanaDetailOrigin != null && solanaDetailOrigin != route
    val embeddedSolanaApproval = route == Route.PublicSolana && page.solanaReview != null &&
        page.solanaDraft == null && page.publicSolana?.identity != null && !locked
    BackHandler(enabled = canGoBack && !showReceiveSheet && !showPaymentSheet &&
        !showSolanaSheet && !embeddedSolanaApproval) { goBack() }
    val visibleRoute = when {
        showReceiveSheet -> receiveReturn
        showPaymentSheet -> paymentReturn
        showSolanaSheet -> checkNotNull(solanaDetailOrigin)
        else -> route
    }
    val reviewingSend = visibleRoute == Route.Draft && zecDraftReturn == Route.Send
    val showingTrackedRequests = visibleRoute == Route.TrackedRequests && !zcashOnly
    val navigationRoute = if (reviewingSend || showingTrackedRequests) Route.Send else visibleRoute
    val showNavigation = !locked && ((walletOpen && (navigationRoute in sections || navigationRoute in portfolioRoutes ||
        navigationRoute in extraNavRoutes && !zcashOnly)) ||
        (paired && visibleRoute in sections))
    val approvalsWaiting = if (showNavigation && !paired) page.overviewReviewQueue().count else 0
    var pairedMenuOpen by remember(visibleRoute, page.walletGroup, paired, locked) { mutableStateOf(false) }
    val recoveryContents: @Composable () -> Unit = {
        if (route == Route.RecoveryCheck) CheckRecoveryScreen(page, wallet::checkSavedRecovery, wallet::clearRecoveryCheck)
        else RecoveryScreen(page, wallet::prepareRecovery, wallet::clearRecovery,
            onSaved = wallet::recordRecoverySaved, openCheck = ::openRecoveryCheck)
    }
    val setupFinishContents: @Composable () -> Unit = {
        if (setupIdentity != null) when (route) {
            Route.Recovery, Route.RecoveryCheck -> recoveryContents()
            Route.SetupArtwork -> WalletIdentityReveal(page, setupIdentity, wallet::showWallets, wallet::finishWalletSetup)
            else -> WalletSetupBackups(page, WalletSetupFinishActions(
                save = {
                    recoveryReturn = Route.Overview
                    route = Route.Recovery
                },
                check = ::openRecoveryCheck,
                later = wallet::showWallets,
                showArtwork = { route = Route.SetupArtwork },
            ))
        }
    }
    val receiveContents: @Composable () -> Unit = {
        WalletReceive(page, ReceiveSelection(receiveAsset, receivePublicZec), {
            receiveAsset = it.asset
            receivePublicZec = it.publicZec
        }, ::openPublicSolana, wallet::readPublicZecBalance, wallet::prepareZecMove,
            { openPublicZec(PublicZecKind.Move) }, openPrivateSolana = ::openPrivateSolana, checkPrivatePrograms = if (paired) wallet::checkPairedSolanaPrograms else wallet::checkPrivateSolanaPrograms,
            openTrackedRequests = if (paired) null else ::openTrackedRequests, titleVisible = !showReceiveSheet,
            openPrivateDeposit = ::openPrivateSolanaDeposit, mode = solanaTransferMode)
    }
    val sendContents: @Composable () -> Unit = {
        if (paired && page.walletSigningSeat != 1) {
            ScreenTitle("Send")
            QuietText("Device 1 requests payments. Review its payment requests in Approvals.")
            WalletAction("View approvals", action = { route = Route.Approvals })
        } else WalletSend(page, sendSolana, { sendSolana = it },
            privateAsset = privateSolanaFields.asset, pickPrivateAsset = { asset ->
                privateSolanaFields = privateSolanaFields.copy(asset = asset)
                solanaFields = solanaFields.copy(asset = if (asset == "SOL") SolanaPaymentKind.Sol else SolanaPaymentKind.Usdc)
            }, mode = solanaTransferMode, importRequest = importPaymentRequest,
            openTrackedRequests = if (walletOpen && !zcashOnly) ::openTrackedRequests else null, zcash = {
                val verifiedPublicZec = !paired && page.publicZec?.identity != null
                if (verifiedPublicZec) {
                    ComposerChoices("Pay from", listOf("Private", "Public"),
                        if (sendPublicZec) 1 else 0, !page.busy) { sendPublicZec = it == 1 }
                }
                if (verifiedPublicZec && sendPublicZec) {
                    PublicZecSendForm(page, publicZecForm, { publicZecForm = it },
                        wallet::readPublicZecBalance, { wallet.preparePublicZecSend(publicZecForm) },
                        { openPublicZec(PublicZecKind.Send) })
                } else if (page.replacement != null) {
                    StatusText("This wallet is moving to a replacement. Review the ZEC move from Home.")
                    WalletAction("Go to Home", enabled = !page.busy) { selectSection(Route.Overview) }
                } else {
                    ZcashSendForm(page, rows, { next -> editZcashSend { it.copy(rows = next) } }, ::openAddressBook,
                        walletNote = zcashSend.note, editWalletNote = { note -> editZcashSend { it.copy(note = note) } },
                        openPlans = if (paired || torWallet) null else ::openWalletPlan,
                        recheckPlan = { proAccessRetry++ }, priority = zcashSend.priority,
                        changePriority = { priority -> editZcashSend { it.copy(priority = priority) } },
                        renewalMode = renewedZec?.mode,
                        discardSavedDraft = if (prefilledZcashSend == null && page.walletGroup != null) {
                            { editZcashSend { ZcashSendFields() } }
                        } else null,
                        lookupNames = if (!paired && !torWallet && page.rules.network == WalletNetwork.Testnet) {
                            { aliases, retry -> wallet.previewZcashNames(page.walletGroup, aliases, retry) }
                        } else null,
                        openEarlierPayment = { id -> if (id == null) selectSection(Route.Approvals) else openPayment(id) }) { displayedNames ->
                        wallet.checkPayment(rows, zcashSend.note, zcashSend.priority, renewedZec, displayedNames,
                            clearSavedSend = prefilledZcashSend == null)
                    }
                }
            }) {
            val private = solanaTransferMode?.isPrivate == true
            val shared = private && !paired && page.privateSolana?.privateIdentity?.mode == solanaTransferMode &&
                page.publicSolana?.identity != null
            if (shared) ComposerChoices("Pay from", listOf("Private", "Public"), if (sendFromPublicSolana) 1 else 0,
                !page.busy) { sendFromPublicSolana = it == 1 }
            if (private && !(shared && sendFromPublicSolana)) {
                PrivateSolanaSend(page, checkNotNull(solanaTransferMode), privateSolanaFields.current,
                    { privateSolanaFields = privateSolanaFields.edit(it) }, ::preparePrivateSolana,
                    wallet::checkPrivateSolanaRequest, ::openPrivateSolana) { route = Route.Approvals }
            } else {
                PublicSolanaSend(page, solanaFields, { solanaFields = it }, wallet::prepareSolanaPayment,
                    ::openPublicSolana, chooseAsset = !private)
            }
        }
    }
    val addressBookContents: @Composable () -> Unit = {
        val canSend = (!paired || page.walletSigningSeat == 1) && (rows.size < 8 || rows.any { it.address.isBlank() })
        AddressBook(page, torWallet, wallet::saveRecipient, wallet::removeRecipient, wallet::pinRecipient,
            use = if (canSend) { recipient ->
                val slot = rows.indexOfFirst { it.address.isBlank() }
                val address = recipient.address
                val next = if (slot < 0) rows + RecipientForm(address = address)
                else rows.mapIndexed { index, row -> if (index == slot) row.copy(address = address, name = null) else row }
                editZcashSend { it.copy(rows = next) }
                sendSolana = false
                sendPublicZec = false
                route = Route.Send
            } else null)
    }
    val setupRuleContents: @Composable (Boolean) -> Unit = { business ->
        ChooseRule(form.rules, shared, { form = form.copy(rules = it) }, minimumApprovals = if (business) 2 else 1) {
            route = if (business) Route.BusinessWalletDetails else Route.Create
        }
    }
    val walletPlanSetup: @Composable (Route) -> Unit = { current ->
        when (current) {
            Route.CreatePlan -> ChooseWalletSetupPlan(page.setupOffer, page.busy, form.addPro,
                form.password, { form = form.copy(password = it) },
                { form = form.copy(addPro = it) }, { wallet.loadWalletSetupOffer(form) }, { route = Route.Rule }) {
                if (page.websiteWalletSetup != null) {
                    wallet.cancelWebsiteWalletSetup()
                    form = wallet.initialForm
                }
                enterpriseReturn = Route.CreatePlan
                route = Route.Enterprise
            }
            Route.CreateReview -> CreateReview(form, page.busy, page.protection, mainnetTor = mainnetTor,
                setupOffer = if (torWallet) null else page.setupOffer, websiteOrigin = page.websiteWalletSetup?.origin) {
                wallet.start(form.copy(invite = ""), page.setupOffer)
            }
            Route.IndividualCheckout -> page.individualCheckout?.let {
                IndividualWalletCheckoutScreen(it, page.busy, wallet::retryIndividualWallet, wallet::checkIndividualWalletReceipt,
                    wallet::continueIndividualWallet)
            }
            else -> Unit
        }
    }
    val privateSolanaContents: @Composable (Route) -> Unit = { screen ->
        when (screen) {
            Route.PrivateSolana -> {
                val add = ::openPrivateSolanaDeposit
                val receipt: (String) -> Unit = {
                    paymentId = it
                    depositReceiptReturn = Route.PrivateSolana
                    route = Route.PrivateSolanaDepositReceipt
                }
                if (paired) PairedSolanaScreen(page, wallet, add, receipt, ::openActivity) { route = Route.Approvals }
                else PrivateSolanaScreen(page, wallet, recovery = {
                    recoveryReturn = Route.PrivateSolana
                    route = Route.Recovery
                }, deposit = add, showDeposit = receipt, openHistory = ::openActivity, approvals = { route = Route.Approvals })
            }
            Route.PrivateSolanaDeposit -> page.privateSolana?.privateIdentity?.let {
                PrivateSolanaDepositScreen(page, it, solanaDepositAmount, { amount ->
                    solanaDepositAmount = amount
                }, { wallet.preparePrivateSolanaDeposit(solanaDepositAmount) },
                    wallet::submitPrivateSolanaDeposit)
            } ?: StatusText("Wait for the devices to verify the private Solana address.")
            Route.PrivateSolanaDepositReceipt -> page.privateSolanaDeposits
                .firstOrNull { it.txId == paymentId }?.let {
                    PrivateSolanaDepositDetail(it, page.busy,
                        { wallet.checkPrivateSolanaDeposit(it.txId) },
                        { wallet.checkPrivateSolanaDeposit(it.txId, retry = true) },
                        retryEnabled = !paired || page.privateSolanaPrograms == SolanaProgramStatus.Verified,
                        walletUsesTor = zcashOnly)
                } ?: StatusText("The SOL deposit is unavailable.")
            else -> Unit
        }
    }
    val paymentContents: @Composable () -> Unit = {
        key(page.walletGroup, paymentId) {
            val payment = page.payments.firstOrNull { it.review.id == paymentId }
            if (payment != null) {
                val swap = page.zecSwapReview?.takeIf { it.payment == payment.review }?.terms
                ReviewPayment(payment, page, wallet::approve, wallet::submit, wallet::cancelPayment,
                    buildProof = wallet::buildZecProof,
                    swapTerms = swap, checkSwap = { wallet.checkZecSwapPayment(payment.review) },
                    moveWallet = page.walletName.takeIf { page.isZecWalletMove(payment.review) },
                    unreadMessages = page.activeWalletUnread.payments[payment.review.id] ?: 0,
                    discussion = if (zcashOnly) null else {
                        {
                            route = Route.Discussion
                            wallet.openConversation("pay:${payment.review.id}")
                        }
                    }, dismiss = if (showPaymentSheet) ::goBack else null, trailing = wide,
                    compareReplacementAddress = { wallet.compareReplacementAddress(payment.review, it) },
                    checkSubmission = { wallet.checkZecSubmission(payment.review) },
                    releaseSendHold = { wallet.releaseZecSendHold(payment.review, it) },
                    resendSubmission = { wallet.resendZecSubmission(payment.review) }, walletUsesTor = zcashOnly,
                    proposeAgain = { proposeZecAgain(payment) },
                    loadRawReceipt = { wallet.readRawZecReceipt(payment.review) },
                    openActivity = { selectSection(Route.Activity) })
            } else if (showPaymentSheet) {
                WalletModalSheet("Payment details", "Close payment details", page.busy, ::goBack) {
                    page.error?.let { ErrorMessage(it) }
                    StatusText("Waiting for the payment to sync.")
                }
            } else StatusText("Waiting for the payment to sync.")
        }
    }
    val solanaContents: @Composable (Route) -> Unit = { destination ->
        val modal = if (showSolanaSheet) SolanaReviewModal(::goBack, wide) else null
        val network = SolanaSetupMode.privateMode(page.rules.network).networkLabel
        when (destination) {
            Route.PrivateSolanaApproval -> key(page.walletGroup, privateSolanaApprovalId) {
                val checked = page.privateSolanaReview?.takeIf { it.id == privateSolanaApprovalId }
                val row = page.privateSolanaPayments.firstOrNull { it.id == privateSolanaApprovalId }
                val showRecord = row?.state?.historyOnly == true ||
                    checked == null && page.error != null && row?.canCheckSettlement == true
                if (showRecord) {
                    PrivateSolanaPaymentRecord(page, privateSolanaApprovalId, modal, wallet::refreshActivity,
                        wallet::checkPrivateSolanaExecution)
                } else if (checked != null) {
                    PrivateSolanaApproval(page, checked, ::goBack,
                        retry = { wallet.retryPrivateSolanaExecution(checked.id) },
                        check = { wallet.checkPrivateSolanaExecution(checked.id) }, modal = modal) {
                        wallet.approvePrivatePayment(checked)
                    }
                } else SolanaReviewWaiting(page, network, modal, "Checking the private Solana payment…")
            }
            Route.SolanaApproval -> key(page.walletGroup, solanaApprovalId) {
                val checked = page.solanaReview?.takeIf { it.proposal.id == solanaApprovalId }
                if (checked != null) {
                    SolanaApproval(page, checked, ::goBack, wallet::approveSolanaPayment, modal)
                } else SolanaReviewWaiting(page, network, modal, "Checking the Solana payment…")
            }
            Route.PrivateSolanaExecution -> key(page.walletGroup, paymentId) {
                PrivateSolanaPaymentRecord(page, paymentId, modal, wallet::refreshActivity,
                    wallet::checkPrivateSolanaExecution)
            }
            Route.SolanaActivity -> key(page.walletGroup, paymentId) {
                val payment = page.solanaPayments.firstOrNull { it.id == paymentId }
                if (payment != null) {
                    SolanaActivityDetail(payment, page, { openSolanaApproval(payment.id) },
                        { wallet.checkSolanaPaymentStatus(payment.id) }, { wallet.retrySolanaSubmission(payment.id) }, modal)
                } else SolanaReviewWaiting(page, network, modal, "Waiting to read this Solana payment.")
            }
            else -> Unit
        }
    }

    val seeker = LocalSeeker.current
    val seekerPage = seeker?.state?.collectAsStateWithLifecycle()?.value?.page
    if (seeker != null && seekerPage != null) {
        SeekerFrame(seekerPage, page, seeker)
        return
    }

    WalletOpeningHost(page, overview = route == Route.Overview && walletOpen,
        inFlow = route == Route.Welcome || route == Route.Overview, blocked = locked || paired || torWallet ||
            page.error != null || page.connectionError != null || incoming != null || sharedPayment != null) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            val compactNavigation = maxWidth < 360.dp
            val pairedMenuWidth = minOf(maxWidth - 24.dp, 456.dp)
            Row(Modifier.fillMaxSize()) {
                if (wide && showNavigation && !paired) WalletNavigation(
                    if (showingTrackedRequests) Route.TrackedRequests else navigationRoute, rail = true, compact = false,
                    page.unreadMessageCount, ::selectSection, zcashOnly = zcashOnly, approvalsWaiting = approvalsWaiting,
                    enabled = !showingTrackedRequests || !page.busy)
                Column(Modifier.weight(1f)) {
                    val switchWallet = if (walletOpen && !locked && !torWallet && !paired) WalletSwitchActions(
                        wallet::openSaved, wallet::reorderSavedWallets, wallet::showWallets) else null
                    val showBack = !locked && visibleRoute !in listOf(Route.Welcome, Route.Overview) &&
                        (!showNavigation || !wide && visibleRoute == Route.Portfolio ||
                            visibleRoute == Route.Send && requestReturn != null || reviewingSend || showingTrackedRequests)
                    if (paired && !locked) PairedWalletBar(page, visibleRoute, pairedMenuWidth, showBack, ::goBack,
                        ::selectSection, wallet::showWallets, pairedMenuOpen, { pairedMenuOpen = it })
                    else if (mobileMore && navigationRoute in hubHeaderRoutes) {
                        StandardWalletBar(
                            page, showBack, ::goBack, wallet::showWallets, switchWallet,
                            hubBadge = approvalsWaiting + page.unreadMessageCount,
                            openHub = {
                                keyboard?.hide()
                                moreOrigin = route
                                moreOpen = true
                            },
                        )
                    }
                    else TopBar(page, visibleRoute, showBack, ::goBack,
                        { route = Route.Menu }, wallet::showWallets,
                        canConfigure = !locked && !page.started && route == Route.Welcome, torMode = wallet.torMode,
                        switchWallet = switchWallet)
                    if (visibleRoute == Route.Activity && !locked) {
                        ActivityExportStatus(activityExport, wallet.activityCsvExport::dismissStatus)
                    }
                    val pullScope = rememberCoroutineScope()
                    val pullView = androidx.compose.ui.platform.LocalView.current
                    var pullRefreshing by remember { mutableStateOf(false) }
                    val canPullRefresh = walletOpen && !locked && visibleRoute in refreshableRoutes
                    val triggerPullRefresh: () -> Unit = {
                        if (!pullRefreshing) {
                            pullRefreshing = true
                            app.zigs.android.seeker.SeekerHaptics.frameTick(pullView)
                            refreshPrices()
                            wallet.readPublicZecBalance()
                            if (!torWallet) wallet.readPublicSolanaBalance()
                            pullScope.launch {
                                delay(650)
                                pullRefreshing = false
                            }
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        AnimatedContent(
                            targetState = page.walletGroup to visibleRoute,
                            transitionSpec = { routeTransition(initialState.second, targetState.second) },
                            label = "wallet-route-transition",
                            modifier = Modifier.fillMaxSize(),
                        ) { (_, animatedRoute) ->
                            val scroll = rememberScrollState()
                            LaunchedEffect(trackedIncoming?.id) {
                                if (animatedRoute == Route.TrackedRequests) scroll.scrollTo(0)
                            }
                            LaunchedEffect(page.business?.snapshot?.id, page.business?.section, page.business?.walletId) {
                                if (route == Route.Business) scroll.scrollTo(0)
                            }
                            LaunchedEffect(page.networkMessageContact) {
                                if (animatedRoute == Route.NetworkMessages) scroll.scrollTo(0)
                            }
                            LaunchedEffect(page.walletPro?.invoice?.terms?.id) {
                                if (animatedRoute == Route.WalletPlan) scroll.scrollTo(0)
                            }
                            val routeColumn: @Composable () -> Unit = {
                            Column(
                                Modifier.widthIn(max = if (wide && (animatedRoute in setOf(Route.Welcome, Route.TrackedRequests,
                                        Route.Security, Route.Activity, Route.Approvals, Route.Settings, Route.Help, Route.GuideLesson,
                                        Route.NetworkMessages, Route.TorNetwork, Route.WalletPlan, Route.Recipients) ||
                                        animatedRoute in portfolioRoutes ||
                                        mainnetTor && animatedRoute == Route.Overview && page.privateSolana?.privateIdentity != null))
                                    920.dp else 560.dp)
                                    .fillMaxWidth().verticalScroll(scroll).padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(20.dp),
                            ) {
                                if (paired && !locked && !page.loading && visibleRoute in sections) PairedWalletContext(page)
                                val error = page.error ?: when (animatedRoute) {
                                    Route.ContactCreate, Route.ContactJoin -> page.directError
                                    Route.Contacts, Route.DirectChat, Route.NetworkMessages -> null
                                    else -> page.connectionError
                                }
                                if (error != null) ErrorMessage(error)
                                if (visibleRoute == Route.Overview || page.started && !walletOpen) {
                                    page.planConfirmationError?.let { StatusText(it) }
                                }
                                when {
                                    page.loading -> StatusText("Opening the wallet…")
                                    locked -> UnlockDevice(page.busy) { authenticate(true) }
                                    page.fileSetup != null && !paired && route !in setOf(Route.Recovery, Route.RecoveryCheck) ->
                                        FileSetupScreen(page,
                                        wallet::importFileSetup, wallet::exportFileSetup, wallet::confirm, {
                                            recoveryReturn = Route.Overview
                                            route = Route.Recovery
                                        }, wallet::showWallets, wallet::transferFileSetup, wallet::cancelFileSetupTransfer,
                                            wallet::openPairedZcash)
                                    mainnetTor && page.started && route in setOf(Route.Recovery, Route.RecoveryCheck) ->
                                        recoveryContents()
                                    mainnetTor && page.started ->
                                        MainnetTorSetupScreen(page, wallet::confirm, wallet::enableMainnetTorSolana, {
                                            recoveryReturn = Route.Overview
                                            route = Route.Recovery
                                        }, wallet::showWallets)
                                    setupIdentity != null -> setupFinishContents()
                                    page.started && !walletOpen && page.fileSetup == null -> SetupScreen(page, wallet::confirm)
                                    paired && route !in pairedRoutes -> WalletAction("Back to wallet") { route = Route.Overview }
                                    else -> when (animatedRoute) {
                                        Route.Welcome -> {
                                            val create = {
                                                if (page.setupProtectionReady) route = Route.Ownership
                                                else chooseProtection(Route.Ownership)
                                            }
                                            if (torWallet) TorWalletWelcome(page.wallets, wallet::openSaved,
                                                create, { route = Route.Join }, ::openRestore, checkNotNull(wallet.torMode))
                                            else Welcome(wide, page.wallets, wallet::openSaved, create,
                                                { route = Route.Join }, ::openRestore, ::openHelp) {
                                                form = wallet.initialForm
                                                fileSetupJoin = false
                                                route = Route.FileSetupStart
                                            }
                                            openTorWallet?.let { WalletAction("Open Tor wallet", primary = false, action = it) }
                                            leaveTorWallet?.let {
                                                WalletAction("Return to standard wallet", primary = false, action = it)
                                            }
                                            if (!torWallet) {
                                                WalletAction("Business", primary = false, action = ::openBusiness)
                                            }
                                        }
                                        Route.SetupArtwork -> Unit
                                        Route.Menu -> {
                                            ScreenTitle("Menu")
                                            WalletAction("Settings", primary = false, icon = R.drawable.zigs_settings, action = ::openSettings)
                                            if (!torWallet) {
                                                WalletAction("Messages", primary = false) { route = Route.Contacts }
                                                if (page.unreadMessageCount > 0) QuietText(unreadMessagesLabel(page.unreadMessageCount))
                                            }
                                            WalletAction("Payment requests", primary = false, action = ::openTrackedRequests)
                                            WalletAction("Device protection", primary = false, action = ::openProtection)
                                            WalletAction("Connection settings", primary = false, action = ::openConnection)
                                            WalletAction("Help & support", primary = false, action = ::openHelp)
                                        }
                                        Route.ProtectDuringSetup -> ProtectDevice(page.busy,
                                            protect = { authenticate(false) }, skip = {
                                                wallet.skipSetupProtection()
                                                route = protectionNext
                                            })
                                        Route.Ownership -> WalletOwnership { pick ->
                                            shared = pick
                                            if (pick && form.rules.devices == 1) {
                                                form = form.copy(rules = form.rules.copy(devices = 2, approvals = 2))
                                            }
                                            route = if (torWallet) Route.Rule else Route.CreatePlan
                                        }
                                        Route.CreatePlan, Route.CreateReview, Route.IndividualCheckout -> walletPlanSetup(visibleRoute)
                                        Route.Rule -> setupRuleContents(false)
                                        Route.Create -> CreateFields(form, page.busy, { form = it }, fixedNetwork = torWallet,
                                            websiteOrigin = page.websiteWalletSetup?.origin) {
                                            route = Route.CreateReview
                                        }
                                        Route.Join -> JoinFields(form, page.busy, { form = it }) {
                                            if (!torWallet && form.invite.contains("!file1.")) {
                                                fileSetupJoin = true
                                                route = Route.FileSetupStart
                                            } else if (!torWallet && form.invite.contains("#business-invite/")) {
                                                businessInvitation = form.invite
                                                form = form.copy(invite = "")
                                                openBusiness()
                                            } else wallet.reviewInvitation(form)
                                        }
                                        Route.FileSetupStart -> FileSetupStart(form, fileSetupJoin, page.busy,
                                            { form = it }, { fileSetupJoin = it }) {
                                            if (!page.setupProtectionReady) chooseProtection(Route.FileSetupStart)
                                            else wallet.startFileSetup(form.walletName, form.signerName,
                                                form.invite.takeIf { fileSetupJoin })
                                        }
                                        Route.InviteReview -> InviteReview(page.invitation, page.busy, page.setupProtectionReady) {
                                            if (page.setupProtectionReady) wallet.start(form)
                                            else chooseProtection(Route.InviteReview)
                                        }
                                        Route.Help -> WalletHelp(WalletHelpActions({
                                            lesson = it
                                            route = Route.GuideLesson
                                        }, { route = Route.Diagnostics }, if (walletOpen) ::openSecurity else null,
                                            if (!page.started) ::openConnection else null, ::openNetworkPrivacy))
                                        Route.GuideLesson -> WalletGuideLesson(lesson)
                                        Route.Diagnostics -> WalletDiagnosticsScreen(page)
                                        Route.TorNetwork -> if (torWallet) {
                                            TorWalletRouteDetails(checkNotNull(wallet.torMode), wallet.initialForm.relayUrl, reconnectTorWallet, leaveTorWallet)
                                        } else TorNetworkScreen(page.rules.network, openTorWallet, page.torShortcutAccess,
                                            if (walletOpen) ::openWalletPlan else null, { proAccessRetry++ })
                                        Route.Restore -> RestoreScreen(page, form, wallet::restoreRecovery)
                                        Route.Connection -> if (torWallet) {
                                            TorWalletRouteDetails(checkNotNull(wallet.torMode), wallet.initialForm.relayUrl, reconnectTorWallet, leaveTorWallet)
                                        } else ConnectionFields(form, { form = it }) {
                                            route = connectionReturn
                                        }
                                        Route.Overview -> if (paired) {
                                            PairedWalletExchange(page, wallet)
                                            PairedWalletOverview(page, PairedOverviewActions(
                                                receive = ::openReceive,
                                                send = { selectSection(Route.Send) },
                                                zcashPayment = ::openPayment,
                                                solanaPayment = ::openPrivateSolanaApproval,
                                                privateSolana = {
                                                    privateSolanaReturn = Route.Overview
                                                    route = Route.PrivateSolana
                                                },
                                                approvals = { selectSection(Route.Approvals) },
                                                showActivity = { selectSection(Route.Activity) },
                                                activity = ::openActivity,
                                                manageDevices = {
                                                    recoveryReturn = Route.Overview
                                                    route = Route.Recovery
                                                },
                                            ))
                                        } else Overview(page, ::openReceive,
                                            { selectSection(Route.Send) }, ::openPayment, ::openPublicSolana, ::openPrivateSolana,
                                            ::openPrivateSolanaApproval, swap = if (torWallet) null else { { selectSection(Route.Swap) } },
                                            moveSolana = { direction, amount ->
                                                overviewSolanaMove = direction
                                                when (direction) {
                                                    BalanceMoveDirection.ToPrivate -> wallet.prepareSolanaShield(amount)
                                                    BalanceMoveDirection.ToPublic -> wallet.prepareSolanaMakePublic(amount)
                                                }
                                            }, makeZecPrivate = {
                                                overviewZecMove = BalanceMoveDirection.ToPrivate
                                                wallet.prepareZecMove()
                                            }, refreshPublicBalances = {
                                                wallet.readPublicZecBalance()
                                                if (!torWallet) wallet.readPublicSolanaBalance()
                                            }, makeZecPublic = { amount, address ->
                                                overviewZecMove = BalanceMoveDirection.ToPublic
                                                wallet.prepareZecMakePublic(amount, address)
                                            }, retryPortfolio = if (torWallet) null else ::refreshPrices,
                                            openPortfolio = if (torWallet) null else ::openPortfolio, zcashOnly = torWallet,
                                            replacementActions = ReplacementWalletActions({ wallet.prepareReplacementPayment() }, wallet::openSaved,
                                                { target -> page.walletGroup?.let { wallet.resumeReplacementWallet(it, target) } },
                                                { target, name -> cancelReplacement = target to name }),
                                            details = OverviewDetailsActions({ selectSection(Route.Approvals) },
                                                ::openSolanaApproval, ::openPublicZec, {
                                                    activityFilter = ActivityFilter.All
                                                    selectSection(Route.Activity)
                                                },
                                                ::openActivity, ::openSecurity))
                                        Route.Portfolio -> PortfolioScreen(page, refreshingPortfolio, ::refreshPrices,
                                            ::openEarn, { openPortfolioTransfer(Route.Send) }, { openPortfolioTransfer(Route.Swap) })
                                        Route.Earn -> EarnScreen(page, ::openPortfolio)
                                        Route.Cards -> SpendHubScreen(
                                            page = page,
                                            wallet = wallet,
                                            zcashOnly = zcashOnly,
                                            openProtection = ::openProtection,
                                            fundCards = ::fundCards,
                                            openSwapFromCards = {
                                                swapReturn = Route.Cards
                                                route = Route.Swap
                                            },
                                            onFlexaTransactionRequest = ::handleFlexaRequest,
                                            onFlexaPayViaSend = {
                                                requestReturn = Route.Cards
                                                route = Route.Send
                                            },
                                            onGiftCardPaySolanaUsdc = { address, amount ->
                                                solanaFields = solanaFields.copy(
                                                    asset = SolanaPaymentKind.Usdc,
                                                    usdc = SolanaPaymentInput(SolanaPaymentKind.Usdc, address, amount),
                                                )
                                                sendSolana = true
                                                sendFromPublicSolana = true
                                                requestReturn = Route.Cards
                                                route = Route.Send
                                            },
                                            onGiftCardSettleViaSwap = {
                                                swapReturn = Route.Cards
                                                route = Route.Swap
                                            },
                                        )
                                        Route.Flexa -> FlexaSpendScreen(
                                            page = page,
                                            onTransactionRequest = ::handleFlexaRequest,
                                            onPayViaSend = {
                                                requestReturn = Route.Flexa
                                                route = Route.Send
                                            },
                                        )
                                        Route.GiftCards -> GiftCardsScreen(
                                            page = page,
                                            onPaySolanaUsdc = { address, amount ->
                                                solanaFields = solanaFields.copy(
                                                    asset = SolanaPaymentKind.Usdc,
                                                    usdc = SolanaPaymentInput(SolanaPaymentKind.Usdc, address, amount),
                                                )
                                                sendSolana = true
                                                sendFromPublicSolana = true
                                                requestReturn = Route.GiftCards
                                                route = Route.Send
                                            },
                                            onSettleViaSwap = {
                                                swapReturn = Route.GiftCards
                                                route = Route.Swap
                                            },
                                        )
                                        Route.Swap -> SwapScreen(page.rules.network, scrollToTop = { scroll.scrollTo(0) },
                                            live = LiveSwapActions(page, wallet::openLiveSwap, wallet::showLiveSwap,
                                                wallet::refreshLiveSwap, wallet::prepareZecSwapDeposit, ::openPayment,
                                                wallet::prepareSolSwapDeposit, ::openSolanaActivity,
                                                wallet::preparePrivateSolSwapDeposit, ::openPrivateSolanaApproval),
                                            estimate = wallet::estimateSwap)
                                        Route.Send -> sendContents()
                                        Route.Receive -> receiveContents()
                                        Route.More -> if (paired) {
                                            ScreenTitle("Security", page.walletName)
                                            WalletFact("Network", page.rules.network.label + " · Tor")
                                            WalletFact("Signing device", "Device ${page.walletSigningSeat}")
                                            WalletFact("Approvals", page.rules.summary)
                                            WalletAction("Private Solana", primary = false, enabled = !page.busy) {
                                                privateSolanaReturn = Route.More
                                                route = Route.PrivateSolana
                                            }
                                            WalletAction("Save recovery file", primary = false, enabled = !page.busy) {
                                                recoveryReturn = Route.More
                                                route = Route.Recovery
                                            }
                                            WalletAction("Disconnect Tor", primary = false, enabled = !page.busy,
                                                action = wallet::closePairedZcash)
                                            WalletAction("Back to wallets", primary = false, enabled = !page.busy,
                                                action = wallet::showWallets)
                                        } else {
                                            MoreScreen(page.rules, wallet::showWallets, {
                                                recoveryReturn = Route.More
                                                route = Route.Recovery
                                            }, ::openAddressBook, {
                                                route = Route.Contacts
                                            }, ::openProtection, ::openPortfolio, ::openEarn, ::openSecurity, ::openSettings,
                                                page.unreadMessageCount, zcashOnly = torWallet)
                                            WalletAction("Payment requests", primary = false, action = ::openTrackedRequests)
                                            if (!torWallet) {
                                                WalletAction("Business", primary = false, action = ::openBusiness)
                                                WalletAction("Wallet plan", primary = false, action = ::openWalletPlan)
                                                WalletAction("Cards", primary = false, icon = R.drawable.zigs_cards, action = ::openCards)
                                            }
                                            leaveTorWallet?.let {
                                                WalletAction("Return to standard wallet", primary = false, action = it)
                                            }
                                        }
                                        Route.WalletPlan -> WalletPlanScreen(page, wallet, ::openBusiness, {
                                            enterpriseReturn = Route.WalletPlan
                                            route = Route.Enterprise
                                        }) { route = Route.BusinessConversion }
                                        Route.BusinessConversion -> BusinessConversionScreen(page, wallet, ::openBusiness,
                                            { chooseProtection(Route.BusinessConversion) }, wallet::startBusinessConversion)
                                        Route.Business -> BusinessScreen(page, wallet, businessInvitation,
                                            { businessInvitation = it }, { chooseProtection(Route.Business) },
                                            { if (page.setupProtectionReady) route = Route.BusinessRestore
                                                else chooseProtection(Route.BusinessRestore) },
                                            { route = Route.BusinessBackup }, {
                                                enterpriseReturn = Route.Business
                                                route = Route.Enterprise
                                            },
                                            { if (page.business != null) wallet.refreshBusiness() else wallet.openBusiness(form) },
                                            { scroll.scrollTo(0) }) {
                                            form = form.copy(walletName = "", signerName = "", invite = "", rules = WalletForm().rules)
                                            if (page.setupProtectionReady) route = Route.BusinessWalletOwnership
                                            else chooseProtection(Route.BusinessWalletOwnership)
                                        }
                                        Route.BusinessWalletOwnership -> WalletOwnership { pick ->
                                            shared = pick
                                            if (form.rules.approvals == 1) {
                                                form = form.copy(rules = form.rules.copy(devices = maxOf(2, form.rules.devices), approvals = 2))
                                            }
                                            route = Route.BusinessWalletRule
                                        }
                                        Route.BusinessWalletRule -> setupRuleContents(true)
                                        Route.BusinessWalletDetails -> CreateFields(form, page.busy, { form = it }) {
                                            route = Route.BusinessWalletReview
                                        }
                                        Route.BusinessWalletReview -> {
                                            val scope = page.business?.snapshot
                                            if (scope != null) CreateReview(form, page.busy, page.protection, scope) {
                                                wallet.startBusinessWallet(form)
                                            } else {
                                                StatusText("Business access needs another check before setup can continue.")
                                                WalletAction("Back to Business", primary = false) { route = Route.Business }
                                            }
                                        }
                                        Route.Enterprise -> EnterpriseScreen()
                                        Route.BusinessBackup -> RecoveryScreen(page.copy(recovery = page.businessBackup),
                                            wallet::prepareBusinessBackup, wallet::clearBusinessBackup, business = true)
                                        Route.BusinessRestore -> RestoreScreen(page, form, wallet::restoreBusiness, business = true)
                                        Route.Protection -> if (page.protection == DeviceProtection.Unlocked) {
                                            ScreenTitle("Device protection", "Your screen lock protects signing access on this device.")
                                            WalletAction("Lock Zigs", enabled = !page.busy, action = wallet::lockWallets)
                                        } else {
                                            ProtectDevice(page.busy, protect = { authenticate(false) })
                                        }
                                        Route.Contacts -> {
                                            val walletChat: (() -> Unit)? = if (walletOpen) ({
                                                route = Route.Chats
                                                wallet.openConversation("wallet")
                                            }) else null
                                            ContactList(page, walletChat, wallet::openContact,
                                                { route = Route.ContactCreate }, { route = Route.ContactJoin },
                                                ::openPayment, wallet::openSaved) {
                                                wallet.openNetworkMessages(form)
                                                route = Route.NetworkMessages
                                            }
                                        }
                                        Route.NetworkMessages -> {
                                            ScreenTitle("Messages")
                                            NetworkMessagesScreen(page, wallet, { wallet.openNetworkMessages(form) }, {
                                                wallet.selectNetworkMessageContact(null)
                                                route = Route.Contacts
                                            }, ::reviewChatRequest)
                                        }
                                        Route.ContactCreate -> ContactEntry(false, page.busy, "") { _, name ->
                                            wallet.createContact(name, form)
                                        }
                                        Route.ContactJoin -> ContactEntry(true, page.busy, contactLink) { link, name ->
                                            wallet.joinContact(link, name, form)
                                        }
                                        Route.DirectChat -> page.direct?.let {
                                            ContactConversation(page, it, wallet::sendContactMessage, wallet::leaveContact,
                                                ::reviewChatRequest)
                                        }
                                        Route.Chats -> Conversation(page, "Wallet conversation", wallet::sendMessage,
                                            ::reviewChatRequest, canRequest = true)
                                        Route.Discussion -> Conversation(page, "Payment discussion", wallet::sendMessage,
                                            ::reviewChatRequest)
                                        Route.Recovery, Route.RecoveryCheck -> recoveryContents()
                                        Route.Security -> WalletSecurityScreen(page,
                                            WalletSecurityActions(wallet::loadWalletSecurity, {
                                                recoveryReturn = Route.Security
                                                route = Route.Recovery
                                            }, ::openRecoveryCheck, ::openProtection, { route = Route.Approvals },
                                                wallet::retryBackupReport, wallet::showWallets))
                                        Route.Settings -> WalletSettingsScreen(page, deviceSettings, WalletSettingsActions(
                                            wallet.devicePreferences::setAppearance, wallet.devicePreferences::setConfirmationSound,
                                            { value -> page.walletGroup?.let { wallet.saveWalletDescription(it, value) } },
                                            { choice -> page.walletGroup?.let { wallet.setIncomingMemoScope(it, choice) } },
                                            ::openProtection, ::openSecurity, {
                                                if (page.started) {
                                                    recoveryReturn = Route.Settings
                                                    route = Route.Recovery
                                                } else openRestore()
                                            }, ::openConnection, when {
                                                page.publicSolana?.identity != null -> ::openPublicSolana
                                                page.privateSolana?.privateIdentity != null -> ::openPrivateSolana
                                                else -> null
                                            }, {
                                                if (page.started) wallet.showWallets() else route = Route.Welcome
                                            }, messageNotifications = setMessageNotifications, help = ::openHelp,
                                            networkPrivacy = ::openNetworkPrivacy,
                                            connectedSites = if (walletOpen && !torWallet && !paired) {
                                                { route = Route.ConnectedSites }
                                            } else null, changeDevices = if (walletOpen && !torWallet && !paired) {
                                                ::openReplacementSettings
                                            } else null))
                                        Route.ChangeDevices -> if (replacementOrigin == page.walletGroup && page.started) {
                                            ReplacementWalletForm(page, form, { form = it }) { route = Route.ReplacementReview }
                                        } else StatusText("Open the original wallet to change devices.")
                                        Route.ReplacementReview -> if (replacementOrigin == page.walletGroup && page.started) {
                                            ReplacementWalletReview(page, form) {
                                                replacementOrigin?.let { wallet.createReplacementWallet(it, form) }
                                            }
                                        } else StatusText("Open the original wallet to change devices.")
                                        Route.ConnectedSites ->
                                            WebsiteAccessScreen(page, wallet::reloadWebsiteAccess, wallet::revokeWebsiteAccess)
                                        Route.PublicSolana -> PublicSolanaScreen(page, wallet, newPayment = {
                                            sendSolana = true
                                            sendFromPublicSolana = true
                                            route = Route.Send
                                        }, recovery = {
                                            recoveryReturn = Route.PublicSolana
                                            route = Route.Recovery
                                        }, approvalOnThisScreen = route == Route.PublicSolana, trailing = wide)
                                        Route.PrivateSolana, Route.PrivateSolanaDeposit, Route.PrivateSolanaDepositReceipt ->
                                            privateSolanaContents(visibleRoute)
                                        Route.Recipients -> addressBookContents()
                                        Route.Approvals -> {
                                            ActivityModeToggle(Route.Approvals, approvalsWaiting, ::selectSection)
                                            WalletApprovals(page, ApprovalActions(::openPayment, ::openSolanaApproval,
                                                ::openSolanaActivity, ::openPublicZec, ::openPrivateSolanaApproval,
                                                wallet::refreshActivity) { selectSection(Route.Activity) },
                                                wallet::dismissZecApprovalHandoff)
                                            if (paired) PairedWalletExchange(page, wallet)
                                        }
                                        Route.PrivateSolanaApproval, Route.PrivateSolanaExecution,
                                        Route.SolanaApproval, Route.SolanaActivity -> solanaContents(visibleRoute)
                                        Route.Activity -> {
                                            ActivityModeToggle(Route.Activity, approvalsWaiting, ::selectSection)
                                            WalletActivity(page, activityFilter, activityExport,
                                                WalletActivityActions({ activityFilter = it }, ::openActivity, { selected ->
                                                    page.walletGroup?.let { exportCsv(it, selected) }
                                                }, wallet::refreshActivity, ::openReceive, { route = Route.Approvals },
                                                    ::openPublicSolana, {
                                                        swapReturn = Route.Activity
                                                        route = Route.Swap
                                                    }))
                                        }
                                        Route.ZcashReceipt -> {
                                            val verified = page.received.firstOrNull { it.txid == paymentId }
                                            val pending = page.pendingZcashReceipts().firstOrNull { it.txId == paymentId }
                                            when {
                                                verified != null -> ZcashReceiptDetail(verified, page.rules.network, zcashOnly)
                                                pending != null -> ZcashPendingReceiptDetail(pending, page.rules.network)
                                                else -> StatusText("This Zcash receipt is currently unavailable.")
                                            }
                                        }
                                        Route.PublicZecDraft -> page.publicZecDraft?.let { draft ->
                                            PublicZecDraftScreen(page, draft) {
                                                pendingPublicZecRequest = draft.review.kind
                                                wallet.requestPublicZec(draft)
                                            }
                                        }
                                        Route.PublicZecPayment -> PublicZecPaymentScreen(page, publicZecKind, wallet)
                                        Route.Draft -> page.draft?.let { draft ->
                                            val backToEdit: (() -> Unit)? = if (zecDraftReturn == Route.Send) ::goBack else null
                                            ZecDraftScreen(page, draft, backToEdit) {
                                                pendingRequest = draft.review.id
                                                wallet.requestPayment(draft)
                                            }
                                        }
                                        Route.TrackedRequests -> TrackedRequestsScreen(page, trackedIncoming,
                                            TrackedRequestActions(wallet::loadTrackedRequests, wallet::saveTrackedRequest,
                                                { trackedIncoming = it }, wallet::reviewTrackedRequest, { selected ->
                                                    if (!page.busy && trackedPayerWallet == null) {
                                                        trackedPayerWallet = selected
                                                        wallet.openSaved(selected.id)
                                                    }
                                                },
                                                {
                                                    receiptReturn = Route.TrackedRequests
                                                    paymentId = it
                                                    route = Route.ZcashReceipt
                                                }, wallet::readTrackedRequestMemos),
                                            openingPayer = trackedPayerWallet?.takeUnless { it.id == page.walletGroup }?.name)
                                        Route.TrackedRequestReview -> page.draft?.takeIf { it.trackedRequest != null }?.let {
                                            WalletFact("Payer wallet", page.walletName)
                                            WalletFact("Network", page.rules.network.label)
                                            ZecDraftScreen(page, it) { wallet.requestTrackedPayment(it) }
                                        } ?: StatusText("Reopen the payment request to check its details.")
                                        Route.BusinessZecDraft -> page.draft?.takeIf { page.businessZecDraft != null }?.let { draft ->
                                            PaymentDetails(draft.review, page, status = null, title = "Review Business payout")
                                            WalletAction("Request wallet approvals", enabled = !page.busy) {
                                                wallet.requestBusinessZecItem(draft)
                                            }
                                        } ?: StatusText("Reopen the Business batch to review this payment.")
                                        Route.SolanaDraft -> page.solanaDraft?.let { draft ->
                                            SolanaDraftScreen(page, draft, ::goBack) {
                                                pendingSolanaRequest = true
                                                wallet.confirmSolanaDraft(it)
                                            }
                                        }
                                        Route.PrivateSolanaDraft -> page.privateSolanaDraft?.let { draft ->
                                            PrivateSolanaDraftReview(page, draft, ::goBack) {
                                                if (draft.business == null) wallet.requestPrivateSolanaApprovals(draft)
                                                else wallet.requestBusinessSolanaApprovals(draft)
                                            }
                                        }
                                        Route.Payment -> paymentContents()
                                    }
                                }
                            }
                            }
                            if (canPullRefresh && animatedRoute in refreshableRoutes) {
                                PullToRefreshBox(
                                    isRefreshing = pullRefreshing,
                                    onRefresh = triggerPullRefresh,
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.TopCenter,
                                ) { routeColumn() }
                            } else {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) { routeColumn() }
                            }
                        }
                        if (pairedMenuOpen) Box(Modifier.matchParentSize().background(
                            MaterialTheme.colorScheme.scrim.copy(alpha = .45f)))
                    }
                    if (!wide && showNavigation && !paired) {
                        WalletNavigation(navigationRoute, rail = false, compact = compactNavigation,
                            page.unreadMessageCount, ::selectSection, zcashOnly = zcashOnly,
                            moreExpanded = moreOpen.takeIf { mobileMore }, approvalsWaiting = approvalsWaiting,
                            enabled = !showingTrackedRequests || !page.busy)
                    }
                }
            }
            if (showReceiveSheet) {
                WalletReceiveSheet(page.walletName, page.busy, ::goBack) {
                    page.error?.let { ErrorMessage(it) }
                    receiveContents()
                }
            }
            if (showPaymentSheet) paymentContents()
            if (showSolanaSheet) solanaContents(route)
            if (mobileMore && moreOpen && showNavigation && !showReceiveSheet && !showPaymentSheet && !showSolanaSheet) {
                MobileWalletMore(page.busy, page.unreadMessageCount, wallet.devicePreferences,
                    moreSettingsOpen, { moreSettingsOpen = it },
                    ::openMoreDestination, morePaymentsOpen, { morePaymentsOpen = it }, { moreOpen = false },
                    approvalsWaiting = approvalsWaiting, walletName = page.walletName)
            }
        }
    }

    val hasCheckedDraft = page.draft != null || page.solanaDraft != null ||
        page.privateSolanaDraft != null || page.publicZecDraft != null
    if (sharedPaymentInbox != null && sharedPayment != null && !locked && !page.loading && !page.busy &&
        !hasCheckedDraft && !showReceiveSheet && !showPaymentSheet && !showSolanaSheet && chatRequest == null) {
        val hasOtherDraft = publicZecForm != RecipientForm() ||
            solanaFields != SolanaSendFields(asset = solanaFields.asset) ||
            privateSolanaFields != PrivateSolanaSendFields(asset = privateSolanaFields.asset)
        val payer = if (walletOpen || paired) page else page.copy(address = null)
        SharedPaymentReviewDialog(sharedPayment, payer, privateSolanaFields, hasSendDetails, hasOtherDraft,
            acceptsTracked = !paired && !mainnetTor, acceptsPrivateSolana = solanaTransferMode?.isPrivate == true,
            actions = SharedPaymentActions(
                zcash = { if (sharedPaymentInbox.consume(sharedPayment)) fillRequest(it) },
                solana = { if (sharedPaymentInbox.consume(sharedPayment)) fillPrivateSolanaRequest(it) },
                tracked = { if (sharedPaymentInbox.consume(sharedPayment)) showTrackedRequest(it) },
                chooseWallet = { if (sharedPaymentInbox.link.value === sharedPayment) wallet.openSaved(it) },
                openTorWallet = openTorWallet?.let { open -> { if (sharedPaymentInbox.link.value === sharedPayment) open() } },
                dismiss = { sharedPaymentInbox.consume(sharedPayment) },
            ))
    }

    if (!locked) chatRequest?.let { request ->
        AlertDialog(onDismissRequest = { chatRequest = null }, title = { Text("Open payment request?") },
            text = { Text("This opens a separate payment form. You can return to your saved Send draft later.") },
            confirmButton = {
                TextButton(enabled = !page.busy, onClick = {
                    chatRequest = null
                    fillRequest(request)
                }) { Text("Use request details") }
            },
            dismissButton = { TextButton(onClick = { chatRequest = null }) { Text("Cancel") } })
    }
    if (!locked) cancelReplacement?.let { (id, name) ->
        CancelReplacementDialog(name, { cancelReplacement = null }) {
            cancelReplacement = null
            page.walletGroup?.let { wallet.cancelReplacementWallet(it, id) }
        }
    }
}

@Composable
internal fun ErrorMessage(message: String) {
    val announcement = if (message == zecSendReviewExpiredMessage) {
        Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    } else Modifier
    Text(message, modifier = announcement, color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun TopBar(
    page: WalletPage, route: Route, backVisible: Boolean, back: () -> Unit,
    configure: () -> Unit, showWallets: () -> Unit, canConfigure: Boolean, torMode: TorWalletMode?,
    switchWallet: WalletSwitchActions?,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(color = scheme.surface) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (backVisible) IconButton(onClick = back, enabled = !page.busy) {
                Glyph(R.drawable.zigs_back, "Back")
            }
            if (!page.started && route == Route.Welcome) {
                Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
                    color = androidx.compose.ui.graphics.Color(0xFF111315)) {
                    BrandImage("rail-zebra.png", Modifier.size(40.dp).padding(5.dp),
                        tint = androidx.compose.ui.graphics.Color.White)
                }
            }
            val showWallet = page.started && route !in contactRoutes && route != Route.NetworkMessages && route !in businessRoutes
            val seekerController = LocalSeeker.current
            val seekerPro = seekerController?.state?.collectAsStateWithLifecycle()?.value?.hasPro(page.walletGroup) == true
            if (showWallet && switchWallet != null) {
                WalletSwitchTrigger(page, switchWallet, showWallets, Modifier.weight(1f))
                if (seekerController != null) {
                    Surface(
                        onClick = { seekerController.open() },
                        shape = RoundedCornerShape(999.dp),
                        color = androidx.compose.ui.graphics.Color(0xFF14141E),
                        border = BorderStroke(
                            1.dp,
                            androidx.compose.ui.graphics.Brush.horizontalGradient(
                                listOf(
                                    androidx.compose.ui.graphics.Color(0xAA9945FF),
                                    androidx.compose.ui.graphics.Color(0xAA14F195),
                                ),
                            ),
                        ),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(androidx.compose.ui.graphics.Color(0xFF14F195)),
                            )
                            Text(
                                if (seekerPro) "Seeker Pro" else "Seeker",
                                color = androidx.compose.ui.graphics.Color(0xFFF4F3F0),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            } else {
                if (showWallet) WalletHeaderMark(page)
                Text(if (showWallet) page.walletName else "Zigs", style = MaterialTheme.typography.titleLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (canConfigure) TextButton(onClick = configure, enabled = !page.busy) {
                    Glyph(R.drawable.zigs_menu)
                    Text("Menu", modifier = Modifier.padding(start = 6.dp))
                } else if (showWallet) {
                    TextButton(onClick = showWallets, enabled = !page.busy) {
                        val networkLabel = when (torMode) {
                            TorWalletMode.MainnetSetup -> "Mainnet setup · Tor"
                            TorWalletMode.Testnet -> "Testnet · Tor"
                            null -> if (page.pairedZcash) "Mainnet · Tor" else page.rules.network.label
                        }
                        Text(networkLabel, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
    HorizontalDivider(color = scheme.outlineVariant)
}

@Composable
private fun StandardWalletBar(
    page: WalletPage, showBack: Boolean, back: () -> Unit, showWallets: () -> Unit,
    switchWallet: WalletSwitchActions?, hubBadge: Int = 0, openHub: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val view = androidx.compose.ui.platform.LocalView.current
    val seekerController = LocalSeeker.current
    val seekerPro = seekerController?.state?.collectAsStateWithLifecycle()?.value?.hasPro(page.walletGroup) == true
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (showBack) IconButton(onClick = back, enabled = !page.busy) { Glyph(R.drawable.zigs_back, "Back") }
        WalletSwitchTrigger(page, switchWallet, showWallets, Modifier.weight(1f))
        if (seekerController != null) {
            Surface(
                onClick = {
                    app.zigs.android.seeker.SeekerHaptics.frameTick(view)
                    seekerController.open()
                },
                shape = CircleShape,
                color = androidx.compose.ui.graphics.Color(0xFF14141E),
                border = BorderStroke(
                    1.dp,
                    androidx.compose.ui.graphics.Brush.horizontalGradient(
                        listOf(
                            androidx.compose.ui.graphics.Color(0xAA9945FF),
                            androidx.compose.ui.graphics.Color(0xAA14F195),
                        ),
                    ),
                ),
            ) {
                Row(
                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color(0xFF14F195)))
                    Text(if (seekerPro) "Pro" else "Seeker",
                        color = androidx.compose.ui.graphics.Color(0xFFF4F3F0),
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (openHub != null) {
            Surface(
                onClick = {
                    app.zigs.android.seeker.SeekerHaptics.frameTick(view)
                    openHub()
                },
                enabled = !page.busy,
                shape = CircleShape,
                color = scheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, if (hubBadge > 0) androidx.compose.ui.graphics.Color(0x8814F195) else scheme.outlineVariant),
                modifier = Modifier.size(42.dp).semantics {
                    contentDescription = if (hubBadge > 0) "Vault hub, $hubBadge notifications" else "Vault hub"
                },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    BadgedBox(badge = {
                        if (hubBadge > 0) Badge(containerColor = androidx.compose.ui.graphics.Color(0xFF14F195),
                            contentColor = androidx.compose.ui.graphics.Color(0xFF09090B)) {
                            Text(if (hubBadge <= 9) hubBadge.toString() else "9+")
                        }
                    }) {
                        Glyph(R.drawable.zigs_settings, tint = scheme.onSurface)
                    }
                }
            }
        }
    }
}

@Composable
private fun WalletHeaderMark(page: WalletPage) {
    val identity = page.setupArtIdentity()
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        WalletArtwork(identity, WalletArtworkSize.Mark, Modifier.size(38.dp))
    }
}

@Composable
private fun PairedWalletBar(
    page: WalletPage, route: Route, menuWidth: androidx.compose.ui.unit.Dp, showBack: Boolean,
    back: () -> Unit, select: (Route) -> Unit, showWallets: () -> Unit,
    expanded: Boolean, setExpanded: (Boolean) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val colors = MaterialTheme.colorScheme
    val enabled = !page.busy && page.fileSetupTor == null
    Surface(color = colors.surfaceContainer) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (showBack) IconButton(onClick = back, enabled = enabled) { Glyph(R.drawable.zigs_back, "Back") }
            BrandImage("rail-zebra.png", Modifier.size(32.dp), tint = colors.onSurface)
            Text("Zigs", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
            Box {
                WalletAction("Menu", Modifier, enabled = enabled, primary = false,
                    icon = if (expanded) R.drawable.zigs_close else R.drawable.zigs_menu,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                    keyboard?.hide()
                    setExpanded(true)
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { setExpanded(false) },
                    modifier = Modifier.widthIn(max = menuWidth).fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp), containerColor = colors.surface,
                    border = BorderStroke(1.dp, colors.outlineVariant)) {
                    sections.forEach { section ->
                        val item = when (section) {
                            Route.Overview -> SectionAppearance("Overview", R.drawable.zigs_home)
                            Route.More -> SectionAppearance("Security", R.drawable.zigs_security)
                            else -> appearance(section)
                        }
                        val active = route == section
                        DropdownMenuItem(text = { Text(item.label, style = MaterialTheme.typography.bodyMedium) }, enabled = enabled,
                            leadingIcon = { Glyph(item.icon) }, modifier = Modifier.padding(horizontal = 8.dp)
                                .background(if (active) colors.secondaryContainer else colors.surface,
                                    RoundedCornerShape(8.dp)).semantics { selected = active }, onClick = {
                                setExpanded(false)
                                select(section)
                            })
                    }
                    QuietText("Wallets", Modifier.padding(start = 16.dp, top = 20.dp, bottom = 8.dp))
                    WalletPanel(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                        DropdownMenuItem(text = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(page.walletName, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                QuietText(page.rules.network.label)
                                QuietText(page.rules.summary)
                            }
                        }, leadingIcon = { Glyph(R.drawable.zigs_wallet) }, enabled = enabled, onClick = {
                            setExpanded(false)
                            showWallets()
                        })
                    }
                }
            }
        }
    }
    HorizontalDivider(color = colors.outlineVariant)
}

private data class SectionAppearance(val label: String, val icon: Int)
private fun appearance(route: Route) = when (route) {
    Route.Overview -> SectionAppearance("Home", R.drawable.zigs_home)
    Route.Portfolio -> SectionAppearance("Portfolio", R.drawable.zigs_portfolio)
    Route.Earn -> SectionAppearance("Earn", R.drawable.zigs_earn)
    Route.Swap -> SectionAppearance("Swap", R.drawable.zigs_swap)
    Route.Send -> SectionAppearance("Send", R.drawable.zigs_send)
    Route.TrackedRequests -> SectionAppearance("Payment requests", R.drawable.zigs_wallet)
    Route.Approvals -> SectionAppearance("Approvals", R.drawable.zigs_approvals)
    Route.Activity -> SectionAppearance("Activity", R.drawable.zigs_activity)
    Route.Contacts -> SectionAppearance("Messaging", R.drawable.zigs_people)
    Route.Cards -> SectionAppearance("Spend", R.drawable.zigs_cards)
    Route.Flexa -> SectionAppearance("Flexa", R.drawable.zigs_wallet)
    Route.GiftCards -> SectionAppearance("Gift cards", R.drawable.zigs_cards)
    else -> SectionAppearance("More", R.drawable.zigs_menu)
}

@Composable
internal fun WalletNavigation(route: Route, rail: Boolean, compact: Boolean, unread: Int, select: (Route) -> Unit,
    zcashOnly: Boolean, moreExpanded: Boolean? = null, approvalsWaiting: Int = 0, enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    if (rail) NavigationRail(containerColor = scheme.surfaceContainer, modifier = Modifier.padding(end = 1.dp)) {
        Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            (if (zcashOnly) sections else railSections).forEach { section ->
                val item = appearance(section)
                NavigationRailItem(selected = route == section, onClick = { select(section) },
                    enabled = enabled,
                    modifier = badgeState(section, unread, approvalsWaiting),
                    icon = { SectionGlyph(item.icon, section, unread, approvalsWaiting) },
                    label = { Text(item.label, sectionLabelSemantics(section, approvalsWaiting).padding(horizontal = 8.dp),
                        textAlign = TextAlign.Center) },
                    colors = NavigationRailItemDefaults.colors(indicatorColor = scheme.secondaryContainer,
                        selectedIconColor = scheme.onSurface, selectedTextColor = scheme.onSurface,
                        unselectedIconColor = scheme.onSurfaceVariant, unselectedTextColor = scheme.onSurfaceVariant))
            }
        }
    } else {
        val typography = MaterialTheme.typography.labelSmall
        val labelStyle = typography.copy(fontSize = if (compact) 10.sp else typography.fontSize, letterSpacing = 0.sp)
        val view = androidx.compose.ui.platform.LocalView.current
        Surface(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
            shape = CircleShape,
            color = androidx.compose.ui.graphics.Color(0xEB0C0C12),
            border = BorderStroke(
                1.dp,
                androidx.compose.ui.graphics.Brush.horizontalGradient(
                    listOf(
                        androidx.compose.ui.graphics.Color(0x33ECE4FD),
                        androidx.compose.ui.graphics.Color(0x4414F195),
                        androidx.compose.ui.graphics.Color(0x339945FF),
                    ),
                ),
            ),
        ) {
            val barTabs = if (zcashOnly) sections else mobileTabs
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 5.dp).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                barTabs.forEach { section ->
                    val item = appearance(section)
                    val selected = route == section || section == Route.More && (route in portfolioRoutes || route == Route.Cards)
                    val shape = RoundedCornerShape(24.dp)
                    val state = if (selected) {
                        Modifier
                            .background(
                                androidx.compose.ui.graphics.Brush.horizontalGradient(
                                    listOf(
                                        androidx.compose.ui.graphics.Color(0x2E9945FF),
                                        androidx.compose.ui.graphics.Color(0x2E14F195),
                                    ),
                                ),
                                shape,
                            )
                            .border(1.dp, androidx.compose.ui.graphics.Color(0x6614F195), shape)
                    } else Modifier
                    val tint = if (selected) androidx.compose.ui.graphics.Color(0xFFF4F3F0) else scheme.onSurfaceVariant
                    val onTap = {
                        app.zigs.android.seeker.SeekerHaptics.frameTick(view)
                        select(section)
                    }
                    val action = if (section == Route.More && moreExpanded != null) {
                        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onTap).semantics {
                            val expanded = if (moreExpanded) "Expanded" else "Collapsed"
                            stateDescription = if (unread > 0) "$expanded · ${unreadMessagesLabel(unread)}" else expanded
                        }
                    } else Modifier.selectable(selected, enabled = enabled, role = Role.Tab, onClick = onTap)
                        .then(badgeState(section, unread, approvalsWaiting))
                    Column(Modifier.weight(1f).heightIn(min = 52.dp).clip(shape).then(state)
                        .then(action).padding(horizontal = 2.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
                        SectionGlyph(item.icon, section, unread, approvalsWaiting, tint)
                        Text(if (section == Route.Send) "Pay" else item.label,
                            sectionLabelSemantics(section, approvalsWaiting), style = labelStyle,
                            textAlign = TextAlign.Center, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

private fun badgeState(section: Route, unread: Int, approvals: Int): Modifier = when {
    section == Route.More && unread > 0 -> Modifier.semantics { stateDescription = unreadMessagesLabel(unread) }
    section == Route.Approvals && approvals > 0 -> Modifier.semantics {
        contentDescription = "Approvals, $approvals waiting for you"
    }
    else -> Modifier
}

private fun sectionLabelSemantics(section: Route, approvals: Int): Modifier =
    if (section == Route.Approvals && approvals > 0) Modifier.clearAndSetSemantics { } else Modifier

@Composable
private fun SectionGlyph(icon: Int, section: Route, unread: Int, approvals: Int,
    tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface) {
    val count = when (section) {
        Route.More -> unread
        Route.Approvals -> approvals
        else -> 0
    }
    BadgedBox(badge = {
        if (count > 0) Badge(containerColor = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clearAndSetSemantics { }) {
            Text(if (count <= 99) count.toString() else "99+")
        }
    }) {
        Glyph(icon, tint = tint)
    }
}
