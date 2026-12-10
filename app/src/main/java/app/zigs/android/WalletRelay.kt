package app.zigs.android

import java.io.Closeable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

internal class WalletFlowError(message: String) : IllegalStateException(message)

internal class WalletRelay(
    private val client: OkHttpClient,
    private val endpoint: HttpUrl,
    private val group: String,
    private val secret: String,
    private val password: String,
    private val tor: TorWalletRoute? = null,
) : Closeable {
    private val writeKey = RelayAuth.credential(secret)
    private val root = "groups/$group"
    private val mutex = Any()
    private val pending = mutableMapOf<Int, CompletableDeferred<JSONObject>>()
    private val mutableReady = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = mutableReady
    private var socket: WebSocket? = null
    private var requestId = 0
    private var registeredSocket: WebSocket? = null
    private var protectedExecutionObserved = false
    private var versions = emptyMap<String, Long>()
    private var records = emptyMap<String, JSONObject>()
    private var snapshotRevision = 0L

    fun privateSolanaProvider(mode: SolanaSetupMode): HttpUrl {
        require(mode.isPrivate)
        val mainnet = mode == SolanaSetupMode.PrivateMainnet
        val host = if (mainnet) "mainnet.helius-rpc.com" else "devnet.helius-rpc.com"
        val path = if (mainnet) "/sol/config-mainnet.json" else "/sol/config.json"
        val url = endpoint.newBuilder().encodedPath(path).query(null).build()
        val request = Request.Builder().url(url).apply { addGate(this) }.build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw WalletFlowError("Private Solana balance sync is unavailable on this connection.")
            val body = response.body?.byteStream()?.readNBytes(8_193)
            if (body == null || body.size > 8_192) throw WalletFlowError("The Solana service configuration was unreadable.")
            val provider = JSONObject(body.decodeToString()).text("rpcUrl")?.toHttpUrlOrNull()
            require(provider != null && provider.isHttps && provider.host == host && provider.port == 443 &&
                provider.username.isEmpty() && provider.password.isEmpty() && provider.fragment == null) {
                "The configured Solana service did not match the wallet’s network."
            }
            provider
        }
    }

    private fun addGate(request: Request.Builder) {
        if (password.isNotEmpty()) request.header("Authorization", "Basic " + "zigs:$password".encodeToByteArray().base64())
    }

    fun swapQuotes() = SwapQuotes(client, endpoint, ::addGate)

    fun zcashNames() = ZcashNames(client, endpoint, ::addGate)

    fun connect() {
        synchronized(mutex) {
            if (socket != null) return
            if (tor != null) {
                require(endpoint == tor.relay) { "The wallet uses a different Tor relay." }
                val peer = tor.groupSocket(group, password, Listener())
                socket = peer
                peer.start()
                return
            }
            val url = endpoint.newBuilder().encodedPath("/ws").query(null)
                .addQueryParameter("g", group).build()
            val request = Request.Builder().url(url).apply { addGate(this) }.build()
            socket = client.newWebSocket(request, Listener())
        }
    }

    private inner class Listener : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            synchronized(mutex) {
                if (webSocket !== socket) return
                try {
                    accept(JSONObject(text))
                } catch (_: Exception) {
                    webSocket.cancel()
                    disconnected(webSocket)
                }
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            synchronized(mutex) { disconnected(webSocket) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            synchronized(mutex) { disconnected(webSocket) }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            synchronized(mutex) { disconnected(webSocket) }
        }
    }

    private fun accept(message: JSONObject) {
        val type = message.text("type")
        if (type in setOf("init", "reply") && message.whole("executionRelay") == 1L) {
            protectedExecutionObserved = true
        }
        when (type) {
            "init" -> acceptSnapshot(message)
            "put" -> acceptUpdate(message)
            "reply" -> pending.remove(message.getInt("rid"))?.complete(message)
        }
    }

    fun protectedSolanaExecution(): Boolean = synchronized(mutex) {
        if (protectedExecutionObserved) return@synchronized true
        check(mutableReady.value) { "Waiting for the wallet relay." }
        false
    }

    private fun acceptSnapshot(message: JSONObject) {
        check(message.whole("writeAuth") == 1L)
        val rawVersions = message.optJSONObject("versions") ?: JSONObject()
        versions = rawVersions.keys().asSequence().filter(::isWalletPath).associateWith {
            rawVersions.getLong(it)
        }
        records = message.getJSONArray("docs").documents()
            .filter { isWalletPath(it.getString("path")) }
            .associate { it.getString("path") to it.getJSONObject("data") }
        snapshotRevision++
        mutableReady.value = true
    }

    private fun acceptUpdate(message: JSONObject) {
        val path = message.getString("path")
        if (!isWalletPath(path) || !mutableReady.value) return
        val version = message.whole("revision") ?: return
        if (version <= (versions[path] ?: 0L)) return
        versions = versions + (path to version)
        val data = message.optJSONObject("data")
        records = if (data == null) records - path else records + (path to data)
        snapshotRevision++
    }

    private fun isWalletPath(path: String) = path == root || path.startsWith("$root/")

    private fun disconnected(peer: WebSocket) {
        if (peer !== socket) return
        socket = null
        mutableReady.value = false
        registeredSocket = null
        versions = emptyMap()
        records = emptyMap()
        pending.values.forEach { it.completeExceptionally(WalletFlowError("The wallet relay disconnected.")) }
        pending.clear()
    }

    suspend fun awaitSnapshot() {
        connect()
        withTimeout(if (tor == null) 12_000 else 32_000) { ready.first { it } }
    }

    fun snapshotVersion(): Long? = synchronized(mutex) {
        snapshotRevision.takeIf { mutableReady.value }
    }

    fun snapshot(): Map<String, JSONObject> {
        val value = synchronized(mutex) {
            check(mutableReady.value) { "Waiting for the wallet relay." }
            records
        }
        return value.mapNotNull { (path, data) ->
            openRecord(path, data)?.let { path.removePrefix(root).removePrefix("/") to it }
        }.toMap()
    }

    fun observeRoot(): Pair<JSONObject?, Long> {
        val (sealed, revision) = synchronized(mutex) {
            check(mutableReady.value) { "Waiting for the wallet relay." }
            records[root] to (versions[root] ?: 0L)
        }
        val opened = sealed?.let { openRecord(root, it) ?: throw WalletFlowError("The wallet record could not be opened.") }
        return opened to revision
    }

    private fun openRecord(path: String, data: JSONObject): JSONObject? {
        val opened = JSONObject()
        for (field in data.keys()) {
            val ciphertext = data.text(field) ?: continue
            try {
                val payload = RustEngine.call("secretOpen", secret, "$path\n$field", ciphertext)
                opened.put(field, parseValue(payload))
            } catch (_: Exception) {
                // Ignore a field that does not authenticate at this path.
            }
        }
        return opened.takeIf { it.length() != 0 }
    }

    suspend fun write(relative: String, data: JSONObject, merge: Boolean = false, observedRevision: Long? = null) {
        val path = if (relative.isEmpty()) root else "$root/$relative"
        val sealed = JSONObject()
        for (field in data.keys()) {
            val value = org.json.JSONArray().put(data.get(field)).toString().drop(1).dropLast(1)
            sealed.put(field, RustEngine.call("secretSeal", secret, "$path\n$field", value))
        }
        val command = doc("op" to if (merge) "update" else "set", "path" to path, "data" to sealed)
        sendAuthorized(command, path, observedRevision)
    }

    suspend fun acquire(relative: String, ttlMillis: Int = 5_000, holder: String = randomBytes(16).hex()): Boolean {
        val path = if (relative.isEmpty()) root else "$root/$relative"
        val command = doc("op" to "acquire", "path" to path,
            "holder" to holder, "ttlMs" to ttlMillis)
        return sendAuthorized(command).optJSONObject("result")?.opt("acquired") == true
    }

    suspend fun claimTorSubmission(txid: String): Boolean {
        if (tor == null) return true
        val token = RelayAuth.torSubmissionToken(secret, group, txid)
        val reply = sendAuthorized(doc("op" to "claim-broadcast", "token" to token))
        return reply.optJSONObject("result")?.opt("claimed") as? Boolean
            ?: throw WalletFlowError("Submission status is unverified. Check the existing payment.")
    }

    private suspend fun sendAuthorized(command: JSONObject, revisionPath: String? = null, observedRevision: Long? = null): JSONObject {
        val peer = synchronized(mutex) {
            socket?.takeIf { mutableReady.value } ?: throw WalletFlowError("Waiting for the wallet relay.")
        }
        if (synchronized(mutex) { registeredSocket !== peer }) {
            transmit(peer, doc("op" to "register-writer", "writeKey" to writeKey.hex()))
            synchronized(mutex) { if (socket === peer) registeredSocket = peer }
        }
        if (revisionPath != null) {
            command.put("revision", observedRevision ?: synchronized(mutex) { versions[revisionPath] ?: 0L })
        }
        return transmit(peer, RelayAuth.authorize(group, writeKey, command))
    }

    private suspend fun transmit(peer: WebSocket, message: JSONObject): JSONObject {
        val answer = CompletableDeferred<JSONObject>()
        val id = synchronized(mutex) {
            check(socket === peer && mutableReady.value) { "The wallet relay disconnected." }
            ++requestId
            pending[requestId] = answer
            message.put("rid", requestId)
            requestId
        }
        try {
            if (!peer.send(message.toString())) throw WalletFlowError("The wallet relay disconnected.")
            val reply = withTimeout(if (tor == null) 10_000 else 55_000) { answer.await() }
            if (reply.opt("ok") != true) throw WalletFlowError("The wallet relay refused the change. Refresh and retry.")
            return reply
        } finally {
            synchronized(mutex) { pending.remove(id) }
        }
    }

    override fun close() {
        synchronized(mutex) {
            val peer = socket ?: return
            peer.cancel()
            disconnected(peer)
        }
    }

    private fun parseValue(payload: String): Any = org.json.JSONArray("[$payload]").let {
        check(it.length() == 1)
        it.get(0)
    }
}
