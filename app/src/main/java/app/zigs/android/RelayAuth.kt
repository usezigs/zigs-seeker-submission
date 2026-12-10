package app.zigs.android

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

internal object RelayAuth {
    private const val domain = "Zigs_RelayWrite_v1"

    fun credential(secret: String): ByteArray {
        val prk = hmac(ByteArray(32), secret.walletKeyBytes())
        return hmac(prk, domain.encodeToByteArray() + byteArrayOf(1))
    }

    fun namespace(key: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(domain.encodeToByteArray() + key).hex().take(20)

    fun fileCarrierPath(secret: String, group: String, seat: Int, walletUpdate: Boolean = false): String {
        require(walletIdPattern.matches(group) && seat in 1..2)
        val destination = if (walletUpdate) "payments/$group" else group
        val key = secret.encodeToByteArray()
        return try {
            hmac(key, "zigs/setup-pipe/v1/$destination/$seat".encodeToByteArray()).hex()
        } finally {
            key.fill(0)
        }
    }

    fun torSubmissionToken(secret: String, group: String, txid: String): String {
        require(walletIdPattern.matches(group) && txid.matches(Regex("[a-f0-9]{64}")))
        val key = secret.encodeToByteArray()
        return try {
            hmac(key, "tor-zcash-testnet-v1/$group/$txid".encodeToByteArray()).hex()
        } finally {
            key.fill(0)
        }
    }

    fun authorize(group: String, key: ByteArray, command: JSONObject): JSONObject {
        require(walletIdPattern.matches(group))
        val id = randomBytes(32).hex()
        val expires = nowMillis() / 1000 + 60
        val body = command.toString()
        require(body.encodeToByteArray().size <= 280_000) { "The wallet record is too large." }
        val payload = "$domain\n$group\n$expires\n$id\n$body".encodeToByteArray()
        return doc("op" to "authorized", "v" to 1, "body" to body, "expires" to expires,
            "id" to id, "mac" to hmac(key, payload).hex())
    }

    private fun hmac(key: ByteArray, payload: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(payload)
}
