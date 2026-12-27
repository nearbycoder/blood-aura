package com.bloodaura.workspace.multitask

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.WindowKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import kotlin.math.min

/** Corner of the user's FOV where a Picture-in-Picture micro-panel docks. */
enum class PipCorner(val label: String) {
    TOP_LEFT("Top Left"),
    TOP_RIGHT("Top Right"),
    BOTTOM_LEFT("Bottom Left"),
    BOTTOM_RIGHT("Bottom Right");

    /** -1 = left side of the FOV, +1 = right side. */
    val yawSign: Float get() = if (this == TOP_LEFT || this == BOTTOM_LEFT) -1f else 1f

    /** +1 = top of the FOV, -1 = bottom. */
    val elevationSign: Float get() = if (this == TOP_LEFT || this == TOP_RIGHT) 1f else -1f
}

/** One Android or web app tab living inside a spatial stack or floating panel. */
data class SpatialTab(
    val id: String,
    val title: String,
    val kind: WindowKind,
    val target: String,
    val windowId: String? = null,
    val createdAtMillis: Long = 0L,
)

/** Request to add a tab to a spatial stack. */
data class SpatialTabRequest(
    val title: String,
    val kind: WindowKind = WindowKind.ANDROID_APP,
    val target: String,
    val windowId: String? = null,
    val activate: Boolean = true,
)

/** A tabbed spatial stack: one active app surface with sibling tabs behind it. */
data class SpatialTabStack(
    val id: String,
    val title: String,
    val tabIds: List<String> = emptyList(),
    val activeTabId: String? = null,
    val pose: SpatialPose = SpatialPose(),
    val createdAtMillis: Long = 0L,
) {
    val tabCount: Int get() = tabIds.size

    val isEmpty: Boolean get() = tabIds.isEmpty()
}

/** A tab torn out of its stack into an independent floating window. */
data class FloatingTabWindow(
    val id: String,
    val tabId: String,
    val pose: SpatialPose,
    val createdAtMillis: Long = 0L,
)

/** Corner Picture-in-Picture micro-panel pinned over other spatial content. */
data class PipPanel(
    val id: String,
    val tabId: String? = null,
    val windowId: String? = null,
    val title: String,
    val kind: WindowKind = WindowKind.ANDROID_APP,
    val target: String = "",
    val corner: PipCorner = PipCorner.BOTTOM_RIGHT,
    val pose: SpatialPose = SpatialTabGroupManager.pipPoseFor(corner),
    val pinnedAtMillis: Long = 0L,
) {
    val isMicroPanel: Boolean get() = pose.widthMeters <= MAX_WIDTH_METERS

    companion object {
        const val MAX_WIDTH_METERS = 0.6f
    }
}

/** Complete observable state of the tab / tear-out / PiP manager. */
data class TabGroupState(
    val tabs: List<SpatialTab> = emptyList(),
    val stacks: List<SpatialTabStack> = emptyList(),
    val floatingWindows: List<FloatingTabWindow> = emptyList(),
    val pipPanels: List<PipPanel> = emptyList(),
) {
    fun tabById(tabId: String?): SpatialTab? = tabs.firstOrNull { it.id == tabId }

    fun stackById(stackId: String?): SpatialTabStack? = stacks.firstOrNull { it.id == stackId }

    fun floatingById(windowId: String?): FloatingTabWindow? =
        floatingWindows.firstOrNull { it.id == windowId }

    fun pipById(pipId: String?): PipPanel? = pipPanels.firstOrNull { it.id == pipId }

    fun stackForTab(tabId: String): SpatialTabStack? =
        stacks.firstOrNull { tabId in it.tabIds }

    fun activeTab(stackId: String?): SpatialTab? =
        tabById(stackById(stackId)?.activeTabId)

    fun tabsInStack(stackId: String?): List<SpatialTab> {
        val stack = stackById(stackId) ?: return emptyList()
        return stack.tabIds.mapNotNull { tabById(it) }
    }

    fun floatingForTab(tabId: String): FloatingTabWindow? =
        floatingWindows.firstOrNull { it.tabId == tabId }
}

/** Outcome of tearing a tab out of its stack. */
data class TearOutResult(
    val tab: SpatialTab,
    val floatingWindow: FloatingTabWindow,
    val sourceStackId: String,
    val sourceStackActiveTabId: String?,
    val sourceStackRemoved: Boolean,
)

/**
 * Spatial tab grouping, tear-out and Picture-in-Picture manager.
 *
 * - Groups Android apps and web panels into tabbed spatial stacks (one stack
 *   surface with an active tab plus background sibling tabs).
 * - Tears any tab out of its stack into its own floating window, keeping the
 *   remaining stack focused on a sensible neighbor, and can dock it back.
 * - Pins any tab or torn-out window as a compact corner PiP micro-panel that
 *   follows the user's FOV corners.
 */
class SpatialTabGroupManager(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val tabIdGenerator: () -> String = { "tab-" + UUID.randomUUID().toString().take(8) },
    private val stackIdGenerator: () -> String = { "stack-" + UUID.randomUUID().toString().take(8) },
    private val windowIdGenerator: () -> String = { "float-" + UUID.randomUUID().toString().take(8) },
    private val pipIdGenerator: () -> String = { "pip-" + UUID.randomUUID().toString().take(8) },
) {
    private val _state = MutableStateFlow(TabGroupState())
    val state: StateFlow<TabGroupState> = _state

    val tabs: List<SpatialTab> get() = _state.value.tabs
    val stacks: List<SpatialTabStack> get() = _state.value.stacks
    val floatingWindows: List<FloatingTabWindow> get() = _state.value.floatingWindows
    val pipPanels: List<PipPanel> get() = _state.value.pipPanels

    // ── Stacks & tabs ────────────────────────────────────────────────────────

    /** Creates a tabbed stack, optionally seeding its first tab. */
    fun createStack(
        title: String,
        pose: SpatialPose = SpatialPose(),
        initialTab: SpatialTabRequest? = null,
        nowMillis: Long = clock(),
    ): SpatialTabStack {
        val current = _state.value
        var seededTab: SpatialTab? = null
        var tabIds: List<String> = emptyList()
        var activeId: String? = null
        if (initialTab != null) {
            val target = initialTab.target.trim()
            if (target.isNotEmpty()) {
                val tab = SpatialTab(
                    id = tabIdGenerator(),
                    title = initialTab.title.trim().ifEmpty { target },
                    kind = initialTab.kind,
                    target = target,
                    windowId = initialTab.windowId,
                    createdAtMillis = nowMillis,
                )
                seededTab = tab
                tabIds = listOf(tab.id)
                activeId = tab.id
            }
        }
        val stack = SpatialTabStack(
            id = stackIdGenerator(),
            title = title.trim().ifEmpty { "Stack" },
            tabIds = tabIds,
            activeTabId = activeId,
            pose = pose,
            createdAtMillis = nowMillis,
        )
        val tabs = current.tabs + listOfNotNull(seededTab)
        _state.value = current.copy(tabs = tabs, stacks = current.stacks + stack)
        return stack
    }

    /**
     * Adds an Android or web app tab to [stackId]. Re-adding the same
     * kind + target inside the same stack focuses the existing tab instead of
     * creating a duplicate. Returns null for unknown stacks or blank targets.
     */
    fun addTab(
        stackId: String,
        request: SpatialTabRequest,
        nowMillis: Long = clock(),
    ): SpatialTab? {
        val current = _state.value
        val stack = current.stackById(stackId) ?: return null
        val target = request.target.trim()
        if (target.isEmpty()) return null

        val existing = stack.tabIds
            .mapNotNull { current.tabById(it) }
            .firstOrNull { it.kind == request.kind && it.target.equals(target, ignoreCase = true) }
        if (existing != null) {
            if (request.activate) {
                _state.value = current.copy(
                    stacks = current.stacks.map {
                        if (it.id == stackId) it.copy(activeTabId = existing.id) else it
                    },
                )
            }
            return existing
        }

        val tab = SpatialTab(
            id = tabIdGenerator(),
            title = request.title.trim().ifEmpty { target },
            kind = request.kind,
            target = target,
            windowId = request.windowId,
            createdAtMillis = nowMillis,
        )
        val updatedStack = stack.copy(
            tabIds = stack.tabIds + tab.id,
            activeTabId = if (request.activate || stack.activeTabId == null) tab.id else stack.activeTabId,
        )
        _state.value = current.copy(
            tabs = current.tabs + tab,
            stacks = current.stacks.map { if (it.id == stackId) updatedStack else it },
        )
        return tab
    }

    /** Activates an existing tab inside a stack. */
    fun selectTab(stackId: String, tabId: String): SpatialTabStack? {
        val current = _state.value
        val stack = current.stackById(stackId) ?: return null
        if (tabId !in stack.tabIds) return null
        val updated = stack.copy(activeTabId = tabId)
        _state.value = current.copy(
            stacks = current.stacks.map { if (it.id == stackId) updated else it },
        )
        return updated
    }

    /** Cycles the active tab by [delta] (wrapping) for Puck/HUD tab controls. */
    fun selectRelativeTab(stackId: String, delta: Int): SpatialTabStack? {
        val current = _state.value
        val stack = current.stackById(stackId) ?: return null
        if (stack.tabIds.isEmpty()) return null
        val size = stack.tabIds.size
        val currentIndex = stack.tabIds.indexOf(stack.activeTabId).let { if (it < 0) 0 else it }
        val nextIndex = ((currentIndex + delta) % size + size) % size
        return selectTab(stackId, stack.tabIds[nextIndex])
    }

    /**
     * Closes a tab wherever it lives, removing its stack if empty, its floating
     * window if torn out, and any PiP panel mirroring it.
     */
    fun removeTab(tabId: String): SpatialTab? {
        val current = _state.value
        val tab = current.tabById(tabId) ?: return null

        val stack = current.stackForTab(tabId)
        val updatedStacks = if (stack == null) {
            current.stacks
        } else {
            val remaining = stack.tabIds.filterNot { it == tabId }
            if (remaining.isEmpty()) {
                current.stacks.filterNot { it.id == stack.id }
            } else {
                val active = if (stack.activeTabId != tabId) {
                    stack.activeTabId
                } else {
                    val removedIndex = stack.tabIds.indexOf(tabId)
                    remaining[min(removedIndex, remaining.size - 1)]
                }
                current.stacks.map {
                    if (it.id == stack.id) stack.copy(tabIds = remaining, activeTabId = active) else it
                }
            }
        }
        val updatedFloating = current.floatingWindows.filterNot { it.tabId == tabId }
        val removedFloatingIds = current.floatingWindows
            .filter { it.tabId == tabId }
            .map { it.id }
            .toSet()
        val updatedPips = current.pipPanels.filterNot {
            it.tabId == tabId || (it.windowId != null && it.windowId in removedFloatingIds)
        }
        _state.value = current.copy(
            tabs = current.tabs.filterNot { it.id == tabId },
            stacks = updatedStacks,
            floatingWindows = updatedFloating,
            pipPanels = updatedPips,
        )
        return tab
    }

    /** Closes an entire stack and all tabs that belong to it. */
    fun closeStack(stackId: String): SpatialTabStack? {
        val current = _state.value
        val stack = current.stackById(stackId) ?: return null
        val tabIds = stack.tabIds.toSet()
        val removedFloatingIds = current.floatingWindows
            .filter { it.tabId in tabIds }
            .map { it.id }
            .toSet()
        _state.value = current.copy(
            tabs = current.tabs.filterNot { it.id in tabIds },
            stacks = current.stacks.filterNot { it.id == stackId },
            floatingWindows = current.floatingWindows.filterNot { it.tabId in tabIds },
            pipPanels = current.pipPanels.filterNot {
                it.tabId in tabIds || (it.windowId != null && it.windowId in removedFloatingIds)
            },
        )
        return stack
    }

    // ── Tear-out / dock ──────────────────────────────────────────────────────

    /**
     * Tears [tabId] out of its stack into a free-floating window at [pose].
     * If the torn tab was active, the next tab to the right (or the last
     * remaining tab) takes focus. The source stack is removed when emptied.
     */
    fun tearOutTab(
        tabId: String,
        pose: SpatialPose,
        nowMillis: Long = clock(),
    ): TearOutResult? {
        val current = _state.value
        val tab = current.tabById(tabId) ?: return null
        val sourceStack = current.stackForTab(tabId) ?: return null
        val removedIndex = sourceStack.tabIds.indexOf(tabId)
        val remaining = sourceStack.tabIds.filterNot { it == tabId }
        val nextActive = when {
            remaining.isEmpty() -> null
            sourceStack.activeTabId != tabId -> sourceStack.activeTabId
            else -> remaining[min(removedIndex, remaining.size - 1)]
        }
        val stackRemoved = remaining.isEmpty()
        val updatedStacks = if (stackRemoved) {
            current.stacks.filterNot { it.id == sourceStack.id }
        } else {
            current.stacks.map {
                if (it.id == sourceStack.id) {
                    sourceStack.copy(tabIds = remaining, activeTabId = nextActive)
                } else {
                    it
                }
            }
        }
        val floating = FloatingTabWindow(
            id = windowIdGenerator(),
            tabId = tabId,
            pose = pose,
            createdAtMillis = nowMillis,
        )
        // Any PiP already mirroring this tab follows it to the floating window.
        val updatedPips = current.pipPanels.map {
            if (it.tabId == tabId) it.copy(windowId = floating.id) else it
        }
        _state.value = current.copy(
            stacks = updatedStacks,
            floatingWindows = current.floatingWindows + floating,
            pipPanels = updatedPips,
        )
        return TearOutResult(
            tab = tab,
            floatingWindow = floating,
            sourceStackId = sourceStack.id,
            sourceStackActiveTabId = nextActive,
            sourceStackRemoved = stackRemoved,
        )
    }

    /** Tears the currently active tab of [stackId] into a floating window. */
    fun tearOutActiveTab(
        stackId: String,
        pose: SpatialPose = SpatialPose(),
        nowMillis: Long = clock(),
    ): TearOutResult? {
        val activeId = _state.value.stackById(stackId)?.activeTabId ?: return null
        return tearOutTab(activeId, pose, nowMillis)
    }

    /**
     * Docks a torn-out floating window back into [targetStackId] as its active
     * tab. When [targetStackId] is null or missing, a new stack is created at the
     * floating window's pose.
     */
    fun dockFloatingWindow(
        windowId: String,
        targetStackId: String? = null,
        nowMillis: Long = clock(),
    ): SpatialTab? {
        val current = _state.value
        val floating = current.floatingById(windowId) ?: return null
        val tab = current.tabById(floating.tabId) ?: return null
        val target = current.stackById(targetStackId)
        val updatedStacks = if (target != null) {
            current.stacks.map {
                if (it.id == target.id) {
                    target.copy(tabIds = target.tabIds + tab.id, activeTabId = tab.id)
                } else {
                    it
                }
            }
        } else {
            val newStack = SpatialTabStack(
                id = stackIdGenerator(),
                title = tab.title,
                tabIds = listOf(tab.id),
                activeTabId = tab.id,
                pose = floating.pose,
                createdAtMillis = nowMillis,
            )
            current.stacks + newStack
        }
        val updatedPips = current.pipPanels.map {
            if (it.tabId == tab.id && it.windowId == floating.id) it.copy(windowId = null) else it
        }
        _state.value = current.copy(
            stacks = updatedStacks,
            floatingWindows = current.floatingWindows.filterNot { it.id == windowId },
            pipPanels = updatedPips,
        )
        return tab
    }

    /** Closes a floating window (the tab itself stays available unless removed). */
    fun closeFloatingWindow(windowId: String): FloatingTabWindow? {
        val current = _state.value
        val floating = current.floatingById(windowId) ?: return null
        _state.value = current.copy(
            floatingWindows = current.floatingWindows.filterNot { it.id == windowId },
            pipPanels = current.pipPanels.filterNot { it.windowId == windowId },
        )
        return floating
    }

    // ── Corner Picture-in-Picture ────────────────────────────────────────────

    /**
     * Pins a tab (from a stack or a torn-out window) as a corner PiP micro-panel.
     * Re-pinning the same tab moves/resizes its existing PiP instead of adding a
     * duplicate.
     */
    fun pinTabToPip(
        tabId: String,
        corner: PipCorner = PipCorner.BOTTOM_RIGHT,
        radiusMeters: Float = PIP_DEFAULT_RADIUS_METERS,
        widthMeters: Float = PIP_DEFAULT_WIDTH_METERS,
        nowMillis: Long = clock(),
    ): PipPanel? {
        val current = _state.value
        val tab = current.tabById(tabId) ?: return null
        val pose = pipPoseFor(corner, radiusMeters = radiusMeters, widthMeters = widthMeters)
        val existing = current.pipPanels.firstOrNull { it.tabId == tabId }
        if (existing != null) {
            val updated = existing.copy(
                windowId = current.floatingForTab(tabId)?.id ?: existing.windowId,
                title = tab.title,
                kind = tab.kind,
                target = tab.target,
                corner = corner,
                pose = pose,
            )
            _state.value = current.copy(
                pipPanels = current.pipPanels.map { if (it.id == existing.id) updated else it },
            )
            return updated
        }
        val pip = PipPanel(
            id = pipIdGenerator(),
            tabId = tab.id,
            windowId = current.floatingForTab(tab.id)?.id,
            title = tab.title,
            kind = tab.kind,
            target = tab.target,
            corner = corner,
            pose = pose,
            pinnedAtMillis = nowMillis,
        )
        _state.value = current.copy(pipPanels = current.pipPanels + pip)
        return pip
    }

    /** Pins a torn-out floating window as a corner PiP micro-panel. */
    fun pinWindowToPip(
        windowId: String,
        corner: PipCorner = PipCorner.BOTTOM_RIGHT,
        radiusMeters: Float = PIP_DEFAULT_RADIUS_METERS,
        widthMeters: Float = PIP_DEFAULT_WIDTH_METERS,
        nowMillis: Long = clock(),
    ): PipPanel? {
        val current = _state.value
        val floating = current.floatingById(windowId) ?: return null
        val tab = current.tabById(floating.tabId) ?: return null
        val pose = pipPoseFor(corner, radiusMeters = radiusMeters, widthMeters = widthMeters)
        val existing = current.pipPanels.firstOrNull {
            it.windowId == windowId || it.tabId == tab.id
        }
        if (existing != null) {
            val updated = existing.copy(
                tabId = tab.id,
                windowId = windowId,
                title = tab.title,
                kind = tab.kind,
                target = tab.target,
                corner = corner,
                pose = pose,
            )
            _state.value = current.copy(
                pipPanels = current.pipPanels.map { if (it.id == existing.id) updated else it },
            )
            return updated
        }
        val pip = PipPanel(
            id = pipIdGenerator(),
            tabId = tab.id,
            windowId = windowId,
            title = tab.title,
            kind = tab.kind,
            target = tab.target,
            corner = corner,
            pose = pose,
            pinnedAtMillis = nowMillis,
        )
        _state.value = current.copy(pipPanels = current.pipPanels + pip)
        return pip
    }

    /** Moves an existing PiP micro-panel to another FOV corner. */
    fun movePipToCorner(
        pipId: String,
        corner: PipCorner,
        radiusMeters: Float = PIP_DEFAULT_RADIUS_METERS,
        widthMeters: Float? = null,
    ): PipPanel? {
        val current = _state.value
        val existing = current.pipById(pipId) ?: return null
        val pose = pipPoseFor(
            corner = corner,
            radiusMeters = radiusMeters,
            widthMeters = widthMeters ?: existing.pose.widthMeters,
            aspectRatio = existing.pose.aspectRatio,
        )
        val updated = existing.copy(corner = corner, pose = pose)
        _state.value = current.copy(
            pipPanels = current.pipPanels.map { if (it.id == pipId) updated else it },
        )
        return updated
    }

    /** Unpins a PiP micro-panel. */
    fun unpinPip(pipId: String): PipPanel? {
        val current = _state.value
        val existing = current.pipById(pipId) ?: return null
        _state.value = current.copy(pipPanels = current.pipPanels.filterNot { it.id == pipId })
        return existing
    }

    companion object {
        const val PIP_DEFAULT_RADIUS_METERS = 1.8f
        const val PIP_DEFAULT_WIDTH_METERS = 0.44f
        const val PIP_DEFAULT_YAW_DEG = 21f
        const val PIP_DEFAULT_ELEVATION_DEG = 11f
        const val PIP_CURVE_DEG = 18f
        const val PIP_ASPECT_RATIO = 16f / 9f

        /** Builds the compact micro-panel pose at one of the four FOV corners. */
        fun pipPoseFor(
            corner: PipCorner,
            radiusMeters: Float = PIP_DEFAULT_RADIUS_METERS,
            widthMeters: Float = PIP_DEFAULT_WIDTH_METERS,
            aspectRatio: Float = PIP_ASPECT_RATIO,
        ): SpatialPose = SpatialPose.fromSpherical(
            yawDeg = corner.yawSign * PIP_DEFAULT_YAW_DEG,
            elevationDeg = corner.elevationSign * PIP_DEFAULT_ELEVATION_DEG,
            radiusMeters = radiusMeters.coerceIn(
                AuraHardwareProfile.MIN_RADIUS_METERS,
                AuraHardwareProfile.MAX_RADIUS_METERS,
            ),
            widthMeters = widthMeters.coerceIn(
                AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS,
                AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS,
            ),
            aspectRatio = aspectRatio.coerceIn(
                AuraHardwareProfile.MIN_ASPECT_RATIO,
                AuraHardwareProfile.MAX_ASPECT_RATIO,
            ),
            curveDeg = PIP_CURVE_DEG,
        )
    }
}
