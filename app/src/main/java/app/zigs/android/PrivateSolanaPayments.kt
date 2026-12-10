package app.zigs.android

import java.math.BigDecimal
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal enum class PrivateSolanaApprovalState(val label: String, val historyOnly: Boolean = false) {
    Review("Review and approve"),
    ApprovedHere("You approved · waiting for the group"),
    Signing("Collecting signatures"),
    GroupApproved("Group approved · awaiting submission"),
    Reported("Submission reported", historyOnly = true),
    ExpiredDeposit("Swap approval window closed", historyOnly = true),
    Expired("Approval window ended", historyOnly = true),
    Stopped("Payment stopped", historyOnly = true),
}

internal data class PrivateSolanaPaymentRow(
    val id: String, val title: String, val state: PrivateSolanaApprovalState,
    val swap: PrivateSolSwapMark? = null, val createdAt: Long? = null,
    val proposer: Int? = null, val expiry: Long? = null, val walletMove: Boolean = false,
    val canCheckSettlement: Boolean = false,
)
internal data class PrivateSolanaReview(
    val id: String, val proposer: Int, val recipient: String, val amount: String, val treeFee: String,
    val expiry: Long, val public: Boolean, val digest: String, val commitment: String, val bodyHash: String,
    val proposalSignature: String, val canApprove: Boolean, val canExecute: Boolean = false,
    val swap: PrivateSolSwapTerms? = null,
)

internal data class PrivateSolanaApprovedPayment(
    val id: String, val proposer: Int, val proposalSignature: String, val intent: String,
    val plan: String, val transact: String, val account: String, val body: String, val inputIds: List<String>,
    val digest: String, val signature: String, val expiry: Long,
    val swap: PrivateSolSwapMark? = null,
) {
    val path: String get() = "solsessions/$id"
}

internal data class SharedPrivateSwapReceipt(val txId: String, val slot: Long, val proposal: String)
internal data class ReportedPrivateExecution(val payment: PrivateSolanaApprovedPayment, val txId: String, val slot: Long, val at: Long)

internal class PrivateSolanaPayments(
    private val device: SharedWallet,
    private val identity: PrivateSolanaIdentity,
    private val swapFunding: PrivateSolSwapFunding? = null,
    private val services: () -> Pair<PublicSolanaRpc, PrivateSolanaHistory>,
) {
    private val mode = identity.mode
    private val rules = device.rules
    private val seat = device.index

    fun rows(): List<PrivateSolanaPaymentRow> {
        val records = device.records()
        val group = material().getString("groupKey")
        val public = SolanaEngine.call("addressFromKey", group)
        return proposals(records).filter(::swapFits).map { payment ->
            val recipient = payment.info.text("recipient")
            val swap = payment.swap
            val walletMove = swap == null && recipient == public
            val title = when {
                swap != null -> "Swap deposit (SOL to ${swap.route.to.symbol})"
                walletMove -> BalanceMoveDirection.ToPublic.title("SOL")
                recipient != null -> "Move SOL to a public address"
                else -> "Private payment"
            }
            val state = rowState(records, payment, group)
            val canCheckSettlement = when (state) {
                PrivateSolanaApprovalState.Reported, PrivateSolanaApprovalState.GroupApproved -> true
                PrivateSolanaApprovalState.ExpiredDeposit, PrivateSolanaApprovalState.Expired -> signed(payment, group)
                else -> false
            }
            PrivateSolanaPaymentRow(payment.id, title, state, swap, payment.createdAt,
                payment.seat, payment.expiry, walletMove, canCheckSettlement)
        }
    }

    private fun rowState(records: WalletRecords, payment: Proposal, group: String) = when {
        payment.failed -> PrivateSolanaApprovalState.Stopped
        payment.reported -> PrivateSolanaApprovalState.Reported
        closed(payment) -> if (payment.swap != null) PrivateSolanaApprovalState.ExpiredDeposit else PrivateSolanaApprovalState.Expired
        signed(payment, group) -> PrivateSolanaApprovalState.GroupApproved
        payment.packet != null -> PrivateSolanaApprovalState.Signing
        records.read("${payment.path}/commits/$seat", seat)?.text("digest") == payment.digest ->
            PrivateSolanaApprovalState.ApprovedHere
        else -> PrivateSolanaApprovalState.Review
    }

    suspend fun review(id: String): PrivateSolanaReview {
        val records = device.records()
        val payment = find(records, id)
        val checked = checked(records, payment)
        return checked.review.copy(canApprove = accepting(records, payment),
            canExecute = !closed(payment) && signed(payment, material().getString("groupKey")) &&
                verifiedPackage(records, payment) != null &&
                device.canExecutePrivateSolana())
    }

    fun approved(id: String, requireOpen: Boolean = true): PrivateSolanaApprovedPayment {
        val records = device.records()
        val payment = find(records, id)
        require(signed(payment, material().getString("groupKey")) && swapFits(payment) &&
            (!requireOpen || (!closed(payment) && verifiedPackage(records, payment) != null))) {
            "This private Solana payment is not available for execution."
        }
        return payment.approved()
    }

    fun readyToExecute(): List<PrivateSolanaApprovedPayment> {
        val group = material().getString("groupKey")
        val records = device.records()
        return proposals(records).filter { !closed(it) && signed(it, group) && verifiedPackage(records, it) != null }
            .sortedWith(compareBy<Proposal> { it.seat != seat }.thenBy { it.createdAt })
            .map { it.approved() }
    }

    fun reportedExecutions(): List<ReportedPrivateExecution> {
        val snapshot = device.records()
        val group = material().getString("groupKey")
        return proposals(snapshot).mapNotNull { payment ->
            if (!payment.reported || payment.failed || !signed(payment, group) || !swapFits(payment)) return@mapNotNull null
            val fields = snapshot.solanaPart(payment.path, SolanaPart.Sent)?.fields ?: return@mapNotNull null
            if (fields.text("outcome") !in setOf("confirmed", "finalized")) return@mapNotNull null
            val txId = fields.text("txId")?.takeIf { it.length in 64..88 } ?: return@mapNotNull null
            if (safeRead { NearBase58.decode(txId, 64) } == null) return@mapNotNull null
            val slot = (fields.text("slot")?.toLongOrNull() ?: fields.whole("slot"))?.takeIf { it > 0 } ?: return@mapNotNull null
            ReportedPrivateExecution(payment.approved(), txId, slot, payment.createdAt)
        }
    }

    fun historicalProposerKey(payment: PrivateSolanaApprovedPayment): String =
        fee(device.records(), payment.proposer) ?: throw WalletFlowError("The original Solana fee address is unavailable.")

    fun sharedSwapReceipts(quote: LiveSwapQuote, hashes: List<String>): List<SharedPrivateSwapReceipt> {
        val mark = PrivateSolSwapMark.from(quote)
        val records = device.records()
        val group = material().getString("groupKey")
        return proposals(records).mapNotNull { payment ->
            if (payment.swap != mark || !swapFits(payment) || !signed(payment, group) ||
                payment.info.text("amount") != quote.request.estimate.amount) return@mapNotNull null
            val feeKey = fee(records, payment.seat) ?: return@mapNotNull null
            if (SolanaEngine.call("addressFromKey", feeKey) != quote.request.addresses.refund) return@mapNotNull null
            val receipt = records.solanaPart(payment.path, SolanaPart.Sent)?.fields ?: return@mapNotNull null
            if (receipt.text("outcome") !in setOf("confirmed", "finalized")) return@mapNotNull null
            val txId = receipt.text("txId")?.takeIf(hashes::contains) ?: return@mapNotNull null
            val slot = receipt.text("slot")?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            SharedPrivateSwapReceipt(txId, slot, payment.info.getString("account"))
        }.distinct()
    }

    suspend fun recheckExecutionSwap(expected: PrivateSolanaApprovedPayment, terms: PrivateSolSwapTerms?) {
        if (expected.swap == null) {
            require(terms == null)
            return
        }
        require(terms?.mark == expected.swap) { "Review the swap deposit again." }
        val records = device.records()
        val payment = find(records, expected.id)
        require(approved(expected.id) == expected) { "The group approval changed." }
        val mark = expected.swap
        val payer = fee(records, payment.seat) ?: throw WalletFlowError(
            if (device.fileSetup != null) "Disconnect Tor and import the proposing device’s latest setup file."
            else "The proposing device’s fee address is unavailable.")
        val refund = SolanaEngine.call("addressFromKey", payer)
        guardDeposit(records, expected.id, mark)
        val fresh = checkNotNull(swapFunding).check(mark, checkNotNull(terms).units, refund, expected.expiry)
        require(fresh == terms && approved(expected.id) == expected) { "The swap terms or approval changed." }
        guardDeposit(device.records(), expected.id, mark)
    }

    suspend fun approve(expected: PrivateSolanaReview) {
        val fresh = review(expected.id)
        require(fresh == expected && fresh.canApprove) { "The private payment changed. Review it again." }
        val records = device.records()
        val payment = find(records, expected.id)
        require(payment.signature == expected.proposalSignature && accepting(records, payment)) {
            "This private payment is no longer collecting approvals."
        }
        requireUnusedPair(records, payment)
        val entry = saved(payment.id) ?: SolanaEngine.document("sol_nonces",
            material().getJSONObject("keyPackage").toString(), expected.digest).also { nonces ->
            save(payment.id, nonces.put("digest", expected.digest).put("proposal", payment.signature)
                .put("commitment", expected.commitment).put("bodyHash", expected.bodyHash)
                .put("pair", payment.info.getString("pair"))
                .put("swapTerms", fresh.swap?.fingerprint()))
        }
        require(entry.text("digest") == expected.digest && entry.text("proposal") == payment.signature &&
            entry.text("swapTerms") == fresh.swap?.fingerprint() && entry.has("nonces")) {
            "This device already approved different private payment details."
        }
        val fields = doc("digest" to expected.digest, "commitments" to entry.getString("commitments"), "at" to nowMillis())
        payment.swap?.let {
            guardDeposit(records, payment.id, it)
            fields.put("swap", it.wire)
        }
        device.writeSigned("${payment.path}/commits/$seat", fields)
    }

    suspend fun progress() {
        val journal = journal()
        for (id in journal.keys()) {
            val entry = journal.optJSONObject(id) ?: continue
            val records = device.records()
            val payment = proposal(records, id) ?: continue
            if (closed(payment) || entry.text("proposal") != payment.signature ||
                entry.text("digest") != payment.digest || signed(payment, material().getString("groupKey"))) continue
            val round = verifiedPackage(records, payment) ?: continue
            if (round.text("$seat") != entry.text("commitments") || !round.has("$seat")) continue
            if (records.read("${payment.path}/shares/$seat", seat)?.text("digest") == payment.digest) continue
            publishShare(payment, entry, round)
        }
    }

    suspend fun coordinate() {
        if (!device.canWritePaymentRoot) return
        val snapshot = device.records()
        val group = material().getString("groupKey")
        for (payment in proposals(snapshot)) {
            if (closed(payment) || signed(payment, group)) continue
            val commits = committed(snapshot, payment)
            if (payment.packet == null && commits.length() == rules.approvals) {
                publishPackage(payment, commits)
            } else {
                val packet = verifiedPackage(snapshot, payment) ?: continue
                val shares = shares(snapshot, payment, packet) ?: continue
                publishAggregate(payment, packet, shares)
            }
        }
    }

    private fun committed(records: WalletRecords, payment: Proposal): JSONObject {
        val commitments = rules.seats.mapNotNull { n ->
            val fields = records.read("${payment.path}/commits/$n", n) ?: return@mapNotNull null
            val commitment = fields.text("commitments")?.takeIf(commitmentPattern::matches) ?: return@mapNotNull null
            if (fields.text("digest") != payment.digest || !sameMark(fields, payment)) null else "$n" to commitment
        }.take(rules.approvals)
        return JSONObject().apply { commitments.forEach { (seat, value) -> put(seat, value) } }
    }

    private fun shares(records: WalletRecords, payment: Proposal, packet: JSONObject): JSONObject? {
        val whole = JSONObject()
        for (n in packet.keys()) {
            val fields = records.read("${payment.path}/shares/$n", n.toInt()) ?: return null
            val share = fields.text("share")?.takeIf(keyPattern::matches) ?: return null
            if (fields.text("digest") != payment.digest) return null
            whole.put(n, share)
        }
        return whole
    }

    private suspend fun publishPackage(payment: Proposal, commitments: JSONObject) {
        if (payment.swap != null) checked(device.records(), payment)
        if (!leaseCoordination(payment)) return
        val records = device.records()
        val latest = proposal(records, payment.id) ?: return
        if (latest.signature != payment.signature || closed(latest) || latest.packet != null ||
            committed(records, latest).toString() != commitments.toString()) return
        latest.swap?.let { guardDeposit(records, latest.id, it) }
        feeForCoordination(records)
        val seats = commitments.keys().asSequence().map(String::toInt).toList()
        device.writeSolanaPart(payment.id, SolanaPart.Package, doc("package" to commitments.toString(),
            "signers" to JSONArray(seats), "digest" to payment.digest))
    }

    private suspend fun publishAggregate(payment: Proposal, packet: JSONObject, combinedShares: JSONObject) {
        if (payment.swap != null) checked(device.records(), payment)
        if (!leaseCoordination(payment) || !stillSigning(payment, packet)) return
        val records = device.records()
        if (shares(records, payment, packet)?.toString() != combinedShares.toString()) return
        feeForCoordination(records)
        val aggregate = SolanaEngine.call("sol_aggregate", payment.digest,
            material().getJSONObject("publicKeyPackage").toString(), packet.toString(), combinedShares.toString())
        device.writeSolanaPart(payment.id, SolanaPart.Signed, doc("signature" to aggregate))
    }

    private suspend fun leaseCoordination(payment: Proposal): Boolean {
        // The paired journal has one authenticated writer for the root. The wallet session
        // serializes local updates, and peer files cannot replace this device’s history.
        if (device.fileSetup != null) return device.canWritePaymentRoot
        val protected = device.protectedSolanaExecution()
        val path = if (protected) "${payment.path}/locks/coordination" else payment.path
        return device.relay.acquire(path, 10_000, device.solanaLeaseHolder)
    }

    private fun feeForCoordination(records: WalletRecords) {
        val keys = verifiedPrivateSolanaKeys(material(), seat, rules, records, mode)
        require(keys.identity == identity && keys.matchesFee(records.read("solfee/$seat", seat))) {
            "This device could not verify the private Solana wallet."
        }
    }

    private suspend fun publishShare(payment: Proposal, entry: JSONObject, round: JSONObject) {
        val held = entry.text("share")
        val checkedSwap = if (payment.swap == null) null else checked(device.records(), payment)
        require(entry.text("swapTerms") == checkedSwap?.review?.swap?.fingerprint()) {
            "This device approved different swap terms."
        }
        val share = if (held != null) {
            require(entry.text("package") == round.toString()) { "This device already signed another approval package." }
            held
        } else {
            val records = device.records()
            val checked = checkedSwap ?: checked(records, payment)
            if (!stillSigning(payment, round)) return
            val args = checked.arguments
            val request = doc("now" to checked.now,
                "cluster" to mode.label, "keyPackage" to material().getJSONObject("keyPackage"),
                "nonces" to entry.getString("nonces"), "commitments" to round)
            val made = SolanaEngine.document("signPrivatePayment", *args, request.toString())
            require(made.whole("seat") == seat.toLong() && made.text("digest") == payment.digest)
            made.getString("share").also {
                // Commit the outgoing share with nonce removal before notifying the group.
                save(payment.id, entry.copyDoc().apply {
                    remove("nonces")
                    put("share", it)
                    put("package", round.toString())
                })
            }
        }
        if (!stillSigning(payment, round)) return
        device.writeSigned("${payment.path}/shares/$seat",
            doc("seat" to seat, "digest" to payment.digest, "share" to share, "at" to nowMillis()))
    }

    private fun stillSigning(expected: Proposal, round: JSONObject): Boolean {
        val latest = device.records()
        val payment = proposal(latest, expected.id) ?: return false
        return payment.signature == expected.signature && !closed(payment) &&
            !signed(payment, material().getString("groupKey")) &&
            (payment.swap == null || !hasDeposit(latest, payment.swap.deposit, payment.id)) &&
            verifiedPackage(latest, payment)?.toString() == round.toString() &&
            payment.info.getString("pair") !in usedPairs(latest, payment.id)
    }

    private fun verifiedPackage(records: WalletRecords, payment: Proposal): JSONObject? {
        if (conflictingMark(records, payment)) return null
        val packet = payment.packet ?: return null
        val signers = packet.optJSONArray("signers") ?: return null
        if (signers.length() != rules.approvals || packet.text("digest") != payment.digest) return null
        val numbers = (0 until signers.length()).map { signers.opt(it) as? Int ?: return null }
        if (numbers.toSet().size != numbers.size || numbers.any { it !in rules.seats }) return null
        val supplied = runCatching { JSONObject(packet.getString("package")) }.getOrNull() ?: return null
        if (supplied.length() != numbers.size) return null
        val expected = JSONObject()
        for (n in numbers.sorted()) {
            val commit = records.read("${payment.path}/commits/$n", n) ?: return null
            val value = commit.text("commitments")?.takeIf(commitmentPattern::matches) ?: return null
            if (commit.text("digest") != payment.digest || !sameMark(commit, payment) || supplied.text("$n") != value) return null
            expected.put("$n", value)
        }
        return expected
    }

    private fun accepting(records: WalletRecords, payment: Proposal): Boolean =
        !closed(payment) && payment.packet == null && !conflictingMark(records, payment) &&
            records.read("${payment.path}/commits/$seat", seat) == null &&
            saved(payment.id)?.text("proposal").let { it == null || it == payment.signature }

    private suspend fun checked(records: WalletRecords, payment: Proposal): Checked {
        require(!closed(payment)) { "This private Solana payment or swap approval window is closed." }
        require(!conflictingMark(records, payment)) { "The signed approvals contain different swap deposit details." }
        val keys = material()
        val verified = verifiedPrivateSolanaKeys(keys, seat, rules, records, mode)
        require(verified.identity == identity && verified.matchesFee(records.read("solfee/$seat", seat))) {
            "This device’s private Solana fee address could not be verified."
        }
        val payer = fee(records, payment.seat) ?: throw WalletFlowError("The proposing device’s fee address is unavailable.")
        require(rules.seats.none { it != payment.seat && fee(records, it) == payer }) {
            "The proposing device’s fee address is shared by another device."
        }
        val (rpc, history) = services()
        val genesis = rpc.verifyPrivatePrograms(mode)
        val inputs = history.spendInputs(identity, keys.getString("solSeed"), keys.getString("groupKey"), payment.inputs)
        val approved = JSONArray()
        journal().let { log -> log.keys().forEach { id ->
            val saved = log.getJSONObject(id)
            approved.put(JSONArray().put(saved.getString("commitment")).put(saved.getString("bodyHash")))
        } }
        val now = nowMillis() / 1000
        val evidence = rpc.privatePaymentAccounts(payment.info, inputs.getLong("slot"))
            .put("genesis", genesis).put("notes", inputs.getJSONArray("inputs"))
            .put("usedPairs", JSONArray(usedPairs(records, payment.id))).put("approved", approved).put("now", now)
        val args = arrayOf<Any>(keys.getJSONObject("keyPackage").toString(), keys.getJSONObject("publicKeyPackage").toString(),
            seat, rules.devices, rules.approvals, mode.label, keys.getString("solSeed"), payer,
            payment.intent, payment.plan, payment.transact, payment.account, payment.body, evidence.toString())
        val result = SolanaEngine.document("reviewPrivatePayment", *args)
        val expiry = result.getLong("expiry")
        require(result.getString("digest") == payment.digest && expiry == payment.expiry)
        val unit = result.getString("asset")
        val decimals = if (unit == "SOL") 9 else 6
        val swap = payment.swap?.let { verifySwap(records, payment, it, result, payer) }
        val review = PrivateSolanaReview(payment.id, payment.seat, result.getString("recipient"),
            "${amount(result.getString("amount"), decimals)} $unit", "${amount(result.getString("treeFee"), 9)} SOL",
            expiry, result.getBoolean("public"), payment.digest, result.getString("commitment"),
            result.getString("bodyHash"), payment.signature, false, swap = swap)
        return Checked(review, args, now)
    }

    private suspend fun verifySwap(records: WalletRecords, payment: Proposal, mark: PrivateSolSwapMark,
        result: JSONObject, payer: String): PrivateSolSwapTerms {
        guardDeposit(records, payment.id, mark)
        require(result.opt("public") == true && result.text("asset") == "SOL" && result.text("recipient") == mark.deposit) {
            "The verified withdrawal does not match the swap deposit."
        }
        val refund = SolanaEngine.call("addressFromKey", payer)
        val terms = checkNotNull(swapFunding).check(mark, result.getString("amount"), refund, payment.expiry)
        guardDeposit(device.records(), payment.id, mark)
        saved(payment.id)?.let {
            require(it.text("swapTerms") == terms.fingerprint()) { "This device approved different swap terms." }
        }
        return terms
    }

    fun guardDeposit(records: WalletRecords, id: String?, mark: PrivateSolSwapMark) {
        require(swapFunding?.withinWindow(mark) == true) { "The swap approval window closed." }
        require(!hasDeposit(records, mark.deposit, id)) { "Another shared payment already uses this swap deposit address." }
    }

    private fun hasDeposit(records: WalletRecords, address: String, id: String?): Boolean =
        records.ids("solsessions").any { other ->
            if (other == id || !validSolanaSessionId(other)) return@any false
            val fields = records.solanaPart("solsessions/$other", SolanaPart.Proposal)?.fields ?: return@any false
            val mark = fields.text("swap") ?: return@any false
            PrivateSolSwapMark.read(mark)?.deposit == address || PublicSolSwapMark.read(mark)?.deposit == address
        }

    // Web private-pool commitments predate the optional swap field. The marked proposal and its
    // live quote are checked separately even when a web signer sends only the transaction digest.
    private fun sameMark(fields: JSONObject, payment: Proposal): Boolean = !fields.has("swap") ||
        (payment.swap != null && fields.text("swap") == payment.swap.wire)

    private fun conflictingMark(records: WalletRecords, payment: Proposal): Boolean =
        (payment.swapWire == null && saved(payment.id)?.text("swapTerms") != null) || rules.seats.any { n ->
            val commit = records.read("${payment.path}/commits/$n", n) ?: return@any false
            !sameMark(commit, payment)
        }

    private fun swapFits(payment: Proposal): Boolean = payment.swapWire == null ||
        (mode == SolanaSetupMode.PrivateMainnet && swapFunding != null && payment.swap?.let {
            payment.info.text("recipient") == it.deposit && payment.expiry <= it.approvalCutoff.epochSecond
        } == true)

    private fun closed(payment: Proposal): Boolean = payment.failed || payment.reported ||
        payment.expiry <= nowMillis() / 1000 || !swapFits(payment)

    fun usedPairs(records: WalletRecords, current: String? = null): List<String> {
        val local = journal()
        val pairs = local.keys().asSequence().filter { it != current }
            .map { local.getJSONObject(it).getString("pair") }.toMutableSet()
        records.ids("solsessions").filter { it != current && validSolanaSessionId(it) }.forEach { id ->
            val fields = records.solanaPart("solsessions/$id", SolanaPart.Proposal)?.fields ?: return@forEach
            val intent = fields.text("intent") ?: return@forEach
            val pair = when (intent.take(2)) {
                "08", "0a", "10" -> readPair(intent, fields.text("plan"), fields.text("transact"), "proof")
                "03" -> readPair(fields.text("message"), "", "", "message")
                else -> null
            }
            pair?.let(pairs::add)
        }
        return pairs.toList()
    }

    fun reservedNotes(records: WalletRecords): Set<String> = proposals(records).asSequence()
        .filter { !it.failed && !it.reported && it.expiry > nowMillis() / 1000 }
        .flatMap { it.inputs.asSequence() }.toSet()

    private fun requireUnusedPair(records: WalletRecords, payment: Proposal) {
        require(payment.info.getString("pair") !in usedPairs(records, payment.id)) {
            "Another private Solana proposal used this payment’s signing context."
        }
    }

    private fun readPair(input: String?, plan: String?, proof: String?, type: String): String? {
        if (input == null || plan == null || proof == null) return null
        return safeRead { SolanaEngine.call("privatePaymentPair", input, plan, proof, type) }
    }

    private fun proposals(records: WalletRecords): List<Proposal> =
        records.ids("solsessions").mapNotNull { proposal(records, it) }.sortedByDescending { it.createdAt }

    private fun find(records: WalletRecords, id: String): Proposal =
        proposal(records, id) ?: throw WalletFlowError("This private Solana payment is unavailable.")

    private fun proposal(records: WalletRecords, id: String): Proposal? {
        if (!validSolanaSessionId(id)) return null
        val path = "solsessions/$id"
        val signed = records.solanaPart(path, SolanaPart.Proposal) ?: return null
        val fields = signed.fields
        val intent = fields.text("intent")?.takeIf { it.take(2) in setOf("08", "0a") } ?: return null
        val plan = fields.text("plan") ?: return null
        val transact = fields.text("transact") ?: return null
        val account = fields.text("account") ?: return null
        val body = fields.text("body") ?: return null
        val info = safeRead { SolanaEngine.document("readPrivatePayment", intent, plan, transact, account, body, mode.label) }
            ?: return null
        val ids = fields.optJSONArray("inputIds") ?: return null
        if (ids.length() != info.getInt("inputCount") || ids.length() !in 1..18) return null
        val inputs = (0 until ids.length()).map { (ids.opt(it) as? String)?.takeIf(keyPattern::matches) ?: return null }
        val expiry = info.getLong("expiry")
        if (inputs.toSet().size != inputs.size || (fields.text("expiry")?.toLongOrNull() ?: fields.whole("expiry")) != expiry ||
            fields.text("salt") != info.getString("pair").takeLast(32)) return null
        val created = fields.whole("createdAt")?.takeIf { it in 1..nowMillis() + 86_400_000 } ?: return null
        val packet = records.solanaPart(path, SolanaPart.Package)?.fields
        val aggregate = records.solanaPart(path, SolanaPart.Signed)?.fields?.text("signature")
            ?.takeIf(signaturePattern::matches)
        return Proposal(id, signed.seat, signed.signature, intent, plan, transact, account, body, inputs, info, created,
            expiry, packet, aggregate, if (fields.has("swap")) fields.text("swap").orEmpty() else null,
            records.solanaPart(path, SolanaPart.Failure) != null,
            records.solanaPart(path, SolanaPart.Sent) != null)
    }

    private fun signed(payment: Proposal, group: String): Boolean =
        payment.packet?.text("digest") == payment.digest && payment.aggregate?.let {
            SolanaEngine.call("verifyPrivateApproval", group, payment.digest, it) == "true"
        } == true

    private fun fee(records: WalletRecords, n: Int): String? = records.read("solfee/$n", n)
        ?.takeIf { it.text("cluster") == mode.label }?.text("key")?.takeIf(keyPattern::matches)

    private fun material() = device.local.getJSONObject(mode.storage)
    private fun journal() = device.local.optJSONObject("privateSolanaApprovals") ?: JSONObject()
    private fun saved(id: String) = journal().optJSONObject(id)
    private fun save(id: String, entry: JSONObject) =
        device.saveLocal("privateSolanaApprovals" to journal().copyDoc().put(id, entry))

    private fun amount(value: String, decimals: Int) = BigDecimal(value).movePointLeft(decimals)
        .stripTrailingZeros().toPlainString()

    private inline fun <T> safeRead(block: () -> T): T? = try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: WalletFlowError) {
        null
    } catch (_: EngineError) {
        null
    }

    private data class Checked(val review: PrivateSolanaReview, val arguments: Array<Any>, val now: Long)
    private data class Proposal(
        val id: String, val seat: Int, val signature: String, val intent: String, val plan: String, val transact: String,
        val account: String, val body: String, val inputs: List<String>, val info: JSONObject, val createdAt: Long,
        val expiry: Long, val packet: JSONObject?, val aggregate: String?, val swapWire: String?, val failed: Boolean,
        val reported: Boolean,
    ) {
        val path: String get() = "solsessions/$id"
        val digest: String get() = info.getString("digest")
        val swap = swapWire?.let(PrivateSolSwapMark::read)
        fun approved() = PrivateSolanaApprovedPayment(id, seat, signature, intent, plan, transact, account,
            body, inputs, digest, checkNotNull(aggregate), expiry, swap)
    }

    private companion object {
        val keyPattern = Regex("[0-9a-f]{64}")
        val signaturePattern = Regex("[0-9a-f]{128}")
        val commitmentPattern = Regex("(?:[0-9a-f]{2}){1,1232}")
    }
}
