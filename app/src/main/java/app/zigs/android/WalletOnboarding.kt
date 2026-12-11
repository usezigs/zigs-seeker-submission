package app.zigs.android

import app.zigs.android.seeker.SeekerWelcomeCard
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.snapshotFlow
import app.zigs.android.seeker.LocalSeeker
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import app.zigs.android.seeker.PebbledLeatherGrain
import app.zigs.android.seeker.SeekerHaptics
import app.zigs.android.seeker.rememberTiltOffset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun Welcome(
    wide: Boolean, wallets: List<SavedWallet>, open: (String) -> Unit, create: () -> Unit,
    join: () -> Unit, restore: () -> Unit, help: () -> Unit, twoPhones: (() -> Unit)?,
) {
    SeekerWelcomeCard()
    if (wallets.isNotEmpty()) {
        SavedWallets(wallets, open, create, join, restore)
        twoPhones?.let { WalletAction("Set up with two phones", primary = false, action = it) }
        return
    }
    if (wide) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(3f)) { HostedWelcomeCard(create, join, restore, help) }
            Column(Modifier.weight(2f)) { HelpEntry(help) }
        }
    } else {
        HostedWelcomeCard(create, join, restore, help)
        HelpEntry(help)
    }
    twoPhones?.let { WalletAction("Set up with two phones", primary = false, action = it) }
}

private data class OnboardingSlide(
    val eyebrow: String,
    val title: String,
    val accent: String,
    val body: String,
)

private val onboardingSlides = listOf(
    OnboardingSlide(
        eyebrow = "PRIVATE BY DEFAULT · ZCASH + SOLANA",
        title = "Private by design.",
        accent = "Secured together.",
        body = "Hold shielded Zcash and private Solana together — designed like a private neobank with zero public balance trail.",
    ),
    OnboardingSlide(
        eyebrow = "THRESHOLD PROTECTION · NO SINGLE POINT OF FAILURE",
        title = "No single phone",
        accent = "can be drained.",
        body = "Approve payments across your own devices or team. No seed phrase lying around and no single device holds the full key.",
    ),
    OnboardingSlide(
        eyebrow = "PRIVATE EARN · 6 VERIFIED VAULTS",
        title = "Put private cash",
        accent = "to work.",
        body = "Earn privately on shielded ZEC, SOL, and USDC with quantized privacy buckets and transparent exit liquidity.",
    ),
)

@Composable
private fun HostedWelcomeCard(create: () -> Unit, join: () -> Unit, restore: () -> Unit, help: () -> Unit) {
    val pagerState = rememberPagerState(pageCount = { onboardingSlides.size })
    val view = LocalView.current
    val seekerState = LocalSeeker.current?.state?.collectAsState()?.value

    LaunchedEffect(pagerState) {
        var first = true
        snapshotFlow { pagerState.currentPage }.collect {
            if (first) first = false else ZigsHapticGrammar.tick(view)
        }
    }

    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = Color(0xFF0B0B10),
        contentColor = Color(0xFFF4F3F0),
        border = BorderStroke(
            1.dp,
            Brush.verticalGradient(listOf(Color(0x55ECE4FD), Color(0x3314F195), Color(0xFF23232E))),
        ),
    ) {
        Box(Modifier.fillMaxWidth()) {
            BrandImage(
                "portfolio-fluted-zebra.png",
                Modifier.matchParentSize().alpha(0.16f),
                ContentScale.Crop,
            )
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0x289945FF), Color(0x1414F195), Color(0xE609090D)),
                        ),
                    ),
            )
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (seekerState?.certified == true) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0x2414F195),
                        border = BorderStroke(1.dp, Color(0x6614F195)),
                    ) {
                        Text(
                            "SEEKER GENESIS · PRO UNLOCKED",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            letterSpacing = 1.2.sp,
                            color = Color(0xFF14F195),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                }

                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxWidth(),
                    pageSpacing = 16.dp,
                ) { index ->
                    val slide = onboardingSlides[index]
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = 152.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            slide.eyebrow,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            letterSpacing = 1.3.sp,
                            color = Color(0xFFCFE6E4),
                        )
                        Column(Modifier.semantics(mergeDescendants = true) { heading() }) {
                            Text(slide.title, style = MaterialTheme.typography.headlineMedium)
                            Text(slide.accent, style = MaterialTheme.typography.headlineMedium, color = Color(0xFFCEC8E4))
                        }
                        Text(
                            slide.body,
                            color = Color(0xFFC4C3CC),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(onboardingSlides.size) { i ->
                        val active = pagerState.currentPage == i
                        val width by animateDpAsState(if (active) 24.dp else 6.dp, label = "onboarding-dot")
                        Box(
                            Modifier
                                .width(width)
                                .height(6.dp)
                                .clip(CircleShape)
                                .background(if (active) Color(0xFF14F195) else Color(0x44F4F3F0)),
                        )
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            ZigsHapticGrammar.select(view)
                            create()
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFF4F3F0),
                            contentColor = Color(0xFF09090B),
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text("Create wallet", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = {
                            ZigsHapticGrammar.select(view)
                            join()
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                        shape = CircleShape,
                        border = BorderStroke(1.dp, Color(0x66ECE4FD)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = Color(0x33161622),
                            contentColor = Color(0xFFF4F3F0),
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text("Join a wallet")
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(
                        onClick = restore,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFCFE6E4)),
                    ) {
                        Text("Recover access")
                    }
                    TextButton(
                        onClick = help,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFB8B7C2)),
                    ) {
                        Text("How Zigs works")
                    }
                }
            }
        }
    }
}

@Composable
internal fun OnboardingStepRail(step: Int, total: Int = 4, label: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "0$step / 0$total · $label",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                letterSpacing = 1.4.sp,
                color = Color(0xFFCFE6E4),
            )
            Text(
                "ZCASH + PRIVATE SOLANA",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                letterSpacing = 1.sp,
                color = Color(0xFF9F9EB0),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in 1..total) {
                val active = i <= step
                Box(
                    Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(
                            if (active) {
                                Brush.horizontalGradient(listOf(Color(0xFF9945FF), Color(0xFF14F195)))
                            } else {
                                Brush.horizontalGradient(listOf(Color(0xFF22222C), Color(0xFF22222C)))
                            },
                        ),
                )
            }
        }
    }
}

@Composable
private fun OnboardingChoiceCard(
    title: String,
    subtitle: String,
    @DrawableRes icon: Int,
    accent: Color,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.25f
    val cardAccent = if (isDark) accent else scheme.primary
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = if (isDark) Color(0xFF0E0E14) else scheme.surface,
        border = BorderStroke(
            1.dp,
            if (isDark) Brush.verticalGradient(listOf(accent.copy(alpha = 0.45f), Color(0xFF242430)))
            else Brush.verticalGradient(listOf(scheme.outlineVariant, scheme.outlineVariant)),
        ),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(cardAccent.copy(alpha = if (isDark) 0.14f else 0.08f))
                    .border(1.dp, cardAccent.copy(alpha = if (isDark) 0.35f else 0.2f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(icon, tint = cardAccent)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = scheme.onSurface)
                QuietText(subtitle)
            }
            Glyph(R.drawable.zigs_chevronright, tint = cardAccent.copy(alpha = 0.8f))
        }
    }
}

@Composable
private fun QuorumNodeVisual(approvals: Int, devices: Int) {
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "THRESHOLD QUORUM",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    letterSpacing = 1.4.sp,
                    color = Color(0xFFECE4FD),
                )
                Text(
                    "$approvals of $devices required",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = Color(0xFF14F195),
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (i in 1..devices) {
                    val active = i <= approvals
                    Box(
                        Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (active) {
                                    Brush.horizontalGradient(listOf(Color(0x339945FF), Color(0x3314F195)))
                                } else {
                                    Brush.horizontalGradient(listOf(Color(0xFF16161F), Color(0xFF16161F)))
                                },
                            )
                            .border(
                                1.dp,
                                if (active) Color(0x8814F195) else Color(0xFF282836),
                                RoundedCornerShape(12.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (i == 1) "Seeker" else "Key $i",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) Color(0xFFF4F3F0) else Color(0xFF8C8B99),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HelpEntry(open: () -> Unit) {
    Surface(onClick = open, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("How Zigs works", style = MaterialTheme.typography.titleMedium)
                QuietText("Keys, payments, messaging and privacy.")
            }
            Glyph(R.drawable.zigs_chevronright)
        }
    }
}

@Composable
internal fun CreateFields(form: WalletForm, busy: Boolean, update: (WalletForm) -> Unit, fixedNetwork: Boolean = false,
    websiteOrigin: String? = null, next: () -> Unit,
) {
    OnboardingStepRail(step = 3, label = "IDENTITY & NETWORK")
    ScreenTitle("Name your devices", "Give your wallet a name and choose how the other signers will see you.")
    LiveVaultCardPreview(
        walletName = form.walletName.ifBlank { "My Private Vault" },
        summary = "${form.rules.network.label} · ${form.rules.summary}",
    )
    WalletField(form.walletName, { update(form.copy(walletName = it)) }, "Wallet name", busy)
    WalletField(form.signerName, { update(form.copy(signerName = it)) }, "Your name", busy)
    if (websiteOrigin != null) WalletFact("Network", "Public Solana Mainnet")
    else if (fixedNetwork) WalletFact("Network", form.rules.network.label)
    else ChooseNetwork(form.rules.network) { update(form.copy(rules = form.rules.copy(network = it))) }
    WalletAction("Review wallet", enabled = !busy && form.walletName.isNotBlank() && form.signerName.isNotBlank(), action = next)
}

@Composable
internal fun CreateReview(form: WalletForm, busy: Boolean, protection: DeviceProtection, business: BusinessSnapshot? = null,
    mainnetTor: Boolean = false, setupOffer: WalletSetupOffer? = null, websiteOrigin: String? = null,
    create: () -> Unit) {
    OnboardingStepRail(step = 4, label = "REVIEW & LAUNCH")
    ScreenTitle("Review your wallet")
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Wallet name", form.walletName)
            business?.let {
                WalletFact("Business workspace", it.label)
                WalletFact("Business wallet slots", "${it.walletCount} of ${it.walletLimit} in use")
                QuietText("Included with active Business Pro.")
            }
            setupOffer?.price?.let { WalletFact("Personal wallet", individualSetupPrice(it)) }
            if (form.addPro && setupOffer?.billingReady == true) {
                WalletFact("Optional Pro", "1 SOL one-time · up to 10 wallets · Free on Seeker")
            }
            WalletFact("Network", if (websiteOrigin == null) form.rules.network.label else "Public Solana Mainnet")
            WalletFact("Payment approvals", form.rules.summary)
            WalletFact("Device protection", if (protection == DeviceProtection.Unlocked) "Screen lock required"
                else "Extra unlock skipped")
            QuietText(form.rules.approvalExplanation)
            if (websiteOrigin != null) {
                Text("Separate wallet for", style = MaterialTheme.typography.labelLarge)
                ExactText(websiteOrigin)
                QuietText("Finish device setup before connecting. Its public balance and transfers are visible on Solana.")
            } else if (mainnetTor) {
                WalletFact("Connection", "Tor setup relay")
                QuietText("This setup verifies Zcash and private Solana signing shares. It uses no funds.")
            } else if (form.rules.network == WalletNetwork.Mainnet) {
                QuietText("Mainnet transactions use real funds and network fees.")
            }
        }
    }
    val paidSetup = setupOffer?.price == individualWalletPrice
    if (paidSetup && setupOffer?.billingReady != true) {
        StatusText("Private billing is unavailable for this setup price.")
    }
    val label = when {
        busy -> "Opening…"
        paidSetup -> "Review private payment"
        else -> "Start wallet setup"
    }
    WalletAction(label, enabled = !busy && (!paidSetup || setupOffer?.billingReady == true), action = create)
}

@Composable
internal fun JoinFields(form: WalletForm, busy: Boolean, update: (WalletForm) -> Unit, review: () -> Unit) {
    ScreenTitle("Join a wallet", "Paste the private invite to review the wallet and its approval rule.")
    WalletField(form.invite, { update(form.copy(invite = it)) }, "Invite link", busy,
        KeyboardType.Uri, secret = true)
    WalletField(form.signerName, { update(form.copy(signerName = it)) }, "Your name", busy)
    WalletAction(if (busy) "Opening…" else "Review invitation",
        enabled = !busy && form.invite.isNotBlank() && form.signerName.isNotBlank(), action = review)
}

@Composable
internal fun InviteReview(invite: InviteDetails?, busy: Boolean, protectionReady: Boolean, join: () -> Unit) {
    ScreenTitle("Review invitation")
    if (invite == null) {
        StatusText("Open the invitation again to check the wallet.")
        return
    }
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Wallet name", invite.walletName)
            WalletFact("Network", invite.rules.network.label)
            WalletFact("Payment approvals", invite.rules.summary)
            QuietText(invite.rules.approvalExplanation)
        }
    }
    val action = when {
        busy -> "Joining…"
        protectionReady -> "Join wallet"
        else -> "Set up this device"
    }
    WalletAction(action, enabled = !busy, action = join)
}

@Composable
internal fun ConnectionFields(form: WalletForm, update: (WalletForm) -> Unit, done: () -> Unit) {
    ScreenTitle("Connection", "Zigs uses its wallet relay and a separate chain service. Enter overrides when using your own servers.")
    WalletField(form.relayUrl, { update(form.copy(relayUrl = it)) }, "Wallet relay URL", false, KeyboardType.Uri)
    WalletField(form.chainUrl, { update(form.copy(chainUrl = it)) }, "Chain service URL", false, KeyboardType.Uri)
    WalletField(form.solanaUrl, { update(form.copy(solanaUrl = it)) }, "Solana service URL", false, KeyboardType.Uri)
    WalletField(form.password, { update(form.copy(password = it)) }, "Relay password, if required", false,
        KeyboardType.Password, secret = true)
    WalletAction("Done", action = done)
}

@Composable
internal fun SetupScreen(page: WalletPage, confirm: (String) -> Unit, mainnetTor: Boolean = false) {
    val solo = page.rules.devices == 1
    val detail = when {
        solo -> "Verify this device before your wallet can receive funds."
        mainnetTor -> "Compare the safety number and verify the Zcash signing shares on each device."
        else -> "Every device checks the same wallet before it can receive funds."
    }
    ScreenTitle(if (mainnetTor) "Verify Zcash setup" else "Set up your wallet", detail)
    if (page.businessWalletAssigned) StatusText("Business wallet slot confirmed.")
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WalletFact("Payment approvals", page.rules.summary)
            if (!solo) QuietText("${page.setup.joined} of ${page.rules.devices} devices joined")
            StatusText(page.setup.title)
            if (!solo && page.setup.number == null) page.invite?.let {
                CopyAction(it, "Copy wallet invite", sensitive = true)
            }
            page.setup.number?.let { number ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                app.zigs.android.seeker.SeekerSafetyNumberCard(number)
                if (page.setup.canConfirm) {
                    WalletAction(if (solo) "Verify wallet" else "The numbers match", enabled = !page.busy) { confirm(number) }
                }
            }
        }
    }
}

@Composable
internal fun WalletFact(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        QuietText(label)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
internal fun CopyAction(value: String, label: String, sensitive: Boolean, enabled: Boolean = true,
    modifier: Modifier = Modifier.fillMaxWidth(), contentPadding: PaddingValues? = null,
    primary: Boolean = false,
    allowed: () -> Boolean = { true }) {
    val context = LocalContext.current
    WalletAction(label, modifier, primary = primary, icon = R.drawable.zigs_copy, enabled = enabled,
        contentPadding = contentPadding) {
        if (!allowed()) return@WalletAction
        val clip = ClipData.newPlainText(label, value)
        if (sensitive) clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
    }
}

@Composable
internal fun TorWalletWelcome(
    wallets: List<SavedWallet>, open: (String) -> Unit, create: () -> Unit, join: () -> Unit, restore: () -> Unit,
    mode: TorWalletMode = TorWalletMode.Testnet,
) {
    val mainnet = mode == TorWalletMode.MainnetSetup
    ScreenTitle(if (mainnet) "Mainnet setups" else "Tor wallets",
        if (mainnet) "Zcash and private Solana over Tor" else WalletNetwork.Testnet.label)
    if (wallets.isEmpty()) {
        SettingsPanel(if (mainnet) "Your setup library" else "Your wallet library") {
            if (mainnet) QuietText("Each device verifies its signing shares and can save an encrypted recovery file.")
            else QuietText("Create a testnet wallet, join with an invite, or restore a saved signing device.")
            WalletAction(if (mainnet) "Start setup" else "Create wallet", action = create)
            WalletAction(if (mainnet) "Join a setup" else "Join a wallet", primary = false, action = join)
            WalletAction("Recover access", primary = false, action = restore)
        }
    } else SavedWallets(wallets, open, create, join, restore, title = null)
}

@Composable
private fun SavedWallets(
    wallets: List<SavedWallet>, open: (String) -> Unit, create: () -> Unit, join: () -> Unit, restore: () -> Unit,
    title: String? = "Your wallets",
) {
    title?.let { ScreenTitle(it) }
    SavedWalletTiles(wallets, open)
    WalletAction("Create another", action = create)
    WalletAction("Join with an invite", primary = false, action = join)
    WalletAction("Restore from a recovery file", primary = false, action = restore)
}

@Composable
internal fun WalletOwnership(select: (Boolean) -> Unit) {
    OnboardingStepRail(step = 1, label = "OWNERSHIP")
    ScreenTitle("Who is this wallet for?", "Your Seeker secures both shielded Zcash and Private Solana.")
    OnboardingChoiceCard(
        title = "Just me",
        subtitle = "Share control across your own devices.",
        icon = R.drawable.zigs_phone,
        accent = Color(0xFF14F195),
        onClick = { select(false) },
    )
    OnboardingChoiceCard(
        title = "Me and other people",
        subtitle = "Share control with people you trust.",
        icon = R.drawable.zigs_people,
        accent = Color(0xFFECE4FD),
        onClick = { select(true) },
    )
}

@Composable
internal fun ChooseRule(rules: WalletRules, shared: Boolean, change: (WalletRules) -> Unit,
    minimumApprovals: Int = 1, canContinue: Boolean = true, next: () -> Unit) {
    val single = rules.copy(devices = 1, approvals = 1)
    val both = rules.copy(devices = 2, approvals = 2)
    val reserve = rules.copy(devices = 3, approvals = 2)
    var custom by rememberSaveable(shared, minimumApprovals) {
        mutableStateOf(!shared && rules !in listOf(single, both, reserve))
    }
    var acknowledged by rememberSaveable(rules.devices, rules.approvals) { mutableStateOf(false) }
    OnboardingStepRail(step = 2, label = "APPROVAL RULE")
    ScreenTitle("Choose how payments are approved",
        if (shared) "Choose the number of people and the approvals needed."
        else "Choose how many of your devices approve each payment.")
    QuorumNodeVisual(approvals = rules.approvals, devices = rules.devices)
    if (shared) {
        SharedRules(rules, minimumApprovals, change)
    } else {
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            fun choose(value: WalletRules) {
                custom = false
                change(value)
            }
            if (minimumApprovals == 1) RuleOption("Just me on this device", !custom && rules == single) { choose(single) }
            RuleOption("Both devices must approve", !custom && rules == both) { choose(both) }
            RuleOption("Any two of three devices", !custom && rules == reserve) { choose(reserve) }
            RuleOption("Custom configuration", custom) { custom = true }
        }
        if (custom) CustomRules(rules, minimumApprovals, change)
    }
    QuietText(rules.approvalExplanation)
    if (rules.devices > 1) QuietText("All ${rules.devices} devices must join during setup.")
    if (rules.needsAllDeviceAcknowledgment) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(acknowledged, role = Role.Checkbox, onValueChange = { acknowledged = it }),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Checkbox(acknowledged, onCheckedChange = null)
            Text("I understand that losing one device stops payments until signing access is restored.",
                style = MaterialTheme.typography.bodyMedium)
        }
    }
    WalletAction("Continue", enabled = canContinue && (!rules.needsAllDeviceAcknowledgment || acknowledged), action = next)
}

@Composable
private fun SharedRules(rules: WalletRules, minimumApprovals: Int, change: (WalletRules) -> Unit) {
    RuleCounter("People", rules.devices, rules.devices > 2, rules.devices < 7,
        { change(rules.copy(devices = rules.devices - 1, approvals = minOf(rules.approvals, rules.devices - 1))) },
        { change(rules.copy(devices = rules.devices + 1)) })
    val options = (2..rules.devices).toList().let { if (minimumApprovals == 1) it + 1 else it }
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        options.forEach { approvals ->
            val label = when (approvals) {
                1 -> "Any one person"
                rules.devices -> "Everyone must approve"
                else -> "Any $approvals people can approve"
            }
            RuleOption(label, rules.approvals == approvals) { change(rules.copy(approvals = approvals)) }
        }
    }
}

@Composable
private fun CustomRules(rules: WalletRules, minimumApprovals: Int, change: (WalletRules) -> Unit) {
    WalletPanel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RuleCounter("Devices", rules.devices, rules.devices > minimumApprovals, rules.devices < 7,
                { change(rules.copy(devices = rules.devices - 1, approvals = minOf(rules.approvals, rules.devices - 1))) },
                { change(rules.copy(devices = rules.devices + 1)) })
            RuleCounter("Approvals needed", rules.approvals, rules.approvals > minimumApprovals, rules.approvals < rules.devices,
                { change(rules.copy(approvals = rules.approvals - 1)) },
                { change(rules.copy(approvals = rules.approvals + 1)) })
        }
    }
}

@Composable
private fun RuleOption(label: String, selected: Boolean, change: () -> Unit) {
    val view = LocalView.current
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.25f
    val shape = RoundedCornerShape(14.dp)
    val bg = when {
        isDark && selected -> Color(0xFF151520)
        isDark -> Color(0xFF0C0C11)
        selected -> scheme.surfaceContainer
        else -> scheme.surface
    }
    val borderColor = when {
        isDark && selected -> Color(0x8814F195)
        isDark -> Color(0xFF23232E)
        selected -> scheme.primary
        else -> scheme.outlineVariant
    }
    androidx.compose.foundation.layout.Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, borderColor, shape)
            .selectable(selected, role = Role.RadioButton, onClick = {
                SeekerHaptics.frameTick(view)
                change()
            })
            .padding(end = 14.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        androidx.compose.material3.RadioButton(selected, onClick = null, modifier = Modifier.padding(horizontal = 12.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = scheme.onSurface,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(vertical = 10.dp),
        )
    }
}

@Composable
private fun RuleCounter(
    label: String, count: Int, canLower: Boolean, canRaise: Boolean, lower: () -> Unit, raise: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        androidx.compose.material3.TextButton(onClick = lower, enabled = canLower,
            modifier = Modifier.semantics { contentDescription = "Decrease ${label.lowercase()}" }) { Text("Less") }
        Text(count.toString(), style = MaterialTheme.typography.titleMedium)
        androidx.compose.material3.TextButton(onClick = raise, enabled = canRaise,
            modifier = Modifier.semantics { contentDescription = "Increase ${label.lowercase()}" }) { Text("More") }
    }
}

// #25: Live miniature leather wallet card preview updating in real time as you type the wallet name.
@Composable
private fun LiveVaultCardPreview(walletName: String, summary: String) {
    val (tx, _) = rememberTiltOffset()
    val shape = RoundedCornerShape(18.dp)
    Surface(
        Modifier.fillMaxWidth().height(112.dp),
        shape = shape,
        color = Color(0xFF111118),
        border = BorderStroke(
            1.dp,
            Brush.horizontalGradient(listOf(Color(0x55ECE4FD), Color(0x5514F195), Color(0x339945FF))),
        ),
    ) {
        Box(Modifier.fillMaxWidth()) {
            PebbledLeatherGrain(Modifier.matchParentSize(), alpha = 0.14f)
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Color(0xCC0C0C12),
                                Color(0x229945FF).copy(alpha = (0.14f + tx * 0.06f).coerceIn(0.06f, 0.24f)),
                                Color(0xAA0C0C12),
                            ),
                        ),
                    ),
            )
            BrandImage(
                "rail-zebra.png",
                Modifier.size(72.dp).align(Alignment.CenterEnd).padding(end = 14.dp).alpha(0.22f),
                ContentScale.Fit,
                tint = Color.White,
            )
            Column(
                Modifier.align(Alignment.CenterStart).padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "LIVE VAULT PREVIEW",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    letterSpacing = 1.4.sp,
                    color = Color(0xFF14F195),
                )
                Text(walletName, style = MaterialTheme.typography.titleLarge, color = Color(0xFFF4F3F0))
                Text(summary, style = MaterialTheme.typography.labelMedium, color = Color(0xFFB5B4C2))
            }
        }
    }
}

// #26: Visual network pill selector (Mainnet vs Testnet) with color-coded badges.
@Composable
internal fun ChooseNetwork(network: WalletNetwork, change: (WalletNetwork) -> Unit) {
    val view = LocalView.current
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.25f
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Network", style = MaterialTheme.typography.titleMedium)
        QuietText("For a trial wallet, Testnet uses Zcash test funds and Solana Devnet. Select Devnet again before connecting an external Solana wallet.")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(
                Triple(WalletNetwork.Mainnet, "Mainnet", "Real funds" to Color(0xFF14F195)),
                Triple(WalletNetwork.Testnet, "Testnet", "Test funds" to Color(0xFFECE4FD)),
            ).forEach { (value, title, meta) ->
                val selected = network == value
                val (sub, dot) = meta
                Surface(
                    onClick = {
                        SeekerHaptics.frameTick(view)
                        change(value)
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    color = when {
                        isDark && selected -> Color(0xFF161622)
                        isDark -> Color(0xFF0C0C11)
                        selected -> scheme.surfaceContainer
                        else -> scheme.surface
                    },
                    border = BorderStroke(
                        1.dp,
                        when {
                            isDark && selected -> dot.copy(alpha = 0.75f)
                            isDark -> Color(0xFF23232E)
                            selected -> scheme.primary
                            else -> scheme.outlineVariant
                        },
                    ),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (selected) (if (isDark) dot else scheme.primary) else scheme.outline),
                            )
                            Text(title, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
                        }
                        QuietText(sub)
                    }
                }
            }
        }
    }
}
