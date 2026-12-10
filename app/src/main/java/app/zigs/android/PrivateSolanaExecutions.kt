package app.zigs.android

import android.os.SystemClock
import java.io.IOException
import java.math.BigDecimal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject

internal enum class PrivateSolanaSettlement(val label: String) {
    Unverified("Outcome unverified"),
    Confirmed("Finalized on Solana"),
    Failed("Execution failed on Solana"),
}

internal data class PrivateSolanaExecutionReceipt(
    val id: String, val txId: String, val mode: SolanaSetupMode, val amount: String,
    val recipient: String, val at: Long, val status: PrivateSolanaSettlement, val slot: Long?,
)

internal enum class PrivateSolanaExecutionWait(val label: String) {
    FeeFunds("Waiting for a device with enough SOL to pay the fee"),
    Coordination("Waiting for the device handling this payment"),
    WalletBusy("Group approved · awaiting submission"),
    Settlement("Outcome unverified · checking Solana"),
}

internal data class PrivateSolanaExecutionCandidate(
    val payment: PrivateSolanaApprovedPayment, val submission: PrivateSolanaSettlement?,
) {
    val canSubmit get() = submission == null || submission == PrivateSolanaSettlement.Failed
}

internal class PrivateSolanaExecutions(
    private val device: SharedWallet,
    private val identity: PrivateSolanaIdentity,
    private val rpc: PublicSolanaRpc,
    private val history: PrivateSolanaHistory,
    private val prover: PrivateSolanaProver,
    swapFunding: PrivateSolSwapFunding? = null,
) {
    private val mode = identity.mode
    private val payments = PrivateSolanaPayments(device, identity, swapFunding) { rpc to history }

    fun candidates(): List<PrivateSolanaExecutionCandidate> {
        if (!device.canExecutePrivateSolana() || !PrivateSolanaProvingSettings(device, identity).enabled(device.records())) {
            return emptyList()
        }
        val saved = journal()
        return payments.readyToExecute().map { payment ->
            val known = discovered(payment) ?: saved.optJSONObject(payment.digest)
            PrivateSolanaExecutionCandidate(payment, known?.let { receipt(it).status })
        }
    }

    suspend fun submit(
        payment: PrivateSolanaApprovedPayment, canContinue: () -> Boolean,
    ): PrivateSolanaExecutionWait? {
        requireDirect()
        if (!canContinue()) return PrivateSolanaExecutionWait.WalletBusy
        if (hasUnresolvedOrFinalizedSubmission(payment)) return null
        require(payments.approved(payment.id) == payment) { "The group approval changed." }
        val scope = current(requireProving = true)
        val address = proposalAddress(payment)
        val genesis = rpc.verifyPrivateProver(mode)
        if (!rpc.privateProposalExists(address)) {
            return if (discover(payment, scope, genesis, address) == null) PrivateSolanaExecutionWait.Settlement else null
        }
        if ((rpc.verifiedFeeFunds(identity.feeAddress) ?: 0L) < 1_000_000) {
            return PrivateSolanaExecutionWait.FeeFunds
        }
        if (lease(payment) == null) return PrivateSolanaExecutionWait.Coordination
        requireDirect()
        checkCurrent(payment)
        val reviewed = payments.review(payment.id)
        require(reviewed.canExecute) { "The approved payment is no longer available to send." }
        require(BigDecimal(reviewed.treeFee.removeSuffix(" SOL")) <= BigDecimal("0.00001")) {
            "The Solana pool fee is too high to send this payment."
        }
        if (!canContinue()) return PrivateSolanaExecutionWait.WalletBusy

        val wire = SolanaEngine.call("privatePaymentWire", payment.intent, payment.plan, payment.transact)
        val rebuilt = history.preparePayment(identity, scope.material.getString("solSeed"),
            scope.material.getString("groupKey"), doc("payer" to scope.payer, "proposal" to wire,
                "inputIds" to JSONArray(payment.inputIds)), prover)
        checkCurrent(payment)
        payments.recheckExecutionSwap(payment, reviewed.swap)
        val lifetime = rpc.latestBlockhash()
        val signed = signedExecution(scope, payment, rebuilt.getString("transact"), lifetime)
        val txId = signed.getString("txId")
        val wireBytes = signed.getString("transaction").hexBytes().base64()
        rpc.simulate(wireBytes)
        checkCurrent(payment)
        payments.recheckExecutionSwap(payment, reviewed.swap)
        val deadline = lease(payment) ?: return PrivateSolanaExecutionWait.Coordination
        requireDirect()
        require(rpc.blockHeight() <= lifetime.lastHeight && nowMillis() / 1000 < payment.expiry) {
            "This execution expired. Check the approval again."
        }
        requireDirect()
        checkCurrent(payment)
        if (hasUnresolvedOrFinalizedSubmission(payment)) return null
        val context = currentCoroutineContext()
        context.ensureActive()
        if (!canContinue()) return PrivateSolanaExecutionWait.WalletBusy
        val saved = journal().optJSONObject(payment.digest)
        val attempt = doc("id" to payment.id, "cluster" to mode.label, "digest" to payment.digest,
            "proposalSignature" to payment.proposalSignature, "txId" to txId, "wire" to wireBytes,
            "amount" to reviewed.amount, "recipient" to reviewed.recipient, "at" to nowMillis(),
            "status" to PrivateSolanaSettlement.Unverified.name)
        reviewed.swap?.let {
            attempt.put("swap", it.mark.wire).put("units", it.units).put("swapTerms", it.fingerprint())
        }
        save(payment.digest, attempt)
        val walletBusy = !context.isActive || !canContinue()
        if (walletBusy || SystemClock.elapsedRealtime() >= deadline) {
            device.saveLocal(storage to journal().copyDoc().apply {
                remove(payment.digest)
                if (saved != null) put(payment.digest, saved)
            })
            context.ensureActive()
            return if (walletBusy) PrivateSolanaExecutionWait.WalletBusy else PrivateSolanaExecutionWait.Coordination
        }
        // A missing or mismatched response leaves the original submission available to check.
        try {
            rpc.submit(wireBytes, txId)
        } catch (error: CancellationException) {
            throw error
        } catch (_: IOException) {
        } catch (_: IllegalStateException) {
        } catch (_: IllegalArgumentException) {
        }
        return null
    }

    fun confirmedSwapDeposit(quote: LiveSwapQuote, hashes: List<String>): String? {
        if (mode != SolanaSetupMode.PrivateMainnet || hashes.isEmpty()) return null
        locallyConfirmedSwapDeposit(quote, hashes)?.let { return it }
        current()
        val source = payments.sharedSwapReceipts(quote, hashes).singleOrNull() ?: return null
        rpc.verifyPrivatePrograms(mode)
        val program = mode.config().getString("approvalProgram")
        return source.txId.takeIf { rpc.finalizedPrivateSwapDeposit(quote, source, program) }
    }

    private fun locallyConfirmedSwapDeposit(quote: LiveSwapQuote, hashes: List<String>): String? {
        val mark = PrivateSolSwapMark.from(quote)
        val matches = journal().let { saved ->
            saved.keys().asSequence().mapNotNull(saved::optJSONObject).filter {
                it.text("cluster") == mode.label && it.text("swap") == mark.wire &&
                    it.text("recipient") == quote.deposit && it.text("units") == quote.request.estimate.amount &&
                    it.text("txId") in hashes
            }.toList()
        }
        val saved = matches.singleOrNull() ?: return null
        val expected = PrivateSolSwapTerms(mark, quote.request.estimate.amount, quote.request.addresses.recipient,
            quote.request.addresses.refund, quote.output, quote.minimum, quote.request.estimate.slippageBps)
        if (saved.text("swapTerms") != expected.fingerprint()) return null
        rpc.verifyGenesis(mode.config().getString("genesis"))
        val txId = saved.getString("txId")
        val evidence = rpc.finalizedTransaction(txId, saved.getString("wire"))
        return txId.takeIf { evidence?.failed == false }
    }

    suspend fun check(id: String): PrivateSolanaExecutionReceipt {
        val scope = current()
        val payment = payments.approved(id, requireOpen = false)
        discovered(payment)?.let {
            publishReceipt(payment, it)
            return receipt(it)
        }
        val attempt = journal().optJSONObject(payment.digest)
        if (attempt == null) {
            val report = reportFor(payment)
            if (report != null) return checkReported(report, scope)
            val genesis = rpc.verifyPrivatePrograms(mode)
            return discover(payment, scope, genesis, proposalAddress(payment))
                ?: throw WalletFlowError("Solana has not verified an execution for this payment. Check again later.")
        }
        require(attempt.text("cluster") == mode.label && attempt.text("proposalSignature") == payment.proposalSignature) {
            "The saved submission belongs to a different approval."
        }
        val saved = receipt(attempt)
        if (saved.status == PrivateSolanaSettlement.Failed) {
            return reportFor(payment)?.let { checkReported(it, scope) } ?: saved
        }
        if (saved.status == PrivateSolanaSettlement.Confirmed) {
            publishReceipt(payment, attempt)
            return saved
        }
        rpc.verifyGenesis(mode.config().getString("genesis"))
        val observed = rpc.finalizedTransaction(attempt.getString("txId"), attempt.getString("wire"))
            ?: return reportFor(payment)?.let { checkReported(it, scope) } ?: saved
        val outcome = if (observed.failed) PrivateSolanaSettlement.Failed else PrivateSolanaSettlement.Confirmed
        val updated = attempt.copyDoc().put("status", outcome.name).put("slot", observed.slot)
        save(payment.digest, updated)
        if (!observed.failed) publishReceipt(payment, updated)
        return receipt(updated)
    }

    fun visibleReceipts(): List<PrivateSolanaExecutionReceipt> {
        val local = receipts(device, mode).associateBy { it.id }
        val merged = local.toMutableMap()
        val observed = reportJournal()
        observed.keys().asSequence().mapNotNull(observed::optJSONObject)
            .filter { it.text("cluster") == mode.label && it.opt("discovered") == true }
            .map(::receipt).forEach { merged[it.id] = it }
        payments.reportedExecutions().forEach { source ->
            val reported = cachedReport(source) ?: pendingReport(source)
            val prior = merged[reported.id]
            if (prior == null || prior.status == PrivateSolanaSettlement.Failed ||
                (prior.status == PrivateSolanaSettlement.Unverified && reported.status == PrivateSolanaSettlement.Confirmed)) {
                merged[reported.id] = reported
            }
        }
        return merged.values.sortedByDescending { it.at }
    }

    private fun reportFor(payment: PrivateSolanaApprovedPayment): ReportedPrivateExecution? =
        payments.reportedExecutions().singleOrNull { it.payment == payment }

    private suspend fun checkReported(source: ReportedPrivateExecution, scope: Scope): PrivateSolanaExecutionReceipt {
        val payment = source.payment
        val genesis = rpc.verifyPrivatePrograms(mode)
        val finalized = rpc.finalizedPrivateExecution(source.txId, source.slot) ?: return pendingReport(source)
        cachedReport(source)?.let { return it }
        val inputs = historicalInputs(payment, scope)
        val checked = verifyExecution(payment, scope, genesis, inputs, finalized, source.txId)
        require(reportFor(payment) == source) { "The reported Solana receipt changed while checking it." }
        return saveObserved(payment, finalized, checked)
    }

    private suspend fun discover(payment: PrivateSolanaApprovedPayment, scope: Scope, genesis: String,
        address: String): PrivateSolanaExecutionReceipt? {
        var historical: JSONObject? = null
        for (candidate in rpc.finalizedProposalSignatures(address)) {
            currentCoroutineContext().ensureActive()
            val finalized = try {
                rpc.finalizedPrivateExecution(candidate.txId, candidate.slot)
            } catch (_: IllegalArgumentException) {
                null
            } ?: continue
            if (finalized.blockTime >= payment.expiry) continue
            val inputs = historical ?: historicalInputs(payment, scope).also { historical = it }
            if (inputs.getLong("slot") < finalized.slot) continue
            val checked = try {
                verifyExecution(payment, scope, genesis, inputs, finalized, candidate.txId)
            } catch (_: EngineError) {
                // The proposal's creation and unrelated transactions can also name its account.
                continue
            }
            require(payments.approved(payment.id, requireOpen = false) == payment) { "The group approval changed." }
            val recovered = saveObserved(payment, finalized, checked, discovered = true)
            publishReceipt(payment, checkNotNull(discovered(payment)))
            return recovered
        }
        return null
    }

    private fun proposalAddress(payment: PrivateSolanaApprovedPayment): String =
        SolanaEngine.call("addressFromKey", payment.account)

    private suspend fun historicalInputs(payment: PrivateSolanaApprovedPayment, scope: Scope): JSONObject =
        history.historicalInputs(identity, scope.material.getString("solSeed"), scope.material.getString("groupKey"), payment.inputIds)

    private fun verifyExecution(payment: PrivateSolanaApprovedPayment, scope: Scope, genesis: String,
        inputs: JSONObject, finalized: FinalizedPrivateExecution, txId: String): JSONObject {
        val material = scope.material
        val seed = material.getString("solSeed")
        require(inputs.getLong("slot") >= finalized.slot) { "The private Solana history is still catching up." }
        val evidence = doc("genesis" to genesis, "notes" to inputs.getJSONArray("inputs"), "feePerTree" to "0",
            "usedPairs" to JSONArray(), "now" to finalized.blockTime)
        val checked = SolanaEngine.document("verifyPrivateExecutionReceipt", material.getJSONObject("keyPackage").toString(),
            material.getJSONObject("publicKeyPackage").toString(), device.index, device.rules.devices, device.rules.approvals,
            mode.label, seed, payments.historicalProposerKey(payment), payment.intent, payment.plan, payment.transact,
            payment.account, payment.body, payment.signature, evidence.toString(), finalized.wire.hex())
        require(checked.text("txId") == txId && checked.text("digest") == payment.digest) {
            "The finalized transaction did not match the payment approval."
        }
        return checked
    }

    private fun saveObserved(payment: PrivateSolanaApprovedPayment, finalized: FinalizedPrivateExecution,
        checked: JSONObject, discovered: Boolean = false): PrivateSolanaExecutionReceipt {
        val asset = SwapAsset.entries.firstOrNull { it.symbol == checked.text("asset") && it != SwapAsset.Zec }
            ?: throw WalletFlowError("The settled asset could not be verified.")
        val saved = doc("cluster" to mode.label, "id" to payment.id, "proposalSignature" to payment.proposalSignature,
            "digest" to payment.digest, "txId" to checked.getString("txId"), "slot" to finalized.slot, "at" to finalized.blockTime * 1000,
            "status" to PrivateSolanaSettlement.Confirmed.name, "amount" to asset.format(checked.getString("amount")),
            "recipient" to checked.getString("recipient"), "discovered" to discovered)
        device.saveLocal(reportsStorage to reportJournal().copyDoc().put(payment.id, saved))
        return receipt(saved)
    }

    private fun pendingReport(source: ReportedPrivateExecution) = PrivateSolanaExecutionReceipt(source.payment.id, source.txId,
        mode, "", "", source.at, PrivateSolanaSettlement.Unverified, null)

    private fun cachedReport(source: ReportedPrivateExecution): PrivateSolanaExecutionReceipt? =
        reportJournal().optJSONObject(source.payment.id)?.takeIf {
            it.text("cluster") == mode.label && it.text("txId") == source.txId && it.whole("slot") == source.slot &&
                it.text("digest") == source.payment.digest && it.text("proposalSignature") == source.payment.proposalSignature
        }?.let(::receipt)

    private fun reportJournal() = device.local.optJSONObject(reportsStorage) ?: JSONObject()

    private fun discovered(payment: PrivateSolanaApprovedPayment): JSONObject? =
        reportJournal().optJSONObject(payment.id)?.takeIf {
            it.opt("discovered") == true && it.text("cluster") == mode.label &&
                it.text("digest") == payment.digest && it.text("proposalSignature") == payment.proposalSignature
        }

    private suspend fun publishReceipt(payment: PrivateSolanaApprovedPayment, attempt: JSONObject) {
        if (device.records().solanaPart(payment.path, SolanaPart.Sent) != null) return
        if (device.fileSetup != null) {
            if (!device.canExecutePrivateSolana()) return
        } else {
            val path = if (device.protectedSolanaExecution()) "${payment.path}/locks/coordination" else payment.path
            if (!device.relay.acquire(path, 10_000, device.solanaLeaseHolder)) return
        }
        current()
        if (payments.approved(payment.id, requireOpen = false) != payment ||
            device.records().solanaPart(payment.path, SolanaPart.Sent) != null) return
        device.writeSolanaPart(payment.id, SolanaPart.Sent, doc("txId" to attempt.getString("txId"),
            "slot" to attempt.getLong("slot").toString(), "outcome" to "finalized"))
    }

    private fun signedExecution(scope: Scope, payment: PrivateSolanaApprovedPayment, transact: String,
        lifetime: SolanaBlockhash): JSONObject {
        val keys = scope.material
        val genesis = rpc.verifyGenesis(mode.config().getString("genesis"))
        return SolanaEngine.document("signPrivateExecution",
            keys.getJSONObject("keyPackage").toString(), keys.getJSONObject("publicKeyPackage").toString(),
            device.index, device.rules.devices, device.rules.approvals, mode.label, keys.getString("solSeed"), scope.payer,
            payment.intent, payment.plan, payment.transact, payment.account, payment.body, transact,
            payment.signature, lifetime.key, genesis, nowMillis() / 1000, keys.text("feeSeed"))
    }

    private suspend fun lease(payment: PrivateSolanaApprovedPayment): Long? {
        val deadline = SystemClock.elapsedRealtime() + leaseMillis
        // Paired wallet actions share the session mutex and only device 1 owns the payment root.
        if (device.fileSetup != null) return deadline.takeIf { device.canExecutePrivateSolana() }
        return deadline.takeIf {
            device.relay.acquire(payment.path, leaseMillis.toInt(), device.solanaLeaseHolder) &&
                SystemClock.elapsedRealtime() < deadline
        }
    }

    private fun requireDirect() {
        require(device.canExecutePrivateSolana()) {
            if (device.fileSetup != null) "Device 1 sends the approved payment."
            else "This wallet’s historical execution recovery is read-only."
        }
    }

    private fun checkCurrent(expected: PrivateSolanaApprovedPayment) {
        current(requireProving = true)
        require(payments.approved(expected.id) == expected) { "The approved payment changed. Review it again." }
    }

    private fun current(requireProving: Boolean = false): Scope {
        val records = device.records()
        val material = device.local.getJSONObject(mode.storage)
        val keys = verifiedPrivateSolanaKeys(material, device.index, device.rules, records, mode)
        require(keys.identity == identity && keys.matchesFee(records.read("solfee/${device.index}", device.index))) {
            "This device could not verify the private Solana wallet."
        }
        require(!requireProving || PrivateSolanaProvingSettings(device, identity).enabled(records)) {
            "Turn on local proving before sending from private Solana."
        }
        return Scope(material, keys.feeKey)
    }

    private fun journal() = device.local.optJSONObject(storage) ?: JSONObject()
    private fun hasUnresolvedOrFinalizedSubmission(payment: PrivateSolanaApprovedPayment): Boolean {
        if (discovered(payment) != null) return true
        val saved = journal()
        return saved.has(payment.digest) &&
            saved.optJSONObject(payment.digest)?.text("status") != PrivateSolanaSettlement.Failed.name
    }

    private fun save(digest: String, attempt: JSONObject) = device.saveLocal(storage to journal().copyDoc().put(digest, attempt))
    private fun receipt(attempt: JSONObject) = receipt(attempt, mode)

    private data class Scope(val material: JSONObject, val payer: String)
    companion object {
        private const val storage = "privateSolanaExecutions"
        private const val reportsStorage = "privateSolanaObservedExecutions"
        private const val leaseMillis = 60_000L

        fun receipts(device: SharedWallet, mode: SolanaSetupMode): List<PrivateSolanaExecutionReceipt> {
            val saved = device.local.optJSONObject(storage) ?: return emptyList()
            return saved.keys().asSequence().mapNotNull(saved::optJSONObject)
                .filter { it.text("cluster") == mode.label }.map { receipt(it, mode) }
                .sortedByDescending { it.at }.toList()
        }

        private fun receipt(attempt: JSONObject, mode: SolanaSetupMode) = PrivateSolanaExecutionReceipt(
            attempt.getString("id"), attempt.getString("txId"), mode, attempt.getString("amount"),
            attempt.getString("recipient"), attempt.getLong("at"),
            PrivateSolanaSettlement.valueOf(attempt.getString("status")), attempt.whole("slot"),
        )
    }
}
