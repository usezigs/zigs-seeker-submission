package app.zigs.android

import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal class PairedWalletJournal(private val device: SharedWallet) {
    private val group = device.group
    private val seat = device.index
    private val peer = 3 - seat
    private val root = "groups/$group/"
    private val files = checkNotNull(device.fileSetup)
    private val state get() = device.local.optJSONObject(storage) ?: doc("own" to JSONArray(), "peer" to JSONArray(), "ack" to 0)

    @Synchronized
    fun snapshot(): Map<String, JSONObject> = files.snapshot() + documents(state).map { (path, fields) ->
        path.removePrefix(root) to decrypt(path, fields)
    }.toMap()

    @Synchronized
    fun claimSubmission(txid: String): Boolean {
        pairedPeer()
        require(seat == 1 && txid.length == 64 && txid.all { it in '0'..'9' || it in 'a'..'f' })
        val next = state.copyDoc()
        val claims = next.optJSONObject("submissions") ?: JSONObject()
        if (claims.has(txid)) return false
        claims.put(txid, true)
        device.saveLocal(storage to next.put("submissions", claims))
        return true
    }

    @Synchronized
    fun write(relative: String, data: JSONObject, merge: Boolean = false) {
        pairedPeer()
        val path = root + relative
        require(owner(path) == seat) { "The other signing device writes this wallet record." }
        val encrypted = JSONObject()
        data.keys().forEach { field ->
            require(validField(field))
            val value = packetJson(JSONArray().put(data.get(field))).drop(1).dropLast(1)
            encrypted.put(field, RustEngine.call("secretSeal", device.groupSecret, "$path\n$field", value))
        }
        val row = JSONArray().put(path).put(if (merge) "update" else "set").put(encrypted)
        val next = state.copyDoc()
        val own = next.getJSONArray("own")
        val current = documents(next)
        require(packetJson(row).length <= maxRowsLength)
        applyRow(current, row)
        own.put(entry(hashAt(own, own.length()), row))
        device.saveLocal(storage to next)
    }

    @Synchronized
    fun exportPacket(): String {
        pairedPeer()
        val current = state
        val own = current.getJSONArray("own")
        val other = current.getJSONArray("peer")
        val start = current.getInt("ack")
        val rows = JSONArray()
        var size = 0
        for (index in start until own.length()) {
            val row = rowAt(own, index)
            size += packetJson(row).length
            if (size > maxRowsLength || rows.length() >= maxRows) break
            rows.put(row)
        }
        val payload = packetJson(JSONArray().put(start).put(hashAt(own, start)).put(rows)
            .put(other.length()).put(hashAt(other, other.length())))
        val context = domain(seat)
        val signature = SeatSigner.signText("$context\n$payload", device.local.getString("signSk"))
        val sealed = RustEngine.call("secretSeal", device.groupSecret, context,
            packetJson(JSONArray().put(payload).put(signature)))
        require(sealed.length <= maxPacket) { "This wallet update is too large." }
        return sealed
    }

    @Synchronized
    fun importPacket(packet: String): Int {
        val publicKey = pairedPeer()
        val next = state.copyDoc()
        val own = next.getJSONArray("own")
        val other = next.getJSONArray("peer")
        val update = authenticate(packet, publicKey, own, other)
        val current = documents(next)
        var hash = hashAt(other, update.start)
        var added = 0
        repeat(update.rows.length()) { offset ->
            val index = update.start + offset
            val row = update.rows.getJSONArray(offset)
            val item = entry(hash, row)
            hash = item.getString(1)
            if (index < other.length()) {
                require(hash == hashAt(other, index + 1)) { "The devices have conflicting wallet histories." }
            } else {
                decrypt(row.getString(0), row.getJSONObject(2))
                applyRow(current, row)
                other.put(item)
                added++
            }
        }
        val acknowledged = maxOf(next.getInt("ack"), update.ack)
        if (added > 0 || acknowledged != next.getInt("ack")) {
            device.saveLocal(storage to next.put("ack", acknowledged))
        }
        return added
    }

    private fun authenticate(packet: String, key: String, own: JSONArray, other: JSONArray): Update = try {
        require(packet.length in 1..maxPacket)
        val context = domain(peer)
        val envelope = JSONArray(RustEngine.call("secretOpen", device.groupSecret, context, packet))
        require(envelope.length() == 2)
        val payload = envelope.textAt(0)
        val signature = envelope.textAt(1)
        require(SeatSigner.verifyText("$context\n$payload", signature, key))
        val statement = JSONArray(payload)
        require(statement.length() == 5)
        val start = statement.opt(0) as? Int ?: throw IllegalArgumentException()
        val ack = statement.opt(3) as? Int ?: throw IllegalArgumentException()
        val rows = statement.getJSONArray(2)
        require(start in 0..other.length() && ack in 0..own.length() && rows.length() <= maxRows &&
            packetJson(rows).length <= maxRowsLength + 256)
        require(statement.textAt(1) == hashAt(other, start) && statement.textAt(4) == hashAt(own, ack))
        repeat(rows.length()) { index ->
            val row = rows.getJSONArray(index)
            val data = row.getJSONObject(2)
            require(row.length() == 3 && owner(row.textAt(0)) == peer && row.textAt(1) in operations)
            require(data.length() > 0 && data.keys().asSequence().all { validField(it) && data.opt(it) is String })
        }
        Update(start, rows, ack)
    } catch (_: Exception) {
        throw WalletFlowError("This wallet update could not be authenticated. Exchange the latest files from both devices.")
    }

    private fun documents(current: JSONObject): MutableMap<String, JSONObject> {
        val docs = mutableMapOf<String, JSONObject>()
        for (history in listOf(current.getJSONArray("own"), current.getJSONArray("peer"))) {
            repeat(history.length()) { applyRow(docs, rowAt(history, it)) }
        }
        return docs
    }

    private fun applyRow(docs: MutableMap<String, JSONObject>, row: JSONArray) {
        val path = row.getString(0)
        val fields = row.getJSONObject(2)
        require(fields.length() > 0) { "A wallet record has no fields." }
        docs[path] = if (row.getString(1) == "update") {
            val previous = docs[path]?.copyDoc() ?: throw WalletFlowError("A previous wallet update is missing.")
            previous.apply { fields.keys().forEach { put(it, fields.get(it)) } }
        } else fields
    }

    private fun decrypt(path: String, fields: JSONObject): JSONObject = JSONObject().apply {
        fields.keys().forEach { name ->
            val clear = RustEngine.call("secretOpen", device.groupSecret, "$path\n$name", fields.getString(name))
            val value = JSONArray("[$clear]")
            require(value.length() == 1) { "A wallet update field is invalid." }
            put(name, value.get(0))
        }
    }

    private fun pairedPeer(): String = files.operatingPeerKey()

    private fun owner(path: String): Int {
        if (!path.startsWith(root)) return 0
        val relative = path.removePrefix(root)
        return seatPaths.matchEntire(relative)?.groupValues?.get(1)?.toInt()
            ?: if (firstPaths.matches(relative)) 1 else 0
    }

    private fun rowAt(rows: JSONArray, index: Int) = rows.getJSONArray(index).getJSONArray(0)
    private fun hashAt(rows: JSONArray, seq: Int) = if (seq == 0) "" else rows.getJSONArray(seq - 1).getString(1)
    private fun entry(hash: String, row: JSONArray): JSONArray {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(packetJson(JSONArray().put(hash).put(row)).encodeToByteArray()).hex()
        return JSONArray().put(row).put(digest)
    }

    private fun domain(writer: Int) = "zigs/wallet-exchange/v1/mainnet/$group/$writer"
    private fun packetJson(array: JSONArray) = array.toString().replace("\\/", "/")
    private fun JSONArray.textAt(index: Int) = opt(index) as? String ?: throw IllegalArgumentException()
    private fun validField(field: String) = fieldName.matches(field) && field !in reservedFields

    private data class Update(val start: Int, val rows: JSONArray, val ack: Int)

    companion object {
        const val storage = "pairedWalletOperations"
        const val maxPacket = 24_000_000
        private const val maxRowsLength = 6_000_000
        private const val maxRows = 128
        private val fieldName = Regex("[A-Za-z][A-Za-z0-9_]{0,63}")
        private val reservedFields = setOf("constructor", "prototype")
        private val operations = setOf("set", "update")
        private const val sessions = "(?:sessions/[a-f0-9]{20}|solsessions/[a-f0-9]{32})"
        private val seatPaths = Regex("(?:(?:p2sh|sweep|solprove)|$sessions/(?:commits|shares))/([12])")
        private val firstPaths = Regex("(?:$sessions|sweep/(?:proposal|sent))")
    }
}
