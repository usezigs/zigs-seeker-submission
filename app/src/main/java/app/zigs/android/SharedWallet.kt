package app.zigs.android

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.json.JSONObject

internal class SharedWallet(
    private val saveRecord: (JSONObject) -> Unit,
    data: JSONObject,
    client: OkHttpClient,
    private val relayUrl: HttpUrl,
    tor: TorWalletRoute? = null,
    torPassword: String = "",
) {
    constructor(vault: WalletVault, data: JSONObject, client: OkHttpClient, relayUrl: HttpUrl) :
        this(vault::write, data, client, relayUrl)

    private var data = data
    val group: String = data.getString("group")
    val index: Int get() = data.getInt("seat")
    val rules = WalletRules.fromSaved(data)
    val invite: String get() = "$inviteOrigin#$group.${data.getString("key")}"
    private val inviteOrigin = if (tor == null) relayUrl.toString() else relayUrl.newBuilder().encodedPath("/tor-wallet").build().toString()
    val groupSecret: String get() = data.getString("key")
    val relayAddress: String get() = relayUrl.toString()
    val recoveryRelayHint: String get() = inviteOrigin
    val relayPassword: String get() = data.getString("password")
    val relay = WalletRelay(tor?.walletClient ?: client, relayUrl, group, data.getString("key"),
        if (tor == null) data.getString("password") else torPassword, tor)
    val local: JSONObject get() = data.getJSONObject("local")
    val pins: JSONObject get() = data.getJSONObject("pins")
    val walletName: String get() = data.getString("walletName")
    val replacementPredecessor: String? get() = data.replacementPredecessor()
    val websiteOrigin: String? get() = data.websiteWalletOrigin()
    val creating: Boolean get() = data.opt("creating") == true
    val businessWalletCreation: BusinessWalletCreation? get() = data.businessWalletCreation()
    val fileSetup: FileWalletSetup? by lazy {
        if (local.has(FileWalletSetup.storage)) FileWalletSetup(this) else null
    }
    private val pairedJournal by lazy { PairedWalletJournal(this) }
    private val usesTor = tor != null
    var pairedUpdatesOpen = false
        private set
    val canWritePaymentRoot get() = fileSetup == null || (pairedUpdatesOpen && index == 1)
    val canResendDirectPayment get() = !usesTor && fileSetup == null
    val solanaLeaseHolder = randomBytes(16).hex()

    fun saveLocal(vararg fields: Pair<String, Any?>) {
        val next = local.copyDoc()
        fields.forEach { (key, value) -> if (value == null) next.remove(key) else next.put(key, value) }
        save("local" to next)
    }

    fun newWalletRoot(): JSONObject = rules.writeTo(
        doc("name" to walletName, "createdBy" to local.getString("uid"), "createdAt" to nowMillis())
    ).apply { replacementPredecessor?.let { put("movedFrom", it) } }

    fun save(vararg fields: Pair<String, Any>) {
        val next = data.copyDoc()
        fields.forEach { (key, value) -> next.put(key, value) }
        saveRecord(next)
        data = next
    }

    fun records(): WalletRecords {
        val snapshot = if (pairedUpdatesOpen) pairedJournal.snapshot() else fileSetup?.snapshot() ?: relay.snapshot()
        return WalletRecords(group, snapshot, pins, rules.seats)
    }

    fun openPairedUpdates(): PairedWalletJournal {
        checkNotNull(fileSetup).operatingPeerKey()
        pairedUpdatesOpen = true
        return pairedJournal
    }

    fun closePairedUpdates() {
        pairedUpdatesOpen = false
    }

    suspend fun claimPaymentSubmission(txid: String): Boolean {
        if (fileSetup == null) return relay.claimTorSubmission(txid)
        check(canWritePaymentRoot)
        return pairedJournal.claimSubmission(txid)
    }

    suspend fun writeSetupRecord(path: String, data: JSONObject) {
        val files = fileSetup
        if (files == null) relay.write(path, data) else files.write(path, data)
    }

    suspend fun acquireSetup(path: String, ttlMillis: Int = 5_000, holder: String = randomBytes(16).hex()): Boolean =
        fileSetup?.canWrite(path) ?: relay.acquire(path, ttlMillis, holder)

    fun protectedSolanaExecution(): Boolean {
        if (local.opt("protectedSolanaExecution") == true) return true
        if (!relay.protectedSolanaExecution()) return false
        saveLocal("protectedSolanaExecution" to true)
        return true
    }

    fun canExecutePrivateSolana(): Boolean =
        if (fileSetup == null) !protectedSolanaExecution()
        else canWritePaymentRoot && local.opt("protectedSolanaExecution") != true

    suspend fun writeSigned(path: String, fields: JSONObject) {
        val signed = fields.copyDoc().put("by", index)
        signed.put("sig", SeatSigner.sign(group, path, index, local.getString("signSk"), fields))
        if (fileSetup != null &&
            (path.startsWith("sessions/") || path.startsWith("solsessions/") || path.startsWith("solprove/"))) {
            writeOperationalRecord(path, signed)
        } else {
            writeSetupRecord(path, signed)
        }
    }

    suspend fun writeOperationalRecord(path: String, fields: JSONObject, merge: Boolean = false) {
        if (fileSetup == null) {
            relay.write(path, fields, merge = merge)
        } else {
            check(pairedUpdatesOpen)
            pairedJournal.write(path, fields, merge = merge)
        }
    }

    suspend fun writePart(id: String, part: PaymentPart, fields: JSONObject, status: String) {
        val path = "sessions/$id"
        val covered = part.fieldsOf(fields)
        check(covered.length() == fields.length())
        val signed = covered.copyDoc().put(part.writer, index)
        signed.put(part.signature, SeatSigner.sign(group, path, index, local.getString("signSk"), covered))
        signed.put("status", status)
        if (fileSetup == null) {
            relay.write(path, signed, merge = part != PaymentPart.Proposal)
        } else {
            check(canWritePaymentRoot)
            pairedJournal.write(path, signed, merge = part != PaymentPart.Proposal)
        }
    }
}
