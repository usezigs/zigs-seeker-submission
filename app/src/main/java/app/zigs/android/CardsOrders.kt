package app.zigs.android

import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Locale
import org.json.JSONObject

internal const val cardsMainnet = "solana:5eykt4UsFv8P8NJdTREpY1vzqKqZKvdp"
internal const val cardsUsdcMint = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"
internal val cardValueOptions = listOf(5_000L, 10_000L, 25_000L, 50_000L, 100_000L)
internal val cardReference = Regex("[A-Za-z0-9:_-]{1,160}")
internal val cardCents = 500L..100_000L

internal enum class CardOrderState(val wire: String, val label: String) {
    Funded("funded", "Ready to review"), Review("paymentReview", "Quote ready"),
    Dispatching("dispatching", "Payment status pending"), Uncertain("uncertain", "Payment outcome unknown"),
    Issuing("issuing", "Payment confirmed · issuance pending"), Ready("ready", "Card ready"),
    Credit("credit", "Provider credit recorded"), Cancelled("cancelled", "Order canceled");

    val prePayment get() = this == Funded || this == Review
    val canCheck get() = this in setOf(Dispatching, Uncertain, Issuing, Ready)
    val canStartAnother get() = this == Ready || this == Credit || this == Cancelled
}

internal data class CardsOrderSummary(val valueCents: Long, val state: CardOrderState, val id: String)
internal data class CardsFunding(val valueCents: Long, val payer: String, val available: Long, val shortfall: Long)
internal data class CardsQuote(val order: CardsOrderSummary? = null, val funding: CardsFunding? = null)
internal data class CardsReview(
    val order: CardsOrderSummary, val payer: String, val payTo: String, val feePayer: String,
    val challengeId: String, val validUntil: Long, val timeoutSeconds: Long,
    val recentBlockhash: String?,
) {
    val amount: Long get() = order.valueCents * 10_000
    val resourceUrl: String get() = "https://laso.finance/get-card?amount=${cardsDecimal(order.valueCents, 2)}"
}

internal data class CardsInventoryItem(val orderId: String, val valueCents: Long, val lastFour: String, val expiry: String)
internal data class CardsInventory(val items: List<CardsInventoryItem>, val cursor: String?)
internal data class CardsBalance(val orderId: String, val state: String, val valueCents: Long?, val observedAt: Long)
internal data class CardsObservation(val signature: String, val slot: Long)
internal data class CardsOutcome(val order: CardsOrderSummary, val observation: CardsObservation? = null)

internal fun cardsDecimal(amount: Long, places: Int): String =
    BigDecimal.valueOf(amount, places).stripTrailingZeros().toPlainString()

internal fun cardsUsdc(amount: Long) = "${cardsDecimal(amount, 6)} USDC"
internal fun cardsDollars(cents: Long): String =
    NumberFormat.getCurrencyInstance(Locale.US).format(BigDecimal.valueOf(cents, 2))

internal fun checkCardsOrder(result: JSONObject, payer: String, orderId: String? = null, value: Long? = null): CardsOrderSummary {
    val cents = result.whole("faceCents") ?: invalidCardsResponse()
    val state = CardOrderState.entries.firstOrNull { it.wire == result.text("state") } ?: invalidCardsResponse()
    val id = result.text("id")?.takeIf(cardReference::matches) ?: invalidCardsResponse()
    val opening = result.text("openingUsdcAtomic")?.takeIf(cardAtomic::matches)?.toBigIntegerOrNull()
    if (result.text("payer") != payer || cents !in cardCents || value != null && cents != value ||
        orderId != null && id != orderId || result.text("paymentUsdcAtomic") != (cents * 10_000).toString() ||
        result.text("providerFeeUsdcAtomic") != "0" || (result.whole("validUntil") ?: 0) <= 0 ||
        opening == null || opening < (cents * 10_000).toBigInteger()) invalidCardsResponse()
    return CardsOrderSummary(cents, state, id)
}

internal fun checkCardsFunding(result: JSONObject, payer: String, value: Long): CardsFunding {
    val receive = result.getJSONObject("receive")
    val initialized = receive.opt("accountInitialized") as? Boolean ?: invalidCardsResponse()
    val available = cardUnits(result, "availableUsdcAtomic")
    val shortfall = cardUnits(result, "shortfallUsdcAtomic")
    val total = value * 10_000
    if (receive.text("payer") != payer || receive.text("network") != cardsMainnet ||
        receive.text("mint") != cardsUsdcMint || receive.text("tokenAccount") != cardsUsdcAccount(payer) ||
        result.text("paymentUsdcAtomic") != total.toString() || shortfall <= 0 || available > total ||
        shortfall != total - available || !initialized && available != 0L) invalidCardsResponse()
    return CardsFunding(value, payer, available, shortfall)
}

internal fun checkCardsReview(
    result: JSONObject, order: CardsOrderSummary, payer: String, payees: Set<String>, sponsors: Set<String>, now: Long,
): CardsReview {
    val current = result.getJSONObject("order")
    val checked = checkCardsOrder(current, payer, order.id, order.valueCents)
    val challenge = current.getJSONObject("challenge")
    val terms = result.getJSONObject("approval")
    val payTo = terms.text("payTo")?.takeIf(payees::contains) ?: invalidCardsResponse()
    val sponsor = terms.text("feePayer")?.takeIf(sponsors::contains) ?: invalidCardsResponse()
    val id = challenge.text("id")?.takeIf(cardReference::matches) ?: invalidCardsResponse()
    val expiry = terms.whole("validUntil") ?: invalidCardsResponse()
    val timeout = terms.whole("maxTimeoutSeconds") ?: invalidCardsResponse()
    val blockhash = if (terms.has("recentBlockhash")) checkedCardsKey(terms, "recentBlockhash") else null
    val review = CardsReview(checked, payer, payTo, sponsor, id, expiry, timeout, blockhash)
    if (checked.state != CardOrderState.Review || setOf(payer, payTo, sponsor).size != 3 ||
        terms.whole("faceCents") != order.valueCents || terms.text("providerFeeUsdcAtomic") != "0" ||
        terms.text("paymentUsdcAtomic") != review.amount.toString() ||
        challenge.text("amountUsdcAtomic") != review.amount.toString() ||
        challenge.text("payee") != payTo || challenge.text("feePayer") != sponsor ||
        challenge.whole("validUntil") != expiry || timeout !in 1..300 || expiry - now !in 1..(timeout * 1_000 + 5_000) ||
        terms.whole("x402Version") != 2L || terms.text("scheme") != "exact" ||
        terms.text("product") != "usa_prepaid_card" || terms.text("network") != cardsMainnet ||
        terms.text("asset") != cardsUsdcMint || terms.text("resourceUrl") != review.resourceUrl) invalidCardsResponse()
    return review
}

internal fun checkCardsInventory(response: JSONObject): CardsInventory {
    val items = response.getJSONArray("items")
    if (items.length() > 20) invalidCardsResponse()
    val entries = (0 until items.length()).map {
        val item = items.getJSONObject(it)
        val cents = item.whole("faceCents")?.takeIf { value -> value in cardCents } ?: invalidCardsResponse()
        val id = item.text("orderId")?.takeIf(cardReference::matches) ?: invalidCardsResponse()
        val lastFour = item.text("lastFour")?.takeIf(cardLastFour::matches) ?: invalidCardsResponse()
        val expiry = item.text("expiry")?.takeIf(cardExpiry::matches) ?: invalidCardsResponse()
        CardsInventoryItem(id, cents, lastFour, expiry)
    }
    val cursor = if (response.isNull("cursor")) null else response.getString("cursor")
    if (entries.distinctBy { it.orderId }.size != entries.size ||
        cursor != null && (cursor != entries.lastOrNull()?.orderId || !cardReference.matches(cursor))) invalidCardsResponse()
    return CardsInventory(entries, cursor)
}

internal fun checkCardsBalance(result: JSONObject, id: String): CardsBalance {
    val observed = result.whole("observedAt")?.takeIf { it > 0 } ?: invalidCardsResponse()
    val state = result.text("displayState") ?: invalidCardsResponse()
    if (result.text("status") == "pending" && state == "pending") return CardsBalance(id, state, null, observed)
    val cents = result.whole("balanceCents")?.takeIf { it in 0..cardCents.last } ?: invalidCardsResponse()
    if (result.text("status") != "ready" || state !in setOf("ready", "depleted", "expired") ||
        result.text("lastFour")?.let(cardLastFour::matches) != true ||
        result.text("expiry")?.let(cardExpiry::matches) != true) invalidCardsResponse()
    return CardsBalance(id, state, cents, observed)
}

internal fun cardsUsdcAccount(owner: String): String =
    SolanaEngine.call("cardsUsdcAccount", NearBase58.decode(owner, 32).hex())

internal fun checkedCardsKey(response: JSONObject, field: String): String {
    val value = response.text(field) ?: invalidCardsResponse()
    NearBase58.decode(value, 32)
    return value
}

internal fun invalidCardsResponse(): Nothing = throw WalletFlowError("The Cards response could not be verified.")
private fun cardUnits(data: JSONObject, field: String) =
    data.text(field)?.takeIf(cardAtomic::matches)?.toLongOrNull() ?: invalidCardsResponse()

private val cardAtomic = Regex("0|[1-9][0-9]{0,19}")
private val cardLastFour = Regex("[0-9]{4}")
private val cardExpiry = Regex("(0[1-9]|1[0-2])/[0-9]{2}")
