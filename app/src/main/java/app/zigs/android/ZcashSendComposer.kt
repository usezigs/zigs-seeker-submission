package app.zigs.android

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

private const val maxRecipients = 8
private const val marginalZecFee = 5_000L
private const val priorityZecFactor = 10L

internal data class MaximumZecPayment(val amount: Long, val fee: Long?)

internal fun maximumZecPayment(balance: JSONObject?, network: WalletNetwork, address: String,
    priority: Boolean = false,
): MaximumZecPayment? {
    val amount = balance?.whole("max_send") ?: return null
    val entered = address.trim()
    val decoded = if (entered.isEmpty()) "" else checkedPayeeAddress(entered) ?: return null
    val transparent = network.isTransparentAddress(decoded)
    if (decoded.isNotEmpty() && !transparent && !decoded.startsWith(network.addressPrefix)) return null
    val extra = if (transparent) marginalZecFee else 0L
    val standard = balance.whole("max_fee")
    if (priority && standard == null) return null
    val factor = if (priority) priorityZecFactor else 1L
    val increase = (factor - 1) * (standard ?: 0L) + factor * extra
    return MaximumZecPayment((amount - increase).coerceAtLeast(0L), standard?.plus(extra)?.times(factor))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ZcashSendForm(
    page: WalletPage, rows: List<RecipientForm>, change: (List<RecipientForm>) -> Unit,
    addressBook: () -> Unit, importRequest: (@Composable () -> Unit)? = null,
    walletNote: String = "", editWalletNote: ((String) -> Unit)? = null,
    openPlans: (() -> Unit)? = null, recheckPlan: (() -> Unit)? = null,
    priority: Boolean = false, changePriority: ((Boolean) -> Unit)? = null, renewalMode: ZecRenewalMode? = null,
    discardSavedDraft: (() -> Unit)? = null,
    lookupNames: (suspend (Set<String>, Boolean) -> Map<String, ZcashNamePreview>)? = null,
    openEarlierPayment: ((String?) -> Unit)? = null,
    check: (Map<String, String>) -> Unit,
) {
    var batchChosen by rememberSaveable(page.walletGroup) { mutableStateOf(false) }
    var confirmSingle by remember(page.walletGroup) { mutableStateOf(false) }
    var pasting by remember(page.walletGroup) { mutableStateOf(false) }
    val multiple = batchChosen || rows.size > 1
    val access = page.batchAccess?.access()
    val canStartBatch = openPlans == null || access == ProToolAccess.Allowed
    val maximum = page.balance?.whole("max_send")
    val available = page.balance?.whole("spendable")
    val current = page.zcashHistoryCurrent && page.connectionError == null
    val syncing = maximum == null || page.pairedZcash && !current
    val sendBlock = zecSendBlock(page.payments, page.zecSendHolds)
    val rowNames = rows.map { row -> if (lookupNames != null && row.name == null) zcashNameOf(row.address) else null }
    val aliases = rowNames.filterNotNull().toSet()
    var nameRetry by remember(page.walletGroup, aliases) { mutableStateOf(0) }
    val namePreviews by produceState<Map<String, ZcashNamePreview>>(
        emptyMap(), page.walletGroup, aliases, current, page.error, nameRetry,
    ) {
        value = emptyMap()
        if (lookupNames != null && aliases.isNotEmpty() && current) {
            delay(300)
            val previews = lookupNames(aliases, nameRetry > 0)
            coroutineContext.ensureActive()
            value = previews
        }
    }
    val amounts = rows.map { runCatching { zatoshi(it.amount) }.getOrNull() }
    val recipient = rows.singleOrNull()?.address.orEmpty()
    val feeAddress = if (rowNames.singleOrNull() != null) "" else recipient
    val limit = remember(page.balance, page.rules.network, multiple, current, feeAddress, priority) {
        if (multiple || !current) null else maximumZecPayment(page.balance, page.rules.network, feeAddress, priority)
    }
    val enteredAmount = amounts.singleOrNull()
    val exceedsLimit = limit != null && enteredAmount != null && enteredAmount > limit.amount
    val feeExhaustsBalance = limit?.amount == 0L && maximum != null && maximum > 0L

    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            QuietText("Private ZEC on ${page.rules.network.label}.")
            if (sendBlock != null) {
                StatusText(sendBlock.message)
                openEarlierPayment?.let { open ->
                    WalletAction(if (sendBlock.paymentId == null) "View approvals" else "Review payment",
                        primary = false, enabled = !page.busy) { open(sendBlock.paymentId) }
                }
            }
            when (renewalMode) {
                ZecRenewalMode.SameInputs -> QuietText("This proposal uses the original payment’s funds and needs new approvals.")
                ZecRenewalMode.Fresh -> QuietText("Review the payment details and current fee before requesting new approvals.")
                null -> Unit
            }
            if (syncing) StatusText(if (page.connectionError == null) "Syncing your wallet…" else "Balance unavailable")
            else if (maximum == 0L) StatusText("Receive ZEC before sending.")
            ComposerChoices("Recipients", listOf("One", "Multiple"), if (multiple) 1 else 0, !page.busy,
                unavailableChoice = 1.takeUnless { canStartBatch || multiple }) { index ->
                if (index == 1) {
                    if (openPlans == null || page.batchAccess?.access() == ProToolAccess.Allowed) batchChosen = true
                }
                else if (rows.drop(1).any { it != RecipientForm() }) confirmSingle = true
                else {
                    batchChosen = false
                    change(rows.take(1))
                }
            }
            if (!multiple && !canStartBatch) ProToolAccessNotice(access, "Paying several recipients at once is part of Pro.",
                page.busy, openPlans, recheckPlan)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = addressBook, enabled = !page.busy) { Text("Address book") }
                importRequest?.invoke()
            }
            rows.forEachIndexed { index, row ->
                val set = { next: RecipientForm -> change(rows.mapIndexed { i, saved -> if (i == index) next else saved }) }
                val name = rowNames[index]
                ZcashRecipientFields(row, index.takeIf { rows.size > 1 }, page.busy, set, lookupNames != null,
                    maxAmount = limit?.amount?.takeIf { it > 0 },
                    namePreview = name?.let {
                        { ZcashNameHint(it, namePreviews[it], current, page.busy) { nameRetry++ } }
                    },
                    saved = {
                        SavedRecipientPicker(page, setOf(RecipientDestination.zec(page.rules.network))) {
                            set(row.copy(address = it, name = null))
                        }
                    },
                    remove = if (rows.size > 1) { { change(rows.filterIndexed { i, _ -> i != index }) } } else null,
                    request = if (looksLikeZcashPaymentRequest(row.address)) {
                        {
                            val parsed = remember(row.address, page.rules.network) {
                                readZcashPaymentRequest(row.address, page.rules.network)
                            }
                            PastedZcashRequestPreview(page, parsed, maxRecipients - rows.size + 1,
                                "Using this request replaces this recipient’s address, amount and memo.") {
                                change(rows.take(index) + it + rows.drop(index + 1))
                            }
                        }
                    } else null)
                if (index < rows.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            if (rows.size == 1 && !multiple) {
                val singleRow = rows.single()
                val maxZat = limit?.amount?.takeIf { it > 0L }
                val presets = if (maxZat != null) {
                    listOf(
                        "25%" to formatZec(maxZat / 4).removeSuffix(" ZEC"),
                        "50%" to formatZec(maxZat / 2).removeSuffix(" ZEC"),
                        "75%" to formatZec((maxZat * 3) / 4).removeSuffix(" ZEC"),
                        "MAX" to formatZec(maxZat).removeSuffix(" ZEC"),
                    )
                } else emptyList()
                ZigsTactileNumpad(
                    value = singleRow.amount,
                    symbol = "ZEC",
                    onValueChange = { next -> change(listOf(singleRow.copy(amount = next))) },
                    enabled = !page.busy,
                    quickFractions = presets,
                )
            }
            if (multiple) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WalletAction("Add recipient", Modifier.weight(1f), primary = false, enabled = !page.busy && rows.size < maxRecipients) {
                    change(rows + RecipientForm())
                }
                WalletAction("Paste recipient list", Modifier.weight(1f), primary = false, enabled = !page.busy) { pasting = true }
            }
            ZcashPaymentOptions(page.busy, rows, change, walletNote, editWalletNote)
            changePriority?.let { edit ->
                ComposerChoices("Network fee", listOf("Standard", "Priority"), if (priority) 1 else 0, !page.busy) { index ->
                    val next = index == 1
                    if (next != priority && limit != null && enteredAmount == limit.amount) {
                        val nextMax = maximumZecPayment(page.balance, page.rules.network, feeAddress, next)?.amount
                        if (nextMax != null && nextMax > 0) {
                            change(listOf(rows.single().copy(amount = formatZec(nextMax).removeSuffix(" ZEC"))))
                        }
                    }
                    edit(next)
                }
                if (priority) QuietText("Priority costs 10 times the standard fee. The fee is public on Zcash and can make this payment easier to identify.")
            }
        }
    }
    if (discardSavedDraft != null) {
        val saved = page.savedZcashSendDraft?.takeUnless { ZcashSendDraft.expired(it.savedAt, nowMillis()) }
        val warning = page.zcashSendDraftError
        val visible = saved?.fields == ZcashSendFields(rows, walletNote, priority)
        if (visible || warning != null) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            StatusText(warning ?: "Draft saved on this device for 24 hours.")
            TextButton(onClick = discardSavedDraft, enabled = !page.busy) { Text("Discard draft") }
        }
    }
    ZcashSendEstimate(page, rows, amounts, available, current, priority,
        maxFee = limit?.takeIf { enteredAmount == it.amount && it.amount > 0L }?.fee)
    if (feeExhaustsBalance) StatusText("The available balance does not cover the fee for this recipient.")
    else if (exceedsLimit) StatusText("This amount exceeds the maximum for this recipient. Use Max or enter a lower amount.")
    if (amounts.zip(rows).any { (amount, row) -> amount == null && row.amount.isNotBlank() }) {
        StatusText("Enter a positive ZEC amount with up to 8 decimal places.")
    }
    val displayedNames = namePreviews.mapNotNull { (name, preview) ->
        (preview as? ZcashNamePreview.Resolved)?.let { name to it.address }
    }.toMap()
    val complete = aliases.all(displayedNames::containsKey) && rows.isNotEmpty() && amounts.all { it != null } && rows.all {
        it.address.isNotBlank() && !looksLikeZcashPaymentRequest(it.address)
    }
    val readyToCheck = !page.busy && !syncing && sendBlock == null && maximum != null && maximum > 0 && complete &&
        !exceedsLimit && !feeExhaustsBalance && walletNote.trim().length <= walletNoteLimit
    if (readyToCheck) {
        ZigsSlideToConfirm(
            label = "Slide to review payment",
            enabled = true,
            onConfirm = { check(displayedNames) },
        )
        TextButton(onClick = { check(displayedNames) }, modifier = Modifier.fillMaxWidth()) {
            Text("Check payment")
        }
    } else {
        WalletAction(if (page.busy) "Checking…" else "Check payment", enabled = false) { check(displayedNames) }
    }

    if (confirmSingle) AlertDialog(onDismissRequest = { confirmSingle = false }, title = { Text("Keep only the first recipient?") },
        text = { Text("The other recipients and their amounts and memos will be removed.") },
        confirmButton = {
            TextButton(onClick = {
                batchChosen = false
                confirmSingle = false
                change(rows.take(1))
            }) { Text("Use one recipient") }
        }, dismissButton = { TextButton(onClick = { confirmSingle = false }) { Text("Keep all recipients") } })
    if (pasting) PasteZcashRecipients(page, lookupNames != null, { pasting = false }) {
        change(it)
        pasting = false
    }
}

@Composable
private fun ZcashRecipientFields(row: RecipientForm, index: Int?, busy: Boolean, change: (RecipientForm) -> Unit,
    acceptNames: Boolean,
    maxAmount: Long?, namePreview: (@Composable () -> Unit)?, saved: @Composable () -> Unit,
    remove: (() -> Unit)?, request: (@Composable () -> Unit)?,
) {
    val context = LocalContext.current
    var emptyClipboard by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        index?.let { Text("Recipient ${it + 1}", style = MaterialTheme.typography.titleMedium) }
        val recipient = if (index == null) "Recipient" else "Recipient ${index + 1}"
        val label = if (acceptNames) "$recipient address or Zcash name" else "$recipient address"
        WalletField(row.address, {
            emptyClipboard = false
            change(row.copy(address = it, name = null))
        }, label, busy, KeyboardType.Uri, trailing = {
            TextButton(enabled = !busy, onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val text = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
                emptyClipboard = text.isEmpty()
                if (!emptyClipboard) change(row.copy(address = text, name = null))
            }) { Text("Paste") }
        })
        if (emptyClipboard) StatusText("There’s no text to paste.")
        namePreview?.invoke()
        row.name?.let { QuietText("Kept from the earlier proposal: $it.zec") }
        saved()
        request?.invoke()
        WalletField(row.amount, { change(row.copy(amount = it)) },
            if (index == null) "Amount in ZEC" else "Recipient ${index + 1} amount in ZEC", busy, KeyboardType.Decimal,
            trailing = maxAmount?.let { maximum ->
                { TextButton(enabled = !busy, onClick = { change(row.copy(amount = formatZec(maximum).removeSuffix(" ZEC"))) }) {
                    Text("Max")
                } }
            })
        remove?.let { TextButton(onClick = it, enabled = !busy) { Text("Remove recipient") } }
    }
}

@Composable
private fun ZcashNameHint(name: String, preview: ZcashNamePreview?, current: Boolean, busy: Boolean, retry: () -> Unit) {
    when (preview) {
        null -> StatusText(if (current) "Looking up $name.zec…" else "Sync your wallet to check $name.zec.")
        is ZcashNamePreview.Unavailable -> {
            StatusText(preview.reason)
            TextButton(onClick = retry, enabled = !busy) { Text("Check name again") }
        }
        is ZcashNamePreview.Resolved -> {
            StatusText("Address for $name.zec")
            ExactText(preview.address)
            preview.notice?.let { QuietText(it) }
        }
    }
}

@Composable
private fun PasteZcashRecipients(page: WalletPage, acceptNames: Boolean, dismiss: () -> Unit,
    replace: (List<RecipientForm>) -> Unit,
) {
    var pasted by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val isRequest = looksLikeZcashPaymentRequest(pasted)
    val request = remember(pasted, page.rules.network) {
        if (isRequest) readZcashPaymentRequest(pasted, page.rules.network) else null
    }
    val ready = request as? ZcashPaymentRequest.Ready
    val canUse = ready != null && ready.recipients.size <= maxRecipients && ready.reviewBlocker(page) == null
    AlertDialog(onDismissRequest = dismiss, title = { Text("Paste recipient list") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val recipient = if (acceptNames) "address or Zcash name" else "address"
            if (!isRequest) QuietText("Paste a payment request link or enter one $recipient and ZEC amount per line. " +
                "You can include a memo after the amount.")
            WalletField(pasted, { pasted = it; error = null }, "Recipient list", busy = page.busy, singleLine = false,
                maxLines = if (isRequest) 2 else 4)
            if (isRequest) PastedZcashRequestPreview(page, request, maxRecipients,
                "Using this request replaces the recipients in this draft.")
            error?.let { StatusText(it) }
        }
    }, confirmButton = {
        if (isRequest) TextButton(enabled = canUse && !page.busy, onClick = {
            ready?.let { replace(it.recipients.map(ZcashRequestRecipient::form)) }
        }) { Text("Use request details") }
        else TextButton(enabled = pasted.isNotBlank() && !page.busy, onClick = {
            runCatching { readZcashRecipientList(pasted) }.onSuccess(replace).onFailure { error = it.message }
        }) { Text("Use recipient list") }
    }, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

private val recipientSeparator = Regex("\\s*[,;\\t]\\s*|\\s+")
private val ambiguousAmount = Regex("^[0-9.]+,[0-9]")
private fun String.trimRecipientSeparators() = trimStart { it.isWhitespace() || it == ',' || it == ';' }

private fun recipientField(line: String): Pair<String, String> {
    val text = line.trimRecipientSeparators()
    val split = recipientSeparator.find(text) ?: return text to ""
    return text.substring(0, split.range.first) to text.substring(split.range.last + 1)
}

private fun readZcashRecipientList(text: String): List<RecipientForm> {
    val rows = mutableListOf<RecipientForm>()
    text.lineSequence().forEachIndexed { index, raw ->
        val line = raw.trim()
        if (line.isEmpty()) return@forEachIndexed
        val (address, fields) = recipientField(line)
        val (amount, memo) = recipientField(fields)
        if (rows.isEmpty() && address.equals("address", ignoreCase = true) && amount.startsWith("amount", ignoreCase = true)) {
            return@forEachIndexed
        }
        require(rows.size < maxRecipients) { "A payment can have up to eight recipients." }
        require(!ambiguousAmount.containsMatchIn(fields.trimRecipientSeparators())) {
            "Line ${index + 1} has an ambiguous amount. Use a decimal point."
        }
        require(address.isNotEmpty() && runCatching { zatoshi(amount) }.isSuccess) {
            "Line ${index + 1} needs an address and a valid ZEC amount."
        }
        require(memo.encodeToByteArray().size <= 512) { "The memo on line ${index + 1} is too long." }
        rows += RecipientForm(address, amount, memo)
    }
    require(rows.isNotEmpty()) { "Enter at least one recipient." }
    return rows
}

@Composable
private fun ZcashPaymentOptions(busy: Boolean, rows: List<RecipientForm>, change: (List<RecipientForm>) -> Unit,
    walletNote: String, editWalletNote: ((String) -> Unit)?,
) {
    val hasMemo = rows.any { it.memo.isNotEmpty() }
    val hasNote = walletNote.isNotEmpty()
    var expanded by rememberSaveable { mutableStateOf(hasMemo || hasNote) }
    LaunchedEffect(hasMemo) { if (hasMemo) expanded = true }
    val label = if (editWalletNote != null) "Memo and wallet note" else "Recipient memo"
    val detail = when {
        hasMemo && hasNote -> "Memo and wallet note included"
        hasMemo -> "Memo included"
        hasNote -> "Wallet note included"
        else -> null
    }
    SettingsLink(label, { expanded = !expanded }, detail, open = expanded)
    if (expanded) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEachIndexed { index, row ->
            val label = if (rows.size == 1) "Memo, optional" else "Recipient ${index + 1} memo, optional"
            WalletField(row.memo, { memo ->
                change(rows.mapIndexed { i, saved -> if (i == index) saved.copy(memo = memo) else saved })
            }, label, busy)
        }
        QuietText("The recipient, this wallet’s devices, and anyone with the wallet invite can read a memo. " +
            "Public addresses can’t receive memos.")
        editWalletNote?.let { edit ->
            WalletField(walletNote, edit, "Wallet note (optional)", busy)
            QuietText("Encrypted for this wallet’s devices and anyone with its invite link. The recipient’s memo is separate.")
            if (walletNote.trim().length > walletNoteLimit) {
                StatusText("Use $walletNoteLimit characters or fewer for the wallet note.")
            }
        }
    }
}

@Composable
private fun ZcashSendEstimate(page: WalletPage, rows: List<RecipientForm>, amounts: List<Long?>,
    available: Long?, current: Boolean, priority: Boolean, maxFee: Long?,
) {
    val transparent = rows.count { page.rules.network.isTransparentAddress(it.address.trim()) }
    // Baseline ZIP 317 estimate with change. The native engine selects inputs and calculates the review fee.
    val factor = if (priority) priorityZecFactor else 1L
    val fee = maxFee ?: factor * marginalZecFee * (maxOf(2, rows.size - transparent + 1) + transparent)
    val total = if (amounts.isNotEmpty() && amounts.all { it != null }) amounts.filterNotNull().sum() + fee else null
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietText("Leaves the wallet (estimate)")
            Text(total?.let(::formatZec) ?: "—", style = MaterialTheme.typography.headlineMedium)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            WalletFact(if (priority) "Priority fee (estimate)" else "Network fee (estimate)", formatZec(fee))
            WalletFact("Approvals needed", page.rules.summary)
            WalletFact(if (available != null && !current) "Last known available" else "Available",
                available?.let(::formatZec) ?: "Unavailable")
        }
    }
}
