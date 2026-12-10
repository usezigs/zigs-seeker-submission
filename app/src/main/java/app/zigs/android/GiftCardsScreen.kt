package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private val giftCardCountries = listOf("US", "ES", "GB", "DE", "FR", "CA", "NL")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GiftCardsScreen(
    page: WalletPage,
    onPaySolanaUsdc: (address: String, amount: String) -> Unit,
    onSettleViaSwap: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val clipboard = LocalClipboardManager.current
    var country by rememberSaveable { mutableStateOf("US") }
    var query by rememberSaveable { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var configured by remember { mutableStateOf(true) }
    var products by remember { mutableStateOf<List<GiftCardProduct>>(emptyList()) }
    var selected by remember { mutableStateOf<GiftCardProduct?>(null) }
    var selectedPackageId by remember { mutableStateOf<String?>(null) }
    var customAmount by rememberSaveable { mutableStateOf("") }
    var invoice by remember { mutableStateOf(GiftCardsClient.lastInvoice) }
    var error by remember { mutableStateOf<String?>(null) }

    fun loadCatalog() {
        scope.launch {
            loading = true
            error = null
            val res = GiftCardsClient.fetchProducts("", country, query)
            configured = res.configured
            products = res.products
            error = res.error
            loading = false
        }
    }

    LaunchedEffect(country) { loadCatalog() }

    ScreenTitle("Gift cards", "Private white-label gift cards · Shielded ZEC & Solana")

    SettingsPanel("Browse catalog") {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            giftCardCountries.forEach { code ->
                FilterChip(
                    selected = country == code,
                    onClick = {
                        ZigsHapticGrammar.tick(view)
                        country = code
                    },
                    label = { Text(code) },
                )
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search brands (Amazon, Uber, Apple…)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        WalletAction("Search", enabled = !loading, action = {
            ZigsHapticGrammar.select(view)
            loadCatalog()
        })
    }

    if (loading) ZigsSkeletonCard(lines = 3)

    error?.let { msg ->
        SettingsPanel(if (configured) "Catalog status" else "Bitrefill key required") {
            StatusText(msg)
            if (!configured) {
                QuietText("Configure BITREFILL_API_KEY (or BITREFILL_API_ID + BITREFILL_API_SECRET) on the Zigs Worker.")
            }
        }
    }

    selected?.let { product ->
        SettingsPanel(product.name) {
            if (product.packages.isNotEmpty()) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    product.packages.forEach { pkg ->
                        FilterChip(
                            selected = selectedPackageId == pkg.id,
                            onClick = {
                                ZigsHapticGrammar.tick(view)
                                selectedPackageId = pkg.id
                                customAmount = ""
                            },
                            label = { Text("${pkg.value} ${product.currency}") },
                        )
                    }
                }
            } else {
                OutlinedTextField(
                    value = customAmount,
                    onValueChange = { customAmount = it; selectedPackageId = null },
                    label = { Text("Amount (${product.currency})") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            WalletAction("Create anonymous invoice", enabled = !loading) {
                ZigsHapticGrammar.confirm(view)
                scope.launch {
                    loading = true
                    error = null
                    GiftCardsClient.createInvoice(
                        relay = "",
                        productId = product.id,
                        packageId = selectedPackageId,
                        value = customAmount.toDoubleOrNull(),
                    ).onSuccess {
                        GiftCardsClient.lastInvoice = it
                        invoice = it
                    }
                        .onFailure { error = it.message ?: "Could not create invoice." }
                    loading = false
                }
            }
        }
    }

    invoice?.let { inv ->
        SettingsPanel("Invoice · ${inv.status}") {
            QuietText("Settle anonymously via Shielded ZEC (NEAR Intents Swap) or Solana USDC. No email or account is sent.")
            inv.paymentAmount?.let { WalletFact("Amount", "$it ${inv.paymentCurrency.orEmpty()}".trim()) }
            inv.paymentAddress?.let { addr ->
                WalletFact("One-time address", addr)
                WalletAction("Pay from Solana USDC", enabled = !loading) {
                    ZigsHapticGrammar.confirm(view)
                    onPaySolanaUsdc(addr, inv.paymentAmount.orEmpty())
                }
            }
            WalletAction("Settle from Shielded ZEC (Swap)", primary = false, enabled = !loading) {
                ZigsHapticGrammar.select(view)
                onSettleViaSwap()
            }
            WalletAction("Check delivery", primary = false, enabled = !loading) {
                ZigsHapticGrammar.tick(view)
                scope.launch {
                    loading = true
                    error = null
                    GiftCardsClient.fetchInvoice("", inv.id)
                        .onSuccess {
                            GiftCardsClient.lastInvoice = it
                            invoice = it
                        }
                        .onFailure { error = it.message ?: "Could not check delivery." }
                    loading = false
                }
            }
            inv.redemption?.let { red ->
                red.code?.let { code ->
                    WalletFact("Gift card code", code)
                    WalletAction("Copy code", primary = false) {
                        ZigsHapticGrammar.success(view, scope)
                        clipboard.setText(AnnotatedString(code))
                    }
                }
                red.pin?.let { WalletFact("PIN", it) }
                red.link?.let { WalletFact("Redemption link", it) }
                red.instructions?.let { QuietText(it) }
            }
        }
    }

    if (products.isNotEmpty()) {
        SettingsPanel("Available brands ($country)") {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                products.forEach { item ->
                    FilterChip(
                        selected = selected?.id == item.id,
                        onClick = {
                            ZigsHapticGrammar.select(view)
                            selected = item
                            selectedPackageId = item.packages.firstOrNull()?.id
                            GiftCardsClient.lastInvoice = null
                            invoice = null
                        },
                        label = { Text(item.name) },
                    )
                }
            }
        }
    }
}
