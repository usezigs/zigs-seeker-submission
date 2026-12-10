package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SwapQuoteTest {
    @Test
    fun nativeLiveQuoteAuthenticatesAddressesAmountsAndStatus() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticLiveSwap") == "1")
        val client = OkHttpClient()
        val worker = "http://127.0.0.1:18787/".toHttpUrl()
        val fixture = "http://127.0.0.1:18808/".toHttpUrl()
        fun exchange(path: String, data: String? = null): String {
            val builder = Request.Builder().url(checkNotNull(fixture.resolve(path)))
            if (data != null) builder.post(data.toRequestBody())
            return client.newCall(builder.build()).execute().use {
                assertTrue(it.isSuccessful)
                checkNotNull(it.body).string()
            }
        }
        val info = JSONObject(exchange("/swap-live-info"))
        val recipients = info.getJSONObject("recipients")
        val refunds = info.getJSONObject("refunds")
        val signature = NearSwapSignature(info.getString("publicKey"))
        val provider = LiveSwapQuotes(SwapQuotes(client, worker), signature)
        val direct = LiveSwapQuotes(SwapQuotes(client, fixture), signature)
        assertEquals(SwapAvailability(true, true), direct.availability())
        fun ask(route: LiveSwapRoute) = LiveSwapRequest(
            SwapQuoteInput(route.from, route.to, "0.5", 50).validated(),
            LiveSwapAddresses(route, recipients.getString(route.to.wire), refunds.getString(route.from.wire),
                "Synthetic refund address"),
        )
        val secret = randomBytes(32).base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(secret))
        var stored: JSONObject? = null
        val device = SharedWallet({ stored = it }, doc("group" to group, "key" to secret, "seat" to 1,
            "password" to "", "walletName" to "Synthetic swap wallet", "local" to JSONObject(), "pins" to JSONObject(),
            "rules" to WalletRules(2, 2, WalletNetwork.Mainnet).writeTo(JSONObject())), client, worker)
        try {
            val journal = LiveSwapJournal(device, provider)
            for (route in listOf(LiveSwapRoute.ZecToSol, LiveSwapRoute.SolToZec)) {
                val request = ask(route)
                exchange("/swap-live-mode", "ready")
                val quote = provider.open(request)
                assertEquals("133000000", quote.output)
                assertEquals("131670000", quote.minimum)
                assertEquals(request, quote.request)
                assertEquals(LiveSwapStatus.Pending, provider.status(quote).status)
                journal.save(quote)
                val pending = LiveSwapJournal(SharedWallet({}, checkNotNull(stored), client, worker), provider)
                    .records().first { it.quote.deposit == quote.deposit }
                assertEquals(quote, pending.quote)
                exchange("/swap-live-mode", "status-substituted")
                assertThrows(WalletFlowError::class.java) { runBlocking { provider.status(quote) } }
                exchange("/swap-live-mode", "paid")
                val reported = provider.status(quote)
                assertEquals(LiveSwapStatus.PayoutReported, reported.status)
                assertEquals(listOf("cd".repeat(32)), reported.destinationTxs)
                journal.update(quote, reported)
            }
            val usdc = direct.open(ask(LiveSwapRoute.PrivateSolToUsdc))
            assertEquals("131.67 USDC", usdc.request.route.to.format(usdc.minimum))
            assertEquals("public", usdc.request.route.privacy)
            for (invalid in listOf("stale", "tampered", "foreign-fee", "flattened")) {
                exchange("/swap-live-mode", invalid)
                assertThrows(WalletFlowError::class.java) { runBlocking { direct.open(ask(LiveSwapRoute.SolToZec)) } }
            }
            exchange("/swap-live-mode", "ready")
            assertThrows(WalletFlowError::class.java) {
                runBlocking { LiveSwapQuotes(SwapQuotes(client, worker)).open(ask(LiveSwapRoute.SolToZec)) }
            }
        } finally {
            device.relay.close()
            exchange("/swap-live-mode", "ready")
        }
    }

    @Test
    fun nativeEstimateUsesTheWorkerAndRejectsMismatchedAmounts() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mixedFixture") == "1")
        val client = OkHttpClient()
        val provider = SwapQuotes(client, "http://127.0.0.1:18787/".toHttpUrl())
        val substituted = SwapQuotes(client, "http://127.0.0.1:18808/".toHttpUrl())
        val ask = SwapQuoteInput(SwapAsset.Zec, SwapAsset.Sol, "0.5", 50).validated()
        fun mode(value: String) {
            val request = Request.Builder().url("http://127.0.0.1:18808/swap-quote-mode")
                .post(value.toRequestBody()).build()
            client.newCall(request).execute().use { assertTrue(it.isSuccessful) }
        }
        mode("ready")
        try {
            val quote = provider.estimate(ask)
            assertEquals("50000000", quote.request.amount)
            assertEquals("1.2125 SOL", ask.to.format(quote.output))
            assertEquals("1.2064375 SOL", ask.to.format(quote.minimum))
            assertEquals("1 ZEC ≈ 2.425 SOL", quote.rate())
            assertEquals(30L, quote.durationSeconds)
            assertNotNull(quote.quotedAt)
            val tiny = SwapQuoteInput(SwapAsset.Usdc, SwapAsset.Zec, ".000001", 200).validated()
            assertEquals("1", provider.estimate(tiny).request.amount)

            mode("too-low")
            val minimum = assertThrows(WalletFlowError::class.java) { runBlocking { provider.estimate(ask) } }
            assertEquals("This route needs at least 0.25 ZEC.", minimum.message)
            mode("no-route")
            val absent = assertThrows(WalletFlowError::class.java) { runBlocking { provider.estimate(ask) } }
            assertEquals("NEAR Intents has no route for this pair and amount.", absent.message)
            for (invalid in listOf("mismatch", "bad-minimum")) {
                mode(invalid)
                assertThrows(WalletFlowError::class.java) { runBlocking { provider.estimate(ask) } }
                assertThrows(WalletFlowError::class.java) { runBlocking { substituted.estimate(ask) } }
            }
        } finally {
            mode("ready")
        }
    }
}
