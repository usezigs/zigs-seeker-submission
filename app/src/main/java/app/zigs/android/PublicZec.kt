package app.zigs.android

import org.json.JSONObject

internal data class PublicZecIdentity(val address: String, val keys: List<String>)

internal data class PublicZecState(val status: String, val identity: PublicZecIdentity? = null)

internal fun WalletPage.isZecWalletMove(review: PaymentReview): Boolean {
    val address = publicZec?.identity?.address ?: return false
    val recipient = review.recipients.singleOrNull() ?: return false
    return review.swap == null && recipient.to == address && recipient.memo.isEmpty()
}

internal data class PublicZecBalance(val total: Long, val outputs: Int, val more: Boolean)

internal sealed interface PublicZecFunds {
    data object Reading : PublicZecFunds
    data object Unavailable : PublicZecFunds
    data class Ready(val balance: PublicZecBalance, val at: Long? = null) : PublicZecFunds
}

internal class PublicZec(private val device: SharedWallet) {
    private val seat get() = device.index
    private val rules get() = device.rules
    private val path get() = "p2sh/$seat"
    private val lease = randomBytes(32).hex()
    private val keyPackage get() = device.local.get("keyPackage").toString()
    private val ownKey by lazy { RustEngine.call("p2shKey", keyPackage, rules.network.wire) }
    private var identity: PublicZecIdentity? = null

    suspend fun advance(records: WalletRecords): PublicZecState {
        if (!walletVerified(records)) return PublicZecState("Verify the shared Zcash wallet first.")
        val keys = rules.seats.mapNotNull { n -> key(records, n)?.let { n to it } }.toMap()
        val stored = device.local.optJSONObject("publicZecKeys") ?: JSONObject()
        if (keys.any { (n, key) -> stored.text("$n")?.let { it != key } == true }) {
            return PublicZecState("A device published a different public ZEC key. The address is unavailable.")
        }
        val own = keys[seat]
        if ((own != null && own != ownKey) || (own == null && records.hasDocument(path))) {
            return PublicZecState("This device’s published public ZEC key could not be verified.")
        }
        saveNewPins(stored, keys)
        if (own == null) publishOwnKey()
        if (keys.size < rules.devices) {
            val status = if (rules.seats.any { it !in keys && records.hasDocument("p2sh/$it") })
                "A device’s public ZEC key could not be verified."
            else "${keys.size} of ${rules.devices} devices published their public ZEC key."
            return PublicZecState(status)
        }
        val ordered = rules.seats.map(keys::getValue)
        return try {
            val checked = identity?.takeIf { it.keys == ordered } ?: groupAddress(ordered).also { identity = it }
            PublicZecState("Public ZEC address ready", checked)
        } catch (_: EngineError) {
            PublicZecState("The published keys could not make a public ZEC address on this network.")
        }
    }

    private fun groupAddress(keys: List<String>): PublicZecIdentity {
        val address = RustEngine.document("p2shAddress", rules.approvals, keys, keyPackage, rules.network.wire)
            .getString("address")
        return PublicZecIdentity(address, keys)
    }

    private fun key(records: WalletRecords, n: Int): String? {
        val part = records.signedPart("p2sh/$n", "by", "sig", listOf("v", "key")) ?: return null
        if (part.seat != n || part.fields.whole("v") != 1L) return null
        return part.fields.text("key")?.takeIf { it.length in 1..256 && it.all { c -> c in '!'..'~' } }
    }

    private fun saveNewPins(stored: JSONObject, keys: Map<Int, String>) {
        val newKeys = keys.filterKeys { !stored.has("$it") }
        if (newKeys.isEmpty()) return
        val kept = stored.copyDoc()
        newKeys.forEach { (seat, key) -> kept.put("$seat", key) }
        device.saveLocal("publicZecKeys" to kept)
    }

    private fun walletVerified(records: WalletRecords): Boolean =
        device.local.text("checkedWallet") != null && device.local.has("keyPackage") &&
            rules.seats.all { records.read("verify/$it", it)?.opt("ok") == true }

    private suspend fun publishOwnKey() {
        if (!device.relay.acquire(path, 10_000, lease)) return
        val latest = device.records()
        if (walletVerified(latest) && !latest.hasDocument(path)) {
            device.writeSigned(path, doc("v" to 1, "key" to ownKey))
        }
    }
}
