package app.zigs.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.time.LocalDate

@Composable
internal fun BusinessAccountingScreen(workspace: BusinessPage, scope: BusinessSnapshot, busy: Boolean, wallet: WalletViewModel) {
    val allowed = scope.wallets.filter { scope.canOpen(BusinessSection.Accounting, it.id) }
    val selected = allowed.firstOrNull { it.id == workspace.walletId }
    val data = workspace.accounting
    if (selected == null || data == null) {
        StatusText("Ask a Business admin for accounting access to this wallet.")
        return
    }

    BusinessChoices("Business wallet", allowed.map { it.id to it.label }, selected.id, busy) {
        wallet.selectBusinessSection(BusinessSection.Accounting, it)
    }

    key(scope.id, selected.id) {
        val editable = scope.member.can(selected.id, BusinessDuty.Accounting) && scope.member.can(selected.id, BusinessDuty.Payouts)
        var editing by remember { mutableStateOf(false) }
        if (editable) {
            BusinessChoices("Accounting task", listOf(false to "Export", true to "Categories and references"), editing, busy) {
                editing = it
                if (!it) wallet.closeBusinessAnnotation()
            }
        }
        if (editing && editable) {
            BusinessAnnotations(data, busy, wallet::openBusinessAnnotation, wallet::saveBusinessAnnotation, wallet::closeBusinessAnnotation)
        } else {
            BusinessAccountingExport(data, selected, busy, wallet::previewBusinessExport, wallet::saveBusinessExport)
        }
        if (data.batchCursor != null) WalletAction("Load more batches", enabled = !busy, primary = false,
            action = wallet::moreBusinessAccounting)
    }
}

@Composable
internal fun BusinessAccountingExport(
    data: BusinessAccountingPage, selected: BusinessWallet, busy: Boolean,
    preview: (BusinessExportScope) -> Unit, save: (android.net.Uri, BusinessExportPreview) -> Unit,
) {
    var from by remember { mutableStateOf<LocalDate?>(null) }
    var to by remember { mutableStateOf<LocalDate?>(null) }
    var batch by remember { mutableStateOf("") }
    var choosingBatch by remember { mutableStateOf(false) }
    var pickDate by remember { mutableStateOf<Boolean?>(null) }
    var pending by remember { mutableStateOf<BusinessExportPreview?>(null) }
    val dateFrom = from
    val dateTo = to
    val batches = data.batches.filter { it.kind != "template" }
    val scope = if (dateFrom != null && dateTo != null && dateFrom <= dateTo &&
        (batch.isEmpty() || batches.any { it.id == batch })) {
        BusinessExportScope(selected.id, dateFrom, dateTo, batch.takeIf(String::isNotEmpty))
    } else null
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val reviewed = pending
        pending = null
        if (uri != null && reviewed != null) save(uri, reviewed)
    }
    val locked = busy || pending != null
    BusinessPanel("Accounting export") {
        WalletFact("Wallet", selected.label)
        QuietText("Preview the scope before saving. CSV amounts use each asset’s smallest unit.")
        WalletAction(dateFrom?.let { "From $it" } ?: "Choose start date", enabled = !locked, primary = false) { pickDate = true }
        WalletAction(dateTo?.let { "To $it" } ?: "Choose end date", enabled = !locked, primary = false) { pickDate = false }
        QuietText("Dates are inclusive in UTC.")
        if (dateFrom != null && dateTo != null && dateFrom > dateTo) StatusText("Choose an end date on or after the start date.")
        if (batches.isNotEmpty()) {
            WalletFact("Batch scope", batches.firstOrNull { it.id == batch }?.label ?: "All batches in this wallet")
            WalletAction("Choose batch scope", enabled = !locked, primary = false) { choosingBatch = true }
        }
        WalletAction("Preview export", enabled = !locked && scope != null) { scope?.let(preview) }
    }
    if (choosingBatch) AccountingBatchDialog(batches, dismiss = { choosingBatch = false }) {
        batch = it
        choosingBatch = false
    }
    pickDate?.let { choosingFrom ->
        BusinessDateDialog(if (choosingFrom) "Start date" else "End date", if (choosingFrom) from else to,
            dismiss = { pickDate = null }) { date ->
            if (choosingFrom) from = date else to = date
            pickDate = null
        }
    }
    val reviewed = data.preview?.takeIf { it.scope == scope }
    if (reviewed != null) {
        AccountingPreview(reviewed, selected.label, batches.firstOrNull { it.id == batch }?.label, locked) {
            pending = reviewed
            picker.launch("wallet-accounting.csv")
        }
    }
}

@Composable
private fun AccountingBatchDialog(batches: List<BusinessAccountingBatch>, dismiss: () -> Unit, select: (String) -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text("Batch scope") }, text = {
        LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                WalletAction("All batches in this wallet", primary = false) { select("") }
            }
            items(batches, key = BusinessAccountingBatch::id) { batch ->
                WalletAction(batch.label, primary = false) { select(batch.id) }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BusinessDateDialog(label: String, initial: LocalDate?, dismiss: () -> Unit, select: (LocalDate) -> Unit) {
    val chosen = rememberDatePickerState(initialSelectedDateMillis = initial?.utcMillis())
    DatePickerDialog(onDismissRequest = dismiss, confirmButton = {
        TextButton(onClick = { chosen.selectedDateMillis?.let { select(utcDate(it)) } },
            enabled = chosen.selectedDateMillis != null) { Text("Use date") }
    }, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }) {
        DatePicker(state = chosen, title = { Text(label) })
    }
}

@Composable
internal fun AccountingPreview(review: BusinessExportPreview, walletName: String, batchName: String?, busy: Boolean, save: () -> Unit) {
    var clock by remember(review.expiresAt) { mutableLongStateOf(nowMillis()) }
    LaunchedEffect(review.expiresAt) {
        while (review.current(clock)) {
            delay((review.expiresAt - nowMillis()).coerceIn(1, 30_000))
            clock = nowMillis()
        }
    }
    val prepared = review.current(clock) && review.rows > 0
    var fields by remember(review) { mutableStateOf(false) }
    BusinessPanel(if (review.rows > 0) "${review.rows} export rows" else "No records in this scope") {
        WalletFact("Reviewed wallet", walletName)
        WalletFact("Date range (UTC)", "${review.scope.fromDate} to ${review.scope.toDate}")
        WalletFact("Batch scope", batchName ?: "All batches in this wallet")
        QuietText("The CSV includes statuses, exact amounts, fees, annotations, and settlement references.")
        WalletAction(if (fields) "Hide export fields" else "Show export fields", enabled = !busy, primary = false) { fields = !fields }
        if (fields) ExactText(accountingFields.joinToString(", "))
        if (!review.current(clock)) StatusText("Export review expired. Preview the export again.")
        WalletAction("Save reviewed CSV", enabled = !busy && prepared, action = save)
    }
}

@Composable
private fun BusinessAnnotations(data: BusinessAccountingPage, busy: Boolean, open: (BusinessAccountingItem) -> Unit,
    save: (BusinessAnnotation, String, String) -> Unit, close: () -> Unit) {
    val current = data.annotation
    if (current != null) {
        key(current) {
            var category by remember { mutableStateOf(current.category) }
            var reference by remember { mutableStateOf(current.reference) }
            BusinessPanel("Edit category and reference") {
                val batch = data.batches.firstOrNull { it.id == current.item.batch }
                WalletFact(batch?.label ?: "Payment batch", current.item.amount)
                WalletFact("Item", current.item.id)
                WalletField(category, { if (it.length <= 80) category = it }, "Category", busy)
                WalletField(reference, { if (it.length <= 160) reference = it }, "Payment reference", busy)
                WalletAction("Save annotation", enabled = !busy &&
                    (category != current.category || reference != current.reference)) { save(current, category, reference) }
                WalletAction("Back to items", enabled = !busy, primary = false, action = close)
            }
        }
    } else if (data.batches.none { it.items.isNotEmpty() }) {
        StatusText("No wallet items are available to annotate.")
    } else {
        data.batches.filter { it.items.isNotEmpty() }.forEach { batch ->
            BusinessPanel(batch.label) {
                batch.items.forEach { item ->
                    WalletFact("Item ${item.id}", item.amount)
                    StatusText(businessStatus(item.status))
                    WalletAction("Annotate item ${item.id}", enabled = !busy, primary = false) { open(item) }
                }
            }
        }
    }
}
