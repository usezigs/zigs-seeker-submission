package app.zigs.android

import org.json.JSONArray
import org.json.JSONObject

internal data class SavedWallet(val id: String, val name: String, val rules: WalletRules,
    val businessCreation: BusinessWalletCreation? = null, val individualPending: Boolean = false,
    val artwork: WalletArtIdentity? = null, val signer: Boolean = false) {
    val canSwitchDirectly get() = !individualPending && businessCreation?.attached != false
    val canSignBusinessPayments get() = canSwitchDirectly && signer
}

internal fun JSONObject.businessSigner(): Boolean = optJSONObject("local")?.let {
    it.has("keyPackage") && !it.has(FileWalletSetup.storage)
} == true

internal class WalletLibrary(private val vault: WalletVault) {
    fun wallets(): List<SavedWallet> = wallets(catalog())

    private fun wallets(snapshot: JSONObject): List<SavedWallet> {
        val records = snapshot.getJSONObject("wallets")
        val sorted = records.keys().asSequence().map { id ->
            val wallet = records.getJSONObject(id)
            val rules = WalletRules.fromSaved(wallet)
            val individual = wallet.individualSetup()
            val pending = individual != null && (!individual.started ||
                individual.claim == IndividualClaim.Reserved && wallet.opt("creating") == true)
            SavedWallet(id, wallet.getString("walletName"), rules, wallet.businessWalletCreation(), pending,
                savedWalletArtIdentity(id, wallet.optJSONObject("local"), rules.network), wallet.businessSigner())
        }.sortedWith(compareBy(SavedWallet::name, SavedWallet::id)).toList()
        val order = snapshot.optJSONArray("walletOrder") ?: return sorted
        val rank = (0 until order.length()).mapNotNull { order.opt(it) as? String }
            .distinct().withIndex().associate { it.value to it.index }
        return sorted.sortedBy { rank[it.id] ?: rank.size }
    }

    fun reorderWallets(previous: List<String>, order: List<String>) {
        val saved = catalog()
        val all = wallets(saved).map { it.id }
        val scoped = previous.toSet()
        require(previous.size == scoped.size && order.size == scoped.size && order.toSet() == scoped &&
            all.filter { it in scoped } == previous) { "The saved wallet list changed. Reopen it and try again." }
        if (previous == order) return
        val next = order.iterator()
        vault.write(saved.put("walletOrder", JSONArray(all.map { id -> if (id in scoped) next.next() else id })))
    }

    fun record(id: String): JSONObject? = catalog().getJSONObject("wallets").optJSONObject(id)

    fun zcashSendDraft(id: String, now: Long): ZcashSendDraft? {
        val saved = catalog()
        val drafts = saved.zcashSendDrafts() ?: return null
        val expired = drafts.keys().asSequence().filter { key ->
            val entry = drafts.optJSONObject(key)
            entry?.whole("version") == 1L && entry.whole("savedAt")?.let { ZcashSendDraft.expired(it, now) } == true
        }.toList()
        if (expired.isNotEmpty()) {
            expired.forEach { drafts.remove(it) }
            vault.write(saved)
        }
        if (!drafts.has(id)) return null
        return ZcashSendDraft.read(drafts.getJSONObject(id))
    }

    fun saveZcashSendDraft(id: String, fields: ZcashSendFields, now: Long): ZcashSendDraft? {
        require(walletIdPattern.matches(id))
        fields.requireSavable()
        val saved = catalog()
        require(saved.getJSONObject("wallets").has(id))
        val drafts = saved.zcashSendDrafts() ?: JSONObject()
        if (fields.empty) {
            if (drafts.remove(id) != null) vault.write(saved)
            return null
        }
        val previous = drafts.optJSONObject(id)?.let { runCatching { ZcashSendDraft.read(it) }.getOrNull() }
        if (drafts.has(id) && previous == null) error("The saved payment draft could not be read.")
        if (previous != null && previous.fields == fields && !ZcashSendDraft.expired(previous.savedAt, now)) return previous
        val draft = ZcashSendDraft(fields, now)
        vault.write(saved.put("zcashSendDrafts", drafts.put(id, draft.encode())))
        return draft
    }

    private fun JSONObject.zcashSendDrafts(): JSONObject? = if (has("zcashSendDrafts")) getJSONObject("zcashSendDrafts") else null

    fun pendingReplacement(source: String): JSONObject? {
        val saved = catalog().getJSONObject("wallets")
        return saved.keys().asSequence().map(saved::getJSONObject).filter {
            it.hasPendingReplacementLink() && it.replacementPredecessor() == source
        }.singleOrNull()
    }

    fun replacement(id: String, network: WalletNetwork): WalletReplacement {
        val saved = record(id)
        return WalletReplacement(id, saved?.text("walletName"), saved?.checkedReplacementAddress(id, network))
    }

    fun websiteAccess(walletId: String): List<WebsiteGrant> = WebsiteGrants.read(catalog(), walletId)

    fun websiteAccessState(walletId: String): WebsiteAccess {
        val saved = catalog()
        val origin = saved.getJSONObject("wallets").optJSONObject(walletId)?.websiteWalletOrigin()
        return WebsiteAccess(WebsiteGrants.read(saved, walletId), reservedOrigin = origin)
    }

    fun grantWebsiteAccess(grant: WebsiteGrant): List<WebsiteGrant> {
        val saved = catalog()
        val origin = saved.getJSONObject("wallets").optJSONObject(grant.walletId)?.websiteWalletOrigin()
        require(origin == null || grant.origin == origin) { "This wallet is reserved for another website." }
        val access = WebsiteGrants.grant(saved, grant)
        vault.write(saved)
        return access
    }

    fun revokeWebsiteAccess(grant: WebsiteGrant): List<WebsiteGrant> {
        val saved = catalog()
        val access = WebsiteGrants.revoke(saved, grant)
        vault.write(saved)
        return access
    }

    fun cardsIdentity(): CardsIdentity? {
        val saved = catalog()
        return if (!saved.has("cardsIdentity")) null else CardsIdentity.read(saved.getJSONObject("cardsIdentity"))
    }

    fun saveCardsIdentity(identity: CardsIdentity) {
        vault.write(catalog().put("cardsIdentity", identity.saved()))
    }

    fun cardsPending(payer: String): CardsPending? {
        val saved = catalog().optJSONObject("cardsPendingPayment") ?: return null
        val id = saved.text("orderId")?.takeIf(cardReference::matches)
        val cents = saved.whole("valueCents")?.takeIf { it in cardCents }
        require(saved.text("payer") == payer && id != null && cents != null) {
            "The saved card payment could not be opened."
        }
        return CardsPending(payer, id, cents)
    }

    fun saveCardsPending(pending: CardsPending?) {
        val next = catalog()
        if (pending == null) next.remove("cardsPendingPayment")
        else next.put("cardsPendingPayment", doc("orderId" to pending.orderId,
            "valueCents" to pending.valueCents, "payer" to pending.payer))
        vault.write(next)
    }

    fun save(wallet: JSONObject) {
        val next = catalog()
        val group = wallet.getString("group")
        require(walletIdPattern.matches(group))
        next.getJSONObject("wallets").put(group, wallet)
        vault.write(next)
    }

    fun businessProfile(origin: String): BusinessProfile? = catalog().optJSONObject("businessProfiles")
        ?.optJSONObject(origin)?.let(BusinessProfile::read)

    fun saveBusinessProfile(origin: String, profile: BusinessProfile) {
        val next = catalog()
        val profiles = next.optJSONObject("businessProfiles") ?: JSONObject()
        vault.write(next.put("businessProfiles", profiles.put(origin, profile.encode())))
    }

    fun walletProInvoice(origin: String, wallet: String): JSONObject? = catalog().optJSONObject("walletProInvoices")
        ?.optJSONObject(origin)?.optJSONObject(wallet)

    fun saveWalletPlanInvoice(origin: String, wallet: String, invoice: JSONObject) {
        require(walletIdPattern.matches(wallet))
        val next = catalog()
        val origins = next.optJSONObject("walletProInvoices") ?: JSONObject()
        val invoices = origins.optJSONObject(origin) ?: JSONObject()
        vault.write(next.put("walletProInvoices", origins.put(origin, invoices.put(wallet, invoice))))
    }

    fun recipients(): List<Recipient> = recipients(catalog())

    fun changeRecipient(previous: Recipient?, recipient: Recipient?) {
        val next = catalog()
        val updated = WalletRecipients.change(recipients(next), previous, recipient)
        vault.write(next.put("recipients", updated))
    }

    private fun recipients(snapshot: JSONObject): List<Recipient> {
        val saved = snapshot.optJSONObject("recipients")
        if (saved == null && snapshot.has("recipients")) {
            throw WalletFlowError("The saved address book could not be read. Its stored copy has been kept.")
        }
        return WalletRecipients.read(saved)
    }

    fun contacts(): List<DirectContact> {
        val saved = catalog().optJSONObject("contacts") ?: return emptyList()
        return saved.keys().asSequence().map { DirectContact.read(it, saved.getJSONObject(it)) }
            .sortedByDescending(DirectContact::openedAt).toList()
    }

    fun hasContact(id: String): Boolean = catalog().optJSONObject("contacts")?.has(id) == true

    fun contactProfile(): ContactIdentity {
        val next = catalog()
        next.optJSONObject("contactIdentity")?.let {
            return ContactIdentity(it.getString("signPk"), it.getString("signSk"))
        }
        val (publicKey, privateKey) = SeatSigner.generate()
        val identity = ContactIdentity(publicKey, privateKey)
        vault.write(next.put("contactIdentity", doc("signPk" to publicKey, "signSk" to privateKey)))
        return identity
    }

    fun saveContact(contact: DirectContact) {
        val next = catalog()
        val contacts = next.optJSONObject("contacts") ?: JSONObject()
        contacts.put(contact.id, contact.encode())
        vault.write(next.put("contacts", contacts))
    }

    fun removeContact(id: String) {
        val next = catalog()
        next.optJSONObject("contacts")?.remove(id)
        next.optJSONObject("messageReadMarks")?.remove(id)
        vault.write(next)
    }

    fun messageReadMarks(): Map<String, JSONObject> {
        val marks = catalog().optJSONObject("messageReadMarks") ?: return emptyMap()
        return marks.keys().asSequence().mapNotNull { id ->
            marks.optJSONObject(id)?.let { id to it }
        }.toMap()
    }

    fun saveMessageReadMarks(changed: Map<String, JSONObject>) {
        if (changed.isEmpty()) return
        val next = catalog()
        val marks = next.optJSONObject("messageReadMarks") ?: JSONObject()
        changed.forEach { (room, mark) -> marks.put(room, mark) }
        vault.write(next.put("messageReadMarks", marks))
    }

    fun networkMessageAccount(): JSONObject? {
        val catalog = catalog()
        if (!catalog.has("networkMessageAccount")) return null
        return catalog.optJSONObject("networkMessageAccount")
            ?: throw WalletFlowError("The saved messaging account could not be opened.")
    }

    fun messagingPlanIdentity(): BusinessIdentity {
        val next = catalog()
        next.optJSONObject("messagingPlanIdentity")?.let { return BusinessIdentity.read(it) }
        val identity = BusinessIdentity.create()
        vault.write(next.put("messagingPlanIdentity", identity.encode()))
        return identity
    }

    fun saveNetworkMessageAccount(account: JSONObject?) {
        val next = catalog()
        if (account == null) next.remove("networkMessageAccount")
        else next.put("networkMessageAccount", account)
        vault.write(next)
    }

    private fun catalog(): JSONObject {
        val held = vault.read()
        if (held?.whole("format") == 2L) {
            require(held.optJSONObject("wallets") != null) { "The saved wallet list is unreadable." }
            return held
        }
        val wallets = JSONObject()
        if (held != null) {
            val group = held.text("group")
            require(group != null && walletIdPattern.matches(group)) { "The saved wallet list is unreadable." }
            wallets.put(group, held)
        }
        return doc("format" to 2, "wallets" to wallets)
    }
}
