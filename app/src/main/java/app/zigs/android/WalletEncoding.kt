package app.zigs.android

import java.security.SecureRandom
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

internal val walletIdPattern = Regex("[a-f0-9]{20}")
private val hexChars = "0123456789abcdef"
private val random = SecureRandom()

internal fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)
internal fun ByteArray.hex(): String = buildString(size * 2) {
    for (byte in this@hex) {
        append(hexChars[(byte.toInt() and 255) shr 4])
        append(hexChars[byte.toInt() and 15])
    }
}
internal fun String.hexBytes(): ByteArray {
    require(length % 2 == 0 && all { it in hexChars })
    return ByteArray(length / 2) { offset ->
        ((hexChars.indexOf(this[offset * 2]) shl 4) + hexChars.indexOf(this[offset * 2 + 1])).toByte()
    }
}

internal fun ByteArray.base64(): String = Base64.getEncoder().encodeToString(this)
internal fun String.unbase64(): ByteArray = Base64.getDecoder().decode(this)
internal fun ByteArray.base64Url(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(this)
internal fun String.walletKeyBytes(): ByteArray {
    require(matches(Regex("[A-Za-z0-9_-]{43}"))) { "The invite key is invalid." }
    return Base64.getUrlDecoder().decode(this).also {
        require(it.size == 32 && it.base64Url() == this) { "The invite key is invalid." }
    }
}

internal fun doc(vararg fields: Pair<String, Any?>): JSONObject =
    JSONObject().apply { fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) } }

internal fun JSONObject.text(key: String) = opt(key) as? String
internal fun JSONObject.whole(key: String): Long? = when (val value = opt(key)) {
    is Int -> value.toLong()
    is Long -> value
    else -> null
}
internal fun JSONObject.copyDoc() = JSONObject(toString())
internal fun JSONArray.documents(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
internal fun nowMillis() = System.currentTimeMillis()
