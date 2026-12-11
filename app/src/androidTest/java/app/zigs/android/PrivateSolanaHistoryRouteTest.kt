package app.zigs.android

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivateSolanaHistoryRouteTest {
    @Test
    fun liveDevnetSettlementPrerequisites() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("livePrivateDevnet") == "1")
        val mode = SolanaSetupMode.PrivateDevnet
        val client = OkHttpClient()
        val local = "http://127.0.0.1:18787/".toHttpUrl()
        val secret = randomBytes(32).base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(secret))
        WalletRelay(client, local, group, secret, "").use { relay ->
            val provider = relay.privateSolanaProvider(mode)
            verifySeparation(local, provider)
            val origin = local.toString().trimEnd('/')
            PrivateSolanaHistory(client, provider, origin).verifyIndexer()
            PublicSolanaRpc(client, provider, origin).verifyPrivateProver(mode)
        }
    }

    @Test
    fun directIndexerUsesMethodPathAndPreservesProviderQuery() {
        val provider = "https://rpc.example.invalid/?api-key=fixture".toHttpUrl()
        val expected = "/v1/spr/getEncryptedUtxosByTags"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals(expected, request.url.encodedPath)
            assertEquals("fixture", request.url.queryParameter("api-key"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"jsonrpc":"2.0","id":1,"result":{"context":{"slot":1},"data":[]}}""".toResponseBody())
                .build()
        }.build()
        PrivateSolanaHistory(client, provider).verifyIndexer()
    }
}
