package app.zigs.android

import java.io.Closeable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.json.JSONObject

internal data class ContactIdentity(val publicKey: String, val privateKey: String)
internal data class ContactPeer(val id: String, val publicKey: String, val name: String)
internal data class ContactInvite(val id: String, val key: String)
internal data class ContactSummary(val id: String, val title: String, val unread: Int = 0)

internal data class DirectContact(
    val id: String,
    val key: String,
    val member: String,
    val name: String,
    val relay: HttpUrl,
    val password: String,
    val openedAt: Long,
    val peer: ContactPeer? = null,
) {
    val title: String get() = peer?.name?.ifBlank { "Your contact" } ?: "Waiting for your contact"
    val invitation: String get() = relay.newBuilder().fragment("c.$id.$key").build().toString()

    fun encode(): JSONObject = doc("key" to key, "member" to member, "name" to name,
        "relay" to relay.toString(), "password" to password, "openedAt" to openedAt, "peer" to peer?.let {
            doc("id" to it.id, "signPk" to it.publicKey, "name" to it.name)
        })

    companion object {
        fun read(id: String, saved: JSONObject): DirectContact {
            val relay = saved.getString("relay").toHttpUrlOrNull()
                ?: throw WalletFlowError("The contact’s relay address could not be read.")
            val peer = saved.optJSONObject("peer")?.let {
                ContactPeer(it.getString("id"), it.getString("signPk"), it.getString("name"))
            }
            return DirectContact(id, saved.getString("key"), saved.getString("member"),
                saved.getString("name"), relay, saved.getString("password"), saved.getLong("openedAt"), peer)
        }
    }
}

private val contactFragment = Regex("c\\.([a-f0-9]{20})\\.([A-Za-z0-9_-]{43})")
private val contactPublicKey = Regex("[a-f0-9]{64}")
private const val maxContactMessage = 2_000
private const val maxSafeJsInteger = 9_007_199_254_740_991L

internal fun parseContactInvite(input: String, relay: HttpUrl): ContactInvite {
    val text = input.trim()
    val appPrefix = "zigs://chat#"
    val fragment = when {
        text.startsWith('#') -> text.drop(1)
        text.startsWith(appPrefix) -> text.removePrefix(appPrefix)
        else -> {
            val link = text.toHttpUrlOrNull() ?: throw WalletFlowError("Paste the full contact link.")
            require(contactPage(link) == contactPage(relay)) {
                "This contact link belongs to a different Zigs server."
            }
            link.encodedFragment.orEmpty()
        }
    }
    val parts = contactFragment.matchEntire(fragment) ?: throw WalletFlowError("Paste the full contact link.")
    val invite = ContactInvite(parts.groupValues[1], parts.groupValues[2])
    require(invite.id == RelayAuth.namespace(RelayAuth.credential(invite.key))) {
        "This contact link is invalid. Ask for a new one."
    }
    return invite
}

private fun contactPage(url: HttpUrl): HttpUrl {
    val page = url.encodedPath.removeSuffix("/index.html").trimEnd('/') + "/"
    return url.newBuilder().encodedPath(page).fragment(null).build()
}

internal data class ContactMessage(
    val id: String, val sender: String, val text: String, val at: Long, val verified: Boolean,
    val incoming: Boolean = false,
)

internal data class DirectConversation(
    val id: String, val title: String, val invitation: String?, val messages: List<ContactMessage>,
    val warning: String?, val canSend: Boolean,
)

internal class ContactChats(private val library: WalletLibrary, private val client: OkHttpClient) {
    suspend fun create(name: String, endpoint: HttpUrl, password: String): ContactSession {
        val key = randomBytes(32).base64Url()
        return start(ContactInvite(RelayAuth.namespace(RelayAuth.credential(key)), key), name, endpoint, password,
            join = false)
    }

    suspend fun join(invite: ContactInvite, name: String, endpoint: HttpUrl, password: String): ContactSession {
        val existing = library.contacts().firstOrNull { it.id == invite.id }
        if (existing != null) {
            require(existing.key == invite.key && existing.relay == endpoint) { "This chat has a different saved link." }
            return open(existing.id)
        }
        return start(invite, name, endpoint, password, join = true)
    }

    fun open(id: String): ContactSession {
        val contact = library.contacts().firstOrNull { it.id == id }
            ?: throw WalletFlowError("This contact chat is no longer saved.")
        return ContactSession(contact, library.contactProfile(), library::saveContact,
            WalletRelay(client, contact.relay, contact.id, contact.key, contact.password))
    }

    private suspend fun start(invite: ContactInvite, name: String, endpoint: HttpUrl, password: String,
        join: Boolean): ContactSession {
        val label = name.trim()
        require(label.length <= 40) { "Enter a name up to 40 characters." }
        require(library.record(invite.id) == null) { "This link belongs to a saved wallet." }
        check(!library.hasContact(invite.id))
        val identity = library.contactProfile()
        val relay = WalletRelay(client, endpoint, invite.id, invite.key, password)
        val member = randomBytes(10).hex()
        try {
            relay.awaitSnapshot()
            val peer = if (join) joinPeer(relay) else null
            val contact = DirectContact(invite.id, invite.key, member, label, endpoint, password, nowMillis(), peer)
            library.saveContact(contact)
            val session = ContactSession(contact, identity, library::saveContact, relay)
            session.publishMember()
            return session
        } catch (error: Throwable) {
            relay.close()
            throw error
        }
    }

    private suspend fun joinPeer(relay: WalletRelay): ContactPeer {
        val acquired = relay.acquire("meta/join", ttlMillis = 10_000)
        val members = chatMembers(relay.snapshot())
        require(members.size < 2) { "This chat already has two people. Ask for a new contact link." }
        require(acquired) { "Someone else is joining this chat. Try again in a moment." }
        val first = members.entries.singleOrNull()
        return first?.value?.peer(first.key) ?: throw WalletFlowError("This link does not open a contact chat.")
    }
}

internal class ContactSession(
    private var contact: DirectContact, private val identity: ContactIdentity,
    private val save: (DirectContact) -> Unit, private val relay: WalletRelay,
) : Closeable {
    val id get() = contact.id
    private var lastPublish = 0L
    private var cachedInbox: Pair<Long, DirectConversation>? = null

    suspend fun publishMember() {
        lastPublish = android.os.SystemClock.elapsedRealtime()
        relay.write("members/${contact.member}", doc("name" to contact.name,
            "signPk" to identity.publicKey, "at" to nowMillis()))
    }

    suspend fun read(): DirectConversation {
        relay.awaitSnapshot()
        val snapshot = relay.snapshot()
        val members = chatMembers(snapshot)
        if (!members.containsKey(contact.member) && members.size < 2 &&
            (lastPublish == 0L || android.os.SystemClock.elapsedRealtime() - lastPublish >= 30_000) &&
            roomMatchesSavedPeer(members)) {
            publishMember()
        }
        return readSnapshot(snapshot, members)
    }

    fun readForInbox(): DirectConversation? {
        relay.connect()
        val revision = relay.snapshotVersion() ?: return null
        cachedInbox?.takeIf { it.first == revision }?.let { return it.second }
        val snapshot = relay.snapshot()
        val read = readSnapshot(snapshot, chatMembers(snapshot))
        cachedInbox = revision to read
        return read
    }

    private fun readSnapshot(snapshot: Map<String, JSONObject>, members: Map<String, JSONObject>): DirectConversation {
        pinPeer(members)
        val messages = snapshot.mapNotNull { (path, value) -> readMessage(path, value, members) }
            .sortedWith(compareBy(ContactMessage::at, ContactMessage::id))
        val own = members[contact.member]?.text("signPk")
        val warning = warning(members, own, messages)
        val invite = contact.invitation.takeIf { members.size == 1 && own == identity.publicKey && contact.peer == null }
        return DirectConversation(contact.id, contact.title, invite, messages, warning, own == identity.publicKey)
    }

    private fun roomMatchesSavedPeer(members: Map<String, JSONObject>): Boolean {
        val peer = contact.peer ?: return true
        return members[peer.id]?.text("signPk") == peer.publicKey
    }

    private fun pinPeer(members: Map<String, JSONObject>) {
        val saved = contact.peer
        val next = if (saved == null) {
            val strangers = members.filterKeys { it != contact.member }
            strangers.entries.singleOrNull()?.let { it.value.peer(it.key) }
        } else {
            members[saved.id]?.peer(saved.id)?.takeIf { it.publicKey == saved.publicKey }
        }
        if (next != null && next != saved) {
            val updated = contact.copy(peer = next)
            save(updated)
            contact = updated
        }
    }

    private fun warning(members: Map<String, JSONObject>, own: String?, messages: List<ContactMessage>): String? {
        if ((own != null && own != identity.publicKey) || !roomMatchesSavedPeer(members)) {
            return "A signing key changed or is missing. Messages from that member are unverified."
        }
        if (members.keys.any { it != contact.member && it != contact.peer?.id }) {
            return "An unrecognized member appeared in this chat. Their messages are unverified."
        }
        return if (messages.any { !it.verified }) "Some messages could not be verified." else null
    }

    private fun readMessage(path: String, value: JSONObject, members: Map<String, JSONObject>): ContactMessage? {
        val id = path.removePrefix("messages/")
        if (!path.startsWith("messages/") || !walletIdPattern.matches(id)) return null
        val from = value.text("from")?.takeIf(walletIdPattern::matches) ?: return null
        val at = value.whole("at")?.takeIf { it in 0..maxSafeJsInteger } ?: return null
        val text = value.text("text")?.takeIf { it.length <= maxContactMessage } ?: return null
        val peer = contact.peer
        val pinned = when (from) {
            contact.member -> identity.publicKey
            peer?.id -> peer?.publicKey
            else -> null
        }
        val verified = pinned != null && members[from]?.text("signPk") == pinned &&
            SeatSigner.verifyText(payload(id, from, at, text), value.text("sig").orEmpty(), pinned)
        val sender = if (!verified) "Unverified sender" else if (from == contact.member) "You" else contact.title
        return ContactMessage(id, sender, text, at, verified, incoming = verified && from != contact.member)
    }

    suspend fun send(input: String) {
        val text = input.trim()
        require(text.isNotEmpty() && text.length <= maxContactMessage) { "Enter a message up to 2,000 characters." }
        relay.awaitSnapshot()
        val own = relay.snapshot()["members/${contact.member}"]?.text("signPk")
        require(own == identity.publicKey) { "Your membership is unverified. Reopen this chat before sending." }
        val id = randomBytes(10).hex()
        val at = nowMillis()
        val sig = SeatSigner.signText(payload(id, contact.member, at, text), identity.privateKey)
        relay.write("messages/$id", doc("from" to contact.member, "at" to at, "text" to text, "sig" to sig))
    }

    private fun payload(id: String, from: String, at: Long, text: String) =
        RustEngine.call("contactMessagePayload", contact.id, id, from, at, text)

    override fun close() = relay.close()
}

private fun chatMembers(snapshot: Map<String, JSONObject>): Map<String, JSONObject> =
    snapshot.mapNotNull { (path, fields) ->
        val member = path.removePrefix("members/")
        if (path.startsWith("members/") && walletIdPattern.matches(member)) member to fields else null
    }.toMap()

private fun JSONObject.peer(id: String): ContactPeer? = text("signPk")?.takeIf(contactPublicKey::matches)?.let {
    ContactPeer(id, it, text("name")?.take(40).orEmpty())
}
