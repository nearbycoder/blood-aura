package com.bloodaura.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.sqrt

data class VoiceCaptureConfig(
    val sampleRate: Int = 16_000,
    val frameMs: Int = 20,
    /**
     * XREAL Aura's 4-microphone beamforming array is engaged through the platform
     * `VOICE_RECOGNITION` source (hardware beamforming + noise suppression).
     */
    val audioSource: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION,
    /** Echo-cancelled source for TTS barge-in monitoring (VOICE_COMMUNICATION engages AEC). */
    val bargeInAudioSource: Int = MediaRecorder.AudioSource.VOICE_COMMUNICATION,
    val speechThresholdRms: Float = 0.040f,
    val bargeInThresholdRms: Float = 0.100f,
    val silenceHangoverMs: Int = 650,
    val minSpeechMs: Int = 160,
    val bargeInFrames: Int = 2,
    val noiseFloorMultiplier: Float = 2.2f,
    val bargeInNoiseMultiplier: Float = 5.0f,
    val enableEchoCancellation: Boolean = true,
)

/** One 20 ms VAD-annotated frame from Aura's microphone array. */
data class VoiceFrame(
    val samples: ShortArray,
    /** Normalized RMS energy in [0, 1]. */
    val rms: Float,
    val isSpeech: Boolean,
    val speechStarted: Boolean,
    val speechEnded: Boolean,
    /** True when assistant speech is active AND user energy crossed the barge-in threshold. */
    val bargeIn: Boolean,
    val timestampMs: Long,
    val durationMs: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VoiceFrame) return false
        return rms == other.rms && isSpeech == other.isSpeech && speechStarted == other.speechStarted &&
            speechEnded == other.speechEnded && bargeIn == other.bargeIn && timestampMs == other.timestampMs &&
            durationMs == other.durationMs && samples.contentEquals(other.samples)
    }

    override fun hashCode(): Int {
        var result = samples.contentHashCode()
        result = 31 * result + rms.hashCode()
        result = 31 * result + isSpeech.hashCode()
        result = 31 * result + speechStarted.hashCode()
        result = 31 * result + speechEnded.hashCode()
        result = 31 * result + bargeIn.hashCode()
        result = 31 * result + timestampMs.hashCode()
        result = 31 * result + durationMs
        return result
    }
}

/**
 * 4-mic beamforming capture + RMS energy VAD + barge-in detector for XREAL Aura.
 *
 * Modes:
 *  - [startContinuous]: full VAD stream used with a pluggable [LocalSttBridge].
 *    Emits [VoiceFrame]s at ~50 Hz and flags instant barge-in while the assistant speaks.
 *  - [startBargeInMonitor]: lightweight high-threshold monitor used while the
 *    system `SpeechRecognizer` is paused during TTS playback.
 *  - [recordSample]: 5–8 s mono recording for on-device NeuTTS Mini 1 voice cloning.
 */
class AuraVoiceCapture(
    private val context: Context,
    val config: VoiceCaptureConfig = VoiceCaptureConfig(),
) : Closeable {

    private enum class Mode { CONTINUOUS, BARGE_IN, SAMPLE }

    private class Capture(
        val mode: Mode,
        val record: AudioRecord,
        val echoCanceler: AcousticEchoCanceler?,
    ) {
        @Volatile var rms = 0f

        fun release() {
            runCatching { record.stop() }
            echoCanceler?.let {
                runCatching { it.enabled = false }
                runCatching { it.release() }
            }
            runCatching { record.release() }
        }
    }

    // Each recording owns its AudioRecord and echo canceler. Only the lifecycle
    // lock changes ownership. Reads and callbacks never hold it, so stopping the
    // microphone on the main thread doesn't have to join a blocked worker.
    private val lifecycleLock = Any()
    @Volatile private var active: Capture? = null

    val lastRms: Float get() = active?.rms ?: 0f
    val sampleRate: Int get() = config.sampleRate
    val isCapturing: Boolean get() = active != null

    val frameSamples: Int = (config.sampleRate * config.frameMs / 1000).coerceAtLeast(160)

    fun hasPermission(): Boolean {
        val appContext = context.applicationContext ?: context
        return ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    // --------------------------- continuous VAD ---------------------------

    /**
     * Starts continuous capture + VAD. No-op (returns true) if already capturing
     * continuously, so barge-in restarts don't drop the mic.
     */
    fun startContinuous(
        isAssistantSpeaking: () -> Boolean,
        onFrame: (VoiceFrame) -> Unit,
        onError: (Throwable) -> Unit = {},
    ): Boolean = startWorker(Mode.CONTINUOUS, "bloodaura-voice-vad") { capture ->
        runContinuousLoop(capture, isAssistantSpeaking, onFrame, onError)
    }

    fun stopContinuous() = stop(Mode.CONTINUOUS)

    // --------------------------- barge-in monitor ---------------------------

    fun startBargeInMonitor(
        isAssistantSpeaking: () -> Boolean = { true },
        onBargeIn: () -> Unit,
        onRms: (Float) -> Unit = {},
    ): Boolean = startWorker(Mode.BARGE_IN, "bloodaura-voice-bargein") { capture ->
        runBargeInLoop(capture, isAssistantSpeaking, onBargeIn, onRms)
    }

    fun stopBargeInMonitor() = stop(Mode.BARGE_IN)

    // ------------------------- 5-8 s clone sampler -------------------------

    /**
     * Records mono PCM for voice cloning. Returns float samples in [-1, 1] at
     * [sampleRate] (default 16 kHz), or null if permission/capture failed.
     */
    suspend fun recordSample(
        durationMs: Long = 6_500L,
        onProgress: (Float) -> Unit = {},
        onRms: (Float) -> Unit = {},
    ): FloatArray? = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext null
        val totalSamples = (config.sampleRate.toLong() * durationMs / 1000L).toInt().coerceAtLeast(1)
        val output = FloatArray(totalSamples)
        val capture = synchronized(lifecycleLock) { beginLocked(Mode.SAMPLE) } ?: return@withContext null
        try {
            val buffer = ShortArray(frameSamples)
            var written = 0
            var zeroReads = 0
            val startedAtNanos = System.nanoTime()
            // Capture should finish in roughly durationMs; a record that stalls or
            // trickles samples must not hold the microphone indefinitely.
            val budgetMs = durationMs.coerceAtLeast(0L).let {
                if (it > Long.MAX_VALUE - SAMPLE_TIMEOUT_SLACK_MS) Long.MAX_VALUE
                else it + SAMPLE_TIMEOUT_SLACK_MS
            }
            val budgetNanos = TimeUnit.MILLISECONDS.toNanos(budgetMs)
            while (written < totalSamples) {
                currentCoroutineContext().ensureActive()
                if (active !== capture) return@withContext null
                if (System.nanoTime() - startedAtNanos >= budgetNanos) return@withContext null
                val toRead = minOf(buffer.size, totalSamples - written)
                val read = capture.record.read(buffer, 0, toRead)
                if (read < 0) return@withContext null
                if (read == 0) {
                    if (++zeroReads > MAX_CONSECUTIVE_ZERO_READS) return@withContext null
                    if (!backOffZeroRead(capture)) return@withContext null
                    continue
                }
                zeroReads = 0
                if (active !== capture) return@withContext null
                var energy = 0.0
                for (i in 0 until read) {
                    val sample = buffer[i] / 32768f
                    output[written + i] = sample
                    energy += sample.toDouble() * sample.toDouble()
                }
                written += read
                val rms = sqrt(energy / read).toFloat()
                capture.rms = rms
                runCatching { onRms(rms) }
                if (active !== capture) return@withContext null
                runCatching { onProgress((written.toFloat() / totalSamples.toFloat()).coerceIn(0f, 1f)) }
            }
            // A cancellation during the last progress callback must discard
            // the recording too. Only the current owner can complete a sample.
            if (finish(capture)) output else null
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        } finally {
            finish(capture)
        }
    }

    override fun close() = stop()

    private fun startWorker(mode: Mode, name: String, loop: (Capture) -> Unit): Boolean =
        synchronized(lifecycleLock) {
            if (active?.mode == mode) return true
            val capture = beginLocked(mode) ?: return false
            try {
                thread(name = name, isDaemon = true) {
                    try {
                        loop(capture)
                    } finally {
                        finish(capture)
                    }
                }
                true
            } catch (e: Throwable) {
                finish(capture)
                throw e
            }
        }

    private fun beginLocked(mode: Mode): Capture? {
        stop()
        if (!hasPermission()) return null
        val capture = buildRecord(mode) ?: return null
        if (!startRecording(capture.record)) {
            capture.release()
            return null
        }
        active = capture
        return capture
    }

    private fun stop(mode: Mode? = null) {
        synchronized(lifecycleLock) {
            val capture = active ?: return
            if (mode == null || mode == capture.mode) finish(capture)
        }
    }

    private fun finish(capture: Capture): Boolean = synchronized(lifecycleLock) {
        if (active !== capture) return false
        active = null
        capture.release()
        true
    }

    private fun buildRecord(mode: Mode): Capture? {
        val audioSource = if (mode == Mode.BARGE_IN) config.bargeInAudioSource else config.audioSource
        var record: AudioRecord? = null
        var echoCanceler: AcousticEchoCanceler? = null
        return try {
            val minBuffer = AudioRecord.getMinBufferSize(
                config.sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            ).let { if (it > 0) it else frameSamples * 2 * 4 }
            val bufferBytes = maxOf(minBuffer, frameSamples * 2 * 6)
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(config.sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val built = AudioRecord.Builder()
                .setAudioSource(audioSource)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .build()
            record = built
            if (built.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { built.release() }
                return null
            }
            if (config.enableEchoCancellation && runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)) {
                val created = runCatching { AcousticEchoCanceler.create(built.audioSessionId) }.getOrNull()
                if (created != null) {
                    echoCanceler = created
                    runCatching { created.enabled = true }
                }
            }
            Capture(mode, built, echoCanceler)
        } catch (_: Throwable) {
            val canceler = echoCanceler
            if (canceler != null) {
                runCatching { canceler.enabled = false }
                runCatching { canceler.release() }
            }
            runCatching { record?.release() }
            null
        }
    }

    private fun startRecording(record: AudioRecord): Boolean {
        return try {
            record.startRecording()
            record.recordingState == AudioRecord.RECORDSTATE_RECORDING
        } catch (_: Throwable) {
            false
        }
    }

    private fun runContinuousLoop(
        capture: Capture,
        isAssistantSpeaking: () -> Boolean,
        onFrame: (VoiceFrame) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        val record = capture.record
        val buffer = ShortArray(frameSamples)
        val startedAt = SystemClock.elapsedRealtime()
        var noiseFloor = 0.01f
        var inSpeech = false
        var speechMs = 0
        var silenceMs = 0
        var aboveBargeFrames = 0
        var zeroReads = 0
        while (active === capture) {
            val read = try {
                record.read(buffer, 0, buffer.size)
            } catch (t: Throwable) {
                if (active === capture) runCatching { onError(t) }
                break
            }
            if (read < 0) break
            if (read == 0) {
                if (++zeroReads > MAX_CONSECUTIVE_ZERO_READS || !backOffZeroRead(capture)) break
                continue
            }
            zeroReads = 0
            if (active !== capture) break
            val rms = computeRms(buffer, read)
            capture.rms = rms
            noiseFloor = if (rms < noiseFloor) noiseFloor * 0.9f + rms * 0.1f else noiseFloor * 0.995f + rms * 0.005f
            val speechThreshold = maxOf(config.speechThresholdRms, noiseFloor * config.noiseFloorMultiplier)
            val bargeThreshold = maxOf(config.bargeInThresholdRms, noiseFloor * config.bargeInNoiseMultiplier)
            val isSpeech = rms >= speechThreshold
            var speechStarted = false
            var speechEnded = false
            if (isSpeech) {
                silenceMs = 0
                if (!inSpeech) {
                    inSpeech = true
                    speechMs = 0
                    speechStarted = true
                }
                speechMs += config.frameMs
            } else if (inSpeech) {
                silenceMs += config.frameMs
                if (silenceMs >= config.silenceHangoverMs) {
                    inSpeech = false
                    speechEnded = speechMs >= config.minSpeechMs
                    speechMs = 0
                    silenceMs = 0
                }
            }
            val speaking = runCatching { isAssistantSpeaking() }.getOrDefault(false)
            var bargeIn = false
            if (speaking && rms >= bargeThreshold) {
                aboveBargeFrames++
                if (aboveBargeFrames >= config.bargeInFrames) {
                    bargeIn = true
                    aboveBargeFrames = 0
                }
            } else {
                aboveBargeFrames = 0
            }
            val frame = VoiceFrame(
                samples = buffer.copyOf(read),
                rms = rms,
                isSpeech = isSpeech,
                speechStarted = speechStarted,
                speechEnded = speechEnded,
                bargeIn = bargeIn,
                timestampMs = SystemClock.elapsedRealtime() - startedAt,
                durationMs = read * 1000 / config.sampleRate,
            )
            if (active !== capture) break
            runCatching { onFrame(frame) }
        }
    }

    private fun runBargeInLoop(
        capture: Capture,
        isAssistantSpeaking: () -> Boolean,
        onBargeIn: () -> Unit,
        onRms: (Float) -> Unit,
    ) {
        val record = capture.record
        val buffer = ShortArray(frameSamples)
        var aboveFrames = 0
        var fired = false
        var zeroReads = 0
        while (active === capture && !fired) {
            val read = try {
                record.read(buffer, 0, buffer.size)
            } catch (_: Throwable) {
                break
            }
            if (read < 0) break
            if (read == 0) {
                if (++zeroReads > MAX_CONSECUTIVE_ZERO_READS || !backOffZeroRead(capture)) break
                continue
            }
            zeroReads = 0
            if (active !== capture) break
            val rms = computeRms(buffer, read)
            capture.rms = rms
            if (active !== capture) break
            runCatching { onRms(rms) }
            val speaking = runCatching { isAssistantSpeaking() }.getOrDefault(true)
            if (speaking && rms >= config.bargeInThresholdRms) {
                aboveFrames++
                if (aboveFrames >= config.bargeInFrames) {
                    fired = true
                    if (active === capture) runCatching { onBargeIn() }
                }
            } else {
                aboveFrames = 0
            }
        }
    }

    /**
     * A blocking AudioRecord read normally waits for data and returns > 0, but
     * can transiently return 0 when the record starves or loses its route.
     * Treat zero reads as a retryable stall: sleep instead of spinning the CPU,
     * bound the retries, and stop once another capture took ownership.
     */
    private fun backOffZeroRead(capture: Capture): Boolean {
        try {
            Thread.sleep(ZERO_READ_RETRY_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        }
        return active === capture
    }

    private fun computeRms(samples: ShortArray, count: Int): Float {
        var sum = 0.0
        for (i in 0 until count) {
            val v = samples[i] / 32768f
            sum += v * v
        }
        return sqrt(sum / count).toFloat().coerceIn(0f, 1f)
    }

    private companion object {
        private const val ZERO_READ_RETRY_MS = 5L
        private const val MAX_CONSECUTIVE_ZERO_READS = 100
        private const val SAMPLE_TIMEOUT_SLACK_MS = 1_000L
    }
}
