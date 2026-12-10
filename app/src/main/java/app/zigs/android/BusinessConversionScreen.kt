package app.zigs.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

@Composable
internal fun BusinessConversionScreen(
    page: WalletPage,
    wallet: WalletViewModel,
    openBusiness: () -> Unit,
    protect: () -> Unit = {},
    start: (String) -> Unit,
) {
    ScreenTitle("Wallet plan", page.walletName)
    val conversion = page.businessConversion
    if (conversion == null) {
        StatusText(if (page.busy) "Checking conversion requests…" else "Wallet conversion details are unavailable.")
        WalletAction("Check conversion requests", enabled = !page.busy, primary = false, action = wallet::openBusinessConversion)
        return
    }
    conversion.notice?.let { StatusText(it) }
    if (page.businessWalletAssigned || conversion.assignment != null) {
        BusinessPanel("Business wallet") {
            WalletFact("Network", page.rules.network.label)
            conversion.assignment?.let {
                val name = conversion.workspaces.firstOrNull { scope -> scope.id == it.businessId }?.label
                if (name != null) WalletFact("Business workspace", name)
                else {
                    QuietText("Business workspace reference")
                    ExactText(it.businessId)
                }
            }
        }
        WalletAction("Open Business", enabled = !page.busy, primary = false, action = openBusiness)
        return
    }

    var clock by remember { mutableLongStateOf(nowMillis()) }
    LaunchedEffect(conversion.reviews) {
        clock = nowMillis()
        while (conversion.reviews.any { it.request.current(clock) }) {
            delay(3_000)
            clock = nowMillis()
        }
    }
    ConversionOverview(page.rules)
    ConversionDestination(conversion, page.busy, page.setupProtectionReady, openBusiness, protect, start)
    ConversionRequests(conversion, page.rules, page.walletSigningSeat, clock, page.busy,
        wallet::approveBusinessConversion, wallet::completeBusinessConversion)
    WalletAction("Refresh conversion requests", enabled = !page.busy, primary = false, action = wallet::openBusinessConversion)
}

@Composable
private fun ConversionOverview(rules: WalletRules) {
    BusinessPanel("Convert to Business") {
        WalletFact("Network", rules.network.label)
        WalletFact("Approvals required", rules.summary)
        WalletFact("Business Pro", "1 SOL per business per month")
        QuietText("A billing admin and the wallet’s required signing devices authorize the conversion.")
    }
}

@Composable
private fun ConversionDestination(conversion: BusinessConversionPage, busy: Boolean, protectionReady: Boolean,
    openBusiness: () -> Unit, protect: () -> Unit, start: (String) -> Unit) {
    val draft = conversion.draft
    val choices = conversion.workspaces.filter { it.member.canManage && (draft == null || draft.businessId == it.id) }
    var selected by remember(draft) { mutableStateOf(draft?.businessId) }
    val current = choices.firstOrNull { it.id == selected }
    val request = conversion.reviews.firstOrNull { it.request.binding == draft }?.request
    BusinessPanel(if (draft == null) "Choose a Business" else "Saved conversion") {
        if (choices.isEmpty()) {
            QuietText("A Business admin can start a conversion. Signing devices can review requests below.")
            WalletAction("Open Business", enabled = !busy, primary = false, action = openBusiness)
        } else {
            choices.forEach { scope ->
                if (scope.id == current?.id) WalletFact("Selected Business", scope.label)
                else WalletAction(scope.label, enabled = !busy, primary = false) { selected = scope.id }
            }
            if (current != null) {
                WalletFact("Wallet slots", "${current.walletCount} of ${current.walletLimit} in use")
                QuietText("Business workspace reference")
                ExactText(current.id)
                if (!current.active()) {
                    StatusText("Activate Business Pro before applying this conversion.")
                } else if (draft == null && current.walletCount >= current.walletLimit) {
                    StatusText("All Business wallet slots are in use.")
                } else if (!protectionReady) {
                    WalletAction("Choose device protection", enabled = !busy, primary = false, action = protect)
                } else if (request?.current() != true) {
                    BusinessConfirm(if (request == null) "Request conversion and approve" else "Renew conversion request",
                        "Approve this wallet’s conversion to ${current.label} with this signing device.", busy) {
                        start(current.id)
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversionRequests(conversion: BusinessConversionPage, rules: WalletRules, seat: Int?, clock: Long, busy: Boolean,
    approve: (BusinessConversionRequest) -> Unit, complete: (BusinessConversionRequest) -> Unit) {
    if (conversion.reviews.isEmpty()) {
        StatusText("No verified conversion requests for this wallet.")
        return
    }
    conversion.reviews.forEach { review ->
        val request = review.request
        val binding = request.binding
        val scope = conversion.workspaces.firstOrNull { it.id == binding.businessId }
        val fresh = request.current(clock)
        val approvals = review.approvedSeats(clock)
        val isAdmin = conversion.billingActor == binding.billingAdmin &&
            (conversion.draft == null || conversion.draft == binding) && scope?.member?.canManage == true
        BusinessPanel(scope?.label ?: "Business conversion request") {
            WalletFact("Device approvals", "${approvals.size} of ${rules.approvals} required")
            WalletFact("Requested by", "Signing device ${request.signer}")
            if (!fresh) StatusText("Conversion review expired")
            else if (seat in approvals) StatusText("This device approved the conversion.")
            if (fresh && approvals.size < rules.approvals) QuietText("Waiting for the wallet’s remaining device approvals.")
            QuietText("Business workspace reference")
            ExactText(binding.businessId)
            QuietText("Billing admin reference")
            ExactText(binding.billingAdmin)
            QuietText("The billing admin receives Business duties for this wallet. The wallet’s signing devices approve payments.")
            if (fresh && seat !in approvals) {
                BusinessConfirm("Approve on this device", "Approve this wallet’s conversion to the Business shown above?", busy) {
                    approve(request)
                }
            }
            if (isAdmin && (approvals.size >= rules.approvals || !fresh)) {
                WalletAction(if (fresh) "Apply Business conversion" else "Check assignment", enabled = !busy,
                    primary = fresh) { complete(request) }
            }
        }
    }
}
