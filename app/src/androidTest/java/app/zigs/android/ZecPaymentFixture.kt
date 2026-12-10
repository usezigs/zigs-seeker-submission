package app.zigs.android

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

internal suspend fun WalletPayments.awaitZecProof(
    device: SharedWallet, review: PaymentReview, wallet: JSONObject,
): ZecFinishStep.Send = withTimeout(12_000) {
    var proof = observedZecProof(device, review, wallet)
    while (proof == null) {
        delay(100)
        proof = observedZecProof(device, review, wallet)
    }
    proof
}

private fun WalletPayments.observedZecProof(device: SharedWallet, review: PaymentReview, wallet: JSONObject) =
    items(device.records(), wallet).singleOrNull { it.review == review }?.finishStep as? ZecFinishStep.Send

internal suspend fun WalletPayments.proveAndSubmitForFixture(
    device: SharedWallet, review: PaymentReview, wallet: JSONObject, terms: ZecSwapTerms? = null,
) {
    buildProof(review, wallet, terms)
    submit(review, awaitZecProof(device, review, wallet), wallet, terms)
}
