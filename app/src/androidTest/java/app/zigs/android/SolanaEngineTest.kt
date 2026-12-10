package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SolanaEngineTest {
    @Test
    fun nativeVerifierMatchesTheWebVectors() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        for (vector in listOf("mainnet-s3-send-usdc", "mainnet-changed-data")) {
            val input = listOf("msg", "intent", "pins", "chain").map { suffix ->
                assets.open("$vector.$suffix").use { it.readBytes().hex() }
            }
            val actual = SolanaEngine.call("plain_check_message", *input.toTypedArray())
            val expected = assets.open("$vector.answer").bufferedReader().use { it.readText() }
            assertEquals(vector, expected.trimEnd(), actual.trimEnd())
            if (vector == "mainnet-s3-send-usdc") {
                assertEquals(input[0], SolanaEngine.call("plain_compile_message", input[1], input[2]))
                assertTrue(SolanaEngine.call("plain_reads", input[1], input[2]).lineSequence()
                    .any { it.startsWith("source\t") })
                checkChainBridge(input[1], input[2], input[3])
            }
        }
        assertThrows(EngineError::class.java) { SolanaEngine.call("plain_check_message", "X", "", "", "") }
        assertEquals("mainnet-plain", SolanaEngine.document("publicConfig").getString("label"))
    }

    private fun checkChainBridge(intent: String, pins: String, expected: String) {
        val chain = ByteBuffer.wrap(expected.hexBytes()).order(ByteOrder.LITTLE_ENDIAN)
        fun take(size: Int) = ByteArray(size).also { chain.get(it) }
        val genesis = take(32).hex()
        val rents = List(3) { chain.long.toString() }
        val accounts = JSONArray()
        repeat(chain.get().toInt() and 255) {
            chain.get()
            take(32)
            if (chain.get() == 0.toByte()) {
                accounts.put(JSONObject.NULL)
            } else {
                val lamports = chain.long
                val owner = take(32).hex()
                val executable = chain.get() == 1.toByte()
                val data = take(chain.int).hex()
                accounts.put(doc("lamports" to lamports, "owner" to owner, "executable" to executable, "data" to data))
            }
        }
        assertEquals(0, chain.remaining())
        assertEquals(expected, SolanaEngine.call("publicChain", intent, pins, genesis,
            rents[0], rents[1], rents[2], accounts.toString()))
    }
}
