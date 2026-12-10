package app.zigs.android.seeker

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object Base58 {
    private const val alphabet = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    private val base = BigInteger.valueOf(58)

    fun encode(bytes: ByteArray): String {
        var value = BigInteger(1, bytes)
        val text = StringBuilder()
        while (value.signum() > 0) {
            val (quotient, digit) = value.divideAndRemainder(base)
            text.append(alphabet[digit.toInt()])
            value = quotient
        }
        repeat(bytes.takeWhile { it == 0.toByte() }.size) { text.append('1') }
        return text.reverse().toString()
    }

    fun decode(text: String): ByteArray {
        var value = BigInteger.ZERO
        for (char in text) {
            val digit = alphabet.indexOf(char)
            require(digit >= 0) { "This is not a Solana address." }
            value = value.multiply(base).add(BigInteger.valueOf(digit.toLong()))
        }
        val body = value.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        return ByteArray(text.takeWhile { it == '1' }.length) + body
    }

    fun publicKey(address: String): ByteArray = decode(address).also {
        require(it.size == 32) { "This is not a Solana address." }
    }
}

// A one-instruction System Program transfer, left unsigned for the Seeker wallet to sign.
internal object SolanaTransfer {
    private val systemProgram = ByteArray(32)

    fun build(from: ByteArray, to: ByteArray, lamports: Long, blockhash: ByteArray): ByteArray {
        require(from.size == 32 && to.size == 32 && blockhash.size == 32)
        require(lamports > 0) { "Enter an amount above zero." }
        require(!from.contentEquals(to)) { "The Seeker wallet and this wallet are the same address." }
        val data = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(2).putLong(lamports).array()
        val message = ByteArrayOutputStream().apply {
            write(byteArrayOf(1, 0, 1))
            write(3)
            write(from)
            write(to)
            write(systemProgram)
            write(blockhash)
            write(byteArrayOf(1, 2, 2, 0, 1, data.size.toByte()))
            write(data)
        }.toByteArray()
        return byteArrayOf(1) + ByteArray(64) + message
    }

    fun lamports(sol: String): Long {
        val amount = sol.trim().toBigDecimalOrNull() ?: throw IllegalArgumentException("Enter an amount in SOL.")
        require(amount.signum() > 0 && amount.scale() <= 9) { "Enter an amount above zero, up to 9 decimals." }
        return amount.movePointRight(9).longValueExact()
    }
}
