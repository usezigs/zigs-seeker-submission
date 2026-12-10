package app.zigs.android

import org.json.JSONObject

internal class BusinessExpenseClient(private val client: BusinessClient, private val saveProfile: (BusinessProfile) -> Unit) {
    suspend fun open(profile: BusinessProfile, scope: String, wallet: String, selected: String? = null): BusinessExpensePage {
        val first = list(profile, scope, wallet)
        val attempt = profile.expenseChange(scope, wallet)
        if (attempt != null) {
            val stored = find(profile, scope, wallet, attempt.id, first)
            if (stored != null && stored.operation == attempt.operation) {
                checkSubmission(stored, attempt, profile)
                saveProfile(profile.withoutExpenseChange(attempt))
                return first.withClaim(stored)
            }
            return first.copy(attempt = attempt)
        }
        val prior = selected?.let { find(profile, scope, wallet, it, first) }
        return first.copy(selected = prior)
    }

    suspend fun more(profile: BusinessProfile, scope: String, wallet: String, current: BusinessExpensePage): BusinessExpensePage {
        val next = current.cursor?.let { list(profile, scope, wallet, it) } ?: return current
        return current.copy(rows = (current.rows + next.rows).distinctBy { it.id }, cursor = next.cursor)
    }

    suspend fun detail(profile: BusinessProfile, scope: String, wallet: String, current: BusinessExpensePage, id: String): BusinessExpensePage =
        current.withClaim(read(profile, scope, wallet, id))

    suspend fun submit(profile: BusinessProfile, scope: String, wallet: String, current: BusinessExpensePage,
        previous: BusinessExpense?, terms: BusinessExpenseTerms): BusinessExpensePage {
        require(profile.expenseChange(scope, wallet) == null) { "Check the saved claim before submitting another." }
        val attempt = BusinessExpenseChange(scope, wallet, previous?.id ?: randomBytes(16).hex(),
            randomBytes(16).hex(), previous?.revision ?: 0L, terms)
        return send(profile, current, attempt)
    }

    suspend fun resume(profile: BusinessProfile, scope: String, wallet: String, current: BusinessExpensePage): BusinessExpensePage {
        val attempt = profile.expenseChange(scope, wallet) ?: throw WalletFlowError("There is no saved claim to check.")
        val record = find(profile, scope, wallet, attempt.id)
        if (record == null || record.operation != attempt.operation) return send(profile, current, attempt)
        checkSubmission(record, attempt, profile)
        saveProfile(profile.withoutExpenseChange(attempt))
        return current.copy(attempt = null).withClaim(record)
    }

    private suspend fun send(profile: BusinessProfile, current: BusinessExpensePage, attempt: BusinessExpenseChange): BusinessExpensePage {
        val saved = profile.withExpenseChange(attempt)
        saveProfile(saved)
        val fields = attempt.encode().apply { remove("businessId"); put("type", "expense.submit") }
        val response = try {
            command(profile, attempt.business, attempt.wallet, fields)
        } catch (error: BusinessServiceError) {
            if (error.status in setOf(400, 403, 409)) saveProfile(saved.withoutExpenseChange(attempt))
            throw error
        }
        val claim = BusinessExpense.read(response.getJSONObject("claim"), attempt.wallet, receiptExpected = true)
        checkSubmission(claim, attempt, profile)
        saveProfile(saved.withoutExpenseChange(attempt))
        return current.copy(attempt = null).withClaim(claim)
    }

    private fun checkSubmission(claim: BusinessExpense, attempt: BusinessExpenseChange, profile: BusinessProfile) {
        if (claim.id != attempt.id || claim.operation != attempt.operation || claim.author != profile.identity.publicKey ||
            claim.revision <= attempt.revision || !claim.hasReceipt || !attempt.terms.matches(claim)) unverifiedExpense()
    }

    suspend fun decide(profile: BusinessProfile, scope: String, shown: BusinessExpense, decision: BusinessExpenseStatus,
        reason: String): BusinessExpense {
        val explanation = if (decision == BusinessExpenseStatus.Approved) "" else expenseText(reason)
        require(decision.reviewAction && (decision == BusinessExpenseStatus.Approved || explanation.isNotBlank())) {
            "Enter a reason for returning or rejecting the claim."
        }
        require(shown.status == BusinessExpenseStatus.Submitted && shown.author != profile.identity.publicKey) {
            "A different reviewer must review the submitted claim."
        }
        val fields = doc("type" to "expense.review", "id" to shown.id, "expectedRevision" to shown.revision,
            "action" to decision.wire, "reason" to explanation)
        val updated = BusinessExpense.read(command(profile, scope, shown.wallet, fields).getJSONObject("claim"),
            shown.wallet, receiptExpected = shown.hasReceipt)
        if (!shown.sameTerms(updated) || updated.revision != shown.revision + 1 || updated.status != decision ||
            updated.history.lastOrNull()?.status != decision || updated.history.lastOrNull()?.reason.orEmpty() != explanation) unverifiedExpense()
        return updated
    }

    suspend fun receipt(profile: BusinessProfile, scope: String, shown: BusinessExpense): BusinessExpenseReceiptView {
        val latest = read(profile, scope, shown.wallet, shown.id)
        require(latest == shown && latest.hasReceipt) { "Reopen the current claim before viewing its receipt." }
        val fields = doc("type" to "expense.review", "id" to shown.id, "action" to "receipt")
        val receipt = BusinessExpenseReceipt.read(command(profile, scope, shown.wallet, fields).getJSONObject("receipt"))
        require(read(profile, scope, shown.wallet, shown.id) == shown) { "The receipt changed. Reopen the current claim." }
        return BusinessExpenseReceiptView(shown, receipt)
    }

    suspend fun reimburse(profile: BusinessProfile, scope: String, shown: BusinessExpense): BusinessBatch {
        val latest = read(profile, scope, shown.wallet, shown.id)
        require(shown.sameTerms(latest) && latest.status.reimbursable) { "Open the current approved claim before reimbursing it." }
        val response = command(profile, scope, shown.wallet, doc("type" to "expense.reimburse", "id" to shown.id))
        val batch = BusinessBatch.read(response.getJSONObject("batch"), scope, shown.wallet)
        val row = batch.rows.singleOrNull()
        if (batch.expenseId != shown.id || batch.id != shown.reimbursementId() || batch.kind != BusinessBatchKind.Payout ||
            row == null || row.address != shown.address || row.amount != shown.amount || row.route != shown.route ||
            row.recipientId != null || row.recipientRevision != null ||
            (response.opt("alreadyCreated") != true && (response.opt("signaturesRequired") != true || batch.status != "draft"))) {
            unverifiedExpense()
        }
        return batch
    }

    private suspend fun read(profile: BusinessProfile, scope: String, wallet: String, id: String): BusinessExpense =
        find(profile, scope, wallet, id) ?: throw WalletFlowError("This expense claim is unavailable.")

    private suspend fun find(profile: BusinessProfile, scope: String, wallet: String, id: String,
        first: BusinessExpensePage? = null): BusinessExpense? {
        require(businessIdPattern.matches(id))
        var page = first ?: list(profile, scope, wallet)
        val seen = mutableSetOf<String>()
        while (true) {
            page.rows.firstOrNull { it.id == id }?.let { return it }
            val cursor = page.cursor ?: return null
            if (!seen.add(cursor)) unverifiedExpense()
            page = list(profile, scope, wallet, cursor)
        }
    }

    private suspend fun list(profile: BusinessProfile, scope: String, wallet: String, cursor: String? = null): BusinessExpensePage {
        val fields = doc("type" to "operations.snapshot", "collection" to "expenses", "cursor" to cursor)
        val result = command(profile, scope, wallet, fields)
        val next = result.text("cursor")
        if (next != null && !next.startsWith("expense:$wallet:")) unverifiedExpense()
        return BusinessExpensePage(result.getJSONArray("records").documents().map { BusinessExpense.read(it, wallet) }, next)
    }

    private suspend fun command(profile: BusinessProfile, scope: String, wallet: String, fields: JSONObject): JSONObject =
        client.command(profile.identity, scope, fields.put("walletId", wallet))
}
