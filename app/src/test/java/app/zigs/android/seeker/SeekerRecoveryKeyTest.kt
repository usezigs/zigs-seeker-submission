package app.zigs.android.seeker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SeekerRecoveryKeyTest {
    // RFC 5869 test case 1, truncated to the first 32 bytes of output.
    @Test fun hkdfMatchesRfc5869() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = ByteArray(13) { it.toByte() }
        val info = ByteArray(10) { (0xf0 + it).toByte() }
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf",
            SeekerRecoveryKey.hkdf(ikm, salt, info).joinToString("") { "%02x".format(it) })
    }

    @Test fun passphraseIsStableAndSignatureBound() {
        val a = ByteArray(64) { it.toByte() }
        val b = ByteArray(64) { (it + 1).toByte() }
        assertEquals(SeekerRecoveryKey.passphrase(a), SeekerRecoveryKey.passphrase(a.copyOf()))
        assertNotEquals(SeekerRecoveryKey.passphrase(a), SeekerRecoveryKey.passphrase(b))
        assert(SeekerRecoveryKey.passphrase(a).length >= 12)
    }
}
