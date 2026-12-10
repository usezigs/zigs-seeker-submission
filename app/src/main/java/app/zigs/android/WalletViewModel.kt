package app.zigs.android

import android.app.Application
import android.hardware.biometrics.BiometricManager
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.math.BigDecimal
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

internal data class WalletForm(
    val walletName: String = "",
    val signerName: String = "",
    val invite: String = "",
    val relayUrl: String = "",
    val chainUrl: String = "",
    val solanaUrl: String = "",
    val password: String = "",
    val rules: WalletRules = WalletRules(2, 2, WalletNetwork.Mainnet),
    val addPro: Boolean = false,
)

internal data class InviteDetails(val walletName: String, val rules: WalletRules, val group: String, val relay: String)

internal enum class DeviceProtection { Unprotected, Unlocked, Locked }

private data class PendingZcashSendDraft(val group: String, val fields: ZcashSendFields, val editedAt: Long)

internal data class WalletPage(
    val started: Boolean = false,
    val loading: Boolean = true,
    val busy: Boolean = false,
    val error: String? = null,
    val connectionError: String? = null,
    val walletName: String = "",
    val walletDescription: String = "",
    val replacement: WalletReplacement? = null,
    val replacementSource: WalletReplacement? = null,
    val pendingReplacement: PendingWalletReplacement? = null,
    val providerHosts: WalletProviderHosts? = null,
    val walletSigningSeat: Int? = null,
    val walletGroup: String? = null,
    val savedZcashSendDraft: ZcashSendDraft? = null,
    val zcashSendDraftError: String? = null,
    val expiredZecSendReview: String? = null,
    val zecApprovalHandoff: ZecApprovalHandoff? = null,
    val websiteAccess: WebsiteAccess = WebsiteAccess(),
    val websiteWalletSetup: WebsiteWalletSetup? = null,
    val unreadWallets: Map<String, MessageUnread> = emptyMap(),
    val rules: WalletRules = WalletRules.legacy,
    val wallets: List<SavedWallet> = emptyList(),
    val setup: SetupState = SetupState("Opening the wallet"),
    val setupCompletionPending: Boolean = false,
    val fileSetup: FileSetupProgress? = null,
    val fileSetupStatus: String? = null,
    val fileSetupTor: FileTorProgress? = null,
    val pairedWalletReady: Boolean = false,
    val pairedSolanaSetupNeedsPeerFee: Boolean = false,
    val pairedConnecting: TorCheckStep? = null,
    val pairedZcash: Boolean = false,
    val business: BusinessPage? = null,
    val businessShare: BusinessShare? = null,
    val businessBackup: RecoveryExport? = null,
    val businessWalletAssigned: Boolean = false,
    val businessWalletSetupCompleted: Boolean = false,
    val walletPro: WalletProPage? = null,
    val setupOffer: WalletSetupOffer? = null,
    val individualCheckout: IndividualCheckout? = null,
    val planConfirmationError: String? = null,
    val proAfterSetup: Boolean = false,
    val batchAccess: ProToolPermission? = null,
    val torShortcutAccess: ProToolPermission? = null,
    val businessConversion: BusinessConversionPage? = null,
    val businessZecDraft: BusinessZecDraft? = null,
    val openedBusinessPayment: String? = null,
    val openedBusinessSolanaPayment: Boolean = false,
    val openedBusinessSourceWallet: Boolean = false,
    val invite: String? = null,
    val address: String? = null,
    val balance: JSONObject? = null,
    val zcashBalanceAt: Long? = null,
    val portfolio: WalletPortfolioPage? = null,
    val payments: List<PaymentState> = emptyList(),
    val zecSendHolds: List<ZecSendHold> = emptyList(),
    val received: List<ReceivedPayment> = emptyList(),
    val zcashMempool: ZcashMempoolPreview? = null,
    val zcashHistoryCurrent: Boolean = false,
    val publicZec: PublicZecState? = null,
    val publicZecFunds: PublicZecFunds? = null,
    val zecMove: PublicZecPaymentState? = null,
    val publicZecDraft: PublicZecDraft? = null,
    val zecMoveError: String? = null,
    val publicZecSend: PublicZecPaymentState? = null,
    val publicZecSendError: String? = null,
    val invitation: InviteDetails? = null,
    val draft: PaymentDraft? = null,
    val trackedRequests: TrackedRequestsPage? = null,
    val trackedMemoReading: Boolean = false,
    val incomingMemoReading: Boolean = false,
    val openedTrackedPayment: String? = null,
    val recovery: RecoveryExport? = null,
    val security: WalletSecurityPage? = null,
    val recoveryChecked: Set<BackupChain> = emptySet(),
    val recipients: List<Recipient> = emptyList(),
    val recipientBookError: String? = null,
    val recipientRevision: Int = 0,
    val messages: List<WalletMessage> = emptyList(),
    val messageError: String? = null,
    val messagesSent: Long = 0,
    val contacts: List<ContactSummary> = emptyList(),
    val direct: DirectConversation? = null,
    val directError: String? = null,
    val directMessagesSent: Long = 0,
    val networkMessagesLoaded: Boolean = false,
    val networkMessages: NetworkMessagesView? = null,
    val networkMessageArchive: NetworkMessageArchive? = null,
    val networkMessageFunding: String? = null,
    val networkMessageAccess: NetworkMessageAccess? = null,
    val networkMessageReview: NetworkMessageReview? = null,
    val networkMessageContact: Long? = null,
    val networkMessagesSent: Long = 0,
    val publicSolana: SolanaSetupState? = null,
    val publicSolanaBalance: PublicSolanaBalance? = null,
    val publicSolanaBalanceAt: Long? = null,
    val publicSolanaBalanceRead: PublicSolanaBalanceRead? = null,
    val privateSolana: SolanaSetupState? = null,
    val solanaMode: SolanaSetupMode? = null,
    val solanaNotConfigured: Boolean = false,
    val privateSolanaPrograms: SolanaProgramStatus? = null,
    val privateSolanaProving: PrivateSolanaProvingState? = null,
    val privateSolanaFunds: PrivateSolanaFunds? = null,
    val privateSolanaBalanceAt: Long? = null,
    val privateSolanaDeposits: List<SolanaDepositReceipt> = emptyList(),
    val privateSolanaPayments: List<PrivateSolanaPaymentRow> = emptyList(),
    val privateSolanaReview: PrivateSolanaReview? = null,
    val privateSolanaDraft: PrivateSolanaPreparedDraft? = null,
    val privateSolanaRequestDeposit: String? = null,
    val privateSolanaRequest: PrivateSolanaRequestStatus? = null,
    val privateSolanaRequestId: String? = null,
    val privateSolanaMoveRequest: Boolean = false,
    val privateSolanaReceipts: List<PrivateSolanaExecutionReceipt> = emptyList(),
    val privateSolanaHistoryRead: Boolean = false,
    val privateSolanaSendProgress: Map<String, PrivateSolanaSendProgress> = emptyMap(),
    val privateSolanaApprovalError: String? = null,
    val solanaDepositDraft: SolanaDepositDraft? = null,
    val solanaDepositResult: String? = null,
    val solanaPayments: List<SolanaPaymentRow> = emptyList(),
    val solanaHistoryRead: Boolean = false,
    val solanaDraft: SolanaDraft? = null,
    val solanaReview: SolanaCheckedPayment? = null,
    val solanaResult: SolanaPaymentResult? = null,
    val solanaPaymentError: String? = null,
    val solanaAccountHistory: Set<SolanaPaymentKind> = emptySet(),
    val swapAvailability: SwapAvailability? = null,
    val liveSwaps: List<LiveSwapRecord> = emptyList(),
    val openedSwap: String? = null,
    val cards: CardsPage = CardsPage(),
    val zecSwapReview: CheckedZecSwapPayment? = null,
    val protection: DeviceProtection = DeviceProtection.Unprotected,
    val setupProtectionSkipped: Boolean = false,
) {
    val incomingMemoScope: IncomingMemoScope
        get() = when {
            incomingMemoReading -> IncomingMemoScope.All
            trackedMemoReading -> IncomingMemoScope.SavedRequests
            else -> IncomingMemoScope.Off
        }

    val setupProtectionReady: Boolean
        get() = protection == DeviceProtection.Unlocked ||
            (protection == DeviceProtection.Unprotected && setupProtectionSkipped)

    val activeWalletUnread: MessageUnread get() = unreadWallets[walletGroup] ?: MessageUnread()
    val unreadMessageCount: Int get() = contacts.sumOf(ContactSummary::unread) +
        unreadWallets.values.sumOf { it.wallet + it.payments.values.sum() }
}

internal class WalletViewModel(
    application: Application,
    private val tor: TorWalletRoute?,
    private val torPassword: String,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, null, "")

    val isTorWallet: Boolean get() = tor != null
    val mainnetTorSetup: Boolean get() = tor?.mode == TorWalletMode.MainnetSetup
    val torMode: TorWalletMode? get() = tor?.mode
    val initialForm: WalletForm
        get() = if (tor == null) WalletForm() else WalletForm(relayUrl = tor.relay.toString(),
            rules = WalletRules(2, 2, tor.mode.network))
    private val vault = when (tor?.mode) {
        TorWalletMode.Testnet -> WalletVault(application, "zigs-tor-wallet-v1")
        TorWalletMode.MainnetSetup -> WalletVault(application, "zigs-tor-mainnet-setup-v1")
        null -> WalletVault(application)
    }
    private val library = WalletLibrary(vault)
    private val state = MutableStateFlow(WalletPage())
    val page = state.asStateFlow()
    val devicePreferences = WalletDevicePreferences(application)
    val messageNotifications = MessageNotifications(application)
    @Volatile private var walletInForeground = false
    @Volatile private var torWalletVisible = false
    @Volatile private var windowFocused = false
    @Volatile private var visibleConversation: String? = null
    val activityCsvExport = ActivityCsvExport(application.contentResolver, viewModelScope)
    private val incoming = MutableStateFlow<String?>(null)
    val incomingInvite = incoming.asStateFlow()
    private val mutex = Mutex()
    private val pendingSendDraft = AtomicReference<PendingZcashSendDraft?>()
    private var sendDraftWrite: Job? = null
    private val client = tor?.walletClient ?: OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val req = chain.request()
            val host = req.url.host
            if (host == "app.zigs.app" || host == "staging.zigs.app") {
                chain.proceed(req.newBuilder().header("X-Zigs-Client", "mobile").build())
            } else {
                chain.proceed(req)
            }
        }.build()
    private val cardsClient by lazy { CardsClient(client) }
    private val contacts = ContactChats(library, client)
    private val networkMessageAccount = NetworkMessages(library) { network ->
        LightWallet(client.newBuilder().callTimeout(12, TimeUnit.SECONDS).build(),
            endpoint(network.defaultChain), network)
    }
    private val toolPlans = WalletToolPlans(library,
        client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build())
    private var networkMessagePlan: Pair<HttpUrl, String>? = null
    private val mailboxes = MessageMailboxes(library, contacts, client, ::endpoint)
    private val inboxOpening = MutableStateFlow(false)
    val openMessageInbox = inboxOpening.asStateFlow()
    private var business: BusinessWorkspace? = null
    private var device: SharedWallet? = null
    private var nextIndividualConfirmation = 0L
    private var pairedReader: TorReader? = null
    private var pairedRoute: PairedZcashRoute? = null
    private var pairedSolana: PairedSolanaRoute? = null
    private var pairedJournal: PairedWalletJournal? = null
    private var setup: WalletSetup? = null
    private var payments: WalletPayments? = null
    private var chain: ChainScan? = null
    private var checkedWallet: JSONObject? = null
    private var portfolioPrices: PortfolioPrices? = null
    private var portfolioHistory: PortfolioHistory? = null
    private var portfolioScope: String? = null
    private var messages: WalletMessages? = null
    private var thread: String? = null
    private var poll: Job? = null
    private val mempoolRead = Mutex()
    private var mempoolExpiry: Job? = null
    private var nextMempoolRead = 0L
    private var fileTransfer: Job? = null
    private var contactSession: ContactSession? = null
    private var publicZec: PublicZec? = null
    private var publicZecChain: LightWallet? = null
    private var publicZecBalanceRead: Job? = null
    private var zecMoves: PublicZecPayments? = null
    private var zecPublicSends: PublicZecPayments? = null
    private var nextPublicZecStatusCheck = 0L
    private var publicSolana: SolanaSetup? = null
    private var publicSolanaBalanceJob: Job? = null
    private var privateSolana: SolanaSetup? = null
    private var privateSolanaBalanceRead: Job? = null
    private var nextSolanaDepositCheck = 0L
    private var nextPrivateRequestCheck = 0L
    private var nextPrivateReceiptCheck = 0L
    private var lastPrivateReceiptChecked: String? = null
    private val privateExecutionProgress = PrivateSolanaExecutionProgress()
    private var publicPayments: PublicSolanaPayments? = null
    private var publicSolanaEndpoint: HttpUrl? = null
    private var nextSolanaPaymentCheck = 0L

    init {
        viewModelScope.launch(Dispatchers.IO) {
            mutex.withLock {
                try {
                    state.value = if (vault.isProtected()) state.value.copy(protection = DeviceProtection.Locked)
                    else state.value.copy(wallets = connectedWallets(), contacts = savedContacts())
                } catch (_: Exception) {
                    state.value = state.value.copy(error = "The saved wallet could not be opened.")
                } finally {
                    state.value = state.value.copy(loading = false)
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                mutex.withLock {
                    if (canSyncInbox()) syncMessageInbox()
                }
                delay(3_000)
            }
        }
    }

    fun authenticate(unlock: Boolean, prompt: suspend (Cipher, Boolean) -> Cipher?) = act {
        val needed = if (unlock) DeviceProtection.Locked else DeviceProtection.Unprotected
        if (state.value.protection != needed) return@act
        val manager = getApplication<Application>().getSystemService(BiometricManager::class.java)
        if (manager.canAuthenticate(walletAuthenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            throw WalletFlowError("Set up a screen lock in Android Settings, then try again.")
        }
        try {
            val approved = prompt(vault.protectionCipher(unlock), unlock) ?: return@act
            vault.finishProtection(unlock, approved)
        } catch (error: java.security.UnrecoverableKeyException) {
            throw WalletFlowError("This device can no longer unlock Zigs. Use a recovery file on another device.")
        } catch (error: android.security.keystore.KeyPermanentlyInvalidatedException) {
            throw WalletFlowError("This device can no longer unlock Zigs. Use a recovery file on another device.")
        }
        state.value = state.value.copy(protection = DeviceProtection.Unlocked, wallets = connectedWallets(),
            contacts = savedContacts())
    }

    fun lockWallets() = act {
        if (state.value.protection != DeviceProtection.Unlocked) return@act
        closeSession()
        networkMessageAccount.close()
        networkMessagePlan = null
        mailboxes.close()
        if (tor == null) messageNotifications.clear()
        vault.lock()
        state.value = WalletPage(loading = false, protection = DeviceProtection.Locked)
    }

    fun skipSetupProtection() {
        if (state.value.protection == DeviceProtection.Unprotected && !state.value.busy) {
            state.value = state.value.copy(setupProtectionSkipped = true, error = null)
        }
    }

    fun setWalletForeground(active: Boolean) {
        walletInForeground = active
    }

    fun setTorWalletVisible(visible: Boolean) {
        torWalletVisible = visible
    }

    suspend fun closeScanForTor() = withContext(Dispatchers.IO) {
        mutex.withLock { chain?.close() }
    }

    fun setMessageWindowFocus(focused: Boolean) {
        windowFocused = focused
    }

    fun setReadingConversation(key: String?) {
        visibleConversation = key
    }

    fun showMessageInbox() {
        inboxOpening.value = true
    }

    fun messageInboxOpened() = act {
        closeContactSession()
        clearWalletConversation()
        inboxOpening.value = false
    }

    fun saveWalletDescription(group: String, value: String) = act {
        val session = checkNotNull(device)
        require(session.group == group && state.value.address != null) { "Open the verified wallet again." }
        val description = value.trim()
        require(description.length <= 280) { "Use up to 280 characters for the description." }
        session.saveLocal("walletDescription" to description.takeIf { it.isNotBlank() })
        state.value = state.value.copy(walletDescription = description)
    }

    fun receiveInvite(invite: String?) {
        if (invite != null && (!state.value.started || invite.startsWith("zigs://chat#"))) incoming.value = invite
    }

    fun clearIncomingInvite() {
        incoming.value = null
    }

    fun openCards() = cardsAction {
        val previous = state.value.cards
        state.value = state.value.copy(cards = previous.copy(availability = CardsAvailability.Reading))
        val availability = try { cardsClient.availability() } catch (_: IOException) { CardsAvailability.Unavailable }
        val identity = if (availability == CardsAvailability.Enabled) library.cardsIdentity() else null
        val account = if (identity != null && previous.account != null) {
            try { cardsClient.account(identity) } catch (error: CardsServiceError) {
                if (error.status != 401) throw error
                null
            }
        } else null
        if (identity != null && account != null) updateCards(identity, account, previous.funding)
        else state.value = state.value.copy(cards = CardsPage(availability, account, identity?.backupVerified == true))
    }

    fun signInCards() = cardsAction {
        requireCardsSetup()
        val identity = library.cardsIdentity() ?: CardsIdentity.create().also(library::saveCardsIdentity)
        updateCards(identity, cardsClient.signIn(identity))
    }

    fun saveCardsBackup(uri: Uri, passphrase: String, confirmation: String) = cardsAction {
        requireCardsSetup()
        val identity = checkNotNull(library.cardsIdentity())
        val resolver = getApplication<Application>().contentResolver
        val content = identity.backup(passphrase, confirmation).encodeToByteArray()
        val output = resolver.openOutputStream(uri, "wt") ?: throw WalletFlowError("The card wallet backup could not be saved.")
        output.use { it.write(content) }
        val restored = readCardsBackup(uri, passphrase)
        require(restored.payer == identity.payer) { "The saved backup names a different card wallet." }
        library.saveCardsIdentity(restored)
        updateCards(restored, state.value.cards.account)
    }

    fun restoreCardsBackup(uri: Uri, passphrase: String) = cardsAction {
        requireCardsSetup()
        val restored = readCardsBackup(uri, passphrase)
        val existing = library.cardsIdentity()
        require(existing == null || existing.payer == restored.payer) {
            "This device already holds the key to a different card wallet."
        }
        library.saveCardsIdentity(restored)
        updateCards(restored, cardsClient.signIn(restored))
    }

    fun linkCardsAccount() = cardsAction {
        requireCardsSetup()
        val identity = checkNotNull(library.cardsIdentity())
        require(identity.backupVerified && state.value.cards.account?.let { it.payer == null } == true) {
            "Check this card wallet’s backup and account status first."
        }
        updateCards(identity, cardsClient.link(identity))
    }

    fun connectCardsIssuer() = cardsAction {
        requireCardsSetup()
        val identity = checkNotNull(library.cardsIdentity())
        require(state.value.cards.account?.payer == identity.payer) { "Link this card wallet first." }
        updateCards(identity, cardsClient.connectIssuer(identity))
    }

    private fun readCardsBackup(uri: Uri, passphrase: String): CardsIdentity {
        val input = getApplication<Application>().contentResolver.openInputStream(uri)
            ?: throw WalletFlowError("The card wallet backup could not be read.")
        return CardsIdentity.restore(input.use { it.readNBytes(CardsIdentity.maximumSize + 1) }, passphrase)
    }

    fun quoteCard(cents: Long) = cardsAction {
        val (identity, page) = cardsPurchase()
        require(page.pending == null && (page.account?.order?.state?.canStartAnother != false)) {
            "Check the existing card order before starting another."
        }
        val quote = cardsClient.quote(identity, cents)
        require(page.account != null)
        setCards(page.copy(account = page.account.copy(order = quote.order), funding = quote.funding,
            review = null, observation = null))
    }

    fun reviewCardOrder(expected: CardsOrderSummary) = cardsAction {
        val (identity, page) = cardsPurchase()
        val account = checkNotNull(page.account)
        require(page.pending == null && account.order == expected) { "Check this card order again." }
        val review = cardsClient.reviewOrder(identity, expected)
        setCards(page.copy(account = account.copy(order = review.order), review = review))
    }

    fun closeCardReview() {
        if (!state.value.busy) {
            cardsClient.closeReview()
            val page = state.value.cards
            setCards(page.copy(review = null, error = null))
        }
    }

    fun approveCardPayment(expected: CardsReview) = cardsAction {
        val (identity, page) = cardsPurchase()
        val account = checkNotNull(page.account)
        require(page.pending == null && page.review === expected && account.order == expected.order &&
            library.cardsPending(identity.payer) == null) {
            "Review the current USDC payment again."
        }
        val order = try {
            cardsClient.submit(identity, expected) { record ->
                library.saveCardsPending(record)
                setCards(page.copy(review = null, pending = record, submitting = true))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val pending = state.value.cards.pending
            if (error is CardsServiceError && error.refusedBeforePayment) {
                library.saveCardsPending(null)
                setCards(page.copy(review = null, pending = null))
                throw error
            }
            setCards(page.copy(review = null, pending = pending))
            if (pending == null) throw error
            throw WalletFlowError("The payment outcome is unknown. Check this order before making another payment.")
        }
        library.saveCardsPending(null)
        setCards(page.copy(account = account.copy(order = order), review = null, pending = null))
        if (order.state == CardOrderState.Ready) refreshCardInventory(identity)
    }

    fun checkCardOrder() = cardsAction {
        val (identity, page) = linkedCards()
        val order = page.account?.order
        val pending = page.pending
        val id = pending?.orderId ?: order?.id ?: throw WalletFlowError("Open a card order first.")
        val cents = pending?.valueCents ?: checkNotNull(order).valueCents
        val current = cardsClient.reconcile(identity, id, cents)
        val remaining = pending.takeIf { current.order.state.prePayment }
        if (pending != null && remaining == null) library.saveCardsPending(null)
        setCards(page.copy(account = checkNotNull(page.account).copy(order = current.order),
            review = null, pending = remaining, observation = current.observation))
        if (current.order.state == CardOrderState.Ready) refreshCardInventory(identity)
    }

    fun cancelCardOrder() = cardsAction {
        val (identity, page) = linkedCards()
        val account = checkNotNull(page.account)
        val order = account.order
        val id = page.pending?.orderId ?: order?.id ?: throw WalletFlowError("Open a card order first.")
        val cents = page.pending?.valueCents ?: checkNotNull(order).valueCents
        cardsClient.cancel(identity, id, cents)
        library.saveCardsPending(null)
        setCards(page.copy(account = account.copy(order = null), review = null, pending = null, observation = null))
    }

    fun startAnotherCard() {
        val page = state.value.cards
        val account = page.account ?: return
        if (!state.value.busy && page.pending == null && account.order?.state?.canStartAnother == true) {
            setCards(page.copy(account = account.copy(order = null), review = null, observation = null, error = null))
        }
    }

    fun refreshCardsInventory() = cardsAction {
        val (identity, _) = linkedCards()
        refreshCardInventory(identity)
    }

    fun loadOlderCards() = cardsAction {
        val (identity, page) = linkedCards()
        val prior = page.inventory ?: return@cardsAction
        val cursor = prior.cursor ?: return@cardsAction
        val next = cardsClient.inventory(identity, cursor)
        setCards(page.copy(inventory = CardsInventory((prior.items + next.items).distinctBy { it.orderId }, next.cursor)))
    }

    fun checkCardBalance(orderId: String) = cardsAction {
        val (identity, page) = linkedCards()
        require(page.inventory?.items?.any { it.orderId == orderId } == true) { "Open an issued card first." }
        setCards(page.copy(balance = cardsClient.balance(identity, orderId)))
    }

    private fun updateCards(identity: CardsIdentity, account: CardsAccount?, funding: CardsFunding? = null) {
        var pending = library.cardsPending(identity.payer)
        val order = account?.order
        val tracked = if (pending != null && account?.payer == identity.payer && order?.id != pending.orderId) {
            try { cardsClient.readOrder(identity, pending) } catch (error: CardsServiceError) {
                if (error.status != 404) throw error
                null
            }
        } else order
        if (pending != null && tracked?.id == pending.orderId && !tracked.state.prePayment) {
            library.saveCardsPending(null)
            pending = null
        }
        setCards(CardsPage(CardsAvailability.Enabled, account?.copy(order = tracked), identity.backupVerified,
            funding = funding.takeIf { tracked == null && pending == null }, pending = pending))
        if (account?.payer == identity.payer) refreshCardInventory(identity)
    }

    private fun refreshCardInventory(identity: CardsIdentity) {
        val page = state.value.cards
        setCards(page.copy(inventory = cardsClient.inventory(identity), balance = null))
    }

    private fun cardsPurchase(): Pair<CardsIdentity, CardsPage> = linkedCards().also { (_, page) ->
        require(page.account?.issuerConnected == true) { "Activate your card account first." }
    }

    private fun linkedCards(): Pair<CardsIdentity, CardsPage> {
        requireCardsSetup()
        val identity = checkNotNull(library.cardsIdentity())
        val page = state.value.cards
        require(identity.backupVerified && page.account?.payer == identity.payer) { "Link this card wallet first." }
        return identity to page
    }

    private fun setCards(page: CardsPage) {
        state.value = state.value.copy(cards = page)
    }

    private fun requireCardsSetup() {
        require(state.value.cards.availability == CardsAvailability.Enabled) { "Check Cards availability first." }
        require(state.value.protection == DeviceProtection.Unlocked) { "Protect this device before setting up Cards." }
    }

    private fun cardsAction(block: () -> Unit) = act {
        require(tor == null && device != null && device?.fileSetup == null) { "Open a standard wallet to use Cards." }
        state.value = state.value.copy(cards = state.value.cards.copy(error = null))
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val previous = state.value.cards
            val expired = error is CardsServiceError && error.status == 401
            state.value = state.value.copy(cards = previous.copy(
                availability = if (previous.availability == CardsAvailability.Reading) CardsAvailability.Unavailable
                    else previous.availability,
                account = when {
                    expired -> null
                    error is CardsServiceError && error.issuerExpired -> previous.account?.copy(issuerConnected = false)
                    else -> previous.account
                }, error = when (error) {
                    is CardsServiceError, is WalletFlowError -> error.message
                    is IllegalArgumentException -> message(error)
                    else -> "Cards could not complete this request. Try again."
                }))
        }
    }

    fun openBusiness(form: WalletForm) = businessAction {
        openBusinessWorkspace(form)
    }

    fun restoreBusiness(file: Uri, passphrase: String, form: WalletForm) = businessAction {
        require(state.value.setupProtectionReady) { "Choose how to protect this device before continuing." }
        openBusinessWorkspace(form, openRecoveryFile(file, passphrase))
    }

    fun acknowledgeBusinessRestore() {
        state.value = state.value.copy(business = state.value.business?.copy(restored = false))
    }

    fun acknowledgeBusinessWalletOpen() {
        state.value = state.value.copy(businessWalletSetupCompleted = false)
    }

    fun refreshBusiness() = businessAction {
        val controller = checkNotNull(business)
        val page = state.value.business
        val scope = page?.snapshot
        state.value = state.value.copy(business = if (scope == null) controller.open() else {
            controller.select(page, scope.id, page.section, page.walletId)
        })
    }

    fun openWalletPro() = withWalletPro { controller, _ ->
        val session = checkNotNull(device)
        val draft = session.local.optJSONObject(individualCreationField)?.let(IndividualSetup::read)
        if (draft?.claim == IndividualClaim.Confirmed && draft.addPro) {
            val current = controller.open()
            val checkout = if (current.invoice != null || current.status?.active() == true) current else controller.request(null)
            session.saveLocal(individualCreationField to draft.copy(addPro = false).store())
            state.value = state.value.copy(proAfterSetup = false)
            checkout
        } else controller.open()
    }

    suspend fun refreshBatchAccess(): ProToolPermission? = withContext(Dispatchers.IO) {
        val session = mutex.withLock { device } ?: return@withContext null
        if (isTorWallet || session.fileSetup != null || state.value.address == null) return@withContext null
        val result = toolPlans.wallet(endpoint(session.relayAddress), session.relayPassword, session.group) {
            mutex.withLock {
                check(device === session && state.value.protection != DeviceProtection.Locked)
                library.messagingPlanIdentity()
            }
        }
        mutex.withLock {
            if (device === session && state.value.protection != DeviceProtection.Locked) {
                state.value = state.value.copy(batchAccess = result)
            }
        }
        result
    }

    suspend fun refreshTorShortcutAccess(form: WalletForm): ProToolPermission = withContext(Dispatchers.IO) {
        val session = mutex.withLock { device }
        val result = try {
            val source = endpoint(session?.relayAddress ?: form.relayUrl.ifBlank { WalletNetwork.defaultRelay })
            toolPlans.device(source, session?.relayPassword ?: form.password) { origin ->
                mutex.withLock {
                    check(device === session && state.value.protection != DeviceProtection.Locked)
                    toolPlans.savedWallets(origin)
                }
            }
        } catch (_: WalletFlowError) {
            ProToolPermission(ProToolAccess.Unavailable)
        }
        mutex.withLock {
            if (device === session && state.value.protection != DeviceProtection.Locked) {
                state.value = state.value.copy(torShortcutAccess = result)
            }
        }
        result
    }

    fun requestWalletPro(replace: String? = null, attachOnly: Boolean = false) =
        withWalletPro { controller, _ -> controller.request(replace, attachOnly) }

    fun checkWalletPro(invoice: String, reference: String) = withWalletPro { controller, current ->
        val result = controller.check(invoice, reference)
        val updated = current.copy(invoice = result)
        if (!result.paid) updated else {
            state.value = state.value.copy(walletPro = updated)
            updated.copy(status = controller.refresh())
        }
    }

    fun removeWalletFromPro() = withWalletPro { controller, _ -> controller.detach() }

    fun stopWalletPro() = withWalletPro { controller, current -> current.copy(status = controller.stop()) }

    fun closeWalletPlanInvoice() {
        val current = state.value.walletPro ?: return
        if (!state.value.busy) state.value = state.value.copy(walletPro = current.copy(invoice = null, error = null))
    }

    private fun withWalletPro(block: suspend (WalletPro, WalletProPage) -> WalletProPage) = act {
        val session = device ?: throw WalletFlowError("Open the wallet whose Pro plan you want to check.")
        require(session.fileSetup == null && !isTorWallet && state.value.address != null) { "Open a verified online wallet." }
        val service = BusinessClient(client, endpoint(session.relayAddress), session.relayPassword)
        state.value = state.value.copy(walletPro = state.value.walletPro?.copy(error = null))
        val page = try {
            block(WalletPro(service, library, session.group), state.value.walletPro ?: WalletProPage())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val current = state.value.walletPro ?: WalletProPage()
            current.copy(error = if (error is BusinessServiceError) error.message else message(error))
        }
        state.value = state.value.copy(walletPro = page)
    }

    fun openBusinessConversion() = withBusinessConversion { it.open() }

    fun startBusinessConversion(id: String) = withBusinessConversion {
        require(state.value.setupProtectionReady) { "Choose how to protect this device before continuing." }
        it.start(id)
    }

    fun approveBusinessConversion(request: BusinessConversionRequest) = withBusinessConversion { it.approve(request) }

    fun completeBusinessConversion(request: BusinessConversionRequest) = withBusinessConversion { it.complete(request) }

    private fun withBusinessConversion(block: suspend (BusinessConversion) -> BusinessConversionPage) = act {
        val session = device ?: throw WalletFlowError("Open the wallet you want to convert.")
        require(session.fileSetup == null) { "Open the online wallet to view Business conversion requests." }
        session.relay.awaitSnapshot()
        require(checkNotNull(setup).advance(session.records()).wallet != null) {
            "Wait for the devices to verify this wallet before reviewing a conversion."
        }
        val server = endpoint(session.relayAddress)
        val service = BusinessClient(client, server, session.relayPassword)
        val model = BusinessConversion(session, service, library.businessProfile(service.origin))
        val result = try {
            block(model)
        } catch (error: BusinessServiceError) {
            throw WalletFlowError(error.message ?: "Business confirmation is unavailable. Recheck the request.")
        }
        state.value = state.value.copy(businessConversion = result,
            businessWalletAssigned = state.value.businessWalletAssigned || result.assignment != null)
    }

    fun closeBusinessConversion() {
        if (!state.value.busy) state.value = state.value.copy(businessConversion = null, error = null)
    }

    fun selectBusiness(id: String) = businessAction {
        val controller = checkNotNull(business)
        state.value = state.value.copy(businessShare = null,
            business = controller.select(checkNotNull(state.value.business), id, BusinessSection.Overview, device?.group))
    }

    fun selectBusinessSection(section: BusinessSection, walletId: String? = null) = businessAction {
        val current = checkNotNull(state.value.business)
        val scope = checkNotNull(current.snapshot)
        state.value = state.value.copy(businessShare = null, business = checkNotNull(business)
            .select(current, scope.id, section, walletId ?: current.walletId))
    }

    fun createBusiness(label: String) = businessAction {
        require(state.value.setupProtectionReady) { "Choose how to protect this device before continuing." }
        val controller = checkNotNull(business)
        try {
            state.value = state.value.copy(business = controller.create(checkNotNull(state.value.business), label))
        } catch (error: Exception) {
            val current = state.value.business
            state.value = state.value.copy(business = current?.copy(pendingCreation = library.businessProfile(current.origin)?.creation,
                hasProfile = library.businessProfile(current.origin) != null))
            throw error
        }
    }

    fun acceptBusinessInvite(link: String) = businessAction {
        require(state.value.setupProtectionReady) { "Choose how to protect this device before continuing." }
        val invitation = BusinessInvitation.parse(link)
        val controller = checkNotNull(business)
        state.value = state.value.copy(business = controller.accept(checkNotNull(state.value.business), invitation))
    }

    fun saveBusinessMember(draft: BusinessMemberDraft) = businessAction {
        val controller = checkNotNull(business)
        val current = checkNotNull(state.value.business)
        try {
            val (page, link) = controller.saveMember(current, draft)
            state.value = state.value.copy(business = page, businessShare = link?.let(::BusinessShare))
        } catch (error: Exception) {
            state.value = state.value.copy(business = current.copy(pendingInvite = controller.editableInvitation(current)))
            throw error
        }
    }

    fun revokeBusinessMember(member: BusinessMember) = businessAction {
        state.value = state.value.copy(businessShare = null,
            business = checkNotNull(business).revokeMember(checkNotNull(state.value.business), member))
    }

    fun revokeBusinessInvitation(invite: BusinessInviteRow) = businessAction {
        state.value = state.value.copy(businessShare = null,
            business = checkNotNull(business).revokeInvitation(checkNotNull(state.value.business), invite))
    }

    fun cancelBusinessRenewal() = businessAction {
        state.value = state.value.copy(business = checkNotNull(business).cancelRenewal(checkNotNull(state.value.business)))
    }

    fun openBusinessInvoice(id: String) = businessAction {
        state.value = state.value.copy(business = checkNotNull(business).openInvoice(checkNotNull(state.value.business), id))
    }

    fun requestBusinessInvoice(replaceId: String? = null) = businessAction {
        state.value = state.value.copy(business = checkNotNull(business).requestInvoice(checkNotNull(state.value.business), replaceId))
    }

    fun checkBusinessInvoice(id: String, hint: String) = businessAction {
        state.value = state.value.copy(business = checkNotNull(business).checkInvoice(checkNotNull(state.value.business), id, hint))
    }

    fun loadMoreBusinessTeam() = businessAction {
        state.value = state.value.copy(business = checkNotNull(business).moreTeam(checkNotNull(state.value.business)))
    }

    fun moreBusinessExpenses() = withExpenses { controller, page -> controller.moreExpenses(page) }

    fun openBusinessExpense(id: String) = withExpenses { controller, page -> controller.openExpense(page, id) }

    fun submitBusinessExpense(previous: BusinessExpense?, terms: BusinessExpenseTerms) =
        withExpenses { controller, page -> controller.submitExpense(page, previous, terms) }

    fun resumeBusinessExpense() = withExpenses { controller, page -> controller.resumeExpense(page) }

    fun decideBusinessExpense(claim: BusinessExpense, status: BusinessExpenseStatus, reason: String) =
        withExpenses { controller, page -> controller.decideExpense(page, claim, status, reason) }

    fun inspectBusinessExpenseReceipt(claim: BusinessExpense) = withExpenses { controller, page ->
        controller.inspectExpenseReceipt(page, claim)
    }

    fun saveBusinessExpenseReceipt(uri: Uri, shown: BusinessExpenseReceiptView) = withExpenses { controller, page ->
        val receipt = controller.verifiedExpenseReceipt(page, shown)
        writeBusinessExpenseReceipt(getApplication<Application>().contentResolver, uri, receipt)
        page.copy(notice = "Expense receipt saved.")
    }

    fun reimburseBusinessExpense(claim: BusinessExpense) = withExpenses { controller, page -> controller.reimburseExpense(page, claim) }

    fun closeBusinessExpense(receiptOnly: Boolean = false) {
        val page = state.value.business ?: return
        val claims = page.expenses ?: return
        if (!state.value.busy) state.value = state.value.copy(business = page.copy(
            expenses = claims.copy(selected = claims.selected.takeIf { receiptOnly }, receipt = null), notice = null))
    }

    private fun withExpenses(action: suspend (BusinessWorkspace, BusinessPage) -> BusinessPage) = businessAction {
        val controller = checkNotNull(business)
        val page = checkNotNull(state.value.business).copy(notice = null)
        state.value = state.value.copy(business = page)
        try {
            state.value = state.value.copy(business = action(controller, page))
        } catch (error: BusinessServiceError) {
            if (error.code in setOf("expense_changed", "expense_locked", "operation_changed")) {
                val scope = checkNotNull(page.snapshot)
                state.value = state.value.copy(business = controller.select(page, scope.id, page.section, page.walletId))
            }
            throw error
        }
    }

    fun moreBusinessBatches() = withBatchPage { controller, page -> controller.moreBatches(page) }

    fun openBusinessSchedules() = withBatchPage { controller, page -> controller.openSchedules(page) }

    fun moreBusinessSchedules() = withBatchPage { controller, page -> controller.moreSchedules(page) }

    fun saveBusinessSchedule(terms: BusinessScheduleTerms) = withBatchPage { controller, page -> controller.saveSchedule(page, terms) }

    fun resumeBusinessSchedule() = withBatchPage { controller, page -> controller.resumeSchedule(page) }

    fun changeBusinessSchedule(schedule: BusinessSchedule, status: BusinessScheduleStatus) =
        withBatchPage { controller, page -> controller.changeSchedule(page, schedule, status) }

    fun runBusinessSchedule(schedule: BusinessSchedule) = withBatchPage { controller, page -> controller.runSchedule(page, schedule) }

    fun openBusinessScheduledDraft(schedule: BusinessSchedule) =
        withBatchPage { controller, page -> controller.openScheduledDraft(page, schedule) }

    fun closeBusinessSchedules() {
        val page = state.value.business ?: return
        if (!state.value.busy) state.value = state.value.copy(
            business = page.copy(batches = page.batches?.copy(schedules = null), notice = null))
    }

    fun openBusinessBatch(id: String) = withBatchPage { controller, page -> controller.openBatch(page, id) }

    fun openTreasuryBusinessBatch(wallet: String, pending: BusinessPendingReview) =
        withBatchPage { controller, page -> controller.openTreasuryBatch(page, wallet, pending) }

    fun saveBusinessBatch(previous: BusinessBatch?, kind: BusinessBatchKind, input: BusinessBatchInput) =
        withBatchPage { controller, page -> controller.saveBatch(page, previous, kind, input) }

    fun resumeBusinessBatch() = withBatchPage { controller, page -> controller.resumeBatch(page) }

    fun reviewBusinessBatch() = withBatchPage { controller, page -> controller.reviewBatch(page) }

    fun queueBusinessBatch() = withBatchPage { controller, page -> controller.queueBatch(page) }

    fun reconcileBusinessBatch() = withBatchPage { controller, page -> controller.reconcileBatch(page) }

    fun retryBusinessBatch() = withBatchPage { controller, page -> controller.retryBatch(page) }

    private fun withBatchPage(block: suspend (BusinessWorkspace, BusinessPage) -> BusinessPage) = businessAction {
        val controller = checkNotNull(business)
        val page = checkNotNull(state.value.business)
        state.value = state.value.copy(business = page.copy(notice = null))
        try {
            state.value = state.value.copy(business = block(controller, page))
        } catch (error: BusinessServiceError) {
            if (error.code == "settlement_unavailable") throw WalletFlowError("Verified settlement is unavailable. Check this batch again later.")
            if (error.code in setOf("review_expired", "record_changed", "review_required")) {
                state.value = state.value.copy(business = controller.select(page, checkNotNull(page.snapshot).id, page.section, page.walletId))
            }
            throw error
        }
    }

    fun closeBusinessBatch() {
        val page = state.value.business ?: return
        if (!state.value.busy) state.value = state.value.copy(business = page.copy(batches = page.batches?.copy(selected = null), notice = null))
    }

    fun openBusinessZecItem(batch: BusinessBatch, row: BusinessBatchRow) = businessAction {
        val page = checkNotNull(state.value.business)
        val session = payoutWallet(batch, page)
        val verified = refreshWallet(session)
        val authorized = checkNotNull(business).authorizeBatchItem(page, batch, row)
        val payout = BusinessZecDraft(batch, authorized.row, authorized.proposalId)
        val controller = checkNotNull(payments)
        val records = session.records()
        val prior = controller.existingBusiness(payout, records, verified)
        if (prior != null) {
            state.value = state.value.copy(openedBusinessPayment = prior.review.id, payments = controller.items(records, verified))
        } else {
            val draft = controller.prepareBusiness(payout, records, verified)
            state.value = state.value.copy(draft = draft, businessZecDraft = payout)
        }
    }

    fun requestBusinessZecItem(draft: PaymentDraft) = businessAction {
        val payout = checkNotNull(state.value.businessZecDraft)
        require(state.value.draft == draft && draft.review.id == payout.proposalId &&
            draft.review.recipients == listOf(payout.recipient())) { "Review the original Business payout again." }
        val page = checkNotNull(state.value.business)
        val session = payoutWallet(payout.batch, page)
        val verified = refreshWallet(session)
        val checked = checkNotNull(business).authorizeBatchItem(page, payout.batch, payout.row)
        require(checked.proposalId == payout.proposalId)
        val controller = checkNotNull(payments)
        val id = payout.proposalId
        if (controller.existingBusiness(payout, session.records(), verified) == null) {
            require(session.relay.acquire("sessions/$id", ttlMillis = 30_000)) {
                "Another device is preparing this payout. Reopen it to check its proposal."
            }
            val latest = session.records()
            if (controller.existingBusiness(payout, latest, verified) == null) controller.request(draft, latest, verified)
        }
        state.value = state.value.copy(draft = null, businessZecDraft = null, openedBusinessPayment = id)
        refresh(session)
    }

    fun acknowledgeBusinessPayment() {
        state.value = state.value.copy(openedBusinessPayment = null)
    }

    fun openBusinessSolanaItem(batch: BusinessBatch, row: BusinessBatchRow) = businessAction {
        val page = checkNotNull(state.value.business)
        val session = payoutWallet(batch, page)
        refreshWallet(session)
        val authorized = checkNotNull(business).authorizeBatchItem(page, batch, row)
        val payout = BusinessSolanaPayout(batch, authorized.row, authorized.proposalId)
        val controller = privateDraftController()
        if (controller.pending()?.text("id") == payout.proposalId) updatePrivateSolanaRequest()
        val existing = controller.existingBusiness(payout)
        when {
            existing != null -> state.value = state.value.copy(privateSolanaReview = existing, openedBusinessSolanaPayment = true)
            controller.pending()?.text("id") == payout.proposalId -> Unit
            authorized.row.proposalId != null -> throw WalletFlowError(
                "A device reserved this payout. Check verified settlement or reopen its wallet proposal when available.")
            else -> {
                val draft = controller.prepareBusiness(payout)
                state.value = state.value.copy(privateSolanaDraft = draft, privateSolanaRequest = null,
                    privateSolanaRequestId = null, privateSolanaRequestDeposit = null, privateSolanaMoveRequest = false)
            }
        }
    }

    fun requestBusinessSolanaApprovals(draft: PrivateSolanaPreparedDraft) = businessAction {
        require(state.value.privateSolanaDraft == draft) { "Review the private Solana payout again." }
        val payout = checkNotNull(draft.business)
        val page = checkNotNull(state.value.business)
        val session = payoutWallet(payout.batch, page)
        refreshWallet(session)
        val result = privateDraftController().requestBusiness(draft) {
            payoutWallet(it.batch, page)
            checkNotNull(business).claimPrivateBatchItem(page, it)
        }
        state.value = state.value.copy(privateSolanaDraft = null, privateSolanaRequest = result,
            privateSolanaRequestId = payout.proposalId)
    }

    fun acknowledgeBusinessSolanaPayment() {
        state.value = state.value.copy(openedBusinessSolanaPayment = false)
    }

    fun openBusinessSourceWallet(batch: BusinessBatch, row: BusinessBatchRow) = businessAction {
        val page = checkNotNull(state.value.business)
        val scope = checkNotNull(page.snapshot)
        require(tor == null && page.batches?.selected == batch && row in batch.rows && page.walletId == batch.wallet) {
            "Open the current batch before switching wallets."
        }
        val record = library.record(batch.wallet)?.takeIf { saved ->
            saved.businessSigner() && connectedWallets().any { it.id == batch.wallet && it.canSwitchDirectly } &&
                BusinessClient(client, endpoint(saved.getString("relayUrl"))).origin == page.origin
        } ?: throw WalletFlowError("Open the source wallet on one of its signing devices.")
        val target = BusinessSigningHandoff(scope.id, page.section, batch.wallet, batch.id, batch.kind, row.id)
        checkNotNull(business).resumeSigningHandoff(page, target)
        if (state.value.started) closeToLibrary() else closeSession()
        openSession(record)
        payoutWallet(batch, page)
        openBusinessWorkspace(WalletForm())
        val reopened = checkNotNull(state.value.business)
        state.value = state.value.copy(business = checkNotNull(business).resumeSigningHandoff(reopened, target),
            openedBusinessSourceWallet = true)
    }

    fun acknowledgeBusinessSourceWallet() {
        state.value = state.value.copy(openedBusinessSourceWallet = false)
    }

    private fun payoutWallet(batch: BusinessBatch, page: BusinessPage): SharedWallet {
        val session = device ?: throw WalletFlowError("Open the source wallet on a signing device.")
        val origin = BusinessClient(client, endpoint(session.relayAddress)).origin
        require(session.fileSetup == null && session.group == batch.wallet && page.origin == origin &&
            session.local.has("keyPackage")) { "Open the source wallet on its signing connection." }
        return session
    }

    fun moreBusinessRecipients() = businessAction {
        state.value = state.value.copy(business = checkNotNull(business).moreRecipients(checkNotNull(state.value.business)))
    }

    fun proposeBusinessRecipient(current: BusinessRecipientRecord?, destination: BusinessDestination) = recipientAction {
        controller, page -> controller.proposeRecipient(page, current, destination)
    }

    fun approveBusinessRecipient(shown: BusinessRecipientRecord) = recipientAction {
        controller, page -> controller.approveRecipient(page, shown)
    }

    private fun recipientAction(block: suspend (BusinessWorkspace, BusinessPage) -> BusinessPage) = businessAction {
        val page = checkNotNull(state.value.business)
        val controller = checkNotNull(business)
        state.value = state.value.copy(business = page.copy(notice = null))
        try {
            state.value = state.value.copy(business = block(controller, page))
        } catch (error: BusinessServiceError) {
            if (error.code == "record_changed") {
                val scope = checkNotNull(page.snapshot)
                state.value = state.value.copy(business = controller.select(page, scope.id, BusinessSection.Recipients, page.walletId))
            }
            throw error
        }
    }

    fun moreBusinessAccounting() = businessAction {
        state.value = state.value.copy(business = checkNotNull(business).moreAccountingBatches(checkNotNull(state.value.business)))
    }

    fun previewBusinessExport(scope: BusinessExportScope) = businessAction {
        val page = checkNotNull(state.value.business)
        state.value = state.value.copy(business = page.copy(accounting = page.accounting?.copy(preview = null)))
        state.value = state.value.copy(business = checkNotNull(business).previewExport(page, scope))
    }

    fun saveBusinessExport(uri: Uri, preview: BusinessExportPreview) = businessAction {
        val page = checkNotNull(state.value.business)
        val csv = try {
            checkNotNull(business).downloadExport(page, preview)
        } catch (error: BusinessServiceError) {
            if (error.code == "review_expired") {
                state.value = state.value.copy(business = page.copy(accounting = page.accounting?.copy(preview = null)))
                throw WalletFlowError("The records changed or the review expired. Preview the export again.")
            }
            throw error
        }
        writeBusinessAccountingCsv(getApplication<Application>().contentResolver, uri, csv)
        state.value = state.value.copy(business = page.copy(notice = "Accounting CSV saved."))
    }

    fun openBusinessAnnotation(item: BusinessAccountingItem) = businessAction {
        state.value = state.value.copy(business = checkNotNull(business).openAnnotation(checkNotNull(state.value.business), item))
    }

    fun saveBusinessAnnotation(expected: BusinessAnnotation, category: String, reference: String) = businessAction {
        val page = checkNotNull(state.value.business)
        val controller = checkNotNull(business)
        try {
            state.value = state.value.copy(business = controller.saveAnnotation(page, expected, category, reference))
        } catch (error: BusinessServiceError) {
            if (error.code == "annotation_changed") {
                state.value = state.value.copy(business = controller.openAnnotation(page, expected.item))
                throw WalletFlowError("Another edit was saved. Review the current category and reference.")
            }
            throw error
        }
    }

    fun closeBusinessAnnotation() {
        if (!state.value.busy) {
            val page = state.value.business
            state.value = state.value.copy(business = page?.copy(accounting = page.accounting?.copy(annotation = null)))
        }
    }

    fun sendBusinessSupport(request: BusinessSupportRequest) = businessAction {
        state.value = state.value.copy(business = checkNotNull(business).sendSupport(checkNotNull(state.value.business), request))
    }

    fun prepareBusinessBackup(passphrase: String) = businessAction {
        state.value = state.value.copy(businessBackup = checkNotNull(business).backup(passphrase))
    }

    fun clearBusinessBackup() {
        if (!state.value.busy) state.value = state.value.copy(businessBackup = null)
    }

    fun clearBusinessShare() {
        if (!state.value.busy) state.value = state.value.copy(businessShare = null)
    }

    fun closeBusiness() {
        if (state.value.busy) return
        business = null
        state.value = state.value.copy(business = null, businessShare = null, businessBackup = null, error = null)
    }

    suspend fun businessTorReaderOffered(scope: String): Boolean {
        val controller = business ?: return false
        if (tor != null || businessTorReaderOrigin(controller.client.origin) == null) return false
        return controller.client.torAccessOffered(scope)
    }

    fun businessTorAccessRequest(scope: String): Request {
        val controller = business
        if (tor != null || controller == null || state.value.business?.snapshot?.id != scope) {
            throw WalletFlowError("Reopen the reader from the unlocked Business treasury.")
        }
        return controller.torAccessRequest(scope)
    }

    private suspend fun openBusinessWorkspace(form: WalletForm, recovery: JSONObject? = null) {
        require(tor == null) { "Open the standard wallet to use Business services." }
        val session = device
        require(session?.fileSetup == null) { "Open an online wallet session to use Business services." }
        val server = endpoint(session?.relayAddress ?: form.relayUrl.ifBlank { WalletNetwork.defaultRelay })
        val password = session?.relayPassword ?: form.password
        val service = BusinessClient(client, server, password)
        val controller = BusinessWorkspace(service, { library.businessProfile(service.origin) },
            { library.saveBusinessProfile(service.origin, it) })
        business = controller
        state.value = state.value.copy(business = BusinessPage(service.origin), businessShare = null, businessBackup = null)
        val page = if (recovery == null) controller.open() else controller.restore(recovery)
        state.value = state.value.copy(business = page)
    }

    private fun businessAction(block: suspend () -> Unit) = act {
        try {
            block()
        } catch (error: BusinessServiceError) {
            if (error.status in setOf(401, 403, 404) || error.status >= 500) {
                state.value = state.value.copy(business = state.value.business?.copy(snapshot = null, team = null,
                    treasury = null, expenses = null, billing = null, accounting = null, recipientBook = null, batches = null,
                    unavailable = true), businessShare = null, businessBackup = null,
                    draft = state.value.draft.takeIf { state.value.businessZecDraft == null }, businessZecDraft = null,
                    privateSolanaDraft = state.value.privateSolanaDraft?.takeIf { it.business == null })
            }
            throw WalletFlowError(error.message ?: "The Business service could not complete this request.")
        }
    }

    fun reviewInvitation(form: WalletForm) = act {
        val invite = parseWalletInvite(form.invite)
        validateNamespace(invite)
        require(!library.hasContact(invite.group)) { "This link belongs to a saved contact chat." }
        val relay = walletRelayAddress(form, invite.relay)
        walletRelay(relay, invite.group, invite.secret, form.password).use { store ->
            store.awaitSnapshot()
            val root = store.snapshot()[""] ?: throw WalletFlowError("The invitation's wallet was not found.")
            val rules = WalletRules.from(root)
            verifyTorRules(rules)
            state.value = state.value.copy(invitation = InviteDetails(root.displayWalletName(), rules,
                invite.group, relay.toString()))
        }
    }

    fun openSaved(id: String) = act {
        val record = library.record(id) ?: throw WalletFlowError("This wallet is no longer saved.")
        val individual = record.individualSetup()
        if (individual != null && (!individual.started ||
                individual.claim == IndividualClaim.Reserved && record.opt("creating") == true)) {
            closeSession()
            reserveIndividualWallet(record, openWhenReady = individual.started)
            return@act
        }
        if (record.businessWalletCreation()?.attached == false) {
            resumeBusinessWallet(record)
            return@act
        }
        if (state.value.started) closeToLibrary() else closeSession()
        openSession(record)
    }

    fun showWallets() = act { closeToLibrary() }

    private fun closeToLibrary() {
        closeSession()
        state.value = WalletPage(loading = false, wallets = connectedWallets(), busy = true,
            protection = state.value.protection, setupProtectionSkipped = state.value.setupProtectionSkipped,
            contacts = savedContacts(), unreadWallets = state.value.unreadWallets)
    }

    fun reorderSavedWallets(previous: List<String>, order: List<String>) = act {
        val eligible = connectedWallets().filter { it.canSwitchDirectly }.map { it.id }
        require(eligible == previous) { "The saved wallet list changed. Reopen it and try again." }
        library.reorderWallets(previous, order)
        state.value = state.value.copy(wallets = connectedWallets())
    }

    fun reloadWebsiteAccess() = act {
        val id = state.value.walletGroup ?: return@act
        if (tor == null && state.value.protection != DeviceProtection.Locked) {
            state.value = state.value.copy(websiteAccess = readWebsiteAccess(id))
        }
    }

    suspend fun beginWebsiteWalletSetup(request: WebsiteConnectionRequest, stillCurrent: () -> Boolean): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val page = state.value
                if (request.method != WebsiteRequestMethod.Connect || !isWebsiteOrigin(request.origin) ||
                    tor != null || page.loading || page.busy || page.pairedZcash ||
                    page.protection == DeviceProtection.Locked || page.websiteWalletSetup != null ||
                    page.individualCheckout != null || !stillCurrent()) return@withLock false
                val rules = if (page.started) page.rules.copy(network = WalletNetwork.Mainnet)
                    else WalletRules(3, 2, WalletNetwork.Mainnet)
                closeToLibrary()
                state.value = state.value.copy(websiteWalletSetup = WebsiteWalletSetup(request.origin, rules), busy = false)
                true
            }
        }

    fun cancelWebsiteWalletSetup() {
        if (!state.value.busy && !state.value.started) {
            state.value = state.value.copy(websiteWalletSetup = null)
        }
    }

    fun revokeWebsiteAccess(grant: WebsiteGrant) = act {
        require(tor == null && device?.group == grant.walletId && state.value.walletGroup == grant.walletId &&
            state.value.protection != DeviceProtection.Locked) { "Open the wallet that granted this permission." }
        val grants = library.revokeWebsiteAccess(grant)
        state.value = state.value.copy(websiteAccess = state.value.websiteAccess.copy(grants = grants))
    }

    suspend fun applyWebsiteReview(review: WebsiteConnectionReview, currentBrowser: (WalletPage) -> Boolean): Result<Unit> =
        withWebsiteWallet(review, currentBrowser) {
            val access = updateWebsiteReview(review)
            state.value = state.value.copy(websiteAccess = state.value.websiteAccess.copy(grants = access))
        }

    suspend fun prepareWebsiteTransfer(review: WebsiteConnectionReview, currentBrowser: (WalletPage) -> Boolean) =
        withWebsiteWallet(review, currentBrowser) {
            require(review.method == WebsiteRequestMethod.PrepareTransfer)
            val grant = websitePaymentGrant(review)
            val controller = solanaController()
            val draft = controller.prepare(checkNotNull(review.request.transfer))
            requireWebsiteWallet(review, currentBrowser)
            controller.websiteTransfers.prepare(grant, draft)
        }

    suspend fun reviewWebsitePayment(review: WebsiteConnectionReview, currentBrowser: (WalletPage) -> Boolean) =
        withWebsiteWallet(review, currentBrowser) {
            require(review.method == WebsiteRequestMethod.SignAndSend)
            val grant = websitePaymentGrant(review)
            val controller = solanaController()
            val draft = controller.websiteTransfers.review(grant, checkNotNull(review.request.transaction))
            controller.checkWebsiteDraft(draft)
            requireWebsiteWallet(review, currentBrowser)
            WebsitePaymentReview(review, draft, grant)
        }

    suspend fun proposeWebsitePayment(payment: WebsitePaymentReview, currentBrowser: (WalletPage) -> Boolean) =
        withWebsiteWallet(payment.connection, currentBrowser) {
            val review = payment.connection
            require(review.method == WebsiteRequestMethod.SignAndSend)
            val grant = websitePaymentGrant(review)
            require(grant == payment.grant) { "The website permission changed. Prepare and review this payment again." }
            val transaction = checkNotNull(review.request.transaction)
            val controller = solanaController()
            val draft = controller.websiteTransfers.claim(grant, transaction, payment.draft)
            controller.publish(draft) {
                requireWebsiteWallet(review, currentBrowser)
                controller.websiteTransfers.requireLiveClaim(grant, transaction, draft)
            }
            nextSolanaPaymentCheck = 0L
            // Listing can need relay or chain data. The proposal is already created.
            WebsitePaymentProposal(draft.id, grant)
        }

    private suspend fun <T> withWebsiteWallet(review: WebsiteConnectionReview,
        currentBrowser: (WalletPage) -> Boolean, work: suspend () -> T,
    ): Result<T> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                try {
                    requireWebsiteWallet(review, currentBrowser)
                    Result.success(work())
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
        }

    private fun requireWebsiteWallet(review: WebsiteConnectionReview, currentBrowser: (WalletPage) -> Boolean) {
        val page = state.value
        require(tor == null && device?.group == review.walletId && checkedWallet != null &&
            page.matchesWebsiteReview(review) && currentBrowser(page)) {
            "The website session or wallet account changed."
        }
    }

    private fun websitePaymentGrant(review: WebsiteConnectionReview): WebsiteGrant = library.websiteAccess(review.walletId)
        .firstOrNull { it.origin == review.origin && it.address == review.address }
        ?: throw WalletFlowError("Connect this website to the selected wallet again.")

    private fun updateWebsiteReview(review: WebsiteConnectionReview): List<WebsiteGrant> {
        require(review.method in setOf(WebsiteRequestMethod.Connect, WebsiteRequestMethod.Disconnect))
        if (review.method == WebsiteRequestMethod.Connect) {
            return library.grantWebsiteAccess(WebsiteGrant(review.walletId, review.origin, review.address, nowMillis()))
        }
        val existing = library.websiteAccess(review.walletId)
        val match = existing.firstOrNull { it.origin == review.origin && it.address == review.address }
        return if (match == null) existing else library.revokeWebsiteAccess(match)
    }

    private fun readWebsiteAccess(id: String): WebsiteAccess =
        runCatching { library.websiteAccessState(id) }.getOrElse { WebsiteAccess(unavailable = true) }

    fun clearInvitationReview() {
        state.value = state.value.copy(invitation = null, error = null)
    }

    fun clearPaymentDraft() {
        state.value = state.value.copy(draft = null, businessZecDraft = null, openedTrackedPayment = null, error = null)
    }

    fun loadWalletSetupOffer(form: WalletForm) = act {
        val offer = try {
            readWalletSetupOffer(BusinessClient(client, walletRelayAddress(form, null), form.password))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val needsPassword = error is BusinessServiceError && error.status == 401
            val text = if (needsPassword) "Enter the preview password for this server to continue."
                else if (error is BusinessServiceError) error.message else message(error)
            WalletSetupOffer(error = text, needsPassword = needsPassword)
        }
        state.value = state.value.copy(setupOffer = offer)
    }

    private suspend fun readWalletSetupOffer(service: BusinessClient): WalletSetupOffer = try {
        WalletSetupOffer.read(service.campaign())
    } catch (error: BusinessServiceError) {
        if (error.code == "plans_unavailable" || error.status == 404) WalletSetupOffer(legacy = true) else throw error
    }

    fun start(form: WalletForm, reviewedOffer: WalletSetupOffer? = null) = act {
        require(device == null) { "Return to your wallets before opening another." }
        require(state.value.setupProtectionReady) { "Choose how to protect this device before continuing." }
        val signer = form.signerName.trim()
        require(signer.isNotEmpty() && signer.length <= 48) { "Enter a signer name up to 48 characters." }
        val invite = form.invite.takeIf { it.isNotBlank() }?.let(::parseWalletInvite)
        val website = state.value.websiteWalletSetup
        require(website == null || (invite == null && !isTorWallet && form.rules.network == WalletNetwork.Mainnet)) {
            "Create the separate website wallet on Mainnet."
        }
        invite?.let(::validateNamespace)
        val rule = if (invite == null) form.rules
            else state.value.invitation?.rules ?: throw WalletFlowError("Review the invitation before joining.")
        verifyTorRules(rule)
        val relay = walletRelayAddress(form, invite?.relay)
        val chain = walletChainAddress(form, rule)
        verifySeparation(relay, chain)
        val offer = if (invite == null && !isTorWallet) readWalletSetupOffer(BusinessClient(client, relay, form.password)) else null
        if (offer != null && (reviewedOffer?.price != offer.price || form.addPro && !offer.billingReady ||
                !offer.legacy && offer.price != "0" && !offer.billingReady)) {
            state.value = state.value.copy(setupOffer = offer)
            throw WalletFlowError("Review the current wallet price and billing availability before continuing.")
        }
        if (invite == null && !isTorWallet && library.wallets().any { it.individualPending }) {
            throw WalletFlowError("Resume the saved wallet setup before starting another.")
        }
        val solanaRpc = if (tor == null) customSolanaRpc(relay, form.solanaUrl) else null
        val key = invite?.secret ?: randomBytes(32).base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(key))
        require(library.record(group) == null) { "This wallet is already saved on this device." }
        require(!library.hasContact(group)) { "This link belongs to a saved contact chat." }
        val walletName = if (invite == null) form.walletName.trim()
            else state.value.invitation?.walletName.orEmpty()
        require(walletName.isNotEmpty() && walletName.length <= 64) { "Enter a wallet name up to 64 characters." }
        LightWallet(client, chain, rule.network).verifyNetwork()
        walletRelay(relay, group, key, form.password).use { store ->
            store.awaitSnapshot()
            if (invite != null) verifyInvitation(store, group, relay, rule, walletName)
        }
        val local = newSigner(signer)
        if (!isTorWallet) local.put(walletSetupCompletionField, true)
        if (solanaRpc != null) local.put("solanaRpc", solanaRpc)
        if (offer != null && !offer.legacy) {
            val draft = IndividualSetup(randomBytes(16).hex(), checkNotNull(offer.price), form.addPro)
            local.put(individualCreationField, draft.store())
        }
        val record = doc("group" to group, "key" to key, "seat" to if (invite == null) 1 else 0,
            "creating" to (invite == null), "walletName" to walletName, "relayUrl" to relay.toString(),
            "chainUrl" to chain.toString(), "password" to savedRelayPassword(form), "local" to local,
            "rules" to rule.writeTo(JSONObject()), "pins" to JSONObject())
        website?.let { record.reserveForWebsite(it.origin) }
        library.save(record)
        if (record.individualSetup() != null) reserveIndividualWallet(record, openWhenReady = true)
        else openSession(record)
    }

    fun createReplacementWallet(sourceId: String, form: WalletForm) = act {
        val source = replacementSession(sourceId)
        require(state.value.setupProtectionReady) { "Choose how to protect this device before continuing." }
        require(form.rules.network == source.rules.network) { "The replacement uses the original wallet’s network." }
        require(library.pendingReplacement(sourceId) == null) { "Resume the saved replacement wallet first." }
        source.relay.awaitSnapshot()
        require(checkNotNull(source.relay.observeRoot().first).replacementId() == null) { "This wallet already has a replacement." }
        val name = form.walletName.trim()
        val signer = form.signerName.trim()
        require(name.length in 1..64 && signer.length in 1..48) { "Enter the new wallet name and this device’s label." }
        val original = checkNotNull(library.record(sourceId))
        val key = randomBytes(32).base64Url()
        val id = RelayAuth.namespace(RelayAuth.credential(key))
        require(library.record(id) == null && !library.hasContact(id)) { "Create a fresh replacement wallet." }
        val local = newSigner(signer).put(walletSetupCompletionField, true)
        val record = doc("group" to id, "key" to key, "seat" to 1, "creating" to true,
            "walletName" to name, "relayUrl" to source.relayAddress, "chainUrl" to original.getString("chainUrl"),
            "password" to source.relayPassword, "local" to local, "pins" to doc(), "rules" to form.rules.writeTo(doc()))
            .prepareReplacementLink(sourceId)
        library.save(record)
        state.value = state.value.copy(pendingReplacement = PendingWalletReplacement(id, name), wallets = connectedWallets())
        finishReplacementSetup(source, record)
    }

    fun resumeReplacementWallet(sourceId: String, targetId: String) = act {
        val source = replacementSession(sourceId)
        val saved = library.pendingReplacement(sourceId)?.takeIf { it.text("group") == targetId }
            ?: throw WalletFlowError("The saved replacement setup changed. Refresh and review it again.")
        finishReplacementSetup(source, saved)
    }

    fun cancelReplacementWallet(sourceId: String, targetId: String) = act {
        val source = replacementSession(sourceId)
        val verified = refreshWallet(source)
        val pending = library.pendingReplacement(sourceId)?.takeIf { it.text("group") == targetId }
        if (source.relay.observeRoot().first?.replacementId() == targetId) {
            cancelWalletReplacement(source, targetId) { records ->
                checkNotNull(payments).items(records, verified).any { it.review.replacementId == targetId && it.pending }
            }
        } else require(pending != null) { "The replacement wallet link changed. Refresh and review it again." }
        pending?.let {
            library.save(it.finishReplacementLink())
            state.value = state.value.copy(pendingReplacement = null)
        }
        refresh(source)
    }

    private fun replacementSession(expected: String): SharedWallet {
        val current = checkNotNull(device)
        require(current.group == expected && tor == null && current.fileSetup == null && checkedWallet != null &&
            current.index in current.rules.seats) { "Open the verified original wallet before changing devices." }
        return current
    }

    private suspend fun finishReplacementSetup(source: SharedWallet, saved: JSONObject) {
        val target = SharedWallet(library::save, saved, client, endpoint(saved.getString("relayUrl")))
        try {
            linkWalletReplacement(source, target)
        } finally {
            target.relay.close()
        }
        val linked = saved.finishReplacementLink()
        library.save(linked)
        closeSession()
        openSession(linked)
    }

    private fun individualPlanService(record: JSONObject) = BusinessClient(client,
        endpoint(record.getString("relayUrl")), record.getString("password"))

    private fun writeIndividualDraft(record: JSONObject, draft: IndividualSetup) {
        record.getJSONObject("local").put(individualCreationField, draft.store())
        library.save(record)
    }

    private fun checkout(record: JSONObject, model: IndividualWalletPlan, draft: IndividualSetup) =
        IndividualCheckout(record.getString("group"), record.getString("walletName"), draft.price, model.invoice(draft))

    private suspend fun reserveIndividualWallet(record: JSONObject, openWhenReady: Boolean) {
        val draft = checkNotNull(record.individualSetup())
        val service = individualPlanService(record)
        val model = IndividualWalletPlan(service, library.messagingPlanIdentity(), record.getString("group"))
        val original = checkout(record, model, draft)
        state.value = state.value.copy(individualCheckout = original, wallets = connectedWallets())
        val next = try {
            model.reserve(draft)
        } catch (error: BusinessServiceError) {
            val current = if (error.code == "price_changed" && draft.invoice == null) readWalletSetupOffer(service) else null
            state.value = state.value.copy(individualCheckout = original.copy(updatedOffer = current, error = error.message))
            return
        }
        writeIndividualDraft(record, next)
        state.value = state.value.copy(individualCheckout = checkout(record, model, next).copy(authorized = next.claim.canOpen))
        if (openWhenReady && next.claim.canOpen) openReservedWallet(record, next)
    }

    fun retryIndividualWallet(reviewedPrice: String?) = act {
        val view = checkNotNull(state.value.individualCheckout)
        val record = checkNotNull(library.record(view.wallet))
        val draft = checkNotNull(record.individualSetup())
        if (reviewedPrice != null) {
            val offer = checkNotNull(view.updatedOffer)
            require(draft.invoice == null && reviewedPrice == offer.price && (reviewedPrice == "0" || offer.billingReady))
            writeIndividualDraft(record, draft.copy(price = reviewedPrice, claim = IndividualClaim.Draft, started = false))
        }
        reserveIndividualWallet(record, openWhenReady = false)
    }

    fun checkIndividualWalletReceipt(reference: String) = act {
        val view = checkNotNull(state.value.individualCheckout)
        val record = checkNotNull(library.record(view.wallet))
        val draft = checkNotNull(record.individualSetup())
        val model = IndividualWalletPlan(individualPlanService(record), library.messagingPlanIdentity(), view.wallet)
        model.checkReceipt(draft, reference) { saved ->
            writeIndividualDraft(record, saved)
            state.value = state.value.copy(individualCheckout = checkout(record, model, saved).copy(authorized = saved.claim.canOpen))
        }
    }

    fun continueIndividualWallet() = act {
        val view = checkNotNull(state.value.individualCheckout)
        val record = checkNotNull(library.record(view.wallet))
        val draft = checkNotNull(record.individualSetup())
        require(state.value.setupProtectionReady) { "Choose how to protect this device before continuing." }
        if (draft.claim == IndividualClaim.Reserved) {
            reserveIndividualWallet(record, openWhenReady = true)
        } else openReservedWallet(record, draft)
    }

    fun closeIndividualCheckout() {
        if (!state.value.busy) state.value = state.value.copy(individualCheckout = null, websiteWalletSetup = null, error = null)
    }

    private fun openReservedWallet(record: JSONObject, draft: IndividualSetup) {
        check(draft.claim.canOpen)
        writeIndividualDraft(record, draft.copy(started = true))
        openSession(record)
    }

    private fun connectedWallets(): List<SavedWallet> = library.wallets().filter { wallet ->
        tor == null || library.record(wallet.id)?.text("relayUrl") == tor.relay.toString()
    }

    private fun verifyTorRules(rules: WalletRules) {
        require(tor == null || rules.network == tor.mode.network) { "Use a wallet on this Tor session’s network." }
    }

    private fun walletRelayAddress(form: WalletForm, hint: String?): HttpUrl {
        val route = tor
        if (route == null) {
            val requested = endpoint(form.relayUrl.ifBlank { hint ?: WalletNetwork.defaultRelay })
            require(!torWalletPage(requested.encodedPath) &&
                hint?.toHttpUrlOrNull()?.encodedPath?.let(::torWalletPage) != true) {
                "Open Tor wallet before using this invitation or recovery file."
            }
            return requested
        }
        require(hint == null || torRelayOrigin(hint) == route.relay) {
            "This wallet uses a different Tor relay. Reconnect using the address in the invitation or recovery file."
        }
        return route.relay
    }

    private fun walletChainAddress(form: WalletForm, rules: WalletRules): HttpUrl =
        endpoint(if (tor == null) form.chainUrl.ifBlank { rules.network.defaultChain } else rules.network.defaultChain)

    private fun savedRelayPassword(form: WalletForm): String = if (tor == null) form.password else ""

    private fun walletRelay(relay: HttpUrl, group: String, key: String, password: String) =
        WalletRelay(client, relay, group, key, if (tor == null) password else torPassword, tor)

    fun startBusinessWallet(form: WalletForm) = businessAction {
        require(state.value.setupProtectionReady) { "Choose how to protect this device before continuing." }
        require(form.rules.approvals >= 2) { "A Business wallet needs at least two approvals." }
        val selected = checkNotNull(state.value.business)
        val scope = selected.snapshot ?: throw WalletFlowError("Refresh Business access before creating a wallet.")
        val session = device
        val relay = endpoint(session?.relayAddress ?: form.relayUrl.ifBlank { WalletNetwork.defaultRelay })
        val service = BusinessClient(client, relay, session?.relayPassword ?: form.password)
        require(service.origin == selected.origin) { "Open the Business workspace on the selected connection." }
        val pending = library.wallets().firstOrNull {
            it.businessCreation?.let { plan -> !plan.attached && plan.scope == scope.id && plan.origin == service.origin } == true
        }
        if (pending != null) {
            val saved = checkNotNull(library.record(pending.id))
            require(pending.name == form.walletName.trim() && pending.rules == form.rules &&
                saved.getJSONObject("local").text("signerName") == form.signerName.trim()) {
                "Resume the saved Business wallet before starting another setup."
            }
            resumeBusinessWallet(saved)
        } else {
            createBusinessWallet(form, relay, session?.relayPassword ?: form.password, scope.id)
        }
    }

    private suspend fun createBusinessWallet(form: WalletForm, relay: HttpUrl, password: String, scope: String) {
        val name = form.walletName.trim()
        val signer = form.signerName.trim()
        require(name.length in 1..64 && name.none { it in '\u0000'..'\u001f' || it == '\u007f' ||
            it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }) { "Enter a wallet name up to 64 characters." }
        require(signer.length in 1..48) { "Enter a signer name up to 48 characters." }
        val chain = endpoint(form.chainUrl.ifBlank { form.rules.network.defaultChain })
        verifySeparation(relay, chain)
        val solana = customSolanaRpc(relay, form.solanaUrl)
        val plan = checkNotNull(business).newWalletPlan(scope)
        val key = randomBytes(32).base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(key))
        require(library.record(group) == null && !library.hasContact(group)) { "Start the wallet setup again." }
        val local = newSigner(signer).put(businessWalletSetupField, plan.encode())
            .put(walletSetupCompletionField, true)
        solana?.let { local.put("solanaRpc", it) }
        val record = doc("group" to group, "key" to key, "seat" to 1, "creating" to true, "walletName" to name,
            "relayUrl" to relay.toString(), "chainUrl" to chain.toString(), "password" to password,
            "rules" to form.rules.writeTo(JSONObject()), "local" to local, "pins" to JSONObject())
        library.save(record)
        state.value = state.value.copy(wallets = library.wallets())
        resumeBusinessWallet(record)
    }

    private suspend fun resumeBusinessWallet(record: JSONObject) {
        val plan = checkNotNull(record.businessWalletCreation())
        val relay = endpoint(record.getString("relayUrl"))
        val service = BusinessClient(client, relay, record.getString("password"))
        val profile = library.businessProfile(service.origin) ?: throw WalletFlowError("Restore Business access on this connection.")
        require(plan.origin == service.origin && plan.scope in profile.businesses && plan.actor == profile.identity.publicKey) {
            "Restore the Business identity for this saved setup."
        }
        val wallet = SharedWallet(library::save, record, client, relay)
        try {
            val chain = endpoint(record.getString("chainUrl"))
            verifySeparation(relay, chain)
            val light = LightWallet(client, chain, wallet.rules.network)
            light.verifyNetwork()
            BusinessWalletSetup(service, profile.identity).finish(wallet, WalletSetup(wallet, light::height), plan)
        } catch (error: BusinessServiceError) {
            throw WalletFlowError(error.message ?: "Business confirmation is pending. Reopen this wallet to retry.")
        } finally {
            wallet.relay.close()
        }
        val completed = checkNotNull(library.record(wallet.group))
        closeSession()
        openSession(completed, businessSetupCompleted = true)
    }

    fun startFileSetup(name: String, signerName: String, link: String?) = act {
        require(device == null) { "Return to your wallets before opening another." }
        require(state.value.setupProtectionReady) { "Choose how to protect this device before continuing." }
        val invite = link?.let(FileWalletSetup::parseInvitation)
        val key = invite?.secret ?: randomBytes(32).base64Url()
        val group = invite?.group ?: RelayAuth.namespace(RelayAuth.credential(key))
        require(library.record(group) == null) { "This wallet is already saved on this device." }
        require(!library.hasContact(group)) { "This link belongs to a saved contact chat." }
        val title = if (invite != null) "Shared wallet" else name.trim()
        require(title.isNotEmpty() && title.length <= 64) { "Enter a wallet name up to 64 characters." }
        val signer = signerName.trim()
        require(signer.isNotEmpty() && signer.length <= 48) { "Enter a signer name up to 48 characters." }
        val local = newSigner(signer).put(FileWalletSetup.storage, FileWalletSetup.enroll(invite?.creator.orEmpty()))
        val record = doc("group" to group, "key" to key, "seat" to if (invite == null) 1 else 2,
            "creating" to (invite == null), "walletName" to title, "relayUrl" to WalletNetwork.defaultRelay,
            "password" to "", "local" to local, "rules" to FileWalletSetup.rules.writeTo(JSONObject()),
            "pins" to JSONObject())
        library.save(record)
        openSession(record)
    }

    fun importFileSetup(uri: Uri) = act {
        val session = checkNotNull(device)
        val files = checkNotNull(session.fileSetup)
        val source = getApplication<Application>().contentResolver.openInputStream(uri)
            ?: throw WalletFlowError("The setup file could not be opened.")
        val data = source.use { it.readNBytes(FileWalletSetup.maxPacket + 1) }
        require(data.size <= FileWalletSetup.maxPacket) { "This setup file is too large." }
        val added = files.importPacket(data.decodeToString(throwOnInvalidSequence = true))
        refreshFileSetup(session)
        state.value = state.value.copy(fileSetupStatus = if (added > 0) "Imported the other device’s progress."
            else "This progress was already imported.")
    }

    fun exportFileSetup(uri: Uri) = act {
        val files = checkNotNull(checkNotNull(device).fileSetup)
        val packet = files.exportPacket()
        val target = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
            ?: throw WalletFlowError("The setup file could not be saved.")
        target.use { it.write(packet.encodeToByteArray()) }
        state.value = state.value.copy(fileSetupStatus = "Setup file saved. Send it to the other device.")
    }

    fun transferFileSetup(direction: FileTransferDirection) {
        if (state.value.busy || state.value.fileSetup?.restored != false) return
        state.value = state.value.copy(busy = true, error = null, fileSetupStatus = null,
            fileSetupTor = FileTorProgress(direction, TorCheckStep.Connect))
        fileTransfer = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(Dispatchers.IO) {
                    mutex.withLock {
                        if (state.value.pairedZcash) exchangePairedPacket(direction) else exchangeSetupPacket(direction)
                    }
                }
            } catch (_: TimeoutCancellationException) {
                state.value = state.value.copy(fileSetupStatus = "The Tor transfer timed out. Retry or exchange the file manually.")
            } catch (error: CancellationException) {
                state.value = state.value.copy(fileSetupStatus = "Tor transfer canceled.")
                throw error
            } catch (error: Exception) {
                state.value = state.value.copy(fileSetupStatus = message(error))
            } finally {
                state.value = state.value.copy(fileSetupTor = null, busy = false)
            }
        }
    }

    private suspend fun exchangeSetupPacket(direction: FileTransferDirection) {
        val session = checkNotNull(device)
        val files = checkNotNull(session.fileSetup)
        val sending = direction == FileTransferDirection.Send
        val writer = if (sending) session.index else 3 - session.index
        val path = RelayAuth.fileCarrierPath(session.groupSecret, session.group, writer)
        val outbound = if (sending) files.exportPacket() else null
        val received = TorReader(getApplication<Application>()).exchangeFile(path, outbound,
            FileWalletSetup.maxPacket) { step ->
            state.value = state.value.copy(fileSetupTor = FileTorProgress(direction, step))
        }
        currentCoroutineContext().ensureActive()
        val status = if (sending) "Setup file sent. Import the other phone’s next update to confirm its progress."
        else {
            val added = files.importPacket(checkNotNull(received))
            refreshFileSetup(session)
            if (added > 0) "Imported the other phone’s setup progress." else "This progress was already imported."
        }
        state.value = state.value.copy(fileSetupStatus = status)
    }

    fun cancelFileSetupTransfer() {
        fileTransfer?.cancel()
    }

    fun openPairedZcash() = act {
        val session = checkNotNull(device)
        check(pairedRoute == null)
        checkNotNull(session.fileSetup).operatingPeerKey()
        val reader = TorReader(getApplication<Application>())
        try {
            val route = reader.openPairedZcash { step -> state.value = state.value.copy(pairedConnecting = step) }
            val journal = session.openPairedUpdates()
            val scanner = ChainScan(session.group, route.lightWallet,
                { session.local.text("chainSnapshot") }, { session.saveLocal("chainSnapshot" to it) })
            pairedReader = reader
            pairedRoute = route
            pairedJournal = journal
            chain = scanner
            payments = WalletPayments(session, scanner, route.lightWallet)
            val book = runCatching { library.recipients() }
            val savedDraft = runCatching { library.zcashSendDraft(session.group, nowMillis()) }
            state.value = state.value.copy(pairedZcash = true, fileSetupStatus = null,
                walletGroup = session.group, walletSigningSeat = session.index,
                savedZcashSendDraft = savedDraft.getOrNull(), zcashSendDraftError = sendDraftReadError(savedDraft),
                recipients = book.getOrDefault(emptyList()), recipientBookError = recipientReadError(book))
            poll = viewModelScope.launch(Dispatchers.IO) {
                while (true) {
                    mutex.withLock {
                        if (device === session && walletInForeground && !state.value.busy) {
                            refreshPairedStatus(session)
                        }
                    }
                    val page = state.value
                    val catchingUp = walletInForeground && page.balance != null && page.connectionError == null &&
                        !page.zcashHistoryCurrent && !page.busy
                    delay(if (catchingUp) 150 else 3_000)
                }
            }
        } finally {
            if (pairedReader !== reader) reader.close()
            state.value = state.value.copy(pairedConnecting = null)
        }
    }

    fun closePairedZcash() = act {
        val session = checkNotNull(device)
        check(session.pairedUpdatesOpen)
        poll?.cancel()
        stopPairedZcash()
        state.value = state.value.copy(pairedZcash = false, draft = null, payments = emptyList(), zecSendHolds = emptyList(),
            received = emptyList(), balance = null, zcashHistoryCurrent = false, zcashBalanceAt = null,
            fileSetupStatus = null, connectionError = null, privateSolana = null,
            privateSolanaFunds = null, privateSolanaBalanceAt = null, privateSolanaPrograms = null,
            privateSolanaDeposits = emptyList(), solanaDepositDraft = null, solanaDepositResult = null)
        refreshFileSetup(session)
    }

    fun connectPairedSolana(providerKey: String) = act {
        val session = checkNotNull(device)
        val route = checkNotNull(pairedRoute)
        require(pairedSolana == null)
        val mode = SolanaSetupMode.PrivateMainnet
        val material = checkNotNull(session.local.optJSONObject(mode.storage))
        val identity = verifiedPrivateSolanaKeys(material, session.index, session.rules, session.records(), mode).identity
        pairedSolana = route.openSolana(providerKey)
        state.value = state.value.copy(solanaMode = mode,
            privateSolana = SolanaSetupState("Private Solana connected", privateIdentity = identity))
        listPrivateDeposits(session, identity)
        verifyPairedSolanaPrograms()
        refreshPairedSolanaApprovals(session, identity)
        if (session.canWritePaymentRoot) {
            val pending = privateDraftController().pending()
            if (pending != null) {
                state.value = state.value.copy(privateSolanaRequest = PrivateSolanaRequestStatus.Checking,
                    privateSolanaRequestId = pending.getString("id"))
            }
        }
        readPrivateSolanaBalance()
    }

    fun disconnectPairedSolana() = act {
        stopPairedSolana()
        state.value = state.value.copy(privateSolana = null, privateSolanaFunds = null, privateSolanaBalanceAt = null,
            privateSolanaPrograms = null, privateSolanaDeposits = emptyList(),
            solanaDepositDraft = null, solanaDepositResult = null)
    }

    private fun stopPairedSolana() {
        pairedSolana?.close()
        pairedSolana = null
        privateSolanaBalanceRead?.cancel()
        privateSolanaBalanceRead = null
        nextSolanaDepositCheck = 0L
        nextPrivateRequestCheck = 0L
        nextPrivateReceiptCheck = 0L
        lastPrivateReceiptChecked = null
        privateExecutionProgress.clear()
        state.value = state.value.copy(solanaMode = null, privateSolanaPayments = emptyList(),
            privateSolanaReview = null, privateSolanaProving = null, privateSolanaApprovalError = null,
            privateSolanaDraft = null, privateSolanaRequest = null, privateSolanaRequestId = null,
            privateSolanaReceipts = emptyList(), privateSolanaHistoryRead = false, privateSolanaSendProgress = emptyMap())
    }

    fun checkPairedSolanaPrograms() = act { verifyPairedSolanaPrograms() }

    private fun verifyPairedSolanaPrograms() {
        val route = checkNotNull(pairedSolana)
        state.value = state.value.copy(privateSolanaPrograms = SolanaProgramStatus.Checking)
        val status = try {
            route.verifyPrograms()
            SolanaProgramStatus.Verified
        } catch (_: Exception) {
            SolanaProgramStatus.Unavailable
        }
        state.value = state.value.copy(privateSolanaPrograms = status)
    }

    private fun stopPairedZcash() {
        val reader = pairedReader ?: return
        keepMempool(null)
        nextMempoolRead = 0L
        stopPairedSolana()
        pairedRoute = null
        pairedJournal = null
        pairedReader = null
        reader.close()
        device?.closePairedUpdates()
        chain?.close()
        chain = null
        checkedWallet = null
        payments = null
    }

    fun importPairedUpdate(uri: Uri) = act {
        val source = getApplication<Application>().contentResolver.openInputStream(uri)
            ?: throw WalletFlowError("The wallet update could not be opened.")
        val data = source.use { it.readNBytes(PairedWalletJournal.maxPacket + 1) }
        require(data.size <= PairedWalletJournal.maxPacket) { "This wallet update is too large." }
        receivePairedPacket(data.decodeToString(throwOnInvalidSequence = true))
    }

    fun exportPairedUpdate(uri: Uri) = act {
        val packet = checkNotNull(pairedJournal).exportPacket()
        val sink = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
            ?: throw WalletFlowError("The wallet update could not be saved.")
        sink.use { it.write(packet.encodeToByteArray()) }
        state.value = state.value.copy(fileSetupStatus = "Wallet update saved. Send it to the other device.")
    }

    private suspend fun exchangePairedPacket(direction: FileTransferDirection) {
        val session = checkNotNull(device)
        val route = checkNotNull(pairedRoute)
        require(route.active()) { "Reconnect through Tor or exchange a wallet update file." }
        val sending = direction == FileTransferDirection.Send
        val writer = if (sending) session.index else 3 - session.index
        val path = RelayAuth.fileCarrierPath(session.groupSecret, session.group, writer, walletUpdate = true)
        val packet = if (sending) checkNotNull(pairedJournal).exportPacket() else null
        state.value = state.value.copy(fileSetupTor = FileTorProgress(direction, null))
        val received = route.carrier.exchange(path, packet, PairedWalletJournal.maxPacket)
        currentCoroutineContext().ensureActive()
        if (sending) {
            state.value = state.value.copy(fileSetupStatus = "Wallet update sent. Import the response to continue.")
        } else {
            receivePairedPacket(checkNotNull(received))
        }
    }

    private suspend fun receivePairedPacket(packet: String) {
        val added = checkNotNull(pairedJournal).importPacket(packet)
        state.value = state.value.copy(fileSetupStatus = if (added > 0) "Imported the other phone’s wallet update."
            else "This wallet update was already imported.")
        if (added > 0) refreshPairedStatus(checkNotNull(device))
    }

    private fun verifyInvitation(store: WalletRelay, group: String, relay: HttpUrl, rule: WalletRules, name: String) {
        val root = store.snapshot()[""] ?: throw WalletFlowError("The invitation's wallet was not found.")
        val reviewed = InviteDetails(root.displayWalletName(), WalletRules.from(root), group, relay.toString())
        require(reviewed == state.value.invitation && reviewed.rules == rule && reviewed.walletName == name) {
            "The invitation changed. Go back and review it again."
        }
    }

    private fun newSigner(name: String): JSONObject {
        val (publicKey, privateKey) = SeatSigner.generate()
        val pair = RustEngine.document("boxKeypair")
        return doc("uid" to randomBytes(16).hex(), "signerName" to name, "version" to 3,
            "signPk" to publicKey, "signSk" to privateKey, "boxPk" to pair.getString("pk"), "boxSk" to pair.getString("sk"))
    }

    fun createContact(name: String, form: WalletForm) = act {
        val relay = endpoint(form.relayUrl.ifBlank { WalletNetwork.defaultRelay })
        openContactSession { contacts.create(name, relay, form.password) }
    }

    fun joinContact(link: String, name: String, form: WalletForm) = act {
        val relay = endpoint(form.relayUrl.ifBlank { WalletNetwork.defaultRelay })
        val invite = parseContactInvite(link, relay)
        openContactSession { contacts.join(invite, name, relay, form.password) }
    }

    fun openContact(id: String) = act { openContactSession { mailboxes.openContact(id) } }

    fun openNetworkMessages(form: WalletForm) = act {
        val relay = endpoint(device?.relayAddress ?: form.relayUrl.ifBlank { WalletNetwork.defaultRelay })
        networkMessagePlan = relay to (device?.relayPassword ?: form.password)
        val account = networkMessageAccount.open()
        networkMessageAccount.clearReview()
        state.value = state.value.copy(networkMessages = account, networkMessagesLoaded = true,
            networkMessageAccess = null, networkMessageContact = null, networkMessageReview = null)
        if (account != null) updateNetworkMessageAccess()
    }

    fun createNetworkMessageAccount(network: WalletNetwork) = act {
        state.value = state.value.copy(networkMessages = networkMessageAccount.create(network),
            networkMessagesLoaded = true, networkMessageFunding = null)
        updateNetworkMessageAccess()
    }

    fun restoreNetworkMessageAccount(file: Uri, passphrase: String) = act {
        val restored = networkMessageAccount.restore(openRecoveryFile(file, passphrase))
        state.value = state.value.copy(networkMessages = restored, networkMessagesLoaded = true, networkMessageFunding = null)
        updateNetworkMessageAccess()
    }

    fun refreshNetworkMessageAccess() = act { updateNetworkMessageAccess() }

    private suspend fun updateNetworkMessageAccess(): NetworkMessageAccess {
        val source = networkMessagePlan
        val access = if (source == null) NetworkMessageAccess.Unavailable
            else toolPlans.check(source.first, source.second)
        state.value = state.value.copy(networkMessageAccess = access)
        return access
    }

    private suspend fun requireNetworkMessageAccess() {
        val access = updateNetworkMessageAccess()
        if (access != NetworkMessageAccess.Allowed) throw WalletFlowError(access.hint)
    }

    fun addNetworkMessageContact(name: String, address: String) = act {
        requireNetworkMessageAccess()
        val contact = networkMessageAccount.addContact(name, address)
        state.value = state.value.copy(networkMessages = networkMessageAccount.open(),
            networkMessageContact = contact.contact.index, networkMessageArchive = null)
    }

    fun prepareNetworkMessage(index: Long, text: String) = act {
        requireNetworkMessageAccess()
        val review = networkMessageAccount.prepareMessage(index, text)
        state.value = state.value.copy(networkMessages = networkMessageAccount.open(),
            networkMessageReview = review)
    }

    fun sendNetworkMessage(review: NetworkMessageReview) = act {
        require(state.value.networkMessageReview == review) { "Review the message and fee again." }
        requireNetworkMessageAccess()
        try {
            networkMessageAccount.sendMessage(review)
            state.value = state.value.copy(networkMessagesSent = state.value.networkMessagesSent + 1)
        } finally {
            state.value = state.value.copy(networkMessages = networkMessageAccount.open(), networkMessageReview = null)
        }
    }

    fun clearNetworkMessageReview() = act {
        networkMessageAccount.clearReview()
        state.value = state.value.copy(networkMessageReview = null)
    }

    fun selectNetworkMessageContact(index: Long?) = act {
        networkMessageAccount.clearReview()
        state.value = state.value.copy(networkMessageContact = index, networkMessageReview = null)
    }

    fun refreshNetworkMessages() = act { syncNetworkMessageAccount { walletInForeground } }

    suspend fun pollNetworkMessages(): Boolean = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()[Job]
        mutex.withLock {
            if (state.value.busy || !walletInForeground || state.value.networkMessages == null) return@withLock true
            try {
                syncNetworkMessageAccount { walletInForeground && job?.isActive == true }
                state.value.networkMessages?.scan != "Catching up"
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                true
            }
        }
    }

    private fun syncNetworkMessageAccount(mayRead: () -> Boolean) {
        try {
            val fresh = networkMessageAccount.refresh(mayRead)
            state.value = state.value.copy(networkMessages = fresh)
        } catch (error: Exception) {
            state.value = state.value.copy(networkMessages = state.value.networkMessages?.copy(
                scan = "Unavailable", spendable = null, pending = null))
            throw error
        }
    }

    fun setNetworkMessageMemoReading(enabled: Boolean) = act {
        state.value = state.value.copy(networkMessages = networkMessageAccount.setMemoReading(enabled))
    }

    fun prepareNetworkMessageFunding(amount: String) = act {
        state.value = state.value.copy(networkMessageFunding = networkMessageAccount.fundingRequest(amount))
    }

    fun clearNetworkMessageFunding() {
        state.value = state.value.copy(networkMessageFunding = null)
    }

    fun prepareNetworkMessageArchive(passphrase: String) = act {
        state.value = state.value.copy(networkMessageArchive = networkMessageAccount.backup(passphrase))
    }

    fun saveNetworkMessageArchive(file: Uri) = act {
        val archive = checkNotNull(state.value.networkMessageArchive)
        val output = getApplication<Application>().contentResolver.openOutputStream(file, "wt")
            ?: throw WalletFlowError("The recovery file could not be saved.")
        output.use { it.write(archive.content.encodeToByteArray()) }
        val updated = networkMessageAccount.backupSaved(archive)
        state.value = state.value.copy(networkMessages = updated, networkMessageArchive = null)
    }

    fun clearNetworkMessageArchive() {
        state.value = state.value.copy(networkMessageArchive = null)
    }

    fun removeNetworkMessageAccount() = act {
        networkMessageAccount.remove()
        state.value = state.value.copy(networkMessages = null, networkMessagesLoaded = true,
            networkMessageArchive = null, networkMessageFunding = null, networkMessageAccess = null,
            networkMessageContact = null, networkMessageReview = null)
    }

    fun closeContact() = act { closeContactSession() }

    fun leaveContact(id: String) = act {
        require(state.value.direct?.id == id) { "Open the chat you want to remove." }
        library.removeContact(id)
        mailboxes.removeContact(id)
        closeContactSession()
        state.value = state.value.copy(contacts = savedContacts())
    }

    fun sendContactMessage(text: String) = act {
        val session = checkNotNull(contactSession)
        session.send(text)
        state.value = state.value.copy(directMessagesSent = state.value.directMessagesSent + 1)
        refreshContact(session)
    }

    private suspend fun openContactSession(open: suspend () -> ContactSession) {
        closeContactSession()
        try {
            val session = open()
            mailboxes.retainContact(session.id, session)
            contactSession = session
            refreshContact(session)
        } finally {
            state.value = state.value.copy(contacts = savedContacts())
        }
    }

    private suspend fun refreshContact(session: ContactSession) {
        try {
            val direct = session.read()
            val titles = state.value.contacts.map { contact ->
                if (contact.id == direct.id) contact.copy(title = direct.title) else contact
            }
            state.value = state.value.copy(direct = direct, directError = null, contacts = titles)
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) throw error
            state.value = state.value.copy(directError = "Waiting for the chat relay. Check the connection.")
        } catch (error: Exception) {
            state.value = state.value.copy(directError = message(error))
        }
    }

    private fun savedContacts(): List<ContactSummary> {
        val existing = state.value.contacts.associateBy(ContactSummary::id)
        return library.contacts().map { ContactSummary(it.id, it.title, existing[it.id]?.unread ?: 0) }
    }

    private fun closeContactSession() {
        contactSession = null
        state.value = state.value.copy(direct = null, directError = null)
    }

    private fun canSyncInbox(): Boolean {
        if (tor != null || torWalletVisible || device?.fileSetup != null) return false
        val page = state.value
        return !page.loading && page.protection != DeviceProtection.Locked &&
            (walletInForeground || devicePreferences.settings.value.messageNotifications)
    }

    private fun syncMessageInbox() {
        try {
            val reading = visibleConversation.takeIf { walletInForeground && windowFocused }
            val contactAlerts = syncContactInbox(reading)
            val walletAlerts = syncWalletInbox(reading)
            mailboxes.save()
            val page = state.value
            if (page.contacts.none { it.unread > 0 } && page.unreadWallets.isEmpty()) {
                messageNotifications.clear()
            } else if ((contactAlerts || walletAlerts) && devicePreferences.settings.value.messageNotifications) {
                messageNotifications.show()
            }
        } catch (_: Exception) {
            // Retry inbox updates on the next sync.
        }
    }

    private fun syncContactInbox(reading: String?): Boolean {
        var alert = false
        val page = state.value
        var activeChat = page.direct
        var error = page.directError
        val summaries = page.contacts.map { summary ->
            val active = contactSession?.id == summary.id
            val chat = runCatching { mailboxes.openContact(summary.id).readForInbox() }.getOrNull()
            if (chat == null) {
                if (active) error = "Waiting for the chat relay. Check the connection."
                return@map summary
            }
            if (active) {
                activeChat = chat
                error = null
            }
            val entries = chat.messages.filter(ContactMessage::incoming).map { InboxMessage(it.id, it.at) }
            val snapshot = MessageInboxSnapshot(chat.id, mapOf("dm" to entries))
            val update = mailboxes.observe(snapshot, "dm".takeIf { active && reading == "dm:${summary.id}" })
            alert = alert || update.newUnread
            summary.copy(title = chat.title, unread = update.unread["dm"] ?: 0)
        }
        state.value = state.value.copy(contacts = summaries, direct = activeChat, directError = error)
        return alert
    }

    private fun syncWalletInbox(reading: String?): Boolean {
        val opened = device
        val wanted = state.value.wallets.map(SavedWallet::id).toSet()
        mailboxes.retainWallets(wanted.filterTo(mutableSetOf()) { it != opened?.group })
        val unread = state.value.unreadWallets.filterKeys { it in wanted }.toMutableMap()
        var alert = false
        for (id in wanted) {
            val active = opened?.takeIf { it.group == id }
            val snapshot = runCatching {
                if (active == null) mailboxes.readWallet(id)
                else if (active.relay.ready.value && checkedWallet != null) {
                    messages?.readForInbox(persistRoom = true)
                } else null
            }.getOrNull() ?: continue
            val tracking = thread.takeIf { active != null && contactSession == null }
            val update = mailboxes.observe(snapshot.inbox(id), tracking.takeIf { reading == it })
            unread.remove(id)
            if (update.unread.isNotEmpty()) {
                unread[id] = MessageUnread(update.unread["wallet"] ?: 0, update.unread.filterKeys { it.startsWith("pay:") }
                    .mapKeys { it.key.removePrefix("pay:") })
            }
            alert = alert || update.newUnread
            if (tracking != null) state.value = state.value.copy(
                messages = snapshot.items.filter { it.thread == tracking }, messageError = null)
        }
        state.value = state.value.copy(unreadWallets = unread)
        return alert
    }

    fun openConversation(key: String) = act {
        val session = checkNotNull(device)
        thread = key
        updateMessages(session.records())
    }

    fun closeConversation() = act { clearWalletConversation() }

    private fun clearWalletConversation() {
        thread = null
        state.value = state.value.copy(messages = emptyList(), messageError = null)
    }

    fun sendMessage(text: String) = act {
        val session = checkNotNull(device)
        refreshWallet(session)
        val records = session.records()
        checkNotNull(messages).send(checkNotNull(thread), text, records)
        state.value = state.value.copy(messagesSent = state.value.messagesSent + 1)
        updateMessages(session.records())
    }

    private suspend fun updateMessages(records: WalletRecords) {
        val key = thread ?: return
        try {
            val items = checkNotNull(messages).read(key, records)
            state.value = state.value.copy(messages = items, messageError = null)
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) throw error
            state.value = state.value.copy(messageError = "Waiting for the conversation to connect.")
        } catch (error: Exception) {
            state.value = state.value.copy(messageError = message(error))
        }
    }

    fun prepareRecovery(passphrase: String) = act {
        val session = checkNotNull(device)
        val wallet = if (session.fileSetup == null) refreshWallet(session) else {
            require(state.value.fileSetup?.solana?.privateIdentity != null && state.value.fileSetup?.restored == false) {
                "Finish setup on both devices before saving a recovery file."
            }
            checkNotNull(state.value.setup.wallet)
        }
        require(!mainnetTorSetup || state.value.privateSolana?.privateIdentity != null) {
            "Finish setting up private Solana before saving this device’s recovery file."
        }
        state.value = state.value.copy(recovery = RecoveryFile.export(session, wallet, passphrase))
    }

    fun clearRecovery() {
        state.value = state.value.copy(recovery = null)
    }

    fun loadWalletSecurity() = act {
        val session = checkNotNull(device)
        val verified = recoveryWallet()
        val failed = state.value.security?.reportFailed == true
        val records = runCatching { session.records() }.getOrNull()
        state.value = state.value.copy(security = WalletSecurity(session, verified).read(records, failed))
    }

    fun recordRecoverySaved(export: RecoveryExport) = act {
        require(export == state.value.recovery) { "Open the saved recovery file to check it." }
        val evidence = checkNotNull(export.evidence)
        val session = checkNotNull(device)
        val verified = recoveryWallet()
        val security = WalletSecurity(session, verified)
        security.record(evidence, checked = false)
        state.value = state.value.copy(recovery = null)
        finishBackupProgress(session, security)
    }

    fun checkSavedRecovery(file: Uri, passphrase: String) = act {
        state.value = state.value.copy(recoveryChecked = emptySet())
        val session = checkNotNull(device)
        val verified = recoveryWallet()
        val opened = openRecoveryFile(file, passphrase)
        val evidence = checkSavedRecovery(session, verified, opened, client)
        val security = WalletSecurity(session, verified)
        security.record(evidence, checked = true)
        state.value = state.value.copy(recoveryChecked = evidence.fingerprints.keys)
        finishBackupProgress(session, security)
    }

    fun clearRecoveryCheck() {
        state.value = state.value.copy(recoveryChecked = emptySet(), error = null)
    }

    fun retryBackupReport() = act {
        val session = checkNotNull(device)
        if (session.fileSetup == null) session.relay.awaitSnapshot()
        val security = WalletSecurity(session, recoveryWallet())
        finishBackupProgress(session, security)
    }

    private fun recoveryWallet(): JSONObject = checkedWallet ?: state.value.setup.wallet
        ?: throw WalletFlowError("Finish verifying the wallet before checking recovery files.")

    private suspend fun finishBackupProgress(session: SharedWallet, security: WalletSecurity) {
        val records = runCatching { session.records() }.getOrNull()
        val failed = try {
            if (records == null) true
            else {
                security.report(records)
                false
            }
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) throw error
            true
        } catch (_: Exception) {
            true
        }
        state.value = state.value.copy(security = security.read(records, failed))
    }

    fun restoreRecovery(file: Uri, passphrase: String, form: WalletForm) = act {
        require(device == null) { "Return to your wallets before restoring access." }
        val opened = openRecoveryFile(file, passphrase)
        if (opened.text("kind") == "zigs-business-access") {
            require(tor == null) { "Open the standard wallet to restore Business access." }
            require(state.value.setupProtectionReady) { "Choose how to protect this device before continuing." }
            openBusinessWorkspace(form, opened)
            return@act
        }
        val recovery = RecoveryFile.read(opened)
        require(tor == null || !recovery.paired) { "Open the standard wallet to restore a two-phone recovery file." }
        require(library.record(recovery.group) == null) { "This device already has signing access for this wallet." }
        require(!library.hasContact(recovery.group)) { "This recovery file conflicts with a saved contact chat." }
        val result = if (recovery.paired) recovery.restorePaired(client) else {
            val relay = walletRelayAddress(form, recovery.relayHint)
            fetchRecovery(recovery, relay, form)
        }
        library.save(result)
        openSession(result)
    }

    private fun openRecoveryFile(file: Uri, passphrase: String): JSONObject {
        val input = getApplication<Application>().contentResolver.openInputStream(file)
            ?: throw WalletFlowError("The recovery file could not be read.")
        val contents = input.use { it.readNBytes(RecoveryFile.maximumSize + 1) }
        require(contents.size <= RecoveryFile.maximumSize) { "The recovery file is too large." }
        return RecoveryFile.open(contents.decodeToString(throwOnInvalidSequence = true), passphrase)
    }

    private suspend fun fetchRecovery(file: RecoveryFile, relay: HttpUrl, form: WalletForm): JSONObject {
        return walletRelay(relay, file.group, file.key, form.password).use { store ->
            store.awaitSnapshot()
            val snapshot = store.snapshot()
            val root = snapshot[""] ?: throw WalletFlowError("The recovery wallet is not available on this relay.")
            val rules = WalletRules.from(root)
            verifyTorRules(rules)
            val chain = walletChainAddress(form, rules)
            verifySeparation(relay, chain)
            LightWallet(client, chain, rules.network).verifyNetwork()
            val records = WalletRecords(file.group, snapshot, JSONObject(), rules.seats)
            val pins = file.checkSlot(records, rules)
            val restored = file.bind(WalletRecords(file.group, snapshot, pins, rules.seats), rules)
            if (tor == null) customSolanaRpc(relay, form.solanaUrl)?.let { restored.local.put("solanaRpc", it) }
            doc("group" to file.group, "key" to file.key, "seat" to file.seat, "creating" to false,
                "walletName" to root.displayWalletName(), "relayUrl" to relay.toString(),
                "chainUrl" to chain.toString(), "password" to savedRelayPassword(form), "local" to restored.local,
                "rules" to rules.writeTo(JSONObject()), "pins" to pins)
        }
    }

    fun saveRecipient(previous: Recipient?, input: RecipientInput) = act {
        checkNotNull(device)
        changeRecipient(previous, checkedRecipient(input, previous))
    }

    fun removeRecipient(previous: Recipient) = act {
        checkNotNull(device)
        changeRecipient(previous, null)
    }

    fun pinRecipient(previous: Recipient) = act {
        checkNotNull(device)
        changeRecipient(previous, previous.copy(pinned = !previous.pinned))
    }

    private fun changeRecipient(previous: Recipient?, next: Recipient?) {
        library.changeRecipient(previous, next)
        val page = state.value
        state.value = page.copy(recipients = library.recipients(), recipientRevision = page.recipientRevision + 1)
    }

    private fun recipientReadError(book: Result<List<Recipient>>): String? = book.exceptionOrNull()?.let {
        "The saved address book could not be read. Its stored copy has been kept."
    }

    fun readPublicZecBalance() = readPublicZecBalance(keepCurrent = false)

    private fun readPublicZecBalance(keepCurrent: Boolean) {
        if (publicZecBalanceRead?.isActive == true) return
        publicZecBalanceRead = viewModelScope.launch(Dispatchers.IO) {
            val (session, identity, reader) = mutex.withLock {
                val session = device ?: return@launch
                val shown = state.value.publicZec?.identity ?: return@launch
                val chain = publicZecChain ?: return@launch
                val current = state.value.publicZecFunds as? PublicZecFunds.Ready
                if (!keepCurrent || !portfolioFresh(current?.at, nowMillis(), portfolioBalanceFreshMs)) {
                    state.value = state.value.copy(publicZecFunds = PublicZecFunds.Reading)
                }
                Triple(session, shown, chain)
            }
            val result = try {
                PublicZecFunds.Ready(reader.publicZecBalance(identity), nowMillis())
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                PublicZecFunds.Unavailable
            }
            mutex.withLock {
                currentCoroutineContext().ensureActive()
                if (device === session && state.value.publicZec?.identity == identity) {
                    state.value = state.value.copy(publicZecFunds = result)
                }
            }
        }
    }

    suspend fun refreshPortfolio(retry: Boolean = false, includePrices: Boolean = true) = withContext(Dispatchers.IO) {
        val (session, prices) = mutex.withLock {
            val session = device ?: return@withContext
            if (checkedWallet == null) return@withContext
            val before = state.value
            val now = nowMillis()
            val rereadAfter = 60_000L
            if (before.privateSolana?.privateIdentity != null && !portfolioFresh(before.privateSolanaBalanceAt, now, rereadAfter)) {
                readPrivateSolanaBalance()
            }
            val mainnetPrices = includePrices && session.rules.network == WalletNetwork.Mainnet
            if ((before.solanaMode == SolanaSetupMode.Public || mainnetPrices) &&
                before.publicSolana?.identity != null &&
                !portfolioFresh(before.publicSolanaBalanceAt, now, rereadAfter)) readPublicSolanaBalance()
            val publicZec = before.publicZecFunds
            if (mainnetPrices && before.publicZec?.identity != null && (publicZec == null ||
                    publicZec is PublicZecFunds.Ready && !portfolioFresh(publicZec.at, now, rereadAfter))) {
                readPublicZecBalance(keepCurrent = true)
            }
            if (!includePrices || session.rules.network != WalletNetwork.Mainnet) return@withContext
            val prices = portfolioPrices ?: PortfolioPrices(client, endpoint(session.relayAddress)).also { portfolioPrices = it }
            session to prices
        }
        val market = prices.read(nowMillis(), retry)
        mutex.withLock {
            currentCoroutineContext().ensureActive()
            if (device !== session || checkedWallet == null) return@withLock
            val page = state.value
            val now = nowMillis()
            val scope = if (page.solanaMode == SolanaSetupMode.Public) "public" else "confidential"
            if (portfolioScope != scope) {
                val dir = getApplication<Application>().noBackupFilesDir
                portfolioHistory = PortfolioHistory(dir, session.group, session.groupSecret, scope, now)
                portfolioScope = scope
            }
            val history = checkNotNull(portfolioHistory)
            val value = valuePortfolio(portfolioHoldings(page), market.prices, now)
            history.record(value.observation)
            state.value = page.copy(portfolio = WalletPortfolioPage(now, value, history.observations,
                market.source, market.unavailable, history.notice, market.prices))
        }
    }

    fun prepareZecMove() = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        val draft = checkNotNull(zecMoves).prepare(publicZecIdentity(), wallet)
        state.value = state.value.copy(publicZecDraft = draft)
    }

    fun preparePublicZecSend(form: RecipientForm) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        val recipient = PaymentRecipient(form.address.trim(), zatoshi(form.amount), form.memo)
        val draft = checkNotNull(zecPublicSends).prepare(publicZecIdentity(), wallet, recipient)
        state.value = state.value.copy(publicZecDraft = draft)
    }

    fun requestPublicZec(draft: PublicZecDraft) = act {
        require(state.value.publicZecDraft == draft) { "Review the public ZEC request again." }
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        publicZecPayments(draft.review.kind).request(draft, publicZecIdentity(), wallet)
        state.value = state.value.copy(publicZecDraft = null)
        refreshPublicZecPayments(wallet, state.value.received, false)
    }

    fun clearPublicZecDraft() {
        if (!state.value.busy) state.value = state.value.copy(publicZecDraft = null, error = null)
    }

    fun approvePublicZec(review: PublicZecReview) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        publicZecPayments(review.kind).approve(review, publicZecIdentity(), wallet)
        refreshPublicZecPayments(wallet, state.value.received, false)
    }

    fun sendPublicZec(review: PublicZecReview, retry: Boolean) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        publicZecPayments(review.kind).send(review, publicZecIdentity(), wallet, retry)
        state.value = state.value.copy(publicZecFunds = null)
        refresh(session, checkPublicZecSend = review.kind == PublicZecKind.Send)
    }

    fun checkPublicZecStatus(kind: PublicZecKind) = act {
        refresh(checkNotNull(device), checkPublicZecSend = kind == PublicZecKind.Send)
    }

    private fun publicZecPayments(kind: PublicZecKind) =
        checkNotNull(if (kind == PublicZecKind.Move) zecMoves else zecPublicSends)

    private fun publicZecIdentity(): PublicZecIdentity =
        state.value.publicZec?.identity ?: throw WalletFlowError("Wait for the devices to verify the public ZEC address.")

    fun openPublicSolana(service: String) = act {
        val session = checkNotNull(device)
        require(checkedWallet != null && (session.rules.network == WalletNetwork.Mainnet ||
            state.value.privateSolana?.privateIdentity != null)) {
            "Open a verified Solana wallet first."
        }
        val preference = customSolanaRpc(endpoint(session.relayAddress), service)
        if (preference != null && preference != session.local.text("solanaRpc")) {
            session.saveLocal("solanaRpc" to preference)
        }
        openSolanaControllers(session)
        nextSolanaPaymentCheck = 0L
        session.relay.awaitSnapshot()
        refreshPublicSolana(session.records())
        listSolanaPayments()
    }

    suspend fun estimateSwap(request: SwapQuoteRequest): SwapEstimate {
        val session = mutex.withLock { device ?: throw WalletFlowError("Open a wallet to get an estimate.") }
        val estimate = session.relay.swapQuotes().estimate(request)
        mutex.withLock {
            if (device !== session) throw CancellationException("The selected wallet changed.")
        }
        return estimate
    }

    fun loadLiveSwaps() = act {
        val session = checkNotNull(device)
        val provider = LiveSwapQuotes(session.relay.swapQuotes())
        state.value = state.value.copy(liveSwaps = LiveSwapJournal(session, provider).records())
        if (session.rules.network == WalletNetwork.Mainnet) {
            state.value = state.value.copy(swapAvailability = provider.availability())
        }
    }

    fun openLiveSwap(ask: LiveSwapRequest) = act {
        val session = checkNotNull(device)
        require(checkedWallet != null && session.rules.network == WalletNetwork.Mainnet) {
            "Open a verified Mainnet wallet to swap."
        }
        val current = state.value
        require(swapAddresses(current, ask.route, ask.addresses.recipient) == ask.addresses) {
            "The wallet or swap addresses changed. Review the swap again."
        }
        val provider = LiveSwapQuotes(session.relay.swapQuotes())
        val capability = provider.availability()
        require(capability.standard && (ask.route != LiveSwapRoute.PrivateSolToUsdc || capability.privateUsdc)) {
            "Live quotes for this route are unavailable on this connection."
        }
        val journal = LiveSwapJournal(session, provider)
        val quote = provider.open(ask)
        journal.save(quote)
        state.value = state.value.copy(openedSwap = quote.deposit, liveSwaps = journal.records())
    }

    fun showLiveSwap(deposit: String?) {
        if (!state.value.busy) state.value = state.value.copy(openedSwap = deposit, error = null)
    }

    fun refreshLiveSwap(deposit: String) = act {
        val session = checkNotNull(device)
        val provider = LiveSwapQuotes(session.relay.swapQuotes())
        val journal = LiveSwapJournal(session, provider)
        val saved = journal.records().firstOrNull { it.quote.deposit == deposit }
            ?: throw WalletFlowError("The saved swap is unavailable.")
        val quote = saved.quote
        val progress = provider.status(quote)
        journal.update(quote, progress)
        state.value = state.value.copy(liveSwaps = journal.records())
        if (quote.request.route == LiveSwapRoute.ZecToSol && progress.status == LiveSwapStatus.PayoutReported) {
            checkZecSwapPayout(quote, progress, journal)
        }
        if (quote.request.route == LiveSwapRoute.SolToZec && progress.status == LiveSwapStatus.PayoutReported) {
            checkSolSwapPayout(quote, progress, journal)
        }
        if (quote.request.route == LiveSwapRoute.PrivateSolToUsdc && progress.status == LiveSwapStatus.PayoutReported) {
            checkUsdcSwapPayout(session, quote, progress, journal)
        }
    }

    private fun checkSolSwapPayout(quote: LiveSwapQuote, progress: LiveSwapProgress, journal: LiveSwapJournal) {
        val page = state.value
        val own = page.address ?: return
        if (page.rules.network != WalletNetwork.Mainnet || own != quote.request.addresses.recipient) return
        val scanner = chain?.takeIf { it.initialized } ?: return
        val received = scanner.received(WalletNetwork.Mainnet)
        if (received.none { it.confirmed && it.txid in progress.destinationTxs }) return
        val deposit = if (page.publicSolana?.identity?.address == quote.request.addresses.refund) {
            publicPayments?.confirmedSwapDeposit(quote, progress.originTxs)
        } else if (page.privateSolana?.privateIdentity?.mode == SolanaSetupMode.PrivateMainnet) {
            privateExecutionController().confirmedSwapDeposit(quote, progress.originTxs)
        } else null
        if (deposit == null) return
        val checked = verifySolSwapPayout(quote, progress, own, deposit, received) ?: return
        journal.saveSolPayout(quote, checked)
        state.value = state.value.copy(liveSwaps = journal.records())
    }

    private fun checkUsdcSwapPayout(session: SharedWallet, quote: LiveSwapQuote, progress: LiveSwapProgress,
        journal: LiveSwapJournal) {
        val identity = state.value.privateSolana?.privateIdentity ?: return
        if (identity.mode != SolanaSetupMode.PrivateMainnet) return
        val deposit = privateExecutionController().confirmedSwapDeposit(quote, progress.originTxs) ?: return
        val (rpc, _) = privateSolanaConnection(session, identity.mode, session.privateSolanaService())
        val payout = verifyUsdcSwapPayout(quote, progress, deposit, rpc) ?: return
        journal.saveUsdcPayout(quote, payout)
        state.value = state.value.copy(liveSwaps = journal.records())
    }

    private fun checkZecSwapPayout(quote: LiveSwapQuote, progress: LiveSwapProgress, journal: LiveSwapJournal) {
        val page = state.value
        if (page.publicSolana?.identity?.address != quote.request.addresses.recipient) return
        val payment = page.payments.firstOrNull { quote.matchesZecDeposit(it.review) }?.review ?: return
        val scanner = chain ?: return
        val rpc = publicSolanaEndpoint ?: return
        val checked = verifyZecSwapPayout(quote, progress, payment, scanner::confirmed, PublicSolanaRpc(client, rpc))
            ?: return
        journal.savePayout(quote, checked)
        state.value = state.value.copy(liveSwaps = journal.records())
    }

    fun prepareZecSwapDeposit(deposit: String) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        val provider = LiveSwapQuotes(session.relay.swapQuotes())
        val quote = LiveSwapJournal(session, provider).records().firstOrNull { it.quote.deposit == deposit }?.quote
            ?: throw WalletFlowError("The saved swap is unavailable.")
        val draft = checkNotNull(payments).prepareSwap(quote, session.records(), wallet)
        state.value = state.value.copy(draft = draft)
    }

    fun prepareSolSwapDeposit(deposit: String) = act {
        val session = checkNotNull(device)
        refreshWallet(session)
        val provider = LiveSwapQuotes(session.relay.swapQuotes())
        val quote = LiveSwapJournal(session, provider).records().firstOrNull { it.quote.deposit == deposit }?.quote
            ?: throw WalletFlowError("The saved swap is unavailable.")
        require(state.value.publicSolana?.identity?.address == quote.request.addresses.refund) {
            "Open the Public Solana wallet linked to this quote."
        }
        val draft = solanaController().prepareSwap(quote)
        state.value = state.value.copy(solanaDraft = draft, solanaResult = null)
    }

    fun preparePrivateSolSwapDeposit(deposit: String) = act {
        val session = checkNotNull(device)
        refreshWallet(session)
        val provider = LiveSwapQuotes(session.relay.swapQuotes())
        val quote = LiveSwapJournal(session, provider).records().firstOrNull { it.quote.deposit == deposit }?.quote
            ?: throw WalletFlowError("The saved swap is unavailable.")
        val draft = privateDraftController().prepareSwap(quote)
        state.value = state.value.copy(privateSolanaDraft = draft, privateSolanaRequest = null, privateSolanaRequestId = null,
            privateSolanaRequestDeposit = quote.deposit, privateSolanaMoveRequest = false)
    }

    fun checkZecSwapPayment(expected: PaymentReview) = act {
        state.value = state.value.copy(zecSwapReview = null)
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        val controller = checkNotNull(payments)
        val payment = controller.items(session.records(), wallet).firstOrNull { it.review == expected }
            ?: throw WalletFlowError("The swap payment changed. Open it again.")
        val terms = controller.checkSwap(payment.review)
        state.value = state.value.copy(zecSwapReview = CheckedZecSwapPayment(payment.review, terms))
    }

    fun openPrivateSolana(service: String) = act {
        val session = checkNotNull(device)
        checkNotNull(checkedWallet) { "Open a verified shared wallet first." }
        val preference = customSolanaRpc(endpoint(session.relayAddress), service)
        if (preference != null && preference != session.local.text("privateSolanaRpc")) {
            privateSolanaBalanceRead?.cancel()
            privateSolanaBalanceRead = null
            session.saveLocal("privateSolanaRpc" to preference)
            privateExecutionProgress.clear()
            nextPrivateRequestCheck = 0L
            nextPrivateReceiptCheck = 0L
            state.value = state.value.copy(privateSolanaFunds = null, privateSolanaProving = null,
                privateSolanaSendProgress = emptyMap())
        }
        state.value = state.value.copy(privateSolanaPrograms = null)
        session.relay.awaitSnapshot()
        val records = session.records()
        privateSolana = SolanaSetup(session, SolanaSetupMode.privateMode(session.rules.network))
        advancePrivateSolana(records)
    }

    fun enablePrivateSolana() = act {
        val session = checkNotNull(device)
        require(state.value.websiteAccess.reservedOrigin == null) { "This website wallet uses public Solana." }
        checkNotNull(checkedWallet)
        session.relay.awaitSnapshot()
        checkNotNull(privateSolana).enable(session.records())
        advancePrivateSolana(session.records())
    }

    fun enableMainnetTorSolana() = act {
        require(mainnetTorSetup)
        val session = checkNotNull(device)
        checkNotNull(checkedWallet)
        session.relay.awaitSnapshot()
        val controller = checkNotNull(privateSolana)
        controller.enable(session.records())
        state.value = state.value.copy(privateSolana = controller.advance(session.records()))
    }

    fun checkPrivateSolanaPrograms() = act {
        val session = checkNotNull(device)
        checkNotNull(checkedWallet)
        val identity = state.value.privateSolana?.privateIdentity ?: return@act
        val defaultRpc = if (identity.mode == SolanaSetupMode.PrivateMainnet) PublicSolanaRpc.defaultEndpoint
            else "https://api.devnet.solana.com/"
        val rpc = endpoint(session.local.text("privateSolanaRpc") ?: defaultRpc)
        verifySeparation(endpoint(session.relayAddress), rpc)
        state.value = state.value.copy(privateSolanaPrograms = SolanaProgramStatus.Checking)
        try {
            PublicSolanaRpc(client, rpc).verifyPrivatePrograms(identity.mode)
            state.value = state.value.copy(privateSolanaPrograms = SolanaProgramStatus.Verified)
        } catch (_: Exception) {
            state.value = state.value.copy(privateSolanaPrograms = SolanaProgramStatus.Unavailable)
        }
    }

    fun checkPrivateSolanaProving() = act {
        val session = checkNotNull(device)
        require(checkedWallet != null || session.pairedUpdatesOpen) { "Wait for the devices to verify the wallet." }
        val identity = checkNotNull(state.value.privateSolana?.privateIdentity)
        val settings = PrivateSolanaProvingSettings(session, identity)
        val prior = PrivateSolanaProvingState(settings.enabled(session.records()))
        state.value = state.value.copy(privateSolanaProving = prior.copy(checking = true))
        try {
            val app = getApplication<Application>()
            val request = app.assets.open("selftest-1x2.json").bufferedReader().use { it.readText() }
            val directory = app.cacheDir.resolve("solana-proving-keys")
            val prover = if (session.fileSetup != null) {
                checkNotNull(pairedSolana).verifyProver()
                checkNotNull(pairedRoute).prover(directory)
            } else {
                val (rpc, _) = privateSolanaConnection(session, identity.mode, session.privateSolanaService())
                rpc.verifyPrivateProver(identity.mode)
                PrivateSolanaProver(client, directory)
            }
            val millis = prover.check(request)
            state.value = state.value.copy(privateSolanaProving = prior.copy(checkedMillis = millis))
        } finally {
            if (state.value.privateSolanaProving?.checking == true) {
                state.value = state.value.copy(privateSolanaProving = prior)
            }
        }
    }

    fun enablePrivateSolanaProving() = act {
        val current = state.value.privateSolanaProving
        val session = checkNotNull(device)
        require((checkedWallet != null || session.pairedUpdatesOpen) && current?.checkedMillis != null && !current.checking) {
            "Check local proving on this device first."
        }
        val identity = checkNotNull(state.value.privateSolana?.privateIdentity)
        if (session.fileSetup != null) {
            checkNotNull(pairedSolana).enableProving(session, identity)
        } else {
            val (rpc, _) = privateSolanaConnection(session, identity.mode, session.privateSolanaService())
            PrivateSolanaProvingSettings(session, identity).enable(rpc)
        }
        state.value = state.value.copy(privateSolanaProving = current.copy(enabled = true))
    }

    fun readPrivateSolanaBalance() {
        if (privateSolanaBalanceRead?.isActive == true) return
        privateSolanaBalanceRead = viewModelScope.launch(Dispatchers.IO) {
            val input = mutex.withLock {
                val session = device ?: return@launch
                val shown = state.value.privateSolana?.privateIdentity ?: return@launch
                val scoped = pairedSolana
                if (session.fileSetup != null && scoped == null) return@launch
                val material = session.local.optJSONObject(shown.mode.storage) ?: return@launch
                val previous = state.value.privateSolanaFunds?.balance
                state.value = state.value.copy(privateSolanaFunds = PrivateSolanaFunds.Reading(previous))
                PrivateSolanaRead(session, shown, material.getString("solSeed"), material.getString("groupKey"),
                    session.privateSolanaService(), previous, SolanaDepositJournal(session, shown).awaitingIndex(), scoped)
            }
            val result = try {
                val history = input.paired?.history
                    ?: privateSolanaConnection(input.session, input.identity.mode, input.service).second
                val balance = history.read(input.identity, input.seed, input.groupKey, input.deposits)
                require(balance.slot >= (input.previous?.slot ?: 0L))
                PrivateSolanaFunds.Ready(balance)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                PrivateSolanaFunds.Unavailable(input.previous)
            }
            mutex.withLock {
                if (device === input.session && state.value.privateSolana?.privateIdentity == input.identity &&
                    input.session.privateSolanaService() == input.service && pairedSolana === input.paired) {
                    if (result is PrivateSolanaFunds.Ready) {
                        runCatching { SolanaDepositJournal(input.session, input.identity).recordIndexed(result.balance) }
                    }
                    state.value = state.value.copy(privateSolanaFunds = result,
                        privateSolanaBalanceAt = if (result is PrivateSolanaFunds.Ready) nowMillis()
                            else state.value.privateSolanaBalanceAt)
                    listPrivateDeposits(input.session, input.identity)
                }
            }
        }
    }

    private class PrivateSolanaRead(
        val session: SharedWallet, val identity: PrivateSolanaIdentity, val seed: String,
        val groupKey: String, val service: String?, val previous: PrivateSolanaBalance?, val deposits: Map<String, Long>,
        val paired: PairedSolanaRoute?,
    )

    private fun SharedWallet.privateSolanaService() = local.text("privateSolanaRpc") ?: local.text("solanaRpc")

    private fun privateSolanaConnection(session: SharedWallet, mode: SolanaSetupMode, service: String?) :
        Pair<PublicSolanaRpc, PrivateSolanaHistory> {
        require(session.fileSetup == null) { "Use this wallet’s verified Solana connection over Tor." }
        val relay = endpoint(session.relayAddress)
        val provider = service?.let(::endpoint) ?: session.relay.privateSolanaProvider(mode)
        verifySeparation(relay, provider)
        val origin = if (service == null) relay.newBuilder().encodedPath("/").query(null)
            .build().toString().trimEnd('/') else null
        return PublicSolanaRpc(client, provider, origin) to PrivateSolanaHistory(client, provider, origin)
    }

    fun preparePrivateSolanaDeposit(amount: String) = act {
        val session = checkNotNull(device)
        checkDepositConnection(session, writes = true)
        val identity = privateSolanaIdentity()
        val draft = privateDepositController(session, identity).prepare(amount)
        listPrivateDeposits(session, identity)
        state.value = state.value.copy(solanaDepositDraft = draft, solanaDepositResult = null)
    }

    fun submitPrivateSolanaDeposit(draft: SolanaDepositDraft) = act {
        require(state.value.solanaDepositDraft == draft) { "Review this SOL deposit again." }
        val session = checkNotNull(device)
        checkDepositConnection(session, writes = true)
        val identity = privateSolanaIdentity()
        val receipt = privateDepositController(session, identity).send(draft)
        listPrivateDeposits(session, identity)
        state.value = state.value.copy(solanaDepositDraft = null, solanaDepositResult = receipt.txId)
        if (receipt.status == SolanaDepositStatus.Confirmed) readPrivateSolanaBalance()
    }

    fun checkPrivateSolanaDeposit(txId: String, retry: Boolean = false) = act {
        val session = checkNotNull(device)
        checkDepositConnection(session, writes = retry)
        val identity = privateSolanaIdentity()
        val controller = privateDepositController(session, identity)
        val receipt = if (retry) controller.retry(txId) else controller.check(txId)
        listPrivateDeposits(session, identity)
        if (receipt.status == SolanaDepositStatus.Confirmed) readPrivateSolanaBalance()
    }

    fun closePrivateSolanaDeposit() = act {
        state.value = state.value.copy(solanaDepositDraft = null, solanaDepositResult = null)
    }

    private fun privateSolanaIdentity() = state.value.privateSolana?.privateIdentity
        ?: throw WalletFlowError("Wait for the devices to verify the private Solana address.")

    private fun privateDepositController(session: SharedWallet, identity: PrivateSolanaIdentity): PrivateSolanaDeposits {
        if (session.fileSetup != null) {
            val route = checkNotNull(pairedSolana)
            return route.deposits(session, identity)
        }
        val (rpc, history) = privateSolanaConnection(session, identity.mode, session.privateSolanaService())
        return PrivateSolanaDeposits(session, identity, rpc, history)
    }

    private suspend fun checkDepositConnection(session: SharedWallet, writes: Boolean) {
        if (session.fileSetup == null) {
            refreshWallet(session)
            return
        }
        val route = checkNotNull(pairedSolana)
        require(session.pairedUpdatesOpen && pairedRoute?.active() == true) { "Reconnect Private Solana through Tor." }
        if (writes) {
            verifyPairedSolanaPrograms()
            require(route.programsVerified) { "Check the Solana network before adding SOL." }
        }
    }

    fun reviewPrivatePayment(id: String) = act {
        state.value = state.value.copy(privateSolanaReview = null)
        val review = privatePaymentController().review(id)
        state.value = state.value.copy(privateSolanaReview = review)
    }

    fun approvePrivatePayment(review: PrivateSolanaReview) = act {
        require(state.value.privateSolanaReview == review) { "Review the private Solana payment again." }
        val controller = privatePaymentController()
        controller.approve(review)
        state.value = state.value.copy(privateSolanaReview = review.copy(canApprove = false),
            privateSolanaPayments = controller.rows())
    }

    fun closePrivatePayment() {
        if (!state.value.busy) state.value = state.value.copy(privateSolanaReview = null, error = null)
    }

    fun retryPrivateSolanaExecution(id: String) = act {
        privateExecutionProgress.retry(id)
        state.value = state.value.copy(privateSolanaSendProgress = state.value.privateSolanaSendProgress - id)
    }

    fun checkPrivateSolanaExecution(id: String) = act {
        privateExecutionController().check(id)
        updatePrivateSolanaReceipts()
    }

    private fun updatePrivateSolanaReceipts() {
        val before = state.value
        val fresh = privateExecutionController().visibleReceipts()
        val publicChanged = fresh.any { receipt -> receipt.status == PrivateSolanaSettlement.Confirmed &&
            before.isSolanaWalletMove(receipt.recipient) && before.privateSolanaReceipts.none {
                it.id == receipt.id && it.status == PrivateSolanaSettlement.Confirmed
            } }
        state.value = before.copy(privateSolanaReceipts = fresh, privateSolanaHistoryRead = true,
            privateSolanaPayments = privatePaymentController().rows())
        if (publicChanged) {
            invalidatePublicSolanaBalance()
            readPrivateSolanaBalance()
        }
    }

    private suspend fun advancePrivateExecution(session: SharedWallet) {
        val page = state.value
        if (page.busy || page.privateSolanaProving?.enabled != true) return
        if (page.privateSolanaPayments.none { it.state == PrivateSolanaApprovalState.GroupApproved }) {
            privateExecutionProgress.clear()
            state.value = state.value.copy(privateSolanaSendProgress = emptyMap())
            return
        }
        try {
            privateExecutionProgress.advance(privateExecutionController(),
                canContinue = {
                    device === session && !state.value.busy &&
                        (session.fileSetup == null || walletInForeground && pairedRoute?.active() == true)
                }) { progress ->
                state.value = state.value.copy(privateSolanaSendProgress = progress)
            }
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) throw error
            state.value = state.value.copy(privateSolanaApprovalError = "Waiting to check approved Solana payments.")
        } catch (error: Exception) {
            state.value = state.value.copy(privateSolanaApprovalError = message(error))
        }
    }

    private suspend fun advancePrivateReceipts(session: SharedWallet) {
        state.value = state.value.copy(privateSolanaReceipts = privateExecutionController().visibleReceipts(),
            privateSolanaHistoryRead = true)
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < nextPrivateReceiptCheck) return
        val records = session.records()
        val pending = state.value.privateSolanaReceipts.filter { receipt ->
            receipt.status == PrivateSolanaSettlement.Unverified ||
                (receipt.status == PrivateSolanaSettlement.Confirmed &&
                    records.solanaPart("solsessions/${receipt.id}", SolanaPart.Sent) == null)
        }
        val last = pending.indexOfFirst { it.id == lastPrivateReceiptChecked }
        val receipt = pending.getOrNull(last + 1) ?: pending.firstOrNull() ?: return
        lastPrivateReceiptChecked = receipt.id
        nextPrivateReceiptCheck = now + 20_000
        try {
            val observed = withTimeout(8_000) { privateExecutionController().check(receipt.id) }
            if (observed.status == PrivateSolanaSettlement.Confirmed &&
                receipt.status == PrivateSolanaSettlement.Unverified) readPrivateSolanaBalance()
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) throw error
        } catch (_: Exception) {
            // The local receipt keeps its last verified state and remains available to check.
        }
        updatePrivateSolanaReceipts()
    }

    fun preparePrivateSolanaDraft(input: PrivateSolanaPaymentInput) = act {
        val session = checkNotNull(device)
        if (session.fileSetup != null) checkProposalConnection(session)
        state.value = state.value.copy(privateSolanaDraft = null, privateSolanaRequest = null, privateSolanaRequestId = null,
            privateSolanaRequestDeposit = null, privateSolanaMoveRequest = false)
        val draft = privateDraftController().prepare(input)
        state.value = state.value.copy(privateSolanaDraft = draft)
    }

    fun prepareSolanaMakePublic(amount: String) = act {
        val session = checkNotNull(device)
        refreshWallet(session)
        val shown = state.value.publicSolana?.identity
            ?: throw WalletFlowError("Wait for the devices to verify this wallet’s public Solana address.")
        val draft = privateDraftController().prepareMakePublic(amount)
        require(draft.walletMove?.destination == shown.address) { "The wallet’s public Solana address changed." }
        state.value = state.value.copy(privateSolanaDraft = draft, privateSolanaRequest = null,
            privateSolanaRequestId = null, privateSolanaRequestDeposit = null, privateSolanaMoveRequest = false)
    }

    fun requestPrivateSolanaApprovals(draft: PrivateSolanaPreparedDraft) = act {
        require(state.value.privateSolanaDraft == draft) { "Review the private Solana payment again." }
        val session = checkNotNull(device)
        if (session.fileSetup != null) checkProposalConnection(session)
        val controller = privateDraftController()
        val result = controller.request(draft)
        state.value = state.value.copy(privateSolanaDraft = null, privateSolanaRequest = result,
            privateSolanaRequestId = controller.pending()?.text("id"), privateSolanaMoveRequest = draft.walletMove != null)
    }

    fun checkPrivateSolanaRequest() = act {
        updatePrivateSolanaRequest()
    }

    private suspend fun updatePrivateSolanaRequest() {
        val controller = privateDraftController()
        val id = controller.pending()?.text("id")
        val result = controller.checkRequest()
        if (result != null) {
            state.value = state.value.copy(privateSolanaRequest = result, privateSolanaRequestId = id,
                privateSolanaPayments = privatePaymentController().rows())
        }
    }

    private suspend fun advancePrivateSolanaRequest() {
        if (state.value.busy || state.value.privateSolanaRequest != PrivateSolanaRequestStatus.Checking) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < nextPrivateRequestCheck) return
        nextPrivateRequestCheck = now + 5_000
        try {
            updatePrivateSolanaRequest()
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) throw error
        } catch (_: Exception) {
            // The signed creation remains saved for its next check.
        }
    }

    fun closePrivateSolanaDraft() {
        if (!state.value.busy) state.value = state.value.copy(privateSolanaDraft = null, error = null)
    }

    private fun privateDraftController(): PrivateSolanaDrafts {
        val session = checkNotNull(device)
        val identity = state.value.privateSolana?.privateIdentity
            ?: throw WalletFlowError("Wait for the devices to verify the private Solana wallet.")
        val directory = getApplication<Application>().cacheDir.resolve("solana-proving-keys")
        if (session.fileSetup != null) {
            return checkNotNull(pairedSolana).drafts(session, identity, checkNotNull(pairedRoute).prover(directory))
        }
        require(checkedWallet != null) { "Wait for the devices to verify the wallet." }
        val (rpc, history) = privateSolanaConnection(session, identity.mode, session.privateSolanaService())
        val prover = PrivateSolanaProver(client, directory)
        return PrivateSolanaDrafts(session, identity, rpc, history, prover, privateSwapFunding(session, identity))
    }

    private fun checkProposalConnection(session: SharedWallet) {
        require(session.canWritePaymentRoot) { "Device 1 requests payments for this wallet." }
        require(pairedSolana?.programsVerified == true && pairedRoute?.active() == true) {
            "Check the Solana network before requesting approvals."
        }
    }

    private fun privateExecutionController(): PrivateSolanaExecutions {
        val session = checkNotNull(device)
        val identity = state.value.privateSolana?.privateIdentity
            ?: throw WalletFlowError("Wait for the devices to verify the private Solana wallet.")
        val directory = getApplication<Application>().cacheDir.resolve("solana-proving-keys")
        if (session.fileSetup != null) {
            return checkNotNull(pairedSolana).executions(session, identity, checkNotNull(pairedRoute).prover(directory))
        }
        require(checkedWallet != null) { "Wait for the devices to verify the wallet." }
        val (rpc, history) = privateSolanaConnection(session, identity.mode, session.privateSolanaService())
        val prover = PrivateSolanaProver(client, directory)
        return PrivateSolanaExecutions(session, identity, rpc, history, prover, privateSwapFunding(session, identity))
    }

    private fun privatePaymentController(): PrivateSolanaPayments {
        val session = checkNotNull(device)
        val identity = state.value.privateSolana?.privateIdentity
            ?: throw WalletFlowError("Wait for the devices to verify the private Solana wallet.")
        if (session.fileSetup != null) return checkNotNull(pairedSolana).approvals(session, identity)
        require(checkedWallet != null) { "Wait for the devices to verify the wallet." }
        return PrivateSolanaPayments(session, identity, privateSwapFunding(session, identity)) {
            privateSolanaConnection(session, identity.mode, session.privateSolanaService())
        }
    }

    private fun privateSwapFunding(session: SharedWallet, identity: PrivateSolanaIdentity): PrivateSolSwapFunding =
        PrivateSolSwapFunding(identity.mode, LiveSwapQuotes(session.relay.swapQuotes()), { checkedWallet?.text("address") })

    private suspend fun advancePrivatePayments() {
        val controller = privatePaymentController()
        state.value = state.value.copy(privateSolanaPayments = controller.rows())
        try {
            controller.coordinate()
            controller.progress()
            state.value = state.value.copy(privateSolanaApprovalError = null)
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) throw error
            state.value = state.value.copy(privateSolanaApprovalError = "Waiting to send the private Solana signature.")
        } catch (error: Exception) {
            state.value = state.value.copy(privateSolanaApprovalError = "The private Solana signature could not be sent.")
        }
    }

    private fun listPrivateDeposits(session: SharedWallet, identity: PrivateSolanaIdentity) {
        val receipts = SolanaDepositJournal(session, identity).entries().map(SolanaDepositEntry::receipt)
        state.value = state.value.copy(privateSolanaDeposits = receipts)
    }

    private fun advancePrivateDeposits(session: SharedWallet, identity: PrivateSolanaIdentity) {
        listPrivateDeposits(session, identity)
        val deposits = state.value.privateSolanaDeposits
        val pending = deposits.firstOrNull { it.status.pending }
        val waitingForSync = deposits.any { it.status == SolanaDepositStatus.Confirmed }
        if (pending == null && !waitingForSync) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < nextSolanaDepositCheck) return
        nextSolanaDepositCheck = now + 20_000
        val observed = pending?.let { runCatching { privateDepositController(session, identity).check(it.txId) }.getOrNull() }
        if (observed != null) listPrivateDeposits(session, identity)
        if (waitingForSync || observed?.status == SolanaDepositStatus.Confirmed) readPrivateSolanaBalance()
    }

    private fun customSolanaRpc(relay: HttpUrl, service: String): String? {
        if (service.isBlank()) return null
        val rpc = endpoint(service)
        verifySeparation(relay, rpc)
        return rpc.toString()
    }

    private fun openSolanaControllers(session: SharedWallet) {
        val default = if (session.rules.network == WalletNetwork.Mainnet) PublicSolanaRpc.defaultEndpoint else "https://api.devnet.solana.com/"
        val rpc = endpoint(session.local.text("solanaRpc") ?: default)
        verifySeparation(endpoint(session.relayAddress), rpc)
        if (publicSolanaEndpoint == rpc) return
        publicSolana = SolanaSetup(session)
        val swaps = PublicSolSwapFunding(session.rules.network, LiveSwapQuotes(session.relay.swapQuotes()),
            zecAddress = { checkedWallet?.text("address") })
        publicPayments = PublicSolanaPayments(session, PublicSolanaRpc(client, rpc, network = session.rules.network), swaps)
        publicSolanaEndpoint = rpc
        invalidatePublicSolanaBalance()
    }

    fun closePublicSolana() = act {
        state.value = state.value.copy(solanaDraft = null, solanaReview = null, solanaResult = null)
    }

    fun enablePublicSolana() = act {
        val session = checkNotNull(device)
        checkNotNull(checkedWallet)
        session.relay.awaitSnapshot()
        checkNotNull(publicSolana).enable(session.records())
        refreshPublicSolana(session.records())
    }

    fun readPublicSolanaBalance() {
        if (publicSolanaBalanceJob?.isActive == true) return
        publicSolanaBalanceJob = viewModelScope.launch(Dispatchers.IO) {
            val (session, identity, endpoint) = mutex.withLock {
                val session = device ?: return@launch
                val identity = state.value.publicSolana?.identity ?: return@launch
                val endpoint = publicSolanaEndpoint ?: return@launch
                if (checkedWallet == null) return@launch
                state.value = state.value.copy(publicSolanaBalanceRead = PublicSolanaBalanceRead.Reading)
                Triple(session, identity, endpoint)
            }
            val balance = try {
                PublicSolanaRpc(client, endpoint, network = session.rules.network).balances(identity)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            mutex.withLock {
                currentCoroutineContext().ensureActive()
                if (device === session && checkedWallet != null && publicSolanaEndpoint == endpoint &&
                    state.value.publicSolana?.identity == identity) {
                    state.value = state.value.copy(publicSolanaBalance = balance,
                        publicSolanaBalanceAt = nowMillis().takeIf { balance != null },
                        publicSolanaBalanceRead = PublicSolanaBalanceRead.Unavailable.takeIf { balance == null })
                }
            }
        }
    }

    private fun invalidatePublicSolanaBalance() {
        publicSolanaBalanceJob?.cancel()
        publicSolanaBalanceJob = null
        state.value = state.value.copy(publicSolanaBalance = null, publicSolanaBalanceAt = null, publicSolanaBalanceRead = null)
    }

    fun prepareSolanaPayment(input: SolanaPaymentInput) = act {
        val draft = solanaController().prepare(input)
        state.value = state.value.copy(solanaDraft = draft, solanaResult = null)
    }

    fun prepareSolanaShield(amount: String) = prepareSolanaPayment(SolanaPaymentInput(SolanaPaymentKind.Shield, "", amount))

    fun prepareSolanaAccount(kind: SolanaPaymentKind) = act {
        val draft = solanaController().prepareAccount(kind)
        state.value = state.value.copy(solanaDraft = draft, solanaResult = null)
    }

    fun confirmSolanaDraft(draft: SolanaDraft) = act {
        require(state.value.solanaDraft == draft) { "Review the Solana payment again." }
        val controller = solanaController()
        val receipt = if (draft.review.kind.decimals == 0) controller.sendAccount(draft) else {
            controller.publish(draft)
            null
        }
        state.value = state.value.copy(solanaDraft = null, solanaResult = receipt)
        listSolanaPayments()
    }

    fun reviewSolanaPayment(id: String) = act {
        val review = solanaController().review(id)
        state.value = state.value.copy(solanaReview = review, solanaResult = null)
    }

    fun approveSolanaPayment(review: SolanaCheckedPayment) = act {
        require(state.value.solanaReview == review) { "Review the Solana payment again." }
        solanaController().approve(review)
        state.value = state.value.copy(solanaReview = null)
        nextSolanaPaymentCheck = 0L
        listSolanaPayments()
    }

    fun retrySolanaSubmission(id: String) = act {
        val result = solanaController().retrySubmission(id)
        state.value = state.value.copy(solanaResult = result)
        listSolanaPayments()
    }

    fun checkSolanaPaymentStatus(id: String) = act {
        val result = solanaController().checkStatus(id)
        state.value = state.value.copy(solanaResult = result)
        listSolanaPayments()
    }

    fun checkSolanaAccount(kind: SolanaPaymentKind) = act {
        state.value = state.value.copy(solanaResult = solanaController().checkAccount(kind))
    }

    fun closeSolanaReview() {
        if (!state.value.busy) state.value = state.value.copy(solanaDraft = null, solanaReview = null, error = null)
    }

    private fun solanaController(): PublicSolanaPayments {
        require(state.value.publicSolana?.identity != null && checkedWallet != null) {
            "Wait for the devices to verify the Solana wallet."
        }
        return checkNotNull(publicPayments)
    }

    private fun listSolanaPayments() {
        val controller = publicPayments ?: return
        if (state.value.publicSolana?.identity != null) {
            val before = state.value.solanaPayments
            val fresh = controller.rows()
            state.value = state.value.copy(solanaPayments = fresh, solanaHistoryRead = true,
                solanaAccountHistory = controller.accountHistory())
            val confirmed = fresh.filter { row -> row.status == "Confirmed on chain" &&
                before.none { it.id == row.id && it.status == row.status } }
            if (confirmed.any { it.kind == SolanaPaymentKind.Shield }) readPrivateSolanaBalance()
            if (confirmed.isNotEmpty()) invalidatePublicSolanaBalance()
        } else state.value = state.value.copy(solanaPayments = emptyList(), solanaHistoryRead = false)
    }

    private suspend fun refreshPublicSolana(records: WalletRecords) {
        val controller = publicSolana ?: return
        if (checkedWallet == null) {
            invalidatePublicSolanaBalance()
            state.value = state.value.copy(publicSolana = SolanaSetupState("Verify the shared Zcash wallet first."))
            return
        }
        val session = checkNotNull(device)
        val mode = SolanaSetupMode.privateMode(session.rules.network)
        val status = if (records.read("solstart/1", 1)?.text("cluster") == mode.label) {
            val local = session.local.optJSONObject(mode.storage)
            if (local?.has("keyPackage") != true) SolanaSetupState("Finish verifying the private Solana wallet first.")
            else {
                val keys = verifiedSharedSolanaKeys(local, session.index, session.rules, records)
                require(keys.matchesFee(records.read("solfee/${session.index}", session.index))) {
                    "This device’s Solana fee address is unverified."
                }
                SolanaSetupState("Public balance ready", identity = keys.identity)
            }
        } else controller.advance(records)
        if (status.identity != state.value.publicSolana?.identity) invalidatePublicSolanaBalance()
        state.value = state.value.copy(publicSolana = status)
    }

    fun confirm(shown: String) = act {
        val session = checkNotNull(device)
        val files = session.fileSetup
        if (files != null) {
            files.confirm(shown)
            refreshFileSetup(session)
            return@act
        }
        checkNotNull(setup).confirm(shown, session.records())
        refresh(session)
    }

    fun finishWalletSetup() = act {
        val current = state.value
        val session = checkNotNull(device)
        require(current.walletGroup == session.group && current.setupCompletionPending &&
            current.setupArtIdentity() != null) { "Verify the wallet before opening Overview." }
        session.saveLocal(walletSetupCompletionField to null)
        state.value = state.value.copy(setupCompletionPending = false)
    }

    suspend fun previewZcashNames(group: String?, aliases: Set<String>, retry: Boolean): Map<String, ZcashNamePreview> =
        withContext(Dispatchers.IO) {
            val source = mutex.withLock {
                val page = state.value
                val service = payments
                val address = page.address
                val height = page.balance?.whole("height")
                if (group == null || page.walletGroup != group || page.protection == DeviceProtection.Locked ||
                    page.rules.network != WalletNetwork.Testnet || !page.zcashHistoryCurrent ||
                    page.connectionError != null || service == null || address == null || height == null) null
                else Triple(service, address, height)
            } ?: return@withContext aliases.associateWith {
                ZcashNamePreview.Unavailable("Wait for the wallet to sync before checking Zcash names.")
            }
            val (service, address, height) = source
            service.previewNames(aliases, address, height, retry)
        }

    fun keepZcashSendDraft(group: String?, fields: ZcashSendFields) {
        val current = state.value
        if (group == null || group != current.walletGroup || current.busy || current.protection == DeviceProtection.Locked) return
        pendingSendDraft.set(PendingZcashSendDraft(group, fields, nowMillis()))
        sendDraftWrite?.cancel()
        sendDraftWrite = viewModelScope.launch(Dispatchers.IO) {
            if (!fields.empty) delay(250)
            mutex.withLock { flushSendDraft() }
        }
    }

    private fun flushSendDraft() {
        val pending = pendingSendDraft.getAndSet(null) ?: return
        storeSendDraft(pending)
    }

    private fun storeSendDraft(pending: PendingZcashSendDraft) {
        val saved = runCatching { library.saveZcashSendDraft(pending.group, pending.fields, pending.editedAt) }
        val error = saved.exceptionOrNull()?.let {
            if (pending.fields.empty) "The saved draft could not be discarded. Try again."
            else "This draft could not be saved. Keep Send open to retain your edits."
        }
        state.update { page ->
            if (page.walletGroup == pending.group) page.copy(
                savedZcashSendDraft = saved.getOrElse { page.savedZcashSendDraft }, zcashSendDraftError = error,
            ) else page
        }
    }

    private fun sendDraftReadError(saved: Result<ZcashSendDraft?>): String? = saved.exceptionOrNull()?.let {
        "The saved draft could not be opened. You can discard it and start again."
    }

    fun checkPayment(rows: List<RecipientForm>, walletNote: String = "", priority: Boolean = false,
        renewal: ZecRenewal? = null, displayedNames: Map<String, String> = emptyMap(), clearSavedSend: Boolean = false,
    ) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        val nameLookup = tor == null && !state.value.pairedZcash && session.rules.network == WalletNetwork.Testnet
        val recipients = rows.map { row ->
            val typed = row.address.trim()
            val name = if (nameLookup) row.name ?: zcashNameOf(typed) else null
            val address = if (name != null && row.name == null) displayedNames[name]
                ?: throw WalletFlowError("Wait for the address of $name.zec to appear in Send.") else typed
            PaymentRecipient(address, zatoshi(row.amount), row.memo, name)
        }
        val draft = checkNotNull(payments).prepare(recipients, session.records(), wallet, walletNote, priority,
            renewal)
        state.value = state.value.copy(draft = draft.copy(clearSavedSend = clearSavedSend), expiredZecSendReview = null)
    }

    fun prepareReplacementPayment(renewal: ZecRenewal? = null) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        val draft = checkNotNull(payments).prepareReplacement(session.records(), wallet, renewal)
        state.value = state.value.copy(draft = draft)
    }

    fun loadTrackedRequests() = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        val requests = TrackedRequests(session).read(session.records(), wallet.getString("address"))
        state.value = state.value.copy(trackedRequests = requests)
    }

    fun saveTrackedRequest(request: TrackedZcashRequest) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        require(session.records().root?.replacementId() == null) { "Use the replacement wallet to create new ZEC requests." }
        val address = wallet.getString("address")
        val controller = TrackedRequests(session)
        controller.save(request, address, session.records())
        val saved = controller.read(session.records(), address, saved = request.id)
        state.value = state.value.copy(trackedRequests = saved.copy(
            requests = listOf(request) + saved.requests.filterNot { it.id == request.id }))
    }

    fun readTrackedRequestMemos(enabled: Boolean) {
        val page = state.value
        if (page.incomingMemoReading) return
        val group = page.walletGroup ?: return
        val choice = if (enabled) IncomingMemoScope.SavedRequests else IncomingMemoScope.Off
        setIncomingMemoScope(group, choice)
    }

    fun setIncomingMemoScope(group: String, choice: IncomingMemoScope) = act {
        val session = checkNotNull(device)
        require(session.group == group && state.value.address != null && session.fileSetup == null) {
            "Open the verified wallet again."
        }
        val all = choice == IncomingMemoScope.All
        val tracked = choice == IncomingMemoScope.SavedRequests
        session.saveLocal("incomingMemoReading" to true.takeIf { all }, "trackedMemoReading" to true.takeIf { tracked })
        state.value = state.value.copy(trackedMemoReading = tracked, incomingMemoReading = all)
        if (choice != IncomingMemoScope.Off) refresh(session)
    }

    fun reviewTrackedRequest(request: TrackedZcashRequest) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        val records = session.records()
        val controller = checkNotNull(payments)
        val prior = controller.existingTrackedRequest(request, records, wallet)
        state.value = if (prior != null) {
            state.value.copy(openedTrackedPayment = prior.review.id, payments = controller.items(records, wallet))
        } else state.value.copy(draft = controller.prepareTrackedRequest(request, records, wallet))
    }

    fun requestTrackedPayment(draft: PaymentDraft) = act {
        require(state.value.draft == draft) { "Review the original payment request again." }
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        val published = checkNotNull(payments).publishTrackedRequest(draft, wallet)
        refresh(session)
        state.value = state.value.copy(draft = null, openedTrackedPayment = published)
    }

    fun acknowledgeTrackedPayment() {
        state.value = state.value.copy(openedTrackedPayment = null)
    }

    fun prepareZecMakePublic(amount: String, address: String) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        val draft = checkNotNull(payments).prepareMakePublic(zatoshi(amount), address, session.records(), wallet)
        state.value = state.value.copy(draft = draft)
    }

    fun requestPayment(draft: PaymentDraft) = act {
        require(state.value.draft == draft && draft.trackedRequest == null) {
            "Check the payment again before requesting approvals."
        }
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        try {
            checkNotNull(payments).request(draft, session.records(), wallet)
        } catch (_: ZecSendReviewExpired) {
            state.value = state.value.copy(draft = null, expiredZecSendReview = draft.review.id,
                error = zecSendReviewExpiredMessage)
            return@act
        }
        if (draft.clearSavedSend) {
            pendingSendDraft.set(null)
            storeSendDraft(PendingZcashSendDraft(session.group, ZcashSendFields(), nowMillis()))
        }
        val handoff = if (draft.fromSend) ZecApprovalHandoff(session.group, session.rules, draft.review) else null
        state.value = state.value.copy(draft = null, zecApprovalHandoff = handoff)
        refresh(session)
    }

    fun dismissZecApprovalHandoff(handoff: ZecApprovalHandoff) {
        state.update { if (it.zecApprovalHandoff == handoff) it.copy(zecApprovalHandoff = null) else it }
    }

    fun approve(expected: PaymentReview) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        withZecSwapReview(expected) { terms ->
            checkNotNull(payments).approve(expected, session.records(), wallet, terms)
        }
        refresh(session)
    }

    fun compareReplacementAddress(expected: PaymentReview, address: String) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        checkNotNull(payments).compareReplacementAddress(expected, address, session.records(), wallet)
        refresh(session)
    }

    fun cancelPayment(expected: PaymentReview) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        checkNotNull(payments).cancel(expected, session.records(), wallet)
        refresh(session)
    }

    fun buildZecProof(expected: PaymentReview) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        withZecSwapReview(expected) { terms -> checkNotNull(payments).buildProof(expected, wallet, terms) }
        refresh(session)
    }

    fun submit(expected: PaymentReview, proof: ZecFinishStep.Send) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        withZecSwapReview(expected) { terms -> checkNotNull(payments).submit(expected, proof, wallet, terms) }
        refresh(session)
    }

    fun checkZecSubmission(expected: PaymentReview) = act {
        val session = checkNotNull(device)
        require(state.value.payments.any { it.review == expected && it.canCheckSubmission }) {
            "Open the current payment to check its status."
        }
        refresh(session)
    }

    fun releaseZecSendHold(expected: PaymentReview, shown: ZecSendHold) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        checkNotNull(payments).releaseSendHold(expected, shown, session.records(), wallet)
        refresh(session)
    }

    fun resendZecSubmission(expected: PaymentReview) = act {
        val session = checkNotNull(device)
        val wallet = refreshWallet(session)
        checkNotNull(payments).resend(expected, wallet)
        refresh(session)
    }

    suspend fun readRawZecReceipt(expected: PaymentReview): RawZecReceipt = withContext(Dispatchers.IO) {
        val (session, read) = mutex.withLock {
            val opened = checkNotNull(device)
            checkRawReceiptAccess(expected, opened)
            val wallet = checkNotNull(checkedWallet)
            opened to checkNotNull(payments).rawReceiptReader(expected, opened.records(), wallet)
        }
        val raw = read()
        mutex.withLock {
            currentCoroutineContext().ensureActive()
            checkRawReceiptAccess(expected, session)
            raw
        }
    }

    private fun checkRawReceiptAccess(expected: PaymentReview, session: SharedWallet) {
        require(device === session && walletInForeground && state.value.protection != DeviceProtection.Locked &&
            state.value.payments.any { it.review == expected && it.canReadRawReceipt }) {
            "Open the current payment to see its raw transaction."
        }
    }

    private suspend fun withZecSwapReview(expected: PaymentReview, act: suspend (ZecSwapTerms?) -> Unit) {
        val terms = state.value.zecSwapReview?.takeIf { it.payment == expected }?.terms
        try {
            act(terms)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (expected.swap != null) state.value = state.value.copy(zecSwapReview = null)
            throw error
        }
    }

    private fun closeSession() {
        flushSendDraft()
        activityCsvExport.clear()
        keepMempool(null)
        nextMempoolRead = 0L
        if (tor == null) cardsClient.clearSession()
        closeContactSession()
        poll?.cancel()
        stopPairedZcash()
        device?.relay?.close()
        chain?.close()
        device = null
        business = null
        checkedWallet = null
        portfolioPrices = null
        portfolioHistory = null
        portfolioScope = null
        setup = null
        chain = null
        payments = null
        publicZec = null
        publicZecChain = null
        publicZecBalanceRead?.cancel()
        publicZecBalanceRead = null
        zecMoves = null
        zecPublicSends = null
        nextPublicZecStatusCheck = 0L
        publicSolana = null
        publicSolanaBalanceJob?.cancel()
        publicSolanaBalanceJob = null
        privateSolana = null
        privateSolanaBalanceRead?.cancel()
        privateSolanaBalanceRead = null
        nextSolanaDepositCheck = 0L
        nextPrivateRequestCheck = 0L
        nextPrivateReceiptCheck = 0L
        lastPrivateReceiptChecked = null
        privateExecutionProgress.clear()
        publicPayments = null
        publicSolanaEndpoint = null
        messages?.close()
        messages = null
        thread = null
    }

    fun refreshActivity() = act {
        refresh(checkNotNull(device), checkPublicZecSend = true)
    }

    suspend fun refreshZcashMempool() = withContext(Dispatchers.IO) {
        if (!mempoolRead.tryLock()) return@withContext
        try {
            val scope = mutex.withLock { mempoolScope() } ?: return@withContext
            val notes = scope.scanner.mempool(scope.viewingKey, scope.wallet.rules.network)
            mutex.withLock {
                if (device !== scope.wallet || chain !== scope.scanner || !canReadMempool() ||
                    checkedWallet?.text("ufvk") != scope.viewingKey) return@withLock
                val receipts = unminedZcashReceipts(scope.wallet.group, notes)
                keepMempool(receipts.takeIf { it.isNotEmpty() }?.let { ZcashMempoolPreview(it, nowMillis()) })
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // A failed preview leaves the last observation visible until its freshness expires.
        } finally {
            mempoolRead.unlock()
        }
    }

    private class MempoolScope(val wallet: SharedWallet, val scanner: ChainScan, val viewingKey: String)

    private fun canReadMempool(): Boolean = walletInForeground && !torWalletVisible &&
        state.value.zcashHistoryCurrent && state.value.connectionError == null &&
        state.value.protection != DeviceProtection.Locked

    private fun mempoolScope(): MempoolScope? {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < nextMempoolRead || !canReadMempool()) return null
        val wallet = device ?: return null
        val scanner = chain ?: return null
        val key = checkedWallet?.text("ufvk") ?: return null
        nextMempoolRead = now + zcashMempoolRefreshMillis
        return MempoolScope(wallet, scanner, key)
    }

    private fun keepMempool(preview: ZcashMempoolPreview?) {
        mempoolExpiry?.cancel()
        state.value = state.value.copy(zcashMempool = preview)
        mempoolExpiry = preview?.let { observed ->
            viewModelScope.launch {
                delay(zcashMempoolKeepMillis)
                mutex.withLock {
                    if (state.value.zcashMempool === observed) state.value = state.value.copy(zcashMempool = null)
                }
            }
        }
    }

    private fun openSession(data: JSONObject, businessSetupCompleted: Boolean = false) {
        require(data.businessWalletCreation()?.attached != false) { "Resume this wallet’s Business setup first." }
        val individual = data.individualSetup()
        require(individual?.started != false) { "Resume the wallet plan review first." }
        nextIndividualConfirmation = 0
        val endpoint = endpoint(data.getString("relayUrl"))
        val session = SharedWallet(library::save, data, client, endpoint, tor, torPassword)
        verifyTorRules(session.rules)
        require(tor == null || endpoint == tor.relay && session.fileSetup == null &&
            data.text("chainUrl") == tor.mode.network.defaultChain) { "This wallet uses a different connection." }
        if (session.fileSetup != null) {
            openFileSession(session)
            return
        }
        val chainEndpoint = endpoint(data.getString("chainUrl"))
        val lightWallet = LightWallet(client, chainEndpoint, session.rules.network)
        device = session
        setup = WalletSetup(session, lightWallet::height)
        if (!mainnetTorSetup) openPaymentServices(session, lightWallet, chainEndpoint)
        val book = runCatching { library.recipients() }
        val savedDraft = runCatching { library.zcashSendDraft(session.group, nowMillis()) }
        val pendingReplacement = if (tor == null) library.pendingReplacement(session.group)?.let {
            PendingWalletReplacement(it.getString("group"), it.getString("walletName"))
        } else null
        state.value = WalletPage(started = true, loading = false, busy = true, walletName = session.walletName,
            rules = session.rules, wallets = connectedWallets(), recipients = book.getOrDefault(emptyList()),
            savedZcashSendDraft = savedDraft.getOrNull(), zcashSendDraftError = sendDraftReadError(savedDraft),
            websiteAccess = if (tor == null) readWebsiteAccess(session.group) else WebsiteAccess(),
            pendingReplacement = pendingReplacement,
            setupCompletionPending = session.local.opt(walletSetupCompletionField) == true,
            recipientBookError = recipientReadError(book),
            unreadWallets = state.value.unreadWallets,
            walletDescription = session.local.text("walletDescription").orEmpty().take(280),
            providerHosts = WalletProviderHosts(chainEndpoint.host, endpoint.host),
            trackedMemoReading = session.local.opt("trackedMemoReading") == true,
            incomingMemoReading = session.local.opt("incomingMemoReading") == true,
            businessWalletAssigned = session.businessWalletCreation?.attached == true || session.local.businessConversionAssignment() != null,
            walletSigningSeat = session.index.takeIf { it in session.rules.seats }, walletGroup = session.group,
            businessWalletSetupCompleted = businessSetupCompleted,
            proAfterSetup = individual?.claim == IndividualClaim.Confirmed && individual.addPro,
            invite = session.invite.takeIf { session.index == 1 }, protection = state.value.protection,
            setupProtectionSkipped = state.value.setupProtectionSkipped, contacts = savedContacts())
        poll = viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                mutex.withLock {
                    try {
                        if (!torWalletVisible) refresh(session)
                    } catch (error: CancellationException) {
                        if (error !is TimeoutCancellationException) throw error
                        suspendActions("Waiting for the wallet relay. Check the connection.")
                    } catch (error: Exception) {
                        suspendActions(message(error))
                    }
                }
                delay(3_000)
            }
        }
    }

    private fun openPaymentServices(session: SharedWallet, lightWallet: LightWallet, chainEndpoint: HttpUrl) {
        val scanner = ChainScan(session.group, lightWallet,
            { session.local.text("chainSnapshot") }, { session.saveLocal("chainSnapshot" to it) })
        chain = scanner
        val swapFunding = if (tor == null) ZecSwapFunding(session.rules.network, LiveSwapQuotes(session.relay.swapQuotes()), {
            swapAddresses(state.value, LiveSwapRoute.ZecToSol, "")
        }) else null
        val names = if (tor == null && session.rules.network == WalletNetwork.Testnet) session.relay.zcashNames() else null
        payments = WalletPayments(session, scanner, lightWallet, swapFunding, names) {
            library.replacement(it, session.rules.network)
        }
        val verifiedAddresses = PublicZec(session)
        publicZec = verifiedAddresses
        zecMoves = PublicZecPayments(session, verifiedAddresses, scanner, lightWallet)
        zecPublicSends = PublicZecPayments(session, verifiedAddresses, scanner, lightWallet, PublicZecKind.Send)
        publicZecChain = LightWallet(client.newBuilder().callTimeout(12, TimeUnit.SECONDS).build(),
            chainEndpoint, session.rules.network)
        if (tor == null) messages = WalletMessages(session, client, endpoint(session.relayAddress), session.relayPassword)
    }

    private fun openFileSession(session: SharedWallet) {
        val files = checkNotNull(session.fileSetup)
        device = session
        state.value = WalletPage(started = true, loading = false, busy = true, rules = session.rules,
            walletName = session.walletName, wallets = library.wallets(), fileSetup = files.progress(),
            unreadWallets = state.value.unreadWallets, contacts = savedContacts(),
            setup = SetupState("Opening two-phone setup"),
            invite = if (session.index == 1 && !files.progress().restored) FileWalletSetup.invitation(session.group, session.groupSecret,
                session.local.getString("signPk")) else null,
            protection = state.value.protection, setupProtectionSkipped = state.value.setupProtectionSkipped)
        poll = viewModelScope.launch(Dispatchers.IO) {
            mutex.withLock {
                if (device !== session) return@withLock
                try {
                    refreshFileSetup(session)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    state.value = state.value.copy(error = message(error))
                }
            }
        }
    }

    private suspend fun refreshFileSetup(session: SharedWallet) {
        val files = checkNotNull(session.fileSetup)
        val (step, progress) = if (files.progress().restored) files.restoredState() else files.advance()
        state.value = state.value.copy(setup = step, fileSetup = progress, walletName = session.walletName,
            address = step.wallet?.text("address"), connectionError = null,
            pairedSolanaSetupNeedsPeerFee = !progress.restored && progress.solana?.privateIdentity != null &&
                session.records().read("solfee/${3 - session.index}", 3 - session.index)
                    ?.text("cluster") != SolanaSetupMode.PrivateMainnet.label,
            pairedWalletReady = !progress.restored && step.wallet != null && progress.solana?.privateIdentity != null &&
                runCatching { files.operatingPeerKey() }.isSuccess)
    }

    private suspend fun refresh(session: SharedWallet, checkPublicZecSend: Boolean = false) {
        if (session.fileSetup != null) {
            if (session.pairedUpdatesOpen) refreshPairedZcash(session) else refreshFileSetup(session)
            return
        }
        session.relay.awaitSnapshot()
        val records = session.records()
        val step = checkNotNull(setup).advance(records)
        val movedTo = runCatching { records.root?.replacementId() }.getOrNull()
        val movedFrom = runCatching { records.root?.replacementPredecessor() }.getOrNull()
        state.value = state.value.copy(setup = step, walletName = session.walletName, connectionError = null,
            replacement = movedTo?.let { library.replacement(it, session.rules.network) },
            replacementSource = movedFrom?.let { library.replacement(it, session.rules.network) },
            walletSigningSeat = session.index.takeIf { it in session.rules.seats })
        if (records.root != null) confirmIndividualPlan(session)
        checkedWallet = step.wallet
        if (mainnetTorSetup) {
            step.wallet?.let { wallet ->
                val controller = privateSolana ?: SolanaSetup(session, SolanaSetupMode.PrivateMainnet).also { privateSolana = it }
                val latest = session.records()
                val status = controller.advance(latest)
                val security = state.value.security
                    ?: status.privateIdentity?.let { WalletSecurity(session, wallet).read(latest) }
                state.value = state.value.copy(privateSolana = status, address = wallet.getString("address"),
                    solanaMode = SolanaSetupMode.PrivateMainnet, security = security)
            }
            return
        }
        advancePublicZec(records)
        if (tor == null) {
            advancePrivateSolana(records)
            advancePublicSolana(records)
        }
        val wallet = step.wallet
        if (wallet == null) {
            state.value = state.value.copy(zecMove = null, zecMoveError = null,
                publicZecSend = null, publicZecSendError = null)
            return
        }
        val scanner = checkNotNull(chain)
        val balance = scanner.sync(wallet)
        val controller = checkNotNull(payments)
        controller.advance(records, wallet)
        val seen = scanner.received(session.rules.network)
        val before = state.value
        val incoming = if (readIncomingMemos(scanner, before, seen)) {
            scanner.received(session.rules.network)
        } else seen
        val latest = session.records()
        controller.rememberSigning(latest)
        val fresh = controller.items(latest, wallet)
        val publicCredit = fresh.any { payment ->
            before.isZecWalletMove(payment.review) &&
                before.payments.none { it.review.id == payment.review.id && it.status == payment.status } &&
                scanner.confirmed(payment.review.txid)
        }
        val current = scanner.isCurrent()
        state.value = before.copy(address = wallet.getString("address"), balance = balance, payments = fresh,
            zecSendHolds = controller.sendHolds(latest, wallet),
            received = incoming, zcashHistoryCurrent = current, zcashBalanceAt = nowMillis().takeIf { current },
            connectionError = null)
        if (publicCredit) {
            publicZecBalanceRead?.cancel()
            publicZecBalanceRead = null
            readPublicZecBalance()
        }
        refreshPublicZecPayments(wallet, incoming, checkPublicZecSend)
        if (thread != null) updateMessages(session.records())
    }

    private suspend fun confirmIndividualPlan(session: SharedWallet) {
        val draft = session.local.optJSONObject(individualCreationField)?.let(IndividualSetup::read) ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (draft.claim == IndividualClaim.Confirmed || now < nextIndividualConfirmation) return
        nextIndividualConfirmation = now + 20_000L
        val service = BusinessClient(client.newBuilder().callTimeout(5, TimeUnit.SECONDS).build(),
            endpoint(session.relayAddress), session.relayPassword)
        try {
            val confirmed = IndividualWalletPlan(service, library.messagingPlanIdentity(), session.group).confirm(draft)
            session.saveLocal(individualCreationField to confirmed.store())
            state.value = state.value.copy(proAfterSetup = confirmed.addPro, planConfirmationError = null)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            state.value = state.value.copy(planConfirmationError = "Wallet plan confirmation is pending. Reopen this wallet to retry.")
        }
    }

    private suspend fun refreshPairedStatus(session: SharedWallet) {
        try {
            refreshPairedZcash(session)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            checkedWallet = null
            val page = state.value
            val funds = if (pairedSolana != null && pairedRoute?.active() != true)
                PrivateSolanaFunds.Unavailable(page.privateSolanaFunds?.balance) else page.privateSolanaFunds
            state.value = page.copy(balance = null, zcashBalanceAt = null, privateSolanaFunds = funds,
                zcashHistoryCurrent = false, connectionError = message(error),
                payments = page.payments.map {
                    it.copy(canApprove = false, finishStep = null, canCancel = false, releasableHold = null)
                })
        }
        if (pairedSolana != null && pairedRoute?.active() == true) {
            state.value.privateSolana?.privateIdentity?.let {
                advancePrivateDeposits(session, it)
                advancePrivateSolanaRequest()
                refreshPairedSolanaApprovals(session, it)
                if (pairedSolana?.programsVerified == true && session.canExecutePrivateSolana()) {
                    advancePrivateExecution(session)
                }
                advancePrivateReceipts(session)
            }
        }
    }

    private suspend fun refreshPairedSolanaApprovals(session: SharedWallet, identity: PrivateSolanaIdentity) {
        val controller = privatePaymentController()
        try {
            controller.coordinate()
            controller.progress()
            state.value = state.value.copy(privateSolanaApprovalError = null)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            state.value = state.value.copy(privateSolanaApprovalError = "Private Solana approvals could not be updated.")
        }
        val enabled = PrivateSolanaProvingSettings(session, identity).enabled(session.records())
        val previous = state.value.privateSolanaProving ?: PrivateSolanaProvingState(enabled)
        state.value = state.value.copy(privateSolanaPayments = controller.rows(),
            privateSolanaProving = previous.copy(enabled = enabled))
    }

    private suspend fun refreshPairedZcash(session: SharedWallet) {
        checkedWallet = null
        require(pairedRoute?.active() == true) { "The Tor connection stopped. Disconnect and reopen this wallet." }
        val records = session.records()
        val wallet = records.read("meta/wallet", 1) ?: throw WalletFlowError("The paired wallet could not be verified.")
        val scanner = checkNotNull(chain)
        val balance = scanner.sync(wallet, batches = 1)
        val current = scanner.isCurrent()
        val controller = checkNotNull(payments)
        if (current) {
            controller.advance(records, wallet)
            checkedWallet = wallet
        }
        val latest = session.records()
        controller.rememberSigning(latest)
        state.value = state.value.copy(balance = balance, zcashBalanceAt = nowMillis().takeIf { current },
            zcashHistoryCurrent = current, address = wallet.getString("address"),
            zecSendHolds = controller.sendHolds(latest, wallet),
            payments = controller.items(latest, wallet).map {
                if (current) it else it.copy(canApprove = false, finishStep = null, canCancel = false, releasableHold = null)
            },
            received = scanner.received(session.rules.network), connectionError = null)
    }

    private fun readIncomingMemos(scanner: ChainScan, page: WalletPage, received: List<ReceivedPayment>): Boolean {
        if (page.incomingMemoScope == IncomingMemoScope.Off || !walletInForeground) return false
        val amounts = if (page.incomingMemoReading) null else page.trackedRequests?.requests.orEmpty()
            .mapTo(mutableSetOf()) { it.amount }
        return scanner.readIncomingMemos(received, amounts) { walletInForeground }
    }

    private suspend fun advancePublicZec(records: WalletRecords) {
        val controller = publicZec ?: return
        val next = try {
            if (checkedWallet == null) null else controller.advance(records)
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) throw error
            PublicZecState("Waiting to verify the public ZEC keys.")
        } catch (_: Exception) {
            PublicZecState("The public ZEC keys could not be verified.")
        }
        val current = state.value
        state.value = current.copy(publicZec = next, publicZecFunds = current.publicZecFunds.takeIf {
            next?.identity != null && next.identity == current.publicZec?.identity
        })
    }

    private fun refreshPublicZecPayments(wallet: JSONObject, incoming: List<ReceivedPayment>, checkSend: Boolean) {
        val identity = state.value.publicZec?.identity
        try {
            val move = identity?.let { zecMoves?.state(it, wallet, incoming) }
            state.value = state.value.copy(zecMove = move, zecMoveError = null)
        } catch (_: Exception) {
            state.value = state.value.copy(zecMove = null, zecMoveError = "The public ZEC move could not be verified.")
        }
        try {
            val controller = zecPublicSends
            var send = if (identity != null) controller?.state(identity, wallet, incoming) else null
            state.value = state.value.copy(publicZecSend = send)
            val now = android.os.SystemClock.elapsedRealtime()
            val observing = send?.status in setOf(PublicZecPaymentStatus.Unverified, PublicZecPaymentStatus.Reported,
                PublicZecPaymentStatus.Submitted, PublicZecPaymentStatus.OnChain, PublicZecPaymentStatus.ChainReported)
            if (controller != null && identity != null && (checkSend || (observing && now >= nextPublicZecStatusCheck))) {
                nextPublicZecStatusCheck = now + 15_000
                controller.checkChainStatus(identity, wallet, incoming)
                send = controller.state(identity, wallet, incoming)
            }
            state.value = state.value.copy(publicZecSend = send, publicZecSendError = null)
        } catch (_: Exception) {
            state.value = state.value.copy(publicZecSendError = "The public ZEC payment could not be verified.")
        }
    }

    private suspend fun advancePrivateSolana(records: WalletRecords) {
        val session = checkNotNull(device)
        val mode = SolanaSetupMode.privateMode(session.rules.network)
        val local = session.local.optJSONObject(mode.storage)?.opt("enabled") == true
        val public = session.local.optJSONObject(SolanaSetupMode.Public.storage)?.opt("enabled") == true
        val signed = SolanaSetupMode.fromLabel(records.read("solstart/1", 1)?.text("cluster"))
            ?.takeIf { it.network == session.rules.network }
        val autoPrivate = checkedWallet != null && !public &&
            state.value.websiteAccess.reservedOrigin == null &&
            session.local.optJSONObject(mode.storage)?.text("stopped") == null &&
            ((signed == null && !records.hasDocument("solstart/1") && session.index == 1) ||
                (signed == mode && !local))
        val selected = when {
            local -> mode
            public -> SolanaSetupMode.Public
            signed != null -> signed
            state.value.websiteAccess.reservedOrigin != null -> SolanaSetupMode.Public
            autoPrivate -> mode
            else -> null
        }
        state.value = state.value.copy(solanaMode = selected,
            portfolio = state.value.portfolio.takeIf { state.value.solanaMode == selected },
            solanaNotConfigured = checkedWallet != null && selected == null && !records.hasDocument("solstart/1"))
        if (checkedWallet == null) {
            state.value = state.value.copy(privateSolana = state.value.privateSolana?.copy(action = null, privateIdentity = null),
                privateSolanaPrograms = null, privateSolanaFunds = null, privateSolanaPayments = emptyList(),
                privateSolanaBalanceAt = null,
                privateSolanaReview = null, privateSolanaApprovalError = null, privateSolanaProving = null,
                privateSolanaDraft = null, privateSolanaRequest = null, privateSolanaRequestId = null, privateSolanaRequestDeposit = null,
                privateSolanaMoveRequest = false,
                privateSolanaReceipts = emptyList(),
                privateSolanaHistoryRead = false,
                privateSolanaSendProgress = emptyMap())
            return
        }
        if (privateSolana == null && selected == mode) privateSolana = SolanaSetup(session, mode)
        val setup = privateSolana ?: return
        val status = try {
            if (autoPrivate) setup.enable(records)
            setup.advance(session.records())
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) throw error
            SolanaSetupState("Waiting for the Solana setup relay.")
        } catch (error: Exception) {
            SolanaSetupState(message(error))
        }
        val previousIdentity = state.value.privateSolana?.privateIdentity
        if (previousIdentity != null && previousIdentity != status.privateIdentity) {
            privateSolanaBalanceRead?.cancel()
            privateSolanaBalanceRead = null
        }
        val sameIdentity = status.privateIdentity != null && status.privateIdentity == previousIdentity
        val pendingProposal = session.local.optJSONObject("privateSolanaCreation")
            ?.takeIf { it.text("cluster") == status.privateIdentity?.mode?.label }
        val pendingDeposit = pendingProposal?.optJSONObject("fields")?.text("swap")
            ?.let(PrivateSolSwapMark::read)?.deposit
        val proving = status.privateIdentity?.let { identity ->
            session.protectedSolanaExecution()
            val enabled = PrivateSolanaProvingSettings(session, identity).enabled(records)
            state.value.privateSolanaProving?.takeIf { sameIdentity }?.copy(enabled = enabled)
                ?: PrivateSolanaProvingState(enabled)
        }
        state.value = state.value.copy(privateSolana = status,
            privateSolanaPrograms = state.value.privateSolanaPrograms.takeIf { sameIdentity },
            privateSolanaProving = proving,
            privateSolanaFunds = state.value.privateSolanaFunds.takeIf { sameIdentity },
            privateSolanaBalanceAt = state.value.privateSolanaBalanceAt.takeIf { sameIdentity },
            privateSolanaDeposits = state.value.privateSolanaDeposits.takeIf { sameIdentity }.orEmpty(),
            privateSolanaPayments = state.value.privateSolanaPayments.takeIf { sameIdentity }.orEmpty(),
            privateSolanaReview = state.value.privateSolanaReview.takeIf { sameIdentity },
            privateSolanaDraft = state.value.privateSolanaDraft.takeIf { sameIdentity },
            privateSolanaReceipts = state.value.privateSolanaReceipts.takeIf { sameIdentity }.orEmpty(),
            privateSolanaHistoryRead = sameIdentity && state.value.privateSolanaHistoryRead,
            privateSolanaSendProgress = state.value.privateSolanaSendProgress.takeIf { sameIdentity }.orEmpty(),
            privateSolanaRequest = state.value.privateSolanaRequest.takeIf { sameIdentity }
                ?: PrivateSolanaRequestStatus.Checking.takeIf { pendingProposal != null },
            privateSolanaRequestId = state.value.privateSolanaRequestId.takeIf { sameIdentity } ?: pendingProposal?.text("id"),
            privateSolanaMoveRequest = if (pendingProposal != null) pendingProposal.opt("walletMove") == true
                else sameIdentity && state.value.privateSolanaMoveRequest,
            privateSolanaRequestDeposit = state.value.privateSolanaRequestDeposit.takeIf { sameIdentity } ?: pendingDeposit,
            privateSolanaApprovalError = state.value.privateSolanaApprovalError.takeIf { sameIdentity },
            solanaDepositDraft = state.value.solanaDepositDraft.takeIf { sameIdentity },
            solanaDepositResult = state.value.solanaDepositResult.takeIf { sameIdentity })
        status.privateIdentity?.let {
            advancePrivateDeposits(session, it)
            advancePrivateSolanaRequest()
            advancePrivatePayments()
            advancePrivateExecution(session)
            advancePrivateReceipts(session)
        }
    }

    private suspend fun advancePublicSolana(records: WalletRecords) {
        try {
            val session = checkNotNull(device)
            if (publicSolana == null && checkedWallet != null && (state.value.privateSolana?.privateIdentity != null ||
                    session.rules.network == WalletNetwork.Mainnet && session.local.optJSONObject("publicSolana")?.has("keyPackage") == true)) {
                openSolanaControllers(session)
            }
            val websiteSetup = checkedWallet != null && publicSolana?.startWebsiteWallet(records) == true
            refreshPublicSolana(if (websiteSetup) session.records() else records)
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) throw error
            invalidatePublicSolanaBalance()
            state.value = state.value.copy(publicSolana = SolanaSetupState("Waiting for the Solana setup relay."))
        } catch (error: Exception) {
            invalidatePublicSolanaBalance()
            state.value = state.value.copy(publicSolana = SolanaSetupState(message(error)))
        }
        advanceSolanaPayments()
    }

    private suspend fun advanceSolanaPayments() {
        val controller = publicPayments ?: return
        if (state.value.publicSolana?.identity == null) {
            state.value = state.value.copy(solanaPayments = emptyList(), solanaHistoryRead = false)
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < nextSolanaPaymentCheck) return
        nextSolanaPaymentCheck = now + 5_000
        try {
            listSolanaPayments()
            controller.progressPayments()
            listSolanaPayments()
            state.value = state.value.copy(solanaPaymentError = null)
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) throw error
            state.value = state.value.copy(solanaPaymentError = "Waiting to check Solana payments.")
        } catch (error: Exception) {
            state.value = state.value.copy(solanaPaymentError = message(error))
        }
    }

    private suspend fun refreshWallet(session: SharedWallet): JSONObject {
        refresh(session)
        if (session.pairedUpdatesOpen && checkedWallet == null) {
            throw WalletFlowError("Wait for this wallet to sync before continuing.")
        }
        return checkedWallet ?: throw WalletFlowError("Both signers must check the wallet first.")
    }

    private fun suspendActions(reason: String) {
        checkedWallet = null
        invalidatePublicSolanaBalance()
        val oldPortfolio = state.value.portfolio
        val unavailable = oldPortfolio?.let { it.copy(value = PortfolioValuation(null,
            portfolioHoldings(state.value).map { holding -> holding.asset })) }
        state.value = state.value.copy(
            setup = state.value.setup.copy(canConfirm = false), address = null, balance = null,
            zcashBalanceAt = null, portfolio = unavailable, solanaNotConfigured = false,
            businessConversion = null,
            payments = emptyList(), zecSendHolds = emptyList(), received = emptyList(),
            zcashHistoryCurrent = false, connectionError = reason,
            publicZec = null, publicZecFunds = null,
            zecMove = null,
            publicZecSend = null,
            publicSolana = state.value.publicSolana?.copy(action = null, identity = null),
            privateSolana = state.value.privateSolana?.copy(action = null, privateIdentity = null),
            privateSolanaPrograms = null,
            privateSolanaProving = null,
            privateSolanaFunds = null,
            privateSolanaBalanceAt = null,
            privateSolanaDeposits = emptyList(),
            privateSolanaPayments = emptyList(),
            privateSolanaReview = null,
            privateSolanaDraft = null,
            privateSolanaRequest = null,
            privateSolanaRequestId = null,
            privateSolanaMoveRequest = false,
            privateSolanaRequestDeposit = null,
            privateSolanaReceipts = emptyList(),
            privateSolanaHistoryRead = false,
            privateSolanaSendProgress = emptyMap(),
            privateSolanaApprovalError = null,
            solanaDepositDraft = null,
            solanaDepositResult = null,
        )
    }

    private fun act(block: suspend () -> Unit) {
        if (state.value.busy) return
        state.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch(Dispatchers.IO) {
            mutex.withLock {
                try {
                    block()
                } catch (error: CancellationException) {
                    if (error !is TimeoutCancellationException) throw error
                    val message = if (state.value.pairedZcash || state.value.fileSetup != null)
                        "The Tor connection did not respond." else "The wallet relay did not respond."
                    state.value = state.value.copy(error = message)
                } catch (error: Exception) {
                    state.value = state.value.copy(error = message(error))
                } catch (_: LinkageError) {
                    state.value = state.value.copy(error = "This build could not load the native wallet engine.")
                } finally {
                    state.value = state.value.copy(busy = false)
                }
            }
        }
    }

    override fun onCleared() {
        poll?.cancel()
        stopPairedZcash()
        device?.relay?.close()
        chain?.close()
        messages?.close()
        mailboxes.close()
        networkMessageAccount.close()
        vault.lock()
        // The native wallet lives in this single-wallet process. It is reopened on the next session.
        super.onCleared()
    }

    private fun message(error: Exception): String = when (error) {
        is WalletFlowError -> error.message ?: "The wallet operation did not complete."
        is EngineError -> error.message?.takeIf { it == "The private Solana payment could not be verified." }
            ?: "The wallet operation did not complete. Check the network and try again."
        is IllegalArgumentException -> error.message?.takeIf { it.endsWith(".") && it.length <= 100 }
            ?: "Check the details and try again."
        else -> "The wallet operation did not complete. Check the network and try again."
    }
}

internal data class WalletInvite(val group: String, val secret: String, val relay: String?)

internal fun parseWalletInvite(link: String): WalletInvite {
    val cleaned = link.trim()
    val format = Regex("(zigs://join|https://[^#\\s]+)#([a-f0-9]{20})\\.([A-Za-z0-9_-]{43})")
    val parts = format.matchEntire(cleaned) ?: throw WalletFlowError("Paste the full wallet invite.")
    val origin = parts.groupValues[1].takeIf { it.startsWith("https://") }
    return WalletInvite(parts.groupValues[2], parts.groupValues[3], origin)
}

internal fun validateNamespace(invite: WalletInvite) {
    require(RelayAuth.namespace(RelayAuth.credential(invite.secret)) == invite.group) {
        "This invitation uses an older wallet relay. Ask the wallet owner about migration."
    }
}

internal fun JSONObject.displayWalletName(): String = text("name")?.take(64) ?: "Shared wallet"

internal fun endpoint(raw: String): HttpUrl {
    val endpoint = raw.trim().toHttpUrlOrNull() ?: throw WalletFlowError("Enter a valid service address.")
    if (!endpoint.isHttps || endpoint.username.isNotEmpty() || endpoint.password.isNotEmpty() ||
        endpoint.query != null || endpoint.fragment != null) {
        throw WalletFlowError("Enter an HTTPS service address without credentials or a fragment.")
    }
    return endpoint
}

internal fun verifySeparation(relay: HttpUrl, chain: HttpUrl) {
    require(relay.host != chain.host || relay.port != chain.port) {
        "Use different wallet relay and chain service addresses."
    }
}

internal fun zatoshi(input: String): Long {
    val trimmed = input.trim()
    require(trimmed.matches(Regex("[0-9]{1,8}(?:\\.[0-9]{1,8})?"))) {
        "Enter a ZEC amount with up to 8 decimal places."
    }
    return BigDecimal(trimmed).movePointRight(8).longValueExact().also {
        require(it in 1..2_100_000_000_000_000L) { "Enter a valid positive ZEC amount." }
    }
}

internal fun formatZec(amount: Long): String =
    BigDecimal.valueOf(amount, 8).stripTrailingZeros().toPlainString() + " ZEC"
