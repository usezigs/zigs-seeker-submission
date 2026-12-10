package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WalletSettingsTest {
    @Test
    fun devicePreferencesPersistAppearanceAndConfirmationSound() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "synthetic-settings-" + randomBytes(8).hex()
        try {
            val settings = WalletDevicePreferences(context, name)
            assertEquals(WalletDeviceSettings(), settings.settings.value)
            assertTrue(WalletAppearance.System.dark(true))
            assertFalse(WalletAppearance.System.dark(false))
            assertFalse(WalletAppearance.Light.dark(true))
            assertTrue(WalletAppearance.Dark.dark(false))
            settings.setAppearance(WalletAppearance.Dark)
            settings.setConfirmationSound(true)
            val reopened = WalletDevicePreferences(context, name)
            assertEquals(WalletDeviceSettings(WalletAppearance.Dark, true), reopened.settings.value)
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @Test
    fun soundTracksNewConfirmationsForTheOpenWallet() {
        val payment = ReceivedPayment("1".repeat(64), 100_000, false, 1, null, emptyList(), true)
        val page = WalletPage(walletGroup = "1".repeat(20), zcashHistoryCurrent = true, received = listOf(payment))
        val tracker = WalletConfirmationTracker()
        assertFalse(tracker.observe(page))
        val confirmed = page.copy(received = listOf(payment.copy(confirmed = true)))
        assertTrue(tracker.observe(confirmed))
        assertFalse(tracker.observe(confirmed))
        assertFalse(tracker.observe(confirmed.copy(walletGroup = "2".repeat(20))))
        assertFalse(tracker.observe(confirmed.copy(protection = DeviceProtection.Locked)))
        assertFalse(tracker.observe(confirmed))
        assertFalse(tracker.observe(page.copy(connectionError = "Unavailable")))
        assertFalse(tracker.observe(confirmed))
    }
}
