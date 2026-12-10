package app.zigs.android

import android.os.SystemClock

import org.json.JSONArray
import org.json.JSONObject

internal data class ReceivedPayment(
    val txid: String, val amount: Long, val confirmed: Boolean, val height: Long, val estimatedAt: Long?,
    val memos: List<String?>, val memoPending: Boolean,
)

internal class ChainScan(
    private val group: String,
    private val lightWallet: LightWallet,
    private val cached: () -> String? = { null },
    private val save: (String?) -> Unit = {},
) {
    private var lastSaved = -1L
    private var tipSeenAt = 0L
    private var tipObservedAt = 0L
    private var nextMemoRead = 0L
    private val memoAttempts = mutableMapOf<String, Long>()
    private var outgoingSnapshot: Pair<Long, List<ZecOutgoingTransaction>>? = null
    private var walletStartBlock = 0L
    var initialized = false
        private set
    var tip = 0L
        private set
    var revision = 0L
        private set

    fun sync(wallet: JSONObject, batches: Int = 8): JSONObject {
        if (!initialized) {
            val ufvk = wallet.getString("ufvk")
            val birthday = wallet.whole("birthday") ?: throw WalletFlowError("The wallet has no starting block.")
            require(birthday > 0)
            RustEngine.call("walletOpen", group, ufvk, birthday, cached())
            walletStartBlock = birthday
            lastSaved = RustEngine.document("walletBalance", group).whole("height") ?: -1L
            initialized = true
        }
        val latest = lightWallet.height()
        if (latest != tip || tipObservedAt == 0L) {
            tipSeenAt = nowMillis()
            tipObservedAt = SystemClock.elapsedRealtime()
        }
        tip = latest
        repeat(batches) {
            val needs = RustEngine.document("walletNeeds", group)
            val tree = needs.whole("treeState")
            if (tree != null) {
                require(tree <= tip) { "Waiting for the chain service to reach the wallet's starting block." }
                RustEngine.call("walletStart", group, lightWallet.tree(tree))
            } else {
                val from = needs.whole("from") ?: throw WalletFlowError("Could not read the wallet sync state.")
                if (from > tip) return rememberBalance()
                val blocks = lightWallet.blocks(from, minOf(tip, from + 99))
                try {
                    RustEngine.call("walletBlocks", group, JSONArray(blocks), tip)
                    revision++
                } catch (error: EngineError) {
                    if (RustEngine.call("isDeepReorg", error.message.orEmpty()) == "true") {
                        close()
                        save(null)
                        throw WalletFlowError("The chain changed. Zigs will scan the wallet again.")
                    }
                    throw error
                }
            }
        }
        return rememberBalance()
    }

    private fun rememberBalance(): JSONObject {
        val balance = RustEngine.document("walletBalance", group)
        val height = balance.whole("height") ?: return balance
        if (height != lastSaved) {
            save(RustEngine.call("walletSnapshot", group))
            lastSaved = height
        }
        return balance
    }

    fun maximumSend(): Long {
        require(isCurrent()) { "Wait for the wallet to sync before sending." }
        return RustEngine.document("walletBalance", group).whole("max_send") ?: 0L
    }

    fun isCurrent(): Boolean = initialized &&
        (RustEngine.document("walletBalance", group).whole("height") ?: 0L) >= tip

    fun deadline(network: WalletNetwork, expiry: Long): ZecPaymentDeadline? =
        if (tip > 0 && expiry > 0) ZecPaymentDeadline(zecPaymentWindow(network, expiry, tip), tipObservedAt)
        else null

    fun spend(payees: JSONArray, priority: Boolean = false, after: String? = null): JSONObject =
        RustEngine.document("walletSpend", group, payees, tip, priority, after)

    fun retainsSpendInputs(original: String, proposed: String): Boolean =
        RustEngine.call("walletRetainsSpendInputs", group, original, proposed) == "true"

    fun message(to: String, text: String): JSONObject =
        RustEngine.document("walletMessage", group, to, text, tip)

    fun sessionState(pczt: String, signed: String = "", approved: String = ""): JSONObject =
        RustEngine.document("walletSessionState", group, pczt, signed, approved)

    fun canRequest(pczt: String, approvedSighash: String): Boolean {
        val state = sessionState(pczt, approved = approvedSighash)
        return state.opt("spent") == false && state.text("state") == "unknown" &&
            state.text("txid") != null
    }

    fun receivedDocuments(): List<JSONObject> =
        if (initialized) JSONArray(RustEngine.call("walletReceived", group)).documents() else emptyList()

    suspend fun mempool(ufvk: String, network: WalletNetwork): List<JSONObject> =
        readZcashMempool(lightWallet, ufvk, network)

    fun received(network: WalletNetwork): List<ReceivedPayment> =
        receivedDocuments().mapNotNull { item ->
            val txid = item.text("txid") ?: return@mapNotNull null
            val amount = item.whole("value") ?: return@mapNotNull null
            val height = item.whole("height")?.takeIf { it in 1..tip } ?: return@mapNotNull null
            val seconds = RustEngine.call("blockSpanSeconds", network.wire, height, tip).toLong()
            val at = (tipSeenAt - seconds * 1000).takeIf { it > 0 }
            val memos = item.optJSONArray("memos")?.documents().orEmpty().map { it.text("text") }
            ReceivedPayment(txid, amount, item.opt("confirmed") == true, height, at, memos, item.opt("memo_pending") == true)
        }

    fun readIncomingMemos(
        received: List<ReceivedPayment>, amounts: Set<Long>? = null, shouldContinue: () -> Boolean = { true },
    ): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < nextMemoRead || !isCurrent() || !shouldContinue()) return false
        val pending = received.asSequence().filter { it.memoPending && (amounts == null || it.amount in amounts) }
            .map { it.txid }.distinct().toList()
        memoAttempts.keys.retainAll(pending.toSet())
        if (pending.isEmpty()) return false
        nextMemoRead = now + 15_000
        var attached = false
        for (txId in pending.sortedBy { memoAttempts[it] ?: 0L }.take(2)) {
            if (!shouldContinue()) break
            memoAttempts[txId] = now
            try {
                val raw = lightWallet.memoTransaction(txId)
                val result = RustEngine.document("walletTransaction", group, txId, raw)
                if ((result.whole("attached") ?: 0) > 0) attached = true
            } catch (_: Exception) {
                // A failed read leaves the memo pending. Other candidates can be checked on the next pass.
            }
        }
        if (attached) save(RustEngine.call("walletSnapshot", group))
        return attached
    }

    fun sentIds(): Set<String> {
        if (!initialized) return emptySet()
        val sent = JSONArray(RustEngine.call("walletSent", group))
        return (0 until sent.length()).mapTo(hashSetOf()) { sent.getString(it) }
    }

    fun confirmed(txid: String): Boolean = txid in sentIds()

    fun outgoingSince(firstBlock: Long): ZecRecoveryEvidence? {
        if (!isCurrent()) return null
        val saved = outgoingSnapshot?.takeIf { it.first == revision }?.second ?: readOutgoing()
        val start = maxOf(firstBlock, walletStartBlock)
        val matching = saved.filter { it.block >= start }
        return ZecRecoveryEvidence(start, matching.size, matching.take(8))
    }

    private fun readOutgoing(): List<ZecOutgoingTransaction> {
        val saved = RustEngine.document("walletSnapshot", group).getJSONArray("sent").documents().mapNotNull { item ->
            val id = item.text("txid")?.takeIf(zcashTxId::matches) ?: return@mapNotNull null
            val block = item.whole("h")?.takeIf { it > 0 } ?: return@mapNotNull null
            ZecOutgoingTransaction(id, block)
        }.distinctBy { it.txid }.sortedByDescending { it.block }
        outgoingSnapshot = revision to saved
        return saved
    }

    fun close() {
        if (initialized) RustEngine.call("walletClose", group)
        initialized = false
        outgoingSnapshot = null
        revision++
    }
}
