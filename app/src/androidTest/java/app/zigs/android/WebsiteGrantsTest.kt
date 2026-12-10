package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebsiteGrantsTest {
    private val group = "a".repeat(20)
    private val secondGroup = "b".repeat(20)
    private val address = "1".repeat(32)
    private val origin = "https://merchant.example.invalid"

    @Test
    fun persistsEncryptedGrantsAndRevokesOnlyTheExactWalletAndOrigin() = isolated { fixture, vaultFile ->
        val library = fixture.library
        val first = WebsiteGrant(group, origin, address, 10)
        val otherSite = WebsiteGrant(group, "https://second.example.invalid", address, 11)
        val otherWallet = WebsiteGrant(secondGroup, origin, address, 12)
        library.grantWebsiteAccess(first)
        library.grantWebsiteAccess(otherSite)
        library.grantWebsiteAccess(otherWallet)
        val reopened = fixture.reopen()
        assertEquals(listOf(otherSite, first), reopened.library.websiteAccess(group))
        assertEquals(listOf(otherWallet), reopened.library.websiteAccess(secondGroup))
        val replacement = first.copy(address = NearBase58.encode(ByteArray(32) { 2 }), grantedAt = 13)
        assertEquals(listOf(replacement, otherSite), reopened.library.grantWebsiteAccess(replacement))
        assertFalse(runCatching { reopened.library.revokeWebsiteAccess(first) }.isSuccess)
        assertEquals(listOf(otherSite), reopened.library.revokeWebsiteAccess(replacement))
        assertEquals(listOf(otherSite), fixture.reopen().library.websiteAccess(group))
        assertEquals(listOf(otherWallet), fixture.reopen().library.websiteAccess(secondGroup))
        val stored = vaultFile.readBytes().decodeToString()
        assertFalse(stored.contains(origin) || stored.contains(otherSite.origin) || stored.contains(address))
    }

    @Test
    fun retainsDamagedStorageAndRejectsRecordsWithWrongOriginOrAccount() = isolated { fixture, _ ->
        assertFalse(runCatching { WebsiteGrant(group, "$origin/path", address, 1) }.isSuccess)
        assertFalse(runCatching { WebsiteGrant(group, origin, "1".repeat(31), 1) }.isSuccess)
        val vault = fixture.vault
        val damaged = doc("format" to 2, "wallets" to doc(), "websiteGrants" to doc(group to "unreadable"))
        vault.write(damaged)
        val grant = WebsiteGrant(group, origin, address, 10)
        assertFalse(runCatching { fixture.library.websiteAccess(group) }.isSuccess)
        assertFalse(runCatching { fixture.library.grantWebsiteAccess(grant) }.isSuccess)
        assertEquals(damaged.toString(), vault.read().toString())
        assertTrue(fixture.library.websiteAccess(secondGroup).isEmpty())
    }

    @Test
    fun dedicatedWalletKeepsItsReservationAcrossReopenAndDisconnect() = isolated { fixture, file ->
        val mainnet = WalletRules(2, 2, WalletNetwork.Mainnet)
        val record = doc("group" to group, "walletName" to "Synthetic website wallet", "creating" to true,
            "seat" to 1, "rules" to mainnet.writeTo(doc()), "local" to doc())
        record.reserveForWebsite(origin)
        fixture.library.save(record)
        val reopened = fixture.reopen().library
        val target = WebsiteGrant(group, origin, address, 12)
        val other = target.copy(origin = "https://different.example.invalid")
        val initially = reopened.websiteAccessState(group)
        assertEquals(origin, initially.reservedOrigin)
        assertTrue(initially.grants.isEmpty())
        assertFalse(initially.allows(other.origin))
        assertFalse(runCatching { reopened.grantWebsiteAccess(other) }.isSuccess)
        assertEquals(listOf(target), reopened.grantWebsiteAccess(target))
        reopened.revokeWebsiteAccess(target)
        val disconnected = fixture.reopen().library.websiteAccessState(group)
        assertEquals(origin, disconnected.reservedOrigin)
        assertTrue(disconnected.grants.isEmpty())
        assertFalse(runCatching { fixture.reopen().library.grantWebsiteAccess(other) }.isSuccess)
        assertFalse(file.readBytes().decodeToString().contains(origin))
    }

    @Test
    fun rejectsBindingToExistingOrTestnetWallets() {
        fun record(network: WalletNetwork, creating: Boolean, seat: Int = 1) =
            doc("creating" to creating, "seat" to seat, "rules" to WalletRules(1, 1, network).writeTo(doc()))
        assertFalse(runCatching { record(WalletNetwork.Testnet, true).reserveForWebsite(origin) }.isSuccess)
        assertFalse(runCatching { record(WalletNetwork.Mainnet, false).reserveForWebsite(origin) }.isSuccess)
        assertFalse(runCatching { record(WalletNetwork.Mainnet, true, seat = 2).reserveForWebsite(origin) }.isSuccess)
    }

    private class Fixture(private val alias: String) {
        private val context = InstrumentationRegistry.getInstrumentation().targetContext
        val vault = WalletVault(context, alias)
        val library = WalletLibrary(vault)
        val file = context.noBackupFilesDir.resolve("$alias.sealed")
        fun reopen(): Fixture = Fixture(alias)
    }

    private fun isolated(test: (Fixture, java.io.File) -> Unit) {
        val alias = "zigs-synthetic-website-grants-" + randomBytes(8).hex()
        val fixture = Fixture(alias)
        try {
            test(fixture, fixture.file)
        } finally {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            fixture.file.delete()
        }
    }
}
