package com.bloodaura.voice.stt

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.io.Closeable
import java.util.ArrayDeque
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Canonical streaming STT sample rate for Whisper / Sherpa-ONNX models. */
const val STT_SAMPLE_RATE_HZ: Int = 16_000

/** Samples per 20 ms frame at [STT_SAMPLE_RATE_HZ]. */
const val STT_FRAME_SAMPLES: Int = 320

/** Duration of one [STT_FRAME_SAMPLES] frame in milliseconds. */
const val STT_FRAME_DURATION_MS: Long = 20L

/**
 * On-device Whisper GGML / Sherpa-ONNX model tiers tuned for the Snapdragon
 * Reality Elite (48 TOPS NPU + ARM64 CPU). Sizes are quantized Q5_0/Q5_K
 * footprints; latencies are warm per-frame / per-utterance decode estimates.
 */
@Serializable
enum class WhisperModelTier(
    val sizeMb: Int,
    val latencyMs: Int,
    val streaming: Boolean,
    val displayName: String,
) {
    TINY_Q5(
        sizeMb = 39,
        latencyMs = 45,
        streaming = false,
        displayName = "Whisper Tiny Q5",
    ),
    BASE_Q5(
        sizeMb = 74,
        latencyMs = 85,
        streaming = false,
        displayName = "Whisper Base Q5",
    ),
    SMALL_Q5(
        sizeMb = 190,
        latencyMs = 180,
        streaming = false,
        displayName = "Whisper Small Q5",
    ),
    SHERPA_TRANSDUCER_STREAMING(
        sizeMb = 65,
        latencyMs = 22,
        streaming = true,
        displayName = "Sherpa-ONNX Streaming Transducer",
    ),
    ;

    val modelSizeMb: Int get() = sizeMb
    val estimatedLatencyMs: Int get() = latencyMs
    val isStreaming: Boolean get() = streaming
    val supportsNpu: Boolean get() = true

    companion object {
        const val TARGET_ACCELERATOR: String =
            "Snapdragon Reality Elite 48 TOPS NPU / ARM64 CPU"

        /** Resolves an enum name (case/underscore tolerant). */
        fun fromName(raw: String?): WhisperModelTier? {
            val key = raw?.trim()?.uppercase()?.replace('-', '_')?.replace(' ', '_')
                ?: return null
            return entries.firstOrNull { it.name == key }
        }

        /** Lowest-latency tier that fits inside [maxSizeMb] (defaults to TINY). */
        fun bestFitWithin(maxSizeMb: Int): WhisperModelTier {
            val fitting = entries.filter { it.sizeMb <= maxSizeMb }
            return fitting.minByOrNull { it.latencyMs } ?: TINY_Q5
        }
    }
}

/**
 * Energy + Zero-Crossing-Rate VAD endpointer configuration.
 *
 * Defaults target conversational voice commands at 16 kHz mono float:
 *  - 120 ms minimum speech to confirm onset,
 *  - 550 ms trailing silence to emit an endpoint,
 *  - 300 ms pre-roll so initial consonants are never clipped,
 *  - 30 s hard utterance cap.
 */
data class EndpointerConfig(
    val sampleRateHz: Int = STT_SAMPLE_RATE_HZ,
    val frameSamples: Int = STT_FRAME_SAMPLES,
    val minSpeechMs: Int = 120,
    val endpointSilenceMs: Int = 550,
    val preRollMs: Int = 300,
    val maxUtteranceMs: Int = 30_000,
    val energyThreshold: Float = 0.012f,
    val maxZeroCrossingRate: Float = 0.40f,
    val noiseFloorMultiplier: Float = 3.5f,
    val initialNoiseFloor: Float = 0.002f,
) {
    init {
        require(sampleRateHz > 0) { "sampleRateHz must be positive" }
        require(frameSamples > 0) { "frameSamples must be positive" }
        require(minSpeechMs >= 0) { "minSpeechMs must be non-negative" }
        require(endpointSilenceMs > 0) { "endpointSilenceMs must be positive" }
        require(preRollMs >= 0) { "preRollMs must be non-negative" }
        require(maxUtteranceMs > 0) { "maxUtteranceMs must be positive" }
        require(energyThreshold > 0f) { "energyThreshold must be positive" }
        require(maxZeroCrossingRate in 0f..1f) { "maxZeroCrossingRate must be in 0..1" }
        require(noiseFloorMultiplier >= 1f) { "noiseFloorMultiplier must be >= 1" }
        require(initialNoiseFloor >= 0f) { "initialNoiseFloor must be >= 0" }
    }

    val frameDurationMs: Long
        get() = frameSamples * 1000L / sampleRateHz

    val minSpeechSamples: Int
        get() = max(1, sampleRateHz * minSpeechMs / 1000)

    val endpointSilenceSamples: Int
        get() = max(1, sampleRateHz * endpointSilenceMs / 1000)

    val preRollSamples: Int
        get() = sampleRateHz * preRollMs / 1000

    val maxUtteranceSamples: Int
        get() = sampleRateHz * maxUtteranceMs / 1000

    fun withEndpointSilenceMs(ms: Int): EndpointerConfig {
        require(ms > 0) { "endpointSilenceMs must be positive" }
        return copy(endpointSilenceMs = ms)
    }

    companion object {
        /** Snappy single-command mode: ~300 ms silence cutoff. */
        fun fastCommand(): EndpointerConfig = EndpointerConfig(
            minSpeechMs = 100,
            endpointSilenceMs = 300,
            preRollMs = 300,
            maxUtteranceMs = 15_000,
        )

        /** Long dictation mode: ~1100 ms silence cutoff for pauses between sentences. */
        fun longDictation(): EndpointerConfig = EndpointerConfig(
            minSpeechMs = 140,
            endpointSilenceMs = 1_100,
            preRollMs = 300,
            maxUtteranceMs = 30_000,
        )

        fun forMode(mode: EndpointingMode): EndpointerConfig = when (mode) {
            EndpointingMode.FAST_COMMAND -> fastCommand()
            EndpointingMode.CONVERSATION -> EndpointerConfig()
            EndpointingMode.LONG_DICTATION -> longDictation()
        }
    }
}

/** High-level endpointing profiles for voice UX modes. */
enum class EndpointingMode {
    FAST_COMMAND,
    CONVERSATION,
    LONG_DICTATION,
}

/** State machine of [SpeechEndpointer]. */
enum class EndpointerState {
    IDLE,
    SPEECH,
}

/** Why an utterance was completed. */
enum class EndpointReason {
    TRAILING_SILENCE,
    MAX_UTTERANCE_DURATION,
    FLUSH,
}

/**
 * One captured utterance (including pre-roll). [startMs] is the capture start
 * (pre-roll inclusive), [speechStartMs] is the first confirmed speech frame and
 * [endMs] is the end of the last speech frame (trailing silence trimmed).
 */
data class EndpointerUtterance(
    val samples: FloatArray,
    val sampleRateHz: Int,
    val startMs: Long,
    val speechStartMs: Long,
    val endMs: Long,
    val preRollSamples: Int,
    val reason: EndpointReason,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
    val sampleCount: Int get() = samples.size

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EndpointerUtterance) return false
        return sampleRateHz == other.sampleRateHz &&
            startMs == other.startMs &&
            speechStartMs == other.speechStartMs &&
            endMs == other.endMs &&
            preRollSamples == other.preRollSamples &&
            reason == other.reason &&
            samples.contentEquals(other.samples)
    }

    override fun hashCode(): Int {
        var result = samples.contentHashCode()
        result = 31 * result + sampleRateHz
        result = 31 * result + startMs.hashCode()
        result = 31 * result + speechStartMs.hashCode()
        result = 31 * result + endMs.hashCode()
        result = 31 * result + preRollSamples
        result = 31 * result + reason.hashCode()
        return result
    }

    override fun toString(): String =
        "EndpointerUtterance(sampleCount=$sampleCount, sampleRateHz=$sampleRateHz, " +
            "startMs=$startMs, speechStartMs=$speechStartMs, endMs=$endMs, " +
            "preRollSamples=$preRollSamples, reason=$reason)"
}

/** Per-frame VAD/endpointer telemetry. */
data class EndpointerFrameResult(
    val timestampMs: Long,
    val isSpeech: Boolean,
    val rms: Float,
    val zeroCrossingRate: Float,
    val noiseFloor: Float,
    val state: EndpointerState,
    val speechStarted: Boolean = false,
    val utterance: EndpointerUtterance? = null,
    val reason: EndpointReason? = null,
)

/**
 * Energy + zero-crossing-rate VAD endpointer for 16 kHz mono float frames.
 *
 * Combines RMS energy (with an adaptive noise floor) and ZCR gating (to reject
 * broadband hiss), requires [EndpointerConfig.minSpeechMs] of speech before
 * declaring onset, keeps a pre-roll ring buffer, and endpoints after
 * [EndpointerConfig.endpointSilenceMs] of trailing silence or at the hard
 * [EndpointerConfig.maxUtteranceMs] cap.
 */
class SpeechEndpointer(
    val config: EndpointerConfig = EndpointerConfig(),
) {
    private val preRollFrames = ArrayDeque<FloatArray>()
    private var preRollSampleCount: Int = 0

    private val candidateFrames = ArrayDeque<FloatArray>()
    private var candidateSampleCount: Int = 0
    private var candidateStartMs: Long = 0L

    private val utteranceFrames = ArrayDeque<FloatArray>()
    private var utteranceSampleCount: Int = 0
    private var lastSpeechSampleCount: Int = 0
    private var trailingSilenceSamples: Int = 0
    private var captureStartMs: Long = 0L
    private var speechStartMs: Long = 0L
    private var lastSpeechEndMs: Long = 0L
    private var initialPreRollSamples: Int = 0
    private var lastFrameEndMs: Long = 0L

    private var currentNoiseFloor: Float = config.initialNoiseFloor

    var state: EndpointerState = EndpointerState.IDLE
        private set

    val isSpeaking: Boolean get() = state == EndpointerState.SPEECH

    val noiseFloor: Float get() = currentNoiseFloor

    val isCandidatePending: Boolean get() = candidateFrames.isNotEmpty()

    /** Timestamp just past the most recently processed frame. */
    val currentEndMs: Long get() = lastFrameEndMs

    /** Capture start (pre-roll inclusive) of the utterance currently in flight. */
    fun currentCaptureStartMs(): Long? =
        if (state == EndpointerState.SPEECH) captureStartMs else null

    /** First confirmed speech timestamp of the utterance currently in flight. */
    fun currentSpeechStartMs(): Long? =
        if (state == EndpointerState.SPEECH) speechStartMs else null

    /**
     * Snapshot of audio captured for the in-flight utterance (pre-roll + speech
     * + any trailing silence seen so far). Empty when not speaking.
     */
    fun currentUtteranceSamples(): FloatArray {
        if (state != EndpointerState.SPEECH) return FloatArray(0)
        return flatten(utteranceFrames, utteranceSampleCount)
    }

    fun processFrame(frame: FloatArray, timestampMs: Long): EndpointerFrameResult {
        if (frame.isEmpty()) {
            return EndpointerFrameResult(
                timestampMs = timestampMs,
                isSpeech = false,
                rms = 0f,
                zeroCrossingRate = 0f,
                noiseFloor = currentNoiseFloor,
                state = state,
            )
        }
        val frameRms = computeRms(frame)
        val frameZcr = computeZeroCrossingRate(frame)
        val frameDurationMs = frame.size * 1000L / config.sampleRateHz
        val frameEndMs = timestampMs + frameDurationMs
        lastFrameEndMs = frameEndMs

        val threshold = max(config.energyThreshold, currentNoiseFloor * config.noiseFloorMultiplier)
        val speechLike = frameRms >= threshold && frameZcr <= config.maxZeroCrossingRate

        var speechStarted = false
        var utterance: EndpointerUtterance? = null
        var reason: EndpointReason? = null

        when (state) {
            EndpointerState.IDLE -> {
                if (candidateFrames.isEmpty()) {
                    if (speechLike) {
                        candidateStartMs = timestampMs
                        candidateFrames.addLast(frame.copyOf())
                        candidateSampleCount = frame.size
                        if (candidateSampleCount >= config.minSpeechSamples) {
                            speechStarted = true
                            val started = beginSpeech()
                            if (started != null) {
                                utterance = started
                                reason = EndpointReason.MAX_UTTERANCE_DURATION
                            }
                        }
                    } else {
                        updateNoiseFloor(frameRms)
                        pushPreRoll(frame)
                    }
                } else {
                    if (speechLike) {
                        candidateFrames.addLast(frame.copyOf())
                        candidateSampleCount += frame.size
                        if (candidateSampleCount >= config.minSpeechSamples) {
                            speechStarted = true
                            val started = beginSpeech()
                            if (started != null) {
                                utterance = started
                                reason = EndpointReason.MAX_UTTERANCE_DURATION
                            }
                        }
                    } else {
                        // Onset was too short (e.g. a click); return candidate frames to
                        // the pre-roll ring and treat the current frame as silence.
                        while (candidateFrames.isNotEmpty()) {
                            pushPreRoll(candidateFrames.removeFirst())
                        }
                        candidateSampleCount = 0
                        pushPreRoll(frame)
                        updateNoiseFloor(frameRms)
                    }
                }
            }

            EndpointerState.SPEECH -> {
                utteranceFrames.addLast(frame.copyOf())
                utteranceSampleCount += frame.size
                if (speechLike) {
                    lastSpeechSampleCount = utteranceSampleCount
                    lastSpeechEndMs = frameEndMs
                    trailingSilenceSamples = 0
                } else {
                    trailingSilenceSamples += frame.size
                }

                if (utteranceSampleCount >= config.maxUtteranceSamples) {
                    val built = buildCappedUtterance(EndpointReason.MAX_UTTERANCE_DURATION)
                    resetState()
                    utterance = built
                    reason = EndpointReason.MAX_UTTERANCE_DURATION
                } else if (trailingSilenceSamples >= config.endpointSilenceSamples) {
                    val built = buildTrailingSilenceUtterance()
                    resetState()
                    utterance = built
                    reason = EndpointReason.TRAILING_SILENCE
                }
            }
        }

        return EndpointerFrameResult(
            timestampMs = timestampMs,
            isSpeech = speechLike,
            rms = frameRms,
            zeroCrossingRate = frameZcr,
            noiseFloor = currentNoiseFloor,
            state = state,
            speechStarted = speechStarted,
            utterance = utterance,
            reason = reason,
        )
    }

    /**
     * Finalizes an in-flight utterance at end-of-stream with [EndpointReason.FLUSH].
     * Pending sub-minimum speech candidates are discarded.
     */
    fun flush(timestampMs: Long = lastFrameEndMs): EndpointerUtterance? {
        val pendingCandidate = candidateFrames.isNotEmpty()
        if (state != EndpointerState.SPEECH) {
            if (pendingCandidate || preRollFrames.isNotEmpty()) {
                resetState()
            }
            return null
        }
        val built = buildTrailingSilenceUtterance(EndpointReason.FLUSH)
        resetState()
        return built
    }

    fun reset() {
        resetState()
        currentNoiseFloor = config.initialNoiseFloor
        lastFrameEndMs = 0L
    }

    private fun beginSpeech(): EndpointerUtterance? {
        val preRollList = ArrayList<FloatArray>(preRollFrames)
        val preRollCount = preRollSampleCount
        initialPreRollSamples = preRollCount
        val combined = ArrayList<FloatArray>(preRollList.size + candidateFrames.size)
        combined.addAll(preRollList)
        while (candidateFrames.isNotEmpty()) {
            combined.add(candidateFrames.removeFirst())
        }
        val combinedSamples = preRollCount + candidateSampleCount
        utteranceFrames.clear()
        utteranceFrames.addAll(combined)
        utteranceSampleCount = combinedSamples
        lastSpeechSampleCount = combinedSamples
        trailingSilenceSamples = 0
        speechStartMs = candidateStartMs
        captureStartMs = candidateStartMs - preRollCount * 1000L / config.sampleRateHz
        lastSpeechEndMs = lastFrameEndMs
        val candidateCount = candidateSampleCount
        // Candidate frames end at the current frame's end timestamp.
        if (candidateCount > 0) {
            lastSpeechEndMs = max(lastSpeechEndMs, speechStartMs)
        }
        candidateSampleCount = 0
        candidateFrames.clear()
        preRollFrames.clear()
        preRollSampleCount = 0
        state = EndpointerState.SPEECH

        if (utteranceSampleCount >= config.maxUtteranceSamples) {
            val built = buildCappedUtterance(EndpointReason.MAX_UTTERANCE_DURATION)
            resetState()
            return built
        }
        return null
    }

    private fun buildTrailingSilenceUtterance(
        reason: EndpointReason = EndpointReason.TRAILING_SILENCE,
    ): EndpointerUtterance {
        val keepSamples = lastSpeechSampleCount
            .coerceIn(1, utteranceSampleCount)
            .coerceAtMost(config.maxUtteranceSamples)
        val flattened = flatten(utteranceFrames, utteranceSampleCount)
        val samples = if (keepSamples < flattened.size) {
            flattened.copyOf(keepSamples)
        } else {
            flattened
        }
        val cappedEndMs = min(
            lastSpeechEndMs,
            captureStartMs + samples.size * 1000L / config.sampleRateHz,
        ).coerceAtLeast(captureStartMs)
        return EndpointerUtterance(
            samples = samples,
            sampleRateHz = config.sampleRateHz,
            startMs = captureStartMs,
            speechStartMs = speechStartMs,
            endMs = cappedEndMs,
            preRollSamples = min(initialPreRollSamples, samples.size),
            reason = reason,
        )
    }

    private fun buildCappedUtterance(reason: EndpointReason): EndpointerUtterance {
        val flattened = flatten(utteranceFrames, utteranceSampleCount)
        val cap = min(config.maxUtteranceSamples, flattened.size)
        val samples = if (cap < flattened.size) flattened.copyOf(cap) else flattened
        val capEndMs = captureStartMs + samples.size * 1000L / config.sampleRateHz
        val endMs = min(lastSpeechEndMs, capEndMs).coerceAtLeast(captureStartMs)
        return EndpointerUtterance(
            samples = samples,
            sampleRateHz = config.sampleRateHz,
            startMs = captureStartMs,
            speechStartMs = speechStartMs,
            endMs = endMs,
            preRollSamples = min(initialPreRollSamples, samples.size),
            reason = reason,
        )
    }

    private fun resetState() {
        preRollFrames.clear()
        preRollSampleCount = 0
        candidateFrames.clear()
        candidateSampleCount = 0
        candidateStartMs = 0L
        utteranceFrames.clear()
        utteranceSampleCount = 0
        lastSpeechSampleCount = 0
        trailingSilenceSamples = 0
        captureStartMs = 0L
        speechStartMs = 0L
        lastSpeechEndMs = 0L
        initialPreRollSamples = 0
        state = EndpointerState.IDLE
    }

    private fun updateNoiseFloor(frameRms: Float) {
        currentNoiseFloor = (currentNoiseFloor * 0.98f + frameRms * 0.02f)
            .coerceIn(0.0001f, config.energyThreshold)
    }

    private fun pushPreRoll(frame: FloatArray) {
        val limit = config.preRollSamples
        if (limit <= 0) {
            preRollFrames.clear()
            preRollSampleCount = 0
            return
        }
        val copy = frame.copyOf()
        preRollFrames.addLast(copy)
        preRollSampleCount += copy.size
        while (preRollFrames.isNotEmpty() && preRollSampleCount > limit) {
            val overflow = preRollSampleCount - limit
            val oldest = preRollFrames.removeFirst()
            if (overflow >= oldest.size) {
                preRollSampleCount -= oldest.size
            } else {
                val kept = oldest.copyOfRange(overflow, oldest.size)
                preRollFrames.addFirst(kept)
                preRollSampleCount -= overflow
            }
        }
    }

    private fun flatten(frames: Collection<FloatArray>, totalSamples: Int): FloatArray {
        val out = FloatArray(totalSamples)
        var cursor = 0
        for (frame in frames) {
            val toCopy = min(frame.size, out.size - cursor)
            if (toCopy <= 0) break
            System.arraycopy(frame, 0, out, cursor, toCopy)
            cursor += toCopy
        }
        return if (cursor == out.size) out else out.copyOf(cursor)
    }

    companion object {
        fun computeRms(frame: FloatArray): Float {
            if (frame.isEmpty()) return 0f
            var sum = 0.0
            for (sample in frame) {
                sum += sample.toDouble() * sample.toDouble()
            }
            return sqrt(sum / frame.size).toFloat()
        }

        fun computeZeroCrossingRate(frame: FloatArray): Float {
            if (frame.size < 2) return 0f
            var crossings = 0
            var previous = frame[0]
            for (index in 1 until frame.size) {
                val current = frame[index]
                if ((previous >= 0f) != (current >= 0f)) crossings++
                previous = current
            }
            return crossings.toFloat() / (frame.size - 1).toFloat()
        }
    }
}

/** The nine base languages supported by NeuTTS and the offline STT engine. */
object OfflineLanguageIdentifier {
    val SUPPORTED_LANGUAGES: List<String> = listOf(
        "en", "de", "es", "fr", "it", "ja", "ko", "pt", "zh",
    )

    const val DEFAULT_LANGUAGE: String = "en"

    private val LATIN_HINTS: Map<String, List<String>> = mapOf(
        "en" to listOf("the", "hello", "please", "thanks", "yes", "aura", "voice", "ready"),
        "de" to listOf("hallo", "danke", "bitte", "und", "der", "die", "das", "nicht", "sprache"),
        "es" to listOf("hola", "gracias", "por", "favor", "como", "estas", "que", "voz", "ahora"),
        "fr" to listOf("bonjour", "merci", "sil", "vous", "plait", "pour", "voix", "assistant"),
        "it" to listOf("ciao", "grazie", "per", "favore", "voce", "come", "stai", "adesso"),
        "pt" to listOf("ola", "obrigado", "obrigada", "voce", "favor", "como", "voz", "agora"),
    )

    private val TOKEN_SPLIT = Regex("[\\s\\p{Punct}]+")

    /** One language identification hypothesis with alternatives. */
    data class Result(
        val language: String,
        val confidence: Float,
        val alternatives: Map<String, Float> = emptyMap(),
    )

    /** Normalizes BCP-47 tags such as `de-DE`, `en_GB`, `zh-Hans-CN` to a supported base. */
    fun normalizeLanguageTag(tag: String?): String? {
        if (tag.isNullOrBlank()) return null
        val normalized = tag.trim().lowercase().replace('_', '-')
        val base = normalized.substringBefore('-')
        return base.takeIf { it in SUPPORTED_LANGUAGES }
    }

    fun isSupported(tag: String?): Boolean = normalizeLanguageTag(tag) != null

    /** Convenience: returns the best language code, falling back to [DEFAULT_LANGUAGE]. */
    fun detectLanguage(text: String, hint: String? = null): String = identify(text, hint).language

    /**
     * Deterministic script + diacritic + keyword language ID over the nine
     * NeuTTS languages. A valid [hint] is preferred unless the text carries a
     * stronger script signal for another supported language.
     */
    fun identify(text: String, hint: String? = null): Result {
        val normalizedHint = normalizeLanguageTag(hint)
        val scores = LinkedHashMap<String, Float>()
        SUPPORTED_LANGUAGES.forEach { scores[it] = 0.02f }

        val hasHiraganaOrKatakana = text.any { ch ->
            ch in '\u3040'..'\u30FF' || ch in '\u31F0'..'\u31FF'
        }
        val hasHangul = text.any { ch -> ch in '\uAC00'..'\uD7AF' || ch in '\u1100'..'\u11FF' }
        val hasHan = text.any { ch -> ch in '\u4E00'..'\u9FFF' }
        val strongScript: String? = when {
            hasHiraganaOrKatakana -> "ja"
            hasHangul -> "ko"
            hasHan -> "zh"
            else -> null
        }
        if (strongScript != null) {
            scores[strongScript] = 0.95f
            if (strongScript == "ja" && hasHan) {
                scores["zh"] = 0.22f
            } else if (strongScript == "zh" && hasHiraganaOrKatakana) {
                scores["ja"] = 0.4f
            }
            if (normalizedHint != null && normalizedHint != strongScript) {
                scores[normalizedHint] = max(scores[normalizedHint] ?: 0f, 0.25f)
            }
            return buildResult(scores)
        }

        val lower = text.lowercase()
        diacriticScores(lower).forEach { (language, add) ->
            scores[language] = (scores[language] ?: 0f) + add
        }
        val tokens = lower.split(TOKEN_SPLIT).filter { it.isNotEmpty() }.toSet()
        for ((language, keywords) in LATIN_HINTS) {
            var hits = 0
            for (keyword in keywords) {
                if (keyword in tokens || lower.contains(keyword)) hits++
            }
            if (hits > 0) {
                scores[language] = (scores[language] ?: 0f) + hits * 0.12f
            }
        }

        if (normalizedHint != null) {
            // An explicit hint dominates unless the text strongly matches another language.
            val bestOther = scores.filterKeys { it != normalizedHint }.values.maxOrNull() ?: 0f
            val hintBoost = if (bestOther >= 0.4f) 0.28f else 0.78f
            scores[normalizedHint] = (scores[normalizedHint] ?: 0f) + hintBoost
            val best = scores.maxByOrNull { it.value }?.key ?: normalizedHint
            if (best != normalizedHint && scores[best]!! > (scores[normalizedHint] ?: 0f) + 0.1f) {
                return buildResult(scores)
            }
            return buildResult(scores, overrideLanguage = normalizedHint, overrideConfidence = 0.86f)
        }

        val best = scores.maxByOrNull { it.value }?.key ?: DEFAULT_LANGUAGE
        val bestScore = scores[best] ?: 0.02f
        if (bestScore <= 0.05f) {
            val alternatives = SUPPORTED_LANGUAGES.filter { it != DEFAULT_LANGUAGE }
                .associateWith { 0.05f }
            return Result(DEFAULT_LANGUAGE, 0.55f, alternatives)
        }
        return buildResult(scores)
    }

    private fun diacriticScores(lower: String): Map<String, Float> {
        val scores = LinkedHashMap<String, Float>()
        fun add(language: String, amount: Float) {
            scores[language] = (scores[language] ?: 0f) + amount
        }
        if (lower.any { it == 'ß' || it == 'ä' || it == 'ö' || it == 'ü' }) add("de", 0.4f)
        if (lower.any { it == 'ñ' || it == '¿' || it == '¡' }) add("es", 0.45f)
        if (lower.any { it == 'ã' || it == 'õ' }) add("pt", 0.45f)
        if (lower.any { it == 'ç' || it == 'œ' || it == 'ê' || it == 'î' || it == 'ô' || it == 'û' }) {
            add("fr", 0.35f)
        }
        if (lower.any { it == 'à' || it == 'è' || it == 'ì' || it == 'ò' || it == 'ù' }) {
            add("it", 0.22f)
        }
        return scores
    }

    private fun buildResult(
        scores: Map<String, Float>,
        overrideLanguage: String? = null,
        overrideConfidence: Float? = null,
    ): Result {
        val sorted = scores.entries.sortedByDescending { it.value }
        val chosen = overrideLanguage ?: sorted.firstOrNull()?.key ?: DEFAULT_LANGUAGE
        val confidence = overrideConfidence
            ?: (sorted.firstOrNull { it.key == chosen }?.value ?: 0.02f).coerceIn(0.05f, 0.99f)
        val alternatives = sorted
            .filter { it.key != chosen }
            .take(3)
            .associate { it.key to it.value.coerceIn(0f, 1f) }
        return Result(chosen, confidence, alternatives)
    }
}

/** Transparent confidence scoring shared by the heuristic backend and UI. */
object SttConfidenceScorer {
    fun score(
        durationMs: Long,
        averageRms: Float,
        zeroCrossingRate: Float,
        isFinal: Boolean,
        tier: WhisperModelTier,
        activeRatio: Float = 1f,
    ): Float {
        if (durationMs <= 0L || averageRms <= 1e-5f) return 0f
        val durationScore = (durationMs / 1_500f).coerceIn(0f, 1f) * 0.20f
        val energyScore = (averageRms / 0.15f).coerceIn(0f, 1f) * 0.20f
        val zcrScore = (1f - abs(zeroCrossingRate - 0.17f) / 0.25f).coerceIn(0f, 1f) * 0.10f
        val activeScore = activeRatio.coerceIn(0f, 1f) * 0.15f
        val tierScore = when (tier) {
            WhisperModelTier.SMALL_Q5 -> 0.18f
            WhisperModelTier.BASE_Q5 -> 0.16f
            WhisperModelTier.TINY_Q5 -> 0.14f
            WhisperModelTier.SHERPA_TRANSDUCER_STREAMING -> 0.15f
        }
        val finalBonus = if (isFinal) 0.10f else 0f
        val combined = 0.10f + durationScore + energyScore + zcrScore + activeScore + tierScore + finalBonus
        return combined.coerceIn(0.02f, 0.99f)
    }
}

/**
 * Downsampler for mic PCM (48 kHz / 24 kHz / any rate) to 16 kHz mono float.
 * Applies a windowed-sinc anti-alias FIR low-pass before linear interpolation
 * whenever downsampling so high-frequency content cannot fold into the speech band.
 */
object AudioResampler16k {
    const val TARGET_SAMPLE_RATE_HZ: Int = STT_SAMPLE_RATE_HZ
    private const val FILTER_TAPS: Int = 63

    fun resample(
        samples: FloatArray,
        sourceSampleRateHz: Int,
        targetSampleRateHz: Int = TARGET_SAMPLE_RATE_HZ,
    ): FloatArray {
        require(sourceSampleRateHz > 0) { "sourceSampleRateHz must be positive" }
        require(targetSampleRateHz > 0) { "targetSampleRateHz must be positive" }
        if (samples.isEmpty()) return FloatArray(0)
        if (sourceSampleRateHz == targetSampleRateHz) return samples.copyOf()

        val prepared = if (sourceSampleRateHz > targetSampleRateHz) {
            antiAliasLowPass(samples, sourceSampleRateHz, targetSampleRateHz)
        } else {
            samples
        }
        val outLength = ((samples.size.toLong() * targetSampleRateHz + sourceSampleRateHz / 2L) /
            sourceSampleRateHz).toInt().coerceAtLeast(1)
        return linearInterpolate(prepared, targetSampleRateHz, outLength)
    }

    fun resampleTo16k(samples: FloatArray, sourceSampleRateHz: Int): FloatArray =
        resample(samples, sourceSampleRateHz, TARGET_SAMPLE_RATE_HZ)

    fun resamplePcm16(samples: ShortArray, sourceSampleRateHz: Int): FloatArray {
        if (samples.isEmpty()) return FloatArray(0)
        val floats = FloatArray(samples.size) { index -> samples[index].toFloat() / 32768f }
        return resampleTo16k(floats, sourceSampleRateHz)
    }

    /** Exposed for tests: normalized Hann-windowed sinc low-pass kernel. */
    fun lowPassCoefficients(sourceSampleRateHz: Int, targetSampleRateHz: Int): FloatArray {
        require(sourceSampleRateHz > 0) { "sourceSampleRateHz must be positive" }
        require(targetSampleRateHz > 0) { "targetSampleRateHz must be positive" }
        val taps = FILTER_TAPS
        val cutoffCyclesPerSample = min(
            0.5,
            0.45 * targetSampleRateHz.toDouble() / sourceSampleRateHz.toDouble(),
        )
        val maxDelay = (taps - 1) / 2.0
        val coeffs = FloatArray(taps)
        var sum = 0.0
        for (index in 0 until taps) {
            val offset = index - maxDelay
            val x = 2.0 * cutoffCyclesPerSample * offset
            val sinc = if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)
            val window = 0.5 - 0.5 * cos(2.0 * PI * index / (taps - 1).toDouble())
            val value = 2.0 * cutoffCyclesPerSample * sinc * window
            coeffs[index] = value.toFloat()
            sum += value
        }
        if (sum != 0.0) {
            val normalizer = (1.0 / sum).toFloat()
            for (index in 0 until taps) coeffs[index] *= normalizer
        }
        return coeffs
    }

    private fun antiAliasLowPass(
        samples: FloatArray,
        sourceSampleRateHz: Int,
        targetSampleRateHz: Int,
    ): FloatArray {
        val coeffs = lowPassCoefficients(sourceSampleRateHz, targetSampleRateHz)
        val taps = coeffs.size
        val out = FloatArray(samples.size)
        for (n in samples.indices) {
            var acc = 0f
            val maxK = min(taps - 1, n)
            for (k in 0..maxK) {
                acc += coeffs[k] * samples[n - k]
            }
            out[n] = acc
        }
        return out
    }

    private fun linearInterpolate(
        samples: FloatArray,
        targetSampleRateHz: Int,
        outLength: Int,
    ): FloatArray {
        val sourceLength = samples.size
        val out = FloatArray(outLength)
        val step = sourceLength.toDouble() / outLength.toDouble()
        val lastIndex = sourceLength - 1
        for (index in 0 until outLength) {
            val position = index * step
            val lower = floor(position).toInt().coerceIn(0, lastIndex)
            val upper = (lower + 1).coerceAtMost(lastIndex)
            val fraction = (position - lower).toFloat().coerceIn(0f, 1f)
            out[index] = samples[lower] * (1f - fraction) + samples[upper] * fraction
        }
        return out
    }
}

/** One request handed to an on-device decoder backend. */
data class SttDecodeRequest(
    val samples: FloatArray,
    val sampleRateHz: Int,
    val languageHint: String?,
    val isFinal: Boolean,
    val tier: WhisperModelTier,
    val startMs: Long,
    val endMs: Long,
    val utteranceIndex: Int = 0,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

/** Raw decoder output before the engine wraps it in [SttTranscriptSegment]. */
data class OfflineSttDecodeResult(
    val text: String,
    val language: String,
    val confidence: Float,
    val decodeLatencyMs: Long,
)

/** Pluggable native Whisper / Sherpa-ONNX / test decoder seam. */
interface OfflineSttDecoderBackend {
    val name: String get() = "offline-decoder"

    fun prepare(tier: WhisperModelTier, languageHint: String?) {}

    fun decode(request: SttDecodeRequest): OfflineSttDecodeResult

    fun release() {}
}

/** Acoustic summary used by the deterministic local backend. */
data class HeuristicAudioFeatures(
    val sampleCount: Int,
    val durationMs: Long,
    val rms: Float,
    val zeroCrossingRate: Float,
    val activeFrameCount: Int,
    val totalFrameCount: Int,
    val activeFrameRatio: Float,
)

/**
 * Deterministic local heuristic decoder for JVM tests and fallback demos.
 * Produces language-appropriate placeholder tokens scaled by utterance
 * duration, with confidence and latency derived from audio features and tier.
 */
class HeuristicOfflineSttDecoderBackend(
    private val transcriptOverride: ((SttDecodeRequest, HeuristicAudioFeatures) -> String)? = null,
    private val latencyOverrideMs: Long? = null,
    private val tokensByLanguage: Map<String, List<String>> = DEFAULT_TOKENS,
) : OfflineSttDecoderBackend {

    override val name: String = "heuristic-local-v1"

    var lastPreparedTier: WhisperModelTier? = null
        private set

    var lastPreparedLanguageHint: String? = null
        private set

    override fun prepare(tier: WhisperModelTier, languageHint: String?) {
        lastPreparedTier = tier
        lastPreparedLanguageHint = languageHint
    }

    override fun decode(request: SttDecodeRequest): OfflineSttDecodeResult {
        val features = analyze(request.samples, request.sampleRateHz)
        val hinted = OfflineLanguageIdentifier.normalizeLanguageTag(request.languageHint)
        val languageHint = hinted ?: OfflineLanguageIdentifier.DEFAULT_LANGUAGE

        if (features.sampleCount == 0 || features.rms <= 1e-5f) {
            return OfflineSttDecodeResult(
                text = "",
                language = languageHint,
                confidence = 0f,
                decodeLatencyMs = 0L,
            )
        }

        val overrideText = transcriptOverride?.invoke(request, features)
        val text = if (overrideText != null) {
            overrideText.trim()
        } else {
            buildTranscript(languageHint, features.durationMs, tokensByLanguage)
        }
        val resolvedLanguage = if (hinted != null) {
            hinted
        } else if (overrideText != null && overrideText.isNotBlank()) {
            OfflineLanguageIdentifier.identify(overrideText).language
        } else {
            languageHint
        }
        val confidence = if (text.isEmpty()) {
            0f
        } else {
            SttConfidenceScorer.score(
                durationMs = features.durationMs,
                averageRms = features.rms,
                zeroCrossingRate = features.zeroCrossingRate,
                isFinal = request.isFinal,
                tier = request.tier,
                activeRatio = features.activeFrameRatio,
            )
        }
        val latency = latencyOverrideMs?.coerceAtLeast(0L) ?: estimateLatencyMs(request, features)
        return OfflineSttDecodeResult(
            text = text,
            language = resolvedLanguage,
            confidence = confidence,
            decodeLatencyMs = latency,
        )
    }

    override fun release() {
        lastPreparedTier = null
        lastPreparedLanguageHint = null
    }

    companion object {
        private val JA_TOKENS = listOf(
            "こんにちは", "オーラ", "音声", "アシスタント", "準備", "できました",
            "今", "すぐ", "お願い", "します", "続けて", "ください",
        )
        private val KO_TOKENS = listOf(
            "안녕하세요", "오라", "음성", "비서", "준비", "되었습니다",
            "지금", "도와", "드릴게요", "계속", "해주세요", "감사합니다",
        )
        private val ZH_TOKENS = listOf(
            "你好", "奥拉", "语音", "助手", "准备", "好了",
            "现在", "可以", "帮忙", "请", "继续", "谢谢",
        )

        val DEFAULT_TOKENS: Map<String, List<String>> = mapOf(
            "en" to listOf(
                "hello", "aura", "voice", "assistant", "ready", "to",
                "help", "you", "right", "now", "please", "continue",
            ),
            "de" to listOf(
                "hallo", "aura", "sprache", "assistent", "bereit", "zu",
                "helfen", "dir", "jetzt", "bitte", "weiter", "danke",
            ),
            "es" to listOf(
                "hola", "aura", "voz", "asistente", "listo", "para",
                "ayudar", "ahora", "por", "favor", "sigue", "gracias",
            ),
            "fr" to listOf(
                "bonjour", "aura", "voix", "assistant", "pret", "pour",
                "aider", "maintenant", "sil", "vous", "plait", "continue",
            ),
            "it" to listOf(
                "ciao", "aura", "voce", "assistente", "pronto", "per",
                "aiutare", "adesso", "per", "favore", "continua", "grazie",
            ),
            "ja" to JA_TOKENS,
            "ko" to KO_TOKENS,
            "pt" to listOf(
                "ola", "aura", "voz", "assistente", "pronto", "para",
                "ajudar", "agora", "por", "favor", "continue", "obrigado",
            ),
            "zh" to ZH_TOKENS,
        )

        fun tokensFor(language: String): List<String> {
            val normalized = OfflineLanguageIdentifier.normalizeLanguageTag(language) ?: "en"
            return DEFAULT_TOKENS[normalized] ?: DEFAULT_TOKENS.getValue("en")
        }

        fun transcriptFor(language: String, durationMs: Long): String {
            val normalized = OfflineLanguageIdentifier.normalizeLanguageTag(language) ?: "en"
            val tokens = tokensFor(normalized)
            val count = wordCountFor(durationMs).coerceAtMost(tokens.size)
            val separator = if (normalized == "ja" || normalized == "zh") "" else " "
            return tokens.take(count).joinToString(separator)
        }

        fun wordCountFor(durationMs: Long): Int {
            if (durationMs <= 0L) return 1
            return ((durationMs + 150L) / 200L).toInt().coerceIn(1, 12)
        }

        fun analyze(samples: FloatArray, sampleRateHz: Int): HeuristicAudioFeatures {
            require(sampleRateHz > 0) { "sampleRateHz must be positive" }
            if (samples.isEmpty()) {
                return HeuristicAudioFeatures(0, 0L, 0f, 0f, 0, 0, 0f)
            }
            val frameSize = max(1, sampleRateHz / 50)
            var active = 0
            var total = 0
            var cursor = 0
            while (cursor < samples.size) {
                val end = min(samples.size, cursor + frameSize)
                val slice = FloatArray(end - cursor)
                System.arraycopy(samples, cursor, slice, 0, slice.size)
                val frameRms = SpeechEndpointer.computeRms(slice)
                if (frameRms >= 0.01f) active++
                total++
                cursor = end
            }
            return HeuristicAudioFeatures(
                sampleCount = samples.size,
                durationMs = samples.size * 1000L / sampleRateHz,
                rms = SpeechEndpointer.computeRms(samples),
                zeroCrossingRate = SpeechEndpointer.computeZeroCrossingRate(samples),
                activeFrameCount = active,
                totalFrameCount = total,
                activeFrameRatio = if (total == 0) 0f else active.toFloat() / total.toFloat(),
            )
        }

        private fun buildTranscript(
            language: String,
            durationMs: Long,
            tokensByLanguage: Map<String, List<String>>,
        ): String {
            val tokens = tokensByLanguage[language]
                ?: tokensByLanguage["en"]
                ?: DEFAULT_TOKENS.getValue("en")
            val count = wordCountFor(durationMs).coerceAtMost(tokens.size)
            val separator = if (language == "ja" || language == "zh") "" else " "
            return tokens.take(count).joinToString(separator)
        }

        private fun estimateLatencyMs(
            request: SttDecodeRequest,
            features: HeuristicAudioFeatures,
        ): Long {
            val base = request.tier.latencyMs.toLong()
            val seconds = max(0L, features.durationMs / 1_000L)
            val perSecond = if (request.tier.streaming) 4L else 9L
            return base + seconds * perSecond
        }
    }
}

/** One emitted partial or final transcript. */
data class SttTranscriptSegment(
    val text: String,
    val language: String,
    val confidence: Float,
    val isFinal: Boolean,
    val startMs: Long,
    val endMs: Long,
    val decodeLatencyMs: Long,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

/** Lifecycle of [OfflineWhisperSttEngine]. */
sealed class OfflineSttState {
    data object UNLOADED : OfflineSttState()
    data object LOADING : OfflineSttState()
    data object READY : OfflineSttState()
    data object LISTENING : OfflineSttState()
    data object DECODING : OfflineSttState()
    data class ERROR(val message: String, val cause: Throwable? = null) : OfflineSttState()
}

/**
 * On-device Whisper / Sherpa-ONNX streaming STT engine with VAD endpointing.
 *
 * Lifecycle: `UNLOADED -> LOADING -> READY -> LISTENING -> DECODING -> ...`
 * (and `ERROR` on load/decode failures, recoverable via [load]).
 */
class OfflineWhisperSttEngine(
    private val backend: OfflineSttDecoderBackend = HeuristicOfflineSttDecoderBackend(),
    endpointerConfig: EndpointerConfig = EndpointerConfig(),
    val partialDecodeIntervalMs: Long = 200L,
    private val continuousListening: Boolean = true,
) : Closeable {

    private val _state = MutableStateFlow<OfflineSttState>(OfflineSttState.UNLOADED)
    val state: StateFlow<OfflineSttState> = _state.asStateFlow()

    private val endpointer = SpeechEndpointer(endpointerConfig)

    val endpointerConfig: EndpointerConfig get() = endpointer.config
    val supportedLanguages: List<String> get() = OfflineLanguageIdentifier.SUPPORTED_LANGUAGES

    var activeTier: WhisperModelTier? = null
        private set

    var languageHint: String? = null
        private set

    private var utteranceIndex: Int = 0
    private var nextPartialDecodeAtMs: Long = Long.MAX_VALUE
    private var carrySamples: FloatArray = FloatArray(0)
    private var carryStartMs: Long = 0L
    private var lastLanguageResult: OfflineLanguageIdentifier.Result? = null

    /** Last language identification result emitted by the engine, if any. */
    val latestLanguageId: OfflineLanguageIdentifier.Result?
        get() = lastLanguageResult

    /**
     * Loads [tier] through [backend]. Returns failure and enters ERROR when the
     * hint is unsupported or backend preparation throws.
     */
    fun load(
        tier: WhisperModelTier,
        languageHint: String? = null,
    ): Result<Unit> {
        val normalizedHint = when {
            languageHint.isNullOrBlank() -> null
            else -> OfflineLanguageIdentifier.normalizeLanguageTag(languageHint)
                ?: run {
                    val message = "Unsupported STT language: $languageHint"
                    _state.value = OfflineSttState.ERROR(message, IllegalArgumentException(message))
                    return Result.failure(IllegalArgumentException(message))
                }
        }
        _state.value = OfflineSttState.LOADING
        if (activeTier != null) {
            runCatching { backend.release() }
        }
        resetStreamInternal(resetUtteranceIndex = true)
        return try {
            backend.prepare(tier, normalizedHint)
            activeTier = tier
            this.languageHint = normalizedHint
            _state.value = OfflineSttState.READY
            Result.success(Unit)
        } catch (error: Throwable) {
            activeTier = null
            this.languageHint = null
            _state.value = OfflineSttState.ERROR(
                error.message ?: "Failed to load ${tier.name}",
                error,
            )
            Result.failure(error)
        }
    }

    /** Updates the language hint while loaded; returns false if unsupported. */
    fun setLanguageHint(language: String?): Boolean {
        if (language.isNullOrBlank()) {
            languageHint = null
            return true
        }
        val normalized = OfflineLanguageIdentifier.normalizeLanguageTag(language) ?: return false
        languageHint = normalized
        return true
    }

    /** Explicitly enters LISTENING from READY (or restarts an active session). */
    fun startListening(): Boolean {
        val current = _state.value
        if (activeTier == null) return false
        if (current != OfflineSttState.READY && current != OfflineSttState.LISTENING) return false
        endpointer.reset()
        resetCarry()
        utteranceIndex = 0
        nextPartialDecodeAtMs = Long.MAX_VALUE
        _state.value = OfflineSttState.LISTENING
        return true
    }

    /** Leaves LISTENING without decoding; returns READY. */
    fun stopListening(): Boolean {
        if (_state.value != OfflineSttState.LISTENING) return false
        endpointer.reset()
        resetCarry()
        nextPartialDecodeAtMs = Long.MAX_VALUE
        _state.value = OfflineSttState.READY
        return true
    }

    /** Drops any in-flight utterance but keeps listening (or READY). */
    fun abortUtterance() {
        if (activeTier == null) return
        endpointer.reset()
        resetCarry()
        nextPartialDecodeAtMs = Long.MAX_VALUE
        if (_state.value == OfflineSttState.LISTENING) {
            // keep LISTENING
        }
    }

    /**
     * Feeds one chunk of microphone audio. Accepts 48 kHz / 24 kHz / 16 kHz PCM
     * (any length); internally resamples to 16 kHz and slices 320-sample frames.
     * Returns any partial/final [SttTranscriptSegment]s produced by this chunk.
     */
    fun feedPcmFrame(
        samples: FloatArray,
        sampleRateHz: Int,
        timestampMs: Long,
    ): List<SttTranscriptSegment> {
        require(sampleRateHz > 0) { "sampleRateHz must be positive" }
        val current = _state.value
        if (current != OfflineSttState.LISTENING && current != OfflineSttState.READY) {
            return emptyList()
        }
        if (activeTier == null) return emptyList()
        if (samples.isEmpty()) return emptyList()

        if (current == OfflineSttState.READY) {
            // One-shot mode requires an explicit startListening() call.
            if (!continuousListening) return emptyList()
            endpointer.reset()
            resetCarry()
            utteranceIndex = 0
            nextPartialDecodeAtMs = Long.MAX_VALUE
            _state.value = OfflineSttState.LISTENING
        }

        val resampled = if (sampleRateHz == STT_SAMPLE_RATE_HZ) {
            samples.copyOf()
        } else {
            AudioResampler16k.resample(samples, sampleRateHz, STT_SAMPLE_RATE_HZ)
        }
        if (resampled.isEmpty()) return emptyList()

        val combined: FloatArray
        val combinedStartMs: Long
        if (carrySamples.isEmpty()) {
            combined = resampled
            combinedStartMs = timestampMs
        } else {
            combined = FloatArray(carrySamples.size + resampled.size)
            System.arraycopy(carrySamples, 0, combined, 0, carrySamples.size)
            System.arraycopy(resampled, 0, combined, carrySamples.size, resampled.size)
            combinedStartMs = carryStartMs
        }

        val frameCount = combined.size / STT_FRAME_SAMPLES
        val consumed = frameCount * STT_FRAME_SAMPLES
        if (consumed < combined.size) {
            carrySamples = combined.copyOfRange(consumed, combined.size)
            carryStartMs = combinedStartMs + consumed * 1000L / STT_SAMPLE_RATE_HZ
        } else {
            carrySamples = FloatArray(0)
            carryStartMs = combinedStartMs + consumed * 1000L / STT_SAMPLE_RATE_HZ
        }

        val emitted = ArrayList<SttTranscriptSegment>()
        for (frameIndex in 0 until frameCount) {
            if (!continuousListening && _state.value == OfflineSttState.READY) break
            val offset = frameIndex * STT_FRAME_SAMPLES
            val frame = combined.copyOfRange(offset, offset + STT_FRAME_SAMPLES)
            val frameStartMs = combinedStartMs + offset * 1000L / STT_SAMPLE_RATE_HZ
            processFrameInternal(frame, frameStartMs, emitted)
        }
        return emitted
    }

    /** Short-PCM convenience overload for mic buffers. */
    fun feedPcm16Frame(
        samples: ShortArray,
        sampleRateHz: Int,
        timestampMs: Long,
    ): List<SttTranscriptSegment> {
        val floats = FloatArray(samples.size) { index -> samples[index].toFloat() / 32768f }
        return feedPcmFrame(floats, sampleRateHz, timestampMs)
    }

    /**
     * Flushes the endpointer at end of stream, emitting a final transcript for
     * any active utterance. Sub-minimum speech candidates are discarded.
     */
    fun flush(timestampMs: Long = endpointer.currentEndMs): List<SttTranscriptSegment> {
        val current = _state.value
        if (current != OfflineSttState.LISTENING && current != OfflineSttState.READY) {
            return emptyList()
        }
        if (activeTier == null) return emptyList()
        val utterance = endpointer.flush(timestampMs)
        resetCarry()
        nextPartialDecodeAtMs = Long.MAX_VALUE
        if (utterance == null) return emptyList()
        val segment = decodeUtterance(
            samples = utterance.samples,
            startMs = utterance.startMs,
            endMs = utterance.endMs,
            isFinal = true,
        )
        utteranceIndex++
        if (_state.value !is OfflineSttState.ERROR) {
            _state.value = if (continuousListening) {
                OfflineSttState.LISTENING
            } else {
                OfflineSttState.READY
            }
        }
        return if (segment == null) emptyList() else listOf(segment)
    }

    /** Releases the active decoder and returns to UNLOADED. */
    fun release() {
        if (_state.value != OfflineSttState.UNLOADED || activeTier != null) {
            runCatching { backend.release() }
        }
        endpointer.reset()
        resetCarry()
        utteranceIndex = 0
        nextPartialDecodeAtMs = Long.MAX_VALUE
        activeTier = null
        languageHint = null
        lastLanguageResult = null
        _state.value = OfflineSttState.UNLOADED
    }

    override fun close() = release()

    private fun processFrameInternal(
        frame: FloatArray,
        frameStartMs: Long,
        emitted: MutableList<SttTranscriptSegment>,
    ) {
        val frameEndMs = frameStartMs + STT_FRAME_DURATION_MS
        val result = endpointer.processFrame(frame, frameStartMs)
        if (result.speechStarted) {
            nextPartialDecodeAtMs = if (partialDecodeIntervalMs > 0L) {
                frameEndMs + partialDecodeIntervalMs
            } else {
                Long.MAX_VALUE
            }
            if (_state.value == OfflineSttState.READY) {
                _state.value = OfflineSttState.LISTENING
            }
        }

        if (result.isSpeech &&
            endpointer.state == EndpointerState.SPEECH &&
            partialDecodeIntervalMs > 0L &&
            frameEndMs >= nextPartialDecodeAtMs
        ) {
            val snapshot = endpointer.currentUtteranceSamples()
            if (snapshot.isNotEmpty()) {
                val startMs = endpointer.currentCaptureStartMs() ?: frameStartMs
                val segment = decodeUtterance(
                    samples = snapshot,
                    startMs = startMs,
                    endMs = endpointer.currentEndMs,
                    isFinal = false,
                )
                if (segment != null) emitted.add(segment)
                nextPartialDecodeAtMs = frameEndMs + partialDecodeIntervalMs
            }
        }

        val utterance = result.utterance
        if (utterance != null) {
            val segment = decodeUtterance(
                samples = utterance.samples,
                startMs = utterance.startMs,
                endMs = utterance.endMs,
                isFinal = true,
            )
            utteranceIndex++
            nextPartialDecodeAtMs = Long.MAX_VALUE
            if (_state.value !is OfflineSttState.ERROR) {
                _state.value = if (continuousListening) {
                    OfflineSttState.LISTENING
                } else {
                    OfflineSttState.READY
                }
            }
            if (segment != null) emitted.add(segment)
        }
    }

    private fun decodeUtterance(
        samples: FloatArray,
        startMs: Long,
        endMs: Long,
        isFinal: Boolean,
    ): SttTranscriptSegment? {
        val tier = activeTier ?: return null
        _state.value = OfflineSttState.DECODING
        val request = SttDecodeRequest(
            samples = samples,
            sampleRateHz = STT_SAMPLE_RATE_HZ,
            languageHint = languageHint,
            isFinal = isFinal,
            tier = tier,
            startMs = startMs,
            endMs = endMs,
            utteranceIndex = utteranceIndex,
        )
        val result = try {
            backend.decode(request)
        } catch (error: Throwable) {
            _state.value = OfflineSttState.ERROR(
                error.message ?: "Offline STT decode failed",
                error,
            )
            return null
        }
        if (_state.value == OfflineSttState.DECODING) {
            _state.value = OfflineSttState.LISTENING
        }
        val text = result.text.trim()
        val rawLanguage = OfflineLanguageIdentifier.normalizeLanguageTag(result.language)
        val language = rawLanguage
            ?: languageHint
            ?: OfflineLanguageIdentifier.DEFAULT_LANGUAGE
        val confidence = if (result.confidence.isNaN()) {
            0f
        } else {
            result.confidence.coerceIn(0f, 1f)
        }
        val latency = result.decodeLatencyMs.coerceAtLeast(0L)
        if (text.isEmpty()) return null

        lastLanguageResult = OfflineLanguageIdentifier.identify(text, language)
        return SttTranscriptSegment(
            text = text,
            language = language,
            confidence = confidence,
            isFinal = isFinal,
            startMs = startMs,
            endMs = endMs,
            decodeLatencyMs = latency,
        )
    }

    private fun resetCarry() {
        carrySamples = FloatArray(0)
        carryStartMs = 0L
    }

    private fun resetStreamInternal(resetUtteranceIndex: Boolean) {
        endpointer.reset()
        resetCarry()
        nextPartialDecodeAtMs = Long.MAX_VALUE
        if (resetUtteranceIndex) utteranceIndex = 0
    }
}
