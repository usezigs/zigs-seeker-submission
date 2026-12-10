package app.zigs.android

import java.math.BigDecimal
import java.math.BigInteger
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal data class PublicSolanaBalance(
    val sol: String, val usdc: String?, val fees: String, val usdcError: String? = null,
)

internal enum class PublicSolanaBalanceRead { Reading, Unavailable }

internal data class SolanaReceipt(val state: String, val slot: Long? = null) {
    val settled: Boolean get() = state == "confirmed" || state == "failed"
}

internal data class SolanaBlockhash(val key: String, val lastHeight: Long)
internal data class SolanaObservedTransaction(val slot: Long, val failed: Boolean)
internal data class FinalizedPrivateExecution(val slot: Long, val blockTime: Long, val wire: ByteArray)
internal data class FinalizedProposalSignature(val txId: String, val slot: Long)

internal class PublicSolanaRpc(private val client: OkHttpClient, private val url: HttpUrl, private val origin: String? = null,
    private val network: WalletNetwork = WalletNetwork.Mainnet) {
    private fun config() = SolanaEngine.document("publicConfig", network.solanaCluster)
    fun balances(wallet: PublicSolanaIdentity): PublicSolanaBalance {
        val config = config()
        verifyGenesis()
        val sol = balance(wallet.address)
        val fees = balance(wallet.feeAddress)
        return try {
            PublicSolanaBalance(sol, usdc(wallet, config), fees)
        } catch (_: Exception) {
            PublicSolanaBalance(sol, null, fees, "The USDC balance could not be verified.")
        }
    }

    fun verifyGenesis(expected: String = config().getString("genesis")): String {
        val genesis = rpc("getGenesisHash", JSONArray()) as? String
        require(genesis == expected) {
            "The Solana service is on a different network."
        }
        return SolanaPaymentWire.addressKey(checkNotNull(genesis))
    }

    fun verifyPrivatePrograms(mode: SolanaSetupMode): String {
        require(mode.isPrivate)
        val config = mode.config()
        val genesis = verifyGenesis(config.getString("genesis"))
        val contractAccounts = accounts(listOf(config.getString("approvalProgram"), config.getString("poolProgram")))
        require(contractAccounts.all { it?.text("owner") == config.getString("loader") && it?.opt("executable") == true }) {
            "The private Solana programs could not be verified on ${mode.networkLabel}."
        }
        return genesis
    }

    fun verifyPrivateProver(mode: SolanaSetupMode): String {
        val genesis = verifyPrivatePrograms(mode)
        // These are the web prover’s pinned pool ProgramData and deployment slots.
        val programData = "CMV9fRyA66cwi1ce4bynyXR9zDU7f99gXZWCUNesp8xr"
        val pinnedSlot = if (mode == SolanaSetupMode.PrivateMainnet) 467_127_839L else 520_179_383L
        val options = doc("commitment" to "confirmed", "encoding" to "base64",
            "dataSlice" to doc("offset" to 4, "length" to 8))
        val reply = objectResult("getAccountInfo", JSONArray().put(programData).put(options))
        val info = reply.optJSONObject("value")
        val loader = mode.config().getString("loader")
        val bytes = info?.takeIf { it.text("owner") == loader && it.opt("executable") == false }?.let(::accountData)
        val slot = bytes?.takeIf { it.size == 8 }?.let {
            java.nio.ByteBuffer.wrap(it).order(java.nio.ByteOrder.LITTLE_ENDIAN).long
        }
        require(slot == pinnedSlot) { "This version of local proving could not verify the Solana pool deployment." }
        return genesis
    }

    fun finalizedSlot(): Long = (rpc("getSlot", JSONArray().put(doc("commitment" to "finalized"))) as? Number)
        ?.toString()?.toLongOrNull()?.takeIf { it > 0 }
        ?: throw WalletFlowError("The Solana service did not return a finalized slot.")

    fun privateAssetRegistration(address: String, slot: Long): JSONObject? {
        val options = doc("commitment" to "finalized", "encoding" to "base64", "minContextSlot" to slot)
        val reply = objectResult("getAccountInfo", JSONArray().put(address).put(options))
        require((reply.getJSONObject("context").whole("slot") ?: -1) >= slot && reply.has("value")) {
            "The Solana service did not check shielded USDC at the wallet’s slot."
        }
        return if (reply.isNull("value")) null else reply.getJSONObject("value")
    }

    fun privatePaymentAccounts(terms: JSONObject, slot: Long): JSONObject {
        val common = doc("commitment" to "confirmed", "encoding" to "base64", "minContextSlot" to slot)
        val treeOptions = common.copyDoc().put("dataSlice", doc("offset" to 0, "length" to 16))
        val tree = paymentAccount(terms.getString("tree"), treeOptions, slot)
            ?: throw WalletFlowError("The private Solana tree fee is unavailable.")
        val evidence = doc("feePerTree" to PrivateSolanaScanEngine.call("treeFee", tree.toString()))
        terms.text("account")?.let { address ->
            val proposal = paymentAccount(address, common, slot)
                ?: throw WalletFlowError("The proposal account is unavailable. Check again.")
            evidence.put("proposal", chainAccount(proposal))
        }
        terms.text("recipient")?.let { recipient ->
            evidence.put("rentMinimum", minimumRent(0))
            paymentAccount(recipient, common, slot)?.let { evidence.put("recipient", chainAccount(it)) }
        }
        return evidence
    }

    fun minimumRent(space: Int): Long {
        require(space >= 0)
        val rent = rpc("getMinimumBalanceForRentExemption", JSONArray().put(space).put(commitment))
        return (rent as? Number)?.toString()?.toLongOrNull()?.takeIf { it >= 0 }
            ?: throw WalletFlowError("The Solana account funding requirement was unreadable.")
    }

    private fun paymentAccount(address: String, options: JSONObject, slot: Long): JSONObject? {
        val reply = objectResult("getAccountInfo", JSONArray().put(address).put(options))
        require((reply.getJSONObject("context").whole("slot") ?: -1) >= slot && reply.has("value")) {
            "The Solana service returned an older account read."
        }
        return if (reply.isNull("value")) null else reply.getJSONObject("value")
    }

    fun privateProposalMatches(address: String, owner: String, data: String, slot: Long): Boolean {
        val options = doc("commitment" to "finalized", "encoding" to "base64", "minContextSlot" to slot)
        val info = paymentAccount(address, options, slot) ?: return false
        return info.text("owner") == owner && info.opt("executable") == false && accountData(info).hex() == data
    }

    fun privateProposalExists(address: String): Boolean {
        val options = doc("commitment" to "confirmed", "encoding" to "base64", "dataSlice" to doc("offset" to 0, "length" to 0))
        return paymentAccount(address, options, 0) != null
    }

    fun latestBlockhash(): SolanaBlockhash {
        val value = objectResult("getLatestBlockhash", JSONArray().put(commitment)).getJSONObject("value")
        val key = SolanaPaymentWire.addressKey(value.getString("blockhash"))
        val height = value.whole("lastValidBlockHeight")?.takeIf { it > 0 }
            ?: throw WalletFlowError("The Solana service did not return a block height.")
        return SolanaBlockhash(key, height)
    }

    fun blockHeight(finalized: Boolean = false): Long = (rpc("getBlockHeight",
        JSONArray().put(if (finalized) doc("commitment" to "finalized") else commitment)) as? Number)?.toString()
        ?.toLongOrNull()?.takeIf { it >= 0 } ?: throw WalletFlowError("The Solana block height was unreadable.")

    fun accounts(addresses: List<String>): List<JSONObject?> {
        require(addresses.size in 1..100)
        val options = doc("commitment" to "confirmed", "encoding" to "base64")
        val values = objectResult("getMultipleAccounts", JSONArray().put(JSONArray(addresses)).put(options))
            .getJSONArray("value")
        require(values.length() == addresses.size) { "The Solana service returned a different set of accounts." }
        return (0 until values.length()).map { if (values.isNull(it)) null else values.getJSONObject(it) }
    }

    fun readChain(intent: String, pins: String): String {
        val genesis = verifyGenesis()
        val rows = SolanaEngine.call("plain_reads", intent, pins).lines().map { it.split('\t') }
        require(rows.all { it.size == 3 }) { "The Solana engine could not read this payment." }
        val accounts = accounts(rows.map { it[2] })
        val rents = listOf(0, 80, 165).map { space ->
            val rent = rpc("getMinimumBalanceForRentExemption", JSONArray().put(space).put(commitment))
            (rent as? Number)?.toString()?.toLongOrNull()?.takeIf { it >= 0 }?.toString()
                ?: throw WalletFlowError("The Solana account funding requirement was unreadable.")
        }
        val raw = JSONArray()
        accounts.forEach { account -> raw.put(account?.let(::chainAccount) ?: JSONObject.NULL) }
        return SolanaEngine.call("publicChain", intent, pins, genesis, rents[0], rents[1], rents[2], raw.toString())
    }

    private fun chainAccount(account: JSONObject): JSONObject = doc(
        "owner" to SolanaPaymentWire.addressKey(account.getString("owner")),
        "lamports" to (account.whole("lamports")?.takeIf { it >= 0 }
            ?: throw WalletFlowError("The Solana account balance was unreadable.")),
        "executable" to (account.opt("executable") as? Boolean
            ?: throw WalletFlowError("The Solana account type was unreadable.")),
        "data" to accountData(account).hex(),
    )

    fun nonceValue(account: JSONObject, group: String): String? {
        if (account.text("owner") != "11111111111111111111111111111111") return null
        val data = accountData(account)
        if (data.size != 80) return null
        return try { SolanaEngine.call("publicNonceValue", data.hex(), group) } catch (_: EngineError) { null }
    }

    fun simulate(transaction: String) {
        simulateValue(transaction, signed = true)
    }

    private fun simulateValue(transaction: String, signed: Boolean): JSONObject {
        val options = doc("encoding" to "base64", "sigVerify" to signed, "replaceRecentBlockhash" to false,
            "commitment" to "confirmed")
        val value = objectResult("simulateTransaction", JSONArray().put(transaction).put(options)).getJSONObject("value")
        require(value.has("err") && value.isNull("err")) { "The Solana network rejected the transaction simulation." }
        return value
    }

    fun depositFee(message: ByteArray): Long {
        val quote = try {
            objectResult("getFeeForMessage", JSONArray().put(message.base64()).put(commitment)).whole("value")
        } catch (_: Exception) {
            null
        }
        // Some V1-capable servers expose the fee in simulation instead.
        return (quote ?: simulateValue((message + ByteArray(64)).base64(), signed = false).whole("fee"))
            ?.takeIf { it > 0 } ?: throw WalletFlowError("The Solana network fee could not be checked.")
    }

    fun depositFeeFunds(address: String): Long =
        verifiedFeeFunds(address) ?: throw WalletFlowError("Add SOL to this device’s fee address first.")

    fun verifiedFeeFunds(address: String): Long? {
        val account = accounts(listOf(address)).single() ?: return null
        require(account.text("owner") == "11111111111111111111111111111111" &&
            account.opt("executable") == false && accountData(account).isEmpty()) {
            "The Solana fee address could not be verified."
        }
        return account.whole("lamports")?.takeIf { it >= 0 }
            ?: throw WalletFlowError("The Solana fee address balance could not be checked.")
    }

    fun finalizedTransaction(txId: String, signed: String): SolanaObservedTransaction? {
        val options = doc("commitment" to "finalized", "encoding" to "base64", "maxSupportedTransactionVersion" to 1)
        val result = rpc("getTransaction", JSONArray().put(txId).put(options))
        if (result === JSONObject.NULL) return null
        val row = result as? JSONObject ?: throw WalletFlowError("The Solana transaction receipt was unreadable.")
        val raw = row.getJSONArray("transaction")
        val slot = row.whole("slot")?.takeIf { it > 0 }
        val meta = row.getJSONObject("meta")
        require(raw.getString(1) == "base64" && raw.getString(0) == signed && slot != null && meta.has("err")) {
            "The Solana receipt did not match the signed transaction."
        }
        return SolanaObservedTransaction(slot, !meta.isNull("err"))
    }

    fun finalizedPrivateExecution(txId: String, expectedSlot: Long): FinalizedPrivateExecution? {
        NearBase58.decode(txId, 64)
        val options = doc("commitment" to "finalized", "encoding" to "base64", "maxSupportedTransactionVersion" to 1)
        val result = rpc("getTransaction", JSONArray().put(txId).put(options))
        if (result === JSONObject.NULL) return null
        val row = result as? JSONObject ?: throw WalletFlowError("The Solana transaction receipt was unreadable.")
        val meta = row.getJSONObject("meta")
        val raw = row.getJSONArray("transaction")
        val blockTime = row.whole("blockTime")?.takeIf { it in 1L..(nowMillis() / 1000 + 600) }
        require(row.whole("slot") == expectedSlot && expectedSlot > 0 && blockTime != null &&
            meta.has("err") && meta.isNull("err") && raw.opt(1) == "base64") {
            "Solana did not verify the reported payment."
        }
        val encoded = raw.opt(0) as? String ?: throw WalletFlowError("The Solana transaction bytes were unreadable.")
        require(encoded.length in 88..5_464) { "The Solana transaction size was not supported." }
        val wire = encoded.unbase64()
        require(wire.size in 65..4_096 && wire.takeLast(64).toByteArray().contentEquals(NearBase58.decode(txId, 64))) {
            "The reported Solana transaction ID did not match its bytes."
        }
        return FinalizedPrivateExecution(expectedSlot, blockTime, wire)
    }

    fun finalizedProposalSignatures(address: String): List<FinalizedProposalSignature> {
        NearBase58.decode(address, 32)
        val limit = 16
        val options = doc("limit" to limit, "commitment" to "finalized")
        val response = rpc("getSignaturesForAddress", JSONArray().put(address).put(options)) as? JSONArray
            ?: throw WalletFlowError("The Solana proposal history was unreadable.")
        require(response.length() <= limit) { "The Solana proposal history exceeded its requested size." }
        return response.documents().mapNotNull { entry ->
            require(entry.has("err")) { "The Solana proposal history was incomplete." }
            if (!entry.isNull("err")) return@mapNotNull null
            val txId = entry.getString("signature")
            NearBase58.decode(txId, 64)
            val slot = entry.whole("slot")?.takeIf { it > 0 }
                ?: throw WalletFlowError("The Solana proposal history had no verified slot.")
            FinalizedProposalSignature(txId, slot)
        }.distinct()
    }

    fun finalizedSwapCredit(txId: String, address: String, notBefore: Long): SolanaSwapCredit? {
        val receipt = swapCreditReceipt(txId, notBefore) ?: return null
        return SolanaSwapCredit(txId, receipt.slot, solCredit(receipt, address))
    }

    fun finalizedPrivateSwapDeposit(quote: LiveSwapQuote, source: SharedPrivateSwapReceipt, program: String): Boolean {
        val receipt = swapCreditReceipt(source.txId, quote.quotedAt.epochSecond) ?: return false
        if (receipt.slot != source.slot || solCredit(receipt, quote.deposit).toString() != quote.request.estimate.amount) {
            return false
        }
        // A successful execute on this account runs the deployment's approval and commitment checks.
        val executions = receipt.message.getJSONArray("instructions").documents().count { instruction ->
            instruction.text("programId") == program && instruction.optJSONArray("accounts")?.let { accounts ->
                accounts.length() > 6 && accounts.optString(1) == source.proposal &&
                    accounts.optString(5) == "Sysvar1nstructions1111111111111111111111111"
            } == true && instruction.text("data")?.let(NearBase58::instructionTag) == 1
        }
        return executions == 1
    }

    private fun solCredit(receipt: SwapCreditReceipt, address: String): Long {
        val keys = receipt.keys
        val before = receipt.meta.getJSONArray("preBalances")
        val after = receipt.meta.getJSONArray("postBalances")
        require(keys.length() == before.length() && keys.length() == after.length()) {
            "The swap payout account balances could not be verified."
        }
        val matches = (0 until keys.length()).filter { keys.getJSONObject(it).text("pubkey") == address }
        require(matches.size <= 1) { "The swap payout address appeared more than once." }
        val index = matches.singleOrNull()
        return if (index == null) 0L else Math.subtractExact(lamports(after, index), lamports(before, index))
    }

    fun finalizedSwapUsdc(txId: String, recipient: String, notBefore: Long): UsdcSwapCredit? {
        val receipt = swapCreditReceipt(txId, notBefore) ?: return null
        val config = SolanaEngine.document("publicConfig")
        val before = usdcBalances(receipt, "preTokenBalances", config)
        val after = usdcBalances(receipt, "postTokenBalances", config)
        val indices = (before.keys + after.keys).filter { before[it]?.owner == recipient || after[it]?.owner == recipient }
        require(indices.all { index -> listOfNotNull(before[index], after[index]).all { it.owner == recipient } }) {
            "The swap payout account changed owners."
        }
        val credit = indices.fold(java.math.BigInteger.ZERO) { total, index ->
            total + (after[index]?.amount ?: java.math.BigInteger.ZERO) - (before[index]?.amount ?: java.math.BigInteger.ZERO)
        }
        return UsdcSwapCredit(txId, receipt.slot, credit)
    }

    private fun usdcBalances(receipt: SwapCreditReceipt, field: String, config: JSONObject): Map<Int, UsdcBalance> {
        val rows = receipt.meta.getJSONArray(field).documents().filter { it.text("mint") == config.text("usdcMint") }
        val entries = rows.associate { row ->
            val index = row.whole("accountIndex")?.takeIf { it in 0 until receipt.keys.length().toLong() }
                ?: throw WalletFlowError("The swap payout account index was unreadable.")
            val owner = row.text("owner") ?: throw WalletFlowError("The swap payout account owner was unreadable.")
            val balance = row.getJSONObject("uiTokenAmount")
            val amount = balance.text("amount")?.toULongOrNull()
            require(row.text("programId") == config.text("tokenProgram") &&
                balance.whole("decimals") == 6L && amount != null) { "The swap payout token balance was unreadable." }
            index.toInt() to UsdcBalance(owner, amount.toString().toBigInteger())
        }
        require(entries.size == rows.size) { "The swap payout repeated an account balance." }
        return entries
    }

    private fun swapCreditReceipt(txId: String, notBefore: Long): SwapCreditReceipt? {
        NearBase58.decode(txId, 64)
        val options = doc("commitment" to "finalized", "encoding" to "jsonParsed", "maxSupportedTransactionVersion" to 1)
        val result = rpc("getTransaction", JSONArray().put(txId).put(options))
        if (result === JSONObject.NULL) return null
        val row = result as? JSONObject ?: throw WalletFlowError("The swap payout receipt was unreadable.")
        val tx = row.getJSONObject("transaction")
        val meta = row.getJSONObject("meta")
        val slot = row.whole("slot")?.takeIf { it > 0 }
        val time = row.whole("blockTime")
        require(tx.getJSONArray("signatures").opt(0) == txId && slot != null &&
            time != null && time >= notBefore && meta.has("err") && meta.isNull("err")) {
            "The Solana transaction did not match this swap payout."
        }
        return SwapCreditReceipt(slot, tx.getJSONObject("message"), meta)
    }

    private data class SwapCreditReceipt(val slot: Long, val message: JSONObject, val meta: JSONObject) {
        val keys get() = message.getJSONArray("accountKeys")
    }
    private data class UsdcBalance(val owner: String, val amount: java.math.BigInteger)

    private fun lamports(balances: JSONArray, index: Int): Long {
        val amount = balances.opt(index)
        require((amount is Int || amount is Long) && (amount as Number).toLong() >= 0) {
            "The Solana payout amount was unreadable."
        }
        return amount.toLong()
    }

    fun submit(transaction: String, expected: String) {
        val options = doc("encoding" to "base64", "preflightCommitment" to "confirmed")
        val signature = rpc("sendTransaction", JSONArray().put(transaction).put(options))
        require(signature == expected) { "The Solana service returned a different transaction ID." }
    }

    fun status(txId: String): SolanaReceipt {
        val params = JSONArray().put(JSONArray().put(txId)).put(doc("searchTransactionHistory" to true))
        val values = objectResult("getSignatureStatuses", params).getJSONArray("value")
        require(values.length() == 1) { "The Solana transaction status was unreadable." }
        if (values.isNull(0)) return SolanaReceipt("unseen")
        val value = values.getJSONObject(0)
        val slot = value.whole("slot")?.takeIf { it >= 0 }
            ?: throw WalletFlowError("The Solana transaction slot was unreadable.")
        val state = value.text("confirmationStatus")
        require(value.has("err") && state in setOf("processed", "confirmed", "finalized")) {
            "The Solana transaction status was unreadable."
        }
        if (state == "processed") return SolanaReceipt("submitted", slot)
        return SolanaReceipt(if (value.isNull("err")) "confirmed" else "failed", slot)
    }

    private fun balance(address: String): String {
        val result = rpc("getBalance", JSONArray().put(address).put(doc("commitment" to "finalized"))) as? JSONObject
            ?: throw WalletFlowError("The Solana balance response was unreadable.")
        val amount = result.whole("value")?.takeIf { it >= 0 }
            ?: throw WalletFlowError("The Solana balance response was unreadable.")
        return amountText(BigInteger.valueOf(amount), 9)
    }

    private fun usdc(wallet: PublicSolanaIdentity, config: JSONObject): String? {
        val options = doc("commitment" to "finalized", "encoding" to "base64")
        val result = rpc("getAccountInfo", JSONArray().put(wallet.usdcAddress).put(options)) as? JSONObject
            ?: throw WalletFlowError("The Solana account response was unreadable.")
        if (result.has("value") && result.isNull("value")) return null
        val account = result.getJSONObject("value")
        if (account.getString("owner") == config.getString("systemProgram")) return null
        require(account.getString("owner") == config.getString("tokenProgram"))
        val data = accountData(account)
        val amount = SolanaEngine.call("publicUsdcBalance", data.hex(), wallet.groupKey, network.solanaCluster)
        return amountText(BigInteger(amount), 6)
    }

    private fun accountData(account: JSONObject): ByteArray {
        val data = account.getJSONArray("data")
        require(data.getString(1) == "base64" && data.getString(0).length <= 32_768)
        return data.getString(0).unbase64()
    }

    private fun objectResult(method: String, parameters: JSONArray): JSONObject =
        rpc(method, parameters) as? JSONObject ?: throw WalletFlowError("The Solana response was unreadable.")

    private fun rpc(method: String, parameters: JSONArray): Any {
        val request = doc("jsonrpc" to "2.0", "id" to 1, "method" to method, "params" to parameters)
        val body = request.toString().toRequestBody("application/json".toMediaType())
        val call = Request.Builder().url(url).post(body).apply {
            origin?.let { header("Origin", it) }
        }.build()
        return client.newCall(call).execute().use { response ->
            if (!response.isSuccessful) throw WalletFlowError("The Solana service could not answer. Try again.")
            val payload = response.body?.byteStream()?.readNBytes(64_001)
                ?: throw WalletFlowError("The Solana service returned no response.")
            require(payload.size <= 64_000) { "The Solana response was too large." }
            val result = JSONObject(payload.decodeToString(throwOnInvalidSequence = true))
            require(result.whole("id") == 1L && result.text("jsonrpc") == "2.0" && !result.has("error")) {
                "The Solana service could not complete the request."
            }
            result.get("result")
        }
    }

    private fun amountText(amount: BigInteger, decimals: Int): String =
        BigDecimal(amount, decimals).stripTrailingZeros().toPlainString()

    companion object {
        const val defaultEndpoint = "https://api.mainnet-beta.solana.com/"
        private val commitment = doc("commitment" to "confirmed")
    }
}
