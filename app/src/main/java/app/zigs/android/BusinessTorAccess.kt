package app.zigs.android

import java.security.MessageDigest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

// The web Tor reader proves Business access with one signed GET. It carries the four
// Business signature headers only: no gate password, cookie, body or query.
private val businessTorHeaders = setOf("x-zigs-key", "x-zigs-time", "x-zigs-nonce", "x-zigs-signature")
private val businessTorPath = Regex("/api/business/[a-f0-9]{32}/access-count")
private val loopbackHost = Regex("localhost|.*\\.localhost|127\\..*|::1|\\[::1]", RegexOption.IGNORE_CASE)
private const val businessTorReplyLimit = 4096

internal class BusinessTorReadError(message: String) : IllegalStateException(message)

internal fun businessTorReaderOrigin(origin: String): HttpUrl? {
    val url = origin.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || loopbackHost.matches(url.host)) return null
    return url.newBuilder().encodedPath("/").query(null).fragment(null).build()
}

internal fun businessAccessCountRequest(origin: HttpUrl, identity: BusinessIdentity, scope: String,
    now: Long = nowMillis(), nonce: String = randomBytes(16).hex()): Request {
    require(businessIdPattern.matches(scope) && businessIdPattern.matches(nonce)) { "Invalid Business" }
    val url = origin.newBuilder().encodedPath("/api/business/$scope/access-count").query(null).fragment(null).build()
    val bodyHash = MessageDigest.getInstance("SHA-256").digest(JSONObject.quote("").encodeToByteArray()).hex()
    val signed = JSONArray().put("zigs-business-v1").put("GET").put(url.encodedPath).put(now).put(nonce).put(bodyHash)
    return Request.Builder().url(url).get()
        .header("x-zigs-key", identity.publicKey).header("x-zigs-time", now.toString())
        .header("x-zigs-nonce", nonce).header("x-zigs-signature", identity.sign(signed.toString().replace("\\/", "/")))
        .build()
}

internal fun businessTorReadable(request: Request): Boolean {
    val names = request.headers.names().map { it.lowercase() }.toSet()
    return request.method == "GET" && request.body == null && request.url.isHttps &&
        request.url.query == null && request.url.fragment == null &&
        businessTorPath.matches(request.url.encodedPath) && names == businessTorHeaders
}

internal fun readBusinessAccessCount(client: OkHttpClient, request: Request): Int {
    if (!businessTorReadable(request)) throw BusinessTorReadError("Zigs only reads Business access through Tor.")
    val reader = client.newBuilder().followRedirects(false).followSslRedirects(false).cache(null).build()
    return reader.newCall(request).execute().use(::businessAccessCount)
}

internal fun businessAccessCount(response: Response): Int {
    val raw = response.body?.byteStream()?.readNBytes(businessTorReplyLimit + 1)
    if (!response.isSuccessful) throw BusinessTorReadError(when (response.code) {
        401 -> "The signed read could not be verified. Try again from this treasury."
        403 -> "This Business identity no longer has access."
        404 -> "This service does not offer Business reads through Tor."
        429 -> "Too many requests. Wait a minute and try again."
        else -> "The service returned an unexpected result."
    })
    val body = raw?.takeIf { it.size <= businessTorReplyLimit }
        ?.let { runCatching { JSONObject(it.decodeToString(throwOnInvalidSequence = true)) }.getOrNull() }
    val count = body?.opt("assignedWalletCount")
    if (count !is Int || count < 0) {
        throw BusinessTorReadError("The service returned an unexpected result.")
    }
    return count
}
