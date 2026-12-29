package com.bloodaura.neutts

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.Closeable
import java.util.concurrent.atomic.AtomicLong

/** Internal playback sink seam so the player's framing/cancellation logic can be tested deterministically. */
internal interface NeuTtsAudioOutput {
    val playState: Int
    fun play()
    fun pause()
    fun flush()
    fun writeFloat(samples: FloatArray, offset: Int, size: Int, blocking: Boolean): Int
    fun setSpeed(speed: Float)
    fun release()
}

/**
 * Ultra-low-latency 24 kHz mono float PCM player for NeuTTS Mini 1.
 *
 * Uses a streaming [AudioTrack] configured for `USAGE_ASSISTANT` +
 * `PERFORMANCE_MODE_LOW_LATENCY` routed to XREAL Aura's Bose open-ear spatial
 * speakers. Audio is written chunk-by-chunk with blocking backpressure so at
 * most a few tens of milliseconds are ever queued — which is what makes
 * [stopAndFlush] (voice barge-in) effectively instantaneous.
 */
class NeuTtsAudioPlayer internal constructor(
    val sampleRate: Int,
    private val outputFactory: () -> NeuTtsAudioOutput,
) : Closeable {

    constructor(sampleRate: Int = NeuTtsNativeBridge.SAMPLE_RATE) : this(
        sampleRate,
        { AudioTrackOutput(createTrack(sampleRate)) },
    )

    private val lock = Any()
    private val writeGate = Any()
    private var output: NeuTtsAudioOutput? = null
    @Volatile
    private var released = false
    private var appliedSpeed = 1f

    @Volatile
    private var playing = false

    @Volatile
    private var playbackSpeed = 1f

    @Volatile
    private var playbackEpoch = 0L

    private val flushCounter = AtomicLong(0L)

    /** Measured time of the most recent [stopAndFlush] call in microseconds. */
    @Volatile
    var lastFlushLatencyMicros: Long = 0L
        private set

    val lastFlushLatencyMs: Float
        get() = lastFlushLatencyMicros / 1000f

    val isPlaying: Boolean
        get() = playing

    val totalFlushCount: Long
        get() = flushCounter.get()

    fun setSpeed(speed: Float) {
        playbackSpeed = if (speed.isFinite()) speed.coerceIn(0.5f, 2.0f) else 1f
    }

    /**
     * Writes mono float samples `[-1, 1]` at 24 kHz. Blocks only when the small
     * hardware buffer is full. Returns frames written or a negative AudioTrack error.
     */
    fun write(samples: FloatArray, offset: Int = 0, size: Int = samples.size - offset): Int {
        if (offset < 0 || size < 0 || offset > samples.size - size) return AudioTrack.ERROR_BAD_VALUE
        if (size == 0) return 0
        // Snapshot before queuing behind another writer. Flush must cancel both
        // a write already inside AudioTrack and PCM waiting for the same output.
        val epoch = playbackEpoch
        synchronized(writeGate) {
            val out = synchronized(lock) {
                if (released) return -1
                if (epoch != playbackEpoch) return 0
                val current = output ?: createOutputLocked()
                applySpeedLocked(current)
                if (!playing) {
                    try {
                        if (current.playState != AudioTrack.PLAYSTATE_PLAYING) current.play()
                    } catch (_: IllegalStateException) {
                        output = null
                        runCatching { current.release() }
                        return AudioTrack.ERROR_INVALID_OPERATION
                    }
                    playing = true
                }
                current
            }
            var written = 0
            var errorCode: Int? = null
            var writeFailed = false
            try {
                while (written < size) {
                    if (released || !playing || playbackEpoch != epoch) break
                    val n = out.writeFloat(samples, offset + written, size - written, blocking = true)
                    if (n < 0) {
                        errorCode = n
                        break
                    }
                    if (n == 0) break
                    written += n
                }
            } catch (_: IllegalStateException) {
                // Barge-in paused/flushed/released the track mid-write.
                writeFailed = true
            }
            if (playbackEpoch != epoch) {
                // Cancelled while a blocking write was in flight. The track was paused and
                // flushed by stopAndFlush, but this write may have landed afterwards; discard
                // those late frames before releasing the gate for the next utterance.
                discardCancelledTail(out, epoch)
                return 0
            }
            if (released) return 0
            if (errorCode != null) return if (written > 0) written else errorCode
            if (writeFailed) return if (written > 0) written else -1
            return written
        }
    }

    /**
     * Barge-in: pauses and flushes all queued PCM immediately. Typical latency on
     * Android's fast audio path is well under 10 ms. Returns elapsed microseconds.
     */
    fun stopAndFlush(): Long {
        val started = System.nanoTime()
        synchronized(lock) {
            playing = false
            playbackEpoch++
            val t = output
            if (t != null && !released) {
                runCatching { if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.pause() }
                runCatching { t.flush() }
            }
        }
        val elapsedUs = ((System.nanoTime() - started) / 1000L).coerceAtLeast(0L)
        lastFlushLatencyMicros = elapsedUs
        flushCounter.incrementAndGet()
        return elapsedUs
    }

    /** Pauses output (queued samples remain for resume). */
    fun pause() {
        synchronized(lock) {
            playing = false
            output?.let { t -> runCatching { if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.pause() } }
        }
    }

    /** Resets speed to 1.0x after an utterance with custom speech rate. */
    fun resetSpeed() {
        playbackSpeed = 1f
    }

    override fun close() {
        synchronized(lock) {
            if (released) return
            released = true
            playing = false
            playbackEpoch++
            val t = output
            output = null
            t?.let { out ->
                runCatching { out.pause() }
                runCatching { out.flush() }
                runCatching { out.release() }
            }
        }
    }

    private fun createOutputLocked(): NeuTtsAudioOutput =
        outputFactory().also {
            output = it
            appliedSpeed = Float.NaN
        }

    private fun discardCancelledTail(out: NeuTtsAudioOutput, epoch: Long) {
        synchronized(lock) {
            if (released || playbackEpoch == epoch) return
            if (output === out) {
                runCatching { out.flush() }
            }
        }
    }

    private fun applySpeedLocked(t: NeuTtsAudioOutput) {
        val speed = playbackSpeed
        if (!appliedSpeed.isNaN() && kotlin.math.abs(appliedSpeed - speed) < 0.001f) return
        appliedSpeed = speed
        runCatching { t.setSpeed(speed) }
    }

    private companion object {
        fun createTrack(sampleRate: Int): AudioTrack {
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val minBufferBytes = AudioTrack.getMinBufferSize(
                sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT,
            ).let { if (it > 0) it else 4 * 1280 }
            // Keep the buffer around 40-50 ms so barge-in discards almost nothing.
            val bufferBytes = maxOf(minBufferBytes, 4 * 1200)
            val builder = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            return try {
                builder.build()
            } catch (_: Throwable) {
                // Some emulators/devices reject the low-latency flag; retry standard path.
                AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }
        }
    }
}

private class AudioTrackOutput(private val track: AudioTrack) : NeuTtsAudioOutput {
    override val playState: Int
        get() = track.playState

    override fun play() {
        track.play()
    }

    override fun pause() {
        track.pause()
    }

    override fun flush() {
        track.flush()
    }

    override fun writeFloat(samples: FloatArray, offset: Int, size: Int, blocking: Boolean): Int =
        track.write(
            samples,
            offset,
            size,
            if (blocking) AudioTrack.WRITE_BLOCKING else AudioTrack.WRITE_NON_BLOCKING,
        )

    override fun setSpeed(speed: Float) {
        val params = runCatching { track.playbackParams }.getOrNull() ?: android.media.PlaybackParams()
        params.setSpeed(speed)
        track.playbackParams = params
    }

    override fun release() {
        track.release()
    }
}
