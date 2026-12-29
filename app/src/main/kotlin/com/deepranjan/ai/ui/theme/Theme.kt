package com.deepranjan.ai.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Near-black surfaces, white type, one red accent. Calm, high contrast, readable at a glance. */
val Accent = Color(0xFFE5484D)
val Good = Color(0xFF3DD68C)
val Warn = Color(0xFFF5B83D)

private val Dark = darkColorScheme(
    primary = Color(0xFFF2F2F2), onPrimary = Color(0xFF0B0B0D),
    primaryContainer = Color(0xFF26262B), onPrimaryContainer = Color(0xFFF2F2F2),
    secondary = Accent, onSecondary = Color.White,
    secondaryContainer = Color(0xFF3A1719), onSecondaryContainer = Color(0xFFFFDAD9),
    tertiary = Good, onTertiary = Color(0xFF06281A),
    background = Color(0xFF0B0B0D), onBackground = Color(0xFFEDEDEF),
    surface = Color(0xFF0B0B0D), onSurface = Color(0xFFEDEDEF),
    surfaceVariant = Color(0xFF17171B), onSurfaceVariant = Color(0xFFA1A1AA),
    surfaceContainerLowest = Color(0xFF09090B), surfaceContainerLow = Color(0xFF121215), surfaceContainer = Color(0xFF16161A),
    surfaceContainerHigh = Color(0xFF1C1C21), surfaceContainerHighest = Color(0xFF24242A),
    outline = Color(0xFF3A3A42), outlineVariant = Color(0xFF26262B),
    error = Color(0xFFFF6369), onError = Color(0xFF2A0A0C), errorContainer = Color(0xFF3A1719), onErrorContainer = Color(0xFFFFDAD9)
)

private val Light = lightColorScheme(
    primary = Color(0xFF111113), onPrimary = Color.White,
    primaryContainer = Color(0xFFE9E9EC), onPrimaryContainer = Color(0xFF111113),
    secondary = Color(0xFFCE2C31), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE5E5), onSecondaryContainer = Color(0xFF641723),
    tertiary = Color(0xFF18794E), onTertiary = Color.White,
    background = Color(0xFFFAFAFB), onBackground = Color(0xFF111113),
    surface = Color(0xFFFAFAFB), onSurface = Color(0xFF111113),
    surfaceVariant = Color(0xFFF0F0F3), onSurfaceVariant = Color(0xFF60646C),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF6F6F8), surfaceContainer = Color(0xFFF0F0F3),
    surfaceContainerHigh = Color(0xFFE8E8EC), surfaceContainerHighest = Color(0xFFE0E1E6),
    outline = Color(0xFFB9BBC6), outlineVariant = Color(0xFFD9D9E0),
    error = Color(0xFFCE2C31), onError = Color.White
)

private val Type = Typography().let { t ->
    t.copy(
        displaySmall = t.displaySmall.copy(fontWeight = FontWeight.Light, letterSpacing = (-0.5).sp),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = t.labelSmall.copy(letterSpacing = 1.2.sp, fontWeight = FontWeight.Medium)
    )
}

/** Fixed-width style for generated reports, which are laid out as plain text. */
val ReportText = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)

@Composable
fun AppTheme(mode: String, content: @Composable () -> Unit) {
    val dark = when (mode) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = Type, content = content)
}
