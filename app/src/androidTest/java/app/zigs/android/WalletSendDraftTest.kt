package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WalletSendDraftTest {
    @Test
    fun draftsStayEncryptedAndExpireAtTheSameTimeAfterReopening() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-synthetic-send-draft-" + randomBytes(8).hex()
        val first = "1".repeat(20)
        val second = "2".repeat(20)
        val at = 1_800_000_000_000L
        val day = 86_400_000L
        val fields = ZcashSendFields(listOf(RecipientForm(" exampletest.zec ", "0.", "Synthetic unfinished memo"),
            RecipientForm(amount = "0.01")), "Synthetic wallet note", priority = true)
        val file = context.noBackupFilesDir.resolve("$alias.sealed")
        try {
            val catalog = WalletLibrary(WalletVault(context, alias))
            catalog.save(doc("group" to first, "walletName" to "Example source wallet"))
            catalog.save(doc("group" to second, "walletName" to "Example other wallet"))
            assertEquals(ZcashSendDraft(fields, at), catalog.saveZcashSendDraft(first, fields, at))
            assertFalse(file.readBytes().decodeToString().contains("Synthetic unfinished memo"))

            val reopened = WalletLibrary(WalletVault(context, alias))
            assertNull(reopened.zcashSendDraft(second, at + 100))
            assertEquals(ZcashSendDraft(fields, at), reopened.zcashSendDraft(first, at + 100))
            assertEquals(ZcashSendDraft(fields, at), reopened.saveZcashSendDraft(first, fields, at + 100))
            assertThrows(IllegalArgumentException::class.java) {
                reopened.saveZcashSendDraft(first, fields.copy(note = "x".repeat(81)), at + 100)
            }
            assertEquals(ZcashSendDraft(fields, at), reopened.zcashSendDraft(first, at + day))
            val other = fields.copy(note = "Synthetic second wallet note")
            reopened.saveZcashSendDraft(second, other, at + day)
            assertNull(reopened.zcashSendDraft(first, at + day + 1))
            assertFalse(WalletVault(context, alias).read()?.optJSONObject("zcashSendDrafts")?.has(first) == true)
            assertEquals(ZcashSendDraft(other, at + day), reopened.zcashSendDraft(second, at + day + 1))
            assertNull(reopened.saveZcashSendDraft(second, ZcashSendFields(priority = true), at + day + 2))
            assertNull(WalletLibrary(WalletVault(context, alias)).zcashSendDraft(second, at + day + 3))
        } finally {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            file.delete()
        }
    }
}
