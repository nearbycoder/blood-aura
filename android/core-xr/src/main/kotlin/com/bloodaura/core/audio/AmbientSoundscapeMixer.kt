package com.bloodaura.core.audio

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Ambient stems available to the spatial focus / travel soundscape engine. */
@Serializable
enum class AmbientStem {
    RAIN_WINDOW,
    CABIN_HUM,
    BROWN_NOISE,
    LOFI_LIBRARY,
    OCEAN_SURF,
    OBSIDIAN_DRONE,
}

/** Curated soundscape scenes shipped with the Aura headset. */
@Serializable
enum class AmbientPreset {
    DEEP_WORK,
    RED_EYE_FLIGHT,
    ZEN_GARDEN,
    NIGHT_CODING,
    SILENT,
}

/** Interpolation shape used when fading a stem's gain toward a new target. */
@Serializable
enum class CrossfadeCurve {
    /** Amplitude moves linearly from the start gain to the target gain. */
    LINEAR,

    /**
     * Constant-power (equal-power) interpolation: `sqrt((1 - t) * a^2 + t * b^2)`.
     * When one stem fades out while another fades in over the same duration,
     * the summed output power stays constant across the entire crossfade.
     */
    EQUAL_POWER,
}

/**
 * One stem's target level and 3D placement inside a persisted preset.
 *
 * @param gain linear gain in `[0, 1]`.
 * @param azimuthDeg horizontal direction in degrees: 0 ahead, +90 right,
 *   -90 left, 180 behind. Normalized to `[-180, 180]`.
 * @param elevationDeg vertical angle in degrees: +90 overhead, -90 below.
 *   Clamped to `[-90, 90]`.
 */
@Serializable
data class AmbientStemSetting(
    val stem: AmbientStem,
    val gain: Float = 0f,
    val azimuthDeg: Float = 0f,
    val elevationDeg: Float = 0f,
)

/**
 * Serializable soundscape preset that can be exchanged with the rest of the
 * Aura app as JSON.
 */
@Serializable
data class AmbientSoundscapePreset(
    val name: String,
    val stems: List<AmbientStemSetting>,
    val crossfadeMs: Int = AmbientSoundscapeMixer.DEFAULT_CROSSFADE_MS,
    val curve: CrossfadeCurve = CrossfadeCurve.EQUAL_POWER,
    val duckTargetDb: Float = AmbientSoundscapeMixer.DUCK_TARGET_DB,
)

/**
 * Rendered state of a single stem at the current mixer time.
 *
 * [currentGain] is the post-crossfade, pre-duck amplitude. [leftGain] and
 * [rightGain] are the final per-ear linear gains including voice ducking and
 * constant-power spatial panning, so `leftGain^2 + rightGain^2` equals
 * `(currentGain * duckingGain)^2` for every azimuth / elevation.
 */
data class AmbientStemState(
    val stem: AmbientStem,
    val currentGain: Float,
    val targetGain: Float,
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val leftGain: Float,
    val rightGain: Float,
    val isFading: Boolean,
)

/** Built-in definitions for the five curated ambient soundscape presets. */
object AmbientSoundscapePresets {
    /** All curated presets in enum order. */
    val all: List<AmbientSoundscapePreset>
        get() = AmbientPreset.entries.map(::preset)

    /** Returns the complete built-in definition for [id]. */
    fun preset(id: AmbientPreset): AmbientSoundscapePreset = when (id) {
        AmbientPreset.DEEP_WORK -> completePreset(
            name = "Deep Work",
            setting(AmbientStem.RAIN_WINDOW, 0.28f, -38f),
            setting(AmbientStem.BROWN_NOISE, 0.32f, 0f),
            setting(AmbientStem.LOFI_LIBRARY, 0.16f, 34f),
            setting(AmbientStem.OBSIDIAN_DRONE, 0.14f, 0f, 18f),
        )

        AmbientPreset.RED_EYE_FLIGHT -> completePreset(
            name = "Red Eye Flight",
            setting(AmbientStem.CABIN_HUM, 0.34f, 0f),
            setting(AmbientStem.BROWN_NOISE, 0.24f, -25f),
            setting(AmbientStem.RAIN_WINDOW, 0.12f, 45f),
            setting(AmbientStem.LOFI_LIBRARY, 0.10f, 25f),
            setting(AmbientStem.OBSIDIAN_DRONE, 0.08f, 0f, 12f),
        )

        AmbientPreset.ZEN_GARDEN -> completePreset(
            name = "Zen Garden",
            setting(AmbientStem.OCEAN_SURF, 0.38f, -28f),
            setting(AmbientStem.RAIN_WINDOW, 0.30f, 32f),
            setting(AmbientStem.BROWN_NOISE, 0.14f, 0f),
            setting(AmbientStem.OBSIDIAN_DRONE, 0.10f, 0f, 15f),
        )

        AmbientPreset.NIGHT_CODING -> completePreset(
            name = "Night Coding",
            setting(AmbientStem.LOFI_LIBRARY, 0.38f, 0f),
            setting(AmbientStem.RAIN_WINDOW, 0.26f, -40f),
            setting(AmbientStem.OBSIDIAN_DRONE, 0.18f, 38f),
            setting(AmbientStem.BROWN_NOISE, 0.16f, 0f),
        )

        AmbientPreset.SILENT -> completePreset(name = "Silent")
    }

    /** Convenience lookup of one stem's target setting inside a built-in preset. */
    fun settingFor(id: AmbientPreset, stem: AmbientStem): AmbientStemSetting =
        preset(id).stems.firstOrNull { it.stem == stem } ?: AmbientStemSetting(stem)

    private fun setting(
        stem: AmbientStem,
        gain: Float,
        azimuthDeg: Float = 0f,
        elevationDeg: Float = 0f,
    ) = AmbientStemSetting(stem, gain, azimuthDeg, elevationDeg)

    private fun completePreset(
        name: String,
        vararg active: AmbientStemSetting,
    ): AmbientSoundscapePreset {
        val byStem = active.associateBy { it.stem }
        return AmbientSoundscapePreset(
            name = name,
            stems = AmbientStem.entries.map { stem ->
                byStem[stem] ?: AmbientStemSetting(stem, gain = 0f)
            },
        )
    }
}

/**
 * Multi-stem spatial focus & travel soundscape engine for Blood Aura.
 *
 * Every stem has a clamped `[0, 1]` target gain, a 3D position (azimuth and
 * elevation), and an independent crossfade timeline. Calling [tick] advances
 * all crossfades and the automatic NeuTTS ducking envelope:
 *
 *  - **Crossfades** use either [CrossfadeCurve.LINEAR] or constant-power
 *    [CrossfadeCurve.EQUAL_POWER], over the duration passed to
 *    [applyPreset] / [setStemGain] (defaulting to [crossfadeMs]).
 *  - **Voice ducking** smoothly attenuates every stem by [duckTargetDb]
 *    (default `-12 dB`) whenever [setVoiceSpeaking] is active, then releases
 *    back to unity. Attack/release are exponential with a 90% settling time
 *    equal to [duckAttackMs] / [duckReleaseMs].
 *  - **Spatial panning** projects the stem's 3D direction onto the interaural
 *    axis (`cos(elevation) * sin(azimuth)`) and applies constant-power
 *    left/right panning.
 *
 * Presets can be exported and restored as JSON via [exportPresetJson],
 * [importPresetJson], [presetToJson], [presetFromJson], and
 * [currentPresetSnapshot].
 */
class AmbientSoundscapeMixer(
    initialPreset: AmbientPreset? = AmbientPreset.SILENT,
    crossfadeCurve: CrossfadeCurve = CrossfadeCurve.EQUAL_POWER,
    crossfadeMs: Int = DEFAULT_CROSSFADE_MS,
    duckTargetDb: Float = DUCK_TARGET_DB,
    duckAttackMs: Int = DEFAULT_DUCK_ATTACK_MS,
    duckReleaseMs: Int = DEFAULT_DUCK_RELEASE_MS,
) {
    private class StemState(
        var currentGain: Float = 0f,
        var startGain: Float = 0f,
        var targetGain: Float = 0f,
        var elapsedMs: Float = 0f,
        var durationMs: Float = 0f,
        var azimuthDeg: Float = 0f,
        var elevationDeg: Float = 0f,
    ) {
        val isFading: Boolean get() = elapsedMs < durationMs
    }

    private val stemStates: Map<AmbientStem, StemState> =
        AmbientStem.entries.associateWith { StemState() }

    /** Curve applied to subsequent gain crossfades. */
    var crossfadeCurve: CrossfadeCurve = crossfadeCurve
        private set

    /** Default crossfade duration in milliseconds for preset changes / gain edits. */
    var crossfadeMs: Int = sanitizeFadeMs(crossfadeMs)
        private set

    /** Ducking depth applied while NeuTTS is speaking, in dB (default `-12 dB`). */
    var duckTargetDb: Float = sanitizeDuckTargetDb(duckTargetDb)
        private set

    private val duckAttackMs: Int = duckAttackMs.coerceAtLeast(0)
    private val duckReleaseMs: Int = duckReleaseMs.coerceAtLeast(0)

    private var duckCurrentGain: Float = 1f
    private var _voiceSpeaking: Boolean = false
    private var _currentPreset: AmbientPreset? = null

    init {
        if (initialPreset != null) applyPreset(initialPreset, fadeMs = 0)
    }

    /** Last built-in preset applied, or null when the mix has been customized. */
    val currentPreset: AmbientPreset? get() = _currentPreset

    /** True while NeuTTS voice assistant audio is active. */
    val voiceSpeaking: Boolean get() = _voiceSpeaking

    /** Current linear ducking multiplier (1.0 = not ducked). */
    val duckingGain: Float get() = duckCurrentGain

    /** True when any stem still has an in-flight gain crossfade. */
    val isFading: Boolean get() = stemStates.values.any { it.isFading }

    /** Applies a built-in curated preset, crossfading over [fadeMs]. */
    fun applyPreset(preset: AmbientPreset, fadeMs: Int = crossfadeMs) {
        val definition = AmbientSoundscapePresets.preset(preset)
        val byStem = definition.stems.associateBy { it.stem }
        val duration = sanitizeFadeMs(fadeMs)
        AmbientStem.entries.forEach { stem ->
            val setting = byStem[stem]
            applyStemTarget(
                state = stemStates.getValue(stem),
                targetGain = sanitizeGain(setting?.gain ?: 0f),
                azimuthDeg = normalizeAzimuth(setting?.azimuthDeg ?: 0f),
                elevationDeg = clampElevation(setting?.elevationDeg ?: 0f),
                durationMs = duration,
            )
        }
        _currentPreset = preset
    }

    /**
     * Applies a custom (e.g. JSON-restored) preset. Stems missing from
     * [preset] are faded to silence. The preset's curve, crossfade duration,
     * and duck target depth are adopted as the mixer's new defaults.
     */
    fun applyPreset(preset: AmbientSoundscapePreset, fadeMs: Int? = null) {
        require(preset.name.isNotBlank()) { "Preset name must not be blank" }
        val byStem = LinkedHashMap<AmbientStem, AmbientStemSetting>()
        preset.stems.forEach { raw ->
            require(byStem.put(raw.stem, raw) == null) {
                "Duplicate stem ${raw.stem} in preset '${preset.name}'"
            }
        }
        crossfadeCurve = preset.curve
        val sanitizedFade = sanitizeFadeMs(preset.crossfadeMs)
        crossfadeMs = sanitizedFade
        duckTargetDb = sanitizeDuckTargetDb(preset.duckTargetDb)
        val duration = fadeMs?.let(::sanitizeFadeMs) ?: sanitizedFade
        AmbientStem.entries.forEach { stem ->
            val setting = byStem[stem]
            applyStemTarget(
                state = stemStates.getValue(stem),
                targetGain = sanitizeGain(setting?.gain ?: 0f),
                azimuthDeg = normalizeAzimuth(setting?.azimuthDeg ?: 0f),
                elevationDeg = clampElevation(setting?.elevationDeg ?: 0f),
                durationMs = duration,
            )
        }
        _currentPreset = null
    }

    /** Directly targets a built-in preset with an explicit curve switch. */
    fun setCrossfadeCurve(curve: CrossfadeCurve) {
        crossfadeCurve = curve
    }

    /** Sets one stem's target gain with a smooth fade; out-of-range values are clamped. */
    fun setStemGain(stem: AmbientStem, gain: Float, fadeMs: Int = crossfadeMs) {
        val state = stemStates.getValue(stem)
        startFade(state, sanitizeGain(gain), sanitizeFadeMs(fadeMs))
        _currentPreset = null
    }

    /** Sets a stem's horizontal placement, normalized to `[-180, 180]`. */
    fun setStemAzimuth(stem: AmbientStem, azimuthDeg: Float) {
        stemStates.getValue(stem).azimuthDeg = normalizeAzimuth(azimuthDeg)
        _currentPreset = null
    }

    /** Sets a stem's vertical placement, clamped to `[-90, 90]`. */
    fun setStemElevation(stem: AmbientStem, elevationDeg: Float) {
        stemStates.getValue(stem).elevationDeg = clampElevation(elevationDeg)
        _currentPreset = null
    }

    fun setStemPosition(stem: AmbientStem, azimuthDeg: Float, elevationDeg: Float = 0f) {
        val state = stemStates.getValue(stem)
        state.azimuthDeg = normalizeAzimuth(azimuthDeg)
        state.elevationDeg = clampElevation(elevationDeg)
        _currentPreset = null
    }

    /** Starts / ends NeuTTS voice activity, driving the smooth ducking envelope. */
    fun setVoiceSpeaking(speaking: Boolean) {
        _voiceSpeaking = speaking
    }

    /** Alias for [setVoiceSpeaking] matching the multi-window mixer terminology. */
    fun setVoiceActive(active: Boolean) = setVoiceSpeaking(active)

    /** Advances all crossfades and the ducking envelope by [deltaMs] milliseconds. */
    fun tick(deltaMs: Long) = tick(deltaMs.toFloat())

    /**
     * Advances all crossfades and the ducking envelope by [deltaMs] milliseconds.
     * Non-positive or non-finite deltas are ignored.
     */
    fun tick(deltaMs: Float) {
        if (!deltaMs.isFinite() || deltaMs <= 0f) return
        stemStates.values.forEach { state ->
            if (state.isFading) {
                state.elapsedMs = min(state.durationMs, state.elapsedMs + deltaMs)
                val t = if (state.durationMs <= 0f) {
                    1f
                } else {
                    (state.elapsedMs / state.durationMs).coerceIn(0f, 1f)
                }
                state.currentGain = if (t >= 1f) {
                    state.targetGain
                } else {
                    interpolateGain(state.startGain, state.targetGain, t, crossfadeCurve)
                }
            }
        }
        stepDucking(deltaMs)
    }

    fun currentGain(stem: AmbientStem): Float = stemStates.getValue(stem).currentGain

    fun targetGain(stem: AmbientStem): Float = stemStates.getValue(stem).targetGain

    fun azimuthDeg(stem: AmbientStem): Float = stemStates.getValue(stem).azimuthDeg

    fun elevationDeg(stem: AmbientStem): Float = stemStates.getValue(stem).elevationDeg

    /** Rendered state for one stem including ducking and spatial panning. */
    fun outputFor(stem: AmbientStem): AmbientStemState =
        buildState(stem, stemStates.getValue(stem))

    /** Rendered state for every stem in enum order. */
    fun snapshot(): List<AmbientStemState> =
        AmbientStem.entries.map { stem -> buildState(stem, stemStates.getValue(stem)) }

    /** Exports the mixer's current target mix as a JSON preset. */
    fun exportPresetJson(name: String? = null): String =
        presetToJson(currentPresetSnapshot(name))

    /**
     * Parses a JSON preset and optionally applies it to this mixer.
     * @param fadeMs when non-null, overrides the preset's own crossfade duration.
     */
    fun importPresetJson(
        jsonText: String,
        apply: Boolean = true,
        fadeMs: Int? = null,
    ): AmbientSoundscapePreset {
        val preset = presetFromJson(jsonText)
        if (apply) applyPreset(preset, fadeMs)
        return preset
    }

    /** Captures the current target mix as a portable [AmbientSoundscapePreset]. */
    fun currentPresetSnapshot(name: String? = null): AmbientSoundscapePreset {
        val resolvedName = name?.trim()?.takeIf { it.isNotBlank() }
            ?: _currentPreset?.let { AmbientSoundscapePresets.preset(it).name }
            ?: DEFAULT_PRESET_NAME
        return AmbientSoundscapePreset(
            name = resolvedName,
            stems = AmbientStem.entries.map { stem ->
                val state = stemStates.getValue(stem)
                AmbientStemSetting(
                    stem = stem,
                    gain = state.targetGain,
                    azimuthDeg = state.azimuthDeg,
                    elevationDeg = state.elevationDeg,
                )
            },
            crossfadeMs = crossfadeMs,
            curve = crossfadeCurve,
            duckTargetDb = duckTargetDb,
        )
    }

    private fun applyStemTarget(
        state: StemState,
        targetGain: Float,
        azimuthDeg: Float,
        elevationDeg: Float,
        durationMs: Int,
    ) {
        state.azimuthDeg = azimuthDeg
        state.elevationDeg = elevationDeg
        startFade(state, targetGain, durationMs)
    }

    private fun startFade(state: StemState, target: Float, durationMs: Int) {
        val from = state.currentGain
        state.startGain = from
        state.targetGain = target
        state.elapsedMs = 0f
        state.durationMs = durationMs.toFloat()
        if (durationMs <= 0) {
            state.currentGain = target
        }
    }

    private fun stepDucking(deltaMs: Float) {
        val target = if (_voiceSpeaking) dbToLinear(duckTargetDb) else 1f
        val durationMs = if (_voiceSpeaking) duckAttackMs.toFloat() else duckReleaseMs.toFloat()
        val next = if (durationMs <= 0f) {
            target
        } else {
            val tau = durationMs / LN_10
            val alpha = 1f - exp(-deltaMs / tau)
            duckCurrentGain + (target - duckCurrentGain) * alpha
        }
        val bounded = next.coerceIn(0f, 1f)
        duckCurrentGain = if (abs(target - bounded) <= SNAP_EPSILON) target else bounded
    }

    private fun buildState(stem: AmbientStem, state: StemState): AmbientStemState {
        val mono = (state.currentGain * duckCurrentGain).coerceIn(0f, 1f)
        val azimuthRad = Math.toRadians(state.azimuthDeg.toDouble())
        val elevationRad = Math.toRadians(state.elevationDeg.toDouble())
        val pan = (cos(elevationRad) * sin(azimuthRad)).coerceIn(-1.0, 1.0).toFloat()
        val angle = (pan + 1f) * QUARTER_PI
        val left = (mono * cos(angle)).coerceIn(0f, 1f)
        val right = (mono * sin(angle)).coerceIn(0f, 1f)
        return AmbientStemState(
            stem = stem,
            currentGain = state.currentGain,
            targetGain = state.targetGain,
            azimuthDeg = state.azimuthDeg,
            elevationDeg = state.elevationDeg,
            leftGain = left,
            rightGain = right,
            isFading = state.isFading,
        )
    }

    companion object {
        const val DUCK_TARGET_DB = -12f
        const val DEFAULT_CROSSFADE_MS = 800
        const val DEFAULT_DUCK_ATTACK_MS = 80
        const val DEFAULT_DUCK_RELEASE_MS = 420
        const val MIN_DUCK_TARGET_DB = -60f
        const val MAX_CROSSFADE_MS = 60_000
        const val DEFAULT_PRESET_NAME = "custom"

        private const val SNAP_EPSILON = 1e-4f
        private val LN_10 = ln(10f)
        private val QUARTER_PI = (PI / 4.0).toFloat()

        private val presetJson = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        fun dbToLinear(db: Float): Float =
            if (db.isFinite()) 10.0.pow(db / 20.0).toFloat() else 0f

        fun linearToDb(linear: Float): Float =
            if (linear > 0f && linear.isFinite()) {
                (20.0 * log10(linear.toDouble())).toFloat()
            } else {
                Float.NEGATIVE_INFINITY
            }

        fun presetToJson(preset: AmbientSoundscapePreset): String =
            presetJson.encodeToString(preset)

        /**
         * Decodes and sanitizes a preset JSON document. Throws
         * [IllegalArgumentException] on malformed JSON, blank names, or
         * duplicate stems; out-of-range gains / angles are clamped.
         */
        fun presetFromJson(jsonText: String): AmbientSoundscapePreset {
            val decoded = try {
                presetJson.decodeFromString<AmbientSoundscapePreset>(jsonText)
            } catch (error: Exception) {
                throw IllegalArgumentException("Invalid ambient soundscape preset JSON", error)
            }
            require(decoded.name.isNotBlank()) { "Preset name must not be blank" }
            val seen = HashSet<AmbientStem>()
            val stems = decoded.stems.map { raw ->
                require(seen.add(raw.stem)) {
                    "Duplicate stem ${raw.stem} in preset '${decoded.name}'"
                }
                raw.copy(
                    gain = sanitizeGain(raw.gain),
                    azimuthDeg = normalizeAzimuth(raw.azimuthDeg),
                    elevationDeg = clampElevation(raw.elevationDeg),
                )
            }
            return decoded.copy(
                name = decoded.name.trim(),
                stems = stems,
                crossfadeMs = sanitizeFadeMs(decoded.crossfadeMs),
                duckTargetDb = sanitizeDuckTargetDb(decoded.duckTargetDb),
            )
        }

        private fun sanitizeGain(gain: Float): Float =
            if (gain.isFinite()) gain.coerceIn(0f, 1f) else 0f

        private fun sanitizeFadeMs(fadeMs: Int): Int =
            fadeMs.coerceIn(0, MAX_CROSSFADE_MS)

        private fun sanitizeDuckTargetDb(db: Float): Float =
            if (db.isFinite()) db.coerceIn(MIN_DUCK_TARGET_DB, 0f) else DUCK_TARGET_DB

        private fun normalizeAzimuth(azimuthDeg: Float): Float {
            if (!azimuthDeg.isFinite()) return 0f
            var normalized = ((azimuthDeg % 360f) + 360f) % 360f
            if (normalized > 180f) normalized -= 360f
            return if (normalized == -0f) 0f else normalized
        }

        private fun clampElevation(elevationDeg: Float): Float =
            if (elevationDeg.isFinite()) elevationDeg.coerceIn(-90f, 90f) else 0f

        private fun interpolateGain(
            start: Float,
            target: Float,
            t: Float,
            curve: CrossfadeCurve,
        ): Float = when (curve) {
            CrossfadeCurve.LINEAR -> start + (target - start) * t
            CrossfadeCurve.EQUAL_POWER -> {
                val power = (1f - t) * start * start + t * target * target
                sqrt(power.coerceAtLeast(0f)).coerceIn(0f, 1f)
            }
        }
    }
}
