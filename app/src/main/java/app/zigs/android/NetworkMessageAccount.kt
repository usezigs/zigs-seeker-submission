package app.zigs.android

import org.json.JSONArray
import org.json.JSONObject

internal data class NetworkMessageContact(val name: String, val address: String, val index: Long) {
    fun encode(): JSONObject = doc("name" to name, "address" to address, "index" to index)
}

internal class NetworkMessageAccount private constructor(
    val network: WalletNetwork,
    private val seed: String,
    val birthday: Long,
    val address: String,
    private val viewingKey: String,
    val contacts: List<NetworkMessageContact>,
) {
    fun backup(): JSONObject = doc("kind" to "personal", "version" to 1, "network" to network.wire,
        "seed" to seed, "birthday" to birthday, "contacts" to JSONArray(contacts.map(NetworkMessageContact::encode)))

    fun scanInput(): JSONObject = doc("ufvk" to viewingKey, "birthday" to birthday)

    fun replyAddress(index: Long): String = RustEngine.call("addressAt", viewingKey, index)

    fun addContact(name: String, address: String, highestReceived: Long): NetworkMessageAccount {
        val label = name.trim()
        require(validMessageContactName(label)) { "Enter a contact name with up to 40 characters." }
        val canonical = canonicalRequestAddress(address.trim())?.takeIf { it.startsWith(network.addressPrefix) }
            ?: throw WalletFlowError("Enter a shielded address on ${network.label}.")
        require(canonical != this.address && contacts.none { replyAddress(it.index) == canonical }) {
            "Enter a contact’s address rather than one of your account’s addresses."
        }
        require(contacts.size < 200) { "You can save up to 200 messaging contacts." }
        require(contacts.none { it.address == canonical || it.name.equals(label, ignoreCase = true) }) {
            "A contact already uses this address or name."
        }
        val highest = maxOf(highestReceived, contacts.maxOfOrNull(NetworkMessageContact::index) ?: 0L)
        require(highest < 2_147_483_648L) { "This account has no free reply address left." }
        val contact = NetworkMessageContact(label, canonical, highest + 1)
        require(replyAddress(contact.index) != canonical) { "Enter a contact’s shielded address." }
        return NetworkMessageAccount(network, seed, birthday, this.address, viewingKey, contacts + contact)
    }

    fun authorizeMessage(pczt: String): String =
        RustEngine.document("accountSign", pczt, seed, network.wire).getString("signed_pczt")

    fun fundingRequest(input: String): String {
        val total = zatoshi(input)
        require(total >= 30_000) { "Enter at least 0.0003 ZEC to fund three separate message fees." }
        val outputs = (0L..2L).map { offset ->
            val amount = total / 3 + if (offset < total % 3) 1 else 0
            doc("to" to address, "amount" to amount)
        }
        return RustEngine.call("makeRequest", JSONArray(outputs).toString(), network.chainName)
    }

    companion object {
        private val seedFormat = Regex("[0-9a-fA-F]{64}")

        fun create(network: WalletNetwork, height: Long): NetworkMessageAccount {
            require(height in 1..0xffff_ffff) { "The chain service sent an invalid height." }
            val made = RustEngine.document("accountNew", network.wire)
            return NetworkMessageAccount(network, made.getString("seed"), height,
                made.getString("address"), made.getString("ufvk"), emptyList())
        }

        fun restore(payload: JSONObject): NetworkMessageAccount {
            require(payload.text("kind") == "personal" && payload.whole("version") == 1L) {
                "Choose a Zcash messaging account recovery file."
            }
            val network = WalletNetwork.parse(payload.text("network").orEmpty())
            val seed = payload.text("seed")?.takeIf(seedFormat::matches)?.lowercase()
                ?: throw WalletFlowError("The recovery file has no valid account key.")
            val height = payload.whole("birthday")?.takeIf { it in 1..0xffff_ffff }
                ?: throw WalletFlowError("The recovery file has no valid starting block.")
            val keys = RustEngine.document("accountKeys", seed, network.wire)
            val own = keys.getString("address")
            val contacts = readContacts(payload.optJSONArray("contacts"), network, own)
            return NetworkMessageAccount(network, seed, height, own, keys.getString("ufvk"), contacts)
        }

        private fun readContacts(source: JSONArray?, network: WalletNetwork, own: String): List<NetworkMessageContact> {
            require(source != null && source.length() <= 200) { "The recovery file has no valid contact list." }
            val indexes = hashSetOf<Long>()
            val addresses = hashSetOf<String>()
            return List(source.length()) { offset ->
                val contact = source.optJSONObject(offset) ?: invalidContact()
                val name = contact.text("name")?.trim()?.takeIf(::validMessageContactName) ?: invalidContact()
                val address = contact.text("address")?.trim()?.let(::canonicalRequestAddress)
                    ?.takeIf { it.startsWith(network.addressPrefix) && it != own } ?: invalidContact()
                val index = contact.whole("index")?.takeIf { it in 1..2_147_483_648L } ?: invalidContact()
                if (!indexes.add(index) || !addresses.add(address)) invalidContact()
                NetworkMessageContact(name, address, index)
            }
        }

        private fun invalidContact(): Nothing = throw WalletFlowError("A contact in the recovery file is invalid.")
    }
}

private fun validMessageContactName(value: String): Boolean {
    if (value.codePointCount(0, value.length) !in 1..40) return false
    return value.codePoints().noneMatch { point ->
        Character.isISOControl(point) || Character.getType(point) in setOf(
            Character.FORMAT.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt())
    }
}

internal data class NetworkMessageArchive(val accountId: String, val content: String, val contacts: Int)
