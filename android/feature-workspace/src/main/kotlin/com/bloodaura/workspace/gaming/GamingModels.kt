package com.bloodaura.workspace.gaming

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.hardware.DpInSource
import com.bloodaura.core.hardware.DpInSourceKind
import com.bloodaura.core.hardware.DpInStreamProfile
import kotlin.math.pow
import kotlin.math.sqrt

/** Keeps numeric tuning inputs finite and inside the supported hardware range. */
internal fun Float.clampFinite(fallback: Float, min: Float, max: Float): Float =
    if (isFinite()) coerceIn(min, max) else fallback

// ── Console / DP-In device profiles ────────────────────────────────────────

/**
 * Known USB-C DP Alt Mode sources and built-in gaming targets. Each profile
 * carries the resolution/refresh target Blood Aura negotiates when the device
 * is plugged into the puck, plus clean fallbacks for weaker source EDIDs.
 */
enum class ConsoleDeviceProfile(
    val wire: String,
    val label: String,
    val sourceKind: DpInSourceKind?,
    val targetWidth: Int,
    val targetHeight: Int,
    val targetRefreshHz: Int,
    val hdrPreferred: Boolean,
    val fallbackResolutions: List<Pair<Int, Int>>,
) {
    STEAM_DECK_1200P_120(
        wire = "steam_deck_1200p_120",
        label = "Steam Deck",
        sourceKind = DpInSourceKind.HANDHELD,
        targetWidth = 1920,
        targetHeight = 1200,
        targetRefreshHz = 120,
        hdrPreferred = false,
        fallbackResolutions = listOf(1920 to 1200, 1920 to 1080, 1280 to 800, 1280 to 720),
    ),
    PS5_1080P_120(
        wire = "ps5_1080p_120",
        label = "PlayStation 5",
        sourceKind = DpInSourceKind.CONSOLE,
        targetWidth = 1920,
        targetHeight = 1080,
        targetRefreshHz = 120,
        hdrPreferred = true,
        fallbackResolutions = listOf(1920 to 1080, 1280 to 720),
    ),
    XBOX_SERIES_1080P_120(
        wire = "xbox_series_1080p_120",
        label = "Xbox Series X|S",
        sourceKind = DpInSourceKind.CONSOLE,
        targetWidth = 1920,
        targetHeight = 1080,
        targetRefreshHz = 120,
        hdrPreferred = true,
        fallbackResolutions = listOf(1920 to 1080, 1280 to 720),
    ),
    SWITCH_1080P_60(
        wire = "switch_1080p_60",
        label = "Nintendo Switch",
        sourceKind = DpInSourceKind.HANDHELD,
        targetWidth = 1920,
        targetHeight = 1080,
        targetRefreshHz = 60,
        hdrPreferred = false,
        fallbackResolutions = listOf(1920 to 1080, 1280 to 720),
    ),
    MACBOOK_4K_60(
        wire = "macbook_4k_60",
        label = "MacBook",
        sourceKind = DpInSourceKind.PC,
        targetWidth = 3840,
        targetHeight = 2160,
        targetRefreshHz = 60,
        hdrPreferred = true,
        fallbackResolutions = listOf(3840 to 2160, 2560 to 1440, 1920 to 1200, 1920 to 1080, 1280 to 720),
    ),
    CLOUD_STREAMING(
        wire = "cloud_streaming",
        label = "Cloud Streaming",
        sourceKind = null,
        targetWidth = 1920,
        targetHeight = 1080,
        targetRefreshHz = 120,
        hdrPreferred = false,
        fallbackResolutions = listOf(1920 to 1080, 1280 to 720),
    ),
    NATIVE_BLOOD_XR(
        wire = "native_blood_xr",
        label = "Blood XR Native",
        sourceKind = null,
        targetWidth = 1920,
        targetHeight = 1200,
        targetRefreshHz = 120,
        hdrPreferred = false,
        fallbackResolutions = listOf(1920 to 1200, 1920 to 1080),
    ),
    ;

    val isPhysicalDpIn: Boolean get() = sourceKind != null

    val resolutionLabel: String get() = "${targetWidth}×${targetHeight}"

    val targetLabel: String get() = "${targetWidth}×${targetHeight} @ ${targetRefreshHz}Hz"

    companion object {
        fun fromWire(raw: String?): ConsoleDeviceProfile? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }

        /**
         * Auto-detects a console/handheld/laptop profile from the USB-C DP-In
         * source name first, then from the source kind and EDID capabilities.
         */
        fun detect(source: DpInSource): ConsoleDeviceProfile {
            val name = source.name.trim().lowercase()
            val byName = when {
                name.contains("steam deck") || name.contains("steamdeck") || name.contains("steamos") -> STEAM_DECK_1200P_120
                name.contains("switch") -> SWITCH_1080P_60
                name.contains("ps5") || name.contains("playstation") || name.contains("ps 5") -> PS5_1080P_120
                name.contains("xbox") || name.contains("series x") || name.contains("series s") -> XBOX_SERIES_1080P_120
                name.contains("macbook") || name.contains("mac book") || name.contains("imac") ||
                    name.contains("mac mini") || name.contains("mac studio") -> MACBOOK_4K_60
                name.contains("rog ally") || name.contains("legion go") || name.contains("handheld") -> STEAM_DECK_1200P_120
                else -> null
            }
            if (byName != null) return byName
            return when (source.kind) {
                DpInSourceKind.HANDHELD -> STEAM_DECK_1200P_120
                DpInSourceKind.CONSOLE -> if (source.maxRefreshHz >= 120) PS5_1080P_120 else SWITCH_1080P_60
                DpInSourceKind.PC -> MACBOOK_4K_60
                DpInSourceKind.PHONE -> CLOUD_STREAMING
                DpInSourceKind.UNKNOWN -> when {
                    source.maxWidth >= 3840 && source.maxHeight >= 2160 -> MACBOOK_4K_60
                    source.maxRefreshHz >= 120 && source.maxWidth >= 1920 && source.maxHeight >= 1200 -> STEAM_DECK_1200P_120
                    source.maxRefreshHz >= 120 -> PS5_1080P_120
                    else -> SWITCH_1080P_60
                }
            }
        }

        fun physicalProfiles(): List<ConsoleDeviceProfile> = entries.filter { it.isPhysicalDpIn }

        fun forSourceKind(kind: DpInSourceKind): ConsoleDeviceProfile? =
            entries.firstOrNull { it.sourceKind == kind && it.targetRefreshHz >= 120 }
                ?: entries.firstOrNull { it.sourceKind == kind }
    }
}

// ── Bluetooth 5.3 gamepads ──────────────────────────────────────────────────

enum class GamepadVendor(
    val wire: String,
    val label: String,
    val matchTokens: List<String>,
    val supportsHaptics: Boolean,
    val supportsGyro: Boolean,
) {
    XBOX(
        wire = "xbox",
        label = "Xbox Wireless",
        matchTokens = listOf("xbox", "x-box", "microsoft"),
        supportsHaptics = true,
        supportsGyro = false,
    ),
    DUALSENSE(
        wire = "dualsense",
        label = "DualSense",
        matchTokens = listOf("dualsense", "dualshock", "ps5", "playstation", "sony", "wireless controller"),
        supportsHaptics = true,
        supportsGyro = true,
    ),
    SWITCH_PRO(
        wire = "switch_pro",
        label = "Switch Pro",
        matchTokens = listOf("switch pro", "pro controller", "nintendo", "joy-con", "joycon"),
        supportsHaptics = true,
        supportsGyro = true,
    ),
    EIGHTBITDO(
        wire = "eightbitdo",
        label = "8BitDo",
        matchTokens = listOf("8bitdo", "8bit do", "sn30", "pro 2", "ultimate"),
        supportsHaptics = false,
        supportsGyro = false,
    ),
    GENERIC_HID(
        wire = "generic_hid",
        label = "Generic HID",
        matchTokens = emptyList(),
        supportsHaptics = false,
        supportsGyro = false,
    ),
    ;

    companion object {
        /** Resolves a Bluetooth HID product name to the closest supported vendor. */
        fun detect(deviceName: String): GamepadVendor {
            val name = deviceName.trim().lowercase()
            if (name.isEmpty()) return GENERIC_HID
            return entries.firstOrNull { vendor ->
                vendor != GENERIC_HID && vendor.matchTokens.any { token -> name.contains(token) }
            } ?: GENERIC_HID
        }
    }
}

enum class GamepadControl(val label: String) {
    A("A"),
    B("B"),
    X("X"),
    Y("Y"),
    LB("LB"),
    RB("RB"),
    LT("LT"),
    RT("RT"),
    BACK("Back"),
    START("Start"),
    LS("L3"),
    RS("R3"),
    DPAD_UP("D-Pad Up"),
    DPAD_DOWN("D-Pad Down"),
    DPAD_LEFT("D-Pad Left"),
    DPAD_RIGHT("D-Pad Right"),
    HOME("Home"),
    SHARE("Share"),
    MIC("Mic"),
}

/** Logical Blood Aura actions that can be bound to a physical gamepad button. */
enum class GamepadAction(val label: String) {
    CONFIRM("Confirm"),
    CANCEL("Cancel"),
    INTERACT("Interact"),
    MENU("Menu"),
    QUICK_HUD("Quick HUD"),
    CROSSHAIR_TOGGLE("Crosshair"),
    SCREENSHOT("Screenshot"),
    VOICE_ASSIST("Voice Assist"),
}

fun defaultGamepadBindings(vendor: GamepadVendor): Map<GamepadAction, GamepadControl> = when (vendor) {
    GamepadVendor.XBOX -> mapOf(
        GamepadAction.CONFIRM to GamepadControl.A,
        GamepadAction.CANCEL to GamepadControl.B,
        GamepadAction.INTERACT to GamepadControl.X,
        GamepadAction.MENU to GamepadControl.START,
        GamepadAction.QUICK_HUD to GamepadControl.BACK,
        GamepadAction.CROSSHAIR_TOGGLE to GamepadControl.DPAD_UP,
        GamepadAction.SCREENSHOT to GamepadControl.SHARE,
        GamepadAction.VOICE_ASSIST to GamepadControl.LS,
    )
    GamepadVendor.DUALSENSE -> mapOf(
        GamepadAction.CONFIRM to GamepadControl.A,
        GamepadAction.CANCEL to GamepadControl.B,
        GamepadAction.INTERACT to GamepadControl.X,
        GamepadAction.MENU to GamepadControl.START,
        GamepadAction.QUICK_HUD to GamepadControl.BACK,
        GamepadAction.CROSSHAIR_TOGGLE to GamepadControl.DPAD_UP,
        GamepadAction.SCREENSHOT to GamepadControl.SHARE,
        GamepadAction.VOICE_ASSIST to GamepadControl.MIC,
    )
    GamepadVendor.SWITCH_PRO -> mapOf(
        GamepadAction.CONFIRM to GamepadControl.B,
        GamepadAction.CANCEL to GamepadControl.A,
        GamepadAction.INTERACT to GamepadControl.Y,
        GamepadAction.MENU to GamepadControl.START,
        GamepadAction.QUICK_HUD to GamepadControl.BACK,
        GamepadAction.CROSSHAIR_TOGGLE to GamepadControl.DPAD_UP,
        GamepadAction.SCREENSHOT to GamepadControl.SHARE,
        GamepadAction.VOICE_ASSIST to GamepadControl.LS,
    )
    GamepadVendor.EIGHTBITDO -> mapOf(
        GamepadAction.CONFIRM to GamepadControl.A,
        GamepadAction.CANCEL to GamepadControl.B,
        GamepadAction.INTERACT to GamepadControl.Y,
        GamepadAction.MENU to GamepadControl.START,
        GamepadAction.QUICK_HUD to GamepadControl.BACK,
        GamepadAction.CROSSHAIR_TOGGLE to GamepadControl.DPAD_UP,
        GamepadAction.SCREENSHOT to GamepadControl.SHARE,
        GamepadAction.VOICE_ASSIST to GamepadControl.LS,
    )
    GamepadVendor.GENERIC_HID -> mapOf(
        GamepadAction.CONFIRM to GamepadControl.A,
        GamepadAction.CANCEL to GamepadControl.B,
        GamepadAction.INTERACT to GamepadControl.X,
        GamepadAction.MENU to GamepadControl.START,
        GamepadAction.QUICK_HUD to GamepadControl.BACK,
        GamepadAction.CROSSHAIR_TOGGLE to GamepadControl.DPAD_UP,
        GamepadAction.SCREENSHOT to GamepadControl.SHARE,
        GamepadAction.VOICE_ASSIST to GamepadControl.LS,
    )
}

/**
 * Per-vendor button mapping plus analog stick deadzone and trigger response
 * tuning for Bluetooth 5.3 gamepads.
 */
data class GamepadButtonMapping(
    val vendor: GamepadVendor = GamepadVendor.GENERIC_HID,
    val bindings: Map<GamepadAction, GamepadControl> = defaultGamepadBindings(vendor),
    val deadzone: Float = DEFAULT_DEADZONE,
    val triggerThreshold: Float = DEFAULT_TRIGGER_THRESHOLD,
    val triggerExponent: Float = DEFAULT_TRIGGER_EXPONENT,
    val invertY: Boolean = false,
) {
    fun buttonFor(action: GamepadAction): GamepadControl =
        bindings[action] ?: defaultGamepadBindings(vendor).getValue(action)

    fun actionFor(control: GamepadControl): GamepadAction? =
        GamepadAction.entries.firstOrNull { buttonFor(it) == control }

    /**
     * Rebinds [action] to [control]. If another action already owns [control],
     * the two bindings are swapped so the map stays one-to-one.
     */
    fun rebind(action: GamepadAction, control: GamepadControl): GamepadButtonMapping {
        val current = buttonFor(action)
        val occupant = actionFor(control)
        val next = bindings.toMutableMap()
        next[action] = control
        if (occupant != null && occupant != action) {
            next[occupant] = current
        }
        return copy(bindings = next)
    }

    fun withDeadzone(value: Float): GamepadButtonMapping =
        copy(deadzone = value.clampFinite(deadzone, MIN_DEADZONE, MAX_DEADZONE))

    fun withTriggerThreshold(value: Float): GamepadButtonMapping =
        copy(triggerThreshold = value.clampFinite(triggerThreshold, MIN_TRIGGER_THRESHOLD, MAX_TRIGGER_THRESHOLD))

    fun withTriggerExponent(value: Float): GamepadButtonMapping =
        copy(triggerExponent = value.clampFinite(triggerExponent, MIN_TRIGGER_EXPONENT, MAX_TRIGGER_EXPONENT))

    fun normalized(): GamepadButtonMapping = copy(
        deadzone = deadzone.clampFinite(DEFAULT_DEADZONE, MIN_DEADZONE, MAX_DEADZONE),
        triggerThreshold = triggerThreshold.clampFinite(DEFAULT_TRIGGER_THRESHOLD, MIN_TRIGGER_THRESHOLD, MAX_TRIGGER_THRESHOLD),
        triggerExponent = triggerExponent.clampFinite(DEFAULT_TRIGGER_EXPONENT, MIN_TRIGGER_EXPONENT, MAX_TRIGGER_EXPONENT),
    )

    /** Radial deadzone with magnitude rescaling so full tilt still reaches 1.0. */
    fun applyDeadzone(rawX: Float, rawY: Float): Pair<Float, Float> {
        val x = rawX.clampFinite(0f, -1f, 1f)
        val y = rawY.clampFinite(0f, -1f, 1f)
        val magnitude = sqrt(x * x + y * y)
        val dz = deadzone.clampFinite(DEFAULT_DEADZONE, 0f, 0.95f)
        if (magnitude <= dz || magnitude <= 0.0001f) return 0f to 0f
        val rescaled = ((magnitude - dz) / (1f - dz)).coerceIn(0f, 1f)
        val scale = rescaled / magnitude
        val outY = if (invertY) -(y * scale) else (y * scale)
        return (x * scale) to outY
    }

    /** Normalized analog trigger value with threshold cut-off and response curve. */
    fun triggerValue(raw: Float): Float {
        val v = raw.clampFinite(0f, 0f, 1f)
        val threshold = triggerThreshold.clampFinite(DEFAULT_TRIGGER_THRESHOLD, MIN_TRIGGER_THRESHOLD, MAX_TRIGGER_THRESHOLD)
        if (v <= threshold) return 0f
        val norm = ((v - threshold) / (1f - threshold)).coerceIn(0f, 1f)
        val exponent = triggerExponent.clampFinite(DEFAULT_TRIGGER_EXPONENT, MIN_TRIGGER_EXPONENT, MAX_TRIGGER_EXPONENT)
        return norm.pow(exponent).coerceIn(0f, 1f)
    }

    companion object {
        const val DEFAULT_DEADZONE: Float = 0.12f
        const val MIN_DEADZONE: Float = 0f
        const val MAX_DEADZONE: Float = 0.45f
        const val DEFAULT_TRIGGER_THRESHOLD: Float = 0.08f
        const val MIN_TRIGGER_THRESHOLD: Float = 0.02f
        const val MAX_TRIGGER_THRESHOLD: Float = 0.5f
        const val DEFAULT_TRIGGER_EXPONENT: Float = 1f
        const val MIN_TRIGGER_EXPONENT: Float = 0.5f
        const val MAX_TRIGGER_EXPONENT: Float = 2f

        fun defaultsFor(vendor: GamepadVendor): Map<GamepadAction, GamepadControl> =
            defaultGamepadBindings(vendor)
    }
}

/** Live Bluetooth gamepad connection, mapping and last-input state. */
data class GamepadState(
    val connected: Boolean = false,
    val vendor: GamepadVendor = GamepadVendor.GENERIC_HID,
    val deviceName: String = "",
    val batteryPercent: Int? = null,
    val mapping: GamepadButtonMapping = GamepadButtonMapping(),
    val activeAction: GamepadAction? = null,
    val lastInputAtMillis: Long? = null,
    val latencyMs: Float = 5f,
) {
    val statusLabel: String
        get() = if (connected) "${vendor.label} · $deviceName" else "No gamepad · BT 5.3"

    val mappingSummary: String
        get() = "Confirm ${mapping.buttonFor(GamepadAction.CONFIRM).label} · " +
            "Cancel ${mapping.buttonFor(GamepadAction.CANCEL).label} · " +
            "HUD ${mapping.buttonFor(GamepadAction.QUICK_HUD).label} · " +
            "Crosshair ${mapping.buttonFor(GamepadAction.CROSSHAIR_TOGGLE).label}"
}

// ── Crosshair HUD ───────────────────────────────────────────────────────────

enum class CrosshairStyle(val wire: String, val label: String) {
    DOT("dot", "Dot"),
    CROSS("cross", "Cross"),
    CHEVRON("chevron", "Chevron"),
    CIRCLE_DOT("circle_dot", "Circle Dot"),
}

/**
 * Additive-optics crosshair overlay settings. Pure black is transparent on the
 * X Prism, so the reticle is luminous RGB at [opacity] with no backdrop.
 */
data class CrosshairConfig(
    val enabled: Boolean = false,
    val style: CrosshairStyle = CrosshairStyle.DOT,
    val colorArgb: Long = NEON_GREEN,
    val thickness: Float = 2f,
    val opacity: Float = 0.9f,
    val size: Float = 16f,
    val gap: Float = 4f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    /** Clamps every field into range and forces an opaque neon RGB color. */
    fun normalized(): CrosshairConfig = copy(
        colorArgb = 0xFF000000L or (colorArgb and 0xFFFFFFL),
        thickness = thickness.clampFinite(2f, MIN_THICKNESS, MAX_THICKNESS),
        opacity = opacity.clampFinite(0.9f, MIN_OPACITY, MAX_OPACITY),
        size = size.clampFinite(16f, MIN_SIZE, MAX_SIZE),
        gap = gap.clampFinite(4f, MIN_GAP, MAX_GAP),
        offsetX = offsetX.clampFinite(0f, MIN_OFFSET, MAX_OFFSET),
        offsetY = offsetY.clampFinite(0f, MIN_OFFSET, MAX_OFFSET),
    )

    val colorHex: String
        get() = "#" + (colorArgb and 0xFFFFFFL).toString(16).uppercase().padStart(6, '0')

    val alpha: Float get() = opacity.coerceIn(0f, 1f)

    companion object {
        const val NEON_GREEN: Long = 0xFF34D399L
        const val NEON_CYAN: Long = 0xFF38BDF8L
        const val NEON_CRIMSON: Long = 0xFFFF3B5CL
        const val NEON_AMBER: Long = 0xFFF5B942L
        const val NEON_VIOLET: Long = 0xFFA78BFAL
        const val NEON_WHITE: Long = 0xFFF8FAFCL

        val NEON_COLORS: List<Long> = listOf(
            NEON_GREEN,
            NEON_CYAN,
            NEON_CRIMSON,
            NEON_AMBER,
            NEON_VIOLET,
            NEON_WHITE,
        )

        const val MIN_THICKNESS: Float = 0.5f
        const val MAX_THICKNESS: Float = 8f
        const val MIN_OPACITY: Float = 0.1f
        const val MAX_OPACITY: Float = 1f
        const val MIN_SIZE: Float = 8f
        const val MAX_SIZE: Float = 64f
        const val MIN_GAP: Float = 0f
        const val MAX_GAP: Float = 24f
        const val MIN_OFFSET: Float = -200f
        const val MAX_OFFSET: Float = 200f

        fun default(): CrosshairConfig = CrosshairConfig()
    }
}

// ── Frame pacing telemetry ──────────────────────────────────────────────────

/** One presented frame sample on the 120 Hz Micro-OLED pipeline. */
data class FramePacingSample(
    val fps: Int,
    val frametimeMs: Float,
    val x1sMtpMs: Float,
    val droppedFrames: Int = 0,
    val thermalHeadroom: Float = 1f,
)

/** Rolling statistics and sparkline series derived from the last 120 samples. */
data class FramePacingStats(
    val sampleCount: Int = 0,
    val currentFps: Int = 0,
    val avgFps: Float = 0f,
    val minFps: Int = 0,
    val maxFps: Int = 0,
    val avgFrametimeMs: Float = 0f,
    val p95FrametimeMs: Float = 0f,
    val p99FrametimeMs: Float = 0f,
    val droppedFrames: Int = 0,
    val dropRatePercent: Float = 0f,
    val x1sMtpMs: Float = 0f,
    val thermalHeadroom: Float = 0f,
    val sparklineFps: List<Float> = emptyList(),
    val sparklineFrametimeMs: List<Float> = emptyList(),
) {
    val hasSamples: Boolean get() = sampleCount > 0

    /** 8.33 ms frame budget for the 120 Hz lock. */
    val frameBudgetMs: Float get() = 1000f / 120f

    val is120HzPaced: Boolean
        get() = sampleCount > 0 && p99FrametimeMs in 0.001f..(frameBudgetMs * 1.1f)

    val thermalLabel: String
        get() = when {
            thermalHeadroom >= 0.6f -> "COOL"
            thermalHeadroom >= 0.3f -> "WARM"
            else -> "HOT"
        }
}

data class HyperGamingState(
    val refreshRateHz: Int = AuraHardwareProfile.MAX_REFRESH_HZ,
    val refreshRateLocked: Boolean = true,
    val dpInConnected: Boolean = false,
    val dpInSource: DpInSource? = null,
    val dpInProfile: DpInStreamProfile? = null,
    val dpInLowLatency: Boolean = true,
    val dpInConnectedAtMillis: Long? = null,
    val activeWindowId: String? = null,
    val consoleProfile: ConsoleDeviceProfile = ConsoleDeviceProfile.NATIVE_BLOOD_XR,
    val autoProfileNegotiation: Boolean = true,
    val lastNegotiationSummary: String = "Blood XR native · 1920×1200 @ 120Hz",
    val frameSamples: List<FramePacingSample> = emptyList(),
    val frameStats: FramePacingStats = FramePacingStats(),
    val gamepad: GamepadState = GamepadState(),
    val crosshair: CrosshairConfig = CrosshairConfig(),
    val companion: CompanionHudState = CompanionHudState(),
    val activeCloudService: CloudGamingService? = null,
    val activeBloodXrGameId: String? = null,
    val lastQuickLaunch: QuickLaunchRequest? = null,
) {
    val is120HzLocked: Boolean
        get() = refreshRateLocked && refreshRateHz == AuraHardwareProfile.MAX_REFRESH_HZ

    val fps: Int get() = frameStats.currentFps

    val p99FrametimeMs: Float get() = frameStats.p99FrametimeMs

    val dpInLatencyMs: Float? get() = dpInProfile?.latencyMs

    val dpInSourceLabel: String get() = dpInSource?.name ?: "No USB-C DP-In signal"

    val dpInStreamLabel: String get() = dpInProfile?.label ?: "No USB-C DP-In signal"

    val activeTargetLabel: String
        get() = when {
            dpInConnected -> consoleProfile.label
            activeCloudService != null -> activeCloudService?.label ?: consoleProfile.label
            activeBloodXrGameId != null ->
                BLOOD_XR_QUICK_GAMES.firstOrNull { it.worldId == activeBloodXrGameId }?.title
                    ?: activeBloodXrGameId
                    ?: consoleProfile.label
            else -> consoleProfile.label
        }
}

// ── Cloud gaming presets ────────────────────────────────────────────────────

enum class CloudGamingService(
    val wire: String,
    val label: String,
    val streamWidth: Int,
    val streamHeight: Int,
    val streamRefreshHz: Int,
    val recommendedBitrateMbps: Int,
    val latencyBudgetMs: Int,
    val accentArgb: Long,
    val packageName: String,
    val launchUrl: String,
) {
    MOONLIGHT(
        wire = "moonlight",
        label = "Moonlight",
        streamWidth = 1920,
        streamHeight = 1080,
        streamRefreshHz = 120,
        recommendedBitrateMbps = 80,
        latencyBudgetMs = 12,
        accentArgb = 0xFF34D399L,
        packageName = "com.limelight",
        launchUrl = "moonlight://stream",
    ),
    XBOX_CLOUD(
        wire = "xbox_cloud",
        label = "Xbox Cloud Gaming",
        streamWidth = 1920,
        streamHeight = 1080,
        streamRefreshHz = 60,
        recommendedBitrateMbps = 35,
        latencyBudgetMs = 25,
        accentArgb = 0xFF34D399L,
        packageName = "com.microsoft.xcloud",
        launchUrl = "https://www.xbox.com/play",
    ),
    GEFORCE_NOW(
        wire = "geforce_now",
        label = "GeForce NOW",
        streamWidth = 1920,
        streamHeight = 1200,
        streamRefreshHz = 120,
        recommendedBitrateMbps = 75,
        latencyBudgetMs = 15,
        accentArgb = 0xFF76B900L,
        packageName = "com.nvidia.geforcenow",
        launchUrl = "https://play.geforcenow.com",
    ),
    STEAM_LINK(
        wire = "steam_link",
        label = "Steam Link",
        streamWidth = 1920,
        streamHeight = 1200,
        streamRefreshHz = 120,
        recommendedBitrateMbps = 100,
        latencyBudgetMs = 8,
        accentArgb = 0xFF38BDF8L,
        packageName = "com.valvesoftware.steamlink",
        launchUrl = "steamlink://connect",
    ),
    PS_REMOTE_PLAY(
        wire = "ps_remote_play",
        label = "PS Remote Play",
        streamWidth = 1920,
        streamHeight = 1080,
        streamRefreshHz = 60,
        recommendedBitrateMbps = 30,
        latencyBudgetMs = 20,
        accentArgb = 0xFF38BDF8L,
        packageName = "com.playstation.psremoteplay",
        launchUrl = "psremoteplay://",
    ),
    ;

    val streamProfile: DpInStreamProfile
        get() = DpInStreamProfile(
            width = streamWidth,
            height = streamHeight,
            refreshHz = streamRefreshHz,
            hdr = false,
            latencyMs = latencyBudgetMs.toFloat(),
        )

    companion object {
        fun fromWire(raw: String?): CloudGamingService? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

// ── Quick launch catalog ────────────────────────────────────────────────────

enum class QuickLaunchKind { CLOUD, BLOOD_XR }

data class QuickLaunchRequest(
    val kind: QuickLaunchKind,
    val id: String,
    val label: String,
    val streamProfile: DpInStreamProfile? = null,
    val worldId: String? = null,
    val immersive: Boolean = false,
)

data class BloodXrQuickGame(
    val worldId: String,
    val title: String,
    val tagline: String,
    val targetWidth: Int = 1920,
    val targetHeight: Int = 1200,
    val targetRefreshHz: Int = 120,
    val targetFps: Int = 120,
    val accentArgb: Long = 0xFFFF3B5CL,
)

val BLOOD_XR_QUICK_GAMES: List<BloodXrQuickGame> = listOf(
    BloodXrQuickGame(
        worldId = "aura-pulse",
        title = "Aura Pulse",
        tagline = "Catch the light as it flies at you",
        accentArgb = 0xFFFF3B5CL,
    ),
    BloodXrQuickGame(
        worldId = "aura-beats",
        title = "Aura Beats",
        tagline = "Tap pads to build a beat",
        accentArgb = 0xFF38BDF8L,
    ),
    BloodXrQuickGame(
        worldId = "aura-tabletop",
        title = "Aura Tabletop",
        tagline = "A chessboard on the table",
        targetRefreshHz = 90,
        targetFps = 90,
        accentArgb = 0xFFF5B942L,
    ),
)

// ── Companion HUDs: Discord squad + walkthrough guide ───────────────────────

data class VoiceSquadMember(
    val id: String,
    val displayName: String,
    val accentArgb: Long = 0xFF38BDF8L,
    val speaking: Boolean = false,
    val muted: Boolean = false,
    val gameLabel: String = "",
)

data class WalkthroughStep(
    val title: String,
    val detail: String = "",
    val completed: Boolean = false,
)

fun defaultSquadMembers(): List<VoiceSquadMember> = listOf(
    VoiceSquadMember(
        id = "nova",
        displayName = "Nova",
        accentArgb = 0xFFA78BFAL,
        speaking = true,
        gameLabel = "Blood Hunt",
    ),
    VoiceSquadMember(
        id = "kai",
        displayName = "Kai",
        accentArgb = 0xFF38BDF8L,
        speaking = false,
        gameLabel = "VeinShot",
    ),
    VoiceSquadMember(
        id = "rook",
        displayName = "Rook",
        accentArgb = 0xFF34D399L,
        speaking = false,
        muted = true,
        gameLabel = "Lobby",
    ),
)

fun defaultWalkthroughSteps(): List<WalkthroughStep> = listOf(
    WalkthroughStep(
        title = "Scout the reliquary",
        detail = "Sweep west catwalk · mark 3 blood seals",
    ),
    WalkthroughStep(
        title = "Break the blood seals",
        detail = "Hold RT charged shot on each crimson node",
    ),
    WalkthroughStep(
        title = "Stagger the Warden",
        detail = "Dodge left on red wind-up, punish with VeinShot",
    ),
    WalkthroughStep(
        title = "Extract through the portal",
        detail = "Open palm radial → Aura Hub",
    ),
)

data class CompanionHudState(
    val discordOverlayVisible: Boolean = false,
    val discordChannel: String = "Squad Voice · Party Chat",
    val squad: List<VoiceSquadMember> = defaultSquadMembers(),
    val walkthroughVisible: Boolean = false,
    val walkthroughTitle: String = "Blood Hunt · Walkthrough",
    val walkthroughSteps: List<WalkthroughStep> = defaultWalkthroughSteps(),
    val walkthroughStepIndex: Int = 0,
) {
    val speakingCount: Int get() = squad.count { it.speaking && !it.muted }

    val mutedCount: Int get() = squad.count { it.muted }

    val activeStepIndex: Int
        get() = if (walkthroughSteps.isEmpty()) 0 else walkthroughStepIndex.coerceIn(0, walkthroughSteps.size - 1)

    val currentStep: WalkthroughStep? get() = walkthroughSteps.getOrNull(activeStepIndex)

    val completedSteps: Int get() = walkthroughSteps.count { it.completed }

    val walkthroughProgress: Float
        get() = if (walkthroughSteps.isEmpty()) 0f else completedSteps.toFloat() / walkthroughSteps.size

    val allStepsCompleted: Boolean
        get() = walkthroughSteps.isNotEmpty() && completedSteps == walkthroughSteps.size

    companion object {
        fun default(): CompanionHudState = CompanionHudState()
    }
}

// ── UI intents ──────────────────────────────────────────────────────────────

sealed interface HyperGamingAction {
    data object Lock120Hz : HyperGamingAction
    data class SetRefreshRate(val hz: Int) : HyperGamingAction
    data class SetRefreshRateLock(val locked: Boolean) : HyperGamingAction

    data class SelectConsoleProfile(val profile: ConsoleDeviceProfile) : HyperGamingAction
    data class SetAutoProfileNegotiation(val enabled: Boolean) : HyperGamingAction
    data class SetDpInLowLatency(val enabled: Boolean) : HyperGamingAction

    data class ConnectGamepad(
        val deviceName: String,
        val vendor: GamepadVendor? = null,
        val batteryPercent: Int? = null,
    ) : HyperGamingAction
    data object DisconnectGamepad : HyperGamingAction
    data class SetGamepadDeadzone(val deadzone: Float) : HyperGamingAction
    data class SetTriggerThreshold(val threshold: Float) : HyperGamingAction
    data class RemapButton(val action: GamepadAction, val control: GamepadControl) : HyperGamingAction
    data object ResetGamepadMapping : HyperGamingAction

    data object ToggleCrosshair : HyperGamingAction
    data class SetCrosshairStyle(val style: CrosshairStyle) : HyperGamingAction
    data class SetCrosshairColor(val argb: Long) : HyperGamingAction
    data class SetCrosshairThickness(val thickness: Float) : HyperGamingAction
    data class SetCrosshairOpacity(val opacity: Float) : HyperGamingAction
    data class SetCrosshairSize(val size: Float) : HyperGamingAction
    data class SetCrosshairGap(val gap: Float) : HyperGamingAction
    data class NudgeCrosshair(val dx: Float, val dy: Float) : HyperGamingAction
    data object ResetCrosshair : HyperGamingAction

    data class QuickLaunchCloud(val service: CloudGamingService) : HyperGamingAction
    data class QuickLaunchBloodXr(val worldId: String) : HyperGamingAction

    data object ToggleDiscordOverlay : HyperGamingAction
    data object ToggleWalkthroughGuide : HyperGamingAction
    data class ToggleSquadMute(val memberId: String) : HyperGamingAction
    data object AdvanceWalkthrough : HyperGamingAction
    data object PreviousWalkthrough : HyperGamingAction
    data object ResetWalkthrough : HyperGamingAction
}
