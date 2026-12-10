package app.zigs.android

import java.io.File
import java.io.IOException
import java.net.Proxy
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

internal class PairedZcashRoute(private val transport: OkHttpClient, val active: () -> Boolean) {
    init {
        require(transport.proxy?.type() == Proxy.Type.SOCKS && !transport.followRedirects &&
            !transport.followSslRedirects && !transport.retryOnConnectionFailure)
    }

    private val scoped = transport.newBuilder().addInterceptor { chain ->
        if (!active()) throw IOException("Reconnect through Tor to use the paired wallet.")
        if (!permits(chain.request())) throw IOException("This request is outside the paired Zcash connection.")
        chain.proceed(chain.request())
    }.build()
    val lightWallet = LightWallet(scoped, base, WalletNetwork.Mainnet)
    val carrier = TorFileCarrier(transport)

    fun prover(directory: File): PrivateSolanaProver {
        require(active()) { "Reconnect through Tor to use local proving." }
        val route = transport.newBuilder().addInterceptor { chain ->
            if (!active()) throw IOException("Reconnect through Tor to use local proving.")
            chain.proceed(chain.request())
        }.build()
        return PrivateSolanaProver(route, directory)
    }

    fun openSolana(providerKey: String): PairedSolanaRoute {
        require(active()) { "Reconnect through Tor to use Private Solana." }
        val route = PairedSolanaRoute(transport, providerKey, active)
        try {
            route.verify()
            return route
        } catch (error: Exception) {
            route.close()
            throw error
        }
    }

    companion object {
        private val base = WalletNetwork.Mainnet.defaultChain.toHttpUrl()
        private val methods = setOf("GetLightdInfo", "GetLatestBlock", "GetTreeState", "GetBlockRange",
            "GetTransaction", "GetMempoolTx", "SendTransaction")

        internal fun permits(request: Request): Boolean {
            val url = request.url
            val segments = url.pathSegments
            return request.method == "POST" && url.isHttps && url.host == base.host && url.port == base.port &&
                url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty() &&
                url.encodedQuery == null && url.fragment == null &&
                segments.size == 2 && segments[0] == "cash.z.wallet.sdk.rpc.CompactTxStreamer" &&
                segments[1] in methods && request.header("X-Grpc-Web") == "1" &&
                request.header("Authorization") == null && request.header("Cookie") == null
        }
    }
}
