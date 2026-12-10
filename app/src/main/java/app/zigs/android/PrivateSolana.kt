package app.zigs.android

import org.json.JSONObject

internal data class PrivateSolanaIdentity(val address: String, val feeAddress: String, val mode: SolanaSetupMode)

internal fun WalletPage.isSolanaWalletMove(recipient: String): Boolean =
    recipient.isNotEmpty() && recipient == publicSolana?.identity?.address

internal enum class SolanaProgramStatus { Checking, Verified, Unavailable }

internal data class VerifiedPrivateSolanaKeys(val identity: PrivateSolanaIdentity, val feeKey: String) {
    fun matchesFee(fields: JSONObject?): Boolean =
        fields?.text("cluster") == identity.mode.label && fields.text("key") == feeKey
}

private val groupFields = listOf("groupKey", "nullifierPk", "viewingPk", "address")
private val ownerFields = listOf("pda", "pdaNullifierPk", "pdaOwnerHash", "pdaAddress")

internal fun privateSolanaFields(material: JSONObject, seat: Int, rules: WalletRules, mode: SolanaSetupMode): JSONObject {
    require(mode.isPrivate && mode.network == rules.network)
    val fields = SolanaEngine.document("privateIdentity", material.getJSONObject("keyPackage").toString(),
        material.getJSONObject("publicKeyPackage").toString(), seat, rules.devices, rules.approvals,
        mode.label, material.getString("solSeed"))
    require(fields.getString("groupKey") == material.text("groupKey")) { "The Solana signing share did not match." }
    return fields
}

internal fun verifiedPrivateSolanaKeys(
    material: JSONObject, seat: Int, rules: WalletRules, records: WalletRecords, mode: SolanaSetupMode,
): VerifiedPrivateSolanaKeys {
    if (!mode.isPrivate || rules.network != mode.network || material.text("cluster") != mode.label ||
        material.has("stopped") || records.read("solstart/1", 1)?.text("cluster") != mode.label ||
        solanaStop(records, rules.seats) != null) {
        throw WalletFlowError("The wallet’s private Solana setup could not be verified.")
    }
    val expected = privateSolanaFields(material, seat, rules, mode)
    val pack = material.getJSONObject("publicKeyPackage").toString()
    val program = mode.config().getString("program")
    val agreed = rules.seats.all { n ->
        val published = records.read("soldone/$n", n) ?: return@all false
        val publishedPack = published.text("publicKeyPackage") ?: return@all false
        val ownerMatches = ownerFields.none(published::has) || ownerFields.all {
            published.text(it) == expected.getString(it)
        }
        published.text("cluster") == mode.label && published.text("program") == program &&
            groupFields.all { published.text(it) == expected.getString(it) } && ownerMatches &&
            SolanaEngine.call("samePublicPackage", pack, publishedPack) == "true"
    }
    if (!agreed) throw WalletFlowError("The devices’ private Solana addresses could not be verified.")
    val feeKey = solanaDeviceFeeKey(material).getString("public")
    val address = expected.getString("pdaAddress")
    val receive = if (mode == SolanaSetupMode.PrivateMainnet) "solana-mainnet:$address" else address
    return VerifiedPrivateSolanaKeys(PrivateSolanaIdentity(receive, SolanaEngine.call("addressFromKey", feeKey), mode), feeKey)
}
