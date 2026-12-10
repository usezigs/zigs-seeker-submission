package app.zigs.android

internal enum class ApprovalGroup(val title: String, val action: String) {
    Review("Needs your approval", "Review payment"),
    Ready("Ready to prove or send", "Review and send"),
    Waiting("Waiting for the other devices or the network", "View progress"),
    Attention("Needs attention", "View details"),
}

internal sealed interface ApprovalTarget {
    data class ShieldedZec(val id: String) : ApprovalTarget
    data class PublicZec(val kind: PublicZecKind) : ApprovalTarget
    data class PublicSolana(val id: String, val review: Boolean) : ApprovalTarget
    data class PrivateSolana(val id: String) : ApprovalTarget
}

internal data class ApprovalItem(
    val group: ApprovalGroup,
    val target: ApprovalTarget,
    val title: String,
    val status: String,
    val network: String,
    val amount: String? = null,
    val createdAt: Long? = null,
    val proposer: Int? = null,
    val approvals: String? = null,
    val unread: Int = 0,
    val action: String = group.action,
)

internal fun WalletPage.approvalInbox(): Map<ApprovalGroup, List<ApprovalItem>> = buildList {
    addAll(payments.mapNotNull(this@approvalInbox::shieldedZecApproval))
    addAll(listOfNotNull(zecMove, publicZecSend).mapNotNull(this@approvalInbox::publicZecApproval))
    addAll(solanaPayments.mapNotNull(this@approvalInbox::publicSolanaApproval))
    val receipts = privateSolanaReceipts.associateBy { it.id }
    val proposals = privateSolanaPayments.associateBy { it.id }
    addAll(privateSolanaPayments.mapNotNull { payment ->
        privateSolanaApproval(payment, receipts[payment.id])
    })
    addAll(privateSolanaReceipts.mapNotNull { receipt ->
        privateSolanaReceiptApproval(receipt, proposals[receipt.id])
    })
}.sortedByDescending { it.createdAt ?: 0L }.groupBy(ApprovalItem::group)

private fun WalletPage.shieldedZecApproval(payment: PaymentState): ApprovalItem? {
    val group = when {
        payment.canApprove -> ApprovalGroup.Review
        payment.finishStep != null -> ApprovalGroup.Ready
        payment.releasableHold != null -> ApprovalGroup.Attention
        payment.status == zecApprovalChanged -> ApprovalGroup.Attention
        payment.status == "On chain · approval unverified" -> ApprovalGroup.Attention
        !payment.pending -> return null
        payment.status in zcashWaitingStatuses -> ApprovalGroup.Waiting
        else -> ApprovalGroup.Attention
    }
    val amount = formatZec(payment.review.amount)
    val title = if (isZecWalletMove(payment.review)) BalanceMoveDirection.ToPublic.title("ZEC")
        else payment.walletNote ?: amount
    return ApprovalItem(group, ApprovalTarget.ShieldedZec(payment.review.id), title, payment.status,
        rules.network.label, amount.takeIf { it != title }, payment.createdAt,
        unread = activeWalletUnread.payments[payment.review.id] ?: 0,
        action = if (payment.canBuildProof) "Review payment" else group.action)
}

private val zcashWaitingStatuses = setOf("Approved · waiting for device 1 to send",
    "Submitted · awaiting confirmation", "Signer reports submission · awaiting chain confirmation",
    "Signing", zecAwaitingOtherApprovals, zecAwaitingSender, zecApprovalReleased)

private fun WalletPage.publicZecApproval(payment: PublicZecPaymentState): ApprovalItem? {
    val group = when {
        payment.canApprove -> ApprovalGroup.Review
        payment.canSend -> ApprovalGroup.Ready
        payment.canReplace -> return null
        payment.status == PublicZecPaymentStatus.Unverified || payment.status == PublicZecPaymentStatus.ChainReported ->
            ApprovalGroup.Attention
        else -> ApprovalGroup.Waiting
    }
    return ApprovalItem(group, ApprovalTarget.PublicZec(payment.review.kind), payment.review.kind.title,
        payment.status.label, rules.network.label, formatZec(payment.review.value),
        approvals = solanaApprovalCount(payment.approvals, rules.approvals))
}

private fun WalletPage.publicSolanaApproval(payment: SolanaPaymentRow): ApprovalItem? {
    val group = when {
        payment.needsApproval && payment.canReview -> ApprovalGroup.Review
        payment.canRetry || payment.status in solanaAttentionStatuses -> ApprovalGroup.Attention
        payment.canReview || payment.status in solanaWaitingStatuses -> ApprovalGroup.Waiting
        else -> return null
    }
    return ApprovalItem(group, ApprovalTarget.PublicSolana(payment.id, group == ApprovalGroup.Review),
        payment.title, payment.status, SolanaSetupMode.privateMode(rules.network).networkLabel,
        payment.amount, payment.createdAt, payment.proposer,
        payment.approvals?.let { solanaApprovalCount(it, rules.approvals) })
}

private val solanaAttentionStatuses = setOf("Submission unverified", "Another payment uses this nonce account")
private val solanaWaitingStatuses = setOf("Signing", "Sending", "Submitted", "Checking on-chain status")

private fun WalletPage.privateSolanaApproval(
    payment: PrivateSolanaPaymentRow, receipt: PrivateSolanaExecutionReceipt?,
): ApprovalItem? {
    if (payment.state.historyOnly || (receipt != null && receipt.status != PrivateSolanaSettlement.Failed)) return null
    val progress = privateSolanaSendProgress[payment.id]
    val group = when {
        payment.state == PrivateSolanaApprovalState.Review -> ApprovalGroup.Review
        progress?.canRetry == true || receipt?.status == PrivateSolanaSettlement.Failed -> ApprovalGroup.Attention
        else -> ApprovalGroup.Waiting
    }
    return ApprovalItem(group, ApprovalTarget.PrivateSolana(payment.id), payment.title,
        progress?.label ?: receipt?.status?.label ?: payment.state.label,
        SolanaSetupMode.privateMode(rules.network).networkLabel, createdAt = payment.createdAt,
        proposer = payment.proposer)
}

private fun privateSolanaReceiptApproval(
    receipt: PrivateSolanaExecutionReceipt, payment: PrivateSolanaPaymentRow?,
): ApprovalItem? {
    if (receipt.status != PrivateSolanaSettlement.Unverified) return null
    return ApprovalItem(ApprovalGroup.Attention, ApprovalTarget.PrivateSolana(receipt.id),
        payment?.title ?: "Private payment", receipt.status.label, receipt.mode.networkLabel,
        receipt.amount.takeIf { it.isNotBlank() }, receipt.at, payment?.proposer)
}

internal fun WalletPage.approvalReadNotices(): List<String> = listOfNotNull(
    if (connectionError != null) "Zcash approvals could not be updated."
    else "Checking Zcash approvals…".takeUnless { zcashHistoryCurrent },
    solanaPaymentError ?: "Reading public Solana approvals…".takeIf { publicSolana?.identity != null && !solanaHistoryRead },
    privateSolanaApprovalError ?: "Reading private Solana approvals…".takeIf {
        privateSolana?.privateIdentity != null && !privateSolanaHistoryRead
    },
    zecMoveError,
    publicZecSendError,
)
