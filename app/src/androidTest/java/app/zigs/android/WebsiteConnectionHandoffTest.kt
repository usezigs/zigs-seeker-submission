package app.zigs.android

import android.net.Uri
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebsiteConnectionHandoffTest {
    private val ticket = ByteArray(32).base64Url()
    private val target = "https://merchant.example.invalid"
    private val account = "11111111111111111111111111111111"
    private val group = "a".repeat(20)

    @Test
    fun exposesBrowserComponentsOnlyInBuildsWithAnExplicitPin() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.packageManager
        val flags = PackageManager.ComponentInfoFlags.of(PackageManager.MATCH_DISABLED_COMPONENTS.toLong())
        val entry = manager.getActivityInfo(ComponentName(context, "app.zigs.android.WebsiteConnectionEntry"), flags)
        val service = manager.getServiceInfo(
            ComponentName(context, "androidx.browser.customtabs.PostMessageService"), flags)
        val configured = BuildConfig.WEBSITE_BROWSER_PACKAGE.isNotEmpty()
        assertEquals(configured, BuildConfig.WEBSITE_BROWSER_CERTIFICATE.length == 64)
        assertEquals(configured, entry.enabled)
        assertEquals(configured, service.enabled)
    }

    @Test
    fun acceptsOnlyTheDedicatedCanonicalHttpsLaunchAndPinsItsOrigin() {
        val launch = checkNotNull(WebsiteConnectionLaunch.read(url("$target/native-connection")))
        assertEquals(target, launch.origin)
        assertEquals("$target/native-connection#zigs-site=$ticket", launch.tabUrl().toString())
        listOf("http://merchant.example.invalid/path", "https://merchant.example.invalid/a?data=1",
            "https://merchant.example.invalid/a#other", "https://user@merchant.example.invalid/a",
            "https://merchant.example.invalid:443/a", "https://merchant.example.invalid./a").forEach {
            assertNull(WebsiteConnectionLaunch.read(url(it)))
        }
        assertNull(WebsiteConnectionLaunch.read(url("$target/native").buildUpon().appendQueryParameter("ticket", ticket).build()))
        assertNull(WebsiteConnectionLaunch.read(url("$target/native").buildUpon().path("/pay").build()))
    }

    @Test
    fun onlyTheSameBrowserSessionAndChallengeCanOpenOneReview() {
        val connector = session()
        val browser = Any()
        val wrongBrowser = Any()
        assertNull(connector.browserReady(browser, "https://other.example.invalid"))
        assertNull(connector.browserReady(browser, "$target:444"))
        val hello = JSONObject(checkNotNull(connector.browserReady(browser, target)))
        assertEquals("hello", hello.getString("type"))
        assertNull(connector.browserReady(wrongBrowser, target))
        val request = input(hello)
        assertNull(connector.receive(wrongBrowser, request.toString()))
        assertNull(connector.receive(browser, input(hello).put("origin", target).toString()))
        assertNull(connector.receive(browser, input(hello).put("challenge", ticket).toString()))
        assertNull(connector.receive(browser, input(hello).put("method", "signAndSendTransaction").toString()))
        val accepted = checkNotNull(connector.receive(browser, request.toString()))
        assertEquals(target, accepted.origin)
        assertNull(connector.receive(browser, request.toString()))
        val page = wallet()
        assertNull(connector.review(accepted, page.copy(solanaMode = SolanaSetupMode.PrivateMainnet)))
        assertNull(connector.review(accepted, page.copy(walletSigningSeat = null)))
        assertNull(connector.review(accepted, page.copy(protection = DeviceProtection.Locked)))
        val review = checkNotNull(connector.review(accepted, page))
        assertNull(connector.approve(review, page.copy(walletGroup = "b".repeat(20))))
        assertNull(connector.approve(review, page.copy(publicSolana = null)))
        assertNull(connector.approve(review, page.copy(protection = DeviceProtection.Locked)))
        val reply = JSONObject(checkNotNull(connector.approve(review, page)))
        assertEquals(ticket, reply.getString("ticket"))
        assertEquals(hello.getString("challenge"), reply.getString("challenge"))
        assertEquals(account, reply.getJSONObject("result").getJSONArray("accounts").getJSONObject(0).getString("address"))
        assertNull(connector.approve(review, page))
    }

    @Test
    fun closingOrExpiringTheBrowserRevokesOutstandingReview() {
        var now = 100L
        val first = session { now }
        val browser = Any()
        val hello = JSONObject(checkNotNull(first.browserReady(browser, target)))
        val request = checkNotNull(first.receive(browser, input(hello).toString()))
        val page = wallet()
        val review = checkNotNull(first.review(request, page))
        first.browserClosed(Any())
        assertEquals(review.address, first.review(request, page)?.address)
        first.receive(browser, hello.put("type", "cancel").toString())
        assertNull(first.approve(review, page))

        val second = session { now }
        val secondHello = JSONObject(checkNotNull(second.browserReady(browser, target)))
        val secondRequest = checkNotNull(second.receive(browser, input(secondHello).toString()))
        assertTrue(secondHello.getString("challenge") != hello.getString("challenge"))
        now += 15 * 60_000
        assertNull(second.review(secondRequest, page))
        assertNull(second.reject(secondRequest))

        val third = session { now }
        val thirdHello = JSONObject(checkNotNull(third.browserReady(browser, target)))
        val thirdRequest = checkNotNull(third.receive(browser, input(thirdHello).toString()))
        third.browserClosed(browser)
        assertNull(third.review(thirdRequest, page))
    }

    @Test
    fun disconnectAcceptsOnlyTheExactRequestedAccountOnTheVerifiedOrigin() {
        val connector = session()
        val browser = Any()
        val hello = JSONObject(checkNotNull(connector.browserReady(browser, target)))
        val bad = input(hello).put("method", "disconnect").put("params", doc("account" to "z"))
        assertNull(connector.receive(browser, bad.toString()))
        val message = input(hello).put("method", "disconnect").put("params", doc("account" to account))
        val accepted = checkNotNull(connector.receive(browser, message.toString()))
        assertEquals(WebsiteRequestMethod.Disconnect, accepted.method)
        val page = wallet()
        val public = checkNotNull(page.publicSolana)
        val other = checkNotNull(public.identity).copy(address = NearBase58.encode(ByteArray(32) { 9 }))
        assertNull(connector.review(accepted, page.copy(publicSolana = public.copy(identity = other))))
        val review = checkNotNull(connector.review(accepted, page))
        assertEquals(target, review.origin)
        assertEquals(0, JSONObject(checkNotNull(connector.approve(review, page))).getJSONObject("result").length())
    }

    @Test
    fun paymentRequestsRequireExactMainnetFieldsAndTheCurrentPublicAccount() {
        val connector = session()
        val browser = Any()
        val hello = JSONObject(checkNotNull(connector.browserReady(browser, target)))
        val params = doc("account" to account, "recipient" to NearBase58.encode(ByteArray(32) { 4 }),
            "chain" to websiteSolanaChain, "asset" to "usdc", "amount" to "1.025")
        val message = input(hello).put("method", "prepareTransfer").put("params", params)
        assertNull(connector.receive(browser, message.toString().replace(websiteSolanaChain, "solana:devnet")))
        assertNull(connector.receive(browser, message.toString().replace("1.025", "1.0000001")))
        assertNull(connector.receive(browser, message.toString().replace("\"1.025\"", "1.025")))
        assertNull(connector.receive(browser, message.toString().replace("\"amount\"", "\"extra\"")))
        val request = checkNotNull(connector.receive(browser, message.toString()))
        assertEquals(WebsiteRequestMethod.PrepareTransfer, request.method)
        assertEquals(SolanaPaymentKind.Usdc, request.transfer?.kind)
        val page = wallet()
        val public = checkNotNull(page.publicSolana)
        val other = checkNotNull(public.identity).copy(address = NearBase58.encode(ByteArray(32) { 9 }))
        assertNull(connector.review(request, page.copy(publicSolana = public.copy(identity = other))))
        val review = checkNotNull(connector.review(request, page))
        assertNull(connector.approve(review, page))
        val result = doc("transaction" to "synthetic", "expiresAt" to 200L)
        assertNull(connector.paymentResult(review, page.copy(protection = DeviceProtection.Locked), result))
        val reply = JSONObject(checkNotNull(connector.paymentResult(review, page, result)))
        assertEquals(result.toString(), reply.getJSONObject("result").toString())
        assertNull(connector.paymentResult(review, page, result))
    }

    @Test
    fun onlyExactRustPreparedBytesCanBeClaimedOnceByTheOriginalGrant() {
        var now = 100L
        val grant = WebsiteGrant(group, target, account, 100L)
        val transfers = WebsiteTransfers { now }
        val pins = SolanaEngine.call("publicPins", "01".repeat(32), "02".repeat(32), "mainnet")
        val intent = SolanaEngine.call("publicIntent", "send-sol", 0, "03".repeat(32), "04".repeat(32), "100")
        val message = SolanaEngine.call("plain_compile_message", intent, pins)
        val review = SolanaWireReview(SolanaPaymentKind.Sol, listOf(SolanaReviewField("cluster", "mainnet")))
        val draft = SolanaDraft("fixture", intent, message, pins, review, now)
        val prepared = transfers.prepare(grant, draft)
        assertTrue(isWebsiteTransaction(prepared.transaction))
        assertEquals(message, prepared.transaction.unbase64().dropLast(128).toByteArray().hex())
        val changed = prepared.transaction.unbase64().apply { this[lastIndex - 128] =
            (this[lastIndex - 128].toInt() xor 1).toByte() }.base64()
        for (different in listOf(grant.copy(origin = "https://different.example.invalid"),
            grant.copy(address = NearBase58.encode(ByteArray(32) { 8 })), grant.copy(walletId = "b".repeat(20)),
            grant.copy(grantedAt = 101L))) {
            assertTrue(runCatching { transfers.review(different, prepared.transaction) }.isFailure)
        }
        assertTrue(runCatching { transfers.review(grant, changed) }.isFailure)
        assertEquals(draft, transfers.review(grant, prepared.transaction))
        assertTrue(runCatching { transfers.claim(grant, prepared.transaction, draft.copy(id = "other")) }.isFailure)
        assertEquals(draft, transfers.claim(grant, prepared.transaction, draft))
        transfers.requireLiveClaim(grant, prepared.transaction, draft)
        assertTrue(runCatching { transfers.claim(grant, prepared.transaction, draft) }.isFailure)
        assertTrue(runCatching { transfers.prepare(grant, draft) }.isFailure)
        now += 120_000L
        assertTrue(runCatching { transfers.requireLiveClaim(grant, prepared.transaction, draft) }.isFailure)
    }

    private fun session(now: () -> Long = { 100L }) =
        WebsiteConnectionHandoff(checkNotNull(WebsiteConnectionLaunch.read(url("$target/native-connection"))), now)

    @Test
    fun onlyAStillOpenConnectRequestCanStartDedicatedSetup() {
        val handoff = session()
        val browser = Any()
        val hello = JSONObject(checkNotNull(handoff.browserReady(browser, target)))
        val request = checkNotNull(handoff.receive(browser, input(hello).toString()))
        assertTrue(handoff.canCreateWallet(request))
        assertFalse(handoff.canCreateWallet(WebsiteConnectionRequest(target)))
        val page = wallet()
        val reserved = page.copy(websiteAccess = WebsiteAccess(reservedOrigin = "https://other.example.invalid"))
        assertNull(handoff.review(request, reserved))
        val allowed = page.copy(websiteAccess = WebsiteAccess(reservedOrigin = target))
        val review = checkNotNull(handoff.review(request, allowed))
        assertNull(handoff.approve(review, reserved))
        handoff.browserClosed(browser)
        assertFalse(handoff.canCreateWallet(request))
    }

    private fun url(destination: String) = Uri.parse("zigs://site/connect").buildUpon()
        .appendQueryParameter("ticket", ticket).appendQueryParameter("url", destination).build()

    private fun input(hello: JSONObject) = JSONObject(hello.toString()).put("type", "request")
        .put("method", "connect").put("params", doc("silent" to false))

    private fun wallet() = WalletPage(started = true, loading = false, walletGroup = group, walletSigningSeat = 1,
        rules = WalletRules(2, 2, WalletNetwork.Mainnet), setup = SetupState("Wallet ready"),
        solanaMode = SolanaSetupMode.Public, publicSolana = SolanaSetupState("Ready",
            identity = PublicSolanaIdentity("synthetic-key", account, "synthetic-token", "synthetic-fee")))
}
