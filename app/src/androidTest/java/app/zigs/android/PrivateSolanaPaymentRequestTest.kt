package app.zigs.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

internal const val solanaRequestHex = "0231a9c34826"
internal val solanaRequestReceiver = solanaRequestHex + "43".repeat(90) + "f074ac"

class PrivateSolanaPaymentRequestTest {
    @Test
    fun encodesExactAmountAndAsset() {
        val main = "solana-mainnet:$solanaRequestReceiver"
        val sol = encodePrivateSolanaPaymentRequest(main, WalletNetwork.Mainnet, ReceiveAsset.Sol, "0.001234567")
        val usdc = encodePrivateSolanaPaymentRequest(main, WalletNetwork.Mainnet, ReceiveAsset.Usdc, "89.125007")
        assertEquals("solana:$main?amount=0.001234567&asset=SOL", sol)
        assertEquals("solana:$main?amount=89.125007&asset=USDC", usdc)
        val checked = readPrivateSolanaPaymentRequest(usdc) as PrivateSolanaPaymentLink.Ready
        assertEquals(PrivateSolanaPaymentInput(main, "89.125007", "USDC"), checked.input(ReceiveAsset.Sol))
        val devnet = encodePrivateSolanaPaymentRequest(solanaRequestReceiver, WalletNetwork.Testnet, ReceiveAsset.Sol, "0.01")
        assertEquals("solana:solana-devnet:$solanaRequestReceiver?amount=0.01&asset=SOL", devnet)
    }

    @Test
    fun legacyRequestRequiresAnExplicitAssetAndUnsupportedTermsAreRejected() {
        val old = readPrivateSolanaPaymentRequest("solana:$solanaRequestReceiver?amount=0.000000001")
            as PrivateSolanaPaymentLink.Ready
        assertEquals(WalletNetwork.Testnet, old.network)
        assertNull(old.input(null))
        assertNull(old.input(ReceiveAsset.Usdc))
        assertEquals("0.000000001", old.input(ReceiveAsset.Sol)?.amount)
        val base = "solana:solana-mainnet:$solanaRequestReceiver?"
        for (invalid in listOf("amount=1&amount=2", "amount=1&asset=SOL&asset=USDC", "amount=1&asset=BTC",
            "amount=1e2", "amount=0.0000000", "amount=1&reference=123", "amount=1&asset=SOL#extra")) {
            assertTrue(readPrivateSolanaPaymentRequest(base + invalid) is PrivateSolanaPaymentLink.Invalid)
        }
        assertThrows(IllegalArgumentException::class.java) {
            encodePrivateSolanaPaymentRequest(solanaRequestReceiver, WalletNetwork.Mainnet, ReceiveAsset.Usdc, "1")
        }
    }
}
