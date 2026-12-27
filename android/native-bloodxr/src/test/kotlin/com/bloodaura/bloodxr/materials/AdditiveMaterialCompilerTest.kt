package com.bloodaura.bloodxr.materials

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AdditiveMaterialCompilerTest {

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private fun linearSpec(
        base: RgbColor = RgbColor(0.25f, 0.5f, 0.75f),
        emissive: RgbColor = RgbColor(0.1f, 0.2f, 0.3f),
        roughness: Float = 0.4f,
        metallic: Float = 0.6f,
        fresnelRimStrength: Float = 0.7f,
        fresnelPower: Float = 2.5f,
        opacity: Float = 0.8f,
        blendMode: AdditiveBlendMode = AdditiveBlendMode.PREMULTIPLIED_GLASS,
    ): AdditiveMaterialSpec = AdditiveMaterialSpec(
        baseColorRgb = base,
        emissiveRgb = emissive,
        roughness = roughness,
        metallic = metallic,
        fresnelRimStrength = fresnelRimStrength,
        fresnelPower = fresnelPower,
        opacity = opacity,
        blendMode = blendMode,
        colorSpace = MaterialColorSpace.LINEAR,
    )

    private fun srgbSpec(
        base: RgbColor = RgbColor(0.5f, 0.5f, 0.5f),
        emissive: RgbColor = RgbColor(0.25f, 0.5f, 1.0f),
        roughness: Float = 0.3f,
        metallic: Float = 0.2f,
        fresnelRimStrength: Float = 0.5f,
        fresnelPower: Float = 3.0f,
        opacity: Float = 0.9f,
        blendMode: AdditiveBlendMode = AdditiveBlendMode.ADDITIVE_HOLOGRAM,
    ): AdditiveMaterialSpec = AdditiveMaterialSpec(
        baseColorRgb = base,
        emissiveRgb = emissive,
        roughness = roughness,
        metallic = metallic,
        fresnelRimStrength = fresnelRimStrength,
        fresnelPower = fresnelPower,
        opacity = opacity,
        blendMode = blendMode,
        colorSpace = MaterialColorSpace.SRGB,
    )

    private fun packedLuminance(uniforms: FloatArray, offset: Int = 0): Float =
        AdditiveMaterialCompiler.LUMINANCE_WEIGHT_R * uniforms[offset] +
            AdditiveMaterialCompiler.LUMINANCE_WEIGHT_G * uniforms[offset + 1] +
            AdditiveMaterialCompiler.LUMINANCE_WEIGHT_B * uniforms[offset + 2]

    // ---------------------------------------------------------------------
    // Presets
    // ---------------------------------------------------------------------

    @Test
    fun presets_containsAllSixCuratedMaterialsInOrder() {
        assertEquals(
            listOf(
                AdditiveMaterialPreset.BLOOD_CRIMSON_PRISM,
                AdditiveMaterialPreset.PRISM_CYAN_GLASS,
                AdditiveMaterialPreset.OBSIDIAN_RIM_CARD,
                AdditiveMaterialPreset.SOLAR_GOLD_EMBER,
                AdditiveMaterialPreset.ZEN_JADE_MIST,
                AdditiveMaterialPreset.PURE_TRANSPARENT_VOID,
            ),
            AdditiveMaterialPreset.entries.toList(),
        )
    }

    @Test
    fun pureTransparentVoidPreset_hasZeroRgbaAndCompilesToAllZeros() {
        val spec = AdditiveMaterialPreset.PURE_TRANSPARENT_VOID.spec
        assertEquals(0f, spec.baseColorRgb.r, 0f)
        assertEquals(0f, spec.baseColorRgb.g, 0f)
        assertEquals(0f, spec.baseColorRgb.b, 0f)
        assertEquals(0f, spec.emissiveRgb.r, 0f)
        assertEquals(0f, spec.emissiveRgb.g, 0f)
        assertEquals(0f, spec.emissiveRgb.b, 0f)
        assertEquals(0f, spec.opacity, 0f)
        assertEquals(0f, spec.fresnelRimStrength, 0f)
        assertTrue(AdditiveMaterialCompiler.isPureTransparentVoid(spec))

        for (level in 0..5) {
            val packed = AdditiveMaterialCompiler.compile(spec, level, arAdditiveMode = true)
            assertEquals(16, packed.size)
            for (index in packed.indices) {
                assertEquals("index $index at dim $level", 0f, packed[index], 0f)
            }
            assertArrayEquals(FloatArray(16), packed, 0f)
        }
        assertArrayEquals(FloatArray(16), AdditiveMaterialCompiler.compile(spec, 0, false), 0f)
    }

    @Test
    fun presets_areAllFiniteValidAndDistinctFromVoid() {
        for (preset in AdditiveMaterialPreset.entries) {
            val spec = preset.spec
            assertTrue(preset.name, spec.roughness.isFinite() && spec.roughness in 0f..1f)
            assertTrue(preset.name, spec.metallic.isFinite() && spec.metallic in 0f..1f)
            assertTrue(preset.name, spec.fresnelRimStrength.isFinite() && spec.fresnelRimStrength in 0f..1f)
            assertTrue(preset.name, spec.fresnelPower.isFinite() && spec.fresnelPower in 0f..64f)
            assertTrue(preset.name, spec.opacity.isFinite() && spec.opacity in 0f..1f)
            val packed = AdditiveMaterialCompiler.compile(spec, 0, true)
            assertEquals(16, packed.size)
            assertTrue(preset.name, packed.all { it.isFinite() })
            if (preset != AdditiveMaterialPreset.PURE_TRANSPARENT_VOID) {
                assertTrue(preset.name, spec.opacity > 0f)
                assertFalse(preset.name, AdditiveMaterialCompiler.isPureTransparentVoid(spec))
            }
        }
    }

    @Test
    fun presets_paletteCoversAllDesignedBlendModes() {
        assertEquals(
            AdditiveBlendMode.ADDITIVE_HOLOGRAM,
            AdditiveMaterialPreset.BLOOD_CRIMSON_PRISM.spec.blendMode,
        )
        assertEquals(
            AdditiveBlendMode.PREMULTIPLIED_GLASS,
            AdditiveMaterialPreset.PRISM_CYAN_GLASS.spec.blendMode,
        )
        assertEquals(
            AdditiveBlendMode.RIM_WIREFRAME,
            AdditiveMaterialPreset.OBSIDIAN_RIM_CARD.spec.blendMode,
        )
        assertEquals(
            AdditiveBlendMode.ADDITIVE_HOLOGRAM,
            AdditiveMaterialPreset.SOLAR_GOLD_EMBER.spec.blendMode,
        )
        assertEquals(
            AdditiveBlendMode.PREMULTIPLIED_GLASS,
            AdditiveMaterialPreset.ZEN_JADE_MIST.spec.blendMode,
        )
    }

    @Test
    fun bloodCrimsonPrism_hasCrimsonDominantEmissionAndStrongRim() {
        val spec = AdditiveMaterialPreset.BLOOD_CRIMSON_PRISM.spec
        assertTrue(spec.emissiveRgb.r > spec.emissiveRgb.g)
        assertTrue(spec.emissiveRgb.r > spec.emissiveRgb.b)
        assertTrue(spec.fresnelRimStrength >= 0.8f)
        assertTrue(spec.opacity > 0.85f)
    }

    // ---------------------------------------------------------------------
    // Spec validation
    // ---------------------------------------------------------------------

    @Test
    fun spec_rejectsInvalidRoughness() {
        assertThrows(IllegalArgumentException::class.java) { linearSpec(roughness = -0.01f) }
        assertThrows(IllegalArgumentException::class.java) { linearSpec(roughness = 1.01f) }
        assertThrows(IllegalArgumentException::class.java) { linearSpec(roughness = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) {
            linearSpec(roughness = Float.POSITIVE_INFINITY)
        }
    }

    @Test
    fun spec_rejectsInvalidMetallicAndOpacity() {
        assertThrows(IllegalArgumentException::class.java) { linearSpec(metallic = -0.1f) }
        assertThrows(IllegalArgumentException::class.java) { linearSpec(metallic = 1.1f) }
        assertThrows(IllegalArgumentException::class.java) { linearSpec(metallic = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { linearSpec(opacity = -0.1f) }
        assertThrows(IllegalArgumentException::class.java) { linearSpec(opacity = 1.1f) }
        assertThrows(IllegalArgumentException::class.java) { linearSpec(opacity = Float.NaN) }
    }

    @Test
    fun spec_rejectsInvalidFresnelFields() {
        assertThrows(IllegalArgumentException::class.java) { linearSpec(fresnelRimStrength = -0.1f) }
        assertThrows(IllegalArgumentException::class.java) { linearSpec(fresnelRimStrength = 1.1f) }
        assertThrows(IllegalArgumentException::class.java) { linearSpec(fresnelRimStrength = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { linearSpec(fresnelPower = -0.1f) }
        assertThrows(IllegalArgumentException::class.java) { linearSpec(fresnelPower = 65f) }
        assertThrows(IllegalArgumentException::class.java) { linearSpec(fresnelPower = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) {
            linearSpec(fresnelPower = Float.POSITIVE_INFINITY)
        }
    }

    @Test
    fun spec_defaultsToSrgbColorSpace() {
        val spec = AdditiveMaterialSpec(
            baseColorRgb = RgbColor(0.5f, 0.5f, 0.5f),
            emissiveRgb = RgbColor.BLACK,
            roughness = 0.5f,
            metallic = 0f,
            fresnelRimStrength = 0f,
            fresnelPower = 1f,
            opacity = 1f,
            blendMode = AdditiveBlendMode.ADDITIVE_HOLOGRAM,
        )
        assertEquals(MaterialColorSpace.SRGB, spec.colorSpace)
    }

    // ---------------------------------------------------------------------
    // Color conversion and luminance
    // ---------------------------------------------------------------------

    @Test
    fun srgbToLinearChannel_knownReferenceValues() {
        assertEquals(0f, AdditiveMaterialCompiler.srgbToLinearChannel(0f), 1e-7f)
        assertEquals(1f, AdditiveMaterialCompiler.srgbToLinearChannel(1f), 1e-7f)
        assertEquals(0.04045f / 12.92f, AdditiveMaterialCompiler.srgbToLinearChannel(0.04045f), 1e-7f)
        assertEquals(0.214041f, AdditiveMaterialCompiler.srgbToLinearChannel(0.5f), 1e-4f)
        // sRGB 0.8 (204/255) decodes to ~0.603827 in linear light.
        assertEquals(0.603827f, AdditiveMaterialCompiler.srgbToLinearChannel(0.8f), 1e-3f)
    }

    @Test
    fun linearToSrgbChannel_knownReferenceValues() {
        assertEquals(0f, AdditiveMaterialCompiler.linearToSrgbChannel(0f), 1e-7f)
        assertEquals(1f, AdditiveMaterialCompiler.linearToSrgbChannel(1f), 1e-6f)
        assertEquals(0.5f, AdditiveMaterialCompiler.linearToSrgbChannel(0.214041f), 1e-4f)
        assertEquals(0.0031308f * 12.92f, AdditiveMaterialCompiler.linearToSrgbChannel(0.0031308f), 1e-6f)
    }

    @Test
    fun srgbAndLinearConversions_roundTripWithinTolerance() {
        val samples = floatArrayOf(0f, 0.001f, 0.01f, 0.045f, 0.214041f, 0.5f, 0.8f, 1f)
        for (sample in samples) {
            val srgb = RgbColor(sample, sample, sample)
            val linear = srgb.toLinear()
            val roundTripped = linear.toSrgb()
            assertEquals("sample $sample r", sample, roundTripped.r, 2e-4f)
            assertEquals("sample $sample g", sample, roundTripped.g, 2e-4f)
            assertEquals("sample $sample b", sample, roundTripped.b, 2e-4f)
        }
    }

    @Test
    fun conversions_sanitizeNaNInfinityAndOutOfRange() {
        assertEquals(0f, AdditiveMaterialCompiler.srgbToLinearChannel(Float.NaN), 0f)
        assertEquals(0f, AdditiveMaterialCompiler.srgbToLinearChannel(-3f), 0f)
        assertEquals(0f, AdditiveMaterialCompiler.srgbToLinearChannel(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(1f, AdditiveMaterialCompiler.srgbToLinearChannel(Float.POSITIVE_INFINITY), 1e-6f)
        assertEquals(1f, AdditiveMaterialCompiler.srgbToLinearChannel(9f), 1e-6f)

        assertEquals(0f, AdditiveMaterialCompiler.linearToSrgbChannel(Float.NaN), 0f)
        assertEquals(0f, AdditiveMaterialCompiler.linearToSrgbChannel(-1f), 0f)
        assertEquals(1f, AdditiveMaterialCompiler.linearToSrgbChannel(Float.POSITIVE_INFINITY), 1e-6f)
        assertEquals(1f, AdditiveMaterialCompiler.linearToSrgbChannel(5f), 1e-6f)
    }

    @Test
    fun colorConversion_preservesHueOfPrimaries() {
        val red = RgbColor(1f, 0f, 0f).toLinear()
        assertEquals(1f, red.r, 1e-6f)
        assertEquals(0f, red.g, 0f)
        assertEquals(0f, red.b, 0f)

        val blueSrgb = RgbColor(0f, 0f, 1f)
        assertEquals(1f, AdditiveMaterialCompiler.srgbToLinear(blueSrgb).b, 1e-6f)
        assertEquals(1f, AdditiveMaterialCompiler.linearToSrgb(RgbColor(0f, 0f, 1f)).b, 1e-6f)
    }

    @Test
    fun relativeLuminance_usesRec709PrimaryWeights() {
        assertEquals(0.2126f, AdditiveMaterialCompiler.relativeLuminance(RgbColor(1f, 0f, 0f)), 1e-6f)
        assertEquals(0.7152f, AdditiveMaterialCompiler.relativeLuminance(RgbColor(0f, 1f, 0f)), 1e-6f)
        assertEquals(0.0722f, AdditiveMaterialCompiler.relativeLuminance(RgbColor(0f, 0f, 1f)), 1e-6f)
    }

    @Test
    fun relativeLuminance_whiteIsOneAndBlackIsZero() {
        assertEquals(0f, AdditiveMaterialCompiler.relativeLuminance(RgbColor.BLACK), 0f)
        assertEquals(1f, AdditiveMaterialCompiler.relativeLuminance(RgbColor.WHITE), 1e-6f)
        assertEquals(1f, AdditiveMaterialCompiler.relativeLuminanceSrgb(RgbColor.WHITE), 1e-6f)
        assertEquals(0f, AdditiveMaterialCompiler.relativeLuminanceSrgb(RgbColor.BLACK), 0f)
    }

    @Test
    fun relativeLuminanceSrgb_decodesGammaBeforeWeighting() {
        val midGrey = RgbColor(0.5f, 0.5f, 0.5f)
        val srgbLuma = AdditiveMaterialCompiler.relativeLuminanceSrgb(midGrey)
        assertEquals(0.214041f, srgbLuma, 1e-4f)
        assertTrue(srgbLuma < 0.5f)
        assertEquals(0.5f, AdditiveMaterialCompiler.relativeLuminance(midGrey), 1e-6f)
        assertEquals(
            AdditiveMaterialCompiler.relativeLuminanceSrgb(midGrey),
            AdditiveMaterialCompiler.relativeLuminance(midGrey, MaterialColorSpace.SRGB),
            1e-6f,
        )
        assertEquals(
            0.5f,
            AdditiveMaterialCompiler.relativeLuminance(midGrey, MaterialColorSpace.LINEAR),
            1e-6f,
        )
    }

    @Test
    fun relativeLuminance_sanitizesMalformedChannels() {
        val luma = AdditiveMaterialCompiler.relativeLuminance(
            RgbColor(Float.NaN, Float.POSITIVE_INFINITY, -10f),
        )
        // NaN -> 0, +Inf -> 1, -10 -> 0 => only green contributes.
        assertEquals(0.7152f, luma, 1e-6f)
        assertEquals(
            0f,
            AdditiveMaterialCompiler.relativeLuminance(RgbColor(-1f, Float.NaN, -5f)),
            0f,
        )
    }

    @Test
    fun luminanceToNits_scalesRelativeLuminanceByDisplayPeak() {
        assertEquals(1050f, AdditiveMaterialCompiler.luminanceToNits(RgbColor.WHITE), 1e-3f)
        assertEquals(0f, AdditiveMaterialCompiler.luminanceToNits(RgbColor.BLACK), 0f)
        assertEquals(
            1050f * 0.2126f,
            AdditiveMaterialCompiler.luminanceToNits(RgbColor(1f, 0f, 0f)),
            1e-2f,
        )
    }

    @Test
    fun rgbColor_channelAccessorAndBounds() {
        val color = RgbColor(0.1f, 0.2f, 0.3f)
        assertEquals(0.1f, color[0], 0f)
        assertEquals(0.2f, color[1], 0f)
        assertEquals(0.3f, color[2], 0f)
        assertThrows(IndexOutOfBoundsException::class.java) { color[3] }
        assertThrows(IndexOutOfBoundsException::class.java) { color[-1] }
    }

    // ---------------------------------------------------------------------
    // Optical waveguide luminance limiter
    // ---------------------------------------------------------------------

    @Test
    fun nitCeiling_dim0IsFullPeakAndStrictlyDecreasesThroughDim5() {
        assertEquals(1050f, AdditiveMaterialCompiler.nitCeilingForDimming(0), 0f)
        var previous = AdditiveMaterialCompiler.nitCeilingForDimming(0)
        for (level in 1..5) {
            val ceiling = AdditiveMaterialCompiler.nitCeilingForDimming(level)
            assertTrue("level $level should be below $previous", ceiling < previous)
            assertTrue("level $level should stay positive", ceiling > 0f)
            previous = ceiling
        }
        assertTrue(AdditiveMaterialCompiler.nitCeilingForDimming(5) <= 100f)
        assertEquals(1050f, AdditiveMaterialCompiler.PEAK_LUMINANCE_NITS, 0f)
    }

    @Test
    fun nitCeiling_clampsOutOfRangeDimmingLevels() {
        assertEquals(
            AdditiveMaterialCompiler.nitCeilingForDimming(0),
            AdditiveMaterialCompiler.nitCeilingForDimming(-99),
            0f,
        )
        assertEquals(
            AdditiveMaterialCompiler.nitCeilingForDimming(5),
            AdditiveMaterialCompiler.nitCeilingForDimming(99),
            0f,
        )
        assertEquals(0, AdditiveMaterialCompiler.clampDimmingLevel(Int.MIN_VALUE))
        assertEquals(5, AdditiveMaterialCompiler.clampDimmingLevel(Int.MAX_VALUE))
        assertEquals(3, AdditiveMaterialCompiler.clampDimmingLevel(3))
    }

    @Test
    fun dimmingScale_matchesCeilingOverPeakForEveryLevel() {
        for (level in 0..5) {
            val scale = AdditiveMaterialCompiler.dimmingScaleFor(level)
            val expected = AdditiveMaterialCompiler.nitCeilingForDimming(level) /
                AdditiveMaterialCompiler.PEAK_LUMINANCE_NITS
            assertEquals("level $level", expected, scale, 1e-7f)
            assertEquals("level $level", expected, AdditiveMaterialCompiler.maxLinearLuminanceForDimming(level), 1e-7f)
            assertTrue(scale > 0f && scale <= 1f)
        }
        assertEquals(1f, AdditiveMaterialCompiler.dimmingScaleFor(0), 0f)
    }

    @Test
    fun limitForWaveguide_keepsColorsAlreadyUnderCeilingUnchanged() {
        val dim = RgbColor(0.01f, 0.02f, 0.03f)
        val limited = AdditiveMaterialCompiler.limitForWaveguide(dim, 5)
        assertEquals(0.01f, limited.r, 0f)
        assertEquals(0.02f, limited.g, 0f)
        assertEquals(0.03f, limited.b, 0f)

        val white = RgbColor.WHITE
        val dim0 = AdditiveMaterialCompiler.limitForWaveguide(white, 0)
        assertEquals(1f, dim0.r, 0f)
        assertEquals(1f, dim0.g, 0f)
        assertEquals(1f, dim0.b, 0f)
    }

    @Test
    fun limitForWaveguide_scalesOversaturatedColorToNitCeiling() {
        // Full white has unit Rec.709 luminance, so every dimmed ceiling clamps it.
        val white = RgbColor.WHITE
        for (level in 1..5) {
            val limited = AdditiveMaterialCompiler.limitForWaveguide(white, level)
            val ceiling = AdditiveMaterialCompiler.nitCeilingForDimming(level)
            val nits = AdditiveMaterialCompiler.luminanceToNits(limited)
            assertEquals("level $level", ceiling, nits, 0.05f)
            assertEquals("level $level r", limited.r, limited.g, 1e-6f)
            assertEquals("level $level g", limited.g, limited.b, 1e-6f)
            assertTrue("level $level", limited.r < 1f)
        }

        // Pure red's luma (0.2126) only exceeds the dim 4 and dim 5 ceilings.
        val red = RgbColor(1f, 0f, 0f)
        for (level in 1..3) {
            val unchanged = AdditiveMaterialCompiler.limitForWaveguide(red, level)
            assertEquals("level $level", 1f, unchanged.r, 0f)
            assertTrue(
                "level $level",
                AdditiveMaterialCompiler.luminanceToNits(unchanged) <=
                    AdditiveMaterialCompiler.nitCeilingForDimming(level),
            )
        }
        for (level in 4..5) {
            val limited = AdditiveMaterialCompiler.limitForWaveguide(red, level)
            val ceiling = AdditiveMaterialCompiler.nitCeilingForDimming(level)
            assertEquals("level $level", ceiling, AdditiveMaterialCompiler.luminanceToNits(limited), 0.05f)
            assertEquals(0f, limited.g, 0f)
            assertEquals(0f, limited.b, 0f)
            assertTrue(limited.r < 1f)
        }
    }

    @Test
    fun limitForWaveguide_preservesHueRatiosWhenClamping() {
        val original = RgbColor(0.8f, 0.4f, 0.2f)
        val limited = AdditiveMaterialCompiler.limitForWaveguide(original, 5)
        assertEquals(0.5f, limited.g / limited.r, 1e-4f)
        assertEquals(0.25f, limited.b / limited.r, 1e-4f)
        assertEquals(40f, AdditiveMaterialCompiler.luminanceToNits(limited), 0.05f)
    }

    @Test
    fun limitForWaveguide_blackAndMalformedInputStayFiniteAndSafe() {
        val black = AdditiveMaterialCompiler.limitForWaveguide(RgbColor.BLACK, 5)
        assertEquals(RgbColor.BLACK, black)

        val malformed = AdditiveMaterialCompiler.limitForWaveguide(
            RgbColor(Float.NaN, Float.POSITIVE_INFINITY, -4f),
            5,
        )
        assertTrue(malformed.r.isFinite())
        assertTrue(malformed.g.isFinite())
        assertTrue(malformed.b.isFinite())
        assertTrue(malformed.r in 0f..1f)
        assertTrue(malformed.g in 0f..1f)
        assertTrue(malformed.b in 0f..1f)
        assertEquals(0f, malformed.r, 0f)
        assertEquals(0f, malformed.b, 0f)
        assertTrue(malformed.g > 0f)
    }

    @Test
    fun limitForWaveguide_dim5AllowsMuchLessEnergyThanDim0() {
        val neon = RgbColor(0f, 1f, 0.6f)
        val atDim0 = AdditiveMaterialCompiler.luminanceToNits(
            AdditiveMaterialCompiler.limitForWaveguide(neon, 0),
        )
        val atDim5 = AdditiveMaterialCompiler.luminanceToNits(
            AdditiveMaterialCompiler.limitForWaveguide(neon, 5),
        )
        assertEquals(1050f * (0.7152f + 0.6f * 0.0722f), atDim0, 0.1f)
        assertEquals(40f, atDim5, 0.05f)
        assertTrue(atDim0 > 700f)
        assertTrue(atDim5 < atDim0 * 0.06f)
    }

    @Test
    fun limitForWaveguideInto_matchesObjectResultAndHonorsOffset() {
        val source = RgbColor(0.9f, 0.3f, 0.1f)
        for (level in 0..5) {
            val expected = AdditiveMaterialCompiler.limitForWaveguide(source, level)
            val out = FloatArray(8) { -1f }
            AdditiveMaterialCompiler.limitForWaveguideInto(
                source.r,
                source.g,
                source.b,
                level,
                out,
                outOffset = 3,
            )
            assertEquals(expected.r, out[3], 1e-7f)
            assertEquals(expected.g, out[4], 1e-7f)
            assertEquals(expected.b, out[5], 1e-7f)
            assertEquals(-1f, out[0], 0f)
            assertEquals(-1f, out[2], 0f)
            assertEquals(-1f, out[6], 0f)
            assertEquals(-1f, out[7], 0f)
        }
    }

    @Test
    fun limitForWaveguideInto_rejectsTooSmallDestination() {
        assertThrows(IllegalArgumentException::class.java) {
            AdditiveMaterialCompiler.limitForWaveguideInto(1f, 1f, 1f, 0, FloatArray(3), 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AdditiveMaterialCompiler.limitForWaveguideInto(1f, 1f, 1f, 0, FloatArray(3), -1)
        }
    }

    // ---------------------------------------------------------------------
    // std140 per-material packing
    // ---------------------------------------------------------------------

    @Test
    fun compileInto_packsExactStd140LayoutForLinearSpec() {
        val spec = linearSpec()
        val out = FloatArray(16)
        val written = AdditiveMaterialCompiler.compileInto(
            spec = spec,
            dimmingLevel = 0,
            arAdditiveMode = true,
            out = out,
            outOffset = 0,
        )
        assertEquals(16, written)
        // vec4 0: base + opacity
        assertEquals(0.25f, out[0], 1e-7f)
        assertEquals(0.5f, out[1], 1e-7f)
        assertEquals(0.75f, out[2], 1e-7f)
        assertEquals(0.8f, out[3], 1e-7f)
        // vec4 1: emissive + rim strength
        assertEquals(0.1f, out[4], 1e-7f)
        assertEquals(0.2f, out[5], 1e-7f)
        assertEquals(0.3f, out[6], 1e-7f)
        assertEquals(0.7f, out[7], 1e-7f)
        // vec4 2: roughness, metallic, fresnel power, blend mode
        assertEquals(0.4f, out[8], 1e-7f)
        assertEquals(0.6f, out[9], 1e-7f)
        assertEquals(2.5f, out[10], 1e-7f)
        assertEquals(AdditiveBlendMode.PREMULTIPLIED_GLASS.std140Code, out[11], 0f)
        // vec4 3: dimming scale, nit budget, reserved, reserved
        assertEquals(1f, out[12], 0f)
        assertEquals(1050f, out[13], 0f)
        assertEquals(0f, out[14], 0f)
        assertEquals(0f, out[15], 0f)
    }

    @Test
    fun compileInto_convertsSrgbAuthoringToPackedLinearLight() {
        val spec = srgbSpec(
            base = RgbColor(0.5f, 0.5f, 0.5f),
            emissive = RgbColor(0f, 0f, 0f),
            blendMode = AdditiveBlendMode.PREMULTIPLIED_GLASS,
        )
        val packed = AdditiveMaterialCompiler.compile(spec, 0, true)
        val expectedLinear = 0.214041f
        assertEquals(expectedLinear, packed[0], 1e-4f)
        assertEquals(expectedLinear, packed[1], 1e-4f)
        assertEquals(expectedLinear, packed[2], 1e-4f)
        assertEquals(0.9f, packed[3], 1e-7f)
        assertEquals(0f, packed[4], 0f)
        assertEquals(AdditiveBlendMode.PREMULTIPLIED_GLASS.std140Code, packed[11], 0f)
    }

    @Test
    fun compileInto_packsDimmingScaleAndNitBudgetPerLevel() {
        val spec = linearSpec()
        for (level in 0..5) {
            val packed = AdditiveMaterialCompiler.compile(spec, level, true)
            val ceiling = AdditiveMaterialCompiler.nitCeilingForDimming(level)
            assertEquals("level $level", ceiling / 1050f, packed[12], 1e-6f)
            assertEquals("level $level", ceiling, packed[13], 1e-4f)
            assertEquals(0f, packed[14], 0f)
            assertEquals(0f, packed[15], 0f)
        }
    }

    @Test
    fun compileInto_clampsOutOfRangeDimmingLevelLikeHelper() {
        val spec = linearSpec()
        val low = AdditiveMaterialCompiler.compile(spec, -4, true)
        val dim0 = AdditiveMaterialCompiler.compile(spec, 0, true)
        assertArrayEquals(dim0, low, 0f)

        val high = AdditiveMaterialCompiler.compile(spec, 77, true)
        val dim5 = AdditiveMaterialCompiler.compile(spec, 5, true)
        assertArrayEquals(dim5, high, 0f)
    }

    @Test
    fun compileInto_encodesEveryBlendMode() {
        val modes = AdditiveBlendMode.entries
        assertEquals(4, modes.size)
        for ((index, mode) in modes.withIndex()) {
            assertEquals(index.toFloat(), mode.std140Code, 0f)
            val spec = linearSpec(
                base = RgbColor(0.1f, 0.2f, 0.3f),
                emissive = RgbColor(0.2f, 0.2f, 0.2f),
                blendMode = mode,
            )
            val packed = AdditiveMaterialCompiler.compile(spec, 0, true)
            assertEquals(mode.std140Code, packed[11], 0f)
        }
    }

    @Test
    fun compileInto_limitsEmissiveToWaveguideCeilingAtEveryDimmingLevel() {
        val spec = linearSpec(
            base = RgbColor(0.02f, 0.02f, 0.02f),
            emissive = RgbColor(1f, 0.2f, 0.05f),
        )
        for (level in 0..5) {
            val packed = AdditiveMaterialCompiler.compile(spec, level, true)
            val ceiling = AdditiveMaterialCompiler.nitCeilingForDimming(level)
            val emissiveLuma = AdditiveMaterialCompiler.LUMINANCE_WEIGHT_R * packed[4] +
                AdditiveMaterialCompiler.LUMINANCE_WEIGHT_G * packed[5] +
                AdditiveMaterialCompiler.LUMINANCE_WEIGHT_B * packed[6]
            val nits = emissiveLuma * 1050f
            assertTrue("level $level nits=$nits ceiling=$ceiling", nits <= ceiling + 0.05f)
        }
        val dim5 = AdditiveMaterialCompiler.compile(spec, 5, true)
        assertTrue(dim5[4] < 0.5f)
        assertTrue(dim5[4] > dim5[5])
        assertTrue(dim5[5] > dim5[6])
    }

    @Test
    fun compileInto_limitsBaseColorToNitCeilingAndPreservesHue() {
        val spec = linearSpec(
            base = RgbColor(1f, 0.5f, 0.25f),
            emissive = RgbColor.BLACK,
            blendMode = AdditiveBlendMode.OPAQUE_VR_ONLY,
        )
        val packed = AdditiveMaterialCompiler.compile(spec, 5, true)
        val luma = AdditiveMaterialCompiler.LUMINANCE_WEIGHT_R * packed[0] +
            AdditiveMaterialCompiler.LUMINANCE_WEIGHT_G * packed[1] +
            AdditiveMaterialCompiler.LUMINANCE_WEIGHT_B * packed[2]
        assertEquals(40f / 1050f, luma, 1e-4f)
        assertEquals(0.5f, packed[1] / packed[0], 1e-4f)
        assertEquals(0.25f, packed[2] / packed[0], 1e-4f)
    }

    @Test
    fun compileInto_arModeCullsDarkOpaqueVrBackgroundToZero() {
        val darkBackdrop = linearSpec(
            base = RgbColor(0.03f, 0.03f, 0.03f),
            emissive = RgbColor.BLACK,
            opacity = 1f,
            blendMode = AdditiveBlendMode.OPAQUE_VR_ONLY,
        )
        assertTrue(AdditiveMaterialCompiler.isArCullableBackdrop(darkBackdrop))
        val packed = AdditiveMaterialCompiler.compile(darkBackdrop, 0, arAdditiveMode = true)
        assertArrayEquals(FloatArray(16), packed, 0f)
    }

    @Test
    fun compileInto_arModeCullsSrgbDarkBackdropBelowThreshold() {
        val darkSrgb = srgbSpec(
            base = RgbColor(0.2f, 0.2f, 0.2f),
            emissive = RgbColor.BLACK,
            opacity = 1f,
            blendMode = AdditiveBlendMode.OPAQUE_VR_ONLY,
        )
        // sRGB 0.2 decodes to ~0.0331 linear (< 0.04).
        assertTrue(AdditiveMaterialCompiler.relativeLuminanceSrgb(darkSrgb.baseColorRgb) < 0.04f)
        assertTrue(AdditiveMaterialCompiler.isArCullableBackdrop(darkSrgb))
        assertArrayEquals(FloatArray(16), AdditiveMaterialCompiler.compile(darkSrgb, 0, true), 0f)

        val lighterSrgb = srgbSpec(
            base = RgbColor(0.5f, 0.5f, 0.5f),
            emissive = RgbColor.BLACK,
            opacity = 1f,
            blendMode = AdditiveBlendMode.OPAQUE_VR_ONLY,
        )
        assertFalse(AdditiveMaterialCompiler.isArCullableBackdrop(lighterSrgb))
        val packed = AdditiveMaterialCompiler.compile(lighterSrgb, 0, true)
        assertTrue(packed[0] > 0.2f)
        assertEquals(1f, packed[3], 0f)
    }

    @Test
    fun compileInto_arThresholdHonorsStrictlyBelowPointZeroFour() {
        val justBelow = linearSpec(
            base = RgbColor(0.0399f, 0.0399f, 0.0399f),
            emissive = RgbColor.BLACK,
            opacity = 1f,
            blendMode = AdditiveBlendMode.OPAQUE_VR_ONLY,
        )
        val justAbove = linearSpec(
            base = RgbColor(0.0401f, 0.0401f, 0.0401f),
            emissive = RgbColor.BLACK,
            opacity = 1f,
            blendMode = AdditiveBlendMode.OPAQUE_VR_ONLY,
        )
        assertTrue(AdditiveMaterialCompiler.isArCullableBackdrop(justBelow))
        assertFalse(AdditiveMaterialCompiler.isArCullableBackdrop(justAbove))
        assertArrayEquals(FloatArray(16), AdditiveMaterialCompiler.compile(justBelow, 0, true), 0f)
        val kept = AdditiveMaterialCompiler.compile(justAbove, 0, true)
        assertEquals(1f, kept[3], 0f)
        assertEquals(0.0401f, kept[0], 1e-6f)
    }

    @Test
    fun compileInto_vrModeKeepsDarkOpaqueBackground() {
        val darkBackdrop = linearSpec(
            base = RgbColor(0.02f, 0.02f, 0.03f),
            emissive = RgbColor.BLACK,
            opacity = 1f,
            blendMode = AdditiveBlendMode.OPAQUE_VR_ONLY,
        )
        val packed = AdditiveMaterialCompiler.compile(darkBackdrop, 0, arAdditiveMode = false)
        assertEquals(0.02f, packed[0], 1e-7f)
        assertEquals(0.02f, packed[1], 1e-7f)
        assertEquals(0.03f, packed[2], 1e-7f)
        assertEquals(1f, packed[3], 0f)
        assertEquals(AdditiveBlendMode.OPAQUE_VR_ONLY.std140Code, packed[11], 0f)
    }

    @Test
    fun compileInto_arModeKeepsDarkBaseWithBrightEmissiveHologram() {
        val emissiveObject = linearSpec(
            base = RgbColor(0.01f, 0.01f, 0.01f),
            emissive = RgbColor(1f, 0.1f, 0.1f),
            opacity = 1f,
            blendMode = AdditiveBlendMode.OPAQUE_VR_ONLY,
        )
        assertFalse(AdditiveMaterialCompiler.isArCullableBackdrop(emissiveObject))
        val packed = AdditiveMaterialCompiler.compile(emissiveObject, 0, true)
        assertEquals(0.01f, packed[0], 1e-7f)
        assertEquals(1f, packed[4], 1e-7f)
        assertEquals(1f, packed[3], 0f)

        // Still retained at dim 5 (limited, not culled).
        val dim5 = AdditiveMaterialCompiler.compile(emissiveObject, 5, true)
        assertEquals(1f, dim5[3], 0f)
        assertTrue(dim5[4] > 0f)
    }

    @Test
    fun compileInto_arModeDoesNotCullDarkAdditiveOrGlassMaterials() {
        val darkAdditive = linearSpec(
            base = RgbColor(0.03f, 0.03f, 0.03f),
            emissive = RgbColor.BLACK,
            opacity = 1f,
            blendMode = AdditiveBlendMode.ADDITIVE_HOLOGRAM,
        )
        val darkGlass = linearSpec(
            base = RgbColor(0.03f, 0.03f, 0.03f),
            emissive = RgbColor.BLACK,
            opacity = 1f,
            blendMode = AdditiveBlendMode.PREMULTIPLIED_GLASS,
        )
        assertFalse(AdditiveMaterialCompiler.isArCullableBackdrop(darkAdditive))
        assertFalse(AdditiveMaterialCompiler.isArCullableBackdrop(darkGlass))
        assertEquals(0.03f, AdditiveMaterialCompiler.compile(darkAdditive, 0, true)[0], 1e-7f)
        assertEquals(0.03f, AdditiveMaterialCompiler.compile(darkGlass, 0, true)[0], 1e-7f)
    }

    @Test
    fun compileInto_pureTransparentVoidZeroesRegardlessOfBlendModeOrArFlag() {
        val spec = AdditiveMaterialSpec(
            baseColorRgb = RgbColor(-1f, 0f, 0f),
            emissiveRgb = RgbColor.BLACK,
            roughness = 1f,
            metallic = 1f,
            fresnelRimStrength = 0f,
            fresnelPower = 8f,
            opacity = 0f,
            blendMode = AdditiveBlendMode.OPAQUE_VR_ONLY,
            colorSpace = MaterialColorSpace.LINEAR,
        )
        assertTrue(AdditiveMaterialCompiler.isPureTransparentVoid(spec))
        assertArrayEquals(FloatArray(16), AdditiveMaterialCompiler.compile(spec, 5, true), 0f)
        assertArrayEquals(FloatArray(16), AdditiveMaterialCompiler.compile(spec, 5, false), 0f)
    }

    @Test
    fun compileInto_preservesGlassOpacityAndRimWithoutApplyingBlendOpaquePrecision() {
        val spec = linearSpec(
            base = RgbColor(0.1f, 0.2f, 0.3f),
            emissive = RgbColor(0.05f, 0.05f, 0.05f),
            opacity = 0.333f,
            fresnelRimStrength = 0.9f,
            blendMode = AdditiveBlendMode.PREMULTIPLIED_GLASS,
        )
        val packed = AdditiveMaterialCompiler.compile(spec, 0, true)
        assertEquals(0.333f, packed[3], 1e-7f)
        assertEquals(0.9f, packed[7], 1e-7f)
        assertEquals(AdditiveBlendMode.PREMULTIPLIED_GLASS.std140Code, packed[11], 0f)
    }

    @Test
    fun compileInto_sanitizesMalformedInputColorsIntoFiniteUniforms() {
        val spec = linearSpec(
            base = RgbColor(Float.NaN, Float.POSITIVE_INFINITY, -50f),
            emissive = RgbColor(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY),
            blendMode = AdditiveBlendMode.ADDITIVE_HOLOGRAM,
        )
        val packed = AdditiveMaterialCompiler.compile(spec, 0, true)
        assertTrue(packed.all { it.isFinite() })
        assertEquals(0f, packed[0], 0f)
        assertEquals(1f, packed[1], 1e-6f)
        assertEquals(0f, packed[2], 0f)
        assertEquals(0f, packed[4], 0f)
        assertEquals(0f, packed[5], 0f)
        assertEquals(1f, packed[6], 1e-6f)
    }

    @Test
    fun compileInto_writesAtOffsetWithoutTouchingNeighbors() {
        val spec = linearSpec()
        val out = FloatArray(32) { -7f }
        val written = AdditiveMaterialCompiler.compileInto(spec, 0, true, out, 8)
        assertEquals(16, written)
        for (index in 0 until 8) {
            assertEquals("prefix $index", -7f, out[index], 0f)
        }
        for (index in 24 until 32) {
            assertEquals("suffix $index", -7f, out[index], 0f)
        }
        assertEquals(0.25f, out[8], 1e-7f)
        assertEquals(0.8f, out[11], 1e-7f)
        assertEquals(1050f, out[21], 0f)
    }

    @Test
    fun compileInto_rejectsInvalidDestinations() {
        val spec = linearSpec()
        assertThrows(IllegalArgumentException::class.java) {
            AdditiveMaterialCompiler.compileInto(spec, 0, true, FloatArray(15), 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AdditiveMaterialCompiler.compileInto(spec, 0, true, FloatArray(20), 5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AdditiveMaterialCompiler.compileInto(spec, 0, true, FloatArray(16), -1)
        }
    }

    @Test
    fun compile_facadeMatchesCompileInto() {
        for (preset in AdditiveMaterialPreset.entries) {
            val viaInto = FloatArray(16)
            AdditiveMaterialCompiler.compileInto(preset.spec, 3, true, viaInto, 0)
            val viaFacade = AdditiveMaterialCompiler.compile(preset.spec, 3, true)
            assertArrayEquals(viaInto, viaFacade, 0f)
        }
    }

    // ---------------------------------------------------------------------
    // Multi-material std140 packing
    // ---------------------------------------------------------------------

    @Test
    fun packInto_packsMultipleMaterialsSequentially() {
        val first = linearSpec(
            base = RgbColor(0.1f, 0.2f, 0.3f),
            emissive = RgbColor(0.4f, 0.5f, 0.6f),
            blendMode = AdditiveBlendMode.ADDITIVE_HOLOGRAM,
        )
        val second = linearSpec(
            base = RgbColor(0.7f, 0.8f, 0.9f),
            emissive = RgbColor(0.15f, 0.25f, 0.35f),
            blendMode = AdditiveBlendMode.RIM_WIREFRAME,
        )
        val materials = listOf(first, second)
        val out = FloatArray(materials.size * AdditiveMaterialCompiler.FLOATS_PER_MATERIAL)
        val count = AdditiveMaterialCompiler.packInto(materials, 0, true, out, 0)
        assertEquals(2, count)
        assertArrayEquals(AdditiveMaterialCompiler.compile(first, 0, true), out.copyOfRange(0, 16), 0f)
        assertArrayEquals(AdditiveMaterialCompiler.compile(second, 0, true), out.copyOfRange(16, 32), 0f)
        assertEquals(0.1f, out[0], 1e-7f)
        assertEquals(0.7f, out[16], 1e-7f)
        assertEquals(AdditiveBlendMode.RIM_WIREFRAME.std140Code, out[27], 0f)
    }

    @Test
    fun packInto_honorsBaseOffsetAndLeavesSurroundingFloats() {
        val materials = listOf(
            AdditiveMaterialPreset.BLOOD_CRIMSON_PRISM.spec,
            AdditiveMaterialPreset.PRISM_CYAN_GLASS.spec,
            AdditiveMaterialPreset.SOLAR_GOLD_EMBER.spec,
        )
        val out = FloatArray(4 + 3 * 16 + 4) { 9f }
        val count = AdditiveMaterialCompiler.packInto(materials, 2, true, out, 4)
        assertEquals(3, count)
        for (index in 0 until 4) {
            assertEquals(9f, out[index], 0f)
        }
        for (index in 4 + 48 until out.size) {
            assertEquals(9f, out[index], 0f)
        }
        for (m in materials.indices) {
            val expected = AdditiveMaterialCompiler.compile(materials[m], 2, true)
            assertArrayEquals(expected, out.copyOfRange(4 + m * 16, 4 + (m + 1) * 16), 0f)
        }
    }

    @Test
    fun packInto_capsAtSixtyFourMaterials() {
        val spec = AdditiveMaterialPreset.PRISM_CYAN_GLASS.spec
        val materials = List(70) { spec }
        val out = FloatArray(AdditiveMaterialCompiler.UNIFORM_BUFFER_FLOATS)
        val count = AdditiveMaterialCompiler.packInto(materials, 1, true, out, 0)
        assertEquals(64, count)
        assertEquals(64, AdditiveMaterialCompiler.MAX_MATERIALS)
        assertEquals(1024, out.size)
        val expectedFirst = AdditiveMaterialCompiler.compile(spec, 1, true)
        for (index in 0 until 64) {
            assertArrayEquals(
                expectedFirst,
                out.copyOfRange(index * 16, (index + 1) * 16),
                0f,
            )
        }
        assertTrue(out.all { it.isFinite() })
    }

    @Test
    fun packInto_rejectsUndersizedBuffer() {
        val materials = List(3) { AdditiveMaterialPreset.ZEN_JADE_MIST.spec }
        assertThrows(IllegalArgumentException::class.java) {
            AdditiveMaterialCompiler.packInto(materials, 0, true, FloatArray(47), 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AdditiveMaterialCompiler.packInto(materials, 0, true, FloatArray(48), 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AdditiveMaterialCompiler.packInto(materials, 0, true, FloatArray(48), -1)
        }
    }

    @Test
    fun packInto_emptyListReturnsZeroAndRequiresNoSpace() {
        val out = FloatArray(0)
        assertEquals(0, AdditiveMaterialCompiler.packInto(emptyList(), 0, true, out, 0))
        val buffer = FloatArray(16) { 3f }
        assertEquals(0, AdditiveMaterialCompiler.packInto(emptyList(), 5, false, buffer, 0))
        assertTrue(buffer.all { it == 3f })
    }

    @Test
    fun pack_allocatesExactPackedSizeAndCapsAtSixtyFour() {
        val materials = AdditiveMaterialPreset.entries.map { it.spec }
        val packed = AdditiveMaterialCompiler.pack(materials, 0, true)
        assertEquals(6 * 16, packed.size)

        val many = List(80) { AdditiveMaterialPreset.SOLAR_GOLD_EMBER.spec }
        assertEquals(64 * 16, AdditiveMaterialCompiler.pack(many).size)
        assertEquals(0, AdditiveMaterialCompiler.pack(emptyList()).size)
    }

    @Test
    fun createUniformBuffer_isFullSizeAndZeroed() {
        val buffer = AdditiveMaterialCompiler.createUniformBuffer()
        assertEquals(1024, buffer.size)
        assertEquals(64 * 16, buffer.size)
        assertTrue(buffer.all { it == 0f })
        val count = AdditiveMaterialCompiler.packInto(
            AdditiveMaterialPreset.entries.map { it.spec },
            0,
            true,
            buffer,
            0,
        )
        assertEquals(6, count)
        for (index in 6 * 16 until buffer.size) {
            assertEquals("tail $index", 0f, buffer[index], 0f)
        }
    }

    @Test
    fun packInto_allPresetsRemainFiniteAndWithinCeilingAtEveryDimmingLevel() {
        val materials = AdditiveMaterialPreset.entries.map { it.spec }
        for (level in 0..5) {
            val packed = AdditiveMaterialCompiler.pack(materials, level, true)
            assertTrue(packed.all { it.isFinite() })
            val ceiling = AdditiveMaterialCompiler.nitCeilingForDimming(level)
            for (materialIndex in materials.indices) {
                val offset = materialIndex * 16
                if (materialIndex == AdditiveMaterialPreset.entries.lastIndex) {
                    // PURE_TRANSPARENT_VOID is guaranteed to stay all zero.
                    assertArrayEquals(FloatArray(16), packed.copyOfRange(offset, offset + 16), 0f)
                    continue
                }
                val emissiveLuma = AdditiveMaterialCompiler.LUMINANCE_WEIGHT_R * packed[offset + 4] +
                    AdditiveMaterialCompiler.LUMINANCE_WEIGHT_G * packed[offset + 5] +
                    AdditiveMaterialCompiler.LUMINANCE_WEIGHT_B * packed[offset + 6]
                val emissiveNits = emissiveLuma * 1050f
                assertTrue(
                    "level $level index $materialIndex nits=$emissiveNits ceiling=$ceiling",
                    emissiveNits <= ceiling + 0.05f,
                )
                val baseLuma = AdditiveMaterialCompiler.LUMINANCE_WEIGHT_R * packed[offset] +
                    AdditiveMaterialCompiler.LUMINANCE_WEIGHT_G * packed[offset + 1] +
                    AdditiveMaterialCompiler.LUMINANCE_WEIGHT_B * packed[offset + 2]
                assertTrue(
                    "level $level index $materialIndex baseNits",
                    baseLuma * 1050f <= ceiling + 0.05f,
                )
                assertEquals(ceiling, packed[offset + 13], 1e-3f)
            }
        }
    }

    @Test
    fun packInto_dimmingBudgetsDecreaseMonotonicallyAcrossAllPresets() {
        val materials = AdditiveMaterialPreset.entries.map { it.spec }
        var previousBudget = Float.MAX_VALUE
        var previousEmissiveEnergy = Float.MAX_VALUE
        var dim0Energy = 0f
        var dim5Energy = 0f
        for (level in 0..5) {
            val packed = AdditiveMaterialCompiler.pack(materials, level, true)
            val budget = packed[13]
            assertTrue(budget < previousBudget)
            previousBudget = budget

            var totalEmissiveLuma = 0f
            for (materialIndex in materials.indices) {
                val offset = materialIndex * 16
                totalEmissiveLuma += AdditiveMaterialCompiler.LUMINANCE_WEIGHT_R * packed[offset + 4] +
                    AdditiveMaterialCompiler.LUMINANCE_WEIGHT_G * packed[offset + 5] +
                    AdditiveMaterialCompiler.LUMINANCE_WEIGHT_B * packed[offset + 6]
            }
            // The limiter never increases energy; low-luma colors may pass through
            // dim 0..1 untouched until the ceiling drops below their luminance.
            assertTrue("level $level", totalEmissiveLuma <= previousEmissiveEnergy + 1e-5f)
            previousEmissiveEnergy = totalEmissiveLuma
            if (level == 0) {
                dim0Energy = totalEmissiveLuma
            }
            if (level == 5) {
                dim5Energy = totalEmissiveLuma
            }
        }
        assertTrue(dim0Energy > 0f)
        assertTrue(dim5Energy < dim0Energy * 0.25f)
    }

    @Test
    fun packInto_voidPresetSlotIsExactlyFourZeroVectorsInPackedBuffer() {
        val materials = listOf(
            AdditiveMaterialPreset.BLOOD_CRIMSON_PRISM.spec,
            AdditiveMaterialPreset.PURE_TRANSPARENT_VOID.spec,
            AdditiveMaterialPreset.ZEN_JADE_MIST.spec,
        )
        val packed = AdditiveMaterialCompiler.pack(materials, 4, true)
        val voidSlot = packed.copyOfRange(16, 32)
        assertArrayEquals(FloatArray(16), voidSlot, 0f)
        // Base + opacity of the void slot is {0,0,0,0}.
        assertEquals(0f, packed[16], 0f)
        assertEquals(0f, packed[17], 0f)
        assertEquals(0f, packed[18], 0f)
        assertEquals(0f, packed[19], 0f)
        // Neighboring materials still contain real data.
        assertTrue(packed[3] > 0f)
        assertTrue(packed[35] > 0f)
    }

    @Test
    fun packInto_isDeterministicAndLeavesNoStaleState() {
        val materials = listOf(
            AdditiveMaterialPreset.OBSIDIAN_RIM_CARD.spec,
            AdditiveMaterialPreset.SOLAR_GOLD_EMBER.spec,
        )
        val first = AdditiveMaterialCompiler.pack(materials, 3, true)
        val second = AdditiveMaterialCompiler.pack(materials, 3, true)
        assertArrayEquals(first, second, 0f)

        val reused = FloatArray(64) { -1f }
        val countA = AdditiveMaterialCompiler.packInto(materials, 3, true, reused, 0)
        assertEquals(2, countA)
        val snapshot = reused.copyOf()
        val countB = AdditiveMaterialCompiler.packInto(materials, 3, true, reused, 0)
        assertEquals(2, countB)
        assertArrayEquals(snapshot, reused, 0f)
        for (index in 32 until reused.size) {
            assertEquals(-1f, reused[index], 0f)
        }
    }

    @Test
    fun packInto_smallerPackDoesNotRewriteTrailingFloats() {
        val full = AdditiveMaterialPreset.entries.map { it.spec }
        val buffer = FloatArray(6 * 16) { 5f }
        AdditiveMaterialCompiler.packInto(full, 0, true, buffer, 0)
        assertTrue(buffer[95] != 5f)

        val smaller = listOf(AdditiveMaterialPreset.BLOOD_CRIMSON_PRISM.spec)
        val count = AdditiveMaterialCompiler.packInto(smaller, 0, true, buffer, 0)
        assertEquals(1, count)
        // Slot 0 rewritten; slots 1..5 retain previous values byte-for-byte.
        assertEquals(AdditiveMaterialCompiler.compile(smaller[0], 0, true)[0], buffer[0], 0f)
        for (index in 16 until 80) {
            assertTrue("trailing index $index", buffer[index] != 5f)
        }
        assertArrayEquals(
            AdditiveMaterialCompiler.compile(AdditiveMaterialPreset.PRISM_CYAN_GLASS.spec, 0, true),
            buffer.copyOfRange(16, 32),
            0f,
        )
    }

    @Test
    fun opticsDocumentsPeakDisplayAndThresholdConstants() {
        assertEquals(1050f, AdditiveMaterialCompiler.PEAK_LUMINANCE_NITS, 0f)
        assertEquals(0.04f, AdditiveMaterialCompiler.OPAQUE_AR_TRANSPARENT_LUMA_THRESHOLD, 0f)
        assertEquals(64, AdditiveMaterialCompiler.MAX_MATERIALS)
        assertEquals(16, AdditiveMaterialCompiler.FLOATS_PER_MATERIAL)
        assertEquals(1024, AdditiveMaterialCompiler.UNIFORM_BUFFER_FLOATS)
        val weights = AdditiveMaterialCompiler.LUMINANCE_WEIGHT_R +
            AdditiveMaterialCompiler.LUMINANCE_WEIGHT_G +
            AdditiveMaterialCompiler.LUMINANCE_WEIGHT_B
        assertEquals(1f, weights, 1e-6f)
    }
}
