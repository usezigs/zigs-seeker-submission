package app.zigs.android.seeker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.widget.RemoteViews
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.zigs.android.R
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

internal enum class AlertDirection { Above, Below }

internal data class PriceAlert(val coin: String, val direction: AlertDirection, val usd: Double)

// Price alerts and the home-screen widget. The phone polls the Seeker API itself, so no push service
// learns which prices this device watches. Only public prices are stored; never balances or addresses.
internal class MarketWatch(private val context: Context) {
    private val prefs = context.getSharedPreferences("zigs-seeker-market", Context.MODE_PRIVATE)

    fun alerts(): List<PriceAlert> = prefs.getStringSet("alerts", emptySet()).orEmpty().mapNotNull { line ->
        val (coin, direction, usd) = line.split(':').takeIf { it.size == 3 } ?: return@mapNotNull null
        val value = usd.toDoubleOrNull() ?: return@mapNotNull null
        runCatching { PriceAlert(coin, AlertDirection.valueOf(direction), value) }.getOrNull()
    }.sortedWith(compareBy({ it.coin }, { it.usd }))

    fun addAlert(alert: PriceAlert) {
        require(alert.coin in coins && alert.usd > 0 && alert.usd.isFinite()) { "Enter a price above zero." }
        require(alert !in alerts()) { "This alert is already saved." }
        require(alerts().size < 10) { "You can keep up to 10 price alerts." }
        save(alerts() + alert)
        schedule()
    }

    fun removeAlert(alert: PriceAlert) {
        save(alerts() - alert)
        stopIfIdle()
    }

    private fun save(list: List<PriceAlert>) =
        prefs.edit().putStringSet("alerts", list.map { "${it.coin}:${it.direction}:${it.usd}" }.toSet()).apply()

    fun last(): MarketPrices? {
        if (!prefs.contains("at")) return null
        fun coin(key: String) = CoinPrice(prefs.getString(key, null)?.toDoubleOrNull(),
            prefs.getString("$key-change", null)?.toDoubleOrNull(), prefs.getLong("$key-time", 0))
        return MarketPrices(coin("sol"), coin("zec"), coin("usdc"), prefs.getLong("at", 0), "Price data by CoinGecko API")
    }

    fun solHistory(): List<Double> = prefs.getString("sol-history", "")
        .orEmpty()
        .split(',')
        .mapNotNull { it.toDoubleOrNull() }

    fun privacyHidden(): Boolean = prefs.getBoolean("widget-hidden", false)

    fun togglePrivacy(): Boolean {
        val next = !privacyHidden()
        prefs.edit().putBoolean("widget-hidden", next).apply()
        return next
    }

    fun record(prices: MarketPrices) = synchronized(recordLock) { recordFresh(prices) }

    private fun recordFresh(prices: MarketPrices) {
        val previous = last()
        val now = System.currentTimeMillis()
        val accepted = coins.mapNotNull { key ->
            val next = prices.asset(key)
            if (quoteAge(next, now) != QuoteAge.Fresh || next.updatedAt <= (previous?.asset(key)?.updatedAt ?: 0))
                null else key to next
        }
        if (accepted.isEmpty()) return
        val history = (solHistory() + accepted.filter { it.first == "sol" }.mapNotNull { it.second.usd }).takeLast(16)
        prefs.edit().apply {
            accepted.forEach { (key, coin) ->
                putString(key, coin.usd?.toString())
                putString("$key-change", coin.change24h?.toString())
                putLong("$key-time", coin.updatedAt)
            }
            putString("sol-history", history.joinToString(","))
            putLong("at", accepted.maxOf { it.second.updatedAt })
        }.apply()
        PriceWidget.refresh(context)
        if (previous != null) notifyCrossed(previous, checkNotNull(last()))
    }

    private fun notifyCrossed(before: MarketPrices, now: MarketPrices) {
        val crossed = alerts().filter { alert ->
            alert.crossed(before.asset(alert.coin), now.asset(alert.coin))
        }
        if (crossed.isEmpty() ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, "Price alerts", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MarketAlertsActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        crossed.forEach { alert ->
            val price = now.price(alert.coin) ?: return@forEach
            val verb = if (alert.direction == AlertDirection.Above) "reached or rose above" else "reached or fell below"
            manager.notify(alert.hashCode(), android.app.Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.zigs_portfolio)
                .setVisibility(android.app.Notification.VISIBILITY_SECRET)
                .setContentTitle("${alert.coin.uppercase()} $verb ${targetUsd(alert.usd)}")
                .setContentText("Now ${usd(price)} · Price data by CoinGecko API")
                .setContentIntent(open).setAutoCancel(true).build())
        }
    }

    fun schedule() {
        val work = WorkManager.getInstance(context)
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        work.enqueueUniquePeriodicWork(job, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<MarketRefreshWorker>(15, TimeUnit.MINUTES).setConstraints(constraints).build())
        work.enqueueUniqueWork("$job-now", androidx.work.ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<MarketRefreshWorker>().setConstraints(constraints).build())
    }

    fun stopIfIdle() {
        if (alerts().isEmpty() && !PriceWidget.placed(context)) WorkManager.getInstance(context).cancelUniqueWork(job)
    }

    companion object {
        val coins = listOf("sol", "zec", "usdc")
        internal const val channel = "zigs-price-alerts"
        private val recordLock = Any()
        private const val job = "zigs-market-refresh"
    }
}

internal fun MarketPrices.asset(key: String): CoinPrice = when (key) {
    "sol" -> sol
    "zec" -> zec
    "usdc" -> usdc
    else -> error("Unknown asset")
}

internal fun PriceAlert.crossed(previous: CoinPrice, next: CoinPrice): Boolean {
    val old = previous.usd ?: return false
    val current = next.usd ?: return false
    if (previous.updatedAt <= 0 || next.updatedAt <= previous.updatedAt) return false
    return when (direction) {
        AlertDirection.Above -> old < usd && current >= usd
        AlertDirection.Below -> old > usd && current <= usd
    }
}

internal fun MarketPrices.price(coin: String): Double? = when (coin) {
    "sol" -> sol.usd
    "zec" -> zec.usd
    "usdc" -> usdc.usd
    else -> null
}

internal fun presetTarget(price: Double, direction: AlertDirection): String? {
    if (!price.isFinite() || price <= 0) return null
    val factor = if (direction == AlertDirection.Above) "1.05" else "0.95"
    val result = java.math.BigDecimal.valueOf(price).multiply(factor.toBigDecimal())
        .setScale(8, java.math.RoundingMode.HALF_UP).stripTrailingZeros()
    val text = result.toPlainString()
    return text.takeIf { result.signum() > 0 && result.compareTo(java.math.BigDecimal.valueOf(price)) != 0 &&
        text.substringBefore('.').length <= 10 }
}

internal fun targetDistance(target: Double, price: Double, direction: AlertDirection): String {
    val pct = (target / price - 1) * 100
    val relation = when {
        target == price -> "at the latest price"
        else -> "%.2f%%".format(java.util.Locale.US, kotlin.math.abs(pct)) +
            (if (target > price) " above the latest price" else " below the latest price")
    }
    val reached = if (direction == AlertDirection.Above) price >= target else price <= target
    return "Target is $relation." + if (reached) " Already on that side. The alert waits for a new crossing." else ""
}

internal fun targetUsd(value: Double) = "$" + java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

internal fun usd(value: Double): String = when {
    value >= 1 -> "$" + "%,.2f".format(value)
    value >= 0.01 -> "$" + "%.4f".format(value)
    else -> "$" + "%.8f".format(value).trimEnd('0')
}

class MarketRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        MarketWatch(applicationContext).record(SeekerApi().prices())
        Result.success()
    } catch (_: SeekerApiError) {
        Result.retry()
    }
}

class PriceWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context, manager, ids)
        MarketWatch(context).schedule()
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_TOGGLE_PRIVACY) {
            MarketWatch(context).togglePrivacy()
            refresh(context)
        }
    }

    override fun onDisabled(context: Context) = MarketWatch(context).stopIfIdle()

    companion object {
        private const val ACTION_TOGGLE_PRIVACY = "app.zigs.seeker.WIDGET_TOGGLE_PRIVACY"

        internal fun placed(context: Context) = ids(context).isNotEmpty()

        private fun ids(context: Context) = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, PriceWidget::class.java))

        internal fun refresh(context: Context) {
            val ids = ids(context)
            if (ids.isNotEmpty()) render(context, AppWidgetManager.getInstance(context), ids)
        }

        // #15: Interactive CoinGecko sparkline widget with one-tap privacy blur toggle.
        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val watch = MarketWatch(context)
            val prices = watch.last()
            val hidden = watch.privacyHidden()
            val views = RemoteViews(context.packageName, R.layout.zigs_price_widget)
            fun line(label: String, coin: CoinPrice?) = if (hidden) "$label  ••••"
            else label + " " + (coin?.usd?.let(::usd) ?: "—") +
                (coin?.change24h?.let { "  " + "%+.1f%%".format(it) } ?: "") +
                (if (coin?.usd != null && quoteAge(coin, System.currentTimeMillis()) != QuoteAge.Fresh) " · Last known" else "")
            views.setTextViewText(R.id.widget_sol, line("SOL", prices?.sol))
            views.setTextViewText(R.id.widget_zec, line("ZEC", prices?.zec))
            views.setTextViewText(R.id.widget_privacy, if (hidden) "SHOW" else "HIDE")
            views.setImageViewBitmap(R.id.widget_sparkline, sparklineBitmap(watch.solHistory(), hidden))
            val updated = prices?.fetchedAt?.takeIf { it > 0 }?.let {
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) + " · "
            }.orEmpty()
            views.setTextViewText(R.id.widget_updated, updated + "Price data by CoinGecko API")
            views.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 1,
                Intent(context, MarketAlertsActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            val toggleIntent = Intent(context, PriceWidget::class.java).apply { action = ACTION_TOGGLE_PRIVACY }
            views.setOnClickPendingIntent(R.id.widget_privacy, PendingIntent.getBroadcast(context, 2,
                toggleIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            manager.updateAppWidget(ids, views)
        }

        private fun sparklineBitmap(points: List<Double>, hidden: Boolean): Bitmap {
            val w = 320
            val h = 64
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 4f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                shader = LinearGradient(0f, 0f, w.toFloat(), 0f,
                    Color.parseColor("#9945FF"), Color.parseColor("#14F195"), Shader.TileMode.CLAMP)
            }
            if (hidden) {
                paint.alpha = 70
                canvas.drawLine(8f, h / 2f, w - 8f, h / 2f, paint)
                return bmp
            }
            if (points.size < 2) return bmp
            val data = points
            val min = data.min()
            val span = (data.max() - min).takeIf { it > 1e-9 } ?: 1.0
            val path = Path()
            data.forEachIndexed { i, v ->
                val x = 8f + (i.toFloat() / (data.size - 1)) * (w - 16f)
                val y = (h - 10f) - ((v - min) / span).toFloat() * (h - 20f)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            canvas.drawPath(path, paint)
            return bmp
        }
    }
}
