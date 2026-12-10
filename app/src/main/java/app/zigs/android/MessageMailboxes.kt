package app.zigs.android

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.json.JSONObject

internal class MessageMailboxes(
    private val library: WalletLibrary,
    private val contacts: ContactChats,
    private val client: OkHttpClient,
    private val endpoint: (String) -> HttpUrl,
) {
    private val direct = mutableMapOf<String, ContactSession>()
    private val wallets = mutableMapOf<String, SavedWalletMailbox>()
    private val marks = mutableMapOf<String, JSONObject>()
    private val changed = mutableMapOf<String, JSONObject>()
    private var loaded = false
    private val inbox = MessageInbox(marks::get) { room, state ->
        marks[room] = state
        changed[room] = state
    }

    fun openContact(id: String): ContactSession = direct.getOrPut(id) { contacts.open(id) }

    fun retainContact(id: String, session: ContactSession) {
        direct.put(id, session)?.takeIf { it !== session }?.close()
    }

    fun removeContact(id: String) {
        direct.remove(id)?.close()
        marks.remove(id)
        changed.remove(id)
        inbox.forget(id)
    }

    fun readWallet(id: String): WalletMessageSnapshot? {
        val source = wallets[id] ?: run {
            val saved = library.record(id) ?: return null
            val local = saved.getJSONObject("local")
            if (local.has(FileWalletSetup.storage) || local.text("signPk") == null ||
                saved.getJSONObject("pins").length() == 0) return null
            val relay = endpoint(saved.getString("relayUrl"))
            val device = SharedWallet({ error("A saved wallet mailbox is read-only.") }, saved, client, relay)
            SavedWalletMailbox(device, client, relay).also { wallets[id] = it }
        }
        return source.read()
    }

    fun retainWallets(ids: Set<String>) {
        val obsolete = wallets.keys - ids
        for (id in obsolete) wallets.remove(id)?.close()
    }

    fun observe(snapshot: MessageInboxSnapshot, viewing: String?): InboxChange {
        if (!loaded) {
            marks.putAll(library.messageReadMarks())
            loaded = true
        }
        return inbox.observe(snapshot, viewing)
    }

    fun save() {
        library.saveMessageReadMarks(changed)
        changed.clear()
    }

    fun close() {
        direct.values.forEach(ContactSession::close)
        direct.clear()
        retainWallets(emptySet())
        inbox.clear()
        marks.clear()
        changed.clear()
        loaded = false
    }
}
