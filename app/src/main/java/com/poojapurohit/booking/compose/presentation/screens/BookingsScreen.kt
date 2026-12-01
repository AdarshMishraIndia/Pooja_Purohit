package com.poojapurohit.booking.compose.presentation.screens

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EventBusy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.google.firebase.Timestamp
import com.poojapurohit.booking.compose.BookingsEffect
import com.poojapurohit.booking.compose.BookingsUiState
import com.poojapurohit.booking.compose.BookingsViewModel
import com.poojapurohit.booking.compose.components.BookingCard
import com.poojapurohit.data.model.BookingDoc
import com.poojapurohit.data.model.BookingStatus
import com.poojapurohit.payment.RazorpayLauncher
import com.poojapurohit.payment.findActivity
import com.poojapurohit.ui.theme.BrandOrange
import com.poojapurohit.ui.theme.BrandRed
import com.poojapurohit.ui.theme.DarkBrandOrange
import com.poojapurohit.ui.theme.DarkBrandRed
import com.poojapurohit.ui.theme.DeleteRed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import com.poojapurohit.ui.theme.DarkWelcomeBannerStart
import com.poojapurohit.ui.theme.DarkWelcomeBannerEnd
import com.poojapurohit.ui.theme.WelcomeBannerStart
import com.poojapurohit.ui.theme.WelcomeBannerEnd
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBarsPadding

// ── List item model ───────────────────────────────────────────────────────────

private sealed interface BookingListItem {
    data class Header(val label: String) : BookingListItem
    data class Card(val booking: BookingDoc) : BookingListItem
}

private fun groupByMonth(bookings: List<BookingDoc>): List<BookingListItem> {
    val fmt    = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
    val result = mutableListOf<BookingListItem>()
    var lastLabel: String? = null
    for (booking in bookings) {
        val label = booking.createdAt?.toDate()?.let { fmt.format(it) } ?: fmt.format(Date())
        if (label != lastLabel) {
            result += BookingListItem.Header(label)
            lastLabel = label
        }
        result += BookingListItem.Card(booking)
    }
    return result
}

// ── Root screen ───────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookingsScreen(
    viewModel         : BookingsViewModel = hiltViewModel(),
    highlightBookingId: String?           = null,
    initialTabIndex   : Int               = 0
) {
    val uiState      by viewModel.uiState.collectAsState()
    val isDark        = isSystemInDarkTheme()
    val scope         = rememberCoroutineScope()
    val snackbarHost  = remember { SnackbarHostState() }
    val tabs          = listOf("Active", "Cancelled", "Completed")
    val pagerState    = rememberPagerState(initialPage = initialTabIndex, pageCount = { 3 })

    // Store the ID, not the object — detail screen always gets the freshest Booking from uiState.
    var selectedBookingId by rememberSaveable { mutableStateOf<String?>(null) }

    val selectedBooking: BookingDoc? = remember(
        selectedBookingId,
        uiState.activeBookings,
        uiState.cancelledBookings,
        uiState.completedBookings
    ) {
        selectedBookingId?.let { id ->
            (uiState.activeBookings + uiState.cancelledBookings + uiState.completedBookings)
                .firstOrNull { it.bookingId == id }
        }
    }

    // ── Deep link ─────────────────────────────────────────────────────────────
    LaunchedEffect(
        highlightBookingId,
        uiState.activeBookings,
        uiState.cancelledBookings,
        uiState.completedBookings
    ) {
        if (!highlightBookingId.isNullOrBlank()) viewModel.handleDeepLink(highlightBookingId)
    }

    LaunchedEffect(uiState.requestedTabIndex, uiState.highlightedBookingId) {
        if (uiState.highlightedBookingId != null) {
            pagerState.animateScrollToPage(uiState.requestedTabIndex)
        }
    }

    LaunchedEffect(uiState.highlightedBookingId, uiState.activeBookings,
        uiState.cancelledBookings, uiState.completedBookings) {
        val id = uiState.highlightedBookingId ?: return@LaunchedEffect
        val all = uiState.activeBookings + uiState.cancelledBookings + uiState.completedBookings
        if (all.any { it.bookingId == id }) {
            selectedBookingId = id
        }
    }

    // ── One-shot effects ──────────────────────────────────────────────────────
    LaunchedEffect(Unit) {
        viewModel.effect.collect { effect ->
            when (effect) {
                is BookingsEffect.ShowToast    -> snackbarHost.showSnackbar(effect.message)
                is BookingsEffect.ShowSnackbar -> snackbarHost.showSnackbar(effect.message)
            }
        }
    }

    // ── Dialog state ──────────────────────────────────────────────────────────
    var pendingCancel         by remember { mutableStateOf<BookingDoc?>(null) }
    var pendingReject         by remember { mutableStateOf<BookingDoc?>(null) }
    // ── Back: dismiss detail before popping activity ──────────────────────────
    BackHandler(enabled = selectedBookingId != null) { selectedBookingId = null }

    // ── Action callbacks — single definition, shared by list + detail ──────────
    val onCompletePayment: (BookingDoc) -> Unit = { viewModel.onPayNow(it) }
    val onAccept:          (BookingDoc) -> Unit = { viewModel.acceptBooking(it) }
    val onReject:          (BookingDoc) -> Unit = { pendingReject = it }
    val onComplete:        (BookingDoc) -> Unit = { viewModel.initiateCompletion(it) }
    val onCancel:          (BookingDoc) -> Unit = { pendingCancel = it }
    val onEditBooking: (BookingDoc, String, Timestamp, com.poojapurohit.data.model.Coordinates?) -> Unit =
        { booking, addr, date, coords -> viewModel.updateBookingAddressAndTime(booking, addr, date, coords) }

    // ── Dialogs ───────────────────────────────────────────────────────────────
    BookingDialogs(
        isDark                = isDark,
        pendingCancel         = pendingCancel,
        pendingReject         = pendingReject,
        otpPendingBooking     = uiState.otpPendingBooking,
        otpLoading            = uiState.otpLoading,
        onConfirmCancel       = { b -> viewModel.cancelBooking(b);   pendingCancel = null },
        onDismissCancel       = { pendingCancel = null },
        onConfirmRejectWithRemarks = { b, r -> viewModel.rejectBookingWithRemarks(b, r); pendingReject = null },
        onDismissReject       = { pendingReject = null },
        onVerifyOtp           = { b, otp -> viewModel.verifyOtpAndComplete(b, otp) },
        onDismissOtp          = { viewModel.dismissOtpDialog() }
    )

    // ── Razorpay Checkout ─────────────────────────────────────────────────────
    val context = LocalContext.current

    // The server has created the order: open Checkout.
    LaunchedEffect(uiState.checkoutRequest) {
        val request = uiState.checkoutRequest ?: return@LaunchedEffect
        val activity = context.findActivity()
        if (activity == null) {
            Log.w("BookingsPay", "No hosting Activity found for Razorpay Checkout")
            viewModel.onCheckoutLaunchFailed()
            return@LaunchedEffect
        }
        try {
            RazorpayLauncher.open(
                activity    = activity,
                order       = request.order,
                description = request.description,
                email       = request.email,
                contact     = request.contact
            )
            viewModel.onCheckoutLaunched()
        } catch (e: Exception) {
            Log.e("BookingsPay", "Could not open Razorpay Checkout", e)
            viewModel.onCheckoutLaunchFailed()
        }
    }

    // Blocks input (and Back) while the order is fetched and while the payment is confirmed.
    val paymentProgress = when {
        uiState.isConfirmingPayment -> "Confirming your payment…"
        uiState.isPreparingPayment  -> "Preparing payment…"
        else                        -> null
    }
    if (paymentProgress != null) PaymentProgressDialog(paymentProgress)

    // ── Animated list ↔ detail ────────────────────────────────────────────────
    AnimatedContent(
        targetState    = selectedBooking,
        transitionSpec = {
            if (targetState != null) {
                (slideInHorizontally { it } + fadeIn(tween(280))) togetherWith
                        (slideOutHorizontally { -it / 3 } + fadeOut(tween(180)))
            } else {
                (slideInHorizontally { -it / 3 } + fadeIn(tween(280))) togetherWith
                        (slideOutHorizontally { it } + fadeOut(tween(180)))
            }
        },
        label = "list_detail_transition"
    ) { activeBooking ->
        if (activeBooking != null) {
            BookingDetailScreen(
                booking           = activeBooking,
                isPurohitView     = viewModel.currentUserIsPurohitFor(activeBooking),
                onBack            = { selectedBookingId = null },
                onCompletePayment = onCompletePayment,
                onAccept          = onAccept,
                onReject          = onReject,
                onComplete        = onComplete,
                onCancel          = onCancel,
                onEditBooking     = { addr, date, coords -> onEditBooking(activeBooking, addr, date, coords) }
            )
        } else {
            BookingListContent(
                uiState             = uiState,
                isDark              = isDark,
                pagerState          = pagerState,
                tabs                = tabs,
                scope               = scope,
                snackbarHost        = snackbarHost,
                onCardClick         = { selectedBookingId = it.bookingId },
                isPurohitViewFor    = { viewModel.currentUserIsPurohitFor(it) },
                highlightedId       = uiState.highlightedBookingId,
                onHighlightConsumed = { viewModel.clearHighlight() },
                onCompletePayment   = onCompletePayment,
                onAccept            = onAccept,
                onReject            = onReject,
                onComplete          = onComplete,
                onCancel            = onCancel
            )
        }
    }
}

// ── Dialogs ───────────────────────────────────────────────────────────────────

@Composable
private fun PaymentProgressDialog(message: String) {
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
    ) {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp))
                .padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator()
            Text(message, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
            Text(
                "Please keep the app open",
                fontFamily = FontFamily.Serif,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
        }
    }
}

@Composable
private fun BookingDialogs(
    isDark                    : Boolean,
    pendingCancel             : BookingDoc?,
    pendingReject             : BookingDoc?,
    otpPendingBooking         : BookingDoc?,
    otpLoading                : Boolean,
    onConfirmCancel           : (BookingDoc) -> Unit,
    onDismissCancel           : () -> Unit,
    onConfirmRejectWithRemarks: (BookingDoc, String) -> Unit,
    onDismissReject           : () -> Unit,
    onVerifyOtp               : (BookingDoc, String) -> Unit,
    onDismissOtp              : () -> Unit
) {
    pendingCancel?.let { booking ->
        AlertDialog(
            onDismissRequest = onDismissCancel,
            title   = { Text("Cancel Booking?", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold) },
            text    = {
                Text(
                    "Are you sure you want to cancel your booking for ${booking.serviceName}? This cannot be undone.",
                    fontFamily = FontFamily.Serif
                )
            },
            confirmButton = {
                Button(
                    onClick = { onConfirmCancel(booking) },
                    colors  = ButtonDefaults.buttonColors(containerColor = DeleteRed)
                ) { Text("Yes, Cancel", color = Color.White, fontFamily = FontFamily.Serif) }
            },
            dismissButton = {
                TextButton(onClick = onDismissCancel) {
                    Text("Keep", fontFamily = FontFamily.Serif)
                }
            }
        )
    }

    pendingReject?.let { booking ->
        var remarks by rememberSaveable { mutableStateOf("") }
        val isAccepted = booking.status == BookingStatus.ACCEPTED
        AlertDialog(
            onDismissRequest = onDismissReject,
            title = {
                Text(
                    if (isAccepted) "Reject Accepted Booking?" else "Reject Booking?",
                    fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column {
                    Text(
                        if (isAccepted)
                            "You have already accepted this booking. Please provide a reason — the customer will see it."
                        else
                            "Please provide a reason for rejecting this booking — the customer will be notified.",
                        fontFamily = FontFamily.Serif, fontSize = 13.sp
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value         = remarks,
                        onValueChange = { remarks = it },
                        label         = { Text("Reason for rejection", fontFamily = FontFamily.Serif, fontSize = 13.sp) },
                        placeholder   = { Text("e.g. Unavailable on this date", fontFamily = FontFamily.Serif, fontSize = 12.sp) },
                        isError        = remarks.isNotEmpty() && remarks.isBlank(),
                        supportingText = if (remarks.isNotEmpty() && remarks.isBlank()) {
                            { Text("Reason cannot be blank.", fontFamily = FontFamily.Serif, fontSize = 11.sp) }
                        } else null,
                        minLines = 3,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                        colors   = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = if (isDark) DarkBrandOrange else BrandOrange,
                            focusedLabelColor  = if (isDark) DarkBrandOrange else BrandOrange,
                            errorBorderColor   = DeleteRed,
                            errorLabelColor    = DeleteRed
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick  = { if (remarks.isNotBlank()) onConfirmRejectWithRemarks(booking, remarks) },
                    enabled  = remarks.isNotBlank(),
                    colors   = ButtonDefaults.buttonColors(containerColor = DeleteRed)
                ) { Text("Confirm Reject", color = Color.White, fontFamily = FontFamily.Serif) }
            },
            dismissButton = {
                TextButton(onClick = onDismissReject) {
                    Text("Go Back", fontFamily = FontFamily.Serif)
                }
            }
        )
    }

    // ── OTP verification dialog (purohit side) ────────────────────────────────
    otpPendingBooking?.let { booking ->
        var otpInput by rememberSaveable(booking.bookingId) { mutableStateOf("") }
        val accentColor = if (isDark) DarkBrandOrange else BrandOrange
        AlertDialog(
            onDismissRequest = { if (!otpLoading) onDismissOtp() },
            title = {
                Text(
                    "Enter Completion Code",
                    fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "A 6-digit code has been sent to the customer. Ask them for the code and enter it below to complete this order.",
                        fontFamily = FontFamily.Serif, fontSize = 13.sp,
                        color      = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                    )
                    OutlinedTextField(
                        value         = otpInput,
                        onValueChange = { if (it.length <= 6 && it.all { c -> c.isDigit() }) otpInput = it },
                        label         = { Text("6-digit code", fontFamily = FontFamily.Serif, fontSize = 13.sp) },
                        placeholder   = { Text("• • • • • •", fontFamily = FontFamily.Serif, fontSize = 18.sp,
                            textAlign = TextAlign.Center) },
                        singleLine    = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier      = Modifier.fillMaxWidth(),
                        enabled       = !otpLoading,
                        colors        = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = accentColor,
                            focusedLabelColor  = accentColor
                        )
                    )
                    if (otpLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp).align(Alignment.CenterHorizontally),
                            color    = accentColor,
                            strokeWidth = 2.dp
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick  = { onVerifyOtp(booking, otpInput) },
                    enabled  = otpInput.length == 6 && !otpLoading,
                    colors   = ButtonDefaults.buttonColors(containerColor = accentColor)
                ) {
                    Text("Verify & Complete", color = Color.White,
                        fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick  = { if (!otpLoading) onDismissOtp() },
                    enabled  = !otpLoading
                ) {
                    Text("Cancel", fontFamily = FontFamily.Serif)
                }
            }
        )
    }
}

// ── List content ──────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookingListContent(
    uiState            : BookingsUiState,
    isDark             : Boolean,
    pagerState         : PagerState,
    tabs               : List<String>,
    scope              : CoroutineScope,
    snackbarHost       : SnackbarHostState,
    onCardClick        : (BookingDoc) -> Unit,
    isPurohitViewFor   : (BookingDoc) -> Boolean,
    highlightedId      : String?,
    onHighlightConsumed: () -> Unit,
    onCompletePayment  : (BookingDoc) -> Unit,
    onAccept           : (BookingDoc) -> Unit,
    onReject           : (BookingDoc) -> Unit,
    onComplete         : (BookingDoc) -> Unit,
    onCancel           : (BookingDoc) -> Unit
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0), // two-tier header owns status bar insets
        snackbarHost = { SnackbarHost(hostState = snackbarHost) }
    ) { scaffoldPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(scaffoldPadding)
        ) {
            // Tier 1: App title bar — gradient, edge-to-edge, matches DashboardTopBar style
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.linearGradient(
                            colors = if (isDark) listOf(DarkBrandOrange, DarkBrandRed)
                            else listOf(BrandOrange, BrandRed),
                            start  = Offset.Zero,
                            end    = Offset.Infinite
                        )
                    )
                    .statusBarsPadding()                          // push text below status bar
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text       = "POOJA PUROHIT (ପୂଜା ପୁରୋହିତ)",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize   = 20.sp,
                    color      = Color.White
                )
            }

            // Tier 2: Screen name banner — matches EditProfileTopBar secondary banner
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = if (isDark) listOf(DarkWelcomeBannerStart, DarkWelcomeBannerEnd)
                            else listOf(WelcomeBannerStart, WelcomeBannerEnd)
                        )
                    )
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text       = "My Bookings",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize   = 18.sp,
                    color      = if (isDark) DarkBrandOrange else BrandOrange,
                    textAlign  = TextAlign.Center
                )
            }
            SecondaryTabRow(
                selectedTabIndex = pagerState.currentPage,
                containerColor   = MaterialTheme.colorScheme.surface,
                contentColor     = if (isDark) DarkBrandOrange else BrandOrange,
                indicator        = {
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(pagerState.currentPage),
                        color    = if (isDark) DarkBrandOrange else BrandOrange
                    )
                },
                divider = {}
            ) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = pagerState.currentPage == index,
                        onClick  = { scope.launch { pagerState.animateScrollToPage(index) } },
                        text     = {
                            Text(
                                text       = title,
                                fontFamily = FontFamily.Serif,
                                fontWeight = if (pagerState.currentPage == index) FontWeight.Bold
                                else FontWeight.Normal,
                                fontSize   = 14.sp
                            )
                        }
                    )
                }
            }

            if (uiState.isLoading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = if (isDark) DarkBrandOrange else BrandOrange)
                }
            } else {
                HorizontalPager(
                    state             = pagerState,
                    modifier          = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.Top
                ) { pageIndex ->
                    val bookings = when (pageIndex) {
                        0    -> uiState.activeBookings
                        1    -> uiState.cancelledBookings
                        2    -> uiState.completedBookings
                        else -> emptyList()
                    }
                    if (bookings.isEmpty()) {
                        EmptyBookingsPlaceholder()
                    } else {
                        BookingList(
                            bookings             = bookings,
                            highlightedBookingId = highlightedId,
                            isPurohitViewFor     = isPurohitViewFor,
                            onCardClick          = onCardClick,
                            onCompletePayment    = onCompletePayment,
                            onAccept             = onAccept,
                            onReject             = onReject,
                            onComplete           = onComplete,
                            onCancel             = onCancel,
                            onHighlightConsumed  = onHighlightConsumed
                        )
                    }
                }
            }
        }
    }
}

// ── Booking lazy list ─────────────────────────────────────────────────────────

@Composable
private fun BookingList(
    bookings            : List<BookingDoc>,
    highlightedBookingId: String?,
    isPurohitViewFor    : (BookingDoc) -> Boolean,
    onCardClick         : (BookingDoc) -> Unit,
    onCompletePayment   : (BookingDoc) -> Unit,
    onAccept            : (BookingDoc) -> Unit,
    onReject            : (BookingDoc) -> Unit,
    onComplete          : (BookingDoc) -> Unit,
    onCancel            : (BookingDoc) -> Unit,
    onHighlightConsumed : () -> Unit
) {
    val listState = rememberLazyListState()
    val items     = remember(bookings) { groupByMonth(bookings) }

    // A new booking is inserted above the first visible item, which the list keeps in place, so it
    // would sit off-screen. Bring the newest booking into view (unless a highlight is scrolling).
    val newestBookingId = bookings.firstOrNull()?.bookingId
    LaunchedEffect(newestBookingId) {
        if (highlightedBookingId == null) listState.animateScrollToItem(0)
    }

    LaunchedEffect(highlightedBookingId, bookings) {
        if (highlightedBookingId == null) return@LaunchedEffect
        val index = items.indexOfFirst { item ->
            item is BookingListItem.Card && item.booking.bookingId == highlightedBookingId
        }
        if (index >= 0) {
            listState.animateScrollToItem(index)
            delay(4_000L.milliseconds)
            onHighlightConsumed()
        }
    }

    LazyColumn(
        state               = listState,
        modifier            = Modifier.fillMaxSize(),
        contentPadding      = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        items.forEach { item ->
            when (item) {
                is BookingListItem.Header -> {
                    stickyHeader(key = "header_${item.label}") {
                        MonthSeparator(label = item.label)
                    }
                }
                is BookingListItem.Card -> {
                    item(key = item.booking.bookingId) {
                        val booking = item.booking
                        BookingCard(
                            booking           = booking,
                            isHighlighted     = booking.bookingId == highlightedBookingId,
                            isPurohitView     = isPurohitViewFor(booking),
                            onCardClick       = onCardClick,
                            onCompletePayment = onCompletePayment,
                            onAccept          = onAccept,
                            onReject          = onReject,
                            onComplete        = onComplete,
                            onCancel          = onCancel
                        )
                    }
                }
            }
        }
    }
}

// ── Sub-composables ───────────────────────────────────────────────────────────

@Composable
private fun MonthSeparator(label: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text       = label,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.SemiBold,
            fontSize   = 12.sp,
            color      = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.45f)
        )
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(
            color     = Color.White.copy(alpha = 0.15f),
            thickness = 0.8.dp
        )
    }
}

@Composable
private fun EmptyBookingsPlaceholder() {
    Box(
        modifier         = Modifier.fillMaxSize().padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector        = Icons.Default.EventBusy,
                contentDescription = null,
                modifier           = Modifier.size(64.dp).padding(bottom = 16.dp),
                tint               = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.2f)
            )
            Text(
                text       = "No bookings here yet",
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize   = 16.sp,
                color      = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.5f),
                textAlign  = TextAlign.Center
            )
        }
    }
}