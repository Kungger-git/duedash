package com.duedash.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duedash.app.data.ThemeMode
import com.duedash.core.ItemType

/**
 * Extra semantic colours that Material's ColorScheme does not carry: type badges and
 * success/overdue tones. Surfaces use obsidian/charcoal in dark mode and warm paper in
 * light mode with 1 dp borders instead of heavy shadows.
 */
@Immutable
data class DueDashPalette(
    val isDark: Boolean,
    val card: Color,
    val cardBorder: Color,
    val field: Color,
    val success: Color,
    val successContent: Color,
    val overdue: Color,
    val overdueContainer: Color,
    val creditBg: Color,
    val creditFg: Color,
    val billBg: Color,
    val billFg: Color,
    val loanBg: Color,
    val loanFg: Color,
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFF2C14E),
    onPrimary = Color(0xFF1A1408),
    primaryContainer = Color(0xFF3A2E12),
    onPrimaryContainer = Color(0xFFFFE3A3),
    secondary = Color(0xFFB8C4D6),
    onSecondary = Color(0xFF1A222D),
    secondaryContainer = Color(0xFF232B36),
    onSecondaryContainer = Color(0xFFDDE5F0),
    tertiary = Color(0xFF7EE2B8),
    onTertiary = Color(0xFF06251A),
    tertiaryContainer = Color(0xFF16352A),
    onTertiaryContainer = Color(0xFFB8F5DC),
    background = Color(0xFF0B0D10),
    onBackground = Color(0xFFECEFF4),
    surface = Color(0xFF12151A),
    onSurface = Color(0xFFECEFF4),
    surfaceVariant = Color(0xFF1A1F27),
    onSurfaceVariant = Color(0xFFA6AEBB),
    surfaceContainerLowest = Color(0xFF0B0D10),
    surfaceContainerLow = Color(0xFF101318),
    surfaceContainer = Color(0xFF12151A),
    surfaceContainerHigh = Color(0xFF181C23),
    surfaceContainerHighest = Color(0xFF20252E),
    outline = Color(0xFF3A424E),
    outlineVariant = Color(0xFF252B34),
    error = Color(0xFFFF7B72),
    onError = Color(0xFF2A0603),
    errorContainer = Color(0xFF3B1210),
    onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFE3E6EB),
    inverseOnSurface = Color(0xFF1A1D22),
    inversePrimary = Color(0xFF6B4E00),
    scrim = Color(0xCC000000),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF7A5200),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFE8B8),
    onPrimaryContainer = Color(0xFF2A1B00),
    secondary = Color(0xFF4D5F78),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDDE6F5),
    onSecondaryContainer = Color(0xFF101C2C),
    tertiary = Color(0xFF17604A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD5F0E4),
    onTertiaryContainer = Color(0xFF06251A),
    background = Color(0xFFF5F2EB),
    onBackground = Color(0xFF1B1A17),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1B1A17),
    surfaceVariant = Color(0xFFEFECE4),
    onSurfaceVariant = Color(0xFF63605A),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAF8F3),
    surfaceContainer = Color(0xFFF5F2EB),
    surfaceContainerHigh = Color(0xFFEFEBE3),
    surfaceContainerHighest = Color(0xFFE8E3DA),
    outline = Color(0xFFA9A398),
    outlineVariant = Color(0xFFE0DBD1),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    inverseSurface = Color(0xFF30302C),
    inverseOnSurface = Color(0xFFF3F0EA),
    inversePrimary = Color(0xFFF2C14E),
    scrim = Color(0x99000000),
)

val DarkPalette = DueDashPalette(
    isDark = true,
    card = Color(0xFF12151A),
    cardBorder = Color(0xFF252B34),
    field = Color(0xFF1A1F27),
    success = Color(0xFF1F6F54),
    successContent = Color(0xFFE6FFF4),
    overdue = Color(0xFFFF7B72),
    overdueContainer = Color(0xFF3B1210),
    creditBg = Color(0xFF16352A),
    creditFg = Color(0xFF7EE2B8),
    billBg = Color(0xFF172E4D),
    billFg = Color(0xFF8AB8FF),
    loanBg = Color(0xFF2A2F38),
    loanFg = Color(0xFFC5CCD8),
)

val LightPalette = DueDashPalette(
    isDark = false,
    card = Color(0xFFFFFFFF),
    cardBorder = Color(0xFFE0DBD1),
    field = Color(0xFFF1EEE7),
    success = Color(0xFF1E7F5C),
    successContent = Color(0xFFFFFFFF),
    overdue = Color(0xFFB3261E),
    overdueContainer = Color(0xFFF9DEDC),
    creditBg = Color(0xFFE2F3EA),
    creditFg = Color(0xFF17603F),
    billBg = Color(0xFFE4EEFC),
    billFg = Color(0xFF1F4F96),
    loanBg = Color(0xFFECEAE5),
    loanFg = Color(0xFF56534E),
)

val LocalDueDashPalette = staticCompositionLocalOf { DarkPalette }

private val BaseTypography = Typography()

val DueDashTypography = Typography(
    headlineSmall = BaseTypography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = BaseTypography.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 21.sp),
    titleMedium = BaseTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    titleSmall = BaseTypography.titleSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
    bodyLarge = BaseTypography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = BaseTypography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = BaseTypography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = BaseTypography.labelLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
    labelMedium = BaseTypography.labelMedium.copy(fontWeight = FontWeight.Medium, fontSize = 12.sp),
    labelSmall = BaseTypography.labelSmall.copy(fontWeight = FontWeight.Medium, fontSize = 11.sp),
)

val DueDashShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** Resolves the requested theme mode to dark/light; System follows the device setting. */
@Composable
fun isDarkTheme(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
}

@Composable
fun DueDashTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = isDarkTheme(mode)
    val palette = if (dark) DarkPalette else LightPalette
    CompositionLocalProvider(LocalDueDashPalette provides palette) {
        MaterialTheme(
            colorScheme = if (dark) DarkColors else LightColors,
            typography = DueDashTypography,
            shapes = DueDashShapes,
            content = content,
        )
    }
}

fun DueDashPalette.badgeColors(type: ItemType): Pair<Color, Color> = when (type) {
    ItemType.CREDIT -> creditBg to creditFg
    ItemType.BILL -> billBg to billFg
    ItemType.LOAN -> loanBg to loanFg
}
