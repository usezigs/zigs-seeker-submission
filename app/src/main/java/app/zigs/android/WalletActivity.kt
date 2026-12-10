package app.zigs.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal data class WalletActivityActions(
    val select: (ActivityFilter) -> Unit,
    val open: (WalletActivityRecord) -> Unit,
    val export: (List<WalletActivityRecord>) -> Unit,
    val refresh: () -> Unit,
    val receive: () -> Unit,
    val approvals: () -> Unit,
    val solana: () -> Unit,
    val swaps: () -> Unit,
)

@Composable
internal fun WalletActivity(
    page: WalletPage, selected: ActivityFilter, export: ActivityExportPhase, actions: WalletActivityActions,
) {
    val hasPublicSolana = page.publicSolana?.identity != null || page.solanaPayments.isNotEmpty()
    val hasPrivateSolana = page.privateSolana?.privateIdentity != null || page.privateSolanaDeposits.isNotEmpty() ||
        page.privateSolanaReceipts.isNotEmpty() || page.privateSolanaPayments.isNotEmpty()
    val hasSolana = hasPublicSolana || hasPrivateSolana
    val filter = if (hasSolana) selected else ActivityFilter.All
    val all = remember(page.rules.network, page.payments, page.received, page.zcashMempool, page.solanaPayments, page.publicZecSend,
        page.zecMove, page.privateSolanaDeposits, page.privateSolanaReceipts, page.publicSolana?.identity,
        page.publicZec?.identity, page.privateSolanaPayments, page.privateSolanaSendProgress) { walletActivity(page) }
    var direction by rememberSaveable { mutableStateOf("All") }
    var search by rememberSaveable { mutableStateOf("") }
    val chainRows = all.filter { filter == ActivityFilter.All || it.type.chain == filter }
    val q = search.trim()
    val rows = chainRows.filter { rec ->
        val dirOk = when (direction) {
            "Sent" -> rec.type.direction == "Outgoing"
            "Received" -> rec.type.direction == "Received" || rec.type.direction == "Incoming preview" || rec.type.direction == "Deposit"
            "Moves" -> rec.type.direction == "Move"
            else -> true
        }
        val queryOk = q.isEmpty() ||
            rec.title.contains(q, ignoreCase = true) ||
            rec.amount.contains(q, ignoreCase = true) ||
            rec.status.contains(q, ignoreCase = true) ||
            (rec.walletNote?.contains(q, ignoreCase = true) == true)
        dirOk && queryOk
    }
    val localFiltered = direction != "All" || q.isNotEmpty()
    val zcashIncomplete = filter != ActivityFilter.Solana && !page.zcashHistoryCurrent
    val publicSolanaIncomplete = filter != ActivityFilter.Zcash && hasPublicSolana &&
        (!page.solanaHistoryRead || page.solanaPaymentError != null || page.connectionError != null)
    val privateSolanaIncomplete = filter != ActivityFilter.Zcash && page.privateSolana?.privateIdentity != null &&
        (!page.privateSolanaHistoryRead || page.connectionError != null)
    val incomplete = zcashIncomplete || publicSolanaIncomplete || privateSolanaIncomplete

    ScreenTitle("Activity")
    ActivityFilters(all, filter, hasSolana, actions.select)
    if (all.isNotEmpty()) {
        val view = LocalView.current
        WalletChoices(
            labels = listOf("All", "Sent", "Received", "Moves"),
            selected = listOf("All", "Sent", "Received", "Moves").indexOf(direction).coerceAtLeast(0),
            enabled = true,
        ) { idx ->
            ZigsHapticGrammar.tick(view)
            direction = listOf("All", "Sent", "Received", "Moves")[idx]
        }
        WalletField(search, { search = it }, "Search activity (amount, note, status)", busy = false)
    }
    ActivityToolbar(page, rows, filter, export, incomplete, actions.export)
    ActivityHealth(page, zcashIncomplete, publicSolanaIncomplete, privateSolanaIncomplete, actions.refresh)
    if (rows.isEmpty() && !incomplete) {
        if (localFiltered && chainRows.isNotEmpty()) {
            WalletPanel(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("No matching activity", style = MaterialTheme.typography.titleMedium)
                    QuietText("Try clearing your search or switching back to All.")
                    WalletAction("Clear filters", primary = false) {
                        direction = "All"
                        search = ""
                    }
                }
            }
        } else {
            EmptyActivity(all.isEmpty(), filter, actions)
        }
    }
    groupActivityDates(rows).forEach { group ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(group.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            QuietText(activityCount(group.records.size))
        }
        WalletPanel {
            Column {
                group.records.forEachIndexed { index, record ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ActivityLedgerRow(record, enabled = !page.busy) { actions.open(record) }
                }
            }
        }
    }
    if (rows.any { it.estimatedDate && it.at != null }) QuietText("Zcash receipt dates are estimated from block heights.")
    if (all.isNotEmpty()) ActivityResumeActions(page, actions)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActivityFilters(
    all: List<WalletActivityRecord>, filter: ActivityFilter, hasSolana: Boolean, select: (ActivityFilter) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val counts = all.groupingBy { it.type.chain }.eachCount()
    val options = if (hasSolana) ActivityFilter.entries else listOf(ActivityFilter.Zcash)
    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { option ->
            val selected = option == filter || !hasSolana
            val count = if (option == ActivityFilter.All) all.size else counts[option] ?: 0
            val action = if (hasSolana) Modifier.selectable(selected, role = Role.Tab) { select(option) } else Modifier
            Surface(shape = RoundedCornerShape(24.dp),
                color = if (selected) scheme.primary else scheme.surface,
                contentColor = if (selected) scheme.onPrimary else scheme.onSurface,
                border = BorderStroke(1.dp, if (selected) scheme.primary else scheme.outlineVariant),
            ) {
                Row(action.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(option.label, style = MaterialTheme.typography.labelLarge)
                    Surface(shape = RoundedCornerShape(12.dp),
                        color = if (selected) scheme.onPrimary.copy(alpha = 0.13f) else scheme.surfaceContainerHigh,
                        contentColor = if (selected) scheme.onPrimary else scheme.onSurfaceVariant) {
                        Text(count.toString(), style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                .semantics { contentDescription = activityCount(count) })
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActivityToolbar(
    page: WalletPage, rows: List<WalletActivityRecord>, filter: ActivityFilter, export: ActivityExportPhase, incomplete: Boolean,
    save: (List<WalletActivityRecord>) -> Unit,
) {
    var about by remember(page.walletGroup) { mutableStateOf(false) }
    val count = if (filter == ActivityFilter.All) activityCount(rows.size)
        else "${rows.size} ${filter.label} ${if (rows.size == 1) "record" else "records"}"
    val summary = when {
        !incomplete -> count
        rows.isEmpty() -> "History not fully read"
        else -> "$count shown · history incomplete"
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.heightIn(min = 48.dp).padding(end = 4.dp), contentAlignment = Alignment.CenterStart) {
            if (incomplete) StatusText(summary) else QuietText(summary)
        }
        val saving = export == ActivityExportPhase.Picking || export == ActivityExportPhase.Writing
        WalletAction("Export CSV", Modifier.wrapContentWidth(), primary = false,
            enabled = page.walletGroup != null && rows.isNotEmpty() && !saving, contentPadding = activityButtonPadding) {
            save(rows)
        }
        TextButton(onClick = { about = !about }, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text(if (about) "Hide details" else "About")
        }
    }
    if (about) WalletPanel {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("About this history", style = MaterialTheme.typography.titleMedium)
            QuietText("Activity combines recorded proposals and receipts for this wallet. Public Solana activity covers wallet sends. Private Solana deposits shown here were made on this device.")
            QuietText("Shielded Zcash debits include the network fee. Proposed amounts show what the payment requested.")
            if (rows.any { it.type == ActivityType.ZcashPendingReceipt }) {
                QuietText("Incoming previews show what the chain service has reported before a transaction reaches a block.")
            }
            QuietText("The CSV includes the current filter and the dates, networks, directions, amounts and statuses shown in Activity.")
        }
    }
}

@Composable
internal fun ActivityExportStatus(phase: ActivityExportPhase, dismiss: () -> Unit) {
    val message = phase.message ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).padding(vertical = 8.dp)) { StatusText(message) }
            if (phase != ActivityExportPhase.Writing) TextButton(onClick = dismiss) { Text("Dismiss") }
        }
    }
}

@Composable
private fun ActivityHealth(
    page: WalletPage, zcash: Boolean, publicSolana: Boolean, privateSolana: Boolean, refresh: () -> Unit,
) {
    if (zcash) StatusText(if (page.connectionError == null) "Reading Zcash history…"
        else "Zcash history could not be updated.")
    if (publicSolana) StatusText(if (page.solanaPaymentError == null && page.connectionError == null)
        "Reading public Solana activity…" else "Public Solana history may be incomplete.")
    if (privateSolana) StatusText(if (page.connectionError == null && page.privateSolanaApprovalError == null)
        "Reading private Solana activity…" else "Private Solana history may be incomplete.")
    val failed = page.connectionError != null || publicSolana && page.solanaPaymentError != null ||
        privateSolana && page.privateSolanaApprovalError != null
    if ((zcash || publicSolana || privateSolana) && failed) {
        WalletAction("Try again", Modifier.wrapContentWidth(), primary = false, enabled = !page.busy,
            contentPadding = activityButtonPadding, action = refresh)
    }
}

@Composable
private fun EmptyActivity(noHistory: Boolean, filter: ActivityFilter, actions: WalletActivityActions) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Glyph(R.drawable.zigs_activity, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (noHistory) "No payments yet" else "No ${filter.label} activity",
                style = MaterialTheme.typography.titleMedium)
            if (noHistory) QuietText("Payments you send and receive will appear here.")
            WalletAction(if (noHistory) "Receive" else "Clear filter", Modifier.wrapContentWidth(),
                primary = false, contentPadding = activityButtonPadding) {
                if (noHistory) actions.receive() else actions.select(ActivityFilter.All)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActivityResumeActions(page: WalletPage, actions: WalletActivityActions) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        WalletAction("Continue payment approvals", Modifier.wrapContentWidth(), primary = false,
            enabled = !page.busy, contentPadding = activityButtonPadding, action = actions.approvals)
        if (page.publicSolana?.identity != null) WalletAction("View public Solana sends", Modifier.wrapContentWidth(),
            primary = false, enabled = !page.busy, contentPadding = activityButtonPadding, action = actions.solana)
        if (page.rules.network == WalletNetwork.Mainnet && !page.pairedZcash) WalletAction("Resume saved swaps", Modifier.wrapContentWidth(),
            primary = false, enabled = !page.busy, contentPadding = activityButtonPadding, action = actions.swaps)
    }
}

private val activityButtonPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)

@Composable
internal fun ActivityLedgerRow(record: WalletActivityRecord, enabled: Boolean, open: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    val icon = when (record.type) {
        ActivityType.ZcashReceipt, ActivityType.ZcashPendingReceipt, ActivityType.SolanaDeposit -> R.drawable.zigs_receive
        ActivityType.ZcashMove, ActivityType.ZcashPublicMove, ActivityType.SolanaMove,
        ActivityType.PrivateSolanaMove, ActivityType.PrivateSolanaMoveProposal -> R.drawable.zigs_swap
        else -> R.drawable.zigs_send
    }
    Surface(onClick = open, enabled = enabled, color = palette.surface) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Surface(shape = RoundedCornerShape(10.dp), color = palette.surfaceVariant) {
                Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) { Glyph(icon) }
            }
            BoxWithConstraints(Modifier.weight(1f)) {
                if (maxWidth >= 224.dp && LocalDensity.current.fontScale <= 1.15f) {
                    val valueWidth = maxWidth * 0.52f
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) { ActivityEntryTitle(record) }
                        Column(Modifier.widthIn(max = valueWidth), horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            ActivityEntryValue(record, TextAlign.End)
                        }
                    }
                } else Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ActivityEntryTitle(record)
                    ActivityEntryValue(record, TextAlign.Start)
                }
            }
            Glyph(R.drawable.zigs_chevronright, tint = palette.onSurfaceVariant)
        }
    }
}

@Composable
private fun ActivityEntryTitle(record: WalletActivityRecord) {
    Text(record.walletNote ?: record.title, style = MaterialTheme.typography.titleMedium)
    val transaction = record.title.takeIf { record.walletNote != null }
    val proposer = record.proposer?.let { "Proposed by device $it" }
    QuietText(listOfNotNull(transaction, record.network, proposer, record.block).joinToString(" · "))
}

@Composable
private fun ActivityEntryValue(record: WalletActivityRecord, alignment: TextAlign) {
    if (record.amount.isNotBlank()) {
        record.amountLabel?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall, textAlign = alignment) }
        Text(record.amount, style = MaterialTheme.typography.labelLarge, textAlign = alignment)
    }
    val palette = MaterialTheme.colorScheme
    val dark = palette.surface.luminance() < 0.5f
    val (ink, background) = when (activityOutcome(record.status)) {
        ActivityOutcome.Confirmed -> if (dark) Color(0xFF9CD9AE) to Color(0xFF24382C)
            else Color(0xFF2F674A) to Color(0xFFE6F2E9)
        ActivityOutcome.Unverified -> if (dark) Color(0xFFFFD18B) to Color(0xFF3B2D18)
            else Color(0xFF754B15) to Color(0xFFF9EBD3)
        ActivityOutcome.Failed -> palette.error to palette.error.copy(alpha = 0.10f)
        ActivityOutcome.Submitted -> palette.onSurface to palette.surfaceContainerHigh
        ActivityOutcome.Pending -> palette.onSurfaceVariant to palette.surfaceContainer
    }
    Surface(shape = RoundedCornerShape(12.dp), color = background, contentColor = ink) {
        Text(record.status, Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall, textAlign = alignment)
    }
}

@Composable
internal fun ZcashReceiptDetail(item: ReceivedPayment, network: WalletNetwork, walletUsesTor: Boolean = false) {
    ScreenTitle("Received ZEC", network.label)
    StatusText(receivedStatus(item))
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Amount", formatZec(item.amount))
            WalletFact("Block", item.height.toString())
            item.estimatedAt?.let {
                val day = Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate()
                WalletFact("Estimated date", day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)))
            }
            item.memos.forEach { memo ->
                Text("Memo", style = MaterialTheme.typography.labelLarge)
                ExactText(memo ?: "Memo is not text")
            }
            if (item.memoPending) QuietText("A memo has not been read for this receipt.")
            TransactionReceipt(item.txid, TransactionExplorer.zcash(network), walletUsesTor)
        }
    }
}

@Composable
internal fun ZcashPendingReceiptDetail(item: PendingZcashReceipt, network: WalletNetwork) {
    ScreenTitle("Receiving ZEC", network.label)
    PaymentReviewStatus("Not in a block yet", "The chain service reported an incoming payment. Check Activity for confirmation.")
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Preview amount", formatZec(item.amount))
            TransactionReceipt(item.txId)
        }
    }
}

@Composable
internal fun SolanaActivityDetail(
    payment: SolanaPaymentRow, page: WalletPage, review: () -> Unit, check: () -> Unit, retry: () -> Unit,
    modal: SolanaReviewModal? = null,
) {
    val result = page.solanaResult?.takeIf { it.txId == payment.txId }
    val status = if (payment.status in setOf("Confirmed on chain", "Failed on chain")) payment.status
        else result?.status ?: payment.status
    val canAct = page.publicSolana?.identity != null
    val actions = buildList {
        if (payment.canReview) add(SolanaReviewAction("Review payment", review, enabled = canAct))
        if (payment.canCheck) add(SolanaReviewAction("Check transaction", check, enabled = canAct))
        if (payment.canRetry) add(SolanaReviewAction("Retry same transaction", retry, primary = false, enabled = canAct))
    }
    val shield = payment.kind == SolanaPaymentKind.Shield
    val network = SolanaSetupMode.privateMode(page.rules.network).networkLabel
    SolanaReviewSurface(payment.title, page, network, modal, actions, error = page.error) {
        PaymentReviewStatus(status)
        SolanaReviewAmount("Amount", payment.amount, if (shield) {
            "This move funds the private balance of ${page.walletName}."
        } else "The recipient address and amount are public on chain.")
        SolanaReviewRecipient(if (shield) "Private balance owner" else "Recipient", payment.recipient)
        WalletPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                WalletFact("Proposed by", "Device ${payment.proposer}")
                payment.approvals?.let { QuietText(solanaApprovalCount(it, page.rules.approvals)) }
                payment.slot?.let { WalletFact("Block slot", it.toString()) }
                payment.txId?.let { TransactionReceipt(it, TransactionExplorer.SolanaMainnet, busy = page.busy) }
            }
        }
    }
}
