package app.zigs.android

import android.content.ClipboardManager
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WalletTransfersTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val automation get() = test.uiAutomation
    // Display-only test data. These values never enter a wallet or reach a service.
    private val zecAddress = "synthetic-shielded-address"
    private val solAddress = "SyntheticPublicWalletAddressForDisplay"
    private val page = WalletPage(started = true, loading = false, walletName = "Example shared wallet",
        rules = WalletRules(3, 2, WalletNetwork.Mainnet), setup = SetupState("Wallet ready"),
        address = zecAddress, publicSolana = SolanaSetupState("Public Solana address ready",
            identity = PublicSolanaIdentity("synthetic-key", solAddress, "synthetic-token", "synthetic-fee")))

    @Test
    fun shortTabletRailScrollsToEveryDestination() = withActivity { activity ->
        test.runOnMainSync {
            activity.setContent {
                ZigsTheme {
                    Surface(Modifier.fillMaxSize()) {
                        androidx.compose.foundation.layout.Box(
                            Modifier.safeDrawingPadding().wrapContentSize(Alignment.TopStart).height(320.dp)
                        ) {
                            WalletNavigation(Route.Overview, rail = true, compact = false, unread = 0, select = {},
                                zcashOnly = false)
                        }
                    }
                }
            }
        }
        waitFor("Home")
        val readable = (activity.resources.displayMetrics.density * 12).toInt()
        fun moreHeight() = find("More", null)?.let { Rect().also(it::getBoundsInScreen).height() } ?: 0
        repeat(6) {
            automation.clearCache()
            if (moreHeight() >= readable) return@withActivity
            val window = automation.rootInActiveWindow ?: return@repeat
            nodes(window).firstOrNull { node ->
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
            }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            automation.waitForIdle(150, 2_000)
        }
        assertTrue("More stays clipped in a short rail", moreHeight() >= readable)
    }

    @Test
    fun newWalletReviewDefaultsToMainnet() = withActivity { activity ->
        val form = WalletForm(walletName = "Example shared wallet", signerName = "Example signer")
        assertEquals(WalletNetwork.Mainnet, form.rules.network)
        assertEquals(WalletNetwork.Testnet, WalletRules.legacy.network)
        show(activity, "Review mainnet setup") { CreateReview(form, false, DeviceProtection.Unprotected) {} }
        waitFor("Zcash mainnet")
        revealSwapTerm("Mainnet transactions use real funds and network fees.")
        waitFor("2 of 2 devices")
    }

    @Test
    fun networkPrivacyOpensFromSettingsAndShowsVerifiedRouteStates() = withActivity { activity ->
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(page, null, wallet) {} } }
        }
        press("More")
        waitForWalletMenu(activity)
        revealBySwiping(activity, "Settings")
        press("Settings")
        waitFor("This device")
        revealBySwiping(activity, "Privacy & network")
        press("Privacy & network")
        waitFor("Check Tor route")
        revealBySwiping(activity, "Check connection through Tor")
        capture(activity, "tor-network-entry")
        press("Back")
        waitFor("This device")
        show(activity, "Verified Tor route") {
            TorCheckPanel(WalletNetwork.Testnet, TorCheckStep.Solana, TorCheckedRoute(WalletNetwork.Testnet, 4_500_001),
                null, false, {}, {}, {})
        }
        revealBySwiping(activity, "Tor route verified")
        revealBySwiping(activity, "4500001")
        capture(activity, "tor-network-verified")
    }

    @Test
    fun twoPhoneSetupOffersDirectionalTorTransferAndCancellation() = withActivity { activity ->
        val setup = mutableStateOf(WalletPage(loading = false, started = true,
            rules = FileWalletSetup.rules, fileSetup = FileSetupProgress(1, 2, 0, 0, true)))
        val direction = AtomicReference<FileTransferDirection?>()
        show(activity, "Two-phone carrier") {
            FileSetupScreen(setup.value, load = {}, save = {}, confirm = {}, recovery = {}, wallets = {}, transfer = {
                direction.set(it)
                setup.value = setup.value.copy(busy = true, fileSetupTor = FileTorProgress(it, null))
            }, cancelTransfer = {
                setup.value = setup.value.copy(busy = false, fileSetupTor = null, fileSetupStatus = "Tor transfer canceled.")
            })
        }
        revealBySwiping(activity, "Use a public carrier over Tor")
        press("Use a public carrier over Tor")
        revealBySwiping(activity, "Send over Tor")
        capture(activity, "tor-file-carrier")
        press("Send over Tor")
        waitFor("Waiting for the other phone to receive…")
        waitFor("Cancel transfer")
        assertEquals(FileTransferDirection.Send, direction.get())
        capture(activity, "tor-file-carrier-wait")
        press("Cancel transfer")
        waitFor("Tor transfer canceled.")
        assertFalse(has("Cancel transfer"))
        revealBySwiping(activity, "Use a public carrier over Tor")
        press("Use a public carrier over Tor")
        revealBySwiping(activity, "Receive over Tor")
        press("Receive over Tor")
        waitFor("Waiting for the other phone to send…")
        assertEquals(FileTransferDirection.Receive, direction.get())
        press("Cancel transfer")
    }

    @Test
    fun torWalletEntryIsSeparateAndValidatesTheRelay() = withActivity { activity ->
        showTorEntry(activity)
        automation.waitForIdle(400, 3_000)
        capture(activity, "tor-wallet-connect")
        waitFor("Zcash testnet wallet over Tor")
        setText("Tor wallet relay address", "http://relay.example.invalid/")
        revealBySwiping(activity, "Connect through Tor")
        press("Connect through Tor")
        revealBySwiping(activity, "Enter the HTTPS address of the dedicated Tor wallet relay.")
        waitFor("Enter the HTTPS address of the dedicated Tor wallet relay.")
        revealBySwiping(activity, "Return to standard wallet")
        press("Return to standard wallet")
        revealBySwiping(activity, "Open Tor wallet")
        waitFor("Open Tor wallet")
    }

    @Test
    fun mainnetTorEntryAndSetupOnlyStagesUseTheNativeLayout() = withActivity { activity ->
        showTorEntry(activity)
        revealBySwiping(activity, "Mainnet setup")
        press("Mainnet setup")
        waitFor("Set up a mainnet wallet over Tor")
        revealBySwiping(activity, "Setup relay password")
        waitFor("Setup relay password")
        automation.waitForIdle(400, 3_000)
        capture(activity, "tor-mainnet-connect")
        revealBySwiping(activity, "Return to standard wallet")
        press("Return to standard wallet")

        val enabled = AtomicBoolean()
        val recovery = AtomicBoolean()
        val started = page.copy(rules = WalletRules(2, 2, WalletNetwork.Mainnet),
            setup = SetupState("Wallet ready", wallet = doc("address" to "synthetic-address")),
            privateSolana = SolanaSetupState("Set up a private Solana address for this wallet.", "Add private Solana"))
        show(activity, "Mainnet setup fixture") {
            MainnetTorSetupScreen(started, {}, { enabled.set(true) }, {}, {})
        }
        press("Add private Solana")
        assertTrue(enabled.get())
        val verified = started.copy(privateSolana = SolanaSetupState("Private Solana address ready",
            privateIdentity = PrivateSolanaIdentity("synthetic-private-address", "synthetic-fee", SolanaSetupMode.PrivateMainnet)))
        show(activity, "Verified mainnet setup fixture") {
            MainnetTorSetupScreen(verified, {}, {}, { recovery.set(true) }, {})
        }
        waitFor("Mainnet setup complete")
        revealBySwiping(activity, "Recovery file")
        automation.waitForIdle(400, 3_000)
        capture(activity, "tor-mainnet-complete")
        press("Recovery file")
        assertTrue(recovery.get())
        assertFalse(has("Send"))
        assertFalse(has("Receive"))
    }

    @Test
    fun liveTorWalletActivityOpensAnIsolatedTestnetLibrary() = withActivity { activity ->
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveTorRoute") == "true")
        showTorEntry(activity)
        setText("Tor wallet relay address", "https://relay.example.invalid/tor-wallet")
        connectTorWallet(activity)
        automation.waitForIdle(400, 3_000)
        capture(activity, "tor-wallet-library")
        assertFalse(has("Set up with two phones"))
        press("Create wallet")
        revealBySwiping(activity, "Skip for now")
        press("Skip for now")
        press("Continue setup")
        press("Me and other people")
        val consent = "I understand that losing one device stops payments until signing access is restored."
        revealBySwiping(activity, consent)
        press(consent)
        revealBySwiping(activity, "Continue")
        press("Continue")
        waitFor("Name your devices")
        assertFalse(has("Mainnet · real funds"))
        revealBySwiping(activity, WalletNetwork.Testnet.label)
        waitFor(WalletNetwork.Testnet.label)
        automation.waitForIdle(400, 3_000)
        capture(activity, "tor-wallet-testnet")
        press("Back")
        waitFor("Choose how payments are approved")
        press("Back")
        waitFor("Who is this wallet for?")
        press("Back")
        waitFor("Skip for now")
        press("Back")
        waitFor("Tor wallets")
        revealBySwiping(activity, "Return to standard wallet")
        press("Return to standard wallet")
        revealBySwiping(activity, "Open Tor wallet")
    }

    private fun connectTorWallet(activity: MainActivity) {
        repeat(3) {
            revealBySwiping(activity, "Connect through Tor")
            press("Connect through Tor")
            val until = SystemClock.elapsedRealtime() + 135_000
            var checking = false
            while (SystemClock.elapsedRealtime() < until) {
                if (has("Tor wallets")) return
                if (has("Cancel connection")) checking = true
                if (checking && has("Connect through Tor")) break
                SystemClock.sleep(150)
            }
        }
        waitFor("Tor wallets")
    }

    @Test
    fun standardWalletRejectsAnInvitationMarkedForTor() = withActivity { activity ->
        val secret = ByteArray(32) { it.toByte() }.base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(secret))
        val wallet = AtomicReference<WalletViewModel>()
        test.runOnMainSync {
            wallet.set(ViewModelProvider(activity)[WalletViewModel::class.java])
            wallet.get().reviewInvitation(WalletForm(invite = "https://relay.example.invalid/tor-wallet#$group.$secret"))
        }
        runBlocking {
            withTimeout(8_000) {
                while (wallet.get().page.value.busy || wallet.get().page.value.loading) delay(50)
            }
        }
        assertEquals("Open Tor wallet before using this invitation or recovery file.", wallet.get().page.value.error)
    }

    private fun showTorEntry(activity: MainActivity) {
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent {
                ZigsTheme {
                    WalletScreen(WalletPage(loading = false), null, wallet, openTorWallet = activity::launchTorWallet) {}
                }
            }
        }
        revealBySwiping(activity, "Open Tor wallet")
        press("Open Tor wallet")
        waitFor("Zcash testnet wallet over Tor")
    }

    @Test
    fun networkMessageReviewShowsTheExactFeeAndRequiresConfirmation() = withActivity { activity ->
        val contact = NetworkMessageContact("Example network contact", requestTestAddress, 7)
        val review = NetworkMessageReview("1".repeat(32), WalletNetwork.Testnet, contact,
            "Example three-part message", 20_000, 3, 4_500_121)
        val confirmed = AtomicReference<NetworkMessageReview?>()
        show(activity, "Review network message") {
            NetworkMessageReviewDialog(review, false, null, {}, confirmed::set)
        }
        waitFor("Review network message")
        waitFor("Network fee")
        waitFor("0.0002 ZEC")
        waitFor("0 ZEC")
        reveal("Recipient address")
        reveal(requestTestAddress)
        assertNull(confirmed.get())
        automation.waitForIdle(300, 2_000)
        capture(activity, "network-message-send-review")
        press("Send network message")
        assertEquals(review, confirmed.get())
    }

    @Test
    fun networkMessagesOpenInTheNativeMessagesWorkspace() = withActivity { activity ->
        lateinit var wallet: WalletViewModel
        test.runOnMainSync {
            wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent {
                val live by wallet.page.collectAsState()
                val example = page.copy(networkMessagesLoaded = live.networkMessagesLoaded, busy = live.busy)
                ZigsTheme { WalletScreen(example, null, wallet) {} }
            }
        }
        press("More")
        waitForWalletMenu(activity)
        reveal("Messages")
        press("Messages")
        waitFor("Network messages")
        press("Network messages")
        waitFor("A separate account for your messages")
        revealBySwiping(activity, "Restore messaging account")
        capture(activity, "network-messages-setup")
        press("Back")
        waitFor("Wallet conversations")

        val restored = NetworkMessagesView(WalletNetwork.Testnet, requestTestAddress, emptyList(),
            backupSaved = true, readMemos = true, spendable = 100_000, pending = 0, scan = "Up to date",
            inbox = listOf(NetworkMessage("1".repeat(64), 0, 4_500_001, "Example incoming message", true)))
        show(activity, "Restored messaging account") {
            NetworkMessagesScreen(page.copy(networkMessagesLoaded = true, networkMessages = restored), wallet, {}, {}) {}
        }
        waitFor("Zcash messaging account")
        waitFor("0.001 ZEC")
        revealBySwiping(activity, "Other messages")
        press("Other messages")
        revealBySwiping(activity, "Example incoming message")
        revealBySwiping(activity, "Unverified sender · Block 4500001")
        capture(activity, "network-messages-inbox")
    }

    @Test
    fun helpOpensFromSettingsAndShowsPrivacyAndDiagnostics() = withActivity { activity ->
        val opened = page.copy(walletGroup = "4".repeat(20), zcashHistoryCurrent = true,
            balance = doc("height" to 2_700_000), setup = SetupState("Wallet ready", wallet = doc("address" to zecAddress), joined = 3))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(opened, null, wallet) {} } }
        }
        press("More")
        waitForWalletMenu(activity)
        revealSwapTerm("Settings")
        press("Settings")
        waitFor("This device")
        revealBySwiping(activity, "Help & support")
        press("Help & support")
        waitFor("Try the privacy example")
        automation.waitForIdle(300, 2_000)
        capture(activity, "wallet-help")
        press("Try the privacy example")
        waitFor("Who can see this Zcash payment?")
        revealSwapTerm("Transparent recipient")
        press("Transparent recipient")
        revealSwapTerm("The recipient address and amount are public")
        automation.waitForIdle(300, 2_000)
        capture(activity, "wallet-privacy-lesson")
        press("Back")
        waitFor("Try the privacy example")
        revealBySwiping(activity, "View diagnostics")
        press("View diagnostics")
        waitFor("About this report")
        press("Copy diagnostics")
        val copied = AtomicReference("")
        test.runOnMainSync {
            val clipboard = activity.getSystemService(android.content.ClipboardManager::class.java)
            copied.set(clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty())
            clipboard.clearPrimaryClip()
        }
        assertTrue(copied.get().contains("Zigs diagnostics"))
        assertTrue(copied.get().contains("Zcash sync: Synced to block 2700000"))
        assertFalse(copied.get().contains(opened.walletName))
        revealBySwiping(activity, "Synced to block 2700000")
        press("Back")
        waitFor("Try the privacy example")
        press("Back")
        waitFor("This device")
    }

    @Test
    fun messageInboxShowsUnreadWalletAndDirectConversations() = withActivity { activity ->
        val group = "4".repeat(20)
        val other = "5".repeat(20)
        val chatId = "6".repeat(20)
        val opened = page.copy(walletGroup = group,
            unreadWallets = mapOf(group to MessageUnread(wallet = 1), other to MessageUnread(wallet = 3)),
            wallets = listOf(SavedWallet(other, "Example second wallet", page.rules)),
            contacts = listOf(ContactSummary(chatId, "Example contact", unread = 2)))
        val selection = AtomicReference("")
        show(activity, "Synthetic message inbox") {
            ContactList(opened, { selection.set(group) }, selection::set, {}, {}, {}, selection::set)
        }
        waitFor("Messages")
        waitFor("Wallet conversations")
        revealSwapTerm("Example second wallet")
        waitFor("3 unread messages")
        press("Example second wallet")
        assertEquals(other, selection.get())
        revealSwapTerm("Example contact")
        waitFor("2 unread messages")
        press("Example contact")
        assertEquals(chatId, selection.get())
        automation.waitForIdle(300, 2_000)
        capture(activity, "message-inbox")
        revealSwapTerm("Search conversations")
        setText("Search conversations", "Unknown")
        revealSwapTerm("No matching direct chats.")
        waitUntilHidden("Example contact")
    }

    @Test
    fun walletChatRequestOpensNativeSend() = withActivity { activity ->
        val payer = requestTestPage(requestOtherTestAddress)
        val payee = requestTestPage(requestTestAddress)
        val uri = createZcashPaymentRequest(payee, "0.125", "Invoice 42")
        val chatPage = payer.copy(zcashHistoryCurrent = true, messages = listOf(WalletMessage("synthetic-request", "Example device",
            uri, 1_800_000_000_000)))
        lateinit var wallet: WalletViewModel
        test.runOnMainSync {
            wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(chatPage, null, wallet) {} } }
        }
        waitFor("Home")
        press("Approvals")
        waitFor("No payments waiting for approval")
        capture(activity, "approvals-navigation")
        press("More")
        waitForWalletMenu(activity)
        if (activity.resources.configuration.screenWidthDp < 720) {
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("input keyevent KEYCODE_BACK"))
                .use { it.readBytes() }
            waitFor("No payments waiting for approval")
            press("More")
            waitForWalletMenu(activity)
        }
        reveal("Messages")
        press("Messages")
        waitFor("Wallet conversations")
        press(payer.walletName)
        waitFor("Wallet conversation")
        waitFor("Payment request")
        waitFor("0.125 ZEC")
        capture(activity, "chat-payment-request")
        reveal("Review in Send")
        press("Review in Send")
        waitFor("Private ZEC on Zcash testnet.")
        revealOnHome(activity, requestTestAddress)
        revealOnHome(activity, "0.125")
        revealOnHome(activity, "Invoice 42")
        revealOnHome(activity, "Check payment")
        assertNull(find("Check payment", AccessibilityNodeInfo.ACTION_CLICK))
        press("Back")
        waitFor("Wallet conversation")
        reveal("Review in Send")
        press("Review in Send")
        waitFor("Private ZEC on Zcash testnet.")
        revealOnHome(activity, requestTestAddress)
    }

    @Test
    fun receiveRequestHasOptionalAmountAndNativeShare() = withActivity { activity ->
        val payee = requestTestPage(requestTestAddress)
        show(activity, "Build request") {
            WalletReceive(payee, ReceiveSelection(), {}, {}, {})
        }
        reveal("Request a payment")
        press("Request a payment")
        waitFor("Leave the amount blank to let the payer choose.")
        automation.waitForIdle(300, 2_000)
        capture(activity, "compose-payment-request")
        press("Create request")
        waitFor("The payer chooses the amount")
        waitFor("Copy request")
        waitFor("Share request")
        press("Done")
        waitFor("Private ZEC address")
    }

    @Test
    fun receiveSheetCopiesAnExactAmountRequestAndReturnsToHome() = withActivity { activity ->
        val payee = requestTestPage(requestMainAddress, WalletNetwork.Mainnet)
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(payee, null, wallet) {} } }
        }
        revealOnHome(activity, "Receive")
        press("Receive")
        waitFor("Private ZEC address")
        automation.waitForIdle(300, 2_000)
        capture(activity, "receive-sheet-zec")
        press("Show QR code")
        reveal("Receiving address QR code")
        automation.waitForIdle(300, 2_000)
        capture(activity, "receive-sheet-zec-qr")
        assertReceivingQr(requestMainAddress)
        reveal("Request an amount")
        press("Request an amount")
        reveal("Request amount in ZEC")
        setText("Request amount in ZEC", "0.000000001")
        reveal("Enter a valid ZEC amount with up to 8 decimal places.")
        assertFalse(has("Copy request link"))
        setText("Request amount in ZEC", "0.07500001")
        reveal("Copy request link")
        press("Copy request link")
        test.runOnMainSync {
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val uri = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
            val request = readZcashPaymentRequest(checkNotNull(uri), WalletNetwork.Mainnet) as ZcashPaymentRequest.Ready
            val recipient = request.recipients.single()
            assertEquals(RecipientForm(requestMainAddress, "0.07500001", ""), recipient.form())
            clipboard.clearPrimaryClip()
        }
        press("Close Receive")
        waitUntilHidden("Close Receive")
        revealOnHome(activity, "Receive")
    }

    @Test
    fun wideReceiveShowsQrBesideTheVerifiedAddress() = withActivity { activity ->
        assumeTrue(activity.resources.configuration.screenWidthDp >= 900)
        val payee = requestTestPage(requestMainAddress, WalletNetwork.Mainnet)
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(payee, null, wallet) {} } }
        }
        revealOnHome(activity, "Receive")
        press("Receive")
        waitFor("Private ZEC address")
        val qr = Rect().also(waitFor("Receiving address QR code")::getBoundsInScreen)
        val address = Rect().also(waitFor("Show full address")::getBoundsInScreen)
        assertTrue(qr.right <= address.left)
        assertFalse(has(requestMainAddress))
        waitFor("Request a payment")
        waitFor("Payment requests")
        assertReceivingQr(requestMainAddress)
        automation.waitForIdle(300, 2_000)
        capture(activity, "receive-wide-zec")
        press("Show full address")
        waitFor(requestMainAddress)
        press("Hide QR code")
        waitUntilHidden("Receiving address QR code")
        press("Close Receive")
        waitUntilHidden("Close Receive")
    }

    @Test
    fun receivePrivateSolOpensTheLocalFeeWalletDeposit() = withActivity { activity ->
        val mode = SolanaSetupMode.PrivateMainnet
        val identity = PrivateSolanaIdentity("solana-mainnet:$solanaRequestReceiver", "SyntheticFeeAddress", mode)
        val source = requestTestPage(requestMainAddress, WalletNetwork.Mainnet).copy(
            solanaMode = mode, privateSolanaPrograms = SolanaProgramStatus.Verified,
            privateSolana = SolanaSetupState("Private Solana address ready", privateIdentity = identity))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(source, null, wallet) {} } }
        }
        revealOnHome(activity, "Receive")
        press("Receive")
        waitFor("Close Receive")
        waitFor("Private ZEC address")
        selectWalletOption(activity, "SOL")
        waitFor("Private SOL address")
        waitFor("Add SOL from a public wallet", AccessibilityNodeInfo.ACTION_CLICK)
        automation.waitForIdle(300, 2_000)
        capture(activity, "receive-sol-funding-entry")
        press("Add SOL from a public wallet")
        waitUntilHidden("Close Receive")
        waitFor("Add SOL")
        reveal("Fee address")
        reveal(identity.feeAddress)
        capture(activity, "deposit-from-receive")
        press("Back")
        waitFor("Close Receive")
        waitFor("Private SOL address")
    }

    @Test
    fun sharedRequestsShowDisclosureAndVerifiedReceipt() = withActivity { activity ->
        val saved = TrackedZcashRequest("ab".repeat(16), WalletNetwork.Testnet, requestTestAddress, 10_000_000)
        val current = requestTestPage(requestTestAddress).copy(zcashHistoryCurrent = true, zcashBalanceAt = nowMillis(),
            trackedMemoReading = true,
            trackedRequests = TrackedRequestsPage("https://wallet.example.invalid/".toHttpUrl(), listOf(saved), 0),
            received = listOf(ReceivedPayment("synthetic-settlement", saved.amount, true, 12, null,
                listOf(saved.memo), false)))
        val request = AtomicReference<TrackedZcashRequest?>()
        val receipt = AtomicReference<String?>()
        show(activity, "Tracked payment requests") {
            TrackedRequestsScreen(current, null, TrackedRequestActions({}, request::set, {}, {}, {}, receipt::set))
        }
        waitFor("Create a shielded Zcash request")
        setText("Amount in ZEC", "0.025")
        centerWalletControl(activity, "Outside observers")
        press("Outside observers")
        press("Service providers")
        waitFor("Connection metadata and requested chain data")
        waitFor("Opening a request never authorizes a transfer.")
        capture(activity, "tracked-request-create-visibility")
        revealOnHome(activity, "Create request link and QR")
        assertNull(find("Create request link and QR", AccessibilityNodeInfo.ACTION_CLICK))
        revealSwapTerm("I reviewed the fields visible before sharing")
        press("I reviewed the fields visible before sharing")
        reveal("Create request link and QR")
        press("Create request link and QR")
        assertEquals(2_500_000L, request.get()?.amount)
        reveal("A confirmed matching payment was received.")
        waitFor("0.1 ZEC request")
        reveal("View receipt")
        capture(activity, "tracked-request-saved")
        press("View receipt")
        assertEquals("synthetic-settlement", receipt.get())
        reveal("Show QR code")
        press("Show QR code")
        reveal("Payment request QR code")
    }

    @Test
    fun sharedRequestReviewRequiresDifferentWalletOnSameNetwork() = withActivity { activity ->
        val request = TrackedZcashRequest("ab".repeat(16), WalletNetwork.Testnet, requestTestAddress, 10_000_000)
        val own = requestTestPage(requestTestAddress)
        val chosen = AtomicReference<TrackedZcashRequest?>()
        val actions = TrackedRequestActions({}, {}, {}, chosen::set, {}, {})
        show(activity, "Own request") { TrackedRequestsScreen(own, request, actions) }
        waitFor("Received payment request")
        capture(activity, "tracked-request-same-wallet")
        revealOnHome(activity, "A wallet cannot pay itself.")
        reveal("Review request in Send")
        assertNull(find("Review request in Send", AccessibilityNodeInfo.ACTION_CLICK))
        show(activity, "Other wallet request") {
            TrackedRequestsScreen(requestTestPage(requestOtherTestAddress), request, actions)
        }
        waitFor("Received payment request")
        reveal("Review request in Send")
        capture(activity, "tracked-request-review")
        press("Review request in Send")
        assertEquals(request, chosen.get())
        centerWalletControl(activity, "Outside observers")
        waitFor("Transaction timing, fees, action count, and expiry")
        press("Outside observers")
        press("Recipient")
        waitFor("Their received amount and any memo")
        capture(activity, "tracked-request-incoming-visibility")
        press("Recipient")
        press("Wallet members")
        waitFor("Payment proposals, recipients, amounts, and approval activity available to wallet members")
    }

    @Test
    fun mainWalletOpensReviewedPaymentLinkFromSend() = withActivity { activity ->
        val payer = requestTestPage(requestOtherTestAddress)
        val request = TrackedZcashRequest("ab".repeat(16), WalletNetwork.Testnet, requestTestAddress, 7_500_000)
        val link = request.link("https://wallet.example.invalid/".toHttpUrl())
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(payer, null, wallet) {} } }
        }
        pressPayments(activity)
        waitFor("Private ZEC on Zcash testnet.")
        press("Open payment request")
        setText("Payment request link", link)
        press("Check request")
        waitFor("Received payment request")
        waitFor("0.075 ZEC")
        automation.waitForIdle(300, 2_000)
        capture(activity, "tracked-request-wallet-review")
        if (activity.resources.configuration.screenWidthDp < 720) {
            press("More")
            waitForWalletMenu(activity)
            press("More")
            waitUntilHidden("Payment links")
        }
        tapWalletControl("Activity")
        waitUntilHidden("Received payment request")
        waitFor("History not fully read")
        pressPayments(activity)
        waitFor("Private ZEC on Zcash testnet.")
        press("Payment requests")
        waitFor("Received payment request")
        waitFor("0.075 ZEC")
        reveal("Close received request")
        press("Close received request")
        waitFor("Open a request link")
        press("Back")
        waitFor("Private ZEC on Zcash testnet.")
    }

    @Test
    fun sharedRequestStaysVisibleWhileTheChosenPayerWalletOpens() = withActivity { activity ->
        val request = TrackedZcashRequest("ac".repeat(16), WalletNetwork.Testnet, requestTestAddress, 7_500_000)
        val origin = "https://wallet.example.invalid/".toHttpUrl()
        val payer = requestTestPage(requestOtherTestAddress).copy(walletName = "Example Testnet payer",
            walletGroup = randomBytes(16).hex(), trackedRequests = TrackedRequestsPage(origin, emptyList(), 0))
        val source = requestTestPage(requestMainAddress, WalletNetwork.Mainnet).copy(
            walletName = "Example Mainnet wallet", walletGroup = randomBytes(16).hex(),
            wallets = listOf(SavedWallet(checkNotNull(payer.walletGroup), payer.walletName, payer.rules),
                SavedWallet(randomBytes(16).hex(), "Example unfinished payer", payer.rules, individualPending = true)))
        val displayed = mutableStateOf(source)
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(displayed.value, null, wallet) {} } }
        }
        pressPayments(activity)
        press("Open payment request")
        setText("Payment request link", request.link(origin))
        press("Check request")
        waitFor("Received payment request")
        centerWalletControl(activity, "Open Example Testnet payer")
        assertFalse(has("Open Example unfinished payer"))
        press("Open Example Testnet payer")
        revealSwapTerm("Opening Example Testnet payer…")

        test.runOnMainSync { displayed.value = WalletPage(loading = false, busy = true) }
        waitFor("0.075 ZEC")
        reveal("Opening Example Testnet payer…")
        assertNull(find("Review request in Send", AccessibilityNodeInfo.ACTION_CLICK))
        test.runOnMainSync { displayed.value = payer.copy(address = null, busy = true) }
        waitFor("Received payment request")
        revealOnHome(activity, "Waiting for wallet details before you can review this request.")
        assertNull(find("Review request in Send", AccessibilityNodeInfo.ACTION_CLICK))
        test.runOnMainSync { displayed.value = payer }
        revealSwapTerm("Review request in Send")
        waitFor("Review request in Send", AccessibilityNodeInfo.ACTION_CLICK)
        assertFalse(has("Request approvals"))
        automation.waitForIdle(300, 2_000)
        capture(activity, "tracked-request-selected-payer")

        test.runOnMainSync { displayed.value = source }
        waitUntilHidden("Received payment request")
        waitFor("Estimated portfolio value")
    }

    @Test
    fun sharedZcashLinkPreservesTheCurrentDraftUntilAccepted() = withActivity { activity ->
        val saved = ZcashSendDraft(ZcashSendFields(listOf(RecipientForm(requestTestAddress, "0.004", "Synthetic manual memo")),
            "Synthetic manual draft"), nowMillis())
        val source = requestTestPage(requestOtherTestAddress).copy(walletGroup = "3".repeat(20), zcashHistoryCurrent = true,
            savedZcashSendDraft = saved, balance = doc("spendable" to 250_000_000L, "max_send" to 249_990_000L))
        val inbox = SharedPaymentInbox()
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(source, null, wallet, sharedPaymentInbox = inbox) {} } }
        }
        val first = encodeZcashPaymentRequest(requestTestAddress, WalletNetwork.Testnet, "0.01")
        val earlier = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, first)
        test.runOnMainSync { assertTrue(inbox.receive(earlier)) }
        waitFor("Review shared payment link")
        press("Use request details")
        waitUntilHidden("Review shared payment link")
        revealOnHome(activity, "0.01")
        val link = encodeZcashPaymentRequest(requestTestAddress, WalletNetwork.Testnet, "0.25", "Example invoice")
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
        test.runOnMainSync { assertTrue(inbox.receive(share)) }
        waitFor("Review shared payment link")
        waitFor("Use request details", AccessibilityNodeInfo.ACTION_CLICK)
        automation.waitForIdle(300, 2_000)
        capture(activity, "shared-zcash-request")
        press("Close request")
        waitUntilHidden("Review shared payment link")
        revealOnHome(activity, "0.01")
        test.runOnMainSync { assertTrue(inbox.receive(share)) }
        waitFor("Review shared payment link")
        press("Use request details")
        waitUntilHidden("Review shared payment link")
        revealOnHome(activity, "0.25")
        assertNull(inbox.link.value)
        press("Back")
        pressPayments(activity)
        revealOnHome(activity, "0.004")
        revealOnHome(activity, "Synthetic manual draft")
        revealOnHome(activity, "Draft saved on this device for 24 hours.")
    }

    @Test
    fun sharedTrackedLinkWaitsForUnlockAndOpensItsReview() = verifyTrackedRequestEntry(false)

    @Test
    fun androidBrowserTrackedLinkWaitsForUnlockAndOpensItsReview() = verifyTrackedRequestEntry(true)

    private fun verifyTrackedRequestEntry(fromBrowser: Boolean) = withActivity { activity ->
        val source = requestTestPage(requestOtherTestAddress).copy(protection = DeviceProtection.Locked)
        val displayed = mutableStateOf(source)
        val inbox = SharedPaymentInbox()
        val tracked = TrackedZcashRequest("ab".repeat(16), WalletNetwork.Testnet, requestTestAddress, 7_500_000)
        val share = if (fromBrowser) trackedRequestHandoff(tracked) else Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, tracked.link("https://wallet.example.invalid/".toHttpUrl()))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            assertTrue(inbox.receive(share))
            activity.setContent { ZigsTheme { WalletScreen(displayed.value, null, wallet, sharedPaymentInbox = inbox) {} } }
        }
        waitFor("Unlock Zigs")
        assertFalse(has("Review shared payment link"))
        assertFalse(has("0.075 ZEC"))
        test.runOnMainSync { displayed.value = source.copy(protection = DeviceProtection.Unlocked) }
        waitFor("Review shared payment link")
        assertFalse(has("Request approvals"))
        if (fromBrowser) {
            automation.waitForIdle(400, 2_000)
            capture(activity, "tracked-payment-app-review")
        }
        press("Open tracked request")
        waitUntilHidden("Review shared payment link")
        waitFor("Received payment request")
        waitFor("0.075 ZEC")
        assertFalse(has("Request approvals"))
        assertNull(inbox.link.value)
    }

    @Test
    fun sharedPrivateSolanaLinkSelectsItsAssetAndSendDraft() = withActivity { activity ->
        val mode = SolanaSetupMode.PrivateMainnet
        val walletAddress = "solana-mainnet:" + "ab".repeat(99)
        val recipient = "solana-mainnet:$solanaRequestReceiver"
        val source = requestTestPage(requestMainAddress, WalletNetwork.Mainnet).copy(
            solanaMode = mode, privateSolanaProving = PrivateSolanaProvingState(enabled = true),
            privateSolana = SolanaSetupState("Private Solana address ready",
                privateIdentity = PrivateSolanaIdentity(walletAddress, "synthetic-fee", mode)))
        val inbox = SharedPaymentInbox()
        val link = encodePrivateSolanaPaymentRequest(recipient, WalletNetwork.Mainnet, ReceiveAsset.Usdc, "0.125")
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(source, null, wallet, sharedPaymentInbox = inbox) {} } }
            assertTrue(inbox.receive(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link))))
        }
        waitFor("Review shared payment link")
        reveal("Use request details")
        press("Use request details")
        waitUntilHidden("Review shared payment link")
        revealOnHome(activity, "Amount in USDC")
        revealOnHome(activity, "0.125")
        assertNull(inbox.link.value)
    }

    @Test
    fun privateSolanaAmountRequestCopiesAndPrefillsTheSelectedAsset() = withActivity { activity ->
        val recipient = "solana-mainnet:$solanaRequestReceiver"
        val mode = SolanaSetupMode.PrivateMainnet
        val walletPage = requestTestPage(requestMainAddress, WalletNetwork.Mainnet).copy(
            solanaMode = mode, privateSolanaPrograms = SolanaProgramStatus.Verified,
            privateSolanaProving = PrivateSolanaProvingState(enabled = true),
        )
        fun withIdentity(address: String) = walletPage.copy(privateSolana = SolanaSetupState("Private Solana address ready",
            privateIdentity = PrivateSolanaIdentity(address, "synthetic-fee", mode)))
        val state = mutableStateOf(withIdentity(recipient))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(state.value, null, wallet) {} } }
        }
        revealOnHome(activity, "Receive")
        press("Receive")
        waitFor("Close Receive")
        automation.waitForIdle(300, 2_000)
        automation.clearCache()
        tapWalletControl("USDC")
        automation.waitForIdle(300, 2_000)
        capture(activity, "private-solana-receive-request-tab")
        reveal("Private USDC address")
        reveal("Request an amount")
        press("Request an amount")
        reveal("Request amount in USDC")
        setText("Request amount in USDC", "9.000001")
        reveal("Copy request link")
        press("Copy request link")
        val copied = AtomicReference<String>()
        test.runOnMainSync {
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            copied.set(clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            clipboard.clearPrimaryClip()
        }
        assertEquals("solana:$recipient?amount=9.000001&asset=USDC", copied.get())
        press("Close Receive")
        test.runOnMainSync { state.value = withIdentity("solana-mainnet:" + "ab".repeat(99)) }
        pressPayments(activity)
        press("Open payment request")
        setText("Payment request link", copied.get())
        press("Check request")
        reveal("9.000001 USDC")
        waitFor("Solana Mainnet")
        automation.waitForIdle(300, 2_000)
        capture(activity, "private-solana-import-request")
        reveal("Use request details")
        press("Use request details")
        waitFor("Send from private Solana")
        reveal(recipient)
        reveal("9.000001")
        assertFalse(has("Request approvals"))
        press("Open payment request")
        setText("Payment request link", "solana:$recipient?amount=0.125")
        press("Check request")
        reveal("This link does not name an asset. Confirm SOL or USDC with the sender.")
        waitUntilHidden("Use request details")
        reveal("Requested asset")
        press("USDC")
        reveal("Use request details")
        press("Use request details")
        reveal("0.125")
    }

    @Test
    fun securityShowsLocalChecksAndEstimatesMissingDevices() = withActivity { activity ->
        val verifiedDevices = listOf(
            SecuritySigner(1, "Example signer A", here = true, verified = true, report = null),
            SecuritySigner(2, "Example signer B", here = false, verified = true,
                report = mapOf(BackupChain.Zcash to BackupProgress.Checked)),
            SecuritySigner(3, "Example signer C", here = false, verified = true, report = null),
        )
        val security = WalletSecurityPage(verifiedDevices, true, mapOf(BackupChain.Zcash to BackupProgress.Checked),
            solanaPending = false)
        val secured = page.copy(security = security, protection = DeviceProtection.Unlocked,
            walletSigningSeat = 1, setup = SetupState("Wallet ready", wallet = doc("address" to requestTestAddress)))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(secured, null, wallet) {} } }
        }
        press("More")
        waitForWalletMenu(activity)
        if (activity.resources.configuration.screenWidthDp < 720) {
            reveal("Show wallet settings links")
            press("Show wallet settings links")
        }
        revealSwapTerm("Security & access")
        press("Security & access")
        waitFor("3 of 3 checks complete")
        automation.waitForIdle(300, 2_000)
        capture(activity, "wallet-security")
        val scroll = AtomicReference<ScrollState>()
        val opened = AtomicBoolean(false)
        showWithScroll(activity, "Security scenario") {
            scroll.set(it)
            WalletSecurityScreen(secured, WalletSecurityActions({}, {}, { opened.set(true) }, {}, {}, {}, {}))
        }
        waitForSecurityScroll(scroll)
        revealSecurityControl(scroll, "Zcash · Reported checked")
        revealSecurityControl(scroll, "Check after losing a device", clickable = true)
        press("Check after losing a device")
        revealSecurityControl(scroll, "Device 2 · Example signer B", clickable = true)
        press("Device 2 · Example signer B")
        revealSecurityControl(scroll, "2 available in this scenario · 2 required")
        revealSecurityControl(scroll, "Device 3 · Example signer C", clickable = true, backward = true)
        press("Device 3 · Example signer C")
        revealSecurityControl(scroll, "Too few devices to meet the approval rule.")
        automation.waitForIdle(300, 2_000)
        capture(activity, "wallet-security-device-loss")
        revealSecurityControl(scroll, "Check recovery file", clickable = true, backward = true)
        press("Check recovery file")
        assertTrue(opened.get())
        scroll.set(null)
        showWithScroll(activity, "Check saved recovery") {
            scroll.set(it)
            CheckRecoveryScreen(secured, { _, _ -> error("No file is selected") }, {})
        }
        waitForSecurityScroll(scroll)
        revealSecurityControl(scroll, "Choose a recovery file")
        capture(activity, "wallet-recovery-check")
        revealSecurityControl(scroll, "Check saved file")
        assertNull(find("Check saved file", AccessibilityNodeInfo.ACTION_CLICK))
    }

    @Test
    fun nativeSettingsOpenFromMoreAndExplainMemoRetrieval() = withActivity { activity ->
        val opened = page.copy(walletGroup = "4".repeat(20), walletDescription = "Example note",
            providerHosts = WalletProviderHosts("chain.example.invalid", "relay.example.invalid"),
            setup = SetupState("Wallet ready", wallet = doc("address" to zecAddress), joined = 3))
        lateinit var wallet: WalletViewModel
        val renderedAppearance = AtomicReference<WalletAppearance>()
        test.runOnMainSync {
            wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent {
                val settings by wallet.devicePreferences.settings.collectAsState()
                SideEffect { renderedAppearance.set(settings.appearance) }
                ZigsTheme(settings.appearance) { WalletScreen(opened, null, wallet) {} }
            }
        }
        press("More")
        waitForWalletMenu(activity)
        if (activity.resources.configuration.screenWidthDp < 720) {
            automation.waitForIdle(400, 2_000)
            capture(activity, "standard-wallet-more")
            waitFor("Payment requests", AccessibilityNodeInfo.ACTION_CLICK)
            press("Payment links")
            waitUntilHidden("Payment requests")
            press("Payment links")
            press("Payment requests")
            waitUntilHidden("Payment links")
            waitFor("Payment requests")
            press("Back")
            waitForWalletMenu(activity)
            val preferences = wallet.devicePreferences
            val original = preferences.settings.value.appearance
            try {
                for (appearance in listOf(WalletAppearance.Light, WalletAppearance.Dark, WalletAppearance.System)) {
                    val label = "${appearance.label} appearance"
                    press(label)
                    assertEquals(appearance, preferences.settings.value.appearance)
                    waitForMenuAppearance(appearance, renderedAppearance)
                    automation.waitForIdle(300, 2_000)
                    capture(activity, "standard-wallet-more-${appearance.wire}")
                }
            } finally {
                test.runOnMainSync { preferences.setAppearance(original) }
            }
            val metrics = activity.resources.displayMetrics
            val outside = "input tap ${metrics.widthPixels / 2} ${(48 * metrics.density).toInt()}"
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(outside)).use { it.readBytes() }
            waitUntilHidden("Show wallet settings links")
            press("More")
            waitForWalletMenu(activity)
            press("More")
            waitUntilHidden("Show wallet settings links")
            press("More")
            waitForWalletMenu(activity)
        }
        reveal("Settings")
        press("Settings")
        waitFor("This device")
        waitFor("Appearance")
        automation.waitForIdle(300, 2_000)
        capture(activity, "wallet-settings")
        press("Back")
        waitForWalletMenu(activity)

        val scroll = AtomicReference<ScrollState>()
        val scope = AtomicReference(IncomingMemoScope.Off)
        val description = AtomicReference("")
        val displayed = mutableStateOf(opened)
        showWithScroll(activity, "Settings controls") {
            scroll.set(it)
            WalletSettingsScreen(displayed.value, WalletDeviceSettings(), WalletSettingsActions(
                {}, {}, { next ->
                    description.set(next)
                    displayed.value = displayed.value.copy(walletDescription = next)
                }, { choice ->
                    displayed.value = displayed.value.copy(trackedMemoReading = choice == IncomingMemoScope.SavedRequests,
                        incomingMemoReading = choice == IncomingMemoScope.All)
                    scope.set(choice)
                }, {}, {}, {}, {}, null, {}))
        }
        waitForSecurityScroll(scroll)
        revealSecurityControl(scroll, "Wallet description", clickable = true)
        press("Wallet description")
        revealSecurityControl(scroll, "Edit wallet description")
        setText("Edit wallet description", "  Updated note  ")
        revealSecurityControl(scroll, "Save description", clickable = true)
        press("Save description")
        waitFor("Updated note")
        assertEquals("Updated note", description.get())
        revealSecurityControl(scroll, "Incoming payment memos", clickable = true)
        assertFalse(has("All payments"))
        press("Incoming payment memos")
        revealSecurityControl(scroll,
            "To read a memo, Zigs asks the chain service for the full paying transaction. The service learns which transactions pay this wallet.")
        runBlocking(Dispatchers.Main) {
            val scroller = scroll.get()
            scroller.scrollTo(scroller.maxValue)
        }
        waitFor("Data providers and privacy")
        waitFor("All payments", AccessibilityNodeInfo.ACTION_CLICK)
        automation.waitForIdle(300, 2_000)
        capture(activity, "wallet-settings-memos")
        selectWalletOption(activity, "All payments")
        assertEquals(IncomingMemoScope.All, scope.get())
        waitUntilHidden("Off")
        automation.waitForIdle(300, 2_000)
        runBlocking(Dispatchers.Main) {
            val scroller = scroll.get()
            scroller.scrollTo(scroller.maxValue)
        }
        capture(activity, "wallet-settings-all-memos")
        revealSecurityControl(scroll, "Turn off", clickable = true, backward = true)
        selectWalletOption(activity, "Turn off")
        assertEquals(IncomingMemoScope.Off, scope.get())
    }

    private fun waitForSecurityScroll(reference: AtomicReference<ScrollState>) {
        val until = SystemClock.elapsedRealtime() + 6_000
        while (reference.get()?.maxValue?.let { it < Int.MAX_VALUE } != true && SystemClock.elapsedRealtime() < until) {
            SystemClock.sleep(80)
        }
        assertTrue("The security screen was not measured", reference.get()?.maxValue?.let { it < Int.MAX_VALUE } == true)
        automation.waitForIdle(160, 2_000)
    }

    private fun revealSecurityControl(
        reference: AtomicReference<ScrollState>, label: String, clickable: Boolean = false, backward: Boolean = false,
    ) {
        val click = AccessibilityNodeInfo.ACTION_CLICK.takeIf { clickable }
        repeat(32) {
            if (find(label, click) != null) return
            runBlocking(Dispatchers.Main) {
                val scroller = reference.get()
                scroller.scrollTo((scroller.value + if (backward) -120 else 120).coerceIn(0, scroller.maxValue))
            }
            automation.waitForIdle(100, 1_000)
        }
        waitFor(label, click)
    }

    @Test
    fun businessPaymentOffersTheSavedSourceWalletBeforeReview() = withActivity { activity ->
        lateinit var wallet: WalletViewModel
        test.runOnMainSync { wallet = ViewModelProvider(activity)[WalletViewModel::class.java] }
        val source = "3".repeat(20)
        val row = BusinessBatchRow("5".repeat(32), "Example supplier", BusinessPaymentRoute.ZecShielded, "u1" + "r".repeat(70),
            "100001", null, null, "awaiting-wallet-proposal", 1, null, null, null, null, false, null)
        val batch = BusinessBatch("1".repeat(32), source, "6".repeat(32), "Example suppliers", BusinessBatchKind.Payout,
            listOf(row), 2, "approval-pending", mapOf(SwapAsset.Zec to "100001"), null, null, null, null)
        val signer = SavedWallet(source, "Example operating wallet", page.rules, signer = true)
        val other = page.copy(walletGroup = "4".repeat(20), walletName = "Example personal wallet")
        show(activity, "Business source wallet") {
            Column { BusinessBatchWalletAction(other.copy(wallets = listOf(signer)), batch, row, true, wallet) }
        }
        waitFor("This payment is reviewed in Example operating wallet. Opening it closes Example personal wallet.")
        waitFor("Open Example operating wallet")
        show(activity, "Business source wallet unavailable") {
            Column { BusinessBatchWalletAction(other.copy(wallets = listOf(signer.copy(signer = false))), batch, row, true, wallet) }
        }
        waitFor("Open the source wallet on one of its signing devices to review this payment.")
        assertFalse(has("Open Example operating wallet"))
        show(activity, "Business source wallet not permitted") {
            Column { BusinessBatchWalletAction(other.copy(wallets = listOf(signer)), batch, row, false, wallet) }
        }
        waitFor("A reviewer assigned to this wallet can prepare its payment proposal.")
        assertFalse(has("Open Example operating wallet"))
    }

    @Test
    fun businessCsvPasteShowsItsErrorsBesideTheCheckAction() = withActivity { activity ->
        val rows = listOf(BusinessBatchEntry(label = "Example supplier"))
        val editor = BatchEditor(null, BusinessBatchKind.Payout, BusinessBatchInput("Example suppliers", rows))
        show(activity, "Business CSV paste") {
            BusinessBatchEditor(editor, emptyList(), false, {}, {}, {})
        }
        setText("CSV content (optional)", "name,amount")
        press("Check CSV content")
        waitFor("Use the batch CSV column names and order.")
        waitFor("Example supplier")
        val field = waitFor("CSV content (optional)", action = AccessibilityNodeInfo.ACTION_SET_TEXT)
        val oversized = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "a".repeat(maximumBusinessBatchCsv + 1))
        }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, oversized)
        waitFor("Split this CSV into smaller files.")
        waitFor("Example supplier")
        val route = BusinessPaymentRoute.ZecShielded
        val zero = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                "$businessBatchCsvHeader\nImported supplier,${route.asset.symbol},${route.wire},not-an-address,0,")
        }
        assertTrue(waitFor("CSV content (optional)", action = AccessibilityNodeInfo.ACTION_SET_TEXT)
            .performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, zero))
        press("Check CSV content")
        waitFor("Row 1. Enter a positive amount within the supported range.")
        waitFor("Example supplier")
    }

    @Test
    fun businessPreviewAndVerifiedTreasuryUseDistinctStates() = withActivity { activity ->
        lateinit var wallet: WalletViewModel
        test.runOnMainSync { wallet = ViewModelProvider(activity)[WalletViewModel::class.java] }
        val snapshot = BusinessSnapshot("1".repeat(32), "Example operating company",
            BusinessMember("2".repeat(64), "1".repeat(32), "Example bookkeeper", BusinessRole.Bookkeeper,
                "accepted", 1, mapOf("3".repeat(20) to setOf(BusinessDuty.Treasury))),
            listOf(BusinessWallet("3".repeat(20), "Operating wallet")), 1, 10, null, null, false, false)
        val preview = BusinessPage("https://example.invalid/", available = false, unavailable = true)
        show(activity, "Business preview") {
            BusinessScreen(page.copy(business = preview), wallet, "", {}, {}, {}, {}, {}, {})
        }
        waitFor("Business")
        waitFor("Verified Business access is currently unavailable.")
        revealSwapTerm("1 SOL per business per month")
        revealSwapTerm("Example treasury")
        waitFor("120.50 USDC")
        assertFalse(has("Example operating company"))
        val treasury = BusinessTreasury(listOf(BusinessTreasuryWallet(snapshot.wallets.single(),
            listOf(BusinessBalance(SwapAsset.Sol, "1250000001", "current"),
                BusinessBalance(SwapAsset.Zec, null, "stale")), emptyList())), null)
        show(activity, "Verified Business treasury") {
            val verified = preview.copy(available = true, unavailable = false, snapshot = snapshot,
                section = BusinessSection.Treasury, treasury = treasury)
            BusinessScreen(page.copy(business = verified), wallet, "", {}, {}, {}, {}, {}, {})
        }
        waitFor("Example operating company")
        revealSwapTerm("1.250000001 SOL")
        revealSwapTerm("Balance out of date")
        assertFalse(has("Team"))
        assertFalse(has("Example treasury"))
        show(activity, "Enterprise preview") { EnterpriseScreen() }
        waitFor("Enterprise preview")
        revealSwapTerm("Contact sales")
    }

    @Test
    fun treasuryOpensExactPendingPayoutAndPayrollForAuthorizedMembers() = withActivity { activity ->
        val scopeId = "1".repeat(32)
        val wallet = BusinessWallet("3".repeat(20), "Example operating wallet")
        val duties = setOf(BusinessDuty.Treasury, BusinessDuty.Payouts, BusinessDuty.Payroll)
        val member = BusinessMember("2".repeat(64), scopeId, "Example admin", BusinessRole.Admin,
            "accepted", 1, mapOf(wallet.id to duties))
        val scope = BusinessSnapshot(scopeId, "Example Business", member, listOf(wallet), 1, 10, null, null, false, false)
        val payout = BusinessPendingReview("4".repeat(32), BusinessBatchKind.Payout, "approval-pending", listOf("0.3 ZEC"))
        val payroll = BusinessPendingReview("5".repeat(32), BusinessBatchKind.Payroll, "partial", listOf("2.50 USDC"))
        val treasury = BusinessTreasury(listOf(BusinessTreasuryWallet(wallet, emptyList(), listOf(payout, payroll))), null)
        val opened = AtomicReference<Pair<String, BusinessPendingReview>>()

        show(activity, "Business Treasury") {
            BusinessTreasuryScreen(treasury, scope, false) { id, pending -> opened.set(id to pending) }
        }
        revealOnHome(activity, "Open payout details")
        capture(activity, "business-treasury-pending-review")
        press("Open payout details")
        assertEquals(wallet.id to payout, opened.get())
        revealOnHome(activity, "Open pay run")
        press("Open pay run")
        assertEquals(wallet.id to payroll, opened.get())
        capture(activity, "business-treasury-pending-reviews")

        val observer = scope.copy(member = member.copy(grants = mapOf(wallet.id to setOf(BusinessDuty.Treasury))))
        show(activity, "Business Treasury read-only") {
            ScreenTitle("Treasury observer")
            BusinessTreasuryScreen(treasury, observer, false) { _, _ -> error("The observer opened a review.") }
        }
        waitFor("Treasury observer")
        revealOnHome(activity, "2.50 USDC")
        assertFalse(has("Open payout details"))
        assertFalse(has("Open pay run"))
    }

    @Test
    fun businessWalletReviewShowsSlotUseAndUnfinishedSetup() = withActivity { activity ->
        lateinit var wallet: WalletViewModel
        test.runOnMainSync { wallet = ViewModelProvider(activity)[WalletViewModel::class.java] }
        val scope = "1".repeat(32)
        val actor = "2".repeat(64)
        val origin = "https://example.invalid/"
        val rules = WalletRules(2, 2, WalletNetwork.Mainnet)
        val snapshot = BusinessSnapshot(scope, "Example operations",
            BusinessMember(actor, scope, "Example admin", BusinessRole.Admin, "accepted", 1, emptyMap()),
            emptyList(), 1, 10, "active", nowMillis() + 86_400_000, false, true)
        val form = WalletForm(walletName = "Example operating wallet", signerName = "Example signer", rules = rules)
        show(activity, "Business wallet review") { CreateReview(form, false, DeviceProtection.Unlocked, snapshot) {} }
        waitFor("Example operations")
        waitFor("1 of 10 in use")
        revealSwapTerm("Zcash mainnet")
        revealSwapTerm("2 of 2 devices")
        revealSwapTerm("Start wallet setup")

        val pending = SavedWallet("4".repeat(20), form.walletName, rules, BusinessWalletCreation(scope, actor, "3".repeat(32), origin))
        val full = BusinessPage(origin, available = true, snapshot = snapshot.copy(walletCount = 10))
        show(activity, "Resume Business wallet") {
            BusinessScreen(page.copy(business = full, wallets = listOf(pending)), wallet, "", {}, {}, {}, {}, {}, {},
                createWallet = {})
        }
        revealSwapTerm("Resume Business wallet setup")
        assertFalse(has("Create Business wallet"))
    }

    @Test
    fun setupPlanReviewSeparatesTheWalletPriceFromOptionalPro() = withActivity { activity ->
        val chosen = mutableStateOf(false)
        val review = mutableStateOf(false)
        val offer = WalletSetupOffer(individualWalletPrice, billingReady = true)
        val form = WalletForm(walletName = "Example wallet", signerName = "Example signer")
        val scroll = AtomicReference<ScrollState>()
        showWithScroll(activity) {
            scroll.set(it)
            if (review.value) CreateReview(form.copy(addPro = chosen.value), false, DeviceProtection.Unlocked,
                setupOffer = offer) {} else ChooseWalletSetupPlan(offer, false, chosen.value,
                password = "", updatePassword = {}, choosePro = { chosen.value = it }, refresh = {},
                next = { review.value = true }, openBusiness = {})
        }
        waitFor("Choose your wallet plan")
        waitFor("0.1 SOL one time")
        revealSwapTerm("Add Pro after setup")
        press("Add Pro after setup")
        assertTrue(chosen.value)
        automation.waitForIdle(300, 2_000)
        capture(activity, "create-wallet-plan")
        revealSwapTerm("Use this plan")
        press("Use this plan")
        runBlocking(Dispatchers.Main) { scroll.get().scrollTo(0) }
        waitFor("Review your wallet")
        revealSwapTerm("0.1 SOL one time")
        revealSwapTerm("0.2 SOL per wallet per month")
        revealSwapTerm("Review private payment")
    }

    @Test
    fun individualCheckoutKeepsSetupUnavailableUntilTheOriginalReceiptIsVerified() = withActivity { activity ->
        val now = nowMillis()
        val terms = WalletPlanInvoiceTerms("1".repeat(20), "2".repeat(32), "3".repeat(64), 0,
            BusinessBillingNetwork.Mainnet, "solana-mainnet:" + "ab".repeat(99), now, now + invoiceDuration, "4".repeat(32))
        val original = IndividualCheckout(terms.wallet, "Example wallet", individualWalletPrice,
            WalletPlanInvoice(terms, BusinessInvoiceStatus.Pending))
        val shown = mutableStateOf(original)
        val scroll = AtomicReference<ScrollState>()
        showWithScroll(activity) {
            scroll.set(it)
            IndividualWalletCheckoutScreen(shown.value, false, {}, {}, {})
        }
        waitFor("Plan checkout")
        revealSwapTerm("0.1 SOL")
        revealSwapTerm("Solana Mainnet")
        revealSwapTerm("Show destination")
        press("Show destination")
        revealSwapTerm("Copy destination")
        revealSwapTerm("Private receipt reference")
        waitFor("Private receipt reference", AccessibilityNodeInfo.ACTION_SET_TEXT)
        revealSwapTerm("Check private payment")
        assertNull(find("Check private payment", AccessibilityNodeInfo.ACTION_CLICK))
        assertFalse(has("Start wallet setup"))

        test.runOnMainSync {
            shown.value = original.copy(invoice = WalletPlanInvoice(terms, BusinessInvoiceStatus.Paid, now), authorized = true)
        }
        runBlocking(Dispatchers.Main) { scroll.get().scrollTo(0) }
        revealSwapTerm("Payment confirmed")
        revealSwapTerm("Start wallet setup")
        assertFalse(has("Check private payment"))
    }

    @Test
    fun individualProOpensFromTheWalletMenuAndReturnsFromConversion() = withActivity { activity ->
        val standard = page.copy(walletPro = WalletProPage(status = WalletProStatus(nowMillis(), true, null)))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(standard, null, wallet) {} } }
        }
        press("More")
        waitForWalletMenu(activity)
        reveal("Wallet plan", scrolls = 8)
        press("Wallet plan")
        waitFor("Individual")
        revealBySwiping(activity, "Convert to Business")
        press("Convert to Business")
        waitFor("Check conversion requests")
        press("Back")
        waitFor("Individual")
    }

    @Test
    fun individualProShowsThePlanAndOriginalInvoiceDuringConfirmation() = withActivity { activity ->
        val now = nowMillis()
        val standard = page.copy(walletPro = WalletProPage(status = WalletProStatus(now, true, null)))
        val display = mutableStateOf(standard)
        lateinit var wallet: WalletViewModel
        test.runOnMainSync { wallet = ViewModelProvider(activity)[WalletViewModel::class.java] }
        show(activity, "Example plans") { WalletPlanScreen(display.value, wallet, openBusiness = {}, convert = {}) }
        waitFor("Wallet plan")
        waitFor("Individual")
        revealSwapTerm("0.2 SOL per wallet per month")
        revealSwapTerm("Upgrade to Pro")
        automation.waitForIdle(300, 2_000)
        capture(activity, "wallet-pro-plans")

        val terms = WalletPlanInvoiceTerms("1".repeat(20), "2".repeat(32), "3".repeat(64), 0,
            BusinessBillingNetwork.Mainnet, "solana-mainnet:" + "ab".repeat(99), now, now + invoiceDuration)
        val invoice = WalletPlanInvoice(terms, BusinessInvoiceStatus.Pending)
        test.runOnMainSync { display.value = standard.copy(walletPro = standard.walletPro?.copy(invoice = invoice)) }
        revealSwapTerm("Private SOL invoice")
        revealSwapTerm("0.2 SOL")
        revealSwapTerm("Solana Mainnet")
        revealSwapTerm("Show destination")
        press("Show destination")
        revealSwapTerm("Copy destination")
        automation.waitForIdle(300, 2_000)
        capture(activity, "wallet-pro-invoice")

        test.runOnMainSync {
            display.value = standard.copy(walletPro = standard.walletPro?.copy(
                invoice = invoice.copy(receipt = BusinessReceiptStatus.Pending)))
        }
        waitUntilHidden("Copy destination")
        revealSwapTerm("Awaiting confirmation")
        revealSwapTerm("Private receipt reference")
        assertFalse(has("Request a new invoice"))
    }

    @Test
    fun businessConversionShowsSignerAndAdminActionsAtTheRightSteps() = withActivity { activity ->
        lateinit var wallet: WalletViewModel
        test.runOnMainSync { wallet = ViewModelProvider(activity)[WalletViewModel::class.java] }
        val now = nowMillis()
        val scope = "1".repeat(32)
        val actor = "2".repeat(64)
        val binding = BusinessConversionBinding("3".repeat(20), scope, "4".repeat(32), actor)
        val request = BusinessConversionRequest(binding, 1, now)
        val waiting = BusinessConversionReview(request, mapOf(1 to now))
        val signer = page.copy(walletSigningSeat = 2,
            businessConversion = BusinessConversionPage(reviews = listOf(waiting)))
        show(activity, "Business conversion signer") { BusinessConversionScreen(signer, wallet, {}) {} }
        waitFor("Wallet plan")
        waitFor("2 of 3 devices")
        revealSwapTerm("1 of 2 required")
        revealSwapTerm("Approve on this device")
        assertFalse(has("Apply Business conversion"))

        val workspace = BusinessSnapshot(scope, "Example conversion Business",
            BusinessMember(actor, scope, "Example admin", BusinessRole.Admin, "accepted", 1, emptyMap()),
            emptyList(), 1, 10, "active", now + 86_400_000, false, true)
        val ready = BusinessConversionReview(request, mapOf(1 to now, 2 to now))
        show(activity, "Business conversion admin") {
            val billingAdmin = page.copy(walletSigningSeat = 1, protection = DeviceProtection.Unlocked,
                businessConversion = BusinessConversionPage(listOf(workspace), listOf(ready), binding, billingActor = actor))
            BusinessConversionScreen(billingAdmin, wallet, {}) {}
        }
        revealSwapTerm("2 of 2 required")
        revealSwapTerm("Apply Business conversion")
        assertFalse(has("Approve on this device"))
    }

    @Test
    fun businessAccountingReviewsTheSelectedDatesAndPreventsEmptyOrExpiredSaves() = withActivity { activity ->
        val businessWallet = BusinessWallet("3".repeat(20), "Example operating wallet")
        val from = LocalDate.of(2026, 2, 1)
        val to = LocalDate.of(2026, 2, 3)
        val reviewed = BusinessExportPreview(BusinessExportScope(businessWallet.id, from, to, null),
            3, "4".repeat(64), nowMillis() + 240_000)
        show(activity, "Business accounting dates") {
            BusinessAccountingExport(BusinessAccountingPage(), businessWallet, false, {}, { _, _ -> })
        }
        waitFor("Example operating wallet")
        revealSwapTerm("Choose start date")
        press("Choose start date")
        waitFor("Start date")
        waitFor("Use date")
        press("Cancel")
        revealSwapTerm("Choose end date")

        val canSave = AtomicBoolean(false)
        val reviewedScroll = AtomicReference<ScrollState>()
        showWithScroll(activity, "Reviewed accounting export") { scroll ->
            reviewedScroll.set(scroll)
            AccountingPreview(reviewed, businessWallet.label, null, false) { canSave.set(true) }
        }
        waitFor("3 export rows")
        waitFor("2026-02-01 to 2026-02-03")
        revealSwapTerm("Show export fields")
        press("Show export fields")
        scrollToEnd(reviewedScroll)
        press("Save reviewed CSV")
        assertTrue(canSave.get())

        show(activity, "Empty accounting export") { AccountingPreview(reviewed.copy(rows = 0), businessWallet.label, null, false) {} }
        waitFor("No records in this scope")
        revealSwapTerm("Save reviewed CSV")
        assertEquals(null, find("Save reviewed CSV", AccessibilityNodeInfo.ACTION_CLICK))

        show(activity, "Expired accounting export") {
            AccountingPreview(reviewed.copy(expiresAt = nowMillis() - 1), businessWallet.label, null, false) {}
        }
        revealSwapTerm("Export review expired. Preview the export again.")
        revealSwapTerm("Save reviewed CSV")
        assertEquals(null, find("Save reviewed CSV", AccessibilityNodeInfo.ACTION_CLICK))
    }

    @Test
    fun businessRecipientReviewShowsBothDestinationsAndRequiresAnotherReviewer() = withActivity { activity ->
        val actor = "1".repeat(64)
        val old = BusinessDestination("Supplier", BusinessPaymentRoute.ZecShielded, "u1" + "q".repeat(65),
            RecipientVisibility.Business)
        val next = BusinessDestination("Supplier", BusinessPaymentRoute.SolPrivate, "solana-mainnet:" + "ab".repeat(99))
        val change = PendingBusinessDestination(next, actor, "2".repeat(32), old.address)
        val entry = BusinessRecipientRecord("3".repeat(32), "4".repeat(20), 2, old, change, false, actor)
        show(activity, "Business recipient author") {
            BusinessRecipientReview(entry, actor, false, true, {}) {}
        }
        waitFor("Destination change pending")
        waitFor("Current destination")
        revealSwapTerm(old.address)
        revealSwapTerm("Proposed destination")
        revealSwapTerm(next.address)
        revealSwapTerm("Waiting for another reviewer.")
        assertFalse(has("Approve shown destination"))

        val approved = AtomicBoolean(false)
        show(activity, "Independent recipient review") {
            BusinessRecipientReview(entry, "5".repeat(64), false, true, null) { approved.set(true) }
        }
        revealSwapTerm("Approve shown destination")
        press("Approve shown destination")
        waitFor("Approve the proposed address, payment route, and visibility for Supplier?")
        press("Approve shown destination")
        assertTrue(approved.get())

        val sharedScroll = AtomicReference<ScrollState>()
        showWithScroll(activity, "Shared recipient review") { scroll ->
            sharedScroll.set(scroll)
            BusinessRecipientReview(entry.copy(shared = true), "5".repeat(64), false, true, null) {}
        }
        waitFor("Managed in the originating wallet.")
        scrollToEnd(sharedScroll)
        assertFalse(has("Approve shown destination"))
    }

    @Test
    fun businessPayrollShowsExactTotalsAndRequiresAFreshReviewBeforeQueueing() = withActivity { activity ->
        val actor = "1".repeat(64)
        val review = BusinessBatchReview("2".repeat(64), nowMillis() + 180_000, actor)
        val batch = BusinessBatch("3".repeat(32), "4".repeat(20), "5".repeat(32), "Example pay run",
            BusinessBatchKind.Payroll, emptyList(), 1, "reviewed", mapOf(SwapAsset.Sol to "500000001"),
            null, review, null, null)
        val queued = AtomicBoolean(false)
        show(activity, "Review private payroll") {
            BusinessBatchReviewSummary(batch, "Example payroll wallet", actor)
            BusinessBatchQueueAction(batch, actor, false) { queued.set(true) }
        }
        waitFor("Example payroll wallet")
        waitFor("0.500000001 SOL")
        revealSwapTerm("Queue for wallet review")
        press("Queue for wallet review")
        assertTrue(queued.get())
        val expired = batch.copy(review = review.copy(expiry = nowMillis() - 1))
        show(activity, "Expired pay run review") {
            BusinessBatchReviewSummary(expired, "Example payroll wallet", actor)
            BusinessBatchQueueAction(expired, actor, false) {}
        }
        revealSwapTerm("The review expired. Refresh the current terms.")
        assertFalse(has("Queue for wallet review"))
    }

    @Test
    fun businessExpenseReviewShowsExactAmountAndReceiptBeforeSubmitting() = withActivity { activity ->
        val receipt = BusinessExpenseReceipt(BusinessReceiptType.Pdf, "%PDF-1.7".encodeToByteArray().base64())
        val address = "u1" + "r".repeat(70)
        val terms = BusinessExpenseInput("Example expense", address = address, amount = "0.00100001", receipt = receipt).terms()
        val submitted = AtomicBoolean(false)
        val scroll = AtomicReference<ScrollState>()
        showWithScroll(activity, "Business expense review") { state ->
            scroll.set(state)
            BusinessExpenseReview("Example expense wallet", terms, false, {}) { submitted.set(true) }
        }
        waitFor("Example expense wallet")
        waitFor("Example expense")
        revealSwapTerm("0.00100001 ZEC")
        revealSwapTerm("Private Zcash")
        revealSwapTerm("PDF · 8 bytes")
        assertFalse(submitted.get())
        scrollToEnd(scroll)
        waitFor("Submitting uploads this receipt to the Business workspace. Another reviewer must approve the claim.")
        press("Submit claim for review")
        assertTrue(submitted.get())
    }

    @Test
    fun businessScheduleReviewShowsExactTimingAndCreatesOnlyDrafts() = withActivity { activity ->
        val zone = ZoneId.of("America/New_York")
        val due = scheduleInstant(LocalDate.of(2026, 11, 1), LocalTime.of(1, 30), zone)
        assertEquals(Instant.parse("2026-11-01T05:30:00Z").toEpochMilli(), due)
        assertTrue(runCatching { scheduleInstant(LocalDate.of(2026, 3, 8), LocalTime.of(2, 30), zone) }.isFailure)
        val terms = BusinessScheduleTerms("1".repeat(32), due, BusinessScheduleCadence.Weekly)
        val saved = AtomicBoolean(false)
        val scroll = AtomicReference<ScrollState>()
        showWithScroll(activity, "Payout schedule review") { state ->
            scroll.set(state)
            BusinessScheduleReview(terms, "Example source wallet", "Example template", zone, due - 1,
                false, {}) { saved.set(true) }
        }
        waitFor("Example source wallet")
        waitFor("Example template")
        revealSwapTerm("First review (UTC)")
        revealSwapTerm("Every 7 days")
        scrollToEnd(scroll)
        waitFor("Each due period creates a payout draft for review. Wallet approvals are required before paying.")
        press("Create review schedule")
        assertTrue(saved.get())
        show(activity, "Expired schedule review") {
            BusinessScheduleReview(terms, "Example source wallet", "Example template", zone, due,
                false, {}, {})
        }
        revealSwapTerm("The start time has passed. Choose a new time.")
        assertFalse(has("Create review schedule"))
    }

    @Test
    fun businessPrivateSolanaReviewShowsWalletPayeeAndCosts() = withActivity { activity ->
        val scope = "1".repeat(32)
        val wallet = "2".repeat(20)
        val batchId = "3".repeat(32)
        val address = "solana-mainnet:" + "ab".repeat(99)
        val row = BusinessBatchRow("1", "Example supplier", BusinessPaymentRoute.SolPrivate, address, "200000001",
            null, null, "awaiting-wallet-proposal", 0, "$scope:$batchId:1:0", null, null, null, false, null)
        val batch = BusinessBatch(scope, wallet, batchId, "Example payout batch", BusinessBatchKind.Payout,
            listOf(row), 1, "approval-pending", mapOf(SwapAsset.Sol to row.amount), null, null, null, null)
        val payout = BusinessSolanaPayout(batch, row, checkNotNull(row.privateSolanaProposalId()))
        val review = doc("recipient" to address, "amount" to row.amount, "asset" to "SOL", "public" to false, "treeFee" to "1234")
        val draft = PrivateSolanaPreparedDraft("{}", review.toString(), 5000, 1000000, business = payout)
        val requested = AtomicBoolean(false)
        val scroll = AtomicReference<ScrollState>()
        showWithScroll(activity, "Business private Solana payout") { state ->
            scroll.set(state)
            PrivateSolanaDraftReview(WalletPage(walletName = "Example source wallet", solanaMode = SolanaSetupMode.PrivateMainnet),
                draft, {}) { requested.set(true) }
        }
        waitFor("Review Business payment")
        waitFor("Example source wallet")
        waitFor("Example payout batch")
        waitFor("Example supplier")
        revealSwapTerm("0.200000001 SOL")
        revealSwapTerm("Proposal account funding")
        revealSwapTerm("Pool fee on execution")
        scrollToEnd(scroll)
        press("Request approvals")
        assertTrue(requested.get())
    }

    @Test
    fun businessInvoiceSeparatesPaymentFromSubscriptionActivation() = withActivity { activity ->
        val scope = "1".repeat(32)
        val actor = "2".repeat(64)
        val time = nowMillis()
        val receiver = "solana-mainnet:" + "00".repeat(99)
        val snapshot = BusinessSnapshot(scope, "Example Pro business",
            BusinessMember(actor, scope, "Example admin", BusinessRole.Admin, "accepted", 1, emptyMap()),
            emptyList(), 0, 10, null, null, false, true)
        val terms = BusinessInvoiceTerms(scope, "3".repeat(32), actor, BusinessBillingNetwork.Mainnet,
            receiver, time - 5000, time + 1_500_000, 0)
        val unpaid = BusinessInvoice(terms, BusinessInvoiceStatus.Pending)
        val invoiceScroll = AtomicReference<ScrollState>()
        showWithScroll(activity, "Business private invoice") { scroll ->
            invoiceScroll.set(scroll)
            BusinessBillingScreen(snapshot, BusinessBillingPage(unpaid), false, {}, {}, { _, _ -> }, {})
        }
        waitFor("1 SOL")
        waitFor("Solana Mainnet")
        waitFor("Awaiting payment")
        revealInvoiceItem(invoiceScroll, "Show destination")
        press("Show destination")
        revealInvoiceItem(invoiceScroll, "Copy destination")
        revealInvoiceItem(invoiceScroll, "Private receipt reference")

        val waiting = unpaid.copy(receiptStarted = true)
        show(activity, "Business payment pending") {
            BusinessBillingScreen(snapshot, BusinessBillingPage(waiting, receipt = BusinessReceiptStatus.Pending),
                false, {}, {}, { _, _ -> }, {})
        }
        waitFor("Awaiting confirmation")
        revealSwapTerm("Inactive")
        assertFalse(has("Show destination"))
        assertFalse(has("Payment confirmed"))

        val expired = unpaid.copy(terms = terms.copy(createdAt = time - 180_000, expiresAt = time - 60_000))
        show(activity, "Expired Business invoice") {
            BusinessBillingScreen(snapshot, BusinessBillingPage(expired), false, {}, {}, { _, _ -> }, {})
        }
        waitFor("Payment window expired")
        revealSwapTerm("Check private payment")
        revealSwapTerm("Request a new invoice")

        val paid = unpaid.copy(status = BusinessInvoiceStatus.Paid, paidAt = time)
        show(activity, "Business subscription active") {
            val active = snapshot.copy(subscription = "active", periodEnd = time + 86_400_000)
            BusinessBillingScreen(active, BusinessBillingPage(paid, receipt = BusinessReceiptStatus.Paid), false, {}, {}, { _, _ -> }, {})
        }
        waitFor("Payment confirmed")
        revealSwapTerm("Active")
        revealSwapTerm("Cancel Pro renewal")
        assertFalse(has("Check private payment"))
    }

    private fun revealInvoiceItem(reference: AtomicReference<ScrollState>, label: String) {
        val scroll = checkNotNull(reference.get())
        val step = (scroll.viewportSize / 3).coerceAtLeast(1)
        val bottom = scroll.maxValue
        assertTrue(bottom != Int.MAX_VALUE && scroll.viewportSize > 0)
        for (position in (0..bottom step step).asSequence() + sequenceOf(bottom)) {
            runBlocking(Dispatchers.Main) { scroll.scrollTo(position) }
            automation.waitForIdle(100, 2_000)
            if (has(label)) return
        }
        waitFor(label)
    }

    @Test
    fun mainWalletOpensBothTransferScreens() = withActivity { activity ->
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(page.copy(address = requestMainAddress), null, wallet) {} } }
        }
        press("Receive")
        waitFor("Private ZEC address")
        waitFor(requestMainAddress)
        press("SOL")
        waitFor("Public SOL and USDC")
        waitFor("Solana Mainnet")
        waitFor("Copy public Solana address")
        assertFalse(has(requestMainAddress))
        capture(activity, "receive")
        press("USDC")
        automation.waitForIdle(300, 2_000)
        automation.clearCache()
        waitFor(solAddress)
        press("Show QR code")
        reveal("Receiving address QR code")
        assertReceivingQr(solAddress)
        press("ZEC")
        waitFor(requestMainAddress)
        assertFalse(has(solAddress))
        press("Close Receive")
        pressPayments(activity)
        waitFor("Private ZEC on Zcash mainnet.")
        press("SOL or USDC")
        waitFor("Solana Mainnet")
        reveal("Amount in SOL")
        assertFalse(has("Address book"))
    }

    @Test
    fun twoPhoneSetupEntryOffersCreationAndInvitation() = withActivity { activity ->
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(WalletPage(loading = false), null, wallet) {} } }
        }
        revealSwapTerm("Set up with two phones")
        press("Set up with two phones")
        waitFor("Wallet name")
        press("Join a wallet")
        waitFor("Private setup invitation")
        waitFor("Device name")
        revealSwapTerm("Join two-phone setup")
    }

    @Test
    fun twoPhoneSetupComparesSafetyAndExposesFileActions() = withActivity { activity ->
        val state = mutableStateOf(page.copy(rules = FileWalletSetup.rules,
            setup = SetupState("Compare safety numbers", "12345 67890", canConfirm = true),
            fileSetup = FileSetupProgress(2, 1, 2, 0, canExport = true)))
        val shown = AtomicReference<String?>(null)
        val openTor = AtomicBoolean()
        val scrollState = AtomicReference<ScrollState>()
        showWithScroll(activity) { scroll ->
            scrollState.set(scroll)
            FileSetupScreen(state.value, load = {}, save = {}, confirm = { shown.set(it) }, recovery = {}, wallets = {},
                openPaired = { openTor.set(true) })
        }
        revealSwapTerm("12345 67890")
        revealSwapTerm("Safety numbers match")
        press("Safety numbers match")
        assertEquals("12345 67890", shown.get())
        scrollToEnd(scrollState)
        waitFor("Export setup file", AccessibilityNodeInfo.ACTION_CLICK)
        waitFor("Import setup file", AccessibilityNodeInfo.ACTION_CLICK)
        assertEquals(null, find("Save recovery file", AccessibilityNodeInfo.ACTION_CLICK))
        assertNull(find("Open wallet through Tor", AccessibilityNodeInfo.ACTION_CLICK))
        val completed = SetupState("Wallet ready", wallet = doc("address" to "synthetic-shielded-receiving-address"), joined = 2)
        val solana = SolanaSetupState("Private Solana address ready", privateIdentity = PrivateSolanaIdentity(
            "synthetic-private-solana-receiving-address", "synthetic-fee-address", SolanaSetupMode.PrivateMainnet))
        test.runOnMainSync {
            state.value = state.value.copy(setup = completed, address = completed.wallet?.text("address"),
                fileSetup = state.value.fileSetup?.copy(solana = solana), pairedWalletReady = true)
        }
        scrollToEnd(scrollState)
        waitFor("Save recovery file", AccessibilityNodeInfo.ACTION_CLICK)
        waitFor("Private Solana receiving address")
        runBlocking(Dispatchers.Main) { checkNotNull(scrollState.get()).scrollTo(0) }
        revealBySwiping(activity, "Open wallet through Tor")
        capture(activity, "paired-wallet-ready")
        press("Open wallet through Tor")
        assertTrue(openTor.get())
    }

    @Test
    fun pairedWalletShowsPrivateZecAndTheSecondDeviceApprovalPath() = withActivity { activity ->
        val paired = page.copy(walletName = "Example shared wallet", rules = FileWalletSetup.rules,
            address = requestMainAddress, publicSolana = null,
            fileSetup = FileSetupProgress(2, 5, 5, 5, canExport = true),
            pairedZcash = true, walletSigningSeat = 2,
            balance = doc("spendable" to 1_000_000L, "max_send" to 985_000L),
            zcashHistoryCurrent = true)
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(paired, null, wallet) {} } }
        }
        waitFor("Mainnet · Tor")
        waitFor("Exchange wallet approvals")
        assertFalse(has("Public Solana"))
        capture(activity, "paired-wallet-home")
        revealBySwiping(activity, "Receive")
        press("Receive")
        waitFor("Private ZEC address")
        assertFalse(has("Public"))
        press("USDC")
        waitFor("Private USDC")
        waitFor("Open Private Solana")
        assertFalse(has("Show QR code"))
        assertFalse(has("Public SOL and USDC"))
        press("Open Private Solana")
        waitFor("Solana provider key", AccessibilityNodeInfo.ACTION_SET_TEXT)
        press("Back")
        waitFor("Close Receive")
        press("Close Receive")
        waitUntilHidden("Close Receive")
        press("Menu")
        waitFor("Security", AccessibilityNodeInfo.ACTION_CLICK)
        capture(activity, "paired-wallet-menu")
        press("Overview")
        revealBySwiping(activity, "Total balance")
        revealBySwiping(activity, "0.01 ZEC")
        revealBySwiping(activity, "Your assets")
        capture(activity, "paired-wallet-balance")
        revealBySwiping(activity, "Recent activity")
        revealBySwiping(activity, "2 of 2 devices approve each payment")
        press("Menu")
        press("Send")
        waitFor("Device 1 requests payments. Review its payment requests in Approvals.")
        press("View approvals")
        waitFor("No payments waiting for approval")
        revealBySwiping(activity, "Exchange wallet approvals")
        revealBySwiping(activity, "Export wallet update")
        waitFor("Export wallet update", AccessibilityNodeInfo.ACTION_CLICK)
        revealBySwiping(activity, "Import wallet update")
        waitFor("Import wallet update", AccessibilityNodeInfo.ACTION_CLICK)
        press("Menu")
        press("Security")
        press("Private Solana")
        waitFor("Solana Mainnet · Tor")
        waitFor("Solana provider key", AccessibilityNodeInfo.ACTION_SET_TEXT)
        capture(activity, "paired-solana-provider")
    }

    @Test
    fun sendFieldsStayWithTheirAsset() = withActivity { activity ->
        val review = AtomicReference<SolanaPaymentInput>()
        show(activity) {
            var solana by remember { mutableStateOf(false) }
            var fields by remember { mutableStateOf(SolanaSendFields()) }
            WalletSend(page, solana, { solana = it }, zcash = {}) {
                PublicSolanaSend(page, fields, { fields = it }, review::set, {})
            }
        }
        press("SOL or USDC")
        setText("Solana recipient address", "synthetic-sol-recipient")
        setText("Amount in SOL", "0.025")
        press("USDC")
        waitFor("Amount in USDC")
        assertFalse(has("0.025"))
        setText("Solana recipient address", "synthetic-usdc-recipient")
        setText("Amount in USDC", "5.25")
        press("ZEC")
        press("SOL or USDC")
        waitFor("5.25")
        press("Review payment")
        assertEquals(SolanaPaymentInput(SolanaPaymentKind.Usdc, "synthetic-usdc-recipient", "5.25"), review.get())
        press("SOL")
        waitFor("0.025")
        capture(activity, "send")
        press("Review payment")
        assertEquals(SolanaPaymentInput(SolanaPaymentKind.Sol, "synthetic-sol-recipient", "0.025"), review.get())
    }

    @Test
    fun individualCanReviewOneRecipientAndKeepAnOpenBatchAfterProEnds() = withActivity { activity ->
        val initial = page.copy(zcashHistoryCurrent = true,
            balance = doc("spendable" to 1_000_000L, "max_send" to 990_000L),
            batchAccess = ProToolPermission(ProToolAccess.ProRequired))
        val shown = mutableStateOf(initial)
        val rows = mutableStateOf(listOf(RecipientForm(requestMainAddress, "0.002")))
        val checked = AtomicReference<List<RecipientForm>>()
        val scroll = AtomicReference<ScrollState>()
        showWithScroll(activity) {
            scroll.set(it)
            ZcashSendForm(shown.value, rows.value, { rows.value = it }, {}, openPlans = {}) { checked.set(rows.value) }
        }
        revealSwapTerm("Paying several recipients at once is part of Pro.")
        assertNull(find("Multiple", AccessibilityNodeInfo.ACTION_CLICK))
        revealSwapTerm("Check payment")
        press("Check payment")
        assertEquals(1, checked.get().size)

        test.runOnMainSync { shown.value = initial.copy(batchAccess = ProToolPermission(ProToolAccess.Allowed)) }
        runBlocking(Dispatchers.Main) { scroll.get().scrollTo(0) }
        revealSwapTerm("Multiple")
        press("Multiple")
        revealSwapTerm("Add recipient")
        val batch = rows.value + RecipientForm(requestMainAddress, "0.003")
        test.runOnMainSync {
            rows.value = batch
            shown.value = initial
        }
        runBlocking(Dispatchers.Main) { scroll.get().scrollTo(0) }
        revealSwapTerm("Recipient 2 address")
        revealSwapTerm("Check payment")
        press("Check payment")
        assertEquals(batch, checked.get())
    }

    @Test
    fun torSettingsOffersProWhileKeepingConnectionDiagnosticsAvailable() = withActivity { activity ->
        val permission = mutableStateOf(ProToolPermission(ProToolAccess.ProRequired))
        val scroll = AtomicReference<ScrollState>()
        var launched = false
        var plans = false
        showWithScroll(activity) {
            scroll.set(it)
            TorNetworkScreen(WalletNetwork.Mainnet, { launched = true }, permission.value, { plans = true }, {})
        }
        waitFor("Opening the Tor wallet from Settings is part of Pro.")
        assertFalse(has("Open Tor wallet"))
        press("See wallet plans")
        assertTrue(plans)
        revealSwapTerm("Check Tor route")
        capture(activity, "tor-settings-pro-required")
        test.runOnMainSync { permission.value = ProToolPermission(ProToolAccess.Allowed) }
        runBlocking(Dispatchers.Main) { scroll.get().scrollTo(0) }
        revealSwapTerm("Open Tor wallet")
        press("Open Tor wallet")
        assertTrue(launched)
    }

    @Test
    fun addressBookSearchPinsEditsAndRemovesMultichainRecipients() = withActivity { activity ->
        val sol = Recipient("1".repeat(32), "Example SOL recipient", "11111111111111111111111111111112",
            RecipientDestination.SolMainnetPublic)
        val zec = Recipient("2".repeat(32), "Example ZEC recipient", requestMainAddress, RecipientDestination.ZecMainnet)
        val shown = mutableStateOf(page.copy(recipients = listOf(sol, zec)))
        val scroll = AtomicReference<ScrollState>()
        fun update(previous: Recipient?, next: Recipient?) {
            val current = shown.value
            val rows = WalletRecipients.read(WalletRecipients.change(current.recipients, previous, next))
            shown.value = current.copy(recipients = rows, recipientRevision = current.recipientRevision + 1)
        }
        showWithScroll(activity, "Example address book") {
            scroll.set(it)
            AddressBook(shown.value, false, { old, input -> update(old, checkedRecipient(input, old)) },
                remove = { update(it, null) }, pin = { update(it, it.copy(pinned = !it.pinned)) }, use = null)
        }
        waitFor("Address book")
        setText("Search payment recipients", "Solana Mainnet")
        revealSwapTerm("Example SOL recipient")
        assertFalse(has("Example ZEC recipient"))
        revealSwapTerm("Pin Example SOL recipient")
        press("Pin Example SOL recipient")
        assertTrue(shown.value.recipients.single { it.id == sol.id }.pinned)
        waitFor("Unpin Example SOL recipient")
        revealSwapTerm("Edit Example SOL recipient")
        press("Edit Example SOL recipient")
        waitFor("Edit recipient")
        setText("Name on this device", "Example renamed recipient")
        revealSwapTerm("Save recipient")
        press("Save recipient")
        waitUntilHidden("Edit recipient")
        revealSwapTerm("Example renamed recipient")
        assertEquals(sol.id, shown.value.recipients.single { it.name == "Example renamed recipient" }.id)
        automation.waitForIdle(300, 2_000)
        capture(activity, "address-book-solana-filtered")
        revealSwapTerm("Remove Example renamed recipient")
        press("Remove Example renamed recipient")
        waitFor("Remove recipient?")
        press("Keep recipient")
        waitUntilHidden("Remove recipient?")
        revealSwapTerm("Remove Example renamed recipient")
        press("Remove Example renamed recipient")
        waitFor("Remove recipient?")
        press("Remove recipient")
        waitUntilHidden("Example renamed recipient")
        assertEquals(listOf(zec), shown.value.recipients)
    }

    @Test
    fun publicSolanaPicksOnlyTheSelectedAssetAndKeepsTheAmountAndOtherDraft() = withActivity { activity ->
        val sol = Recipient("1".repeat(32), "Example public SOL contact", "11111111111111111111111111111112",
            RecipientDestination.SolMainnetPublic)
        val usdc = Recipient("2".repeat(32), "Example public USDC contact", "11111111111111111111111111111113",
            RecipientDestination.UsdcMainnetPublic)
        val private = Recipient("3".repeat(32), "Example private contact", "solana-mainnet:" + "ab".repeat(99),
            RecipientDestination.SolMainnetPrivate)
        val otherNetwork = Recipient("4".repeat(32), "Example Devnet contact", "11111111111111111111111111111114",
            RecipientDestination.SolDevnetPublic)
        val book = page.copy(recipients = listOf(sol, usdc, private, otherNetwork))
        val fields = mutableStateOf(SolanaSendFields(sol = SolanaPaymentInput(SolanaPaymentKind.Sol, "", "0.125"),
            usdc = SolanaPaymentInput(SolanaPaymentKind.Usdc, "", "9.25")))
        val scroll = AtomicReference<ScrollState>()
        showWithScroll(activity) {
            scroll.set(it)
            PublicSolanaSend(book, fields.value, { fields.value = it }, {}, {})
        }
        revealSwapTerm("From Address book")
        press("From Address book")
        waitFor("Choose a saved recipient")
        waitFor(sol.name)
        assertFalse(has(usdc.name))
        assertFalse(has(private.name))
        assertFalse(has(otherNetwork.name))
        automation.waitForIdle(300, 2_000)
        capture(activity, "address-book-send-sol")
        press(sol.name)
        waitUntilHidden("Choose a saved recipient")
        assertEquals(SolanaPaymentInput(SolanaPaymentKind.Sol, sol.address, "0.125"), fields.value.current)
        runBlocking(Dispatchers.Main) { scroll.get().scrollTo(0) }
        press("USDC")
        revealSwapTerm("Amount in USDC")
        assertEquals(SolanaPaymentKind.Usdc, fields.value.asset)
        revealSwapTerm("From Address book")
        automation.waitForIdle(300, 2_000)
        automation.clearCache()
        press("From Address book")
        waitFor(usdc.name)
        assertFalse(has(sol.name))
        press(usdc.name)
        waitUntilHidden("Choose a saved recipient")
        assertEquals(SolanaPaymentInput(SolanaPaymentKind.Usdc, usdc.address, "9.25"), fields.value.current)
        assertEquals(sol.address, fields.value.sol.recipient)
    }

    @Test
    fun privateUsdcPickerUsesPrivateSolanaAddressesAndLeavesTheWithdrawalOut() = withActivity { activity ->
        val mode = SolanaSetupMode.PrivateMainnet
        val address = "solana-mainnet:" + "ab".repeat(99)
        val private = Recipient("3".repeat(32), "Example private Solana contact", address, RecipientDestination.SolMainnetPrivate)
        val public = Recipient("4".repeat(32), "Example public SOL contact", "11111111111111111111111111111112",
            RecipientDestination.SolMainnetPublic)
        val book = page.copy(solanaMode = mode, publicSolana = null, recipients = listOf(private, public),
            privateSolana = SolanaSetupState("Private Solana address ready",
                privateIdentity = PrivateSolanaIdentity("synthetic-wallet", "synthetic-fee", mode)),
            privateSolanaProving = PrivateSolanaProvingState(enabled = true))
        val payment = mutableStateOf(PrivateSolanaPaymentInput("", "12.000001", "USDC"))
        show(activity) { PrivateSolanaSend(book, mode, payment.value, { payment.value = it }, {}, {}, {}, {}) }
        revealSwapTerm("From Address book")
        press("From Address book")
        waitFor(private.name)
        assertFalse(has(public.name))
        press(private.name)
        waitUntilHidden("Choose a saved recipient")
        assertEquals(PrivateSolanaPaymentInput(address, "12.000001", "USDC"), payment.value)
    }

    @Test
    fun openingAddressBookFromSendReturnsToTheSameComposer() = withActivity { activity ->
        val book = page.copy(recipients = listOf(
            Recipient("1".repeat(32), "Example ZEC contact", requestMainAddress, RecipientDestination.ZecMainnet)))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(book, null, wallet) {} } }
        }
        pressPayments(activity)
        revealOnHome(activity, "Address book")
        press("Address book")
        waitFor("Search payment recipients")
        press("Back")
        revealOnHome(activity, "From Address book")
        assertTrue(has("Private ZEC on Zcash mainnet."))
    }

    @Test
    fun zcashComposerUsesTheSyncedMaximumAndConfirmsReplacingRecipients() = withActivity { activity ->
        val source = page.copy(zcashHistoryCurrent = true, solanaMode = SolanaSetupMode.PrivateMainnet, publicSolana = null,
            balance = doc("spendable" to 1_000_000L, "max_send" to 990_000L))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(source, null, wallet) {} } }
        }
        pressPayments(activity)
        waitFor("Recipients")
        capture(activity, "standard-zcash-send")
        val displayed = mutableStateOf(listOf(RecipientForm()))
        val checked = AtomicReference<List<RecipientForm>>()
        val walletNote = mutableStateOf("")
        val checkedNote = AtomicReference<String>()
        val scroll = AtomicReference<ScrollState>()
        showWithScroll(activity, "Zcash composer") { scrollState ->
            scroll.set(scrollState)
            WalletSend(source, false, {}, zcash = {
                ZcashSendForm(source, displayed.value, { displayed.value = it }, {},
                    walletNote = walletNote.value, editWalletNote = { walletNote.value = it }) {
                    checked.set(displayed.value)
                    checkedNote.set(walletNote.value)
                }
            }) {}
        }
        waitForSecurityScroll(scroll)
        revealSecurityControl(scroll, "Max", clickable = true)
        press("Max")
        assertEquals("0.0099", displayed.value.single().amount)

        revealSecurityControl(scroll, "Multiple", clickable = true, backward = true)
        press("Multiple")
        revealSecurityControl(scroll, "Paste recipient list", clickable = true)
        press("Paste recipient list")
        setText("Recipient list", "synthetic-first,, 1,5")
        press("Use recipient list")
        waitFor("Line 1 has an ambiguous amount. Use a decimal point.")
        assertEquals("0.0099", displayed.value.single().amount)
        val list = waitFor("Recipient list", AccessibilityNodeInfo.ACTION_SET_TEXT)
        val pasted = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                "address,amount,memo\nsynthetic-first, 0.002, Example memo\nsynthetic-second\t0.003")
        }
        assertTrue(list.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, pasted))
        press("Use recipient list")
        waitUntilHidden("Use recipient list")
        assertEquals(listOf(RecipientForm("synthetic-first", "0.002", "Example memo"),
            RecipientForm("synthetic-second", "0.003")), displayed.value)
        revealSecurityControl(scroll, "0.00515 ZEC")
        revealSecurityControl(scroll, "One", clickable = true, backward = true)
        press("One")
        waitFor("Keep only the first recipient?")
        press("Keep all recipients")
        assertEquals(2, displayed.value.size)
        press("One")
        press("Use one recipient")
        assertEquals(listOf(RecipientForm("synthetic-first", "0.002", "Example memo")), displayed.value)
        revealSecurityControl(scroll, "Wallet note (optional)")
        setText("Wallet note (optional)", "x".repeat(81))
        revealSecurityControl(scroll, "Use 80 characters or fewer for the wallet note.")
        revealSecurityControl(scroll, "Check payment")
        assertNull(find("Check payment", AccessibilityNodeInfo.ACTION_CLICK))
        revealSecurityControl(scroll, "Wallet note (optional)", backward = true)
        setText("Wallet note (optional)", "Example wallet note")
        capture(activity, "standard-zcash-wallet-note")
        revealSecurityControl(scroll, "Check payment", clickable = true)
        press("Check payment")
        assertEquals(displayed.value, checked.get())
        assertEquals("Example wallet note", checkedNote.get())
    }

    @Test
    fun singlePublicZecRecipientUsesTheMaxThatIncludesItsFee() = withActivity { activity ->
        val source = page.copy(zcashHistoryCurrent = true,
            balance = doc("spendable" to 1_000_000L, "max_send" to 990_000L, "max_fee" to 10_000L))
        val displayed = mutableStateOf(listOf(RecipientForm("t3Vz22vK5z2LcKEdg16Yv4FFneEL1zg9ojd", "0.0099")))
        val checked = AtomicReference<String>()
        val scroll = AtomicReference<ScrollState>()
        showWithScroll(activity, "max for a public recipient") { state ->
            scroll.set(state)
            ZcashSendForm(source, displayed.value, { displayed.value = it }, {}) {
                checked.set(displayed.value.single().amount)
            }
        }
        waitForSecurityScroll(scroll)
        revealSecurityControl(scroll, "This amount exceeds the maximum for this recipient. Use Max or enter a lower amount.")
        revealSecurityControl(scroll, "Check payment")
        assertNull(find("Check payment", AccessibilityNodeInfo.ACTION_CLICK))
        revealSecurityControl(scroll, "Max", clickable = true, backward = true)
        press("Max")
        assertEquals("0.00985", displayed.value.single().amount)
        revealSecurityControl(scroll, "0.00015 ZEC")
        revealSecurityControl(scroll, "Check payment", clickable = true)
        automation.waitForIdle(300, 2_000)
        capture(activity, "public-zec-send-max")
        press("Check payment")
        assertEquals("0.00985", checked.get())
    }

    @Test
    fun higherZecFeeUpdatesThePublicMaximumAndTheEstimate() = withActivity { activity ->
        val recipient = "t3Vz22vK5z2LcKEdg16Yv4FFneEL1zg9ojd"
        val source = page.copy(zcashHistoryCurrent = true,
            balance = doc("max_send" to 990_000L, "max_fee" to 10_000L, "spendable" to 1_000_000L))
        assertEquals(MaximumZecPayment(850_000, 150_000),
            maximumZecPayment(source.balance, WalletNetwork.Mainnet, recipient, priority = true))
        val rows = mutableStateOf(listOf(RecipientForm(recipient)))
        val priority = mutableStateOf(false)
        val checked = AtomicBoolean(false)
        show(activity) {
            ZcashSendForm(source, rows.value, { rows.value = it }, {},
                priority = priority.value, changePriority = { priority.value = it }) { checked.set(true) }
        }
        revealBySwiping(activity, "Max")
        press("Max")
        assertEquals("0.00985", rows.value.single().amount)
        revealBySwiping(activity, "Priority")
        press("Priority")
        assertTrue(priority.value)
        assertEquals("0.0085", rows.value.single().amount)
        revealBySwiping(activity, "Priority fee (estimate)")
        waitFor("0.0015 ZEC")
        revealBySwiping(activity, "Check payment")
        capture(activity, "zec-priority-send")
        press("Check payment")
        assertTrue(checked.get())
    }

    @Test
    fun expiredZecPaymentReopensTheComposerWithItsOriginalTerms() = verifyZecReproposalComposer(ZecRenewalMode.SameInputs)

    @Test
    fun unsignedZecExpiryOpensAFreshReviewWithTheOriginalTerms() = verifyZecReproposalComposer(ZecRenewalMode.Fresh)

    private fun verifyZecReproposalComposer(mode: ZecRenewalMode) = withActivity { activity ->
        val review = PaymentReview("synthetic-expired-zec", listOf(PaymentRecipient(requestMainAddress,
            400_000, "Synthetic delivery memo")), 400_000, 100_000, "synthetic-hash", "0a".repeat(32),
            4_501_000, standardFee = 10_000)
        val expired = PaymentState(review, "Expired", pending = false, walletNote = "Synthetic wallet note",
            renewalMode = mode)
        val source = page.copy(payments = listOf(expired), zcashHistoryCurrent = true,
            balance = doc("max_send" to 990_000L, "max_fee" to 10_000L, "spendable" to 1_000_000L))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(source, null, wallet) {} } }
        }
        press("Activity")
        revealOnHome(activity, "Synthetic wallet note")
        press("Synthetic wallet note")
        waitFor("Expired")
        waitFor("Propose again")
        press("Propose again")
        val guidance = when (mode) {
            ZecRenewalMode.Fresh -> "Review the payment details and current fee before requesting new approvals."
            ZecRenewalMode.SameInputs -> "This proposal uses the original payment’s funds and needs new approvals."
        }
        revealOnHome(activity, guidance)
        if (mode == ZecRenewalMode.Fresh) capture(activity, "zec-fresh-reproposal")
        revealOnHome(activity, "0.004")
        revealOnHome(activity, "Synthetic delivery memo")
        revealOnHome(activity, "Synthetic wallet note")
        revealOnHome(activity, "Priority fee (estimate)")
        revealOnHome(activity, "0.001 ZEC")
        revealOnHome(activity, "Check payment")
        if (mode == ZecRenewalMode.SameInputs) capture(activity, "zec-renewed-send")
    }

    @Test
    fun zcashDeadlineReplacesSendWithStatusAndActivityActions() = withActivity { activity ->
        val source = page.copy(rules = WalletRules(3, 2, WalletNetwork.Mainnet), zcashHistoryCurrent = true)
        val review = PaymentReview("synthetic-deadline-payment", listOf(PaymentRecipient(requestMainAddress, 250_000)),
            250_000, 10_000, "synthetic-sighash", "0a".repeat(32), 4_501_000)
        val deadline = ZecPaymentDeadline(ZecPaymentWindow(false, 120), SystemClock.elapsedRealtime())
        val ready = PaymentState(review, zecProofReady, pending = true, finishStep = ZecFinishStep.Send("0b".repeat(32)),
            deadline = deadline)
        val shown = mutableStateOf(ready)
        val checked = AtomicBoolean(false)
        val opened = AtomicBoolean(false)
        showWithScroll(activity) {
            ReviewPayment(shown.value, source, approve = {}, submit = { _, _ -> throw AssertionError("Unexpected submission") },
                cancel = {}, buildProof = {}, discussion = null, dismiss = {},
                checkSubmission = { checked.set(true) }, openActivity = { opened.set(true) })
        }
        waitFor("Send to network", AccessibilityNodeInfo.ACTION_CLICK)
        waitFor("About 2 min until expiry. The network stops accepting new submissions shortly before that.")
        automation.waitForIdle(400, 2_000)
        capture(activity, "zec-deadline-open")
        test.runOnMainSync {
            shown.value = ready.copy(status = zecWindowClosed, finishStep = null, canCheckSubmission = true,
                deadline = deadline.copy(window = ZecPaymentWindow(true, 75)))
        }
        waitFor("Check payment status", AccessibilityNodeInfo.ACTION_CLICK)
        waitFor("Open Activity", AccessibilityNodeInfo.ACTION_CLICK)
        revealSwapTerm(zecWindowClosed)
        waitFor("The submission window ended. If a device sent this payment in time, it may still confirm. Check Activity.")
        assertNull(find("Send to network", AccessibilityNodeInfo.ACTION_CLICK))
        assertNull(find("Propose again", AccessibilityNodeInfo.ACTION_CLICK))
        automation.waitForIdle(400, 2_000)
        capture(activity, "zec-deadline-closed")
        press("Check payment status")
        press("Open Activity")
        assertTrue(checked.get() && opened.get())
    }

    @Test
    fun spentZecRecoveryShowsVerifiedActivityWithoutAnActionToResend() = withActivity { activity ->
        val source = page.copy(rules = WalletRules(3, 2, WalletNetwork.Mainnet), zcashHistoryCurrent = true)
        val review = PaymentReview("synthetic-conflicting-payment", listOf(PaymentRecipient(requestMainAddress, 250_000)),
            250_000, 10_000, "synthetic-sighash", "0a".repeat(32), 4_501_000)
        val observed = ZecOutgoingTransaction("ab".repeat(32), 4_498_005)
        val evidence = ZecRecoveryEvidence(4_494_088, 1, listOf(observed))
        val stopped = PaymentState(review, zecFundsSpent, pending = false, recoveryEvidence = evidence)
        val opened = AtomicBoolean(false)
        showWithScroll(activity) {
            ReviewPayment(stopped, source, approve = {}, submit = { _, _ -> }, cancel = {}, buildProof = {},
                discussion = null, dismiss = {}, proposeAgain = { throw AssertionError("This payment cannot be proposed again.") },
                resendSubmission = { throw AssertionError("This payment cannot be resent.") },
                openActivity = { opened.set(true) })
        }
        waitFor(zecFundsSpent)
        waitFor("Another transaction confirmed using funds from this payment. Check Activity for what went through.")
        assertNull(find("Propose again", AccessibilityNodeInfo.ACTION_CLICK))
        assertNull(find("Resend same transaction", AccessibilityNodeInfo.ACTION_CLICK))
        waitFor("Open Activity", AccessibilityNodeInfo.ACTION_CLICK)
        automation.waitForIdle(400, 2_000)
        capture(activity, "zec-funds-spent")
        revealSignerTerm(activity, "Recent wallet transactions")
        press("Recent wallet transactions")
        val label = "${observed.txid.take(12)}…${observed.txid.takeLast(8)}"
        revealSignerTerm(activity, label)
        revealSignerTerm(activity, "Block ${observed.block}")
        press(label)
        revealSignerTerm(activity, observed.txid)
        revealSignerTerm(activity, "zecblock.com can see this transaction ID and your IP address when you open it.")
        automation.waitForIdle(400, 2_000)
        capture(activity, "zec-recovery-evidence")
        revealSignerTerm(activity, "Open Activity")
        press("Open Activity")
        assertTrue(opened.get())
    }

    @Test
    fun anOutdatedSendReviewReturnsToTheSavedPaymentForm() = withActivity { activity ->
        val memo = "Synthetic delivery memo"
        val note = "Synthetic saved wallet note"
        val form = ZcashSendFields(listOf(RecipientForm(requestMainAddress, "0.004", memo)), note, priority = true)
        val source = page.copy(walletGroup = "4".repeat(20), savedZcashSendDraft = ZcashSendDraft(form, nowMillis()),
            zcashHistoryCurrent = true, balance = doc("max_send" to 990_000L, "max_fee" to 10_000L, "spendable" to 1_000_000L))
        val review = PaymentReview("5".repeat(20), listOf(PaymentRecipient(requestMainAddress, 400_000, memo)), 400_000,
            100_000, "synthetic-hash", "0a".repeat(32), 4_501_000, standardFee = 10_000)
        val shown = mutableStateOf(source)
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(shown.value, null, wallet) {} } }
        }
        pressPayments(activity)
        revealOnHome(activity, "Check payment")
        press("Check payment")
        test.runOnMainSync {
            shown.value = source.copy(draft = PaymentDraft(review, "{}", walletNote = note, fromSend = true, clearSavedSend = true))
        }
        revealOnHome(activity, "Request approvals")
        automation.waitForIdle(500, 2_000)
        press("Request approvals")
        test.runOnMainSync {
            shown.value = source.copy(expiredZecSendReview = review.id, error = zecSendReviewExpiredMessage)
        }
        waitFor(zecSendReviewExpiredMessage)
        capture(activity, "zec-send-outdated-review")
        revealOnHome(activity, requestMainAddress)
        revealOnHome(activity, "0.004")
        revealOnHome(activity, memo)
        revealOnHome(activity, note)
        revealOnHome(activity, "Draft saved on this device for 24 hours.")
        revealOnHome(activity, "Check payment")
        assertFalse(has("Request approvals"))
    }

    @Test
    fun sendRestoresOnlyTheOpenWalletsDraftAndCanDiscardIt() = withActivity { activity ->
        val note = "Synthetic saved wallet note"
        val draft = ZcashSendDraft(ZcashSendFields(listOf(RecipientForm(requestMainAddress, "0.004", "Synthetic saved memo")),
            note, priority = true), nowMillis())
        val first = page.copy(walletGroup = "4".repeat(20), savedZcashSendDraft = draft, zcashHistoryCurrent = true,
            balance = doc("max_send" to 990_000L, "max_fee" to 10_000L, "spendable" to 1_000_000L))
        val shown = mutableStateOf(first)
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(shown.value, null, wallet) {} } }
        }
        pressPayments(activity)
        revealOnHome(activity, requestMainAddress)
        revealOnHome(activity, "0.004")
        revealOnHome(activity, "Synthetic saved memo")
        revealOnHome(activity, note)
        revealOnHome(activity, "Draft saved on this device for 24 hours.")
        revealOnHome(activity, "Discard draft")
        capture(activity, "zec-send-saved-draft")

        test.runOnMainSync {
            shown.value = first.copy(walletGroup = "5".repeat(20), walletName = "Example other wallet", savedZcashSendDraft = null)
        }
        waitFor("Example other wallet")
        pressPayments(activity)
        revealOnHome(activity, "Recipient address")
        assertFalse(has(requestMainAddress))
        assertFalse(has(note))
        assertNull(find("Discard draft", AccessibilityNodeInfo.ACTION_CLICK))

        test.runOnMainSync { shown.value = first }
        waitFor(first.walletName)
        pressPayments(activity)
        revealOnHome(activity, "Discard draft")
        automation.waitForIdle(500, 2_000)
        automation.clearCache()
        press("Discard draft")
        waitUntilHidden("Discard draft")
        press("Home")
        pressPayments(activity)
        revealOnHome(activity, "Recipient address")
        assertFalse(has(requestMainAddress))
        assertFalse(has("0.004"))
        assertFalse(has(note))
        setText("Recipient address", requestMainAddress)
        revealOnHome(activity, "Max")
        press("Max")
        waitFor("0.0099")
        revealOnHome(activity, "Priority")
        press("Priority")
        revealSwapTerm("0.009")
    }

    @Test
    fun testnetNameReviewShowsTheExactAddressBeforeRequestingApprovals() = withActivity { activity ->
        val source = page.copy(rules = page.rules.copy(network = WalletNetwork.Testnet), zcashHistoryCurrent = true,
            balance = doc("max_send" to 990_000L, "spendable" to 1_000_000L))
        val approved = AtomicBoolean(false)
        val entered = AtomicReference<List<RecipientForm>>()
        val displayed = AtomicReference<Map<String, String>>()
        val canResolve = AtomicBoolean(false)
        val lookedUp = AtomicReference<Pair<Set<String>, Boolean>>()
        val retried = java.util.concurrent.CountDownLatch(1)
        val composerScroll = AtomicReference<ScrollState>()
        val payment = PaymentReview("synthetic-name-payment", listOf(PaymentRecipient(requestTestAddress, 75_000,
            name = "exampletest")), 75_000, 10_000, "synthetic-hash", "0a".repeat(32), 4_501_000)
        showWithScroll(activity, "Testnet name entry") { scroll ->
            composerScroll.set(scroll)
            var forms by remember { mutableStateOf(listOf(RecipientForm(amount = "0.00075"))) }
            ZcashSendForm(source, forms, { forms = it }, {}, lookupNames = { aliases, retry ->
                lookedUp.set(aliases to retry)
                if (retry) retried.countDown()
                aliases.associateWith { name ->
                    if (name == "exampletest" && retry && canResolve.get()) {
                        ZcashNamePreview.Resolved(requestTestAddress, "Check this recently changed address with the recipient.")
                    } else ZcashNamePreview.Unavailable("The Testnet name registry could not be read. Try again.")
                }
            }) {
                entered.set(forms)
                displayed.set(it)
            }
        }
        revealSignerTerm(activity, "Recipient address or Zcash name")
        setText("Recipient address or Zcash name", "exampletest.zec")
        revealSignerTerm(activity, "Check name again")
        revealSignerTerm(activity, "Check payment")
        assertNull(find("Check payment", AccessibilityNodeInfo.ACTION_CLICK))
        canResolve.set(true)
        revealSecurityControl(composerScroll, "Check name again", clickable = true, backward = true)
        automation.waitForIdle(500, 2_000)
        automation.clearCache()
        press("Check name again")
        assertTrue("Retry should start a fresh registry lookup", retried.await(4, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(setOf("exampletest") to true, lookedUp.get())
        test.waitForIdleSync()
        runBlocking(Dispatchers.Main) { composerScroll.get().scrollTo(0) }
        automation.clearCache()
        revealSecurityControl(composerScroll, "Address for exampletest.zec")
        revealSecurityControl(composerScroll, requestTestAddress)
        revealSecurityControl(composerScroll, "Check this recently changed address with the recipient.")
        capture(activity, "zec-name-recipient-entry")
        revealSignerTerm(activity, "Check payment")
        press("Check payment")
        assertEquals("exampletest.zec", entered.get().single().address)
        assertEquals(mapOf("exampletest" to requestTestAddress), displayed.get())
        show(activity, "Testnet name review") {
            ZecDraftScreen(source, PaymentDraft(payment, "{}", recipientNameNotices = mapOf("exampletest" to
                "This name got this address less than a day ago. Check the address with the recipient."))) {
                approved.set(true)
            }
        }
        revealSignerTerm(activity, "exampletest.zec")
        revealSignerTerm(activity, requestTestAddress)
        revealSignerTerm(activity, "This name got this address less than a day ago. Check the address with the recipient.")
        capture(activity, "zec-name-recipient-review")
        assertFalse(approved.get())
        revealSignerTerm(activity, "Request approvals")
        press("Request approvals")
        assertTrue(approved.get())
    }

    @Test
    fun transactionReceiptOpensOnlyTheSelectedExplorerAfterATap() = withActivity { activity ->
        val txId = "a0".repeat(32)
        val sig = "3".repeat(87)
        val launched = AtomicReference<String?>(null)
        val browser = object : UriHandler {
            override fun openUri(uri: String) { launched.set(uri) }
        }
        assertNull(TransactionExplorer.ZcashMainnet.link("$txId?next=https://example.invalid"))
        assertEquals("https://zecblock.com/tx/$txId", TransactionExplorer.ZcashMainnet.link(txId))
        assertEquals("https://explorer.solana.com/tx/$sig", TransactionExplorer.SolanaMainnet.link(sig))
        assertEquals("https://explorer.solana.com/tx/$sig?cluster=devnet", TransactionExplorer.SolanaDevnet.link(sig))
        show(activity) {
            CompositionLocalProvider(LocalUriHandler provides browser) {
                ZcashReceiptDetail(ReceivedPayment(txId, 42_000, true, 4_500_001, null, emptyList(), false),
                    WalletNetwork.Testnet, walletUsesTor = true)
            }
        }
        revealBySwiping(activity, "View in explorer")
        assertNull(launched.get())
        waitFor("Your browser opens outside this wallet’s Tor connection.")
        capture(activity, "zec-receipt-explorer")
        press("View in explorer")
        assertEquals("https://testnet.zecblock.com/tx/$txId", launched.get())
    }

    @Test
    fun rawZecReceiptLoadsOnDemandAndCopiesTheEntireTransaction() = withActivity { activity ->
        val txId = "a0".repeat(32)
        val hex = "0102030405060708".repeat(72)
        val calls = AtomicInteger()
        show(activity) {
            TransactionReceipt(txId, loadRawReceipt = {
                if (calls.incrementAndGet() == 1) throw WalletFlowError("Synthetic chain read failed.")
                RawZecReceipt(hex, fromChain = true)
            })
        }
        waitFor("Raw transaction")
        assertEquals(0, calls.get())
        assertFalse(has("Copy hex"))
        press("Raw transaction")
        waitFor("Could not verify the raw transaction.")
        assertFalse(has("Copy hex"))
        press("Try again")
        waitFor("576 bytes from your Zcash chain service")
        revealBySwiping(activity, "Copy hex")
        capture(activity, "zec-raw-receipt")
        press("Copy hex")
        test.runOnMainSync {
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            assertTrue(hex == clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            clipboard.clearPrimaryClip()
        }
        press("Raw transaction")
        waitUntilHidden("Copy hex")
        assertEquals(2, calls.get())
    }

    @Test
    fun priorityZecPaymentReviewShowsBothDecodedFees() = withActivity { activity ->
        val review = PaymentReview("a".repeat(20), listOf(PaymentRecipient("u1synthetic-zec-address", 100_000)),
            100_000, 100_000, "synthetic", "e".repeat(64), 100_000, standardFee = 10_000)
        show(activity, "priority ZEC payment review") {
            PaymentDetails(review, page, "Needs your approval")
        }
        revealSignerTerm(activity, "Priority fee")
        revealSignerTerm(activity, "0.001 ZEC")
        revealSignerTerm(activity, "Standard fee")
        revealSignerTerm(activity, "0.0001 ZEC")
        revealSignerTerm(activity, "The priority fee is public on Zcash and can make this payment easier to identify.")
        automation.waitForIdle(300, 2_000)
        capture(activity, "priority-zec-fee-review")
    }

    @Test
    fun pastedZcashRequestReplacesOnlyTheSelectedRecipientsAfterReview() = withActivity { activity ->
        val source = requestTestPage(requestOtherTestAddress).copy(zcashHistoryCurrent = true,
            balance = doc("spendable" to 250_000_000L, "max_send" to 249_990_000L))
        val retained = RecipientForm("synthetic-existing-recipient", "0.001", "Retained memo")
        val displayed = mutableStateOf(listOf(RecipientForm(requestTestAddress, "0.02", "Earlier memo"), retained))
        val scroll = AtomicReference<ScrollState>()
        var checked = false
        showWithScroll(activity, "Review pasted ZEC request") {
            scroll.set(it)
            ZcashSendForm(source, displayed.value, { displayed.value = it }, {}) { checked = true }
        }
        waitForSecurityScroll(scroll)
        val publicLink = encodeZcashPaymentRequest(requestPublicTestAddress, WalletNetwork.Testnet, "0.75")
        revealSecurityControl(scroll, "Recipient 1 address")
        setText("Recipient 1 address", publicLink)
        revealSecurityControl(scroll, "Public Zcash recipients and their amounts are visible on chain.")
        revealSecurityControl(scroll, "Use request details", clickable = true)
        capture(activity, "pasted-zec-payment-link")
        capture(activity, "zec-request-recipient-preview")
        press("Use request details")
        assertEquals(listOf(RecipientForm(requestPublicTestAddress, "0.75"), retained), displayed.value)
        assertFalse(checked)

        revealSecurityControl(scroll, "Paste recipient list", clickable = true)
        press("Paste recipient list")
        val multi = "zcash:?address=$requestTestAddress&amount=0.25&address.1=$requestPublicTestAddress"
        setText("Recipient list", multi)
        reveal("Use request details", scrolls = 8)
        capture(activity, "zec-request-list-preview")
        press("Use request details")
        waitUntilHidden("Recipient list")
        assertEquals(listOf(RecipientForm(requestTestAddress, "0.25"), RecipientForm(requestPublicTestAddress)),
            displayed.value)
        assertFalse(checked)
    }

    @Test
    fun testnetSendAndReceiveKeepTheSolanaAssetSelectedThroughSetup() = withActivity { activity ->
        val source = requestTestPage(requestOtherTestAddress).copy(solanaNotConfigured = true)
        assertEquals(SolanaSetupMode.PrivateDevnet, source.transferSolanaMode())
        assertNull(source.transferSolanaMode(zcashOnly = true))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(source, null, wallet) {} } }
        }
        revealOnHome(activity, "Receive")
        press("Receive")
        waitFor("Close Receive")
        waitFor("Private ZEC address")
        automation.waitForIdle(300, 2_000)
        automation.clearCache()
        tapWalletControl("USDC")
        waitFor("Private USDC")
        waitFor("Solana Devnet")
        waitFor("Open Private Solana")
        assertFalse(has("Copy private USDC address"))
        automation.waitForIdle(300, 2_000)
        capture(activity, "testnet-receive-solana-setup")
        press("Open Private Solana")
        waitUntilHidden("Close Receive")
        waitFor("Use Devnet SOL for testing.")
        press("Back")
        waitFor("Close Receive")
        waitFor("Private USDC")
        press("Close Receive")
        waitUntilHidden("Close Receive")

        pressPayments(activity)
        revealOnHome(activity, "Private ZEC on Zcash testnet.")
        revealOnHome(activity, "USDC")
        automation.waitForIdle(300, 2_000)
        automation.clearCache()
        press("USDC")
        revealOnHome(activity, "Send from private Solana")
        waitFor("Solana Devnet")
        waitFor("Finish setting up the private Solana wallet.")
        assertFalse(has("Amount in ZEC"))
        assertFalse(has("Amount in USDC"))
        automation.waitForIdle(300, 2_000)
        capture(activity, "testnet-send-solana-setup")
        press("Open Private Solana")
        waitFor("Use Devnet SOL for testing.")
        press("Back")
        waitFor("Finish setting up the private Solana wallet.")
        press("ZEC")
        revealOnHome(activity, "Private ZEC on Zcash testnet.")
    }

    @Test
    fun receivingRequiresAReadyAddressOnTheSelectedNetwork() = withActivity { activity ->
        val unavailable = page.copy(publicSolana = SolanaSetupState("Waiting for all devices to join Solana setup."))
        show(activity) { WalletReceive(unavailable, ReceiveSelection(ReceiveAsset.Sol), {}, {}, {}) }
        waitFor("Waiting for all devices to join Solana setup.")
        waitFor("Open Solana")
        assertFalse(has(zecAddress))
        assertFalse(has(solAddress))
        assertFalse(has("Show QR code"))
        show(activity) {
            WalletReceive(page.copy(rules = WalletRules.legacy, address = requestTestAddress, publicSolana = null), ReceiveSelection(ReceiveAsset.Sol), {}, {}, {})
        }
        waitFor("Solana Devnet")
        waitFor("Open Private Solana")
        assertFalse(has(requestTestAddress))
        assertFalse(has("Public SOL and USDC"))
        assertFalse(has("Open Solana"))
        show(activity) {
            WalletReceive(page.copy(address = requestTestAddress), ReceiveSelection(), {}, {}, {})
        }
        waitFor("The private ZEC address could not be verified on Zcash mainnet.")
        assertFalse(has(requestTestAddress))
        assertFalse(has("Copy ZEC address"))
        assertFalse(has("Show QR code"))
        assertFalse(has("Request an amount"))
    }

    @Test
    fun zcashWalletNoteIsSeparateFromTheMemoInSenderAndSignerViews() = withActivity { activity ->
        val note = "Example wallet note"
        val memo = "Example recipient memo"
        val recipient = requestMainAddress
        val review = PaymentReview("synthetic-note-proposal", listOf(PaymentRecipient(recipient, 250_000, memo)),
            250_000, 10_000, "synthetic-sighash", "0".repeat(64), 5_000_000L)
        val draft = PaymentDraft(review, "{}", walletNote = note)
        val pending = PaymentState(review, "Needs your approval", pending = true, canApprove = true, walletNote = note)
        show(activity, "wallet note review") { ZecDraftScreen(page, draft) {} }
        revealBySwiping(activity, memo)
        revealBySwiping(activity, note)
        capture(activity, "zcash-wallet-note-review")
        revealOnHome(activity, "See what’s public")
        press("See what’s public")
        centerWalletControl(activity, "Outside observers")
        waitFor("Private Zcash")
        waitFor("Transaction timing, fees, action count, and expiry")
        capture(activity, "zcash-shielded-visibility")
        show(activity, "wallet note signing") {
            ReviewPayment(pending, page, approve = {}, submit = { _, _ -> }, cancel = {}, buildProof = {}, discussion = null)
        }
        revealBySwiping(activity, "Copy recipient address")
        capture(activity, "zcash-approval-review")
        press("Copy recipient address")
        test.runOnMainSync {
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            assertEquals(recipient, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            clipboard.clearPrimaryClip()
        }
        revealBySwiping(activity, memo)
        revealBySwiping(activity, note)
        val activityRecord = walletActivity(page.copy(payments = listOf(pending))).single()
        assertEquals(note, activityRecord.walletNote)
        assertFalse(activityCsv(listOf(activityRecord)).contains(note))
        show(activity, "wallet note activity") { ActivityLedgerRow(activityRecord, enabled = true) {} }
        waitFor(note)
    }

    @Test
    fun zcashReviewShowsExactTermsAndPreservesTheDraftAcrossNavigation() = withActivity { activity ->
        val recipient = requestMainAddress
        val second = "t3Vz22vK5z2LcKEdg16Yv4FFneEL1zg9ojd"
        val review = PaymentReview("synthetic-exact-review", listOf(
            PaymentRecipient(recipient, 250_000, "Example recipient memo"), PaymentRecipient(second, 415_000)),
            665_000, 10_000, "synthetic-sighash", "0".repeat(64), 5_000_000L)
        val draft = PaymentDraft(review, "{}", walletNote = "Example wallet note")
        val shown = mutableStateOf(page.copy(draft = draft, zcashHistoryCurrent = true,
            zcashBalanceAt = nowMillis(), balance = doc("spendable" to 10_000_000L)))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(shown.value, null, wallet) {} } }
        }
        pressPayments(activity)
        waitFor("Check the payment")
        waitFor("Leaves the wallet")
        waitFor("0.00675 ZEC")
        waitFor("0.0001 ZEC")
        waitFor("2 of 3 devices")
        waitFor("Public recipients’ addresses and amounts are visible on Zcash.")
        automation.waitForIdle(300, 2_000)
        capture(activity, "zec-review-ledger")
        val details = listOf("0.0025 ZEC", recipient, "Example recipient memo", second, "Example wallet note",
            "0.09325 ZEC", "See what’s public")
        details.forEach { revealOnHome(activity, it) }
        press("See what’s public")
        centerWalletControl(activity, "Outside observers")
        waitFor("Public and private Zcash outputs")
        waitFor("Public destinations and their amounts")
        press("Outside observers")
        press("Recipient")
        revealOnHome(activity, "Private recipients can read their own received amounts and memos")
        capture(activity, "zcash-mixed-visibility")
        listOf("5000000", "Back to edit", "Request approvals").forEach { revealOnHome(activity, it) }
        capture(activity, "zec-review-actions")
        press("Activity")
        waitFor("Export CSV")
        pressPayments(activity)
        waitFor("Check the payment")
        waitFor("0.00675 ZEC")
    }

    @Test
    fun zcashReviewShowsPublicOutputAndLeavesUnknownVisibilityUnverified() = withActivity { activity ->
        val source = requestTestPage(requestOtherTestAddress)
        val review = PaymentReview("synthetic-wrong-network", listOf(PaymentRecipient(requestMainAddress, 250_000)),
            250_000, 10_000, "synthetic", "0".repeat(64), 5_000_000L)
        show(activity, "Unverified output visibility") { ZecDraftScreen(source, PaymentDraft(review, "{}")) {} }
        revealOnHome(activity, "See what’s public")
        press("See what’s public")
        revealOnHome(activity, "Privacy is unverified for this payment. Check the recipient details in Send.")
        assertFalse(has("Visibility preview"))

        val public = review.copy(recipients = listOf(PaymentRecipient(requestPublicTestAddress, 250_000)))
        show(activity, "Public output visibility") { ZecDraftScreen(source, PaymentDraft(public, "{}")) {} }
        revealOnHome(activity, "See what’s public")
        press("See what’s public")
        centerWalletControl(activity, "Outside observers")
        waitFor("Transparent Zcash output")
        waitFor("Transparent destination and its amount")
        press("Outside observers")
        press("Recipient")
        waitFor("Their received amount and public destination")
    }

    @Test
    fun zcashReviewBalanceEstimateRequiresAFreshSufficientBalance() {
        val observed = 1_800_000_000_000L
        val current = page.copy(zcashHistoryCurrent = true, zcashBalanceAt = observed,
            balance = doc("spendable" to 1_000_000L))
        assertEquals(750_000L, current.estimatedZecBalanceAfter(250_000L, observed + 59_999L))
        assertEquals(0L, current.estimatedZecBalanceAfter(1_000_000L, observed))
        assertNull(current.estimatedZecBalanceAfter(1_000_001L, observed))
        assertNull(current.estimatedZecBalanceAfter(250_000L, observed + 60_000L))
        assertNull(current.estimatedZecBalanceAfter(250_000L, observed - 1L))
        assertNull(current.copy(connectionError = "Synthetic disconnect").estimatedZecBalanceAfter(250_000L, observed))
    }

    @Test
    fun receivedApprovalRequestHighlightsTheExactPaymentFromSend() = withActivity { activity ->
        val group = "6".repeat(20)
        val source = page.copy(walletGroup = group, zcashHistoryCurrent = true,
            balance = doc("max_send" to 990_000L, "max_fee" to 10_000L, "spendable" to 1_000_000L))
        val memo = "Synthetic selected payment memo"
        val selected = PaymentReview("7".repeat(20), listOf(PaymentRecipient(requestMainAddress, 250_000, memo)), 250_000,
            10_000, "synthetic-selected-sighash", "0a".repeat(32), 4_501_000)
        val other = selected.copy(id = "8".repeat(20), sighash = "synthetic-other-sighash", txid = "1b".repeat(32))
        val handoff = ZecApprovalHandoff(group, source.rules, selected)
        val displayed = mutableStateOf(source)
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(displayed.value, null, wallet) {} } }
        }
        pressPayments(activity)
        test.runOnMainSync { displayed.value = source.copy(draft = PaymentDraft(selected, "{}", fromSend = true)) }
        revealOnHome(activity, "Request approvals")
        automation.waitForIdle(500, 2_000)
        press("Request approvals")
        test.runOnMainSync { displayed.value = source.copy(zecApprovalHandoff = handoff) }
        waitFor("Payment from review")
        waitFor("Waiting for the wallet to read the recorded proposal.")
        revealOnHome(activity, "Reviewed total")
        waitFor("0.0026 ZEC")
        assertNull(find("Review payment", AccessibilityNodeInfo.ACTION_CLICK))
        capture(activity, "approval-handoff-waiting-record")

        val waiting = PaymentState(other, "Needs your approval", pending = true, canApprove = true,
            walletNote = "Synthetic other payment")
        val live = PaymentState(selected, "Needs your approval", pending = true, canApprove = true,
            walletNote = "Synthetic selected payment")
        test.runOnMainSync { displayed.value = displayed.value.copy(payments = listOf(waiting, live)) }
        waitUntilHidden("Reviewed total")
        revealOnHome(activity, "Leaves the wallet")
        waitFor("0.0026 ZEC")
        waitFor("0.0001 ZEC")
        revealOnHome(activity, "2 of 3 required")
        revealOnHome(activity, "Review payment")
        capture(activity, "approval-handoff-confirmed-record")
        automation.waitForIdle(500, 2_000)
        automation.clearCache()
        press("Review payment")
        waitFor("Close payment details")
        revealSignerTerm(activity, memo)
        press("Close payment details")
        waitUntilHidden("Close payment details")
        revealOnHome(activity, "Synthetic other payment")
        assertFalse(has("Synthetic selected payment"))
    }

    @Test
    fun anApprovalHighlightChecksWalletAndTermsAndCanBeDismissed() = withActivity { activity ->
        val group = "4".repeat(20)
        val shown = PaymentReview("9".repeat(20), listOf(PaymentRecipient(requestMainAddress, 250_000, "Original synthetic memo")),
            250_000, 10_000, "synthetic-sighash", "1a".repeat(32), 4_501_000)
        val handoff = ZecApprovalHandoff(group, page.rules, shown)
        val changed = shown.copy(recipients = listOf(PaymentRecipient(requestMainAddress, 250_000, "Changed synthetic memo")))
        val original = PaymentState(shown, "Needs your approval", pending = true, canApprove = true,
            walletNote = "Synthetic original proposal")
        val source = page.copy(walletGroup = group, zecApprovalHandoff = handoff)
        val displayed = mutableStateOf(source.copy(walletGroup = "5".repeat(20)))
        val activityOpened = AtomicBoolean(false)
        show(activity, "Approvals highlight") {
            WalletApprovals(displayed.value, ApprovalActions({}, {}, {}, {}, {}, {}) { activityOpened.set(true) }) {
                assertEquals(handoff, it)
                displayed.value = displayed.value.copy(zecApprovalHandoff = null)
            }
        }
        waitFor("Approvals")
        assertFalse(has("Payment from review"))
        test.runOnMainSync { displayed.value = source.copy(payments = listOf(original.copy(review = changed))) }
        waitFor("Payment from review")
        revealBySwiping(activity, "The recorded payment differs from the review. Check its details in Activity.")
        press("Open Activity")
        assertTrue(activityOpened.get())
        test.runOnMainSync { displayed.value = source.copy(payments = listOf(original)) }
        revealSwapTerm("Dismiss payment highlight")
        press("Dismiss payment highlight")
        waitUntilHidden("Payment from review")
        revealBySwiping(activity, "Synthetic original proposal")
    }

    @Test
    fun zcashPaymentGuidanceNamesOnlyTheCheckedRemainingDevice() = withActivity { activity ->
        val source = page.copy(rules = WalletRules(2, 2, WalletNetwork.Mainnet))
        val review = PaymentReview("synthetic-remaining-signer", listOf(PaymentRecipient(requestMainAddress, 250_000)),
            250_000, 10_000, "synthetic-sighash", "0a".repeat(32), 4_501_000)
        val named = ZecApprovalProgress(1, 2, ZecApprovalDevice(2, "Example Phone"))
        val waiting = PaymentState(review, zecAwaitingOtherApprovals, pending = true, approvalProgress = named)
        val shown = mutableStateOf(waiting)
        val approved = AtomicReference<PaymentReview>()
        show(activity, "Zcash approval guidance") {
            ReviewPayment(shown.value, source, approve = approved::set, submit = { _, _ -> }, cancel = {}, buildProof = {}, discussion = null)
        }
        val instruction = "1 of 2 approvals received. When device 2 (Example Phone) is available, " +
            "open this wallet there and choose Approvals."
        waitFor("Waiting for approvals")
        waitFor(instruction)
        assertNull(find("Approve payment", AccessibilityNodeInfo.ACTION_CLICK))
        capture(activity, "zec-approval-next-device")
        test.runOnMainSync { shown.value = waiting.copy(approvalProgress = named.copy(waitingDevice = null)) }
        waitFor("1 of 2 approvals received. Open this wallet on another signing device and choose Approvals to review the request.")
        waitUntilHidden(instruction)
        test.runOnMainSync { shown.value = shown.value.copy(status = "Needs your approval", canApprove = true) }
        waitFor("1 of 2 approvals received. Your approval would meet the threshold. " +
            "Check the network, recipients, amounts, and fee before approving.")
        assertNull(approved.get())
        revealBySwiping(activity, "Approve payment")
        press("Approve payment")
        assertEquals(review, approved.get())
    }

    @Test
    fun zcashReviewShowsSeparateProofAndSendActions() = withActivity { activity ->
        val source = page.copy(rules = WalletRules(3, 2, WalletNetwork.Mainnet), walletSigningSeat = 1)
        val review = PaymentReview("synthetic-signing-progress", listOf(PaymentRecipient(requestMainAddress, 250_000)),
            250_000, 10_000, "synthetic-sighash", "0a".repeat(32), 4_501_000)
        val sourceDevice = ZecApprovalDevice(1, "Example sender")
        val remote = ZecApprovalDevice(2, "Example Phone")
        val signing = PaymentState(review, "Signing", pending = true,
            signatureProgress = ZecSignatureProgress.Preparing(sourceDevice))
        val shown = mutableStateOf(signing)
        val built = AtomicReference<PaymentReview>()
        val submitted = AtomicReference<Pair<PaymentReview, ZecFinishStep.Send>>()
        showWithScroll(activity) {
            ReviewPayment(shown.value, source, approve = {}, submit = { payment, proof -> submitted.set(payment to proof) },
                cancel = {}, buildProof = built::set, discussion = null, dismiss = {})
        }
        waitFor("Preparing to sign")
        waitFor("Keep Zigs open on this device to prepare signing.")
        test.runOnMainSync { shown.value = signing.copy(signatureProgress = ZecSignatureProgress.Unverified) }
        waitFor("Check signing details")
        waitFor("The signing details could not be verified. Refresh Approvals to check again.")
        assertNull(find("Send to network", AccessibilityNodeInfo.ACTION_CLICK))
        test.runOnMainSync {
            shown.value = signing.copy(signatureProgress = ZecSignatureProgress.Collecting(1, 2, listOf(remote)))
        }
        waitFor("1 of 2 signatures received. Keep Zigs open on device 2 (Example Phone) to finish signing.")
        capture(activity, "zec-signature-progress")
        val complete = signing.copy(status = zecAwaitingSender,
            signatureProgress = ZecSignatureProgress.Collecting(2, 2, emptyList()))
        test.runOnMainSync { shown.value = complete }
        waitFor(zecAwaitingSender)
        waitFor("2 of 2 signatures received. Open this payment in Approvals on a device selected to sign it.")
        assertNull(find("Build proof", AccessibilityNodeInfo.ACTION_CLICK))
        assertNull(find("Send to network", AccessibilityNodeInfo.ACTION_CLICK))
        test.runOnMainSync { shown.value = complete.copy(status = zecReadyToProve, finishStep = ZecFinishStep.BuildProof) }
        waitFor("2 of 2 signatures received. Choose Build proof. The payment stays unsent while you review it.")
        waitFor("Build proof")
        assertNull(find("Send to network", AccessibilityNodeInfo.ACTION_CLICK))
        capture(activity, "zec-build-proof")
        press("Build proof")
        assertEquals(review, built.get())
        assertNull(submitted.get())
        val proof = ZecFinishStep.Send("9a".repeat(32))
        test.runOnMainSync { shown.value = complete.copy(status = zecProofReady, finishStep = proof) }
        waitFor("2 of 2 signatures received. Choose Send to network. Then check Activity for confirmation.")
        waitFor("Send to network")
        assertNull(find("Build proof", AccessibilityNodeInfo.ACTION_CLICK))
        capture(activity, "zec-send-to-network")
        press("Send to network")
        assertEquals(review to proof, submitted.get())
    }

    @Test
    fun zcashSendHoldOpensTheEarlierPaymentAndNeedsConfirmationToRelease() = withActivity { activity ->
        val review = PaymentReview("synthetic-held-payment", listOf(PaymentRecipient(requestMainAddress, 250_000)),
            250_000, 10_000, "synthetic-sighash", "0a".repeat(32), 4_501_000)
        val hold = ZecSendHold(review.id, review.expiry + 3)
        val earlier = PaymentState(review, "Cancelled", pending = false, releasableHold = hold)
        val source = page.copy(rules = WalletRules(3, 2, WalletNetwork.Mainnet), zcashHistoryCurrent = true,
            balance = doc("spendable" to 1_000_000L, "max_send" to 990_000L), payments = listOf(earlier),
            zecSendHolds = listOf(hold))
        val opened = mutableStateOf(false)
        val released = AtomicReference<ZecSendHold>()
        val scroll = AtomicReference<ScrollState>()
        val draft = listOf(RecipientForm(requestMainAddress, "0.0025"))
        showWithScroll(activity, "Zcash Send hold") {
            scroll.set(it)
            if (opened.value) {
                ReviewPayment(earlier, source, approve = {}, submit = { _, _ -> }, cancel = {}, buildProof = {},
                    discussion = null, dismiss = { opened.value = false }, releaseSendHold = { selected ->
                        released.set(selected)
                        opened.value = false
                    })
            } else {
                val displayed = if (released.get() == null) source else source.copy(zecSendHolds = emptyList())
                ZcashSendForm(displayed, draft, {}, {}, openEarlierPayment = { id ->
                    assertEquals(review.id, id)
                    opened.value = true
                }) {}
            }
        }
        waitFor("An earlier payment could still go through. Send is on hold until block ${hold.untilBlock}.")
        waitFor("Review payment")
        capture(activity, "zec-send-hold")
        revealSecurityControl(scroll, "Check payment")
        assertNull(find("Check payment", AccessibilityNodeInfo.ACTION_CLICK))
        revealSecurityControl(scroll, "Review payment", clickable = true, backward = true)
        press("Review payment")
        revealSignerTerm(activity, "Review Send hold")
        press("Review Send hold")
        waitFor("Release Send hold?")
        waitFor("Release Send now", AccessibilityNodeInfo.ACTION_CLICK)
        automation.waitForIdle(400, 2_000)
        capture(activity, "zec-release-send-hold")
        press("Keep the hold")
        assertNull(released.get())
        press("Review Send hold")
        press("Release Send now")
        assertEquals(hold, released.get())
        waitForSecurityScroll(scroll)
        revealSecurityControl(scroll, "Check payment", clickable = true)
        waitFor("Check payment", AccessibilityNodeInfo.ACTION_CLICK)
    }

    @Test
    fun zcashSignerSheetPinsActionsAndReturnsToApprovals() = withActivity { activity ->
        val note = "Example signing request"
        val memo = "Example recipient memo"
        val review = PaymentReview("synthetic-signer-review", listOf(PaymentRecipient(requestMainAddress, 250_000, memo)),
            250_000, 10_000, "synthetic-sighash", "0".repeat(64), 5_000_000L)
        val pending = PaymentState(review, "Needs your approval", pending = true, canApprove = true, canCancel = true,
            walletNote = note)
        val paired = InstrumentationRegistry.getArguments().getString("pairedSigner") == "true"
        val walletPage = if (paired) page.copy(rules = FileWalletSetup.rules, publicSolana = null,
            fileSetup = FileSetupProgress(2, 5, 5, 5, canExport = true), pairedZcash = true, walletSigningSeat = 2)
            else page
        val shown = mutableStateOf(walletPage.copy(payments = listOf(pending)))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(shown.value, null, wallet) {} } }
        }
        if (paired) {
            press("Menu")
            tapWalletControl("Approvals")
        } else {
            revealOnHome(activity, "View all approvals")
            press("View all approvals")
            waitUntilHidden("View all approvals")
        }
        waitFor("Approvals")
        automation.waitForIdle(300, 2_000)
        automation.clearCache()
        tapWalletControl(note)
        waitFor("Close payment details")
        waitFor("Review payment")
        waitFor("Needs your approval")
        waitFor("0.0025 ZEC")
        automation.waitForIdle(300, 2_000)
        val approval = waitFor("Approve payment", AccessibilityNodeInfo.ACTION_CLICK)
        val originalFooter = Rect().also(approval::getBoundsInScreen)
        assertTrue(originalFooter.height() > 0)
        assertFalse(has("Home"))
        capture(activity, "zec-signer-sheet")
        revealSignerTerm(activity, "Copy recipient address")
        revealSignerTerm(activity, memo)
        val scrolledFooter = Rect().also(waitFor("Approve payment", AccessibilityNodeInfo.ACTION_CLICK)::getBoundsInScreen)
        assertEquals(originalFooter, scrolledFooter)
        test.runOnMainSync { shown.value = shown.value.copy(busy = true) }
        waitFor("Approving…")
        assertNull(find("Approving…", AccessibilityNodeInfo.ACTION_CLICK))
        assertNull(find("Close payment details", AccessibilityNodeInfo.ACTION_CLICK))
        test.runOnMainSync { shown.value = shown.value.copy(busy = false) }
        press("Cancel payment")
        waitFor("Cancel payment?")
        press("Keep payment")
        waitFor("Approve payment", AccessibilityNodeInfo.ACTION_CLICK)
        press("Close payment details")
        waitUntilHidden("Close payment details")
        waitFor(note)
        automation.waitForIdle(300, 2_000)
        automation.clearCache()
        tapWalletControl(note)
        waitFor("Close payment details")
        test.runOnMainSync {
            shown.value = shown.value.copy(payments = listOf(pending.copy(status = "Signing",
                canApprove = false, canCancel = false)))
        }
        automation.waitForIdle(300, 2_000)
        automation.clearCache()
        revealSwapTerm("Signing")
        revealSignerTerm(activity, "Approved")
        capture(activity, "zec-signer-sheet-signing")
        waitUntilHidden("Approve payment")
        waitUntilHidden("Cancel payment")
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("input keyevent KEYCODE_BACK")).use {
            it.readBytes()
        }
        automation.waitForIdle(300, 2_000)
        automation.clearCache()
        waitUntilHidden("Close payment details")
        waitFor(note)
        val approvals = checkNotNull(automation.rootInActiveWindow)
        assertTrue("Android Back returned to Approvals",
            nodes(approvals).any { it.isHeading && it.text?.toString() == "Approvals" })
    }

    @Test
    fun zcashPaymentRecordClosesBackToActivity() = withActivity { activity ->
        val txid = "bb".repeat(32)
        val review = PaymentReview("synthetic-history-payment", listOf(PaymentRecipient(requestMainAddress, 250_000)),
            250_000, 10_000, "synthetic-sighash", txid, 5_000_000L)
        val record = PaymentState(review, "Confirmed on chain", false, createdAt = nowMillis())
        val shown = page.copy(payments = listOf(record), zcashHistoryCurrent = true)
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(shown, null, wallet) {} } }
        }
        tapWalletControl("Activity")
        revealOnHome(activity, "Send ZEC")
        press("Send ZEC")
        waitFor("Close payment details")
        waitFor("Payment record")
        waitFor("Confirmed on chain")
        assertFalse(has("Approve payment"))
        reveal(txid, scrolls = 9)
        press("Close payment details")
        waitUntilHidden("Close payment details")
        waitFor("Send ZEC")
    }

    @Test
    fun privateSolanaReceiveChecksProgramsBeforeShowingTheAddress() = withActivity { activity ->
        val mode = SolanaSetupMode.PrivateMainnet
        val address = "solana-mainnet:02" + "31a9c34826".repeat(19) + "f074ac"
        val ready = page.copy(solanaMode = mode, publicSolana = null,
            privateSolana = SolanaSetupState("Private Solana address ready",
                privateIdentity = PrivateSolanaIdentity(address, "synthetic-fee", mode)))
        val shown = mutableStateOf(ready.copy(privateSolanaPrograms = SolanaProgramStatus.Unavailable))
        show(activity) {
            var selection by remember { mutableStateOf(ReceiveSelection(ReceiveAsset.Sol)) }
            WalletReceive(shown.value, selection, { selection = it }, {}, {})
        }
        waitFor("Solana Mainnet")
        waitFor("Check Solana network")
        assertFalse(has(address))
        assertFalse(has("Copy private SOL address"))
        waitFor("USDC")
        test.runOnMainSync {
            shown.value = ready.copy(privateSolanaPrograms = SolanaProgramStatus.Verified)
        }
        waitFor(address)
        waitFor("Copy private SOL address")
        capture(activity, "receive-private-solana")
        press("Show QR code")
        reveal("Receiving address QR code")
        selectWalletOption(activity, "USDC")
        waitFor("Private USDC address")
        waitFor(address)
        waitFor("Copy private USDC address")
        waitUntilHidden("Receiving address QR code")
        test.runOnMainSync {
            val wrong = address.replace("solana-mainnet:", "solana-devnet:")
            shown.value = ready.copy(privateSolanaPrograms = SolanaProgramStatus.Verified,
                privateSolana = SolanaSetupState("Private Solana address ready",
                    privateIdentity = PrivateSolanaIdentity(wrong, "synthetic-fee", mode)))
        }
        waitFor("The private address could not be verified on Solana Mainnet.")
        assertFalse(has("Copy private USDC address"))
        test.runOnMainSync {
            shown.value = ready.copy(privateSolana = SolanaSetupState("A device stopped Solana setup."))
        }
        waitFor("A device stopped Solana setup.")
        waitUntilHidden(address)
    }

    @Test
    fun privateSolanaBalanceShowsUnknownCurrentAndLastCheckedAmounts() = withActivity { activity ->
        val displayed = mutableStateOf<PrivateSolanaFunds>(PrivateSolanaFunds.Reading(null))
        show(activity) { PrivateSolanaBalances(displayed.value) }
        waitFor("Shielded SOL")
        waitFor("Shielded USDC")
        waitFor("Reading shielded balances…")
        assertFalse(has("0 SOL"))
        assertFalse(has("0 USDC"))
        val balance = PrivateSolanaBalance(36, "0.25", "3.75", "0.125")
        test.runOnMainSync { displayed.value = PrivateSolanaFunds.Ready(balance) }
        waitFor("0.25 SOL")
        waitFor("3.75 USDC")
        waitFor("Last checked at Solana slot 36")
        capture(activity, "private-solana-balances")
        test.runOnMainSync { displayed.value = PrivateSolanaFunds.Unavailable(balance) }
        waitFor("Private Solana balances could not be refreshed.")
        waitFor("0.25 SOL")
        waitFor("Last checked at Solana slot 36")
        test.runOnMainSync { displayed.value = PrivateSolanaFunds.Ready(PrivateSolanaBalance(37, "0", "0", "0")) }
        waitFor("0 SOL")
        waitFor("0 USDC")
        waitUntilHidden("0.25 SOL")
    }

    @Test
    fun pairedSolanaComposerOpensReviewedCostsAndProposalStatus() = withActivity { activity ->
        val mode = SolanaSetupMode.PrivateMainnet
        val recipient = "solana-mainnet:02" + "31a9c34826".repeat(19) + "f074ac"
        val display = mutableStateOf(page.copy(rules = FileWalletSetup.rules, publicSolana = null,
            fileSetup = FileSetupProgress(1, 5, 5, 0, true), pairedZcash = true, walletSigningSeat = 1,
            solanaMode = mode, privateSolanaProving = PrivateSolanaProvingState(enabled = true),
            privateSolana = SolanaSetupState("Private Solana connected",
                privateIdentity = PrivateSolanaIdentity("synthetic-private-destination", "synthetic-fee", mode))))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(display.value, null, wallet) {} } }
        }
        press("Menu")
        press("Send")
        waitFor("SOL", AccessibilityNodeInfo.ACTION_CLICK)
        press("SOL")
        waitFor("Solana recipient address", AccessibilityNodeInfo.ACTION_SET_TEXT)
        waitFor("Amount in SOL", AccessibilityNodeInfo.ACTION_SET_TEXT)
        setText("Solana recipient address", "synthetic-sol-recipient")
        setText("Amount in SOL", "0.2")
        tapWalletControl("USDC")
        reveal("Amount in USDC")
        waitFor("Amount in USDC", AccessibilityNodeInfo.ACTION_SET_TEXT)
        waitUntilHidden("synthetic-sol-recipient")
        setText("Solana recipient address", "synthetic-usdc-recipient")
        setText("Amount in USDC", "5.25")
        val connected = display.value
        test.runOnMainSync { display.value = connected.copy(privateSolana = null, solanaMode = null) }
        waitFor("Connect Private Solana through Tor to send from this wallet.")
        waitUntilHidden("Amount in USDC")
        assertFalse(has("Amount in ZEC"))
        press("Open Private Solana")
        waitFor("Solana provider key", AccessibilityNodeInfo.ACTION_SET_TEXT)
        press("Back")
        waitFor("Connect Private Solana through Tor to send from this wallet.")
        test.runOnMainSync { display.value = connected }
        waitFor("Amount in USDC")
        waitFor("5.25")
        press("SOL")
        waitFor("synthetic-sol-recipient")
        waitFor("0.2")
        val terms = doc("public" to false, "asset" to "SOL", "amount" to "200000000",
            "recipient" to recipient, "treeFee" to "1200")
        val draft = PrivateSolanaPreparedDraft("{}", terms.toString(), 5000, 900000)
        test.runOnMainSync { display.value = display.value.copy(privateSolanaDraft = draft) }
        waitFor("Review private payment")
        revealBySwiping(activity, "Creation network fee")
        revealBySwiping(activity, "Up to 0.0009 SOL")
        revealBySwiping(activity, "Request approvals")
        capture(activity, "paired-solana-proposal-review")
        test.runOnMainSync {
            display.value = display.value.copy(privateSolanaDraft = null,
                privateSolanaRequest = PrivateSolanaRequestStatus.Checking)
        }
        waitFor("Checking the proposal on Solana")
        waitFor("Check proposal", AccessibilityNodeInfo.ACTION_CLICK)
    }

    @Test
    fun pairedSolanaOpensTheNativePaymentReviewFromHome() = withActivity { activity ->
        val mode = SolanaSetupMode.PrivateMainnet
        val address = "solana-mainnet:02" + "31a9c34826".repeat(19) + "f074ac"
        val review = PrivateSolanaReview("synthetic", 1, address, "0.2 SOL", "0.0000012 SOL",
            1_800_000_000, false, "synthetic-digest", "synthetic-commitment", "synthetic-body",
            "synthetic-signature", true)
        val pending = PrivateSolanaPaymentRow(review.id, "Paired payment", PrivateSolanaApprovalState.Review)
        val display = mutableStateOf(page.copy(rules = FileWalletSetup.rules, publicSolana = null,
            fileSetup = FileSetupProgress(2, 5, 5, 0, true), pairedZcash = true, walletSigningSeat = 2,
            privateSolana = SolanaSetupState("Private Solana connected",
                privateIdentity = PrivateSolanaIdentity(address, "synthetic-fee", mode)),
            privateSolanaFunds = PrivateSolanaFunds.Ready(PrivateSolanaBalance(44, "1", "5", "0")),
            privateSolanaBalanceAt = nowMillis(),
            privateSolanaReview = review, privateSolanaPayments = listOf(pending)))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(display.value, null, wallet) {} } }
        }
        revealOnHome(activity, "Paired payment")
        press("Paired payment")
        waitFor("Close Solana payment")
        waitFor("Private payment")
        waitFor("0.2 SOL")
        automation.waitForIdle(300, 2_000)
        val footer = Rect().also(waitFor("Approve payment", AccessibilityNodeInfo.ACTION_CLICK)::getBoundsInScreen)
        capture(activity, "paired-solana-approval")
        revealSignerTerm(activity, "0.0000012 SOL")
        revealSignerTerm(activity, "Copy recipient address")
        revealSignerTerm(activity, "0.8 SOL")
        assertEquals(footer, Rect().also(waitFor("Approve payment", AccessibilityNodeInfo.ACTION_CLICK)::getBoundsInScreen))
        test.runOnMainSync {
            display.value = display.value.copy(privateSolanaReview = review.copy(canApprove = false),
                privateSolanaPayments = listOf(pending.copy(state = PrivateSolanaApprovalState.ApprovedHere)))
        }
        automation.waitForIdle(300, 2_000)
        revealSwapTerm("You approved · waiting for the group")
        waitUntilHidden("Approve payment")
        press("Close Solana payment")
        waitUntilHidden("Close Solana payment")
        waitFor("Menu")
        revealOnHome(activity, "Your assets")
    }

    @Test
    fun privateSolanaApprovalShowsExactTermsAndRemovesTheActionAfterApproval() = withActivity { activity ->
        val mode = SolanaSetupMode.PrivateMainnet
        val address = "solana-mainnet:02" + "31a9c34826".repeat(19) + "f074ac"
        val ready = page.copy(solanaMode = mode, publicSolana = null,
            privateSolana = SolanaSetupState("Private Solana address ready",
                privateIdentity = PrivateSolanaIdentity(address, "synthetic-fee", mode)))
        val review = PrivateSolanaReview("synthetic", 2, address, "0.2 SOL", "0.0000012 SOL",
            1_800_000_000, false, "synthetic-digest", "synthetic-commitment", "synthetic-body",
            "synthetic-signature", true)
        val displayed = mutableStateOf(review)
        show(activity) {
            PrivateSolanaApproval(ready, displayed.value, close = {}) {
                displayed.value = review.copy(canApprove = false)
            }
        }
        waitFor("Private payment")
        waitFor("Solana Mainnet")
        waitFor("0.2 SOL")
        reveal(address)
        reveal("0.0000012 SOL")
        reveal("Approve payment")
        press("Approve payment")
        revealSwapTerm("This payment is no longer collecting this device’s approval.")
        waitUntilHidden("Approve payment")
    }

    @Test
    fun publicSolanaApprovalWaitsForTheSelectedReviewAndReturnsToTheRecord() = withActivity { activity ->
        val source = activityPage()
        val payment = source.solanaPayments.single().copy(status = "Waiting for approvals", approvals = 1,
            needsApproval = true, canReview = true, canCheck = false, txId = null, slot = null)
        val wire = SolanaWireReview(SolanaPaymentKind.Usdc, listOf(
            SolanaReviewField("cluster", "mainnet"), SolanaReviewField("amount", "0.5"),
            SolanaReviewField("symbol", "USDC"), SolanaReviewField("fee", "10000"),
            SolanaReviewField("rent", "0"), SolanaReviewField("recipient", payment.recipient),
            SolanaReviewField("payer", "synthetic-fee-address")))
        val proposal = SolanaProposal(payment.id, payment.proposer, SolanaPaymentKind.Usdc, "synthetic-intent",
            "synthetic-message", "synthetic-fee-signature", payment.createdAt, swap = null)
        val checked = SolanaCheckedPayment(proposal, wire, "synthetic-digest", canApprove = true)
        val stale = checked.copy(proposal = proposal.copy(id = "another-payment"),
            review = wire.copy(fields = listOf(SolanaReviewField("amount", "900"), SolanaReviewField("symbol", "USDC"))))
        val displayed = mutableStateOf(source.copy(solanaPayments = listOf(payment), solanaReview = stale,
            publicSolanaBalance = PublicSolanaBalance("2.0", "7.125001", "0.35"),
            publicSolanaBalanceAt = nowMillis()))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(displayed.value, null, wallet) {} } }
        }
        tapWalletControl("Activity")
        revealOnHome(activity, "Send USDC")
        press("Send USDC")
        waitFor("Close Solana payment")
        waitFor("Waiting for approvals")
        press("Review payment")
        waitFor("Checking the Solana payment…")
        assertFalse(has("Approve payment"))
        assertFalse(has("900 USDC"))
        test.runOnMainSync { displayed.value = displayed.value.copy(solanaReview = checked) }
        waitFor("Needs your approval")
        waitFor("0.5 USDC")
        automation.waitForIdle(300, 2_000)
        val footer = Rect().also(waitFor("Approve payment", AccessibilityNodeInfo.ACTION_CLICK)::getBoundsInScreen)
        capture(activity, "public-solana-signer")
        revealSignerTerm(activity, "0.00001 SOL")
        revealSignerTerm(activity, payment.recipient)
        revealSignerTerm(activity, "6.625001 USDC")
        assertEquals(footer, Rect().also(waitFor("Approve payment", AccessibilityNodeInfo.ACTION_CLICK)::getBoundsInScreen))
        press("Close Solana payment")
        waitFor("Waiting for approvals")
        waitFor("Review payment", AccessibilityNodeInfo.ACTION_CLICK)
        press("Close Solana payment")
        waitUntilHidden("Close Solana payment")
        waitFor("Send USDC")
    }

    @Test
    fun approvedPrivateSolanaPaymentShowsSubmissionAndFinalizationSeparately() = withActivity { activity ->
        val mode = SolanaSetupMode.PrivateMainnet
        val address = "solana-mainnet:02" + "31a9c34826".repeat(19) + "f074ac"
        val ready = page.copy(solanaMode = mode, publicSolana = null,
            privateSolana = SolanaSetupState("Private Solana address ready",
                privateIdentity = PrivateSolanaIdentity(address, "synthetic-fee", mode)))
        val review = PrivateSolanaReview("synthetic-execution", 2, address, "0.2 SOL", "0.0000012 SOL",
            1_800_000_000, false, "synthetic-digest", "synthetic-commitment", "synthetic-body",
            "synthetic-signature", canApprove = false, canExecute = true)
        val pending = PrivateSolanaExecutionReceipt(review.id, "synthetic-transaction", mode, review.amount,
            address, 1_800_000_000_000, PrivateSolanaSettlement.Unverified, null)
        val receipt = mutableStateOf<PrivateSolanaExecutionReceipt?>(null)
        val progress = mutableStateOf(PrivateSolanaSendProgress("Submitting to Solana…"))
        show(activity) {
            val modal = SolanaReviewModal({}, false)
            if (receipt.value?.status == PrivateSolanaSettlement.Confirmed) {
                PrivateSolanaExecutionDetail(checkNotNull(receipt.value), ready, modal = modal, check = {})
            } else {
                PrivateSolanaApproval(ready.copy(privateSolanaReceipts = listOfNotNull(receipt.value),
                    privateSolanaSendProgress = mapOf(review.id to progress.value)), review,
                    close = {}, retry = { receipt.value = pending }, check = {
                        receipt.value = pending.copy(status = PrivateSolanaSettlement.Confirmed, slot = 44)
                    }, modal = modal, approve = {})
            }
        }
        waitFor("Submitting to Solana…")
        waitUntilHidden("Send approved payment")
        waitUntilHidden("Try again")
        activity.runOnUiThread { progress.value = PrivateSolanaSendProgress("The service could not answer.", true) }
        waitFor("The service could not answer.")
        waitFor("Try again")
        press("Try again")
        waitFor("Outcome unverified")
        waitUntilHidden("Try again")
        waitFor("Check transaction")
        press("Check transaction")
        waitFor("Finalized on Solana")
        revealSignerTerm(activity, "synthetic-transaction")
        revealSignerTerm(activity, "44")
    }

    @Test
    fun mainnetPortfolioShowsRecordedValuesInBothRanges() = withActivity { activity ->
        val now = 1_800_000_000_000L
        fun observation(at: Long, zec: String, usd: String): PortfolioObservation = PortfolioObservation(at,
            listOf(PortfolioPosition(OverviewAsset.Zec, BigDecimal(zec), BigDecimal(usd), at, at)))
        val history = listOf(observation(now - 172_800_000, "2", "40"),
            observation(now - 720_000, "2", "45"), observation(now - 660_000, "2", "48"),
            observation(now - 600_000, "2", "47"), observation(now - 540_000, "2", "53"),
            observation(now - 480_000, "2", "50"), observation(now - 220_000, "2.5", "50"),
            observation(now - 160_000, "2.5", "55"), observation(now - 100_000, "2.5", "53"),
            observation(now - 40_000, "2.5", "56"))
        val portfolio = WalletPortfolioPage(now, PortfolioValuation(observation(now, "2.5", "56.92"), emptyList()),
            history, "kraken", marketUnavailable = false)
        val shown = mutableStateOf(portfolio)
        lateinit var scrollState: ScrollState
        showWithScroll(activity, "mainnet portfolio") { scroll ->
            scrollState = scroll
            Overview(page.copy(portfolio = shown.value), {}, {}, {}, {}, {}, {}, swap = {})
        }
        fun scrollToPortfolio() {
            runBlocking { withContext(Dispatchers.Main) { scrollState.scrollTo(0) } }
            test.waitForIdleSync()
            automation.waitForIdle(150, 2_000)
        }
        waitFor("Estimated portfolio value")
        waitFor("$142.30")
        waitFor("Gaps mark periods without comparable observations.")
        reveal("1M")
        press("1D")
        val rangeDeadline = SystemClock.elapsedRealtime() + 6_000
        var chart = waitFor("Explore portfolio history")
        while (chart.stateDescription?.toString() != "9 observations" && SystemClock.elapsedRealtime() < rangeDeadline) {
            SystemClock.sleep(80)
            chart = waitFor("Explore portfolio history")
        }
        assertEquals("9 observations", chart.stateDescription?.toString())
        if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
            SystemClock.sleep(500)
            capture(activity, "mainnet-portfolio")
        }
        val previous = checkNotNull(chart.actionList.firstOrNull { it.label?.toString() == "Previous observation" })
        assertTrue(chart.performAction(previous.id))
        waitFor("Recorded portfolio value")
        waitFor("$140.00")
        reveal("Current balance")
        press("Current balance")
        waitUntilHidden("Current balance")
        scrollToPortfolio()
        waitFor("$142.30")
        val bounds = Rect().also(waitFor("Explore portfolio history")::getBoundsInScreen)
        val start = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                (bounds.left + 8).toFloat(), bounds.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                assertTrue(automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
            if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(45)
        }
        revealSwapTerm("$90.00")
        reveal("Current balance")
        press("Current balance")
        waitUntilHidden("Current balance")
        revealSwapTerm("$142.30")
        test.runOnMainSync { shown.value = portfolio.copy(value = PortfolioValuation(null, listOf(OverviewAsset.Zec)),
            marketUnavailable = true) }
        scrollToPortfolio()
        waitFor("Last recorded portfolio value")
        if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
            SystemClock.sleep(500)
            capture(activity, "mainnet-portfolio-stale")
        }
        waitFor("$140.00")
        reveal("Market prices could not be refreshed.")
    }

    @Test
    fun portfolioOpensFromMoreAndEarnSavesInterestLocally() = withActivity { activity ->
        val now = nowMillis()
        val prices = mapOf(OverviewAsset.Zec to PortfolioPrice(BigDecimal("40"), now - 100),
            OverviewAsset.Sol to PortfolioPrice(BigDecimal("100"), now - 100),
            OverviewAsset.Usdc to PortfolioPrice(BigDecimal.ONE, now - 100))
        val balances = page.copy(walletName = "Example wallet", walletGroup = "4".repeat(20),
            balance = doc("spendable" to 200_000_000L), zcashHistoryCurrent = true, zcashBalanceAt = now,
            solanaMode = SolanaSetupMode.PrivateMainnet, privateSolanaBalanceAt = now,
            privateSolanaFunds = PrivateSolanaFunds.Ready(PrivateSolanaBalance(10, "1.5", "25", "0")))
        val valuation = valuePortfolio(portfolioHoldings(balances), prices, now)
        val observation = checkNotNull(valuation.observation)
        val walletPage = balances.copy(portfolio = WalletPortfolioPage(now, valuation,
            listOf(observation.copy(at = now - 60_000), observation), "kraken", marketUnavailable = false,
            prices = prices))
        val preferences = EarnPreferences(activity.applicationContext)
        val original = OverviewAsset.Zec in preferences.selected()
        val wide = activity.resources.configuration.screenWidthDp >= 720
        preferences.set(OverviewAsset.Zec, false)
        try {
            test.runOnMainSync {
                val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
                activity.setContent { ZigsTheme { WalletScreen(walletPage, null, wallet) {} } }
            }
            press("More")
            waitForWalletMenu(activity)
            revealSwapTerm("Portfolio")
            press("Portfolio")
            waitFor("Total value")
            waitFor("$255.00")
            reveal("100.0%")
            if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
                SystemClock.sleep(500)
                capture(activity, "portfolio-summary")
            }
            reveal("Allocation by chain")
            if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
                SystemClock.sleep(500)
                capture(activity, "portfolio-allocation")
                if (wide) {
                    reveal("Asset and privacy")
                    SystemClock.sleep(500)
                    capture(activity, "portfolio-assets")
                    revealSwapTerm("Allocation by chain")
                }
            }
            reveal("Value history")
            press("Value history")
            waitFor("Estimated portfolio value")
            reveal("Done")
            press("Done")
            waitUntilHidden("Explore portfolio history")
            revealSwapTerm("Explore Earn")
            press("Explore Earn")
            waitFor("Coming soon")
            reveal("Upcoming private yield tracks")
            if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
                SystemClock.sleep(500)
                capture(activity, "earn-preview")
            }
            press("View Portfolio")
            waitFor("Total value")
            if (wide) {
                assertEquals("$255.00", waitFor("$255.00").text?.toString())
                return@withActivity
            }
            press("Explore Earn")
            waitFor("Coming soon")
            automation.waitForIdle(150, 2_000)
            reveal("Save interest in ZEC")
            if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
                SystemClock.sleep(500)
                capture(activity, "earn-opportunities")
            }
            press("Save interest in ZEC")
            waitFor("Remove saved interest in ZEC")
            assertTrue(OverviewAsset.Zec in EarnPreferences(activity.applicationContext).selected())
            press("Back")
            waitFor("Total value")
            waitFor("$255.00")
            press("Explore Earn")
            waitFor("Coming soon")
            automation.waitForIdle(150, 2_000)
            reveal("Remove saved interest in ZEC")
            press("Remove saved interest in ZEC")
            waitFor("Save interest in ZEC")
            assertFalse(OverviewAsset.Zec in preferences.selected())
        } finally {
            preferences.set(OverviewAsset.Zec, original)
        }
    }

    @Test
    fun mainnetOverviewShowsTheWalletSplitSeparatelyFromTheChart() = withActivity { activity ->
        val now = nowMillis()
        val quotes = mapOf(OverviewAsset.Zec to PortfolioPrice(BigDecimal("40"), now))
        val base = page.copy(balance = doc("spendable" to 200_000_000L), zcashBalanceAt = now,
            zcashHistoryCurrent = true, solanaNotConfigured = true, publicSolana = null,
            publicZec = PublicZecState("Ready", PublicZecIdentity("synthetic-public-zec", emptyList())))
        val valuation = valuePortfolio(portfolioHoldings(base), quotes, now)
        val portfolio = WalletPortfolioPage(now, valuation, listOf(checkNotNull(valuation.observation)),
            "kraken", false, prices = quotes)
        val funds = PublicZecBalance(50_000_000L, 1, false)
        val shown = mutableStateOf(base.copy(portfolio = portfolio, publicZecFunds = PublicZecFunds.Reading))
        lateinit var scroll: ScrollState
        showWithScroll(activity, "wallet balance split") {
            scroll = it
            Overview(shown.value, {}, {}, {}, {}, {}, {}, swap = {})
        }
        fun setBalances(public: PublicZecBalance, private: Long = 200_000_000L, publicAt: Long = now) {
            runBlocking(Dispatchers.Main) {
                shown.value = shown.value.copy(balance = doc("spendable" to private),
                    publicZecFunds = PublicZecFunds.Ready(public, publicAt))
                scroll.scrollTo(0)
            }
            test.waitForIdleSync()
        }
        waitFor("Estimated portfolio value")
        revealBySwiping(activity, "Wallet balance split")
        revealBySwiping(activity, "Reading the public ZEC balance")
        setBalances(funds)
        revealBySwiping(activity, "Private $80.00 · Public $20.00")
        capture(activity, "mainnet-wallet-split")
        setBalances(funds, publicAt = now - portfolioBalanceFreshMs - 1L)
        revealBySwiping(activity, "Public ZEC balance is out of date")
        waitUntilHidden("Private $80.00 · Public $20.00")
        assertEquals(null, overviewAssets(shown.value).first().total)
        capture(activity, "mainnet-wallet-split-stale")
        setBalances(funds.copy(more = true))
        revealBySwiping(activity, "Public ZEC balance is incomplete")
        waitUntilHidden("Private $80.00 · Public $20.00")
        setBalances(funds.copy(total = 0))
        revealBySwiping(activity, "Everything is private")
        setBalances(funds, private = 0L)
        revealBySwiping(activity, "Everything is public")
        setBalances(funds.copy(total = 0), private = 0L)
        waitUntilHidden("Wallet balance split")
    }

    @Test
    fun overviewShowsExactBalanceSidesAndOpensBothSolanaMoves() = withActivity { activity ->
        val mode = SolanaSetupMode.PrivateMainnet
        val funded = page.copy(balance = doc("spendable" to 123_456_789L, "pending" to 1L),
            zcashHistoryCurrent = true, publicZec = PublicZecState("Public ZEC address ready",
                PublicZecIdentity("synthetic-public-zec", emptyList())),
            publicZecFunds = PublicZecFunds.Ready(PublicZecBalance(10_000_001, 1, false)),
            solanaMode = mode, publicSolanaBalance = PublicSolanaBalance("1.000000001", "12.000001", "0.01"),
            privateSolana = SolanaSetupState("Private Solana address ready",
                privateIdentity = PrivateSolanaIdentity("synthetic-private-solana", "synthetic-fee", mode)),
            privateSolanaFunds = PrivateSolanaFunds.Ready(PrivateSolanaBalance(10, "1.5", "3.000001", "0")),
            privateSolanaProving = PrivateSolanaProvingState(enabled = true))
        val shown = overviewAssets(funded)
        assertEquals("1.33456791 ZEC", shown[0].totalText)
        assertEquals("2.500000001 SOL", shown[1].totalText)
        assertEquals("15.000002 USDC", shown[2].totalText)
        val incomplete = overviewAssets(funded.copy(publicZecFunds = PublicZecFunds.Ready(PublicZecBalance(1, 1, true)),
            publicSolanaBalance = PublicSolanaBalance("1", null, "0", usdcError = "Unavailable")))
        assertEquals("At least 1.23456791 ZEC", incomplete[0].totalText)
        assertEquals("At least 0.00000001 ZEC", incomplete[0].publicText)
        assertEquals("3.000001 USDC", incomplete[2].privateText)
        assertEquals(null, incomplete[2].totalText)

        val move = AtomicReference<Pair<BalanceMoveDirection, String>>()
        val zecMove = AtomicBoolean(false)
        lateinit var overviewScroll: ScrollState
        showWithScroll(activity, "balance sides") { scroll ->
            overviewScroll = scroll
            Overview(funded, {}, {}, {}, {}, {}, {}, swap = {},
                moveSolana = { direction, amount -> move.set(direction to amount) },
                makeZecPrivate = { zecMove.set(true) })
        }
        waitFor("Total ZEC balance")
        waitFor("1.33456791")
        val scrollStep = (activity.resources.displayMetrics.density * 160).toInt()
        fun findOnOverview(label: String, click: Boolean = false) {
            val action = AccessibilityNodeInfo.ACTION_CLICK.takeIf { click }
            fun findInViewport(): Boolean {
                val node = find(label, action) ?: return false
                val bounds = Rect().also(node::getBoundsInScreen)
                val screen = activity.resources.displayMetrics.heightPixels
                if (bounds.top < 28 || bounds.bottom > screen - 12 || bounds.height() < 18) return false
                return !click || node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            if (findInViewport()) return
            for (position in 0..overviewScroll.maxValue step scrollStep) {
                runBlocking { withContext(Dispatchers.Main) { overviewScroll.scrollTo(position) } }
                test.waitForIdleSync()
                automation.waitForIdle(100, 2_000)
                if (findInViewport()) return
            }
            throw AssertionError("Missing accessible overview element $label")
        }
        if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
            SystemClock.sleep(500)
            capture(activity, "overview-balance-hero")
        }
        findOnOverview("Your assets")
        findOnOverview("Make ZEC private", click = true)
        assertTrue(zecMove.get())
        findOnOverview("2.500000001 SOL")
        findOnOverview("Make SOL public")
        if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
            SystemClock.sleep(500)
            capture(activity, "overview-balance-sides")
        }
        findOnOverview("Make SOL public", click = true)
        reveal("From private")
        reveal("To public")
        setText("Amount in SOL", "0.000000001")
        press("Review move")
        assertEquals(BalanceMoveDirection.ToPublic to "0.000000001", move.get())
        press("Cancel")
        waitUntilHidden("To public")
        findOnOverview("Make SOL private", click = true)
        reveal("From public")
        reveal("To private")
        setText("Amount in SOL", "0.000000002")
        press("Review move")
        assertEquals(BalanceMoveDirection.ToPrivate to "0.000000002", move.get())
        press("Cancel")
        waitUntilHidden("To private")
        findOnOverview("15.000002 USDC")
    }

    @Test
    fun walletSetupShowsSingleApprovalRulesAndAcknowledgesAllDevices() = withActivity { activity ->
        val state = mutableStateOf(WalletRules(2, 2, WalletNetwork.Mainnet))
        val continued = AtomicBoolean(false)
        show(activity, "approval rule choices") {
            ChooseRule(state.value, false, { state.value = it }) { continued.set(true) }
        }
        revealBySwiping(activity, "Both devices must approve")
        revealBySwiping(activity, "Continue")
        assertEquals(null, find("Continue", AccessibilityNodeInfo.ACTION_CLICK))
        val disclosure = "I understand that losing one device stops payments until signing access is restored."
        revealBySwiping(activity, disclosure)
        press(disclosure)
        press("Continue")
        assertTrue(continued.get())
        revealBySwiping(activity, "Just me on this device")
        press("Just me on this device")
        assertEquals(WalletRules(1, 1, WalletNetwork.Mainnet), state.value)
        revealBySwiping(activity, "This device alone can spend all wallet funds. Keep its recovery file and passphrase safe.")
        waitUntilHidden(disclosure)
        if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
            capture(activity, "wallet-rule-one-device")
        }
        show(activity, "shared approvals") {
            ChooseRule(state.value, true, { state.value = it }) {}
        }
        test.runOnMainSync { state.value = WalletRules(3, 2, WalletNetwork.Mainnet) }
        revealBySwiping(activity, "Any one person")
        press("Any one person")
        assertEquals(WalletRules(3, 1, WalletNetwork.Mainnet), state.value)
        revealBySwiping(activity, "Any one signing device or its recovery file and passphrase can spend all wallet funds.")
        show(activity, "business approvals") {
            ChooseRule(WalletRules(3, 2, WalletNetwork.Mainnet), true, {}, minimumApprovals = 2) {}
        }
        revealBySwiping(activity, "Everyone must approve")
        waitUntilHidden("Any one person")
    }

    @Test
    fun connectedSitesOpensFromSettingsAndShowsTheSelectedWallet() = withActivity { activity ->
        val group = "a".repeat(20)
        val grant = WebsiteGrant(group, "https://merchant.example.invalid", "1".repeat(32), 10L)
        val withWebsite = page.copy(walletGroup = group, websiteAccess = WebsiteAccess(listOf(grant)))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(withWebsite, null, wallet) {} } }
        }
        press("More")
        waitForWalletMenu(activity)
        revealBySwiping(activity, "Settings")
        press("Settings")
        waitFor("This device")
        revealBySwiping(activity, "Connected sites")
        press("Connected sites")
        waitFor("Access to this wallet")
        waitFor(grant.origin)
        waitFor(grant.address)
        capture(activity, "connected-sites-settings")
        press("Back")
        waitFor("This device")
    }

    @Test
    fun connectedSitesDisconnectTargetsOneGrantAndKeepsTheOther() = withActivity { activity ->
        val group = "a".repeat(20)
        val first = WebsiteGrant(group, "https://merchant.example.invalid", "1".repeat(32), 20L)
        val second = first.copy(origin = "https://second.example.invalid", grantedAt = 10L)
        val selected = AtomicReference<WebsiteGrant>()
        val displayed = mutableStateOf(WebsiteAccess(listOf(first, second)))
        show(activity, "website permissions") {
            WebsiteAccessScreen(page.copy(walletGroup = group, websiteAccess = displayed.value), {}, { grant ->
                selected.set(grant)
                displayed.value = WebsiteAccess(displayed.value.grants.filterNot { it == grant })
            })
        }
        waitFor("Connected sites")
        revealBySwiping(activity, "Disconnect ${first.origin}")
        press("Disconnect ${first.origin}")
        assertEquals(first, selected.get())
        waitUntilHidden(first.origin)
        revealBySwiping(activity, "Disconnect ${second.origin}")
        press("Disconnect ${second.origin}")
        assertEquals(second, selected.get())
        waitFor("No connected sites")
    }

    @Test
    fun configuredWebsiteIntentRejectsAnUnpinnedBrowserBeforeOpeningATab() {
        assumeTrue(BuildConfig.WEBSITE_BROWSER_PACKAGE == "com.android.settings" &&
            BuildConfig.WEBSITE_BROWSER_CERTIFICATE == "0".repeat(64))
        val uri = android.net.Uri.parse("zigs://site/connect").buildUpon()
            .appendQueryParameter("ticket", ByteArray(32).base64Url())
            .appendQueryParameter("url", "https://merchant.example.invalid/native-connection").build()
        val launch = Intent(Intent.ACTION_VIEW, uri)
            .setClassName(test.targetContext.packageName, "app.zigs.android.WebsiteConnectionEntry")
        withActivity(launch) {
            waitFor("Open website in browser")
            waitFor("https://merchant.example.invalid")
            press("Open browser")
            waitFor("Website connection unavailable")
            waitFor("Use the configured, verified browser to connect.")
        }
    }

    @Test
    fun websiteConsentShowsTheExactAccountAndWaitsForAnExplicitDecision() = withActivity { activity ->
        val site = "https://merchant.example.invalid"
        val address = "11111111111111111111111111111111"
        val review = WebsiteConnectionReview(WebsiteConnectionRequest(site), "a".repeat(20), address)
        val decision = AtomicReference<String>()
        show(activity, "website connection") {
            WebsiteWalletConsent("Example public wallet", review, { decision.set("cancelled") },
                { decision.set("connected") })
        }
        waitFor("Connect a website")
        waitFor(site)
        waitFor("Example public wallet")
        waitFor("Public Solana Mainnet")
        waitFor(address)
        assertNull(decision.get())
        automation.waitForIdle(350, 2_000)
        capture(activity, "website-connection-consent")
        press("Connect")
        assertEquals("connected", decision.get())
        press("Cancel")
        assertEquals("cancelled", decision.get())
    }

    @Test
    fun dedicatedWebsiteWalletChoiceKeepsSetupAndConnectionAsSeparateDecisions() = withActivity { activity ->
        val origin = "https://merchant.example.invalid"
        val setup = mutableStateOf(false)
        val decision = AtomicReference<String>()
        show(activity, "create website wallet") {
            if (setup.value) {
                val form = WalletForm(walletName = "Example website wallet", signerName = "Example device", rules = page.rules)
                CreateReview(form, false, DeviceProtection.Unlocked, websiteOrigin = origin) { decision.set("setup") }
            } else WebsiteConnectChoice(page.copy(publicSolana = null), origin, null, {},
                create = { setup.value = true }, choose = { decision.set("choose") }, connect = { decision.set("connect") })
        }
        waitFor(origin)
        assertFalse(has("Connect"))
        revealSignerTerm(activity, "Create a separate website wallet")
        automation.waitForIdle(300, 2_000)
        capture(activity, "separate-website-wallet-choice")
        press("Create a separate website wallet")
        waitFor("Review your wallet")
        revealBySwiping(activity, "Public Solana Mainnet")
        revealBySwiping(activity, origin)
        assertNull(decision.get())
        automation.waitForIdle(300, 2_000)
        capture(activity, "separate-website-wallet-review")
        revealBySwiping(activity, "Start wallet setup")
        press("Start wallet setup")
        assertEquals("setup", decision.get())
    }

    @Test
    fun replacementPaymentReviewShowsBothWalletsAndItsVerificationGate() = withActivity { activity ->
        val group = "c".repeat(20)
        val recipient = "u1syntheticreplacementwalletaddress"
        val review = PaymentReview("d".repeat(20), listOf(PaymentRecipient(recipient, 250_000)),
            250_000, 10_000, "synthetic", "e".repeat(64), 100_000, replacementId = group)
        val checked = mutableStateOf(false)
        val approval = AtomicReference<PaymentReview>()
        show(activity, "replacement payment") {
            val status = if (checked.value) "Needs your approval" else "Verify the replacement wallet on this device."
            val target = WalletReplacement(group, "Example replacement wallet", recipient.takeIf { checked.value })
            ReviewPayment(PaymentState(review, status, pending = true, canApprove = checked.value),
                page.copy(replacement = target), approve = { approval.set(it) }, submit = { _, _ -> }, cancel = {}, buildProof = {}, discussion = null)
        }
        waitFor("Move ZEC to replacement wallet")
        waitFor("Verify the replacement wallet on this device.")
        assertFalse(has("Approve move"))
        test.runOnMainSync { checked.value = true }
        revealBySwiping(activity, "Example replacement wallet")
        revealBySwiping(activity, "This device verified the replacement wallet address.")
        revealBySwiping(activity, recipient)
        automation.waitForIdle(300, 2_000)
        capture(activity, "replacement-wallet-payment-review")
        revealBySwiping(activity, "Approve move")
        press("Approve move")
        assertEquals(review, approval.get())
    }

    @Test
    fun originalOnlySignerChecksAnIndependentAddressBeforeApprovingTheMove() = withActivity { activity ->
        val group = "c".repeat(20)
        val address = "u1syntheticreplacementwalletaddress"
        val review = PaymentReview("d".repeat(20), listOf(PaymentRecipient(address, 250_000)),
            250_000, 10_000, "synthetic", "e".repeat(64), 100_000, replacementId = group)
        val supplied = AtomicReference<String>()
        val approval = AtomicReference<PaymentReview>()
        val compared = mutableStateOf(false)
        show(activity, "compare replacement address") {
            val status = if (compared.value) ReplacementAddressStatus.Matched else ReplacementAddressStatus.NeedsComparison
            val payment = PaymentState(review, status.problem ?: "Needs your approval", pending = true,
                canApprove = compared.value, replacementAddress = status, canCompareReplacementAddress = !compared.value)
            ReviewPayment(payment, page.copy(replacement = WalletReplacement(group, null, null)),
                approve = { approval.set(it) }, submit = { _, _ -> }, cancel = {}, buildProof = {}, discussion = null,
                compareReplacementAddress = {
                    supplied.set(it)
                    compared.value = true
                })
        }
        revealSignerTerm(activity, "Replacement wallet address")
        assertFalse(has("Copy replacement wallet address"))
        revealSignerTerm(activity, "Address from the verified wallet")
        assertFalse(has("Approve move"))
        assertNull(supplied.get())
        automation.waitForIdle(300, 2_000)
        capture(activity, "replacement-wallet-address-comparison")
        setText("Address from the verified wallet", address)
        revealSignerTerm(activity, "Check address")
        press("Check address")
        assertEquals(address, supplied.get())
        assertNull(approval.get())
        revealSignerTerm(activity, "Approve move")
        press("Approve move")
        assertEquals(review, approval.get())
    }

    @Test
    fun expiredReplacementMoveOpensTheVerifiedMoveReviewFromHome() = withActivity { activity ->
        val target = WalletReplacement("c".repeat(20), "Example replacement wallet", requestMainAddress)
        val prior = PaymentReview("d".repeat(20), listOf(PaymentRecipient(requestMainAddress, 250_000)),
            250_000, 10_000, "synthetic-original-sighash", "e".repeat(64), 100_000, replacementId = target.id)
        val expired = PaymentState(prior, "Expired", pending = false, renewalMode = ZecRenewalMode.SameInputs,
            replacementAddress = ReplacementAddressStatus.VerifiedLocally)
        val shown = mutableStateOf(page.copy(walletGroup = "b".repeat(20), replacement = target,
            payments = listOf(expired), zcashHistoryCurrent = true,
            balance = doc("max_send" to 490_000L, "max_fee" to 10_000L, "spendable" to 500_000L)))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(shown.value, null, wallet) {} } }
        }
        revealOnHome(activity, "Review expired move")
        assertFalse(has("Review ZEC move"))
        automation.waitForIdle(700, 3_000)
        automation.clearCache()
        press("Review expired move")
        waitFor("Close payment details")
        press("Propose again")

        val next = prior.copy(id = "f".repeat(20), recipients = listOf(PaymentRecipient(requestMainAddress, 490_000)),
            amount = 490_000, expiry = 110_000, sighash = "synthetic-new-sighash", txid = "a".repeat(64))
        test.runOnMainSync {
            shown.value = shown.value.copy(draft = PaymentDraft(next, "{}", renewal = ZecRenewal(prior, ZecRenewalMode.SameInputs)))
        }
        waitFor("Move ZEC to replacement wallet")
        revealOnHome(activity, "Example replacement wallet")
        revealOnHome(activity, "0.0049 ZEC")
        revealOnHome(activity, "This proposal still uses the ZEC selected for the earlier payment and needs new approvals.")
        revealOnHome(activity, "Request approvals")
        capture(activity, "replacement-wallet-expired-move")
        press("Back")
        waitFor("Close payment details")
        waitFor("Propose again")
    }

    @Test
    fun replacementWalletStopsSharingTheOldPrivateZecAddress() = withActivity { activity ->
        val target = WalletReplacement("c".repeat(20), "Example replacement wallet", null)
        show(activity, "receive while moving") {
            WalletReceive(page.copy(replacement = target), ReceiveSelection(ReceiveAsset.Zec, false),
                {}, {}, {}, mode = null)
        }
        waitFor("Use the replacement wallet’s Zcash address.")
        assertFalse(has("Copy ZEC address"))
        assertFalse(has(zecAddress))
    }

    @Test
    fun changeDevicesFromSettingsReviewsTheOriginalAndNewApprovalRules() = withActivity { activity ->
        val source = page.copy(walletGroup = "c".repeat(20), rules = WalletRules(3, 2, WalletNetwork.Testnet),
            setupProtectionSkipped = true)
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(source, null, wallet) {} } }
        }
        press("More")
        waitForWalletMenu(activity)
        revealBySwiping(activity, "Settings")
        press("Settings")
        revealSignerTerm(activity, "Advanced wallet management")
        press("Advanced wallet management")
        revealSignerTerm(activity, "Change devices")
        press("Change devices")
        waitFor("Change devices")
        revealSignerTerm(activity, "New wallet name")
        setText("New wallet name", "Example replacement wallet")
        revealSignerTerm(activity, "This device’s label")
        setText("This device’s label", "Example device")
        revealSignerTerm(activity, "Just me on this device")
        press("Just me on this device")
        revealSignerTerm(activity, "Continue")
        press("Continue")
        waitFor("Review replacement wallet")
        revealSignerTerm(activity, "Example replacement wallet")
        revealSignerTerm(activity, "Zcash testnet")
        revealSignerTerm(activity, "1 of 1 device")
        revealSignerTerm(activity, "2 of 3 devices")
        automation.waitForIdle(300, 2_000)
        capture(activity, "replacement-wallet-setup-review")
        revealSignerTerm(activity, "Create replacement wallet")
    }

    @Test
    fun cancellingAReplacementLinkRequiresAnExplicitDecision() = withActivity { activity ->
        val choice = AtomicReference<String>()
        show(activity, "cancel replacement link") {
            CancelReplacementDialog("Example replacement wallet", { choice.set("keep") }, { choice.set("cancel") })
        }
        waitFor("Cancel replacement link?")
        waitFor("Keep link")
        assertNull(choice.get())
        press("Keep link")
        assertEquals("keep", choice.get())
        press("Cancel link")
        assertEquals("cancel", choice.get())
    }

    @Test
    fun websitePaymentShowsCheckedTermsAndRequiresExplicitApprovalRequest() = withActivity { activity ->
        val group = "a".repeat(20)
        val site = "https://merchant.example.invalid"
        val account = NearBase58.encode(ByteArray(32) { 1 })
        val recipient = NearBase58.encode(ByteArray(32) { 2 })
        val request = WebsiteConnectionRequest(site, WebsiteRequestMethod.SignAndSend, account)
        val review = WebsiteConnectionReview(request, group, account)
        val terms = SolanaWireReview(SolanaPaymentKind.Usdc, listOf(SolanaReviewField("amount", "1.025"),
            SolanaReviewField("recipient", recipient), SolanaReviewField("fee", "10000")))
        val draft = SolanaDraft("fixture", "", "", "", terms, 100L)
        val payment = WebsitePaymentReview(review, draft, WebsiteGrant(group, site, account, 100L))
        val decision = AtomicReference<String>()
        show(activity, "website payment") {
            WebsitePaymentConsent(page, payment, { decision.set("cancelled") }, { decision.set("requested") })
        }
        waitFor("Review website payment")
        waitFor("Public Solana Mainnet")
        waitFor(site)
        waitFor(account)
        revealSignerTerm(activity, "1.025 USDC")
        automation.waitForIdle(300, 2_000)
        capture(activity, "website-payment-review")
        revealSignerTerm(activity, recipient)
        revealSignerTerm(activity, "0.00001 SOL")
        revealSignerTerm(activity, page.rules.summary)
        assertNull(decision.get())
        automation.waitForIdle(250, 2_000)
        capture(activity, "website-payment-review-costs")
        press("Request approvals")
        assertEquals("requested", decision.get())
    }

    @Test
    fun anchoredWalletPickerReordersAndKeepsTheCurrentWalletOpenUntilSelection() = withActivity { activity ->
        val first = SavedWallet("1".repeat(20), "Example personal wallet", page.rules)
        val second = SavedWallet("2".repeat(20), "Example test wallet", page.rules.copy(network = WalletNetwork.Testnet))
        val third = SavedWallet("3".repeat(20), "Example reserve wallet", page.rules)
        val pending = SavedWallet("4".repeat(20), "Example incomplete setup", page.rules, individualPending = true)
        val initial = listOf(first, second, third)
        val wallets = mutableStateOf(initial + pending)
        val selected = AtomicReference<String>()
        val library = AtomicBoolean(false)
        val order = AtomicReference<List<String>>()
        show(activity, "anchored wallet switcher") {
            WalletSwitchTrigger(page.copy(walletName = first.name, walletGroup = first.id, wallets = wallets.value),
                WalletSwitchActions(select = selected::set, reorder = { before, next ->
                    assertEquals(wallets.value.filter { it.canSwitchDirectly }.map { it.id }, before)
                    order.set(next)
                    wallets.value = next.map { id -> initial.single { it.id == id } } + pending
                }, showLibrary = { library.set(true) }), fallback = { library.set(true) })
            Text("Example wallet remains open")
        }
        press(first.name)
        waitFor("Your wallets")
        waitFor("Current")
        waitFor(second.name)
        waitUntilHidden(pending.name)
        automation.waitForIdle(300, 2_000)
        capture(activity, "anchored-wallet-switcher")

        fun popupNodes(): List<AccessibilityNodeInfo> =
            automation.rootInActiveWindow?.let { nodes(it).toList() }.orEmpty()
        val keyAt = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val altDown = KeyEvent(keyAt, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_DPAD_DOWN, 0,
                KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                InputDevice.SOURCE_KEYBOARD)
            assertTrue(automation.injectInputEvent(altDown, true))
        }
        test.waitForIdleSync()
        assertEquals(listOf(second.id, first.id, third.id), order.get())
        waitFor("${first.name}, position 2 of 3.")
        automation.clearCache()
        val grip = Rect().also(waitFor("Reorder ${first.name}")::getBoundsInScreen)
        val current = checkNotNull(popupNodes().firstOrNull {
            val bounds = Rect().also(it::getBoundsInScreen)
            grip.centerY() in bounds.top until bounds.bottom &&
                it.actionList.any { action -> action.label?.toString() == "Move up" }
        }) { "The current row should expose its Move up action." }
        val moveUp = checkNotNull(current.actionList.firstOrNull { it.label?.toString() == "Move up" })
        assertTrue(current.performAction(moveUp.id))
        waitFor("${first.name}, position 1 of 3.")
        assertEquals(initial.map { it.id }, order.get())

        val from = Rect().also(waitFor("Reorder ${first.name}")::getBoundsInScreen)
        val to = Rect().also(waitFor("Reorder ${second.name}")::getBoundsInScreen)
        val drag = automation.executeShellCommand("input swipe ${from.centerX()} ${from.centerY()} " +
            "${to.centerX()} ${to.centerY() + 16} 540")
        ParcelFileDescriptor.AutoCloseInputStream(drag).use { it.readBytes() }
        waitFor("${first.name}, position 2 of 3.")
        assertEquals(listOf(second.id, first.id, third.id), order.get())
        assertNull(selected.get())
        assertFalse(library.get())

        press("Close wallet switcher")
        waitUntilHidden("Your wallets")
        waitFor("Example wallet remains open")
        press(first.name)
        waitFor("Your wallets")
        val firstRow = Rect().also(waitFor("Reorder ${first.name}")::getBoundsInScreen)
        val secondRow = Rect().also(waitFor("Reorder ${second.name}")::getBoundsInScreen)
        assertTrue(secondRow.centerY() < firstRow.centerY())
        press(second.name)
        waitUntilHidden("Your wallets")
        assertEquals(second.id, selected.get())
    }

    @Test
    fun walletOpeningIsInterruptibleAndRespectsInputAndMotionSettings() = withActivity { activity ->
        val art = WalletArtIdentity(WalletNetwork.Mainnet, "u1" + "q".repeat(160) + "11")
        val saved = SavedWallet("4".repeat(20), "Example opening wallet", page.rules, artwork = art)
        val library = page.copy(started = false, walletGroup = null)
        val active = page.copy(walletGroup = saved.id,
            setup = SetupState("Wallet ready", wallet = doc("address" to art.address, "network" to art.network.wire)))
        val opened = mutableStateOf(false)
        val presses = AtomicInteger()
        val input = Color(0xff13679b)
        test.runOnMainSync {
            activity.setContent {
                ZigsTheme {
                    WalletOpeningHost(if (opened.value) active else library, overview = opened.value,
                        inFlow = true, blocked = false) {
                        Box(Modifier.fillMaxSize().background(input).clickable(enabled = opened.value) {
                            presses.incrementAndGet()
                        }) {
                            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                                if (opened.value) Text("Example Overview ready")
                                else Welcome(false, listOf(saved), { opened.value = true }, {}, {}, {}, {}, null)
                            }
                        }
                    }
                }
            }
        }
        fun hasLivePixels(): Boolean {
            val screen = checkNotNull(automation.takeScreenshot())
            return try {
                screen.getPixel(screen.width / 2, screen.height * 3 / 4) == 0xff13679b.toInt()
            } finally { screen.recycle() }
        }
        fun awaitPixels(live: Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 3_500
            while (SystemClock.elapsedRealtime() < deadline) {
                if (hasLivePixels() == live) return
                SystemClock.sleep(24)
            }
            assertEquals("Wallet opening scene visibility", live, hasLivePixels())
        }
        fun reset() {
            test.runOnMainSync { opened.value = false }
            waitFor(saved.name)
            automation.waitForIdle(300, 2_000)
        }

        reset()
        press(saved.name)
        waitFor("Example Overview ready")
        repeat(4) { assertTrue("Accessibility activation should open immediately", hasLivePixels()) }
        reset()
        tapWalletControl(saved.name)
        waitFor("Example Overview ready")
        if (InstrumentationRegistry.getArguments().getString("expectOpeningMotion") == "false") {
            repeat(8) { assertTrue("Reduced motion should open immediately", hasLivePixels()) }
        } else {
            awaitPixels(false)
            SystemClock.sleep((470f * ValueAnimator.getDurationScale()).toLong())
            capture(activity, "wallet-opening-before-back")
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("input keyevent KEYCODE_BACK"))
                .use { it.readBytes() }
            awaitPixels(true)
            waitFor("Example Overview ready")
            reset()
            tapWalletControl(saved.name)
            waitFor("Example Overview ready")
            awaitPixels(false)
            val screen = activity.resources.displayMetrics
            val skip = automation.executeShellCommand("input tap ${screen.widthPixels / 2} ${screen.heightPixels * 3 / 4}")
            ParcelFileDescriptor.AutoCloseInputStream(skip).use { it.readBytes() }
            awaitPixels(true)
            assertEquals("The skip must not click the wallet beneath the illustration", 0, presses.get())
            reset()
            tapWalletControl(saved.name)
            waitFor("Example Overview ready")
            awaitPixels(false)
            awaitPixels(true)
        }
    }

    @Test
    fun walletPickerAndActiveHeaderUseVerifiedWalletArtwork() = withActivity { activity ->
        val main = WalletArtIdentity(WalletNetwork.Mainnet, "u1" + "q".repeat(160) + "11")
        val testnet = WalletArtIdentity(WalletNetwork.Testnet, "utest1" + "q".repeat(160) + "47")
        val wallets = listOf(
            SavedWallet("2".repeat(20), "Example verified wallet", page.rules, artwork = main),
            SavedWallet("3".repeat(20), "Example testing wallet", page.rules.copy(network = WalletNetwork.Testnet), artwork = testnet),
            SavedWallet("4".repeat(20), "Example setup waiting for its signing devices", page.rules, individualPending = true),
        )
        val selected = AtomicReference<String>()
        show(activity, "wallet artwork picker") {
            Column(Modifier.widthIn(max = 920.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Welcome(wide = true, wallets = wallets, open = selected::set,
                    create = {}, join = {}, restore = {}, help = {}, twoPhones = null)
            }
        }
        waitFor("Your wallets")
        revealBySwiping(activity, "Example verified wallet")
        revealBySwiping(activity, "Example testing wallet")
        automation.waitForIdle(300, 2_000)
        capture(activity, "wallet-artwork-picker")
        press("Example testing wallet")
        assertEquals(wallets[1].id, selected.get())
        revealBySwiping(activity, "Resume wallet setup")

        val opened = wallets.first().copy(name = "Example active wallet")
        val verified = doc("address" to main.address, "network" to main.network.wire, "birthday" to 123L)
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent {
                val active = page.copy(walletName = opened.name, walletGroup = opened.id, address = main.address,
                    wallets = listOf(opened) + wallets.drop(1),
                    setup = SetupState("Wallet ready", wallet = verified))
                ZigsTheme { WalletScreen(active, null, wallet) {} }
            }
        }
        waitFor(opened.name)
        automation.waitForIdle(300, 2_000)
        capture(activity, "wallet-artwork-header")
        tapWalletControl(opened.name)
        waitFor("Your wallets")
        waitFor("Example testing wallet")
        waitUntilHidden("Example setup waiting for its signing devices")
        capture(activity, "wallet-switcher-in-overview")
        press("Close wallet switcher")
        waitUntilHidden("Your wallets")
        waitFor(opened.name)
    }

    @Test
    fun newWalletOpensRecoveryAndVerifiedArtworkBeforeOverview() = withActivity { activity ->
        val address = "u1" + "q".repeat(160) + "11"
        val group = "5".repeat(20)
        val waiting = page.copy(walletGroup = group, walletSigningSeat = 1, setupCompletionPending = true,
            setup = SetupState("Waiting for devices to check the address"))
        val display = mutableStateOf(waiting)
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(display.value, null, wallet) {} } }
        }
        waitFor("Waiting for devices to check the address")
        waitUntilHidden("Meet your new wallet")
        val ready = waiting.copy(address = address,
            setup = SetupState("Wallet ready", wallet = doc("address" to address, "network" to "mainnet", "birthday" to 123L)))
        test.runOnMainSync { display.value = ready }
        waitFor("Backup & recovery")
        reveal("Save recovery file")
        press("Save recovery file")
        reveal("Recovery passphrase")
        press("Back")
        waitFor("Backup & recovery")
        reveal("Optional: check saved files")
        press("Optional: check saved files")
        reveal("Check recovery file")
        press("Check recovery file")
        waitFor("Check recovery file")
        revealBySwiping(activity, "Choose a recovery file")
        press("Back")
        waitFor("Backup & recovery")
        reveal("Continue")
        press("Continue")
        reveal("Continue anyway")
        press("Continue anyway")
        revealBySwiping(activity, "Meet your new wallet")
        reveal("Rare artwork")
        if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
            automation.waitForIdle(300, 2_000)
            capture(activity, "setup-wallet-artwork")
        }
        press("Rare artwork")
        waitFor("Wallet artwork & rarities")
        reveal("Rare · 4%")
        press("Close artwork details")
        reveal("Open wallet")
        test.runOnMainSync { display.value = ready.copy(setupCompletionPending = false) }
        waitUntilHidden("Meet your new wallet")
        reveal("Your assets")
    }

    @Test
    fun overviewExplainsPrivateBalancesAndClosesWhenSolanaChanges() = withActivity { activity ->
        val mode = SolanaSetupMode.PrivateMainnet
        val ready = page.copy(walletGroup = "5".repeat(20), rules = page.rules.copy(network = WalletNetwork.Mainnet),
            balance = doc("spendable" to 123_456_789L), solanaMode = mode,
            privateSolana = SolanaSetupState("Private Solana address ready",
                privateIdentity = PrivateSolanaIdentity("solana-mainnet:" + "ab".repeat(99), "synthetic-fee", mode)))
        val display = mutableStateOf(ready)
        show(activity, "balance privacy") {
            OverviewAssetRows(display.value, overviewAssets(display.value), null, null, null)
        }
        press("What’s private about private ZEC?")
        waitFor("How Ironwood works")
        if (has("Pause")) press("Pause") else waitFor("Motion off")
        reveal("Seal & prove")
        press("Seal & prove")
        reveal("Zcash checks the payment with a proof while the shielded details stay hidden.")
        press("Public view")
        reveal("Anyone can see the transaction and its fee. The shielded payment details stay hidden.")
        if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
            capture(activity, "balance-privacy-ironwood")
        }
        reveal("What wallet members and services can see")
        press("What wallet members and services can see")
        reveal("Wallet members and anyone with the private invite link can read the shared wallet’s payment history. The recipient can read the memo sent to them.")
        press("Close privacy explainer")
        waitUntilHidden("How Ironwood works")
        reveal("What’s private about private SOL?")
        press("What’s private about private SOL?")
        waitFor("Helius Privacy Rings")
        if (has("Pause")) press("Pause") else waitFor("Motion off")
        reveal("Through the ring")
        press("Through the ring")
        reveal("The proof lets Solana check the transfer. The asset and amount are encrypted, while both owner addresses stay public.")
        if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
            capture(activity, "balance-privacy-rings")
        }
        press("Close privacy explainer")
        waitUntilHidden("Helius Privacy Rings")
        reveal("What’s private about private USDC?")
        press("What’s private about private USDC?")
        waitFor("Helius Privacy Rings")
        test.runOnMainSync { display.value = ready.copy(privateSolana = null, solanaMode = SolanaSetupMode.Public) }
        waitUntilHidden("Helius Privacy Rings")
        waitUntilHidden("What’s private about private SOL?")
        waitUntilHidden("What’s private about private USDC?")
    }

    @Test
    fun zcashMakePublicReviewsTheVerifiedWalletAddress() = withActivity { activity ->
        val group = "5".repeat(20)
        val address = "t3" + "1".repeat(33)
        val shown = page.copy(walletGroup = group, walletName = "Example wallet",
            balance = doc("spendable" to 125_000_000L), zcashHistoryCurrent = true,
            publicZec = PublicZecState("Public ZEC address ready", PublicZecIdentity(address, emptyList())),
            publicZecFunds = PublicZecFunds.Ready(PublicZecBalance(25_000_000, 1, false)))
        val move = AtomicReference<Pair<String, String>>()
        show(activity, "make ZEC public") {
            OverviewAssetRows(shown, overviewAssets(shown), moveSolana = null, makeZecPrivate = {},
                makeZecPublic = { amount, to -> move.set(amount to to) })
        }
        press("Make ZEC public")
        reveal("From private")
        reveal("To public")
        reveal("1.25 ZEC")
        reveal("0.25 ZEC")
        reveal("The amount and receiving address are visible on Zcash.")
        reveal("Public wallet address")
        reveal(address)
        assertEquals(null, find("Public wallet address", AccessibilityNodeInfo.ACTION_SET_TEXT))
        setText("Amount in ZEC", "0.01234567")
        if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
            SystemClock.sleep(500)
            capture(activity, "zec-make-public")
        }
        press("Review move")
        assertEquals("0.01234567" to address, move.get())

        val recipient = PaymentRecipient(address, 1_234_567L)
        val review = PaymentReview("synthetic-move", listOf(recipient), recipient.amount, 10_000L,
            "synthetic-digest", "synthetic-transaction", 100L)
        val draft = PaymentDraft(review, "", publicMove = ZecPublicMove(group, recipient))
        val status = mutableStateOf(shown)
        val requested = AtomicBoolean(false)
        show(activity, "review ZEC move") { ZecDraftScreen(status.value, draft) { requested.set(true) } }
        reveal("Example wallet · Private ZEC")
        reveal("Example wallet · Public ZEC")
        reveal("0.01234567 ZEC")
        reveal("Public wallet address")
        reveal(address)
        reveal("0.0001 ZEC")
        reveal("Request approvals")
        press("Request approvals")
        assertTrue(requested.get())
        test.runOnMainSync { status.value = shown.copy(publicZec = null) }
        reveal("This wallet’s public address could not be verified. Reopen the move from Home.")
        waitUntilHidden("Request approvals")

        val confirmed = PaymentState(review, "Confirmed on chain", false)
        val activityRecord = walletActivity(shown.copy(payments = listOf(confirmed))).single()
        assertEquals(ActivityType.ZcashMove, activityRecord.type)
        assertEquals("Make ZEC public", activityRecord.title)
    }

    @Test
    fun solanaMakePrivateMatchesTheBalanceMoveReview() = withActivity { activity ->
        val amount = AtomicReference<String>()
        show(activity) {
            BalanceMoveDialog(BalanceMoveDirection.ToPrivate, "Example wallet", "1", "1.5", false, {}) {
                amount.set(it)
            }
        }
        reveal("From public")
        reveal("To private")
        reveal("1 SOL")
        reveal("1.5 SOL")
        assertFalse(has("Solana recipient address"))
        setText("Amount in SOL", "0.250000001")
        if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
            SystemClock.sleep(500)
            capture(activity, "solana-make-private")
        }
        press("Review move")
        assertEquals("0.250000001", amount.get())
        val review = SolanaWireReview(SolanaPaymentKind.Shield,
            listOf(SolanaReviewField("amount", "0.250000001"), SolanaReviewField("fee", "10000")))
        show(activity) {
            SolanaDraftScreen(page.copy(walletName = "Example wallet"), SolanaDraft("example", "", "", "", review, 0), {}, {})
        }
        reveal("Example wallet · Public SOL")
        reveal("Example wallet · Private SOL")
        reveal("0.250000001 SOL")
        reveal("0.00001 SOL")
        reveal("Request approvals")
    }

    @Test
    fun solanaMakePublicShowsSameWalletAndExactReceivingAddress() = withActivity { activity ->
        val amount = AtomicReference<String>()
        val error = mutableStateOf<String?>(null)
        show(activity) {
            BalanceMoveDialog(BalanceMoveDirection.ToPublic, "Example wallet", "0.25", "1.5", false, {}, error.value) {
                amount.set(it)
            }
        }
        reveal("From private")
        reveal("To public")
        reveal("1.5 SOL")
        reveal("0.25 SOL")
        reveal("The amount and receiving address are visible on Solana.")
        assertFalse(has("Solana recipient address"))
        setText("Amount in SOL", "0.200000001")
        if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") == "true") {
            SystemClock.sleep(500)
            capture(activity, "solana-make-public")
        }
        press("Review move")
        assertEquals("0.200000001", amount.get())
        test.runOnMainSync { error.value = "The private balance could not be refreshed." }
        reveal("The private balance could not be refreshed.")
        revealSwapTerm("0.200000001")
        val recipient = "1".repeat(32)
        val review = doc("recipient" to recipient, "amount" to "200000001", "asset" to "SOL",
            "public" to true, "treeFee" to "5000")
        val draft = PrivateSolanaPreparedDraft("", review.toString(), 5_000, 900_000,
            walletMove = PrivateSolanaWalletMove("example", recipient, "200000001"))
        show(activity, "public move review") {
            PrivateSolanaDraftReview(page.copy(walletName = "Example wallet", solanaMode = SolanaSetupMode.PrivateMainnet),
                draft, {}, {})
        }
        reveal("Make SOL public")
        reveal("Example wallet · Private SOL")
        reveal("Example wallet · Public SOL")
        reveal("0.200000001 SOL")
        reveal("Public wallet address")
        reveal(recipient)
        reveal("0.000005 SOL")
        reveal("Request approvals")
    }

    @Test
    fun privateSolanaReportedReceiptKeepsAmountsHiddenUntilVerified() = withActivity { activity ->
        val mode = SolanaSetupMode.PrivateMainnet
        val pending = PrivateSolanaExecutionReceipt("synthetic-remote", "synthetic-reported-id", mode,
            "", "", 1_800_000_000_000, PrivateSolanaSettlement.Unverified, null)
        val observed = mutableStateOf(pending)
        val destination = "solana-mainnet:02" + "a".repeat(196)
        show(activity) {
            PrivateSolanaExecutionDetail(observed.value, page, modal = SolanaReviewModal({}, false), check = {
                observed.value = pending.copy(status = PrivateSolanaSettlement.Confirmed, slot = 44,
                    amount = "0.200000001 SOL", recipient = destination)
            })
        }
        reveal("Outcome unverified")
        reveal("Amount and recipient appear after verification.")
        assertFalse(has("0.200000001 SOL"))
        reveal("Check transaction")
        press("Check transaction")
        reveal("Finalized on Solana")
        reveal("0.200000001 SOL")
        reveal("44")
        assertEquals("", walletActivity(page.copy(privateSolanaReceipts = listOf(pending))).first { it.id == pending.id }.amount)
    }

    @Test
    fun localProvingRequiresACheckAndConfirmation() = withActivity { activity ->
        val state = mutableStateOf(PrivateSolanaProvingState(enabled = false))
        show(activity) {
            PrivateSolanaProvingPanel(state.value, busy = false,
                check = { state.value = state.value.copy(checkedMillis = 250) },
                enable = { state.value = state.value.copy(enabled = true) })
        }
        waitFor("Local proving")
        assertFalse(has("Turn on local proving"))
        press("Check this device")
        press("Turn on local proving")
        waitFor("Turn on local proving?")
        press("Cancel")
        assertFalse(has("On for this wallet"))
        press("Turn on local proving")
        press("Turn on")
        waitFor("On for this wallet")
        waitUntilHidden("Turn on local proving")
    }

    @Test
    fun privateSolanaSendReviewsProposalCostsAndReturnsToChecking() = withActivity { activity ->
        val mode = SolanaSetupMode.PrivateMainnet
        val address = "solana-mainnet:02" + "31a9c34826".repeat(19) + "f074ac"
        val ready = page.copy(solanaMode = mode, publicSolana = null,
            privateSolana = SolanaSetupState("Private Solana address ready",
                privateIdentity = PrivateSolanaIdentity("synthetic-wallet", "synthetic-fee", mode)),
            privateSolanaProving = PrivateSolanaProvingState(enabled = true))
        val shown = mutableStateOf(ready)
        val entered = mutableStateOf(PrivateSolanaPaymentInput("", ""))
        val draft = mutableStateOf<PrivateSolanaPreparedDraft?>(null)
        show(activity) {
            val current = draft.value
            if (current == null) {
                PrivateSolanaSend(shown.value, mode, entered.value, { entered.value = it }, prepare = {
                    draft.value = PrivateSolanaPreparedDraft("{}", doc("public" to false, "asset" to entered.value.asset,
                        "recipient" to entered.value.recipient, "amount" to "200000000", "treeFee" to "1200").toString(),
                        5_000, 900_000)
                }, check = {}, settings = {}, approvals = {})
            } else {
                PrivateSolanaDraftReview(shown.value, current, back = { draft.value = null }, confirm = {
                    shown.value = ready.copy(privateSolanaRequest = PrivateSolanaRequestStatus.Checking)
                    draft.value = null
                })
            }
        }
        setText("Solana recipient address", address)
        setText("Amount in SOL", "0.2")
        press("Review payment")
        waitFor("Review private payment")
        reveal("0.2 SOL")
        reveal("0.000005 SOL")
        reveal("Up to 0.0009 SOL")
        reveal("Request approvals")
        press("Request approvals")
        reveal("Check proposal")
        assertFalse(has("Review payment"))
    }

    @Test
    fun swapEstimatesKeepAmountsAndMinimumsExact() = withActivity { activity ->
        showWithScroll(activity) { scroll ->
            SwapScreen(WalletNetwork.Mainnet, scrollToTop = { scroll.scrollTo(0) }) { ask ->
                if (ask.from == SwapAsset.Zec) SwapEstimate(ask, "1212500000", "1206437500", null, 30)
                else SwapEstimate(ask, "32500000", "32337500", null, 55)
            }
        }
        setText("Amount in SOL", "0.5")
        reveal("0.325 ZEC")
        reveal("Review estimate")
        capture(activity, "swap-composer")
        press("Review estimate")
        waitFor("Review estimate")
        reveal("0.5 SOL")
        reveal("0.323375 ZEC")
        reveal("1 SOL ≈ 0.65 ZEC")
        capture(activity, "swap-review")
        reveal("Refresh estimate by")
        reveal("Back to swap")
        press("Back to swap")
        reveal("Reverse pair")
        press("Reverse pair")
        reveal("1.2125 SOL")
        waitUntilHidden("0.325 ZEC")
    }

    @Test
    fun liveSwapWaitsForConsentAndShowsTheExactDeposit() = withActivity { activity ->
        val setup = mutableStateOf(page.copy(walletName = "Synthetic swap wallet", address = "synthetic-payout",
            swapAvailability = SwapAvailability(true, false),
            publicSolana = SolanaSetupState("Public Solana address ready",
                identity = PublicSolanaIdentity("synthetic-key", "synthetic-refund", "synthetic-usdc", "synthetic-fee"))))
        val request = AtomicReference<LiveSwapRequest?>(null)
        val funding = AtomicReference<String?>(null)
        showWithScroll(activity) { scroll ->
            SwapScreen(WalletNetwork.Mainnet, scrollToTop = { scroll.scrollTo(0) },
                live = LiveSwapActions(setup.value, open = { ask ->
                    request.set(ask)
                    val now = java.time.Instant.now()
                    val quote = LiveSwapQuote(ask, "synthetic-deposit", "36250000", "36068750",
                        now.plusSeconds(18_000), now, "{}")
                    setup.value = setup.value.copy(openedSwap = quote.deposit,
                        liveSwaps = listOf(LiveSwapRecord(quote, LiveSwapProgress(LiveSwapStatus.Pending))))
                }, show = { setup.value = setup.value.copy(openedSwap = it) }, refresh = {},
                    fundSol = { funding.set(it) })) { ask ->
                SwapEstimate(ask, "32500000", "32337500", null, 55)
            }
        }
        setText("Amount in SOL", "0.5")
        reveal("Review swap")
        press("Review swap")
        revealSwapTerm("synthetic-refund")
        revealSwapTerm("Continue to live quote")
        press("Continue to live quote")
        waitFor("Share swap details?")
        assertEquals(null, request.get())
        press("Cancel")
        waitUntilHidden("Share swap details?")
        assertEquals(null, request.get())
        revealSwapTerm("Continue to live quote")
        press("Continue to live quote")
        waitFor("Share swap details?")
        automation.waitForIdle(250, 2_000)
        capture(activity, "live-swap-consent")
        press("Get live quote")
        waitFor("Live swap")
        revealSwapTerm("0.3606875 ZEC")
        revealSwapTerm("synthetic-deposit")
        automation.waitForIdle(250, 2_000)
        capture(activity, "live-swap")
        assertEquals("synthetic-refund", request.get()?.addresses?.refund)
        revealSwapTerm("Review SOL deposit")
        press("Review SOL deposit")
        assertEquals("synthetic-deposit", funding.get())
        automation.waitForIdle(250, 2_000)
        val saved = setup.value.liveSwaps.single()
        val reported = saved.copy(progress = LiveSwapProgress(LiveSwapStatus.PayoutReported,
            listOf("synthetic-sol-tx"), listOf("synthetic-zec-tx")))
        activity.runOnUiThread { setup.value = setup.value.copy(liveSwaps = listOf(reported)) }
        revealSwapTerm("Checking for the confirmed ZEC payout to this wallet.")
        val settled = reported.copy(solPayout = VerifiedSolSwapPayout("synthetic-sol-tx",
            listOf(ZcashSwapCredit("synthetic-zec-tx", 100, 36_250_000))))
        activity.runOnUiThread { setup.value = setup.value.copy(liveSwaps = listOf(settled)) }
        revealSwapTerm("Confirmed Zcash transaction · block 100")
        revealSwapTerm("Back to swap")
        press("Back to swap")
        revealSwapTerm("Swap history")
    }

    @Test
    fun uncertainZecSubmissionOffersAStatusCheckAndTheSameTransactionRetry() = withActivity { activity ->
        val review = PaymentReview("synthetic-zec-retry", listOf(PaymentRecipient(zecAddress, 75_000)),
            75_000, 10_000, "synthetic-hash", "0a".repeat(32), 4_501_000)
        val payment = PaymentState(review, "Submission unverified · checking the chain", pending = true,
            canCheckSubmission = true, canResend = true)
        val state = mutableStateOf(payment)
        val actions = mutableListOf<String>()
        showWithScroll(activity) {
            ReviewPayment(state.value, page, approve = { actions += "approve" }, submit = { _, _ -> actions += "submit" },
                cancel = {}, buildProof = {}, discussion = null, dismiss = {},
                checkSubmission = { actions += "check" }, resendSubmission = { actions += "resend" })
        }
        waitFor("Submission unverified · checking the chain")
        waitFor("Check payment status")
        waitFor("Resend same transaction")
        assertFalse(has("Build proof"))
        assertFalse(has("Send to network"))
        capture(activity, "zec-submission-recovery")
        press("Check payment status")
        press("Resend same transaction")
        assertEquals(listOf("check", "resend"), actions)
        activity.runOnUiThread {
            state.value = payment.copy(status = "Submitted · awaiting confirmation", canResend = false)
        }
        waitUntilHidden("Resend same transaction")
        waitFor("Check payment status")
        activity.runOnUiThread {
            state.value = payment.copy(status = "Confirmed on chain", pending = false,
                canCheckSubmission = false, canResend = false)
        }
        waitUntilHidden("Check payment status")
        waitFor("Confirmed on chain")
    }

    @Test
    fun zecSwapApprovalShowsVerifiedPayoutBeforeAllowingApproval() = withActivity { activity ->
        val cutoff = java.time.Instant.parse("2030-01-01T12:00:00Z")
        val marker = ZecSwapMarker.Tagged(cutoff, "basic")
        val review = PaymentReview("swap-deposit", listOf(PaymentRecipient("synthetic-deposit", 100_000)),
            100_000, 10_000, "synthetic-hash", "synthetic-transaction", 950, marker)
        val payment = PaymentState(review, "Needs your approval", true, canApprove = true)
        val terms = ZecSwapTerms("synthetic-deposit", 100_000, "synthetic-sol-payout", "synthetic-zec-refund",
            "133000000", "131670000", 50, marker)
        val shown = mutableStateOf<ZecSwapTerms?>(null)
        val approved = AtomicReference<String?>(null)
        showWithScroll(activity) {
            ReviewPayment(payment, page, approve = { approved.set(it.id) },
                submit = { _, _ -> }, cancel = {}, buildProof = {}, swapTerms = shown.value, checkSwap = { shown.value = terms }, discussion = {},
                dismiss = {})
        }
        revealSwapTerm("Check swap quote")
        assertEquals(null, find("Approve deposit", AccessibilityNodeInfo.ACTION_CLICK))
        press("Check swap quote")
        revealSignerTerm(activity, "0.13167 SOL")
        revealSignerTerm(activity, "synthetic-sol-payout")
        revealSignerTerm(activity, "synthetic-zec-refund")
        press("Approve deposit")
        assertEquals(review.id, approved.get())
    }

    @Test
    fun privateSolSwapShowsFundingAvailabilityAndApprovalTerms() = withActivity { activity ->
        val now = java.time.Instant.now()
        val refund = "7".repeat(32)
        val deposit = "8".repeat(32)
        val recipient = "9".repeat(32)
        val route = LiveSwapRoute.PrivateSolToUsdc
        val ask = LiveSwapRequest(SwapQuoteRequest(SwapAsset.Sol, SwapAsset.Usdc, "200000000", 50),
            LiveSwapAddresses(route, recipient, refund, "This device’s SOL refund address"))
        val quote = LiveSwapQuote(ask, deposit, "133000000", "131670000", now.plusSeconds(18_000), now, "{}")
        val record = LiveSwapRecord(quote, LiveSwapProgress(LiveSwapStatus.Pending))
        val mark = PrivateSolSwapMark.from(quote)
        val terms = PrivateSolSwapTerms(mark, ask.estimate.amount, recipient, refund, quote.output, quote.minimum, 50)
        val identity = PrivateSolanaIdentity("synthetic-private-address", refund, SolanaSetupMode.PrivateMainnet)
        val state = mutableStateOf(page.copy(publicSolana = null, solanaMode = identity.mode,
            privateSolana = SolanaSetupState("Private Solana address ready", privateIdentity = identity),
            swapAvailability = SwapAvailability(true, false)))
        val selected = AtomicReference<String?>(null)
        val receiptScroll = AtomicReference<ScrollState>()
        showWithScroll(activity) { scroll ->
            receiptScroll.set(scroll)
            LiveSwapReceipt(record, LiveSwapActions(state.value, {}, {}, {}, fundPrivateSol = { selected.set(it) }))
        }
        scrollToEnd(receiptScroll)
        waitFor("This server has private SOL to USDC deposits disabled.")
        assertEquals(null, find("Review SOL deposit", AccessibilityNodeInfo.ACTION_CLICK))
        test.runOnMainSync { state.value = state.value.copy(swapAvailability = SwapAvailability(true, true)) }
        scrollToEnd(receiptScroll)
        waitFor("Turn on local proving in Private Solana settings to fund this deposit.")
        test.runOnMainSync { state.value = state.value.copy(privateSolanaProving = PrivateSolanaProvingState(true)) }
        scrollToEnd(receiptScroll)
        press("Review SOL deposit")
        assertEquals(deposit, selected.get())
        val approved = AtomicBoolean(false)
        val checked = PrivateSolanaReview("synthetic-private-swap", 1, deposit, "0.2 SOL", "0.000005 SOL",
            mark.approvalCutoff.epochSecond, true, "digest", "commitment", "body", "proposal-signature", true, swap = terms)
        val reviewScroll = AtomicReference<ScrollState>()
        showWithScroll(activity, "private-sol-swap-review") { scroll ->
            reviewScroll.set(scroll)
            PrivateSolanaApproval(state.value, checked, close = {}) { approved.set(true) }
        }
        revealSwapTerm("131.67 USDC")
        revealSwapTerm("Public USDC recipient")
        revealSwapTerm("Proposing device’s SOL refund address")
        scrollToEnd(reviewScroll)
        press("Approve payment")
        assertTrue(approved.get())
    }

    private fun scrollToEnd(reference: AtomicReference<ScrollState>) {
        runBlocking(Dispatchers.Main) {
            withTimeout(6_000) {
                while (reference.get()?.maxValue?.let { it != Int.MAX_VALUE } != true) delay(40)
            }
            delay(100)
            val scroll = checkNotNull(reference.get())
            scroll.scrollTo(scroll.maxValue)
        }
        automation.waitForIdle(200, 2_000)
    }

    @Test
    fun zecSwapReceiptDistinguishesProviderReportFromFinalizedPayout() = withActivity { activity ->
        val route = LiveSwapRoute.ZecToSol
        val request = LiveSwapRequest(SwapQuoteRequest(route.from, route.to, "100000", 50),
            LiveSwapAddresses(route, "synthetic-sol-payout", "synthetic-zec-refund", "Public Zcash refund"))
        val now = java.time.Instant.now()
        val quote = LiveSwapQuote(request, "synthetic-deposit", "133000000", "131670000",
            now.plusSeconds(18_000), now, "{}")
        val record = mutableStateOf(LiveSwapRecord(quote, LiveSwapProgress(LiveSwapStatus.PayoutReported)))
        val allowCheck = java.util.concurrent.atomic.AtomicBoolean(false)
        showWithScroll(activity) { scroll ->
            androidx.compose.runtime.LaunchedEffect(record.value.zecPayout) {
                if (record.value.zecPayout != null) scroll.scrollTo(0)
            }
            LiveSwapReceipt(record.value, LiveSwapActions(page, open = {}, show = {}, refresh = {
                if (allowCheck.get()) record.value = record.value.copy(
                    zecPayout = VerifiedZecSwapPayout("synthetic-deposit-transaction",
                        listOf(SolanaSwapCredit("synthetic-sol-transaction", 925, 132_000_000))))
            }))
        }
        waitFor("NEAR Intents reports the payout was sent")
        revealSwapTerm("Check status")
        allowCheck.set(true)
        press("Check status")
        waitFor("Payout finalized in this wallet")
        assertNotNull(record.value.zecPayout)
        revealSwapTerm("0.132 SOL")
    }

    @Test
    fun pairedSolanaOpensNativeDepositReviewAndReceipt() = withActivity { activity ->
        val identity = PrivateSolanaIdentity("synthetic-private-destination", "synthetic-fee-address",
            SolanaSetupMode.PrivateMainnet)
        val display = mutableStateOf(page.copy(rules = FileWalletSetup.rules, publicSolana = null,
            fileSetup = FileSetupProgress(1, 5, 5, 0, true), pairedZcash = true, walletSigningSeat = 1,
            privateSolana = SolanaSetupState("Private Solana connected", privateIdentity = identity),
            privateSolanaPrograms = SolanaProgramStatus.Verified,
            privateSolanaFunds = PrivateSolanaFunds.Ready(PrivateSolanaBalance(38, "1.5", "3.75", "0"))))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(display.value, null, wallet) {} } }
        }
        press("Menu")
        press("Security")
        press("Private Solana")
        revealBySwiping(activity, "Add SOL")
        press("Add SOL")
        waitFor("Amount in SOL", AccessibilityNodeInfo.ACTION_SET_TEXT)
        val draft = SolanaDepositDraft("synthetic-draft", identity, 500_000_000, 5_000, 0,
            SolanaBlockhash("synthetic-blockhash", 40), "synthetic-message")
        test.runOnMainSync { display.value = display.value.copy(solanaDepositDraft = draft) }
        waitFor("Review SOL deposit")
        revealBySwiping(activity, "0.500005 SOL")
        val receipt = SolanaDepositReceipt("synthetic-deposit-signature", identity, draft.amount, draft.fee,
            SolanaDepositStatus.Unverified, 1)
        test.runOnMainSync {
            display.value = display.value.copy(solanaDepositDraft = null,
                solanaDepositResult = receipt.txId, privateSolanaDeposits = listOf(receipt))
        }
        waitFor("Submission unverified")
        revealBySwiping(activity, "Retry same deposit")
        waitFor("Retry same deposit", AccessibilityNodeInfo.ACTION_CLICK)
        capture(activity, "paired-solana-deposit-receipt")
    }

    @Test
    fun privateSolanaDepositReviewsExactTermsAndDistinguishesIndexedFunds() = withActivity { activity ->
        val identity = PrivateSolanaIdentity("synthetic-private-destination", "synthetic-fee-source",
            SolanaSetupMode.PrivateMainnet)
        val draft = SolanaDepositDraft("synthetic-draft", identity, 500_000_000, 5_000, 0,
            SolanaBlockhash("synthetic-blockhash", 50), "synthetic-message")
        val submitted = AtomicReference<SolanaDepositDraft>()
        show(activity) {
            var input by remember { mutableStateOf("") }
            var displayed by remember { mutableStateOf(page) }
            PrivateSolanaDepositScreen(displayed, identity, input, { input = it },
                { displayed = page.copy(solanaDepositDraft = draft) }, submitted::set)
        }
        waitFor("Solana Mainnet")
        setText("Amount in SOL", "0.5")
        press("Review deposit")
        waitFor("Review SOL deposit")
        waitFor("0.5 SOL")
        waitFor("0.000005 SOL")
        waitFor("0.500005 SOL")
        waitFor(identity.address)
        reveal("Add SOL")
        press("Add SOL")
        assertEquals(draft, submitted.get())
        val receipt = SolanaDepositReceipt("synthetic-deposit-signature", identity, draft.amount, draft.fee,
            SolanaDepositStatus.Unverified, 1)
        val displayed = mutableStateOf(receipt)
        show(activity, screen = "deposit receipt") { PrivateSolanaDepositDetail(displayed.value, false, {}, {}) }
        waitFor("Submission unverified")
        waitFor("Retry same deposit")
        test.runOnMainSync { displayed.value = receipt.copy(status = SolanaDepositStatus.Confirmed, slot = 38) }
        waitFor("Finalized · waiting for balance sync")
        waitUntilHidden("Retry same deposit")
        test.runOnMainSync { displayed.value = receipt.copy(status = SolanaDepositStatus.Indexed, slot = 38) }
        waitFor("Added to shielded balance")
        waitUntilHidden("Check deposit")
        val row = walletActivity(page.copy(privateSolanaDeposits = listOf(displayed.value))).single()
        assertEquals(ActivityType.SolanaDeposit, row.type)
        assertEquals("0.5 SOL", row.amount)
    }

    @Test
    fun receivingKeepsPublicAndPrivateZecSeparate() = withActivity { activity ->
        val shown = "t3Vz22vK5z2LcKEdg16Yv4FFneEL1zg9ojd"
        val public = page.copy(address = requestMainAddress, publicZec = PublicZecState("Public ZEC address ready", PublicZecIdentity(shown, emptyList())),
            publicZecFunds = PublicZecFunds.Ready(PublicZecBalance(25_000, 2, false)))
        val displayed = mutableStateOf(public)
        show(activity) {
            var selection by remember { mutableStateOf(ReceiveSelection()) }
            WalletReceive(displayed.value, selection, { selection = it }, {}, {})
        }
        waitFor(requestMainAddress)
        press("Public")
        waitFor(shown)
        waitFor("0.00025 ZEC")
        waitUntilHidden(requestMainAddress)
        capture(activity, "public-zec")
        press("Private")
        waitFor(requestMainAddress)
        waitUntilHidden(shown)
        press("Public")
        waitFor(shown)
        test.runOnMainSync {
            displayed.value = page.copy(publicZec = PublicZecState("A device published a different public ZEC key."))
        }
        waitFor("A device published a different public ZEC key.")
        waitUntilHidden(requestMainAddress)
        waitUntilHidden(shown)
        assertFalse(has("Show QR code"))
    }

    @Test
    fun approvalsShowReadStateThenGroupPaymentsByNextStep() = withActivity { activity ->
        val source = activityPage()
        val template = source.solanaPayments.single()
        val review = PaymentReview("synthetic-approval", listOf(PaymentRecipient(requestMainAddress, 250_000, "")),
            250_000, 10_000, "synthetic-sighash", "0".repeat(64), 5_000_000L)
        val payment = PaymentState(review, "Needs your approval", pending = true, canApprove = true,
            walletNote = "Example transfer")
        val publicReview = PublicZecReview("synthetic-source", "synthetic-destination", "synthetic-digest",
            "synthetic-txid", 1, 150_000, 125_000, 10_000, 5_000_000L, PublicZecKind.Send)
        val ready = PublicZecPaymentState(publicReview, PublicZecPaymentStatus.Ready, 2,
            canApprove = false, canSend = true, canRetry = false)
        val waiting = template.copy(status = "Signing", canCheck = false, canReview = true, txId = null, slot = null)
        val current = source.copy(payments = listOf(payment), publicZecSend = ready,
            solanaPayments = listOf(waiting, template.copy(id = "synthetic-settled-record")))
        val displayed = mutableStateOf(source.copy(zcashHistoryCurrent = false, solanaHistoryRead = false,
            received = emptyList(), solanaPayments = emptyList()))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(displayed.value, null, wallet) {} } }
        }
        tapWalletControl("Approvals")
        waitFor("Checking Zcash approvals…")
        waitFor("Reading public Solana approvals…")
        assertFalse(has("No payments waiting for approval"))
        test.runOnMainSync {
            displayed.value = current
        }
        waitFor("Needs your approval")
        waitFor("Example transfer")
        capture(activity, "approvals-inbox")
        revealBySwiping(activity, "Ready to prove or send")
        revealBySwiping(activity, "Waiting for the other devices or the network")
        revealBySwiping(activity, "Send USDC")
        press("Send USDC")
        waitFor("Close Solana payment")
        waitFor("Signing")
        assertFalse(has("Approve payment"))
        press("Close Solana payment")
        waitUntilHidden("Close Solana payment")
        test.runOnMainSync {
            displayed.value = current.copy(solanaPayments = listOf(waiting.copy(status = "Submission unverified",
                canReview = false, canCheck = true, txId = "synthetic-unverified"), current.solanaPayments.last()))
        }
        tapWalletControl("Home")
        tapWalletControl("Approvals, 1 waiting for you")
        revealBySwiping(activity, "Needs attention")
        revealBySwiping(activity, "Send USDC")
        press("Send USDC")
        waitFor("Close Solana payment")
        waitFor("Submission unverified")
        assertEquals(1, displayed.value.approvalInbox().getValue(ApprovalGroup.Attention).size)
    }

    @Test
    fun publicZecMoveUsesTheSharedApprovalsScreen() = withActivity { activity ->
        val source = "synthetic-public-zec-address"
        val review = PublicZecReview(source, zecAddress, "synthetic-digest", "synthetic-txid",
            2, 125_000, 110_000, 15_000, 100)
        val shown = page.copy(
            publicZec = PublicZecState("Ready", PublicZecIdentity(source, emptyList())),
            zecMove = PublicZecPaymentState(review, PublicZecPaymentStatus.Approvals, 1, canApprove = true, canSend = false, canRetry = false),
        )
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(shown, null, wallet) {} } }
        }
        press("Approvals, 1 waiting for you")
        press("Make ZEC private")
        waitFor("Network fee")
        waitFor("0.00015 ZEC")
        waitFor("0.0011 ZEC")
        capture(activity, "zec-move")
        reveal("Approve move")
        assertFalse(has("Prove and send move"))
        press("Back")
        waitFor("Approvals")
        waitFor("Make ZEC private")
    }

    @Test
    fun publicZecSendOpensFromSendAndApprovals() = withActivity { activity ->
        val source = "synthetic-public-zec-address"
        val recipient = "synthetic-zec-recipient"
        val review = PublicZecReview(source, recipient, "synthetic-digest", "synthetic-public-zec-txid",
            1, 100_000, 35_000, 10_000, 100, PublicZecKind.Send, 55_000, "", false)
        val displayed = mutableStateOf(page.copy(zcashHistoryCurrent = true,
            publicZec = PublicZecState("Ready", PublicZecIdentity(source, emptyList())),
            publicZecFunds = PublicZecFunds.Ready(PublicZecBalance(125_000, 2, false))))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(displayed.value, null, wallet) {} } }
        }
        pressPayments(activity)
        press("Public")
        waitFor("Send public ZEC")
        waitFor("0.00125 ZEC")
        reveal("Recipient address")
        capture(activity, "zec-send")
        test.runOnMainSync {
            displayed.value = displayed.value.copy(publicZecSend = PublicZecPaymentState(
                review, PublicZecPaymentStatus.Ready, 2, canApprove = false, canSend = true, canRetry = false))
        }
        press("Approvals")
        press("Public ZEC payment")
        waitFor("Recipient receives")
        waitFor("0.00035 ZEC")
        reveal("Change to public balance")
        reveal(recipient)
        reveal("Send payment")
    }

    @Test
    fun activityFiltersAndOpensTheReceipt() = withActivity { activity ->
        lateinit var wallet: WalletViewModel
        test.runOnMainSync {
            wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(activityPage(), null, wallet, activity::exportActivityCsv) {} } }
        }
        press("Activity")
        waitFor("Export CSV")
        press("About")
        waitFor("About this history")
        press("Hide details")
        waitUntilHidden("About this history")
        automation.waitForIdle(300, 2_000)
        capture(activity, "activity")
        selectWalletOption(activity, "Solana")
        waitFor("1 Solana record")
        waitFor("Send USDC")
        waitUntilHidden("Received ZEC")
        press("Export CSV")
        waitFor("Save", action = AccessibilityNodeInfo.ACTION_CLICK)
        automation.waitForIdle(300, 2_000)
        capture(activity, "activity-picker")
        press("Save")
        try {
            waitFor("Activity exported")
        } catch (error: AssertionError) {
            capture(activity, "activity-export-error")
            assertEquals("Document export phase", ActivityExportPhase.Saved, wallet.activityCsvExport.state.value.phase)
            throw error
        }
        automation.waitForIdle(300, 2_000)
        SystemClock.sleep(300)
        capture(activity, "activity-exported")
        press("Dismiss")
        reveal("Send USDC")
        press("Send USDC")
        waitFor("Confirmed on chain")
        revealSignerTerm(activity, "Copy transaction ID")
        waitFor("synthetic-public-transaction-id")
        press("Close Solana payment")
        waitFor("Send USDC")
        waitUntilHidden("Received ZEC")
        selectWalletOption(activity, "Zcash")
        waitFor("1 Zcash record")
        waitFor("Received ZEC")
        waitUntilHidden("Send USDC")
        press("Received ZEC")
        waitFor("Awaiting confirmation")
        waitFor("synthetic-zcash-transaction-id")
    }

    @Test
    fun emptyPrivateSolanaHistoryWaitsUntilTheFirstRead() = withActivity { activity ->
        val mode = SolanaSetupMode.PrivateMainnet
        val identity = PrivateSolanaIdentity("synthetic-private-destination", "synthetic-fee", mode)
        val displayed = mutableStateOf(activityPage().copy(received = emptyList(), solanaPayments = emptyList(),
            publicSolana = null, privateSolana = SolanaSetupState("Private Solana address ready", privateIdentity = identity),
            privateSolanaHistoryRead = false))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(displayed.value, null, wallet) {} } }
        }
        press("Activity")
        waitFor("Reading private Solana activity…")
        waitUntilHidden("No payments yet")
        test.runOnMainSync { displayed.value = displayed.value.copy(connectionError = "Synthetic connection error") }
        waitFor("Private Solana history may be incomplete.")
        revealOnHome(activity, "Try again")
        capture(activity, "activity-private-history")
        test.runOnMainSync {
            displayed.value = displayed.value.copy(connectionError = null, privateSolanaHistoryRead = true)
        }
        revealOnHome(activity, "No payments yet")
        waitUntilHidden("Reading private Solana activity…")
    }

    @Test
    fun incomingPreviewTransitionsInPlaceWhenThePaymentReachesABlock() = withActivity { activity ->
        val source = activityPage()
        val mined = source.received.single()
        val waiting = PendingZcashReceipt(mined.txid, mined.amount)
        val displayed = mutableStateOf(source.copy(received = emptyList(),
            balance = doc("spendable" to 0L, "pending" to 0L),
            zcashMempool = ZcashMempoolPreview(listOf(waiting), nowMillis())))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(displayed.value, null, wallet) {} } }
        }
        val preview = "Not in a block yet: ${formatZec(mined.amount)}"
        revealOnHome(activity, preview)
        capture(activity, "incoming-preview-home")
        press("Activity")
        revealOnHome(activity, "Receiving ZEC")
        press("Receiving ZEC")
        waitFor("Not in a block yet")
        waitFor("Preview amount")
        waitUntilHidden("Block")
        capture(activity, "incoming-preview-detail")
        test.runOnMainSync { displayed.value = displayed.value.copy(received = listOf(mined)) }
        waitFor("Received ZEC")
        waitFor("Block")
        waitUntilHidden("Preview amount")
        press("Back")
        revealOnHome(activity, "Received ZEC")
        waitUntilHidden("Receiving ZEC")
    }

    @Test
    fun expiredPrivateSolanaProposalOpensFromActivityWithoutApproval() = withActivity { activity ->
        val source = activityPage().copy(received = emptyList(), solanaPayments = emptyList(), publicSolana = null,
            privateSolanaHistoryRead = true, privateSolanaPayments = listOf(PrivateSolanaPaymentRow(
                "synthetic-expired-proposal", "Private payment", PrivateSolanaApprovalState.Expired,
                createdAt = 1_790_000_000_000, proposer = 2, expiry = 1_790_003_600)))
        val displayed = mutableStateOf(source)
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(displayed.value, null, wallet) {} } }
        }
        press("Approvals")
        waitFor("No payments waiting for approval")
        waitUntilHidden("Private payment")
        press("Activity")
        selectWalletOption(activity, "Solana")
        revealOnHome(activity, "Private payment")
        press("Private payment")
        reveal("Approval window ended")
        reveal("Approval deadline")
        assertFalse(has("Approve payment"))
        assertFalse(has("Check transaction"))
        automation.waitForIdle(300, 2_000)
        SystemClock.sleep(300)
        capture(activity, "private-solana-closed-record")
        press("Close Solana payment")
        waitUntilHidden("Close Solana payment")
        test.runOnMainSync {
            displayed.value = source.copy(privateSolanaPayments = source.privateSolanaPayments.map { it.copy(canCheckSettlement = true) })
        }
        revealOnHome(activity, "Private payment")
        press("Private payment")
        reveal("Amount and recipient appear after the transaction receipt is verified.")
        reveal("Check transaction")
        assertFalse(has("Approve payment"))
        automation.waitForIdle(300, 2_000)
        capture(activity, "private-solana-closed-recovery")
        press("Close Solana payment")
        waitUntilHidden("Close Solana payment")
        revealOnHome(activity, "Private payment")
    }

    @Test
    fun privateSolanaHistoryPagesToEarlierPayments() = withActivity { activity ->
        val payments = (1..14).map { index ->
            PrivateSolanaPaymentRow("synthetic-proposal-$index", "Example payment $index", PrivateSolanaApprovalState.Expired,
                createdAt = 1_790_000_000_000 + index * 1000L)
        }
        val source = activityPage().copy(privateSolanaHistoryRead = true, privateSolanaPayments = payments)
        val opened = mutableStateOf<WalletActivityRecord?>(null)
        show(activity) {
            PrivateSolanaPaymentHistory(source) { opened.value = it }
            opened.value?.let { StatusText("Opened ${it.title}") }
        }
        waitFor("Payments 1–12 of 14 · Page 1 of 2")
        waitFor("Example payment 14")
        press("Older payments")
        waitFor("Payments 13–14 of 14 · Page 2 of 2")
        waitUntilHidden("Example payment 14")
        capture(activity, "private-solana-payment-history")
        reveal("Example payment 1")
        press("Example payment 1")
        reveal("Opened Example payment 1")
        assertEquals("synthetic-proposal-1", opened.value?.id)
    }

    @Test
    fun cardsShowsTheSameSetupStepsAndKeepsDisabledAccountsClosed() = withActivity { activity ->
        val source = activityPage()
        val displayed = mutableStateOf(source.copy(cards = CardsPage(CardsAvailability.Disabled)))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(displayed.value, null, wallet) {} } }
        }
        if (activity.resources.configuration.screenWidthDp < 720) press("More")
        selectWalletOption(activity, "Cards")
        waitFor("Cards are not available yet")
        waitUntilHidden("Sign in to Cards")
        test.runOnMainSync { displayed.value = source.copy(cards = CardsPage(CardsAvailability.Enabled)) }
        waitFor("Protect your card wallet")
        test.runOnMainSync { displayed.value = displayed.value.copy(protection = DeviceProtection.Unlocked) }
        waitFor("Sign in to Cards", AccessibilityNodeInfo.ACTION_CLICK)
        press("Restore card wallet")
        revealOnHome(activity, "Choose encrypted backup")
        waitFor("Backup passphrase", AccessibilityNodeInfo.ACTION_SET_TEXT)
        capture(activity, "cards-restore")
        val account = CardsAccount(null, issuerConnected = false, order = null)
        test.runOnMainSync { displayed.value = displayed.value.copy(cards = CardsPage(CardsAvailability.Enabled, account)) }
        waitFor("Back up your card wallet")
        revealOnHome(activity, "Save encrypted backup")
        val saveLabel = waitFor("Save encrypted backup")
        assertFalse(generateSequence(saveLabel) { it.parent }.any { it.isClickable && it.isEnabled })
        test.runOnMainSync { displayed.value = displayed.value.copy(cards = displayed.value.cards.copy(backupVerified = true)) }
        waitFor("Link Solana card account", AccessibilityNodeInfo.ACTION_CLICK)
        val connected = account.copy(payer = "SyntheticCardAccount", issuerConnected = true,
            order = CardsOrderSummary(5_000, CardOrderState.Uncertain, "synthetic-card-order"))
        test.runOnMainSync { displayed.value = displayed.value.copy(cards = displayed.value.cards.copy(
            account = connected.copy(issuerConnected = false))) }
        waitFor("Connect to Laso", AccessibilityNodeInfo.ACTION_CLICK)
        test.runOnMainSync { displayed.value = displayed.value.copy(cards = displayed.value.cards.copy(account = connected)) }
        revealOnHome(activity, "Payment outcome unknown")
        assertFalse(has("Approve & pay USDC"))
        capture(activity, "cards-connected")
    }

    @Test
    fun cardsFundingAndApprovalShowExactValuesAndSeparateActions() = withActivity { activity ->
        val payer = NearBase58.encode(ByteArray(32) { 2 })
        val payee = NearBase58.encode(ByteArray(32) { 3 })
        val sponsor = NearBase58.encode(ByteArray(32) { 4 })
        val funding = CardsFunding(5_000, payer, 10_000_001, 39_999_999)
        val account = CardsAccount(payer, issuerConnected = true, order = null)
        val source = activityPage().copy(protection = DeviceProtection.Unlocked,
            publicSolanaBalance = PublicSolanaBalance("0.5", "50", "0.1"))
        val displayed = mutableStateOf(source.copy(cards = CardsPage(CardsAvailability.Enabled, account,
            backupVerified = true, funding = funding)))
        val fundSelection = mutableStateOf<CardsFunding?>(null)
        val renewed = mutableStateOf<CardsOrderSummary?>(null)
        val approval = mutableStateOf<CardsReview?>(null)
        val readCard = mutableStateOf<String?>(null)
        val actions = CardsActions({}, { renewed.value = it }, { approval.value = it }, {}, {}, {}, {}, {}, {},
            { readCard.value = it }, { fundSelection.value = it }, {})
        show(activity) { CardsOrderScreen(displayed.value, actions) }
        revealBySwiping(activity, "39.999999 USDC")
        revealBySwiping(activity, "Send public USDC")
        press("Send public USDC")
        assertEquals(funding, fundSelection.value)
        revealBySwiping(activity, "Another wallet")
        press("Another wallet")
        revealBySwiping(activity, payer)
        capture(activity, "cards-funding")

        val order = CardsOrderSummary(5_000, CardOrderState.Review, "synthetic-checkout")
        val review = CardsReview(order, payer, payee, sponsor, "synthetic-review", nowMillis() + 60_000, 60, null)
        val reviewed = displayed.value.cards.copy(account = account.copy(order = order), funding = null, review = review)
        test.runOnMainSync { displayed.value = displayed.value.copy(cards = reviewed) }
        waitFor("Review card payment")
        reveal("50 USDC")
        reveal("Card value")
        waitFor("Approve & pay USDC", AccessibilityNodeInfo.ACTION_CLICK)
        automation.waitForIdle(300, 2_000)
        SystemClock.sleep(300)
        capture(activity, "cards-payment-review")
        press("Approve & pay USDC")
        assertEquals(review, approval.value)
        test.runOnMainSync { displayed.value = displayed.value.copy(cards = reviewed.copy(
            review = review.copy(validUntil = nowMillis() - 10))) }
        waitFor("This payment quote expired.")
        waitUntilHidden("Approve & pay USDC")
        press("Get a fresh quote")
        assertEquals(order, renewed.value)

        val ready = order.copy(state = CardOrderState.Ready)
        test.runOnMainSync { displayed.value = displayed.value.copy(cards = reviewed.copy(
            account = account.copy(order = ready), review = null,
            inventory = CardsInventory(listOf(CardsInventoryItem(order.id, 5_000, "4242", "12/28")), null))) }
        revealBySwiping(activity, "Card ending in 4242")
        revealBySwiping(activity, "Check balance")
        press("Check balance")
        assertEquals(order.id, readCard.value)
        capture(activity, "cards-issued")
    }

    @Test
    fun standardHomeShowsWalletActivityAndRoutesToPendingApprovals() = withActivity { activity ->
        val source = activityPage()
        val portfolio = WalletPortfolioPage(nowMillis(), PortfolioValuation(null, listOf(OverviewAsset.Zec)),
            emptyList(), "kraken", marketUnavailable = true)
        val displayed = mutableStateOf(source.copy(solanaPayments = emptyList(),
            balance = doc("spendable" to 1_000_000L), portfolio = portfolio,
            publicZecFunds = PublicZecFunds.Ready(PublicZecBalance(0, 0, false))))
        test.runOnMainSync {
            val wallet = ViewModelProvider(activity)[WalletViewModel::class.java]
            activity.setContent { ZigsTheme { WalletScreen(displayed.value, null, wallet) {} } }
        }
        waitFor(source.walletName)
        waitFor("Portfolio value unavailable")
        capture(activity, "standard-wallet-overview")
        revealOnHome(activity, "Swap")
        revealOnHome(activity, "Your assets")
        revealOnHome(activity, "0.01 ZEC")
        revealOnHome(activity, "Recent activity")
        revealOnHome(activity, "Received ZEC")
        capture(activity, "standard-wallet-activity-preview")
        press("Received ZEC")
        waitFor("synthetic-zcash-transaction-id")
        press("Back")
        revealOnHome(activity, "2 of 3 devices approve each payment")

        press("Activity")
        waitFor("Export CSV")
        test.runOnMainSync {
            val pending = source.solanaPayments.single().copy(needsApproval = true, canReview = true,
                approvals = 1, status = "Waiting for approvals", canCheck = false, txId = null, slot = null)
            displayed.value = displayed.value.copy(solanaPayments = listOf(pending))
        }
        automation.clearCache()
        press("Home")
        revealOnHome(activity, "Needs your approval")
        revealOnHome(activity, "View all approvals")
        capture(activity, "standard-wallet-approvals-preview")
        automation.clearCache()
        waitFor("Approvals, 1 waiting for you")
        press("View all approvals")
        revealBySwiping(activity, "Send USDC")
    }

    private fun revealOnHome(activity: MainActivity, label: String) {
        val screen = activity.resources.displayMetrics
        val bottom = screen.heightPixels * 3 / 4
        val center = screen.widthPixels / 2
        val distance = (screen.density * 90).toInt()
        repeat(24) {
            automation.clearCache()
            if (has(label)) return
            val swipe = automation.executeShellCommand("input swipe $center $bottom $center ${bottom - distance} 400")
            ParcelFileDescriptor.AutoCloseInputStream(swipe).use { it.readBytes() }
            automation.waitForIdle(250, 2_000)
        }
        waitFor(label)
    }

    private fun selectWalletOption(activity: MainActivity, label: String) {
        if (activity.resources.configuration.screenWidthDp < 720) {
            press(label)
            return
        }
        tapWalletControl(label)
    }

    private fun tapWalletControl(label: String) {
        // A closing sheet can still take the tap, so let the screen settle before tapping by coordinates.
        automation.waitForIdle(250, 3_000)
        val bounds = Rect().also(waitFor(label, AccessibilityNodeInfo.ACTION_CLICK)::getBoundsInScreen)
        val tap = automation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}")
        ParcelFileDescriptor.AutoCloseInputStream(tap).use { it.readBytes() }
    }

    private fun centerWalletControl(activity: MainActivity, label: String) {
        val screen = activity.resources.displayMetrics
        val x = screen.widthPixels / 2
        val y = screen.heightPixels / 2
        val step = screen.heightPixels / 9
        repeat(16) {
            automation.clearCache()
            val bounds = find(label, AccessibilityNodeInfo.ACTION_CLICK)?.let { Rect().also(it::getBoundsInScreen) }
            if (bounds != null && bounds.centerY() in (y - step)..(y + step)) return
            // The accessibility bounds can include a control clipped by the fixed wallet header or navigation.
            val end = if (bounds != null && bounds.centerY() < y) y + step else y - step
            val swipe = automation.executeShellCommand("input swipe $x $y $x $end 400")
            ParcelFileDescriptor.AutoCloseInputStream(swipe).use { it.readBytes() }
            automation.waitForIdle(150, 2_000)
        }
        error("Could not bring $label into the center of the wallet")
    }

    @Test
    fun activityExportMatchesTheSelectedHistory() {
        val rows = walletActivity(activityPage())
        assertEquals(listOf(ActivityType.SolanaPayment, ActivityType.ZcashReceipt), rows.map { it.type })
        val filtered = rows.filter { it.type.chain == ActivityFilter.Solana }
        val csv = activityCsv(filtered)
        assertTrue(csv.contains("\"Send USDC\",\"0.5 USDC\",\"Confirmed on chain\""))
        assertFalse(csv.contains("Received ZEC"))
        val all = activityCsv(rows)
        assertTrue(all.contains("\"Yes\",\"Zcash mainnet\",\"Received\""))
        assertFalse(all.contains("synthetic-public-transaction-id"))
    }

    private fun activityPage(): WalletPage = page.copy(
        walletGroup = "4".repeat(20), zcashHistoryCurrent = true, solanaHistoryRead = true,
        received = listOf(ReceivedPayment("synthetic-zcash-transaction-id", 12_500, false, 20L,
            1_765_321_000_000L, emptyList(), false)),
        solanaPayments = listOf(SolanaPaymentRow("synthetic-usdc-proposal", "Send USDC", "Confirmed on chain", null,
            needsApproval = false, canReview = false, canCheck = true, canRetry = false,
            createdAt = 1_765_323_000_000L, proposer = 3, amount = "0.5 USDC",
            recipient = "synthetic-public-recipient", txId = "synthetic-public-transaction-id", slot = 30)),
    )

    private fun withActivity(
        launch: Intent = Intent(test.targetContext, MainActivity::class.java),
        run: (MainActivity) -> Unit,
    ) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticTransfers") == "true")
        val property = automation.executeShellCommand("getprop ro.kernel.qemu")
        assumeTrue(ParcelFileDescriptor.AutoCloseInputStream(property).bufferedReader().use { it.readText().trim() } == "1")
        val activity = test.startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        // Start with the new window focused and end with it destroyed, so taps never reach a window in transition.
        awaitOnMain { activity.hasWindowFocus() }
        try {
            run(activity)
        } finally {
            test.runOnMainSync { activity.finish() }
            awaitOnMain { activity.isDestroyed }
            awaitClipboardOverlayClosed()
        }
    }

    // After a copy, the system clipboard preview covers the bottom of the screen for several seconds and would take
    // the next test's taps on the wallet navigation.
    private fun awaitClipboardOverlayClosed() {
        val until = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < until) {
            val windows = ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("dumpsys window windows"))
                .bufferedReader().use { it.readText() }
            if (!windows.contains("ClipboardOverlay")) return
            SystemClock.sleep(250)
        }
    }

    private fun awaitOnMain(timeoutMs: Long = 5_000, ready: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < until) {
            var done = false
            test.runOnMainSync { done = ready() }
            if (done) return
            SystemClock.sleep(50)
        }
    }

    private fun show(activity: MainActivity, screen: String = "", content: @Composable () -> Unit) {
        showWithScroll(activity, screen) { content() }
    }

    private fun showWithScroll(activity: MainActivity, screen: String = "", content: @Composable (ScrollState) -> Unit) {
        test.runOnMainSync {
            activity.setContent {
                ZigsTheme {
                    Surface(Modifier.fillMaxSize()) {
                        androidx.compose.runtime.key(screen) {
                            val scroll = rememberScrollState()
                            Column(Modifier.safeDrawingPadding().verticalScroll(scroll).padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                                content(scroll)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun capture(activity: MainActivity, screen: String) {
        if (InstrumentationRegistry.getArguments().getString("captureTransferScreens") != "true") return
        val image = checkNotNull(automation.takeScreenshot())
        try {
            File(activity.cacheDir, "synthetic-transfers-$screen.png").outputStream().use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            image.recycle()
        }
    }

    private fun assertReceivingQr(address: String) {
        // The sheet can still be settling after its layout is idle, so read fresh bounds and pixels until the QR decodes.
        val until = SystemClock.elapsedRealtime() + 4_000
        while (true) {
            automation.waitForIdle(300, 2_000)
            automation.clearCache()
            val bounds = Rect().also(waitFor("Receiving address QR code")::getBoundsInScreen)
            val decoded = try {
                readQr(bounds)
            } catch (unreadable: com.google.zxing.ReaderException) {
                if (SystemClock.elapsedRealtime() < until) continue
                throw unreadable
            }
            assertEquals(address, decoded)
            return
        }
    }

    private fun readQr(bounds: Rect): String {
        val screen = checkNotNull(automation.takeScreenshot())
        try {
            val width = bounds.width()
            val height = bounds.height()
            assertEquals("The full QR should be visible", width, height)
            val pixels = IntArray(width * height)
            screen.getPixels(pixels, 0, width, bounds.left, bounds.top, width, height)
            val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, pixels)))
            return QRCodeReader().decode(bitmap).text
        } finally {
            screen.recycle()
        }
    }

    private fun setText(label: String, value: String) {
        val field = waitFor(label, action = AccessibilityNodeInfo.ACTION_SET_TEXT)
        val text = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        assertTrue("Could not edit $label", field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text))
        waitFor(value)
    }

    private fun press(label: String) {
        val until = SystemClock.elapsedRealtime() + 6_000
        // A cached node that Compose has since replaced rejects the click, so retry with a fresh node.
        while (!waitFor(label, action = AccessibilityNodeInfo.ACTION_CLICK).performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            assertTrue("Could not activate $label", SystemClock.elapsedRealtime() < until)
            SystemClock.sleep(80)
            automation.clearCache()
        }
        test.waitForIdleSync()
    }

    private fun pressPayments(activity: MainActivity) {
        press(if (activity.resources.configuration.screenWidthDp >= 720) "Send" else "Payments")
    }

    private fun waitForWalletMenu(activity: MainActivity) {
        val wide = activity.resources.configuration.screenWidthDp >= 720
        waitFor(if (wide) "Settings" else "Earn", AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun waitForMenuAppearance(appearance: WalletAppearance, rendered: AtomicReference<WalletAppearance>) {
        val group = waitFor("Payment links", AccessibilityNodeInfo.ACTION_CLICK)
        val bounds = Rect().also(group::getBoundsInScreen)
        val until = SystemClock.elapsedRealtime() + 6_000
        while (SystemClock.elapsedRealtime() < until) {
            if (rendered.get() == appearance) {
                if (appearance == WalletAppearance.System) return
                // Sample the plain surface at the bottom of the disclosure row, away from the label.
                val screen = checkNotNull(automation.takeScreenshot())
                val light = try {
                    android.graphics.Color.red(screen.getPixel(bounds.centerX(), bounds.bottom - 3)) > 128
                } finally {
                    screen.recycle()
                }
                if (light == (appearance == WalletAppearance.Light)) return
            }
            SystemClock.sleep(80)
        }
        error("The wallet menu did not render ${appearance.label} appearance")
    }

    private fun waitFor(label: String, action: Int? = null, timeoutMs: Long = 6_000): AccessibilityNodeInfo {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < until) {
            find(label, action)?.let { return it }
            SystemClock.sleep(80)
            // UiAutomation can keep a stale node after Compose changes its semantics without a matching event.
            automation.clearCache()
        }
        val missing = find(label, action)
        assertNotNull("Missing accessible element $label", missing)
        return checkNotNull(missing)
    }

    private fun reveal(label: String, scrolls: Int = 3) {
        repeat(scrolls) {
            automation.clearCache()
            if (has(label)) return
            val window = automation.rootInActiveWindow ?: return@repeat
            val scroll = nodes(window).firstOrNull { node ->
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
            }
            if (scroll?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) != true) return@repeat
            automation.waitForIdle(150, 2_000)
        }
        waitFor(label)
    }

    private fun revealSignerTerm(activity: MainActivity, label: String) {
        val inset = (activity.resources.displayMetrics.density * 12).toInt()
        repeat(24) {
            automation.clearCache()
            if (has(label)) return
            val root = automation.rootInActiveWindow ?: return@repeat
            val content = nodes(root).firstOrNull { it.isScrollable } ?: return@repeat
            val viewport = Rect().also(content::getBoundsInScreen)
            val x = viewport.centerX()
            val start = viewport.bottom - inset
            val end = start - viewport.height() / 3
            ParcelFileDescriptor.AutoCloseInputStream(
                automation.executeShellCommand("input swipe $x $start $x $end 400")
            ).use { it.readBytes() }
            automation.waitForIdle(200, 2_000)
        }
        waitFor(label)
    }

    private fun revealBySwiping(activity: MainActivity, label: String) {
        val screen = activity.resources.displayMetrics
        val middle = screen.widthPixels / 2
        val bottom = screen.heightPixels * 4 / 5
        val top = screen.heightPixels / 3
        repeat(8) {
            automation.clearCache()
            val bounds = find(label, null)?.let { Rect().also(it::getBoundsInScreen) }
            if (bounds != null && bounds.centerY() in 36..(screen.heightPixels - 36)) return
            val swipe = automation.executeShellCommand("input swipe $middle $bottom $middle $top 300")
            ParcelFileDescriptor.AutoCloseInputStream(swipe).use { it.readBytes() }
            automation.waitForIdle(150, 2_000)
        }
        waitFor(label)
    }

    private fun revealSwapTerm(label: String) {
        repeat(5) {
            automation.clearCache()
            if (has(label)) return
            val root = automation.rootInActiveWindow ?: return@repeat
            val backwards = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            val scroll = nodes(root).firstOrNull { node -> node.actionList.any { it.id == backwards } }
            if (scroll?.performAction(backwards) != true) return@repeat
            automation.waitForIdle(150, 2_000)
        }
        reveal(label)
    }

    private fun has(label: String): Boolean = find(label, null) != null

    private fun waitUntilHidden(label: String) {
        val until = SystemClock.elapsedRealtime() + 6_000
        while (has(label) && SystemClock.elapsedRealtime() < until) {
            SystemClock.sleep(80)
            automation.clearCache()
        }
        assertFalse("Unexpected accessible element $label", has(label))
    }

    private fun find(label: String, action: Int?): AccessibilityNodeInfo? {
        val window = automation.rootInActiveWindow ?: return null
        return nodes(window).filter {
            it.isVisibleToUser && (it.text?.toString()?.lineSequence()?.any { text -> text.equals(label, ignoreCase = true) } == true ||
                it.contentDescription?.toString().equals(label, ignoreCase = true) ||
                it.hintText?.toString().equals(label, ignoreCase = true))
        }.mapNotNull { item ->
            if (action == null) item else generateSequence(item) { it.parent }.firstOrNull {
                it.isEnabled && it.actionList.any { step -> step.id == action }
            }
        }.firstOrNull()
    }

    private fun nodes(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(node)
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { yieldAll(nodes(it)) }
        }
    }
}
