package app.zigs.android

import android.os.SystemClock
import java.math.BigDecimal
import org.json.JSONArray
import org.json.JSONObject

internal data class SolanaDraft(
    val id: String, val intent: String, val message: String, val pins: String, val review: SolanaWireReview,
    val createdAt: Long, val lastHeight: Long? = null,
    val swap: SolToZecTerms? = null,
)

internal data class SolanaCheckedPayment(
    val proposal: SolanaProposal, val review: SolanaWireReview, val digest: String, val canApprove: Boolean,
    val swap: SolToZecTerms? = null,
)

internal data class SolanaPaymentRow(
    val id: String, val title: String, val status: String, val approvals: Int?,
    val needsApproval: Boolean, val canReview: Boolean, val canCheck: Boolean, val canRetry: Boolean,
    val createdAt: Long, val proposer: Int, val amount: String, val recipient: String,
    val txId: String?, val slot: Long?,
    val swap: PublicSolSwapMark? = null,
    val kind: SolanaPaymentKind? = null,
)

internal data class SolanaPaymentResult(val txId: String, val status: String)

internal class PublicSolanaPayments(
    private val device: SharedWallet, private val rpc: PublicSolanaRpc,
    private val swapFunding: PublicSolSwapFunding? = null,
    private val elapsedMillis: () -> Long = SystemClock::elapsedRealtime,
) {
    private val seat get() = device.index
    private val rules get() = device.rules
    private val material: JSONObject get() {
        val mode = SolanaSetupMode.privateMode(rules.network)
        val storage = if (device.records().read("solstart/1", 1)?.text("cluster") == mode.label) mode.storage
            else SolanaSetupMode.Public.storage
        return device.local.getJSONObject(storage)
    }
    private val lease = randomBytes(32).hex()
    private val signedSeen = mutableMapOf<String, Long>()
    private val activityTerms = mutableMapOf<String, ActivityTerms>()
    val websiteTransfers = WebsiteTransfers(elapsedMillis)
    private var lastProgressed: String? = null

    fun prepare(input: SolanaPaymentInput): SolanaDraft {
        require(input.kind in setOf(SolanaPaymentKind.Sol, SolanaPaymentKind.Usdc, SolanaPaymentKind.Shield))
        val amount = SolanaPaymentWire.units(input.amount, input.kind.decimals)
        val state = current()
        val shield = input.kind == SolanaPaymentKind.Shield
        require(!shield || (input.recipient.isEmpty() && state.keys.privateNullifierKey != null)) {
            "Finish verifying both sides of this Solana wallet before moving SOL."
        }
        val pins = pins(state, seat)
        val held = state.sessions.filter { it.open && it.proposal.proposer == seat }
            .mapNotNull { it.proposal.nonceIndex }.toSet()
        rpc.verifyGenesis()
        val accounts = nonceAccounts(state.keys.feeKey)
        val nonce = accounts.mapIndexedNotNull { index, account ->
            if (index in held || account == null) null
            else rpc.nonceValue(account, state.keys.identity.groupKey)?.let { index to it }
        }.firstOrNull() ?: throw WalletFlowError("Create a nonce account for this device before preparing a payment.")
        val intent = if (shield) SolanaEngine.call("publicIntent", input.kind.wire, nonce.first, nonce.second, amount) else {
            val recipient = SolanaPaymentWire.addressKey(input.recipient.trim())
            SolanaEngine.call("publicIntent", input.kind.wire, nonce.first, nonce.second, recipient, amount)
        }
        return draft(intent, pins)
    }

    suspend fun prepareSwap(quote: LiveSwapQuote): SolanaDraft {
        val mark = PublicSolSwapMark.from(quote)
        val amount = BigDecimal(quote.request.estimate.amount).movePointLeft(9).toPlainString()
        val draft = prepare(SolanaPaymentInput(SolanaPaymentKind.Sol, mark.deposit, amount))
        val terms = checkSwap(current(), draft.id, mark, draft.review)
        require(terms.matches(quote)) { "The swap quote changed. Review it again." }
        return draft.copy(swap = terms)
    }

    fun prepareAccount(kind: SolanaPaymentKind): SolanaDraft {
        require(kind == SolanaPaymentKind.CreateNonce || kind == SolanaPaymentKind.EnableUsdc)
        val state = current()
        rpc.verifyGenesis()
        val previous = accountSubmission(kind)
        if (previous != null) {
            val result = observe(previous)
            require(result.status in finishedAccountStatuses) {
                "Check the previous Solana account transaction before starting another."
            }
        }
        val index = if (kind == SolanaPaymentKind.CreateNonce) {
            nonceAccounts(state.keys.feeKey).indexOfFirst { it == null }
                .takeIf { it >= 0 } ?: throw WalletFlowError("This device’s first 100 nonce accounts already exist.")
        } else 0
        val lifetime = rpc.latestBlockhash()
        val intent = SolanaEngine.call("publicIntent", kind.wire, index, lifetime.key)
        return draft(intent, pins(state, seat), lifetime.lastHeight)
    }

    private fun draft(intent: String, pins: String, lastHeight: Long? = null): SolanaDraft {
        val message = SolanaEngine.call("plain_compile_message", intent, pins)
        val chain = rpc.readChain(intent, pins)
        val review = SolanaPaymentWire.checkedReview(message, intent, pins, chain)
        return SolanaDraft(randomBytes(10).hex(), intent, message, pins, review, nowMillis(), lastHeight)
    }

    suspend fun publish(draft: SolanaDraft, beforeWrite: () -> Unit = {}) {
        require(draft.review.kind.decimals != 0)
        val state = current()
        val existing = state.sessions.firstOrNull { it.proposal.id == draft.id }
        if (existing != null) {
            require(existing.proposal.swap == draft.swap?.mark && existing.proposal.intent == draft.intent && existing.proposal.message == draft.message &&
                existing.proposal.proposer == seat) { "The saved Solana proposal changed." }
            return
        }
        require(!state.records.hasDocument("solsessions/${draft.id}"))
        require(nonceFree(state, draft.intent)) { "Another payment already uses this nonce account." }
        draft.swap?.let {
            require(checkSwap(state, draft.id, it.mark, draft.review) == it) {
                "The swap quote changed. Review it again."
            }
        }
        val feeSignature = signDraft(draft, state)
        val fresh = current()
        require(draft.pins == pins(fresh, seat) && nonceFree(fresh, draft.intent)) {
            "The Solana payment changed while it was being reviewed."
        }
        val fields = doc("intent" to draft.intent, "message" to draft.message,
            "feeSig" to feeSignature, "createdAt" to draft.createdAt)
        draft.swap?.let {
            guardDeposit(fresh, draft.id, it.mark)
            fields.put("swap", it.mark.wire)
        }
        beforeWrite()
        device.writeSolanaPart(draft.id, SolanaPart.Proposal, fields)
    }

    suspend fun sendAccount(draft: SolanaDraft): SolanaPaymentResult {
        val kind = draft.review.kind
        require(kind == SolanaPaymentKind.CreateNonce || kind == SolanaPaymentKind.EnableUsdc)
        val before = accountSubmission(kind)
        if (before != null) {
            val status = observe(before)
            if (before.text("id") == draft.id) return status
            require(status.status in finishedAccountStatuses) {
                "Check the previous Solana account transaction before starting another."
            }
        }
        require(rpc.blockHeight() <= checkNotNull(draft.lastHeight)) { "The Solana review expired. Review it again." }
        val state = current()
        val feeSignature = signDraft(draft, state)
        val signed = transaction(draft.intent, draft.pins, draft.message, feeSignature, "")
        val record = doc("id" to draft.id, "txId" to signed.txId, "lastHeight" to draft.lastHeight)
        val result = broadcast(signed, record, kind.wire) {
            require(pins(current(), seat) == draft.pins) { "The Solana fee address changed." }
        }
        return try { observe(record) } catch (_: Exception) { result }
    }

    fun checkAccount(kind: SolanaPaymentKind): SolanaPaymentResult {
        val found = accountSubmission(kind) ?: throw WalletFlowError("There is no saved Solana account transaction.")
        rpc.verifyGenesis()
        return observe(found)
    }

    fun accountHistory(): Set<SolanaPaymentKind> =
        setOf(SolanaPaymentKind.CreateNonce, SolanaPaymentKind.EnableUsdc).filterTo(mutableSetOf()) {
            accountSubmission(it) != null
        }

    private fun signDraft(draft: SolanaDraft, state: PaymentContext): String {
        val chain = checkDraft(draft, state)
        val secret = solanaDeviceFeeKey(material)
        return SolanaEngine.call("plainFeeSign", draft.message, draft.intent, draft.pins, chain,
            doc("secret" to secret.getString("secret")).toString())
    }

    fun checkWebsiteDraft(draft: SolanaDraft) {
        val state = current()
        require(nonceFree(state, draft.intent)) { "Another payment already uses this nonce account." }
        checkDraft(draft, state)
    }

    private fun checkDraft(draft: SolanaDraft, state: PaymentContext): String {
        require(draft.pins == pins(state, seat)) { "The Solana fee address changed. Review the payment again." }
        val chain = rpc.readChain(draft.intent, draft.pins)
        require(SolanaPaymentWire.checkedReview(draft.message, draft.intent, draft.pins, chain) == draft.review) {
            "The Solana payment details changed. Review them again."
        }
        return chain
    }

    suspend fun review(id: String): SolanaCheckedPayment {
        val state = current()
        val session = state.find(id)
        val proposal = session.proposal
        val pins = pins(state, proposal.proposer)
        verifyFee(state, proposal)
        val chain = rpc.readChain(proposal.intent, pins)
        val review = SolanaPaymentWire.checkedReview(proposal.message, proposal.intent, pins, chain)
        val digest = SolanaEngine.call("plainDigest", pins, proposal.message)
        guardSwapCommits(state, proposal)
        val terms = proposal.swap?.let { checkSwap(state, id, it, review) }
        val already = state.reader.commits(proposal, digest).containsKey(seat)
        return SolanaCheckedPayment(proposal, review, digest, session.collecting && !already, terms)
    }

    suspend fun approve(expected: SolanaCheckedPayment) {
        val fresh = review(expected.proposal.id)
        require(fresh == expected) {
            "The Solana payment details changed. Review them again."
        }
        require(fresh.canApprove) { "This Solana payment is no longer collecting this device’s approval." }
        val id = fresh.proposal.id
        val saved = approval(id)
        val entry = if (saved != null) {
            require(saved.text("digest") == fresh.digest && saved.text("swapTerms") == fresh.swap?.fingerprint()) {
                "This device already approved different Solana payment details."
            }
            saved
        } else {
            SolanaEngine.document("sol_nonces", material.getJSONObject("keyPackage").toString(), fresh.digest)
                .put("digest", fresh.digest).also {
                    fresh.swap?.let { terms -> it.put("swapTerms", terms.fingerprint()) }
                    saveApproval(id, it)
                }
        }
        val state = current()
        require(state.find(id).let { it.collecting && it.proposal == fresh.proposal }) {
            "This Solana payment changed before the approval was published."
        }
        guardSwapCommits(state, fresh.proposal)
        val fields = doc("digest" to fresh.digest, "commitments" to entry.getString("commitments"), "at" to nowMillis())
        fresh.swap?.let {
            guardDeposit(state, id, it.mark)
            fields.put("swap", it.mark.wire)
        }
        device.writeSigned("${fresh.proposal.path}/commits/$seat", fields)
    }

    suspend fun advance(id: String): Boolean {
        val state = current()
        val session = state.find(id)
        if (!session.open || session.signature != null) return false
        val proposal = session.proposal
        val pins = pins(state, proposal.proposer)
        val digest = SolanaEngine.call("plainDigest", pins, proposal.message)
        guardSwapCommits(state, proposal)
        val commits = state.reader.commits(proposal, digest)
        if (session.collecting) return publishPackage(state, session, digest, commits)
        val packet = matchingPackage(session, digest, commits) ?: return false
        val signers = packet.keys.toList()
        val shares = state.reader.shares(proposal, digest, signers)
        if (shares.size == rules.approvals) {
            checkSigningSwap(state, proposal, pins)
            val signature = SolanaEngine.call("sol_aggregate", proposal.message, material.getJSONObject("publicKeyPackage").toString(),
                seatMap(packet).toString(), seatMap(shares).toString())
            if (!stillSigning(session, digest, packet)) return false
            device.writeSolanaPart(id, SolanaPart.Signed, doc("signature" to signature))
            return true
        }
        if (seat !in signers || shares.containsKey(seat)) return false
        val saved = approval(id) ?: return false
        return publishShare(state, session, pins, digest, packet, saved)
    }

    private suspend fun publishPackage(state: PaymentContext, session: SolanaSession, digest: String,
        commits: Map<Int, String>): Boolean {
        if (commits.size < rules.approvals) return false
        val proposal = session.proposal
        verifyFee(state, proposal)
        val pins = pins(state, proposal.proposer)
        checkSigningSwap(state, proposal, pins)
        val signers = commits.keys.sorted().take(rules.approvals)
        if (!device.relay.acquire(proposal.path, 10_000, lease)) return false
        val latest = current()
        val checked = latest.find(proposal.id)
        if (!checked.collecting || checked.proposal != proposal || latest.reader.commits(proposal, digest) != commits) return false
        guardSwapCommits(latest, proposal)
        proposal.swap?.let { guardDeposit(latest, proposal.id, it) }
        val packet = signers.associateWith(commits::getValue)
        device.writeSolanaPart(proposal.id, SolanaPart.Package,
            doc("package" to seatMap(packet).toString(), "signers" to JSONArray(signers), "digest" to digest))
        return true
    }

    private fun matchingPackage(session: SolanaSession, digest: String, commits: Map<Int, String>): Map<Int, String>? {
        val packet = session.packet ?: return null
        require(packet.text("digest") == digest) { "The Solana approval package was for a different payment." }
        val raw = packet.getJSONArray("signers")
        val signers = (0 until raw.length()).map { position -> raw.get(position) as? Int ?: -1 }
        require(signers.size == rules.approvals && signers.toSet().size == signers.size && signers.all { it in rules.seats }) {
            "The devices in the Solana approval package did not match the approval rule."
        }
        if (!signers.all(commits::containsKey)) return null
        val expected = signers.associateWith(commits::getValue)
        val actual = JSONObject(packet.getString("package"))
        require(actual.length() == expected.size && expected.all { (n, commit) -> actual.text("$n") == commit }) {
            "The Solana approval package did not match the published commitments."
        }
        return expected
    }

    private suspend fun publishShare(state: PaymentContext, session: SolanaSession, pins: String, digest: String,
        packet: Map<Int, String>, saved: JSONObject): Boolean {
        val proposal = session.proposal
        require(saved.text("digest") == digest && saved.text("commitments") == packet[seat]) {
            "The Solana approval did not match this device’s saved commitment."
        }
        checkSigningSwap(state, proposal, pins)
        val canonicalPacket = seatMap(packet.toSortedMap()).toString()
        val pending = saved.text("share")
        val share = if (pending != null) {
            require(saved.text("package") == canonicalPacket) { "This device already signed another Solana package." }
            pending
        } else {
            verifyFee(state, proposal)
            val chain = rpc.readChain(proposal.intent, pins)
            if (!stillSigning(session, digest, packet)) return false
            val label = if (state.keys.privateNullifierKey == null) state.keys.label else "${rules.network.solanaCluster}-private-public"
            val round = doc("now" to nowMillis() / 1000, "cluster" to label,
                "keyPackage" to material.getJSONObject("keyPackage"), "nonces" to saved.getString("nonces"),
                "commitments" to seatMap(packet))
            val made = SolanaEngine.document("plainSignShare", proposal.message, proposal.intent, pins, chain, round.toString())
            require(made.whole("seat") == seat.toLong() && made.text("digest") == digest)
            made.getString("share").also {
                // Commit the outgoing share and erase its nonces before making the relay write.
                saveApproval(proposal.id, saved.copyDoc().apply {
                    remove("nonces")
                    put("share", it)
                    put("package", canonicalPacket)
                })
            }
        }
        if (!stillSigning(session, digest, packet)) return false
        device.writeSigned("${proposal.path}/shares/$seat", doc("share" to share, "digest" to digest, "at" to nowMillis()))
        return true
    }

    private fun stillSigning(expected: SolanaSession, digest: String, packet: Map<Int, String>): Boolean {
        val latest = current()
        val session = latest.find(expected.proposal.id)
        guardSwapCommits(latest, session.proposal)
        session.proposal.swap?.let { guardDeposit(latest, session.proposal.id, it) }
        return session.open && session.signature == null && session.proposal == expected.proposal &&
            matchingPackage(session, digest, latest.reader.commits(session.proposal, digest)) == packet
    }

    private fun guardSwapCommits(state: PaymentContext, proposal: SolanaProposal) {
        require(!state.reader.mismatchedSwapCommit(proposal) &&
            (proposal.swap != null || approval(proposal.id)?.text("swapTerms") == null)) {
            "The signed approvals contain different swap deposit details."
        }
    }

    private fun guardDeposit(state: PaymentContext, id: String, mark: PublicSolSwapMark) {
        val funding = swapFunding ?: throw WalletFlowError("Swap deposits are unavailable for this wallet.")
        require(funding.withinWindow(mark)) { "The swap approval window closed 30 minutes before the deposit cutoff." }
        require(state.sessions.none { it.proposal.id != id && it.proposal.swap?.deposit == mark.deposit }) {
            "Another shared payment already uses this swap deposit address."
        }
    }

    private suspend fun checkSwap(state: PaymentContext, id: String, mark: PublicSolSwapMark,
        review: SolanaWireReview): SolToZecTerms {
        guardDeposit(state, id, mark)
        val funding = checkNotNull(swapFunding)
        return funding.check(mark, review, state.keys.identity.address)
    }

    private suspend fun checkSigningSwap(state: PaymentContext, proposal: SolanaProposal, pins: String) {
        if (proposal.swap == null) return
        val chain = rpc.readChain(proposal.intent, pins)
        val review = SolanaPaymentWire.checkedReview(proposal.message, proposal.intent, pins, chain)
        checkApprovedSwap(state, proposal, review)
    }

    private suspend fun checkApprovedSwap(state: PaymentContext, proposal: SolanaProposal,
        review: SolanaWireReview): SolToZecTerms? {
        val mark = proposal.swap ?: return null
        val terms = checkSwap(state, proposal.id, mark, review)
        approval(proposal.id)?.let {
            require(it.text("swapTerms") == terms.fingerprint()) { "This device approved different swap terms." }
        }
        return terms
    }

    private suspend fun checkSubmissionSwap(state: PaymentContext, session: SolanaSession, pins: String,
        review: SolanaWireReview): SolToZecTerms? {
        requireSignedApprovals(state, session, pins)
        return checkApprovedSwap(state, session.proposal, review)
    }

    private fun requireSignedApprovals(state: PaymentContext, session: SolanaSession, pins: String) {
        val proposal = session.proposal
        guardSwapCommits(state, proposal)
        val digest = SolanaEngine.call("plainDigest", pins, proposal.message)
        require(matchingPackage(session, digest, state.reader.commits(proposal, digest)) != null) {
            "The signed payment is missing verified approvals."
        }
    }

    suspend fun retrySubmission(id: String): SolanaPaymentResult = submit(id, retry = true)

    private suspend fun submit(id: String, retry: Boolean = false): SolanaPaymentResult {
        val state = current()
        val session = state.find(id)
        val proposal = session.proposal
        val signature = session.signature ?: throw WalletFlowError("Wait for the devices to finish signing.")
        verifyFee(state, proposal)
        val pins = pins(state, proposal.proposer)
        val wire = transaction(proposal.intent, pins, proposal.message, proposal.feeSignature, signature)
        val saved = submission(id)
        require(!retry || saved?.text("txId") == wire.txId) {
            "The transaction changed. Check its status before trying again."
        }
        rpc.verifyGenesis()
        val receipt = rpc.status(wire.txId)
        if (receipt.state != "unseen") return noteReceipt(session, wire, receipt)
        if (!session.open) return SolanaPaymentResult(wire.txId, "Status unverified")
        if (saved != null && (!retry || saved.text("state") != "unverified")) {
            return SolanaPaymentResult(wire.txId, receiptText(saved.getString("state")))
        }
        val chain = rpc.readChain(proposal.intent, pins)
        val review = SolanaPaymentWire.checkedReview(proposal.message, proposal.intent, pins, chain)
        val expected = checkSubmissionSwap(state, session, pins, review)
        if (!device.relay.acquire(proposal.path, 60_000, lease)) {
            return SolanaPaymentResult(wire.txId, "Another device is checking submission")
        }
        val latest = current().find(id)
        require(latest.open && latest.proposal == proposal && latest.signature == signature) {
            "The signed Solana payment changed before submission."
        }
        val result = broadcast(wire, doc("id" to id, "txId" to wire.txId), id) {
            val fresh = current()
            val afterSimulation = fresh.find(id)
            require(afterSimulation.open && afterSimulation.proposal == proposal && afterSimulation.signature == signature) {
                "The signed Solana payment changed during simulation."
            }
            require(checkSubmissionSwap(fresh, afterSimulation, pins, review) == expected) {
                "The swap terms changed before submission."
            }
            val final = current()
            val ready = final.find(id)
            require(ready.open && ready.proposal == proposal && ready.signature == signature &&
                ready.packet?.toString() == afterSimulation.packet?.toString()) {
                "The signed Solana payment changed before submission."
            }
            requireSignedApprovals(final, ready, pins)
            proposal.swap?.let { guardDeposit(final, id, it) }
        }
        val after = try { rpc.status(wire.txId) } catch (_: Exception) { return result }
        return if (after.state == "unseen") result else noteReceipt(session, wire, after)
    }

    suspend fun checkStatus(id: String): SolanaPaymentResult {
        val state = current()
        val session = state.find(id)
        val proposal = session.proposal
        val signature = session.signature ?: throw WalletFlowError("Wait for the devices to finish signing.")
        val wire = transaction(proposal.intent, pins(state, proposal.proposer), proposal.message,
            proposal.feeSignature, signature)
        rpc.verifyGenesis()
        val received = rpc.status(wire.txId)
        if (received.state == "unseen") return SolanaPaymentResult(wire.txId, "Submission unverified")
        return noteReceipt(session, wire, received)
    }

    private suspend fun noteReceipt(session: SolanaSession, wire: SignedTransaction,
        received: SolanaReceipt): SolanaPaymentResult {
        val id = session.proposal.id
        saveSubmission(id, doc("id" to id, "txId" to wire.txId, "state" to received.state, "slot" to received.slot))
        if (received.settled && session.sent == null) {
            val latest = current().find(id)
            require(latest.proposal == session.proposal && latest.signature == session.signature) {
                "The proposed Solana payment changed before confirmation."
            }
            device.writeSolanaPart(id, SolanaPart.Sent,
                doc("txId" to wire.txId, "slot" to checkNotNull(received.slot).toString(), "outcome" to received.state))
        }
        return SolanaPaymentResult(wire.txId, receiptText(received.state))
    }

    fun confirmedSwapDeposit(quote: LiveSwapQuote, originTxs: List<String>): String? {
        if (quote.request.route != LiveSwapRoute.SolToZec || originTxs.isEmpty()) return null
        val state = current()
        if (quote.request.addresses.refund != state.keys.identity.address) return null
        val matches = state.sessions.filter { session ->
            val swap = session.proposal.swap
            swap?.deposit == quote.deposit && swap.cutoff == quote.cutoff && swap.routing == quote.request.routing
        }
        val session = matches.singleOrNull { it.signature != null && !it.conflict } ?: return null
        val proposal = session.proposal
        val terms = historyTerms(session, pins(state, proposal.proposer)) ?: return null
        if (terms.text("recipient") != quote.deposit || terms.text("amount") != quote.request.estimate.amount) return null
        val txId = terms.text("txId")?.takeIf(originTxs::contains) ?: return null
        rpc.verifyGenesis()
        return txId.takeIf { rpc.status(it).state == "confirmed" }
    }

    private suspend fun broadcast(wire: SignedTransaction, record: JSONObject, field: String,
        guard: suspend () -> Unit): SolanaPaymentResult {
        val existing = rpc.status(wire.txId)
        if (existing.state != "unseen") {
            saveSubmission(field, record.put("state", existing.state))
            return SolanaPaymentResult(wire.txId, receiptText(existing.state))
        }
        rpc.simulate(wire.base64)
        guard()
        saveSubmission(field, record.put("state", "unverified"))
        try {
            rpc.submit(wire.base64, wire.txId)
        } catch (_: Exception) {
            return SolanaPaymentResult(wire.txId, "Submission unverified")
        }
        saveSubmission(field, record.put("state", "submitted"))
        return SolanaPaymentResult(wire.txId, "Submitted")
    }

    private fun observe(saved: JSONObject): SolanaPaymentResult {
        rpc.verifyGenesis()
        val id = saved.getString("txId")
        val status = rpc.status(id)
        if (status.state != "unseen") return SolanaPaymentResult(id, receiptText(status.state))
        val last = saved.whole("lastHeight")
        if (last != null && rpc.blockHeight() > last) return SolanaPaymentResult(id, "Expired before confirmation")
        return SolanaPaymentResult(id, "Submission unverified")
    }

    fun rows(): List<SolanaPaymentRow> {
        val state = current()
        val sessions = state.sessions
        activityTerms.keys.retainAll(sessions.mapTo(mutableSetOf()) { it.proposal.id })
        return sessions.mapNotNull { session ->
            val proposal = session.proposal
            val pins = pins(state, proposal.proposer)
            val terms = historyTerms(session, pins) ?: return@mapNotNull null
            val txId = terms.text("txId")
            val saved = submission(proposal.id)?.takeIf { txId != null && it.text("txId") == txId }
            val locally = saved?.text("state")
            val commits = if (session.open && session.signature == null) {
                val digest = SolanaEngine.call("plainDigest", pins, proposal.message)
                state.reader.commits(proposal, digest)
            } else null
            val status = when {
                locally != null -> receiptText(locally)
                session.sent != null -> "Checking on-chain status"
                session.conflict -> "Another payment uses this nonce account"
                session.failed -> "Payment stopped"
                session.signature != null -> "Sending"
                session.packet != null -> "Signing"
                else -> "Waiting for approvals"
            }
            val signed = session.signature != null
            val needsApproval = session.open && session.collecting && commits != null && seat !in commits
            val unit = if (proposal.kind == SolanaPaymentKind.Usdc) "USDC" else "SOL"
            val amount = BigDecimal(terms.getString("amount")).movePointLeft(proposal.kind.decimals)
                .stripTrailingZeros().toPlainString()
            val title = if (proposal.swap == null) proposal.kind.title else "Swap deposit (SOL to ZEC)"
            SolanaPaymentRow(proposal.id, title, status, commits?.size, needsApproval, session.open && !signed,
                signed && (locally != null || session.sent != null), signed && session.open && locally == "unverified",
                proposal.createdAt, proposal.proposer, "$amount $unit", terms.getString("recipient"),
                txId.takeIf { locally != null || session.sent != null }, saved?.whole("slot"), proposal.swap, proposal.kind)
        }
    }

    private fun historyTerms(session: SolanaSession, pins: String): JSONObject? {
        val proposal = session.proposal
        val previous = activityTerms[proposal.id]
        if (previous != null && previous.proposal == proposal && previous.pins == pins &&
            previous.signature == session.signature) return previous.fields
        val fields = try {
            SolanaEngine.document("plainActivityTerms", proposal.intent, pins, proposal.message, proposal.feeSignature,
                session.signature.orEmpty())
        } catch (_: EngineError) {
            null
        }
        activityTerms[proposal.id] = ActivityTerms(proposal, pins, session.signature, fields)
        return fields
    }

    private data class ActivityTerms(
        val proposal: SolanaProposal, val pins: String, val signature: String?, val fields: JSONObject?,
    )

    suspend fun progressPayments() {
        val sessions = current().sessions
        val now = elapsedMillis()
        val signed = sessions.filter { it.open && it.signature != null }
        val activeIds = signed.mapTo(mutableSetOf()) { it.proposal.id }
        signedSeen.keys.retainAll(activeIds)
        activeIds.forEach { signedSeen.putIfAbsent(it, now) }
        val pivot = sessions.indexOfFirst { it.proposal.id == lastProgressed } + 1
        // Resume after the last operation so a slow receipt cannot hold up an unrelated payment.
        for (session in sessions.drop(pivot) + sessions.take(pivot)) {
            val id = session.proposal.id
            lastProgressed = id
            if (session.signature == null) {
                if (session.open && approval(id) != null && advance(id)) return
                continue
            }
            val saved = submission(id)
            if (session.sent != null || saved != null) {
                val settled = saved?.text("state") in setOf("confirmed", "failed")
                if (session.sent != null && settled) continue
                if (session.sent == null && !session.open) continue
                checkStatus(id)
                return
            }
            if (session.open && (session.proposal.proposer == seat ||
                    now - signedSeen.getValue(id) >= senderFallbackMillis)) {
                submit(id)
                return
            }
        }
    }

    private fun receiptText(state: String) = when (state) {
        "confirmed" -> "Confirmed on chain"
        "failed" -> "Failed on chain"
        "submitted" -> "Submitted"
        else -> "Submission unverified"
    }

    private fun verifyFee(state: PaymentContext, proposal: SolanaProposal) {
        val fee = state.reader.uniqueFeeKey(proposal.proposer) ?: throw WalletFlowError("The proposing device’s fee address is unavailable.")
        require(SolanaEngine.call("plainFeeVerified", fee, proposal.message, proposal.feeSignature) == "true") {
            "The proposing device’s Solana fee signature did not match."
        }
    }

    private fun pins(state: PaymentContext, payer: Int): String {
        val fee = state.reader.uniqueFeeKey(payer)
            ?: throw WalletFlowError("The Solana fee address could not be verified.")
        if (payer == seat) require(fee == state.keys.feeKey) { "This device’s fee address changed." }
        val privateNk = state.keys.privateNullifierKey
        return if (privateNk == null) SolanaEngine.call("publicPins", state.keys.identity.groupKey, fee, rules.network.solanaCluster)
        else SolanaEngine.call("publicPins", state.keys.identity.groupKey, fee, rules.network.solanaCluster, privateNk)
    }

    private fun current(): PaymentContext {
        val records = device.records()
        val mode = SolanaSetupMode.privateMode(rules.network)
        val keys = if (records.read("solstart/1", 1)?.text("cluster") == mode.label) {
            verifiedSharedSolanaKeys(material, seat, rules, records)
        } else verifiedSolanaKeys(material, seat, rules, records)
        require(keys.matchesFee(records.read("solfee/$seat", seat))) { "This device’s Solana fee address is unverified." }
        val reader = SolanaPaymentRecords(records, rules.seats, keys.label)
        return PaymentContext(records, keys, reader, reader.sessions())
    }

    private fun nonceAccounts(feeKey: String) = rpc.accounts((0 until 100).map {
        SolanaEngine.call("publicNonceAddress", feeKey, it)
    })

    private fun nonceFree(context: PaymentContext, intent: String) = context.sessions.none {
        it.open && it.proposal.proposer == seat && it.proposal.nonceIndex == SolanaPaymentWire.sendIndex(intent)
    }

    private fun transaction(intent: String, pins: String, message: String, feeSignature: String,
        groupSignature: String): SignedTransaction {
        val wire = SolanaEngine.document("plainWireTransaction", intent, pins, message, feeSignature, groupSignature)
        return SignedTransaction(wire.getString("txId"), wire.getString("transaction").hexBytes().base64())
    }

    private fun accountSubmission(kind: SolanaPaymentKind) =
        submission(kind.wire)

    private fun submission(id: String) = device.local.optJSONObject("solanaSubmissions")?.optJSONObject(id)

    private fun approval(id: String) = device.local.optJSONObject("solanaApprovals")?.optJSONObject(id)

    private fun saveApproval(id: String, value: JSONObject) = saveEntry("solanaApprovals", id, value)

    private fun saveSubmission(id: String, value: JSONObject) = saveEntry("solanaSubmissions", id, value)

    private fun saveEntry(collection: String, key: String, value: JSONObject) {
        val next = device.local.optJSONObject(collection)?.copyDoc() ?: JSONObject()
        device.saveLocal(collection to next.put(key, value))
    }

    private fun seatMap(values: Map<Int, String>): JSONObject =
        JSONObject().apply { values.forEach { (seat, value) -> put("$seat", value) } }

    private data class SignedTransaction(val txId: String, val base64: String)

    private data class PaymentContext(
        val records: WalletRecords, val keys: VerifiedSolanaKeys, val reader: SolanaPaymentRecords,
        val sessions: List<SolanaSession>,
    ) {
        fun find(id: String): SolanaSession {
            val session = sessions.firstOrNull { it.proposal.id == id }
                ?: throw WalletFlowError("The Solana payment is no longer available.")
            return session
        }
    }

    private companion object {
        const val senderFallbackMillis = 30_000L
        val finishedAccountStatuses = setOf("Confirmed on chain", "Failed on chain", "Expired before confirmation")
    }
}
