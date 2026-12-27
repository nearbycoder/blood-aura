package com.bloodaura.workspace.productivity

import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.SpatialPose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.atan
import kotlin.math.ceil

// ---------------------------------------------------------------------------
// Constants
// ---------------------------------------------------------------------------

private const val AGENDA_MINUTE_MS: Long = 60_000L

private val AGENDA_CLOCK_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm", Locale.US)

// ---------------------------------------------------------------------------
// Models (prefixed "Agenda*" to avoid collisions with SpatialCalendarHud)
// ---------------------------------------------------------------------------

/** Broad category of an agenda entry, used to drive spatial-mode suggestions. */
@Serializable
enum class AgendaEventKind(val wire: String, val label: String) {
    @SerialName("meeting")
    MEETING("meeting", "Meeting"),

    @SerialName("video_call")
    VIDEO_CALL("video_call", "Video call"),

    @SerialName("deep_work")
    DEEP_WORK("deep_work", "Deep work"),

    @SerialName("personal")
    PERSONAL("personal", "Personal"),

    @SerialName("break")
    BREAK("break", "Break"),

    @SerialName("task")
    TASK("task", "Task"),
    ;

    companion object {
        fun fromWire(raw: String?): AgendaEventKind? {
            val key = raw?.trim()?.lowercase(Locale.US)
                ?.replace('-', '_')
                ?.replace(' ', '_')
                ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase(Locale.US) == key }
        }
    }
}

/**
 * A single scheduled block shown on the peripheral agenda strip.
 *
 * All-day and cancelled entries are retained for the day banner but never
 * count as busy time (they do not create conflicts or block free focus time).
 */
@Serializable
data class AgendaEvent(
    val id: String,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val kind: AgendaEventKind = AgendaEventKind.TASK,
    val location: String = "",
    val isVideoCall: Boolean = kind == AgendaEventKind.VIDEO_CALL,
    val allDay: Boolean = false,
    val canceled: Boolean = false,
) {
    init {
        require(id.isNotBlank()) { "AgendaEvent id must not be blank" }
    }

    val displayTitle: String get() = title.trim().ifEmpty { "Untitled" }

    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)

    val durationMinutes: Int get() = (durationMs / AGENDA_MINUTE_MS).toInt()

    /** True when this entry reserves wall-clock time (timed, active and positive length). */
    val isBusy: Boolean get() = !allDay && !canceled && endMs > startMs

    val isDeepWork: Boolean get() = kind == AgendaEventKind.DEEP_WORK

    val isVideoCallEntry: Boolean get() = isVideoCall || kind == AgendaEventKind.VIDEO_CALL

    val isMeetingLike: Boolean get() =
        isVideoCallEntry || kind == AgendaEventKind.MEETING

    /** True for `startMs <= nowMs < endMs`. */
    fun isActiveAt(nowMs: Long): Boolean = isBusy && nowMs >= startMs && nowMs < endMs

    /** Half-open overlap test: touching `end == start` does not count. */
    fun overlaps(other: AgendaEvent): Boolean =
        isBusy && other.isBusy &&
            maxOf(startMs, other.startMs) < minOf(endMs, other.endMs)

    /** Progress through an active event, in permille (0..1000), else 0. */
    fun progressPermille(nowMs: Long): Int {
        if (!isActiveAt(nowMs)) return 0
        val total = endMs - startMs
        if (total <= 0L) return 0
        val elapsed = (nowMs - startMs).coerceAtLeast(0L)
        return ((elapsed * 1000L) / total).coerceIn(0L, 1000L).toInt()
    }

    /** True when this all-day entry belongs to the local day `[dayStartMs, dayEndMs)`. */
    fun isAllDayOn(dayStartMs: Long, dayEndMs: Long): Boolean {
        if (!allDay || canceled || dayEndMs <= dayStartMs) return false
        return if (endMs > startMs) {
            startMs < dayEndMs && endMs > dayStartMs
        } else {
            startMs >= dayStartMs && startMs < dayEndMs
        }
    }
}

/** Two busy agenda entries whose time ranges overlap. */
@Serializable
data class AgendaConflict(
    val first: AgendaEvent,
    val second: AgendaEvent,
    val overlapStartMs: Long,
    val overlapEndMs: Long,
) {
    val firstEventId: String get() = first.id
    val secondEventId: String get() = second.id
    val overlapMillis: Long get() = (overlapEndMs - overlapStartMs).coerceAtLeast(0L)
    val overlapMinutes: Int get() = (overlapMillis / AGENDA_MINUTE_MS).toInt()

    fun involves(eventId: String): Boolean = first.id == eventId || second.id == eventId
}

/** An uninterrupted free window inside a caller-supplied day range. */
@Serializable
data class AgendaFreeBlock(
    val startMs: Long,
    val endMs: Long,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
    val durationMinutes: Int get() = (durationMs / AGENDA_MINUTE_MS).toInt()

    fun fits(minDurationMinutes: Int): Boolean =
        endMs > startMs && durationMinutes >= minDurationMinutes
}

/** Automatic spatial-mode recommendation derived from the current/next event. */
@Serializable
data class AgendaSpatialSuggestion(
    val eventId: String,
    val eventTitle: String,
    val mode: AuraMode = AuraMode.COMMAND_CENTER,
    val dndEnabled: Boolean = false,
    val dimLevel: Int = 0,
    val activeNow: Boolean = true,
    val startsInMs: Long? = null,
    val reason: String = "",
) {
    val modeWire: String get() = mode.wire
    val isFocusPod: Boolean get() = mode == AuraMode.FOCUS_POD
}

// ---------------------------------------------------------------------------
// Peripheral anchor & optics
// ---------------------------------------------------------------------------

/** Peripheral screen corners that keep the central FOV completely clear. */
@Serializable
enum class AgendaHudAnchor(
    val wire: String,
    val label: String,
    val yawDeg: Float,
    val elevationDeg: Float,
) {
    @SerialName("top_right")
    TOP_RIGHT("top_right", "Top right", 18f, 11f),

    @SerialName("top_left")
    TOP_LEFT("top_left", "Top left", -18f, 11f),
    ;

    companion object {
        fun fromWire(raw: String?): AgendaHudAnchor? {
            val key = raw?.trim()?.lowercase(Locale.US)
                ?.replace('-', '_')
                ?.replace(' ', '_')
                ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase(Locale.US) == key }
        }
    }
}

/**
 * Optics for the floating agenda strip. The strip sits in the upper peripheral
 * band (default top-right) at comfortable reading distance so the central
 * focus corridor (|yaw| < 8 deg, |elevation| < 6 deg) stays obstruction-free.
 */
object AgendaHudOptics {
    const val DISTANCE_METERS: Float = 1.95f
    const val WIDTH_METERS: Float = 0.44f
    const val ASPECT_RATIO: Float = 3.6f
    const val CURVE_DEG: Float = 16f

    const val TOP_RIGHT_YAW_DEG: Float = 18f
    const val TOP_LEFT_YAW_DEG: Float = -18f
    const val ELEVATION_DEG: Float = 11f

    /** Central focus corridor that the strip must never intrude upon. */
    const val CENTER_CLEAR_HALF_YAW_DEG: Float = 8f
    const val CENTER_CLEAR_HALF_ELEVATION_DEG: Float = 6f

    val DEFAULT_ANCHOR: AgendaHudAnchor = AgendaHudAnchor.TOP_RIGHT

    fun pose(anchor: AgendaHudAnchor = DEFAULT_ANCHOR): SpatialPose =
        SpatialPose.fromSpherical(
            yawDeg = anchor.yawDeg,
            elevationDeg = anchor.elevationDeg,
            radiusMeters = DISTANCE_METERS,
            widthMeters = WIDTH_METERS,
            aspectRatio = ASPECT_RATIO,
            curveDeg = CURVE_DEG,
        )

    fun horizontalHalfAngleDeg(pose: SpatialPose = pose(DEFAULT_ANCHOR)): Float {
        val distance = pose.distanceMeters
        if (distance <= 0.001f) return 90f
        return Math.toDegrees(
            atan((pose.effectiveWidthMeters / 2f / distance).toDouble()),
        ).toFloat()
    }

    fun verticalHalfAngleDeg(pose: SpatialPose = pose(DEFAULT_ANCHOR)): Float {
        val distance = pose.distanceMeters
        if (distance <= 0.001f) return 90f
        return Math.toDegrees(
            atan((pose.effectiveHeightMeters / 2f / distance).toDouble()),
        ).toFloat()
    }

    /** True when the panel lies fully outside the central focus corridor. */
    fun isCenterClear(pose: SpatialPose = pose(DEFAULT_ANCHOR)): Boolean {
        if (!pose.isInFront || pose.distanceMeters <= 0.001f) return false
        val yaw = pose.azimuthDeg
        val elevation = pose.elevationDeg
        val halfWidth = horizontalHalfAngleDeg(pose)
        val halfHeight = verticalHalfAngleDeg(pose)
        val left = yaw - halfWidth
        val right = yaw + halfWidth
        val bottom = elevation - halfHeight
        val top = elevation + halfHeight
        val overlapsHorizontally =
            left < CENTER_CLEAR_HALF_YAW_DEG && right > -CENTER_CLEAR_HALF_YAW_DEG
        val overlapsVertically =
            bottom < CENTER_CLEAR_HALF_ELEVATION_DEG && top > -CENTER_CLEAR_HALF_ELEVATION_DEG
        return !(overlapsHorizontally && overlapsVertically)
    }

    /** True when the panel center sits outside the central corridor and in front of the user. */
    fun isPeripheral(pose: SpatialPose = pose(DEFAULT_ANCHOR)): Boolean =
        pose.isInFront &&
            (
                kotlin.math.abs(pose.azimuthDeg) >= CENTER_CLEAR_HALF_YAW_DEG ||
                    kotlin.math.abs(pose.elevationDeg) >= CENTER_CLEAR_HALF_ELEVATION_DEG
                )
}

// ---------------------------------------------------------------------------
// Serializable snapshot
// ---------------------------------------------------------------------------

/** Immutable, serializable view of the floating agenda strip. */
@Serializable
data class AgendaHudSnapshot(
    val generatedAtMs: Long = 0L,
    val anchor: AgendaHudAnchor = AgendaHudAnchor.TOP_RIGHT,
    val pose: SpatialPose = AgendaHudOptics.pose(AgendaHudAnchor.TOP_RIGHT),
    val centerClear: Boolean = true,
    val currentEvent: AgendaEvent? = null,
    val currentEventProgressPermille: Int = 0,
    val nextEvent: AgendaEvent? = null,
    val nextEventStartsInMs: Long? = null,
    val nextEventStartsInMinutes: Int? = null,
    val nextEventCountdownLabel: String = "No upcoming events",
    val stripHeadline: String = "Agenda clear",
    val stripSecondaryLine: String = "",
    val conflicts: List<AgendaConflict> = emptyList(),
    val freeSlots: List<AgendaFreeBlock> = emptyList(),
    val spatialSuggestion: AgendaSpatialSuggestion? = null,
    val allDayEvents: List<AgendaEvent> = emptyList(),
    val allDayBanner: String? = null,
    val events: List<AgendaEvent> = emptyList(),
    val dayStartMs: Long = 0L,
    val dayEndMs: Long = 0L,
) {
    val hasConflicts: Boolean get() = conflicts.isNotEmpty()
    val hasCurrentEvent: Boolean get() = currentEvent != null
    val hasNextEvent: Boolean get() = nextEvent != null
    val countdownBadge: String get() = nextEventCountdownLabel
    val isPeripheralSafe: Boolean get() = centerClear && pose.isInFront
}

/** JSON codec for [AgendaHudSnapshot] (durable HUD state / diagnostics). */
object AgendaHudCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
        isLenient = true
        coerceInputValues = true
    }

    val prettyJson: Json = Json(from = json) {
        prettyPrint = true
    }

    fun encode(snapshot: AgendaHudSnapshot, prettyPrint: Boolean = false): String =
        (if (prettyPrint) prettyJson else json).encodeToString(snapshot)

    fun decode(raw: String): AgendaHudSnapshot = json.decodeFromString(raw)
}

// ---------------------------------------------------------------------------
// Adapter from the existing ICS calendar model
// ---------------------------------------------------------------------------

/**
 * Bridges an RFC 5545 [CalendarEvent] (parsed by [IcsCalendarParser]) into a
 * serializable [AgendaEvent]. Meeting links map to `VIDEO_CALL`.
 */
fun CalendarEvent.toAgendaEvent(
    kind: AgendaEventKind = if (meetingLink != null) {
        AgendaEventKind.VIDEO_CALL
    } else {
        AgendaEventKind.MEETING
    },
): AgendaEvent = AgendaEvent(
    id = uid,
    title = summary,
    startMs = startMillis,
    endMs = endMillis,
    kind = kind,
    location = location,
    isVideoCall = meetingLink != null || kind == AgendaEventKind.VIDEO_CALL,
    allDay = allDay,
    canceled = isCancelled,
)

// ---------------------------------------------------------------------------
// Spatial Calendar Agenda HUD controller
// ---------------------------------------------------------------------------

/**
 * Peripheral-safe floating agenda strip controller.
 *
 * Tracks scheduled [AgendaEvent]s and exposes an observable [AgendaHudSnapshot]
 * with:
 *  - the current event and progress,
 *  - the next-up countdown,
 *  - overlap / conflict detection ([detectConflicts]),
 *  - free-block finding ([findFreeSlots]),
 *  - automatic spatial-mode suggestions (focus pod for deep work, DND during
 *    meetings, dim level 2 for video calls),
 *  - top-right peripheral anchor optics that keep the central FOV clear.
 */
class SpatialCalendarAgendaHud(
    initialEvents: List<AgendaEvent> = emptyList(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val anchor: AgendaHudAnchor = AgendaHudOptics.DEFAULT_ANCHOR,
    minFreeBlockMinutes: Int = DEFAULT_MIN_FREE_BLOCK_MINUTES,
    suggestionLeadMinutes: Int = DEFAULT_SUGGESTION_LEAD_MINUTES,
) {
    private val lock = Any()
    private val freeBlockThresholdMinutes: Int = minFreeBlockMinutes.coerceAtLeast(0)
    private val suggestionLeadMs: Long =
        suggestionLeadMinutes.coerceAtLeast(0).toLong() * AGENDA_MINUTE_MS
    private var storedEvents: List<AgendaEvent> = emptyList()

    private val _snapshot = MutableStateFlow(AgendaHudSnapshot())

    /** Latest computed snapshot; updates on every mutation or [refresh]. */
    val snapshotFlow: StateFlow<AgendaHudSnapshot> = _snapshot.asStateFlow()

    val currentSnapshot: AgendaHudSnapshot get() = _snapshot.value

    /** Current event list, de-duplicated by id and sorted chronologically. */
    val events: List<AgendaEvent>
        get() = synchronized(lock) { storedEvents }

    init {
        storedEvents = normalizeEvents(initialEvents)
        snapshot()
    }

    /** Replaces all events, recomputes the snapshot at [clock] and returns it. */
    fun setEvents(newEvents: List<AgendaEvent>): AgendaHudSnapshot = synchronized(lock) {
        storedEvents = normalizeEvents(newEvents)
        snapshotLocked(clock(), anchor)
    }

    /** Adds or replaces an event by [AgendaEvent.id] and refreshes the snapshot. */
    fun upsertEvent(event: AgendaEvent): AgendaHudSnapshot = synchronized(lock) {
        val merged = storedEvents.filterNot { it.id == event.id } + event
        storedEvents = normalizeEvents(merged)
        snapshotLocked(clock(), anchor)
    }

    /** Removes every event with [eventId]. Returns true when something was removed. */
    fun removeEvent(eventId: String): Boolean = synchronized(lock) {
        val remaining = storedEvents.filterNot { it.id == eventId }
        if (remaining.size == storedEvents.size) return false
        storedEvents = normalizeEvents(remaining)
        snapshotLocked(clock(), anchor)
        true
    }

    /** Clears the agenda and refreshes the snapshot. */
    fun clear(): AgendaHudSnapshot = synchronized(lock) {
        storedEvents = emptyList()
        snapshotLocked(clock(), anchor)
    }

    /** Recomputes the snapshot at [nowMs] (defaults to the injected clock). */
    fun refresh(
        nowMs: Long = clock(),
        anchor: AgendaHudAnchor = this.anchor,
    ): AgendaHudSnapshot = snapshot(nowMs, anchor)

    /** Builds the full immutable HUD snapshot and publishes it to [snapshotFlow]. */
    fun snapshot(
        nowMs: Long = clock(),
        anchor: AgendaHudAnchor = this.anchor,
    ): AgendaHudSnapshot = synchronized(lock) {
        snapshotLocked(nowMs, anchor)
    }

    /** Active timed event at [nowMs], preferring the earliest ending when overlapping. */
    fun currentEvent(nowMs: Long = clock()): AgendaEvent? = synchronized(lock) {
        activeEventAt(storedEvents, nowMs)
    }

    /** Next timed event starting strictly after [nowMs]. */
    fun nextEvent(nowMs: Long = clock()): AgendaEvent? = synchronized(lock) {
        nextEventAfter(storedEvents, nowMs)
    }

    /** All pairwise overlaps among busy timed events. */
    fun detectConflicts(): List<AgendaConflict> = synchronized(lock) {
        detectConflictsIn(storedEvents)
    }

    /**
     * Finds uninterrupted free blocks within `[dayStartMs, dayEndMs)` whose
     * duration is at least [minDurationMinutes] (defaults to the HUD setting).
     * All-day, cancelled and zero-length events never block time.
     */
    fun findFreeSlots(
        dayStartMs: Long,
        dayEndMs: Long,
        minDurationMinutes: Int = freeBlockThresholdMinutes,
    ): List<AgendaFreeBlock> = synchronized(lock) {
        findFreeSlotsIn(storedEvents, dayStartMs, dayEndMs, minDurationMinutes)
    }

    /**
     * Automatically suggests a spatial mode for [nowMs] from the active event
     * (highest priority) or the earliest event starting within the lead window:
     *  - deep work  -> `focus_pod`, DND on, dim level 3,
     *  - meeting    -> `command_center`, DND on, dim level 1,
     *  - video call -> `command_center`, DND on, dim level 2.
     * Returns null when nothing actionable is active or imminent.
     */
    fun suggestSpatialMode(nowMs: Long = clock()): AgendaSpatialSuggestion? =
        synchronized(lock) {
            suggestFor(storedEvents, nowMs, suggestionLeadMs)
        }

    private fun snapshotLocked(
        nowMs: Long,
        anchor: AgendaHudAnchor,
    ): AgendaHudSnapshot {
        val currentSorted = storedEvents
        val current = activeEventAt(currentSorted, nowMs)
        val next = nextEventAfter(currentSorted, nowMs)
        val conflicts = detectConflictsIn(currentSorted)

        val date = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val dayStartMs = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val dayEndMs = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()

        val allDayEvents = currentSorted.filter { it.isAllDayOn(dayStartMs, dayEndMs) }
        val allDayBanner = allDayEvents.takeIf { it.isNotEmpty() }?.joinToString(
            separator = " · ",
            prefix = "All day: ",
        ) { it.displayTitle }

        // Remaining free time today, starting from now.
        val freeSlots = findFreeSlotsIn(
            events = currentSorted,
            dayStartMs = maxOf(dayStartMs, nowMs),
            dayEndMs = dayEndMs,
            minDurationMinutes = freeBlockThresholdMinutes,
        )

        val suggestion = suggestFor(currentSorted, nowMs, suggestionLeadMs)
        val nextStartsInMs = next?.let { (it.startMs - nowMs).coerceAtLeast(0L) }
        val nextStartsInMinutes = nextStartsInMs?.let { ceil(it / 60_000.0).toInt() }
        val nextCountdownLabel = when {
            next == null -> "No upcoming events"
            else -> "${next.displayTitle} in ${formatAgendaCountdown(nextStartsInMs ?: 0L)}"
        }

        val headline = when {
            current != null ->
                "Now · ${current.displayTitle} · until " +
                    formatAgendaClock(current.endMs, zoneId, dayEndMs)
            next != null ->
                "Next · ${next.displayTitle} · ${formatAgendaClock(next.startMs, zoneId)} · " +
                    "in ${formatAgendaCountdown(nextStartsInMs ?: 0L)}"
            else -> "Agenda clear"
        }

        val secondary = when {
            conflicts.isNotEmpty() -> {
                val firstConflict = conflicts.first()
                val prefix = if (conflicts.size == 1) "Conflict" else "${conflicts.size} conflicts"
                "$prefix · ${firstConflict.first.displayTitle} × ${firstConflict.second.displayTitle}"
            }
            allDayBanner != null -> allDayBanner
            current != null && next != null ->
                "Next · ${next.displayTitle} · ${formatAgendaClock(next.startMs, zoneId)} · " +
                    "in ${formatAgendaCountdown(nextStartsInMs ?: 0L)}"
            current == null && next == null && freeSlots.isNotEmpty() ->
                "Free now · until " +
                    formatAgendaClock(freeSlots.first().endMs, zoneId, dayEndMs)
            else -> ""
        }

        val pose = AgendaHudOptics.pose(anchor)
        val result = AgendaHudSnapshot(
            generatedAtMs = nowMs,
            anchor = anchor,
            pose = pose,
            centerClear = AgendaHudOptics.isCenterClear(pose),
            currentEvent = current,
            currentEventProgressPermille = current?.progressPermille(nowMs) ?: 0,
            nextEvent = next,
            nextEventStartsInMs = nextStartsInMs,
            nextEventStartsInMinutes = nextStartsInMinutes,
            nextEventCountdownLabel = nextCountdownLabel,
            stripHeadline = headline,
            stripSecondaryLine = secondary,
            conflicts = conflicts,
            freeSlots = freeSlots,
            spatialSuggestion = suggestion,
            allDayEvents = allDayEvents,
            allDayBanner = allDayBanner,
            events = currentSorted,
            dayStartMs = dayStartMs,
            dayEndMs = dayEndMs,
        )
        _snapshot.value = result
        return result
    }

    companion object {
        const val DEFAULT_MIN_FREE_BLOCK_MINUTES: Int = 15
        const val DEFAULT_SUGGESTION_LEAD_MINUTES: Int = 10
        const val VIDEO_CALL_DIM_LEVEL: Int = 2
        const val MEETING_DIM_LEVEL: Int = 1

        private val EVENT_ORDER: Comparator<AgendaEvent> =
            compareBy<AgendaEvent>({ it.startMs }, { it.endMs }, { it.id })

        private val NEXT_EVENT_ORDER: Comparator<AgendaEvent> =
            compareBy<AgendaEvent>({ it.startMs }, { it.endMs }, { it.id })

        private val ACTIVE_EVENT_ORDER: Comparator<AgendaEvent> =
            compareBy<AgendaEvent>({ it.endMs }, { it.startMs }, { it.id })

        /** Pure conflict detector; ignores all-day, cancelled and zero-length entries. */
        fun detectConflicts(events: List<AgendaEvent>): List<AgendaConflict> =
            detectConflictsIn(events)

        /** Pure free-block finder within an arbitrary day window. */
        fun findFreeSlots(
            events: List<AgendaEvent>,
            dayStartMs: Long,
            dayEndMs: Long,
            minDurationMinutes: Int = DEFAULT_MIN_FREE_BLOCK_MINUTES,
        ): List<AgendaFreeBlock> =
            findFreeSlotsIn(events, dayStartMs, dayEndMs, minDurationMinutes)

        /** Builds a HUD from existing ICS [CalendarEvent]s via [toAgendaEvent]. */
        fun fromCalendarEvents(
            events: List<CalendarEvent>,
            clock: () -> Long = { System.currentTimeMillis() },
            zoneId: ZoneId = ZoneId.systemDefault(),
            anchor: AgendaHudAnchor = AgendaHudOptics.DEFAULT_ANCHOR,
            minFreeBlockMinutes: Int = DEFAULT_MIN_FREE_BLOCK_MINUTES,
            suggestionLeadMinutes: Int = DEFAULT_SUGGESTION_LEAD_MINUTES,
        ): SpatialCalendarAgendaHud = SpatialCalendarAgendaHud(
            initialEvents = events.map { it.toAgendaEvent() },
            clock = clock,
            zoneId = zoneId,
            anchor = anchor,
            minFreeBlockMinutes = minFreeBlockMinutes,
            suggestionLeadMinutes = suggestionLeadMinutes,
        )

        private fun normalizeEvents(events: List<AgendaEvent>): List<AgendaEvent> {
            val byId = LinkedHashMap<String, AgendaEvent>(events.size)
            for (event in events) byId[event.id] = event
            return byId.values.sortedWith(EVENT_ORDER)
        }

        private fun activeEventAt(events: List<AgendaEvent>, nowMs: Long): AgendaEvent? =
            events.asSequence()
                .filter { it.isActiveAt(nowMs) }
                .minWithOrNull(ACTIVE_EVENT_ORDER)

        private fun nextEventAfter(events: List<AgendaEvent>, nowMs: Long): AgendaEvent? =
            events.asSequence()
                .filter { it.isBusy && it.startMs > nowMs }
                .minWithOrNull(NEXT_EVENT_ORDER)

        private fun detectConflictsIn(events: List<AgendaEvent>): List<AgendaConflict> {
            val busy = events.filter { it.isBusy }.sortedWith(EVENT_ORDER)
            val conflicts = mutableListOf<AgendaConflict>()
            for (i in busy.indices) {
                val first = busy[i]
                for (j in i + 1 until busy.size) {
                    val second = busy[j]
                    if (second.startMs >= first.endMs) break
                    val overlapStart = maxOf(first.startMs, second.startMs)
                    val overlapEnd = minOf(first.endMs, second.endMs)
                    if (overlapStart < overlapEnd) {
                        conflicts += AgendaConflict(
                            first = first,
                            second = second,
                            overlapStartMs = overlapStart,
                            overlapEndMs = overlapEnd,
                        )
                    }
                }
            }
            return conflicts.sortedWith(
                compareBy<AgendaConflict> { it.overlapStartMs }
                    .thenBy { it.first.id }
                    .thenBy { it.second.id },
            )
        }

        private fun findFreeSlotsIn(
            events: List<AgendaEvent>,
            dayStartMs: Long,
            dayEndMs: Long,
            minDurationMinutes: Int,
        ): List<AgendaFreeBlock> {
            if (dayEndMs <= dayStartMs) return emptyList()
            val minDurationMs =
                minDurationMinutes.coerceAtLeast(0).toLong() * AGENDA_MINUTE_MS
            val intervals = events.asSequence()
                .filter { it.isBusy && it.endMs > dayStartMs && it.startMs < dayEndMs }
                .map { event ->
                    maxOf(event.startMs, dayStartMs) to minOf(event.endMs, dayEndMs)
                }
                .filter { (start, end) -> end > start }
                .sortedWith(compareBy({ it.first }, { it.second }))
                .toList()

            val merged = mutableListOf<Pair<Long, Long>>()
            for (interval in intervals) {
                val last = merged.lastOrNull()
                if (last == null || interval.first > last.second) {
                    merged += interval
                } else if (interval.second > last.second) {
                    merged[merged.lastIndex] = last.first to interval.second
                }
            }

            val freeBlocks = mutableListOf<AgendaFreeBlock>()
            var cursor = dayStartMs
            for ((busyStart, busyEnd) in merged) {
                if (busyStart > cursor) {
                    val gapEnd = minOf(busyStart, dayEndMs)
                    if (gapEnd > cursor && gapEnd - cursor >= minDurationMs) {
                        freeBlocks += AgendaFreeBlock(startMs = cursor, endMs = gapEnd)
                    }
                }
                if (busyEnd > cursor) cursor = busyEnd
                if (cursor >= dayEndMs) break
            }
            if (cursor < dayEndMs && dayEndMs - cursor >= minDurationMs) {
                freeBlocks += AgendaFreeBlock(startMs = cursor, endMs = dayEndMs)
            }
            return freeBlocks
        }

        private fun isActionable(event: AgendaEvent): Boolean =
            event.isVideoCallEntry ||
                event.kind == AgendaEventKind.MEETING ||
                event.kind == AgendaEventKind.DEEP_WORK

        private fun suggestionPriority(event: AgendaEvent): Int = when {
            event.isVideoCallEntry -> 0
            event.kind == AgendaEventKind.MEETING -> 1
            event.kind == AgendaEventKind.DEEP_WORK -> 2
            else -> 3
        }

        private fun suggestFor(
            events: List<AgendaEvent>,
            nowMs: Long,
            suggestionLeadMs: Long,
        ): AgendaSpatialSuggestion? {
            val busy = events.filter { it.isBusy && isActionable(it) }

            val active = busy
                .filter { it.isActiveAt(nowMs) }
                .sortedWith(
                    compareBy<AgendaEvent> { suggestionPriority(it) }
                        .thenBy { it.endMs }
                        .thenBy { it.startMs }
                        .thenBy { it.id },
                )
                .firstOrNull()
            if (active != null) {
                return buildSuggestion(active, activeNow = true, nowMs = nowMs)
            }

            if (suggestionLeadMs <= 0L) return null
            val upcoming = busy
                .filter { event ->
                    event.startMs > nowMs && event.startMs - nowMs <= suggestionLeadMs
                }
                .sortedWith(
                    compareBy<AgendaEvent> { it.startMs }
                        .thenBy { suggestionPriority(it) }
                        .thenBy { it.endMs }
                        .thenBy { it.id },
                )
                .firstOrNull() ?: return null
            return buildSuggestion(upcoming, activeNow = false, nowMs = nowMs)
        }

        private fun buildSuggestion(
            event: AgendaEvent,
            activeNow: Boolean,
            nowMs: Long,
        ): AgendaSpatialSuggestion {
            val startsInMs = if (activeNow) {
                null
            } else {
                (event.startMs - nowMs).coerceAtLeast(0L)
            }
            val title = event.displayTitle
            val whenText = if (activeNow) {
                "in progress"
            } else {
                "starts in ${formatAgendaCountdown(startsInMs ?: 0L)}"
            }

            return when {
                event.isVideoCallEntry -> AgendaSpatialSuggestion(
                    eventId = event.id,
                    eventTitle = title,
                    mode = AuraMode.COMMAND_CENTER,
                    dndEnabled = true,
                    dimLevel = VIDEO_CALL_DIM_LEVEL,
                    activeNow = activeNow,
                    startsInMs = startsInMs,
                    reason = "Video call \"$title\" $whenText — dim level " +
                        "$VIDEO_CALL_DIM_LEVEL with DND",
                )
                event.kind == AgendaEventKind.DEEP_WORK -> AgendaSpatialSuggestion(
                    eventId = event.id,
                    eventTitle = title,
                    mode = AuraMode.FOCUS_POD,
                    dndEnabled = true,
                    dimLevel = AuraMode.FOCUS_POD.defaultDimming,
                    activeNow = activeNow,
                    startsInMs = startsInMs,
                    reason = "Deep work \"$title\" $whenText — focus_pod with DND",
                )
                else -> AgendaSpatialSuggestion(
                    eventId = event.id,
                    eventTitle = title,
                    mode = AuraMode.COMMAND_CENTER,
                    dndEnabled = true,
                    dimLevel = MEETING_DIM_LEVEL,
                    activeNow = activeNow,
                    startsInMs = startsInMs,
                    reason = "Meeting \"$title\" $whenText — DND on",
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Formatting helpers (file-private to avoid package symbol collisions)
// ---------------------------------------------------------------------------

private fun formatAgendaClock(
    epochMillis: Long,
    zoneId: ZoneId,
    dayEndMs: Long? = null,
): String {
    if (dayEndMs != null && epochMillis == dayEndMs) return "24:00"
    return Instant.ofEpochMilli(epochMillis).atZone(zoneId).format(AGENDA_CLOCK_FORMATTER)
}

private fun formatAgendaCountdown(remainingMillis: Long): String {
    if (remainingMillis <= 0L) return "now"
    if (remainingMillis < AGENDA_MINUTE_MS) return "<1 min"
    val totalMinutes = ceil(remainingMillis / 60_000.0).toLong()
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
        hours > 0L -> "${hours}h"
        else -> "${minutes} min"
    }
}
