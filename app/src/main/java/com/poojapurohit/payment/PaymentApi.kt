package com.poojapurohit.payment

import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * Client for the payment Cloud Functions (region asia-south1).
 *
 * The app never sends an amount: the server decides the price from Firestore and returns the
 * order that Razorpay Checkout must be opened with.
 */
object PaymentApi {

    private const val REGION = "asia-south1"
    private const val GENERIC_ERROR = "Could not start the payment. Please try again."

    private val functions: FirebaseFunctions
        get() = FirebaseFunctions.getInstance(REGION)

    /** Creates (or restarts) a PENDING_PAYMENT booking and returns its Razorpay order. */
    suspend fun createBookingAndOrder(
        purohitId: String,
        serviceId: String,
        scheduledDateMillis: Long,
        address: String,
        latitude: Double,
        longitude: Double
    ): PaymentOrder = call(
        "createBookingAndOrder",
        mapOf(
            "purohitId" to purohitId,
            "serviceId" to serviceId,
            "scheduledDateMillis" to scheduledDateMillis,
            "address" to address,
            "latitude" to latitude,
            "longitude" to longitude
        )
    )

    /** Returns a payable order for an existing PENDING_PAYMENT booking ("pay now"). */
    suspend fun getOrderForBooking(bookingId: String): PaymentOrder =
        call("getOrderForBooking", mapOf("bookingId" to bookingId))

    private suspend fun call(name: String, data: Map<String, Any>): PaymentOrder {
        val response: Any? = try {
            functions.getHttpsCallable(name).call(data).await().data
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFunctionsException) {
            throw PaymentException(userMessage(e), e)
        } catch (e: Exception) {
            throw PaymentException(GENERIC_ERROR, e)
        }
        return parse(response)
    }

    /** Only codes the server raises deliberately carry a message meant for the customer. */
    private fun userMessage(e: FirebaseFunctionsException): String = when (e.code) {
        FirebaseFunctionsException.Code.UNAUTHENTICATED ->
            "Your session has expired. Please sign in again."
        FirebaseFunctionsException.Code.UNAVAILABLE,
        FirebaseFunctionsException.Code.DEADLINE_EXCEEDED ->
            "Network problem. Check your connection and try again."
        FirebaseFunctionsException.Code.INVALID_ARGUMENT,
        FirebaseFunctionsException.Code.NOT_FOUND,
        FirebaseFunctionsException.Code.ALREADY_EXISTS,
        FirebaseFunctionsException.Code.FAILED_PRECONDITION ->
            e.message?.takeIf { it.isNotBlank() } ?: GENERIC_ERROR
        else -> GENERIC_ERROR
    }

    private fun parse(response: Any?): PaymentOrder {
        val map = response as? Map<*, *>
            ?: throw PaymentException("Unexpected response from the server.")
        val bookingId = map["bookingId"] as? String
        val orderId = map["orderId"] as? String
        val amountPaise = (map["amountPaise"] as? Number)?.toLong()
        val currency = map["currency"] as? String
        val keyId = map["keyId"] as? String
        if (bookingId == null || orderId == null || amountPaise == null || currency == null || keyId == null) {
            throw PaymentException("Unexpected response from the server.")
        }
        return PaymentOrder(bookingId, orderId, amountPaise, currency, keyId)
    }
}
