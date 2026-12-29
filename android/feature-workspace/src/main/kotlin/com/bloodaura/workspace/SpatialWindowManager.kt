package com.bloodaura.workspace

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowLod
import com.bloodaura.core.protocol.WindowSlot
import com.bloodaura.core.protocol.WorkspaceLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import kotlin.math.abs

/** State owned by [SpatialWindowManager]. */
data class WindowManagerState(
    val windows: List<SpatialWindow> = emptyList(),
    val focusedWindowId: String? = null,
    val layout: WorkspaceLayout = WorkspaceLayout.PANORAMIC_ARC,
    val layoutRadiusMeters: Float = WorkspaceLayout.PANORAMIC_ARC.defaultRadiusMeters,
    val layoutCurvatureDeg: Float = WorkspaceLayout.PANORAMIC_ARC.defaultCurvatureDeg,
    val activeWorldId: String? = null,
) {
    val focusedWindow: SpatialWindow?
        get() = windows.firstOrNull { it.id == focusedWindowId } ?: windows.firstOrNull { it.focused }
}

data class OpenWindowRequest(
    val title: String,
    val kind: WindowKind,
    val target: String,
    val slot: WindowSlot = WindowSlot.AUTO,
    val widthMeters: Float? = null,
    val aspectRatio: Float? = null,
    val curveDeg: Float? = null,
    val worldId: String? = null,
    val immersive: Boolean = false,
)

data class ArrangeOutcome(
    val layout: WorkspaceLayout,
    val radiusMeters: Float,
    val curvatureDeg: Float,
    val arrangedCount: Int,
    val skippedPinnedIds: List<String>,
)

/**
 * Unlimited multi-app spatial canvas manager.
 *
 * - Opens as many windows as the user wants (12+ simultaneous Android apps,
 *   web panels, DP-In feeds, media players and Blood XR worlds).
 * - Re-solves ergonomic placement through [SpatialLayoutEngine] on every
 *   structural change while respecting world-pinned panels.
 * - Keeps the Snapdragon Reality Elite puck responsive with off-FOV LOD
 *   hibernation: at most [maxResidentWindows] full-rate windows and a small
 *   reduced-rate allowance stay resident; the rest are frozen (`HIBERNATED`).
 */
class SpatialWindowManager(
    private val layoutEngine: SpatialLayoutEngine = SpatialLayoutEngine(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { "win-" + UUID.randomUUID().toString().take(8) },
    /** Maximum number of FULL-rate resident windows (including focused/pinned). */
    val maxResidentWindows: Int = AuraHardwareProfile.DEFAULT_RESIDENT_WINDOW_BUDGET,
    /** Extra REDUCED-rate in-FOV windows tolerated above the full-rate budget. */
    val reducedWindowAllowance: Int = 3,
) {
    private val _state = MutableStateFlow(WindowManagerState())
    val state: StateFlow<WindowManagerState> = _state

    val windows: List<SpatialWindow> get() = _state.value.windows

    val focusedWindow: SpatialWindow? get() = _state.value.focusedWindow

    // ── Opening ──────────────────────────────────────────────────────────────

    fun openWindow(
        request: OpenWindowRequest,
        nowMillis: Long = clock(),
    ): SpatialWindow {
        val current = _state.value
        val width = (request.widthMeters?.takeUnless { it.isNaN() } ?: when (request.kind) {
            WindowKind.DP_IN_STREAM -> 1.6f
            WindowKind.BLOOD_XR_WORLD -> 1.25f
            WindowKind.MEDIA_PLAYER -> 0.92f
            else -> AuraHardwareProfile.DEFAULT_WINDOW_WIDTH_METERS
        }).coerceIn(
            AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS,
            AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS,
        )
        val aspect = (request.aspectRatio?.takeUnless { it.isNaN() } ?: when (request.kind) {
            WindowKind.DP_IN_STREAM -> 16f / 9f
            WindowKind.BLOOD_XR_WORLD -> 16f / 9f
            WindowKind.MEDIA_PLAYER -> 16f / 9f
            else -> AuraHardwareProfile.DEFAULT_ASPECT_RATIO
        }).coerceIn(
            AuraHardwareProfile.MIN_ASPECT_RATIO,
            AuraHardwareProfile.MAX_ASPECT_RATIO,
        )
        val curve = (request.curveDeg?.takeUnless { it.isNaN() } ?: current.layoutCurvatureDeg).coerceIn(
            AuraHardwareProfile.MIN_CURVE_DEG,
            AuraHardwareProfile.MAX_CURVE_DEG,
        )
        val newWindow = SpatialWindow(
            id = idGenerator(),
            title = request.title,
            kind = request.kind,
            target = request.target,
            pose = SpatialPose.fromSpherical(
                yawDeg = 0f,
                elevationDeg = 0f,
                radiusMeters = current.layoutRadiusMeters.coerceIn(
                    AuraHardwareProfile.MIN_RADIUS_METERS,
                    AuraHardwareProfile.MAX_RADIUS_METERS,
                ),
                widthMeters = width,
                aspectRatio = aspect,
                curveDeg = curve,
            ),
            anchorMode = AnchorMode.WORLD_6DOF,
            pinned = false,
            minimized = false,
            focused = true,
            audioFocus = true,
            lod = WindowLod.FULL,
            worldId = request.worldId,
            immersive = request.immersive,
            slotLabel = request.slot.wire,
            createdAtMillis = nowMillis,
            lastFocusedAtMillis = nowMillis,
        )

        val withNew = current.windows + newWindow
        val focusedIndex = withNew.lastIndex
        val solved = solveAndApply(
            layout = current.layout,
            radiusMeters = current.layoutRadiusMeters,
            curvatureDeg = current.layoutCurvatureDeg,
            windows = withNew,
            focusedIndex = focusedIndex,
            preservePinned = true,
        )
        val slotAdjustedBase = applySlotOverride(solved, focusedIndex, request.slot, current.layoutRadiusMeters)
        // Honor an explicit per-window curve override from `open_app`.
        val explicitCurve = request.curveDeg?.takeUnless { it.isNaN() }?.coerceIn(
            AuraHardwareProfile.MIN_CURVE_DEG,
            AuraHardwareProfile.MAX_CURVE_DEG,
        )
        val slotAdjusted = if (explicitCurve != null) {
            val focusedWindow = slotAdjustedBase[focusedIndex]
            if (focusedWindow.pose.curveDeg == explicitCurve) {
                slotAdjustedBase
            } else {
                slotAdjustedBase.replaceAt(
                    focusedIndex,
                    focusedWindow.copy(pose = focusedWindow.pose.copy(curveDeg = explicitCurve)),
                )
            }
        } else {
            slotAdjustedBase
        }

        val focusId = newWindow.id
        val next = current.copy(
            windows = slotAdjusted,
            focusedWindowId = focusId,
            activeWorldId = request.worldId ?: current.activeWorldId,
        )
        publishWithPowerStates(next, nowMillis)
        return _state.value.windows[focusedIndex]
    }

    // ── Closing ──────────────────────────────────────────────────────────────

    fun closeWindow(windowId: String, nowMillis: Long = clock()): SpatialWindow? {
        val current = _state.value
        val target = current.windows.firstOrNull { it.id == windowId } ?: return null
        val remaining = current.windows.filterNot { it.id == windowId }
        val activeWorldClosed = target.worldId != null && target.worldId == current.activeWorldId
        val activeWorldId = nextActiveWorldId(current.activeWorldId, remaining, activeWorldClosed)
        val nextFocus = if (current.focusedWindowId == windowId) {
            pickNextFocus(remaining)
        } else {
            current.focusedWindowId
        }
        val next = current.copy(
            windows = remaining,
            focusedWindowId = nextFocus,
            activeWorldId = activeWorldId,
        )
        publishWithPowerStates(next, nowMillis)
        return target
    }

    fun closeByTitleMatch(query: String, nowMillis: Long = clock()): List<SpatialWindow> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val current = _state.value
        val matches = current.windows.filter {
            it.title.contains(needle, ignoreCase = true) ||
                it.target.contains(needle, ignoreCase = true)
        }
        if (matches.isEmpty()) return matches
        val closedIds = matches.mapTo(HashSet<String>(matches.size)) { it.id }
        val remaining = current.windows.filterNot { it.id in closedIds }
        val focusedClosed = current.focusedWindowId?.let(closedIds::contains) == true
        val nextFocus = if (focusedClosed) pickNextFocus(remaining) else current.focusedWindowId
        val activeWorldClosed = matches.any { it.worldId != null && it.worldId == current.activeWorldId }
        val activeWorldId = nextActiveWorldId(current.activeWorldId, remaining, activeWorldClosed)
        publishWithPowerStates(
            current.copy(
                windows = remaining,
                focusedWindowId = nextFocus,
                activeWorldId = activeWorldId,
            ),
            nowMillis,
        )
        return matches
    }

    fun closeAllNonPinned(nowMillis: Long = clock()): List<SpatialWindow> {
        val current = _state.value
        val closed = ArrayList<SpatialWindow>()
        val remaining = ArrayList<SpatialWindow>(current.windows.size)
        for (window in current.windows) {
            if (window.pinned) remaining += window else closed += window
        }
        if (closed.isEmpty()) return emptyList()
        val nextFocus = current.focusedWindowId?.takeIf { id -> remaining.any { it.id == id } }
            ?: pickNextFocus(remaining)
        val activeWorldId = current.activeWorldId?.let { active ->
            when {
                remaining.any { it.worldId == active } -> active
                closed.any { it.worldId == active } -> nextActiveWorldId(active, remaining, activeWorldClosed = true)
                else -> null
            }
        }
        val next = current.copy(
            windows = remaining,
            focusedWindowId = nextFocus,
            activeWorldId = activeWorldId,
        )
        publishWithPowerStates(next, nowMillis)
        return closed
    }

    // ── Focus / movement / pinning ──────────────────────────────────────────

    fun focusWindow(windowId: String, nowMillis: Long = clock()): SpatialWindow? {
        val current = _state.value
        val index = current.windows.indexOfFirst { it.id == windowId }
        if (index < 0) return null
        val target = current.windows[index]
        val distance = target.pose.distanceMeters.coerceIn(1.2f, 3.5f)
        val centered = target.copy(
            minimized = false,
            focused = true,
            audioFocus = true,
            lastFocusedAtMillis = nowMillis,
            pose = target.pose.copy(
                x = 0f,
                y = 0f,
                z = distance,
                yawDeg = 0f,
                pitchDeg = 0f,
            ),
        )
        val updated = current.windows.replaceAt(index, centered)
        if (updated === current.windows && current.focusedWindowId == windowId) {
            return target
        }
        val next = current.copy(windows = updated, focusedWindowId = windowId)
        publishWithPowerStates(next, nowMillis)
        return _state.value.windows[index]
    }

    fun moveResizeWindow(
        windowId: String,
        x: Float? = null,
        y: Float? = null,
        z: Float? = null,
        scale: Float? = null,
        curveDeg: Float? = null,
        nowMillis: Long = clock(),
    ): SpatialWindow? {
        val current = _state.value
        val index = current.windows.indexOfFirst { it.id == windowId }
        if (index < 0) return null
        val target = current.windows[index]
        var pose = target.pose.copy(
            x = x?.takeIf { it.isFinite() } ?: target.pose.x,
            y = y?.takeIf { it.isFinite() } ?: target.pose.y,
            z = z?.takeIf { it.isFinite() } ?: target.pose.z,
            scale = (scale?.takeUnless { it.isNaN() } ?: target.pose.scale).coerceIn(0.4f, 3.0f),
            curveDeg = (curveDeg?.takeUnless { it.isNaN() } ?: target.pose.curveDeg).coerceIn(
                AuraHardwareProfile.MIN_CURVE_DEG,
                AuraHardwareProfile.MAX_CURVE_DEG,
            ),
        )
        // Keep the panel readable: re-aim it at the user after manual moves.
        pose = pose.copy(
            yawDeg = Math.toDegrees(kotlin.math.atan2(pose.x.toDouble(), pose.z.toDouble())).toFloat(),
            pitchDeg = -Math.toDegrees(
                kotlin.math.atan2(
                    pose.y.toDouble(),
                    kotlin.math.hypot(pose.x.toDouble(), pose.z.toDouble()),
                ),
            ).toFloat(),
        )
        if (pose == target.pose) return target
        val updated = current.windows.replaceAt(index, target.copy(pose = pose))
        publishWithPowerStates(current.copy(windows = updated), nowMillis)
        return _state.value.windows[index]
    }

    fun pinWindow(
        windowId: String,
        anchorMode: AnchorMode,
        nowMillis: Long = clock(),
    ): SpatialWindow? {
        val current = _state.value
        val index = current.windows.indexOfFirst { it.id == windowId }
        if (index < 0) return null
        val target = current.windows[index]
        val pinned = target.copy(
            pinned = true,
            anchorMode = anchorMode,
            minimized = false,
        )
        if (pinned == target) return target
        val updated = current.windows.replaceAt(index, pinned)
        publishWithPowerStates(current.copy(windows = updated), nowMillis)
        return _state.value.windows[index]
    }

    /** Clears the pin and restores a free-floating world anchor. */
    fun unpinWindow(windowId: String, nowMillis: Long = clock()): SpatialWindow? {
        val current = _state.value
        val index = current.windows.indexOfFirst { it.id == windowId }
        if (index < 0) return null
        val target = current.windows[index]
        val unpinned = target.copy(pinned = false, anchorMode = AnchorMode.WORLD_6DOF)
        if (unpinned == target) return target
        val updated = current.windows.replaceAt(index, unpinned)
        publishWithPowerStates(current.copy(windows = updated), nowMillis)
        return _state.value.windows[index]
    }

    fun setMinimized(windowId: String, minimized: Boolean, nowMillis: Long = clock()): SpatialWindow? {
        val current = _state.value
        val index = current.windows.indexOfFirst { it.id == windowId }
        if (index < 0) return null
        val target = current.windows[index]
        if (target.minimized == minimized) return target
        val focusId = when {
            !minimized -> windowId
            current.focusedWindowId == windowId -> pickNextFocus(current.windows, excludingId = windowId)
            else -> current.focusedWindowId
        }
        // Only a window that gains focus gets a new timestamp.
        val updated = current.windows.toMutableList()
        updated[index] = target.copy(
            minimized = minimized,
            lastFocusedAtMillis = if (!minimized) nowMillis else target.lastFocusedAtMillis,
        )
        if (minimized && focusId != null && focusId != current.focusedWindowId) {
            val nextIndex = updated.indexOfFirst { it.id == focusId }
            updated[nextIndex] = updated[nextIndex].copy(lastFocusedAtMillis = nowMillis)
        }
        publishWithPowerStates(current.copy(windows = updated, focusedWindowId = focusId), nowMillis)
        return _state.value.windows[index]
    }

    /** Records whether a world fills the whole view or sits in its window. */
    fun setImmersive(windowId: String, immersive: Boolean): SpatialWindow? {
        val current = _state.value
        val index = current.windows.indexOfFirst { it.id == windowId }
        if (index < 0) return null
        val target = current.windows[index]
        if (target.immersive == immersive) return target
        val updated = current.windows.replaceAt(index, target.copy(immersive = immersive))
        _state.value = current.copy(windows = updated)
        return _state.value.windows[index]
    }

    // ── Layouts / recenter ──────────────────────────────────────────────────

    fun arrangeWorkspace(
        layout: WorkspaceLayout,
        radiusMeters: Float? = null,
        curvatureDeg: Float? = null,
        nowMillis: Long = clock(),
    ): ArrangeOutcome {
        val current = _state.value
        val radius = (radiusMeters?.takeUnless { it.isNaN() } ?: layout.defaultRadiusMeters).coerceIn(
            AuraHardwareProfile.MIN_RADIUS_METERS,
            AuraHardwareProfile.MAX_RADIUS_METERS,
        )
        val curvature = (curvatureDeg?.takeUnless { it.isNaN() } ?: layout.defaultCurvatureDeg).coerceIn(
            AuraHardwareProfile.MIN_CURVE_DEG,
            AuraHardwareProfile.MAX_CURVE_DEG,
        )
        if (current.windows.isEmpty()) {
            if (current.layout != layout || current.layoutRadiusMeters != radius ||
                current.layoutCurvatureDeg != curvature
            ) {
                _state.value = current.copy(
                    layout = layout,
                    layoutRadiusMeters = radius,
                    layoutCurvatureDeg = curvature,
                )
            }
            return ArrangeOutcome(layout, radius, curvature, 0, emptyList())
        }
        val focusedIndex = current.windows.indexOfFirst { it.id == current.focusedWindowId }
            .let { if (it < 0) 0 else it }
        val arranged = solveAndApply(
            layout = layout,
            radiusMeters = radius,
            curvatureDeg = curvature,
            windows = current.windows,
            focusedIndex = focusedIndex,
            preservePinned = true,
        )
        val skipped = current.windows.mapNotNull { if (it.pinned) it.id else null }
        val layoutChanged = current.layout != layout ||
            current.layoutRadiusMeters != radius ||
            current.layoutCurvatureDeg != curvature
        if (arranged !== current.windows || layoutChanged) {
            val next = current.copy(
                windows = arranged,
                layout = layout,
                layoutRadiusMeters = radius,
                layoutCurvatureDeg = curvature,
            )
            publishWithPowerStates(next, nowMillis)
        }
        return ArrangeOutcome(
            layout = layout,
            radiusMeters = radius,
            curvatureDeg = curvature,
            arrangedCount = current.windows.size - skipped.size,
            skippedPinnedIds = skipped,
        )
    }

    /**
     * Re-centers every floating panel (and the XR origin) to the user's current
     * head orientation. World-pinned panels are left in place unless
     * [includePinned] is true.
     */
    fun recenter(includePinned: Boolean = false, nowMillis: Long = clock()): Int {
        val current = _state.value
        if (current.windows.isEmpty()) return 0
        val focusedIndex = current.windows.indexOfFirst { it.id == current.focusedWindowId }
            .let { if (it < 0) 0 else it }
        val solved = solveAndApply(
            layout = current.layout,
            radiusMeters = current.layoutRadiusMeters,
            curvatureDeg = current.layoutCurvatureDeg,
            windows = current.windows,
            focusedIndex = focusedIndex,
            preservePinned = !includePinned,
        )
        val moved = solved.indices.count { solved[it].pose != current.windows[it].pose }
        if (solved !== current.windows) {
            publishWithPowerStates(current.copy(windows = solved), nowMillis)
        }
        return moved
    }

    // ── LOD / thermal hibernation ───────────────────────────────────────────

    /** Recomputes `FULL` / `REDUCED` / `HIBERNATED` LOD states for all windows. */
    fun refreshPowerStates(nowMillis: Long = clock()) {
        publishWithPowerStates(_state.value, nowMillis)
    }

    private fun publishWithPowerStates(state: WindowManagerState, nowMillis: Long) {
        val windows = state.windows
        val focus = state.focusedWindowId?.takeIf { id -> windows.any { it.id == id && !it.minimized } }
            ?: pickNextFocus(windows)
        val lods = selectResidents(windows, focus)
        // Normalize focus, audio ownership and power together. A window that
        // changes all three needs a single record and observers see one state.
        var updated: MutableList<SpatialWindow>? = null
        for (index in windows.indices) {
            val window = windows[index]
            val focused = window.id == focus
            val lod = lods[index] ?: WindowLod.HIBERNATED
            if (window.lod == lod && window.focused == focused && window.audioFocus == focused) continue
            val list = updated ?: windows.toMutableList().also { updated = it }
            list[index] = window.copy(focused = focused, audioFocus = focused, lod = lod)
        }
        _state.value = if (updated == null && focus == state.focusedWindowId) state
            else state.copy(windows = updated ?: windows, focusedWindowId = focus)
    }

    private fun selectResidents(windows: List<SpatialWindow>, focus: String?): Array<WindowLod?> {
        val lods = arrayOfNulls<WindowLod>(windows.size)
        if (windows.isEmpty()) return lods
        val budget = maxResidentWindows.coerceIn(1, windows.size)
        val total = budget + reducedWindowAllowance.coerceIn(0, windows.size - budget)
        var full = if (focus == null) 0 else 1
        var live = full
        // Reserve the focus first. Visible pins take full slots in room order.
        // Every other non-parked pin stays at least reduced, even over budget.
        for (index in windows.indices) {
            val window = windows[index]
            if (window.id == focus) {
                lods[index] = WindowLod.FULL
            } else if (window.pinned && !window.minimized) {
                lods[index] = if (full < budget && isVisibleInFov(window.pose)) {
                    full++
                    WindowLod.FULL
                } else WindowLod.REDUCED
                live++
            }
        }
        val fullSlots = budget - full
        val slots = maxOf(fullSlots, total - live)
        if (slots == 0) return lods

        // Keep just the best few candidates (at most seven by default).
        // Equal timestamps retain room order. Check recency before doing
        // angular geometry for a candidate that cannot displace the last one.
        val best = IntArray(slots)
        var count = 0
        for (index in windows.indices) {
            val window = windows[index]
            if (lods[index] != null || window.minimized) continue
            if (count == slots && !window.newerThan(windows[best[count - 1]])) continue
            if (!isVisibleInFov(window.pose)) continue
            var at = minOf(count, slots - 1)
            while (at > 0 && window.newerThan(windows[best[at - 1]])) {
                best[at] = best[at - 1]
                at--
            }
            best[at] = index
            if (count < slots) count++
        }
        for (rank in 0 until count) {
            lods[best[rank]] = if (rank < fullSlots) WindowLod.FULL else WindowLod.REDUCED
        }
        return lods
    }

    private fun isVisibleInFov(pose: SpatialPose): Boolean {
        if (!pose.isInFront) return false
        if (pose.x == 0f && pose.y == 0f) return true
        val yaw = abs(pose.azimuthDeg)
        val elev = abs(pose.elevationDeg)
        if (AuraHardwareProfile.isInFov(yaw, elev)) return true
        val distance = pose.distanceMeters
        return yaw - AuraHardwareProfile.angularWidthDeg(pose.effectiveWidthMeters, distance) / 2f <=
            AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f &&
            elev - AuraHardwareProfile.angularHeightDeg(pose.effectiveHeightMeters, distance) / 2f <=
            AuraHardwareProfile.FOV_VERTICAL_DEG / 2f
    }

    // ── Restore / snapshot support ──────────────────────────────────────────

    /** Marks a Blood XR world window as the currently active world. */
    fun setActiveWorldId(worldId: String?) {
        val current = _state.value
        if (current.activeWorldId == worldId) return
        _state.value = current.copy(activeWorldId = worldId)
    }

    fun restore(state: WindowManagerState, nowMillis: Long? = null) {
        if (state == _state.value) return
        publishWithPowerStates(state, nowMillis ?: clock())
    }

    fun snapshotState(): WindowManagerState = _state.value

    // ── Internals ───────────────────────────────────────────────────────────

    private fun solveAndApply(
        layout: WorkspaceLayout,
        radiusMeters: Float,
        curvatureDeg: Float,
        windows: List<SpatialWindow>,
        focusedIndex: Int,
        preservePinned: Boolean,
    ): List<SpatialWindow> {
        if (windows.isEmpty()) return windows
        var hasPinned = false
        val specs = windows.map { window ->
            if (window.pinned) hasPinned = true
            LayoutWindowSpec(
                widthMeters = window.pose.widthMeters,
                aspectRatio = window.pose.aspectRatio,
                curveDeg = null,
                pinned = window.pinned,
                kind = window.kind,
            )
        }
        val solution = layoutEngine.solve(
            layout = layout,
            windows = specs,
            radiusMeters = radiusMeters,
            curvatureDeg = curvatureDeg,
            focusedIndex = focusedIndex,
            preservePinned = preservePinned,
            // The solver only reads currentPoses for pinned placements.
            currentPoses = if (preservePinned && hasPinned) windows.map { it.pose } else emptyList(),
        )
        // Placements carry the original window index regardless of layout order.
        var placed: MutableList<SpatialWindow>? = null
        for (placement in solution.placements) {
            val window = windows[placement.index]
            if (window.pose != placement.pose || window.slotLabel != placement.slotLabel) {
                val list = placed ?: windows.toMutableList().also { placed = it }
                list[placement.index] = window.copy(pose = placement.pose, slotLabel = placement.slotLabel)
            }
        }
        return placed ?: windows
    }

    private fun applySlotOverride(
        windows: List<SpatialWindow>,
        focusedIndex: Int,
        slot: WindowSlot,
        radiusMeters: Float,
    ): List<SpatialWindow> {
        if (focusedIndex !in windows.indices) return windows
        if (slot == WindowSlot.AUTO || slot == WindowSlot.FREE) return windows
        val window = windows[focusedIndex]
        val radius = radiusMeters.coerceIn(
            AuraHardwareProfile.MIN_RADIUS_METERS,
            AuraHardwareProfile.MAX_RADIUS_METERS,
        )
        val (yaw, elev) = when (slot) {
            WindowSlot.CENTER -> 0f to 0f
            WindowSlot.LEFT -> -20f to 0f
            WindowSlot.RIGHT -> 20f to 0f
            WindowSlot.UPPER -> 0f to 12f
            WindowSlot.LOWER -> 0f to -12f
            else -> return windows
        }
        val pose = SpatialPose.fromSpherical(
            yawDeg = yaw,
            elevationDeg = elev,
            radiusMeters = radius,
            widthMeters = window.pose.widthMeters,
            aspectRatio = window.pose.aspectRatio,
            curveDeg = window.pose.curveDeg,
            scale = window.pose.scale,
        )
        val updated = window.copy(pose = pose, slotLabel = slot.wire)
        return windows.replaceAt(focusedIndex, updated)
    }

    private fun List<SpatialWindow>.replaceAt(index: Int, updated: SpatialWindow): List<SpatialWindow> {
        if (this[index] == updated) return this
        val copy = toMutableList()
        copy[index] = updated
        return copy
    }

    private fun SpatialWindow.newerThan(other: SpatialWindow): Boolean =
        lastFocusedAtMillis > other.lastFocusedAtMillis ||
            (lastFocusedAtMillis == other.lastFocusedAtMillis && createdAtMillis > other.createdAtMillis)

    private fun nextActiveWorldId(
        activeWorldId: String?,
        remaining: List<SpatialWindow>,
        activeWorldClosed: Boolean,
    ): String? {
        if (activeWorldId == null || !activeWorldClosed) return activeWorldId
        if (remaining.any { it.kind == WindowKind.BLOOD_XR_WORLD && it.worldId == activeWorldId }) {
            return activeWorldId
        }
        var best: SpatialWindow? = null
        for (window in remaining) {
            if (window.kind != WindowKind.BLOOD_XR_WORLD || window.worldId == null) continue
            if (best == null || window.newerThan(best)) best = window
        }
        return best?.worldId
    }

    private fun pickNextFocus(candidates: List<SpatialWindow>, excludingId: String? = null): String? {
        var best: SpatialWindow? = null
        for (window in candidates) {
            if (window.minimized || window.id == excludingId) continue
            if (best == null || window.newerThan(best)) best = window
        }
        return best?.id
    }
}
