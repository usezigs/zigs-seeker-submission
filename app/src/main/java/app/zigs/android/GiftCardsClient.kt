package app.zigs.android

import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal data class GiftCardPackage(
    val id: String,
    val value: String,
    val price: String?,
)

internal data class GiftCardProduct(
    val id: String,
    val name: String,
    val country: String,
    val currency: String,
    val packages: List<GiftCardPackage>,
)

internal data class GiftCardRedemption(
    val code: String?,
    val pin: String?,
    val link: String?,
    val instructions: String?,
)

internal data class GiftCardInvoice(
    val id: String,
    val status: String,
    val paymentMethod: String?,
    val paymentAddress: String?,
    val paymentAmount: String?,
    val paymentCurrency: String?,
    val redemption: GiftCardRedemption?,
)

internal data class GiftCardCatalogResult(
    val configured: Boolean,
    val products: List<GiftCardProduct>,
    val error: String? = null,
)

internal object GiftCardsClient {
    @Volatile
    var lastInvoice: GiftCardInvoice? = null
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private fun baseOrigin(relay: String): String =
        relay.trim().trimEnd('/').ifEmpty { "https://app.zigs.app" }

    suspend fun fetchProducts(relay: String, country: String, query: String): GiftCardCatalogResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val encQ = URLEncoder.encode(query.trim(), "UTF-8")
                val url = "${baseOrigin(relay)}/api/giftcards/products?country=$country&q=$encQ&limit=24"
                val req = Request.Builder()
                    .url(url)
                    .header("X-Zigs-Client", "mobile")
                    .header("Accept", "application/json")
                    .build()
                http.newCall(req).execute().use { res ->
                    val body = JSONObject(res.body?.string().orEmpty().ifBlank { "{}" })
                    val configured = body.optBoolean("configured", res.code != 503)
                    if (!res.isSuccessful) {
                        return@withContext GiftCardCatalogResult(
                            configured = configured,
                            products = emptyList(),
                            error = body.optString("error").ifBlank { "Gift card catalog unavailable." },
                        )
                    }
                    val arr = body.optJSONArray("products")
                    val list = buildList {
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val item = arr.optJSONObject(i) ?: continue
                                val pkgArr = item.optJSONArray("packages")
                                val pkgs = buildList {
                                    if (pkgArr != null) {
                                        for (j in 0 until pkgArr.length()) {
                                            val p = pkgArr.optJSONObject(j) ?: continue
                                            add(
                                                GiftCardPackage(
                                                    id = p.optString("id"),
                                                    value = p.optString("value"),
                                                    price = p.optString("price").ifBlank { null },
                                                ),
                                            )
                                        }
                                    }
                                }
                                add(
                                    GiftCardProduct(
                                        id = item.optString("id"),
                                        name = item.optString("name"),
                                        country = item.optString("country"),
                                        currency = item.optString("currency").ifBlank { "USD" },
                                        packages = pkgs,
                                    ),
                                )
                            }
                        }
                    }
                    GiftCardCatalogResult(configured = true, products = list)
                }
            }.getOrElse {
                GiftCardCatalogResult(
                    configured = true,
                    products = emptyList(),
                    error = "Unable to reach the gift card service.",
                )
            }
        }

    suspend fun createInvoice(
        relay: String,
        productId: String,
        packageId: String?,
        value: Double?,
        paymentMethod: String = "usdc_solana",
    ): Result<GiftCardInvoice> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                put("product_id", productId)
                put("payment_method", paymentMethod)
                if (!packageId.isNullOrBlank()) put("package_id", packageId)
                else if (value != null && value > 0.0) put("value", value)
            }
            val req = Request.Builder()
                .url("${baseOrigin(relay)}/api/giftcards/invoices")
                .header("X-Zigs-Client", "mobile")
                .header("Accept", "application/json")
                .post(payload.toString().toRequestBody(jsonType))
                .build()
            http.newCall(req).execute().use { res ->
                val body = JSONObject(res.body?.string().orEmpty().ifBlank { "{}" })
                if (!res.isSuccessful) {
                    error(body.optString("error").ifBlank { "Could not create gift card invoice." })
                }
                parseInvoice(body.getJSONObject("invoice"))
            }
        }
    }

    suspend fun fetchInvoice(relay: String, invoiceId: String): Result<GiftCardInvoice> =
        withContext(Dispatchers.IO) {
            runCatching {
                val enc = URLEncoder.encode(invoiceId, "UTF-8")
                val req = Request.Builder()
                    .url("${baseOrigin(relay)}/api/giftcards/invoices/$enc")
                    .header("X-Zigs-Client", "mobile")
                    .header("Accept", "application/json")
                    .build()
                http.newCall(req).execute().use { res ->
                    val body = JSONObject(res.body?.string().orEmpty().ifBlank { "{}" })
                    if (!res.isSuccessful) {
                        error(body.optString("error").ifBlank { "Could not check invoice status." })
                    }
                    parseInvoice(body.getJSONObject("invoice"))
                }
            }
        }

    private fun parseInvoice(inv: JSONObject): GiftCardInvoice {
        val pay = inv.optJSONObject("payment")
        val orders = inv.optJSONArray("orders")
        var redemption: GiftCardRedemption? = null
        if (orders != null) {
            for (i in 0 until orders.length()) {
                val red = orders.optJSONObject(i)?.optJSONObject("redemption") ?: continue
                redemption = GiftCardRedemption(
                    code = red.optString("code").ifBlank { null },
                    pin = red.optString("pin").ifBlank { null },
                    link = red.optString("link").ifBlank { null },
                    instructions = red.optString("instructions").ifBlank { null },
                )
                break
            }
        }
        return GiftCardInvoice(
            id = inv.optString("id"),
            status = inv.optString("status").ifBlank { "pending" },
            paymentMethod = pay?.optString("method")?.ifBlank { null },
            paymentAddress = pay?.optString("address")?.ifBlank { null },
            paymentAmount = pay?.optString("amount")?.ifBlank { null },
            paymentCurrency = pay?.optString("currency")?.ifBlank { null },
            redemption = redemption,
        )
    }
}
