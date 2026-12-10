package app.zigs.android

import android.animation.ValueAnimator
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay

internal fun overviewPrivacyAvailable(page: WalletPage, asset: OverviewAsset): Boolean {
    if (asset == OverviewAsset.Zec) return true
    val mode = page.transferSolanaMode()
    val identity = page.privateSolana?.privateIdentity
    return page.requestWalletAddress != null && mode?.isPrivate == true && identity?.mode == mode &&
        isPrivateSolanaReceiveAddress(identity.address, mode.network)
}

private data class PrivacyStep(val label: String, val summary: String, val fields: List<String>)

private enum class BalancePrivacyExample(
    val title: String, val art: String, val intro: String, val boundary: String,
    val actorNames: List<String>, val details: List<String>, val steps: List<PrivacyStep>,
) {
    Ironwood("How Ironwood works", "ironwood-scene.webp",
        "Fully shielded Zcash hides the sender, recipient, amount and memo from the public.",
        "A payment to a transparent address exposes that address and the amount sent to it.",
        listOf("Zigs wallet", "Ironwood", "Public ledger"),
        listOf(
            "Wallet members and anyone with the private invite link can read the shared wallet’s payment history. The recipient can read the memo sent to them.",
            "Your device reads shielded notes and builds the proof. If memo reading is enabled, the light-wallet service can see which transactions the wallet requests. Memo text stays encrypted.",
        ),
        listOf(
            PrivacyStep("Wallet view", "The sending wallet can read the payment details before it creates the proof.",
                listOf("Sender", "Recipient", "Amount · 0.25 ZEC", "Memo")),
            PrivacyStep("Seal & prove", "Zcash checks the payment with a proof while the shielded details stay hidden.",
                listOf("Shielded sender", "Shielded recipient", "Shielded amount", "Shielded memo")),
            PrivacyStep("Public view", "Anyone can see the transaction and its fee. The shielded payment details stay hidden.",
                listOf("Public proof", "Public fee", "Shielded payment details")),
        ),
    ),
    Rings("Helius Privacy Rings", "helius-ring-scene.webp",
        "A private transfer hides the asset and amount on-chain. Wallet owner addresses stay public.",
        "Deposits and withdrawals show the asset and amount. The fee payer is public on Solana.",
        listOf("Zigs wallet", "Privacy Ring", "Recipient"),
        listOf(
            "Wallet devices can read their balance and history. Helius can see owner-key and note queries, along with connection details.",
            "Zigs builds payment proofs on your device. Solana can check the proof with the transfer details still encrypted.",
        ),
        listOf(
            PrivacyStep("Deposit", "The source account, asset and amount are public. The balance inside the ring is encrypted.",
                listOf("Public asset · SOL", "Public amount · 2 SOL")),
            PrivacyStep("Through the ring", "The proof lets Solana check the transfer. The asset and amount are encrypted, while both owner addresses stay public.",
                listOf("Encrypted asset", "Encrypted amount")),
            PrivacyStep("Private receipt", "The recipient can read their private balance. The asset and amount stay encrypted on-chain.",
                listOf("Encrypted asset", "Encrypted amount")),
        ),
    ),
}

@Composable
internal fun BalancePrivacyEntry(asset: OverviewAsset, open: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (asset == OverviewAsset.Zec) "Shielded by Ironwood" else "Confidential by Helius Privacy Rings",
            Modifier.weight(1f, fill = false), color = ink, style = MaterialTheme.typography.labelMedium)
        IconButton(onClick = open, modifier = Modifier.semantics {
            contentDescription = "What’s private about private ${asset.symbol}?"
        }) {
            Canvas(Modifier.size(16.dp)) {
                val line = 1.25.dp.toPx()
                drawCircle(ink, radius = (size.minDimension - line) / 2f, style = Stroke(line))
                drawCircle(ink, line * .62f, Offset(center.x, size.height * .33f))
                drawLine(ink, Offset(center.x, size.height * .47f), Offset(center.x, size.height * .69f), line,
                    cap = StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun BalancePrivacySheet(asset: OverviewAsset, dismiss: () -> Unit) {
    val example = if (asset == OverviewAsset.Zec) BalancePrivacyExample.Ironwood else BalancePrivacyExample.Rings
    var stage by rememberSaveable(asset) { mutableIntStateOf(0) }
    var playing by rememberSaveable(asset) { mutableStateOf(true) }
    val motion = walletMotionEnabled()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val running = playing && motion && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(stage, running) {
        if (running) {
            delay(if (stage == 0) 5000 else 5500)
            stage = (stage + 1) % example.steps.size
        }
    }
    val step = example.steps[stage]
    WalletModalSheet(example.title, "Close privacy explainer", busy = false, dismiss = dismiss,
        centerOnWide = true, centerMaxWidth = 528.dp) {
        Text(example.intro, style = MaterialTheme.typography.bodyMedium)
        PrivacyScene(example, stage, running, motion, playing, toggle = { playing = !playing })
        ComposerChoices("Example steps", example.steps.map { it.label }, stage, enabled = true) { stage = it }
        Text(step.summary, Modifier.semantics {
            if (!running) liveRegion = LiveRegionMode.Polite
        }, style = MaterialTheme.typography.bodyMedium)
        QuietText(example.boundary)
        SettingsDisclosure("What wallet members and services can see") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                example.details.forEach { QuietText(it) }
            }
        }
    }
}

@Composable
internal fun walletMotionEnabled(): Boolean {
    var enabled by remember { mutableStateOf(ValueAnimator.areAnimatorsEnabled()) }
    DisposableEffect(Unit) {
        val listener = ValueAnimator.DurationScaleChangeListener { scale ->
            enabled = scale > 0f && ValueAnimator.areAnimatorsEnabled()
        }
        ValueAnimator.registerDurationScaleChangeListener(listener)
        onDispose { ValueAnimator.unregisterDurationScaleChangeListener(listener) }
    }
    return enabled
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrivacyScene(example: BalancePrivacyExample, stage: Int, running: Boolean,
    motion: Boolean, playing: Boolean, toggle: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val ink = Color(0xfff2f3f0)
    val line = Color(0xff454a4b)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth().clip(shape).border(1.dp, line, shape),
            color = Color(0xff151719), contentColor = ink, shape = shape) {
            Column {
                PrivacySceneArt(example, stage, running, motion, playing, toggle)
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    example.actorNames.forEachIndexed { index, name ->
                        val label = if (example == BalancePrivacyExample.Rings && index != 1) "$name\nPublic address" else name
                        Text(label, Modifier.weight(1f), color = if (index == stage) ink else Color(0xffc3c9c7),
                            style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                    }
                }
                FlowRow(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    example.steps[stage].fields.forEach { field ->
                        Surface(color = Color(0xff24282a), contentColor = ink, shape = RoundedCornerShape(5.dp)) {
                            Text(field, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivacySceneArt(example: BalancePrivacyExample, stage: Int, running: Boolean,
    motion: Boolean, playing: Boolean, toggle: () -> Unit) {
    val position by animateFloatAsState(listOf(.17f, .49f, .83f)[stage], tween(if (running && stage != 0) 850 else 0),
        label = "Example packet position")
    BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1.38f)) {
        BrandImage(example.art, Modifier.matchParentSize(), ContentScale.Crop)
        val packetWidth = maxWidth * .19f
        val packet = Modifier.offset(x = (maxWidth * position) - packetWidth / 2, y = maxHeight * .42f)
            .size(packetWidth, packetWidth / 1.8f)
        if (stage == 1 || (stage == 2 && example == BalancePrivacyExample.Rings)) {
            BrandImage("payment-packet.webp", packet)
        } else {
            Surface(packet, color = Color(0xffe3e5e0), contentColor = Color(0xff26302f),
                shape = RoundedCornerShape(6.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    val icon = when {
                        stage == 2 -> R.drawable.zigs_approvals
                        example == BalancePrivacyExample.Ironwood -> R.drawable.zigs_zec
                        else -> R.drawable.zigs_sol
                    }
                    Glyph(icon, tint = if (stage == 2) Color(0xff26302f) else Color.Unspecified)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Example payment", Modifier.weight(1f), color = Color(0xfff2f3f0),
                style = MaterialTheme.typography.labelLarge)
            if (motion) TextButton(onClick = toggle) {
                Text(if (playing) "Pause" else "Play", color = Color(0xfff2f3f0))
            } else Text("Motion off", Modifier.padding(vertical = 14.dp), color = Color(0xffc3c9c7),
                style = MaterialTheme.typography.labelMedium)
        }
    }
}
