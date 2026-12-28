package com.bloodaura.app

import com.bloodaura.core.hardware.PowerProfile
import com.bloodaura.core.optics.AmbientLuxMode
import com.bloodaura.core.protocol.AuraMode
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuraSubsystemRegistryTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun initializesAllTwelveSubsystemsCleanly() {
        val registry = AuraSubsystemRegistry()
        val health = registry.health.value

        assertEquals("1.0.0", health.version)
        assertEquals(12, health.totalSubsystems)
        assertEquals(12, health.readySubsystems)
        assertTrue(health.allReady)
        assertEquals(12, health.descriptors.size)
        assertEquals(12, health.descriptors.map { it.id }.toSet().size)
        assertTrue(health.descriptors.all { it.ready && it.module.startsWith(":") && it.category.isNotBlank() })
    }

    @Test
    fun reportsBuiltInWorldsAndPronunciationTerms() {
        val registry = AuraSubsystemRegistry()
        val health = registry.health.value

        assertEquals(12, health.builtInWorldCount)
        assertEquals(12, registry.worldCatalog.builtIns().size)
        assertTrue("Expected at least 90 built-in terms", health.pronunciationTermCount >= 90)
        assertEquals(registry.pronunciationLexicon.builtInCount, health.pronunciationTermCount)
    }

    @Test
    fun exposesRealSubsystemInstances() {
        val registry = AuraSubsystemRegistry()

        assertNotNull(registry.dimmerEngine.currentState)
        assertNotNull(registry.calibrationWizard.state.value)
        assertNotNull(registry.powerGovernor.state.value)
        assertNotNull(registry.privacyShield.state.value)
        assertNotNull(registry.travelStabilizer.state.value)
        assertNotNull(registry.tilingWindowManager.state.value)
        assertTrue(registry.templateLibrary.size() > 0)
        assertTrue(registry.offlineNluEngine.isFullyOffline)
        assertTrue(registry.voiceLatencyProfiler.snapshot.value.windowLimit > 0)
        assertNotNull(registry.worldCatalog.builtIns().firstOrNull())
        assertTrue(registry.pronunciationLexicon.builtInCount >= 90)
        assertNotNull(registry.quotaGovernor.state.value)
    }

    @Test
    fun lookupDescriptorFindsKnownAndRejectsUnknownIds() {
        val registry = AuraSubsystemRegistry()

        val dimmer = registry.lookupDescriptor("ambient_lux_dimmer")
        assertNotNull(dimmer)
        assertEquals(":core-xr", dimmer!!.module)
        assertEquals("optics", dimmer.category)
        assertTrue(dimmer.ready)

        val governor = registry.lookupDescriptor("openai_quota_governor")
        assertNotNull(governor)
        assertEquals(":feature-openai", governor!!.module)
        assertTrue(governor.ready)

        assertNull(registry.lookupDescriptor("does_not_exist"))
    }

    @Test
    fun listByCategoryFiltersDescriptors() {
        val registry = AuraSubsystemRegistry()

        val optics = registry.listByCategory("optics")
        assertEquals(
            setOf("ambient_lux_dimmer", "optical_calibration_wizard"),
            optics.map { it.id }.toSet(),
        )

        val workspace = registry.listByCategory("workspace")
        assertEquals(
            setOf("spatial_tiling_window_manager", "workspace_template_library"),
            workspace.map { it.id }.toSet(),
        )

        val voice = registry.listByCategory("VOICE")
        assertEquals(
            setOf("offline_spatial_nlu_engine", "neutts_pronunciation_lexicon"),
            voice.map { it.id }.toSet(),
        )

        assertTrue(registry.listByCategory("unknown-category").isEmpty())
    }

    @Test
    fun modeSwitchesUpdateActiveModeAndPolicies() {
        val registry = AuraSubsystemRegistry()
        assertEquals(AuraMode.COMMAND_CENTER.label, registry.health.value.activeModeName)

        for (mode in AuraMode.entries) {
            val updated = registry.applySpatialMode(mode)

            assertEquals(mode.label, updated.activeModeName)
            assertEquals(mode.label, registry.health.value.activeModeName)
            assertTrue(updated.allReady)
            assertEquals(12, updated.readySubsystems)
            assertEquals(mode.label, registry.health.value.activeModeName)

            val expectedLuxMode = when {
                mode.defaultDimming <= 1 -> AmbientLuxMode.AR_WALKING_SAFE
                mode.defaultDimming <= 2 -> AmbientLuxMode.WORK_CONTRAST
                else -> AmbientLuxMode.CINEMA_IMMERSION
            }
            assertEquals(expectedLuxMode, registry.dimmerEngine.currentState.mode)

            val expectedPower = if (mode.targetRefreshHz >= 120) {
                PowerProfile.PERFORMANCE_120HZ
            } else {
                PowerProfile.BALANCED_90HZ
            }
            assertEquals(expectedPower, registry.powerGovernor.state.value.profile)
        }

        registry.applySpatialMode(AuraMode.IMAX_CINEMA)
        assertEquals("IMAX Cinema", registry.health.value.activeModeName)
        assertEquals(AmbientLuxMode.CINEMA_IMMERSION, registry.dimmerEngine.currentState.mode)
    }

    @Test
    fun healthSerializesAndRoundTripsThroughJson() {
        val registry = AuraSubsystemRegistry()
        registry.applySpatialMode(AuraMode.HYPER_GAMING)
        val original = registry.health.value

        val encoded = json.encodeToString(original)
        val decoded = json.decodeFromString<AuraSystemHealth>(encoded)

        assertEquals(original, decoded)
        assertEquals("Hyper Gaming", decoded.activeModeName)
        assertTrue(decoded.allReady)
        assertTrue(encoded.contains("ambient_lux_dimmer"))
        assertTrue(encoded.contains("openai_quota_governor"))

        val descriptor = AuraSubsystemDescriptor(
            id = "sample",
            module = ":core-xr",
            category = "optics",
            ready = false,
            summary = "Sample descriptor",
        )
        val roundTripped = json.decodeFromString<AuraSubsystemDescriptor>(
            json.encodeToString(descriptor),
        )
        assertEquals(descriptor, roundTripped)
        assertFalse(roundTripped.ready)
    }
}
