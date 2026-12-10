package app.zigs.android

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal enum class ActivityFilter(val label: String) { All("All"), Zcash("Zcash"), Solana("Solana") }

internal enum class ActivityType(val chain: ActivityFilter, val direction: String) {
    ZcashPayment(ActivityFilter.Zcash, "Outgoing"), ZcashReceipt(ActivityFilter.Zcash, "Received"),
    ZcashPendingReceipt(ActivityFilter.Zcash, "Incoming preview"),
    ZcashMove(ActivityFilter.Zcash, "Move"), ZcashPublicMove(ActivityFilter.Zcash, "Move"),
    PublicZcashPayment(ActivityFilter.Zcash, "Outgoing"),
    SolanaPayment(ActivityFilter.Solana, "Outgoing"), SolanaMove(ActivityFilter.Solana, "Move"),
    SolanaDeposit(ActivityFilter.Solana, "Deposit"), PrivateSolanaExecution(ActivityFilter.Solana, "Outgoing"),
    PrivateSolanaMove(ActivityFilter.Solana, "Move"),
    PrivateSolanaProposal(ActivityFilter.Solana, "Outgoing"), PrivateSolanaMoveProposal(ActivityFilter.Solana, "Move"),
}

internal data class WalletActivityRecord(
    val id: String, val type: ActivityType, val network: String, val title: String, val amount: String,
    val status: String, val at: Long?, val estimatedDate: Boolean = type == ActivityType.ZcashReceipt,
    val walletNote: String? = null, val block: String? = null, val amountLabel: String? = null, val proposer: Int? = null,
)

internal enum class ActivityOutcome { Confirmed, Submitted, Unverified, Failed, Pending }

internal fun activityOutcome(status: String) = when (status) {
    "Confirmed on chain", "Finalized on Solana", "Finalized · waiting for balance sync",
    "Added to shielded balance" -> ActivityOutcome.Confirmed
    "Submitted", "Submitted · awaiting confirmation", "Submitted · awaiting finality",
    "On chain · awaiting confirmation", "Awaiting confirmation" -> ActivityOutcome.Submitted
    "Submission unverified", "Submission unverified · checking the chain", "Outcome unverified",
    "On chain · approval unverified", "Expired · outcome unverified", "Approval window ended", zecApprovalChanged, zecWindowClosed,
    "Checking on-chain status", "Submission reported",
    "Not in a block yet",
    "Signer reports submission · awaiting chain confirmation", "A device reports submission · awaiting confirmation",
    "Chain service reports inclusion · awaiting confirmation", "Chain service reports confirmation" -> ActivityOutcome.Unverified
    "Failed", "Failed on chain", "Execution failed on Solana", "Payment stopped", "Expired",
    zecFundsSpent -> ActivityOutcome.Failed
    else -> ActivityOutcome.Pending
}

internal fun walletActivity(page: WalletPage): List<WalletActivityRecord> = buildList {
    val zcash = page.rules.network.label
    val solana = SolanaSetupMode.privateMode(page.rules.network).networkLabel
    val zecMove = page.zecMove
    val moveReceipt = page.received.firstOrNull {
        zecMove != null && it.txid == zecMove.review.txId && it.amount == zecMove.review.value
    }
    page.payments.forEach {
        val move = page.isZecWalletMove(it.review)
        val title = when {
            it.review.replacementId != null -> "Move ZEC to replacement wallet"
            move -> BalanceMoveDirection.ToPublic.title("ZEC")
            it.review.swap != null -> "ZEC swap deposit"
            else -> "Send ZEC"
        }
        val type = if (move || it.review.replacementId != null) ActivityType.ZcashMove else ActivityType.ZcashPayment
        val confirmed = activityOutcome(it.status) == ActivityOutcome.Confirmed
        add(WalletActivityRecord(it.review.id, type, zcash, title,
            formatZec(it.review.amount + it.review.fee), it.status, it.createdAt,
            walletNote = if (move) null else it.walletNote, amountLabel = if (confirmed) null else "Proposed debit"))
    }
    page.received.filterNot { moveReceipt?.txid == it.txid }.forEach {
        add(WalletActivityRecord(it.txid, ActivityType.ZcashReceipt, zcash, "Received ZEC",
            formatZec(it.amount), receivedStatus(it), it.estimatedAt, block = "Block ${it.height}"))
    }
    page.pendingZcashReceipts().forEach {
        add(WalletActivityRecord(it.txId, ActivityType.ZcashPendingReceipt, zcash, "Receiving ZEC",
            formatZec(it.amount), "Not in a block yet", page.zcashMempool?.observedAt))
    }
    zecMove?.let {
        add(WalletActivityRecord(it.review.txId, ActivityType.ZcashPublicMove, zcash, it.review.kind.title,
            formatZec(it.review.value), it.status.label, moveReceipt?.estimatedAt, estimatedDate = moveReceipt != null))
    }
    page.publicZecSend?.let {
        add(WalletActivityRecord(it.review.txId, ActivityType.PublicZcashPayment, zcash, it.review.kind.title,
            formatZec(it.review.value), it.status.label, null))
    }
    page.solanaPayments.forEach {
        val type = if (it.kind == SolanaPaymentKind.Shield) ActivityType.SolanaMove else ActivityType.SolanaPayment
        add(WalletActivityRecord(it.id, type, solana, it.title, it.amount, it.status, it.createdAt,
            block = it.slot?.let { slot -> "Slot $slot" },
            amountLabel = if (activityOutcome(it.status) == ActivityOutcome.Confirmed) null else "Proposed amount"))
    }
    page.privateSolanaDeposits.forEach {
        add(WalletActivityRecord(it.txId, ActivityType.SolanaDeposit, it.identity.mode.networkLabel, "Add SOL",
            solAmount(it.amount), it.status.label, it.createdAt, block = it.slot?.let { slot -> "Slot $slot" }))
    }
    addAll(privateSolanaActivity(page))
}.sortedWith(compareByDescending<WalletActivityRecord> { it.at }.thenBy { it.type }.thenBy { it.id })

internal fun privateSolanaActivity(page: WalletPage): List<WalletActivityRecord> {
    val proposals = page.privateSolanaPayments.associateBy { it.id }
    val receipts = page.privateSolanaReceipts.map {
        val move = page.isSolanaWalletMove(it.recipient)
        val type = if (move) ActivityType.PrivateSolanaMove else ActivityType.PrivateSolanaExecution
        val title = if (move) BalanceMoveDirection.ToPublic.title("SOL") else "Private Solana payment"
        WalletActivityRecord(it.id, type, it.mode.networkLabel, title, it.amount, it.status.label, it.at,
            block = it.slot?.let { slot -> "Slot $slot" }, proposer = proposals[it.id]?.proposer,
            amountLabel = "Proposed amount".takeIf { _ -> it.status != PrivateSolanaSettlement.Confirmed })
    }
    val finished = receipts.mapTo(mutableSetOf()) { it.id }
    val network = SolanaSetupMode.privateMode(page.rules.network).networkLabel
    val recorded = page.privateSolanaPayments.filterNot { it.id in finished }.map {
        val type = if (it.walletMove) ActivityType.PrivateSolanaMoveProposal else ActivityType.PrivateSolanaProposal
        val progress = if (it.state.historyOnly) null else page.privateSolanaSendProgress[it.id]?.label
        val status = progress ?: it.state.label
        WalletActivityRecord(it.id, type, network, it.title, "", status, it.createdAt, proposer = it.proposer)
    }
    return (receipts + recorded).sortedWith(compareByDescending<WalletActivityRecord> { it.at }.thenBy { it.id })
}

internal data class ActivityDateGroup(val label: String, val records: List<WalletActivityRecord>)

internal fun groupActivityDates(
    rows: List<WalletActivityRecord>, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
): List<ActivityDateGroup> {
    val today = now.atZone(zone)
    val yesterday = today.toLocalDate().minusDays(1)
    val week = today.minusDays(7).toInstant()
    val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    return rows.groupBy { row ->
        val at = row.at?.takeIf { it > 0 }?.let(Instant::ofEpochMilli)
        val date = at?.atZone(zone)?.toLocalDate()
        when {
            date == null -> "Date unavailable"
            date == today.toLocalDate() -> "Today"
            date == yesterday -> "Yesterday"
            at != null && at >= week -> "This week"
            else -> date.format(dateFormat)
        }
    }.map { (label, records) -> ActivityDateGroup(label, records) }
}

internal fun activityCount(count: Int) = if (count == 1) "1 record" else "$count records"

internal fun activityCsv(records: List<WalletActivityRecord>): String = buildString {
    appendLine(csvColumns("Date", "Date estimate", "Network", "Direction", "Title", "Amount", "Status"))
    records.forEach { row ->
        val date = row.at?.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).toString() }.orEmpty()
        val estimated = if (date.isEmpty()) "" else if (row.estimatedDate) "Yes" else "No"
        appendLine(csvColumns(date, estimated, row.network, row.type.direction, row.title, row.amount, row.status))
    }
}

private fun csvColumns(vararg values: String): String = values.joinToString(",") {
    "\"${it.replace("\"", "\"\"")}\""
}

internal fun receivedStatus(item: ReceivedPayment) =
    if (item.confirmed) "Confirmed on chain" else "Awaiting confirmation"
