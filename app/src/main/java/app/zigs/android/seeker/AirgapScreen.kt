package app.zigs.android.seeker

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.view.KeyEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.zigs.android.ExactText
import app.zigs.android.QuietText
import app.zigs.android.ScreenTitle
import app.zigs.android.StatusText
import app.zigs.android.WalletAction
import app.zigs.android.WalletFact
import app.zigs.android.WalletField
import app.zigs.android.WalletPanel
import com.solanamobile.seedvault.SeedVault
import com.solanamobile.seedvault.SigningRequest
import com.solanamobile.seedvault.Wallet
import com.solanamobile.seedvault.WalletContractV1
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class AirgapTab(val label: String) {
    OfflineSigner("Offline signer"),
    OnlineDevice("Create & verify QR"),
}

@Composable
internal fun AirgapScreen(activeWalletName: String?) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(AirgapTab.OfflineSigner) }
    var deviceState by remember { mutableStateOf(readAirgapDeviceState(context)) }
    val seedVaultAvailable = remember(context) { SeedVault.isAvailable(context, true) }
    var sharedDemoReq by remember { mutableStateOf<AirgapRequest?>(null) }
    var sharedDemoSig by remember { mutableStateOf<AirgapResponse?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            deviceState = readAirgapDeviceState(context)
            delay(2000)
        }
    }

    ScreenTitle("Offline Seeker Signer",
        "Use a Seeker in Airplane Mode as an air-gapped co-signer over camera QR codes.")

    // 001 / AIR-GAP STATUS (#77 + #78: Vault Sealed emerald ribbon + hardware VOL cadence HUD)
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                SeekerLabel(1, "Air-gap status")
                SeekerStatusChip(
                    label = if (deviceState.airgapped) "VAULT SEALED" else "ONLINE",
                    tone = if (deviceState.airgapped) SeekerChipTone.Mint else SeekerChipTone.Amber,
                )
            }
            val badgeBg = if (deviceState.airgapped) Color(0xFF0E2920) else Color(0xFF2B1F12)
            val badgeFg = if (deviceState.airgapped) Color(0xFF14F195) else Color(0xFFFFD599)
            val badgeText = if (deviceState.airgapped) "Air-gapped · Airplane mode active · Zero radio"
                else "Network active · enable Airplane Mode to seal vault"
            Text(badgeText, color = badgeFg, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.fillMaxWidth().background(badgeBg, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 8.dp))
            WalletFact("Hardware signer", if (seedVaultAvailable) "Seed Vault (m/44'/501'/49178'/0')" else "Emulator test key (no Seed Vault)")
            SeekerStatusChip(label = "HARDWARE CONFIRM · VOL ▲ → VOL ▼", tone = SeekerChipTone.Lavender)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AirgapTab.entries.forEach { item ->
                    FilterChip(selected = tab == item, onClick = { tab = item }, label = { Text(item.label) })
                }
            }
        }
    }

    when (tab) {
        AirgapTab.OfflineSigner -> OfflineSignerPanel(
            seedVaultAvailable = seedVaultAvailable,
            onFrameTick = { SeekerHaptics.frameTick(view) },
            onQrComplete = { SeekerHaptics.qrComplete(view) },
            onSignedHaptic = { SeekerHaptics.finalized(view, scope) },
            onDemoVerify = { req, res ->
                sharedDemoReq = req
                sharedDemoSig = res
                tab = AirgapTab.OnlineDevice
            },
        )
        AirgapTab.OnlineDevice -> OnlineDevicePanel(
            defaultWallet = activeWalletName ?: "Zigs wallet",
            initialRequest = sharedDemoReq,
            initialSig = sharedDemoSig,
            onFrameTick = { SeekerHaptics.frameTick(view) },
            onQrComplete = { SeekerHaptics.qrComplete(view) },
            onVerifiedHaptic = { SeekerHaptics.verified(view) },
        )
    }
}

@Composable
private fun OfflineSignerPanel(
    seedVaultAvailable: Boolean,
    onFrameTick: () -> Unit,
    onQrComplete: () -> Unit,
    onSignedHaptic: () -> Unit,
    onDemoVerify: (AirgapRequest, AirgapResponse) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hwBus = LocalHardwareConfirm.current
    val cachedPrices = remember(context) { MarketWatch(context).last() }
    val assembler = remember { AirgapFrames.Assembler() }
    var scanning by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableStateOf<String?>(null) }
    var pasteText by rememberSaveable { mutableStateOf("") }
    var request by remember { mutableStateOf<AirgapRequest?>(null) }
    var response by remember { mutableStateOf<AirgapResponse?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showApprovalSheet by remember { mutableStateOf(false) }
    var volumeConfirm by rememberSaveable { mutableStateOf(false) }
    var volUpSeen by remember { mutableStateOf(false) }
    val testKey = remember { AirgapCrypto.generateKeypair() }
    var pendingSeedVaultReq by remember { mutableStateOf<AirgapRequest?>(null) }

    fun finishSeedVaultSign(req: AirgapRequest, sigBytes: ByteArray, pubBytes: ByteArray) {
        response = AirgapResponse(
            id = req.id,
            digestHex = req.digestHex,
            signerPubkeyHex = pubBytes.toHex(),
            signatureBase64 = Base64.getEncoder().encodeToString(sigBytes),
            hardware = "seed_vault",
        )
        busy = false
        onSignedHaptic()
    }

    val signLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val req = pendingSeedVaultReq
        pendingSeedVaultReq = null
        if (req == null) {
            busy = false
            return@rememberLauncherForActivityResult
        }
        val signed = runCatching { Wallet.onSignMessagesResult(res.resultCode, res.data) }.getOrNull()?.firstOrNull()
        val sig = signed?.signatures?.firstOrNull()
        if (res.resultCode != Activity.RESULT_OK || sig == null || sig.size != 64) {
            error = "Approval cancelled in Seed Vault. Nothing was signed."
            busy = false
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val pub = withContext(Dispatchers.IO) {
                runCatching {
                    val token = SeekerRecoveryKey.authorizedToken(context)
                    if (token != null) {
                        val accs = Wallet.getAccounts(context, token, WalletContractV1.ACCOUNTS_ALL_COLUMNS)
                        accs?.use { c ->
                            val idx = c.getColumnIndex(WalletContractV1.ACCOUNTS_PUBLIC_KEY_RAW)
                            if (idx >= 0 && c.moveToFirst()) c.getBlob(idx) else null
                        }
                    } else null
                }.getOrNull()
            } ?: ByteArray(32)
            finishSeedVaultSign(req, sig, pub)
        }
    }

    val authLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val req = pendingSeedVaultReq
        if (req == null || res.resultCode != Activity.RESULT_OK) {
            pendingSeedVaultReq = null
            busy = false
            error = "Seed Vault authorization declined."
            return@rememberLauncherForActivityResult
        }
        val token = runCatching { Wallet.onAuthorizeSeedResult(res.resultCode, res.data) }.getOrNull()
        if (token == null) {
            pendingSeedVaultReq = null
            busy = false
            error = "Could not authorize Seed Vault."
            return@rememberLauncherForActivityResult
        }
        runCatching {
            signLauncher.launch(Wallet.signMessage(context, token, AirgapSeedVaultPath.uri, req.signingPayload()))
        }.onFailure {
            pendingSeedVaultReq = null
            busy = false
            error = "Seed Vault could not start signing."
        }
    }

    fun launchWithAuthorizedSeed(req: AirgapRequest) {
        scope.launch {
            val existing = withContext(Dispatchers.IO) { SeekerRecoveryKey.authorizedToken(context) }
            runCatching {
                if (existing != null) {
                    signLauncher.launch(Wallet.signMessage(context, existing, AirgapSeedVaultPath.uri, req.signingPayload()))
                } else {
                    authLauncher.launch(Wallet.authorizeSeed(context, WalletContractV1.PURPOSE_SIGN_SOLANA_TRANSACTION))
                }
            }.onFailure {
                pendingSeedVaultReq = null
                busy = false
                error = "Could not open Seed Vault."
            }
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val req = pendingSeedVaultReq
        if (!granted || req == null) {
            pendingSeedVaultReq = null
            busy = false
            error = "Seed Vault permission is required to sign with hardware."
            return@rememberLauncherForActivityResult
        }
        launchWithAuthorizedSeed(req)
    }

    fun startSeedVaultSign(req: AirgapRequest) {
        error = null
        busy = true
        pendingSeedVaultReq = req
        val granted = ContextCompat.checkSelfPermission(context, WalletContractV1.PERMISSION_ACCESS_SEED_VAULT) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            permLauncher.launch(WalletContractV1.PERMISSION_ACCESS_SEED_VAULT)
            return
        }
        launchWithAuthorizedSeed(req)
    }

    fun performApprove(req: AirgapRequest) {
        showApprovalSheet = false
        volUpSeen = false
        if (seedVaultAvailable) startSeedVaultSign(req)
        else {
            response = AirgapCrypto.signLocal(testKey.first, req)
            onSignedHaptic()
        }
    }

    // #8: Physical volume-button confirm cadence (Vol Up -> Vol Down) eliminates accidental screen taps.
    DisposableEffect(hwBus, volumeConfirm, request, response) {
        val armed = volumeConfirm && request != null && response == null
        hwBus?.armed = armed
        onDispose { hwBus?.armed = false }
    }
    LaunchedEffect(hwBus, volumeConfirm, request, response) {
        val bus = hwBus ?: return@LaunchedEffect
        val req = request ?: return@LaunchedEffect
        if (!volumeConfirm || response != null) return@LaunchedEffect
        volUpSeen = false
        bus.events.collect { code ->
            when {
                code == KeyEvent.KEYCODE_VOLUME_UP -> {
                    volUpSeen = true
                    onFrameTick()
                }
                code == KeyEvent.KEYCODE_VOLUME_DOWN && volUpSeen -> {
                    performApprove(req)
                }
                else -> volUpSeen = false
            }
        }
    }

    fun loadPayload(raw: String) {
        error = null
        response = null
        val assembled = assembler.accept(raw)
        if (assembled == null) {
            if (assembler.expected > 0) {
                onFrameTick()
                scanProgress = "Scanned ${assembler.received} / ${assembler.expected} frames…"
            }
            return
        }
        onQrComplete()
        scanProgress = null
        scanning = false
        runCatching { AirgapRequest.decode(assembled) }
            .onSuccess { request = it }
            .onFailure { error = it.message ?: "Invalid air-gap request." }
    }

    if (showApprovalSheet && request != null) {
        val req = request!!
        SeekerApprovalSheet(
            title = "Air-gapped co-sign",
            amount = req.amount,
            asset = req.asset,
            recipient = req.recipient,
            network = req.network,
            digestHex = req.digestHex,
            isSeedVault = seedVaultAvailable,
            onApprove = { performApprove(req) },
            onCancel = { showApprovalSheet = false },
        )
    }

    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SeekerLabel(2, "Sign offline (QR)")
            error?.let { StatusText(it) }
            if (scanning) {
                AirgapQrScanner(
                    progressText = scanProgress,
                    onScanned = ::loadPayload,
                    onClose = { scanning = false; assembler.reset(); scanProgress = null },
                )
            } else {
                WalletAction("Scan request QR", enabled = !busy) {
                    assembler.reset()
                    scanProgress = null
                    scanning = true
                }
                // #20: Offline-ready judge demo mode for 15-second single-device walkthrough.
                WalletAction("Try air-gapped demo (0.25 SOL)", primary = false, enabled = !busy) {
                    error = null
                    response = null
                    request = AirgapRequest.create(
                        network = "Solana Devnet",
                        wallet = "Seeker Cold Vault (Demo)",
                        recipient = "BFFg2kL4mN6pQ8rS9tU1vW2xY3zA4bC5dE6fG7hTvQ6",
                        amount = "0.25",
                        asset = "SOL",
                        memo = "Judge demo · offline QR test",
                    )
                    onQrComplete()
                }
                WalletField(pasteText, { pasteText = it }, "Or paste request payload", busy)
                if (pasteText.isNotBlank()) {
                    WalletAction("Load request", primary = false, enabled = !busy) {
                        loadPayload(pasteText)
                    }
                }
            }

            request?.let { req ->
                val usdPreview = formatCoinGeckoUsdPreview(cachedPrices, req.amount, req.asset)
                WalletFact("Wallet", req.wallet)
                WalletFact("Network", req.network)
                WalletFact("Amount", if (usdPreview != null) "${req.amount} ${req.asset} ($usdPreview)" else "${req.amount} ${req.asset}")
                WalletFact("Recipient", req.recipient.take(8) + "…" + req.recipient.takeLast(6))
                if (req.memo.isNotEmpty()) WalletFact("Memo", req.memo)
                WalletFact("SHA-256 digest", req.digestHex.take(16) + "…")
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Volume-button confirm", style = MaterialTheme.typography.labelLarge)
                        QuietText(if (volumeConfirm) {
                            if (volUpSeen) "Step 2/2: Press Volume Down to sign" else "Step 1/2: Press Volume Up, then Volume Down"
                        } else "Require physical Vol Up → Vol Down cadence")
                    }
                    Switch(checked = volumeConfirm, onCheckedChange = { volumeConfirm = it; volUpSeen = false })
                }
                QuietText("Verify every detail above matches your online device before approving.")
                WalletAction(
                    text = if (seedVaultAvailable) "Review & approve on Seed Vault" else "Review & sign (emulator test key)",
                    enabled = !busy,
                ) { showApprovalSheet = true }
            }

            response?.let { res ->
                SeekerAttestationBadge(res.hardware)
                Text("Signed · scan this QR on your online device", style = MaterialTheme.typography.titleSmall)
                AnimatedAirgapQr(res.encode(), "Signed air-gap response QR")
                WalletAction("Copy signed payload", primary = false) {
                    copyToClipboard(context, "Zigs signed response", res.encode())
                }
                request?.let { req ->
                    WalletAction("Verify signature locally (demo)", primary = false) {
                        onDemoVerify(req, res)
                    }
                }
            }
        }
    }
}

@Composable
private fun OnlineDevicePanel(
    defaultWallet: String,
    initialRequest: AirgapRequest?,
    initialSig: AirgapResponse?,
    onFrameTick: () -> Unit,
    onQrComplete: () -> Unit,
    onVerifiedHaptic: () -> Unit,
) {
    val context = LocalContext.current
    val assembler = remember { AirgapFrames.Assembler() }
    var recipient by rememberSaveable { mutableStateOf(initialRequest?.recipient ?: "") }
    var amount by rememberSaveable { mutableStateOf(initialRequest?.amount ?: "0.1") }
    var asset by rememberSaveable { mutableStateOf(initialRequest?.asset ?: "SOL") }
    var network by rememberSaveable { mutableStateOf(initialRequest?.network ?: "Solana Devnet") }
    var memo by rememberSaveable { mutableStateOf(initialRequest?.memo ?: "") }
    var request by remember(initialRequest) { mutableStateOf(initialRequest) }
    var scanningSig by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableStateOf<String?>(null) }
    var sigPaste by rememberSaveable { mutableStateOf("") }
    var verified by remember(initialRequest, initialSig) {
        mutableStateOf(
            if (initialRequest != null && initialSig != null && AirgapCrypto.verify(initialRequest, initialSig)) initialSig
            else null
        )
    }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(verified) { if (verified != null) onVerifiedHaptic() }

    fun verifyResponse(raw: String) {
        val current = request ?: run { error = "Create a signing request first."; return }
        error = null
        val assembled = assembler.accept(raw)
        if (assembled == null) {
            if (assembler.expected > 0) {
                onFrameTick()
                scanProgress = "Scanned ${assembler.received} / ${assembler.expected} frames…"
            }
            return
        }
        onQrComplete()
        scanProgress = null
        scanningSig = false
        runCatching { AirgapResponse.decode(assembled) }
            .onSuccess { res ->
                if (AirgapCrypto.verify(current, res)) {
                    verified = res
                    onVerifiedHaptic()
                } else {
                    verified = null
                    error = "Signature did not verify against this request's digest."
                }
            }
            .onFailure { error = it.message ?: "Invalid signed response." }
    }

    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SeekerLabel(2, "Create QR request")
            error?.let { StatusText(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("SOL", "ZEC", "USDC").forEach { item ->
                    FilterChip(selected = asset == item, onClick = { asset = item }, label = { Text(item) })
                }
            }
            WalletField(recipient, { recipient = it.trim() }, "Recipient address", false)
            WalletField(amount, { amount = it }, "Amount in $asset", false, keyboard = KeyboardType.Decimal)
            WalletField(memo, { memo = it }, "Memo (optional)", false)
            WalletAction("Generate signing QR", enabled = recipient.isNotBlank() && amount.isNotBlank()) {
                error = null
                verified = null
                runCatching { AirgapRequest.create(network, defaultWallet, recipient, amount, asset, memo) }
                    .onSuccess { request = it }
                    .onFailure { error = it.message }
            }
            request?.let { req ->
                AnimatedAirgapQr(req.encode(), "Unsigned air-gap request QR")
                WalletFact("Request digest", req.digestHex.take(16) + "…")
                WalletAction("Copy request payload", primary = false) {
                    copyToClipboard(context, "Zigs air-gap request", req.encode())
                }
            }
        }
    }

    if (request != null) {
        WalletPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SeekerLabel(3, "Verify signed QR")
                if (scanningSig) {
                    AirgapQrScanner(
                        progressText = scanProgress,
                        onScanned = ::verifyResponse,
                        onClose = { scanningSig = false; assembler.reset(); scanProgress = null },
                    )
                } else {
                    WalletAction("Scan signed QR") {
                        assembler.reset()
                        scanProgress = null
                        scanningSig = true
                    }
                    WalletField(sigPaste, { sigPaste = it }, "Or paste signed payload", false)
                    if (sigPaste.isNotBlank()) {
                        WalletAction("Verify signature", primary = false) { verifyResponse(sigPaste) }
                    }
                }
                verified?.let { res ->
                    Text("Signature verified · ready to broadcast", color = SeekerColors.ink,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.background(SeekerColors.mint, RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp))
                    WalletFact("Hardware", if (res.hardware == "seed_vault") "Seeker Seed Vault" else "Emulator test key")
                    WalletFact("Signer key", res.signerPubkeyHex.take(12) + "…" + res.signerPubkeyHex.takeLast(8))
                    ExactText(res.signatureBase64.take(36) + "…")
                }
            }
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
