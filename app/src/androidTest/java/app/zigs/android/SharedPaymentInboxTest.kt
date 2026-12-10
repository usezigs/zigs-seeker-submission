package app.zigs.android

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedPaymentInboxTest {
    @Test
    fun mainActivityAcceptsPaymentSchemesAndPlainTextShares() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val open = listOf("zcash:example", "solana:example", "zigs://pay/request/example").map {
            Intent(Intent.ACTION_VIEW, Uri.parse(it)).addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val allowed = open + Intent(Intent.ACTION_SEND).setType("text/plain")
        allowed.forEach { intent ->
            val activity = app.packageManager.resolveActivity(intent.setPackage(app.packageName),
                PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
            assertEquals(MainActivity::class.java.name, activity?.name)
        }
        val https = Intent(Intent.ACTION_VIEW, Uri.parse("https://wallet.example.invalid/")).setPackage(app.packageName)
        assertNull(app.packageManager.resolveActivity(https, PackageManager.MATCH_DEFAULT_ONLY))
        val wrongPath = Intent(Intent.ACTION_VIEW, Uri.parse("zigs://pay/other/example")).setPackage(app.packageName)
        assertNull(app.packageManager.resolveActivity(wrongPath, PackageManager.MATCH_DEFAULT_ONLY))
    }

    @Test
    fun androidBrowserIntentCarriesTheExactTrackedRequest() {
        val request = TrackedZcashRequest("3b".repeat(16), WalletNetwork.Testnet, requestTestAddress, 7_500_000L)
        val intent = trackedRequestHandoff(request)
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(app.packageName, intent.`package`)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        val inbox = SharedPaymentInbox()
        assertTrue(inbox.receive(intent))
        val text = checkNotNull(inbox.link.value?.text)
        assertEquals(request, TrackedZcashRequest.fromLink(text))
        for (invalid in listOf("$text?wallet=untrusted", "$text#ignored", text.replace("pay/", "pay:443/"),
            text.replace("/request/", "/other/"), text.replace("pay/", "other@pay/"),
            text.replace("/request/", "/request/%2F"))) {
            assertTrue(runCatching { TrackedZcashRequest.fromLink(invalid) }.isFailure)
        }
    }

    @Test
    fun newerSharesReplacePendingLinksAndStaleActionsCannotConsumeThem() {
        val inbox = SharedPaymentInbox()
        val first = "zcash:$requestTestAddress?amount=0.25"
        assertTrue(inbox.receive(Intent(Intent.ACTION_VIEW, Uri.parse(first))))
        val earlier = checkNotNull(inbox.link.value)
        assertEquals(first, earlier.text)
        assertFalse(inbox.receive(Intent(Intent.ACTION_VIEW, Uri.parse("zigs://join#example"))))
        assertFalse(inbox.receive(Intent(Intent.ACTION_SEND).setType("application/octet-stream")))
        assertEquals(earlier, inbox.link.value)
        val repeated = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "  $first\n")
        assertTrue(inbox.receive(repeated))
        val current = checkNotNull(inbox.link.value)
        assertFalse(inbox.consume(earlier))
        assertEquals(first, current.text)
        assertTrue(inbox.consume(current))
        assertNull(inbox.link.value)
        assertTrue(inbox.receive(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "x".repeat(12_001))))
        assertNull(checkNotNull(inbox.link.value).text)
    }
}

internal fun trackedRequestHandoff(request: TrackedZcashRequest): Intent {
    val app = InstrumentationRegistry.getInstrumentation().targetContext
    val payload = request.link("https://wallet.example.invalid/".toHttpUrl()).substringAfter("#request/")
    val uri = "intent://pay/request/$payload#Intent;scheme=zigs;package=${app.packageName};end"
    return Intent.parseUri(uri, Intent.URI_INTENT_SCHEME).addCategory(Intent.CATEGORY_BROWSABLE)
}
