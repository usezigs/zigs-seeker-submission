package app.zigs.android

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.view.KeyEvent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.zigs.android.seeker.HardwareConfirmBus
import app.zigs.android.seeker.LocalHardwareConfirm
import app.zigs.android.seeker.LocalSeeker
import app.zigs.android.seeker.SeekerLaunchSplash
import app.zigs.android.seeker.SeekerQuickTileService
import app.zigs.android.seeker.SeekerViewModel
import com.solanamobile.seekerconnect.compose.SeekerConnectDialogs
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import javax.crypto.Cipher
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal const val walletAuthenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
    BiometricManager.Authenticators.DEVICE_CREDENTIAL

open class MainActivity : ComponentActivity() {
    protected open val torWalletActivity = false
    private var standardWallet: WalletViewModel? = null
    private var seeker: SeekerViewModel? = null
    private val hardwareConfirm = HardwareConfirmBus()
    private var torSession: TorWalletConnection? = null
    private var websiteConnection: WebsiteCustomTabs? = null
    private var openingTor: Job? = null
    private val wallet: WalletViewModel? get() = torSession?.status?.value?.wallet ?: standardWallet
    private var authentication: CancellationSignal? = null
    private val activityCsvPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) {
        wallet?.activityCsvExport?.picked(it)
    }
    private val messagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        wallet?.let { it.devicePreferences.setMessageNotifications(granted && it.messageNotifications.canPost()) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (torWalletActivity) torSession = ViewModelProvider(this)[TorWalletConnection::class.java]
        else {
            standardWallet = ViewModelProvider(this)[WalletViewModel::class.java]
            seeker = ViewModelProvider(this)[SeekerViewModel::class.java]
            if (BuildConfig.WEBSITE_BROWSER_PACKAGE.isNotEmpty()) websiteConnection = WebsiteCustomTabs(this)
        }
        val initialAppearance = (wallet?.devicePreferences ?: WalletDevicePreferences(application)).settings.value.appearance
        setWalletSystemBars(initialAppearance.dark(
            resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES))
        receiveExternalIntent(intent)
        setContent {
            val host = torSession
            val torState = host?.status?.collectAsStateWithLifecycle()?.value
            val active = torState?.wallet ?: standardWallet
            if (active == null && host != null && torState != null) {
                val dark = initialAppearance.dark(isSystemInDarkTheme())
                LaunchedEffect(dark) { setWalletSystemBars(dark) }
                ZigsTheme(initialAppearance) {
                    TorWalletConnectScreen(torState, host::connect, host::disconnect, ::finish)
                }
            } else if (active != null) {
                val page by active.page.collectAsStateWithLifecycle()
                val invite by active.incomingInvite.collectAsStateWithLifecycle()
                val settings by active.devicePreferences.settings.collectAsStateWithLifecycle()
                val dark = settings.appearance.dark(isSystemInDarkTheme())
                LaunchedEffect(dark) { setWalletSystemBars(dark) }
                var showSeekerSplash by rememberSaveable {
                    mutableStateOf(host == null && !intent.getBooleanExtra(SeekerQuickTileService.EXTRA_OPEN_AIRGAP, false))
                }
                LaunchedEffect(Unit) {
                    if (intent.getBooleanExtra(SeekerQuickTileService.EXTRA_OPEN_AIRGAP, false)) {
                        seeker?.openAirgap()
                    }
                }
                ZigsTheme(settings.appearance) {
                  CompositionLocalProvider(
                      LocalSeeker provides seeker,
                      LocalHardwareConfirm provides hardwareConfirm,
                  ) {
                    WalletScreen(page, invite, active, ::exportActivityCsv,
                        if (host == null) ::setMessageNotifications else null,
                        openTorWallet = if (host == null) ::launchTorWallet else null,
                        reconnectTorWallet = host?.let { it::disconnect },
                        leaveTorWallet = if (host == null) null else ::finish,
                        sharedPaymentInbox = sharedPaymentInbox) { unlock ->
                        active.authenticate(unlock, ::authenticateWallet)
                    }
                    websiteConnection?.let { WebsiteConnectionPrompt(it, page, active) }
                    seeker?.let { SeekerConnectDialogs(it.dialogs) }
                    if (showSeekerSplash) SeekerLaunchSplash(page.wallets.map { it.id }) { showSeekerSplash = false }
                  }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val wallets = torSession?.status?.map { it.wallet } ?: flowOf(standardWallet)
                wallets.collectLatest { active ->
                    if (active != null) {
                        active.setWalletForeground(true)
                        val confirmations = WalletConfirmationTracker()
                        try {
                            active.page.collect { page ->
                                if (confirmations.observe(page) && active.devicePreferences.settings.value.confirmationSound) {
                                    playWalletConfirmation()
                                }
                            }
                        } finally {
                            active.setWalletForeground(false)
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        standardWallet?.setTorWalletVisible(false)
        val active = wallet ?: return
        if (!torWalletActivity && active.devicePreferences.settings.value.messageNotifications && !active.messageNotifications.canPost()) {
            active.devicePreferences.setMessageNotifications(false)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        wallet?.setMessageWindowFocus(hasFocus)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (hardwareConfirm.armed && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            hardwareConfirm.events.tryEmit(keyCode)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun setMessageNotifications(enabled: Boolean) {
        val wallet = wallet ?: return
        when {
            !enabled -> {
                wallet.devicePreferences.setMessageNotifications(false)
                wallet.messageNotifications.clear()
            }
            wallet.messageNotifications.canPost() -> wallet.devicePreferences.setMessageNotifications(true)
            canRequestMessagePermission() -> {
                wallet.devicePreferences.recordMessagePermissionRequest()
                messagePermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            else -> startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
    }

    private fun canRequestMessagePermission(): Boolean {
        val wallet = wallet ?: return false
        val permission = Manifest.permission.POST_NOTIFICATIONS
        return checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED &&
            (!wallet.devicePreferences.requestedMessagePermission() || shouldShowRequestPermissionRationale(permission))
    }

    private fun setWalletSystemBars(dark: Boolean) {
        val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
            else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }

    internal fun exportActivityCsv(walletId: String, rows: List<WalletActivityRecord>) {
        val wallet = wallet ?: return
        if (!wallet.activityCsvExport.begin(walletId, rows)) return
        try {
            activityCsvPicker.launch(activityExportFilename())
        } catch (_: ActivityNotFoundException) {
            wallet.activityCsvExport.pickerFailed()
        } catch (_: IllegalStateException) {
            wallet.activityCsvExport.pickerFailed()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiveExternalIntent(intent)
    }

    override fun onDestroy() {
        authentication?.cancel()
        websiteConnection?.dismiss()
        websiteConnection = null
        super.onDestroy()
    }

    internal fun launchTorWallet() {
        val standard = standardWallet ?: return
        if (openingTor?.isActive == true) return
        standard.setTorWalletVisible(true)
        openingTor = lifecycleScope.launch {
            var launched = false
            try {
                standard.closeScanForTor()
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    startActivity(Intent(this@MainActivity, TorWalletActivity::class.java))
                    launched = true
                }
            } finally {
                if (!launched) standard.setTorWalletVisible(false)
            }
        }
    }

    private suspend fun authenticateWallet(cipher: Cipher, unlock: Boolean): Cipher? =
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { result ->
                if (isFinishing || isDestroyed) {
                    result.resume(null)
                    return@suspendCancellableCoroutine
                }
                val signal = CancellationSignal()
                authentication = signal
                result.invokeOnCancellation { signal.cancel() }
                val prompt = BiometricPrompt.Builder(this@MainActivity)
                    .setTitle(if (unlock) "Unlock Zigs" else "Protect this device")
                    .setSubtitle("Use your fingerprint, face, or screen lock.")
                    .setAllowedAuthenticators(walletAuthenticators)
                    .build()
                prompt.authenticate(BiometricPrompt.CryptoObject(cipher), signal, mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(response: BiometricPrompt.AuthenticationResult) {
                            authentication = null
                            if (!result.isActive) return
                            val authenticated = response.cryptoObject?.cipher
                            if (authenticated != null) result.resume(authenticated)
                            else result.resumeWithException(WalletFlowError("Android did not unlock the wallet key."))
                        }

                        override fun onAuthenticationError(code: Int, message: CharSequence) {
                            authentication = null
                            if (!result.isActive) return
                            if (code in cancelledPrompts) result.resume(null)
                            else result.resumeWithException(WalletFlowError("Android could not verify your screen lock. Try again."))
                        }
                    })
            }
        }

    private fun receiveExternalIntent(intent: Intent) {
        val wallet = standardWallet ?: return
        if (sharedPaymentInbox.receive(intent)) {
            intent.action = null
            intent.data = null
            intent.replaceExtras(null as Bundle?)
            return
        }
        if (intent.action == MessageNotifications.openAction) {
            intent.action = null
            wallet.showMessageInbox()
            return
        }
        if (intent.action != Intent.ACTION_VIEW) return
        val link = intent.data ?: return
        if (websiteConnection?.offer(link) == true) {
            intent.data = null
            return
        }
        if (link.scheme == "zigs" && link.host in listOf("join", "chat")) wallet.receiveInvite(link.toString())
        intent.data = null
    }

    private companion object {
        val sharedPaymentInbox = SharedPaymentInbox()
        val cancelledPrompts = setOf(BiometricPrompt.BIOMETRIC_ERROR_CANCELED,
            BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED)
    }
}

class TorWalletActivity : MainActivity() {
    override val torWalletActivity = true
}
