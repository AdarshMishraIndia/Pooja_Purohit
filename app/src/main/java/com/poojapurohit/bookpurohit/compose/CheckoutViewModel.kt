package com.poojapurohit.bookpurohit.compose

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.maps.model.LatLng
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.poojapurohit.data.model.BookingDoc
import com.poojapurohit.data.model.BookingStatus
import com.poojapurohit.data.model.PurohitDoc
import com.poojapurohit.data.model.UserDoc
import com.poojapurohit.payment.PaymentApi
import com.poojapurohit.payment.PaymentException
import com.poojapurohit.payment.PaymentOrder
import com.poojapurohit.payment.PaymentResult
import com.poojapurohit.payment.PaymentResultBus
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

data class CheckoutUiState(
    /** Creating the booking and the Razorpay order on the server. */
    val isLoading: Boolean = false,
    /** Payment went through; waiting for the server to mark the booking PAYMENT_DONE. */
    val isConfirmingPayment: Boolean = false,
    val bookingComplete: Boolean = false,
    val error: String? = null,
    val selectedService: String = "POOJA (Sri Ganesh, Sri Vishwakarma, Sri Satyanarayan, Maa Saraswati)",
    val address: String = "",
    val scheduledDateMillis: Long? = null,
    val completedBookingId: String? = null,

    // Display only. The amount actually charged is decided by the server.
    val amount: Long = 0L,

    // Map pin — mandatory before payment can proceed
    val coordinates: LatLng? = null,

    // Prefetched so Razorpay Checkout can be prefilled without extra reads
    val cachedUserPhone: String = "",
    val cachedUserName: String = "",
    val cachedPurohitName: String = "",
    val cachedPurohitPhone: String = "",
    val userEmail: String = "",
    val isPrefetchComplete: Boolean = false,

    /** One-shot request for the screen to open Razorpay Checkout; cleared once launched. */
    val checkoutRequest: PaymentOrder? = null
)

class CheckoutViewModel(
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val firestore = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()

    private val _uiState = MutableStateFlow(CheckoutUiState())
    val uiState: StateFlow<CheckoutUiState> = _uiState.asStateFlow()

    private val purohitId: String = savedStateHandle.get<String>("purohitId") ?: ""
    private val serviceId: String = savedStateHandle.get<String>("serviceId") ?: ""

    /** The order of the payment attempt in flight. Results that arrive without one are ignored. */
    private var activeOrder: PaymentOrder? = null

    init {
        val serviceName = savedStateHandle.get<String>("serviceName") ?: ""
        val servicePrice = savedStateHandle.get<Int>("servicePrice")?.toLong() ?: 0L
        _uiState.update {
            it.copy(
                selectedService = serviceName,
                amount = servicePrice,
                userEmail = auth.currentUser?.email.orEmpty()
            )
        }
        if (purohitId.isNotBlank()) prefetchData(purohitId)
        observePaymentResults()
    }

    private fun prefetchData(purohitId: String) {
        viewModelScope.launch {
            try {
                val userId = auth.currentUser?.uid ?: return@launch

                // Fetch purohit being booked
                val purohitSnapshot = firestore.collection(PurohitDoc.COLLECTION).document(purohitId).get().await()

                // Determine if logged-in user is in purohits or users collection
                val loggedInPurohitSnapshot = firestore.collection(PurohitDoc.COLLECTION).document(userId).get().await()

                val (userName, userPhone) = if (loggedInPurohitSnapshot.exists()) {
                    // Logged-in user is a purohit — use purohit doc (superset)
                    val loggedInPurohit = PurohitDoc.fromDocument(loggedInPurohitSnapshot)
                    Pair(loggedInPurohit.name, loggedInPurohit.phone)
                } else {
                    // Fall back to users collection
                    val user = UserDoc.fromDocument(
                        firestore.collection(UserDoc.COLLECTION).document(userId).get().await()
                    )
                    Pair(user.name, user.phone)
                }

                val purohit = PurohitDoc.fromDocument(purohitSnapshot)
                _uiState.update {
                    it.copy(
                        cachedUserName     = userName,
                        cachedUserPhone    = userPhone,
                        cachedPurohitName  = purohit.name,
                        cachedPurohitPhone = purohit.phone,
                        isPrefetchComplete = true
                    )
                }
            } catch (_: Exception) {
                _uiState.update { it.copy(isPrefetchComplete = true) }
            }
        }
    }

    fun onAddressChange(address: String) = _uiState.update { it.copy(address = address) }

    fun onCoordinatesSelected(latLng: LatLng) = _uiState.update { it.copy(coordinates = latLng) }

    fun onDateChange(dateMillis: Long) {
        if (dateMillis < System.currentTimeMillis()) {
            _uiState.update { it.copy(error = "Back-dated bookings are not allowed") }
            return
        }
        _uiState.update { it.copy(scheduledDateMillis = dateMillis, error = null) }
    }

    fun clearError() = _uiState.update { it.copy(error = null) }

    // ── Payment ──────────────────────────────────────────────────────────────

    /** "Pay" button: validates the form, then asks the server for a booking and a Razorpay order. */
    fun onPayClicked() {
        val state = _uiState.value
        if (state.isLoading || state.isConfirmingPayment) return

        val scheduledDate = state.scheduledDateMillis
        val coordinates = state.coordinates
        when {
            state.address.isBlank() || scheduledDate == null ->
                _uiState.update { it.copy(error = "Please fill in all details") }
            coordinates == null ->
                _uiState.update { it.copy(error = "Please pin your exact location on the map") }
            purohitId.isBlank() || serviceId.isBlank() ->
                _uiState.update { it.copy(error = "Something went wrong. Please go back and select the service again.") }
            scheduledDate <= System.currentTimeMillis() ->
                _uiState.update { it.copy(error = "Please choose a future date and time") }
            else -> createBookingAndOrder(scheduledDate, coordinates, state.address)
        }
    }

    private fun createBookingAndOrder(scheduledDate: Long, coordinates: LatLng, address: String) {
        _uiState.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch {
            try {
                val order = PaymentApi.createBookingAndOrder(
                    purohitId = purohitId,
                    serviceId = serviceId,
                    scheduledDateMillis = scheduledDate,
                    address = address.trim(),
                    latitude = coordinates.latitude,
                    longitude = coordinates.longitude
                )
                activeOrder = order
                // isLoading stays true until the screen reports that Checkout is open.
                _uiState.update { it.copy(checkoutRequest = order) }
            } catch (e: PaymentException) {
                _uiState.update { it.copy(isLoading = false, error = e.message) }
            }
        }
    }

    /** The screen opened Razorpay Checkout. */
    fun onCheckoutLaunched() =
        _uiState.update { it.copy(isLoading = false, checkoutRequest = null) }

    /** The screen could not open Razorpay Checkout. The booking exists and stays payable. */
    fun onCheckoutLaunchFailed() {
        val bookingId = activeOrder?.bookingId
        activeOrder = null
        _uiState.update {
            it.copy(
                isLoading = false,
                checkoutRequest = null,
                // The booking exists (PENDING_PAYMENT): take the user to it.
                bookingComplete = bookingId != null,
                completedBookingId = bookingId,
                error = "Could not open the payment screen. Your booking is saved; you can pay from Bookings."
            )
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
                    is PaymentResult.Failure -> onPaymentFailed(result, order)
                }
            }
        }
    }

    /**
     * The SDK says the payment succeeded, but the booking only counts as paid once the server has
     * verified it (Razorpay webhook). Wait for that, then open the booking either way.
     */
    private suspend fun confirmPayment(order: PaymentOrder) {
        _uiState.update { it.copy(isLoading = false, isConfirmingPayment = true) }
        val confirmed = awaitPaid(order.bookingId)
        activeOrder = null
        _uiState.update {
            it.copy(
                isConfirmingPayment = false,
                bookingComplete = true,
                completedBookingId = order.bookingId,
                error = if (confirmed) null
                else "Payment received. Confirmation is taking a little longer; your booking will update shortly."
            )
        }
    }

    /**
     * The booking was created (PENDING_PAYMENT) but the payment was cancelled or failed. Leave
     * Checkout for the booking, where it stays payable ("Restart Payment") until it auto-cancels.
     * If the payment is captured later after all, the live Bookings list shows it.
     */
    private fun onPaymentFailed(result: PaymentResult.Failure, order: PaymentOrder) {
        activeOrder = null
        _uiState.update {
            it.copy(
                isLoading = false,
                isConfirmingPayment = false,
                bookingComplete = true,
                completedBookingId = order.bookingId,
                error = if (result.cancelled) {
                    "Payment cancelled. Your booking is saved and awaiting payment."
                } else {
                    "Payment failed. Your booking is saved; you can retry from Bookings."
                }
            )
        }
    }

    /** True once the booking reaches PAYMENT_DONE, false if that takes longer than the timeout. */
    private suspend fun awaitPaid(bookingId: String): Boolean =
        withTimeoutOrNull(CONFIRM_TIMEOUT_MS) {
            awaitPaidStatus(bookingId)
            true
        } ?: false

    /** Suspends until the booking document reaches PAYMENT_DONE (no timeout). */
    private suspend fun awaitPaidStatus(bookingId: String) {
        callbackFlow<String> {
            val registration = firestore.collection(BookingDoc.COLLECTION)
                .document(bookingId)
                .addSnapshotListener { snapshot, _ ->
                    snapshot?.getString(BookingDoc.Fields.STATUS)?.let { trySend(it) }
                }
            awaitClose { registration.remove() }
        }.first { it == BookingStatus.PAYMENT_DONE.name }
    }

    private companion object {
        const val CONFIRM_TIMEOUT_MS = 45_000L
    }
}
