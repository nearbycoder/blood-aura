package com.bloodaura.core.connectivity

import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandBus
import com.bloodaura.core.protocol.AuraLanguages
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.WorkspaceLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.roundToInt

// ─────────────────────────────────────────────────────────────────────────────
// Wrist orientation & gesture vocabulary
// ─────────────────────────────────────────────────────────────────────────────

/** Which wrist the Wear OS companion is worn on. */
@Serializable
enum class WatchWrist(val wire: String, val label: String) {
    @SerialName("left")
    LEFT("left", "Left wrist"),

    @SerialName("right")
    RIGHT("right", "Right wrist");

    companion object {
        fun fromWire(raw: String?): WatchWrist? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/** Raw watch-local wrist flick direction. */
@Serializable
enum class WristFlickDirection(val wire: String) {
    @SerialName("out")
    OUT("out"),

    @SerialName("in")
    IN("in");

    /** Returns the opposite direction (used when a wrist mirror flips the sensor axes). */
    fun mirrored(): WristFlickDirection = if (this == OUT) IN else OUT

    companion object {
        fun fromWire(raw: String?): WristFlickDirection? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/**
 * Discrete, bindable smartwatch gestures. Crown scrolling is continuous and is
 * therefore governed by [CrownScrollMode] instead of a binding entry.
 */
@Serializable
enum class SmartwatchGestureKind(val wire: String, val displayName: String) {
    @SerialName("double_pinch")
    DOUBLE_PINCH("double_pinch", "Double Pinch"),

    @SerialName("wrist_flick_out")
    WRIST_FLICK_OUT("wrist_flick_out", "Wrist Flick Out"),

    @SerialName("wrist_flick_in")
    WRIST_FLICK_IN("wrist_flick_in", "Wrist Flick In"),

    @SerialName("side_button_long_press")
    SIDE_BUTTON_LONG_PRESS("side_button_long_press", "Side Button Long Press");

    companion object {
        fun fromWire(raw: String?): SmartwatchGestureKind? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/**
 * Spatial actions a discrete smartwatch gesture can be bound to.
 *
 * [SELECT_CONFIRM] and [DISMISS_NOTIFICATION] are host UI intents (the Aura
 * protocol has no dedicated select or notification-dismiss command), so they
 * resolve to the action in [WatchDispatchResult] without emitting an
 * [AuraCommand]. Every other action also produces protocol commands.
 */
@Serializable
enum class SmartwatchAction(val wire: String, val label: String) {
    @SerialName("select_confirm")
    SELECT_CONFIRM("select_confirm", "Select / Confirm"),

    @SerialName("play_pause")
    PLAY_PAUSE("play_pause", "Play / Pause"),

    @SerialName("next_window")
    NEXT_WINDOW("next_window", "Next Window"),

    @SerialName("previous_window")
    PREVIOUS_WINDOW("previous_window", "Previous Window"),

    @SerialName("dismiss_notification")
    DISMISS_NOTIFICATION("dismiss_notification", "Dismiss Notification"),

    @SerialName("voice_orb")
    VOICE_ORB("voice_orb", "Summon NeuTTS Voice Orb"),

    @SerialName("none")
    NONE("none", "Disabled");
}

/**
 * Continuous rotating bezel / digital crown targets.
 *
 * Positive detents always move toward the higher value in the bridge's
 * canonical (left-wrist ergonomic) frame: more electrochromic dimming, louder
 * Bose volume, stronger screen curvature, or forward page scroll. A wrist
 * mirror flips the sign before the value is applied.
 *
 * @property minValue inclusive lower bound, or null when unbounded
 * @property maxValue inclusive upper bound, or null when unbounded
 * @property detentStep value change for one (non-accelerated) detent
 */
@Serializable
enum class CrownScrollMode(
    val wire: String,
    val label: String,
    val minValue: Float?,
    val maxValue: Float?,
    val detentStep: Float,
    val unit: String,
) {
    @SerialName("dimming")
    DIMMING("dimming", "Electrochromic Dimming", 0f, 5f, 1f, "level"),

    @SerialName("volume")
    VOLUME("volume", "Bose Volume", 0f, 100f, 2f, "%"),

    @SerialName("curvature")
    CURVATURE("curvature", "Screen Curvature", 0f, 50f, 2f, "°"),

    @SerialName("page_scroll")
    PAGE_SCROLL("page_scroll", "Page Scroll", null, null, 1f, "page");

    /** Clamps [value] into this mode's valid range. */
    fun clamp(value: Float): Float {
        val lo = minValue ?: Float.NEGATIVE_INFINITY
        val hi = maxValue ?: Float.POSITIVE_INFINITY
        return value.coerceIn(lo, hi)
    }

    companion object {
        fun fromWire(raw: String?): CrownScrollMode? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Incoming Wear OS events & wrist motion samples
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Base type for low-latency events relayed by the Wear OS companion app.
 *
 * @property timestampMs source timestamp in milliseconds (same clock domain as
 *   [WristMotionSample] and the bridge's cooldowns)
 * @property wrist optional per-event wrist override; when null the bridge's
 *   configured [SmartwatchPreset.wrist] is used
 */
sealed interface SmartwatchEvent {
    val timestampMs: Long
    val wrist: WatchWrist?
}

/** Two quick thumb-index pinches on the watch face (or crown touch). */
data class DoublePinchEvent(
    override val timestampMs: Long = 0L,
    override val wrist: WatchWrist? = null,
) : SmartwatchEvent

/**
 * A short wrist flick reported by the watch IMU.
 *
 * [direction] is the raw watch-local sensor direction. If the event's wrist is
 * mirrored by the active preset ([SmartwatchPreset.shouldMirror]), OUT and IN
 * are swapped before binding lookup.
 *
 * @property speedMps normalized flick speed (`1.0` = nominal deliberate flick);
 *   surfaced for diagnostics and never required to be above a threshold
 */
data class WristFlickEvent(
    val direction: WristFlickDirection,
    override val timestampMs: Long,
    override val wrist: WatchWrist? = null,
    val speedMps: Float = 1f,
) : SmartwatchEvent

/** Hardware side-button long press (Push-to-Talk for the NeuTTS Voice Orb). */
data class SideButtonLongPressEvent(
    override val timestampMs: Long = 0L,
    override val wrist: WatchWrist? = null,
) : SmartwatchEvent

/**
 * Rotating bezel / digital crown detent burst.
 *
 * @property detents signed number of detents reported by the watch; positive is
 *   clockwise. Zero is ignored; magnitudes are clamped to
 *   [SmartwatchPreset.maxDetentsPerEvent] before acceleration.
 * @property mode which spatial setting this crown turn targets
 */
data class CrownScrollEvent(
    val detents: Int,
    val mode: CrownScrollMode,
    override val timestampMs: Long = 0L,
    override val wrist: WatchWrist? = null,
) : SmartwatchEvent

/**
 * One IMU sample used by the arm-raise stillness guard.
 *
 * The guard only lets wrist gestures through after the arm has been raised
 * ([armRaiseDeg] at or above [SmartwatchPreset.armRaiseMinDegrees]) and
 * motionless (angular velocity and linear acceleration within the preset's
 * stillness thresholds) for at least
 * [SmartwatchPreset.armRaiseStillnessWindowMs]. That filters out typing,
 * walking and arm-swing false triggers while sitting on a plane or train.
 *
 * @property armRaiseDeg forearm elevation in degrees: `0` = arm down at the
 *   wearer's side, `90` = forearm horizontal in front of the body
 * @property angularVelocityDps wrist rotation magnitude in degrees/second
 * @property linearAccelG impact / stride acceleration in g
 */
data class WristMotionSample(
    val timestampMs: Long,
    val armRaiseDeg: Float,
    val angularVelocityDps: Float,
    val linearAccelG: Float = 0f,
)

/** Why a smartwatch event was not mapped to a spatial action. */
enum class SuppressionReason {
    /** Companion link is down (see [SmartwatchTriggerBridge.disconnect]). */
    NOT_CONNECTED,

    /** Arm is not raised, no fresh motion sample exists, or the sample is stale. */
    ARM_NOT_RAISED,

    /** Arm is raised but wrist rotation / stride acceleration is above stillness limits. */
    ARM_NOT_STILL,

    /** Arm is raised and still, but the stillness window has not elapsed yet. */
    ARM_SETTLING,

    /** Per-gesture debounce cooldown is still active. */
    COOLDOWN,

    /** Crown event carried zero detents. */
    ZERO_DETENTS,

    /** The gesture's binding was set to [SmartwatchAction.NONE]. */
    DISABLED_BINDING,

    /** Crown turned past the clamped end of the mode's range; only an edge bump is emitted. */
    AT_RANGE_LIMIT,
}

// ─────────────────────────────────────────────────────────────────────────────
// Crown haptic tick feedback
// ─────────────────────────────────────────────────────────────────────────────

enum class CrownTickKind(val wire: String) {
    /** One detent, normal intensity. */
    TICK("tick"),

    /** Velocity acceleration merged detents; stronger and slightly longer tick. */
    ACCELERATED_TICK("accelerated_tick"),

    /** Range limit reached; soft bump with no value change. */
    EDGE_BUMP("edge_bump"),
}

/**
 * Haptic tick the watch should play for one accepted crown scroll event.
 *
 * @property detents effective signed detents applied after acceleration
 *   (`0` for [CrownTickKind.EDGE_BUMP])
 * @property rawDetents signed detents after wrist mirroring and per-event clamp,
 *   before acceleration
 * @property intensity motor intensity `0..1`
 * @property durationMs motor pulse duration in milliseconds
 * @property valueBefore mode value before the scroll
 * @property valueAfter mode value after the scroll (equal to before on an edge bump)
 * @property tickIndex 1-based monotonic counter of emitted ticks
 */
data class CrownHapticTick(
    val kind: CrownTickKind,
    val mode: CrownScrollMode,
    val detents: Int,
    val rawDetents: Int,
    val intensity: Float,
    val durationMs: Int,
    val valueBefore: Float,
    val valueAfter: Float,
    val tickIndex: Int,
)

// ─────────────────────────────────────────────────────────────────────────────
// Dispatch result
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Result of feeding one [SmartwatchEvent] into [SmartwatchTriggerBridge].
 *
 * [commands] are the canonical protocol commands produced by the event in
 * order; dispatch them through an [AuraCommandBus] (or call
 * [SmartwatchTriggerBridge.dispatchEvent] to do both in one step).
 */
data class WatchDispatchResult(
    val accepted: Boolean,
    val event: SmartwatchEvent? = null,
    val wrist: WatchWrist? = null,
    val gesture: SmartwatchGestureKind? = null,
    val action: SmartwatchAction? = null,
    val commands: List<AuraCommand> = emptyList(),
    val hapticTicks: List<CrownHapticTick> = emptyList(),
    val crownMode: CrownScrollMode? = null,
    val crownValueBefore: Float? = null,
    val crownValueAfter: Float? = null,
    val appliedDetents: Int = 0,
    val suppression: SuppressionReason? = null,
) {
    val primaryCommand: AuraCommand? get() = commands.firstOrNull()
    val voiceOrbRequested: Boolean get() = action == SmartwatchAction.VOICE_ORB
    val isCrownScroll: Boolean get() = event is CrownScrollEvent
}

// ─────────────────────────────────────────────────────────────────────────────
// Bindings, preset & JSON codec
// ─────────────────────────────────────────────────────────────────────────────

/** Four discrete gesture bindings; crown modes are selected per event. */
@Serializable
data class SmartwatchBindings(
    val doublePinch: SmartwatchAction = SmartwatchAction.SELECT_CONFIRM,
    val flickOut: SmartwatchAction = SmartwatchAction.NEXT_WINDOW,
    val flickIn: SmartwatchAction = SmartwatchAction.PREVIOUS_WINDOW,
    val sideButtonLongPress: SmartwatchAction = SmartwatchAction.VOICE_ORB,
) {
    fun actionFor(gesture: SmartwatchGestureKind): SmartwatchAction = when (gesture) {
        SmartwatchGestureKind.DOUBLE_PINCH -> doublePinch
        SmartwatchGestureKind.WRIST_FLICK_OUT -> flickOut
        SmartwatchGestureKind.WRIST_FLICK_IN -> flickIn
        SmartwatchGestureKind.SIDE_BUTTON_LONG_PRESS -> sideButtonLongPress
    }

    fun with(gesture: SmartwatchGestureKind, action: SmartwatchAction): SmartwatchBindings = when (gesture) {
        SmartwatchGestureKind.DOUBLE_PINCH -> copy(doublePinch = action)
        SmartwatchGestureKind.WRIST_FLICK_OUT -> copy(flickOut = action)
        SmartwatchGestureKind.WRIST_FLICK_IN -> copy(flickIn = action)
        SmartwatchGestureKind.SIDE_BUTTON_LONG_PRESS -> copy(sideButtonLongPress = action)
    }
}

/** Raised when a smartwatch preset fails validation or JSON decoding. */
class SmartwatchPresetException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

/**
 * Full, JSON-serializable configuration for [SmartwatchTriggerBridge]:
 * gesture bindings, wrist orientation, arm-raise stillness guard, debounce
 * cooldowns, crown acceleration and haptic tick tuning.
 */
@Serializable
data class SmartwatchPreset(
    val schemaVersion: Int = SmartwatchPresetCodec.SCHEMA_VERSION,
    val name: String = "default",
    val wrist: WatchWrist = WatchWrist.LEFT,
    val bindings: SmartwatchBindings = SmartwatchBindings(),
    val mirrorLeftWrist: Boolean = false,
    val mirrorRightWrist: Boolean = true,
    val requireArmRaise: Boolean = true,
    val armRaiseStillnessWindowMs: Long = DEFAULT_ARM_RAISE_STILLNESS_MS,
    val armRaiseMinDegrees: Float = DEFAULT_ARM_RAISE_MIN_DEGREES,
    val stillMaxAngularVelocityDps: Float = DEFAULT_STILL_MAX_ANGULAR_VELOCITY_DPS,
    val stillMaxLinearAccelG: Float = DEFAULT_STILL_MAX_LINEAR_ACCEL_G,
    val motionSampleStaleMs: Long = DEFAULT_MOTION_SAMPLE_STALE_MS,
    val flickCooldownMs: Long = DEFAULT_FLICK_COOLDOWN_MS,
    val doublePinchCooldownMs: Long = DEFAULT_DOUBLE_PINCH_COOLDOWN_MS,
    val longPressCooldownMs: Long = DEFAULT_LONG_PRESS_COOLDOWN_MS,
    val crownAccelerationEnabled: Boolean = true,
    val crownMaxAcceleration: Float = DEFAULT_CROWN_MAX_ACCELERATION,
    val crownAccelerationThresholdDps: Float = DEFAULT_CROWN_ACCELERATION_THRESHOLD_DPS,
    val crownAccelerationSpanDps: Float = DEFAULT_CROWN_ACCELERATION_SPAN_DPS,
    val crownIdleResetMs: Long = DEFAULT_CROWN_IDLE_RESET_MS,
    val maxDetentsPerEvent: Int = DEFAULT_MAX_DETENTS_PER_EVENT,
    val hapticTickEnabled: Boolean = true,
    val hapticTickBaseDurationMs: Int = DEFAULT_HAPTIC_TICK_BASE_DURATION_MS,
    val pageScrollSecondsPerDetent: Float = DEFAULT_PAGE_SCROLL_SECONDS_PER_DETENT,
    val voiceOrbVoiceId: String = DEFAULT_VOICE_ID,
    val voiceOrbLanguage: String = DEFAULT_VOICE_LANGUAGE,
) {
    /**
     * True when events from [wrist] must have their OUT/IN flick direction and
     * crown detent sign flipped before binding/value mapping.
     *
     * The canonical bridge frame is left-wrist ergonomic (`+detents` raises
     * values, flick OUT = next); the opposite arm mounts the sensor mirrored.
     */
    fun shouldMirror(wrist: WatchWrist): Boolean = when (wrist) {
        WatchWrist.LEFT -> mirrorLeftWrist
        WatchWrist.RIGHT -> mirrorRightWrist
    }

    /**
     * Checks every tunable for sane, finite bounds.
     *
     * @throws SmartwatchPresetException if any field is out of range
     */
    fun validate(): SmartwatchPreset {
        fun fail(message: String): Nothing = throw SmartwatchPresetException(message)
        if (schemaVersion != SmartwatchPresetCodec.SCHEMA_VERSION) {
            fail("Unsupported smartwatch preset schemaVersion $schemaVersion (expected ${SmartwatchPresetCodec.SCHEMA_VERSION})")
        }
        if (name.isBlank() || name.length > 64) fail("Preset name must be 1..64 non-blank characters")
        if (armRaiseStillnessWindowMs !in 0L..5_000L) fail("armRaiseStillnessWindowMs must be in 0..5000")
        if (!(armRaiseMinDegrees in 0f..180f)) fail("armRaiseMinDegrees must be in 0..180")
        if (!(stillMaxAngularVelocityDps > 0f) || stillMaxAngularVelocityDps > 2_000f) {
            fail("stillMaxAngularVelocityDps must be in (0, 2000]")
        }
        if (!(stillMaxLinearAccelG > 0f) || stillMaxLinearAccelG > 8f) {
            fail("stillMaxLinearAccelG must be in (0, 8]")
        }
        if (motionSampleStaleMs !in 100L..10_000L) fail("motionSampleStaleMs must be in 100..10000")
        if (flickCooldownMs !in 0L..5_000L) fail("flickCooldownMs must be in 0..5000")
        if (doublePinchCooldownMs !in 0L..5_000L) fail("doublePinchCooldownMs must be in 0..5000")
        if (longPressCooldownMs !in 0L..5_000L) fail("longPressCooldownMs must be in 0..5000")
        if (!(crownMaxAcceleration in 1f..6f)) fail("crownMaxAcceleration must be in 1..6")
        if (!(crownAccelerationThresholdDps >= 0f) || crownAccelerationThresholdDps > 500f) {
            fail("crownAccelerationThresholdDps must be in 0..500")
        }
        if (!(crownAccelerationSpanDps > 0f) || crownAccelerationSpanDps > 500f) {
            fail("crownAccelerationSpanDps must be in (0, 500]")
        }
        if (crownIdleResetMs !in 20L..5_000L) fail("crownIdleResetMs must be in 20..5000")
        if (maxDetentsPerEvent !in 1..64) fail("maxDetentsPerEvent must be in 1..64")
        if (hapticTickBaseDurationMs !in 2..50) fail("hapticTickBaseDurationMs must be in 2..50")
        if (!(pageScrollSecondsPerDetent > 0f) || pageScrollSecondsPerDetent > 60f) {
            fail("pageScrollSecondsPerDetent must be in (0, 60]")
        }
        if (voiceOrbVoiceId.isBlank() || voiceOrbVoiceId.length > 64) {
            fail("voiceOrbVoiceId must be 1..64 non-blank characters")
        }
        if (AuraLanguages.normalize(voiceOrbLanguage) == null) {
            fail("Unsupported voiceOrbLanguage '$voiceOrbLanguage'")
        }
        return this
    }

    /** Serializes this preset to JSON (pretty-printed by default for hand editing). */
    fun exportJson(pretty: Boolean = true): String = SmartwatchPresetCodec.encode(this, pretty)

    companion object {
        const val DEFAULT_ARM_RAISE_STILLNESS_MS: Long = 350L
        const val DEFAULT_ARM_RAISE_MIN_DEGREES: Float = 45f
        const val DEFAULT_STILL_MAX_ANGULAR_VELOCITY_DPS: Float = 18f
        const val DEFAULT_STILL_MAX_LINEAR_ACCEL_G: Float = 0.25f
        const val DEFAULT_MOTION_SAMPLE_STALE_MS: Long = 2_000L
        const val DEFAULT_FLICK_COOLDOWN_MS: Long = 450L
        const val DEFAULT_DOUBLE_PINCH_COOLDOWN_MS: Long = 320L
        const val DEFAULT_LONG_PRESS_COOLDOWN_MS: Long = 800L
        const val DEFAULT_CROWN_MAX_ACCELERATION: Float = 3f
        const val DEFAULT_CROWN_ACCELERATION_THRESHOLD_DPS: Float = 8f
        const val DEFAULT_CROWN_ACCELERATION_SPAN_DPS: Float = 14f
        const val DEFAULT_CROWN_IDLE_RESET_MS: Long = 220L
        const val DEFAULT_MAX_DETENTS_PER_EVENT: Int = 12
        const val DEFAULT_HAPTIC_TICK_BASE_DURATION_MS: Int = 8
        const val DEFAULT_PAGE_SCROLL_SECONDS_PER_DETENT: Float = 3f
        const val DEFAULT_VOICE_ID: String = "amelia"
        const val DEFAULT_VOICE_LANGUAGE: String = "en"

        val DEFAULT: SmartwatchPreset = SmartwatchPreset()

        /** Decodes and validates a preset from JSON. */
        @JvmStatic
        fun fromJson(json: String): SmartwatchPreset = SmartwatchPresetCodec.decode(json)
    }
}

/** JSON codec for [SmartwatchPreset] with forward-compatible field handling. */
object SmartwatchPresetCodec {
    const val SCHEMA_VERSION: Int = 1

    private val compactJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val prettyJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /** Encodes and validates [preset]; never emits an invalid preset. */
    fun encode(preset: SmartwatchPreset, pretty: Boolean = false): String {
        preset.validate()
        return (if (pretty) prettyJson else compactJson).encodeToString(preset)
    }

    /**
     * Decodes and validates a preset.
     *
     * @throws SmartwatchPresetException when the JSON is blank, malformed, has
     *   an unsupported schema version or fails [SmartwatchPreset.validate]
     */
    fun decode(json: String): SmartwatchPreset {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) throw SmartwatchPresetException("Smartwatch preset JSON must not be empty")
        val decoded: SmartwatchPreset = try {
            compactJson.decodeFromString<SmartwatchPreset>(trimmed)
        } catch (e: SerializationException) {
            throw SmartwatchPresetException("Malformed smartwatch preset JSON: ${e.message}", e)
        } catch (e: IllegalArgumentException) {
            throw SmartwatchPresetException("Malformed smartwatch preset JSON: ${e.message}", e)
        }
        return decoded.validate()
    }

    /** Returns null instead of throwing when [json] cannot be decoded or validated. */
    fun decodeOrNull(json: String): SmartwatchPreset? = try {
        decode(json)
    } catch (_: SmartwatchPresetException) {
        null
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Watch companion telemetry mirror (compact BLE notification)
// ─────────────────────────────────────────────────────────────────────────────

/** Raised when a binary watch status payload fails validation. */
class WatchStatusPayloadException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

/**
 * Compact status mirrored from Blood Aura to the Wear OS watch face / tile.
 *
 * Everything a watch complication needs to render without waking the phone:
 * active Aura mode, electrochromic dimming level, Compute Puck battery,
 * refresh rate, now-playing title, playback state, Bose volume and curvature.
 *
 * Encoded by [WatchStatusPayloadCodec] into a fixed-layout binary notification
 * that is always well under the 256-byte BLE limit (at most 64 bytes).
 */
@Serializable
data class WatchStatusPayload(
    val auraMode: AuraMode = AuraMode.COMMAND_CENTER,
    val dimmingLevel: Int = 2,
    val puckBatteryPercent: Int = 100,
    val refreshHz: Int = 90,
    val nowPlayingTitle: String = "",
    val isPlaying: Boolean = false,
    val volumePercent: Int = 70,
    val curvatureDeg: Float = 24f,
    val puckCharging: Boolean = false,
    val sequence: Int = 0,
    val timestampMs: Long = 0L,
) {
    /** Returns a copy with every field clamped/sanitized for the binary wire format. */
    fun sanitized(): WatchStatusPayload = copy(
        dimmingLevel = dimmingLevel.coerceIn(0, 5),
        puckBatteryPercent = puckBatteryPercent.coerceIn(0, 100),
        refreshHz = refreshHz.coerceIn(0, 255),
        nowPlayingTitle = WatchStatusPayloadCodec.sanitizeTitle(nowPlayingTitle),
        volumePercent = volumePercent.coerceIn(0, 100),
        curvatureDeg = if (curvatureDeg.isFinite()) curvatureDeg.coerceIn(0f, 50f) else 0f,
        sequence = sequence and 0xFF,
        timestampMs = timestampMs.coerceAtLeast(0L),
    )

    /** Encodes this payload into a compact (< 256 byte) BLE notification. */
    fun encode(): ByteArray = WatchStatusPayloadCodec.encode(this)

    companion object {
        fun decode(bytes: ByteArray): WatchStatusPayload = WatchStatusPayloadCodec.decode(bytes)

        fun decodeOrNull(bytes: ByteArray): WatchStatusPayload? = WatchStatusPayloadCodec.decodeOrNull(bytes)

        /** Mirrors a full workspace snapshot plus Compute Puck battery into a watch payload. */
        fun fromWorkspace(
            workspace: AuraWorkspaceState,
            puckBatteryPercent: Int,
            puckCharging: Boolean = false,
            sequence: Int = 0,
            timestampMs: Long = 0L,
        ): WatchStatusPayload = WatchStatusPayload(
            auraMode = workspace.mode,
            dimmingLevel = workspace.hardware.dimmingLevel,
            puckBatteryPercent = puckBatteryPercent,
            refreshHz = workspace.hardware.refreshRateHz,
            nowPlayingTitle = workspace.media.nowPlayingTitle.orEmpty(),
            isPlaying = workspace.media.isPlaying,
            volumePercent = workspace.audio.volumePercent,
            curvatureDeg = workspace.layoutCurvatureDeg,
            puckCharging = puckCharging,
            sequence = sequence,
            timestampMs = timestampMs,
        ).sanitized()
    }
}

/**
 * Binary wire codec for [WatchStatusPayload] (version 1, 16 + titleLength bytes,
 * max 64 bytes, always `< 256` bytes for a BLE notification).
 *
 * Layout (big-endian field semantics, multi-byte integers little-endian):
 * ```
 *  0      magic 0xBA ("Blood Aura")
 *  1      version 0x01
 *  2      Aura mode code (0 command_center .. 4 spatial_party)
 *  3      dimming level 0..5
 *  4      Compute Puck battery 0..100
 *  5      refresh rate Hz 0..255
 *  6      Bose volume 0..100
 *  7      flags: bit0 isPlaying, bit1 puckCharging (bits 2..7 reserved 0)
 *  8      screen curvature degrees 0..50
 *  9..12  timestamp seconds since epoch (uint32 little-endian)
 *  13     notification sequence 0..255
 *  14     now-playing title byte length (0..48)
 *  15..   UTF-8 title bytes (at most 48, truncated on a code point boundary)
 *  last   CRC-8 (poly 0x07, init 0x00) over every preceding byte
 * ```
 */
object WatchStatusPayloadCodec {
    const val MAGIC: Int = 0xBA
    const val VERSION: Int = 0x01
    const val HEADER_BYTES: Int = 15
    const val CHECKSUM_BYTES: Int = 1
    const val MAX_TITLE_BYTES: Int = 48
    const val MAX_PAYLOAD_BYTES: Int = 255
    const val BLE_NOTIFICATION_LIMIT_BYTES: Int = 256

    /** Largest payload this codec can produce: `15 + 48 + 1 = 64` bytes. */
    const val MAX_ENCODED_BYTES: Int = HEADER_BYTES + MAX_TITLE_BYTES + CHECKSUM_BYTES

    private val MODE_CODES: List<AuraMode> = listOf(
        AuraMode.COMMAND_CENTER,
        AuraMode.IMAX_CINEMA,
        AuraMode.HYPER_GAMING,
        AuraMode.FOCUS_POD,
        AuraMode.SPATIAL_PARTY,
    )

    fun modeCode(mode: AuraMode): Int = MODE_CODES.indexOf(mode).let { if (it < 0) 0 else it }

    fun modeForCode(code: Int): AuraMode? = MODE_CODES.getOrNull(code)

    /** Replaces ISO control characters with spaces, trims, then UTF-8 truncates to [maxBytes]. */
    fun sanitizeTitle(raw: String, maxBytes: Int = MAX_TITLE_BYTES): String {
        if (raw.isEmpty() || maxBytes <= 0) return ""
        val cleaned = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch.isISOControl()) cleaned.append(' ') else cleaned.append(ch)
        }
        return String(truncateUtf8(cleaned.toString().trim(), maxBytes), Charsets.UTF_8)
    }

    /**
     * UTF-8 encodes [text] without splitting a multi-byte code point, stopping
     * before the encoded length would exceed [maxBytes].
     */
    fun truncateUtf8(text: String, maxBytes: Int): ByteArray {
        if (maxBytes <= 0 || text.isEmpty()) return ByteArray(0)
        val out = ByteArray(maxBytes)
        var used = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val charCount = Character.charCount(codePoint)
            val piece = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)
            if (used + piece.size > maxBytes) break
            piece.copyInto(out, destinationOffset = used)
            used += piece.size
            index += charCount
        }
        return out.copyOf(used)
    }

    /** CRC-8 with polynomial 0x07 and init 0x00 over `[fromIndex, toIndex)`. */
    fun crc8(bytes: ByteArray, fromIndex: Int = 0, toIndex: Int = bytes.size): Int {
        var crc = 0
        var i = fromIndex.coerceAtLeast(0)
        val end = toIndex.coerceAtMost(bytes.size)
        while (i < end) {
            crc = crc xor (bytes[i].toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 0x80) != 0) {
                    ((crc shl 1) xor 0x07) and 0xFF
                } else {
                    (crc shl 1) and 0xFF
                }
            }
            i++
        }
        return crc and 0xFF
    }

    /** True when [bytes] fits inside a single BLE notification (`< 256` bytes). */
    fun isWithinBleLimit(bytes: ByteArray): Boolean = bytes.size < BLE_NOTIFICATION_LIMIT_BYTES

    fun encode(payload: WatchStatusPayload): ByteArray {
        val clean = payload.sanitized()
        val titleBytes = truncateUtf8(clean.nowPlayingTitle, MAX_TITLE_BYTES)
        val out = ByteArray(HEADER_BYTES + titleBytes.size + CHECKSUM_BYTES)
        out[0] = MAGIC.toByte()
        out[1] = VERSION.toByte()
        out[2] = modeCode(clean.auraMode).toByte()
        out[3] = clean.dimmingLevel.toByte()
        out[4] = clean.puckBatteryPercent.toByte()
        out[5] = clean.refreshHz.toByte()
        out[6] = clean.volumePercent.toByte()
        var flags = 0
        if (clean.isPlaying) flags = flags or 0x01
        if (clean.puckCharging) flags = flags or 0x02
        out[7] = flags.toByte()
        out[8] = clean.curvatureDeg.roundToInt().coerceIn(0, 50).toByte()
        val seconds = (clean.timestampMs / 1000L).coerceIn(0L, 0xFFFF_FFFFL)
        out[9] = (seconds and 0xFFL).toByte()
        out[10] = ((seconds ushr 8) and 0xFFL).toByte()
        out[11] = ((seconds ushr 16) and 0xFFL).toByte()
        out[12] = ((seconds ushr 24) and 0xFFL).toByte()
        out[13] = (clean.sequence and 0xFF).toByte()
        out[14] = titleBytes.size.toByte()
        titleBytes.copyInto(out, destinationOffset = HEADER_BYTES)
        out[out.size - 1] = crc8(out, 0, out.size - 1).toByte()
        check(out.size < BLE_NOTIFICATION_LIMIT_BYTES) {
            "Watch status payload must stay under $BLE_NOTIFICATION_LIMIT_BYTES bytes"
        }
        return out
    }

    /**
     * Decodes and strictly validates a binary status payload.
     *
     * @throws WatchStatusPayloadException on length, magic, version, checksum,
     *   reserved-bit or field-range violations
     */
    fun decode(bytes: ByteArray): WatchStatusPayload {
        if (bytes.size >= BLE_NOTIFICATION_LIMIT_BYTES) {
            throw WatchStatusPayloadException("Watch status payload exceeds 255 bytes (${bytes.size})")
        }
        if (bytes.size < HEADER_BYTES + CHECKSUM_BYTES) {
            throw WatchStatusPayloadException("Watch status payload too short (${bytes.size} bytes)")
        }
        val magic = bytes[0].toInt() and 0xFF
        if (magic != MAGIC) {
            throw WatchStatusPayloadException("Bad watch status magic 0x${magic.toString(16)}")
        }
        val version = bytes[1].toInt() and 0xFF
        if (version != VERSION) {
            throw WatchStatusPayloadException("Unsupported watch status version $version")
        }
        val modeCode = bytes[2].toInt() and 0xFF
        val mode = modeForCode(modeCode)
            ?: throw WatchStatusPayloadException("Unknown Aura mode code $modeCode")
        val dimming = bytes[3].toInt() and 0xFF
        if (dimming > 5) throw WatchStatusPayloadException("Dimming level $dimming out of range 0..5")
        val battery = bytes[4].toInt() and 0xFF
        if (battery > 100) throw WatchStatusPayloadException("Puck battery $battery out of range 0..100")
        val refresh = bytes[5].toInt() and 0xFF
        val volume = bytes[6].toInt() and 0xFF
        if (volume > 100) throw WatchStatusPayloadException("Volume $volume out of range 0..100")
        val flags = bytes[7].toInt() and 0xFF
        if ((flags and 0xFC) != 0) throw WatchStatusPayloadException("Reserved flag bits set: 0x${flags.toString(16)}")
        val curvature = bytes[8].toInt() and 0xFF
        if (curvature > 50) throw WatchStatusPayloadException("Curvature $curvature out of range 0..50")
        val seconds = (bytes[9].toLong() and 0xFFL) or
            ((bytes[10].toLong() and 0xFFL) shl 8) or
            ((bytes[11].toLong() and 0xFFL) shl 16) or
            ((bytes[12].toLong() and 0xFFL) shl 24)
        val sequence = bytes[13].toInt() and 0xFF
        val titleLength = bytes[14].toInt() and 0xFF
        if (titleLength > MAX_TITLE_BYTES) {
            throw WatchStatusPayloadException("Title length $titleLength exceeds $MAX_TITLE_BYTES bytes")
        }
        val expectedSize = HEADER_BYTES + titleLength + CHECKSUM_BYTES
        if (bytes.size != expectedSize) {
            throw WatchStatusPayloadException("Watch status length ${bytes.size} does not match expected $expectedSize")
        }
        val checksum = bytes[bytes.size - 1].toInt() and 0xFF
        val computed = crc8(bytes, 0, bytes.size - 1)
        if (checksum != computed) {
            throw WatchStatusPayloadException("Watch status checksum mismatch")
        }
        val title = String(bytes, HEADER_BYTES, titleLength, Charsets.UTF_8)
        return WatchStatusPayload(
            auraMode = mode,
            dimmingLevel = dimming,
            puckBatteryPercent = battery,
            refreshHz = refresh,
            nowPlayingTitle = title,
            isPlaying = (flags and 0x01) != 0,
            volumePercent = volume,
            curvatureDeg = curvature.toFloat(),
            puckCharging = (flags and 0x02) != 0,
            sequence = sequence,
            timestampMs = seconds * 1000L,
        )
    }

    fun decodeOrNull(bytes: ByteArray): WatchStatusPayload? = try {
        decode(bytes)
    } catch (_: WatchStatusPayloadException) {
        null
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Observable bridge state
// ─────────────────────────────────────────────────────────────────────────────

/** Immutable snapshot published by [SmartwatchTriggerBridge.state]. */
data class SmartwatchBridgeState(
    val connected: Boolean = true,
    val watchName: String = "Wear OS Watch",
    val preset: SmartwatchPreset = SmartwatchPreset(),
    val armRaised: Boolean = false,
    val armArmed: Boolean = false,
    val armedForMs: Long = 0L,
    val lastMotionAtMs: Long? = null,
    val dimmingValue: Float = 2f,
    val volumeValue: Float = 70f,
    val curvatureValue: Float = 24f,
    val pageScrollOffset: Float = 0f,
    val crownVelocityDps: Float = 0f,
    val lastCrownMode: CrownScrollMode? = null,
    val lastCrownValue: Float? = null,
    val lastCrownDetents: Int = 0,
    val lastAction: SmartwatchAction? = null,
    val lastGesture: SmartwatchGestureKind? = null,
    val lastEventAtMs: Long = 0L,
    val lastSuppression: SuppressionReason? = null,
    val lastHapticTick: CrownHapticTick? = null,
    val acceptedGestures: Int = 0,
    val suppressedGestures: Int = 0,
    val crownTicksEmitted: Int = 0,
    val totalCommandsEmitted: Int = 0,
    val activeMode: AuraMode = AuraMode.COMMAND_CENTER,
    val activeLayout: WorkspaceLayout = WorkspaceLayout.PANORAMIC_ARC,
    val puckBatteryPercent: Int = 100,
    val puckCharging: Boolean = false,
    val refreshHz: Int = 90,
    val nowPlayingTitle: String = "",
    val isPlaying: Boolean = false,
    val openWindowIds: List<String> = emptyList(),
    val focusedWindowId: String? = null,
    val lastStatusPayload: WatchStatusPayload? = null,
    val voiceOrbOpen: Boolean = false,
) {
    val wrist: WatchWrist get() = preset.wrist
    val bindings: SmartwatchBindings get() = preset.bindings
    val effectiveDimmingLevel: Int get() = dimmingValue.roundToInt().coerceIn(0, 5)
    val effectiveVolumePercent: Int get() = volumeValue.roundToInt().coerceIn(0, 100)

    companion object {
        const val DEFAULT_WATCH_NAME: String = "Wear OS Watch"
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Bridge implementation
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Translates ultra-low-latency Wear OS / smartwatch events into Blood Aura
 * spatial actions so glasses can be driven discreetly (on a plane or train)
 * with zero visible arm waving.
 *
 * Mapping out of the box:
 *  - **Double pinch** → Select / Confirm (rebindable to Play / Pause)
 *  - **Wrist flick out / in** → Next / Previous window (rebindable to Dismiss Notification)
 *  - **Rotating bezel / digital crown** → Dimming (`0..5`), Bose volume
 *    (`0..100%`), screen curvature (`0..50°`) or page scroll, with velocity
 *    acceleration and per-detent haptic tick feedback
 *  - **Side-button long press** → Summon the NeuTTS Voice Orb (push-to-talk)
 *
 * Safety & ergonomics:
 *  - **Arm-raise stillness guard**: wrist gestures are only accepted after the
 *    wrist has been raised and motionless for the configured window, filtering
 *    out typing/walking false triggers. Side-button long press bypasses it.
 *  - **Debounce cooldowns**: per-gesture cooldowns prevent double triggers.
 *  - **Wrist orientation**: left/right wrist mirroring for flick and crown.
 *  - **Watch telemetry mirror**: [buildWatchStatusPayload] produces a compact
 *    `< 256 byte` BLE notification for the watch complication.
 *
 * All public methods are thread-safe and publish state through [state].
 */
class SmartwatchTriggerBridge(
    initialPreset: SmartwatchPreset = SmartwatchPreset(),
    initialWorkspace: AuraWorkspaceState? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()

    private val _state = MutableStateFlow(
        SmartwatchBridgeState(
            preset = initialPreset.validate(),
        ),
    )

    /** Observable bridge state. */
    val state: StateFlow<SmartwatchBridgeState> = _state.asStateFlow()

    // Motion guard (not part of the published snapshot beyond arm fields).
    private var lastMotion: WristMotionSample? = null
    private var armedSinceMs: Long? = null

    // Debounce bookkeeping — one shared timestamp for both flick directions.
    private var lastDoublePinchMs: Long? = null
    private var lastFlickMs: Long? = null
    private var lastLongPressMs: Long? = null

    // Crown velocity tracking & tick counter.
    private var crownLastTimestampMs: Long? = null
    private var crownVelocityDps: Float = 0f
    private var crownTickIndex: Int = 0

    // Telemetry sequence & payload cache.
    private var statusSequence: Int = 0

    init {
        if (initialWorkspace != null) {
            updateWorkspaceState(initialWorkspace)
        }
    }

    // ── Connection & preset management ───────────────────────────────────────

    /** Marks the companion watch as connected (optionally updating its display name). */
    fun connect(watchName: String? = null): SmartwatchBridgeState = synchronized(lock) {
        val current = _state.value
        val resolvedName = watchName?.trim()?.takeIf { it.isNotEmpty() } ?: current.watchName
        _state.value = current.copy(connected = true, watchName = resolvedName)
        _state.value
    }

    /** Marks the companion watch as disconnected; events are then suppressed until [connect]. */
    fun disconnect(): SmartwatchBridgeState = synchronized(lock) {
        lastMotion = null
        armedSinceMs = null
        crownLastTimestampMs = null
        crownVelocityDps = 0f
        _state.value = _state.value.copy(
            connected = false,
            armRaised = false,
            armArmed = false,
            armedForMs = 0L,
            crownVelocityDps = 0f,
        )
        _state.value
    }

    /**
     * Validates and applies [preset].
     *
     * @throws SmartwatchPresetException if the preset is invalid (state is untouched)
     */
    fun updatePreset(preset: SmartwatchPreset): SmartwatchPreset = synchronized(lock) {
        val validated = preset.validate()
        _state.value = _state.value.copy(preset = validated)
        validated
    }

    /** Rebinds one gesture to a new action and returns the updated preset. */
    fun rebind(gesture: SmartwatchGestureKind, action: SmartwatchAction): SmartwatchPreset = synchronized(lock) {
        updatePreset(_state.value.preset.copy(bindings = _state.value.preset.bindings.with(gesture, action)))
    }

    /** Updates the wrist the watch is worn on. */
    fun setWrist(wrist: WatchWrist): SmartwatchPreset = synchronized(lock) {
        updatePreset(_state.value.preset.copy(wrist = wrist))
    }

    /** Restores [SmartwatchPreset.DEFAULT] without touching live crown values or counters. */
    fun resetPreset(): SmartwatchPreset = synchronized(lock) {
        updatePreset(SmartwatchPreset.DEFAULT)
    }

    /** Exports the active preset as JSON. */
    fun exportPresetJson(pretty: Boolean = true): String = synchronized(lock) {
        SmartwatchPresetCodec.encode(_state.value.preset, pretty)
    }

    /**
     * Imports, validates and applies a JSON preset.
     *
     * @throws SmartwatchPresetException if decoding or validation fails (active preset is untouched)
     */
    fun importPresetJson(json: String): SmartwatchPreset = synchronized(lock) {
        updatePreset(SmartwatchPresetCodec.decode(json))
    }

    // ── Workspace & puck telemetry mirror ─────────────────────────────────────

    /**
     * Mirrors a workspace snapshot into the bridge (mode, layout, dimming,
     * volume, curvature, refresh rate, media title, window order/focus).
     * Crown values snap to the workspace truth so the watch and glasses agree.
     */
    fun updateWorkspaceState(workspace: AuraWorkspaceState): SmartwatchBridgeState = synchronized(lock) {
        val current = _state.value
        val curvature = workspace.layoutCurvatureDeg
        val next = current.copy(
            activeMode = workspace.mode,
            activeLayout = workspace.layout,
            dimmingValue = workspace.hardware.dimmingLevel.coerceIn(0, 5).toFloat(),
            volumeValue = workspace.audio.volumePercent.coerceIn(0, 100).toFloat(),
            curvatureValue = if (curvature.isFinite()) curvature.coerceIn(0f, 50f) else current.curvatureValue,
            refreshHz = workspace.hardware.refreshRateHz.coerceIn(0, 255),
            nowPlayingTitle = WatchStatusPayloadCodec.sanitizeTitle(workspace.media.nowPlayingTitle.orEmpty()),
            isPlaying = workspace.media.isPlaying,
            openWindowIds = workspace.windows.map { it.id },
            focusedWindowId = workspace.focusedWindowId ?: workspace.focusedWindow?.id,
        )
        _state.value = next
        next
    }

    /** Updates the mirrored Compute Puck battery percentage (`0..100`) and charging flag. */
    fun updatePuckBattery(percent: Int, charging: Boolean = false): SmartwatchBridgeState = synchronized(lock) {
        val current = _state.value
        val next = current.copy(
            puckBatteryPercent = percent.coerceIn(0, 100),
            puckCharging = charging,
        )
        _state.value = next
        next
    }

    // ── Motion guard input ────────────────────────────────────────────────────

    /**
     * Feeds one wrist IMU sample into the arm-raise stillness guard.
     *
     * @return true when gestures would currently pass the guard
     */
    fun onWristMotion(sample: WristMotionSample): Boolean = synchronized(lock) {
        val current = _state.value
        val preset = current.preset
        lastMotion = sample
        val raised = sample.armRaiseDeg >= preset.armRaiseMinDegrees
        val still = isStill(preset, sample)
        if (raised && still) {
            if (armedSinceMs == null) armedSinceMs = sample.timestampMs
        } else {
            armedSinceMs = null
        }
        val arm = evaluateArming(preset, sample.timestampMs)
        _state.value = current.copy(
            armRaised = arm.raised,
            armArmed = arm.armed,
            armedForMs = arm.elapsedMs,
            lastMotionAtMs = sample.timestampMs,
        )
        arm.armed
    }

    /**
     * Convenience for replaying a burst of samples in order.
     *
     * @return the armed state after the last sample (or the current state when empty)
     */
    fun onWristMotionBatch(samples: List<WristMotionSample>): Boolean {
        var armed = state.value.armArmed
        for (sample in samples) {
            armed = onWristMotion(sample)
        }
        return armed
    }

    // ── Event handling ────────────────────────────────────────────────────────

    /**
     * Processes one smartwatch event synchronously and publishes the resulting
     * state. Never throws for malformed gesture values; unsupported or gated
     * events come back with `accepted = false` and a [WatchDispatchResult.suppression].
     */
    fun handleEvent(event: SmartwatchEvent): WatchDispatchResult = synchronized(lock) {
        val current = _state.value
        val preset = current.preset
        val wrist = event.wrist ?: preset.wrist
        val mirrored = preset.shouldMirror(wrist)

        if (!current.connected) {
            return@synchronized suppress(
                current = current,
                event = event,
                wrist = wrist,
                gesture = null,
                reason = SuppressionReason.NOT_CONNECTED,
            )
        }

        when (event) {
            is DoublePinchEvent -> handleBindingEvent(
                current = current,
                preset = preset,
                event = event,
                wrist = wrist,
                gesture = SmartwatchGestureKind.DOUBLE_PINCH,
            )

            is WristFlickEvent -> {
                val canonical = if (mirrored) event.direction.mirrored() else event.direction
                val gesture = if (canonical == WristFlickDirection.OUT) {
                    SmartwatchGestureKind.WRIST_FLICK_OUT
                } else {
                    SmartwatchGestureKind.WRIST_FLICK_IN
                }
                handleBindingEvent(
                    current = current,
                    preset = preset,
                    event = event,
                    wrist = wrist,
                    gesture = gesture,
                )
            }

            is SideButtonLongPressEvent -> handleBindingEvent(
                current = current,
                preset = preset,
                event = event,
                wrist = wrist,
                gesture = SmartwatchGestureKind.SIDE_BUTTON_LONG_PRESS,
            )

            is CrownScrollEvent -> handleCrownScroll(
                current = current,
                preset = preset,
                event = event,
                wrist = wrist,
                mirrored = mirrored,
            )
        }
    }

    /** Convenience wrapper for [DoublePinchEvent]. */
    fun onDoublePinch(timestampMs: Long = clock(), wrist: WatchWrist? = null): WatchDispatchResult =
        handleEvent(DoublePinchEvent(timestampMs = timestampMs, wrist = wrist))

    /** Convenience wrapper for [WristFlickEvent]. */
    fun onWristFlick(
        direction: WristFlickDirection,
        timestampMs: Long = clock(),
        wrist: WatchWrist? = null,
        speedMps: Float = 1f,
    ): WatchDispatchResult = handleEvent(
        WristFlickEvent(direction = direction, timestampMs = timestampMs, wrist = wrist, speedMps = speedMps),
    )

    /** Convenience wrapper for [CrownScrollEvent]. */
    fun onCrownScroll(
        detents: Int,
        mode: CrownScrollMode,
        timestampMs: Long = clock(),
        wrist: WatchWrist? = null,
    ): WatchDispatchResult = handleEvent(
        CrownScrollEvent(detents = detents, mode = mode, timestampMs = timestampMs, wrist = wrist),
    )

    /** Convenience wrapper for [SideButtonLongPressEvent]. */
    fun onSideButtonLongPress(timestampMs: Long = clock(), wrist: WatchWrist? = null): WatchDispatchResult =
        handleEvent(SideButtonLongPressEvent(timestampMs = timestampMs, wrist = wrist))

    /**
     * Handles [event] and dispatches every produced [AuraCommand] through [bus]
     * in order. State is updated before the commands are dispatched.
     */
    suspend fun dispatchEvent(bus: AuraCommandBus, event: SmartwatchEvent): WatchDispatchResult {
        val result = handleEvent(event)
        for (command in result.commands) {
            bus.dispatch(command)
        }
        return result
    }

    // ── Telemetry mirror builders ─────────────────────────────────────────────

    /**
     * Builds the compact watch companion payload from current bridge state and
     * advances the notification [WatchStatusPayload.sequence] counter.
     *
     * @param timestampMs wall-clock timestamp for the notification
     */
    fun buildWatchStatusPayload(timestampMs: Long = clock()): WatchStatusPayload = synchronized(lock) {
        val current = _state.value
        val payload = WatchStatusPayload(
            auraMode = current.activeMode,
            dimmingLevel = current.dimmingValue.roundToInt().coerceIn(0, 5),
            puckBatteryPercent = current.puckBatteryPercent,
            refreshHz = current.refreshHz,
            nowPlayingTitle = current.nowPlayingTitle,
            isPlaying = current.isPlaying,
            volumePercent = current.volumeValue.roundToInt().coerceIn(0, 100),
            curvatureDeg = current.curvatureValue,
            puckCharging = current.puckCharging,
            sequence = statusSequence,
            timestampMs = timestampMs,
        ).sanitized()
        statusSequence = (statusSequence + 1) and 0xFF
        _state.value = current.copy(lastStatusPayload = payload)
        payload
    }

    /** Builds the encoded BLE notification bytes for the current status. */
    fun buildWatchStatusNotification(timestampMs: Long = clock()): ByteArray =
        buildWatchStatusPayload(timestampMs).encode()

    /** Marks the NeuTTS Voice Orb as closed after PTT finishes. */
    fun onVoiceOrbClosed(): SmartwatchBridgeState = synchronized(lock) {
        _state.value = _state.value.copy(voiceOrbOpen = false)
        _state.value
    }

    // ── Internal: binding events ──────────────────────────────────────────────

    private fun handleBindingEvent(
        current: SmartwatchBridgeState,
        preset: SmartwatchPreset,
        event: SmartwatchEvent,
        wrist: WatchWrist,
        gesture: SmartwatchGestureKind,
    ): WatchDispatchResult {
        val t = event.timestampMs
        val arm = evaluateArming(preset, t)
        val requiresArm = gesture != SmartwatchGestureKind.SIDE_BUTTON_LONG_PRESS
        if (requiresArm && arm.failure != null) {
            return suppress(
                current = current,
                event = event,
                wrist = wrist,
                gesture = gesture,
                reason = arm.failure,
                arm = arm,
            )
        }

        val cooldownMs = when (gesture) {
            SmartwatchGestureKind.DOUBLE_PINCH -> preset.doublePinchCooldownMs
            SmartwatchGestureKind.WRIST_FLICK_OUT, SmartwatchGestureKind.WRIST_FLICK_IN -> preset.flickCooldownMs
            SmartwatchGestureKind.SIDE_BUTTON_LONG_PRESS -> preset.longPressCooldownMs
        }
        val lastAt = when (gesture) {
            SmartwatchGestureKind.DOUBLE_PINCH -> lastDoublePinchMs
            SmartwatchGestureKind.WRIST_FLICK_OUT, SmartwatchGestureKind.WRIST_FLICK_IN -> lastFlickMs
            SmartwatchGestureKind.SIDE_BUTTON_LONG_PRESS -> lastLongPressMs
        }
        if (lastAt != null && t >= lastAt && (t - lastAt) < cooldownMs) {
            return suppress(
                current = current,
                event = event,
                wrist = wrist,
                gesture = gesture,
                reason = SuppressionReason.COOLDOWN,
                arm = arm,
            )
        }

        val action = preset.bindings.actionFor(gesture)
        if (action == SmartwatchAction.NONE) {
            return suppress(
                current = current,
                event = event,
                wrist = wrist,
                gesture = gesture,
                reason = SuppressionReason.DISABLED_BINDING,
                arm = arm,
            )
        }

        when (gesture) {
            SmartwatchGestureKind.DOUBLE_PINCH -> lastDoublePinchMs = maxOf(lastDoublePinchMs ?: t, t)
            SmartwatchGestureKind.WRIST_FLICK_OUT,
            SmartwatchGestureKind.WRIST_FLICK_IN -> lastFlickMs = maxOf(lastFlickMs ?: t, t)

            SmartwatchGestureKind.SIDE_BUTTON_LONG_PRESS -> lastLongPressMs = maxOf(lastLongPressMs ?: t, t)
        }

        val resolution = resolveAction(current, preset, action)
        _state.value = resolution.state.copy(
            lastAction = action,
            lastGesture = gesture,
            lastEventAtMs = maxOf(current.lastEventAtMs, t),
            lastSuppression = null,
            armRaised = arm.raised,
            armArmed = arm.armed,
            armedForMs = arm.elapsedMs,
            acceptedGestures = current.acceptedGestures + 1,
            totalCommandsEmitted = current.totalCommandsEmitted + resolution.commands.size,
        )
        return WatchDispatchResult(
            accepted = true,
            event = event,
            wrist = wrist,
            gesture = gesture,
            action = action,
            commands = resolution.commands,
        )
    }

    private data class ActionResolution(
        val state: SmartwatchBridgeState,
        val commands: List<AuraCommand>,
    )

    private fun resolveAction(
        current: SmartwatchBridgeState,
        preset: SmartwatchPreset,
        action: SmartwatchAction,
    ): ActionResolution = when (action) {
        SmartwatchAction.SELECT_CONFIRM -> ActionResolution(current, emptyList())

        SmartwatchAction.PLAY_PAUSE -> ActionResolution(
            current,
            listOf(MediaControlCommand(action = MediaAction.TOGGLE)),
        )

        SmartwatchAction.NEXT_WINDOW -> cycleWindow(current, forward = true)

        SmartwatchAction.PREVIOUS_WINDOW -> cycleWindow(current, forward = false)

        // No dedicated protocol command exists for notification dismissal; the
        // host applies the action intent returned in WatchDispatchResult.
        SmartwatchAction.DISMISS_NOTIFICATION -> ActionResolution(current, emptyList())

        SmartwatchAction.VOICE_ORB -> ActionResolution(
            current.copy(voiceOrbOpen = true),
            listOf(
                SetVoicePersonaCommand(
                    voiceId = preset.voiceOrbVoiceId,
                    language = AuraLanguages.normalize(preset.voiceOrbLanguage) ?: "en",
                    spatialCaptions = true,
                ),
            ),
        )

        SmartwatchAction.NONE -> ActionResolution(current, emptyList())
    }

    private fun cycleWindow(current: SmartwatchBridgeState, forward: Boolean): ActionResolution {
        val ids = current.openWindowIds
        if (ids.isEmpty()) return ActionResolution(current, emptyList())
        val currentIndex = ids.indexOf(current.focusedWindowId)
        val targetIndex = when {
            currentIndex < 0 -> if (forward) 0 else ids.lastIndex
            forward -> (currentIndex + 1) % ids.size
            else -> (currentIndex - 1 + ids.size) % ids.size
        }
        val targetId = ids[targetIndex]
        return ActionResolution(
            state = current.copy(focusedWindowId = targetId),
            commands = listOf(FocusWindowCommand(windowId = targetId)),
        )
    }

    // ── Internal: crown scrolling ─────────────────────────────────────────────

    private fun handleCrownScroll(
        current: SmartwatchBridgeState,
        preset: SmartwatchPreset,
        event: CrownScrollEvent,
        wrist: WatchWrist,
        mirrored: Boolean,
    ): WatchDispatchResult {
        val t = event.timestampMs
        val mode = event.mode
        if (event.detents == 0) {
            return suppress(
                current = current,
                event = event,
                wrist = wrist,
                gesture = null,
                reason = SuppressionReason.ZERO_DETENTS,
                crownMode = mode,
                appliedDetents = 0,
            )
        }

        val arm = evaluateArming(preset, t)
        if (arm.failure != null) {
            return suppress(
                current = current,
                event = event,
                wrist = wrist,
                gesture = null,
                reason = arm.failure,
                arm = arm,
                crownMode = mode,
                appliedDetents = 0,
            )
        }

        // 1. Clamp per-event burst, then mirror for wrist orientation.
        val maxDetents = preset.maxDetentsPerEvent
        val clampedRaw = event.detents.coerceIn(-maxDetents, maxDetents)
        val mirroredDetents = if (mirrored) -clampedRaw else clampedRaw
        val rawMagnitude = abs(mirroredDetents)
        val sign = if (mirroredDetents > 0) 1 else -1

        // 2. Velocity estimate (detents/second) with sticky burst start.
        val previousMs = crownLastTimestampMs
        val gapMs = if (previousMs != null) t - previousMs else -1L
        val burstStart = previousMs == null || gapMs <= 0L || gapMs > preset.crownIdleResetMs
        val velocityDps = if (burstStart) {
            // Isolated detents never accelerate; seed velocity for the next event.
            rawMagnitude * 1000f / preset.crownIdleResetMs.coerceAtLeast(1L).toFloat()
        } else {
            val instantaneousDps = rawMagnitude * 1000f / gapMs.toFloat()
            0.4f * crownVelocityDps + 0.6f * instantaneousDps
        }
        crownLastTimestampMs = t
        crownVelocityDps = velocityDps

        // 3. Velocity acceleration factor in [1, crownMaxAcceleration].
        val maxExtra = (preset.crownMaxAcceleration - 1f).coerceAtLeast(0f)
        val excess = if (burstStart || !preset.crownAccelerationEnabled || maxExtra <= 0f) {
            0f
        } else {
            val span = preset.crownAccelerationSpanDps.coerceAtLeast(0.001f)
            ((velocityDps - preset.crownAccelerationThresholdDps) / span).coerceIn(0f, maxExtra)
        }
        val factor = 1f + excess
        val acceleratedMagnitude = maxOf(rawMagnitude, (rawMagnitude * factor).roundToInt())
        val appliedDetents = sign * acceleratedMagnitude

        // 4. Apply to the selected setting.
        val before = crownValueOf(current, mode)
        val after = mode.clamp(before + appliedDetents * mode.detentStep)
        val changed = abs(after - before) > 1e-4f

        if (!changed) {
            val edgeTicks = if (preset.hapticTickEnabled) {
                listOf(
                    buildTick(
                        kind = CrownTickKind.EDGE_BUMP,
                        mode = mode,
                        appliedDetents = 0,
                        rawDetents = mirroredDetents,
                        rawMagnitude = rawMagnitude,
                        acceleratedMagnitude = 0,
                        factor = 1f,
                        before = before,
                        after = before,
                        preset = preset,
                    ),
                )
            } else {
                emptyList()
            }
            return suppress(
                current = current,
                event = event,
                wrist = wrist,
                gesture = null,
                reason = SuppressionReason.AT_RANGE_LIMIT,
                arm = arm,
                hapticTicks = edgeTicks,
                crownMode = mode,
                crownValueBefore = before,
                crownValueAfter = before,
                appliedDetents = 0,
                crownVelocityDps = velocityDps,
            )
        }

        val ticks = if (preset.hapticTickEnabled) {
            listOf(
                buildTick(
                    kind = if (acceleratedMagnitude > rawMagnitude) {
                        CrownTickKind.ACCELERATED_TICK
                    } else {
                        CrownTickKind.TICK
                    },
                    mode = mode,
                    appliedDetents = appliedDetents,
                    rawDetents = mirroredDetents,
                    rawMagnitude = rawMagnitude,
                    acceleratedMagnitude = acceleratedMagnitude,
                    factor = factor,
                    before = before,
                    after = after,
                    preset = preset,
                ),
            )
        } else {
            emptyList()
        }

        val commands: List<AuraCommand> = when (mode) {
            CrownScrollMode.DIMMING -> listOf(
                SetElectrochromicDimmingCommand(
                    level = after.roundToInt().coerceIn(0, 5),
                    auto = false,
                ),
            )

            CrownScrollMode.VOLUME -> listOf(
                AudioControlCommand(volumePercent = after.roundToInt().coerceIn(0, 100)),
            )

            CrownScrollMode.CURVATURE -> listOf(
                ArrangeWorkspaceCommand(layout = current.activeLayout, curvatureDeg = after),
            )

            CrownScrollMode.PAGE_SCROLL -> listOf(
                MediaControlCommand(
                    action = if (appliedDetents > 0) MediaAction.SEEK_FORWARD else MediaAction.SEEK_BACK,
                    seconds = abs(appliedDetents) * preset.pageScrollSecondsPerDetent,
                ),
            )
        }

        _state.value = current.copy(
            dimmingValue = if (mode == CrownScrollMode.DIMMING) after else current.dimmingValue,
            volumeValue = if (mode == CrownScrollMode.VOLUME) after else current.volumeValue,
            curvatureValue = if (mode == CrownScrollMode.CURVATURE) after else current.curvatureValue,
            pageScrollOffset = if (mode == CrownScrollMode.PAGE_SCROLL) after else current.pageScrollOffset,
            crownVelocityDps = velocityDps,
            lastCrownMode = mode,
            lastCrownValue = after,
            lastCrownDetents = appliedDetents,
            lastEventAtMs = maxOf(current.lastEventAtMs, t),
            lastSuppression = null,
            armRaised = arm.raised,
            armArmed = arm.armed,
            armedForMs = arm.elapsedMs,
            acceptedGestures = current.acceptedGestures + 1,
            crownTicksEmitted = current.crownTicksEmitted + ticks.size,
            totalCommandsEmitted = current.totalCommandsEmitted + commands.size,
            lastHapticTick = ticks.lastOrNull() ?: current.lastHapticTick,
        )
        return WatchDispatchResult(
            accepted = true,
            event = event,
            wrist = wrist,
            gesture = null,
            action = null,
            commands = commands,
            hapticTicks = ticks,
            crownMode = mode,
            crownValueBefore = before,
            crownValueAfter = after,
            appliedDetents = appliedDetents,
        )
    }

    private fun crownValueOf(state: SmartwatchBridgeState, mode: CrownScrollMode): Float = when (mode) {
        CrownScrollMode.DIMMING -> state.dimmingValue
        CrownScrollMode.VOLUME -> state.volumeValue
        CrownScrollMode.CURVATURE -> state.curvatureValue
        CrownScrollMode.PAGE_SCROLL -> state.pageScrollOffset
    }

    private fun buildTick(
        kind: CrownTickKind,
        mode: CrownScrollMode,
        appliedDetents: Int,
        rawDetents: Int,
        rawMagnitude: Int,
        acceleratedMagnitude: Int,
        factor: Float,
        before: Float,
        after: Float,
        preset: SmartwatchPreset,
    ): CrownHapticTick {
        crownTickIndex += 1
        val baseDuration = preset.hapticTickBaseDurationMs.coerceIn(2, 50)
        val maxAccel = preset.crownMaxAcceleration.coerceAtLeast(1f)
        val normalizedAcceleration = if (maxAccel > 1f) {
            ((factor - 1f) / (maxAccel - 1f)).coerceIn(0f, 1f)
        } else {
            0f
        }
        val intensity = when (kind) {
            CrownTickKind.TICK -> BASE_TICK_INTENSITY
            CrownTickKind.ACCELERATED_TICK ->
                (BASE_TICK_INTENSITY + 0.5f * normalizedAcceleration).coerceIn(BASE_TICK_INTENSITY, 1f)
            CrownTickKind.EDGE_BUMP -> EDGE_TICK_INTENSITY
        }
        val durationMs = when (kind) {
            CrownTickKind.TICK -> baseDuration
            CrownTickKind.ACCELERATED_TICK ->
                (baseDuration + (acceleratedMagnitude - rawMagnitude).coerceAtLeast(0) * 2)
                    .coerceAtMost(baseDuration + 12)
            CrownTickKind.EDGE_BUMP -> (baseDuration * 2).coerceAtMost(40)
        }
        return CrownHapticTick(
            kind = kind,
            mode = mode,
            detents = appliedDetents,
            rawDetents = rawDetents,
            intensity = intensity,
            durationMs = durationMs,
            valueBefore = before,
            valueAfter = after,
            tickIndex = crownTickIndex,
        )
    }

    // ── Internal: motion guard evaluation & suppression ───────────────────────

    private data class ArmCheck(
        val raised: Boolean,
        val still: Boolean,
        val elapsedMs: Long,
        val armed: Boolean,
        val failure: SuppressionReason?,
    )

    private fun isStill(preset: SmartwatchPreset, sample: WristMotionSample): Boolean =
        abs(sample.angularVelocityDps) <= preset.stillMaxAngularVelocityDps &&
            abs(sample.linearAccelG) <= preset.stillMaxLinearAccelG

    private fun evaluateArming(preset: SmartwatchPreset, nowMs: Long): ArmCheck {
        val sample = lastMotion
        if (sample == null) {
            val failure = if (preset.requireArmRaise) SuppressionReason.ARM_NOT_RAISED else null
            return ArmCheck(
                raised = false,
                still = false,
                elapsedMs = 0L,
                armed = !preset.requireArmRaise,
                failure = failure,
            )
        }
        val fresh = nowMs >= sample.timestampMs && nowMs - sample.timestampMs <= preset.motionSampleStaleMs
        val raised = sample.armRaiseDeg >= preset.armRaiseMinDegrees
        val still = isStill(preset, sample)
        val since = armedSinceMs
        val elapsed = if (since != null) (nowMs - since).coerceAtLeast(0L) else 0L
        val failure = when {
            !fresh || !raised -> SuppressionReason.ARM_NOT_RAISED
            !still -> SuppressionReason.ARM_NOT_STILL
            since == null -> SuppressionReason.ARM_NOT_RAISED
            elapsed < preset.armRaiseStillnessWindowMs -> SuppressionReason.ARM_SETTLING
            else -> null
        }
        val armed = if (!preset.requireArmRaise) true else failure == null
        return ArmCheck(
            raised = raised && fresh,
            still = still,
            elapsedMs = elapsed,
            armed = armed,
            failure = if (preset.requireArmRaise) failure else null,
        )
    }

    private fun suppress(
        current: SmartwatchBridgeState,
        event: SmartwatchEvent,
        wrist: WatchWrist,
        gesture: SmartwatchGestureKind?,
        reason: SuppressionReason,
        arm: ArmCheck? = null,
        hapticTicks: List<CrownHapticTick> = emptyList(),
        crownMode: CrownScrollMode? = null,
        crownValueBefore: Float? = null,
        crownValueAfter: Float? = null,
        appliedDetents: Int? = null,
        crownVelocityDps: Float? = null,
    ): WatchDispatchResult {
        _state.value = current.copy(
            armRaised = arm?.raised ?: current.armRaised,
            armArmed = arm?.armed ?: current.armArmed,
            armedForMs = arm?.elapsedMs ?: current.armedForMs,
            lastEventAtMs = maxOf(current.lastEventAtMs, event.timestampMs),
            lastSuppression = reason,
            lastCrownMode = crownMode ?: current.lastCrownMode,
            lastCrownValue = crownValueAfter ?: current.lastCrownValue,
            lastCrownDetents = appliedDetents ?: current.lastCrownDetents,
            crownVelocityDps = crownVelocityDps ?: current.crownVelocityDps,
            suppressedGestures = current.suppressedGestures + 1,
            crownTicksEmitted = current.crownTicksEmitted + hapticTicks.size,
            lastHapticTick = hapticTicks.lastOrNull() ?: current.lastHapticTick,
        )
        return WatchDispatchResult(
            accepted = false,
            event = event,
            wrist = wrist,
            gesture = gesture,
            action = null,
            commands = emptyList(),
            hapticTicks = hapticTicks,
            crownMode = crownMode,
            crownValueBefore = crownValueBefore,
            crownValueAfter = crownValueAfter,
            appliedDetents = 0,
            suppression = reason,
        )
    }

    private companion object {
        const val BASE_TICK_INTENSITY: Float = 0.5f
        const val EDGE_TICK_INTENSITY: Float = 0.35f
    }
}
