package app.zigs.android

import org.json.JSONObject

internal class WalletRecords(
    private val group: String,
    private val records: Map<String, JSONObject>,
    private val pins: JSONObject,
    private val seats: IntRange,
) {
    val root: JSONObject? get() = records[""]

    fun hasDocument(path: String): Boolean = records.containsKey(path)

    fun paymentRequest(id: String): JSONObject? = records["payment-requests/$id"]

    fun ids(collection: String): List<String> = records.keys.mapNotNull { path ->
        if (path.startsWith("$collection/")) path.removePrefix("$collection/").takeIf { '/' !in it } else null
    }

    fun signedPart(path: String, writer: String, signature: String, fields: List<String>): SignatureFields? {
        val data = records[path] ?: return null
        val seat = data.whole(writer)?.takeIf { it in seats.first.toLong()..seats.last.toLong() }?.toInt()
            ?: return null
        val key = pins.text("$seat") ?: return null
        val sig = data.text(signature) ?: return null
        val body = JSONObject()
        fields.filter(data::has).forEach { body.put(it, data.get(it)) }
        val part = SignatureFields(seat, sig, body)
        return part.takeIf { SeatSigner.verify(group, path, part, key) }
    }

    fun seat(seat: Int): JSONObject? {
        val path = "seats/$seat"
        val data = records[path] ?: return null
        val publicKey = data.text("signPk") ?: return null
        if (!verifies(path, data, seat, pins.text("$seat") ?: publicKey)) return null
        if (pins.text("$seat") != null && pins.text("$seat") != publicKey) {
            throw WalletFlowError("A signer's key changed. Wallet setup is stopped.")
        }
        return data
    }

    fun read(path: String, seat: Int): JSONObject? {
        val key = pins.text("$seat") ?: return null
        val data = records[path] ?: return null
        return data.takeIf { verifies(path, it, seat, key) }
    }

    fun verifiedSeat(index: Int, safetyNumber: String): JSONObject? {
        val signer = seat(index) ?: return null
        return signer.takeIf {
            !signer.text("uid").isNullOrBlank() && !signer.text("boxPk").isNullOrBlank() &&
                pins.text("$index") == signer.text("signPk") &&
                read("confirm/$index", index)?.text("number") == safetyNumber &&
                read("done/$index", index) != null && read("verify/$index", index)?.opt("ok") == true
        }
    }

    fun paymentIds(): List<String> = records.keys.mapNotNull {
        if (it.startsWith("sessions/")) it.removePrefix("sessions/").takeIf(walletIdPattern::matches)
        else null
    }

    fun hasSignedPaymentProposal(id: String): Boolean =
        walletIdPattern.matches(id) && part(id, PaymentPart.Proposal) != null

    fun hasSigningPackage(id: String): Boolean = records["sessions/$id"]?.let {
        it.has("package") || it.has("packageSig") || it.has("packageBy") || it.has("signers")
    } == true

    fun hasPaymentSigningEvidence(id: String): Boolean =
        hasSigningPackage(id) ||
            records["sessions/$id"]?.let {
                !it.isNull("signed") || !it.isNull("final") || !it.isNull("broadcastTxid")
            } == true ||
            seats.any { hasDocument("sessions/$id/shares/$it") }

    fun part(id: String, part: PaymentPart): JSONObject? {
        val path = "sessions/$id"
        val data = records[path] ?: return null
        val seat = data.whole(part.writer)?.takeIf { it in seats.first.toLong()..seats.last.toLong() }?.toInt() ?: return null
        val signature = data.text(part.signature) ?: return null
        val key = pins.text("$seat") ?: return null
        val fields = part.fieldsOf(data)
        val signed = SignatureFields(seat, signature, fields)
        if (!SeatSigner.verify(group, path, signed, key)) return null
        return fields.put(part.writer, seat)
    }

    private fun verifies(path: String, data: JSONObject, seat: Int, key: String): Boolean {
        if (data.whole("by") != seat.toLong()) return false
        val signature = data.text("sig") ?: return false
        return SeatSigner.verify(group, path, SignatureFields(seat, signature, SeatSigner.fields(data)), key)
    }
}

internal enum class PaymentPart(
    val writer: String,
    val signature: String,
    private val fields: List<String>,
) {
    Proposal("by", "sig", listOf("payees", "note", "pool", "amount", "change", "fee",
        "noteValue", "pczt", "move", "createdAt")),
    Package("packageBy", "packageSig", listOf("package", "signers")),
    Signed("signedBy", "signedSig", listOf("signed", "signatures")),
    Final("finalBy", "finalSig", listOf("final")),
    Sent("sentBy", "sentSig", listOf("broadcastTxid", "broadcastAt")),
    Cancel("cancelBy", "cancelSig", listOf("error")),
    Failure("errorBy", "errorSig", listOf("error"));

    fun fieldsOf(data: JSONObject): JSONObject = JSONObject().apply {
        if (this@PaymentPart == Cancel) put("status", "cancelled")
        this@PaymentPart.fields.filter(data::has).forEach { put(it, data.get(it)) }
    }
}
