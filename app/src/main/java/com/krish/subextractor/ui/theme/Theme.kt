// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright (C) 2026 AnantoArafin

package com.krish.subextractor.ui.theme

import android.app.Activity
import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.core.view.WindowCompat
import com.krish.subextractor.R
import com.krish.subextractor.model.ThemeMode

/* Material 3 colors, default M3 shapes and the Nunito font everywhere. */

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFFB68F),
    onPrimary = Color(0xFF542100),
    primaryContainer = Color(0xFF773200),
    onPrimaryContainer = Color(0xFFFFDBCA),
    inversePrimary = Color(0xFF9B4500),
    secondary = Color(0xFFE6BEAB),
    onSecondary = Color(0xFF432B1D),
    secondaryContainer = Color(0xFF5C4132),
    onSecondaryContainer = Color(0xFFFFDBCA),
    tertiary = Color(0xFFCFC890),
    onTertiary = Color(0xFF353107),
    tertiaryContainer = Color(0xFF4C481C),
    onTertiaryContainer = Color(0xFFECE4AA),
    background = Color(0xFF141311),
    onBackground = Color(0xFFE7E2DF),
    surface = Color(0xFF141311),
    onSurface = Color(0xFFE7E2DF),
    surfaceVariant = Color(0xFF4A4642),
    onSurfaceVariant = Color(0xFFCCC5C0),
    surfaceTint = Color(0xFFFFB68F),
    inverseSurface = Color(0xFFE7E2DF),
    inverseOnSurface = Color(0xFF31302E),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF969089),
    outlineVariant = Color(0xFF4A4642),
    surfaceBright = Color(0xFF3A3937),
    surfaceDim = Color(0xFF141311),
    surfaceContainerLowest = Color(0xFF0F0E0C),
    surfaceContainerLow = Color(0xFF1C1B19),
    surfaceContainer = Color(0xFF20201D),
    surfaceContainerHigh = Color(0xFF2B2A28),
    surfaceContainerHighest = Color(0xFF363532),
)

/** Status colors used by the tool badges. */
object Status {
    val Fast = Color(0xFF4CAF50)
    val Heavy = Color(0xFFFF7043)
    val Online = Color(0xFF29B6F6)
}

/** The highlight colors the AMOLED theme can take. */
enum class AccentColor(val label: String) { Amber("Amber"), Cyan("Cyan"), Green("Green"), Blue("Blue") }

object Accent {
    var chosen by mutableStateOf(AccentColor.Amber)
        private set

    fun load(context: Context) {
        val prefs = context.getSharedPreferences("settings", 0)
        // Version 2.9 only had a cyan switch.
        val fallback = if (prefs.getBoolean("cyanAccent", false)) AccentColor.Cyan else AccentColor.Amber
        chosen = AccentColor.entries.firstOrNull { it.name == prefs.getString("accent", null) } ?: fallback
    }

    fun set(context: Context, value: AccentColor) {
        chosen = value
        context.getSharedPreferences("settings", 0).edit().putString("accent", value.name).apply()
    }
}

private fun amoled(accent: Color, container: Color, onContainer: Color, onAccent: Color = Color.Black) = darkColorScheme(
    primary = accent,
    onPrimary = onAccent,
    primaryContainer = container,
    onPrimaryContainer = onContainer,
    secondary = accent,
    onSecondary = onAccent,
    secondaryContainer = container,
    onSecondaryContainer = onContainer,
    tertiary = Status.Online,
    onTertiary = Color.Black,
    tertiaryContainer = Color(0xFF07293A),
    onTertiaryContainer = Color(0xFFCDEBFB),
    background = Color.Black,
    onBackground = Color.White,
    surface = Color.Black,
    onSurface = Color.White,
    surfaceVariant = Color(0xFF1A1A1A),
    onSurfaceVariant = Color(0xFF9E9E9E),
    surfaceTint = accent,
    surfaceBright = Color(0xFF2A2A2A),
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0B0B0B),
    surfaceContainer = Color(0xFF121212),
    surfaceContainerHigh = Color(0xFF171717),
    surfaceContainerHighest = Color(0xFF202020),
    outline = Color(0xFF5C5C5C),
    outlineVariant = Color(0xFF242424),
)

private val AmberAmoled = amoled(Color(0xFFFFC107), Color(0xFF3A2C00), Color(0xFFFFE08A))
private val CyanAmoled = amoled(Color(0xFF00E5FF), Color(0xFF00363D), Color(0xFFB2F5FF))
private val GreenAmoled = amoled(Color(0xFF4CAF6D), Color(0xFF0F3320), Color(0xFFBDEFCB))
private val BlueAmoled = amoled(Color(0xFF9FB4FF), Color(0xFF1F2F66), Color(0xFFDCE3FF), Color(0xFF0B1A4D))

private val LightColors = lightColorScheme(
    primary = Color(0xFF9B4500),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDBCA),
    onPrimaryContainer = Color(0xFF331100),
    inversePrimary = Color(0xFFFFB68F),
    secondary = Color(0xFF765848),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFDBCA),
    onSecondaryContainer = Color(0xFF2B160A),
    tertiary = Color(0xFF646032),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFECE4AA),
    onTertiaryContainer = Color(0xFF1F1C00),
    background = Color(0xFFFFF8F6),
    onBackground = Color(0xFF221A15),
    surface = Color(0xFFFFF8F6),
    onSurface = Color(0xFF221A15),
    surfaceVariant = Color(0xFFF4DED4),
    onSurfaceVariant = Color(0xFF52443D),
    surfaceTint = Color(0xFF9B4500),
    inverseSurface = Color(0xFF382E2A),
    inverseOnSurface = Color(0xFFFFEDE6),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF85736B),
    outlineVariant = Color(0xFFD7C2B9),
    surfaceBright = Color(0xFFFFF8F6),
    surfaceDim = Color(0xFFE8D7CF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFF1EB),
    surfaceContainer = Color(0xFFFCEAE3),
    surfaceContainerHigh = Color(0xFFF6E5DD),
    surfaceContainerHighest = Color(0xFFF0DFD8),
)

val Nunito = FontFamily(Font(R.font.nunito_bold, FontWeight.Bold))

private val Base = Typography()

private val AppTypography = Typography(
    displayLarge = Base.displayLarge.copy(fontFamily = Nunito),
    displayMedium = Base.displayMedium.copy(fontFamily = Nunito),
    displaySmall = Base.displaySmall.copy(fontFamily = Nunito),
    headlineLarge = Base.headlineLarge.copy(fontFamily = Nunito),
    headlineMedium = Base.headlineMedium.copy(fontFamily = Nunito),
    headlineSmall = Base.headlineSmall.copy(fontFamily = Nunito),
    titleLarge = Base.titleLarge.copy(fontFamily = Nunito),
    titleMedium = Base.titleMedium.copy(fontFamily = Nunito),
    titleSmall = Base.titleSmall.copy(fontFamily = Nunito),
    bodyLarge = Base.bodyLarge.copy(fontFamily = Nunito),
    bodyMedium = Base.bodyMedium.copy(fontFamily = Nunito),
    bodySmall = Base.bodySmall.copy(fontFamily = Nunito),
    labelLarge = Base.labelLarge.copy(fontFamily = Nunito),
    labelMedium = Base.labelMedium.copy(fontFamily = Nunito),
    labelSmall = Base.labelSmall.copy(fontFamily = Nunito),
)

@Composable
fun MuxenTheme(themeMode: ThemeMode, content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val colors = when (themeMode) {
        ThemeMode.System -> if (systemDark) DarkColors else LightColors
        ThemeMode.Light -> LightColors
        ThemeMode.Dark -> DarkColors
        ThemeMode.Black -> when (Accent.chosen) {
            AccentColor.Amber -> AmberAmoled
            AccentColor.Cyan -> CyanAmoled
            AccentColor.Green -> GreenAmoled
            AccentColor.Blue -> BlueAmoled
        }
    }
    val dark = colors !== LightColors
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            (view.context as? Activity)?.window?.let { window ->
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
        }
    }
    MaterialTheme(colorScheme = colors, typography = AppTypography, content = content)
}
