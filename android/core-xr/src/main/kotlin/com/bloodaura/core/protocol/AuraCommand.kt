package com.bloodaura.core.protocol

import kotlinx.serialization.Serializable

/**
 * Sealed command model covering all 24 commands in
 * `shared/protocol/aura_commands.json`.
 *
 * Every command is a `@Serializable` data class whose property names match the
 * protocol's parameter keys exactly (camelCase, e.g. `windowId`, `radiusMeters`).
 * Use [AuraProtocolCodec] to translate `{ "name": ..., "parameters": ... }`
 * envelopes (e.g. OpenAI tool calls) to and from these types.
 */
sealed interface AuraCommand {
    /** Protocol command name, e.g. `open_app`. */
    val name: String
}

// ── Windows ──────────────────────────────────────────────────────────────────

/** 1. `open_app` */
@Serializable
data class OpenAppCommand(
    val target: String,
    val kind: WindowKind? = null,
    val slot: WindowSlot = WindowSlot.AUTO,
    val widthMeters: Float? = null,
    val aspectRatio: Float? = null,
    val curveDeg: Float? = null,
) : AuraCommand {
    override val name: String get() = "open_app"
}

/** 2. `close_app` */
@Serializable
data class CloseAppCommand(
    val windowId: String? = null,
    val titleMatch: String? = null,
    val closeAll: Boolean = false,
) : AuraCommand {
    override val name: String get() = "close_app"
}

/** 3. `focus_window` */
@Serializable
data class FocusWindowCommand(
    val windowId: String? = null,
    val titleMatch: String? = null,
) : AuraCommand {
    override val name: String get() = "focus_window"
}

// ── Layout ───────────────────────────────────────────────────────────────────

/** 4. `arrange_workspace` */
@Serializable
data class ArrangeWorkspaceCommand(
    val layout: WorkspaceLayout,
    val radiusMeters: Float? = null,
    val curvatureDeg: Float? = null,
) : AuraCommand {
    override val name: String get() = "arrange_workspace"
}

/** 5. `move_resize_window` */
@Serializable
data class MoveResizeWindowCommand(
    val windowId: String,
    val x: Float? = null,
    val y: Float? = null,
    val z: Float? = null,
    val scale: Float? = null,
    val curveDeg: Float? = null,
) : AuraCommand {
    override val name: String get() = "move_resize_window"
}

/** 6. `pin_window` */
@Serializable
data class PinWindowCommand(
    val windowId: String,
    val anchorMode: AnchorMode,
) : AuraCommand {
    override val name: String get() = "pin_window"
}

// ── Workspace ────────────────────────────────────────────────────────────────

/** 7. `switch_mode` */
@Serializable
data class SwitchModeCommand(
    val mode: AuraMode,
) : AuraCommand {
    override val name: String get() = "switch_mode"
}

/** 8. `set_electrochromic_dimming` */
@Serializable
data class SetElectrochromicDimmingCommand(
    val level: Int? = null,
    val auto: Boolean? = null,
) : AuraCommand {
    override val name: String get() = "set_electrochromic_dimming"
}

// ── Hardware ─────────────────────────────────────────────────────────────────

/** 9. `set_refresh_rate` */
@Serializable
data class SetRefreshRateCommand(
    val hz: Int,
) : AuraCommand {
    override val name: String get() = "set_refresh_rate"
}

/** 10. `set_display_brightness` */
@Serializable
data class SetDisplayBrightnessCommand(
    val percent: Int,
) : AuraCommand {
    override val name: String get() = "set_display_brightness"
}

// ── Media ────────────────────────────────────────────────────────────────────

/** 11. `media_control` */
@Serializable
data class MediaControlCommand(
    val action: MediaAction,
    val seconds: Float? = null,
) : AuraCommand {
    override val name: String get() = "media_control"
}

/** 12. `audio_control` */
@Serializable
data class AudioControlCommand(
    val volumePercent: Int? = null,
    val mute: Boolean? = null,
    val eqPreset: AudioEqPreset? = null,
    val spatialAnchorAudio: Boolean? = null,
) : AuraCommand {
    override val name: String get() = "audio_control"
}

// ── Blood XR ─────────────────────────────────────────────────────────────────

/** 13. `launch_blood_xr_world` */
@Serializable
data class LaunchBloodXrWorldCommand(
    val worldId: String,
    val immersive: Boolean = false,
) : AuraCommand {
    override val name: String get() = "launch_blood_xr_world"
}

/** 14. `mutate_xr_scene` */
@Serializable
data class MutateXrSceneCommand(
    val accentColorHex: String? = null,
    val gridIntensity: Float? = null,
    val ambientParticles: Boolean? = null,
    val backdrop: XrBackdrop? = null,
) : AuraCommand {
    override val name: String get() = "mutate_xr_scene"
}

// ── Gaming ───────────────────────────────────────────────────────────────────

/** 15. `gaming_profile` */
@Serializable
data class GamingProfileCommand(
    val dpInEnabled: Boolean? = null,
    val lowLatencyMode: Boolean? = null,
    val fpsOverlay: Boolean? = null,
    val crosshairHud: Boolean? = null,
) : AuraCommand {
    override val name: String get() = "gaming_profile"
}

// ── Voice ────────────────────────────────────────────────────────────────────

/** 16. `set_voice_persona` */
@Serializable
data class SetVoicePersonaCommand(
    val voiceId: String? = null,
    val language: String? = null,
    val speechRate: Float? = null,
    val spatialCaptions: Boolean? = null,
) : AuraCommand {
    override val name: String get() = "set_voice_persona"
}

/** 17. `start_voice_clone` */
@Serializable
data class StartVoiceCloneCommand(
    val voiceName: String,
    val language: String? = null,
) : AuraCommand {
    override val name: String get() = "start_voice_clone"
}

// ── Snapshots ────────────────────────────────────────────────────────────────

/** 18. `save_workspace_snapshot` */
@Serializable
data class SaveWorkspaceSnapshotCommand(
    @kotlinx.serialization.SerialName("name")
    val snapshotName: String,
) : AuraCommand {
    override val name: String get() = "save_workspace_snapshot"
}

/** 19. `load_workspace_snapshot` */
@Serializable
data class LoadWorkspaceSnapshotCommand(
    @kotlinx.serialization.SerialName("name")
    val snapshotName: String,
) : AuraCommand {
    override val name: String get() = "load_workspace_snapshot"
}

/** 20. `recenter_space` */
@Serializable
data class RecenterSpaceCommand(
    val includePinned: Boolean = false,
) : AuraCommand {
    override val name: String get() = "recenter_space"
}

// ── Input ────────────────────────────────────────────────────────────────────

/** 21. `toggle_hand_rays` */
@Serializable
data class ToggleHandRaysCommand(
    val raysVisible: Boolean? = null,
    val palmMenuHand: PalmMenuHand? = null,
    val puckTouchpadMode: PuckTouchpadMode? = null,
) : AuraCommand {
    override val name: String get() = "toggle_hand_rays"
}

// ── UI ───────────────────────────────────────────────────────────────────────

/** 22. `customize_theme` */
@Serializable
data class CustomizeThemeCommand(
    val preset: ThemePresetId? = null,
    val borderGlow: Float? = null,
    val panelOpacity: Float? = null,
) : AuraCommand {
    override val name: String get() = "customize_theme"
}

/** 23. `list_open_windows` */
@Serializable
data object ListOpenWindowsCommand : AuraCommand {
    override val name: String get() = "list_open_windows"
}

/** 24. `capture_spatial_moment` */
@Serializable
data class CaptureSpatialMomentCommand(
    val kind: CaptureKind,
) : AuraCommand {
    override val name: String get() = "capture_spatial_moment"
}

/** The ordered list of all 24 protocol command names. */
object AuraCommandCatalog {
    val NAMES: List<String> = listOf(
        "open_app",
        "close_app",
        "focus_window",
        "arrange_workspace",
        "move_resize_window",
        "pin_window",
        "switch_mode",
        "set_electrochromic_dimming",
        "set_refresh_rate",
        "set_display_brightness",
        "media_control",
        "audio_control",
        "launch_blood_xr_world",
        "mutate_xr_scene",
        "gaming_profile",
        "set_voice_persona",
        "start_voice_clone",
        "save_workspace_snapshot",
        "load_workspace_snapshot",
        "recenter_space",
        "toggle_hand_rays",
        "customize_theme",
        "list_open_windows",
        "capture_spatial_moment",
    )

    val MODES: List<AuraMode> = AuraMode.entries

    val LAYOUTS: List<WorkspaceLayout> = WorkspaceLayout.entries

    const val SCHEMA_VERSION: String = "1.0.0"
}
