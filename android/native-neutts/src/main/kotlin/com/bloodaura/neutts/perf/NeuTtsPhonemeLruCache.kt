package com.bloodaura.neutts.perf

import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Immutable cached output for a single utterance: the normalized phoneme token
 * sequence and the synthesized 24 kHz mono float PCM buffer.
 *
 * @param phonemes Normalized phoneme token sequence produced by the text front-end.
 * @param pcm24kHz Samples in `[-1, 1]`. Callers must not mutate the array.
 * @param byteSize Retained heap footprint used for byte-budgeted LRU accounting.
 */
data class CachedPhonemeEntry(
    val phonemes: List<String>,
    val pcm24kHz: FloatArray,
    val byteSize: Int = estimateByteSize(phonemes, pcm24kHz),
) {
    val sampleCount: Int get() = pcm24kHz.size

    val pcmByteSize: Int get() = pcm24kHz.size * Float.SIZE_BYTES

    val durationMs: Long
        get() = if (pcm24kHz.isEmpty()) 0L else pcm24kHz.size * 1000L / SAMPLE_RATE

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CachedPhonemeEntry) return false
        return phonemes == other.phonemes &&
            pcm24kHz.contentEquals(other.pcm24kHz) &&
            byteSize == other.byteSize
    }

    override fun hashCode(): Int {
        var result = phonemes.hashCode()
        result = 31 * result + pcm24kHz.contentHashCode()
        result = 31 * result + byteSize
        return result
    }

    companion object {
        const val SAMPLE_RATE = 24_000
        const val ENTRY_OVERHEAD_BYTES = 64
        const val PHONEME_TOKEN_OVERHEAD_BYTES = 16

        /** PCM (4 bytes/float) + phoneme token strings + fixed entry overhead. */
        fun estimateByteSize(phonemes: List<String>, pcm: FloatArray): Int {
            var total = ENTRY_OVERHEAD_BYTES + pcm.size * Float.SIZE_BYTES
            for (token in phonemes) {
                total += PHONEME_TOKEN_OVERHEAD_BYTES + token.length * Char.SIZE_BYTES
            }
            return total
        }
    }
}

/**
 * Cache identity for `(voiceId, languageTag, normalizedText, speedBucket)`.
 * Prefer [of] so all components are canonicalized consistently.
 */
data class PhonemeCacheKey(
    val voiceId: String,
    val languageTag: String,
    val normalizedText: String,
    val speedBucket: Int,
) {
    companion object {
        const val MIN_SPEED_BUCKET = 50
        const val MAX_SPEED_BUCKET = 200

        /** One bucket per 1% speed step across the player's 0.5x..2.0x range. */
        fun speedBucketFor(speed: Float): Int =
            (speed.coerceIn(0.5f, 2.0f) * 100f).roundToInt()

        fun normalizeVoiceId(voiceId: String): String =
            voiceId.trim().lowercase(Locale.ROOT)

        fun normalizeLanguageTag(languageTag: String): String =
            languageTag.trim().lowercase(Locale.ROOT).replace('_', '-')

        /** Trims, collapses whitespace runs to one space and lowercases. */
        fun normalizeText(text: String): String =
            text.trim { it.isWhitespace() || it == '\u00A0' || it == '\u2007' || it == '\u202F' }
                .replace(WHITESPACE, " ")
                .lowercase(Locale.ROOT)

        fun of(
            voiceId: String,
            languageTag: String,
            text: String,
            speed: Float = 1f,
        ): PhonemeCacheKey = PhonemeCacheKey(
            voiceId = normalizeVoiceId(voiceId),
            languageTag = normalizeLanguageTag(languageTag),
            normalizedText = normalizeText(text),
            speedBucket = speedBucketFor(speed),
        )

        fun fromBucket(
            voiceId: String,
            languageTag: String,
            text: String,
            speedBucket: Int,
        ): PhonemeCacheKey = PhonemeCacheKey(
            voiceId = normalizeVoiceId(voiceId),
            languageTag = normalizeLanguageTag(languageTag),
            normalizedText = normalizeText(text),
            speedBucket = speedBucket,
        )

        private val WHITESPACE = Regex("[\\s\\u00A0\\u2007\\u202F]+")
    }
}

/** Point-in-time, thread-safe telemetry snapshot for [NeuTtsPhonemeLruCache]. */
@Serializable
data class PhonemeCacheStats(
    val hits: Long = 0L,
    val misses: Long = 0L,
    val entries: Int = 0,
    val bytesUsed: Int = 0,
    val maxBytes: Int = 0,
    val pcmBytesUsed: Int = 0,
    val maxPcmBytes: Int = 0,
    val maxEntries: Int = 0,
    val evictions: Long = 0L,
    val expirations: Long = 0L,
    val sensitiveBypasses: Long = 0L,
    val prewarmed: Long = 0L,
    val hitRate: Float = 0f,
    val ttlMs: Long = 0L,
    val bypassCacheForSensitive: Boolean = true,
)

/**
 * Thread-safe, byte-budgeted LRU cache for NeuTTS phoneme sequences and their
 * synthesized PCM buffers.
 *
 * Keys include voice, language tag, normalized text and speed bucket, so the
 * same phrase at different playback speeds never aliases. The cache enforces
 * both a strict byte cap (default 8 MiB, accounting PCM + phoneme tokens +
 * overhead) and an entry cap (default 2,048 entries). Entries expire after
 * [ttlMs]. When [bypassCacheForSensitive] is enabled, text containing digits,
 * OTPs, passwords, PINs or similar secrets is never stored so private content
 * cannot be replayed from memory.
 */
class NeuTtsPhonemeLruCache(
    val maxBytes: Int = DEFAULT_MAX_BYTES,
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    val ttlMs: Long = DEFAULT_TTL_MS,
    val bypassCacheForSensitive: Boolean = true,
    val prewarmPhrases: List<String> = DEFAULT_PREWARM_PHRASES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    init {
        require(maxBytes > 0) { "maxBytes must be positive, was $maxBytes" }
        require(maxEntries > 0) { "maxEntries must be positive, was $maxEntries" }
        require(ttlMs > 0L) { "ttlMs must be positive, was $ttlMs" }
    }

    private data class StoredEntry(
        val entry: CachedPhonemeEntry,
        val insertedAtMs: Long,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<PhonemeCacheKey, StoredEntry>(32, 0.75f, true)
    private var bytesUsed: Int = 0
    private var pcmBytesUsed: Int = 0
    private var hits: Long = 0L
    private var misses: Long = 0L
    private var evictions: Long = 0L
    private var expirations: Long = 0L
    private var sensitiveBypasses: Long = 0L
    private var prewarmedCount: Long = 0L

    val size: Int
        get() = synchronized(lock) { entries.size }

    val bytes: Int
        get() = synchronized(lock) { bytesUsed }

    val pcmBytes: Int
        get() = synchronized(lock) { pcmBytesUsed }

    /**
     * Returns the cached entry for [key], updating LRU recency and hit/miss
     * telemetry. Expired entries are dropped and reported as a miss.
     */
    fun get(key: PhonemeCacheKey): CachedPhonemeEntry? = synchronized(lock) {
        val canonical = canonicalize(key)
        if (bypassCacheForSensitive && isSensitiveText(canonical.normalizedText)) {
            sensitiveBypasses++
            misses++
            return null
        }
        val stored = entries[canonical]
        if (stored == null) {
            misses++
            return null
        }
        if (isExpired(stored, clockMs())) {
            removeLocked(canonical, stored)
            expirations++
            misses++
            return null
        }
        hits++
        stored.entry
    }

    fun get(
        voiceId: String,
        languageTag: String,
        text: String,
        speed: Float = 1f,
    ): CachedPhonemeEntry? = get(PhonemeCacheKey.of(voiceId, languageTag, text, speed))

    /**
     * Stores [entry] under [key]. Returns false if the key is privacy-bypassed
     * or the entry cannot fit within the configured byte/entry budget.
     */
    fun put(key: PhonemeCacheKey, entry: CachedPhonemeEntry): Boolean = synchronized(lock) {
        val canonical = canonicalize(key)
        if (bypassCacheForSensitive && isSensitiveText(canonical.normalizedText)) {
            sensitiveBypasses++
            return false
        }

        val pcmBytes = entry.pcmByteSize
        val effectiveBytes = maxOf(entry.byteSize.coerceAtLeast(0), pcmBytes)
        if (effectiveBytes > maxBytes) return false

        val now = clockMs()
        purgeExpiredLocked(now)

        entries.remove(canonical)?.let { previous ->
            bytesUsed -= effectiveBytesOf(previous.entry)
            pcmBytesUsed -= previous.entry.pcmByteSize
        }

        while (
            entries.isNotEmpty() &&
            (bytesUsed + effectiveBytes > maxBytes || entries.size >= maxEntries)
        ) {
            val eldest = entries.entries.iterator()
            val victim = eldest.next()
            eldest.remove()
            bytesUsed -= effectiveBytesOf(victim.value.entry)
            pcmBytesUsed -= victim.value.entry.pcmByteSize
            evictions++
        }

        entries[canonical] = StoredEntry(entry, now)
        bytesUsed += effectiveBytes
        pcmBytesUsed += pcmBytes
        true
    }

    fun put(
        voiceId: String,
        languageTag: String,
        text: String,
        speed: Float = 1f,
        entry: CachedPhonemeEntry,
    ): Boolean = put(PhonemeCacheKey.of(voiceId, languageTag, text, speed), entry)

    /** Non-mutating presence check that does not affect LRU order or telemetry. */
    fun contains(key: PhonemeCacheKey): Boolean = synchronized(lock) {
        val canonical = canonicalize(key)
        if (bypassCacheForSensitive && isSensitiveText(canonical.normalizedText)) return false
        val stored = entries[canonical] ?: return false
        !isExpired(stored, clockMs())
    }

    fun contains(
        voiceId: String,
        languageTag: String,
        text: String,
        speed: Float = 1f,
    ): Boolean = contains(PhonemeCacheKey.of(voiceId, languageTag, text, speed))

    /** Removes every entry belonging to [voiceId] (case-insensitive). */
    fun invalidateVoice(voiceId: String): Int {
        val target = PhonemeCacheKey.normalizeVoiceId(voiceId)
        synchronized(lock) {
            var removed = 0
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                val current = iterator.next()
                if (current.key.voiceId == target) {
                    subtractLocked(current.value.entry)
                    iterator.remove()
                    removed++
                }
            }
            return removed
        }
    }

    /** Removes every entry belonging to [languageTag] (case-insensitive). */
    fun invalidateLanguage(languageTag: String): Int {
        val target = PhonemeCacheKey.normalizeLanguageTag(languageTag)
        synchronized(lock) {
            var removed = 0
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                val current = iterator.next()
                if (current.key.languageTag == target) {
                    subtractLocked(current.value.entry)
                    iterator.remove()
                    removed++
                }
            }
            return removed
        }
    }

    /** Removes all expired entries and returns how many were dropped. */
    fun purgeExpired(): Int = synchronized(lock) {
        purgeExpiredLocked(clockMs())
    }

    /** Removes all cached entries. Telemetry counters are preserved. */
    fun clear() {
        synchronized(lock) {
            entries.clear()
            bytesUsed = 0
            pcmBytesUsed = 0
        }
    }

    /** Resets hit/miss/eviction/expiry/privacy telemetry counters only. */
    fun resetTelemetry() {
        synchronized(lock) {
            hits = 0L
            misses = 0L
            evictions = 0L
            expirations = 0L
            sensitiveBypasses = 0L
            prewarmedCount = 0L
        }
    }

    /** Keys for the curated pre-warm phrase bank in canonical form. */
    fun prewarmKeys(
        voiceId: String,
        languageTag: String,
        speed: Float = 1f,
        phrases: List<String> = prewarmPhrases,
    ): List<PhonemeCacheKey> = phrases
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { PhonemeCacheKey.of(voiceId, languageTag, it, speed) }
        .distinct()

    /**
     * Synthesizes any missing pre-warm phrases and stores both phoneme tokens
     * and PCM. Sensitive phrases are skipped when privacy bypass is enabled.
     * Synthesizer exceptions or `null` results skip that phrase.
     *
     * @return number of phrases newly stored.
     */
    fun prewarm(
        voiceId: String,
        languageTag: String,
        speed: Float = 1f,
        phrases: List<String> = prewarmPhrases,
        synthesize: (PhonemeCacheKey) -> CachedPhonemeEntry?,
    ): Int {
        var stored = 0
        for (key in prewarmKeys(voiceId, languageTag, speed, phrases)) {
            if (contains(key)) continue
            if (bypassCacheForSensitive && isSensitiveText(key.normalizedText)) {
                synchronized(lock) { sensitiveBypasses++ }
                continue
            }
            val synthesized = runCatching { synthesize(key) }.getOrNull() ?: continue
            if (put(key, synthesized)) {
                stored++
                synchronized(lock) { prewarmedCount++ }
            }
        }
        return stored
    }

    /** Thread-safe point-in-time snapshot of cache state and telemetry. */
    fun stats(): PhonemeCacheStats = synchronized(lock) {
        purgeExpiredLocked(clockMs())
        val lookups = hits + misses
        val rate = if (lookups == 0L) 0f else hits.toFloat() / lookups.toFloat()
        PhonemeCacheStats(
            hits = hits,
            misses = misses,
            entries = entries.size,
            bytesUsed = bytesUsed,
            maxBytes = maxBytes,
            pcmBytesUsed = pcmBytesUsed,
            maxPcmBytes = maxBytes,
            maxEntries = maxEntries,
            evictions = evictions,
            expirations = expirations,
            sensitiveBypasses = sensitiveBypasses,
            prewarmed = prewarmedCount,
            hitRate = rate,
            ttlMs = ttlMs,
            bypassCacheForSensitive = bypassCacheForSensitive,
        )
    }

    private fun canonicalize(key: PhonemeCacheKey): PhonemeCacheKey = PhonemeCacheKey(
        voiceId = PhonemeCacheKey.normalizeVoiceId(key.voiceId),
        languageTag = PhonemeCacheKey.normalizeLanguageTag(key.languageTag),
        normalizedText = PhonemeCacheKey.normalizeText(key.normalizedText),
        speedBucket = key.speedBucket,
    )

    private fun effectiveBytesOf(entry: CachedPhonemeEntry): Int =
        maxOf(entry.byteSize.coerceAtLeast(0), entry.pcmByteSize)

    private fun subtractLocked(entry: CachedPhonemeEntry) {
        bytesUsed -= effectiveBytesOf(entry)
        pcmBytesUsed -= entry.pcmByteSize
    }

    private fun removeLocked(key: PhonemeCacheKey, stored: StoredEntry) {
        entries.remove(key)
        subtractLocked(stored.entry)
    }

    private fun isExpired(stored: StoredEntry, nowMs: Long): Boolean =
        nowMs - stored.insertedAtMs >= ttlMs

    private fun purgeExpiredLocked(nowMs: Long): Int {
        var removed = 0
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val current = iterator.next()
            if (isExpired(current.value, nowMs)) {
                subtractLocked(current.value.entry)
                iterator.remove()
                expirations++
                removed++
            }
        }
        return removed
    }

    companion object {
        /** Default total byte budget: 8 MiB. */
        const val DEFAULT_MAX_BYTES: Int = 8 * 1024 * 1024
        const val DEFAULT_MAX_PCM_BYTES: Int = DEFAULT_MAX_BYTES
        const val DEFAULT_MAX_ENTRIES: Int = 2_048
        const val DEFAULT_TTL_MS: Long = 30 * 60 * 1000L

        /** Curated spatial OS confirmations spoken repeatedly per session. */
        val DEFAULT_PREWARM_PHRASES: List<String> = listOf(
            "IMAX Cinema active",
            "IMAX Cinema off",
            "Dimming level five",
            "Dimming level ten",
            "Space recentered",
            "Space reset",
            "Focus mode active",
            "Microphone muted",
            "Lighting mode active",
            "Assistant ready",
        )

        private val SENSITIVE_PATTERN = Regex(
            "\\b(otp|one[- ]time(?: (?:password|code|pin))?|password|passcode|passwd|pin|" +
                "verification code|security code|secret|token|credit card|cvv|cvc)\\b",
        )

        /**
         * True when text contains any digit or a privacy-sensitive keyword
         * (OTP, password, passcode, PIN, verification code, secret, token...).
         */
        fun isSensitiveText(text: String): Boolean {
            val normalized = PhonemeCacheKey.normalizeText(text)
            if (normalized.isEmpty()) return false
            if (normalized.any { it.isDigit() }) return true
            return SENSITIVE_PATTERN.containsMatchIn(normalized)
        }
    }
}
