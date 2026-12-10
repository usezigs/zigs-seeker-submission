package app.zigs.android

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WalletProtectionTest {
    @Test
    fun seedLegacyWalletForCredentialSmokeTest() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("seedWalletProtection") == "true")
        val test = InstrumentationRegistry.getInstrumentation()
        val property = test.uiAutomation.executeShellCommand("getprop ro.kernel.qemu")
        assumeTrue(ParcelFileDescriptor.AutoCloseInputStream(property).bufferedReader().use { it.readText().trim() } == "1")
        val vault = WalletVault(test.targetContext)
        assertNull("Use a fresh emulator installation for this test.", vault.read())
        vault.write(doc("group" to "78f11802623eb899369a", "walletName" to "Example protected wallet"))
        assertFalse(vault.isProtected())
    }
}
