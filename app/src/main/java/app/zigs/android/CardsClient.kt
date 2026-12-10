package app.zigs.android

import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeFormatterBuilder
import java.util.concurrent.TimeUnit
import okhttp3.CacheControl
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal enum class CardsAvailability { Reading, Disabled, Unavailable, Enabled }

internal data class CardsAccount(val payer: String?, val issuerConnected: Boolean, val order: CardsOrderSummary?)
internal data class CardsPage(
    val availability: CardsAvailability = CardsAvailability.Reading,
    val account: CardsAccount? = null, val backupVerified: Boolean = false, val error: String? = null,
    val funding: CardsFunding? = null, val review: CardsReview? = null, val pending: CardsPending? = null,
    val inventory: CardsInventory? = null, val balance: CardsBalance? = null, val observation: CardsObservation? = null,
    val submitting: Boolean = false,
)

internal data class CardsPending(val payer: String, val orderId: String, val valueCents: Long)

internal class CardsServiceError(val status: Int, message: String, private val code: String? = null) : IOException(message) {
    val issuerExpired get() = status == 409 && code == "issuer_connection_required"
    val refusedBeforePayment get() = (status == 401 && code == "unauthenticated") ||
        (status == 403 && code in setOf("invalid_origin", "ineligible")) ||
        (status == 409 && code in setOf("review_required", "insufficient_usdc", "issuer_connection_required"))
}

internal class CardsClient(client: OkHttpClient, private val base: HttpUrl = production,
    private val now: () -> Long = ::nowMillis) {
    private val origin = base.toString().removeSuffix("/")
    private val http = client.newBuilder().callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    private var session: OwnerSession? = null
    private var configuration: CardsConfiguration? = null
    private var reviewed: CardsReview? = null

    init {
        require((base == production || base.host in setOf("127.0.0.1", "localhost")) && base.encodedPath == "/" &&
            base.query == null && base.fragment == null && base.username.isEmpty() && base.password.isEmpty())
    }

    fun clearSession() {
        session = null
        reviewed = null
    }

    fun closeReview() { reviewed = null }

    fun availability(): CardsAvailability {
        configuration = null
        reviewed = null
        val result = request("config")
        if (result.text("product") != "usa_prepaid_card" || result.text("network") != "solana:mainnet") {
            return CardsAvailability.Unavailable
        }
        return when (result.opt("enabled")) {
            true -> {
                configuration = CardsConfiguration(addresses(result, "payees"), addresses(result, "feePayers"))
                CardsAvailability.Enabled
            }
            false -> CardsAvailability.Disabled
            else -> CardsAvailability.Unavailable
        }
    }

    fun signIn(identity: CardsIdentity): CardsAccount {
        clearSession()
        val challenge = request("session/challenge", doc("ownerPubkey" to identity.payer))
        val nonce = challenge.getString("nonce").takeIf(challengeToken::matches) ?: rejected()
        val nonceId = challenge.getString("nonceId").takeIf(nonceIdPattern::matches) ?: rejected()
        val expires = expiry(challenge, 305_000)
        val message = "Zigs Cards session sign-in\nOrigin: $origin\nAccount: ${identity.payer}\n" +
            "Nonce: $nonceId\nExpires: ${utc.format(Instant.ofEpochMilli(expires))}"
        if (challenge.text("message") != message) rejected()
        request("session/verify", doc("ownerPubkey" to identity.payer, "nonce" to nonce,
            "signature" to identity.sign(message).hex()), owner = identity.ownerId)
        return account(identity)
    }

    fun account(identity: CardsIdentity): CardsAccount {
        requireAuthenticated(identity)
        val result = request("pilot")
        val payer = if (result.has("payer") && result.isNull("payer")) null
            else result.text("payer")?.takeIf { it == identity.payer } ?: rejected()
        val linked = result.opt("issuerConnected") as? Boolean ?: rejected()
        val order = if (result.isNull("order")) null else checkCardsOrder(result.getJSONObject("order"), identity.payer)
        if (payer == null && (linked || order != null)) rejected()
        return CardsAccount(payer, linked, order)
    }

    fun link(identity: CardsIdentity): CardsAccount {
        requireAuthenticated(identity)
        require(identity.backupVerified) { "Verify your card wallet backup before linking the account." }
        val challenge = request("pilot/account/link/begin", doc("payer" to identity.payer))
        val binding = challenge.getString("binding").takeIf(linkToken::matches) ?: rejected()
        val nonce = challenge.getString("nonce").takeIf(linkToken::matches) ?: rejected()
        val expires = expiry(challenge, 305_000)
        if (challenge.text("audience") != origin || challenge.text("payer") != identity.payer) rejected()
        val terms = JSONArray(listOf("zigs-card-account-link-v1", origin, binding, identity.payer, nonce, expires))
            .toString().replace("\\/", "/")
        val result = request("pilot/account/link/finish", doc("nonce" to nonce,
            "signature" to identity.sign(terms).base64Url()))
        if (result.text("payer") != identity.payer || (result.whole("linkedAt") ?: 0) <= 0) rejected()
        return account(identity)
    }

    fun connectIssuer(identity: CardsIdentity): CardsAccount {
        requireAuthenticated(identity)
        require(identity.backupVerified) { "Verify your card wallet backup before activating your card account." }
        val result = request("pilot/issuer/connect/begin", JSONObject())
        val challenge = result.getJSONObject("challenge")
        val info = challenge.getJSONObject("info")
        val expiry = expiry(result, 305_000)
        val hasSolana = challenge.getJSONArray("supportedChains").let { chains ->
            (0 until chains.length()).any { i -> chains.optJSONObject(i)?.let {
                it.text("chainId") == solanaMainnet && it.text("type") == "ed25519"
            } == true }
        }
        if (!hasSolana || !validIssuerFields(info, expiry)) rejected()
        val message = "laso.finance wants you to sign in with your Solana account:\n${identity.payer}\n\n" +
            "$issuerStatement\n\nURI: $issuerUri\nVersion: 1\nChain ID: ${solanaMainnet.removePrefix("solana:")}\n" +
            "Nonce: ${info.getString("nonce")}\nIssued At: ${info.getString("issuedAt")}\n" +
            "Expiration Time: ${info.getString("expirationTime")}\nResources:\n- $issuerUri"
        val proof = info.copyDoc().put("address", identity.payer).put("chainId", solanaMainnet)
            .put("type", "ed25519").put("signature", NearBase58.encode(identity.sign(message)))
        val finished = request("pilot/issuer/connect/finish", doc("header" to proof.toString().encodeToByteArray().base64()))
        if (finished.opt("issuerConnected") != true || (finished.whole("expiresAt") ?: 0) <= now()) rejected()
        return account(identity)
    }

    fun quote(identity: CardsIdentity, cents: Long): CardsQuote {
        requirePurchaseAccount(identity)
        require(cents in cardCents) { "Choose a card value between $5 and $1,000." }
        reviewed = null
        val result = request("pilot/orders", doc("faceCents" to cents))
        return if (result.text("state") == "needsUsdc") CardsQuote(funding = checkCardsFunding(result, identity.payer, cents))
        else CardsQuote(order = checkCardsOrder(result.getJSONObject("order"), identity.payer, value = cents))
    }

    fun reviewOrder(identity: CardsIdentity, order: CardsOrderSummary): CardsReview {
        val policy = requirePurchaseAccount(identity)
        require(order.state.prePayment) { "Check this card order’s current status." }
        reviewed = null
        val result = request(orderPath(order.id) + "/review", JSONObject())
        return checkCardsReview(result, order, identity.payer, policy.payees, policy.feePayers, now()).also { reviewed = it }
    }

    fun submit(identity: CardsIdentity, review: CardsReview, savePending: (CardsPending) -> Unit): CardsOrderSummary {
        val policy = requirePurchaseAccount(identity)
        require(reviewed === review && review.payTo in policy.payees && review.feePayer in policy.feePayers) {
            "Review the current USDC payment again."
        }
        reviewed = null
        checkApprovalExpiry(review)
        val blockhash = review.recentBlockhash ?: checkedCardsKey(request("blockhash"), "blockhash")
        val envelope = buildCardsPayment(identity, review, blockhash)
        checkApprovalExpiry(review)
        savePending(CardsPending(identity.payer, review.order.id, review.order.valueCents))
        checkApprovalExpiry(review)
        val result = request(orderPath(review.order.id) + "/submit", doc("challengeId" to review.challengeId, "envelope" to envelope))
        return readOutcome(result, identity, review.order.id, review.order.valueCents).order.also {
            if (!it.state.canCheck && it.state != CardOrderState.Credit) rejected()
        }
    }

    fun readOrder(identity: CardsIdentity, pending: CardsPending): CardsOrderSummary {
        requireAuthenticated(identity)
        require(pending.payer == identity.payer)
        return readOutcome(request(orderPath(pending.orderId)), identity, pending.orderId, pending.valueCents).order
    }

    fun reconcile(identity: CardsIdentity, id: String, cents: Long): CardsOutcome {
        requireAuthenticated(identity)
        return readOutcome(request(orderPath(id) + "/reconcile", JSONObject()), identity, id, cents)
    }

    fun cancel(identity: CardsIdentity, id: String, cents: Long): CardsOrderSummary {
        requireAuthenticated(identity)
        reviewed = null
        val result = readOutcome(request(orderPath(id) + "/cancel", JSONObject()), identity, id, cents)
        return result.order.also { if (it.state != CardOrderState.Cancelled) rejected() }
    }

    fun inventory(identity: CardsIdentity, cursor: String? = null): CardsInventory {
        requireAuthenticated(identity)
        val path = if (cursor == null) "pilot/cards" else "pilot/cards/before/" + reference(cursor)
        return checkCardsInventory(request(path)).also { if (cursor == it.cursor && cursor != null) rejected() }
    }

    fun balance(identity: CardsIdentity, orderId: String): CardsBalance {
        requireAuthenticated(identity)
        return checkCardsBalance(request("pilot/cards/" + reference(orderId)), orderId)
    }

    private fun readOutcome(result: JSONObject, identity: CardsIdentity, id: String, cents: Long): CardsOutcome {
        val order = checkCardsOrder(result.getJSONObject("order"), identity.payer, id, cents)
        val chain = if (result.isNull("chainPayment")) null else result.getJSONObject("chainPayment")
        val observation = chain?.let {
            if (order.state != CardOrderState.Uncertain) rejected()
            val tx = it.getString("signature")
            NearBase58.decode(tx, 64)
            CardsObservation(tx, it.whole("slot")?.takeIf { slot -> slot > 0 } ?: rejected())
        }
        return CardsOutcome(order, observation)
    }

    private fun requirePurchaseAccount(identity: CardsIdentity): CardsConfiguration {
        requireAuthenticated(identity)
        require(identity.backupVerified) { "Verify your card wallet backup first." }
        return configuration ?: throw WalletFlowError("Check Cards availability first.")
    }

    private fun checkApprovalExpiry(review: CardsReview) {
        if (now() >= review.validUntil) throw CardsServiceError(409, "This card payment quote expired.", "review_required")
    }

    private fun addresses(result: JSONObject, field: String): Set<String> {
        val items = result.getJSONArray(field)
        if (items.length() !in 1..100) rejected()
        return (0 until items.length()).map { position ->
            items.getString(position).also { NearBase58.decode(it, 32) }
        }.toSet()
    }

    private fun orderPath(id: String) = "pilot/orders/" + reference(id)
    private fun reference(id: String) = id.takeIf(cardReference::matches)?.replace(":", "%3A") ?: rejected()

    private fun validIssuerFields(info: JSONObject, deadline: Long): Boolean {
        if (info.keys().asSequence().toSet() != issuerFields || info.text("domain") != "laso.finance" ||
            info.text("uri") != issuerUri || info.text("version") != "1" || info.text("statement") != issuerStatement ||
            info.text("nonce")?.let(issuerNonce::matches) != true) return false
        val resources = info.optJSONArray("resources") ?: return false
        if (resources.length() != 1 || resources.opt(0) != issuerUri) return false
        val issued = issuerTime(info.text("issuedAt")) ?: return false
        val expires = issuerTime(info.text("expirationTime")) ?: return false
        val at = now()
        return issued <= at + 5_000 && expires > at && expires - issued in 1..300_000 && deadline == expires
    }

    private fun issuerTime(text: String?): Long? = text?.takeIf(timestamp::matches)?.let {
        runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
    }

    private fun expiry(result: JSONObject, maximum: Long): Long {
        val expires = result.whole("expiresAt") ?: rejected()
        val at = now()
        if (expires <= at || expires > at + maximum) rejected()
        return expires
    }

    private fun request(path: String, body: JSONObject? = null, owner: String? = null): JSONObject {
        val url = base.resolve("api/cards/$path") ?: rejected()
        val request = Request.Builder().url(url).header("Accept", "application/json")
            .cacheControl(CacheControl.Builder().noStore().build())
        if (body != null) request.header("Origin", origin).post(body.toString().toRequestBody(json))
        session?.cookie?.takeIf { (path.startsWith("pilot") || path == "blockhash") && it.matches(url) && it.expiresAt > now() }
            ?.let { request.header("Cookie", "${it.name}=${it.value}") }
        return http.newCall(request.build()).execute().use { response ->
            val payload = response.body ?: rejected()
            if (payload.contentType()?.subtype != "json" || payload.contentLength() > responseLimit) rejected()
            val bytes = payload.byteStream().readNBytes(responseLimit + 1)
            if (bytes.size > responseLimit) rejected()
            val result = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
            if (!response.isSuccessful) throw responseError(response.code, result.text("error"))
            if (owner != null) {
                val cookie = Cookie.parseAll(url, response.headers).singleOrNull { it.name == sessionName } ?: rejected()
                if (result.text("ownerId") != owner || !cookie.httpOnly || cookie.path != "/api/cards" ||
                    !cookie.hostOnly || cookie.secure != base.isHttps || cookie.expiresAt <= now()) rejected()
                session = OwnerSession(owner, cookie)
            }
            result
        }
    }

    private fun requireAuthenticated(identity: CardsIdentity) {
        val active = session
        if (active == null || active.ownerId != identity.ownerId || active.cookie.expiresAt <= now()) {
            throw CardsServiceError(401, "Sign in to your Cards account to continue.")
        }
    }

    private fun responseError(status: Int, code: String?): CardsServiceError {
        if (status == 401) clearSession()
        val message = when (code) {
            "insufficient_usdc" -> "The card account needs more USDC. Check the balance before reviewing the payment."
            "review_required" -> "Review the current USDC payment again."
            "issuer_connection_required" -> "Reconnect your card account to continue."
            "order_locked" -> "Check the existing card order before starting another."
            else -> null
        }
        return CardsServiceError(status, message ?: when (status) {
            401 -> "Sign in to your Cards account to continue."
            403 -> "This account does not have access to Cards."
            429 -> "Cards requests are temporarily limited. Try again shortly."
            else -> "Cards could not complete the request. Try again."
        }, code)
    }

    private fun rejected(): Nothing = throw WalletFlowError("The Cards response could not be verified.")

    private class OwnerSession(val ownerId: String, val cookie: Cookie)
    private class CardsConfiguration(val payees: Set<String>, val feePayers: Set<String>)

    companion object {
        private val production = "https://app.zigs.app/".toHttpUrl()
        private val json = "application/json".toMediaType()
        private val utc = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
        private val nonceIdPattern = Regex("[a-f0-9]{32}")
        private val challengeToken = Regex("[A-Za-z0-9_-]{1,2048}\\.[A-Za-z0-9_-]{43}")
        private val linkToken = Regex("[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]")
        private val issuerNonce = Regex("[a-zA-Z0-9]{8,128}")
        private val timestamp = Regex("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d(?:\\.\\d{1,3})?Z")
        private val issuerFields = setOf("domain", "uri", "version", "nonce", "issuedAt", "expirationTime", "statement", "resources")
        private const val responseLimit = 24 * 1024
        private const val sessionName = "zigs_cards_sid"
        private const val issuerUri = "https://laso.finance/auth"
        private const val issuerStatement = "Sign in to Laso Finance"
        private const val solanaMainnet = "solana:5eykt4UsFv8P8NJdTREpY1vzqKqZKvdp"
    }
}
