package com.bloodaura.workspace.cinema

import com.bloodaura.core.protocol.SpatialPose
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Canonical right-handed spatial vector (+X right, +Y up, +Z forward, meters). */
@Serializable
data class Vec3(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
) {
    operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)

    operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)

    operator fun times(scale: Float): Vec3 = Vec3(x * scale, y * scale, z * scale)

    fun dot(other: Vec3): Float = x * other.x + y * other.y + z * other.z

    fun magnitude(): Float = sqrt(x * x + y * y + z * z)

    fun normalized(): Vec3 {
        val length = magnitude()
        return if (length <= 1e-6f) Vec3(0f, 0f, -1f) else Vec3(x / length, y / length, z / length)
    }

    fun distanceTo(other: Vec3): Float = (this - other).magnitude()
}

internal fun Float.unitClamped(): Float = if (isNaN()) 0f else coerceIn(0f, 1f)

/**
 * Linear RGB sample (0..1 per channel) used by the reactive ambient rim
 * sampler. XREAL Aura's additive optics add these values onto the real world,
 * so channels are always clamped and chroma-shaped before reaching the prism.
 */
@Serializable
data class RgbColor(
    val red: Float = 0f,
    val green: Float = 0f,
    val blue: Float = 0f,
) {
    fun sanitized(): RgbColor = RgbColor(red.unitClamped(), green.unitClamped(), blue.unitClamped())

    val luminance: Float
        get() = 0.2126f * red.unitClamped() + 0.7152f * green.unitClamped() + 0.0722f * blue.unitClamped()

    val peakChannel: Float
        get() = max(red.unitClamped(), max(green.unitClamped(), blue.unitClamped()))

    val isBlack: Boolean
        get() = peakChannel <= 0.002f

    fun scaled(factor: Float): RgbColor = RgbColor(red * factor, green * factor, blue * factor).sanitized()

    /**
     * Shapes a sampled color into a luminous additive rim glow: black stays
     * transparent, chroma is pushed away from muddy gray, and the peak channel
     * is normalized to `0.96 * gain` so the prism never clips into a white haze.
     */
    fun tunedForAdditiveOptics(gain: Float = 1f): RgbColor {
        val base = sanitized()
        if (base.isBlack) return Black
        val luma = base.luminance
        val chromaBoost = 1.35f
        val r = (luma + (base.red - luma) * chromaBoost).unitClamped()
        val g = (luma + (base.green - luma) * chromaBoost).unitClamped()
        val b = (luma + (base.blue - luma) * chromaBoost).unitClamped()
        val gamma = 1.15f
        val shapedR = r.pow(gamma)
        val shapedG = g.pow(gamma)
        val shapedB = b.pow(gamma)
        val shapedPeak = max(shapedR, max(shapedG, shapedB))
        if (shapedPeak <= 1e-5f) return Black
        val targetPeak = 0.96f * gain.unitClamped()
        val scale = targetPeak / shapedPeak
        return RgbColor(shapedR * scale, shapedG * scale, shapedB * scale).sanitized()
    }

    fun toArgb(): Long {
        val r = (red.unitClamped() * 255f).roundToInt().coerceIn(0, 255).toLong()
        val g = (green.unitClamped() * 255f).roundToInt().coerceIn(0, 255).toLong()
        val b = (blue.unitClamped() * 255f).roundToInt().coerceIn(0, 255).toLong()
        return 0xFF000000L or (r shl 16) or (g shl 8) or b
    }

    companion object {
        val Black: RgbColor = RgbColor(0f, 0f, 0f)
        val White: RgbColor = RgbColor(1f, 1f, 1f)
        val Crimson: RgbColor = RgbColor(1f, 0.231f, 0.361f)
        val Cyan: RgbColor = RgbColor(0.220f, 0.741f, 0.973f)
        val Violet: RgbColor = RgbColor(0.655f, 0.545f, 0.980f)
        val Amber: RgbColor = RgbColor(0.961f, 0.725f, 0.259f)

        fun fromArgb(argb: Long): RgbColor {
            val r = ((argb shr 16) and 0xFFL) / 255f
            val g = ((argb shr 8) and 0xFFL) / 255f
            val b = (argb and 0xFFL) / 255f
            return RgbColor(r, g, b)
        }

        fun fromHex(hex: String): RgbColor {
            val clean = hex.trim().removePrefix("#")
            val value = clean.toLongOrNull(16) ?: 0L
            return fromArgb(0xFF000000L or (value and 0xFFFFFFL))
        }
    }
}

/** Raw luminous samples pulled from the top/bottom/left/right video edges. */
@Serializable
data class AmbientRimSamples(
    val top: RgbColor = RgbColor.Black,
    val bottom: RgbColor = RgbColor.Black,
    val left: RgbColor = RgbColor.Black,
    val right: RgbColor = RgbColor.Black,
) {
    fun sanitized(): AmbientRimSamples = AmbientRimSamples(
        top = top.sanitized(),
        bottom = bottom.sanitized(),
        left = left.sanitized(),
        right = right.sanitized(),
    )

    val peakChannel: Float
        get() = max(
            max(top.peakChannel, bottom.peakChannel),
            max(left.peakChannel, right.peakChannel),
        )

    val isBlack: Boolean
        get() = peakChannel <= 0.002f

    companion object {
        val BLACK: AmbientRimSamples = AmbientRimSamples()

        fun solid(color: RgbColor): AmbientRimSamples = AmbientRimSamples(color, color, color, color)

        fun fromArgb(top: Long, bottom: Long, left: Long, right: Long): AmbientRimSamples = AmbientRimSamples(
            top = RgbColor.fromArgb(top),
            bottom = RgbColor.fromArgb(bottom),
            left = RgbColor.fromArgb(left),
            right = RgbColor.fromArgb(right),
        )
    }
}

/** Additive-optics rim glow frame emitted for the theater bezel. */
@Serializable
data class AmbientBacklightFrame(
    val top: RgbColor = RgbColor.Black,
    val bottom: RgbColor = RgbColor.Black,
    val left: RgbColor = RgbColor.Black,
    val right: RgbColor = RgbColor.Black,
    val intensity: Float = 0f,
    val isActive: Boolean = false,
    val sampledAtMillis: Long = 0L,
) {
    val dominant: RgbColor
        get() = RgbColor(
            red = (top.red + bottom.red + left.red + right.red) / 4f,
            green = (top.green + bottom.green + left.green + right.green) / 4f,
            blue = (top.blue + bottom.blue + left.blue + right.blue) / 4f,
        ).sanitized()

    val hasSignal: Boolean
        get() = isActive && intensity > 0f && !(top.isBlack && bottom.isBlack && left.isBlack && right.isBlack)

    val peakChannel: Float
        get() = max(
            max(top.peakChannel, bottom.peakChannel),
            max(left.peakChannel, right.peakChannel),
        )

    companion object {
        val OFF: AmbientBacklightFrame = AmbientBacklightFrame()

        fun off(sampledAtMillis: Long = 0L): AmbientBacklightFrame =
            AmbientBacklightFrame(sampledAtMillis = sampledAtMillis)

        fun tuned(
            samples: AmbientRimSamples,
            intensity: Float = 0.68f,
            sampledAtMillis: Long = 0L,
        ): AmbientBacklightFrame {
            val safeIntensity = if (intensity.isNaN()) 0f else intensity.coerceIn(0f, 1f)
            val clean = samples.sanitized()
            if (safeIntensity <= 0f || clean.isBlack) return off(sampledAtMillis)
            return AmbientBacklightFrame(
                top = clean.top.tunedForAdditiveOptics(safeIntensity),
                bottom = clean.bottom.tunedForAdditiveOptics(safeIntensity),
                left = clean.left.tunedForAdditiveOptics(safeIntensity),
                right = clean.right.tunedForAdditiveOptics(safeIntensity),
                intensity = safeIntensity,
                isActive = true,
                sampledAtMillis = sampledAtMillis,
            )
        }

        fun tuned(
            top: RgbColor,
            bottom: RgbColor,
            left: RgbColor,
            right: RgbColor,
            intensity: Float = 0.68f,
            sampledAtMillis: Long = 0L,
        ): AmbientBacklightFrame = tuned(
            samples = AmbientRimSamples(top = top, bottom = bottom, left = left, right = right),
            intensity = intensity,
            sampledAtMillis = sampledAtMillis,
        )
    }
}

/** How a stereo 3D frame is packed into the virtual screen texture. */
@Serializable
enum class Stereo3DLayout(
    val wire: String,
    val label: String,
    val horizontalPacking: Int,
    val verticalPacking: Int,
) {
    @SerialName("none")
    NONE("none", "Off", 1, 1),

    @SerialName("side_by_side")
    SIDE_BY_SIDE("side_by_side", "Side-by-Side", 2, 1),

    @SerialName("over_under")
    OVER_UNDER("over_under", "Over-Under", 1, 2),
    ;

    val is3d: Boolean get() = this != NONE

    val aspectRatio: CinemaAspectRatio
        get() = when (this) {
            NONE -> CinemaAspectRatio.STANDARD_16_9
            SIDE_BY_SIDE -> CinemaAspectRatio.STEREO_3D_SBS
            OVER_UNDER -> CinemaAspectRatio.STEREO_3D_OU
        }

    companion object {
        fun fromWire(raw: String?): Stereo3DLayout? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/**
 * Supported cinema aspect ratios. Stereo formats double the physical canvas
 * along the packing axis while keeping a 16:9 per-eye image.
 */
@Serializable
enum class CinemaAspectRatio(
    val wire: String,
    val label: String,
    val shortLabel: String,
    val physicalAspect: Float,
    val perEyeAspect: Float,
    val stereoLayout: Stereo3DLayout,
) {
    @SerialName("standard_16_9")
    STANDARD_16_9(
        wire = "standard_16_9",
        label = "Standard 16:9",
        shortLabel = "16:9",
        physicalAspect = 16f / 9f,
        perEyeAspect = 16f / 9f,
        stereoLayout = Stereo3DLayout.NONE,
    ),

    @SerialName("ultra_wide_21_9")
    ULTRA_WIDE_21_9(
        wire = "ultra_wide_21_9",
        label = "Ultra Wide 21:9",
        shortLabel = "21:9",
        physicalAspect = 21f / 9f,
        perEyeAspect = 21f / 9f,
        stereoLayout = Stereo3DLayout.NONE,
    ),

    @SerialName("anamorphic_2_39")
    ANAMORPHIC_2_39(
        wire = "anamorphic_2_39",
        label = "Anamorphic 2.39:1",
        shortLabel = "2.39",
        physicalAspect = 2.39f,
        perEyeAspect = 2.39f,
        stereoLayout = Stereo3DLayout.NONE,
    ),

    @SerialName("imax_1_43")
    IMAX_1_43(
        wire = "imax_1_43",
        label = "IMAX 1.43:1",
        shortLabel = "1.43",
        physicalAspect = 1.43f,
        perEyeAspect = 1.43f,
        stereoLayout = Stereo3DLayout.NONE,
    ),

    @SerialName("stereo_3d_sbs")
    STEREO_3D_SBS(
        wire = "stereo_3d_sbs",
        label = "Stereo 3D SBS",
        shortLabel = "3D SBS",
        physicalAspect = 32f / 9f,
        perEyeAspect = 16f / 9f,
        stereoLayout = Stereo3DLayout.SIDE_BY_SIDE,
    ),

    @SerialName("stereo_3d_ou")
    STEREO_3D_OU(
        wire = "stereo_3d_ou",
        label = "Stereo 3D OU",
        shortLabel = "3D OU",
        physicalAspect = 8f / 9f,
        perEyeAspect = 16f / 9f,
        stereoLayout = Stereo3DLayout.OVER_UNDER,
    ),
    ;

    val isStereo3d: Boolean get() = stereoLayout != Stereo3DLayout.NONE

    val heightOverWidth: Float get() = 1f / physicalAspect

    companion object {
        val FLAT_ASPECTS: List<CinemaAspectRatio> = entries.filter { !it.isStereo3d }
        val STEREO_ASPECTS: List<CinemaAspectRatio> = entries.filter { it.isStereo3d }

        fun fromWire(raw: String?): CinemaAspectRatio? {
            if (raw == null) return null
            val normalized = normalizeToken(raw)
            return entries.firstOrNull { ratio ->
                ratio.wire == normalized ||
                    ratio.name.lowercase() == normalized ||
                    normalizeToken(ratio.label) == normalized ||
                    normalizeToken(ratio.shortLabel) == normalized
            }
        }

        private fun normalizeToken(raw: String): String = raw.trim().lowercase()
            .replace('-', '_')
            .replace(' ', '_')
            .replace(':', '_')
            .replace('.', '_')
    }
}

/** Immersive backdrop rendered around the curved cinema screen. */
@Serializable
enum class TheaterEnvironment(
    val wire: String,
    val label: String,
    val description: String,
    val ambientLux: Float,
    val backgroundHex: String,
    val horizonHex: String,
    val accentHex: String,
    val ambientRim: AmbientRimSamples,
    val starDensity: Float,
    val recommendedDimming: Int,
) {
    @SerialName("blackout_void")
    BLACKOUT_VOID(
        wire = "blackout_void",
        label = "Blackout Void",
        description = "Pitch-black theater void with crimson rim spill.",
        ambientLux = 0f,
        backgroundHex = "#000000",
        horizonHex = "#05060A",
        accentHex = "#FF3B5C",
        ambientRim = AmbientRimSamples(
            top = RgbColor(0.65f, 0.10f, 0.18f),
            bottom = RgbColor(0.30f, 0.04f, 0.10f),
            left = RgbColor(0.70f, 0.14f, 0.22f),
            right = RgbColor(0.56f, 0.10f, 0.24f),
        ),
        starDensity = 0f,
        recommendedDimming = 5,
    ),

    @SerialName("starfield_dome")
    STARFIELD_DOME(
        wire = "starfield_dome",
        label = "Starfield Dome",
        description = "Deep-space star dome with prism-cyan nebula spill.",
        ambientLux = 8f,
        backgroundHex = "#02030A",
        horizonHex = "#0B1230",
        accentHex = "#38BDF8",
        ambientRim = AmbientRimSamples(
            top = RgbColor(0.12f, 0.28f, 0.62f),
            bottom = RgbColor(0.22f, 0.14f, 0.48f),
            left = RgbColor(0.10f, 0.46f, 0.72f),
            right = RgbColor(0.36f, 0.24f, 0.78f),
        ),
        starDensity = 0.9f,
        recommendedDimming = 5,
    ),

    @SerialName("rooftop_twilight")
    ROOFTOP_TWILIGHT(
        wire = "rooftop_twilight",
        label = "Rooftop Twilight",
        description = "Open-air rooftop at dusk with warm amber horizon.",
        ambientLux = 650f,
        backgroundHex = "#0D0714",
        horizonHex = "#3B1D3B",
        accentHex = "#F5B942",
        ambientRim = AmbientRimSamples(
            top = RgbColor(0.42f, 0.22f, 0.54f),
            bottom = RgbColor(0.78f, 0.36f, 0.18f),
            left = RgbColor(0.86f, 0.46f, 0.22f),
            right = RgbColor(0.34f, 0.26f, 0.68f),
        ),
        starDensity = 0.45f,
        recommendedDimming = 4,
    ),

    @SerialName("drive_in_neon")
    DRIVE_IN_NEON(
        wire = "drive_in_neon",
        label = "Drive-In Neon",
        description = "Synthwave drive-in with magenta and cyan neon rain.",
        ambientLux = 1200f,
        backgroundHex = "#06010E",
        horizonHex = "#22083A",
        accentHex = "#FF2DAA",
        ambientRim = AmbientRimSamples(
            top = RgbColor(0.92f, 0.16f, 0.64f),
            bottom = RgbColor(0.10f, 0.62f, 0.82f),
            left = RgbColor(0.88f, 0.22f, 0.72f),
            right = RgbColor(0.18f, 0.74f, 0.94f),
        ),
        starDensity = 0.25f,
        recommendedDimming = 4,
    ),
    ;

    companion object {
        fun fromWire(raw: String?): TheaterEnvironment? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/** One navigable chapter marker in the cinema timeline. */
@Serializable
data class MediaChapter(
    val index: Int = 0,
    val title: String,
    val startSeconds: Double,
    val endSeconds: Double,
    val isIntro: Boolean = false,
    val accentHex: String = "#FF3B5C",
) {
    val durationSeconds: Double get() = (endSeconds - startSeconds).coerceAtLeast(0.0)

    val isPlayable: Boolean get() = endSeconds > startSeconds

    fun contains(seconds: Double): Boolean = seconds >= startSeconds && seconds < endSeconds

    fun progressAt(seconds: Double): Float {
        val span = durationSeconds
        if (span <= 0.0) return 0f
        return ((seconds - startSeconds) / span).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val DEFAULT_DURATION_SEC: Double = 6480.0

        val DEFAULT_CHAPTERS: List<MediaChapter> = listOf(
            MediaChapter(index = 0, title = "Opening Titles", startSeconds = 0.0, endSeconds = 120.0, isIntro = true),
            MediaChapter(index = 1, title = "Act I — The Signal", startSeconds = 120.0, endSeconds = 1620.0),
            MediaChapter(index = 2, title = "Act II — Descent", startSeconds = 1620.0, endSeconds = 3240.0),
            MediaChapter(index = 3, title = "Act III — Reckoning", startSeconds = 3240.0, endSeconds = 4860.0),
            MediaChapter(index = 4, title = "Finale — Blood Aura", startSeconds = 4860.0, endSeconds = 6180.0),
            MediaChapter(index = 5, title = "End Credits", startSeconds = 6180.0, endSeconds = 6480.0),
        )

        fun chaptersFor(preset: CinemaSourcePreset): List<MediaChapter> = when (preset) {
            CinemaSourcePreset.PLEX -> listOf(
                MediaChapter(index = 0, title = "Plex Pre-Roll", startSeconds = 0.0, endSeconds = 60.0, isIntro = true),
                MediaChapter(index = 1, title = "Act I — Setup", startSeconds = 60.0, endSeconds = 1500.0),
                MediaChapter(index = 2, title = "Act II — Rising Tide", startSeconds = 1500.0, endSeconds = 3300.0),
                MediaChapter(index = 3, title = "Act III — Reckoning", startSeconds = 3300.0, endSeconds = 5100.0),
                MediaChapter(index = 4, title = "Finale — Blood Aura", startSeconds = 5100.0, endSeconds = 6480.0),
                MediaChapter(index = 5, title = "End Credits", startSeconds = 6480.0, endSeconds = 6900.0),
            )

            CinemaSourcePreset.JELLYFIN -> listOf(
                MediaChapter(index = 0, title = "Jellyfin Intro", startSeconds = 0.0, endSeconds = 45.0, isIntro = true),
                MediaChapter(index = 1, title = "Act I — Discovery", startSeconds = 45.0, endSeconds = 1500.0),
                MediaChapter(index = 2, title = "Act II — Escalation", startSeconds = 1500.0, endSeconds = 3200.0),
                MediaChapter(index = 3, title = "Act III — Blackout", startSeconds = 3200.0, endSeconds = 5100.0),
                MediaChapter(index = 4, title = "Finale & Credits", startSeconds = 5100.0, endSeconds = 6120.0),
            )

            CinemaSourcePreset.YOUTUBE -> listOf(
                MediaChapter(index = 0, title = "Cold Open", startSeconds = 0.0, endSeconds = 30.0, isIntro = true),
                MediaChapter(index = 1, title = "Main Feature", startSeconds = 30.0, endSeconds = 720.0),
                MediaChapter(index = 2, title = "Deep Dive", startSeconds = 720.0, endSeconds = 870.0),
                MediaChapter(index = 3, title = "Outro", startSeconds = 870.0, endSeconds = 900.0),
            )

            CinemaSourcePreset.NETFLIX,
            CinemaSourcePreset.LOCAL_MEDIA,
            -> DEFAULT_CHAPTERS
        }

        fun durationFor(preset: CinemaSourcePreset): Double =
            chaptersFor(preset).lastOrNull()?.endSeconds ?: DEFAULT_DURATION_SEC

        fun indexFor(chapters: List<MediaChapter>, positionSec: Double): Int {
            if (chapters.isEmpty()) return 0
            val position = if (positionSec.isNaN()) 0.0 else positionSec
            var result = 0
            for (i in chapters.indices) {
                if (position >= chapters[i].startSeconds) result = i else break
            }
            return result
        }

        fun validateContiguous(chapters: List<MediaChapter>): Boolean {
            if (chapters.isEmpty()) return false
            if (abs(chapters.first().startSeconds) > 1e-6) return false
            for (i in chapters.indices) {
                if (chapters[i].endSeconds <= chapters[i].startSeconds + 1e-6) return false
                if (i > 0) {
                    if (abs(chapters[i].startSeconds - chapters[i - 1].endSeconds) > 1e-3) return false
                    if (chapters[i].index <= chapters[i - 1].index) return false
                }
            }
            return true
        }
    }
}

/** Streaming / local source presets with tuned cinema geometry defaults. */
@Serializable
enum class CinemaSourcePreset(
    val wire: String,
    val label: String,
    val defaultTitle: String,
    val tagline: String,
    val accentHex: String,
    val defaultAspectRatio: CinemaAspectRatio,
    val defaultEnvironment: TheaterEnvironment,
    val defaultCurvatureDeg: Float,
    val defaultSeatDistanceMeters: Float,
    val defaultVirtualDiagonalInches: Float,
    val supportsStereo3d: Boolean,
) {
    @SerialName("plex")
    PLEX(
        wire = "plex",
        label = "Plex",
        defaultTitle = "Plex — Feature Presentation",
        tagline = "Personal media server · direct play",
        accentHex = "#E5A00D",
        defaultAspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
        defaultEnvironment = TheaterEnvironment.BLACKOUT_VOID,
        defaultCurvatureDeg = 42f,
        defaultSeatDistanceMeters = 3.4f,
        defaultVirtualDiagonalInches = 150f,
        supportsStereo3d = true,
    ),

    @SerialName("jellyfin")
    JELLYFIN(
        wire = "jellyfin",
        label = "Jellyfin",
        defaultTitle = "Jellyfin — Cinema Library",
        tagline = "Self-hosted open cinema library",
        accentHex = "#00A4DC",
        defaultAspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
        defaultEnvironment = TheaterEnvironment.BLACKOUT_VOID,
        defaultCurvatureDeg = 40f,
        defaultSeatDistanceMeters = 3.3f,
        defaultVirtualDiagonalInches = 145f,
        supportsStereo3d = true,
    ),

    @SerialName("youtube")
    YOUTUBE(
        wire = "youtube",
        label = "YouTube",
        defaultTitle = "YouTube — Spatial Screening",
        tagline = "Creator cinema & 4K shorts",
        accentHex = "#FF0033",
        defaultAspectRatio = CinemaAspectRatio.STANDARD_16_9,
        defaultEnvironment = TheaterEnvironment.ROOFTOP_TWILIGHT,
        defaultCurvatureDeg = 24f,
        defaultSeatDistanceMeters = 2.8f,
        defaultVirtualDiagonalInches = 130f,
        supportsStereo3d = true,
    ),

    @SerialName("netflix")
    NETFLIX(
        wire = "netflix",
        label = "Netflix",
        defaultTitle = "Netflix — Anamorphic Feature",
        tagline = "Anamorphic 2.39:1 original films",
        accentHex = "#E50914",
        defaultAspectRatio = CinemaAspectRatio.ANAMORPHIC_2_39,
        defaultEnvironment = TheaterEnvironment.BLACKOUT_VOID,
        defaultCurvatureDeg = 46f,
        defaultSeatDistanceMeters = 3.5f,
        defaultVirtualDiagonalInches = 155f,
        supportsStereo3d = true,
    ),

    @SerialName("local_media")
    LOCAL_MEDIA(
        wire = "local_media",
        label = "Local Media",
        defaultTitle = "Local Media — Feature Presentation",
        tagline = "On-device MKV / MP4 / HDR library",
        accentHex = "#38BDF8",
        defaultAspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
        defaultEnvironment = TheaterEnvironment.BLACKOUT_VOID,
        defaultCurvatureDeg = 42f,
        defaultSeatDistanceMeters = 3.2f,
        defaultVirtualDiagonalInches = 140f,
        supportsStereo3d = true,
    ),
    ;

    companion object {
        fun fromWire(raw: String?): CinemaSourcePreset? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/** Position of a virtual speaker in the Bose 7.1.4 bed. */
@Serializable
enum class SpeakerBed(val wire: String, val label: String) {
    @SerialName("front_left")
    FRONT_LEFT("front_left", "Front L"),

    @SerialName("front_right")
    FRONT_RIGHT("front_right", "Front R"),

    @SerialName("center")
    CENTER("center", "Center"),

    @SerialName("lfe")
    LFE("lfe", "LFE"),

    @SerialName("side_left")
    SIDE_LEFT("side_left", "Side L"),

    @SerialName("side_right")
    SIDE_RIGHT("side_right", "Side R"),

    @SerialName("rear_left")
    REAR_LEFT("rear_left", "Rear L"),

    @SerialName("rear_right")
    REAR_RIGHT("rear_right", "Rear R"),

    @SerialName("top_front_left")
    TOP_FRONT_LEFT("top_front_left", "Top Front L"),

    @SerialName("top_front_right")
    TOP_FRONT_RIGHT("top_front_right", "Top Front R"),

    @SerialName("top_rear_left")
    TOP_REAR_LEFT("top_rear_left", "Top Rear L"),

    @SerialName("top_rear_right")
    TOP_REAR_RIGHT("top_rear_right", "Top Rear R"),
}

/** One virtual speaker channel in the 7.1.4 Bose spatial matrix. */
@Serializable
data class SpatialSpeakerChannel(
    val id: String,
    val label: String,
    val bed: SpeakerBed,
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val distanceMeters: Float,
    val gainDb: Float = 0f,
    val isLfe: Boolean = false,
) {
    val isHeightChannel: Boolean get() = elevationDeg > 20f

    val isSurround: Boolean get() = abs(azimuthDeg) >= 90f

    val linearGain: Float get() = 10.0.pow((gainDb / 20f).toDouble()).toFloat()

    val position: Vec3
        get() {
            val azimuth = Math.toRadians(azimuthDeg.toDouble())
            val elevation = Math.toRadians(elevationDeg.toDouble())
            val cosElevation = cos(elevation)
            return Vec3(
                x = (distanceMeters * cosElevation * sin(azimuth)).toFloat(),
                y = (distanceMeters * sin(elevation)).toFloat(),
                z = (distanceMeters * cosElevation * cos(azimuth)).toFloat(),
            )
        }

    fun toPose(): SpatialPose = SpatialPose.fromSpherical(
        yawDeg = azimuthDeg,
        elevationDeg = elevationDeg,
        radiusMeters = distanceMeters.coerceAtLeast(0.2f),
        widthMeters = 0.12f,
        aspectRatio = 1f,
        curveDeg = 0f,
    )
}

/** Bose 7.1.4 virtual speaker matrix derived from screen width and seat distance. */
object BoseSpeakerMatrix {
    const val CHANNEL_COUNT: Int = 12
    const val HEIGHT_ELEVATION_DEG: Float = 45f

    fun layout(
        seatDistanceMeters: Float = 3.2f,
        screenWidthMeters: Float = 3.27f,
    ): List<SpatialSpeakerChannel> {
        val seat = if (seatDistanceMeters.isNaN()) 3.2f else seatDistanceMeters.coerceIn(1.5f, 4.5f)
        val width = if (screenWidthMeters.isNaN()) 3.27f else screenWidthMeters.coerceAtLeast(1f)
        val screenHalfAngle = Math.toDegrees(
            kotlin.math.atan((width / 2f / seat).toDouble()),
        ).toFloat()
        val frontAzimuth = (screenHalfAngle * 0.9f).coerceIn(22f, 36f)
        val frontDistance = (seat * 0.85f).coerceIn(1.2f, 4.2f)
        val surroundDistance = (seat * 0.80f).coerceAtLeast(1.0f)
        val rearDistance = (seat * 0.76f).coerceAtLeast(0.95f)
        val heightDistance = (seat * 0.95f).coerceAtLeast(1.2f)
        val lfeDistance = (seat * 0.72f).coerceIn(0.9f, 3.5f)

        return listOf(
            SpatialSpeakerChannel(
                id = "fl",
                label = "Front Left",
                bed = SpeakerBed.FRONT_LEFT,
                azimuthDeg = -frontAzimuth,
                elevationDeg = 0f,
                distanceMeters = frontDistance,
                gainDb = 0f,
            ),
            SpatialSpeakerChannel(
                id = "fr",
                label = "Front Right",
                bed = SpeakerBed.FRONT_RIGHT,
                azimuthDeg = frontAzimuth,
                elevationDeg = 0f,
                distanceMeters = frontDistance,
                gainDb = 0f,
            ),
            SpatialSpeakerChannel(
                id = "c",
                label = "Center",
                bed = SpeakerBed.CENTER,
                azimuthDeg = 0f,
                elevationDeg = 0f,
                distanceMeters = frontDistance,
                gainDb = 3f,
            ),
            SpatialSpeakerChannel(
                id = "lfe",
                label = "LFE Sub",
                bed = SpeakerBed.LFE,
                azimuthDeg = 0f,
                elevationDeg = -12f,
                distanceMeters = lfeDistance,
                gainDb = 4f,
                isLfe = true,
            ),
            SpatialSpeakerChannel(
                id = "sl",
                label = "Side Left",
                bed = SpeakerBed.SIDE_LEFT,
                azimuthDeg = -90f,
                elevationDeg = 0f,
                distanceMeters = surroundDistance,
                gainDb = 1.5f,
            ),
            SpatialSpeakerChannel(
                id = "sr",
                label = "Side Right",
                bed = SpeakerBed.SIDE_RIGHT,
                azimuthDeg = 90f,
                elevationDeg = 0f,
                distanceMeters = surroundDistance,
                gainDb = 1.5f,
            ),
            SpatialSpeakerChannel(
                id = "rl",
                label = "Rear Left",
                bed = SpeakerBed.REAR_LEFT,
                azimuthDeg = -140f,
                elevationDeg = 0f,
                distanceMeters = rearDistance,
                gainDb = 2f,
            ),
            SpatialSpeakerChannel(
                id = "rr",
                label = "Rear Right",
                bed = SpeakerBed.REAR_RIGHT,
                azimuthDeg = 140f,
                elevationDeg = 0f,
                distanceMeters = rearDistance,
                gainDb = 2f,
            ),
            SpatialSpeakerChannel(
                id = "tfl",
                label = "Top Front Left",
                bed = SpeakerBed.TOP_FRONT_LEFT,
                azimuthDeg = -45f,
                elevationDeg = HEIGHT_ELEVATION_DEG,
                distanceMeters = heightDistance,
                gainDb = -1f,
            ),
            SpatialSpeakerChannel(
                id = "tfr",
                label = "Top Front Right",
                bed = SpeakerBed.TOP_FRONT_RIGHT,
                azimuthDeg = 45f,
                elevationDeg = HEIGHT_ELEVATION_DEG,
                distanceMeters = heightDistance,
                gainDb = -1f,
            ),
            SpatialSpeakerChannel(
                id = "trl",
                label = "Top Rear Left",
                bed = SpeakerBed.TOP_REAR_LEFT,
                azimuthDeg = -135f,
                elevationDeg = HEIGHT_ELEVATION_DEG,
                distanceMeters = heightDistance,
                gainDb = -1.5f,
            ),
            SpatialSpeakerChannel(
                id = "trr",
                label = "Top Rear Right",
                bed = SpeakerBed.TOP_REAR_RIGHT,
                azimuthDeg = 135f,
                elevationDeg = HEIGHT_ELEVATION_DEG,
                distanceMeters = heightDistance,
                gainDb = -1.5f,
            ),
        )
    }

    val DEFAULT: List<SpatialSpeakerChannel> = layout()

    fun channel(id: String, layout: List<SpatialSpeakerChannel> = DEFAULT): SpatialSpeakerChannel? =
        layout.firstOrNull { it.id == id }

    fun withStrength(
        layout: List<SpatialSpeakerChannel>,
        strength: Float,
    ): List<SpatialSpeakerChannel> {
        val safe = if (strength.isNaN()) 1f else strength.coerceIn(0.5f, 1.5f)
        if (abs(safe - 1f) < 1e-4f) return layout
        val delta = safe - 1f
        return layout.map { channel ->
            when {
                channel.isLfe -> channel.copy(gainDb = channel.gainDb * safe)
                channel.bed == SpeakerBed.CENTER -> channel
                channel.isHeightChannel -> channel.copy(
                    elevationDeg = (channel.elevationDeg * safe).coerceIn(30f, 65f),
                    gainDb = channel.gainDb + delta * 4f,
                )
                channel.isSurround -> channel.copy(
                    azimuthDeg = (channel.azimuthDeg * safe).coerceIn(-160f, 160f),
                    gainDb = channel.gainDb + delta * 3f,
                )
                else -> channel.copy(gainDb = channel.gainDb + delta * 2f)
            }
        }
    }
}

/** Comfort-cone depth placement for floating cinema subtitles. */
@Serializable
data class SubtitlePlacement(
    val enabled: Boolean = true,
    val distanceMeters: Float = 2.9f,
    val depthPopMeters: Float = 0.3f,
    val elevationDeg: Float = -7.6f,
    val azimuthDeg: Float = 0f,
    val angularHeightDeg: Float = 1.6f,
    val inComfortCone: Boolean = true,
    val isFloating: Boolean = true,
) {
    fun toPose(): SpatialPose = SpatialPose.fromSpherical(
        yawDeg = azimuthDeg,
        elevationDeg = elevationDeg,
        radiusMeters = distanceMeters.coerceAtLeast(0.3f),
        widthMeters = 0.9f,
        aspectRatio = 12f,
        curveDeg = 0f,
    )
}

/** Solved curved-cylinder theater screen geometry and FOV diagnostics. */
@Serializable
data class CinemaScreenGeometry(
    val aspectRatio: CinemaAspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
    val stereoLayout: Stereo3DLayout = Stereo3DLayout.NONE,
    val segments: Int = 32,
    val curvatureDeg: Float = 42f,
    val seatDistanceMeters: Float = 3.2f,
    val virtualDiagonalInches: Float = 140f,
    val widthMeters: Float = 3.27f,
    val heightMeters: Float = 1.4f,
    val arcRadiusMeters: Float = 4.46f,
    val arcLengthMeters: Float = 3.27f,
    val arcSpanDeg: Float = 42f,
    val angularSpanDeg: Float = 57.6f,
    val verticalSpanDeg: Float = 24.7f,
    val angularDiagonalDeg: Float = 62f,
    val screenCenter: Vec3 = Vec3(0f, 0f, 3.2f),
    val screenCenterDistanceMeters: Float = 3.2f,
    val leftEdge: Vec3 = Vec3(-1.6f, 0f, 2.9f),
    val rightEdge: Vec3 = Vec3(1.6f, 0f, 2.9f),
    val vertices: List<Vec3> = emptyList(),
    val topVertices: List<Vec3> = emptyList(),
    val bottomVertices: List<Vec3> = emptyList(),
    val normals: List<Vec3> = emptyList(),
    val stereoConvergenceOffsetMeters: Float = 0f,
    val convergenceDistanceMeters: Float = 2.92f,
    val eyeSeparationMeters: Float = 0.064f,
    val fitsFov: Boolean = true,
    val fitsComfortCone: Boolean = false,
    val fitsSeventyDegreeFov: Boolean = true,
    val horizontalFovFill: Float = 0.938f,
    val verticalFovFill: Float = 0.605f,
    val diagonalFovFill: Float = 0.886f,
    val recommendedSeatDistanceMeters: Float = 3.27f,
    val edgeWrapDepthMeters: Float = 0.296f,
) {
    val vertexSegments: Int get() = (vertices.size - 1).coerceAtLeast(0)

    val physicalAspectRatio: Float get() = if (heightMeters > 0f) widthMeters / heightMeters else 0f

    val perEyeAspectRatio: Float get() = aspectRatio.perEyeAspect

    val screenAreaSqMeters: Float get() = widthMeters * heightMeters

    val isCurved: Boolean get() = curvatureDeg > 0.5f

    val positionInches: Int get() = virtualDiagonalInches.roundToInt()
}

/**
 * Full observable state of the Spatial IMAX Cinema Engine. Playback state,
 * tuning sliders, electrochromic dimming, ambient rim glow, subtitle placement
 * and the 7.1.4 Bose speaker matrix all flow through this single snapshot.
 */
@Serializable
data class CinemaSessionState(
    val title: String = "Feature Presentation",
    val sourcePreset: CinemaSourcePreset = CinemaSourcePreset.LOCAL_MEDIA,
    val isPlaying: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = MediaChapter.DEFAULT_DURATION_SEC,
    val aspectRatio: CinemaAspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
    val last2dAspectRatio: CinemaAspectRatio = CinemaAspectRatio.ULTRA_WIDE_21_9,
    val curvatureDeg: Float = 42f,
    val seatDistanceMeters: Float = 3.2f,
    val screenSizeInches: Float = 140f,
    val environment: TheaterEnvironment = TheaterEnvironment.BLACKOUT_VOID,
    val stereo3dEnabled: Boolean = false,
    val autoDimming: Boolean = true,
    val dimmingLevel: Int = 5,
    val ambientLux: Float = 0f,
    val ambientGlowEnabled: Boolean = true,
    val backlight: AmbientBacklightFrame = AmbientBacklightFrame.OFF,
    val subtitlesEnabled: Boolean = true,
    val subtitlePlacement: SubtitlePlacement = SubtitlePlacement(),
    val speakers: List<SpatialSpeakerChannel> = BoseSpeakerMatrix.DEFAULT,
    val spatialAudioStrength: Float = 1f,
    val chapters: List<MediaChapter> = MediaChapter.DEFAULT_CHAPTERS,
    val currentChapterIndex: Int = 0,
    val screenGeometry: CinemaScreenGeometry = CinemaScreenGeometry(),
    val revision: Long = 0L,
    val updatedAtMillis: Long = 0L,
) {
    val currentChapter: MediaChapter?
        get() = chapters.getOrNull(currentChapterIndex) ?: chapters.firstOrNull()

    val progressFraction: Double
        get() = if (durationSec <= 0.0) 0.0 else (positionSec / durationSec).coerceIn(0.0, 1.0)

    val remainingSeconds: Double
        get() = (durationSec - positionSec).coerceAtLeast(0.0)

    val stereoLayout: Stereo3DLayout
        get() = if (stereo3dEnabled) aspectRatio.stereoLayout else Stereo3DLayout.NONE

    val isStereo3dActive: Boolean get() = stereoLayout.is3d

    val fitsFov: Boolean get() = screenGeometry.fitsFov

    val dimmingLabel: String
        get() = DIMMING_LABELS.getOrElse(dimmingLevel.coerceIn(0, 5)) { "Cinema Blackout" }

    val currentChapterProgress: Float
        get() {
            val chapter = currentChapter ?: return 0f
            val span = chapter.durationSeconds
            if (span <= 0.0) return 0f
            return ((positionSec - chapter.startSeconds) / span).toFloat().coerceIn(0f, 1f)
        }

    fun speakerById(id: String): SpatialSpeakerChannel? = speakers.firstOrNull { it.id == id }

    companion object {
        val DIMMING_LABELS: List<String> = listOf(
            "Clear Passthrough",
            "Light Tint",
            "Command Center",
            "Focus",
            "Gaming",
            "Cinema Blackout",
        )

        /** Builds a fully solved idle session for [preset] without an engine. */
        fun idle(
            preset: CinemaSourcePreset = CinemaSourcePreset.LOCAL_MEDIA,
            nowMillis: Long = 0L,
        ): CinemaSessionState {
            val chapters = MediaChapter.chaptersFor(preset)
            val aspect = preset.defaultAspectRatio
            val curvature = CurvedScreenCalculator.clampCurvatureDeg(preset.defaultCurvatureDeg)
            val seat = CurvedScreenCalculator.clampSeatDistanceMeters(preset.defaultSeatDistanceMeters)
            val inches = CurvedScreenCalculator.clampVirtualDiagonalInches(preset.defaultVirtualDiagonalInches)
            val environment = preset.defaultEnvironment
            val geometry = CurvedScreenCalculator.computeGeometry(
                aspectRatio = aspect,
                virtualDiagonalInches = inches,
                curvatureDeg = curvature,
                seatDistanceMeters = seat,
            )
            return CinemaSessionState(
                title = preset.defaultTitle,
                sourcePreset = preset,
                durationSec = chapters.lastOrNull()?.endSeconds ?: MediaChapter.DEFAULT_DURATION_SEC,
                aspectRatio = aspect,
                last2dAspectRatio = if (aspect.isStereo3d) CinemaAspectRatio.ULTRA_WIDE_21_9 else aspect,
                curvatureDeg = curvature,
                seatDistanceMeters = seat,
                screenSizeInches = inches,
                environment = environment,
                stereo3dEnabled = aspect.isStereo3d,
                autoDimming = true,
                dimmingLevel = SpatialCinemaEngine.CINEMA_AUTO_DIMMING_LEVEL,
                ambientLux = environment.ambientLux,
                ambientGlowEnabled = true,
                backlight = AmbientBacklightFrame.tuned(
                    samples = environment.ambientRim,
                    intensity = SpatialCinemaEngine.DEFAULT_AMBIENT_INTENSITY,
                    sampledAtMillis = nowMillis,
                ),
                subtitlesEnabled = true,
                subtitlePlacement = CurvedScreenCalculator.subtitlePlacement(geometry, enabled = true),
                speakers = BoseSpeakerMatrix.layout(seat, geometry.widthMeters),
                chapters = chapters,
                currentChapterIndex = 0,
                screenGeometry = geometry,
                updatedAtMillis = nowMillis,
            )
        }
    }
}
