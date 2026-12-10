package app.zigs.android

import org.json.JSONArray
import org.json.JSONObject

private const val websiteGrantLimit = 100
private const val websiteGrantField = "websiteGrants"
internal const val websiteGrantReadError = "Saved website permissions could not be read. Their stored copy was kept."

internal data class WebsiteGrant(val walletId: String, val origin: String, val address: String, val grantedAt: Long) {
    init {
        require(walletIdPattern.matches(walletId) && isWebsiteOrigin(origin) &&
            isWebsiteSolanaAddress(address) && grantedAt > 0) { websiteGrantReadError }
    }

    fun stored(): JSONObject = doc("walletId" to walletId, "origin" to origin, "address" to address,
        "chain" to "solana:mainnet", "at" to grantedAt)
}

internal data class WebsiteAccess(
    val grants: List<WebsiteGrant> = emptyList(), val unavailable: Boolean = false, val reservedOrigin: String? = null,
) {
    fun allows(origin: String): Boolean = !unavailable && (reservedOrigin == null || reservedOrigin == origin)
}

private const val websiteWalletOriginField = "websiteWalletOrigin"

internal fun JSONObject.websiteWalletOrigin(): String? {
    if (!has(websiteWalletOriginField)) return null
    val origin = text(websiteWalletOriginField)
    require(origin != null && isWebsiteOrigin(origin) && WalletRules.fromSaved(this).network == WalletNetwork.Mainnet) {
        websiteGrantReadError
    }
    return origin
}

internal fun JSONObject.reserveForWebsite(origin: String) {
    require(!has(websiteWalletOriginField) && isWebsiteOrigin(origin) &&
        opt("creating") == true && whole("seat") == 1L && WalletRules.fromSaved(this).network == WalletNetwork.Mainnet) {
        "Create the separate website wallet on Mainnet."
    }
    put(websiteWalletOriginField, origin)
}

internal fun isWebsiteSolanaAddress(value: String): Boolean =
    value.length in 32..44 && runCatching { NearBase58.decode(value, 32); true }.getOrDefault(false)

internal object WebsiteGrants {
    fun read(catalog: JSONObject, walletId: String): List<WebsiteGrant> {
        require(walletIdPattern.matches(walletId)) { websiteGrantReadError }
        val groups = groups(catalog)
        if (!groups.has(walletId)) return emptyList()
        val stored = groups.optJSONArray(walletId)
        require(stored != null && stored.length() <= websiteGrantLimit) { websiteGrantReadError }
        val rows = (0 until stored.length()).map { position -> readRow(stored.optJSONObject(position), walletId) }
        require(rows.map { it.origin }.distinct().size == rows.size) { websiteGrantReadError }
        return rows
    }

    fun grant(catalog: JSONObject, grant: WebsiteGrant): List<WebsiteGrant> {
        val rows = listOf(grant) + read(catalog, grant.walletId).filterNot { it.origin == grant.origin }
        require(rows.size <= websiteGrantLimit) { "Disconnect a website before adding another connection." }
        write(catalog, grant.walletId, rows)
        return rows
    }

    fun revoke(catalog: JSONObject, grant: WebsiteGrant): List<WebsiteGrant> {
        val rows = read(catalog, grant.walletId)
        val current = rows.firstOrNull { it.origin == grant.origin }
        require(current == null || current == grant) { "This website's permission changed. Review it again." }
        if (current == null) return rows
        val next = rows.filterNot { it == current }
        write(catalog, grant.walletId, next)
        return next
    }

    private fun readRow(value: JSONObject?, walletId: String): WebsiteGrant {
        require(value != null && value.length() == 5 && value.text("walletId") == walletId &&
            value.text("chain") == "solana:mainnet") { websiteGrantReadError }
        return WebsiteGrant(walletId, value.text("origin").orEmpty(), value.text("address").orEmpty(),
            value.whole("at") ?: 0L)
    }

    private fun groups(catalog: JSONObject): JSONObject = catalog.optJSONObject(websiteGrantField)
        ?: JSONObject().also { require(!catalog.has(websiteGrantField)) { websiteGrantReadError } }

    private fun write(catalog: JSONObject, walletId: String, rows: List<WebsiteGrant>) {
        val groups = groups(catalog)
        if (rows.isEmpty()) groups.remove(walletId)
        else groups.put(walletId, JSONArray(rows.map(WebsiteGrant::stored)))
        catalog.put(websiteGrantField, groups)
    }
}
