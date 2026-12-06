package app.keysagain.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Feedback colours shared by every screen that judges notes. Same meaning everywhere. */
@Immutable
data class FeedbackColors(
    val correct: Color,
    val early: Color,
    val late: Color,
    val wrong: Color,
    val missed: Color,
    val rightHand: Color,
    val leftHand: Color,
    val whiteKey: Color,
    val blackKey: Color,
    val keyHighlight: Color,
)

private val LightFeedback = FeedbackColors(
    correct = Color(0xFF2E9E5B), early = Color(0xFF2F7BD8), late = Color(0xFFE08A1E),
    wrong = Color(0xFFD64545), missed = Color(0xFF9AA0A6),
    rightHand = Color(0xFF3F6FE0), leftHand = Color(0xFF2EA88A),
    whiteKey = Color(0xFFFAFAF7), blackKey = Color(0xFF1C1C1E), keyHighlight = Color(0xFFFFC93C),
)
private val DarkFeedback = LightFeedback.copy(
    correct = Color(0xFF4CC97E), early = Color(0xFF6AA8FF), late = Color(0xFFFFB050),
    wrong = Color(0xFFFF6B6B), missed = Color(0xFF7D838A),
    rightHand = Color(0xFF7C9CFF), leftHand = Color(0xFF4FD1B0),
    whiteKey = Color(0xFFE9E7E2), blackKey = Color(0xFF0E0E10),
)

val LocalFeedbackColors = staticCompositionLocalOf { LightFeedback }

private val Ink = Color(0xFF1B1D24)
private val Ivory = Color(0xFFFBF8F2)
private val Brass = Color(0xFFC08A2E)
private val Indigo = Color(0xFF3B4BA8)

private val LightScheme = lightColorScheme(
    primary = Indigo, onPrimary = Color.White,
    secondary = Brass, onSecondary = Color.White,
    background = Ivory, onBackground = Ink,
    surface = Color(0xFFFFFDF9), onSurface = Ink,
    surfaceVariant = Color(0xFFEFEAE0), onSurfaceVariant = Color(0xFF4A4D57),
)
private val DarkScheme = darkColorScheme(
    primary = Color(0xFF9AA8FF), onPrimary = Color(0xFF101634),
    secondary = Color(0xFFE6B866), onSecondary = Color(0xFF2B1D04),
    background = Color(0xFF111217), onBackground = Color(0xFFECEAE4),
    surface = Color(0xFF181A20), onSurface = Color(0xFFECEAE4),
    surfaceVariant = Color(0xFF262932), onSurfaceVariant = Color(0xFFC4C3BD),
)

private val AppTypography = Typography().let { t ->
    t.copy(
        displaySmall = t.displaySmall.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
        headlineMedium = t.headlineMedium.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
        headlineSmall = t.headlineSmall.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
    )
}

/** Monospace numerals for timing readouts (ms), scores and counters. */
val NumericStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp)

object Spacing {
    val xs = 4.dp; val s = 8.dp; val m = 16.dp; val l = 24.dp; val xl = 32.dp
}

@Composable
fun KeysAgainTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(LocalFeedbackColors provides if (dark) DarkFeedback else LightFeedback) {
        MaterialTheme(colorScheme = if (dark) DarkScheme else LightScheme, typography = AppTypography, content = content)
    }
}
