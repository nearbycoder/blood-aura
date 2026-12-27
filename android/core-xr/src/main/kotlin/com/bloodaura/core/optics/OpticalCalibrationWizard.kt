package com.bloodaura.core.optics

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.tan

/**
 * Per-channel sub-pixel radial dispersion scale used to compensate waveguide
 * chromatic fringing at the edges of the 70° X Prism field of view.
 *
 * A scale of `1.0` is neutral. Values slightly below `1.0` pull that channel's
 * sample radius inward; values slightly above `1.0` push it outward. The
 * green channel is the reference axis because the human eye is most sensitive
 * to green edge sharpness.
 */
@Serializable
data class ChromaticFringeCorrectionRgb(
    val redScale: Float = 1f,
    val greenScale: Float = 1f,
    val blueScale: Float = 1f,
) {
    val isNeutral: Boolean
        get() = redScale == 1f && greenScale == 1f && blueScale == 1f

    /** Returns a copy with every channel finite and clamped to the legal band. */
    fun sanitized(): ChromaticFringeCorrectionRgb = ChromaticFringeCorrectionRgb(
        redScale = sanitizeScale(redScale),
        greenScale = sanitizeScale(greenScale),
        blueScale = sanitizeScale(blueScale),
    )

    fun scaleFor(channel: String): Float = when (channel.trim().lowercase()) {
        "r", "red" -> redScale
        "g", "green" -> greenScale
        "b", "blue" -> blueScale
        else -> 1f
    }

    companion object {
        const val MIN_SCALE: Float = 0.90f
        const val MAX_SCALE: Float = 1.10f

        val NEUTRAL: ChromaticFringeCorrectionRgb = ChromaticFringeCorrectionRgb()

        private fun sanitizeScale(value: Float): Float {
            if (!value.isFinite()) return 1f
            return value.coerceIn(MIN_SCALE, MAX_SCALE)
        }

        fun sanitize(value: ChromaticFringeCorrectionRgb): ChromaticFringeCorrectionRgb = value.sanitized()
    }
}

/**
 * Complete optical calibration for XREAL Aura's dual 1920×1200 Sony
 * Micro-OLED panels (70° diagonal FOV, 32 PPD).
 *
 * All values are stored raw and sanitised on demand via [sanitized] so a
 * partially edited draft can never feed invalid optics into the renderer.
 */
@Serializable
data class OpticalCalibrationProfile(
    /** Inter-pupillary distance in millimetres, 52.0..78.0. */
    val ipdMm: Float = OpticalCalibrationMath.NOMINAL_IPD_MM,

    /** Whether a prescription lens insert sits behind the X Prism combiner. */
    val prescriptionInsertEnabled: Boolean = false,

    /** Left eye spherical correction in dioptres, -10.0..+6.0. */
    val leftSphereDiopters: Float = 0f,

    /** Right eye spherical correction in dioptres, -10.0..+6.0. */
    val rightSphereDiopters: Float = 0f,

    /** Left eye cylindrical correction in dioptres, -6.0..+6.0. */
    val leftCylinderDiopters: Float = 0f,

    /** Right eye cylindrical correction in dioptres, -6.0..+6.0. */
    val rightCylinderDiopters: Float = 0f,

    /** Left eye cylinder axis in degrees, normalised into 0..180. */
    val leftAxisDeg: Float = 0f,

    /** Right eye cylinder axis in degrees, normalised into 0..180. */
    val rightAxisDeg: Float = 0f,

    /** Left eye nose-pad height micro-prism trim in pixels, ±40. */
    val verticalOffsetPxLeft: Float = 0f,

    /** Right eye nose-pad height micro-prism trim in pixels, ±40. */
    val verticalOffsetPxRight: Float = 0f,

    /** Comfortable binocular fusion trim in degrees, -1.5..+1.5. */
    val horizontalVergenceTrimDeg: Float = 0f,

    /** Per-channel sub-pixel radial dispersion correction for edge crispness. */
    val chromaticFringeCorrectionRgb: ChromaticFringeCorrectionRgb = ChromaticFringeCorrectionRgb(),

    /** Eye relief in millimetres, 12.0..24.0. */
    val eyeReliefMm: Float = OpticalCalibrationMath.NOMINAL_EYE_RELIEF_MM,
) {
    /** True when an insert is active and carries non-zero refractive power. */
    val hasRefractiveCorrection: Boolean
        get() = prescriptionInsertEnabled && (
            leftSphereDiopters != 0f ||
                rightSphereDiopters != 0f ||
                leftCylinderDiopters != 0f ||
                rightCylinderDiopters != 0f
            )

    /** True when the right eye carries cylindrical correction with a usable axis. */
    val hasRightAstigmatism: Boolean
        get() = prescriptionInsertEnabled && rightCylinderDiopters != 0f

    /** True when the left eye carries cylindrical correction with a usable axis. */
    val hasLeftAstigmatism: Boolean
        get() = prescriptionInsertEnabled && leftCylinderDiopters != 0f

    /** Returns a copy with every field finite and clamped to its legal range. */
    fun sanitized(): OpticalCalibrationProfile = OpticalCalibrationProfile(
        ipdMm = sanitizeInRange(ipdMm, OpticalCalibrationMath.NOMINAL_IPD_MM, OpticalCalibrationMath.MIN_IPD_MM, OpticalCalibrationMath.MAX_IPD_MM),
        prescriptionInsertEnabled = prescriptionInsertEnabled,
        leftSphereDiopters = sanitizeInRange(
            leftSphereDiopters,
            0f,
            OpticalCalibrationMath.MIN_SPHERE_DIOPTERS,
            OpticalCalibrationMath.MAX_SPHERE_DIOPTERS,
        ),
        rightSphereDiopters = sanitizeInRange(
            rightSphereDiopters,
            0f,
            OpticalCalibrationMath.MIN_SPHERE_DIOPTERS,
            OpticalCalibrationMath.MAX_SPHERE_DIOPTERS,
        ),
        leftCylinderDiopters = sanitizeInRange(
            leftCylinderDiopters,
            0f,
            OpticalCalibrationMath.MIN_CYLINDER_DIOPTERS,
            OpticalCalibrationMath.MAX_CYLINDER_DIOPTERS,
        ),
        rightCylinderDiopters = sanitizeInRange(
            rightCylinderDiopters,
            0f,
            OpticalCalibrationMath.MIN_CYLINDER_DIOPTERS,
            OpticalCalibrationMath.MAX_CYLINDER_DIOPTERS,
        ),
        leftAxisDeg = sanitizeAxis(leftAxisDeg),
        rightAxisDeg = sanitizeAxis(rightAxisDeg),
        verticalOffsetPxLeft = sanitizeInRange(
            verticalOffsetPxLeft,
            0f,
            -OpticalCalibrationMath.MAX_VERTICAL_OFFSET_PX,
            OpticalCalibrationMath.MAX_VERTICAL_OFFSET_PX,
        ),
        verticalOffsetPxRight = sanitizeInRange(
            verticalOffsetPxRight,
            0f,
            -OpticalCalibrationMath.MAX_VERTICAL_OFFSET_PX,
            OpticalCalibrationMath.MAX_VERTICAL_OFFSET_PX,
        ),
        horizontalVergenceTrimDeg = sanitizeInRange(
            horizontalVergenceTrimDeg,
            0f,
            -OpticalCalibrationMath.MAX_VERGENCE_TRIM_DEG,
            OpticalCalibrationMath.MAX_VERGENCE_TRIM_DEG,
        ),
        chromaticFringeCorrectionRgb = chromaticFringeCorrectionRgb.sanitized(),
        eyeReliefMm = sanitizeInRange(
            eyeReliefMm,
            OpticalCalibrationMath.NOMINAL_EYE_RELIEF_MM,
            OpticalCalibrationMath.MIN_EYE_RELIEF_MM,
            OpticalCalibrationMath.MAX_EYE_RELIEF_MM,
        ),
    )

    companion object {
        private fun sanitizeInRange(value: Float, fallback: Float, minValue: Float, maxValue: Float): Float {
            if (!value.isFinite()) return fallback
            return value.coerceIn(minValue, maxValue)
        }

        private fun sanitizeAxis(value: Float): Float {
            if (!value.isFinite()) return 0f
            val wrapped = value % OpticalCalibrationMath.MAX_AXIS_DEG
            return if (wrapped < 0f) wrapped + OpticalCalibrationMath.MAX_AXIS_DEG else wrapped
        }

        fun sanitize(value: OpticalCalibrationProfile): OpticalCalibrationProfile = value.sanitized()
    }
}

/**
 * Guided five-step optical calibration flow plus terminal [COMPLETE] state.
 * Each step carries operator-facing guidance so the UI can render the wizard
 * without knowing the optical maths.
 */
enum class CalibrationStep(
    val displayName: String,
    val instruction: String,
    val index: Int,
) {
    WELCOME_FIT(
        displayName = "Welcome & Fit",
        instruction = "Mount Aura, adjust the nose pads and confirm the headset sits level on your cheeks.",
        index = 0,
    ),
    NOSEPAD_VERTICAL(
        displayName = "Nose-Pad Vertical Alignment",
        instruction = "Align the left and right crosshair targets with the horizontal vernier rails using nose-pad height.",
        index = 1,
    ),
    IPD_VERNIER(
        displayName = "IPD Vernier Alignment",
        instruction = "Slide the inter-pupillary distance until the left/right vernier needles fuse into one crisp vertical line.",
        index = 2,
    ),
    EDGE_SHARPNESS_PADDING(
        displayName = "Edge Sharpness & Padding",
        instruction = "Fine-tune RGB dispersion correction and HUD edge padding for the sharpest text at the corners.",
        index = 3,
    ),
    COMFORT_VERIFY(
        displayName = "Comfort Verify",
        instruction = "Hold a distant target for 10 seconds and confirm there is no double vision, eyestrain or corner clipping.",
        index = 4,
    ),
    COMPLETE(
        displayName = "Calibration Complete",
        instruction = "Your optical profile is saved and ready for the workspace renderer.",
        index = 5,
    ),
    ;

    val next: CalibrationStep?
        get() = entries.getOrNull(ordinal + 1)

    val previous: CalibrationStep?
        get() = entries.getOrNull(ordinal - 1)

    val isCompletion: Boolean
        get() = this == COMPLETE

    val canAdvance: Boolean
        get() = next != null

    val canRetreat: Boolean
        get() = previous != null

    /** Linear progress through the guided flow, `0f` at welcome and `1f` at complete. */
    val progressFraction: Float
        get() = ordinal.toFloat() / (entries.size - 1).toFloat()

    companion object {
        /** Total enum states including [COMPLETE]. */
        const val STATE_COUNT: Int = 6

        /** Number of interactive steps before the terminal completion screen. */
        const val INTERACTIVE_STEP_COUNT: Int = 5

        fun fromName(name: String): CalibrationStep? {
            val trimmed = name.trim()
            return entries.firstOrNull { it.name == trimmed || it.name.equals(trimmed, ignoreCase = true) }
        }
    }
}

/** Name/value defaults for the profile switcher. */
object OpticalCalibrationProfiles {
    const val WITHOUT_CONTACTS: String = "Without Contacts"
    const val WITH_PRESCRIPTION_INSERT: String = "With Prescription Insert"
    const val GUEST: String = "Guest"
    const val DEFAULT_PROFILE_NAME: String = WITHOUT_CONTACTS
    const val MAX_PROFILE_NAME_LENGTH: Int = 48

    val DEFAULT_NAMES: List<String> = listOf(
        WITHOUT_CONTACTS,
        WITH_PRESCRIPTION_INSERT,
        GUEST,
    )

    fun defaultProfiles(): Map<String, OpticalCalibrationProfile> = linkedMapOf(
        WITHOUT_CONTACTS to OpticalCalibrationProfile(),
        WITH_PRESCRIPTION_INSERT to OpticalCalibrationProfile(
            prescriptionInsertEnabled = true,
        ),
        GUEST to OpticalCalibrationProfile(),
    )

    fun defaultProfileFor(name: String): OpticalCalibrationProfile = defaultProfiles()[name] ?: OpticalCalibrationProfile()

    /** Cleans imported map keys and profile values, preserving insertion order. */
    fun sanitizeProfiles(raw: Map<String, OpticalCalibrationProfile>): Map<String, OpticalCalibrationProfile> {
        val cleaned = linkedMapOf<String, OpticalCalibrationProfile>()
        for ((rawName, rawProfile) in raw) {
            val name = rawName.trim().take(MAX_PROFILE_NAME_LENGTH)
            if (name.isEmpty()) continue
            cleaned[name] = rawProfile.sanitized()
        }
        if (cleaned.isEmpty()) return defaultProfiles()
        return cleaned
    }

    fun isValidProfileName(name: String): Boolean {
        val trimmed = name.trim()
        return trimmed.isNotEmpty() && trimmed.length <= MAX_PROFILE_NAME_LENGTH
    }
}

/** Serializable envelope used by JSON export/import. */
@Serializable
data class CalibrationProfileBundle(
    val schemaVersion: Int = 1,
    val activeProfileName: String = OpticalCalibrationProfiles.DEFAULT_PROFILE_NAME,
    val profiles: Map<String, OpticalCalibrationProfile> = emptyMap(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}

/** Signed eye-box displacement in pixels for the configured IPD. */
data class EyeBoxShift(
    val totalShiftPx: Float,
    val leftEyeShiftPx: Float,
    val rightEyeShiftPx: Float,
) {
    val isNeutral: Boolean
        get() = abs(totalShiftPx) < 1e-4f
}

/** Inner HUD viewport rectangle in per-eye panel pixels. */
data class SafeViewportRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float
        get() = right - left

    val height: Float
        get() = bottom - top

    val centerX: Float
        get() = (left + right) / 2f

    val centerY: Float
        get() = (top + bottom) / 2f

    val isValid: Boolean
        get() = right > left && bottom > top

    fun contains(x: Float, y: Float): Boolean = x >= left && x <= right && y >= top && y <= bottom
}

/** Asymmetric off-axis projection frustum in tangent-plane units. */
data class StereoFrustum(
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
) {
    val width: Float
        get() = right - left

    val height: Float
        get() = top - bottom

    val centerX: Float
        get() = (left + right) / 2f

    val centerY: Float
        get() = (top + bottom) / 2f

    /** True when the frustum is not symmetric around the optical axis. */
    val isAsymmetric: Boolean
        get() = abs(left + right) > 1e-4f || abs(top + bottom) > 1e-4f

    val horizontalFovDeg: Float
        get() = (atan(right) - atan(left)) * OpticalCalibrationMath.RAD_TO_DEG

    val verticalFovDeg: Float
        get() = (atan(top) - atan(bottom)) * OpticalCalibrationMath.RAD_TO_DEG
}

/** Left and right per-eye projection frusta. */
data class StereoFrustumPair(
    val leftEye: StereoFrustum,
    val rightEye: StereoFrustum,
)

/** Snapshot of every derived optical quantity for a profile. */
data class OpticalCalibrationMetrics(
    val eyeBox: EyeBoxShift,
    val effectiveEyeReliefMm: Float,
    val safeViewport: SafeViewportRect,
    val stereoFrustum: StereoFrustumPair,
    val verticalAlignmentDeltaPx: Float,
    val vergenceTrimPx: Float,
) {
    companion object {
        fun from(profile: OpticalCalibrationProfile): OpticalCalibrationMetrics {
            val sanitized = profile.sanitized()
            return OpticalCalibrationMetrics(
                eyeBox = OpticalCalibrationMath.eyeBoxShift(sanitized),
                effectiveEyeReliefMm = OpticalCalibrationMath.effectiveEyeReliefMm(sanitized),
                safeViewport = OpticalCalibrationMath.safeHudViewport(sanitized),
                stereoFrustum = OpticalCalibrationMath.stereoFrustumPair(sanitized),
                verticalAlignmentDeltaPx = OpticalCalibrationMath.verticalAlignmentDeltaPx(sanitized),
                vergenceTrimPx = OpticalCalibrationMath.vergenceTrimPx(sanitized),
            )
        }
    }
}

/**
 * Optical maths for Aura's dual Micro-OLED optics.
 *
 * Geometry anchors:
 *  - per-eye panel: 1920 × 1200, 70° diagonal FOV (61.4° H × 40.7° V), 32 PPD
 *  - nominal IPD: 63 mm, nominal eye relief: 18 mm
 *  - prescription inserts add 3.5 mm of optical stack thickness
 */
object OpticalCalibrationMath {
    const val NOMINAL_IPD_MM: Float = 63f
    const val MIN_IPD_MM: Float = 52f
    const val MAX_IPD_MM: Float = 78f

    const val NOMINAL_EYE_RELIEF_MM: Float = 18f
    const val MIN_EYE_RELIEF_MM: Float = 12f
    const val MAX_EYE_RELIEF_MM: Float = 24f
    const val PRESCRIPTION_INSERT_THICKNESS_MM: Float = 3.5f

    const val MIN_SPHERE_DIOPTERS: Float = -10f
    const val MAX_SPHERE_DIOPTERS: Float = 6f
    const val MIN_CYLINDER_DIOPTERS: Float = -6f
    const val MAX_CYLINDER_DIOPTERS: Float = 6f
    const val MAX_AXIS_DEG: Float = 180f

    const val MAX_VERTICAL_OFFSET_PX: Float = 40f
    const val MAX_VERGENCE_TRIM_DEG: Float = 1.5f

    const val PANEL_WIDTH_PX: Float = AuraHardwareProfile.RESOLUTION_PER_EYE_W.toFloat()
    const val PANEL_HEIGHT_PX: Float = AuraHardwareProfile.RESOLUTION_PER_EYE_H.toFloat()
    const val PPD: Float = AuraHardwareProfile.PPD
    const val FOV_HORIZONTAL_DEG: Float = AuraHardwareProfile.FOV_HORIZONTAL_DEG
    const val FOV_VERTICAL_DEG: Float = AuraHardwareProfile.FOV_VERTICAL_DEG
    const val COMFORT_CONE_H_DEG: Float = AuraHardwareProfile.COMFORT_CONE_H_DEG
    const val COMFORT_CONE_V_DEG: Float = AuraHardwareProfile.COMFORT_CONE_V_DEG

    /** Radians-to-degrees and back helpers kept local to avoid magic numbers. */
    val RAD_TO_DEG: Float = (180.0 / PI).toFloat()
    val DEG_TO_RAD: Float = (PI / 180.0).toFloat()

    /**
     * Raster shift per millimetre of IPD error. Each eye moves half the
     * inter-pupillary delta across the eye box; at the nominal 18 mm eye
     * relief one millimetre subtends `1 / 18` radians = 3.183°, which at
     * 32 PPD is ~101.86 px total, or ~50.93 px for the per-eye component.
     */
    val PX_PER_MM: Float = PPD * RAD_TO_DEG / (2f * NOMINAL_EYE_RELIEF_MM)

    /** HUD edge margin inside the comfort cone (54° × 34°). */
    val BASE_MARGIN_X_PX: Float = (PANEL_WIDTH_PX - PANEL_WIDTH_PX * (COMFORT_CONE_H_DEG / FOV_HORIZONTAL_DEG)) / 2f
    val BASE_MARGIN_Y_PX: Float = (PANEL_HEIGHT_PX - PANEL_HEIGHT_PX * (COMFORT_CONE_V_DEG / FOV_VERTICAL_DEG)) / 2f

    /** Extra margin per millimetre of effective eye relief beyond nominal. */
    const val EXTRA_MARGIN_X_PX_PER_MM: Float = 8f
    const val EXTRA_MARGIN_Y_PX_PER_MM: Float = 5f

    /** Horizontal tolerance for declaring the left/right nose-pad trim aligned. */
    const val VERTICAL_ALIGN_TOLERANCE_PX: Float = 1f

    /**
     * Effective eye-box pixel shift for the configured IPD:
     * `(ipdMm - 63f) * pxPerMm`. Positive values indicate a wider-than-nominal
     * IPD (left eye box displaced temporally, right eye box displaced temporally).
     */
    fun effectiveEyeBoxShiftPx(profile: OpticalCalibrationProfile): Float {
        val sanitized = profile.sanitized()
        return (sanitized.ipdMm - NOMINAL_IPD_MM) * PX_PER_MM
    }

    fun eyeBoxShift(profile: OpticalCalibrationProfile): EyeBoxShift {
        val total = effectiveEyeBoxShiftPx(profile)
        val perEye = total / 2f
        return EyeBoxShift(
            totalShiftPx = total,
            leftEyeShiftPx = -perEye,
            rightEyeShiftPx = perEye,
        )
    }

    /** Eye relief plus prescription insert thickness when an insert is fitted. */
    fun effectiveEyeReliefMm(profile: OpticalCalibrationProfile): Float {
        val sanitized = profile.sanitized()
        val insertThickness = if (sanitized.prescriptionInsertEnabled) PRESCRIPTION_INSERT_THICKNESS_MM else 0f
        return sanitized.eyeReliefMm + insertThickness
    }

    /** Horizontal edge padding added by eye relief and insert thickness. */
    fun horizontalEdgePaddingPx(profile: OpticalCalibrationProfile): Float {
        val sanitized = profile.sanitized()
        val extraRelief = max(0f, effectiveEyeReliefMm(sanitized) - NOMINAL_EYE_RELIEF_MM)
        return BASE_MARGIN_X_PX + extraRelief * EXTRA_MARGIN_X_PX_PER_MM
    }

    /** Vertical edge padding added by eye relief and insert thickness. */
    fun verticalEdgePaddingPx(profile: OpticalCalibrationProfile): Float {
        val sanitized = profile.sanitized()
        val extraRelief = max(0f, effectiveEyeReliefMm(sanitized) - NOMINAL_EYE_RELIEF_MM)
        return BASE_MARGIN_Y_PX + extraRelief * EXTRA_MARGIN_Y_PX_PER_MM
    }

    /**
     * Safe inner HUD viewport in per-eye panel pixels. Keeping HUD corners
     * inside this rect holds text within the optical sweet spot after eye
     * relief and prescription-insert thickness erode the effective FOV, and
     * accounts for the worst-case nose-pad vertical image shift so corners
     * are never clipped.
     */
    fun safeHudViewport(profile: OpticalCalibrationProfile): SafeViewportRect {
        val sanitized = profile.sanitized()
        val marginX = horizontalEdgePaddingPx(sanitized)
        val marginY = verticalEdgePaddingPx(sanitized)

        val maxDownwardShift = max(0f, max(sanitized.verticalOffsetPxLeft, sanitized.verticalOffsetPxRight))
        val maxUpwardShift = max(0f, max(-sanitized.verticalOffsetPxLeft, -sanitized.verticalOffsetPxRight))

        val rawLeft = marginX
        val rawRight = PANEL_WIDTH_PX - marginX
        val rawTop = marginY + maxUpwardShift
        val rawBottom = PANEL_HEIGHT_PX - marginY - maxDownwardShift

        // Never allow a degenerate rect even if future constants tighten margins.
        val minWidth = PANEL_WIDTH_PX * 0.25f
        val minHeight = PANEL_HEIGHT_PX * 0.25f
        val left = rawLeft.coerceIn(0f, PANEL_WIDTH_PX - minWidth)
        val right = rawRight.coerceIn(left + minWidth, PANEL_WIDTH_PX)
        val top = rawTop.coerceIn(0f, PANEL_HEIGHT_PX - minHeight)
        val bottom = rawBottom.coerceIn(top + minHeight, PANEL_HEIGHT_PX)

        return SafeViewportRect(left = left, top = top, right = right, bottom = bottom)
    }

    /** Signed vertical nose-pad misalignment (left offset minus right offset). */
    fun verticalAlignmentDeltaPx(profile: OpticalCalibrationProfile): Float {
        val sanitized = profile.sanitized()
        return sanitized.verticalOffsetPxLeft - sanitized.verticalOffsetPxRight
    }

    fun isVerticallyAligned(profile: OpticalCalibrationProfile): Boolean =
        abs(verticalAlignmentDeltaPx(profile)) <= VERTICAL_ALIGN_TOLERANCE_PX

    /** Vernier fusion target shift in pixels for the horizontal vergence trim. */
    fun vergenceTrimPx(profile: OpticalCalibrationProfile): Float {
        val sanitized = profile.sanitized()
        return sanitized.horizontalVergenceTrimDeg * PPD
    }

    /**
     * Per-eye stereo projection frusta in tangent units. IPD mismatch shifts
     * the two frusta in opposite horizontal directions, vergence trim moves
     * them nasally/temporally, and nose-pad offsets shift each eye vertically.
     */
    fun stereoFrustumPair(profile: OpticalCalibrationProfile): StereoFrustumPair {
        val sanitized = profile.sanitized()
        val halfWidth = tan(FOV_HORIZONTAL_DEG * DEG_TO_RAD / 2f)
        val halfHeight = tan(FOV_VERTICAL_DEG * DEG_TO_RAD / 2f)
        val halfPanelWidth = PANEL_WIDTH_PX / 2f
        val halfPanelHeight = PANEL_HEIGHT_PX / 2f

        val perEyeShiftPx = effectiveEyeBoxShiftPx(sanitized) / 2f
        val ipdAsymmetryTan = (perEyeShiftPx / halfPanelWidth) * halfWidth
        val vergenceTan = tan(sanitized.horizontalVergenceTrimDeg * DEG_TO_RAD)

        // Positive vergence trim converges both eyes toward the nose: the left
        // eye shifts right (+x) and the right eye shifts left (-x).
        val leftHorizontalOffset = -ipdAsymmetryTan + vergenceTan
        val rightHorizontalOffset = ipdAsymmetryTan - vergenceTan

        val leftVerticalOffset = -(sanitized.verticalOffsetPxLeft / halfPanelHeight) * halfHeight
        val rightVerticalOffset = -(sanitized.verticalOffsetPxRight / halfPanelHeight) * halfHeight

        val leftEye = StereoFrustum(
            left = -halfWidth + leftHorizontalOffset,
            right = halfWidth + leftHorizontalOffset,
            top = halfHeight + leftVerticalOffset,
            bottom = -halfHeight + leftVerticalOffset,
        )
        val rightEye = StereoFrustum(
            left = -halfWidth + rightHorizontalOffset,
            right = halfWidth + rightHorizontalOffset,
            top = halfHeight + rightVerticalOffset,
            bottom = -halfHeight + rightVerticalOffset,
        )
        return StereoFrustumPair(leftEye = leftEye, rightEye = rightEye)
    }

    fun metrics(profile: OpticalCalibrationProfile): OpticalCalibrationMetrics = OpticalCalibrationMetrics.from(profile)
}

/** JSON codec for calibration profiles and bundles. */
object OpticalCalibrationCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
        isLenient = false
    }

    fun encodeProfile(profile: OpticalCalibrationProfile): String =
        json.encodeToString(profile.sanitized())

    fun decodeProfile(payload: String): OpticalCalibrationProfile? =
        runCatching { json.decodeFromString<OpticalCalibrationProfile>(payload.trim()) }
            .getOrNull()
            ?.sanitized()

    fun encodeBundle(bundle: CalibrationProfileBundle): String =
        json.encodeToString(sanitizeBundle(bundle))

    fun decodeBundle(payload: String): CalibrationProfileBundle? =
        runCatching { json.decodeFromString<CalibrationProfileBundle>(payload.trim()) }
            .getOrNull()
            ?.let { sanitizeBundle(it) }

    /**
     * Decodes either a full bundle (`profiles` map), a single profile object,
     * or a bare `name -> profile` JSON map. Returns `null` for malformed input.
     */
    fun decodeAny(payload: String): CalibrationProfileBundle? {
        val trimmed = payload.trim()
        if (trimmed.isEmpty()) return null

        val asBundle = runCatching { json.decodeFromString<CalibrationProfileBundle>(trimmed) }.getOrNull()
        if (asBundle != null && asBundle.profiles.isNotEmpty()) {
            return sanitizeBundle(asBundle)
        }

        // Try a bare name -> profile map before a single profile, because the
        // lenient profile decoder would otherwise accept any unknown-key object.
        val asMap = runCatching { json.decodeFromString<Map<String, OpticalCalibrationProfile>>(trimmed) }.getOrNull()
        if (!asMap.isNullOrEmpty()) {
            val cleaned = OpticalCalibrationProfiles.sanitizeProfiles(asMap)
            return CalibrationProfileBundle(
                schemaVersion = CalibrationProfileBundle.CURRENT_SCHEMA_VERSION,
                activeProfileName = cleaned.keys.first(),
                profiles = cleaned,
            )
        }

        val asProfile = runCatching { json.decodeFromString<OpticalCalibrationProfile>(trimmed) }.getOrNull()
        if (asProfile != null) {
            val hasProfileField = trimmed.contains("\"ipdMm\"") ||
                trimmed.contains("\"eyeReliefMm\"") ||
                trimmed.contains("\"prescriptionInsertEnabled\"")
            if (hasProfileField) {
                val profiles = linkedMapOf<String, OpticalCalibrationProfile>(
                    OpticalCalibrationProfiles.GUEST to asProfile.sanitized(),
                )
                return CalibrationProfileBundle(
                    schemaVersion = CalibrationProfileBundle.CURRENT_SCHEMA_VERSION,
                    activeProfileName = OpticalCalibrationProfiles.GUEST,
                    profiles = profiles,
                )
            }
        }
        return null
    }

    fun sanitizeBundle(bundle: CalibrationProfileBundle): CalibrationProfileBundle {
        val cleaned = OpticalCalibrationProfiles.sanitizeProfiles(bundle.profiles)
        val cleanedActive = bundle.activeProfileName.trim().take(OpticalCalibrationProfiles.MAX_PROFILE_NAME_LENGTH)
        val active = if (cleaned.containsKey(cleanedActive)) {
            cleanedActive
        } else {
            cleaned.keys.first()
        }
        return CalibrationProfileBundle(
            schemaVersion = maxOf(1, bundle.schemaVersion),
            activeProfileName = active,
            profiles = cleaned,
        )
    }
}

/** Immutable snapshot emitted by [OpticalCalibrationWizard.state]. */
data class OpticalCalibrationState(
    val step: CalibrationStep = CalibrationStep.WELCOME_FIT,
    val profile: OpticalCalibrationProfile = OpticalCalibrationProfile(),
    val activeProfileName: String = OpticalCalibrationProfiles.DEFAULT_PROFILE_NAME,
    val profiles: Map<String, OpticalCalibrationProfile> = OpticalCalibrationProfiles.defaultProfiles(),
    val completedSteps: Set<CalibrationStep> = emptySet(),
    val isDirty: Boolean = false,
    val lastMessage: String? = null,
) {
    val profileNames: List<String>
        get() = profiles.keys.toList()

    val isComplete: Boolean
        get() = step == CalibrationStep.COMPLETE

    val canAdvance: Boolean
        get() = step.canAdvance

    val canRetreat: Boolean
        get() = step.canRetreat

    val progressFraction: Float
        get() = step.progressFraction

    val metrics: OpticalCalibrationMetrics
        get() = OpticalCalibrationMetrics.from(profile)

    val savedProfile: OpticalCalibrationProfile?
        get() = profiles[activeProfileName]
}

/**
 * Stateful five-step calibration wizard with multi-profile storage and JSON
 * import/export. All mutations are sanitised before entering the StateFlow.
 */
class OpticalCalibrationWizard(
    initialProfiles: Map<String, OpticalCalibrationProfile> = OpticalCalibrationProfiles.defaultProfiles(),
    initialProfileName: String = OpticalCalibrationProfiles.DEFAULT_PROFILE_NAME,
    initialStep: CalibrationStep = CalibrationStep.WELCOME_FIT,
) {
    private val _state: MutableStateFlow<OpticalCalibrationState>
    val state: StateFlow<OpticalCalibrationState>

    init {
        val cleanedProfiles = OpticalCalibrationProfiles.sanitizeProfiles(initialProfiles)
        val configuredName = initialProfileName.trim().take(OpticalCalibrationProfiles.MAX_PROFILE_NAME_LENGTH)
        val activeName = if (cleanedProfiles.containsKey(configuredName)) {
            configuredName
        } else {
            cleanedProfiles.keys.first()
        }
        val activeProfile = cleanedProfiles.getValue(activeName)
        _state = MutableStateFlow(
            OpticalCalibrationState(
                step = initialStep,
                profile = activeProfile,
                activeProfileName = activeName,
                profiles = cleanedProfiles,
                completedSteps = emptySet(),
                isDirty = false,
                lastMessage = null,
            ),
        )
        state = _state.asStateFlow()
    }

    private inline fun mutate(transform: (OpticalCalibrationState) -> OpticalCalibrationState) {
        _state.value = transform(_state.value)
    }

    // ── Draft profile editing ───────────────────────────────────────────────

    fun updateProfile(profile: OpticalCalibrationProfile) {
        val sanitized = profile.sanitized()
        mutate { current ->
            current.copy(
                profile = sanitized,
                isDirty = sanitized != current.profiles[current.activeProfileName],
                lastMessage = null,
            )
        }
    }

    fun transformProfile(transform: (OpticalCalibrationProfile) -> OpticalCalibrationProfile) {
        val current = _state.value
        val sanitized = transform(current.profile).sanitized()
        mutate {
            current.copy(
                profile = sanitized,
                isDirty = sanitized != current.profiles[current.activeProfileName],
                lastMessage = null,
            )
        }
    }

    fun setIpdMm(value: Float) = transformProfile { it.copy(ipdMm = value) }

    fun adjustIpdMm(deltaMm: Float) = transformProfile { it.copy(ipdMm = it.ipdMm + deltaMm) }

    fun setEyeReliefMm(value: Float) = transformProfile { it.copy(eyeReliefMm = value) }

    fun setPrescriptionInsertEnabled(enabled: Boolean) = transformProfile { it.copy(prescriptionInsertEnabled = enabled) }

    fun setLeftSphereDiopters(value: Float) = transformProfile { it.copy(leftSphereDiopters = value) }

    fun setRightSphereDiopters(value: Float) = transformProfile { it.copy(rightSphereDiopters = value) }

    fun setLeftCylinderDiopters(value: Float) = transformProfile { it.copy(leftCylinderDiopters = value) }

    fun setRightCylinderDiopters(value: Float) = transformProfile { it.copy(rightCylinderDiopters = value) }

    fun setLeftAxisDeg(value: Float) = transformProfile { it.copy(leftAxisDeg = value) }

    fun setRightAxisDeg(value: Float) = transformProfile { it.copy(rightAxisDeg = value) }

    fun setVerticalOffsetLeftPx(value: Float) = transformProfile { it.copy(verticalOffsetPxLeft = value) }

    fun setVerticalOffsetRightPx(value: Float) = transformProfile { it.copy(verticalOffsetPxRight = value) }

    fun setVerticalOffsetsPx(leftPx: Float, rightPx: Float) = transformProfile {
        it.copy(verticalOffsetPxLeft = leftPx, verticalOffsetPxRight = rightPx)
    }

    fun adjustVerticalOffsetLeftPx(deltaPx: Float) = transformProfile {
        it.copy(verticalOffsetPxLeft = it.verticalOffsetPxLeft + deltaPx)
    }

    fun adjustVerticalOffsetRightPx(deltaPx: Float) = transformProfile {
        it.copy(verticalOffsetPxRight = it.verticalOffsetPxRight + deltaPx)
    }

    fun setHorizontalVergenceTrimDeg(value: Float) = transformProfile { it.copy(horizontalVergenceTrimDeg = value) }

    fun setChromaticFringeCorrection(correction: ChromaticFringeCorrectionRgb) =
        transformProfile { it.copy(chromaticFringeCorrectionRgb = correction) }

    // ── Step state machine ──────────────────────────────────────────────────

    /** Advances one step, committing the draft profile on entering [CalibrationStep.COMPLETE]. */
    fun advance(): CalibrationStep {
        val current = _state.value
        val nextStep = current.step.next ?: return current.step
        val sanitized = current.profile.sanitized()
        val completed = current.completedSteps + current.step

        if (nextStep == CalibrationStep.COMPLETE) {
            val profiles = LinkedHashMap(current.profiles)
            profiles[current.activeProfileName] = sanitized
            _state.value = current.copy(
                step = nextStep,
                profile = sanitized,
                profiles = profiles,
                completedSteps = completed,
                isDirty = false,
                lastMessage = "Calibration saved to ${current.activeProfileName}",
            )
        } else {
            _state.value = current.copy(
                step = nextStep,
                profile = sanitized,
                completedSteps = completed,
                lastMessage = null,
            )
        }
        return nextStep
    }

    /** Steps backwards one screen, staying at [CalibrationStep.WELCOME_FIT] at the start. */
    fun retreat(): CalibrationStep {
        val current = _state.value
        val previousStep = current.step.previous ?: return current.step
        _state.value = current.copy(step = previousStep, lastMessage = null)
        return previousStep
    }

    /** Direct step navigation used by sidebar/progress controls. */
    fun jumpToStep(step: CalibrationStep): CalibrationStep {
        val current = _state.value
        if (current.step == step) return step
        val sanitized = current.profile.sanitized()
        if (step == CalibrationStep.COMPLETE) {
            val profiles = LinkedHashMap(current.profiles)
            profiles[current.activeProfileName] = sanitized
            _state.value = current.copy(
                step = step,
                profile = sanitized,
                profiles = profiles,
                completedSteps = current.completedSteps + current.step,
                isDirty = false,
                lastMessage = "Calibration saved to ${current.activeProfileName}",
            )
        } else {
            _state.value = current.copy(
                step = step,
                profile = sanitized,
                lastMessage = null,
            )
        }
        return step
    }

    /** Returns to the first step, discarding unsaved draft edits. */
    fun restart(): OpticalCalibrationState {
        val current = _state.value
        val stored = current.profiles[current.activeProfileName] ?: current.profile.sanitized()
        val next = current.copy(
            step = CalibrationStep.WELCOME_FIT,
            profile = stored,
            completedSteps = emptySet(),
            isDirty = false,
            lastMessage = null,
        )
        _state.value = next
        return next
    }

    /** Discards unsaved edits without changing the current step. */
    fun discardChanges(): OpticalCalibrationState {
        val current = _state.value
        val stored = current.profiles[current.activeProfileName] ?: current.profile.sanitized()
        val next = current.copy(
            profile = stored,
            isDirty = false,
            lastMessage = null,
        )
        _state.value = next
        return next
    }

    // ── Multi-profile storage ───────────────────────────────────────────────

    /** Loads a stored profile and restarts the wizard at the welcome step. */
    fun selectProfile(name: String): Boolean {
        val current = _state.value
        val trimmed = name.trim()
        val stored = current.profiles[trimmed] ?: return false
        _state.value = current.copy(
            step = CalibrationStep.WELCOME_FIT,
            profile = stored.sanitized(),
            activeProfileName = trimmed,
            completedSteps = emptySet(),
            isDirty = false,
            lastMessage = null,
        )
        return true
    }

    /**
     * Commits the current draft under [name] (defaults to the active profile).
     * Rejects blank or over-long names without mutating the profile map.
     */
    fun saveActiveProfile(name: String? = null): Boolean {
        val current = _state.value
        val resolved = (name ?: current.activeProfileName).trim()
        if (!OpticalCalibrationProfiles.isValidProfileName(resolved)) {
            _state.value = current.copy(lastMessage = "Profile name must be 1..${OpticalCalibrationProfiles.MAX_PROFILE_NAME_LENGTH} characters")
            return false
        }
        val sanitized = current.profile.sanitized()
        val profiles = LinkedHashMap(current.profiles)
        profiles[resolved] = sanitized
        _state.value = current.copy(
            profile = sanitized,
            activeProfileName = resolved,
            profiles = profiles,
            isDirty = false,
            lastMessage = "Saved profile \"$resolved\"",
        )
        return true
    }

    /** Deletes a non-active-safe profile, always keeping at least one profile. */
    fun deleteProfile(name: String): Boolean {
        val current = _state.value
        val trimmed = name.trim()
        if (!current.profiles.containsKey(trimmed)) return false
        if (current.profiles.size <= 1) {
            _state.value = current.copy(lastMessage = "At least one optical profile must remain")
            return false
        }
        val profiles = LinkedHashMap(current.profiles)
        profiles.remove(trimmed)
        val stillActive = trimmed != current.activeProfileName
        if (stillActive) {
            _state.value = current.copy(
                profiles = profiles,
                lastMessage = "Deleted profile \"$trimmed\"",
            )
        } else {
            val nextName = profiles.keys.first()
            val nextProfile = profiles.getValue(nextName)
            _state.value = current.copy(
                step = CalibrationStep.WELCOME_FIT,
                profile = nextProfile,
                activeProfileName = nextName,
                profiles = profiles,
                completedSteps = emptySet(),
                isDirty = false,
                lastMessage = "Deleted profile \"$trimmed\"; switched to \"$nextName\"",
            )
        }
        return true
    }

    /** Restores the three built-in profiles and selects "Without Contacts". */
    fun restoreDefaultProfiles() {
        val defaults = OpticalCalibrationProfiles.defaultProfiles()
        val activeName = OpticalCalibrationProfiles.DEFAULT_PROFILE_NAME
        _state.value = OpticalCalibrationState(
            step = CalibrationStep.WELCOME_FIT,
            profile = defaults.getValue(activeName),
            activeProfileName = activeName,
            profiles = defaults,
            completedSteps = emptySet(),
            isDirty = false,
            lastMessage = "Restored default profiles",
        )
    }

    // ── JSON import / export ────────────────────────────────────────────────

    fun exportProfilesJson(): String = OpticalCalibrationCodec.encodeBundle(
        CalibrationProfileBundle(
            schemaVersion = CalibrationProfileBundle.CURRENT_SCHEMA_VERSION,
            activeProfileName = _state.value.activeProfileName,
            profiles = _state.value.profiles,
        ),
    )

    fun exportActiveProfileJson(): String = OpticalCalibrationCodec.encodeProfile(_state.value.profile)

    /**
     * Replaces the profile set from exported JSON. Accepts a bundle, a single
     * profile or a bare name→profile map. Malformed input leaves state intact.
     */
    fun importProfilesJson(payload: String): Boolean {
        val decoded = OpticalCalibrationCodec.decodeAny(payload)
        if (decoded == null) {
            mutate { it.copy(lastMessage = "Invalid optical calibration JSON") }
            return false
        }
        val profiles = OpticalCalibrationProfiles.sanitizeProfiles(decoded.profiles)
        val activeName = if (profiles.containsKey(decoded.activeProfileName)) {
            decoded.activeProfileName
        } else {
            profiles.keys.first()
        }
        val activeProfile = profiles.getValue(activeName)
        val current = _state.value
        _state.value = current.copy(
            step = CalibrationStep.WELCOME_FIT,
            profile = activeProfile,
            activeProfileName = activeName,
            profiles = profiles,
            completedSteps = emptySet(),
            isDirty = false,
            lastMessage = "Imported ${profiles.size} optical profile(s)",
        )
        return true
    }

    /** Convenience snapshot of derived optics for the current draft. */
    fun currentMetrics(): OpticalCalibrationMetrics = OpticalCalibrationMetrics.from(_state.value.profile)
}
