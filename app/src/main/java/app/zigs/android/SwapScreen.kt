package app.zigs.android

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
internal fun SwapScreen(
    network: WalletNetwork, scrollToTop: suspend () -> Unit = {}, live: LiveSwapActions? = null,
    estimate: suspend (SwapQuoteRequest) -> SwapEstimate,
) {
    var from by rememberSaveable { mutableStateOf(SwapAsset.Sol) }
    var to by rememberSaveable { mutableStateOf(SwapAsset.Zec) }
    var amount by rememberSaveable { mutableStateOf("") }
    var slippage by rememberSaveable { mutableIntStateOf(50) }
    var refresh by remember { mutableIntStateOf(0) }
    var reviewing by rememberSaveable { mutableStateOf(false) }
    val input = SwapQuoteInput(from, to, amount, slippage)
    val validated = remember(input) { if (amount.isBlank()) null else runCatching { input.validated() } }
    val request = validated?.getOrNull()
    var state by remember(input, refresh) { mutableStateOf<SwapEstimateState>(SwapEstimateState.Empty) }
    LaunchedEffect(input, refresh) {
        if (request == null) return@LaunchedEffect
        state = SwapEstimateState.Loading
        delay(400)
        try {
            val quote = estimate(request)
            require(quote.request == request) { "The estimate does not match your input." }
            state = SwapEstimateState.Ready(quote, Instant.now().plusMillis(swapEstimateLifetime))
            delay(swapEstimateLifetime)
            state = SwapEstimateState.Expired
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            state = SwapEstimateState.Unavailable(
                (error as? WalletFlowError)?.message ?: "The estimate could not be checked. Try again.")
        }
    }

    val record = live?.page?.liveSwaps?.firstOrNull { it.quote.deposit == live.page.openedSwap }
    BackHandler(enabled = reviewing || record != null) {
        if (record != null) live?.show?.invoke(null) else reviewing = false
    }
    LaunchedEffect(reviewing, record?.quote?.deposit) {
        scrollToTop()
        if (record != null) reviewing = false
    }
    if (record != null) {
        LiveSwapReceipt(record, live)
        return
    }
    val current = state as? SwapEstimateState.Ready
    val route = current?.let { liveRoute(live?.page, it.quote.request) }
    val retry = { refresh += 1 }
    if (reviewing) {
        ScreenTitle(if (route == null) "Review estimate" else "Review swap")
        if (current != null) {
            SwapEstimateReview(current)
            if (route != null && live != null) LiveQuoteConsent(live, route, current.quote.request, current.until)
        } else SwapEstimateMessage(state, retry)
        WalletAction("Back to swap", primary = false, enabled = live?.page?.busy != true) { reviewing = false }
        return
    }

    val swapView = LocalView.current
    var flipTarget by remember { mutableFloatStateOf(0f) }
    val flipAngle by animateFloatAsState(
        targetValue = flipTarget,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow),
        label = "swap-flip",
    )

    ScreenTitle("Swap", if (network == WalletNetwork.Testnet) "Estimates use Mainnet prices." else null)
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SwapSide("You send", from) { selected ->
                ZigsHapticGrammar.tick(swapView)
                if (selected == to) to = from
                from = selected
            }
            WalletField(amount, { amount = it }, "Amount in ${from.symbol}", busy = false, keyboard = KeyboardType.Decimal)
            validated?.exceptionOrNull()?.message?.let { StatusText(it) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
                Surface(
                    onClick = {
                        ZigsHapticGrammar.select(swapView)
                        flipTarget += 180f
                        val previous = from
                        from = to
                        to = previous
                    },
                    modifier = Modifier.padding(horizontal = 12.dp).size(44.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.graphicsLayer { rotationZ = flipAngle }) {
                        Glyph(R.drawable.zigs_swap, "Reverse pair")
                    }
                }
                HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
            }
            SwapSide("You receive", to) { selected ->
                ZigsHapticGrammar.tick(swapView)
                if (selected == from) from = to
                to = selected
            }
            if (current != null) {
                WalletFact("Estimated amount", to.format(current.quote.output))
                QuietText(current.quote.rate())
            } else if (amount.isBlank()) {
                QuietText("Enter an amount to get an estimate.")
            } else {
                SwapEstimateMessage(state, retry)
            }
            ZigsTactileNumpad(
                value = amount,
                symbol = from.symbol,
                onValueChange = { amount = it },
                maxDecimals = from.decimals,
            )
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Slippage tolerance", style = MaterialTheme.typography.titleMedium)
        WalletChoices(swapSlippage.map(::slippageText), swapSlippage.indexOf(slippage), enabled = true) {
            ZigsHapticGrammar.tick(swapView)
            slippage = swapSlippage[it]
        }
    }
    if (current != null) {
        val reviewLabel = if (route == null) "Review estimate" else "Review swap"
        ZigsSlideToConfirm(
            label = if (route == null) "Slide to review estimate" else "Slide to review swap",
            enabled = true,
            onConfirm = { reviewing = true },
        )
        TextButton(onClick = { reviewing = true }, modifier = Modifier.fillMaxWidth()) {
            Text(reviewLabel)
        }
    }
    QuietText("NEAR Intents receives the trading pair, amount, and slippage for an estimate.")
    if (live != null) LiveSwapHistory(live)
}

@Composable
private fun SwapSide(label: String, asset: SwapAsset, choose: (SwapAsset) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        WalletChoices(SwapAsset.entries.map { it.symbol }, asset.ordinal, enabled = true) { index ->
            choose(SwapAsset.entries[index])
        }
        QuietText("${asset.network} Mainnet")
    }
}

@Composable
private fun SwapEstimateMessage(state: SwapEstimateState, retry: () -> Unit) {
    when (state) {
        SwapEstimateState.Empty -> Unit
        SwapEstimateState.Loading -> StatusText("Getting an estimate from NEAR Intents…")
        SwapEstimateState.Expired -> {
            StatusText("This estimate expired.")
            WalletAction("Refresh estimate", primary = false, action = retry)
        }
        is SwapEstimateState.Unavailable -> {
            StatusText(state.reason)
            WalletAction("Refresh estimate", primary = false, action = retry)
        }
        is SwapEstimateState.Ready -> Unit
    }
}

@Composable
private fun SwapEstimateReview(ready: SwapEstimateState.Ready) {
    val quote = ready.quote
    val ask = quote.request
    val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            WalletFact("You send", ask.from.format(ask.amount))
            WalletFact("Estimated amount you receive", ask.to.format(quote.output))
            WalletFact("Estimated minimum", ask.to.format(quote.minimum))
            WalletFact("Rate", quote.rate())
            WalletFact("Slippage", slippageText(ask.slippageBps))
            quote.durationSeconds?.let { seconds ->
                val duration = if (seconds < 90) "$seconds seconds" else "${Math.round(seconds / 60.0)} minutes"
                WalletFact("Estimated time", duration)
            }
            quote.quotedAt?.let { WalletFact("Quoted at", time.format(it)) }
            WalletFact("Refresh estimate by", time.format(ready.until))
            WalletFact("Provider", "NEAR Intents")
        }
    }
}

private fun slippageText(bps: Int) = "${java.math.BigDecimal.valueOf(bps.toLong(), 2).stripTrailingZeros().toPlainString()}%"

private sealed interface SwapEstimateState {
    data object Empty : SwapEstimateState
    data object Loading : SwapEstimateState
    data object Expired : SwapEstimateState
    data class Unavailable(val reason: String) : SwapEstimateState
    data class Ready(val quote: SwapEstimate, val until: Instant) : SwapEstimateState
}
