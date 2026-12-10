package app.zigs.android

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger

internal data class LiveSwapRecord(
    val quote: LiveSwapQuote, val progress: LiveSwapProgress, val zecPayout: VerifiedZecSwapPayout? = null,
    val solPayout: VerifiedSolSwapPayout? = null,
    val usdcPayout: VerifiedUsdcSwapPayout? = null,
)

internal data class UsdcSwapCredit(val txId: String, val slot: Long, val units: BigInteger)

internal data class VerifiedUsdcSwapPayout(val solTxId: String, val credits: List<UsdcSwapCredit>) {
    val units: BigInteger get() = credits.fold(BigInteger.ZERO) { sum, receipt -> sum + receipt.units }
}

internal fun verifyUsdcSwapPayout(quote: LiveSwapQuote, progress: LiveSwapProgress, deposit: String,
    rpc: PublicSolanaRpc): VerifiedUsdcSwapPayout? {
    if (quote.request.route != LiveSwapRoute.PrivateSolToUsdc || progress.status != LiveSwapStatus.PayoutReported ||
        deposit !in progress.originTxs || progress.destinationTxs.isEmpty()) return null
    rpc.verifyGenesis()
    val credits = progress.destinationTxs.distinct().filter { it != deposit }.map { hash ->
        rpc.finalizedSwapUsdc(hash, quote.request.addresses.recipient, quote.quotedAt.epochSecond) ?: return null
    }
    if (credits.isEmpty() || credits.any { it.units <= BigInteger.ZERO }) return null
    return VerifiedUsdcSwapPayout(deposit, credits)
}

internal data class ZcashSwapCredit(val txId: String, val height: Long, val zatoshi: Long)

internal data class VerifiedSolSwapPayout(val solTxId: String, val credits: List<ZcashSwapCredit>) {
    val zatoshi: BigInteger get() = credits.fold(BigInteger.ZERO) { sum, receipt ->
        sum + BigInteger.valueOf(receipt.zatoshi)
    }
}

internal fun verifySolSwapPayout(quote: LiveSwapQuote, progress: LiveSwapProgress, own: String,
    deposit: String, received: List<ReceivedPayment>): VerifiedSolSwapPayout? {
    if (quote.request.route != LiveSwapRoute.SolToZec || quote.request.addresses.recipient != own ||
        progress.status != LiveSwapStatus.PayoutReported || deposit !in progress.originTxs) return null
    val hashes = progress.destinationTxs.toSet()
    val credits = received.filter { it.confirmed && it.height > 0 && it.amount > 0 && it.txid in hashes &&
        (it.estimatedAt == null || it.estimatedAt >= quote.quotedAt.minusSeconds(1_800).toEpochMilli())
    }.distinctBy { it.txid }.map { ZcashSwapCredit(it.txid, it.height, it.amount) }
    return VerifiedSolSwapPayout(deposit, credits).takeIf { credits.isNotEmpty() }
}

internal class LiveSwapJournal(private val wallet: SharedWallet, private val provider: LiveSwapQuotes) {
    fun records(): List<LiveSwapRecord> {
        val saved = journal()
        return saved.keys().asSequence().map { id ->
            val row = saved.getJSONObject(id)
            val route = LiveSwapRoute.valueOf(row.getString("route"))
            val addresses = LiveSwapAddresses(route, row.getString("recipient"), row.getString("refund"),
                row.getString("refundLabel"))
            val input = SwapQuoteRequest(route.from, route.to, row.getString("amount"), row.getInt("slippageBps"))
            val quote = provider.restore(LiveSwapRequest(input, addresses, row.text("routing") ?: route.privacy),
                row.getString("evidence"))
            require(quote.deposit == id) { "A saved swap could not be verified." }
            val progress = LiveSwapProgress(LiveSwapStatus.valueOf(row.getString("status")),
                row.getJSONArray("originTxs").list(), row.getJSONArray("destinationTxs").list())
            LiveSwapRecord(quote, progress, row.optJSONObject("zecPayout")?.readPayout(),
                row.optJSONObject("solPayout")?.readSolPayout(), row.optJSONObject("usdcPayout")?.readUsdcPayout())
        }.sortedByDescending { it.quote.quotedAt }.toList()
    }

    fun save(quote: LiveSwapQuote) {
        val saved = journal()
        val ask = quote.request
        val row = saved.optJSONObject(quote.deposit)
        if (row != null) {
            require(row.text("evidence") == quote.evidence) { "This deposit already has different terms." }
            return
        }
        val entry = doc("route" to ask.route.name, "amount" to ask.estimate.amount,
            "slippageBps" to ask.estimate.slippageBps, "recipient" to ask.addresses.recipient,
            "refund" to ask.addresses.refund, "refundLabel" to ask.addresses.refundLabel,
            "evidence" to quote.evidence, "routing" to ask.routing, "status" to LiveSwapStatus.Unknown.name,
            "originTxs" to JSONArray(), "destinationTxs" to JSONArray())
        wallet.saveLocal(storage to saved.copyDoc().put(quote.deposit, entry))
    }

    fun update(quote: LiveSwapQuote, progress: LiveSwapProgress) {
        val saved = journal()
        val before = saved.getJSONObject(quote.deposit)
        require(before.text("evidence") == quote.evidence) { "The saved swap changed." }
        if (progress.status == LiveSwapStatus.Unknown && before.text("status") != LiveSwapStatus.Unknown.name) return
        val next = before.copyDoc().put("status", progress.status.name)
            .put("originTxs", JSONArray(progress.originTxs)).put("destinationTxs", JSONArray(progress.destinationTxs))
        if (next.toString() != before.toString()) wallet.saveLocal(storage to saved.copyDoc().put(quote.deposit, next))
    }

    fun savePayout(quote: LiveSwapQuote, payout: VerifiedZecSwapPayout) {
        val saved = journal()
        val before = saved.getJSONObject(quote.deposit)
        require(before.text("evidence") == quote.evidence) { "The saved swap changed." }
        val receipts = JSONArray(payout.credits.map {
            doc("txId" to it.txId, "slot" to it.slot, "lamports" to it.lamports)
        })
        val next = before.copyDoc().put("zecPayout", doc("zecTxId" to payout.zecTxId, "receipts" to receipts))
        if (next.toString() != before.toString()) wallet.saveLocal(storage to saved.copyDoc().put(quote.deposit, next))
    }

    fun saveSolPayout(quote: LiveSwapQuote, payout: VerifiedSolSwapPayout) {
        val saved = journal()
        val before = saved.getJSONObject(quote.deposit)
        require(before.text("evidence") == quote.evidence) { "The saved swap changed." }
        val receipts = JSONArray(payout.credits.map {
            doc("txId" to it.txId, "height" to it.height, "zatoshi" to it.zatoshi)
        })
        val next = before.copyDoc().put("solPayout", doc("solTxId" to payout.solTxId, "receipts" to receipts))
        if (next.toString() != before.toString()) wallet.saveLocal(storage to saved.copyDoc().put(quote.deposit, next))
    }

    fun saveUsdcPayout(quote: LiveSwapQuote, payout: VerifiedUsdcSwapPayout) {
        val saved = journal()
        val before = saved.getJSONObject(quote.deposit)
        require(before.text("evidence") == quote.evidence) { "The saved swap changed." }
        val receipts = JSONArray(payout.credits.map {
            doc("txId" to it.txId, "slot" to it.slot, "units" to it.units.toString())
        })
        val next = before.copyDoc().put("usdcPayout", doc("solTxId" to payout.solTxId, "receipts" to receipts))
        if (next.toString() != before.toString()) wallet.saveLocal(storage to saved.copyDoc().put(quote.deposit, next))
    }

    private fun JSONObject.readPayout() = VerifiedZecSwapPayout(getString("zecTxId"),
        getJSONArray("receipts").documents().map {
            SolanaSwapCredit(it.getString("txId"), it.getLong("slot"), it.getLong("lamports"))
        })

    private fun JSONObject.readSolPayout() = VerifiedSolSwapPayout(getString("solTxId"),
        getJSONArray("receipts").documents().map {
            ZcashSwapCredit(it.getString("txId"), it.getLong("height"), it.getLong("zatoshi"))
        })

    private fun JSONObject.readUsdcPayout() = VerifiedUsdcSwapPayout(getString("solTxId"),
        getJSONArray("receipts").documents().map {
            UsdcSwapCredit(it.getString("txId"), it.getLong("slot"), it.getString("units").toBigInteger())
        })

    private fun JSONArray.list() = (0 until length()).map(::getString)
    private fun journal() = wallet.local.optJSONObject(storage) ?: JSONObject()

    private companion object {
        const val storage = "liveSwaps"
    }
}
