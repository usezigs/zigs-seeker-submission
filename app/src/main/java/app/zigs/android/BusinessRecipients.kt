package app.zigs.android

import org.json.JSONObject

internal enum class BusinessPaymentRoute(val wire: String, val label: String, val asset: SwapAsset, private val shape: Regex) {
    ZecShielded("zec-shielded", "Private Zcash", SwapAsset.Zec, Regex("(u1|utest1|uregtest1|zs1|ztestsapling1)[a-z0-9]{40,1020}")),
    ZecTransparent("zec-transparent", "Transparent Zcash", SwapAsset.Zec, Regex("(t1|t3|tm|t2)[1-9A-HJ-NP-Za-km-z]{30,36}")),
    SolPrivate("sol-private", "Private Solana", SwapAsset.Sol, Regex("solana-(mainnet|devnet):[a-f0-9]{198}")),
    SolPublic("sol-public", "Public Solana", SwapAsset.Sol, Regex("[1-9A-HJ-NP-Za-km-z]{32,44}"));

    fun accepts(address: String) = address.length <= 1024 && shape.matches(address)
}

internal enum class RecipientVisibility(val wire: String, val label: String) {
    Wallet("wallet", "This wallet"), Business("business", "Business-wide"),
}

private val labelControls = Regex("[\\u0000-\\u0008\\u000b-\\u001f\\u007f\\u202a-\\u202e\\u2066-\\u2069]")

internal data class BusinessDestination(
    val label: String = "", val route: BusinessPaymentRoute = BusinessPaymentRoute.ZecShielded,
    val address: String = "", val visibility: RecipientVisibility = RecipientVisibility.Wallet,
) {
    fun validated(): BusinessDestination {
        require(label.length <= 80) { "Enter a recipient label up to 80 characters." }
        val destination = address.trim()
        require(route.accepts(destination)) { "Check the full destination for the selected payment route." }
        return copy(label = label.replace(labelControls, "").trim().ifBlank { "Recipient" }, address = destination)
    }

    fun encode(): JSONObject = doc("label" to label, "asset" to route.asset.symbol, "route" to route.wire,
        "address" to address, "visibilityScope" to visibility.wire)

    companion object {
        fun read(row: JSONObject): BusinessDestination? {
            val route = BusinessPaymentRoute.entries.firstOrNull { it.wire == row.text("route") && it.asset.symbol == row.text("asset") }
                ?: return null
            val address = row.text("address")?.takeIf(route::accepts) ?: return null
            val visibility = RecipientVisibility.entries.firstOrNull { it.wire == row.text("visibilityScope") } ?: return null
            val label = row.text("label")?.takeIf { it.length in 1..80 } ?: return null
            return BusinessDestination(label, route, address, visibility)
        }
    }
}

internal data class PendingBusinessDestination(
    val destination: BusinessDestination, val actor: String, val operation: String, val oldAddress: String?,
)

internal data class BusinessRecipientRecord(
    val id: String, val walletId: String, val revision: Long, val destination: BusinessDestination?,
    val pending: PendingBusinessDestination?, val shared: Boolean, val proposer: String?,
) {
    val label get() = destination?.label ?: pending?.destination?.label ?: "Recipient"
    val usable get() = destination != null && pending == null

    companion object {
        fun read(row: JSONObject, wallet: String): BusinessRecipientRecord? {
            val id = row.text("id")?.takeIf(businessIdPattern::matches) ?: return null
            val revision = row.whole("revision")?.takeIf { it > 0 } ?: return null
            if (row.text("walletId") != wallet) return null
            val approved = BusinessDestination.read(row)
            val state = row.text("status")
            if ((state == "approved" && approved == null) || (state == "pending" && approved != null) ||
                state !in setOf("approved", "pending")) return null
            val shared = row.opt("managedElsewhere") == true
            val pendingFields = row.optJSONObject("pending")
            if (pendingFields == null && !row.isNull("pending")) return null
            val proposed = pendingFields?.let {
                val destination = BusinessDestination.read(it) ?: return null
                val actor = it.text("proposedBy")?.takeIf(businessKeyPattern::matches) ?: return null
                val operation = it.text("operationId")?.takeIf(businessIdPattern::matches) ?: return null
                val old = it.text("oldDestination")
                if (old != approved?.address) return null
                PendingBusinessDestination(destination, actor, operation, old)
            }
            if ((approved == null && proposed == null) || (shared && approved?.visibility != RecipientVisibility.Business)) return null
            val proposer = row.text("proposedBy")?.takeIf(businessKeyPattern::matches)
            return BusinessRecipientRecord(id, wallet, revision, approved, proposed, shared, proposer)
        }
    }
}

internal data class BusinessRecipientChange(
    val business: String, val wallet: String, val id: String, val operation: String,
    val expectedRevision: Long, val destination: BusinessDestination,
) {
    fun request(): JSONObject = destination.encode().put("type", "recipients.propose").put("walletId", wallet)
        .put("id", id).put("operationId", operation).put("expectedRevision", expectedRevision)

    fun store(): JSONObject = request().put("businessId", business).apply { remove("type") }

    companion object {
        fun read(row: JSONObject): BusinessRecipientChange {
            val business = row.getString("businessId")
            val wallet = row.getString("walletId")
            val id = row.getString("id")
            val operation = row.getString("operationId")
            val revision = row.whole("expectedRevision")
            require(businessIdPattern.matches(business) && walletIdPattern.matches(wallet) &&
                businessIdPattern.matches(id) && businessIdPattern.matches(operation) && revision != null && revision >= 0)
            return BusinessRecipientChange(business, wallet, id, operation, revision,
                checkNotNull(BusinessDestination.read(row)))
        }
    }
}

internal data class BusinessRecipientBook(
    val entries: List<BusinessRecipientRecord> = emptyList(),
    val cursor: String? = null,
    val attempt: BusinessRecipientChange? = null,
)

internal class BusinessRecipients(
    private val client: BusinessClient,
    private val save: (BusinessProfile) -> Unit,
) {
    suspend fun open(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String): BusinessRecipientBook {
        val listed = list(profile.identity, scope.id, wallet)
        val attempt = profile.recipientChange(scope.id, wallet) ?: return listed
        val current = listed.entries.firstOrNull { it.id == attempt.id && !it.shared } ?: find(profile, attempt)
        if (current != null && current.revision > attempt.expectedRevision) {
            save(profile.clearRecipientChange(attempt))
            return listed.withRecord(current)
        }
        return listed.copy(attempt = attempt)
    }

    suspend fun more(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String,
        previous: BusinessRecipientBook): BusinessRecipientBook {
        val cursor = previous.cursor ?: return previous
        val next = list(profile.identity, scope.id, wallet, cursor)
        return previous.copy(entries = (previous.entries + next.entries).distinctBy { it.id }, cursor = next.cursor)
    }

    suspend fun propose(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String,
        current: BusinessRecipientRecord?, input: BusinessDestination): BusinessRecipientBook {
        val desired = input.validated()
        val held = profile.recipientChange(scope.id, wallet)
        val attempt = held ?: BusinessRecipientChange(scope.id, wallet, current?.id ?: randomBytes(16).hex(),
            randomBytes(16).hex(), current?.revision ?: 0L, desired)
        require(attempt.destination == desired && (held == null || current == null || current.id == attempt.id)) {
            "Resume the saved recipient change before proposing another."
        }
        val stored = profile.withRecipientChange(attempt)
        save(stored)
        if (held != null) {
            val existing = find(stored, attempt)
            if (existing != null && existing.revision > attempt.expectedRevision) {
                val next = stored.clearRecipientChange(attempt)
                save(next)
                require(existing.matches(attempt, profile.identity.publicKey)) {
                    "This recipient changed. Review the current destination."
                }
                return open(next, scope, wallet).withRecord(existing)
            }
        }
        val response = try {
            client.command(profile.identity, scope.id, attempt.request())
        } catch (error: BusinessServiceError) {
            if (error.code in setOf("invalid_destination", "invalid_scope", "invalid_operation", "recipient_scope_conflict",
                    "record_changed", "access_denied", "subscription_inactive")) save(stored.clearRecipientChange(attempt))
            throw error
        }
        val result = BusinessRecipientRecord.read(response.getJSONObject("recipient"), wallet)
        require(result != null && result.matches(attempt, profile.identity.publicKey)) {
            "The recipient change could not be verified. Refresh the wallet to check its status."
        }
        val next = stored.clearRecipientChange(attempt)
        save(next)
        return open(next, scope, wallet).withRecord(result)
    }

    suspend fun approve(profile: BusinessProfile, scope: BusinessSnapshot, wallet: String,
        record: BusinessRecipientRecord): BusinessRecipientBook {
        val pending = checkNotNull(record.pending)
        require(!record.shared && pending.actor != profile.identity.publicKey) {
            "Another authorized reviewer must approve this destination."
        }
        val response = client.command(profile.identity, scope.id, doc("type" to "recipients.approve", "walletId" to wallet,
            "id" to record.id, "expectedRevision" to record.revision))
        val approved = BusinessRecipientRecord.read(response.getJSONObject("recipient"), wallet)
        require(approved?.id == record.id && approved.revision == record.revision + 1 &&
            approved.usable && approved.destination == pending.destination) { "The destination approval could not be verified." }
        return open(profile, scope, wallet).withRecord(approved)
    }

    private suspend fun find(profile: BusinessProfile, attempt: BusinessRecipientChange): BusinessRecipientRecord? {
        val cursor = "recipient:${attempt.wallet}:" + attempt.id.dropLast(1)
        return list(profile.identity, attempt.business, attempt.wallet, cursor).entries.firstOrNull { it.id == attempt.id && !it.shared }
    }

    private suspend fun list(identity: BusinessIdentity, business: String, wallet: String, cursor: String? = null): BusinessRecipientBook {
        val fields = doc("type" to "operations.snapshot", "walletId" to wallet, "collection" to "recipients")
        cursor?.let { fields.put("cursor", it) }
        val response = client.command(identity, business, fields)
        val entries = response.getJSONArray("records").documents().mapNotNull { BusinessRecipientRecord.read(it, wallet) }
        return BusinessRecipientBook(entries.distinctBy { it.id }, response.text("cursor"))
    }

    private fun BusinessRecipientRecord.matches(attempt: BusinessRecipientChange, actor: String): Boolean {
        if (id != attempt.id || walletId != attempt.wallet || shared) return false
        val review = pending
        return if (review != null) {
            revision == attempt.expectedRevision + 1 && review.actor == actor && review.operation == attempt.operation &&
                review.destination == attempt.destination
        } else {
            revision == attempt.expectedRevision + 2 && proposer == actor && destination == attempt.destination
        }
    }

    private fun BusinessRecipientBook.withRecord(record: BusinessRecipientRecord): BusinessRecipientBook =
        copy(entries = if (entries.any { it.id == record.id }) entries.map {
            if (it.id == record.id && it.revision <= record.revision) record else it
        }
            else listOf(record) + entries)
}
