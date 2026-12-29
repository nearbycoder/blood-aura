package com.bloodaura.neutts.perf

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class NeuTtsPhonemeLruCacheTest {
    private companion object {
        val statsJson = Json { encodeDefaults = true }
    }

    private fun entry(
        phones: List<String> = listOf("k", "ae", "t"),
        samples: Int = 4,
        byteSize: Int? = null,
    ): CachedPhonemeEntry {
        val pcm = FloatArray(samples) { 0.125f }
        return if (byteSize == null) {
            CachedPhonemeEntry(phonemes = phones, pcm24kHz = pcm)
        } else {
            CachedPhonemeEntry(phonemes = phones, pcm24kHz = pcm, byteSize = byteSize)
        }
    }

    private fun key(
        voice: String = "amelia",
        language: String = "en-US",
        text: String = "IMAX Cinema active",
        speed: Float = 1f,
    ) = PhonemeCacheKey.of(voice, language, text, speed)

    // ------------------------------------------------------------ defaults + keys

    @Test
    fun `defaults are 8 MiB 2048 entries and curated spatial confirmations`() {
        assertEquals(8 * 1024 * 1024, NeuTtsPhonemeLruCache.DEFAULT_MAX_BYTES)
        assertEquals(2_048, NeuTtsPhonemeLruCache.DEFAULT_MAX_ENTRIES)
        val cache = NeuTtsPhonemeLruCache()
        assertEquals(NeuTtsPhonemeLruCache.DEFAULT_MAX_BYTES, cache.maxBytes)
        assertEquals(NeuTtsPhonemeLruCache.DEFAULT_MAX_ENTRIES, cache.maxEntries)
        assertTrue(cache.prewarmPhrases.contains("IMAX Cinema active"))
        assertTrue(cache.prewarmPhrases.contains("Dimming level five"))
        assertTrue(cache.prewarmPhrases.contains("Space recentered"))
    }

    @Test
    fun `key normalizes components and caches phonemes plus pcm`() {
        val cache = NeuTtsPhonemeLruCache(maxBytes = 10_000)
        val cached = entry(phones = listOf("aɪ", "m", "æ", "k"), samples = 240)
        assertTrue(cache.put("  AMELIA ", "en_US", "  IMAX   Cinema\tACTIVE ", 1.0f, cached))

        val hit = cache.get(
            "amelia",
            "EN-us",
            "imax cinema active",
            1.004f,
        )
        assertSame(cached, hit)
        assertEquals(listOf("aɪ", "m", "æ", "k"), hit!!.phonemes)
        assertEquals(240, hit.pcm24kHz.size)
        assertEquals(cached.byteSize, hit.byteSize)
        assertEquals(240 * Float.SIZE_BYTES, hit.pcmByteSize)
        assertEquals(1, cache.stats().hits)
        assertEquals(0, cache.stats().misses)
    }

    // ------------------------------------------------------------ speed bucket isolation

    @Test
    fun `speed buckets isolate same phrase at different playback speeds`() {
        val cache = NeuTtsPhonemeLruCache(maxBytes = 10_000)
        val normal = entry(phones = listOf("n"), samples = 10)
        val fast = entry(phones = listOf("f"), samples = 5)
        val slow = entry(phones = listOf("s"), samples = 20)

        assertTrue(cache.put(key(text = "Space recentered", speed = 1.0f), normal))
        assertTrue(cache.put(key(text = "Space recentered", speed = 1.5f), fast))
        assertTrue(cache.put(key(text = "Space recentered", speed = 0.75f), slow))

        assertSame(normal, cache.get("amelia", "en-US", "Space recentered", 1.0f))
        assertSame(fast, cache.get("amelia", "en-US", "Space recentered", 1.5f))
        assertSame(slow, cache.get("amelia", "en-US", "Space recentered", 0.75f))
        assertNull(cache.get("amelia", "en-US", "Space recentered", 1.25f))
        assertEquals(3, cache.size)
        assertEquals(3, cache.stats().entries)
        assertEquals(50, PhonemeCacheKey.speedBucketFor(0.25f))
        assertEquals(200, PhonemeCacheKey.speedBucketFor(3.0f))
    }

    // ------------------------------------------------------------ LRU + budget

    @Test
    fun `lru evicts least recently used entry first`() {
        val cache = NeuTtsPhonemeLruCache(maxBytes = 250)
        val a = entry(samples = 0, byteSize = 100)
        val b = entry(samples = 0, byteSize = 100)
        val c = entry(samples = 0, byteSize = 100)

        assertTrue(cache.put(key(text = "A"), a))
        assertTrue(cache.put(key(text = "B"), b))
        // Touch A so B becomes the least recently used.
        assertSame(a, cache.get(key(text = "A")))

        assertTrue(cache.put(key(text = "C"), c))
        assertEquals(2, cache.size)
        assertEquals(200, cache.bytes)

        assertNull(cache.get(key(text = "B")))
        assertSame(a, cache.get(key(text = "A")))
        assertSame(c, cache.get(key(text = "C")))
        assertEquals(1, cache.stats().evictions)
        assertEquals(200, cache.stats().bytesUsed)
        assertEquals(250, cache.stats().maxBytes)
    }

    @Test
    fun `exact byte budget is strictly enforced on every put`() {
        val cache = NeuTtsPhonemeLruCache(maxBytes = 250)
        val a = entry(samples = 0, byteSize = 100)
        val b = entry(samples = 0, byteSize = 150)
        assertTrue(cache.put(key(text = "A"), a))
        assertTrue(cache.put(key(text = "B"), b))
        assertEquals(250, cache.bytes)
        assertEquals(2, cache.size)

        // One more byte requires evicting the least recently used (A).
        val tiny = entry(samples = 0, byteSize = 1)
        assertTrue(cache.put(key(text = "tiny"), tiny))
        assertEquals(151, cache.bytes)
        assertEquals(2, cache.size)
        assertFalse(cache.contains(key(text = "A")))
        assertTrue(cache.contains(key(text = "B")))
        assertTrue(cache.contains(key(text = "tiny")))
        assertTrue(cache.bytes <= cache.maxBytes)

        // Oversized entry is rejected without disturbing existing entries.
        val oversized = entry(samples = 0, byteSize = 251)
        assertFalse(cache.put(key(text = "oversized"), oversized))
        assertEquals(151, cache.bytes)
        assertEquals(2, cache.size)
        assertTrue(cache.contains(key(text = "B")))
        assertTrue(cache.contains(key(text = "tiny")))

        // Exactly maxBytes is allowed and evicts everything else.
        val exact = entry(samples = 0, byteSize = 250)
        assertTrue(cache.put(key(text = "exact"), exact))
        assertEquals(250, cache.bytes)
        assertEquals(1, cache.size)
        assertTrue(cache.contains(key(text = "exact")))
        assertNull(cache.get(key(text = "B")))
    }

    @Test
    fun `entry count cap evicts oldest entry when maxEntries reached`() {
        val cache = NeuTtsPhonemeLruCache(maxBytes = 10_000, maxEntries = 3)
        val entries = listOf("A", "B", "C", "D").map { entry(samples = 0, byteSize = 10) }
        entries.forEachIndexed { index, e ->
            assertTrue(cache.put(key(text = ('A' + index).toString()), e))
        }
        assertEquals(3, cache.size)
        assertFalse(cache.contains(key(text = "A")))
        assertTrue(cache.contains(key(text = "B")))
        assertTrue(cache.contains(key(text = "C")))
        assertTrue(cache.contains(key(text = "D")))
        assertEquals(1, cache.stats().evictions)
        assertEquals(30, cache.bytes)
    }

    // ------------------------------------------------------------ privacy bypass

    @Test
    fun `sensitive text with otps passwords and digits is never cached`() {
        val cache = NeuTtsPhonemeLruCache(maxBytes = 10_000)
        val sensitiveTexts = listOf(
            "Your OTP is 482913",
            "482913",
            "Password: hunter2",
            "Enter password",
            "One-time passcode 9931",
            "Verification code sent",
            "PIN 4417",
            "Your token is ready",
            "Dimming level 5",
        )
        sensitiveTexts.forEach { text ->
            assertTrue("expected sensitive: $text", NeuTtsPhonemeLruCache.isSensitiveText(text))
            assertFalse(
                "must not cache sensitive: $text",
                cache.put("amelia", "en-US", text, 1f, entry()),
            )
            assertFalse(cache.contains("amelia", "en-US", text, 1f))
            assertNull(cache.get("amelia", "en-US", text, 1f))
        }
        assertEquals(0, cache.size)
        assertEquals(0, cache.bytes)

        // Safe confirmation still caches normally.
        val safe = entry()
        assertFalse(NeuTtsPhonemeLruCache.isSensitiveText("IMAX Cinema active"))
        assertTrue(cache.put("amelia", "en-US", "IMAX Cinema active", 1f, safe))
        assertSame(safe, cache.get("amelia", "en-US", "IMAX Cinema active", 1f))
        assertEquals(1, cache.size)
        val stats = cache.stats()
        assertEquals(sensitiveTexts.size * 2L, stats.sensitiveBypasses)
        assertEquals(0L, stats.evictions)
    }

    @Test
    fun `sensitive phrases are skipped during prewarm`() {
        val cache = NeuTtsPhonemeLruCache(maxBytes = 10_000)
        val calls = AtomicInteger(0)
        val stored = cache.prewarm(
            voiceId = "amelia",
            languageTag = "en-US",
            phrases = listOf("Space recentered", "OTP 123456", "Enter password"),
        ) {
            calls.incrementAndGet()
            entry(byteSize = 100)
        }
        assertEquals(1, stored)
        assertEquals(1, calls.get())
        assertTrue(cache.contains("amelia", "en-US", "Space recentered"))
        assertFalse(cache.contains("amelia", "en-US", "OTP 123456"))
        assertFalse(cache.contains("amelia", "en-US", "Enter password"))
        assertEquals(2, cache.stats().sensitiveBypasses)
    }

    @Test
    fun `disabling bypass allows sensitive phrases to cache when explicitly configured`() {
        val cache = NeuTtsPhonemeLruCache(
            maxBytes = 10_000,
            bypassCacheForSensitive = false,
        )
        val cached = entry()
        assertTrue(cache.put("amelia", "en-US", "OTP 482913", 1f, cached))
        assertSame(cached, cache.get("amelia", "en-US", "OTP 482913", 1f))
    }

    // ------------------------------------------------------------ TTL expiry

    @Test
    fun `ttl expiry drops stale entries and counts expirations`() {
        val clock = AtomicLong(1_000L)
        val cache = NeuTtsPhonemeLruCache(
            maxBytes = 10_000,
            ttlMs = 500L,
            clockMs = { clock.get() },
        )
        val cached = entry(samples = 0, byteSize = 100)
        assertTrue(cache.put(key(text = "IMAX Cinema active"), cached))

        clock.set(1_499L)
        assertSame(cached, cache.get(key(text = "IMAX Cinema active")))
        assertTrue(cache.contains(key(text = "IMAX Cinema active")))

        clock.set(1_500L)
        assertFalse(cache.contains(key(text = "IMAX Cinema active")))
        assertNull(cache.get(key(text = "IMAX Cinema active")))
        assertEquals(0, cache.size)
        assertEquals(0, cache.bytes)
        assertEquals(1L, cache.stats().expirations)

        // New entries use the current clock and are fresh again.
        assertTrue(cache.put(key(text = "Space recentered"), cached))
        assertSame(cached, cache.get(key(text = "Space recentered")))
        clock.set(2_000L)
        assertEquals(1, cache.purgeExpired())
        assertEquals(0, cache.size)
        assertEquals(2L, cache.stats().expirations)
    }

    // ------------------------------------------------------------ prewarm

    @Test
    fun `prewarm curated bank reaches over 95 percent hit rate`() {
        val cache = NeuTtsPhonemeLruCache(maxBytes = 100_000)
        val synthCalls = AtomicInteger(0)
        val stored = cache.prewarm("amelia", "en-US", 1f) {
            synthCalls.incrementAndGet()
            entry(
                phones = it.normalizedText.split(" ").map { token -> token.take(3) },
                samples = 100,
                byteSize = 600,
            )
        }
        assertEquals(NeuTtsPhonemeLruCache.DEFAULT_PREWARM_PHRASES.size, stored)
        assertEquals(stored, synthCalls.get())
        assertEquals(stored, cache.size)

        // Second prewarm is a no-op and does not invoke the synthesizer.
        assertEquals(0, cache.prewarm("amelia", "en-US", 1f) {
            synthCalls.incrementAndGet()
            entry()
        })
        assertEquals(stored, synthCalls.get())

        var expectedHits = 0
        repeat(100) { i ->
            val phrase = NeuTtsPhonemeLruCache.DEFAULT_PREWARM_PHRASES[i % stored]
            val text = when (i % 4) {
                0 -> phrase
                1 -> "  ${phrase.uppercase()}  "
                2 -> phrase.replace(" ", "   ")
                else -> phrase.lowercase()
            }
            // One deliberate miss keeps the hit rate at 99% (still > 95%).
            if (i == 99) {
                assertNull(cache.get("amelia", "en-US", "Unknown spatial command", 1f))
            } else {
                assertNotNull(cache.get("amelia", "en-US", text, 1f))
                expectedHits++
            }
        }

        val stats = cache.stats()
        assertEquals(expectedHits.toLong(), stats.hits)
        assertEquals(1L, stats.misses)
        assertEquals(99, expectedHits)
        assertTrue("hitRate=${stats.hitRate}", stats.hitRate > 0.95f)
        assertTrue(stats.prewarmed >= stored.toLong())
        assertTrue(stats.bytesUsed <= 100_000)
    }

    @Test
    fun `prewarm skips failures and respects byte budget`() {
        val cache = NeuTtsPhonemeLruCache(maxBytes = 150)
        val stored = cache.prewarm(
            voiceId = "amelia",
            languageTag = "en-US",
            phrases = listOf("One", "Two", "Three"),
        ) { key ->
            when (key.normalizedText) {
                "one" -> entry(samples = 0, byteSize = 100)
                "two" -> null
                else -> throw IllegalStateException("boom")
            }
        }
        assertEquals(1, stored)
        assertEquals(1, cache.size)
        assertEquals(100, cache.bytes)
        assertTrue(cache.contains("amelia", "en-US", "One"))
    }

    // ------------------------------------------------------------ stats + concurrency

    @Test
    fun `stats snapshot is serializable and telemetry resets cleanly`() {
        val cache = NeuTtsPhonemeLruCache(maxBytes = 10_000)
        val cached = entry(samples = 0, byteSize = 120)
        cache.put(key(text = "IMAX Cinema active"), cached)
        assertNotNull(cache.get(key(text = "IMAX Cinema active")))
        assertNull(cache.get(key(text = "Missing phrase")))
        cache.resetTelemetry()
        val stats = cache.stats()
        assertEquals(0L, stats.hits)
        assertEquals(0L, stats.misses)
        assertEquals(1, stats.entries)
        assertEquals(120, stats.bytesUsed)
        val json = statsJson.encodeToString(stats)
        assertTrue(json.contains("\"entries\":1"))
        assertTrue(json.contains("\"bypassCacheForSensitive\":true"))
    }

    @Test
    fun `concurrent mixed operations keep byte cap and consistent snapshots`() {
        val maxBytes = 2_000
        val cache = NeuTtsPhonemeLruCache(maxBytes = maxBytes, maxEntries = 32)
        val threads = 6
        val iterations = 300
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val ready = CountDownLatch(threads)
        val failure = AtomicReference<Throwable?>(null)
        val phrases = NeuTtsPhonemeLruCache.DEFAULT_PREWARM_PHRASES

        repeat(threads) { worker ->
            pool.execute {
                ready.countDown()
                try {
                    start.await(5, TimeUnit.SECONDS)
                    val random = java.util.Random((worker + 1L) * 7919L)
                    repeat(iterations) {
                        val phrase = phrases[random.nextInt(phrases.size)]
                        val speed = if (random.nextBoolean()) 1.0f else 1.25f
                        when (random.nextInt(5)) {
                            0, 1 -> cache.put(
                                "amelia",
                                "en-US",
                                phrase,
                                speed,
                                entry(samples = 20, byteSize = 100 + random.nextInt(150)),
                            )
                            2, 3 -> {
                                cache.get("amelia", "en-US", phrase, speed)
                                assertTrue(cache.bytes <= maxBytes)
                            }
                            else -> {
                                val snapshot = cache.stats()
                                assertTrue(snapshot.bytesUsed <= maxBytes)
                                assertTrue(snapshot.bytesUsed >= 0)
                                assertTrue(snapshot.hitRate in 0f..1f)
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
        assertNull(failure.get())

        val finalStats = cache.stats()
        assertTrue(finalStats.bytesUsed <= maxBytes)
        assertEquals(cache.size, finalStats.entries)
        assertEquals(cache.bytes, finalStats.bytesUsed)
        assertEquals(cache.pcmBytes, finalStats.pcmBytesUsed)
        assertTrue(finalStats.hitRate in 0f..1f)
    }
}
