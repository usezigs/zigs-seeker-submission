package app.zigs.android

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.json.JSONObject

internal data class WalletMessage(
    val id: String, val sender: String, val text: String, val at: Long,
    val thread: String = "wallet", val incoming: Boolean = false,
)

internal data class WalletMessageSnapshot(val room: String, val items: List<WalletMessage>) {
    fun inbox(wallet: String) = MessageInboxSnapshot("wallet:$wallet:$room", items.filter(WalletMessage::incoming)
        .groupBy(WalletMessage::thread, { InboxMessage(it.id, it.at) }))
}

internal class WalletMessages(
    private val wallet: SharedWallet, private val client: OkHttpClient, private val endpoint: HttpUrl,
    private val password: String,
) {
    private var relay: WalletRelay? = null
    private var activeRoom: MessageRoom? = null
    private var cachedRecords: Pair<Long, WalletRecords>? = null
    private var cachedInbox: Pair<Pair<Long, Long>, WalletMessageSnapshot>? = null

    suspend fun read(thread: String, records: WalletRecords): List<WalletMessage> {
        val room = room(records) ?: return emptyList()
        val connection = connection(room)
        connection.awaitSnapshot()
        return verifiedMessages(connection, room, records) { it == thread }
    }

    fun readForInbox(persistRoom: Boolean): WalletMessageSnapshot? {
        val walletVersion = wallet.relay.snapshotVersion() ?: return null
        val records = cachedRecords?.takeIf { it.first == walletVersion }?.second
            ?: wallet.records().also { cachedRecords = walletVersion to it }
        if (records.seat(wallet.index)?.text("signPk") != wallet.local.text("signPk")) return null
        val room = room(records, persistRoom) ?: return null
        val connection = connection(room)
        connection.connect()
        val messagesVersion = connection.snapshotVersion() ?: return null
        val version = walletVersion to messagesVersion
        cachedInbox?.takeIf { it.first == version }?.let { return it.second }
        val validPayment = mutableMapOf<String, Boolean>()
        val items = verifiedMessages(connection, room, records) { thread ->
            thread == "wallet" || validPayment.getOrPut(thread) {
                thread.startsWith("pay:") && records.hasSignedPaymentProposal(thread.removePrefix("pay:"))
            }
        }
        return WalletMessageSnapshot(room.id, items).also { cachedInbox = version to it }
    }

    suspend fun send(thread: String, text: String, records: WalletRecords) {
        require(thread == "wallet" || (thread.startsWith("pay:") && walletIdPattern.matches(thread.removePrefix("pay:"))))
        val content = text.trim()
        require(content.isNotEmpty() && content.length <= 2000) { "Enter a message up to 2,000 characters." }
        val room = room(records) ?: createRoom()
        val connection = connection(room)
        connection.awaitSnapshot()
        val id = randomBytes(10).hex()
        val at = nowMillis()
        val seat = wallet.index
        check(seat in wallet.rules.seats && records.seat(seat)?.text("signPk") == wallet.local.text("signPk"))
        val signed = payload(room, id, seat, thread, at, content)
        val signature = SeatSigner.signText(signed, wallet.local.getString("signSk"))
        connection.write("messages/$id", doc("seat" to seat, "thread" to thread,
            "text" to content, "at" to at, "sig" to signature))
    }

    private fun room(records: WalletRecords, persist: Boolean = true): MessageRoom? {
        val saved = wallet.local.optJSONObject("messageRoom")?.let(::parseRoom)
        val published = records.root?.optJSONObject("room")?.let(::parseRoom)
        if (saved != null && published != saved) {
            throw WalletFlowError("The wallet’s conversation key changed.")
        }
        if (published != null && saved == null && persist) wallet.saveLocal("messageRoom" to published.asDoc())
        return published
    }

    private fun parseRoom(value: JSONObject): MessageRoom {
        val id = value.getString("id")
        val key = value.getString("key")
        key.walletKeyBytes()
        require(id != wallet.group && walletIdPattern.matches(id)) { "The wallet conversation is unavailable." }
        return MessageRoom(id, key)
    }

    private suspend fun createRoom(): MessageRoom {
        if (!wallet.relay.acquire("")) throw WalletFlowError("Another device is opening the conversation. Try again.")
        val existing = room(wallet.records())
        if (existing != null) return existing
        val key = randomBytes(32).base64Url()
        val room = MessageRoom(RelayAuth.namespace(RelayAuth.credential(key)), key)
        wallet.relay.write("", doc("room" to room.asDoc()), merge = true)
        wallet.saveLocal("messageRoom" to room.asDoc())
        return room
    }

    private fun connection(room: MessageRoom): WalletRelay {
        if (room != activeRoom) {
            relay?.close()
            relay = WalletRelay(client, endpoint, room.id, room.key, password)
            activeRoom = room
            cachedInbox = null
        }
        return checkNotNull(relay)
    }

    private fun verifiedMessages(
        relay: WalletRelay, room: MessageRoom, records: WalletRecords, include: (String) -> Boolean,
    ): List<WalletMessage> {
        val signers = wallet.rules.seats.associateWith { seat ->
            records.seat(seat)?.let { it.text("name")?.take(48) ?: "Device" }
        }
        return relay.snapshot().mapNotNull { (path, value) ->
            val thread = value.text("thread") ?: return@mapNotNull null
            if (!include(thread)) return@mapNotNull null
            message(path, value, room, thread, signers)
        }.sortedWith(compareBy(WalletMessage::at, WalletMessage::id))
    }

    private fun message(
        path: String, value: JSONObject, room: MessageRoom, thread: String, signers: Map<Int, String?>,
    ): WalletMessage? {
        val id = path.removePrefix("messages/")
        if (!path.startsWith("messages/") || !walletIdPattern.matches(id)) return null
        val seat = value.whole("seat")?.takeIf { it in 1L..wallet.rules.devices.toLong() }?.toInt() ?: return null
        val at = value.whole("at")?.takeIf { it >= 0 } ?: return null
        val text = value.text("text")?.takeIf { it.length <= 2000 } ?: return null
        val signPk = wallet.pins.text("$seat") ?: return null
        val signer = signers[seat] ?: return null
        if (!SeatSigner.verifyText(payload(room, id, seat, thread, at, text), value.text("sig").orEmpty(), signPk)) return null
        val sender = "$signer (seat $seat)"
        return WalletMessage(id, sender, text, at, thread, incoming = seat != wallet.index)
    }

    private fun payload(room: MessageRoom, id: String, seat: Int, thread: String, at: Long, text: String) =
        RustEngine.call("walletMessagePayload", wallet.group, room.id, id, seat, thread, at, text)

    fun close() {
        relay?.close()
        relay = null
        activeRoom = null
        cachedInbox = null
        cachedRecords = null
    }
}

internal class SavedWalletMailbox(private val wallet: SharedWallet, client: OkHttpClient, endpoint: HttpUrl) {
    private val messages = WalletMessages(wallet, client, endpoint, wallet.relayPassword)

    fun read(): WalletMessageSnapshot? {
        wallet.relay.connect()
        return messages.readForInbox(persistRoom = false)
    }

    fun close() {
        messages.close()
        wallet.relay.close()
    }
}

private data class MessageRoom(val id: String, val key: String) {
    fun asDoc() = doc("id" to id, "key" to key)
}
