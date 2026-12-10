package app.zigs.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontFamily

internal data class ZecApprovalHandoff(val group: String, val rules: WalletRules, val review: PaymentReview)

internal class ApprovalActions(
    private val openZcash: (String) -> Unit,
    private val openSolanaReview: (String) -> Unit,
    private val openSolanaActivity: (String) -> Unit,
    private val openPublicZec: (PublicZecKind) -> Unit,
    private val openPrivateSolana: (String) -> Unit,
    val refresh: () -> Unit,
    val showActivity: () -> Unit,
) {
    fun open(target: ApprovalTarget) = when (target) {
        is ApprovalTarget.ShieldedZec -> openZcash(target.id)
        is ApprovalTarget.PublicZec -> openPublicZec(target.kind)
        is ApprovalTarget.PublicSolana -> if (target.review) openSolanaReview(target.id) else openSolanaActivity(target.id)
        is ApprovalTarget.PrivateSolana -> openPrivateSolana(target.id)
    }
}

@Composable
internal fun WalletApprovals(page: WalletPage, actions: ApprovalActions, dismissZecHandoff: (ZecApprovalHandoff) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) { ScreenTitle("Approvals") }
        TextButton(onClick = actions.refresh, enabled = !page.busy) { Text("Refresh") }
    }
    val inbox = page.approvalInbox()
    val notices = page.approvalReadNotices()
    val handoff = page.zecApprovalHandoff?.takeIf { it.group == page.walletGroup && it.rules == page.rules }
    val payment = handoff?.let { shown -> page.payments.firstOrNull { it.review.id == shown.review.id } }
    val highlighted = handoff?.takeIf { payment?.review == it.review }?.let { shown ->
        inbox.values.asSequence().flatten().firstOrNull { it.target == ApprovalTarget.ShieldedZec(shown.review.id) }
    }
    val groups = if (highlighted == null) inbox else inbox.mapValues { (_, rows) -> rows.filterNot { it == highlighted } }
        .filterValues { it.isNotEmpty() }
    val hasQueue = inbox.isNotEmpty()
    val queue: @Composable () -> Unit = {
        handoff?.let { shown ->
            ZecApprovalHandoffCard(page, shown, payment, highlighted, actions) { dismissZecHandoff(shown) }
        }
        ApprovalGroups(groups, notices, page.busy, actions, showEmpty = handoff == null)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 700.dp
        if (wide) {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(2f), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    queue()
                }
                if (hasQueue) SharedApprovalControl(page, Modifier.weight(1f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                queue()
                if (hasQueue) SharedApprovalControl(page, Modifier.fillMaxWidth())
            }
        }
    }
    WalletPanel(Modifier.fillMaxWidth()) {
        PaymentListRow("View activity", "Previous payments and their outcomes", open = actions.showActivity)
    }
}

@Composable
private fun ApprovalGroups(
    groups: Map<ApprovalGroup, List<ApprovalItem>>, notices: List<String>, busy: Boolean, actions: ApprovalActions,
    showEmpty: Boolean,
) {
    ApprovalGroup.entries.forEach { group ->
        val items = groups[group] ?: return@forEach
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(group.title, Modifier.weight(1f, fill = false).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                ApprovalPill(items.size.toString())
            }
            items.forEach { item -> ApprovalCard(item, busy) { actions.open(item.target) } }
        }
    }
    if (notices.isNotEmpty() || showEmpty && groups.isEmpty()) {
        WalletPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (notices.isEmpty()) Text("No payments waiting for approval", style = MaterialTheme.typography.titleMedium)
                else notices.forEach { StatusText(it) }
            }
        }
    }
}

@Composable
private fun ZecApprovalHandoffCard(page: WalletPage, handoff: ZecApprovalHandoff, payment: PaymentState?,
    highlighted: ApprovalItem?, actions: ApprovalActions, dismiss: () -> Unit,
) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Glyph(R.drawable.zigs_send, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Payment from review", Modifier.weight(1f).semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                }, style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = dismiss) { Glyph(R.drawable.zigs_close, "Dismiss payment highlight") }
            }
            if (highlighted != null) {
                Surface(onClick = { actions.open(highlighted.target) }, enabled = !page.busy,
                    modifier = Modifier.fillMaxWidth().semantics { role = Role.Button },
                    shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ZecApprovalHandoffTerms(handoff.review, page.walletName, page.rules.network.label, "Leaves the wallet")
                        ApprovalPill("${page.rules.approvals} of ${page.rules.devices} required")
                        StatusText(highlighted.status)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(highlighted.action, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                            Glyph(R.drawable.zigs_chevronright, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else if (payment == null) {
                StatusText(if (page.connectionError == null) "Waiting for the wallet to read the recorded proposal."
                    else "The wallet record could not be read. Refresh Approvals to check again.")
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ZecApprovalHandoffTerms(handoff.review, page.walletName, page.rules.network.label, "Reviewed total")
                    }
                }
            } else {
                StatusText(if (payment.review == handoff.review) "This payment is outside the current approval queue."
                    else "The recorded payment differs from the review. Check its details in Activity.")
                TextButton(onClick = actions.showActivity, enabled = !page.busy) { Text("Open Activity") }
            }
        }
    }
}

@Composable
private fun ZecApprovalHandoffTerms(review: PaymentReview, wallet: String, network: String, totalLabel: String) {
    QuietText("$wallet · $network")
    QuietText(totalLabel)
    Text(formatZec(review.amount + review.fee), style = MaterialTheme.typography.headlineSmall)
    ReviewLine("Network fee", formatZec(review.fee))
    HorizontalDivider()
    val recipient = review.recipients.singleOrNull()
    if (recipient == null) QuietText("${review.recipients.size} recipients")
    else {
        ReviewLine("Recipient", formatZec(recipient.amount))
        Text(recipient.to, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ApprovalCard(item: ApprovalItem, busy: Boolean, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = open, enabled = !busy, modifier = Modifier.fillMaxWidth().semantics { role = Role.Button },
        color = colors.surface, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val context = listOfNotNull(item.network, item.proposer?.let { "Device $it" },
                item.createdAt?.let(::businessDate)).joinToString(" · ")
            Text(context, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(item.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Glyph(R.drawable.zigs_chevronright, tint = colors.onSurfaceVariant)
            }
            item.amount?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (item.status != item.group.title) ApprovalPill(item.status, item.group == ApprovalGroup.Attention)
                item.approvals?.let { ApprovalPill(it) }
                if (item.unread > 0) ApprovalPill(unreadMessagesLabel(item.unread))
            }
            Text(item.action, style = MaterialTheme.typography.labelLarge,
                color = if (busy) colors.onSurfaceVariant else colors.primary)
        }
    }
}

@Composable
private fun ApprovalPill(text: String, attention: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(50),
        color = if (attention) colors.tertiaryContainer else colors.surfaceContainerHigh,
        contentColor = if (attention) colors.onTertiaryContainer else colors.onSurfaceVariant) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun SharedApprovalControl(page: WalletPage, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val knownRoster = page.security?.takeIf { it.rosterKnown }?.signers
    WalletPanel(modifier) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Shared control", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() })
            Surface(shape = RoundedCornerShape(12.dp), color = colors.surfaceContainerHigh) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("${page.rules.approvals} / ${page.rules.devices}",
                        style = MaterialTheme.typography.headlineSmall)
                    QuietText("Required approvals")
                }
            }
            knownRoster?.forEach { signer ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(shape = RoundedCornerShape(9.dp), color = colors.surfaceContainerHigh) {
                        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                            Text(signer.seat.toString(), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(signer.label, style = MaterialTheme.typography.bodyMedium)
                        if (signer.here) QuietText("This device")
                    }
                }
            }
            if (knownRoster == null) page.walletSigningSeat?.let { QuietText("This device is device $it.") }
        }
    }
}
