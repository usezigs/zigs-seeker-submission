package app.zigs.android.seeker

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarketScreenTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun find(root: Node?, match: (Node) -> Boolean): Node? {
        root ?: return null
        if (match(root)) return root
        return (0 until root.childCount).firstNotNullOfOrNull { find(root.getChild(it), match) }
    }
    private fun awaitNode(match: (Node) -> Boolean): Node {
        val deadline = SystemClock.elapsedRealtime() + 8000
        do {
            find(instrumentation.uiAutomation.rootInActiveWindow, match)?.let { return it }
            Thread.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Expected control did not appear on the market screen.")
    }
    private fun click(label: String) {
        val deadline = SystemClock.elapsedRealtime() + 8000
        do {
            var node: Node? = find(instrumentation.uiAutomation.rootInActiveWindow) { it.text?.toString() == label }
            while (node != null && !node.isClickable) node = node.parent
            if (node != null && node.isEnabled && node.performAction(Node.ACTION_CLICK)) return
            Thread.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Could not activate the market control.")
    }

    @Test fun widgetDestinationCanSaveAndRemoveAnAlertWithoutOpeningAWallet() {
        val ctx = instrumentation.targetContext
        val watch = MarketWatch(ctx)
        val alert = PriceAlert("sol", AlertDirection.Above, 4321.98)
        assertFalse("Use an isolated emulator without the fixture alert.", alert in watch.alerts())
        val activity = instrumentation.startActivitySync(Intent(ctx, MarketAlertsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            if (InstrumentationRegistry.getArguments().getString("captureMarketScreen") == "1") {
                awaitNode { it.text?.toString()?.startsWith("SOL · $") == true }
                instrumentation.runOnMainSync {
                    val root = activity.findViewById<android.view.View>(android.R.id.content)
                    val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height,
                        android.graphics.Bitmap.Config.ARGB_8888)
                    root.draw(android.graphics.Canvas(bitmap))
                    ctx.cacheDir.resolve("judge-market-screen.png").outputStream().use {
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                    bitmap.recycle()
                }
            }
            val input = awaitNode { it.isEditable }
            val change = Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "4321.98") }
            assertTrue(input.performAction(Node.ACTION_SET_TEXT, change))
            click("Save alert")
            val remove = "Remove SOL above ${targetUsd(alert.usd)}"
            awaitNode { it.text?.toString() == remove }
            assertTrue(alert in watch.alerts())
            click(remove)
            instrumentation.waitForIdleSync()
            assertFalse(alert in watch.alerts())
        } finally {
            if (alert in watch.alerts()) watch.removeAlert(alert)
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
