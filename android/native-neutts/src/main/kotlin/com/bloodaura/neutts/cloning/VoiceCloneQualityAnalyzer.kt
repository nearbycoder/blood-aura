package com.bloodaura.neutts.cloning

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pre-recording verdict shown in Voice Studio before the user invokes
 * `neutts_voice_create` (NeuTTS Mini 1 on-device voice cloning).
 */
enum class VoiceCloneVerdict {
    STUDIO_READY,
    GOOD,
    USABLE_WITH_CLEANUP,
    RE_RECORD_RECOMMENDED,
}

/**
 * Full acoustic diagnostic report for a 5-8 s voice cloning reference take.
 *
 * All dB values are dBFS (0 dBFS == full scale +/-1.0). Fractions such as
 * [activeSpeechRatio] and [voicedFrameRatio] are in `0.0..1.0`; percentages such as
 * [clippedPercent] and [pitchStabilityPercent] are in `0..100`.
 */
data class VoiceCloneQualityReport(
    val sampleCount: Int,
    val sampleRateHz: Int,
    val durationSeconds: Double,
    val durationInIdealRange: Boolean,
    val durationWithinHardBounds: Boolean,
    val activeSpeechRatio: Double,
    val peakDbfs: Double,
    val rmsDbfs: Double,
    val crestFactorDb: Double,
    val dcOffset: Double,
    val hasDcOffset: Boolean,
    val clippedSamples: Int,
    val clippedRuns: Int,
    val clippedPercent: Double,
    val hasClipping: Boolean,
    val snrDb: Double,
    val isNoisy: Boolean,
    val isStudioSnr: Boolean,
    val medianPitchHz: Double,
    val voicedFrameRatio: Double,
    val pitchStabilityPercent: Double,
    val hasVoicedSpeech: Boolean,
    val readinessScore: Int,
    val verdict: VoiceCloneVerdict,
    val tips: List<String>,
)

/**
 * A curated read-aloud calibration sentence for one of NeuTTS Mini 1's 9 languages,
 * tuned to hit broad phonemic coverage within a single 6-7 second take.
 */
data class VoiceCloneCalibrationPrompt(
    val languageCode: String,
    val title: String,
    val text: String,
    val estimatedSeconds: Double = 6.5,
)

/**
 * On-device 5-8 s NeuTTS voice clone audio quality analyzer & pre-conditioner.
 *
 * Completely dependency-free pure Kotlin DSP so it runs in unit tests on the JVM and
 * on-device on XREAL Aura's ARM64 CPU.
 */
object VoiceCloneQualityAnalyzer {

    const val TARGET_SAMPLE_RATE = 24_000
    const val IDEAL_MIN_SECONDS = 5.0
    const val IDEAL_MAX_SECONDS = 8.0
    const val HARD_MIN_SECONDS = 3.0
    const val HARD_MAX_SECONDS = 15.0
    const val CLIPPING_THRESHOLD = 0.99f
    const val DC_OFFSET_THRESHOLD = 0.01
    const val NOISY_SNR_DB = 15.0
    const val STUDIO_SNR_DB = 22.0
    const val TARGET_PEAK = 0.708f // -3 dBFS
    const val HIGH_PASS_HZ = 80.0
    const val SILENCE_PADDING_SECONDS = 0.080
    const val MIN_PITCH_HZ = 75.0
    const val MAX_PITCH_HZ = 450.0

    private const val DB_FLOOR = -120.0
    private const val SILENCE_RMS_THRESHOLD = 1e-5f
    private const val POWER_FLOOR = 1e-10
    private const val MAX_SNR_DB = 60.0

    // ------------------------------------------------------------------ public API

    /**
     * Analyzes mono float PCM (arbitrary sample rate, typically 24000 Hz or 48000 Hz)
     * and returns a full quality report with readiness score, verdict and actionable tips.
     */
    fun analyze(pcm: FloatArray, sampleRateHz: Int): VoiceCloneQualityReport {
        val sr = if (sampleRateHz > 0) sampleRateHz else TARGET_SAMPLE_RATE
        val samples = FloatArray(pcm.size) { pcm[it].takeIf { v -> v.isFinite() } ?: 0f }
        val duration = if (sampleRateHz > 0) samples.size.toDouble() / sampleRateHz else 0.0

        // Peak / RMS / DC
        var peak = 0f
        var sumSquares = 0.0
        var sum = 0.0
        for (v in samples) {
            val a = abs(v)
            if (a > peak) peak = a
            sumSquares += v.toDouble() * v.toDouble()
            sum += v.toDouble()
        }
        val peakForDb = peak.toDouble().coerceAtLeast(1e-6)
        val peakDb = if (samples.isEmpty()) DB_FLOOR else (20.0 * log10(peakForDb)).coerceAtLeast(DB_FLOOR)
        val rms = if (samples.isEmpty()) 0.0 else sqrt(sumSquares / samples.size)
        val rmsDb = if (samples.isEmpty() || rms < 1e-6) DB_FLOOR else (20.0 * log10(rms)).coerceAtLeast(DB_FLOOR)
        val crest = if (samples.isEmpty() || rms < 1e-6) 0.0 else peakDb - rmsDb
        val dc = if (samples.isEmpty()) 0.0 else sum / samples.size
        val hasDc = abs(dc) > DC_OFFSET_THRESHOLD

        // Hard clipping
        var clippedSamples = 0
        var clippedRuns = 0
        var inRun = false
        for (v in samples) {
            if (abs(v) >= CLIPPING_THRESHOLD) {
                clippedSamples++
                if (!inRun) {
                    clippedRuns++
                    inRun = true
                }
            } else {
                inRun = false
            }
        }
        val clippedPercent = if (samples.isEmpty()) 0.0 else clippedSamples * 100.0 / samples.size
        val hasClipping = clippedSamples > 0

        // Frame statistics (20 ms frames, 10 ms hop)
        val frames = frameRms(samples, sr)
        val maxFrameRms = frames.maxOrNull() ?: 0f
        val speechThreshold = max(0.008f, maxFrameRms * 0.1f)
        val activeFrames = if (maxFrameRms < SILENCE_RMS_THRESHOLD) 0 else frames.count { it >= speechThreshold }
        val activeSpeechRatio = if (frames.isEmpty()) 0.0 else activeFrames.toDouble() / frames.size

        val pitchStats = analyzePitch(samples, sr, maxFrameRms)
        val frameSnrDb = estimateSnr(frames)
        val periodicSnrDb = if (pitchStats.meanPeakCorr > 0.5) {
            (-10.0 * log10((1.0 - pitchStats.meanPeakCorr).coerceAtLeast(1e-6))).coerceIn(0.0, MAX_SNR_DB)
        } else {
            0.0
        }
        val snrDb = max(frameSnrDb, periodicSnrDb)
        val voicedRatio = pitchStats.voicedFrameRatio
        val hasVoiced = voicedRatio >= 0.03
        val medianPitch = pitchStats.medianPitchHz
        val stability = pitchStats.stabilityPercent

        val durationIdeal = duration >= IDEAL_MIN_SECONDS && duration <= IDEAL_MAX_SECONDS
        val durationHard = duration >= HARD_MIN_SECONDS && duration <= HARD_MAX_SECONDS

        val rawScore = computeScore(
            durationSeconds = duration,
            activeSpeechRatio = activeSpeechRatio,
            snrDb = snrDb,
            clippedPercent = clippedPercent,
            voicedFrameRatio = voicedRatio,
            pitchStabilityPercent = stability,
            dcOffset = dc,
        )
        val score = when {
            samples.isEmpty() || maxFrameRms < SILENCE_RMS_THRESHOLD -> 0
            !hasVoiced -> (rawScore * 0.35).roundToInt().coerceIn(0, 30)
            !durationHard -> min(rawScore, 35)
            else -> rawScore
        }

        val studioCandidate = durationIdeal &&
            snrDb >= STUDIO_SNR_DB &&
            clippedPercent < 0.05 &&
            hasVoiced &&
            !hasDc &&
            activeSpeechRatio >= 0.4
        val verdict = when {
            !durationHard || !hasVoiced -> VoiceCloneVerdict.RE_RECORD_RECOMMENDED
            score >= 85 && studioCandidate -> VoiceCloneVerdict.STUDIO_READY
            score >= 70 && snrDb >= NOISY_SNR_DB && clippedPercent < 0.5 && hasVoiced &&
                duration in 4.0..10.0 -> VoiceCloneVerdict.GOOD
            score >= 45 -> VoiceCloneVerdict.USABLE_WITH_CLEANUP
            else -> VoiceCloneVerdict.RE_RECORD_RECOMMENDED
        }

        val tips = buildTips(
            durationSeconds = duration,
            activeSpeechRatio = activeSpeechRatio,
            snrDb = snrDb,
            hasClipping = hasClipping,
            hasDcOffset = hasDc,
            hasVoiced = hasVoiced,
            pitchStabilityPercent = stability,
            durationHard = durationHard,
        )

        return VoiceCloneQualityReport(
            sampleCount = samples.size,
            sampleRateHz = sr,
            durationSeconds = duration,
            durationInIdealRange = durationIdeal,
            durationWithinHardBounds = durationHard,
            activeSpeechRatio = activeSpeechRatio,
            peakDbfs = peakDb,
            rmsDbfs = rmsDb,
            crestFactorDb = crest,
            dcOffset = dc,
            hasDcOffset = hasDc,
            clippedSamples = clippedSamples,
            clippedRuns = clippedRuns,
            clippedPercent = clippedPercent,
            hasClipping = hasClipping,
            snrDb = snrDb,
            isNoisy = snrDb < NOISY_SNR_DB,
            isStudioSnr = snrDb >= STUDIO_SNR_DB,
            medianPitchHz = medianPitch,
            voicedFrameRatio = voicedRatio,
            pitchStabilityPercent = stability,
            hasVoicedSpeech = hasVoiced,
            readinessScore = score,
            verdict = verdict,
            tips = tips,
        )
    }

    /**
     * Pre-conditions a reference take for `neutts_voice_create`:
     * DC removal -> silence trim with 80 ms natural padding -> 80 Hz high-pass ->
     * peak normalization to -3 dBFS (0.708) -> resample to 24000 Hz mono float.
     *
     * Returns an empty array if the input is empty, invalid, or silent.
     */
    fun prepareForVoiceCloning(pcm: FloatArray, sampleRateHz: Int): FloatArray {
        if (pcm.isEmpty() || sampleRateHz <= 0) return FloatArray(0)
        val samples = FloatArray(pcm.size) { pcm[it].takeIf { v -> v.isFinite() } ?: 0f }

        // 1. Remove DC offset
        var sum = 0.0
        for (v in samples) sum += v
        val mean = (sum / samples.size).toFloat()
        var peak = 0f
        for (i in samples.indices) {
            val v = samples[i] - mean
            samples[i] = v
            val a = abs(v)
            if (a > peak) peak = a
        }
        if (peak < SILENCE_RMS_THRESHOLD) return FloatArray(0)

        // 2. Trim leading/trailing silence while preserving 80 ms padding
        val trimmed = trimSilence(samples, sampleRateHz)
        if (trimmed.isEmpty()) return FloatArray(0)

        // 3. 80 Hz high-pass filter
        val filtered = highPass(trimmed, sampleRateHz, HIGH_PASS_HZ)

        // 4. Peak normalize cleanly to -3 dBFS (0.708)
        var filteredPeak = 0f
        for (v in filtered) {
            val a = abs(v)
            if (a > filteredPeak) filteredPeak = a
        }
        if (filteredPeak < 1e-6f) return FloatArray(0)
        val gain = TARGET_PEAK / filteredPeak
        for (i in filtered.indices) {
            filtered[i] = (filtered[i] * gain).coerceIn(-TARGET_PEAK, TARGET_PEAK)
        }

        // 5. Resample to 24000 Hz mono float
        return resample(filtered, sampleRateHz, TARGET_SAMPLE_RATE)
    }

    // ------------------------------------------------------------------ DSP internals

    private fun frameRms(samples: FloatArray, sampleRateHz: Int, frameMs: Int = 20, hopMs: Int = 10): FloatArray {
        if (samples.isEmpty()) return FloatArray(0)
        val frameLen = max(1, sampleRateHz * frameMs / 1000)
        val hop = max(1, sampleRateHz * hopMs / 1000)
        if (samples.size <= frameLen) {
            var sum = 0.0
            for (v in samples) sum += v.toDouble() * v.toDouble()
            return floatArrayOf(sqrt(sum / samples.size).toFloat())
        }
        val count = ((samples.size - frameLen) / hop) + 1
        val out = FloatArray(count)
        for (f in 0 until count) {
            val start = f * hop
            var sum = 0.0
            for (i in start until start + frameLen) {
                val v = samples[i]
                sum += v.toDouble() * v.toDouble()
            }
            out[f] = sqrt(sum / frameLen).toFloat()
        }
        return out
    }

    private fun estimateSnr(frames: FloatArray): Double {
        if (frames.isEmpty()) return 0.0
        val powers = DoubleArray(frames.size) { frames[it].toDouble() * frames[it].toDouble() }
        powers.sort()
        val k = max(1, frames.size / 5)
        var bottom = 0.0
        for (i in 0 until k) bottom += powers[i]
        bottom /= k
        var top = 0.0
        for (i in frames.size - k until frames.size) top += powers[i]
        top /= k
        if (top < 1e-12) return 0.0
        val noise = max(bottom, POWER_FLOOR)
        val snr = 10.0 * log10(top / noise)
        return snr.coerceIn(0.0, MAX_SNR_DB)
    }

    private data class PitchStats(
        val medianPitchHz: Double,
        val voicedFrameRatio: Double,
        val stabilityPercent: Double,
        val meanPeakCorr: Double = 0.0,
    )

    private fun analyzePitch(samples: FloatArray, sampleRateHz: Int, activeThresholdRms: Float): PitchStats {
        if (samples.isEmpty() || sampleRateHz <= 0) return PitchStats(0.0, 0.0, 0.0)
        if (!(sampleRateHz / MIN_PITCH_HZ > 2.0)) return PitchStats(0.0, 0.0, 0.0)

        // Decimate/resample to at most 8 kHz for fast autocorrelation (F0 <= 450 Hz).
        val targetRate = min(sampleRateHz, 8000)
        val mono = if (targetRate == sampleRateHz) samples else resample(samples, sampleRateHz, targetRate)
        if (mono.isEmpty()) return PitchStats(0.0, 0.0, 0.0)

        val frameLen = max(1, targetRate * 40 / 1000)
        val hop = max(1, targetRate * 20 / 1000)
        if (mono.size < frameLen) return PitchStats(0.0, 0.0, 0.0)
        val frameCount = ((mono.size - frameLen) / hop) + 1

        // RMS-based active gate relative to the loudest frames of the decimated signal.
        val rmsFrames = FloatArray(frameCount)
        var maxRms = 0f
        for (f in 0 until frameCount) {
            val start = f * hop
            var sum = 0.0
            for (i in start until start + frameLen) {
                val v = mono[i]
                sum += v.toDouble() * v.toDouble()
            }
            val r = sqrt(sum / frameLen).toFloat()
            rmsFrames[f] = r
            if (r > maxRms) maxRms = r
        }
        if (maxRms < SILENCE_RMS_THRESHOLD) return PitchStats(0.0, 0.0, 0.0)
        val gate = max(0.004f, maxRms * 0.1f)

        val minLag = max(2, (targetRate / MAX_PITCH_HZ).toInt())
        val maxLag = min((targetRate / MIN_PITCH_HZ).toInt(), frameLen - 2)
        if (maxLag <= minLag + 1) return PitchStats(0.0, 0.0, 0.0)

        val pitches = ArrayList<Double>()
        val frame = DoubleArray(frameLen)
        val corr = DoubleArray(maxLag + 1)
        var activeCount = 0
        var corrSum = 0.0

        for (f in 0 until frameCount) {
            if (rmsFrames[f] < gate) continue
            val start = f * hop
            var mean = 0.0
            for (i in 0 until frameLen) {
                val v = mono[start + i].toDouble()
                frame[i] = v
                mean += v
            }
            mean /= frameLen
            var energy = 0.0
            for (i in 0 until frameLen) {
                val v = frame[i] - mean
                frame[i] = v
                energy += v * v
            }
            if (energy < 1e-7) continue

            var bestCorr = 0.0
            var bestLag = -1
            activeCount++
            for (lag in minLag..maxLag) {
                var num = 0.0
                var left = 0.0
                var right = 0.0
                val n = frameLen - lag
                for (i in 0 until n) {
                    val a = frame[i]
                    val b = frame[i + lag]
                    num += a * b
                    left += a * a
                    right += b * b
                }
                val denom = sqrt(left * right)
                val r = if (denom < 1e-12) 0.0 else num / denom
                corr[lag] = r
                if (r > bestCorr) {
                    bestCorr = r
                    bestLag = lag
                }
            }
            corrSum += bestCorr.coerceAtLeast(0.0)
            if (bestCorr < 0.45 || bestLag < 0) continue

            // Prefer the smallest local peak close to the global peak to avoid octave-down errors.
            var chosen = bestLag
            val threshold = bestCorr * 0.85
            for (lag in minLag + 1 until maxLag) {
                val c = corr[lag]
                if (c >= threshold && c >= corr[lag - 1] && c >= corr[lag + 1]) {
                    chosen = lag
                    break
                }
            }
            val pitch = targetRate.toDouble() / chosen
            if (pitch in MIN_PITCH_HZ..MAX_PITCH_HZ) pitches.add(pitch)
        }

        val voicedRatio = pitches.size.toDouble() / frameCount
        val meanCorr = if (activeCount > 0) corrSum / activeCount else 0.0
        if (pitches.isEmpty()) return PitchStats(0.0, voicedRatio, 0.0, meanCorr)

        val sorted = pitches.sorted()
        val median = if (sorted.size % 2 == 1) {
            sorted[sorted.size / 2]
        } else {
            (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
        }
        var variance = 0.0
        for (p in pitches) {
            val d = p - median
            variance += d * d
        }
        val stdDev = sqrt(variance / pitches.size)
        val cv = if (median > 0) stdDev / median else 1.0
        val stability = ((1.0 - cv).coerceIn(0.0, 1.0)) * 100.0
        return PitchStats(median, voicedRatio, stability, meanCorr)
    }

    private fun computeScore(
        durationSeconds: Double,
        activeSpeechRatio: Double,
        snrDb: Double,
        clippedPercent: Double,
        voicedFrameRatio: Double,
        pitchStabilityPercent: Double,
        dcOffset: Double,
    ): Int {
        // Duration: 25 pts, full inside 5-8 s.
        val durationScore = when {
            durationSeconds in IDEAL_MIN_SECONDS..IDEAL_MAX_SECONDS -> 25.0
            durationSeconds in HARD_MIN_SECONDS..IDEAL_MIN_SECONDS ->
                10.0 + 15.0 * ((durationSeconds - HARD_MIN_SECONDS) / (IDEAL_MIN_SECONDS - HARD_MIN_SECONDS))
            durationSeconds in IDEAL_MAX_SECONDS..HARD_MAX_SECONDS ->
                5.0 + 20.0 * ((HARD_MAX_SECONDS - durationSeconds) / (HARD_MAX_SECONDS - IDEAL_MAX_SECONDS))
            else -> 0.0
        }

        // SNR: 25 pts, 5 dB -> 0, 30 dB -> 25.
        val snrScore = ((snrDb - 5.0) / 25.0).coerceIn(0.0, 1.0) * 25.0

        // Clipping: 20 pts, 2% clipped -> 0.
        val clippingScore = (1.0 - (clippedPercent / 2.0).coerceIn(0.0, 1.0)) * 20.0

        // Active speech continuity: 15 pts, 60% active -> full.
        val speechScore = (activeSpeechRatio / 0.6).coerceIn(0.0, 1.0) * 15.0

        // Voicing + pitch stability: 15 pts (10 voicing, 5 stability).
        val voicedScore = (voicedFrameRatio / 0.35).coerceIn(0.0, 1.0) * 10.0
        val stabilityScore = if (voicedFrameRatio < 0.03) 0.0 else (pitchStabilityPercent / 100.0).coerceIn(0.0, 1.0) * 5.0

        // DC offset: 5 pts.
        val dcPenalty = if (abs(dcOffset) <= 0.005) 0.0 else ((abs(dcOffset) - 0.005) / 0.045).coerceIn(0.0, 1.0)
        val dcScore = (1.0 - dcPenalty) * 5.0

        val total = durationScore + snrScore + clippingScore + speechScore + voicedScore + stabilityScore + dcScore
        return total.roundToInt().coerceIn(0, 100)
    }

    private fun buildTips(
        durationSeconds: Double,
        activeSpeechRatio: Double,
        snrDb: Double,
        hasClipping: Boolean,
        hasDcOffset: Boolean,
        hasVoiced: Boolean,
        pitchStabilityPercent: Double,
        durationHard: Boolean,
    ): List<String> {
        val tips = LinkedHashSet<String>()
        if (hasClipping) tips.add("Speak slightly softer to avoid clipping")
        if (snrDb < NOISY_SNR_DB) {
            tips.add("Move away from fan noise")
        } else if (snrDb < STUDIO_SNR_DB && activeSpeechRatio > 0) {
            tips.add("Move slightly closer to the microphone and reduce background noise")
        }
        if (durationSeconds > 0.0 && durationSeconds < IDEAL_MIN_SECONDS) {
            val seconds = ceil(IDEAL_MIN_SECONDS - durationSeconds).toInt().coerceAtLeast(1)
            tips.add("Record $seconds more seconds")
        }
        if (durationSeconds > IDEAL_MAX_SECONDS) {
            tips.add("Trim the recording to 5 to 8 seconds for best results")
        }
        if (!hasVoiced) tips.add("Speak clearly in full sentences")
        if (hasVoiced && pitchStabilityPercent < 70.0) tips.add("Hold a steady pitch and speak naturally")
        if (hasDcOffset) tips.add("Remove DC offset or move away from electrical hum")
        if (activeSpeechRatio < 0.4 && durationSeconds >= IDEAL_MIN_SECONDS) {
            tips.add("Speak continuously without long pauses")
        }
        if (!durationHard) tips.add("Re-record in a quiet room")
        return tips.toList()
    }

    private fun trimSilence(samples: FloatArray, sampleRateHz: Int): FloatArray {
        val frameLen = max(1, sampleRateHz * 20 / 1000)
        val hop = max(1, sampleRateHz * 10 / 1000)
        if (samples.size <= frameLen) return samples.copyOf()

        val frameCount = ((samples.size - frameLen) / hop) + 1
        val rmsFrames = FloatArray(frameCount)
        var maxRms = 0f
        for (f in 0 until frameCount) {
            val start = f * hop
            var sum = 0.0
            for (i in start until start + frameLen) {
                val v = samples[i]
                sum += v.toDouble() * v.toDouble()
            }
            val r = sqrt(sum / frameLen).toFloat()
            rmsFrames[f] = r
            if (r > maxRms) maxRms = r
        }
        if (maxRms < SILENCE_RMS_THRESHOLD) return FloatArray(0)
        val threshold = max(0.006f, maxRms * 0.04f)

        var first = -1
        var last = -1
        for (f in 0 until frameCount) {
            if (rmsFrames[f] >= threshold) {
                if (first < 0) first = f
                last = f
            }
        }
        if (first < 0) return FloatArray(0)

        val startSample = first * hop
        val endSample = min(samples.size, last * hop + frameLen)
        val pad = (sampleRateHz * SILENCE_PADDING_SECONDS).toInt()
        val from = max(0, startSample - pad)
        val to = min(samples.size, endSample + pad)
        return samples.copyOfRange(from, to)
    }

    private fun highPass(samples: FloatArray, sampleRateHz: Int, cutoffHz: Double): FloatArray {
        val out = FloatArray(samples.size)
        if (samples.isEmpty()) return out
        val fc = min(cutoffHz, sampleRateHz * 0.45)
        if (fc <= 0.0) return samples.copyOf()
        val w0 = 2.0 * Math.PI * fc / sampleRateHz
        val alpha = sin(w0) / (2.0 * 0.7071067811865476)
        val cosW0 = cos(w0)
        val b0 = (1.0 + cosW0) / 2.0
        val b1 = -(1.0 + cosW0)
        val b2 = (1.0 + cosW0) / 2.0
        val a0 = 1.0 + alpha
        val a1 = -2.0 * cosW0
        val a2 = 1.0 - alpha
        val nb0 = b0 / a0
        val nb1 = b1 / a0
        val nb2 = b2 / a0
        val na1 = a1 / a0
        val na2 = a2 / a0

        var z1 = 0.0
        var z2 = 0.0
        for (i in samples.indices) {
            val x = samples[i].toDouble()
            val y = nb0 * x + z1
            z1 = nb1 * x - na1 * y + z2
            z2 = nb2 * x - na2 * y
            out[i] = y.toFloat()
        }
        return out
    }

    private fun resample(samples: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (samples.isEmpty() || fromRate <= 0 || toRate <= 0) return FloatArray(0)
        if (fromRate == toRate) return samples.copyOf()
        val outLen = max(1, (samples.size.toDouble() * toRate / fromRate).roundToInt())
        val out = FloatArray(outLen)
        val ratio = toRate.toDouble() / fromRate
        val lastIndex = samples.size - 1
        for (i in 0 until outLen) {
            val srcPos = i / ratio
            val i0 = floor(srcPos).toInt().coerceIn(0, lastIndex)
            val i1 = min(i0 + 1, lastIndex)
            val frac = (srcPos - i0).toFloat()
            out[i] = samples[i0] * (1f - frac) + samples[i1] * frac
        }
        return out
    }

    // ------------------------------------------------------------------ calibration prompts

    /**
     * Nine calibrated read-aloud prompts (one per NeuTTS Mini 1 language), each designed
     * to take roughly 6-7 seconds and stress a wide range of phonemes.
     */
    val calibrationPrompts: List<VoiceCloneCalibrationPrompt> = listOf(
        VoiceCloneCalibrationPrompt(
            languageCode = "en",
            title = "English calibration",
            text = "The quick brown fox jumps over the lazy dog, while bright silver stars shimmer above the quiet valley and gentle rivers flow.",
        ),
        VoiceCloneCalibrationPrompt(
            languageCode = "de",
            title = "Deutsch calibration",
            text = "Zw\u00f6lf Boxk\u00e4mpfer jagten Eva quer \u00fcber den gro\u00dfen Sylter Deich, w\u00e4hrend ruhige Wellen sanft an den steinigen K\u00fcstenbrand ziehen.",
        ),
        VoiceCloneCalibrationPrompt(
            languageCode = "es",
            title = "Espa\u00f1ol calibration",
            text = "El veloz murci\u00e9lago hind\u00fa com\u00eda feliz cardillo y kiwi, mientras la cig\u00fce\u00f1a tocaba el saxof\u00f3n detr\u00e1s del palenque de paja.",
        ),
        VoiceCloneCalibrationPrompt(
            languageCode = "fr",
            title = "Fran\u00e7ais calibration",
            text = "Le vieux juge blond fume pr\u00e8s du quai, tandis qu'un z\u00e8bre curieux observe la pluie fine tomber sur les toits gris du village.",
        ),
        VoiceCloneCalibrationPrompt(
            languageCode = "it",
            title = "Italiano calibration",
            text = "Mentre il giovane gnomo accompagna il vecchio musicista, la volpe salta sopra il quieto fido e osserva il cielo azzurro.",
        ),
        VoiceCloneCalibrationPrompt(
            languageCode = "ja",
            title = "\u65e5\u672c\u8a9e calibration",
            text = "\u4eca\u65e5\u306f\u826f\u3044\u5929\u6c17\u3067\u3059\u306d\u3002\u99c5\u524d\u306e\u5c0f\u3055\u306a\u5596\u8336\u5e97\u3067\u3001\u6e29\u304b\u3044\u304a\u8336\u3092\u98f2\u307f\u306a\u304c\u3089\u3001\u9759\u304b\u306a\u97f3\u697d\u3092\u8074\u304d\u307e\u3057\u3087\u3046\u3002",
        ),
        VoiceCloneCalibrationPrompt(
            languageCode = "ko",
            title = "\ud55c\uad6d\uc5b4 calibration",
            text = "\uc548\ub155\ud558\uc138\uc694, \uc624\ub298\uc740 \ub9d1\uace0 \ud654\ucc3d\ud55c \ub0a0\uc528\ub77c\uc11c \uacf5\uc6d0\uc744 \ucc9c\ucc9c\ud788 \uc0b0\ucc45\ud558\uba70 \uc0c8\uc18c\ub9ac\uc640 \ubc14\ub78c \uc18c\ub9ac\ub97c \uc990\uacfc\uc2b5\ub2c8\ub2e4.",
        ),
        VoiceCloneCalibrationPrompt(
            languageCode = "pt",
            title = "Portugu\u00eas calibration",
            text = "O jovem rapaz caminhava pela manh\u00e3 ensolarada, enquanto o vento suave balan\u00e7ava as folhas verdes do grande jardim florido.",
        ),
        VoiceCloneCalibrationPrompt(
            languageCode = "zh",
            title = "\u4e2d\u6587 calibration",
            text = "\u6e05\u6668\u7684\u9633\u5149\u6d12\u5728\u6e56\u9762\u4e0a\uff0c\u5fae\u98ce\u5439\u8fc7\u67f3\u6811\uff0c\u8fdc\u5904\u7684\u5c71\u5ce6\u82e5\u9690\u82e5\u73b0\uff0c\u5b69\u5b50\u4eec\u5728\u516c\u56ed\u91cc\u5f00\u5fc3\u5730\u7b11\u7740\u3002",
        ),
    )

    val calibrationPromptByLanguage: Map<String, VoiceCloneCalibrationPrompt> =
        calibrationPrompts.associateBy { it.languageCode }

    /**
     * Returns the curated calibration prompt for [languageCode]. Accepts region variants
     * such as `en-GB`/`en_US` and falls back to English for unknown or blank codes.
     */
    fun calibrationPrompt(languageCode: String?): VoiceCloneCalibrationPrompt {
        val raw = languageCode?.trim().orEmpty()
        if (raw.isEmpty()) return calibrationPromptByLanguage.getValue("en")
        val direct = calibrationPromptByLanguage[raw.lowercase()]
        if (direct != null) return direct
        val base = raw.substringBefore('-').substringBefore('_').lowercase()
        return calibrationPromptByLanguage[base] ?: calibrationPromptByLanguage.getValue("en")
    }
}
