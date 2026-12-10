package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CardsOnboardingTest {
    private val base = "http://127.0.0.1:18814/".toHttpUrl()
    private val http = OkHttpClient()
    private val passphrase = "Synthetic Cards café 2026"

    @Test
    fun cardsSetupAndRecoveryMatchTheWebService() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticCards") == "true")
        val service = CardsClient(http, base)
        mode("disabled")
        assertEquals(CardsAvailability.Disabled, service.availability())
        mode("enabled")
        assertEquals(CardsAvailability.Enabled, service.availability())

        val first = CardsIdentity.create()
        val saved = first.backup(passphrase, passphrase)
        assertEquals(first.payer, request("test/backup", saved).getString("payer"))
        assertFalse(JSONObject(saved).has("pkcs8"))
        assertThrows(WalletFlowError::class.java) {
            CardsIdentity.restore(saved.encodeToByteArray(), "incorrect synthetic passphrase")
        }
        val reopened = CardsIdentity.restore(saved.encodeToByteArray(), passphrase)
        assertEquals(first.payer, reopened.payer)
        assertTrue(reopened.backupVerified)

        mode("changed-challenge")
        assertThrows(WalletFlowError::class.java) { service.signIn(first) }
        mode("enabled")
        assertNull(service.signIn(first).payer)
        assertEquals(401, assertThrows(CardsServiceError::class.java) {
            service.account(CardsIdentity.create())
        }.status)
        assertThrows(IllegalArgumentException::class.java) { service.link(first) }
        val linked = service.link(reopened)
        assertEquals(first.payer, linked.payer)
        assertFalse(linked.issuerConnected)
        assertTrue(service.connectIssuer(reopened).issuerConnected)
        service.clearSession()
        assertEquals(401, assertThrows(CardsServiceError::class.java) { service.account(reopened) }.status)
        val reopenedService = CardsClient(http, base)
        val connected = reopenedService.signIn(reopened)
        assertEquals(first.payer, connected.payer)
        assertTrue(connected.issuerConnected)

        val webBackup = request("test/backup")
        val restoredFromWeb = CardsIdentity.restore(webBackup.toString().encodeToByteArray(), "Synthetic Cards cafe\u0301 2026")
        assertEquals(webBackup.getString("payer"), restoredFromWeb.payer)
        assertTrue(restoredFromWeb.backupVerified)
        val webAccount = CardsClient(http, base).signIn(restoredFromWeb)
        assertEquals(restoredFromWeb.payer, webAccount.payer)
        assertTrue(webAccount.issuerConnected)
    }

    @Test
    fun nativeCardPaymentRecoversTheSameOrderAfterLosingTheResponse() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticCards") == "true")
        val service = CardsClient(http, base)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val vault = WalletVault(context, "zigs-synthetic-card-checkout")
        val library = WalletLibrary(vault)
        val backup = request("test/backup")
        val identity = CardsIdentity.restore(backup.toString().encodeToByteArray(), passphrase)
        val payer = identity.payer
        assertEquals(CardsAvailability.Enabled, service.availability())
        assertTrue(service.signIn(identity).issuerConnected)
        val short = checkNotNull(service.quote(identity, 5_000).funding)
        assertEquals(CardsFunding(5_000, payer, 10_000_000, 40_000_000), short)
        assertEquals(0, request("test/dispatch").getInt("dispatches"))

        mode("funded")
        val order = checkNotNull(service.quote(identity, 5_000).order)
        assertEquals(CardOrderState.Funded, order.state)
        mode("changed-review")
        assertThrows(WalletFlowError::class.java) { service.reviewOrder(identity, order) }
        mode("enabled")
        val review = service.reviewOrder(identity, order)
        assertEquals(50_000_000L, review.amount)
        assertEquals(payer, review.payer)
        assertEquals("https://laso.finance/get-card?amount=50", review.resourceUrl)
        assertThrows(IllegalArgumentException::class.java) {
            service.submit(identity, review.copy(payTo = review.feePayer)) { error("Changed review was saved") }
        }
        assertEquals(0, request("test/dispatch").getInt("dispatches"))

        try {
            mode("lost-response")
            assertThrows(IOException::class.java) { service.submit(identity, review, library::saveCardsPending) }
            assertEquals(1, request("test/dispatch").getInt("dispatches"))
            assertThrows(IllegalArgumentException::class.java) { service.submit(identity, review) { error("Signed twice") } }
            val reopenedLibrary = WalletLibrary(WalletVault(context, "zigs-synthetic-card-checkout"))
            val pending = checkNotNull(reopenedLibrary.cardsPending(payer))
            assertEquals(CardsPending(payer, order.id, 5_000), pending)
            mode("enabled")
            val reopened = CardsClient(http, base)
            assertEquals(CardsAvailability.Enabled, reopened.availability())
            assertEquals(order.id, checkNotNull(reopened.signIn(identity).order).id)
            assertEquals(CardOrderState.Issuing, reopened.readOrder(identity, pending).state)
            val result = reopened.reconcile(identity, order.id, order.valueCents)
            assertEquals(CardOrderState.Ready, result.order.state)
            val card = reopened.inventory(identity).items.single()
            assertEquals(CardsInventoryItem(order.id, 5_000, "4242", "12/28"), card)
            assertEquals(4_500L, reopened.balance(identity, card.orderId).valueCents)
            assertEquals(1, request("test/dispatch").getInt("dispatches"))
            val another = checkNotNull(reopened.quote(identity, 10_000).order)
            assertEquals(CardOrderState.Cancelled, reopened.cancel(identity, another.id, another.valueCents).state)
            assertEquals(1, request("test/dispatch").getInt("dispatches"))
        } finally {
            library.saveCardsPending(null)
        }
    }

    private fun mode(name: String) {
        request("test/mode/$name", "{}")
    }

    private fun request(path: String, body: String? = null): JSONObject {
        val request = Request.Builder().url(checkNotNull(base.resolve(path)))
        if (body != null) request.post(body.toRequestBody("application/json".toMediaType()))
        return http.newCall(request.build()).execute().use {
            assertTrue("The isolated Cards fixture did not respond", it.isSuccessful)
            JSONObject(checkNotNull(it.body).string())
        }
    }
}
