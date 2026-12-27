package com.bloodaura.workspace.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bloodaura.core.protocol.AuraThemePreset

/**
 * Additive-optics palette for XREAL Aura.
 *
 * Pure black (#000000) renders as clear air on the X Prism additive display, so
 * the UI never paints opaque backdrops or drop shadows. Separation comes from
 * luminous 1.5dp rim lighting in crimson / prism cyan instead.
 */
object AuraPalette {
    val PureBlack = Color(0xFF000000)
    val Transparent = Color(0x00000000)

    val Crimson = Color(0xFFFF3B5C)
    val CrimsonDim = Color(0xFF9F1D33)
    val PrismCyan = Color(0xFF38BDF8)
    val PrismCyanDim = Color(0xFF1B5E7A)
    val Amber = Color(0xFFF5B942)
    val Success = Color(0xFF34D399)
    val Violet = Color(0xFFA78BFA)

    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFFC3CFE2)
    val TextMuted = Color(0xFF8494AD)
    val Hairline = Color(0xFF334155)

    /** Very low-alpha dark glass fill that still reads on additive optics. */
    val GlassTint = Color(0xFF060B14)
}

fun AuraThemePreset.primaryColor(): Color = Color(primaryArgb)

fun AuraThemePreset.accentColor(): Color = Color(accentArgb)

private val AuraTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.2).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.1.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.15.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.2.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.1.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        letterSpacing = 0.1.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.25.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.6.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.7.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.8.sp,
    ),
)

@Composable
fun AuraTheme(
    preset: AuraThemePreset = AuraThemePreset(),
    content: @Composable () -> Unit,
) {
    val primary = preset.primaryColor()
    val accent = preset.accentColor()
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = primary,
            onPrimary = Color.Black,
            primaryContainer = primary.copy(alpha = 0.22f),
            onPrimaryContainer = AuraPalette.TextPrimary,
            secondary = accent,
            onSecondary = Color.Black,
            secondaryContainer = accent.copy(alpha = 0.22f),
            onSecondaryContainer = AuraPalette.TextPrimary,
            tertiary = AuraPalette.Amber,
            background = AuraPalette.PureBlack,
            onBackground = AuraPalette.TextPrimary,
            surface = AuraPalette.GlassTint,
            onSurface = AuraPalette.TextPrimary,
            surfaceVariant = Color(0xFF101827),
            onSurfaceVariant = AuraPalette.TextSecondary,
            outline = primary.copy(alpha = 0.7f),
            outlineVariant = AuraPalette.Hairline,
            error = AuraPalette.Crimson,
            onError = Color.Black,
        ),
        typography = AuraTypography,
        content = content,
    )
}

/**
 * Luminous additive-glass container: pure black base, low-alpha tint, crisp
 * 1.5dp neon rim, zero drop shadows.
 */
@Composable
fun AuraGlassSurface(
    modifier: Modifier = Modifier,
    accent: Color = AuraPalette.Crimson,
    glow: Float = 0.85f,
    opacity: Float = 0.72f,
    shape: Shape = RoundedCornerShape(18.dp),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    val fillAlpha = (0.18f + 0.42f * opacity.coerceIn(0f, 1f)).coerceIn(0f, 0.62f)
    val rimAlpha = (0.42f + 0.58f * glow.coerceIn(0f, 1f)).coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .clip(shape)
            .background(AuraPalette.GlassTint.copy(alpha = fillAlpha))
            .border(width = 1.5.dp, color = accent.copy(alpha = rimAlpha), shape = shape)
            .padding(contentPadding),
        content = content,
    )
}

/** Luminous capsule used for status read-outs and toggles. */
@Composable
fun AuraPill(
    text: String,
    accent: Color = AuraPalette.Crimson,
    selected: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val alpha = when {
        !enabled -> 0.28f
        selected -> 0.92f
        else -> 0.55f
    }
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                if (selected) accent.copy(alpha = 0.16f) else Color.Transparent,
            )
            .border(1.dp, accent.copy(alpha = alpha), shape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        androidx.compose.material3.Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) AuraPalette.TextPrimary else AuraPalette.TextSecondary.copy(alpha = if (enabled) 0.9f else 0.45f),
            maxLines = 1,
        )
    }
}

/** Pure black additive canvas modifier. */
fun Modifier.additiveCanvas(): Modifier = this.background(AuraPalette.PureBlack, RectangleShape)
