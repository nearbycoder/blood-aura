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
import kotlin.math.cos
import kotlin.math.sin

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
        val width = (request.widthMeters ?: when (request.kind) {
            WindowKind.DP_IN_STREAM -> 1.6f
            WindowKind.BLOOD_XR_WORLD -> 1.25f
            WindowKind.MEDIA_PLAYER -> 0.92f
            else -> AuraHardwareProfile.DEFAULT_WINDOW_WIDTH_METERS
        }).coerceIn(
            AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS,
            AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS,
        )
        val aspect = (request.aspectRatio ?: when (request.kind) {
            WindowKind.DP_IN_STREAM -> 16f / 9f
            WindowKind.BLOOD_XR_WORLD -> 16f / 9f
            WindowKind.MEDIA_PLAYER -> 16f / 9f
            else -> AuraHardwareProfile.DEFAULT_ASPECT_RATIO
        }).coerceIn(
            AuraHardwareProfile.MIN_ASPECT_RATIO,
            AuraHardwareProfile.MAX_ASPECT_RATIO,
        )
        val curve = (request.curveDeg ?: current.layoutCurvatureDeg).coerceIn(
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
        val explicitCurve = request.curveDeg?.coerceIn(
            AuraHardwareProfile.MIN_CURVE_DEG,
            AuraHardwareProfile.MAX_CURVE_DEG,
        )
        val slotAdjusted = if (explicitCurve != null) {
            slotAdjustedBase.mapIndexed { index, window ->
                if (index == focusedIndex) window.copy(pose = window.pose.copy(curveDeg = explicitCurve)) else window
            }
        } else {
            slotAdjustedBase
        }

        val focusId = newWindow.id
        val windows = slotAdjusted.map { window ->
            window.copy(
                focused = window.id == focusId,
                audioFocus = window.id == focusId,
            )
        }
        val next = current.copy(
            windows = windows,
            focusedWindowId = focusId,
            activeWorldId = request.worldId ?: current.activeWorldId,
        )
        publishWithPowerStates(next, nowMillis)
        return _state.value.windows.first { it.id == focusId }
    }

    // ── Closing ──────────────────────────────────────────────────────────────

    fun closeWindow(windowId: String, nowMillis: Long = clock()): SpatialWindow? {
        val current = _state.value
        val target = current.windows.firstOrNull { it.id == windowId } ?: return null
        val remaining = current.windows.filterNot { it.id == windowId }
        val wasActiveWorld = target.worldId != null && target.worldId == current.activeWorldId
        val activeWorldId = if (wasActiveWorld) {
            remaining.lastOrNull { it.worldId != null && it.kind == WindowKind.BLOOD_XR_WORLD }?.worldId
        } else {
            current.activeWorldId
        }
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
        publishWithPowerStates(normalizeFocus(next), nowMillis)
        return target
    }

    fun closeByTitleMatch(query: String, nowMillis: Long = clock()): List<SpatialWindow> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val matches = _state.value.windows.filter {
            it.title.contains(needle, ignoreCase = true) ||
                it.target.contains(needle, ignoreCase = true)
        }
        for (window in matches) {
            closeWindow(window.id, nowMillis)
        }
        return matches
    }

    fun closeAllNonPinned(nowMillis: Long = clock()): List<SpatialWindow> {
        val current = _state.value
        val closed = current.windows.filter { !it.pinned }
        if (closed.isEmpty()) return emptyList()
        val remaining = current.windows.filter { it.pinned }
        val nextFocus = current.focusedWindowId?.takeIf { id -> remaining.any { it.id == id } }
            ?: pickNextFocus(remaining)
        val activeWorldId = current.activeWorldId?.takeIf { world ->
            remaining.any { it.worldId == world }
        }
        val next = current.copy(
            windows = remaining,
            focusedWindowId = nextFocus,
            activeWorldId = activeWorldId,
        )
        publishWithPowerStates(normalizeFocus(next), nowMillis)
        return closed
    }

    // ── Focus / movement / pinning ──────────────────────────────────────────

    fun focusWindow(windowId: String, nowMillis: Long = clock()): SpatialWindow? {
        val current = _state.value
        val target = current.windows.firstOrNull { it.id == windowId } ?: return null
        val distance = target.pose.distanceMeters.coerceIn(1.2f, 3.5f)
        val centered = target.copy(
            minimized = false,
            lastFocusedAtMillis = nowMillis,
            pose = target.pose.copy(
                x = 0f,
                y = 0f,
                z = distance,
                yawDeg = 0f,
                pitchDeg = 0f,
            ),
        )
        val updated = current.windows.map { window ->
            when {
                window.id == windowId -> centered.copy(focused = true, audioFocus = true)
                else -> window.copy(focused = false, audioFocus = false)
            }
        }
        val next = current.copy(windows = updated, focusedWindowId = windowId)
        publishWithPowerStates(next, nowMillis)
        return _state.value.windows.firstOrNull { it.id == windowId }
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
        val target = current.windows.firstOrNull { it.id == windowId } ?: return null
        var pose = target.pose.copy(
            x = x?.takeIf { it.isFinite() } ?: target.pose.x,
            y = y?.takeIf { it.isFinite() } ?: target.pose.y,
            z = z?.takeIf { it.isFinite() } ?: target.pose.z,
            scale = (scale ?: target.pose.scale).coerceIn(0.4f, 3.0f),
            curveDeg = (curveDeg ?: target.pose.curveDeg).coerceIn(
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
        val updated = current.windows.map { if (it.id == windowId) it.copy(pose = pose) else it }
        publishWithPowerStates(current.copy(windows = updated), nowMillis)
        return _state.value.windows.firstOrNull { it.id == windowId }
    }

    fun pinWindow(
        windowId: String,
        anchorMode: AnchorMode,
        nowMillis: Long = clock(),
    ): SpatialWindow? {
        val current = _state.value
        val target = current.windows.firstOrNull { it.id == windowId } ?: return null
        val updated = current.windows.map { window ->
            if (window.id == windowId) {
                window.copy(
                    pinned = true,
                    anchorMode = anchorMode,
                    minimized = false,
                )
            } else {
                window
            }
        }
        publishWithPowerStates(current.copy(windows = updated), nowMillis)
        return _state.value.windows.firstOrNull { it.id == windowId }
    }

    /** Clears the pin and restores a free-floating world anchor. */
    fun unpinWindow(windowId: String, nowMillis: Long = clock()): SpatialWindow? {
        val current = _state.value
        if (current.windows.none { it.id == windowId }) return null
        val updated = current.windows.map { window ->
            if (window.id == windowId) {
                window.copy(pinned = false, anchorMode = AnchorMode.WORLD_6DOF)
            } else {
                window
            }
        }
        publishWithPowerStates(current.copy(windows = updated), nowMillis)
        return _state.value.windows.firstOrNull { it.id == windowId }
    }

    fun setMinimized(windowId: String, minimized: Boolean, nowMillis: Long = clock()): SpatialWindow? {
        val current = _state.value
        if (current.windows.none { it.id == windowId }) return null
        var focusId = current.focusedWindowId
        val updated = current.windows.map { window ->
            if (window.id == windowId) window.copy(minimized = minimized, focused = false, audioFocus = false) else window
        }
        if (minimized && focusId == windowId) {
            focusId = pickNextFocus(updated)
        } else if (!minimized) {
            focusId = windowId
        }
        val withFocus = updated.map { window ->
            if (window.id == focusId) window.copy(focused = true, audioFocus = true, lastFocusedAtMillis = nowMillis) else window
        }
        publishWithPowerStates(current.copy(windows = withFocus, focusedWindowId = focusId), nowMillis)
        return _state.value.windows.firstOrNull { it.id == windowId }
    }

    /** Records whether a world fills the whole view or sits in its window. */
    fun setImmersive(windowId: String, immersive: Boolean): SpatialWindow? {
        val current = _state.value
        if (current.windows.none { it.id == windowId }) return null
        _state.value = current.copy(
            windows = current.windows.map { if (it.id == windowId) it.copy(immersive = immersive) else it },
        )
        return _state.value.windows.firstOrNull { it.id == windowId }
    }

    // ── Layouts / recenter ──────────────────────────────────────────────────

    fun arrangeWorkspace(
        layout: WorkspaceLayout,
        radiusMeters: Float? = null,
        curvatureDeg: Float? = null,
        nowMillis: Long = clock(),
    ): ArrangeOutcome {
        val current = _state.value
        val radius = (radiusMeters ?: layout.defaultRadiusMeters).coerceIn(
            AuraHardwareProfile.MIN_RADIUS_METERS,
            AuraHardwareProfile.MAX_RADIUS_METERS,
        )
        val curvature = (curvatureDeg ?: layout.defaultCurvatureDeg).coerceIn(
            AuraHardwareProfile.MIN_CURVE_DEG,
            AuraHardwareProfile.MAX_CURVE_DEG,
        )
        if (current.windows.isEmpty()) {
            _state.value = current.copy(layout = layout, layoutRadiusMeters = radius, layoutCurvatureDeg = curvature)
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
        val arrangedIds = arranged.filter { window ->
            val before = current.windows.firstOrNull { it.id == window.id }
            before != null && before.pose != window.pose
        }.map { it.id }
        val skipped = current.windows.filter { it.pinned }.map { it.id }
        val next = current.copy(
            windows = arranged,
            layout = layout,
            layoutRadiusMeters = radius,
            layoutCurvatureDeg = curvature,
        )
        publishWithPowerStates(next, nowMillis)
        return ArrangeOutcome(
            layout = layout,
            radiusMeters = radius,
            curvatureDeg = curvature,
            arrangedCount = current.windows.count { !it.pinned },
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
        val moved = solved.count { window ->
            val before = current.windows.firstOrNull { it.id == window.id }
            before != null && before.pose != window.pose
        }
        publishWithPowerStates(current.copy(windows = solved), nowMillis)
        return moved
    }

    // ── LOD / thermal hibernation ───────────────────────────────────────────

    /** Recomputes `FULL` / `REDUCED` / `HIBERNATED` LOD states for all windows. */
    fun refreshPowerStates(nowMillis: Long = clock()) {
        publishWithPowerStates(_state.value, nowMillis)
    }

    private fun publishWithPowerStates(state: WindowManagerState, nowMillis: Long) {
        val normalized = normalizeFocus(state)
        _state.value = normalized.copy(windows = computeLod(normalized, nowMillis))
    }

    private fun computeLod(state: WindowManagerState, nowMillis: Long): List<SpatialWindow> {
        val windows = state.windows
        if (windows.isEmpty()) return windows
        val focusedId = state.focusedWindowId
        val lods = mutableMapOf<String, WindowLod>()
        var fullCount = 0
        var residentCount = 0
        val maxResident = maxResidentWindows.coerceAtLeast(1)
        val maxTotalResident = maxResident + reducedWindowAllowance.coerceAtLeast(0)

        // 1. Focused window is always fully live.
        windows.firstOrNull { it.id == focusedId }?.let {
            lods[it.id] = WindowLod.FULL
            fullCount++
            residentCount++
        }
        // 2. Pinned windows never hibernate; off-FOV pins drop to REDUCED.
        for (window in windows) {
            if (window.id == focusedId) continue
            if (window.pinned && !window.minimized) {
                val inView = isVisibleInFov(window.pose)
                if (inView && fullCount < maxResident) {
                    lods[window.id] = WindowLod.FULL
                    fullCount++
                    residentCount++
                } else {
                    lods[window.id] = WindowLod.REDUCED
                    residentCount++
                }
            }
        }
        // 3. Remaining windows compete for resident slots: in-FOV first, then recency.
        val candidates = windows
            .filter { it.id != focusedId && !(it.pinned && !it.minimized) && !it.minimized }
            .sortedWith(
                compareByDescending<SpatialWindow> { isVisibleInFov(it.pose) }
                    .thenByDescending { it.lastFocusedAtMillis }
                    .thenByDescending { it.createdAtMillis },
            )
        for (window in candidates) {
            val visible = isVisibleInFov(window.pose)
            val lod = when {
                !visible -> WindowLod.HIBERNATED
                fullCount < maxResident -> {
                    fullCount++
                    residentCount++
                    WindowLod.FULL
                }
                residentCount < maxTotalResident -> {
                    residentCount++
                    WindowLod.REDUCED
                }
                else -> WindowLod.HIBERNATED
            }
            lods[window.id] = lod
        }
        // 4. Minimized non-focused windows always hibernate.
        for (window in windows) {
            if (window.id == focusedId) continue
            if (window.minimized) lods[window.id] = WindowLod.HIBERNATED
        }
        return windows.map { window ->
            val lod = lods[window.id] ?: WindowLod.HIBERNATED
            val focused = window.id == focusedId
            window.copy(
                focused = focused,
                audioFocus = focused,
                lod = lod,
                minimized = if (focused) false else window.minimized,
            )
        }
    }

    private fun isVisibleInFov(pose: SpatialPose): Boolean {
        if (!pose.isInFront) return false
        val (wDeg, hDeg) = AuraHardwareProfile.angularSizeDeg(pose)
        val yaw = abs(pose.azimuthDeg)
        val elev = abs(pose.elevationDeg)
        return yaw - wDeg / 2f <= AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f &&
            elev - hDeg / 2f <= AuraHardwareProfile.FOV_VERTICAL_DEG / 2f
    }

    // ── Restore / snapshot support ──────────────────────────────────────────

    /** Marks a Blood XR world window as the currently active world. */
    fun setActiveWorldId(worldId: String?) {
        _state.value = _state.value.copy(activeWorldId = worldId)
    }

    fun restore(state: WindowManagerState, nowMillis: Long? = null) {
        _state.value = normalizeFocus(state)
        publishWithPowerStates(_state.value, nowMillis ?: clock())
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
        val specs = windows.map { window ->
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
            currentPoses = windows.map { it.pose },
        )
        return windows.mapIndexed { index, window ->
            val placement = solution.placements.firstOrNull { it.index == index }
            if (placement == null) window else window.copy(
                pose = placement.pose,
                slotLabel = placement.slotLabel,
            )
        }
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
        return windows.mapIndexed { index, item ->
            if (index == focusedIndex) item.copy(pose = pose, slotLabel = slot.wire) else item
        }
    }

    private fun normalizeFocus(state: WindowManagerState): WindowManagerState {
        // A parked window never holds focus; with everything parked, nothing does.
        val validFocus = state.focusedWindowId?.takeIf { id -> state.windows.any { it.id == id && !it.minimized } }
            ?: pickNextFocus(state.windows)
        return state.copy(
            focusedWindowId = validFocus,
            windows = state.windows.map { window ->
                val focused = window.id == validFocus
                window.copy(focused = focused, audioFocus = focused)
            },
        )
    }

    private fun pickNextFocus(candidates: List<SpatialWindow>): String? {
        return candidates
            .filter { !it.minimized }
            .maxWithOrNull(compareBy({ it.lastFocusedAtMillis }, { it.createdAtMillis }))
            ?.id
    }
}
