package app.zigs.android

import android.content.Context
import androidx.activity.ComponentActivity
import com.flexa.core.Flexa
import com.flexa.core.shared.AssetAccount
import com.flexa.core.shared.AvailableAsset
import com.flexa.core.shared.CustodyModel
import com.flexa.core.shared.FlexaClientConfiguration
import com.flexa.core.theme.FlexaTheme
import com.flexa.spend.buildSpend
import java.security.MessageDigest

internal enum class FlexaAsset(val symbol: String, val displayName: String, val caip19: String) {
    Zec(
        symbol = "ZEC",
        displayName = "Zcash",
        caip19 = "bip122:00040fe8ec8471911baa1db1266ea15d/slip44:133",
    ),
    Sol(
        symbol = "SOL",
        displayName = "Solana",
        caip19 = "solana:5eykt4UsFv8P8NJdTREpY1vzqKqZKvdp/slip44:501",
    ),
    Usdc(
        symbol = "USDC",
        displayName = "USDC (Solana)",
        caip19 = "solana:5eykt4UsFv8P8NJdTREpY1vzqKqZKvdp/token:EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v",
    ),
    ;

    companion object {
        fun fromCaip19(assetId: String): FlexaAsset? = entries.firstOrNull {
            it.caip19.equals(assetId, ignoreCase = true)
        }
    }
}

internal data class FlexaCheckoutRequest(
    val commerceSessionId: String,
    val asset: FlexaAsset?,
    val assetId: String,
    val amount: String,
    val destinationAddress: String,
    val brandName: String,
)

/**
 * Non-custodial Flexa Spend SDK bridge.
 *
 * Only a SHA-256 hash of the local wallet ID and spendable balances are shared with Flexa.
 * Private keys, seed phrases, and wallet addresses never leave Zigs; devices sign and broadcast
 * transactions directly to chain infrastructure before reporting the resulting tx signature.
 */
internal object FlexaSpendBridge {
    val isConfigured: Boolean
        get() = BuildConfig.FLEXA_PUBLISHABLE_KEY.isNotBlank()

    private const val OBSIDIAN_WEBVIEW_THEME = """{
        "android": {
            "light": {
                "backgroundColor": "#F6F7F9",
                "sortTextColor": "#0E7A56",
                "titleColor": "#111318",
                "cardColor": "#FFFFFF",
                "borderRadius": "16px",
                "textColor": "#111318"
            },
            "dark": {
                "backgroundColor": "#0B0D11",
                "sortTextColor": "#14F195",
                "titleColor": "#F5F7FA",
                "cardColor": "#141820",
                "borderRadius": "16px",
                "textColor": "#F5F7FA"
            }
        }
    }"""

    private var initializedKey: String? = null

    fun hashAccountId(walletId: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(walletId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun ensureInitialized(
        context: Context,
        walletId: String,
        walletName: String,
        balances: Map<FlexaAsset, Double>,
    ): Boolean {
        val key = BuildConfig.FLEXA_PUBLISHABLE_KEY.trim()
        if (key.isEmpty()) return false
        val assets = balances.map { (asset, balance) ->
            AvailableAsset(
                assetId = asset.caip19,
                symbol = asset.symbol,
                balance = balance,
                balanceAvailable = balance,
            )
        }
        val account = AssetAccount(
            assetAccountHash = hashAccountId(walletId.ifBlank { "zigs-vault" }),
            custodyModel = CustodyModel.LOCAL,
            displayName = walletName.ifBlank { "Zigs Vault" },
            availableAssets = assets,
        )
        Flexa.init(
            FlexaClientConfiguration(
                context = context.applicationContext,
                publishableKey = key,
                theme = FlexaTheme(useDynamicColorScheme = true),
                assetAccounts = arrayListOf(account),
                webViewThemeConfig = OBSIDIAN_WEBVIEW_THEME,
            ),
        )
        initializedKey = key
        return true
    }

    fun openCheckout(
        activity: ComponentActivity,
        walletId: String,
        walletName: String,
        balances: Map<FlexaAsset, Double>,
        onTransactionRequest: (FlexaCheckoutRequest) -> Unit,
    ): Boolean {
        if (!ensureInitialized(activity, walletId, walletName, balances)) return false
        Flexa.buildSpend()
            .onTransactionRequest { tx ->
                val raw = tx.getOrNull() ?: return@onTransactionRequest
                onTransactionRequest(
                    FlexaCheckoutRequest(
                        commerceSessionId = raw.commerceSessionId,
                        asset = FlexaAsset.fromCaip19(raw.assetId),
                        assetId = raw.assetId,
                        amount = raw.amount,
                        destinationAddress = raw.destinationAddress,
                        brandName = raw.brandName,
                    ),
                )
            }
            .build()
            .open(activity)
        return true
    }

    fun reportTransactionSent(commerceSessionId: String, txSignature: String) {
        if (initializedKey == null || commerceSessionId.isBlank() || txSignature.isBlank()) return
        runCatching {
            Flexa.buildSpend().transactionSent(commerceSessionId, txSignature)
        }
    }

    fun reportTransactionFailed(commerceSessionId: String) {
        if (initializedKey == null || commerceSessionId.isBlank()) return
        runCatching {
            Flexa.buildSpend().transactionFailed(commerceSessionId)
        }
    }
}
