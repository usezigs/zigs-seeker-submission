package app.zigs.android

import java.math.BigInteger
import org.json.JSONArray
import okhttp3.Request
import org.json.JSONObject

internal enum class BusinessDuty(val wire: String, val label: String) {
    Treasury("treasury.read", "View balances and pending approvals"),
    Recipients("recipients.read", "View trusted recipients"),
    ProposeRecipient("recipients.propose", "Propose recipient changes"),
    ApproveRecipient("recipients.approve", "Approve recipient changes"),
    Payouts("payouts.read", "View payout records"),
    PreparePayout("payouts.prepare", "Prepare payouts"),
    Payroll("payroll.read", "View private payroll"),
    PreparePayroll("payroll.prepare", "Prepare private payroll"),
    ReviewPayment("proposals.review", "Review payment proposals"),
    Schedules("schedules.manage", "Manage review schedules"),
    Expenses("expenses.read", "View expense claims"),
    SubmitExpense("expenses.submit", "Submit expense claims"),
    ReviewExpense("expenses.review", "Review expense claims"),
    Accounting("accounting.write", "Edit categories and references"),
    Export("exports.read", "Export accounting records"),
}

internal enum class BusinessRole(val wire: String, val label: String, private val duties: Set<BusinessDuty> = emptySet()) {
    Admin("admin", "Admin", BusinessDuty.entries.toSet()),
    Preparer("preparer", "Preparer", setOf(BusinessDuty.Treasury, BusinessDuty.Recipients, BusinessDuty.ProposeRecipient,
        BusinessDuty.Payouts, BusinessDuty.PreparePayout, BusinessDuty.Payroll, BusinessDuty.PreparePayroll,
        BusinessDuty.Schedules, BusinessDuty.Expenses, BusinessDuty.SubmitExpense)),
    Approver("approver", "Approver", setOf(BusinessDuty.Treasury, BusinessDuty.Recipients, BusinessDuty.ApproveRecipient,
        BusinessDuty.Payouts, BusinessDuty.Payroll, BusinessDuty.ReviewPayment, BusinessDuty.Expenses,
        BusinessDuty.SubmitExpense, BusinessDuty.ReviewExpense)),
    Bookkeeper("bookkeeper", "Bookkeeper", setOf(BusinessDuty.Treasury, BusinessDuty.Payouts, BusinessDuty.Expenses,
        BusinessDuty.SubmitExpense, BusinessDuty.Accounting, BusinessDuty.Export)),
    Member("member", "Member", setOf(BusinessDuty.Treasury, BusinessDuty.Recipients, BusinessDuty.Expenses,
        BusinessDuty.SubmitExpense));

    fun allows(duty: BusinessDuty): Boolean = duty in duties
    companion object {
        fun read(wire: String): BusinessRole = entries.first { it.wire == wire }
    }
}

internal enum class BusinessSection(val label: String, val duty: BusinessDuty? = null) {
    Overview("Business overview"), Treasury("Treasury"), Team("Team"),
    Recipients("Recipients", BusinessDuty.Recipients),
    Payouts("Payouts", BusinessDuty.Payouts), Payroll("Payroll", BusinessDuty.Payroll),
    Expenses("Expenses", BusinessDuty.Expenses), Accounting("Accounting", BusinessDuty.Export),
    Support("Support"), Billing("Billing"),
}

internal data class BusinessMember(
    val id: String, val business: String, val label: String, val role: BusinessRole, val status: String,
    val revision: Long, val grants: Map<String, Set<BusinessDuty>>,
) {
    val accepted get() = status == "accepted"
    val canManage get() = accepted && role == BusinessRole.Admin

    fun can(wallet: String, duty: BusinessDuty): Boolean = accepted && role.allows(duty) && duty in grants[wallet].orEmpty()

    companion object {
        fun read(value: JSONObject, business: String): BusinessMember {
            val id = value.getString("id")
            require(value.text("businessId") == business && businessKeyPattern.matches(id))
            val role = BusinessRole.read(value.getString("role"))
            val grants = value.getJSONObject("wallets")
            val duties = grants.keys().asSequence().associateWith { wallet ->
                require(walletIdPattern.matches(wallet))
                val rules = grants.getJSONArray(wallet).strings()
                BusinessDuty.entries.filter { it.wire in rules && role.allows(it) }.toSet()
            }
            return BusinessMember(id, business, value.caption("label", "Business member"), role,
                value.getString("status"), value.getLong("revision"), duties)
        }
    }
}

internal data class BusinessWallet(val id: String, val label: String)

internal data class BusinessSnapshot(
    val id: String, val label: String, val member: BusinessMember, val wallets: List<BusinessWallet>,
    val walletCount: Long, val walletLimit: Long, val subscription: String?, val periodEnd: Long?,
    val cancelAtPeriodEnd: Boolean, val billingReady: Boolean,
) {
    fun active(now: Long = nowMillis()) = subscription == "active" && (periodEnd ?: 0) > now

    fun canOpen(section: BusinessSection, wallet: String?): Boolean = when {
        section == BusinessSection.Team || section == BusinessSection.Billing -> member.canManage
        section == BusinessSection.Payroll -> wallet != null && wallets.any { it.id == wallet } &&
            member.can(wallet, BusinessDuty.Payroll) && member.can(wallet, BusinessDuty.Payouts)
        section.duty != null -> wallet != null && wallets.any { it.id == wallet } && member.can(wallet, section.duty)
        else -> member.accepted
    }

    companion object {
        fun read(value: JSONObject, id: String, actor: String): BusinessSnapshot {
            val business = value.getJSONObject("business")
            require(business.text("id") == id)
            val member = BusinessMember.read(value.getJSONObject("member"), id)
            require(member.accepted && member.id == actor)
            val wallets = value.getJSONArray("wallets").documents().mapNotNull { item ->
                val wallet = item.getString("id")
                require(walletIdPattern.matches(wallet))
                BusinessWallet(wallet, item.caption("label", "Business wallet")).takeIf { member.grants[wallet]?.isNotEmpty() == true }
            }.distinctBy { it.id }
            val subscription = business.optJSONObject("subscription")
            return BusinessSnapshot(id, business.caption("label", "Business"), member, wallets,
                business.getLong("walletCount"), business.getLong("walletLimit"), subscription?.text("status"),
                subscription?.whole("periodEnd"), subscription?.opt("cancelAtPeriodEnd") == true, value.opt("billingReady") == true)
        }
    }
}

internal data class BusinessBalance(val asset: SwapAsset, val amount: String?, val status: String)
internal data class BusinessSigningHandoff(val scope: String, val section: BusinessSection, val wallet: String,
    val batch: String, val kind: BusinessBatchKind, val row: String)
internal data class BusinessPendingReview(val id: String, val kind: BusinessBatchKind, val status: String, val amounts: List<String>) {
    val section get() = if (kind == BusinessBatchKind.Payroll) BusinessSection.Payroll else BusinessSection.Payouts
}
internal data class BusinessTreasuryWallet(val wallet: BusinessWallet, val balances: List<BusinessBalance>,
    val pending: List<BusinessPendingReview>)
internal data class BusinessTreasury(val wallets: List<BusinessTreasuryWallet>, val asOf: Long?) {
    val totals: List<BusinessBalance> get() = wallets.flatMap { it.balances }.filter { it.status == "current" && it.amount != null }
        .groupBy { it.asset }.map { (asset, amounts) ->
            val sum = amounts.fold(BigInteger.ZERO) { result, balance -> result + checkNotNull(balance.amount).toBigInteger() }
            BusinessBalance(asset, sum.toString(), "current")
        }

    companion object {
        fun read(value: JSONObject, snapshot: BusinessSnapshot): BusinessTreasury {
            val wallets = value.getJSONArray("wallets").documents().mapNotNull { row ->
                val wallet = snapshot.wallets.firstOrNull { it.id == row.text("id") } ?: return@mapNotNull null
                if (!snapshot.member.can(wallet.id, BusinessDuty.Treasury)) return@mapNotNull null
                val data = row.getJSONObject("balances")
                val balances = SwapAsset.entries.mapNotNull assetBalance@{ asset ->
                    val balance = data.optJSONObject(asset.symbol) ?: return@assetBalance null
                    val amount = balance.text("amountAtomic")?.takeIf(businessAtomic::matches)
                    val state = when (balance.text("status")) {
                        "current" -> if (amount != null) "current" else "unavailable"
                        "stale" -> "stale"
                        else -> "unavailable"
                    }
                    BusinessBalance(asset, amount.takeIf { state == "current" }, state)
                }
                val pending = row.getJSONArray("pending").documents()
                    .filter { it.text("kind") != "payroll" || snapshot.member.can(wallet.id, BusinessDuty.Payroll) }
                    .mapNotNull(::pendingReview)
                BusinessTreasuryWallet(wallet, balances, pending)
            }.distinctBy { it.wallet.id }
            return BusinessTreasury(wallets, value.whole("asOf"))
        }
    }
}

internal data class BusinessInviteRow(val id: String, val label: String, val role: BusinessRole, val status: String,
    val expiresAt: Long?)
internal data class BusinessTeam(val members: List<BusinessMember> = emptyList(), val invites: List<BusinessInviteRow> = emptyList(),
    val memberCursor: String? = null, val inviteCursor: String? = null)
internal data class BusinessMemberDraft(val label: String = "", val role: BusinessRole = BusinessRole.Bookkeeper,
    val grants: Map<String, Set<BusinessDuty>> = emptyMap(), val member: BusinessMember? = null) {
    fun changeRole(next: BusinessRole) = copy(role = next, grants = grants.mapValues { (_, value) -> value.filter(next::allows).toSet() })

    fun fields(scope: BusinessSnapshot): JSONObject {
        val name = label.trim()
        require(name.length in 1..80) { "Enter a member label up to 80 characters." }
        require(grants.keys.all { id -> scope.wallets.any { it.id == id } } && grants.values.flatten().all(role::allows)) {
            "Review the wallet duties allowed for this role."
        }
        val wallets = JSONObject()
        grants.forEach { (id, duties) -> wallets.put(id, JSONArray(duties.map { it.wire }.sorted())) }
        return doc("label" to name, "role" to role.wire, "wallets" to wallets)
    }
}

internal class BusinessShare(val link: String)
internal class BusinessSupportRequest(val id: String, val message: String, val walletId: String?)

internal data class BusinessPage(
    val origin: String, val available: Boolean? = null, val hasProfile: Boolean = false,
    val known: Map<String, String> = emptyMap(), val pendingCreation: BusinessCreation? = null,
    val snapshot: BusinessSnapshot? = null, val section: BusinessSection = BusinessSection.Overview,
    val walletId: String? = null, val treasury: BusinessTreasury? = null, val team: BusinessTeam? = null,
    val expenses: BusinessExpensePage? = null, val notice: String? = null, val unavailable: Boolean = false,
    val pendingInvite: BusinessMemberDraft? = null, val restored: Boolean = false, val supportReference: String? = null,
    val billing: BusinessBillingPage? = null,
    val accounting: BusinessAccountingPage? = null,
    val recipientBook: BusinessRecipientBook? = null,
    val batches: BusinessBatchPage? = null,
)

private val businessAtomic = Regex("0|[1-9][0-9]{0,38}")
private fun JSONArray.strings() = (0 until length()).mapNotNull { opt(it) as? String }
private fun JSONObject.caption(key: String, fallback: String) = text(key)?.trim()?.take(160)?.takeIf(String::isNotEmpty) ?: fallback

private fun amounts(value: JSONObject?): List<String> = SwapAsset.entries.mapNotNull { asset ->
    value?.text(asset.symbol)?.takeIf(businessAtomic::matches)?.let(asset::format)
}

private fun pendingReview(row: JSONObject): BusinessPendingReview? {
    val id = row.text("id")?.takeIf(businessIdPattern::matches) ?: return null
    val status = row.text("status")?.takeIf { it == "approval-pending" || it == "partial" } ?: return null
    val kind = when (row.text("kind")) {
        "payout" -> BusinessBatchKind.Payout
        "payroll" -> BusinessBatchKind.Payroll
        else -> return null
    }
    return BusinessPendingReview(id, kind, status, amounts(row.optJSONObject("totals")))
}

internal class BusinessWorkspace(
    val client: BusinessClient,
    private val loadProfile: () -> BusinessProfile?,
    private val saveProfile: (BusinessProfile) -> Unit,
) {
    private val billing = BusinessBilling(client, saveProfile)
    private val accounting = BusinessAccounting(client)
    private val recipients = BusinessRecipients(client, saveProfile)
    private val batches = BusinessBatchClient(client, saveProfile)
    private val schedules = BusinessScheduleClient(client, saveProfile)
    private val expenses = BusinessExpenseClient(client, saveProfile)

    suspend fun open(): BusinessPage {
        val initial = BusinessPage(client.origin)
        val profile = loadProfile()
        val available = client.available()
        val base = initial.copy(available = available, hasProfile = profile != null,
            pendingCreation = profile?.creation, unavailable = !available)
        if (!available || profile == null) return base
        val snapshots = profile.businesses.mapNotNull { id ->
            try { snapshot(profile, id) }
            catch (error: BusinessServiceError) {
                if (error.status == 401 || error.status == 403 || error.status == 404) null else throw error
            }
        }
        val page = base.copy(known = snapshots.associate { it.id to it.label })
        val first = snapshots.firstOrNull() ?: return page.copy(unavailable = profile.businesses.isNotEmpty())
        return section(page, first, BusinessSection.Overview, null)
    }

    suspend fun select(page: BusinessPage, id: String, target: BusinessSection, wallet: String? = null): BusinessPage {
        val profile = profile()
        require(id in profile.businesses) { "Choose a saved Business workspace." }
        val scope = snapshot(profile, id)
        val updated = page.copy(hasProfile = true, available = true, unavailable = false, pendingCreation = profile.creation,
            known = page.known + (id to scope.label), notice = null)
        return section(updated, scope, target, wallet)
    }

    suspend fun create(page: BusinessPage, label: String): BusinessPage {
        val current = loadProfile() ?: BusinessProfile(BusinessIdentity.create()).also(saveProfile)
        val name = label.trim()
        require(name.length in 1..80) { "Enter a Business name up to 80 characters." }
        val attempt = current.creation ?: BusinessCreation(randomBytes(16).hex(), name)
        require(attempt.label == name) { "Resume the saved Business creation before starting another workspace." }
        saveProfile(current.copy(creation = attempt))
        val reply = client.command(current.identity, attempt.id, doc("type" to "business.create", "label" to attempt.label))
        require(reply.optJSONObject("business")?.text("id") == attempt.id)
        saveProfile(current.withBusiness(attempt.id).copy(creation = null))
        return select(page, attempt.id, BusinessSection.Overview).copy(notice = "Business workspace created.")
    }

    suspend fun accept(page: BusinessPage, invite: BusinessInvitation): BusinessPage {
        require(client.accepts(invite)) { "Open the connection named in this Business invitation first." }
        val current = loadProfile() ?: BusinessProfile(BusinessIdentity.create()).also(saveProfile)
        val reply = client.command(current.identity, invite.business,
            doc("type" to "member.accept", "inviteId" to invite.id, "token" to invite.token))
        val accepted = BusinessMember.read(reply.getJSONObject("member"), invite.business)
        require(accepted.id == current.identity.publicKey && accepted.accepted)
        saveProfile(current.withBusiness(invite.business))
        return select(page, invite.business, BusinessSection.Treasury).copy(notice = "Business invitation accepted.")
    }

    suspend fun saveMember(page: BusinessPage, draft: BusinessMemberDraft): Pair<BusinessPage, String?> {
        val profile = profile()
        val old = checkNotNull(page.snapshot)
        val current = snapshot(profile, old.id)
        requireAdmin(current)
        val command = draft.fields(current)
        val member = draft.member
        if (member != null) {
            require(member.business == current.id)
            command.put("type", "member.update").put("memberId", member.id).put("expectedRevision", member.revision)
            client.command(profile.identity, current.id, command)
            return select(page, current.id, BusinessSection.Team).copy(notice = "Wallet duties saved.") to null
        }
        val terms = command.toString()
        val attempt = profile.invite ?: PendingBusinessInvite(current.id, randomBytes(16).hex(), terms)
        require(attempt.scope == current.id && attempt.terms == terms) { "Resume the saved invitation before creating another." }
        saveProfile(profile.copy(invite = attempt))
        command.put("type", "member.invite").put("operationId", attempt.operation)
        val reply = client.command(profile.identity, current.id, command)
        val invite = reply.getJSONObject("invitation")
        val link = client.invitation(current.id, invite.getString("id"), reply.getString("token"))
        val refreshed = select(page, current.id, BusinessSection.Team)
        requireAdmin(checkNotNull(refreshed.snapshot))
        saveProfile(profile.copy(invite = null))
        return refreshed.copy(notice = "Invitation link ready.", pendingInvite = null) to link
    }

    suspend fun revokeMember(page: BusinessPage, member: BusinessMember): BusinessPage {
        val current = checkNotNull(page.snapshot)
        require(member.business == current.id && member.id != current.member.id && member.accepted)
        return manage(page, doc("type" to "member.revoke", "memberId" to member.id), "Business access revoked.")
    }

    suspend fun revokeInvitation(page: BusinessPage, invitation: BusinessInviteRow): BusinessPage {
        require(invitation.status == "pending" && page.team?.invites?.contains(invitation) == true)
        return manage(page, doc("type" to "invitation.revoke", "inviteId" to invitation.id), "Invitation revoked.")
    }

    suspend fun cancelRenewal(page: BusinessPage): BusinessPage =
        manage(page, doc("type" to "billing.cancel"), "Renewal cancelled. Pro continues through the paid period.",
            BusinessSection.Billing)

    suspend fun openInvoice(page: BusinessPage, id: String): BusinessPage {
        val profile = profile()
        val scope = billingScope(profile, page)
        return page.copy(snapshot = scope, billing = billing.open(profile, scope, id.trim().lowercase()), notice = null)
    }

    suspend fun requestInvoice(page: BusinessPage, replaceId: String? = null): BusinessPage {
        val profile = profile()
        val scope = billingScope(profile, page)
        return page.copy(snapshot = scope, billing = billing.request(profile, scope, replaceId), notice = null)
    }

    suspend fun newWalletPlan(id: String): BusinessWalletCreation {
        val profile = profile()
        require(id in profile.businesses) { "Open the saved Business workspace." }
        val scope = snapshot(profile, id)
        requireAdmin(scope)
        require(scope.active()) { "Activate Business Pro before creating a wallet." }
        require(scope.walletCount < scope.walletLimit) { "There are no Business wallet slots available." }
        return BusinessWalletCreation(scope.id, profile.identity.publicKey, randomBytes(16).hex(), client.origin)
    }

    suspend fun checkInvoice(page: BusinessPage, id: String, hint: String): BusinessPage {
        val profile = profile()
        val scope = billingScope(profile, page)
        val invoice = page.billing?.invoice?.takeIf { it.id == id } ?: throw WalletFlowError("Open the original invoice again.")
        val checked = billing.check(profile, scope, invoice, hint)
        if (checked.invoice?.status != BusinessInvoiceStatus.Paid) return page.copy(snapshot = scope, billing = checked)
        val fresh = snapshot(profile, scope.id)
        return page.copy(snapshot = fresh, billing = checked.takeIf { fresh.member.canManage })
    }

    private suspend fun billingScope(profile: BusinessProfile, page: BusinessPage): BusinessSnapshot {
        require(page.section == BusinessSection.Billing) { "Open Business billing to review an invoice." }
        return snapshot(profile, checkNotNull(page.snapshot).id).also(::requireAdmin)
    }

    private suspend fun manage(page: BusinessPage, command: JSONObject, result: String,
        target: BusinessSection = BusinessSection.Team): BusinessPage {
        val profile = profile()
        val current = snapshot(profile, checkNotNull(page.snapshot).id)
        requireAdmin(current)
        client.command(profile.identity, current.id, command)
        return select(page, current.id, target).copy(notice = result)
    }

    suspend fun moreTeam(page: BusinessPage): BusinessPage {
        val profile = profile()
        val scope = snapshot(profile, checkNotNull(page.snapshot).id)
        requireAdmin(scope)
        if (scope.member.revision != page.snapshot.member.revision) {
            return section(page, scope, BusinessSection.Team, null)
        }
        val loaded = checkNotNull(page.team)
        return page.copy(snapshot = scope, team = team(profile, scope, loaded))
    }

    suspend fun moreExpenses(page: BusinessPage): BusinessPage = expenseAction(page) { profile, scope, wallet, current ->
        page.copy(snapshot = scope, expenses = expenses.more(profile, scope.id, wallet, current))
    }

    suspend fun openExpense(page: BusinessPage, id: String): BusinessPage = expenseAction(page) { profile, scope, wallet, current ->
        require(current.rows.any { it.id == id }) { "Choose an expense claim from this wallet." }
        page.copy(snapshot = scope, expenses = expenses.detail(profile, scope.id, wallet, current, id), notice = null)
    }

    suspend fun submitExpense(page: BusinessPage, previous: BusinessExpense?, terms: BusinessExpenseTerms): BusinessPage =
        expenseAction(page, BusinessDuty.SubmitExpense) { profile, scope, wallet, current ->
            require(previous == null || (current.selected == previous && previous.status == BusinessExpenseStatus.Returned &&
                previous.author == scope.member.id)) { "Open your returned claim before correcting it." }
            val saved = expenses.submit(profile, scope.id, wallet, current, previous, terms)
            page.copy(snapshot = scope, expenses = saved, notice = "Claim submitted for review.")
        }

    suspend fun resumeExpense(page: BusinessPage): BusinessPage = expenseAction(page, BusinessDuty.SubmitExpense) { profile, scope, wallet, current ->
        page.copy(snapshot = scope, expenses = expenses.resume(profile, scope.id, wallet, current), notice = "Claim submitted for review.")
    }

    suspend fun decideExpense(page: BusinessPage, shown: BusinessExpense, status: BusinessExpenseStatus, reason: String): BusinessPage =
        expenseAction(page, BusinessDuty.ReviewExpense) { profile, scope, _, current ->
            require(current.selected == shown) { "Reopen the original claim before reviewing it." }
            val updated = expenses.decide(profile, scope.id, shown, status, reason)
            page.copy(snapshot = scope, expenses = current.withClaim(updated))
        }

    suspend fun inspectExpenseReceipt(page: BusinessPage, shown: BusinessExpense): BusinessPage =
        expenseAction(page, BusinessDuty.ReviewExpense) { profile, scope, _, current ->
            require(current.selected == shown) { "Reopen the original claim before viewing its receipt." }
            page.copy(snapshot = scope, expenses = current.copy(receipt = expenses.receipt(profile, scope.id, shown)))
        }

    suspend fun verifiedExpenseReceipt(page: BusinessPage, shown: BusinessExpenseReceiptView): BusinessExpenseReceipt {
        val profile = profile()
        val (scope, wallet) = expenseScope(profile, page, BusinessDuty.ReviewExpense)
        require(page.expenses?.receipt == shown && shown.claim.wallet == wallet) { "Inspect the current receipt before saving it." }
        val current = expenses.receipt(profile, scope.id, shown.claim)
        require(current == shown) { "The receipt changed. Inspect it again before saving." }
        return current.receipt
    }

    suspend fun reimburseExpense(page: BusinessPage, shown: BusinessExpense): BusinessPage =
        expenseAction(page, BusinessDuty.PreparePayout) { profile, scope, wallet, current ->
            require(current.selected == shown && shown.status.reimbursable && scope.canOpen(BusinessSection.Payouts, wallet)) {
                "Open the approved claim in a wallet where you can prepare payouts."
            }
            val reimbursement = expenses.reimburse(profile, scope.id, shown)
            val payouts = section(page, scope, BusinessSection.Payouts, wallet)
            payouts.copy(batches = checkNotNull(payouts.batches).withBatch(reimbursement), notice = null)
        }

    private suspend fun expenseAction(page: BusinessPage, duty: BusinessDuty? = null,
        action: suspend (BusinessProfile, BusinessSnapshot, String, BusinessExpensePage) -> BusinessPage): BusinessPage {
        val profile = profile()
        val (scope, wallet) = expenseScope(profile, page, duty)
        return action(profile, scope, wallet, checkNotNull(page.expenses))
    }

    private suspend fun expenseScope(profile: BusinessProfile, page: BusinessPage, duty: BusinessDuty?): Pair<BusinessSnapshot, String> {
        require(page.section == BusinessSection.Expenses) { "Open the expense claims workspace." }
        val wallet = checkNotNull(page.walletId)
        val previous = checkNotNull(page.snapshot)
        val scope = snapshot(profile, previous.id)
        if (!scope.canOpen(page.section, wallet) || scope.member.revision != previous.member.revision ||
            (duty != null && !scope.member.can(wallet, duty))) {
            throw BusinessServiceError("expense_access_changed", 403, "Refresh Business access to check your current wallet duties.")
        }
        require(duty == null || scope.active()) { "An active Business plan is required for this expense action." }
        return scope to wallet
    }

    suspend fun moreRecipients(page: BusinessPage): BusinessPage {
        val profile = profile()
        val (scope, wallet) = recipientScope(profile, page)
        val listed = recipients.more(profile, scope, wallet, checkNotNull(page.recipientBook))
        return page.copy(snapshot = scope, recipientBook = listed)
    }

    suspend fun moreBatches(page: BusinessPage): BusinessPage {
        val profile = profile()
        val (scope, wallet) = batchScope(profile, page)
        val current = checkNotNull(page.batches)
        return page.copy(snapshot = scope, batches = batches.more(profile, scope, wallet, page.section, current))
    }

    suspend fun openSchedules(page: BusinessPage): BusinessPage = scheduleAction(page) { profile, scope, wallet, batchPage ->
        scope.copy(batches = batchPage.copy(schedules = schedules.open(profile, checkNotNull(scope.snapshot).id, wallet)))
    }

    suspend fun moreSchedules(page: BusinessPage): BusinessPage = scheduleAction(page) { profile, scope, wallet, batchPage ->
        val next = schedules.more(profile, checkNotNull(scope.snapshot).id, wallet, checkNotNull(batchPage.schedules))
        scope.copy(batches = batchPage.copy(schedules = next))
    }

    suspend fun saveSchedule(page: BusinessPage, terms: BusinessScheduleTerms): BusinessPage =
        scheduleAction(page, change = true) { profile, scope, wallet, batchPage ->
            require(batchPage.entries.any { it.id == terms.batch && it.kind == BusinessBatchKind.Template }) {
                "Choose a reusable batch from this wallet."
            }
            val next = schedules.save(profile, checkNotNull(scope.snapshot).id, wallet, terms, checkNotNull(batchPage.schedules))
            scope.copy(batches = batchPage.copy(schedules = next), notice = "Review schedule saved.")
        }

    suspend fun resumeSchedule(page: BusinessPage): BusinessPage = scheduleAction(page, change = true) { profile, scope, wallet, batchPage ->
        val next = schedules.resume(profile, checkNotNull(scope.snapshot).id, wallet, checkNotNull(batchPage.schedules))
        scope.copy(batches = batchPage.copy(schedules = next), notice = "Saved schedule checked.")
    }

    suspend fun changeSchedule(page: BusinessPage, shown: BusinessSchedule, status: BusinessScheduleStatus): BusinessPage =
        withSchedule(page, shown, change = true) { profile, scope, batchPage, current ->
            val updated = schedules.change(profile, checkNotNull(scope.snapshot).id, current, status)
            scope.copy(batches = batchPage.copy(schedules = checkNotNull(batchPage.schedules).withSchedule(updated)))
        }

    suspend fun runSchedule(page: BusinessPage, shown: BusinessSchedule): BusinessPage =
        withSchedule(page, shown, change = true) { profile, scope, batchPage, current ->
            val result = schedules.runDue(profile, checkNotNull(scope.snapshot).id, current)
            if (result.batch == null) {
                scope.copy(batches = batchPage.copy(schedules = checkNotNull(batchPage.schedules).withSchedule(result.schedule)),
                    notice = "There is no review due for this schedule.")
            } else scope.copy(batches = batchPage.withBatch(result.batch).copy(schedules = null))
        }

    suspend fun openScheduledDraft(page: BusinessPage, shown: BusinessSchedule): BusinessPage =
        withSchedule(page, shown) { profile, scope, batchPage, current ->
            val dueAt = current.lastDue ?: throw WalletFlowError("This schedule has no generated payout drafts yet.")
            val batch = schedules.draft(profile, checkNotNull(scope.snapshot).id, current, dueAt)
            scope.copy(batches = batchPage.withBatch(batch).copy(schedules = null))
        }

    private suspend fun withSchedule(page: BusinessPage, shown: BusinessSchedule, change: Boolean = false,
        action: suspend (BusinessProfile, BusinessPage, BusinessBatchPage, BusinessSchedule) -> BusinessPage): BusinessPage =
        scheduleAction(page, change) { profile, scope, wallet, batchPage ->
            require(shown.wallet == wallet && shown in checkNotNull(batchPage.schedules).rows) { "Refresh this schedule before continuing." }
            action(profile, scope, batchPage, shown)
        }

    private suspend fun scheduleAction(page: BusinessPage, change: Boolean = false,
        action: suspend (BusinessProfile, BusinessPage, String, BusinessBatchPage) -> BusinessPage): BusinessPage {
        val profile = profile()
        val (scope, wallet) = batchScope(profile, page)
        require(page.section == BusinessSection.Payouts && scope.member.can(wallet, BusinessDuty.Schedules)) {
            "Ask a Business admin for schedule access to this wallet."
        }
        require(!change || scope.active()) { "An active Business plan is required to manage schedules." }
        return action(profile, page.copy(snapshot = scope, notice = null), wallet, checkNotNull(page.batches))
    }

    suspend fun openBatch(page: BusinessPage, id: String): BusinessPage {
        val profile = profile()
        val (scope, wallet) = batchScope(profile, page)
        val current = checkNotNull(page.batches)
        require(current.entries.any { it.id == id } || current.selected?.id == id) { "Choose a batch from this wallet." }
        return page.copy(snapshot = scope, batches = batches.detail(profile, scope, wallet, page.section, current, id), notice = null)
    }

    suspend fun openTreasuryBatch(page: BusinessPage, wallet: String, pending: BusinessPendingReview): BusinessPage {
        val previous = checkNotNull(page.snapshot)
        val shown = page.treasury?.wallets?.firstOrNull { it.wallet.id == wallet }
        require(shown?.pending?.contains(pending) == true) { "Choose a pending review from this wallet’s Treasury." }
        val profile = profile()
        val scope = snapshot(profile, previous.id)
        require(scope.member.can(wallet, BusinessDuty.Treasury) && scope.canOpen(pending.section, wallet)) {
            "Ask a Business admin for access to this wallet’s pending review."
        }
        val next = section(page, scope, pending.section, wallet)
        val opened = batches.detail(profile, scope, wallet, pending.section, checkNotNull(next.batches), pending.id)
        require(opened.selected?.kind == pending.kind) { "Refresh Treasury to check the original batch." }
        return next.copy(batches = opened, notice = null)
    }

    suspend fun resumeSigningHandoff(page: BusinessPage, target: BusinessSigningHandoff): BusinessPage {
        val profile = profile()
        require(target.scope in profile.businesses) { "Choose a saved Business workspace." }
        val scope = snapshot(profile, target.scope)
        require(scope.active() && scope.canOpen(target.section, target.wallet) &&
            (scope.member.can(target.wallet, target.kind.prepare) || scope.member.can(target.wallet, BusinessDuty.ReviewPayment))) {
            "Ask a Business admin for access to review this wallet’s payments."
        }
        val base = page.copy(hasProfile = true, available = true, unavailable = false, pendingCreation = profile.creation,
            known = page.known + (scope.id to scope.label), notice = null)
        val next = section(base, scope, target.section, target.wallet)
        val opened = batches.detail(profile, scope, target.wallet, target.section, checkNotNull(next.batches), target.batch)
        val batch = opened.selected
        require(batch?.wallet == target.wallet && batch.kind == target.kind &&
            batch.rows.any { it.id == target.row && it.awaitingWallet }) {
            "This payment is no longer waiting for wallet review."
        }
        return next.copy(batches = opened)
    }

    suspend fun saveBatch(page: BusinessPage, previous: BusinessBatch?, kind: BusinessBatchKind, input: BusinessBatchInput): BusinessPage {
        val profile = profile()
        val (scope, wallet) = batchScope(profile, page)
        val current = checkNotNull(page.batches)
        require((kind == BusinessBatchKind.Payroll) == (page.section == BusinessSection.Payroll) &&
            (previous == null || previous == current.selected && previous.termsEditable && previous.kind == kind)) {
            "Open the current draft before editing."
        }
        requireBatchPreparer(scope, wallet, kind)
        val next = batches.save(profile, scope, wallet, page.section, kind, current, previous, input)
        return page.copy(snapshot = scope, batches = next, notice = "Batch draft saved.")
    }

    suspend fun resumeBatch(page: BusinessPage): BusinessPage {
        val profile = profile()
        val (scope, wallet) = batchScope(profile, page)
        val current = checkNotNull(page.batches)
        val attempt = profile.batchChange(scope.id, wallet, page.section) ?: throw WalletFlowError("Open the current batch.")
        requireBatchPreparer(scope, wallet, attempt.kind)
        return page.copy(snapshot = scope, batches = batches.resume(profile, scope, wallet, page.section, current),
            notice = "Batch draft refreshed.")
    }

    suspend fun reviewBatch(page: BusinessPage): BusinessPage =
        changeBatch(page, "Batch terms ready to review.") { profile, scope, wallet, batch ->
            requireBatchPreparer(scope, wallet, batch.kind)
            batches.review(profile, scope, wallet, page.section, batch)
        }

    suspend fun queueBatch(page: BusinessPage): BusinessPage =
        changeBatch(page, "Batch queued for wallet review.") { profile, scope, wallet, batch ->
            requireBatchPreparer(scope, wallet, batch.kind)
            batches.queue(profile, scope, wallet, page.section, batch)
        }

    suspend fun reconcileBatch(page: BusinessPage): BusinessPage =
        changeBatch(page, "Verified settlement status refreshed.") { profile, scope, wallet, batch ->
            require(batch.queued) { "Queue the batch before checking settlement." }
            batches.reconcile(profile, scope, wallet, page.section, batch)
        }

    suspend fun retryBatch(page: BusinessPage): BusinessPage =
        changeBatch(page, "Failed items opened in a separate draft.") { profile, scope, wallet, batch ->
            requireBatchPreparer(scope, wallet, batch.kind)
            require(scope.member.can(wallet, BusinessDuty.PreparePayout)) { "Ask a payout preparer to reopen the failed items." }
            batches.retry(profile, scope, wallet, page.section, batch)
        }

    private suspend fun changeBatch(page: BusinessPage, notice: String,
        action: suspend (BusinessProfile, BusinessSnapshot, String, BusinessBatch) -> BusinessBatch): BusinessPage {
        val profile = profile()
        val (scope, wallet) = batchScope(profile, page)
        val current = checkNotNull(page.batches)
        val selected = current.selected ?: throw WalletFlowError("Open the batch to review its current terms.")
        val result = action(profile, scope, wallet, selected)
        return page.copy(snapshot = scope, batches = current.withBatch(result), notice = notice)
    }

    suspend fun authorizeBatchItem(page: BusinessPage, batch: BusinessBatch, row: BusinessBatchRow): BusinessBatchAuthorization {
        val profile = profile()
        val (scope, wallet) = batchScope(profile, page)
        require(page.batches?.selected == batch && row in batch.rows && batch.queued) { "Open the original queued batch again." }
        return batches.authorize(profile, scope, wallet, batch, row)
    }

    suspend fun claimPrivateBatchItem(page: BusinessPage, payout: BusinessSolanaPayout): Boolean {
        val profile = profile()
        val (scope, wallet) = batchScope(profile, page)
        require(page.batches?.selected == payout.batch && scope.id == payout.batch.business && wallet == payout.batch.wallet) {
            "Open the original queued batch again."
        }
        return batches.claimPrivateProposal(profile, scope, wallet, payout)
    }

    private suspend fun batchScope(profile: BusinessProfile, page: BusinessPage): Pair<BusinessSnapshot, String> {
        require(page.section in setOf(BusinessSection.Payouts, BusinessSection.Payroll)) { "Open the Business batch workspace." }
        val wallet = checkNotNull(page.walletId)
        val previous = checkNotNull(page.snapshot)
        val scope = snapshot(profile, previous.id)
        if (!scope.canOpen(page.section, wallet) || scope.member.revision != previous.member.revision) {
            throw BusinessServiceError("batch_access_changed", 403, "Refresh Business access to check your current wallet duties.")
        }
        return scope to wallet
    }

    private fun requireBatchPreparer(scope: BusinessSnapshot, wallet: String, kind: BusinessBatchKind) {
        require(scope.active() && scope.member.can(wallet, kind.prepare)) {
            "An active Business plan and preparation duties for this wallet are required."
        }
    }

    suspend fun proposeRecipient(page: BusinessPage, current: BusinessRecipientRecord?, destination: BusinessDestination): BusinessPage {
        val profile = profile()
        val (scope, wallet) = recipientScope(profile, page)
        require(scope.active() && scope.member.can(wallet, BusinessDuty.ProposeRecipient)) {
            "An active Business plan and recipient preparation duties are required."
        }
        val book = checkNotNull(page.recipientBook)
        require(current == null || (!current.shared && book.entries.contains(current))) {
            "Open the current recipient from its originating wallet."
        }
        val result = recipients.propose(profile, scope, wallet, current, destination)
        return page.copy(snapshot = scope, recipientBook = result, notice = "Destination submitted for review.")
    }

    suspend fun approveRecipient(page: BusinessPage, shown: BusinessRecipientRecord): BusinessPage {
        val profile = profile()
        val (scope, wallet) = recipientScope(profile, page)
        require(scope.active() && scope.member.can(wallet, BusinessDuty.ApproveRecipient)) {
            "An active Business plan and recipient approval duties are required."
        }
        require(shown in checkNotNull(page.recipientBook).entries && shown.pending != null) {
            "Review the current and proposed destinations again."
        }
        val result = recipients.approve(profile, scope, wallet, shown)
        return page.copy(snapshot = scope, recipientBook = result, notice = "Destination approved.")
    }

    private suspend fun recipientScope(profile: BusinessProfile, page: BusinessPage): Pair<BusinessSnapshot, String> {
        require(page.section == BusinessSection.Recipients) { "Open the Business recipient list." }
        val wallet = checkNotNull(page.walletId)
        val previous = checkNotNull(page.snapshot)
        val scope = snapshot(profile, previous.id)
        if (!scope.canOpen(BusinessSection.Recipients, wallet) || scope.member.revision != previous.member.revision) {
            throw BusinessServiceError("recipient_access_changed", 403, "Refresh Business access to check your current wallet duties.")
        }
        return scope to wallet
    }

    suspend fun moreAccountingBatches(page: BusinessPage): BusinessPage {
        val profile = profile()
        val (scope, wallet) = accountingScope(profile, page)
        val current = checkNotNull(page.accounting)
        if (current.batchCursor == null) return page
        val updated = accounting.batches(profile.identity, scope, wallet, current)
        return page.copy(snapshot = scope, accounting = updated)
    }

    suspend fun previewExport(page: BusinessPage, requested: BusinessExportScope): BusinessPage {
        val profile = profile()
        val (scope, wallet) = accountingScope(profile, page)
        val current = checkNotNull(page.accounting)
        require(requested.walletId == wallet && (requested.batchId == null ||
            scope.member.can(wallet, BusinessDuty.Payouts) && current.batches.any {
                it.id == requested.batchId && it.kind != "template" &&
                    (it.kind != "payroll" || scope.member.can(wallet, BusinessDuty.Payroll))
            })) { "Choose an authorized batch from the selected wallet." }
        val preview = accounting.preview(profile.identity, scope.id, requested)
        return page.copy(snapshot = scope, accounting = current.copy(preview = preview), notice = null)
    }

    suspend fun downloadExport(page: BusinessPage, preview: BusinessExportPreview): String {
        val profile = profile()
        val (scope, wallet) = accountingScope(profile, page)
        require(preview.scope.walletId == wallet && page.accounting?.preview == preview) {
            "Preview the current records before saving a CSV."
        }
        return accounting.download(profile.identity, scope.id, preview)
    }

    suspend fun openAnnotation(page: BusinessPage, selected: BusinessAccountingItem): BusinessPage {
        val profile = profile()
        val (scope, wallet) = accountingScope(profile, page)
        val current = checkNotNull(page.accounting)
        checkAnnotation(scope, wallet, current, selected)
        val annotation = accounting.annotation(profile.identity, scope, wallet, selected)
        return page.copy(snapshot = scope, accounting = current.copy(annotation = annotation), notice = null)
    }

    suspend fun saveAnnotation(page: BusinessPage, expected: BusinessAnnotation, category: String, reference: String): BusinessPage {
        val profile = profile()
        val (scope, wallet) = accountingScope(profile, page)
        val current = checkNotNull(page.accounting)
        require(current.annotation == expected) { "Open the current annotation again." }
        checkAnnotation(scope, wallet, current, expected.item)
        val updated = accounting.annotate(profile.identity, scope, wallet, expected, category, reference)
        return page.copy(snapshot = scope, accounting = current.copy(annotation = updated, preview = null),
            notice = "Category and reference saved.")
    }

    private suspend fun accountingScope(profile: BusinessProfile, page: BusinessPage): Pair<BusinessSnapshot, String> {
        require(page.section == BusinessSection.Accounting) { "Open Business accounting to continue." }
        val wallet = checkNotNull(page.walletId)
        val checked = checkNotNull(page.snapshot)
        val scope = snapshot(profile, checked.id)
        if (!scope.canOpen(BusinessSection.Accounting, wallet)) {
            throw BusinessServiceError("access_denied", 403, "Ask a Business admin for accounting access to this wallet.")
        }
        if (scope.member.revision != checked.member.revision) {
            throw BusinessServiceError("accounting_access_changed", 403, "Your wallet duties changed. Refresh Business access.")
        }
        return scope to wallet
    }

    private fun checkAnnotation(scope: BusinessSnapshot, wallet: String, page: BusinessAccountingPage,
        item: BusinessAccountingItem) {
        val batch = page.batches.firstOrNull { it.id == item.batch && item in it.items }
        require(batch != null && scope.member.can(wallet, BusinessDuty.Accounting) && scope.member.can(wallet, BusinessDuty.Payouts) &&
            (batch.kind != "payroll" || scope.member.can(wallet, BusinessDuty.Payroll))) {
            "Choose a wallet item you can annotate."
        }
    }

    fun backup(passphrase: String): RecoveryExport = profile().backup(passphrase)

    suspend fun sendSupport(page: BusinessPage, request: BusinessSupportRequest): BusinessPage {
        require(businessIdPattern.matches(request.id) && request.message.trim().length in 1..4000) {
            "Enter a support message up to 4,000 characters."
        }
        val profile = profile()
        val current = snapshot(profile, checkNotNull(page.snapshot).id)
        if (request.walletId != null && !current.member.can(request.walletId, BusinessDuty.Treasury)) {
            return section(page, current, BusinessSection.Support, null)
                .copy(notice = "This wallet reference is unavailable. Review your support request.")
        }
        val command = doc("type" to "support.send", "id" to request.id, "message" to request.message,
            "contextConfirmed" to true)
        request.walletId?.let { command.put("walletId", it) }
        val ticket = client.command(profile.identity, current.id, command).getJSONObject("ticket")
        require(ticket.text("id") == request.id && ticket.text("status") == "received" &&
            ticket.getJSONObject("context").text("walletId") == request.walletId)
        return page.copy(snapshot = current, supportReference = request.id, notice = null)
    }

    suspend fun restore(file: JSONObject): BusinessPage {
        val restored = BusinessProfile.restore(file, loadProfile())
        saveProfile(restored)
        return open().copy(restored = true, notice = "Business access restored. Current duties come from the service.")
    }

    fun editableInvitation(page: BusinessPage): BusinessMemberDraft? = loadProfile()?.invite
        ?.takeIf { it.scope == page.snapshot?.id }?.let { pending ->
            val body = JSONObject(pending.terms)
            val role = BusinessRole.read(body.getString("role"))
            val grants = body.getJSONObject("wallets")
            BusinessMemberDraft(body.getString("label"), role, grants.keys().asSequence().associateWith { wallet ->
                val names = grants.getJSONArray(wallet).strings()
                BusinessDuty.entries.filter { it.wire in names }.toSet()
            })
        }

    fun torAccessRequest(scope: String): Request {
        val profile = profile()
        if (scope !in profile.businesses) throw WalletFlowError("Reopen the reader from the unlocked Business treasury.")
        val origin = businessTorReaderOrigin(client.origin)
            ?: throw WalletFlowError("This service does not offer Business reads through Tor.")
        return businessAccessCountRequest(origin, profile.identity, scope)
    }

    private fun profile() = loadProfile() ?: throw WalletFlowError("Create or restore a Business identity first.")

    private fun requireAdmin(scope: BusinessSnapshot) {
        if (!scope.member.canManage) throw BusinessServiceError("access_denied", 403,
            "Ask a Business admin to manage this workspace.")
    }

    private suspend fun snapshot(profile: BusinessProfile, id: String): BusinessSnapshot = BusinessSnapshot.read(
        client.command(profile.identity, id, doc("type" to "business.snapshot")), id, profile.identity.publicKey)

    private suspend fun section(page: BusinessPage, scope: BusinessSnapshot, target: BusinessSection, old: String?): BusinessPage {
        val profile = profile()
        val eligible = scope.wallets.filter { target.duty == null || scope.canOpen(target, it.id) }
        val wallet = old?.takeIf { id -> eligible.any { it.id == id } } ?: eligible.firstOrNull()?.id
        val base = page.copy(snapshot = scope, section = target, walletId = wallet, treasury = null, team = null,
            expenses = null, pendingInvite = null, supportReference = null, billing = null, accounting = null, recipientBook = null,
            batches = null)
        if (!scope.canOpen(target, wallet)) return base
        return when (target) {
            BusinessSection.Overview, BusinessSection.Treasury -> base.copy(treasury = BusinessTreasury.read(
                client.command(profile.identity, scope.id, doc("type" to "treasury.snapshot")), scope))
            BusinessSection.Team -> base.copy(team = team(profile, scope), pendingInvite = editableInvitation(base))
            BusinessSection.Recipients -> base.copy(recipientBook = recipients.open(profile, scope, checkNotNull(wallet)))
            BusinessSection.Expenses -> {
                val selected = page.expenses?.selected?.id?.takeIf { page.snapshot?.id == scope.id && page.walletId == wallet }
                base.copy(expenses = expenses.open(profile, scope.id, checkNotNull(wallet), selected))
            }
            BusinessSection.Payouts, BusinessSection.Payroll -> {
                val sameWallet = page.snapshot?.id == scope.id && page.section == target && page.walletId == wallet
                val selected = page.batches?.selected?.id?.takeIf { sameWallet }
                val data = batches.open(profile, scope, checkNotNull(wallet), target, selected)
                val scheduleBook = if (sameWallet && page.batches?.schedules != null && scope.member.can(wallet, BusinessDuty.Schedules))
                    schedules.open(profile, scope.id, wallet) else null
                base.copy(batches = data.copy(schedules = scheduleBook))
            }
            BusinessSection.Accounting -> base.copy(accounting = accounting.batches(profile.identity, scope, checkNotNull(wallet)))
            BusinessSection.Billing -> {
                val prior = page.billing?.takeIf { page.snapshot?.id == scope.id }
                val status = billing.open(profile, scope, prior?.invoice?.id)
                val sameInvoice = status.invoice?.id == prior?.invoice?.id
                base.copy(billing = status.copy(receipt = prior?.receipt?.takeIf { sameInvoice }))
            }
            BusinessSection.Support -> base
        }
    }

    private suspend fun team(profile: BusinessProfile, scope: BusinessSnapshot, previous: BusinessTeam? = null): BusinessTeam {
        val members = if (previous == null || previous.memberCursor != null) client.command(profile.identity, scope.id,
            teamFields("member.list", previous?.memberCursor)) else null
        val invites = if (previous == null || previous.inviteCursor != null) client.command(profile.identity, scope.id,
            teamFields("invitation.list", previous?.inviteCursor)) else null
        val membersRead = members?.getJSONArray("members")?.documents()?.map { BusinessMember.read(it, scope.id) }.orEmpty()
        val invitesRead = invites?.getJSONArray("invitations")?.documents()?.map { row ->
            val id = row.getString("id")
            require(businessIdPattern.matches(id))
            BusinessInviteRow(id, row.caption("label", "Business invitation"), BusinessRole.read(row.getString("role")),
                row.getString("status"), row.whole("expiresAt"))
        }.orEmpty()
        return BusinessTeam((previous?.members.orEmpty() + membersRead).distinctBy { it.id },
            (previous?.invites.orEmpty() + invitesRead).distinctBy { it.id }, members?.text("cursor"), invites?.text("cursor"))
    }

    private fun teamFields(command: String, cursor: String?): JSONObject = doc("type" to command).apply {
        cursor?.let { put("cursor", it) }
    }

}
