package app.zigs.android

import okhttp3.OkHttpClient
import org.json.JSONObject

internal data class RecoveryExport(val content: String, val evidence: BackupEvidence? = null)

internal class RecoveryFile private constructor(
    val group: String, val seat: Int, val key: String, val walletName: String,
    val secret: JSONObject, val relayHint: String?, val networkHint: String?,
    private val solanaPart: JSONObject?,
    private val pairing: JSONObject?, private val receivingAddress: String?,
) {
    val paired: Boolean get() = pairing != null

    fun restorePaired(client: OkHttpClient): JSONObject {
        val rule = FileWalletSetup.rules
        val record = doc("group" to group, "key" to key, "seat" to seat, "creating" to false, "walletName" to walletName,
            "relayUrl" to WalletNetwork.defaultRelay, "password" to "", "pins" to JSONObject(),
            "rules" to rule.writeTo(JSONObject()),
            "local" to secret.copyDoc().put(FileWalletSetup.storage, FileWalletSetup.enroll()))
        val temp = SharedWallet({}, record, client, endpoint(WalletNetwork.defaultRelay))
        val files = checkNotNull(temp.fileSetup)
        val verified = files.verifiedRecovery(checkNotNull(pairing), solanaPart != null)
        temp.saveLocal(FileWalletSetup.storage to verified)
        val pins = checkSlot(temp.records(), rule)
        temp.save("pins" to pins)
        val records = temp.records()
        val bound = bind(records, rule)
        require(bound.wallet.text("address") == receivingAddress &&
            rule.seats.all { records.read("confirm/$it", it)?.text("number") == bound.local.text("confirmed") }) {
            "The signed pairing history names a different wallet."
        }
        val localPackage = bound.local.getJSONObject("publicKeyPackage").toString()
        val peerDone = checkNotNull(records.read("done/${3 - seat}", 3 - seat))
        val purpose = "recovery/paired-public-keys"
        require(peerDone.text("groupKey") == bound.local.text("groupKey") &&
            RustEngine.call("docPayload", group, purpose, seat, peerDone.get("publicKeyPackage").toString()) ==
            RustEngine.call("docPayload", group, purpose, seat, localPackage)) {
            "The signing devices recorded different wallet keys."
        }
        val local = bound.local.put(FileWalletSetup.storage, verified)
        local.put("checkedWallet", RustEngine.call("docPayload", group, "meta/wallet", 1,
            SeatSigner.fields(bound.wallet).toString()))
        return record.put("local", local).put("pins", pins)
    }

    fun checkSlot(records: WalletRecords, rules: WalletRules): JSONObject {
        require(seat in rules.seats) { "This file belongs to a different signing device." }
        val seats = rules.seats.associateWith {
            records.seat(it) ?: throw WalletFlowError("Wait for the wallet's verified devices and try again.")
        }
        val pins = JSONObject().apply { seats.forEach { (seat, doc) -> put("$seat", doc.getString("signPk")) } }
        return pins
    }

    fun bind(records: WalletRecords, rule: WalletRules): RecoverySeat {
        val signer = records.seat(seat) ?: throw WalletFlowError("The signing device is missing from this wallet.")
        val done = records.read("done/$seat", seat) ?: throw WalletFlowError("This device's published share is missing.")
        val wallet = records.read("meta/wallet", 1) ?: throw WalletFlowError("The verified wallet address is missing.")
        require(wallet.text("network") == rule.network.wire &&
            (networkHint == null || networkHint == rule.network.wire)) {
            "The wallet names a different network."
        }
        val packageText = done.get("publicKeyPackage").toString()
        val filePackage = secret.getJSONObject("publicKeyPackage")
        val prefix = "recovery/public-key-package"
        val actual = RustEngine.call("docPayload", group, prefix, seat, packageText)
        require(RustEngine.call("docPayload", group, prefix, seat, filePackage.toString()) == actual) {
            "The recovery file names a different set of public keys."
        }
        RustEngine.call("validateNativeShare", secret.get("keyPackage").toString(), packageText, seat, rule.approvals)
        RustEngine.call("walletVerifyV2", SeatSigner.fields(wallet).toString(), packageText, secret.getString("vaultSk"))
        verifyKeyPairs(signer)
        val seats = JSONObject()
        rule.seats.forEach { index ->
            val known = records.seat(index) ?: throw WalletFlowError("A wallet signing device is missing.")
            seats.put("$index", known.getString("boxPk"))
        }
        val number = RustEngine.call("safetyNumber", group, rule.approvals, rule.devices, rule.network.wire, seats.toString())
        require(records.read("confirm/$seat", seat)?.text("number") == number) {
            "The original signer did not verify these wallet details."
        }
        val local = secret.copyDoc().apply {
            put("version", 3)
            put("confirmed", number)
            put("groupKey", done.getString("groupKey"))
            put("publicKeyPackage", JSONObject(packageText))
            put("uid", signer.getString("uid"))
            put("signerName", signer.text("name") ?: "Signing device")
            solanaPart?.let { part ->
                val mode = checkNotNull(SolanaSetupMode.fromLabel(part.text("cluster")))
                put(mode.storage, restoreSolana(part, rule, records, mode))
            }
        }
        return RecoverySeat(local, wallet)
    }

    private fun restoreSolana(
        file: JSONObject, rules: WalletRules, records: WalletRecords, mode: SolanaSetupMode,
    ): JSONObject {
        val feeFitsRule = if (rules.approvals == 1) file.text("feeSeed")?.matches(hexKey) == true
        else !file.has("feeSeed")
        require(file.text("kind") == "zigs-sol-backup" && file.text("group") == group &&
            file.whole("seat") == seat.toLong() && mode.network == rules.network &&
            file.text("solSeed")?.matches(hexKey) == true && feeFitsRule &&
            (!file.has("proveLocal") || file.opt("proveLocal") == true)) {
            "The Solana recovery details do not match this wallet."
        }
        val material = solanaMaterial(file).put("enabled", true).put("cluster", mode.label)
        require(matchesSolanaFee(material, seat, rules, records, mode)) {
            "The file’s Solana fee address could not be verified."
        }
        return material
    }

    private fun verifyKeyPairs(signer: JSONObject) {
        val purpose = "recovery-check/" + randomBytes(16).hex()
        val claim = doc("challenge" to randomBytes(32).hex())
        val signPk = signer.getString("signPk")
        require(secret.text("signPk") == signPk && secret.text("boxPk") == signer.text("boxPk")) {
            "The keys in this file do not match the signing device."
        }
        val signature = SeatSigner.sign(group, purpose, seat, secret.getString("signSk"), claim)
        require(SeatSigner.verify(group, purpose, SignatureFields(seat, signature, claim), signPk)) {
            "The signing key in this file does not match the wallet."
        }
        val ephemeral = RustEngine.document("boxKeypair")
        val sealed = RustEngine.call("boxSeal", ephemeral.getString("sk"), signer.getString("boxPk"), purpose, "verify")
        require(RustEngine.call("boxOpen", secret.getString("boxSk"), ephemeral.getString("pk"), purpose, sealed) == "verify") {
            "The encryption key in this file does not match the wallet."
        }
    }

    companion object {
        const val maximumSize = 1_000_000
        private val fields = setOf("keyPackage", "publicKeyPackage", "groupKey", "vaultSk", "boxSk", "boxPk", "signSk", "signPk")
        private val hexKey = Regex("[a-f0-9]{64}")

        fun export(device: SharedWallet, verified: JSONObject, passphrase: String): RecoveryExport {
            require(device.index in device.rules.seats) { "This device does not hold a signing share." }
            require(passphrase.length >= 12) { "Choose a passphrase with at least 12 characters." }
            val body = zcashBackup(device, verified)
            val part = solanaBackup(device)
            val pairing = device.fileSetup?.pairingForBackup(part != null)
            val envelope = if (part != null || pairing != null) {
                doc("kind" to "zigs-device-backup", "version" to 1, "group" to device.group,
                    "seat" to device.index, "zcash" to body, "solana" to part)
                    .apply { pairing?.let { put("pairing", it) } }
            } else body
            val content = RustEngine.call("backupSeal", passphrase, envelope.toString())
            require(content.encodeToByteArray().size <= maximumSize) { "This recovery file is too large." }
            return RecoveryExport(content, backupEvidence(device, body, part))
        }

        fun zcashBackup(device: SharedWallet, verified: JSONObject): JSONObject {
            val secret = filtered(device.local).put("version", 3).put("uid", device.local.getString("uid"))
            return doc("kind" to "zigs-key-share", "group" to device.group, "groupName" to device.walletName,
                "seat" to device.index, "threshold" to device.rules.approvals, "of" to device.rules.devices,
                "key" to device.groupSecret, "relay" to device.recoveryRelayHint, "wallet" to SeatSigner.fields(verified), "secret" to secret)
        }

        fun read(content: String, passphrase: String): RecoveryFile {
            return read(open(content, passphrase))
        }

        fun open(content: String, passphrase: String): JSONObject {
            require(content.encodeToByteArray().size <= maximumSize && JSONObject(content).text("kind") == "zigs-backup") {
                "Choose an encrypted Zigs recovery file."
            }
            return try { RustEngine.document("backupOpen", passphrase, content) }
                catch (_: EngineError) { throw WalletFlowError("The recovery file could not be opened. Check your passphrase.") }
        }

        fun read(body: JSONObject): RecoveryFile {
            val solana = if (body.text("kind") == "zigs-device-backup" && !body.isNull("solana")) {
                val part = body.getJSONObject("solana")
                require(SolanaSetupMode.fromLabel(part.text("cluster")) != null) {
                    "This file uses an unknown Solana mode."
                }
                part
            } else null
            val payload = if (body.text("kind") == "zigs-device-backup") {
                val zcash = body.getJSONObject("zcash")
                require(zcash.text("group") == body.text("group") && zcash.whole("seat") == body.whole("seat"))
                zcash
            } else body
            require(payload.text("kind") == "zigs-key-share") { "This file does not contain a Zcash signing share." }
            val group = payload.getString("group")
            val key = payload.getString("key")
            validateNamespace(WalletInvite(group, key, null))
            val seat = payload.whole("seat")?.takeIf { it in 1L..7L }?.toInt()
                ?: throw WalletFlowError("The recovery file has an invalid device number.")
            val wallet = payload.optJSONObject("wallet")
            val pairing = if (!body.isNull("pairing")) body.getJSONObject("pairing") else null
            if (pairing != null) {
                require(seat in 1..2 && wallet?.text("network") == "mainnet" &&
                    payload.whole("threshold") == 2L && payload.whole("of") == 2L &&
                    (solana == null || solana.text("cluster") == SolanaSetupMode.PrivateMainnet.label)) {
                    "This pairing history belongs to a different wallet type."
                }
            }
            return RecoveryFile(group, seat, key, payload.text("groupName") ?: "Shared wallet",
                filtered(payload.getJSONObject("secret")), payload.text("relay"), wallet?.text("network"),
                solana, pairing, wallet?.text("address"))
        }

        private fun filtered(secret: JSONObject): JSONObject = JSONObject().apply {
            fields.forEach { key -> if (secret.has(key)) put(key, secret.get(key)) }
        }

        fun solanaBackup(device: SharedWallet): JSONObject? {
            val mode = SolanaSetupMode.entries.firstOrNull {
                it.network == device.rules.network && device.local.optJSONObject(it.storage)?.has("keyPackage") == true
            } ?: return null
            val material = device.local.getJSONObject(mode.storage)
            require(matchesSolanaFee(material, device.index, device.rules, device.records(), mode)) {
                "Wait for the Solana fee address to be verified before saving the recovery file."
            }
            return solanaMaterial(material).put("kind", "zigs-sol-backup").put("group", device.group)
                .put("seat", device.index).put("cluster", mode.label)
        }

        private fun matchesSolanaFee(material: JSONObject, seat: Int, rules: WalletRules, records: WalletRecords,
            mode: SolanaSetupMode): Boolean {
            val published = records.read("solfee/$seat", seat)
            return if (mode.isPrivate) verifiedPrivateSolanaKeys(material, seat, rules, records, mode).matchesFee(published)
            else verifiedSolanaKeys(material, seat, rules, records).matchesFee(published)
        }

        private fun solanaMaterial(source: JSONObject): JSONObject = doc(
            "keyPackage" to source.getJSONObject("keyPackage"),
            "publicKeyPackage" to source.getJSONObject("publicKeyPackage"),
            "groupKey" to source.getString("groupKey"),
            "solSeed" to source.getString("solSeed"),
        ).apply {
            source.text("feeSeed")?.let { put("feeSeed", it) }
            if (source.opt("proveLocal") == true) put("proveLocal", true)
        }
    }
}

internal data class RecoverySeat(val local: JSONObject, val wallet: JSONObject)
