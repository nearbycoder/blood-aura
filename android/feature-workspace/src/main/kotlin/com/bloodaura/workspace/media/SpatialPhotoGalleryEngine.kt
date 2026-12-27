package com.bloodaura.workspace.media

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

// ── Photo kinds ─────────────────────────────────────────────────────────────

/**
 * Supported gallery media formats.
 *
 * Each kind carries the viewing envelope the engine uses to lay out the curved
 * gallery wall, pick a default panel aspect ratio and seed the ambient
 * backlight colour.
 */
enum class PhotoKind(
    val label: String,
    val horizontalFovDeg: Float,
    val defaultWallSpanDeg: Float,
    val defaultPanelAspectRatio: Float,
    val isSpatial: Boolean,
    val isPanoramic: Boolean,
    val ambientColorArgb: Int,
) {
    STANDARD_2D(
        label = "Standard 2D",
        horizontalFovDeg = 60f,
        defaultWallSpanDeg = 110f,
        defaultPanelAspectRatio = 4f / 3f,
        isSpatial = false,
        isPanoramic = false,
        ambientColorArgb = 0xFF3A6EA5.toInt(),
    ),
    PANORAMA_180(
        label = "180° Panorama",
        horizontalFovDeg = 180f,
        defaultWallSpanDeg = 180f,
        defaultPanelAspectRatio = 2f,
        isSpatial = false,
        isPanoramic = true,
        ambientColorArgb = 0xFFB9782E.toInt(),
    ),
    PANORAMA_360(
        label = "360° Panorama",
        horizontalFovDeg = 360f,
        defaultWallSpanDeg = 360f,
        defaultPanelAspectRatio = 3f,
        isSpatial = false,
        isPanoramic = true,
        ambientColorArgb = 0xFF1E8C8C.toInt(),
    ),
    SPATIAL_STEREO_SBS(
        label = "Spatial Stereo SBS",
        horizontalFovDeg = 70f,
        defaultWallSpanDeg = 100f,
        defaultPanelAspectRatio = 4f / 3f,
        isSpatial = true,
        isPanoramic = false,
        ambientColorArgb = 0xFF8E44AD.toInt(),
    ),
    SPATIAL_MV_HEVC(
        label = "Spatial MV-HEVC",
        horizontalFovDeg = 70f,
        defaultWallSpanDeg = 96f,
        defaultPanelAspectRatio = 4f / 3f,
        isSpatial = true,
        isPanoramic = false,
        ambientColorArgb = 0xFFC2185B.toInt(),
    );

    /** True when the format needs a left/right eye pair (SBS or MV-HEVC). */
    val requiresStereoPair: Boolean get() = isSpatial
}

// ── Geometry primitives & curved gallery wall ───────────────────────────────

/** Immutable 3D vector in metres, right-handed with +Y up and the viewer at the origin. */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)
    operator fun times(factor: Float): Vec3 = Vec3(x * factor, y * factor, z * factor)
    operator fun unaryMinus(): Vec3 = Vec3(0f - x, 0f - y, 0f - z)

    fun dot(other: Vec3): Float = x * other.x + y * other.y + z * other.z

    fun length(): Float = sqrt(x * x + y * y + z * z)

    fun normalized(): Vec3 {
        val len = length()
        return if (len > 1e-6f) Vec3(x / len, y / len, z / len) else ZERO
    }

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
    }
}

/**
 * Configuration for [CurvedGalleryWallPoseGenerator].
 *
 * Nullable fields fall back to the selected [PhotoKind] defaults so a caller
 * can either accept the format-specific envelope or override it explicitly.
 */
data class GalleryWallConfig(
    val radiusMeters: Float = 3.2f,
    val wallSpanDeg: Float? = null,
    val panelCount: Int? = null,
    val panelAspectRatio: Float? = null,
    val panelGapDeg: Float = 2.5f,
    val centerElevationMeters: Float = 0.15f,
    val verticalTiltDeg: Float = 0f,
    val stereoBaselineMeters: Float = 0.064f,
)

/**
 * Pose of one photo panel on the curved wall.
 *
 * The panel centre sits at `(radius * sin(yaw), elevation, radius * cos(yaw))`
 * and the unpitched panel faces `-Z` at `yaw = 0`; positive yaw rotates around
 * +Y so the panel always faces the viewer at the origin. [widthMeters] is the
 * arc length of the panel along the wall, so panels plus gaps tile the span
 * exactly. [leftEyeCamera]/[rightEyeCamera] are viewer-space eye positions for
 * spatial formats and are `null` for planar families.
 */
data class GalleryPanelPose(
    val index: Int,
    val photoId: String?,
    val kind: PhotoKind,
    val center: Vec3,
    val yawDeg: Float,
    val pitchDeg: Float,
    val rollDeg: Float,
    val widthMeters: Float,
    val heightMeters: Float,
    val curvatureDeg: Float,
    val leftEyeCamera: Vec3?,
    val rightEyeCamera: Vec3?,
    val convergenceDistanceMeters: Float,
    val convergenceAngleDeg: Float,
) {
    /** Unit inward-facing normal after yaw and pitch are applied. */
    val facingNormal: Vec3
        get() {
            val yaw = Math.toRadians(yawDeg.toDouble())
            val pitch = Math.toRadians(pitchDeg.toDouble())
            val cp = cos(pitch).toFloat()
            return Vec3(
                (-sin(yaw).toFloat()) * cp,
                sin(pitch).toFloat(),
                (-cos(yaw).toFloat()) * cp,
            )
        }

    /** Unit tangent pointing to the panel's right (viewer's right when facing it). */
    val rightAxis: Vec3
        get() {
            val yaw = Math.toRadians(yawDeg.toDouble())
            return Vec3(cos(yaw).toFloat(), 0f, -sin(yaw).toFloat())
        }
}

/** Generated curved gallery wall ray for the current photo set. */
data class GalleryWallPose(
    val kind: PhotoKind,
    val panels: List<GalleryPanelPose>,
    val radiusMeters: Float,
    val spanDeg: Float,
    val arcLengthMeters: Float,
    val totalPanelWidthMeters: Float,
) {
    val panelCount: Int get() = panels.size
    val isFullCircle: Boolean get() = spanDeg >= 359.5f

    fun panelForPhoto(photoId: String): GalleryPanelPose? =
        panels.firstOrNull { it.photoId == photoId }
}

/**
 * Deterministic curved gallery wall pose generator.
 *
 * Panels are evenly distributed across [GalleryWallConfig.wallSpanDeg] on a
 * cylinder of [GalleryWallConfig.radiusMeters] around the viewer. Panoramic
 * kinds bend each panel on the arc, while planar and spatial formats stay flat
 * tangent frames. Spatial formats additionally receive a stereoscopic camera
 * pair offset by the IPD baseline and aimed at the panel for convergence.
 */
object CurvedGalleryWallPoseGenerator {
    const val DEFAULT_RADIUS_METERS = 3.2f
    const val MIN_RADIUS_METERS = 0.75f
    const val MAX_RADIUS_METERS = 20f
    const val MIN_SPAN_DEG = 10f
    const val MAX_SPAN_DEG = 360f
    const val MIN_PANELS = 1
    const val MAX_PANELS = 64
    const val MIN_PANEL_ASPECT = 0.25f
    const val MAX_PANEL_ASPECT = 6f
    const val MAX_PANEL_GAP_DEG = 20f
    const val MAX_STEREO_BASELINE_METERS = 1f

    fun generate(
        config: GalleryWallConfig,
        kind: PhotoKind,
        photoIds: List<String> = emptyList(),
    ): GalleryWallPose {
        val radius = sanitize(
            value = config.radiusMeters,
            fallback = DEFAULT_RADIUS_METERS,
            minimum = MIN_RADIUS_METERS,
            maximum = MAX_RADIUS_METERS,
        )
        val spanDeg = sanitize(
            value = config.wallSpanDeg ?: kind.defaultWallSpanDeg,
            fallback = kind.defaultWallSpanDeg,
            minimum = MIN_SPAN_DEG,
            maximum = MAX_SPAN_DEG,
        )
        val rawCount = config.panelCount ?: photoIds.size.coerceAtLeast(MIN_PANELS)
        val count = rawCount.coerceIn(MIN_PANELS, MAX_PANELS)
        val requestedAspect = config.panelAspectRatio
        val aspect = if (requestedAspect != null && requestedAspect.isFinite() && requestedAspect > 0f) {
            requestedAspect.coerceIn(MIN_PANEL_ASPECT, MAX_PANEL_ASPECT)
        } else {
            kind.defaultPanelAspectRatio.coerceIn(MIN_PANEL_ASPECT, MAX_PANEL_ASPECT)
        }
        val requestedGap = sanitize(
            value = config.panelGapDeg,
            fallback = 2.5f,
            minimum = 0f,
            maximum = MAX_PANEL_GAP_DEG,
        )
        val elevation = sanitize(
            value = config.centerElevationMeters,
            fallback = 0.15f,
            minimum = -5f,
            maximum = 5f,
        )
        val tiltDeg = sanitize(
            value = config.verticalTiltDeg,
            fallback = 0f,
            minimum = -85f,
            maximum = 85f,
        )
        val baseline = sanitize(
            value = config.stereoBaselineMeters,
            fallback = 0.064f,
            minimum = 0f,
            maximum = MAX_STEREO_BASELINE_METERS,
        )

        val slotDeg = spanDeg / count
        val effectiveGapDeg = min(requestedGap, slotDeg * 0.6f)
        val panelArcDeg = (slotDeg - effectiveGapDeg).coerceAtLeast(0f)
        val panelWidthMeters = radius * Math.toRadians(panelArcDeg.toDouble()).toFloat()
        val panelHeightMeters = panelWidthMeters / aspect
        val firstYawDeg = -spanDeg / 2f + slotDeg / 2f

        val panels = (0 until count).map { index ->
            val yawDeg = firstYawDeg + index * slotDeg
            val yawRad = Math.toRadians(yawDeg.toDouble())
            val center = Vec3(
                x = radius * sin(yawRad).toFloat(),
                y = elevation,
                z = radius * cos(yawRad).toFloat(),
            )
            val convergenceDistance = sqrt(
                center.x * center.x + center.y * center.y + center.z * center.z,
            )
            val convergenceAngle = if (kind.isSpatial && convergenceDistance > 1e-4f) {
                Math.toDegrees(
                    2.0 * atan((baseline / 2.0) / convergenceDistance.toDouble()),
                ).toFloat()
            } else {
                0f
            }
            val halfBaseline = baseline / 2f
            val leftEyeX = if (halfBaseline == 0f) 0f else -halfBaseline
            GalleryPanelPose(
                index = index,
                photoId = photoIds.getOrNull(index),
                kind = kind,
                center = center,
                yawDeg = yawDeg,
                pitchDeg = tiltDeg,
                rollDeg = 0f,
                widthMeters = panelWidthMeters,
                heightMeters = panelHeightMeters,
                curvatureDeg = if (kind.isPanoramic) panelArcDeg else 0f,
                leftEyeCamera = if (kind.isSpatial) Vec3(leftEyeX, 0f, 0f) else null,
                rightEyeCamera = if (kind.isSpatial) Vec3(halfBaseline, 0f, 0f) else null,
                convergenceDistanceMeters = if (kind.isSpatial) convergenceDistance else 0f,
                convergenceAngleDeg = convergenceAngle,
            )
        }

        return GalleryWallPose(
            kind = kind,
            panels = panels,
            radiusMeters = radius,
            spanDeg = spanDeg,
            arcLengthMeters = radius * Math.toRadians(spanDeg.toDouble()).toFloat(),
            totalPanelWidthMeters = panelWidthMeters * count,
        )
    }

    private fun sanitize(value: Float, fallback: Float, minimum: Float, maximum: Float): Float =
        if (value.isFinite()) value.coerceIn(minimum, maximum) else fallback
}

// ── EXIF, locations & photos ────────────────────────────────────────────────

/** WGS-84 coordinate captured in a photo's EXIF metadata. */
data class GeoLocation(
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Float? = null,
    val label: String = "",
) {
    val isValid: Boolean
        get() = latitude.isFinite() && longitude.isFinite() &&
            latitude in -90.0..90.0 && longitude in -180.0..180.0

    /** Great-circle distance in metres; invalid coordinates yield positive infinity. */
    fun distanceMetersTo(other: GeoLocation): Float {
        if (!isValid || !other.isValid) return Float.POSITIVE_INFINITY
        val lat1 = Math.toRadians(latitude)
        val lat2 = Math.toRadians(other.latitude)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(other.longitude - longitude)
        val sinLat = sin(dLat / 2.0)
        val sinLon = sin(dLon / 2.0)
        val a = sinLat * sinLat + cos(lat1) * cos(lat2) * sinLon * sinLon
        val c = 2.0 * atan(sqrt(a) / sqrt(max(0.0, 1.0 - a)))
        return (EARTH_RADIUS_METERS * c).toFloat()
    }

    companion object {
        const val EARTH_RADIUS_METERS = 6_371_000.0
    }
}

/** EXIF fields used by the timeline scrubber. */
data class PhotoExif(
    val takenAtMillis: Long? = null,
    val location: GeoLocation? = null,
    val cameraModel: String? = null,
    val aperture: Float? = null,
    val iso: Int? = null,
    val focalLengthMm: Float? = null,
) {
    val hasDate: Boolean get() = takenAtMillis != null
    val hasLocation: Boolean get() = location?.isValid == true
}

/** One library photo with its format, EXIF data and ambient backlight colour. */
data class GalleryPhoto(
    val id: String,
    val title: String,
    val kind: PhotoKind,
    val exif: PhotoExif = PhotoExif(),
    val uri: String = "",
    val pixelWidth: Int = 0,
    val pixelHeight: Int = 0,
    val ambientColorArgb: Int = kind.ambientColorArgb,
    val ambientIntensity: Float = 1f,
)

// ── EXIF timeline models ────────────────────────────────────────────────────

data class TimelineEntry(
    val photoId: String,
    val takenAtMillis: Long? = null,
    val location: GeoLocation? = null,
    val monthKey: String? = null,
)

data class PhotoTimelineBucket(
    val monthKey: String,
    val label: String,
    val startMillis: Long,
    val endMillisExclusive: Long,
    val photoIds: List<String>,
    val centerLatitude: Double? = null,
    val centerLongitude: Double? = null,
) {
    val photoCount: Int get() = photoIds.size
    val hasLocation: Boolean get() = centerLatitude != null && centerLongitude != null
}

/**
 * Scrubbable EXIF timeline snapshot.
 *
 * [entries] contains every visible photo sorted by capture date (undated last).
 * [startMillis]/[endMillis] bound the dated range. [scrubProgress] is the
 * continuous thumb position, [scrubTargetMillis] the date it maps to, while
 * the selected fields always describe the currently selected photo.
 */
data class PhotoTimelineState(
    val entries: List<TimelineEntry> = emptyList(),
    val buckets: List<PhotoTimelineBucket> = emptyList(),
    val startMillis: Long? = null,
    val endMillis: Long? = null,
    val scrubProgress: Float = 0f,
    val scrubTargetMillis: Long? = null,
    val selectedPhotoId: String? = null,
    val selectedDateMillis: Long? = null,
    val selectedMonthKey: String? = null,
    val selectedLocation: GeoLocation? = null,
    val locationQuery: GeoLocation? = null,
    val locationDistanceMeters: Float? = null,
) {
    val datedCount: Int get() = entries.count { it.takenAtMillis != null }
    val hasDateRange: Boolean get() = startMillis != null && endMillis != null
}

// ── Viewport state ──────────────────────────────────────────────────────────

/** Pointer sample in viewport pixels, origin at the top-left. */
data class ViewportPointer(
    val id: Int,
    val x: Float,
    val y: Float,
)

/**
 * Immutable viewport snapshot shared by pinch-zoom, pan and panorama modes.
 *
 * Planar photos are fitted (`fitScale = min(vw/cw, vh/ch)`) and panned within
 * `maxPanXPx`/`maxPanYPx` around the centre. Panoramic photos (`panoramaKind`
 * non-null) rotate [yawDeg]/[pitchDeg] instead, with 360° yaw wrapping and
 * 180° yaw / shared pitch limits clamped. Velocities are always viewport
 * pixels per second so inertia uses one friction model for both modes.
 */
data class PhotoViewportState(
    val viewportWidthPx: Float = 1920f,
    val viewportHeightPx: Float = 1080f,
    val contentWidthPx: Float = 1920f,
    val contentHeightPx: Float = 1080f,
    val minZoom: Float = 1f,
    val maxZoom: Float = 8f,
    val zoom: Float = 1f,
    val panXPx: Float = 0f,
    val panYPx: Float = 0f,
    val velocityXPxPerSec: Float = 0f,
    val velocityYPxPerSec: Float = 0f,
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val panoramaKind: PhotoKind? = null,
    val isPinching: Boolean = false,
    val isInertiaActive: Boolean = false,
    val activePointerCount: Int = 0,
) {
    val isPanorama: Boolean get() = panoramaKind != null

    val fitScale: Float
        get() {
            if (!viewportWidthPx.isFinite() || !viewportHeightPx.isFinite() ||
                !contentWidthPx.isFinite() || !contentHeightPx.isFinite()
            ) {
                return 1f
            }
            if (viewportWidthPx <= 0f || viewportHeightPx <= 0f ||
                contentWidthPx <= 0f || contentHeightPx <= 0f
            ) {
                return 1f
            }
            return min(viewportWidthPx / contentWidthPx, viewportHeightPx / contentHeightPx)
        }

    val displayWidthPx: Float get() = contentWidthPx * fitScale * zoom
    val displayHeightPx: Float get() = contentHeightPx * fitScale * zoom
    val maxPanXPx: Float get() = max(0f, (displayWidthPx - viewportWidthPx) / 2f)
    val maxPanYPx: Float get() = max(0f, (displayHeightPx - viewportHeightPx) / 2f)
}

// ── Slideshow & ambient backlight models ────────────────────────────────────

/** Slideshow transport; [transitionProgress] is the crossfade-in of the current slide. */
data class PhotoSlideshowState(
    val isPlaying: Boolean = false,
    val intervalSeconds: Float = 5f,
    val transitionSeconds: Float = 1.25f,
    val elapsedSeconds: Float = 0f,
    val transitionProgress: Float = 0f,
    val loop: Boolean = true,
    val autoAdvanceCount: Int = 0,
) {
    val isTransitioning: Boolean get() = transitionProgress < 1f
}

/**
 * ARGB ambient backlight crossfade between two gallery colours/intensities.
 * [currentColorArgb] and [currentIntensity] are the interpolated live values.
 */
data class AmbientCrossfadeState(
    val fromColorArgb: Int,
    val toColorArgb: Int,
    val fromIntensity: Float,
    val toIntensity: Float,
    val progress: Float,
    val currentColorArgb: Int,
    val currentIntensity: Float,
) {
    val isComplete: Boolean get() = progress >= 1f

    companion object {
        const val MAX_INTENSITY = 2f

        fun at(
            fromColorArgb: Int,
            fromIntensity: Float,
            toColorArgb: Int,
            toIntensity: Float,
            progress: Float,
        ): AmbientCrossfadeState {
            val t = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
            val fi = sanitizeIntensity(fromIntensity)
            val ti = sanitizeIntensity(toIntensity)
            return AmbientCrossfadeState(
                fromColorArgb = fromColorArgb,
                toColorArgb = toColorArgb,
                fromIntensity = fi,
                toIntensity = ti,
                progress = t,
                currentColorArgb = blendArgb(fromColorArgb, toColorArgb, t),
                currentIntensity = fi + (ti - fi) * t,
            )
        }

        fun settled(colorArgb: Int, intensity: Float): AmbientCrossfadeState =
            at(colorArgb, intensity, colorArgb, intensity, 1f)

        internal fun sanitizeIntensity(value: Float): Float =
            if (value.isFinite()) value.coerceIn(0f, MAX_INTENSITY) else 1f

        private fun blendArgb(from: Int, to: Int, t: Float): Int {
            val a = blendChannel((from ushr 24) and 0xFF, (to ushr 24) and 0xFF, t)
            val r = blendChannel((from ushr 16) and 0xFF, (to ushr 16) and 0xFF, t)
            val g = blendChannel((from ushr 8) and 0xFF, (to ushr 8) and 0xFF, t)
            val b = blendChannel(from and 0xFF, to and 0xFF, t)
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        private fun blendChannel(from: Int, to: Int, t: Float): Int =
            (from + (to - from) * t.toDouble()).roundToInt().coerceIn(0, 255)
    }
}

// ── Engine snapshot ─────────────────────────────────────────────────────────

/** Complete immutable snapshot published by [SpatialPhotoGalleryEngine]. */
data class SpatialPhotoGalleryState(
    val photos: List<GalleryPhoto>,
    val selectedPhotoId: String?,
    val selectedIndex: Int,
    val wall: GalleryWallPose,
    val viewport: PhotoViewportState,
    val timeline: PhotoTimelineState,
    val favorites: Set<String>,
    val favoritesOnly: Boolean,
    val slideshow: PhotoSlideshowState,
    val ambient: AmbientCrossfadeState,
    val revision: Long,
    val updatedAtMillis: Long,
) {
    /** Photo selected in the current collection (respects [favoritesOnly]). */
    val selectedPhoto: GalleryPhoto
        get() = selectedPhotoOrNull ?: error("No photo selected")

    val selectedPhotoOrNull: GalleryPhoto?
        get() = visiblePhotos.firstOrNull { it.id == selectedPhotoId }

    /** Photos currently browsable: the whole library, or favorites only. */
    val visiblePhotos: List<GalleryPhoto>
        get() = if (favoritesOnly) photos.filter { it.id in favorites } else photos

    /** Favorite photos in library order. */
    val favoritePhotos: List<GalleryPhoto>
        get() = photos.filter { it.id in favorites }

    val favoriteCount: Int get() = favoritePhotos.size
}

/**
 * Stateful engine for the 360° Panorama, Spatial Stereo Photo & Curved Gallery
 * Wall experience.
 *
 * Pure Kotlin/JVM (no Android dependencies) so it can be driven directly from
 * Compose, XR scenes or unit tests. Every mutation publishes a new immutable
 * [SpatialPhotoGalleryState] on [state]; no-op mutations leave the snapshot,
 * revision and [updatedAtMillis] untouched.
 */
class SpatialPhotoGalleryEngine(
    initialPhotos: List<GalleryPhoto> = emptyList(),
    initialSelectedPhotoId: String? = null,
    wallConfig: GalleryWallConfig = GalleryWallConfig(),
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    initialAmbientTransitionSeconds: Float = DEFAULT_AMBIENT_TRANSITION_SECONDS,
    private val onPhotoChanged: (GalleryPhoto?) -> Unit = {},
    private val onFavoriteChanged: (String, Boolean) -> Unit = { _, _ -> },
    private val onStateChanged: (SpatialPhotoGalleryState) -> Unit = {},
) {
    private val _state: MutableStateFlow<SpatialPhotoGalleryState>
    val state: StateFlow<SpatialPhotoGalleryState> get() = _state

    var wallConfig: GalleryWallConfig = wallConfig
        private set

    var ambientTransitionSeconds: Float = sanitizeAmbientDuration(initialAmbientTransitionSeconds)
        private set

    // Gesture tracking (only pointer geometry baseline lives outside the snapshot).
    private val activePointers = LinkedHashMap<Int, ViewportPointer>()
    private var pinchBaseline: PinchBaseline? = null
    private var dragPointerId: Int? = null
    private var lastPointerX = 0f
    private var lastPointerY = 0f
    private var lastSampleTimestampMillis = 0L
    private var lastMoveTimestampMillis = 0L

    init {
        val sanitized = sanitizePhotos(initialPhotos)
        val visible = sanitized
        val requestedId = initialSelectedPhotoId?.takeIf { id -> visible.any { it.id == id } }
            ?: visible.firstOrNull()?.id
        val selected = visible.firstOrNull { it.id == requestedId }
        val initialViewport = viewportForPhoto(defaultViewport(), selected)
        val initialWall = buildWall(visible, selected?.kind ?: PhotoKind.STANDARD_2D)
        val initialTimeline = buildTimeline(
            visible = visible,
            selectedId = selected?.id,
            scrub = null,
            locationQuery = null,
            locationDistanceMeters = null,
        )
        val initialAmbient = settledAmbientFor(selected)
        _state = MutableStateFlow(
            SpatialPhotoGalleryState(
                photos = sanitized,
                selectedPhotoId = selected?.id,
                selectedIndex = if (selected != null) visible.indexOf(selected) else -1,
                wall = initialWall,
                viewport = initialViewport,
                timeline = initialTimeline,
                favorites = emptySet(),
                favoritesOnly = false,
                slideshow = PhotoSlideshowState(),
                ambient = initialAmbient,
                revision = 0L,
                updatedAtMillis = nowMillis(),
            ),
        )
    }

    val current: SpatialPhotoGalleryState get() = _state.value

    // ── Commit plumbing ─────────────────────────────────────────────────────

    private fun commit(candidate: SpatialPhotoGalleryState): SpatialPhotoGalleryState {
        val prev = _state.value
        if (candidate == prev) return prev
        val committed = candidate.copy(
            revision = prev.revision + 1L,
            updatedAtMillis = nowMillis(),
        )
        _state.value = committed
        onStateChanged(committed)
        return committed
    }

    private fun commitSelection(candidate: SpatialPhotoGalleryState): SpatialPhotoGalleryState {
        val prev = current
        val committed = commit(candidate)
        if (committed !== prev && committed.selectedPhotoId != prev.selectedPhotoId) {
            onPhotoChanged(committed.selectedPhotoOrNull)
        }
        return committed
    }

    // ── Library management ──────────────────────────────────────────────────

    /** Replaces the library, pruning stale favorites and optionally forcing a selection. */
    fun replaceLibrary(
        photos: List<GalleryPhoto>,
        selectedPhotoId: String? = null,
    ): SpatialPhotoGalleryState {
        val prev = current
        val sanitized = sanitizePhotos(photos)
        val cleanedFavorites = prev.favorites
            .filterTo(LinkedHashSet()) { id -> sanitized.any { it.id == id } }
            .toSet()
        var favoritesOnly = prev.favoritesOnly
        var visible = visiblePhotos(sanitized, cleanedFavorites, favoritesOnly)
        val requested = selectedPhotoId?.takeIf { id -> sanitized.any { it.id == id } }
        if (requested != null && favoritesOnly && visible.none { it.id == requested }) {
            favoritesOnly = false
            visible = visiblePhotos(sanitized, cleanedFavorites, favoritesOnly)
        }
        val targetId = when {
            requested != null && visible.any { it.id == requested } -> requested
            prev.selectedPhotoId != null && visible.any { it.id == prev.selectedPhotoId } -> prev.selectedPhotoId
            visible.isEmpty() -> null
            else -> visible[prev.selectedIndex.coerceIn(0, visible.lastIndex)].id
        }
        val base = prev.copy(
            photos = sanitized,
            favorites = cleanedFavorites,
            favoritesOnly = favoritesOnly,
        )
        val candidate = if (targetId == prev.selectedPhotoId && favoritesOnly == prev.favoritesOnly) {
            reconcileLibrary(base, sanitized, cleanedFavorites, favoritesOnly)
        } else {
            applySelection(
                state = base,
                targetId = targetId,
                resetTimer = true,
                scrub = null,
                locationQuery = null,
                locationDistanceMeters = null,
            )
        }
        val committed = commitSelection(candidate)
        if (committed.favorites != prev.favorites) {
            val added = committed.favorites - prev.favorites
            val removed = prev.favorites - committed.favorites
            added.forEach { onFavoriteChanged(it, true) }
            removed.forEach { onFavoriteChanged(it, false) }
        }
        return committed
    }

    /** Appends a photo; duplicate or blank ids are ignored without bumping revision. */
    fun addPhoto(photo: GalleryPhoto): SpatialPhotoGalleryState {
        val prev = current
        if (photo.id.isBlank() || prev.photos.any { it.id == photo.id }) return prev
        val candidate = reconcileLibrary(
            prev = prev,
            photos = prev.photos + photo,
            favorites = prev.favorites,
            favoritesOnly = prev.favoritesOnly,
        )
        return commitSelection(candidate)
    }

    /** Removes a photo and advances the selection to its neighbor when needed. */
    fun removePhoto(photoId: String): SpatialPhotoGalleryState {
        val prev = current
        if (prev.photos.none { it.id == photoId }) return prev
        val newPhotos = prev.photos.filterNot { it.id == photoId }
        val newFavorites = prev.favorites - photoId
        val candidate = reconcileLibrary(prev, newPhotos, newFavorites, prev.favoritesOnly)
        val committed = commitSelection(candidate)
        if (photoId in prev.favorites) onFavoriteChanged(photoId, false)
        return committed
    }

    fun selectPhoto(photoId: String): SpatialPhotoGalleryState {
        val prev = current
        val visible = prev.visiblePhotos
        if (prev.selectedPhotoId == photoId || visible.none { it.id == photoId }) return prev
        return commitSelection(
            applySelection(prev, photoId, true, null, null, null),
        )
    }

    fun selectPhotoAt(index: Int): SpatialPhotoGalleryState {
        val prev = current
        val visible = prev.visiblePhotos
        val photo = visible.getOrNull(index) ?: return prev
        if (photo.id == prev.selectedPhotoId) return prev
        return commitSelection(
            applySelection(prev, photo.id, true, null, null, null),
        )
    }

    /** Advances to the next visible photo, wrapping around; stops playback timer at zero. */
    fun nextPhoto(): SpatialPhotoGalleryState = stepPhoto(1)

    /** Moves to the previous visible photo, wrapping around. */
    fun previousPhoto(): SpatialPhotoGalleryState = stepPhoto(-1)

    private fun stepPhoto(direction: Int): SpatialPhotoGalleryState {
        val prev = current
        val visible = prev.visiblePhotos
        if (visible.size < 2) return prev
        val currentIndex = visible.indexOfFirst { it.id == prev.selectedPhotoId }
        val baseIndex = if (currentIndex >= 0) currentIndex else 0
        val targetIndex = (baseIndex + direction + visible.size) % visible.size
        val target = visible[targetIndex]
        if (target.id == prev.selectedPhotoId) return prev
        return commitSelection(
            applySelection(prev, target.id, true, null, null, null),
        )
    }

    // ── Favorites collection ────────────────────────────────────────────────

    fun isFavorite(photoId: String): Boolean = photoId in current.favorites

    fun favoritePhotos(): List<GalleryPhoto> = current.favoritePhotos

    fun toggleFavorite(photoId: String): SpatialPhotoGalleryState {
        val prev = current
        if (prev.photos.none { it.id == photoId }) return prev
        val updated = if (photoId in prev.favorites) {
            prev.favorites - photoId
        } else {
            prev.favorites + photoId
        }
        return applyFavorites(prev, updated)
    }

    fun addFavorite(photoId: String): SpatialPhotoGalleryState {
        val prev = current
        if (photoId in prev.favorites || prev.photos.none { it.id == photoId }) return prev
        return applyFavorites(prev, prev.favorites + photoId)
    }

    fun removeFavorite(photoId: String): SpatialPhotoGalleryState {
        val prev = current
        if (photoId !in prev.favorites) return prev
        return applyFavorites(prev, prev.favorites - photoId)
    }

    fun clearFavorites(): SpatialPhotoGalleryState {
        val prev = current
        if (prev.favorites.isEmpty()) return prev
        return applyFavorites(prev, emptySet())
    }

    /** Switches the browsable collection between the full library and favorites only. */
    fun setFavoritesOnly(enabled: Boolean): SpatialPhotoGalleryState {
        val prev = current
        if (prev.favoritesOnly == enabled) return prev
        val candidate = reconcileLibrary(prev, prev.photos, prev.favorites, enabled)
        return commitSelection(candidate)
    }

    private fun applyFavorites(
        prev: SpatialPhotoGalleryState,
        favorites: Set<String>,
    ): SpatialPhotoGalleryState {
        val candidate = reconcileLibrary(prev, prev.photos, favorites, prev.favoritesOnly)
        val committed = commitSelection(candidate)
        if (committed.favorites != prev.favorites) {
            val added = committed.favorites - prev.favorites
            val removed = prev.favorites - committed.favorites
            added.forEach { onFavoriteChanged(it, true) }
            removed.forEach { onFavoriteChanged(it, false) }
        }
        return committed
    }

    // ── EXIF date / location timeline scrubber ──────────────────────────────

    /**
     * Scrubs the timeline thumb to [progress] in `0..1`, selects the dated
     * visible photo nearest to the mapped date and records the exact target.
     */
    fun scrubTimeline(progress: Float): SpatialPhotoGalleryState {
        val prev = current
        if (!progress.isFinite()) return prev
        val range = dateRangeOf(prev.visiblePhotos) ?: return prev
        val p = progress.coerceIn(0f, 1f)
        val target = range.startMillis + ((range.endMillis - range.startMillis).toDouble() * p).roundToLong()
        return commitSelection(
            scrubToAnchor(prev, target, p, null, null),
        )
    }

    /** Scrubs to [timestampMillis], clamped to the timeline range and snapped to nearest photo. */
    fun scrubToDate(timestampMillis: Long): SpatialPhotoGalleryState {
        val prev = current
        val range = dateRangeOf(prev.visiblePhotos) ?: return prev
        val clamped = timestampMillis.coerceIn(range.startMillis, range.endMillis)
        val span = (range.endMillis - range.startMillis).toDouble()
        val progress = if (span > 0.0) {
            ((clamped - range.startMillis).toDouble() / span).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
        return commitSelection(scrubToAnchor(prev, clamped, progress, null, null))
    }

    /**
     * Selects the geotagged visible photo closest to [location] using the
     * Haversine distance. Returns the unchanged state when [location] is
     * invalid, no photo is geotagged, or the nearest is farther than
     * [maxDistanceMeters].
     */
    fun scrubToLocation(
        location: GeoLocation,
        maxDistanceMeters: Float = Float.POSITIVE_INFINITY,
    ): SpatialPhotoGalleryState {
        val prev = current
        if (!location.isValid || maxDistanceMeters.isNaN() || maxDistanceMeters < 0f) return prev
        val located = prev.visiblePhotos.mapNotNull { photo ->
            val geo = photo.exif.location?.takeIf { it.isValid } ?: return@mapNotNull null
            val distance = location.distanceMetersTo(geo)
            if (!distance.isFinite()) null else photo to distance
        }
        if (located.isEmpty()) return prev
        val best = located.minWithOrNull(
            compareBy<Pair<GalleryPhoto, Float>> { it.second }
                .thenBy { it.first.exif.takenAtMillis ?: Long.MAX_VALUE }
                .thenBy { it.first.id },
        ) ?: return prev
        val (photo, distance) = best
        if (distance > maxDistanceMeters) return prev
        val date = photo.exif.takenAtMillis
        val range = dateRangeOf(prev.visiblePhotos)
        val progress = if (date != null && range != null && range.endMillis > range.startMillis) {
            ((date - range.startMillis).toDouble() / (range.endMillis - range.startMillis).toDouble())
                .toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
        return commitSelection(
            scrubToAnchor(prev, date, progress, location, distance, photoId = photo.id),
        )
    }

    /** Jumps to the earliest dated photo inside [monthKey] (`yyyy-MM`, UTC). */
    fun scrubToMonth(monthKey: String): SpatialPhotoGalleryState {
        val prev = current
        val visible = prev.visiblePhotos
        val match = visible
            .filter { photo -> photo.exif.takenAtMillis?.let { monthKeyOf(it) } == monthKey }
            .minWithOrNull(compareBy<GalleryPhoto> { it.exif.takenAtMillis ?: Long.MAX_VALUE }.thenBy { it.id })
            ?: return prev
        val date = match.exif.takenAtMillis ?: return prev
        val range = dateRangeOf(visible)
        val progress = if (range != null && range.endMillis > range.startMillis) {
            ((date - range.startMillis).toDouble() / (range.endMillis - range.startMillis).toDouble())
                .toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
        return commitSelection(scrubToAnchor(prev, date, progress, null, null))
    }

    private fun scrubToAnchor(
        prev: SpatialPhotoGalleryState,
        targetMillis: Long?,
        progress: Float,
        locationQuery: GeoLocation?,
        locationDistanceMeters: Float?,
        photoId: String? = null,
    ): SpatialPhotoGalleryState {
        val visible = prev.visiblePhotos
        val nearest: GalleryPhoto = if (photoId != null) {
            visible.firstOrNull { it.id == photoId } ?: return prev
        } else {
            val target = targetMillis ?: return prev
            val dated = visible.filter { it.exif.takenAtMillis != null }
            if (dated.isEmpty()) return prev
            dated.minWithOrNull(
                compareBy<GalleryPhoto> { abs((it.exif.takenAtMillis ?: 0L).toDouble() - target.toDouble()) }
                    .thenBy { it.exif.takenAtMillis ?: Long.MAX_VALUE }
                    .thenBy { it.id },
            ) ?: return prev
        }
        return applySelection(
            state = prev,
            targetId = nearest.id,
            resetTimer = true,
            scrub = TimelineScrub(progress, targetMillis),
            locationQuery = locationQuery,
            locationDistanceMeters = locationDistanceMeters,
        )
    }

    // ── Slideshow ───────────────────────────────────────────────────────────

    /**
     * Starts auto-advance over the visible collection. Requires at least two
     * visible photos; otherwise returns the unchanged state.
     */
    fun startSlideshow(
        intervalSeconds: Float? = null,
        transitionSeconds: Float? = null,
    ): SpatialPhotoGalleryState {
        val prev = current
        if (prev.visiblePhotos.size < 2) return prev
        val interval = sanitizeIntervalSeconds(intervalSeconds ?: prev.slideshow.intervalSeconds)
        val transition = sanitizeTransitionSeconds(
            transitionSeconds ?: prev.slideshow.transitionSeconds,
            interval,
        )
        val target = prev.selectedPhotoOrNull
        val ambient = AmbientCrossfadeState.settled(
            colorArgb = target?.ambientColorArgb ?: EMPTY_AMBIENT_COLOR,
            intensity = target?.let { AmbientCrossfadeState.sanitizeIntensity(it.ambientIntensity) } ?: 0f,
        )
        return commit(
            prev.copy(
                slideshow = prev.slideshow.copy(
                    isPlaying = true,
                    intervalSeconds = interval,
                    transitionSeconds = transition,
                    elapsedSeconds = 0f,
                    transitionProgress = 0f,
                ),
                ambient = ambient,
            ),
        )
    }

    fun stopSlideshow(): SpatialPhotoGalleryState {
        val prev = current
        if (!prev.slideshow.isPlaying) return prev
        val target = prev.selectedPhotoOrNull
        val targetColor = target?.ambientColorArgb ?: EMPTY_AMBIENT_COLOR
        val targetIntensity = target?.let { AmbientCrossfadeState.sanitizeIntensity(it.ambientIntensity) } ?: 0f
        val ambient = AmbientCrossfadeState.at(
            fromColorArgb = prev.ambient.currentColorArgb,
            fromIntensity = prev.ambient.currentIntensity,
            toColorArgb = targetColor,
            toIntensity = targetIntensity,
            progress = 0f,
        )
        return commit(
            prev.copy(
                slideshow = prev.slideshow.copy(
                    isPlaying = false,
                    elapsedSeconds = 0f,
                    transitionProgress = 0f,
                ),
                ambient = ambient,
            ),
        )
    }

    fun toggleSlideshow(): SpatialPhotoGalleryState =
        if (current.slideshow.isPlaying) stopSlideshow() else startSlideshow()

    fun setSlideshowInterval(seconds: Float): SpatialPhotoGalleryState {
        val prev = current
        if (!seconds.isFinite()) return prev
        val interval = sanitizeIntervalSeconds(seconds)
        val transition = sanitizeTransitionSeconds(prev.slideshow.transitionSeconds, interval)
        return commit(
            prev.copy(
                slideshow = prev.slideshow.copy(
                    intervalSeconds = interval,
                    transitionSeconds = transition,
                ),
            ),
        )
    }

    fun setSlideshowTransition(seconds: Float): SpatialPhotoGalleryState {
        val prev = current
        if (!seconds.isFinite()) return prev
        val transition = sanitizeTransitionSeconds(seconds, prev.slideshow.intervalSeconds)
        return commit(prev.copy(slideshow = prev.slideshow.copy(transitionSeconds = transition)))
    }

    fun setSlideshowLoop(loop: Boolean): SpatialPhotoGalleryState {
        val prev = current
        if (prev.slideshow.loop == loop) return prev
        return commit(prev.copy(slideshow = prev.slideshow.copy(loop = loop)))
    }

    fun setAmbientTransitionSeconds(seconds: Float): SpatialPhotoGalleryState {
        val prev = current
        if (!seconds.isFinite()) return prev
        ambientTransitionSeconds = sanitizeAmbientDuration(seconds)
        return prev
    }

    // ── Time progression (inertia + slideshow + ambient crossfade) ──────────

    /**
     * Advances every time-based subsystem by [deltaSeconds]:
     * viewport inertia with friction and edge clamping, slideshow auto-advance
     * with ambient crossfade, and idle ambient fades after manual navigation.
     */
    fun advance(deltaSeconds: Float): SpatialPhotoGalleryState {
        if (!deltaSeconds.isFinite() || deltaSeconds <= 0f) return current
        val prev = current
        var next = advanceInertiaInternal(prev, deltaSeconds)
        val visible = next.visiblePhotos

        if (next.slideshow.isPlaying) {
            if (visible.size < 2) {
                next = next.copy(
                    slideshow = next.slideshow.copy(
                        isPlaying = false,
                        elapsedSeconds = 0f,
                        transitionProgress = 0f,
                    ),
                )
            } else {
                next = advanceSlideshow(next, visible, deltaSeconds)
            }
        } else {
            val ambient = next.ambient
            if (ambient.progress < 1f) {
                val duration = sanitizeAmbientDuration(ambientTransitionSeconds)
                val progress = (ambient.progress + deltaSeconds / duration).coerceIn(0f, 1f)
                next = next.copy(
                    ambient = AmbientCrossfadeState.at(
                        fromColorArgb = ambient.fromColorArgb,
                        fromIntensity = ambient.fromIntensity,
                        toColorArgb = ambient.toColorArgb,
                        toIntensity = ambient.toIntensity,
                        progress = progress,
                    ),
                )
            }
        }

        val committed = commit(next)
        if (committed !== prev && committed.selectedPhotoId != prev.selectedPhotoId) {
            onPhotoChanged(committed.selectedPhotoOrNull)
        }
        return committed
    }

    private fun advanceSlideshow(
        state: SpatialPhotoGalleryState,
        visible: List<GalleryPhoto>,
        deltaSeconds: Float,
    ): SpatialPhotoGalleryState {
        val slideshow = state.slideshow
        val interval = slideshow.intervalSeconds
        val transition = slideshow.transitionSeconds
        val totalElapsed = slideshow.elapsedSeconds + deltaSeconds
        val currentIndex = visible.indexOfFirst { it.id == state.selectedPhotoId }.let { if (it < 0) 0 else it }
        val rawSteps = kotlin.math.floor((totalElapsed / interval).toDouble()).toLong().coerceAtLeast(0L)
        val count = visible.size

        var advanceCount = 0L
        var targetIndex = currentIndex
        var stopAtEnd = false
        var leftover = totalElapsed

        if (slideshow.loop) {
            advanceCount = rawSteps
            if (advanceCount > 0L) {
                val stepModulo = advanceCount % count.toLong()
                targetIndex = ((currentIndex.toLong() + stepModulo) % count.toLong()).toInt()
                leftover = (totalElapsed - rawSteps.toDouble() * interval).toFloat().coerceAtLeast(0f)
            }
        } else {
            val stepsAvailable = (count - 1 - currentIndex).coerceAtLeast(0)
            if (rawSteps > stepsAvailable.toLong()) {
                advanceCount = stepsAvailable.toLong()
                targetIndex = count - 1
                stopAtEnd = true
            } else {
                advanceCount = rawSteps
                targetIndex = currentIndex + rawSteps.toInt()
                leftover = (totalElapsed - rawSteps.toDouble() * interval).toFloat().coerceAtLeast(0f)
            }
        }

        val nextCount = saturatingAdd(slideshow.autoAdvanceCount, advanceCount)
        val targetPhoto = visible[targetIndex]

        if (advanceCount > 0L) {
            val base = state.copy(
                slideshow = state.slideshow.copy(autoAdvanceCount = nextCount),
            )
            val switched = applySelection(
                state = base,
                targetId = targetPhoto.id,
                resetTimer = false,
                scrub = null,
                locationQuery = null,
                locationDistanceMeters = null,
            )
            val finalElapsed = if (stopAtEnd) interval else leftover
            val finalProgress = when {
                stopAtEnd -> 1f
                transition <= 0f -> 1f
                else -> (leftover / transition).coerceIn(0f, 1f)
            }
            val ambient = AmbientCrossfadeState.at(
                fromColorArgb = state.ambient.currentColorArgb,
                fromIntensity = state.ambient.currentIntensity,
                toColorArgb = targetPhoto.ambientColorArgb,
                toIntensity = AmbientCrossfadeState.sanitizeIntensity(targetPhoto.ambientIntensity),
                progress = finalProgress,
            )
            return switched.copy(
                slideshow = switched.slideshow.copy(
                    isPlaying = !stopAtEnd,
                    elapsedSeconds = finalElapsed,
                    transitionProgress = finalProgress,
                    autoAdvanceCount = nextCount,
                ),
                ambient = ambient,
            )
        }

        if (stopAtEnd) {
            return state.copy(
                slideshow = state.slideshow.copy(
                    isPlaying = false,
                    elapsedSeconds = interval,
                    transitionProgress = 1f,
                ),
                ambient = settledAmbientFor(state.selectedPhotoOrNull),
            )
        }

        val progress = when {
            transition <= 0f -> 1f
            else -> (totalElapsed / transition).coerceIn(0f, 1f)
        }
        val ambient = AmbientCrossfadeState.at(
            fromColorArgb = state.ambient.fromColorArgb,
            fromIntensity = state.ambient.fromIntensity,
            toColorArgb = state.ambient.toColorArgb,
            toIntensity = state.ambient.toIntensity,
            progress = progress,
        )
        return state.copy(
            slideshow = state.slideshow.copy(
                elapsedSeconds = totalElapsed,
                transitionProgress = progress,
            ),
            ambient = ambient,
        )
    }

    // ── Curved wall configuration ───────────────────────────────────────────

    /** Updates wall geometry and regenerates the pose for the current photos. */
    fun configureWall(config: GalleryWallConfig): SpatialPhotoGalleryState {
        val prev = current
        wallConfig = config
        val selected = prev.selectedPhotoOrNull
        val kind = selected?.kind ?: PhotoKind.STANDARD_2D
        return commit(prev.copy(wall = buildWall(prev.visiblePhotos, kind)))
    }

    // ── Viewport sizing & programmatic zoom ─────────────────────────────────

    fun setViewportSize(widthPx: Float, heightPx: Float): SpatialPhotoGalleryState {
        if (!widthPx.isFinite() || !heightPx.isFinite() || widthPx <= 0f || heightPx <= 0f) return current
        val prev = current
        val selected = prev.selectedPhotoOrNull
        val contentWidth = selected?.pixelWidth?.takeIf { it > 0 }?.toFloat() ?: widthPx
        val contentHeight = selected?.pixelHeight?.takeIf { it > 0 }?.toFloat() ?: heightPx
        resetGestureTracking()
        val clamped = clampViewport(
            prev.viewport.copy(
                viewportWidthPx = widthPx,
                viewportHeightPx = heightPx,
                contentWidthPx = contentWidth,
                contentHeightPx = contentHeight,
                velocityXPxPerSec = 0f,
                velocityYPxPerSec = 0f,
                isInertiaActive = false,
                isPinching = false,
                activePointerCount = 0,
            ),
        )
        return commit(prev.copy(viewport = clamped))
    }

    fun resetViewport(): SpatialPhotoGalleryState {
        resetGestureTracking()
        val prev = current
        val v = prev.viewport
        val reset = clampViewport(
            v.copy(
                zoom = v.minZoom,
                panXPx = 0f,
                panYPx = 0f,
                yawDeg = 0f,
                pitchDeg = 0f,
                velocityXPxPerSec = 0f,
                velocityYPxPerSec = 0f,
                isInertiaActive = false,
                isPinching = false,
                activePointerCount = 0,
            ),
        )
        return commit(prev.copy(viewport = reset))
    }

    /** Sets absolute zoom, anchored on the viewport centre unless a focal point is given. */
    fun setViewportZoom(
        zoom: Float,
        focalXPx: Float? = null,
        focalYPx: Float? = null,
    ): SpatialPhotoGalleryState {
        if (!zoom.isFinite()) return current
        val prev = current
        val v = prev.viewport
        val newZoom = zoom.coerceIn(v.minZoom, v.maxZoom)
        val updated = if (v.isPanorama) {
            v.copy(zoom = newZoom, velocityXPxPerSec = 0f, velocityYPxPerSec = 0f, isInertiaActive = false)
        } else {
            val fx = focalXPx?.takeIf { it.isFinite() } ?: (v.viewportWidthPx / 2f)
            val fy = focalYPx?.takeIf { it.isFinite() } ?: (v.viewportHeightPx / 2f)
            val fit = v.fitScale
            val contentX = (fx - v.viewportWidthPx / 2f - v.panXPx) / (fit * v.zoom)
            val contentY = (fy - v.viewportHeightPx / 2f - v.panYPx) / (fit * v.zoom)
            v.copy(
                zoom = newZoom,
                panXPx = fx - v.viewportWidthPx / 2f - contentX * fit * newZoom,
                panYPx = fy - v.viewportHeightPx / 2f - contentY * fit * newZoom,
                velocityXPxPerSec = 0f,
                velocityYPxPerSec = 0f,
                isInertiaActive = false,
            )
        }
        resetGestureTracking()
        val clamped = clampViewport(updated.copy(isPinching = false, activePointerCount = 0))
        return commit(prev.copy(viewport = clamped))
    }

    /** Multiplies the current zoom by [factor], clamped to `minZoom..maxZoom`. */
    fun zoomBy(factor: Float): SpatialPhotoGalleryState {
        if (!factor.isFinite() || factor <= 0f) return current
        return setViewportZoom(current.viewport.zoom * factor)
    }

    // ── Two-hand pinch / pan gestures ───────────────────────────────────────

    fun onPointerDown(
        pointer: ViewportPointer,
        timestampMillis: Long = nowMillis(),
    ): SpatialPhotoGalleryState {
        if (!pointer.x.isFinite() || !pointer.y.isFinite()) return current
        val prev = current
        activePointers[pointer.id] = pointer
        var viewport = prev.viewport.copy(
            velocityXPxPerSec = 0f,
            velocityYPxPerSec = 0f,
            isInertiaActive = false,
            isPinching = false,
            activePointerCount = activePointers.size,
        )
        if (activePointers.size >= 2) {
            viewport = viewport.copy(isPinching = true)
            dragPointerId = null
            capturePinchBaseline(viewport)
        } else {
            pinchBaseline = null
            dragPointerId = pointer.id
            lastPointerX = pointer.x
            lastPointerY = pointer.y
            lastSampleTimestampMillis = timestampMillis
            lastMoveTimestampMillis = timestampMillis
        }
        return commit(prev.copy(viewport = clampViewport(viewport)))
    }

    fun onPointerMove(
        pointer: ViewportPointer,
        timestampMillis: Long = nowMillis(),
    ): SpatialPhotoGalleryState {
        if (!pointer.x.isFinite() || !pointer.y.isFinite()) return current
        if (!activePointers.containsKey(pointer.id)) return current
        val prev = current
        activePointers[pointer.id] = pointer
        val v0 = prev.viewport

        if (activePointers.size >= 2) {
            if (pinchBaseline == null) capturePinchBaseline(v0)
            var baseline = pinchBaseline ?: return prev
            val a = activePointers[baseline.pointerA] ?: return prev
            val b = activePointers[baseline.pointerB] ?: return prev
            val currentDistance = distanceBetween(a, b)
            if (baseline.distance < MIN_PINCH_DISTANCE_PX && currentDistance >= MIN_PINCH_DISTANCE_PX) {
                baseline = baseline.copy(distance = currentDistance)
                pinchBaseline = baseline
            }
            val ratio = if (baseline.distance >= MIN_PINCH_DISTANCE_PX && currentDistance > 0.001f) {
                currentDistance / baseline.distance
            } else {
                1f
            }
            val newZoom = (baseline.zoom * ratio).coerceIn(v0.minZoom, v0.maxZoom)
            val midX = (a.x + b.x) / 2f
            val midY = (a.y + b.y) / 2f
            val updated = if (v0.isPanorama) {
                v0.copy(
                    zoom = newZoom,
                    isPinching = true,
                    activePointerCount = activePointers.size,
                    velocityXPxPerSec = 0f,
                    velocityYPxPerSec = 0f,
                    isInertiaActive = false,
                )
            } else {
                val fit = v0.fitScale
                val contentX = (baseline.midpointX - v0.viewportWidthPx / 2f - baseline.panXPx) /
                    (fit * baseline.zoom)
                val contentY = (baseline.midpointY - v0.viewportHeightPx / 2f - baseline.panYPx) /
                    (fit * baseline.zoom)
                v0.copy(
                    zoom = newZoom,
                    panXPx = midX - v0.viewportWidthPx / 2f - contentX * fit * newZoom,
                    panYPx = midY - v0.viewportHeightPx / 2f - contentY * fit * newZoom,
                    isPinching = true,
                    activePointerCount = activePointers.size,
                    velocityXPxPerSec = 0f,
                    velocityYPxPerSec = 0f,
                    isInertiaActive = false,
                )
            }
            return commit(prev.copy(viewport = clampViewport(updated)))
        }

        if (dragPointerId == null) {
            dragPointerId = pointer.id
            lastPointerX = pointer.x
            lastPointerY = pointer.y
            lastSampleTimestampMillis = timestampMillis
        }
        if (pointer.id != dragPointerId) return prev

        val dx = pointer.x - lastPointerX
        val dy = pointer.y - lastPointerY
        val dtMillis = timestampMillis - lastSampleTimestampMillis
        val dtSeconds = dtMillis / 1000f
        val hasValidDt = dtMillis > 0L
        val velocityX = if (hasValidDt) dx / dtSeconds else v0.velocityXPxPerSec
        val velocityY = if (hasValidDt) dy / dtSeconds else v0.velocityYPxPerSec

        val updated = if (v0.isPanorama) {
            val zoom = v0.zoom.coerceAtLeast(0.0001f)
            val degPerPxX = PANORAMA_BASE_FOV_X_DEG / v0.viewportWidthPx.coerceAtLeast(1f) / zoom
            val degPerPxY = PANORAMA_BASE_FOV_Y_DEG / v0.viewportHeightPx.coerceAtLeast(1f) / zoom
            v0.copy(
                yawDeg = v0.yawDeg - dx * degPerPxX,
                pitchDeg = v0.pitchDeg + dy * degPerPxY,
                velocityXPxPerSec = velocityX,
                velocityYPxPerSec = velocityY,
                isPinching = false,
                activePointerCount = 1,
            )
        } else {
            v0.copy(
                panXPx = v0.panXPx + dx,
                panYPx = v0.panYPx + dy,
                velocityXPxPerSec = velocityX,
                velocityYPxPerSec = velocityY,
                isPinching = false,
                activePointerCount = 1,
            )
        }
        lastPointerX = pointer.x
        lastPointerY = pointer.y
        if (hasValidDt) {
            lastSampleTimestampMillis = timestampMillis
            lastMoveTimestampMillis = timestampMillis
        }
        return commit(prev.copy(viewport = clampViewport(updated)))
    }

    fun onPointerUp(
        pointerId: Int,
        timestampMillis: Long = nowMillis(),
    ): SpatialPhotoGalleryState {
        val prev = current
        if (!activePointers.containsKey(pointerId)) return prev
        activePointers.remove(pointerId)
        val v0 = prev.viewport
        val updated: PhotoViewportState

        if (activePointers.isNotEmpty()) {
            if (activePointers.size == 1) {
                val remaining = activePointers.values.first()
                dragPointerId = remaining.id
                pinchBaseline = null
                lastPointerX = remaining.x
                lastPointerY = remaining.y
                lastSampleTimestampMillis = timestampMillis
                lastMoveTimestampMillis = timestampMillis
                updated = v0.copy(
                    isPinching = false,
                    isInertiaActive = false,
                    activePointerCount = 1,
                    velocityXPxPerSec = 0f,
                    velocityYPxPerSec = 0f,
                )
            } else {
                dragPointerId = null
                val pinching = v0.copy(
                    isPinching = true,
                    isInertiaActive = false,
                    activePointerCount = activePointers.size,
                    velocityXPxPerSec = 0f,
                    velocityYPxPerSec = 0f,
                )
                capturePinchBaseline(pinching)
                updated = pinching
            }
        } else {
            dragPointerId = null
            pinchBaseline = null
            val stale = lastMoveTimestampMillis == 0L ||
                timestampMillis - lastMoveTimestampMillis > FLING_STALE_TIMEOUT_MILLIS
            var velocityX = if (stale) 0f else v0.velocityXPxPerSec
            var velocityY = if (stale) 0f else v0.velocityYPxPerSec
            // Do not launch a fling that would immediately hit a hard boundary.
            if (v0.isPanorama) {
                if (v0.panoramaKind != PhotoKind.PANORAMA_360) {
                    if (v0.yawDeg <= -PANORAMA_180_MAX_YAW_DEG + 0.01f && velocityX > 0f) velocityX = 0f
                    if (v0.yawDeg >= PANORAMA_180_MAX_YAW_DEG - 0.01f && velocityX < 0f) velocityX = 0f
                }
                if (v0.pitchDeg <= -PANORAMA_MAX_PITCH_DEG + 0.01f && velocityY < 0f) velocityY = 0f
                if (v0.pitchDeg >= PANORAMA_MAX_PITCH_DEG - 0.01f && velocityY > 0f) velocityY = 0f
            } else {
                if (v0.maxPanXPx <= 0.0001f) velocityX = 0f
                if (v0.maxPanYPx <= 0.0001f) velocityY = 0f
                if (v0.panXPx >= v0.maxPanXPx - 0.01f && velocityX > 0f) velocityX = 0f
                if (v0.panXPx <= -v0.maxPanXPx + 0.01f && velocityX < 0f) velocityX = 0f
                if (v0.panYPx >= v0.maxPanYPx - 0.01f && velocityY > 0f) velocityY = 0f
                if (v0.panYPx <= -v0.maxPanYPx + 0.01f && velocityY < 0f) velocityY = 0f
            }
            val speed = sqrt(velocityX * velocityX + velocityY * velocityY)
            if (!speed.isFinite() || speed < MIN_FLING_VELOCITY_PX_PER_SEC) {
                velocityX = 0f
                velocityY = 0f
            }
            val flinging = velocityX != 0f || velocityY != 0f
            updated = v0.copy(
                isPinching = false,
                isInertiaActive = flinging,
                activePointerCount = 0,
                velocityXPxPerSec = velocityX,
                velocityYPxPerSec = velocityY,
            )
        }
        return commit(prev.copy(viewport = clampViewport(updated)))
    }

    /** Cancels all active pointers, pinches and inertia. */
    fun cancelGestures(): SpatialPhotoGalleryState {
        resetGestureTracking()
        val prev = current
        val v = prev.viewport
        val updated = v.copy(
            velocityXPxPerSec = 0f,
            velocityYPxPerSec = 0f,
            isInertiaActive = false,
            isPinching = false,
            activePointerCount = 0,
        )
        return commit(prev.copy(viewport = clampViewport(updated)))
    }

    // ── Inertia integration ─────────────────────────────────────────────────

    private fun advanceInertiaInternal(
        state: SpatialPhotoGalleryState,
        dt: Float,
    ): SpatialPhotoGalleryState {
        val v = state.viewport
        if (!v.isInertiaActive) return state
        val vx = v.velocityXPxPerSec
        val vy = v.velocityYPxPerSec
        val speed = sqrt(vx * vx + vy * vy)
        if (!speed.isFinite() || speed <= 0f) {
            return state.copy(
                viewport = v.copy(velocityXPxPerSec = 0f, velocityYPxPerSec = 0f, isInertiaActive = false),
            )
        }
        val decay = exp((-INERTIA_FRICTION_PER_SECOND * dt).toDouble()).toFloat()
        val nextVx = vx * decay
        val nextVy = vy * decay
        val avgVx = (vx + nextVx) * 0.5f
        val avgVy = (vy + nextVy) * 0.5f

        val raw: PhotoViewportState
        val deltaX: Float
        val deltaY: Float
        if (v.isPanorama) {
            val zoom = v.zoom.coerceAtLeast(0.0001f)
            val degPerPxX = PANORAMA_BASE_FOV_X_DEG / v.viewportWidthPx.coerceAtLeast(1f) / zoom
            val degPerPxY = PANORAMA_BASE_FOV_Y_DEG / v.viewportHeightPx.coerceAtLeast(1f) / zoom
            val deltaYaw = -avgVx * degPerPxX * dt
            val deltaPitch = avgVy * degPerPxY * dt
            deltaX = deltaYaw
            deltaY = deltaPitch
            raw = v.copy(
                yawDeg = v.yawDeg + deltaYaw,
                pitchDeg = v.pitchDeg + deltaPitch,
                velocityXPxPerSec = nextVx,
                velocityYPxPerSec = nextVy,
            )
        } else {
            val panDeltaX = avgVx * dt
            val panDeltaY = avgVy * dt
            deltaX = panDeltaX
            deltaY = panDeltaY
            raw = v.copy(
                panXPx = v.panXPx + panDeltaX,
                panYPx = v.panYPx + panDeltaY,
                velocityXPxPerSec = nextVx,
                velocityYPxPerSec = nextVy,
            )
        }

        val clamped = clampViewport(raw)
        val hitX: Boolean
        val hitY: Boolean
        if (clamped.isPanorama) {
            val pitchHit = (clamped.pitchDeg <= -PANORAMA_MAX_PITCH_DEG + 0.001f && deltaY < 0f) ||
                (clamped.pitchDeg >= PANORAMA_MAX_PITCH_DEG - 0.001f && deltaY > 0f)
            val yawHit = clamped.panoramaKind != PhotoKind.PANORAMA_360 &&
                ((clamped.yawDeg <= -PANORAMA_180_MAX_YAW_DEG + 0.001f && deltaX < 0f) ||
                    (clamped.yawDeg >= PANORAMA_180_MAX_YAW_DEG - 0.001f && deltaX > 0f))
            hitX = yawHit
            hitY = pitchHit
        } else {
            hitX = clamped.maxPanXPx <= 0.0001f ||
                (deltaX > 0f && clamped.panXPx >= clamped.maxPanXPx - 0.01f) ||
                (deltaX < 0f && clamped.panXPx <= -clamped.maxPanXPx + 0.01f)
            hitY = clamped.maxPanYPx <= 0.0001f ||
                (deltaY > 0f && clamped.panYPx >= clamped.maxPanYPx - 0.01f) ||
                (deltaY < 0f && clamped.panYPx <= -clamped.maxPanYPx + 0.01f)
        }

        var outVx = if (hitX) 0f else nextVx
        var outVy = if (hitY) 0f else nextVy
        val remainingSpeed = sqrt(outVx * outVx + outVy * outVy)
        if (!remainingSpeed.isFinite() || remainingSpeed < INERTIA_STOP_VELOCITY_PX_PER_SEC) {
            outVx = 0f
            outVy = 0f
        }
        val stillMoving = outVx != 0f || outVy != 0f
        val finalViewport = clamped.copy(
            velocityXPxPerSec = outVx,
            velocityYPxPerSec = outVy,
            isInertiaActive = stillMoving,
        )
        return state.copy(viewport = finalViewport)
    }

    // ── Internal builders ───────────────────────────────────────────────────

    private fun sanitizePhotos(photos: List<GalleryPhoto>): List<GalleryPhoto> =
        photos.filter { it.id.isNotBlank() }.distinctBy { it.id }

    private fun visiblePhotos(
        photos: List<GalleryPhoto>,
        favorites: Set<String>,
        favoritesOnly: Boolean,
    ): List<GalleryPhoto> = if (favoritesOnly) photos.filter { it.id in favorites } else photos

    private fun buildWall(visible: List<GalleryPhoto>, kind: PhotoKind): GalleryWallPose {
        val generated = CurvedGalleryWallPoseGenerator.generate(
            config = wallConfig,
            kind = kind,
            photoIds = visible.map { it.id },
        )
        return if (visible.isEmpty()) {
            generated.copy(panels = emptyList(), arcLengthMeters = 0f, totalPanelWidthMeters = 0f)
        } else {
            generated
        }
    }

    private fun defaultViewport(): PhotoViewportState = PhotoViewportState(
        viewportWidthPx = DEFAULT_VIEWPORT_WIDTH_PX,
        viewportHeightPx = DEFAULT_VIEWPORT_HEIGHT_PX,
        contentWidthPx = DEFAULT_VIEWPORT_WIDTH_PX,
        contentHeightPx = DEFAULT_VIEWPORT_HEIGHT_PX,
        minZoom = MIN_ZOOM,
        maxZoom = MAX_ZOOM,
        zoom = MIN_ZOOM,
    )

    private fun viewportForPhoto(
        base: PhotoViewportState,
        photo: GalleryPhoto?,
    ): PhotoViewportState {
        val viewportWidth = coerceFinite(base.viewportWidthPx, 1f, MAX_VIEWPORT_PX, DEFAULT_VIEWPORT_WIDTH_PX)
        val viewportHeight = coerceFinite(base.viewportHeightPx, 1f, MAX_VIEWPORT_PX, DEFAULT_VIEWPORT_HEIGHT_PX)
        val contentWidth = photo?.pixelWidth?.takeIf { it > 0 }?.toFloat() ?: viewportWidth
        val contentHeight = photo?.pixelHeight?.takeIf { it > 0 }?.toFloat() ?: viewportHeight
        val maxZoom = if (base.maxZoom.isFinite() && base.maxZoom >= MIN_ZOOM) base.maxZoom else MAX_ZOOM
        return clampViewport(
            PhotoViewportState(
                viewportWidthPx = viewportWidth,
                viewportHeightPx = viewportHeight,
                contentWidthPx = contentWidth,
                contentHeightPx = contentHeight,
                minZoom = MIN_ZOOM,
                maxZoom = maxZoom,
                zoom = MIN_ZOOM,
                panXPx = 0f,
                panYPx = 0f,
                velocityXPxPerSec = 0f,
                velocityYPxPerSec = 0f,
                yawDeg = 0f,
                pitchDeg = 0f,
                panoramaKind = photo?.kind?.takeIf { it.isPanoramic },
                isPinching = false,
                isInertiaActive = false,
                activePointerCount = 0,
            ),
        )
    }

    private fun clampViewport(view: PhotoViewportState): PhotoViewportState {
        val minZoom = if (view.minZoom.isFinite() && view.minZoom > 0f) view.minZoom else MIN_ZOOM
        val maxZoom = if (view.maxZoom.isFinite() && view.maxZoom >= minZoom) view.maxZoom else max(minZoom, MAX_ZOOM)
        val zoom = coerceFinite(view.zoom, minZoom, maxZoom, minZoom)
        val scaled = view.copy(minZoom = minZoom, maxZoom = maxZoom, zoom = zoom)

        val panX: Float
        val panY: Float
        val yaw: Float
        val pitch: Float
        if (scaled.isPanorama) {
            panX = 0f
            panY = 0f
            yaw = when (scaled.panoramaKind) {
                PhotoKind.PANORAMA_360 -> wrapDegrees(view.yawDeg)
                else -> coerceFinite(view.yawDeg, -PANORAMA_180_MAX_YAW_DEG, PANORAMA_180_MAX_YAW_DEG, 0f)
            }
            pitch = coerceFinite(
                view.pitchDeg,
                -PANORAMA_MAX_PITCH_DEG,
                PANORAMA_MAX_PITCH_DEG,
                0f,
            )
        } else {
            panX = coerceFinite(view.panXPx, -scaled.maxPanXPx, scaled.maxPanXPx, 0f)
            panY = coerceFinite(view.panYPx, -scaled.maxPanYPx, scaled.maxPanYPx, 0f)
            yaw = 0f
            pitch = 0f
        }
        return scaled.copy(
            panXPx = panX,
            panYPx = panY,
            yawDeg = yaw,
            pitchDeg = pitch,
            velocityXPxPerSec = if (view.velocityXPxPerSec.isFinite()) view.velocityXPxPerSec else 0f,
            velocityYPxPerSec = if (view.velocityYPxPerSec.isFinite()) view.velocityYPxPerSec else 0f,
        )
    }

    private fun settledAmbientFor(photo: GalleryPhoto?): AmbientCrossfadeState =
        AmbientCrossfadeState.settled(
            colorArgb = photo?.ambientColorArgb ?: EMPTY_AMBIENT_COLOR,
            intensity = photo?.let { AmbientCrossfadeState.sanitizeIntensity(it.ambientIntensity) } ?: 0f,
        )

    /**
     * Produces the next state when the selected id changes or the slideshow
     * timer is reset, synchronizing viewport, wall, timeline, ambient and
     * slideshow timer in one place.
     */
    private fun applySelection(
        state: SpatialPhotoGalleryState,
        targetId: String?,
        resetTimer: Boolean,
        scrub: TimelineScrub?,
        locationQuery: GeoLocation?,
        locationDistanceMeters: Float?,
    ): SpatialPhotoGalleryState {
        val visible = state.visiblePhotos
        val selected = visible.firstOrNull { it.id == targetId }
        val selectedId = selected?.id
        val selectionChanged = selectedId != state.selectedPhotoId

        val nextTimeline = buildTimeline(
            visible = visible,
            selectedId = selectedId,
            scrub = scrub,
            locationQuery = locationQuery,
            locationDistanceMeters = locationDistanceMeters,
        )
        var next = state.copy(
            selectedPhotoId = selectedId,
            selectedIndex = if (selected != null) visible.indexOf(selected) else -1,
            wall = buildWall(visible, selected?.kind ?: PhotoKind.STANDARD_2D),
            viewport = if (selectionChanged) viewportForPhoto(state.viewport, selected) else state.viewport,
            timeline = nextTimeline,
        )

        val targetColor = selected?.ambientColorArgb ?: EMPTY_AMBIENT_COLOR
        val targetIntensity = selected?.let { AmbientCrossfadeState.sanitizeIntensity(it.ambientIntensity) } ?: 0f

        if (selectionChanged) {
            resetGestureTracking()
            next = next.copy(
                slideshow = state.slideshow.copy(
                    elapsedSeconds = 0f,
                    transitionProgress = 0f,
                    isPlaying = state.slideshow.isPlaying && visible.size >= 2,
                ),
                ambient = AmbientCrossfadeState.at(
                    fromColorArgb = state.ambient.currentColorArgb,
                    fromIntensity = state.ambient.currentIntensity,
                    toColorArgb = targetColor,
                    toIntensity = targetIntensity,
                    progress = 0f,
                ),
            )
        } else if (resetTimer) {
            next = next.copy(
                slideshow = state.slideshow.copy(
                    elapsedSeconds = 0f,
                    transitionProgress = 0f,
                    isPlaying = state.slideshow.isPlaying && visible.size >= 2,
                ),
                ambient = AmbientCrossfadeState.at(
                    fromColorArgb = state.ambient.currentColorArgb,
                    fromIntensity = state.ambient.currentIntensity,
                    toColorArgb = targetColor,
                    toIntensity = targetIntensity,
                    progress = 0f,
                ),
            )
        }
        return next
    }

    private fun reconcileLibrary(
        prev: SpatialPhotoGalleryState,
        photos: List<GalleryPhoto>,
        favorites: Set<String>,
        favoritesOnly: Boolean,
    ): SpatialPhotoGalleryState {
        val visible = visiblePhotos(photos, favorites, favoritesOnly)
        val base = prev.copy(photos = photos, favorites = favorites, favoritesOnly = favoritesOnly)
        val selectedStillVisible = prev.selectedPhotoId != null && visible.any { it.id == prev.selectedPhotoId }
        if (!selectedStillVisible) {
            val nextSelectedId = if (visible.isEmpty()) {
                null
            } else {
                val fallbackIndex = prev.selectedIndex.coerceIn(0, visible.lastIndex)
                visible[fallbackIndex].id
            }
            return applySelection(
                state = base,
                targetId = nextSelectedId,
                resetTimer = true,
                scrub = null,
                locationQuery = null,
                locationDistanceMeters = null,
            )
        }
        val selected = visible.firstOrNull { it.id == prev.selectedPhotoId }
        val preserveScrub = prev.timeline.hasDateRange
        val scrub = if (preserveScrub) {
            TimelineScrub(prev.timeline.scrubProgress, prev.timeline.scrubTargetMillis)
        } else {
            null
        }
        val timeline = buildTimeline(
            visible = visible,
            selectedId = selected?.id,
            scrub = scrub,
            locationQuery = prev.timeline.locationQuery,
            locationDistanceMeters = prev.timeline.locationDistanceMeters,
        )
        val slideshow = if (visible.size < 2 && prev.slideshow.isPlaying) {
            prev.slideshow.copy(isPlaying = false, elapsedSeconds = 0f, transitionProgress = 0f)
        } else {
            prev.slideshow
        }
        return base.copy(
            selectedIndex = visible.indexOfFirst { it.id == selected?.id },
            wall = buildWall(visible, selected?.kind ?: PhotoKind.STANDARD_2D),
            timeline = timeline,
            slideshow = slideshow,
        )
    }

    private fun buildTimeline(
        visible: List<GalleryPhoto>,
        selectedId: String?,
        scrub: TimelineScrub?,
        locationQuery: GeoLocation?,
        locationDistanceMeters: Float?,
    ): PhotoTimelineState {
        val sorted = visible.sortedWith(
            compareBy<GalleryPhoto> { it.exif.takenAtMillis ?: Long.MAX_VALUE }.thenBy { it.id },
        )
        val entries = sorted.map { photo ->
            val date = photo.exif.takenAtMillis
            TimelineEntry(
                photoId = photo.id,
                takenAtMillis = date,
                location = photo.exif.location?.takeIf { it.isValid },
                monthKey = date?.let { monthKeyOf(it) },
            )
        }
        val datedEntries = entries.filter { it.takenAtMillis != null }
        val startMillis = datedEntries.firstOrNull()?.takenAtMillis
        val endMillis = datedEntries.lastOrNull()?.takenAtMillis

        val buckets = datedEntries
            .groupBy { monthKeyOf(it.takenAtMillis ?: 0L) }
            .map { (monthKey, monthEntries) ->
                val yearMonth = YearMonth.parse(monthKey)
                val monthStart = yearMonth.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                val monthEnd = yearMonth.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC)
                    .toInstant().toEpochMilli()
                val locations = monthEntries.mapNotNull { it.location }
                PhotoTimelineBucket(
                    monthKey = monthKey,
                    label = monthLabel(yearMonth),
                    startMillis = monthStart,
                    endMillisExclusive = monthEnd,
                    photoIds = monthEntries.map { it.photoId },
                    centerLatitude = if (locations.isNotEmpty()) locations.map { it.latitude }.average() else null,
                    centerLongitude = if (locations.isNotEmpty()) locations.map { it.longitude }.average() else null,
                )
            }

        val selectedPhoto = visible.firstOrNull { it.id == selectedId }
        val selectedDate = selectedPhoto?.exif?.takenAtMillis
        val snappedProgress = progressForDate(selectedDate, startMillis, endMillis)
        val progress = when {
            startMillis == null || endMillis == null -> 0f
            scrub != null -> scrub.progress.coerceIn(0f, 1f)
            else -> snappedProgress
        }
        val rawTarget = if (scrub != null) scrub.targetMillis else selectedDate
        val targetMillis = if (rawTarget != null && startMillis != null && endMillis != null) {
            rawTarget.coerceIn(startMillis, endMillis)
        } else {
            rawTarget
        }
        val query = if (scrub != null) locationQuery?.takeIf { it.isValid } else null
        val distance = if (query != null) locationDistanceMeters?.takeIf { it.isFinite() && it >= 0f } else null

        return PhotoTimelineState(
            entries = entries,
            buckets = buckets,
            startMillis = startMillis,
            endMillis = endMillis,
            scrubProgress = progress,
            scrubTargetMillis = targetMillis,
            selectedPhotoId = selectedId,
            selectedDateMillis = selectedDate,
            selectedMonthKey = selectedDate?.let { monthKeyOf(it) },
            selectedLocation = selectedPhoto?.exif?.location?.takeIf { it.isValid },
            locationQuery = query,
            locationDistanceMeters = distance,
        )
    }

    private fun dateRangeOf(visible: List<GalleryPhoto>): DateRange? {
        val dates = visible.mapNotNull { it.exif.takenAtMillis }
        if (dates.isEmpty()) return null
        return DateRange(dates.min(), dates.max())
    }

    private fun progressForDate(dateMillis: Long?, startMillis: Long?, endMillis: Long?): Float {
        if (dateMillis == null || startMillis == null || endMillis == null || endMillis <= startMillis) {
            return 0f
        }
        return ((dateMillis - startMillis).toDouble() / (endMillis - startMillis).toDouble())
            .toFloat().coerceIn(0f, 1f)
    }

    // ── Gesture helpers ─────────────────────────────────────────────────────

    private fun capturePinchBaseline(viewport: PhotoViewportState) {
        val ids = activePointers.keys.take(2)
        if (ids.size < 2) {
            pinchBaseline = null
            return
        }
        val a = activePointers[ids[0]] ?: run {
            pinchBaseline = null
            return
        }
        val b = activePointers[ids[1]] ?: run {
            pinchBaseline = null
            return
        }
        pinchBaseline = PinchBaseline(
            pointerA = ids[0],
            pointerB = ids[1],
            distance = distanceBetween(a, b),
            midpointX = (a.x + b.x) / 2f,
            midpointY = (a.y + b.y) / 2f,
            zoom = viewport.zoom,
            panXPx = viewport.panXPx,
            panYPx = viewport.panYPx,
            yawDeg = viewport.yawDeg,
            pitchDeg = viewport.pitchDeg,
        )
    }

    private fun resetGestureTracking() {
        activePointers.clear()
        pinchBaseline = null
        dragPointerId = null
        lastPointerX = 0f
        lastPointerY = 0f
        lastSampleTimestampMillis = 0L
        lastMoveTimestampMillis = 0L
    }

    private fun distanceBetween(a: ViewportPointer, b: ViewportPointer): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return sqrt(dx * dx + dy * dy)
    }

    // ── Small utilities ─────────────────────────────────────────────────────

    private data class PinchBaseline(
        val pointerA: Int,
        val pointerB: Int,
        val distance: Float,
        val midpointX: Float,
        val midpointY: Float,
        val zoom: Float,
        val panXPx: Float,
        val panYPx: Float,
        val yawDeg: Float,
        val pitchDeg: Float,
    )

    private data class TimelineScrub(
        val progress: Float,
        val targetMillis: Long?,
    )

    private data class DateRange(
        val startMillis: Long,
        val endMillis: Long,
    )

    companion object {
        const val DEFAULT_VIEWPORT_WIDTH_PX = 1920f
        const val DEFAULT_VIEWPORT_HEIGHT_PX = 1080f
        const val MAX_VIEWPORT_PX = 16_384f
        const val MIN_ZOOM = 1f
        const val MAX_ZOOM = 8f

        const val DEFAULT_SLIDESHOW_INTERVAL_SECONDS = 5f
        const val MIN_SLIDESHOW_INTERVAL_SECONDS = 1f
        const val MAX_SLIDESHOW_INTERVAL_SECONDS = 120f
        const val DEFAULT_SLIDESHOW_TRANSITION_SECONDS = 1.25f
        const val DEFAULT_AMBIENT_TRANSITION_SECONDS = 0.9f
        const val MIN_AMBIENT_TRANSITION_SECONDS = 0.05f
        const val MAX_AMBIENT_TRANSITION_SECONDS = 10f

        const val MIN_FLING_VELOCITY_PX_PER_SEC = 120f
        const val FLING_STALE_TIMEOUT_MILLIS = 120L
        const val INERTIA_FRICTION_PER_SECOND = 4.5f
        const val INERTIA_STOP_VELOCITY_PX_PER_SEC = 24f

        const val PANORAMA_MAX_PITCH_DEG = 85f
        const val PANORAMA_180_MAX_YAW_DEG = 90f
        const val PANORAMA_BASE_FOV_X_DEG = 90f
        const val PANORAMA_BASE_FOV_Y_DEG = 60f
        const val MIN_PINCH_DISTANCE_PX = 1f
        private const val EMPTY_AMBIENT_COLOR = 0xFF0A0A0F.toInt()

        private fun sanitizeIntervalSeconds(seconds: Float): Float =
            if (seconds.isFinite()) {
                seconds.coerceIn(MIN_SLIDESHOW_INTERVAL_SECONDS, MAX_SLIDESHOW_INTERVAL_SECONDS)
            } else {
                DEFAULT_SLIDESHOW_INTERVAL_SECONDS
            }

        private fun sanitizeTransitionSeconds(seconds: Float, intervalSeconds: Float): Float {
            val fallback = min(DEFAULT_SLIDESHOW_TRANSITION_SECONDS, intervalSeconds)
            return if (seconds.isFinite()) seconds.coerceIn(0f, intervalSeconds) else fallback
        }

        private fun sanitizeAmbientDuration(seconds: Float): Float =
            if (seconds.isFinite()) {
                seconds.coerceIn(MIN_AMBIENT_TRANSITION_SECONDS, MAX_AMBIENT_TRANSITION_SECONDS)
            } else {
                DEFAULT_AMBIENT_TRANSITION_SECONDS
            }

        private fun coerceFinite(value: Float, minimum: Float, maximum: Float, fallback: Float): Float =
            if (value.isFinite()) value.coerceIn(minimum, maximum) else fallback

        private fun wrapDegrees(degrees: Float): Float {
            if (!degrees.isFinite()) return 0f
            val wrapped = ((degrees + 180f) % 360f + 360f) % 360f - 180f
            return if (wrapped == -0f) 0f else wrapped
        }

        private fun saturatingAdd(current: Int, delta: Long): Int {
            if (delta <= 0L) return current
            val headroom = Int.MAX_VALUE.toLong() - current.toLong()
            return if (delta > headroom) Int.MAX_VALUE else (current.toLong() + delta).toInt()
        }

        private fun monthKeyOf(millis: Long): String =
            YearMonth.from(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC)).toString()

        private fun monthLabel(yearMonth: YearMonth): String =
            "${yearMonth.month.getDisplayName(TextStyle.SHORT, Locale.US)} ${yearMonth.year}"
    }
}
