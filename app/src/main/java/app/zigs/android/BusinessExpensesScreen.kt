package app.zigs.android

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ExpenseEditor(val previous: BusinessExpense?, val input: BusinessExpenseInput)

@Composable
internal fun BusinessExpensesScreen(page: WalletPage, workspace: BusinessPage, scope: BusinessSnapshot,
    wallet: WalletViewModel, scrollToTop: suspend () -> Unit) {
    val allowed = scope.wallets.filter { scope.canOpen(BusinessSection.Expenses, it.id) }
    val source = allowed.firstOrNull { it.id == workspace.walletId }
    val claims = workspace.expenses
    if (source == null || claims == null) {
        StatusText("Ask a Business admin for access to this wallet’s expense claims.")
        return
    }
    BusinessChoices("Business wallet", allowed.map { it.id to it.label }, source.id, page.busy) {
        wallet.selectBusinessSection(BusinessSection.Expenses, it)
    }
    key(scope.id, source.id) {
        val canSubmit = scope.active() && scope.member.can(source.id, BusinessDuty.SubmitExpense)
        var editor by remember { mutableStateOf<ExpenseEditor?>(null) }
        var review by remember { mutableStateOf<BusinessExpenseTerms?>(null) }
        val currentEditor = editor
        val reviewed = review
        LaunchedEffect(editor != null, review != null, claims.selected?.id, claims.receipt != null) { scrollToTop() }
        LaunchedEffect(workspace.notice, page.busy) {
            if (!page.busy && workspace.notice == "Claim submitted for review.") {
                editor = null
                review = null
            }
        }
        when {
            claims.attempt != null -> BusinessPanel("Saved claim request") {
                WalletFact("Amount", claims.attempt.terms.route.asset.format(claims.attempt.terms.amount))
                WalletAction("Check saved claim", enabled = canSubmit && !page.busy, action = wallet::resumeBusinessExpense)
            }
            reviewed != null && currentEditor != null && canSubmit -> BusinessExpenseReview(source.label, reviewed, page.busy,
                edit = { review = null }, submit = { wallet.submitBusinessExpense(currentEditor.previous, reviewed) })
            currentEditor != null && canSubmit -> ExpenseClaimEditor(currentEditor, page.busy,
                change = { editor = currentEditor.copy(input = it) }, cancel = { editor = null }, review = { review = it })
            claims.selected != null -> key(claims.selected.id, claims.selected.revision) {
                ExpenseClaimDetails(page, scope, source, claims.selected, claims.receipt, wallet) { claim ->
                    editor = ExpenseEditor(claim, claim.draft())
                }
            }
            else -> {
                if (canSubmit) WalletAction("New claim", enabled = !page.busy) { editor = ExpenseEditor(null, BusinessExpenseInput()) }
                if (!scope.active()) StatusText("An active Business plan is required to submit or review claims.")
                if (claims.rows.isEmpty()) StatusText("No expense claims for this wallet.")
                claims.rows.forEach { claim ->
                    BusinessPanel(claim.title) {
                        WalletFact("Amount", claim.route.asset.format(claim.amount))
                        WalletFact("Status", claim.status.label)
                        WalletAction("Open claim", enabled = !page.busy, primary = false) { wallet.openBusinessExpense(claim.id) }
                    }
                }
                if (claims.cursor != null) WalletAction("Load more claims", enabled = !page.busy, primary = false, action = wallet::moreBusinessExpenses)
            }
        }
    }
}

@Composable
private fun ExpenseClaimEditor(editor: ExpenseEditor, busy: Boolean, change: (BusinessExpenseInput) -> Unit,
    cancel: () -> Unit, review: (BusinessExpenseTerms) -> Unit) {
    val input = editor.input
    val context = LocalContext.current
    val coroutine = rememberCoroutineScope()
    var reading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            reading = true
            coroutine.launch {
                val receipt = withContext(Dispatchers.IO) { runCatching { readBusinessExpenseReceipt(context.contentResolver, uri) } }
                receipt.onSuccess {
                    change(input.copy(receipt = it))
                    error = null
                }.onFailure { error = "Choose a PNG, JPEG, or PDF receipt up to 64 KiB." }
                reading = false
            }
        }
    }
    val locked = busy || reading
    BusinessPanel(if (editor.previous == null) "New expense claim" else "Correct expense claim") {
        WalletField(input.description, { if (it.length <= 500) change(input.copy(description = it)) }, "Description", locked)
        BusinessChoices("Reimbursement route", BusinessPaymentRoute.entries.map { it to it.label }, input.route, locked) {
            change(input.copy(route = it, address = "", amount = ""))
        }
        WalletField(input.address, { if (it.length <= 1024) change(input.copy(address = it)) }, "Full destination", locked, KeyboardType.Uri)
        WalletField(input.amount, { if (it.length <= 50) change(input.copy(amount = it)) },
            "Amount in ${input.route.asset.symbol}", locked, KeyboardType.Decimal)
        if (input.receipt == null) QuietText("Attach a receipt in PNG, JPEG, or PDF format, up to 64 KiB.")
        else WalletFact("Selected receipt", receiptDetails(input.receipt))
        if (reading) StatusText("Reading receipt")
        WalletAction(if (input.receipt == null) "Choose receipt" else "Replace receipt", enabled = !locked, primary = false) {
            picker.launch(BusinessReceiptType.entries.map { it.mime }.toTypedArray())
        }
        error?.let { StatusText(it) }
        WalletAction("Review claim", enabled = !locked) {
            runCatching { input.terms() }.onSuccess(review).onFailure { error = it.message ?: "Check the expense details." }
        }
        WalletAction("Cancel edit", enabled = !locked, primary = false, action = cancel)
    }
}

@Composable
internal fun BusinessExpenseReview(wallet: String, terms: BusinessExpenseTerms, busy: Boolean, edit: () -> Unit, submit: () -> Unit) {
    BusinessPanel("Review expense claim") {
        WalletFact("Source wallet", wallet)
        if (terms.description.isNotBlank()) WalletFact("Description", terms.description)
        WalletFact("Amount", terms.route.asset.format(terms.amount))
        ExpenseDestination(terms.route, terms.address)
        WalletFact("Selected receipt", receiptDetails(terms.receipt))
        QuietText("Submitting uploads this receipt to the Business workspace. Another reviewer must approve the claim.")
        WalletAction("Submit claim for review", enabled = !busy, action = submit)
        WalletAction("Edit claim", enabled = !busy, primary = false, action = edit)
    }
}

@Composable
private fun ExpenseClaimDetails(page: WalletPage, scope: BusinessSnapshot, source: BusinessWallet, claim: BusinessExpense,
    receipt: BusinessExpenseReceiptView?, wallet: WalletViewModel, correct: (BusinessExpense) -> Unit) {
    val active = scope.active()
    val canReview = active && scope.member.can(source.id, BusinessDuty.ReviewExpense)
    val own = scope.member.id == claim.author
    if (receipt != null) {
        ExpenseReceiptPanel(receipt, page.busy, { wallet.closeBusinessExpense(receiptOnly = true) }, wallet::saveBusinessExpenseReceipt)
        return
    }
    WalletAction("Back to claims", enabled = !page.busy, primary = false) { wallet.closeBusinessExpense() }
    BusinessPanel(claim.title) {
        WalletFact("Source wallet", source.label)
        WalletFact("Status", claim.status.label)
        WalletFact("Amount", claim.route.asset.format(claim.amount))
        ExpenseDestination(claim.route, claim.address)
        claim.settlement?.let { QuietText("Settlement reference"); ExactText(it) }
        if (claim.hasReceipt && canReview) WalletAction("Inspect receipt", enabled = !page.busy, primary = false) {
            wallet.inspectBusinessExpenseReceipt(claim)
        }
    }
    if (claim.status == BusinessExpenseStatus.Submitted && own) StatusText("Waiting for another reviewer.")
    if (claim.status == BusinessExpenseStatus.Submitted && canReview && !own) {
        ExpenseDecisionActions(page.busy) { status, reason -> wallet.decideBusinessExpense(claim, status, reason) }
    }
    if (claim.status == BusinessExpenseStatus.Returned && active && own && scope.member.can(source.id, BusinessDuty.SubmitExpense)) {
        WalletAction("Correct returned claim", enabled = !page.busy) { correct(claim) }
    }
    if (claim.status.reimbursable && active && scope.member.can(source.id, BusinessDuty.PreparePayout) && scope.member.can(source.id, BusinessDuty.Payouts)) {
        WalletAction("Open wallet reimbursement", enabled = !page.busy) { wallet.reimburseBusinessExpense(claim) }
    }
    if (claim.history.isNotEmpty()) ExpenseHistory(claim.history)
}

@Composable
private fun ExpenseDestination(route: BusinessPaymentRoute, address: String) {
    WalletFact("Reimbursement route", route.label)
    QuietText(if (route.privateBatchRoute()) "Private destination" else "Destination and payment visible on chain")
    ExactText(address)
}

@Composable
private fun ExpenseDecisionActions(busy: Boolean, decide: (BusinessExpenseStatus, String) -> Unit) {
    var decision by remember { mutableStateOf<BusinessExpenseStatus?>(null) }
    var reason by remember { mutableStateOf("") }
    BusinessConfirm("Approve claim", "The claim can then be opened in the wallet as a reimbursement draft.", busy) {
        decide(BusinessExpenseStatus.Approved, "")
    }
    WalletAction("Return for changes", enabled = !busy, primary = false) { decision = BusinessExpenseStatus.Returned }
    WalletAction("Reject claim", enabled = !busy, primary = false) { decision = BusinessExpenseStatus.Rejected }
    val current = decision ?: return
    val action = if (current == BusinessExpenseStatus.Returned) "Return for changes" else "Reject claim"
    AlertDialog(onDismissRequest = { decision = null }, title = { Text(action) }, text = {
        WalletField(reason, { if (it.length <= 500) reason = it }, "Reason for the submitter", busy)
    }, confirmButton = {
        TextButton(onClick = {
            decide(current, reason)
            decision = null
            reason = ""
        }, enabled = !busy && expenseText(reason).isNotBlank()) { Text(action) }
    }, dismissButton = { TextButton(onClick = { decision = null }) { Text("Cancel") } })
}

@Composable
private fun ExpenseReceiptPanel(shown: BusinessExpenseReceiptView, busy: Boolean, close: () -> Unit,
    save: (android.net.Uri, BusinessExpenseReceiptView) -> Unit) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) result.data?.data?.let { save(it, shown) }
    }
    BusinessPanel("Selected receipt") {
        WalletFact("Claim", shown.claim.title)
        WalletFact("File", receiptDetails(shown.receipt))
        WalletAction("Save receipt", enabled = !busy) {
            picker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(shown.receipt.type.mime).putExtra(Intent.EXTRA_TITLE, "expense-receipt.${shown.receipt.type.extension}"))
        }
        WalletAction("Close receipt", enabled = !busy, primary = false, action = close)
    }
}

@Composable
private fun ExpenseHistory(history: List<BusinessExpenseEvent>) {
    var expanded by remember { mutableStateOf(false) }
    WalletAction(if (expanded) "Hide claim history" else "Show claim history", primary = false) { expanded = !expanded }
    if (expanded) BusinessPanel("Claim history") {
        history.asReversed().forEach { event ->
            WalletFact(if (event.status == BusinessExpenseStatus.Submitted) "Submitted" else event.status.label, businessDate(event.at))
            event.reason?.let { QuietText(it) }
        }
    }
}

private fun receiptDetails(receipt: BusinessExpenseReceipt) = "${receipt.type.label} · ${receipt.size} bytes"
