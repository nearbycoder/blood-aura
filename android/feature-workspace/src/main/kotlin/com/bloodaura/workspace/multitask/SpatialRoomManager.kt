package com.bloodaura.workspace.multitask

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.WorkspaceLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import kotlin.math.abs

/** How the user asked to change virtual rooms. */
enum class RoomSwitchSource(val label: String) {
    PUCK_SWIPE("Puck 3-Finger Swipe"),
    VOICE("Voice"),
    HUD_PILL("HUD Pill"),
    API("API"),
}

/** Direction of a horizontal Puck three-finger swipe. */
enum class RoomSwipeDirection {
    /** Content moves left: advance to the next room. */
    LEFT,

    /** Content moves right: return to the previous room. */
    RIGHT,
}

/**
 * One virtual spatial desktop. Every room remembers its own window ids,
 * experience mode, electrochromic dimming level and anchor layout so switching
 * back restores the exact multi-app arrangement the user left behind.
 */
data class SpatialRoom(
    val id: String,
    val label: String,
    val subtitle: String = "",
    val mode: AuraMode,
    val dimmingLevel: Int = mode.defaultDimming,
    val layout: WorkspaceLayout = mode.defaultLayout,
    val layoutRadiusMeters: Float = layout.defaultRadiusMeters,
    val layoutCurvatureDeg: Float = layout.defaultCurvatureDeg,
    val windowIds: List<String> = emptyList(),
    val custom: Boolean = false,
    val accentHex: String = "#FF3B5C",
    val createdAtMillis: Long = 0L,
) {
    val dimmingLabel: String
        get() = when (dimmingLevel.coerceIn(DIMMING_MIN, DIMMING_MAX)) {
            0 -> "Clear Passthrough"
            1 -> "Light Tint"
            2 -> "Command Center"
            3 -> "Focus"
            4 -> "Gaming"
            else -> "Cinema Blackout"
        }

    val targetRefreshHz: Int get() = mode.targetRefreshHz

    val windowCount: Int get() = windowIds.size

    companion object {
        const val DIMMING_MIN = 0
        const val DIMMING_MAX = 5
    }
}

/** Observable state owned by [SpatialRoomManager]. */
data class RoomManagerState(
    val rooms: List<SpatialRoom> = emptyList(),
    val activeRoomId: String = "",
    val lastSwitchSource: RoomSwitchSource? = null,
    val lastSwitchedAtMillis: Long? = null,
    val switchCount: Int = 0,
) {
    val activeRoom: SpatialRoom?
        get() = rooms.firstOrNull { it.id == activeRoomId } ?: rooms.firstOrNull()

    val activeIndex: Int
        get() = rooms.indexOfFirst { it.id == activeRoomId }.let { if (it < 0) 0 else it }

    val customRooms: List<SpatialRoom> get() = rooms.filter { it.custom }

    fun roomById(roomId: String?): SpatialRoom? = rooms.firstOrNull { it.id == roomId }
}

/** Outcome of a room activation request. */
data class RoomSwitchResult(
    val room: SpatialRoom,
    val previousRoom: SpatialRoom?,
    val source: RoomSwitchSource,
    val switched: Boolean,
    val switchedAtMillis: Long,
)

/**
 * Virtual Spatial Rooms / Desktops manager.
 *
 * Ships with four tuned built-in rooms (Work Room, Media Lounge, Gaming Den,
 * Dev Lab) and supports unlimited custom user rooms. Switching is instant and
 * can be triggered by:
 *  - a Puck three-finger horizontal swipe ([onPuckThreeFingerSwipe]),
 *  - natural voice phrasing ([handleVoiceCommand]), or
 *  - a HUD room pill tap ([handleHudPill]).
 */
class SpatialRoomManager(
    initialRooms: List<SpatialRoom> = builtInRooms(),
    initialActiveRoomId: String = WORK_ROOM_ID,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { "room-" + UUID.randomUUID().toString().take(8) },
) {
    private val _state: MutableStateFlow<RoomManagerState>
    val state: StateFlow<RoomManagerState>

    init {
        val seeded = if (initialRooms.isEmpty()) builtInRooms() else initialRooms
        val rooms = sanitizeRooms(seeded)
        val active = rooms.firstOrNull { it.id == initialActiveRoomId }?.id
            ?: rooms.firstOrNull()?.id
            ?: ""
        _state = MutableStateFlow(RoomManagerState(rooms = rooms, activeRoomId = active))
        state = _state
    }

    val rooms: List<SpatialRoom> get() = _state.value.rooms
    val activeRoom: SpatialRoom? get() = _state.value.activeRoom
    val activeRoomId: String get() = _state.value.activeRoomId
    val customRooms: List<SpatialRoom> get() = _state.value.customRooms

    // ── Switching ────────────────────────────────────────────────────────────

    /**
     * Activates [roomId] immediately. When [outgoingWindowIds] is provided the
     * currently active room remembers those window ids before the switch, which
     * lets callers checkpoint the outgoing desktop in one call.
     */
    fun switchRoom(
        roomId: String,
        source: RoomSwitchSource = RoomSwitchSource.API,
        nowMillis: Long = clock(),
        outgoingWindowIds: List<String>? = null,
    ): RoomSwitchResult? {
        val current = _state.value
        val previous = current.rooms.firstOrNull { it.id == current.activeRoomId }
        val target = current.rooms.firstOrNull { it.id == roomId } ?: return null
        val roomsWithCheckpoint = if (outgoingWindowIds != null && previous != null) {
            current.rooms.map { room ->
                if (room.id == previous.id) {
                    room.copy(windowIds = outgoingWindowIds.distinct())
                } else {
                    room
                }
            }
        } else {
            current.rooms
        }
        val activated = roomsWithCheckpoint.first { it.id == target.id }
        val switched = previous?.id != activated.id
        _state.value = current.copy(
            rooms = roomsWithCheckpoint,
            activeRoomId = activated.id,
            lastSwitchSource = source,
            lastSwitchedAtMillis = nowMillis,
            switchCount = current.switchCount + if (switched) 1 else 0,
        )
        return RoomSwitchResult(
            room = activated,
            previousRoom = previous,
            source = source,
            switched = switched,
            switchedAtMillis = nowMillis,
        )
    }

    /**
     * Puck three-finger swipe handler. Swiping left (content moves left) walks
     * forward to the next room; swiping right walks back. Both wrap around the
     * ordered room ring.
     */
    fun onPuckThreeFingerSwipe(
        direction: RoomSwipeDirection,
        nowMillis: Long = clock(),
    ): RoomSwitchResult? {
        val offset = when (direction) {
            RoomSwipeDirection.LEFT -> 1
            RoomSwipeDirection.RIGHT -> -1
        }
        return stepRoom(offset, RoomSwitchSource.PUCK_SWIPE, nowMillis)
    }

    /** Convenience overload for raw horizontal Puck swipe deltas. */
    fun onPuckThreeFingerSwipe(
        deltaX: Float,
        nowMillis: Long = clock(),
    ): RoomSwitchResult? {
        if (!deltaX.isFinite() || abs(deltaX) < SWIPE_DELTA_EPSILON) return null
        val direction = if (deltaX < 0f) RoomSwipeDirection.LEFT else RoomSwipeDirection.RIGHT
        return onPuckThreeFingerSwipe(direction, nowMillis)
    }

    /**
     * Voice room switching. Understands direct room phrases ("switch to Media
     * Lounge", "open Dev Lab", custom room labels) as well as relative commands
     * ("next room", "previous room", "go back a desktop").
     */
    fun handleVoiceCommand(utterance: String, nowMillis: Long = clock()): RoomSwitchResult? {
        val normalized = normalizeText(utterance)
        if (normalized.isEmpty()) return null
        if (asksForNextRoom(normalized)) {
            return stepRoom(1, RoomSwitchSource.VOICE, nowMillis)
        }
        if (asksForPreviousRoom(normalized)) {
            return stepRoom(-1, RoomSwitchSource.VOICE, nowMillis)
        }
        val target = findRoomByQuery(utterance) ?: return null
        return switchRoom(target.id, RoomSwitchSource.VOICE, nowMillis)
    }

    /** Switches from a HUD room pill by exact room id. */
    fun handleHudPill(roomId: String, nowMillis: Long = clock()): RoomSwitchResult? =
        switchRoom(roomId.trim(), RoomSwitchSource.HUD_PILL, nowMillis)

    /** Resolves a natural-language room query to the best matching room. */
    fun findRoomByQuery(query: String): SpatialRoom? {
        val normalized = normalizeText(query)
        if (normalized.isEmpty()) return null
        var best: SpatialRoom? = null
        var bestLength = 0
        for (room in _state.value.rooms) {
            for (alias in aliasesFor(room)) {
                if (alias.length <= bestLength) continue
                val pattern = Regex("(^| )" + Regex.escape(alias) + "( |$)")
                if (pattern.containsMatchIn(normalized)) {
                    best = room
                    bestLength = alias.length
                }
            }
        }
        return best
    }

    private fun stepRoom(offset: Int, source: RoomSwitchSource, nowMillis: Long): RoomSwitchResult? {
        val current = _state.value
        if (current.rooms.isEmpty()) return null
        val size = current.rooms.size
        val index = current.activeIndex
        val nextIndex = ((index + offset) % size + size) % size
        return switchRoom(current.rooms[nextIndex].id, source, nowMillis)
    }

    // ── Room CRUD ────────────────────────────────────────────────────────────

    /**
     * Creates a custom room. Unlimited custom rooms are supported. When [id] is
     * omitted a unique slug is derived from [label]; an explicit duplicate id
     * returns null.
     */
    fun createRoom(
        label: String,
        mode: AuraMode = AuraMode.COMMAND_CENTER,
        dimmingLevel: Int? = null,
        layout: WorkspaceLayout? = null,
        layoutRadiusMeters: Float? = null,
        layoutCurvatureDeg: Float? = null,
        accentHex: String = "#38BDF8",
        id: String? = null,
        nowMillis: Long = clock(),
    ): SpatialRoom? {
        val cleanLabel = label.trim()
        if (cleanLabel.isEmpty()) return null
        val current = _state.value
        val resolvedId = if (id != null) {
            val cleanId = slugify(id)
            if (cleanId.isEmpty() || current.rooms.any { it.id == cleanId }) return null
            cleanId
        } else {
            val base = slugify(cleanLabel).ifEmpty { "room" }
            var candidate = base
            var suffix = 2
            while (current.rooms.any { it.id == candidate }) {
                candidate = "$base-$suffix"
                suffix++
            }
            candidate
        }
        val resolvedLayout = layout ?: mode.defaultLayout
        val room = SpatialRoom(
            id = resolvedId,
            label = cleanLabel,
            subtitle = "Custom desktop",
            mode = mode,
            dimmingLevel = (dimmingLevel ?: mode.defaultDimming).coerceIn(
                SpatialRoom.DIMMING_MIN,
                SpatialRoom.DIMMING_MAX,
            ),
            layout = resolvedLayout,
            layoutRadiusMeters = (layoutRadiusMeters ?: resolvedLayout.defaultRadiusMeters).coerceIn(
                AuraHardwareProfile.MIN_RADIUS_METERS,
                AuraHardwareProfile.MAX_RADIUS_METERS,
            ),
            layoutCurvatureDeg = (layoutCurvatureDeg ?: resolvedLayout.defaultCurvatureDeg).coerceIn(
                AuraHardwareProfile.MIN_CURVE_DEG,
                AuraHardwareProfile.MAX_CURVE_DEG,
            ),
            custom = true,
            accentHex = accentHex,
            createdAtMillis = nowMillis,
        )
        _state.value = current.copy(rooms = current.rooms + room)
        return room
    }

    /**
     * Updates a room configuration. Changing [mode] without an explicit
     * [layout] adopts the mode's default layout, radius, curvature and dimming
     * unless those fields are supplied explicitly. Values are clamped into the
     * XREAL Aura hardware envelope.
     */
    fun updateRoom(
        roomId: String,
        label: String? = null,
        mode: AuraMode? = null,
        dimmingLevel: Int? = null,
        layout: WorkspaceLayout? = null,
        layoutRadiusMeters: Float? = null,
        layoutCurvatureDeg: Float? = null,
        accentHex: String? = null,
    ): SpatialRoom? {
        val current = _state.value
        val existing = current.rooms.firstOrNull { it.id == roomId } ?: return null
        val cleanLabel = label?.trim()?.takeIf { it.isNotEmpty() } ?: existing.label
        val nextMode = mode ?: existing.mode
        val modeChanged = nextMode != existing.mode
        val nextLayout = layout ?: if (modeChanged) nextMode.defaultLayout else existing.layout
        val layoutChanged = layout != null || modeChanged
        val nextDimming = (
            dimmingLevel
                ?: if (modeChanged) nextMode.defaultDimming else existing.dimmingLevel
            ).coerceIn(SpatialRoom.DIMMING_MIN, SpatialRoom.DIMMING_MAX)
        val nextRadius = (
            layoutRadiusMeters
                ?: if (layoutChanged) nextLayout.defaultRadiusMeters else existing.layoutRadiusMeters
            ).coerceIn(AuraHardwareProfile.MIN_RADIUS_METERS, AuraHardwareProfile.MAX_RADIUS_METERS)
        val nextCurvature = (
            layoutCurvatureDeg
                ?: if (layoutChanged) nextLayout.defaultCurvatureDeg else existing.layoutCurvatureDeg
            ).coerceIn(AuraHardwareProfile.MIN_CURVE_DEG, AuraHardwareProfile.MAX_CURVE_DEG)
        val updated = existing.copy(
            label = cleanLabel,
            mode = nextMode,
            dimmingLevel = nextDimming,
            layout = nextLayout,
            layoutRadiusMeters = nextRadius,
            layoutCurvatureDeg = nextCurvature,
            accentHex = accentHex?.trim()?.takeIf { it.isNotEmpty() } ?: existing.accentHex,
        )
        _state.value = current.copy(
            rooms = current.rooms.map { room -> if (room.id == roomId) updated else room },
        )
        return updated
    }

    /** Deletes a custom room. Built-in rooms and unknown ids return null. */
    fun deleteRoom(roomId: String): SpatialRoom? {
        val current = _state.value
        val target = current.rooms.firstOrNull { it.id == roomId } ?: return null
        if (!target.custom) return null
        val remaining = current.rooms.filterNot { it.id == roomId }
        val active = if (current.activeRoomId == roomId) {
            remaining.firstOrNull()?.id ?: ""
        } else {
            current.activeRoomId
        }
        _state.value = current.copy(rooms = remaining, activeRoomId = active)
        return target
    }

    // ── Per-room memory ──────────────────────────────────────────────────────

    /** Stores the exact window ids open in [roomId] (defaults to active room). */
    fun rememberWindows(
        windowIds: List<String>,
        roomId: String = _state.value.activeRoomId,
    ): SpatialRoom? {
        val current = _state.value
        val existing = current.rooms.firstOrNull { it.id == roomId } ?: return null
        val updated = existing.copy(windowIds = windowIds.distinct())
        _state.value = current.copy(
            rooms = current.rooms.map { room -> if (room.id == roomId) updated else room },
        )
        return updated
    }

    /** Alias that stores the window ids on the currently active room. */
    fun rememberActiveRoomWindows(windowIds: List<String>): SpatialRoom? =
        rememberWindows(windowIds, _state.value.activeRoomId)

    /** Adds one window id to a room if it is not already remembered. */
    fun rememberWindow(
        windowId: String,
        roomId: String = _state.value.activeRoomId,
    ): SpatialRoom? {
        val clean = windowId.trim()
        if (clean.isEmpty()) return null
        val existing = _state.value.rooms.firstOrNull { it.id == roomId } ?: return null
        if (clean in existing.windowIds) return existing
        return rememberWindows(existing.windowIds + clean, roomId)
    }

    /** Forgets a window id across every room (e.g. after the window closes). */
    fun forgetWindow(windowId: String): Int {
        val current = _state.value
        var changed = 0
        val rooms = current.rooms.map { room ->
            if (windowId in room.windowIds) {
                changed++
                room.copy(windowIds = room.windowIds.filterNot { it == windowId })
            } else {
                room
            }
        }
        if (changed > 0) {
            _state.value = current.copy(rooms = rooms)
        }
        return changed
    }

    fun windowsForRoom(roomId: String): List<String> =
        _state.value.rooms.firstOrNull { it.id == roomId }?.windowIds ?: emptyList()

    // ── Internals ────────────────────────────────────────────────────────────

    private fun sanitizeRooms(rooms: List<SpatialRoom>): List<SpatialRoom> {
        val seen = mutableSetOf<String>()
        val cleaned = ArrayList<SpatialRoom>(rooms.size)
        for (room in rooms) {
            val cleanId = room.id.trim()
            if (cleanId.isEmpty() || !seen.add(cleanId)) continue
            cleaned += room.copy(
                id = cleanId,
                label = room.label.trim().ifEmpty { cleanId },
                dimmingLevel = room.dimmingLevel.coerceIn(SpatialRoom.DIMMING_MIN, SpatialRoom.DIMMING_MAX),
                layoutRadiusMeters = room.layoutRadiusMeters.coerceIn(
                    AuraHardwareProfile.MIN_RADIUS_METERS,
                    AuraHardwareProfile.MAX_RADIUS_METERS,
                ),
                layoutCurvatureDeg = room.layoutCurvatureDeg.coerceIn(
                    AuraHardwareProfile.MIN_CURVE_DEG,
                    AuraHardwareProfile.MAX_CURVE_DEG,
                ),
                windowIds = room.windowIds.distinct(),
            )
        }
        return cleaned
    }

    private fun aliasesFor(room: SpatialRoom): List<String> {
        val aliases = mutableListOf(
            room.label,
            room.id.replace('-', ' ').replace('_', ' '),
        )
        when (room.id) {
            WORK_ROOM_ID -> aliases += listOf("work", "office", "productivity")
            MEDIA_LOUNGE_ID -> aliases += listOf(
                "media", "cinema", "lounge", "movie", "movies", "theater", "theatre", "entertainment",
            )
            GAMING_DEN_ID -> aliases += listOf("gaming", "game", "games", "gaming room", "play")
            DEV_LAB_ID -> aliases += listOf("dev", "developer", "development", "coding", "code", "lab", "engineering")
        }
        return aliases.map { normalizeText(it) }.filter { it.isNotEmpty() }.distinct()
    }

    private fun asksForNextRoom(normalized: String): Boolean =
        normalized == "next" ||
            normalized == "next room" ||
            normalized == "next desktop" ||
            normalized.contains("next room") ||
            normalized.contains("next workspace") ||
            normalized.contains("next desktop") ||
            normalized.contains("switch forward")

    private fun asksForPreviousRoom(normalized: String): Boolean =
        normalized == "previous" ||
            normalized == "previous room" ||
            normalized == "previous desktop" ||
            normalized.contains("previous room") ||
            normalized.contains("previous workspace") ||
            normalized.contains("previous desktop") ||
            normalized.contains("last room") ||
            normalized.contains("back room") ||
            normalized.contains("switch back")

    private fun normalizeText(raw: String): String {
        val builder = StringBuilder(raw.length)
        for (char in raw.lowercase()) {
            if (char.isLetterOrDigit()) builder.append(char) else builder.append(' ')
        }
        return builder.toString().replace(Regex("\\s+"), " ").trim()
    }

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

    companion object {
        const val WORK_ROOM_ID = "work-room"
        const val MEDIA_LOUNGE_ID = "media-lounge"
        const val GAMING_DEN_ID = "gaming-den"
        const val DEV_LAB_ID = "dev-lab"

        private const val SWIPE_DELTA_EPSILON = 0.001f

        /** The four tuned built-in virtual desktops. */
        fun builtInRooms(): List<SpatialRoom> = listOf(
            SpatialRoom(
                id = WORK_ROOM_ID,
                label = "Work Room",
                subtitle = "Productivity arc",
                mode = AuraMode.COMMAND_CENTER,
                dimmingLevel = 2,
                layout = WorkspaceLayout.PANORAMIC_ARC,
                accentHex = "#FF3B5C",
            ),
            SpatialRoom(
                id = MEDIA_LOUNGE_ID,
                label = "Media Lounge",
                subtitle = "IMAX home theater",
                mode = AuraMode.IMAX_CINEMA,
                dimmingLevel = 5,
                layout = WorkspaceLayout.CINEMA_HERO,
                accentHex = "#F5B942",
            ),
            SpatialRoom(
                id = GAMING_DEN_ID,
                label = "Gaming Den",
                subtitle = "120Hz cockpit",
                mode = AuraMode.HYPER_GAMING,
                dimmingLevel = 4,
                layout = WorkspaceLayout.GAMING_COCKPIT,
                accentHex = "#22FFB5",
            ),
            SpatialRoom(
                id = DEV_LAB_ID,
                label = "Dev Lab",
                subtitle = "Tiered code wall",
                mode = AuraMode.COMMAND_CENTER,
                dimmingLevel = 2,
                layout = WorkspaceLayout.TIERED_WALL,
                accentHex = "#38BDF8",
            ),
        )
    }
}
