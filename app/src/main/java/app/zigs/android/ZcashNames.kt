package app.zigs.android

import android.os.SystemClock
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

private const val testnetNameKey =
    "uviewtest1gkq78nsemsvs4qekadrv6qlqdmvcv2cct8k3c8cwycedpk90p8rtkx24qe8q73gg2ark8crqmmaavrer" +
    "f7cxu0sp50an54crmeaalfxl72aetxnr89ksad4lvxzmnkyejhhwn65euzamt9wsukgfemeayhcesreasarmq600lf" +
    "eju3qenh05e5e5cz6nhhsw3cfdcd3d08d0nxswxmkkxl2fq0hzv6t5dm3ftnz4y76236a49v3us4uq2tlsewf86tjt" +
    "fwm6kue348me04rm7dw6uawv8myw7t5tyx2t453clhjz5f55lvh7hnvr8g8zt8lf4sy5rzq23ntp7g5ly6kyz2nkwf" +
    "ek06llhjtuz2fft9rg6cuuwg4n7299vajnmq6swg3sf563r0jjzuwuvfpjhmfmydar9dcu3fkuawt6u8qu08vhg5mt" +
    "hrcggrjuhht6f0perh0tqmdfrtgzvhjymay7h9ymvfxgd4r56uz6zrsf5gnvw5jy"
private const val maxRegistryBytes = 32L * 1024 * 1024
private const val maxRegistryLag = 10L
private const val recentZcashNameBlocks = 3456L
private const val previewRegistryLifetime = 60_000L
private val nameCharacters = Regex("[A-Za-z0-9]{1,63}")
private val nameSuffix = Regex("\\.(?:zcash|zec)$", RegexOption.IGNORE_CASE)
private val transparentAddress = Regex("t[1-9A-HJ-NP-Za-km-z]{34}")
private val texAddressPrefix = Regex("^tex(?:test)?1", RegexOption.IGNORE_CASE)
private val registryAddress = Regex("utest1[0-9a-z]{1,994}")
private val registryTransaction = Regex("[0-9a-f]{64}")
private val registryExpiry = Regex("none|[0-9]+")

internal fun zcashNameOf(input: String): String? {
    val name = input.trim().replace(nameSuffix, "")
    if (transparentAddress.matches(name) || texAddressPrefix.containsMatchIn(name)) return null
    return name.takeIf(nameCharacters::matches)?.lowercase()
}

internal data class ZcashNameRecord(val address: String, val height: Long, val updated: Boolean) {
    fun notice(tip: Long): String? = when {
        tip - height < recentZcashNameBlocks ->
            "This name got this address less than a day ago. Check the address with the recipient."
        updated -> "This name moved to a new address at block $height."
        else -> null
    }
}

internal sealed interface ZcashNamePreview {
    data class Resolved(val address: String, val notice: String?) : ZcashNamePreview
    data class Unavailable(val reason: String) : ZcashNamePreview
}

internal class ZcashNameRegistry private constructor(private val height: Long, private val records: Map<String, ZcashNameRecord>) {
    fun resolve(name: String): ZcashNameRecord {
        require(name == zcashNameOf(name)) { "Enter a valid Zcash name." }
        return records[name] ?: throw WalletFlowError("The Testnet registry has no address for $name.zec.")
    }

    fun requireCurrent(tip: Long) {
        if (tip < 0 || tip - height > maxRegistryLag) {
            throw WalletFlowError("The Testnet name registry is behind the chain. Try again after it syncs.")
        }
    }

    companion object {
        fun read(body: JSONObject): ZcashNameRegistry {
            val height = requireNotNull(body.whole("height"))
            require(body.text("network") == "test" && body.text("key") == testnetNameKey &&
                height in 0..9_007_199_254_740_991L && body.opt("synced") is Boolean)
            val entries = body.getJSONArray("names")
            require(entries.length() <= 20_000)
            val records = buildMap {
                for (index in 0 until entries.length()) {
                    val record = entries.getJSONObject(index)
                    val name = requireNotNull(record.text("name"))
                    val address = requireNotNull(record.text("address"))
                    val at = requireNotNull(record.whole("height"))
                    val action = record.text("last_action")
                    require(name == zcashNameOf(name) && registryAddress.matches(address) &&
                        registryTransaction.matches(record.text("txid").orEmpty()) &&
                        registryExpiry.matches(record.text("expires_at").orEmpty()) &&
                        at in 0..9_007_199_254_740_991L && action in setOf("claim", "update"))
                    require(put(name, ZcashNameRecord(address, at, action == "update")) == null)
                }
            }
            return ZcashNameRegistry(height, records)
        }
    }
}

internal class ZcashNames(client: OkHttpClient, server: HttpUrl, private val addGate: (Request.Builder) -> Unit) {
    private val http = client.newBuilder().callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private val endpoint = server.newBuilder().encodedPath("/zns").query(null).fragment(null).build()
    private var lastPreview: Pair<Long, ZcashNameRegistry>? = null

    @Synchronized
    fun read(tip: Long, allowCachedPreview: Boolean = false): ZcashNameRegistry {
        val now = SystemClock.elapsedRealtime()
        if (allowCachedPreview) lastPreview?.let { (at, registry) ->
            if (now - at < previewRegistryLifetime && runCatching { registry.requireCurrent(tip) }.isSuccess) return registry
        }
        lastPreview = null
        val body = try {
            // Download the full registry so the server never receives the selected name or address.
            val request = Request.Builder().url(endpoint).header("Accept", "application/json")
                .header("Cache-Control", "no-store").apply(addGate).get().build()
            http.newCall(request).execute().use { response ->
                require(response.code == 200)
                val json = response.peekBody(maxRegistryBytes + 1).bytes()
                require(json.size <= maxRegistryBytes)
                JSONObject(json.decodeToString(throwOnInvalidSequence = true))
            }
        } catch (_: Exception) {
            throw WalletFlowError("The Testnet name registry could not be read. Try again.")
        }
        return try {
            ZcashNameRegistry.read(body).also {
                it.requireCurrent(tip)
                lastPreview = now to it
            }
        } catch (_: IllegalArgumentException) {
            throw WalletFlowError("The Testnet name registry could not be verified.")
        } catch (_: org.json.JSONException) {
            throw WalletFlowError("The Testnet name registry could not be verified.")
        }
    }
}
