package com.bloodaura.workspace.cinema

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bloodaura.ui.Aura
import com.bloodaura.ui.AuraPanel
import com.bloodaura.ui.AuraSection
import com.bloodaura.ui.AuraSegmented
import com.bloodaura.ui.AuraSelectablePill
import com.bloodaura.ui.AuraSlider
import com.bloodaura.ui.AuraSwitchRow
import com.bloodaura.workspace.ui.dimmingName
import java.util.Locale
import kotlin.math.roundToInt

/** Everything about the big screen: its shape, where you sit, the room around it and the picture source. */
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
) {
    AuraPanel(modifier) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            Text("Cinema screen", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            AuraSection("Shape") {
                Choices(CinemaAspectRatio.entries, state.aspectRatio, { it.shortLabel }, onAspectSelect)
                AuraSwitchRow("3D picture", state.stereo3dEnabled, onStereo3dToggle, detail = "For side-by-side and over-under films.")
            }
            AuraSection(
                "Size and seat",
                detail = if (state.screenGeometry.fitsFov) null else "The screen is wider than the glasses can show, so you’ll turn your head to see its edges.",
            ) {
                AuraSlider(
                    "Size", state.screenSizeInches,
                    CurvedScreenCalculator.MIN_VIRTUAL_DIAGONAL_INCHES..CurvedScreenCalculator.MAX_VIRTUAL_DIAGONAL_INCHES,
                    { "${it.roundToInt()}″" }, onScreenSizeChange, Modifier.fillMaxWidth(), labelWidth = 72.dp,
                )
                AuraSlider(
                    "Distance", state.seatDistanceMeters,
                    CurvedScreenCalculator.MIN_SEAT_DISTANCE_METERS..CurvedScreenCalculator.MAX_SEAT_DISTANCE_METERS,
                    { String.format(Locale.getDefault(), "%.1f m", it) }, onSeatDistanceChange, Modifier.fillMaxWidth(), labelWidth = 72.dp,
                )
                AuraSlider(
                    "Curve", state.curvatureDeg, CurvedScreenCalculator.MIN_CURVATURE_DEG..CurvedScreenCalculator.MAX_CURVATURE_DEG,
                    { "${it.roundToInt()}°" }, onCurvatureChange, Modifier.fillMaxWidth(), labelWidth = 72.dp,
                )
            }
            AuraSection("Room") {
                Choices(TheaterEnvironment.entries, state.environment, { it.label }, onEnvironmentSelect)
                AuraSegmented(
                    (0..SpatialCinemaEngine.MAX_DIMMING_LEVEL).toList(), state.dimmingLevel, ::dimmingName, onDimmingLevelSelect,
                    Modifier.fillMaxWidth(), description = { "Lens tint: ${dimmingName(it)}" },
                )
                AuraSwitchRow("Darken the lenses while playing", state.autoDimming, onAutoDimmingToggle)
                AuraSwitchRow("Room glow", state.ambientGlowEnabled, onAmbientGlowToggle, detail = "Spreads the picture’s colors around the screen.")
            }
            AuraSection("Playing from") { Choices(CinemaSourcePreset.entries, state.sourcePreset, { it.label }, onSourcePresetSelect) }
            AuraSection("Playback") {
                AuraSwitchRow("Subtitles", state.subtitlesEnabled, onSubtitlesToggle)
                if (state.chapters.isNotEmpty()) {
                    Choices(state.chapters.indices.toList(), state.currentChapterIndex, { "${it + 1}. ${state.chapters[it].title}" }, onChapterSelect)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    FlowRow(
        Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { AuraSelectablePill(label(it), it == selected, Aura.colors.primary) { onSelect(it) } }
    }
}

/** Wired straight to an engine. */
@Composable
fun CinemaControlsSheet(engine: SpatialCinemaEngine, modifier: Modifier = Modifier) {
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
    )
}
