package app.zigs.android

import org.json.JSONArray

internal data class ZcashRequestRecipient(
    val address: String,
    val normalized: String?,
    val amount: Long?,
    val memo: String?,
    val label: String?,
    val message: String?,
) {
    fun form() = RecipientForm(address, amount?.let { formatZec(it).removeSuffix(" ZEC") }.orEmpty(),
        memo.orEmpty().replace(requestLineBreaks, " ").replace(requestHiddenCharacters, "\uFFFD"))
}

internal sealed interface ZcashPaymentRequest {
    val uri: String

    data class Invalid(override val uri: String, val reason: String) : ZcashPaymentRequest

    data class Ready(
        override val uri: String,
        val network: WalletNetwork,
        val recipients: List<ZcashRequestRecipient>,
    ) : ZcashPaymentRequest {
        fun reviewBlocker(page: WalletPage): String? {
            if (page.replacement != null) return "Open the replacement wallet to pay this ZEC request."
            if (recipients.any { it.normalized == null }) return "This request includes an unsupported Zcash address."
            val own = page.requestWalletAddress ?: return "Open a verified wallet to review this request."
            if (page.rules.network != network) return "Open a wallet on ${network.label} to review this request."
            if (page.pairedZcash && page.walletSigningSeat != 1) return "Device 1 requests payments for this wallet."
            val normalized = canonicalRequestAddress(own)
                ?: return "Wait for this device to verify your wallet address."
            val ownPublic = page.publicZec?.identity?.address
            if (recipients.any { it.normalized == normalized || it.normalized == ownPublic }) {
                return "A wallet cannot pay itself."
            }
            return null
        }
    }
}

internal val WalletPage.requestWalletAddress: String?
    get() = address?.takeIf {
        started && setup.title == "Wallet ready" && (fileSetup == null || pairedZcash) &&
            protection != DeviceProtection.Locked
    }

private val otherNetwork = Regex("^payee [0-9]+: the address is not a (main|test)net address$")
private val requestLineBreaks = Regex("[\r\n\u2028\u2029]+")
private val requestHiddenCharacters =
    Regex("[\u0000-\u0009\u000b-\u001f\u007f-\u009f\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]")
private const val requestLengthLimit = 12_000
internal const val conversationTextLimit = 2_000

internal fun looksLikeZcashPaymentRequest(text: String): Boolean = text.trimStart().startsWith("zcash:")

internal fun readZcashPaymentRequest(text: String, preferred: WalletNetwork): ZcashPaymentRequest? {
    val uri = text.trim()
    if (!looksLikeZcashPaymentRequest(uri) || uri.length == 6 || uri.any(Char::isWhitespace)) return null
    if (uri.length > requestLengthLimit) return ZcashPaymentRequest.Invalid(uri, "This request is too long.")
    val alternate = WalletNetwork.entries.first { it != preferred }
    return try {
        parseZcashPaymentRequest(uri, preferred)
    } catch (error: EngineError) {
        val reason = error.message.orEmpty()
        if (!otherNetwork.matches(reason)) return ZcashPaymentRequest.Invalid(uri, reason)
        try {
            parseZcashPaymentRequest(uri, alternate)
        } catch (_: EngineError) {
            ZcashPaymentRequest.Invalid(uri, "Check that every address belongs to the same Zcash network.")
        }
    }
}

private fun parseZcashPaymentRequest(uri: String, network: WalletNetwork): ZcashPaymentRequest.Ready {
    val payees = RustEngine.document("parseRequest", uri, network.chainName).getJSONArray("payees")
    val recipients = List(payees.length()) { index ->
        val payee = payees.getJSONObject(index)
        val address = payee.getString("to")
        ZcashRequestRecipient(address, checkedPayeeAddress(address), payee.whole("amount"),
            payee.text("memo"), payee.text("label"), payee.text("message"))
    }
    return ZcashPaymentRequest.Ready(uri, network, recipients)
}

internal fun checkedPayeeAddress(address: String): String? = try {
    RustEngine.call("payeeAddress", address)
} catch (_: EngineError) {
    null
}

internal fun canonicalRequestAddress(address: String): String? = try {
    RustEngine.call("normalizeAddress", address)
} catch (_: EngineError) {
    null
}

internal fun createZcashPaymentRequest(page: WalletPage, amount: String, memo: String): String {
    val address = page.requestWalletAddress ?: throw WalletFlowError("Verify the wallet address first.")
    require(canonicalRequestAddress(address) != null) { "Verify the wallet address first." }
    return encodeZcashPaymentRequest(address, page.rules.network, amount, memo)
}

internal fun encodeZcashPaymentRequest(address: String, network: WalletNetwork, amount: String, memo: String = ""): String {
    val atomic = amount.trim().takeIf(String::isNotEmpty)?.let(::zatoshi)
    val payee = doc("to" to address, "amount" to atomic, "memo" to memo.trim())
    return RustEngine.call("makeRequest", JSONArray().put(payee).toString(), network.chainName)
}

// Bound text samples and keep sender-supplied direction overrides out of the card.
internal fun requestDisplayText(text: String): String = buildString {
    val characters = text.codePoints().limit(121).toArray()
    for (cp in characters.take(120)) {
        when {
            Character.getType(cp) == Character.FORMAT.toInt() -> append('\uFFFD')
            Character.isWhitespace(cp) -> append(' ')
            Character.isISOControl(cp) -> append('\uFFFD')
            else -> appendCodePoint(cp)
        }
    }
    if (characters.size > 120) append('…')
}
