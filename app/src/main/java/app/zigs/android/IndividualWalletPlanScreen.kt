package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal fun ChooseWalletSetupPlan(offer: WalletSetupOffer?, busy: Boolean, addPro: Boolean,
    password: String, updatePassword: (String) -> Unit,
    choosePro: (Boolean) -> Unit, refresh: () -> Unit, next: () -> Unit, openBusiness: () -> Unit) {
    ScreenTitle("Choose your wallet plan")
    PlanCard("Personal", R.drawable.plan_3d_individual, current = true, currentLabel = "Selected") {
        QuietText("Shielded Zcash, private Solana, swaps, cards, multisig, recovery, and chat.")
        when {
            offer?.legacy == true -> QuietText("Included with wallet setup")
            offer?.price != null -> WalletFact("Setup price", individualSetupPrice(offer.price))
            offer?.error != null -> StatusText(offer.error)
            else -> StatusText("Checking wallet price…")
        }
        if (offer?.needsPassword == true) {
            WalletField(password, updatePassword, "Server access password", false, KeyboardType.Password, secret = true)
            WalletAction("Unlock & continue", enabled = !busy && password.isNotBlank(), action = refresh)
        } else if (offer?.error != null) {
            WalletAction("Check again", enabled = !busy, primary = false, action = refresh)
        }
    }
    if (offer?.legacy != true) {
        PlanCard("Add Pro", R.drawable.plan_3d_pro) {
            WalletFact("One month", "1 SOL · up to 10 wallets · Free on Seeker")
            QuietText("On-chain messages and Tor routing.")
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .toggleable(addPro, enabled = !busy && offer?.billingReady == true,
                    role = Role.Checkbox, onValueChange = choosePro), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Checkbox(checked = addPro, onCheckedChange = null, enabled = !busy && offer?.billingReady == true)
                QuietText("Add Pro after setup")
            }
            QuietText(if (offer?.billingReady == true) "After setup, use a place on your existing Pro subscription or review the payment to start one."
                else "Pro is unavailable on this connection. You can add it later from Wallet plan.")
        }
        PlanCard("Business", R.drawable.plan_3d_enterprise) {
            QuietText("Contact sales · Organization wallets, teams, treasury, payroll, banking, and API.")
            WalletAction("Open Business", primary = false, enabled = !busy, action = openBusiness)
        }
    }
    val ready = offer?.legacy == true || offer?.price != null
    WalletAction("Use this plan", enabled = !busy && ready, action = next)
}

@Composable
internal fun IndividualWalletCheckoutScreen(view: IndividualCheckout, busy: Boolean,
    retry: (String?) -> Unit, check: (String) -> Unit, continueSetup: () -> Unit) {
    val invoice = view.invoice
    var clock by remember(invoice?.terms?.id) { mutableLongStateOf(nowMillis()) }
    LaunchedEffect(invoice?.terms?.expiresAt) {
        val deadline = invoice?.terms?.expiresAt ?: return@LaunchedEffect
        while (clock < deadline) {
            delay((deadline - clock).coerceIn(1, 30_000))
            clock = nowMillis()
        }
    }
    ScreenTitle("Plan checkout", view.name)
    view.error?.let { StatusText(it) }
    when {
        invoice != null -> {
            PrivatePlanInvoiceDetails(invoice, view.error == null, clock, busy, ::nowMillis, check)
            if (view.error != null && !invoice.paid) {
                WalletAction("Refresh invoice", enabled = !busy, primary = false) { retry(null) }
            }
        }
        view.updatedOffer?.price != null -> {
            val offer = view.updatedOffer
            WalletFact("Updated setup price", individualSetupPrice(offer.price))
            WalletAction("Use updated price", enabled = !busy && (offer.price == "0" || offer.billingReady)) {
                retry(offer.price)
            }
        }
        else -> {
            WalletFact("Setup price", individualSetupPrice(view.price))
            if (!view.authorized) {
                StatusText(if (busy) "Checking your saved setup…" else "Your wallet setup is saved.")
                WalletAction("Check saved setup", enabled = !busy) { retry(null) }
            }
        }
    }
    if (view.authorized) WalletAction("Start wallet setup", enabled = !busy, action = continueSetup)
}

internal fun individualSetupPrice(price: String): String =
    if (price == "0") "Free at launch" else "${SwapAsset.Sol.format(price)} one time"
