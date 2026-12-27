package com.bloodaura.workspace.productivity

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToInt

// ── Protocol & host enums ───────────────────────────────────────────────────

/** Remote desktop transport used to fan out the virtual multi-monitor desk. */
@Serializable
enum class RemoteProtocol(
    val displayName: String,
    val defaultPort: Int,
    val maxRefreshHz: Int,
    val wireScheme: String,
) {
    SUNSHINE_MULTI_STREAM(
        displayName = "Sunshine Multi-Stream",
        defaultPort = 47989,
        maxRefreshHz = 120,
        wireScheme = "sunshine",
    ),
    RDP_MULTIMON(
        displayName = "RDP MultiMon",
        defaultPort = 3389,
        maxRefreshHz = 90,
        wireScheme = "rdp",
    ),
    VNC_RFB(
        displayName = "VNC RFB",
        defaultPort = 5900,
        maxRefreshHz = 90,
        wireScheme = "rfb",
    ),
    WEBRTC_DESK(
        displayName = "WebRTC Desk",
        defaultPort = 443,
        maxRefreshHz = 120,
        wireScheme = "webrtc",
    ),
    ;

    val supportsAv1: Boolean
        get() = this == SUNSHINE_MULTI_STREAM || this == WEBRTC_DESK
}

/** Host operating system whose virtual-display driver is commanded. */
@Serializable
enum class HostOsKind(
    val displayName: String,
    val virtualDisplayDriver: String,
) {
    MACOS(
        displayName = "macOS",
        virtualDisplayDriver = "CGVirtualDisplay / BetterDisplay",
    ),
    LINUX(
        displayName = "Linux",
        virtualDisplayDriver = "XRandR / PipeWire virtual monitors",
    ),
    WINDOWS(
        displayName = "Windows",
        virtualDisplayDriver = "IddCx Virtual Display Driver",
    ),
}

/** Physical orientation of a remote virtual monitor. */
@Serializable
enum class MonitorOrientation {
    LANDSCAPE,
    PORTRAIT,
}

/** Video codec assigned to an individual remote monitor stream. */
@Serializable
enum class RemoteVideoCodec(
    val wireName: String,
    val label: String,
) {
    AV1(wireName = "av1", label = "AV1"),
    HEVC(wireName = "hevc", label = "HEVC"),
    H264(wireName = "h264", label = "H.264/AVC"),
}

/** Bandwidth/refresh tier assigned to a remote monitor. */
enum class RemoteStreamTier {
    /** Currently gazed monitor: 60% of aggregate bitrate + 120/90 Hz. */
    GAZE_HERO,

    /** Orthogonally adjacent peripheral monitor: crisp static text at 60 Hz. */
    NEAR_PERIPHERAL,

    /** Far peripheral monitor: crisp static text at 30 Hz. */
    FAR_PERIPHERAL,
}

// ── Panel & preset models ───────────────────────────────────────────────────

/**
 * One virtual display of the remote host desk.
 *
 * [index] is the logical monitor ordinal (Monitor 1..5 for the curated
 * presets); [physicalWidthMeters] is the virtual panel width in metres at
 * [distanceMeters] in the headset. [orientation] describes how the host should
 * rotate the virtual display inside its pixel grid (e.g. portrait docs panel).
 */
@Serializable
data class RemoteMonitorPanel(
    val id: String = "",
    val index: Int = 1,
    val widthPx: Int = 1920,
    val heightPx: Int = 1080,
    val refreshHz: Int = 60,
    val dpiScale: Float = 1f,
    val physicalWidthMeters: Float = 0.68f,
    val azimuthDeg: Float = 0f,
    val elevationDeg: Float = 0f,
    val distanceMeters: Float = 2f,
    val curvatureDeg: Float = 16f,
    val orientation: MonitorOrientation = MonitorOrientation.LANDSCAPE,
    val label: String = "",
) {
    val aspectRatio: Float
        get() = if (heightPx <= 0) 0f else widthPx.toFloat() / heightPx.toFloat()

    val pixelCount: Long
        get() = widthPx.toLong().coerceAtLeast(0L) * heightPx.toLong().coerceAtLeast(0L)

    val isPortrait: Boolean
        get() = orientation == MonitorOrientation.PORTRAIT || heightPx > widthPx

    /** Physical height derived from physical width and pixel aspect ratio. */
    val heightMeters: Float
        get() = if (aspectRatio <= 0f) physicalWidthMeters else physicalWidthMeters / aspectRatio

    /** Horizontal angular span subtended at the viewer's eye. */
    val angularWidthDeg: Float
        get() = AuraHardwareProfile.angularWidthDeg(physicalWidthMeters, distanceMeters)

    /** Vertical angular span subtended at the viewer's eye. */
    val angularHeightDeg: Float
        get() = AuraHardwareProfile.angularHeightDeg(heightMeters, distanceMeters)

    /** Human-readable monitor label, falling back to the logical monitor number. */
    val title: String
        get() = label.ifBlank { "Monitor $index" }
}

/** Host connection, protocol and aggregate LAN budget for the desk. */
@Serializable
data class RemoteHostConfig(
    val hostName: String = "",
    val address: String = "",
    val os: HostOsKind = HostOsKind.LINUX,
    val protocol: RemoteProtocol = RemoteProtocol.SUNSHINE_MULTI_STREAM,
    val totalBitrateKbps: Int = RemoteMultiMonitorClient.DEFAULT_TOTAL_BITRATE_KBPS,
    val gazeJumpEnabled: Boolean = true,
)

/** Curated 1–5 virtual display desk presets for Mac / Linux / Windows hosts. */
@Serializable
enum class RemoteDeskPreset(
    val displayName: String,
    val description: String,
    val monitorCount: Int,
    val primaryIndex: Int,
) {
    DUAL_4K_STUDIO(
        displayName = "Dual 4K Studio",
        description = "2× 2560×1440 curved arc",
        monitorCount = 2,
        primaryIndex = 1,
    ),
    TRIPLE_DEV_PANORAMA(
        displayName = "Triple Dev Panorama",
        description = "Center 21:9 ultrawide + left portrait docs + right terminal",
        monitorCount = 3,
        primaryIndex = 2,
    ),
    QUAD_TRADER_WALL(
        displayName = "Quad Trader Wall",
        description = "2×2 stacked curved wall",
        monitorCount = 4,
        primaryIndex = 1,
    ),
    PENTA_COMMAND_BRIDGE(
        displayName = "Penta Command Bridge",
        description = "5-monitor 150° panoramic command arc",
        monitorCount = 5,
        primaryIndex = 3,
    ),
    ;

    /** Builds the canonical panel geometry for this preset. */
    fun createPanels(): List<RemoteMonitorPanel> = when (this) {
        DUAL_4K_STUDIO -> buildDualStudio()
        TRIPLE_DEV_PANORAMA -> buildTripleDevPanorama()
        QUAD_TRADER_WALL -> buildQuadTraderWall()
        PENTA_COMMAND_BRIDGE -> buildPentaCommandBridge()
    }

    private fun buildDualStudio(): List<RemoteMonitorPanel> {
        val widthMeters = physicalWidthForAngular(27.5f, PRESET_DISTANCE_METERS)
        val halfWidthAngle = AuraHardwareProfile.angularWidthDeg(widthMeters, PRESET_DISTANCE_METERS) / 2f
        return listOf(
            RemoteMonitorPanel(
                id = "dual-1",
                index = 1,
                widthPx = 2560,
                heightPx = 1440,
                refreshHz = 120,
                dpiScale = 1.25f,
                physicalWidthMeters = widthMeters,
                azimuthDeg = -halfWidthAngle,
                elevationDeg = 0f,
                distanceMeters = PRESET_DISTANCE_METERS,
                curvatureDeg = 24f,
                orientation = MonitorOrientation.LANDSCAPE,
                label = "Studio Left",
            ),
            RemoteMonitorPanel(
                id = "dual-2",
                index = 2,
                widthPx = 2560,
                heightPx = 1440,
                refreshHz = 120,
                dpiScale = 1.25f,
                physicalWidthMeters = widthMeters,
                azimuthDeg = halfWidthAngle,
                elevationDeg = 0f,
                distanceMeters = PRESET_DISTANCE_METERS,
                curvatureDeg = 24f,
                orientation = MonitorOrientation.LANDSCAPE,
                label = "Studio Right",
            ),
        )
    }

    private fun buildTripleDevPanorama(): List<RemoteMonitorPanel> {
        val leftMeters = physicalWidthForAngular(16f, PRESET_DISTANCE_METERS)
        val centerMeters = physicalWidthForAngular(36f, PRESET_DISTANCE_METERS)
        val rightMeters = physicalWidthForAngular(24f, PRESET_DISTANCE_METERS)
        val leftHalfAngle = AuraHardwareProfile.angularWidthDeg(leftMeters, PRESET_DISTANCE_METERS) / 2f
        val centerHalfAngle = AuraHardwareProfile.angularWidthDeg(centerMeters, PRESET_DISTANCE_METERS) / 2f
        val rightHalfAngle = AuraHardwareProfile.angularWidthDeg(rightMeters, PRESET_DISTANCE_METERS) / 2f
        return listOf(
            RemoteMonitorPanel(
                id = "triple-1",
                index = 1,
                widthPx = 1440,
                heightPx = 2560,
                refreshHz = 90,
                dpiScale = 1.0f,
                physicalWidthMeters = leftMeters,
                azimuthDeg = -(centerHalfAngle + leftHalfAngle),
                elevationDeg = 0f,
                distanceMeters = PRESET_DISTANCE_METERS,
                curvatureDeg = 8f,
                orientation = MonitorOrientation.PORTRAIT,
                label = "Docs Portrait",
            ),
            RemoteMonitorPanel(
                id = "triple-2",
                index = 2,
                widthPx = 3440,
                heightPx = 1440,
                refreshHz = 120,
                dpiScale = 1.25f,
                physicalWidthMeters = centerMeters,
                azimuthDeg = 0f,
                elevationDeg = 0f,
                distanceMeters = PRESET_DISTANCE_METERS,
                curvatureDeg = 32f,
                orientation = MonitorOrientation.LANDSCAPE,
                label = "Ultrawide Center",
            ),
            RemoteMonitorPanel(
                id = "triple-3",
                index = 3,
                widthPx = 1920,
                heightPx = 1080,
                refreshHz = 90,
                dpiScale = 1.0f,
                physicalWidthMeters = rightMeters,
                azimuthDeg = centerHalfAngle + rightHalfAngle,
                elevationDeg = 0f,
                distanceMeters = PRESET_DISTANCE_METERS,
                curvatureDeg = 16f,
                orientation = MonitorOrientation.LANDSCAPE,
                label = "Terminal",
            ),
        )
    }

    private fun buildQuadTraderWall(): List<RemoteMonitorPanel> {
        val widthMeters = physicalWidthForAngular(27.5f, PRESET_DISTANCE_METERS)
        val halfWidthAngle = AuraHardwareProfile.angularWidthDeg(widthMeters, PRESET_DISTANCE_METERS) / 2f
        val heightMeters = widthMeters / (2560f / 1440f)
        val halfHeightAngle = AuraHardwareProfile.angularHeightDeg(heightMeters, PRESET_DISTANCE_METERS) / 2f
        return listOf(
            RemoteMonitorPanel(
                id = "quad-1",
                index = 1,
                widthPx = 2560,
                heightPx = 1440,
                refreshHz = 120,
                dpiScale = 1.25f,
                physicalWidthMeters = widthMeters,
                azimuthDeg = -halfWidthAngle,
                elevationDeg = halfHeightAngle,
                distanceMeters = PRESET_DISTANCE_METERS,
                curvatureDeg = 24f,
                orientation = MonitorOrientation.LANDSCAPE,
                label = "Wall Top Left",
            ),
            RemoteMonitorPanel(
                id = "quad-2",
                index = 2,
                widthPx = 2560,
                heightPx = 1440,
                refreshHz = 120,
                dpiScale = 1.25f,
                physicalWidthMeters = widthMeters,
                azimuthDeg = halfWidthAngle,
                elevationDeg = halfHeightAngle,
                distanceMeters = PRESET_DISTANCE_METERS,
                curvatureDeg = 24f,
                orientation = MonitorOrientation.LANDSCAPE,
                label = "Wall Top Right",
            ),
            RemoteMonitorPanel(
                id = "quad-3",
                index = 3,
                widthPx = 2560,
                heightPx = 1440,
                refreshHz = 120,
                dpiScale = 1.25f,
                physicalWidthMeters = widthMeters,
                azimuthDeg = -halfWidthAngle,
                elevationDeg = -halfHeightAngle,
                distanceMeters = PRESET_DISTANCE_METERS,
                curvatureDeg = 24f,
                orientation = MonitorOrientation.LANDSCAPE,
                label = "Wall Bottom Left",
            ),
            RemoteMonitorPanel(
                id = "quad-4",
                index = 4,
                widthPx = 2560,
                heightPx = 1440,
                refreshHz = 120,
                dpiScale = 1.25f,
                physicalWidthMeters = widthMeters,
                azimuthDeg = halfWidthAngle,
                elevationDeg = -halfHeightAngle,
                distanceMeters = PRESET_DISTANCE_METERS,
                curvatureDeg = 24f,
                orientation = MonitorOrientation.LANDSCAPE,
                label = "Wall Bottom Right",
            ),
        )
    }

    private fun buildPentaCommandBridge(): List<RemoteMonitorPanel> {
        val angularWidths = listOf(25f, 30f, 40f, 30f, 25f)
        val widthsMeters = angularWidths.map { physicalWidthForAngular(it, PRESET_DISTANCE_METERS) }
        val actualAngles = widthsMeters.map {
            AuraHardwareProfile.angularWidthDeg(it, PRESET_DISTANCE_METERS)
        }
        val totalArc = actualAngles.sum()
        var cursorEdge = -totalArc / 2f
        val pixelSizes = listOf(
            1920 to 1080,
            2560 to 1440,
            3440 to 1440,
            2560 to 1440,
            1920 to 1080,
        )
        val refreshRates = listOf(90, 120, 120, 120, 90)
        val dpiScales = listOf(1.0f, 1.25f, 1.25f, 1.25f, 1.0f)
        val curvatures = listOf(20f, 26f, 38f, 26f, 20f)
        val panels = ArrayList<RemoteMonitorPanel>(5)
        for (i in 0 until 5) {
            val angle = actualAngles[i]
            val centerAzimuth = cursorEdge + angle / 2f
            cursorEdge += angle
            panels.add(
                RemoteMonitorPanel(
                    id = "penta-${i + 1}",
                    index = i + 1,
                    widthPx = pixelSizes[i].first,
                    heightPx = pixelSizes[i].second,
                    refreshHz = refreshRates[i],
                    dpiScale = dpiScales[i],
                    physicalWidthMeters = widthsMeters[i],
                    azimuthDeg = centerAzimuth,
                    elevationDeg = 0f,
                    distanceMeters = PRESET_DISTANCE_METERS,
                    curvatureDeg = curvatures[i],
                    orientation = MonitorOrientation.LANDSCAPE,
                    label = "Command ${i + 1}",
                ),
            )
        }
        return panels
    }
}

private const val PRESET_DISTANCE_METERS: Float = 2f

private fun physicalWidthForAngular(angularWidthDeg: Float, distanceMeters: Float): Float =
    AuraHardwareProfile.widthForDegrees(angularWidthDeg, distanceMeters)
        .coerceIn(
            AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS,
            AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS,
        )

// ── Validation models ───────────────────────────────────────────────────────

enum class RemoteDeskViolation {
    NO_MONITORS,
    TOO_MANY_MONITORS,
    INVALID_MONITOR_ID,
    DUPLICATE_MONITOR_ID,
    INVALID_MONITOR_INDEX,
    DUPLICATE_MONITOR_INDEX,
    INVALID_RESOLUTION,
    INVALID_REFRESH_RATE,
    INVALID_DPI_SCALE,
    INVALID_PHYSICAL_WIDTH,
    INVALID_DISTANCE,
    INVALID_CURVATURE,
    INVALID_AZIMUTH,
    INVALID_ELEVATION,
}

data class RemoteDeskValidation(
    val valid: Boolean,
    val violations: List<RemoteDeskViolation>,
    val monitorCount: Int,
)

data class RemoteSpawnResult(
    val accepted: Boolean,
    val preset: RemoteDeskPreset?,
    val panels: List<RemoteMonitorPanel>,
    val validation: RemoteDeskValidation,
    val plan: RemoteSpawnPlan?,
    val lastError: String? = null,
)

// ── Virtual desktop layout, cursor & gaze router ────────────────────────────

/** Placement of a remote monitor in the host's continuous virtual desktop. */
data class VirtualDesktopPlacement(
    val monitorId: String,
    val index: Int,
    val row: Int,
    val column: Int,
    val originXPx: Int,
    val originYPx: Int,
    val widthPx: Int,
    val heightPx: Int,
) {
    val centerXPx: Float get() = originXPx + widthPx / 2f
    val centerYPx: Float get() = originYPx + heightPx / 2f
    val rightPx: Int get() = originXPx + widthPx
    val bottomPx: Int get() = originYPx + heightPx
}

/** A seamless cursor position in both host pixels and local normalized UV. */
data class VirtualCursor(
    val monitorId: String,
    val xPx: Float,
    val yPx: Float,
    val xNormalized: Float,
    val yNormalized: Float,
)

enum class TeleportAxis {
    NONE,
    HORIZONTAL,
    VERTICAL,
    DIRECT,
}

data class CursorTeleportResult(
    val cursor: VirtualCursor,
    val fromMonitorId: String,
    val toMonitorId: String,
    val axis: TeleportAxis = TeleportAxis.NONE,
    val teleported: Boolean = fromMonitorId != toMonitorId,
    val preservedRatio: Float = 0.5f,
    val viaGazeJump: Boolean = false,
    val visitedMonitorIds: List<String> = listOf(toMonitorId),
)

/** Angular rectangle occupied by a panel as seen from the user's eye. */
data class AngularBounds(
    val centerAzimuthDeg: Float,
    val centerElevationDeg: Float,
    val halfWidthDeg: Float,
    val halfHeightDeg: Float,
) {
    val minAzimuthDeg: Float get() = centerAzimuthDeg - halfWidthDeg
    val maxAzimuthDeg: Float get() = centerAzimuthDeg + halfWidthDeg
    val minElevationDeg: Float get() = centerElevationDeg - halfHeightDeg
    val maxElevationDeg: Float get() = centerElevationDeg + halfHeightDeg

    fun contains(azimuthDeg: Float, elevationDeg: Float): Boolean =
        abs(azimuthDeg - centerAzimuthDeg) <= halfWidthDeg + GAZE_EPSILON_DEG &&
            abs(elevationDeg - centerElevationDeg) <= halfHeightDeg + GAZE_EPSILON_DEG

    fun angularDistanceDeg(azimuthDeg: Float, elevationDeg: Float): Float {
        val dx = (abs(azimuthDeg - centerAzimuthDeg) - halfWidthDeg).coerceAtLeast(0f)
        val dy = (abs(elevationDeg - centerElevationDeg) - halfHeightDeg).coerceAtLeast(0f)
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }
}

private const val GAZE_EPSILON_DEG: Float = 0.001f

/**
 * Pure geometry engine for the multi-monitor remote desk:
 *  - groups panels into elevation rows (so QUAD_TRADER_WALL is a true 2×2 grid),
 *  - maps each panel to a continuous host virtual-desktop rectangle,
 *  - routes cursor motion across seams while preserving the perpendicular axis
 *    as a ratio (portrait ↔ landscape friendly),
 *  - resolves gaze rays to the panel under the user's look direction.
 */
object RemoteDeskLayoutEngine {
    const val ROW_ELEVATION_TOLERANCE_DEG: Float = 5f
    private const val MAX_ROUTE_STEPS: Int = 64

    /** Builds the deterministic virtual desktop layout sorted top-to-bottom, left-to-right. */
    fun placements(panels: List<RemoteMonitorPanel>): List<VirtualDesktopPlacement> {
        if (panels.isEmpty()) return emptyList()
        val sorted = panels.sortedWith(
            compareByDescending<RemoteMonitorPanel> { it.elevationDeg }
                .thenBy { it.azimuthDeg }
                .thenBy { it.index }
                .thenBy { it.id },
        )
        val rows = ArrayList<MutableList<RemoteMonitorPanel>>()
        for (panel in sorted) {
            val lastRow = rows.lastOrNull()
            if (lastRow == null ||
                abs(panel.elevationDeg - lastRow.first().elevationDeg) > ROW_ELEVATION_TOLERANCE_DEG
            ) {
                rows.add(mutableListOf(panel))
            } else {
                lastRow.add(panel)
            }
        }
        val orderedRows = rows.map { row ->
            row.sortedWith(
                compareBy<RemoteMonitorPanel> { it.azimuthDeg }
                    .thenBy { it.index }
                    .thenBy { it.id },
            )
        }
        val rowWidths = orderedRows.map { row -> row.sumOf { it.widthPx.coerceAtLeast(0) } }
        val rowHeights = orderedRows.map { row -> row.maxOf { it.heightPx.coerceAtLeast(0) } }
        val desktopWidth = rowWidths.maxOrNull() ?: 0
        val result = ArrayList<VirtualDesktopPlacement>(panels.size)
        var rowTop = 0
        for (rowIndex in orderedRows.indices) {
            val row = orderedRows[rowIndex]
            val rowWidth = rowWidths[rowIndex]
            val rowHeight = rowHeights[rowIndex]
            var x = (desktopWidth - rowWidth) / 2
            for (columnIndex in row.indices) {
                val panel = row[columnIndex]
                val panelWidth = panel.widthPx.coerceAtLeast(0)
                val panelHeight = panel.heightPx.coerceAtLeast(0)
                result.add(
                    VirtualDesktopPlacement(
                        monitorId = panel.id,
                        index = panel.index,
                        row = rowIndex,
                        column = columnIndex,
                        originXPx = x,
                        originYPx = rowTop + (rowHeight - panelHeight) / 2,
                        widthPx = panelWidth,
                        heightPx = panelHeight,
                    ),
                )
                x += panelWidth
            }
            rowTop += rowHeight
        }
        return result
    }

    /**
     * Routes a local normalized pointer position across active panels.
     *
     * Coordinates are half-open (`[0, 1)`): placing the pointer at `x = 1.0`
     * on a non-last panel crosses the right seam into the next panel's left
     * edge. Horizontal crossings preserve `y` as a normalized ratio, then
     * convert it into the destination panel's pixel height (and vice versa for
     * vertical crossings), so a 9:16 portrait panel and a 16:9 landscape panel
     * warp smoothly.
     */
    fun routeCursor(
        panels: List<RemoteMonitorPanel>,
        monitorId: String,
        xNormalized: Float,
        yNormalized: Float,
        teleportEnabled: Boolean = true,
    ): CursorTeleportResult? {
        if (panels.isEmpty()) return null
        val layout = placements(panels)
        val start = layout.firstOrNull { it.monitorId == monitorId } ?: return null
        val safeX = if (xNormalized.isFinite()) xNormalized else 0.5f
        val safeY = if (yNormalized.isFinite()) yNormalized else 0.5f
        var source = start
        var px = safeX * source.widthPx.toFloat()
        var py = safeY * source.heightPx.toFloat()
        var teleported = false
        var axis = TeleportAxis.NONE
        var preservedRatio = safeY.coerceIn(0f, 1f)
        val visited = mutableListOf(source.monitorId)
        var guard = MAX_ROUTE_STEPS

        while (guard-- > 0) {
            val width = source.widthPx.toFloat()
            val height = source.heightPx.toFloat()
            if (width <= 0f || height <= 0f) break

            if (px >= width) {
                val neighbor = if (teleportEnabled) neighborOf(source, layout, 0, 1) else null
                if (neighbor != null) {
                    val overshoot = px - width
                    val yRatio = (py / height).coerceIn(0f, 1f)
                    px = overshoot
                    py = yRatio * neighbor.heightPx.toFloat()
                    preservedRatio = yRatio
                    axis = TeleportAxis.HORIZONTAL
                    source = neighbor
                    teleported = true
                    visited.add(source.monitorId)
                    continue
                }
                px = width
            }
            if (px < 0f) {
                val neighbor = if (teleportEnabled) neighborOf(source, layout, 0, -1) else null
                if (neighbor != null) {
                    val overshoot = -px
                    val yRatio = (py / height).coerceIn(0f, 1f)
                    px = neighbor.widthPx.toFloat() - overshoot
                    py = yRatio * neighbor.heightPx.toFloat()
                    preservedRatio = yRatio
                    axis = TeleportAxis.HORIZONTAL
                    source = neighbor
                    teleported = true
                    visited.add(source.monitorId)
                    continue
                }
                px = 0f
            }
            if (py >= height) {
                val neighbor = if (teleportEnabled) neighborOf(source, layout, 1, 0) else null
                if (neighbor != null) {
                    val overshoot = py - height
                    val xRatio = (px / width).coerceIn(0f, 1f)
                    px = xRatio * neighbor.widthPx.toFloat()
                    py = overshoot
                    preservedRatio = xRatio
                    axis = TeleportAxis.VERTICAL
                    source = neighbor
                    teleported = true
                    visited.add(source.monitorId)
                    continue
                }
                py = height
            }
            if (py < 0f) {
                val neighbor = if (teleportEnabled) neighborOf(source, layout, -1, 0) else null
                if (neighbor != null) {
                    val overshoot = -py
                    val xRatio = (px / width).coerceIn(0f, 1f)
                    px = xRatio * neighbor.widthPx.toFloat()
                    py = neighbor.heightPx.toFloat() - overshoot
                    preservedRatio = xRatio
                    axis = TeleportAxis.VERTICAL
                    source = neighbor
                    teleported = true
                    visited.add(source.monitorId)
                    continue
                }
                py = 0f
            }
            break
        }

        val finalWidth = source.widthPx.toFloat()
        val finalHeight = source.heightPx.toFloat()
        val clampedX = if (finalWidth <= 0f) 0f else px.coerceIn(0f, finalWidth)
        val clampedY = if (finalHeight <= 0f) 0f else py.coerceIn(0f, finalHeight)
        val cursor = VirtualCursor(
            monitorId = source.monitorId,
            xPx = clampedX,
            yPx = clampedY,
            xNormalized = if (finalWidth <= 0f) 0f else (clampedX / finalWidth).coerceIn(0f, 1f),
            yNormalized = if (finalHeight <= 0f) 0f else (clampedY / finalHeight).coerceIn(0f, 1f),
        )
        return CursorTeleportResult(
            cursor = cursor,
            fromMonitorId = start.monitorId,
            toMonitorId = source.monitorId,
            axis = axis,
            teleported = teleported,
            preservedRatio = preservedRatio,
            viaGazeJump = false,
            visitedMonitorIds = visited.toList(),
        )
    }

    /** Angular bounds of [panel] as seen from the user's eye. */
    fun boundsFor(panel: RemoteMonitorPanel): AngularBounds = AngularBounds(
        centerAzimuthDeg = panel.azimuthDeg,
        centerElevationDeg = panel.elevationDeg,
        halfWidthDeg = panel.angularWidthDeg / 2f,
        halfHeightDeg = panel.angularHeightDeg / 2f,
    )

    /**
     * Resolves a look ray (azimuth/elevation in headset degrees) to the panel
     * under the gaze. Returns the containing panel or, outside every panel,
     * the angularly nearest one. Returns null only when no panel is active.
     */
    fun panelAtGaze(
        panels: List<RemoteMonitorPanel>,
        azimuthDeg: Float,
        elevationDeg: Float,
    ): RemoteMonitorPanel? {
        if (panels.isEmpty()) return null
        val az = if (azimuthDeg.isFinite()) azimuthDeg else 0f
        val el = if (elevationDeg.isFinite()) elevationDeg else 0f
        val containing = panels.filter { boundsFor(it).contains(az, el) }
        if (containing.isNotEmpty()) {
            return containing.minByOrNull { panel ->
                abs(panel.azimuthDeg - az) + abs(panel.elevationDeg - el)
            }
        }
        return panels.minByOrNull { boundsFor(it).angularDistanceDeg(az, el) }
    }

    private fun neighborOf(
        source: VirtualDesktopPlacement,
        layout: List<VirtualDesktopPlacement>,
        rowDelta: Int,
        columnDelta: Int,
    ): VirtualDesktopPlacement? {
        if (rowDelta == 0) {
            return layout.firstOrNull {
                it.row == source.row && it.column == source.column + columnDelta
            }
        }
        val targetRow = layout.filter { it.row == source.row + rowDelta }
        if (targetRow.isEmpty()) return null
        return targetRow.minByOrNull { abs(it.column - source.column) }
    }
}

// ── Bandwidth / codec allocation ────────────────────────────────────────────

data class RemoteMonitorAllocation(
    val monitorId: String,
    val index: Int,
    val bitrateKbps: Int,
    val refreshHz: Int,
    val codec: RemoteVideoCodec,
    val tier: RemoteStreamTier,
    val bitrateShare: Float,
    val isGazed: Boolean,
    val staticTextOptimized: Boolean,
)

// ── Host spawn plan ─────────────────────────────────────────────────────────

data class VirtualDisplaySpawnSpec(
    val monitorId: String,
    val index: Int,
    val widthPx: Int,
    val heightPx: Int,
    val refreshHz: Int,
    val originXPx: Int,
    val originYPx: Int,
    val dpiScale: Float,
    val orientation: MonitorOrientation,
    val hostCommand: String,
)

data class RemoteSpawnPlan(
    val preset: RemoteDeskPreset?,
    val hostOs: HostOsKind,
    val protocol: RemoteProtocol,
    val hostName: String,
    val address: String,
    val desktopWidthPx: Int,
    val desktopHeightPx: Int,
    val virtualDisplays: List<VirtualDisplaySpawnSpec>,
    val protocolCommands: List<String>,
    val suggestedCodec: RemoteVideoCodec,
    val totalBitrateKbps: Int,
    val transportSummary: String,
)

// ── Observable state ────────────────────────────────────────────────────────

data class RemoteDeskState(
    val hostConfig: RemoteHostConfig = RemoteHostConfig(),
    val preset: RemoteDeskPreset? = null,
    val panels: List<RemoteMonitorPanel> = emptyList(),
    val placements: List<VirtualDesktopPlacement> = emptyList(),
    val gazedMonitorId: String? = null,
    val cursor: VirtualCursor? = null,
    val allocations: List<RemoteMonitorAllocation> = emptyList(),
    val spawnPlan: RemoteSpawnPlan? = null,
    val validation: RemoteDeskValidation = RemoteDeskValidation(
        valid = true,
        violations = emptyList(),
        monitorCount = 0,
    ),
    val gazeJumpCount: Int = 0,
    val lastTeleport: CursorTeleportResult? = null,
    val lastError: String? = null,
    val generation: Int = 0,
) {
    val protocol: RemoteProtocol get() = hostConfig.protocol
    val hostOs: HostOsKind get() = hostConfig.os
    val gazeJumpEnabled: Boolean get() = hostConfig.gazeJumpEnabled
    val totalBitrateKbps: Int get() = hostConfig.totalBitrateKbps

    val isSpawned: Boolean get() = panels.isNotEmpty()
    val monitorCount: Int get() = panels.size
    val desktopWidthPx: Int get() = placements.maxOfOrNull { it.rightPx } ?: 0
    val desktopHeightPx: Int get() = placements.maxOfOrNull { it.bottomPx } ?: 0

    val gazedMonitor: RemoteMonitorPanel?
        get() = panels.firstOrNull { it.id == gazedMonitorId }

    val gazedAllocation: RemoteMonitorAllocation?
        get() = allocations.firstOrNull { it.isGazed }

    val totalAllocatedBitrateKbps: Int
        get() = allocations.sumOf { it.bitrateKbps }

    fun panelById(id: String): RemoteMonitorPanel? = panels.firstOrNull { it.id == id }

    /** Looks up a monitor by its logical 1-based (or custom) index. */
    fun panelByIndex(index: Int): RemoteMonitorPanel? = panels.firstOrNull { it.index == index }

    fun allocationFor(monitorId: String): RemoteMonitorAllocation? =
        allocations.firstOrNull { it.monitorId == monitorId }

    fun placementFor(monitorId: String): VirtualDesktopPlacement? =
        placements.firstOrNull { it.monitorId == monitorId }
}

// ── Client ──────────────────────────────────────────────────────────────────

/**
 * Multi-monitor remote desktop spawner and seamless cursor/gaze router for
 * XREAL Aura.
 *
 * Spawns 1–5 simultaneous virtual displays on a Mac, Linux or Windows host via
 * Sunshine multi-stream, RDP MultiMon, VNC RFB or WebRTC Desk, routes pointer
 * motion continuously across every seam with ratio-preserving teleports
 * (portrait ↔ landscape included), and allocates the LAN Wi-Fi 7 bitrate so
 * the gazed monitor receives 60% of the budget at 120/90 Hz while peripheral
 * static-text monitors drop to 60/30 Hz codecs for Snapdragon Reality Elite
 * power and latency savings.
 */
class RemoteMultiMonitorClient(
    initialHost: RemoteHostConfig = RemoteHostConfig(),
) {
    private val _state = MutableStateFlow(
        RemoteDeskState(
            hostConfig = sanitizeHostConfig(initialHost),
            validation = idleValidation(),
        ),
    )
    val state: StateFlow<RemoteDeskState> = _state.asStateFlow()

    /** Synchronous snapshot of [state] for imperative callers. */
    val current: RemoteDeskState get() = _state.value

    /** Convenience constructor for a fresh host configuration. */
    constructor(
        hostOs: HostOsKind,
        protocol: RemoteProtocol = RemoteProtocol.SUNSHINE_MULTI_STREAM,
        totalBitrateKbps: Int = DEFAULT_TOTAL_BITRATE_KBPS,
        gazeJumpEnabled: Boolean = true,
    ) : this(
        RemoteHostConfig(
            os = hostOs,
            protocol = protocol,
            totalBitrateKbps = totalBitrateKbps,
            gazeJumpEnabled = gazeJumpEnabled,
        ),
    )

    // ── Host configuration ──────────────────────────────────────────────────

    fun configureHost(config: RemoteHostConfig): RemoteDeskState {
        val current = _state.value
        val sanitized = sanitizeHostConfig(config)
        if (sanitized == current.hostConfig) return current
        val allocations = if (current.panels.isEmpty()) {
            emptyList()
        } else {
            allocateBandwidth(
                panels = current.panels,
                gazedMonitorId = current.gazedMonitorId,
                totalBitrateKbps = sanitized.totalBitrateKbps,
                protocol = sanitized.protocol,
            )
        }
        val plan = if (current.panels.isEmpty()) {
            null
        } else {
            buildSpawnPlan(
                panels = current.panels,
                preset = current.preset,
                hostConfig = sanitized,
                allocations = allocations,
                placements = current.placements,
            )
        }
        val next = current.copy(
            hostConfig = sanitized,
            allocations = allocations,
            spawnPlan = plan,
            lastError = null,
        )
        _state.value = next
        return next
    }

    fun setProtocol(protocol: RemoteProtocol): RemoteDeskState =
        configureHost(_state.value.hostConfig.copy(protocol = protocol))

    fun setHostOs(os: HostOsKind): RemoteDeskState =
        configureHost(_state.value.hostConfig.copy(os = os))

    fun setTotalBitrateKbps(bitrateKbps: Int): RemoteDeskState =
        configureHost(_state.value.hostConfig.copy(totalBitrateKbps = bitrateKbps))

    fun setGazeJumpEnabled(enabled: Boolean): RemoteDeskState =
        configureHost(_state.value.hostConfig.copy(gazeJumpEnabled = enabled))

    // ── Spawning 1–5 virtual displays ───────────────────────────────────────

    fun spawnPreset(preset: RemoteDeskPreset): RemoteSpawnResult =
        spawnPanels(preset.createPanels(), preset)

    fun spawnPanels(
        panels: List<RemoteMonitorPanel>,
        preset: RemoteDeskPreset? = null,
    ): RemoteSpawnResult {
        val normalized = panels.map { normalizePanel(it) }
        val validation = validatePanels(normalized)
        if (!validation.valid) {
            val message = violationSummary(validation)
            _state.value = _state.value.copy(lastError = message)
            return RemoteSpawnResult(
                accepted = false,
                preset = preset,
                panels = normalized,
                validation = validation,
                plan = null,
                lastError = message,
            )
        }
        val current = _state.value
        val gazedId = resolveInitialGazeId(normalized, preset)
        val placements = RemoteDeskLayoutEngine.placements(normalized)
        val allocations = allocateBandwidth(
            panels = normalized,
            gazedMonitorId = gazedId,
            totalBitrateKbps = current.hostConfig.totalBitrateKbps,
            protocol = current.hostConfig.protocol,
        )
        val plan = buildSpawnPlan(
            panels = normalized,
            preset = preset,
            hostConfig = current.hostConfig,
            allocations = allocations,
            placements = placements,
        )
        val gazedPanel = normalized.firstOrNull { it.id == gazedId } ?: normalized.first()
        val cursor = cursorAtCenter(gazedPanel)
        _state.value = current.copy(
            preset = preset,
            panels = normalized,
            placements = placements,
            gazedMonitorId = gazedId,
            cursor = cursor,
            allocations = allocations,
            spawnPlan = plan,
            validation = validation,
            gazeJumpCount = 0,
            lastTeleport = null,
            lastError = null,
            generation = current.generation + 1,
        )
        return RemoteSpawnResult(
            accepted = true,
            preset = preset,
            panels = normalized,
            validation = validation,
            plan = plan,
        )
    }

    fun addPanel(panel: RemoteMonitorPanel): RemoteSpawnResult {
        val current = _state.value
        val normalized = normalizePanel(panel)
        val candidate = current.panels + normalized
        val validation = validatePanels(candidate)
        if (!validation.valid) {
            val message = violationSummary(validation)
            _state.value = current.copy(lastError = message)
            return RemoteSpawnResult(
                accepted = false,
                preset = null,
                panels = candidate,
                validation = validation,
                plan = null,
                lastError = message,
            )
        }
        val gazedId = current.gazedMonitorId
            ?.takeIf { id -> candidate.any { it.id == id } }
            ?: candidate.first().id
        val placements = RemoteDeskLayoutEngine.placements(candidate)
        val allocations = allocateBandwidth(
            panels = candidate,
            gazedMonitorId = gazedId,
            totalBitrateKbps = current.hostConfig.totalBitrateKbps,
            protocol = current.hostConfig.protocol,
        )
        val plan = buildSpawnPlan(
            panels = candidate,
            preset = null,
            hostConfig = current.hostConfig,
            allocations = allocations,
            placements = placements,
        )
        val cursor = current.cursor
            ?.takeIf { c -> candidate.any { it.id == c.monitorId } }
            ?: cursorAtCenter(candidate.first { it.id == gazedId })
        _state.value = current.copy(
            preset = null,
            panels = candidate,
            placements = placements,
            gazedMonitorId = gazedId,
            cursor = cursor,
            allocations = allocations,
            spawnPlan = plan,
            validation = validation,
            lastError = null,
            generation = current.generation + 1,
        )
        return RemoteSpawnResult(
            accepted = true,
            preset = null,
            panels = candidate,
            validation = validation,
            plan = plan,
        )
    }

    fun removePanel(monitorId: String): Boolean {
        val current = _state.value
        val id = monitorId.trim()
        if (current.panels.none { it.id == id }) {
            _state.value = current.copy(lastError = "Monitor '$id' is not active")
            return false
        }
        val remaining = current.panels.filterNot { it.id == id }
        if (remaining.isEmpty()) {
            _state.value = current.copy(
                preset = null,
                panels = emptyList(),
                placements = emptyList(),
                gazedMonitorId = null,
                cursor = null,
                allocations = emptyList(),
                spawnPlan = null,
                validation = idleValidation(),
                lastTeleport = null,
                lastError = null,
                generation = current.generation + 1,
            )
            return true
        }
        val gazedId = current.gazedMonitorId
            ?.takeIf { g -> remaining.any { it.id == g } }
            ?: remaining.first().id
        val placements = RemoteDeskLayoutEngine.placements(remaining)
        val allocations = allocateBandwidth(
            panels = remaining,
            gazedMonitorId = gazedId,
            totalBitrateKbps = current.hostConfig.totalBitrateKbps,
            protocol = current.hostConfig.protocol,
        )
        val plan = buildSpawnPlan(
            panels = remaining,
            preset = null,
            hostConfig = current.hostConfig,
            allocations = allocations,
            placements = placements,
        )
        val survivingCursor = current.cursor?.takeIf { c ->
            c.monitorId != id && remaining.any { r -> r.id == c.monitorId }
        }
        val cursor = survivingCursor ?: cursorAtCenter(remaining.first { it.id == gazedId })
        _state.value = current.copy(
            preset = null,
            panels = remaining,
            placements = placements,
            gazedMonitorId = gazedId,
            cursor = cursor,
            allocations = allocations,
            spawnPlan = plan,
            validation = validatePanels(remaining),
            lastError = null,
            generation = current.generation + 1,
        )
        return true
    }

    fun clearDesk() {
        val current = _state.value
        _state.value = current.copy(
            preset = null,
            panels = emptyList(),
            placements = emptyList(),
            gazedMonitorId = null,
            cursor = null,
            allocations = emptyList(),
            spawnPlan = null,
            validation = idleValidation(),
            gazeJumpCount = 0,
            lastTeleport = null,
            lastError = null,
            generation = current.generation + 1,
        )
    }

    // ── Gaze tracking & optional gaze-jump cursor ───────────────────────────

    fun gazeAt(monitorId: String): Boolean {
        val current = _state.value
        val id = monitorId.trim()
        val target = current.panels.firstOrNull { it.id == id }
        if (target == null) {
            _state.value = current.copy(lastError = "Monitor '$id' is not active")
            return false
        }
        if (current.gazedMonitorId == id) return true
        val allocations = allocateBandwidth(
            panels = current.panels,
            gazedMonitorId = id,
            totalBitrateKbps = current.hostConfig.totalBitrateKbps,
            protocol = current.hostConfig.protocol,
        )
        val plan = buildSpawnPlan(
            panels = current.panels,
            preset = current.preset,
            hostConfig = current.hostConfig,
            allocations = allocations,
            placements = current.placements,
        )
        _state.value = current.copy(
            gazedMonitorId = id,
            allocations = allocations,
            spawnPlan = plan,
            lastError = null,
        )
        return true
    }

    /** Selects the panel the user is looking at from gaze azimuth/elevation. */
    fun gazeAtAngles(azimuthDeg: Float, elevationDeg: Float): RemoteMonitorPanel? {
        val current = _state.value
        val panel = RemoteDeskLayoutEngine.panelAtGaze(current.panels, azimuthDeg, elevationDeg)
            ?: return null
        if (panel.id != current.gazedMonitorId) {
            gazeAt(panel.id)
        }
        return panel
    }

    fun cycleGaze(step: Int = 1): String? {
        val current = _state.value
        if (current.panels.isEmpty() || step == 0) return current.gazedMonitorId
        val ordered = current.placements.sortedWith(
            compareBy<VirtualDesktopPlacement> { it.row }.thenBy { it.column },
        )
        if (ordered.isEmpty()) return null
        val currentIndex = ordered.indexOfFirst { it.monitorId == current.gazedMonitorId }
            .let { if (it < 0) 0 else it }
        val size = ordered.size
        val nextIndex = ((currentIndex + step) % size + size) % size
        val nextId = ordered[nextIndex].monitorId
        gazeAt(nextId)
        return nextId
    }

    /**
     * Optional gaze-jump modifier tap: instantly warps the host pointer to
     * the center of the currently gazed monitor (e.g. look at Monitor 4 and
     * tap Meta). Returns null when disabled or no desk is spawned.
     */
    fun gazeJump(): CursorTeleportResult? {
        val current = _state.value
        if (!current.gazeJumpEnabled) {
            _state.value = current.copy(lastError = "Gaze-jump cursor is disabled")
            return null
        }
        val target = current.gazedMonitor
        if (target == null) {
            _state.value = current.copy(lastError = "No gazed monitor is active")
            return null
        }
        val previous = current.cursor
        val cursor = cursorAtCenter(target)
        val fromId = previous?.monitorId ?: target.id
        val moved = previous == null ||
            previous.monitorId != target.id ||
            abs(previous.xPx - cursor.xPx) > 0.001f ||
            abs(previous.yPx - cursor.yPx) > 0.001f
        val result = CursorTeleportResult(
            cursor = cursor,
            fromMonitorId = fromId,
            toMonitorId = target.id,
            axis = TeleportAxis.NONE,
            teleported = moved,
            preservedRatio = 0.5f,
            viaGazeJump = true,
            visitedMonitorIds = if (fromId == target.id) {
                listOf(target.id)
            } else {
                listOf(fromId, target.id)
            },
        )
        _state.value = current.copy(
            cursor = cursor,
            lastTeleport = result,
            gazeJumpCount = current.gazeJumpCount + 1,
            lastError = null,
        )
        return result
    }

    /** Handles a gaze-jump modifier button press; releases are ignored. */
    fun onModifierTap(pressed: Boolean = true): CursorTeleportResult? =
        if (pressed) gazeJump() else null

    /** Combined gaze-warp router: updates gazed monitor, optionally jumps. */
    fun routeGazeAndMaybeJump(
        azimuthDeg: Float,
        elevationDeg: Float,
        modifierPressed: Boolean = false,
    ): CursorTeleportResult? {
        gazeAtAngles(azimuthDeg, elevationDeg)
        return if (modifierPressed) gazeJump() else null
    }

    // ── Seamless cross-monitor cursor teleport ──────────────────────────────

    fun moveCursorTo(
        monitorId: String,
        xNormalized: Float,
        yNormalized: Float,
    ): CursorTeleportResult? {
        val current = _state.value
        if (current.panels.isEmpty()) {
            _state.value = current.copy(lastError = "No remote monitors are active")
            return null
        }
        val id = monitorId.trim()
        val result = RemoteDeskLayoutEngine.routeCursor(
            panels = current.panels,
            monitorId = id,
            xNormalized = xNormalized,
            yNormalized = yNormalized,
            teleportEnabled = true,
        )
        if (result == null) {
            _state.value = current.copy(lastError = "Monitor '$id' is not active")
            return null
        }
        _state.value = current.copy(
            cursor = result.cursor,
            lastTeleport = result,
            lastError = null,
        )
        return result
    }

    /** Alias for [moveCursorTo] using continuous local coordinates. */
    fun moveCursor(
        monitorId: String,
        xNormalized: Float,
        yNormalized: Float,
    ): CursorTeleportResult? = moveCursorTo(monitorId, xNormalized, yNormalized)

    /** Moves the pointer by a normalized delta relative to its current panel. */
    fun moveCursorBy(
        deltaXNormalized: Float,
        deltaYNormalized: Float,
    ): CursorTeleportResult? {
        val current = _state.value
        if (current.panels.isEmpty()) return null
        val cursor = current.cursor
            ?: current.gazedMonitor?.let { cursorAtCenter(it) }
            ?: return null
        val dx = if (deltaXNormalized.isFinite()) deltaXNormalized else 0f
        val dy = if (deltaYNormalized.isFinite()) deltaYNormalized else 0f
        return moveCursorTo(
            cursor.monitorId,
            cursor.xNormalized + dx,
            cursor.yNormalized + dy,
        )
    }

    /** Explicitly warps the pointer to a monitor-local normalized position. */
    fun teleportCursorToMonitor(
        monitorId: String,
        xNormalized: Float = 0.5f,
        yNormalized: Float = 0.5f,
    ): CursorTeleportResult? {
        val current = _state.value
        val panel = current.panels.firstOrNull { it.id == monitorId.trim() }
        if (panel == null) {
            _state.value = current.copy(lastError = "Monitor '${monitorId.trim()}' is not active")
            return null
        }
        val u = if (xNormalized.isFinite()) xNormalized.coerceIn(0f, 1f) else 0.5f
        val v = if (yNormalized.isFinite()) yNormalized.coerceIn(0f, 1f) else 0.5f
        val cursor = VirtualCursor(
            monitorId = panel.id,
            xPx = u * panel.widthPx.toFloat(),
            yPx = v * panel.heightPx.toFloat(),
            xNormalized = if (panel.widthPx > 0) u else 0f,
            yNormalized = if (panel.heightPx > 0) v else 0f,
        )
        val previous = current.cursor
        val fromId = previous?.monitorId ?: panel.id
        val result = CursorTeleportResult(
            cursor = cursor,
            fromMonitorId = fromId,
            toMonitorId = panel.id,
            axis = TeleportAxis.DIRECT,
            teleported = fromId != panel.id || previous?.xPx != cursor.xPx || previous?.yPx != cursor.yPx,
            preservedRatio = 0.5f,
            viaGazeJump = false,
            visitedMonitorIds = if (fromId == panel.id) listOf(panel.id) else listOf(fromId, panel.id),
        )
        _state.value = current.copy(
            cursor = cursor,
            lastTeleport = result,
            lastError = null,
        )
        return result
    }

    // ── Validation surface ──────────────────────────────────────────────────

    fun validate(panels: List<RemoteMonitorPanel>): RemoteDeskValidation =
        validatePanels(panels)

    // ── Companion pure helpers ──────────────────────────────────────────────

    companion object {
        const val MIN_MONITORS: Int = 1
        const val MAX_MONITORS: Int = 5

        const val MIN_TOTAL_BITRATE_KBPS: Int = 20_000
        const val MAX_TOTAL_BITRATE_KBPS: Int = 2_000_000
        const val DEFAULT_TOTAL_BITRATE_KBPS: Int = 240_000

        /** Share of the aggregate LAN budget reserved for the gazed monitor. */
        const val GAZE_BITRATE_SHARE_PERCENT: Int = 60

        const val HERO_REFRESH_HZ: Int = 120
        const val HERO_FALLBACK_REFRESH_HZ: Int = 90
        const val NEAR_PERIPHERAL_REFRESH_HZ: Int = 60
        const val FAR_PERIPHERAL_REFRESH_HZ: Int = 30
        const val MIN_REFRESH_HZ: Int = 24
        const val MAX_REFRESH_HZ: Int = 120

        const val MIN_DPI_SCALE: Float = 0.5f
        const val MAX_DPI_SCALE: Float = 4.0f
        const val MIN_PANEL_DIMENSION_PX: Int = 480
        const val MAX_PANEL_DIMENSION_PX: Int = 7680

        fun sanitizeHostConfig(config: RemoteHostConfig): RemoteHostConfig = config.copy(
            hostName = config.hostName.trim(),
            address = config.address.trim(),
            totalBitrateKbps = sanitizeTotalBitrate(config.totalBitrateKbps),
        )

        fun sanitizeTotalBitrate(bitrateKbps: Int): Int =
            bitrateKbps.coerceIn(MIN_TOTAL_BITRATE_KBPS, MAX_TOTAL_BITRATE_KBPS)

        fun validatePanels(panels: List<RemoteMonitorPanel>): RemoteDeskValidation {
            val violations = mutableListOf<RemoteDeskViolation>()
            if (panels.isEmpty()) violations.add(RemoteDeskViolation.NO_MONITORS)
            if (panels.size > MAX_MONITORS) violations.add(RemoteDeskViolation.TOO_MANY_MONITORS)
            val ids = mutableSetOf<String>()
            val indices = mutableSetOf<Int>()
            for (panel in panels) {
                if (panel.id.isBlank()) violations.add(RemoteDeskViolation.INVALID_MONITOR_ID)
                if (!ids.add(panel.id)) violations.add(RemoteDeskViolation.DUPLICATE_MONITOR_ID)
                if (panel.index < 0) violations.add(RemoteDeskViolation.INVALID_MONITOR_INDEX)
                if (!indices.add(panel.index)) violations.add(RemoteDeskViolation.DUPLICATE_MONITOR_INDEX)
                if (panel.widthPx < MIN_PANEL_DIMENSION_PX ||
                    panel.heightPx < MIN_PANEL_DIMENSION_PX ||
                    panel.widthPx > MAX_PANEL_DIMENSION_PX ||
                    panel.heightPx > MAX_PANEL_DIMENSION_PX
                ) {
                    violations.add(RemoteDeskViolation.INVALID_RESOLUTION)
                }
                if (panel.refreshHz !in MIN_REFRESH_HZ..MAX_REFRESH_HZ) {
                    violations.add(RemoteDeskViolation.INVALID_REFRESH_RATE)
                }
                if (!panel.dpiScale.isFinite() ||
                    panel.dpiScale < MIN_DPI_SCALE ||
                    panel.dpiScale > MAX_DPI_SCALE
                ) {
                    violations.add(RemoteDeskViolation.INVALID_DPI_SCALE)
                }
                if (!panel.physicalWidthMeters.isFinite() ||
                    panel.physicalWidthMeters < AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS ||
                    panel.physicalWidthMeters > AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS
                ) {
                    violations.add(RemoteDeskViolation.INVALID_PHYSICAL_WIDTH)
                }
                if (!panel.distanceMeters.isFinite() ||
                    panel.distanceMeters < AuraHardwareProfile.MIN_RADIUS_METERS ||
                    panel.distanceMeters > AuraHardwareProfile.MAX_RADIUS_METERS
                ) {
                    violations.add(RemoteDeskViolation.INVALID_DISTANCE)
                }
                if (!panel.curvatureDeg.isFinite() ||
                    panel.curvatureDeg < AuraHardwareProfile.MIN_CURVE_DEG ||
                    panel.curvatureDeg > AuraHardwareProfile.MAX_CURVE_DEG
                ) {
                    violations.add(RemoteDeskViolation.INVALID_CURVATURE)
                }
                if (!panel.azimuthDeg.isFinite() || abs(panel.azimuthDeg) > 180f) {
                    violations.add(RemoteDeskViolation.INVALID_AZIMUTH)
                }
                if (!panel.elevationDeg.isFinite() || panel.elevationDeg < -90f || panel.elevationDeg > 90f) {
                    violations.add(RemoteDeskViolation.INVALID_ELEVATION)
                }
            }
            val distinct = violations.distinct()
            return RemoteDeskValidation(
                valid = distinct.isEmpty(),
                violations = distinct,
                monitorCount = panels.size,
            )
        }

        /**
         * Distributes the aggregate LAN Wi-Fi 7 bitrate across active panels:
         * the gazed monitor receives 60% (100% when it is the only panel) and
         * the remaining 40% is split evenly among peripheral monitors. The
         * gaze hero gets 120 Hz (or 90 Hz when host protocol / panel caps it),
         * adjacent peripherals get 60 Hz, and far peripherals drop to 30 Hz for
         * crisp static text and large Snapdragon Reality Elite power savings.
         */
        fun allocateBandwidth(
            panels: List<RemoteMonitorPanel>,
            gazedMonitorId: String?,
            totalBitrateKbps: Int = DEFAULT_TOTAL_BITRATE_KBPS,
            protocol: RemoteProtocol = RemoteProtocol.SUNSHINE_MULTI_STREAM,
        ): List<RemoteMonitorAllocation> {
            if (panels.isEmpty()) return emptyList()
            val total = sanitizeTotalBitrate(totalBitrateKbps)
            val resolvedGazeId = panels.firstOrNull { it.id == gazedMonitorId }?.id
                ?: panels.first().id
            val layout = RemoteDeskLayoutEngine.placements(panels)
            val positions = layout.associateBy { it.monitorId }
            val focusPosition = positions[resolvedGazeId]
            val panelCount = panels.size
            val peripheralCount = panelCount - 1
            val focusedBudget: Int
            val perPeripheralBudget: Int
            val extraBudget: Int
            if (peripheralCount <= 0) {
                focusedBudget = total
                perPeripheralBudget = 0
                extraBudget = 0
            } else {
                focusedBudget = ((total.toLong() * GAZE_BITRATE_SHARE_PERCENT) / 100L).toInt()
                val remaining = total - focusedBudget
                perPeripheralBudget = remaining / peripheralCount
                extraBudget = remaining - perPeripheralBudget * peripheralCount
            }
            var peripheralOrdinal = 0
            return panels.map { panel ->
                val isGazed = panel.id == resolvedGazeId
                val position = positions[panel.id]
                val layoutDistance = if (focusPosition == null || position == null) {
                    0
                } else {
                    abs(position.row - focusPosition.row) + abs(position.column - focusPosition.column)
                }
                val tier = when {
                    isGazed -> RemoteStreamTier.GAZE_HERO
                    layoutDistance <= 1 -> RemoteStreamTier.NEAR_PERIPHERAL
                    else -> RemoteStreamTier.FAR_PERIPHERAL
                }
                val bitrateKbps = if (isGazed) {
                    focusedBudget
                } else {
                    val ordinal = peripheralOrdinal
                    peripheralOrdinal += 1
                    perPeripheralBudget + if (ordinal < extraBudget) 1 else 0
                }
                val cap = minOf(panel.refreshHz, protocol.maxRefreshHz).coerceAtLeast(MIN_REFRESH_HZ)
                val refreshHz = when (tier) {
                    RemoteStreamTier.GAZE_HERO -> heroRefreshFor(cap)
                    RemoteStreamTier.NEAR_PERIPHERAL -> peripheralRefreshFor(cap, near = true)
                    RemoteStreamTier.FAR_PERIPHERAL -> peripheralRefreshFor(cap, near = false)
                }
                RemoteMonitorAllocation(
                    monitorId = panel.id,
                    index = panel.index,
                    bitrateKbps = bitrateKbps,
                    refreshHz = refreshHz,
                    codec = codecFor(protocol, tier),
                    tier = tier,
                    bitrateShare = bitrateKbps.toFloat() / total.toFloat(),
                    isGazed = isGazed,
                    staticTextOptimized = tier != RemoteStreamTier.GAZE_HERO,
                )
            }
        }

        fun codecFor(protocol: RemoteProtocol, tier: RemoteStreamTier): RemoteVideoCodec =
            when (protocol) {
                RemoteProtocol.SUNSHINE_MULTI_STREAM -> when (tier) {
                    RemoteStreamTier.GAZE_HERO -> RemoteVideoCodec.AV1
                    RemoteStreamTier.NEAR_PERIPHERAL,
                    RemoteStreamTier.FAR_PERIPHERAL,
                    -> RemoteVideoCodec.HEVC
                }
                RemoteProtocol.RDP_MULTIMON -> when (tier) {
                    RemoteStreamTier.GAZE_HERO -> RemoteVideoCodec.HEVC
                    RemoteStreamTier.NEAR_PERIPHERAL,
                    RemoteStreamTier.FAR_PERIPHERAL,
                    -> RemoteVideoCodec.H264
                }
                RemoteProtocol.VNC_RFB -> RemoteVideoCodec.H264
                RemoteProtocol.WEBRTC_DESK -> when (tier) {
                    RemoteStreamTier.GAZE_HERO -> RemoteVideoCodec.AV1
                    RemoteStreamTier.NEAR_PERIPHERAL -> RemoteVideoCodec.HEVC
                    RemoteStreamTier.FAR_PERIPHERAL -> RemoteVideoCodec.H264
                }
            }

        fun suggestedCodecFor(protocol: RemoteProtocol): RemoteVideoCodec =
            codecFor(protocol, RemoteStreamTier.GAZE_HERO)

        fun centerCursor(panel: RemoteMonitorPanel): VirtualCursor = VirtualCursor(
            monitorId = panel.id,
            xPx = panel.widthPx / 2f,
            yPx = panel.heightPx / 2f,
            xNormalized = if (panel.widthPx > 0) 0.5f else 0f,
            yNormalized = if (panel.heightPx > 0) 0.5f else 0f,
        )

        fun buildSpawnPlan(
            panels: List<RemoteMonitorPanel>,
            preset: RemoteDeskPreset?,
            hostConfig: RemoteHostConfig,
            allocations: List<RemoteMonitorAllocation>,
            placements: List<VirtualDesktopPlacement>,
        ): RemoteSpawnPlan {
            val sanitized = sanitizeHostConfig(hostConfig)
            val layout = if (placements.isEmpty()) {
                RemoteDeskLayoutEngine.placements(panels)
            } else {
                placements
            }
            val placementById = layout.associateBy { it.monitorId }
            val allocationById = allocations.associateBy { it.monitorId }
            val desktopWidth = layout.maxOfOrNull { it.rightPx } ?: 0
            val desktopHeight = layout.maxOfOrNull { it.bottomPx } ?: 0
            val virtualDisplays = panels.map { panel ->
                val placement = placementById[panel.id]
                val originX = placement?.originXPx ?: 0
                val originY = placement?.originYPx ?: 0
                VirtualDisplaySpawnSpec(
                    monitorId = panel.id,
                    index = panel.index,
                    widthPx = panel.widthPx,
                    heightPx = panel.heightPx,
                    refreshHz = panel.refreshHz,
                    originXPx = originX,
                    originYPx = originY,
                    dpiScale = panel.dpiScale,
                    orientation = panel.orientation,
                    hostCommand = hostCommandFor(sanitized.os, panel, originX, originY),
                )
            }
            val protocolCommands = buildProtocolCommands(
                panels = panels,
                config = sanitized,
                allocations = allocationById,
                placements = layout,
            )
            val heroRefresh = allocations.firstOrNull { it.isGazed }?.refreshHz
                ?: heroRefreshFor(minOf(panels.maxOfOrNull { it.refreshHz } ?: HERO_REFRESH_HZ, sanitized.protocol.maxRefreshHz))
            val nearHz = allocations.count { it.tier == RemoteStreamTier.NEAR_PERIPHERAL }
            val farHz = allocations.count { it.tier == RemoteStreamTier.FAR_PERIPHERAL }
            val summary = buildString {
                append("Wi-Fi 7 LAN · ")
                append(sanitized.totalBitrateKbps / 1000)
                append(" Mbps aggregate · ")
                append(panels.size)
                append(" virtual displays · gazed ")
                append(heroRefresh)
                append(" Hz @ ")
                append(GAZE_BITRATE_SHARE_PERCENT)
                append("%")
                if (nearHz > 0) {
                    append(" · ")
                    append(nearHz)
                    append("× 60 Hz near")
                }
                if (farHz > 0) {
                    append(" · ")
                    append(farHz)
                    append("× 30 Hz far")
                }
            }
            return RemoteSpawnPlan(
                preset = preset,
                hostOs = sanitized.os,
                protocol = sanitized.protocol,
                hostName = sanitized.hostName,
                address = sanitized.address,
                desktopWidthPx = desktopWidth,
                desktopHeightPx = desktopHeight,
                virtualDisplays = virtualDisplays,
                protocolCommands = protocolCommands,
                suggestedCodec = suggestedCodecFor(sanitized.protocol),
                totalBitrateKbps = sanitized.totalBitrateKbps,
                transportSummary = summary,
            )
        }

        private fun heroRefreshFor(cap: Int): Int = when {
            cap >= HERO_REFRESH_HZ -> HERO_REFRESH_HZ
            cap >= HERO_FALLBACK_REFRESH_HZ -> HERO_FALLBACK_REFRESH_HZ
            cap >= NEAR_PERIPHERAL_REFRESH_HZ -> NEAR_PERIPHERAL_REFRESH_HZ
            else -> cap.coerceAtLeast(MIN_REFRESH_HZ)
        }

        private fun peripheralRefreshFor(cap: Int, near: Boolean): Int {
            val target = if (near) NEAR_PERIPHERAL_REFRESH_HZ else FAR_PERIPHERAL_REFRESH_HZ
            return if (cap >= target) target else cap.coerceAtLeast(MIN_REFRESH_HZ)
        }

        private fun hostCommandFor(
            os: HostOsKind,
            panel: RemoteMonitorPanel,
            originX: Int,
            originY: Int,
        ): String {
            val displayName = safeDisplayName(panel.id)
            val widthMm = (panel.physicalWidthMeters * 1000f).roundToInt().coerceAtLeast(1)
            val heightMm = (panel.heightMeters * 1000f).roundToInt().coerceAtLeast(1)
            return when (os) {
                HostOsKind.MACOS ->
                    "betterdisplaycli virtual --name $displayName --resolution ${panel.widthPx}x${panel.heightPx}@${panel.refreshHz} " +
                        "--origin $originX,$originY --scale ${panel.dpiScale}"
                HostOsKind.LINUX ->
                    "xrandr --setmonitor $displayName ${panel.widthPx}/${widthMm}x${panel.heightPx}/${heightMm}+$originX+$originY none"
                HostOsKind.WINDOWS ->
                    "iddcx-virtual-display --name $displayName --width ${panel.widthPx} --height ${panel.heightPx} " +
                        "--refresh ${panel.refreshHz} --x $originX --y $originY --dpi ${(panel.dpiScale * 100f).roundToInt()}%"
            }
        }

        private fun buildProtocolCommands(
            panels: List<RemoteMonitorPanel>,
            config: RemoteHostConfig,
            allocations: Map<String, RemoteMonitorAllocation>,
            placements: List<VirtualDesktopPlacement>,
        ): List<String> {
            val address = config.address.ifBlank { "aura-host.local" }
            val placementById = placements.associateBy { it.monitorId }
            return when (config.protocol) {
                RemoteProtocol.SUNSHINE_MULTI_STREAM -> panels.map { panel ->
                    val allocation = allocations[panel.id]
                    val codec = allocation?.codec ?: suggestedCodecFor(config.protocol)
                    val hz = allocation?.refreshHz ?: panel.refreshHz
                    val bitrate = allocation?.bitrateKbps ?: 0
                    "sunshine --host $address:${RemoteProtocol.SUNSHINE_MULTI_STREAM.defaultPort} " +
                        "--display ${panel.id} --width ${panel.widthPx} --height ${panel.heightPx} " +
                        "--fps $hz --bitrate $bitrate --codec ${codec.wireName}"
                }
                RemoteProtocol.RDP_MULTIMON -> panels.map { panel ->
                    val placement = placementById[panel.id]
                    val hz = allocations[panel.id]?.refreshHz ?: panel.refreshHz
                    "xfreerdp /v:$address /multimon " +
                        "/monitor:${panel.id}:${panel.widthPx}x${panel.heightPx}@${placement?.originXPx ?: 0},${placement?.originYPx ?: 0} " +
                        "/fps:$hz"
                }
                RemoteProtocol.VNC_RFB -> panels.mapIndexed { ordinal, panel ->
                    val port = RemoteProtocol.VNC_RFB.defaultPort + ordinal
                    "vncserver -geometry ${panel.widthPx}x${panel.heightPx} -depth 24 " +
                        "-rfbport $port -desktop ${panel.id}"
                }
                RemoteProtocol.WEBRTC_DESK -> panels.map { panel ->
                    val allocation = allocations[panel.id]
                    val codec = allocation?.codec ?: suggestedCodecFor(config.protocol)
                    val hz = allocation?.refreshHz ?: panel.refreshHz
                    val bitrate = allocation?.bitrateKbps ?: 0
                    "webrtc-desk --signal https://$address:${RemoteProtocol.WEBRTC_DESK.defaultPort}/desk " +
                        "--monitor ${panel.id} --size ${panel.widthPx}x${panel.heightPx} " +
                        "--fps $hz --max-bitrate $bitrate --codec ${codec.wireName}"
                }
            }
        }

        private fun safeDisplayName(raw: String): String =
            raw.trim().map { ch ->
                if (ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.') ch else '-'
            }.joinToString("").ifBlank { "aura-display" }

        private fun normalizePanel(panel: RemoteMonitorPanel): RemoteMonitorPanel = panel.copy(
            id = panel.id.trim(),
            label = panel.label.trim(),
        )

        private fun resolveInitialGazeId(
            panels: List<RemoteMonitorPanel>,
            preset: RemoteDeskPreset?,
        ): String {
            if (preset != null) {
                panels.firstOrNull { it.index == preset.primaryIndex }?.let { return it.id }
            }
            return panels.first().id
        }

        private fun cursorAtCenter(panel: RemoteMonitorPanel): VirtualCursor = centerCursor(panel)

        private fun idleValidation(): RemoteDeskValidation = RemoteDeskValidation(
            valid = true,
            violations = emptyList(),
            monitorCount = 0,
        )

        private fun violationSummary(validation: RemoteDeskValidation): String =
            if (validation.violations.isEmpty()) {
                "Invalid remote desk configuration"
            } else {
                "Invalid remote desk configuration: " + validation.violations.joinToString(", ")
            }
    }
}
