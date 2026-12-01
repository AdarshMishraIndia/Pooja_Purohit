package com.poojapurohit.ui.beta

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poojapurohit.ui.theme.BrandRed
import com.poojapurohit.ui.theme.DarkBrandRed
import kotlinx.coroutines.delay

/**
 * Master switch for the beta / non-operational notice. Set to false (and rebuild) to remove the
 * notice from every screen at release time. Nothing else needs to change.
 */
const val BETA_NOTICE_ENABLED = true

/** The notice opens fully expanded, then folds to its one-line headline after this delay. */
private const val AUTO_COLLAPSE_MS = 8_000L

private const val HEADLINE = "BETA TESTING PHASE – NOT OPERATIONAL"

private const val BODY =
    "Pooja Purohit is currently in a beta testing phase and is not operational for its " +
        "intended use. Bookings, payments, notifications and profile data shown in this app " +
        "are for testing purposes only and may be modified, reset or deleted at any time " +
        "without prior notice."

private const val ADVISORY =
    "Please do not rely on this app to arrange, confirm or pay for puja services at this time."

private const val CLOSING =
    "This notice will be removed once the app is officially launched. " +
        "Thank you for your patience and for helping us improve."

/**
 * Lays the notice out ABOVE [content] in a column. The content gets the remaining height, so
 * nothing is overlaid or obscured. The status-bar inset is consumed by the notice, so screens
 * that call statusBarsPadding()/safeDrawing do not pad for it a second time.
 */
@Composable
fun BetaNoticeHost(content: @Composable () -> Unit) {
    if (!BETA_NOTICE_ENABLED) {
        content()
        return
    }
    val statusStrip = if (isSystemInDarkTheme()) DarkBrandRed else BrandRed
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(statusStrip)
                .windowInsetsPadding(WindowInsets.statusBars)
        ) {
            BetaNoticeCard()
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .consumeWindowInsets(WindowInsets.statusBars)
        ) {
            content()
        }
    }
}

@Composable
private fun BetaNoticeCard() {
    val dark = isSystemInDarkTheme()
    val container = if (dark) Color(0xFF4A3300) else Color(0xFFFFE9A8)
    val accent = if (dark) Color(0xFFFFB500) else Color(0xFFB26A00)
    val onContainer = if (dark) Color(0xFFFFEFC2) else Color(0xFF3D2600)

    var expanded by rememberSaveable { mutableStateOf(true) }
    var autoCollapsed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(autoCollapsed) {
        if (!autoCollapsed) {
            delay(AUTO_COLLAPSE_MS)
            autoCollapsed = true
            expanded = false
        }
    }

    // Slide-in entrance on first composition.
    val enterState = remember { MutableTransitionState(false).apply { targetState = true } }

    // Looping pulse on the warning icon and on the border.
    val pulse = rememberInfiniteTransition(label = "betaPulse")
    val iconScale by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 1.2f,
        animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "iconScale"
    )
    val borderAlpha by pulse.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "borderAlpha"
    )

    AnimatedVisibility(
        visibleState = enterState,
        enter = expandVertically(tween(450, easing = FastOutSlowInEasing)) + fadeIn(tween(450))
    ) {
        val shape = RoundedCornerShape(10.dp)
        Box(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(container, shape)
                    .animateContentSize(tween(300, easing = FastOutSlowInEasing))
                    .clickable(
                        onClickLabel = if (expanded) "Collapse beta notice" else "Expand beta notice",
                        role = Role.Button
                    ) { expanded = !expanded }
                    .border(BorderStroke(2.dp, accent.copy(alpha = borderAlpha)), shape)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(20.dp).scale(iconScale)
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        text = HEADLINE,
                        color = onContainer,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 13.sp,
                        letterSpacing = 0.4.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null,
                        tint = onContainer,
                        modifier = Modifier.size(20.dp).alpha(0.8f)
                    )
                }
                if (expanded) {
                    Spacer(Modifier.height(6.dp))
                    Text(text = BODY, color = onContainer, fontSize = 12.sp, lineHeight = 16.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = ADVISORY,
                        color = onContainer,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(text = CLOSING, color = onContainer.copy(alpha = 0.85f), fontSize = 11.sp, lineHeight = 15.sp)
                }
            }
        }
    }
}
