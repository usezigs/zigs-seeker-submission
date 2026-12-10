package app.zigs.android

import java.security.MessageDigest
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal enum class RecipientDestination(val asset: ReceiveAsset, val network: WalletNetwork, val shielded: Boolean) {
    ZecTestnet(ReceiveAsset.Zec, WalletNetwork.Testnet, true),
    ZecMainnet(ReceiveAsset.Zec, WalletNetwork.Mainnet, true),
    SolDevnetPrivate(ReceiveAsset.Sol, WalletNetwork.Testnet, true),
    SolDevnetPublic(ReceiveAsset.Sol, WalletNetwork.Testnet, false),
    SolMainnetPublic(ReceiveAsset.Sol, WalletNetwork.Mainnet, false),
    SolMainnetPrivate(ReceiveAsset.Sol, WalletNetwork.Mainnet, true),
    UsdcMainnetPublic(ReceiveAsset.Usdc, WalletNetwork.Mainnet, false);

    val networkLabel get() = if (asset == ReceiveAsset.Zec) network.label else SolanaSetupMode.privateMode(network).networkLabel

    val label: String get() {
        val route = when {
            shielded -> "Private ${asset.label}"
            this == SolDevnetPublic -> "Public SOL withdrawal"
            else -> "Public ${asset.label}"
        }
        return "$route · $networkLabel"
    }

    val wire: String get() {
        val cluster = if (asset == ReceiveAsset.Zec) network.wire else network.solanaCluster
        val privacy = if (shielded) "shielded" else "public"
        return "${asset.label}:$cluster:$privacy"
    }

    companion object {
        fun zec(network: WalletNetwork): RecipientDestination = if (network == WalletNetwork.Mainnet) ZecMainnet else ZecTestnet

        fun publicSolana(kind: SolanaPaymentKind): RecipientDestination =
            if (kind == SolanaPaymentKind.Sol) SolMainnetPublic else UsdcMainnetPublic
    }
}

internal data class Recipient(
    val id: String, val name: String, val address: String, val destination: RecipientDestination, val pinned: Boolean = false,
)

internal data class RecipientInput(val name: String, val address: String, val destination: RecipientDestination)

internal fun checkedRecipient(input: RecipientInput, previous: Recipient?): Recipient {
    val name = input.name.trim()
    require(recipientText(name, 80)) { "Enter a recipient name up to 80 characters." }
    val address = input.address.trim()
    require(recipientText(address, 2048)) { "Enter the full recipient address." }
    return Recipient(previous?.id ?: randomBytes(16).hex(), name, checkedRecipientAddress(address, input.destination),
        input.destination, previous?.pinned ?: false)
}

internal fun checkedRecipientAddress(address: String, destination: RecipientDestination): String = when {
    destination.asset == ReceiveAsset.Zec -> {
        val network = destination.network
        val normalized = try {
            RustEngine.call("normalizeAddress", address)
        } catch (_: EngineError) {
            throw WalletFlowError("Enter a shielded address for ${network.label}.")
        }
        require(normalized.startsWith(network.addressPrefix)) { "Enter a shielded address for ${network.label}." }
        normalized
    }
    destination.shielded -> {
        val normalized = address.lowercase(Locale.ROOT)
        require(isPrivateSolanaReceiveAddress(normalized, destination.network)) {
            "Enter a full private address for ${destination.networkLabel}."
        }
        if (destination.network == WalletNetwork.Testnet) normalized.removePrefix("solana-devnet:") else normalized
    }
    else -> {
        SolanaPaymentWire.addressKey(address)
        address
    }
}

internal fun List<Recipient>.matchingRecipients(query: String, pinnedFirst: Boolean): List<Recipient> {
    val term = query.trim()
    return filter { entry ->
        term.isEmpty() || listOf(entry.name, entry.address, entry.destination.label, entry.destination.wire)
            .any { it.contains(term, ignoreCase = true) }
    }.sortedWith(compareBy<Recipient> { pinnedFirst && !it.pinned }
        .thenBy { it.name.lowercase(Locale.ROOT) }.thenBy(Recipient::id))
}

internal object WalletRecipients {
    private const val maxEntries = 500
    private val idPattern = Regex("[a-f0-9]{32}")

    fun read(saved: JSONObject?): List<Recipient> {
        if (saved == null) return emptyList()
        val entries = if (saved.has("version")) {
            if (saved.whole("version") != 2L || saved.keys().asSequence().any { it !in setOf("version", "entries") }) {
                unreadableBook()
            }
            val rows = saved.optJSONArray("entries") ?: unreadableBook()
            if (rows.length() > maxEntries) unreadableBook()
            (0 until rows.length()).map { readEntry(rows.optJSONObject(it) ?: unreadableBook()) }
        } else {
            if (saved.length() > maxEntries) unreadableBook()
            saved.keys().asSequence().map { key -> readLegacy(key, saved.optJSONObject(key) ?: unreadableBook()) }.toList()
        }
        if (entries.map(Recipient::id).distinct().size != entries.size) unreadableBook()
        return entries
    }

    fun change(entries: List<Recipient>, expected: Recipient?, next: Recipient?): JSONObject {
        check(expected != null || next != null)
        val current = entries.firstOrNull { it.id == expected?.id }
        if (expected != null && current != expected) throw WalletFlowError("This recipient changed. Reopen it before making changes.")
        val kept = entries.filterNot { it.id == expected?.id }
        if (next != null) {
            require(kept.size < maxEntries) { "This address book is full." }
            require(kept.none { it.address == next.address && it.destination == next.destination }) {
                "This destination is already in the address book."
            }
        }
        val updated = if (next == null) kept else kept + next
        return doc("version" to 2, "entries" to JSONArray(updated.map {
            doc("id" to it.id, "name" to it.name, "address" to it.address, "destination" to it.destination.wire, "pinned" to it.pinned)
        }))
    }

    private fun readEntry(row: JSONObject): Recipient {
        if (row.keys().asSequence().any { it !in setOf("id", "name", "address", "destination", "pinned") }) unreadableBook()
        val id = row.text("id")?.takeIf(idPattern::matches) ?: unreadableBook()
        val name = row.text("name")?.takeIf { recipientText(it, 80) } ?: unreadableBook()
        val address = row.text("address")?.takeIf { recipientText(it, 2048) } ?: unreadableBook()
        val destination = RecipientDestination.entries.firstOrNull { it.wire == row.text("destination") } ?: unreadableBook()
        val pinned = row.opt("pinned") as? Boolean ?: unreadableBook()
        return Recipient(id, name, address, destination, pinned)
    }

    private fun readLegacy(address: String, row: JSONObject): Recipient {
        val name = row.text("name")?.takeIf { recipientText(it, 80) } ?: unreadableBook()
        if (!recipientText(address, 2048)) unreadableBook()
        val network = WalletNetwork.entries.firstOrNull { it.wire == row.text("network") } ?: unreadableBook()
        val id = MessageDigest.getInstance("SHA-256").digest("${network.wire}:$address".encodeToByteArray()).hex().take(32)
        return Recipient(id, name, address, RecipientDestination.zec(network))
    }

    private fun unreadableBook(): Nothing = throw WalletFlowError("The saved address book could not be read. Its stored copy has been kept.")
}

private fun recipientText(value: String, limit: Int): Boolean =
    value.length in 1..limit && value == value.trim() && value.none { it.isISOControl() }
