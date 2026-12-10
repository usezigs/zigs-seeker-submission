package app.zigs.android

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

internal data class PendingZcashReceipt(val txId: String, val amount: Long)

internal data class ZcashMempoolPreview(
    val receipts: List<PendingZcashReceipt>, val observedAt: Long, val elapsedAt: Long = SystemClock.elapsedRealtime(),
)

internal const val zcashMempoolRefreshMillis = 30_000L
internal const val zcashMempoolKeepMillis = 120_000L
private const val zcashMoneyLimit = 2_100_000_000_000_000L

internal fun WalletPage.pendingZcashReceipts(now: Long = SystemClock.elapsedRealtime()): List<PendingZcashReceipt> {
    val snapshot = zcashMempool ?: return emptyList()
    if (now - snapshot.elapsedAt !in 0 until zcashMempoolKeepMillis) return emptyList()
    val known = received.mapTo(mutableSetOf()) { it.txid }
    return snapshot.receipts.filterNot { it.txId in known }
}

internal suspend fun readZcashMempool(lightWallet: LightWallet, ufvk: String, network: WalletNetwork): List<JSONObject> {
    val batch = mutableListOf<String>()
    val transactions = mutableSetOf<String>()
    val candidates = mutableListOf<JSONObject>()
    var remaining = 20_000
    var chunkBytes = 0
    fun inspectBatch() {
        if (batch.isEmpty()) return
        val result = RustEngine.document("walletMempoolInspect", ufvk, network.wire, JSONArray(batch), remaining)
        remaining = result.getInt("remaining")
        for (match in result.getJSONArray("matched").documents()) {
            val id = match.getString("txid")
            if (transactions.add(id)) {
                match.getJSONArray("notes").documents().forEach { candidates += it.put("txid", id) }
            }
        }
        batch.clear()
        chunkBytes = 0
    }

    lightWallet.mempool { frame ->
        batch += frame.base64()
        chunkBytes += frame.size
        if (batch.size == 16 || chunkBytes >= 512 * 1_024) inspectBatch()
        remaining > 0
    }
    inspectBatch()
    return candidates
}

internal fun unminedZcashReceipts(group: String, candidates: List<JSONObject>): List<PendingZcashReceipt> {
    if (candidates.isEmpty()) return emptyList()
    val notes = JSONArray(RustEngine.call("walletMempoolUnmined", group, JSONArray(candidates))).documents()
    val byTx = linkedMapOf<String, Long>()
    val commitments = mutableSetOf<String>()
    var total = 0L
    for (note in notes) {
        if (!commitments.add(note.getString("commitment"))) continue
        val value = note.getLong("value")
        require(value in 1..zcashMoneyLimit && total + value <= zcashMoneyLimit) { "Invalid incoming payment total." }
        total += value
        val id = note.getString("txid")
        byTx[id] = (byTx[id] ?: 0L) + value
    }
    return byTx.map { (id, value) -> PendingZcashReceipt(id, value) }
}
