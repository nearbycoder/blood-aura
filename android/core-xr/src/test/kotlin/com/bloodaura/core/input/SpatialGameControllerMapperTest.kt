package com.bloodaura.core.input

import com.bloodaura.core.protocol.AuraCommandCatalog
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialGameControllerMapperTest {

    private val linearConfig = SpatialStickShaperConfig(
        radialDeadzone = 0.2f,
        outerDeadzone = 1.0f,
        responseCurve = SpatialResponseCurve.LINEAR,
        exponentialExponent = 2f,
        antiDriftCenterSnap = 0f,
    )

    private fun unitConfig(
        curve: SpatialResponseCurve,
        exponent: Float = 2f,
        deadzone: Float = 0f,
        snap: Float = 0f,
    ) = SpatialStickShaperConfig(
        radialDeadzone = deadzone,
        outerDeadzone = 1f,
        responseCurve = curve,
        exponentialExponent = exponent,
        antiDriftCenterSnap = snap,
    )

    private val dimUpButtons = setOf(
        SpatialControllerButton.L1,
        SpatialControllerButton.R1,
        SpatialControllerButton.DPAD_UP,
    )
    private val dimDownButtons = setOf(
        SpatialControllerButton.L1,
        SpatialControllerButton.R1,
        SpatialControllerButton.DPAD_DOWN,
    )
    private val recenterButtons = setOf(
        SpatialControllerButton.L1,
        SpatialControllerButton.R1,
        SpatialControllerButton.OPTIONS,
    )

    // ── Family detection and shipped defaults ─────────────────────────────

    @Test
    fun detect_recognizesAllFourControllerFamiliesByProductName() {
        assertEquals(
            SpatialControllerFamily.DUALSENSE,
            SpatialControllerFamily.detect("DualSense Wireless Controller"),
        )
        assertEquals(
            SpatialControllerFamily.DUALSENSE,
            SpatialControllerFamily.detect("Sony DualShock 4"),
        )
        assertEquals(
            SpatialControllerFamily.XBOX_SERIES,
            SpatialControllerFamily.detect("Xbox Wireless Controller"),
        )
        assertEquals(
            SpatialControllerFamily.XBOX_SERIES,
            SpatialControllerFamily.detect("Xbox Series X Controller"),
        )
        assertEquals(
            SpatialControllerFamily.SWITCH_PRO,
            SpatialControllerFamily.detect("Nintendo Switch Pro Controller"),
        )
        assertEquals(
            SpatialControllerFamily.SWITCH_PRO,
            SpatialControllerFamily.detect("Pro Controller"),
        )
        assertEquals(
            SpatialControllerFamily.EIGHTBITDO,
            SpatialControllerFamily.detect("8BitDo Pro 2"),
        )
        assertEquals(
            SpatialControllerFamily.EIGHTBITDO,
            SpatialControllerFamily.detect("8BitDo Ultimate Bluetooth"),
        )
    }

    @Test
    fun detect_usesVendorIdAsFallbackAndProductNamePriority() {
        assertEquals(
            SpatialControllerFamily.DUALSENSE,
            SpatialControllerFamily.detect(vendorId = 0x054C),
        )
        assertEquals(
            SpatialControllerFamily.XBOX_SERIES,
            SpatialControllerFamily.detect(vendorId = 0x045E),
        )
        assertEquals(
            SpatialControllerFamily.SWITCH_PRO,
            SpatialControllerFamily.detect(vendorId = 0x057E),
        )
        assertEquals(
            SpatialControllerFamily.EIGHTBITDO,
            SpatialControllerFamily.detect(vendorId = 0x2DC8),
        )
        // 8BitDo often advertises Xbox/Switch vendor ids in emulation modes; the name wins.
        assertEquals(
            SpatialControllerFamily.EIGHTBITDO,
            SpatialControllerFamily.detect("8BitDo Pro 2", vendorId = 0x057E),
        )
        assertNull(SpatialControllerFamily.detect("Unknown USB Gadget", vendorId = 0x1234))
        assertNull(SpatialControllerFamily.detect())
    }

    @Test
    fun defaultProfile_isTunedPerFamilyAndShipsDefaultChords() {
        val profiles = SpatialControllerFamily.entries.map { family ->
            SpatialGameControllerMapper.defaultProfile(family, gameId = "game-${family.name.lowercase()}")
        }
        for ((index, profile) in profiles.withIndex()) {
            val family = SpatialControllerFamily.entries[index]
            assertEquals(family, profile.family)
            assertEquals("game-${family.name.lowercase()}", profile.gameId)
            assertEquals(SpatialGameControllerMapper.PROFILE_SCHEMA_VERSION, profile.schemaVersion)
            assertEquals(SpatialGameControllerMapper.DEFAULT_CHORDS, profile.chords)
            assertEquals(SpatialGameControllerMapper.defaultStickConfig(family), profile.stick)
            assertFalse(profile.invertLeftY)
            assertFalse(profile.invertRightY)
        }
        assertEquals(
            SpatialControllerFamily.entries.map { it }.toSet(),
            profiles.map { it.family }.toSet(),
        )
        // Family tunes are distinct.
        val deadzones = SpatialControllerFamily.entries.map {
            SpatialGameControllerMapper.defaultStickConfig(it).radialDeadzone
        }
        assertEquals(4, deadzones.toSet().size)
        assertEquals(
            SpatialResponseCurve.S_CURVE,
            SpatialGameControllerMapper.defaultStickConfig(SpatialControllerFamily.SWITCH_PRO).responseCurve,
        )
    }

    @Test
    fun detectProfile_returnsFallbackDualSenseProfileForUnknownHardware() {
        val profile = SpatialGameControllerMapper.detectProfile("Mystery Controller", 0x9999, "mystery")
        assertEquals(SpatialControllerFamily.DUALSENSE, profile.family)
        assertEquals("mystery", profile.gameId)
        assertEquals(
            SpatialGameControllerMapper.defaultStickConfig(SpatialControllerFamily.DUALSENSE),
            profile.stick,
        )

        val detected = SpatialGameControllerMapper.detectProfile("Nintendo Switch Pro Controller", gameId = "zelda")
        assertEquals(SpatialControllerFamily.SWITCH_PRO, detected.family)
        assertEquals("zelda", detected.gameId)
    }

    @Test
    fun defaultChords_coverRequiredOsShortcutsAndUseCanonicalNames() {
        val chords = SpatialGameControllerMapper.DEFAULT_CHORDS
        assertEquals(4, chords.size)
        assertEquals(4, chords.map { it.id }.toSet().size)
        assertTrue(chords.all { it.commandName in AuraCommandCatalog.NAMES })

        val byId = chords.associateBy { it.id }
        assertEquals(dimUpButtons, byId.getValue("dim-up").buttons)
        assertEquals("set_electrochromic_dimming", byId.getValue("dim-up").commandName)
        assertEquals(dimDownButtons, byId.getValue("dim-down").buttons)
        assertEquals("set_electrochromic_dimming", byId.getValue("dim-down").commandName)
        assertEquals(recenterButtons, byId.getValue("recenter-space").buttons)
        assertEquals("recenter_space", byId.getValue("recenter-space").commandName)
        assertEquals(setOf(SpatialControllerButton.CREATE), byId.getValue("spatial-screenshot").buttons)
        assertEquals("capture_spatial_moment", byId.getValue("spatial-screenshot").commandName)
    }

    // ── Physical label aliases ────────────────────────────────────────────

    @Test
    fun canonicalButton_mapsDualSenseLabels() {
        val family = SpatialControllerFamily.DUALSENSE
        assertEquals(SpatialControllerButton.A, SpatialGameControllerMapper.canonicalButton(family, "Cross"))
        assertEquals(SpatialControllerButton.B, SpatialGameControllerMapper.canonicalButton(family, "circle"))
        assertEquals(SpatialControllerButton.X, SpatialGameControllerMapper.canonicalButton(family, "SQUARE"))
        assertEquals(SpatialControllerButton.Y, SpatialGameControllerMapper.canonicalButton(family, "triangle"))
        assertEquals(SpatialControllerButton.DPAD_UP, SpatialGameControllerMapper.canonicalButton(family, "DpadUp"))
        assertEquals(SpatialControllerButton.DPAD_DOWN, SpatialGameControllerMapper.canonicalButton(family, "DPAD_DOWN"))
        assertEquals(SpatialControllerButton.L1, SpatialGameControllerMapper.canonicalButton(family, "L1"))
        assertEquals(SpatialControllerButton.R1, SpatialGameControllerMapper.canonicalButton(family, "R1"))
        assertEquals(SpatialControllerButton.L2, SpatialGameControllerMapper.canonicalButton(family, "L2"))
        assertEquals(SpatialControllerButton.R2, SpatialGameControllerMapper.canonicalButton(family, "R2"))
        assertEquals(SpatialControllerButton.L3, SpatialGameControllerMapper.canonicalButton(family, "L3"))
        assertEquals(SpatialControllerButton.R3, SpatialGameControllerMapper.canonicalButton(family, "R3"))
        assertEquals(SpatialControllerButton.OPTIONS, SpatialGameControllerMapper.canonicalButton(family, "  Options "))
        assertEquals(SpatialControllerButton.CREATE, SpatialGameControllerMapper.canonicalButton(family, "Create"))
        assertEquals(SpatialControllerButton.CREATE, SpatialGameControllerMapper.canonicalButton(family, "Share"))
        assertEquals(SpatialControllerButton.HOME, SpatialGameControllerMapper.canonicalButton(family, "PS"))
        assertNull(SpatialGameControllerMapper.canonicalButton(family, "Touchpad"))
        assertNull(SpatialGameControllerMapper.canonicalButton(family, ""))
        assertNull(SpatialGameControllerMapper.canonicalButton(family, "   "))
    }

    @Test
    fun canonicalButton_mapsXboxSeriesLabels() {
        val family = SpatialControllerFamily.XBOX_SERIES
        assertEquals(SpatialControllerButton.A, SpatialGameControllerMapper.canonicalButton(family, "A"))
        assertEquals(SpatialControllerButton.B, SpatialGameControllerMapper.canonicalButton(family, "B"))
        assertEquals(SpatialControllerButton.X, SpatialGameControllerMapper.canonicalButton(family, "X"))
        assertEquals(SpatialControllerButton.Y, SpatialGameControllerMapper.canonicalButton(family, "Y"))
        assertEquals(SpatialControllerButton.L1, SpatialGameControllerMapper.canonicalButton(family, "LB"))
        assertEquals(SpatialControllerButton.R1, SpatialGameControllerMapper.canonicalButton(family, "RB"))
        assertEquals(SpatialControllerButton.L2, SpatialGameControllerMapper.canonicalButton(family, "LT"))
        assertEquals(SpatialControllerButton.R2, SpatialGameControllerMapper.canonicalButton(family, "RT"))
        assertEquals(SpatialControllerButton.L3, SpatialGameControllerMapper.canonicalButton(family, "LS"))
        assertEquals(SpatialControllerButton.R3, SpatialGameControllerMapper.canonicalButton(family, "RS"))
        assertEquals(SpatialControllerButton.OPTIONS, SpatialGameControllerMapper.canonicalButton(family, "Menu"))
        assertEquals(SpatialControllerButton.CREATE, SpatialGameControllerMapper.canonicalButton(family, "View"))
        assertEquals(SpatialControllerButton.CREATE, SpatialGameControllerMapper.canonicalButton(family, "Share"))
        assertEquals(SpatialControllerButton.HOME, SpatialGameControllerMapper.canonicalButton(family, "Guide"))
    }

    @Test
    fun canonicalButton_mapsSwitchProLabelsWithNintendoFacePositions() {
        val family = SpatialControllerFamily.SWITCH_PRO
        // Physical south button is printed "B" on Nintendo hardware -> canonical A (south).
        assertEquals(SpatialControllerButton.A, SpatialGameControllerMapper.canonicalButton(family, "B"))
        assertEquals(SpatialControllerButton.B, SpatialGameControllerMapper.canonicalButton(family, "A"))
        assertEquals(SpatialControllerButton.X, SpatialGameControllerMapper.canonicalButton(family, "Y"))
        assertEquals(SpatialControllerButton.Y, SpatialGameControllerMapper.canonicalButton(family, "X"))
        assertEquals(SpatialControllerButton.L1, SpatialGameControllerMapper.canonicalButton(family, "L"))
        assertEquals(SpatialControllerButton.R1, SpatialGameControllerMapper.canonicalButton(family, "R"))
        assertEquals(SpatialControllerButton.L2, SpatialGameControllerMapper.canonicalButton(family, "ZL"))
        assertEquals(SpatialControllerButton.R2, SpatialGameControllerMapper.canonicalButton(family, "ZR"))
        assertEquals(SpatialControllerButton.OPTIONS, SpatialGameControllerMapper.canonicalButton(family, "Plus"))
        assertEquals(SpatialControllerButton.CREATE, SpatialGameControllerMapper.canonicalButton(family, "Minus"))
        assertEquals(SpatialControllerButton.CREATE, SpatialGameControllerMapper.canonicalButton(family, "Capture"))
        assertEquals(SpatialControllerButton.HOME, SpatialGameControllerMapper.canonicalButton(family, "Home"))
        assertEquals(SpatialControllerButton.DPAD_LEFT, SpatialGameControllerMapper.canonicalButton(family, "DPAD_LEFT"))
    }

    @Test
    fun canonicalButton_maps8BitDoLabels() {
        val family = SpatialControllerFamily.EIGHTBITDO
        assertEquals(SpatialControllerButton.A, SpatialGameControllerMapper.canonicalButton(family, "A"))
        assertEquals(SpatialControllerButton.B, SpatialGameControllerMapper.canonicalButton(family, "B"))
        assertEquals(SpatialControllerButton.X, SpatialGameControllerMapper.canonicalButton(family, "X"))
        assertEquals(SpatialControllerButton.Y, SpatialGameControllerMapper.canonicalButton(family, "Y"))
        assertEquals(SpatialControllerButton.L1, SpatialGameControllerMapper.canonicalButton(family, "LB"))
        assertEquals(SpatialControllerButton.L1, SpatialGameControllerMapper.canonicalButton(family, "L"))
        assertEquals(SpatialControllerButton.R1, SpatialGameControllerMapper.canonicalButton(family, "R"))
        assertEquals(SpatialControllerButton.L2, SpatialGameControllerMapper.canonicalButton(family, "LT"))
        assertEquals(SpatialControllerButton.R2, SpatialGameControllerMapper.canonicalButton(family, "RT"))
        assertEquals(SpatialControllerButton.OPTIONS, SpatialGameControllerMapper.canonicalButton(family, "Start"))
        assertEquals(SpatialControllerButton.CREATE, SpatialGameControllerMapper.canonicalButton(family, "Select"))
        assertEquals(SpatialControllerButton.CREATE, SpatialGameControllerMapper.canonicalButton(family, "Back"))
        assertEquals(SpatialControllerButton.HOME, SpatialGameControllerMapper.canonicalButton(family, "Guide"))
    }

    @Test
    fun normalizeLabels_dropsUnknownAndDeduplicatesAliases() {
        assertEquals(
            setOf(
                SpatialControllerButton.L1,
                SpatialControllerButton.R1,
                SpatialControllerButton.OPTIONS,
            ),
            SpatialGameControllerMapper.normalizeLabels(
                SpatialControllerFamily.XBOX_SERIES,
                setOf("LB", "l1", "RB", "Menu", "Options", "NotAButton"),
            ),
        )
        assertTrue(
            SpatialGameControllerMapper.normalizeLabels(
                SpatialControllerFamily.DUALSENSE,
                setOf("Unknown", ""),
            ).isEmpty(),
        )
        assertTrue(
            SpatialGameControllerMapper.normalizeLabels(SpatialControllerFamily.DUALSENSE, emptySet()).isEmpty(),
        )
    }

    // ── Stick shaper: deadzone, anti-drift, curves, circular clamp ────────

    @Test
    fun shaper_radialDeadzoneSnapsCenterToExactZero() {
        assertEquals(SpatialStickVector.ZERO, SpatialGameControllerMapper.shapeStick(0f, 0f, linearConfig))
        assertEquals(SpatialStickVector.ZERO, SpatialGameControllerMapper.shapeStick(0.1f, 0f, linearConfig))
        assertEquals(SpatialStickVector.ZERO, SpatialGameControllerMapper.shapeStick(0f, -0.19f, linearConfig))
        // Exactly on the deadzone boundary still counts as center.
        assertEquals(SpatialStickVector.ZERO, SpatialGameControllerMapper.shapeStick(0.2f, 0f, linearConfig))
        // Radial, not per-axis: (0.15, 0.15) has radius 0.2121 > 0.2 so it passes.
        val diagonal = SpatialGameControllerMapper.shapeStick(0.15f, 0.15f, linearConfig)
        assertTrue(diagonal.magnitude > 0f)
    }

    @Test
    fun shaper_rescalesLinearlyFromDeadzoneToOuterDeadzone() {
        // raw 0.6 with deadzone 0.2, outer 1.0 -> normalized 0.5.
        assertEquals(0.5f, SpatialGameControllerMapper.shapeStick(0.6f, 0f, linearConfig).x, 1e-6f)
        assertEquals(0f, SpatialGameControllerMapper.shapeStick(0.6f, 0f, linearConfig).y, 1e-6f)
        // raw exactly at outer deadzone -> full deflection.
        val full = SpatialGameControllerMapper.shapeStick(1f, 0f, linearConfig)
        assertEquals(1f, full.x, 1e-6f)
        assertEquals(1f, full.magnitude, 1e-6f)
        // Degenerate config: outer deadzone smaller than raw radius still clamps to 1.
        val shortOuter = spatialConfig(deadzone = 0f, outer = 0.5f, curve = SpatialResponseCurve.LINEAR)
        val capped = SpatialGameControllerMapper.shapeStick(0.75f, 0f, shortOuter)
        assertEquals(1f, capped.x, 1e-6f)
        assertEquals(1f, capped.magnitude, 1e-6f)
    }

    @Test
    fun shaper_antiDriftCenterSnapZeroesResidualNearCenterMotion() {
        val config = SpatialStickShaperConfig(
            radialDeadzone = 0.1f,
            outerDeadzone = 1f,
            responseCurve = SpatialResponseCurve.LINEAR,
            antiDriftCenterSnap = 0.05f,
        )
        // (0.12 - 0.10) / 0.90 = 0.0222 < 0.05 -> snapped to exact zero.
        assertEquals(SpatialStickVector.ZERO, SpatialGameControllerMapper.shapeStick(0.12f, 0f, config))
        // (0.16 - 0.10) / 0.90 = 0.0667 > 0.05 -> passes through.
        val active = SpatialGameControllerMapper.shapeStick(0.16f, 0f, config)
        assertEquals(0.0666667f, active.x, 1e-5f)
        // Snap threshold compares against shaped magnitude, so cubic output gets snapped sooner.
        val cubic = SpatialStickShaperConfig(
            radialDeadzone = 0.1f,
            outerDeadzone = 1f,
            responseCurve = SpatialResponseCurve.CUBIC,
            antiDriftCenterSnap = 0.05f,
        )
        // normalized 0.5 -> cubic 0.125 > 0.05.
        assertEquals(0.125f, SpatialGameControllerMapper.shapeStick(0.55f, 0f, cubic).x, 1e-5f)
        // raw 0.35 -> normalized 0.2778 -> cubic 0.02143 < 0.05 -> zero.
        assertEquals(SpatialStickVector.ZERO, SpatialGameControllerMapper.shapeStick(0.35f, 0f, cubic))
    }

    @Test
    fun shaper_appliesLinearCubicExponentialAndSCurveRadially() {
        val cubic = unitConfig(SpatialResponseCurve.CUBIC)
        val cubicHalf = SpatialGameControllerMapper.shapeStick(0.5f, 0f, cubic)
        assertEquals(0.125f, cubicHalf.x, 1e-6f)
        assertEquals(-0.125f, SpatialGameControllerMapper.shapeStick(0f, -0.5f, cubic).y, 1e-6f)

        val squareExp = unitConfig(SpatialResponseCurve.EXPONENTIAL, exponent = 2f)
        assertEquals(0.25f, SpatialGameControllerMapper.shapeStick(0.5f, 0f, squareExp).x, 1e-6f)
        val cubeExp = unitConfig(SpatialResponseCurve.EXPONENTIAL, exponent = 3f)
        assertEquals(0.125f, SpatialGameControllerMapper.shapeStick(0.5f, 0f, cubeExp).x, 1e-6f)
        val sqrtExp = unitConfig(SpatialResponseCurve.EXPONENTIAL, exponent = 0.5f)
        assertEquals(sqrt(0.5f), SpatialGameControllerMapper.shapeStick(0.5f, 0f, sqrtExp).x, 1e-5f)

        val sCurve = unitConfig(SpatialResponseCurve.S_CURVE)
        assertEquals(0.15625f, SpatialGameControllerMapper.shapeStick(0.25f, 0f, sCurve).x, 1e-6f)
        assertEquals(0.5f, SpatialGameControllerMapper.shapeStick(0.5f, 0f, sCurve).x, 1e-6f)
        assertEquals(0.84375f, SpatialGameControllerMapper.shapeStick(0.75f, 0f, sCurve).x, 1e-6f)
        // Odd symmetry about the origin.
        assertEquals(-0.15625f, SpatialGameControllerMapper.shapeStick(-0.25f, 0f, sCurve).x, 1e-6f)

        assertEquals(0.5f, SpatialGameControllerMapper.applyResponseCurve(0.5f, SpatialResponseCurve.LINEAR), 1e-6f)
        assertEquals(0f, SpatialGameControllerMapper.applyResponseCurve(-2f, SpatialResponseCurve.CUBIC), 0f)
        assertEquals(1f, SpatialGameControllerMapper.applyResponseCurve(4f, SpatialResponseCurve.S_CURVE), 0f)
        assertEquals(0f, SpatialGameControllerMapper.applyResponseCurve(Float.NaN, SpatialResponseCurve.LINEAR), 0f)
    }

    @Test
    fun shaper_preservesDirectionAndNeverExceedsUnitCircle() {
        val diagonal = SpatialGameControllerMapper.shapeStick(
            0.6f,
            0.8f,
            unitConfig(SpatialResponseCurve.LINEAR),
        )
        assertEquals(0.6f, diagonal.x, 1e-6f)
        assertEquals(0.8f, diagonal.y, 1e-6f)
        assertEquals(1f, diagonal.magnitude, 1e-6f)

        val angled = SpatialGameControllerMapper.shapeStick(
            0.3f,
            0.4f,
            unitConfig(SpatialResponseCurve.CUBIC),
        )
        // Direction ratio preserved after radial cubic shaping (radius 0.5 -> 0.125).
        assertEquals(0.75f, angled.x / angled.y, 1e-5f)
        assertEquals(0.125f, angled.magnitude, 1e-5f)

        // Oversized raw input in every curve is circularly clamped to radius <= 1.
        for (curve in SpatialResponseCurve.entries) {
            val config = spatialConfig(deadzone = 0f, outer = 0.5f, curve = curve)
            for ((rawX, rawY) in listOf(2f to 2f, -3f to 4f, 0.9f to -1.4f, 1f to 0f)) {
                val out = SpatialGameControllerMapper.shapeStick(rawX, rawY, config)
                assertTrue("Radius must stay <= 1 for $curve ($rawX,$rawY)", out.magnitude <= 1f + 1e-5f)
            }
            val corner = SpatialGameControllerMapper.shapeStick(2f, 2f, config)
            val invSqrt2 = 1f / sqrt(2f)
            assertEquals(invSqrt2, corner.x, 1e-5f)
            assertEquals(invSqrt2, corner.y, 1e-5f)
            assertEquals(1f, corner.magnitude, 1e-5f)
        }
    }

    @Test
    fun shaper_treatsNonFiniteInputsAsCenter() {
        assertEquals(SpatialStickVector.ZERO, SpatialGameControllerMapper.shapeStick(Float.NaN, 0.5f, linearConfig))
        assertEquals(SpatialStickVector.ZERO, SpatialGameControllerMapper.shapeStick(0.5f, Float.POSITIVE_INFINITY, linearConfig))
        assertEquals(SpatialStickVector.ZERO, SpatialGameControllerMapper.shapeStick(Float.NEGATIVE_INFINITY, 0.5f, linearConfig))
        assertEquals(SpatialStickVector.ZERO, SpatialGameControllerMapper.shapeStick(Float.NaN, Float.NaN, linearConfig))
    }

    @Test
    fun shaperConfig_rejectsInvalidRanges() {
        assertThrows(IllegalArgumentException::class.java) {
            SpatialStickShaperConfig(radialDeadzone = -0.01f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialStickShaperConfig(radialDeadzone = 1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialStickShaperConfig(radialDeadzone = 0.5f, outerDeadzone = 0.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialStickShaperConfig(radialDeadzone = 0.2f, outerDeadzone = 0.1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialStickShaperConfig(outerDeadzone = 1.01f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialStickShaperConfig(exponentialExponent = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialStickShaperConfig(exponentialExponent = Float.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialStickShaperConfig(antiDriftCenterSnap = -0.01f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialStickShaperConfig(antiDriftCenterSnap = 0.51f)
        }
    }

    @Test
    fun mapperInstance_appliesProfileConfigAndPerStickYInversion() {
        val profile = SpatialControllerProfile(
            gameId = "inverted-game",
            family = SpatialControllerFamily.DUALSENSE,
            stick = unitConfig(
                SpatialResponseCurve.LINEAR,
                deadzone = 0.1f,
                snap = 0f,
            ),
            invertLeftY = true,
            invertRightY = false,
            chords = SpatialGameControllerMapper.DEFAULT_CHORDS,
        )
        val mapper = SpatialGameControllerMapper(profile)
        val left = mapper.shapeStick(0f, 0.45f, isRightStick = false)
        // Linear rescale: (0.45 - 0.10) / 0.90 = 0.3889, inverted on left stick.
        assertEquals(0f, left.x, 1e-6f)
        assertEquals(-0.3888889f, left.y, 1e-5f)
        val right = mapper.shapeStick(0f, 0.45f, isRightStick = true)
        assertEquals(0f, right.x, 1e-6f)
        assertEquals(0.3888889f, right.y, 1e-5f)
        // Deadzone from profile (0.1) zeroes raw 0.05.
        assertEquals(SpatialStickVector.ZERO, mapper.shapeStick(0.05f, 0.05f))

        val invertRight = SpatialControllerProfile(
            gameId = "right-inverted",
            stick = unitConfig(SpatialResponseCurve.LINEAR, deadzone = 0f, snap = 0f),
            invertRightY = true,
            chords = emptyList(),
        )
        val rightY = SpatialGameControllerMapper(invertRight).shapeStick(0f, 0.5f, isRightStick = true)
        assertEquals(-0.5f, rightY.y, 1e-6f)
        // Left stick is not inverted in this profile.
        val leftY = SpatialGameControllerMapper(invertRight).shapeStick(0f, 0.5f, isRightStick = false)
        assertEquals(0.5f, leftY.y, 1e-6f)
    }

    // ── Chord detection and edge triggering ───────────────────────────────

    @Test
    fun defaultChords_resolveToTypedCanonicalAuraCommands() {
        val mapper = SpatialGameControllerMapper()

        val dimUp = mapper.matchChord(dimUpButtons)
        assertNotNull(dimUp)
        assertEquals("dim-up", dimUp!!.bindingId)
        assertEquals("set_electrochromic_dimming", dimUp.commandName)
        assertTrue(dimUp.commandName in AuraCommandCatalog.NAMES)
        assertEquals(SetElectrochromicDimmingCommand(level = 5, auto = false), dimUp.command)

        val dimDown = mapper.matchChord(dimDownButtons)!!
        assertEquals("dim-down", dimDown.bindingId)
        assertEquals(SetElectrochromicDimmingCommand(level = 0, auto = false), dimDown.command)

        val recenter = mapper.matchChord(recenterButtons)!!
        assertEquals("recenter-space", recenter.bindingId)
        assertEquals("recenter_space", recenter.commandName)
        assertEquals(RecenterSpaceCommand(includePinned = false), recenter.command)

        val screenshot = mapper.matchChord(setOf(SpatialControllerButton.CREATE))!!
        assertEquals("spatial-screenshot", screenshot.bindingId)
        assertEquals("capture_spatial_moment", screenshot.commandName)
        assertEquals(CaptureSpatialMomentCommand(CaptureKind.PHOTO), screenshot.command)
    }

    @Test
    fun matchChord_requiresFullChordAndAllowsExtraButtons() {
        val mapper = SpatialGameControllerMapper()
        assertNull(mapper.matchChord(emptySet()))
        assertNull(mapper.matchChord(setOf(SpatialControllerButton.L1)))
        assertNull(mapper.matchChord(setOf(SpatialControllerButton.L1, SpatialControllerButton.R1)))
        assertNull(mapper.matchChord(setOf(SpatialControllerButton.DPAD_UP)))
        // Extra held button does not block the chord.
        val withExtra = mapper.matchChord(dimUpButtons + SpatialControllerButton.A)
        assertEquals("dim-up", withExtra?.bindingId)
    }

    @Test
    fun edgeDetection_firesOncePerPressAndRearmsAfterReleaseOrReset() {
        val mapper = SpatialGameControllerMapper()
        val first = mapper.onButtonsChanged(dimUpButtons)
        assertEquals("dim-up", first?.bindingId)
        assertEquals("dim-up", mapper.activeChordId)

        // Held chord does not repeat.
        assertNull(mapper.onButtonsChanged(dimUpButtons))
        // Extra buttons while still matching the same chord do not retrigger.
        assertNull(mapper.onButtonsChanged(dimUpButtons + SpatialControllerButton.A))

        // Releasing below the chord re-arms.
        assertNull(mapper.onButtonsChanged(setOf(SpatialControllerButton.L1, SpatialControllerButton.R1)))
        assertNull(mapper.activeChordId)
        assertEquals("dim-up", mapper.onButtonsChanged(dimUpButtons)?.bindingId)

        // Reset clears latch and re-arms the same chord.
        mapper.reset()
        assertNull(mapper.activeChordId)
        assertEquals("dim-up", mapper.onButtonsChanged(dimUpButtons)?.bindingId)

        // Switching directly to another chord emits the new one.
        val recenter = mapper.onButtonsChanged(recenterButtons)
        assertEquals("recenter-space", recenter?.bindingId)
        assertEquals(RecenterSpaceCommand(includePinned = false), recenter?.command)
        assertNull(mapper.onButtonsChanged(recenterButtons))
    }

    @Test
    fun statelessMatchChord_doesNotTouchLatchState() {
        val mapper = SpatialGameControllerMapper()
        assertNotNull(mapper.matchChord(dimUpButtons))
        assertNull(mapper.activeChordId)
        assertNotNull(mapper.onButtonsChanged(dimUpButtons))
        assertEquals("dim-up", mapper.activeChordId)
    }

    @Test
    fun labelDetection_mapsEachFamilyToTheSameOsShortcuts() {
        val cases = listOf(
            SpatialControllerFamily.DUALSENSE to setOf("L1", "R1", "Options"),
            SpatialControllerFamily.XBOX_SERIES to setOf("LB", "RB", "Menu"),
            SpatialControllerFamily.SWITCH_PRO to setOf("L", "R", "Plus"),
            SpatialControllerFamily.EIGHTBITDO to setOf("L", "R", "Start"),
        )
        for ((family, labels) in cases) {
            val mapper = SpatialGameControllerMapper(
                SpatialGameControllerMapper.defaultProfile(family, "chord-test"),
            )
            val resolved = mapper.matchLabels(labels)
            assertEquals("recenter-space", resolved?.bindingId)
            assertEquals(RecenterSpaceCommand(includePinned = false), resolved?.command)
            // Build exact dim-up labels per family (L/R/Up).
            val dimUpLabels = when (family) {
                SpatialControllerFamily.DUALSENSE -> setOf("L1", "R1", "DPAD_UP")
                SpatialControllerFamily.XBOX_SERIES -> setOf("LB", "RB", "DpadUp")
                SpatialControllerFamily.SWITCH_PRO -> setOf("L", "R", "Up")
                SpatialControllerFamily.EIGHTBITDO -> setOf("L", "R", "DPAD_UP")
            }
            val dimResolved = mapper.matchLabels(dimUpLabels)
            assertEquals("dim-up", dimResolved?.bindingId)
            assertEquals(SetElectrochromicDimmingCommand(level = 5, auto = false), dimResolved?.command)
        }
    }

    @Test
    fun labelDetection_mapsFamilySpecificCreateButtonsToSpatialScreenshot() {
        val screenshotLabels = mapOf(
            SpatialControllerFamily.DUALSENSE to setOf("Create"),
            SpatialControllerFamily.XBOX_SERIES to setOf("View"),
            SpatialControllerFamily.SWITCH_PRO to setOf("Capture"),
            SpatialControllerFamily.EIGHTBITDO to setOf("Select"),
        )
        for ((family, labels) in screenshotLabels) {
            val mapper = SpatialGameControllerMapper(
                SpatialGameControllerMapper.defaultProfile(family, "screenshot-test"),
            )
            val resolved = mapper.onLabelsChanged(labels)
            assertEquals("spatial-screenshot", resolved?.bindingId)
            assertEquals("capture_spatial_moment", resolved?.commandName)
            assertEquals(CaptureSpatialMomentCommand(CaptureKind.PHOTO), resolved?.command)
            // Holding the Create button must not fire repeatedly.
            assertNull(mapper.onLabelsChanged(labels))
        }
    }

    @Test
    fun labelDetection_ignoresUnknownLabelsAndSupportsShareAliases() {
        val mapper = SpatialGameControllerMapper(SpatialGameControllerMapper.defaultProfile(SpatialControllerFamily.DUALSENSE))
        assertNull(mapper.onLabelsChanged(setOf("Mystery", "L1", "R1")))
        val share = mapper.matchLabels(setOf("Share"))
        assertEquals("spatial-screenshot", share?.bindingId)
        val switchMinus = SpatialGameControllerMapper(
            SpatialGameControllerMapper.defaultProfile(SpatialControllerFamily.SWITCH_PRO),
        ).matchLabels(setOf("Minus"))
        assertEquals("spatial-screenshot", switchMinus?.bindingId)
    }

    @Test
    fun chordPrecedence_prefersMoreSpecificChordThenDeterministicId() {
        val chords = listOf(
            SpatialChordBinding(
                id = "z-combo",
                buttons = setOf(SpatialControllerButton.CREATE, SpatialControllerButton.R1),
                commandName = "recenter_space",
            ),
            SpatialChordBinding(
                id = "single",
                buttons = setOf(SpatialControllerButton.CREATE),
                commandName = "capture_spatial_moment",
                params = mapOf("kind" to "clip_15s"),
            ),
            SpatialChordBinding(
                id = "a-combo",
                buttons = setOf(SpatialControllerButton.CREATE, SpatialControllerButton.L1),
                commandName = "media_control",
                params = mapOf("action" to "toggle"),
            ),
        )
        val mapper = SpatialGameControllerMapper(
            SpatialControllerProfile(gameId = "precedence", chords = chords),
        )

        assertEquals("single", mapper.matchChord(setOf(SpatialControllerButton.CREATE))?.bindingId)
        // More specific 2-button chord beats the single-button binding.
        assertEquals(
            "z-combo",
            mapper.matchChord(setOf(SpatialControllerButton.CREATE, SpatialControllerButton.R1))?.bindingId,
        )
        assertEquals(
            "a-combo",
            mapper.matchChord(setOf(SpatialControllerButton.CREATE, SpatialControllerButton.L1))?.bindingId,
        )
        // Equal-sized matches resolve deterministically by id regardless of declaration order.
        val all = setOf(
            SpatialControllerButton.CREATE,
            SpatialControllerButton.L1,
            SpatialControllerButton.R1,
        )
        assertEquals("a-combo", mapper.matchChord(all)?.bindingId)
        assertEquals(
            MediaControlCommand(MediaAction.TOGGLE),
            mapper.matchChord(all)?.command,
        )
    }

    @Test
    fun customChordParams_buildTypedCommandsForSupportedCommands() {
        val chords = listOf(
            SpatialChordBinding(
                id = "recenter-pinned",
                buttons = setOf(SpatialControllerButton.R3),
                commandName = "recenter_space",
                params = mapOf("includePinned" to "true"),
            ),
            SpatialChordBinding(
                id = "clip",
                buttons = setOf(SpatialControllerButton.CREATE, SpatialControllerButton.R1),
                commandName = "capture_spatial_moment",
                params = mapOf("kind" to "clip_15s"),
            ),
            SpatialChordBinding(
                id = "mode",
                buttons = setOf(SpatialControllerButton.L3, SpatialControllerButton.R3),
                commandName = "switch_mode",
                params = mapOf("mode" to "hyper_gaming"),
            ),
            SpatialChordBinding(
                id = "media",
                buttons = setOf(SpatialControllerButton.CREATE, SpatialControllerButton.DPAD_RIGHT),
                commandName = "media_control",
                params = mapOf("action" to "seek_forward", "seconds" to "10"),
            ),
            SpatialChordBinding(
                id = "gaming",
                buttons = setOf(SpatialControllerButton.CREATE, SpatialControllerButton.DPAD_LEFT),
                commandName = "gaming_profile",
                params = mapOf(
                    "dpInEnabled" to "true",
                    "lowLatencyMode" to "TRUE",
                    "fpsOverlay" to "false",
                    "crosshairHud" to "true",
                ),
            ),
            SpatialChordBinding(
                id = "list",
                buttons = setOf(SpatialControllerButton.HOME),
                commandName = "list_open_windows",
            ),
        )
        val mapper = SpatialGameControllerMapper(
            SpatialControllerProfile(gameId = "commands", chords = chords),
        )

        assertEquals(
            RecenterSpaceCommand(includePinned = true),
            mapper.matchChord(setOf(SpatialControllerButton.R3))?.command,
        )
        assertEquals(
            CaptureSpatialMomentCommand(CaptureKind.CLIP_15S),
            mapper.matchChord(setOf(SpatialControllerButton.CREATE, SpatialControllerButton.R1))?.command,
        )
        assertEquals(
            SwitchModeCommand(AuraMode.HYPER_GAMING),
            mapper.matchChord(setOf(SpatialControllerButton.L3, SpatialControllerButton.R3))?.command,
        )
        assertEquals(
            MediaControlCommand(MediaAction.SEEK_FORWARD, seconds = 10f),
            mapper.matchChord(setOf(SpatialControllerButton.CREATE, SpatialControllerButton.DPAD_RIGHT))?.command,
        )
        assertEquals(
            GamingProfileCommand(
                dpInEnabled = true,
                lowLatencyMode = true,
                fpsOverlay = false,
                crosshairHud = true,
            ),
            mapper.matchChord(setOf(SpatialControllerButton.CREATE, SpatialControllerButton.DPAD_LEFT))?.command,
        )
        val list = mapper.matchChord(setOf(SpatialControllerButton.HOME))!!
        assertEquals("list_open_windows", list.commandName)
        assertNull(list.command)
    }

    // ── Per-game JSON profile import/export ───────────────────────────────

    @Test
    fun jsonExport_containsCanonicalSchemaFieldsAndRoundTripsDefaults() {
        val exported = SpatialGameControllerMapper.exportProfile(SpatialGameControllerMapper.DEFAULT_PROFILE)
        assertTrue(exported.contains("\"schemaVersion\": 1"))
        assertTrue(exported.contains("\"gameId\": \"default\""))
        assertTrue(exported.contains("\"family\": \"DUALSENSE\""))
        assertTrue(exported.contains("\"radialDeadzone\""))
        assertTrue(exported.contains("\"set_electrochromic_dimming\""))
        assertTrue(exported.contains("\"capture_spatial_moment\""))
        assertTrue(exported.contains("\"dim-up\""))
        assertTrue(exported.contains("\"L1\""))

        val imported = SpatialGameControllerMapper.importProfile(exported)
        assertEquals(SpatialGameControllerMapper.DEFAULT_PROFILE, imported)
        assertEquals(exported, SpatialGameControllerMapper.exportProfile(imported))
    }

    @Test
    fun jsonRoundTrip_preservesCustomPerGameProfileAndDrivesMapperBehavior() {
        val chords = listOf(
            SpatialChordBinding(
                id = "dim-up",
                buttons = setOf(
                    SpatialControllerButton.L1,
                    SpatialControllerButton.R1,
                    SpatialControllerButton.DPAD_UP,
                ),
                commandName = "set_electrochromic_dimming",
                params = mapOf("level" to "4", "auto" to "true"),
            ),
            SpatialChordBinding(
                id = "mode-gaming",
                buttons = setOf(SpatialControllerButton.L3, SpatialControllerButton.R3),
                commandName = "switch_mode",
                params = mapOf("mode" to "hyper_gaming"),
            ),
            SpatialChordBinding(
                id = "media-toggle",
                buttons = setOf(SpatialControllerButton.CREATE, SpatialControllerButton.DPAD_RIGHT),
                commandName = "media_control",
                params = mapOf("action" to "toggle", "seconds" to "0.5"),
            ),
        )
        val profile = SpatialControllerProfile(
            gameId = "elden-ring",
            family = SpatialControllerFamily.XBOX_SERIES,
            stick = SpatialStickShaperConfig(
                radialDeadzone = 0.22f,
                outerDeadzone = 0.9f,
                responseCurve = SpatialResponseCurve.EXPONENTIAL,
                exponentialExponent = 2.5f,
                antiDriftCenterSnap = 0.04f,
            ),
            invertLeftY = true,
            invertRightY = true,
            chords = chords,
        )

        val json = SpatialGameControllerMapper.exportProfile(profile)
        val imported = SpatialGameControllerMapper.importProfile(json)
        assertEquals(profile, imported)
        assertEquals(json, SpatialGameControllerMapper.exportProfile(imported))

        val mapper = SpatialGameControllerMapper(imported)
        // Custom deadzone 0.22 from the profile is honored.
        assertEquals(SpatialStickVector.ZERO, mapper.shapeStick(0.2f, 0f, isRightStick = false))
        // Custom dim level/auto.
        val dim = mapper.matchLabels(setOf("LB", "RB", "DpadUp"))!!
        assertEquals(SetElectrochromicDimmingCommand(level = 4, auto = true), dim.command)
        // Custom per-game chord with params survives.
        val mode = mapper.matchChord(setOf(SpatialControllerButton.L3, SpatialControllerButton.R3))!!
        assertEquals("switch_mode", mode.commandName)
        assertEquals(SwitchModeCommand(AuraMode.HYPER_GAMING), mode.command)
        val media = mapper.matchLabels(setOf("View", "DPAD_RIGHT"))!!
        assertEquals(MediaControlCommand(MediaAction.TOGGLE, seconds = 0.5f), media.command)
    }

    @Test
    fun jsonImport_appliesDefaultsForOmittedFieldsAndIgnoresUnknownKeys() {
        val imported = SpatialGameControllerMapper.importProfile(
            """
            {
              "gameId": "elden-ring",
              "futureField": true
            }
            """.trimIndent(),
        )
        assertEquals("elden-ring", imported.gameId)
        assertEquals(SpatialGameControllerMapper.PROFILE_SCHEMA_VERSION, imported.schemaVersion)
        assertEquals(SpatialControllerFamily.DUALSENSE, imported.family)
        assertEquals(SpatialStickShaperConfig(), imported.stick)
        assertEquals(SpatialGameControllerMapper.DEFAULT_CHORDS, imported.chords)
        assertFalse(imported.invertLeftY)
        assertFalse(imported.invertRightY)
    }

    @Test
    fun profileAllowsEmptyChordListToDisableOsShortcuts() {
        val profile = SpatialControllerProfile(
            gameId = "no-os-chords",
            chords = emptyList(),
        )
        val mapper = SpatialGameControllerMapper(profile)
        assertNull(mapper.matchChord(dimUpButtons))
        assertNull(mapper.onLabelsChanged(setOf("Create")))
        val roundTripped = SpatialGameControllerMapper.importProfile(
            SpatialGameControllerMapper.exportProfile(profile),
        )
        assertEquals(profile, roundTripped)
        assertTrue(roundTripped.chords.isEmpty())
    }

    @Test
    fun jsonImport_rejectsMalformedJsonAndStructuralViolations() {
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile("")
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile("   ")
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile("{not valid json")
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile("[]")
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile("""{"schemaVersion": 2, "gameId": "future"}""")
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile("""{"gameId": ""}""")
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile("""{"gameId": "has spaces"}""")
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile("""{"gameId": "bad/slash"}""")
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile(
                """{"gameId":"x","chords":[{"id":"a","buttons":["CREATE"],"commandName":"fly_to_moon"}]}""",
            )
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile(
                """{"gameId":"x","chords":[{"id":"a","buttons":[],"commandName":"recenter_space"}]}""",
            )
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile(
                """
                {"gameId":"x","chords":[
                  {"id":"dup","buttons":["CREATE"],"commandName":"recenter_space"},
                  {"id":"dup","buttons":["OPTIONS"],"commandName":"recenter_space"}
                ]}
                """.trimIndent(),
            )
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile(
                """
                {"gameId":"x","chords":[
                  {"id":"one","buttons":["CREATE","R1"],"commandName":"recenter_space"},
                  {"id":"two","buttons":["R1","CREATE"],"commandName":"recenter_space"}
                ]}
                """.trimIndent(),
            )
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile(
                """{"gameId":"x","chords":[{"id":"","buttons":["CREATE"],"commandName":"recenter_space"}]}""",
            )
        }
    }

    @Test
    fun jsonImport_rejectsInvalidStickSettingsAndCommandParams() {
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile(
                """{"gameId":"x","stick":{"radialDeadzone":0.99,"outerDeadzone":0.95}}""",
            )
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile(
                """{"gameId":"x","stick":{"exponentialExponent":0}}""",
            )
        }
        assertThrows(SpatialProfileException::class.java) {
            SpatialGameControllerMapper.importProfile(
                """{"gameId":"x","stick":{"antiDriftCenterSnap":0.6}}""",
            )
        }
        val badParams = listOf(
            mapOf("level" to "loud"),
            mapOf("level" to "9"),
            mapOf("auto" to "maybe"),
            mapOf("level" to "-1"),
        )
        for (params in badParams) {
            val paramsJson = params.entries.joinToString(",") { "\"${it.key}\":\"${it.value}\"" }
            assertThrows(SpatialProfileException::class.java) {
                SpatialGameControllerMapper.importProfile(
                    """
                    {"gameId":"x","chords":[
                      {"id":"dim","buttons":["L1"],"commandName":"set_electrochromic_dimming","params":{$paramsJson}}
                    ]}
                    """.trimIndent(),
                )
            }
        }

        val badChords = listOf(
            """{"id":"m","buttons":["L1"],"commandName":"switch_mode"}""",
            """{"id":"m","buttons":["L1"],"commandName":"switch_mode","params":{"mode":"sleep"}}""",
            """{"id":"m","buttons":["L1"],"commandName":"media_control"}""",
            """{"id":"m","buttons":["L1"],"commandName":"media_control","params":{"action":"rewind"}}""",
            """{"id":"m","buttons":["L1"],"commandName":"media_control","params":{"action":"play","seconds":"-1"}}""",
            """{"id":"m","buttons":["L1"],"commandName":"capture_spatial_moment","params":{"kind":"gif"}}""",
            """{"id":"m","buttons":["L1"],"commandName":"gaming_profile","params":{"fpsOverlay":"yes"}}""",
            """{"id":"m","buttons":["L1"],"commandName":"recenter_space","params":{"includePinned":"nope"}}""",
            """{"id":"m","buttons":["L1"],"commandName":"recenter_space","params":{"":"true"}}""",
        )
        for (chordJson in badChords) {
            assertThrows(SpatialProfileException::class.java) {
                SpatialGameControllerMapper.importProfile(
                    """{"gameId":"x","chords":[$chordJson]}""",
                )
            }
        }
    }

    @Test
    fun profileConstructor_validatesIdentityChordsAndSchema() {
        assertThrows(IllegalArgumentException::class.java) {
            SpatialControllerProfile(gameId = "bad id")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialControllerProfile(gameId = "x", schemaVersion = 99)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialControllerProfile(
                gameId = "x",
                chords = listOf(
                    SpatialChordBinding(
                        id = "unknown",
                        buttons = setOf(SpatialControllerButton.CREATE),
                        commandName = "not_a_command",
                    ),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialControllerProfile(
                gameId = "x",
                chords = listOf(
                    SpatialChordBinding(
                        id = "empty",
                        buttons = emptySet(),
                        commandName = "recenter_space",
                    ),
                ),
            )
        }
        // Valid game ids cover typical slugs.
        val ok = SpatialControllerProfile(gameId = "Game_1.2-beta", chords = emptyList())
        assertEquals("Game_1.2-beta", ok.gameId)
    }

    @Test
    fun unsupportedCanonicalCommandNamesAreAllowedButHaveNoTypedCommand() {
        val profile = SpatialControllerProfile(
            gameId = "custom-typed",
            chords = listOf(
                SpatialChordBinding(
                    id = "open",
                    buttons = setOf(SpatialControllerButton.DPAD_LEFT),
                    commandName = "open_app",
                    params = mapOf("target" to "settings"),
                ),
            ),
        )
        val resolution = SpatialGameControllerMapper(profile)
            .matchChord(setOf(SpatialControllerButton.DPAD_LEFT))!!
        assertEquals("open_app", resolution.commandName)
        assertTrue(resolution.commandName in AuraCommandCatalog.NAMES)
        assertNull(resolution.command)
    }

    private fun spatialConfig(
        deadzone: Float,
        outer: Float,
        curve: SpatialResponseCurve,
    ) = SpatialStickShaperConfig(
        radialDeadzone = deadzone,
        outerDeadzone = outer,
        responseCurve = curve,
        exponentialExponent = 2f,
        antiDriftCenterSnap = 0f,
    )
}
