package app.zigs.android.seeker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeekerFeaturesTest {
    @Test
    fun nfcPairAndPayPayloadsRoundTrip() {
        val pair = SeekerNfcPayload.PairCoSigner("ZIGS-2OF3-99", "Seeker Vault")
        assertEquals(pair, SeekerNfcPayload.parse(pair.uri))

        val pay = SeekerNfcPayload.PayRequest("SOL", "BFFg2kL4mN6pQ8rS9tU1vW2xY3zA4bC5dE6fG7hTvQ6", "0.5")
        assertEquals(pay, SeekerNfcPayload.parse(pay.uri))

        assertNull(SeekerNfcPayload.parse("https://example.invalid/not-zigs"))
    }

    @Test
    fun editionArtIsDeterministicAndUniquePerSeed() {
        val a1 = seekerEditionArt("wallet-a")
        val a2 = seekerEditionArt("wallet-a")
        val b = seekerEditionArt("wallet-b")
        assertEquals(a1.serial, a2.serial)
        assertNotEquals(a1.serial, b.serial)
        assertTrue(a1.serial.startsWith("EDITION #"))
        assertEquals(12, a1.barWeights.size)
    }

    @Test
    fun coinGeckoUsdPreviewFormatsAndRejectsInvalidAmounts() {
        val prices = MarketPrices(
            sol = CoinPrice(150.0, 2.5),
            zec = CoinPrice(40.0, -1.0),
            usdc = CoinPrice(1.0, 0.0),
            fetchedAt = 1_700_000_000_000L,
            attribution = "Price data by CoinGecko API",
        )
        assertEquals("≈ $37.50 USD · CoinGecko", formatCoinGeckoUsdPreview(prices, "0.25", "SOL"))
        assertEquals("≈ $80.00 USD · CoinGecko", formatCoinGeckoUsdPreview(prices, "2", "ZEC"))
        assertNull(formatCoinGeckoUsdPreview(prices, "0", "SOL"))
        assertNull(formatCoinGeckoUsdPreview(null, "1.0", "SOL"))
    }
}
