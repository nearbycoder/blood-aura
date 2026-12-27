package com.bloodaura.bloodxr.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BloodXrWasmSnapshotPoolTest {

    private companion object {
        const val MB: Long = 1024L * 1024L
        const val PAGE: Long = 64L * 1024L
        const val HASH_A: String = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val HASH_B: String = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        const val HASH_C: String = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
        const val EXTRA_WORLD: String = "aura_zen"
    }

    private class FakeClock(private val stepNanos: Long = 400_000L) {
        private var now: Long = 0L

        fun next(): Long {
            now += stepNanos
            return now
        }
    }

    // ------------------------------------------------------------------
    // Defaults, catalog ids and validation
    // ------------------------------------------------------------------

    @Test
    fun defaults_matchCatalogIdsAndAuraBudgets() {
        assertEquals("blood_aura_stage", BloodXrWasmSnapshotPool.WORLD_HUB)
        assertEquals("aura_pulse", BloodXrWasmSnapshotPool.WORLD_PULSE)
        assertEquals("aura_cinema", BloodXrWasmSnapshotPool.WORLD_CINEMA)
        assertEquals(
            listOf("blood_aura_stage", "aura_pulse", "aura_cinema"),
            BloodXrWasmSnapshotPool.DEFAULT_WARM_WORLD_IDS,
        )
        assertEquals(3, BloodXrWasmSnapshotPool.DEFAULT_MAX_WARM_WORLDS)
        assertEquals(32L * MB, BloodXrWasmSnapshotPool.DEFAULT_MAX_TOTAL_MEMORY_BYTES)
        assertEquals(2L, BloodXrWasmSnapshotPool.FAST_SWITCH_BUDGET_MILLIS)
        assertEquals(2_000_000L, BloodXrWasmSnapshotPool.FAST_SWITCH_BUDGET_NANOS)

        val pool = BloodXrWasmSnapshotPool<String>()
        assertEquals(3, pool.maxWarmWorlds)
        assertEquals(32L * MB, pool.maxTotalMemoryBytes)
        assertEquals(
            WasmPoolStats(
                warmCount = 0,
                totalMemoryBytes = 0L,
                cacheHits = 0,
                cacheMisses = 0,
                evictions = 0,
                thermalTrims = 0,
            ),
            pool.stats(),
        )
    }

    @Test
    fun constructor_rejectsInvalidLimits() {
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrWasmSnapshotPool<String>(maxWarmWorlds = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrWasmSnapshotPool<String>(maxWarmWorlds = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrWasmSnapshotPool<String>(maxTotalMemoryBytes = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrWasmSnapshotPool<String>(maxTotalMemoryBytes = -1L)
        }
    }

    @Test
    fun acquire_rejectsBlankIdsHashesAndNegativeMemory() {
        val releases = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(onRelease = { releases += it })

        assertThrows(IllegalArgumentException::class.java) {
            pool.acquire("  ", HASH_A, MB) { "x" }
        }
        assertThrows(IllegalArgumentException::class.java) {
            pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, "   ", MB) { "x" }
        }
        assertThrows(IllegalArgumentException::class.java) {
            pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, -1L) { "x" }
        }
        // A value rejected for bad memory metadata is still released exactly once.
        assertEquals(listOf("x"), releases)
        assertEquals(0, pool.warmCount)
    }

    // ------------------------------------------------------------------
    // Warm-hit instant swap
    // ------------------------------------------------------------------

    @Test
    fun warmHit_swapsWithinTwoMillisWithoutRebooting() {
        val clock = FakeClock(stepNanos = 400_000L)
        var boots = 0
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(
            onRelease = { released += it },
            nanoTime = { clock.next() },
        )

        val hub = pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, 128 * PAGE) {
            boots += 1
            "hub-instance"
        }
        val pulse = pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_B, 96 * PAGE) {
            boots += 1
            "pulse-instance"
        }
        assertEquals(2, boots)
        assertEquals("hub-instance", hub)
        assertEquals("pulse-instance", pulse)

        // Warm hit: no boot, same instance, <2 ms measured by the injected clock.
        val resumedHub = pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, 128 * PAGE) {
            boots += 1
            "hub-reboot-should-not-run"
        }
        assertEquals("hub-instance", resumedHub)
        assertEquals(2, boots)
        assertEquals(BloodXrWasmSnapshotPool.WORLD_HUB, pool.activeWorldId)
        assertEquals(1, pool.stats().cacheHits)
        assertEquals(2, pool.stats().cacheMisses)
        assertEquals(400_000L, pool.lastSwitchNanos)
        assertEquals(0.4f, pool.lastSwitchMillis, 0.0001f)
        assertTrue(pool.lastSwitchWithinBudget)
        assertTrue(released.isEmpty())
    }

    @Test
    fun threeHeadlineWorlds_stayWarmAndSwitchWithOnlyCacheHits() {
        val clock = FakeClock(stepNanos = 100_000L)
        val boots = mutableListOf<String>()
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(
            onRelease = { released += it },
            nanoTime = { clock.next() },
        )

        for (id in BloodXrWasmSnapshotPool.DEFAULT_WARM_WORLD_IDS) {
            pool.acquire(id, HASH_A, MB) {
                boots += id
                "value:$id"
            }
        }
        assertEquals(3, boots.size)
        assertEquals(3, pool.stats().cacheMisses)
        assertEquals(0, pool.stats().cacheHits)

        val switchOrder = listOf(
            BloodXrWasmSnapshotPool.WORLD_PULSE,
            BloodXrWasmSnapshotPool.WORLD_CINEMA,
            BloodXrWasmSnapshotPool.WORLD_HUB,
            BloodXrWasmSnapshotPool.WORLD_CINEMA,
            BloodXrWasmSnapshotPool.WORLD_PULSE,
        )
        for (id in switchOrder) {
            val value = pool.acquire(id, HASH_A, MB) { error("must not cold boot $id") }
            assertEquals("value:$id", value)
            assertEquals(id, pool.activeWorldId)
            assertTrue(pool.lastSwitchWithinBudget)
            assertEquals(100_000L, pool.lastSwitchNanos)
        }

        assertEquals(3, boots.size)
        assertEquals(3, pool.stats().cacheMisses)
        assertEquals(switchOrder.size, pool.stats().cacheHits)
        assertEquals(0, pool.stats().evictions)
        assertEquals(0, pool.stats().thermalTrims)
        assertEquals(3, pool.stats().warmCount)
        assertEquals(3 * MB, pool.stats().totalMemoryBytes)
        assertTrue(released.isEmpty())
    }

    // ------------------------------------------------------------------
    // LRU eviction and caps
    // ------------------------------------------------------------------

    @Test
    fun memoryCap_evictsLeastRecentlyUsedNonActiveWorld() {
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(
            maxWarmWorlds = 8,
            maxTotalMemoryBytes = 2 * MB,
            onRelease = { released += it },
        )

        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "hub" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_B, MB) { "pulse" }
        // Touch Hub so Pulse becomes least-recently-used.
        assertEquals(
            "hub",
            pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { error("warm hit") },
        )
        assertEquals(
            "cinema",
            pool.acquire(BloodXrWasmSnapshotPool.WORLD_CINEMA, HASH_C, MB) { "cinema" },
        )

        assertEquals(listOf("pulse"), released)
        assertFalse(pool.contains(BloodXrWasmSnapshotPool.WORLD_PULSE))
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_CINEMA))
        assertEquals(BloodXrWasmSnapshotPool.WORLD_CINEMA, pool.activeWorldId)
        assertEquals(
            listOf(
                BloodXrWasmSnapshotPool.WORLD_HUB,
                BloodXrWasmSnapshotPool.WORLD_CINEMA,
            ),
            pool.warmWorldIds(),
        )

        val stats = pool.stats()
        assertEquals(2, stats.warmCount)
        assertEquals(2 * MB, stats.totalMemoryBytes)
        assertEquals(1, stats.cacheHits)
        assertEquals(3, stats.cacheMisses)
        assertEquals(1, stats.evictions)
        assertEquals(0, stats.thermalTrims)
    }

    @Test
    fun slotCap_evictsLeastRecentlyUsedWorldAndReleasesOnce() {
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(
            maxWarmWorlds = 2,
            maxTotalMemoryBytes = 32 * MB,
            onRelease = { released += it },
        )

        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "hub-1" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_B, MB) { "pulse-1" }
        // Hub becomes MRU, so Pulse is evicted when Cinema arrives.
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { error("warm hit") }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_CINEMA, HASH_C, MB) { "cinema-1" }

        assertEquals(listOf("pulse-1"), released)
        assertFalse(pool.contains(BloodXrWasmSnapshotPool.WORLD_PULSE))
        assertEquals(
            listOf(
                BloodXrWasmSnapshotPool.WORLD_HUB,
                BloodXrWasmSnapshotPool.WORLD_CINEMA,
            ),
            pool.warmWorldIds(),
        )
        assertEquals(1, pool.stats().evictions)
        assertEquals(2, pool.stats().warmCount)

        // Evicted Pulse must cold-boot again rather than resurrect a stale instance.
        // Touch Hub first so Cinema is the LRU victim for this admission.
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { error("warm hit") }
        var pulseBoots = 0
        val pulse2 = pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_B, MB) {
            pulseBoots += 1
            "pulse-2"
        }
        assertEquals("pulse-2", pulse2)
        assertEquals(1, pulseBoots)
        // Cinema is evicted; Pulse v1 was never double-released.
        assertEquals(listOf("pulse-1", "cinema-1"), released)
        assertEquals(2, pool.stats().evictions)
    }

    @Test
    fun memoryBytesOf_isUsedWhenExplicitMemoryIsOmitted() {
        val pool = BloodXrWasmSnapshotPool<String>(
            maxWarmWorlds = 3,
            maxTotalMemoryBytes = 2 * MB,
            memoryBytesOf = { 1 * MB },
        )
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A) { "hub" }
        assertEquals(MB, pool.stats().totalMemoryBytes)
        pool.prewarm(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_B) { "pulse" }
        assertEquals(2 * MB, pool.stats().totalMemoryBytes)
        assertEquals(2, pool.stats().warmCount)
    }

    // ------------------------------------------------------------------
    // Pin protection
    // ------------------------------------------------------------------

    @Test
    fun pinnedWorld_survivesSlotAndMemoryPressure() {
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(
            maxWarmWorlds = 2,
            maxTotalMemoryBytes = 2 * MB,
            onRelease = { released += it },
        )

        assertTrue(pool.pin(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertFalse(pool.pin(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertTrue(pool.isPinned(BloodXrWasmSnapshotPool.WORLD_HUB))

        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "hub" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_B, MB) { "pulse" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_CINEMA, HASH_C, MB) { "cinema" }

        // Pulse is evicted; pinned Hub stays even though it is older.
        assertEquals(listOf("pulse"), released)
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_CINEMA))
        assertEquals(2, pool.stats().warmCount)
        assertEquals(2 * MB, pool.stats().totalMemoryBytes)
        assertEquals(1, pool.stats().evictions)

        assertTrue(pool.unpin(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertFalse(pool.isPinned(BloodXrWasmSnapshotPool.WORLD_HUB))
    }

    @Test
    fun pinnedWorlds_mayExceedSoftCapsWithoutEviction() {
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(
            maxWarmWorlds = 1,
            maxTotalMemoryBytes = 1 * MB,
            onRelease = { released += it },
        )
        pool.pin(BloodXrWasmSnapshotPool.WORLD_HUB)
        pool.pin(BloodXrWasmSnapshotPool.WORLD_PULSE)

        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "hub" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_B, MB) { "pulse" }

        // Both are pinned, so neither can be evicted despite the 1-slot / 1 MB caps.
        assertTrue(released.isEmpty())
        assertEquals(2, pool.stats().warmCount)
        assertEquals(2 * MB, pool.stats().totalMemoryBytes)
        assertEquals(0, pool.stats().evictions)
        assertEquals(2, pool.pinnedWorldIds().size)

        // Unpinning Hub makes it eligible again when a third world arrives.
        pool.unpin(BloodXrWasmSnapshotPool.WORLD_HUB)
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_CINEMA, HASH_C, MB) { "cinema" }
        assertEquals(listOf("hub"), released)
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_PULSE))
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_CINEMA))
        assertFalse(pool.contains(BloodXrWasmSnapshotPool.WORLD_HUB))
    }

    @Test
    fun pinnedWorld_survivesThermalTrim() {
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(
            maxWarmWorlds = 4,
            maxTotalMemoryBytes = 32 * MB,
            onRelease = { released += it },
        )
        pool.pin(BloodXrWasmSnapshotPool.WORLD_PULSE)
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "hub" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_B, MB) { "pulse" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_CINEMA, HASH_C, MB) { "cinema" }

        // Active Cinema survives; pinned Pulse survives; unpinned Hub is trimmed.
        assertEquals(1, pool.onThermalLevel(WasmPoolThermalLevel.CRITICAL))
        assertEquals(listOf("hub"), released)
        assertFalse(pool.contains(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_PULSE))
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_CINEMA))
        assertEquals(BloodXrWasmSnapshotPool.WORLD_CINEMA, pool.activeWorldId)
    }

    // ------------------------------------------------------------------
    // Thermal trimming
    // ------------------------------------------------------------------

    @Test
    fun thermalTrim_evictsOnlyNonActiveWorldsAtSevereAndCritical() {
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(
            maxWarmWorlds = 4,
            maxTotalMemoryBytes = 32 * MB,
            onRelease = { released += it },
        )
        pool.pin(BloodXrWasmSnapshotPool.WORLD_PULSE)

        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "hub" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_B, MB) { "pulse" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_CINEMA, HASH_C, MB) { "cinema" }
        // Make Hub active again so Cinema is the only non-active, unpinned world.
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { error("warm hit") }

        // Below SEVERE: thermal level is recorded but nothing is evicted.
        assertEquals(0, pool.onThermalLevel(WasmPoolThermalLevel.NONE))
        assertEquals(0, pool.onThermalLevel(WasmPoolThermalLevel.LIGHT))
        assertEquals(0, pool.onThermalLevel(WasmPoolThermalLevel.MODERATE))
        assertEquals(WasmPoolThermalLevel.MODERATE, pool.lastThermalLevelObserved)
        assertTrue(released.isEmpty())
        assertEquals(0, pool.stats().thermalTrims)

        // SEVERE trims non-active, unpinned worlds (Cinema) but keeps active Hub and pinned Pulse.
        assertEquals(1, pool.onThermalLevel(WasmPoolThermalLevel.SEVERE))
        assertEquals(WasmPoolThermalLevel.SEVERE, pool.lastThermalLevelObserved)
        assertEquals(listOf("cinema"), released)
        assertEquals(BloodXrWasmSnapshotPool.WORLD_HUB, pool.activeWorldId)
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_PULSE))
        assertFalse(pool.contains(BloodXrWasmSnapshotPool.WORLD_CINEMA))
        assertEquals(1, pool.stats().thermalTrims)
        assertEquals(1, pool.stats().evictions)
        assertEquals(2 * MB, pool.stats().totalMemoryBytes)

        // Repeating CRITICAL with only active/pinned worlds left is a no-op.
        assertEquals(0, pool.onThermalLevel(WasmPoolThermalLevel.CRITICAL))
        assertEquals(1, pool.stats().thermalTrims)

        // Switch active to a new world: old Hub becomes non-active and is trimmed.
        pool.acquire(EXTRA_WORLD, HASH_A, MB) { "zen" }
        assertEquals(1, pool.onThermalLevel(WasmPoolThermalLevel.CRITICAL))
        assertEquals(listOf("cinema", "hub"), released)
        assertEquals(EXTRA_WORLD, pool.activeWorldId)
        assertTrue(pool.contains(EXTRA_WORLD))
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_PULSE))
        assertFalse(pool.contains(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertEquals(2, pool.stats().thermalTrims)
        assertEquals(2, pool.stats().evictions)
        assertEquals(2 * MB, pool.stats().totalMemoryBytes)
    }

    @Test
    fun thermalTrim_acceptsAndroidPlatformStatusCodes() {
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(onRelease = { released += it })
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "hub" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_B, MB) { "pulse" }
        // Return to Hub so Pulse is the non-active world trimmed at SEVERE.
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { error("warm hit") }

        assertEquals(0, pool.onThermalLevel(2)) // MODERATE
        assertEquals(WasmPoolThermalLevel.MODERATE, pool.lastThermalLevelObserved)
        assertTrue(released.isEmpty())

        assertEquals(1, pool.onThermalLevel(3)) // SEVERE
        assertEquals(WasmPoolThermalLevel.SEVERE, pool.lastThermalLevelObserved)
        assertEquals(listOf("pulse"), released)
        assertEquals(1, pool.stats().thermalTrims)
        assertEquals(BloodXrWasmSnapshotPool.WORLD_HUB, pool.activeWorldId)
    }

    // ------------------------------------------------------------------
    // Hot-reload SHA-256 invalidation
    // ------------------------------------------------------------------

    @Test
    fun acquire_hashMismatchInvalidatesStaleBinaryAndColdBootsNew() {
        val released = mutableListOf<String>()
        var boots = 0
        val pool = BloodXrWasmSnapshotPool<String>(onRelease = { released += it })

        val v1 = pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) {
            boots += 1
            "hub-v1"
        }
        assertEquals("hub-v1", v1)
        assertEquals(
            "hub-v1",
            pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { error("warm hit") },
        )
        assertTrue(released.isEmpty())

        // New binary hash for the same world id: stale instance released once, cold boot.
        val v2 = pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_B, 2 * MB) {
            boots += 1
            "hub-v2"
        }
        assertEquals("hub-v2", v2)
        assertEquals(2, boots)
        assertEquals(listOf("hub-v1"), released)
        assertEquals(1, pool.stats().warmCount)
        assertEquals(2 * MB, pool.stats().totalMemoryBytes)
        assertEquals(1, pool.stats().cacheHits)
        assertEquals(2, pool.stats().cacheMisses)
        assertEquals(0, pool.stats().evictions)

        // Disposing afterwards must not release the already-released v1 again.
        pool.dispose()
        assertEquals(listOf("hub-v1", "hub-v2"), released)
    }

    @Test
    fun invalidateIfHashChanged_releasesActiveWorldOnceAndClearsActive() {
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(onRelease = { released += it })

        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "hub-v1" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_A, MB) { "pulse-v1" }
        // Make Hub active again so invalidating it clears activeWorldId.
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { error("warm hit") }

        // Same hash leaves the warm slot intact.
        assertFalse(pool.invalidateIfHashChanged(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_A))
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_PULSE))

        // Active world changes hash: slot released, active cleared, others untouched.
        assertTrue(pool.invalidateIfHashChanged(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_B))
        assertEquals(listOf("hub-v1"), released)
        assertFalse(pool.contains(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertNull(pool.activeWorldId)
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_PULSE))
        assertEquals(1, pool.stats().warmCount)
        assertEquals(MB, pool.stats().totalMemoryBytes)

        // Unknown world and repeated invalidation are no-ops.
        assertFalse(pool.invalidateIfHashChanged(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_C))
        assertFalse(pool.invalidateIfHashChanged(EXTRA_WORLD, HASH_C))
        assertFalse(pool.invalidate(EXTRA_WORLD))

        pool.dispose()
        assertEquals(listOf("hub-v1", "pulse-v1"), released)
    }

    @Test
    fun invalidate_nonActiveWorldKeepsActiveWorldRunning() {
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(onRelease = { released += it })

        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "hub" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_A, MB) { "pulse" }
        assertEquals(BloodXrWasmSnapshotPool.WORLD_PULSE, pool.activeWorldId)

        assertTrue(pool.invalidate(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertEquals(listOf("hub"), released)
        assertEquals(BloodXrWasmSnapshotPool.WORLD_PULSE, pool.activeWorldId)
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_PULSE))
    }

    // ------------------------------------------------------------------
    // Prewarm
    // ------------------------------------------------------------------

    @Test
    fun prewarm_populatesWarmSlotsWithoutSwitchingActiveWorld() {
        val boots = mutableListOf<String>()
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(onRelease = { released += it })

        for (id in BloodXrWasmSnapshotPool.DEFAULT_WARM_WORLD_IDS) {
            pool.prewarm(id, HASH_A, MB) {
                boots += id
                "warm:$id"
            }
        }
        assertNull(pool.activeWorldId)
        assertEquals(3, pool.stats().warmCount)
        assertEquals(3, pool.stats().cacheMisses)
        assertEquals(0, pool.stats().cacheHits)
        assertEquals(BloodXrWasmSnapshotPool.DEFAULT_WARM_WORLD_IDS, pool.warmWorldIds())

        // First acquire of a prewarmed world is already a warm hit.
        val hub = pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) {
            error("prewarmed world must not cold boot")
        }
        assertEquals("warm:blood_aura_stage", hub)
        assertEquals(BloodXrWasmSnapshotPool.WORLD_HUB, pool.activeWorldId)
        assertEquals(3, boots.size)
        assertEquals(1, pool.stats().cacheHits)

        // Prewarming an existing matching slot is a hit; stale hash invalidates and reboots.
        assertEquals(
            "warm:blood_aura_stage",
            pool.prewarm(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { error("hit") },
        )
        val refreshed = pool.prewarm(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_B, MB) {
            boots += "hub-v2"
            "warm:hub-v2"
        }
        assertEquals("warm:hub-v2", refreshed)
        assertEquals(listOf("warm:blood_aura_stage"), released)
        // The stale slot was the active world, so active is cleared until next acquire.
        assertNull(pool.activeWorldId)
        assertEquals(4, boots.size)
    }

    // ------------------------------------------------------------------
    // Exact-once disposal invariants
    // ------------------------------------------------------------------

    @Test
    fun dispose_releasesEveryResidentWorldExactlyOnceAndIsIdempotent() {
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(onRelease = { released += it })

        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "hub" }
        pool.pin(BloodXrWasmSnapshotPool.WORLD_HUB)
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_B, MB) { "pulse" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_CINEMA, HASH_C, MB) { "cinema" }
        assertEquals(BloodXrWasmSnapshotPool.WORLD_CINEMA, pool.activeWorldId)

        pool.dispose()
        assertTrue(pool.isDisposed)
        assertEquals(listOf("hub", "pulse", "cinema"), released)
        assertNull(pool.activeWorldId)
        assertEquals(0, pool.warmCount)
        assertEquals(0L, pool.totalMemoryBytes)
        assertEquals(0, pool.stats().warmCount)
        assertEquals(0L, pool.stats().totalMemoryBytes)
        assertTrue(pool.pinnedWorldIds().isEmpty())

        // Repeated dispose / close / mutators must not release anything again.
        pool.dispose()
        pool.close()
        assertFalse(pool.invalidate(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertFalse(pool.invalidateIfHashChanged(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_B))
        assertFalse(pool.releaseWorld(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertEquals(0, pool.onThermalLevel(WasmPoolThermalLevel.CRITICAL))
        assertEquals(3, released.size)
        assertEquals(released.toSet().size, released.size)

        assertThrows(IllegalStateException::class.java) {
            pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "after-dispose" }
        }
        assertThrows(IllegalStateException::class.java) {
            pool.prewarm(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "after-dispose" }
        }
        assertEquals(3, released.size)
    }

    @Test
    fun releaseCallbackException_doesNotPreventOtherReleasesOrRetry() {
        val attempted = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(
            onRelease = { value ->
                attempted += value
                if (value == "bad") throw IllegalStateException("release failed")
            },
        )

        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "bad" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_B, MB) { "good" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_CINEMA, HASH_C, MB) { "also-good" }

        // Evicting the bad world throws inside the callback but cleanup still succeeds.
        pool.onThermalLevel(WasmPoolThermalLevel.CRITICAL)
        assertEquals(listOf("bad", "good"), attempted)
        assertTrue(pool.contains(BloodXrWasmSnapshotPool.WORLD_CINEMA))

        // Dispose releases remaining Cinema and must not retry the already-released worlds.
        pool.dispose()
        pool.dispose()
        assertEquals(listOf("bad", "good", "also-good"), attempted)
    }

    @Test
    fun releaseWorld_releasesSingleWorldAndUpdatesAccounting() {
        val released = mutableListOf<String>()
        val pool = BloodXrWasmSnapshotPool<String>(onRelease = { released += it })

        pool.acquire(BloodXrWasmSnapshotPool.WORLD_HUB, HASH_A, MB) { "hub" }
        pool.acquire(BloodXrWasmSnapshotPool.WORLD_PULSE, HASH_B, 2 * MB) { "pulse" }

        assertTrue(pool.releaseWorld(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertFalse(pool.releaseWorld(BloodXrWasmSnapshotPool.WORLD_HUB))
        assertEquals(listOf("hub"), released)
        assertEquals(BloodXrWasmSnapshotPool.WORLD_PULSE, pool.activeWorldId)
        assertEquals(1, pool.stats().warmCount)
        assertEquals(2 * MB, pool.stats().totalMemoryBytes)
        assertEquals(0, pool.stats().evictions)

        // Full release of the active world clears active.
        assertTrue(pool.releaseWorld(BloodXrWasmSnapshotPool.WORLD_PULSE))
        assertNull(pool.activeWorldId)
        assertEquals(0, pool.warmCount)
        assertEquals(0L, pool.totalMemoryBytes)
        pool.dispose()
        assertEquals(listOf("hub", "pulse"), released)
    }
}
