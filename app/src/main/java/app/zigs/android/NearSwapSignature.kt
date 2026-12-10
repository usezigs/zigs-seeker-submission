package app.zigs.android

import java.math.BigDecimal
import java.math.BigInteger
import java.security.MessageDigest
import org.json.JSONObject

internal class NearSwapSignature(publicKey: String = managerKey) {
    private val key = NearBase58.decode(publicKey.removePrefix("ed25519:"), 32).hex()

    fun authentic(envelope: JSONObject): Boolean = try {
        val request = envelope.getJSONObject("quoteRequest")
        val quote = envelope.getJSONObject("quote")
        val timestamp = envelope.getString("timestamp")
        val fields = sortedMapOf<String, Any>("timestamp" to timestamp)
        collect(fields, request, requestCore)
        collect(fields, request, requestOptional, optional = true)
        collect(fields, quote, quoteCore)
        if (request.opt("dry") == false) collect(fields, quote, quoteLive, optional = true)
        val canonical = fields.entries.joinToString(",", "{", "}") { (name, value) ->
            "${quoted(name)}:${scalar(value)}"
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(canonical.encodeToByteArray())
        val signature = NearBase58.decode(envelope.getString("signature").removePrefix("ed25519:"), 64)
        SeatSigner.verifyText(NearBase58.encode(hash), signature.base64(), key)
    } catch (_: Exception) {
        false
    }

    private fun collect(
        fields: MutableMap<String, Any>, source: JSONObject, names: List<String>, optional: Boolean = false,
    ) {
        for (name in names) {
            val value = source.opt(name) ?: continue
            if (!optional || when (value) {
                    JSONObject.NULL, false, "" -> false
                    is Number -> value.toDouble() != 0.0
                    else -> true
                }) fields[name] = value
        }
    }

    private fun scalar(value: Any): String = when (value) {
        JSONObject.NULL -> "null"
        is Boolean -> value.toString()
        is String -> quoted(value)
        is Number -> {
            // The provider defines these fields as bounded counts or times.
            val number = BigDecimal(value.toString()).stripTrailingZeros()
            require(number.abs() <= BigDecimal("1000000000") && number.scale() <= 6)
            number.toPlainString()
        }
        else -> throw IllegalArgumentException("The signed quote contained an unknown field type.")
    }

    private fun quoted(text: String): String = buildString {
        append('"')
        text.forEachIndexed { index, char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    val paired = when {
                        char.isHighSurrogate() -> text.getOrNull(index + 1)?.isLowSurrogate() == true
                        char.isLowSurrogate() -> text.getOrNull(index - 1)?.isHighSurrogate() == true
                        else -> true
                    }
                    if (char.code < 32 || !paired) {
                        append("\\u")
                        append(char.code.toString(16).padStart(4, '0'))
                    } else append(char)
                }
            }
        }
        append('"')
    }

    private companion object {
        const val managerKey = "reYaWhvwu8Jzo3WUM3zhn6VrhuMEF4eADL17qtRVifc"
        val requestCore = listOf("dry", "swapType", "slippageTolerance", "originAsset", "depositType",
            "destinationAsset", "amount", "refundTo", "refundType", "recipient", "recipientType", "deadline")
        val requestOptional = listOf("quoteWaitingTimeMs", "referral", "virtualChainRecipient",
            "virtualChainRefundRecipient", "customRecipientMsg")
        val quoteCore = listOf("amountIn", "amountInFormatted", "amountInUsd", "minAmountIn", "amountOut",
            "amountOutFormatted", "amountOutUsd", "minAmountOut")
        val quoteLive = listOf("depositAddress", "depositMemo", "deadline", "timeWhenInactive", "timeEstimate",
            "refundFee", "withdrawFee")
    }
}

internal object NearBase58 {
    private const val alphabet = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    private val base = BigInteger.valueOf(58)

    fun encode(bytes: ByteArray): String {
        var value = BigInteger(1, bytes)
        return buildString {
            while (value.signum() != 0) {
                val (rest, digit) = value.divideAndRemainder(base)
                append(alphabet[digit.toInt()])
                value = rest
            }
            repeat(bytes.takeWhile { it == 0.toByte() }.size) { append('1') }
            reverse()
        }
    }

    fun decode(text: String, size: Int): ByteArray {
        require(text.length in 1..100)
        val bytes = decodedMagnitude(text)
        require(bytes.size <= size)
        return (ByteArray(size - bytes.size) + bytes).also { require(encode(it) == text) }
    }

    fun instructionTag(text: String): Int? {
        if (text.length !in 1..2_048) return null
        return if (text.startsWith('1')) 0 else decodedMagnitude(text).firstOrNull()?.toInt()?.and(255)
    }

    private fun decodedMagnitude(text: String): ByteArray {
        val value = text.fold(BigInteger.ZERO) { result, digit ->
            val index = alphabet.indexOf(digit)
            require(index >= 0)
            result * base + BigInteger.valueOf(index.toLong())
        }
        return value.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
    }
}
