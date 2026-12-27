package com.bloodaura.neutts.cache

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Word-level timing stored alongside cached PCM so spatial captions can be
 * replayed without re-running NeuTTS.
 */
data class CachedWordTiming(
    val index: Int,
    val word: String,
    val startMs: Long,
    val endMs: Long,
)

/**
 * Immutable cached phrase rendered by NeuTTS Mini 1 at 24 kHz mono float PCM.
 *
 * @param pcm24kHz Samples in `[-1, 1]`. Callers must not mutate the array.
 * @param wordTimings Word timings aligned with [pcm24kHz].
 * @param byteSize Approximate retained heap footprint used for LRU accounting.
 * @param createdAtMs Epoch milliseconds when the audio was cached.
 */
data class CachedPhraseAudio(
    val pcm24kHz: FloatArray,
    val wordTimings: List<CachedWordTiming>,
    val byteSize: Int = CachedPhraseAudio.estimateByteSize(pcm24kHz, wordTimings),
    val createdAtMs: Long = System.currentTimeMillis(),
) {
    val sampleCount: Int get() = pcm24kHz.size

    val durationMs: Long
        get() = if (pcm24kHz.isEmpty()) 0L else pcm24kHz.size * 1000L / SAMPLE_RATE

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CachedPhraseAudio) return false
        return pcm24kHz.contentEquals(other.pcm24kHz) &&
            wordTimings == other.wordTimings &&
            byteSize == other.byteSize &&
            createdAtMs == other.createdAtMs
    }

    override fun hashCode(): Int {
        var result = pcm24kHz.contentHashCode()
        result = 31 * result + wordTimings.hashCode()
        result = 31 * result + byteSize
        result = 31 * result + createdAtMs.hashCode()
        return result
    }

    companion object {
        const val SAMPLE_RATE = 24_000

        /** Float PCM is 4 bytes/sample; each timing adds ~32 bytes plus its word. */
        fun estimateByteSize(pcm: FloatArray, timings: List<CachedWordTiming>): Int {
            var total = pcm.size * Float.SIZE_BYTES
            for (timing in timings) {
                total += 32 + timing.word.length * Char.SIZE_BYTES
            }
            return total
        }
    }
}

/**
 * Cache identity for a phrase. Prefer [of] so text/voice/language/rate are
 * canonicalised consistently; direct construction is still normalised by the
 * cache on every lookup.
 */
data class PhraseCacheKey(
    val voiceId: String,
    val language: String,
    val normalizedText: String,
    val speechRateBucket: Int,
) {
    companion object {
        /** One bucket per 1% speech-rate step across the player's 0.5x..2.0x range. */
        fun speechRateBucketFor(speechRate: Float): Int =
            (speechRate.coerceIn(0.5f, 2.0f) * 100f).roundToInt()

        fun normalizeVoiceId(voiceId: String): String =
            voiceId.trim().lowercase(Locale.ROOT)

        fun normalizeLanguage(language: String): String =
            language.trim().lowercase(Locale.ROOT).replace('_', '-')

        /** Trims, collapses all whitespace runs to a single space and lowercases. */
        fun normalizeText(text: String): String =
            text.trim { it.isWhitespace() || it == '\u00A0' || it == '\u2007' || it == '\u202F' }
                .replace(WHITESPACE, " ")
                .lowercase(Locale.ROOT)

        fun of(
            voiceId: String,
            language: String,
            text: String,
            speechRate: Float = 1f,
        ): PhraseCacheKey = PhraseCacheKey(
            voiceId = normalizeVoiceId(voiceId),
            language = normalizeLanguage(language),
            normalizedText = normalizeText(text),
            speechRateBucket = speechRateBucketFor(speechRate),
        )

        fun fromBucket(
            voiceId: String,
            language: String,
            text: String,
            speechRateBucket: Int,
        ): PhraseCacheKey = PhraseCacheKey(
            voiceId = normalizeVoiceId(voiceId),
            language = normalizeLanguage(language),
            normalizedText = normalizeText(text),
            speechRateBucket = speechRateBucket,
        )

        private val WHITESPACE = Regex("[\\s\\u00A0\\u2007\\u202F]+")
    }
}

/** Point-in-time telemetry snapshot for the phrase cache. */
data class PhraseCacheTelemetry(
    val hits: Long,
    val misses: Long,
    val entries: Int,
    val bytesUsed: Int,
    val maxBytes: Int,
    val evictions: Long,
    val hitRate: Float,
    val savedSynthesisMs: Long,
)

/**
 * Thread-safe, byte-bounded LRU cache of NeuTTS Mini 1 phrase PCM + word timings.
 *
 * Common spatial OS confirmations ("Cinema mode active", "Dimming level 5",
 * "Workspace recentered") can be replayed directly from memory in well under
 * 1 ms with zero synthesis CPU. Cache keys include voice, language, normalised
 * text and speech-rate bucket, so switching voice can selectively invalidate
 * only that voice's entries while keeping other voices warm.
 *
 * All public operations are synchronised on a single monitor; lookups are O(1)
 * LinkedHashMap access-order operations (~microseconds), suitable for the audio
 * hot path.
 */
class NeuTtsPhraseCache(
    val maxBytes: Int = DEFAULT_MAX_BYTES,
    val prewarmPhrases: List<String> = DEFAULT_PREWARM_PHRASES,
) {
    init {
        require(maxBytes > 0) { "maxBytes must be positive, was $maxBytes" }
    }

    private val lock = Any()
    private val entries = LinkedHashMap<PhraseCacheKey, CachedPhraseAudio>(32, 0.75f, true)
    private var bytesUsed: Int = 0
    private var hits: Long = 0L
    private var misses: Long = 0L
    private var evictions: Long = 0L
    private var savedSynthesisMs: Long = 0L

    val size: Int
        get() = synchronized(lock) { entries.size }

    val bytes: Int
        get() = synchronized(lock) { bytesUsed }

    /**
     * Returns the cached audio for [key], updating LRU recency and hit/miss
     * telemetry. Returns `null` on miss.
     */
    fun get(key: PhraseCacheKey): CachedPhraseAudio? = synchronized(lock) {
        val canonical = canonicalize(key)
        val cached = entries[canonical]
        if (cached == null) {
            misses++
            null
        } else {
            hits++
            savedSynthesisMs += cached.durationMs
            cached
        }
    }

    fun get(
        voiceId: String,
        language: String,
        text: String,
        speechRate: Float = 1f,
    ): CachedPhraseAudio? = get(PhraseCacheKey.of(voiceId, language, text, speechRate))

    /** Stores [audio] under [key]. Returns false when the entry cannot fit. */
    fun put(key: PhraseCacheKey, audio: CachedPhraseAudio): Boolean = synchronized(lock) {
        val canonical = canonicalize(key)
        val entryBytes = audio.byteSize.coerceAtLeast(0)
        if (entryBytes > maxBytes) return false

        entries.remove(canonical)?.let { previous ->
            bytesUsed -= previous.byteSize.coerceAtLeast(0)
        }
        while (entries.isNotEmpty() && bytesUsed + entryBytes > maxBytes) {
            val eldest = entries.entries.iterator()
            val victim = eldest.next()
            eldest.remove()
            bytesUsed -= victim.value.byteSize.coerceAtLeast(0)
            evictions++
        }
        entries[canonical] = audio
        bytesUsed += entryBytes
        true
    }

    fun put(
        voiceId: String,
        language: String,
        text: String,
        speechRate: Float = 1f,
        audio: CachedPhraseAudio,
    ): Boolean = put(PhraseCacheKey.of(voiceId, language, text, speechRate), audio)

    /** Non-mutating presence check that does not affect LRU order or telemetry. */
    fun contains(key: PhraseCacheKey): Boolean = synchronized(lock) {
        entries.containsKey(canonicalize(key))
    }

    fun contains(
        voiceId: String,
        language: String,
        text: String,
        speechRate: Float = 1f,
    ): Boolean = contains(PhraseCacheKey.of(voiceId, language, text, speechRate))

    /**
     * Selectively removes every cached phrase for [voiceId] (case-insensitive),
     * leaving other voices and hit/miss telemetry intact.
     *
     * @return number of removed entries.
     */
    fun invalidateVoice(voiceId: String): Int {
        val target = PhraseCacheKey.normalizeVoiceId(voiceId)
        synchronized(lock) {
            var removed = 0
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.voiceId == target) {
                    bytesUsed -= entry.value.byteSize.coerceAtLeast(0)
                    iterator.remove()
                    removed++
                }
            }
            return removed
        }
    }

    /**
     * Removes every cached phrase for every voice other than [activeVoiceId].
     * Useful after a voice switch to reclaim bytes from the previous voice.
     */
    fun invalidateOtherVoices(activeVoiceId: String): Int {
        val keep = PhraseCacheKey.normalizeVoiceId(activeVoiceId)
        synchronized(lock) {
            var removed = 0
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.voiceId != keep) {
                    bytesUsed -= entry.value.byteSize.coerceAtLeast(0)
                    iterator.remove()
                    removed++
                }
            }
            return removed
        }
    }

    /** Selectively removes cached phrases for [language] (case-insensitive). */
    fun invalidateLanguage(language: String): Int {
        val target = PhraseCacheKey.normalizeLanguage(language)
        synchronized(lock) {
            var removed = 0
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.language == target) {
                    bytesUsed -= entry.value.byteSize.coerceAtLeast(0)
                    iterator.remove()
                    removed++
                }
            }
            return removed
        }
    }

    /** Removes all cached entries. Telemetry counters are preserved. */
    fun clear() {
        synchronized(lock) {
            entries.clear()
            bytesUsed = 0
        }
    }

    /** Resets hit/miss/eviction/saved-synthesis telemetry counters only. */
    fun resetTelemetry() {
        synchronized(lock) {
            hits = 0L
            misses = 0L
            evictions = 0L
            savedSynthesisMs = 0L
        }
    }

    /** Keys for the built-in pre-warm confirmations in canonical form. */
    fun prewarmKeys(
        voiceId: String,
        language: String,
        speechRate: Float = 1f,
        phrases: List<String> = prewarmPhrases,
    ): List<PhraseCacheKey> = phrases
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { PhraseCacheKey.of(voiceId, language, it, speechRate) }
        .distinct()

    /**
     * Synthesises any missing phrases from the pre-warm list and stores them.
     * [synthesize] is only invoked for keys not already cached; exceptions or
     * `null` results simply skip that phrase.
     *
     * @return number of phrases newly stored.
     */
    fun prewarm(
        voiceId: String,
        language: String,
        speechRate: Float = 1f,
        phrases: List<String> = prewarmPhrases,
        synthesize: (PhraseCacheKey) -> CachedPhraseAudio?,
    ): Int {
        var stored = 0
        for (key in prewarmKeys(voiceId, language, speechRate, phrases)) {
            if (contains(key)) continue
            val audio = runCatching { synthesize(key) }.getOrNull() ?: continue
            if (put(key, audio)) stored++
        }
        return stored
    }

    fun telemetry(): PhraseCacheTelemetry = synchronized(lock) {
        val lookups = hits + misses
        val rate = if (lookups == 0L) 0f else hits.toFloat() / lookups.toFloat()
        PhraseCacheTelemetry(
            hits = hits,
            misses = misses,
            entries = entries.size,
            bytesUsed = bytesUsed,
            maxBytes = maxBytes,
            evictions = evictions,
            hitRate = rate,
            savedSynthesisMs = savedSynthesisMs,
        )
    }

    private fun canonicalize(key: PhraseCacheKey): PhraseCacheKey = PhraseCacheKey(
        voiceId = PhraseCacheKey.normalizeVoiceId(key.voiceId),
        language = PhraseCacheKey.normalizeLanguage(key.language),
        normalizedText = PhraseCacheKey.normalizeText(key.normalizedText),
        speechRateBucket = key.speechRateBucket,
    )

    companion object {
        const val DEFAULT_MAX_BYTES: Int = 8 * 1024 * 1024

        /** Common Blood Aura spatial OS confirmations spoken many times per session. */
        val DEFAULT_PREWARM_PHRASES: List<String> = listOf(
            "Cinema mode active",
            "Cinema mode off",
            "Dimming level 5",
            "Dimming level 10",
            "Workspace recentered",
            "Workspace reset",
            "Focus mode active",
            "Microphone muted",
            "Lighting mode active",
            "Assistant ready",
        )
    }
}
