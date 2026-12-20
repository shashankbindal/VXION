package com.vixion.ui

import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vixion.R

/**
 * The Threadline palette (ARGB ints, so the contrast unit test can read them without Compose). Names mirror the
 * Threadline tailwind tokens; the *Deep / *Tint / *On values are text-safe derivatives, because the raw teal
 * (#299D8F) is only about 3:1 on ivory and the raw terra (#D8754D) about 3:1 on white: both are for graphics only.
 */
internal object Palette {
    const val IVORY = 0xFFF8F6EF.toInt()
    const val PAPER = 0xFFFFFFFF.toInt()
    const val INK = 0xFF202124.toInt()
    const val MUTED = 0xFF6B6F76.toInt()
    const val LINE = 0xFFE6E2D6.toInt()
    const val TERRA = 0xFFD8754D.toInt()
    const val TEAL = 0xFF299D8F.toInt()
    const val NAVY = 0xFF233342.toInt()

    // Light derivatives.
    const val TEAL_DEEP = 0xFF1C6B61.toInt()
    const val TEAL_TINT = 0xFFE4F3F0.toInt()
    const val TEAL_ON_TINT = 0xFF124A43.toInt()
    const val TERRA_DEEP = 0xFFA0431B.toInt()
    const val TERRA_TINT = 0xFFFBEBE3.toInt()
    const val TERRA_ON_TINT = 0xFF7A2F10.toInt()
    const val NAVY_TINT = 0xFFE6EAEE.toInt()

    // Dark scheme: ink/navy surfaces, ivory text, lightened teal/terra.
    const val D_BACKGROUND = 0xFF161E27.toInt()
    const val D_SURFACE = 0xFF233342.toInt()
    const val D_ON_SURFACE = 0xFFF8F6EF.toInt()
    const val D_MUTED = 0xFFB9BEC5.toInt()
    const val D_OUTLINE = 0xFF8D959E.toInt()
    const val D_OUTLINE_VARIANT = 0xFF3A4C5E.toInt()
    const val D_TEAL = 0xFF5CC4B6.toInt()
    const val D_TEAL_CONTAINER = 0xFF1B4A45.toInt()
    const val D_ON_TEAL_CONTAINER = 0xFFCDEDE8.toInt()
    const val D_TERRA = 0xFFF0A07E.toInt()
    const val D_TERRA_CONTAINER = 0xFF4A2A1E.toInt()
    const val D_ON_TERRA_CONTAINER = 0xFFFBD9C9.toInt()
    const val D_NAVY_CONTAINER = 0xFF2E4357.toInt()
}

private fun c(argb: Int) = Color(argb)

private val LightScheme = lightColorScheme(
    primary = c(Palette.NAVY),
    onPrimary = c(Palette.PAPER),
    primaryContainer = c(Palette.NAVY_TINT),
    onPrimaryContainer = c(Palette.NAVY),
    secondary = c(Palette.TEAL_DEEP), // text-safe teal: progress ring, "good" coaching text
    onSecondary = c(Palette.PAPER),
    secondaryContainer = c(Palette.TEAL_TINT),
    onSecondaryContainer = c(Palette.TEAL_ON_TINT),
    tertiary = c(Palette.TEAL), // graphics only (ROI box, focus ring); never small text
    onTertiary = c(Palette.INK),
    background = c(Palette.IVORY),
    onBackground = c(Palette.INK),
    surface = c(Palette.PAPER),
    onSurface = c(Palette.INK),
    surfaceVariant = c(Palette.IVORY),
    onSurfaceVariant = c(Palette.MUTED),
    surfaceTint = c(Palette.NAVY),
    inverseSurface = c(Palette.INK),
    inverseOnSurface = c(Palette.IVORY),
    inversePrimary = c(Palette.TEAL),
    error = c(Palette.TERRA_DEEP), // terra family, darkened until it reads as text
    onError = c(Palette.PAPER),
    errorContainer = c(Palette.TERRA_TINT),
    onErrorContainer = c(Palette.TERRA_ON_TINT),
    outline = c(Palette.MUTED), // control boundaries need 3:1
    outlineVariant = c(Palette.LINE), // the Threadline "line": card borders and dividers
    scrim = c(Palette.INK),
    surfaceContainerLowest = c(Palette.PAPER),
    surfaceContainerLow = c(Palette.PAPER),
    surfaceContainer = c(Palette.PAPER),
    surfaceContainerHigh = c(Palette.PAPER),
    surfaceContainerHighest = c(Palette.NAVY_TINT),
)

private val DarkScheme = darkColorScheme(
    primary = c(Palette.D_TEAL),
    onPrimary = c(Palette.INK),
    primaryContainer = c(Palette.D_NAVY_CONTAINER),
    onPrimaryContainer = c(Palette.D_ON_SURFACE),
    secondary = c(Palette.D_TEAL),
    onSecondary = c(Palette.INK),
    secondaryContainer = c(Palette.D_TEAL_CONTAINER),
    onSecondaryContainer = c(Palette.D_ON_TEAL_CONTAINER),
    tertiary = c(Palette.TEAL),
    onTertiary = c(Palette.INK),
    background = c(Palette.D_BACKGROUND),
    onBackground = c(Palette.D_ON_SURFACE),
    surface = c(Palette.D_SURFACE),
    onSurface = c(Palette.D_ON_SURFACE),
    surfaceVariant = c(Palette.D_NAVY_CONTAINER),
    onSurfaceVariant = c(Palette.D_MUTED),
    surfaceTint = c(Palette.D_TEAL),
    inverseSurface = c(Palette.IVORY),
    inverseOnSurface = c(Palette.INK),
    inversePrimary = c(Palette.NAVY),
    error = c(Palette.D_TERRA),
    onError = c(Palette.INK),
    errorContainer = c(Palette.D_TERRA_CONTAINER),
    onErrorContainer = c(Palette.D_ON_TERRA_CONTAINER),
    outline = c(Palette.D_OUTLINE),
    outlineVariant = c(Palette.D_OUTLINE_VARIANT),
    scrim = c(Palette.INK),
    surfaceContainerLowest = c(Palette.D_BACKGROUND),
    surfaceContainerLow = c(Palette.D_SURFACE),
    surfaceContainer = c(Palette.D_SURFACE),
    surfaceContainerHigh = c(Palette.D_SURFACE),
    surfaceContainerHighest = c(Palette.D_NAVY_CONTAINER),
)

/** System sans-serif only: no font is bundled or downloaded. */
private val Sans = FontFamily.SansSerif

private fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, tracking: Double = 0.0) =
    TextStyle(fontFamily = Sans, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = tracking.sp)

// Threadline body is 14px; the scale stays compact and calm.
private val VixionTypography = Typography(
    displayLarge = style(40, 48, FontWeight.SemiBold),
    displayMedium = style(34, 42, FontWeight.SemiBold),
    displaySmall = style(28, 36, FontWeight.SemiBold),
    headlineLarge = style(26, 34, FontWeight.SemiBold),
    headlineMedium = style(22, 30, FontWeight.SemiBold),
    headlineSmall = style(20, 28, FontWeight.SemiBold),
    titleLarge = style(18, 26, FontWeight.SemiBold),
    titleMedium = style(15, 22, FontWeight.Medium),
    titleSmall = style(14, 20, FontWeight.Medium),
    bodyLarge = style(16, 24),
    bodyMedium = style(14, 21),
    bodySmall = style(12, 18),
    labelLarge = style(14, 20, FontWeight.Medium),
    labelMedium = style(12, 16, FontWeight.Medium),
    labelSmall = style(11, 16, FontWeight.Medium),
)

/** Modest 6-8dp corners; Material's pill buttons are overridden at the call sites with [Shapes.small]. */
private val VixionShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(8.dp),
)

@Composable
fun VixionTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (darkTheme) DarkScheme else LightScheme, typography = VixionTypography, shapes = VixionShapes, content = content)

/** Teal focus border on text fields (3:1 against paper), muted resting border, as in Threadline's focus ring. */
@Composable
fun vixionFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MaterialTheme.colorScheme.tertiary,
    cursorColor = MaterialTheme.colorScheme.tertiary,
)

/** Threadline card: paper surface, 1dp line border, no elevation. */
@Composable
fun VixionCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(12.dp), content = content)
    }
}

@Composable
fun Wordmark(modifier: Modifier = Modifier) {
    Row(modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.vixion_mark), contentDescription = null, modifier = Modifier.size(30.dp))
        Image(painterResource(R.drawable.vixion_wordmark), contentDescription = stringResource(R.string.app_name), modifier = Modifier.padding(start = 9.dp).width(100.dp), colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onBackground))
    }
}

@Composable
fun Tagline(modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.tagline),
        modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
