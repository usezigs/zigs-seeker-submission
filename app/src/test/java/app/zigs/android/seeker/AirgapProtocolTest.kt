package app.zigs.android.seeker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AirgapProtocolTest {
    @Test
    fun requestRoundTripAndDigestVerification() {
        val req = AirgapRequest.create(
            network = "Solana Devnet",
            wallet = "Treasury",
            recipient = "BFFg2kL4mN6pQ8rS9tU1vW2xY3zA4bC5dE6fG7hTvQ6",
            amount = "1.25",
            asset = "SOL",
            memo = "Q4 reserve",
        )
        val decoded = AirgapRequest.decode(req.encode())
        assertEquals(req, decoded)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTamperedRequestDigest() {
        val req = AirgapRequest.create("Solana Devnet", "Treasury", "BFFg2kL4mN6pQ8rS9tU1vW2xY3zA4bC5dE6fG7hTvQ6", "1.0")
        val parts = req.encode().split("|").toMutableList()
        parts[6] = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("9.9".encodeToByteArray())
        AirgapRequest.decode(parts.joinToString("|"))
    }

    @Test
    fun multiFrameQrSplitsAndReassemblesOutOfOrder() {
        val req = AirgapRequest.create(
            network = "Solana Mainnet",
            wallet = "Seeker Cold Vault",
            recipient = "BFFg2kL4mN6pQ8rS9tU1vW2xY3zA4bC5dE6fG7hTvQ6",
            amount = "12.5",
            asset = "SOL",
            memo = "Longer memo to guarantee multi-frame QR chunking across several animated frames",
        )
        val payload = req.encode()
        val frames = AirgapFrames.split(payload, maxChunk = 120)
        assertTrue("expected multiple frames", frames.size >= 3)

        val assembler = AirgapFrames.Assembler()
        val reversed = frames.reversed()
        for (i in 0 until reversed.size - 1) {
            assertNull(assembler.accept(reversed[i]))
        }
        val rebuilt = assembler.accept(reversed.last())
        assertEquals(payload, rebuilt)
    }

    @Test
    fun ed25519SignAndVerifyRejectsTamperedResponse() {
        val (seed, _) = AirgapCrypto.generateKeypair()
        val req = AirgapRequest.create("Solana Devnet", "Vault", "BFFg2kL4mN6pQ8rS9tU1vW2xY3zA4bC5dE6fG7hTvQ6", "0.5")
        val res = AirgapCrypto.signLocal(seed, req)
        val decodedRes = AirgapResponse.decode(res.encode())

        assertTrue(AirgapCrypto.verify(req, decodedRes))
        val differentReq = AirgapRequest.create("Solana Devnet", "Vault", "BFFg2kL4mN6pQ8rS9tU1vW2xY3zA4bC5dE6fG7hTvQ6", "0.6")
        assertFalse(AirgapCrypto.verify(differentReq, decodedRes))
    }
}
