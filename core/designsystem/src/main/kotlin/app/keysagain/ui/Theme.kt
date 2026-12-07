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

// Every colour role is set explicitly. Material's defaults are lilac/purple, which clashed with the ivory, indigo and
// brass identity wherever a screen used a container role (banners, selected chips, cards, the progress hero card).
private val LightScheme = lightColorScheme(
    primary = Indigo, onPrimary = Color.White,
    primaryContainer = Color(0xFFDFE3F8), onPrimaryContainer = Color(0xFF141C55),
    inversePrimary = Color(0xFFB9C3FF),
    secondary = Brass, onSecondary = Color.White,
    secondaryContainer = Color(0xFFF4E6C9), onSecondaryContainer = Color(0xFF3A2804),
    tertiary = Color(0xFF2E7D6B), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCDEBE2), onTertiaryContainer = Color(0xFF0B3229),
    background = Ivory, onBackground = Ink,
    surface = Ivory, onSurface = Ink,
    surfaceVariant = Color(0xFFEFEAE0), onSurfaceVariant = Color(0xFF4A4D57),
    surfaceTint = Indigo,
    surfaceBright = Ivory, surfaceDim = Color(0xFFE2DCD0),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF8F4ED),
    surfaceContainer = Color(0xFFF4EFE6),
    surfaceContainerHigh = Color(0xFFF0EAE0),
    surfaceContainerHighest = Color(0xFFEBE5D9),
    outline = Color(0xFF7B7769), outlineVariant = Color(0xFFD7D0C3),
    error = Color(0xFFB3261E), onError = Color.White,
    errorContainer = Color(0xFFF9DEDC), onErrorContainer = Color(0xFF410E0B),
    inverseSurface = Color(0xFF2F3036), inverseOnSurface = Color(0xFFF3F0EA),
    scrim = Color.Black,
)
private val DarkScheme = darkColorScheme(
    primary = Color(0xFF9AA8FF), onPrimary = Color(0xFF101634),
    primaryContainer = Color(0xFF2B3576), onPrimaryContainer = Color(0xFFDFE3FF),
    inversePrimary = Indigo,
    secondary = Color(0xFFE6B866), onSecondary = Color(0xFF2B1D04),
    secondaryContainer = Color(0xFF3D3628), onSecondaryContainer = Color(0xFFF6E0B4),
    tertiary = Color(0xFF7FD3BC), onTertiary = Color(0xFF00382D),
    tertiaryContainer = Color(0xFF1D4A40), onTertiaryContainer = Color(0xFFC6F0E3),
    background = Color(0xFF111217), onBackground = Color(0xFFECEAE4),
    surface = Color(0xFF111217), onSurface = Color(0xFFECEAE4),
    surfaceVariant = Color(0xFF262932), onSurfaceVariant = Color(0xFFC4C3BD),
    surfaceTint = Color(0xFF9AA8FF),
    surfaceBright = Color(0xFF34363E), surfaceDim = Color(0xFF111217),
    surfaceContainerLowest = Color(0xFF0C0D11),
    surfaceContainerLow = Color(0xFF17191E),
    surfaceContainer = Color(0xFF1B1D23),
    surfaceContainerHigh = Color(0xFF22242B),
    surfaceContainerHighest = Color(0xFF292C34),
    outline = Color(0xFF8F8D86), outlineVariant = Color(0xFF3E4049),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFECEAE4), inverseOnSurface = Color(0xFF2F3036),
    scrim = Color.Black,
)

private val AppTypography = Typography().let { t ->
    t.copy(
        displaySmall = t.displaySmall.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
        headlineMedium = t.headlineMedium.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
        headlineSmall = t.headlineSmall.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = t.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

/** Monospace numerals for timing readouts (ms), scores and counters. */
val NumericStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp)

/** The spacing scale. Screens use these instead of raw dp so gaps stay consistent. */
object Spacing {
    val xs = 4.dp; val s = 8.dp; val m = 16.dp; val l = 24.dp; val xl = 32.dp
    /** Space between stacked cards/sections on a screen. */
    val section = 12.dp
    /** Widest a column of text and cards should get on tablets and in landscape before it is centred. */
    val readableWidth = 720.dp
}

@Composable
fun KeysAgainTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(LocalFeedbackColors provides if (dark) DarkFeedback else LightFeedback) {
        MaterialTheme(colorScheme = if (dark) DarkScheme else LightScheme, typography = AppTypography, content = content)
    }
}
