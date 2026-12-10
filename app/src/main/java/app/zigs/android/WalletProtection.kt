package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun ProtectDevice(busy: Boolean, protect: () -> Unit, skip: (() -> Unit)? = null) {
    var confirmingSkip by rememberSaveable { mutableStateOf(false) }
    ScreenTitle("Protect this device",
        "Use your fingerprint, face, or screen lock to protect signing access stored on this device.")
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletAction("Protect this device", enabled = !busy, action = protect)
            if (skip != null) {
                WalletAction("Skip for now", enabled = !busy, primary = false) { confirmingSkip = true }
            }
            QuietText("This protects your saved signing share. Your wallet’s approval rule stays the same.")
        }
    }
    if (confirmingSkip && skip != null) {
        AlertDialog(onDismissRequest = { confirmingSkip = false },
            title = { Text("Continue without a screen lock?") },
            text = { Text("Zigs will open saved wallets without an extra unlock. You can turn on device protection later.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmingSkip = false
                    skip()
                }) { Text("Continue setup") }
            }, dismissButton = {
                TextButton(onClick = { confirmingSkip = false }) { Text("Go back") }
            })
    }
}

@Composable
internal fun UnlockDevice(busy: Boolean, unlock: () -> Unit) {
    ScreenTitle("Unlock Zigs", "Use your fingerprint, face, or screen lock to open your saved wallets.")
    WalletAction("Unlock saved wallets", enabled = !busy, action = unlock)
    Text("Need to recover access?", style = MaterialTheme.typography.titleMedium)
    QuietText("Open Zigs on another device and choose Recover access to use your encrypted recovery file.")
}
