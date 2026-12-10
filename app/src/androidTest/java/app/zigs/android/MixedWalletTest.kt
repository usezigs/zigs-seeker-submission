package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MixedWalletTest {
    @Test
    fun androidAndAppleSignAnIsolatedPayment() = runBlocking(Dispatchers.IO) {
        runMixedPayment(appleCreates = false)
    }

    @Test
    fun appleAndAndroidSignAnIsolatedPayment() = runBlocking(Dispatchers.IO) {
        runMixedPayment(appleCreates = true)
    }

    private suspend fun runMixedPayment(appleCreates: Boolean) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mixedFixture") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-test-" + randomBytes(8).hex()
        val vault = WalletVault(context, alias)
        val client = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).build()
        val invite = if (appleCreates) {
            var received = ""
            eventually { request(client, "invite").also { received = it }.isNotEmpty() }
            parseWalletInvite(received).also(::validateNamespace)
        } else null
        val groupKey = invite?.secret ?: randomBytes(32).base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(groupKey))
        val (publicKey, privateKey) = SeatSigner.generate()
        val box = RustEngine.document("boxKeypair")
        val device = SharedWallet(vault, doc(
            "group" to group, "key" to groupKey, "seat" to if (appleCreates) 0 else 1, "password" to "",
            "walletName" to "Synthetic test wallet", "creating" to !appleCreates, "pins" to JSONObject(),
            "local" to doc("uid" to randomBytes(16).hex(), "signerName" to "Synthetic Android signer",
                "signPk" to publicKey, "signSk" to privateKey, "boxPk" to box.getString("pk"),
                "boxSk" to box.getString("sk")),
        ), client, "http://127.0.0.1:18787/".toHttpUrl())
        val lightWallet = LightWallet(client, "http://127.0.0.1:18808/".toHttpUrl())
        val scanner = ChainScan(group, lightWallet)
        val setup = WalletSetup(device, lightWallet::height)
        val payments = WalletPayments(device, scanner, lightWallet)
        try {
            device.relay.awaitSnapshot()
            setup.advance(device.records())
            if (!appleCreates) request(client, "invite", device.invite)
            val wallet = verifyMixedWallet(device, setup, client)
            assertEquals(if (appleCreates) 2 else 1, device.index)
            request(client, "fund", wallet.getString("orchard_fvk"))
            assertEquals(1_000_000L, scanner.sync(wallet).getLong("spendable"))
            val payment = if (appleCreates) approveApplePayment(device, payments, wallet, scanner, lightWallet, client)
                else submitAndroidPayment(device, payments, wallet, client)
            eventually {
                scanner.sync(wallet)
                scanner.confirmed(payment.txid) &&
                    JSONObject(request(client, "status")).text("appleConfirmedTxId") == payment.txid
            }
            assertEquals("Confirmed on chain",
                payments.items(device.records(), wallet).single { it.review.id == payment.id }.status)
        } finally {
            scanner.close()
            device.relay.close()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            context.noBackupFilesDir.resolve("$alias.sealed").delete()
        }
    }

    private suspend fun verifyMixedWallet(device: SharedWallet, setup: WalletSetup, client: OkHttpClient): JSONObject {
        var wallet: JSONObject? = null
        eventually {
            val state = setup.advance(device.records())
            if (state.canConfirm) {
                val peerNumber = request(client, "number")
                if (peerNumber.isNotEmpty()) {
                    assertEquals(peerNumber, state.number)
                    setup.confirm(checkNotNull(state.number), device.records())
                }
            }
            wallet = state.wallet
            wallet != null
        }
        val verified = checkNotNull(wallet)
        var peerAddress = ""
        eventually { request(client, "apple-address").also { peerAddress = it }.isNotEmpty() }
        assertEquals(verified.getString("address"), peerAddress)
        val passphrase = "synthetic recovery passphrase"
        val backup = RecoveryFile.read(RecoveryFile.export(device, verified, passphrase).content, passphrase)
        val matching = backup.bind(device.records(), device.rules)
        assertEquals(verified.getString("address"), matching.wallet.getString("address"))
        assertFalse(matching.local.has("nonces"))
        return verified
    }

    private suspend fun submitAndroidPayment(
        device: SharedWallet, payments: WalletPayments, wallet: JSONObject, client: OkHttpClient,
    ): PaymentReview {
        checkTaggedSwapWaitsForProviderReview(device, payments, wallet)
        val recipient = RustEngine.document("accountNew", "testnet").getString("address")
        val draft = payments.prepare(listOf(PaymentRecipient(recipient, 100_000)), device.records(), wallet)
        assertTrue(payments.items(device.records(), wallet).none { it.pending })
        payments.request(draft, device.records(), wallet)
        val requested = payments.items(device.records(), wallet).single { it.review.id == draft.review.id }
        assertTrue(requested.canApprove)
        assertEquals(100_000L, requested.review.amount)
        assertEquals(recipient, requested.review.recipients.single().to)
        payments.approve(requested.review, device.records(), wallet)
        eventually {
            payments.advance(device.records(), wallet)
            payments.items(device.records(), wallet).singleOrNull { it.review.id == draft.review.id }?.approvalProgress ==
                ZecApprovalProgress(1, 2, ZecApprovalDevice(2, "Synthetic Apple signer"))
        }
        val snapshot = device.relay.snapshot()
        val signaturesUnread = listOf(snapshot - "verify/2",
            snapshot + ("sessions/${draft.review.id}/commits/2" to JSONObject()))
        for (incomplete in signaturesUnread) {
            val records = WalletRecords(device.group, incomplete, device.pins, device.rules.seats)
            val progress = payments.items(records, wallet).single { it.review.id == draft.review.id }.approvalProgress
            assertEquals(ZecApprovalProgress(1, 2), progress)
        }
        request(client, "android-approval-checked", "ready")
        eventually {
            val records = device.records()
            payments.advance(records, wallet)
            payments.items(device.records(), wallet).single { it.review.id == draft.review.id }.canBuildProof
        }
        payments.proveAndSubmitForFixture(device, requested.review, wallet)
        return requested.review
    }

    private suspend fun approveApplePayment(
        device: SharedWallet, payments: WalletPayments, wallet: JSONObject, scanner: ChainScan,
        lightWallet: LightWallet, client: OkHttpClient,
    ): PaymentReview {
        val recipient = RustEngine.document("accountNew", "testnet")
        val address = recipient.getString("address")
        val receiver = ChainScan(randomBytes(10).hex(), lightWallet)
        val receiverWallet = doc("ufvk" to recipient.getString("ufvk"), "birthday" to scanner.tip)
        try {
            receiver.sync(receiverWallet)
            assertTrue(receiver.received(WalletNetwork.Testnet).isEmpty())
            request(client, "android-recipient", address)
            var found: PaymentState? = null
            eventually {
                found = payments.items(device.records(), wallet).singleOrNull()
                found?.canApprove == true
            }
            val review = checkNotNull(found).review
            assertEquals(1L, device.records().part(review.id, PaymentPart.Proposal)?.whole("by"))
            assertEquals(listOf(PaymentRecipient(address, 100_000)), review.recipients)
            assertEquals(100_000L, review.amount)
            assertTrue(review.fee > 0)
            assertFalse(JSONObject(request(client, "status")).getBoolean("submission"))
            payments.approve(review, device.records(), wallet)
            eventually {
                val records = device.records()
                payments.advance(records, wallet)
                receiver.sync(receiverWallet)
                receiver.received(WalletNetwork.Testnet).any { it.txid == review.txid }
            }
            val received = receiver.received(WalletNetwork.Testnet).single { it.txid == review.txid }
            assertEquals(review.amount, received.amount)
            return review
        } finally {
            receiver.close()
        }
    }

    private suspend fun checkTaggedSwapWaitsForProviderReview(
        device: SharedWallet, payments: WalletPayments, wallet: JSONObject,
    ) {
        val body = byteArrayOf(0x1d, 0x25) + ByteArray(20) { 87 }
        val sha = MessageDigest.getInstance("SHA-256")
        val deposit = NearBase58.encode(body + sha.digest(sha.digest(body)).copyOf(4))
        val draft = payments.prepare(listOf(PaymentRecipient(deposit, 73_000)), device.records(), wallet)
        val fields = JSONObject(draft.proposal).put("note", "Zigs swap ZEC-SOL basic until 2030-01-01T12:00:00.000Z.")
        device.writePart(draft.review.id, PaymentPart.Proposal, fields, "collecting")
        val swap = payments.items(device.records(), wallet).single()
        assertTrue(swap.pending)
        assertFalse(swap.canApprove)
        assertFalse(swap.canBuildProof)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { payments.approve(swap.review, device.records(), wallet) }
        }
        payments.advance(device.records(), wallet)
        assertFalse(device.local.optJSONObject("approvals")?.has(swap.review.id) == true)
        payments.cancel(swap.review, device.records(), wallet)
    }

    private suspend fun eventually(condition: suspend () -> Boolean) {
        withTimeout(75_000) {
            while (!condition()) delay(300)
        }
    }

    private fun request(client: OkHttpClient, path: String, data: String? = null): String {
        val request = Request.Builder().url("http://127.0.0.1:18808/$path").apply {
            if (data != null) post(data.toRequestBody())
        }.build()
        return client.newCall(request).execute().use {
            check(it.isSuccessful) { "Synthetic fixture rejected $path." }
            it.body?.string().orEmpty()
        }
    }
}
