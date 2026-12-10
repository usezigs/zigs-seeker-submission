package app.zigs.android

import org.json.JSONObject

internal const val websiteSolanaChain = "solana:mainnet"
private const val transferValidityMillis = 120_000L
private val websiteAmount = Regex("(?:0|[1-9][0-9]{0,19})(?:\\.[0-9]{1,9})?")
private val websiteTransaction = Regex("[A-Za-z0-9+/]+={0,2}")

internal fun JSONObject.websiteTransferInput(): SolanaPaymentInput? {
    val kind = when (opt("asset")) {
        "sol" -> SolanaPaymentKind.Sol
        "usdc" -> SolanaPaymentKind.Usdc
        else -> return null
    }
    val recipient = text("recipient")?.takeIf(::isWebsiteSolanaAddress) ?: return null
    val amount = text("amount")?.takeIf(websiteAmount::matches) ?: return null
    if (runCatching { SolanaPaymentWire.units(amount, kind.decimals) }.isFailure) return null
    return SolanaPaymentInput(kind, recipient, amount)
}

internal fun isWebsiteTransaction(encoded: String): Boolean {
    if (encoded.length !in 176..5464 || !websiteTransaction.matches(encoded)) return false
    val bytes = runCatching { encoded.unbase64() }.getOrNull() ?: return false
    return bytes.size in 131..4096 && bytes[0] == 0x81.toByte() && bytes[1] == 2.toByte() &&
        bytes.takeLast(128).all { it == 0.toByte() } && bytes.base64() == encoded
}

internal data class WebsitePreparedTransfer(val transaction: String, val expiresAt: Long) {
    fun result(): JSONObject = doc("transaction" to transaction, "expiresAt" to expiresAt)
}

internal data class WebsitePaymentProposal(val id: String, val grant: WebsiteGrant)

internal class WebsiteTransfers(private val elapsedMillis: () -> Long) {
    private data class Entry(val draft: SolanaDraft, val deadline: Long, var claimed: Boolean = false)
    private val drafts = mutableMapOf<Pair<WebsiteGrant, String>, Entry>()

    fun prepare(grant: WebsiteGrant, draft: SolanaDraft): WebsitePreparedTransfer {
        require(draft.swap == null && draft.review.kind in setOf(SolanaPaymentKind.Sol, SolanaPaymentKind.Usdc) &&
            draft.review.value("cluster") == "mainnet") { "Choose a public Solana Mainnet payment." }
        val transaction = (draft.message.hexBytes() + ByteArray(128)).base64()
        require(isWebsiteTransaction(transaction)) { "This website payment format is unavailable." }
        val now = elapsedMillis()
        drafts.values.removeAll { !it.claimed && it.deadline <= now }
        require(drafts.none { (key, entry) -> entry.claimed && key.second == transaction }) {
            "This payment was already proposed. Check Approvals and Activity."
        }
        val key = grant to transaction
        val pending = drafts.values.count { !it.claimed }
        require(key in drafts || (drafts.size < 128 && pending < 8)) { "Finish the prepared website payments first." }
        drafts[key] = Entry(draft, now + transferValidityMillis)
        return WebsitePreparedTransfer(transaction, nowMillis() + transferValidityMillis)
    }

    fun review(grant: WebsiteGrant, transaction: String): SolanaDraft = entry(grant, transaction).draft

    fun claim(grant: WebsiteGrant, transaction: String, shown: SolanaDraft): SolanaDraft {
        val entry = entry(grant, transaction)
        require(entry.draft == shown) { "Prepare and review this payment again." }
        entry.claimed = true
        return entry.draft
    }

    fun requireLiveClaim(grant: WebsiteGrant, transaction: String, shown: SolanaDraft) {
        val entry = drafts[grant to transaction]
        require(entry != null && entry.claimed && entry.draft == shown && entry.deadline > elapsedMillis()) {
            "The prepared payment expired. Prepare and review it again."
        }
    }

    private fun entry(grant: WebsiteGrant, transaction: String): Entry =
        drafts[grant to transaction]?.takeIf { !it.claimed && it.deadline > elapsedMillis() }
            ?: throw WalletFlowError("Prepare this payment again from the connected website.")
}
