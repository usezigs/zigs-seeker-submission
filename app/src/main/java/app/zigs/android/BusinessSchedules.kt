package app.zigs.android

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONObject

internal enum class BusinessScheduleCadence(val days: Int, val label: String) {
    Daily(1, "Daily"), Weekly(7, "Every 7 days"), Fortnightly(14, "Every 14 days"), Monthly(30, "Every 30 days");

    val millis get() = days * 86_400_000L
}

internal enum class BusinessScheduleStatus(val wire: String, val label: String) {
    Active("active", "Active"), Paused("paused", "Paused"), Cancelled("cancelled", "Cancelled"),
}

internal fun scheduleInstant(date: LocalDate, time: LocalTime, zone: ZoneId): Long {
    val local = date.atTime(time)
    val offset = zone.rules.getValidOffsets(local).firstOrNull()
        ?: throw WalletFlowError("That time falls in a clock change. Choose another time.")
    return local.toInstant(offset).toEpochMilli()
}

internal data class BusinessScheduleTerms(val batch: String, val firstAt: Long, val cadence: BusinessScheduleCadence) {
    init {
        require(businessIdPattern.matches(batch) && firstAt in 1..8_640_000_000_000_000L) { "Review the schedule’s first review time." }
    }

    fun fingerprint(actor: String, wallet: String): String = "schedule-intent:" + batchHash(doc("actor" to actor,
        "batchId" to batch, "intervalDays" to cadence.days, "nextAt" to firstAt, "walletId" to wallet).toString())
}

internal data class BusinessSchedule(
    val id: String, val wallet: String, val batch: String, val nextAt: Long, val cadence: BusinessScheduleCadence,
    val status: BusinessScheduleStatus, val periods: Long, val author: String, val intent: String,
) {
    fun due(now: Long = nowMillis()) = status == BusinessScheduleStatus.Active && nextAt <= now
    val lastDue get() = (nextAt - cadence.millis).takeIf { periods > 0 }

    fun batchFor(dueAt: Long): String = batchHash(doc("dueAt" to dueAt, "scheduleId" to id).toString()).take(32)

    companion object {
        fun read(data: JSONObject, wallet: String): BusinessSchedule {
            val id = data.scheduleId("id")
            val batch = data.scheduleId("batchId")
            val author = data.text("createdBy")?.takeIf(businessKeyPattern::matches) ?: unverifiedSchedule()
            val nextAt = data.whole("nextAt")?.takeIf { it in 1..8_640_000_000_000_000L } ?: unverifiedSchedule()
            val cadence = data.scheduleCadence()
            val periods = data.whole("periods")?.takeIf { it in 0..(nextAt - 1) / cadence.millis } ?: unverifiedSchedule()
            val status = BusinessScheduleStatus.entries.firstOrNull { it.wire == data.text("status") } ?: unverifiedSchedule()
            val intent = data.getString("intentHash")
            val terms = BusinessScheduleTerms(batch, nextAt - periods * cadence.millis, cadence)
            if (data.text("walletId") != wallet || intent != terms.fingerprint(author, wallet)) unverifiedSchedule()
            return BusinessSchedule(id, wallet, batch, nextAt, cadence, status, periods, author, intent)
        }
    }
}

internal data class BusinessScheduleChange(val business: String, val wallet: String, val id: String, val terms: BusinessScheduleTerms) {
    fun encode(): JSONObject = doc("businessId" to business, "walletId" to wallet, "id" to id,
        "batchId" to terms.batch, "nextAt" to terms.firstAt, "intervalDays" to terms.cadence.days)

    companion object {
        fun read(data: JSONObject): BusinessScheduleChange {
            val wallet = data.text("walletId")?.takeIf(walletIdPattern::matches) ?: unverifiedSchedule()
            return BusinessScheduleChange(data.scheduleId("businessId"), wallet, data.scheduleId("id"),
                BusinessScheduleTerms(data.scheduleId("batchId"), data.whole("nextAt") ?: unverifiedSchedule(), data.scheduleCadence()))
        }
    }
}

internal data class BusinessScheduleBook(val rows: List<BusinessSchedule>, val cursor: String?, val attempt: BusinessScheduleChange? = null) {
    fun withSchedule(updated: BusinessSchedule): BusinessScheduleBook =
        copy(rows = (listOf(updated) + rows).distinctBy { it.id })
}

internal data class BusinessScheduleDue(val schedule: BusinessSchedule, val batch: BusinessBatch?)

internal class BusinessScheduleClient(private val client: BusinessClient, private val saveProfile: (BusinessProfile) -> Unit) {
    suspend fun open(profile: BusinessProfile, scope: String, wallet: String): BusinessScheduleBook {
        val first = list(profile, scope, wallet)
        val attempt = profile.scheduleChange(scope, wallet) ?: return first
        val existing = find(profile, scope, wallet, first) { it.matches(attempt, profile) }
        return if (existing == null) first.copy(attempt = attempt) else {
            saveProfile(profile.withoutScheduleChange(attempt))
            first.withSchedule(existing)
        }
    }

    suspend fun more(profile: BusinessProfile, scope: String, wallet: String, current: BusinessScheduleBook): BusinessScheduleBook {
        val next = current.cursor?.let { list(profile, scope, wallet, it) } ?: return current
        return current.copy(rows = (current.rows + next.rows).distinctBy { it.id }, cursor = next.cursor)
    }

    suspend fun save(profile: BusinessProfile, scope: String, wallet: String, terms: BusinessScheduleTerms,
        current: BusinessScheduleBook): BusinessScheduleBook {
        require(profile.scheduleChange(scope, wallet) == null) { "Check the saved schedule before creating another." }
        return send(profile, BusinessScheduleChange(scope, wallet, randomBytes(16).hex(), terms), current)
    }

    suspend fun resume(profile: BusinessProfile, scope: String, wallet: String, current: BusinessScheduleBook): BusinessScheduleBook {
        val attempt = profile.scheduleChange(scope, wallet) ?: throw WalletFlowError("There is no saved schedule to check.")
        val existing = find(profile, scope, wallet) { it.matches(attempt, profile) }
        if (existing == null && attempt.terms.firstAt > nowMillis()) return send(profile, attempt, current)
        saveProfile(profile.withoutScheduleChange(attempt))
        return if (existing == null) current.copy(attempt = null) else current.copy(attempt = null).withSchedule(existing)
    }

    private suspend fun send(profile: BusinessProfile, attempt: BusinessScheduleChange, current: BusinessScheduleBook): BusinessScheduleBook {
        require(attempt.terms.firstAt > nowMillis()) { "Choose a future review time." }
        val saved = profile.withScheduleChange(attempt)
        saveProfile(saved)
        val result = try {
            command(profile, attempt.business, attempt.wallet, attempt.encode().apply { remove("businessId"); put("type", "schedule.save") })
        } catch (error: BusinessServiceError) {
            if (error.status in setOf(400, 403, 409)) saveProfile(saved.withoutScheduleChange(attempt))
            throw error
        }
        val schedule = BusinessSchedule.read(result.getJSONObject("schedule"), attempt.wallet)
        if (!schedule.matches(attempt, profile) || (schedule.id != attempt.id && result.opt("alreadyCreated") != true)) unverifiedSchedule()
        saveProfile(saved.withoutScheduleChange(attempt))
        return current.copy(attempt = null).withSchedule(schedule)
    }

    suspend fun change(profile: BusinessProfile, scope: String, shown: BusinessSchedule, status: BusinessScheduleStatus): BusinessSchedule {
        val current = fresh(profile, scope, shown)
        if (current.status == status) return current
        require(current.status == shown.status && current.status != BusinessScheduleStatus.Cancelled) { "Refresh this schedule before changing it." }
        val fields = doc("type" to "schedule.state", "id" to shown.id, "status" to status.wire)
        val updated = resultSchedule(command(profile, scope, shown.wallet, fields), current)
        require(updated.status == status) { "The schedule change could not be verified." }
        return updated
    }

    suspend fun runDue(profile: BusinessProfile, scope: String, shown: BusinessSchedule): BusinessScheduleDue {
        val current = fresh(profile, scope, shown)
        if (current.periods > shown.periods) return BusinessScheduleDue(current, draft(profile, scope, current, shown.nextAt))
        if (!current.due()) return BusinessScheduleDue(current, null)
        val response = command(profile, scope, current.wallet, doc("type" to "schedule.runDue", "id" to current.id))
        val updated = resultSchedule(response, current)
        val batch = when (response.opt("created")) {
            true -> {
                val dueAt = updated.lastDue ?: unverifiedSchedule()
                if (response.opt("automaticSigning") != false || updated.periods <= current.periods) unverifiedSchedule()
                checkedBatch(response.getJSONObject("batch"), scope, updated, dueAt, newDraft = true).also {
                    require(it.status == "draft") { "Open the current scheduled draft from Payouts." }
                }
            }
            false -> if (updated.periods > current.periods) draft(profile, scope, updated, current.nextAt) else null
            else -> unverifiedSchedule()
        }
        return BusinessScheduleDue(updated, batch)
    }

    suspend fun draft(profile: BusinessProfile, scope: String, schedule: BusinessSchedule, dueAt: Long): BusinessBatch {
        val response = command(profile, scope, schedule.wallet, doc("type" to "batch.get", "id" to schedule.batchFor(dueAt)))
        return checkedBatch(response.getJSONObject("batch"), scope, schedule, dueAt)
    }

    private fun checkedBatch(data: JSONObject, scope: String, schedule: BusinessSchedule, dueAt: Long,
        newDraft: Boolean = false): BusinessBatch =
        BusinessBatch.read(data, scope, schedule.wallet).also {
            if (it.id != schedule.batchFor(dueAt) || it.kind != BusinessBatchKind.Payout) unverifiedSchedule()
            if (newDraft || it.revision == 1L || data.has("scheduleId") || data.has("dueAt")) {
                if (data.whole("dueAt") != dueAt || data.text("scheduleId") != schedule.id) unverifiedSchedule()
            }
        }

    private suspend fun fresh(profile: BusinessProfile, scope: String, shown: BusinessSchedule): BusinessSchedule =
        find(profile, scope, shown.wallet) { it.id == shown.id && it.intent == shown.intent && it.periods >= shown.periods }
            ?: throw WalletFlowError("This schedule is unavailable. Refresh the schedule list.")

    private fun resultSchedule(result: JSONObject, shown: BusinessSchedule): BusinessSchedule =
        BusinessSchedule.read(result.getJSONObject("schedule"), shown.wallet).also {
            if (it.id != shown.id || it.intent != shown.intent || it.periods < shown.periods) unverifiedSchedule()
        }

    private suspend fun find(profile: BusinessProfile, scope: String, wallet: String, first: BusinessScheduleBook? = null,
        matches: (BusinessSchedule) -> Boolean): BusinessSchedule? {
        var page = first ?: list(profile, scope, wallet)
        val cursors = mutableSetOf<String>()
        while (true) {
            page.rows.firstOrNull(matches)?.let { return it }
            val cursor = page.cursor ?: return null
            if (!cursors.add(cursor)) unverifiedSchedule()
            page = list(profile, scope, wallet, cursor)
        }
    }

    private suspend fun list(profile: BusinessProfile, scope: String, wallet: String, cursor: String? = null): BusinessScheduleBook {
        val fields = doc("type" to "operations.snapshot", "collection" to "schedules", "cursor" to cursor)
        val result = command(profile, scope, wallet, fields)
        val next = result.text("cursor")
        if (next != null && !next.startsWith("schedule:$wallet:")) unverifiedSchedule()
        return BusinessScheduleBook(result.getJSONArray("records").documents().map { BusinessSchedule.read(it, wallet) }, next)
    }

    private fun BusinessSchedule.matches(attempt: BusinessScheduleChange, profile: BusinessProfile): Boolean =
        intent == attempt.terms.fingerprint(profile.identity.publicKey, attempt.wallet)

    private suspend fun command(profile: BusinessProfile, scope: String, wallet: String, data: JSONObject): JSONObject =
        client.command(profile.identity, scope, data.put("walletId", wallet))
}

private fun JSONObject.scheduleId(key: String) = text(key)?.takeIf(businessIdPattern::matches) ?: unverifiedSchedule()
private fun JSONObject.scheduleCadence() = BusinessScheduleCadence.entries.firstOrNull { it.days.toLong() == whole("intervalDays") }
    ?: unverifiedSchedule()
private fun unverifiedSchedule(): Nothing = throw WalletFlowError("The schedule could not be verified. Refresh Payouts.")
