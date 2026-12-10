package app.zigs.android

internal const val zecFundsSpent = "Funds already spent"
internal const val zecApprovalChanged = "Payment changed after approval"
internal const val zecRecoveryBlocks = 2L * 3_456

internal data class ZecOutgoingTransaction(val txid: String, val block: Long)

internal data class ZecRecoveryEvidence(
    val firstBlock: Long,
    val count: Int,
    val transactions: List<ZecOutgoingTransaction>,
)
