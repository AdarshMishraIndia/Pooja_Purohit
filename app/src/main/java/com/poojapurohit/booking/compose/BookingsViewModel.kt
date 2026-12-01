package com.poojapurohit.booking.compose

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.poojapurohit.booking.data.BookingsRepository
import com.poojapurohit.booking.data.WrongOtpException
import com.poojapurohit.data.model.BookingDoc
import com.poojapurohit.data.model.BookingCategory
import com.poojapurohit.data.model.BookingStatus
import com.poojapurohit.data.model.category
import com.poojapurohit.payment.PaymentApi
import com.poojapurohit.payment.PaymentException
import com.poojapurohit.payment.PaymentOrder
import com.poojapurohit.payment.PaymentResult
import com.poojapurohit.payment.PaymentResultBus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

data class BookingsUiState(
    val activeBookings    : List<BookingDoc> = emptyList(),
    val cancelledBookings : List<BookingDoc> = emptyList(),
    val completedBookings : List<BookingDoc> = emptyList(),
    val isLoading         : Boolean       = true,
    val error             : String?       = null,
    val highlightedBookingId: String?     = null,
    val requestedTabIndex : Int           = 0,

    /**
     * Non-null when the purohit has clicked "Complete Order" and the OTP
     * has been successfully written to Firestore. The UI should show the
     * OTP input dialog at this point.
     *
     * Cleared on successful verification or explicit dismissal.
     */
    val otpPendingBooking : BookingDoc?      = null,

    /**
     * True while [initiateCompletion] or [verifyOtpAndComplete] is in flight.
     * Used to show a loading indicator inside the OTP dialogue.
     */
    val otpLoading        : Boolean       = false,

    /** Fetching the Razorpay order for a "pay now" tap. */
    val isPreparingPayment  : Boolean = false,

    /** Checkout reported success; waiting for the server (webhook) to mark the booking PAYMENT_DONE. */
    val isConfirmingPayment : Boolean = false,

    /** One-shot request for the screen to open Razorpay Checkout; cleared once launched. */
    val checkoutRequest     : CheckoutRequest? = null
)

/** Everything the screen needs to open Razorpay Checkout for an existing booking. */
data class CheckoutRequest(
    val order      : PaymentOrder,
    val description: String,
    val email      : String?,
    val contact    : String?
)

sealed interface BookingsEffect {
    data class ShowToast   (val message: String) : BookingsEffect
    data class ShowSnackbar(val message: String) : BookingsEffect
}

@HiltViewModel
class BookingsViewModel @Inject constructor(
    private val repository: BookingsRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(BookingsUiState())
    val uiState: StateFlow<BookingsUiState> = _uiState.asStateFlow()

    private val _effect = MutableSharedFlow<BookingsEffect>(extraBufferCapacity = 1)
    val effect: SharedFlow<BookingsEffect> = _effect.asSharedFlow()

    private val userBookings    = MutableStateFlow<List<BookingDoc>>(emptyList())
    private val purohitBookings = MutableStateFlow<List<BookingDoc>>(emptyList())

    /** The order of the payment attempt in flight. Results that arrive without one are ignored. */
    private var activeOrder: PaymentOrder? = null

    init {
        observeUserBookings()
        observePurohitBookings()
        observeMerged()
        observePaymentResults()
    }

    private fun observeUserBookings() {
        viewModelScope.launch {
            repository.observeUserBookings().collect { result ->
                result
                    .onSuccess { list -> userBookings.value = list }
                    .onFailure { e   -> _uiState.update { it.copy(error = e.message) } }
            }
        }
    }

    private fun observePurohitBookings() {
        viewModelScope.launch {
            repository.observePurohitBookings().collect { result ->
                result
                    .onSuccess { list -> purohitBookings.value = list }
                    .onFailure { e   -> _uiState.update { it.copy(error = e.message) } }
            }
        }
    }

    private fun observeMerged() {
        viewModelScope.launch {
            combine(userBookings, purohitBookings) { fromUser, fromPurohit ->
                (fromUser + fromPurohit)
                    .distinctBy { it.bookingId }
                    .sortedByDescending { it.createdAt?.seconds ?: 0L }
            }.collect { merged ->
                val grouped = merged.groupBy { it.status.category }
                _uiState.update { state ->
                    state.copy(
                        activeBookings    = grouped[BookingCategory.ACTIVE]    ?: emptyList(),
                        cancelledBookings = grouped[BookingCategory.CANCELLED] ?: emptyList(),
                        completedBookings = grouped[BookingCategory.COMPLETED] ?: emptyList(),
                        isLoading         = false,
                        error             = null
                    )
                }
            }
        }
    }

    // ── Deep link ─────────────────────────────────────────────────────────────

    fun handleDeepLink(bookingId: String) {
        if (bookingId.isBlank()) return
        val current = _uiState.value
        val tabIndex = when {
            current.activeBookings.any    { it.bookingId == bookingId } -> 0
            current.cancelledBookings.any { it.bookingId == bookingId } -> 1
            current.completedBookings.any { it.bookingId == bookingId } -> 2
            else -> 0
        }
        _uiState.update { it.copy(highlightedBookingId = bookingId, requestedTabIndex = tabIndex) }
    }

    fun clearHighlight() = _uiState.update { it.copy(highlightedBookingId = null) }

    // ── Actions ───────────────────────────────────────────────────────────────

    fun acceptBooking(booking: BookingDoc) {
        viewModelScope.launch {
            val now = Timestamp.now()
            repository.updateBookingStatus(booking.bookingId, BookingStatus.ACCEPTED)
                .onSuccess {
                    applyLocalUpdate(booking.copy(status = BookingStatus.ACCEPTED, confirmedAt = now, updatedAt = now))
                    _effect.emit(BookingsEffect.ShowSnackbar("Booking accepted"))
                }
                .onFailure { e ->
                    _effect.emit(BookingsEffect.ShowSnackbar(e.message ?: "Action failed. Please try again."))
                }
        }
    }

    fun rejectBookingWithRemarks(booking: BookingDoc, remarks: String) {
        val trimmed = remarks.trim()
        if (trimmed.isBlank()) {
            viewModelScope.launch {
                _effect.emit(BookingsEffect.ShowSnackbar("Please provide a reason for rejection."))
            }
            return
        }
        viewModelScope.launch {
            repository.rejectBookingWithRemarks(booking.bookingId, trimmed)
                .onSuccess {
                    applyLocalUpdate(
                        booking.copy(
                            status    = BookingStatus.REJECTED,
                            comments  = trimmed,
                            updatedAt = Timestamp.now()
                        )
                    )
                    _effect.emit(BookingsEffect.ShowSnackbar("Booking rejected."))
                }
                .onFailure { e ->
                    _effect.emit(BookingsEffect.ShowSnackbar(e.message ?: "Rejection failed. Please try again."))
                }
        }
    }

    fun cancelBooking(booking: BookingDoc) {
        val status = if (currentUserIsPurohitFor(booking))
            BookingStatus.CANCELLED_BY_PUROHIT
        else
            BookingStatus.CANCELLED_BY_USER
        updateStatus(booking, status, "Booking cancelled")
    }

    // ── Payment (pay now for a PENDING_PAYMENT booking) ───────────────────────

    /** "Restart Payment" tap: asks the server for a payable order, then the screen opens Checkout. */
    fun onPayNow(booking: BookingDoc) {
        val state = _uiState.value
        if (state.isPreparingPayment || state.isConfirmingPayment || state.checkoutRequest != null) return

        _uiState.update { it.copy(isPreparingPayment = true) }
        viewModelScope.launch {
            try {
                val order = PaymentApi.getOrderForBooking(booking.bookingId)
                activeOrder = order
                // isPreparingPayment stays true until the screen reports that Checkout is open.
                _uiState.update {
                    it.copy(
                        checkoutRequest = CheckoutRequest(
                            order       = order,
                            description = booking.serviceName,
                            email       = FirebaseAuth.getInstance().currentUser?.email,
                            contact     = booking.userPhone
                        )
                    )
                }
            } catch (e: PaymentException) {
                _uiState.update { it.copy(isPreparingPayment = false) }
                _effect.emit(BookingsEffect.ShowSnackbar(e.message ?: "Could not start the payment. Please try again."))
            }
        }
    }

    /** The screen opened Razorpay Checkout. */
    fun onCheckoutLaunched() =
        _uiState.update { it.copy(isPreparingPayment = false, checkoutRequest = null) }

    /** The screen could not open Razorpay Checkout. The booking is unchanged and stays payable. */
    fun onCheckoutLaunchFailed() {
        activeOrder = null
        _uiState.update { it.copy(isPreparingPayment = false, checkoutRequest = null) }
        viewModelScope.launch {
            _effect.emit(BookingsEffect.ShowSnackbar("Could not open the payment screen. Please try again."))
        }
    }

    private fun observePaymentResults() {
        viewModelScope.launch {
            PaymentResultBus.result.collect { result ->
                val order = activeOrder
                if (result == null || order == null) return@collect
                PaymentResultBus.consume(result)
                when (result) {
                    is PaymentResult.Success -> confirmPayment(order)
                    is PaymentResult.Failure -> onPaymentFailed(result)
                }
            }
        }
    }

    /**
     * The SDK says the payment succeeded, but the booking only counts as paid once the server has
     * verified it (Razorpay webhook). Wait for the booking list to show PAYMENT_DONE.
     */
    private suspend fun confirmPayment(order: PaymentOrder) {
        _uiState.update { it.copy(isPreparingPayment = false, isConfirmingPayment = true) }
        val confirmed = awaitPaid(order.bookingId)
        activeOrder = null
        _uiState.update { it.copy(isConfirmingPayment = false) }
        _effect.emit(
            BookingsEffect.ShowSnackbar(
                if (confirmed) "Payment successful!"
                else "Payment received. Confirmation is taking a little longer; your booking will update shortly."
            )
        )
    }

    private suspend fun onPaymentFailed(result: PaymentResult.Failure) {
        activeOrder = null
        _uiState.update { it.copy(isPreparingPayment = false, isConfirmingPayment = false) }
        _effect.emit(
            BookingsEffect.ShowSnackbar(
                if (result.cancelled) "Payment cancelled. If money was debited, this booking will update automatically."
                else "Payment failed. You can try again."
            )
        )
    }

    /** True once the user's booking list shows PAYMENT_DONE, false if that takes longer than the timeout. */
    private suspend fun awaitPaid(bookingId: String): Boolean =
        withTimeoutOrNull(CONFIRM_TIMEOUT_MS) {
            userBookings.first { list ->
                list.any { it.bookingId == bookingId && it.status == BookingStatus.PAYMENT_DONE }
            }
            true
        } ?: false

    // TODO(A6): delete with RazorpayStubDialog; no longer called from the UI.
    fun processPaymentStub(booking: BookingDoc, isSuccess: Boolean) {
        if (isSuccess) {
            updateStatus(booking, BookingStatus.PAYMENT_DONE, "Payment successful!")
        } else {
            viewModelScope.launch {
                _effect.emit(BookingsEffect.ShowSnackbar("Payment failed or cancelled."))
            }
        }
    }

    fun updateBookingAddressAndTime(
        booking          : BookingDoc,
        newAddress       : String,
        newScheduledDate : Timestamp,
        newCoordinates   : com.poojapurohit.data.model.Coordinates? = null
    ) {
        val trimmedAddress = newAddress.trim()
        if (trimmedAddress.isBlank()) {
            viewModelScope.launch {
                _effect.emit(BookingsEffect.ShowSnackbar("Address cannot be empty."))
            }
            return
        }
        viewModelScope.launch {
            repository.updateBookingAddressAndTime(booking, trimmedAddress, newScheduledDate, newCoordinates)
                .onSuccess {
                    applyLocalUpdate(
                        booking.copy(
                            address       = trimmedAddress,
                            scheduledDate = newScheduledDate,
                            coordinates   = newCoordinates ?: booking.coordinates,
                            updatedAt     = Timestamp.now()
                        )
                    )
                    _effect.emit(BookingsEffect.ShowSnackbar("Booking updated. Purohit has been notified."))
                }
                .onFailure { e ->
                    _effect.emit(BookingsEffect.ShowSnackbar(e.message ?: "Update failed. Please try again."))
                }
        }
    }

    // ── OTP completion flow ───────────────────────────────────────────────────

    /**
     * Step 1: Purohit taps "Complete Order".
     *
     * Generates a 6-digit OTP, writes it to [bookings/{id}.completionOtp],
     * then puts the booking into [otpPendingBooking] so the UI shows the
     * OTP input dialogue. The OTP itself is never surfaced in UI state.
     */
    fun initiateCompletion(booking: BookingDoc) {
        viewModelScope.launch {
            _uiState.update { it.copy(otpLoading = true) }
            repository.initiateCompletion(booking.bookingId)
                .onSuccess {
                    // OTP written successfully — show the input dialogue
                    _uiState.update { it.copy(otpPendingBooking = booking, otpLoading = false) }
                    _effect.emit(
                        BookingsEffect.ShowSnackbar("OTP sent to customer. Ask them for the code.")
                    )
                }
                .onFailure { e ->
                    _uiState.update { it.copy(otpLoading = false) }
                    _effect.emit(BookingsEffect.ShowSnackbar(e.message ?: "Failed to initiate completion. Try again."))
                }
        }
    }

    /**
     * Step 2: Purohit enters the OTP received verbally from the customer.
     *
     * Fetches the stored OTP from Firestore, compares it, and on match
     * atomically marks the booking COMPLETED and deletes [completionOtp].
     * On mismatch, emits a snackbar — the dialog stays open for retry.
     */
    fun verifyOtpAndComplete(booking: BookingDoc, inputOtp: String) {
        val trimmed = inputOtp.trim()
        if (trimmed.length != 6 || !trimmed.all { it.isDigit() }) {
            viewModelScope.launch {
                _effect.emit(BookingsEffect.ShowSnackbar("Enter the 6-digit code from the customer."))
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(otpLoading = true) }
            repository.verifyOtpAndComplete(booking.bookingId, trimmed)
                .onSuccess {
                    applyLocalUpdate(
                        booking.copy(
                            status        = BookingStatus.COMPLETED,
                            completionOtp = null,
                            updatedAt     = Timestamp.now()
                        )
                    )
                    _uiState.update { it.copy(otpPendingBooking = null, otpLoading = false) }
                    _effect.emit(BookingsEffect.ShowSnackbar("Booking marked as completed."))
                }
                .onFailure { e ->
                    _uiState.update { it.copy(otpLoading = false) }
                    val message = when (e) {
                        is WrongOtpException -> e.message ?: "Incorrect code."
                        else                 -> e.message ?: "Verification failed. Try again."
                    }
                    _effect.emit(BookingsEffect.ShowSnackbar(message))
                }
        }
    }

    /** Called when the purohit explicitly dismisses the OTP dialogue. */
    fun dismissOtpDialog() = _uiState.update { it.copy(otpPendingBooking = null, otpLoading = false) }

    // ── Internal helpers ──────────────────────────────────────────────────────

    private fun updateStatus(booking: BookingDoc, newStatus: BookingStatus, successMessage: String) {
        viewModelScope.launch {
            repository.updateBookingStatus(booking.bookingId, newStatus)
                .onSuccess {
                    applyLocalUpdate(booking.copy(status = newStatus, updatedAt = Timestamp.now()))
                    _effect.emit(BookingsEffect.ShowSnackbar(successMessage))
                }
                .onFailure { e ->
                    _effect.emit(BookingsEffect.ShowSnackbar(e.message ?: "Action failed. Please try again."))
                }
        }
    }

    private fun applyLocalUpdate(updated: BookingDoc) {
        userBookings.update    { list -> list.map { if (it.bookingId == updated.bookingId) updated else it } }
        purohitBookings.update { list -> list.map { if (it.bookingId == updated.bookingId) updated else it } }
    }

    // ── Role ──────────────────────────────────────────────────────────────────

    fun currentUserIsPurohitFor(booking: BookingDoc): Boolean {
        val uid = repository.currentUserId() ?: return false
        return uid == booking.purohitId
    }

    private companion object {
        const val CONFIRM_TIMEOUT_MS = 45_000L
    }
}