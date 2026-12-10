package app.zigs.android

import android.os.SystemClock

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private const val reviewBalanceWindow = 60_000L

internal fun WalletPage.estimatedZecBalanceAfter(total: Long, now: Long): Long? {
    val observed = zcashBalanceAt ?: return null
    if (!zcashHistoryCurrent || connectionError != null || total < 0 || now - observed !in 0 until reviewBalanceWindow) {
        return null
    }
    return balance?.whole("spendable")?.takeIf { it >= total }?.minus(total)
}

@Composable
internal fun PaymentDetails(
    review: PaymentReview, page: WalletPage, status: String?, swapTerms: ZecSwapTerms? = null,
    moveWallet: String? = null, walletNote: String? = null,
    estimateBalance: Boolean = false, title: String? = null, showHeading: Boolean = true,
    replacementAddress: ReplacementAddressStatus? = null,
    recipientNameNotices: Map<String, String> = emptyMap(),
    approvalProgress: ZecApprovalProgress? = null,
    signingStatus: Pair<String, String>? = null,
    deadline: ZecPaymentDeadline? = null,
) {
    if (showHeading) {
        val heading = title ?: zecReviewTitle(review, status, moveWallet)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PaymentReviewScope(page.walletName, page.rules.network.label)
            Text(heading, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            HorizontalDivider()
        }
    }
    val stage = status?.let(::zecReviewStage)
    if (status != null) {
        val waiting = status == zecAwaitingOtherApprovals && approvalProgress != null
        val title = signingStatus?.first ?: if (waiting) "Waiting for approvals" else status
        PaymentReviewStatus(title,
            detail = signingStatus?.second ?: zecApprovalGuidance(status, approvalProgress, page.pairedZcash))
        approvalProgress?.let { FrostQuorumTheater(it.received, it.required) }
        if (review.expiry > 0) ZecReviewDeadline(review.expiry, deadline, page)
        stage?.let { ZecReviewProgress(it) }
    }
    val publicRecipient = review.recipients.any { it.to.startsWith("t") }
    if (publicRecipient || moveWallet != null) {
        StatusText(if (moveWallet != null) "The amount and receiving address are visible on Zcash."
            else "Public recipients’ addresses and amounts are visible on Zcash.")
    }
    val total = review.amount + review.fee
    val totalLabel = when {
        status == "Confirmed on chain" -> "Left the wallet"
        status == null || stage != null || estimateBalance -> "Leaves the wallet"
        else -> "Proposed to leave the wallet"
    }
    ZecReviewLedger(total, totalLabel, review.fee, page.rules.summary, standardFee = review.standardFee)
    if (moveWallet != null) ZecReviewMoveBalances(moveWallet)
    if (review.replacementId != null) {
        val target = page.replacement?.takeIf { it.id == review.replacementId }
        WalletPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                WalletFact("From", page.walletName)
                WalletFact("To", target?.name ?: "Replacement wallet")
                QuietText("This payment moves shielded ZEC. SOL and USDC stay in the original wallet.")
                if (replacementAddress == ReplacementAddressStatus.VerifiedLocally ||
                    replacementAddress == null && target?.checkedAddress != null &&
                    target.checkedAddress == review.recipients.singleOrNull()?.to) {
                    QuietText("This device verified the replacement wallet address.")
                }
                if (replacementAddress == ReplacementAddressStatus.Matched) {
                    QuietText("The address you entered matches this payment’s destination.")
                }
            }
        }
    }
    review.recipients.forEachIndexed { index, recipient ->
        val label = when {
            review.replacementId != null -> "Replacement wallet address"
            moveWallet != null -> "Public wallet address"
            review.swap != null -> "Public Zcash deposit address"
            recipient.to.startsWith("t") && review.recipients.size > 1 -> "Public recipient ${index + 1}"
            recipient.to.startsWith("t") -> "Public recipient"
            review.recipients.size > 1 -> "Recipient ${index + 1}"
            else -> "Recipient"
        }
        ZecReviewRecipient(label, recipient, showMemo = moveWallet == null && review.swap == null,
            nameNotice = recipientNameNotices[recipient.name],
            copyAddress = status != null && replacementAddress != ReplacementAddressStatus.NeedsComparison)
    }
    if (walletNote != null && moveWallet == null) {
        WalletPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                QuietText("Wallet note")
                ExactText(walletNote)
            }
        }
    }
    swapTerms?.let { ZecReviewSwapTerms(it) }
    if (estimateBalance) ZecReviewBalance(page, total)
    val showVisibility = status == null && moveWallet == null && review.swap == null && review.replacementId == null
    ZecReviewPrivacy(review, page, publicRecipient || moveWallet != null, showVisibility)
    if (status == null && review.expiry > 0) ZecReviewDeadline(review.expiry, deadline, page)
}

@Composable
private fun ZecReviewDeadline(expiry: Long, deadline: ZecPaymentDeadline?, page: WalletPage) {
    ReviewLine("Expiry block", expiry.toString())
    if (deadline == null || deadline.window.closed) return
    val current = page.zcashHistoryCurrent && page.connectionError == null
    var now by remember(deadline) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(deadline, current) {
        while (current && deadline.remainingSeconds(now) > 0) {
            delay(if (deadline.remainingSeconds(now) >= 60) 10_000 else 1_000)
            now = SystemClock.elapsedRealtime()
        }
    }
    val left = deadline.remainingSeconds(now)
    if (!current || left == 0L) {
        QuietText("Refresh Zcash for an updated time estimate.")
        return
    }
    val estimate = when {
        left >= 3_600 -> "${left / 3_600} h ${left % 3_600 / 60} min"
        left >= 60 -> "${(left + 59) / 60} min"
        else -> "$left sec"
    }
    QuietText("About $estimate until expiry. The network stops accepting new submissions shortly before that.")
}

private fun zecApprovalGuidance(status: String, progress: ZecApprovalProgress?, paired: Boolean): String? {
    val count = progress?.let { "${it.received} of ${it.required} approvals received. " }.orEmpty()
    if (status == "Needs your approval") {
        val threshold = if (progress != null && progress.required - progress.received == 1) {
            "Your approval would meet the threshold. "
        } else ""
        return count + threshold + "Check the network, recipients, amounts, and fee before approving."
    }
    if (status != zecAwaitingOtherApprovals || progress == null) return null
    val named = progress.waitingDevice?.label
    return count + when {
        paired -> "Exchange wallet updates with ${named ?: "another signing device"}, then open Approvals there."
        named != null -> "When $named is available, open this wallet there and choose Approvals."
        else -> "Open this wallet on another signing device and choose Approvals to review the request."
    }
}

private fun zecSigningStatus(payment: PaymentState, page: WalletPage): Pair<String, String>? {
    if (page.connectionError != null) return null
    fun label(device: ZecApprovalDevice) =
        if (device.number == page.walletSigningSeat) "this device" else device.label

    return when (val progress = payment.signatureProgress) {
        null -> null
        ZecSignatureProgress.Unverified -> "Check signing details" to
            "The signing details could not be verified. Refresh Approvals to check again."
        is ZecSignatureProgress.Preparing -> {
            val proposer = progress.proposer?.let(::label) ?: "the proposing device"
            val detail = if (page.pairedZcash) "Exchange wallet updates so $proposer can prepare signing."
                else "Keep Zigs open on $proposer to prepare signing."
            "Preparing to sign" to detail
        }
        is ZecSignatureProgress.Collecting -> {
            val count = "${progress.received} of ${progress.required} signatures received. "
            val waiting = progress.waiting.joinToString(transform = ::label)
            val detail = when {
                waiting.isNotEmpty() && page.pairedZcash -> "Exchange wallet updates so $waiting can finish signing."
                waiting.isNotEmpty() -> "Keep Zigs open on $waiting to finish signing."
                payment.canBuildProof -> "Choose Build proof. The payment stays unsent while you review it."
                payment.canSubmit -> "Choose Send to network. Then check Activity for confirmation."
                page.pairedZcash && page.walletSigningSeat != 1 ->
                    "Exchange wallet updates, then open this payment on device 1 to prove and send."
                else -> "Open this payment in Approvals on a device selected to sign it."
            }
            payment.status to count + detail
        }
    }
}

private enum class ZecReviewStage(val label: String) {
    Proposed("Proposed"), Approved("Approved"), Signatures("Signatures"), Proof("Proof"),
    Submitted("Submitted"), Confirmed("Confirmed"),
}

private fun zecReviewStage(status: String) = when (status) {
    "Needs your approval", zecAwaitingOtherApprovals -> ZecReviewStage.Proposed
    "Signing" -> ZecReviewStage.Approved
    zecReadyToProve, "Approved · waiting for device 1 to send", zecAwaitingSender -> ZecReviewStage.Signatures
    zecProofReady -> ZecReviewStage.Proof
    "Submitted · awaiting confirmation" -> ZecReviewStage.Submitted
    "Confirmed on chain" -> ZecReviewStage.Confirmed
    else -> null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ZecReviewProgress(current: ZecReviewStage) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), color = colors.surfaceVariant,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        FlowRow(Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ZecReviewStage.entries.forEach { step ->
                val complete = step.ordinal < current.ordinal
                val state = when {
                    step == current -> "Current step"
                    complete -> "Completed"
                    else -> "Upcoming"
                }
                val dot = if (step == current || complete) colors.primary else colors.outlineVariant
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).background(dot, CircleShape))
                    Text(step.label, Modifier.semantics { stateDescription = state },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (step == current) colors.onSurface else colors.onSurfaceVariant)
                }
            }
        }
    }
}

private fun zecReviewTitle(review: PaymentReview, status: String?, moveWallet: String?) = when {
    review.replacementId != null -> "Move ZEC to replacement wallet"
    status == "Confirmed on chain" -> "Payment record"
    moveWallet != null -> BalanceMoveDirection.ToPublic.title("ZEC")
    review.swap != null -> "Review swap deposit"
    status == null -> "Check the payment"
    else -> "Review payment"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FrostQuorumTheater(received: Int, required: Int) {
    val safeRequired = required.coerceAtLeast(1)
    val safeReceived = received.coerceIn(0, safeRequired)
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "$safeReceived of $safeRequired approved",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (safeReceived >= safeRequired) colors.primary else colors.onSurface,
                )
                QuietText(if (safeReceived >= safeRequired) "Threshold met" else "Approval quorum")
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (slot in 1..safeRequired) {
                    val approved = slot <= safeReceived
                    Surface(
                        modifier = Modifier.size(30.dp),
                        shape = CircleShape,
                        color = if (approved) colors.primary.copy(alpha = 0.22f) else colors.surfaceContainerHigh,
                        border = BorderStroke(
                            width = if (approved) 1.5.dp else 1.dp,
                            color = if (approved) colors.primary else colors.outlineVariant,
                        ),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = if (approved) "✓" else "$slot",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (approved) colors.primary else colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PaymentReviewStatus(status: String, detail: String? = null) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = colors.surfaceVariant,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(status, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleMedium)
            detail?.let { QuietText(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        }
    }
}

@Composable
internal fun PaymentReviewScope(wallet: String, network: String) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (wallet.isNotBlank()) {
            BrandImage("rail-zebra.png", Modifier.size(24.dp), tint = colors.onSurface)
            Text(wallet, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge)
        }
        Surface(shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, colors.outlineVariant),
            color = colors.surface) {
            Text(network, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun ZecReviewLedger(total: Long, totalLabel: String, fee: Long, approvals: String, standardFee: Long) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            QuietText(totalLabel)
            Text(formatZec(total), style = MaterialTheme.typography.headlineMedium)
            HorizontalDivider()
            val priority = standardFee in 1 until fee
            ReviewLine(if (priority) "Priority fee" else "Network fee", formatZec(fee))
            if (priority) {
                ReviewLine("Standard fee", formatZec(standardFee))
                QuietText("The priority fee is public on Zcash and can make this payment easier to identify.")
            }
            HorizontalDivider()
            ReviewLine("Approvals needed", approvals)
        }
    }
}

@Composable
internal fun ReviewLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        QuietText(label, Modifier.weight(1f))
        Text(value, Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ZecReviewRecipient(label: String, recipient: PaymentRecipient, showMemo: Boolean, copyAddress: Boolean,
    nameNotice: String?,
) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ReviewLine(label, formatZec(recipient.amount))
            recipient.name?.let { WalletFact("Zcash name", "$it.zec") }
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant) {
                Box(Modifier.padding(12.dp)) { ExactText(recipient.to) }
            }
            nameNotice?.let { QuietText(it) }
            if (copyAddress) {
                val destination = label.lowercase().removeSuffix(" address")
                CopyAction(recipient.to, "Copy $destination address", sensitive = true, modifier = Modifier.wrapContentWidth())
            }
            if (showMemo && !recipient.to.startsWith("t")) {
                if (recipient.memo.isEmpty()) ReviewLine("Memo", "No memo")
                else {
                    QuietText("Memo")
                    ExactText(recipient.memo)
                }
            }
        }
    }
}

@Composable
private fun ZecReviewMoveBalances(wallet: String) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            WalletFact("From", "$wallet · Private ZEC")
            WalletFact("To", "$wallet · Public ZEC")
        }
    }
}

@Composable
private fun ZecReviewSwapTerms(swap: ZecSwapTerms) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Quoted payout", SwapAsset.Sol.format(swap.output))
            WalletFact("Minimum payout", SwapAsset.Sol.format(swap.minimum))
            SwapAddress("Receiving SOL address", swap.payout)
            SwapAddress("Public Zcash refund address", swap.refund)
            WalletFact("Deposit cutoff", swapUtc.format(swap.marker.cutoff))
            WalletFact("Provider", "NEAR Intents")
        }
    }
}

@Composable
private fun ZecReviewBalance(page: WalletPage, total: Long) {
    val observed = page.zcashBalanceAt
    var now by remember(observed) { mutableLongStateOf(nowMillis()) }
    LaunchedEffect(observed) {
        val age = observed?.let { nowMillis() - it } ?: return@LaunchedEffect
        if (age in 0 until reviewBalanceWindow) delay(reviewBalanceWindow - age)
        now = nowMillis()
    }
    val remaining = page.estimatedZecBalanceAfter(total, now)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HorizontalDivider()
        Text("Expected balance changes", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        ReviewLine("Estimated balance after", remaining?.let(::formatZec) ?: "Refresh balance to estimate")
        if (remaining != null) QuietText("Other pending payments can change this estimate.")
    }
}

@Composable
private fun ZecReviewPrivacy(review: PaymentReview, page: WalletPage, hasPublicRecipient: Boolean, showVisibility: Boolean) {
    SettingsDisclosure("See what’s public") {
        if (showVisibility) {
            val network = page.rules.network
            val route = remember(review.recipients, network) { checkedZcashVisibility(review.recipients, network) }
            if (route == null) {
                StatusText("Privacy is unverified for this payment. Check the recipient details in Send.")
                return@SettingsDisclosure
            }
            key(page.walletGroup, network, review.id, review.sighash, route) {
                ZcashVisibilityPreview(route, pairedWallet = page.pairedZcash)
            }
        }
        if (hasPublicRecipient) {
            QuietText("Anyone can see each public recipient’s address and amount on Zcash.")
        } else {
            QuietText("Zcash hides the recipients, amounts, and memos. The expiry block is public.")
        }
        QuietText(if (page.pairedZcash) "The paired devices can read the proposal in their exchanged wallet updates."
            else "Wallet devices and anyone with the wallet’s private invite link can read the shared proposal.")
        QuietText("Each recipient can read the memo sent with their payment.")
    }
}

private fun checkedZcashVisibility(recipients: List<PaymentRecipient>, network: WalletNetwork): ZcashVisibilityRoute? {
    val shielded = recipients.count { it.to.startsWith(network.addressPrefix) }
    val public = recipients.count { network.isTransparentAddress(it.to) }
    return when {
        recipients.isEmpty() || shielded + public != recipients.size -> null
        public == 0 -> ZcashVisibilityRoute.Shielded
        shielded == 0 -> ZcashVisibilityRoute.Transparent
        else -> ZcashVisibilityRoute.Mixed
    }
}

@Composable
internal fun ZecDraftScreen(page: WalletPage, draft: PaymentDraft, backToEdit: (() -> Unit)? = null, request: () -> Unit) {
    val move = draft.publicMove
    val verified = move == null || (move.group == page.walletGroup && page.isZecWalletMove(draft.review))
    PaymentDetails(draft.review, page, status = null, swapTerms = draft.swapTerms,
        moveWallet = page.walletName.takeIf { move != null }, walletNote = draft.walletNote, estimateBalance = true,
        deadline = draft.deadline,
        recipientNameNotices = draft.recipientNameNotices)
    if (verified) {
        WalletPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Next step", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                if (draft.renewal?.mode == ZecRenewalMode.SameInputs) {
                    QuietText("This proposal still uses the ZEC selected for the earlier payment and needs new approvals.")
                }
                QuietText(if (page.pairedZcash) {
                    "Request approvals, then open Approvals to exchange wallet updates with the other device."
                } else "Request approvals to share this proposal with the wallet’s devices. Follow it in Approvals.")
                QuietText("This step creates the proposal. Signing and sending happen separately.")
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            backToEdit?.let { WalletAction("Back to edit", primary = false, enabled = !page.busy, action = it) }
            WalletAction("Request approvals", enabled = !page.busy, action = request)
        }
    } else StatusText("This wallet’s public address could not be verified. Reopen the move from Home.")
}

@Composable
internal fun ReviewPayment(
    payment: PaymentState,
    page: WalletPage,
    approve: (PaymentReview) -> Unit,
    submit: (PaymentReview, ZecFinishStep.Send) -> Unit,
    cancel: (PaymentReview) -> Unit,
    buildProof: (PaymentReview) -> Unit,
    swapTerms: ZecSwapTerms? = null,
    checkSwap: () -> Unit = {},
    moveWallet: String? = null,
    unreadMessages: Int = 0,
    discussion: (() -> Unit)?,
    dismiss: (() -> Unit)? = null,
    trailing: Boolean = false,
    compareReplacementAddress: ((String) -> Unit)? = null,
    checkSubmission: (() -> Unit)? = null,
    releaseSendHold: ((ZecSendHold) -> Unit)? = null,
    resendSubmission: (() -> Unit)? = null,
    walletUsesTor: Boolean = false,
    proposeAgain: (() -> Unit)? = null,
    loadRawReceipt: (suspend () -> RawZecReceipt)? = null,
    openActivity: (() -> Unit)? = null,
) {
    var confirming by remember(payment.review.id, payment.canCancel) { mutableStateOf(false) }
    val hold = payment.releasableHold
    var confirmingHold by remember(payment.review, hold) { mutableStateOf(false) }
    val swap = payment.review.swap != null
    val checked = !swap || swapTerms != null
    val reviewing = payment.canApprove || payment.finishStep != null
    val submissionCheck = checkSubmission.takeIf { payment.canCheckSubmission }
    val retry = resendSubmission.takeIf { payment.canResend }
    val renew = proposeAgain.takeIf { payment.canProposeAgain }
    val recoveryStatus = zecRecoveryStatus(payment)
    val activityAction = openActivity?.takeIf { recoveryStatus != null }?.let { ZecReviewAction("Open Activity", it) }
    val primary = zecReviewPrimary(payment, page.busy, checked, moveWallet != null || payment.review.replacementId != null,
        approve, buildProof, submit, checkSwap)
        ?: renew?.let { ZecReviewAction("Propose again", it) }
        ?: submissionCheck?.let { ZecReviewAction("Check payment status", it) }
        ?: activityAction
    val secondary = if (payment.canCancel) ZecReviewAction("Cancel payment") { confirming = true }
        else retry?.let { ZecReviewAction("Resend same transaction", it) }
            ?: submissionCheck?.takeIf { renew != null }?.let { ZecReviewAction("Check payment status", it) }
            ?: activityAction?.takeUnless { it == primary }
    val hasActions = primary != null || secondary != null
    val error = page.error ?: page.connectionError
    val details: @Composable () -> Unit = {
        if (dismiss != null && !hasActions) error?.let { ErrorMessage(it) }
        PaymentDetails(payment.review, page, payment.status, swapTerms, moveWallet,
            walletNote = payment.walletNote, estimateBalance = reviewing, showHeading = dismiss == null,
            replacementAddress = payment.replacementAddress,
            approvalProgress = payment.approvalProgress.takeIf { page.connectionError == null },
            signingStatus = recoveryStatus ?: zecSigningStatus(payment, page),
            deadline = payment.deadline.takeIf { payment.pending && !payment.knownSubmission })
        payment.recoveryEvidence?.takeIf { recoveryStatus != null && page.connectionError == null }?.let {
            ZecRecoveryTransactions(it, TransactionExplorer.zcash(page.rules.network), walletUsesTor, page.busy)
        }
        if (hold != null && page.connectionError == null) {
            WalletPanel(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Send is on hold", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    StatusText("This payment could still go through. Send is on hold until block ${hold.untilBlock}.")
                    releaseSendHold?.let {
                        WalletAction("Review Send hold", primary = false, enabled = !page.busy) { confirmingHold = true }
                    }
                }
            }
        }
        if (payment.canCompareReplacementAddress && compareReplacementAddress != null) {
            ReplacementAddressComparison(payment.review, page.busy, compareReplacementAddress)
        }
        if (checked && payment.canApprove) {
            if (payment.review.recipients.any { it.name != null }) {
                QuietText("This device checks the Zcash name against the current Testnet registry before approving.")
            }
            QuietText(if (page.pairedZcash) "After approving, open Approvals to exchange wallet updates."
                else "Approval lets this device take part in signing. Submission is a separate step.")
        }
        discussion?.let { WalletAction("Payment discussion", primary = false, enabled = !page.busy, action = it) }
        if (unreadMessages > 0) QuietText(unreadMessagesLabel(unreadMessages))
        if (payment.status == "Confirmed on chain" || payment.canCheckSubmission) {
            val explorer = TransactionExplorer.zcash(page.rules.network)
                .takeIf { payment.knownSubmission || payment.status == "Confirmed on chain" }
            TransactionReceipt(payment.review.txid, explorer, walletUsesTor, busy = page.busy,
                loadRawReceipt = loadRawReceipt.takeIf { payment.canReadRawReceipt })
        }
        if (retry != null) {
            QuietText("Resending uses the same transaction ID and keeps the original approvals.")
        }
    }
    if (dismiss == null) {
        details()
        if (hasActions) ZecReviewButtons(primary, secondary, enabled = !page.busy, sideBySide = payment.canCancel)
    } else {
        val footer: (@Composable () -> Unit)? = if (hasActions) {
            { ZecReviewFooter(payment.review, primary, secondary, enabled = !page.busy, error = error,
                sideBySide = payment.canCancel) }
        } else null
        WalletModalSheet(zecReviewTitle(payment.review, payment.status, moveWallet),
            "Close payment details", page.busy, dismiss, expanded = true, trailing = trailing,
            context = {
                Box(Modifier.padding(top = 4.dp, bottom = 10.dp)) { PaymentReviewScope(page.walletName, page.rules.network.label) }
            }, footer = footer, content = details)
    }
    if (confirming) {
        AlertDialog(onDismissRequest = { confirming = false }, title = { Text("Cancel payment?") },
            text = { Text("This ends the approval request for everyone in the wallet.") },
            confirmButton = {
                TextButton(enabled = !page.busy, onClick = {
                    confirming = false
                    if (payment.canCancel) cancel(payment.review)
                }) { Text("Cancel payment") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Keep payment") } })
    }
    if (confirmingHold && hold != null && releaseSendHold != null) {
        AlertDialog(onDismissRequest = { confirmingHold = false }, title = { Text("Release Send hold?") },
            text = { Text("Check with the other devices first. The earlier payment can still reach Zcash. " +
                "If you send a new payment, the recipient could be paid twice.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmingHold = false
                    releaseSendHold(hold)
                }, enabled = !page.busy && page.connectionError == null) { Text("Release Send now") }
            },
            dismissButton = {
                TextButton(onClick = { confirmingHold = false }) { Text("Keep the hold") }
            })
    }
}

private fun zecRecoveryStatus(payment: PaymentState): Pair<String, String>? {
    val detail = when (payment.status) {
        zecFundsSpent -> "Another transaction confirmed using funds from this payment. Check Activity for what went through."
        zecApprovalChanged -> "This proposal differs from the one you approved. Check with the other devices before continuing."
        "Approval window ended" -> "The approval window ended. Check Activity for the payment’s outcome."
        zecWindowClosed -> if (payment.canCheckSubmission) {
            "The submission window ended. If a device sent this payment in time, it may still confirm. Check Activity."
        } else "This payment is too close to expiry to continue. Check Activity before starting again."
        "Submitted · awaiting confirmation", "Submission unverified · checking the chain",
        "Signer reports submission · awaiting chain confirmation" -> {
            if (payment.deadline?.window?.closed != true) return null
            "The submission window ended. Check Activity to see whether the earlier submission confirms."
        }
        "Expired" -> when (payment.renewalMode) {
            ZecRenewalMode.Fresh -> "Start a new review with these payment details and request new approvals."
            ZecRenewalMode.SameInputs -> "The original funds are still available. A new proposal needs a new review and approvals."
            null -> "This payment expired. Check Activity before starting another payment."
        }
        else -> return null
    }
    return payment.status to detail
}

@Composable
private fun ZecRecoveryTransactions(evidence: ZecRecoveryEvidence, explorer: TransactionExplorer,
    walletUsesTor: Boolean, busy: Boolean,
) {
    var expanded by remember { mutableStateOf(false) }
    var selected by remember(evidence) { mutableStateOf<String?>(null) }
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val count = if (evidence.count == 1) "1 outgoing transaction" else "${evidence.count} outgoing transactions"
            if (evidence.transactions.isEmpty()) {
                QuietText("The wallet’s scan found no outgoing transactions from block ${evidence.firstBlock}.")
            } else {
                SettingsLink("Recent wallet transactions", { expanded = !expanded },
                    description = "$count from block ${evidence.firstBlock}", open = expanded)
                if (expanded) {
                    if (evidence.count > evidence.transactions.size) {
                        QuietText("Showing the ${evidence.transactions.size} most recent transactions.")
                    }
                    evidence.transactions.forEach { transaction ->
                        val open = selected == transaction.txid
                        SettingsLink("${transaction.txid.take(12)}…${transaction.txid.takeLast(8)}",
                            { selected = if (open) null else transaction.txid },
                            description = "Block ${transaction.block}", open = open)
                        if (open) TransactionReceipt(transaction.txid, explorer, walletUsesTor, busy)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplacementAddressComparison(review: PaymentReview, busy: Boolean, check: (String) -> Unit) {
    var address by remember(review.id, review.txid, review.replacementId) { mutableStateOf("") }
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Check the destination", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            QuietText("Get the ZEC receive address from a device that verified the replacement wallet and paste it here.")
            WalletField(address, { address = it }, "Address from the verified wallet", busy, KeyboardType.Uri)
            WalletAction("Check address", enabled = !busy && address.isNotBlank(), action = { check(address) })
        }
    }
}

private data class ZecReviewAction(val label: String, val act: () -> Unit)

private fun zecReviewPrimary(
    payment: PaymentState, busy: Boolean, checked: Boolean, move: Boolean,
    approve: (PaymentReview) -> Unit, buildProof: (PaymentReview) -> Unit,
    submit: (PaymentReview, ZecFinishStep.Send) -> Unit, checkSwap: () -> Unit,
): ZecReviewAction? {
    if (!payment.canApprove && payment.finishStep == null) return null
    if (!checked) return ZecReviewAction(if (busy) "Checking swap quote…" else "Check swap quote", checkSwap)
    val swap = payment.review.swap != null
    if (payment.canApprove) {
        val label = when {
            busy -> "Approving…"
            swap -> "Approve deposit"
            move -> "Approve move"
            else -> "Approve payment"
        }
        return ZecReviewAction(label) { approve(payment.review) }
    }
    return when (val step = payment.finishStep) {
        ZecFinishStep.BuildProof -> ZecReviewAction(if (busy) "Building proof…" else "Build proof") {
            buildProof(payment.review)
        }
        is ZecFinishStep.Send -> ZecReviewAction(if (busy) "Sending…" else "Send to network") {
            submit(payment.review, step)
        }
        null -> null
    }
}

@Composable
private fun ZecReviewFooter(
    review: PaymentReview, primary: ZecReviewAction?, secondary: ZecReviewAction?, enabled: Boolean,
    error: String?, sideBySide: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        error?.let { ErrorMessage(it) }
        val destinations = review.recipients
        val destination = if (destinations.size == 1) {
            val to = destinations.single().to
            if (to.length > 23) to.take(12) + "…" + to.takeLast(8) else to
        } else "${destinations.size} recipients"
        Text(formatZec(review.amount), style = MaterialTheme.typography.titleMedium)
        QuietText("To $destination")
        ZecReviewButtons(primary, secondary, enabled, sideBySide)
    }
}

@Composable
private fun ZecReviewButtons(primary: ZecReviewAction?, secondary: ZecReviewAction?, enabled: Boolean, sideBySide: Boolean) {
    if (sideBySide && primary != null && secondary != null) {
        val padding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            WalletAction(primary.label, Modifier.weight(1f), enabled = enabled, contentPadding = padding,
                action = primary.act)
            WalletAction(secondary.label, Modifier.weight(1f), enabled = enabled, primary = false,
                contentPadding = padding, action = secondary.act)
        }
    } else {
        if (primary != null) WalletAction(primary.label, enabled = enabled, action = primary.act)
        if (secondary != null) WalletAction(secondary.label, enabled = enabled, primary = false, action = secondary.act)
    }
}
