package app.zigs.android

import org.json.JSONArray
import org.json.JSONObject

internal data class FileSetupInvite(val group: String, val secret: String, val creator: String)

internal data class FileSetupProgress(
    val seat: Int, val local: Int, val received: Int, val acknowledged: Int, val canExport: Boolean,
    val solana: SolanaSetupState? = null, val restored: Boolean = false,
)

internal class FileWalletSetup(private val device: SharedWallet) {
    private val group = device.group
    private val secret = device.groupSecret
    private val root = "groups/$group"
    private val seat get() = device.index
    private val peer get() = 3 - seat
    private val stored get() = device.local.getJSONObject(storage)
    private val zcash = WalletSetup(device) { birthday }
    private val solana = SolanaSetup(device, SolanaSetupMode.PrivateMainnet)

    init {
        require(device.rules == rules && seat in 1..2) { "Two-phone setup uses two Mainnet signing devices." }
    }

    fun progress(): FileSetupProgress {
        val state = stored
        val own = state.getJSONArray("own")
        val local = own.length()
        val received = state.getJSONArray("peer").length()
        return FileSetupProgress(seat, local, received, state.getInt("ack"),
            !state.optBoolean("paused") && (0 until local).any { entry(own, it).first == "$root/seats/$seat" },
            restored = state.optBoolean("paused"))
    }

    fun confirm(shown: String) = zcash.confirm(shown, device.records())

    suspend fun advance(): Pair<SetupState, FileSetupProgress> {
        require(!stored.optBoolean("paused")) { "This recovery file is open for viewing." }
        repeat(24) {
            val before = progress().local
            val step = zcash.advance(device.records())
            val sol = if (step.wallet == null) null else advanceSolana()
            val current = progress().copy(solana = sol)
            if (current.local == before) return step to current
        }
        throw WalletFlowError("Two-phone setup did not settle. Reopen this wallet and try again.")
    }

    private suspend fun advanceSolana(): SolanaSetupState {
        val records = device.records()
        val status = solana.advance(records)
        if (status.action == null) return status
        solana.enable(records)
        return solana.advance(device.records())
    }

    fun snapshot(): Map<String, JSONObject> = encryptedSnapshot().map { (path, data) ->
        relative(path) to open(path, data)
    }.toMap()

    private fun encryptedSnapshot(state: JSONObject = stored): Map<String, JSONObject> = buildMap {
        for (history in listOf(state.getJSONArray("own"), state.getJSONArray("peer"))) {
            for (index in 0 until history.length()) {
                val (path, data) = entry(history, index)
                put(path, data)
            }
        }
    }

    fun restoredState(): Pair<SetupState, FileSetupProgress> {
        require(stored.optBoolean("paused"))
        val records = device.records()
        val wallet = records.read("meta/wallet", 1) ?: throw WalletFlowError("The saved wallet could not be verified.")
        val mode = SolanaSetupMode.PrivateMainnet
        val solanaView = device.local.optJSONObject(mode.storage)?.let { material ->
            val identity = verifiedPrivateSolanaKeys(material, seat, rules, records, mode).identity
            SolanaSetupState("Verified receiving address", privateIdentity = identity)
        }
        return SetupState("Verified receiving address", wallet = wallet, joined = 2) to progress().copy(solana = solanaView)
    }

    fun operatingPeerKey(): String {
        val pinned = stored.text("peerKey")
        require(!stored.optBoolean("paused") && pinned != null && pinned == device.pins.text("$peer") &&
            !device.local.text("checkedWallet").isNullOrEmpty()) { "Open an original verified signing device to exchange wallet updates." }
        val records = WalletRecords(group, snapshot(), device.pins, rules.seats)
        require(records.read("meta/wallet", 1) != null && rules.seats.all { writer ->
            records.read("verify/$writer", writer)?.opt("ok") == true && records.read("soldone/$writer", writer) != null
        }) { "Finish verifying the wallet on both devices first." }
        return pinned
    }

    fun canWrite(relative: String): Boolean = !stored.optBoolean("paused") && owner(full(relative)) == seat

    fun write(relative: String, fields: JSONObject, merge: Boolean = false) {
        require(canWrite(relative)) { "This record cannot be written in two-phone setup." }
        val path = full(relative)
        val state = stored.copyDoc()
        val own = state.getJSONArray("own")
        val previous = (own.length() - 1 downTo 0).firstNotNullOfOrNull { index ->
            val (here, data) = entry(own, index)
            data.takeIf { here == path }
        }
        require(!merge || previous != null)
        val sealed = if (merge) checkNotNull(previous).copyDoc() else JSONObject()
        fields.keys().forEach { field ->
            val value = JSONArray().put(fields.get(field)).toString().drop(1).dropLast(1)
            sealed.put(field, RustEngine.call("secretSeal", secret, "$path\n$field", value))
        }
        own.put(JSONArray().put(path).put(sealed))
        require(own.length() <= maxEntries && statementJson(own).length <= maxLog) { "This setup history is full." }
        device.saveLocal(storage to state)
    }

    fun exportPacket(): String {
        require(progress().canExport) { "Wait until this signing device joins the setup." }
        val state = stored
        val payload = statement(device.local.getString("signPk"), state.getJSONArray("own"),
            state.getJSONArray("peer").length())
        val proof = SeatSigner.signText("${domain(seat)}\n$payload", device.local.getString("signSk"))
        return RustEngine.call("secretSeal", secret, domain(seat), JSONArray().put(payload).put(proof).toString())
    }

    fun pairingForBackup(solana: Boolean): JSONObject {
        val state = stored
        val peerProof = state.optJSONArray("peerProof")
            ?: throw WalletFlowError("Import the other device’s latest setup file before saving recovery.")
        val own = state.getJSONArray("own")
        val payload = statement(device.local.getString("signPk"), own, state.getJSONArray("peer").length())
        val signature = SeatSigner.signText("${domain(seat)}\n$payload", device.local.getString("signSk"))
        val pairing = doc("local" to JSONArray().put(payload).put(signature), "peer" to peerProof)
        verifiedRecovery(pairing, solana)
        return pairing
    }

    fun verifiedRecovery(pairing: JSONObject, solana: Boolean): JSONObject = try {
        val own = checkProof(seat, pairing.getJSONArray("local"))
        val other = checkProof(peer, pairing.getJSONArray("peer"))
        require(own.key == device.local.text("signPk") && own.key != other.key && other.canonical &&
            own.ack == other.rows.length() && other.ack <= own.rows.length())
        val next = enroll(if (seat == 2) other.key else "").put("own", own.rows).put("peer", other.rows)
            .put("peerKey", other.key).put("peerProof", other.signed).put("ack", other.ack).put("paused", true)
        val pins = doc("$seat" to own.key, "$peer" to other.key)
        val records = WalletRecords(group, encryptedSnapshot(next).map { (path, data) ->
            relative(path) to open(path, data)
        }.toMap(), pins, rules.seats)
        require(records.read("meta/wallet", 1) != null)
        for (writer in rules.seats) {
            require(records.seat(writer) != null && records.read("done/$writer", writer) != null &&
                records.read("confirm/$writer", writer) != null && records.read("verify/$writer", writer)?.opt("ok") == true &&
                (!solana || records.read("soldone/$writer", writer) != null))
        }
        next
    } catch (_: Exception) {
        throw WalletFlowError("The signed pairing history could not be verified. Import both devices’ latest files and try again.")
    }

    fun importPacket(packet: String): Int {
        require(packet.isNotEmpty() && packet.length <= maxPacket) { "This setup file is too large or empty." }
        val before = stored
        require(!before.optBoolean("paused")) { "Reopen an enrolled device to exchange setup files." }
        val proof = try {
            val sealed = RustEngine.call("secretOpen", secret, domain(peer), packet)
            checkProof(peer, JSONArray(sealed)).also { require(it.ack <= before.getJSONArray("own").length()) }
        } catch (_: Exception) {
            throw WalletFlowError("This file could not be authenticated for the other device in this wallet.")
        }
        require(proof.key != device.local.text("signPk") &&
            (before.text("creator").isNullOrEmpty() || before.text("creator") == proof.key) &&
            (before.text("peerKey").isNullOrEmpty() || before.text("peerKey") == proof.key)) {
            "This file came from a different device. Check the private invitation."
        }
        val previous = before.getJSONArray("peer")
        val common = minOf(previous.length(), proof.rows.length())
        require((0 until common).all { sameEntry(previous, proof.rows, it) }) {
            "The setup histories disagree. Compare the devices before continuing."
        }
        val next = before.copyDoc().put("peerKey", proof.key).put("ack", maxOf(before.getInt("ack"), proof.ack))
        val added = proof.rows.length() - common
        if (added > 0) {
            next.put("peer", proof.rows)
            next.remove("peerProof")
        }
        if (proof.rows.length() == next.getJSONArray("peer").length() && proof.canonical &&
            proof.ack >= (next.optJSONArray("peerProof")?.let { checkProofAck(it) } ?: 0)) {
            next.put("peerProof", proof.signed)
        }
        device.saveLocal(storage to next)
        return added
    }

    private fun checkProof(signer: Int, signed: JSONArray): Proof {
        require(signed.length() == 2)
        val raw = text(signed, 0).also { require(it.length <= maxPacket) }
        val signature = text(signed, 1)
        val payload = JSONArray(raw)
        require(payload.length() == 3)
        val pk = text(payload, 0)
        require(seatKey.matches(pk) && SeatSigner.verifyText("${domain(signer)}\n$raw", signature, pk))
        val rows = payload.getJSONArray(1)
        val ack = payload.opt(2) as? Int ?: throw IllegalArgumentException()
        require(ack in 0..maxEntries && rows.length() in 1..maxEntries && statementJson(rows).length <= maxLog)
        var rootSeen = false
        var seatSeen = false
        repeat(rows.length()) { index ->
            val (path, data) = entry(rows, index)
            require(owner(path) == signer && data.length() > 0)
            val opened = open(path, data)
            if (path == root) {
                require(WalletRules.from(opened) == rules)
                rootSeen = true
            }
            if (path == "$root/seats/$signer") {
                require(opened.text("signPk") == pk)
                seatSeen = true
            }
        }
        require(seatSeen && (signer != 1 || rootSeen))
        return Proof(pk, rows, ack, signed, raw == statement(pk, rows, ack))
    }

    private fun checkProofAck(signed: JSONArray): Int = JSONArray(signed.getString(0)).getInt(2)

    private fun entry(rows: JSONArray, index: Int): Pair<String, JSONObject> {
        val row = rows.getJSONArray(index)
        require(row.length() == 2)
        return text(row, 0) to row.getJSONObject(1)
    }

    private fun open(path: String, data: JSONObject): JSONObject = JSONObject().apply {
        data.keys().forEach { field ->
            val sealed = data.text(field)
            require(fieldName.matches(field) && field !in setOf("constructor", "prototype") && !sealed.isNullOrEmpty())
            val opened = JSONArray("[${RustEngine.call("secretOpen", secret, "$path\n$field", sealed)}]")
            require(opened.length() == 1)
            put(field, opened.get(0))
        }
    }

    private fun sameEntry(a: JSONArray, b: JSONArray, index: Int): Boolean {
        val (leftPath, left) = entry(a, index)
        val (rightPath, right) = entry(b, index)
        return leftPath == rightPath && left.toString() == right.toString()
    }

    private fun owner(path: String): Int {
        if (path == root) return 1
        if (!path.startsWith("$root/")) return 0
        val relative = relative(path)
        if (relative == "meta/wallet" || relative == "solstart/1") return 1
        return seatPath.matchEntire(relative)?.groupValues?.get(1)?.toInt()
            ?: pairPath.matchEntire(relative)?.groupValues?.get(1)?.toInt() ?: 0
    }

    private fun full(relative: String) = if (relative.isEmpty()) root else "$root/$relative"
    private fun relative(path: String) = path.removePrefix(root).removePrefix("/")
    private fun domain(signer: Int) = "zigs/file-setup/v1/mainnet/2-of-2/$group/$signer"
    private fun statement(key: String, rows: JSONArray, ack: Int) = statementJson(JSONArray().put(key).put(rows).put(ack))
    private fun statementJson(value: JSONArray) = value.toString().replace("\\/", "/")
    private fun text(array: JSONArray, index: Int) = array.opt(index) as? String ?: throw IllegalArgumentException()

    private data class Proof(val key: String, val rows: JSONArray, val ack: Int, val signed: JSONArray, val canonical: Boolean)

    companion object {
        const val storage = "fileSetup"
        const val birthday = 3_428_143L
        const val maxPacket = 2_000_000
        private const val maxLog = 900_000
        private const val maxEntries = 512
        val rules = WalletRules(2, 2, WalletNetwork.Mainnet)
        private val seatKey = Regex("[a-f0-9]{64}")
        private val fieldName = Regex("[A-Za-z][A-Za-z0-9_]{0,63}")
        private val seatPath = Regex("(?:seats|confirm|verify|done|abort|setupstatus|dkg1|soldkg1|soldone|solabort|solfee)/([12])")
        private val pairPath = Regex("(?:dkg2|soldkg2)/([12])-[12]")
        private val invitation = Regex("(?:https://[^#\\s]+|zigs://join)?#([a-f0-9]{20})\\.([A-Za-z0-9_-]{43})!file1\\.([a-f0-9]{64})")

        fun enroll(creator: String = "") = doc("creator" to creator, "own" to JSONArray(),
            "peer" to JSONArray(), "peerKey" to "", "ack" to 0)

        fun invitation(group: String, secret: String, creator: String): String =
            "${WalletNetwork.defaultRelay}openglass-dist/file-setup.html#$group.$secret!file1.$creator"

        fun parseInvitation(raw: String): FileSetupInvite {
            val match = invitation.matchEntire(raw.trim()) ?: throw WalletFlowError("Paste one complete two-phone setup invitation.")
            val (group, secret, creator) = match.destructured
            require(RelayAuth.namespace(RelayAuth.credential(secret)) == group) { "The setup invitation does not match this wallet." }
            return FileSetupInvite(group, secret, creator)
        }
    }
}
