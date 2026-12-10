package app.zigs.android

import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONObject

internal class CardsIdentity private constructor(
    val payer: String, private val pkcs8: String, val backupVerified: Boolean,
) {
    val ownerId get() = "ed25519:$payer"

    fun sign(message: String): ByteArray = SeatSigner.signText(message, pkcs8).unbase64()

    fun signMessage(message: ByteArray): ByteArray {
        val encoded = pkcs8.unbase64()
        return try {
            Ed25519Signer().apply {
                init(true, Ed25519PrivateKeyParameters(encoded, encoded.size - 32))
                update(message, 0, message.size)
            }.generateSignature()
        } finally {
            encoded.fill(0)
        }
    }

    fun saved() = doc("payer" to payer, "pkcs8" to pkcs8, "backupVerified" to backupVerified)

    fun backup(passphrase: String, confirmation: String): String {
        val pass = normalize(passphrase)
        require(pass == normalize(confirmation)) { "The passphrases do not match." }
        require(validPassphrase(pass)) { "Use at least 16 characters with 8 different characters." }
        val salt = randomBytes(16)
        val iv = randomBytes(12)
        val payload = doc("kind" to kind, "payer" to payer, "pkcs8" to pkcs8).toString().encodeToByteArray()
        val box = try {
            cipher(Cipher.ENCRYPT_MODE, pass, salt, iv, rounds).doFinal(payload)
        } finally {
            payload.fill(0)
        }
        return doc("kind" to kind, "payer" to payer, "iterations" to rounds,
            "salt" to salt.base64(), "iv" to iv.base64(), "box" to box.base64()).toString()
    }

    companion object {
        const val maximumSize = 16_384
        private const val kind = "zigs-cards-backup-v1"
        private const val rounds = 600_000
        private const val keyCheck = "Zigs live card backup key check v1"

        fun create(): CardsIdentity {
            val (public, private) = SeatSigner.generate()
            return CardsIdentity(NearBase58.encode(public.hexBytes()), private, false)
        }

        fun read(saved: JSONObject): CardsIdentity = checked(saved, saved.opt("backupVerified") == true)

        fun restore(content: ByteArray, passphrase: String): CardsIdentity = try {
            require(content.size in 1..maximumSize)
            val envelope = JSONObject(content.decodeToString(throwOnInvalidSequence = true))
            val salt = envelope.getString("salt").unbase64()
            val iv = envelope.getString("iv").unbase64()
            val iterations = envelope.whole("iterations")
            require(envelope.text("kind") == kind && salt.size == 16 && iv.size == 12 &&
                iterations != null && iterations in 100_000..1_000_000)
            val payload = cipher(Cipher.DECRYPT_MODE, normalize(passphrase), salt, iv, iterations.toInt())
                .doFinal(envelope.getString("box").unbase64())
            try {
                val data = JSONObject(payload.decodeToString(throwOnInvalidSequence = true))
                require(data.text("kind") == kind && data.getString("payer") == envelope.getString("payer"))
                checked(data, verified = true)
            } finally {
                payload.fill(0)
            }
        } catch (_: Exception) {
            throw WalletFlowError("The card wallet backup could not be opened. Check the file and passphrase.")
        }

        fun validPassphrase(text: String): Boolean {
            val points = normalize(text).codePoints().toArray()
            return points.size >= 16 && points.distinct().size >= 8
        }

        private fun checked(data: JSONObject, verified: Boolean): CardsIdentity {
            val payer = data.getString("payer")
            val private = data.getString("pkcs8")
            val public = NearBase58.decode(payer, 32).hex()
            require(SeatSigner.verifyText(keyCheck, SeatSigner.signText(keyCheck, private), public)) {
                "The saved card wallet key does not match its address."
            }
            return CardsIdentity(payer, private, verified)
        }

        private fun normalize(text: String) = Normalizer.normalize(text, Normalizer.Form.NFC)

        private fun cipher(mode: Int, passphrase: String, salt: ByteArray, iv: ByteArray, iterations: Int): Cipher {
            val pass = passphrase.toCharArray()
            val params = PBEKeySpec(pass, salt, iterations, 256)
            pass.fill('\u0000')
            val key = try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(params).encoded
            } finally {
                params.clearPassword()
            }
            return try {
                Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
                }
            } finally {
                key.fill(0)
            }
        }
    }
}
