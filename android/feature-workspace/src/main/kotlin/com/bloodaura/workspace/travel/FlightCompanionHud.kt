package com.bloodaura.workspace.travel

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------
// IATA BCBP Boarding Pass
// ---------------------------------------------------------------------------

/** IATA cabin / compartment code groups found in a bar-coded boarding pass. */
enum class CabinClass(
    val code: String,
    val label: String,
    val accentArgb: Long,
) {
    FIRST("F", "First", 0xFFFFD66BL),
    BUSINESS("J", "Business", 0xFF60A5FAL),
    PREMIUM_ECONOMY("W", "Premium Economy", 0xFF34D399L),
    ECONOMY("Y", "Economy", 0xFF94A3B8L),
    ;

    companion object {
        fun fromCode(raw: Char?): CabinClass? = when (raw?.uppercaseChar()) {
            'F', 'A', 'P' -> FIRST
            'J', 'C', 'D', 'I' -> BUSINESS
            'W', 'S' -> PREMIUM_ECONOMY
            'Y', 'B', 'M', 'H', 'K', 'L', 'Q', 'T', 'V', 'X' -> ECONOMY
            else -> null
        }
    }
}

/**
 * Parsed representation of an IATA Resolution 792 Bar Coded Boarding Pass (M1).
 *
 * Every field is nullable so truncated or partially malformed scans degrade
 * gracefully instead of throwing.
 */
data class BcbpBoardingPass(
    val raw: String,
    val format: String = "M1",
    val lastName: String? = null,
    val firstName: String? = null,
    val bookingRef: String? = null,
    val origin: String? = null,
    val destination: String? = null,
    val carrier: String? = null,
    val flightNumber: Int? = null,
    val julianDay: Int? = null,
    val cabinClass: CabinClass? = null,
    val seat: String? = null,
    val checkInSequence: Int? = null,
) {
    /** Human-friendly name, e.g. `"LUC DESMARAIS"`. */
    val passengerName: String?
        get() = when {
            lastName != null && firstName != null -> "$firstName $lastName"
            lastName != null -> lastName
            firstName != null -> firstName
            else -> null
        }

    /** `"YUL → FRA"` when both airports are known, otherwise a partial route. */
    val route: String?
        get() = when {
            origin != null && destination != null -> "$origin \u2192 $destination"
            origin != null -> "$origin \u2192 ???"
            destination != null -> "??? \u2192 $destination"
            else -> null
        }

    /** `"AC 834"` when carrier and flight number are both present. */
    val flightLabel: String?
        get() = when {
            carrier != null && flightNumber != null -> "$carrier $flightNumber"
            carrier != null -> carrier
            flightNumber != null -> flightNumber.toString()
            else -> null
        }

    val isComplete: Boolean
        get() = passengerName != null &&
            bookingRef != null &&
            origin != null &&
            destination != null &&
            carrier != null &&
            flightNumber != null &&
            seat != null
}

/**
 * Parser for standard IATA Bar Coded Boarding Pass `M1` strings.
 *
 * Fixed layout (zero-based offsets):
 * ```
 *  0..1   format "M1"
 *  2..21  passenger name (20 chars, LAST/FIRST padded with spaces)
 *  22     electronic ticket indicator 'E'
 *  23..29 PNR booking reference (7 chars)
 *  30..32 origin IATA (3 chars)
 *  33..35 destination IATA (3 chars)
 *  36..37 operating carrier (2 chars)
 *  38..42 flight number (5 chars, right aligned)
 *  43..45 Julian day of year (3 digits)
 *  46     cabin / compartment code (1 char)
 *  47..50 seat number (4 chars, e.g. "012A")
 *  51..54 check-in sequence number (4 chars)
 * ```
 */
object BcbpBoardingPassParser {
    private const val HEADER = "M1"
    private const val NAME_OFFSET = 2
    private const val NAME_LENGTH = 20
    private const val PNR_OFFSET = 23
    private const val PNR_LENGTH = 7
    private const val ORIGIN_OFFSET = 30
    private const val AIRPORT_LENGTH = 3
    private const val DESTINATION_OFFSET = 33
    private const val CARRIER_OFFSET = 36
    private const val CARRIER_LENGTH = 2
    private const val FLIGHT_OFFSET = 38
    private const val FLIGHT_LENGTH = 5
    private const val JULIAN_OFFSET = 43
    private const val JULIAN_LENGTH = 3
    private const val CABIN_OFFSET = 46
    private const val SEAT_OFFSET = 47
    private const val SEAT_LENGTH = 4
    private const val SEQUENCE_OFFSET = 51
    private const val SEQUENCE_LENGTH = 4

    private val AIRPORT_REGEX = Regex("^[A-Z]{3}$")
    private val CARRIER_REGEX = Regex("^[A-Z0-9]{2}$")
    private val PNR_REGEX = Regex("^[A-Z0-9]{4,7}$")
    private val DIGITS_REGEX = Regex("^[0-9]+$")
    private val SEAT_REGEX = Regex("^0*([0-9]{1,3})([A-Z])$")
    private val NAME_CLEANUP_REGEX = Regex("[^A-Z .'\\-]")

    /**
     * Parses [raw] and returns a nullable-field [BcbpBoardingPass].
     *
     * Returns `null` for blank input or strings that do not begin with the
     * BCBP `M1` header. Strings with an `M1` header but missing trailing
     * fields still return an object with whatever could be decoded.
     */
    fun parse(raw: String?): BcbpBoardingPass? {
        if (raw == null) return null
        val text = raw.trim()
        if (text.length < 2 || !text.startsWith(HEADER)) return null
        val format = HEADER

        val nameField = field(text, NAME_OFFSET, NAME_LENGTH)
        val lastName: String?
        val firstName: String?
        if (nameField == null) {
            lastName = null
            firstName = null
        } else {
            val cleaned = nameField.trim()
            if (cleaned.isEmpty()) {
                lastName = null
                firstName = null
            } else {
                val slash = cleaned.indexOf('/')
                if (slash >= 0) {
                    lastName = cleanName(cleaned.substring(0, slash))
                    firstName = cleanName(cleaned.substring(slash + 1))
                } else {
                    lastName = cleanName(cleaned)
                    firstName = null
                }
            }
        }

        val bookingRef = field(text, PNR_OFFSET, PNR_LENGTH)
            ?.trim()
            ?.uppercase()
            ?.takeIf { PNR_REGEX.matches(it) }

        val origin = field(text, ORIGIN_OFFSET, AIRPORT_LENGTH)
            ?.trim()
            ?.uppercase()
            ?.takeIf { AIRPORT_REGEX.matches(it) }

        val destination = field(text, DESTINATION_OFFSET, AIRPORT_LENGTH)
            ?.trim()
            ?.uppercase()
            ?.takeIf { AIRPORT_REGEX.matches(it) }

        val carrier = field(text, CARRIER_OFFSET, CARRIER_LENGTH)
            ?.trim()
            ?.uppercase()
            ?.takeIf { CARRIER_REGEX.matches(it) }

        val flightNumber = field(text, FLIGHT_OFFSET, FLIGHT_LENGTH)
            ?.trim()
            ?.takeIf { it.isNotEmpty() && DIGITS_REGEX.matches(it) }
            ?.toIntOrNull()
            ?.takeIf { it > 0 }

        val julianDay = field(text, JULIAN_OFFSET, JULIAN_LENGTH)
            ?.trim()
            ?.takeIf { it.length == JULIAN_LENGTH && DIGITS_REGEX.matches(it) }
            ?.toIntOrNull()
            ?.takeIf { it in 1..366 }

        val cabinClass = field(text, CABIN_OFFSET, 1)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { CabinClass.fromCode(it[0]) }

        val seat = parseSeat(field(text, SEAT_OFFSET, SEAT_LENGTH))

        val sequence = field(text, SEQUENCE_OFFSET, SEQUENCE_LENGTH)
            ?.trim()
            ?.takeIf { it.length == SEQUENCE_LENGTH && DIGITS_REGEX.matches(it) }
            ?.toIntOrNull()
            ?.takeIf { it > 0 }

        return BcbpBoardingPass(
            raw = text,
            format = format,
            lastName = lastName,
            firstName = firstName,
            bookingRef = bookingRef,
            origin = origin,
            destination = destination,
            carrier = carrier,
            flightNumber = flightNumber,
            julianDay = julianDay,
            cabinClass = cabinClass,
            seat = seat,
            checkInSequence = sequence,
        )
    }

    private fun field(text: String, offset: Int, length: Int): String? {
        if (text.length <= offset) return null
        val end = min(text.length, offset + length)
        return text.substring(offset, end)
    }

    private fun cleanName(part: String): String? {
        val normalized = part.trim().uppercase().replace(NAME_CLEANUP_REGEX, "").trim()
        return normalized.takeIf { it.isNotEmpty() }
    }

    private fun parseSeat(rawSeat: String?): String? {
        val candidate = rawSeat?.trim()?.uppercase()?.replace(" ", "") ?: return null
        if (candidate.isEmpty()) return null
        val match = SEAT_REGEX.matchEntire(candidate) ?: return null
        val row = match.groupValues[1].toIntOrNull() ?: return null
        if (row <= 0) return null
        return "$row${match.groupValues[2]}"
    }
}

// ---------------------------------------------------------------------------
// Flight phases & spatial automation
// ---------------------------------------------------------------------------

/** Where a minimized HUD panel docks inside the spatial field of view. */
enum class PanelCorner(val wire: String, val label: String) {
    UPPER_RIGHT("upper_right", "Upper right corner"),
    UPPER_LEFT("upper_left", "Upper left corner"),
    ;
}

/**
 * Snapshot of the spatial automation applied when entering a [FlightPhase].
 */
data class FlightSpatialAutomation(
    val phase: FlightPhase,
    val dimmingLevel: Int,
    val passthrough: Boolean,
    val compactHud: Boolean,
    val stabilizer3Dof: Boolean,
    val refreshRateHz: Int,
    val brightnessPercent: Int,
    val flightSaverBatteryProfile: Boolean,
    val imaxCinemaMode: Boolean,
    val boseSpatialAudio: Boolean,
    val pauseMovieRequested: Boolean,
    val panelCorner: PanelCorner?,
    val floatingGateSeatPill: Boolean,
    val clearAisleAwareness: Boolean,
    val switchToDestinationTimezone: Boolean,
    val arrivalGateCard: Boolean,
    val summary: String,
)

/**
 * Flight phases that drive the Aura HUD, electrochromic dimming, 3DoF
 * stabilization and power profile automatically.
 */
enum class FlightPhase(
    val wire: String,
    val label: String,
    val dimming: Int,
    val passthroughEnabled: Boolean,
    val compactHud: Boolean,
    val stabilizer3Dof: Boolean,
    val refreshRateHz: Int,
    val brightnessPercent: Int,
    val flightSaverBatteryProfile: Boolean,
    val imaxCinemaMode: Boolean,
    val boseSpatialAudio: Boolean,
    val pauseMovieOnEntry: Boolean,
    val shrinkPanelToCorner: Boolean,
    val floatingGateSeatPill: Boolean,
    val clearAisleAwareness: Boolean,
    val switchToDestinationTimezone: Boolean,
    val showArrivalGateCard: Boolean,
    val accentArgb: Long,
) {
    /** Gate/seat pill on a completely clear lens while boarding. */
    BOARDING(
        wire = "boarding",
        label = "Boarding",
        dimming = 0,
        passthroughEnabled = true,
        compactHud = false,
        stabilizer3Dof = false,
        refreshRateHz = 90,
        brightnessPercent = 70,
        flightSaverBatteryProfile = false,
        imaxCinemaMode = false,
        boseSpatialAudio = false,
        pauseMovieOnEntry = false,
        shrinkPanelToCorner = false,
        floatingGateSeatPill = true,
        clearAisleAwareness = false,
        switchToDestinationTimezone = false,
        showArrivalGateCard = false,
        accentArgb = 0xFF38BDF8L,
    ),

    /** Compact HUD with aisle awareness through taxi and takeoff. */
    TAXI_TAKEOFF(
        wire = "taxi_takeoff",
        label = "Taxi & Takeoff",
        dimming = 1,
        passthroughEnabled = true,
        compactHud = true,
        stabilizer3Dof = false,
        refreshRateHz = 90,
        brightnessPercent = 60,
        flightSaverBatteryProfile = false,
        imaxCinemaMode = false,
        boseSpatialAudio = false,
        pauseMovieOnEntry = false,
        shrinkPanelToCorner = false,
        floatingGateSeatPill = false,
        clearAisleAwareness = true,
        switchToDestinationTimezone = false,
        showArrivalGateCard = false,
        accentArgb = 0xFFFBBF24L,
    ),

    /** Full blackout 200-inch IMAX suite with 3DoF stabilization. */
    CRUISE_CINEMA(
        wire = "cruise_cinema",
        label = "Cruise Cinema",
        dimming = 5,
        passthroughEnabled = false,
        compactHud = false,
        stabilizer3Dof = true,
        refreshRateHz = 72,
        brightnessPercent = 55,
        flightSaverBatteryProfile = true,
        imaxCinemaMode = true,
        boseSpatialAudio = true,
        pauseMovieOnEntry = false,
        shrinkPanelToCorner = false,
        floatingGateSeatPill = false,
        clearAisleAwareness = false,
        switchToDestinationTimezone = false,
        showArrivalGateCard = false,
        accentArgb = 0xFFE879F9L,
    ),

    /** One-pinch meal service: clear lenses, paused movie, corner panel. */
    MEAL_SERVICE(
        wire = "meal_service",
        label = "Meal Service",
        dimming = 0,
        passthroughEnabled = true,
        compactHud = true,
        stabilizer3Dof = true,
        refreshRateHz = 72,
        brightnessPercent = 40,
        flightSaverBatteryProfile = true,
        imaxCinemaMode = false,
        boseSpatialAudio = true,
        pauseMovieOnEntry = true,
        shrinkPanelToCorner = true,
        floatingGateSeatPill = false,
        clearAisleAwareness = true,
        switchToDestinationTimezone = false,
        showArrivalGateCard = false,
        accentArgb = 0xFFF59E0BL,
    ),

    /** Clear lenses, destination clock and arrival gate card. */
    DESCENT_LANDING(
        wire = "descent_landing",
        label = "Descent & Landing",
        dimming = 0,
        passthroughEnabled = true,
        compactHud = true,
        stabilizer3Dof = false,
        refreshRateHz = 90,
        brightnessPercent = 70,
        flightSaverBatteryProfile = false,
        imaxCinemaMode = false,
        boseSpatialAudio = false,
        pauseMovieOnEntry = false,
        shrinkPanelToCorner = false,
        floatingGateSeatPill = false,
        clearAisleAwareness = true,
        switchToDestinationTimezone = true,
        showArrivalGateCard = true,
        accentArgb = 0xFF4ADE80L,
    ),
    ;

    /** Builds the automation payload applied by the companion engine. */
    fun automation(): FlightSpatialAutomation = FlightSpatialAutomation(
        phase = this,
        dimmingLevel = dimming,
        passthrough = passthroughEnabled,
        compactHud = compactHud,
        stabilizer3Dof = stabilizer3Dof,
        refreshRateHz = refreshRateHz,
        brightnessPercent = brightnessPercent,
        flightSaverBatteryProfile = flightSaverBatteryProfile,
        imaxCinemaMode = imaxCinemaMode,
        boseSpatialAudio = boseSpatialAudio,
        pauseMovieRequested = pauseMovieOnEntry,
        panelCorner = if (shrinkPanelToCorner) PanelCorner.UPPER_RIGHT else null,
        floatingGateSeatPill = floatingGateSeatPill,
        clearAisleAwareness = clearAisleAwareness,
        switchToDestinationTimezone = switchToDestinationTimezone,
        arrivalGateCard = showArrivalGateCard,
        summary = summaryFor(this),
    )

    companion object {
        fun fromWire(raw: String?): FlightPhase? {
            val key = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }

        private fun summaryFor(phase: FlightPhase): String = when (phase) {
            BOARDING -> "Lenses clear \u00b7 gate & seat pill floating"
            TAXI_TAKEOFF -> "Dim 1 \u00b7 compact HUD \u00b7 aisle awareness"
            CRUISE_CINEMA -> "Dim 5 blackout \u00b7 3DoF stabilizer \u00b7 72Hz Flight Saver \u00b7 IMAX \u00b7 Bose spatial"
            MEAL_SERVICE -> "Dim 0 \u00b7 movie paused \u00b7 panel docked upper-right"
            DESCENT_LANDING -> "Dim 0 \u00b7 destination time \u00b7 arrival gate card"
        }
    }
}

// ---------------------------------------------------------------------------
// Long-haul battery & movie marathon planner
// ---------------------------------------------------------------------------

/** Output of [LongHaulBatteryPlanner.plan]. */
data class MovieMarathonPlan(
    val flightDurationMinutes: Int,
    val puckBatteryPercent: Int,
    val hasSeatPower: Boolean,
    val powerbankWh: Int?,
    val powerbankEquivalentPercent: Int,
    val recommendedRefreshRateHz: Int,
    val recommendedBrightnessPercent: Int,
    val flightSaverRecommended: Boolean,
    val estimatedDrainPercent: Int,
    val projectedLandingBatteryPercent: Int,
    val batterySafeWithReserve: Boolean,
    val chargingRecommended: Boolean,
    val sustainableMinutes: Int,
    val moviesThatFit: Int,
    val movieRuntimeMinutes: Int,
    val summary: String,
) {
    val flightDurationLabel: String
        get() {
            val hours = flightDurationMinutes / 60
            val minutes = flightDurationMinutes % 60
            return if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m"
        }
}

/**
 * Recommends refresh rate, brightness and movie count for a flight based on
 * the Aura Puck battery, optional seat power and an optional USB-C powerbank.
 */
object LongHaulBatteryPlanner {
    /** Nominal Aura Puck battery energy used to convert powerbank Wh to %. */
    const val PUCK_BATTERY_WH: Double = 45.0

    /** Battery percentage kept in reserve for landing and transit. */
    const val LANDING_RESERVE_PERCENT: Int = 15

    /** Assumed average feature-film runtime. */
    const val DEFAULT_MOVIE_RUNTIME_MINUTES: Int = 120

    /** Cinema drain at 90Hz / 70% brightness. */
    const val DRAIN_90HZ_PERCENT_PER_HOUR: Double = 20.0

    /** Flight Saver drain at 72Hz / 55% brightness. */
    const val DRAIN_72HZ_PERCENT_PER_HOUR: Double = 14.0

    /** Ultra Flight Saver drain at 72Hz / 35% brightness. */
    const val DRAIN_72HZ_LOW_BRIGHTNESS_PERCENT_PER_HOUR: Double = 10.0

    const val BRIGHTNESS_90HZ: Int = 70
    const val BRIGHTNESS_72HZ: Int = 55
    const val BRIGHTNESS_ECO: Int = 35

    private val DURATION_REGEX = Regex(
        "^(?:(\\d+)\\s*(?:h|hr|hrs|hour|hours))?\\s*(?:(\\d+)\\s*(?:m|min|mins|minute|minutes))?$",
        RegexOption.IGNORE_CASE,
    )
    private val CLOCK_DURATION_REGEX = Regex("^(\\d{1,2}):([0-5]\\d)$")

    /** Parses durations such as `"11h 30m"`, `"11h30m"`, `"2h"`, `"45m"` or `"1:30"`. */
    fun parseDurationMinutes(raw: String?): Int? {
        val text = raw?.trim() ?: return null
        if (text.isEmpty()) return null

        CLOCK_DURATION_REGEX.matchEntire(text)?.let { match ->
            val hours = match.groupValues[1].toIntOrNull() ?: return null
            val minutes = match.groupValues[2].toIntOrNull() ?: return null
            val total = hours * 60 + minutes
            return total.takeIf { it > 0 }
        }

        val match = DURATION_REGEX.matchEntire(text) ?: return null
        val hoursRaw = match.groupValues[1]
        val minutesRaw = match.groupValues[2]
        if (hoursRaw.isEmpty() && minutesRaw.isEmpty()) return null
        val hours = if (hoursRaw.isEmpty()) 0 else (hoursRaw.toIntOrNull() ?: return null)
        val minutes = if (minutesRaw.isEmpty()) 0 else (minutesRaw.toIntOrNull() ?: return null)
        val total = hours * 60 + minutes
        return total.takeIf { it > 0 }
    }

    /** Converts powerbank capacity in watt-hours to an equivalent Puck battery %. */
    fun powerbankToPercent(powerbankWh: Int?): Int {
        val wh = powerbankWh ?: return 0
        if (wh <= 0) return 0
        return (wh / PUCK_BATTERY_WH * 100.0).roundToInt()
    }

    /**
     * Plans the optimal power profile for [flightDurationMinutes].
     *
     * @param puckBatteryPercent current Aura Puck charge, clamped to 0..100.
     * @param hasSeatPower whether the seat provides AC/USB-C power.
     * @param powerbankWh optional powerbank capacity in watt-hours.
     */
    fun plan(
        flightDurationMinutes: Int,
        puckBatteryPercent: Int,
        hasSeatPower: Boolean = false,
        powerbankWh: Int? = null,
        movieRuntimeMinutes: Int = DEFAULT_MOVIE_RUNTIME_MINUTES,
    ): MovieMarathonPlan? {
        if (flightDurationMinutes <= 0) return null
        if (movieRuntimeMinutes <= 0) return null
        val battery = puckBatteryPercent.coerceIn(0, 100)
        val powerbankPct = powerbankToPercent(powerbankWh)
        val totalAvailable = battery + powerbankPct
        val usable = (totalAvailable - LANDING_RESERVE_PERCENT).coerceAtLeast(0)
        val durationHours = flightDurationMinutes / 60.0

        val refreshRate: Int
        val brightness: Int
        val drainPerHour: Double
        val flightSaver: Boolean

        if (hasSeatPower) {
            refreshRate = 90
            brightness = BRIGHTNESS_90HZ
            drainPerHour = 0.0
            flightSaver = false
        } else if (durationHours * DRAIN_90HZ_PERCENT_PER_HOUR <= usable) {
            refreshRate = 90
            brightness = BRIGHTNESS_90HZ
            drainPerHour = DRAIN_90HZ_PERCENT_PER_HOUR
            flightSaver = false
        } else if (durationHours * DRAIN_72HZ_PERCENT_PER_HOUR <= usable) {
            refreshRate = 72
            brightness = BRIGHTNESS_72HZ
            drainPerHour = DRAIN_72HZ_PERCENT_PER_HOUR
            flightSaver = true
        } else {
            refreshRate = 72
            brightness = BRIGHTNESS_ECO
            drainPerHour = DRAIN_72HZ_LOW_BRIGHTNESS_PERCENT_PER_HOUR
            flightSaver = true
        }

        val drain = if (hasSeatPower) 0 else ceil(durationHours * drainPerHour).toInt()
        val projectedLanding = (totalAvailable - drain).coerceIn(0, 100)
        val batterySafe = hasSeatPower || (totalAvailable - drain) >= LANDING_RESERVE_PERCENT
        val sustainableMinutes = when {
            hasSeatPower -> flightDurationMinutes
            drainPerHour <= 0.0 -> flightDurationMinutes
            else -> floor(usable / drainPerHour * 60.0).toInt()
                .coerceIn(0, flightDurationMinutes)
        }
        val chargingRecommended = !hasSeatPower &&
            !batterySafe &&
            durationHours * DRAIN_72HZ_LOW_BRIGHTNESS_PERCENT_PER_HOUR > usable

        val movies = flightDurationMinutes / movieRuntimeMinutes
        val summary = buildString {
            append(if (hasSeatPower) "Seat power: " else "Battery: ")
            append("${refreshRate}Hz at ${brightness}% brightness")
            append(" \u00b7 $movies movie${if (movies == 1) "" else "s"} fit")
            if (chargingRecommended) {
                append(" \u00b7 charge or add a powerbank")
            } else if (hasSeatPower) {
                append(" \u00b7 unlimited cinema")
            } else {
                append(" \u00b7 ~${projectedLanding}% left at landing")
            }
        }

        return MovieMarathonPlan(
            flightDurationMinutes = flightDurationMinutes,
            puckBatteryPercent = battery,
            hasSeatPower = hasSeatPower,
            powerbankWh = powerbankWh?.takeIf { it > 0 },
            powerbankEquivalentPercent = powerbankPct,
            recommendedRefreshRateHz = refreshRate,
            recommendedBrightnessPercent = brightness,
            flightSaverRecommended = flightSaver,
            estimatedDrainPercent = drain,
            projectedLandingBatteryPercent = projectedLanding,
            batterySafeWithReserve = batterySafe,
            chargingRecommended = chargingRecommended,
            sustainableMinutes = sustainableMinutes,
            moviesThatFit = movies,
            movieRuntimeMinutes = movieRuntimeMinutes,
            summary = summary,
        )
    }
}

// ---------------------------------------------------------------------------
// Jet-lag sleep & light-exposure pacer
// ---------------------------------------------------------------------------

/** Jet-lag direction relative to the origin's UTC offset. */
enum class JetLagDirection(val wire: String, val label: String) {
    EASTBOUND("eastbound", "Eastbound"),
    WESTBOUND("westbound", "Westbound"),
    NONE("none", "No shift"),
    ;

    companion object {
        fun fromWire(raw: String?): JetLagDirection? {
            val key = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/** Screen light strategy for a segment of the flight. */
enum class LightExposureMode(
    val wire: String,
    val label: String,
    val colorTempKelvin: Int,
    val maxBrightnessPercent: Int,
) {
    DAY_NEUTRAL("day_neutral", "Daytime neutral", 5000, 65),
    WIND_DOWN_AMBER("wind_down_amber", "Warm amber wind-down", 1850, 35),
    SLEEP_BLACKOUT("sleep_blackout", "Sleep blackout", 0, 0),
    WAKE_BRIGHT("wake_bright", "Bright wake light", 5600, 80),
    ;

    companion object {
        fun fromWire(raw: String?): LightExposureMode? {
            val key = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/** A window of time expressed in minutes elapsed since departure. */
data class RelativeTimeWindow(
    val startMinute: Int,
    val endMinute: Int,
) {
    init {
        require(startMinute >= 0) { "startMinute must be >= 0" }
        require(endMinute >= startMinute) { "endMinute must be >= startMinute" }
    }

    val durationMinutes: Int get() = endMinute - startMinute

    fun contains(minute: Int): Boolean = minute in startMinute until endMinute

    fun overlaps(other: RelativeTimeWindow): Boolean =
        startMinute < other.endMinute && other.startMinute < endMinute
}

/** One contiguous slice of the flight with a screen color/brightness plan. */
data class LightExposureSegment(
    val startMinute: Int,
    val endMinute: Int,
    val mode: LightExposureMode,
) {
    val durationMinutes: Int get() = endMinute - startMinute

    fun contains(minute: Int): Boolean = minute in startMinute until endMinute
}

/** Jet-lag plan computed from origin/destination UTC offsets and flight time. */
data class JetLagPlan(
    val originUtcOffsetMinutes: Int,
    val destinationUtcOffsetMinutes: Int,
    val offsetShiftMinutes: Int,
    val direction: JetLagDirection,
    val jetLagHours: Double,
    val flightDurationMinutes: Int,
    val departureLocalMinutesOfDay: Int,
    val destinationLocalAtDepartureMinutes: Int,
    val destinationLocalAtArrivalMinutes: Int,
    val targetBedtimeLocalMinutes: Int,
    val sleepWindow: RelativeTimeWindow?,
    val amberScreenWindow: RelativeTimeWindow?,
    val wakeLightWindow: RelativeTimeWindow?,
    val lightSegments: List<LightExposureSegment>,
    val advice: String,
    val summary: String,
) {
    val destinationLocalAtDepartureLabel: String
        get() = JetLagPacer.formatClockMinutes(destinationLocalAtDepartureMinutes)

    val destinationLocalAtArrivalLabel: String
        get() = JetLagPacer.formatClockMinutes(destinationLocalAtArrivalMinutes)

    val targetBedtimeLabel: String
        get() = JetLagPacer.formatClockMinutes(targetBedtimeLocalMinutes)
}

/**
 * Computes a destination-aligned sleep window, a warm-amber wind-down and
 * wake light schedule for a flight.
 */
object JetLagPacer {
    const val MINUTES_PER_DAY: Int = 1440
    const val DEFAULT_WAKE_LOCAL_MINUTES: Int = 7 * 60
    const val DEFAULT_TARGET_SLEEP_MINUTES: Int = 450
    const val MIN_SLEEP_WINDOW_MINUTES: Int = 90
    const val SLEEP_ONSET_DELAY_MINUTES: Int = 30
    const val LANDING_BUFFER_MINUTES: Int = 30
    const val AMBER_WIND_DOWN_MINUTES: Int = 120
    const val WAKE_LIGHT_MINUTES: Int = 60
    const val EASTBOUND_BEDTIME_MINUTES: Int = 22 * 60
    const val WESTBOUND_BEDTIME_MINUTES: Int = 23 * 60 + 30
    const val NEUTRAL_BEDTIME_MINUTES: Int = 23 * 60

    private val OFFSET_REGEX = Regex("^(?:UTC|GMT)?\\s*([+-]?)(\\d{1,2})(?::?(\\d{2}))?$", RegexOption.IGNORE_CASE)

    /** Parses offsets like `"+9"`, `"-5"`, `"UTC+05:30"` or `"Z"` into minutes. */
    fun parseUtcOffsetMinutes(raw: String?): Int? {
        val text = raw?.trim() ?: return null
        if (text.isEmpty()) return null
        if (text.equals("Z", ignoreCase = true) || text.equals("UTC", ignoreCase = true) || text.equals("GMT", ignoreCase = true)) {
            return 0
        }
        val match = OFFSET_REGEX.matchEntire(text) ?: return null
        val sign = if (match.groupValues[1] == "-") -1 else 1
        val hours = match.groupValues[2].toIntOrNull() ?: return null
        val minutes = if (match.groupValues[3].isEmpty()) 0 else match.groupValues[3].toIntOrNull() ?: return null
        if (hours > 14 || minutes > 59) return null
        if (hours == 14 && minutes > 0) return null
        val total = sign * (hours * 60 + minutes)
        if (total !in -12 * 60..14 * 60) return null
        return total
    }

    /** Formats minutes-of-day as a zero-padded `HH:mm` clock string. */
    fun formatClockMinutes(minutesOfDay: Int): String {
        val normalized = floorMod(minutesOfDay, MINUTES_PER_DAY)
        val hours = normalized / 60
        val minutes = normalized % 60
        return "${hours.toString().padStart(2, '0')}:${minutes.toString().padStart(2, '0')}"
    }

    /** Default destination bedtime for a given offset shift direction. */
    fun defaultBedtimeLocalMinutes(direction: JetLagDirection): Int = when (direction) {
        JetLagDirection.EASTBOUND -> EASTBOUND_BEDTIME_MINUTES
        JetLagDirection.WESTBOUND -> WESTBOUND_BEDTIME_MINUTES
        JetLagDirection.NONE -> NEUTRAL_BEDTIME_MINUTES
    }

    /**
     * Builds the jet-lag pacing plan.
     *
     * @param departureLocalMinutesOfDay departure clock time in origin local
     *   minutes since midnight (defaults to 18:00 for a typical long-haul).
     */
    fun plan(
        originUtcOffsetMinutes: Int,
        destinationUtcOffsetMinutes: Int,
        flightDurationMinutes: Int,
        departureLocalMinutesOfDay: Int = 18 * 60,
        targetBedtimeLocalMinutes: Int? = null,
        wakeLocalMinutes: Int = DEFAULT_WAKE_LOCAL_MINUTES,
    ): JetLagPlan? {
        if (flightDurationMinutes <= 0) return null
        if (originUtcOffsetMinutes !in -12 * 60..14 * 60) return null
        if (destinationUtcOffsetMinutes !in -12 * 60..14 * 60) return null
        if (wakeLocalMinutes !in 0..MINUTES_PER_DAY) return null

        val shiftMinutes = destinationUtcOffsetMinutes - originUtcOffsetMinutes
        val direction = when {
            shiftMinutes > 0 -> JetLagDirection.EASTBOUND
            shiftMinutes < 0 -> JetLagDirection.WESTBOUND
            else -> JetLagDirection.NONE
        }
        val bedtimeRaw = targetBedtimeLocalMinutes ?: defaultBedtimeLocalMinutes(direction)
        if (bedtimeRaw !in 0 until MINUTES_PER_DAY) return null

        val departureLocal = floorMod(departureLocalMinutesOfDay, MINUTES_PER_DAY)
        val destAtDeparture = floorMod(departureLocal + shiftMinutes, MINUTES_PER_DAY)
        val destAtArrival = (destAtDeparture + flightDurationMinutes) % MINUTES_PER_DAY

        // Determine when (minutes into flight) the passenger should start sleeping.
        val sleepStartRaw = when {
            destAtDeparture >= bedtimeRaw -> SLEEP_ONSET_DELAY_MINUTES
            destAtDeparture < wakeLocalMinutes -> {
                val remainingNight = wakeLocalMinutes - destAtDeparture
                if (remainingNight >= MIN_SLEEP_WINDOW_MINUTES) SLEEP_ONSET_DELAY_MINUTES else null
            }
            else -> floorMod(bedtimeRaw - destAtDeparture, MINUTES_PER_DAY)
        }

        val sleepWindow: RelativeTimeWindow? = if (sleepStartRaw == null) {
            null
        } else {
            val maxByMerge = when {
                destAtDeparture >= bedtimeRaw ->
                    (MINUTES_PER_DAY - destAtDeparture + wakeLocalMinutes) - sleepStartRaw
                destAtDeparture < wakeLocalMinutes ->
                    (wakeLocalMinutes - destAtDeparture) - sleepStartRaw
                else -> DEFAULT_TARGET_SLEEP_MINUTES
            }
            val maxByFlight = flightDurationMinutes - sleepStartRaw - LANDING_BUFFER_MINUTES
            val sleepLength = min(DEFAULT_TARGET_SLEEP_MINUTES, min(maxByMerge, maxByFlight))
            if (sleepStartRaw >= flightDurationMinutes || sleepLength < MIN_SLEEP_WINDOW_MINUTES) {
                null
            } else {
                RelativeTimeWindow(
                    startMinute = sleepStartRaw,
                    endMinute = sleepStartRaw + sleepLength,
                )
            }
        }

        val amberWindow = sleepWindow?.let { sleep ->
            val start = (sleep.startMinute - AMBER_WIND_DOWN_MINUTES).coerceAtLeast(0)
            if (sleep.startMinute > start) {
                RelativeTimeWindow(startMinute = start, endMinute = sleep.startMinute)
            } else {
                null
            }
        }

        val wakeWindow = sleepWindow?.let { sleep ->
            val end = min(flightDurationMinutes, sleep.endMinute + WAKE_LIGHT_MINUTES)
            if (end > sleep.endMinute) {
                RelativeTimeWindow(startMinute = sleep.endMinute, endMinute = end)
            } else {
                null
            }
        }

        val segments = buildLightSegments(
            flightDurationMinutes = flightDurationMinutes,
            amberWindow = amberWindow,
            sleepWindow = sleepWindow,
            wakeWindow = wakeWindow,
        )

        val advice = when (direction) {
            JetLagDirection.EASTBOUND ->
                "Eastbound: advance sleep toward the destination bedtime and seek bright morning light after waking."
            JetLagDirection.WESTBOUND ->
                "Westbound: delay sleep, stay in bright light early, then switch to warm-amber screens before the later bedtime."
            JetLagDirection.NONE ->
                "Minimal time-zone shift: keep a steady sleep window with a warm-amber wind-down."
        }

        val summary = buildString {
            append(direction.label)
            append(" \u00b7 ")
            append(String.format(java.util.Locale.US, "%.1fh", abs(shiftMinutes) / 60.0))
            append(" shift \u00b7 ")
            if (sleepWindow != null) {
                append("sleep ${formatDurationMinutes(sleepWindow.startMinute)}-${formatDurationMinutes(sleepWindow.endMinute)} into flight")
            } else {
                append("no in-flight sleep window")
            }
            if (amberWindow != null) {
                append(" \u00b7 amber from ${formatDurationMinutes(amberWindow.startMinute)}")
            }
        }

        return JetLagPlan(
            originUtcOffsetMinutes = originUtcOffsetMinutes,
            destinationUtcOffsetMinutes = destinationUtcOffsetMinutes,
            offsetShiftMinutes = shiftMinutes,
            direction = direction,
            jetLagHours = abs(shiftMinutes) / 60.0,
            flightDurationMinutes = flightDurationMinutes,
            departureLocalMinutesOfDay = departureLocal,
            destinationLocalAtDepartureMinutes = destAtDeparture,
            destinationLocalAtArrivalMinutes = destAtArrival,
            targetBedtimeLocalMinutes = bedtimeRaw,
            sleepWindow = sleepWindow,
            amberScreenWindow = amberWindow,
            wakeLightWindow = wakeWindow,
            lightSegments = segments,
            advice = advice,
            summary = summary,
        )
    }

    private fun buildLightSegments(
        flightDurationMinutes: Int,
        amberWindow: RelativeTimeWindow?,
        sleepWindow: RelativeTimeWindow?,
        wakeWindow: RelativeTimeWindow?,
    ): List<LightExposureSegment> {
        val boundaries = sortedSetOf(0, flightDurationMinutes)
        amberWindow?.let {
            boundaries += it.startMinute
            boundaries += it.endMinute
        }
        sleepWindow?.let {
            boundaries += it.startMinute
            boundaries += it.endMinute
        }
        wakeWindow?.let {
            boundaries += it.startMinute
            boundaries += it.endMinute
        }
        val points = boundaries.filter { it in 0..flightDurationMinutes }.sorted()
        val segments = mutableListOf<LightExposureSegment>()
        for (index in 0 until points.size - 1) {
            val start = points[index]
            val end = points[index + 1]
            if (end <= start) continue
            val mode = when {
                sleepWindow != null && start >= sleepWindow.startMinute && end <= sleepWindow.endMinute ->
                    LightExposureMode.SLEEP_BLACKOUT
                amberWindow != null && start >= amberWindow.startMinute && end <= amberWindow.endMinute ->
                    LightExposureMode.WIND_DOWN_AMBER
                wakeWindow != null && start >= wakeWindow.startMinute && end <= wakeWindow.endMinute ->
                    LightExposureMode.WAKE_BRIGHT
                else -> LightExposureMode.DAY_NEUTRAL
            }
            segments += LightExposureSegment(start, end, mode)
        }
        return segments
    }

    private fun formatDurationMinutes(minutes: Int): String {
        val hours = minutes / 60
        val mins = minutes % 60
        return "${hours}h${mins.toString().padStart(2, '0')}m"
    }

    private fun floorMod(value: Int, modulus: Int): Int {
        val result = value % modulus
        return if (result < 0) result + modulus else result
    }
}

// ---------------------------------------------------------------------------
// Companion HUD engine
// ---------------------------------------------------------------------------

/** Arrival gate card shown during descent and landing. */
data class ArrivalGateCard(
    val destinationIata: String?,
    val gate: String,
    val destinationLocalTime: String?,
    val title: String,
) {
    val headline: String
        get() = buildString {
            append(destinationIata ?: "Destination")
            append(" \u00b7 Gate ")
            append(gate)
            if (destinationLocalTime != null) {
                append(" \u00b7 ")
                append(destinationLocalTime)
                append(" local")
            }
        }
}

/** Immutable UI/automation state exposed by [FlightCompanionHudEngine]. */
data class FlightCompanionState(
    val boardingPass: BcbpBoardingPass? = null,
    val phase: FlightPhase = FlightPhase.BOARDING,
    val gate: String? = null,
    val arrivalGate: String? = null,
    val movieTitle: String? = null,
    val moviePaused: Boolean = false,
    val movieElapsedMinutes: Int = 0,
    val marathonPlan: MovieMarathonPlan? = null,
    val jetLagPlan: JetLagPlan? = null,
    val flightDurationMinutes: Int? = null,
    val puckBatteryPercent: Int? = null,
    val seatPowerAvailable: Boolean = false,
    val powerbankWh: Int? = null,
    val timezoneSwitched: Boolean = false,
    val arrivalGateCardVisible: Boolean = false,
    val panelCorner: PanelCorner? = null,
    val lastEvent: String? = null,
) {
    val automation: FlightSpatialAutomation get() = phase.automation()

    val passengerName: String? get() = boardingPass?.passengerName
    val seatLabel: String? get() = boardingPass?.seat

    /** Floating gate/seat pill text appropriate to the current phase. */
    val floatingPillText: String?
        get() = when (phase) {
            FlightPhase.BOARDING ->
                "Gate ${gate ?: "--"} \u00b7 Seat ${boardingPass?.seat ?: "--"}"
            FlightPhase.TAXI_TAKEOFF ->
                "Seat ${boardingPass?.seat ?: "--"} \u00b7 Aisle clear for crew"
            FlightPhase.MEAL_SERVICE ->
                "Meal service \u00b7 ${if (movieTitle != null) "Movie paused" else "Panel docked"}"
            else -> null
        }

    /** Arrival gate card, only visible on descent/landing. */
    val arrivalGateCard: ArrivalGateCard?
        get() = if (!arrivalGateCardVisible && !phase.showArrivalGateCard) {
            null
        } else {
            ArrivalGateCard(
                destinationIata = boardingPass?.destination,
                gate = arrivalGate ?: "TBD",
                destinationLocalTime = jetLagPlan?.destinationLocalAtArrivalLabel,
                title = "Welcome to ${boardingPass?.destination ?: "your destination"}",
            )
        }
}

/**
 * Stateful engine for the Airplane Flight Companion HUD.
 *
 * Drives phase-based spatial automation, boarding pass scanning, battery /
 * movie-marathon planning, jet-lag pacing and movie playback state through a
 * single [StateFlow].
 */
class FlightCompanionHudEngine(
    initialPhase: FlightPhase = FlightPhase.BOARDING,
) {
    private val _state = MutableStateFlow(
        FlightCompanionState(
            phase = initialPhase,
            timezoneSwitched = initialPhase.switchToDestinationTimezone,
            arrivalGateCardVisible = initialPhase.showArrivalGateCard,
            panelCorner = if (initialPhase.shrinkPanelToCorner) PanelCorner.UPPER_RIGHT else null,
        ),
    )

    val state: StateFlow<FlightCompanionState> = _state.asStateFlow()

    /** Parses and scans a BCBP string; keeps prior state on parse failure. */
    fun scanBoardingPass(raw: String?): BcbpBoardingPass? {
        val parsed = BcbpBoardingPassParser.parse(raw) ?: return null
        _state.update { current ->
            current.copy(boardingPass = parsed, lastEvent = "boarding_pass_scanned")
        }
        return parsed
    }

    fun setGate(gate: String?): FlightCompanionState {
        val normalized = gate?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        _state.update { it.copy(gate = normalized, lastEvent = "gate_updated") }
        return _state.value
    }

    fun setArrivalGate(gate: String?): FlightCompanionState {
        val normalized = gate?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        _state.update { it.copy(arrivalGate = normalized, lastEvent = "arrival_gate_updated") }
        return _state.value
    }

    /** Transitions phases and applies all spatial automation side effects. */
    fun setPhase(phase: FlightPhase): FlightCompanionState {
        _state.update { current ->
            val autoPausedFromMeal = current.phase == FlightPhase.MEAL_SERVICE && current.moviePaused
            val paused = when {
                phase.pauseMovieOnEntry -> true
                phase == FlightPhase.CRUISE_CINEMA && autoPausedFromMeal -> false
                else -> current.moviePaused
            }
            current.copy(
                phase = phase,
                moviePaused = paused,
                panelCorner = if (phase.shrinkPanelToCorner) PanelCorner.UPPER_RIGHT else null,
                timezoneSwitched = current.timezoneSwitched || phase.switchToDestinationTimezone,
                arrivalGateCardVisible = phase.showArrivalGateCard,
                lastEvent = "phase_${phase.wire}",
            )
        }
        return _state.value
    }

    /** Single-pinch meal-service shortcut: clear lenses, pause movie, dock panel. */
    fun enterMealServiceByPinch(): FlightCompanionState = setPhase(FlightPhase.MEAL_SERVICE)

    /** Restores cruise cinema after meal service (resumes auto-paused movie). */
    fun restoreCruiseAfterMeal(): FlightCompanionState = setPhase(FlightPhase.CRUISE_CINEMA)

    /** Plans long-haul battery, refresh rate, brightness and movie count. */
    fun configureFlight(
        flightDuration: String,
        puckBatteryPercent: Int,
        hasSeatPower: Boolean = false,
        powerbankWh: Int? = null,
    ): MovieMarathonPlan? {
        val minutes = LongHaulBatteryPlanner.parseDurationMinutes(flightDuration) ?: return null
        val plan = LongHaulBatteryPlanner.plan(
            flightDurationMinutes = minutes,
            puckBatteryPercent = puckBatteryPercent,
            hasSeatPower = hasSeatPower,
            powerbankWh = powerbankWh,
        ) ?: return null
        _state.update { current ->
            current.copy(
                marathonPlan = plan,
                flightDurationMinutes = plan.flightDurationMinutes,
                puckBatteryPercent = plan.puckBatteryPercent,
                seatPowerAvailable = plan.hasSeatPower,
                powerbankWh = plan.powerbankWh,
                lastEvent = "marathon_planned",
            )
        }
        return plan
    }

    /** Plans jet lag using numeric minute offsets and the configured flight. */
    fun planJetLag(
        originUtcOffsetMinutes: Int,
        destinationUtcOffsetMinutes: Int,
        departureLocalMinutesOfDay: Int = 18 * 60,
        flightDurationMinutes: Int? = null,
        targetBedtimeLocalMinutes: Int? = null,
    ): JetLagPlan? {
        val duration = flightDurationMinutes ?: _state.value.flightDurationMinutes ?: return null
        val plan = JetLagPacer.plan(
            originUtcOffsetMinutes = originUtcOffsetMinutes,
            destinationUtcOffsetMinutes = destinationUtcOffsetMinutes,
            flightDurationMinutes = duration,
            departureLocalMinutesOfDay = departureLocalMinutesOfDay,
            targetBedtimeLocalMinutes = targetBedtimeLocalMinutes,
        ) ?: return null
        _state.update { current ->
            current.copy(
                jetLagPlan = plan,
                flightDurationMinutes = duration,
                lastEvent = "jetlag_planned",
            )
        }
        return plan
    }

    /** Convenience overload accepting string offsets like `"UTC-5"` and `"+9"`. */
    fun planJetLag(
        originOffset: String,
        destinationOffset: String,
        departureLocalMinutesOfDay: Int = 18 * 60,
        flightDurationMinutes: Int? = null,
        targetBedtimeLocalMinutes: Int? = null,
    ): JetLagPlan? {
        val origin = JetLagPacer.parseUtcOffsetMinutes(originOffset) ?: return null
        val destination = JetLagPacer.parseUtcOffsetMinutes(destinationOffset) ?: return null
        return planJetLag(
            originUtcOffsetMinutes = origin,
            destinationUtcOffsetMinutes = destination,
            departureLocalMinutesOfDay = departureLocalMinutesOfDay,
            flightDurationMinutes = flightDurationMinutes,
            targetBedtimeLocalMinutes = targetBedtimeLocalMinutes,
        )
    }

    fun startMovie(title: String, elapsedMinutes: Int = 0): Boolean {
        val clean = title.trim()
        if (clean.isEmpty()) return false
        _state.update {
            it.copy(
                movieTitle = clean,
                moviePaused = false,
                movieElapsedMinutes = elapsedMinutes.coerceAtLeast(0),
                lastEvent = "movie_started",
            )
        }
        return true
    }

    fun pauseMovie(): FlightCompanionState {
        _state.update { current ->
            if (current.movieTitle == null) current
            else current.copy(moviePaused = true, lastEvent = "movie_paused")
        }
        return _state.value
    }

    fun resumeMovie(): FlightCompanionState {
        _state.update { current ->
            if (current.movieTitle == null) current
            else current.copy(moviePaused = false, lastEvent = "movie_resumed")
        }
        return _state.value
    }

    fun advanceMovie(minutes: Int): FlightCompanionState {
        if (minutes <= 0) return _state.value
        _state.update { current ->
            if (current.movieTitle == null || current.moviePaused) current
            else current.copy(movieElapsedMinutes = current.movieElapsedMinutes + minutes)
        }
        return _state.value
    }

    fun endMovie(): FlightCompanionState {
        _state.update {
            it.copy(
                movieTitle = null,
                moviePaused = false,
                movieElapsedMinutes = 0,
                lastEvent = "movie_ended",
            )
        }
        return _state.value
    }

    fun reset() {
        _state.value = FlightCompanionState()
    }

    /** Convenience factory for tests / previews with a scanned pass. */
    fun loadDemoBoardingPass(raw: String): FlightCompanionState {
        scanBoardingPass(raw)
        return _state.value
    }
}
