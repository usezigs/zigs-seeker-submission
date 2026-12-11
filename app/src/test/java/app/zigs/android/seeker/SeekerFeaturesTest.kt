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
    fun offlineQuotesUseTheAssetTimestampAndExpireWhileBeingReviewed() {
        val fetched = 1_700_000_000_000L
        val prices = MarketPrices(CoinPrice(150.0, 2.5, fetched), CoinPrice(40.0, null, fetched - 300_001),
            CoinPrice(1.0, null), fetched, "Price data by CoinGecko API")
        val fresh = offlineQuote(prices, "0.25", "SOL", fetched + 300_000)
        assertTrue(fresh.startsWith("≈ $37.50 USD · Cached CoinGecko price · "))
        val expired = offlineQuote(prices, "0.25", "SOL", fetched + 300_001)
        assertTrue(expired.startsWith("CoinGecko price expired · "))
        assertTrue(expired.substringAfter(" · ") == fresh.substringAfterLast(" · "))
        assertTrue(offlineQuote(prices, "2", "ZEC", fetched).startsWith("CoinGecko price expired"))
        assertTrue(offlineQuote(prices, "0.000001", "sol", fetched).startsWith("≈ < $0.01"))
        assertEquals("USD estimate unavailable", offlineQuote(prices, "0", "SOL", fetched))
        for (symbol in listOf("USDC", "UNKNOWN"))
            assertEquals("CoinGecko price unavailable", offlineQuote(prices, "1", symbol, fetched))
        assertEquals("CoinGecko price unavailable", offlineQuote(null, "1", "SOL", fetched))
        assertEquals("CoinGecko price unavailable", offlineQuote(prices, "1", "SOL", fetched - 30_001))
    }
}
