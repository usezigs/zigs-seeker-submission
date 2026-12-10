package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

private data class AddressBookEditor(val previous: Recipient?, val input: RecipientInput)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AddressBook(
    page: WalletPage, limitedToZcash: Boolean, save: (Recipient?, RecipientInput) -> Unit, remove: (Recipient) -> Unit,
    pin: (Recipient) -> Unit, use: ((Recipient) -> Unit)?,
) {
    var search by rememberSaveable { mutableStateOf("") }
    var pinnedFirst by rememberSaveable { mutableStateOf(true) }
    var editor by remember { mutableStateOf<AddressBookEditor?>(null) }
    var deletion by remember { mutableStateOf<Recipient?>(null) }
    var saving by remember { mutableStateOf(false) }
    var pickerError by remember { mutableStateOf<String?>(null) }
    val destinations = RecipientDestination.entries.filter { !limitedToZcash || it.asset == ReceiveAsset.Zec }
    val saved = page.recipients.filter { it.destination in destinations }
    val visible = saved.matchingRecipients(search, pinnedFirst)
    val bookAvailable = page.recipientBookError == null

    LaunchedEffect(page.recipientRevision) {
        if (saving) {
            editor = null
            saving = false
        }
    }

    ScreenTitle("Address book", "Save payment recipients on this device.")
    page.recipientBookError?.let { StatusText(it) }
    pickerError?.let { StatusText(it) }
    WalletAction("Add recipient", enabled = !page.busy && bookAvailable) {
        saving = false
        editor = AddressBookEditor(null, RecipientInput("", "", RecipientDestination.zec(page.rules.network)))
    }
    editor?.let { shown ->
        RecipientEditorPanel(shown, destinations, page.busy, if (saving) page.error else null,
            { editor = shown.copy(input = it) }, {
            saving = false
            editor = null
        }) {
            saving = true
            save(shown.previous, shown.input)
        }
    }
    if (saved.isNotEmpty()) {
        WalletField(search, { search = it }, "Search payment recipients", page.busy)
        ComposerChoices("Sort recipients", listOf("Pinned first", "Name (A–Z)"), if (pinnedFirst) 0 else 1, !page.busy) {
            pinnedFirst = it == 0
        }
    }
    when {
        !bookAvailable -> Unit
        saved.isEmpty() -> SettingsPanel("No saved recipients") {
            QuietText("Save an address once and pick it by name in Send.")
        }
        visible.isEmpty() -> SettingsPanel("No matching recipients") {
            WalletAction("Clear search", primary = false, action = { search = "" })
        }
        else -> visible.forEach { recipient ->
            key(recipient.id) {
                val useInSend = use?.takeIf { recipient.destination == RecipientDestination.zec(page.rules.network) }
                RecipientCard(recipient, page.busy, edit = {
                    saving = false
                    editor = AddressBookEditor(recipient, RecipientInput(recipient.name, recipient.address, recipient.destination))
                }, remove = { deletion = recipient }, pin = { pin(recipient) }, use = useInSend?.let { select ->
                    { shown: Recipient ->
                        try {
                            select(shown.copy(address = checkedRecipientAddress(shown.address, shown.destination)))
                        } catch (failure: Exception) {
                            pickerError = failure.message ?: "Check the saved address before continuing."
                        }
                    }
                })
            }
        }
    }
    deletion?.let { recipient ->
        AlertDialog(onDismissRequest = { deletion = null }, title = { Text("Remove recipient?") },
            text = { Text("Remove ${recipient.name} from this address book? Existing payments and drafts stay as they are.") },
            confirmButton = {
                TextButton(onClick = { remove(recipient); deletion = null }, enabled = !page.busy) { Text("Remove recipient") }
            }, dismissButton = { TextButton(onClick = { deletion = null }) { Text("Keep recipient") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecipientCard(recipient: Recipient, busy: Boolean, edit: () -> Unit, remove: () -> Unit,
    pin: () -> Unit, use: ((Recipient) -> Unit)?) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(recipient.name, style = MaterialTheme.typography.titleMedium)
            QuietText(recipient.destination.label)
            ExactText(recipient.address)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CopyAction(recipient.address, "Copy address", sensitive = true, enabled = !busy, modifier = Modifier)
                val pinLabel = if (recipient.pinned) "Unpin" else "Pin"
                TextButton(onClick = pin, enabled = !busy,
                    modifier = Modifier.semantics { contentDescription = "$pinLabel ${recipient.name}" }) { Text(pinLabel) }
                TextButton(onClick = edit, enabled = !busy,
                    modifier = Modifier.semantics { contentDescription = "Edit ${recipient.name}" }) { Text("Edit") }
                TextButton(onClick = remove, enabled = !busy,
                    modifier = Modifier.semantics { contentDescription = "Remove ${recipient.name}" }) { Text("Remove") }
                if (use != null) TextButton(onClick = { use(recipient) }, enabled = !busy) { Text("Send") }
            }
        }
    }
}

@Composable
private fun RecipientEditorPanel(shown: AddressBookEditor, destinations: List<RecipientDestination>, busy: Boolean,
    error: String?, edit: (RecipientInput) -> Unit, close: () -> Unit, save: () -> Unit) {
    val input = shown.input
    var kindsOpen by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!busy) close() },
        title = { Text(if (shown.previous == null) "New recipient" else "Edit recipient") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                WalletField(input.name, { if (it.length <= 80) edit(input.copy(name = it)) }, "Name on this device", busy)
                WalletFact("Destination", input.destination.label)
                WalletAction("Change destination", primary = false, enabled = !busy) { kindsOpen = true }
                DropdownMenu(expanded = kindsOpen, onDismissRequest = { kindsOpen = false }) {
                    destinations.forEach { destination ->
                        DropdownMenuItem(text = { Text(destination.label) }, onClick = {
                            kindsOpen = false
                            edit(input.copy(destination = destination))
                        })
                    }
                }
                WalletField(input.address, { if (it.length <= 2048) edit(input.copy(address = it)) },
                    "Full payment address", busy, KeyboardType.Uri, singleLine = false, maxLines = 4)
                error?.let { StatusText(it) }
            }
        },
        confirmButton = {
            TextButton(onClick = save, enabled = !busy && input.name.isNotBlank() && input.address.isNotBlank()) {
                Text("Save recipient")
            }
        }, dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("Cancel") } })
}

@Composable
internal fun SavedRecipientPicker(page: WalletPage, destinations: Set<RecipientDestination>, select: (String) -> Unit) {
    val entries = page.recipients.filter { it.destination in destinations }
    if (entries.isEmpty() || page.recipientBookError != null) return
    val currentEntries by rememberUpdatedState(entries)
    var open by remember(destinations, page.walletGroup) { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    TextButton(onClick = { search = ""; error = null; open = true }, enabled = !page.busy) { Text("From Address book") }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Choose a saved recipient") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WalletField(search, { search = it }, "Search saved recipients", page.busy)
                val visible = entries.matchingRecipients(search, pinnedFirst = true)
                if (visible.isEmpty()) QuietText("No matching recipients")
                error?.let { StatusText(it) }
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(visible, key = Recipient::id) { recipient ->
                        TextButton(onClick = {
                            try {
                                require(currentEntries.any { it == recipient }) { "This recipient changed. Choose it again." }
                                select(checkedRecipientAddress(recipient.address, recipient.destination))
                                open = false
                            } catch (failure: Exception) {
                                error = failure.message ?: "Check the saved address before continuing."
                            }
                        }, enabled = !page.busy) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(recipient.name, style = MaterialTheme.typography.titleMedium)
                                QuietText(recipient.destination.label)
                                ExactText(recipient.address)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
    )
}
