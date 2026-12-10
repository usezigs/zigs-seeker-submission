package app.zigs.android

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp

private tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}

private fun parseBalance(raw: String?): Double =
    raw?.replace(",", "")?.trim()?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0

@Composable
internal fun FlexaSpendScreen(
    page: WalletPage,
    onTransactionRequest: (FlexaCheckoutRequest) -> Unit,
    onPayViaSend: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    var privacyAccepted by rememberSaveable { mutableStateOf(false) }
    var statusMessage by rememberSaveable { mutableStateOf<String?>(null) }

    val configured = FlexaSpendBridge.isConfigured
    val isSharedVault = page.rules.approvals > 1
    val walletId = page.walletGroup.orEmpty().ifBlank { "zigs-vault" }
    val walletName = page.walletName.ifBlank { "Zigs Vault" }

    val zecSpendable = (page.balance?.whole("spendable") ?: 0L).toDouble() / 100_000_000.0
    val balances = mapOf(
        FlexaAsset.Zec to zecSpendable.coerceAtLeast(0.0),
        FlexaAsset.Sol to parseBalance(page.publicSolanaBalance?.sol),
        FlexaAsset.Usdc to parseBalance(page.publicSolanaBalance?.usdc),
    )

    ScreenTitle("Flexa", "Instant retail & online spending · ZEC, SOL & USDC")

    SettingsPanel("Spend privately at thousands of merchants") {
        QuietText(
            "Pay in store with a live flexcode or online via QR without card numbers, " +
                "pre-funded balances, or sharing private keys. Your device signs and broadcasts directly.",
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlexaAsset.entries.forEach { asset ->
                Text(
                    asset.symbol,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (isSharedVault) {
            StatusText(
                "This is a ${page.rules.approvals}-of-${page.rules.devices} vault. " +
                    "Flexa POS checkouts expire quickly; keep co-signers ready or use a 1-of-1 pocket for instant taps.",
            )
        }
    }

    SettingsPanel("Privacy & deshielding notice") {
        QuietText(
            "Paying with ZEC sends a shielded-to-transparent transfer to Flexa's settlement address. " +
                "Flexa handles optional identity verification directly and never receives your private keys or addresses.",
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Checkbox(
                checked = privacyAccepted,
                onCheckedChange = {
                    ZigsHapticGrammar.tick(view)
                    privacyAccepted = it
                },
            )
            Text(
                "I understand Flexa receives my checkout session and IP when opened.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
        }
    }

    SettingsPanel(if (configured) "Flexa Spend SDK ready" else "Flexa key required for live POS") {
        if (configured) {
            WalletAction(
                "Open Flexa Pay",
                enabled = !page.busy && privacyAccepted,
                action = {
                    ZigsHapticGrammar.confirm(view)
                    val activity = context.findComponentActivity()
                    if (activity == null) {
                        statusMessage = "Unable to open Flexa from this window."
                    } else {
                        val opened = FlexaSpendBridge.openCheckout(
                            activity = activity,
                            walletId = walletId,
                            walletName = walletName,
                            balances = balances,
                            onTransactionRequest = onTransactionRequest,
                        )
                        statusMessage = if (opened) null else "Flexa publishable key is not configured."
                    }
                },
            )
        } else {
            QuietText(
                "Configure zigsFlexaPublishableKey (or ZIGS_FLEXA_PUBLISHABLE_KEY) at build time " +
                    "to enable live in-store flexcodes. You can still pay Flexa online links via Send today.",
            )
        }
        WalletAction(
            "Pay a Flexa QR / link via Send",
            primary = !configured,
            enabled = !page.busy,
            action = {
                ZigsHapticGrammar.select(view)
                onPayViaSend()
            },
        )
        statusMessage?.let { StatusText(it) }
    }
}
