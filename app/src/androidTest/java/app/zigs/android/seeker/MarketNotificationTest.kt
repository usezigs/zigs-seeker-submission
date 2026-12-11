package app.zigs.android.seeker

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarketNotificationTest {
    @Test fun freshCrossingPostsOneAttributedNotification() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("Grant POST_NOTIFICATIONS on the disposable emulator first.", PackageManager.PERMISSION_GRANTED,
            base.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS))
        val fixture = base.getSharedPreferences("judge-market-notification-test", Context.MODE_PRIVATE)
        val isolated = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String, mode: Int) = fixture
        }
        val watch = MarketWatch(isolated)
        val alert = PriceAlert("sol", AlertDirection.Above, 4000.0)
        val manager = base.getSystemService(NotificationManager::class.java)
        manager.cancel(alert.hashCode())
        val clock = System.currentTimeMillis()
        fun sample(price: Double, time: Long) = MarketPrices(CoinPrice(price, 0.0, time),
            CoinPrice(null, null), CoinPrice(null, null), clock, "Price data by CoinGecko API")
        try {
            fixture.edit().clear().putStringSet("alerts", setOf("sol:Above:4000.0")).commit()
            watch.record(sample(3900.0, clock - 2000))
            watch.record(sample(4200.0, clock - 600000))
            watch.record(sample(4200.0, clock - 2000))
            assertEquals(listOf(3900.0), watch.solHistory())
            assertFalse(manager.activeNotifications.any { it.id == alert.hashCode() })
            watch.record(sample(4000.0, clock - 1000))
            val deadline = android.os.SystemClock.elapsedRealtime() + 5000
            while (manager.activeNotifications.none { it.id == alert.hashCode() } &&
                android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
            val posted = manager.activeNotifications.single { it.id == alert.hashCode() }.notification
            assertTrue(posted.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().contains("Price data by CoinGecko API"))
            assertEquals(Notification.VISIBILITY_SECRET, posted.visibility)
            watch.record(sample(4010.0, clock))
            assertEquals(listOf(3900.0, 4000.0, 4010.0), MarketWatch(isolated).solHistory())
            assertEquals(1, manager.activeNotifications.count { it.id == alert.hashCode() })
        } finally {
            manager.cancel(alert.hashCode())
            fixture.edit().clear().commit()
        }
    }
}
