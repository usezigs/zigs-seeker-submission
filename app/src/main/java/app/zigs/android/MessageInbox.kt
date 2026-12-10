package app.zigs.android

import org.json.JSONArray
import org.json.JSONObject

internal data class MessageInboxSnapshot(
    val room: String,
    val threads: Map<String, List<InboxMessage>>,
)

internal data class InboxMessage(val id: String, val at: Long)

internal data class MessageUnread(val wallet: Int = 0, val payments: Map<String, Int> = emptyMap())

internal data class InboxChange(val unread: Map<String, Int>, val newUnread: Boolean)

internal class MessageInbox(
    private val saved: (String) -> JSONObject?,
    private val save: (String, JSONObject) -> Unit,
) {
    private val observed = mutableMapOf<String, MutableSet<String>>()

    fun observe(snapshot: MessageInboxSnapshot, viewing: String?, now: Long = nowMillis()): InboxChange {
        val previous = observed[snapshot.room]
        val savedMarks = saved(snapshot.room)
        val marks = savedMarks?.copyDoc() ?: JSONObject()
        val eligible = snapshot.threads.mapValues { (_, entries) ->
            entries.filter { it.at in 0..(now + 10 * 60_000L) }.distinctBy(InboxMessage::id)
        }
        var newUnread = false
        val unread = buildMap {
            for ((thread, entries) in eligible) {
                if (savedMarks == null || thread == viewing) {
                    val latest = entries.maxOfOrNull(InboxMessage::at)
                    if (latest != null) markRead(marks, thread, latest, entries)
                }
                val mark = marks.optJSONObject(thread)
                val at = mark?.whole("at") ?: -1
                val readIds = mark.readIds()
                val outstanding = entries.filter { it.at > at || (it.at == at && it.id !in readIds) }
                if (outstanding.isNotEmpty()) put(thread, outstanding.size)
                if (previous != null && outstanding.any { it.id !in previous }) newUnread = true
            }
        }
        if (savedMarks == null || savedMarks.toString() != marks.toString()) save(snapshot.room, marks)
        val known = observed.getOrPut(snapshot.room) { hashSetOf() }
        snapshot.threads.values.forEach { it.mapTo(known, InboxMessage::id) }
        return InboxChange(unread, newUnread)
    }

    private fun markRead(marks: JSONObject, thread: String, latest: Long, entries: List<InboxMessage>) {
        val mark = marks.optJSONObject(thread)
        val priorAt = mark?.whole("at") ?: -1
        if (latest < priorAt) return
        val ids = if (latest == priorAt) mark.readIds() else linkedSetOf()
        entries.filter { it.at == latest }.mapTo(ids, InboxMessage::id)
        marks.put(thread, doc("at" to latest, "ids" to JSONArray(ids)))
    }

    private fun JSONObject?.readIds(): MutableSet<String> {
        val ids = this?.optJSONArray("ids") ?: return linkedSetOf()
        return (0 until ids.length()).mapTo(linkedSetOf()) { ids.getString(it) }
    }

    fun clear() = observed.clear()

    fun forget(room: String) {
        observed.remove(room)
    }
}

internal fun unreadMessagesLabel(count: Int): String = if (count == 1) "1 unread message" else "$count unread messages"
