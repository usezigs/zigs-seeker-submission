package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

// Disposable addresses shared with the web ZIP 321 codec tests.
internal const val requestTestAddress = "utest1m6h0x5p0ryej3e4raszk99rz3k3gxzj35j7ypw3mm98uxmxt3x7mnmu" +
    "22cprpl7rls4cc5kxzvhqxju6pp4rxsw6ajnkm0d4egf4yrjx"
internal const val requestOtherTestAddress = "utest1fm3azgphez3dtyp4yf22ake0pdv8v64sredvc68gqt6n952fd9annl7c80" +
    "hpl3sl0j0dxadq7ppte0wxdvxz7phuaw4n68yxqqd4q00q"
internal const val requestPublicTestAddress = "tmBsTi2xWTjUdEXnuTceL7fecEQKeWaPDJd"
internal const val requestMainAddress = "u1ljgj2vz0uzz5ku88wq07pqwepyyaw6azem5rnl56xu0wfjkxpkd84e40y36wy6da7fv" +
    "cd845jwl09pg9uwc5zlx0cead3xsz7vuqm5z2"

internal fun requestTestPage(address: String, network: WalletNetwork = WalletNetwork.Testnet) =
    WalletPage(started = true, loading = false, walletName = "Example wallet", address = address,
        setup = SetupState("Wallet ready"), rules = WalletRules.legacy.copy(network = network))

@RunWith(AndroidJUnit4::class)
class ZcashPaymentRequestTest {
    @Test
    fun nativeCodecPreservesAmountAndPayerSelectedAmount() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticTransfers") == "true")
        val source = requestTestPage(requestTestAddress)
        val ordinary = createZcashPaymentRequest(source, "0.00123456", "Invoice 42")
        val parsed = readZcashPaymentRequest(ordinary, WalletNetwork.Mainnet) as ZcashPaymentRequest.Ready
        assertEquals(WalletNetwork.Testnet, parsed.network)
        assertEquals(123_456L, parsed.recipients.single().amount)
        assertEquals(RecipientForm(requestTestAddress, "0.00123456", "Invoice 42"), parsed.recipients.single().form())
        val open = createZcashPaymentRequest(source, "", "")
        val openParsed = readZcashPaymentRequest(open, WalletNetwork.Testnet) as ZcashPaymentRequest.Ready
        assertEquals("", openParsed.recipients.single().form().amount)
        assertNull(readZcashPaymentRequest("Please pay $ordinary", WalletNetwork.Testnet))
        assertThrows(IllegalArgumentException::class.java) { createZcashPaymentRequest(source, "0.000000001", "") }
        assertThrows(EngineError::class.java) { createZcashPaymentRequest(source, "", "🦓".repeat(129)) }
    }

    @Test
    fun publicReceiveRequestEncodesOnlyTheSelectedAddressAndAmount() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticTransfers") == "true")
        val public = requestPublicTestAddress
        val link = encodeZcashPaymentRequest(public, WalletNetwork.Testnet, "0.75")
        val request = readZcashPaymentRequest(link, WalletNetwork.Testnet) as ZcashPaymentRequest.Ready
        assertEquals(RecipientForm(public, "0.75", ""), request.recipients.single().form())
        val payer = requestTestPage(requestOtherTestAddress)
        assertNull(request.reviewBlocker(payer))
        assertEquals("A wallet cannot pay itself.", request.reviewBlocker(
            payer.copy(publicZec = PublicZecState("Ready", PublicZecIdentity(public, emptyList())))))
        assertTrue(readZcashPaymentRequest("$link&memo=aGk", WalletNetwork.Testnet) is ZcashPaymentRequest.Invalid)
        assertThrows(EngineError::class.java) { encodeZcashPaymentRequest(public, WalletNetwork.Mainnet, "0.75") }
    }

    @Test
    fun blocksAnotherNetworkUnsupportedAndSelfPayment() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticTransfers") == "true")
        val source = requestTestPage(requestOtherTestAddress)
        val multi = "zcash:?address=$requestTestAddress&amount=0.25&address.1=$requestOtherTestAddress"
        val request = readZcashPaymentRequest(multi, WalletNetwork.Testnet) as ZcashPaymentRequest.Ready
        assertEquals(listOf("0.25", ""), request.recipients.map { it.form().amount })
        assertEquals("A wallet cannot pay itself.", request.reviewBlocker(source))
        assertEquals("Open a wallet on Zcash testnet to review this request.",
            request.reviewBlocker(requestTestPage(requestMainAddress, WalletNetwork.Mainnet)))
        assertTrue(readZcashPaymentRequest("zcash:?amount=1", WalletNetwork.Testnet) is ZcashPaymentRequest.Invalid)
        val tex = "zcash:textest1qvpsxqcrqvpsxqcrqvpsxqcrqvpsxqcrev4vgn?amount=1"
        val unsupported = readZcashPaymentRequest(tex, WalletNetwork.Testnet) as ZcashPaymentRequest.Ready
        assertEquals("This request includes an unsupported Zcash address.", unsupported.reviewBlocker(source))
        val memo = ZcashRequestRecipient(requestTestAddress, requestTestAddress, 1, "Line\n\u202e2", null, null)
        assertEquals("Line \uFFFD2", memo.form().memo)
    }
}
