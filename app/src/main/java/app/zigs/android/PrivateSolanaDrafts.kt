package app.zigs.android

import java.math.BigDecimal
import org.json.JSONArray
import org.json.JSONObject

internal data class PrivateSolanaPaymentInput(
    val recipient: String, val amount: String, val asset: String = "SOL", val public: Boolean = false,
)

internal data class PrivateSolanaPreparedDraft(
    val fields: String, val review: String, val fee: Long, val rent: Long, val swap: PrivateSolSwapTerms? = null,
    val business: BusinessSolanaPayout? = null,
    val walletMove: PrivateSolanaWalletMove? = null,
)

internal data class PrivateSolanaWalletMove(val wallet: String, val destination: String, val amount: String)

internal data class PrivateSolanaCreation(
    val fields: JSONObject, val transaction: String, val txId: String, val lastHeight: Long, val accountData: String,
)

internal enum class PrivateSolanaRequestStatus(val text: String) {
    Checking("Checking the proposal on Solana"),
    Failed("Solana rejected the proposal creation"),
    Ready("Payment is waiting for approvals"),
}

internal class PrivateSolanaDrafts(
    private val device: SharedWallet,
    private val identity: PrivateSolanaIdentity,
    private val rpc: PublicSolanaRpc,
    private val history: PrivateSolanaHistory,
    private val prover: PrivateSolanaProver,
    private val swapFunding: PrivateSolSwapFunding? = null,
) {
    private val mode = identity.mode
    private val records = PrivateSolanaPayments(device, identity, swapFunding) { rpc to history }

    suspend fun prepare(input: PrivateSolanaPaymentInput): PrivateSolanaPreparedDraft = prepare(input, null)

    suspend fun prepareMakePublic(amount: String): PrivateSolanaPreparedDraft {
        val scope = current()
        val address = publicAddress(scope)
        val input = PrivateSolanaPaymentInput(address, amount, public = true)
        val move = PrivateSolanaWalletMove(device.group, address, units(input))
        return prepare(input).copy(walletMove = move).also { verifyWalletMove(it, scope) }
    }

    suspend fun prepareBusiness(payout: BusinessSolanaPayout): PrivateSolanaPreparedDraft {
        require(payout.batch.wallet == device.group && payout.row.proposalId == null) {
            "Check the existing Business proposal before preparing a payment."
        }
        payout.recipient(mode)
        val amount = SwapAsset.Sol.decimal(payout.row.amount).stripTrailingZeros().toPlainString()
        val draft = prepare(PrivateSolanaPaymentInput(payout.row.address, amount))
        payout.checkReview(JSONObject(draft.review), mode)
        return draft.copy(business = payout)
    }

    suspend fun existingBusiness(payout: BusinessSolanaPayout): PrivateSolanaReview? {
        require(payout.batch.wallet == device.group)
        if (!device.records().hasDocument("solsessions/${payout.proposalId}")) return null
        return records.review(payout.proposalId).also { payout.checkReview(it, mode) }
    }

    suspend fun prepareSwap(quote: LiveSwapQuote): PrivateSolanaPreparedDraft {
        require(quote.request.addresses.refund == identity.feeAddress) { "This quote refunds to a different device." }
        val mark = PrivateSolSwapMark.from(quote)
        val amount = BigDecimal(quote.request.estimate.amount).movePointLeft(9).toPlainString()
        return prepare(PrivateSolanaPaymentInput(mark.deposit, amount, public = true), quote)
    }

    private suspend fun prepare(input: PrivateSolanaPaymentInput, quote: LiveSwapQuote?): PrivateSolanaPreparedDraft {
        require(pending() == null) { "Check the current private Solana proposal first." }
        val scope = current()
        rpc.verifyPrivateProver(mode)
        val amount = units(input)
        val typed = input.recipient.trim()
        val recipient = if (input.public) typed else typed.lowercase().let {
            if (mode == SolanaSetupMode.PrivateDevnet) it.removePrefix("solana-devnet:") else it
        }
        require(recipient.length in 32..215) { "Enter a private Solana or public Solana address." }
        require(recipient != identity.address) { "Enter a recipient other than this wallet." }
        val mark = quote?.let(PrivateSolSwapMark::from)
        val expiry = if (mark == null) nowMillis() / 1000 + 23 * 3_600 else {
            val funding = checkNotNull(swapFunding)
            records.guardDeposit(scope.records, null, mark)
            funding.expiry(mark)
        }
        val swap = if (mark == null) null else {
            val checked = checkNotNull(swapFunding).check(mark, amount, identity.feeAddress, expiry)
            require(checked.matches(checkNotNull(quote))) { "The swap quote changed. Review it again." }
            checked
        }
        val terms = doc("payer" to scope.payer, "recipient" to recipient, "amount" to amount,
            "asset" to input.asset, "public" to input.public, "expiry" to expiry,
            "avoid" to JSONArray(records.reservedNotes(scope.records)))
        val fields = history.preparePayment(identity, scope.seed, scope.group, terms, prover)
        if (mark != null) fields.put("swap", mark.wire)
        val (check, feeSeed) = check(fields)
        val result = SolanaEngine.document("reviewPrivateDraft", *check, rpc.latestBlockhash().key, feeSeed)
        require(result.text("recipient") == recipient && result.text("amount") == amount &&
            result.opt("public") == input.public && result.text("asset") == input.asset) {
            "The reviewed private Solana payment does not match your entry."
        }
        val message = (result.remove("message") as String).hexBytes()
        val fee = rpc.depositFee(message)
        val rent = rpc.minimumRent(result.getString("accountData").length / 2)
        verifySwap(fields, result, swap)
        return PrivateSolanaPreparedDraft(fields.toString(), result.toString(), fee, rent, swap)
    }

    suspend fun sign(draft: PrivateSolanaPreparedDraft): PrivateSolanaCreation {
        rpc.verifyPrivateProver(mode)
        if (draft.walletMove != null) verifyWalletMove(draft, current())
        val fields = JSONObject(draft.fields)
        val (check, feeSeed) = check(fields)
        val blockhash = rpc.latestBlockhash()
        val previous = JSONObject(draft.review)
        verifySwap(fields, previous, draft.swap)
        val signed = SolanaEngine.document("signPrivateCreation", *check, blockhash.key, feeSeed)
        require(previous.keys().asSequence().all { key -> previous.get(key) == signed.opt(key) }) {
            "The private Solana payment changed. Review it again."
        }
        val id = signed.getString("createTx")
        val bytes = signed.getString("transaction").hexBytes()
        val rent = rpc.minimumRent(signed.getString("accountData").length / 2)
        val fee = rpc.depositFee(bytes.copyOf(bytes.size - 64))
        require(rent == draft.rent && fee == draft.fee) { "The proposal cost changed. Review it again." }
        val publication = fields.put("account", signed.getString("account"))
            .put("body", signed.getString("body")).put("createTx", id).put("createdAt", nowMillis())
        return PrivateSolanaCreation(publication, bytes.base64(), id, blockhash.lastHeight, signed.getString("accountData"))
    }

    suspend fun request(draft: PrivateSolanaPreparedDraft): PrivateSolanaRequestStatus {
        require(draft.business == null) { "Open the Business batch to request wallet approvals." }
        return request(draft, randomBytes(16).hex()) {}
    }

    suspend fun requestBusiness(draft: PrivateSolanaPreparedDraft,
        claim: suspend (BusinessSolanaPayout) -> Boolean): PrivateSolanaRequestStatus {
        val payout = checkNotNull(draft.business)
        require(payout.batch.wallet == device.group && draft.swap == null && draft.walletMove == null)
        payout.checkReview(JSONObject(draft.review), mode)
        return request(draft, payout.proposalId) {
            require(!device.records().hasDocument("solsessions/${payout.proposalId}") && claim(payout)) {
                "A device already reserved this payout. Check the existing proposal and verified settlement."
            }
        }
    }

    private suspend fun request(draft: PrivateSolanaPreparedDraft, proposalId: String,
        authorize: suspend () -> Unit): PrivateSolanaRequestStatus {
        require(pending() == null) { "Check the current private Solana proposal first." }
        val created = sign(draft)
        require(rpc.depositFeeFunds(identity.feeAddress) >= Math.addExact(draft.fee, draft.rent)) {
            "Add SOL to this device’s fee address to fund the proposal."
        }
        rpc.simulate(created.transaction)
        val scope = current()
        val held = records.reservedNotes(scope.records)
        val selected = created.fields.getJSONArray("inputIds")
        require((0 until selected.length()).none { selected.getString(it) in held }) {
            "Another payment already uses these private Solana notes."
        }
        require(rpc.blockHeight() <= created.lastHeight) { "The proposal expired. Review it again." }
        verifySwap(created.fields, JSONObject(draft.review), draft.swap)
        verifyWalletMove(draft, scope)
        val saved = doc("id" to proposalId, "cluster" to mode.label, "fields" to created.fields,
            "transaction" to created.transaction, "accountData" to created.accountData)
        if (draft.walletMove != null) saved.put("walletMove", true)
        authorize()
        device.saveLocal(pendingField to saved)
        try {
            rpc.submit(created.transaction, created.txId)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: java.io.IOException) {
            return PrivateSolanaRequestStatus.Checking
        } catch (_: IllegalStateException) {
            return PrivateSolanaRequestStatus.Checking
        } catch (_: IllegalArgumentException) {
            return PrivateSolanaRequestStatus.Checking
        }
        return PrivateSolanaRequestStatus.Checking
    }

    suspend fun checkRequest(): PrivateSolanaRequestStatus? {
        val attempt = pending() ?: return null
        current()
        rpc.verifyGenesis(mode.config().getString("genesis"))
        val id = attempt.getString("id")
        val path = "solsessions/$id"
        val fields = attempt.getJSONObject("fields")
        val stored = device.records().solanaPart(path, SolanaPart.Proposal)
        if (stored != null) {
            require(matchesPublication(stored, fields)) {
                "The saved proposal does not match the wallet’s proposal."
            }
        } else {
            require(!device.records().hasDocument(path)) { "The saved proposal record could not be verified." }
            val receipt = rpc.finalizedTransaction(fields.getString("createTx"), attempt.getString("transaction"))
                ?: return PrivateSolanaRequestStatus.Checking
            if (receipt.failed) {
                device.saveLocal(pendingField to null)
                return PrivateSolanaRequestStatus.Failed
            }
            val address = SolanaEngine.call("addressFromKey", fields.getString("account"))
            if (!rpc.privateProposalMatches(address, mode.config().getString("approvalProgram"),
                    attempt.getString("accountData"), receipt.slot)) return PrivateSolanaRequestStatus.Checking
            current()
            device.writeSolanaPart(id, SolanaPart.Proposal, fields)
            val published = device.records().solanaPart(path, SolanaPart.Proposal)
            if (!matchesPublication(published, fields)) return PrivateSolanaRequestStatus.Checking
        }
        device.saveLocal(pendingField to null)
        return PrivateSolanaRequestStatus.Ready
    }

    fun pending(): JSONObject? = device.local.optJSONObject(pendingField)?.takeIf { it.text("cluster") == mode.label }

    private fun publicAddress(scope: WalletScope): String = SolanaEngine.call("addressFromKey", scope.group)

    private fun verifyWalletMove(draft: PrivateSolanaPreparedDraft, scope: WalletScope) {
        val move = draft.walletMove ?: return
        val review = JSONObject(draft.review)
        require(move.wallet == device.group && move.destination == publicAddress(scope) &&
            draft.swap == null && draft.business == null && review.opt("public") == true && review.text("asset") == "SOL" &&
            review.text("recipient") == move.destination && review.text("amount") == move.amount) {
            "Review the original move into this wallet’s public balance again."
        }
    }

    private fun matchesPublication(stored: SignatureFields?, fields: JSONObject): Boolean =
        stored != null && stored.seat == device.index && stored.fields.length() == fields.length() &&
            fields.keys().asSequence().all { name -> fields.get(name).toString() == stored.fields.opt(name)?.toString() }

    private suspend fun verifySwap(fields: JSONObject, review: JSONObject, terms: PrivateSolSwapTerms?) {
        if (terms == null) {
            require(!fields.has("swap")) { "This withdrawal needs verified swap terms." }
            return
        }
        val mark = terms.mark
        require(fields.text("swap") == mark.wire && review.text("recipient") == mark.deposit &&
            review.opt("public") == true && review.text("asset") == "SOL" && review.text("amount") == terms.units) {
            "The verified withdrawal does not match the swap deposit."
        }
        records.guardDeposit(device.records(), null, mark)
        val expiry = review.getLong("expiry")
        val fresh = checkNotNull(swapFunding).check(mark, terms.units, identity.feeAddress, expiry)
        require(fresh == terms) { "The swap quote changed. Review it again." }
        records.guardDeposit(device.records(), null, mark)
    }

    private suspend fun check(fields: JSONObject): Pair<Array<Any>, String?> {
        val scope = current()
        val intent = fields.getString("intent")
        val plan = fields.getString("plan")
        val firstProof = fields.getString("transact")
        val reads = SolanaEngine.document("readPrivateDraft", intent, plan, firstProof)
        val inputIds = fields.getJSONArray("inputIds").let { array -> (0 until array.length()).map(array::getString) }
        val inputs = history.spendInputs(identity, scope.seed, scope.group, inputIds)
        val latest = current()
        require(scope.payer == latest.payer && scope.seed == latest.seed && scope.group == latest.group) {
            "The private Solana wallet changed."
        }
        val reserved = records.reservedNotes(latest.records)
        require(inputIds.none { it in reserved }) {
            "Another payment already uses these private Solana notes."
        }
        val evidence = rpc.privatePaymentAccounts(reads, inputs.getLong("slot"))
            .put("genesis", rpc.verifyGenesis(mode.config().getString("genesis")))
            .put("notes", inputs.getJSONArray("inputs"))
            .put("usedPairs", JSONArray(records.usedPairs(latest.records)))
            .put("now", nowMillis() / 1000)
        return arrayOf<Any>(latest.material.getJSONObject("keyPackage").toString(),
            latest.material.getJSONObject("publicKeyPackage").toString(), device.index, device.rules.devices,
            device.rules.approvals, mode.label, latest.seed, latest.payer, intent, plan, firstProof, evidence.toString()) to
            latest.material.text("feeSeed")
    }

    private fun current(): WalletScope {
        require(device.canWritePaymentRoot) { "Device 1 requests payments for this wallet." }
        val snapshot = device.records()
        val material = device.local.getJSONObject(mode.storage)
        val keys = verifiedPrivateSolanaKeys(material, device.index, device.rules, snapshot, mode)
        require(keys.identity == identity && keys.matchesFee(snapshot.read("solfee/${device.index}", device.index))) {
            "This device could not verify the private Solana wallet."
        }
        require(PrivateSolanaProvingSettings(device, identity).enabled(snapshot)) {
            "Turn on local proving before sending from private Solana."
        }
        return WalletScope(snapshot, material, keys.feeKey, material.getString("solSeed"), material.getString("groupKey"))
    }

    private fun units(input: PrivateSolanaPaymentInput): String {
        require(input.asset in setOf("SOL", "USDC") && (!input.public || input.asset == "SOL")) {
            "Choose a supported private Solana asset."
        }
        val raw = input.amount.trim()
        val digits = if (input.asset == "SOL") 9 else 6
        require(raw.matches(Regex("[0-9]{1,20}(?:\\.[0-9]{1,$digits})?"))) { "Enter a valid ${input.asset} amount." }
        val amount = BigDecimal(raw).movePointRight(digits).toBigIntegerExact().toString().toULongOrNull()
        require(amount != null && amount > 0uL) { "Enter a positive ${input.asset} amount." }
        return amount.toString()
    }

    private data class WalletScope(
        val records: WalletRecords, val material: JSONObject, val payer: String, val seed: String, val group: String,
    )

    private companion object {
        const val pendingField = "privateSolanaCreation"
    }
}
