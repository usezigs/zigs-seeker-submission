package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackedZcashRequestTest {
    private val request = TrackedZcashRequest("ab".repeat(16), WalletNetwork.Testnet, requestTestAddress, 10_000_000)
    private val origin = "https://wallet.example.invalid/".toHttpUrl()

    @Test
    fun usesTheWebLinkAndProposalId() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticTransfers") == "true")
        val webEncoded = "WyJhYmFiYWJhYmFiYWJhYmFiYWJhYmFiYWJhYmFiYWJhYiIsInQiLCJ1dGVzdDFtNmgweDVwMHJ5ZWozZTR" +
            "yYXN6azk5cnozazNneHpqMzVqN3lwdzNtbTk4dXhteHQzeDdtbm11MjJjcHJwbDdybHM0Y2M1a3h6dmhxeGp1NnBwNHJ4c3c" +
            "2YWpua20wZDRlZ2Y0eXJqeCIsIjEwMDAwMDAwIl0"
        assertEquals("https://wallet.example.invalid/#request/$webEncoded", request.link(origin))
        assertEquals(request, TrackedZcashRequest.fromLink(request.link(origin)))
        assertEquals("1714e3dc4fecba2c3219", request.proposalId("cd".repeat(10)))
        assertNotEquals(request.proposalId("cd".repeat(10)), request.copy(amount = 20).proposalId("cd".repeat(10)))
        val legacy = request.document().toString().encodeToByteArray().base64Url()
        assertEquals(request, TrackedZcashRequest.fromLink("https://wallet.example.invalid/#request/$legacy"))
        assertThrows(IllegalArgumentException::class.java) {
            TrackedZcashRequest.fromLink("https://wallet.example.invalid/#request/" +
                request.document().put("memo", "wrong").toString().encodeToByteArray().base64Url())
        }
        assertThrows(IllegalArgumentException::class.java) {
            TrackedZcashRequest.fromLink("http://wallet.example.invalid/#request/$webEncoded")
        }
        assertEquals(requestTestAddress, request.requireShieldedAddress())
    }

    @Test
    fun settlementRequiresFreshEvidenceWithMatchingAmountAndMemo() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticTransfers") == "true")
        val payment = ReceivedPayment("synthetic-credit", request.amount, true, 12, 1_800_000_000_000,
            listOf(request.memo), false)
        assertEquals(TrackedRequestStatus.Unknown, request.settlement(listOf(payment), false).status)
        assertEquals(TrackedRequestStatus.Unpaid,
            request.settlement(listOf(payment.copy(amount = payment.amount + 1), payment.copy(memos = emptyList())), true).status)
        assertEquals(TrackedRequestStatus.Confirming, request.settlement(listOf(payment.copy(confirmed = false)), true).status)
        assertEquals(TrackedRequestStatus.Paid, request.settlement(listOf(payment, payment), true).status)
        val duplicate = request.settlement(listOf(payment, payment.copy(txid = "other-synthetic-credit")), true)
        assertEquals(TrackedRequestStatus.Duplicate, duplicate.status)
        assertEquals("synthetic-credit", duplicate.txId)
        assertTrue(request.settlement(listOf(payment.copy(confirmed = false)), true).txId == null)
    }
}
