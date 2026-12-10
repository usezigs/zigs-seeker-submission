package app.zigs.android

internal enum class TorWalletMode(val title: String, val network: WalletNetwork) {
    Testnet("Zcash testnet wallet over Tor", WalletNetwork.Testnet),
    MainnetSetup("Set up a mainnet wallet over Tor", WalletNetwork.Mainnet),
}

// Keep this list aligned with the dedicated setup relay's formation-document contract.
internal fun torSetupDocument(root: String, path: String): Boolean {
    if (path == root) return true
    if (!path.startsWith("$root/")) return false
    val relative = path.removePrefix("$root/")
    return relative == "meta/wallet" || relative == "solstart/1" ||
        torSetupSeat.matches(relative) || torSetupRound.matches(relative)
}

private val torSetupSeat = Regex("(?:seats|confirm|verify|done|abort|setupstatus|dkg1|soldkg1|soldone|solabort|solfee)/[1-7]")
private val torSetupRound = Regex("(?:dkg2|soldkg2)/[1-7]-[1-7]")
