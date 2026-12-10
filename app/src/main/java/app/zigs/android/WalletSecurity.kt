package app.zigs.android

import java.security.MessageDigest
import okhttp3.OkHttpClient
import org.json.JSONObject

private const val backupMarksField = "nativeBackupEvidence"
private val reportSafety = Regex("[0-9]{5}(?: [0-9]{5}){5}")
private val zcashShareFields = listOf("version", "keyPackage", "publicKeyPackage", "groupKey",
    "vaultSk", "boxSk", "boxPk", "signSk", "signPk")
private val solanaShareFields = listOf("kind", "group", "seat", "cluster", "keyPackage", "publicKeyPackage",
    "groupKey", "solSeed", "feeSeed")

internal enum class BackupChain(val wire: String, val label: String) {
    Zcash("zec", "Zcash"), Solana("sol", "Solana"),
}

internal data class BackupEvidence(val group: String, val seat: Int, val fingerprints: Map<BackupChain, String>)

private fun zcashEvidence(file: JSONObject): JSONObject {
    val wallet = file.getJSONObject("wallet")
    val material = file.getJSONObject("secret")
    return doc("kind" to file.text("kind"), "group" to file.text("group"), "seat" to file.whole("seat"),
        "threshold" to file.whole("threshold"), "of" to file.whole("of"), "key" to file.text("key"),
        "address" to wallet.text("address"), "network" to wallet.text("network"),
        "share" to doc(*zcashShareFields.map { it to material.opt(it) }.toTypedArray()))
}

private fun solanaEvidence(file: JSONObject): JSONObject =
    doc(*solanaShareFields.map { it to file.opt(it) }.toTypedArray())

private fun evidenceDigest(device: SharedWallet, chain: BackupChain, information: JSONObject): String {
    val canonical = RustEngine.call("docPayload", device.group, "recovery/evidence/${chain.wire}",
        device.index, information.toString())
    return MessageDigest.getInstance("SHA-256").digest(canonical.encodeToByteArray()).hex()
}

internal fun backupEvidence(device: SharedWallet, zcash: JSONObject?, solana: JSONObject?): BackupEvidence =
    BackupEvidence(device.group, device.index, buildMap {
        zcash?.let { put(BackupChain.Zcash, evidenceDigest(device, BackupChain.Zcash, zcashEvidence(it))) }
        solana?.let {
            put(BackupChain.Solana, evidenceDigest(device, BackupChain.Solana,
                solanaEvidence(it).put("proveLocal", it.opt("proveLocal") == true)))
        }
    })

internal fun checkSavedRecovery(
    device: SharedWallet, verified: JSONObject, opened: JSONObject, client: OkHttpClient,
): BackupEvidence {
    val kind = opened.text("kind")
    val combined = kind == "zigs-device-backup"
    val zcash = when (kind) {
        "zigs-device-backup" -> opened.getJSONObject("zcash")
        "zigs-key-share" -> opened
        else -> null
    }
    val solana = if (combined) opened.optJSONObject("solana") else opened.takeIf { kind == "zigs-sol-backup" }
    val mismatch = "Choose the recovery file for this wallet, device and network."
    require(zcash != null || solana != null) { mismatch }
    if (combined) {
        require(opened.whole("version") == 1L && opened.text("group") == device.group &&
            opened.whole("seat") == device.index.toLong() &&
            (opened.isNull("solana") || solana != null)) { mismatch }
    }
    val expectedZcash = zcash?.let { RecoveryFile.zcashBackup(device, verified) }
    val expectedSolana = solana?.let {
        RecoveryFile.solanaBackup(device) ?: throw WalletFlowError("Verify the wallet’s Solana share before checking this file.")
    }
    val expected = backupEvidence(device, expectedZcash, expectedSolana)
    if (zcash != null) {
        val original = evidenceDigest(device, BackupChain.Zcash, zcashEvidence(zcash))
        require(original == expected.fingerprints[BackupChain.Zcash]) { mismatch }
    }
    if (solana != null) {
        val localProving = expectedSolana?.opt("proveLocal") == true
        val comparison = solanaEvidence(solana).put("proveLocal", localProving)
        val original = evidenceDigest(device, BackupChain.Solana, comparison)
        require(original == expected.fingerprints[BackupChain.Solana] &&
            (!localProving || solana.opt("proveLocal") == true)) { mismatch }
    }
    if (device.fileSetup != null || !opened.isNull("pairing")) {
        val paired = RecoveryFile.read(opened)
        require(paired.paired) { "Save a new device file with its signed pairing history before checking it." }
        val checked = paired.restorePaired(client)
        require(checked.text("group") == device.group && checked.whole("seat") == device.index.toLong()) { mismatch }
    }
    return expected
}

internal enum class BackupProgress(val local: String, val reported: String) {
    Missing("Needs a check", "No file reported saved"),
    Saved("Saved · reopen to check", "Reported saved"),
    Checked("Checked here", "Reported checked"),
}

internal data class SecuritySigner(
    val seat: Int, val label: String, val here: Boolean, val verified: Boolean,
    val report: Map<BackupChain, BackupProgress>?,
)

internal data class WalletSecurityPage(
    val signers: List<SecuritySigner>,
    val rosterKnown: Boolean,
    val local: Map<BackupChain, BackupProgress>,
    val solanaPending: Boolean,
    val reportFailed: Boolean = false,
) {
    fun remaining(unavailable: Set<Int>): Int? =
        if (rosterKnown) signers.count { it.verified && it.seat !in unavailable } else null
}

internal class WalletSecurity(private val device: SharedWallet, private val verified: JSONObject) {
    private fun currentEvidence(): BackupEvidence {
        val solana = runCatching { RecoveryFile.solanaBackup(device) }.getOrNull()
        return backupEvidence(device, RecoveryFile.zcashBackup(device, verified), solana)
    }

    fun read(records: WalletRecords?, reportFailed: Boolean = false): WalletSecurityPage {
        val confirmed = device.local.text("confirmed")?.takeIf(reportSafety::matches)
        val signers = device.rules.seats.map { seat ->
            val signer = runCatching { records?.seat(seat) }.getOrNull()
            val matched = records != null && confirmed != null && signer != null &&
                device.pins.text("$seat") == signer.text("signPk") &&
                records.read("confirm/$seat", seat)?.text("number") == confirmed &&
                records.read("done/$seat", seat) != null &&
                records.read("verify/$seat", seat)?.opt("ok") == true
            SecuritySigner(seat, signer?.text("name")?.take(64).orEmpty().ifBlank { "Signing device" },
                seat == device.index, matched,
                if (matched && records != null && seat != device.index) readReport(records, seat, confirmed) else null)
        }
        val evidence = currentEvidence()
        return WalletSecurityPage(signers, signers.all { it.verified }, progress(evidence),
            solanaPending = BackupChain.Solana !in evidence.fingerprints && SolanaSetupMode.entries.any {
                it.network == device.rules.network && device.local.optJSONObject(it.storage)?.has("keyPackage") == true
            }, reportFailed = reportFailed)
    }

    fun record(evidence: BackupEvidence, checked: Boolean) {
        val current = currentEvidence()
        require(evidence.group == current.group && evidence.seat == current.seat && evidence.fingerprints.isNotEmpty() &&
            evidence.fingerprints.all { (chain, fingerprint) -> fingerprint == current.fingerprints[chain] }) {
            "The wallet details changed. Open the file check again."
        }
        val marks = device.local.optJSONObject(backupMarksField)?.copyDoc() ?: JSONObject()
        evidence.fingerprints.forEach { (chain, fingerprint) ->
            val record = marks.optJSONObject(chain.wire)?.copyDoc() ?: JSONObject()
            record.put("saved", fingerprint)
            if (checked) record.put("checked", fingerprint)
            marks.put(chain.wire, record)
        }
        device.saveLocal(backupMarksField to marks)
    }

    suspend fun report(records: WalletRecords) {
        if (device.fileSetup != null) return
        val safety = device.local.text("confirmed")
        require(safety != null && reportSafety.matches(safety) &&
            records.read("confirm/${device.index}", device.index)?.text("number") == safety)
        val progress = progress(currentEvidence())
        device.writeSigned("setupstatus/${device.index}", doc("v" to 2, "safety" to safety,
            "zecSaved" to progress.getValue(BackupChain.Zcash).let { it != BackupProgress.Missing },
            "solSaved" to (progress[BackupChain.Solana]?.let { it != BackupProgress.Missing } ?: false),
            "zecChecked" to (progress[BackupChain.Zcash] == BackupProgress.Checked),
            "solChecked" to (progress[BackupChain.Solana] == BackupProgress.Checked)))
    }

    private fun progress(evidence: BackupEvidence) = evidence.fingerprints.mapValues { (chain, fingerprint) ->
        val record = device.local.optJSONObject(backupMarksField)?.optJSONObject(chain.wire)
        when (fingerprint) {
            record?.text("checked") -> BackupProgress.Checked
            record?.text("saved") -> BackupProgress.Saved
            else -> BackupProgress.Missing
        }
    }
}

private fun readReport(records: WalletRecords, seat: Int, safety: String?): Map<BackupChain, BackupProgress>? {
    val report = records.read("setupstatus/$seat", seat) ?: return null
    if (report.text("safety") != safety) return null
    val version = report.whole("v")
    val fields = when (version) {
        1L -> setOf("zec", "sol")
        2L -> setOf("zecSaved", "solSaved", "zecChecked", "solChecked")
        else -> return null
    }
    if (report.keys().asSequence().toSet() != fields + setOf("v", "safety", "by", "sig") ||
        fields.any { report.opt(it) !is Boolean }) return null
    val chains = BackupChain.entries.associateWith { chain ->
        val checked = report.optBoolean(if (version == 1L) chain.wire else "${chain.wire}Checked")
        val saved = report.optBoolean(if (version == 1L) chain.wire else "${chain.wire}Saved")
        if (checked && !saved) return null
        if (checked) BackupProgress.Checked else if (saved) BackupProgress.Saved else BackupProgress.Missing
    }
    return chains
}
