package com.bloodaura.bloodxr.render

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.util.Log
import com.bloodaura.bloodxr.R
import com.bloodaura.core.hardware.AudioRoutingState
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.sqrt

internal interface WorldSoundOutput {
    fun prepare()
    fun play(id: Int, left: Float, right: Float, rate: Float): Int
    fun volume(stream: Int, left: Float, right: Float)
    fun stop(stream: Int)
}

/** The SoundPool operations the shared bank needs, so its lifecycle can be exercised without Android. */
internal interface WorldSoundPool {
    fun setOnLoadCompleteListener(listener: ((sample: Int, result: Int) -> Unit)?)
    fun load(resource: Int): Int
    fun play(sample: Int, left: Float, right: Float, rate: Float): Int
    fun volume(stream: Int, left: Float, right: Float)
    fun stop(stream: Int)
    fun release()
}

private const val STREAMS = 16

/**
 * One bank per host, shared by its windows. The pool and its load listener live on their own
 * short-lived setup thread rather than a world's thread: SoundPool binds its listener to the
 * calling thread's Looper, and a world's HandlerThread quits when that window closes while other
 * worlds still share this bank. No-Looper setup falls back to the main Looper, and running loads
 * there also keeps one world's focus from blocking another world's prepare().
 */
internal class AndroidWorldSounds(
    private val createPool: () -> WorldSoundPool,
    private val launch: (() -> Unit) -> Unit,
) : WorldSoundOutput {
    constructor(context: Context) : this(
        { AndroidSoundPool(context) },
        { task -> Thread(task, "world-sounds").apply { isDaemon = true }.start() },
    )

    private val clips = intArrayOf(
        0, // The Blood XR sound ids start at 1.
        R.raw.world_sound_1, R.raw.world_sound_2, R.raw.world_sound_3, R.raw.world_sound_4,
        R.raw.world_sound_5, R.raw.world_sound_6, R.raw.world_sound_7, R.raw.world_sound_8,
        R.raw.world_sound_9, R.raw.world_sound_10, R.raw.world_sound_11, R.raw.world_sound_12,
    )
    private val samples = IntArray(clips.size)
    private val ready = BooleanArray(clips.size)
    private var pool: WorldSoundPool? = null
    private var preparing = false
    private var closed = false
    private var generation = 0

    @Synchronized
    override fun prepare() {
        if (pool != null || preparing || closed) return
        preparing = true
        try {
            launch { openPool() }
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Sound output unavailable", failure)
            release()
        }
    }

    private fun openPool() {
        synchronized(this) {
            if (closed) {
                preparing = false
                return
            }
        }
        try {
            val output = createPool()
            synchronized(this) {
                if (closed) {
                    preparing = false
                    output.release()
                    return
                }
                generation++
                val token = generation
                pool = output
                output.setOnLoadCompleteListener { sample, result ->
                    onLoaded(token, sample, result)
                }
            }
            for (id in 1 until clips.size) {
                synchronized(this) {
                    if (closed || pool !== output) {
                        preparing = false
                        return
                    }
                    samples[id] = output.load(clips[id])
                }
            }
            synchronized(this) { preparing = false }
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Sound output unavailable", failure)
            release()
        }
    }

    @Synchronized
    private fun onLoaded(token: Int, sample: Int, result: Int) {
        if (closed || token != generation) return
        val id = samples.indexOf(sample)
        if (id > 0) ready[id] = result == 0
        if (result != 0) Log.w(TAG, "Could not decode sound $id ($result)")
    }

    @Synchronized
    override fun play(id: Int, left: Float, right: Float, rate: Float): Int {
        if (id !in ready.indices || !ready[id]) return 0
        return pool?.play(samples[id], left, right, rate) ?: 0
    }

    @Synchronized
    override fun volume(stream: Int, left: Float, right: Float) {
        pool?.volume(stream, left, right)
    }

    @Synchronized
    override fun stop(stream: Int) {
        pool?.stop(stream)
    }

    @Synchronized
    fun release() {
        closed = true
        preparing = false
        generation++
        val output = pool
        pool = null
        if (output != null) {
            try {
                output.setOnLoadCompleteListener(null)
            } finally {
                output.release()
            }
        }
    }

    private companion object {
        const val TAG = "WorldSounds"
    }
}

private class AndroidSoundPool(private val context: Context) : WorldSoundPool {
    private val pool = SoundPool.Builder()
        .setMaxStreams(STREAMS)
        .setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build())
        .build()

    override fun setOnLoadCompleteListener(listener: ((sample: Int, result: Int) -> Unit)?) {
        if (listener == null) {
            pool.setOnLoadCompleteListener(null)
        } else {
            pool.setOnLoadCompleteListener { _, sample, result -> listener(sample, result) }
        }
    }

    override fun load(resource: Int): Int = pool.load(context, resource, 1)

    override fun play(sample: Int, left: Float, right: Float, rate: Float): Int =
        pool.play(sample, left, right, 1, 0, rate)

    override fun volume(stream: Int, left: Float, right: Float) = pool.setVolume(stream, left, right)

    override fun stop(stream: Int) = pool.stop(stream)

    override fun release() = pool.release()
}

/** One channel per running world. Stop only this world's streams when a window leaves focus. */
internal class WorldSounds(
    private val output: WorldSoundOutput?,
    private val routing: StateFlow<AudioRoutingState>,
) {
    private val streams = IntArray(STREAMS)
    private val ids = IntArray(STREAMS)
    private val left = FloatArray(STREAMS)
    private val right = FloatArray(STREAMS)
    private var next = 0
    private var volume = 0f

    // Kept in sync with WorldFeedback in world_feedback.hpp. Reused across every frame.
    val buffer = FloatArray(1 + 4 * 32)
    val spatial: Boolean get() = routing.value.spatialAnchorAudio

    fun prepare() = output?.prepare()

    fun play(words: Int) {
        if (output == null) return
        val state = routing.value
        val level = if (state.muted) 0f else state.volumePercent.coerceIn(0, 100) / 100f
        if (level != volume) {
            volume = level
            if (level == 0f) {
                silence()
            } else {
                for (i in streams.indices) {
                    if (streams[i] != 0) output.volume(streams[i], left[i] * level, right[i] * level)
                }
            }
        }
        val end = words.coerceAtMost(buffer.size)
        if (level == 0f || end <= 1) return
        var at = 1
        while (at + 3 < end) {
            val id = buffer[at].toInt()
            if (id <= 0) {
                silence(-id)
            } else {
                val gain = buffer[at + 1]
                val rate = buffer[at + 2]
                val rawPan = buffer[at + 3]
                if (gain.isFinite() && gain > 0f && rate.isFinite() && rate > 0f) {
                    // Keep channel volumes finite and inside SoundPool's range even if the frame is malformed.
                    val safeGain = gain.coerceAtMost(1f)
                    val safeRate = rate.coerceIn(0.5f, 2f)
                    val pan = if (rawPan.isNaN()) 0f else rawPan.coerceIn(-1f, 1f)
                    val l = safeGain * sqrt((1f - pan) * 0.5f)
                    val r = safeGain * sqrt((1f + pan) * 0.5f)
                    val stream = output.play(id, l * level, r * level, safeRate)
                    if (stream != 0) {
                        if (streams[next] != 0) output.stop(streams[next])
                        streams[next] = stream
                        ids[next] = id
                        left[next] = l
                        right[next] = r
                        next = (next + 1) % STREAMS
                    }
                }
            }
            at += 4
        }
    }

    fun silence(id: Int = 0) {
        for (i in streams.indices) {
            if (streams[i] != 0 && (id == 0 || ids[i] == id)) {
                output?.stop(streams[i])
                streams[i] = 0
            }
        }
    }
}
