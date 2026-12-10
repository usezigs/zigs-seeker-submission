package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun PrivateSolanaApproval(
    page: WalletPage, checked: PrivateSolanaReview, close: () -> Unit,
    retry: (() -> Unit)? = null, check: (() -> Unit)? = null, modal: SolanaReviewModal? = null,
    approve: () -> Unit,
) {
    val walletMove = checked.public && page.isSolanaWalletMove(checked.recipient) && checked.swap == null
    val title = when {
        checked.swap != null -> "Swap deposit (SOL to ${checked.swap.mark.route.to.symbol})"
        walletMove -> BalanceMoveDirection.ToPublic.title("SOL")
        checked.public -> "Move SOL to a public address"
        else -> "Private payment"
    }
    val receipt = page.privateSolanaReceipts.firstOrNull { it.id == checked.id }
    val progress = page.privateSolanaSendProgress[checked.id]
    val canCheck = page.privateSolanaPayments.any { it.id == checked.id && it.canCheckSettlement }
    val action = when {
        checked.canApprove -> SolanaReviewAction(if (page.busy) "Approving…" else "Approve payment", approve,
            enabled = page.error == null)
        receipt?.status == PrivateSolanaSettlement.Unverified && check != null ->
            SolanaReviewAction("Check transaction", check)
        progress?.canRetry == true && retry != null &&
            (receipt == null || receipt.status == PrivateSolanaSettlement.Failed) -> SolanaReviewAction("Try again", retry)
        receipt == null && canCheck && check != null -> SolanaReviewAction("Check transaction", check, primary = false)
        else -> null
    }
    val actions = listOfNotNull(action, SolanaReviewAction("Back", close, primary = false).takeIf { modal == null })
    val network = page.privateSolana?.privateIdentity?.mode?.networkLabel
        ?: SolanaSetupMode.privateMode(page.rules.network).networkLabel
    SolanaReviewSurface(title, page, network, modal, actions, error = page.error) {
        val status = when {
            checked.canApprove -> "Needs your approval"
            else -> page.privateSolanaStatus(checked.id) ?: "This payment is no longer collecting this device’s approval."
        }
        PaymentReviewStatus(status, detail = "Check the recipient, amount, fee, and expiry before approving."
            .takeIf { checked.canApprove })
        SolanaReviewAmount(when {
            checked.swap != null -> "Proposed swap deposit"
            checked.public -> "Public withdrawal"
            else -> "Private payment amount"
        }, checked.amount, if (checked.public) "The amount and receiving address are visible on Solana."
            else "The amount is hidden. The owner key and fee addresses are public.")
        checked.swap?.let { PrivateSolSwapDetails(it) }
        PrivateSolanaApprovalTerms(page, checked, walletMove)
        SolanaReviewRecipient(when {
            checked.swap != null -> "Deposit address"
            walletMove -> "Public wallet address"
            checked.public -> "Public recipient"
            else -> "Private recipient"
        }, checked.recipient)
        if (checked.canApprove) SolanaReviewBalance(page, checked.amount, shielded = true)
    }
}

@Composable
private fun PrivateSolanaApprovalTerms(page: WalletPage, checked: PrivateSolanaReview, walletMove: Boolean) {
    val expiry = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
        .withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(checked.expiry))
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Pool fee", checked.treeFee)
            WalletFact("Approvals needed", page.rules.summary)
            WalletFact("Requested by", "Device ${checked.proposer}")
            WalletFact("Expires", expiry)
            if (walletMove) {
                WalletFact("From", "${page.walletName} · Private SOL")
                WalletFact("To", "${page.walletName} · Public SOL")
            }
        }
    }
}

internal fun WalletPage.privateSolanaStatus(id: String): String? {
    val receipt = privateSolanaReceipts.firstOrNull { it.id == id }
    if (receipt != null && receipt.status != PrivateSolanaSettlement.Failed) return receipt.status.label
    val proposal = privateSolanaPayments.firstOrNull { it.id == id }
    if (proposal?.state?.historyOnly == true) return receipt?.status?.label ?: proposal.state.label
    return privateSolanaSendProgress[id]?.label ?: receipt?.status?.label
        ?: proposal?.state?.label
}

@Composable
internal fun PrivateSolanaPaymentRecord(
    page: WalletPage, id: String?, modal: SolanaReviewModal?, refresh: () -> Unit, check: (String) -> Unit,
) {
    val receipt = page.privateSolanaReceipts.firstOrNull { it.id == id }
    val proposal = page.privateSolanaPayments.firstOrNull { it.id == id && (it.state.historyOnly || it.canCheckSettlement) }
    val network = SolanaSetupMode.privateMode(page.rules.network).networkLabel
    when {
        receipt != null -> PrivateSolanaExecutionDetail(receipt, page,
            moveWallet = page.walletName.takeIf { page.isSolanaWalletMove(receipt.recipient) }, modal = modal) {
            check(receipt.id)
        }
        proposal != null -> PrivateSolanaProposalDetail(proposal, page, network, modal, refresh) { check(proposal.id) }
        else -> SolanaReviewWaiting(page, network, modal, "Waiting to read this Solana receipt.")
    }
}

@Composable
private fun PrivateSolanaProposalDetail(
    proposal: PrivateSolanaPaymentRow, page: WalletPage, network: String, modal: SolanaReviewModal?, refresh: () -> Unit,
    check: () -> Unit,
) {
    val actions = when {
        proposal.canCheckSettlement -> listOf(SolanaReviewAction("Check transaction", check, primary = false))
        proposal.state == PrivateSolanaApprovalState.Reported -> listOf(SolanaReviewAction("Refresh history", refresh, primary = false))
        else -> emptyList()
    }
    SolanaReviewSurface(proposal.title, page, network, modal?.copy(expanded = false), actions, error = page.error) {
        val detail = "Amount and recipient appear after the transaction receipt is verified."
            .takeIf { proposal.state == PrivateSolanaApprovalState.Reported || proposal.canCheckSettlement }
        PaymentReviewStatus(proposal.state.label, detail)
        WalletPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                proposal.proposer?.let { WalletFact("Proposed by", "Device $it") }
                proposal.expiry?.takeIf { it in 1..253_402_300_799 }?.let {
                    val date = Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault())
                    WalletFact("Approval deadline", date.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)))
                }
            }
        }
    }
}

@Composable
internal fun PrivateSolanaExecutionDetail(
    receipt: PrivateSolanaExecutionReceipt, page: WalletPage, moveWallet: String? = null,
    modal: SolanaReviewModal? = null, check: () -> Unit,
) {
    val title = if (moveWallet == null) "Private Solana payment" else BalanceMoveDirection.ToPublic.title("SOL")
    val actions = if (receipt.status != PrivateSolanaSettlement.Failed) {
        listOf(SolanaReviewAction("Check transaction", check, primary = false))
    } else emptyList()
    SolanaReviewSurface(title, page, receipt.mode.networkLabel, modal, actions, error = page.error) {
        PaymentReviewStatus(receipt.status.label)
        if (receipt.amount.isNotBlank() && receipt.recipient.isNotBlank()) {
            val label = if (receipt.status == PrivateSolanaSettlement.Confirmed) "Amount" else "Proposed amount"
            SolanaReviewAmount(label, receipt.amount, moveWallet?.let { "To $it · Public SOL" })
            SolanaReviewRecipient(if (moveWallet == null) "Recipient" else "Public wallet address", receipt.recipient)
        } else QuietText("Amount and recipient appear after verification.")
        WalletPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                receipt.slot?.let { WalletFact("Solana slot", it.toString()) }
                TransactionReceipt(receipt.txId, TransactionExplorer.solana(receipt.mode.network),
                    walletUsesTor = page.pairedZcash, busy = page.busy)
            }
        }
    }
}
