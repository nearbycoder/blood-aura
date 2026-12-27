package com.bloodaura.neutts.cache

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class NeuTtsPhraseCacheTest {

    private fun audio(
        samples: Int = 2_400,
        byteSize: Int = 1_000,
        words: List<CachedWordTiming> = emptyList(),
        createdAtMs: Long = 1_000L,
    ) = CachedPhraseAudio(
        pcm24kHz = FloatArray(samples) { 0.25f },
        wordTimings = words,
        byteSize = byteSize,
        createdAtMs = createdAtMs,
    )

    private fun key(
        voice: String = "amelia",
        language: String = "en",
        text: String = "Cinema mode active",
        rate: Float = 1f,
    ) = PhraseCacheKey.of(voice, language, text, rate)

    // ------------------------------------------------------------ normalisation

    @Test
    fun `text normalizer trims collapses whitespace and lowercases`() {
        assertEquals(
            "cinema mode active",
            PhraseCacheKey.normalizeText("  Cinema \t\n Mode   ACTIVE  "),
        )
        assertEquals("dimming level 5", PhraseCacheKey.normalizeText("Dimming Level 5"))
        assertEquals("workspace recentered", PhraseCacheKey.normalizeText("workspace\u00A0recentered"))
        assertEquals("", PhraseCacheKey.normalizeText("   \t \n "))
    }

    @Test
    fun `key canonicalises voice language and rate bucket`() {
        val a = PhraseCacheKey.of("  AMELIA ", "EN", "  Cinema   Mode Active ", 1.0f)
        val b = PhraseCacheKey.of("amelia", "en", "cinema mode active", 1.004f)
        assertEquals(a, b)
        assertEquals("amelia", a.voiceId)
        assertEquals("en", a.language)
        assertEquals("cinema mode active", a.normalizedText)
        assertEquals(100, a.speechRateBucket)

        // 1% speech-rate buckets separate meaningful rate changes but clamp range.
        assertEquals(150, PhraseCacheKey.speechRateBucketFor(1.5f))
        assertEquals(50, PhraseCacheKey.speechRateBucketFor(0.25f))
        assertEquals(200, PhraseCacheKey.speechRateBucketFor(3.0f))
        assertTrue(
            PhraseCacheKey.speechRateBucketFor(1.0f) !=
                PhraseCacheKey.speechRateBucketFor(1.01f),
        )
    }

    @Test
    fun `lookup ignores raw text casing and whitespace`() {
        val cache = NeuTtsPhraseCache(maxBytes = 10_000)
        val cached = audio()
        assertTrue(cache.put("Amelia", "en", "  Cinema Mode ACTIVE  ", 1f, cached))

        assertSame(cached, cache.get("AMELIA", "EN", "cinema   mode\tactive", 1.002f))
        assertEquals(1, cache.telemetry().hits)
        assertEquals(0, cache.telemetry().misses)
    }

    @Test
    fun `directly constructed key is normalised by cache`() {
        val cache = NeuTtsPhraseCache(maxBytes = 10_000)
        val rawKey = PhraseCacheKey("  Amelia ", "EN", "  Cinema   Mode Active ", 100)
        val cached = audio()
        assertTrue(cache.put(rawKey, cached))
        assertSame(cached, cache.get(key()))
        assertTrue(cache.contains(rawKey))
    }

    // ------------------------------------------------------------ basic + LRU

    @Test
    fun `put get and contains behave as expected`() {
        val cache = NeuTtsPhraseCache(maxBytes = 10_000)
        assertNull(cache.get(key()))
        assertFalse(cache.contains(key()))

        val cached = audio()
        assertTrue(cache.put(key(), cached))
        assertTrue(cache.contains(key()))
        assertSame(cached, cache.get(key()))

        val t = cache.telemetry()
        assertEquals(1, t.entries)
        assertEquals(1_000, t.bytesUsed)
        assertEquals(1, t.hits)
        assertEquals(1, t.misses)
    }

    @Test
    fun `contains does not touch lru order or telemetry`() {
        val cache = NeuTtsPhraseCache(maxBytes = 250)
        val a = audio(byteSize = 100, createdAtMs = 1L)
        val b = audio(byteSize = 100, createdAtMs = 2L)
        val c = audio(byteSize = 100, createdAtMs = 3L)
        cache.put(key(text = "A"), a)
        cache.put(key(text = "B"), b)

        assertTrue(cache.contains(key(text = "A")))
        assertEquals(0, cache.telemetry().hits)
        assertEquals(0, cache.telemetry().misses)
        assertTrue(cache.put(key(text = "C"), c))

        // A was not touched by contains, so it is still the eldest and gets evicted.
        assertNull(cache.get(key(text = "A")))
        assertNotNull(cache.get(key(text = "B")))
        assertNotNull(cache.get(key(text = "C")))
        assertEquals(2, cache.telemetry().hits)
        assertEquals(1, cache.telemetry().misses)
    }

    @Test
    fun `lru evicts least recently used until bytes fit`() {
        val cache = NeuTtsPhraseCache(maxBytes = 250)
        val a = audio(byteSize = 100, createdAtMs = 1L)
        val b = audio(byteSize = 100, createdAtMs = 2L)
        val c = audio(byteSize = 100, createdAtMs = 3L)

        assertTrue(cache.put(key(text = "A"), a))
        assertTrue(cache.put(key(text = "B"), b))
        assertEquals(200, cache.bytes)
        assertEquals(2, cache.size)

        // Touch A so B becomes the least recently used.
        assertSame(a, cache.get(key(text = "A")))
        assertTrue(cache.put(key(text = "C"), c))

        assertEquals(2, cache.size)
        assertEquals(200, cache.bytes)
        assertNull(cache.get(key(text = "B")))
        assertSame(a, cache.get(key(text = "A")))
        assertSame(c, cache.get(key(text = "C")))

        val t = cache.telemetry()
        assertEquals(1, t.evictions)
        assertEquals(200, t.bytesUsed)
        assertEquals(250, t.maxBytes)
    }

    @Test
    fun `put can evict multiple entries to make room`() {
        val cache = NeuTtsPhraseCache(maxBytes = 300)
        cache.put(key(text = "A"), audio(byteSize = 100))
        cache.put(key(text = "B"), audio(byteSize = 100))
        cache.put(key(text = "C"), audio(byteSize = 100))
        assertEquals(3, cache.size)

        assertTrue(cache.put(key(text = "D"), audio(byteSize = 250)))
        assertEquals(1, cache.size)
        assertEquals(250, cache.bytes)
        assertNull(cache.get(key(text = "A")))
        assertNull(cache.get(key(text = "B")))
        assertNull(cache.get(key(text = "C")))
        assertNotNull(cache.get(key(text = "D")))
        assertEquals(3, cache.telemetry().evictions)
    }

    @Test
    fun `replacing an existing key adjusts bytes and moves it to most recent`() {
        val cache = NeuTtsPhraseCache(maxBytes = 300)
        cache.put(key(text = "A"), audio(byteSize = 100))
        cache.put(key(text = "B"), audio(byteSize = 100))
        assertEquals(200, cache.bytes)

        // Replace A with a larger payload; total becomes 250 and fits alongside B.
        val replacement = audio(byteSize = 150, createdAtMs = 9L)
        assertTrue(cache.put(key(text = "A"), replacement))
        assertEquals(2, cache.size)
        assertEquals(250, cache.bytes)
        assertSame(replacement, cache.get(key(text = "A")))

        // B is now eldest; adding C must evict B, not A.
        assertTrue(cache.put(key(text = "C"), audio(byteSize = 100)))
        assertNull(cache.get(key(text = "B")))
        assertSame(replacement, cache.get(key(text = "A")))
        assertEquals(250, cache.bytes)
    }

    @Test
    fun `oversized entry is rejected without evicting existing entries`() {
        val cache = NeuTtsPhraseCache(maxBytes = 200)
        val small = audio(byteSize = 150)
        assertTrue(cache.put(key(text = "small"), small))

        val oversized = audio(byteSize = 201)
        assertFalse(cache.put(key(text = "large"), oversized))
        assertEquals(1, cache.size)
        assertEquals(150, cache.bytes)
        assertSame(small, cache.get(key(text = "small")))
        assertFalse(cache.contains(key(text = "large")))

        // Exactly maxBytes is allowed.
        assertTrue(cache.put(key(text = "exact"), audio(byteSize = 200)))
        assertEquals(1, cache.size)
        assertEquals(200, cache.bytes)
        assertNull(cache.get(key(text = "small")))
    }

    // ------------------------------------------------------------ telemetry

    @Test
    fun `hit miss and saved synthesis telemetry are tracked accurately`() {
        val cache = NeuTtsPhraseCache(maxBytes = 10_000)
        // 2,400 samples @ 24 kHz = 100 ms playback = 100 ms synthesis saved per hit.
        val cached = audio(samples = 2_400, byteSize = 9_600)
        cache.put(key(text = "Dimming level 5"), cached)

        assertEquals(0f, cache.telemetry().hitRate, 0f)
        assertSame(cached, cache.get(key(text = "dimming level 5")))
        assertSame(cached, cache.get(key(text = "DIMMING LEVEL 5")))
        assertNull(cache.get(key(text = "Workspace recentered")))

        val t = cache.telemetry()
        assertEquals(2, t.hits)
        assertEquals(1, t.misses)
        assertEquals(2f / 3f, t.hitRate, 0.0001f)
        assertEquals(200, t.savedSynthesisMs)
        assertEquals(9_600, t.bytesUsed)
        assertEquals(1, t.entries)

        cache.resetTelemetry()
        val reset = cache.telemetry()
        assertEquals(0, reset.hits)
        assertEquals(0, reset.misses)
        assertEquals(0f, reset.hitRate, 0f)
        assertEquals(0, reset.savedSynthesisMs)
        assertEquals(0, reset.evictions)
        // Entries survive telemetry reset.
        assertEquals(1, reset.entries)
        assertEquals(9_600, reset.bytesUsed)
    }

    @Test
    fun `cached audio duration and estimated byte size are derived from pcm`() {
        val timings = listOf(
            CachedWordTiming(0, "Cinema", 0, 180),
            CachedWordTiming(1, "mode", 190, 300),
            CachedWordTiming(2, "active", 310, 520),
        )
        val cached = CachedPhraseAudio(
            pcm24kHz = FloatArray(24_000) { 0.1f },
            wordTimings = timings,
            createdAtMs = 42L,
        )
        assertEquals(24_000, cached.sampleCount)
        assertEquals(1_000L, cached.durationMs)
        assertEquals(24_000 * 4 + timings.sumOf { 32 + it.word.length * 2 }, cached.byteSize)
        assertEquals(timings, cached.wordTimings)
        assertEquals(42L, cached.createdAtMs)

        val empty = CachedPhraseAudio(FloatArray(0), emptyList(), byteSize = 0, createdAtMs = 0L)
        assertEquals(0L, empty.durationMs)
    }

    // ------------------------------------------------------------ voice invalidation

    @Test
    fun `invalidating a voice removes only that voice and preserves telemetry`() {
        val cache = NeuTtsPhraseCache(maxBytes = 10_000)
        val ameliaEn = audio(byteSize = 100, createdAtMs = 1L)
        val ameliaDe = audio(byteSize = 200, createdAtMs = 2L)
        val oscarEn = audio(byteSize = 300, createdAtMs = 3L)
        cache.put(key(voice = "amelia", language = "en"), ameliaEn)
        cache.put(key(voice = "amelia", language = "de"), ameliaDe)
        cache.put(key(voice = "oscar", language = "en"), oscarEn)
        assertEquals(600, cache.bytes)
        assertEquals(3, cache.size)

        val removed = cache.invalidateVoice("  AMELIA ")
        assertEquals(2, removed)
        assertEquals(1, cache.size)
        assertEquals(300, cache.bytes)
        assertFalse(cache.contains(key(voice = "amelia", language = "en")))
        assertFalse(cache.contains(key(voice = "amelia", language = "de")))
        assertSame(oscarEn, cache.get(key(voice = "oscar", language = "en")))
        // Telemetry counters are not reset by invalidation.
        assertEquals(1, cache.telemetry().hits)
        assertEquals(300, cache.telemetry().bytesUsed)

        // Re-warming amelia works after invalidation.
        assertTrue(cache.put(key(voice = "amelia", language = "en"), ameliaEn))
        assertEquals(400, cache.bytes)
    }

    @Test
    fun `invalidating unknown voice is a no-op`() {
        val cache = NeuTtsPhraseCache(maxBytes = 10_000)
        cache.put(key(voice = "amelia"), audio(byteSize = 100))
        assertEquals(0, cache.invalidateVoice("voice-that-does-not-exist"))
        assertEquals(1, cache.size)
        assertEquals(100, cache.bytes)
    }

    @Test
    fun `invalidateOtherVoices retains only the active voice`() {
        val cache = NeuTtsPhraseCache(maxBytes = 10_000)
        cache.put(key(voice = "amelia"), audio(byteSize = 100))
        cache.put(key(voice = "oscar"), audio(byteSize = 200))
        cache.put(key(voice = "jonas", language = "de"), audio(byteSize = 300))

        val removed = cache.invalidateOtherVoices("OSCAR")
        assertEquals(2, removed)
        assertEquals(1, cache.size)
        assertEquals(200, cache.bytes)
        assertTrue(cache.contains(key(voice = "oscar")))
        assertFalse(cache.contains(key(voice = "amelia")))
        assertFalse(cache.contains(key(voice = "jonas", language = "de")))
    }

    @Test
    fun `invalidateLanguage removes only matching language`() {
        val cache = NeuTtsPhraseCache(maxBytes = 10_000)
        cache.put(key(voice = "amelia", language = "en"), audio(byteSize = 100))
        cache.put(key(voice = "amelia", language = "en-GB"), audio(byteSize = 110))
        cache.put(key(voice = "jonas", language = "en_GB"), audio(byteSize = 120))
        cache.put(key(voice = "jonas", language = "de"), audio(byteSize = 130))

        assertEquals(2, cache.invalidateLanguage("EN-gb"))
        assertEquals(2, cache.size)
        assertEquals(230, cache.bytes)
        assertTrue(cache.contains(key(voice = "amelia", language = "en")))
        assertTrue(cache.contains(key(voice = "jonas", language = "de")))
    }

    @Test
    fun `speech rate buckets keep separate cache entries`() {
        val cache = NeuTtsPhraseCache(maxBytes = 10_000)
        val normal = audio(byteSize = 100)
        val fast = audio(byteSize = 80)
        cache.put(key(text = "Workspace recentered", rate = 1.0f), normal)
        cache.put(key(text = "Workspace recentered", rate = 1.5f), fast)

        assertSame(normal, cache.get("amelia", "en", "Workspace recentered", 1.0f))
        assertSame(fast, cache.get("amelia", "en", "Workspace recentered", 1.5f))
        assertNull(cache.get("amelia", "en", "Workspace recentered", 0.75f))
        assertEquals(2, cache.size)
        assertEquals(180, cache.bytes)
    }

    // ------------------------------------------------------------ pre-warm

    @Test
    fun `default prewarm includes common HUD confirmations`() {
        val phrases = NeuTtsPhraseCache.DEFAULT_PREWARM_PHRASES
        assertTrue(phrases.contains("Cinema mode active"))
        assertTrue(phrases.contains("Dimming level 5"))
        assertTrue(phrases.contains("Workspace recentered"))
        assertEquals(NeuTtsPhraseCache.DEFAULT_MAX_BYTES, 8 * 1024 * 1024)
    }

    @Test
    fun `prewarm synthesises only missing phrases and skips cached ones`() {
        val cache = NeuTtsPhraseCache(maxBytes = 100_000)
        val calls = AtomicInteger(0)
        val synthesizer: (PhraseCacheKey) -> CachedPhraseAudio? = { k ->
            calls.incrementAndGet()
            audio(byteSize = 100 + k.normalizedText.length)
        }

        val first = cache.prewarm("amelia", "en", 1f, synthesizer = synthesizer)
        assertEquals(NeuTtsPhraseCache.DEFAULT_PREWARM_PHRASES.size, first)
        assertEquals(first, calls.get())
        assertEquals(first, cache.size)
        assertNotNull(cache.get("amelia", "en", "  Cinema   Mode Active "))
        assertNotNull(cache.get("amelia", "en", "Dimming level 5"))
        assertNotNull(cache.get("amelia", "en", "Workspace recentered"))

        // Second pass must not invoke the synthesizer again.
        val second = cache.prewarm("amelia", "en", 1f, synthesizer = synthesizer)
        assertEquals(0, second)
        assertEquals(first, calls.get())
    }

    @Test
    fun `prewarm skips failures and null results`() {
        val cache = NeuTtsPhraseCache(maxBytes = 100_000)
        val phrases = listOf("A", "B", "C", "D")
        val stored = cache.prewarm("amelia", "en", 1f, phrases) { k ->
            when (k.normalizedText) {
                "a" -> audio(byteSize = 10)
                "b" -> null
                "c" -> throw IllegalStateException("boom")
                else -> audio(byteSize = 10)
            }
        }
        assertEquals(2, stored)
        assertEquals(2, cache.size)
        assertTrue(cache.contains("amelia", "en", "A"))
        assertTrue(cache.contains("amelia", "en", "D"))
        assertFalse(cache.contains("amelia", "en", "B"))
        assertFalse(cache.contains("amelia", "en", "C"))
    }

    @Test
    fun `prewarm respects byte budget`() {
        val cache = NeuTtsPhraseCache(maxBytes = 150)
        val stored = cache.prewarm(
            voiceId = "amelia",
            language = "en",
            phrases = listOf("One", "Two"),
        ) { audio(byteSize = 100) }
        assertEquals(2, stored)
        // First prewarmed phrase got evicted to make room for the second.
        assertEquals(1, cache.size)
        assertEquals(100, cache.bytes)
        assertEquals(1, cache.telemetry().evictions)
    }

    // ------------------------------------------------------------ thread safety

    @Test
    fun `concurrent reads on a hot phrase are consistent`() {
        val cache = NeuTtsPhraseCache(maxBytes = 10_000)
        val hot = audio(samples = 2_400, byteSize = 9_600)
        cache.put(key(text = "Cinema mode active"), hot)

        val threads = 8
        val iterations = 200
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val ready = CountDownLatch(threads)
        repeat(threads) {
            pool.execute {
                ready.countDown()
                try {
                    start.await(5, TimeUnit.SECONDS)
                    repeat(iterations) {
                        val result = cache.get("amelia", "en", " cinema MODE active ", 1f)
                        assertSame(hot, result)
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        assertNull(failure.get())

        val t = cache.telemetry()
        assertEquals((threads * iterations).toLong(), t.hits)
        assertEquals(0L, t.misses)
        assertEquals(9_600, t.bytesUsed)
        assertEquals(1, t.entries)
        assertEquals(threads * iterations * 100L, t.savedSynthesisMs)
    }

    @Test
    fun `concurrent mixed put get invalidate maintains byte bound and accounting`() {
        val maxBytes = 800
        val cache = NeuTtsPhraseCache(maxBytes = maxBytes)
        val threads = 8
        val iterations = 400
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val ready = CountDownLatch(threads)
        val failure = AtomicReference<Throwable?>(null)
        val voices = listOf("amelia", "oscar", "jonas")
        val texts = listOf(
            "Cinema mode active",
            "Dimming level 5",
            "Workspace recentered",
            "Focus mode active",
            "Assistant ready",
            "Microphone muted",
        )
        val owner = AtomicReference<String?>(null)

        repeat(threads) { worker ->
            pool.execute {
                owner.compareAndSet(null, "worker-$worker")
                ready.countDown()
                try {
                    start.await(5, TimeUnit.SECONDS)
                    val random = java.util.Random((worker + 1L) * 7919L)
                    repeat(iterations) { i ->
                        val voice = voices[random.nextInt(voices.size)]
                        val text = texts[random.nextInt(texts.size)]
                        val rate = if (random.nextBoolean()) 1.0f else 1.25f
                        val k = PhraseCacheKey.of(voice, "en", text, rate)
                        when (random.nextInt(10)) {
                            0, 1, 2, 3 -> {
                                val audio = audio(
                                    samples = 2_400,
                                    byteSize = 100 + random.nextInt(150),
                                    createdAtMs = i.toLong(),
                                )
                                cache.put(k, audio)
                            }
                            4, 5, 6, 7 -> {
                                cache.get(k)
                                assertTrue("bytes exceeded bound", cache.bytes <= maxBytes)
                            }
                            8 -> {
                                cache.contains(k)
                                cache.telemetry()
                            }
                            else -> {
                                if (random.nextInt(8) == 0) cache.invalidateVoice(voice)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS))
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(20, TimeUnit.SECONDS))
        assertNull(failure.get(), "worker '${owner.get()}' failed: ${failure.get()}")

        val t = cache.telemetry()
        assertTrue("bytesUsed must respect maxBytes", t.bytesUsed <= maxBytes)
        assertEquals(cache.bytes, t.bytesUsed)
        assertEquals(cache.size, t.entries)
        assertTrue(t.hits + t.misses > 0)
        assertTrue(t.hitRate in 0f..1f)

        // Accounting must reset cleanly after all concurrent operations finish.
        cache.clear()
        assertEquals(0, cache.size)
        assertEquals(0, cache.bytes)
        assertEquals(0, cache.telemetry().bytesUsed)

        // Still fully usable after the stress test.
        assertTrue(cache.put(key(), audio(byteSize = 200)))
        assertEquals(200, cache.bytes)
        assertNotNull(cache.get(key()))
    }
}
