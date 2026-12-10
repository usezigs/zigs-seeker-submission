package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.math.BigDecimal

@Composable
internal fun PublicSolanaScreen(
    page: WalletPage, wallet: WalletViewModel, newPayment: () -> Unit, recovery: () -> Unit,
    approvalOnThisScreen: Boolean = true, trailing: Boolean = false,
) {
    val draft = page.solanaDraft
    val checked = page.solanaReview
    if (draft != null) {
        SolanaDraftScreen(page, draft, wallet::closeSolanaReview, wallet::confirmSolanaDraft)
        return
    }
    val network = SolanaSetupMode.privateMode(page.rules.network).networkLabel
    ScreenTitle("Public Solana", "Balances, addresses and transfers are visible on Solana.")
    val setup = page.publicSolana
    StatusText(setup?.status ?: "Checking Solana setup…")
    setup?.action?.let { WalletAction(it, enabled = !page.busy, action = wallet::enablePublicSolana) }
    val identity = setup?.identity ?: return
    val balance = page.publicSolanaBalance
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Network", network)
            WalletFact("Payment approvals", page.rules.summary)
            if (balance != null) {
                WalletFact("SOL", "${balance.sol} SOL")
                WalletFact("USDC", balance.usdc?.let { "$it USDC" } ?: if (balance.usdcError == null) "Account not opened" else "Unavailable")
                WalletFact("Fee account", "${balance.fees} SOL")
                balance.usdcError?.let { QuietText(it) }
            }
            when (page.publicSolanaBalanceRead) {
                PublicSolanaBalanceRead.Reading -> StatusText("Reading public Solana balances…")
                PublicSolanaBalanceRead.Unavailable -> StatusText("Public Solana balances could not be refreshed.")
                null -> if (balance == null) QuietText("Refresh to check the public balances.")
            }
        }
    }
    WalletAction("Refresh balances", primary = false,
        enabled = !page.busy && page.publicSolanaBalanceRead != PublicSolanaBalanceRead.Reading,
        action = wallet::readPublicSolanaBalance)
    if (page.privateSolana?.privateIdentity != null) {
        var move by remember(page.walletGroup) { mutableStateOf(false) }
        var reviewing by remember(page.walletGroup) { mutableStateOf(false) }
        if (move) BalanceMoveDialog(BalanceMoveDirection.ToPrivate, page.walletName, balance?.sol,
            page.privateSolanaFunds?.balance?.sol, page.busy, { move = false }, page.error.takeIf { reviewing }) { amount ->
            reviewing = true
            wallet.prepareSolanaShield(amount)
        } else WalletAction("Make SOL private", enabled = !page.busy) {
            reviewing = false
            move = true
        }
    }
    SolanaPayments(page, wallet, newPayment)
    Text("Receive", style = MaterialTheme.typography.titleLarge)
    QuietText("Share this wallet address for SOL and USDC on $network.")
    ReceivingAddress(identity.address, "Public Solana address")
    Text("This device’s fee address", style = MaterialTheme.typography.titleMedium)
    ExactText(identity.feeAddress)
    CopyAction(identity.feeAddress, "Copy fee address", sensitive = false)
    WalletAction("Recovery", primary = false, enabled = !page.busy, action = recovery)
    if (approvalOnThisScreen && checked != null) {
        SolanaApproval(page, checked, wallet::closeSolanaReview, wallet::approveSolanaPayment,
            modal = SolanaReviewModal(wallet::closeSolanaReview, trailing))
    }
}

@Composable
internal fun SolanaDraftScreen(
    page: WalletPage, draft: SolanaDraft, close: () -> Unit, confirm: (SolanaDraft) -> Unit,
) {
    SolanaReview(draft.review, page.rules, page.walletName, page.busy, close,
        if (draft.review.kind.decimals == 0) "Sign and send" else "Request approvals", draft.swap) { confirm(draft) }
}

@Composable
internal fun SolanaApproval(
    page: WalletPage, checked: SolanaCheckedPayment, close: () -> Unit, approve: (SolanaCheckedPayment) -> Unit,
    modal: SolanaReviewModal? = null,
) {
    val review = checked.review
    val shield = review.kind == SolanaPaymentKind.Shield
    val title = if (checked.swap == null) review.kind.title else "Swap deposit (SOL to ZEC)"
    val network = when (review.value("cluster")) {
        "mainnet" -> "Solana Mainnet"
        "devnet" -> "Solana Devnet"
        else -> SolanaSetupMode.privateMode(page.rules.network).networkLabel
    }
    val actions = buildList {
        if (checked.canApprove) add(SolanaReviewAction(if (page.busy) "Approving…" else "Approve payment", { approve(checked) }))
        if (modal == null) add(SolanaReviewAction("Back", close, primary = false))
    }
    SolanaReviewSurface(title, page, network, modal, actions, error = page.error) {
        val row = page.solanaPayments.firstOrNull { it.id == checked.proposal.id }
        val status = if (checked.canApprove) "Needs your approval"
            else row?.status ?: "This device has no approval to record."
        PaymentReviewStatus(status, detail = "Check the recipient, amount, and network fee before approving."
            .takeIf { checked.canApprove })
        val amount = review.value("amount")
        val symbol = review.value("symbol")
        if (amount != null && symbol != null) {
            SolanaReviewAmount(if (shield) "Leaves the public balance" else "Amount", "$amount $symbol",
                if (shield) "The deposit source and amount are visible on Solana."
                else "If sent, the recipient address and amount are public on Solana.")
        }
        checked.swap?.let { PublicSolanaSwapTerms(it) }
        PublicSolanaReviewCosts(page, checked)
        val destination = review.value(if (shield) "private-owner" else "recipient")
        destination?.let { SolanaReviewRecipient(if (shield) "Private balance owner" else "Recipient", it) }
        if (checked.canApprove && amount != null && symbol != null) {
            SolanaReviewBalance(page, "$amount $symbol", shielded = false)
        }
        val accounted = setOf("intent", "cluster", "amount", "symbol", "fee", "rent", "recipient", "private-owner")
        val technical = review.fields.filterNot { it.name in accounted }
        if (technical.isNotEmpty()) SettingsDisclosure("Technical account details") {
            PublicSolanaReviewFields(technical, shield)
        }
    }
}

@Composable
private fun PublicSolanaReviewCosts(page: WalletPage, checked: SolanaCheckedPayment) {
    val shield = checked.review.kind == SolanaPaymentKind.Shield
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PublicSolanaReviewFields(checked.review.fields.filter { it.name in setOf("fee", "rent") }, shield,
                deviceCosts = true)
            WalletFact("Approvals", page.rules.summary)
            WalletFact("Requested by", "Device ${checked.proposal.proposer}")
            if (shield) {
                WalletFact("From", "${page.walletName} · Public SOL")
                WalletFact("To", "${page.walletName} · Private SOL")
            }
            if (checked.canApprove) QuietText("Zigs sends this payment once the required devices approve and sign.")
        }
    }
}

@Composable
private fun SolanaPayments(page: WalletPage, wallet: WalletViewModel, newPayment: () -> Unit) {
    Text("Payments", style = MaterialTheme.typography.titleLarge)
    page.solanaPaymentError?.let { StatusText(it) }
    page.solanaResult?.let {
        StatusText(it.status)
        ExactText(it.txId)
    }
    WalletAction("New Solana payment", enabled = !page.busy, action = newPayment)
    page.solanaPayments.forEach { row ->
        WalletPanel {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(row.title, style = MaterialTheme.typography.titleMedium)
                QuietText(row.status)
                row.approvals?.let { QuietText(solanaApprovalCount(it, page.rules.approvals)) }
                if (row.canCheck) {
                    WalletAction("Check transaction", enabled = !page.busy) { wallet.checkSolanaPaymentStatus(row.id) }
                }
                if (row.canRetry) {
                    WalletAction("Retry same transaction", primary = false, enabled = !page.busy) {
                        wallet.retrySolanaSubmission(row.id)
                    }
                }
                if (row.canReview) {
                    WalletAction("Review payment", primary = false, enabled = !page.busy) { wallet.reviewSolanaPayment(row.id) }
                }
            }
        }
    }
    Text("Payment setup", style = MaterialTheme.typography.titleMedium)
    QuietText("This device pays from its fee address. A nonce account keeps a payment valid while other devices review it.")
    SolanaPaymentKind.entries.filter { it.decimals == 0 }.forEach { kind ->
        WalletAction(kind.title, enabled = !page.busy, primary = false) { wallet.prepareSolanaAccount(kind) }
        if (kind in page.solanaAccountHistory) {
            TextButton(onClick = { wallet.checkSolanaAccount(kind) }, enabled = !page.busy) {
                Text(if (kind == SolanaPaymentKind.CreateNonce) "Check nonce setup" else "Check USDC setup")
            }
        }
    }
}

internal fun solanaApprovalCount(count: Int, required: Int): String =
    "${count.coerceAtMost(required)} of $required required approvals"

@Composable
private fun SolanaReview(review: SolanaWireReview, rules: WalletRules, wallet: String, busy: Boolean, close: () -> Unit,
    action: String?, swap: SolToZecTerms?, confirm: () -> Unit) {
    val shield = review.kind == SolanaPaymentKind.Shield
    ScreenTitle(if (swap == null) review.kind.title else "Swap deposit (SOL to ZEC)", if (shield)
        "Review the move into this wallet’s private balance." else "Review the exact Solana transaction.")
    swap?.let { PublicSolanaSwapTerms(it) }
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Approvals", if (review.kind.decimals == 0) "This device" else rules.summary)
            if (review.kind.decimals != 0 && action != null) {
                QuietText("Zigs sends this payment once the required devices approve and sign.")
            }
            if (shield) {
                WalletFact("From", "$wallet · Public SOL")
                WalletFact("To", "$wallet · Private SOL")
            }
            val fields = review.fields.filter { it.name != "intent" && (!shield || it.name !in setOf("units", "symbol")) }
            PublicSolanaReviewFields(fields, shield)
        }
    }
    action?.let { WalletAction(it, enabled = !busy, action = confirm) }
    WalletAction("Back", enabled = !busy, primary = false, action = close)
}

@Composable
internal fun PublicSolanaReviewFields(fields: List<SolanaReviewField>, shield: Boolean, deviceCosts: Boolean = false) {
    fields.forEach { field ->
        val label = when (field.name) {
            "cluster" -> "Network"
            "payer" -> "Fee address"
            "group" -> if (shield) "Public wallet address" else "Wallet address"
            "private-owner" -> "Private balance owner"
            "fee" -> if (deviceCosts) "Network fee · device funds" else "Network fee"
            "rent" -> if (deviceCosts) "Account funding · device funds" else "Account funding"
            else -> field.name.replaceFirstChar(Char::uppercaseChar)
        }
        if (field.value.length > 30) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            ExactText(field.value)
        } else {
            val value = if (field.name in setOf("fee", "rent")) {
                "${BigDecimal(field.value).movePointLeft(9).stripTrailingZeros().toPlainString()} SOL"
            } else if (shield && field.name == "amount") "${field.value} SOL" else field.value
            WalletFact(label, value)
        }
    }
}

@Composable
private fun PublicSolanaSwapTerms(swap: SolToZecTerms) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Exact deposit", SwapAsset.Sol.format(swap.units))
            WalletFact("Quoted payout", SwapAsset.Zec.format(swap.output))
            WalletFact("Minimum payout", SwapAsset.Zec.format(swap.minimum))
            WalletFact("Deposit cutoff", swapUtc.format(swap.mark.cutoff))
            WalletFact("Routing", if (swap.mark.routing == "basic") "Confidential NEAR Intents" else "Public NEAR Intents")
            Text("Zcash receiving address", style = MaterialTheme.typography.labelLarge)
            ExactText(swap.payout)
            Text("Public Solana refund address", style = MaterialTheme.typography.labelLarge)
            ExactText(swap.refund)
            QuietText("The approval window closes 30 minutes before the deposit cutoff.")
        }
    }
}
