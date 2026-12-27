package com.bloodaura.workspace

import com.bloodaura.core.hardware.DimmerSource
import com.bloodaura.core.hardware.ElectrochromicDimmerController
import com.bloodaura.core.protocol.AuraMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ElectrochromicDimmerControllerTest {

    @Test
    fun initialState_defaultsToCommandCenterLevel() {
        val controller = ElectrochromicDimmerController()
        val state = controller.state.value
        assertEquals(2, state.level)
        assertFalse(state.auto)
        assertEquals(DimmerSource.MANUAL, state.source)
        assertEquals("Command Center", state.label)
        assertEquals(0, state.minLevel)
        assertEquals(5, state.maxLevel)
        assertTrue(state.canIncrease)
        assertTrue(state.canDecrease)
        assertEquals(6, ElectrochromicDimmerController.LEVEL_LABELS.size)
    }

    @Test
    fun setLevel_clampsToZeroThroughFiveAndReportsApplications() {
        val applied = mutableListOf<Int>()
        val controller = ElectrochromicDimmerController(onLevelApplied = { applied += it })
        assertEquals(4, controller.setLevel(4))
        assertEquals("Gaming", controller.state.value.label)
        assertEquals(0, controller.setLevel(-3))
        assertEquals("Clear Passthrough", controller.state.value.label)
        assertEquals(5, controller.setLevel(42))
        assertEquals("Cinema Blackout", controller.state.value.label)
        assertFalse(controller.state.value.canIncrease)
        assertTrue(controller.state.value.canDecrease)
        assertEquals(listOf(4, 0, 5), applied)
        assertFalse(controller.state.value.auto)
        assertEquals(DimmerSource.MANUAL, controller.state.value.source)
    }

    @Test
    fun autoMode_followsAmbientLuxCurve() {
        val controller = ElectrochromicDimmerController()
        assertEquals(0, controller.setAuto(true, 10f))
        assertTrue(controller.state.value.auto)
        assertEquals(DimmerSource.AUTO, controller.state.value.source)
        assertEquals("Clear Passthrough", controller.state.value.label)

        assertEquals(2, controller.onAmbientLuxChanged(200f))
        assertEquals(2, controller.level)
        assertEquals(3, controller.onAmbientLuxChanged(1_000f))
        assertEquals(4, controller.onAmbientLuxChanged(5_000f))
        assertEquals(5, controller.onAmbientLuxChanged(30_000f))
        assertEquals(1, controller.onAmbientLuxChanged(100f))
        assertEquals(0, controller.onAmbientLuxChanged(5f))
        assertEquals(0, controller.state.value.recommendedAutoLevel)
        assertTrue(controller.state.value.auto)
    }

    @Test
    fun manualMode_tracksAmbientWithoutChangingLevel() {
        val applied = mutableListOf<Int>()
        val controller = ElectrochromicDimmerController(onLevelApplied = { applied += it })
        controller.setLevel(3)
        applied.clear()
        val result = controller.onAmbientLuxChanged(10_000f)
        assertEquals(3, result)
        assertEquals(3, controller.level)
        assertFalse(controller.state.value.auto)
        assertEquals(4, controller.state.value.recommendedAutoLevel)
        assertEquals(10_000f, controller.state.value.ambientLux!!, 0.01f)
        // Changing auto to false keeps the current level and does not re-apply.
        assertEquals(3, controller.setAuto(false))
        assertFalse(controller.state.value.auto)
        assertTrue(applied.isEmpty())

        // Enabling auto now uses the last known ambient reading (10,000 lux -> level 4).
        assertEquals(4, controller.setAuto(true))
        assertTrue(controller.state.value.auto)
        assertEquals(4, controller.level)
        assertEquals(listOf(4), applied)
    }

    @Test
    fun autoModeWithoutLux_usesLastRecommendedLevel() {
        val controller = ElectrochromicDimmerController(initialLevel = 2)
        val level = controller.setAuto(true)
        assertEquals(2, level)
        assertTrue(controller.state.value.auto)
    }

    @Test
    fun applyModePreset_mapsAllFiveExperienceModes() {
        val controller = ElectrochromicDimmerController()
        val expected = mapOf(
            AuraMode.COMMAND_CENTER to 2,
            AuraMode.IMAX_CINEMA to 5,
            AuraMode.HYPER_GAMING to 4,
            AuraMode.FOCUS_POD to 3,
            AuraMode.SPATIAL_PARTY to 1,
        )
        assertEquals(
            listOf("command_center", "imax_cinema", "hyper_gaming", "focus_pod", "spatial_party"),
            AuraMode.entries.map { it.wire },
        )
        for (mode in AuraMode.entries) {
            val level = controller.applyModePreset(mode)
            assertEquals(expected.getValue(mode), level)
            assertEquals(mode.defaultDimming, level)
            assertEquals(DimmerSource.MODE_PRESET, controller.state.value.source)
            assertFalse(controller.state.value.auto)
        }
        assertEquals(5, controller.applyModePreset(AuraMode.IMAX_CINEMA))
        assertEquals("Cinema Blackout", controller.state.value.label)
    }

    @Test
    fun applyModePreset_leavesAutoMode() {
        val controller = ElectrochromicDimmerController()
        controller.setAuto(true, 50_000f)
        assertTrue(controller.state.value.auto)
        val level = controller.applyModePreset(AuraMode.FOCUS_POD)
        assertEquals(3, level)
        assertFalse(controller.state.value.auto)
        assertEquals(DimmerSource.MODE_PRESET, controller.state.value.source)
    }

    @Test
    fun levelForLux_boundaries() {
        assertEquals(0, ElectrochromicDimmerController.levelForLux(Float.NaN))
        assertEquals(0, ElectrochromicDimmerController.levelForLux(-5f))
        assertEquals(0, ElectrochromicDimmerController.levelForLux(0f))
        assertEquals(0, ElectrochromicDimmerController.levelForLux(24.9f))
        assertEquals(1, ElectrochromicDimmerController.levelForLux(25f))
        assertEquals(1, ElectrochromicDimmerController.levelForLux(149.9f))
        assertEquals(2, ElectrochromicDimmerController.levelForLux(150f))
        assertEquals(2, ElectrochromicDimmerController.levelForLux(799f))
        assertEquals(3, ElectrochromicDimmerController.levelForLux(800f))
        assertEquals(3, ElectrochromicDimmerController.levelForLux(3_999f))
        assertEquals(4, ElectrochromicDimmerController.levelForLux(4_000f))
        assertEquals(4, ElectrochromicDimmerController.levelForLux(14_999f))
        assertEquals(5, ElectrochromicDimmerController.levelForLux(15_000f))
        assertEquals(5, ElectrochromicDimmerController.levelForLux(120_000f))
    }

    @Test
    fun restoreAndReset_restoreHardwareState() {
        val controller = ElectrochromicDimmerController()
        controller.restore(level = 1, auto = true, ambientLux = 10_000f)
        assertEquals(1, controller.level)
        assertTrue(controller.state.value.auto)
        assertEquals(DimmerSource.AUTO, controller.state.value.source)
        assertEquals(4, controller.state.value.recommendedAutoLevel)

        controller.restore(level = 99, auto = false, ambientLux = null)
        assertEquals(5, controller.level)
        assertFalse(controller.state.value.auto)

        controller.reset()
        assertEquals(2, controller.level)
        assertFalse(controller.state.value.auto)
        assertEquals(DimmerSource.MANUAL, controller.state.value.source)
    }
}
