package app.zigs.android.seeker

import android.app.Activity
import android.content.Context
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.zigs.android.ExactText
import app.zigs.android.QuietText
import app.zigs.android.ScreenTitle
import app.zigs.android.StatusText
import app.zigs.android.WalletAction
import app.zigs.android.WalletFact
import app.zigs.android.WalletField
import app.zigs.android.WalletPanel
import app.zigs.android.ZigsHapticGrammar

// #4 + #5: NFC URI payloads for Seeker-to-Seeker co-signer pairing and tap-to-pay.
internal sealed interface SeekerNfcPayload {
    val uri: String

    data class PairCoSigner(val inviteCode: String, val walletName: String) : SeekerNfcPayload {
        override val uri: String
            get() = "zigs://join?code=${inviteCode.trim()}&name=${walletName.trim().replace(" ", "%20")}"
    }

    data class PayRequest(val asset: String, val address: String, val amount: String) : SeekerNfcPayload {
        override val uri: String
            get() {
                val scheme = if (asset.equals("ZEC", ignoreCase = true)) "zcash" else "solana"
                return "$scheme:${address.trim()}?amount=${amount.trim()}"
            }
    }

    companion object {
        fun parse(raw: String): SeekerNfcPayload? {
            val text = raw.trim()
            return when {
                text.startsWith("zigs://join?", ignoreCase = true) -> {
                    val query = text.substringAfter("?")
                    val params = query.split("&").mapNotNull {
                        val i = it.indexOf('=')
                        if (i > 0) it.substring(0, i) to it.substring(i + 1) else null
                    }.toMap()
                    val code = params["code"]?.takeIf { it.isNotBlank() } ?: return null
                    val name = params["name"]?.replace("%20", " ").orEmpty().ifBlank { "Zigs Wallet" }
                    PairCoSigner(code, name)
                }
                text.startsWith("solana:", ignoreCase = true) || text.startsWith("zcash:", ignoreCase = true) -> {
                    val asset = if (text.startsWith("zcash:", ignoreCase = true)) "ZEC" else "SOL"
                    val body = text.substringAfter(":")
                    val address = body.substringBefore("?").trim()
                    val amount = body.substringAfter("amount=", "").substringBefore("&").trim()
                    if (address.length < 16) null else PayRequest(asset, address, amount.ifBlank { "0.1" })
                }
                else -> null
            }
        }
    }
}

private enum class NfcMode(val label: String) {
    Pair("Tap to pair (#4)"),
    Pay("Payment request"),
}

@Composable
internal fun SeekerNfcScreen(defaultAddress: String?, defaultWallet: String?) {
    val context = LocalContext.current
    val view = LocalView.current
    val activity = context as? Activity
    val adapter = remember(context) { NfcAdapter.getDefaultAdapter(context) }
    val nfcReady = adapter != null && adapter.isEnabled

    var mode by rememberSaveable { mutableStateOf(NfcMode.Pair) }
    var inviteCode by rememberSaveable { mutableStateOf("ZIGS-2OF3-SEEKER") }
    var walletName by rememberSaveable { mutableStateOf(defaultWallet?.ifBlank { null } ?: "Seeker Vault") }
    var payAsset by rememberSaveable { mutableStateOf("SOL") }
    var payAddress by rememberSaveable { mutableStateOf(defaultAddress ?: "") }
    var payAmount by rememberSaveable { mutableStateOf("0.1") }
    var listening by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var received by remember { mutableStateOf<SeekerNfcPayload?>(null) }

    val activePayload: SeekerNfcPayload? = when (mode) {
        NfcMode.Pair -> if (inviteCode.isNotBlank()) SeekerNfcPayload.PairCoSigner(inviteCode, walletName) else null
        NfcMode.Pay -> if (payAddress.trim().length >= 16) SeekerNfcPayload.PayRequest(payAsset, payAddress, payAmount) else null
    }

    // Active NFC Reader Mode: reads NDEF URI from a tapped Seeker/tag or writes active payload to a writable NDEF tag.
    DisposableEffect(activity, adapter, listening, activePayload) {
        if (activity != null && adapter != null && adapter.isEnabled && listening) {
            val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
                NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V
            adapter.enableReaderMode(activity, { tag: Tag ->
                val ndef = Ndef.get(tag)
                if (ndef != null) {
                    runCatching {
                        ndef.connect()
                        val existing = ndef.ndefMessage?.records?.firstNotNullOfOrNull { it.toUri()?.toString() }
                        val parsed = existing?.let { SeekerNfcPayload.parse(it) }
                        if (parsed != null) {
                            activity.runOnUiThread {
                                received = parsed
                                status = "Received over NFC."
                                listening = false
                                SeekerHaptics.verified(view)
                            }
                        } else if (ndef.isWritable && activePayload != null) {
                            ndef.writeNdefMessage(NdefMessage(arrayOf(NdefRecord.createUri(activePayload.uri))))
                            activity.runOnUiThread {
                                status = "Wrote ${mode.label} payload to NFC tag."
                                listening = false
                                SeekerHaptics.verified(view)
                            }
                        } else {
                            activity.runOnUiThread { status = "NFC tag detected, but no Zigs payload was found." }
                        }
                        ndef.close()
                    }.onFailure {
                        activity.runOnUiThread { status = "Could not read NFC tag. Hold the NFC tag steady." }
                    }
                }
            }, flags, null)
        }
        onDispose {
            if (activity != null && adapter != null) {
                runCatching { adapter.disableReaderMode(activity) }
            }
        }
    }

    ScreenTitle("Seeker NFC Tap",
        "Share a pairing invite or payment request using a writable NFC tag or QR code.")

    NfcRadarCard(active = listening || nfcReady)

    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SeekerLabel(1, "NFC status")
            val bg = if (nfcReady) SeekerColors.mint else Color(0xFF3A2B18)
            val fg = if (nfcReady) SeekerColors.ink else Color(0xFFFFD599)
            Text(
                text = when {
                    adapter == null -> "No NFC hardware on this device (QR fallback ready)"
                    !adapter.isEnabled -> "NFC is turned off · enable NFC in Android Settings"
                    listening -> "NFC active · hold an NFC tag to the back of this phone"
                    else -> "NFC hardware ready"
                },
                color = fg,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.background(bg, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NfcMode.entries.forEach { item ->
                    FilterChip(
                        selected = mode == item,
                        onClick = {
                            ZigsHapticGrammar.select(view)
                            mode = item
                            status = null
                        },
                        label = { Text(item.label) },
                    )
                }
            }
            status?.let { StatusText(it) }
        }
    }

    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SeekerLabel(2, if (mode == NfcMode.Pair) "Tap to pair co-signer" else "Share payment request")
            if (mode == NfcMode.Pair) {
                WalletField(walletName, { walletName = it }, "Wallet name", false)
                WalletField(inviteCode, { inviteCode = it }, "Co-signer pairing code", false)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("SOL", "ZEC").forEach { asset ->
                        FilterChip(selected = payAsset == asset, onClick = { payAsset = asset }, label = { Text(asset) })
                    }
                }
                WalletField(payAddress, { payAddress = it.trim() }, "Receiving $payAsset address", false)
                WalletField(payAmount, { payAmount = it }, "Amount in $payAsset", false, keyboard = KeyboardType.Decimal)
            }

            if (nfcReady) {
                WalletAction(if (listening) "Stop NFC listening" else "Start NFC tap") {
                    ZigsHapticGrammar.tick(view)
                    listening = !listening
                    status = if (listening) "Hold a compatible NFC tag steady to read or write the request." else null
                }
            }

            activePayload?.let { payload ->
                QuietText("Instant QR fallback (same URI carried over NFC):")
                AnimatedAirgapQr(payload.uri, "NFC fallback QR")
                ExactText(payload.uri)
            }

            received?.let { item ->
                Text("Received via NFC", style = MaterialTheme.typography.titleSmall, color = SeekerColors.mint)
                when (item) {
                    is SeekerNfcPayload.PairCoSigner -> {
                        WalletFact("Wallet", item.walletName)
                        WalletFact("Pairing code", item.inviteCode)
                    }
                    is SeekerNfcPayload.PayRequest -> {
                        WalletFact("Asset", "${item.amount} ${item.asset}")
                        WalletFact("Recipient", item.address.take(8) + "…" + item.address.takeLast(8))
                    }
                }
            }
        }
    }
}

@Composable
private fun NfcRadarCard(active: Boolean) {
    val transition = rememberInfiniteTransition(label = "nfc-radar")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(if (active) 1800 else 2800, easing = LinearEasing), RepeatMode.Restart),
        label = "nfc-pulse",
    )
    WalletPanel(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(148.dp)
                .background(
                    Brush.radialGradient(
                        listOf(Color(0x289945FF), Color(0x1414F195), Color.Transparent),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(136.dp)) {
                val maxR = size.minDimension / 2f
                listOf(0f, 0.33f, 0.66f).forEach { offset ->
                    val p = (pulse + offset) % 1f
                    val radius = maxR * (0.28f + 0.70f * p)
                    val alpha = (1f - p) * if (active) 0.65f else 0.38f
                    drawCircle(
                        brush = Brush.sweepGradient(listOf(Color(0xFF9945FF), Color(0xFF14F195), Color(0xFF9945FF))),
                        radius = radius,
                        alpha = alpha,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF0E0E16))
                    .border(
                        1.5.dp,
                        Brush.horizontalGradient(listOf(Color(0xFF9945FF), Color(0xFF14F195))),
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "NFC",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.4.sp,
                    color = Color(0xFFF4F3F0),
                )
            }
        }
    }
}
