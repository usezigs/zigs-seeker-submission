package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WalletMenuOrderTest {
    @Test
    fun updatesVisibleOrderWithoutMovingOtherWalletsOrAlteringSavedRecords() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-synthetic-wallet-order-" + randomBytes(8).hex()
        val ids = (1..4).map { it.toString().repeat(20) }
        try {
            val catalog = WalletLibrary(WalletVault(context, alias))
            ids.take(3).forEachIndexed { index, id ->
                catalog.save(doc("group" to id, "walletName" to "Example wallet ${index + 1}"))
            }
            val original = catalog.record(ids[1]).toString()
            catalog.reorderWallets(listOf(ids[0], ids[2]), listOf(ids[2], ids[0]))
            val reopened = WalletLibrary(WalletVault(context, alias))
            assertEquals(listOf(ids[2], ids[1], ids[0]), reopened.wallets().map { it.id })
            assertEquals(original, reopened.record(ids[1]).toString())
            reopened.save(doc("group" to ids[3], "walletName" to "Another wallet"))
            assertEquals(listOf(ids[2], ids[1], ids[0], ids[3]), reopened.wallets().map { it.id })
            val originalOrder = reopened.wallets().map { it.id }
            assertEquals(false, runCatching { reopened.reorderWallets(ids, ids.reversed()) }.isSuccess)
            assertEquals(false, runCatching {
                reopened.reorderWallets(originalOrder, listOf(ids[2], ids[2], ids[0], ids[3]))
            }.isSuccess)
            assertEquals(originalOrder, reopened.wallets().map { it.id })
        } finally {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            context.noBackupFilesDir.resolve("$alias.sealed").delete()
        }
    }

    @Test
    fun dragOffsetsFollowThePointerAndCancellationRestoresTheOriginalOrder() {
        val original = listOf("a", "b", "c")
        val order = WalletMenuOrder(original, 2)
        order.heights.putAll(mapOf("a" to 64, "b" to 96, "c" to 70))
        order.begin("a")
        order.move(94f)
        assertEquals(listOf("b", "a", "c"), order.order)
        assertEquals(94f, order.top("a") + order.translation("a"), .01f)
        order.move(75f)
        assertEquals(listOf("b", "c", "a"), order.order)
        assertNotEquals(0f, order.translation("a"))
        order.cancel("a")
        assertEquals(original, order.order)
        assertEquals(0f, order.translation("a"))
        assertEquals(original, moveWalletInOrder(original, "a", -1))
        assertEquals(listOf("b", "a", "c"), moveWalletInOrder(original, "a", 1))
    }
}
