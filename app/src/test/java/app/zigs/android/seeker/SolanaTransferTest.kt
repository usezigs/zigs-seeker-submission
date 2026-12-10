package app.zigs.android.seeker

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SolanaTransferTest {
    private val from = Base58.publicKey("9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM")
    private val to = Base58.publicKey("HN7cABqLq46Es1jh92dQQisAq662SmxELLLsHHe4YWrH")
    private val blockhash = Base58.publicKey("EkSnNWid2cvwEVnVx9aBqawnmiCNiDgp3gUdkDPTKN1N")

    // Same transfer compiled with @solana/kit 5.5.1 (legacy message, one System Program transfer).
    private val expected = "01" + "00".repeat(64) +
        "010001037e8c088760bfde1dddcf32c17f209b8242ee52aaf131facd88d0ea2c6d0b06f2f323a84e2c6e7facb10c05210cc6409686d3" +
        "0343f2fb80d4e577f7e39acefa660000000000000000000000000000000000000000000000000000000000000000cc490e928cd2e387" +
        "3bb343fc95da33179ca60f4dbf46c2c36e91299d55d4e6b901020200010c02000000002f685900000000"

    @Test fun matchesSolanaKit() {
        val tx = SolanaTransfer.build(from, to, SolanaTransfer.lamports("1.5"), blockhash)
        assertEquals(expected, tx.joinToString("") { "%02x".format(it) })
    }

    @Test fun base58RoundTrips() {
        assertEquals("9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM", Base58.encode(from))
        assertArrayEquals(ByteArray(32), Base58.publicKey("11111111111111111111111111111111"))
        assertEquals("11111111111111111111111111111111", Base58.encode(ByteArray(32)))
    }

    @Test fun rejectsBadInput() {
        assertThrows(IllegalArgumentException::class.java) { SolanaTransfer.build(from, from, 1, blockhash) }
        assertThrows(IllegalArgumentException::class.java) { SolanaTransfer.lamports("0") }
        assertThrows(IllegalArgumentException::class.java) { SolanaTransfer.lamports("0.0000000001") }
        assertThrows(IllegalArgumentException::class.java) { Base58.publicKey("0OIl") }
    }
}
