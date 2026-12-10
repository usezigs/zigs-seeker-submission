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
import app.zigs.android.MainActivity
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
        require(alerts().size < 10) { "You can keep up to 10 price alerts." }
        save(alerts() + alert)
        schedule()
    }

    fun removeAlert(alert: PriceAlert) = save(alerts() - alert)

    private fun save(list: List<PriceAlert>) =
        prefs.edit().putStringSet("alerts", list.map { "${it.coin}:${it.direction}:${it.usd}" }.toSet()).apply()

    fun last(): MarketPrices? {
        if (!prefs.contains("sol")) return null
        fun coin(key: String) = CoinPrice(prefs.getString(key, null)?.toDoubleOrNull(),
            prefs.getString("$key-change", null)?.toDoubleOrNull())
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

    fun record(prices: MarketPrices) {
        val previous = last()
        val history = (solHistory() + listOfNotNull(prices.sol.usd)).takeLast(16)
        prefs.edit().apply {
            listOf("sol" to prices.sol, "zec" to prices.zec, "usdc" to prices.usdc).forEach { (key, coin) ->
                putString(key, coin.usd?.toString())
                putString("$key-change", coin.change24h?.toString())
            }
            putString("sol-history", history.joinToString(","))
            putLong("at", prices.fetchedAt)
        }.apply()
        PriceWidget.refresh(context)
        if (previous != null) notifyCrossed(previous, prices)
    }

    private fun notifyCrossed(before: MarketPrices, now: MarketPrices) {
        val crossed = alerts().filter { alert ->
            val old = before.price(alert.coin) ?: return@filter false
            val new = now.price(alert.coin) ?: return@filter false
            when (alert.direction) {
                AlertDirection.Above -> old < alert.usd && new >= alert.usd
                AlertDirection.Below -> old > alert.usd && new <= alert.usd
            }
        }
        if (crossed.isEmpty() ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, "Price alerts", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        crossed.forEach { alert ->
            val price = now.price(alert.coin) ?: return@forEach
            val verb = if (alert.direction == AlertDirection.Above) "rose above" else "fell below"
            manager.notify(alert.hashCode(), android.app.Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.zigs_portfolio)
                .setContentTitle("${alert.coin.uppercase()} $verb ${usd(alert.usd)}")
                .setContentText("Now ${usd(price)} · Price data by CoinGecko API")
                .setContentIntent(open).setAutoCancel(true).build())
        }
    }

    fun schedule() {
        val work = WorkManager.getInstance(context)
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        work.enqueueUniquePeriodicWork(job, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<MarketRefreshWorker>(15, TimeUnit.MINUTES).setConstraints(constraints).build())
        work.enqueue(OneTimeWorkRequestBuilder<MarketRefreshWorker>().setConstraints(constraints).build())
    }

    fun stopIfIdle() {
        if (alerts().isEmpty() && !PriceWidget.placed(context)) WorkManager.getInstance(context).cancelUniqueWork(job)
    }

    companion object {
        val coins = listOf("sol", "zec", "usdc")
        private const val channel = "zigs-price-alerts"
        private const val job = "zigs-market-refresh"
    }
}

internal fun MarketPrices.price(coin: String): Double? = when (coin) {
    "sol" -> sol.usd
    "zec" -> zec.usd
    "usdc" -> usdc.usd
    else -> null
}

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
                (coin?.change24h?.let { "  " + "%+.1f%%".format(it) } ?: "")
            views.setTextViewText(R.id.widget_sol, line("SOL", prices?.sol))
            views.setTextViewText(R.id.widget_zec, line("ZEC", prices?.zec))
            views.setTextViewText(R.id.widget_privacy, if (hidden) "SHOW" else "HIDE")
            views.setImageViewBitmap(R.id.widget_sparkline, sparklineBitmap(watch.solHistory(), hidden))
            val updated = prices?.fetchedAt?.takeIf { it > 0 }?.let {
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) + " · "
            }.orEmpty()
            views.setTextViewText(R.id.widget_updated, updated + "Price data by CoinGecko API")
            views.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 1,
                Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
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
            val data = if (points.size >= 2) points else listOf(1.0, 1.02, 1.01, 1.05, 1.04, 1.08)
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
