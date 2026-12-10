package app.zigs.android

import org.json.JSONObject

private val hexMessage = Regex("(?:[a-f0-9]{2}){1,1232}")
private val hexSignature = Regex("[a-f0-9]{128}")
private val hexDigest = Regex("[a-f0-9]{64}")
private val sessionId = Regex("[A-Za-z0-9_-]{1,64}")
private val reservedSessionIds = setOf("__proto__", "constructor", "toString", "valueOf",
    "hasOwnProperty", "isPrototypeOf", "propertyIsEnumerable", "toLocaleString",
    "__defineGetter__", "__defineSetter__", "__lookupGetter__", "__lookupSetter__")

internal enum class SolanaPart(val writer: String, val signature: String, vararg val fields: String) {
    Proposal("by", "sig", "intent", "plan", "inputIds", "salt", "expiry", "message",
        "feeSig", "transact", "account", "body", "createTx", "swap", "createdAt"),
    Package("packageBy", "packageSig", "package", "signers", "digest"),
    Signed("signedBy", "signedSig", "signature"),
    Sent("sentBy", "sentSig", "txId", "slot", "outcome"),
    Failure("errorBy", "errorSig", "error"),
}

internal fun validSolanaSessionId(id: String): Boolean = sessionId.matches(id) && id !in reservedSessionIds

internal data class SolanaProposal(
    val id: String, val proposer: Int, val kind: SolanaPaymentKind, val intent: String,
    val message: String, val feeSignature: String, val createdAt: Long, val swap: PublicSolSwapMark?,
) {
    val path: String get() = "solsessions/$id"
    val nonceIndex: Int? get() = SolanaPaymentWire.sendIndex(intent)
    val nonceKey: String get() = "$proposer:${intent.substring(2, 74)}"
}

internal data class SolanaSession(
    val proposal: SolanaProposal,
    val packet: JSONObject?,
    val signature: String?,
    val sent: JSONObject?,
    val failed: Boolean,
    val conflict: Boolean = false,
) {
    val collecting: Boolean get() = packet == null && !failed && !conflict
    val open: Boolean get() = sent == null && !failed && !conflict
}

internal class SolanaPaymentRecords(private val records: WalletRecords, private val seats: IntRange, private val label: String) {
    fun feeKey(seat: Int): String? {
        val fee = records.read("solfee/$seat", seat) ?: return null
        if (fee.text("cluster") != label) return null
        return fee.text("key")?.takeIf(hexDigest::matches)
    }

    fun uniqueFeeKey(seat: Int): String? {
        val key = feeKey(seat) ?: return null
        return key.takeIf { seats.none { other -> other != seat && feeKey(other) == key } }
    }

    fun sessions(): List<SolanaSession> {
        val ordered = records.ids("solsessions").mapNotNull(::session)
            .sortedWith(compareBy<SolanaSession> { it.proposal.createdAt }.thenBy { it.proposal.id })
        val used = ordered.filter { it.sent != null }.map { it.proposal.nonceKey }.toMutableSet()
        return ordered.map { row ->
            if (row.open && !used.add(row.proposal.nonceKey)) row.copy(conflict = true) else row
        }.asReversed()
    }

    private fun session(id: String): SolanaSession? {
        if (!validSolanaSessionId(id)) return null
        val path = "solsessions/$id"
        val signed = read(path, SolanaPart.Proposal) ?: return null
        if (uniqueFeeKey(signed.seat) == null) return null
        val intent = signed.fields.text("intent") ?: return null
        val kind = SolanaPaymentWire.kind(intent)?.takeIf { it.decimals != 0 } ?: return null
        if (intent.any { it !in "0123456789abcdef" }) return null
        val message = signed.fields.text("message")?.takeIf(hexMessage::matches) ?: return null
        val fee = signed.fields.text("feeSig")?.takeIf(hexSignature::matches) ?: return null
        val at = signed.fields.whole("createdAt")?.takeIf { it in 1..nowMillis() + 86_400_000 } ?: return null
        val swap = if (signed.fields.has("swap")) {
            if (kind != SolanaPaymentKind.Sol) return null
            signed.fields.text("swap")?.let(PublicSolSwapMark::read) ?: return null
        } else null
        val proposal = SolanaProposal(id, signed.seat, kind, intent, message, fee, at, swap)
        val packet = read(path, SolanaPart.Package)?.fields
        val signature = packet?.let { read(path, SolanaPart.Signed)?.fields?.text("signature")?.takeIf(hexSignature::matches) }
        val sent = signature?.let {
            read(path, SolanaPart.Sent)?.fields?.takeIf { part ->
                part.text("txId") == SolanaEngine.call("signatureAddress", fee) &&
                    part.text("outcome") in setOf("confirmed", "finalized", "failed") &&
                    (part.text("slot")?.toLongOrNull() ?: part.whole("slot"))?.let { it > 0 } == true
            }
        }
        return SolanaSession(proposal, packet, signature, sent, read(path, SolanaPart.Failure) != null)
    }

    fun commits(proposal: SolanaProposal, digest: String): Map<Int, String> = seats.mapNotNull { seat ->
        val fields = records.read("${proposal.path}/commits/$seat", seat) ?: return@mapNotNull null
        val commitment = fields.text("commitments")?.takeIf(hexMessage::matches) ?: return@mapNotNull null
        if (fields.text("digest") != digest || !sameMark(fields, proposal)) null else seat to commitment
    }.toMap()

    fun mismatchedSwapCommit(proposal: SolanaProposal): Boolean = seats.any { seat ->
        val fields = records.read("${proposal.path}/commits/$seat", seat) ?: return@any false
        !sameMark(fields, proposal)
    }

    private fun sameMark(fields: JSONObject, proposal: SolanaProposal): Boolean =
        if (proposal.swap == null) !fields.has("swap") else fields.text("swap") == proposal.swap.wire

    fun shares(proposal: SolanaProposal, digest: String, signers: List<Int>): Map<Int, String> =
        signers.mapNotNull { seat ->
            val fields = records.read("${proposal.path}/shares/$seat", seat) ?: return@mapNotNull null
            val share = fields.text("share")?.takeIf(hexDigest::matches) ?: return@mapNotNull null
            if (fields.text("digest") != digest) null else seat to share
        }.toMap()

    private fun read(path: String, part: SolanaPart): SignatureFields? = records.solanaPart(path, part)
}

internal fun WalletRecords.solanaPart(path: String, part: SolanaPart): SignatureFields? =
    signedPart(path, part.writer, part.signature, part.fields.toList())

internal suspend fun SharedWallet.writeSolanaPart(id: String, part: SolanaPart, fields: JSONObject) {
    require(fields.keys().asSequence().all { it in part.fields })
    val path = "solsessions/$id"
    val signature = SeatSigner.sign(group, path, index, local.getString("signSk"), fields)
    val data = fields.copyDoc().put(part.writer, index).put(part.signature, signature)
    if (fileSetup != null) check(canWritePaymentRoot)
    writeOperationalRecord(path, data, merge = part != SolanaPart.Proposal)
}
