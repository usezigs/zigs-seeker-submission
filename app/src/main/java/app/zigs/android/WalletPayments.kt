package app.zigs.android

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal data class PaymentRecipient(val to: String, val amount: Long, val memo: String = "", val name: String? = null)

internal data class PaymentReview(
    val id: String,
    val recipients: List<PaymentRecipient>,
    val amount: Long,
    val fee: Long,
    val sighash: String,
    val txid: String,
    val expiry: Long,
    val swap: ZecSwapMarker? = null,
    val replacementId: String? = null,
    val standardFee: Long = fee,
)

internal data class PaymentDraft(
    val review: PaymentReview, val proposal: String, val swapTerms: ZecSwapTerms? = null,
    val publicMove: ZecPublicMove? = null,
    val trackedRequest: TrackedZcashRequest? = null,
    val walletNote: String? = null,
    val renewal: ZecRenewal? = null,
    val fromSend: Boolean = false,
    val recipientNameNotices: Map<String, String> = emptyMap(),
    val clearSavedSend: Boolean = false,
    val sendReviewedAt: Long? = null,
    val deadline: ZecPaymentDeadline? = null,
)

internal const val zecSendReviewLifetime = 5 * 60_000L
internal const val zecSendReviewExpiredMessage = "This review is out of date. Check the payment again."

internal class ZecSendReviewExpired : IllegalStateException(zecSendReviewExpiredMessage)

internal data class ZecApprovalDevice(val number: Int, val name: String?) {
    val label: String get() = if (name == null) "device $number" else "device $number ($name)"
}

internal data class ZecApprovalProgress(val received: Int, val required: Int, val waitingDevice: ZecApprovalDevice? = null)

internal const val zecAwaitingOtherApprovals = "Approved · waiting for the other signer"
internal const val zecAwaitingSender = "Waiting for a signing device to send"
internal const val zecReadyToProve = "Ready to build proof"
internal const val zecProofReady = "Proof ready"
internal const val zecApprovalReleased = "Approval released on this device"

internal sealed interface ZecFinishStep {
    data object BuildProof : ZecFinishStep
    data class Send(val fingerprint: String) : ZecFinishStep
}

internal sealed interface ZecSignatureProgress {
    data class Preparing(val proposer: ZecApprovalDevice?) : ZecSignatureProgress
    data class Collecting(val received: Int, val required: Int, val waiting: List<ZecApprovalDevice>) : ZecSignatureProgress
    data object Unverified : ZecSignatureProgress
}

internal data class ZecPublicMove(val group: String, val recipient: PaymentRecipient) {
    fun check(walletGroup: String, publicAddress: String, review: PaymentReview) {
        require(group == walletGroup && recipient.to == publicAddress && recipient.memo.isEmpty() &&
            review.swap == null && review.recipients == listOf(recipient) && review.amount == recipient.amount) {
            "Review the original move into this wallet’s public ZEC balance again."
        }
    }
}

internal data class PaymentState(
    val review: PaymentReview,
    val status: String,
    val pending: Boolean,
    val canApprove: Boolean = false,
    val finishStep: ZecFinishStep? = null,
    val canCancel: Boolean = false,
    val createdAt: Long? = null,
    val walletNote: String? = null,
    val replacementAddress: ReplacementAddressStatus? = null,
    val canCompareReplacementAddress: Boolean = false,
    val canCheckSubmission: Boolean = false,
    val canResend: Boolean = false,
    val knownSubmission: Boolean = false,
    val renewalMode: ZecRenewalMode? = null,
    val canReadRawReceipt: Boolean = false,
    val approvalProgress: ZecApprovalProgress? = null,
    val signatureProgress: ZecSignatureProgress? = null,
    val releasableHold: ZecSendHold? = null,
    val recoveryEvidence: ZecRecoveryEvidence? = null,
    val deadline: ZecPaymentDeadline? = null,
) {
    val canBuildProof get() = finishStep == ZecFinishStep.BuildProof
    val canSubmit get() = finishStep is ZecFinishStep.Send
    val canProposeAgain get() = renewalMode != null
}

internal data class RawZecReceipt(val hex: String, val fromChain: Boolean) {
    val bytes get() = hex.length / 2
}

internal const val walletNoteLimit = 80
private const val replacementAddressChecksField = "replacementAddressChecks"
private const val paymentResendDelay = 10 * 60_000L
private const val localZecProposals = "localZecProposals"
private const val localZecSigningSeen = "localZecSigningSeen"
// Zigs payment proofs and the limited payee list fit comfortably within this clipboard budget.
internal const val maxZecReceiptBytes = 128 * 1024

internal class WalletPayments(
    private val device: SharedWallet,
    private val chain: ChainScan,
    private val lightWallet: LightWallet,
    private val swapFunding: ZecSwapFunding? = null,
    private val names: ZcashNames? = null,
    private val reviewClock: () -> Long = SystemClock::elapsedRealtime,
    private val replacement: (String) -> WalletReplacement? = { null },
) {
    private val index get() = device.index
    private val rule = device.rules
    private val local get() = device.local

    fun items(records: WalletRecords, wallet: JSONObject): List<PaymentState> = records.paymentIds()
        .mapNotNull { id ->
            try { state(id, records, wallet) } catch (_: Exception) { null }
        }.sortedBy { it.review.id }

    private fun state(id: String, records: WalletRecords, wallet: JSONObject): PaymentState? {
        val proposal = records.part(id, PaymentPart.Proposal) ?: return null
        val review = inspect(id, proposal, wallet)
        val cancelled = records.part(id, PaymentPart.Cancel) != null
        val failed = records.part(id, PaymentPart.Failure) != null
        val commits = commits(id, records)
        val submitted = local.optJSONObject("submissions")?.optJSONObject(id)
        val requested = submitted?.text("txid") == review.txid
        val accepted = requested && submitted?.opt("accepted") == true
        val mined = chain.confirmed(review.txid)
        val localApproval = local.optJSONObject("approvals")?.optJSONObject(id)
        val approval = localApproval?.text("sighash")
        val matchesApproval = approvalMatches(review, localApproval)
        val approvalChanged = approval != null && !matchesApproval
        val pastWindow = review.expiry <= chain.tip
        val deadline = chain.deadline(rule.network, review.expiry)
        val windowClosed = deadline?.window?.closed == true
        val signed = records.part(id, PaymentPart.Signed)?.text("signed").orEmpty()
        val final = records.part(id, PaymentPart.Final)?.optJSONObject("final")
        val remote = records.part(id, PaymentPart.Package)
        val originatedHere = local.optJSONObject(localZecProposals)?.text(id) == review.sighash
        val expiryBinding = approval ?: review.sighash.takeIf { pastWindow && !mined && originatedHere }
        val chainState = if (mined || pastWindow || matchesApproval) {
            chain.sessionState(proposal.getString("pczt"), signed, expiryBinding.orEmpty())
        } else null
        val confirmed = !approvalChanged && chainState?.text("state") == "done" && chainState.text("txid") == review.txid
        val spent = !mined && matchesApproval && chain.isCurrent() &&
            chainState?.text("txid") == review.txid && chainState.opt("spent") == true
        val peerSent = records.part(id, PaymentPart.Sent)?.text("broadcastTxid") == review.txid
        val maybeSent = requested || peerSent || records.hasPaymentSigningEvidence(id) ||
            local.optJSONObject(localZecSigningSeen)?.optBoolean(id) == true || localApproval?.has("share") == true
        val current = chain.isCurrent()
        val unsignedExpired = current && windowClosed && !maybeSent && approval == null &&
            !cancelled && !failed && !mined && !spent
        val awaitingExpiryCheck = windowClosed && maybeSent && !mined && !spent &&
            (chain.tip < review.expiry + zecReorgMargin || !current)
        val unclosed = !cancelled && !failed && !mined && !pastWindow && !requested && !peerSent && !spent
        val open = unclosed && !windowClosed
        val replacementAddress = replacementAddressStatus(review, records)
        val problem = replacementAddress?.problem ?: swapProblem(review)
        val verifiedExpiry = chainState?.text("state") == "expired" && chainState.text("txid") == review.txid
        val renewalMode = when {
            unsignedExpired -> ZecRenewalMode.Fresh
            verifiedExpiry && (originatedHere || matchesApproval) -> ZecRenewalMode.SameInputs
            else -> null
        }?.takeIf {
            !approvalChanged && current && device.canWritePaymentRoot && review.swap == null &&
                canRenewDestination(review, replacementAddress, records)
        }
        val selected = selectedSigners(remote)
        val received = if (selected.isEmpty()) null else runCatching { shares(id, records) }.getOrNull()
        val signatureProgress = if (open && problem == null && !approvalChanged &&
            (records.hasSigningPackage(id) || commits.length() >= rule.approvals)) {
            signatureProgress(id, proposal, remote, selected, commits, received, records, wallet)
        } else null
        val ready = signatureProgress is ZecSignatureProgress.Collecting && signatureProgress.waiting.isEmpty()
        val canStartApproval = open && !approvalChanged && selected.isEmpty() && !commits.has("$index") && !released(localApproval)
        val canCheckSubmission = !confirmed && !spent && (requested || peerSent || mined || windowClosed && maybeSent)
        val canFinish = device.canWritePaymentRoot && ready && index in selected && signingApprovalMatches(review, localApproval) &&
            (review.swap == null || localApproval?.text("swapTerms") != null)
        val finishStep = if (canFinish) {
            checkedFinalBytes(review.txid, final)?.let { ZecFinishStep.Send(transactionFingerprint(it)) }
                ?: ZecFinishStep.BuildProof
        } else null
        val status = when {
            confirmed -> "Confirmed on chain"
            mined -> "On chain · approval unverified"
            spent -> zecFundsSpent
            approvalChanged -> zecApprovalChanged
            unsignedExpired -> "Expired"
            chainState?.text("state") == "expired" -> "Expired"
            pastWindow -> "Approval window ended"
            accepted -> "Submitted · awaiting confirmation"
            requested -> "Submission unverified · checking the chain"
            cancelled -> "Cancelled"
            failed -> "Failed"
            peerSent -> "Signer reports submission · awaiting chain confirmation"
            windowClosed -> zecWindowClosed
            open && problem != null -> problem
            open && released(localApproval) -> zecApprovalReleased
            ready && !device.canWritePaymentRoot -> "Approved · waiting for device 1 to send"
            finishStep is ZecFinishStep.Send -> zecProofReady
            finishStep == ZecFinishStep.BuildProof -> zecReadyToProve
            ready -> zecAwaitingSender
            signatureProgress != null -> "Signing"
            commits.has("$index") -> zecAwaitingOtherApprovals
            else -> "Needs your approval"
        }
        return PaymentState(review, status,
            awaitingExpiryCheck || status in activeStatuses || (open && (approvalChanged || review.swap != null || review.replacementId != null)) ||
                (approvalChanged && !pastWindow && !mined && (requested || peerSent)),
            canStartApproval && problem == null,
            finishStep,
            device.canWritePaymentRoot && unclosed &&
                (selected.isEmpty() || received != null && selected.any { !received.has("$it") }) &&
                records.part(id, PaymentPart.Signed) == null &&
                records.part(id, PaymentPart.Final) == null,
            createdAt = proposal.whole("createdAt")?.takeIf { it in 1..nowMillis() + 86_400_000 },
            walletNote = proposal.walletNote(review), replacementAddress = replacementAddress,
            canCompareReplacementAddress = canStartApproval && replacementAddress == ReplacementAddressStatus.NeedsComparison,
            canCheckSubmission = canCheckSubmission,
            canResend = requested && !mined && !spent && !approvalChanged && !windowClosed && !pastWindow && !cancelled && !failed &&
                canRetrySubmission(review, records, checkNotNull(submitted)),
            knownSubmission = mined || peerSent || accepted,
            renewalMode = renewalMode,
            canReadRawReceipt = confirmed || accepted && !approvalChanged && !spent && submitted?.text("fingerprint") != null &&
                final != null,
            approvalProgress = when (status) {
                "Needs your approval" -> ZecApprovalProgress(commits.length(), rule.approvals)
                zecAwaitingOtherApprovals -> ZecApprovalProgress(commits.length(), rule.approvals,
                    waitingApprovalDevice(review, records, commits, localApproval))
                else -> null
            }, signatureProgress = signatureProgress,
            releasableHold = if ((cancelled || failed) && !requested && !peerSent && !mined && !spent &&
                chain.isCurrent() && matchesApproval) {
                approvalHold(id, checkNotNull(localApproval), proposal, review)
            } else null,
            recoveryEvidence = if (spent || (pastWindow || windowClosed && maybeSent) && !confirmed || approvalChanged) {
                val anchor = if (approvalChanged) chain.tip else review.expiry
                runCatching { chain.outgoingSince((anchor - zecRecoveryBlocks).coerceAtLeast(0)) }.getOrNull()
            } else null,
            deadline = deadline)
    }

    private fun signatureProgress(id: String, proposal: JSONObject, remote: JSONObject?, selected: List<Int>,
        commits: JSONObject, received: JSONObject?, records: WalletRecords, wallet: JSONObject,
    ): ZecSignatureProgress {
        if (remote == null) {
            if (records.hasSigningPackage(id)) return ZecSignatureProgress.Unverified
            val proposer = proposal.whole("by")?.toInt()?.let { signingDevice(it, records) }
            return ZecSignatureProgress.Preparing(proposer)
        }
        if (selected.isEmpty() || received == null || selected.any { !commits.has("$it") }) return ZecSignatureProgress.Unverified
        val expected = runCatching { signingPackage(proposal, wallet, forSigners(commits, selected)) }.getOrNull()
        if (expected == null || !packageMatches(proposal, remote, expected)) return ZecSignatureProgress.Unverified
        val missing = selected.filterNot { received.has("$it") }
        if (missing.any { records.hasDocument("sessions/$id/shares/$it") }) return ZecSignatureProgress.Unverified
        return ZecSignatureProgress.Collecting(selected.size - missing.size, selected.size,
            missing.map { signingDevice(it, records) })
    }

    private fun signingDevice(seat: Int, records: WalletRecords): ZecApprovalDevice {
        val checked = local.text("confirmed")?.let { number -> runCatching { records.verifiedSeat(seat, number) }.getOrNull() }
        return ZecApprovalDevice(seat, checked?.text("name")?.take(64)?.trim()?.takeIf(String::isNotEmpty))
    }

    private fun waitingApprovalDevice(review: PaymentReview, records: WalletRecords, commits: JSONObject,
        localApproval: JSONObject?,
    ): ZecApprovalDevice? {
        if (rule.approvals != rule.devices || rule.approvals - commits.length() != 1 || !chain.isCurrent() ||
            !approvalMatches(review, localApproval)) return null
        val missing = rule.seats.singleOrNull { !commits.has("$it") && it != index } ?: return null
        if (records.hasDocument("sessions/${review.id}/commits/$missing")) return null
        val safetyNumber = local.text("confirmed") ?: return null
        val checked = rule.seats.associateWith { seat -> runCatching { records.verifiedSeat(seat, safetyNumber) }.getOrNull() }
        if (checked.values.any { it == null }) return null
        val name = checked[missing]?.text("name")?.take(64)?.trim()?.takeIf(String::isNotEmpty)
        return ZecApprovalDevice(missing, name)
    }

    private fun canRetrySubmission(review: PaymentReview, records: WalletRecords, submitted: JSONObject): Boolean =
        device.canResendDirectPayment && review.swap == null && review.replacementId == null &&
            records.root?.let { runCatching { it.replacementId() == null }.getOrDefault(false) } == true &&
            submitted.text("fingerprint") != null &&
            records.part(review.id, PaymentPart.Final) != null &&
            (submitted.opt("accepted") != true ||
                submitted.whole("attemptedAt")?.let { nowMillis() - it >= paymentResendDelay } == true)

    private fun canRenewDestination(review: PaymentReview, address: ReplacementAddressStatus?, records: WalletRecords): Boolean {
        val root = records.root ?: return false
        return runCatching { root.replacementId() == review.replacementId }.getOrDefault(false) &&
            (review.replacementId == null || address == ReplacementAddressStatus.VerifiedLocally)
    }

    fun prepareReplacement(records: WalletRecords, wallet: JSONObject, renewal: ZecRenewal? = null): PaymentDraft {
        val id = records.root?.replacementId() ?: throw WalletFlowError("No replacement wallet is linked.")
        val target = replacement(id)
        val address = target?.checkedAddress ?: throw WalletFlowError("Open and verify the replacement wallet before moving ZEC.")
        val amount = chain.maximumSend()
        require(amount > 0) { "No confirmed ZEC is available to move." }
        return buildDraft(listOf(PaymentRecipient(address, amount)), records, wallet,
            note = "Move to ${target.name ?: "replacement wallet"}", replacementId = id, renewal = renewal)
    }

    private fun replacementAddressStatus(review: PaymentReview, records: WalletRecords): ReplacementAddressStatus? {
        val id = review.replacementId ?: return null
        if (runCatching { records.root?.replacementId() }.getOrNull() != id) return ReplacementAddressStatus.LinkChanged
        val recipient = RustEngine.call("payeeAddress", review.recipients.single().to)
        val verified = replacement(id)?.checkedAddress
        if (verified != null) return if (recipient == verified) ReplacementAddressStatus.VerifiedLocally
            else ReplacementAddressStatus.Mismatch
        val compared = local.optJSONObject(replacementAddressChecksField)?.optJSONObject(review.id)
        return if (compared?.text("walletId") == id && compared.text("sighash") == review.sighash &&
            compared.text("txid") == review.txid && compared.text("address") == recipient) {
            ReplacementAddressStatus.Matched
        } else ReplacementAddressStatus.NeedsComparison
    }

    fun compareReplacementAddress(expected: PaymentReview, address: String, records: WalletRecords, wallet: JSONObject) {
        require(requireCurrent(expected, records, wallet).canCompareReplacementAddress) {
            "The replacement address can no longer be checked for this payment. Review it again."
        }
        val input = address.trim()
        val formatError = "Enter the replacement wallet’s shielded Zcash address on ${rule.network.label}."
        require(input.length in 1..512 && input.startsWith(rule.network.addressPrefix)) { formatError }
        val normalized = try { RustEngine.call("payeeAddress", input) }
            catch (_: EngineError) { throw WalletFlowError(formatError) }
        val recipient = RustEngine.call("payeeAddress", expected.recipients.single().to)
        require(normalized == recipient) { "The address you entered does not match this payment’s destination." }
        val checks = local.optJSONObject(replacementAddressChecksField)?.copyDoc() ?: JSONObject()
        checks.put(expected.id, doc("walletId" to checkNotNull(expected.replacementId), "sighash" to expected.sighash,
            "txid" to expected.txid, "address" to recipient))
        device.saveLocal(replacementAddressChecksField to checks)
    }

    private fun approvalMatches(review: PaymentReview, approval: JSONObject?): Boolean =
        approval != null && approval.text("sighash") == review.sighash &&
            approval.text("replacementId") == review.replacementId && approval.text("recipientNames") == review.nameBinding()

    private fun released(approval: JSONObject?) = approval?.opt("holdReleased") == true

    private fun signingApprovalMatches(review: PaymentReview, approval: JSONObject?): Boolean =
        !released(approval) && approvalMatches(review, approval)

    private fun PaymentReview.nameBinding(): String? = recipients.takeIf { list -> list.any { it.name != null } }
        ?.let { list -> JSONArray(list.map { listOf(it.name ?: JSONObject.NULL, it.to) }).toString() }

    private fun currentNameRegistry(): ZcashNameRegistry {
        require(rule.network == WalletNetwork.Testnet && names != null) {
            "Zcash names are available in connected Testnet wallets."
        }
        require(chain.isCurrent()) { "Wait for the wallet to sync before checking Zcash names." }
        return names.read(chain.tip)
    }

    fun previewNames(aliases: Set<String>, address: String, tip: Long, retry: Boolean): Map<String, ZcashNamePreview> {
        val registry = try {
            val service = names ?: throw WalletFlowError("Zcash names are available in connected Testnet wallets.")
            service.read(tip, allowCachedPreview = !retry)
        } catch (error: WalletFlowError) {
            return aliases.associateWith { ZcashNamePreview.Unavailable(error.message.orEmpty()) }
        }
        return aliases.associateWith { alias ->
            try {
                val record = registry.resolve(alias)
                if (checkedPayeeAddress(record.address) != record.address || record.address == address) {
                    throw WalletFlowError("$alias.zec does not give a payable recipient address.")
                }
                ZcashNamePreview.Resolved(record.address, record.notice(tip))
            } catch (error: WalletFlowError) {
                ZcashNamePreview.Unavailable(error.message.orEmpty())
            }
        }
    }

    private fun checkRecipientNames(review: PaymentReview) {
        val named = review.recipients.filter { it.name != null }
        if (named.isEmpty()) return
        val registry = currentNameRegistry()
        named.forEach { recipient ->
            val name = checkNotNull(recipient.name)
            require(registry.resolve(name).address == recipient.to) {
                "${name}.zec now gives a different address. Review a new payment before proceeding."
            }
        }
    }

    fun prepare(recipients: List<PaymentRecipient>, records: WalletRecords, wallet: JSONObject,
        walletNote: String = "", priority: Boolean = false, renewal: ZecRenewal? = null,
    ): PaymentDraft {
        val note = walletNote.trim().takeIf { it.isNotEmpty() }
        require(note == null || note.length <= walletNoteLimit) { "Use $walletNoteLimit characters or fewer for the wallet note." }
        val registry = if (recipients.any { it.name != null }) currentNameRegistry() else null
        val notices = mutableMapOf<String, String>()
        recipients.forEach { recipient ->
            val name = recipient.name ?: return@forEach
            val record = checkNotNull(registry).resolve(name)
            require(recipient.to == record.address) {
                "${name}.zec now gives a different address. Check the recipient before continuing."
            }
            record.notice(chain.tip)?.let { notices[name] = it }
        }
        val draft = buildDraft(recipients, records, wallet, note, priority = priority, renewal = renewal)
        require(draft.review.swap == null) { "This wallet note looks like a swap instruction. Enter a different note." }
        return draft.copy(fromSend = true, recipientNameNotices = notices, sendReviewedAt = reviewClock())
    }

    private fun renewalSource(renewal: ZecRenewal, records: WalletRecords, wallet: JSONObject): String? {
        require(requireCurrent(renewal.previous, records, wallet).renewalMode == renewal.mode) {
            "The original payment’s status changed. Review it in Activity before proposing it again."
        }
        return if (renewal.mode == ZecRenewalMode.SameInputs) {
            checkNotNull(records.part(renewal.previous.id, PaymentPart.Proposal)).getString("pczt")
        } else null
    }

    suspend fun prepareMakePublic(amount: Long, shownAddress: String, records: WalletRecords,
        wallet: JSONObject): PaymentDraft {
        val address = verifiedPublicAddress(records)
        require(address == shownAddress && amount > 0) { "Review this wallet’s public ZEC address again." }
        val recipient = PaymentRecipient(address, amount)
        val move = ZecPublicMove(device.group, recipient)
        val draft = buildDraft(listOf(recipient), records, wallet, note = "Make public ZEC")
        move.check(device.group, address, draft.review)
        return draft.copy(publicMove = move)
    }

    fun prepareBusiness(payout: BusinessZecDraft, records: WalletRecords, wallet: JSONObject): PaymentDraft {
        require(payout.batch.wallet == device.group && walletIdPattern.matches(payout.proposalId))
        val recipient = payout.recipient()
        require(recipient.to.startsWith(rule.network.addressPrefix)) { "Use a shielded address on this wallet’s Zcash network." }
        return buildDraft(listOf(recipient), records, wallet, payout.note, payout.proposalId)
    }

    fun existingBusiness(payout: BusinessZecDraft, records: WalletRecords, wallet: JSONObject): PaymentState? {
        require(payout.batch.wallet == device.group && walletIdPattern.matches(payout.proposalId))
        val id = payout.proposalId
        if (!records.hasDocument("sessions/$id")) return null
        val saved = state(id, records, wallet)
        require(saved != null && saved.review.recipients == listOf(payout.recipient()) && saved.review.swap == null &&
            records.part(id, PaymentPart.Proposal)?.text("note") == payout.note) {
            "The existing payout proposal must be checked before continuing."
        }
        return saved
    }

    fun prepareTrackedRequest(request: TrackedZcashRequest, records: WalletRecords, wallet: JSONObject): PaymentDraft {
        checkTrackedDestination(request, wallet)
        val draft = buildDraft(listOf(request.recipient), records, wallet, request.proposalNote, request.proposalId(device.group))
        // The spend uses the canonical Orchard receiver. Retain the request's original address
        // spelling in the signed record so the browser can reopen it by its exact request terms.
        val fields = JSONObject(draft.proposal)
        fields.getJSONArray("payees").getJSONObject(0).put("to", request.address)
        val review = inspect(draft.review.id, fields, wallet)
        require(review.recipients == listOf(request.recipient) && review.swap == null)
        return draft.copy(review = review, proposal = fields.toString(), trackedRequest = request)
    }

    fun existingTrackedRequest(request: TrackedZcashRequest, records: WalletRecords, wallet: JSONObject): PaymentState? {
        checkTrackedDestination(request, wallet)
        val id = request.proposalId(device.group)
        if (!records.hasDocument("sessions/$id")) return null
        val saved = state(id, records, wallet)
        require(saved != null && saved.review.recipients == listOf(request.recipient) && saved.review.swap == null) {
            "The existing request proposal could not be verified."
        }
        return saved
    }

    suspend fun publishTrackedRequest(draft: PaymentDraft, wallet: JSONObject): String {
        val request = checkNotNull(draft.trackedRequest)
        checkTrackedDestination(request, wallet)
        val id = request.proposalId(device.group)
        require(draft.review.id == id && draft.review.recipients == listOf(request.recipient) &&
            draft.review.swap == null && draft.publicMove == null) { "Review the original payment request again." }
        if (existingTrackedRequest(request, device.records(), wallet) != null) return id
        val path = "sessions/$id"
        val holder = randomBytes(16).hex()
        require(device.relay.acquire(path, ttlMillis = 30_000, holder = holder)) {
            "Another device is preparing this payment. Reopen the request to check its proposal."
        }
        try {
            val latest = device.records()
            if (existingTrackedRequest(request, latest, wallet) == null) publishDraft(draft, latest, wallet)
            return id
        } finally {
            try {
                device.relay.acquire(path, ttlMillis = 1, holder = holder)
            } catch (error: CancellationException) {
                if (error !is kotlinx.coroutines.TimeoutCancellationException) throw error
            } catch (_: Exception) {
                // The lease expires if the connection closed after the write.
            }
        }
    }

    private fun checkTrackedDestination(request: TrackedZcashRequest, wallet: JSONObject) {
        require(request.network == rule.network) { "Open a wallet on ${request.network.label}." }
        val destination = request.requireShieldedAddress()
        val own = canonicalRequestAddress(wallet.getString("address"))
        require(own != null && own != destination) { "A wallet cannot pay itself." }
    }

    suspend fun prepareSwap(quote: LiveSwapQuote, records: WalletRecords, wallet: JSONObject): PaymentDraft {
        require(quote.request.route == LiveSwapRoute.ZecToSol) { "Choose a swap funded with ZEC." }
        val amount = quote.request.estimate.amount.toLongOrNull()?.takeIf { it > 0 }
            ?: throw WalletFlowError("The swap’s ZEC deposit amount is unavailable.")
        val marker = ZecSwapMarker.Tagged(quote.cutoff, quote.request.routing)
        val payment = buildDraft(listOf(PaymentRecipient(quote.deposit, amount)), records, wallet, marker.note())
        val terms = checkSwap(payment.review)
        require(terms.matches(quote)) { "The provider’s quote changed. Review the swap again." }
        return payment.copy(swapTerms = terms)
    }

    private fun buildDraft(
        recipients: List<PaymentRecipient>, records: WalletRecords, wallet: JSONObject, note: String?,
        id: String = randomBytes(10).hex(), replacementId: String? = null,
        priority: Boolean = false, renewal: ZecRenewal? = null,
    ): PaymentDraft {
        checkCanRequest(records, wallet, replacementId)
        require(recipients.size in 1..8) { "A payment can have up to eight recipients." }
        require(renewal == null || renewal.previous.replacementId == replacementId) {
            "The linked replacement wallet changed. Review the move again."
        }
        val payees = JSONArray(recipients.map { recipientForChain(it, wallet.getString("address")) })
        val after = renewal?.let { renewalSource(it, records, wallet) }
        val built = chain.spend(payees, priority, after)
        val fields = doc("createdAt" to nowMillis(),
            "payees" to payees, "note" to note, "pool" to built.getString("pool"),
            "amount" to built.getLong("amount"), "change" to built.getLong("change"),
            "fee" to built.getLong("fee"), "noteValue" to built.getLong("note_value"),
            "pczt" to built.getString("pczt"), "move" to replacementId)
        val review = inspect(id, fields, wallet)
        return PaymentDraft(review, fields.toString(), walletNote = fields.walletNote(review), renewal = renewal,
            deadline = chain.deadline(rule.network, review.expiry))
    }

    private fun recipientForChain(recipient: PaymentRecipient, own: String): JSONObject {
        val normalized = try { RustEngine.call("payeeAddress", recipient.to) }
            catch (_: EngineError) { throw WalletFlowError("Enter a Zcash address for ${rule.network.label}.") }
        val shielded = normalized.startsWith(rule.network.addressPrefix)
        require(shielded || rule.network.isTransparentAddress(normalized)) { "Enter an address for ${rule.network.label}." }
        require(normalized != own) { "Enter the recipient's address." }
        require(shielded || recipient.memo.isEmpty()) { "Public Zcash addresses cannot receive a memo." }
        require(recipient.memo.encodeToByteArray().size <= 512) { "Use a shorter memo." }
        return doc("to" to normalized, "amount" to recipient.amount).apply {
            if (recipient.memo.isNotEmpty()) put("memo", recipient.memo)
            if (recipient.name != null) {
                require(rule.network == WalletNetwork.Testnet && shielded && normalized == recipient.to &&
                    recipient.name == zcashNameOf(recipient.name)) { "Check the recipient’s Testnet Zcash name." }
                put("name", recipient.name)
            }
        }
    }

    suspend fun request(draft: PaymentDraft, records: WalletRecords, wallet: JSONObject) {
        require(draft.trackedRequest == null) { "Open the saved request before publishing its proposal." }
        publishDraft(draft, records, wallet)
    }

    private suspend fun publishDraft(draft: PaymentDraft, records: WalletRecords, wallet: JSONObject) {
        draft.publicMove?.check(device.group, verifiedPublicAddress(records), draft.review)
        val known = records.part(draft.review.id, PaymentPart.Proposal)
        if (known != null) {
            require(inspect(draft.review.id, known, wallet) == draft.review && known.walletNote(draft.review) == draft.walletNote) {
                "This request changed. Review the existing payment."
            }
            return // An earlier attempt may have reached the relay before it disconnected.
        }
        requireRecentSendReview(draft)
        checkCanRequest(records, wallet, draft.review.replacementId)
        val fields = JSONObject(draft.proposal)
        val inspected = inspect(draft.review.id, fields, wallet)
        require(inspected == draft.review && inspected.expiry > chain.tip) {
            "The reviewed payment expired. Check it again to get a new payment."
        }
        require(fields.walletNote(inspected) == draft.walletNote) { "The wallet note changed. Check the payment again." }
        checkRecipientNames(inspected)
        if (inspected.replacementId != null) {
            require(replacementAddressStatus(inspected, records) == ReplacementAddressStatus.VerifiedLocally) {
                "Verify the replacement wallet and review this payment again."
            }
            require(chain.maximumSend() == inspected.amount) { "The available ZEC changed. Review the move again." }
        }
        if (inspected.swap != null) {
            require(checkSwap(inspected) == draft.swapTerms) { "The swap changed. Review it again." }
            checkCanRequest(device.records(), wallet)
        }
        val pczt = fields.getString("pczt")
        draft.renewal?.let {
            require(it.previous.replacementId == inspected.replacementId) {
                "The linked replacement wallet changed. Review the move again."
            }
            val latest = device.records()
            checkCanRequest(latest, wallet, inspected.replacementId)
            val source = renewalSource(it, latest, wallet)
            if (source != null) {
                require(chain.retainsSpendInputs(source, pczt)) {
                    "Review a new proposal using the original payment's funds."
                }
            }
        }
        require(chain.canRequest(pczt, inspected.sighash)) {
            "The wallet balance changed. Check this payment again."
        }
        require(canProgress(inspected)) { "This payment is too close to expiry. Check it again to get a new payment." }
        requireRecentSendReview(draft)
        if (draft.fromSend || inspected.replacementId != null) {
            val known = local.optJSONObject(localZecProposals)?.copyDoc() ?: JSONObject()
            device.saveLocal(localZecProposals to known.put(inspected.id, inspected.sighash))
        }
        device.writePart(draft.review.id, PaymentPart.Proposal, fields, "collecting")
    }

    private fun requireRecentSendReview(draft: PaymentDraft) {
        if (!draft.fromSend) return
        val at = draft.sendReviewedAt
        val now = reviewClock()
        if (at != null && now >= at && now - at < zecSendReviewLifetime) return
        val attempted = local.optJSONObject(localZecProposals)?.text(draft.review.id) == draft.review.sighash
        if (attempted) {
            throw WalletFlowError("The earlier request is unverified. Check Approvals and Activity before starting another payment.")
        }
        throw ZecSendReviewExpired()
    }

    private fun JSONObject.walletNote(review: PaymentReview): String? =
        if (review.swap == null) text("note")?.takeIf { it.isNotBlank() } else null

    private suspend fun verifiedPublicAddress(records: WalletRecords): String =
        PublicZec(device).advance(records).identity?.address
            ?: throw WalletFlowError("Wait for the devices to verify this wallet’s public ZEC address.")

    private fun checkCanRequest(records: WalletRecords, wallet: JSONObject, replacementId: String? = null) {
        require(device.canWritePaymentRoot) { "Device 1 requests payment approvals." }
        require(records.root?.replacementId() == replacementId) { "Open the replacement wallet review to move ZEC." }
        require(chain.isCurrent()) { "Wait for the wallet to sync before sending." }
        zecSendBlock(items(records, wallet), sendHolds(records, wallet))?.let { throw WalletFlowError(it.message) }
    }

    fun sendHolds(records: WalletRecords, wallet: JSONObject): List<ZecSendHold> {
        if (!chain.isCurrent()) return emptyList()
        val approvals = local.optJSONObject("approvals") ?: return emptyList()
        return approvals.keys().asSequence().mapNotNull { id ->
            val approval = approvals.optJSONObject(id) ?: return@mapNotNull null
            if (released(approval)) return@mapNotNull null
            val proposal = if (approval.has("sendHold")) null else records.part(id, PaymentPart.Proposal)
            val review = proposal?.let { runCatching { inspect(id, it, wallet) }.getOrNull() }
            approvalHold(id, approval, proposal, review)
        }.sortedBy(ZecSendHold::untilBlock).toList()
    }

    private fun approvalHold(id: String, approval: JSONObject, proposal: JSONObject?, review: PaymentReview?): ZecSendHold? {
        if (released(approval)) return null
        val record = approval.optJSONObject("sendHold") ?: legacyHold(approval, proposal, review) ?: return null
        return zecActiveHold(id, approval, record, chain)
    }

    private fun legacyHold(approval: JSONObject, proposal: JSONObject?, review: PaymentReview?): JSONObject? {
        if (review == null || !approvalMatches(review, approval)) return null
        return proposal?.text("pczt")?.let { zecHoldRecord(review, it) }
    }

    fun releaseSendHold(expected: PaymentReview, shown: ZecSendHold, records: WalletRecords, wallet: JSONObject) {
        require(requireCurrent(expected, records, wallet).releasableHold == shown) {
            "The payment or Send hold changed. Review it again."
        }
        val approvals = checkNotNull(local.optJSONObject("approvals")).copyDoc()
        clearApprovalParts(approvals.getJSONObject(expected.id))
        device.saveLocal("approvals" to approvals)
    }

    private fun clearApprovalParts(approval: JSONObject) {
        approval.remove("nonces")
        approval.remove("share")
        approval.remove("package")
        approval.remove("sendHold")
        approval.put("holdReleased", true)
    }

    suspend fun approve(expected: PaymentReview, records: WalletRecords, wallet: JSONObject, swapTerms: ZecSwapTerms? = null) {
        val before = requireCurrent(expected, records, wallet)
        val verified = if (before.review.swap != null) authorizeSwapApproval(before, swapTerms) else null
        val named = before.review.recipients.any { it.name != null }
        checkRecipientNames(before.review)
        val latest = if (verified != null || named) device.records() else records
        val current = requireCurrent(expected, latest, wallet)
        val approvals = local.optJSONObject("approvals")?.copyDoc() ?: JSONObject()
        approvals.optJSONObject(expected.id)?.let {
            require(signingApprovalMatches(expected, it) && it.text("swapTerms") == verified) {
                "This payment changed after you approved it."
            }
            return // Retry publishes the original stored commitment.
        }
        require(current.canApprove) { "This payment is no longer open for approval." }
        val proposal = checkNotNull(latest.part(expected.id, PaymentPart.Proposal))
        val height = lightWallet.height()
        val fresh = RustEngine.document("signCommitAtHeight", proposal.getString("pczt"),
            wallet.getString("orchard_fvk"), local.get("keyPackage").toString(), height, rule.network.wire)
        fresh.put("sighash", expected.sighash)
        fresh.put("sendHold", zecHoldRecord(expected, proposal.getString("pczt"), height))
        expected.replacementId?.let { fresh.put("replacementId", it) }
        expected.nameBinding()?.let { fresh.put("recipientNames", it) }
        if (verified != null) fresh.put("swapTerms", verified)
        approvals.put(expected.id, fresh)
        device.saveLocal("approvals" to approvals)
    }

    fun rememberSigning(records: WalletRecords) {
        val seen = local.optJSONObject(localZecSigningSeen)
        val added = records.paymentIds().filter { id -> seen?.optBoolean(id) != true && records.hasPaymentSigningEvidence(id) }
        if (added.isEmpty()) return
        val updated = seen?.copyDoc() ?: JSONObject()
        added.forEach { updated.put(it, true) }
        device.saveLocal(localZecSigningSeen to updated)
    }

    suspend fun advance(records: WalletRecords, wallet: JSONObject) {
        rememberSigning(records)
        val payments = items(records, wallet)
        if (chain.isCurrent()) reconcileSendHolds(records, payments)
        for (item in payments) {
            if (item.status !in signingStatuses) continue
            advancePayment(item, records, wallet)
        }
    }

    private fun reconcileSendHolds(records: WalletRecords, payments: List<PaymentState>) {
        val approvals = local.optJSONObject("approvals") ?: return
        val updated = approvals.copyDoc()
        val byId = payments.associateBy { it.review.id }
        for (id in updated.keys()) {
            val approval = updated.optJSONObject(id) ?: continue
            if (released(approval)) continue
            val item = byId[id]
            val hold = approval.optJSONObject("sendHold") ?:
                legacyHold(approval, records.part(id, PaymentPart.Proposal), item?.review)?.also {
                    approval.put("sendHold", it)
                }
            if (hold?.whole("untilBlock")?.let { chain.tip >= it } == true) hold.remove("pczt")
            if (item?.status == "Cancelled" && item.releasableHold != null && rule.approvals == rule.devices &&
                canBurnUnusedApproval(id, records, approval)) clearApprovalParts(approval)
        }
        if (updated.toString() != approvals.toString()) device.saveLocal("approvals" to updated)
    }

    private fun canBurnUnusedApproval(id: String, records: WalletRecords, approval: JSONObject): Boolean {
        if (!approval.has("nonces") || approval.has("share") || records.hasDocument("sessions/$id/shares/$index") ||
            records.part(id, PaymentPart.Signed) != null || records.part(id, PaymentPart.Final) != null) return false
        val commit = records.read("sessions/$id/commits/$index", index)?.optJSONArray("commitments") ?: return false
        return approval.optJSONArray("commitments")?.toString() == commit.toString()
    }

    private suspend fun advancePayment(state: PaymentState, records: WalletRecords, wallet: JSONObject) {
        val id = state.review.id
        val proposal = checkNotNull(records.part(id, PaymentPart.Proposal))
        if (state.review.swap != null && (state.status !in signingStatuses || swapProblem(state.review) != null)) return
        val commitments = commits(id, records)
        val approved = local.optJSONObject("approvals")?.optJSONObject(id)
        if (released(approved)) return
        if (!commitments.has("$index") && approved != null && approvalMatches(state.review, approved)) {
            if (!mayPublishSwap(state.review, approved, wallet) || !canProgress(state.review)) return
            device.writeSigned("sessions/$id/commits/$index",
                doc("commitments" to approved.get("commitments"), "at" to nowMillis()))
            return
        }
        if (commitments.length() < rule.approvals) return
        val remote = records.part(id, PaymentPart.Package)
        if (remote == null) {
            if (proposal.whole("by") == index.toLong()) {
                if (!mayPublishSwap(state.review, approved, wallet) || !canProgress(state.review)) return
                val selected = rule.seats.filter { commitments.has("$it") }.take(rule.approvals)
                val packageText = signingPackage(proposal, wallet, forSigners(commitments, selected))
                device.writePart(id, PaymentPart.Package,
                    doc("package" to packageText, "signers" to JSONArray(selected)), "signing")
            }
            return
        }
        val selected = selectedSigners(remote)
        if (selected.isEmpty() || !selected.all { commitments.has("$it") }) return
        val packageText = signingPackage(proposal, wallet, forSigners(commitments, selected))
        if (!packageMatches(proposal, remote, packageText)) {
            throw WalletFlowError("The signing package does not match the approvals.")
        }
        val shares = shares(id, records)
        if (index in selected && !shares.has("$index") && approved != null && approvalMatches(state.review, approved)) {
            if (!mayPublishSwap(state.review, approved, wallet) || !canProgress(state.review)) return
            publishShare(state.review, proposal, wallet, packageText, approved)
            return
        }
        if (device.canWritePaymentRoot && selected.all { shares.has("$it") } &&
            records.part(id, PaymentPart.Signed) == null && index in selected) {
            if (!mayPublishSwap(state.review, approved, wallet) || !canProgress(state.review)) return
            publishAggregate(id, proposal, packageText, forSigners(shares, selected))
        }
    }

    private fun selectedSigners(part: JSONObject?): List<Int> {
        val entries = part?.optJSONArray("signers") ?: return emptyList()
        if (entries.length() != rule.approvals) return emptyList()
        val values = (0 until entries.length()).map {
            val value = entries.opt(it) as? Int ?: return emptyList()
            if (value !in rule.seats) return emptyList()
            value
        }
        return values.takeIf { it == it.distinct().sorted() }.orEmpty()
    }

    private fun forSigners(values: JSONObject, selected: List<Int>): JSONObject = JSONObject().apply {
        selected.forEach { put("$it", values.get("$it")) }
    }

    private suspend fun publishShare(
        review: PaymentReview, proposal: JSONObject, wallet: JSONObject, packageText: String, approved: JSONObject,
    ) {
        val approvals = checkNotNull(local.optJSONObject("approvals")).copyDoc()
        val existing = approved.text("share")
        val share = if (existing != null) {
            require(approved.text("package") == packageText) { "The signing package changed after you signed." }
            existing
        } else {
            val result = RustEngine.call("signShare", proposal.getString("pczt"),
                wallet.getString("orchard_fvk"), packageText, approved.toString(),
                local.get("keyPackage").toString(), index)
            // Persist the exact outbound signature and remove the one-time nonce before publication.
            val burned = approved.copyDoc().apply {
                remove("nonces")
                put("share", result)
                put("package", packageText)
            }
            approvals.put(review.id, burned)
            device.saveLocal("approvals" to approvals)
            result
        }
        device.writeSigned("sessions/${review.id}/shares/$index", doc("shares" to share, "at" to nowMillis()))
    }

    private suspend fun publishAggregate(id: String, proposal: JSONObject, packageText: String, shares: JSONObject) {
        val out = aggregate(proposal, packageText, shares)
        device.writePart(id, PaymentPart.Signed, doc("signed" to out.get("signed_pczt"),
            "signatures" to out.get("signatures")), "signed")
    }

    suspend fun cancel(expected: PaymentReview, records: WalletRecords, wallet: JSONObject) {
        require(requireCurrent(expected, records, wallet).canCancel) {
            "This payment is too far along to cancel."
        }
        device.writePart(expected.id, PaymentPart.Cancel,
            doc("status" to "cancelled", "error" to "A signer cancelled this payment."), "cancelled")
    }

    suspend fun buildProof(expected: PaymentReview, wallet: JSONObject, swapTerms: ZecSwapTerms? = null) {
        val before = device.records()
        val current = requireCurrent(expected, before, wallet)
        if (current.canSubmit) return
        require(current.canBuildProof) { "This payment is not ready to build a proof." }
        require(canProgress(expected)) { "This payment is too close to expiry to build a proof." }
        val id = expected.id
        val seal = local.optJSONObject("approvals")?.optJSONObject(id)?.text("swapTerms")
        if (expected.swap != null) checkSwapSubmission(expected, swapTerms, seal)
        val proposal = checkNotNull(before.part(id, PaymentPart.Proposal))
        val remote = before.part(id, PaymentPart.Package)
        val selected = selectedSigners(remote)
        val packageText = signingPackage(proposal, wallet, forSigners(commits(id, before), selected))
        require(remote != null && packageMatches(proposal, remote, packageText))
        val aggregate = aggregate(proposal, packageText, forSigners(shares(id, before), selected))
        if (before.part(id, PaymentPart.Signed) == null) {
            device.writePart(id, PaymentPart.Signed, doc("signed" to aggregate.get("signed_pczt"),
                "signatures" to aggregate.get("signatures")), "signed")
        }
        val finalized = RustEngine.document("finalize", aggregate.getString("signed_pczt"))
        require(checkedFinalBytes(expected.txid, finalized) != null) {
            "The final transaction does not match the payment you reviewed."
        }
        require(canProgress(expected)) { "The submission window ended while the proof was building." }
        val updated = requireCurrent(expected, device.records(), wallet)
        require(updated.finishStep != null) {
            "The payment expired or changed while proving."
        }
        if (updated.canBuildProof) device.writePart(id, PaymentPart.Final, doc("final" to finalized), "complete")
    }

    suspend fun submit(expected: PaymentReview, proof: ZecFinishStep.Send, wallet: JSONObject,
        swapTerms: ZecSwapTerms? = null,
    ) {
        val id = expected.id
        val records = device.records()
        require(requireCurrent(expected, records, wallet).finishStep == proof) {
            "The proof or payment changed. Review it again before sending."
        }
        if (expected.swap != null) {
            val seal = local.optJSONObject("approvals")?.optJSONObject(id)?.text("swapTerms")
            checkSwapSubmission(expected, swapTerms, seal)
        }
        val final = records.part(id, PaymentPart.Final)?.optJSONObject("final")
        val bytes = verifiedFinalBytes(expected.txid, final, proof.fingerprint)
        require(canProgress(expected)) { "The transaction’s submission window ended." }
        require(canProgress(expected)) { "The transaction’s submission window ended." }
        val submission = doc("txid" to expected.txid, "accepted" to false,
            "fingerprint" to proof.fingerprint, "attemptedAt" to nowMillis())
        saveSubmission(id, submission)
        if (!device.claimPaymentSubmission(expected.txid)) {
            throw WalletFlowError("Another signer claimed submission. Check this payment for confirmation.")
        }
        if (expected.swap != null) swapProblem(expected)?.let { throw WalletFlowError(it) }
        replacementAddressStatus(expected, device.records())?.problem?.let { throw WalletFlowError(it) }
        require(canProgress(expected)) { "The transaction’s submission window ended." }
        lightWallet.submit(bytes, expected.txid)
        saveSubmission(id, submission.put("accepted", true))
        device.writePart(id, PaymentPart.Sent, doc("broadcastTxid" to expected.txid,
            "broadcastAt" to nowMillis()), "broadcast")
    }

    suspend fun resend(expected: PaymentReview, wallet: JSONObject) {
        chain.sync(wallet)
        require(chain.isCurrent()) { "Wait for the wallet to finish checking the chain." }
        val records = device.records()
        val state = requireCurrent(expected, records, wallet)
        if (state.status == "Confirmed on chain") return
        require(state.canResend) { "This payment cannot be resent. Check its current status." }
        val final = records.part(expected.id, PaymentPart.Final)?.optJSONObject("final")
        val saved = checkNotNull(local.optJSONObject("submissions")?.optJSONObject(expected.id)).copyDoc()
        val bytes = verifiedFinalBytes(expected.txid, final, saved.text("fingerprint"))
        require(canProgress(expected)) { "This transaction’s submission window ended." }
        val latest = device.records()
        require(requireCurrent(expected, latest, wallet).canResend &&
            latest.part(expected.id, PaymentPart.Final)?.optJSONObject("final")?.text("tx_hex") == bytes) {
            "The payment changed while checking the chain. Review its current status."
        }
        saveSubmission(expected.id, saved.put("attemptedAt", nowMillis()))
        lightWallet.submit(bytes, expected.txid)
        saveSubmission(expected.id, saved.put("accepted", true))
        if (latest.part(expected.id, PaymentPart.Sent)?.text("broadcastTxid") != expected.txid) {
            device.writePart(expected.id, PaymentPart.Sent, doc("broadcastTxid" to expected.txid,
                "broadcastAt" to nowMillis()), "broadcast")
        }
    }

    fun rawReceiptReader(expected: PaymentReview, records: WalletRecords, wallet: JSONObject): () -> RawZecReceipt {
        val payment = requireCurrent(expected, records, wallet)
        require(payment.canReadRawReceipt) { "Check the payment’s submission before opening its raw transaction." }
        val submitted = local.optJSONObject("submissions")?.optJSONObject(expected.id)
            ?.takeIf { it.text("txid") == expected.txid }
        val fingerprint = submitted?.text("fingerprint")
        val final = records.part(expected.id, PaymentPart.Final)?.optJSONObject("final")
        val useLocal = fingerprint != null && final != null && submitted.opt("accepted") == true
        return {
            val hex = if (useLocal) verifiedFinalBytes(expected.txid, final, fingerprint)
            else lightWallet.confirmedTransactionHex(expected.txid)
            require(hex.length in 2..maxZecReceiptBytes * 2) { "This transaction is too large to show in the receipt." }
            if (!useLocal && fingerprint != null) {
                require(transactionFingerprint(hex) == fingerprint) {
                    "The chain service returned different bytes from the original submission."
                }
            }
            RawZecReceipt(hex, fromChain = !useLocal)
        }
    }

    private fun verifiedFinalBytes(txId: String, final: JSONObject?, fingerprint: String?): String {
        val bytes = checkedFinalBytes(txId, final)
        require(bytes != null && fingerprint != null && transactionFingerprint(bytes) == fingerprint) {
            "The finished transaction does not match the original submission."
        }
        return bytes
    }

    private fun canProgress(review: PaymentReview): Boolean =
        !zecPaymentWindow(rule.network, review.expiry, lightWallet.height()).closed

    // The consensus decoder binds the serialized effects to the locally approved payment.
    // On-chain validation also checks the proof and spend authorization.
    private fun checkedFinalBytes(txid: String, final: JSONObject?): String? {
        val bytes = final?.text("tx_hex") ?: return null
        if (final.text("txid") != txid || bytes.length !in 2..4_000_000 || bytes.length % 2 != 0) return null
        return bytes.takeIf { runCatching { RustEngine.call("nativeTransactionId", it) }.getOrNull() == txid }
    }

    private fun saveSubmission(id: String, submission: JSONObject) {
        val submissions = local.optJSONObject("submissions")?.copyDoc() ?: JSONObject()
        device.saveLocal("submissions" to submissions.put(id, submission))
    }

    private fun transactionFingerprint(bytes: String): String =
        MessageDigest.getInstance("SHA-256").digest(bytes.hexBytes()).hex()

    private fun requireCurrent(expected: PaymentReview, records: WalletRecords, wallet: JSONObject): PaymentState {
        val current = state(expected.id, records, wallet)
        require(current != null && current.review == expected) { "The payment changed. Review it again." }
        return current
    }

    private fun inspect(id: String, proposal: JSONObject, wallet: JSONObject): PaymentReview {
        val replacement = if (proposal.isNull("move")) null else
            requireNotNull(proposal.text("move")?.takeIf { it != device.group && walletIdPattern.matches(it) })
        val details = RustEngine.document("inspectOnNetwork", proposal.getString("pczt"),
            wallet.getString("orchard_fvk"), rule.network.wire)
        val payees = proposal.getJSONArray("payees").documents()
        require(payees.size in 1..8)
        val fee = requireNotNull(details.whole("fee"))
        val outputs = details.getJSONArray("lines").documents().filter {
            it.text("kind") == "output" && it.text("who") !in walletOutputs
        }.toMutableList()
        val recipients = payees.map { payee ->
            val to = payee.getString("to")
            val normalized = RustEngine.call("payeeAddress", to)
            val amount = requireNotNull(payee.whole("amount"))
            val memo = if (payee.isNull("memo")) "" else requireNotNull(payee.text("memo"))
            val name = if (!payee.has("name")) null else requireNotNull(payee.text("name")).also {
                require(rule.network == WalletNetwork.Testnet && it == zcashNameOf(it) &&
                    to.startsWith(rule.network.addressPrefix) && normalized == to)
            }
            val index = outputs.indexOfFirst { item ->
                item.text("who") == normalized && item.whole("value") == amount && outputMemo(item) == memo
            }
            require(index >= 0) { "A recipient does not match the decoded transaction." }
            outputs.removeAt(index)
            PaymentRecipient(to, amount, memo, name)
        }
        val amount = recipients.sumOf { it.amount }
        require(outputs.isEmpty() && proposal.whole("amount") == amount && proposal.whole("fee") == fee) {
            "The proposal does not match the decoded transaction."
        }
        val txid = details.getString("txid")
        require(txid.matches(Regex("[a-f0-9]{64}")))
        val swap = zecSwapMarker(proposal.text("note"), recipients)
        if (replacement != null) {
            val recipient = recipients.single()
            require(swap == null && recipient.to.startsWith(rule.network.addressPrefix) && recipient.memo.isEmpty() &&
                recipient.name == null) {
                "A wallet move must use one shielded recipient on this network."
            }
        }
        return PaymentReview(id, recipients, amount, fee,
            details.getString("sighash"), txid, requireNotNull(details.whole("expiry_height")),
            swap, replacement, standardFee = details.whole("standard_fee") ?: fee)
    }

    private fun outputMemo(output: JSONObject): String? = when (output.text("memo_status")) {
        "empty" -> ""
        "text" -> output.text("memo")
        else -> null
    }

    suspend fun checkSwap(review: PaymentReview): ZecSwapTerms {
        val funding = swapFunding ?: throw WalletFlowError("Swap provider checks are unavailable.")
        val terms = funding.check(review)
        val records = device.records()
        require(records.paymentIds().none { id ->
            id != review.id && records.part(id, PaymentPart.Proposal)?.optJSONArray("payees")?.documents()
                ?.any { it.text("to") == terms.deposit } == true
        }) { "This quote already has a deposit proposal. Open the existing payment." }
        return terms
    }

    private fun swapProblem(review: PaymentReview): String? =
        if (review.swap == null) null else if (swapFunding == null) "Swap provider checks are unavailable."
        else swapFunding.problem(review)

    private suspend fun authorizeSwapApproval(current: PaymentState, shown: ZecSwapTerms?): String {
        require(current.canApprove && shown != null) { "Check the swap quote before approving." }
        require(checkSwap(current.review) == shown) { "The swap quote changed. Review it again." }
        return shown.fingerprint()
    }

    private suspend fun checkSwapSubmission(review: PaymentReview, shown: ZecSwapTerms?, seal: String?) {
        require(shown != null && shown.fingerprint() == seal && checkSwap(review) == shown) {
            "The swap quote changed. Review the approved payment again."
        }
    }

    private suspend fun mayPublishSwap(review: PaymentReview, approved: JSONObject?, wallet: JSONObject): Boolean {
        if (review.swap == null) return true
        return try {
            val terms = checkSwap(review)
            val current = requireCurrent(review, device.records(), wallet)
            current.status in signingStatuses && (approved == null || approved.text("swapTerms") == terms.fingerprint())
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }

    private fun commits(id: String, records: WalletRecords) = JSONObject().apply {
        for (seat in rule.seats) {
            val record = records.read("sessions/$id/commits/$seat", seat) ?: continue
            put("$seat", record.getJSONArray("commitments"))
        }
    }

    private fun shares(id: String, records: WalletRecords) = JSONObject().apply {
        for (seat in rule.seats) {
            val record = records.read("sessions/$id/shares/$seat", seat) ?: continue
            put("$seat", JSONArray(record.getString("shares")))
        }
    }

    private fun signingPackage(proposal: JSONObject, wallet: JSONObject, commitments: JSONObject): String =
        RustEngine.call("signPackage", proposal.getString("pczt"), wallet.getString("orchard_fvk"),
            commitments.toString(), rule.approvals)

    private fun packageMatches(proposal: JSONObject, remote: JSONObject, expected: String): Boolean =
        remote.whole("packageBy") == proposal.whole("by") && remote.text("package") == expected

    private fun aggregate(proposal: JSONObject, packageText: String, shares: JSONObject): JSONObject =
        RustEngine.document("signAggregate", proposal.getString("pczt"), local.get("publicKeyPackage").toString(),
            packageText, shares.toString())

    companion object {
        private val walletOutputs = setOf("this wallet", "change (back to this wallet)")
        private val signingStatuses = setOf("Needs your approval", zecAwaitingOtherApprovals,
            "Signing", zecReadyToProve, zecProofReady, zecAwaitingSender, zecApprovalReleased)
        private val activeStatuses = signingStatuses + setOf("Approved · waiting for device 1 to send",
            "Submitted · awaiting confirmation",
            "Submission unverified · checking the chain", "Signer reports submission · awaiting chain confirmation")
    }
}
