package app.zigs.android

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.time.measureTime
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

internal class PrivateSolanaProver(private val client: OkHttpClient, private val directory: File) {
    suspend fun check(request: String): Long = measureTime { prove(request) }.inWholeMilliseconds

    suspend fun prove(request: String): JSONObject {
        currentCoroutineContext().ensureActive()
        val key = Key.read(PrivateSolanaProverEngine.call("key", request))
        val file = cachedKey(key)
        currentCoroutineContext().ensureActive()
        val proof = PrivateSolanaProverEngine.call("prove", JSONArray().put(request).put(file.path).toString())
        currentCoroutineContext().ensureActive()
        return proof
    }

    private fun cachedKey(key: Key): File {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw WalletFlowError("The private Solana proving key could not be saved.")
        }
        val destination = File(directory, key.file)
        if (destination.isFile && destination.length() == key.size && destination.inputStream().use {
                digest(key, it) == key.sha256
            }) return destination

        val pending = File.createTempFile("proving-key-", ".partial", directory)
        try {
            val request = Request.Builder().url(key.url).get().build()
            // The proving-key request carries no wallet material and may only use the pinned origin.
            client.newBuilder().followRedirects(false).followSslRedirects(false).build().newCall(request)
                .execute().use { response ->
                    val body = response.body
                    if (!response.isSuccessful || body == null || body.contentLength().let { it != -1L && it != key.size }) {
                        throw WalletFlowError("The private Solana proving key could not be downloaded.")
                    }
                    val sha = body.byteStream().use { source -> pending.outputStream().use { digest(key, source, it) } }
                    if (sha != key.sha256) throw WalletFlowError("The private Solana proving key could not be verified.")
                }
            Files.move(pending.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
            return destination
        } finally {
            pending.delete()
        }
    }

    private fun digest(key: Key, source: InputStream, output: java.io.OutputStream? = null): String? {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var remaining = key.size
        while (remaining > 0) {
            val count = source.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (count <= 0) return null
            remaining -= count
            hash.update(buffer, 0, count)
            output?.write(buffer, 0, count)
        }
        if (source.read() != -1) return null
        return hash.digest().hex()
    }

    private data class Key(val file: String, val url: String, val size: Long, val sha256: String) {
        companion object {
            fun read(info: JSONObject): Key {
                val name = info.getString("file")
                val url = info.getString("url").toHttpUrl()
                val size = info.getLong("size")
                val sha256 = info.getString("sha256")
                require(name.matches(Regex("transfer_confidential_[1234568]_2\\.zopro")) &&
                    url.isHttps && url.host == "d3gbdb0egjwcw9.cloudfront.net" && url.port == 443 &&
                    url.encodedPath == "/proving-keys/78751f5d1c591777/$name" &&
                    url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null &&
                    size in 1..44_000_000 && sha256.matches(Regex("[a-f0-9]{64}"))) {
                    "The private Solana proving key is unavailable."
                }
                return Key(name, url.toString(), size, sha256)
            }
        }
    }
}

internal object PrivateSolanaProverEngine {
    init { System.loadLibrary("zigs_android_sol_prover") }

    private external fun dispatch(method: ByteArray, arguments: ByteArray): ByteArray

    fun call(method: String, input: String): JSONObject {
        val raw = dispatch(method.encodeToByteArray(), input.encodeToByteArray())
        val result = JSONObject(raw.decodeToString(throwOnInvalidSequence = true))
        if (result.has("err")) throw WalletFlowError(result.getString("err"))
        return result.getJSONObject("ok")
    }
}
