package com.bloodaura.bloodxr.runtime

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BloodXrWorldSupervisorTest {

    private class FakeClock(
        var nanos: Long = 10_000_000_000L,
        var millis: Long = 1_700_000_000_000L,
    ) {
        fun nanoTime(): Long = nanos
        fun wallClockMillis(): Long = millis

        fun advanceMillis(ms: Long) {
            nanos += ms * 1_000_000L
            millis += ms
        }
    }

    private class FakeBackend(private val clock: FakeClock) : BloodXrRuntimeBackend {
        var nextHandle: Long = 0x1000L
        val handleWorld = mutableMapOf<Long, String>()
        val bootCalls = mutableListOf<Pair<String, List<Int>>>()
        val freeCalls = mutableListOf<Long>()
        val stepCalls = mutableListOf<Pair<Long, Float>>()
        val readStateCalls = mutableListOf<Long>()
        val restoreCalls = mutableListOf<Pair<Long, WorldStateSnapshot>>()
        val liveHandles = mutableSetOf<Long>()

        var bootFailures: MutableMap<String, Throwable> = mutableMapOf()
        var bootZeroWorlds: MutableSet<String> = mutableSetOf()
        var abiVersions: MutableMap<String, Int> = mutableMapOf()
        var abiFailureWorlds: MutableSet<String> = mutableSetOf()
        var pagesByWorld: MutableMap<String, Int> = mutableMapOf()
        var stateByWorld: MutableMap<String, WorldStateSnapshot> = mutableMapOf()
        var readStateFailures: MutableSet<String> = mutableSetOf()
        var restoreFailures: MutableSet<String> = mutableSetOf()
        var stepFailures: MutableMap<String, Throwable> = mutableMapOf()
        var stepStatus: MutableMap<String, Int> = mutableMapOf()
        var freeFailures: MutableSet<Long> = mutableSetOf()
        var bootClockAdvanceNanos: Long = 0L
        var stepAdvanceNanos: Long = 0L
        var stepAdvanceSequence: ArrayDeque<Long> = ArrayDeque()

        override fun boot(worldId: String, configWords: IntArray): Long {
            bootCalls.add(worldId to configWords.toList())
            bootFailures[worldId]?.let { throw it }
            if (worldId in bootZeroWorlds) return 0L
            val handle = nextHandle
            nextHandle += 1
            handleWorld[handle] = worldId
            liveHandles.add(handle)
            if (bootClockAdvanceNanos != 0L) clock.nanos += bootClockAdvanceNanos
            return handle
        }

        override fun stepFrame(handle: Long, frameTimeMillis: Float): Int {
            val worldId = handleWorld[handle] ?: error("unknown handle $handle")
            stepCalls.add(handle to frameTimeMillis)
            val advance = if (stepAdvanceSequence.isNotEmpty()) stepAdvanceSequence.removeFirst() else stepAdvanceNanos
            if (advance != 0L) clock.nanos += advance
            stepFailures[worldId]?.let { throw it }
            return stepStatus[worldId] ?: BloodXrRuntimeBackend.FRAME_OK
        }

        override fun free(handle: Long) {
            freeCalls.add(handle)
            if (handle in freeFailures) throw IllegalStateException("bxr_free failed for $handle")
            liveHandles.remove(handle)
        }

        override fun readConfigWords(handle: Long): IntArray {
            val worldId = handleWorld[handle] ?: error("unknown handle $handle")
            if (worldId in abiFailureWorlds) throw IllegalStateException("abi read failed")
            return intArrayOf(abiVersions[worldId] ?: BloodXrRuntimeAbi.VERSION)
        }

        override fun memoryPages(handle: Long): Int {
            val worldId = handleWorld[handle] ?: error("unknown handle $handle")
            return pagesByWorld[worldId] ?: 0
        }

        override fun readState(handle: Long): WorldStateSnapshot {
            val worldId = handleWorld[handle] ?: error("unknown handle $handle")
            readStateCalls.add(handle)
            if (worldId in readStateFailures) throw IllegalStateException("readState failed")
            return stateByWorld[worldId] ?: WorldStateSnapshot.DEFAULT
        }

        override fun restoreState(handle: Long, snapshot: WorldStateSnapshot): Boolean {
            val worldId = handleWorld[handle] ?: error("unknown handle $handle")
            restoreCalls.add(handle to snapshot)
            if (worldId in restoreFailures) return false
            stateByWorld[worldId] = snapshot
            return true
        }

        fun freeCount(handle: Long): Int = freeCalls.count { it == handle }

        fun bootsFor(worldId: String): Int = bootCalls.count { it.first == worldId }
    }

    private fun supervisorFor(
        backend: FakeBackend,
        clock: FakeClock,
        config: BloodXrSupervisorConfig = BloodXrSupervisorConfig(),
    ): BloodXrWorldSupervisor = BloodXrWorldSupervisor(
        backend = backend,
        config = config,
        nanoTime = clock::nanoTime,
        wallClockMillis = clock::wallClockMillis,
    )

    private fun collectEvents(supervisor: BloodXrWorldSupervisor): MutableList<WorldLifecycleEvent> {
        val events = mutableListOf<WorldLifecycleEvent>()
        supervisor.addLifecycleListener(BloodXrLifecycleListener { events.add(it) })
        return events
    }

    private fun snapshot(words: Int, dim: Float = 0.25f, camX: Float = 1f): WorldStateSnapshot =
        WorldStateSnapshot(
            customStateWords = listOf(words, words + 1),
            dimLevel = dim,
            cameraPosition = listOf(camX, 2f, 3f),
            cameraOrientation = listOf(0f, 0f, 0f, 1f),
        )

    // -------------------------------------------------------------------------
    // Baseline, defaults, configuration
    // -------------------------------------------------------------------------

    @Test
    fun initialState_isEmptyAndUnloaded() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        val state = supervisor.state.value
        assertNull(state.activeWorldId)
        assertNull(state.activeWorld)
        assertNull(state.activeHandle)
        assertTrue(state.worlds.isEmpty())
        assertTrue(state.warmWorldIds.isEmpty())
        assertTrue(state.warmWorlds.isEmpty())
        assertEquals(0, state.totalMemoryPages)
        assertEquals(0L, state.totalMemoryBytes)
        assertNull(state.lastFault)
        assertNull(state.lastEvent)
        assertEquals(0, state.swapCount)
        assertEquals(0, state.faultCount)
        assertEquals(0, state.fallbackCount)
        assertEquals(0, state.evictionCount)
        assertEquals(0L, state.lastSwitchDurationNanos)
        assertFalse(supervisor.isDisposed)
        assertTrue(backend.bootCalls.isEmpty())
    }

    @Test
    fun configDefaults_matchXrealAuraSpec() {
        val config = BloodXrSupervisorConfig()
        assertEquals(3, config.maxWarmWorlds)
        assertEquals(50f, config.frameWatchdogMs, 0f)
        assertEquals(3, config.watchdogConsecutiveFrames)
        assertEquals(256, config.maxMemoryPages)
        assertEquals("blood_aura_stage", config.fallbackWorldId)
        assertEquals(1, config.abiVersion)
        assertEquals(16, config.configWordCount)
        assertEquals(65_536, config.pageSizeBytes)
        assertTrue(config.autoFallbackOnFault)

        assertEquals(3, BloodXrWorldSupervisor.DEFAULT_MAX_WARM_WORLDS)
        assertEquals(50f, BloodXrWorldSupervisor.DEFAULT_FRAME_WATCHDOG_MS, 0f)
        assertEquals(3, BloodXrWorldSupervisor.DEFAULT_WATCHDOG_CONSECUTIVE_FRAMES)
        assertEquals(256, BloodXrWorldSupervisor.DEFAULT_MAX_MEMORY_PAGES)
        assertEquals("blood_aura_stage", BloodXrWorldSupervisor.DEFAULT_FALLBACK_WORLD_ID)
        assertEquals(5L, BloodXrWorldSupervisor.HOT_SWAP_BUDGET_MILLIS)
        assertEquals(5_000_000L, BloodXrWorldSupervisor.HOT_SWAP_BUDGET_NANOS)
        assertEquals(65_536, BloodXrRuntimeAbi.PAGE_SIZE_BYTES)
        assertEquals(16, BloodXrRuntimeAbi.CONFIG_WORDS)
        assertEquals(1, BloodXrRuntimeAbi.VERSION)
        assertEquals(0, BloodXrRuntimeBackend.FRAME_OK)
    }

    @Test
    fun configValidation_rejectsInvalidValues() {
        assertThrows(IllegalArgumentException::class.java) { BloodXrSupervisorConfig(maxWarmWorlds = -1) }
        assertThrows(IllegalArgumentException::class.java) { BloodXrSupervisorConfig(frameWatchdogMs = 0f) }
        assertThrows(IllegalArgumentException::class.java) { BloodXrSupervisorConfig(frameWatchdogMs = -5f) }
        assertThrows(IllegalArgumentException::class.java) { BloodXrSupervisorConfig(watchdogConsecutiveFrames = 0) }
        assertThrows(IllegalArgumentException::class.java) { BloodXrSupervisorConfig(maxMemoryPages = -1) }
        assertThrows(IllegalArgumentException::class.java) { BloodXrSupervisorConfig(abiVersion = 0) }
        assertThrows(IllegalArgumentException::class.java) { BloodXrSupervisorConfig(configWordCount = 0) }
        assertThrows(IllegalArgumentException::class.java) { BloodXrSupervisorConfig(pageSizeBytes = 0) }

        // Zero warm slots and zero memory pages are valid defensive configurations.
        val strict = BloodXrSupervisorConfig(maxWarmWorlds = 0, maxMemoryPages = 0)
        assertEquals(0, strict.maxWarmWorlds)
        assertEquals(0, strict.maxMemoryPages)
    }

    @Test
    fun snapshotDefaults_haveNeutralPreferences() {
        val snapshot = WorldStateSnapshot.DEFAULT
        assertTrue(snapshot.customStateWords.isEmpty())
        assertEquals(1f, snapshot.dimLevel, 0f)
        assertEquals(listOf(0f, 0f, 0f), snapshot.cameraPosition)
        assertEquals(listOf(0f, 0f, 0f, 1f), snapshot.cameraOrientation)
        assertEquals(WorldStateSnapshot.DEFAULT, WorldStateSnapshot())
        assertEquals(0L, WorldSlotState("x").memoryBytes)
        assertEquals(WorldLifecycleState.UNLOADED, WorldSlotState("x").lifecycle)
        assertFalse(WorldSlotState("x").isResident)
        assertFalse(WorldSlotState("x").isWarm)
        assertTrue(WorldSupervisorState().lastSwitchWasHotSwap)
    }

    // -------------------------------------------------------------------------
    // Basic boot / switch / lifecycle
    // -------------------------------------------------------------------------

    @Test
    fun switchWorld_bootsAndActivatesWorldWithAbiConfig() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.pagesByWorld["blood-aura"] = 12
        val supervisor = supervisorFor(backend, clock)
        val events = collectEvents(supervisor)

        assertTrue(supervisor.switchWorld("blood-aura"))

        val state = supervisor.state.value
        val slot = state.worlds.getValue("blood-aura")
        assertEquals("blood-aura", state.activeWorldId)
        assertEquals(WorldLifecycleState.ACTIVE, slot.lifecycle)
        val handle = slot.handle
        assertNotNull(handle)
        assertTrue(handle!! > 0L)
        assertEquals(1, slot.bootCount)
        assertEquals(12, slot.memoryPages)
        assertEquals(12 * 65_536L, slot.memoryBytes)
        assertEquals(clock.nanos, slot.lastActiveAtNanos)
        assertEquals(1, state.swapCount)
        assertEquals(1, backend.bootCalls.size)
        assertEquals("blood-aura", backend.bootCalls.single().first)
        val words = backend.bootCalls.single().second
        assertEquals(16, words.size)
        assertEquals(1, words[0])
        assertTrue(words.drop(1).all { it == 0 })
        assertEquals(setOf(handle), backend.liveHandles)
        assertEquals(handle, state.activeHandle)
        assertTrue(slot.isResident)
        assertFalse(slot.isWarm)
        assertEquals(12, state.totalMemoryPages)

        assertEquals(2, events.size)
        assertEquals(1L, events[0].sequence)
        assertEquals(WorldLifecycleState.UNLOADED, events[0].from)
        assertEquals(WorldLifecycleState.LOADING, events[0].to)
        assertEquals(2L, events[1].sequence)
        assertEquals(WorldLifecycleState.LOADING, events[1].from)
        assertEquals(WorldLifecycleState.ACTIVE, events[1].to)
        assertEquals(clock.millis, events[0].timestampMillis)
    }

    @Test
    fun switchWorld_toAlreadyActiveWorldIsNoOp() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        val events = collectEvents(supervisor)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handle = supervisor.state.value.activeHandle
        assertTrue(supervisor.switchWorld("blood-aura"))

        assertEquals(1, backend.bootCalls.size)
        assertEquals(1, backend.bootsFor("blood-aura"))
        assertEquals(1, supervisor.state.value.swapCount)
        assertEquals(2, events.size)
        assertEquals(handle, supervisor.state.value.activeHandle)
        assertTrue(backend.freeCalls.isEmpty())
    }

    @Test
    fun switchWorld_rejectsBlankWorldId() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertFalse(supervisor.switchWorld(""))
        assertFalse(supervisor.switchWorld("   "))
        assertNull(supervisor.state.value.activeWorldId)
        assertTrue(backend.bootCalls.isEmpty())
        assertEquals(0, supervisor.state.value.swapCount)

        assertTrue(supervisor.switchWorld("  aura-pulse  "))
        assertEquals("aura-pulse", supervisor.state.value.activeWorldId)
    }

    @Test
    fun switchWorld_suspendsPreviousWorldWarmAndKeepsHandle() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val firstHandle = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-pulse"))

        val state = supervisor.state.value
        val first = state.worlds.getValue("blood-aura")
        val second = state.worlds.getValue("aura-pulse")
        assertEquals("aura-pulse", state.activeWorldId)
        assertEquals(WorldLifecycleState.SUSPENDED, first.lifecycle)
        assertEquals(firstHandle, first.handle)
        assertEquals(1, first.bootCount)
        assertTrue(first.isWarm)
        assertTrue(first.isResident)
        assertNotNull(first.savedState)
        assertEquals(listOf("blood-aura"), state.warmWorldIds)
        assertEquals(listOf(firstHandle), backend.readStateCalls)
        assertTrue(backend.freeCalls.isEmpty())
        assertEquals(setOf(firstHandle, second.handle), backend.liveHandles)
        assertEquals(WorldLifecycleState.ACTIVE, second.lifecycle)
        assertEquals(2, state.swapCount)
    }

    @Test
    fun switchWorld_savesStateOnSuspendAndResumesWarmWithoutReboot() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val savedPulse = snapshot(41, 0.6f, 1.5f)
        backend.stateByWorld["aura-pulse"] = savedPulse
        val supervisor = supervisorFor(backend, clock)
        val events = collectEvents(supervisor)

        assertTrue(supervisor.switchWorld("aura-pulse"))
        val pulseHandle = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-cinema"))
        val pulseWarm = supervisor.state.value.worlds.getValue("aura-pulse")
        assertEquals(savedPulse, pulseWarm.savedState)
        assertTrue(supervisor.switchWorld("aura-pulse"))

        val state = supervisor.state.value
        assertEquals("aura-pulse", state.activeWorldId)
        assertEquals(pulseHandle, state.activeHandle)
        assertEquals(WorldLifecycleState.ACTIVE, state.worlds.getValue("aura-pulse").lifecycle)
        assertEquals(1, backend.bootsFor("aura-pulse"))
        assertEquals(2, backend.bootCalls.size)
        assertEquals(listOf(pulseHandle to savedPulse), backend.restoreCalls)
        assertEquals(savedPulse, state.worlds.getValue("aura-pulse").savedState)
        assertEquals(listOf("aura-cinema"), state.warmWorldIds)
        assertEquals(WorldLifecycleState.SUSPENDED, state.worlds.getValue("aura-cinema").lifecycle)
        assertEquals(3, state.swapCount)

        val transitions = events.map { it.worldId to (it.from to it.to) }
        assertTrue(transitions.contains("aura-pulse" to (WorldLifecycleState.SUSPENDED to WorldLifecycleState.ACTIVE)))
        assertTrue(transitions.contains("aura-cinema" to (WorldLifecycleState.ACTIVE to WorldLifecycleState.SUSPENDED)))
        // Resuming the warm world must not emit another UNLOADED -> LOADING boot pair.
        assertEquals(1, events.count { it.worldId == "aura-pulse" && it.to == WorldLifecycleState.LOADING })
    }

    @Test
    fun warmSwap_restoresCustomWordsDimmingAndCameraPreferences() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val pulseSnapshot = WorldStateSnapshot(
            customStateWords = listOf(3, 1, 4, 1, 5),
            dimLevel = 0.35f,
            cameraPosition = listOf(-1.25f, 1.6f, 0.75f),
            cameraOrientation = listOf(0.1f, 0.2f, 0.3f, 0.927f),
        )
        val cinemaSnapshot = WorldStateSnapshot(
            customStateWords = listOf(7, 7),
            dimLevel = 0.9f,
            cameraPosition = listOf(0f, 0f, 4f),
            cameraOrientation = listOf(0f, 0f, 0f, 1f),
        )
        backend.stateByWorld["aura-pulse"] = pulseSnapshot
        backend.stateByWorld["aura-cinema"] = cinemaSnapshot
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("aura-pulse"))
        assertTrue(supervisor.switchWorld("aura-cinema"))
        assertTrue(supervisor.switchWorld("blood_aura_stage"))
        assertTrue(supervisor.switchWorld("aura-pulse"))

        val state = supervisor.state.value
        assertEquals(pulseSnapshot, state.worlds.getValue("aura-pulse").savedState)
        assertEquals(pulseSnapshot, backend.stateByWorld["aura-pulse"])
        assertEquals(cinemaSnapshot, state.worlds.getValue("aura-cinema").savedState)
        assertEquals(cinemaSnapshot, backend.stateByWorld["aura-cinema"])
        assertNotSame(pulseSnapshot, cinemaSnapshot)
        assertEquals(listOf(3, 1, 4, 1, 5), state.worlds.getValue("aura-pulse").savedState!!.customStateWords)
        assertEquals(0.35f, state.worlds.getValue("aura-pulse").savedState!!.dimLevel, 0f)
        assertEquals(listOf(-1.25f, 1.6f, 0.75f), state.worlds.getValue("aura-pulse").savedState!!.cameraPosition)
        // Last restore call targeted the resumed pulse handle with its own snapshot.
        val pulseHandle = state.activeHandle
        assertEquals(pulseHandle to pulseSnapshot, backend.restoreCalls.last())
        assertEquals(listOf("aura-cinema", "blood_aura_stage"), state.warmWorldIds)
    }

    @Test
    fun warmSwap_staysInsideFiveMillisecondBudget() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.bootClockAdvanceNanos = 2_000_000L // cold boot costs 2 ms of fake time
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("aura-pulse"))
        assertTrue(supervisor.switchWorld("aura-cinema"))
        assertEquals(2_000_000L, supervisor.state.value.lastSwitchDurationNanos)
        assertTrue(supervisor.state.value.lastSwitchWasHotSwap)
        val bootCountBefore = backend.bootCalls.size

        // Warm resume reuses the resident handle: boot is not called, elapsed stays tiny.
        assertTrue(supervisor.switchWorld("aura-pulse"))
        assertEquals(bootCountBefore, backend.bootCalls.size)
        assertEquals(0L, supervisor.state.value.lastSwitchDurationNanos)
        assertTrue(supervisor.state.value.lastSwitchDurationNanos < BloodXrWorldSupervisor.HOT_SWAP_BUDGET_NANOS)
        assertTrue(supervisor.state.value.lastSwitchWasHotSwap)
        assertEquals("aura-pulse", supervisor.state.value.activeWorldId)
    }

    @Test
    fun coldSwitch_overBudgetReportsNotHotSwap() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.bootClockAdvanceNanos = 6_000_000L // 6 ms
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("aura-pulse"))
        val state = supervisor.state.value
        assertEquals(6_000_000L, state.lastSwitchDurationNanos)
        assertTrue(state.lastSwitchDurationNanos > BloodXrWorldSupervisor.HOT_SWAP_BUDGET_NANOS)
        assertFalse(state.lastSwitchWasHotSwap)
    }

    @Test
    fun switchToWarmTarget_doesNotOverEvictUnrelatedWarmSlots() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handleA = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-pulse"))
        val handleB = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-cinema"))
        val handleC = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("blood_aura_stage"))
        val handleD = supervisor.state.value.activeHandle!!
        assertEquals(listOf("blood-aura", "aura-pulse", "aura-cinema"), supervisor.state.value.warmWorldIds)

        // Warm [A, B, C], active D. Switching to warm A must leave warm [B, C, D],
        // not evict B or C just because D was temporarily parked.
        assertTrue(supervisor.switchWorld("blood-aura"))

        val state = supervisor.state.value
        assertEquals("blood-aura", state.activeWorldId)
        assertEquals(handleA, state.activeHandle)
        assertEquals(listOf("aura-pulse", "aura-cinema", "blood_aura_stage"), state.warmWorldIds)
        assertEquals(WorldLifecycleState.SUSPENDED, state.worlds.getValue("aura-pulse").lifecycle)
        assertEquals(WorldLifecycleState.SUSPENDED, state.worlds.getValue("aura-cinema").lifecycle)
        assertEquals(WorldLifecycleState.SUSPENDED, state.worlds.getValue("blood_aura_stage").lifecycle)
        assertEquals(0, state.evictionCount)
        assertTrue(backend.freeCalls.isEmpty())
        assertEquals(setOf(handleA, handleB, handleC, handleD), backend.liveHandles)
        assertEquals(4, backend.bootCalls.size)
    }

    @Test
    fun warmLru_keepsOnlyThreeMostRecentSuspendedWorlds() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        val events = collectEvents(supervisor)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handleA = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-pulse"))
        val handleB = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-cinema"))
        val handleC = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("blood-hunt"))
        val handleD = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("blood_aura_stage"))
        val handleE = supervisor.state.value.activeHandle!!

        val state = supervisor.state.value
        assertEquals("blood_aura_stage", state.activeWorldId)
        assertEquals(listOf("aura-pulse", "aura-cinema", "blood-hunt"), state.warmWorldIds)
        assertEquals(3, state.warmWorldIds.size)
        val evicted = state.worlds.getValue("blood-aura")
        assertEquals(WorldLifecycleState.UNLOADED, evicted.lifecycle)
        assertNull(evicted.handle)
        assertNull(evicted.savedState)
        assertFalse(evicted.isResident)
        assertEquals(1, state.evictionCount)
        assertEquals(listOf(handleA), backend.freeCalls)
        assertEquals(1, backend.freeCount(handleA))
        assertEquals(setOf(handleB, handleC, handleD, handleE), backend.liveHandles)
        assertTrue(events.any {
            it.worldId == "blood-aura" &&
                it.from == WorldLifecycleState.SUSPENDED &&
                it.to == WorldLifecycleState.UNLOADED &&
                it.detail == "evicted:lru"
        })
    }

    @Test
    fun resumingWarmWorld_refreshesLruRecency() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handleA = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-pulse"))
        val handleB = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-cinema"))
        assertTrue(supervisor.switchWorld("blood-hunt"))
        assertEquals(listOf("blood-aura", "aura-pulse", "aura-cinema"), supervisor.state.value.warmWorldIds)

        assertTrue(supervisor.switchWorld("blood-aura"))
        assertEquals(listOf("aura-pulse", "aura-cinema", "blood-hunt"), supervisor.state.value.warmWorldIds)

        assertTrue(supervisor.switchWorld("blood_aura_stage"))

        val state = supervisor.state.value
        assertEquals("blood_aura_stage", state.activeWorldId)
        assertEquals(listOf("aura-cinema", "blood-hunt", "blood-aura"), state.warmWorldIds)
        assertEquals(WorldLifecycleState.UNLOADED, state.worlds.getValue("aura-pulse").lifecycle)
        assertEquals(1, backend.freeCount(handleB))
        assertEquals(1, state.evictionCount)
        assertEquals(handleA, state.worlds.getValue("blood-aura").handle)
        assertEquals(WorldLifecycleState.SUSPENDED, state.worlds.getValue("blood-aura").lifecycle)
    }

    @Test
    fun maxWarmWorldsZero_evictsEverySuspendedWorld() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock, BloodXrSupervisorConfig(maxWarmWorlds = 0))

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handleA = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-pulse"))

        val state = supervisor.state.value
        assertEquals("aura-pulse", state.activeWorldId)
        assertTrue(state.warmWorldIds.isEmpty())
        assertEquals(WorldLifecycleState.UNLOADED, state.worlds.getValue("blood-aura").lifecycle)
        assertNull(state.worlds.getValue("blood-aura").handle)
        assertEquals(1, state.evictionCount)
        assertEquals(1, backend.freeCount(handleA))
        assertEquals(listOf(handleA), backend.freeCalls)
        assertEquals(setOf(state.activeHandle!!), backend.liveHandles)
    }

    // -------------------------------------------------------------------------
    // Suspend / resume API and explicit snapshots
    // -------------------------------------------------------------------------

    @Test
    fun suspendActiveWorld_movesActiveToWarmAndStopsStepping() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val saved = snapshot(12, 0.4f, -2f)
        backend.stateByWorld["blood-aura"] = saved
        val supervisor = supervisorFor(backend, clock)
        val events = collectEvents(supervisor)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handle = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.suspendActiveWorld())

        val suspended = supervisor.state.value
        assertNull(suspended.activeWorldId)
        assertEquals(listOf("blood-aura"), suspended.warmWorldIds)
        val slot = suspended.worlds.getValue("blood-aura")
        assertEquals(WorldLifecycleState.SUSPENDED, slot.lifecycle)
        assertEquals(handle, slot.handle)
        assertEquals(saved, slot.savedState)
        assertTrue(supervisor.isWarm("blood-aura"))
        assertTrue(backend.freeCalls.isEmpty())
        assertEquals(1, suspended.swapCount)

        // No active world: stepping is a guarded no-op.
        val frame = supervisor.stepFrame()
        assertFalse(frame.ok)
        assertNull(frame.worldId)
        assertNull(frame.fault)
        assertTrue(backend.stepCalls.isEmpty())

        assertTrue(supervisor.switchWorld("blood-aura"))
        val resumed = supervisor.state.value
        assertEquals("blood-aura", resumed.activeWorldId)
        assertEquals(handle, resumed.activeHandle)
        assertEquals(1, backend.bootsFor("blood-aura"))
        assertEquals(listOf(handle to saved), backend.restoreCalls)
        assertEquals(2, resumed.swapCount)
        assertTrue(events.any {
            it.worldId == "blood-aura" &&
                it.from == WorldLifecycleState.ACTIVE &&
                it.to == WorldLifecycleState.SUSPENDED
        })
        assertTrue(events.any {
            it.worldId == "blood-aura" &&
                it.from == WorldLifecycleState.SUSPENDED &&
                it.to == WorldLifecycleState.ACTIVE
        })
    }

    @Test
    fun suspendActiveWorld_withNoActiveWorldReturnsFalse() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        val events = collectEvents(supervisor)

        assertFalse(supervisor.suspendActiveWorld())
        assertNull(supervisor.state.value.activeWorldId)
        assertTrue(events.isEmpty())

        assertTrue(supervisor.switchWorld("aura-pulse"))
        assertTrue(supervisor.suspendActiveWorld())
        assertFalse(supervisor.suspendActiveWorld())
        assertEquals(1, supervisor.state.value.worlds.getValue("aura-pulse").bootCount)
        assertTrue(backend.freeCalls.isEmpty())
    }

    @Test
    fun freshSwitchWithExplicitSnapshot_restoresAfterBoot() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        val explicit = snapshot(99, 0.8f, 3.5f)

        assertTrue(supervisor.switchWorld("aura-cinema", explicit))

        val state = supervisor.state.value
        assertEquals("aura-cinema", state.activeWorldId)
        assertEquals(explicit, state.worlds.getValue("aura-cinema").savedState)
        assertEquals(listOf(state.activeHandle to explicit), backend.restoreCalls)
        assertEquals(explicit, backend.stateByWorld["aura-cinema"])
    }

    @Test
    fun switchToAlreadyActiveWorld_appliesExplicitSnapshot() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        val explicit = snapshot(5, 0.15f, 0.5f)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handle = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("blood-aura", explicit))

        val state = supervisor.state.value
        assertEquals(1, backend.bootsFor("blood-aura"))
        assertEquals(1, state.swapCount)
        assertEquals(explicit, state.worlds.getValue("blood-aura").savedState)
        assertEquals(listOf(handle to explicit), backend.restoreCalls)
    }

    @Test
    fun restoreFailureOnActiveWorld_faultsAndFallsBack() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handle = supervisor.state.value.activeHandle!!
        backend.restoreFailures.add("blood-aura")

        assertFalse(supervisor.switchWorld("blood-aura", snapshot(1)))

        val state = supervisor.state.value
        assertEquals("blood_aura_stage", state.activeWorldId)
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("blood-aura").lifecycle)
        assertEquals(WorldFaultReason.RESTORE_FAILURE, state.lastFault?.reason)
        assertEquals(1, backend.freeCount(handle))
        assertEquals(1, state.fallbackCount)
        assertEquals(1, state.faultCount)
    }

    @Test
    fun restoreFailureOnWarmResume_faultsTargetAndFallsBack() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("aura-pulse"))
        val pulseHandle = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-cinema"))
        val cinemaHandle = supervisor.state.value.activeHandle!!
        backend.restoreFailures.add("aura-pulse")

        assertFalse(supervisor.switchWorld("aura-pulse"))

        val state = supervisor.state.value
        assertEquals("blood_aura_stage", state.activeWorldId)
        val pulse = state.worlds.getValue("aura-pulse")
        assertEquals(WorldLifecycleState.FAULTED, pulse.lifecycle)
        assertNull(pulse.handle)
        assertEquals(WorldFaultReason.RESTORE_FAILURE, pulse.crash?.reason)
        assertEquals(1, backend.freeCount(pulseHandle))
        assertEquals(0, backend.freeCount(cinemaHandle))
        assertEquals(WorldLifecycleState.SUSPENDED, state.worlds.getValue("aura-cinema").lifecycle)
        assertEquals(1, state.fallbackCount)
        // Fallback booted a fresh stage after pulse failed to resume.
        assertEquals(1, backend.bootsFor("blood_aura_stage"))
        assertEquals(1, backend.bootsFor("aura-pulse"))
        assertTrue(cinemaHandle in backend.liveHandles)
    }

    @Test
    fun restoreFailureAfterFreshBoot_freesHandleAndFallsBack() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.restoreFailures.add("aura-cinema")
        val supervisor = supervisorFor(backend, clock)

        assertFalse(supervisor.switchWorld("aura-cinema", snapshot(2)))

        val state = supervisor.state.value
        val failedHandle = 0x1000L
        assertEquals(WorldFaultReason.RESTORE_FAILURE, state.lastFault?.reason)
        assertEquals(failedHandle, state.lastFault?.faultedHandle)
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("aura-cinema").lifecycle)
        assertEquals(listOf(failedHandle), backend.freeCalls)
        assertEquals(1, backend.freeCount(failedHandle))
        assertEquals("blood_aura_stage", state.activeWorldId)
        assertEquals(1, state.fallbackCount)
    }

    @Test
    fun readStateFailureOnSuspend_keepsPreviousSnapshotAndStillSuspends() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        // Give the slot an existing snapshot by explicitly restoring on the active world.
        assertTrue(supervisor.switchWorld("blood-aura"))
        val previous = snapshot(77, 0.3f, 2f)
        assertTrue(supervisor.switchWorld("blood-aura", previous))
        val handle = supervisor.state.value.activeHandle!!

        backend.readStateFailures.add("blood-aura")
        assertTrue(supervisor.switchWorld("aura-pulse"))

        val warm = supervisor.state.value.worlds.getValue("blood-aura")
        assertEquals(WorldLifecycleState.SUSPENDED, warm.lifecycle)
        assertEquals(handle, warm.handle)
        assertEquals(previous, warm.savedState)
        assertTrue(backend.freeCalls.isEmpty())

        // Resume still restores the last known snapshot rather than crashing.
        assertTrue(supervisor.switchWorld("blood-aura"))
        assertEquals(previous, backend.restoreCalls.last().second)
        assertEquals(handle, supervisor.state.value.activeHandle)
    }

    // -------------------------------------------------------------------------
    // Boot / ABI crash isolation and fallback
    // -------------------------------------------------------------------------

    @Test
    fun bootTrap_faultsWorldAndFallsBackToStage() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.bootFailures["broken-world"] = IllegalStateException("wasm boom on boot")
        val supervisor = supervisorFor(backend, clock)
        val events = collectEvents(supervisor)

        assertFalse(supervisor.switchWorld("broken-world"))

        val state = supervisor.state.value
        val broken = state.worlds.getValue("broken-world")
        assertEquals(WorldLifecycleState.FAULTED, broken.lifecycle)
        assertNull(broken.handle)
        assertNull(broken.crash?.faultedHandle)
        val diagnostics = state.lastFault!!
        assertEquals("broken-world", diagnostics.worldId)
        assertEquals(WorldFaultReason.WASM_TRAP, diagnostics.reason)
        assertTrue(diagnostics.message.contains("boot trapped"))
        assertTrue(diagnostics.message.contains("wasm boom on boot"))
        assertEquals(clock.millis, diagnostics.timestampMillis)
        assertEquals(0f, diagnostics.frameMillis, 0f)
        assertEquals(0, diagnostics.consecutiveSlowFrames)
        assertSame(diagnostics, broken.crash)
        assertSame(diagnostics, state.lastFault)

        assertEquals("blood_aura_stage", state.activeWorldId)
        assertEquals(WorldLifecycleState.ACTIVE, state.worlds.getValue("blood_aura_stage").lifecycle)
        assertEquals(1, state.fallbackCount)
        assertEquals(1, state.faultCount)
        assertEquals(0, state.swapCount)
        assertTrue(backend.freeCalls.isEmpty())
        assertEquals(listOf("broken-world", "blood_aura_stage"), backend.bootCalls.map { it.first })
        assertEquals(listOf(0x1000L), backend.liveHandles.toList())
        assertTrue(events.any { it.worldId == "broken-world" && it.to == WorldLifecycleState.FAULTED })
    }

    @Test
    fun bootReturningNullHandle_faultsWithBootFailure() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.bootZeroWorlds.add("null-world")
        val supervisor = supervisorFor(backend, clock)

        assertFalse(supervisor.switchWorld("null-world"))

        val state = supervisor.state.value
        assertEquals(WorldFaultReason.BOOT_FAILURE, state.lastFault?.reason)
        assertEquals("null-world", state.lastFault?.worldId)
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("null-world").lifecycle)
        assertNull(state.worlds.getValue("null-world").handle)
        assertTrue(backend.freeCalls.isEmpty())
        assertEquals("blood_aura_stage", state.activeWorldId)
        assertEquals(1, state.fallbackCount)
    }

    @Test
    fun abiValidationMismatch_freesBrokenHandleAndFallsBack() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.abiVersions["abi-bad"] = 2
        val supervisor = supervisorFor(backend, clock)

        assertFalse(supervisor.switchWorld("abi-bad"))

        val state = supervisor.state.value
        val badHandle = 0x1000L
        val slot = state.worlds.getValue("abi-bad")
        assertEquals(WorldLifecycleState.FAULTED, slot.lifecycle)
        assertNull(slot.handle)
        assertEquals(WorldFaultReason.ABI_VALIDATION_FAILED, slot.crash?.reason)
        assertEquals(badHandle, slot.crash?.faultedHandle)
        assertTrue(slot.crash?.message?.contains("expected config version 1") == true)
        assertEquals(listOf(badHandle), backend.freeCalls)
        assertEquals(1, backend.freeCount(badHandle))
        assertEquals("blood_aura_stage", state.activeWorldId)
        assertEquals(1, state.fallbackCount)
        assertEquals(1, state.faultCount)
        assertEquals(setOf(0x1001L), backend.liveHandles)
    }

    @Test
    fun abiValidationThrow_freesBrokenHandleAndFallsBack() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.abiFailureWorlds.add("abi-throw")
        val supervisor = supervisorFor(backend, clock)

        assertFalse(supervisor.switchWorld("abi-throw"))

        val state = supervisor.state.value
        val failedHandle = 0x1000L
        assertEquals(WorldFaultReason.ABI_VALIDATION_FAILED, state.lastFault?.reason)
        assertTrue(state.lastFault?.message?.contains("ABI validation threw") == true)
        assertEquals(1, backend.freeCount(failedHandle))
        assertEquals("blood_aura_stage", state.activeWorldId)
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("abi-throw").lifecycle)
    }

    @Test
    fun stepFrameTrap_freesHandleAndFallsBackToStage() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("aura-cinema"))
        val handle = supervisor.state.value.activeHandle!!
        val stageBefore = backend.bootsFor("blood_aura_stage")
        backend.stepFailures["aura-cinema"] = RuntimeException("wasm trap at pc=0x40")

        val result = supervisor.stepFrame()

        assertFalse(result.ok)
        assertEquals("aura-cinema", result.worldId)
        assertEquals("blood_aura_stage", result.activeWorldId)
        assertTrue(result.fallbackActivated)
        val diagnostics = result.fault!!
        assertEquals(WorldFaultReason.WASM_TRAP, diagnostics.reason)
        assertEquals("aura-cinema", diagnostics.worldId)
        assertEquals(handle, diagnostics.faultedHandle)
        assertTrue(diagnostics.message.contains("stepFrame trapped"))
        assertTrue(diagnostics.message.contains("wasm trap at pc=0x40"))
        assertEquals(0, stageBefore)
        assertEquals(1, backend.bootsFor("blood_aura_stage"))

        val state = supervisor.state.value
        assertEquals("blood_aura_stage", state.activeWorldId)
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("aura-cinema").lifecycle)
        assertNull(state.worlds.getValue("aura-cinema").handle)
        assertEquals(1, backend.freeCount(handle))
        assertEquals(1, state.faultCount)
        assertEquals(1, state.fallbackCount)
        assertEquals(1, state.swapCount)
        assertSame(diagnostics, state.lastFault)
    }

    @Test
    fun stepFrameNonZeroStatus_faultsAndFreesHandle() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.stepStatus["aura-pulse"] = 7
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("aura-pulse"))
        val handle = supervisor.state.value.activeHandle!!

        val result = supervisor.stepFrame(16f)

        assertFalse(result.ok)
        val diagnostics = result.fault!!
        assertEquals(WorldFaultReason.WASM_TRAP, diagnostics.reason)
        assertTrue(diagnostics.message.contains("non-zero status 7"))
        assertEquals(1, backend.freeCount(handle))
        assertEquals("blood_aura_stage", supervisor.state.value.activeWorldId)
        assertEquals(WorldLifecycleState.FAULTED, supervisor.state.value.worlds.getValue("aura-pulse").lifecycle)
        assertTrue(result.fallbackActivated)
    }

    @Test
    fun bootFailureOnFallback_leavesNoActiveWorldButFreesEverything() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("aura-pulse"))
        val pulseHandle = supervisor.state.value.activeHandle!!
        backend.stepFailures["aura-pulse"] = IllegalStateException("pulse trap")
        backend.bootFailures["blood_aura_stage"] = IllegalStateException("stage boot trap")

        val result = supervisor.stepFrame()

        assertFalse(result.ok)
        assertEquals("aura-pulse", result.worldId)
        assertNull(result.activeWorldId)
        assertFalse(result.fallbackActivated)
        assertEquals(WorldFaultReason.WASM_TRAP, result.fault?.reason)

        val state = supervisor.state.value
        assertNull(state.activeWorldId)
        assertEquals(2, state.faultCount)
        assertEquals(0, state.fallbackCount)
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("aura-pulse").lifecycle)
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("blood_aura_stage").lifecycle)
        assertEquals(WorldFaultReason.WASM_TRAP, state.lastFault?.reason)
        assertEquals("blood_aura_stage", state.lastFault?.worldId)
        assertEquals(1, backend.freeCount(pulseHandle))
        assertTrue(backend.liveHandles.isEmpty())
    }

    @Test
    fun faultOnFallbackWorld_doesNotRecurseOrLeak() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood_aura_stage"))
        val stageHandle = supervisor.state.value.activeHandle!!
        backend.stepFailures["blood_aura_stage"] = IllegalStateException("stage crashed")

        val result = supervisor.stepFrame()

        assertFalse(result.ok)
        assertNull(result.activeWorldId)
        assertFalse(result.fallbackActivated)
        val state = supervisor.state.value
        assertNull(state.activeWorldId)
        assertEquals(1, state.faultCount)
        assertEquals(0, state.fallbackCount)
        assertEquals(1, backend.bootCalls.size)
        assertEquals(1, backend.freeCount(stageHandle))
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("blood_aura_stage").lifecycle)
        assertEquals(WorldFaultReason.WASM_TRAP, state.lastFault?.reason)

        supervisor.dispose()
        assertEquals(1, backend.freeCount(stageHandle))
    }

    @Test
    fun warmFallbackIsResumedInsteadOfRebooted() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood_aura_stage"))
        val stageHandle = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-pulse"))
        val pulseHandle = supervisor.state.value.activeHandle!!
        backend.stepFailures["aura-pulse"] = IllegalStateException("pulse trap")

        val result = supervisor.stepFrame()

        assertFalse(result.ok)
        assertEquals("blood_aura_stage", result.activeWorldId)
        assertTrue(result.fallbackActivated)
        val state = supervisor.state.value
        assertEquals("blood_aura_stage", state.activeWorldId)
        assertEquals(stageHandle, state.activeHandle)
        assertEquals(1, backend.bootsFor("blood_aura_stage"))
        assertEquals(2, backend.bootCalls.size)
        assertEquals(listOf(stageHandle to WorldStateSnapshot.DEFAULT), backend.restoreCalls)
        assertEquals(1, backend.freeCount(pulseHandle))
        assertEquals(1, state.fallbackCount)
        assertTrue(state.warmWorldIds.isEmpty())
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("aura-pulse").lifecycle)
    }

    @Test
    fun switchToBrokenTarget_fallsBackToPreviouslyWarmStage() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.bootFailures["broken"] = IllegalStateException("cannot boot")
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood_aura_stage"))
        val stageHandle = supervisor.state.value.activeHandle!!

        assertFalse(supervisor.switchWorld("broken"))

        val state = supervisor.state.value
        assertEquals("blood_aura_stage", state.activeWorldId)
        assertEquals(stageHandle, state.activeHandle)
        assertEquals(1, backend.bootsFor("blood_aura_stage"))
        assertEquals(1, state.fallbackCount)
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("broken").lifecycle)
        assertTrue(state.warmWorldIds.isEmpty())
        assertEquals(listOf(stageHandle), backend.liveHandles.toList())
        assertEquals(1, state.swapCount)
    }

    @Test
    fun autoFallbackDisabled_leavesWorldFaultedWithNoActiveWorld() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val config = BloodXrSupervisorConfig(autoFallbackOnFault = false)
        val supervisor = supervisorFor(backend, clock, config)

        assertTrue(supervisor.switchWorld("aura-pulse"))
        val handle = supervisor.state.value.activeHandle!!
        backend.stepFailures["aura-pulse"] = IllegalStateException("trap")

        val result = supervisor.stepFrame()

        assertFalse(result.ok)
        assertNull(result.activeWorldId)
        val state = supervisor.state.value
        assertNull(state.activeWorldId)
        assertEquals(1, state.faultCount)
        assertEquals(0, state.fallbackCount)
        assertEquals(listOf("aura-pulse"), backend.bootCalls.map { it.first })
        assertEquals(1, backend.freeCount(handle))
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("aura-pulse").lifecycle)
    }

    // -------------------------------------------------------------------------
    // Frame watchdog
    // -------------------------------------------------------------------------

    @Test
    fun frameWatchdog_faultsAfterThreeConsecutiveSlowFrames() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        assertTrue(supervisor.switchWorld("aura-pulse"))
        val handle = supervisor.state.value.activeHandle!!
        backend.stepAdvanceNanos = 60_000_000L // 60 ms > 50 ms budget

        val first = supervisor.stepFrame()
        val second = supervisor.stepFrame()

        assertTrue(first.ok)
        assertTrue(second.ok)
        val afterTwo = supervisor.state.value
        assertEquals("aura-pulse", afterTwo.activeWorldId)
        assertEquals(2, afterTwo.worlds.getValue("aura-pulse").consecutiveSlowFrames)
        assertEquals(2L, afterTwo.worlds.getValue("aura-pulse").frameCount)
        assertTrue(backend.freeCalls.isEmpty())
        assertEquals(0, afterTwo.faultCount)

        val third = supervisor.stepFrame()

        assertFalse(third.ok)
        assertEquals("aura-pulse", third.worldId)
        assertEquals("blood_aura_stage", third.activeWorldId)
        assertTrue(third.fallbackActivated)
        val diagnostics = third.fault!!
        assertEquals(WorldFaultReason.FRAME_WATCHDOG, diagnostics.reason)
        assertEquals(60f, diagnostics.frameMillis, 0.001f)
        assertEquals(3, diagnostics.consecutiveSlowFrames)
        assertTrue(diagnostics.message.contains("frame watchdog"))
        assertEquals(1, backend.freeCount(handle))

        val state = supervisor.state.value
        assertEquals("blood_aura_stage", state.activeWorldId)
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("aura-pulse").lifecycle)
        assertNull(state.worlds.getValue("aura-pulse").handle)
        assertEquals(1, state.faultCount)
        assertEquals(1, state.fallbackCount)
        assertEquals(2L, state.worlds.getValue("aura-pulse").frameCount)
    }

    @Test
    fun frameWatchdog_resetsAfterFastFrame() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        assertTrue(supervisor.switchWorld("aura-pulse"))
        val handle = supervisor.state.value.activeHandle!!
        backend.stepAdvanceSequence.addAll(
            listOf(
                60_000_000L, // slow #1
                60_000_000L, // slow #2
                10_000_000L, // fast -> resets streak
                60_000_000L, // slow #1
                60_000_000L, // slow #2
            ),
        )

        repeat(5) { assertTrue(supervisor.stepFrame().ok) }

        val state = supervisor.state.value
        assertEquals("aura-pulse", state.activeWorldId)
        assertEquals(handle, state.activeHandle)
        assertEquals(2, state.worlds.getValue("aura-pulse").consecutiveSlowFrames)
        assertEquals(5L, state.worlds.getValue("aura-pulse").frameCount)
        assertTrue(backend.freeCalls.isEmpty())
        assertEquals(0, state.faultCount)

        backend.stepAdvanceSequence.add(60_000_000L) // slow #3 in the new streak
        val faulted = supervisor.stepFrame()
        assertFalse(faulted.ok)
        assertEquals(WorldFaultReason.FRAME_WATCHDOG, faulted.fault?.reason)
        assertEquals("blood_aura_stage", supervisor.state.value.activeWorldId)
    }

    @Test
    fun frameWatchdog_exactBudgetIsNotSlow() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        assertTrue(supervisor.switchWorld("blood-aura"))
        backend.stepAdvanceNanos = 50_000_000L // exactly the 50 ms budget

        repeat(5) {
            val result = supervisor.stepFrame()
            assertTrue(result.ok)
        }

        val state = supervisor.state.value
        assertEquals("blood-aura", state.activeWorldId)
        assertEquals(0, state.worlds.getValue("blood-aura").consecutiveSlowFrames)
        assertEquals(5L, state.worlds.getValue("blood-aura").frameCount)
        assertTrue(backend.freeCalls.isEmpty())
        assertEquals(0, state.faultCount)
    }

    @Test
    fun frameWatchdog_customThresholdAndConsecutiveCountRespected() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val config = BloodXrSupervisorConfig(frameWatchdogMs = 10f, watchdogConsecutiveFrames = 2)
        val supervisor = supervisorFor(backend, clock, config)
        assertTrue(supervisor.switchWorld("aura-pulse"))
        val handle = supervisor.state.value.activeHandle!!
        backend.stepAdvanceNanos = 11_000_000L // 11 ms > 10 ms

        assertTrue(supervisor.stepFrame().ok)
        assertEquals(1, supervisor.state.value.worlds.getValue("aura-pulse").consecutiveSlowFrames)

        val second = supervisor.stepFrame()

        assertFalse(second.ok)
        val diagnostics = second.fault!!
        assertEquals(WorldFaultReason.FRAME_WATCHDOG, diagnostics.reason)
        assertEquals(11f, diagnostics.frameMillis, 0.001f)
        assertEquals(2, diagnostics.consecutiveSlowFrames)
        assertTrue(diagnostics.message.contains("11.0 ms exceeded 10.0 ms"))
        assertEquals(1, backend.freeCount(handle))
        assertEquals("blood_aura_stage", supervisor.state.value.activeWorldId)
    }

    @Test
    fun stepFrame_passesFrameTimeAndTracksFrameCount() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        assertTrue(supervisor.switchWorld("blood-aura"))
        val handle = supervisor.state.value.activeHandle!!

        val result = supervisor.stepFrame(16.5f)
        assertTrue(result.ok)
        assertEquals("blood-aura", result.worldId)
        assertEquals("blood-aura", result.activeWorldId)
        assertFalse(result.fallbackActivated)
        assertNull(result.fault)
        assertEquals(0L, result.switchDurationNanos)
        assertEquals(handle to 16.5f, backend.stepCalls.single())

        assertTrue(supervisor.stepFrame().ok)
        assertEquals(2, backend.stepCalls.size)
        assertEquals(handle, backend.stepCalls[1].first)
        assertEquals(1000f / 120f, backend.stepCalls[1].second, 0.001f)
        assertEquals(2L, supervisor.state.value.worlds.getValue("blood-aura").frameCount)
        assertEquals(0, supervisor.state.value.worlds.getValue("blood-aura").consecutiveSlowFrames)
    }

    // -------------------------------------------------------------------------
    // Memory budget accounting
    // -------------------------------------------------------------------------

    @Test
    fun memoryBudget_evictsOldestWarmWorldWhenBootExceedsCap() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.pagesByWorld["blood-aura"] = 100
        backend.pagesByWorld["aura-pulse"] = 100
        backend.pagesByWorld["aura-cinema"] = 100
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handleA = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-pulse"))
        assertEquals(200, supervisor.state.value.totalMemoryPages)
        assertEquals(listOf("blood-aura"), supervisor.state.value.warmWorldIds)

        assertTrue(supervisor.switchWorld("aura-cinema"))

        val state = supervisor.state.value
        assertEquals("aura-cinema", state.activeWorldId)
        assertEquals(200, state.totalMemoryPages)
        assertEquals(200L * 65_536L, state.totalMemoryBytes)
        assertEquals(listOf("aura-pulse"), state.warmWorldIds)
        assertEquals(WorldLifecycleState.UNLOADED, state.worlds.getValue("blood-aura").lifecycle)
        assertEquals(0, state.worlds.getValue("blood-aura").memoryPages)
        assertEquals(1, state.evictionCount)
        assertEquals(1, backend.freeCount(handleA))
        assertNull(state.lastFault)
        assertEquals(0, state.faultCount)
        assertNull(state.worlds.getValue("blood-aura").savedState)
    }

    @Test
    fun memoryBudget_evictsMultipleWarmWorldsUntilUnderCap() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.pagesByWorld["blood-aura"] = 60
        backend.pagesByWorld["aura-pulse"] = 60
        backend.pagesByWorld["aura-cinema"] = 60
        backend.pagesByWorld["blood-hunt"] = 60
        val supervisor = supervisorFor(backend, clock, BloodXrSupervisorConfig(maxMemoryPages = 150))

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handleA = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-pulse"))
        val handleB = supervisor.state.value.activeHandle!!
        assertEquals(120, supervisor.state.value.totalMemoryPages)
        assertEquals(listOf("blood-aura"), supervisor.state.value.warmWorldIds)

        assertTrue(supervisor.switchWorld("aura-cinema"))
        assertEquals(120, supervisor.state.value.totalMemoryPages)
        assertEquals(listOf("aura-pulse"), supervisor.state.value.warmWorldIds)
        assertEquals(1, supervisor.state.value.evictionCount)
        assertEquals(1, backend.freeCount(handleA))

        assertTrue(supervisor.switchWorld("blood-hunt"))
        val state = supervisor.state.value
        assertEquals("blood-hunt", state.activeWorldId)
        assertEquals(120, state.totalMemoryPages)
        assertEquals(listOf("aura-cinema"), state.warmWorldIds)
        assertEquals(2, state.evictionCount)
        assertEquals(1, backend.freeCount(handleB))
        assertEquals(WorldLifecycleState.UNLOADED, state.worlds.getValue("aura-pulse").lifecycle)
        assertEquals(WorldLifecycleState.UNLOADED, state.worlds.getValue("blood-aura").lifecycle)
        assertEquals(WorldLifecycleState.SUSPENDED, state.worlds.getValue("aura-cinema").lifecycle)
        assertEquals(
            setOf(state.worlds.getValue("aura-cinema").handle, state.activeHandle),
            backend.liveHandles,
        )
    }

    @Test
    fun memoryBudget_evictsWarmWorldEvenWhenWarmCapNotReached() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.pagesByWorld["blood-aura"] = 130
        backend.pagesByWorld["aura-pulse"] = 130
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handleA = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-pulse"))

        val state = supervisor.state.value
        assertTrue(state.warmWorldIds.isEmpty())
        assertEquals(130, state.totalMemoryPages)
        assertEquals(130L * 65_536L, state.totalMemoryBytes)
        assertEquals(1, state.evictionCount)
        assertEquals(1, backend.freeCount(handleA))
        assertEquals(WorldLifecycleState.UNLOADED, state.worlds.getValue("blood-aura").lifecycle)
        assertEquals("aura-pulse", state.activeWorldId)
    }

    @Test
    fun memoryBudget_neverEvictsActiveWorldEvenWhenOverBudget() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.pagesByWorld["blood-aura"] = 100
        val supervisor = supervisorFor(backend, clock, BloodXrSupervisorConfig(maxMemoryPages = 50))

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handle = supervisor.state.value.activeHandle!!

        assertTrue(supervisor.stepFrame().ok)

        val state = supervisor.state.value
        assertEquals("blood-aura", state.activeWorldId)
        assertEquals(handle, state.activeHandle)
        assertEquals(100, state.totalMemoryPages)
        assertEquals(100L * 65_536L, state.totalMemoryBytes)
        assertEquals(0, state.evictionCount)
        assertTrue(backend.freeCalls.isEmpty())
        assertEquals(0, state.faultCount)
    }

    @Test
    fun memoryBudget_countsActiveAndWarmPagesInBytes() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.pagesByWorld["blood-aura"] = 4
        backend.pagesByWorld["aura-pulse"] = 3
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood-aura"))
        assertEquals(4, supervisor.state.value.totalMemoryPages)
        assertEquals(4L * 65_536L, supervisor.state.value.totalMemoryBytes)

        assertTrue(supervisor.switchWorld("aura-pulse"))
        val state = supervisor.state.value
        assertEquals(7, state.totalMemoryPages)
        assertEquals(458_752L, state.totalMemoryBytes)
        assertEquals(4L * 65_536L, state.worlds.getValue("blood-aura").memoryBytes)
        assertEquals(3L * 65_536L, state.worlds.getValue("aura-pulse").memoryBytes)
        assertTrue(state.totalMemoryPages <= BloodXrSupervisorConfig().maxMemoryPages)
    }

    @Test
    fun memoryBudget_growthDuringStepFrameEvictsWarmWorld() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.pagesByWorld["blood-aura"] = 100
        backend.pagesByWorld["aura-pulse"] = 100
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handleA = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-pulse"))
        val handleB = supervisor.state.value.activeHandle!!
        assertEquals(200, supervisor.state.value.totalMemoryPages)
        assertEquals(listOf("blood-aura"), supervisor.state.value.warmWorldIds)

        // WASM memory grows by 100 pages inside the active world.
        backend.pagesByWorld["aura-pulse"] = 200
        assertTrue(supervisor.stepFrame().ok)

        val state = supervisor.state.value
        assertEquals("aura-pulse", state.activeWorldId)
        assertEquals(handleB, state.activeHandle)
        assertEquals(200, state.totalMemoryPages)
        assertEquals(200, state.worlds.getValue("aura-pulse").memoryPages)
        assertTrue(state.warmWorldIds.isEmpty())
        assertEquals(WorldLifecycleState.UNLOADED, state.worlds.getValue("blood-aura").lifecycle)
        assertEquals(1, backend.freeCount(handleA))
        assertEquals(1, state.evictionCount)
        assertEquals(setOf(handleB), backend.liveHandles)
    }

    @Test
    fun enforceMemoryBudget_withinCapEvictsNothing() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.pagesByWorld["blood-aura"] = 10
        backend.pagesByWorld["aura-pulse"] = 10
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood-aura"))
        assertTrue(supervisor.switchWorld("aura-pulse"))
        assertTrue(supervisor.enforceMemoryBudget().isEmpty())
        assertTrue(backend.freeCalls.isEmpty())
        assertEquals(20, supervisor.state.value.totalMemoryPages)
        assertEquals(0, supervisor.state.value.evictionCount)
    }

    @Test
    fun memoryBudget_customCapPagesAndPageSize() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.pagesByWorld["blood-aura"] = 10
        backend.pagesByWorld["aura-pulse"] = 10
        backend.pagesByWorld["aura-cinema"] = 10
        val config = BloodXrSupervisorConfig(maxMemoryPages = 20, pageSizeBytes = 1024)
        val supervisor = supervisorFor(backend, clock, config)

        assertTrue(supervisor.switchWorld("blood-aura"))
        assertTrue(supervisor.switchWorld("aura-pulse"))
        assertEquals(20, supervisor.state.value.totalMemoryPages)
        assertEquals(20L * 1024L, supervisor.state.value.totalMemoryBytes)
        assertEquals(0, supervisor.state.value.evictionCount)

        assertTrue(supervisor.switchWorld("aura-cinema"))
        val state = supervisor.state.value
        // Suspending pulse + booting cinema = 30 pages > 20; evicts pulse.
        assertEquals(20, state.totalMemoryPages)
        assertEquals(20L * 1024L, state.totalMemoryBytes)
        assertEquals(listOf("aura-pulse"), state.warmWorldIds)
        assertEquals(1, state.evictionCount)
    }

    // -------------------------------------------------------------------------
    // Dispose / unlinking handles
    // -------------------------------------------------------------------------

    @Test
    fun dispose_freesActiveAndWarmHandlesExactlyOnce() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        val events = collectEvents(supervisor)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handleA = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-pulse"))
        val handleB = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-cinema"))
        val handleC = supervisor.state.value.activeHandle!!
        assertEquals(listOf("blood-aura", "aura-pulse"), supervisor.state.value.warmWorldIds)

        supervisor.dispose()

        val state = supervisor.state.value
        assertNull(state.activeWorld)
        assertNull(state.activeWorldId)
        assertTrue(state.warmWorldIds.isEmpty())
        assertEquals(0, state.totalMemoryPages)
        assertEquals(0L, state.totalMemoryBytes)
        assertEquals(3, state.worlds.size)
        for (slot in state.worlds.values) {
            assertEquals(WorldLifecycleState.DISPOSED, slot.lifecycle)
            assertNull(slot.handle)
            assertEquals(0, slot.memoryPages)
            assertNull(slot.savedState)
            assertFalse(slot.isResident)
        }
        assertEquals(1, state.worlds.getValue("blood-aura").bootCount)
        assertEquals(1, backend.freeCount(handleA))
        assertEquals(1, backend.freeCount(handleB))
        assertEquals(1, backend.freeCount(handleC))
        assertEquals(3, backend.freeCalls.size)
        assertTrue(backend.liveHandles.isEmpty())
        assertEquals(WorldLifecycleState.DISPOSED, state.lastEvent?.to)
        assertEquals(listOf("blood-aura", "aura-pulse", "aura-cinema"), events.takeLast(3).map { it.worldId })

        val eventCount = events.size
        supervisor.dispose()
        supervisor.close()
        assertEquals(eventCount, events.size)
        assertEquals(3, backend.freeCalls.size)
        assertEquals(1, backend.freeCount(handleA))
    }

    @Test
    fun dispose_makesAllMutatingCallsNoOps() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood-aura"))
        supervisor.dispose()
        val bootCount = backend.bootCalls.size
        val freeCount = backend.freeCalls.size
        val swapCount = supervisor.state.value.swapCount

        assertFalse(supervisor.switchWorld("aura-pulse"))
        assertFalse(supervisor.switchWorld("blood-aura"))
        assertFalse(supervisor.suspendActiveWorld())
        assertFalse(supervisor.unloadWorld("blood-aura"))
        assertFalse(supervisor.isWarm("blood-aura"))
        assertTrue(supervisor.enforceMemoryBudget().isEmpty())

        val frame = supervisor.stepFrame()
        assertFalse(frame.ok)
        assertNull(frame.worldId)
        assertNull(frame.activeWorldId)
        assertNull(frame.fault)

        assertEquals(bootCount, backend.bootCalls.size)
        assertEquals(freeCount, backend.freeCalls.size)
        assertEquals(swapCount, supervisor.state.value.swapCount)
        assertNull(supervisor.state.value.activeWorldId)
    }

    @Test
    fun dispose_stillFreesOtherHandlesWhenFreeThrows() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handleA = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-pulse"))
        val handleB = supervisor.state.value.activeHandle!!
        backend.freeFailures.add(handleA)

        supervisor.dispose()

        val state = supervisor.state.value
        assertTrue(supervisor.isDisposed)
        assertEquals(1, backend.freeCount(handleA))
        assertEquals(1, backend.freeCount(handleB))
        assertEquals(2, backend.freeCalls.size)
        assertNull(state.activeWorldId)
        assertTrue(state.warmWorldIds.isEmpty())
        for (slot in state.worlds.values) {
            assertEquals(WorldLifecycleState.DISPOSED, slot.lifecycle)
            assertNull(slot.handle)
        }
        assertEquals(0, state.totalMemoryPages)
    }

    @Test
    fun faultWithThrowingFree_stillFaultsFreesAndFallsBack() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.stepFailures["aura-cinema"] = IllegalStateException("trap")
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("aura-cinema"))
        val handle = supervisor.state.value.activeHandle!!
        backend.freeFailures.add(handle)

        val result = supervisor.stepFrame()

        assertFalse(result.ok)
        assertEquals("blood_aura_stage", result.activeWorldId)
        val state = supervisor.state.value
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("aura-cinema").lifecycle)
        assertNull(state.worlds.getValue("aura-cinema").handle)
        assertEquals(1, backend.freeCount(handle))
        assertEquals(1, state.faultCount)
        assertEquals(1, state.fallbackCount)
        assertTrue(result.fault != null)
    }

    // -------------------------------------------------------------------------
    // Unload API
    // -------------------------------------------------------------------------

    @Test
    fun unloadWorld_activeFreesHandleAndMarksUnloaded() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handle = supervisor.state.value.activeHandle!!

        assertTrue(supervisor.unloadWorld("blood-aura"))

        var state = supervisor.state.value
        assertNull(state.activeWorldId)
        val slot = state.worlds.getValue("blood-aura")
        assertEquals(WorldLifecycleState.UNLOADED, slot.lifecycle)
        assertNull(slot.handle)
        assertEquals(0, slot.memoryPages)
        assertEquals(1, slot.bootCount)
        assertEquals(1, backend.freeCount(handle))
        assertTrue(backend.liveHandles.isEmpty())
        assertEquals(WorldLifecycleState.UNLOADED, state.lastEvent?.to)
        assertEquals("unload", state.lastEvent?.detail)
        assertFalse(supervisor.unloadWorld("blood-aura"))

        // Stepping with no active world stays guarded; switching reloops a fresh handle.
        assertFalse(supervisor.stepFrame().ok)
        assertTrue(supervisor.switchWorld("blood-aura"))
        state = supervisor.state.value
        assertEquals(2, state.worlds.getValue("blood-aura").bootCount)
        assertTrue(state.activeHandle!! != handle)
        assertEquals(2, backend.bootCalls.size)
    }

    @Test
    fun unloadWorld_warmFreesHandleAndRemovesFromWarmPool() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("blood-aura"))
        val handleA = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-pulse"))
        assertEquals(listOf("blood-aura"), supervisor.state.value.warmWorldIds)

        assertTrue(supervisor.unloadWorld("blood-aura"))

        val state = supervisor.state.value
        assertEquals("aura-pulse", state.activeWorldId)
        assertTrue(state.warmWorldIds.isEmpty())
        assertFalse(supervisor.isWarm("blood-aura"))
        assertEquals(WorldLifecycleState.UNLOADED, state.worlds.getValue("blood-aura").lifecycle)
        assertNull(state.worlds.getValue("blood-aura").handle)
        assertEquals(1, backend.freeCount(handleA))
        assertEquals(1, state.evictionCount)
        assertEquals(0, state.faultCount)
    }

    @Test
    fun unloadWorld_faultedClearsCrashWithoutExtraFree() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.bootFailures["broken"] = IllegalStateException("boot trap")
        val supervisor = supervisorFor(backend, clock)

        assertFalse(supervisor.switchWorld("broken"))
        assertEquals(WorldLifecycleState.FAULTED, supervisor.state.value.worlds.getValue("broken").lifecycle)
        val faultTimestamp = supervisor.state.value.lastFault?.timestampMillis
        assertNotNull(faultTimestamp)

        assertTrue(supervisor.unloadWorld("broken"))

        val state = supervisor.state.value
        val slot = state.worlds.getValue("broken")
        assertEquals(WorldLifecycleState.UNLOADED, slot.lifecycle)
        assertNull(slot.crash)
        assertNull(slot.handle)
        assertTrue(backend.freeCalls.isEmpty())
        assertEquals(1, state.faultCount)
        assertEquals("blood_aura_stage", state.activeWorldId)
        assertEquals(faultTimestamp, state.lastFault?.timestampMillis)
        assertFalse(supervisor.unloadWorld("broken"))
        assertFalse(supervisor.unloadWorld("never-seen"))
    }

    // -------------------------------------------------------------------------
    // Listeners, events, and StateFlow
    // -------------------------------------------------------------------------

    @Test
    fun lifecycleListeners_receiveOrderedEventsAndSeeUpdatedState() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        val events = mutableListOf<WorldLifecycleEvent>()
        var everyCallbackSawLastEvent = true
        var everyCallbackSawSlotLifecycle = true
        supervisor.addLifecycleListener(BloodXrLifecycleListener { event ->
            events.add(event)
            if (supervisor.state.value.lastEvent != event) everyCallbackSawLastEvent = false
            val slot = supervisor.state.value.worlds[event.worldId]
            if (slot == null || slot.lifecycle != event.to) everyCallbackSawSlotLifecycle = false
        })

        assertTrue(supervisor.switchWorld("blood-aura"))
        assertTrue(supervisor.switchWorld("aura-pulse"))
        assertTrue(supervisor.switchWorld("blood-aura"))

        assertEquals(
            listOf(
                Triple("blood-aura", WorldLifecycleState.UNLOADED, WorldLifecycleState.LOADING),
                Triple("blood-aura", WorldLifecycleState.LOADING, WorldLifecycleState.ACTIVE),
                Triple("blood-aura", WorldLifecycleState.ACTIVE, WorldLifecycleState.SUSPENDED),
                Triple("aura-pulse", WorldLifecycleState.UNLOADED, WorldLifecycleState.LOADING),
                Triple("aura-pulse", WorldLifecycleState.LOADING, WorldLifecycleState.ACTIVE),
                Triple("aura-pulse", WorldLifecycleState.ACTIVE, WorldLifecycleState.SUSPENDED),
                Triple("blood-aura", WorldLifecycleState.SUSPENDED, WorldLifecycleState.ACTIVE),
            ),
            events.map { Triple(it.worldId, it.from, it.to) },
        )
        assertEquals((1L..7L).toList(), events.map { it.sequence })
        assertTrue(events.all { it.timestampMillis == clock.millis })
        assertEquals(events.last(), supervisor.state.value.lastEvent)
        assertTrue(everyCallbackSawLastEvent)
        assertTrue(everyCallbackSawSlotLifecycle)
    }

    @Test
    fun lifecycleListeners_exceptionsAreIsolatedAndRemovalWorks() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        val goodEvents = mutableListOf<WorldLifecycleEvent>()
        var badCalls = 0
        val badListener = BloodXrLifecycleListener {
            badCalls += 1
            throw IllegalStateException("listener bug")
        }
        val goodListener = BloodXrLifecycleListener { goodEvents.add(it) }
        supervisor.addLifecycleListener(badListener)
        supervisor.addLifecycleListener(goodListener)
        supervisor.addLifecycleListener(goodListener) // duplicate registration ignored

        assertTrue(supervisor.switchWorld("blood-aura"))
        assertEquals("blood-aura", supervisor.state.value.activeWorldId)
        assertEquals(2, badCalls)
        assertEquals(2, goodEvents.size)

        supervisor.removeLifecycleListener(goodListener)
        supervisor.removeLifecycleListener(badListener)
        assertTrue(supervisor.switchWorld("aura-pulse"))
        assertEquals("aura-pulse", supervisor.state.value.activeWorldId)
        assertEquals(2, badCalls)
        assertEquals(2, goodEvents.size)
    }

    @Test
    fun onLifecycleEvent_returnsRemovableRegistration() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        val events = mutableListOf<WorldLifecycleEvent>()

        val registration = supervisor.onLifecycleEvent { events.add(it) }
        assertTrue(supervisor.switchWorld("blood-aura"))
        assertEquals(2, events.size)

        supervisor.removeLifecycleListener(registration)
        assertTrue(supervisor.switchWorld("aura-pulse"))
        assertEquals(2, events.size)
        assertTrue(supervisor.state.value.lastEvent!!.sequence > events.last().sequence)
    }

    @Test
    fun stateFlow_exposesUpdatedSupervisorState() = runBlocking {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        val flow: StateFlow<WorldSupervisorState> = supervisor.state

        assertNull(flow.value.activeWorldId)
        assertTrue(supervisor.switchWorld("aura-pulse"))
        val observed = flow.first { it.activeWorldId == "aura-pulse" }
        assertEquals("aura-pulse", observed.activeWorld?.worldId)
        assertEquals(WorldLifecycleState.ACTIVE, observed.activeWorld?.lifecycle)
        assertEquals(1, observed.swapCount)

        backend.stepFailures["aura-pulse"] = IllegalStateException("trap")
        supervisor.stepFrame()
        val afterFault = flow.first { it.activeWorldId == "blood_aura_stage" }
        assertEquals(WorldFaultReason.WASM_TRAP, afterFault.lastFault?.reason)
        assertEquals(1, afterFault.faultCount)
    }

    @Test
    fun stateFlow_emitsInitialAndTransitionStates() = runBlocking {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        val seen = mutableListOf<WorldSupervisorState>()
        val job = launch(Dispatchers.Unconfined) {
            supervisor.state.collect { seen.add(it) }
        }
        assertTrue(supervisor.switchWorld("blood-aura"))
        job.cancel()

        assertTrue(seen.size >= 4)
        assertNull(seen.first().activeWorldId)
        assertTrue(seen.first().worlds.isEmpty())
        val loadingIndex = seen.indexOfFirst { it.worlds["blood-aura"]?.lifecycle == WorldLifecycleState.LOADING }
        val activeIndex = seen.indexOfFirst {
            it.activeWorldId == "blood-aura" && it.worlds["blood-aura"]?.lifecycle == WorldLifecycleState.ACTIVE
        }
        assertTrue(loadingIndex > 0)
        assertTrue(activeIndex > loadingIndex)
        assertEquals(1, seen.last().swapCount)
        assertEquals("blood-aura", seen.last().activeWorldId)
    }

    // -------------------------------------------------------------------------
    // Diagnostics, retries, and counters
    // -------------------------------------------------------------------------

    @Test
    fun faultDiagnostics_captureTimestampMessageAndHandle() {
        val clock = FakeClock(nanos = 1_000_000_000L, millis = 1_700_000_123_456L)
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)
        val events = collectEvents(supervisor)

        assertTrue(supervisor.switchWorld("aura-cinema"))
        val handle = supervisor.state.value.activeHandle!!
        clock.advanceMillis(500)
        backend.stepFailures["aura-cinema"] = IllegalStateException("native trap at 0x40")

        val result = supervisor.stepFrame()

        val diagnostics = result.fault!!
        assertEquals("aura-cinema", diagnostics.worldId)
        assertEquals(WorldFaultReason.WASM_TRAP, diagnostics.reason)
        assertTrue(diagnostics.message.contains("IllegalStateException"))
        assertTrue(diagnostics.message.contains("native trap at 0x40"))
        assertEquals(1_700_000_123_956L, diagnostics.timestampMillis)
        assertEquals(handle, diagnostics.faultedHandle)
        assertEquals(0f, diagnostics.frameMillis, 0f)
        assertEquals(1, diagnostics.consecutiveSlowFrames)

        val state = supervisor.state.value
        assertSame(diagnostics, state.lastFault)
        assertSame(diagnostics, state.worlds.getValue("aura-cinema").crash)
        assertEquals(diagnostics.timestampMillis, state.worlds.getValue("aura-cinema").lastFaultAtMillis)
        val faultEvent = events.first {
            it.worldId == "aura-cinema" && it.to == WorldLifecycleState.FAULTED
        }
        assertEquals(WorldFaultReason.WASM_TRAP.name, faultEvent.detail)
        assertSame(diagnostics, faultEvent.fault)
        assertSame(diagnostics, state.worlds.getValue("aura-cinema").crash)
        assertEquals("blood_aura_stage", state.lastEvent?.worldId)
        assertEquals(WorldLifecycleState.ACTIVE, state.lastEvent?.to)
    }

    @Test
    fun multipleFaults_accumulateCountersAndTrackLatestFault() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("aura-pulse"))
        val pulseHandle = supervisor.state.value.activeHandle!!
        backend.stepFailures["aura-pulse"] = IllegalStateException("first")
        val first = supervisor.stepFrame()
        val stageHandle = supervisor.state.value.activeHandle!!
        assertFalse(first.ok)
        assertEquals("blood_aura_stage", supervisor.state.value.activeWorldId)
        assertEquals(1, supervisor.state.value.faultCount)
        assertEquals(1, supervisor.state.value.fallbackCount)
        assertEquals("aura-pulse", supervisor.state.value.lastFault?.worldId)

        backend.stepFailures["blood_aura_stage"] = IllegalStateException("second")
        val second = supervisor.stepFrame()

        val state = supervisor.state.value
        assertFalse(second.ok)
        assertEquals("blood_aura_stage", second.worldId)
        assertNull(second.activeWorldId)
        assertEquals(2, state.faultCount)
        assertEquals(1, state.fallbackCount)
        assertEquals("blood_aura_stage", state.lastFault?.worldId)
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("aura-pulse").lifecycle)
        assertEquals(WorldLifecycleState.FAULTED, state.worlds.getValue("blood_aura_stage").lifecycle)
        assertEquals(1, backend.freeCount(pulseHandle))
        assertEquals(1, backend.freeCount(stageHandle))
        assertTrue(backend.liveHandles.isEmpty())

        supervisor.dispose()
        assertEquals(1, backend.freeCount(pulseHandle))
        assertEquals(1, backend.freeCount(stageHandle))
        assertEquals(2, backend.freeCalls.size)
    }

    @Test
    fun faultedWorld_canBeRetriedAfterBackendRecovers() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.bootFailures["aura-pulse"] = IllegalStateException("transient boot trap")
        val supervisor = supervisorFor(backend, clock)

        assertFalse(supervisor.switchWorld("aura-pulse"))
        assertEquals(WorldLifecycleState.FAULTED, supervisor.state.value.worlds.getValue("aura-pulse").lifecycle)
        assertEquals("blood_aura_stage", supervisor.state.value.activeWorldId)
        assertEquals(1, supervisor.state.value.faultCount)

        backend.bootFailures.remove("aura-pulse")
        assertTrue(supervisor.switchWorld("aura-pulse"))

        val state = supervisor.state.value
        val pulse = state.worlds.getValue("aura-pulse")
        assertEquals("aura-pulse", state.activeWorldId)
        assertEquals(WorldLifecycleState.ACTIVE, pulse.lifecycle)
        assertNull(pulse.crash)
        assertEquals(1, pulse.bootCount)
        assertNotNull(pulse.handle)
        assertEquals(2, backend.bootsFor("aura-pulse"))
        assertEquals(1, state.faultCount) // historical fault retained
        assertEquals(listOf("blood_aura_stage"), state.warmWorldIds)
        assertTrue(backend.liveHandles.contains(pulse.handle!!))
    }

    @Test
    fun warmSlots_retainIndependentSnapshotsPerWorld() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        backend.stateByWorld["aura-pulse"] = snapshot(10, 0.2f, 1f)
        backend.stateByWorld["aura-cinema"] = snapshot(20, 0.7f, -3f)
        backend.stateByWorld["blood_aura_stage"] = snapshot(30, 0.1f, 0f)
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("aura-pulse"))
        val pulseHandle = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("aura-cinema"))
        val cinemaHandle = supervisor.state.value.activeHandle!!
        assertTrue(supervisor.switchWorld("blood_aura_stage"))
        val stageHandle = supervisor.state.value.activeHandle!!

        val state = supervisor.state.value
        assertEquals(snapshot(10, 0.2f, 1f), state.worlds.getValue("aura-pulse").savedState)
        assertEquals(snapshot(20, 0.7f, -3f), state.worlds.getValue("aura-cinema").savedState)
        assertEquals(
            listOf("aura-pulse", "aura-cinema"),
            state.warmWorldIds,
        )
        assertEquals(3, state.worlds.values.count { it.lifecycle == WorldLifecycleState.ACTIVE || it.lifecycle == WorldLifecycleState.SUSPENDED })

        assertTrue(supervisor.switchWorld("aura-cinema"))
        assertEquals(listOf(cinemaHandle to snapshot(20, 0.7f, -3f)), backend.restoreCalls.takeLast(1))
        assertEquals("aura-cinema", supervisor.state.value.activeWorldId)
        assertEquals(cinemaHandle, supervisor.state.value.activeHandle)
        assertEquals(listOf("aura-pulse", "blood_aura_stage"), supervisor.state.value.warmWorldIds)
        assertEquals(stageHandle, supervisor.state.value.worlds.getValue("blood_aura_stage").handle)
        assertEquals(pulseHandle, supervisor.state.value.worlds.getValue("aura-pulse").handle)
    }

    @Test
    fun warmParksState_whenSwitchingToFreshWorld() {
        val clock = FakeClock()
        val backend = FakeBackend(clock)
        val pulseSnapshot = snapshot(88, 0.45f, 2.2f)
        backend.stateByWorld["aura-pulse"] = pulseSnapshot
        val supervisor = supervisorFor(backend, clock)

        assertTrue(supervisor.switchWorld("aura-pulse"))
        assertTrue(supervisor.switchWorld("blood-hunt"))

        val pulse = supervisor.state.value.worlds.getValue("aura-pulse")
        assertEquals(WorldLifecycleState.SUSPENDED, pulse.lifecycle)
        assertEquals(pulseSnapshot, pulse.savedState)
        assertEquals(0.45f, pulse.savedState!!.dimLevel, 0f)
        assertEquals(listOf(88, 89), pulse.savedState!!.customStateWords)
        assertEquals(listOf(2.2f, 2f, 3f), pulse.savedState!!.cameraPosition)
        assertEquals(listOf(0f, 0f, 0f, 1f), pulse.savedState!!.cameraOrientation)
        assertEquals(listOf("aura-pulse"), supervisor.state.value.warmWorldIds)
    }
}
