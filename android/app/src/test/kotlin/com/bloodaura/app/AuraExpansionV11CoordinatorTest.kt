package com.bloodaura.app

import com.bloodaura.bloodxr.BloodXrWorldManifestV2
import com.bloodaura.core.connectivity.MultiPuckClusterCoordinator
import com.bloodaura.core.hardware.ThermalBand
import com.bloodaura.core.perf.FramePacingAction
import com.bloodaura.core.perf.MemoryPoolKind
import com.bloodaura.core.perf.MemoryPressureTier
import com.bloodaura.core.perf.SpatialMemoryBudgetGuard
import com.bloodaura.core.perf.ZeroAllocFramePacer
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.voice.nlu.VoiceShortcutAliasStore
import com.bloodaura.workspace.multitask.SpatialWindowGroupSwitcher
import com.bloodaura.workspace.productivity.SpatialMarkdownNotesEngine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuraExpansionV11CoordinatorTest {

    @Test
    fun initialStatusReflectsWiredSubsystems() {
        val coordinator = AuraExpansionV11Coordinator()
        val status = coordinator.status.value

        assertEquals(12, status.worldCount)
        assertEquals(SpatialWindowGroupSwitcher.WORK_ROOM_ID, status.activeRoomId)
        assertEquals(MemoryPressureTier.NORMAL, status.memoryPressure)
        assertTrue(status.foveationSavingsPercent in 30f..48f)
        assertEquals(0, status.clusterHeadsetCount)
        assertEquals(
            VoiceShortcutAliasStore.DEFAULT_SEEDED_SHORTCUT_IDS.size,
            status.voiceShortcutCount,
        )
        assertTrue(status.healthy)
    }

    @Test
    fun launchWorldByVoiceDelegatesToManifestAndTracksActiveWorld() {
        val coordinator = AuraExpansionV11Coordinator()

        val cinema = coordinator.launchWorldByVoice("open the cinema")
        assertNotNull(cinema)
        assertEquals("aura-cinema", cinema?.id)
        assertEquals("aura-cinema", coordinator.activeWorldId)
        assertTrue(coordinator.memoryBudgetGuard.report.value.activeWasmWorld)

        val synth = coordinator.launchWorldByVoice("launch aura synth")
        assertNotNull(synth)
        assertEquals("aura-synth", synth?.id)
        assertEquals("aura-synth", coordinator.activeWorldId)

        // Unmatched and blank utterances leave the active world untouched.
        assertNull(coordinator.launchWorldByVoice("   "))
        assertNull(coordinator.launchWorldByVoice("quantum toaster"))
        assertEquals("aura-synth", coordinator.activeWorldId)
    }

    @Test
    fun launchWorldByVoiceHonorsInjectedResolver() {
        val coordinator = AuraExpansionV11Coordinator(
            worldResolver = { query ->
                BloodXrWorldManifestV2.byId("aura-zen")
                    ?.takeIf { query.contains("calm", ignoreCase = true) }
            },
        )

        assertNull(coordinator.launchWorldByVoice("open cinema"))
        val zen = coordinator.launchWorldByVoice("something calm")
        assertEquals("aura-zen", zen?.id)
        assertEquals("aura-zen", coordinator.activeWorldId)
    }

    @Test
    fun evaluatePerformancePostureDrivesFramePacerIntoStepDown() {
        val coordinator = AuraExpansionV11Coordinator()

        repeat(8) {
            coordinator.evaluatePerformancePosture(
                cpuNanos = 9_000_000L,
                gpuNanos = 2_000_000L,
                thermalLevel = ThermalBand.NOMINAL,
            )
        }

        assertEquals(ZeroAllocFramePacer.HZ_90, coordinator.framePacer.targetHz)
        assertEquals(FramePacingAction.STEP_DOWN_HZ, coordinator.framePacer.lastAction)
        assertEquals(8L, coordinator.framePacer.missedDeadlines)
        assertEquals(9_000_000L, coordinator.framePacer.lastCpuNanos)
        assertEquals(2_000_000L, coordinator.framePacer.lastGpuNanos)
        assertTrue(coordinator.framePacer.resolutionScale < 1f)
        assertTrue(coordinator.status.value.foveationSavingsPercent in 30f..48f)
        assertTrue(coordinator.status.value.healthy)
    }

    @Test
    fun thermalPressureIncreasesFoveationSavings() {
        val nominal = AuraExpansionV11Coordinator()
        val hot = AuraExpansionV11Coordinator()

        val nominalStatus = nominal.evaluatePerformancePosture(
            cpuNanos = 4_000_000L,
            gpuNanos = 0L,
            thermalLevel = ThermalBand.NOMINAL,
        )
        val hotStatus = hot.evaluatePerformancePosture(
            cpuNanos = 4_000_000L,
            gpuNanos = 0L,
            thermalLevel = ThermalBand.HOT,
        )

        assertTrue(nominalStatus.foveationSavingsPercent in 30f..48f)
        assertTrue(hotStatus.foveationSavingsPercent in 30f..48f)
        assertTrue(hotStatus.foveationSavingsPercent > nominalStatus.foveationSavingsPercent)
    }

    @Test
    fun hotThermalStressAppliesStagedMemoryEviction() {
        val guard = SpatialMemoryBudgetGuard(
            initialCeilingBytes = 100L * SpatialMemoryBudgetGuard.MIB,
        )
        guard.allocate(MemoryPoolKind.TEXTURE_ATLAS, 80L * SpatialMemoryBudgetGuard.MIB)
        guard.setEvictableBytes(MemoryPoolKind.TEXTURE_ATLAS, 80L * SpatialMemoryBudgetGuard.MIB)
        assertEquals(MemoryPressureTier.MODERATE, guard.report.value.pressureTier)

        val coordinator = AuraExpansionV11Coordinator(memoryBudgetGuard = guard)
        val status = coordinator.evaluatePerformancePosture(
            cpuNanos = 1_000_000L,
            gpuNanos = 1_000_000L,
            thermalLevel = ThermalBand.HOT,
        )

        assertEquals(MemoryPressureTier.NORMAL, status.memoryPressure)
        assertEquals(MemoryPressureTier.NORMAL, guard.report.value.pressureTier)
        assertTrue(guard.report.value.totalUsedBytes <= 65L * SpatialMemoryBudgetGuard.MIB)
    }

    @Test
    fun criticalMemoryPressureMarksStatusUnhealthy() {
        val guard = SpatialMemoryBudgetGuard(
            initialCeilingBytes = 100L * SpatialMemoryBudgetGuard.MIB,
        )
        // Non-evictable allocation keeps pressure critical after evaluation.
        guard.allocate(MemoryPoolKind.AI_MODEL_WEIGHTS, 96L * SpatialMemoryBudgetGuard.MIB)

        val coordinator = AuraExpansionV11Coordinator(memoryBudgetGuard = guard)
        val status = coordinator.evaluatePerformancePosture(
            cpuNanos = 1_000_000L,
            gpuNanos = 1_000_000L,
            thermalLevel = ThermalBand.NOMINAL,
        )

        assertEquals(MemoryPressureTier.CRITICAL, status.memoryPressure)
        assertFalse(status.healthy)
    }

    @Test
    fun criticalThermalBandMarksStatusUnhealthy() {
        val coordinator = AuraExpansionV11Coordinator()
        val status = coordinator.evaluatePerformancePosture(
            cpuNanos = 1_000_000L,
            gpuNanos = 1_000_000L,
            thermalLevel = ThermalBand.CRITICAL,
        )

        assertFalse(status.healthy)
        assertTrue(coordinator.status.value == status)
    }

    @Test
    fun refreshStatusTracksWindowClusterAliasAndNotesState() {
        val switcher = SpatialWindowGroupSwitcher()
        val cluster = MultiPuckClusterCoordinator(
            clusterId = "classroom-1",
            localDeviceId = "headset-1",
            nowMs = 1_000L,
        )
        cluster.registerHost(
            deviceId = "headset-1",
            displayName = "Teacher",
            lanAddress = "192.168.1.10",
            atMs = 1_000L,
        )
        cluster.registerFollower(
            deviceId = "headset-2",
            displayName = "Student",
            lanAddress = "192.168.1.11",
            atMs = 1_000L,
        )
        val aliasStore = VoiceShortcutAliasStore(
            clock = { 5_000L },
            idGenerator = { "custom1" },
        )
        aliasStore.createAlias(
            phrase = "focus workspace",
            commands = listOf(SwitchModeCommand(AuraMode.COMMAND_CENTER)),
        )
        val notes = SpatialMarkdownNotesEngine(
            clock = { 1L },
            idGenerator = { "note-1" },
        )
        notes.createNote(title = "Agenda", markdown = "# Agenda\n- [ ] task")

        val coordinator = AuraExpansionV11Coordinator(
            clusterCoordinator = cluster,
            markdownNotesEngine = notes,
            windowGroupSwitcher = switcher,
            shortcutAliasStore = aliasStore,
        )
        switcher.switchRoom(SpatialWindowGroupSwitcher.CINEMA_ROOM_ID, nowMillis = 2_000L)

        val status = coordinator.refreshStatus()

        assertEquals(SpatialWindowGroupSwitcher.CINEMA_ROOM_ID, status.activeRoomId)
        assertEquals(2, status.clusterHeadsetCount)
        assertEquals(7, status.voiceShortcutCount)
        assertEquals(1, notes.state.value.noteCount)
        assertTrue(status.healthy)
    }

    @Test
    fun exportStatusJsonRoundTripsPrettyAndCompact() {
        val coordinator = AuraExpansionV11Coordinator()
        val evaluated = coordinator.evaluatePerformancePosture(
            cpuNanos = 4_000_000L,
            gpuNanos = 0L,
            thermalLevel = ThermalBand.NOMINAL,
        )

        val pretty = coordinator.exportStatusJson(prettyPrint = true)
        val compact = coordinator.exportStatusJson(prettyPrint = false)
        assertTrue(pretty.contains("\n"))
        assertFalse(compact.contains("\n"))

        val root = Json.parseToJsonElement(compact).jsonObject
        assertEquals(12, root.getValue("worldCount").jsonPrimitive.int)
        assertEquals("work", root.getValue("activeRoomId").jsonPrimitive.content)
        assertEquals("NORMAL", root.getValue("memoryPressure").jsonPrimitive.content)
        assertTrue(root.containsKey("foveationSavingsPercent"))
        assertTrue(root.containsKey("clusterHeadsetCount"))
        assertTrue(root.containsKey("voiceShortcutCount"))
        assertTrue(root.containsKey("healthy"))

        val decoded = AuraExpansionV11Coordinator.decodeStatus(compact)
        assertEquals(evaluated, decoded)
        assertEquals(evaluated, coordinator.status.value)
    }

    @Test
    fun evaluateClampsNegativeFrameTimingsToZero() {
        val coordinator = AuraExpansionV11Coordinator()
        val status = coordinator.evaluatePerformancePosture(
            cpuNanos = -500_000L,
            gpuNanos = -1_000_000L,
            thermalLevel = ThermalBand.NOMINAL,
        )

        assertEquals(0L, coordinator.framePacer.lastCpuNanos)
        assertEquals(0L, coordinator.framePacer.lastGpuNanos)
        assertEquals(0L, coordinator.framePacer.lastFrameNanos)
        assertEquals(0L, coordinator.framePacer.missedDeadlines)
        assertTrue(status.foveationSavingsPercent > 0f)
        assertTrue(status.healthy)
    }
}
