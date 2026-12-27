package com.bloodaura.workspace.gaming

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class RetroCrtArcadeEngineTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun assertClose(expected: Float, actual: Float, delta: Float = 1e-4f, message: String = "") {
        assertEquals(message, expected, actual, delta)
    }

    // ── Console presets ─────────────────────────────────────────────────────

    @Test
    fun consolePresets_containAllTenRequiredSystemsWithUniqueWires() {
        assertEquals(10, RetroConsoleSystem.entries.size)
        assertEquals(10, RetroConsoleSystem.entries.map { it.wire }.toSet().size)
        assertEquals(10, RetroConsoleSystem.entries.map { it.name }.toSet().size)
        val expected = setOf(
            "NES", "SNES", "GENESIS", "PS1", "N64", "GBA",
            "NEOGEO", "ARCADE_TATE", "DREAMCAST", "PSP",
        )
        assertEquals(expected, RetroConsoleSystem.entries.map { it.name }.toSet())
    }

    @Test
    fun consolePresets_haveAuthenticPositiveGeometryAndRefreshRates() {
        val allowedRefresh = setOf(59.94f, 60.0f, 50.0f)
        for (system in RetroConsoleSystem.entries) {
            assertTrue("${system.name} width", system.nativeWidth > 0)
            assertTrue("${system.name} height", system.nativeHeight > 0)
            assertTrue("${system.name} PAR", system.pixelAspectRatio > 0f)
            assertTrue("${system.name} DAR", system.displayAspectRatio > 0f)
            assertTrue("${system.name} refresh", system.nativeRefreshHz in allowedRefresh)
            assertTrue("${system.name} scanlines", system.scanlineCount > 0)
            assertEquals(minOf(system.nativeWidth, system.nativeHeight), system.scanlineCount)
        }
    }

    @Test
    fun consolePresets_matchKnownNativeResolutions() {
        assertEquals(256, RetroConsoleSystem.NES.nativeWidth)
        assertEquals(240, RetroConsoleSystem.NES.nativeHeight)
        assertEquals(256, RetroConsoleSystem.SNES.nativeWidth)
        assertEquals(224, RetroConsoleSystem.SNES.nativeHeight)
        assertEquals(320, RetroConsoleSystem.GENESIS.nativeWidth)
        assertEquals(224, RetroConsoleSystem.GENESIS.nativeHeight)
        assertEquals(320, RetroConsoleSystem.PS1.nativeWidth)
        assertEquals(240, RetroConsoleSystem.PS1.nativeHeight)
        assertEquals(320, RetroConsoleSystem.N64.nativeWidth)
        assertEquals(240, RetroConsoleSystem.N64.nativeHeight)
        assertEquals(240, RetroConsoleSystem.GBA.nativeWidth)
        assertEquals(160, RetroConsoleSystem.GBA.nativeHeight)
        assertEquals(320, RetroConsoleSystem.NEOGEO.nativeWidth)
        assertEquals(224, RetroConsoleSystem.NEOGEO.nativeHeight)
        assertEquals(240, RetroConsoleSystem.ARCADE_TATE.nativeWidth)
        assertEquals(320, RetroConsoleSystem.ARCADE_TATE.nativeHeight)
        assertEquals(640, RetroConsoleSystem.DREAMCAST.nativeWidth)
        assertEquals(480, RetroConsoleSystem.DREAMCAST.nativeHeight)
        assertEquals(480, RetroConsoleSystem.PSP.nativeWidth)
        assertEquals(272, RetroConsoleSystem.PSP.nativeHeight)
    }

    @Test
    fun refreshFamilies_coverNtsc59_94Arcade60AndPal50() {
        assertClose(59.94f, RetroConsoleSystem.NES.nativeRefreshHz)
        assertClose(59.94f, RetroConsoleSystem.SNES.refreshRateHz())
        assertClose(59.94f, RetroConsoleSystem.PS1.nativeRefreshHz)
        assertClose(60f, RetroConsoleSystem.ARCADE_TATE.nativeRefreshHz)
        assertClose(60f, RetroConsoleSystem.DREAMCAST.nativeRefreshHz)
        assertClose(60f, RetroConsoleSystem.PSP.nativeRefreshHz)
        for (system in RetroConsoleSystem.entries) {
            assertClose(50f, system.refreshRateHz(pal = true))
            assertClose(system.nativeRefreshHz, system.refreshRateHz(pal = false))
        }
        assertClose(50f, RetroConsoleSystem.PAL_REFRESH_HZ)
    }

    @Test
    fun arcadeTate_isVertical3By4ShmupOnly() {
        val tate = RetroConsoleSystem.ARCADE_TATE
        assertTrue(tate.isVerticalTate)
        assertTrue(tate.nativeHeight > tate.nativeWidth)
        assertClose(3f / 4f, tate.displayAspectRatio)
        assertClose(4f / 3f, tate.effectiveDisplayAspectRatio)
        assertEquals(320, tate.displayWidthPx)
        assertEquals(240, tate.displayHeightPx)
        assertEquals(240, tate.scanlineCount)
        assertEquals(1, RetroConsoleSystem.entries.count { it.isVerticalTate })
        for (system in RetroConsoleSystem.entries.filter { it != tate }) {
            assertTrue(system.nativeWidth >= system.nativeHeight)
            assertFalse(system.isVerticalTate)
        }
    }

    @Test
    fun defaultPhosphorMasks_followOriginalDisplayTechnology() {
        assertEquals(CrtPhosphorMask.SHADOW_MASK_SLOT, RetroConsoleSystem.NES.defaultPhosphorMask)
        assertEquals(CrtPhosphorMask.SHADOW_MASK_SLOT, RetroConsoleSystem.GENESIS.defaultPhosphorMask)
        assertEquals(CrtPhosphorMask.APERTURE_GRILLE_TRINITRON, RetroConsoleSystem.SNES.defaultPhosphorMask)
        assertEquals(CrtPhosphorMask.APERTURE_GRILLE_TRINITRON, RetroConsoleSystem.NEOGEO.defaultPhosphorMask)
        assertEquals(CrtPhosphorMask.DOT_TRIAD_PVM, RetroConsoleSystem.PS1.defaultPhosphorMask)
        assertEquals(CrtPhosphorMask.DOT_TRIAD_PVM, RetroConsoleSystem.ARCADE_TATE.defaultPhosphorMask)
        assertEquals(CrtPhosphorMask.LCD_SUBPIXEL_GBA, RetroConsoleSystem.GBA.defaultPhosphorMask)
        assertEquals(CrtPhosphorMask.LCD_SUBPIXEL_GBA, RetroConsoleSystem.PSP.defaultPhosphorMask)
        assertEquals(CrtPhosphorMask.APERTURE_GRILLE_TRINITRON, RetroConsoleSystem.DREAMCAST.defaultPhosphorMask)
    }

    @Test
    fun consoleDefaults_includeBezelAndNormalizedShaderPreset() {
        for (system in RetroConsoleSystem.entries) {
            val params = system.defaultShaderParams()
            assertEquals(params, params.normalized())
            assertEquals(system.scanlineCount, params.scanlineCount)
            assertTrue(params.bfi120HzEnabled)
            assertTrue(params.scanlineIntensity in 0f..1f)
            assertTrue(params.barrelCurvatureX in 0f..0.35f)
            assertTrue(params.barrelCurvatureY in 0f..0.35f)
            assertNotEquals(-1L, system.defaultBezel.accentArgb)
        }
        assertEquals(ArcadeCabinetBezel.WOODGRAIN_80S, RetroConsoleSystem.NES.defaultBezel)
        assertEquals(ArcadeCabinetBezel.NEON_TOKYO_CANDY, RetroConsoleSystem.ARCADE_TATE.defaultBezel)
        assertEquals(ArcadeCabinetBezel.BEZEL_FREE_ADDITIVE, RetroConsoleSystem.GBA.defaultBezel)
        assertEquals(ArcadeCabinetBezel.CYBER_PRISM_GLASS, RetroConsoleSystem.DREAMCAST.defaultBezel)
        // Handhelds stay flatter than arcade TATE.
        assertTrue(RetroConsoleSystem.GBA.defaultShaderParams().barrelCurvatureX < RetroConsoleSystem.ARCADE_TATE.defaultShaderParams().barrelCurvatureX)
        assertTrue(RetroConsoleSystem.GBA.defaultShaderParams().scanlineIntensity < RetroConsoleSystem.ARCADE_TATE.defaultShaderParams().scanlineIntensity)
        assertClose(0.7f, RetroConsoleSystem.ARCADE_TATE.defaultShaderParams().scanlineIntensity)
        assertClose(22f, RetroConsoleSystem.ARCADE_TATE.defaultShaderParams().phosphorPersistenceMs)
    }

    @Test
    fun fromWire_parsesConsoleMasksAndBezelsAndRejectsUnknown() {
        assertEquals(RetroConsoleSystem.NES, RetroConsoleSystem.fromWire("nes"))
        assertEquals(RetroConsoleSystem.ARCADE_TATE, RetroConsoleSystem.fromWire("arcade-tate"))
        assertEquals(RetroConsoleSystem.PS1, RetroConsoleSystem.fromWire(" PS1 "))
        assertEquals(RetroConsoleSystem.DREAMCAST, RetroConsoleSystem.fromWire("dreamcast"))
        assertNull(RetroConsoleSystem.fromWire("saturn"))
        assertNull(RetroConsoleSystem.fromWire(null))
        assertNull(RetroConsoleSystem.fromWire("  "))

        assertEquals(CrtPhosphorMask.DOT_TRIAD_PVM, CrtPhosphorMask.fromWire("dot_triad_pvm"))
        assertEquals(CrtPhosphorMask.NONE, CrtPhosphorMask.fromWire("NONE"))
        assertNull(CrtPhosphorMask.fromWire("led"))

        assertEquals(ArcadeCabinetBezel.SONY_PVM_20M4U, ArcadeCabinetBezel.fromWire("sony_pvm_20m4u"))
        assertEquals(ArcadeCabinetBezel.BEZEL_FREE_ADDITIVE, ArcadeCabinetBezel.fromWire("Bezel Free Additive"))
        assertNull(ArcadeCabinetBezel.fromWire("chrome"))
    }

    @Test
    fun phosphorMasksAndBezels_haveDistinctPresetsAndUsefulProperties() {
        assertEquals(5, CrtPhosphorMask.entries.size)
        assertEquals(5, CrtPhosphorMask.entries.map { it.wire }.toSet().size)
        assertTrue(CrtPhosphorMask.APERTURE_GRILLE_TRINITRON.isStripeLayout)
        assertTrue(CrtPhosphorMask.LCD_SUBPIXEL_GBA.isStripeLayout)
        assertFalse(CrtPhosphorMask.DOT_TRIAD_PVM.isStripeLayout)
        assertTrue(CrtPhosphorMask.entries.all { it.luminanceGain in 0.5f..1f })

        assertEquals(5, ArcadeCabinetBezel.entries.size)
        assertEquals(5, ArcadeCabinetBezel.entries.map { it.wire }.toSet().size)
        assertEquals(5, ArcadeCabinetBezel.entries.map { it.label }.toSet().size)
        assertEquals(1, ArcadeCabinetBezel.additivePresets().size)
        val additive = ArcadeCabinetBezel.BEZEL_FREE_ADDITIVE
        assertTrue(additive.additiveTransparent)
        assertFalse(additive.hasBezel)
        assertClose(0f, additive.borderWidthPx)
        assertEquals("#000000", additive.accentHex)
        assertEquals("#FF2E88", ArcadeCabinetBezel.NEON_TOKYO_CANDY.accentHex)
        assertTrue(ArcadeCabinetBezel.NEON_TOKYO_CANDY.neonGlow)
        assertTrue(ArcadeCabinetBezel.SONY_PVM_20M4U.hasBezel)
        assertFalse(ArcadeCabinetBezel.WOODGRAIN_80S.additiveTransparent)
        assertTrue(ArcadeCabinetBezel.WOODGRAIN_80S.bezelOpacity > 0.9f)
        assertTrue(ArcadeCabinetBezel.CYBER_PRISM_GLASS.bezelOpacity < 0.6f)
        assertTrue(ArcadeCabinetBezel.CYBER_PRISM_GLASS.glassReflectionStrength > 0.5f)
    }

    // ── Shader parameter clamping ───────────────────────────────────────────

    @Test
    fun shaderParams_normalizedClampsUpperBoundsAndForcesZeroBlackFloor() {
        val raw = CrtShaderParams(
            scanlineIntensity = 9f,
            scanlineCount = 5000,
            bloomStrength = 50f,
            halationRadius = 999f,
            barrelCurvatureX = 9f,
            barrelCurvatureY = 9f,
            vignetteStrength = 4f,
            convergenceShiftPx = 99f,
            phosphorPersistenceMs = 999f,
            bfi120HzEnabled = false,
            additiveBlackFloor = 0.25f,
        )
        val p = raw.normalized()
        assertClose(1f, p.scanlineIntensity)
        assertEquals(1200, p.scanlineCount)
        assertClose(2f, p.bloomStrength)
        assertClose(16f, p.halationRadius)
        assertClose(0.35f, p.barrelCurvatureX)
        assertClose(0.35f, p.barrelCurvatureY)
        assertClose(1f, p.vignetteStrength)
        assertClose(8f, p.convergenceShiftPx)
        assertClose(100f, p.phosphorPersistenceMs)
        assertFalse(p.bfi120HzEnabled)
        assertClose(0f, p.additiveBlackFloor)
    }

    @Test
    fun shaderParams_normalizedClampsLowerBounds() {
        val raw = CrtShaderParams(
            scanlineIntensity = -3f,
            scanlineCount = -1,
            bloomStrength = -4f,
            halationRadius = -2f,
            barrelCurvatureX = -1f,
            barrelCurvatureY = -1f,
            vignetteStrength = -1f,
            convergenceShiftPx = -5f,
            phosphorPersistenceMs = -10f,
            additiveBlackFloor = -0.5f,
        )
        val p = raw.normalized()
        assertClose(0f, p.scanlineIntensity)
        assertEquals(120, p.scanlineCount)
        assertClose(0f, p.bloomStrength)
        assertClose(0f, p.halationRadius)
        assertClose(0f, p.barrelCurvatureX)
        assertClose(0f, p.barrelCurvatureY)
        assertClose(0f, p.vignetteStrength)
        assertClose(0f, p.convergenceShiftPx)
        assertClose(0f, p.phosphorPersistenceMs)
        assertClose(0f, p.additiveBlackFloor)
        assertFalse(p.hasScanlines)
        assertFalse(p.hasCurvature)
    }

    @Test
    fun shaderParams_normalizedFallsBackOnNaN() {
        val raw = CrtShaderParams(
            scanlineIntensity = Float.NaN,
            scanlineCount = 240,
            bloomStrength = Float.NaN,
            halationRadius = Float.POSITIVE_INFINITY,
            barrelCurvatureX = Float.NaN,
            barrelCurvatureY = Float.NEGATIVE_INFINITY,
            vignetteStrength = Float.NaN,
            convergenceShiftPx = Float.NaN,
            phosphorPersistenceMs = Float.NaN,
            additiveBlackFloor = 1f,
        )
        val p = raw.normalized()
        assertClose(CrtShaderParams.DEFAULT_SCANLINE_INTENSITY, p.scanlineIntensity)
        assertEquals(240, p.scanlineCount)
        assertClose(CrtShaderParams.DEFAULT_BLOOM_STRENGTH, p.bloomStrength)
        assertClose(CrtShaderParams.DEFAULT_HALATION_RADIUS, p.halationRadius)
        assertClose(CrtShaderParams.DEFAULT_CURVATURE, p.barrelCurvatureX)
        assertClose(CrtShaderParams.DEFAULT_CURVATURE, p.barrelCurvatureY)
        assertClose(CrtShaderParams.DEFAULT_VIGNETTE, p.vignetteStrength)
        assertClose(CrtShaderParams.DEFAULT_CONVERGENCE_SHIFT_PX, p.convergenceShiftPx)
        assertClose(CrtShaderParams.DEFAULT_PERSISTENCE_MS, p.phosphorPersistenceMs)
        assertClose(0f, p.additiveBlackFloor)
        assertEquals(CrtShaderParams.ADDITIVE_BLACK_FLOOR, p.additiveBlackFloor)
    }

    // ── Integer scaling calculator ──────────────────────────────────────────

    @Test
    fun integerScale_nesFits5xCenteredOn1920x1200() {
        val result = computeIntegerScale(256, 240)
        assertEquals(256, result.sourceWidth)
        assertEquals(240, result.sourceHeight)
        assertEquals(1920, result.targetWidth)
        assertEquals(1200, result.targetHeight)
        assertEquals(5, result.scaleFactor)
        assertEquals(1280, result.viewportWidth)
        assertEquals(1200, result.viewportHeight)
        assertEquals(320, result.viewportX)
        assertEquals(0, result.viewportY)
        assertEquals(0, result.rotationDegrees)
        assertFalse(result.rotated)
        assertEquals(1600, result.viewportRight)
        assertEquals(1200, result.viewportBottom)
        assertFalse(result.overscanCropped)
        assertClose(0f, result.aspectErrorPercent)
        assertClose(2f / 3f, result.fillRatio)
        assertClose(1280f / 1200f, result.outputAspectRatio)
        assertEquals(0, result.croppedSourcePixels)
    }

    @Test
    fun integerScale_snesGenesisNeoGeoAndPs1FitCleanly() {
        val snes = computeIntegerScale(256, 224)
        assertEquals(5, snes.scaleFactor)
        assertEquals(1280, snes.viewportWidth)
        assertEquals(1120, snes.viewportHeight)
        assertEquals(320, snes.viewportX)
        assertEquals(40, snes.viewportY)
        assertClose(0f, snes.aspectErrorPercent)

        val genesis = RetroCrtArcadeEngine.computeIntegerScale(RetroConsoleSystem.GENESIS)
        assertEquals(5, genesis.scaleFactor)
        assertEquals(1600, genesis.viewportWidth)
        assertEquals(1120, genesis.viewportHeight)
        assertEquals(160, genesis.viewportX)
        assertEquals(40, genesis.viewportY)

        val neogeo = computeIntegerScale(320, 224, allowOverscanCrop = true)
        assertEquals(5, neogeo.scaleFactor)
        assertFalse(neogeo.overscanCropped)

        val ps1 = computeIntegerScale(320, 240)
        assertEquals(5, ps1.scaleFactor)
        assertEquals(1600, ps1.viewportWidth)
        assertEquals(1200, ps1.viewportHeight)
        assertEquals(160, ps1.viewportX)
        assertEquals(0, ps1.viewportY)
    }

    @Test
    fun integerScale_pspDreamcastAndGbaDefaults() {
        val psp = RetroCrtArcadeEngine.computeIntegerScale(RetroConsoleSystem.PSP)
        assertEquals(4, psp.scaleFactor)
        assertEquals(1920, psp.viewportWidth)
        assertEquals(1088, psp.viewportHeight)
        assertEquals(0, psp.viewportX)
        assertEquals(56, psp.viewportY)
        assertFalse(psp.overscanCropped)

        val dreamcast = RetroCrtArcadeEngine.computeIntegerScale(RetroConsoleSystem.DREAMCAST)
        assertEquals(2, dreamcast.scaleFactor)
        assertEquals(1280, dreamcast.viewportWidth)
        assertEquals(960, dreamcast.viewportHeight)
        assertEquals(320, dreamcast.viewportX)
        assertEquals(120, dreamcast.viewportY)

        val gba = RetroCrtArcadeEngine.computeIntegerScale(RetroConsoleSystem.GBA)
        assertEquals(7, gba.scaleFactor)
        assertEquals(1680, gba.viewportWidth)
        assertEquals(1120, gba.viewportHeight)
        assertEquals(120, gba.viewportX)
        assertEquals(40, gba.viewportY)
        assertFalse(gba.overscanCropped)
        assertClose(0f, gba.aspectErrorPercent)
    }

    @Test
    fun integerScale_overscanCropAllows8xGbaWith10SourcePixelCrop() {
        val gba = computeIntegerScale(240, 160, allowOverscanCrop = true)
        assertEquals(8, gba.scaleFactor)
        assertEquals(1920, gba.viewportWidth)
        assertEquals(1200, gba.viewportHeight)
        assertEquals(0, gba.viewportX)
        assertEquals(0, gba.viewportY)
        assertTrue(gba.overscanCropped)
        assertClose(6.25f, gba.croppedSourcePercent, 0.001f)
        assertClose(6.6667f, gba.aspectErrorPercent, 0.01f)
        assertEquals(10, gba.croppedSourcePixels)
        assertClose(1f, gba.fillRatio)
    }

    @Test
    fun integerScale_overscanRejectsCropsBeyondTenPercent() {
        val nes = computeIntegerScale(256, 240, allowOverscanCrop = true)
        assertEquals(5, nes.scaleFactor)
        assertFalse(nes.overscanCropped)

        val snes = computeIntegerScale(256, 224, allowOverscanCrop = true)
        assertEquals(5, snes.scaleFactor)
        assertFalse(snes.overscanCropped)

        val ps1 = computeIntegerScale(320, 240, allowOverscanCrop = true)
        assertEquals(5, ps1.scaleFactor)
        assertFalse(ps1.overscanCropped)

        val psp = computeIntegerScale(480, 272, allowOverscanCrop = true)
        assertEquals(4, psp.scaleFactor)
        assertFalse(psp.overscanCropped)
    }

    @Test
    fun integerScale_tateRotatesPortraitFramebuffer90Degrees() {
        val result = computeIntegerScale(240, 320)
        assertTrue(result.rotated)
        assertTrue(result.requiresTateRotation)
        assertEquals(90, result.rotationDegrees)
        assertEquals(5, result.scaleFactor)
        assertEquals(1600, result.viewportWidth)
        assertEquals(1200, result.viewportHeight)
        assertEquals(160, result.viewportX)
        assertEquals(0, result.viewportY)
        assertClose(0f, result.aspectErrorPercent)
        assertClose(4f / 3f, result.nativeAspectRatio)
        assertEquals(240, result.sourceWidth)
        assertEquals(320, result.sourceHeight)
        assertEquals(1760, result.viewportRight)
    }

    @Test
    fun integerScale_systemOverloadComputesDarError() {
        val nes = computeIntegerScale(RetroConsoleSystem.NES)
        assertClose(20f, nes.darErrorPercent, 0.05f)
        assertClose(0f, nes.aspectErrorPercent)
        assertClose(8f / 7f, RetroConsoleSystem.NES.pixelAspectRatio)
        assertClose(4f / 3f, RetroConsoleSystem.NES.displayAspectRatio)

        val tate = computeIntegerScale(RetroConsoleSystem.ARCADE_TATE)
        assertTrue(tate.rotated)
        assertClose(0f, tate.darErrorPercent, 0.01f)

        val gbaCropped = computeIntegerScale(RetroConsoleSystem.GBA, allowOverscanCrop = true)
        assertClose(6.6667f, gbaCropped.darErrorPercent, 0.01f)
        assertClose(6.6667f, gbaCropped.aspectErrorPercent, 0.01f)

        val gbaFit = computeIntegerScale(RetroConsoleSystem.GBA)
        assertClose(0f, gbaFit.darErrorPercent)
    }

    @Test
    fun integerScale_clampsInvalidInputsAndTinyTargets() {
        val tiny = computeIntegerScale(640, 480, targetW = 320, targetH = 240)
        assertEquals(1, tiny.scaleFactor)
        assertEquals(320, tiny.viewportWidth)
        assertEquals(240, tiny.viewportHeight)
        assertTrue(tiny.overscanCropped)
        assertClose(0f, tiny.aspectErrorPercent)
        assertClose(50f, tiny.croppedSourcePercent, 0.01f)

        val zeroNative = computeIntegerScale(0, 0)
        assertTrue(zeroNative.scaleFactor >= 1)
        assertEquals(1, zeroNative.sourceWidth)
        assertEquals(1, zeroNative.sourceHeight)
        assertTrue(zeroNative.viewportX >= 0)
        assertTrue(zeroNative.viewportY >= 0)

        val negativeTarget = computeIntegerScale(256, 240, targetW = -100, targetH = 0)
        assertEquals(1, negativeTarget.targetWidth)
        assertEquals(1, negativeTarget.targetHeight)
        assertEquals(1, negativeTarget.viewportWidth)
        assertEquals(1, negativeTarget.viewportHeight)
        assertEquals(0, negativeTarget.viewportX)
        assertEquals(0, negativeTarget.viewportY)
        assertTrue(negativeTarget.overscanCropped)
    }

    @Test
    fun integerScale_large4kTargetAndCompanionDelegationMatch() {
        val topLevel = computeIntegerScale(256, 240, targetW = 3840, targetH = 2160)
        val companion = RetroCrtArcadeEngine.computeIntegerScale(256, 240, targetW = 3840, targetH = 2160)
        assertEquals(topLevel, companion)
        assertEquals(9, topLevel.scaleFactor)
        assertEquals(2304, topLevel.viewportWidth)
        assertEquals(2160, topLevel.viewportHeight)
        assertEquals(768, topLevel.viewportX)
        assertEquals(0, topLevel.viewportY)

        val topSystem = computeIntegerScale(RetroConsoleSystem.PS1)
        val companionSystem = RetroCrtArcadeEngine.computeIntegerScale(RetroConsoleSystem.PS1)
        assertEquals(topSystem, companionSystem)
    }

    // ── CRT barrel distortion ───────────────────────────────────────────────

    @Test
    fun distortUv_centerIsFixedAndZeroCurvatureIsIdentity() {
        for (k in listOf(0f, 0.05f, 0.2f, 0.35f)) {
            val center = distortUv(0.5f, 0.5f, k, k)
            assertClose(0.5f, center.first, 1e-6f)
            assertClose(0.5f, center.second, 1e-6f)
        }
        val identity = distortUv(0.17f, 0.83f, 0f, 0f)
        assertEquals(0.17f to 0.83f, identity)
        assertTrue(uvSurvivesBarrelDistortion(0.25f, 0.25f, 0f, 0f))
    }

    @Test
    fun distortUv_pushesCornersOutwardAndIsAnisotropic() {
        val cornerLow = distortUv(0f, 0f, 0.1f, 0.1f)
        assertClose(-0.05f, cornerLow.first, 1e-5f)
        assertClose(-0.05f, cornerLow.second, 1e-5f)
        val cornerHigh = distortUv(1f, 1f, 0.1f, 0.1f)
        assertClose(1.05f, cornerHigh.first, 1e-5f)
        assertClose(1.05f, cornerHigh.second, 1e-5f)

        // Horizontal-only curvature leaves v untouched at the vertical midpoint.
        val horizontal = distortUv(1f, 0.5f, 0.2f, 0f)
        assertClose(0.5f + 0.5f * (1f + 0.2f * 0.5f), horizontal.first, 1e-5f)
        assertClose(0.5f, horizontal.second, 1e-6f)

        val anisotropic = distortUv(0.2f, 0.8f, 0.25f, 0f)
        assertClose(0.8f, anisotropic.second, 1e-6f)
        assertNotEquals(0.2f, anisotropic.first)
    }

    @Test
    fun distortUv_clampsCurvatureAndSanitizesNonFiniteUv() {
        val clampedX = distortUv(0.2f, 0.7f, 9f, 0.1f)
        val maxX = distortUv(0.2f, 0.7f, 0.35f, 0.1f)
        assertEquals(maxX, clampedX)
        val clampedY = distortUv(0.2f, 0.7f, 0.1f, -9f)
        val minY = distortUv(0.2f, 0.7f, 0.1f, -0.35f)
        assertEquals(minY, clampedY)

        val nanK = distortUv(0.3f, 0.6f, Float.NaN, Float.NaN)
        assertEquals(0.3f to 0.6f, nanK)
        val nanUv = distortUv(Float.NaN, Float.POSITIVE_INFINITY, 0.1f, 0.1f)
        assertEquals(0.5f to 0.5f, nanUv)
    }

    @Test
    fun undistortUv_invertsDistortWithinTolerance() {
        val points = listOf(
            0.5f to 0.5f,
            0.25f to 0.75f,
            0.1f to 0.2f,
            0.83f to 0.17f,
            0f to 0f,
            1f to 1f,
        )
        for ((u, v) in points) {
            val err = inverseDistortionError(u, v, 0.12f, 0.08f)
            assertTrue("roundtrip at ($u,$v) error=$err", err < 1e-4f)
        }
    }

    @Test
    fun undistortUv_handlesAnisotropicMaxCurvatureAndNegativePincushion() {
        val anisotropic = inverseDistortionError(0.3f, 0.62f, 0.35f, 0.05f)
        assertTrue("anisotropic=$anisotropic", anisotropic < 1e-3f)

        val maxCorner = inverseDistortionError(0.02f, 0.98f, 0.35f, 0.35f)
        assertTrue("max corner=$maxCorner", maxCorner < 1e-3f)

        val negative = inverseDistortionError(0.3f, 0.65f, -0.15f, -0.1f)
        assertTrue("negative=$negative", negative < 1e-4f)

        val zero = inverseDistortionError(0.2f, 0.8f, 0f, 0f)
        assertClose(0f, zero, 1e-6f)

        val sanitized = undistortUv(Float.NaN, 0.4f, 0.1f, 0.1f)
        val sanitizedExpected = undistortUv(0.5f, 0.4f, 0.1f, 0.1f)
        assertEquals(sanitizedExpected, sanitized)
    }

    @Test
    fun uvSurvivesBarrelDistortion_trimsCornersOnly() {
        assertTrue(uvSurvivesBarrelDistortion(0.5f, 0.5f, 0.2f, 0.2f))
        assertTrue(uvSurvivesBarrelDistortion(0.25f, 0.25f, 0.05f, 0.05f))
        assertFalse(uvSurvivesBarrelDistortion(0f, 0f, 0.2f, 0.2f))
        assertFalse(uvSurvivesBarrelDistortion(1f, 1f, 0.2f, 0.2f))
        assertFalse(uvSurvivesBarrelDistortion(0f, 1f, 0.15f, 0.15f))
        assertTrue(uvSurvivesBarrelDistortion(0f, 0f, 0f, 0f))
    }

    // ── Scanline & additive luminance profile ───────────────────────────────

    @Test
    fun scanlineProfile_isBrightAtBeamCenterAndDarkAtGap() {
        val params = CrtShaderParams(scanlineIntensity = 0.6f, scanlineCount = 240)
        assertClose(1f, evaluateScanlineProfile(0f, params))
        val gap = 0.5f / 240f
        assertClose(0.4f, evaluateScanlineProfile(gap, params), 1e-3f)
        // Next beam center.
        assertClose(1f, evaluateScanlineProfile(1f / 240f, params), 1e-3f)
        // A full scanline period later is identical.
        assertClose(
            evaluateScanlineProfile(0.25f / 240f, params),
            evaluateScanlineProfile(1.25f / 240f, params),
            1e-4f,
        )
    }

    @Test
    fun scanlineProfile_zeroIntensityAndPhaseShift() {
        val flat = CrtShaderParams(scanlineIntensity = 0f, scanlineCount = 240)
        for (v in listOf(0f, 0.25f / 240f, 0.5f / 240f, 0.37f, 1f)) {
            assertClose(1f, evaluateScanlineProfile(v, flat))
        }
        val params = CrtShaderParams(scanlineIntensity = 0.5f, scanlineCount = 240)
        assertClose(0.5f, evaluateScanlineProfile(0f, params, scanlinePhase = 0.5f), 1e-3f)
        val normal = evaluateScanlineProfile(0.25f / 240f, params, scanlinePhase = 0f)
        val shifted = evaluateScanlineProfile(0.25f / 240f, params, scanlinePhase = 0.25f)
        assertNotEquals(normal, shifted)
    }

    @Test
    fun scanlineProfile_clampsVAndSanitizesInputsAndParams() {
        val params = CrtShaderParams(scanlineIntensity = 5f, scanlineCount = 9999)
        val normalized = params.normalized()
        assertClose(evaluateScanlineProfile(1.5f, normalized), evaluateScanlineProfile(1f, params))
        assertClose(evaluateScanlineProfile(-0.7f, normalized), evaluateScanlineProfile(0f, params))
        assertClose(1f, evaluateScanlineProfile(Float.NaN, params))
        assertClose(evaluateScanlineProfile(0f, normalized), evaluateScanlineProfile(0f, normalized, scanlinePhase = Float.NaN))
        assertTrue(evaluateScanlineProfile(0.5f, params) in 0f..1f)
    }

    @Test
    fun additiveScanlineLuminance_pureBlackStaysTransparent() {
        val params = CrtShaderParams(
            scanlineIntensity = 1f,
            scanlineCount = 240,
            bloomStrength = 2f,
            additiveBlackFloor = 0.4f,
        )
        for (v in listOf(0f, 0.5f / 240f, 0.33f, 1f)) {
            assertClose(0f, evaluateAdditiveScanlineLuminance(0f, v, params))
            assertClose(0f, evaluateAdditiveScanlineLuminance(0f, v, params, neighborBloomLuminance = 0f))
        }
        assertClose(0f, evaluateAdditiveScanlineLuminance(Float.NaN, 0.5f, params))
        assertClose(0f, evaluateAdditiveScanlineLuminance(-4f, 0.5f, params))
        assertClose(0f, evaluateAdditiveScanlineLuminance(Float.POSITIVE_INFINITY, 0.5f, params))
        // Forcing the param black floor through normalized() cannot lift black.
        assertClose(0f, params.normalized().additiveBlackFloor)
    }

    @Test
    fun additiveScanlineLuminance_scalesSourceAndAddsNeighborBloomOnly() {
        val params = CrtShaderParams(
            scanlineIntensity = 0.5f,
            scanlineCount = 240,
            bloomStrength = 0.4f,
        )
        assertClose(1f, evaluateAdditiveScanlineLuminance(1f, 0f, params))
        val gap = 0.5f / 240f
        assertClose(0.5f, evaluateAdditiveScanlineLuminance(1f, gap, params), 1e-3f)
        // Pure black next to a lit neighbor receives bloom proportional to the neighbor.
        assertClose(0.4f, evaluateAdditiveScanlineLuminance(0f, 0f, params, neighborBloomLuminance = 1f))
        assertClose(1.4f, evaluateAdditiveScanlineLuminance(1f, 0f, params, neighborBloomLuminance = 1f))
        assertClose(0f, evaluateAdditiveScanlineLuminance(0f, 0f, params, neighborBloomLuminance = Float.NaN))
        assertClose(0f, evaluateAdditiveScanlineLuminance(0f, 0f, params, neighborBloomLuminance = -2f))
        // Vignette is purely multiplicative and cannot brighten black.
        assertClose(1f, evaluateVignetteGain(0.5f, 0.5f, 0.85f))
        assertClose(0f, evaluateVignetteGain(0f, 0f, 1f))
        assertClose(0f, evaluateVignetteGain(1f, 1f, 1f))
        assertClose(0.5f, evaluateVignetteGain(0f, 0f, 0.5f))
        assertClose(0f, 0f * evaluateVignetteGain(0f, 0f, 0.9f))
    }

    @Test
    fun phosphorPersistenceWeight_decaysExponentiallyAndSanitizes() {
        assertClose(1f, phosphorPersistenceWeight(0f, 16.7f))
        assertClose(0.367879f, phosphorPersistenceWeight(16.7f, 16.7f), 1e-4f)
        assertClose(0.135335f, phosphorPersistenceWeight(33.4f, 16.7f), 1e-4f)
        assertClose(1f, phosphorPersistenceWeight(-5f, 16.7f))
        assertClose(1f, phosphorPersistenceWeight(0f, 0f))
        assertClose(0f, phosphorPersistenceWeight(1f, 0f))
        assertClose(0f, phosphorPersistenceWeight(1000f, 16.7f), 1e-6f)
        assertClose(1f, phosphorPersistenceWeight(Float.NaN, 16.7f))
        assertClose(0f, phosphorPersistenceWeight(5f, Float.NaN))
        assertTrue(phosphorPersistenceWeight(8f, 16.7f) > phosphorPersistenceWeight(24f, 16.7f))
    }

    // ── BFI cadence scheduler ───────────────────────────────────────────────

    @Test
    fun bfi_60HzAlternatesLitAndBlackAt120HzWith2xBoost() {
        val scheduler = BfiCadenceScheduler()
        assertEquals(listOf(true, false, true, false, true, false), scheduler.cadencePattern(60f, ticks = 6))
        val lit = scheduler.plan(0, 60f)
        assertTrue(lit.bfiActive)
        assertTrue(lit.lit)
        assertFalse(lit.blackFrame)
        assertClose(0.5f, lit.dutyCycle, 1e-5f)
        assertClose(2f, lit.desiredBoost, 1e-4f)
        assertClose(2f, lit.appliedBoost, 1e-4f)
        assertFalse(lit.boostCapped)
        assertClose(525f, lit.contentPeakNits, 0.01f)
        assertClose(1050f, lit.compensatedPeakNits, 0.01f)
        assertTrue(lit.photosensitivityWarning)
        assertFalse(lit.flickerSafetySuppressed)
        assertEquals(0L, lit.sourceFrameIndex)
        assertClose(2f, lit.litGain, 1e-4f)

        val black = scheduler.plan(1, 60f)
        assertTrue(black.bfiActive)
        assertFalse(black.lit)
        assertTrue(black.blackFrame)
        assertEquals(0L, black.sourceFrameIndex)
        assertClose(0f, black.litGain, 1e-5f)
        assertEquals(1L, scheduler.plan(2, 60f).sourceFrameIndex)
        assertEquals(1L, scheduler.plan(3, 60f).sourceFrameIndex)
    }

    @Test
    fun bfi_50HzPalUses2Point4TickCadenceAndCapsAt1050Nits() {
        val scheduler = BfiCadenceScheduler()
        assertEquals(
            listOf(true, false, false, true, false, true),
            scheduler.cadencePattern(50f, ticks = 6),
        )
        assertClose(50f / 120f, scheduler.dutyCycle(50f), 1e-5f)
        val plan = scheduler.plan(0, 50f)
        assertTrue(plan.bfiActive)
        assertTrue(plan.lit)
        assertClose(2.4f, plan.desiredBoost, 1e-3f)
        assertClose(2f, plan.appliedBoost, 1e-3f)
        assertTrue(plan.boostCapped)
        assertClose(1050f, plan.compensatedPeakNits, 0.01f)
        assertEquals(0L, plan.sourceFrameIndex)
        assertEquals(1L, scheduler.plan(3, 50f).sourceFrameIndex)
        assertEquals(2L, scheduler.plan(5, 50f).sourceFrameIndex)
        assertTrue(scheduler.plan(4, 50f).blackFrame)
    }

    @Test
    fun bfi_59_94HzCadenceDriftsWithAnOccasionalExtraBlackTick() {
        val scheduler = BfiCadenceScheduler()
        assertEquals(
            listOf(true, false, false, true, false, true),
            scheduler.cadencePattern(59.94f, ticks = 6),
        )
        assertClose(59.94f / 120f, scheduler.dutyCycle(59.94f), 1e-5f)
        assertClose(120f / 59.94f, scheduler.plan(0, 59.94f).desiredBoost, 1e-3f)
        assertEquals(0L, scheduler.plan(2, 59.94f).sourceFrameIndex)
        assertEquals(1L, scheduler.plan(3, 59.94f).sourceFrameIndex)
        // Over many ticks 59.94 Hz BFI stays active with near-50% duty cycle.
        val pattern = scheduler.cadencePattern(59.94f, ticks = 500)
        val litCount = pattern.count { it }
        assertTrue(litCount in 245..255)
        assertTrue(pattern.contains(true))
        assertTrue(pattern.contains(false))
    }

    @Test
    fun bfi_120HzNativeContentDisablesBlackInsertion() {
        val scheduler = BfiCadenceScheduler()
        val plan = scheduler.plan(0, 120f)
        assertFalse(plan.bfiActive)
        assertTrue(plan.lit)
        assertFalse(plan.blackFrame)
        assertClose(1f, plan.dutyCycle)
        assertClose(1f, plan.desiredBoost)
        assertClose(1f, plan.appliedBoost)
        assertFalse(plan.photosensitivityWarning)
        assertClose(525f, plan.compensatedPeakNits, 0.01f)
        assertTrue(scheduler.cadencePattern(120f, ticks = 4).all { it })
        assertClose(1f, scheduler.dutyCycle(120f))
        assertEquals(7L, scheduler.plan(7, 120f).sourceFrameIndex)
    }

    @Test
    fun bfi_disabledOrFlickerSafetySuppressesStrobing() {
        val scheduler = BfiCadenceScheduler()
        val disabled = scheduler.plan(1, 60f, bfiEnabled = false)
        assertFalse(disabled.bfiActive)
        assertTrue(disabled.lit)
        assertFalse(disabled.blackFrame)
        assertFalse(disabled.flickerSafetySuppressed)
        assertFalse(disabled.photosensitivityWarning)
        assertClose(1f, disabled.appliedBoost)

        val safe = scheduler.plan(1, 60f, flickerSafetyEnabled = true)
        assertFalse(safe.bfiActive)
        assertTrue(safe.lit)
        assertFalse(safe.blackFrame)
        assertTrue(safe.flickerSafetySuppressed)
        assertFalse(safe.photosensitivityWarning)
        assertClose(1f, safe.dutyCycle)
        assertClose(1f, safe.appliedBoost)
        assertClose(525f, safe.compensatedPeakNits, 0.01f)
        assertTrue(scheduler.cadencePattern(60f, ticks = 10, flickerSafetyEnabled = true).all { it })

        // Safety toggle wins even when BFI is explicitly enabled.
        val safeWithBfi = scheduler.plan(0, 60f, bfiEnabled = true, flickerSafetyEnabled = true)
        assertTrue(safeWithBfi.flickerSafetySuppressed)
        assertFalse(safeWithBfi.bfiActive)
    }

    @Test
    fun bfi_brightnessCompensationRespectsContentNitsAnd1050PanelPeak() {
        val scheduler = BfiCadenceScheduler()
        val lowContent = scheduler.plan(0, 60f, contentPeakNits = 300f)
        assertClose(300f, lowContent.contentPeakNits)
        assertClose(2f, lowContent.appliedBoost, 1e-4f)
        assertClose(600f, lowContent.compensatedPeakNits, 0.01f)
        assertFalse(lowContent.boostCapped)

        val highContent = scheduler.plan(0, 60f, contentPeakNits = 700f)
        assertClose(2f, highContent.desiredBoost, 1e-4f)
        assertClose(1.5f, highContent.appliedBoost, 1e-4f)
        assertClose(1050f, highContent.compensatedPeakNits, 0.01f)
        assertTrue(highContent.boostCapped)

        val maxContent = scheduler.plan(0, 60f, contentPeakNits = 1050f)
        assertClose(1f, maxContent.appliedBoost, 1e-4f)
        assertTrue(maxContent.boostCapped)
        assertClose(1050f, maxContent.compensatedPeakNits, 0.01f)
        assertTrue(maxContent.compensatedPeakNits <= AuraHardwareProfile.PEAK_NITS)

        val overContent = scheduler.plan(0, 60f, contentPeakNits = 5000f)
        assertClose(1050f, overContent.contentPeakNits, 0.01f)
        assertClose(1050f, overContent.compensatedPeakNits, 0.01f)
        assertClose(2f, scheduler.brightnessCompensation(60f), 1e-4f)
        assertClose(2f, scheduler.brightnessCompensation(50f), 1e-4f)
        assertClose(1.5f, scheduler.brightnessCompensation(60f, contentPeakNits = 700f), 1e-4f)
    }

    @Test
    fun bfi_sanitizesInvalidInputsAndClampsSchedulerPeakToAura1050() {
        val scheduler = BfiCadenceScheduler(panelRefreshHz = 120f, peakNits = 5000f)
        val plan = scheduler.plan(-9L, Float.NaN, contentPeakNits = Float.NaN)
        assertEquals(0L, plan.panelTick)
        assertTrue(plan.bfiActive)
        assertTrue(plan.lit)
        assertClose(1050f, plan.compensatedPeakNits, 0.01f)
        assertClose(525f, plan.contentPeakNits, 0.01f)

        val zeroContent = scheduler.plan(0, 60f, contentPeakNits = 0f)
        assertTrue(zeroContent.contentPeakNits >= 1f)
        assertTrue(zeroContent.compensatedPeakNits <= 1050f)

        val negativeContent = scheduler.plan(0, 60f, contentPeakNits = -100f)
        assertTrue(negativeContent.contentPeakNits >= 1f)

        val lowRefresh = BfiCadenceScheduler(panelRefreshHz = 60f)
        val lowPlan = lowRefresh.plan(0, 60f)
        assertFalse(lowPlan.bfiActive)
        assertClose(1050f, BfiCadenceScheduler.MAX_COMPENSATED_NITS)
        assertClose(1f, BfiCadenceScheduler.DEFAULT_PANEL_HZ / 120f)
    }

    @Test
    fun bfi_litTicksMatchSourceFrameBounds() {
        val scheduler = BfiCadenceScheduler()
        var lastSource = -1L
        var litInFrame = 0
        var frames = 0
        for (tick in 0L until 240L) {
            val plan = scheduler.plan(tick, 60f)
            if (plan.sourceFrameIndex != lastSource) {
                if (lastSource >= 0L) {
                    assertEquals("each 60Hz frame has exactly one lit tick", 1, litInFrame)
                    frames++
                }
                lastSource = plan.sourceFrameIndex
                litInFrame = 0
            }
            if (plan.lit) litInFrame++
        }
        assertEquals(1, litInFrame)
        assertEquals(119, frames)
    }

    // ── Engine state, presets & updates ─────────────────────────────────────

    @Test
    fun engine_initialStateDefaultsToNesWithFullSetup() {
        val engine = RetroCrtArcadeEngine()
        val state = engine.state.value
        assertEquals(RetroConsoleSystem.NES, state.system)
        assertEquals(CrtPhosphorMask.SHADOW_MASK_SLOT, state.phosphorMask)
        assertEquals(ArcadeCabinetBezel.WOODGRAIN_80S, state.bezel)
        assertEquals(RetroConsoleSystem.NES.defaultShaderParams().normalized(), state.shaderParams)
        assertEquals(1920, state.targetWidth)
        assertEquals(1200, state.targetHeight)
        assertFalse(state.allowOverscanCrop)
        assertFalse(state.palModeEnabled)
        assertFalse(state.flickerSafetyEnabled)
        assertClose(525f, state.contentPeakNits, 0.01f)
        assertEquals(5, state.scale.scaleFactor)
        assertEquals(1280, state.scale.viewportWidth)
        assertEquals(1200, state.scale.viewportHeight)
        assertEquals(320, state.scale.viewportX)
        assertEquals(0L, state.bfiTick)
        assertTrue(state.bfiActive)
        assertTrue(state.bfiLit)
        assertTrue(state.bfiRequested)
        assertClose(2f, state.brightnessBoost, 0.01f)
        assertTrue(state.photosensitivityWarning)
        assertClose(0f, state.additiveBlackFloor)
        assertFalse(state.isTateRotated)
        assertEquals(state, engine.current)
    }

    @Test
    fun engine_initialTateStateRotatesAndUsesArcadeDefaults() {
        val engine = RetroCrtArcadeEngine(initialSystem = RetroConsoleSystem.ARCADE_TATE)
        val state = engine.state.value
        assertEquals(RetroConsoleSystem.ARCADE_TATE, state.system)
        assertEquals(CrtPhosphorMask.DOT_TRIAD_PVM, state.phosphorMask)
        assertEquals(ArcadeCabinetBezel.NEON_TOKYO_CANDY, state.bezel)
        assertEquals(240, state.shaderParams.scanlineCount)
        assertTrue(state.isTateRotated)
        assertEquals(90, state.scale.rotationDegrees)
        assertEquals(5, state.scale.scaleFactor)
        assertEquals(1600, state.scale.viewportWidth)
        assertEquals(1200, state.scale.viewportHeight)
        assertEquals(160, state.scale.viewportX)
        assertClose(0f, state.scale.darErrorPercent, 0.01f)
        assertTrue(state.summaryLabel.contains("TATE 90°"))
        assertTrue(state.summaryLabel.contains("240×320"))
    }

    @Test
    fun engine_constructorNormalizesOverridesAndClampsTargets() {
        val custom = CrtShaderParams(scanlineIntensity = 5f, scanlineCount = 10, bfi120HzEnabled = false)
        val engine = RetroCrtArcadeEngine(
            initialSystem = RetroConsoleSystem.GBA,
            initialBezel = ArcadeCabinetBezel.CYBER_PRISM_GLASS,
            targetWidth = 10,
            targetHeight = 99999,
            allowOverscanCrop = true,
            initialParams = custom,
            initialMask = CrtPhosphorMask.NONE,
            palModeEnabled = true,
            flickerSafetyEnabled = true,
            contentPeakNits = Float.NaN,
        )
        val state = engine.state.value
        assertEquals(RetroConsoleSystem.GBA, state.system)
        assertEquals(ArcadeCabinetBezel.CYBER_PRISM_GLASS, state.bezel)
        assertEquals(CrtPhosphorMask.NONE, state.phosphorMask)
        assertEquals(RetroCrtArcadeEngine.MIN_TARGET_PX, state.targetWidth)
        assertEquals(RetroCrtArcadeEngine.MAX_TARGET_PX, state.targetHeight)
        assertTrue(state.allowOverscanCrop)
        assertTrue(state.palModeEnabled)
        assertTrue(state.flickerSafetyEnabled)
        assertClose(1f, state.shaderParams.scanlineIntensity)
        assertEquals(120, state.shaderParams.scanlineCount)
        assertFalse(state.bfiRequested)
        assertClose(AuraHardwareProfile.PEAK_NITS / 2f, state.contentPeakNits, 0.01f)
        assertFalse(state.bfiActive)
        assertTrue(state.lastBfiFrame?.flickerSafetySuppressed == false)
        assertClose(50f, state.effectiveRefreshHz)
        assertTrue(state.summaryLabel.contains("PAL 50Hz"))
    }

    @Test
    fun engine_selectSystemResetsPresetOrPreservesUserTuning() {
        val engine = RetroCrtArcadeEngine()
        val gba = engine.selectSystem(RetroConsoleSystem.GBA)
        assertEquals(RetroConsoleSystem.GBA, gba.system)
        assertEquals(CrtPhosphorMask.LCD_SUBPIXEL_GBA, gba.phosphorMask)
        assertEquals(ArcadeCabinetBezel.BEZEL_FREE_ADDITIVE, gba.bezel)
        assertEquals(160, gba.shaderParams.scanlineCount)
        assertEquals(7, gba.scale.scaleFactor)
        assertClose(0.35f, gba.shaderParams.scanlineIntensity)
        assertTrue(gba.bezel.additiveTransparent)

        // Keep user tuning while changing geometry only.
        engine.setScanlineIntensity(0.9f)
        engine.setBezel(ArcadeCabinetBezel.SONY_PVM_20M4U)
        val psp = engine.selectSystem(
            RetroConsoleSystem.PSP,
            resetShaderPreset = false,
            resetBezel = false,
            resetPhosphorMask = false,
        )
        assertEquals(RetroConsoleSystem.PSP, psp.system)
        assertClose(0.9f, psp.shaderParams.scanlineIntensity)
        assertEquals(160, psp.shaderParams.scanlineCount)
        assertEquals(CrtPhosphorMask.LCD_SUBPIXEL_GBA, psp.phosphorMask)
        assertEquals(ArcadeCabinetBezel.SONY_PVM_20M4U, psp.bezel)
        assertEquals(4, psp.scale.scaleFactor)

        val tate = engine.selectSystem(RetroConsoleSystem.ARCADE_TATE)
        assertTrue(tate.isTateRotated)
        assertEquals(CrtPhosphorMask.DOT_TRIAD_PVM, tate.phosphorMask)
        assertEquals(1600, tate.scale.viewportWidth)
        assertTrue(tate.summaryLabel.contains("Arcade TATE"))
    }

    @Test
    fun engine_setShaderParamsAndSettersClampEverything() {
        val engine = RetroCrtArcadeEngine()
        val high = engine.setShaderParams(
            CrtShaderParams(
                scanlineIntensity = 3f,
                scanlineCount = 9999,
                bloomStrength = 7f,
                halationRadius = 99f,
                barrelCurvatureX = 1f,
                barrelCurvatureY = 1f,
                vignetteStrength = 2f,
                convergenceShiftPx = 20f,
                phosphorPersistenceMs = 500f,
                additiveBlackFloor = 0.2f,
            ),
        )
        assertClose(1f, high.shaderParams.scanlineIntensity)
        assertEquals(1200, high.shaderParams.scanlineCount)
        assertClose(2f, high.shaderParams.bloomStrength)
        assertClose(16f, high.shaderParams.halationRadius)
        assertClose(0.35f, high.shaderParams.barrelCurvatureX)
        assertClose(0.35f, high.shaderParams.barrelCurvatureY)
        assertClose(1f, high.shaderParams.vignetteStrength)
        assertClose(8f, high.shaderParams.convergenceShiftPx)
        assertClose(100f, high.shaderParams.phosphorPersistenceMs)
        assertClose(0f, high.shaderParams.additiveBlackFloor)

        assertClose(0.42f, engine.setScanlineIntensity(0.42f).shaderParams.scanlineIntensity)
        assertEquals(224, engine.setScanlineCount(224).shaderParams.scanlineCount)
        assertEquals(120, engine.setScanlineCount(-5).shaderParams.scanlineCount)
        assertClose(0.8f, engine.setBloomStrength(0.8f).shaderParams.bloomStrength)
        assertClose(6f, engine.setHalationRadius(6f).shaderParams.halationRadius)
        val curved = engine.setBarrelCurvature(0.12f, 0.03f)
        assertClose(0.12f, curved.shaderParams.barrelCurvatureX)
        assertClose(0.03f, curved.shaderParams.barrelCurvatureY)
        val sameCurve = engine.setBarrelCurvature(0.07f)
        assertClose(0.07f, sameCurve.shaderParams.barrelCurvatureX)
        assertClose(0.07f, sameCurve.shaderParams.barrelCurvatureY)
        assertClose(0.6f, engine.setVignetteStrength(0.6f).shaderParams.vignetteStrength)
        assertClose(1.25f, engine.setConvergenceShift(1.25f).shaderParams.convergenceShiftPx)
        assertClose(21f, engine.setPhosphorPersistenceMs(21f).shaderParams.phosphorPersistenceMs)

        val updated = engine.updateShaderParams { it.copy(scanlineIntensity = 0.2f, bloomStrength = 0.1f) }
        assertClose(0.2f, updated.shaderParams.scanlineIntensity)
        assertClose(0.1f, updated.shaderParams.bloomStrength)
        assertEquals(updated.shaderParams, updated.shaderParams.normalized())
        assertEquals(updated, engine.current)
    }

    @Test
    fun engine_maskBezelResolutionAndOverscanUpdates() {
        val engine = RetroCrtArcadeEngine(initialSystem = RetroConsoleSystem.GBA)
        assertEquals(7, engine.current.scale.scaleFactor)

        val cropped = engine.setAllowOverscanCrop(true)
        assertEquals(8, cropped.scale.scaleFactor)
        assertEquals(1920, cropped.scale.viewportWidth)
        assertEquals(1200, cropped.scale.viewportHeight)
        assertTrue(cropped.scale.overscanCropped)
        assertClose(6.6667f, cropped.scale.darErrorPercent, 0.01f)

        val uncropped = engine.setAllowOverscanCrop(false)
        assertEquals(7, uncropped.scale.scaleFactor)
        assertEquals(1680, uncropped.scale.viewportWidth)

        val mask = engine.setPhosphorMask(CrtPhosphorMask.NONE)
        assertEquals(CrtPhosphorMask.NONE, mask.phosphorMask)
        val bezel = engine.setBezel(ArcadeCabinetBezel.NEON_TOKYO_CANDY)
        assertEquals(ArcadeCabinetBezel.NEON_TOKYO_CANDY, bezel.bezel)

        val resized = engine.setTargetResolution(2560, 1440)
        assertEquals(2560, resized.targetWidth)
        assertEquals(1440, resized.targetHeight)
        // GBA 240×160 → min(10, 9) = 9× → 2160×1440 centered at x = 200.
        assertEquals(9, resized.scale.scaleFactor)
        assertEquals(2160, resized.scale.viewportWidth)
        assertEquals(1440, resized.scale.viewportHeight)
        assertEquals(200, resized.scale.viewportX)
        assertEquals(0, resized.scale.viewportY)

        val clampedSmall = engine.setTargetResolution(-50, 0)
        assertEquals(RetroCrtArcadeEngine.MIN_TARGET_PX, clampedSmall.targetWidth)
        assertEquals(RetroCrtArcadeEngine.MIN_TARGET_PX, clampedSmall.targetHeight)
        assertEquals(1, clampedSmall.scale.scaleFactor)
        assertEquals(64, clampedSmall.scale.viewportWidth)
        assertEquals(64, clampedSmall.scale.viewportHeight)

        val clampedBig = engine.setTargetResolution(99999, 99999)
        assertEquals(RetroCrtArcadeEngine.MAX_TARGET_PX, clampedBig.targetWidth)
    }

    @Test
    fun engine_computeScaleIsPureQueryAndUsesBounds() {
        val engine = RetroCrtArcadeEngine()
        val custom = engine.computeScale(RetroConsoleSystem.ARCADE_TATE, targetWidth = 1280, targetHeight = 720)
        assertTrue(custom.rotated)
        // Effective 320×240 into 1280×720: min(4, 3) = 3 → 960×720.
        assertEquals(3, custom.scaleFactor)
        assertEquals(960, custom.viewportWidth)
        assertEquals(720, custom.viewportHeight)
        assertEquals(160, custom.viewportX)
        assertEquals(0, custom.viewportY)
        // State is untouched by the query.
        assertEquals(RetroConsoleSystem.NES, engine.current.system)
        assertEquals(5, engine.current.scale.scaleFactor)

        val clamped = engine.computeScale(RetroConsoleSystem.NES, targetWidth = 1, targetHeight = 1)
        assertEquals(RetroCrtArcadeEngine.MIN_TARGET_PX, clamped.targetWidth)
        assertEquals(RetroCrtArcadeEngine.MIN_TARGET_PX, clamped.targetHeight)
    }

    // ── Engine BFI integration ──────────────────────────────────────────────

    @Test
    fun engine_advanceBfiTickAlternatesFramesAndResets() {
        val engine = RetroCrtArcadeEngine(initialSystem = RetroConsoleSystem.DREAMCAST)
        val tick0 = engine.current.lastBfiFrame!!
        assertTrue(tick0.lit)
        assertTrue(tick0.bfiActive)
        assertEquals(0L, tick0.panelTick)
        assertTrue(engine.current.bfiLit)

        val tick1 = engine.advanceBfiTick()
        assertFalse(tick1.lit)
        assertTrue(tick1.blackFrame)
        assertEquals(1L, tick1.panelTick)
        assertEquals(1L, engine.current.bfiTick)
        assertFalse(engine.current.bfiLit)
        assertClose(0f, tick1.litGain)

        val tick2 = engine.nextBfiFrame()
        assertTrue(tick2.lit)
        assertEquals(2L, tick2.panelTick)
        assertEquals(2L, engine.current.bfiTick)

        val tick5 = engine.advanceBfiTick(3)
        assertEquals(5L, tick5.panelTick)
        assertFalse(tick5.lit)
        assertTrue(tick5.blackFrame)

        val tick6 = engine.advanceBfiTick(1)
        assertEquals(6L, tick6.panelTick)
        assertTrue(tick6.lit)

        val noStep = engine.advanceBfiTick(-4)
        assertEquals(6L, noStep.panelTick)
        assertEquals(6L, engine.current.bfiTick)

        val reset = engine.resetBfiCadence()
        assertEquals(0L, reset.bfiTick)
        assertTrue(reset.lastBfiFrame!!.lit)
        assertTrue(reset.lastBfiFrame!!.bfiActive)
    }

    @Test
    fun engine_bfiToggleSafetyToggleAndPalMode() {
        val engine = RetroCrtArcadeEngine(initialSystem = RetroConsoleSystem.DREAMCAST)
        val off = engine.setBfiEnabled(false)
        assertFalse(off.bfiRequested)
        assertFalse(off.bfiActive)
        assertTrue(off.bfiLit)
        assertFalse(off.lastBfiFrame!!.bfiActive)
        assertFalse(off.photosensitivityWarning)
        assertEquals(0f, engine.packShaderUniforms()[RetroCrtArcadeEngine.U_BFI_ENABLED], 0f)

        val on = engine.setBfiEnabled(true)
        assertTrue(on.bfiActive)
        assertEquals(1f, engine.packShaderUniforms()[RetroCrtArcadeEngine.U_BFI_ENABLED], 0f)

        val guarded = engine.setFlickerSafetyEnabled(true)
        assertTrue(guarded.flickerSafetyEnabled)
        assertFalse(guarded.bfiActive)
        assertTrue(guarded.bfiLit)
        assertTrue(guarded.lastBfiFrame!!.flickerSafetySuppressed)
        assertFalse(guarded.photosensitivityWarning)
        assertTrue(guarded.bfiRequested)
        assertEquals(1f, guarded.lastBfiFrame!!.compensatedPeakNits / guarded.contentPeakNits, 0.01f)

        val toggled = engine.toggleFlickerSafety()
        assertFalse(toggled.flickerSafetyEnabled)
        assertTrue(toggled.bfiActive)

        val epilepsy = engine.setEpilepsySafetyEnabled(true)
        assertTrue(epilepsy.flickerSafetyEnabled)
        assertFalse(epilepsy.bfiActive)
        val cleared = engine.setFlickerSafetyEnabled(false)
        assertTrue(cleared.bfiActive)

        val pal = engine.setPalMode(true)
        assertTrue(pal.palModeEnabled)
        assertClose(50f, pal.effectiveRefreshHz)
        assertTrue(pal.lastBfiFrame!!.bfiActive)
        assertClose(2.4f, pal.lastBfiFrame!!.desiredBoost, 1e-3f)
        assertClose(2f, pal.lastBfiFrame!!.appliedBoost, 1e-3f)
        assertClose(1050f, pal.lastBfiFrame!!.compensatedPeakNits, 0.01f)
        assertTrue(pal.summaryLabel.contains("PAL 50Hz"))

        val ntsc = engine.setPalMode(false)
        assertFalse(ntsc.palModeEnabled)
        assertClose(60f, ntsc.effectiveRefreshHz)
        assertFalse(ntsc.summaryLabel.contains("PAL 50Hz"))
    }

    @Test
    fun engine_contentPeakNitsAndPlanQuery() {
        val engine = RetroCrtArcadeEngine(initialSystem = RetroConsoleSystem.DREAMCAST)
        val dim = engine.setContentPeakNits(300f)
        assertClose(300f, dim.contentPeakNits)
        assertClose(600f, dim.compensatedPeakNits, 0.01f)
        assertClose(2f, dim.brightnessBoost, 1e-4f)

        val clampedHigh = engine.setContentPeakNits(5000f)
        assertClose(1050f, clampedHigh.contentPeakNits, 0.01f)
        assertClose(1050f, clampedHigh.compensatedPeakNits, 0.01f)

        val low = engine.setContentPeakNits(-100f)
        assertTrue(low.contentPeakNits >= 1f)
        assertTrue(low.compensatedPeakNits <= 1050f)

        // Pure query does not mutate the cadence cursor.
        engine.resetBfiCadence()
        val blackQuery = engine.planBfiFrame(panelTick = 1L)
        assertFalse(blackQuery.lit)
        assertEquals(0L, engine.current.bfiTick)
        assertTrue(engine.current.lastBfiFrame!!.lit)

        val manual = engine.planBfiFrame(
            panelTick = 1L,
            nativeRefreshHz = 50f,
            bfiEnabled = false,
            flickerSafetyEnabled = false,
        )
        assertFalse(manual.bfiActive)
        assertTrue(manual.lit)
    }

    @Test
    fun engine_packShaderUniformsMatchesLayoutForNes() {
        val engine = RetroCrtArcadeEngine()
        val u = engine.packShaderUniforms()
        assertEquals(32, u.size)
        assertEquals(RetroCrtArcadeEngine.UNIFORM_FLOAT_COUNT, u.size)
        assertEquals(32, RetroCrtArcadeEngine.UNIFORM_NAMES.size)
        assertEquals(32, RetroCrtArcadeEngine.UNIFORM_NAMES.toSet().size)
        assertEquals(8, RetroCrtArcadeEngine.UNIFORM_VEC4_COUNT)

        assertClose(0.55f, u[RetroCrtArcadeEngine.U_SCANLINE_INTENSITY])
        assertClose(240f, u[RetroCrtArcadeEngine.U_SCANLINE_COUNT])
        assertClose(0.35f, u[RetroCrtArcadeEngine.U_BLOOM_STRENGTH])
        assertClose(4.5f, u[RetroCrtArcadeEngine.U_HALATION_RADIUS])
        assertClose(0.045f, u[RetroCrtArcadeEngine.U_BARREL_CURVATURE_X])
        assertClose(0.045f, u[RetroCrtArcadeEngine.U_BARREL_CURVATURE_Y])
        assertClose(0.3f, u[RetroCrtArcadeEngine.U_VIGNETTE_STRENGTH])
        assertClose(0.5f, u[RetroCrtArcadeEngine.U_CONVERGENCE_SHIFT_PX])
        assertClose(16.7f, u[RetroCrtArcadeEngine.U_PHOSPHOR_PERSISTENCE_MS], 0.001f)
        assertEquals(0f, u[RetroCrtArcadeEngine.U_ADDITIVE_BLACK_FLOOR], 0f)
        assertEquals(1f, u[RetroCrtArcadeEngine.U_BFI_ENABLED], 0f)
        assertEquals(CrtPhosphorMask.SHADOW_MASK_SLOT.ordinal.toFloat(), u[RetroCrtArcadeEngine.U_PHOSPHOR_MASK_CODE])
        assertEquals(256f, u[RetroCrtArcadeEngine.U_NATIVE_WIDTH], 0f)
        assertEquals(240f, u[RetroCrtArcadeEngine.U_NATIVE_HEIGHT], 0f)
        assertEquals(320f, u[RetroCrtArcadeEngine.U_VIEWPORT_X], 0f)
        assertEquals(0f, u[RetroCrtArcadeEngine.U_VIEWPORT_Y], 0f)
        assertEquals(1280f, u[RetroCrtArcadeEngine.U_VIEWPORT_WIDTH], 0f)
        assertEquals(1200f, u[RetroCrtArcadeEngine.U_VIEWPORT_HEIGHT], 0f)
        assertEquals(0f, u[RetroCrtArcadeEngine.U_ROTATION_RADIANS], 0f)
        assertEquals(5f, u[RetroCrtArcadeEngine.U_SCALE_FACTOR], 0f)
        assertClose(8f / 7f, u[RetroCrtArcadeEngine.U_PIXEL_ASPECT_RATIO], 1e-4f)
        assertClose(4f / 3f, u[RetroCrtArcadeEngine.U_DISPLAY_ASPECT_RATIO], 1e-4f)
        assertEquals(1920f, u[RetroCrtArcadeEngine.U_TARGET_WIDTH], 0f)
        assertEquals(1200f, u[RetroCrtArcadeEngine.U_TARGET_HEIGHT], 0f)
        assertEquals(52f, u[RetroCrtArcadeEngine.U_BEZEL_BORDER_PX], 0f)
        assertEquals(22f, u[RetroCrtArcadeEngine.U_BEZEL_CORNER_RADIUS_PX], 0f)
        assertClose(0x8B / 255f, u[RetroCrtArcadeEngine.U_BEZEL_ACCENT_R], 1e-4f)
        assertClose(0x5A / 255f, u[RetroCrtArcadeEngine.U_BEZEL_ACCENT_G], 1e-4f)
        assertClose(0x2B / 255f, u[RetroCrtArcadeEngine.U_BEZEL_ACCENT_B], 1e-4f)
        assertClose(0.08f, u[RetroCrtArcadeEngine.U_BEZEL_GLASS_REFLECTION])
        assertEquals(0f, u[RetroCrtArcadeEngine.U_BEZEL_ADDITIVE_FLAG], 0f)
        assertEquals(1f, u[RetroCrtArcadeEngine.U_BFI_LIT], 0f)

        // Companion static pack matches the instance pack.
        val packedAgain = RetroCrtArcadeEngine.packShaderUniforms(engine.current)
        assertTrue(u.contentEquals(packedAgain))
    }

    @Test
    fun engine_packShaderUniformsReflectsTateRotationBezelAndBlackFrame() {
        val engine = RetroCrtArcadeEngine(initialSystem = RetroConsoleSystem.ARCADE_TATE)
        val tate = engine.packShaderUniforms()
        assertEquals(240f, tate[RetroCrtArcadeEngine.U_NATIVE_WIDTH], 0f)
        assertEquals(320f, tate[RetroCrtArcadeEngine.U_NATIVE_HEIGHT], 0f)
        assertEquals(160f, tate[RetroCrtArcadeEngine.U_VIEWPORT_X], 0f)
        assertEquals(1600f, tate[RetroCrtArcadeEngine.U_VIEWPORT_WIDTH], 0f)
        assertEquals(1200f, tate[RetroCrtArcadeEngine.U_VIEWPORT_HEIGHT], 0f)
        assertClose((PI / 2.0).toFloat(), tate[RetroCrtArcadeEngine.U_ROTATION_RADIANS], 1e-5f)
        assertEquals(CrtPhosphorMask.DOT_TRIAD_PVM.ordinal.toFloat(), tate[RetroCrtArcadeEngine.U_PHOSPHOR_MASK_CODE])
        assertEquals(1f, tate[RetroCrtArcadeEngine.U_BFI_LIT], 0f)
        assertClose(44f, tate[RetroCrtArcadeEngine.U_BEZEL_BORDER_PX])
        assertClose(28f, tate[RetroCrtArcadeEngine.U_BEZEL_CORNER_RADIUS_PX])
        assertClose(1f, tate[RetroCrtArcadeEngine.U_BEZEL_ACCENT_R], 1e-4f)
        assertClose(0x2E / 255f, tate[RetroCrtArcadeEngine.U_BEZEL_ACCENT_G], 1e-4f)
        assertClose(0x88 / 255f, tate[RetroCrtArcadeEngine.U_BEZEL_ACCENT_B], 1e-4f)
        assertClose(0.35f, tate[RetroCrtArcadeEngine.U_BEZEL_GLASS_REFLECTION])
        assertEquals(0f, tate[RetroCrtArcadeEngine.U_BEZEL_ADDITIVE_FLAG], 0f)

        val blackTick = engine.advanceBfiTick()
        assertTrue(blackTick.blackFrame)
        val packed = engine.packShaderUniforms()
        assertEquals(0f, packed[RetroCrtArcadeEngine.U_BFI_LIT], 0f)

        val additive = RetroCrtArcadeEngine(initialSystem = RetroConsoleSystem.GBA)
        val u = additive.packShaderUniforms()
        assertEquals(0f, u[RetroCrtArcadeEngine.U_BEZEL_BORDER_PX], 0f)
        assertEquals(0f, u[RetroCrtArcadeEngine.U_BEZEL_CORNER_RADIUS_PX], 0f)
        assertEquals(0f, u[RetroCrtArcadeEngine.U_BEZEL_ACCENT_R], 0f)
        assertEquals(0f, u[RetroCrtArcadeEngine.U_BEZEL_ACCENT_G], 0f)
        assertEquals(0f, u[RetroCrtArcadeEngine.U_BEZEL_ACCENT_B], 0f)
        assertEquals(0f, u[RetroCrtArcadeEngine.U_BEZEL_GLASS_REFLECTION], 0f)
        assertEquals(1f, u[RetroCrtArcadeEngine.U_BEZEL_ADDITIVE_FLAG], 0f)

        // Black floor remains 0 even when a raw state tries to raise it.
        val tampered = engine.current.copy(
            shaderParams = engine.current.shaderParams.copy(additiveBlackFloor = 0.3f),
        )
        assertEquals(0f, RetroCrtArcadeEngine.packShaderUniforms(tampered)[RetroCrtArcadeEngine.U_ADDITIVE_BLACK_FLOOR], 0f)
    }

    @Test
    fun shaderUniformBlocksAndNamesStayInSyncWithPacking() {
        val glsl = RetroCrtArcadeEngine.GLSL_UNIFORM_BLOCK
        val wgsl = RetroCrtArcadeEngine.WGSL_UNIFORM_BLOCK
        assertEquals(8, glsl.split("vec4").size - 1)
        assertEquals(8, wgsl.split("vec4<f32>").size - 1)
        assertTrue(glsl.contains("std140"))
        assertTrue(glsl.contains("uScanlineParams"))
        assertTrue(glsl.contains("uBezelAdditive"))
        assertTrue(wgsl.contains("RetroCrtUniforms"))
        assertTrue(wgsl.contains("@group(0) @binding(0)"))
        assertTrue(wgsl.contains("u_bezel_additive"))
        assertEquals("uScanlineIntensity", RetroCrtArcadeEngine.uniformName(0))
        assertEquals("uBfiLit", RetroCrtArcadeEngine.uniformName(31))
        assertEquals("unknown", RetroCrtArcadeEngine.uniformName(32))
        assertEquals("unknown", RetroCrtArcadeEngine.uniformName(-1))
    }

    @Test
    fun engine_distortCurrentUvTracksBarrelParams() {
        val engine = RetroCrtArcadeEngine(initialSystem = RetroConsoleSystem.GBA)
        val center = engine.distortCurrentUv(0.5f, 0.5f)
        assertClose(0.5f, center.first, 1e-6f)
        assertClose(0.5f, center.second, 1e-6f)
        val before = engine.distortCurrentUv(0f, 0f)
        assertClose(-0.005f, before.first, 1e-5f)
        engine.setBarrelCurvature(0.2f, 0.2f)
        val after = engine.distortCurrentUv(0f, 0f)
        assertClose(-0.1f, after.first, 1e-5f)
        assertClose(-0.1f, after.second, 1e-5f)
        val flatState = engine.setBarrelCurvature(0f, 0f)
        assertEquals(7, flatState.scale.scaleFactor)
        val flat = engine.distortCurrentUv(0.25f, 0.75f)
        assertEquals(0.25f to 0.75f, flat)
    }

    @Test
    fun engine_summaryLabelReflectsCurrentPresetAndBezel() {
        val engine = RetroCrtArcadeEngine()
        val label = engine.current.summaryLabel
        assertTrue(label.contains("Nintendo Entertainment System"))
        assertTrue(label.contains("256×240"))
        assertTrue(label.contains("59.94Hz"))
        assertTrue(label.contains("5× (1280×1200)"))
        assertTrue(label.contains("Shadow Mask (Slot)"))
        assertTrue(label.contains("Woodgrain '80s"))

        engine.selectSystem(RetroConsoleSystem.DREAMCAST)
        val dream = engine.current.summaryLabel
        assertTrue(dream.contains("Sega Dreamcast"))
        assertTrue(dream.contains("640×480"))
        assertTrue(dream.contains("60.0Hz"))
        assertTrue(dream.contains("2× (1280×960)"))
        assertTrue(dream.contains("Cyber Prism Glass"))
        assertFalse(dream.contains("TATE"))
    }

    @Test
    fun serialization_roundTripsPresetsParamsMasksAndBezels() {
        for (system in RetroConsoleSystem.entries) {
            val encoded = json.encodeToString(system)
            assertEquals("\"${system.name}\"", encoded)
            assertEquals(system, json.decodeFromString<RetroConsoleSystem>(encoded))
        }
        for (mask in CrtPhosphorMask.entries) {
            assertEquals(mask, json.decodeFromString<CrtPhosphorMask>(json.encodeToString(mask)))
        }
        for (bezel in ArcadeCabinetBezel.entries) {
            assertEquals(bezel, json.decodeFromString<ArcadeCabinetBezel>(json.encodeToString(bezel)))
        }

        val params = CrtShaderParams(
            scanlineIntensity = 0.73f,
            scanlineCount = 224,
            bloomStrength = 0.6f,
            halationRadius = 6.5f,
            barrelCurvatureX = 0.09f,
            barrelCurvatureY = 0.07f,
            vignetteStrength = 0.44f,
            convergenceShiftPx = 0.8f,
            phosphorPersistenceMs = 19f,
            bfi120HzEnabled = false,
            additiveBlackFloor = 0.15f,
        )
        val encoded = json.encodeToString(params)
        val decoded = json.decodeFromString<CrtShaderParams>(encoded)
        assertEquals(params, decoded)
        assertEquals(224, decoded.scanlineCount)
        assertFalse(decoded.bfi120HzEnabled)
        assertTrue(encoded.contains("scanlineIntensity"))
        assertTrue(encoded.contains("bfi120HzEnabled"))

        val tolerant = json.decodeFromString<CrtShaderParams>(
            """{"scanlineIntensity":0.5,"scanlineCount":240,"unknownFutureField":true}""",
        )
        assertClose(0.5f, tolerant.scanlineIntensity)
        assertClose(CrtShaderParams().bloomStrength, tolerant.bloomStrength)
    }

    @Test
    fun serialization_enumCollectionsRoundTrip() {
        val systems = RetroConsoleSystem.entries.toList()
        val encodedSystems = json.encodeToString(systems)
        assertEquals(systems, json.decodeFromString<List<RetroConsoleSystem>>(encodedSystems))
        val masks = CrtPhosphorMask.entries.toList()
        assertEquals(masks, json.decodeFromString<List<CrtPhosphorMask>>(json.encodeToString(masks)))
        val bezels = ArcadeCabinetBezel.entries.toList()
        assertEquals(bezels, json.decodeFromString<List<ArcadeCabinetBezel>>(json.encodeToString(bezels)))
    }

    @Test
    fun engine_stateFlowEmitsEachUpdateAndRetainsLatest() {
        val engine = RetroCrtArcadeEngine()
        val seen = mutableListOf<RetroArcadeState>()
        seen += engine.state.value
        seen += engine.setScanlineIntensity(0.8f)
        engine.advanceBfiTick()
        seen += engine.state.value
        seen += engine.selectSystem(RetroConsoleSystem.SNES, resetShaderPreset = false)
        seen += engine.setBezel(ArcadeCabinetBezel.CYBER_PRISM_GLASS)
        assertEquals(5, seen.size)
        assertNotEquals(seen[0], seen[1])
        assertNotEquals(seen[1], seen[2])
        assertNotEquals(seen[2], seen[3])
        assertNotEquals(seen[3], seen[4])
        assertEquals(seen.last(), engine.state.value)
        assertEquals(RetroConsoleSystem.SNES, engine.current.system)
        assertTrue(engine.current.bezel == ArcadeCabinetBezel.CYBER_PRISM_GLASS)
        assertClose(0.8f, engine.current.shaderParams.scanlineIntensity)
    }
}
