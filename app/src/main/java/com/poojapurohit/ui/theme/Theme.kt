package com.poojapurohit.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.poojapurohit.ui.beta.BetaNoticeHost

private val LightColorScheme = lightColorScheme(
    primary          = BrandOrange,
    onPrimary        = TextWhite,
    secondary        = BrandRed,
    onSecondary      = TextWhite,
    tertiary         = BrandGold,
    background       = LightBackground,
    surface          = LightSurface,
    onBackground     = TextPrimary,
    onSurface        = TextPrimary
)

private val DarkColorScheme = darkColorScheme(
    primary          = DarkBrandOrange,
    onPrimary        = TextWhite,
    secondary        = DarkBrandRed,
    onSecondary      = TextWhite,
    tertiary         = BrandGold,
    background       = DarkBackground,
    surface          = DarkSurface,
    onBackground     = TextWhite,
    onSurface        = TextWhite
)

@Composable
fun PoojaPurohitTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            @Suppress("DEPRECATION")
            window.statusBarColor = colorScheme.secondary.toArgb() // BrandRed in light, DarkBrandRed in dark
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography  = PoojaPurohitTypography
    ) {
        // Beta/non-operational notice above every screen (see ui/beta/BetaNotice.kt).
        BetaNoticeHost(content = content)
    }
}