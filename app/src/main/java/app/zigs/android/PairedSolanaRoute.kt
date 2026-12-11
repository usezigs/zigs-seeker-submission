package app.zigs.android

import java.io.Closeable
import java.io.IOException
import java.net.Proxy
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject

internal class PairedSolanaRoute(
    transport: OkHttpClient,
    providerKey: String,
    private val torActive: () -> Boolean,
) : Closeable {
    init {
        require(validKey(providerKey)) { "Enter a Solana provider key without spaces or other characters." }
        require(transport.proxy?.type() == Proxy.Type.SOCKS && !transport.followRedirects &&
            !transport.followSslRedirects && !transport.retryOnConnectionFailure)
    }

    @Volatile private var closed = false
    @Volatile var programsVerified = false
        private set
    private val scope = Interceptor { chain ->
        if (closed || !torActive()) throw IOException("Reconnect through Tor to use Private Solana.")
        val request = chain.request()
        val path = providerPath(request, programsVerified)
            ?: throw IOException("This request is outside the paired Solana connection.")
        val target = endpoint.newBuilder().encodedPath(path).addQueryParameter("api-key", providerKey).build()
        try {
            chain.proceed(request.newBuilder().url(target).build())
        } catch (_: IOException) {
            throw IOException("The Solana provider did not respond through Tor.")
        }
    }
    private val client = transport.newBuilder().dispatcher(Dispatcher())
        .apply { interceptors().add(0, scope) }.build()
    private val rpc = PublicSolanaRpc(client, endpoint)
    val history = PrivateSolanaHistory(client, endpoint, indexer = endpoint.newBuilder().encodedPath(indexPath).build())

    fun verify() {
        rpc.verifyGenesis(SolanaSetupMode.PrivateMainnet.config().getString("genesis"))
        history.verifyIndexer()
    }

    fun verifyPrograms() {
        programsVerified = false
        verifyProver()
        programsVerified = true
    }

    fun verifyProver() {
        rpc.verifyPrivateProver(SolanaSetupMode.PrivateMainnet)
    }

    suspend fun enableProving(device: SharedWallet, identity: PrivateSolanaIdentity) {
        require(device.pairedUpdatesOpen && identity.mode == SolanaSetupMode.PrivateMainnet)
        PrivateSolanaProvingSettings(device, identity).enable(rpc)
    }

    fun deposits(device: SharedWallet, identity: PrivateSolanaIdentity): PrivateSolanaDeposits {
        require(device.pairedUpdatesOpen && identity.mode == SolanaSetupMode.PrivateMainnet)
        return PrivateSolanaDeposits(device, identity, rpc, history)
    }

    fun approvals(device: SharedWallet, identity: PrivateSolanaIdentity): PrivateSolanaPayments {
        require(device.pairedUpdatesOpen && identity.mode == SolanaSetupMode.PrivateMainnet)
        require(!closed && torActive()) { "Reconnect Private Solana through Tor." }
        return PrivateSolanaPayments(device, identity) { rpc to history }
    }

    fun drafts(device: SharedWallet, identity: PrivateSolanaIdentity, prover: PrivateSolanaProver): PrivateSolanaDrafts {
        require(device.pairedUpdatesOpen && device.canWritePaymentRoot && identity.mode == SolanaSetupMode.PrivateMainnet) {
            "Device 1 requests payments for this wallet."
        }
        require(!closed && torActive()) { "Reconnect Private Solana through Tor." }
        return PrivateSolanaDrafts(device, identity, rpc, history, prover)
    }

    fun executions(device: SharedWallet, identity: PrivateSolanaIdentity, prover: PrivateSolanaProver): PrivateSolanaExecutions {
        require(device.pairedUpdatesOpen && identity.mode == SolanaSetupMode.PrivateMainnet)
        require(!closed && torActive()) { "Reconnect Private Solana through Tor." }
        return PrivateSolanaExecutions(device, identity, rpc, history, prover)
    }

    override fun close() {
        closed = true
        client.dispatcher.cancelAll()
    }

    companion object {
        private val endpoint = "https://mainnet.helius-rpc.com/".toHttpUrl()
        private val keyPattern = Regex("[A-Za-z0-9_-]{1,160}")
        private val chainReads = setOf("getGenesisHash", "getSlot", "getAccountInfo", "getMultipleAccounts",
            "getLatestBlockhash", "getBlockHeight", "getFeeForMessage", "getTransaction", "getSignatureStatuses",
            "getMinimumBalanceForRentExemption")
        private val indexReads = setOf("getEncryptedUtxosByTags", "getShieldedTransactionsByTags",
            "getShieldedTransactionsByNullifiers", "getMerkleProofs", "getNonInclusionProofs")
        private const val indexPath = "/v1/spr"
        private val signedWire = Regex("[A-Za-z0-9+/]+={0,2}")

        fun validKey(value: String): Boolean = keyPattern.matches(value)

        internal fun providerPath(request: Request, programsVerified: Boolean = false): String? {
            val url = request.url
            if (request.method != "POST" || !url.isHttps || url.host != endpoint.host ||
                url.port != endpoint.port || url.encodedUsername.isNotEmpty() || url.encodedPassword.isNotEmpty() ||
                url.encodedQuery != null || url.fragment != null || request.header("Authorization") != null ||
                request.header("Cookie") != null || request.header("Origin") != null ||
                request.header("Host") != null || request.header("Proxy-Authorization") != null) return null
            val body = request.body ?: return null
            val type = body.contentType()
            if (type?.type != "application" || type.subtype != "json" ||
                body.isOneShot() || body.isDuplex() || body.contentLength() !in 1..4_000_000L) return null
            val payload = runCatching { Buffer().also(body::writeTo).readUtf8().let(::JSONObject) }.getOrNull()
                ?: return null
            if (payload.text("jsonrpc") != "2.0" || payload.whole("id") != 1L) return null
            val method = payload.text("method")
            return when {
                url.encodedPath == "/" && method in chainReads -> "/"
                url.encodedPath == "/" && programsVerified && isWalletWrite(payload) -> "/"
                url.encodedPath == indexPath && method in indexReads -> "$indexPath/$method"
                else -> null
            }
        }

        private fun isWalletWrite(payload: JSONObject): Boolean {
            val method = payload.text("method")
            if (method != "simulateTransaction" && method != "sendTransaction") return false
            val parameters = payload.optJSONArray("params")?.takeIf { it.length() == 2 } ?: return false
            val encoded = (parameters.opt(0) as? String)
                ?.takeIf { it.length <= 5464 && signedWire.matches(it) } ?: return false
            val options = parameters.optJSONObject(1) ?: return false
            if (options.text("encoding") != "base64") return false
            val bytes = runCatching { encoded.unbase64() }.getOrNull() ?: return false
            if (bytes.size !in 104..4096 || bytes[0] != 0x81.toByte() || bytes[1] != 1.toByte()) return false
            val signed = (bytes.size - 64 until bytes.size).any { bytes[it] != 0.toByte() }
            return if (method == "sendTransaction") {
                signed && (!options.has("skipPreflight") || options.opt("skipPreflight") == false)
            } else {
                options.opt("replaceRecentBlockhash") == false && options.opt("sigVerify") == signed
            }
        }
    }
}
