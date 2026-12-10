package app.zigs.android

import org.json.JSONObject

internal enum class NetworkMessageDelivery(val label: String) {
    Unverified("Submission unverified"), Submitted("Submitted"), Included("Included on chain"), Expired("Expired");

    val holdsFunds get() = this == Unverified || this == Submitted
}

internal data class NetworkMessageReview(
    val id: String, val network: WalletNetwork, val contact: NetworkMessageContact, val text: String,
    val fee: Long, val parts: Int, val expiry: Long,
)

internal data class NetworkMessageSent(
    val txId: String, val index: Long, val text: String, val fee: Long, val expiry: Long,
    val noteValue: Long, val change: Long, val recordedAt: Long, val submitted: Boolean = false,
) {
    fun encode(): JSONObject = doc("txid" to txId, "index" to index, "text" to text, "fee" to fee,
        "expiry" to expiry, "noteValue" to noteValue, "change" to change, "recordedAt" to recordedAt,
        "submitted" to submitted)

    fun delivery(observed: Boolean, currentHeight: Long?): NetworkMessageDelivery = when {
        observed -> NetworkMessageDelivery.Included
        currentHeight != null && currentHeight >= expiry + 3 -> NetworkMessageDelivery.Expired
        submitted -> NetworkMessageDelivery.Submitted
        else -> NetworkMessageDelivery.Unverified
    }

    companion object {
        fun read(value: JSONObject): NetworkMessageSent {
            val id = value.text("txid")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: damaged()
            val index = value.whole("index")?.takeIf { it in 1..2_147_483_648L } ?: damaged()
            val text = value.text("text")?.takeIf { it.length in 1..2_000 } ?: damaged()
            val fee = value.whole("fee")?.takeIf { it in 10_000..2_100_000_000_000_000L } ?: damaged()
            val expiry = value.whole("expiry")?.takeIf { it in 1..0xffff_ffff } ?: damaged()
            val note = value.whole("noteValue")?.takeIf { it in fee..2_100_000_000_000_000L } ?: damaged()
            val change = value.whole("change")?.takeIf { it == note - fee } ?: damaged()
            val at = value.whole("recordedAt")?.takeIf { it > 0 } ?: damaged()
            return NetworkMessageSent(id, index, text, fee, expiry, note, change, at, value.opt("submitted") == true)
        }

        private fun damaged(): Nothing = throw WalletFlowError("The saved outgoing message record could not be verified.")
    }
}

internal data class NetworkMessageSentView(val message: NetworkMessageSent, val delivery: NetworkMessageDelivery)
