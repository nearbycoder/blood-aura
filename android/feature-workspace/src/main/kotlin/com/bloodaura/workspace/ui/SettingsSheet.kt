package com.bloodaura.workspace.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.PalmMenuHand
import com.bloodaura.core.protocol.PuckTouchpadMode
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SetDisplayBrightnessCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.ThemePresetId
import com.bloodaura.core.protocol.ToggleHandRaysCommand
import com.bloodaura.core.protocol.WorkspaceLayout
import com.bloodaura.core.protocol.AuraThemePreset
import com.bloodaura.ui.Aura
import com.bloodaura.ui.AuraButton
import com.bloodaura.ui.AuraButtonStyle
import com.bloodaura.ui.AuraIconButton
import com.bloodaura.ui.AuraIcons
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraSection
import com.bloodaura.ui.AuraSegmented
import com.bloodaura.ui.AuraSlider
import com.bloodaura.ui.AuraSwitchRow
import com.bloodaura.ui.AuraTextField
import com.bloodaura.ui.AuraTileShape
import com.bloodaura.ui.accentColor
import com.bloodaura.ui.auraClickable
import com.bloodaura.ui.auraSelectable
import com.bloodaura.ui.primaryColor
import java.util.Locale
import kotlin.math.roundToInt

enum class SettingsPage(val label: String, val icon: ImageVector) {
    DISPLAY("Display", AuraIcons.Sun),
    SOUND("Sound", AuraIcons.Volume),
    SPACE("Your space", AuraIcons.Layout),
    LOOK("Look", AuraIcons.Palette),
    CONTROL("Hands and puck", AuraIcons.Hand),
    VOICE("Voice and account", AuraIcons.Mic),
}

/**
 * Account and voice settings from the voice module. It decides where the
 * shell's own speed and caption controls sit among them.
 */
typealias VoicePanel = @Composable (howItTalks: @Composable () -> Unit) -> Unit

/** Settings use the shared command bus. Deletion requires a separate local confirmation. */
@Composable
fun SettingsSheet(
    state: AuraWorkspaceState,
    page: SettingsPage,
    onPage: (SettingsPage) -> Unit,
    onCommand: (AuraCommand) -> Unit,
    onDismiss: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    voicePanel: VoicePanel? = null,
    onDeleteSpace: (String) -> Unit,
) {
    Row(modifier.fillMaxSize().testTag("settings")) {
        Column(
            Modifier.width(248.dp).fillMaxHeight().background(AuraPalette.Raised).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                "Settings",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 12.dp).semantics { heading() },
            )
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SettingsPage.entries.forEach { NavRow(it, it == page) { onPage(it) } }
            }
            Spacer(Modifier.size(12.dp))
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).auraClickable(onClick = onExit).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AuraIcons.Exit, contentDescription = null, tint = AuraPalette.TextSecondary, modifier = Modifier.size(22.dp))
                Text("Exit Blood Aura", style = MaterialTheme.typography.titleSmall, color = AuraPalette.TextSecondary)
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 28.dp, end = 16.dp, top = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(page.label, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { heading() })
                AuraIconButton(AuraIcons.Close, "Close", onDismiss)
            }
            // A fresh scroll position for each page.
            key(page) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 28.dp, end = 28.dp, top = 12.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(28.dp),
                ) {
                    when (page) {
                        SettingsPage.DISPLAY -> DisplayPage(state, onCommand)
                        SettingsPage.SOUND -> SoundPage(state, onCommand)
                        SettingsPage.SPACE -> SpacePage(state, onCommand, onDeleteSpace)
                        SettingsPage.LOOK -> LookPage(state, onCommand)
                        SettingsPage.CONTROL -> ControlPage(state, onCommand)
                        SettingsPage.VOICE -> VoicePage(state, onCommand, voicePanel)
                    }
                }
            }
        }
    }
}

@Composable
private fun NavRow(page: SettingsPage, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .auraSelectable(selected, role = Role.Tab, onClick = onClick)
            .background(if (selected) AuraPalette.Line else Color.Transparent)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(page.icon, contentDescription = null, tint = if (selected) Aura.colors.primary else AuraPalette.TextSecondary, modifier = Modifier.size(22.dp))
        Text(
            page.label,
            style = MaterialTheme.typography.titleSmall,
            color = if (selected) AuraPalette.TextPrimary else AuraPalette.TextSecondary,
        )
    }
}

@Composable
private fun ColumnScope.DisplayPage(state: AuraWorkspaceState, send: (AuraCommand) -> Unit) {
    val hardware = state.hardware
    AuraSection("Brightness") {
        AuraSlider(
            "Brightness", hardware.brightnessPercent.toFloat(), 5f..100f, { "${it.roundToInt()}%" },
            { send(SetDisplayBrightnessCommand(it.roundToInt())) }, Modifier.fillMaxWidth(), AuraIcons.Sun, showLabel = false,
        )
    }
    AuraSection("Lens tint", detail = "How much of the room you see through the glasses.") {
        AuraSegmented(
            (0..5).toList(), hardware.dimmingLevel, ::dimmingName, { send(SetElectrochromicDimmingCommand(level = it)) }, Modifier.fillMaxWidth(),
        )
        AuraSwitchRow(
            "Match the room", hardware.autoDimming, { send(SetElectrochromicDimmingCommand(auto = it)) },
            detail = "Tints darker in bright light and clears in the dark.",
        )
    }
    AuraSection("Refresh rate", detail = "Higher is smoother. Lower saves battery.") {
        AuraSegmented(listOf(72, 90, 120), hardware.refreshRateHz, { "$it Hz" }, { send(SetRefreshRateCommand(it)) }, Modifier.fillMaxWidth())
    }
}

@Composable
private fun ColumnScope.SoundPage(state: AuraWorkspaceState, send: (AuraCommand) -> Unit) {
    val audio = state.audio
    AuraSection("Volume") {
        AuraSlider(
            "Volume", audio.volumePercent.toFloat(), 0f..100f, { "${it.roundToInt()}%" },
            { send(AudioControlCommand(volumePercent = it.roundToInt())) }, Modifier.fillMaxWidth(), AuraIcons.Volume, showLabel = false,
        )
        AuraSwitchRow("Mute", audio.muted, { send(AudioControlCommand(mute = it)) })
    }
    AuraSection("Sound profile") {
        AuraSegmented(
            AudioEqPreset.entries, audio.eqPreset, AudioEqPreset::label, { send(AudioControlCommand(eqPreset = it)) }, Modifier.fillMaxWidth(),
        )
    }
    AuraSwitchRow(
        "Sound comes from each window", audio.spatialAnchorAudio, { send(AudioControlCommand(spatialAnchorAudio = it)) },
        detail = "A video on your left is heard on your left.",
    )
}

@Composable
private fun ColumnScope.SpacePage(
    state: AuraWorkspaceState,
    send: (AuraCommand) -> Unit,
    onDeleteSpace: (String) -> Unit,
) {
    AuraSection("Arrangement") {
        WorkspaceLayout.entries.chunked(3).forEach { row ->
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { layout ->
                    LayoutCard(layout, layout == state.layout, Modifier.weight(1f)) { send(ArrangeWorkspaceCommand(layout)) }
                }
            }
        }
        AuraSlider(
            "Distance", state.layoutRadiusMeters, 1f..4.5f, { String.format(Locale.getDefault(), "%.1f m", it) },
            { send(ArrangeWorkspaceCommand(state.layout, radiusMeters = it, curvatureDeg = state.layoutCurvatureDeg)) }, Modifier.fillMaxWidth(), labelWidth = 80.dp,
        )
        AuraSlider(
            "Curve", state.layoutCurvatureDeg, 0f..60f, { "${it.roundToInt()}°" },
            { send(ArrangeWorkspaceCommand(state.layout, radiusMeters = state.layoutRadiusMeters, curvatureDeg = it)) }, Modifier.fillMaxWidth(), labelWidth = 80.dp,
        )
        AuraButton("Bring everything in front of me", { send(RecenterSpaceCommand()) }, icon = AuraIcons.Recenter)
    }
    SavedSpaces(
        state.snapshotNames,
        save = { send(SaveWorkspaceSnapshotCommand(it)) },
        open = { send(LoadWorkspaceSnapshotCommand(it)) },
        delete = onDeleteSpace,
    )
}

private data class SpaceConfirmation(val name: String, val action: Action) {
    enum class Action { REPLACE, DELETE }
}

@Composable
private fun SavedSpaces(
    names: List<String>,
    save: (String) -> Unit,
    open: (String) -> Unit,
    delete: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var pending by remember(names) { mutableStateOf<SpaceConfirmation?>(null) }
    val focus = LocalFocusManager.current
    val cancel = { pending = null }
    BackHandler(enabled = pending != null, onBack = cancel)

    val requestSave = {
        val clean = name.trim()
        if (clean.isNotEmpty()) {
            focus.clearFocus()
            if (names.any { it.equals(clean, ignoreCase = true) }) {
                pending = SpaceConfirmation(clean, SpaceConfirmation.Action.REPLACE)
            } else {
                pending = null
                save(clean)
                name = ""
            }
        }
    }
    AuraSection("Saved spaces", detail = "Keep the open windows, their places and your settings to come back to.") {
        val change = pending
        if (change?.action == SpaceConfirmation.Action.REPLACE) {
            ConfirmSpaceChange("Replace “${change.name}” with this layout?", "Replace", cancel) {
                pending = null
                save(change.name)
                name = ""
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                AuraTextField(
                    name, { name = it }, "Name this space", Modifier.weight(1f), AuraIcons.Bookmark,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { requestSave() }),
                )
                AuraButton("Save", requestSave, style = AuraButtonStyle.PRIMARY, enabled = name.isNotBlank())
            }
        }
        names.forEach { saved ->
            if (change?.action == SpaceConfirmation.Action.DELETE && change.name == saved) {
                ConfirmSpaceChange("Delete “$saved”? Open windows will stay in place.", "Delete", cancel) {
                    pending = null
                    delete(saved)
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().clip(AuraTileShape).background(AuraPalette.Raised)
                        .padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(saved, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    AuraButton("Open", { open(saved) }, Modifier.semantics { contentDescription = "Open $saved" })
                    AuraIconButton(AuraIcons.Trash, "Delete $saved", {
                        focus.clearFocus()
                        pending = SpaceConfirmation(saved, SpaceConfirmation.Action.DELETE)
                    })
                }
            }
        }
    }
}

@Composable
private fun ConfirmSpaceChange(question: String, action: String, cancel: () -> Unit, confirm: () -> Unit) {
    val prompt = remember { BringIntoViewRequester() }
    val safeChoice = remember { FocusRequester() }
    LaunchedEffect(question) {
        safeChoice.requestFocus()
        prompt.bringIntoView()
    }
    Column(
        Modifier.fillMaxWidth().bringIntoViewRequester(prompt).clip(AuraTileShape)
            .background(AuraPalette.Raised).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(question, style = MaterialTheme.typography.titleMedium)
        Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AuraButton(action, confirm)
            AuraButton("Cancel", cancel, Modifier.focusRequester(safeChoice), style = AuraButtonStyle.PRIMARY)
        }
    }
}

@Composable
private fun LayoutCard(layout: WorkspaceLayout, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val primary = Aura.colors.primary
    Column(
        modifier
            .auraSelectable(selected, AuraTileShape, onClick = onClick)
            .background(AuraPalette.Raised)
            .border(2.dp, if (selected) primary else Color.Transparent, AuraTileShape)
            .padding(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Canvas(Modifier.size(width = 92.dp, height = 44.dp)) {
            // x, y, width, height of each panel; the first is the main one.
            val panels = when (layout) {
                WorkspaceLayout.PANORAMIC_ARC -> listOf(.34f, .1f, .32f, .8f, .02f, .2f, .26f, .6f, .72f, .2f, .26f, .6f)
                WorkspaceLayout.CINEMA_HERO -> listOf(.12f, 0f, .76f, .74f, .28f, .84f, .2f, .16f, .52f, .84f, .2f, .16f)
                WorkspaceLayout.TIERED_WALL -> listOf(.35f, .52f, .3f, .44f, .03f, .52f, .28f, .44f, .69f, .52f, .28f, .44f, .03f, 0f, .28f, .42f, .35f, 0f, .3f, .42f, .69f, 0f, .28f, .42f)
                WorkspaceLayout.CAROUSEL_RING -> listOf(.36f, .3f, .28f, .66f, .1f, .16f, .2f, .5f, .7f, .16f, .2f, .5f, .32f, 0f, .14f, .22f, .54f, 0f, .14f, .22f)
                WorkspaceLayout.GAMING_COCKPIT -> listOf(.2f, 0f, .6f, .7f, 0f, .5f, .17f, .46f, .83f, .5f, .17f, .46f)
                WorkspaceLayout.STACKED_FOCUS -> listOf(.24f, .2f, .52f, .8f, .3f, .1f, .4f, .06f, .36f, 0f, .28f, .06f)
            }.chunked(4)
            panels.forEachIndexed { index, (x, y, w, h) ->
                drawRoundRect(
                    if (index == 0) primary else AuraPalette.TextMuted,
                    Offset(x * size.width, y * size.height), Size(w * size.width, h * size.height), CornerRadius(3.dp.toPx()),
                )
            }
        }
        Text(layout.label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ColumnScope.LookPage(state: AuraWorkspaceState, send: (AuraCommand) -> Unit) {
    AuraSection("Color") {
        Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ThemePresetId.entries.forEach { id ->
                val preset = remember(id) { AuraThemePreset(id) }
                val selected = state.theme.id == id
                Column(
                    Modifier
                        .weight(1f)
                        .auraSelectable(selected, AuraTileShape) { send(CustomizeThemeCommand(preset = id)) }
                        .background(AuraPalette.Raised)
                        .border(2.dp, if (selected) preset.primaryColor() else Color.Transparent, AuraTileShape)
                        .padding(vertical = 16.dp, horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy((-10).dp)) {
                        Box(Modifier.size(34.dp).clip(CircleShape).background(preset.accentColor()))
                        Box(Modifier.size(34.dp).clip(CircleShape).background(preset.primaryColor()))
                    }
                    Text(id.label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    AuraSection("Panels") {
        AuraSlider(
            "Edge glow", state.theme.borderGlow, 0f..1f, { "${(it * 100).roundToInt()}%" },
            { send(CustomizeThemeCommand(borderGlow = it)) }, Modifier.fillMaxWidth(), labelWidth = 80.dp,
        )
        AuraSlider(
            "Panel tint", state.theme.panelOpacity, 0.4f..1f, { "${(it * 100).roundToInt()}%" },
            { send(CustomizeThemeCommand(panelOpacity = it)) }, Modifier.fillMaxWidth(), labelWidth = 80.dp,
        )
    }
}

@Composable
private fun ColumnScope.ControlPage(state: AuraWorkspaceState, send: (AuraCommand) -> Unit) {
    val input = state.input
    AuraSwitchRow(
        "Show hand rays", input.raysVisible, { send(ToggleHandRaysCommand(raysVisible = it)) },
        detail = "Highlight where each hand points on the XR panel.",
    )
    AuraSection("Palm menu", detail = "Turn this palm toward you to open the quick wheel.") {
        AuraSegmented(
            PalmMenuHand.entries, input.palmMenuHand,
            {
                when (it) {
                    PalmMenuHand.LEFT -> "Left hand"
                    PalmMenuHand.RIGHT -> "Right hand"
                    PalmMenuHand.BOTH -> "Either hand"
                }
            },
            { send(ToggleHandRaysCommand(palmMenuHand = it)) }, Modifier.fillMaxWidth(),
        )
    }
    AuraSection("Puck touchpad") {
        AuraSegmented(
            PuckTouchpadMode.entries, input.puckTouchpadMode, PuckTouchpadMode::label,
            { send(ToggleHandRaysCommand(puckTouchpadMode = it)) }, Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun VoicePage(state: AuraWorkspaceState, send: (AuraCommand) -> Unit, panel: VoicePanel?) {
    val howItTalks = @Composable {
        AuraSection("How it talks") {
            AuraSlider(
                "Speed", state.voice.speechRate, 0.75f..1.5f, { String.format(Locale.getDefault(), "%.2f×", it) },
                { send(SetVoicePersonaCommand(speechRate = it)) }, Modifier.fillMaxWidth(),
            )
            AuraSwitchRow(
                "Captions", state.voice.spatialCaptions, { send(SetVoicePersonaCommand(spatialCaptions = it)) },
                detail = "Shows what you said and what it answers.",
            )
        }
    }
    if (panel != null) panel(howItTalks) else howItTalks()
}
