package app.zigs.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.zigs.android.seeker.LocalSeeker
import app.zigs.android.seeker.SeekerHaptics

internal enum class MoreDestination(val label: String, val icon: Int) {
    Approvals("Approvals", R.drawable.zigs_approvals),
    History("History", R.drawable.zigs_activity),
    Send("Send", R.drawable.zigs_send),
    Earn("Earn", R.drawable.zigs_earn),
    Portfolio("Portfolio", R.drawable.zigs_portfolio),
    Cards("Spend", R.drawable.zigs_cards),
    Flexa("Flexa", R.drawable.zigs_wallet),
    GiftCards("Gift cards", R.drawable.zigs_cards),
    Swap("Swap", R.drawable.zigs_swap),
    Requests("Payment requests", R.drawable.zigs_wallet),
    Settings("Settings", R.drawable.zigs_settings),
    Security("Security & access", R.drawable.zigs_security),
    Recovery("Recovery", R.drawable.zigs_copy),
    Protection("Device protection", R.drawable.zigs_security),
    Recipients("Address book", R.drawable.zigs_people),
    Wallets("Your wallets", R.drawable.zigs_wallet),
    Messages("Messaging", R.drawable.zigs_people),
    Business("Business", R.drawable.zigs_wallet),
    Plans("Wallet plan", R.drawable.zigs_wallet),
    Enterprise("Upgrade to Business", R.drawable.zigs_wallet),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MobileWalletMore(
    busy: Boolean, unread: Int, preferences: WalletDevicePreferences,
    @Suppress("UNUSED_PARAMETER") settingsOpen: Boolean,
    @Suppress("UNUSED_PARAMETER") setSettingsOpen: (Boolean) -> Unit,
    open: (MoreDestination) -> Unit,
    @Suppress("UNUSED_PARAMETER") paymentsOpen: Boolean,
    @Suppress("UNUSED_PARAMETER") setPaymentsOpen: (Boolean) -> Unit,
    dismiss: () -> Unit,
    approvalsWaiting: Int = 0,
    walletName: String = "Vault Hub",
    @Suppress("UNUSED_PARAMETER") navigation: @Composable () -> Unit = {},
) {
    val deviceSettings by preferences.settings.collectAsState()
    val view = LocalView.current
    val seeker = LocalSeeker.current

    ZigsTraySheet(onDismiss = dismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .semantics { paneTitle = "Vault hub" },
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        walletName,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    QuietText("Quick actions, security & vault controls")
                }
                Surface(
                    onClick = {
                        SeekerHaptics.frameTick(view)
                        open(MoreDestination.Wallets)
                    },
                    enabled = !busy,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        "Switch",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    )
                }
            }

            // 2x2 Quick Actions Grid (thumb-friendly tiles)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HubQuickTile(
                        destination = MoreDestination.Approvals,
                        badge = approvalsWaiting.takeIf { it > 0 }?.let { "$it waiting" },
                        accent = approvalsWaiting > 0,
                        busy = busy,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            SeekerHaptics.frameTick(view)
                            open(MoreDestination.Approvals)
                        },
                    )
                    HubQuickTile(
                        destination = MoreDestination.Send,
                        badge = null,
                        accent = false,
                        busy = busy,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            SeekerHaptics.frameTick(view)
                            open(MoreDestination.Send)
                        },
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HubQuickTile(
                        destination = MoreDestination.Portfolio,
                        badge = null,
                        accent = false,
                        busy = busy,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            SeekerHaptics.frameTick(view)
                            open(MoreDestination.Portfolio)
                        },
                    )
                    HubQuickTile(
                        destination = MoreDestination.Messages,
                        badge = unread.takeIf { it > 0 }?.let { "$it new" },
                        accent = unread > 0,
                        busy = busy,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            SeekerHaptics.frameTick(view)
                            open(MoreDestination.Messages)
                        },
                    )
                }
            }

            // Spend group
            HubGroupCard("Spend") {
                MoreMenuRow(MoreDestination.Cards, busy, open)
            }

            HubGroupCard("Activity") {
                MoreMenuRow(MoreDestination.Approvals, busy, open)
                HubDivider()
                MoreMenuRow(MoreDestination.History, busy, open)
            }

            // Security & Vault group
            HubGroupCard("Security & Vault") {
                MoreMenuRow(MoreDestination.Security, busy, open)
                HubDivider()
                MoreMenuRow(MoreDestination.Recovery, busy, open)
                HubDivider()
                MoreMenuRow(MoreDestination.Protection, busy, open)
                HubDivider()
                MoreMenuRow(MoreDestination.Recipients, busy, open)
            }

            // Account & Plans group
            HubGroupCard("Account & Plans") {
                MoreMenuRow(MoreDestination.Plans, busy, open)
                if (seeker != null) {
                    HubDivider()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy, role = Role.Button) {
                                SeekerHaptics.frameTick(view)
                                dismiss()
                                seeker.open()
                            }
                            .heightIn(min = 50.dp)
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph(R.drawable.zigs_wallet, tint = Color(0xFF14F195))
                        Text("Seeker Hub", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Glyph(R.drawable.zigs_chevronright, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                HubDivider()
                MoreMenuRow(MoreDestination.Business, busy, open)
                HubDivider()
                MoreMenuRow(MoreDestination.Settings, busy, open)
            }

            // Appearance selector
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MoreHeadingText("Appearance")
                MoreAppearance(deviceSettings.appearance, preferences::setAppearance)
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun HubQuickTile(
    destination: MoreDestination,
    badge: String?,
    accent: Boolean,
    busy: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val border = if (accent) BorderStroke(1.dp, Color(0x8814F195)) else BorderStroke(1.dp, colors.outlineVariant)
    val bg = if (accent) Color(0x1A14F195) else colors.surfaceContainerHigh
    Surface(
        onClick = onClick,
        enabled = !busy,
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = bg,
        border = border,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(destination.icon, tint = if (accent) Color(0xFF14F195) else colors.onSurface)
                if (badge != null) {
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .background(Color(0xFF14F195))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            badge,
                            color = Color(0xFF09090B),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 10.sp),
                        )
                    }
                }
            }
            Text(destination.label, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
        }
    }
}

@Composable
private fun HubGroupCard(title: String, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.padding(horizontal = 4.dp)) { MoreHeadingText(title) }
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = colors.surfaceContainerHigh,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(Modifier.fillMaxWidth()) { content() }
        }
    }
}

@Composable
private fun HubDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
}

@Composable
private fun MoreHeadingText(title: String) {
    Text(
        title.uppercase(),
        Modifier.semantics { heading() },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, letterSpacing = 0.88.sp),
    )
}

@Composable
private fun MoreAppearance(appearance: WalletAppearance, setAppearance: (WalletAppearance) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = colors.surfaceContainerHigh,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(Modifier.selectableGroup().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for ((option, icon) in listOf(
                WalletAppearance.Light to R.drawable.zigs_appearance_light,
                WalletAppearance.Dark to R.drawable.zigs_appearance_dark,
                WalletAppearance.System to R.drawable.zigs_appearance_system,
            )) {
                val active = option == appearance
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .selectable(active, role = Role.RadioButton) { setAppearance(option) }
                        .semantics {
                            contentDescription = "${option.label} appearance"
                            if (active) stateDescription = "Selected"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (active) colors.surface else Color.Transparent,
                        border = if (active) BorderStroke(1.dp, colors.outline) else null,
                    ) {
                        Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                            Glyph(icon, tint = if (active) colors.onSurface else colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoreMenuRow(
    destination: MoreDestination, busy: Boolean, open: (MoreDestination) -> Unit,
    modifier: Modifier = Modifier, detail: String? = null,
) {
    Surface(
        onClick = { open(destination) },
        enabled = !busy,
        modifier = modifier.fillMaxWidth(),
        color = Color.Transparent,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(destination.icon, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(destination.label, style = MaterialTheme.typography.bodyMedium)
                detail?.let { QuietText(it) }
            }
            Glyph(R.drawable.zigs_chevronright, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
        }
    }
}
