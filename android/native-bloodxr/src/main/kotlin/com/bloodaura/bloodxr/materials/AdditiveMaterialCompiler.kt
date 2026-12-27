package com.bloodaura.bloodxr.materials

import kotlin.math.pow

/**
 * Linear-light or sRGB-encoded RGB triple used by additive Blood XR materials.
 *
 * Components are nominally in `0..1`. Values outside that range, as well as
 * non-finite values, are sanitized to `0..1` by [AdditiveMaterialCompiler]
 * conversion helpers before they reach luminance math or GPU uniforms.
 */
data class RgbColor(
    val r: Float,
    val g: Float,
    val b: Float,
) {
    /** Channel accessor for `0 = red`, `1 = green`, `2 = blue`. */
    operator fun get(channel: Int): Float = when (channel) {
        0 -> r
        1 -> g
        2 -> b
        else -> throw IndexOutOfBoundsException("RGB channel index must be 0, 1 or 2 (was $channel)")
    }

    /** Converts this sRGB-encoded color into linear light. */
    fun toLinear(): RgbColor = AdditiveMaterialCompiler.srgbToLinear(this)

    /** Converts this linear-light color into sRGB encoding. */
    fun toSrgb(): RgbColor = AdditiveMaterialCompiler.linearToSrgb(this)

    override fun toString(): String = "RgbColor(r=$r, g=$g, b=$b)"

    companion object {
        val BLACK = RgbColor(0f, 0f, 0f)
        val WHITE = RgbColor(1f, 1f, 1f)
    }
}

/** Color space in which an [AdditiveMaterialSpec]'s RGB fields are authored. */
enum class MaterialColorSpace {
    /** Components are already linear light, ready for Rec.709 luminance math. */
    LINEAR,

    /** Components are sRGB-encoded (gamma 2.4 with linear toe). */
    SRGB,
}

/**
 * Blend modes supported by Blood XR's additive optics pipeline on XREAL Aura.
 *
 * The [std140Code] is written into the `z` component of the third std140
 * `vec4` for each material and is consumed by the hologram shader.
 */
enum class AdditiveBlendMode(val std140Code: Float) {
    /** Pure additive emission; black is completely transparent on the Micro-OLED. */
    ADDITIVE_HOLOGRAM(0f),

    /** Premultiplied alpha glass for tinted lenses, prisms and mist. */
    PREMULTIPLIED_GLASS(1f),

    /** Opaque background intended for VR-only scenes; culled to transparent in AR. */
    OPAQUE_VR_ONLY(2f),

    /** Additive fresnel rim / wireframe pass. */
    RIM_WIREFRAME(3f),
}

/**
 * Blood XR PBR + additive hologram material description.
 *
 * Colors are authored in [colorSpace] (sRGB by default) and converted to
 * linear light by [AdditiveMaterialCompiler] before luminance limiting and
 * std140 packing. The tuning fields are validated eagerly; RGB components are
 * sanitized during compilation so malformed colors can never poison uniforms.
 */
data class AdditiveMaterialSpec(
    val baseColorRgb: RgbColor,
    val emissiveRgb: RgbColor,
    val roughness: Float,
    val metallic: Float,
    val fresnelRimStrength: Float,
    val fresnelPower: Float,
    val opacity: Float,
    val blendMode: AdditiveBlendMode,
    val colorSpace: MaterialColorSpace = MaterialColorSpace.SRGB,
) {
    init {
        require(roughness.isFinite() && roughness in 0f..1f) {
            "roughness must be finite and in 0..1 (was $roughness)"
        }
        require(metallic.isFinite() && metallic in 0f..1f) {
            "metallic must be finite and in 0..1 (was $metallic)"
        }
        require(fresnelRimStrength.isFinite() && fresnelRimStrength in 0f..1f) {
            "fresnelRimStrength must be finite and in 0..1 (was $fresnelRimStrength)"
        }
        require(fresnelPower.isFinite() && fresnelPower in 0f..64f) {
            "fresnelPower must be finite and in 0..64 (was $fresnelPower)"
        }
        require(opacity.isFinite() && opacity in 0f..1f) {
            "opacity must be finite and in 0..1 (was $opacity)"
        }
    }
}

/**
 * Curated Blood Aura additive material palette for XREAL Aura's dual Sony
 * Micro-OLED displays (1050 nits peak, 100% sRGB, `#000000 = transparent`).
 */
enum class AdditiveMaterialPreset(val spec: AdditiveMaterialSpec) {
    /** Deep crimson prism with a hot fresnel edge: Blood Aura's signature hologram. */
    BLOOD_CRIMSON_PRISM(
        AdditiveMaterialSpec(
            baseColorRgb = RgbColor(0.55f, 0.03f, 0.06f),
            emissiveRgb = RgbColor(1.0f, 0.08f, 0.12f),
            roughness = 0.12f,
            metallic = 0.15f,
            fresnelRimStrength = 0.85f,
            fresnelPower = 2.4f,
            opacity = 0.92f,
            blendMode = AdditiveBlendMode.ADDITIVE_HOLOGRAM,
        ),
    ),

    /** Cool cyan optical glass for UI prisms and instrument lenses. */
    PRISM_CYAN_GLASS(
        AdditiveMaterialSpec(
            baseColorRgb = RgbColor(0.12f, 0.65f, 0.82f),
            emissiveRgb = RgbColor(0.15f, 0.85f, 1.0f),
            roughness = 0.06f,
            metallic = 0.0f,
            fresnelRimStrength = 0.65f,
            fresnelPower = 3.0f,
            opacity = 0.55f,
            blendMode = AdditiveBlendMode.PREMULTIPLIED_GLASS,
        ),
    ),

    /** Dark obsidian card with a thin crimson wireframe rim. */
    OBSIDIAN_RIM_CARD(
        AdditiveMaterialSpec(
            baseColorRgb = RgbColor(0.02f, 0.02f, 0.035f),
            emissiveRgb = RgbColor(0.35f, 0.04f, 0.08f),
            roughness = 0.35f,
            metallic = 0.85f,
            fresnelRimStrength = 1.0f,
            fresnelPower = 4.0f,
            opacity = 0.98f,
            blendMode = AdditiveBlendMode.RIM_WIREFRAME,
        ),
    ),

    /** Molten solar gold embers for alerts and energy accents. */
    SOLAR_GOLD_EMBER(
        AdditiveMaterialSpec(
            baseColorRgb = RgbColor(0.85f, 0.45f, 0.08f),
            emissiveRgb = RgbColor(1.0f, 0.62f, 0.12f),
            roughness = 0.22f,
            metallic = 0.7f,
            fresnelRimStrength = 0.75f,
            fresnelPower = 2.2f,
            opacity = 0.88f,
            blendMode = AdditiveBlendMode.ADDITIVE_HOLOGRAM,
        ),
    ),

    /** Soft jade mist for calm ambient panels and spatial anchors. */
    ZEN_JADE_MIST(
        AdditiveMaterialSpec(
            baseColorRgb = RgbColor(0.18f, 0.58f, 0.42f),
            emissiveRgb = RgbColor(0.2f, 0.78f, 0.55f),
            roughness = 0.65f,
            metallic = 0.0f,
            fresnelRimStrength = 0.4f,
            fresnelPower = 2.8f,
            opacity = 0.4f,
            blendMode = AdditiveBlendMode.PREMULTIPLIED_GLASS,
        ),
    ),

    /**
     * Guaranteed `{0, 0, 0, 0}` transparent void.
     *
     * Compiles to sixteen zero floats (base+opacity, emissive+rim, PBR fields
     * and dimming metadata all zero) so it can safely fill unused material
     * slots without emitting light or blooming through the waveguide.
     */
    PURE_TRANSPARENT_VOID(
        AdditiveMaterialSpec(
            baseColorRgb = RgbColor.BLACK,
            emissiveRgb = RgbColor.BLACK,
            roughness = 0f,
            metallic = 0f,
            fresnelRimStrength = 0f,
            fresnelPower = 0f,
            opacity = 0f,
            blendMode = AdditiveBlendMode.ADDITIVE_HOLOGRAM,
        ),
    ),
}

/**
 * Compiler for Blood XR's PBR + Additive Hologram material palette.
 *
 * Responsibilities:
 *  - Safe linear/sRGB conversion and Rec.709 relative luminance.
 *  - Optical waveguide luminance limiting against an electrochromic dimming
 *    ceiling (`0..5`, 1050 nits outdoors down to a low eye-comfort cap at dim 5).
 *  - Hue-preserving clamp (uniform channel scale) so neon gradients never shift
 *    toward white or clip to a different hue as the dimming level drops.
 *  - Automatic AR culling of dark `OPAQUE_VR_ONLY` backdrops (linear luma
 *    `< 0.04`) to pure transparent black so no grey rectangle floats in the room.
 *  - Allocation-free std140 packing: 4 `vec4` (16 floats) per material, up to
 *    64 materials per uniform buffer.
 *
 * Std140 layout per material (vec4-aligned, 16 floats):
 * ```
 * vec4 0: baseColor.r, baseColor.g, baseColor.b, opacity
 * vec4 1: emissive.r,  emissive.g,  emissive.b,  fresnelRimStrength
 * vec4 2: roughness,   metallic,    fresnelPower, blendMode
 * vec4 3: dimmingScale, nitBudget,  reserved0,   reserved1
 * ```
 *
 * Packed base/emissive colors are linear-light and already limited to the
 * active nit ceiling. `dimmingScale` is `nitBudget / 1050` and is exposed as
 * shader metadata; shaders must not multiply the already-limited colors by it
 * a second time.
 */
object AdditiveMaterialCompiler {
    /** Maximum number of materials in one uniform buffer. */
    const val MAX_MATERIALS: Int = 64

    /** Floats per material: four std140 `vec4` vectors. */
    const val FLOATS_PER_MATERIAL: Int = 16

    /** Total floats in a full raw std140 uniform buffer. */
    const val UNIFORM_BUFFER_FLOATS: Int = MAX_MATERIALS * FLOATS_PER_MATERIAL

    /** Peak luminance of XREAL Aura's dual Sony Micro-OLED displays in nits. */
    const val PEAK_LUMINANCE_NITS: Float = 1050f

    /** Minimum electrochromic dimming level (bright outdoor mode). */
    const val MIN_DIMMING_LEVEL: Int = 0

    /** Maximum electrochromic dimming level (blackout eye-comfort mode). */
    const val MAX_DIMMING_LEVEL: Int = 5

    /** Rec.709 relative luminance weights for linear RGB. */
    const val LUMINANCE_WEIGHT_R: Float = 0.2126f
    const val LUMINANCE_WEIGHT_G: Float = 0.7152f
    const val LUMINANCE_WEIGHT_B: Float = 0.0722f

    /**
     * Linear relative luminance below which a dark `OPAQUE_VR_ONLY` material is
     * treated as a background and converted to transparent black in AR mode.
     */
    const val OPAQUE_AR_TRANSPARENT_LUMA_THRESHOLD: Float = 0.04f

    /**
     * Nit ceiling per electrochromic dimming level.
     *
     * Level 0 is the full 1050 nit outdoor peak; level 5 is a 40 nit eye-comfort
     * blackout so additive neon bloom (color + bloom spread) stays comfortable
     * in dark environments and never fatigues the eyes.
     */
    private val nitCeilings: FloatArray = floatArrayOf(
        1050f, // dim 0: bright outdoors, full Micro-OLED peak
        700f,  // dim 1
        460f,  // dim 2
        280f,  // dim 3
        150f,  // dim 4
        40f,   // dim 5: blackout eye-comfort cap
    )

    // ---------------------------------------------------------------------
    // Color conversion and luminance
    // ---------------------------------------------------------------------

    /**
     * Sanitizes a channel value to `0..1`.
     *
     * `NaN` and `-Infinity` become `0`, `+Infinity` becomes `1`, negatives
     * clamp to `0` and values above one clamp to `1`.
     */
    fun sanitizeUnit(value: Float): Float {
        if (value.isNaN()) {
            return 0f
        }
        return value.coerceIn(0f, 1f)
    }

    /** Converts one sRGB-encoded channel to linear light, sanitizing input first. */
    fun srgbToLinearChannel(srgb: Float): Float {
        val c = sanitizeUnit(srgb)
        return if (c <= 0.04045f) {
            c / 12.92f
        } else {
            ((c + 0.055f) / 1.055f).pow(2.4f)
        }
    }

    /** Converts one linear-light channel to sRGB encoding, sanitizing input first. */
    fun linearToSrgbChannel(linear: Float): Float {
        val c = sanitizeUnit(linear)
        return if (c <= 0.0031308f) {
            c * 12.92f
        } else {
            (1.055f * c.pow(1f / 2.4f) - 0.055f).coerceIn(0f, 1f)
        }
    }

    /** Converts an sRGB-encoded RGB triple to linear light (sanitizing input). */
    fun srgbToLinear(color: RgbColor): RgbColor = RgbColor(
        r = srgbToLinearChannel(color.r),
        g = srgbToLinearChannel(color.g),
        b = srgbToLinearChannel(color.b),
    )

    /** Converts a linear-light RGB triple to sRGB encoding (sanitizing input). */
    fun linearToSrgb(color: RgbColor): RgbColor = RgbColor(
        r = linearToSrgbChannel(color.r),
        g = linearToSrgbChannel(color.g),
        b = linearToSrgbChannel(color.b),
    )

    /** Converts [color] from [space] to sanitized linear light. */
    fun toLinear(color: RgbColor, space: MaterialColorSpace): RgbColor = when (space) {
        MaterialColorSpace.LINEAR -> RgbColor(
            r = sanitizeUnit(color.r),
            g = sanitizeUnit(color.g),
            b = sanitizeUnit(color.b),
        )
        MaterialColorSpace.SRGB -> srgbToLinear(color)
    }

    /** Rec.709 relative luminance of sanitized linear RGB (`0` black, `1` white). */
    fun relativeLuminance(rgbLinear: RgbColor): Float {
        val r = sanitizeUnit(rgbLinear.r)
        val g = sanitizeUnit(rgbLinear.g)
        val b = sanitizeUnit(rgbLinear.b)
        return LUMINANCE_WEIGHT_R * r + LUMINANCE_WEIGHT_G * g + LUMINANCE_WEIGHT_B * b
    }

    /** Rec.709 relative luminance after converting an sRGB-encoded color to linear. */
    fun relativeLuminanceSrgb(rgbSrgb: RgbColor): Float =
        relativeLuminance(srgbToLinear(rgbSrgb))

    /** Rec.709 relative luminance of a color authored in [space]. */
    fun relativeLuminance(rgb: RgbColor, space: MaterialColorSpace): Float = when (space) {
        MaterialColorSpace.LINEAR -> relativeLuminance(rgb)
        MaterialColorSpace.SRGB -> relativeLuminanceSrgb(rgb)
    }

    /** Converts sanitized linear RGB to physical nits at the 1050 nit display peak. */
    fun luminanceToNits(rgbLinear: RgbColor): Float =
        relativeLuminance(rgbLinear) * PEAK_LUMINANCE_NITS

    // ---------------------------------------------------------------------
    // Optical waveguide luminance limiter
    // ---------------------------------------------------------------------

    /** Clamps a dimming level to the supported electrochromic range `0..5`. */
    fun clampDimmingLevel(dimmingLevel: Int): Int =
        dimmingLevel.coerceIn(MIN_DIMMING_LEVEL, MAX_DIMMING_LEVEL)

    /** Nit ceiling for any dimming level; out-of-range levels are clamped. */
    fun nitCeilingForDimming(dimmingLevel: Int): Float =
        nitCeilings[clampDimmingLevel(dimmingLevel)]

    /** Fraction of peak 1050 nits allowed at [dimmingLevel] (`0.037..1.0`). */
    fun dimmingScaleFor(dimmingLevel: Int): Float =
        nitCeilingForDimming(dimmingLevel) / PEAK_LUMINANCE_NITS

    /** Maximum allowed linear relative luminance at [dimmingLevel]. */
    fun maxLinearLuminanceForDimming(dimmingLevel: Int): Float =
        dimmingScaleFor(dimmingLevel)

    /**
     * Limits a linear-light color to the waveguide nit ceiling for [dimmingLevel].
     *
     * If the color's Rec.709 luminance exceeds `ceiling / 1050`, all three
     * channels are multiplied by the same factor (`ceiling / currentLuminance`).
     * A uniform scale preserves the chromaticity ratio (hue and saturation),
     * avoiding the color shift that per-channel clipping would introduce.
     */
    fun limitForWaveguide(rgbLinear: RgbColor, dimmingLevel: Int): RgbColor {
        val r = sanitizeUnit(rgbLinear.r)
        val g = sanitizeUnit(rgbLinear.g)
        val b = sanitizeUnit(rgbLinear.b)
        val maxLuminance = maxLinearLuminanceForDimming(dimmingLevel)
        val luma = LUMINANCE_WEIGHT_R * r + LUMINANCE_WEIGHT_G * g + LUMINANCE_WEIGHT_B * b
        if (luma <= maxLuminance || luma <= 0f) {
            return RgbColor(r, g, b)
        }
        val scale = maxLuminance / luma
        return RgbColor(
            r = sanitizeUnit(r * scale),
            g = sanitizeUnit(g * scale),
            b = sanitizeUnit(b * scale),
        )
    }

    /**
     * Allocation-free variant of [limitForWaveguide] that writes three limited
     * linear RGB floats to [out] starting at [outOffset].
     */
    fun limitForWaveguideInto(
        red: Float,
        green: Float,
        blue: Float,
        dimmingLevel: Int,
        out: FloatArray,
        outOffset: Int = 0,
    ) {
        require(outOffset >= 0 && out.size - outOffset >= 3) {
            "out must have at least 3 floats available from offset $outOffset"
        }
        val r = sanitizeUnit(red)
        val g = sanitizeUnit(green)
        val b = sanitizeUnit(blue)
        val maxLuminance = maxLinearLuminanceForDimming(dimmingLevel)
        val luma = LUMINANCE_WEIGHT_R * r + LUMINANCE_WEIGHT_G * g + LUMINANCE_WEIGHT_B * b
        if (luma > maxLuminance && luma > 0f) {
            val scale = maxLuminance / luma
            out[outOffset] = sanitizeUnit(r * scale)
            out[outOffset + 1] = sanitizeUnit(g * scale)
            out[outOffset + 2] = sanitizeUnit(b * scale)
        } else {
            out[outOffset] = r
            out[outOffset + 1] = g
            out[outOffset + 2] = b
        }
    }

    // ---------------------------------------------------------------------
    // Material transparency / AR culling predicates
    // ---------------------------------------------------------------------

    /**
     * True when a material cannot emit any light or opacity: zero opacity,
     * black base and emissive, and zero rim. Such materials always compile to
     * sixteen zero floats (guaranteeing `{0, 0, 0, 0}` base+opacity).
     */
    fun isPureTransparentVoid(spec: AdditiveMaterialSpec): Boolean {
        if (sanitizeUnit(spec.opacity) > 0f) {
            return false
        }
        if (sanitizeUnit(spec.fresnelRimStrength) > 0f) {
            return false
        }
        return isZeroColor(spec.baseColorRgb) && isZeroColor(spec.emissiveRgb)
    }

    /**
     * True when [spec] is an `OPAQUE_VR_ONLY` backdrop with dark base and
     * emissive (linear Rec.709 luminance `< 0.04`). In AR additive mode the
     * compiler converts these to pure transparent black.
     *
     * Emissive content is considered so a dark-based hologram with bright
     * emission is not accidentally culled.
     */
    fun isArCullableBackdrop(spec: AdditiveMaterialSpec): Boolean {
        if (spec.blendMode != AdditiveBlendMode.OPAQUE_VR_ONLY) {
            return false
        }
        val baseR = encodeChannelToLinear(spec.baseColorRgb.r, spec.colorSpace)
        val baseG = encodeChannelToLinear(spec.baseColorRgb.g, spec.colorSpace)
        val baseB = encodeChannelToLinear(spec.baseColorRgb.b, spec.colorSpace)
        val emissiveR = encodeChannelToLinear(spec.emissiveRgb.r, spec.colorSpace)
        val emissiveG = encodeChannelToLinear(spec.emissiveRgb.g, spec.colorSpace)
        val emissiveB = encodeChannelToLinear(spec.emissiveRgb.b, spec.colorSpace)
        val baseLuma = LUMINANCE_WEIGHT_R * baseR + LUMINANCE_WEIGHT_G * baseG + LUMINANCE_WEIGHT_B * baseB
        val emissiveLuma =
            LUMINANCE_WEIGHT_R * emissiveR + LUMINANCE_WEIGHT_G * emissiveG + LUMINANCE_WEIGHT_B * emissiveB
        val peakLuma = if (baseLuma >= emissiveLuma) baseLuma else emissiveLuma
        return peakLuma < OPAQUE_AR_TRANSPARENT_LUMA_THRESHOLD
    }

    // ---------------------------------------------------------------------
    // std140 packing
    // ---------------------------------------------------------------------

    /** Creates a zero-filled raw uniform buffer sized for [MAX_MATERIALS]. */
    fun createUniformBuffer(): FloatArray = FloatArray(UNIFORM_BUFFER_FLOATS)

    /**
     * Compiles one material into [out] at [outOffset] in std140 layout.
     *
     * Writes exactly [FLOATS_PER_MATERIAL] floats and performs no allocations.
     *
     * @param dimmingLevel electrochromic level `0..5` (clamped if outside).
     * @param arAdditiveMode when true, dark `OPAQUE_VR_ONLY` backdrops (luma
     *   `< 0.04`) and pure transparent voids compile to all zeros.
     * @return the number of floats written ([FLOATS_PER_MATERIAL]).
     */
    fun compileInto(
        spec: AdditiveMaterialSpec,
        dimmingLevel: Int,
        arAdditiveMode: Boolean,
        out: FloatArray,
        outOffset: Int = 0,
    ): Int {
        require(outOffset >= 0) { "outOffset must not be negative (was $outOffset)" }
        require(out.size - outOffset >= FLOATS_PER_MATERIAL) {
            "out must have at least $FLOATS_PER_MATERIAL floats available from offset $outOffset"
        }

        if (isPureTransparentVoid(spec)) {
            zeroFloats(out, outOffset, FLOATS_PER_MATERIAL)
            return FLOATS_PER_MATERIAL
        }

        val level = clampDimmingLevel(dimmingLevel)
        val nitBudget = nitCeilingForDimming(level)
        val dimmingScale = nitBudget / PEAK_LUMINANCE_NITS

        var baseR = encodeChannelToLinear(spec.baseColorRgb.r, spec.colorSpace)
        var baseG = encodeChannelToLinear(spec.baseColorRgb.g, spec.colorSpace)
        var baseB = encodeChannelToLinear(spec.baseColorRgb.b, spec.colorSpace)
        var emissiveR = encodeChannelToLinear(spec.emissiveRgb.r, spec.colorSpace)
        var emissiveG = encodeChannelToLinear(spec.emissiveRgb.g, spec.colorSpace)
        var emissiveB = encodeChannelToLinear(spec.emissiveRgb.b, spec.colorSpace)

        val baseLuma =
            LUMINANCE_WEIGHT_R * baseR + LUMINANCE_WEIGHT_G * baseG + LUMINANCE_WEIGHT_B * baseB
        val emissiveLuma =
            LUMINANCE_WEIGHT_R * emissiveR + LUMINANCE_WEIGHT_G * emissiveG + LUMINANCE_WEIGHT_B * emissiveB

        // Opaque VR backdrops must vanish in AR additive mode so no muddy grey
        // rectangle floats in the real room.
        if (arAdditiveMode && spec.blendMode == AdditiveBlendMode.OPAQUE_VR_ONLY) {
            val peakLuma = if (baseLuma >= emissiveLuma) baseLuma else emissiveLuma
            if (peakLuma < OPAQUE_AR_TRANSPARENT_LUMA_THRESHOLD) {
                zeroFloats(out, outOffset, FLOATS_PER_MATERIAL)
                return FLOATS_PER_MATERIAL
            }
        }

        // Hue-preserving luminance clamp against the dimming-scaled nit ceiling.
        if (baseLuma > dimmingScale && baseLuma > 0f) {
            val scale = dimmingScale / baseLuma
            baseR = sanitizeUnit(baseR * scale)
            baseG = sanitizeUnit(baseG * scale)
            baseB = sanitizeUnit(baseB * scale)
        }
        if (emissiveLuma > dimmingScale && emissiveLuma > 0f) {
            val scale = dimmingScale / emissiveLuma
            emissiveR = sanitizeUnit(emissiveR * scale)
            emissiveG = sanitizeUnit(emissiveG * scale)
            emissiveB = sanitizeUnit(emissiveB * scale)
        }

        // vec4 0: base RGB + opacity
        out[outOffset] = baseR
        out[outOffset + 1] = baseG
        out[outOffset + 2] = baseB
        out[outOffset + 3] = sanitizeUnit(spec.opacity)

        // vec4 1: emissive RGB + fresnel rim strength
        out[outOffset + 4] = emissiveR
        out[outOffset + 5] = emissiveG
        out[outOffset + 6] = emissiveB
        out[outOffset + 7] = sanitizeUnit(spec.fresnelRimStrength)

        // vec4 2: roughness, metallic, fresnel power, blend mode
        out[outOffset + 8] = sanitizeUnit(spec.roughness)
        out[outOffset + 9] = sanitizeUnit(spec.metallic)
        out[outOffset + 10] = sanitizeFresnelPower(spec.fresnelPower)
        out[outOffset + 11] = spec.blendMode.std140Code

        // vec4 3: dimming scale, nit budget, two reserved floats
        out[outOffset + 12] = dimmingScale
        out[outOffset + 13] = nitBudget
        out[outOffset + 14] = 0f
        out[outOffset + 15] = 0f
        return FLOATS_PER_MATERIAL
    }

    /**
     * Convenience allocation-returning wrapper around [compileInto].
     *
     * Prefer [compileInto] / [packInto] in per-frame hot paths.
     */
    fun compile(
        spec: AdditiveMaterialSpec,
        dimmingLevel: Int = MIN_DIMMING_LEVEL,
        arAdditiveMode: Boolean = true,
    ): FloatArray {
        val out = FloatArray(FLOATS_PER_MATERIAL)
        compileInto(spec, dimmingLevel, arAdditiveMode, out, 0)
        return out
    }

    /**
     * Packs up to [MAX_MATERIALS] materials into [out] starting at [outOffset].
     *
     * Materials beyond [MAX_MATERIALS] are ignored. No intermediate objects or
     * arrays are allocated. Floats after the packed region are left untouched.
     *
     * @return the number of materials packed (at most [MAX_MATERIALS]).
     */
    fun packInto(
        materials: List<AdditiveMaterialSpec>,
        dimmingLevel: Int,
        arAdditiveMode: Boolean,
        out: FloatArray,
        outOffset: Int = 0,
    ): Int {
        require(outOffset >= 0) { "outOffset must not be negative (was $outOffset)" }
        val count = minOf(materials.size, MAX_MATERIALS)
        val required = count * FLOATS_PER_MATERIAL
        require(out.size - outOffset >= required) {
            "out must have at least $required floats available from offset $outOffset"
        }
        var cursor = outOffset
        for (index in 0 until count) {
            compileInto(materials[index], dimmingLevel, arAdditiveMode, out, cursor)
            cursor += FLOATS_PER_MATERIAL
        }
        return count
    }

    /**
     * Convenience wrapper around [packInto] that allocates an exactly-sized
     * array (`packedMaterialCount * 16` floats).
     */
    fun pack(
        materials: List<AdditiveMaterialSpec>,
        dimmingLevel: Int = MIN_DIMMING_LEVEL,
        arAdditiveMode: Boolean = true,
    ): FloatArray {
        val count = minOf(materials.size, MAX_MATERIALS)
        val out = FloatArray(count * FLOATS_PER_MATERIAL)
        packInto(materials, dimmingLevel, arAdditiveMode, out, 0)
        return out
    }

    // ---------------------------------------------------------------------
    // Internal scalar helpers (allocation-free)
    // ---------------------------------------------------------------------

    private fun encodeChannelToLinear(value: Float, space: MaterialColorSpace): Float = when (space) {
        MaterialColorSpace.LINEAR -> sanitizeUnit(value)
        MaterialColorSpace.SRGB -> srgbToLinearChannel(value)
    }

    private fun sanitizeFresnelPower(value: Float): Float {
        if (value.isNaN()) {
            return 0f
        }
        if (value == Float.POSITIVE_INFINITY) {
            return 64f
        }
        return value.coerceIn(0f, 64f)
    }

    private fun isZeroColor(color: RgbColor): Boolean =
        sanitizeUnit(color.r) <= 0f &&
            sanitizeUnit(color.g) <= 0f &&
            sanitizeUnit(color.b) <= 0f

    private fun zeroFloats(out: FloatArray, offset: Int, count: Int) {
        var index = 0
        while (index < count) {
            out[offset + index] = 0f
            index += 1
        }
    }
}
