package app.zigs.android.seeker

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.zigs.android.ExactText
import app.zigs.android.QuietText
import app.zigs.android.R
import app.zigs.android.ScreenTitle
import app.zigs.android.StatusText
import app.zigs.android.WalletAction
import app.zigs.android.WalletFact
import app.zigs.android.WalletField
import app.zigs.android.WalletPage
import app.zigs.android.WalletPanel
import com.solanamobile.seekerconnect.WalletAvailability
import com.solanamobile.seekerconnect.compose.SeekerConnectButton

internal val LocalSeeker = staticCompositionLocalOf<SeekerViewModel?> { null }

// Seeker accents on top of the Zigs palette: mint for verified states, lavender for hardware approvals.
internal object SeekerColors {
    val mint = Color(0xFFCFE6E4)
    val lavender = Color(0xFFECE4FD)
    val ink = Color(0xFF0C0C0E)
}

internal data class FundTarget(val label: String, val address: String, val network: SeekerNetwork)

private tailrec fun Context.activity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

@Composable
internal fun SeekerLabel(index: Int, text: String) {
    Text("%03d".format(index) + " / " + text.uppercase(), fontFamily = FontFamily.Monospace, fontSize = 11.sp,
        letterSpacing = 1.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SeekerBadge(text: String, color: Color = SeekerColors.mint) {
    Text(text, color = SeekerColors.ink, style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.background(color, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
}

@Composable
internal fun SeekerWelcomeCard() {
    val seeker = LocalSeeker.current ?: return
    val open = seeker::open
    val state by seeker.state.collectAsStateWithLifecycle()
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SeekerLabel(1, if (state.certified) "Seeker detected" else "Seeker Edition")
            Text(if (state.certified) "Made for your Seeker" else "Connect a Solana wallet",
                style = MaterialTheme.typography.titleMedium)
            QuietText(if (state.certified) "Fund Zigs from Seed Vault Wallet, and get Zigs Pro free with your Seeker."
                else "Fund Zigs from any Mobile Wallet Adapter wallet. Seeker owners get Zigs Pro free.")
            if (state.verified) SeekerBadge("Seeker verified · Pro included")
            state.domain?.let { SeekerBadge(it, SeekerColors.lavender) }
            if (state.address == null) SeekerConnectButton(onClick = open, modifier = Modifier.fillMaxWidth())
            else WalletAction("Open Seeker", primary = false, action = open)
        }
    }
}

@Composable
internal fun SeekerFrame(screen: SeekerPage, page: WalletPage, seeker: SeekerViewModel) {
    BackHandler(onBack = seeker::back)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp).widthIn(max = 640.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            WalletAction("Back", Modifier, primary = false, icon = R.drawable.zigs_back, action = seeker::back)
            when (screen) {
                SeekerPage.Home -> SeekerScreen(
                    walletIds = page.wallets.map { it.id },
                    activeWallet = page.walletGroup,
                    targets = page.fundTargets(),
                    openAirgap = seeker::openAirgap,
                    openNfc = seeker::openNfc,
                    startPreset = { seeker.back() },
                )
                SeekerPage.Airgap -> AirgapScreen(page.walletName.ifBlank { null })
                SeekerPage.Nfc -> SeekerNfcScreen(seeker.state.value.address, page.walletName.ifBlank { null })
            }
        }
    }
}

@Composable
internal fun SeekerScreen(
    walletIds: List<String>,
    activeWallet: String?,
    targets: List<FundTarget>,
    openAirgap: () -> Unit,
    openNfc: () -> Unit,
    startPreset: () -> Unit,
) {
    val seeker = LocalSeeker.current ?: return
    val state by seeker.state.collectAsStateWithLifecycle()
    val host = LocalContext.current.activity() ?: return
    val view = LocalView.current
    val hapticCode = if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
    LaunchedEffect(Unit) { seeker.refreshAvailability() }
    LaunchedEffect(activeWallet) { activeWallet?.let(seeker::refreshPro) }
    LaunchedEffect(state.verified) { if (state.verified) view.performHapticFeedback(hapticCode) }
    LaunchedEffect((state.funding as? FundingStatus.Sent)?.confirmed) {
        if ((state.funding as? FundingStatus.Sent)?.confirmed == true) view.performHapticFeedback(hapticCode)
    }
    ScreenTitle("Seeker", when (state.availability) {
        WalletAvailability.CERTIFIED -> "Seed Vault Wallet found on this phone."
        WalletAvailability.OTHER -> "A Solana wallet app was found. Seeker-only features need a Seeker."
        WalletAvailability.NONE -> "No Solana wallet app found. Install one, or use a Seeker."
    })
    SeekerHardwareHeroCard(state)
    state.error?.let { StatusText(it) }
    ConnectionPanel(state, connect = { seeker.connect(host) }, disconnect = seeker::disconnect,
        network = seeker::selectNetwork)
    ProPanel(state, walletIds, activeWallet) { seeker.verifySeeker(host, walletIds) }
    FundPanel(state, targets) { address, amount -> seeker.fund(host, address, amount) }
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SeekerLabel(4, "Offline signer")
            Text("Air-gapped QR co-signer", style = MaterialTheme.typography.titleMedium)
            QuietText("Turn an Airplane Mode Seeker into an offline hardware co-signer using camera QR codes and Seed Vault.")
            WalletAction("Open Offline Signer", primary = false, action = openAirgap)
        }
    }
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SeekerLabel(5, "NFC tap")
            Text("Tap-to-pair & tap-to-pay", style = MaterialTheme.typography.titleMedium)
            QuietText("Hold two Seekers back-to-back to exchange threshold pairing codes or pass a direct payment request.")
            WalletAction("Open Seeker NFC", primary = false, action = openNfc)
        }
    }
    SeekerTwoOfThreePresetCard(onStart = startPreset)
    SceneBanner(
        asset = "ironwood-scene.webp",
        kicker = "SHIELDED ZCASH ENGINE",
        title = "Orchard FROST Threshold Vault",
        subtitle = "Zero-knowledge shielded ZEC with hardware-backed Seed Vault recovery.",
    )
    SceneBanner(
        asset = "helius-ring-scene.webp",
        kicker = "PRIVATE SOLANA ENGINE",
        title = "Private & Public SOL + USDC",
        subtitle = "Auto-configured Private Solana alongside shielded Zcash on every new wallet.",
    )
    EmbossedZebraFooter()
}

// #72 + #73: Hero Seeker Hardware Card showing .skr handle, Genesis Pro badge, and Seed Vault status.
@Composable
private fun SeekerHardwareHeroCard(state: SeekerState) {
    val isConnected = state.address != null
    val title = state.domain?.takeIf { it.isNotBlank() }
        ?: state.address?.let { it.take(6) + "…" + it.takeLast(4) }
        ?: "Ready for Seed Vault"
    WalletPanel(Modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth()) {
            PebbledLeatherGrain(Modifier.matchParentSize(), alpha = 0.12f)
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    TrackedKicker("SEEKER HARDWARE")
                    if (state.verified) {
                        HolographicGenesisBadge()
                    } else {
                        SeekerStatusChip(
                            label = if (isConnected) "CONNECTED" else "STANDBY",
                            tone = if (isConnected) SeekerChipTone.Mint else SeekerChipTone.Lavender,
                        )
                    }
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    color = Color(0xFFF4F3F0),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SeekerStatusChip(
                        label = state.network.label.uppercase(),
                        tone = SeekerChipTone.Lavender,
                    )
                    SeekerStatusChip(
                        label = if (state.availability == WalletAvailability.CERTIFIED) "SEED VAULT" else "MWA READY",
                        tone = SeekerChipTone.Mint,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionPanel(state: SeekerState, connect: () -> Unit, disconnect: () -> Unit,
    network: (SeekerNetwork) -> Unit) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SeekerLabel(1, "Wallet")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SeekerNetwork.entries.forEach {
                    FilterChip(selected = state.network == it, onClick = { network(it) }, enabled = !state.busy,
                        label = { Text(it.label) })
                }
            }
            val address = state.address
            if (address == null) {
                SeekerConnectButton(onClick = connect, modifier = Modifier.fillMaxWidth(), enabled = !state.busy)
            } else {
                val shortAddr = address.take(4) + "…" + address.takeLast(4)
                WalletFact("Connected wallet", state.domain?.let { "$it ($shortAddr)" } ?: shortAddr)
                QuietText("Zigs never sees this wallet's keys. Every request opens your wallet for approval.")
                WalletAction("Disconnect", primary = false, enabled = !state.busy, action = disconnect)
            }
        }
    }
}

@Composable
private fun ProPanel(state: SeekerState, walletIds: List<String>, activeWallet: String?, verify: () -> Unit) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SeekerLabel(2, "Zigs Pro")
            if (state.hasPro(activeWallet)) {
                SeekerBadge("Seeker verified · Pro included")
                SeekerEditionSerialStrip(activeWallet ?: state.address ?: "seeker-pro")
                QuietText("Pro is free for as long as you use Zigs. It covers up to ${state.proLimit} wallets per Seeker.")
            } else {
                Text("Pro is free for Seeker owners", style = MaterialTheme.typography.titleMedium)
                state.address?.let { SeekerEditionSerialStrip(it) }
                QuietText("Sign once with the wallet that holds your Seeker Genesis Token. This proves you own a " +
                    "Seeker and moves no funds. Zigs stores only a one-way code for your Seeker, never its address.")
            }
            val missing = walletIds.filterNot { it in state.proWallets }
            if (missing.isNotEmpty()) {
                WalletAction(if (state.verified) "Add ${missing.size} wallet(s) to Seeker Pro" else "Verify my Seeker",
                    enabled = !state.busy, action = verify)
            } else if (walletIds.isEmpty()) {
                QuietText("Create or open a Zigs wallet, then verify your Seeker here.")
            }
        }
    }
}

@Composable
private fun FundPanel(state: SeekerState, targets: List<FundTarget>, fund: (String, String) -> Unit) {
    val context = LocalContext.current
    val cachedPrices = remember(context) { MarketWatch(context).last() }
    var amount by rememberSaveable { mutableStateOf("0.1") }
    var custom by rememberSaveable { mutableStateOf("") }
    var showApproval by remember { mutableStateOf(false) }
    val matching = targets.filter { it.network == state.network }
    var chosen by rememberSaveable(state.network) { mutableStateOf(matching.firstOrNull()?.address) }
    val destination = chosen ?: custom

    if (showApproval && destination.isNotEmpty() && amount.isNotEmpty()) {
        SeekerApprovalSheet(
            title = "Fund Zigs from Seeker",
            amount = amount,
            asset = "SOL",
            recipient = destination,
            network = state.network.label,
            isSeedVault = state.availability == WalletAvailability.CERTIFIED,
            onApprove = {
                showApproval = false
                fund(destination, amount)
            },
            onCancel = { showApproval = false },
        )
    }

    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SeekerLabel(3, "Fund from Seeker")
            Text("Move SOL from your Seeker wallet into Zigs", style = MaterialTheme.typography.titleMedium)
            if (state.network == SeekerNetwork.Devnet) QuietText("Devnet uses free test SOL. No real money moves.")
            else QuietText("Mainnet moves real SOL. Check the amount and address in your wallet before you approve.")
            matching.forEach { target ->
                FilterChip(selected = chosen == target.address, onClick = { chosen = target.address },
                    label = { Text(target.label) }, modifier = Modifier.fillMaxWidth())
            }
            FilterChip(selected = chosen == null, onClick = { chosen = null }, label = { Text("Another address or .skr") },
                modifier = Modifier.fillMaxWidth())
            if (chosen == null) WalletField(custom, { custom = it.trim() }, "Solana address or name.skr", state.busy)
            WalletField(amount, { amount = it }, "Amount in SOL", state.busy, keyboard = KeyboardType.Decimal)
            formatCoinGeckoUsdPreview(cachedPrices, amount, "SOL")?.let { QuietText(it) }
            WalletAction("Review in wallet", enabled = !state.busy && destination.isNotEmpty() && amount.isNotEmpty()) {
                showApproval = true
            }
            when (val funding = state.funding) {
                is FundingStatus.Sent -> {
                    if (funding.confirmed) {
                        SeekerAttestationBadge(
                            if (state.availability == WalletAvailability.CERTIFIED) "seed_vault" else "mwa",
                        )
                    }
                    StatusText(if (funding.confirmed) "Confirmed on Solana ${funding.network.name.lowercase()}."
                        else "Submitted. Waiting for Solana to confirm…")
                    ExactText(funding.signature)
                    ExplorerLink("View on Solana Explorer",
                        "https://explorer.solana.com/tx/${funding.signature}${funding.network.explorer}")
                }
                is FundingStatus.Failed -> StatusText(funding.reason)
                null -> Unit
            }
        }
    }
}

@Composable
private fun ExplorerLink(text: String, url: String) {
    val context = LocalContext.current
    Text(text, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.heightIn(min = 48.dp).padding(vertical = 12.dp).clickable {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        })
}

@Composable
internal fun CoinGeckoAttribution() {
    val context = LocalContext.current
    val url = "https://www.coingecko.com/en/api?utm_source=zigs&utm_medium=referral"
    Image(painterResource(R.drawable.zigs_coingecko_attribution),
        contentDescription = "Price data by CoinGecko API",
        modifier = Modifier.widthIn(max = 220.dp).heightIn(min = 44.dp).clickable {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        })
}
