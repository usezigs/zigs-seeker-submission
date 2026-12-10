package app.zigs.android.seeker

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import com.solanamobile.seedvault.Bip44DerivationPath
import com.solanamobile.seedvault.BipLevel
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

// Dedicated Seed Vault derivation path for air-gapped Zigs co-signing (distinct from recovery 49177' and normal wallets).
internal object AirgapSeedVaultPath {
    const val account = 49_178
    val uri by lazy {
        Bip44DerivationPath.newBuilder()
            .setAccount(BipLevel(account, true))
            .setChange(BipLevel(0, true))
            .build()
            .toUri()
    }
}

internal data class AirgapDeviceState(val airplaneMode: Boolean, val hasNetwork: Boolean) {
    val airgapped: Boolean get() = airplaneMode && !hasNetwork
}

internal fun readAirgapDeviceState(context: Context): AirgapDeviceState {
    val airplane = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
    val connected = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    return AirgapDeviceState(airplaneMode = airplane, hasNetwork = connected)
}

internal data class AirgapRequest(
    val id: String,
    val network: String,
    val wallet: String,
    val recipient: String,
    val amount: String,
    val asset: String,
    val memo: String,
    val digestHex: String,
) {
    fun signingPayload(): ByteArray =
        "zigs-airgap-v1\n$id\n$network\n$wallet\n$recipient\n$amount\n$asset\n$memo\n$digestHex".encodeToByteArray()

    fun encode(): String = listOf(
        "zigs-ag-req", "1", id, b64u(network), b64u(wallet), b64u(recipient), b64u(amount), b64u(asset), b64u(memo), digestHex,
    ).joinToString("|")

    companion object {
        fun create(
            network: String,
            wallet: String,
            recipient: String,
            amount: String,
            asset: String = "SOL",
            memo: String = "",
        ): AirgapRequest {
            val cleanTo = recipient.trim()
            val cleanAmt = amount.trim()
            require(cleanTo.length in 16..128) { "Enter a valid recipient address." }
            require(cleanAmt.toBigDecimalOrNull()?.let { it.signum() > 0 } == true) { "Enter an amount above 0." }
            val idBytes = ByteArray(8).also { SecureRandom().nextBytes(it) }
            val id = idBytes.joinToString("") { "%02x".format(it) }
            val canonical = "$id|$network|$wallet|$cleanTo|$cleanAmt|$asset|$memo"
            val digestHex = sha256Hex(canonical.encodeToByteArray())
            return AirgapRequest(id, network, wallet.ifBlank { "Zigs wallet" }, cleanTo, cleanAmt, asset, memo.trim(), digestHex)
        }

        fun decode(raw: String): AirgapRequest {
            val parts = raw.trim().split("|")
            require(parts.size == 10 && parts[0] == "zigs-ag-req" && parts[1] == "1") {
                "Not a Zigs air-gap signing request."
            }
            val req = AirgapRequest(
                id = parts[2],
                network = unb64u(parts[3]),
                wallet = unb64u(parts[4]),
                recipient = unb64u(parts[5]),
                amount = unb64u(parts[6]),
                asset = unb64u(parts[7]),
                memo = unb64u(parts[8]),
                digestHex = parts[9],
            )
            val expected = sha256Hex("${req.id}|${req.network}|${req.wallet}|${req.recipient}|${req.amount}|${req.asset}|${req.memo}".encodeToByteArray())
            require(req.digestHex == expected) { "Signing request digest mismatch — payload may be corrupted." }
            return req
        }
    }
}

internal data class AirgapResponse(
    val id: String,
    val digestHex: String,
    val signerPubkeyHex: String,
    val signatureBase64: String,
    val hardware: String,
) {
    fun encode(): String = listOf(
        "zigs-ag-sig", "1", id, digestHex, signerPubkeyHex, signatureBase64, b64u(hardware),
    ).joinToString("|")

    companion object {
        fun decode(raw: String): AirgapResponse {
            val parts = raw.trim().split("|")
            require(parts.size == 7 && parts[0] == "zigs-ag-sig" && parts[1] == "1") {
                "Not a Zigs air-gap signature."
            }
            return AirgapResponse(
                id = parts[2],
                digestHex = parts[3],
                signerPubkeyHex = parts[4],
                signatureBase64 = parts[5],
                hardware = unb64u(parts[6]),
            )
        }
    }
}

private fun b64u(text: String): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(text.encodeToByteArray())

private fun unb64u(encoded: String): String =
    Base64.getUrlDecoder().decode(encoded).decodeToString()

// Local Ed25519 signer/verifier (used for emulator testing and cryptographic verification on the online device).
internal object AirgapCrypto {
    fun generateKeypair(): Pair<ByteArray, ByteArray> {
        val seed = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val priv = Ed25519PrivateKeyParameters(seed, 0)
        return seed to priv.generatePublicKey().encoded
    }

    fun signLocal(seed: ByteArray, request: AirgapRequest): AirgapResponse {
        val priv = Ed25519PrivateKeyParameters(seed, 0)
        val pub = priv.generatePublicKey().encoded
        val payload = request.signingPayload()
        val sig = Ed25519Signer().apply {
            init(true, priv)
            update(payload, 0, payload.size)
        }.generateSignature()
        return AirgapResponse(
            id = request.id,
            digestHex = request.digestHex,
            signerPubkeyHex = pub.toHex(),
            signatureBase64 = Base64.getEncoder().encodeToString(sig),
            hardware = "local_test_key",
        )
    }

    fun verify(request: AirgapRequest, response: AirgapResponse): Boolean {
        if (response.id != request.id || response.digestHex != request.digestHex) return false
        return runCatching {
            val pubBytes = response.signerPubkeyHex.fromHex()
            val sigBytes = Base64.getDecoder().decode(response.signatureBase64)
            if (pubBytes.size != 32 || sigBytes.size != 64) return false
            val payload = request.signingPayload()
            Ed25519Signer().apply {
                init(false, Ed25519PublicKeyParameters(pubBytes, 0))
                update(payload, 0, payload.size)
            }.verifySignature(sigBytes)
        }.getOrDefault(false)
    }
}

// Multi-frame QR protocol: splits payloads larger than ~240 bytes into "ZIGS-AG:<idx>/<total>:<base64url>".
internal object AirgapFrames {
    private const val prefix = "ZIGS-AG:"

    fun split(payload: String, maxChunk: Int = 220): List<String> {
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.encodeToByteArray())
        if (encoded.length <= maxChunk) return listOf("${prefix}1/1:$encoded")
        val parts = encoded.chunked(maxChunk)
        return parts.mapIndexed { i, chunk -> "${prefix}${i + 1}/${parts.size}:$chunk" }
    }

    class Assembler {
        private var total: Int = 0
        private val chunks = mutableMapOf<Int, String>()

        val received: Int get() = chunks.size
        val expected: Int get() = total

        fun reset() {
            total = 0
            chunks.clear()
        }

        // Accepts either a ZIGS-AG multi-frame chunk or raw zigs-ag-* payload (for paste/single QR). Returns completed payload or null.
        fun accept(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.startsWith("zigs-ag-")) {
                reset()
                return trimmed
            }
            if (!trimmed.startsWith(prefix)) return null
            val rest = trimmed.removePrefix(prefix)
            val colon = rest.indexOf(':')
            if (colon <= 0) return null
            val header = rest.substring(0, colon)
            val data = rest.substring(colon + 1)
            val slash = header.indexOf('/')
            if (slash <= 0) return null
            val index = header.substring(0, slash).toIntOrNull() ?: return null
            val count = header.substring(slash + 1).toIntOrNull() ?: return null
            if (count !in 1..64 || index !in 1..count) return null
            if (total != 0 && total != count) reset()
            total = count
            chunks[index] = data
            if (chunks.size < total) return null
            val combined = (1..total).joinToString("") { chunks.getValue(it) }
            reset()
            return Base64.getUrlDecoder().decode(combined).decodeToString()
        }
    }
}

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

internal fun String.fromHex(): ByteArray {
    require(length % 2 == 0)
    return ByteArray(length / 2) { i -> substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
