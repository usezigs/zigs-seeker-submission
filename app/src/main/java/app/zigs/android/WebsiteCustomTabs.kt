package app.zigs.android

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsCallback
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsService
import androidx.browser.customtabs.CustomTabsServiceConnection
import androidx.browser.customtabs.CustomTabsSession
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import java.security.MessageDigest
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject

private val websiteSentPaymentStatuses = setOf("Submitted", "Confirmed on chain")
private val websiteTerminalPaymentStatuses = websiteSentPaymentStatuses + setOf(
    "Payment stopped", "Failed on chain", "Another payment uses this nonce account",
)

internal sealed interface WebsiteConnectionState {
    data object Idle : WebsiteConnectionState
    data class Offered(val launch: WebsiteConnectionLaunch) : WebsiteConnectionState
    data object Opening : WebsiteConnectionState
    data class Ready(val request: WebsiteConnectionRequest) : WebsiteConnectionState
    data class StartingWalletSetup(val request: WebsiteConnectionRequest) : WebsiteConnectionState
    data class SettingUpWallet(val request: WebsiteConnectionRequest) : WebsiteConnectionState
    data class ChoosingWallet(val request: WebsiteConnectionRequest) : WebsiteConnectionState
    data class Saving(val request: WebsiteConnectionRequest) : WebsiteConnectionState
    data class Reviewing(val payment: WebsitePaymentReview) : WebsiteConnectionState
    data class WaitingForPayment(val request: WebsiteConnectionRequest) : WebsiteConnectionState
    data class Notice(val title: String, val detail: String) : WebsiteConnectionState
}

internal class WebsiteCustomTabs(private val activity: MainActivity) : AutoCloseable {
    private val source = Uri.parse(WalletNetwork.defaultRelay.removeSuffix("/"))
    private val browserPackage = BuildConfig.WEBSITE_BROWSER_PACKAGE
    private val state = MutableStateFlow<WebsiteConnectionState>(WebsiteConnectionState.Idle)
    val status = state.asStateFlow()
    private var running: Connection? = null

    fun offer(uri: Uri): Boolean {
        if (uri.scheme != "zigs" || uri.host != "site") return false
        if (browserPackage.isEmpty() || running != null || state.value != WebsiteConnectionState.Idle) return true
        val launch = WebsiteConnectionLaunch.read(uri)
        if (launch != null) state.value = WebsiteConnectionState.Offered(launch)
        return true
    }

    fun open(offer: WebsiteConnectionState.Offered) {
        if (state.value !== offer || running != null) return
        if (!browserMatches()) {
            endWith("Use the configured, verified browser to connect.")
            return
        }
        state.value = WebsiteConnectionState.Opening
        val connection = Connection(offer.launch)
        running = connection
        connection.begin()
    }

    fun review(request: WebsiteConnectionRequest, page: WalletPage): WebsiteConnectionReview? =
        running?.handoff?.review(request, page)

    fun createWebsiteWallet(request: WebsiteConnectionRequest, wallet: WalletViewModel) {
        val connection = running ?: return
        val ready = state.value as? WebsiteConnectionState.Ready ?: return
        if (ready.request !== request || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        state.value = WebsiteConnectionState.StartingWalletSetup(request)
        activity.lifecycleScope.launch {
            val began = wallet.beginWebsiteWalletSetup(request) { connection.handoff.canCreateWallet(request) }
            if (running !== connection) return@launch
            state.value = if (began) WebsiteConnectionState.SettingUpWallet(request) else ready
        }
    }

    fun chooseWallet(request: WebsiteConnectionRequest, wallet: WalletViewModel) {
        val current = state.value as? WebsiteConnectionState.Ready ?: return
        if (current.request !== request || running?.handoff?.canCreateWallet(request) != true) return
        state.value = WebsiteConnectionState.ChoosingWallet(request)
        if (wallet.page.value.started) wallet.showWallets()
    }

    fun resumeWalletReview(page: WalletPage) {
        if (page.busy || page.loading || page.protection == DeviceProtection.Locked) return
        val connection = running ?: return
        val request = when (val current = state.value) {
            is WebsiteConnectionState.ChoosingWallet -> current.request.takeIf { page.started }
            is WebsiteConnectionState.SettingUpWallet -> current.request.takeIf {
                if (!page.started) page.websiteWalletSetup == null && page.individualCheckout == null
                else page.websiteAccess.reservedOrigin == it.origin && connection.handoff.review(it, page) != null
            }
            else -> null
        } ?: return
        if (connection.handoff.canCreateWallet(request)) state.value = WebsiteConnectionState.Ready(request)
    }

    fun approve(review: WebsiteConnectionReview, wallet: WalletViewModel) {
        if (review.method !in setOf(WebsiteRequestMethod.Connect, WebsiteRequestMethod.Disconnect)) return
        val connection = running ?: return
        val ready = state.value as? WebsiteConnectionState.Ready ?: return
        if (ready.request !== review.request || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (!connection.handoff.canApprove(review, wallet.page.value)) {
            endWith("The browser session or selected account changed. Start again from the website.")
            return
        }
        state.value = WebsiteConnectionState.Saving(review.request)
        activity.lifecycleScope.launch {
            val saved = wallet.applyWebsiteReview(review) { connection.handoff.canApprove(review, it) }
            if (running !== connection) return@launch
            if (saved.isFailure) {
                connection.handoff.reject(review.request)?.let(connection::post)
                endWith("The site permission could not be updated. Check the selected wallet and try again.")
                return@launch
            }
            val response = connection.handoff.approve(review, wallet.page.value)
            if (response != null && connection.post(response)) close()
            else {
                val detail = if (review.method == WebsiteRequestMethod.Connect) "The permission was saved."
                    else "The permission was disconnected."
                endWith("$detail The browser could not receive the result.")
            }
        }
    }

    fun checkPaymentRequest(review: WebsiteConnectionReview, wallet: WalletViewModel) {
        val connection = running ?: return
        val current = state.value as? WebsiteConnectionState.Ready ?: return
        if (current.request !== review.request || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        state.value = WebsiteConnectionState.Saving(review.request)
        activity.lifecycleScope.launch {
            val browser: (WalletPage) -> Boolean = { connection.handoff.canApprove(review, it) }
            if (review.method == WebsiteRequestMethod.PrepareTransfer) {
                val prepared = wallet.prepareWebsiteTransfer(review, browser)
                if (running !== connection) return@launch
                val result = prepared.getOrNull()
                if (result != null) finishPayment(connection, review, wallet.page.value, result.result())
                else failPayment(connection, review, "Check the site permission, wallet and available balance.")
            } else {
                val checked = wallet.reviewWebsitePayment(review, browser)
                if (running !== connection) return@launch
                val payment = checked.getOrNull()
                if (payment != null) state.value = WebsiteConnectionState.Reviewing(payment)
                else failPayment(connection, review, "Prepare a fresh payment from the connected website.")
            }
        }
    }

    fun requestPaymentApprovals(payment: WebsitePaymentReview, wallet: WalletViewModel) {
        val connection = running ?: return
        val current = state.value as? WebsiteConnectionState.Reviewing ?: return
        if (current.payment !== payment || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val review = payment.connection
        state.value = WebsiteConnectionState.Saving(review.request)
        activity.lifecycleScope.launch {
            val result = wallet.proposeWebsitePayment(payment) { connection.handoff.canApprove(review, it) }
            if (running !== connection) return@launch
            val proposal = result.getOrNull()
            if (proposal == null) {
                failPayment(connection, review, "Check Approvals and Activity before preparing another payment.")
                return@launch
            }
            state.value = WebsiteConnectionState.WaitingForPayment(review.request)
            Toast.makeText(activity, "Payment ready for review in Approvals", Toast.LENGTH_LONG).show()
            connection.paymentWatch = activity.lifecycleScope.launch {
                awaitPayment(connection, review, wallet, proposal)
            }
        }
    }

    private suspend fun awaitPayment(connection: Connection, review: WebsiteConnectionReview, wallet: WalletViewModel,
        proposal: WebsitePaymentProposal,
    ) {
        val page = wallet.page.first { current ->
            !current.matchesWebsiteReview(review) || proposal.grant !in current.websiteAccess.grants ||
                current.solanaPayments.any { it.id == proposal.id && it.status in websiteTerminalPaymentStatuses }
        }
        if (running !== connection) return
        val row = page.solanaPayments.find { it.id == proposal.id }
        val signature = row?.txId?.takeIf { row.status in websiteSentPaymentStatuses }
        if (signature != null && page.matchesWebsiteReview(review) && proposal.grant in page.websiteAccess.grants) {
            finishPayment(connection, review, page, doc("signature" to signature))
        } else failPayment(connection, review, "Check the payment in Approvals and Activity.")
    }

    private fun finishPayment(connection: Connection, review: WebsiteConnectionReview, page: WalletPage,
        result: JSONObject,
    ) {
        val response = connection.handoff.paymentResult(review, page, result)
        if (response != null && connection.post(response)) close()
        else endWith("The browser could not receive the result. Check Approvals and Activity before trying again.")
    }

    private fun failPayment(connection: Connection, review: WebsiteConnectionReview, detail: String) {
        connection.handoff.reject(review.request, detail)?.let(connection::post)
        endWith(detail)
    }

    fun dismiss() {
        val request = when (val current = state.value) {
            is WebsiteConnectionState.Ready -> current.request
            is WebsiteConnectionState.Saving -> current.request
            is WebsiteConnectionState.Reviewing -> current.payment.connection.request
            is WebsiteConnectionState.WaitingForPayment -> current.request
            is WebsiteConnectionState.StartingWalletSetup -> current.request
            is WebsiteConnectionState.SettingUpWallet -> current.request
            is WebsiteConnectionState.ChoosingWallet -> current.request
            else -> null
        }
        val connection = running
        if (request != null && connection != null) {
            connection.handoff.reject(request)?.let(connection::post)
        }
        close()
    }

    override fun close() {
        val active = running
        running = null
        active?.release()
        state.value = WebsiteConnectionState.Idle
    }

    private fun endWith(detail: String) {
        close()
        state.value = WebsiteConnectionState.Notice("Website connection unavailable", detail)
    }

    private fun browserMatches(): Boolean = runCatching {
        val manager = activity.packageManager
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        val signer = manager.getPackageInfo(browserPackage, flags).signingInfo?.apkContentsSigners?.singleOrNull()
            ?: return@runCatching false
        val digest = MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())
        MessageDigest.isEqual(digest, BuildConfig.WEBSITE_BROWSER_CERTIFICATE.lowercase().hexBytes())
    }.getOrDefault(false)

    private fun reviewAction(): PendingIntent {
        val intent = Intent(activity, MainActivity::class.java)
            .setAction("app.zigs.android.REVIEW_WEBSITE_CONNECTION")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        return PendingIntent.getActivity(activity, 1941, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT)
    }

    private fun reviewIcon(): Bitmap {
        val size = (24 * activity.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { bitmap ->
            activity.getDrawable(R.drawable.zigs_launcher)?.apply {
                setBounds(0, 0, size, size)
                draw(Canvas(bitmap))
            }
        }
    }

    private inner class Connection(private val launch: WebsiteConnectionLaunch) : CustomTabsServiceConnection() {
        val handoff = WebsiteConnectionHandoff(launch, SystemClock::elapsedRealtime)
        var paymentWatch: Job? = null
        private var session: CustomTabsSession? = null
        private var binding = false
        private var launched = false
        private var channelRequested = false
        private var deadline: Job? = null
        private val expires = SystemClock.elapsedRealtime() + 15 * 60_000L

        private val callback = object : CustomTabsCallback() {
            override fun onRelationshipValidationResult(relation: Int, requestedOrigin: Uri,
                result: Boolean, extras: Bundle?,
            ) {
                if (running !== this@Connection || launched || relation != CustomTabsService.RELATION_USE_AS_ORIGIN ||
                    requestedOrigin.toString().removeSuffix("/") != source.toString()) return
                if (!result) {
                    endWith("The browser could not verify the wallet site's Android app association.")
                    return
                }
                showTab()
            }

            override fun onNavigationEvent(navigationEvent: Int, extras: Bundle?) {
                if (running !== this@Connection || !launched) return
                when (navigationEvent) {
                    NAVIGATION_STARTED -> if (channelRequested) endWith("The website connection page changed.")
                    NAVIGATION_FAILED, NAVIGATION_ABORTED -> endWith("The browser could not open the connection page.")
                    NAVIGATION_FINISHED -> if (!channelRequested) {
                        channelRequested = true
                        if (session?.requestPostMessageChannel(source, Uri.parse(launch.origin), Bundle.EMPTY) != true) {
                            endWith("The browser could not open a channel to this website.")
                        }
                    }
                }
            }

            override fun onMessageChannelReady(extras: Bundle?) {
                if (running !== this@Connection || !channelRequested) return
                val checked = session ?: return
                val hello = handoff.browserReady(checked, launch.origin) ?: return
                if (!post(hello)) endWith("The website connection channel closed.")
            }

            override fun onPostMessage(message: String, extras: Bundle?) {
                if (running !== this@Connection) return
                val checked = session ?: return
                val request = handoff.receive(checked, message)
                if (request != null) {
                    state.value = WebsiteConnectionState.Ready(request)
                    expireAfter((expires - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                } else if (!handoff.isOpen()) {
                    close()
                }
            }
        }

        fun begin() {
            binding = runCatching { CustomTabsClient.bindCustomTabsService(activity, browserPackage, this) }
                .getOrDefault(false)
            if (binding) expireAfter(45_000L)
            else endWith("The verified browser is unavailable.")
        }

        override fun onCustomTabsServiceConnected(name: ComponentName, client: CustomTabsClient) {
            if (running !== this || session != null) return
            if (name.packageName != browserPackage || !browserMatches()) {
                endWith("The browser identity could not be verified.")
                return
            }
            client.warmup(0L)
            session = client.newSession(callback)
            if (session?.validateRelationship(CustomTabsService.RELATION_USE_AS_ORIGIN, source, Bundle.EMPTY) != true) {
                endWith("The browser did not accept the wallet app association check.")
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            if (running === this) endWith("The browser connection ended.")
        }

        private fun showTab() {
            val checked = session ?: return
            val opened = runCatching {
                val tab = CustomTabsIntent.Builder(checked)
                    .setShowTitle(true)
                    .setActionButton(reviewIcon(), "Review in Zigs", reviewAction(), false)
                    .build()
                tab.intent.setPackage(browserPackage).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                launched = true
                tab.launchUrl(activity, Uri.parse(launch.tabUrl().toString()))
            }.isSuccess
            if (!opened) endWith("The browser could not open the website connection.")
        }

        fun post(message: String): Boolean = session?.postMessage(message, Bundle.EMPTY) == CustomTabsService.RESULT_SUCCESS

        private fun expireAfter(milliseconds: Long) {
            deadline?.cancel()
            deadline = activity.lifecycleScope.launch {
                delay(milliseconds)
                if (running === this@Connection) {
                    if (state.value is WebsiteConnectionState.SettingUpWallet) {
                        close()
                        return@launch
                    }
                    val detail = if (state.value is WebsiteConnectionState.WaitingForPayment)
                        "The website stopped waiting. Check this payment in Approvals and Activity."
                    else "The website connection timed out. Start it again from the website."
                    endWith(detail)
                }
            }
        }

        fun release() {
            deadline?.cancel()
            paymentWatch?.cancel()
            handoff.close()
            session = null
            if (binding) {
                binding = false
                runCatching { activity.unbindService(this) }
            }
        }
    }
}
