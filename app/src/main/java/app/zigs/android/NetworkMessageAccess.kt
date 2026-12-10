package app.zigs.android

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.json.JSONObject

internal enum class NetworkMessageAccess(val hint: String) {
    Allowed(""), ProRequired("Adding contacts and sending new messages are part of Pro."),
    Unavailable("Message access could not be verified. Check your connection and try again."),
}

internal enum class ProToolAccess { Allowed, ProRequired, Unavailable }

internal class ProToolPermission(private val outcome: ProToolAccess, private val expiresElapsed: Long? = null) {
    fun access(elapsed: Long = SystemClock.elapsedRealtime()): ProToolAccess =
        if (expiresElapsed != null && elapsed >= expiresElapsed) ProToolAccess.ProRequired else outcome

    fun refreshDelay(elapsed: Long = SystemClock.elapsedRealtime()): Long =
        expiresElapsed?.let { (it - elapsed).coerceIn(1_000L, 60_000L) } ?: 60_000L
}

internal data class PlanWallets(val ids: Set<String>, val profile: BusinessProfile?, val actor: BusinessIdentity?)

internal class WalletToolPlans(private val library: WalletLibrary, private val client: OkHttpClient) {
    suspend fun check(origin: HttpUrl, password: String): NetworkMessageAccess {
        val access = device(origin, password).access()
        return when (access) {
            ProToolAccess.Allowed -> NetworkMessageAccess.Allowed
            ProToolAccess.ProRequired -> NetworkMessageAccess.ProRequired
            ProToolAccess.Unavailable -> NetworkMessageAccess.Unavailable
        }
    }

    suspend fun wallet(origin: HttpUrl, password: String, wallet: String,
        actor: suspend () -> BusinessIdentity = { library.messagingPlanIdentity() }): ProToolPermission = verify(origin, password) {
        try {
            proToolPermission(it.walletPro(actor(), wallet))
        } catch (error: BusinessServiceError) {
            if (error.code == "plan_changed") ProToolPermission(ProToolAccess.Allowed) else throw error
        }
    }

    suspend fun device(origin: HttpUrl, password: String,
        local: suspend (String) -> PlanWallets = { savedWallets(it) }): ProToolPermission = verify(origin, password) {
        checkWallets(it, local(it.origin))
    }

    private suspend fun verify(origin: HttpUrl, password: String,
        check: suspend (BusinessClient) -> ProToolPermission): ProToolPermission {
        val service = BusinessClient(client, origin, password)
        return try {
            withTimeoutOrNull(12_000) {
                if (!service.toolPlansEnabled()) ProToolPermission(ProToolAccess.Allowed) else check(service)
            } ?: ProToolPermission(ProToolAccess.Unavailable)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            ProToolPermission(ProToolAccess.Unavailable)
        }
    }

    fun savedWallets(origin: String): PlanWallets {
        val wallets = library.wallets().filter { wallet ->
            val record = library.record(wallet.id)
            val savedOrigin = record?.text("relayUrl")?.toHttpUrlOrNull()?.newBuilder()?.encodedPath("/")?.query(null)
                ?.fragment(null)?.build()?.toString()
            origin == savedOrigin && record?.optJSONObject("local")?.text("keyPackage") != null
        }
        val ids = wallets.mapTo(linkedSetOf(), SavedWallet::id)
        return PlanWallets(ids, library.businessProfile(origin), if (ids.isEmpty()) null else library.messagingPlanIdentity())
    }

    private suspend fun checkWallets(service: BusinessClient, local: PlanWallets): ProToolPermission {
        val actor = local.actor ?: return ProToolPermission(ProToolAccess.ProRequired)
        if (hasBusinessWallet(service, local.profile, local.ids)) return ProToolPermission(ProToolAccess.Allowed)
        var unavailable = false
        for (wallet in local.ids) {
            try {
                val permission = proToolPermission(service.walletPro(actor, wallet))
                when (permission.access()) {
                    ProToolAccess.Allowed -> return permission
                    ProToolAccess.Unavailable -> unavailable = true
                    ProToolAccess.ProRequired -> Unit
                }
            } catch (error: BusinessServiceError) {
                if (error.code !in setOf("plan_changed", "access_denied")) unavailable = true
            }
        }
        return ProToolPermission(if (unavailable) ProToolAccess.Unavailable else ProToolAccess.ProRequired)
    }

    private suspend fun hasBusinessWallet(client: BusinessClient, profile: BusinessProfile?, wallets: Set<String>): Boolean {
        profile ?: return false
        return profile.businesses.any { id ->
            try {
                val snap = BusinessSnapshot.read(client.command(profile.identity, id, doc("type" to "business.snapshot")),
                    id, profile.identity.publicKey)
                snap.wallets.any { it.id in wallets }
            } catch (_: BusinessServiceError) {
                false
            }
        }
    }
}

internal fun activeMessagingPro(status: JSONObject): Boolean {
    return proToolPermission(status, 0).access(0) == ProToolAccess.Allowed
}

internal fun proToolPermission(status: JSONObject, elapsed: Long = SystemClock.elapsedRealtime()): ProToolPermission {
    val time = status.whole("serverTime")?.takeIf { it in 1..9_007_199_254_740_991L }
        ?: return ProToolPermission(ProToolAccess.Unavailable)
    if (status.has("pro") && status.isNull("pro")) return ProToolPermission(ProToolAccess.ProRequired)
    val plan = status.optJSONObject("pro")
    val end = plan?.whole("periodEnd")?.takeIf { it in 1..9_007_199_254_740_991L }
    if (plan?.text("status") !in setOf("active", "cancelled") || end == null) {
        return ProToolPermission(ProToolAccess.Unavailable)
    }
    return if (end > time) ProToolPermission(ProToolAccess.Allowed, elapsed + (end - time))
    else ProToolPermission(ProToolAccess.ProRequired)
}
