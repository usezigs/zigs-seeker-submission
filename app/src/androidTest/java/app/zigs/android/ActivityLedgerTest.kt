package app.zigs.android

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActivityLedgerTest {
    private val moveReview = PublicZecReview("synthetic-public-source", "synthetic-private-destination",
        "synthetic-digest", "synthetic-move", 1, 200_000, 190_000, 10_000, 900)
    private val move = PublicZecPaymentState(moveReview, PublicZecPaymentStatus.Confirmed, 2, false, false, false)
    private val received = ReceivedPayment(moveReview.txId, moveReview.value, true, 20, 1_765_321_000_000L,
        emptyList(), false)

    @Test
    fun matchingPublicToPrivateMoveReplacesItsReceiptRow() {
        val unrelated = received.copy(txid = "unrelated-synthetic-transaction")
        val page = WalletPage(zecMove = move, received = listOf(received, unrelated))
        val rows = walletActivity(page)
        assertEquals(2, rows.size)
        val row = rows.single { it.id == moveReview.txId }
        assertEquals(ActivityType.ZcashPublicMove, row.type)
        assertEquals("Make ZEC private", row.title)
        assertEquals("0.0019 ZEC", row.amount)
        assertTrue(row.estimatedDate)
        assertTrue(activityCsv(listOf(row)).contains("\"Yes\",\"Zcash testnet\",\"Move\",\"Make ZEC private\""))
        val mismatch = walletActivity(page.copy(received = listOf(received.copy(amount = 1))))
        assertEquals(2, mismatch.size)
    }

    @Test
    fun historyUsesLocalCalendarGroupsAndKeepsMissingDatesLast() {
        val now = Instant.parse("2026-03-30T00:01:00Z")
        val zone = ZoneId.of("Europe/Paris")
        val base = walletActivity(WalletPage(received = listOf(received))).single()
        val times = listOf(now, Instant.parse("2026-03-29T21:59:00Z"), Instant.parse("2026-03-25T18:00:00Z"), null)
        val groups = groupActivityDates(times.map { base.copy(at = it?.toEpochMilli()) }, now, zone)
        assertEquals(listOf("Today", "Yesterday", "This week", "Date unavailable"), groups.map { it.label })
    }

    @Test
    fun shieldedDebitIncludesFeeAndKeepsReportedSettlementSeparate() {
        val review = PaymentReview("synthetic-payment", emptyList(), 190_000, 10_000,
            "synthetic-hash", "synthetic-transaction", 900)
        val proposal = PaymentState(review, "On chain · approval unverified", pending = false)
        fun record(status: String) = walletActivity(WalletPage(payments = listOf(proposal.copy(status = status)))).single()
        val reported = record(proposal.status)
        assertEquals("0.002 ZEC", reported.amount)
        assertEquals("Proposed debit", reported.amountLabel)
        assertEquals(ActivityOutcome.Unverified, activityOutcome(reported.status))
        val submitted = record("Submitted · awaiting confirmation")
        assertEquals(ActivityOutcome.Submitted, activityOutcome(submitted.status))
        assertEquals("Proposed debit", submitted.amountLabel)
        val confirmed = record("Confirmed on chain")
        assertEquals(reported.amount, confirmed.amount)
        assertEquals(null, confirmed.amountLabel)
        assertEquals(ActivityOutcome.Confirmed, activityOutcome(confirmed.status))
        assertTrue(activityCsv(listOf(confirmed)).contains("\"0.002 ZEC\",\"Confirmed on chain\""))
    }

    @Test
    fun previewExpiresAndMinedHistoryOwnsTheTransaction() {
        val preview = PendingZcashReceipt(received.txid, received.amount)
        val snapshot = ZcashMempoolPreview(listOf(preview), nowMillis())
        val page = WalletPage(zcashMempool = snapshot)
        assertEquals(listOf(preview), page.pendingZcashReceipts(snapshot.elapsedAt))
        assertTrue(page.pendingZcashReceipts(snapshot.elapsedAt + zcashMempoolKeepMillis).isEmpty())
        val before = walletActivity(page).single()
        assertEquals(ActivityType.ZcashPendingReceipt, before.type)
        assertEquals("Not in a block yet", before.status)
        assertTrue(activityCsv(listOf(before)).contains("Incoming preview"))
        val after = walletActivity(page.copy(received = listOf(received))).single()
        assertEquals(before.id, after.id)
        assertEquals(ActivityType.ZcashReceipt, after.type)
    }

    @Test
    fun exportFreezesRowsAndCancellationDoesNotWrite() = runBlocking {
        val now = Instant.parse("2026-03-30T01:02:03.456Z")
        assertEquals("zigs-activity-2026-03-30_010203456.csv", activityExportFilename(now))
        assertFalse(activityExportFilename(now) == activityExportFilename(now.plusMillis(1)))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("synthetic-activity-", ".csv", context.cacheDir)
        try {
            val export = ActivityCsvExport(context.contentResolver, this)
            val original = walletActivity(WalletPage(zecMove = move)).single()
            val changing = mutableListOf(original)
            assertTrue(export.begin("synthetic-wallet", changing))
            assertFalse(export.begin("another-wallet", changing))
            changing[0] = original.copy(title = "Other synthetic row")
            export.picked(Uri.fromFile(file))
            withTimeout(6_000) { export.state.first { it.phase == ActivityExportPhase.Saved } }
            assertEquals(activityCsv(listOf(original)), file.readText())
            export.dismissStatus()
            assertTrue(export.begin("synthetic-wallet", changing))
            export.picked(null)
            assertEquals(ActivityExportPhase.Idle, export.state.value.phase)
            assertTrue(export.begin("synthetic-wallet", changing))
            export.clear()
            export.picked(Uri.fromFile(file))
            assertEquals(ActivityExportPhase.Idle, export.state.value.phase)
            assertEquals(activityCsv(listOf(original)), file.readText())
        } finally {
            file.delete()
        }
    }
}
