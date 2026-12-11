package app.zigs.android.seeker

import org.junit.Assert.*
import org.junit.Test

class PriceAlertTest {
    private val above = PriceAlert("sol", AlertDirection.Above, 100.0)
    private val below = PriceAlert("zec", AlertDirection.Below, 100.0)
    private fun quote(value: Double?, at: Long) = CoinPrice(value, null, at)

    @Test fun crossingInEitherDirectionIncludesExactTarget() {
        assertTrue(above.crossed(quote(99.0, 1), quote(100.0, 2)))
        assertTrue(below.crossed(quote(101.0, 1), quote(100.0, 2)))
        assertFalse(above.crossed(quote(100.0, 1), quote(101.0, 2)))
        assertFalse(below.crossed(quote(99.0, 1), quote(98.0, 2)))
    }

    @Test fun fivePercentPresetUsesTheSelectedDirectionAndLeavesExactEditableTargets() {
        assertEquals("105", presetTarget(100.0, AlertDirection.Above))
        assertEquals("0.95", presetTarget(1.0, AlertDirection.Below))
        assertNull(presetTarget(0.000000001, AlertDirection.Below))
        assertNull(presetTarget(Double.NaN, AlertDirection.Above))
        assertTrue(targetDistance(95.0, 100.0, AlertDirection.Above).contains("new crossing"))
        assertTrue(targetDistance(105.0, 100.0, AlertDirection.Above).contains("5.00% above"))
    }

    @Test fun thresholdLabelPreservesEveryEnteredDecimal() {
        assertEquals("$100.005", targetUsd(100.005))
        assertEquals("$0.00000001", targetUsd(0.00000001))
    }

    @Test fun oldDuplicateMissingAndFirstSamplesDoNotNotify() {
        for (old in listOf(quote(null, 1), quote(99.0, 0), quote(99.0, 2), quote(99.0, 3))) {
            assertFalse(above.crossed(old, quote(105.0, 2)))
        }
        assertFalse(above.crossed(quote(99.0, 1), quote(null, 2)))
    }
}
