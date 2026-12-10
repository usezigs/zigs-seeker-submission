package app.zigs.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp

internal enum class ReceiveAsset(val label: String, val icon: Int) {
    Zec("ZEC", R.drawable.zigs_zec),
    Sol("SOL", R.drawable.zigs_sol),
    Usdc("USDC", R.drawable.zigs_usdc),
}
internal data class ReceiveSelection(val asset: ReceiveAsset = ReceiveAsset.Zec, val publicZec: Boolean = false)

internal data class SolanaSendFields(
    val asset: SolanaPaymentKind = SolanaPaymentKind.Sol,
    val sol: SolanaPaymentInput = SolanaPaymentInput(SolanaPaymentKind.Sol, "", ""),
    val usdc: SolanaPaymentInput = SolanaPaymentInput(SolanaPaymentKind.Usdc, "", ""),
) {
    val current get() = if (asset == SolanaPaymentKind.Sol) sol else usdc
    fun withCurrent(input: SolanaPaymentInput): SolanaSendFields =
        if (asset == SolanaPaymentKind.Sol) copy(sol = input) else copy(usdc = input)
}

internal data class PrivateSolanaSendFields(
    val asset: String = "SOL",
    val sol: PrivateSolanaPaymentInput = PrivateSolanaPaymentInput("", ""),
    val usdc: PrivateSolanaPaymentInput = PrivateSolanaPaymentInput("", "", "USDC"),
) {
    val current get() = if (asset == "SOL") sol else usdc
    fun edit(input: PrivateSolanaPaymentInput): PrivateSolanaSendFields = when {
        input.asset != asset -> copy(asset = input.asset)
        asset == "SOL" -> copy(sol = input)
        else -> copy(usdc = input)
    }
}

internal fun WalletPage.transferSolanaMode(zcashOnly: Boolean = false): SolanaSetupMode? = when {
    pairedZcash -> SolanaSetupMode.privateMode(rules.network)
    zcashOnly -> null
    rules.network == WalletNetwork.Testnet -> SolanaSetupMode.PrivateDevnet
    solanaMode == SolanaSetupMode.PrivateMainnet -> SolanaSetupMode.PrivateMainnet
    else -> SolanaSetupMode.Public
}

@Composable
internal fun WalletSend(
    page: WalletPage, solanaSelected: Boolean, pickSolana: (Boolean) -> Unit,
    privateAsset: String = "SOL", pickPrivateAsset: (String) -> Unit = {},
    mode: SolanaSetupMode? = page.transferSolanaMode(),
    importRequest: @Composable (() -> Unit)? = null,
    openTrackedRequests: (() -> Unit)? = null,
    zcash: @Composable () -> Unit, solana: @Composable () -> Unit,
) {
    ScreenTitle("Send", "Choose an asset, enter the payment, and check the recipient.")
    openTrackedRequests?.let {
        WalletAction("Payment requests", Modifier.wrapContentWidth(), primary = false, enabled = !page.busy, action = it)
    }
    if (mode != null) {
        val labels = if (mode.isPrivate) listOf("ZEC", "SOL", "USDC") else listOf("ZEC", "SOL or USDC")
        val selected = if (!solanaSelected) 0 else if (mode.isPrivate && privateAsset == "USDC") 2 else 1
        ComposerChoices("Asset", labels, selected, !page.busy) {
            if (mode.isPrivate && it > 0) pickPrivateAsset(labels[it])
            pickSolana(it > 0)
        }
    }
    importRequest?.invoke()
    if (solanaSelected && mode != null) solana() else zcash()
}

@Composable
internal fun PublicZecSendForm(
    page: WalletPage, form: RecipientForm, change: (RecipientForm) -> Unit, refresh: () -> Unit,
    prepare: () -> Unit, open: () -> Unit,
) {
    AssetContext("Send public ZEC", page.rules.network.label, "The amount leaving this balance is visible on chain.")
    val identity = page.publicZec?.identity
    if (identity == null) {
        StatusText(page.publicZec?.status ?: "Waiting to verify the public ZEC address.")
        return
    }
    LaunchedEffect(identity.address) { refresh() }
    val funds = page.publicZecFunds
    val balance = (funds as? PublicZecFunds.Ready)?.balance
    when {
        balance != null -> WalletFact("Public balance", (if (balance.more) "At least " else "") + formatZec(balance.total))
        funds == PublicZecFunds.Unavailable -> StatusText("The public ZEC balance could not be read.")
        else -> StatusText("Reading the public ZEC balance…")
    }
    if (funds == PublicZecFunds.Unavailable) {
        WalletAction("Refresh public balance", primary = false, enabled = !page.busy, action = refresh)
    }
    page.publicZecSendError?.let { StatusText(it) }
    val active = page.publicZecSend
    if (active != null) {
        StatusText(active.status.label)
        WalletAction("View public ZEC payment", primary = false, enabled = !page.busy, action = open)
        if (!active.canReplace) return
    }
    WalletField(form.address, { change(form.copy(address = it)) }, "Recipient address", page.busy, KeyboardType.Uri)
    SavedRecipientPicker(page, setOf(RecipientDestination.zec(page.rules.network))) { change(form.copy(address = it)) }
    WalletField(form.amount, { change(form.copy(amount = it)) }, "Amount in ZEC", page.busy, KeyboardType.Decimal)
    WalletField(form.memo, { change(form.copy(memo = it)) }, "Memo for a private recipient, optional", page.busy)
    WalletAction("Review payment", enabled = !page.busy && page.zcashHistoryCurrent && (balance?.total ?: 0) > 0 &&
        page.publicZecSendError == null && form.address.isNotBlank() && form.amount.isNotBlank(), action = prepare)
}

@Composable
internal fun WalletReceive(
    page: WalletPage, choice: ReceiveSelection, pick: (ReceiveSelection) -> Unit, openSolana: () -> Unit,
    refreshPublicZec: () -> Unit, prepareMove: () -> Unit = {}, openMove: () -> Unit = {},
    openPrivateSolana: () -> Unit = {}, checkPrivatePrograms: () -> Unit = {},
    openTrackedRequests: (() -> Unit)? = null, titleVisible: Boolean = true, openPrivateDeposit: (() -> Unit)? = null,
    mode: SolanaSetupMode? = page.transferSolanaMode(),
) {
    if (titleVisible) ScreenTitle("Receive", page.walletName.takeIf(String::isNotBlank))
    val asset = if (mode != null) choice.asset else ReceiveAsset.Zec
    if (mode != null) ReceiveAssetTabs(asset, !page.busy) { pick(choice.copy(asset = it)) }
    val publicZec = !page.pairedZcash && choice.publicZec
    key(page.walletGroup, page.rules.network, asset, publicZec) {
        when {
            asset == ReceiveAsset.Zec -> {
                if (!page.pairedZcash && (page.publicZec != null || publicZec)) {
                    WalletChoices(listOf("Private", "Public"), if (publicZec) 1 else 0, !page.busy) {
                        pick(choice.copy(publicZec = it == 1))
                    }
                }
                if (publicZec) PublicZecReceive(page, refreshPublicZec, prepareMove, openMove)
                else PrivateZecReceive(page, openTrackedRequests)
            }
            mode?.isPrivate == true -> PrivateSolanaReceive(page, asset, openPrivateSolana, checkPrivatePrograms, openPrivateDeposit)
            else -> PublicSolanaReceive(page, asset, openSolana)
        }
    }
}

@Composable
private fun PrivateZecReceive(page: WalletPage, openTrackedRequests: (() -> Unit)?) {
    val network = page.rules.network
    if (page.replacement != null) {
        AssetContext("Private ZEC", network.label)
        StatusText("Use the replacement wallet’s Zcash address.")
        return
    }
    val current = page.requestWalletAddress
    val address = current?.takeIf { it.startsWith(network.addressPrefix) }
    if (address == null) {
        AssetContext("Private ZEC", network.label)
        StatusText(if (current == null) "Your Zcash address appears after this device verifies the wallet."
            else "The private ZEC address could not be verified on ${network.label}.")
    } else {
        ReceiveAddressPanel(ReceiveAsset.Zec, "Private ZEC address", page.rules.network.label, address,
            "Copy ZEC address", "Only send ZEC to this address.",
            "Use an Orchard-compatible wallet. Shielded transfers hide the recipient and amount on chain. " +
                "Transparent senders expose their address and amount.", page.busy, page.rules.network)
        if (openTrackedRequests == null) ZcashRequestAction(page, enabled = !page.busy)
        else BoxWithConstraints(Modifier.fillMaxWidth()) {
            val tracked: @Composable () -> Unit = {
                WalletAction("Payment requests", primary = false, enabled = !page.busy, action = openTrackedRequests)
            }
            if (maxWidth >= 600.dp) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { ZcashRequestAction(page, enabled = !page.busy) }
                Box(Modifier.weight(1f)) { tracked() }
            } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ZcashRequestAction(page, enabled = !page.busy)
                tracked()
            }
        }
    }
}

@Composable
private fun PublicSolanaReceive(page: WalletPage, asset: ReceiveAsset, openSolana: () -> Unit) {
    val verifiedWallet = page.requestWalletAddress != null
    val identity = page.publicSolana?.identity?.takeIf { verifiedWallet }
    if (identity == null) {
        AssetContext("Public SOL and USDC", "Solana Mainnet")
        StatusText(if (!verifiedWallet) "Your Solana address appears after this device verifies the wallet."
            else page.publicSolana?.status ?: "Open Solana to check whether this wallet is ready to receive.")
        WalletAction("Open Solana", primary = false, enabled = !page.busy, action = openSolana)
    } else {
        ReceiveAddressPanel(asset, "Public SOL and USDC", "Solana Mainnet", identity.address,
            "Copy public Solana address", "Only send SOL or USDC on Solana Mainnet to this address.",
            "The receiving address and amount are public on chain.", page.busy)
    }
}

@Composable
private fun PublicZecReceive(
    page: WalletPage, refreshBalance: () -> Unit, prepareMove: () -> Unit, openMove: () -> Unit,
) {
    val network = page.rules.network
    val current = page.publicZec?.identity
    val prefix = if (network == WalletNetwork.Mainnet) "t3" else "t2"
    val identity = current?.takeIf { page.requestWalletAddress != null && it.address.startsWith(prefix) }
    if (identity == null) {
        AssetContext("Public ZEC", network.label)
        StatusText(if (current != null) "The public ZEC address could not be verified on ${network.label}."
            else page.publicZec?.status ?: "Waiting to verify the public ZEC keys.")
        return
    }
    LaunchedEffect(identity.address) { refreshBalance() }
    ReceiveAddressPanel(ReceiveAsset.Zec, "Public ZEC address", page.rules.network.label, identity.address,
        "Copy public ZEC address", "Only send ZEC to this address.",
        "The address, balance and amounts are public on chain.", page.busy, page.rules.network)
    when (val funds = page.publicZecFunds) {
        null, PublicZecFunds.Reading -> StatusText("Reading the public ZEC balance…")
        PublicZecFunds.Unavailable -> StatusText("The public ZEC balance could not be read.")
        is PublicZecFunds.Ready -> {
            val amount = formatZec(funds.balance.total)
            val shown = if (funds.balance.more) "At least $amount" else amount
            WalletFact("Public balance", shown)
        }
    }
    WalletAction("Refresh public balance", primary = false, enabled = !page.busy &&
        page.publicZecFunds != PublicZecFunds.Reading, action = refreshBalance)
    page.zecMoveError?.let { StatusText(it) }
    page.zecMove?.let {
        StatusText(it.status.label)
        WalletAction("View public ZEC move", primary = false, enabled = !page.busy, action = openMove)
    }
    val balance = (page.publicZecFunds as? PublicZecFunds.Ready)?.balance
    if (balance != null && balance.total > 0 && page.zecMove?.canReplace != false && page.zecMoveError == null) {
        WalletAction("Make private", enabled = !page.busy && page.zcashHistoryCurrent, action = prepareMove)
    }
}

@Composable
internal fun PublicSolanaSend(
    page: WalletPage, fields: SolanaSendFields, change: (SolanaSendFields) -> Unit,
    prepare: (SolanaPaymentInput) -> Unit, openSolana: () -> Unit, chooseAsset: Boolean = true,
) {
    AssetContext("Public SOL and USDC", SolanaSetupMode.privateMode(page.rules.network).networkLabel,
        "The recipient address and amount are public on chain.")
    val setup = page.publicSolana
    if (setup?.identity == null) {
        StatusText(setup?.status ?: "Open Solana to check whether this wallet is ready to send.")
        WalletAction("Open Solana", primary = false, enabled = !page.busy, action = openSolana)
        return
    }
    SolanaSendForm(page, fields, change, prepare, chooseAsset)
    WalletAction("Solana payment setup", primary = false, enabled = !page.busy, action = openSolana)
}

@Composable
private fun SolanaSendForm(
    page: WalletPage, fields: SolanaSendFields, change: (SolanaSendFields) -> Unit, prepare: (SolanaPaymentInput) -> Unit,
    chooseAsset: Boolean,
) {
    val input = fields.current
    val busy = page.busy
    val isSol = input.kind == SolanaPaymentKind.Sol
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (chooseAsset) ComposerChoices("Asset", listOf("SOL", "USDC"), if (isSol) 0 else 1, !busy) {
            change(fields.copy(asset = if (it == 0) SolanaPaymentKind.Sol else SolanaPaymentKind.Usdc))
        }
        WalletField(input.recipient, { change(fields.withCurrent(input.copy(recipient = it))) },
            "Solana recipient address", busy, KeyboardType.Uri)
        SavedRecipientPicker(page, setOf(RecipientDestination.publicSolana(input.kind))) {
            change(fields.withCurrent(input.copy(recipient = it)))
        }
        WalletField(input.amount, { change(fields.withCurrent(input.copy(amount = it))) },
            if (isSol) "Amount in SOL" else "Amount in USDC", busy, KeyboardType.Decimal)
        WalletAction("Review payment", enabled = !busy && input.recipient.isNotBlank() && input.amount.isNotBlank()) {
            prepare(input)
        }
    }
}

@Composable
internal fun ComposerChoices(label: String, choices: List<String>, selected: Int, enabled: Boolean,
    unavailableChoice: Int? = null, choose: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        QuietText(label)
        Surface(shape = RoundedCornerShape(12.dp), color = colors.surfaceContainer,
            border = BorderStroke(1.dp, colors.outlineVariant)) {
            Row(Modifier.fillMaxWidth().padding(3.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                choices.forEachIndexed { index, text ->
                    val active = index == selected
                    val choiceEnabled = enabled && index != unavailableChoice
                    Surface(Modifier.weight(1f), shape = shape,
                        color = if (active) colors.surface else colors.surfaceContainer,
                        border = if (active) BorderStroke(1.dp, colors.outline) else null) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(active, enabled = choiceEnabled, role = Role.RadioButton, onClick = { choose(index) })
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically) {
                            when (text) {
                                "ZEC" -> Glyph(R.drawable.zigs_zec, tint = Color.Unspecified)
                                "SOL", "SOL or USDC" -> Glyph(R.drawable.zigs_sol, tint = Color.Unspecified)
                                "USDC" -> Glyph(R.drawable.zigs_usdc, tint = Color.Unspecified)
                            }
                            Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                                color = if (choiceEnabled && active) colors.onSurface else colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AssetContext(title: String, network: String, detail: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        QuietText(network)
        detail?.let { QuietText(it) }
    }
}

@Composable
internal fun WalletChoices(
    labels: List<String>, selected: Int, enabled: Boolean, role: Role = Role.RadioButton,
    horizontalPadding: Dp = 8.dp, choose: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { index, label ->
            val active = index == selected
            Surface(
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(8.dp),
                color = if (active) colors.primary else colors.surface,
                contentColor = if (active) colors.onPrimary else colors.onSurface,
                border = BorderStroke(1.dp, if (active) colors.primary else colors.outline),
            ) {
                Box(
                    Modifier.selectable(active, enabled = enabled, role = role, onClick = { choose(index) })
                        .heightIn(min = 48.dp).padding(horizontal = horizontalPadding, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                }
            }
        }
    }
}
