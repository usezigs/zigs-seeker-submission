package app.zigs.android

internal enum class ZecRenewalMode { Fresh, SameInputs }

internal data class ZecRenewal(val previous: PaymentReview, val mode: ZecRenewalMode)
