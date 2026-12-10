package app.zigs.android

import org.json.JSONObject

internal enum class WalletNetwork(val wire: String, val label: String, val chainName: String, val addressPrefix: String) {
    Mainnet("mainnet", "Zcash mainnet", "main", "u1"),
    Testnet("testnet", "Zcash testnet", "test", "utest1");

    val defaultChain: String get() = "https://zcash-$wire.chainsafe.dev/"

    fun isTransparentAddress(address: String): Boolean = when (this) {
        Mainnet -> address.startsWith("t1") || address.startsWith("t3")
        Testnet -> address.startsWith("tm") || address.startsWith("t2")
    }

    companion object {
        const val defaultRelay = "https://app.zigs.app/"
        fun parse(wire: String): WalletNetwork = entries.firstOrNull { it.wire == wire }
            ?: throw WalletFlowError("This wallet names an unknown network.")
    }
}

internal data class WalletRules(val devices: Int, val approvals: Int, val network: WalletNetwork) {
    init {
        require(devices in 1..7 && approvals in 1..devices) {
            "Choose one to seven devices and at most one approval per device."
        }
    }

    val seats: IntRange get() = 1..devices
    val summary: String get() = if (devices == 1) "1 of 1 device" else "$approvals of $devices devices"
    val approvalExplanation: String get() = when {
        devices == 1 -> "This device alone can spend all wallet funds. Keep its recovery file and passphrase safe."
        approvals == 1 -> "Any one signing device or its recovery file and passphrase can spend all wallet funds."
        approvals == devices -> "Losing one device stops payments until you restore access."
        devices - approvals == 1 -> "Payments can continue if one device is unavailable."
        else -> "Payments can continue with up to ${devices - approvals} unavailable devices."
    }
    val needsAllDeviceAcknowledgment: Boolean get() = approvals > 1 && approvals == devices
    fun writeTo(target: JSONObject): JSONObject = target.put("n", devices).put("t", approvals)
        .put("network", network.wire).put("version", 3)

    companion object {
        val legacy = WalletRules(2, 2, WalletNetwork.Testnet)

        fun from(root: JSONObject): WalletRules {
            require(root.whole("version") == 3L) { "This wallet needs a different version of Zigs." }
            val n = root.whole("n")?.takeIf { it in 1L..7L }?.toInt()
            val t = root.whole("t")?.takeIf { it in 1L..(n ?: 0).toLong() }?.toInt()
            if (n == null || t == null) throw WalletFlowError("This wallet uses an unsupported approval rule.")
            return WalletRules(n, t, WalletNetwork.parse(root.text("network") ?: WalletNetwork.Testnet.wire))
        }

        fun fromSaved(record: JSONObject): WalletRules = record.optJSONObject("rules")?.let(::from) ?: legacy
    }
}
