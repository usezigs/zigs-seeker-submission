package app.zigs.android

import org.json.JSONArray
import org.json.JSONObject

private const val sendDraftLifetime = 24 * 60 * 60 * 1000L
private const val sendDraftClockAllowance = 5 * 60 * 1000L

internal data class ZcashSendFields(
    val rows: List<RecipientForm> = listOf(RecipientForm()),
    val note: String = "",
    val priority: Boolean = false,
) {
    val empty: Boolean get() = note.isEmpty() && rows.all { it == RecipientForm() }

    fun requireSavable() {
        require(rows.size in 1..8 && note.length <= walletNoteLimit && rows.all {
            it.address.length <= 1_024 && it.amount.length <= 40 && it.memo.length <= 2_048 && it.name == null
        })
    }
}

internal data class ZcashSendDraft(val fields: ZcashSendFields, val savedAt: Long) {
    fun encode(): JSONObject = doc("version" to 1, "savedAt" to savedAt,
        "rows" to JSONArray(fields.rows.map { doc("to" to it.address, "amount" to it.amount, "memo" to it.memo) }),
        "note" to fields.note, "priority" to fields.priority)

    companion object {
        fun expired(savedAt: Long, now: Long): Boolean = savedAt < now - sendDraftLifetime ||
            savedAt > now + sendDraftClockAllowance

        fun read(saved: JSONObject): ZcashSendDraft {
            require(saved.whole("version") == 1L)
            val rows = saved.getJSONArray("rows")
            require(rows.length() in 1..8)
            val fields = ZcashSendFields(rows.documents().map {
                RecipientForm(requireNotNull(it.text("to")), requireNotNull(it.text("amount")), requireNotNull(it.text("memo")))
            }, requireNotNull(saved.text("note")), saved.opt("priority") as? Boolean ?: error("Invalid fee option"))
            fields.requireSavable()
            require(!fields.empty)
            return ZcashSendDraft(fields, requireNotNull(saved.whole("savedAt")))
        }
    }
}
