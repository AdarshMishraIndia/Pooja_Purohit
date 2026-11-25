package com.poojapurohit.payment

/** Everything Razorpay Checkout needs for one payment attempt, as decided by the server. */
data class PaymentOrder(
    val bookingId: String,
    val orderId: String,
    val amountPaise: Long,
    val currency: String,
    val keyId: String
)

/** Outcome of a Razorpay Checkout session, as reported by the SDK callbacks. */
sealed interface PaymentResult {
    data class Success(val razorpayPaymentId: String) : PaymentResult

    /** [cancelled] is true when the customer closed Checkout without paying. */
    data class Failure(val code: Int, val message: String, val cancelled: Boolean) : PaymentResult
}

/** A payment-start failure whose message is safe to show to the customer. */
class PaymentException(message: String, cause: Throwable? = null) : Exception(message, cause)
