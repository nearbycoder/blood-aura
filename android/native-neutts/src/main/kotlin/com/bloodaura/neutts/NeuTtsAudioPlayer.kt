package com.bloodaura.neutts

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.Closeable
import java.util.concurrent.atomic.AtomicLong

/**
 * Ultra-low-latency 24 kHz mono float PCM player for NeuTTS Mini 1.
 *
 * Uses a streaming [AudioTrack] configured for `USAGE_ASSISTANT` +
 * `PERFORMANCE_MODE_LOW_LATENCY` routed to XREAL Aura's Bose open-ear spatial
 * speakers. Audio is written chunk-by-chunk with blocking backpressure so at
 * most a few tens of milliseconds are ever queued — which is what makes
 * [stopAndFlush] (voice barge-in) effectively instantaneous.
 */
class NeuTtsAudioPlayer(
    val sampleRate: Int = NeuTtsNativeBridge.SAMPLE_RATE,
) : Closeable {

    private val lock = Any()
    private var track: AudioTrack? = null
    private var released = false
    private var appliedSpeed = 1f

    @Volatile
    private var playing = false

    @Volatile
    private var playbackSpeed = 1f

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
        playbackSpeed = speed.coerceIn(0.5f, 2.0f)
    }

    /**
     * Writes mono float samples `[-1, 1]` at 24 kHz. Blocks only when the small
     * hardware buffer is full. Returns frames written or a negative AudioTrack error.
     */
    fun write(samples: FloatArray, offset: Int = 0, size: Int = samples.size - offset): Int {
        if (size <= 0) return 0
        var trackRef: AudioTrack? = null
        synchronized(lock) {
            if (released) return -1
            val existing = track
            val current = if (existing == null) {
                val created = createTrack()
                track = created
                appliedSpeed = Float.NaN
                created
            } else {
                existing
            }
            trackRef = current
            if (!playing) {
                applySpeedLocked(current)
                runCatching {
                    if (current.playState != AudioTrack.PLAYSTATE_PLAYING) current.play()
                }
                playing = true
            }
        }
        val t = trackRef ?: return -1

        var written = 0
        try {
            while (written < size) {
                if (!playing || released) break
                val n = t.write(samples, offset + written, size - written, AudioTrack.WRITE_BLOCKING)
                if (n < 0) {
                    return if (written > 0) written else n
                }
                if (n == 0) break
                written += n
            }
        } catch (_: IllegalStateException) {
            // Barge-in paused/flushed/released the track mid-write.
            return if (written > 0) written else -1
        }
        return written
    }

    /**
     * Barge-in: pauses and flushes all queued PCM immediately. Typical latency on
     * Android's fast audio path is well under 10 ms. Returns elapsed microseconds.
     */
    fun stopAndFlush(): Long {
        val started = System.nanoTime()
        synchronized(lock) {
            playing = false
            val t = track
            if (t != null && !released) {
                runCatching {
                    if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.pause()
                    t.flush()
                }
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
            track?.let { t -> runCatching { if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.pause() } }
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
            val t = track
            track = null
            t?.let { tr ->
                runCatching { tr.pause() }
                runCatching { tr.flush() }
                runCatching { tr.release() }
            }
        }
    }

    private fun applySpeedLocked(t: AudioTrack) {
        val speed = playbackSpeed
        if (!appliedSpeed.isNaN() && kotlin.math.abs(appliedSpeed - speed) < 0.001f) return
        appliedSpeed = speed
        if (kotlin.math.abs(speed - 1f) < 0.001f) {
            runCatching { t.playbackParams = AudioTrackPlaybackParams.speed(t, 1f) }
            return
        }
        runCatching { t.playbackParams = AudioTrackPlaybackParams.speed(t, speed) }
    }

    private fun createTrack(): AudioTrack {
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

    private object AudioTrackPlaybackParams {
        fun speed(track: AudioTrack, speed: Float): android.media.PlaybackParams {
            val params = runCatching { track.playbackParams }.getOrNull() ?: android.media.PlaybackParams()
            params.setSpeed(speed)
            return params
        }
    }
}
