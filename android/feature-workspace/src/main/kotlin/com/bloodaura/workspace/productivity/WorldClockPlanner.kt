package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

// ---------------------------------------------------------------------------
// Constants
// ---------------------------------------------------------------------------

const val MINUTES_PER_DAY: Int = 24 * 60

/** The overlap solver scans the full day at 30-minute resolution (48 slots). */
const val OVERLAP_SLOT_MINUTES: Int = 30

const val OVERLAP_SLOTS_PER_DAY: Int = MINUTES_PER_DAY / OVERLAP_SLOT_MINUTES

/** Hours before/after a city's work window treated as AMBER stretch time. */
const val WORK_STRETCH_HOURS: Int = 2

const val WORK_STRETCH_MINUTES: Int = WORK_STRETCH_HOURS * 60

/** Scrubber range: +/- 7 days from the live clock. */
const val MAX_SCRUB_OFFSET_MINUTES: Int = 7 * 24 * 60

const val DEFAULT_MAX_OVERLAP_WINDOWS: Int = 12

// ---------------------------------------------------------------------------
// Models
// ---------------------------------------------------------------------------

/** Day/night phase of a city's local hour, used for additive-optics icon tint. */
@Serializable
enum class SolarPhase(
    val wire: String,
    val label: String,
    val additiveGlowArgb: Long,
    val iconName: String,
) {
    @SerialName("dawn")
    DAWN("dawn", "Dawn", 0xFFFFA36CL, "sunrise"),

    @SerialName("day")
    DAY("day", "Day", 0xFFFFD66BL, "sun"),

    @SerialName("dusk")
    DUSK("dusk", "Dusk", 0xFFFF7A8AL, "sunset"),

    @SerialName("night")
    NIGHT("night", "Night", 0xFF7C8CFFL, "moon"),
    ;

    companion object {
        fun fromWire(raw: String?): SolarPhase? {
            val key = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/** Availability of one team member at a candidate meeting time. */
@Serializable
enum class WorkHourStatus(
    val wire: String,
    val label: String,
    val accentArgb: Long,
    val rank: Int,
) {
    @SerialName("green_all_working")
    GREEN_ALL_WORKING("green_all_working", "All working", 0xFF4ADE80L, 0),

    @SerialName("amber_stretch_hours")
    AMBER_STRETCH_HOURS("amber_stretch_hours", "Stretch hours", 0xFFFBBF24L, 1),

    @SerialName("red_off_hours")
    RED_OFF_HOURS("red_off_hours", "Off hours", 0xFFF87171L, 2),
    ;

    val isWorking: Boolean get() = this == GREEN_ALL_WORKING

    val isAvailable: Boolean get() = this != RED_OFF_HOURS

    companion object {
        fun fromWire(raw: String?): WorkHourStatus? {
            val key = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/**
 * One city on the floating spatial world clock.
 *
 * [zoneId] is an IANA / `java.time.ZoneId` regional identifier such as
 * `"America/Chicago"` or `"Asia/Tokyo"`.
 * Conversion is always DST-aware via [ZoneId].
 */
@Serializable
data class WorldClockCity(
    val id: String,
    val label: String,
    val zoneId: String,
    val workStartHour: Int = 9,
    val workEndHour: Int = 18,
    val pinnedToHud: Boolean = false,
) {
    init {
        require(id.isNotBlank()) { "WorldClockCity id must not be blank" }
        require(workStartHour in 0..23) { "workStartHour must be in 0..23" }
        require(workEndHour in 0..24) { "workEndHour must be in 0..24" }
    }

    fun resolvedZone(): ZoneId = resolveZoneId(zoneId)
}

/** Twelve built-in global hubs covering the major engineering time zones. */
object BuiltInWorldClockCities {
    const val SAN_FRANCISCO_ID = "san_francisco"
    const val NEW_YORK_ID = "new_york"
    const val AUSTIN_ID = "austin"
    const val LONDON_ID = "london"
    const val BERLIN_ID = "berlin"
    const val ZURICH_ID = "zurich"
    const val DUBAI_ID = "dubai"
    const val BENGALURU_ID = "bengaluru"
    const val SINGAPORE_ID = "singapore"
    const val TOKYO_ID = "tokyo"
    const val SEOUL_ID = "seoul"
    const val SYDNEY_ID = "sydney"

    const val DEFAULT_REFERENCE_CITY_ID: String = AUSTIN_ID

    val ALL: List<WorldClockCity> = listOf(
        WorldClockCity(
            id = SAN_FRANCISCO_ID,
            label = "San Francisco",
            zoneId = "America/Los_Angeles",
            pinnedToHud = true,
        ),
        WorldClockCity(
            id = NEW_YORK_ID,
            label = "New York",
            zoneId = "America/New_York",
        ),
        WorldClockCity(
            id = AUSTIN_ID,
            label = "Austin",
            zoneId = "America/Chicago",
            pinnedToHud = true,
        ),
        WorldClockCity(
            id = LONDON_ID,
            label = "London",
            zoneId = "Europe/London",
            pinnedToHud = true,
        ),
        WorldClockCity(
            id = BERLIN_ID,
            label = "Berlin",
            zoneId = "Europe/Berlin",
        ),
        WorldClockCity(
            id = ZURICH_ID,
            label = "Zurich",
            zoneId = "Europe/Zurich",
        ),
        WorldClockCity(
            id = DUBAI_ID,
            label = "Dubai",
            zoneId = "Asia/Dubai",
        ),
        WorldClockCity(
            id = BENGALURU_ID,
            label = "Bengaluru",
            zoneId = "Asia/Kolkata",
        ),
        WorldClockCity(
            id = SINGAPORE_ID,
            label = "Singapore",
            zoneId = "Asia/Singapore",
        ),
        WorldClockCity(
            id = TOKYO_ID,
            label = "Tokyo",
            zoneId = "Asia/Tokyo",
            pinnedToHud = true,
        ),
        WorldClockCity(
            id = SEOUL_ID,
            label = "Seoul",
            zoneId = "Asia/Seoul",
        ),
        WorldClockCity(
            id = SYDNEY_ID,
            label = "Sydney",
            zoneId = "Australia/Sydney",
        ),
    )

    val DEFAULT_TEAM_CITY_IDS: List<String> = listOf(
        SAN_FRANCISCO_ID,
        AUSTIN_ID,
        NEW_YORK_ID,
        LONDON_ID,
    )

    val DEFAULT_PINNED_HUD_IDS: List<String> = ALL.filter { it.pinnedToHud }.map { it.id }

    fun byId(cityId: String): WorldClockCity? = ALL.firstOrNull { it.id == cityId }

    fun isValidZoneId(zoneId: String): Boolean = runCatching { ZoneId.of(zoneId) }.isSuccess
}

/** Local-time snapshot of a single city at the effective (scrubbed) instant. */
@Serializable
data class CityClockSnapshot(
    val cityId: String,
    val label: String,
    val zoneId: String,
    val epochMillis: Long,
    val localDateIso: String,
    val dayOfWeek: String,
    val localHour: Int,
    val localMinute: Int,
    val formattedTime12h: String,
    val formattedTime24h: String,
    val utcOffsetMinutes: Int,
    val utcOffsetLabel: String,
    val dayRollover: Int,
    val dayRolloverBadge: String,
    val solarPhase: SolarPhase,
    val workStatus: WorkHourStatus,
    val isPinnedToHud: Boolean,
    val offsetDeltaMinutesVsReference: Int,
    val isReference: Boolean,
)

/** Per-city availability inside one 30-minute candidate meeting slot. */
@Serializable
data class OverlapSlotCity(
    val cityId: String,
    val label: String,
    val localDateIso: String,
    val localTime12h: String,
    val localTime24h: String,
    val dayOfWeek: String,
    val dayRollover: Int,
    val dayRolloverBadge: String,
    val utcOffsetLabel: String,
    val workStatus: WorkHourStatus,
    val solarPhase: SolarPhase,
)

/** One 30-minute candidate meeting slot within the target UTC day. */
@Serializable
data class OverlapSlot(
    val slotIndex: Int,
    val startEpochMillis: Long,
    val endEpochMillis: Long,
    val utcMinuteOfDay: Int,
    val tier: WorkHourStatus,
    val workingCount: Int,
    val stretchCount: Int,
    val offCount: Int,
    val totalCities: Int,
    val score: Int,
    val cities: List<OverlapSlotCity>,
)

/** A merged contiguous window of equally-ranked candidate meeting slots. */
@Serializable
data class GoldenOverlapWindow(
    val tier: WorkHourStatus,
    val startEpochMillis: Long,
    val endEpochMillis: Long,
    val durationMinutes: Int,
    val startUtcMinuteOfDay: Int,
    val endUtcMinuteOfDay: Int,
    val workingCount: Int,
    val stretchCount: Int,
    val offCount: Int,
    val totalCities: Int,
    val score: Int,
    val cityTimes: List<OverlapSlotCity>,
    val slotCount: Int,
    val summaryLabel: String,
)

/** Complete serializable snapshot exposed through [WorldClockPlannerEngine.state]. */
@Serializable
data class WorldClockState(
    val cities: List<WorldClockCity> = BuiltInWorldClockCities.ALL,
    val teamCityIds: List<String> = BuiltInWorldClockCities.DEFAULT_TEAM_CITY_IDS,
    val referenceCityId: String = BuiltInWorldClockCities.DEFAULT_REFERENCE_CITY_ID,
    val baseEpochMillis: Long = 0L,
    val scrubOffsetMinutes: Int = 0,
    val effectiveEpochMillis: Long = 0L,
    val planningDateIso: String = "",
    val clockSnapshots: List<CityClockSnapshot> = emptyList(),
    val overlapWindows: List<GoldenOverlapWindow> = emptyList(),
    val voiceAnswer: String = "",
) {
    val teamCities: List<WorldClockCity>
        get() = teamCityIds.mapNotNull { id -> cities.firstOrNull { it.id == id } }

    val pinnedClocks: List<CityClockSnapshot>
        get() = clockSnapshots.filter { it.isPinnedToHud }

    val referenceCity: WorldClockCity?
        get() = cities.firstOrNull { it.id == referenceCityId }

    val bestOverlapWindow: GoldenOverlapWindow?
        get() = overlapWindows.firstOrNull()

    val planningDate: LocalDate?
        get() = runCatching { LocalDate.parse(planningDateIso) }.getOrNull()

    fun city(cityId: String): WorldClockCity? = cities.firstOrNull { it.id == cityId }

    fun snapshot(cityId: String): CityClockSnapshot? = clockSnapshots.firstOrNull { it.cityId == cityId }

    fun isPinned(cityId: String): Boolean = city(cityId)?.pinnedToHud == true
}

// ---------------------------------------------------------------------------
// Pure time helpers
// ---------------------------------------------------------------------------

private fun floorModInt(value: Int, modulus: Int): Int = ((value % modulus) + modulus) % modulus

private fun resolveZoneId(zoneId: String): ZoneId =
    runCatching { ZoneId.of(zoneId) }.getOrElse { ZoneOffset.UTC }

/**
 * Classifies a local wall-clock hour into one of four solar terminator phases:
 * DAWN 05:00-06:59, DAY 07:00-17:59, DUSK 18:00-19:59, NIGHT otherwise.
 */
fun classifySolarPhase(localHour: Int): SolarPhase {
    val hour = floorModInt(localHour, 24)
    return when {
        hour in 5..6 -> SolarPhase.DAWN
        hour in 7..17 -> SolarPhase.DAY
        hour in 18..19 -> SolarPhase.DUSK
        else -> SolarPhase.NIGHT
    }
}

/**
 * Classifies a local minute-of-day against a city's working window.
 *
 * Working hours are `[workStartHour, workEndHour)` (24:00 is accepted as an
 * end hour and wrap-around windows such as 22:00-06:00 are supported).
 * Up to [WORK_STRETCH_HOURS] on either side of the window is AMBER.
 */
fun classifyWorkStatus(
    localMinuteOfDay: Int,
    workStartHour: Int,
    workEndHour: Int,
    stretchMinutes: Int = WORK_STRETCH_MINUTES,
): WorkHourStatus {
    val minute = floorModInt(localMinuteOfDay, MINUTES_PER_DAY)
    val start = floorModInt(workStartHour * 60, MINUTES_PER_DAY)
    val end = if (workEndHour == 24) 0 else floorModInt(workEndHour * 60, MINUTES_PER_DAY)
    val workDuration = if (start == end) MINUTES_PER_DAY else floorModInt(end - start, MINUTES_PER_DAY)
    val offsetInside = floorModInt(minute - start, MINUTES_PER_DAY)
    if (workDuration >= MINUTES_PER_DAY || offsetInside < workDuration) {
        return WorkHourStatus.GREEN_ALL_WORKING
    }
    if (stretchMinutes <= 0) return WorkHourStatus.RED_OFF_HOURS
    val sinceEnd = offsetInside - workDuration
    val untilStart = MINUTES_PER_DAY - offsetInside
    return if (sinceEnd < stretchMinutes || untilStart < stretchMinutes) {
        WorkHourStatus.AMBER_STRETCH_HOURS
    } else {
        WorkHourStatus.RED_OFF_HOURS
    }
}

fun formatLocalTime12h(hour: Int, minute: Int): String {
    val h = floorModInt(hour, 24)
    val m = floorModInt(minute, 60)
    val suffix = if (h < 12) "AM" else "PM"
    val displayHour = if (h % 12 == 0) 12 else h % 12
    return "$displayHour:${m.toString().padStart(2, '0')} $suffix"
}

fun formatLocalTime24h(hour: Int, minute: Int): String {
    val h = floorModInt(hour, 24)
    val m = floorModInt(minute, 60)
    return "${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}"
}

fun formatUtcOffset(offsetMinutes: Int): String {
    val sign = if (offsetMinutes < 0) "-" else "+"
    val absolute = abs(offsetMinutes)
    val hours = absolute / 60
    val minutes = absolute % 60
    return "UTC$sign${hours.toString().padStart(2, '0')}:${minutes.toString().padStart(2, '0')}"
}

fun formatDayRolloverBadge(dayRollover: Int): String = when {
    dayRollover > 0 -> "+${dayRollover}d"
    dayRollover < 0 -> "${dayRollover}d"
    else -> ""
}

fun formatMinuteOfDayUtc(minuteOfDay: Int): String {
    val clamped = when {
        minuteOfDay >= MINUTES_PER_DAY -> MINUTES_PER_DAY
        minuteOfDay < 0 -> 0
        else -> minuteOfDay
    }
    val hours = clamped / 60
    val minutes = clamped % 60
    return "${hours.toString().padStart(2, '0')}:${minutes.toString().padStart(2, '0')}"
}

/** Builds a DST-aware local snapshot for [city] at [instant]. */
fun buildCityClockSnapshot(
    city: WorldClockCity,
    instant: Instant,
    referenceCity: WorldClockCity? = null,
): CityClockSnapshot {
    val zoned = instant.atZone(city.resolvedZone())
    val referenceZoned = referenceCity?.let { reference -> instant.atZone(reference.resolvedZone()) }
    val referenceDate = referenceZoned?.toLocalDate()
        ?: instant.atZone(ZoneOffset.UTC).toLocalDate()
    val localDate = zoned.toLocalDate()
    val dayRollover = (localDate.toEpochDay() - referenceDate.toEpochDay()).toInt()
    val localHour = zoned.hour
    val localMinute = zoned.minute
    val offsetMinutes = zoned.offset.totalSeconds / 60
    val referenceOffsetMinutes = if (referenceZoned != null) {
        referenceZoned.offset.totalSeconds / 60
    } else {
        0
    }
    val minuteOfDay = localHour * 60 + localMinute
    return CityClockSnapshot(
        cityId = city.id,
        label = city.label,
        zoneId = city.zoneId,
        epochMillis = instant.toEpochMilli(),
        localDateIso = localDate.toString(),
        dayOfWeek = localDate.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.US),
        localHour = localHour,
        localMinute = localMinute,
        formattedTime12h = formatLocalTime12h(localHour, localMinute),
        formattedTime24h = formatLocalTime24h(localHour, localMinute),
        utcOffsetMinutes = offsetMinutes,
        utcOffsetLabel = formatUtcOffset(offsetMinutes),
        dayRollover = dayRollover,
        dayRolloverBadge = formatDayRolloverBadge(dayRollover),
        solarPhase = classifySolarPhase(localHour),
        workStatus = classifyWorkStatus(minuteOfDay, city.workStartHour, city.workEndHour),
        isPinnedToHud = city.pinnedToHud,
        offsetDeltaMinutesVsReference = if (referenceCity == null) 0 else offsetMinutes - referenceOffsetMinutes,
        isReference = referenceCity != null && referenceCity.id == city.id,
    )
}

private fun buildOverlapSlotCity(
    city: WorldClockCity,
    instant: Instant,
    referenceCity: WorldClockCity,
): OverlapSlotCity {
    val snapshot = buildCityClockSnapshot(city, instant, referenceCity)
    return OverlapSlotCity(
        cityId = snapshot.cityId,
        label = snapshot.label,
        localDateIso = snapshot.localDateIso,
        localTime12h = snapshot.formattedTime12h,
        localTime24h = snapshot.formattedTime24h,
        dayOfWeek = snapshot.dayOfWeek,
        dayRollover = snapshot.dayRollover,
        dayRolloverBadge = snapshot.dayRolloverBadge,
        utcOffsetLabel = snapshot.utcOffsetLabel,
        workStatus = snapshot.workStatus,
        solarPhase = snapshot.solarPhase,
    )
}

// ---------------------------------------------------------------------------
// 24-hour global overlap solver
// ---------------------------------------------------------------------------

/**
 * Scans a full UTC day in 30-minute increments and ranks contiguous windows
 * where every team member is working (GREEN) or inside their stretch band
 * (AMBER), falling back to the maximum number of simultaneously working
 * members when the team has no full-coverage window.
 */
object OverlapSolver {

    fun evaluateSlots(
        team: List<WorldClockCity>,
        date: LocalDate,
        anchorZone: ZoneId = ZoneOffset.UTC,
        referenceCity: WorldClockCity? = null,
    ): List<OverlapSlot> {
        if (team.isEmpty()) return emptyList()
        val reference = referenceCity ?: team.first()
        val dayStart = date.atStartOfDay(anchorZone).toInstant()
        val slots = ArrayList<OverlapSlot>(OVERLAP_SLOTS_PER_DAY)
        for (index in 0 until OVERLAP_SLOTS_PER_DAY) {
            val startMillis = dayStart.toEpochMilli() + index * OVERLAP_SLOT_MINUTES * 60_000L
            val endMillis = startMillis + OVERLAP_SLOT_MINUTES * 60_000L
            val instant = Instant.ofEpochMilli(startMillis)
            val cityTimes = team.map { city -> buildOverlapSlotCity(city, instant, reference) }
            var working = 0
            var stretch = 0
            var off = 0
            for (cityTime in cityTimes) {
                when (cityTime.workStatus) {
                    WorkHourStatus.GREEN_ALL_WORKING -> working += 1
                    WorkHourStatus.AMBER_STRETCH_HOURS -> stretch += 1
                    WorkHourStatus.RED_OFF_HOURS -> off += 1
                }
            }
            val tier = when {
                off == 0 && stretch == 0 -> WorkHourStatus.GREEN_ALL_WORKING
                off == 0 -> WorkHourStatus.AMBER_STRETCH_HOURS
                else -> WorkHourStatus.RED_OFF_HOURS
            }
            val total = team.size
            val score = ((working * 100 + stretch * 55) / total).coerceIn(0, 100)
            slots += OverlapSlot(
                slotIndex = index,
                startEpochMillis = startMillis,
                endEpochMillis = endMillis,
                utcMinuteOfDay = index * OVERLAP_SLOT_MINUTES,
                tier = tier,
                workingCount = working,
                stretchCount = stretch,
                offCount = off,
                totalCities = total,
                score = score,
                cities = cityTimes,
            )
        }
        return slots
    }

    fun windowsFromSlots(
        slots: List<OverlapSlot>,
        includeStretch: Boolean = true,
        includeFallback: Boolean = true,
        maxResults: Int = DEFAULT_MAX_OVERLAP_WINDOWS,
    ): List<GoldenOverlapWindow> {
        if (slots.isEmpty()) return emptyList()
        val windows = mutableListOf<GoldenOverlapWindow>()
        windows += mergeMatching(slots) { slot ->
            slot.tier == WorkHourStatus.GREEN_ALL_WORKING
        }
        if (includeStretch) {
            windows += mergeMatching(slots) { slot ->
                slot.tier == WorkHourStatus.AMBER_STRETCH_HOURS
            }
        }
        val hasFullCoverage = windows.any { window ->
            window.tier == WorkHourStatus.GREEN_ALL_WORKING ||
                window.tier == WorkHourStatus.AMBER_STRETCH_HOURS
        }
        if (!hasFullCoverage && includeFallback) {
            val maxWorking = slots.maxOf { slot -> slot.workingCount }
            if (maxWorking > 0) {
                windows += mergeMatching(slots) { slot ->
                    slot.tier == WorkHourStatus.RED_OFF_HOURS && slot.workingCount == maxWorking
                }
            }
        }
        val sorted = windows.sortedWith(
            compareBy<GoldenOverlapWindow> { window -> window.tier.rank }
                .thenByDescending { window -> window.workingCount }
                .thenByDescending { window -> window.stretchCount }
                .thenByDescending { window -> window.score }
                .thenByDescending { window -> window.durationMinutes }
                .thenBy { window -> window.startEpochMillis },
        )
        return if (maxResults < 0) sorted else sorted.take(maxResults)
    }

    private fun mergeMatching(
        slots: List<OverlapSlot>,
        predicate: (OverlapSlot) -> Boolean,
    ): List<GoldenOverlapWindow> {
        val result = mutableListOf<GoldenOverlapWindow>()
        var run = ArrayList<OverlapSlot>()
        for (slot in slots) {
            if (predicate(slot)) {
                if (run.isNotEmpty() && slot.slotIndex != run.last().slotIndex + 1) {
                    result += buildWindow(run)
                    run = ArrayList()
                }
                run += slot
            } else if (run.isNotEmpty()) {
                result += buildWindow(run)
                run = ArrayList()
            }
        }
        if (run.isNotEmpty()) result += buildWindow(run)
        return result
    }

    private fun buildWindow(run: List<OverlapSlot>): GoldenOverlapWindow {
        val first = run.first()
        val last = run.last()
        val representative = run.minByOrNull { slot -> slot.score } ?: first
        val startMinute = first.utcMinuteOfDay
        val endMinute = last.utcMinuteOfDay + OVERLAP_SLOT_MINUTES
        val durationMinutes = run.size * OVERLAP_SLOT_MINUTES
        val summary = buildWindowSummary(
            tier = representative.tier,
            startMinute = startMinute,
            endMinute = endMinute,
            workingCount = representative.workingCount,
            stretchCount = representative.stretchCount,
            totalCities = first.totalCities,
        )
        return GoldenOverlapWindow(
            tier = representative.tier,
            startEpochMillis = first.startEpochMillis,
            endEpochMillis = last.endEpochMillis,
            durationMinutes = durationMinutes,
            startUtcMinuteOfDay = startMinute,
            endUtcMinuteOfDay = endMinute,
            workingCount = representative.workingCount,
            stretchCount = representative.stretchCount,
            offCount = representative.offCount,
            totalCities = first.totalCities,
            score = representative.score,
            cityTimes = first.cities,
            slotCount = run.size,
            summaryLabel = summary,
        )
    }

    private fun buildWindowSummary(
        tier: WorkHourStatus,
        startMinute: Int,
        endMinute: Int,
        workingCount: Int,
        stretchCount: Int,
        totalCities: Int,
    ): String {
        val range = "${formatMinuteOfDayUtc(startMinute)}-${
            formatMinuteOfDayUtc(endMinute)
        } UTC"
        val detail = when (tier) {
            WorkHourStatus.GREEN_ALL_WORKING -> "$workingCount/$totalCities working"
            WorkHourStatus.AMBER_STRETCH_HOURS -> "$workingCount/$totalCities working, $stretchCount stretch"
            WorkHourStatus.RED_OFF_HOURS -> "$workingCount/$totalCities working, best available"
        }
        return "$range - $detail"
    }
}

fun evaluateDaySlots(
    team: List<WorldClockCity>,
    date: LocalDate,
    referenceCity: WorldClockCity? = null,
): List<OverlapSlot> = OverlapSolver.evaluateSlots(
    team = team,
    date = date,
    anchorZone = ZoneOffset.UTC,
    referenceCity = referenceCity,
)

/**
 * Finds and ranks golden meeting windows for [team] on [date] by scanning
 * all 24 hours in 30-minute increments using DST-aware local conversions.
 */
fun findGoldenOverlapWindows(
    team: List<WorldClockCity>,
    date: LocalDate,
    referenceCity: WorldClockCity? = null,
    includeStretch: Boolean = true,
    includeFallback: Boolean = true,
    maxResults: Int = DEFAULT_MAX_OVERLAP_WINDOWS,
): List<GoldenOverlapWindow> {
    val slots = OverlapSolver.evaluateSlots(
        team = team,
        date = date,
        anchorZone = ZoneOffset.UTC,
        referenceCity = referenceCity,
    )
    return OverlapSolver.windowsFromSlots(
        slots = slots,
        includeStretch = includeStretch,
        includeFallback = includeFallback,
        maxResults = maxResults,
    )
}

// ---------------------------------------------------------------------------
// NeuTTS voice answer helper
// ---------------------------------------------------------------------------

object WorldClockVoice {

    /**
     * Builds a spoken answer such as
     * `"In Tokyo it's 3:30 PM Tuesday, 14 hours ahead of Austin."`
     */
    fun answerFor(city: CityClockSnapshot, reference: CityClockSnapshot?): String {
        val time = city.formattedTime12h
        val day = city.dayOfWeek
        val referenceName = reference?.label
        if (reference == null || reference.cityId == city.cityId || referenceName.isNullOrBlank()) {
            return "In ${city.label} it's $time $day."
        }
        val deltaMinutes = city.utcOffsetMinutes - reference.utcOffsetMinutes
        val relation = when {
            deltaMinutes == 0 -> "the same time as $referenceName"
            deltaMinutes > 0 -> "${formatDurationWords(deltaMinutes)} ahead of $referenceName"
            else -> "${formatDurationWords(-deltaMinutes)} behind $referenceName"
        }
        return "In ${city.label} it's $time $day, $relation."
    }

    fun formatDurationWords(totalMinutes: Int): String {
        val minutes = abs(totalMinutes)
        val hours = minutes / 60
        val remainder = minutes % 60
        val parts = ArrayList<String>(2)
        if (hours > 0) {
            parts += if (hours == 1) "1 hour" else "$hours hours"
        }
        if (remainder > 0) {
            parts += if (remainder == 1) "1 minute" else "$remainder minutes"
        }
        if (parts.isEmpty()) return "0 minutes"
        return parts.joinToString(" ")
    }
}

// ---------------------------------------------------------------------------
// Serialization codec
// ---------------------------------------------------------------------------

object WorldClockPlannerCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    fun encodeState(state: WorldClockState): String = json.encodeToString(state)

    fun decodeState(raw: String): WorldClockState? =
        runCatching { json.decodeFromString<WorldClockState>(raw) }.getOrNull()

    fun encodeCities(cities: List<WorldClockCity>): String = json.encodeToString(cities)

    fun decodeCities(raw: String): List<WorldClockCity>? =
        runCatching { json.decodeFromString<List<WorldClockCity>>(raw) }.getOrNull()
}

// ---------------------------------------------------------------------------
// Engine
// ---------------------------------------------------------------------------

/**
 * Stateful world-clock, timezone overlap and global team meeting planner engine.
 *
 * The live base instant is injected through [clock] for deterministic tests.
 * The interactive scrubber never mutates the base clock: it adds
 * [WorldClockState.scrubOffsetMinutes] to derive
 * [WorldClockState.effectiveEpochMillis] for every pinned city snapshot.
 */
class WorldClockPlannerEngine(
    private val clock: () -> Long = { System.currentTimeMillis() },
    initialCities: List<WorldClockCity> = BuiltInWorldClockCities.ALL,
    initialTeamCityIds: List<String> = BuiltInWorldClockCities.DEFAULT_TEAM_CITY_IDS,
    initialReferenceCityId: String = BuiltInWorldClockCities.DEFAULT_REFERENCE_CITY_ID,
    initialPlanningDate: LocalDate? = null,
) {
    private val _state = MutableStateFlow(WorldClockState())
    val state: StateFlow<WorldClockState> = _state.asStateFlow()

    private var manualPlanningDate: LocalDate? = initialPlanningDate

    init {
        val baseNow = clock()
        val cities = normalizeCities(initialCities)
        val referenceId = if (cities.any { city -> city.id == initialReferenceCityId }) {
            initialReferenceCityId
        } else {
            cities.first().id
        }
        val teamIds = normalizeTeamIds(initialTeamCityIds, cities).ifEmpty { listOf(referenceId) }
        val date = initialPlanningDate ?: utcDateOf(baseNow)
        commit(
            cities = cities,
            teamCityIds = teamIds,
            referenceCityId = referenceId,
            baseEpochMillis = baseNow,
            scrubOffsetMinutes = 0,
            planningDate = date,
        )
    }

    // -- Clock + scrubber ----------------------------------------------------

    /** Re-reads the injected live clock, preserving the scrub offset. */
    fun refresh(nowMillis: Long = clock()): WorldClockState {
        val current = _state.value
        val date = manualPlanningDate ?: utcDateOf(nowMillis)
        return commit(
            cities = current.cities,
            teamCityIds = current.teamCityIds,
            referenceCityId = current.referenceCityId,
            baseEpochMillis = nowMillis,
            scrubOffsetMinutes = current.scrubOffsetMinutes,
            planningDate = date,
        )
    }

    fun setBaseEpochMillis(epochMillis: Long): WorldClockState = refresh(epochMillis)

    fun scrubByMinutes(minutes: Int): WorldClockState {
        val next = (_state.value.scrubOffsetMinutes.toLong() + minutes.toLong())
            .coerceIn(-MAX_SCRUB_OFFSET_MINUTES.toLong(), MAX_SCRUB_OFFSET_MINUTES.toLong())
            .toInt()
        return setScrubOffsetMinutes(next)
    }

    fun scrubByHours(hours: Int): WorldClockState {
        val minutes = (hours.toLong() * 60L)
            .coerceIn(-Int.MAX_VALUE.toLong(), Int.MAX_VALUE.toLong())
            .toInt()
        return scrubByMinutes(minutes)
    }

    fun setScrubOffsetMinutes(minutes: Int): WorldClockState {
        val current = _state.value
        val clamped = minutes.coerceIn(-MAX_SCRUB_OFFSET_MINUTES, MAX_SCRUB_OFFSET_MINUTES)
        return commit(
            cities = current.cities,
            teamCityIds = current.teamCityIds,
            referenceCityId = current.referenceCityId,
            baseEpochMillis = current.baseEpochMillis,
            scrubOffsetMinutes = clamped,
            planningDate = resolvePlanningDate(current),
        )
    }

    fun resetScrub(): WorldClockState = setScrubOffsetMinutes(0)

    // -- Meeting planner -----------------------------------------------------

    fun setPlanningDate(date: LocalDate): WorldClockState {
        manualPlanningDate = date
        val current = _state.value
        return commit(
            cities = current.cities,
            teamCityIds = current.teamCityIds,
            referenceCityId = current.referenceCityId,
            baseEpochMillis = current.baseEpochMillis,
            scrubOffsetMinutes = current.scrubOffsetMinutes,
            planningDate = date,
        )
    }

    fun setPlanningDateIso(isoDate: String): Boolean {
        val parsed = runCatching { LocalDate.parse(isoDate.trim()) }.getOrNull() ?: return false
        setPlanningDate(parsed)
        return true
    }

    fun clearManualPlanningDate(): WorldClockState {
        manualPlanningDate = null
        val current = _state.value
        return commit(
            cities = current.cities,
            teamCityIds = current.teamCityIds,
            referenceCityId = current.referenceCityId,
            baseEpochMillis = current.baseEpochMillis,
            scrubOffsetMinutes = current.scrubOffsetMinutes,
            planningDate = utcDateOf(current.baseEpochMillis),
        )
    }

    fun setTeamCities(cityIds: List<String>): Boolean {
        val current = _state.value
        val normalized = normalizeTeamIds(cityIds, current.cities)
        if (normalized.isEmpty()) return false
        commit(
            cities = current.cities,
            teamCityIds = normalized,
            referenceCityId = current.referenceCityId,
            baseEpochMillis = current.baseEpochMillis,
            scrubOffsetMinutes = current.scrubOffsetMinutes,
            planningDate = resolvePlanningDate(current),
        )
        return true
    }

    fun addTeamCity(cityId: String): Boolean {
        val current = _state.value
        if (current.cities.none { city -> city.id == cityId }) return false
        if (cityId in current.teamCityIds) return false
        commit(
            cities = current.cities,
            teamCityIds = current.teamCityIds + cityId,
            referenceCityId = current.referenceCityId,
            baseEpochMillis = current.baseEpochMillis,
            scrubOffsetMinutes = current.scrubOffsetMinutes,
            planningDate = resolvePlanningDate(current),
        )
        return true
    }

    fun removeTeamCity(cityId: String): Boolean {
        val current = _state.value
        if (cityId !in current.teamCityIds) return false
        if (current.teamCityIds.size <= 1) return false
        commit(
            cities = current.cities,
            teamCityIds = current.teamCityIds.filter { id -> id != cityId },
            referenceCityId = current.referenceCityId,
            baseEpochMillis = current.baseEpochMillis,
            scrubOffsetMinutes = current.scrubOffsetMinutes,
            planningDate = resolvePlanningDate(current),
        )
        return true
    }

    fun findGoldenOverlapWindows(
        team: List<WorldClockCity> = _state.value.teamCities,
        date: LocalDate = resolvePlanningDate(_state.value),
        includeStretch: Boolean = true,
        includeFallback: Boolean = true,
        maxResults: Int = DEFAULT_MAX_OVERLAP_WINDOWS,
    ): List<GoldenOverlapWindow> {
        val slots = OverlapSolver.evaluateSlots(
            team = team,
            date = date,
            anchorZone = ZoneOffset.UTC,
            referenceCity = _state.value.referenceCity,
        )
        return OverlapSolver.windowsFromSlots(
            slots = slots,
            includeStretch = includeStretch,
            includeFallback = includeFallback,
            maxResults = maxResults,
        )
    }

    fun evaluateDaySlots(
        team: List<WorldClockCity> = _state.value.teamCities,
        date: LocalDate = resolvePlanningDate(_state.value),
    ): List<OverlapSlot> = OverlapSolver.evaluateSlots(
        team = team,
        date = date,
        anchorZone = ZoneOffset.UTC,
        referenceCity = _state.value.referenceCity,
    )

    // -- Pinning, reference and city CRUD ------------------------------------

    fun togglePinnedToHud(cityId: String): Boolean {
        val current = _state.value
        val city = current.cities.firstOrNull { item -> item.id == cityId } ?: return false
        return setPinnedToHud(cityId, !city.pinnedToHud)
    }

    fun togglePinned(cityId: String): Boolean = togglePinnedToHud(cityId)

    fun setPinnedToHud(cityId: String, pinned: Boolean): Boolean {
        val current = _state.value
        if (current.cities.none { city -> city.id == cityId }) return false
        val cities = current.cities.map { city ->
            if (city.id == cityId) city.copy(pinnedToHud = pinned) else city
        }
        commit(
            cities = cities,
            teamCityIds = current.teamCityIds,
            referenceCityId = current.referenceCityId,
            baseEpochMillis = current.baseEpochMillis,
            scrubOffsetMinutes = current.scrubOffsetMinutes,
            planningDate = resolvePlanningDate(current),
        )
        return true
    }

    fun setReferenceCity(cityId: String): Boolean {
        val current = _state.value
        if (current.cities.none { city -> city.id == cityId }) return false
        commit(
            cities = current.cities,
            teamCityIds = current.teamCityIds,
            referenceCityId = cityId,
            baseEpochMillis = current.baseEpochMillis,
            scrubOffsetMinutes = current.scrubOffsetMinutes,
            planningDate = resolvePlanningDate(current),
        )
        return true
    }

    fun addCity(city: WorldClockCity): Boolean {
        val current = _state.value
        if (current.cities.any { existing -> existing.id == city.id }) return false
        if (!BuiltInWorldClockCities.isValidZoneId(city.zoneId)) return false
        commit(
            cities = current.cities + city,
            teamCityIds = current.teamCityIds,
            referenceCityId = current.referenceCityId,
            baseEpochMillis = current.baseEpochMillis,
            scrubOffsetMinutes = current.scrubOffsetMinutes,
            planningDate = resolvePlanningDate(current),
        )
        return true
    }

    fun updateCity(city: WorldClockCity): Boolean {
        val current = _state.value
        if (current.cities.none { existing -> existing.id == city.id }) return false
        if (!BuiltInWorldClockCities.isValidZoneId(city.zoneId)) return false
        val cities = current.cities.map { existing ->
            if (existing.id == city.id) city else existing
        }
        commit(
            cities = cities,
            teamCityIds = current.teamCityIds,
            referenceCityId = current.referenceCityId,
            baseEpochMillis = current.baseEpochMillis,
            scrubOffsetMinutes = current.scrubOffsetMinutes,
            planningDate = resolvePlanningDate(current),
        )
        return true
    }

    fun removeCity(cityId: String): Boolean {
        val current = _state.value
        if (current.cities.size <= 1) return false
        if (current.cities.none { city -> city.id == cityId }) return false
        val cities = current.cities.filter { city -> city.id != cityId }
        val teamIds = current.teamCityIds
            .filter { id -> id != cityId }
            .ifEmpty { listOf(cities.first().id) }
        val referenceId = if (current.referenceCityId == cityId) {
            cities.first().id
        } else {
            current.referenceCityId
        }
        commit(
            cities = cities,
            teamCityIds = teamIds,
            referenceCityId = referenceId,
            baseEpochMillis = current.baseEpochMillis,
            scrubOffsetMinutes = current.scrubOffsetMinutes,
            planningDate = resolvePlanningDate(current),
        )
        return true
    }

    // -- Queries + NeuTTS voice answer ---------------------------------------

    fun findCity(cityId: String): WorldClockCity? =
        _state.value.cities.firstOrNull { city -> city.id == cityId }

    fun snapshotFor(cityId: String): CityClockSnapshot? =
        _state.value.clockSnapshots.firstOrNull { snapshot -> snapshot.cityId == cityId }

    fun currentInstant(): Instant = Instant.ofEpochMilli(_state.value.effectiveEpochMillis)

    /**
     * Builds the NeuTTS spoken answer for [cityId], relative to
     * [referenceCityId] (defaults to the state reference city, Austin).
     */
    fun voiceAnswerFor(cityId: String, referenceCityId: String? = null): String {
        val current = _state.value
        val city = current.cities.firstOrNull { item -> item.id == cityId }
            ?: return "I couldn't find $cityId on the world clock."
        val referenceId = referenceCityId ?: current.referenceCityId
        val referenceCity = current.cities.firstOrNull { item -> item.id == referenceId }
            ?: current.cities.firstOrNull { item -> item.id == current.referenceCityId }
        val instant = Instant.ofEpochMilli(current.effectiveEpochMillis)
        val citySnapshot = buildCityClockSnapshot(city, instant, referenceCity)
        val referenceSnapshot = if (referenceCity != null) {
            buildCityClockSnapshot(referenceCity, instant, referenceCity)
        } else {
            null
        }
        return WorldClockVoice.answerFor(citySnapshot, referenceSnapshot)
    }

    fun neuTtsVoiceAnswer(cityId: String, referenceCityId: String? = null): String =
        voiceAnswerFor(cityId, referenceCityId)

    fun voiceAnswerForPinnedCity(referenceCityId: String? = null): String {
        val current = _state.value
        val city = current.cities.firstOrNull { item -> item.pinnedToHud && item.id != current.referenceCityId }
            ?: current.cities.firstOrNull { item -> item.pinnedToHud }
            ?: current.cities.firstOrNull()
            ?: return "No cities are configured on the world clock."
        return voiceAnswerFor(city.id, referenceCityId)
    }

    // -- Internal state assembly ---------------------------------------------

    private fun commit(
        cities: List<WorldClockCity>,
        teamCityIds: List<String>,
        referenceCityId: String,
        baseEpochMillis: Long,
        scrubOffsetMinutes: Int,
        planningDate: LocalDate,
    ): WorldClockState {
        val clampedOffset = scrubOffsetMinutes.coerceIn(
            -MAX_SCRUB_OFFSET_MINUTES,
            MAX_SCRUB_OFFSET_MINUTES,
        )
        val effectiveMillis = baseEpochMillis + clampedOffset.toLong() * 60_000L
        val instant = Instant.ofEpochMilli(effectiveMillis)
        val referenceCity = cities.firstOrNull { city -> city.id == referenceCityId } ?: cities.firstOrNull()
        val snapshots = cities.map { city -> buildCityClockSnapshot(city, instant, referenceCity) }
        val teamCities = teamCityIds.mapNotNull { id -> cities.firstOrNull { city -> city.id == id } }
        val slots = OverlapSolver.evaluateSlots(
            team = teamCities,
            date = planningDate,
            anchorZone = ZoneOffset.UTC,
            referenceCity = referenceCity,
        )
        val windows = OverlapSolver.windowsFromSlots(
            slots = slots,
            includeStretch = true,
            includeFallback = true,
            maxResults = DEFAULT_MAX_OVERLAP_WINDOWS,
        )
        val referenceSnapshot = if (referenceCity != null) {
            snapshots.firstOrNull { snapshot -> snapshot.cityId == referenceCity.id }
        } else {
            null
        }
        val voiceTarget = snapshots.firstOrNull { snapshot ->
            snapshot.isPinnedToHud && !snapshot.isReference
        } ?: snapshots.firstOrNull { snapshot -> snapshot.isPinnedToHud } ?: snapshots.firstOrNull()
        val voiceAnswer = if (voiceTarget != null) {
            WorldClockVoice.answerFor(voiceTarget, referenceSnapshot)
        } else {
            ""
        }
        val next = WorldClockState(
            cities = cities,
            teamCityIds = teamCityIds,
            referenceCityId = referenceCity?.id ?: referenceCityId,
            baseEpochMillis = baseEpochMillis,
            scrubOffsetMinutes = clampedOffset,
            effectiveEpochMillis = effectiveMillis,
            planningDateIso = planningDate.toString(),
            clockSnapshots = snapshots,
            overlapWindows = windows,
            voiceAnswer = voiceAnswer,
        )
        _state.value = next
        return next
    }

    private fun normalizeCities(input: List<WorldClockCity>): List<WorldClockCity> {
        val distinct = input
            .distinctBy { city -> city.id }
            .filter { city -> city.id.isNotBlank() && BuiltInWorldClockCities.isValidZoneId(city.zoneId) }
        return distinct.ifEmpty { BuiltInWorldClockCities.ALL }
    }

    private fun normalizeTeamIds(ids: List<String>, cities: List<WorldClockCity>): List<String> {
        val validIds = cities.map { city -> city.id }.toSet()
        return ids.distinct().filter { id -> id in validIds }
    }

    private fun resolvePlanningDate(current: WorldClockState): LocalDate =
        manualPlanningDate
            ?: current.planningDate
            ?: utcDateOf(current.effectiveEpochMillis)

    private fun utcDateOf(epochMillis: Long): LocalDate =
        Instant.ofEpochMilli(epochMillis).atZone(ZoneOffset.UTC).toLocalDate()
}
