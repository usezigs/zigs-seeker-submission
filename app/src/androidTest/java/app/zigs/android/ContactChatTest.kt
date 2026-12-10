package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContactChatTest {
    @Test
    fun exchangesVerifiedMessagesWithTheWebPeer() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("contactFixture") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-contact-fixture-" + randomBytes(8).hex()
        val vault = WalletVault(context, alias)
        val library = WalletLibrary(vault)
        val client = OkHttpClient()
        val contacts = ContactChats(library, client)
        val relay = "http://127.0.0.1:18782/".toHttpUrl()
        try {
            val link = request(client, "offer")
            val offer = parseContactInvite(link, relay)
            assertThrows(IllegalArgumentException::class.java) {
                parseContactInvite(link.replace("127.0.0.1", "localhost"), relay)
            }
            assertTrue(library.wallets().isEmpty())
            contacts.join(offer, "Synthetic Android contact", relay, "").use { session ->
                withTimeout(12_000) { while (!session.read().canSend) delay(50) }
                session.send(androidText)
                session.send(createZcashPaymentRequest(requestTestPage(requestTestAddress), "0.00123456", "Invoice 42"))
                val marks = mutableMapOf<String, JSONObject>()
                val inbox = MessageInbox(marks::get) { room, next -> marks[room] = next }
                fun observe(chat: DirectConversation, reading: String? = null): InboxChange {
                    val received = chat.messages.filter(ContactMessage::incoming).map { InboxMessage(it.id, it.at) }
                    return inbox.observe(MessageInboxSnapshot(chat.id, mapOf("dm" to received)), reading)
                }
                assertEquals(InboxChange(emptyMap(), false), observe(session.read()))
                request(client, "reply", "")
                val view = waitForWeb(session, expectInvalid = true)
                assertEquals("Synthetic web contact", view.title)
                assertTrue(view.warning.orEmpty().contains("verified"))
                assertFalse(view.messages.single { it.text == "Synthetic invalid signature" }.verified)
                assertFalse(view.messages.single { it.text == androidText }.incoming)
                assertEquals(InboxChange(mapOf("dm" to 2), true), observe(view))
                assertEquals(InboxChange(emptyMap(), false), observe(view, "dm"))
                library.saveMessageReadMarks(marks)
                val webRequest = view.messages.single { it.text.startsWith("zcash:$requestOtherTestAddress?") }
                assertTrue(webRequest.verified)
                val parsed = readZcashPaymentRequest(webRequest.text, WalletNetwork.Testnet) as ZcashPaymentRequest.Ready
                assertEquals(RecipientForm(requestOtherTestAddress, "0.25", "Example invoice"),
                    parsed.recipients.single().form())
            }
            assertEquals(offer.id, WalletLibrary(WalletVault(context, alias)).contacts().single().id)
            assertTrue(WalletLibrary(WalletVault(context, alias)).messageReadMarks().containsKey(offer.id))
            contacts.open(offer.id).use { reopened ->
                assertTrue(waitForWeb(reopened, expectInvalid = true).canSend)
                val pinnedKey = library.contacts().single().peer?.publicKey
                request(client, "rotate", "")
                val warned = withTimeout(12_000) {
                    var chat = reopened.read()
                    while (chat.messages.none { it.text == "Synthetic replacement key" }) {
                        delay(50)
                        chat = reopened.read()
                    }
                    chat
                }
                assertTrue(warned.warning.orEmpty().contains("signing key changed"))
                assertFalse(warned.messages.single { it.text == "Synthetic replacement key" }.verified)
                assertEquals(pinnedKey, library.contacts().single().peer?.publicKey)
            }
            contacts.create("Synthetic Android creator", relay, "").use { session ->
                val view = withTimeout(12_000) {
                    var chat = session.read()
                    while (chat.invitation == null) {
                        delay(50)
                        chat = session.read()
                    }
                    chat
                }
                session.send(androidText)
                request(client, "accept", checkNotNull(view.invitation))
                val joined = waitForWeb(session, expectInvalid = false)
                assertTrue(joined.invitation == null)
                assertEquals("Synthetic web contact", joined.title)
            }
            assertEquals("2", request(client, "status"))
            library.removeContact(offer.id)
            assertFalse(library.messageReadMarks().containsKey(offer.id))
            assertTrue(library.contacts().none { it.id == offer.id })
        } finally {
            File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }

    private suspend fun waitForWeb(session: ContactSession, expectInvalid: Boolean): DirectConversation =
        withTimeout(12_000) {
            var view = session.read()
            while (view.messages.none { it.text == webText && it.verified } ||
                (expectInvalid && view.messages.none { it.text == "Synthetic invalid signature" })) {
                delay(50)
                view = session.read()
            }
            view
        }

    private fun request(client: OkHttpClient, path: String, payload: String? = null): String {
        val request = Request.Builder().url("http://127.0.0.1:18783/$path")
        if (payload != null) request.post(payload.toRequestBody())
        return client.newCall(request.build()).execute().use {
            assertTrue("The web fixture could not process $path.", it.isSuccessful)
            checkNotNull(it.body).string()
        }
    }

    private companion object {
        const val androidText = "From Android / 🦓\nWith a line break."
        const val webText = "From web / 🦓\nWith a line break."
    }
}
