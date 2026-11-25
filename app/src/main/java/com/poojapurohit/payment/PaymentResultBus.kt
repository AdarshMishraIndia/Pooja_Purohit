package com.poojapurohit.payment

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Carries the Razorpay SDK callbacks from the Activity to whichever ViewModel started the payment.
 *
 * Razorpay runs Checkout in its own Activity, so ours can be destroyed and recreated while the
 * sheet is open. The callbacks therefore cannot depend on screen state: they only post here, and the
 * ViewModel (which survives recreation) picks the result up.
 *
 * Only one payment runs at a time, so a single slot is enough.
 */
object PaymentResultBus {
    private val _result = MutableStateFlow<PaymentResult?>(null)
    val result: StateFlow<PaymentResult?> = _result.asStateFlow()

    fun post(result: PaymentResult) {
        _result.value = result
    }

    /** Clears the slot only if it still holds the result the caller just handled. */
    fun consume(handled: PaymentResult) {
        _result.compareAndSet(handled, null)
    }

    /** Called before each new Checkout session so a stale result can never be picked up. */
    fun clear() {
        _result.value = null
    }
}
