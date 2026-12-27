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

    private enum class Mode { NONE, CONTINUOUS, BARGE_IN }

    private val lock = Any()
    private var audioRecord: AudioRecord? = null
    private var worker: Thread? = null
    private var echoCanceler: AcousticEchoCanceler? = null

    @Volatile
    private var running = false

    @Volatile
    private var mode = Mode.NONE

    @Volatile
    var lastRms: Float = 0f
        private set

    val sampleRate: Int get() = config.sampleRate

    val isCapturing: Boolean
        get() = running && mode != Mode.NONE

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
    ): Boolean {
        synchronized(lock) {
            if (running && mode == Mode.CONTINUOUS) return true
        }
        stopInternal()
        if (!hasPermission()) return false
        val record = buildRecord() ?: return false
        if (!startRecording(record)) {
            releaseRecord(record)
            return false
        }
        synchronized(lock) {
            audioRecord = record
            running = true
            mode = Mode.CONTINUOUS
            worker = Thread(
                { runContinuousLoop(record, isAssistantSpeaking, onFrame, onError) },
                "bloodaura-voice-vad",
            ).apply {
                isDaemon = true
                start()
            }
        }
        return true
    }

    fun stopContinuous() {
        if (mode == Mode.CONTINUOUS) stopInternal()
    }

    // --------------------------- barge-in monitor ---------------------------

    fun startBargeInMonitor(
        isAssistantSpeaking: () -> Boolean = { true },
        onBargeIn: () -> Unit,
        onRms: (Float) -> Unit = {},
    ): Boolean {
        synchronized(lock) {
            if (running && mode == Mode.BARGE_IN) return true
        }
        stopInternal()
        if (!hasPermission()) return false
        val record = buildRecord(config.bargeInAudioSource) ?: return false
        if (!startRecording(record)) {
            releaseRecord(record)
            return false
        }
        synchronized(lock) {
            audioRecord = record
            running = true
            mode = Mode.BARGE_IN
            worker = Thread(
                { runBargeInLoop(record, isAssistantSpeaking, onBargeIn, onRms) },
                "bloodaura-voice-bargein",
            ).apply {
                isDaemon = true
                start()
            }
        }
        return true
    }

    fun stopBargeInMonitor() {
        if (mode == Mode.BARGE_IN) stopInternal()
    }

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
        stopInternal()
        val record = buildRecord() ?: return@withContext null
        val totalSamples = (config.sampleRate.toLong() * durationMs / 1000L).toInt().coerceAtLeast(1)
        val output = FloatArray(totalSamples)
        try {
            if (!startRecording(record)) return@withContext null
            val buffer = ShortArray(frameSamples)
            var written = 0
            while (written < totalSamples) {
                currentCoroutineContext().ensureActive()
                val toRead = minOf(buffer.size, totalSamples - written)
                val read = record.read(buffer, 0, toRead)
                if (read < 0) break
                if (read == 0) continue
                var energy = 0.0
                for (i in 0 until read) {
                    val sample = buffer[i] / 32768f
                    output[written + i] = sample
                    energy += sample.toDouble() * sample.toDouble()
                }
                written += read
                val rms = sqrt(energy / read).toFloat()
                lastRms = rms
                runCatching { onRms(rms) }
                runCatching { onProgress((written.toFloat() / totalSamples.toFloat()).coerceIn(0f, 1f)) }
            }
            if (written == 0) null else output.copyOf(written)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        } finally {
            releaseRecord(record)
        }
    }

    override fun close() {
        stopInternal()
    }

    // ------------------------------ internals ------------------------------

    private fun buildRecord(audioSource: Int = config.audioSource): AudioRecord? {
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
            val record = AudioRecord.Builder()
                .setAudioSource(audioSource)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .build()
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                releaseRecord(record)
                return null
            }
            if (config.enableEchoCancellation && AcousticEchoCanceler.isAvailable()) {
                echoCanceler = runCatching {
                    AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
                }.getOrNull()
            }
            record
        } catch (_: Throwable) {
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

    private fun releaseRecord(record: AudioRecord) {
        runCatching { record.stop() }
        runCatching { record.release() }
        synchronized(lock) {
            if (echoCanceler != null) {
                runCatching { echoCanceler?.enabled = false }
                runCatching { echoCanceler?.release() }
                echoCanceler = null
            }
        }
    }

    private fun stopInternal() {
        var record: AudioRecord? = null
        var thread: Thread? = null
        synchronized(lock) {
            running = false
            mode = Mode.NONE
            record = audioRecord
            thread = worker
            audioRecord = null
            worker = null
        }
        val rec = record
        val thr = thread
        if (rec != null) runCatching { rec.stop() }
        if (thr != null && thr !== Thread.currentThread()) runCatching { thr.join(450) }
        if (rec != null) releaseRecord(rec)
    }

    private fun runContinuousLoop(
        record: AudioRecord,
        isAssistantSpeaking: () -> Boolean,
        onFrame: (VoiceFrame) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        val buffer = ShortArray(frameSamples)
        val startedAt = SystemClock.elapsedRealtime()
        var noiseFloor = 0.01f
        var inSpeech = false
        var speechMs = 0
        var silenceMs = 0
        var aboveBargeFrames = 0
        try {
            while (running && mode == Mode.CONTINUOUS) {
                val read = try {
                    record.read(buffer, 0, buffer.size)
                } catch (t: Throwable) {
                    runCatching { onError(t) }
                    break
                }
                if (read < 0) break
                if (read == 0) continue
                val samples = if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read)
                val rms = computeRms(samples)
                lastRms = rms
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
                    samples = samples,
                    rms = rms,
                    isSpeech = isSpeech,
                    speechStarted = speechStarted,
                    speechEnded = speechEnded,
                    bargeIn = bargeIn,
                    timestampMs = SystemClock.elapsedRealtime() - startedAt,
                    durationMs = read * 1000 / config.sampleRate,
                )
                runCatching { onFrame(frame) }
            }
        } finally {
            synchronized(lock) {
                if (mode == Mode.CONTINUOUS) {
                    running = false
                    mode = Mode.NONE
                    audioRecord = null
                    worker = null
                }
            }
            releaseRecord(record)
        }
    }

    private fun runBargeInLoop(
        record: AudioRecord,
        isAssistantSpeaking: () -> Boolean,
        onBargeIn: () -> Unit,
        onRms: (Float) -> Unit,
    ) {
        val buffer = ShortArray(frameSamples)
        var aboveFrames = 0
        var fired = false
        try {
            while (running && mode == Mode.BARGE_IN && !fired) {
                val read = try {
                    record.read(buffer, 0, buffer.size)
                } catch (_: Throwable) {
                    break
                }
                if (read < 0) break
                if (read == 0) continue
                val samples = if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read)
                val rms = computeRms(samples)
                lastRms = rms
                runCatching { onRms(rms) }
                val speaking = runCatching { isAssistantSpeaking() }.getOrDefault(true)
                if (speaking && rms >= config.bargeInThresholdRms) {
                    aboveFrames++
                    if (aboveFrames >= config.bargeInFrames) {
                        fired = true
                        runCatching { onBargeIn() }
                    }
                } else {
                    aboveFrames = 0
                }
            }
        } finally {
            synchronized(lock) {
                if (mode == Mode.BARGE_IN) {
                    running = false
                    mode = Mode.NONE
                    audioRecord = null
                    worker = null
                }
            }
            releaseRecord(record)
        }
    }

    private fun computeRms(samples: ShortArray): Float {
        if (samples.isEmpty()) return 0f
        var sum = 0.0
        for (s in samples) {
            val v = s / 32768f
            sum += v * v
        }
        return sqrt(sum / samples.size).toFloat().coerceIn(0f, 1f)
    }
}
