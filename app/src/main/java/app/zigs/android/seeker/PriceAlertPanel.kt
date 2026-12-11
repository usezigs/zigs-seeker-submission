package app.zigs.android.seeker

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.zigs.android.*

@Composable
internal fun PriceAlertPanel(standalone: Boolean = false) {
    val context = LocalContext.current
    val watch = remember(context) { MarketWatch(context) }
    var expanded by rememberSaveable { mutableStateOf(standalone) }
    var alerts by remember { mutableStateOf(watch.alerts()) }
    var permission by remember { mutableStateOf(false) }
    val manager = remember(context) { context.getSystemService(NotificationManager::class.java) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permission = manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(MarketWatch.channel)?.importance != NotificationManager.IMPORTANCE_NONE }
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permission = manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(MarketWatch.channel)?.importance != NotificationManager.IMPORTANCE_NONE
    }
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!standalone) SeekerLabel(7, "Price alerts")
            Text("Tell me when a price crosses my target", style = MaterialTheme.typography.titleMedium)
            QuietText("Your phone checks CoinGecko. Your targets stay here. No wallet connection needed.")
            if (!standalone) WalletAction(if (expanded) "Close alerts" else "Manage alerts (${alerts.size})", primary = false) {
                expanded = !expanded
            }
            if (expanded) {
                PriceAlertEditor(watch, alerts) {
                    alerts = watch.alerts()
                    if (!permission) enable.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                alerts.forEach { alert ->
                    val direction = if (alert.direction == AlertDirection.Above) "above" else "below"
                    WalletAction("Remove ${alert.coin.uppercase()} $direction ${targetUsd(alert.usd)}", primary = false) {
                        watch.removeAlert(alert)
                        alerts = watch.alerts()
                    }
                }
                if (alerts.isNotEmpty() && !permission) {
                    QuietText("Notifications are off. Your targets are saved.")
                    WalletAction("Open notification settings", primary = false) {
                        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                    }
                }
            }
        }
    }
}

@Composable
private fun PriceAlertEditor(watch: MarketWatch, alerts: List<PriceAlert>, onSave: () -> Unit) {
    var asset by rememberSaveable { mutableStateOf("sol") }
    var direction by rememberSaveable { mutableStateOf(AlertDirection.Above) }
    var input by rememberSaveable { mutableStateOf("") }
    var notice by rememberSaveable { mutableStateOf("") }
    val value = input.takeIf { it.matches(Regex("[0-9]{1,10}(\\.[0-9]{1,8})?")) }
        ?.toDoubleOrNull()?.takeIf { it > 0 }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        MarketWatch.coins.forEach { key -> FilterChip(asset == key, { asset = key; notice = "" }, { Text(key.uppercase()) }) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AlertDirection.entries.forEach { d -> FilterChip(direction == d, { direction = d; notice = "" }, { Text(d.name) }) }
    }
    CurrentAlertPrice(asset, direction, value) { input = it; notice = "" }
    WalletField(input, { input = it; notice = "" }, "Target price in USD", false, KeyboardType.Decimal)
    val duplicate = value != null && PriceAlert(asset, direction, value) in alerts
    val hint = when {
        duplicate -> "You already have this alert."
        input.isNotEmpty() && value == null -> "Enter a positive USD price with up to 8 decimals."
        alerts.size >= 10 -> "Remove a target before adding another."
        else -> "Android checks periodically, usually every 15 minutes or longer. A move between checks can be missed."
    }
    QuietText(hint)
    WalletAction("Save alert", enabled = value != null && !duplicate && alerts.size < 10) {
        watch.addAlert(PriceAlert(asset, direction, checkNotNull(value)))
        input = ""
        notice = "Alert saved on this phone."
        onSave()
    }
    if (notice.isNotEmpty()) StatusText(notice)
    CoinGeckoAttribution()
}

@Composable
private fun CurrentAlertPrice(asset: String, direction: AlertDirection, target: Double?, applyTarget: (String) -> Unit) {
    var prices by remember { mutableStateOf<MarketPrices?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        loading = true
        try {
            prices = SeekerApi().prices()
            failed = false
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        } finally { loading = false }
    }
    val quote = prices?.asset(asset)
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { clock = System.currentTimeMillis(); kotlinx.coroutines.delay(5000) } }
    val fresh = quoteAge(quote, clock) == QuoteAge.Fresh && !failed
    val line = if (quote?.usd != null && quote.updatedAt > 0) {
        val time = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
            .format(java.util.Date(quote.updatedAt))
        "${asset.uppercase()} · ${usd(quote.usd)} at $time"
    } else if (loading) "Getting the market price…" else "No market price available."
    Text(line, style = MaterialTheme.typography.bodyMedium)
    if (quote?.usd != null) {
        quote.change24h?.takeIf { it.isFinite() }?.let {
            QuietText("24-hour price change · " + "%+.2f%%".format(java.util.Locale.US, it))
        }
        if (!fresh && !loading) QuietText("Last known price. Refresh before using it as a reference.")
        if (fresh && target != null) QuietText(targetDistance(target, quote.usd, direction))
        if (fresh) presetTarget(quote.usd, direction)?.let { proposed ->
            val relative = if (direction == AlertDirection.Above) "above" else "below"
            TextButton(onClick = { applyTarget(proposed) }) { Text("Use 5% $relative this price") }
        }
    }
    if (failed) QuietText("Could not refresh the market price. You can still save a target.")
    TextButton(onClick = { attempt++ }, enabled = !loading) { Text("Refresh price") }
}
