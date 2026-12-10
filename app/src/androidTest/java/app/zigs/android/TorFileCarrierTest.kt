package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TorFileCarrierTest {
    private val secret = ByteArray(32) { it.toByte() }.base64Url()
    private val group = "a".repeat(20)
    private val fromFirst = "f64b1d8a7a62c33fd9dced5e5b76bf8daebfde883c4831dda82e2675f84c65cf"
    private val fromSecond = "504e2bdef37765bf1d44b7b89cb438abbbb1d32f40da8cf9e42088dc8c07c8e6"

    @Test
    fun usesTheSameDirectionalPathsAsTheWebCarrier(): Unit = runBlocking {
        assertEquals(fromFirst, RelayAuth.fileCarrierPath(secret, group, 1))
        assertEquals(fromSecond, RelayAuth.fileCarrierPath(secret, group, 2))
        assertEquals("921c5e13589560c7edae7cb8862755b03aa838f67450a608a18d5b446c7ff18f",
            RelayAuth.fileCarrierPath(secret, group, 1, walletUpdate = true))
        val requests = mutableListOf<Request>()
        val packet = "synthetic-opaque-encrypted-packet"
        val carrier = fixture { exchange ->
            val sent = exchange.request()
            requests += sent
            if (sent.method == "POST") {
                val body = Buffer()
                checkNotNull(sent.body).writeTo(body)
                assertEquals(packet, body.readUtf8())
                assertEquals("application/octet-stream", sent.body?.contentType().toString())
                reply(sent, 200, "ok")
            } else reply(sent, 200, packet)
        }
        assertNull(carrier.exchange(fromFirst, packet, 256))
        assertEquals(packet, carrier.exchange(fromSecond, null, 256))
        assertEquals(listOf("https://ppng.io/$fromFirst", "https://ppng.io/$fromSecond"),
            requests.map { it.url.toString() })
        assertTrue(requests.all { it.header("Authorization") == null && it.header("Cookie") == null })
        assertEquals(listOf("POST", "GET"), requests.map { it.method })
    }

    @Test
    fun rejectsRedirectOversizeAndInvalidPath() {
        val redirect = fixture { reply(it.request(), 302, "") }
        val oversized = fixture { reply(it.request(), 200, "a".repeat(65)) }
        val invalidEncoding = fixture {
            reply(it.request(), 200, "").newBuilder()
                .body(byteArrayOf(0xC0.toByte(), 0xAF.toByte()).toResponseBody()).build()
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { redirect.exchange("../invalid", null, 64) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { redirect.exchange(fromFirst, "a".repeat(65), 64) }
        }
        for (carrier in listOf(redirect, oversized, invalidEncoding)) {
            assertThrows(WalletFlowError::class.java) {
                runBlocking { carrier.exchange(fromFirst, null, 64) }
            }
        }
    }

    @Test
    fun cancellationCancelsTheOutstandingCarrierCall(): Unit = runBlocking {
        val active = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val cancelled = AtomicBoolean()
        val carrier = fixture { exchange ->
            active.countDown()
            try {
                val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                while (!exchange.call().isCanceled() && System.nanoTime() < until) Thread.sleep(10)
                cancelled.set(exchange.call().isCanceled())
                reply(exchange.request(), 200, "synthetic")
            } finally { completed.countDown() }
        }
        val transfer = async { carrier.exchange(fromFirst, null, 64) }
        withTimeout(3_000) {
            while (active.count > 0) delay(20)
        }
        transfer.cancelAndJoin()
        assertTrue(completed.await(4, TimeUnit.SECONDS))
        assertTrue(cancelled.get())
    }

    private fun fixture(interceptor: Interceptor) =
        TorFileCarrier(torSocketClient(9050).newBuilder().addInterceptor(interceptor).build())

    private fun reply(request: Request, status: Int, body: String) = Response.Builder().request(request)
        .protocol(Protocol.HTTP_1_1).code(status).message("Fixture").body(body.toResponseBody()).build()
}
