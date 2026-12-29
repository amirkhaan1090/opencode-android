package ir.opencodeapp.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.opencodeapp.R

/*
 * Design language: "Lajvard" (لاجورد).
 * Surfaces are lapis-ink blues (the night sky over Isfahan tilework), the brand accent is saffron,
 * and turquoise (firouzeh) marks live/success states. One accent per screen does the shouting;
 * everything else stays tonal and quiet.
 */

val Vazirmatn = FontFamily(
    Font(R.font.vazirmatn_regular, FontWeight.Normal),
    Font(R.font.vazirmatn_medium, FontWeight.Medium),
    Font(R.font.vazirmatn_bold, FontWeight.Bold),
    Font(R.font.vazirmatn_extrabold, FontWeight.ExtraBold),
)

object Palette {
    // dark (default)
    val Ink = Color(0xFF0C1122)
    val InkLow = Color(0xFF10162A)
    val Lapis1 = Color(0xFF151C33)
    val Lapis2 = Color(0xFF1B233D)
    val Lapis3 = Color(0xFF222B48)
    val Lapis4 = Color(0xFF2A3454)
    val Mist = Color(0xFFE9ECF6)
    val MistMuted = Color(0xFFA6AECA)
    val Line = Color(0xFF34406A)
    val LineSoft = Color(0xFF252E4D)
    val Saffron = Color(0xFFF6B642)
    val SaffronDeep = Color(0xFFE59A1C)
    val OnSaffron = Color(0xFF2B1B00)
    val SaffronContainer = Color(0xFF4A3510)
    val OnSaffronContainer = Color(0xFFFFDDA6)
    val Firouzeh = Color(0xFF41CFC6)
    val OnFirouzeh = Color(0xFF00302D)
    val FirouzehContainer = Color(0xFF0F3F44)
    val OnFirouzehContainer = Color(0xFFA6F2EC)
    val Rose = Color(0xFFFF7A85)
    val RoseContainer = Color(0xFF4C1B24)
    val OnRoseContainer = Color(0xFFFFD9DC)
    val Lilac = Color(0xFF9FA8FF)

    // light
    val Paper = Color(0xFFF5F6FA)
    val PaperLow = Color(0xFFEEF0F6)
    val PaperHigh = Color(0xFFE6E9F2)
    val PaperHighest = Color(0xFFDDE1EC)
    val InkText = Color(0xFF141A2E)
    val InkMuted = Color(0xFF4F5772)
    val SaffronInk = Color(0xFF8A5800)
    val FirouzehInk = Color(0xFF006A66)
}

private val DarkScheme = darkColorScheme(
    primary = Palette.Saffron, onPrimary = Palette.OnSaffron,
    primaryContainer = Palette.SaffronContainer, onPrimaryContainer = Palette.OnSaffronContainer,
    secondary = Palette.Firouzeh, onSecondary = Palette.OnFirouzeh,
    secondaryContainer = Palette.FirouzehContainer, onSecondaryContainer = Palette.OnFirouzehContainer,
    tertiary = Palette.Lilac, onTertiary = Color(0xFF151A55),
    tertiaryContainer = Color(0xFF2A3070), onTertiaryContainer = Color(0xFFDDE0FF),
    background = Palette.Ink, onBackground = Palette.Mist,
    surface = Palette.Ink, onSurface = Palette.Mist,
    surfaceVariant = Palette.Lapis3, onSurfaceVariant = Palette.MistMuted,
    surfaceDim = Palette.Ink, surfaceBright = Palette.Lapis4,
    surfaceContainerLowest = Color(0xFF080C19), surfaceContainerLow = Palette.InkLow,
    surfaceContainer = Palette.Lapis1, surfaceContainerHigh = Palette.Lapis2, surfaceContainerHighest = Palette.Lapis3,
    surfaceTint = Palette.Saffron,
    outline = Palette.Line, outlineVariant = Palette.LineSoft,
    error = Palette.Rose, onError = Color(0xFF4A0010),
    errorContainer = Palette.RoseContainer, onErrorContainer = Palette.OnRoseContainer,
    inverseSurface = Palette.Mist, inverseOnSurface = Palette.Ink, inversePrimary = Palette.SaffronInk,
    scrim = Color(0xCC05070F),
)

private val LightScheme = lightColorScheme(
    primary = Palette.SaffronInk, onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE0AE), onPrimaryContainer = Color(0xFF2B1B00),
    secondary = Palette.FirouzehInk, onSecondary = Color.White,
    secondaryContainer = Color(0xFFBDEFEA), onSecondaryContainer = Color(0xFF00201E),
    tertiary = Color(0xFF4A52B8), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDFE0FF), onTertiaryContainer = Color(0xFF0B0F5C),
    background = Palette.Paper, onBackground = Palette.InkText,
    surface = Palette.Paper, onSurface = Palette.InkText,
    surfaceVariant = Palette.PaperHigh, onSurfaceVariant = Palette.InkMuted,
    surfaceDim = Palette.PaperHighest, surfaceBright = Color.White,
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFAFBFD),
    surfaceContainer = Color.White, surfaceContainerHigh = Palette.PaperLow, surfaceContainerHighest = Palette.PaperHigh,
    surfaceTint = Palette.SaffronInk,
    outline = Color(0xFFB9BFD2), outlineVariant = Color(0xFFDADEEA),
    error = Color(0xFFB3261E), onError = Color.White,
    errorContainer = Color(0xFFFFDAD8), onErrorContainer = Color(0xFF410006),
    inverseSurface = Palette.Lapis1, inverseOnSurface = Palette.Mist, inversePrimary = Palette.Saffron,
)

/** Colors Material3 has no slot for. */
@Immutable
data class StudioColors(
    val success: Color, val onSuccess: Color, val successContainer: Color,
    val warning: Color, val warningContainer: Color, val onWarningContainer: Color,
    val brandGradient: Brush, val glow: Color, val isDark: Boolean,
    val terminalBg: Color, val terminalText: Color,
)

private val DarkExtra = StudioColors(
    success = Palette.Firouzeh, onSuccess = Palette.OnFirouzeh, successContainer = Palette.FirouzehContainer,
    warning = Palette.Saffron, warningContainer = Palette.SaffronContainer, onWarningContainer = Palette.OnSaffronContainer,
    brandGradient = Brush.linearGradient(listOf(Palette.Saffron, Color(0xFFF08A4B), Palette.Firouzeh)),
    glow = Palette.Saffron.copy(alpha = 0.22f), isDark = true,
    terminalBg = Color(0xFF070A15), terminalText = Color(0xFFBFF3E8),
)
private val LightExtra = StudioColors(
    success = Palette.FirouzehInk, onSuccess = Color.White, successContainer = Color(0xFFCFF3EF),
    warning = Palette.SaffronInk, warningContainer = Color(0xFFFFE9C4), onWarningContainer = Color(0xFF3A2600),
    brandGradient = Brush.linearGradient(listOf(Color(0xFFE59A1C), Color(0xFFE0703A), Color(0xFF1AA39B))),
    glow = Color(0xFFE59A1C).copy(alpha = 0.18f), isDark = false,
    terminalBg = Color(0xFF0C1122), terminalText = Color(0xFFBFF3E8),
)

val LocalStudioColors = staticCompositionLocalOf { DarkExtra }

/** Persian needs generous leading: ~1.7× for body, ~1.45× for display. No tracking (it breaks joins). */
private fun style(size: Number, line: Int, weight: FontWeight) = TextStyle(
    fontFamily = Vazirmatn, fontWeight = weight, fontSize = size.toFloat().sp, lineHeight = line.sp, letterSpacing = 0.sp,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

val StudioTypography = Typography(
    displayLarge = style(44, 64, FontWeight.ExtraBold),
    displayMedium = style(36, 54, FontWeight.ExtraBold),
    displaySmall = style(30, 46, FontWeight.ExtraBold),
    headlineLarge = style(28, 42, FontWeight.Bold),
    headlineMedium = style(24, 38, FontWeight.Bold),
    headlineSmall = style(21, 34, FontWeight.Bold),
    titleLarge = style(19, 30, FontWeight.Bold),
    titleMedium = style(16, 26, FontWeight.Bold),
    titleSmall = style(14, 22, FontWeight.Medium),
    bodyLarge = style(16, 28, FontWeight.Normal),
    bodyMedium = style(14, 24, FontWeight.Normal),
    bodySmall = style(12.5f, 20, FontWeight.Normal),
    labelLarge = style(14, 20, FontWeight.Medium),
    labelMedium = style(12, 18, FontWeight.Medium),
    labelSmall = style(11, 16, FontWeight.Medium),
)

/** 8dp grid. */
object Space {
    val xxs = 2.dp; val xs = 4.dp; val sm = 8.dp; val md = 12.dp; val lg = 16.dp
    val xl = 24.dp; val xxl = 32.dp; val xxxl = 48.dp
    val screen = 20.dp     // horizontal screen gutter
    val touch = 48.dp      // minimum touch target
}

/** Radius follows hierarchy: chips < controls < cards < sheets. */
object Radius {
    val xs = 6.dp; val sm = 10.dp; val md = 14.dp; val lg = 20.dp; val xl = 28.dp; val pill = 999.dp
}

val StudioShapes = Shapes(
    extraSmall = RoundedCornerShape(Radius.xs),
    small = RoundedCornerShape(Radius.sm),
    medium = RoundedCornerShape(Radius.md),
    large = RoundedCornerShape(Radius.lg),
    extraLarge = RoundedCornerShape(Radius.xl),
)

object Elevation { val none = 0.dp; val low = 1.dp; val mid = 3.dp; val high = 6.dp; val sheet = 8.dp }

@Composable
fun StudioTheme(dark: Boolean = isSystemInDarkTheme(), dynamic: Boolean = false, content: @Composable () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scheme = if (dynamic && android.os.Build.VERSION.SDK_INT >= 31) { if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx) }
        else if (dark) DarkScheme else LightScheme
    CompositionLocalProvider(LocalStudioColors provides if (dark) DarkExtra else LightExtra) {
        MaterialTheme(colorScheme = scheme, typography = StudioTypography,
            shapes = StudioShapes, content = content)
    }
}

object StudioTheme {
    val colors: StudioColors @Composable get() = LocalStudioColors.current
}
