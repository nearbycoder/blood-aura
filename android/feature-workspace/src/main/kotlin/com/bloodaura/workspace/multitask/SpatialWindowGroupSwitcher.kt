package com.bloodaura.workspace.multitask

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.SpatialPose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs

/**
 * One window's saved spatial placement inside a [WindowGroupRoom].
 *
 * [pose] carries the full 6DoF transform and the panel curvature; [curveDeg] is
 * kept in sync with `pose.curveDeg` after sanitisation so renderers and
 * persistence readers can use either. [zOrder] is non-negative, with larger
 * values rendered in front of smaller ones. [sticky] is only true on the
 * synthetic placements produced for sticky widgets visible across all rooms.
 */
@Serializable
data class WindowGroupPlacement(
    val windowId: String,
    val pose: SpatialPose = SpatialPose(),
    val curveDeg: Float = pose.curveDeg,
    val zOrder: Int = 0,
    val title: String = "",
    val sticky: Boolean = false,
)

/**
 * One named virtual spatial room / desktop in a [SpatialWindowGroupSwitcher].
 *
 * Every room remembers its own window placements (pose, curvature and z-order),
 * electrochromic dimming level, panel refresh rate and focused window, so
 * switching back restores the exact arrangement the user left behind.
 */
@Serializable
data class WindowGroupRoom(
    val id: String,
    val name: String = "",
    val windows: List<WindowGroupPlacement> = emptyList(),
    val dimmingLevel: Int = 2,
    val refreshRateHz: Int = 90,
    val focusedWindowId: String? = null,
) {
    val windowIds: List<String> get() = windows.map { it.windowId }

    val windowCount: Int get() = windows.size

    val focusedWindow: WindowGroupPlacement?
        get() = focusedWindowId?.let { id -> windows.firstOrNull { it.windowId == id } }

    /** Windows ordered front-to-back (highest z-order first). */
    val orderedWindows: List<WindowGroupPlacement>
        get() = windows.sortedWith(
            compareByDescending<WindowGroupPlacement> { it.zOrder }.thenBy { it.windowId },
        )

    fun window(windowId: String): WindowGroupPlacement? =
        windows.firstOrNull { it.windowId == windowId }

    fun hasWindow(windowId: String): Boolean =
        windows.any { it.windowId == windowId }
}

/**
 * A pinned widget (clock, agenda, etc.) that floats above every room. Sticky
 * widgets are stored once on the switcher rather than per room, so pinning or
 * unpinning one updates every room instantly.
 */
@Serializable
data class StickyRoomWidget(
    val widgetId: String,
    val label: String = "",
    val pose: SpatialPose = SpatialPose(),
    val curveDeg: Float = pose.curveDeg,
    val zOrder: Int = 1000,
)

/** Observable runtime state owned by [SpatialWindowGroupSwitcher]. */
data class WindowGroupSwitcherState(
    val rooms: List<WindowGroupRoom> = emptyList(),
    val activeRoomId: String = "",
    val stickyWidgets: List<StickyRoomWidget> = emptyList(),
    val switchCount: Int = 0,
    val lastSwitchedAtMillis: Long? = null,
) {
    val activeRoom: WindowGroupRoom?
        get() = rooms.firstOrNull { it.id == activeRoomId } ?: rooms.firstOrNull()

    val activeRoomIndex: Int
        get() = rooms.indexOfFirst { it.id == activeRoomId }.let { if (it < 0) 0 else it }

    val activeFocusWindowId: String?
        get() = activeRoom?.focusedWindowId

    fun roomById(roomId: String?): WindowGroupRoom? =
        rooms.firstOrNull { it.id == roomId }
}

/** Versioned persistence envelope for [SpatialWindowGroupSwitcher]. */
@Serializable
data class WindowGroupSwitcherSnapshot(
    val schemaVersion: Int = SCHEMA_VERSION,
    val rooms: List<WindowGroupRoom> = emptyList(),
    val activeRoomId: String = "",
    val stickyWidgets: List<StickyRoomWidget> = emptyList(),
    val switchCount: Int = 0,
    val lastSwitchedAtMillis: Long? = null,
) {
    companion object {
        const val SCHEMA_VERSION = 1
    }
}

/**
 * Virtual spatial room / window-group switcher.
 *
 * Manages up to [MAX_ROOMS] (8) named virtual rooms (built-in `Work`,
 * `Cinema`, `Gaming` and `Travel`, plus user-created rooms). Each room owns:
 *  - its window placements (pose, curvature, z-order),
 *  - an electrochromic dimming level (0..5),
 *  - a display refresh rate normalised to 72 / 90 / 120 Hz,
 *  - an active focused window.
 *
 * Switching is instant via [switchRoom], cyclic via [nextRoom] / [previousRoom]
 * or a horizontal gesture swipe through [onGestureSwipe]. Windows can be moved
 * between rooms with [moveWindowToRoom], and widgets can be pinned sticky
 * across every room with [pinStickyWidget]. The full configuration round-trips
 * through JSON via [toJson] / [fromJson] or [importJson].
 */
class SpatialWindowGroupSwitcher(
    initialRooms: List<WindowGroupRoom> = defaultRooms(),
    initialActiveRoomId: String = WORK_ROOM_ID,
    initialStickyWidgets: List<StickyRoomWidget> = emptyList(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val _state: MutableStateFlow<WindowGroupSwitcherState>
    val state: StateFlow<WindowGroupSwitcherState>

    init {
        val cleanedRooms = sanitizeRooms(initialRooms).ifEmpty { sanitizeRooms(defaultRooms()) }
        val activeId = cleanedRooms.firstOrNull { it.id == initialActiveRoomId.trim() }?.id
            ?: cleanedRooms.first().id
        _state = MutableStateFlow(
            WindowGroupSwitcherState(
                rooms = cleanedRooms,
                activeRoomId = activeId,
                stickyWidgets = sanitizeStickyWidgets(initialStickyWidgets),
            ),
        )
        state = _state
    }

    val rooms: List<WindowGroupRoom> get() = _state.value.rooms
    val activeRoom: WindowGroupRoom? get() = _state.value.activeRoom
    val activeRoomId: String get() = _state.value.activeRoomId
    val activeRoomIndex: Int get() = _state.value.activeRoomIndex
    val activeFocusWindowId: String? get() = _state.value.activeFocusWindowId
    val stickyWidgets: List<StickyRoomWidget> get() = _state.value.stickyWidgets
    val canAddRoom: Boolean get() = _state.value.rooms.size < MAX_ROOMS

    // ── Switching ──────────────────────────────────────────────────────────

    /**
     * Instantly activates [roomId]. Returns the activated room, or null when
     * the room does not exist. Re-selecting the current room is a no-op for
     * [WindowGroupSwitcherState.switchCount] and `lastSwitchedAtMillis`.
     */
    fun switchRoom(roomId: String, nowMillis: Long = clock()): WindowGroupRoom? {
        val current = _state.value
        val target = current.rooms.firstOrNull { it.id == roomId.trim() } ?: return null
        val changed = target.id != current.activeRoomId
        _state.value = current.copy(
            activeRoomId = target.id,
            switchCount = current.switchCount + if (changed) 1 else 0,
            lastSwitchedAtMillis = if (changed) nowMillis else current.lastSwitchedAtMillis,
        )
        return target
    }

    /** Advances to the next room in the ring, wrapping from the last to the first. */
    fun nextRoom(nowMillis: Long = clock()): WindowGroupRoom? = stepRoom(1, nowMillis)

    /** Moves to the previous room in the ring, wrapping from the first to the last. */
    fun previousRoom(nowMillis: Long = clock()): WindowGroupRoom? = stepRoom(-1, nowMillis)

    /**
     * Horizontal gesture swipe handler: a negative [deltaX] (content moving
     * left) advances to [nextRoom], a positive delta returns to [previousRoom].
     * Near-zero and non-finite deltas are ignored.
     */
    fun onGestureSwipe(deltaX: Float, nowMillis: Long = clock()): WindowGroupRoom? {
        if (!deltaX.isFinite() || abs(deltaX) < SWIPE_DELTA_EPSILON) return null
        return if (deltaX < 0f) nextRoom(nowMillis) else previousRoom(nowMillis)
    }

    private fun stepRoom(offset: Int, nowMillis: Long): WindowGroupRoom? {
        val current = _state.value
        if (current.rooms.isEmpty()) return null
        val size = current.rooms.size
        val nextIndex = ((current.activeRoomIndex + offset) % size + size) % size
        return switchRoom(current.rooms[nextIndex].id, nowMillis)
    }

    // ── Room management ────────────────────────────────────────────────────

    /**
     * Creates a named room when fewer than [MAX_ROOMS] rooms exist. When [id]
     * is omitted a unique slug is derived from [name]. Blank names, duplicate
     * explicit ids and calls beyond the 8-room cap return null.
     */
    fun addRoom(
        name: String,
        id: String? = null,
        dimmingLevel: Int = DEFAULT_DIMMING,
        refreshRateHz: Int = DEFAULT_REFRESH_HZ,
        windows: List<WindowGroupPlacement> = emptyList(),
    ): WindowGroupRoom? {
        val current = _state.value
        if (current.rooms.size >= MAX_ROOMS) return null
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return null
        val resolvedId = if (id != null) {
            val slug = slugify(id)
            if (slug.isEmpty() || current.rooms.any { it.id == slug }) return null
            slug
        } else {
            val base = slugify(cleanName).ifEmpty { "room" }
            var candidate = base
            var suffix = 2
            while (current.rooms.any { it.id == candidate }) {
                candidate = "$base-$suffix"
                suffix++
            }
            candidate
        }
        val sanitizedWindows = sanitizePlacements(windows)
        val room = WindowGroupRoom(
            id = resolvedId,
            name = cleanName,
            windows = sanitizedWindows,
            dimmingLevel = dimmingLevel.coerceIn(MIN_DIMMING, MAX_DIMMING),
            refreshRateHz = normalizeRefreshRate(refreshRateHz),
            focusedWindowId = frontmostWindow(sanitizedWindows)?.windowId,
        )
        _state.value = current.copy(rooms = current.rooms + room)
        return room
    }

    /**
     * Updates a room's name, dimming level and/or refresh rate. Dimming is
     * clamped to 0..5 and refresh rates snap to 72 / 90 / 120 Hz. Blank names
     * leave the current name untouched.
     */
    fun updateRoom(
        roomId: String = _state.value.activeRoomId,
        name: String? = null,
        dimmingLevel: Int? = null,
        refreshRateHz: Int? = null,
    ): WindowGroupRoom? {
        val current = _state.value
        val room = current.rooms.firstOrNull { it.id == roomId } ?: return null
        val updated = room.copy(
            name = name?.trim()?.takeIf { it.isNotEmpty() } ?: room.name,
            dimmingLevel = (dimmingLevel ?: room.dimmingLevel).coerceIn(MIN_DIMMING, MAX_DIMMING),
            refreshRateHz = refreshRateHz?.let { normalizeRefreshRate(it) } ?: room.refreshRateHz,
        )
        _state.value = current.copy(
            rooms = current.rooms.map { if (it.id == room.id) updated else it },
        )
        return updated
    }

    /** Updates the dimming level of [roomId] (defaults to the active room). */
    fun setDimmingLevel(
        level: Int,
        roomId: String = _state.value.activeRoomId,
    ): WindowGroupRoom? = updateRoom(roomId = roomId, dimmingLevel = level)

    /** Updates the refresh rate of [roomId] (defaults to the active room). */
    fun setRefreshRate(
        refreshRateHz: Int,
        roomId: String = _state.value.activeRoomId,
    ): WindowGroupRoom? = updateRoom(roomId = roomId, refreshRateHz = refreshRateHz)

    /**
     * Removes [roomId]. The final remaining room cannot be removed. When the
     * active room is removed, the room at the same ring position (or the last
     * remaining room) becomes active.
     */
    fun removeRoom(roomId: String): WindowGroupRoom? {
        val current = _state.value
        if (current.rooms.size <= 1) return null
        val index = current.rooms.indexOfFirst { it.id == roomId }
        if (index < 0) return null
        val removed = current.rooms[index]
        val remaining = current.rooms.filterNot { it.id == roomId }
        val active = if (current.activeRoomId == roomId) {
            remaining[minOf(index, remaining.lastIndex)].id
        } else {
            current.activeRoomId
        }
        _state.value = current.copy(rooms = remaining, activeRoomId = active)
        return removed
    }

    // ── Window placements ──────────────────────────────────────────────────

    /**
     * Inserts or updates [windowId] inside [roomId] (defaults to the active
     * room). Curvature is clamped to 0..60 degrees and synced into the stored
     * pose; negative z-order is clamped to 0. If the room has no focused
     * window yet, the saved window becomes focused.
     */
    fun saveWindowPlacement(
        windowId: String,
        pose: SpatialPose = SpatialPose(),
        zOrder: Int = 0,
        curveDeg: Float = pose.curveDeg,
        title: String = "",
        roomId: String = _state.value.activeRoomId,
    ): WindowGroupPlacement? {
        val current = _state.value
        val room = current.rooms.firstOrNull { it.id == roomId } ?: return null
        val candidate = sanitizePlacement(
            WindowGroupPlacement(
                windowId = windowId,
                pose = pose,
                curveDeg = curveDeg,
                zOrder = zOrder,
                title = title,
            ),
        ) ?: return null
        val existingIndex = room.windows.indexOfFirst { it.windowId == candidate.windowId }
        val windows = if (existingIndex >= 0) {
            room.windows.toMutableList().also { it[existingIndex] = candidate }
        } else {
            room.windows + candidate
        }
        val nextFocus = room.focusedWindowId
            ?.takeIf { id -> windows.any { it.windowId == id } }
            ?: candidate.windowId
        val updated = room.copy(windows = windows, focusedWindowId = nextFocus)
        _state.value = current.copy(
            rooms = current.rooms.map { if (it.id == room.id) updated else it },
        )
        return candidate
    }

    /**
     * Removes [windowId] from [roomId] (defaults to the active room). When the
     * removed window was focused, focus falls back to the frontmost remaining
     * window or null when the room becomes empty.
     */
    fun removeWindow(
        windowId: String,
        roomId: String = _state.value.activeRoomId,
    ): WindowGroupPlacement? {
        val current = _state.value
        val cleanId = windowId.trim()
        val room = current.rooms.firstOrNull { it.id == roomId } ?: return null
        val removed = room.windows.firstOrNull { it.windowId == cleanId } ?: return null
        val remaining = room.windows.filterNot { it.windowId == cleanId }
        val nextFocus = if (room.focusedWindowId == cleanId) {
            frontmostWindow(remaining)?.windowId
        } else {
            room.focusedWindowId
        }
        val updated = room.copy(windows = remaining, focusedWindowId = nextFocus)
        _state.value = current.copy(
            rooms = current.rooms.map { if (it.id == room.id) updated else it },
        )
        return removed
    }

    /**
     * Focuses [windowId] inside [roomId] (defaults to the active room). Pass
     * null or blank to clear focus. Focusing a window that is not present in
     * the room returns null and leaves state unchanged.
     */
    fun setFocusedWindow(
        windowId: String?,
        roomId: String = _state.value.activeRoomId,
    ): WindowGroupRoom? {
        val current = _state.value
        val room = current.rooms.firstOrNull { it.id == roomId } ?: return null
        val cleanId = windowId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanId != null && room.windows.none { it.windowId == cleanId }) return null
        val updated = room.copy(focusedWindowId = cleanId)
        _state.value = current.copy(
            rooms = current.rooms.map { if (it.id == room.id) updated else it },
        )
        return updated
    }

    /**
     * Moves [windowId] from [fromRoomId] (defaults to the active room) into
     * [toRoomId], preserving pose, curvature, z-order and title. Returns the
     * moved placement, or null when either room/window is missing, both rooms
     * are the same, or the destination already contains that window id.
     *
     * Source focus is repaired to the frontmost remaining window; destination
     * focus is kept, or adopts the moved window when it had no focus.
     */
    fun moveWindowToRoom(
        windowId: String,
        toRoomId: String,
        fromRoomId: String = _state.value.activeRoomId,
    ): WindowGroupPlacement? {
        val current = _state.value
        val cleanId = windowId.trim()
        if (cleanId.isEmpty() || fromRoomId == toRoomId) return null
        val source = current.rooms.firstOrNull { it.id == fromRoomId } ?: return null
        val destination = current.rooms.firstOrNull { it.id == toRoomId } ?: return null
        val placement = source.windows.firstOrNull { it.windowId == cleanId } ?: return null
        if (destination.windows.any { it.windowId == cleanId }) return null
        val sourceRemaining = source.windows.filterNot { it.windowId == cleanId }
        val sourceFocus = if (source.focusedWindowId == cleanId) {
            frontmostWindow(sourceRemaining)?.windowId
        } else {
            source.focusedWindowId
        }
        val moved = placement.copy(sticky = false)
        val destinationWindows = destination.windows + moved
        val destinationFocus = destination.focusedWindowId ?: cleanId
        val updatedRooms = current.rooms.map { room ->
            when (room.id) {
                source.id -> room.copy(windows = sourceRemaining, focusedWindowId = sourceFocus)
                destination.id -> room.copy(
                    windows = destinationWindows,
                    focusedWindowId = destinationFocus,
                )
                else -> room
            }
        }
        _state.value = current.copy(rooms = updatedRooms)
        return moved
    }

    // ── Sticky across-all-rooms widgets ────────────────────────────────────

    /**
     * Pins a widget (clock, agenda, etc.) so it is overlaid in every room.
     * Sticky widgets default to z-order [STICKY_BASE_Z_ORDER] so they float
     * above normal room windows. Duplicate ids and invalid poses return null.
     */
    fun pinStickyWidget(
        widgetId: String,
        label: String = "",
        pose: SpatialPose = SpatialPose(),
        curveDeg: Float = pose.curveDeg,
        zOrder: Int = STICKY_BASE_Z_ORDER,
    ): StickyRoomWidget? {
        val current = _state.value
        val cleanId = widgetId.trim()
        if (cleanId.isEmpty()) return null
        if (current.stickyWidgets.any { it.widgetId == cleanId }) return null
        if (!hasFinitePose(pose) || !curveDeg.isFinite()) return null
        val curve = curveDeg.coerceIn(MIN_CURVE_DEG, MAX_CURVE_DEG)
        val widget = StickyRoomWidget(
            widgetId = cleanId,
            label = label.trim(),
            pose = pose.copy(curveDeg = curve),
            curveDeg = curve,
            zOrder = zOrder.coerceAtLeast(0),
        )
        _state.value = current.copy(stickyWidgets = current.stickyWidgets + widget)
        return widget
    }

    /** Unpins a sticky widget from every room. Returns the removed widget or null. */
    fun unpinStickyWidget(widgetId: String): StickyRoomWidget? {
        val current = _state.value
        val cleanId = widgetId.trim()
        val existing = current.stickyWidgets.firstOrNull { it.widgetId == cleanId } ?: return null
        _state.value = current.copy(
            stickyWidgets = current.stickyWidgets.filterNot { it.widgetId == cleanId },
        )
        return existing
    }

    fun isSticky(widgetId: String): Boolean =
        _state.value.stickyWidgets.any { it.widgetId == widgetId.trim() }

    fun stickyWidget(widgetId: String): StickyRoomWidget? =
        _state.value.stickyWidgets.firstOrNull { it.widgetId == widgetId.trim() }

    /**
     * Returns the placements visible in [roomId] (defaults to the active room),
     * ordered front-to-back by z-order. Sticky widgets are merged in by default
     * and win over a room placement sharing the same id; pass
     * [includeSticky] = false to inspect only the room's own windows.
     */
    fun placementsForRoom(
        roomId: String? = null,
        includeSticky: Boolean = true,
    ): List<WindowGroupPlacement> {
        val current = _state.value
        val resolvedId = roomId?.trim()?.takeIf { it.isNotEmpty() } ?: current.activeRoomId
        val room = current.rooms.firstOrNull { it.id == resolvedId } ?: return emptyList()
        val merged = LinkedHashMap<String, WindowGroupPlacement>()
        for (placement in room.windows) {
            merged[placement.windowId] = placement.copy(sticky = false)
        }
        if (includeSticky) {
            for (widget in current.stickyWidgets) {
                merged[widget.widgetId] = WindowGroupPlacement(
                    windowId = widget.widgetId,
                    pose = widget.pose.copy(curveDeg = widget.curveDeg),
                    curveDeg = widget.curveDeg,
                    zOrder = widget.zOrder,
                    title = widget.label,
                    sticky = true,
                )
            }
        }
        return merged.values.sortedWith(
            compareByDescending<WindowGroupPlacement> { it.zOrder }
                .thenByDescending { it.sticky }
                .thenBy { it.windowId },
        )
    }

    // ── Persistence ────────────────────────────────────────────────────────

    /** Captures the full switcher configuration as a serialisable snapshot. */
    fun snapshot(): WindowGroupSwitcherSnapshot {
        val current = _state.value
        return WindowGroupSwitcherSnapshot(
            rooms = current.rooms,
            activeRoomId = current.activeRoomId,
            stickyWidgets = current.stickyWidgets,
            switchCount = current.switchCount,
            lastSwitchedAtMillis = current.lastSwitchedAtMillis,
        )
    }

    /** Serialises rooms, windows, sticky widgets and active room to JSON. */
    fun toJson(): String = persistenceJson.encodeToString(snapshot())

    /**
     * Replaces the current state with the snapshot encoded in [raw]. Returns
     * false and leaves state untouched when the payload is malformed or has no
     * valid rooms.
     */
    fun importJson(raw: String): Boolean {
        val restored = decodeSnapshot(raw) ?: return false
        _state.value = restored
        return true
    }

    // ── Internals ──────────────────────────────────────────────────────────

    companion object {
        /** Hard cap on virtual spatial rooms managed by one switcher. */
        const val MAX_ROOMS = 8

        const val MIN_DIMMING = 0
        const val MAX_DIMMING = 5
        const val DEFAULT_DIMMING = 2
        const val DEFAULT_REFRESH_HZ = 90
        const val MIN_CURVE_DEG = 0f
        const val MAX_CURVE_DEG = 60f
        const val STICKY_BASE_Z_ORDER = 1000

        const val WORK_ROOM_ID = "work"
        const val CINEMA_ROOM_ID = "cinema"
        const val GAMING_ROOM_ID = "gaming"
        const val TRAVEL_ROOM_ID = "travel"

        private const val SWIPE_DELTA_EPSILON = 0.001f

        private val persistenceJson: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            isLenient = true
            allowSpecialFloatingPointValues = true
        }

        /** The four tuned built-in rooms. */
        fun defaultRooms(): List<WindowGroupRoom> = listOf(
            WindowGroupRoom(
                id = WORK_ROOM_ID,
                name = "Work",
                dimmingLevel = 2,
                refreshRateHz = 90,
            ),
            WindowGroupRoom(
                id = CINEMA_ROOM_ID,
                name = "Cinema",
                dimmingLevel = 5,
                refreshRateHz = 90,
            ),
            WindowGroupRoom(
                id = GAMING_ROOM_ID,
                name = "Gaming",
                dimmingLevel = 4,
                refreshRateHz = 120,
            ),
            WindowGroupRoom(
                id = TRAVEL_ROOM_ID,
                name = "Travel",
                dimmingLevel = 1,
                refreshRateHz = 90,
            ),
        )

        /** Snaps any requested refresh rate onto the nearest supported (72/90/120 Hz) mode. */
        fun normalizeRefreshRate(refreshRateHz: Int): Int =
            AuraHardwareProfile.REFRESH_RATES.minByOrNull {
                abs(it.toLong() - refreshRateHz.toLong())
            } ?: DEFAULT_REFRESH_HZ

        /**
         * Restores a switcher from JSON produced by [toJson]. Returns null for
         * malformed payloads or payloads with no valid rooms. Decoded values are
         * sanitised (<=8 rooms, clamped dimming/curves/z-order, normalised
         * refresh rates, validated focus and active room).
         */
        fun fromJson(
            raw: String,
            clock: () -> Long = { System.currentTimeMillis() },
        ): SpatialWindowGroupSwitcher? {
            val restored = decodeSnapshot(raw) ?: return null
            val switcher = SpatialWindowGroupSwitcher(
                initialRooms = restored.rooms,
                initialActiveRoomId = restored.activeRoomId,
                initialStickyWidgets = restored.stickyWidgets,
                clock = clock,
            )
            switcher._state.value = switcher._state.value.copy(
                switchCount = restored.switchCount,
                lastSwitchedAtMillis = restored.lastSwitchedAtMillis,
            )
            return switcher
        }

        private fun decodeSnapshot(raw: String): WindowGroupSwitcherState? {
            val snapshot = try {
                persistenceJson.decodeFromString<WindowGroupSwitcherSnapshot>(raw)
            } catch (_: Exception) {
                return null
            }
            val rooms = sanitizeRooms(snapshot.rooms)
            if (rooms.isEmpty()) return null
            val activeId = rooms.firstOrNull { it.id == snapshot.activeRoomId.trim() }?.id
                ?: rooms.first().id
            return WindowGroupSwitcherState(
                rooms = rooms,
                activeRoomId = activeId,
                stickyWidgets = sanitizeStickyWidgets(snapshot.stickyWidgets),
                switchCount = snapshot.switchCount.coerceAtLeast(0),
                lastSwitchedAtMillis = snapshot.lastSwitchedAtMillis,
            )
        }

        private fun sanitizeRooms(rawRooms: List<WindowGroupRoom>): List<WindowGroupRoom> {
            val seen = HashSet<String>()
            val result = ArrayList<WindowGroupRoom>(minOf(rawRooms.size, MAX_ROOMS))
            for (raw in rawRooms) {
                if (result.size >= MAX_ROOMS) break
                val id = raw.id.trim()
                if (id.isEmpty() || !seen.add(id)) continue
                val windows = sanitizePlacements(raw.windows)
                val requestedFocus = raw.focusedWindowId?.trim()?.takeIf { it.isNotEmpty() }
                val focus = when {
                    requestedFocus == null -> null
                    windows.any { it.windowId == requestedFocus } -> requestedFocus
                    else -> frontmostWindow(windows)?.windowId
                }
                result += raw.copy(
                    id = id,
                    name = raw.name.trim().ifEmpty { id },
                    windows = windows,
                    dimmingLevel = raw.dimmingLevel.coerceIn(MIN_DIMMING, MAX_DIMMING),
                    refreshRateHz = normalizeRefreshRate(raw.refreshRateHz),
                    focusedWindowId = focus,
                )
            }
            return result
        }

        private fun sanitizePlacements(raw: List<WindowGroupPlacement>): List<WindowGroupPlacement> {
            val seen = HashSet<String>()
            val result = ArrayList<WindowGroupPlacement>(raw.size)
            for (item in raw) {
                val clean = sanitizePlacement(item) ?: continue
                if (seen.add(clean.windowId)) result += clean
            }
            return result
        }

        private fun sanitizePlacement(raw: WindowGroupPlacement): WindowGroupPlacement? {
            val id = raw.windowId.trim()
            if (id.isEmpty()) return null
            if (!hasFinitePose(raw.pose) || !raw.curveDeg.isFinite()) return null
            val curve = raw.curveDeg.coerceIn(MIN_CURVE_DEG, MAX_CURVE_DEG)
            return raw.copy(
                windowId = id,
                pose = raw.pose.copy(curveDeg = curve),
                curveDeg = curve,
                zOrder = raw.zOrder.coerceAtLeast(0),
                title = raw.title.trim(),
                sticky = false,
            )
        }

        private fun sanitizeStickyWidgets(rawWidgets: List<StickyRoomWidget>): List<StickyRoomWidget> {
            val seen = HashSet<String>()
            val result = ArrayList<StickyRoomWidget>(rawWidgets.size)
            for (raw in rawWidgets) {
                val id = raw.widgetId.trim()
                if (id.isEmpty() || !seen.add(id)) continue
                if (!hasFinitePose(raw.pose) || !raw.curveDeg.isFinite()) continue
                val curve = raw.curveDeg.coerceIn(MIN_CURVE_DEG, MAX_CURVE_DEG)
                result += raw.copy(
                    widgetId = id,
                    label = raw.label.trim(),
                    pose = raw.pose.copy(curveDeg = curve),
                    curveDeg = curve,
                    zOrder = raw.zOrder.coerceAtLeast(0),
                )
            }
            return result
        }

        private fun frontmostWindow(windows: List<WindowGroupPlacement>): WindowGroupPlacement? =
            windows.maxByOrNull { it.zOrder }

        private fun hasFinitePose(pose: SpatialPose): Boolean =
            pose.x.isFinite() &&
                pose.y.isFinite() &&
                pose.z.isFinite() &&
                pose.yawDeg.isFinite() &&
                pose.pitchDeg.isFinite() &&
                pose.scale.isFinite() &&
                pose.widthMeters.isFinite() &&
                pose.aspectRatio.isFinite() &&
                pose.curveDeg.isFinite()

        private fun slugify(raw: String): String {
            val builder = StringBuilder(raw.length)
            var lastDash = true
            for (char in raw.trim().lowercase()) {
                if (char.isLetterOrDigit()) {
                    builder.append(char)
                    lastDash = false
                } else if (!lastDash) {
                    builder.append('-')
                    lastDash = true
                }
            }
            return builder.toString().trim('-')
        }
    }
}
