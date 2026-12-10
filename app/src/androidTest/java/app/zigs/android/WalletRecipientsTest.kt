package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WalletRecipientsTest {
    @Test
    fun legacyContactsSurviveEditingAndMultichainEntriesStaySeparate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-recipient-fixture-" + randomBytes(8).hex()
        val vault = WalletVault(context, alias)
        val library = WalletLibrary(vault)
        val publicAddress = "11111111111111111111111111111112"
        try {
            vault.write(doc("format" to 2, "wallets" to JSONObject(), "recipients" to doc(
                requestMainAddress to doc("name" to "Example legacy recipient", "network" to "mainnet"))))
            val old = library.recipients().single()
            assertEquals(RecipientDestination.ZecMainnet, old.destination)
            assertFalse(old.pinned)
            assertEquals(old, WalletLibrary(WalletVault(context, alias)).recipients().single())

            val sol = checkedRecipient(RecipientInput("Example SOL recipient", publicAddress,
                RecipientDestination.SolMainnetPublic), null)
            val usdc = checkedRecipient(RecipientInput("Example USDC recipient", publicAddress,
                RecipientDestination.UsdcMainnetPublic), null)
            library.changeRecipient(null, sol)
            library.changeRecipient(null, usdc)
            assertThrows(IllegalArgumentException::class.java) {
                library.changeRecipient(null, sol.copy(id = "f".repeat(32)))
            }
            val renamed = checkedRecipient(RecipientInput("Example renamed recipient", old.address, old.destination), old)
            library.changeRecipient(old, renamed)
            library.changeRecipient(sol, sol.copy(pinned = true))
            val reopened = WalletLibrary(WalletVault(context, alias))
            val selected = reopened.recipients().matchingRecipients("Solana Mainnet", pinnedFirst = true)
            assertEquals(listOf(sol.copy(pinned = true), usdc), selected)
            assertEquals(old.id, reopened.recipients().single { it.destination == old.destination }.id)
            assertThrows(WalletFlowError::class.java) { reopened.changeRecipient(old, null) }
            reopened.changeRecipient(renamed, null)
            assertEquals(2, reopened.recipients().size)
            assertEquals(2L, vault.read()?.optJSONObject("recipients")?.whole("version"))
        } finally {
            vault.lock()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }

    @Test
    fun savedAddressesKeepTheRetainedNetworkAndPrivacyRoute() {
        val privateAddress = "ab".repeat(99)
        assertEquals(privateAddress, checkedRecipientAddress("solana-devnet:$privateAddress", RecipientDestination.SolDevnetPrivate))
        val encoded = "solana-mainnet:$privateAddress"
        assertEquals(encoded, checkedRecipientAddress(encoded, RecipientDestination.SolMainnetPrivate))
        assertThrows(IllegalArgumentException::class.java) {
            checkedRecipientAddress(encoded, RecipientDestination.SolDevnetPrivate)
        }
        assertThrows(IllegalArgumentException::class.java) {
            checkedRecipientAddress(privateAddress, RecipientDestination.SolMainnetPrivate)
        }
        assertThrows(IllegalArgumentException::class.java) {
            checkedRecipientAddress(encoded, RecipientDestination.UsdcMainnetPublic)
        }
        assertThrows(IllegalArgumentException::class.java) {
            checkedRecipientAddress(requestTestAddress, RecipientDestination.ZecMainnet)
        }
        assertTrue(WalletRecipients.read(null).isEmpty())
        assertThrows(WalletFlowError::class.java) { WalletRecipients.read(doc("version" to 3, "entries" to "missing")) }
    }
}
