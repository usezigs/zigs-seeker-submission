package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivateSolanaHistoryRouteTest {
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
