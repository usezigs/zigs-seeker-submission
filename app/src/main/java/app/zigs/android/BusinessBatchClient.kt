package app.zigs.android

import org.json.JSONObject

internal class BusinessBatchClient(private val client: BusinessClient, private val saveProfile: (BusinessProfile) -> Unit) {
    suspend fun open(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        selected: String? = null): BusinessBatchPage {
        val listed = page(profile, scope, wallet, section)
        val recipients = if (scope.member.can(wallet, BusinessDuty.Recipients)) {
            val result = command(profile, scope.id, wallet, doc("type" to "operations.snapshot", "collection" to "recipients"))
            result.getJSONArray("records").documents().mapNotNull { BusinessRecipientRecord.read(it, wallet) }.filter { it.usable }
        } else emptyList()
        val attempt = profile.batchChange(scope.id, wallet, section)
        val record = if (attempt != null) optionalBatch(profile, scope, wallet, section, attempt.batch) else null
        val base = listed.copy(recipients = recipients)
        if (attempt != null && record != null && record.revision > attempt.revision) {
            saveProfile(profile.withoutBatchChange(attempt))
            return base.withBatch(record)
        }
        val active = if (selected == null) null else optionalBatch(profile, scope, wallet, section, selected)
        return base.copy(attempt = attempt, selected = active)
    }

    suspend fun more(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        current: BusinessBatchPage): BusinessBatchPage {
        val next = current.cursor?.let { page(profile, scope, wallet, section, it) } ?: return current
        return current.copy(entries = (current.entries + next.entries).distinctBy { it.id }, cursor = next.cursor)
    }

    suspend fun detail(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        current: BusinessBatchPage, id: String): BusinessBatchPage =
        current.withBatch(read(profile, scope, wallet, section, id))

    suspend fun save(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        kind: BusinessBatchKind, current: BusinessBatchPage, previous: BusinessBatch?, input: BusinessBatchInput): BusinessBatchPage {
        val encoded = input.encode(kind).toString()
        val scopeAttempt = profile.batchChange(scope.id, wallet, section)
        val attempt = scopeAttempt ?: BusinessBatchChange(scope.id, wallet, kind, previous?.id ?: randomBytes(16).hex(),
            randomBytes(16).hex(), previous?.revision ?: 0L, input.label.trim(), encoded)
        require(attempt.kind == kind && attempt.label == input.label.trim() && attempt.rows == encoded) {
            "Resume the saved batch changes before saving another draft."
        }
        return sendDraft(profile, scope, wallet, section, current, attempt)
    }

    suspend fun resume(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        current: BusinessBatchPage): BusinessBatchPage {
        val attempt = profile.batchChange(scope.id, wallet, section)
            ?: throw WalletFlowError("This wallet has no saved batch changes to resume.")
        val record = optionalBatch(profile, scope, wallet, section, attempt.batch)
        if (record != null && record.revision > attempt.revision) {
            saveProfile(profile.withoutBatchChange(attempt))
            return current.copy(attempt = null).withBatch(record)
        }
        return sendDraft(profile, scope, wallet, section, current, attempt)
    }

    private suspend fun sendDraft(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        current: BusinessBatchPage, attempt: BusinessBatchChange): BusinessBatchPage {
        val stored = profile.withBatchChange(attempt)
        saveProfile(stored)
        val request = attempt.encode().apply { remove("businessId"); put("type", "batch.save") }
        val result = try {
            command(profile, scope.id, wallet, request)
        } catch (error: BusinessServiceError) {
            if (error.status in setOf(400, 403, 409)) saveProfile(stored.withoutBatchChange(attempt))
            throw error
        }
        val saved = parse(result, scope.id, wallet, section)
        require(saved.id == attempt.batch && saved.kind == attempt.kind && saved.operationId == attempt.operation &&
            saved.revision == attempt.revision + 1 && saved.editable) { "The saved draft could not be verified." }
        saveProfile(stored.withoutBatchChange(attempt))
        return current.copy(attempt = null).withBatch(saved)
    }

    suspend fun review(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        batch: BusinessBatch): BusinessBatch {
        val result = action(profile, scope, wallet, section, batch.id, "batch.review")
        require(result.kind == batch.kind && result.status == "reviewed" &&
            result.review?.actor == profile.identity.publicKey) { "Review the latest batch terms again." }
        return result
    }

    suspend fun queue(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        batch: BusinessBatch): BusinessBatch {
        val review = batch.review ?: throw WalletFlowError("Review this batch before queueing it.")
        require(review.actor == profile.identity.publicKey) { "Review this batch with the current Business identity." }
        val submission = batchHash("business-queue-v1:${batch.business}:${batch.wallet}:${batch.id}:${review.fingerprint}").take(32)
        val latest = read(profile, scope, wallet, section, batch.id)
        if (latest.queued) {
            require(latest.submissionId == submission) { "This batch has already been queued. Open its current status." }
            return latest
        }
        require(latest == batch && review.current()) { "The batch changed or its review expired. Review it again." }
        val fields = doc("type" to "batch.submit", "id" to batch.id, "submissionId" to submission, "fingerprint" to review.fingerprint)
        val result = parse(command(profile, scope.id, wallet, fields), scope.id, wallet, section)
        require(result.id == batch.id && result.queued && result.submissionId == submission &&
            result.rows.map(BusinessBatchRow::terms).map(JSONObject::toString) ==
            batch.rows.map(BusinessBatchRow::terms).map(JSONObject::toString)) { "The queued batch differs from the review." }
        return result
    }

    suspend fun reconcile(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        batch: BusinessBatch): BusinessBatch =
        action(profile, scope, wallet, section, batch.id, "batch.reconcile")

    suspend fun retry(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        batch: BusinessBatch): BusinessBatch {
        val latest = read(profile, scope, wallet, section, batch.id)
        latest.retryId?.takeIf(businessIdPattern::matches)?.let { return read(profile, scope, wallet, section, it) }
        require(latest.hasFailedRows) { "Only verified failed items can be retried." }
        val id = batchHash("business-retry-v1:${batch.business}:$wallet:${batch.id}").take(32)
        val fields = doc("type" to "batch.retry", "id" to batch.id, "retryId" to id)
        val response = command(profile, scope.id, wallet, fields)
        val result = parse(response, scope.id, wallet, section)
        require(result.id == id && response.getJSONObject("batch").text("retryOf") == batch.id &&
            result.rows.size == latest.rows.count { it.status == "failed-final" && it.failureConfirmed }) {
            "The failed-item retry could not be verified."
        }
        return result
    }

    suspend fun authorize(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, batch: BusinessBatch,
        shown: BusinessBatchRow): BusinessBatchAuthorization {
        val reference = shown.intent ?: throw WalletFlowError("Queue this batch before reviewing the wallet payment.")
        val fields = doc("type" to "batch.authorizeItem", "id" to batch.id, "itemId" to shown.id, "intentId" to reference)
        val result = command(profile, scope.id, wallet, fields)
        val id = shown.privateSolanaProposalId() ?: batchHash(JSONObject.quote(reference)).take(20)
        val row = verifyAuthorizedRow(result, batch, shown, id)
        require(result.opt("signaturesRequired") == true) { "The wallet approval requirement could not be verified." }
        return BusinessBatchAuthorization(row, id)
    }

    suspend fun claimPrivateProposal(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String,
        payout: BusinessSolanaPayout): Boolean {
        val row = payout.row
        val fields = doc("type" to "batch.claimPrivateProposal", "id" to payout.batch.id, "itemId" to row.id,
            "intentId" to row.intent, "address" to row.address, "amountAtomic" to row.amount)
        val result = command(profile, scope.id, wallet, fields)
        val claimed = verifyAuthorizedRow(result, payout.batch, row, payout.proposalId)
        val created = result.opt("created") as? Boolean
        require(created != null && claimed.status == "approval-pending" && claimed.proposalId == payout.proposalId) {
            "The Business proposal reservation could not be verified."
        }
        return created
    }

    private fun verifyAuthorizedRow(result: JSONObject, batch: BusinessBatch, shown: BusinessBatchRow, id: String): BusinessBatchRow {
        val row = BusinessBatchRow.read(result.getJSONObject("row"), "${batch.business}:${batch.id}")
        require(row.intent == shown.intent && row.terms().toString() == shown.terms().toString() &&
            row.status in setOf("awaiting-wallet-proposal", "approval-pending") &&
            (row.proposalId == null || row.proposalId == id) && result.text("proposalId") == id) {
            "Review the current payout terms before opening a payment."
        }
        return row
    }

    private suspend fun page(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        cursor: String? = null): BusinessBatchPage {
        val fields = doc("type" to "operations.snapshot", "collection" to "batches")
        cursor?.let { fields.put("cursor", it) }
        val result = command(profile, scope.id, wallet, fields)
        val rows = result.getJSONArray("records").documents().mapNotNull { row ->
            val kind = row.text("kind")
            val payroll = kind == "payroll"
            if (payroll != (section == BusinessSection.Payroll) || payroll && !scope.member.can(wallet, BusinessDuty.Payroll)) null
            else runCatching { BusinessBatch.read(row, scope.id, wallet) }.getOrNull()
        }
        return BusinessBatchPage(rows.distinctBy { it.id }, cursor = result.text("cursor"))
    }

    private suspend fun optionalBatch(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        id: String): BusinessBatch? = try {
        read(profile, scope, wallet, section, id)
    } catch (error: BusinessServiceError) {
        if (error.code == "batch_unavailable") null else throw error
    }

    private suspend fun read(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        id: String): BusinessBatch = action(profile, scope, wallet, section, id, "batch.get")

    private suspend fun action(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String, section: BusinessSection,
        id: String, name: String): BusinessBatch {
        require(businessIdPattern.matches(id))
        val response = command(profile, scope.id, wallet, doc("type" to name, "id" to id))
        return parse(response, scope.id, wallet, section).also { require(it.id == id) { "Open the original batch again." } }
    }

    private fun parse(response: JSONObject, business: String, wallet: String, section: BusinessSection): BusinessBatch =
        BusinessBatch.read(response.getJSONObject("batch"), business, wallet).also {
            require(it.matches(section)) { "Open this batch in its original workspace section." }
        }

    private suspend fun command(profile: BusinessProfile, business: String, wallet: String, fields: JSONObject): JSONObject =
        client.command(profile.identity, business, fields.put("walletId", wallet))
}

internal fun BusinessBatchPage.withBatch(batch: BusinessBatch): BusinessBatchPage {
    val index = entries.indexOfFirst { it.id == batch.id }
    val updated = if (index < 0) listOf(batch) + entries else entries.toMutableList().apply { set(index, batch) }
    return copy(entries = updated, selected = batch)
}
