package app.zigs.android

import android.os.SystemClock
import java.io.IOException
import java.net.Proxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject

internal fun torWalletPage(path: String): Boolean = path == "/tor-wallet" || path == "/tor-wallet/"

internal fun torRelayOrigin(raw: String): HttpUrl {
    val url = endpoint(raw)
    require(url.port == 443 && (url.encodedPath == "/" || torWalletPage(url.encodedPath)) &&
        WalletNetwork.entries.none { url.host == endpoint(it.defaultChain).host }) {
        "Enter the HTTPS address of the dedicated Tor wallet relay."
    }
    return url.newBuilder().encodedPath("/").build()
}

internal class TorWalletRoute(
    client: OkHttpClient, val relay: HttpUrl, val mode: TorWalletMode = TorWalletMode.Testnet,
    private val isOpen: () -> Boolean,
) {
    private val chain = endpoint(mode.network.defaultChain)
    val active: Boolean get() = isOpen()

    init {
        require(client.proxy?.type() == Proxy.Type.SOCKS && !client.followRedirects && !client.followSslRedirects &&
            !client.retryOnConnectionFailure)
        require(relay.isHttps && relay.port == 443 && relay.encodedPath == "/" && relay.query == null &&
            relay.fragment == null && relay.username.isEmpty() && relay.password.isEmpty() && relay.host != chain.host) {
            "Enter the HTTPS address of the dedicated Tor wallet relay."
        }
    }

    val walletClient: OkHttpClient = client.newBuilder().addInterceptor { exchange ->
        val request = exchange.request()
        if (!isOpen()) throw IOException("Reconnect the Tor wallet to continue.")
        if (!allows(request)) throw IOException("This service is unavailable in the Tor wallet.")
        exchange.proceed(request)
    }.build()

    internal fun allows(request: Request): Boolean {
        val url = request.url
        if (!url.isHttps || url.port != 443 || url.query != null || url.fragment != null ||
            url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        if (url.host == relay.host && url.encodedPath == readyPath) {
            return mode == TorWalletMode.MainnetSetup && request.method == "GET" &&
                request.header("X-Zigs-Wallet") == "1"
        }
        if (url.host == relay.host && url.encodedPath.startsWith(groupPath)) {
            return walletIdPattern.matches(url.encodedPath.removePrefix(groupPath)) &&
                request.method in groupMethods && request.header("X-Zigs-Wallet") == "1"
        }
        return url.host == chain.host && request.method == "POST" && url.encodedPath.startsWith(chainPath) &&
            url.encodedPath.removePrefix(chainPath) in (if (mode == TorWalletMode.MainnetSetup) setupChainMethods else chainMethods) &&
            request.header("X-Grpc-Web") == "1" && request.header("Authorization") == null
    }

    internal fun groupSocket(group: String, password: String, listener: WebSocketListener): TorGroupSocket {
        require(walletIdPattern.matches(group))
        val request = relayRequest(groupPath + group, password)
        return TorGroupSocket(walletClient, request, group, listener, setupOnly = mode == TorWalletMode.MainnetSetup)
    }

    fun verifySetupRelay(password: String) {
        require(mode == TorWalletMode.MainnetSetup && password.isNotBlank())
        val request = relayRequest(readyPath, password)
        walletClient.newCall(request).execute().use { reply ->
            val payload = reply.body?.byteStream()?.readNBytes(4097)
            if (!reply.isSuccessful || payload == null || payload.size > 4096) {
                throw WalletFlowError("The mainnet setup relay could not be verified.")
            }
            val readiness = JSONObject(payload.decodeToString(throwOnInvalidSequence = true))
            require(readiness.text("network") == "mainnet" && readiness.opt("setup") == true) {
                "The relay is not a mainnet setup service."
            }
        }
    }

    private fun relayRequest(path: String, password: String): Request {
        val request = Request.Builder().url(relay.newBuilder().encodedPath(path).build()).header("X-Zigs-Wallet", "1")
        if (password.isNotEmpty()) request.header("Authorization", "Basic " + "zigs:$password".encodeToByteArray().base64())
        return request.build()
    }

    private companion object {
        const val groupPath = "/api/tor-wallet/group/"
        const val readyPath = "/api/tor-wallet/ready"
        const val chainPath = "/cash.z.wallet.sdk.rpc.CompactTxStreamer/"
        val groupMethods = setOf("GET", "POST")
        val setupChainMethods = setOf("GetLightdInfo", "GetLatestBlock")
        val chainMethods = setOf("GetLightdInfo", "GetLatestBlock", "GetTreeState", "GetBlockRange", "GetTransaction",
            "GetMempoolTx", "GetAddressUtxos", "GetBlock", "SendTransaction")
    }
}

// WalletRelay consumes one ordered stream of snapshots, writes and replies. The Worker
// exposes the same records over HTTPS, without an upgraded socket or a payment endpoint.
internal class TorGroupSocket(
    private val client: OkHttpClient,
    private val groupRequest: Request,
    private val group: String,
    private val listener: WebSocketListener,
    private val setupOnly: Boolean,
) : WebSocket {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commands = Channel<String>(capacity = 32)
    private val gate = Any()
    private var stopped = false
    private var activeCall: Call? = null
    private val root = "groups/$group"

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start() {
        scope.launch {
            try {
                poll()
                var nextPoll = SystemClock.elapsedRealtime() + pollInterval
                while (true) {
                    val remaining = nextPoll - SystemClock.elapsedRealtime()
                    val text = if (remaining > 0) select<String?> {
                        commands.onReceive { it }
                        onTimeout(remaining) { null }
                    } else null
                    if (text == null) {
                        poll()
                        nextPoll = SystemClock.elapsedRealtime() + pollInterval
                    } else command(JSONObject(text))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                fail(error)
            }
        }
    }

    override fun request(): Request = groupRequest
    override fun queueSize(): Long = 0
    override fun send(bytes: ByteString): Boolean = false

    override fun send(text: String): Boolean = text.length <= maxCommandBytes && commands.trySend(text).isSuccess

    private suspend fun poll() {
        val snapshot = exchange(groupRequest)
        check(snapshot.whole("writeAuth") == 1L)
        val docs = snapshot.getJSONArray("docs")
        val versions = snapshot.getJSONObject("versions")
        if (setupOnly) check(docs.documents().all { torSetupDocument(root, it.getString("path")) } &&
            versions.keys().asSequence().all { torSetupDocument(root, it) })
        event(snapshot.put("type", "init"))
    }

    private suspend fun command(envelope: JSONObject) {
        val requestId = envelope.getInt("rid")
        envelope.remove("rid")
        require(validEnvelope(envelope)) { "This record is outside the Tor wallet." }
        val bytes = envelope.toString().encodeToByteArray()
        require(bytes.size <= maxCommandBytes) { "The wallet record is too large." }
        val reply = exchange(groupRequest.newBuilder().post(bytes.toRequestBody(json)).build())
        if (reply.opt("ok") == true) {
            reply.optJSONObject("doc")?.let { record ->
                if (setupOnly) check(torSetupDocument(root, record.getString("path")))
                event(record.put("type", "put"))
            }
        }
        val result = if (reply.opt("claimed") is Boolean) doc("claimed" to reply.getBoolean("claimed"))
            else reply.opt("result")
        event(doc("type" to "reply", "rid" to requestId, "ok" to (reply.opt("ok") == true), "result" to result))
    }

    private fun validEnvelope(envelope: JSONObject): Boolean {
        if (envelope.text("op") == "register-writer") return envelope.text("writeKey")?.matches(hexDigest) == true
        if (envelope.text("op") != "authorized") return false
        val command = envelope.text("body")?.let(::JSONObject) ?: return false
        if (command.text("op") == "claim-broadcast") return !setupOnly && command.text("token")?.matches(hexDigest) == true
        if (command.text("op") !in documentCommands) return false
        val path = command.text("path") ?: return false
        return if (setupOnly) torSetupDocument(root, path) else path == root || path.startsWith("$root/")
    }

    private suspend fun exchange(request: Request): JSONObject = runInterruptible {
        val call = synchronized(gate) {
            if (stopped) throw IOException("The Tor relay disconnected.")
            client.newCall(request).also { activeCall = it }
        }
        try {
            call.execute().use { reply ->
                if (!reply.isSuccessful) throw IOException("The Tor wallet relay is unavailable.")
                val body = reply.body?.byteStream()?.readNBytes(snapshotLimit + 1)
                if (body == null || body.size > snapshotLimit) throw IOException("The Tor relay response is too large.")
                JSONObject(body.decodeToString(throwOnInvalidSequence = true))
            }
        } finally {
            synchronized(gate) { activeCall = null }
        }
    }

    private fun event(message: JSONObject) = listener.onMessage(this, message.toString())

    private fun fail(error: Exception) {
        cancel()
        listener.onFailure(this, error, null)
    }

    override fun close(code: Int, reason: String?): Boolean {
        cancel()
        return true
    }

    override fun cancel() {
        synchronized(gate) {
            stopped = true
            activeCall?.cancel()
        }
        commands.cancel()
        scope.cancel()
    }

    private companion object {
        val json = "application/json".toMediaType()
        val hexDigest = Regex("[a-f0-9]{64}")
        val documentCommands = setOf("set", "update", "acquire")
        const val pollInterval = 3_500L
        const val maxCommandBytes = 300_000
        const val snapshotLimit = 16 * 1024 * 1024
    }
}
