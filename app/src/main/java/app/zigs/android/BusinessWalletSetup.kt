package app.zigs.android

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

internal const val businessWalletSetupField = "businessWalletSetup"

internal data class BusinessWalletCreation(
    val scope: String, val actor: String, val operation: String, val origin: String, val attached: Boolean = false,
) {
    fun encode(): JSONObject = doc("scope" to scope, "actor" to actor, "operation" to operation,
        "origin" to origin, "attached" to attached)

    companion object {
        fun read(row: JSONObject): BusinessWalletCreation {
            val result = BusinessWalletCreation(row.getString("scope"), row.getString("actor"),
                row.getString("operation"), row.getString("origin"), row.opt("attached") == true)
            require(businessIdPattern.matches(result.scope) && businessKeyPattern.matches(result.actor) &&
                businessIdPattern.matches(result.operation))
            return result
        }
    }
}

internal fun JSONObject.businessWalletCreation(): BusinessWalletCreation? =
    optJSONObject("local")?.optJSONObject(businessWalletSetupField)?.let(BusinessWalletCreation::read)

internal class BusinessWalletSetup(private val service: BusinessClient, private val identity: BusinessIdentity) {
    suspend fun finish(wallet: SharedWallet, ceremony: WalletSetup, plan: BusinessWalletCreation) {
        require(wallet.index == 1 && wallet.fileSetup == null && !plan.attached &&
            plan.origin == service.origin && plan.actor == identity.publicKey && wallet.businessWalletCreation == plan) {
            "Open the saved Business wallet from its original connection."
        }
        wallet.relay.awaitSnapshot()
        val records = wallet.records()
        val root = records.root ?: publish(wallet, ceremony, plan)
        require(root.text("createdBy") == wallet.local.text("uid") && root.text("name") == wallet.walletName &&
            WalletRules.from(root) == wallet.rules) { "The saved wallet and the relay’s wallet details differ." }

        val fields = doc("type" to "wallet.attach", "walletId" to wallet.group, "operationId" to plan.operation,
            "label" to wallet.walletName)
        val reply = service.command(identity, plan.scope, fields)
        val assignment = reply.optJSONObject("wallet")
        val verified = assignment?.optJSONObject("plan")
        require(assignment != null && assignment.matches(wallet, plan, "attached") &&
            assignment.text("label") == wallet.walletName && verified?.text("kind") == "business" &&
            verified.text("businessId") == plan.scope && (verified.whole("revision") ?: 0L) > 0) {
            "The Business service has yet to confirm this wallet slot."
        }
        wallet.saveLocal(businessWalletSetupField to plan.copy(attached = true).encode())
    }

    private suspend fun publish(wallet: SharedWallet, ceremony: WalletSetup, plan: BusinessWalletCreation): JSONObject {
        require(wallet.creating) { "The wallet details are unavailable. Resume the saved setup when the relay is ready." }
        val fields = doc("type" to "wallet.reserve", "mode" to "new", "walletId" to wallet.group, "operationId" to plan.operation)
        val slot = service.command(identity, plan.scope, fields).optJSONObject("reservation")
        require(slot != null && slot.matches(wallet, plan, "reserved") && (slot.whole("expiresAt") ?: 0L) > nowMillis()) {
            "The Business wallet slot could not be verified. Resume this setup to try again."
        }
        val observed = wallet.records()
        observed.root?.let { return it }
        ceremony.advance(observed)
        return withTimeout(8_000) {
            var root = wallet.records().root
            while (root == null) {
                delay(100)
                root = wallet.records().root
            }
            root
        }
    }

    private fun JSONObject.matches(wallet: SharedWallet, plan: BusinessWalletCreation, status: String): Boolean =
        text("id") == wallet.group && text("operationId") == plan.operation && text("actor") == plan.actor &&
            text("mode") == "new" && text("status") == status
}
