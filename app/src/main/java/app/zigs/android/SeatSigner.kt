package app.zigs.android

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONArray
import org.json.JSONObject

internal object SeatSigner {
    private val privatePrefix = "302e020100300506032b657004220420".hexBytes()
    private val publicKeyPattern = Regex("[a-f0-9]{64}")

    fun generate(): Pair<String, String> {
        val privateKey = Ed25519PrivateKeyParameters(randomBytes(32), 0)
        return privateKey.generatePublicKey().encoded.hex() to (privatePrefix + privateKey.encoded).base64()
    }

    fun sign(group: String, path: String, seat: Int, key: String, fields: JSONObject): String {
        require(validFields(fields, 0)) { "The signer record contains an unsupported field." }
        val payload = RustEngine.call("docPayload", group, path, seat, fields.toString())
        return signText(payload, key)
    }

    fun signText(text: String, key: String): String {
        val payload = text.encodeToByteArray()
        val encoded = key.unbase64()
        require(encoded.size == privatePrefix.size + 32 &&
            encoded.copyOfRange(0, privatePrefix.size).contentEquals(privatePrefix))
        return Ed25519Signer().apply {
            init(true, Ed25519PrivateKeyParameters(encoded, privatePrefix.size))
            update(payload, 0, payload.size)
        }.generateSignature().base64()
    }

    fun verify(group: String, path: String, signed: SignatureFields, key: String): Boolean {
        if (!publicKeyPattern.matches(key) || signed.signature.length != 88 ||
            !validFields(signed.fields, 0)) return false
        return try {
            val payload = RustEngine.call("docPayload", group, path, signed.seat, signed.fields.toString())
            verifyText(payload, signed.signature, key)
        } catch (_: Exception) {
            false
        }
    }

    fun verifyText(text: String, signature: String, key: String): Boolean {
        if (!publicKeyPattern.matches(key) || signature.length != 88) return false
        return try {
            val payload = text.encodeToByteArray()
            Ed25519Signer().apply {
                init(false, Ed25519PublicKeyParameters(key.hexBytes(), 0))
                update(payload, 0, payload.size)
            }.verifySignature(signature.unbase64())
        } catch (_: Exception) {
            false
        }
    }

    private fun validFields(value: Any, depth: Int): Boolean {
        if (depth > 32) return false
        return when (value) {
            is JSONObject -> value.keys().asSequence().all { validFields(value.get(it), depth + 1) }
            is JSONArray -> (0 until value.length()).all { validFields(value.get(it), depth + 1) }
            is Long, is Int, is String, is Boolean -> true
            else -> value === JSONObject.NULL
        }
    }

    fun fields(data: JSONObject): JSONObject = data.copyDoc().apply {
        remove("by")
        remove("sig")
    }
}

internal data class SignatureFields(val seat: Int, val signature: String, val fields: JSONObject)
