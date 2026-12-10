package app.zigs.android

import org.json.JSONArray
import org.json.JSONObject

internal enum class PublicZecKind(val path: String, val title: String, val check: String, val sign: String, val finish: String) {
    Move("sweep", "Make ZEC private", "sweepCheck", "sweepSign", "sweepFinish"),
    Send("p2sh_send", "Public ZEC payment", "p2shSendCheck", "p2shSendSign", "p2shSendFinish"),
}

internal data class PublicZecReview(
    val source: String, val destination: String, val digest: String, val txId: String,
    val inputs: Int, val total: Long, val value: Long, val fee: Long, val expiry: Long,
    val kind: PublicZecKind = PublicZecKind.Move, val change: Long = 0, val memo: String = "",
    val shielded: Boolean = true,
)

internal data class PublicZecDraft(val pczt: String, val review: PublicZecReview)

internal enum class PublicZecPaymentStatus(val label: String) {
    Approvals("Waiting for approvals"), Ready("Ready to send"),
    Unverified("Submission unverified"), Submitted("Submitted · awaiting confirmation"),
    Reported("A device reports submission · awaiting confirmation"),
    OnChain("On chain · awaiting confirmation"), Confirmed("Confirmed on chain"), Expired("Approval window ended"),
    ChainReported("Chain service reports inclusion · awaiting confirmation"),
    ChainReportedConfirmed("Chain service reports confirmation"),
}

internal data class PublicZecPaymentState(
    val review: PublicZecReview, val status: PublicZecPaymentStatus, val approvals: Int, val canApprove: Boolean,
    val canSend: Boolean, val canRetry: Boolean,
) {
    val canReplace: Boolean get() = status in setOf(
        PublicZecPaymentStatus.Confirmed, PublicZecPaymentStatus.ChainReportedConfirmed, PublicZecPaymentStatus.Expired,
    )
}

internal class PublicZecPayments(
    private val device: SharedWallet, private val addresses: PublicZec, private val chain: ChainScan,
    private val lightWallet: LightWallet, private val kind: PublicZecKind = PublicZecKind.Move,
) {
    private val rules get() = device.rules
    private val network get() = rules.network.wire
    private val seat get() = device.index
    private val lease = randomBytes(32).hex()
    private val proposalPath get() = "${kind.path}/proposal"
    private val sentPath get() = "${kind.path}/sent"
    private val submissionField get() =
        if (kind == PublicZecKind.Move) "publicZecMoveSubmission" else "publicZecSendSubmission"
    private var lastChecked: Pair<Check, PublicZecReview>? = null
    private var sendEvidence: Evidence? = null

    fun state(identity: PublicZecIdentity, wallet: JSONObject, incoming: List<ReceivedPayment>): PublicZecPaymentState? =
        current(identity, wallet, incoming)?.state

    fun prepare(
        identity: PublicZecIdentity, wallet: JSONObject, recipient: PaymentRecipient? = null,
    ): PublicZecDraft {
        require(current(identity, wallet)?.state?.canReplace != false) { "Finish the current public ZEC request first." }
        require(chain.isCurrent()) { "Wait for the wallet to sync before spending public ZEC." }
        val tip = lightWallet.height()
        require(tip == chain.tip && tip > 2) { "The chain advanced. Sync the wallet and review the request again." }
        val coins = lightWallet.publicZecOutputs(identity).getJSONArray("utxos")
        require(coins.length() > 0) { "This wallet has no public ZEC to spend." }
        val fvk = wallet.getString("orchard_fvk")
        val group = group(identity)
        if (kind == PublicZecKind.Move) {
            require(recipient == null)
            val pczt = RustEngine.call("walletCreateSweep", device.group, coins.toString(), group,
                network, fvk, tip, lightWallet.tree(tip - 2))
            return PublicZecDraft(pczt, checkMove(pczt, identity, wallet))
        }
        requireNotNull(recipient)
        val to = try { RustEngine.call("payeeAddress", recipient.to) } catch (_: EngineError) {
            throw WalletFlowError("Enter a Zcash address for ${rules.network.label}.")
        }
        val shielded = to.startsWith(rules.network.addressPrefix)
        val publicPrefixes = if (rules.network == WalletNetwork.Mainnet) listOf("t1", "t3") else listOf("tm", "t2")
        require(shielded || publicPrefixes.any(to::startsWith)) { "Enter an address for ${rules.network.label}." }
        require(to != identity.address) { "Enter a different recipient address." }
        require(shielded || recipient.memo.isEmpty()) { "A public Zcash address cannot receive a memo." }
        require(recipient.memo.encodeToByteArray().size <= 512 && '\u0000' !in recipient.memo) {
            "Enter a memo of at most 512 bytes."
        }
        val anchor = if (shielded) lightWallet.tree(tip - 2) else ""
        val pczt = try {
            RustEngine.call("walletCreateP2shSend", device.group, coins.toString(), group,
                network, fvk, tip, anchor, to, recipient.amount, recipient.memo)
        } catch (error: EngineError) {
            throw when {
                error.message?.startsWith("not enough public ZEC") == true ->
                    WalletFlowError("The public balance cannot cover this amount and the network fee.")
                error.message?.startsWith("remaining change is below") == true ->
                    WalletFlowError("Adjust the amount so the payment can return usable change.")
                error.message?.startsWith("transparent amount is below") == true ->
                    WalletFlowError("Enter a larger amount for this public address.")
                else -> error
            }
        }
        val review = checkMove(pczt, identity, wallet)
        require(review.destination == to && review.value == recipient.amount && review.memo == recipient.memo) {
            "The public ZEC payment did not match the recipient, amount or memo."
        }
        return PublicZecDraft(pczt, review)
    }

    suspend fun request(draft: PublicZecDraft, identity: PublicZecIdentity, wallet: JSONObject) {
        verifyWallet(identity, wallet)
        val existing = current(identity, wallet)
        if (existing?.pczt == draft.pczt && existing.state.review == draft.review) return
        require(existing?.state?.canReplace != false && checkMove(draft.pczt, identity, wallet) == draft.review) {
            "The public ZEC request changed. Review it again."
        }
        require(device.relay.acquire(proposalPath, 10_000, lease)) { "Another device is working on this request." }
        require(lightWallet.height() < draft.review.expiry) { "The request expired. Review it again." }
        verifyWallet(identity, wallet)
        require(current(identity, wallet)?.pczt == existing?.pczt) { "Another device changed the request." }
        device.writeSigned(proposalPath, doc("v" to 1, "pczt" to draft.pczt))
    }

    suspend fun approve(expected: PublicZecReview, identity: PublicZecIdentity, wallet: JSONObject) {
        verifyWallet(identity, wallet)
        val move = requireCurrent(expected, identity, wallet)
        require(move.state.canApprove) { "This device cannot approve the request now." }
        val tip = lightWallet.height()
        val signature = RustEngine.document(kind.sign, move.pczt, group(identity), wallet.getString("orchard_fvk"), network, tip)
        require(signature.text("digest") == expected.digest) { "The approval did not match the reviewed request." }
        verifyWallet(identity, wallet)
        require(requireCurrent(expected, identity, wallet).state.canApprove) { "The request is no longer collecting approvals." }
        device.writeSigned("${kind.path}/$seat", doc("v" to 1, "digest" to expected.digest,
            "key" to signature.getString("key"), "signatures" to signature.getJSONArray("signatures")))
    }

    suspend fun send(expected: PublicZecReview, identity: PublicZecIdentity, wallet: JSONObject, retry: Boolean) {
        verifyWallet(identity, wallet)
        if (kind == PublicZecKind.Send && retry) checkChainStatus(identity, wallet, chain.received(rules.network))
        val move = requireCurrent(expected, identity, wallet)
        require(canSend(move, retry)) { "The public ZEC request is not ready to send." }
        require(device.relay.acquire(sentPath, 60_000, lease)) { "Another device is working on this request." }
        val finalized = RustEngine.document(kind.finish, move.pczt, JSONArray(move.signatures).toString(), rules.approvals)
        val bytes = finalized.getString("tx_hex")
        require(finalized.text("txid") == expected.txId && RustEngine.call("nativeTransactionId", bytes) == expected.txId) {
            "The final transaction did not match the reviewed request."
        }
        chain.sync(wallet)
        require(chain.isCurrent() && chain.tip < expected.expiry) { "Sync the wallet and review this request again." }
        require(device.relay.acquire(sentPath, 60_000, lease)) { "Another device is working on this request." }
        val outputs = lightWallet.publicZecOutputs(identity).getJSONArray("utxos")
        require(RustEngine.call("publicZecInputsAvailable", move.pczt, outputs.toString()) == "true") {
            "The selected public ZEC funds changed. Check the transaction status."
        }
        verifyWallet(identity, wallet)
        require(canSend(requireCurrent(expected, identity, wallet), retry)) { "The request changed while preparing to send." }
        saveSubmission(expected, accepted = false)
        lightWallet.submit(bytes, expected.txId)
        saveSubmission(expected, accepted = true)
        device.writeSigned(sentPath, doc("v" to 1, "txid" to expected.txId))
    }

    fun checkChainStatus(identity: PublicZecIdentity, wallet: JSONObject, incoming: List<ReceivedPayment>) {
        require(kind == PublicZecKind.Send)
        val review = current(identity, wallet, incoming)?.state?.review ?: return
        val height = try {
            lightWallet.publicZecTransactionHeight(review.txId)
        } catch (_: WalletFlowError) {
            // Older services can return a generic error for a transaction they have not seen.
            return
        }
        val block = if (height in 1..chain.tip) {
            try { lightWallet.publicZecBlock(height) } catch (_: Exception) { null }
        } else null
        sendEvidence = Evidence(review.txId, height, block)
    }

    private fun canSend(move: Move, retry: Boolean) = if (retry) move.state.canRetry else move.state.canSend

    private fun saveSubmission(review: PublicZecReview, accepted: Boolean) {
        device.saveLocal(submissionField to doc("digest" to review.digest, "txid" to review.txId, "accepted" to accepted))
    }

    private suspend fun verifyWallet(identity: PublicZecIdentity, wallet: JSONObject) {
        val records = device.records()
        val published = records.read("meta/wallet", 1)
        require(published?.text("address") == wallet.text("address") &&
            published?.text("orchard_fvk") == wallet.text("orchard_fvk") &&
            addresses.advance(records).identity == identity) { "The verified Zcash addresses changed. Review the request again." }
    }

    private fun requireCurrent(expected: PublicZecReview, identity: PublicZecIdentity, wallet: JSONObject): Move {
        val move = current(identity, wallet)
        require(move != null && move.state.review == expected) { "The public ZEC request changed. Review it again." }
        return move
    }

    private fun current(
        identity: PublicZecIdentity, wallet: JSONObject, incoming: List<ReceivedPayment> = chain.received(rules.network),
    ): Move? {
        val records = device.records()
        val proposal = part(records, "proposal", listOf("pczt"))
        if (proposal == null) {
            require(!records.hasDocument(proposalPath)) { "The public ZEC request could not be verified." }
            return null
        }
        val pczt = proposal.fields.text("pczt")?.takeIf { it.length in 1..524_288 }
            ?: throw WalletFlowError("The public ZEC request could not be read.")
        val review = checkMove(pczt, identity, wallet)
        val approvals = approvals(records, review)
        val count = approvals.values.mapNotNull { it.text("key") }.toSet().size
        val status = status(records, review, count, incoming)
        val canApprove = status in setOf(PublicZecPaymentStatus.Approvals, PublicZecPaymentStatus.Ready) && seat !in approvals
        return Move(pczt, PublicZecPaymentState(review, status, count, canApprove,
            status == PublicZecPaymentStatus.Ready, status == PublicZecPaymentStatus.Unverified && count >= rules.approvals),
            approvals.values.toList())
    }

    private fun status(
        records: WalletRecords, review: PublicZecReview, approvals: Int, incoming: List<ReceivedPayment>,
    ): PublicZecPaymentStatus {
        val receipt = incoming.firstOrNull { it.txid == review.txId && it.amount == review.value }
        if (receipt != null) return if (receipt.confirmed) PublicZecPaymentStatus.Confirmed else PublicZecPaymentStatus.OnChain
        sendEvidence?.takeIf { it.txId == review.txId && it.height in 1..chain.tip }?.let {
            val verified = it.checked(device.group, chain.revision)
            val confirmed = chain.tip - it.height >= 2
            return when {
                verified && confirmed -> PublicZecPaymentStatus.Confirmed
                verified -> PublicZecPaymentStatus.OnChain
                confirmed -> PublicZecPaymentStatus.ChainReportedConfirmed
                else -> PublicZecPaymentStatus.ChainReported
            }
        }
        if (chain.tip >= review.expiry) return PublicZecPaymentStatus.Expired
        val local = device.local.optJSONObject(submissionField)
        if (local?.text("digest") == review.digest && local.text("txid") == review.txId) {
            return if (local.opt("accepted") == true) PublicZecPaymentStatus.Submitted else PublicZecPaymentStatus.Unverified
        }
        val marked = part(records, "sent", listOf("txid"))
        if (marked?.fields?.text("txid") == review.txId &&
            (kind == PublicZecKind.Move || approvals >= rules.approvals)) return PublicZecPaymentStatus.Reported
        return if (approvals >= rules.approvals) PublicZecPaymentStatus.Ready else PublicZecPaymentStatus.Approvals
    }

    private fun approvals(records: WalletRecords, review: PublicZecReview): Map<Int, JSONObject> =
        rules.seats.mapNotNull { n ->
            val part = part(records, "$n", listOf("digest", "key", "signatures")) ?: return@mapNotNull null
            val value = part.fields
            val key = value.text("key")
            val signatures = value.optJSONArray("signatures")
            if (part.seat != n || value.text("digest") != review.digest || key == null || !compressedKey.matches(key) ||
                signatures?.length() != review.inputs) return@mapNotNull null
            n to doc("key" to key, "signatures" to signatures)
        }.toMap()

    private fun part(records: WalletRecords, name: String, fields: List<String>): SignatureFields? =
        records.signedPart("${kind.path}/$name", "by", "sig", listOf("v") + fields)?.takeIf { it.fields.whole("v") == 1L }

    private fun checkMove(pczt: String, identity: PublicZecIdentity, wallet: JSONObject): PublicZecReview {
        val destination = wallet.getString("address")
        val fvk = wallet.getString("orchard_fvk")
        val input = Check(pczt, identity, destination, fvk)
        lastChecked?.takeIf { it.first == input }?.let { return it.second }
        val terms = RustEngine.document(kind.check, pczt, group(identity), fvk, network)
        val send = kind == PublicZecKind.Send
        val memo = terms.optJSONObject("memo")
        require(memo?.text("status") != "not_text") { "The payment memo is not text." }
        val to = if (send) terms.getString("to") else destination
        require(!send || to != identity.address) { "A public payment must use a different recipient." }
        val review = PublicZecReview(identity.address, to, terms.getString("digest"), terms.getString("txid"),
            terms.getInt("inputs"), terms.getLong("total"), terms.getLong(if (send) "amount" else "value"),
            terms.getLong("fee"), terms.getLong("expiry_height"), kind, terms.optLong("change"),
            memo?.text("text").orEmpty(), !send || terms.getBoolean("shielded"))
        lastChecked = input to review
        return review
    }

    private fun group(identity: PublicZecIdentity) =
        doc("t" to rules.approvals, "keys" to JSONArray(identity.keys), "key_package" to device.local.get("keyPackage").toString())
            .toString()

    private data class Check(val pczt: String, val identity: PublicZecIdentity, val destination: String, val fvk: String)
    private data class Move(val pczt: String, val state: PublicZecPaymentState, val signatures: List<JSONObject>)

    private class Evidence(val txId: String, val height: Long, private val block: String?) {
        private var lastCheck: Pair<Long, Boolean>? = null

        fun checked(group: String, revision: Long): Boolean {
            if (block == null) return false
            lastCheck?.takeIf { it.first == revision }?.let { return it.second }
            val matches = RustEngine.call("publicZecInScannedBlock", group, height, txId, block) == "true"
            lastCheck = revision to matches
            return matches
        }
    }

    private companion object {
        val compressedKey = Regex("0[23][a-f0-9]{64}")
    }
}
