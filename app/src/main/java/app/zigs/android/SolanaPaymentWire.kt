package app.zigs.android

import java.math.BigDecimal
import java.math.BigInteger
import org.json.JSONObject

internal enum class SolanaPaymentKind(val wire: String, val title: String, val decimals: Int = 0) {
    CreateNonce("create-nonce", "Create nonce"),
    EnableUsdc("enable-token", "Enable USDC"),
    Sol("send-sol", "Send SOL", 9),
    Usdc("send-token", "Send USDC", 6),
    Shield("shield-sol", "Make SOL private", 9),
}

internal data class SolanaReviewField(val name: String, val value: String)

internal data class SolanaWireReview(val kind: SolanaPaymentKind, val fields: List<SolanaReviewField>) {
    fun value(name: String): String? = fields.firstOrNull { it.name == name }?.value
}

internal data class SolanaPaymentInput(val kind: SolanaPaymentKind, val recipient: String, val amount: String)

internal object SolanaPaymentWire {
    private const val alphabet = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    private val radix = BigInteger.valueOf(58L)
    private val amount = Regex("[0-9]{1,20}(\\.[0-9]{1,9})?")
    private val maximum = BigInteger("18446744073709551615")

    fun addressKey(input: String): String {
        require(input.length in 32..44 && input.all { it in alphabet }) { "Enter a valid Solana address." }
        val value = input.fold(BigInteger.ZERO) { number, char ->
            number.multiply(radix).add(BigInteger.valueOf(alphabet.indexOf(char).toLong()))
        }
        val leading = input.takeWhile { it == '1' }.length
        val bytes = value.toByteArray().let { if (it.first() == 0.toByte()) it.drop(1).toByteArray() else it }
        require(leading + bytes.size == 32) { "Enter a valid Solana address." }
        return (ByteArray(leading) + bytes).hex()
    }

    fun units(input: String, decimals: Int): String {
        val value = input.trim()
        require(amount.matches(value) && value.substringAfter('.', "").length <= decimals) {
            "Enter an amount with at most $decimals decimal places."
        }
        val units = BigDecimal(value).movePointRight(decimals).toBigIntegerExact()
        require(units > BigInteger.ZERO && units <= maximum) { "Enter a valid positive amount." }
        return units.toString()
    }

    fun kind(intent: String): SolanaPaymentKind? = when {
        intent.startsWith("0d") && intent.length == 74 -> SolanaPaymentKind.CreateNonce
        intent.startsWith("10") && intent.length == 68 -> SolanaPaymentKind.EnableUsdc
        intent.startsWith("0e") && intent.length == 154 -> SolanaPaymentKind.Sol
        intent.startsWith("0f") && intent.length == 156 -> SolanaPaymentKind.Usdc
        intent.startsWith("12") && intent.length == 90 -> SolanaPaymentKind.Shield
        else -> null
    }

    fun sendIndex(intent: String): Int? {
        val bytes = intent.substring(2, 10).hexBytes()
        val index = bytes.reversed().fold(0L) { total, b -> total * 256L + (b.toInt() and 255) }
        return index.takeIf { it <= Int.MAX_VALUE }?.toInt()
    }

    fun checkedReview(message: String, intent: String, pins: String, chain: String): SolanaWireReview {
        val kind = kind(intent) ?: throw WalletFlowError("This Solana payment type is unavailable.")
        val lines = SolanaEngine.call("plain_check_message", message, intent, pins, chain).lines()
        if (lines.firstOrNull() != "accepted") {
            val rule = lines.getOrNull(1)?.substringBefore('\t')?.takeIf { it.startsWith("plain-") }
            val explanation = rule?.let { "The Solana payment did not pass the $it check." }
            throw WalletFlowError(explanation ?: "The Solana payment could not be verified.")
        }
        val fields = lines.drop(1).mapNotNull { line ->
            val separator = line.indexOf(' ')
            if (separator <= 0) null else SolanaReviewField(line.take(separator), line.drop(separator + 1))
        }
        val review = SolanaWireReview(kind, fields)
        require(review.value("cluster") in setOf("mainnet", "devnet") && review.value("payer") != null && review.value("fee") != null) {
            "The Solana payment review was incomplete."
        }
        val destination = if (kind == SolanaPaymentKind.Shield) "private-owner" else "recipient"
        if (kind.decimals != 0 && (review.value("amount") == null || review.value(destination) == null)) {
            throw WalletFlowError("The Solana payment review was incomplete.")
        }
        return review
    }
}

internal fun JSONObject.solanaAmountText(key: String): String? = whole(key)?.takeIf { it >= 0 }?.toString()
