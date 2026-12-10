package app.zigs.android

import org.json.JSONObject

internal data class SetupState(
    val title: String,
    val number: String? = null,
    val canConfirm: Boolean = false,
    val wallet: JSONObject? = null,
    val joined: Int = 0,
)

internal class WalletSetup(
    private val device: SharedWallet,
    private val latestHeight: suspend () -> Long,
) {
    private val index get() = device.index
    private val rule = device.rules
    private val others get() = rule.seats.filter { it != index }
    private val group = device.group
    private val local get() = device.local

    suspend fun advance(records: WalletRecords): SetupState {
        val root = records.root
        if (root == null) {
            if (device.creating) createRoot()
            return SetupState("Waiting for the shared wallet")
        }
        checkWalletType(root)
        updateWalletName(root)
        val seats = rule.seats.mapNotNull { seat -> records.seat(seat)?.let { seat to it } }.toMap()
        val existing = seats[index]
        if (index == 0 || (index > 1 && existing != null && existing.text("signPk") != local.text("signPk") &&
                !device.pins.has("$index") && !local.has("confirmed"))) {
            takeAvailableSeat(seats)
            return SetupState("Joining as a signing device", joined = seats.size)
        }
        if (existing == null) takeSeat(index) else pinSeats(seats)
        if (!seats.containsKey(index)) return SetupState("Joining as a signing device", joined = seats.size)
        if (seats.size < rule.devices) return SetupState("Waiting for devices to join", joined = seats.size)
        val number = safetyNumber(seats)
        checkSafety(records, number)
        if (local.text("confirmed") != number) return SetupState(
            if (rule.devices == 1) "Verify this device" else "Compare safety numbers", number, true, joined = seats.size)
        if (!allConfirmed(records, number)) return SetupState("Waiting for confirmations", number, joined = seats.size)
        return complete(recordRounds(records), seats, records, number).copy(joined = seats.size)
    }

    fun confirm(shown: String, records: WalletRecords) {
        checkWalletType(records.root ?: throw WalletFlowError("Wait for the wallet details."))
        val seats = rule.seats.associateWith {
            records.seat(it) ?: throw WalletFlowError("Every device must join before you compare safety numbers.")
        }
        val current = safetyNumber(seats)
        checkSafety(records, current)
        require(current == shown) { "The safety number changed. Compare it again." }
        device.saveLocal("confirmed" to current)
    }

    private fun safetyNumber(seats: Map<Int, JSONObject>): String {
        require(local.text("boxPk") == seats[index]?.text("boxPk")) { "This device's wallet key changed." }
        val keys = asObject(seats.mapValues { (_, seat) -> seat.getString("boxPk") })
        return RustEngine.call("safetyNumber", group, rule.approvals, rule.devices, rule.network.wire, keys.toString())
    }

    private suspend fun allConfirmed(records: WalletRecords, number: String): Boolean {
        if (records.read("confirm/$index", index) == null) device.writeSigned("confirm/$index", doc("number" to number))
        return rule.seats.all { records.read("confirm/$it", it)?.text("number") == number }
    }

    private fun checkWalletType(root: JSONObject) {
        require(WalletRules.from(root) == rule) { "The wallet's network or approval rule changed. Wallet setup is stopped." }
    }

    private fun updateWalletName(root: JSONObject) {
        val label = root.text("name")?.take(64) ?: "Shared wallet"
        if (label != device.walletName || device.creating) device.save("walletName" to label, "creating" to false)
    }

    private fun pinSeats(seats: Map<Int, JSONObject>) {
        val saved = device.pins
        val next = saved.copyDoc()
        for (seat in rule.seats) {
            val key = seats[seat]?.text("signPk")
            if (key == null && saved.has("$seat")) {
                throw WalletFlowError("A saved signer could not be verified.")
            }
            if (key == null) continue
            if (seat == index && key != local.text("signPk")) {
                throw WalletFlowError("This signer seat belongs to another device.")
            }
            next.put("$seat", key)
        }
        if (next.toString() != saved.toString()) device.save("pins" to next)
    }

    private fun checkSafety(records: WalletRecords, number: String) {
        for (seat in rule.seats) {
            if (records.read("abort/$seat", seat) != null) throw WalletFlowError("A signer stopped wallet setup.")
            val shown = records.read("confirm/$seat", seat)?.getString("number") ?: continue
            if (shown != number) throw WalletFlowError("The safety numbers differ. Wallet setup is stopped.")
        }
        if (local.has("confirmed") && local.text("confirmed") != number) {
            throw WalletFlowError("The confirmed safety number changed. Wallet setup is stopped.")
        }
    }

    private suspend fun createRoot() {
        device.writeSetupRecord("", device.newWalletRoot())
    }

    private suspend fun takeAvailableSeat(seats: Map<Int, JSONObject>) {
        val found = seats.entries.firstOrNull { it.value.text("signPk") == local.text("signPk") }?.key
        if (found != null) {
            device.save("seat" to found)
            return
        }
        val seat = (2..rule.devices).firstOrNull { it !in seats }
            ?: throw WalletFlowError("Every signing seat is taken. Restore from a recovery file to regain access.")
        takeSeat(seat)
    }

    private suspend fun takeSeat(seat: Int) {
        if (!device.acquireSetup("seats/$seat")) return
        val existing = device.records().seat(seat)
        if (existing != null) return
        if (index != seat) device.save("seat" to seat)
        device.writeSigned("seats/$index", doc("uid" to local.getString("uid"),
            "name" to local.getString("signerName"), "boxPk" to local.getString("boxPk"),
            "signPk" to local.getString("signPk"), "at" to nowMillis()))
    }

    private fun recordRounds(records: WalletRecords) = SetupRounds(
        rule.seats.mapNotNull { seat -> records.read("dkg1/$seat", seat)?.let { seat to it } }.toMap(),
        others.mapNotNull { seat -> records.read("dkg2/$seat-$index", seat)?.let { seat to it } }.toMap(),
        others.all { records.read("dkg2/$index-$it", index) != null },
    )

    private suspend fun complete(
        rounds: SetupRounds, seats: Map<Int, JSONObject>, records: WalletRecords, number: String,
    ): SetupState {
        when {
            local.has("keyPackage") -> return finishWallet(records)
            index !in rounds.first -> roundOne()
            rounds.first.size != rule.devices -> Unit
            !local.has("r2secret") || !rounds.sentSecond -> roundTwo(rounds, seats)
            rounds.second.size == others.size -> roundThree(rounds, seats)
        }
        return SetupState("Preparing the wallet", number)
    }

    private suspend fun roundOne() {
        if (!local.has("r1secret")) {
            val result = RustEngine.document("dkgPart1", index, rule.devices, rule.approvals)
            device.saveLocal("r1secret" to result.get("secret"), "r1package" to result.get("package"),
                "skPart" to randomBytes(32).hex())
        }
        val commit = RustEngine.call("skCommit", group, index, local.getString("boxPk"), local.getString("skPart"))
        device.writeSigned("dkg1/$index", doc("package" to local.get("r1package"), "commit" to commit, "at" to nowMillis()))
    }

    private suspend fun roundTwo(rounds: SetupRounds, seats: Map<Int, JSONObject>) {
        val echo = echo(rounds.first)
        if (!local.has("r2secret")) {
            val result = RustEngine.document("dkgPart2", local.get("r1secret").toString(),
                asObject(rounds.first.filterKeys { it != index }.mapValues { it.value.get("package") }).toString())
            val packages = result.getJSONObject("outgoing")
            val sealed = others.associateWith { to ->
                val payload = doc("package" to packages.get("$to"), "r" to local.getString("skPart"))
                RustEngine.call("boxSeal", local.getString("boxSk"), seats.getValue(to).getString("boxPk"),
                    "$group:$index->$to", payload.toString())
            }
            device.saveLocal("echo" to echo, "r2secret" to result.get("secret"),
                "sealedRows" to asObject(sealed), "r1secret" to null)
        }
        check(local.text("echo") == echo) { "The wallet setup changed. Create a new wallet." }
        for (seat in others) {
            val old = local.text("sealed").takeIf { others.size == 1 }
            val sealed = local.optJSONObject("sealedRows")?.text("$seat") ?: old
                ?: throw WalletFlowError("An outgoing setup record is missing.")
            device.writeSigned("dkg2/$index-$seat", doc("sealed" to sealed, "echo" to echo, "at" to nowMillis()))
        }
    }

    private fun roundThree(rounds: SetupRounds, seats: Map<Int, JSONObject>) {
        val echo = echo(rounds.first)
        if (local.text("echo") != echo || rounds.second.values.any { it.text("echo") != echo }) {
            throw WalletFlowError("Signers received different setup records. Create a new wallet.")
        }
        val opened = others.associateWith { seat ->
            RustEngine.document("boxOpen", local.getString("boxSk"), seats.getValue(seat).getString("boxPk"),
                "$group:$seat->$index", rounds.second.getValue(seat).getString("sealed"))
        }
        val parts = rule.seats.associateWith { seat ->
            val share = if (seat == index) local.getString("skPart") else opened.getValue(seat).getString("r")
            doc("r" to share, "commit" to rounds.first.getValue(seat).getString("commit"),
                "boxPk" to seats.getValue(seat).getString("boxPk"))
        }
        val secret = RustEngine.call("vaultSk", group, echo, asObject(parts).toString())
        val first = rounds.first.filterKeys { it != index }.mapValues { it.value.get("package") }
        val result = RustEngine.document("dkgPart3", local.get("r2secret").toString(), asObject(first).toString(),
            asObject(opened.mapValues { it.value.get("package") }).toString())
        device.saveLocal("keyPackage" to result.get("key_package"),
            "publicKeyPackage" to result.get("public_key_package"),
            "groupKey" to result.getString("group_key"), "vaultSk" to secret,
            "skPart" to null, "r2secret" to null, "sealed" to null, "sealedRows" to null,
            "echo" to null, "r1package" to null)
    }

    private fun echo(rounds: Map<Int, JSONObject>): String {
        val input = asObject(rounds.mapValues { (_, value) ->
            doc("package" to value.get("package"), "commit" to value.get("commit"))
        })
        return RustEngine.call("dkgEcho", group, input.toString())
    }

    private suspend fun finishWallet(records: WalletRecords): SetupState {
        val ownDone = records.read("done/$index", index)
        val done = rule.seats.mapNotNull { records.read("done/$it", it) }
        if (ownDone == null) {
            device.writeSigned("done/$index", doc("groupKey" to local.getString("groupKey"),
                "publicKeyPackage" to local.get("publicKeyPackage").toString(), "at" to nowMillis()))
            return SetupState("Publishing the wallet key")
        }
        if (done.size != rule.devices) return SetupState("Waiting for devices to prepare the wallet")
        require(done.all { it.text("groupKey") == local.text("groupKey") }) {
            "The devices derived different wallet keys. Wallet setup is stopped."
        }
        val wallet = records.read("meta/wallet", 1)
        if (wallet == null) {
            if (index == 1) publishWallet()
            return SetupState("Waiting for the wallet address")
        }
        verifyWallet(wallet, records)
        return if (rule.seats.all { records.read("verify/$it", it)?.opt("ok") == true }) {
            SetupState("Wallet ready", wallet = wallet)
        } else SetupState("Waiting for devices to check the address")
    }

    private suspend fun verifyWallet(wallet: JSONObject, records: WalletRecords) {
        require(wallet.text("network") == rule.network.wire)
        val latest = local.text("checkedWallet")
        val core = wallet.copyDoc().apply { remove("by"); remove("sig") }
        val payload = RustEngine.call("docPayload", group, "meta/wallet", 1, core.toString())
        if (latest != payload) {
            require(latest == null) { "The checked wallet address changed." }
            RustEngine.call("walletVerifyV2", core.toString(),
                local.get("publicKeyPackage").toString(), local.getString("vaultSk"))
            device.saveLocal("checkedWallet" to payload)
        }
        if (records.read("verify/$index", index) == null) {
            device.writeSigned("verify/$index", doc("ok" to true, "error" to null, "at" to nowMillis()))
        }
    }

    private suspend fun publishWallet() {
        val wallet = RustEngine.document("walletCreateV2", local.get("publicKeyPackage").toString(),
            rule.network.wire, local.getString("vaultSk"))
        wallet.put("birthday", latestHeight()).put("at", nowMillis())
        device.writeSigned("meta/wallet", wallet)
    }
}

private data class SetupRounds(
    val first: Map<Int, JSONObject>, val second: Map<Int, JSONObject>, val sentSecond: Boolean,
)

private fun asObject(fields: Map<Int, Any>): JSONObject = JSONObject().apply {
    fields.forEach { (seat, value) -> put("$seat", value) }
}
