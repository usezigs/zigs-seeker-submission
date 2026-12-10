package app.zigs.android

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import org.json.JSONObject

internal class LightWallet(
    private val client: OkHttpClient, private val base: HttpUrl,
    private val network: WalletNetwork = WalletNetwork.Testnet,
) {
    @Volatile private var networkChecked = false

    fun verifyNetwork() {
        val info = call("GetLightdInfo", byteArrayOf()).single()
        if (Proto.firstText(info, 4) != network.chainName) {
            throw WalletFlowError("The chain service does not match ${network.label}.")
        }
        networkChecked = true
    }

    fun height(): Long {
        if (!networkChecked) verifyNetwork()
        val response = call("GetLatestBlock", byteArrayOf()).single()
        val height = Proto.firstInteger(response) ?: throw WalletFlowError("The chain service sent no height.")
        require(height in 1..0xffff_ffffL) { "The chain service sent an invalid height." }
        return height
    }

    fun tree(height: Long): String = call("GetTreeState", Proto.integer(1, height))
        .single().base64()

    fun blocks(from: Long, to: Long): List<String> {
        val range = Proto.bytes(1, Proto.integer(1, from)) + Proto.bytes(2, Proto.integer(1, to))
        val messages = call("GetBlockRange", range)
        require(messages.size.toLong() == to - from + 1) { "The chain service returned an incomplete range." }
        return messages.map(ByteArray::base64)
    }

    fun publicZecBalance(identity: PublicZecIdentity): PublicZecBalance {
        val result = publicZecOutputs(identity)
        return PublicZecBalance(result.getLong("total"), result.getInt("outputs"), result.getBoolean("more"))
    }

    fun publicZecOutputs(identity: PublicZecIdentity): JSONObject {
        verifyNetwork()
        val request = Proto.bytes(1, identity.address.encodeToByteArray()) + Proto.integer(3, 100)
        val reply = call("GetAddressUtxos", request).single()
        require(reply.size <= 128 * 1024) { "The public ZEC balance response is too large." }
        return RustEngine.document("publicZecBalance", network.wire, identity.address, reply.base64())
    }

    fun publicZecTransactionHeight(txId: String): Long {
        val response = transactionResponse(txId)
        return RustEngine.call("publicZecTransactionHeight", response.base64(), txId).toLong()
    }

    fun memoTransaction(txId: String): String {
        val response = transactionResponse(txId, timeoutSeconds = 4)
        return Proto.firstBytes(response, 1)?.takeIf { it.isNotEmpty() && it.size <= 2_000_000 }?.base64()
            ?: throw WalletFlowError("The chain service sent no readable transaction.")
    }

    fun confirmedTransactionHex(txId: String): String {
        val response = transactionResponse(txId, timeoutSeconds = 4, maxFrame = maxZecReceiptBytes + 1024)
        val raw = Proto.firstBytes(response, 1)?.takeIf { it.size in 1..maxZecReceiptBytes }
            ?: throw WalletFlowError("The chain service sent no readable transaction.")
        val height = RustEngine.call("publicZecTransactionHeight", response.base64(), txId).toLong()
        require(height > 0) { "The chain service did not return a confirmed transaction." }
        return raw.hex()
    }

    private fun transactionResponse(txId: String, timeoutSeconds: Long? = null, maxFrame: Int = MAX_FRAME): ByteArray {
        if (!networkChecked) verifyNetwork()
        val filter = Proto.bytes(3, txId.hexBytes().reversedArray())
        return call("GetTransaction", filter, timeoutSeconds, maxFrame).single()
    }

    fun publicZecBlock(height: Long): String =
        call("GetBlock", Proto.integer(1, height)).single().base64()

    suspend fun mempool(consume: (ByteArray) -> Boolean) = suspendCancellableCoroutine<Unit> { active ->
        require(networkChecked) { "Verify the chain service before checking incoming payments." }
        val call = request("GetMempoolTx", mempoolRequest, timeoutSeconds = 20)
        active.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (active.isActive) active.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use { verified ->
                        DataInputStream(responseBody(verified).byteStream()).use {
                            readFrames(it, verified.header("grpc-status"), maxFrame = 2_000_000) { frame, count ->
                                active.isActive && consume(frame) && count < 1_000
                            }
                        }
                    }
                }
                if (active.isActive) active.resumeWith(result)
            }
        })
    }

    fun submit(transaction: String, txid: String) {
        verifyNetwork()
        val result = call("SendTransaction", Proto.bytes(1, transaction.hexBytes())).single()
        val errorCode = Proto.firstInteger(result) ?: 0L // A protobuf success can omit the default zero.
        if (errorCode != 0L) throw WalletFlowError("The chain service rejected the transaction.")
        val reported = Proto.firstText(result, 2)?.trim()?.trim('"')
        if (reported != txid) throw WalletFlowError("The chain service did not verify the transaction ID.")
    }

    private fun call(method: String, data: ByteArray, timeoutSeconds: Long? = null,
        maxFrame: Int = MAX_FRAME,
    ): List<ByteArray> {
        return request(method, data, timeoutSeconds).execute().use { reply ->
            val frames = mutableListOf<ByteArray>()
            DataInputStream(responseBody(reply).byteStream()).use {
                readFrames(it, reply.header("grpc-status"), maxFrame) { frame, count ->
                    require(count <= 256) { "The chain service exceeded the response limit." }
                    frames += frame
                    true
                }
            }
            frames
        }
    }

    private fun responseBody(reply: Response): okhttp3.ResponseBody {
        if (!reply.isSuccessful) throw WalletFlowError("The chain service is unavailable.")
        return reply.body ?: throw WalletFlowError("The chain service sent no response.")
    }

    private fun request(method: String, data: ByteArray, timeoutSeconds: Long?): Call {
        val url = base.newBuilder().addPathSegment("cash.z.wallet.sdk.rpc.CompactTxStreamer")
            .addPathSegment(method).build()
        val bytes = Buffer().writeByte(0).writeInt(data.size).write(data).readByteArray()
        val request = Request.Builder().url(url).header("X-Grpc-Web", "1")
            .post(bytes.toRequestBody("application/grpc-web+proto".toMediaType())).build()
        val call = client.newCall(request)
        if (timeoutSeconds != null) call.timeout().timeout(timeoutSeconds, TimeUnit.SECONDS)
        return call
    }

    private fun readFrames(
        input: DataInputStream, headerStatus: String?, maxFrame: Int = MAX_FRAME,
        consume: (ByteArray, Int) -> Boolean,
    ) {
        var status = headerStatus
        var frames = 0
        var total = 0L
        while (true) {
            val flag = input.read()
            if (flag == -1) break
            val length = try { input.readInt() } catch (_: EOFException) {
                throw WalletFlowError("The chain service sent an incomplete response.")
            }
            total += length
            require(length in 0..maxFrame && total <= MAX_RESPONSE)
            val payload = ByteArray(length).also(input::readFully)
            when (flag) {
                0 -> if (!consume(payload, ++frames)) return
                128 -> {
                    val trailerStatus = payload.decodeToString().lineSequence()
                        .firstOrNull { it.substringBefore(':').equals("grpc-status", ignoreCase = true) }
                        ?.substringAfter(':')?.trim()
                    if (trailerStatus != null) status = trailerStatus
                    require(input.read() == -1) { "Unexpected data after the chain response." }
                    break
                }
                else -> throw WalletFlowError("The chain service sent an unsupported response.")
            }
        }
        if (status != "0") throw WalletFlowError("The chain service did not verify the request.")
    }

    companion object {
        private const val MAX_FRAME = 8 * 1024 * 1024
        private const val MAX_RESPONSE = 32 * 1024 * 1024
        private val mempoolRequest by lazy { RustEngine.call("walletMempoolRequest").unbase64() }
    }
}

private object Proto {
    fun integer(field: Int, number: Long): ByteArray =
        Buffer().writeByte(field shl 3).also { writeVarint(it, number) }.readByteArray()

    fun bytes(field: Int, bytes: ByteArray): ByteArray =
        Buffer().writeByte((field shl 3) or 2).also { writeVarint(it, bytes.size.toLong()) }
            .write(bytes).readByteArray()

    fun firstText(bytes: ByteArray, field: Int): String? = firstBytes(bytes, field)?.decodeToString()

    fun firstBytes(bytes: ByteArray, field: Int): ByteArray? {
        val input = Buffer().write(bytes)
        var first: ByteArray? = null
        while (!input.exhausted()) {
            val tag = readVarint(input)
            when (tag and 7) {
                0L -> readVarint(input)
                1L -> input.skip(8)
                2L -> {
                    val size = readVarint(input)
                    require(size in 0..input.size)
                    if (tag shr 3 == field.toLong()) first = input.readByteArray(size)
                    else input.skip(size)
                }
                5L -> input.skip(4)
                else -> throw WalletFlowError("The chain service sent an invalid record.")
            }
        }
        return first
    }

    fun firstInteger(bytes: ByteArray): Long? {
        val input = Buffer().write(bytes)
        var first: Long? = null
        while (!input.exhausted()) {
            val tag = readVarint(input)
            when (tag and 7) {
                0L -> {
                    val value = readVarint(input)
                    if (tag == 8L) first = value
                }
                1L -> input.skip(8)
                2L -> input.skip(readVarint(input).also { require(it >= 0) })
                5L -> input.skip(4)
                else -> throw WalletFlowError("The chain service sent an invalid record.")
            }
        }
        return first
    }

    private fun writeVarint(output: Buffer, value: Long) {
        require(value >= 0)
        var number = value
        while (number >= 128L) {
            output.writeByte(((number and 127L) or 128L).toInt())
            number = number ushr 7
        }
        output.writeByte(number.toInt())
    }

    private fun readVarint(input: Buffer): Long {
        var result = 0L
        for (shift in 0..63 step 7) {
            val byte = input.readByte().toInt() and 255
            require(shift != 63 || byte <= 1)
            result = result or ((byte and 127).toLong() shl shift)
            if (byte < 128) return result
        }
        throw WalletFlowError("The chain service sent an invalid number.")
    }
}
