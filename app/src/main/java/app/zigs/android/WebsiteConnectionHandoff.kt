package app.zigs.android

import android.net.Uri
import java.net.URI
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

private const val websiteProtocol = "zigs-android-site-v1"
private const val websiteSessionMillis = 15 * 60_000L
private val websiteToken = Regex("[A-Za-z0-9_-]{43}")

// This only selects the tab the app asks the browser to open. It carries no authorization.
internal class WebsiteConnectionLaunch private constructor(val document: HttpUrl, val ticket: String) {
    val origin: String get() = document.originText()

    fun tabUrl(): HttpUrl = document.newBuilder().fragment("zigs-site=$ticket").build()

    companion object {
        fun read(uri: Uri): WebsiteConnectionLaunch? {
            if (uri.scheme != "zigs" || uri.encodedAuthority != "site" || uri.encodedPath != "/connect" ||
                uri.fragment != null || (uri.encodedQuery?.length ?: 0) !in 1..4600) return null
            val fields = uri.encodedQuery?.split('&') ?: return null
            if (fields.size != 2 || uri.queryParameterNames != setOf("ticket", "url")) return null
            val ticket = uri.getQueryParameter("ticket")?.takeIf(websiteToken::matches) ?: return null
            val raw = uri.getQueryParameter("url") ?: return null
            val parsed = canonicalWebsiteUrl(raw) ?: return null
            if (parsed.query != null || parsed.fragment != null) return null
            return WebsiteConnectionLaunch(parsed, ticket)
        }
    }
}

private fun canonicalWebsiteUrl(raw: String): HttpUrl? {
    if (raw.length !in 10..1200 || raw.any { it <= ' ' || it.code >= 127 || it == '\\' }) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    val parsed = raw.toHttpUrlOrNull() ?: return null
    return parsed.takeIf { uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null &&
        parsed.isHttps && parsed.toString() == raw && !parsed.host.endsWith('.') }
}

private fun HttpUrl.originText(): String = newBuilder().encodedPath("/").query(null).fragment(null).build()
    .toString().removeSuffix("/")

internal fun isWebsiteOrigin(value: String): Boolean = canonicalWebsiteUrl("$value/")?.originText() == value

internal enum class WebsiteRequestMethod { Connect, Disconnect, PrepareTransfer, SignAndSend }

internal class WebsiteConnectionRequest internal constructor(
    val origin: String, val method: WebsiteRequestMethod = WebsiteRequestMethod.Connect,
    val account: String? = null,
    val transfer: SolanaPaymentInput? = null,
    val transaction: String? = null,
)

internal class WebsiteWalletSetup(val origin: String, val rules: WalletRules)

internal class WebsiteConnectionReview internal constructor(
    internal val request: WebsiteConnectionRequest, internal val walletId: String, val address: String,
) {
    val origin: String get() = request.origin
    val method: WebsiteRequestMethod get() = request.method
}

internal data class WebsitePaymentReview(
    val connection: WebsiteConnectionReview, val draft: SolanaDraft, val grant: WebsiteGrant,
)

/** One connection review, tied to the exact browser document that accepted the target-origin channel. */
internal class WebsiteConnectionHandoff(
    private val launch: WebsiteConnectionLaunch,
    private val monotonicMillis: () -> Long,
) {
    private val expires = monotonicMillis() + websiteSessionMillis
    private val challenge = randomBytes(32).base64Url()
    private var browser: Any? = null
    private var active: WebsiteConnectionRequest? = null
    private var closed = false

    // The transport supplies the identity of its verified CustomTabsSession and the actual channel target.
    // Never call this with an origin supplied in an intent or a message body.
    @Synchronized
    fun browserReady(session: Any, verifiedTarget: String): String? {
        if (!live() || browser != null || verifiedTarget != launch.origin) return null
        browser = session
        return envelope("hello").toString()
    }

    @Synchronized
    fun receive(session: Any, payload: String): WebsiteConnectionRequest? {
        if (!live() || browser !== session || payload.length > 6200) return null
        val message = parseWebsiteMessage(payload) ?: return null
        val shared = setOf("protocol", "type", "ticket", "challenge")
        if (message.opt("protocol") != websiteProtocol || message.opt("ticket") != launch.ticket ||
            message.opt("challenge") != challenge) return null
        if (message.opt("type") == "cancel" && message.keys().asSequence().toSet() == shared) {
            close()
            return null
        }
        val params = message.optJSONObject("params") ?: return null
        if (active != null || message.keys().asSequence().toSet() != shared + setOf("method", "params") ||
            message.opt("type") != "request") return null
        val accepted = when (message.opt("method")) {
            "connect" -> if (params.length() == 1 && params.opt("silent") == false)
                WebsiteConnectionRequest(launch.origin) else return null
            "disconnect" -> {
                if (params.length() != 1) return null
                val account = params.text("account")?.takeIf(::isWebsiteSolanaAddress) ?: return null
                WebsiteConnectionRequest(launch.origin, WebsiteRequestMethod.Disconnect, account)
            }
            "prepareTransfer", "signAndSendTransaction" -> paymentRequest(message.getString("method"), params)
                ?: return null
            else -> return null
        }
        return accepted.also { active = it }
    }

    private fun paymentRequest(method: String, params: JSONObject): WebsiteConnectionRequest? {
        if (params.opt("chain") != websiteSolanaChain) return null
        val account = params.text("account")?.takeIf(::isWebsiteSolanaAddress) ?: return null
        if (method == "prepareTransfer") {
            if (params.length() != 5) return null
            val transfer = params.websiteTransferInput() ?: return null
            return WebsiteConnectionRequest(launch.origin, WebsiteRequestMethod.PrepareTransfer, account, transfer)
        }
        if (params.length() != 3) return null
        val transaction = params.text("transaction")?.takeIf(::isWebsiteTransaction) ?: return null
        return WebsiteConnectionRequest(launch.origin, WebsiteRequestMethod.SignAndSend, account, transaction = transaction)
    }

    @Synchronized
    fun review(request: WebsiteConnectionRequest, page: WalletPage): WebsiteConnectionReview? {
        if (!live() || request !== active || !page.websiteAccess.allows(request.origin)) return null
        val group = page.walletGroup ?: return null
        val address = page.websiteAccount() ?: return null
        if (request.account != null && request.account != address) return null
        return WebsiteConnectionReview(request, group, address)
    }

    @Synchronized
    fun canCreateWallet(request: WebsiteConnectionRequest): Boolean =
        live() && request === active && request.method == WebsiteRequestMethod.Connect

    @Synchronized
    fun approve(review: WebsiteConnectionReview, page: WalletPage): String? {
        if (!canApprove(review, page)) return null
        val result = when (review.method) {
            WebsiteRequestMethod.Connect -> doc("accounts" to JSONArray(listOf(doc("address" to review.address))))
            WebsiteRequestMethod.Disconnect -> JSONObject()
            else -> return null
        }
        return envelope("response").put("result", result)
            .toString().also { close() }
    }

    @Synchronized
    fun paymentResult(review: WebsiteConnectionReview, page: WalletPage, result: JSONObject): String? {
        if (review.method !in setOf(WebsiteRequestMethod.PrepareTransfer, WebsiteRequestMethod.SignAndSend) ||
            !canApprove(review, page)) return null
        return envelope("response").put("result", result).toString().also { close() }
    }

    @Synchronized
    fun canApprove(review: WebsiteConnectionReview, page: WalletPage): Boolean =
        live() && review.request === active && page.matchesWebsiteReview(review)

    @Synchronized
    fun reject(request: WebsiteConnectionRequest, detail: String? = null): String? {
        if (!live() || request !== active) return null
        val error = if (detail == null) doc("code" to 4001, "message" to "The website request was closed.")
            else doc("code" to 4100, "message" to detail)
        return envelope("response").put("error", error)
            .toString().also { close() }
    }

    @Synchronized
    fun browserClosed(session: Any) {
        if (browser === session) close()
    }

    @Synchronized
    fun isOpen(): Boolean = live()

    @Synchronized
    fun close() {
        closed = true
        active = null
        browser = null
    }

    private fun live(): Boolean {
        if (monotonicMillis() >= expires) close()
        return !closed
    }

    private fun envelope(type: String) =
        doc("protocol" to websiteProtocol, "type" to type, "ticket" to launch.ticket, "challenge" to challenge)
}

internal fun WalletPage.matchesWebsiteReview(review: WebsiteConnectionReview): Boolean =
    walletGroup == review.walletId && websiteAccount() == review.address && websiteAccess.allows(review.origin) &&
        (review.request.account == null || review.request.account == review.address)

internal fun WalletPage.websiteAccount(): String? {
    if (!started || loading || protection == DeviceProtection.Locked || setup.title != "Wallet ready" ||
        rules.network != WalletNetwork.Mainnet || solanaMode != SolanaSetupMode.Public ||
        pairedZcash || fileSetup != null || setupCompletionPending || walletSigningSeat == null) return null
    return publicSolana?.identity?.address
}

private fun parseWebsiteMessage(payload: String): JSONObject? = runCatching {
    val reader = JSONTokener(payload)
    val result = reader.nextValue() as? JSONObject ?: return null
    result.takeIf { reader.nextClean() == 0.toChar() }
}.getOrNull()
