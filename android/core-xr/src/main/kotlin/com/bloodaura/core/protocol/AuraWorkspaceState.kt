package com.bloodaura.core.protocol

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Pose of a spatial panel in Blood Aura's canonical coordinate system:
 *
 *  - `+X` = right, `+Y` = up, `+Z` = forward (meters), origin at the user's head.
 *  - `yawDeg` > 0 turns a panel to the user's right; `pitchDeg` > 0 tilts it up.
 *  - A panel at spherical `(yaw = a, elevation = e)` that faces the user has
 *    `yawDeg = a` and `pitchDeg = -e`.
 *
 * SceneCore/OpenXR mapping: `openXrPosition = (-x, y, -z)`.
 */
@Serializable
data class SpatialPose(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 2.1f,
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val scale: Float = 1f,
    val widthMeters: Float = 0.68f,
    val aspectRatio: Float = 1.6f,
    val curveDeg: Float = 24f,
) {
    /** Physical height derived from the display width and aspect ratio. */
    val heightMeters: Float get() = widthMeters / aspectRatio.coerceAtLeast(0.1f)

    val effectiveWidthMeters: Float get() = widthMeters * scale

    val effectiveHeightMeters: Float get() = heightMeters * scale

    /** Radial distance from the user's head to the panel center. */
    val distanceMeters: Float get() = sqrt(x * x + y * y + z * z)

    val horizontalDistanceMeters: Float get() = hypot(x, z)

    /** Yaw of the panel center as seen from the user (degrees, + = right). */
    val azimuthDeg: Float get() = Math.toDegrees(atan2(x.toDouble(), z.toDouble())).toFloat()

    /** Elevation of the panel center as seen from the user (degrees, + = up). */
    val elevationDeg: Float get() = Math.toDegrees(atan2(y.toDouble(), horizontalDistanceMeters.toDouble())).toFloat()

    /** True when the panel sits in front of the user. */
    val isInFront: Boolean get() = z > 0.05f

    companion object {
        /**
         * Build a panel pose from spherical coordinates that faces the user.
         * [yawDeg] positive = right, [elevationDeg] positive = up.
         */
        fun fromSpherical(
            yawDeg: Float,
            elevationDeg: Float,
            radiusMeters: Float,
            widthMeters: Float = 0.68f,
            aspectRatio: Float = 1.6f,
            curveDeg: Float = 24f,
            scale: Float = 1f,
        ): SpatialPose {
            val yawRad = Math.toRadians(yawDeg.toDouble())
            val elevRad = Math.toRadians(elevationDeg.toDouble())
            val cosElev = kotlin.math.cos(elevRad)
            val x = (radiusMeters * cosElev * kotlin.math.sin(yawRad)).toFloat()
            val y = (radiusMeters * kotlin.math.sin(elevRad)).toFloat()
            val z = (radiusMeters * cosElev * kotlin.math.cos(yawRad)).toFloat()
            return SpatialPose(
                x = x,
                y = y,
                z = z,
                yawDeg = yawDeg,
                pitchDeg = -elevationDeg,
                scale = scale,
                widthMeters = widthMeters,
                aspectRatio = aspectRatio,
                curveDeg = curveDeg,
            )
        }
    }
}

/** LOD / thermal power state of a spatial panel. */
@Serializable
enum class WindowLod(val label: String) {
    FULL("Full"),
    REDUCED("Reduced"),
    HIBERNATED("Hibernated"),
    ;

    companion object {
        fun fromWire(raw: String?): WindowLod =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: FULL
    }
}

@Serializable
data class SpatialWindow(
    val id: String,
    val title: String,
    val kind: WindowKind,
    val target: String,
    val pose: SpatialPose = SpatialPose(),
    val anchorMode: AnchorMode = AnchorMode.WORLD_6DOF,
    val pinned: Boolean = false,
    val minimized: Boolean = false,
    val focused: Boolean = false,
    val audioFocus: Boolean = false,
    val lod: WindowLod = WindowLod.FULL,
    val opacity: Float = 1f,
    val worldId: String? = null,
    val immersive: Boolean = false,
    val slotLabel: String = "auto",
    val createdAtMillis: Long = 0L,
    val lastFocusedAtMillis: Long = 0L,
) {
    /** Windows hibernated off-FOV stop rendering and freeze their app process. */
    val hibernated: Boolean get() = lod == WindowLod.HIBERNATED

    val isResident: Boolean get() = lod != WindowLod.HIBERNATED

    val refreshCapHz: Int
        get() = when (lod) {
            WindowLod.FULL -> 120
            WindowLod.REDUCED -> 60
            WindowLod.HIBERNATED -> 0
        }

    fun facesUser(): SpatialWindow {
        val yaw = Math.toDegrees(atan2(pose.x.toDouble(), pose.z.toDouble())).toFloat()
        val horiz = pose.horizontalDistanceMeters
        val pitch = -Math.toDegrees(atan2(pose.y.toDouble(), horiz.toDouble())).toFloat()
        return copy(pose = pose.copy(yawDeg = yaw, pitchDeg = pitch))
    }
}

@Serializable
data class AuraHardwareState(
    val dimmingLevel: Int = 2,
    val autoDimming: Boolean = false,
    val refreshRateHz: Int = 90,
    val brightnessPercent: Int = 80,
    val ambientLux: Float? = null,
    val dpInConnected: Boolean = false,
    val dpInSourceName: String? = null,
    val dpInLatencyMs: Float = 8f,
) {
    val dimmingLabel: String
        get() = when (dimmingLevel.coerceIn(0, 5)) {
            0 -> "Clear Passthrough"
            1 -> "Light Tint"
            2 -> "Command Center"
            3 -> "Focus"
            4 -> "Gaming"
            else -> "Cinema Blackout"
        }
}

@Serializable
data class AuraMediaState(
    val isPlaying: Boolean = false,
    val positionSec: Double = 0.0,
    val subtitlesEnabled: Boolean = true,
    val ambientGlowEnabled: Boolean = true,
    val lastAction: String? = null,
    val nowPlayingTitle: String? = null,
    val queueIndex: Int = 0,
)

@Serializable
data class AuraAudioState(
    val volumePercent: Int = 70,
    val muted: Boolean = false,
    val eqPreset: AudioEqPreset = AudioEqPreset.BOSE_SPATIAL,
    val spatialAnchorAudio: Boolean = true,
)

@Serializable
data class AuraXrSceneState(
    val accentColorHex: String = "#FF3B5C",
    val gridIntensity: Float = 0.35f,
    val ambientParticles: Boolean = true,
    val backdrop: XrBackdrop = XrBackdrop.PASSTHROUGH_CLEAR,
)

@Serializable
data class AuraVoiceSettings(
    val voiceId: String = "amelia",
    val language: String = "en",
    val speechRate: Float = 1.0f,
    val spatialCaptions: Boolean = true,
)

@Serializable
data class VoiceCloneSession(
    val voiceName: String,
    val language: String = "en",
    val durationSeconds: Int = 6,
    val startedAtMillis: Long = 0L,
)

@Serializable
data class AuraGamingState(
    val dpInEnabled: Boolean = false,
    val lowLatencyMode: Boolean = false,
    val fpsOverlay: Boolean = true,
    val crosshairHud: Boolean = false,
)

@Serializable
data class AuraInputPreferences(
    val raysVisible: Boolean = true,
    val palmMenuHand: PalmMenuHand = PalmMenuHand.LEFT,
    val puckTouchpadMode: PuckTouchpadMode = PuckTouchpadMode.TRACKPAD,
)

@Serializable
data class SpatialCapture(
    val id: String,
    val kind: CaptureKind,
    val timestampMillis: Long,
    val cameraPrivacyLed: Boolean = true,
    val includedWindowIds: List<String> = emptyList(),
    val path: String? = null,
)

/** Additive-optics theme preset with chrome glow + glass opacity tuning. */
@Serializable
data class AuraThemePreset(
    val id: ThemePresetId = ThemePresetId.BLOOD_CRIMSON,
    val borderGlow: Float = 0.85f,
    val panelOpacity: Float = 0.72f,
) {
    val label: String get() = id.label

    val primaryHex: String get() = id.primaryHex

    val accentHex: String get() = id.accentHex

    /** Unsigned ARGB value of the primary rim color (`0xFFRRGGBB`). */
    val primaryArgb: Long get() = hexToArgb(id.primaryHex)

    /** Unsigned ARGB value of the secondary/accent color (`0xFFRRGGBB`). */
    val accentArgb: Long get() = hexToArgb(id.accentHex)

    companion object {
        val DEFAULT: AuraThemePreset = AuraThemePreset()

        fun forPreset(
            id: ThemePresetId,
            borderGlow: Float = 0.85f,
            panelOpacity: Float = 0.72f,
        ): AuraThemePreset = AuraThemePreset(
            id = id,
            borderGlow = borderGlow.coerceIn(0f, 1f),
            panelOpacity = panelOpacity.coerceIn(0.4f, 1f),
        )

        fun hexToArgb(hex: String): Long {
            val clean = hex.trim().removePrefix("#")
            val rgb = clean.toLongOrNull(16) ?: 0xFF3B5C
            return 0xFF000000L or (rgb and 0xFFFFFFL)
        }

        fun isValidHex(hex: String): Boolean {
            val clean = hex.trim().removePrefix("#")
            return clean.length == 6 && clean.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
        }
    }
}

/**
 * Full observable workspace state emitted by [AuraCommandBus.state].
 * This is also the payload serialized into `AuraCommandResult.stateJson` and
 * saved inside workspace snapshots.
 */
@Serializable
data class AuraWorkspaceState(
    val mode: AuraMode = AuraMode.COMMAND_CENTER,
    val layout: WorkspaceLayout = WorkspaceLayout.PANORAMIC_ARC,
    val layoutRadiusMeters: Float = 2.1f,
    val layoutCurvatureDeg: Float = 24f,
    val windows: List<SpatialWindow> = emptyList(),
    val focusedWindowId: String? = null,
    val theme: AuraThemePreset = AuraThemePreset(),
    val hardware: AuraHardwareState = AuraHardwareState(),
    val media: AuraMediaState = AuraMediaState(),
    val audio: AuraAudioState = AuraAudioState(),
    val xrScene: AuraXrSceneState = AuraXrSceneState(),
    val voice: AuraVoiceSettings = AuraVoiceSettings(),
    val voiceClone: VoiceCloneSession? = null,
    val gaming: AuraGamingState = AuraGamingState(),
    val input: AuraInputPreferences = AuraInputPreferences(),
    val activeWorldId: String? = null,
    val lastCapture: SpatialCapture? = null,
    val snapshotNames: List<String> = emptyList(),
    val lastLoadedSnapshot: String? = null,
    val lastRecenterAtMillis: Long? = null,
    val revision: Long = 0L,
) {
    val focusedWindow: SpatialWindow?
        get() = windows.firstOrNull { it.id == focusedWindowId } ?: windows.firstOrNull { it.focused }

    val residentWindowCount: Int get() = windows.count { it.lod != WindowLod.HIBERNATED }

    val hibernatedWindowCount: Int get() = windows.count { it.lod == WindowLod.HIBERNATED }

    val pinnedWindowCount: Int get() = windows.count { it.pinned }

    fun windowById(id: String): SpatialWindow? = windows.firstOrNull { it.id == id }

    /** Recomputes focus flags after any structural change. */
    fun normalizeFocus(): AuraWorkspaceState {
        val targetId = focusedWindowId?.takeIf { id -> windows.any { it.id == id } }
        val normalized = windows.withFocusFlags(targetId)
        if (normalized === windows && targetId == focusedWindowId) return this
        return copy(windows = normalized, focusedWindowId = targetId)
    }
}

/** Share unchanged windows across immutable workspace snapshots and Compose frames. */
fun List<SpatialWindow>.withFocusFlags(focusedId: String?): List<SpatialWindow> {
    var result: MutableList<SpatialWindow>? = null
    forEachIndexed { index, window ->
        val focused = window.id == focusedId
        if (window.focused != focused || window.audioFocus != focused) {
            val updated = result ?: toMutableList().also { result = it }
            updated[index] = window.copy(focused = focused, audioFocus = focused)
        }
    }
    return result ?: this
}
