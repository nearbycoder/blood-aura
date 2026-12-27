@file:OptIn(ExperimentalTextApi::class)

package com.bloodaura.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bloodaura.core.protocol.AuraThemePreset

/**
 * Colors that do not depend on the chosen theme preset.
 *
 * XREAL Aura's optics are additive: a dark pixel adds almost no light, so a
 * near-black fill still lets the room show through. That means surfaces can be
 * fully opaque *to each other*. Panels hide what is behind them in the UI
 * without hiding the room, and text never sits on top of other text.
 */
object AuraPalette {
    val PureBlack = Color(0xFF000000)

    /** Panels and bars. */
    val Surface = Color(0xFF150D10)

    /** Tiles, fields and tracks sitting on a [Surface]. */
    val Raised = Color(0xFF23171B)

    /** Pressed or selected neutral fills. */
    val High = Color(0xFF34232A)
    val Line = Color(0xFF49353C)

    val TextPrimary = Color(0xFFFDF8F9)
    val TextSecondary = Color(0xFFD6C8CC)
    val TextMuted = Color(0xFFAB999F)

    val Crimson = Color(0xFFFF3B5C)
    val PrismCyan = Color(0xFF38BDF8)
    val Amber = Color(0xFFF5B942)
    val Success = Color(0xFF34D399)
    val Violet = Color(0xFFA78BFA)
}

fun AuraThemePreset.primaryColor(): Color = Color(primaryArgb)

fun AuraThemePreset.accentColor(): Color = Color(accentArgb)

/** Everything a component needs to know about the active theme preset. */
@Immutable
data class AuraColors(
    val primary: Color,
    val accent: Color,
    val surface: Color,
    val rim: Color,
)

fun auraColors(preset: AuraThemePreset): AuraColors {
    // "Panel opacity" is how much light a panel adds, from clear glass to a solid tint.
    val tint = ((preset.panelOpacity - 0.4f) / 0.6f).coerceIn(0f, 1f)
    return AuraColors(
        primary = preset.primaryColor(),
        accent = preset.accentColor(),
        surface = lerp(Color(0xFF0B0708), Color(0xFF1C1216), tint),
        rim = lerp(AuraPalette.Line, preset.primaryColor(), 0.55f * preset.borderGlow.coerceIn(0f, 1f)),
    )
}

val LocalAuraColors = staticCompositionLocalOf { auraColors(AuraThemePreset()) }

/** Shorthand access from composables: `Aura.colors.primary`. */
object Aura {
    val colors: AuraColors
        @Composable @ReadOnlyComposable
        get() = LocalAuraColors.current

    /** Smallest target a pinch ray can hit comfortably. */
    val MinTarget = 48.dp
}

private fun archivo(weight: Int, width: Float) = Font(
    resId = R.font.archivo,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(
        FontVariation.weight(weight),
        FontVariation.width(width),
    ),
)

/** Body and controls. */
val AuraFont = FontFamily(archivo(400, 100f), archivo(500, 100f), archivo(600, 100f), archivo(700, 100f))

/** Titles: the same family, drawn wide. */
val AuraDisplayFont = FontFamily(archivo(600, 118f), archivo(700, 118f))

private fun style(size: Int, line: Int, weight: Int, family: FontFamily = AuraFont, tracking: Float = 0f) = TextStyle(
    fontFamily = family,
    fontWeight = FontWeight(weight),
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.sp,
)

/** Nothing in the app is set smaller than 13sp, so it stays legible at 32 pixels per degree. */
val AuraTypography = Typography(
    displaySmall = style(32, 38, 700, AuraDisplayFont, -0.4f),
    headlineSmall = style(24, 30, 700, AuraDisplayFont, -0.3f),
    titleLarge = style(20, 26, 700, AuraDisplayFont, -0.2f),
    titleMedium = style(17, 23, 600),
    titleSmall = style(15, 20, 600),
    bodyLarge = style(18, 26, 400),
    bodyMedium = style(15, 22, 400),
    bodySmall = style(14, 20, 400),
    labelLarge = style(16, 20, 600),
    labelMedium = style(14, 18, 600),
    labelSmall = style(13, 17, 500),
)

@Composable
fun AuraTheme(
    preset: AuraThemePreset = AuraThemePreset(),
    content: @Composable () -> Unit,
) {
    val colors = remember(preset) { auraColors(preset) }
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = colors.primary,
            onPrimary = Color.Black,
            secondary = colors.accent,
            onSecondary = Color.Black,
            background = AuraPalette.PureBlack,
            onBackground = AuraPalette.TextPrimary,
            surface = colors.surface,
            onSurface = AuraPalette.TextPrimary,
            surfaceVariant = AuraPalette.Raised,
            onSurfaceVariant = AuraPalette.TextSecondary,
            outline = AuraPalette.Line,
            error = AuraPalette.Amber,
            onError = Color.Black,
        ),
        typography = AuraTypography,
    ) {
        CompositionLocalProvider(
            LocalAuraColors provides colors,
            LocalContentColor provides AuraPalette.TextPrimary,
            LocalTextStyle provides AuraTypography.bodyMedium,
            content = content,
        )
    }
}
