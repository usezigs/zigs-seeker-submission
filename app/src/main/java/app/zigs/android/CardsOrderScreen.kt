package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay

internal data class CardsActions(
    val quote: (Long) -> Unit, val review: (CardsOrderSummary) -> Unit, val pay: (CardsReview) -> Unit,
    val closeReview: () -> Unit, val checkOrder: () -> Unit, val cancel: () -> Unit, val another: () -> Unit,
    val inventory: () -> Unit, val older: () -> Unit, val balance: (String) -> Unit,
    val fundPublic: (CardsFunding) -> Unit, val swap: () -> Unit,
)

@Composable
internal fun CardsOrderScreen(page: WalletPage, actions: CardsActions) {
    val cards = page.cards
    val account = checkNotNull(cards.account)
    if (account.order == null && cards.pending == null) {
        CardsOrderForm(cards.funding, page, actions)
    } else {
        CardsOrderPanel(cards, page.busy, actions)
    }
    CardsInventoryPanel(cards, page.busy, actions)
    SettingsDisclosure("Card account", "Solana Mainnet USDC") {
        ExactText(checkNotNull(account.payer))
    }
    cards.review?.let {
        val wide = LocalConfiguration.current.screenWidthDp >= 720
        CardPaymentReview(it, page.busy, wide, actions)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardsOrderForm(funding: CardsFunding?, page: WalletPage, actions: CardsActions) {
    var selected by rememberSaveable(page.cards.account?.payer) { mutableLongStateOf(funding?.valueCents ?: cardValueOptions.first()) }
    SettingsPanel("Issue a U.S. prepaid card") {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            cardValueOptions.forEach { value ->
                val chosen = selected == value
                WalletAction("$${value / 100}", Modifier.wrapContentWidth().semantics { this.selected = chosen },
                    enabled = !page.busy,
                    primary = chosen, contentPadding = cardsCompactButton) { selected = value }
            }
        }
        WalletAction("Continue with $${selected / 100}", enabled = !page.busy) { actions.quote(selected) }
    }
    funding?.takeIf { it.valueCents == selected }?.let { CardsFundingPanel(it, page, actions) }
}

@Composable
private fun CardsFundingPanel(funding: CardsFunding, page: WalletPage, actions: CardsActions) {
    SettingsPanel("Pay with") {
        WalletFact("Card account balance", cardsUsdc(funding.available))
        WalletFact("Still needed", cardsUsdc(funding.shortfall))
        val public = page.publicSolanaBalance?.usdc?.toBigDecimalOrNull()
        val mainnet = page.rules.network == WalletNetwork.Mainnet
        if (mainnet && page.publicSolana?.identity != null && public?.signum() == 1) {
            WalletFact("Public USDC", "${public.toPlainString()} USDC")
            QuietText("Your wallet’s regular approval rules apply.")
            WalletAction("Send public USDC", primary = false, enabled = !page.busy) { actions.fundPublic(funding) }
        }
        val privateSol = page.privateSolanaFunds?.balance?.sol?.toBigDecimalOrNull()
        if (mainnet && page.privateSolana?.privateIdentity != null && privateSol?.signum() == 1) {
            WalletFact("Private SOL", "${privateSol.toPlainString()} SOL")
            WalletAction("Open Swap", primary = false, enabled = !page.busy, action = actions.swap)
        }
        SettingsDisclosure("Another wallet", "Send Solana Mainnet USDC to your card account.") {
            ReceivingAddress(funding.payer, "Solana USDC address")
        }
        WalletAction("Check balance again", enabled = !page.busy) { actions.quote(funding.valueCents) }
    }
}

@Composable
private fun CardsOrderPanel(cards: CardsPage, busy: Boolean, actions: CardsActions) {
    val order = cards.account?.order
    val pending = cards.pending
    val observation = cards.observation
    val title = when {
        cards.submitting -> "Submitting card payment"
        pending != null -> "Payment outcome unknown"
        else -> checkNotNull(order).state.label
    }
    SettingsPanel(title) {
        val cents = pending?.valueCents ?: checkNotNull(order).valueCents
        WalletFact("Prepaid card", cardsDollars(cents))
        WalletFact("Card payment", cardsUsdc(cents * 10_000))
        if (!cards.submitting && (pending != null || order?.state == CardOrderState.Uncertain)) {
            QuietText("The payment may have settled. Check this order before making another payment.")
        }
        if (observation != null) {
            Text("Payment confirmed on Solana", style = MaterialTheme.typography.titleMedium)
            QuietText("Card issuance is still unverified.")
            WalletFact("Solana slot", observation.slot.toString())
            CopyAction(observation.signature, "Copy settlement reference", sensitive = false)
        }
        if (pending != null || order?.state?.canCheck == true) {
            WalletAction("Check order status", enabled = !busy, action = actions.checkOrder)
        }
        if (pending == null && order != null && order.state.prePayment) {
            WalletAction("Review payment quote", enabled = !busy) { actions.review(order) }
            WalletAction("Cancel order", primary = false, enabled = !busy, action = actions.cancel)
        } else if (pending != null && order?.state?.prePayment == true) {
            WalletAction("Cancel if unpaid", primary = false, enabled = !busy, action = actions.cancel)
        }
        if (pending == null && order?.state?.canStartAnother == true) {
            WalletAction("Issue another card", primary = false, enabled = !busy, action = actions.another)
        }
    }
}

@Composable
private fun CardPaymentReview(review: CardsReview, busy: Boolean, wide: Boolean, actions: CardsActions) {
    var now by remember(review.challengeId, review.validUntil) { mutableLongStateOf(nowMillis()) }
    LaunchedEffect(review.challengeId, review.validUntil) {
        while (now < review.validUntil) {
            delay(1_000)
            now = nowMillis()
        }
    }
    val expired = now >= review.validUntil
    WalletModalSheet("Review card payment", "Close card payment", busy, actions.closeReview,
        expanded = true, trailing = wide, footer = {
            if (expired) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusText("This payment quote expired.")
                WalletAction("Get a fresh quote", enabled = !busy) { actions.review(review.order) }
            } else WalletAction("Approve & pay USDC", enabled = !busy) { actions.pay(review) }
        }) {
        SettingsPanel(cardsUsdc(review.amount)) {
            WalletFact("Card value", cardsDollars(review.order.valueCents))
            WalletFact("Network", "Solana Mainnet")
            WalletFact("Provider fee", "0 USDC")
            WalletFact("Network fee", "Sponsored")
            val expires = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())
            WalletFact("Quote expires", expires.format(Instant.ofEpochMilli(review.validUntil)))
        }
        SolanaReviewRecipient("Your card account", review.payer)
        SolanaReviewRecipient("Card issuer payment address", review.payTo)
        SolanaReviewRecipient("Network fee payer", review.feePayer)
        QuietText("This public USDC payment uses your dedicated card account.")
    }
}

@Composable
private fun CardsInventoryPanel(cards: CardsPage, busy: Boolean, actions: CardsActions) {
    val inventory = cards.inventory
    if (inventory == null || inventory.items.isEmpty()) {
        WalletAction("Refresh issued cards", primary = false, enabled = !busy, action = actions.inventory)
        return
    }
    Text("Your issued cards", style = MaterialTheme.typography.titleLarge)
    inventory.items.forEach { item ->
        SettingsPanel("Card ending in ${item.lastFour}") {
            WalletFact("Prepaid value", cardsDollars(item.valueCents))
            WalletFact("Expires", item.expiry)
            cards.balance?.takeIf { it.orderId == item.orderId }?.let { balance ->
                val value = balance.valueCents
                if (value == null) StatusText("Card status pending")
                else {
                    WalletFact("Remaining balance", cardsDollars(value))
                    WalletFact("Status", balance.state.replaceFirstChar { it.uppercase() })
                }
            }
            WalletAction("Check balance", primary = false, enabled = !busy) { actions.balance(item.orderId) }
        }
    }
    if (inventory.cursor != null) WalletAction("Load older cards", primary = false, enabled = !busy, action = actions.older)
}

private val cardsCompactButton = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
