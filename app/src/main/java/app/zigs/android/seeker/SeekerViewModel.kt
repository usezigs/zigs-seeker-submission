package app.zigs.android.seeker

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.solanamobile.seekerconnect.DappIdentity
import com.solanamobile.seekerconnect.SeekerConnect
import com.solanamobile.seekerconnect.SeekerConnectConfig
import com.solanamobile.seekerconnect.SeekerConnectException
import com.solanamobile.seekerconnect.SeekerSignAndSendOptions
import com.solanamobile.seekerconnect.SeekerSignInPayload
import com.solanamobile.seekerconnect.WalletAvailability
import com.solanamobile.seekerconnect.android.MwaSeekerLink
import com.solanamobile.seekerconnect.android.SharedPreferencesAuthorizationCache
import com.solanamobile.seekerconnect.compose.SeekerConnectDialogState
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal enum class SeekerNetwork(val chain: String, val rpc: String, val label: String, val explorer: String) {
    Mainnet("solana:mainnet", "https://api.mainnet-beta.solana.com", "Mainnet · real SOL", ""),
    Devnet("solana:devnet", "https://api.devnet.solana.com", "Devnet · test SOL", "?cluster=devnet"),
}

internal fun fundingNetwork(saved: String?): SeekerNetwork =
    SeekerNetwork.entries.firstOrNull { it.name == saved } ?: SeekerNetwork.Devnet

internal sealed interface FundingStatus {
    data class Sent(val signature: String, val network: SeekerNetwork, val confirmed: Boolean,
        val statusNote: String? = null) : FundingStatus
    data class Failed(val reason: String) : FundingStatus
}

internal enum class SeekerPage { Home, Airgap, Nfc }

internal data class SeekerState(
    val page: SeekerPage? = null,
    val availability: WalletAvailability = WalletAvailability.NONE,
    val network: SeekerNetwork = SeekerNetwork.Devnet,
    val address: String? = null,
    val domain: String? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val funding: FundingStatus? = null,
    val verified: Boolean = false,
    val proWallets: Set<String> = emptySet(),
    val proLimit: Int = 10,
) {
    val certified: Boolean get() = availability == WalletAvailability.CERTIFIED
    fun hasPro(walletId: String?) = walletId != null && walletId in proWallets
}

// Seeker Connect for funding and Sign-In With Solana, and the Genesis Token check for complimentary Pro.
// Nothing here holds or derives Zigs wallet keys.
internal class SeekerViewModel(application: Application) : AndroidViewModel(application) {
    val dialogs = SeekerConnectDialogState()
    private val api = SeekerApi()
    private val prefs = application.getSharedPreferences("zigs-seeker", Context.MODE_PRIVATE)
    private val connections = SeekerNetwork.entries.associateWith { network ->
        SeekerConnect(SeekerConnectConfig(identity = DappIdentity("Zigs", "https://app.zigs.app", "favicon.ico"),
            chain = network.chain), MwaSeekerLink(application),
            SharedPreferencesAuthorizationCache(application, "zigs-seeker-${network.name.lowercase()}"), dialogs)
    }
    private val initialNetwork = fundingNetwork(prefs.getString("network", null))
    private val mutable = MutableStateFlow(SeekerState(
        availability = connections.getValue(initialNetwork).walletAvailability(),
        network = initialNetwork,
        verified = prefs.getBoolean("verified", false),
        proWallets = prefs.getStringSet("pro-wallets", emptySet()).orEmpty()))
    val state: StateFlow<SeekerState> = mutable.asStateFlow()

    private fun connection() = connections.getValue(state.value.network)

    init {
        connections.forEach { (network, link) ->
            link.authorization.onEach { auth ->
                if (network == state.value.network) {
                    val addr = auth?.accounts?.firstOrNull()?.address
                    mutable.update { it.copy(address = addr, domain = if (addr == it.address) it.domain else null) }
                    if (addr != null) resolveOwnDomain(addr)
                }
            }.launchIn(viewModelScope)
            viewModelScope.launch { runCatching { link.restore() } }
        }
    }

    private fun resolveOwnDomain(address: String) = viewModelScope.launch {
        val name = api.domainFor(address) ?: return@launch
        mutable.update { if (it.address == address) it.copy(domain = name) else it }
    }

    fun refreshAvailability() = mutable.update { it.copy(availability = connection().walletAvailability()) }

    fun open() {
        mutable.value = mutable.value.copy(page = SeekerPage.Home)
    }

    fun openAirgap() {
        mutable.value = mutable.value.copy(page = SeekerPage.Airgap)
    }

    fun openNfc() {
        mutable.value = mutable.value.copy(page = SeekerPage.Nfc)
    }

    fun back() {
        val page = mutable.value.page
        mutable.value = mutable.value.copy(page = if (page == SeekerPage.Airgap || page == SeekerPage.Nfc) SeekerPage.Home else null)
    }

    fun selectNetwork(network: SeekerNetwork) {
        prefs.edit().putString("network", network.name).apply()
        val addr = connections.getValue(network).authorization.value?.accounts?.firstOrNull()?.address
        mutable.update { it.copy(network = network, funding = null, error = null, address = addr,
            domain = if (addr == it.address) it.domain else null) }
        if (addr != null) resolveOwnDomain(addr)
    }

    fun connect(host: ComponentActivity) = run { connection().connect(host) }

    fun disconnect() = run { connection().disconnect() }

    fun fund(host: ComponentActivity, destination: String, sol: String) = run {
        mutable.update { it.copy(funding = null) }
        val network = state.value.network
        val link = connections.getValue(network)
        val from = (link.authorization.value ?: link.connect(host)).accounts.first().address
        val target = if (destination.trim().lowercase().endsWith(".skr")) api.resolveDomain(destination) else destination.trim()
        val lamports = SolanaTransfer.lamports(sol)
        val tx = SolanaTransfer.build(Base58.publicKey(from), Base58.publicKey(target), lamports,
            SolanaRpc.latestBlockhash(network))
        val signature = Base58.encode(link.signAndSendTransactions(host, listOf(tx),
            SeekerSignAndSendOptions(commitment = "confirmed")).single())
        val receipt = FundingStatus.Sent(signature, network, confirmed = false)
        mutable.update { it.copy(funding = receipt) }
        var note = "Confirmation is still pending. Check Explorer before sending again."
        for (attempt in 1..20) {
            when (try { SolanaRpc.status(network, signature) } catch (_: SolanaRpcError) { null }) {
                "confirmed" -> {
                    mutable.update { it.copy(funding = receipt.copy(confirmed = true)) }
                    return@run
                }
                "failed" -> {
                    note = "The transaction failed on Solana. Open the receipt for details."
                    break
                }
                else -> delay(1500)
            }
        }
        mutable.update { it.copy(funding = receipt.copy(statusNote = note)) }
    }

    // Seeker Genesis Tokens exist only on mainnet, so sign-in always uses the mainnet authorization.
    fun verifySeeker(host: ComponentActivity, walletIds: List<String>) = run {
        require(walletIds.isNotEmpty()) { "Create or open a Zigs wallet first." }
        val challenge = api.challenge()
        val signed = connections.getValue(SeekerNetwork.Mainnet).signIn(host, SeekerSignInPayload(
            domain = challenge.domain, statement = challenge.statement, uri = challenge.uri,
            version = challenge.version, chainId = challenge.chainId, nonce = challenge.nonce,
            issuedAt = challenge.issuedAt, expirationTime = challenge.expirationTime))
        val grant = api.verify(challenge, signed.address, signed.signature, signed.signedMessage,
            walletIds.take(state.value.proLimit))
        val wallets = state.value.proWallets + grant.granted
        prefs.edit().putBoolean("verified", true).putStringSet("pro-wallets", wallets).apply()
        mutable.update { it.copy(verified = true, proWallets = wallets, proLimit = grant.limit) }
    }

    fun refreshPro(walletId: String) = viewModelScope.launch {
        val active = runCatching { api.hasSeekerPro(walletId) }.getOrNull() ?: return@launch
        val wallets = if (active) state.value.proWallets + walletId else state.value.proWallets - walletId
        prefs.edit().putStringSet("pro-wallets", wallets).apply()
        mutable.update { it.copy(proWallets = wallets) }
    }

    private fun run(action: suspend () -> Unit) = viewModelScope.launch {
        if (state.value.busy) return@launch
        mutable.update { it.copy(busy = true, error = null) }
        try {
            action()
        } catch (error: SeekerConnectException) {
            mutable.update { it.copy(error = connectMessage(error)) }
        } catch (error: SeekerApiError) {
            mutable.update { it.copy(error = error.message) }
        } catch (error: IllegalArgumentException) {
            mutable.update { it.copy(error = error.message) }
        } catch (error: SolanaRpcError) {
            mutable.update { it.copy(error = error.message) }
        } finally {
            mutable.update { it.copy(busy = false) }
        }
    }

    private fun connectMessage(error: SeekerConnectException): String = when (error.code.name) {
        "AUTHORIZATION_DECLINED", "REQUEST_DECLINED", "CANCELLED" -> "You declined in your wallet. Nothing was sent."
        "NO_WALLET_FOUND" -> "No Solana wallet app is installed. On a Seeker, use Seed Vault Wallet."
        "ASSOCIATION_FAILED", "SESSION_CLOSED" -> "Zigs lost the connection to your wallet. Try again."
        else -> "The wallet could not finish the request. Check wallet activity before trying again."
    }
}

internal class SolanaRpcError(message: String) : Exception(message)

internal object SolanaRpc {
    private val http = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()

    suspend fun latestBlockhash(network: SeekerNetwork): ByteArray =
        Base58.publicKey(call(network, "getLatestBlockhash", JSONArray().put(JSONObject().put("commitment", "confirmed")))
            .getJSONObject("value").getString("blockhash"))

    suspend fun status(network: SeekerNetwork, signature: String): String? {
        val status = call(network, "getSignatureStatuses", JSONArray().put(JSONArray().put(signature)))
            .getJSONArray("value").optJSONObject(0) ?: return null
        if (!status.isNull("err")) return "failed"
        return if (status.optString("confirmationStatus") in setOf("confirmed", "finalized")) "confirmed" else null
    }

    private suspend fun call(network: SeekerNetwork, method: String, params: JSONArray): JSONObject =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method).put("params", params)
            val text = try {
                http.newCall(Request.Builder().url(network.rpc)
                    .post(body.toString().toRequestBody("application/json".toMediaType())).build()).execute()
                    .use { if (it.isSuccessful) it.body?.string() else null }
            } catch (_: IOException) {
                null
            } ?: throw SolanaRpcError("Zigs could not reach Solana ${network.name.lowercase()}. Try again.")
            JSONObject(text).optJSONObject("result") ?: throw SolanaRpcError("Solana returned an error. Try again.")
        }
}
