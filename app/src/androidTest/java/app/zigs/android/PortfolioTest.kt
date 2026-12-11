package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.math.BigDecimal
import java.nio.file.Files
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PortfolioTest {
    private val now = 1_800_000_000_000L

    @Test
    fun walletSplitIncludesBothChainsAndRejectsPartialReads() {
        val prices = mapOf(OverviewAsset.Zec to PortfolioPrice(BigDecimal("40"), now),
            OverviewAsset.Sol to PortfolioPrice(BigDecimal("100"), now),
            OverviewAsset.Usdc to PortfolioPrice(BigDecimal("0.98"), now))
        val market = WalletPortfolioPage(now, PortfolioValuation(null, emptyList()), emptyList(),
            "kraken", false, prices = prices)
        val zec = PublicZecBalance(50_000_000L, 1, false)
        val solana = PublicSolanaBalance("0.5", "10", "0")
        val funded = WalletPage(rules = WalletRules(2, 2, WalletNetwork.Mainnet), portfolio = market,
            balance = doc("spendable" to 175_000_000L, "pending" to 25_000_000L),
            zcashHistoryCurrent = true, zcashBalanceAt = now,
            publicZec = PublicZecState("Ready", PublicZecIdentity("synthetic-public-zec", emptyList())),
            publicZecFunds = PublicZecFunds.Ready(zec, now),
            solanaMode = SolanaSetupMode.PrivateMainnet,
            privateSolanaFunds = PrivateSolanaFunds.Ready(PrivateSolanaBalance(10, "1.5", "25", "0")),
            privateSolanaBalanceAt = now,
            publicSolana = SolanaSetupState("Ready", identity = PublicSolanaIdentity("synthetic-key",
                "synthetic-address", "synthetic-token", "synthetic-fee")),
            publicSolanaBalance = solana, publicSolanaBalanceAt = now)
        val both = overviewWalletSplit(funded, now)
        assertEquals("$254.50", portfolioMoney(checkNotNull(both.privateUsd)))
        assertEquals("$79.80", portfolioMoney(checkNotNull(both.publicUsd)))
        val publicOnlySolana = overviewWalletSplit(funded.copy(solanaMode = SolanaSetupMode.Public), now)
        assertEquals("$80.00", portfolioMoney(checkNotNull(publicOnlySolana.privateUsd)))
        assertEquals(both.publicUsd, publicOnlySolana.publicUsd)

        assertNull(overviewWalletSplit(funded.copy(zcashHistoryCurrent = false), now).privateUsd)
        assertNull(overviewWalletSplit(funded.copy(privateSolanaBalanceAt = now - 121_000), now).privateUsd)
        assertNull(overviewWalletSplit(funded.copy(publicSolana = null), now).publicUsd)
        assertNull(overviewWalletSplit(funded.copy(publicSolanaBalance = solana.copy(usdcError = "Unavailable")), now).publicUsd)
        assertNull(overviewWalletSplit(funded.copy(publicSolanaBalanceAt = now - 121_000), now).publicUsd)
        assertNull(overviewWalletSplit(funded.copy(publicZecFunds = PublicZecFunds.Ready(zec.copy(more = true), now)), now).publicUsd)
        assertNull(overviewWalletSplit(funded.copy(publicZecFunds = PublicZecFunds.Ready(zec, now - 121_000)), now).publicUsd)
        assertEquals("Reading the public ZEC balance",
            overviewWalletSplit(funded.copy(publicZecFunds = PublicZecFunds.Reading), now).publicZecNote)
        val missingPrice = overviewWalletSplit(funded.copy(portfolio = market.copy(prices = prices - OverviewAsset.Usdc)), now)
        assertNull(missingPrice.privateUsd)
        assertNull(missingPrice.publicUsd)

        val noSolana = funded.copy(solanaMode = null, solanaNotConfigured = true, publicSolana = null,
            publicZecFunds = PublicZecFunds.Ready(PublicZecBalance(0, 0, false), now))
        val privateOnly = overviewWalletSplit(noSolana, now)
        assertEquals("$80.00", portfolioMoney(checkNotNull(privateOnly.privateUsd)))
        assertEquals(0, privateOnly.publicUsd?.signum())
        assertNull(overviewWalletSplit(noSolana.copy(solanaNotConfigured = false), now).publicUsd)
    }

    @Test
    fun showsCompleteAllocationAndLabelsPartialAndTestnetBalances() {
        val prices = mapOf(OverviewAsset.Zec to PortfolioPrice(BigDecimal("40"), now - 100),
            OverviewAsset.Sol to PortfolioPrice(BigDecimal("100"), now - 100),
            OverviewAsset.Usdc to PortfolioPrice(BigDecimal.ONE, now - 100))
        val portfolio = WalletPortfolioPage(now, PortfolioValuation(null, emptyList()), emptyList(), "kraken",
            marketUnavailable = false, prices = prices)
        val page = WalletPage(rules = WalletRules(2, 2, WalletNetwork.Mainnet),
            balance = doc("spendable" to 200_000_000L), zcashHistoryCurrent = true, zcashBalanceAt = now,
            solanaMode = SolanaSetupMode.PrivateMainnet, privateSolanaBalanceAt = now,
            privateSolanaFunds = PrivateSolanaFunds.Ready(PrivateSolanaBalance(10, "1.5", "25", "0")),
            portfolio = portfolio)
        val allocated = portfolioAllocation(page, now)
        assertTrue(allocated.complete)
        assertEquals("$255.00", portfolioMoney(checkNotNull(allocated.value)))
        assertEquals("100.0%", portfolioShare(allocated.privateShare))
        assertEquals(listOf("31.4%", "68.6%"), allocated.chains.map { portfolioShare(it.share) })
        assertEquals(2, allocated.fundedChains)
        assertEquals(3, allocated.funded)

        val public = portfolioAllocation(page.copy(solanaMode = SolanaSetupMode.Public, publicSolanaBalanceAt = now,
            publicSolanaBalance = PublicSolanaBalance("1.5", "25", "0.01")), now)
        assertEquals("31.4%", portfolioShare(public.privateShare))
        assertFalse(public.assets.single { it.asset == OverviewAsset.Sol }.isPrivate)

        val partial = portfolioAllocation(page.copy(portfolio = portfolio.copy(prices = prices - OverviewAsset.Usdc)), now)
        assertFalse(partial.complete)
        assertEquals("$230.00", portfolioMoney(checkNotNull(partial.value)))
        assertNull(partial.privateShare)
        assertTrue(partial.chains.all { it.share == null })

        val stale = portfolioAllocation(page.copy(privateSolanaBalanceAt = now - 121_000), now)
        assertFalse(stale.complete)
        assertEquals("1.5 SOL", stale.assets.single { it.asset == OverviewAsset.Sol }.amountText)
        assertEquals("$80.00", portfolioMoney(checkNotNull(stale.value)))

        val testnet = portfolioAllocation(page.copy(rules = WalletRules(2, 2, WalletNetwork.Testnet)), now)
        assertEquals(3, testnet.funded)
        assertTrue(testnet.assets.all { it.price == null && it.value == null })
        assertNull(testnet.value)
    }

    @Test
    fun usesFreshBalancesWithoutInventingZerosOrClosingHistoryGaps() {
        val page = WalletPage(balance = doc("spendable" to 200_000_000L, "pending" to 1L),
            zcashHistoryCurrent = true, zcashBalanceAt = now - 50,
            solanaMode = SolanaSetupMode.PrivateMainnet, privateSolanaBalanceAt = now - 70,
            privateSolanaFunds = PrivateSolanaFunds.Ready(PrivateSolanaBalance(10, "1.000000001", "0", "0")),
            publicSolanaBalance = PublicSolanaBalance("30", "10", "0"), publicSolanaBalanceAt = now - 70)
        val prices = mapOf(OverviewAsset.Zec to PortfolioPrice(BigDecimal("40.125"), now - 100),
            OverviewAsset.Sol to PortfolioPrice(BigDecimal("102.40"), now - 110))
        val holdings = portfolioHoldings(page)
        val current = checkNotNull(valuePortfolio(holdings, prices, now).observation)
        assertEquals("$182.65", portfolioMoney(current.value))
        assertEquals(BigDecimal("1.000000001"), current.positions[1].amount)
        assertEquals(BigDecimal.ZERO, current.positions[2].usd)
        val incomplete = valuePortfolio(holdings, prices - OverviewAsset.Sol, now)
        assertEquals(listOf(OverviewAsset.Sol), incomplete.missing)
        assertNull(incomplete.observation)
        assertNull(valuePortfolio(holdings, prices, now + 121_000).observation)
        assertEquals(listOf(OverviewAsset.Zec), portfolioHoldings(page.copy(solanaNotConfigured = true)).map { it.asset })
        val public = portfolioHoldings(page.copy(solanaMode = SolanaSetupMode.Public))
        assertEquals(BigDecimal("30"), public[1].amount)
        assertEquals(BigDecimal("10"), public[2].amount)

        val first = current.copy(at = now - 410_000)
        val second = current.copy(at = now - 350_000)
        val third = current.copy(at = now - 80_000)
        val changed = current.copy(positions = current.positions.map { it.copy(amount = BigDecimal.ONE) })
        val points = portfolioPoints(listOf(first, second, third, changed), PortfolioRange.Day, now)
        assertEquals(listOf(true, false, true, true), points.map { it.breakBefore })
        assertEquals(first, nearestPortfolioPoint(points, 0f))
        assertEquals(changed, nearestPortfolioPoint(points, 1f))
        assertEquals(listOf(first), appendPortfolioObservation(listOf(first), first.copy(at = first.at + 30_000)))
        val many = (0..499).map { index -> PortfolioPoint(first.copy(at = first.at + index * 10_000), index in setOf(0, 153)) }
        val reduced = samplePortfolio(many)
        assertTrue(reduced.size <= 240)
        assertEquals(many.first(), reduced.first())
        assertEquals(many.last(), reduced.last())
        assertTrue(reduced.any { it.breakBefore && it.observation.at >= many[153].observation.at })
    }

    @Test
    fun requestsOnlyTheSharedPriceFeedAndRejectsBadQuotes() {
        val paths = mutableListOf<String>()
        var valid = true
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("GET", request.method)
            paths.add(request.url.encodedPath)
            val primary = request.url.encodedPath == "/api/market/prices"
            assertTrue(primary || request.url.encodedPath == "/portfolio/prices")
            assertNull(request.url.query)
            assertNull(request.body)
            assertNull(request.header("Authorization"))
            assertNull(request.header("Cookie"))
            val response = doc("source" to (if (primary) "coingecko" else "kraken"), "prices" to doc(
                "zec" to doc("usd" to (if (valid) 42.375 else -1), "at" to now),
                "sol" to doc("usd" to 88, "at" to now - 400_000),
                "usdc" to doc("usd" to 1, "at" to now + 90_000)))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(response.toString().toResponseBody("application/json".toMediaType())).build()
        }.build()
        val prices = PortfolioPrices(client, "https://example.invalid/groups/synthetic?key=synthetic".toHttpUrl())
        val first = prices.read(now)
        assertEquals("coingecko", first.source)
        assertEquals(mapOf(OverviewAsset.Zec to PortfolioPrice(BigDecimal("42.375"), now)), first.prices)
        assertEquals(first, prices.read(now + 59_999))
        assertEquals(listOf("/api/market/prices"), paths)
        valid = false
        assertTrue(prices.read(now + 60_000).unavailable)
        assertEquals(listOf("/api/market/prices", "/api/market/prices", "/portfolio/prices"), paths)
        valid = true
        assertFalse(prices.read(now + 65_000, retry = true).unavailable)
        assertEquals(listOf("/api/market/prices", "/api/market/prices", "/portfolio/prices", "/api/market/prices"), paths)
    }

    @Test
    fun reopensEncryptedHistoryAndKeepsAnUnreadableCopy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(context.cacheDir.toPath(), "synthetic-portfolio-").toFile()
        try {
            val group = "5".repeat(20)
            val key = randomBytes(32).base64Url()
            val position = PortfolioPosition(OverviewAsset.Zec, BigDecimal("3.00000001"), BigDecimal("42.375"), now, now)
            val observation = PortfolioObservation(now, listOf(position))
            PortfolioHistory(dir, group, key, "confidential", now).record(observation)
            val file = checkNotNull(dir.listFiles()).single()
            val original = file.readBytes()
            val text = original.decodeToString()
            assertFalse(text.contains("holdings"))
            assertFalse(text.contains("3.00000001"))
            assertEquals(listOf(observation), PortfolioHistory(dir, group, key, "confidential", now).observations)
            assertTrue(PortfolioHistory(dir, group, key, "public", now).observations.isEmpty())
            assertTrue(PortfolioHistory(dir, "6".repeat(20), key, "confidential", now).observations.isEmpty())
            val unreadable = PortfolioHistory(dir, group, randomBytes(32).base64Url(), "confidential", now)
            assertTrue(unreadable.observations.isEmpty())
            assertTrue(unreadable.notice.orEmpty().contains("encrypted copy has been kept"))
            unreadable.record(observation.copy(at = now + 1_000))
            assertTrue(original.contentEquals(file.readBytes()))
        } finally {
            dir.deleteRecursively()
        }
    }
}
