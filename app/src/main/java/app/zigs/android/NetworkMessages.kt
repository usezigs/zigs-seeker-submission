package app.zigs.android

import org.json.JSONArray
import org.json.JSONObject

internal data class NetworkMessage(
    val txId: String, val index: Long?, val height: Long, val text: String?, val confirmed: Boolean,
    val estimatedAt: Long? = null,
)

internal data class NetworkMessageAddress(
    val contact: NetworkMessageContact, val reply: String,
)

internal data class NetworkMessagesView(
    val network: WalletNetwork,
    val publicAddress: String,
    val contacts: List<NetworkMessageAddress>,
    val backupSaved: Boolean,
    val readMemos: Boolean,
    val spendable: Long? = null,
    val pending: Long? = null,
    val scan: String = "Waiting to sync",
    val inbox: List<NetworkMessage> = emptyList(),
    val sent: List<NetworkMessageSentView> = emptyList(),
)

internal class NetworkMessages(
    private val library: WalletLibrary,
    private val lightWallet: (WalletNetwork) -> LightWallet,
) {
    private var opened: Session? = null
    private var prepared: PreparedMessage? = null

    fun open(): NetworkMessagesView? = session()?.view

    fun create(network: WalletNetwork): NetworkMessagesView {
        requireNewAccount()
        val chain = lightWallet(network)
        val account = NetworkMessageAccount.create(network, chain.height())
        return saveNew(account, chain, recovered = false)
    }

    fun restore(payload: JSONObject): NetworkMessagesView {
        requireNewAccount()
        val account = NetworkMessageAccount.restore(payload)
        return saveNew(account, lightWallet(account.network), recovered = true)
    }

    fun refresh(allowMemoRead: () -> Boolean): NetworkMessagesView {
        val session = requireSession()
        val scan = session.scanner.sync(session.account.scanInput(), batches = 1)
        val current = session.scanner.isCurrent()
        val received = session.scanner.received(session.account.network)
        if (session.view.readMemos && current && allowMemoRead()) {
            session.scanner.readIncomingMemos(received, shouldContinue = allowMemoRead)
        }
        val times = received.associate { it.txid to it.estimatedAt }
        val inbox = readNetworkMessages(session.scanner.receivedDocuments(), times)
        session.balance = scan
        session.view = session.view.copy(scan = if (current) "Up to date" else "Catching up", inbox = inbox)
        session.updateDelivery()
        return session.view
    }

    fun addContact(name: String, address: String): NetworkMessageAddress {
        val session = requireSession()
        refresh { false }
        require(session.scanner.isCurrent()) { "Wait for the first account sync before adding a contact." }
        val highest = session.scanner.receivedDocuments().maxOfOrNull { received ->
            val indexes = received.optJSONArray("indexes")
            (0 until (indexes?.length() ?: 0)).maxOfOrNull { indexes?.optLong(it, 0) ?: 0 } ?: 0L
        } ?: 0L
        val updated = session.account.addContact(name, address, highest)
        val contact = updated.contacts.last()
        val reply = NetworkMessageAddress(contact, updated.replyAddress(contact.index))
        session.update("contacts" to updated.backup().getJSONArray("contacts"), "backedUp" to false)
        session.account = updated
        session.view = session.view.copy(contacts = session.view.contacts + reply, backupSaved = false)
        return reply
    }

    fun prepareMessage(index: Long, input: String): NetworkMessageReview {
        val session = requireSession()
        prepared = null
        val text = input.trim()
        require(text.isNotBlank() && text.length <= conversationTextLimit && '\u0000' !in text) {
            "Enter a message up to 2,000 characters without null characters."
        }
        val contact = session.account.contacts.firstOrNull { it.index == index }
            ?: throw WalletFlowError("Open the contact again before sending.")
        refresh { false }
        requireReadyToSend(session)
        val message = session.scanner.message(contact.address, text)
        val review = NetworkMessageReview(randomBytes(16).hex(), session.account.network, contact, text,
            message.getLong("fee"), message.getInt("parts"), message.getLong("expiry_height"))
        require(message.text("pool") == "ironwood" && review.parts in 1..5 && review.fee >= 10_000 &&
            review.expiry > session.scanner.tip) { "The message fee or expiry could not be verified." }
        prepared = PreparedMessage(session.id, review, message.getString("pczt"),
            message.getLong("note_value"), message.getLong("change"))
        return review
    }

    fun clearReview() {
        prepared = null
    }

    fun sendMessage(expected: NetworkMessageReview): NetworkMessageDelivery {
        val session = requireSession()
        val draft = prepared?.takeIf { it.account == session.id && it.review == expected }
            ?: throw WalletFlowError("Review the message and fee again.")
        prepared = null
        refresh { false }
        requireReadyToSend(session)
        require(session.scanner.tip < expected.expiry) { "The message review expired. Review it again." }
        val signed = session.account.authorizeMessage(draft.pczt)
        val checked = session.scanner.sessionState("", signed)
        val txId = checked.text("txid")?.takeIf { checked.opt("spent") == false && it !in session.scanner.sentIds() }
            ?: throw WalletFlowError("The reviewed message is no longer ready to send.")
        val finalized = RustEngine.document("finalize", signed)
        val bytes = finalized.getString("tx_hex")
        require(finalized.text("txid") == txId && RustEngine.call("nativeTransactionId", bytes) == txId) {
            "The transaction does not match the message you reviewed."
        }
        require(session.chain.height() < expected.expiry) { "The message expired while proving. Review it again." }
        val record = NetworkMessageSent(txId, expected.contact.index, expected.text, expected.fee, expected.expiry,
            draft.noteValue, draft.change, nowMillis())
        session.saveSent(session.sent + record)
        return try {
            session.chain.submit(bytes, txId)
            session.saveSent(session.sent.map { if (it.txId == txId) it.copy(submitted = true) else it })
            NetworkMessageDelivery.Submitted
        } catch (_: Exception) {
            NetworkMessageDelivery.Unverified
        }
    }

    private fun requireReadyToSend(session: Session) {
        require(session.scanner.isCurrent()) { "Wait until the messaging account is up to date." }
        require(session.view.sent.none { it.delivery.holdsFunds }) {
            "A message is waiting for its chain result. Check it before sending again."
        }
    }

    fun setMemoReading(enabled: Boolean): NetworkMessagesView {
        val session = requireSession()
        session.update("readMemos" to enabled)
        session.view = session.view.copy(readMemos = enabled)
        return session.view
    }

    fun fundingRequest(amount: String): String = requireSession().account.fundingRequest(amount)

    fun backup(passphrase: String): NetworkMessageArchive {
        val session = requireSession()
        require(passphrase.length >= 12) { "Choose a passphrase with at least 12 characters." }
        val content = RustEngine.call("backupSeal", passphrase, session.account.backup().toString())
        require(content.encodeToByteArray().size <= RecoveryFile.maximumSize) { "The recovery file is too large." }
        return NetworkMessageArchive(session.id, content, session.account.contacts.size)
    }

    fun backupSaved(archive: NetworkMessageArchive): NetworkMessagesView {
        val session = requireSession()
        require(archive.accountId == session.id && archive.contacts == session.account.contacts.size) {
            "The account or contact list changed. Save a new recovery file."
        }
        session.update("backedUp" to true)
        session.view = session.view.copy(backupSaved = true)
        return session.view
    }

    fun remove() {
        require(session() != null) { "Open the saved messaging account first." }
        library.saveNetworkMessageAccount(null)
        close()
    }

    fun close() {
        opened?.scanner?.close()
        opened = null
        prepared = null
    }

    private fun requireSession(): Session = session() ?: throw WalletFlowError("Create or restore a messaging account first.")

    private fun requireNewAccount() {
        require(library.networkMessageAccount() == null) { "This device already has a messaging account." }
    }

    private fun saveNew(
        account: NetworkMessageAccount, chain: LightWallet, recovered: Boolean,
    ): NetworkMessagesView {
        val record = account.backup().put("id", randomBytes(16).hex()).put("backedUp", recovered)
        val session = Session(library, record, account, chain)
        library.saveNetworkMessageAccount(record)
        opened = session
        return session.view
    }

    private fun session(): Session? {
        opened?.let { return it }
        val stored = library.networkMessageAccount() ?: return null
        val account = NetworkMessageAccount.restore(stored)
        return Session(library, stored, account, lightWallet(account.network)).also { opened = it }
    }

    private class Session(
        private val library: WalletLibrary,
        private var stored: JSONObject,
        var account: NetworkMessageAccount,
        val chain: LightWallet,
    ) {
        val id = stored.text("id")
            ?.takeIf { it.matches(Regex("[a-f0-9]{32}")) }
            ?: throw WalletFlowError("The saved messaging account could not be opened.")
        val scanner = ChainScan("network-message-$id", chain, { this.stored.text("snapshot") },
            { update("snapshot" to it) })
        var balance: JSONObject? = null
        var sent = stored.optJSONArray("sent")?.documents()?.map(NetworkMessageSent::read).orEmpty()
            private set
        var view = NetworkMessagesView(account.network, account.address,
            account.contacts.map { NetworkMessageAddress(it, account.replyAddress(it.index)) },
            stored.opt("backedUp") == true, stored.opt("readMemos") == true,
            sent = sent.asReversed().map { NetworkMessageSentView(it, it.delivery(false, null)) })

        fun update(vararg fields: Pair<String, Any?>) {
            check(library.networkMessageAccount()?.text("id") == id) { "The messaging account changed." }
            val next = stored.copyDoc()
            for ((key, value) in fields) {
                if (value == null) next.remove(key) else next.put(key, value)
            }
            library.saveNetworkMessageAccount(next)
            stored = next
        }

        fun saveSent(next: List<NetworkMessageSent>) {
            update("sent" to JSONArray(next.map(NetworkMessageSent::encode)))
            sent = next
            updateDelivery()
        }

        fun updateDelivery() {
            val seen = scanner.sentIds()
            val height = scanner.tip.takeIf { scanner.isCurrent() }
            val displayed = sent.asReversed().map {
                NetworkMessageSentView(it, it.delivery(it.txId in seen, height))
            }
            val held = displayed.filter { it.delivery.holdsFunds }
            view = view.copy(sent = displayed,
                spendable = balance?.whole("spendable")?.let { (it - held.sumOf { entry -> entry.message.noteValue }).coerceAtLeast(0) },
                pending = balance?.whole("pending")?.let { it + held.sumOf { entry -> entry.message.change } })
        }
    }

    private data class PreparedMessage(
        val account: String, val review: NetworkMessageReview, val pczt: String, val noteValue: Long, val change: Long,
    )
}

internal fun readNetworkMessages(received: List<JSONObject>, times: Map<String, Long?> = emptyMap()): List<NetworkMessage> =
    received.asSequence().sortedByDescending { it.whole("height") ?: 0L }.flatMap { item ->
        val txId = item.text("txid")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return@flatMap emptySequence()
        val height = item.whole("height")?.takeIf { it > 0 } ?: return@flatMap emptySequence()
        val confirmed = item.opt("confirmed") == true
        val groups = item.optJSONArray("memos")?.documents().orEmpty().groupBy { it.whole("index") }
        groups.asSequence().flatMap { (index, memos) ->
            val texts = memos.map { it.text("text").takeIf { _ -> it.text("status") == "text" } }
            val joined = if (texts.all { it != null }) {
                RustEngine.document("joinMessage", JSONArray(texts).toString()).text("text")
            } else null
            val messages = if (joined != null) listOf(joined) else texts
            messages.asSequence().map { NetworkMessage(txId, index, height, it, confirmed, times[txId]) }
        }
    }.toList()
