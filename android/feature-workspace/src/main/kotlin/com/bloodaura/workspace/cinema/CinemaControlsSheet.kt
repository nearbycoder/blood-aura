package com.bloodaura.workspace.cinema

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AuraThemePreset
import com.bloodaura.workspace.ui.AuraLevelDot
import com.bloodaura.workspace.ui.AuraSectionLabel
import com.bloodaura.workspace.ui.AuraSelectablePill
import com.bloodaura.workspace.ui.AuraToggleChip
import com.bloodaura.workspace.ui.theme.AuraGlassSurface
import com.bloodaura.workspace.ui.theme.AuraPalette
import com.bloodaura.workspace.ui.theme.AuraTheme
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Additive-optics tuning card for the Spatial IMAX Cinema Engine.
 *
 * Pure black base + luminous rim only (no opaque cards or drop shadows):
 * aspect pills, screen size / curvature / seat sliders, theater environment
 * switcher, 3D stereo toggle, electrochromic blackout controls, source presets,
 * floating subtitle readout, ambient rim swatches and the 7.1.4 Bose speaker
 * visualizer.
 */
@Composable
fun CinemaControlsSheet(
    state: CinemaSessionState,
    onAspectSelect: (CinemaAspectRatio) -> Unit,
    onScreenSizeChange: (Float) -> Unit,
    onCurvatureChange: (Float) -> Unit,
    onSeatDistanceChange: (Float) -> Unit,
    onEnvironmentSelect: (TheaterEnvironment) -> Unit,
    onStereo3dToggle: (Boolean) -> Unit,
    onAutoDimmingToggle: (Boolean) -> Unit,
    onDimmingLevelSelect: (Int) -> Unit,
    onAmbientGlowToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onSubtitlesToggle: (Boolean) -> Unit = {},
    onSourcePresetSelect: (CinemaSourcePreset) -> Unit = {},
    onChapterSelect: (Int) -> Unit = {},
    primary: Color = AuraPalette.Crimson,
    accent: Color = AuraPalette.PrismCyan,
) {
    val geometry = state.screenGeometry
    val environmentColor = Color(AuraThemePreset.hexToArgb(state.environment.accentHex))

    AuraGlassSurface(
        modifier = modifier.fillMaxWidth(),
        accent = primary,
        glow = 0.9f,
        opacity = 0.72f,
        shape = RoundedCornerShape(24.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // ── Header status row ────────────────────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "▰ SPATIAL IMAX CINEMA",
                    style = MaterialTheme.typography.labelLarge,
                    color = primary,
                    fontWeight = FontWeight.Bold,
                )
                AuraSelectablePill(
                    text = state.sourcePreset.label.uppercase(Locale.US),
                    selected = true,
                    accent = Color(AuraThemePreset.hexToArgb(state.sourcePreset.accentHex)),
                    onClick = {},
                )
                AuraSelectablePill(
                    text = "${geometry.virtualDiagonalInches.roundToInt()}\" · ${state.aspectRatio.shortLabel} · ${state.curvatureDeg.roundToInt()}°",
                    selected = true,
                    accent = accent,
                    onClick = {},
                )
                AuraSelectablePill(
                    text = String.format(Locale.US, "%.1fm SEAT", state.seatDistanceMeters),
                    selected = true,
                    accent = accent,
                    onClick = {},
                )
                AuraSelectablePill(
                    text = if (geometry.fitsFov) {
                        String.format(Locale.US, "FOV %d%% FIT", (geometry.diagonalFovFill * 100f).roundToInt())
                    } else {
                        "FOV OVERFLOW"
                    },
                    selected = geometry.fitsFov,
                    accent = if (geometry.fitsFov) AuraPalette.Success else AuraPalette.Amber,
                    onClick = {},
                )
                Spacer(Modifier.weight(1f))
                AuraSelectablePill(
                    text = if (state.autoDimming) {
                        "AUTO DIM ${state.dimmingLevel}/5"
                    } else {
                        "DIM ${state.dimmingLevel}/5"
                    },
                    selected = true,
                    accent = primary,
                    onClick = {},
                )
            }

            // ── Aspect ratio pills ───────────────────────────────────────────
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AuraSectionLabel("ASPECT")
                CinemaAspectRatio.entries.forEach { aspect ->
                    AuraSelectablePill(
                        text = aspect.shortLabel.uppercase(Locale.US),
                        selected = state.aspectRatio == aspect,
                        accent = if (aspect.isStereo3d) accent else primary,
                        onClick = { onAspectSelect(aspect) },
                    )
                }
            }

            // ── Screen size / curvature / seat distance ──────────────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CinemaParameterSlider(
                    label = "SCREEN SIZE",
                    valueText = "${geometry.virtualDiagonalInches.roundToInt()}\"",
                    value = state.screenSizeInches,
                    range = CurvedScreenCalculator.MIN_VIRTUAL_DIAGONAL_INCHES..
                        CurvedScreenCalculator.MAX_VIRTUAL_DIAGONAL_INCHES,
                    accent = primary,
                    modifier = Modifier.weight(1f),
                    onValueChange = onScreenSizeChange,
                )
                CinemaParameterSlider(
                    label = "CURVATURE",
                    valueText = "${state.curvatureDeg.roundToInt()}°",
                    value = state.curvatureDeg,
                    range = CurvedScreenCalculator.MIN_CURVATURE_DEG..
                        CurvedScreenCalculator.MAX_CURVATURE_DEG,
                    accent = accent,
                    modifier = Modifier.weight(1f),
                    onValueChange = onCurvatureChange,
                )
                CinemaParameterSlider(
                    label = "SEAT DISTANCE",
                    valueText = String.format(Locale.US, "%.1fm", state.seatDistanceMeters),
                    value = state.seatDistanceMeters,
                    range = CurvedScreenCalculator.MIN_SEAT_DISTANCE_METERS..
                        CurvedScreenCalculator.MAX_SEAT_DISTANCE_METERS,
                    accent = AuraPalette.Amber,
                    modifier = Modifier.weight(1f),
                    onValueChange = onSeatDistanceChange,
                )
            }

            // ── Environment switcher + 3D stereo + glow toggles ──────────────
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AuraSectionLabel("STAGE")
                TheaterEnvironment.entries.forEach { environment ->
                    AuraSelectablePill(
                        text = environment.label.uppercase(Locale.US),
                        selected = state.environment == environment,
                        accent = Color(AuraThemePreset.hexToArgb(environment.accentHex)),
                        onClick = { onEnvironmentSelect(environment) },
                    )
                }
                Spacer(Modifier.width(8.dp))
                AuraToggleChip(
                    label = "3D STEREO",
                    checked = state.stereo3dEnabled,
                    accent = accent,
                    onClick = { onStereo3dToggle(!state.stereo3dEnabled) },
                )
                if (state.stereo3dEnabled) {
                    AuraSelectablePill(
                        text = "SBS",
                        selected = state.aspectRatio == CinemaAspectRatio.STEREO_3D_SBS,
                        accent = accent,
                        onClick = { onAspectSelect(CinemaAspectRatio.STEREO_3D_SBS) },
                    )
                    AuraSelectablePill(
                        text = "OU",
                        selected = state.aspectRatio == CinemaAspectRatio.STEREO_3D_OU,
                        accent = accent,
                        onClick = { onAspectSelect(CinemaAspectRatio.STEREO_3D_OU) },
                    )
                }
                AuraToggleChip(
                    label = "AMBIENT GLOW",
                    checked = state.ambientGlowEnabled,
                    accent = accent,
                    onClick = { onAmbientGlowToggle(!state.ambientGlowEnabled) },
                )
                AuraToggleChip(
                    label = "SUBTITLES",
                    checked = state.subtitlesEnabled,
                    accent = accent,
                    onClick = { onSubtitlesToggle(!state.subtitlesEnabled) },
                )
            }

            // ── Electrochromic dimming + source presets ──────────────────────
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AuraSectionLabel("ELECTROCHROMIC")
                for (level in 0..SpatialCinemaEngine.MAX_DIMMING_LEVEL) {
                    AuraLevelDot(
                        level = level,
                        selected = state.dimmingLevel == level,
                        accent = primary,
                        onClick = { onDimmingLevelSelect(level) },
                    )
                }
                AuraToggleChip(
                    label = "AUTO L5",
                    checked = state.autoDimming,
                    accent = primary,
                    onClick = { onAutoDimmingToggle(!state.autoDimming) },
                )
                Spacer(Modifier.width(8.dp))
                AuraSectionLabel("SOURCE")
                CinemaSourcePreset.entries.forEach { preset ->
                    AuraSelectablePill(
                        text = preset.label.uppercase(Locale.US),
                        selected = state.sourcePreset == preset,
                        accent = Color(AuraThemePreset.hexToArgb(preset.accentHex)),
                        onClick = { onSourcePresetSelect(preset) },
                    )
                }
            }

            // ── Bose 7.1.4 visualizer + subtitle/ambient telemetry ───────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.width(230.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AuraSectionLabel("BOSE 7.1.4 MATRIX")
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "${state.speakers.size} CH",
                            style = MaterialTheme.typography.labelSmall,
                            color = accent,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    BoseSpatialVisualizer(
                        speakers = state.speakers,
                        accent = accent,
                        primary = primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(136.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    val frontLeft = state.speakerById("fl")
                    val frontRight = state.speakerById("fr")
                    val center = state.speakerById("c")
                    val lfe = state.speakerById("lfe")
                    val sideLeft = state.speakerById("sl")
                    val sideRight = state.speakerById("sr")
                    val rearLeft = state.speakerById("rl")
                    val rearRight = state.speakerById("rr")
                    val topFrontLeft = state.speakerById("tfl")
                    val topFrontRight = state.speakerById("tfr")
                    val topRearLeft = state.speakerById("trl")
                    val topRearRight = state.speakerById("trr")

                    Text(
                        text = "FRONT  FL ${signedAngle(frontLeft?.azimuthDeg)}  " +
                            "FR ${signedAngle(frontRight?.azimuthDeg)}  " +
                            "C ${signedAngle(center?.azimuthDeg)}  " +
                            "LFE ${signedDb(lfe?.gainDb)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = AuraPalette.TextSecondary,
                        maxLines = 1,
                    )
                    Text(
                        text = "SURROUND  SL ${signedAngle(sideLeft?.azimuthDeg)}  " +
                            "SR ${signedAngle(sideRight?.azimuthDeg)}  " +
                            "RL ${signedAngle(rearLeft?.azimuthDeg)}  " +
                            "RR ${signedAngle(rearRight?.azimuthDeg)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = AuraPalette.TextSecondary,
                        maxLines = 1,
                    )
                    Text(
                        text = "HEIGHTS  TFL ${signedAngle(topFrontLeft?.azimuthDeg)}/+${topFrontLeft?.elevationDeg?.roundToInt() ?: 45}°  " +
                            "TFR ${signedAngle(topFrontRight?.azimuthDeg)}/+${topFrontRight?.elevationDeg?.roundToInt() ?: 45}°  " +
                            "TRL ${signedAngle(topRearLeft?.azimuthDeg)}  TRR ${signedAngle(topRearRight?.azimuthDeg)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = AuraPalette.TextSecondary,
                        maxLines = 1,
                    )

                    Spacer(Modifier.height(2.dp))

                    val subtitle = state.subtitlePlacement
                    Text(
                        text = if (state.subtitlesEnabled) {
                            String.format(
                                Locale.US,
                                "SUBTITLES  %.2fm (%.2fm FLOAT) · %.0f° · COMFORT CONE",
                                subtitle.distanceMeters,
                                subtitle.depthPopMeters,
                                subtitle.elevationDeg,
                            )
                        } else {
                            String.format(
                                Locale.US,
                                "SUBTITLES  OFF · %.2fm DEPTH READY",
                                subtitle.distanceMeters,
                            )
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.subtitlesEnabled) accent else AuraPalette.TextMuted,
                        maxLines = 1,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AuraSectionLabel("AMBIENT RIM")
                        RimSwatch(label = "TOP", color = state.backlight.top)
                        RimSwatch(label = "BTM", color = state.backlight.bottom)
                        RimSwatch(label = "L", color = state.backlight.left)
                        RimSwatch(label = "R", color = state.backlight.right)
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = if (state.backlight.hasSignal) {
                                String.format(
                                    Locale.US,
                                    "%.0f%% GLOW",
                                    state.backlight.intensity * 100f,
                                )
                            } else {
                                "RIM OFF"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.backlight.hasSignal) environmentColor else AuraPalette.TextMuted,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            // ── Chapter rail ─────────────────────────────────────────────────
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AuraSectionLabel("CHAPTERS")
                state.chapters.forEachIndexed { index, chapter ->
                    AuraSelectablePill(
                        text = "${index + 1} · ${chapter.title.uppercase(Locale.US)}",
                        selected = state.currentChapterIndex == index,
                        accent = if (chapter.isIntro) AuraPalette.Amber else accent,
                        onClick = { onChapterSelect(index) },
                    )
                }
            }
        }
    }
}

/** StateFlow-bound overload for direct engine wiring. */
@Composable
fun CinemaControlsSheet(
    engine: SpatialCinemaEngine,
    modifier: Modifier = Modifier,
    primary: Color = AuraPalette.Crimson,
    accent: Color = AuraPalette.PrismCyan,
) {
    val state by engine.state.collectAsState()
    CinemaControlsSheet(
        state = state,
        onAspectSelect = { engine.setAspectRatio(it) },
        onScreenSizeChange = { engine.setVirtualScreenSizeInches(it) },
        onCurvatureChange = { engine.setCurvatureDeg(it) },
        onSeatDistanceChange = { engine.setSeatDistanceMeters(it) },
        onEnvironmentSelect = { engine.setEnvironment(it) },
        onStereo3dToggle = { engine.setStereo3dEnabled(it) },
        onAutoDimmingToggle = { engine.setAutoDimming(it) },
        onDimmingLevelSelect = { engine.setDimmingLevel(it) },
        onAmbientGlowToggle = { engine.setAmbientGlowEnabled(it) },
        modifier = modifier,
        onSubtitlesToggle = { engine.setSubtitlesEnabled(it) },
        onSourcePresetSelect = { engine.applySourcePreset(it) },
        onChapterSelect = { engine.selectChapter(it) },
        primary = primary,
        accent = accent,
    )
}

@Composable
private fun CinemaParameterSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    modifier: Modifier = Modifier,
    onValueChange: (Float) -> Unit,
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AuraSectionLabel(label)
            Spacer(Modifier.weight(1f))
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = accent.copy(alpha = 0.22f),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp),
        )
    }
}

@Composable
private fun BoseSpatialVisualizer(
    speakers: List<SpatialSpeakerChannel>,
    accent: Color,
    primary: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val maxRadius = min(size.width, size.height) * 0.39f
        if (maxRadius <= 0f) return@Canvas

        drawCircle(
            color = accent.copy(alpha = 0.24f),
            radius = maxRadius,
            center = center,
            style = Stroke(width = 1.5.dp.toPx()),
        )
        drawCircle(
            color = accent.copy(alpha = 0.14f),
            radius = maxRadius * 0.56f,
            center = center,
            style = Stroke(width = 1.dp.toPx()),
        )
        drawLine(
            color = accent.copy(alpha = 0.35f),
            start = center,
            end = Offset(center.x, center.y - maxRadius * 1.16f),
            strokeWidth = 1.dp.toPx(),
        )
        drawLine(
            color = primary.copy(alpha = 0.28f),
            start = Offset(center.x - 3.dp.toPx(), center.y),
            end = Offset(center.x + 3.dp.toPx(), center.y),
            strokeWidth = 1.dp.toPx(),
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.75f),
            radius = 3.dp.toPx(),
            center = center,
        )

        speakers.forEach { channel ->
            val azimuthRad = Math.toRadians(channel.azimuthDeg.toDouble())
            val radius = if (channel.isHeightChannel) maxRadius * 0.58f else maxRadius
            val x = center.x + (sin(azimuthRad) * radius).toFloat()
            val y = center.y - (cos(azimuthRad) * radius).toFloat()
            val dot = Offset(x, y)
            val channelColor = when {
                channel.isLfe -> AuraPalette.Amber
                channel.isHeightChannel -> AuraPalette.Violet
                abs(channel.azimuthDeg) >= 90f -> primary
                else -> accent
            }
            drawLine(
                color = channelColor.copy(alpha = 0.20f),
                start = center,
                end = dot,
                strokeWidth = 1.dp.toPx(),
            )
            val dotRadius = (if (channel.bed == SpeakerBed.CENTER) 5.5f else 4f).dp.toPx()
            drawCircle(
                color = channelColor.copy(alpha = 0.90f),
                radius = dotRadius,
                center = dot,
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.70f),
                radius = dotRadius * 0.34f,
                center = dot,
            )
        }
    }
}

@Composable
private fun RimSwatch(
    label: String,
    color: RgbColor,
) {
    val composeColor = color.toComposeColor()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(
            modifier = Modifier
                .size(9.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(composeColor.copy(alpha = 0.85f))
                .border(1.dp, composeColor.copy(alpha = 0.95f), RoundedCornerShape(3.dp)),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = AuraPalette.TextMuted,
        )
    }
}

private fun RgbColor.toComposeColor(): Color {
    val safe = sanitized()
    return Color(red = safe.red, green = safe.green, blue = safe.blue, alpha = 1f)
}

private fun signedAngle(deg: Float?): String {
    if (deg == null) return "--"
    val rounded = deg.roundToInt()
    return when {
        rounded > 0 -> "+$rounded°"
        rounded < 0 -> "$rounded°"
        else -> "0°"
    }
}

private fun signedDb(db: Float?): String {
    if (db == null) return "--"
    return String.format(Locale.US, "%+.1fdB", db)
}

@Preview(showBackground = true, widthDp = 820, heightDp = 560)
@Composable
private fun CinemaControlsSheetPreview() {
    AuraTheme {
        Box(
            modifier = Modifier
                .background(AuraPalette.PureBlack)
                .padding(16.dp),
        ) {
            CinemaControlsSheet(
                state = CinemaSessionState.idle(),
                onAspectSelect = {},
                onScreenSizeChange = {},
                onCurvatureChange = {},
                onSeatDistanceChange = {},
                onEnvironmentSelect = {},
                onStereo3dToggle = {},
                onAutoDimmingToggle = {},
                onDimmingLevelSelect = {},
                onAmbientGlowToggle = {},
            )
        }
    }
}
