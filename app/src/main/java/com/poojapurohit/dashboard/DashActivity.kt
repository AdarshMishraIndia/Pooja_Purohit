package com.poojapurohit.dashboard

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Payment
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.poojapurohit.booking.compose.BookingsViewModel
import com.poojapurohit.data.model.BookingDoc
import com.poojapurohit.data.model.BookingStatus
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.poojapurohit.booking.compose.presentation.screens.BookingsScreen
import com.poojapurohit.dashboard.compose.presentation.screens.DashboardScreen
import com.poojapurohit.payment.PaymentResult
import com.poojapurohit.payment.PaymentResultBus
import com.poojapurohit.ui.theme.PoojaPurohitTheme
import com.razorpay.Checkout
import com.razorpay.PaymentResultListener
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.WindowInsets

@AndroidEntryPoint
class DashActivity : ComponentActivity(), PaymentResultListener {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }

        setContent {
            PoojaPurohitTheme {
                SetSystemBarsColor()
                MainNavigationScreen(onExitApp = { finish() })
            }
        }
    }

    // The Bookings tab is hosted here, and "Restart Payment" opens Razorpay Checkout from this
    // Activity, so the outcome is reported here. Forward only; see PaymentResultBus.
    override fun onPaymentSuccess(razorpayPaymentId: String?) {
        PaymentResultBus.post(PaymentResult.Success(razorpayPaymentId.orEmpty()))
    }

    override fun onPaymentError(code: Int, response: String?) {
        PaymentResultBus.post(
            PaymentResult.Failure(
                code = code,
                message = response.orEmpty(),
                cancelled = code == Checkout.PAYMENT_CANCELED
            )
        )
    }

    @Composable
    private fun SetSystemBarsColor() {
        val isDark = isSystemInDarkTheme()
        DisposableEffect(isDark) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            // Transparent — lets the composable gradient paint behind the status bar
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.Transparent.toArgb()
            controller.isAppearanceLightStatusBars = false
            onDispose { }
        }
    }
}

@Composable
fun MainNavigationScreen(onExitApp: () -> Unit) {
    val context = LocalContext.current
    var backPressedTime by remember { mutableLongStateOf(0L) }
    val scope = rememberCoroutineScope()

    val items = listOf(
        NavigationItem("Home", Icons.Filled.Home, Icons.Outlined.Home),
        NavigationItem("Bookings", Icons.Filled.CalendarMonth, Icons.Outlined.CalendarMonth)
    )

    val pagerState = rememberPagerState(initialPage = 0) { items.size }

    // Same instance the Bookings tab uses (both are scoped to this Activity), so no extra listeners.
    val bookingsViewModel: BookingsViewModel = hiltViewModel()
    val bookingsState by bookingsViewModel.uiState.collectAsState()
    // Newest first. A customer's booking that is created but not yet paid.
    val pendingPayment = bookingsState.activeBookings.filter {
        it.status == BookingStatus.PENDING_PAYMENT && !bookingsViewModel.currentUserIsPurohitFor(it)
    }
    val showPendingBanner = pendingPayment.isNotEmpty() && pagerState.currentPage != BOOKINGS_PAGE

    BackHandler {
        if (System.currentTimeMillis() - backPressedTime < 2000) {
            onExitApp()
        } else {
            backPressedTime = System.currentTimeMillis()
            Toast.makeText(context, "Press back again to exit app", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            Column {
                if (showPendingBanner) {
                    PendingPaymentBanner(
                        bookings = pendingPayment,
                        onClick = {
                            // Same path as a notification tap: focus the booking in the Bookings tab.
                            bookingsViewModel.handleDeepLink(pendingPayment.first().bookingId)
                            scope.launch { pagerState.animateScrollToPage(BOOKINGS_PAGE) }
                        }
                    )
                }
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 8.dp
                ) {
                    items.forEachIndexed { index, item ->
                        val selected = pagerState.currentPage == index
                        val activeColor = if (isSystemInDarkTheme()) Color(0xFFFFAB91) else Color(0xFF811C01)

                        NavigationBarItem(
                            selected = selected,
                            onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                            icon = {
                                Icon(
                                    imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                    contentDescription = item.label
                                )
                            },
                            label = {
                                Text(
                                    text = item.label,
                                    fontFamily = FontFamily.Serif,
                                    fontSize = 11.sp
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = activeColor,
                                selectedTextColor = activeColor,
                                indicatorColor = activeColor.copy(alpha = 0.12f)
                            )
                        )
                    }
                }
            }
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = false,
                beyondViewportPageCount = 1
            ) { page ->
                when (page) {
                    0 -> DashboardScreen()
                    1 -> BookingsScreen()
                }
            }
        }
    }
}

data class NavigationItem(
    val label: String,
    val selectedIcon: androidx.compose.ui.graphics.vector.ImageVector,
    val unselectedIcon: androidx.compose.ui.graphics.vector.ImageVector
)

private const val BOOKINGS_PAGE = 1

/**
 * Shown above the bottom navigation (so it never covers page content) while a booking waits for
 * payment and the user is not on the Bookings tab. Tapping it opens that booking.
 */
@Composable
private fun PendingPaymentBanner(bookings: List<BookingDoc>, onClick: () -> Unit) {
    val first = bookings.first()
    val container = if (isSystemInDarkTheme()) Color(0xFF5E1100) else Color(0xFF811C01)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = container),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.Payment,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Payment pending",
                    color = Color.White,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Text(
                    text = if (bookings.size == 1) {
                        "Pay \u20B9${first.amount} to confirm your ${first.serviceName} booking"
                    } else {
                        "${bookings.size} bookings are waiting for payment"
                    },
                    color = Color.White.copy(alpha = 0.85f),
                    fontFamily = FontFamily.Serif,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = "Open booking",
                tint = Color.White
            )
        }
    }
}
