package app.zigs.android

import android.app.Notification
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessageInboxTest {
    @Test
    fun historySeedsSilentlyAndReadingClearsOnlyTheOpenConversation() {
        val saved = mutableMapOf<String, JSONObject>()
        val inbox = MessageInbox(saved::get) { room, marks -> saved[room] = marks }
        val wallet = InboxMessage("wallet-original", 100)
        val discussion = InboxMessage("discussion-original", 100)
        val seed = MessageInboxSnapshot("example", mapOf("wallet" to listOf(wallet), "pay:example" to listOf(discussion)))
        assertEquals(InboxChange(emptyMap(), false), inbox.observe(seed, null, now = 100))
        val update = seed.copy(threads = mapOf(
            "wallet" to listOf(wallet, InboxMessage("same-timestamp", 100), InboxMessage("future", 700_000)),
            "pay:example" to listOf(discussion, InboxMessage("newer", 101))))
        assertEquals(InboxChange(mapOf("wallet" to 1, "pay:example" to 1), true), inbox.observe(update, null, now = 110))
        assertEquals(InboxChange(mapOf("pay:example" to 1), false), inbox.observe(update, "wallet", now = 110))
        val reopened = MessageInbox(saved::get) { room, marks -> saved[room] = marks }
        assertEquals(InboxChange(mapOf("pay:example" to 1), false), reopened.observe(update, null, now = 110))
        assertEquals(InboxChange(emptyMap(), false), reopened.observe(update, "pay:example", now = 110))
    }

    @Test
    fun systemNotificationContainsOnlyTheGenericTitle() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticMessages") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val notifications = MessageNotifications(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        assertTrue(notifications.canPost())
        try {
            notifications.show()
            val alert = manager.activeNotifications.single { it.notification.channelId == "private-messages" }.notification
            assertEquals(Notification.VISIBILITY_SECRET, alert.visibility)
            assertEquals("New Zigs message", alert.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertNull(alert.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertNull(alert.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
            assertTrue(alert.contentIntent.isActivity)
        } finally {
            notifications.clear()
        }
    }
}
