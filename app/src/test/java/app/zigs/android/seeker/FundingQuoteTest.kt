package app.zigs.android.seeker

import org.junit.Assert.*
import org.junit.Test

class FundingQuoteTest {
    @Test fun firstRunAndUnknownNetworksUseTestSol() {
        assertEquals(SeekerNetwork.Devnet, fundingNetwork(null))
        assertEquals(SeekerNetwork.Devnet, fundingNetwork("unknown"))
        assertEquals(SeekerNetwork.Mainnet, fundingNetwork("Mainnet"))
        assertEquals(SeekerNetwork.Devnet, fundingNetwork("Devnet"))
    }

    @Test fun referenceUsesDecimalRoundingAndPreservesSmallAmounts() {
        assertEquals("$0.15", referenceUsd("0.001", 150.25))
        assertEquals("< $0.01", referenceUsd("0.000000001", 150.0))
        assertEquals("$1.01", referenceUsd("1", 1.005))
        for (invalid in listOf("0", "-1", "NaN", "1e3", "0.0000000001", "")) {
            assertNull(referenceUsd(invalid, 150.0))
        }
        for (rate in listOf(null, 0.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertNull(referenceUsd("1", rate))
        }
    }

    @Test fun freshnessUsesProviderTimeAndRejectsFutureOrMissingQuotes() {
        val now = 1_800_000_000_000L
        fun age(at: Long, rate: Double? = 100.0) = quoteAge(CoinPrice(rate, null, at), now)
        assertEquals(QuoteAge.Fresh, age(now - 300_000))
        assertEquals(QuoteAge.Stale, age(now - 300_001))
        assertEquals(QuoteAge.Missing, age(now + 31_000))
        assertEquals(QuoteAge.Missing, age(0))
        assertEquals(QuoteAge.Missing, age(now, Double.NaN))
        assertEquals(QuoteAge.Missing, age(now, null))
    }
}
