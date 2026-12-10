package app.zigs.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType

private data class RecipientEditor(val current: BusinessRecipientRecord?, val terms: BusinessDestination)

@Composable
internal fun BusinessRecipientsScreen(workspace: BusinessPage, scope: BusinessSnapshot, busy: Boolean, wallet: WalletViewModel,
    scrollToTop: suspend () -> Unit) {
    val allowed = scope.wallets.filter { scope.canOpen(BusinessSection.Recipients, it.id) }
    val selected = allowed.firstOrNull { it.id == workspace.walletId }
    val book = workspace.recipientBook
    if (selected == null || book == null) {
        StatusText("Ask a Business admin for recipient access to this wallet.")
        return
    }

    BusinessChoices("Business wallet", allowed.map { it.id to it.label }, selected.id, busy) {
        wallet.selectBusinessSection(BusinessSection.Recipients, it)
    }
    key(scope.id, selected.id) {
        val active = scope.active()
        val canPropose = active && scope.member.can(selected.id, BusinessDuty.ProposeRecipient)
        val canApprove = active && scope.member.can(selected.id, BusinessDuty.ApproveRecipient)
        var editor by remember { mutableStateOf<RecipientEditor?>(null) }
        var submitted by remember { mutableStateOf(false) }
        LaunchedEffect(workspace.notice, busy) {
            if (submitted && !busy) {
                if (workspace.notice == "Destination submitted for review.") editor = null
                submitted = false
            }
        }
        LaunchedEffect(editor != null, editor?.current?.id) { if (editor != null) scrollToTop() }
        QuietText("A different authorized reviewer approves each new or changed destination.")
        if (!active && (scope.member.can(selected.id, BusinessDuty.ProposeRecipient) ||
                scope.member.can(selected.id, BusinessDuty.ApproveRecipient))) {
            StatusText("An active Business plan is required to change recipients.")
        }
        val attempt = book.attempt
        val currentEditor = editor
        when {
            attempt != null -> {
                BusinessPanel("Saved recipient change") {
                    QuietText("Resume the same change to check whether it reached the Business service.")
                    RecipientTerms("Proposed destination", attempt.destination)
                    WalletAction("Resume recipient change", enabled = canPropose && !busy) {
                        submitted = true
                        wallet.proposeBusinessRecipient(null, attempt.destination)
                    }
                }
            }
            currentEditor != null && canPropose -> {
                RecipientEditPanel(currentEditor, busy, { editor = currentEditor.copy(terms = it) }, { editor = null }) {
                    submitted = true
                    wallet.proposeBusinessRecipient(currentEditor.current, currentEditor.terms)
                }
            }
            canPropose -> WalletAction("Add recipient", enabled = !busy) {
                editor = RecipientEditor(null, BusinessDestination())
            }
        }

        if (book.entries.isEmpty()) StatusText("No trusted recipients saved for this wallet.")
        book.entries.forEach { row ->
            key(row.id) {
                BusinessRecipientReview(row, scope.member.id, busy, canApprove,
                    edit = if (canPropose && attempt == null && !row.shared) ({
                        val terms = row.pending?.destination ?: checkNotNull(row.destination)
                        editor = RecipientEditor(row, terms)
                    }) else null,
                    approve = { wallet.approveBusinessRecipient(row) })
            }
        }
        if (book.cursor != null) WalletAction("Load more recipients", enabled = !busy, primary = false,
            action = wallet::moreBusinessRecipients)
    }
}

@Composable
private fun RecipientEditPanel(editor: RecipientEditor, busy: Boolean, change: (BusinessDestination) -> Unit,
    cancel: () -> Unit, submit: () -> Unit) {
    val original = editor.current?.destination
    val terms = editor.terms
    val address = terms.address.trim()
    val eligible = terms.route.accepts(address)
    BusinessPanel(if (editor.current == null) "Add recipient" else "Propose destination change") {
        original?.let { RecipientTerms("Current destination", it) }
        WalletField(terms.label, { if (it.length <= 80) change(terms.copy(label = it)) }, "Recipient label", busy)
        BusinessDestinationFields(terms, busy, change)
        BusinessChoices("Visibility", RecipientVisibility.entries.map { it to it.label }, terms.visibility, busy) {
            change(terms.copy(visibility = it))
        }
        if (address.isNotEmpty() && !eligible) StatusText("Check the full destination for the selected payment route.")
        if (eligible) RecipientTerms("Proposed destination", terms.copy(address = address))
        WalletAction("Submit destination for review", enabled = !busy && eligible, action = submit)
        WalletAction("Cancel edit", enabled = !busy, primary = false, action = cancel)
    }
}

@Composable
internal fun BusinessDestinationFields(terms: BusinessDestination, busy: Boolean, change: (BusinessDestination) -> Unit) {
    val assets = BusinessPaymentRoute.entries.map { it.asset }.distinct()
    BusinessChoices("Asset", assets.map { it to it.symbol }, terms.route.asset, busy) { asset ->
        change(terms.copy(route = BusinessPaymentRoute.entries.first { it.asset == asset }, address = ""))
    }
    val routes = BusinessPaymentRoute.entries.filter { it.asset == terms.route.asset }
    BusinessChoices("Payment route", routes.map { it to it.label }, terms.route, busy) {
        change(terms.copy(route = it))
    }
    WalletField(terms.address, { if (it.length <= 1024) change(terms.copy(address = it)) },
        "Full destination", busy, KeyboardType.Uri)
}

@Composable
internal fun BusinessRecipientReview(row: BusinessRecipientRecord, actor: String, busy: Boolean, canApprove: Boolean,
    edit: (() -> Unit)?, approve: () -> Unit) {
    val pending = row.pending
    BusinessPanel(row.label) {
        StatusText(if (pending == null) "Approved for payouts" else "Destination change pending")
        if (row.shared) QuietText("Managed in the originating wallet.")
        val current = row.destination
        if (current != null) RecipientTerms("Current destination", current)
        else WalletFact("Current destination", "Awaiting first approval")
        if (pending != null) {
            RecipientTerms("Proposed destination", pending.destination, showName = pending.destination.label != row.label)
            QuietText("Payouts can use this recipient after the destination is approved.")
            if (pending.actor == actor) QuietText("Waiting for another reviewer.")
            else if (!row.shared && canApprove) BusinessConfirm("Approve shown destination",
                "Approve the proposed address, payment route, and visibility for ${pending.destination.label}?",
                busy, approve)
        }
        if (!row.shared && edit != null) WalletAction("Edit recipient", enabled = !busy, primary = false, action = edit)
    }
}

@Composable
private fun RecipientTerms(label: String, terms: BusinessDestination, showName: Boolean = false) {
    QuietText(label)
    if (showName) QuietText(terms.label)
    ExactText(terms.address)
    val network = when {
        terms.route != BusinessPaymentRoute.SolPrivate -> ""
        terms.address.startsWith("solana-mainnet:") -> " · Mainnet"
        else -> " · Devnet"
    }
    QuietText("${terms.route.asset.symbol} · ${terms.route.label}$network · ${terms.visibility.label}")
}
