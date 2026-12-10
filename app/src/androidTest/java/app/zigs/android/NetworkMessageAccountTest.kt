package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NetworkMessageAccountTest {
    @Test
    fun aMessageRetainsItsFundsUntilAnUpToDateScanResolvesDelivery() {
        val message = NetworkMessageSent("3".repeat(64), 1, "Example message", 10_000, 120,
            20_000, 10_000, 1)
        assertTrue(message.delivery(false, null).holdsFunds)
        assertEquals(NetworkMessageDelivery.Unverified, message.delivery(false, 122))
        assertEquals(NetworkMessageDelivery.Expired, message.delivery(false, 123))
        assertEquals(NetworkMessageDelivery.Included, message.delivery(true, 123))
    }

    @Test
    fun messagePlanAccessUsesAnActivePaidPeriodAtServiceTime() {
        fun status(word: String, end: Long?) = doc("serverTime" to 10_000, "pro" to doc("status" to word, "periodEnd" to end))
        assertTrue(activeMessagingPro(status("active", 10_001)))
        assertTrue(activeMessagingPro(status("cancelled", 10_001)))
        assertFalse(activeMessagingPro(status("active", 10_000)))
        assertFalse(activeMessagingPro(status("cancelled", null)))
        assertFalse(activeMessagingPro(status("pending", 15_000)))
        assertFalse(activeMessagingPro(doc("pro" to doc("status" to "active", "periodEnd" to 15_000))))
        val ending = proToolPermission(status("cancelled", 15_000), 700)
        assertEquals(ProToolAccess.Allowed, ending.access(5_699))
        assertEquals(ProToolAccess.ProRequired, ending.access(5_700))
    }

    @Test
    fun explicitPlanDisablementPreservesToolsAndAnOutageDoesNotGrantProAccess() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val library = WalletLibrary(WalletVault(context, "zigs-pro-disabled-fixture-" + randomBytes(8).hex()))
        val origin = "https://relay.example.invalid".toHttpUrl()
        var code = "plans_unavailable"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/api/plans/campaign", request.url.encodedPath)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(503).message("Synthetic response")
                .body(doc("error" to doc("code" to code)).toString().toResponseBody()).build()
        }.build()
        val plans = WalletToolPlans(library, client)
        assertEquals(ProToolAccess.Allowed, plans.wallet(origin, "", "0".repeat(20)).access())
        assertEquals(ProToolAccess.Allowed, plans.device(origin, "").access())
        code = "service_unavailable"
        assertEquals(ProToolAccess.Unavailable, plans.wallet(origin, "", "0".repeat(20)).access())
        assertEquals(ProToolAccess.Unavailable, plans.device(origin, "").access())
    }

    @Test
    fun encryptedAccountRecoveryKeepsItsOwnKeysContactsAndFundingRequest() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-example-network-messages-" + randomBytes(8).hex()
        val library = WalletLibrary(WalletVault(context, alias))
        val controller = NetworkMessages(library) { _ ->
            LightWallet(okhttp3.OkHttpClient(), okhttp3.HttpUrl.Builder().scheme("https").host("example.invalid").build())
        }
        try {
            val account = NetworkMessageAccount.create(WalletNetwork.Testnet, 4_500_001)
            val peer = NetworkMessageAccount.create(WalletNetwork.Testnet, 4_500_001)
            val contact = NetworkMessageContact("Example contact", peer.address, 7)
            val payload = account.backup().put("contacts", JSONArray().put(contact.encode()))
            val view = controller.restore(payload)
            assertEquals(account.address, view.publicAddress)
            assertEquals(account.replyAddress(7), view.contacts.single().reply)
            assertFalse(view.readMemos)
            assertTrue(view.backupSaved)
            assertTrue(library.wallets().isEmpty())
            assertThrows(IllegalArgumentException::class.java) { controller.restore(payload) }

            val request = controller.fundingRequest("0.00030002")
            val ready = readZcashPaymentRequest(request, WalletNetwork.Testnet) as ZcashPaymentRequest.Ready
            assertEquals(listOf(10_001L, 10_001L, 10_000L), ready.recipients.map(ZcashRequestRecipient::amount))
            assertTrue(ready.recipients.all { it.address == account.address })

            val passphrase = "example-test-passphrase"
            val archive = controller.backup(passphrase)
            if (InstrumentationRegistry.getArguments().getString("syntheticAccountInterop") == "true") {
                File(context.cacheDir, "synthetic-network-messaging-backup.zigsbackup").writeText(archive.content)
            }
            assertThrows(WalletFlowError::class.java) { RecoveryFile.open(archive.content, "another-example-passphrase") }
            val recovered = RecoveryFile.open(archive.content, passphrase)
            assertEquals(setOf("kind", "version", "network", "seed", "birthday", "contacts"),
                recovered.keys().asSequence().toSet())
            val restore = NetworkMessageAccount.restore(recovered)
            assertEquals(account.address, restore.address)
            assertEquals(listOf(contact), restore.contacts)

            controller.setMemoReading(true)
            controller.close()
            assertTrue(checkNotNull(controller.open()).readMemos)
            controller.remove()
            assertNull(controller.open())
            assertFalse(controller.restore(recovered).readMemos)
        } finally {
            controller.close()
            File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }

    @Test
    fun inboxJoinsPartsOnlyAtTheSameReceivingAddress() {
        val text = "This is a synthetic message. ".repeat(24)
        val parts = JSONArray(RustEngine.call("splitMessage", text))
        val memos = List(parts.length()) { offset ->
            doc("index" to 7, "status" to "text", "text" to parts.getString(offset))
        }.reversed() + doc("index" to 0, "status" to "not_text")
        val inbox = readNetworkMessages(listOf(doc("txid" to "a".repeat(64), "height" to 10,
            "confirmed" to true, "memos" to JSONArray(memos))))
        assertEquals(text, inbox.single { it.index == 7L }.text)
        assertNull(inbox.single { it.index == 0L }.text)
    }
}
