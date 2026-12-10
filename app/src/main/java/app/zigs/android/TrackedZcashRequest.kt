package app.zigs.android

import java.net.URI

import java.security.MessageDigest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

private val requestIdPattern = Regex("[a-f0-9]{32}")
private val encodedRequestPattern = Regex("[A-Za-z0-9_-]{1,1800}")
private val requestAmountPattern = Regex("[1-9][0-9]{0,15}")
private val requestAddressPattern = Regex("(u1|utest1|uregtest1)[a-z0-9]{40,298}")
private const val requestFragmentPrefix = "request/"
private const val maxZecRequest = 2_100_000_000_000_000L

internal data class TrackedZcashRequest(
    val id: String,
    val network: WalletNetwork,
    val address: String,
    val amount: Long,
) {
    init {
        require(requestIdPattern.matches(id) && requestAddressPattern.matches(address)
            && address.length <= 300 && amount in 1..maxZecRequest) { "This payment request is invalid." }
    }

    val memo get() = "Zigs request $id"
    val proposalNote get() = "Payment request $id"
    val recipient get() = PaymentRecipient(address, amount, memo)

    // Field order matches the web's canonical keys when computing a proposal identifier.
    fun document() = doc("address" to address, "amountAtomic" to amount.toString(),
        "asset" to "ZEC", "id" to id, "memo" to memo, "network" to network.wire,
        "route" to "zec-shielded", "version" to 1)

    fun proposalId(walletId: String): String {
        require(walletIdPattern.matches(walletId))
        val canonical = doc("purpose" to "payment-request", "request" to document(), "walletId" to walletId)
        return MessageDigest.getInstance("SHA-256").digest(canonical.toString().encodeToByteArray()).hex().take(20)
    }

    fun link(origin: HttpUrl): String {
        val compact = JSONArray(listOf(id, if (network == WalletNetwork.Mainnet) "m" else "t", address, amount.toString()))
        return origin.newBuilder().username("").password("").query(null)
            .fragment(requestFragmentPrefix + compact.toString().encodeToByteArray().base64Url()).build().toString()
    }

    fun requireShieldedAddress(): String {
        val normalized = canonicalRequestAddress(address)
        require(normalized != null && normalized.startsWith(network.addressPrefix)) {
            "The request needs a private address on ${network.label}."
        }
        return normalized
    }

    companion object {
        fun read(document: JSONObject): TrackedZcashRequest {
            require(document.whole("version") == 1L && document.text("asset") == "ZEC" &&
                document.text("route") == "zec-shielded") { "This payment request is invalid." }
            val id = document.getString("id")
            require(document.text("memo") == "Zigs request $id") { "The request reference did not match." }
            return TrackedZcashRequest(id, WalletNetwork.parse(document.getString("network")),
                document.getString("address"), parseRequestAmount(document.text("amountAtomic")))
        }

        fun fromLink(link: String): TrackedZcashRequest {
            require(link.length <= 2500) { "This payment request link is too long." }
            val text = link.trim()
            val encoded = if (text.startsWith("zigs:")) nativeRequestPayload(text) else webRequestPayload(text)
            require(encoded != null && encodedRequestPattern.matches(encoded)) {
                "Open or paste the complete Zigs payment request link."
            }
            val data = try {
                val json = java.util.Base64.getUrlDecoder().decode(encoded).decodeToString(throwOnInvalidSequence = true)
                val parser = JSONTokener(json)
                parser.nextValue().also { require(parser.nextClean() == '\u0000') }
            } catch (_: Exception) {
                throw WalletFlowError("This payment request could not be read.")
            }
            return when (data) {
                is JSONArray -> {
                    require(data.length() == 4 && (0..3).all { data.opt(it) is String }) { "This payment request is invalid." }
                    val network = when (data.getString(1)) {
                        "m" -> WalletNetwork.Mainnet
                        "t" -> WalletNetwork.Testnet
                        else -> throw WalletFlowError("This payment request names an unknown network.")
                    }
                    TrackedZcashRequest(data.getString(0), network, data.getString(2), parseRequestAmount(data.getString(3)))
                }
                is JSONObject -> read(data).also {
                    require(data.keys().asSequence().toSet() == it.document().keys().asSequence().toSet()) {
                        "This payment request contains unsupported fields."
                    }
                }
                else -> throw WalletFlowError("This payment request is invalid.")
            }
        }

        private fun webRequestPayload(text: String): String? {
            val url = text.toHttpUrlOrNull() ?: return null
            if ((!url.isHttps && url.host !in setOf("localhost", "127.0.0.1", "::1")) ||
                url.username.isNotEmpty() || url.password.isNotEmpty()) return null
            return url.fragment?.takeIf { it.startsWith(requestFragmentPrefix) }?.removePrefix(requestFragmentPrefix)
        }

        private fun nativeRequestPayload(text: String): String? {
            val uri = runCatching { URI(text) }.getOrNull() ?: return null
            if (uri.scheme != "zigs" || uri.rawAuthority != "pay" || uri.rawQuery != null || uri.rawFragment != null) {
                return null
            }
            val prefix = "/$requestFragmentPrefix"
            return uri.rawPath?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
        }
    }
}

private fun parseRequestAmount(value: String?): Long {
    require(value != null && requestAmountPattern.matches(value)) { "This payment request names an invalid amount." }
    return value.toLong()
}

internal enum class TrackedRequestStatus(val label: String) {
    Unknown("Refresh the receiving wallet to check payment status."),
    Unpaid("No confirmed matching payment found."),
    MemoPending("Waiting to read the memo of a received payment with this amount."),
    Confirming("Matching payment is confirming."),
    Paid("A confirmed matching payment was received."),
    Duplicate("More than one matching payment was received."),
}

internal data class TrackedRequestSettlement(val status: TrackedRequestStatus, val txId: String? = null)

internal fun TrackedZcashRequest.settlement(received: List<ReceivedPayment>, current: Boolean): TrackedRequestSettlement {
    if (!current) return TrackedRequestSettlement(TrackedRequestStatus.Unknown)
    val exact = received.filter { it.amount == amount && memo in it.memos }.distinctBy { it.txid }
    val confirmed = exact.filter { it.confirmed }
    return when {
        confirmed.size > 1 -> TrackedRequestSettlement(TrackedRequestStatus.Duplicate, confirmed.first().txid)
        confirmed.isNotEmpty() -> TrackedRequestSettlement(TrackedRequestStatus.Paid, confirmed.first().txid)
        exact.isNotEmpty() -> TrackedRequestSettlement(TrackedRequestStatus.Confirming)
        received.any { it.amount == amount && it.memoPending } -> TrackedRequestSettlement(TrackedRequestStatus.MemoPending)
        else -> TrackedRequestSettlement(TrackedRequestStatus.Unpaid)
    }
}

internal data class TrackedRequestsPage(
    val origin: HttpUrl,
    val requests: List<TrackedZcashRequest>,
    val unreadable: Int,
    val saved: String? = null,
)

internal class TrackedRequests(private val device: SharedWallet) {
    fun read(records: WalletRecords, address: String, saved: String? = null): TrackedRequestsPage {
        val ids = records.ids("payment-requests")
        val requests = ids.mapNotNull { id ->
            try {
                records.paymentRequest(id)?.let(TrackedZcashRequest::read)?.takeIf {
                    it.id == id && it.network == device.rules.network && it.address == address
                }
            } catch (_: Exception) {
                null
            }
        }
        return TrackedRequestsPage(device.relayAddress.toHttpUrl(), requests, ids.size - requests.size, saved)
    }

    suspend fun save(request: TrackedZcashRequest, address: String, records: WalletRecords) {
        require(request.network == device.rules.network && request.address == address) {
            "Open the original receiving wallet to save this request."
        }
        request.requireShieldedAddress()
        val existing = records.paymentRequest(request.id)
        if (existing != null) {
            require(TrackedZcashRequest.read(existing) == request) { "A different request has this reference." }
        } else {
            device.relay.write("payment-requests/${request.id}", request.document())
        }
    }
}
