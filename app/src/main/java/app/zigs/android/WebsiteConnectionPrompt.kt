package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun WebsiteConnectionPrompt(controller: WebsiteCustomTabs, page: WalletPage, wallet: WalletViewModel) {
    val state by controller.status.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    when (val current = state) {
        WebsiteConnectionState.Idle -> Unit
        is WebsiteConnectionState.Offered -> WebsiteNotice("Open website in browser", controller::dismiss,
            confirm = "Open browser" to { controller.open(current) }) {
            ExactText(current.launch.origin)
            QuietText("Zigs will check the browser connection before showing a wallet.")
        }
        WebsiteConnectionState.Opening -> WebsiteNotice("Checking browser connection", controller::dismiss) {
            QuietText("When the browser opens, tap Review in Zigs in its toolbar to continue here.")
        }
        is WebsiteConnectionState.Saving -> AlertDialog(onDismissRequest = {},
            title = { Text(when (current.request.method) {
                WebsiteRequestMethod.PrepareTransfer -> "Preparing payment"
                WebsiteRequestMethod.SignAndSend -> "Checking payment"
                else -> "Updating website access"
            }) }, text = { ExactText(current.request.origin) },
            confirmButton = {})
        is WebsiteConnectionState.StartingWalletSetup -> AlertDialog(onDismissRequest = {},
            title = { Text("Opening wallet setup") }, confirmButton = {})
        is WebsiteConnectionState.ChoosingWallet, is WebsiteConnectionState.SettingUpWallet -> {
            LaunchedEffect(current, page) { controller.resumeWalletReview(page) }
        }
        is WebsiteConnectionState.Ready -> {
            val review = remember(current.request) { controller.review(current.request, page) }
            val currentAccount = controller.review(current.request, page)
            val selected = review?.takeIf { currentAccount?.walletId == it.walletId && currentAccount.address == it.address }
            if (current.request.method == WebsiteRequestMethod.Connect) {
                WebsiteConnectChoice(page, current.request.origin, currentAccount, controller::dismiss,
                    create = { controller.createWebsiteWallet(current.request, wallet) },
                    choose = { controller.chooseWallet(current.request, wallet) },
                    connect = { currentAccount?.let { controller.approve(it, wallet) } })
            } else if (selected != null) {
                if (selected.method == WebsiteRequestMethod.Disconnect) {
                    WebsiteWalletConsent(page.walletName, selected, controller::dismiss) {
                        controller.approve(selected, wallet)
                    }
                } else LaunchedEffect(selected) {
                    controller.checkPaymentRequest(selected, wallet)
                }
            } else WebsiteNotice("Choose a public Solana wallet", controller::dismiss) {
                ExactText(current.request.origin)
                QuietText("Open an unlocked wallet with public Solana Mainnet, then reconnect from the website.")
            }
        }
        is WebsiteConnectionState.Reviewing -> {
            val review = current.payment.connection
            if (page.matchesWebsiteReview(review) && current.payment.grant in page.websiteAccess.grants) {
                WebsitePaymentConsent(page, current.payment, controller::dismiss) {
                    controller.requestPaymentApprovals(current.payment, wallet)
                }
            } else WebsiteNotice("Wallet changed", controller::dismiss) {
                QuietText("Open the wallet that prepared this payment and start again from the website.")
            }
        }
        is WebsiteConnectionState.WaitingForPayment -> Unit
        is WebsiteConnectionState.Notice -> WebsiteNotice(current.title, controller::dismiss) {
            QuietText(current.detail)
        }
    }
}

@Composable
internal fun WebsiteConnectChoice(page: WalletPage, origin: String, review: WebsiteConnectionReview?,
    close: () -> Unit, create: () -> Unit, choose: () -> Unit, connect: () -> Unit,
) {
    val available = !page.busy && !page.loading && page.protection != DeviceProtection.Locked && !page.pairedZcash
    val confirmed = if (review != null && available) "Connect" to connect else null
    WebsiteNotice("Connect a website", close, confirm = confirmed) {
        ExactText(origin)
        if (review != null && available) {
            WebsiteWalletAccount(page.walletName, review.address)
            QuietText("The website can read its public balance and activity. Payments require their own approvals.")
        } else QuietText(when {
            page.protection == DeviceProtection.Locked -> "Unlock your wallets to continue."
            page.websiteAccess.reservedOrigin?.let { it != origin } == true -> "This wallet is reserved for another website."
            else -> "Choose a public Solana Mainnet wallet that has finished device setup."
        })
        if (available) {
            WalletAction("Create a separate website wallet", primary = false, action = create)
            QuietText("A separate wallet has fresh keys, its own device approvals, and separate recovery files.")
            TextButton(onClick = choose) { Text(if (page.started) "Choose another wallet" else "Choose a saved wallet") }
        }
    }
}

@Composable
internal fun WebsitePaymentConsent(page: WalletPage, payment: WebsitePaymentReview,
    close: () -> Unit, confirm: () -> Unit,
) {
    val checked = payment.draft.review
    val symbol = if (checked.kind == SolanaPaymentKind.Sol) "SOL" else "USDC"
    SolanaReviewSurface("Review website payment", page, "Public Solana Mainnet",
        SolanaReviewModal(close, trailing = false), listOf(SolanaReviewAction("Request approvals", confirm))) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                QuietText("Requested by")
                ExactText(payment.connection.origin)
                QuietText("Paying account")
                ExactText(payment.connection.address)
            }
            checked.value("amount")?.let { amount ->
                SolanaReviewAmount("Amount", "$amount $symbol", "The recipient and amount are visible on Solana if sent.")
            }
            checked.value("recipient")?.let { SolanaReviewRecipient("Recipient", it) }
            PublicSolanaReviewFields(checked.fields.filter { it.name in setOf("fee", "rent") },
                shield = false, deviceCosts = true)
            WalletFact("Approvals", page.rules.summary)
        }
    }
}

@Composable
internal fun WebsiteWalletConsent(walletName: String, review: WebsiteConnectionReview,
    cancel: () -> Unit, connect: () -> Unit,
) {
    val disconnecting = review.method == WebsiteRequestMethod.Disconnect
    val title = if (disconnecting) "Disconnect website" else "Connect a website"
    val action = if (disconnecting) "Disconnect" else "Connect"
    WebsiteNotice(title, cancel, confirm = action to connect) {
        ExactText(review.origin)
        WebsiteWalletAccount(walletName, review.address)
        if (disconnecting) Text("Remove this website's permission from this wallet on this device.")
        else {
            Text("Save this website's access to the public address for this wallet on this device.")
            QuietText("The website can read its public balance and activity. Payments require their own approvals.")
        }
    }
}

@Composable
private fun WebsiteWalletAccount(walletName: String, address: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(walletName, style = MaterialTheme.typography.titleSmall)
        QuietText("Public Solana Mainnet")
        Text(address, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun WebsiteNotice(title: String, close: () -> Unit, confirm: Pair<String, () -> Unit>? = null,
    details: @Composable () -> Unit,
) {
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            details()
        }
    }, confirmButton = {
        val (label, action) = confirm ?: ("Close" to close)
        TextButton(onClick = action) { Text(label) }
    }, dismissButton = if (confirm == null) null else {
        { TextButton(onClick = close) { Text("Cancel") } }
    })
}
