package app.zigs.android

private const val solanaScheme = "solana:"
private val shieldedAddress = Regex("(?:(solana-mainnet|solana-devnet):)?([0-9a-f]{198})", RegexOption.IGNORE_CASE)
private val requestSolAmount = Regex("[0-9]{1,6}(?:\\.[0-9]{1,9})?")
private val requestUsdcAmount = Regex("[0-9]{1,9}(?:\\.[0-9]{1,6})?")

internal sealed interface PrivateSolanaPaymentLink {
    data class Invalid(val reason: String) : PrivateSolanaPaymentLink

    data class Ready(val network: WalletNetwork, val receiver: String, val amount: String, val asset: ReceiveAsset?) :
        PrivateSolanaPaymentLink {
        val mode get() = SolanaSetupMode.privateMode(network)

        fun reviewBlocker(page: WalletPage): String? {
            val own = page.privateSolana?.privateIdentity
            return when {
                page.requestWalletAddress == null -> "Open a verified wallet to review this request."
                page.rules.network != network || own?.mode != mode ->
                    "Open a private Solana wallet on ${mode.networkLabel} to review this request."
                page.pairedZcash && page.walletSigningSeat != 1 -> "Device 1 requests payments for this wallet."
                parseShieldedRequestAddress(own.address) == (network to receiver) -> "A wallet cannot pay itself."
                else -> null
            }
        }

        fun input(selected: ReceiveAsset?): PrivateSolanaPaymentInput? {
            val ticker = asset ?: selected ?: return null
            if (!validRequestAmount(amount, ticker)) return null
            return PrivateSolanaPaymentInput("${network.solanaPrefix}:$receiver", amount, ticker.label)
        }
    }
}

private val WalletNetwork.solanaPrefix get() = if (this == WalletNetwork.Mainnet) "solana-mainnet" else "solana-devnet"

private fun parseShieldedRequestAddress(address: String): Pair<WalletNetwork, String>? {
    val parts = shieldedAddress.matchEntire(address)?.groupValues ?: return null
    // Older web links carry a bare address only for Devnet.
    val network = if (parts[1].equals("solana-mainnet", ignoreCase = true)) WalletNetwork.Mainnet else WalletNetwork.Testnet
    return network to parts[2].lowercase()
}

internal fun isPrivateSolanaReceiveAddress(address: String, network: WalletNetwork): Boolean =
    parseShieldedRequestAddress(address)?.first == network

private fun validRequestAmount(amount: String, asset: ReceiveAsset): Boolean {
    val pattern = when (asset) {
        ReceiveAsset.Sol -> requestSolAmount
        ReceiveAsset.Usdc -> requestUsdcAmount
        ReceiveAsset.Zec -> return false
    }
    return pattern.matches(amount) && amount.any { it in '1'..'9' }
}

internal fun encodePrivateSolanaPaymentRequest(
    address: String, network: WalletNetwork, asset: ReceiveAsset, text: String,
): String {
    val (actual, receiver) = parseShieldedRequestAddress(address)
        ?: throw WalletFlowError("Verify the private Solana address first.")
    require(actual == network) { "Verify the private Solana network first." }
    val amount = text.trim()
    require(validRequestAmount(amount, asset)) { "Enter a valid ${asset.label} amount." }
    return "$solanaScheme${network.solanaPrefix}:$receiver?amount=$amount&asset=${asset.label}"
}

internal fun readPrivateSolanaPaymentRequest(text: String): PrivateSolanaPaymentLink? {
    val uri = text.trim()
    if (!uri.startsWith(solanaScheme)) return null
    if (uri.length > 300) return PrivateSolanaPaymentLink.Invalid("This request is too long.")
    val (network, receiver) = parseShieldedRequestAddress(uri.substringAfter(solanaScheme).substringBefore('?'))
        ?: return PrivateSolanaPaymentLink.Invalid("The request needs a full private Solana address.")
    val fields = uri.substringAfter('?', "").split('&')
    val terms = fields.associate { it.substringBefore('=') to it.substringAfter('=', "") }
    if (terms.size != fields.size || terms.keys.any { it !in setOf("amount", "asset") }) {
        return PrivateSolanaPaymentLink.Invalid("The request has an unsupported field.")
    }
    val asset = when (terms["asset"]) {
        "SOL" -> ReceiveAsset.Sol
        "USDC" -> ReceiveAsset.Usdc
        null -> null
        else -> return PrivateSolanaPaymentLink.Invalid("The request needs SOL or USDC.")
    }
    val amount = terms["amount"].orEmpty()
    if (!(if (asset != null) validRequestAmount(amount, asset)
        else validRequestAmount(amount, ReceiveAsset.Sol) || validRequestAmount(amount, ReceiveAsset.Usdc))) {
        return PrivateSolanaPaymentLink.Invalid("The request needs a valid positive amount.")
    }
    return PrivateSolanaPaymentLink.Ready(network, receiver, amount, asset)
}
