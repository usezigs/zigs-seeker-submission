package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun WebsiteAccessScreen(page: WalletPage, reload: () -> Unit, disconnect: (WebsiteGrant) -> Unit) {
    ScreenTitle("Connected sites")
    SettingsPanel("Access to this wallet") {
        WalletFact("Wallet", page.walletName)
        page.websiteAccess.reservedOrigin?.let { origin ->
            QuietText("Separate wallet for")
            ExactText(origin)
        }
        when {
            page.websiteAccess.unavailable -> {
                ErrorMessage("The saved site permissions could not be read.")
                WalletAction("Try again", primary = false, enabled = !page.busy, action = reload)
            }
            page.websiteAccess.grants.isEmpty() -> {
                Text("No connected sites", style = MaterialTheme.typography.titleMedium)
                QuietText("Start a connection from a website to share a public Solana Mainnet address.")
            }
            else -> {
                QuietText("Permissions apply to this wallet on this device.")
                page.websiteAccess.grants.forEach { grant ->
                    key(grant.origin) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        WebsiteAccessRow(grant, !page.busy, page.websiteAccess.reservedOrigin == grant.origin) {
                            disconnect(grant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WebsiteAccessRow(grant: WebsiteGrant, enabled: Boolean, separate: Boolean, disconnect: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(grant.origin, style = MaterialTheme.typography.titleMedium)
        QuietText(if (separate) "Separate website wallet · Public Solana Mainnet" else "Public Solana Mainnet")
        ExactText(grant.address)
        TextButton(onClick = disconnect, enabled = enabled,
            modifier = Modifier.semantics { contentDescription = "Disconnect ${grant.origin}" }) {
            Text("Disconnect")
        }
    }
}
