package com.bloodaura.voice

import android.content.Context
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.bloodaura.neutts.NeuTtsEngineState
import com.bloodaura.neutts.NeuTtsEvent
import com.bloodaura.neutts.NeuTtsSynthesisRequest
import com.bloodaura.neutts.NeuTtsTelemetry
import com.bloodaura.neutts.NeuTtsVoice
import com.bloodaura.neutts.NeuTtsWordTiming
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** Only installed voices for the requested language. Selecting a missing voice can start a download. */
internal fun installedVoice(voices: Set<Voice>, locale: Locale): Voice? = voices.asSequence()
    .filter {
        it.locale.language == locale.language &&
            !it.isNetworkConnectionRequired &&
            TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
    }
    .sortedWith(
        compareByDescending<Voice> { it.locale == locale }
            .thenByDescending { it.locale == Locale.getDefault() }
            .thenByDescending { it.quality }
            .thenBy { it.latency }
            .thenBy { it.name },
    )
    .firstOrNull()

/**
 * Local speech for builds without the optional NeuTTS library. Bind on the first
 * spoken sentence, reuse the service across chunks, and release it on background.
 * No suitable voice or unavailable service leaves the text reply intact.
 */
internal class AndroidDeviceSpeech(context: Context) : VoiceTtsEngine {
    private val app = context.applicationContext ?: context
    private val gate = Mutex()
    private val generation = AtomicLong()
    private val utterance = AtomicLong()
    private val words = Regex("\\S+")
    private var service: Service? = null
    private var waiting: CompletableDeferred<Boolean>? = null
    private var active: CompletableDeferred<Boolean>? = null
    private var closed = false
    override val state = MutableStateFlow<NeuTtsEngineState>(NeuTtsEngineState.Unloaded)
    override val telemetry = MutableStateFlow<NeuTtsTelemetry?>(null)
    override val clonedVoices = MutableStateFlow(emptyList<NeuTtsVoice>())
    override val activeVoiceId = MutableStateFlow("android")

    private class Service(context: Context) {
        val ready = CompletableDeferred<Boolean>()
        @Volatile var initSucceeded = false
        val engine = TextToSpeech(context) {
            initSucceeded = it == TextToSpeech.SUCCESS
            ready.complete(initSucceeded)
        }
        private var language: Locale? = null
        private var selected: Voice? = null
        private var rate: Float? = null

        // getVoices() can copy hundreds of entries across a Binder call. Keep the
        // choice only for this service connection and never cache a missing voice.
        fun select(locale: Locale, speed: Float): Voice? {
            if (locale != language) {
                val voice = installedVoice(engine.voices.orEmpty(), locale) ?: return null
                language = null
                if (engine.setVoice(voice) != TextToSpeech.SUCCESS || engine.voice?.name != voice.name) return null
                language = locale
                selected = voice
            }
            if (rate != speed) {
                if (engine.setSpeechRate(speed) != TextToSpeech.SUCCESS) return null
                rate = speed
            }
            return selected
        }
    }

    override suspend fun setVoice(voiceId: String, language: String?): Result<Unit> {
        // The request carries the language and rate. NeuTTS personas aren't Android voice names.
        return Result.success(Unit)
    }

    override suspend fun cloneVoice(
        displayName: String,
        samples: FloatArray,
        sampleRate: Int,
        transcript: String,
        language: String,
    ): Result<NeuTtsVoice> = Result.failure(IllegalStateException("Voice cloning requires the native NeuTTS library."))

    override fun speak(request: NeuTtsSynthesisRequest): Flow<NeuTtsEvent> = channelFlow {
        if (!request.playAudio || request.text.isBlank()) return@channelFlow
        val ticket = generation.get()
        val language = request.language ?: "en"
        val startedAt = SystemClock.elapsedRealtime()
        gate.withLock {
            val current = synchronized(this@AndroidDeviceSpeech) {
                if (closed || ticket != generation.get()) return@withLock
                service ?: runCatching { Service(app) }.getOrNull()?.also { service = it }
            } ?: return@withLock
            val engine = current.engine
            val id = "aura-${utterance.incrementAndGet()}"
            val finished = CompletableDeferred<Boolean>()
            val firstAudio = AtomicLong()
            val tokens = words.findAll(request.text).toList()
            val locale = Locale.forLanguageTag(language.replace('_', '-'))
            var speaking = false
            var initialized = false
            try {
                val wake = CompletableDeferred<Boolean>()
                synchronized(this@AndroidDeviceSpeech) {
                    if (closed || generation.get() != ticket || current !== service) return@withLock
                    waiting = wake
                }
                val readyHandle = current.ready.invokeOnCompletion { wake.complete(current.initSucceeded) }
                val ready = try {
                    withTimeoutOrNull(5_000) { wake.await() }
                } finally {
                    readyHandle.dispose()
                    synchronized(this@AndroidDeviceSpeech) {
                        if (waiting === wake) waiting = null
                    }
                }
                if (generation.get() != ticket) return@withLock
                if (ready != true) {
                    releaseService()
                    return@withLock
                }
                initialized = true
                val voice = current.select(locale, request.speechRate.coerceIn(0.75f, 1.5f)) ?: return@withLock
                val listener = object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String) {
                        if (id == utteranceId) firstAudio.compareAndSet(0, SystemClock.elapsedRealtime())
                    }
                    override fun onRangeStart(utteranceId: String, start: Int, end: Int, frame: Int) {
                        if (id != utteranceId || generation.get() != ticket) return
                        val index = tokens.indexOfFirst { start in it.range }
                        if (index < 0) return
                        val now = SystemClock.elapsedRealtime()
                        firstAudio.compareAndSet(0, now)
                        val elapsed = (now - firstAudio.get()).coerceAtLeast(0)
                        trySend(NeuTtsEvent.Word(NeuTtsWordTiming(index, tokens[index].value, elapsed, elapsed)))
                    }
                    override fun onDone(utteranceId: String) {
                        if (id == utteranceId) finished.complete(true)
                    }
                    override fun onError(utteranceId: String, errorCode: Int) {
                        if (id == utteranceId) finished.complete(false)
                    }
                    @Deprecated("Also called by older engines")
                    override fun onError(utteranceId: String) {
                        if (id == utteranceId) finished.complete(false)
                    }
                    override fun onStop(utteranceId: String, interrupted: Boolean) {
                        if (id == utteranceId) finished.complete(false)
                    }
                }
                if (engine.setOnUtteranceProgressListener(listener) != TextToSpeech.SUCCESS) return@withLock
                synchronized(this@AndroidDeviceSpeech) {
                    if (generation.get() != ticket || current !== service) return@withLock
                    speaking = engine.speak(request.text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.SUCCESS
                    if (!speaking) return@withLock
                    active = finished
                    state.value = NeuTtsEngineState.Speaking(voice.name, language, request.text)
                }
                val completed = withTimeoutOrNull(60_000) { finished.await() }
                if (generation.get() != ticket) return@withLock
                if (completed != true) {
                    releaseService()
                    return@withLock
                }
                speaking = false
                val now = SystemClock.elapsedRealtime()
                val first = firstAudio.get().takeIf { it > 0 } ?: now
                val duration = (now - first).coerceAtLeast(0)
                val stats = NeuTtsTelemetry(
                    voiceId = voice.name, language = language, ttfaMs = first - startedAt,
                    generationMs = now - startedAt, audioDurationMs = duration,
                    realTimeFactor = (now - startedAt).toFloat() / duration.coerceAtLeast(1),
                    chunkCount = 1, wordCount = tokens.size, cancelled = false,
                    engine = "Android offline", usingFallback = true, statusCode = TextToSpeech.SUCCESS,
                )
                telemetry.value = stats
                send(NeuTtsEvent.Completed(stats))
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                // The installed speech service can disappear mid-request. Retry on the next reply.
                releaseService()
            } finally {
                synchronized(this@AndroidDeviceSpeech) {
                    active = null
                    if (service === current) {
                        if (speaking && generation.get() == ticket) runCatching { engine.stop() }
                        runCatching { engine.setOnUtteranceProgressListener(null) }
                        if (initialized) {
                            state.value = NeuTtsEngineState.Ready("android", language, true, "Android offline")
                        }
                    }
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    @Synchronized
    override fun stopAndFlush(): Long {
        val start = SystemClock.elapsedRealtimeNanos()
        generation.incrementAndGet()
        waiting?.let {
            waiting = null
            it.complete(false)
        }
        active?.let {
            active = null
            it.complete(false)
            runCatching { service?.engine?.stop() }
        }
        return (SystemClock.elapsedRealtimeNanos() - start) / 1_000
    }

    @Synchronized
    fun releaseService() {
        stopAndFlush()
        val old = service
        service = null
        old?.ready?.complete(false)
        runCatching { old?.engine?.shutdown() }
        state.value = NeuTtsEngineState.Unloaded
    }

    @Synchronized
    override fun close() {
        closed = true
        releaseService()
    }
}
