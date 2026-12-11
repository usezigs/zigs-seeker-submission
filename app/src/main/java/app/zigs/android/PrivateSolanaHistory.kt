package app.zigs.android

import java.math.BigDecimal
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal data class PrivateSolanaBalance(
    val slot: Long, val sol: String, val usdc: String, val legacySol: String,
    val indexedDeposits: Map<String, Long> = emptyMap(),
)

internal sealed interface PrivateSolanaFunds {
    val balance: PrivateSolanaBalance?
    data class Reading(override val balance: PrivateSolanaBalance?) : PrivateSolanaFunds
    data class Ready(override val balance: PrivateSolanaBalance) : PrivateSolanaFunds
    data class Unavailable(override val balance: PrivateSolanaBalance?) : PrivateSolanaFunds
}

internal class PrivateSolanaHistory(
    private val client: OkHttpClient,
    private val provider: HttpUrl,
    private val origin: String? = null,
    private val indexer: HttpUrl? = null,
) {
    private val chain = PublicSolanaRpc(client, provider, origin)

    fun verifyIndexer() {
        val probe = doc("tags" to JSONArray().put("11111111111111111111111111111111"), "limit" to 1)
        val indexed = historyPage(doc("method" to "getEncryptedUtxosByTags", "params" to probe))
        require((indexed.optJSONObject("context")?.whole("slot") ?: -1L) >= 0L && indexed.optJSONArray("data") != null) {
            "The provider does not have the shielded Solana indexer."
        }
    }

    suspend fun read(
        identity: PrivateSolanaIdentity, seed: String, group: String, deposits: Map<String, Long> = emptyMap(),
    ): PrivateSolanaBalance = scan(identity, seed, group, deposits, emptyList()).let {
        it.toBalance(it.getLong("slot"))
    }

    suspend fun spendInputs(identity: PrivateSolanaIdentity, seed: String, group: String, ids: List<String>): JSONObject {
        require(ids.isNotEmpty())
        return scan(identity, seed, group, emptyMap(), ids)
    }

    suspend fun historicalInputs(identity: PrivateSolanaIdentity, seed: String, group: String, ids: List<String>): JSONObject {
        require(ids.isNotEmpty())
        return scan(identity, seed, group, emptyMap(), ids, historical = true)
    }

    suspend fun preparePayment(
        identity: PrivateSolanaIdentity, seed: String, group: String, draft: JSONObject, prover: PrivateSolanaProver,
    ): JSONObject = scan(identity, seed, group, emptyMap(), emptyList(), draft, prover)

    private suspend fun scan(
        identity: PrivateSolanaIdentity, seed: String, group: String, deposits: Map<String, Long>, inputs: List<String>,
        draft: JSONObject? = null, prover: PrivateSolanaProver? = null, historical: Boolean = false,
    ): JSONObject {
        val config = identity.mode.config()
        chain.verifyGenesis(config.getString("genesis"))
        val slot = chain.finalizedSlot()
        val address = identity.address.removePrefix("solana-mainnet:")
        val registry = PrivateSolanaScanEngine.call("registry", JSONObject.quote(identity.mode.label)) as String
        val asset = chain.privateAssetRegistration(registry, slot)
        val arguments = doc("tip" to slot, "label" to identity.mode.label, "seed" to seed, "group" to group,
            "address" to address, "assetRegistry" to (asset ?: JSONObject.NULL),
            "deposits" to JSONObject(deposits), "inputIds" to JSONArray(inputs), "historicalInputs" to historical)
        draft?.let { arguments.put("draft", it) }
        val begun = PrivateSolanaScanEngine.call("begin", arguments.toString()) as JSONObject
        val id = begun.getLong("id")
        try {
            var next = begun.getJSONObject("request")
            repeat(2_048) {
                currentCoroutineContext().ensureActive()
                val page = historyPage(next)
                currentCoroutineContext().ensureActive()
                val input = JSONArray().put(id).put(page.toString())
                val advanced = PrivateSolanaScanEngine.call("page", input.toString()) as JSONObject
                val balance = advanced.optJSONObject("balance")
                if (balance != null) {
                    require(balance.whole("slot") == slot)
                    return balance
                }
                advanced.optJSONArray("proofReads")?.let { steps ->
                    return makePaymentProof(id, steps, checkNotNull(prover))
                }
                next = advanced.getJSONObject("request")
            }
            throw WalletFlowError("The private Solana history exceeded this sync’s page limit.")
        } finally {
            PrivateSolanaScanEngine.call("close", id.toString())
        }
    }

    private suspend fun makePaymentProof(id: Long, steps: JSONArray, prover: PrivateSolanaProver): JSONObject {
        require(steps.length() == 2)
        val reads = JSONArray().put(id)
        for (index in 0 until steps.length()) {
            currentCoroutineContext().ensureActive()
            reads.put(historyPage(steps.getJSONObject(index)))
        }
        currentCoroutineContext().ensureActive()
        val witness = PrivateSolanaScanEngine.call("witness", reads.toString()) as JSONObject
        val proof = prover.prove(witness.getString("request"))
        val input = JSONArray().put(id).put(proof)
        return PrivateSolanaScanEngine.call("finishPayment", input.toString()) as JSONObject
    }

    private fun historyPage(step: JSONObject): JSONObject {
        val method = step.getString("method")
        require(method in historyMethods)
        val payload = doc("jsonrpc" to "2.0", "id" to 1, "method" to method, "params" to step.getJSONObject("params"))
        val target = indexer ?: provider.newBuilder().encodedPath("/v1/spr").addPathSegment(method).build()
        val request = Request.Builder().url(target).post(payload.toString().toRequestBody("application/json".toMediaType()))
            .apply { origin?.let { header("Origin", it) } }.build()
        return client.newCall(request).execute().use { response ->
            require(response.isSuccessful) { "The private Solana indexer did not answer." }
            val data = response.body?.byteStream()?.readNBytes(maxPageBytes + 1)
            require(data != null && data.size <= maxPageBytes) { "The private Solana indexer response was too large." }
            val body = JSONObject(data.decodeToString(throwOnInvalidSequence = true))
            require(body.text("jsonrpc") == "2.0" && body.whole("id") == 1L && !body.has("error")) {
                "The private Solana indexer could not read this history."
            }
            body.getJSONObject("result")
        }
    }

    private fun JSONObject.toBalance(slot: Long): PrivateSolanaBalance {
        fun amount(field: String, decimals: Int) =
            BigDecimal(getString(field)).movePointLeft(decimals).stripTrailingZeros().toPlainString()
        val deposits = getJSONObject("deposits")
        val indexed = deposits.keys().asSequence().associateWith { deposits.getLong(it) }
        return PrivateSolanaBalance(slot, amount("lamports", 9), amount("usdc", 6), amount("legacyLamports", 9), indexed)
    }

    private companion object {
        const val maxPageBytes = 2 * 1_024 * 1_024
        val historyMethods = setOf("getShieldedTransactionsByTags", "getEncryptedUtxosByTags",
            "getShieldedTransactionsByNullifiers", "getMerkleProofs", "getNonInclusionProofs")
    }
}

internal object PrivateSolanaScanEngine {
    init { System.loadLibrary("zigs_android_sol_scan") }

    private external fun dispatch(method: ByteArray, arguments: ByteArray): ByteArray

    fun call(method: String, input: String): Any {
        val raw = dispatch(method.encodeToByteArray(), input.encodeToByteArray())
        val answer = JSONObject(raw.decodeToString(throwOnInvalidSequence = true))
        answer.text("err")?.let { throw EngineError(it) }
        return answer.get("ok")
    }
}
