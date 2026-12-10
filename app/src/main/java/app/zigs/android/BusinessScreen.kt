package app.zigs.android

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
internal fun BusinessScreen(
    page: WalletPage,
    wallet: WalletViewModel,
    invitation: String,
    changeInvitation: (String) -> Unit,
    protect: () -> Unit,
    restore: () -> Unit,
    backup: () -> Unit,
    enterprise: () -> Unit,
    refresh: () -> Unit,
    scrollToTop: suspend () -> Unit = {},
    createWallet: (() -> Unit)? = null,
) {
    val workspace = page.business
    val current = workspace?.snapshot
    if (current == null) {
        ScreenTitle("Business", "Treasury and team access for shared wallets.")
        BusinessAccess(page, wallet, invitation, changeInvitation, protect, restore, refresh)
        WalletAction("Business banking & API", enabled = !page.busy, primary = false, action = enterprise)
        return
    }

    ScreenTitle(current.label, workspace.section.label)
    workspace.notice?.let { StatusText(it) }
    if (workspace.section == BusinessSection.Billing && current.member.canManage && workspace.billing != null) {
        key(current.id) {
            BusinessBillingScreen(current, workspace.billing, page.busy,
                wallet::requestBusinessInvoice, wallet::openBusinessInvoice,
                wallet::checkBusinessInvoice, wallet::cancelBusinessRenewal)
        }
        WalletAction("Refresh subscription status", enabled = !page.busy, primary = false, action = refresh)
        WalletAction("Back to Business overview", enabled = !page.busy, primary = false) {
            wallet.selectBusinessSection(BusinessSection.Overview)
        }
        return
    }
    if (workspace.known.size > 1) {
        BusinessChoices("Switch workspace", workspace.known.entries.map { it.key to it.value },
            current.id, page.busy, wallet::selectBusiness)
    }
    val sections = BusinessSection.entries.filter { section ->
        if (section.duty == null) current.canOpen(section, workspace.walletId)
        else current.wallets.any { current.canOpen(section, it.id) }
    }
    BusinessChoices("Workspace", sections.map { it to it.label }, workspace.section,
        page.busy) { wallet.selectBusinessSection(it) }
    when (workspace.section) {
        BusinessSection.Overview -> {
            BusinessSubscription(current)
            if (current.member.canManage && createWallet != null) {
                val pendingWallet = page.wallets.firstOrNull { saved ->
                    saved.businessCreation?.let { it.scope == current.id && it.origin == workspace.origin && !it.attached } == true
                }
                if (pendingWallet != null) {
                    BusinessPanel("Business setup pending") {
                        QuietText(pendingWallet.name)
                        WalletAction("Resume Business wallet setup", enabled = !page.busy) { wallet.openSaved(pendingWallet.id) }
                    }
                } else if (current.active() && current.walletCount < current.walletLimit) {
                    WalletAction("Create Business wallet", enabled = !page.busy, action = createWallet)
                } else if (!current.active()) {
                    QuietText("An active Business Pro plan includes up to ten wallets.")
                } else {
                    StatusText("All Business wallet slots are in use.")
                }
            }
            BusinessTreasuryScreen(workspace.treasury, current, page.busy, wallet::openTreasuryBusinessBatch)
            JoinBusinessAccess(page, wallet, invitation, changeInvitation, protect)
            WalletAction("Restore Business access", enabled = !page.busy, primary = false, action = restore)
            WalletAction("Back up Business access", enabled = !page.busy, primary = false, action = backup)
            WalletAction("Business banking & API", enabled = !page.busy, primary = false, action = enterprise)
        }
        BusinessSection.Treasury -> {
            BusinessTreasuryScreen(workspace.treasury, current, page.busy, wallet::openTreasuryBusinessBatch)
            BusinessTorAccessPanel(current.id, page.busy, wallet::businessTorReaderOffered, wallet::businessTorAccessRequest)
        }
        BusinessSection.Team -> if (current.member.canManage && workspace.team != null) {
            key(current.id) { BusinessTeamScreen(page, workspace, current, wallet) }
        } else StatusText("Team access requires a Business admin.")
        BusinessSection.Support -> key(current.id) { BusinessSupport(workspace, current, page.busy, wallet::sendBusinessSupport) }
        BusinessSection.Billing -> StatusText("Billing requires a Business admin.")
        BusinessSection.Accounting -> BusinessAccountingScreen(workspace, current, page.busy, wallet)
        BusinessSection.Recipients -> BusinessRecipientsScreen(workspace, current, page.busy, wallet, scrollToTop)
        BusinessSection.Payouts, BusinessSection.Payroll -> BusinessBatchesScreen(page, workspace, current, wallet, scrollToTop)
        BusinessSection.Expenses -> BusinessExpensesScreen(page, workspace, current, wallet, scrollToTop)
    }
    WalletAction("Refresh workspace", enabled = !page.busy, primary = false, action = refresh)
}

@Composable
private fun BusinessAccess(
    page: WalletPage,
    wallet: WalletViewModel,
    invitation: String,
    changeInvitation: (String) -> Unit,
    protect: () -> Unit,
    restore: () -> Unit,
    refresh: () -> Unit,
) {
    val workspace = page.business
    val pending = workspace?.pendingCreation
    var name by remember { mutableStateOf("") }
    val enabled = workspace?.available == true && !page.busy
    workspace?.notice?.let { StatusText(it) }
    when {
        workspace?.unavailable == true -> StatusText("Verified Business access is currently unavailable.")
        page.busy -> StatusText("Checking Business access…")
    }
    BusinessPanel("Business wallet · Pro plan") {
        WalletFact("Price", "1 SOL per business per month")
        WalletFact("Wallet slots", "10")
        WalletFact("Team members", "Unlimited")
    }
    BusinessPanel("Example treasury") {
        WalletFact("Operating balance", "120.50 USDC")
        WalletFact("Approvals", "2 pending")
        QuietText("Example data. Your wallet balances appear after access is verified.")
    }
    BusinessPanel("Business tools") {
        QuietText("Treasury, team permissions, recipients, payouts, payroll, expenses, and accounting.")
    }
    if (workspace?.available == true) {
        if (!page.setupProtectionReady) {
            WalletAction("Set up Business access", enabled = enabled, action = protect)
        } else {
            WalletField(pending?.label ?: name, { name = it }, "Business name", page.busy || pending != null)
            WalletAction(if (pending == null) "Create Business workspace" else "Resume Business setup",
                enabled = enabled && (pending != null || name.trim().length in 1..80)) {
                wallet.createBusiness(pending?.label ?: name)
            }
            BusinessInviteField(page.busy, invitation, changeInvitation, wallet::acceptBusinessInvite)
        }
    }
    WalletAction("Restore Business access", enabled = !page.busy, primary = false, action = restore)
    WalletAction("Check Business access", enabled = !page.busy, primary = false, action = refresh)
}

@Composable
private fun JoinBusinessAccess(page: WalletPage, wallet: WalletViewModel, link: String, change: (String) -> Unit,
    protect: () -> Unit) {
    var joining by remember { mutableStateOf(link.isNotBlank()) }
    if (!joining) WalletAction("Join another Business", enabled = !page.busy, primary = false) {
        if (page.setupProtectionReady) joining = true else protect()
    }
    else BusinessInviteField(page.busy, link, change, wallet::acceptBusinessInvite)
}

@Composable
private fun BusinessInviteField(busy: Boolean, link: String, change: (String) -> Unit, accept: (String) -> Unit) {
    WalletField(link, change, "Business invitation link", busy, KeyboardType.Uri, secret = true)
    WalletAction("Accept Business invitation", enabled = !busy && link.isNotBlank(), primary = false) { accept(link) }
}

@Composable
internal fun BusinessSubscription(scope: BusinessSnapshot) {
    BusinessPanel("Business access") {
        WalletFact("Your role", scope.member.role.label)
        WalletFact("Pro plan", when {
            scope.active() && scope.cancelAtPeriodEnd -> "Active · renewal cancelled"
            scope.active() -> "Active"
            scope.subscription == "expired" -> "Expired"
            else -> "Inactive"
        })
        WalletFact("Wallet slots", "${scope.walletCount} of ${scope.walletLimit}")
        scope.periodEnd?.takeIf { it > 0 }?.let {
            WalletFact(if (scope.cancelAtPeriodEnd) "Access until" else "Current period ends", businessDate(it))
        }
    }
}

@Composable
internal fun BusinessTreasuryScreen(treasury: BusinessTreasury?, scope: BusinessSnapshot, busy: Boolean,
    openBatch: (String, BusinessPendingReview) -> Unit,
) {
    if (treasury == null || treasury.wallets.isEmpty()) {
        StatusText(if (scope.wallets.isEmpty()) "No wallets assigned to this membership."
            else "No treasury balances are available for your wallet duties.")
        return
    }
    BusinessPanel("Treasury balances") {
        val totals = treasury.totals
        totals.forEach { balance -> balance.amount?.let { WalletFact(balance.asset.symbol, balance.asset.format(it)) } }
        if (totals.isEmpty()) QuietText("Current balances are unavailable.")
        if (treasury.wallets.any { row -> row.balances.any { it.status != "current" } }) {
            QuietText("Totals include current balances only.")
        }
        treasury.asOf?.let { WalletFact("Updated", businessDate(it)) }
    }
    treasury.wallets.forEach { row ->
        BusinessPanel(row.wallet.label) {
            row.balances.forEach { balance ->
                WalletFact(balance.asset.symbol, balance.amount?.let(balance.asset::format) ?: when (balance.status) {
                    "stale" -> "Balance out of date"
                    else -> "Balance unavailable"
                })
            }
            if (row.pending.isEmpty()) QuietText("No pending approvals for your wallet duties.")
            row.pending.forEach { pending ->
                HorizontalDivider()
                val payroll = pending.kind == BusinessBatchKind.Payroll
                WalletFact(if (payroll) "Payroll" else "Payout", businessStatus(pending.status))
                pending.amounts.forEach { WalletFact("Amount", it) }
                if (scope.canOpen(pending.section, row.wallet.id)) {
                    WalletAction(if (payroll) "Open pay run" else "Open payout details", enabled = !busy, primary = false) {
                        openBatch(row.wallet.id, pending)
                    }
                }
            }
        }
    }
}

@Composable
private fun BusinessTeamScreen(page: WalletPage, workspace: BusinessPage, scope: BusinessSnapshot, wallet: WalletViewModel) {
    val team = checkNotNull(workspace.team)
    var draft by remember(workspace.pendingInvite) { mutableStateOf(workspace.pendingInvite) }
    val context = LocalContext.current
    page.businessShare?.let { share ->
        BusinessPanel("Invitation ready") {
            QuietText("Share this link with the person you’re inviting. The link gives access to the selected Business duties.")
            WalletAction("Share invitation", enabled = !page.busy) {
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, share.link)
                context.startActivity(Intent.createChooser(intent, "Share Business invitation"))
            }
            WalletAction("Done", enabled = !page.busy, primary = false, action = wallet::clearBusinessShare)
        }
    }
    if (draft == null && page.businessShare == null) {
        WalletAction("Invite a teammate", enabled = !page.busy) { draft = BusinessMemberDraft() }
    }
    draft?.let { item ->
        BusinessMemberForm(item, workspace.pendingInvite != null, scope, page.busy,
            { draft = it }, {
                wallet.saveBusinessMember(item)
                draft = null
            }, { draft = null })
    }
    team.members.forEach { member ->
        BusinessPanel(member.label) {
            WalletFact("Role", member.role.label)
            WalletFact("Access", businessStatus(member.status))
            WalletFact("Wallets", member.grants.count { it.value.isNotEmpty() }.toString())
            if (member.accepted) {
                WalletAction("Edit duties", enabled = !page.busy && workspace.pendingInvite == null, primary = false) {
                    draft = BusinessMemberDraft(member.label, member.role, member.grants, member)
                }
                if (member.id != scope.member.id) BusinessConfirm("Revoke Business access",
                    "Revoke ${member.label}’s access to this Business workspace?", page.busy) {
                    wallet.revokeBusinessMember(member)
                }
            }
        }
    }
    team.invites.filter { it.status == "pending" }.forEach { invite ->
        BusinessPanel(invite.label) {
            WalletFact("Invitation", "Pending")
            WalletFact("Role", invite.role.label)
            invite.expiresAt?.let { WalletFact("Expires", businessDate(it)) }
            BusinessConfirm("Revoke invitation", "Revoke the invitation for ${invite.label}?", page.busy) {
                wallet.revokeBusinessInvitation(invite)
            }
        }
    }
    if (team.memberCursor != null || team.inviteCursor != null) {
        WalletAction("Load more team members and invitations", enabled = !page.busy, primary = false,
            action = wallet::loadMoreBusinessTeam)
    }
}

@Composable
private fun BusinessMemberForm(
    draft: BusinessMemberDraft, pending: Boolean, scope: BusinessSnapshot, busy: Boolean,
    change: (BusinessMemberDraft) -> Unit, save: () -> Unit, cancel: () -> Unit,
) {
    BusinessPanel(when {
        pending -> "Resume invitation"
        draft.member != null -> "Edit wallet duties"
        else -> "Invite a teammate"
    }) {
        WalletField(draft.label, { change(draft.copy(label = it)) }, "Member label", busy || pending)
        BusinessChoices("Role", BusinessRole.entries.map { it to it.label }, draft.role, busy || pending) {
            change(draft.changeRole(it))
        }
        scope.wallets.forEach { wallet ->
            Text(wallet.label, style = MaterialTheme.typography.titleSmall)
            val chosen = draft.grants[wallet.id].orEmpty()
            BusinessDuty.entries.filter(draft.role::allows).forEach { duty ->
                BusinessCheck(duty.label, duty in chosen, !busy && !pending) { checked ->
                    val duties = if (checked) chosen + duty else chosen - duty
                    val grants = if (duties.isEmpty()) draft.grants - wallet.id else draft.grants + (wallet.id to duties)
                    change(draft.copy(grants = grants))
                }
            }
        }
        WalletAction(if (draft.member == null) "Create invitation" else "Save wallet duties",
            enabled = !busy && draft.label.trim().length in 1..80, action = save)
        if (!pending) WalletAction("Cancel", enabled = !busy, primary = false, action = cancel)
    }
}

@Composable
private fun BusinessSupport(workspace: BusinessPage, scope: BusinessSnapshot, busy: Boolean,
    send: (BusinessSupportRequest) -> Unit) {
    val selected = scope.wallets.firstOrNull { it.id == workspace.walletId && scope.member.can(it.id, BusinessDuty.Treasury) }
    var message by remember { mutableStateOf("") }
    var includeWallet by remember(selected?.id) { mutableStateOf(false) }
    var reviewed by remember(selected?.id) { mutableStateOf(false) }
    var submitted by remember { mutableStateOf<BusinessSupportRequest?>(null) }
    val request = submitted
    val reference = workspace.supportReference.takeIf { it == request?.id }
    BusinessPanel("Business support") {
        QuietText("Send a message to the authenticated Zigs support inbox. You can include a wallet reference.")
        if (reference != null) {
            StatusText("Support request received.")
            ExactText(reference)
            WalletAction("Start another request", enabled = !busy, primary = false) {
                submitted = null
                message = ""
                reviewed = false
                includeWallet = false
            }
        } else {
            OutlinedTextField(message, {
                if (it.length <= 4000) {
                    message = it
                    reviewed = false
                }
            }, modifier = Modifier.fillMaxWidth(), enabled = !busy && request == null,
                label = { Text("Message") }, minLines = 4, maxLines = 8)
            if (selected != null) BusinessCheck("Include the reference for ${selected.label}", includeWallet,
                !busy && request == null) {
                includeWallet = it
                reviewed = false
            }
            QuietText(if (includeWallet) "Context to share includes the message and wallet reference."
                else "Context to share includes the message only.")
            BusinessCheck("I reviewed the message and selected context", reviewed, !busy && request == null) { reviewed = it }
            WalletAction(if (request == null) "Send support request" else "Retry the same request",
                enabled = !busy && message.isNotBlank() && reviewed) {
                val next = request ?: BusinessSupportRequest(randomBytes(16).hex(), message, selected?.id?.takeIf { includeWallet })
                submitted = next
                send(next)
            }
            if (request != null) WalletAction("Edit a new request", enabled = !busy, primary = false) {
                submitted = null
                reviewed = false
            }
        }
    }
}

@Composable
private fun BusinessCheck(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Checkbox,
        onValueChange = change).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun EnterpriseScreen() {
    ScreenTitle("Business", "Treasury controls, banking, company cards, and API for teams.")
    BusinessPanel("Business banking & API") {
        QuietText("Contact Zigs to discuss access for your organisation.")
        listOf("Custom wallet limits", "Advanced roles", "Approval policies", "Accounting integrations",
            "Onboarding support", "Service agreements").forEach { QuietText(it) }
    }
    EnterpriseContact("Contact sales", "Zigs Business access")
}

@Composable
private fun EnterpriseContact(label: String, subject: String) {
    val context = LocalContext.current
    var unavailable by remember { mutableStateOf(false) }
    WalletAction(label, primary = false) {
        val email = Uri.parse("mailto:contact@zigs.app?subject=" + Uri.encode(subject))
        unavailable = runCatching { context.startActivity(Intent(Intent.ACTION_SENDTO, email)) }.isFailure
    }
    if (unavailable) StatusText("Open your email app and contact contact@zigs.app.")
}

@Composable
internal fun BusinessConfirm(label: String, details: String, busy: Boolean, action: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    WalletAction(label, enabled = !busy, primary = false) { confirm = true }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(label) }, text = { Text(details) },
        confirmButton = { TextButton(onClick = { confirm = false; action() }, enabled = !busy) { Text(label) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep current settings") } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> BusinessChoices(label: String, options: List<Pair<T, String>>, selected: T?, busy: Boolean, choose: (T) -> Unit) {
    if (options.isEmpty()) return
    BusinessPanel(label) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, title) ->
                FilterChip(value == selected, { if (value != selected) choose(value) }, { Text(title) }, enabled = !busy)
            }
        }
    }
}

@Composable
internal fun BusinessPanel(title: String, content: @Composable () -> Unit) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

internal fun businessDate(millis: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    .format(Date(millis))

internal fun businessStatus(status: String) = when (status) {
    "approval-pending" -> "Pending approval"
    "partial" -> "Partially completed"
    else -> status.replace('-', ' ').replaceFirstChar { it.uppercase() }
}
