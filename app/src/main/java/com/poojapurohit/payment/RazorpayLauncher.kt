package com.poojapurohit.payment

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import com.razorpay.Checkout
import com.razorpay.PaymentResultListener
import org.json.JSONObject

/** Opens Razorpay Checkout for an order the server has already created. */
object RazorpayLauncher {

    private const val MERCHANT_NAME = "Pooja Purohit"
    private const val BRAND_COLOR = "#811C01"
    private const val MAX_RETRIES = 4 // Razorpay recommends 4; larger values can loop

    /**
     * The hosting Activity must implement [PaymentResultListener]: Razorpay reports the outcome
     * to it, and the Activity forwards it to [PaymentResultBus].
     */
    fun open(
        activity: Activity,
        order: PaymentOrder,
        description: String,
        email: String?,
        contact: String?
    ) {
        require(activity is PaymentResultListener) {
            "${activity::class.java.simpleName} must implement PaymentResultListener"
        }
        PaymentResultBus.clear()

        val checkout = Checkout()
        checkout.setKeyID(order.keyId)

        val options = JSONObject().apply {
            put("name", MERCHANT_NAME)
            put("description", description.ifBlank { "Pooja booking" })
            put("order_id", order.orderId)
            put("currency", order.currency)
            put("amount", order.amountPaise.toString()) // paise, as the server computed it
            put("theme.color", BRAND_COLOR)
            if (!email.isNullOrBlank()) put("prefill.email", email)
            if (!contact.isNullOrBlank()) put("prefill.contact", contact)
            put("retry", JSONObject().apply {
                put("enabled", true)
                put("max_count", MAX_RETRIES)
            })
        }
        checkout.open(activity, options)
    }
}

/** Compose gives us a Context that may be wrapped; unwrap it to the hosting Activity. */
fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
