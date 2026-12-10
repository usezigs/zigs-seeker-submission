package app.zigs.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class BatchEditor(val previous: BusinessBatch?, val kind: BusinessBatchKind, val input: BusinessBatchInput)

@Composable
internal fun BusinessBatchesScreen(page: WalletPage, workspace: BusinessPage, scope: BusinessSnapshot,
    wallet: WalletViewModel, scrollToTop: suspend () -> Unit) {
    val allowed = scope.wallets.filter { scope.canOpen(workspace.section, it.id) }
    val selected = allowed.firstOrNull { it.id == workspace.walletId }
    val data = workspace.batches
    if (selected == null || data == null) {
        StatusText("Ask a Business admin for access to this wallet’s batches.")
        return
    }
    BusinessChoices("Source wallet", allowed.map { it.id to it.label }, selected.id, page.busy) {
        wallet.selectBusinessSection(workspace.section, it)
    }
    key(scope.id, selected.id, workspace.section) {
        val payroll = workspace.section == BusinessSection.Payroll
        val kind = if (payroll) BusinessBatchKind.Payroll else BusinessBatchKind.Payout
        val canPrepare = scope.active() && scope.member.can(selected.id, kind.prepare)
        var editor by remember { mutableStateOf<BatchEditor?>(null) }
        var saving by remember { mutableStateOf(false) }
        LaunchedEffect(editor != null, data.selected?.id, data.schedules != null) { scrollToTop() }
        LaunchedEffect(workspace.notice, page.busy) {
            if (saving && !page.busy) {
                if (workspace.notice == "Batch draft saved.") editor = null
                saving = false
            }
        }
        val editing = editor
        val batch = data.selected
        val scheduleBook = data.schedules
        when {
            scheduleBook != null -> BusinessSchedulesScreen(page, workspace, selected, data, scheduleBook, wallet, scrollToTop)
            data.attempt != null && batch == null -> BusinessPanel("Saved batch changes") {
                QuietText(data.attempt.label.ifBlank { data.attempt.kind.label })
                WalletAction("Resume batch save", enabled = canPrepare && !page.busy, action = wallet::resumeBusinessBatch)
            }
            editing != null && canPrepare -> BusinessBatchEditor(editing, data.recipients, page.busy,
                change = { editor = it }, cancel = { editor = null }) {
                saving = true
                wallet.saveBusinessBatch(editing.previous, editing.kind, editing.input)
            }
            batch != null -> BusinessBatchDetail(page, scope, batch, selected.label, canPrepare, wallet) { next ->
                editor = next
            }
            else -> {
                if (!payroll && scope.member.can(selected.id, BusinessDuty.Schedules)) {
                    WalletAction("Schedules", enabled = !page.busy, primary = false, action = wallet::openBusinessSchedules)
                }
                if (canPrepare) {
                    WalletAction(if (payroll) "New pay run" else "New payout batch", enabled = !page.busy) {
                        editor = BatchEditor(null, kind, BusinessBatchInput())
                    }
                    if (!payroll) WalletAction("New reusable batch", enabled = !page.busy, primary = false) {
                        editor = BatchEditor(null, BusinessBatchKind.Template, BusinessBatchInput())
                    }
                }
                if (!scope.active()) StatusText("An active Business plan is required to prepare batches.")
                if (data.entries.isEmpty()) StatusText(if (payroll) "No pay runs for this wallet." else "No payout batches for this wallet.")
                data.entries.forEach { entry ->
                    BusinessPanel(entry.label) {
                        WalletFact("Status", batchStatus(entry.status))
                        entry.totals.forEach { (asset, amount) -> WalletFact(asset.symbol, asset.format(amount)) }
                        WalletAction("Open details", enabled = !page.busy, primary = false) { wallet.openBusinessBatch(entry.id) }
                    }
                }
                if (data.cursor != null) WalletAction("Load more batches", enabled = !page.busy, primary = false, action = wallet::moreBusinessBatches)
            }
        }
    }
}

@Composable
internal fun BusinessBatchEditor(editor: BatchEditor, recipients: List<BusinessRecipientRecord>, busy: Boolean,
    change: (BatchEditor) -> Unit, cancel: () -> Unit, save: () -> Unit) {
    val input = editor.input
    var index by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var csvError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val job = rememberCoroutineScope()
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importing = true
            job.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = checkNotNull(context.contentResolver.openInputStream(uri)).use {
                            it.readNBytes(maximumBusinessBatchCsv + 1)
                        }
                        require(bytes.size <= maximumBusinessBatchCsv) { "Split this CSV into smaller files." }
                        parseBusinessBatchCsv(bytes.decodeToString(throwOnInvalidSequence = true))
                            .also { input.copy(rows = it).encode(editor.kind) }
                    }
                }
                result.onSuccess {
                    change(editor.copy(input = input.copy(rows = it)))
                    index = 0
                    csvError = null
                    error = null
                }.onFailure { csvError = it.message ?: "The batch CSV could not be opened." }
                importing = false
            }
        }
    }
    var pasted by remember { mutableStateOf("") }
    val template = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            importing = true
            job.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                            it.write((businessBatchCsvHeader + "\r\n").encodeToByteArray())
                        }
                    }
                }
                csvError = if (saved.isSuccess) null else "The CSV template could not be saved."
                importing = false
            }
        }
    }
    val locked = busy || importing
    BusinessPanel(editor.kind.label) {
        WalletField(input.label, { if (it.length <= 80) change(editor.copy(input = input.copy(label = it))) }, "Batch label", locked)
        WalletAction("Import batch CSV", enabled = !locked, primary = false) { open.launch(arrayOf("text/*", "application/csv", "*/*")) }
        CopyAction(businessBatchCsvHeader, "Copy CSV column names", sensitive = false, enabled = !locked)
        WalletAction("Save CSV template", enabled = !locked, primary = false) { template.launch("payout-template.csv") }
        WalletField(pasted, {
            if (it.length <= maximumBusinessBatchCsv) {
                pasted = it
                csvError = null
            } else {
                csvError = "Split this CSV into smaller files."
            }
        }, "CSV content (optional)", locked, singleLine = false, maxLines = 4)
        WalletAction("Check CSV content", enabled = !locked && pasted.isNotBlank(), primary = false) {
            runCatching {
                require(pasted.encodeToByteArray().size <= maximumBusinessBatchCsv) { "Split this CSV into smaller files." }
                parseBusinessBatchCsv(pasted).also { input.copy(rows = it).encode(editor.kind) }
            }.onSuccess {
                change(editor.copy(input = input.copy(rows = it)))
                index = 0
                csvError = null
                error = null
                pasted = ""
            }.onFailure { csvError = it.message ?: "The CSV content could not be read." }
        }
        csvError?.let { StatusText(it) }
        val position = index.coerceIn(input.rows.indices)
        val row = input.rows[position]
        QuietText("Payment ${position + 1} of ${input.rows.size}")
        fun replace(next: BusinessBatchEntry) {
            val rows = input.rows.toMutableList().apply { set(position, next) }
            change(editor.copy(input = input.copy(rows = rows)))
            error = null
        }
        BatchRowEditor(row, editor.kind, recipients, locked, ::replace)
        WalletAction("Previous payment", enabled = !locked && position > 0, primary = false) { index = position - 1 }
        WalletAction("Next payment", enabled = !locked && position < input.rows.lastIndex, primary = false) { index = position + 1 }
        WalletAction("Add payment", enabled = !locked && input.rows.size < 100, primary = false) {
            index = input.rows.size
            change(editor.copy(input = input.copy(rows = input.rows + BusinessBatchEntry())))
        }
        WalletAction("Remove current payment", enabled = !locked && input.rows.size > 1, primary = false) {
            val rows = input.rows.toMutableList().apply { removeAt(position) }
            index = position.coerceAtMost(rows.lastIndex)
            change(editor.copy(input = input.copy(rows = rows)))
        }
        error?.let { StatusText(it) }
        WalletAction("Save batch draft", enabled = !locked) {
            try {
                input.encode(editor.kind)
                save()
            } catch (issue: Exception) {
                error = issue.message ?: "Check the payment rows."
            }
        }
        WalletAction("Cancel edit", enabled = !locked, primary = false, action = cancel)
    }
}

@Composable
private fun BatchRowEditor(row: BusinessBatchEntry, kind: BusinessBatchKind, recipients: List<BusinessRecipientRecord>,
    busy: Boolean, change: (BusinessBatchEntry) -> Unit) {
    val templates = recipients.filter { record ->
        record.destination?.let { kind != BusinessBatchKind.Payroll || it.route.privateBatchRoute() } == true
    }
    var pick by remember { mutableStateOf(false) }
    if (templates.isNotEmpty()) WalletAction("Choose trusted recipient", enabled = !busy, primary = false) { pick = true }
    if (pick) {
        AlertDialog(onDismissRequest = { pick = false }, title = { Text("Trusted recipients") }, text = {
            LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(templates, key = BusinessRecipientRecord::id) { record ->
                    WalletAction(record.label, primary = false) {
                        val selected = checkNotNull(record.destination)
                        change(row.copy(label = selected.label, route = selected.route, address = selected.address, recipientId = record.id))
                        pick = false
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { pick = false }) { Text("Cancel") } })
    }
    WalletField(row.label, { if (it.length <= 80) change(row.copy(label = it)) }, "Payment label", busy)
    val routes = BusinessPaymentRoute.entries.filter { kind != BusinessBatchKind.Payroll || it.privateBatchRoute() }
    BusinessChoices("Payment route", routes.map { it to it.label }, row.route, busy) {
        change(row.copy(route = it, recipientId = null, address = ""))
    }
    WalletField(row.address, { if (it.length <= 1024) change(row.copy(address = it, recipientId = null)) },
        "Full destination", busy, KeyboardType.Uri)
    WalletField(row.amount, { if (it.length <= 50) change(row.copy(amount = it)) },
        "Amount in ${row.route.asset.symbol}", busy, KeyboardType.Decimal)
}

@Composable
internal fun BusinessBatchReviewSummary(batch: BusinessBatch, walletName: String, actor: String) {
    BusinessPanel(batch.label) {
        WalletFact("Source wallet", walletName)
        WalletFact("Status", batchStatus(batch.status))
        if (batch.expenseId != null) QuietText("The amount and destination come from the approved expense claim.")
        batch.totals.forEach { (asset, amount) -> WalletFact("Total ${asset.symbol}", asset.format(amount)) }
        if (batch.kind == BusinessBatchKind.Payroll) QuietText("Private destinations are required for every payroll payment.")
        if (batch.review?.actor == actor) QuietText("A signing device reviews each payment after queueing.")
    }
}

@Composable
internal fun BusinessBatchQueueAction(batch: BusinessBatch, actor: String, busy: Boolean, queue: () -> Unit) {
    var clock by remember(batch.review) { mutableLongStateOf(nowMillis()) }
    LaunchedEffect(batch.review) {
        val review = batch.review ?: return@LaunchedEffect
        while (review.current(clock)) {
            delay((review.expiry - nowMillis()).coerceIn(1, 30_000))
            clock = nowMillis()
        }
    }
    val review = batch.review ?: return
    when {
        !review.current(clock) -> StatusText("The review expired. Refresh the current terms.")
        review.actor != actor -> StatusText("Review the current terms with this Business identity before queueing.")
        else -> WalletAction("Queue for wallet review", enabled = !busy, action = queue)
    }
}

@Composable
private fun BusinessBatchDetail(page: WalletPage, scope: BusinessSnapshot, batch: BusinessBatch, name: String,
    canPrepare: Boolean, wallet: WalletViewModel, edit: (BatchEditor) -> Unit) {
    WalletAction("Back to batches", enabled = !page.busy, primary = false, action = wallet::closeBusinessBatch)
    BusinessBatchReviewSummary(batch, name, scope.member.id)
    batch.rows.forEach { row ->
        BusinessPanel(row.label.ifBlank { "Payment ${row.id}" }) {
            WalletFact("Amount", row.route.asset.format(row.amount))
            WalletFact("Status", batchStatus(row.status))
            WalletFact("Payment route", row.route.label)
            QuietText(if (row.route.privateBatchRoute()) "The payment uses a private destination."
                else "The destination and payment are visible on chain.")
            ExactText(row.address)
            row.settledAt?.let { WalletFact("Settled", businessDate(it)) }
            row.settlementId?.let { QuietText("Settlement reference"); ExactText(it) }
            row.reversalOf?.let { QuietText("Original settlement reference"); ExactText(it) }
            if (row.awaitingWallet) {
                val permitted = scope.active() && (canPrepare || scope.member.can(batch.wallet, BusinessDuty.ReviewPayment))
                BusinessBatchWalletAction(page, batch, row, permitted, wallet)
            }
        }
    }
    BusinessBatchQueueAction(batch, scope.member.id, page.busy || !canPrepare, wallet::queueBusinessBatch)
    if (canPrepare && batch.editable) {
        if (batch.termsEditable) WalletAction("Edit batch", primary = false, enabled = !page.busy) {
            edit(BatchEditor(batch, batch.kind, BusinessBatchInput(batch.label, batch.rows.map(BusinessBatchRow::draft))))
        }
        if (batch.kind == BusinessBatchKind.Template) WalletAction("Use this batch", enabled = !page.busy) {
            edit(BatchEditor(null, BusinessBatchKind.Payout, BusinessBatchInput(batch.label, batch.rows.map(BusinessBatchRow::draft))))
        } else WalletAction("Refresh and review current terms", enabled = !page.busy, action = wallet::reviewBusinessBatch)
    }
    if (batch.queued) WalletAction("Check verified settlement", primary = false, enabled = !page.busy, action = wallet::reconcileBusinessBatch)
    if (canPrepare && (batch.hasFailedRows || batch.retryId != null)) {
        WalletAction(if (batch.retryId == null) "Review failed items only" else "Open existing retry",
            primary = false, enabled = !page.busy, action = wallet::retryBusinessBatch)
    }
}

@Composable
internal fun BusinessBatchWalletAction(page: WalletPage, batch: BusinessBatch, row: BusinessBatchRow,
    permitted: Boolean, wallet: WalletViewModel) {
    when {
        !row.route.privateBatchRoute() -> QuietText("This payment is waiting for a signing client that supports its Business route.")
        !permitted -> QuietText("A reviewer assigned to this wallet can prepare its payment proposal.")
        page.walletGroup != batch.wallet -> BusinessSourceWalletAction(page, batch, row, wallet)
        page.walletSigningSeat == null ->
            QuietText("Open the source wallet on one of its signing devices to review this payment.")
        row.route == BusinessPaymentRoute.ZecShielded ->
            WalletAction("Review in signing wallet", enabled = !page.busy) { wallet.openBusinessZecItem(batch, row) }
        page.privateSolana?.privateIdentity == null -> QuietText("Finish setting up private Solana in the source wallet.")
        else -> BusinessPrivateSolanaAction(page, batch, row, wallet)
    }
}

@Composable
private fun BusinessSourceWalletAction(page: WalletPage, batch: BusinessBatch, row: BusinessBatchRow, wallet: WalletViewModel) {
    val source = page.wallets.firstOrNull { it.id == batch.wallet && it.canSignBusinessPayments }
    if (source == null) {
        QuietText("Open the source wallet on one of its signing devices to review this payment.")
        return
    }
    QuietText(if (page.walletGroup == null) "This payment is reviewed in ${source.name}."
        else "This payment is reviewed in ${source.name}. Opening it closes ${page.walletName}.")
    WalletAction("Open ${source.name}", enabled = !page.busy) { wallet.openBusinessSourceWallet(batch, row) }
}

@Composable
private fun BusinessPrivateSolanaAction(page: WalletPage, batch: BusinessBatch, row: BusinessBatchRow, wallet: WalletViewModel) {
    val status = page.privateSolanaRequest.takeIf { page.privateSolanaRequestId == row.privateSolanaProposalId() }
    val existing = status != null || row.proposalId != null
    val label = when (status) {
        PrivateSolanaRequestStatus.Checking -> "Check wallet proposal"
        PrivateSolanaRequestStatus.Ready -> "Open wallet approval"
        else -> if (existing) "Open existing wallet proposal" else "Review in signing wallet"
    }
    status?.let { QuietText(it.text) }
    if (!existing && page.privateSolanaProving?.enabled != true) {
        QuietText("Turn on local proving in the source wallet to prepare this payment.")
    } else if (status != PrivateSolanaRequestStatus.Failed) {
        WalletAction(label, enabled = !page.busy) { wallet.openBusinessSolanaItem(batch, row) }
    }
}

private fun batchStatus(status: String) = when (status) {
    "awaiting-wallet-proposal" -> "Awaiting wallet proposal"
    "failed-final" -> "Failure confirmed"
    "approval-pending" -> "Pending wallet approvals"
    else -> businessStatus(status)
}
