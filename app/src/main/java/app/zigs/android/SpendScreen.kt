package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp

internal enum class SpendOption(val label: String) {
    Cards("Cards"),
    Flexa("Flexa"),
    GiftCards("Gift cards"),
}

internal object SpendState {
    @Volatile
    var selected: SpendOption = SpendOption.Cards
}

@Composable
internal fun SpendHubScreen(
    page: WalletPage,
    wallet: WalletViewModel,
    zcashOnly: Boolean,
    openProtection: () -> Unit,
    fundCards: (CardsFunding) -> Unit,
    openSwapFromCards: () -> Unit,
    onFlexaTransactionRequest: (FlexaCheckoutRequest) -> Unit,
    onFlexaPayViaSend: () -> Unit,
    onGiftCardPaySolanaUsdc: (address: String, amount: String) -> Unit,
    onGiftCardSettleViaSwap: () -> Unit,
) {
    val view = LocalView.current
    var selected by rememberSaveable { mutableStateOf(SpendState.selected) }

    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SpendOption.entries.forEach { opt ->
            FilterChip(
                selected = selected == opt,
                onClick = {
                    ZigsHapticGrammar.tick(view)
                    SpendState.selected = opt
                    selected = opt
                },
                label = { Text(opt.label) },
            )
        }
    }

    when (selected) {
        SpendOption.Cards -> if (!zcashOnly) CardsScreen(page, wallet, openProtection, fundCards, openSwapFromCards)
        SpendOption.Flexa -> FlexaSpendScreen(
            page = page,
            onTransactionRequest = onFlexaTransactionRequest,
            onPayViaSend = onFlexaPayViaSend,
        )
        SpendOption.GiftCards -> GiftCardsScreen(
            page = page,
            onPaySolanaUsdc = onGiftCardPaySolanaUsdc,
            onSettleViaSwap = onGiftCardSettleViaSwap,
        )
    }
}

@Composable
internal fun ActivityModeToggle(
    current: Route,
    approvalsWaiting: Int,
    onSelect: (Route) -> Unit,
) {
    val view = LocalView.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = current == Route.Approvals,
            onClick = {
                ZigsHapticGrammar.tick(view)
                onSelect(Route.Approvals)
            },
            label = {
                Text(if (approvalsWaiting > 0) "Approvals ($approvalsWaiting)" else "Approvals")
            },
        )
        FilterChip(
            selected = current == Route.Activity,
            onClick = {
                ZigsHapticGrammar.tick(view)
                onSelect(Route.Activity)
            },
            label = { Text("History") },
        )
    }
}
