package app.zigs.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.AtomicFile
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.CacheControl
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.torproject.jni.TorService

internal enum class TorCheckStep(val label: String) {
    Connect("Connect this device"), Exit("Verify Tor exit"), Relay("Check setup relay"),
    Zcash("Check Zcash network"), Solana("Check Solana network"),
}

internal data class TorCheckedRoute(val network: WalletNetwork, val zcashHeight: Long)

internal fun torSocketClient(port: Int): OkHttpClient {
    require(port in 1..65535)
    val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    return OkHttpClient.Builder()
        .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress(loopback, port)))
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                throw UnknownHostException("Tor must resolve every hostname.")
        })
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            if (!chain.request().url.isHttps) throw IOException("The Tor reader requires HTTPS.")
            chain.proceed(chain.request())
        }
        .build()
}

internal fun socksListener(value: String?): Int? {
    val loopback = Regex("127\\.0\\.0\\.1:(\\d{1,5})")
    val address = value?.trim().orEmpty().removeSurrounding("\"")
    return loopback.matchEntire(address)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..65535 }
}

internal class TorReader(context: Context) : Closeable {
    private val context = context.applicationContext
    private var binding: ServiceConnection? = null
    @Volatile private var transport: OkHttpClient? = null
    @Volatile private var connected = false

    suspend fun check(network: WalletNetwork, progress: (TorCheckStep) -> Unit): TorCheckedRoute {
        return try {
            val client = connect(progress)
            verifyTorRoute(client, network, progress)
        } finally {
            close()
        }
    }

    suspend fun exchangeFile(
        path: String, packet: String?, limit: Int, progress: (TorCheckStep?) -> Unit,
    ): String? {
        try {
            return withTimeout(125_000) {
                val client = connect(progress)
                verifyTorExit(client, progress)
                progress(null)
                TorFileCarrier(client).exchange(path, packet, limit)
            }
        } finally {
            close()
        }
    }

    // One signed Business read. Signing waits for the verified exit, so the signature's time
    // window starts once Tor is ready. The connection closes after the answer.
    suspend fun readBusinessAccess(request: () -> Request, progress: (TorCheckStep?) -> Unit): Int {
        try {
            return withTimeout(125_000) {
                val client = connect(progress)
                verifyTorExit(client, progress)
                progress(null)
                val signed = request()
                withContext(Dispatchers.IO) { readBusinessAccessCount(client, signed) }
            }
        } finally {
            close()
        }
    }

    suspend fun openWallet(
        relay: HttpUrl, mode: TorWalletMode, password: String, progress: (TorCheckStep) -> Unit,
    ): TorWalletRoute {
        var verified = false
        try {
            val client = connect(progress)
            verifyTorExit(client, progress)
            val route = TorWalletRoute(client, relay, mode) { connected && transport === client }
            if (mode == TorWalletMode.MainnetSetup) {
                progress(TorCheckStep.Relay)
                withContext(Dispatchers.IO) { route.verifySetupRelay(password) }
            }
            progress(TorCheckStep.Zcash)
            withContext(Dispatchers.IO) {
                LightWallet(route.walletClient, mode.network.defaultChain.toHttpUrl(), mode.network).height()
            }
            if (mode == TorWalletMode.MainnetSetup) {
                progress(TorCheckStep.Solana)
                withContext(Dispatchers.IO) { verifyTorMainnetSolana(client) }
            }
            check(connected) { "The Tor service stopped. Reconnect to continue." }
            verified = true
            return route
        } finally {
            if (!verified) close()
        }
    }

    suspend fun openPairedZcash(progress: (TorCheckStep) -> Unit): PairedZcashRoute {
        var verified = false
        try {
            val client = connect(progress)
            verifyTorExit(client, progress)
            val route = PairedZcashRoute(client) { connected && transport === client }
            progress(TorCheckStep.Zcash)
            withContext(Dispatchers.IO) { route.lightWallet.height() }
            check(route.active()) { "The Tor service stopped. Reconnect to continue." }
            verified = true
            return route
        } finally {
            if (!verified) close()
        }
    }

    private suspend fun connect(progress: (TorCheckStep) -> Unit): OkHttpClient {
        progress(TorCheckStep.Connect)
        val service = bind()
        val port = withTimeout(90_000) {
            withContext(Dispatchers.IO) {
                var port: Int? = null
                while (port == null) {
                    if (!connected) throw WalletFlowError("The Tor service stopped.")
                    if (service.torControlConnection != null && service.getInfo("status/circuit-established") == "1") {
                        port = socksListener(service.getInfo("net/listeners/socks"))
                    }
                    if (port == null) delay(300)
                }
                port
            }
        }
        return torSocketClient(port).also { transport = it }
    }

    private suspend fun bind(): TorService {
        check(binding == null) { "A Tor connection is already in progress." }
        configure()
        return withTimeout(12_000) {
            suspendCancellableCoroutine { result ->
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                        val service = (binder as? TorService.LocalBinder)?.service
                        if (!result.isActive) return
                        if (service != null) {
                            connected = true
                            result.resume(service)
                        }
                        else result.resumeWithException(WalletFlowError("Android could not start the Tor service."))
                    }
                    override fun onServiceDisconnected(name: ComponentName) {
                        if (binding === this) close()
                        if (result.isActive) result.resumeWithException(WalletFlowError("The Tor service stopped."))
                    }
                }
                if (context.bindService(Intent(context, TorService::class.java), connection, Context.BIND_AUTO_CREATE)) {
                    binding = connection
                } else result.resumeWithException(WalletFlowError("Android could not start the Tor service."))
            }
        }
    }

    private suspend fun configure() = withContext(Dispatchers.IO) {
        val target = AtomicFile(TorService.getTorrc(context))
        val output = target.startWrite()
        try {
            output.write(("ClientOnly 1\n" + "SocksPort 127.0.0.1:auto\n" + "HTTPTunnelPort 0\n" +
                "SafeSocks 1\n" + "SafeLogging 1\n").encodeToByteArray())
            target.finishWrite(output)
        } catch (error: IOException) {
            target.failWrite(output)
            throw error
        }
    }

    override fun close() {
        connected = false
        val old = transport
        transport = null
        if (old != null) {
            Dispatchers.IO.dispatch(EmptyCoroutineContext) {
                old.dispatcher.cancelAll()
                old.connectionPool.evictAll()
            }
        }
        val connection = binding
        binding = null
        if (connection != null) context.unbindService(connection)
    }
}

internal suspend fun verifyTorRoute(
    client: OkHttpClient, network: WalletNetwork, progress: (TorCheckStep) -> Unit,
): TorCheckedRoute {
    verifyTorExit(client, progress)
    progress(TorCheckStep.Zcash)
    val height = withContext(Dispatchers.IO) { LightWallet(client, network.defaultChain.toHttpUrl(), network).height() }
    progress(TorCheckStep.Solana)
    withContext(Dispatchers.IO) {
        val url = if (network == WalletNetwork.Testnet) solanaDevnet else solanaMainnet
        PublicSolanaRpc(client, url, network = network).verifyGenesis()
    }
    return TorCheckedRoute(network, height)
}

private suspend fun verifyTorExit(client: OkHttpClient, progress: (TorCheckStep) -> Unit) {
    require(client.proxy?.type() == Proxy.Type.SOCKS) { "A Tor SOCKS connection is required." }
    progress(TorCheckStep.Exit)
    withContext(Dispatchers.IO) {
        val request = Request.Builder().url("https://check.torproject.org/api/ip")
            .cacheControl(CacheControl.FORCE_NETWORK).build()
        val result = client.newCall(request).execute().use { reply ->
            val bytes = reply.body?.byteStream()?.readNBytes(4097)
            if (!reply.isSuccessful || bytes == null || bytes.size > 4096) false
            else JSONObject(bytes.decodeToString(throwOnInvalidSequence = true)).opt("IsTor") == true
        }
        if (!result) throw WalletFlowError("The connection could not be verified as Tor.")
    }
}

private val solanaDevnet: HttpUrl = "https://api.devnet.solana.com/".toHttpUrl()
private val solanaMainnet: HttpUrl = "https://api.mainnet-beta.solana.com/".toHttpUrl()
private val solanaMainnetAlternate: HttpUrl = "https://solana-rpc.publicnode.com/".toHttpUrl()

internal fun verifyTorMainnetSolana(client: OkHttpClient) {
    val check = client.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
    try {
        PublicSolanaRpc(check, solanaMainnet).verifyGenesis()
        return
    } catch (_: IOException) {
        // A provider can be unavailable to a Tor exit.
    } catch (_: WalletFlowError) {
        // An unavailable provider can be replaced by the second public endpoint.
    }
    // A service that responds with a different genesis never reaches this fallback.
    PublicSolanaRpc(check, solanaMainnetAlternate).verifyGenesis()
}
