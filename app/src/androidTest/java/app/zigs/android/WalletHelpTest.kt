package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WalletHelpTest {
    @Test
    fun diagnosticsExcludeWalletFieldsEvenWhenConnectionErrorsContainThem() {
        val privateExample = "example-sensitive-wallet-data"
        val opened = WalletPage(started = true, loading = false, walletName = privateExample,
            walletDescription = privateExample, walletGroup = privateExample, invite = privateExample,
            address = privateExample, connectionError = privateExample, error = privateExample,
            setup = SetupState(privateExample, number = privateExample, wallet = doc("ufvk" to privateExample), joined = 2),
            balance = doc("height" to 2_700_000, "address" to privateExample),
            messages = listOf(WalletMessage(privateExample, privateExample, privateExample, 0)),
            providerHosts = WalletProviderHosts("chain.example.invalid", "relay.example.invalid"))
        val report = walletDiagnosticReport(walletDiagnosticFacts(opened, androidApi = 36))
        assertTrue(report.contains("Zcash sync: Unavailable"))
        assertTrue(report.contains("Wallet address check: Waiting for verification"))
        assertFalse(report.contains(privateExample))
        assertFalse(report.contains("example.invalid"))
        val synced = opened.copy(connectionError = null, zcashHistoryCurrent = true)
        val facts = walletDiagnosticFacts(synced, androidApi = 36).associate { it.label to it.value }
        assertEquals("Synced to block 2700000", facts["Zcash sync"])
        assertEquals("0", facts["Zcash payments waiting for your approval"])
        assertFalse(facts.containsKey("Public Solana payments waiting for your approval"))
    }

    @Test
    fun guideScenariosRetainTheirPrivacyAndRecoveryBoundaries() {
        val transparent = GuideLesson.PaymentPrivacy.outcomes().last()
        assertEquals("Public", transparent.facts.single { it.label == "Amount" }.value)
        assertEquals("Unavailable", transparent.facts.single { it.label == "Memo" }.value)
        val deposit = GuideLesson.DepositPrivacy.outcomes().last()
        assertEquals("Shielded", deposit.facts.single { it.label == "Recipient address" }.value)
        val recovery = GuideLesson.Recovery.outcomes()
        assertEquals("A copy still counts as one share", recovery[1].title)
        assertEquals("Missing", recovery.last().facts.single { it.label == "Share C" }.value)
    }
}
