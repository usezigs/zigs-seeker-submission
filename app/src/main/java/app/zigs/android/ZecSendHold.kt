package app.zigs.android

import org.json.JSONObject

internal const val zecReorgMargin = 3
private const val zecApprovalCeiling = 2 * 3_456 + 1 + zecReorgMargin

internal data class ZecSendHold(val id: String, val untilBlock: Long)

internal data class ZecSendBlock(val message: String, val paymentId: String?)

internal fun zecSendBlock(payments: List<PaymentState>, holds: List<ZecSendHold>): ZecSendBlock? {
    val pending = payments.filter { it.pending }
    val submitted = pending.firstOrNull { it.canCheckSubmission }
    if (submitted != null) return ZecSendBlock("Check the earlier payment before sending again.", submitted.review.id)
    if (pending.isNotEmpty()) return ZecSendBlock(
        "Finish or cancel the open payment, or wait until it expires.", pending.first().review.id)
    return holds.firstOrNull()?.let { held ->
        ZecSendBlock("An earlier payment could still go through. Send is on hold until block ${held.untilBlock}.",
            held.id.takeIf { id -> payments.any { it.review.id == id } })
    }
}

internal fun zecHoldRecord(review: PaymentReview, pczt: String, approvedAt: Long? = null): JSONObject =
    doc("txid" to review.txid, "pczt" to pczt, "untilBlock" to minOf(review.expiry + zecReorgMargin,
        approvedAt?.plus(zecApprovalCeiling) ?: Long.MAX_VALUE))

internal fun zecActiveHold(id: String, approval: JSONObject, record: JSONObject, chain: ChainScan): ZecSendHold? {
    val until = record.whole("untilBlock")?.takeIf { it > chain.tip } ?: return null
    val bound = approval.text("sighash") ?: return null
    val txid = record.text("txid") ?: return null
    val checked = runCatching { chain.sessionState(record.text("pczt").orEmpty(), approved = bound) }.getOrNull()
    if (checked?.text("txid") == txid &&
        (checked.text("state") in setOf("done", "expired") || checked.opt("spent") == true)) return null
    return ZecSendHold(id, until)
}
