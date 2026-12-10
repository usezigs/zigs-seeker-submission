package app.zigs.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.zigs.android.seeker.LocalSeeker
import kotlinx.coroutines.delay

@Composable
internal fun ProToolAccessNotice(access: ProToolAccess?, proMessage: String, busy: Boolean,
    openPlans: (() -> Unit)?, recheck: (() -> Unit)?) {
    when (access) {
        ProToolAccess.ProRequired -> {
            QuietText(proMessage)
            openPlans?.let { TextButton(onClick = it, enabled = !busy) { Text("See wallet plans") } }
        }
        ProToolAccess.Unavailable -> {
            StatusText("Pro access could not be verified.")
            recheck?.let { TextButton(onClick = it, enabled = !busy) { Text("Check again") } }
        }
        null -> QuietText("Checking Pro access…")
        ProToolAccess.Allowed -> Unit
    }
}

@Composable
internal fun WalletPlanScreen(page: WalletPage, wallet: WalletViewModel, openBusiness: () -> Unit,
    openEnterprise: () -> Unit = openBusiness, convert: () -> Unit) {
    val plan = page.walletPro
    val status = plan?.status
    val invoice = plan?.invoice
    var clock by remember(status) { mutableLongStateOf(status?.now() ?: 0) }
    LaunchedEffect(status, invoice?.terms?.id) {
        while (status != null) {
            clock = status.now()
            val next = listOfNotNull(status.period?.end, invoice?.terms?.expiresAt).filter { it > clock }.minOrNull()
                ?: break
            delay((next - clock).coerceIn(1, 30_000))
        }
    }
    ScreenTitle("Wallet plan", page.walletName)
    plan?.error?.let { StatusText(it) }
    when {
        invoice != null -> WalletPlanInvoiceReview(invoice, status, clock, page.busy, wallet)
        plan?.business == true || page.businessWalletAssigned -> PlanCard("Business", R.drawable.plan_3d_enterprise, true) {
            QuietText("Business wallet")
            WalletAction("Open Business", enabled = !page.busy, action = openBusiness)
        }
        else -> PlanCards(individual = {
            PlanCard("Personal", R.drawable.plan_3d_individual, status != null && !status.active(clock)) {
                Text("First 10,000 wallets free. Then 0.1 SOL once per wallet.", style = MaterialTheme.typography.titleMedium)
                PlanBenefits(listOf("Shielded Zcash and private Solana", "Send, receive, swap, and cards",
                    "Multisig approvals and devices", "Backup and recovery", "Chat with your devices and contacts"))
            }
        }, pro = {
            WalletProPlanCard(page.walletGroup, status, clock, plan?.available == true, page.busy, wallet)
        }, enterprise = {
            PlanCard("Business", R.drawable.plan_3d_enterprise) {
                Text("Contact sales", style = MaterialTheme.typography.titleMedium)
                QuietText("Organization wallets, teams, treasury, payroll, banking, and API.")
                WalletAction("Open Business", enabled = !page.busy, primary = false, action = openEnterprise)
                WalletAction("Convert to Business", enabled = !page.busy, primary = false, action = convert)
            }
        })
    }
}

@Composable
private fun PlanCards(individual: @Composable () -> Unit, pro: @Composable () -> Unit, enterprise: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 810.dp) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) { individual() }
            Column(Modifier.weight(1f)) { pro() }
            Column(Modifier.weight(1f)) { enterprise() }
        } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            individual()
            pro()
            enterprise()
        }
    }
}

@Composable
internal fun PlanCard(title: String, artwork: Int, current: Boolean = false, currentLabel: String = "Current plan",
    content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = colors.surfaceContainer,
        border = BorderStroke(1.dp, if (current) colors.onSurface else colors.outlineVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Image(painterResource(artwork), contentDescription = null, modifier = Modifier.size(44.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            if (current) QuietText(currentLabel)
            content()
        }
    }
}

@Composable
private fun PlanBenefits(labels: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        labels.forEach { QuietText(it) }
    }
}

@Composable
private fun WalletProPlanCard(walletGroup: String?, status: WalletProStatus?, now: Long, available: Boolean, busy: Boolean, wallet: WalletViewModel) {
    val seeker = LocalSeeker.current
    val seekerState = seeker?.state?.collectAsStateWithLifecycle()?.value
    val seekerPro = seekerState?.hasPro(walletGroup) == true
    val active = status?.active(now) == true || seekerPro
    PlanCard("Pro", R.drawable.plan_3d_pro, active) {
        if (seekerPro) {
            Text("Included free with your Seeker", style = MaterialTheme.typography.titleMedium)
            QuietText("Verified with your Seeker Genesis Token. Pro stays active for as long as you use Zigs.")
        } else {
            Text("1 SOL one-time · up to 10 wallets · Free on Seeker", style = MaterialTheme.typography.titleMedium)
        }
        val period = status?.period
        if (period != null && !seekerPro) {
            val label = when {
                !active -> "Pro ended"
                period.renews -> "Paid through"
                else -> "Pro ends"
            }
            WalletFact(label, businessDate(period.end))
            if (active && !period.renews) QuietText("It will not renew.")
        }
        PlanBenefits(listOf("On-chain messages", "Tor routing"))
        if (!seekerPro && seeker != null) {
            WalletAction("Verify Seeker for free Pro", enabled = !busy, primary = !active, action = seeker::open)
        }
        when {
            seekerPro -> Unit
            busy && status == null -> StatusText("Checking wallet plan…")
            !available -> StatusText("Wallet plans are unavailable on this connection.")
            status?.canAttach == true -> {
                QuietText("Included in your 1 SOL one-time Pro unlock. Your billing profile links up to 10 wallets.")
                WalletAction("Add wallet to my Pro subscription", enabled = !busy) { wallet.requestWalletPro(attachOnly = true) }
            }
            status?.atWalletLimit == true -> StatusText("Your Pro subscription already covers 10 wallets.")
            status != null && status.canRenew(now) -> {
                val label = when {
                    period == null -> "Upgrade to Pro"
                    active && !period.renews -> "Keep Pro"
                    else -> "Renew Pro"
                }
                QuietText(if (status.billingReady) "One private SOL payment adds one month. Nothing is charged automatically."
                    else "Private billing is unavailable on this connection.")
                WalletAction(label, enabled = !busy && status.billingReady) { wallet.requestWalletPro() }
            }
        }
        if (status?.canDetach == true) {
            WalletAction("Remove this wallet from Pro", enabled = !busy, primary = false, action = wallet::removeWalletFromPro)
        }
        if (active && period?.renews == true) {
            BusinessConfirm("Stop Pro at period end", "Your paid Pro period continues through ${businessDate(period.end)}.",
                busy, wallet::stopWalletPro)
        }
        WalletAction("Refresh wallet plan", enabled = !busy, primary = false, action = wallet::openWalletPro)
    }
}

@Composable
private fun WalletPlanInvoiceReview(
    invoice: WalletPlanInvoice, status: WalletProStatus?, now: Long, busy: Boolean, wallet: WalletViewModel,
) {
    PrivatePlanInvoiceDetails(invoice, status?.billingReady == true, now, busy,
        currentTime = { status?.now() ?: now }) { wallet.checkWalletPro(invoice.terms.id, it) }
    if (!invoice.paid && status?.billingReady == true && invoice.canReplace(now)) {
        BusinessConfirm("Request a new invoice", "Check the original receipt first if you already paid.",
            busy) { wallet.requestWalletPro(invoice.terms.id) }
    }
    WalletAction(if (invoice.paid) "Done" else "Close invoice", enabled = !busy, primary = false,
        action = wallet::closeWalletPlanInvoice)
}

@Composable
internal fun PrivatePlanInvoiceDetails(invoice: WalletPlanInvoice, billingReady: Boolean, now: Long, busy: Boolean,
    currentTime: () -> Long, check: (String) -> Unit) {
    val terms = invoice.terms
    val amount = SwapAsset.Sol.format(terms.amount)
    var showDestination by remember(terms.id) { mutableStateOf(false) }
    var hint by remember(terms.id) { mutableStateOf("") }
    LaunchedEffect(invoice.paid) { if (invoice.paid) hint = "" }

    BusinessPanel("Private SOL invoice") {
        Text(amount, style = MaterialTheme.typography.headlineSmall)
        QuietText(if (terms.creation == null && terms.amount == walletProPrice) "One month of Pro for this wallet"
            else if (terms.creation == null) "One month of Pro" else "One-time setup payment for this wallet")
        WalletFact("Network", terms.network.label)
        WalletFact("Pay by", businessDate(terms.expiresAt))
        StatusText(walletProInvoiceMessage(invoice, now))
        QuietText("Invoice reference")
        ExactText(terms.id)
        CopyAction(terms.id, "Copy invoice reference", sensitive = true, enabled = !busy)
    }
    if (billingReady && invoice.canPay(now)) BusinessPanel("Private payment destination") {
        QuietText("Send exactly $amount as a private SOL transfer. Network fees are separate.")
        if (showDestination) {
            ExactText(terms.receiver)
            CopyAction(terms.receiver, "Copy destination", sensitive = true, enabled = !busy,
                allowed = { invoice.canPay(currentTime()) })
        } else WalletAction("Show destination", enabled = !busy, primary = false) { showDestination = true }
    }
    if (!invoice.paid) {
        BusinessPanel("Check a payment") {
            QuietText("Check the original receipt before sending another payment.")
            WalletField(hint, { if (it.length <= 2048) hint = it }, "Private receipt reference", busy,
                KeyboardType.Text, secret = true)
            WalletAction("Check private payment", enabled = !busy && hint.isNotBlank()) {
                check(hint)
            }
        }
    }
}

private fun walletProInvoiceMessage(invoice: WalletPlanInvoice, now: Long): String = when {
    invoice.paid -> "Payment confirmed"
    invoice.receipt == BusinessReceiptStatus.Pending -> "Awaiting confirmation"
    invoice.receipt == BusinessReceiptStatus.Unknown -> "Payment status unknown"
    invoice.receipt == BusinessReceiptStatus.Unverified -> "Receipt didn’t verify"
    invoice.expired(now) -> "Payment window expired"
    invoice.status == BusinessInvoiceStatus.Cancelled -> "Invoice cancelled"
    else -> "Awaiting payment"
}
