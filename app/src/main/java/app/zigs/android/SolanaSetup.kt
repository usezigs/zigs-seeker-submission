package app.zigs.android

import org.json.JSONObject

internal data class PublicSolanaIdentity(
    val groupKey: String,
    val address: String,
    val usdcAddress: String,
    val feeAddress: String,
)

internal data class SolanaSetupState(
    val status: String,
    val action: String? = null,
    val identity: PublicSolanaIdentity? = null,
    val privateIdentity: PrivateSolanaIdentity? = null,
)

internal enum class SolanaSetupMode(val label: String, val network: WalletNetwork, val storage: String) {
    Public("mainnet-plain", WalletNetwork.Mainnet, "publicSolana"),
    PrivateMainnet("mainnet-private", WalletNetwork.Mainnet, "privateSolana"),
    PrivateDevnet("devnet", WalletNetwork.Testnet, "privateSolana");

    val isPrivate get() = this != Public
    val title get() = if (isPrivate) "Private Solana" else "Public Solana"
    val networkLabel get() = if (network == WalletNetwork.Mainnet) "Solana Mainnet" else "Solana Devnet"

    fun config(): JSONObject = if (isPrivate) SolanaEngine.document("privateConfig",
        if (network == WalletNetwork.Mainnet) "mainnet" else "devnet") else SolanaEngine.document("publicConfig")

    companion object {
        fun privateMode(network: WalletNetwork) = if (network == WalletNetwork.Mainnet) PrivateMainnet else PrivateDevnet
        fun fromLabel(label: String?) = entries.firstOrNull { it.label == label }
    }
}

private val publicKeyPattern = Regex("[a-f0-9]{64}")

internal class SolanaSetup(private val device: SharedWallet, private val mode: SolanaSetupMode = SolanaSetupMode.Public) {
    private val config by lazy { mode.config() }
    private val label get() = mode.label
    private val program get() = config.getString("program")
    private val seat get() = device.index
    private val seats = device.rules.seats
    private val others get() = seats.filter { it != seat }
    private val local get() = device.local.optJSONObject(mode.storage) ?: JSONObject()
    private val lease = randomBytes(32).hex()

    suspend fun startWebsiteWallet(records: WalletRecords): Boolean {
        if (mode != SolanaSetupMode.Public || device.websiteOrigin == null || seat != 1 ||
            records.hasDocument("solstart/1") || local.text("stopped") != null || !confirmed(records)) return false
        enable(records)
        return true
    }

    suspend fun enable(records: WalletRecords) {
        require(confirmed(records)) { "Verify the shared Zcash wallet on all devices first." }
        require(local.text("stopped") == null && solanaStop(records, seats) == null) { "Solana setup has stopped." }
        val start = records.read("solstart/1", 1)
        require(!otherMode(start)) { "This wallet already uses a different Solana mode." }
        if (start == null) {
            require(seat == 1 && !records.hasDocument("solstart/1")) { "Device 1 must start Solana setup." }
            require(device.acquireSetup("solstart/1", 60_000, lease)) { "Another copy is starting Solana setup." }
            val current = device.records()
            require(confirmed(current) && !otherMode(current.read("solstart/1", 1))) {
                "The wallet changed before Solana setup started."
            }
            if (!current.hasDocument("solstart/1")) {
                save("enabled" to true, "cluster" to label)
                device.writeSigned("solstart/1", doc("cluster" to label, "at" to nowMillis()))
            } else {
                require(current.read("solstart/1", 1)?.text("cluster") == label) {
                    "The Solana setup record could not be verified."
                }
            }
        }
        if (local.opt("enabled") != true) save("enabled" to true, "cluster" to label)
    }

    suspend fun advance(records: WalletRecords): SolanaSetupState {
        if (!confirmed(records)) return SolanaSetupState("Verify the shared Zcash wallet on all devices first.")
        val start = records.read("solstart/1", 1)
        if (otherMode(start)) return SolanaSetupState("This wallet uses a different Solana mode.")
        val stopped = local.text("stopped")
        if (stopped != null) {
            if (start != null && records.read("solabort/$seat", seat) == null) {
                device.writeSigned("solabort/$seat", doc("reason" to stopped, "at" to nowMillis()))
            }
            return SolanaSetupState(stopped)
        }
        val remote = solanaStop(records, seats)
        if (remote != null) return SolanaSetupState("Device $remote stopped this Solana wallet.")
        if (start == null) return awaitingStart(records)
        if (local.opt("enabled") != true) return SolanaSetupState("${mode.title} setup has started.", "Join Solana setup")
        return prepare(records)
    }

    private fun awaitingStart(records: WalletRecords): SolanaSetupState {
        if (records.hasDocument("solstart/1")) return SolanaSetupState("The Solana setup record could not be verified.")
        if (seat != 1) return SolanaSetupState("Only device 1 can start Solana setup.")
        val scope = if (mode.isPrivate) "private" else "public"
        return SolanaSetupState("Set up a $scope Solana address for this wallet.", "Add $scope Solana")
    }

    private suspend fun prepare(records: WalletRecords): SolanaSetupState {
        if (local.has("keyPackage")) return complete(records)
        val roundOne = seats.mapNotNull { n -> records.read("soldkg1/$n", n)?.let { n to it } }.toMap()
        val own = roundOne[seat]
        if (own == null) {
            if (records.hasDocument("soldkg1/$seat")) {
                return SolanaSetupState("This device’s published Solana setup record could not be verified.")
            }
            publishRoundOne()
            return SolanaSetupState("Publishing this device’s Solana setup record.")
        }
        if (!local.has("r1package")) return SolanaSetupState("This device’s Solana setup material is missing.")
        if (!matchesRoundOne(own)) return stop("Another copy of this device published different Solana setup keys.")
        if (roundOne.size < seats.count()) return SolanaSetupState("Waiting for all devices to join Solana setup.")
        return exchange(records, roundOne)
    }

    private suspend fun publishRoundOne() {
        if (!device.acquireSetup("soldkg1/$seat", 60_000, lease)) return
        val latest = device.records()
        if (latest.hasDocument("soldkg1/$seat") || latest.read("solstart/1", 1)?.text("cluster") != label) return
        if (!local.has("r1secret")) {
            val made = SolanaEngine.document("sol_dkg1", seat, device.rules.devices, device.rules.approvals)
            save("r1secret" to made.getJSONObject("secret"), "r1package" to made.getJSONObject("package"),
                "part" to randomBytes(32).hex())
        }
        val commit = SolanaEngine.call("sol_commit", device.group, seat, device.local.getString("boxPk"),
            label, local.getString("part"))
        device.writeSigned("soldkg1/$seat", doc("package" to local.getJSONObject("r1package"),
            "commit" to commit, "at" to nowMillis()))
    }

    private fun matchesRoundOne(own: JSONObject): Boolean {
        fun payload(value: JSONObject) = RustEngine.call("docPayload", device.group, "soldkg1/$seat", seat,
            doc("package" to value).toString())
        val published = own.optJSONObject("package") ?: return false
        return payload(published) == payload(local.getJSONObject("r1package"))
    }

    private suspend fun exchange(records: WalletRecords, first: Map<Int, JSONObject>): SolanaSetupState {
        val combined = JSONObject()
        first.forEach { (n, fields) ->
            combined.put("$n", doc("package" to fields.getJSONObject("package"), "commit" to fields.getString("commit")))
        }
        val echo = SolanaEngine.call("sol_echo", device.group, device.local.getString("confirmed"), label, combined.toString())
        if (!local.has("r2secret")) createRoundTwo(records, first, echo)
        if (local.text("echo") != echo) return stop("The Solana setup records changed during key exchange.")
        val pending = others.filter { records.read("soldkg2/$seat-$it", seat) == null }
        if (pending.isNotEmpty()) {
            pending.forEach { to ->
                val sealed = local.getJSONObject("outgoing").getString("$to")
                device.writeSigned("soldkg2/$seat-$to", doc("sealed" to sealed, "echo" to echo, "at" to nowMillis()))
            }
            return SolanaSetupState("Sharing encrypted Solana setup records.")
        }
        val incoming = others.mapNotNull { from -> records.read("soldkg2/$from-$seat", from)?.let { from to it } }
        if (incoming.size < others.size) return SolanaSetupState("Waiting for the other devices’ encrypted setup records.")
        return finalizeShare(records, combined, incoming.toMap(), echo)
    }

    private fun createRoundTwo(records: WalletRecords, first: Map<Int, JSONObject>, echo: String) {
        val packages = JSONObject()
        others.forEach { packages.put("$it", first.getValue(it).getJSONObject("package")) }
        val made = SolanaEngine.document("sol_dkg2", local.getJSONObject("r1secret").toString(), packages.toString())
        val outgoing = JSONObject()
        others.forEach { to ->
            val message = doc("package" to made.getJSONObject("outgoing").getJSONObject("$to"), "r" to local.getString("part"))
            outgoing.put("$to", RustEngine.call("boxSeal", device.local.getString("boxSk"),
                boxKey(records, to), boxContext(seat, to), message.toString()))
        }
        save("r2secret" to made.getJSONObject("secret"), "echo" to echo, "outgoing" to outgoing, "r1secret" to null)
    }

    private fun finalizeShare(records: WalletRecords, first: JSONObject, incoming: Map<Int, JSONObject>,
        echo: String): SolanaSetupState {
        val made = try {
            deriveShare(records, first, incoming, echo)
        } catch (_: EngineError) {
            return stop("The devices’ Solana setup records could not be verified.")
        } catch (_: org.json.JSONException) {
            return stop("A device sent an unreadable Solana setup record.")
        }
        save("keyPackage" to made.getJSONObject("key_package"), "publicKeyPackage" to made.getJSONObject("public_key_package"),
            "groupKey" to made.getString("group_key"), "solSeed" to made.getString("sol_seed"),
            "feeSeed" to if (device.rules.approvals == 1) randomBytes(32).hex() else null,
            "r2secret" to null, "r1package" to null,
            "part" to null, "outgoing" to null, "echo" to null)
        return SolanaSetupState("Solana key generated. Waiting for the devices to agree on the address.")
    }

    private fun deriveShare(records: WalletRecords, first: JSONObject, incoming: Map<Int, JSONObject>,
        echo: String): JSONObject {
        val packages = JSONObject()
        val echoes = JSONObject()
        val parts = doc("$seat" to doc("r" to local.getString("part"), "boxPk" to boxKey(records, seat)))
        incoming.forEach { (from, fields) ->
            val key = boxKey(records, from)
            val message = RustEngine.document("boxOpen", device.local.getString("boxSk"), key,
                boxContext(from, seat), fields.getString("sealed"))
            packages.put("$from", message.getJSONObject("package"))
            echoes.put("$from", fields.getString("echo"))
            parts.put("$from", doc("r" to message.getString("r"), "boxPk" to key))
        }
        val context = doc("walletId" to device.group, "safety" to device.local.getString("confirmed"),
            "cluster" to label, "seat" to seat, "echo" to echo, "peerEchoes" to echoes, "parts" to parts)
        return SolanaEngine.document("sol_dkg3", local.getJSONObject("r2secret").toString(), first.toString(),
            packages.toString(), context.toString())
    }

    private suspend fun complete(records: WalletRecords): SolanaSetupState {
        val ownDone = records.read("soldone/$seat", seat)
        if (ownDone == null) {
            val fields = if (mode.isPrivate) privateSolanaFields(local, seat, device.rules, mode)
                else doc("groupKey" to local.getString("groupKey"))
            fields.put("publicKeyPackage", local.getJSONObject("publicKeyPackage").toString())
                .put("cluster", label).put("program", program).put("at", nowMillis())
            device.writeSigned("soldone/$seat", fields)
            return SolanaSetupState("Publishing this device’s Solana public keys.")
        }
        val done = seats.mapNotNull { records.read("soldone/$it", it) }
        if (done.size != seats.count()) return SolanaSetupState("Waiting for all devices to publish their Solana public keys.")
        return agree(records)
    }

    private suspend fun agree(records: WalletRecords): SolanaSetupState {
        return try {
            if (mode.isPrivate) {
                val keys = verifiedPrivateSolanaKeys(local, seat, device.rules, records, mode)
                checkFee(records, keys.feeKey, SolanaSetupState("Private Solana address ready", privateIdentity = keys.identity))
            } else {
                val keys = verifiedSolanaKeys(local, seat, device.rules, records)
                checkFee(records, keys.feeKey, SolanaSetupState("Public Solana address ready", identity = keys.identity))
            }
        } catch (_: EngineError) {
            stop("The Solana signing share could not be verified.")
        } catch (error: WalletFlowError) {
            stop(error.message.orEmpty())
        }
    }

    private suspend fun checkFee(records: WalletRecords, key: String, ready: SolanaSetupState): SolanaSetupState {
        val publishedFee = records.read("solfee/$seat", seat)
        if (publishedFee == null) {
            device.writeSigned("solfee/$seat", doc("key" to key, "cluster" to label, "at" to nowMillis()))
            return SolanaSetupState("Publishing this device’s Solana fee address.")
        }
        if (publishedFee.text("cluster") != label || publishedFee.text("key") != key) {
            return stop("This device’s published Solana fee address did not match.")
        }
        return ready
    }

    private fun confirmed(records: WalletRecords): Boolean {
        if (device.rules.network != mode.network || !device.local.has("checkedWallet")) return false
        val number = device.local.text("confirmed") ?: return false
        val confirmedNetwork = records.root?.let { it.text("network") ?: WalletNetwork.Testnet.wire }
        return confirmedNetwork == mode.network.wire && seats.all {
            records.read("confirm/$it", it)?.text("number") == number &&
                records.read("verify/$it", it)?.opt("ok") == true
        }
    }

    private fun otherMode(start: JSONObject?): Boolean {
        val alternate = if (mode.isPrivate) SolanaSetupMode.Public.storage else SolanaSetupMode.PrivateMainnet.storage
        return device.local.optJSONObject(alternate)?.opt("enabled") == true ||
            local.text("cluster")?.let { it != label } == true ||
            (start != null && start.text("cluster") != label)
    }

    private fun boxKey(records: WalletRecords, n: Int): String =
        records.seat(n)?.text("boxPk") ?: throw WalletFlowError("A Solana setup device could not be verified.")

    private fun boxContext(from: Int, to: Int) = "${device.group}:sol:$from->$to"

    private fun stop(message: String): SolanaSetupState {
        save("stopped" to message)
        return SolanaSetupState(message)
    }

    private fun save(vararg fields: Pair<String, Any?>) {
        val next = local.copyDoc()
        fields.forEach { (name, value) -> if (value == null) next.remove(name) else next.put(name, value) }
        device.saveLocal(mode.storage to next)
    }
}

internal data class VerifiedSolanaKeys(
    val identity: PublicSolanaIdentity, val feeKey: String, val label: String,
    val privateNullifierKey: String? = null,
) {
    fun matchesFee(fields: JSONObject?): Boolean = fields?.text("cluster") == label && fields?.text("key") == feeKey
}

internal val WalletNetwork.solanaCluster get() = if (this == WalletNetwork.Mainnet) "mainnet" else "devnet"

internal fun verifiedSharedSolanaKeys(material: JSONObject, seat: Int, rules: WalletRules,
    records: WalletRecords): VerifiedSolanaKeys {
    val mode = SolanaSetupMode.privateMode(rules.network)
    val private = verifiedPrivateSolanaKeys(material, seat, rules, records, mode)
    val fields = privateSolanaFields(material, seat, rules, mode)
    val address = SolanaEngine.document("publicAddress", material.getJSONObject("keyPackage").toString(),
        material.getJSONObject("publicKeyPackage").toString(), seat, rules.devices, rules.approvals, rules.network.solanaCluster)
    require(address.getString("groupKey") == fields.getString("groupKey")) { "The Solana wallet keys did not match." }
    return VerifiedSolanaKeys(PublicSolanaIdentity(address.getString("groupKey"), address.getString("address"),
        address.getString("usdcAddress"), private.identity.feeAddress), private.feeKey, mode.label, fields.getString("pdaNullifierPk"))
}

internal fun verifiedSolanaKeys(
    material: JSONObject, seat: Int, rules: WalletRules, records: WalletRecords,
): VerifiedSolanaKeys {
    val config = SolanaEngine.document("publicConfig")
    val label = config.getString("label")
    if (rules.network != WalletNetwork.Mainnet || records.read("solstart/1", 1)?.text("cluster") != label ||
        material.has("stopped") || solanaStop(records, rules.seats) != null) {
        throw WalletFlowError("The wallet’s public Solana setup could not be verified.")
    }
    val pack = material.getJSONObject("publicKeyPackage").toString()
    val group = material.getString("groupKey")
    val poolFields = setOf("pda", "pdaNullifierPk", "pdaOwnerHash", "pdaAddress", "nullifierPk", "viewingPk")
    val agreed = publicKeyPattern.matches(group) && rules.seats.all { n ->
        val published = records.read("soldone/$n", n) ?: return@all false
        val publishedPack = published.text("publicKeyPackage") ?: return@all false
        published.text("groupKey") == group && published.text("cluster") == label &&
            published.text("program") == config.getString("program") && poolFields.none(published::has) &&
            SolanaEngine.call("samePublicPackage", pack, publishedPack) == "true"
    }
    if (!agreed) throw WalletFlowError("The devices’ Solana public keys could not be verified.")
    val secret = material.getJSONObject("keyPackage").toString()
    val checked = SolanaEngine.document("publicAddress", secret, pack, seat, rules.devices, rules.approvals)
    if (checked.getString("groupKey") != group) throw WalletFlowError("The Solana wallet keys did not match.")
    val feeKey = solanaDeviceFeeKey(material).getString("public")
    val identity = PublicSolanaIdentity(group, checked.getString("address"), checked.getString("usdcAddress"),
        SolanaEngine.call("addressFromKey", feeKey))
    return VerifiedSolanaKeys(identity, feeKey, label)
}

internal fun solanaStop(records: WalletRecords, seats: IntRange): Int? =
    seats.firstOrNull { !records.read("solabort/$it", it)?.text("reason").isNullOrBlank() }

internal fun solanaDeviceFeeKey(material: JSONObject): JSONObject = SolanaEngine.document("sol_fee_key",
    material.getJSONObject("keyPackage").toString(), material.text("feeSeed"))
