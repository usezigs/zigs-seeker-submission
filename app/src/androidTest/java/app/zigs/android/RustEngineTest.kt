package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RustEngineTest {
    @Test
    fun bridgePreservesUtf8AndAuthenticatedFieldBindings() {
        val secret = ByteArray(32) { it.toByte() }.base64Url()
        val field = "groups/0123456789abcdef0123\nname"
        val source = "\"Café · 🦓\""
        val sealed = RustEngine.call("secretSeal", secret, field, source)
        assertEquals(source, RustEngine.call("secretOpen", secret, field, sealed))
        assertThrows(EngineError::class.java) {
            RustEngine.call("secretOpen", secret, "groups/0123456789abcdef0123\nother", sealed)
        }
    }

    @Test
    fun signingMatchesAppleWireFormat() {
        val group = "0123456789abcdef0123"
        val path = "confirm/2"
        val fields = doc("number" to "12345 67890 12345 67890 12345 67890", "at" to 1760000000000L)
        val publicKey = "03a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b8"
        val known = "HfeBGagkHgfSW/dlhgyAuMGNEUigk6iD3xyUyS0FrO035rvYkbv+qEvQtn/KczG4cpUvbg2vhBrKw2hQgWrfDw=="
        val key = ("302e020100300506032b657004220420".hexBytes() + ByteArray(32) { it.toByte() }).base64()
        assertEquals(known, SeatSigner.sign(group, path, 2, key, fields))
        assertTrue(SeatSigner.verify(group, path, SignatureFields(2, known, fields), publicKey))
        assertFalse(SeatSigner.verify(group, "confirm/1", SignatureFields(2, known, fields), publicKey))

        val (generatedPublic, generatedPrivate) = SeatSigner.generate()
        val signature = SeatSigner.sign(group, path, 2, generatedPrivate, fields)
        assertTrue(SeatSigner.verify(group, path, SignatureFields(2, signature, fields), generatedPublic))
    }
}
