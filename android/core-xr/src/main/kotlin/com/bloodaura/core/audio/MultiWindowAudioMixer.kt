package com.bloodaura.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/**
 * One window's audio source as seen by the XREAL Aura Bose open-ear speakers.
 *
 * @param windowId stable identifier of the spatial window.
 * @param label human-readable title used by mixers / UI.
 * @param baseGain user or app level linear gain for this window before spatial and ducking stages.
 * @param muted hard mute; a muted channel stays silent even when soloed.
 * @param solo isolates this channel whenever any channel in the mixer is soloed.
 * @param isMedia true for video / music / game audio that ducks fully under voice.
 * @param isVoiceChat true for live calls; voice chat ducks by half the dB reduction so callers stay intelligible.
 * @param azimuthDeg horizontal direction of the window in degrees: 0 ahead, +90 right, -90 left, 180 behind.
 * @param distanceMeters distance from the listener in meters; 1.5 m is the 0 dB reference.
 */
data class WindowAudioChannel(
    val windowId: String,
    val label: String = windowId,
    val baseGain: Float = 1f,
    val muted: Boolean = false,
    val solo: Boolean = false,
    val isMedia: Boolean = true,
    val isVoiceChat: Boolean = false,
    val azimuthDeg: Float = 0f,
    val distanceMeters: Float = 1.5f,
)

/**
 * Smooth automatic ducking envelope applied while NeuTTS speaks or the user talks.
 *
 * [currentLinearGain] is the current linear multiplier (1.0 = unity, down to
 * `10^(targetDb / 20)` when fully ducked). [attackMs] is the time to cover 90%
 * of the change toward the ducked gain and [releaseMs] the time to cover 90%
 * of the way back to unity.
 */
data class DuckingEnvelope(
    val active: Boolean = false,
    val targetDb: Float = -14f,
    val attackMs: Int = 60,
    val releaseMs: Int = 320,
    val currentLinearGain: Float = 1f,
)

/** Final linear left/right gains for one window's audio on the Bose open-ear speakers. */
data class SpeakerOutput(
    val windowId: String,
    val leftGain: Float,
    val rightGain: Float,
) {
    val isSilent: Boolean get() = leftGain <= 0f && rightGain <= 0f
}

/**
 * Multi-window spatial audio mixer for the Bose open-ear speakers.
 *
 * Each window's final linear gain is the product of:
 *  1. base gain (clamped to `[0, MAX_BASE_GAIN]`),
 *  2. mute / solo audibility,
 *  3. distance attenuation (`20 * log10(1.5 / distance)` dB, clamped to `[-24, +6]` dB),
 *  4. focus-gaze bias: `+3` dB to the focused panel and `-4` dB to peripheral panels,
 *  5. automatic voice ducking envelope (full for media, half-dB for voice chat, none for other channels).
 *
 * The mono gain is then constant-power panned by `sin(azimuthDeg)` into left/right
 * speaker gains, so `left^2 + right^2 == monoGain^2` for every azimuth.
 */
class MultiWindowAudioMixer(
    initialChannels: List<WindowAudioChannel> = emptyList(),
    duckingTargetDb: Float = DEFAULT_DUCK_TARGET_DB,
    duckAttackMs: Int = DEFAULT_DUCK_ATTACK_MS,
    duckReleaseMs: Int = DEFAULT_DUCK_RELEASE_MS,
) {
    private val channelMap = LinkedHashMap<String, WindowAudioChannel>()
    private var focusId: String? = null
    private var _envelope = DuckingEnvelope(
        active = false,
        targetDb = if (duckingTargetDb.isFinite()) {
            duckingTargetDb.coerceIn(MIN_DUCK_TARGET_DB, 0f)
        } else {
            DEFAULT_DUCK_TARGET_DB
        },
        attackMs = duckAttackMs.coerceAtLeast(0),
        releaseMs = duckReleaseMs.coerceAtLeast(0),
        currentLinearGain = 1f,
    )

    init {
        initialChannels.forEach { channel ->
            require(channel.windowId.isNotBlank()) { "windowId must not be blank" }
            channelMap[channel.windowId] = channel
        }
    }

    /** Current ducking envelope state. */
    val envelope: DuckingEnvelope get() = _envelope

    /** True while NeuTTS or the user is speaking and media should be ducked. */
    val voiceActive: Boolean get() = _envelope.active

    /** Window currently targeted by gaze focus, if any. */
    val focusedWindowId: String? get() = focusId

    /** True when at least one channel is soloed. */
    val soloActive: Boolean get() = channelMap.values.any { it.solo }

    /** All channels in insertion order. */
    val channels: List<WindowAudioChannel> get() = channelMap.values.toList()

    fun channel(windowId: String): WindowAudioChannel? = channelMap[windowId]

    /** Adds a channel or replaces the existing channel with the same window id. */
    fun upsertChannel(channel: WindowAudioChannel) {
        require(channel.windowId.isNotBlank()) { "windowId must not be blank" }
        channelMap[channel.windowId] = channel
    }

    fun removeChannel(windowId: String): Boolean {
        val removed = channelMap.remove(windowId) != null
        if (removed && focusId == windowId) focusId = null
        return removed
    }

    fun updateChannel(windowId: String, transform: (WindowAudioChannel) -> WindowAudioChannel): Boolean {
        val current = channelMap[windowId] ?: return false
        channelMap[windowId] = transform(current).copy(windowId = windowId)
        return true
    }

    fun setMuted(windowId: String, muted: Boolean): Boolean =
        updateChannel(windowId) { it.copy(muted = muted) }

    fun setSolo(windowId: String, solo: Boolean): Boolean =
        updateChannel(windowId) { it.copy(solo = solo) }

    fun setBaseGain(windowId: String, gain: Float): Boolean =
        updateChannel(windowId) { it.copy(baseGain = gain) }

    fun clearSolo() {
        channelMap.keys.toList().forEach { id ->
            channelMap[id] = channelMap.getValue(id).copy(solo = false)
        }
    }

    /** Sets which window the user is looking at; null clears the gaze bias. */
    fun setFocusedWindow(windowId: String?) {
        focusId = windowId?.takeIf { it.isNotBlank() }
    }

    /** Starts or ends voice activity (NeuTTS speaking or user talking). */
    fun setVoiceActive(active: Boolean) {
        if (_envelope.active == active) return
        _envelope = _envelope.copy(active = active)
    }

    /** Advances the ducking envelope by [dtMs] milliseconds. */
    fun step(dtMs: Long) = step(dtMs.toFloat())

    /**
     * Advances the ducking envelope by [dtMs] milliseconds.
     *
     * Attack and release are exponential in linear gain with a time constant
     * chosen so the parameter duration covers 90% of the remaining change.
     * Non-positive or non-finite deltas leave the envelope unchanged.
     */
    fun step(dtMs: Float) {
        if (!dtMs.isFinite() || dtMs <= 0f) return
        val env = _envelope
        val targetLinear = if (env.active) dbToLinear(env.targetDb) else 1f
        val durationMs = if (env.active) env.attackMs.toFloat() else env.releaseMs.toFloat()
        val current = env.currentLinearGain
        val next = if (durationMs <= 0f) {
            targetLinear
        } else {
            val tau = durationMs / LN_10
            val alpha = 1f - exp(-dtMs / tau)
            current + (targetLinear - current) * alpha
        }
        val bounded = next.coerceIn(0f, 1f)
        val settled = if (abs(targetLinear - bounded) <= SNAP_EPSILON) targetLinear else bounded
        _envelope = env.copy(currentLinearGain = settled)
    }

    /** Linear ducking multiplier applied to [channel] by the current envelope. */
    fun duckingGainFor(channel: WindowAudioChannel): Float =
        duckingFactor(channel, _envelope.currentLinearGain)

    /**
     * Effective mono linear gain for a window after base gain, mute/solo,
     * distance, gaze focus and voice ducking (before stereo panning).
     * Returns `0` for unknown windows.
     */
    fun effectiveLinearGain(windowId: String): Float {
        val channel = channelMap[windowId] ?: return 0f
        val focusedId = focusId
        return computeMonoGain(
            channel = channel,
            hasSolo = channelMap.values.any { it.solo },
            focusedId = focusedId,
            focusPresent = focusedId != null && channelMap.containsKey(focusedId),
            envelope = _envelope,
        )
    }

    /** Final linear left/right speaker gains for a single window, or null if unknown. */
    fun outputFor(windowId: String): SpeakerOutput? {
        val channel = channelMap[windowId] ?: return null
        val focusedId = focusId
        return computeOutput(
            channel = channel,
            hasSolo = channelMap.values.any { it.solo },
            focusedId = focusedId,
            focusPresent = focusedId != null && channelMap.containsKey(focusedId),
            envelope = _envelope,
        )
    }

    /** Final linear left/right speaker gains for every window in insertion order. */
    fun render(): List<SpeakerOutput> {
        val hasSolo = channelMap.values.any { it.solo }
        val focusedId = focusId
        val focusPresent = focusedId != null && channelMap.containsKey(focusedId)
        val env = _envelope
        return channelMap.values.map { channel ->
            computeOutput(channel, hasSolo, focusedId, focusPresent, env)
        }
    }

    private fun computeOutput(
        channel: WindowAudioChannel,
        hasSolo: Boolean,
        focusedId: String?,
        focusPresent: Boolean,
        envelope: DuckingEnvelope,
    ): SpeakerOutput {
        val mono = computeMonoGain(channel, hasSolo, focusedId, focusPresent, envelope)
        if (mono <= 0f) return SpeakerOutput(channel.windowId, 0f, 0f)
        val azimuth = if (channel.azimuthDeg.isFinite()) channel.azimuthDeg else 0f
        val pan = sin(Math.toRadians(azimuth.toDouble())).toFloat().coerceIn(-1f, 1f)
        val angle = (pan + 1f) * QUARTER_PI
        val left = (mono * cos(angle)).coerceIn(0f, MAX_LINEAR_GAIN)
        val right = (mono * sin(angle)).coerceIn(0f, MAX_LINEAR_GAIN)
        return SpeakerOutput(channel.windowId, left, right)
    }

    private fun computeMonoGain(
        channel: WindowAudioChannel,
        hasSolo: Boolean,
        focusedId: String?,
        focusPresent: Boolean,
        envelope: DuckingEnvelope,
    ): Float {
        if (!isAudible(channel, hasSolo)) return 0f
        val base = if (channel.baseGain.isFinite()) {
            channel.baseGain.coerceIn(0f, MAX_BASE_GAIN)
        } else {
            0f
        }
        if (base <= 0f) return 0f
        val focusDb = when {
            !focusPresent || focusedId == null -> 0f
            channel.windowId == focusedId -> FOCUS_BOOST_DB
            else -> PERIPHERAL_ATTEN_DB
        }
        val totalDb = distanceGainDb(channel) + focusDb
        val linear = base * dbToLinear(totalDb) * duckingFactor(channel, envelope.currentLinearGain)
        return if (linear.isFinite()) linear.coerceIn(0f, MAX_LINEAR_GAIN) else 0f
    }

    private fun isAudible(channel: WindowAudioChannel, hasSolo: Boolean): Boolean =
        !channel.muted && (!hasSolo || channel.solo)

    private fun distanceGainDb(channel: WindowAudioChannel): Float {
        val raw = channel.distanceMeters
        val distance = if (raw.isFinite()) {
            raw.coerceAtLeast(MIN_DISTANCE_METERS)
        } else {
            REFERENCE_DISTANCE_METERS
        }
        val db = 20.0 * log10((REFERENCE_DISTANCE_METERS / distance).toDouble())
        return db.toFloat().coerceIn(MIN_DISTANCE_DB, MAX_DISTANCE_DB)
    }

    private fun duckingFactor(channel: WindowAudioChannel, currentDuckLinear: Float): Float {
        val g = if (currentDuckLinear.isFinite()) currentDuckLinear.coerceIn(0f, 1f) else 1f
        if (g >= 1f) return 1f
        return when {
            channel.isMedia -> g
            channel.isVoiceChat -> g.pow(VOICE_CHAT_DUCK_FACTOR)
            else -> 1f
        }
    }

    companion object {
        const val FOCUS_BOOST_DB = 3f
        const val PERIPHERAL_ATTEN_DB = -4f

        const val DEFAULT_DUCK_TARGET_DB = -14f
        const val DEFAULT_DUCK_ATTACK_MS = 60
        const val DEFAULT_DUCK_RELEASE_MS = 320
        const val MIN_DUCK_TARGET_DB = -60f

        /** Voice chat ducks by half the dB reduction (amplitude exponent 0.5 => -7 dB at -14 dB). */
        const val VOICE_CHAT_DUCK_FACTOR = 0.5f

        const val REFERENCE_DISTANCE_METERS = 1.5f
        const val MIN_DISTANCE_METERS = 0.2f
        const val MIN_DISTANCE_DB = -24f
        const val MAX_DISTANCE_DB = 6f

        const val MAX_BASE_GAIN = 2f
        const val MAX_LINEAR_GAIN = 2f

        private const val SNAP_EPSILON = 1e-4f
        private val LN_10 = ln(10f)
        private val QUARTER_PI = PI.toFloat() / 4f

        fun dbToLinear(db: Float): Float =
            if (db.isFinite()) 10.0.pow(db / 20.0).toFloat() else 0f

        fun linearToDb(linear: Float): Float =
            if (linear > 0f && linear.isFinite()) (20.0 * log10(linear.toDouble())).toFloat() else Float.NEGATIVE_INFINITY
    }
}
