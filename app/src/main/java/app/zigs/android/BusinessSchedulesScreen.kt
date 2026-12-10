package app.zigs.android

import android.text.format.DateFormat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay

private data class ScheduleForm(val date: LocalDate, val time: LocalTime = LocalTime.of(9, 0),
    val template: String? = null, val cadence: BusinessScheduleCadence = BusinessScheduleCadence.Daily)

@Composable
internal fun BusinessSchedulesScreen(page: WalletPage, workspace: BusinessPage, source: BusinessWallet,
    data: BusinessBatchPage, book: BusinessScheduleBook, wallet: WalletViewModel, scrollToTop: suspend () -> Unit) {
    val templates = data.entries.filter { it.kind == BusinessBatchKind.Template }
    val active = workspace.snapshot?.active() == true
    val zone = remember { ZoneId.systemDefault() }
    var editing by remember { mutableStateOf(false) }
    var form by remember { mutableStateOf(ScheduleForm(LocalDate.now(zone).plusDays(1))) }
    var review by remember { mutableStateOf<BusinessScheduleTerms?>(null) }
    var clock by remember { mutableLongStateOf(nowMillis()) }
    LaunchedEffect(editing, review != null) { scrollToTop() }
    LaunchedEffect(book.rows, review) {
        while (true) {
            clock = nowMillis()
            val next = book.rows.filter { it.status == BusinessScheduleStatus.Active }.map { it.nextAt } + listOfNotNull(review?.firstAt)
            val until = next.filter { it > clock }.minOrNull()?.minus(clock) ?: 30_000L
            delay(until.coerceIn(1L, 30_000L))
        }
    }
    LaunchedEffect(workspace.notice, page.busy) {
        if (!page.busy && workspace.notice == "Review schedule saved.") {
            review = null
            editing = false
        }
    }
    WalletAction("Back to payouts", enabled = !page.busy, primary = false, action = wallet::closeBusinessSchedules)
    if (!active) StatusText("An active Business plan is required to manage schedules.")
    val shown = review
    when {
        book.attempt != null -> BusinessPanel("Saved schedule request") {
            WalletFact("First review", scheduleDate(book.attempt.terms.firstAt, zone))
            WalletFact("Repeat interval", book.attempt.terms.cadence.label)
            WalletAction("Check saved schedule", enabled = active && !page.busy, action = wallet::resumeBusinessSchedule)
        }
        shown != null && active -> {
            val template = templates.firstOrNull { it.id == shown.batch }
            if (template != null) BusinessScheduleReview(shown, source.label, template.label, zone, clock, page.busy,
                edit = { review = null }, save = { wallet.saveBusinessSchedule(shown) })
        }
        editing && active -> {
            ScheduleEditor(templates, zone, form, page.busy, { form = it }, { editing = false }) { review = it }
            if (data.cursor != null) {
                WalletAction("Find more reusable batches", enabled = !page.busy, primary = false, action = wallet::moreBusinessBatches)
            }
        }
        else -> {
            if (active) WalletAction("New review schedule", enabled = !page.busy) {
                form = ScheduleForm(LocalDate.now(zone).plusDays(1))
                editing = true
            }
            if (book.rows.isEmpty()) StatusText("No payout schedules for this wallet.")
            book.rows.forEach { schedule ->
                key(schedule.id) {
                    val template = templates.firstOrNull { it.id == schedule.batch }
                    ScheduleRecord(schedule, template?.label, zone, clock, active, page.busy, wallet)
                }
            }
            if (book.cursor != null) WalletAction("Load more schedules", enabled = !page.busy, primary = false, action = wallet::moreBusinessSchedules)
        }
    }
}

@Composable
private fun ScheduleEditor(templates: List<BusinessBatch>, zone: ZoneId, form: ScheduleForm, busy: Boolean,
    change: (ScheduleForm) -> Unit, cancel: () -> Unit, review: (BusinessScheduleTerms) -> Unit) {
    val selected = templates.firstOrNull { it.id == form.template } ?: templates.firstOrNull()
    var editDate by remember { mutableStateOf(false) }
    var editTime by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    if (editDate) BusinessDateDialog("First review date", form.date, { editDate = false }) {
        change(form.copy(date = it))
        editDate = false
        error = null
    }
    if (editTime) ScheduleTimeDialog(form.time, { editTime = false }) {
        change(form.copy(time = it))
        editTime = false
        error = null
    }
    if (selected == null) {
        StatusText("Save a reusable batch to create a schedule.")
    } else {
        BusinessChoices("Reusable batch", templates.map { it.id to it.label }, selected.id, busy) { change(form.copy(template = it)) }
        BusinessPanel("First review") {
            WalletFact("Time zone", zone.id)
            WalletAction(form.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)), enabled = !busy, primary = false) { editDate = true }
            WalletAction(form.time.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)), enabled = !busy, primary = false) { editTime = true }
        }
        BusinessChoices("Repeat interval", BusinessScheduleCadence.entries.map { it to it.label }, form.cadence, busy) { change(form.copy(cadence = it)) }
        error?.let { StatusText(it) }
        WalletAction("Review schedule", enabled = !busy) {
            try {
                val first = scheduleInstant(form.date, form.time, zone)
                require(first > nowMillis()) { "Choose a future review time." }
                change(form.copy(template = selected.id))
                review(BusinessScheduleTerms(selected.id, first, form.cadence))
            } catch (issue: Exception) {
                error = issue.message ?: "Check the first review time."
            }
        }
    }
    if (!busy) WalletAction("Cancel edit", primary = false, action = cancel)
}

@Composable
internal fun BusinessScheduleReview(terms: BusinessScheduleTerms, wallet: String, template: String, zone: ZoneId, now: Long,
    busy: Boolean, edit: () -> Unit, save: () -> Unit) {
    BusinessPanel("Review schedule") {
        WalletFact("Source wallet", wallet)
        WalletFact("Reusable batch", template)
        WalletFact("First review", scheduleDate(terms.firstAt, zone))
        if (zone != ZoneOffset.UTC) WalletFact("First review (UTC)", scheduleDate(terms.firstAt, ZoneOffset.UTC))
        WalletFact("Repeat interval", terms.cadence.label)
        if (!zone.rules.isFixedOffset) QuietText("Repeats follow UTC. The local time can change with daylight saving time.")
        QuietText("Each due period creates a payout draft for review. Wallet approvals are required before paying.")
        WalletAction("Edit schedule", enabled = !busy, primary = false, action = edit)
        if (terms.firstAt > now) WalletAction("Create review schedule", enabled = !busy, action = save)
        else StatusText("The start time has passed. Choose a new time.")
    }
}

@Composable
private fun ScheduleRecord(schedule: BusinessSchedule, template: String?, zone: ZoneId, now: Long,
    active: Boolean, busy: Boolean, wallet: WalletViewModel) {
    BusinessPanel(template ?: "Review schedule") {
        WalletFact("Status", schedule.status.label)
        WalletFact("Repeat interval", schedule.cadence.label)
        if (template == null) WalletFact("Reusable batch reference", schedule.batch)
        if (schedule.status != BusinessScheduleStatus.Cancelled) WalletFact("Next review", scheduleDate(schedule.nextAt, zone))
        if (schedule.lastDue != null) WalletAction("Open latest payout draft", enabled = !busy, primary = false) {
            wallet.openBusinessScheduledDraft(schedule)
        }
        if (active && schedule.status != BusinessScheduleStatus.Cancelled) {
            if (schedule.due(now)) WalletAction("Create due review", enabled = !busy) { wallet.runBusinessSchedule(schedule) }
            val next = if (schedule.status == BusinessScheduleStatus.Active) BusinessScheduleStatus.Paused else BusinessScheduleStatus.Active
            WalletAction(if (next == BusinessScheduleStatus.Active) "Resume schedule" else "Pause schedule", enabled = !busy, primary = false) {
                wallet.changeBusinessSchedule(schedule, next)
            }
            BusinessConfirm("Cancel schedule", "Future drafts will stop. Previously created drafts stay in Payouts.", busy) {
                wallet.changeBusinessSchedule(schedule, BusinessScheduleStatus.Cancelled)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleTimeDialog(time: LocalTime, dismiss: () -> Unit, select: (LocalTime) -> Unit) {
    val state = rememberTimePickerState(initialHour = time.hour, initialMinute = time.minute,
        is24Hour = DateFormat.is24HourFormat(LocalContext.current))
    AlertDialog(onDismissRequest = dismiss, title = { Text("First review time") }, text = { TimePicker(state) },
        confirmButton = { TextButton(onClick = { select(LocalTime.of(state.hour, state.minute)) }) { Text("Use time") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

private fun scheduleDate(millis: Long, zone: ZoneId): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(zone).format(Instant.ofEpochMilli(millis)) +
        " " + DateTimeFormatter.ofPattern("z").withZone(zone).format(Instant.ofEpochMilli(millis))
