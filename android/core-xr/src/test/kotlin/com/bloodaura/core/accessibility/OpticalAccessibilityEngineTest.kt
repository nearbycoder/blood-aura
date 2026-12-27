package com.bloodaura.core.accessibility

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OpticalAccessibilityEngineTest {

    // ── Config & clamping ───────────────────────────────────────────────────

    @Test
    fun defaultConfigUsesStandardProfileAndValidDefaults() {
        val config = OpticalAccessibilityEngine().config.value
        assertEquals(ColorVisionProfile.STANDARD, config.colorProfile)
        assertEquals(1f, config.textScale, 0f)
        assertFalse(config.highContrastRim)
        assertEquals(OneHandedSide.NONE, config.oneHandedSide)
        assertFalse(config.reducedMotion)
        assertEquals(1f, config.captionScale, 0f)
        assertFalse(config.audioDescriptions)
        assertEquals(OpticalAccessibilityConfig.DEFAULT_MINIMUM_TAP_TARGET_DEG, config.minimumTapTargetDeg, 0f)
    }

    @Test
    fun textScaleIsClampedToRange() {
        val engine = OpticalAccessibilityEngine()
        engine.setTextScale(0.1f)
        assertEquals(0.85f, engine.config.value.textScale, 0f)
        engine.setTextScale(3.5f)
        assertEquals(1.8f, engine.config.value.textScale, 0f)
        engine.setTextScale(1.25f)
        assertEquals(1.25f, engine.config.value.textScale, 0f)
    }

    @Test
    fun captionScaleAndTapTargetAreClamped() {
        val engine = OpticalAccessibilityEngine(
            OpticalAccessibilityConfig(
                captionScale = 9f,
                minimumTapTargetDeg = 0.1f,
            ),
        )
        assertEquals(2.0f, engine.config.value.captionScale, 0f)
        assertEquals(1.5f, engine.config.value.minimumTapTargetDeg, 0f)

        engine.setCaptionScale(0.01f)
        assertEquals(0.75f, engine.config.value.captionScale, 0f)
        engine.setMinimumTapTargetDeg(50f)
        assertEquals(8.0f, engine.config.value.minimumTapTargetDeg, 0f)
    }

    @Test
    fun nonFiniteScalesFallBackToDefaults() {
        val engine = OpticalAccessibilityEngine()
        engine.setTextScale(Float.NaN)
        assertEquals(1f, engine.config.value.textScale, 0f)
        engine.setCaptionScale(Float.POSITIVE_INFINITY)
        assertEquals(1f, engine.config.value.captionScale, 0f)
        engine.setMinimumTapTargetDeg(Float.NaN)
        assertEquals(OpticalAccessibilityConfig.DEFAULT_MINIMUM_TAP_TARGET_DEG, engine.config.value.minimumTapTargetDeg, 0f)
    }

    @Test
    fun updateTransformsAndClampsInOneStep() {
        val engine = OpticalAccessibilityEngine()
        engine.update {
            it.copy(
                colorProfile = ColorVisionProfile.PROTANOPIA,
                textScale = 4f,
                highContrastRim = true,
                reducedMotion = true,
                audioDescriptions = true,
            )
        }
        val updated = engine.config.value
        assertEquals(ColorVisionProfile.PROTANOPIA, updated.colorProfile)
        assertEquals(1.8f, updated.textScale, 0f)
        assertTrue(updated.highContrastRim)
        assertTrue(updated.reducedMotion)
        assertTrue(updated.audioDescriptions)
    }

    @Test
    fun individualSettersUpdateConfig() {
        val engine = OpticalAccessibilityEngine()
        engine.setColorProfile(ColorVisionProfile.TRITANOPIA)
        engine.setHighContrastRim(true)
        engine.setOneHandedSide(OneHandedSide.LEFT)
        engine.setReducedMotion(true)
        engine.setCaptionScale(1.5f)
        engine.setAudioDescriptions(true)
        engine.setMinimumTapTargetDeg(2.5f)

        val config = engine.config.value
        assertEquals(ColorVisionProfile.TRITANOPIA, config.colorProfile)
        assertTrue(config.highContrastRim)
        assertEquals(OneHandedSide.LEFT, config.oneHandedSide)
        assertTrue(config.reducedMotion)
        assertEquals(1.5f, config.captionScale, 0f)
        assertTrue(config.audioDescriptions)
        assertEquals(2.5f, config.minimumTapTargetDeg, 0f)
        assertEquals(2.5f, engine.minimumTapTargetDeg, 0f)
    }

    @Test
    fun stateFlowEmitsEveryConfigUpdate() = runTest {
        val engine = OpticalAccessibilityEngine()
        val seen = mutableListOf<ColorVisionProfile>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            engine.config.collect { seen += it.colorProfile }
        }
        engine.setColorProfile(ColorVisionProfile.DEUTERANOPIA)
        engine.setColorProfile(ColorVisionProfile.TRITANOPIA)
        engine.setColorProfile(ColorVisionProfile.ACHROMATOPSIA)
        job.cancel()
        assertEquals(
            listOf(
                ColorVisionProfile.STANDARD,
                ColorVisionProfile.DEUTERANOPIA,
                ColorVisionProfile.TRITANOPIA,
                ColorVisionProfile.ACHROMATOPSIA,
            ),
            seen,
        )
    }

    // ── Additive rim palette ────────────────────────────────────────────────

    @Test
    fun everyColorVisionProfileHasAPalette() {
        for (profile in ColorVisionProfile.values()) {
            val palette = AdditiveRimPalette.forProfile(profile)
            assertEquals(profile, palette.profile)
            assertEquals("#000000", palette.background)
            assertEquals(4, palette.foregrounds.size)
            assertEquals(4, palette.foregrounds.toSet().size)
            assertEquals(palette, AdditiveRimPalette.paletteFor(profile))
        }
    }

    @Test
    fun allPaletteForegroundsMeetWcagAaaOnAdditiveBlack() {
        for (profile in ColorVisionProfile.values()) {
            val palette = AdditiveRimPalette.forProfile(profile)
            for (hex in palette.foregrounds) {
                val contrast = AdditiveRimPalette.contrastRatio(hex, "#000000")
                assertTrue(
                    "${profile.name} $hex contrast $contrast < 7",
                    contrast >= AdditiveRimPalette.WCAG_AAA_CONTRAST,
                )
                assertTrue(AdditiveRimPalette.meetsWcagAaa(hex, palette.background))
                assertNotEquals("#000000", hex)
            }
        }
    }

    @Test
    fun paletteColorsAreDistinctUnderTheirColorVisionDeficiency() {
        val thresholds = mapOf(
            ColorVisionProfile.STANDARD to 80f,
            ColorVisionProfile.DEUTERANOPIA to 80f,
            ColorVisionProfile.PROTANOPIA to 80f,
            ColorVisionProfile.TRITANOPIA to 80f,
            ColorVisionProfile.ACHROMATOPSIA to 20f,
        )
        for ((profile, threshold) in thresholds) {
            val palette = AdditiveRimPalette.forProfile(profile)
            val minDistance = AdditiveRimPalette.minimumSimulatedDistance(palette.foregrounds, profile)
            assertTrue(
                "${profile.name} minimum simulated distance $minDistance < $threshold",
                minDistance >= threshold,
            )
            for (i in palette.foregrounds.indices) {
                for (j in i + 1 until palette.foregrounds.size) {
                    val pairDistance = AdditiveRimPalette.simulatedDistance(
                        palette.foregrounds[i],
                        palette.foregrounds[j],
                        profile,
                    )
                    assertTrue("${profile.name} pair $i/$j too close: $pairDistance", pairDistance >= threshold)
                }
            }
        }
    }

    @Test
    fun derivedPalettesDifferBetweenProfiles() {
        val standard = AdditiveRimPalette.forProfile(ColorVisionProfile.STANDARD)
        val achromatopsia = AdditiveRimPalette.forProfile(ColorVisionProfile.ACHROMATOPSIA)
        val deuteranopia = AdditiveRimPalette.forProfile(ColorVisionProfile.DEUTERANOPIA)
        assertNotEquals(standard.foregrounds, achromatopsia.foregrounds)
        assertNotEquals(standard.foregrounds, deuteranopia.foregrounds)
        assertNotEquals(deuteranopia.foregrounds, achromatopsia.foregrounds)

        // Achromatopsia relies on luminance tiers only.
        val lums = achromatopsia.foregrounds.map { AdditiveRimPalette.relativeLuminance(it) }
        assertEquals(lums.sortedDescending(), lums)
        assertEquals(lums.size, lums.toSet().size)
    }

    // ── Contrast & color math ───────────────────────────────────────────────

    @Test
    fun contrastRatioMatchesKnownWcagValues() {
        val engine = OpticalAccessibilityEngine()
        assertEquals(21f, engine.luminanceContrast("#FFFFFF", "#000000"), 0.01f)
        assertEquals(21f, engine.luminanceContrast("#000000", "#FFFFFF"), 0.01f)
        assertEquals(1f, engine.luminanceContrast("#777777", "#777777"), 0.0001f)
        assertEquals(0f, AdditiveRimPalette.relativeLuminance("#000000"), 0.0001f)
        assertEquals(1f, AdditiveRimPalette.relativeLuminance("#FFFFFF"), 0.0001f)
        assertTrue(engine.meetsWcagAaa("#FFFFFF"))
        assertFalse(engine.meetsWcagAaa("#555555"))
        assertEquals(
            engine.luminanceContrast("#FFD23F", "#000000"),
            AdditiveRimPalette.contrastRatio("#FFD23F"),
            0.0001f,
        )
    }

    @Test
    fun parseRgbSupportsThreeAndSixDigitHex() {
        assertTrue(intArrayOf(255, 210, 63).contentEquals(AdditiveRimPalette.parseRgb("#FFD23F")))
        assertTrue(intArrayOf(255, 221, 51).contentEquals(AdditiveRimPalette.parseRgb("#fd3")))
        assertTrue(intArrayOf(0, 255, 0).contentEquals(AdditiveRimPalette.parseRgb("00FF00")))
        assertEquals("#FFD23F", AdditiveRimPalette.toHex(255, 210, 63))
    }

    @Test
    fun invalidHexColorsAreRejected() {
        val invalid = listOf("", "#12", "#GGGGGG", "#1234567")
        for (value in invalid) {
            try {
                AdditiveRimPalette.parseRgb(value)
                fail("Expected IllegalArgumentException for '$value'")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun simulationPreservesTransparentBlackForEveryProfile() {
        for (profile in ColorVisionProfile.values()) {
            assertEquals("#000000", AdditiveRimPalette.simulate("#000000", profile))
        }
        assertEquals("#FFFFFF", AdditiveRimPalette.simulate("#FFFFFF", ColorVisionProfile.ACHROMATOPSIA))
        assertEquals("#3FC8FF", AdditiveRimPalette.simulate("#3fc8ff", ColorVisionProfile.STANDARD))
        assertTrue(
            AdditiveRimPalette.simulatedDistance("#3FC8FF", "#3FC8FF", ColorVisionProfile.DEUTERANOPIA) == 0f,
        )
    }

    // ── Angular tap-target inflation at 32 PPD ──────────────────────────────

    @Test
    fun tapTargetInflatesToMinimumAngularSizeAndPixels() {
        val engine = OpticalAccessibilityEngine()
        assertEquals(32f, AuraHardwareProfile.PPD, 0f)
        assertEquals(2.0f, engine.minimumTapTargetDeg, 0f)
        assertEquals(64, engine.minimumTapTargetPx)

        val inflated = engine.inflateTapTarget(1.0f, 1.2f)
        assertTrue(inflated.inflated)
        assertEquals(2.0f, inflated.widthDeg, 0f)
        assertEquals(2.0f, inflated.heightDeg, 0f)
        assertEquals(64, inflated.widthPx)
        assertEquals(64, inflated.heightPx)
    }

    @Test
    fun tapTargetOnlyInflatesSmallAxisAndNeverShrinksLargeTargets() {
        val engine = OpticalAccessibilityEngine(
            OpticalAccessibilityConfig(minimumTapTargetDeg = 2.5f),
        )
        val mixed = engine.inflateTapTarget(4.0f, 1.0f)
        assertTrue(mixed.inflated)
        assertEquals(4.0f, mixed.widthDeg, 0f)
        assertEquals(2.5f, mixed.heightDeg, 0f)
        assertEquals(128, mixed.widthPx)
        assertEquals(80, mixed.heightPx)

        val large = engine.inflateTapTarget(3.0f, 3.0f)
        assertFalse(large.inflated)
        assertEquals(3.0f, large.widthDeg, 0f)
        assertEquals(3.0f, large.heightDeg, 0f)
        assertEquals(96, large.widthPx)
        assertEquals(96, large.heightPx)
    }

    @Test
    fun tapTargetUsesCurrentConfigAndUnknownPixelRounding() {
        val engine = OpticalAccessibilityEngine()
        engine.setMinimumTapTargetDeg(1.55f)
        assertEquals(50, engine.minimumTapTargetPx) // ceil(1.55 * 32) = ceil(49.6)
        val target = engine.inflateTapTarget(0.5f)
        assertEquals(1.55f, target.widthDeg, 0f)
        assertEquals(1.55f, target.heightDeg, 0f)
        assertEquals(50, target.widthPx)

        engine.setMinimumTapTargetDeg(1.5f)
        assertEquals(48, engine.minimumTapTargetPx)
    }

    @Test
    fun scaledTextAndCaptionHelpersApplyConfiguredScales() {
        val engine = OpticalAccessibilityEngine()
        engine.setTextScale(1.5f)
        engine.setCaptionScale(1.25f)
        assertEquals(48f, engine.scaledTextPx(32f), 0.001f)
        assertEquals(25f, engine.scaledCaptionPx(20f), 0.001f)
    }

    // ── Presets & palette binding ───────────────────────────────────────────

    @Test
    fun presetsExposeExpectedConfigurations() {
        val default = OpticalAccessibilityEngine.Default
        assertEquals(1f, default.textScale, 0f)
        assertFalse(default.reducedMotion)

        val lowVision = OpticalAccessibilityEngine.LowVision
        assertTrue(lowVision.textScale > 1f)
        assertTrue(lowVision.highContrastRim)
        assertTrue(lowVision.audioDescriptions)
        assertTrue(lowVision.captionScale > 1f)
        assertTrue(lowVision.minimumTapTargetDeg > OpticalAccessibilityConfig.DEFAULT_MINIMUM_TAP_TARGET_DEG)

        val oneHanded = OpticalAccessibilityEngine.OneHanded
        assertNotEquals(OneHandedSide.NONE, oneHanded.oneHandedSide)
        assertTrue(oneHanded.minimumTapTargetDeg > OpticalAccessibilityConfig.DEFAULT_MINIMUM_TAP_TARGET_DEG)

        val calm = OpticalAccessibilityEngine.CalmMotion
        assertTrue(calm.reducedMotion)
    }

    @Test
    fun applyPresetUpdatesConfigAndClamps() {
        val engine = OpticalAccessibilityEngine()

        engine.applyPreset(AccessibilityPreset.LOW_VISION)
        assertEquals(OpticalAccessibilityEngine.LowVision, engine.config.value)

        engine.applyPreset("one-handed")
        assertEquals(OpticalAccessibilityEngine.OneHanded, engine.config.value)

        engine.applyPreset("CalmMotion")
        assertEquals(OpticalAccessibilityEngine.CalmMotion, engine.config.value)

        engine.applyPreset("default")
        assertEquals(OpticalAccessibilityEngine.Default, engine.config.value)

        try {
            engine.applyPreset("nonexistent")
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun applyPresetCanPreserveColorVisionProfile() {
        val engine = OpticalAccessibilityEngine()
        engine.setColorProfile(ColorVisionProfile.DEUTERANOPIA)
        engine.applyPresetKeepingProfile(AccessibilityPreset.LOW_VISION)
        assertEquals(OpticalAccessibilityEngine.LowVision.copy(colorProfile = ColorVisionProfile.DEUTERANOPIA), engine.config.value)
        assertEquals(ColorVisionProfile.DEUTERANOPIA, engine.palette.profile)
    }

    @Test
    fun palettePropertyFollowsColorProfile() {
        val engine = OpticalAccessibilityEngine()
        assertEquals(ColorVisionProfile.STANDARD, engine.palette.profile)
        engine.setColorProfile(ColorVisionProfile.ACHROMATOPSIA)
        assertEquals(ColorVisionProfile.ACHROMATOPSIA, engine.palette.profile)
        assertEquals(AdditiveRimPalette.forProfile(ColorVisionProfile.ACHROMATOPSIA), engine.palette)
        assertEquals(
            AdditiveRimPalette.forProfile(ColorVisionProfile.TRITANOPIA),
            engine.paletteFor(ColorVisionProfile.TRITANOPIA),
        )
    }
}
