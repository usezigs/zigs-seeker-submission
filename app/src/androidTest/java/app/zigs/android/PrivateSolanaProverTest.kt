package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.buffer
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivateSolanaProverTest {
    @Test
    fun makesTheWebFixtureProofThroughAndroidJni(): Unit = runBlocking(Dispatchers.IO) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticProof") == "1")
        val context = instrumentation.targetContext
        val fixture = context.assets.open("selftest-1x2.json").bufferedReader().use { it.readText() }
        val key = PrivateSolanaProverEngine.call("key", fixture)
        val publicKey = File(context.cacheDir, "synthetic-proving-key.zopro")
        check(publicKey.isFile) { "Stage the public 1x2 proving key in the test cache." }
        val directory = kotlin.io.path.createTempDirectory(context.cacheDir.toPath(), "synthetic-proof-").toFile()
        var downloads = 0
        val client = torSocketClient(9050).newBuilder().connectTimeout(2, TimeUnit.SECONDS).addInterceptor { chain ->
            val request = chain.request()
            assertEquals(key.getString("url"), request.url.toString())
            assertEquals("GET", request.method)
            assertNull(request.body)
            downloads++
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(publicKey.source().buffer().asResponseBody("application/octet-stream".toMediaType(), publicKey.length()))
                .build()
        }.build()
        try {
            assertThrows(IllegalArgumentException::class.java) { PairedZcashRoute(client) { false }.prover(directory) }
            val prover = PairedZcashRoute(client) { true }.prover(directory)
            val proof = prover.prove(fixture)
            assertEquals(key.getString("keySha256"), proof.getString("provingKeySha256"))
            assertEquals(1, downloads)
            assertEquals(2, proof.getJSONArray("ar").length())
            prover.prove(fixture)
            assertEquals(1, downloads)
            File(context.cacheDir, "synthetic-android-proof.json").writeText(proof.toString())

            val saved = File(directory, key.getString("file"))
            RandomAccessFile(saved, "rw").use { file ->
                val first = file.readUnsignedByte()
                file.seek(0)
                file.write(first xor 0x80)
            }
            assertThrows(WalletFlowError::class.java) {
                val input = JSONArray().put(fixture).put(saved.path)
                PrivateSolanaProverEngine.call("prove", input.toString())
            }
            prover.prove(fixture)
            assertEquals(2, downloads)
            assertThrows(WalletFlowError::class.java) {
                PrivateSolanaProverEngine.call("key", JSONObject(fixture).put("nOutputs", 4).toString())
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
