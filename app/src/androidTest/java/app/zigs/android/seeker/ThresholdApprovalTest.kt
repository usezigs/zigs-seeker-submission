package app.zigs.android.seeker

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.zigs.android.EngineError
import app.zigs.android.SolanaEngine
import app.zigs.android.doc
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

// Public test scalars and a frozen synthetic chain snapshot. No wallet storage, RPC or spendable assets.
// The small polynomial f(x) = 1 + x is deliberately predictable and ONLY exists in the test APK.
@RunWith(AndroidJUnit4::class)
class ThresholdApprovalTest {
    private val vector by lazy {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        JSONObject(assets.open("seeker-private-approval.json").bufferedReader().use { it.readText() })
    }
    private val group get() = vector.getString("group")
    private val evidence get() = vector.getJSONObject("evidence")
    private val header get() = doc("version" to 0, "ciphersuite" to "FROST-ED25519-SHA512-v1")
    private fun scalar(i: Int) = "%02x".format(java.util.Locale.ROOT, i) + "00".repeat(31)
    private fun verifying(i: Int) = vector.getJSONArray("verifyingShares").getString(i - 1)
    private fun local(i: Int) = doc("header" to header, "identifier" to scalar(i),
        "signing_share" to scalar(i + 1), "verifying_share" to verifying(i), "verifying_key" to group, "min_signers" to 2)
    private val public get() = doc("header" to header, "verifying_key" to group,
        "verifying_shares" to JSONObject().apply { (1..3).forEach { put(scalar(it), verifying(it)) } })
    private fun args(i: Int, chain: JSONObject = evidence) = arrayOf<Any?>(local(i).toString(), public.toString(),
        i, 3, 2, "devnet", "aa".repeat(32), "42".repeat(32), vector.getString("intent"),
        vector.getString("plan"), vector.getString("transact"), vector.getString("account"),
        vector.getString("body"), chain.toString())

    @Test fun eitherBackupCanApproveButOneShareCannotAuthorize() {
        for (pair in listOf(listOf(1, 2), listOf(1, 3), listOf(2, 3))) approve(pair)
    }

    private fun approve(pair: List<Int>) {
        val reviews = pair.map { SolanaEngine.document("reviewPrivatePayment", *args(it)) }
        val digest = reviews.first().getString("digest")
        for (review in reviews) {
            assertEquals("200000000", review.getString("amount"))
            assertEquals("SOL", review.getString("asset"))
            assertFalse(review.getBoolean("public"))
            assertEquals(digest, review.getString("digest"))
        }
        val nonces = pair.associateWith { SolanaEngine.document("sol_nonces", local(it).toString(), digest) }
        val commitments = JSONObject().apply {
            pair.forEach { put(it.toString(), nonces.getValue(it).getString("commitments")) }
        }
        val shares = JSONObject()
        for (i in pair) {
            val round = doc("now" to evidence.getLong("now"), "cluster" to "devnet", "keyPackage" to local(i),
                "nonces" to nonces.getValue(i).getString("nonces"), "commitments" to commitments)
            val actual = SolanaEngine.document("signPrivatePayment", *args(i), round.toString())
            assertEquals(digest, actual.getString("digest"))
            shares.put(i.toString(), actual.getString("share"))
            if (shares.length() == 1) assertThrows(EngineError::class.java) {
                SolanaEngine.call("sol_aggregate", digest, public.toString(), commitments.toString(), shares.toString())
            }
        }
        val signature = SolanaEngine.call("sol_aggregate", digest, public.toString(), commitments.toString(), shares.toString())
        assertEquals("true", SolanaEngine.call("verifyPrivateApproval", group, digest, signature))
        if (pair == listOf(1, 3) && InstrumentationRegistry.getArguments().getString("exportPublicSample") == "1") {
            val sample = doc("digest" to digest, "signature" to signature)
            InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
                .resolve("judge-public-approval.json").writeText(sample.toString(2) + "\n")
        }
        val changed = (if (digest[0] == '0') "1" else "0") + digest.drop(1)
        assertEquals("false", SolanaEngine.call("verifyPrivateApproval", group, changed, signature))
    }

    // Opt-in two-device run. Only share public commitments and signature contributions with the host.
    @Test fun approveAcrossTwoAndroidInstallations() {
        val options = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(options.containsKey("judgePeerPort"))
        val seat = checkNotNull(options.getString("judgeSeat")?.toInt()).also { require(it == 1 || it == 3) }
        val port = checkNotNull(options.getString("judgePeerPort")?.toInt())
        val token = checkNotNull(options.getString("judgeRunToken"))
        val review = SolanaEngine.document("reviewPrivatePayment", *args(seat))
        assertEquals("200000000", review.getString("amount"))
        assertFalse(review.getBoolean("public"))
        val digest = review.getString("digest")
        val nonce = SolanaEngine.document("sol_nonces", local(seat).toString(), digest)
        java.net.Socket().use { socket ->
            socket.connect(java.net.InetSocketAddress("127.0.0.1", port), 15000)
            socket.soTimeout = 45000
            val out = socket.getOutputStream().bufferedWriter()
            val input = socket.getInputStream().bufferedReader()
            fun emit(value: JSONObject) { out.write(value.toString()); out.newLine(); out.flush() }
            emit(doc("token" to token, "seat" to seat, "digest" to digest,
                "commitment" to nonce.getString("commitments")))
            val commitments = JSONObject(checkNotNull(input.readLine()))
            assertEquals(setOf("1", "3"), commitments.keys().asSequence().toSet())
            assertEquals(nonce.getString("commitments"), commitments.getString(seat.toString()))
            val round = doc("now" to evidence.getLong("now"), "cluster" to "devnet", "keyPackage" to local(seat),
                "nonces" to nonce.getString("nonces"), "commitments" to commitments)
            val share = SolanaEngine.document("signPrivatePayment", *args(seat), round.toString()).getString("share")
            assertThrows(EngineError::class.java) {
                SolanaEngine.call("sol_aggregate", digest, public.toString(), commitments.toString(),
                    doc(seat.toString() to share).toString())
            }
            emit(doc("share" to share))
            val shares = JSONObject(checkNotNull(input.readLine()))
            assertEquals(share, shares.getString(seat.toString()))
            val sig = SolanaEngine.call("sol_aggregate", digest, public.toString(), commitments.toString(), shares.toString())
            assertEquals("true", SolanaEngine.call("verifyPrivateApproval", group, digest, sig))
            emit(doc("signature" to sig, "digest" to digest))
        }
    }

    @Test fun aMissingProposalOrExpiredReviewIsRefused() {
        val noAccount = JSONObject(evidence.toString()).put("proposal", JSONObject.NULL)
        val expired = JSONObject(evidence.toString()).put("now", evidence.getLong("now") + 901)
        for (snapshot in listOf(noAccount, expired)) {
            assertThrows(EngineError::class.java) { SolanaEngine.document("reviewPrivatePayment", *args(1, snapshot)) }
        }
    }
}
