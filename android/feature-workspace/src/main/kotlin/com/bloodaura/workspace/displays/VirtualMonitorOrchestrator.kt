package com.bloodaura.workspace.displays

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.atan
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * Supported virtual monitor resolutions for the XREAL Aura workspace.
 *
 * Each preset carries a native pixel grid and the widest ergonomic angular
 * width it may occupy on Aura's 61.4° × 40.7° FOV (32 PPD per eye). The
 * orchestrator derives density and physical width from these values so text
 * always stays legible instead of shrinking into unreadable sub-pixel glyphs.
 */
enum class MonitorResolutionPreset(
    val displayName: String,
    val widthPx: Int,
    val heightPx: Int,
    val aspectLabel: String,
    val defaultRefreshHz: Int,
    /** Largest angular width this form factor can take while staying comfortable. */
    val maxAngularWidthDeg: Float,
    /** Default curvature (arc sweep in degrees) for a panoramic presentation. */
    val defaultCurveDeg: Float,
) {
    FHD_1080P(
        displayName = "FHD 1080p",
        widthPx = 1920,
        heightPx = 1080,
        aspectLabel = "16:9",
        defaultRefreshHz = 90,
        maxAngularWidthDeg = 54f,
        defaultCurveDeg = 12f,
    ),
    QHD_1440P(
        displayName = "QHD 1440p",
        widthPx = 2560,
        heightPx = 1440,
        aspectLabel = "16:9",
        defaultRefreshHz = 90,
        maxAngularWidthDeg = 54f,
        defaultCurveDeg = 16f,
    ),
    UHD_4K(
        displayName = "UHD 4K",
        widthPx = 3840,
        heightPx = 2160,
        aspectLabel = "16:9",
        defaultRefreshHz = 72,
        maxAngularWidthDeg = 54f,
        defaultCurveDeg = 18f,
    ),
    ULTRAWIDE_21_9(
        displayName = "Ultrawide 21:9",
        widthPx = 3440,
        heightPx = 1440,
        aspectLabel = "21:9",
        defaultRefreshHz = 90,
        maxAngularWidthDeg = 70f,
        defaultCurveDeg = 30f,
    ),
    SUPERWIDE_32_9(
        displayName = "Superwide 32:9",
        widthPx = 5120,
        heightPx = 1440,
        aspectLabel = "32:9",
        defaultRefreshHz = 72,
        maxAngularWidthDeg = 90f,
        defaultCurveDeg = 42f,
    ),
    PORTRAIT_CODING(
        displayName = "Portrait Coding",
        widthPx = 1440,
        heightPx = 2560,
        aspectLabel = "9:16",
        defaultRefreshHz = 90,
        maxAngularWidthDeg = 34f,
        defaultCurveDeg = 8f,
    ),
    ;

    val aspectRatio: Float get() = widthPx.toFloat() / heightPx.toFloat()

    val pixelCount: Long get() = widthPx.toLong() * heightPx.toLong()
}

/**
 * Full description of one virtual monitor in the user's spatial workspace.
 *
 * [densityDpi] and [physicalWidthMeters] are computed by the orchestrator for
 * the current angular size (or supplied explicitly for custom panels).
 */
data class VirtualMonitorSpec(
    val id: String,
    val label: String,
    val widthPx: Int,
    val heightPx: Int,
    val densityDpi: Int,
    val refreshHz: Int,
    val physicalWidthMeters: Float,
    val distanceMeters: Float,
    val curveDeg: Float,
    val yawDeg: Float,
    val primary: Boolean = false,
) {
    val aspectRatio: Float
        get() = widthPx.toFloat() / heightPx.toFloat().coerceAtLeast(0.01f)

    /** Physical panel height in meters derived from width and pixel aspect. */
    val heightMeters: Float
        get() = physicalWidthMeters / aspectRatio.coerceAtLeast(0.01f)

    val pixelCount: Long
        get() = widthPx.toLong().coerceAtLeast(0) * heightPx.toLong().coerceAtLeast(0)

    /** Horizontal angular span subtended by the panel at its [distanceMeters]. */
    val angularWidthDeg: Float
        get() = VirtualMonitorOrchestrator.screenAngularWidthDeg(physicalWidthMeters, distanceMeters)

    /** Vertical angular span subtended by the panel at its [distanceMeters]. */
    val angularHeightDeg: Float
        get() = VirtualMonitorOrchestrator.screenAngularHeightDeg(heightMeters, distanceMeters)

    val isPortrait: Boolean get() = heightPx > widthPx

    /**
     * Radius of the curved-screen cylinder in meters, or 0 for a flat panel.
     * The panel width is treated as arc length across [curveDeg].
     */
    val curvatureRadiusMeters: Float
        get() {
            val radians = Math.toRadians(curveDeg.coerceAtLeast(0f).toDouble()).toFloat()
            return if (radians <= 0.0005f || physicalWidthMeters <= 0f) 0f else physicalWidthMeters / radians
        }
}

/** A monitor with its final yaw placement in the seamless panoramic arc. */
data class ArrangedMonitor(
    val spec: VirtualMonitorSpec,
    val angularWidthDeg: Float,
    val angularHeightDeg: Float,
    val centerYawDeg: Float,
    val leftEdgeYawDeg: Float,
    val rightEdgeYawDeg: Float,
) {
    val id: String get() = spec.id
    val yawDeg: Float get() = centerYawDeg
    val fitsWithinComfortCone: Boolean
        get() = kotlin.math.abs(centerYawDeg) <= AuraHardwareProfile.COMFORT_CONE_H_DEG / 2f &&
            angularHeightDeg <= AuraHardwareProfile.COMFORT_CONE_V_DEG
}

/** Pixel-fill report for the Snapdragon Reality Elite display pipeline. */
data class BandwidthReport(
    val totalPixels: Long,
    val totalPixelsPerSecond: Long,
    val budgetPixelsPerSecond: Long,
    val utilization: Float,
    val withinBudget: Boolean,
    val warpOverheadFactor: Float = VirtualMonitorOrchestrator.CURVATURE_WARP_OVERHEAD,
) {
    val remainingPixelsPerSecond: Long
        get() = (budgetPixelsPerSecond - totalPixelsPerSecond).coerceAtLeast(0L)
}

enum class MonitorViolation {
    TOO_MANY_MONITORS,
    DUPLICATE_MONITOR_ID,
    INVALID_MONITOR_ID,
    INVALID_RESOLUTION,
    INVALID_DENSITY_DPI,
    INVALID_DISTANCE,
    INVALID_PHYSICAL_WIDTH,
    INVALID_CURVATURE,
    UNSUPPORTED_REFRESH_RATE,
    BANDWIDTH_BUDGET_EXCEEDED,
}

data class MonitorValidationResult(
    val valid: Boolean,
    val violations: List<MonitorViolation>,
    val bandwidth: BandwidthReport,
)

/** Outcome of adding/updating a monitor in [VirtualMonitorOrchestrator]. */
data class MonitorMutationResult(
    val accepted: Boolean,
    val monitor: VirtualMonitorSpec?,
    val validation: MonitorValidationResult,
) {
    val violations: List<MonitorViolation> get() = validation.violations
}

data class MonitorOrchestratorState(
    /** Canonical specs (unscaled) in left-to-right spatial order. */
    val monitors: List<VirtualMonitorSpec> = emptyList(),
    /** Final arranged monitors with seam-locked yaw positions. */
    val arrangedMonitors: List<ArrangedMonitor> = emptyList(),
    val focusedMonitorId: String? = null,
    val primaryMonitorId: String? = null,
    val validation: MonitorValidationResult,
) {
    val focusedMonitor: ArrangedMonitor?
        get() = arrangedMonitors.firstOrNull { it.spec.id == focusedMonitorId }

    val primaryMonitor: ArrangedMonitor?
        get() = arrangedMonitors.firstOrNull { it.spec.id == primaryMonitorId }

    val totalAngularArcDeg: Float
        get() = if (arrangedMonitors.isEmpty()) 0f else {
            arrangedMonitors.maxOf { it.rightEdgeYawDeg } - arrangedMonitors.minOf { it.leftEdgeYawDeg }
        }
}

/**
 * Multi-monitor virtual display orchestrator for XREAL Aura.
 *
 * Responsibilities:
 *  - Convert resolution presets into readable Android densities at Aura's
 *    32 PPD / 70° diagonal FOV (text occupies at least 0.5° of visual angle).
 *  - Arrange 1–5 monitors into a contiguous curved panorama (≤ 180° total)
 *    with exactly matching seam angles — no bezel gaps or overlaps.
 *  - Track focus and primary monitors, recentering the panorama on whichever
 *    monitor is promoted to primary.
 *  - Reject configurations that exceed Snapdragon Reality Elite pixel-fill
 *    bandwidth (including curved-surface warp/compositing overhead).
 */
class VirtualMonitorOrchestrator(
    private val maxMonitors: Int = MAX_MONITORS,
    private val maxPanoramaArcDeg: Float = MAX_PANORAMA_ARC_DEG,
    private val pixelBudgetPerSecond: Long = SNAPDRAGON_REALITY_ELITE_PIXEL_BUDGET,
) {
    private var idCounter: Int = 0

    private val _state = MutableStateFlow(
        MonitorOrchestratorState(
            validation = validate(emptyList()),
        ),
    )
    val state: StateFlow<MonitorOrchestratorState> = _state.asStateFlow()

    val monitors: List<VirtualMonitorSpec> get() = _state.value.monitors
    val arrangedMonitors: List<ArrangedMonitor> get() = _state.value.arrangedMonitors
    val focusedMonitor: ArrangedMonitor? get() = _state.value.focusedMonitor
    val primaryMonitor: ArrangedMonitor? get() = _state.value.primaryMonitor

    // ── Optimal density & angular sizing ───────────────────────────────────

    /**
     * Android density that keeps 14 sp reference text at least
     * [MIN_TEXT_ANGULAR_DEG] tall for a panel of [widthPx] spanning
     * [angularWidthDeg]. Scales linearly with the panel's pixels-per-degree,
     * so dense 4K panels automatically get higher dpi instead of tiny text.
     */
    fun optimalDensityDpi(widthPx: Int, angularWidthDeg: Float): Int =
        optimalDensityDpiFor(widthPx, angularWidthDeg)

    /**
     * Largest comfortable angular width for [preset], bounded by its form
     * factor AND by Aura's 40.7° vertical FOV for non-32:9 panels.
     */
    fun maxAngularWidthDeg(preset: MonitorResolutionPreset): Float = maxAngularWidthFor(preset)

    /**
     * Crisp angular width at 32 PPD (1 virtual pixel ≈ 1 Aura pixel),
     * capped at the comfortable/FOV limit for the preset's aspect ratio.
     */
    fun optimalAngularWidthDeg(preset: MonitorResolutionPreset): Float =
        optimalAngularWidthFor(preset)

    /** Physical width in meters to subtend [angularWidthDeg] at [distanceMeters]. */
    fun physicalWidthMetersFor(angularWidthDeg: Float, distanceMeters: Float): Float =
        AuraHardwareProfile.widthForDegrees(
            angularWidthDeg.coerceAtLeast(0.01f),
            distanceMeters.coerceIn(AuraHardwareProfile.MIN_RADIUS_METERS, AuraHardwareProfile.MAX_RADIUS_METERS),
        ).coerceIn(AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS, AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS)

    /** Angular height of [textSp] scaled text rendered on [spec]. */
    fun textAngularHeightDeg(spec: VirtualMonitorSpec, textSp: Float = REFERENCE_TEXT_SP): Float {
        val angular = screenAngularWidthDeg(spec.physicalWidthMeters, spec.distanceMeters)
        if (angular <= 0f) return 0f
        val pixelsPerDegree = spec.widthPx.toFloat() / angular
        if (pixelsPerDegree <= 0f) return 0f
        val textPx = textSp * spec.densityDpi / 160f
        return textPx / pixelsPerDegree
    }

    /** True when reference text on [spec] is at least 0.5° tall. */
    fun isTextReadable(spec: VirtualMonitorSpec, textSp: Float = REFERENCE_TEXT_SP): Boolean =
        textAngularHeightDeg(spec, textSp) >= MIN_TEXT_ANGULAR_DEG - READABILITY_EPSILON_DEG

    /** Builds a monitor spec with optimal angular width, physical size and density. */
    fun createMonitor(
        preset: MonitorResolutionPreset,
        id: String,
        label: String = preset.displayName,
        distanceMeters: Float = DEFAULT_DISTANCE_METERS,
        refreshHz: Int = preset.defaultRefreshHz,
        curveDeg: Float = preset.defaultCurveDeg,
        primary: Boolean = false,
        densityDpi: Int? = null,
    ): VirtualMonitorSpec {
        val safeDistance = clampDistance(distanceMeters)
        val targetAngular = optimalAngularWidthFor(preset)
        val physicalWidth = physicalWidthMetersFor(targetAngular, safeDistance)
        val actualAngular = screenAngularWidthDeg(physicalWidth, safeDistance)
        val resolvedDpi = (densityDpi ?: optimalDensityDpiFor(preset.widthPx, actualAngular))
            .coerceIn(MIN_DENSITY_DPI, MAX_DENSITY_DPI)
        return VirtualMonitorSpec(
            id = id,
            label = label,
            widthPx = preset.widthPx,
            heightPx = preset.heightPx,
            densityDpi = resolvedDpi,
            refreshHz = refreshHz,
            physicalWidthMeters = physicalWidth,
            distanceMeters = safeDistance,
            curveDeg = clampCurve(curveDeg),
            yawDeg = 0f,
            primary = primary,
        )
    }

    // ── Seamless panorama arrangement ──────────────────────────────────────

    /**
     * Arranges [specs] left-to-right into one continuous panoramic arc.
     *
     * The primary monitor is centered at yaw 0°; neighbors are chained so that
     * every `rightEdgeYawDeg(i) == leftEdgeYawDeg(i + 1)` exactly. If the total
     * arc exceeds [maxPanoramaArcDeg], all monitors are proportionally scaled
     * down and their densities recomputed so text stays readable.
     */
    fun arrangeMonitors(specs: List<VirtualMonitorSpec>): List<ArrangedMonitor> {
        if (specs.isEmpty()) return emptyList()
        val limited = if (specs.size > maxMonitors) specs.take(maxMonitors) else specs
        val baseWidths = limited.map { spec ->
            screenAngularWidthDeg(spec.physicalWidthMeters, spec.distanceMeters).coerceAtLeast(MIN_ANGULAR_DEG)
        }
        val totalArc = baseWidths.sum()
        val scale = if (totalArc > maxPanoramaArcDeg && totalArc > 0f) {
            maxPanoramaArcDeg / totalArc
        } else {
            1f
        }
        val adjusted = limited.mapIndexed { index, spec ->
            if (scale < 0.9999f) {
                // Scale angular widths (not linear meters) so the resulting
                // panorama arc lands exactly on maxPanoramaArcDeg.
                val targetAngular = (baseWidths[index] * scale).coerceAtLeast(MIN_ANGULAR_DEG)
                val scaledWidth = physicalWidthMetersFor(targetAngular, spec.distanceMeters)
                val scaledAngular = screenAngularWidthDeg(scaledWidth, spec.distanceMeters)
                    .coerceAtLeast(MIN_ANGULAR_DEG)
                val recomputedDpi = optimalDensityDpiFor(spec.widthPx, scaledAngular)
                    .coerceIn(MIN_DENSITY_DPI, MAX_DENSITY_DPI)
                spec.copy(
                    physicalWidthMeters = scaledWidth,
                    densityDpi = recomputedDpi,
                ) to scaledAngular
            } else {
                spec to baseWidths[index]
            }
        }
        val primaryIndex = adjusted.indexOfFirst { it.first.primary }.let { if (it < 0) 0 else it }
        val widths = FloatArray(adjusted.size) { adjusted[it].second }
        val centerYaws = FloatArray(adjusted.size)

        centerYaws[primaryIndex] = 0f
        var boundary = -widths[primaryIndex] / 2f
        for (i in primaryIndex - 1 downTo 0) {
            centerYaws[i] = boundary - widths[i] / 2f
            boundary = centerYaws[i] - widths[i] / 2f
        }
        boundary = widths[primaryIndex] / 2f
        for (i in primaryIndex + 1 until adjusted.size) {
            centerYaws[i] = boundary + widths[i] / 2f
            boundary = centerYaws[i] + widths[i] / 2f
        }

        return adjusted.mapIndexed { index, (spec, angularWidth) ->
            val center = centerYaws[index]
            val halfWidth = angularWidth / 2f
            val angularHeight = screenAngularHeightDeg(spec.heightMeters, spec.distanceMeters)
            ArrangedMonitor(
                spec = spec.copy(yawDeg = center),
                angularWidthDeg = angularWidth,
                angularHeightDeg = angularHeight,
                centerYawDeg = center,
                leftEdgeYawDeg = center - halfWidth,
                rightEdgeYawDeg = center + halfWidth,
            )
        }
    }

    // ── Validation & bandwidth ─────────────────────────────────────────────

    fun bandwidthReport(specs: List<VirtualMonitorSpec>): BandwidthReport {
        var totalPixels = 0L
        var totalPerSecond = 0L
        for (spec in specs) {
            val pixels = spec.widthPx.toLong().coerceAtLeast(0L) *
                spec.heightPx.toLong().coerceAtLeast(0L)
            totalPixels += pixels
            val baseRate = pixels * spec.refreshHz.coerceAtLeast(0).toLong()
            // Exact fixed-point multiply by 1.15 (115/100) rounded to nearest.
            totalPerSecond += (baseRate * WARP_OVERHEAD_PERCENT + 50L) / 100L
        }
        val budget = pixelBudgetPerSecond.coerceAtLeast(1L)
        return BandwidthReport(
            totalPixels = totalPixels,
            totalPixelsPerSecond = totalPerSecond,
            budgetPixelsPerSecond = pixelBudgetPerSecond,
            utilization = (totalPerSecond.toFloat() / budget.toFloat()),
            withinBudget = totalPerSecond <= pixelBudgetPerSecond,
        )
    }

    fun validate(specs: List<VirtualMonitorSpec>): MonitorValidationResult {
        val violations = mutableListOf<MonitorViolation>()
        if (specs.size > maxMonitors) violations += MonitorViolation.TOO_MANY_MONITORS

        val seenIds = mutableSetOf<String>()
        for (spec in specs) {
            if (spec.id.isBlank()) violations += MonitorViolation.INVALID_MONITOR_ID
            if (!seenIds.add(spec.id)) violations += MonitorViolation.DUPLICATE_MONITOR_ID
            if (spec.widthPx < MIN_MONITOR_WIDTH_PX || spec.heightPx < MIN_MONITOR_HEIGHT_PX) {
                violations += MonitorViolation.INVALID_RESOLUTION
            }
            if (spec.densityDpi !in MIN_DENSITY_DPI..MAX_DENSITY_DPI) {
                violations += MonitorViolation.INVALID_DENSITY_DPI
            }
            if (!spec.distanceMeters.isFinite() ||
                spec.distanceMeters < AuraHardwareProfile.MIN_RADIUS_METERS ||
                spec.distanceMeters > AuraHardwareProfile.MAX_RADIUS_METERS
            ) {
                violations += MonitorViolation.INVALID_DISTANCE
            }
            if (!spec.physicalWidthMeters.isFinite() ||
                spec.physicalWidthMeters < AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS ||
                spec.physicalWidthMeters > AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS
            ) {
                violations += MonitorViolation.INVALID_PHYSICAL_WIDTH
            }
            if (!spec.curveDeg.isFinite() ||
                spec.curveDeg < AuraHardwareProfile.MIN_CURVE_DEG ||
                spec.curveDeg > AuraHardwareProfile.MAX_CURVE_DEG
            ) {
                violations += MonitorViolation.INVALID_CURVATURE
            }
            if (!AuraHardwareProfile.isSupportedRefreshRate(spec.refreshHz)) {
                violations += MonitorViolation.UNSUPPORTED_REFRESH_RATE
            }
        }
        val bandwidth = bandwidthReport(specs)
        if (!bandwidth.withinBudget) {
            violations += MonitorViolation.BANDWIDTH_BUDGET_EXCEEDED
        }
        val distinct = violations.distinct()
        return MonitorValidationResult(
            valid = distinct.isEmpty(),
            violations = distinct,
            bandwidth = bandwidth,
        )
    }

    // ── State mutations ────────────────────────────────────────────────────

    fun addMonitor(
        preset: MonitorResolutionPreset,
        id: String? = null,
        label: String = preset.displayName,
        distanceMeters: Float = DEFAULT_DISTANCE_METERS,
        refreshHz: Int = preset.defaultRefreshHz,
        curveDeg: Float = preset.defaultCurveDeg,
        primary: Boolean = false,
    ): MonitorMutationResult {
        val resolvedId = id ?: generateMonitorId()
        val spec = createMonitor(
            preset = preset,
            id = resolvedId,
            label = label,
            distanceMeters = distanceMeters,
            refreshHz = refreshHz,
            curveDeg = curveDeg,
            primary = primary,
        )
        return addMonitor(spec)
    }

    fun addMonitor(spec: VirtualMonitorSpec): MonitorMutationResult {
        val current = _state.value
        val existing = current.monitors
        val incoming = spec.copy(primary = if (existing.isEmpty()) true else spec.primary)
        val normalizedExisting = if (incoming.primary) {
            existing.map { it.copy(primary = false) }
        } else {
            existing
        }
        val rawCandidate = normalizedExisting + incoming
        val candidate = if (rawCandidate.none { it.primary } && rawCandidate.isNotEmpty()) {
            rawCandidate.mapIndexed { index, monitor ->
                monitor.copy(primary = index == 0)
            }
        } else {
            rawCandidate
        }
        val validation = validate(candidate)
        if (!validation.valid) {
            return MonitorMutationResult(
                accepted = false,
                monitor = spec,
                validation = validation,
            )
        }
        val arranged = arrangeMonitors(candidate)
        val primaryId = candidate.first { it.primary }.id
        val resolvedSpec = arranged.firstOrNull { it.spec.id == spec.id }?.spec ?: spec
        _state.value = MonitorOrchestratorState(
            monitors = candidate,
            arrangedMonitors = arranged,
            focusedMonitorId = spec.id,
            primaryMonitorId = primaryId,
            validation = validation,
        )
        return MonitorMutationResult(
            accepted = true,
            monitor = resolvedSpec,
            validation = validation,
        )
    }

    fun removeMonitor(id: String): Boolean {
        val current = _state.value
        if (current.monitors.none { it.id == id }) return false
        val remaining = current.monitors.filterNot { it.id == id }
        if (remaining.isEmpty()) {
            _state.value = MonitorOrchestratorState(
                validation = validate(emptyList()),
            )
            return true
        }
        val survivingFocus = current.focusedMonitorId?.takeIf { focusedId ->
            focusedId != id && remaining.any { it.id == focusedId }
        }
        val designatedPrimary = remaining.firstOrNull { it.primary }?.id
            ?: survivingFocus
            ?: remaining.first().id
        val normalized = remaining.map { it.copy(primary = it.id == designatedPrimary) }
        val arranged = arrangeMonitors(normalized)
        _state.value = MonitorOrchestratorState(
            monitors = normalized,
            arrangedMonitors = arranged,
            focusedMonitorId = survivingFocus ?: designatedPrimary,
            primaryMonitorId = designatedPrimary,
            validation = validate(normalized),
        )
        return true
    }

    /** Promotes [id] to primary, centering it at yaw 0° and focusing it. */
    fun setPrimary(id: String): Boolean {
        val current = _state.value
        if (current.monitors.none { it.id == id }) return false
        val updated = current.monitors.map { it.copy(primary = it.id == id) }
        val validation = validate(updated)
        if (!validation.valid) return false
        val arranged = arrangeMonitors(updated)
        _state.value = MonitorOrchestratorState(
            monitors = updated,
            arrangedMonitors = arranged,
            focusedMonitorId = id,
            primaryMonitorId = id,
            validation = validation,
        )
        return true
    }

    /** Moves keyboard/pointer focus without changing the panorama layout. */
    fun setFocus(id: String): Boolean {
        val current = _state.value
        if (current.monitors.none { it.id == id }) return false
        _state.value = current.copy(focusedMonitorId = id)
        return true
    }

    /** Cycles focus through monitors in left-to-right spatial order. */
    fun cycleFocus(step: Int = 1): String? {
        val current = _state.value
        val arranged = current.arrangedMonitors
        if (arranged.isEmpty()) return null
        if (step == 0) return current.focusedMonitorId
        val size = arranged.size
        val currentIndex = arranged.indexOfFirst { it.spec.id == current.focusedMonitorId }
            .let { if (it < 0) 0 else it }
        val nextIndex = ((currentIndex + step) % size + size) % size
        val nextId = arranged[nextIndex].spec.id
        _state.value = current.copy(focusedMonitorId = nextId)
        return nextId
    }

    fun clear() {
        _state.value = MonitorOrchestratorState(
            validation = validate(emptyList()),
        )
    }

    private fun generateMonitorId(): String {
        val existingIds = _state.value.monitors.map { it.id }.toSet()
        while (true) {
            idCounter += 1
            val candidate = "monitor-$idCounter"
            if (candidate !in existingIds) return candidate
        }
    }

    companion object {
        const val MIN_MONITORS: Int = 1
        const val MAX_MONITORS: Int = 5

        /** Minimum readable angular height for 14 sp reference text. */
        const val MIN_TEXT_ANGULAR_DEG: Float = 0.5f
        const val REFERENCE_TEXT_SP: Float = 14f
        const val READABILITY_EPSILON_DEG: Float = 0.01f

        const val MIN_DENSITY_DPI: Int = 160
        const val MAX_DENSITY_DPI: Int = 640

        const val DEFAULT_DISTANCE_METERS: Float = 2.0f
        const val MIN_ANGULAR_DEG: Float = 0.01f
        const val SEAM_EPSILON_DEG: Float = 0.001f

        /** The panorama may wrap up to a half-turn around the user. */
        const val MAX_PANORAMA_ARC_DEG: Float = 180f

        /**
         * Snapdragon Reality Elite display-pipeline pixel budget with curved
         * surface reprojection / compositing overhead included.
         */
        const val SNAPDRAGON_REALITY_ELITE_PIXEL_BUDGET: Long = 2_000_000_000L
        const val CURVATURE_WARP_OVERHEAD: Float = 1.15f
        private const val WARP_OVERHEAD_PERCENT: Long = 115L

        const val MIN_MONITOR_WIDTH_PX: Int = 640
        const val MIN_MONITOR_HEIGHT_PX: Int = 480

        /** Angular width in degrees for a [widthMeters] panel at [distanceMeters]. */
        fun screenAngularWidthDeg(widthMeters: Float, distanceMeters: Float): Float =
            AuraHardwareProfile.angularWidthDeg(widthMeters, distanceMeters)

        /** Angular height in degrees for a [heightMeters] panel at [distanceMeters]. */
        fun screenAngularHeightDeg(heightMeters: Float, distanceMeters: Float): Float =
            AuraHardwareProfile.angularHeightDeg(heightMeters, distanceMeters)

        fun optimalDensityDpiFor(widthPx: Int, angularWidthDeg: Float): Int {
            val safeWidth = widthPx.coerceAtLeast(1)
            val safeAngular = if (angularWidthDeg.isFinite()) {
                angularWidthDeg.coerceAtLeast(MIN_ANGULAR_DEG)
            } else {
                MIN_ANGULAR_DEG
            }
            val pixelsPerDegree = safeWidth / safeAngular
            val minTextPixels = pixelsPerDegree * MIN_TEXT_ANGULAR_DEG
            val dpi = 160.0 * minTextPixels / REFERENCE_TEXT_SP
            return dpi.roundToInt().coerceIn(MIN_DENSITY_DPI, MAX_DENSITY_DPI)
        }

        /** Maximum angular width allowed by form factor and Aura's vertical FOV. */
        fun maxAngularWidthFor(preset: MonitorResolutionPreset): Float {
            val verticalFovRad = Math.toRadians(AuraHardwareProfile.FOV_VERTICAL_DEG / 2.0)
            val fovVerticalCap = Math.toDegrees(
                2.0 * atan(tan(verticalFovRad) * preset.aspectRatio.toDouble()),
            ).toFloat()
            return minOf(preset.maxAngularWidthDeg, fovVerticalCap)
        }

        /**
         * Crisp width at 32 PPD (widthPx / 32), capped at the preset's maximum
         * angular width so single monitors fit Aura's optic envelope.
         */
        fun optimalAngularWidthFor(preset: MonitorResolutionPreset): Float {
            val oneToOnePpdWidth = preset.widthPx.toFloat() / AuraHardwareProfile.PPD
            return minOf(oneToOnePpdWidth, maxAngularWidthFor(preset)).coerceAtLeast(MIN_ANGULAR_DEG)
        }

        private fun clampDistance(distanceMeters: Float): Float =
            if (!distanceMeters.isFinite()) {
                DEFAULT_DISTANCE_METERS
            } else {
                distanceMeters.coerceIn(
                    AuraHardwareProfile.MIN_RADIUS_METERS,
                    AuraHardwareProfile.MAX_RADIUS_METERS,
                )
            }

        private fun clampCurve(curveDeg: Float): Float =
            if (!curveDeg.isFinite()) {
                0f
            } else {
                curveDeg.coerceIn(
                    AuraHardwareProfile.MIN_CURVE_DEG,
                    AuraHardwareProfile.MAX_CURVE_DEG,
                )
            }
    }
}
