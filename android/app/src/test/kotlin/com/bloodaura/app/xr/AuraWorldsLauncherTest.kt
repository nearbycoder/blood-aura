package com.bloodaura.app.xr

import com.bloodaura.bloodxr.catalog.BloodXrWorldCatalog
import com.bloodaura.bloodxr.materials.AdditiveMaterialCompiler
import com.bloodaura.bloodxr.materials.AdditiveMaterialPreset
import com.bloodaura.bloodxr.materials.MaterialColorSpace
import com.bloodaura.bloodxr.runtime.BloodXrRuntimeAbi
import com.bloodaura.bloodxr.runtime.BloodXrRuntimeBackend
import com.bloodaura.bloodxr.runtime.WasmExecutionGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuraWorldsLauncherTest {

    private val expectedIds = listOf(
        "blood_aura_stage",
        "aura_pulse",
        "aura_cinema",
        "aura_zen",
        "aura_solar",
        "aura_beats",
        "aura_whiteboard",
        "aura_tabletop",
        "aura_cyberdeck",
        "aura_earth",
        "aura_synth",
        "aura_studio3d",
    )

    private val expectedHz = mapOf(
        "blood_aura_stage" to 120,
        "aura_pulse" to 120,
        "aura_cinema" to 90,
        "aura_zen" to 90,
        "aura_solar" to 120,
        "aura_beats" to 120,
        "aura_whiteboard" to 120,
        "aura_tabletop" to 90,
        "aura_cyberdeck" to 120,
        "aura_earth" to 90,
        "aura_synth" to 120,
        "aura_studio3d" to 120,
    )

    @Test
    fun listBuiltInWorlds_exposesTwelveCanonicalWorlds() {
        val launcher = AuraWorldsLauncher()
        val worlds = launcher.listBuiltInWorlds()
        assertEquals(BloodXrWorldCatalog.BUILT_IN_WORLD_COUNT, worlds.size)
        assertEquals(12, worlds.size)
        assertEquals(expectedIds, worlds.map { it.id })
        assertTrue(worlds.all { it.isBuiltIn })
        assertTrue(worlds.all { it.abiVersion == BloodXrWorldCatalog.ABI_VERSION })
    }

    @Test
    fun allBuiltInWorlds_resolveByExactIdAndWasmFile() {
        val launcher = AuraWorldsLauncher()
        for (entry in launcher.listBuiltInWorlds()) {
            val byId = launcher.resolveByVoiceQuery(entry.id)
            assertNotNull("Failed to resolve id ${entry.id}", byId)
            assertEquals(entry.id, byId!!.id)
            assertEquals(entry.title, byId.title)

            val byUpper = launcher.resolveByVoiceQuery(entry.id.uppercase())
            assertNotNull("Failed to resolve upper-case id ${entry.id}", byUpper)
            assertEquals(entry.id, byUpper!!.id)

            val byWasm = launcher.resolveByVoiceQuery(entry.wasmFileName)
            assertNotNull("Failed to resolve wasm ${entry.wasmFileName}", byWasm)
            assertEquals(entry.id, byWasm!!.id)
        }
    }

    @Test
    fun naturalVoiceAliases_resolveToExpectedBuiltInWorlds() {
        val launcher = AuraWorldsLauncher()
        val aliases = linkedMapOf(
            "solar system" to "aura_solar",
            "zen garden" to "aura_zen",
            "chess" to "aura_tabletop",
            "beat grid" to "aura_beats",
            "cyber deck" to "aura_cyberdeck",
            "whiteboard" to "aura_whiteboard",
            "stage" to "blood_aura_stage",
            "rail shooter" to "aura_pulse",
            "imax cinema" to "aura_cinema",
        )
        for ((alias, expectedId) in aliases) {
            val resolved = launcher.resolveByVoiceQuery(alias)
            assertNotNull("Alias '$alias' did not resolve", resolved)
            assertEquals("Alias '$alias' resolved to wrong world", expectedId, resolved!!.id)
        }
    }

    @Test
    fun blankAndUnknownVoiceQueries_returnNullWithoutChangingState() {
        val launcher = AuraWorldsLauncher()
        assertNull(launcher.resolveByVoiceQuery(""))
        assertNull(launcher.resolveByVoiceQuery("   "))
        assertNull(launcher.resolveByVoiceQuery("nonexistent_quantum_world"))

        assertEquals(WorldLaunchStatus.IDLE, launcher.state.value.status)
        assertNull(launcher.state.value.activeWorldId)
        assertNull(launcher.activeExecutionGuard())
        assertNull(launcher.activeGuardSnapshot())
    }

    @Test
    fun launchWorld_updatesUiStateAndPrepares120HzGuardBudget() {
        val launcher = AuraWorldsLauncher()
        val state = launcher.launchWorld("solar system")
        assertEquals("aura_solar", state.activeWorldId)
        assertEquals("Aura Solar", state.displayName)
        assertEquals(120, state.targetHz)
        assertEquals(0.40f, state.recommendedDimming, 0f)
        assertEquals(WorldLaunchStatus.ACTIVE, state.status)
        assertEquals(0, state.warmWorldCount)
        assertTrue(state.isActive)
        assertEquals(state, launcher.state.value)

        val guard = launcher.activeExecutionGuard()
        assertNotNull(guard)
        assertEquals(120, guard!!.activeRefreshHz)
        assertEquals(120, guard.config.targetRefreshHz)
        assertEquals(5_500_000L, WasmExecutionGuard.baseFuelAllowanceForRefresh(90))
        assertFalse(guard.shouldTerminate())

        val snapshot = launcher.activeGuardSnapshot()
        assertNotNull(snapshot)
        assertTrue(snapshot!!.moduleLoaded)
        assertEquals(120, snapshot.targetRefreshHz)
        assertEquals(120, snapshot.recommendedRefreshHz)
        assertEquals(3_600_000L, snapshot.effectiveFuelAllowance)
    }

    @Test
    fun launchWorld_updatesUiStateAndPrepares90HzGuardBudget() {
        val launcher = AuraWorldsLauncher()
        val state = launcher.launchWorld("zen garden")
        assertEquals("aura_zen", state.activeWorldId)
        assertEquals("Aura Zen", state.displayName)
        assertEquals(90, state.targetHz)
        assertEquals(0.55f, state.recommendedDimming, 0f)
        assertEquals(WorldLaunchStatus.ACTIVE, state.status)

        val guard = launcher.activeExecutionGuard()!!
        assertEquals(90, guard.activeRefreshHz)
        assertEquals(4_950_000L, guard.effectiveFuelAllowance())
        assertFalse(guard.shouldTerminate())

        val snapshot = launcher.activeGuardSnapshot()!!
        assertEquals(90, snapshot.targetRefreshHz)
        assertEquals(4_950_000L, snapshot.effectiveFuelAllowance)
        assertEquals(5_500_000L, snapshot.baseFuelAllowance)
    }

    @Test
    fun everyBuiltInWorld_launchesWithItsConfiguredTargetHz() {
        val launcher = AuraWorldsLauncher()
        for (id in expectedIds) {
            val state = launcher.launchWorld(id)
            val expected = expectedHz.getValue(id)
            val entry = BloodXrWorldCatalog.findBuiltIn(id)!!
            assertEquals(id, state.activeWorldId)
            assertEquals(entry.title, state.displayName)
            assertEquals("Wrong target Hz for $id", expected, state.targetHz)
            assertEquals(entry.recommendedDimming, state.recommendedDimming, 0f)
            assertEquals(WorldLaunchStatus.ACTIVE, state.status)
            assertEquals("Wrong guard refresh tier for $id", expected, launcher.activeExecutionGuard()!!.activeRefreshHz)
            assertFalse("Guard terminated for $id", launcher.activeExecutionGuard()!!.shouldTerminate())
        }
    }

    @Test
    fun targetHzSelection_between120And90MatchesCatalogTier() {
        val launcher = AuraWorldsLauncher()
        for (id in expectedIds) {
            val hz = expectedHz.getValue(id)
            assertTrue("Only 90/120 tiers expected", hz == 90 || hz == 120)
            val guard = launcher.prepareExecutionGuard(BloodXrWorldCatalog.findBuiltIn(id)!!)
            assertEquals(hz, guard.activeRefreshHz)
            assertEquals(hz, guard.snapshot().targetRefreshHz)
            if (hz == 120) {
                assertEquals(3_600_000L, guard.effectiveFuelAllowance())
            } else {
                assertEquals(4_950_000L, guard.effectiveFuelAllowance())
            }
        }
    }

    @Test
    fun launchingSecondWorld_parksPreviousInWarmPoolAndTracksWarmCount() {
        val launcher = AuraWorldsLauncher()
        val first = launcher.launchWorld("blood_aura_stage")
        assertEquals("blood_aura_stage", first.activeWorldId)
        assertEquals(0, first.warmWorldCount)

        val second = launcher.launchWorld("chess")
        assertEquals("aura_tabletop", second.activeWorldId)
        assertEquals(90, second.targetHz)
        assertEquals(1, second.warmWorldCount)
        assertEquals(1, launcher.state.value.warmWorldCount)
        assertTrue(launcher.supervisor.isWarm("blood_aura_stage"))
        assertEquals("aura_tabletop", launcher.supervisorState().activeWorldId)
        assertEquals(listOf("blood_aura_stage"), launcher.supervisorState().warmWorldIds)
    }

    @Test
    fun launchUnknownWorld_marksNotFoundButKeepsWarmPoolVisible() {
        val launcher = AuraWorldsLauncher()
        launcher.launchWorld("stage")
        val second = launcher.launchWorld("beat grid")
        assertEquals(1, second.warmWorldCount)

        val missing = launcher.launchWorld("definitely not a real world")
        assertEquals(WorldLaunchStatus.NOT_FOUND, missing.status)
        assertNull(missing.activeWorldId)
        assertEquals("", missing.displayName)
        assertEquals(0, missing.targetHz)
        assertEquals(0f, missing.recommendedDimming, 0f)
        assertEquals(1, missing.warmWorldCount)
        assertEquals(missing, launcher.state.value)
    }

    @Test
    fun bootConfig_isCleanAndCarriesWorldCapabilitiesAndTargetHz() {
        val launcher = AuraWorldsLauncher()
        for (entry in launcher.listBuiltInWorlds()) {
            val result = launcher.buildBootConfig(entry)
            assertTrue("Boot config violations for ${entry.id}: ${result.violations}", result.isClean)
            assertEquals(BloodXrRuntimeAbi.VERSION, result.version)
            assertEquals(entry.targetHz, result.targetHz)
            assertTrue(result.wantsFlag(com.bloodaura.bloodxr.abi.BxrAbi.WANT_AR))
            assertEquals(entry.supportsVr, result.wantsFlag(com.bloodaura.bloodxr.abi.BxrAbi.WANT_VR))
            assertEquals(
                entry.supportsBareHands,
                result.wantsFlag(com.bloodaura.bloodxr.abi.BxrAbi.WANT_HANDS),
            )
        }
    }

    @Test
    fun additiveVoidGuarantee_holdsForPureTransparentVoidPreset() {
        val launcher = AuraWorldsLauncher()
        assertTrue(launcher.verifyAdditiveVoidGuarantee())

        val spec = AdditiveMaterialPreset.PURE_TRANSPARENT_VOID.spec
        assertTrue(AdditiveMaterialCompiler.isPureTransparentVoid(spec))
        assertEquals(0f, AdditiveMaterialCompiler.relativeLuminance(spec.baseColorRgb, MaterialColorSpace.LINEAR), 0f)
        assertEquals(0f, AdditiveMaterialCompiler.relativeLuminance(spec.emissiveRgb, MaterialColorSpace.SRGB), 0f)
        assertEquals(0f, AdditiveMaterialCompiler.luminanceToNits(spec.baseColorRgb), 0f)

        for (level in 0..5) {
            val packed = AdditiveMaterialCompiler.compile(spec, level, arAdditiveMode = true)
            assertEquals(AdditiveMaterialCompiler.FLOATS_PER_MATERIAL, packed.size)
            assertTrue("Non-zero void float at dim $level", packed.all { it == 0f })
        }
    }

    @Test
    fun failingBackend_marksWorldFaulted() {
        val failingBackend = object : BloodXrRuntimeBackend {
            override fun boot(worldId: String, configWords: IntArray): Long = 0L
            override fun stepFrame(handle: Long, frameTimeMillis: Float): Int =
                BloodXrRuntimeBackend.FRAME_OK
            override fun free(handle: Long) = Unit
        }
        val launcher = AuraWorldsLauncher(backend = failingBackend)
        val state = launcher.launchWorld("aura_pulse")
        assertEquals(WorldLaunchStatus.FAULTED, state.status)
        assertFalse(state.isActive)
        assertTrue(launcher.supervisorState().faultCount >= 1)
    }
}
