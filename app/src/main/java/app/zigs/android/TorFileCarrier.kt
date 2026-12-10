package app.zigs.android

import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

internal enum class FileTransferDirection {
    Send, Receive,
}

internal data class FileTorProgress(val direction: FileTransferDirection, val step: TorCheckStep?) {
    val message: String get() = when (step) {
        TorCheckStep.Connect -> "Connecting through Tor…"
        TorCheckStep.Exit -> "Verifying the Tor exit…"
        else -> if (direction == FileTransferDirection.Send) "Waiting for the other phone to receive…"
            else "Waiting for the other phone to send…"
    }
}

internal class TorFileCarrier(client: OkHttpClient) {
    init {
        require(client.proxy?.type() == Proxy.Type.SOCKS && !client.followRedirects && !client.followSslRedirects &&
            !client.retryOnConnectionFailure)
    }

    private val transport = client.newBuilder()
        .callTimeout(115, TimeUnit.SECONDS).readTimeout(110, TimeUnit.SECONDS).writeTimeout(105, TimeUnit.SECONDS)
        .build()

    suspend fun exchange(path: String, outbound: String?, packetLimit: Int): String? {
        require(path.matches(pathPattern) && packetLimit in 1..maximumPacket)
        val request = Request.Builder().url(carrier.newBuilder().addPathSegment(path).build())
        if (outbound != null) {
            val payload = outbound.encodeToByteArray()
            require(payload.size in 1..packetLimit)
            request.post(payload.toRequestBody(octets))
        }
        val call = transport.newCall(request.build())
        return suspendCancellableCoroutine { result ->
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, error: IOException) {
                    if (result.isActive) result.resumeWithException(unavailable())
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val packet = response.use { readReply(it, outbound == null, packetLimit) }
                        if (result.isActive) result.resume(packet)
                    } catch (_: Exception) {
                        if (result.isActive) result.resumeWithException(unavailable())
                    }
                }
            })
        }
    }

    private fun readReply(response: Response, receive: Boolean, limit: Int): String? {
        if (response.code != 200) throw unavailable()
        val maximum = if (receive) limit else 8192
        val body = response.body ?: throw unavailable()
        if (body.contentLength() > maximum) throw unavailable()
        val bytes = body.byteStream().readNBytes(maximum + 1)
        if (bytes.size > maximum || receive && bytes.isEmpty()) throw unavailable()
        return if (receive) bytes.decodeToString(throwOnInvalidSequence = true) else null
    }

    private fun unavailable() = WalletFlowError("The Tor transfer did not finish. Retry or exchange the file manually.")

    private companion object {
        val carrier = "https://ppng.io/".toHttpUrl()
        val pathPattern = Regex("[0-9a-f]{64}")
        val octets = "application/octet-stream".toMediaType()
        const val maximumPacket = 24_000_000
    }
}
