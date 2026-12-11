package app.zigs.android.seeker

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.zigs.android.SolanaEngine
import app.zigs.android.doc
import java.security.SecureRandom
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThresholdEnrollmentTest {
    private val seats = listOf(1, 2, 3)
    private fun randomHex() = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private fun entries(ids: List<Int>, value: (Int) -> Any) = JSONObject().apply {
        ids.forEach { put(it.toString(), value(it)) }
    }

    @Test fun threeFreshParticipantsAgreeOnOneGroupAndHoldDistinctShares() {
        val group = "judge-synthetic-group"
        val safety = "12345 67890 12345 67890 12345 67890"
        val cluster = "devnet"
        val parts = seats.associateWith { doc("r" to randomHex(), "boxPk" to randomHex()) }
        val first = seats.associateWith { SolanaEngine.document("sol_dkg1", it, 3, 2) }
        fun pkg(i: Int) = first.getValue(i).getJSONObject("package")
        val documents = entries(seats) { id ->
            val part = parts.getValue(id)
            doc("package" to pkg(id), "commit" to SolanaEngine.call("sol_commit", group, id,
                part.getString("boxPk"), cluster, part.getString("r")))
        }
        val echo = SolanaEngine.call("sol_echo", group, safety, cluster, documents.toString())
        val second = seats.associateWith { id -> SolanaEngine.document("sol_dkg2",
            first.getValue(id).getJSONObject("secret").toString(), entries(seats - id, ::pkg).toString()) }
        val wallets = seats.map { id ->
            val ctx = doc("walletId" to group, "safety" to safety, "cluster" to cluster, "seat" to id,
                "echo" to echo, "peerEchoes" to entries(seats - id) { echo }, "parts" to entries(seats, parts::getValue))
            val inbox = entries(seats - id) { second.getValue(it).getJSONObject("outgoing").getJSONObject(id.toString()) }
            SolanaEngine.document("sol_dkg3", second.getValue(id).getJSONObject("secret").toString(),
                documents.toString(), inbox.toString(), ctx.toString())
        }
        assertEquals(1, wallets.map { it.getString("group_key") }.distinct().size)
        assertEquals(3, wallets.map { it.getJSONObject("key_package").getString("signing_share") }.distinct().size)
        assertTrue(wallets.all { it.getJSONObject("key_package").getInt("min_signers") == 2 })
    }
}
