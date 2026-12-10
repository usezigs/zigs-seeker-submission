package app.zigs.android

import java.math.BigDecimal
import org.json.JSONArray
import org.json.JSONObject

internal enum class SolanaDepositStatus(val label: String) {
    Unverified("Submission unverified"), Submitted("Submitted · awaiting finality"),
    Confirmed("Finalized · waiting for balance sync"), Indexed("Added to shielded balance"),
    Failed("Failed on chain"), Expired("Expired · outcome unverified");

    val pending get() = this == Unverified || this == Submitted
}

internal data class SolanaDepositDraft(
    val id: String, val identity: PrivateSolanaIdentity, val amount: Long, val fee: Long, val held: Long,
    val blockhash: SolanaBlockhash, val message: String,
)

internal data class SolanaDepositReceipt(
    val txId: String, val identity: PrivateSolanaIdentity, val amount: Long, val fee: Long,
    val status: SolanaDepositStatus, val createdAt: Long, val slot: Long? = null,
)

internal fun solAmount(lamports: Long): String =
    BigDecimal.valueOf(lamports, 9).stripTrailingZeros().toPlainString() + " SOL"

internal class PrivateSolanaDeposits(
    private val device: SharedWallet, private val identity: PrivateSolanaIdentity,
    private val rpc: PublicSolanaRpc, private val history: PrivateSolanaHistory,
) {
    private val mode get() = identity.mode
    private val material get() = device.local.getJSONObject(mode.storage)
    private val journal get() = SolanaDepositJournal(device, identity)

    suspend fun prepare(input: String): SolanaDepositDraft {
        val amount = SolanaPaymentWire.units(input, 9).toLongOrNull()
            ?: throw WalletFlowError("Enter a smaller SOL amount.")
        val keys = verifiedKeys()
        val genesis = rpc.verifyPrivatePrograms(mode)
        requireNoPending()
        val held = if (mode == SolanaSetupMode.PrivateMainnet || mode.config().text("cap") != null) checkedHoldings() else 0
        val lifetime = rpc.latestBlockhash()
        val message = SolanaEngine.document("reviewPrivateDeposit", *arguments(keys, genesis, lifetime, amount, held),
            null, material.text("feeSeed"))
            .getString("message")
        val fee = rpc.depositFee(message.hexBytes())
        verifyFunds(amount, fee)
        return SolanaDepositDraft(randomBytes(16).hex(), identity, amount, fee, held, lifetime, message)
    }

    suspend fun send(draft: SolanaDepositDraft): SolanaDepositReceipt {
        require(draft.identity == identity) { "Open the wallet that reviewed this deposit." }
        val keys = verifiedKeys()
        val genesis = rpc.verifyPrivatePrograms(mode)
        journal.entries().firstOrNull { it.draftId == draft.id }?.let { return observe(it) }
        requireNoPending()
        val held = if (mode.config().text("cap") != null) checkedHoldings() else draft.held
        verifyReview(draft)
        val signed = SolanaEngine.document("signPrivateDeposit",
            *arguments(keys, genesis, draft.blockhash, draft.amount, held), draft.message, material.text("feeSeed"))
        val txId = signed.getString("txId")
        require(journal.entries().none { it.receipt.txId == txId }) {
            "A deposit with these terms already used this blockhash. Wait for the next block and review it again."
        }
        val entry = SolanaDepositEntry(
            SolanaDepositReceipt(txId, identity, draft.amount, draft.fee,
                SolanaDepositStatus.Unverified, nowMillis()),
            draft.id, signed.getString("transaction").hexBytes().base64(), draft.blockhash.lastHeight,
        )
        rpc.simulate(entry.signed)
        verifiedKeys()
        requireLive(draft.blockhash.lastHeight)
        journal.write(entry)
        return broadcast(entry)
    }

    fun check(txId: String): SolanaDepositReceipt {
        verifiedKeys()
        rpc.verifyGenesis(mode.config().getString("genesis"))
        return observe(journal.entry(txId))
    }

    fun retry(txId: String): SolanaDepositReceipt {
        verifiedKeys()
        rpc.verifyPrivatePrograms(mode)
        val original = journal.entry(txId)
        if (observe(original).status != SolanaDepositStatus.Unverified) return journal.entry(txId).receipt
        requireLive(original.lastHeight)
        rpc.simulate(original.signed)
        verifiedKeys()
        requireLive(original.lastHeight)
        return broadcast(original)
    }

    private fun verifiedKeys(): VerifiedPrivateSolanaKeys {
        val records = device.records()
        val keys = verifiedPrivateSolanaKeys(material, device.index, device.rules, records, mode)
        require(keys.identity == identity && keys.matchesFee(records.read("solfee/${device.index}", device.index))) {
            "The verified Solana fee address changed."
        }
        return keys
    }

    private fun arguments(keys: VerifiedPrivateSolanaKeys, genesis: String, lifetime: SolanaBlockhash,
        amount: Long, held: Long): Array<Any> = arrayOf(
        material.getJSONObject("keyPackage").toString(), material.getJSONObject("publicKeyPackage").toString(),
        device.index, device.rules.devices, device.rules.approvals, mode.label, material.getString("solSeed"),
        genesis, lifetime.key, amount.toString(), held.toString(), nowMillis() / 1_000,
        identity.address.removePrefix("solana-mainnet:"), keys.feeKey,
    )

    private suspend fun checkedHoldings(): Long {
        val observed = history.read(identity, material.getString("solSeed"), material.getString("groupKey"),
            journal.awaitingIndex())
        journal.recordIndexed(observed)
        val unindexed = journal.entries().filter { it.receipt.status == SolanaDepositStatus.Confirmed }
            .fold(0L) { total, entry -> Math.addExact(total, entry.receipt.amount) }
        val visible = (BigDecimal(observed.sol) + BigDecimal(observed.legacySol)).movePointRight(9).longValueExact()
        return Math.addExact(visible, unindexed)
    }

    private fun requireNoPending() {
        val previous = journal.entries().firstOrNull { it.receipt.status.pending } ?: return
        require(!observe(previous).status.pending) { "Check the previous SOL deposit before starting another." }
    }

    private fun verifyReview(draft: SolanaDepositDraft) {
        requireLive(draft.blockhash.lastHeight)
        require(rpc.depositFee(draft.message.hexBytes()) == draft.fee) {
            "The network fee changed. Review the deposit again."
        }
        verifyFunds(draft.amount, draft.fee)
    }

    private fun requireLive(lastHeight: Long) {
        require(rpc.blockHeight() <= lastHeight) { "The deposit review expired. Review it again." }
    }

    private fun verifyFunds(amount: Long, fee: Long) {
        require(rpc.depositFeeFunds(identity.feeAddress) >= Math.addExact(amount, fee)) {
            "This device’s fee address needs enough SOL for the deposit and network fee."
        }
    }

    private fun broadcast(entry: SolanaDepositEntry): SolanaDepositReceipt {
        val accepted = try {
            rpc.submit(entry.signed, entry.receipt.txId)
            true
        } catch (_: Exception) {
            false
        }
        val saved = if (accepted) entry.withStatus(SolanaDepositStatus.Submitted).also(journal::write) else entry
        return try { observe(saved) } catch (_: Exception) { saved.receipt }
    }

    private fun observe(entry: SolanaDepositEntry): SolanaDepositReceipt {
        val receipt = entry.receipt
        if (receipt.status in verifiedStatuses) return receipt
        val observed = rpc.finalizedTransaction(receipt.txId, entry.signed)
        val updated = if (observed != null) {
            entry.withStatus(if (observed.failed) SolanaDepositStatus.Failed else SolanaDepositStatus.Confirmed, observed.slot)
        } else {
            val hint = rpc.status(receipt.txId)
            when {
                hint.state != "unseen" -> entry.withStatus(SolanaDepositStatus.Submitted)
                rpc.blockHeight(finalized = true) > entry.lastHeight -> entry.withStatus(SolanaDepositStatus.Expired)
                else -> entry
            }
        }
        if (updated != entry) journal.write(updated)
        return updated.receipt
    }

    private companion object {
        val verifiedStatuses = setOf(SolanaDepositStatus.Confirmed, SolanaDepositStatus.Indexed, SolanaDepositStatus.Failed)
    }
}

internal data class SolanaDepositEntry(
    val receipt: SolanaDepositReceipt, val draftId: String, val signed: String, val lastHeight: Long,
) {
    fun withStatus(status: SolanaDepositStatus, slot: Long? = null) =
        copy(receipt = receipt.copy(status = status, slot = slot))

    fun encode(): JSONObject = with(receipt) {
        doc("id" to txId, "address" to identity.address, "payer" to identity.feeAddress, "label" to identity.mode.label,
            "amount" to amount, "fee" to fee, "status" to status.name, "createdAt" to createdAt, "slot" to slot,
            "draftId" to draftId, "signed" to signed, "lastHeight" to lastHeight)
    }
}

internal class SolanaDepositJournal(private val device: SharedWallet, private val identity: PrivateSolanaIdentity) {
    fun entries(): List<SolanaDepositEntry> = (device.local.optJSONArray(field) ?: JSONArray()).documents()
        .filter { it.text("address") == identity.address && it.text("payer") == identity.feeAddress &&
            it.text("label") == identity.mode.label }
        .map { value ->
            val receipt = SolanaDepositReceipt(value.getString("id"), identity, value.getLong("amount"),
                value.getLong("fee"), SolanaDepositStatus.valueOf(value.getString("status")),
                value.getLong("createdAt"), value.whole("slot"))
            SolanaDepositEntry(receipt, value.getString("draftId"), value.getString("signed"), value.getLong("lastHeight"))
        }

    fun entry(txId: String): SolanaDepositEntry = entries().firstOrNull { it.receipt.txId == txId }
        ?: throw WalletFlowError("This device has no record of that SOL deposit.")

    fun awaitingIndex(): Map<String, Long> = entries().map(SolanaDepositEntry::receipt)
        .filter { it.status == SolanaDepositStatus.Confirmed }.associate { it.txId to it.amount }

    fun recordIndexed(balance: PrivateSolanaBalance) {
        val before = entries()
        val updated = before.map { entry ->
            val receipt = entry.receipt
            if (receipt.status == SolanaDepositStatus.Confirmed && receipt.slot != null &&
                balance.indexedDeposits[receipt.txId] == receipt.slot) {
                entry.withStatus(SolanaDepositStatus.Indexed, receipt.slot)
            } else entry
        }
        if (before != updated) save(updated)
    }

    fun write(entry: SolanaDepositEntry) {
        val rest = entries().filterNot { it.receipt.txId == entry.receipt.txId }
        save((rest + entry).sortedByDescending { it.receipt.createdAt }.take(128))
    }

    private fun save(entries: List<SolanaDepositEntry>) {
        device.saveLocal(field to JSONArray(entries.map(SolanaDepositEntry::encode)))
    }

    private companion object {
        const val field = "privateSolanaDeposits"
    }
}
