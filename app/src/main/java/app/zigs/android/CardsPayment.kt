package app.zigs.android

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val tokenProgram = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA"
private const val computeBudget = "ComputeBudget111111111111111111111111111111"
private const val memoProgram = "MemoSq4gqABAXKb96qnH8TysNcWxMyWCqXgDLGmfcHr"

internal fun buildCardsPayment(identity: CardsIdentity, review: CardsReview, blockhash: String): String {
    require(identity.payer == review.payer && review.order.state == CardOrderState.Review &&
        review.order.valueCents in cardCents && (review.recentBlockhash == null || review.recentBlockhash == blockhash)) {
        "Review the payment for this card wallet again."
    }
    val accounts = listOf(review.feePayer, review.payer, cardsUsdcAccount(review.payer), cardsUsdcAccount(review.payTo),
        cardsUsdcMint, computeBudget, tokenProgram, memoProgram)
    if (accounts.toSet().size != accounts.size) invalidCardsResponse()
    // Solana v0 with no lookup tables and the exact four sponsored USDC payment instructions.
    val message = ByteArrayOutputStream().apply {
        write(byteArrayOf(0x80.toByte(), 2, 1, 4, accounts.size.toByte()))
        accounts.forEach { write(NearBase58.decode(it, 32)) }
        write(NearBase58.decode(blockhash, 32))
        write(4)
        instruction(5, byteArrayOf(), littleEndian(5).put(2).putInt(20_000).array())
        instruction(5, byteArrayOf(), littleEndian(9).put(3).putLong(1).array())
        instruction(6, byteArrayOf(2, 4, 3, 1), littleEndian(10).put(12).putLong(review.amount).put(6).array())
        instruction(7, byteArrayOf(), randomBytes(16).hex().encodeToByteArray())
        write(0)
    }.toByteArray()
    val transaction = byteArrayOf(2) + ByteArray(64) + identity.signMessage(message) + message
    require(transaction.size <= 1232)
    val extra = doc("feePayer" to review.feePayer).apply {
        review.recentBlockhash?.let { put("recentBlockhash", it) }
    }
    val accepted = doc("scheme" to "exact", "network" to cardsMainnet, "asset" to cardsUsdcMint,
        "amount" to review.amount.toString(), "payTo" to review.payTo, "maxTimeoutSeconds" to review.timeoutSeconds,
        "extra" to extra)
    return doc("x402Version" to 2, "resource" to doc("url" to review.resourceUrl), "accepted" to accepted,
        "payload" to doc("transaction" to transaction.base64())).toString().encodeToByteArray().base64()
}

private fun littleEndian(length: Int) = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)

private fun ByteArrayOutputStream.instruction(program: Int, accounts: ByteArray, data: ByteArray) {
    require(accounts.size < 128 && data.size < 128)
    write(program)
    write(accounts.size)
    write(accounts)
    write(data.size)
    write(data)
}
