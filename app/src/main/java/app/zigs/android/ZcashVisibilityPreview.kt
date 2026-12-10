package app.zigs.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp

// Keep these checked Zcash output disclosures aligned with web/visibility-model.js.
internal enum class ZcashVisibilityRoute(val label: String, val outside: List<String>, val recipient: List<String>) {
    Shielded("Private Zcash", listOf("Transaction timing, fees, action count, and expiry"),
        listOf("Their received amount and any memo")),
    Transparent("Transparent Zcash output", listOf("Transparent destination and its amount", "Transaction timing and fees"),
        listOf("Their received amount and public destination")),
    Mixed("Public and private Zcash outputs", listOf("Public destinations and their amounts", "Transaction timing and fees"),
        listOf("Public recipients receive ZEC at a visible address",
            "Private recipients can read their own received amounts and memos")),
}

private enum class VisibilityAudience(val label: String) {
    Outside("Outside observers"), Recipient("Recipient"), Members("Wallet members"), Provider("Service providers");

    fun details(route: ZcashVisibilityRoute, pairedWallet: Boolean): List<String> = when (this) {
        Outside -> route.outside
        Recipient -> route.recipient
        Members -> listOf(if (pairedWallet)
            "Payment proposals and approvals in the devices’ exchanged wallet updates"
        else "Payment proposals, recipients, amounts, and approval activity available to wallet members")
        Provider -> listOf("Connection metadata and requested chain data")
    }
}

@Composable
internal fun ZcashVisibilityPreview(route: ZcashVisibilityRoute, forRequest: Boolean = false, pairedWallet: Boolean = false) {
    var audience by rememberSaveable { mutableStateOf(VisibilityAudience.Outside) }
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Visibility preview", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                QuietText("Audience")
                VisibilityAudiencePicker(audience) { audience = it }
            }
            QuietText(route.label)
            val details = audience.details(route, pairedWallet)
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                details.forEach {
                    if (details.size == 1) Text(it, style = MaterialTheme.typography.bodyMedium)
                    else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("•", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium)
                        Text(it, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            QuietText(if (forRequest) "Opening a request never authorizes a transfer."
                else "A public destination exposes its address and amount even when you pay from a private balance.")
        }
    }
}

@Composable
private fun VisibilityAudiencePicker(audience: VisibilityAudience, select: (VisibilityAudience) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .semantics {
                    onClick(label = "Choose visibility audience", action = null)
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                },
            shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, colors.outline),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.background, contentColor = colors.onSurface),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(audience.label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                Box(Modifier.rotate(if (expanded) -90f else 90f)) {
                    Glyph(R.drawable.zigs_chevronright, tint = colors.onSurfaceVariant)
                }
            }
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.width(maxWidth)) {
            VisibilityAudience.entries.forEach { option ->
                DropdownMenuItem(text = { Text(option.label, style = MaterialTheme.typography.bodyMedium) },
                    modifier = Modifier.semantics { selected = option == audience }, onClick = {
                        expanded = false
                        select(option)
                    })
            }
        }
    }
}
