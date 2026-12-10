package app.zigs.android

import org.json.JSONObject

internal data class PrivateSolanaProvingState(
    val enabled: Boolean,
    val checkedMillis: Long? = null,
    val checking: Boolean = false,
)

internal class PrivateSolanaProvingSettings(
    private val device: SharedWallet,
    private val identity: PrivateSolanaIdentity,
) {
    private val mode = identity.mode

    fun enabled(records: WalletRecords): Boolean {
        val current = material()
        if (hasPin(current)) return true
        if (device.rules.seats.none { n -> isEnabled(records.read("solprove/$n", n)) }) return false
        pin(current)
        return true
    }

    suspend fun enable(rpc: PublicSolanaRpc) {
        val before = device.records()
        verify(before)
        if (enabled(before)) return
        rpc.verifyPrivateProver(mode)
        val fresh = device.records()
        verify(fresh)
        if (enabled(fresh)) return
        val path = "solprove/${device.index}"
        device.writeSigned(path, doc("local" to true, "cluster" to mode.label, "at" to nowMillis()))
        pin(material())
    }

    private fun verify(records: WalletRecords) {
        val keys = verifiedPrivateSolanaKeys(material(), device.index, device.rules, records, mode)
        require(keys.identity == identity && keys.matchesFee(records.read("solfee/${device.index}", device.index))) {
            "This device could not verify the private Solana wallet."
        }
    }

    private fun isEnabled(fields: JSONObject?): Boolean =
        fields?.opt("local") == true && fields.text("cluster") == mode.label

    private fun hasPin(local: JSONObject): Boolean = local.opt("proveLocal") == true

    private fun pin(current: JSONObject) {
        if (!hasPin(current)) device.saveLocal(mode.storage to current.copyDoc().put("proveLocal", true))
    }

    private fun material(): JSONObject = device.local.getJSONObject(mode.storage)
}
