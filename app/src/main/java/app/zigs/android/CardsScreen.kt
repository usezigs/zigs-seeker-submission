package app.zigs.android

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun CardsScreen(
    page: WalletPage, wallet: WalletViewModel, protect: () -> Unit,
    fundPublic: (CardsFunding) -> Unit, swap: () -> Unit,
) {
    val cards = page.cards
    val closed = cards.availability != CardsAvailability.Enabled
    ScreenTitle("Cards", if (closed) "Consumer cards" else "Zigs U.S. Prepaid · Solana Mainnet USDC")
    if (!closed) {
        val statusLabel = when {
            cards.account?.issuerConnected == true -> "ACTIVE · SOLANA USDC"
            cards.account?.payer != null -> "LINKED · READY TO ACTIVATE"
            cards.account != null -> "WALLET CONNECTED"
            else -> "PRIVATE U.S. PREPAID"
        }
        ZigsVirtualCardHero(statusLabel = statusLabel)
    }
    if (closed) {
        CardsAvailabilityPanel(cards.availability, page.busy, wallet::openCards)
    } else if (page.protection != DeviceProtection.Unlocked) {
        SettingsPanel("Protect your card wallet") {
            QuietText("Use your screen lock or biometrics to protect the key that controls your card account.")
            WalletAction("Protect this device", enabled = !page.busy, action = protect)
        }
    } else {
        val account = cards.account
        when {
            account == null -> CardsSignIn(page.busy, wallet::signInCards, wallet::restoreCardsBackup)
            !cards.backupVerified -> CardsBackupForm(page.busy, wallet::saveCardsBackup)
            account.payer == null -> SettingsPanel("Link a Solana card account") {
                QuietText("Link your dedicated Solana USDC card account before requesting a card.")
                WalletAction("Link Solana card account", enabled = !page.busy, action = wallet::linkCardsAccount)
            }
            else -> {
                if (!account.issuerConnected) SettingsPanel("Activate card account") {
                    QuietText("Activate your linked Solana card account to request quotes and issue cards.")
                    WalletAction("Activate card account", enabled = !page.busy, action = wallet::connectCardsIssuer)
                }
                if (account.issuerConnected || account.order != null || cards.pending != null) {
                    CardsOrderScreen(page, CardsActions(wallet::quoteCard, wallet::reviewCardOrder,
                        wallet::approveCardPayment, wallet::closeCardReview, wallet::checkCardOrder, wallet::cancelCardOrder,
                        wallet::startAnotherCard, wallet::refreshCardsInventory, wallet::loadOlderCards,
                        wallet::checkCardBalance, fundPublic, swap))
                }
            }
        }
    }
    cards.error?.let { ErrorMessage(it) }
}

@Composable
internal fun CardsAvailabilityPanel(availability: CardsAvailability, busy: Boolean, retry: () -> Unit) {
    when (availability) {
        CardsAvailability.Disabled -> SettingsPanel("Cards are not available yet") {
            QuietText("Card accounts, funding, and prepaid cards are in development for this wallet.")
        }
        CardsAvailability.Unavailable -> SettingsPanel("Cards availability could not be checked") {
            WalletAction("Try again", primary = false, enabled = !busy, action = retry)
        }
        CardsAvailability.Reading -> {
            ZigsSkeletonCard(lines = 3)
            StatusText("Checking Cards availability…")
        }
        CardsAvailability.Enabled -> Unit
    }
}

@Composable
private fun CardsSignIn(busy: Boolean, signIn: () -> Unit, restore: (Uri, String) -> Unit) {
    SettingsPanel("Sign in to Cards") {
        QuietText("Sign in with this device or restore a backed-up card wallet.")
        WalletAction("Sign in to Cards", enabled = !busy, action = signIn)
        SettingsDisclosure("Restore card wallet") {
            var file by remember { mutableStateOf<Uri?>(null) }
            var passphrase by remember { mutableStateOf("") }
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selected ->
                if (selected != null) file = selected
            }
            WalletAction(if (file == null) "Choose encrypted backup" else "Change backup file",
                primary = false, enabled = !busy) { picker.launch(arrayOf("application/json", "application/octet-stream")) }
            WalletField(passphrase, { passphrase = it }, "Backup passphrase", busy, KeyboardType.Password, secret = true)
            WalletAction("Restore and sign in", enabled = !busy && file != null && passphrase.isNotEmpty()) {
                restore(checkNotNull(file), passphrase)
                passphrase = ""
            }
        }
    }
}

@Composable
private fun CardsBackupForm(busy: Boolean, save: (Uri, String, String) -> Unit) {
    var passphrase by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            save(uri, passphrase, confirmation)
            passphrase = ""
            confirmation = ""
        }
    }
    SettingsPanel("Back up your card wallet") {
        QuietText("Save an encrypted backup so you can recover your card wallet if this device is lost.")
        WalletField(passphrase, { passphrase = it }, "Backup passphrase", busy, KeyboardType.Password, secret = true)
        WalletField(confirmation, { confirmation = it }, "Repeat passphrase", busy, KeyboardType.Password, secret = true)
        QuietText("Use at least 16 characters with 8 different characters.")
        WalletAction("Save encrypted backup", enabled = !busy && passphrase == confirmation &&
            CardsIdentity.validPassphrase(passphrase)) { picker.launch("zigs-card-wallet.json") }
    }
}

@Composable
private fun ZigsVirtualCardHero(statusLabel: String) {
    val view = LocalView.current
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var flipped by remember { mutableStateOf(false) }
    val tiltY by animateFloatAsState(
        targetValue = (dragX / 18f).coerceIn(-12f, 12f),
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow),
        label = "card-tilt-y",
    )
    val tiltX by animateFloatAsState(
        targetValue = (-dragY / 18f).coerceIn(-10f, 10f),
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow),
        label = "card-tilt-x",
    )
    val flipRot by animateFloatAsState(
        targetValue = if (flipped) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "card-flip",
    )
    val showBack = flipRot > 90f

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1.586f)
            .graphicsLayer {
                rotationX = tiltX
                rotationY = tiltY + flipRot
                cameraDistance = 12f * density
            }
            .clip(RoundedCornerShape(22.dp))
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = { dragX = 0f },
                    onDragCancel = { dragX = 0f },
                ) { _, dragAmount ->
                    dragX = (dragX + dragAmount).coerceIn(-220f, 220f)
                }
            }
            .clickable {
                ZigsHapticGrammar.select(view)
                flipped = !flipped
            },
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, Color(0x40FFFFFF)),
        color = Color(0xFF101318),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF1A1F29), Color(0xFF0C0F14), Color(0xFF14211D)),
                    ),
                )
                .padding(20.dp)
                .graphicsLayer { if (showBack) rotationY = 180f },
        ) {
            if (!showBack) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("ZIGS", color = Color.White, fontWeight = FontWeight.Bold, letterSpacing = 2.sp, style = MaterialTheme.typography.titleMedium)
                        Text(statusLabel, color = Color(0xFF34D399), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "••••  ••••  ••••  PREPAID",
                            color = Color.White.copy(alpha = 0.88f),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Funded privately via Solana USDC", color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall)
                            Text("Tap to flip", color = Color.White.copy(alpha = 0.5f), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                    Box(Modifier.fillMaxWidth().background(Color(0xFF05070A)).padding(vertical = 12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Local Key Custody", color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Card credentials are revealed only after order issuance and local device authentication.",
                            color = Color.White.copy(alpha = 0.68f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text("Tap to return to front", color = Color(0xFF34D399), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
