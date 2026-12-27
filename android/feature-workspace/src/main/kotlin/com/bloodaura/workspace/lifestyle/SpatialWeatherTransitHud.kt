package com.bloodaura.workspace.lifestyle

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

// ─────────────────────────────────────────────────────────────────────────────
// Weather models
// ─────────────────────────────────────────────────────────────────────────────

/** Normalized weather condition mapped from WMO weather interpretation codes. */
@Serializable
enum class WeatherCondition(
    val wire: String,
    val label: String,
    /** How much direct sky/solar brightness this condition lets through (0..1). */
    val glareFactor: Double,
) {
    @SerialName("clear")
    CLEAR("clear", "Clear", 1.0),

    @SerialName("partly_cloudy")
    PARTLY_CLOUDY("partly_cloudy", "Partly Cloudy", 0.78),

    @SerialName("overcast")
    OVERCAST("overcast", "Overcast", 0.35),

    @SerialName("fog")
    FOG("fog", "Fog", 0.22),

    @SerialName("drizzle")
    DRIZZLE("drizzle", "Drizzle", 0.30),

    @SerialName("rain")
    RAIN("rain", "Rain", 0.22),

    @SerialName("snow")
    SNOW("snow", "Snow", 0.72),

    @SerialName("thunderstorm")
    THUNDERSTORM("thunderstorm", "Thunderstorm", 0.15),
    ;

    val isPrecipitation: Boolean
        get() = this == DRIZZLE || this == RAIN || this == SNOW || this == THUNDERSTORM

    val isSevere: Boolean
        get() = this == THUNDERSTORM || this == SNOW

    companion object {
        /** Maps an Open-Meteo / WMO weather interpretation code to a condition. */
        fun fromWmoCode(code: Int): WeatherCondition = when (code) {
            0 -> CLEAR
            1, 2 -> PARTLY_CLOUDY
            3 -> OVERCAST
            45, 48 -> FOG
            51, 53, 55, 56, 57 -> DRIZZLE
            61, 63, 65, 66, 67, 80, 81, 82 -> RAIN
            71, 73, 75, 77, 85, 86 -> SNOW
            95, 96, 99 -> THUNDERSTORM
            else -> when {
                code in 50..59 -> DRIZZLE
                code in 60..69 -> RAIN
                code in 70..79 -> SNOW
                code in 80..82 -> RAIN
                code in 85..86 -> SNOW
                code in 95..99 -> THUNDERSTORM
                else -> OVERCAST
            }
        }

        fun fromWire(raw: String?): WeatherCondition? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/** One point in the hourly forecast strip. */
@Serializable
data class HourlyForecast(
    val epochMs: Long = 0L,
    val tempC: Double = 0.0,
    val condition: WeatherCondition = WeatherCondition.CLEAR,
    val precipitationProbabilityPct: Int = 0,
    val windKph: Double = 0.0,
)

/** A weather alert/warning included alongside a forecast. */
@Serializable
data class WeatherAlert(
    val event: String = "",
    val headline: String = "",
    val severity: String = "Moderate",
    val description: String = "",
    val startsEpochMs: Long = 0L,
    val endsEpochMs: Long = 0L,
) {
    val displayTitle: String
        get() = headline.trim().ifEmpty { event.trim() }.ifEmpty { "Weather alert" }

    val isSevere: Boolean
        get() = severity.trim().lowercase() in setOf("severe", "extreme", "warning")
}

/**
 * Normalized weather snapshot rendered on the floating spatial weather card
 * and consumed by [SunGlareAdvisor].
 */
@Serializable
data class WeatherSnapshot(
    val locationName: String = "",
    val tempC: Double = 0.0,
    val feelsLikeC: Double = 0.0,
    val humidityPct: Int = 0,
    val windKph: Double = 0.0,
    val uvIndex: Double = 0.0,
    val condition: WeatherCondition = WeatherCondition.CLEAR,
    val visibilityKm: Double = 10.0,
    val sunriseEpochMs: Long = 0L,
    val sunsetEpochMs: Long = 0L,
    val hourlyForecast: List<HourlyForecast> = emptyList(),
    val alerts: List<WeatherAlert> = emptyList(),
) {
    val hasAlerts: Boolean get() = alerts.isNotEmpty()

    /** True while [nowEpochMs] is inside the sunrise→sunset window. */
    fun isDaytime(nowEpochMs: Long): Boolean {
        if (sunriseEpochMs > 0L && sunsetEpochMs > sunriseEpochMs) {
            return nowEpochMs >= sunriseEpochMs && nowEpochMs < sunsetEpochMs
        }
        return true
    }

    /**
     * Fraction of the daylight window elapsed, 0 at sunrise → 1 at sunset.
     * Falls back to 0.5 (assumed midday) when no solar window is available.
     */
    fun sunlightFraction(nowEpochMs: Long): Double {
        if (sunriseEpochMs <= 0L || sunsetEpochMs <= sunriseEpochMs) return 0.5
        val span = (sunsetEpochMs - sunriseEpochMs).toDouble()
        return ((nowEpochMs - sunriseEpochMs).toDouble() / span).coerceIn(0.0, 1.0)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Open-Meteo JSON parser
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Pure kotlinx.serialization JSON parser for standard Open-Meteo forecast
 * responses (`current` + `hourly` + `daily` + optional `alerts`), with legacy
 * `current_weather` responses supported as well.
 */
object OpenMeteoWeatherParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun parse(payload: String, locationNameOverride: String? = null): WeatherSnapshot {
        return parseOrNull(payload, locationNameOverride)
            ?: throw IllegalArgumentException("Malformed or unsupported Open-Meteo weather JSON")
    }

    fun parseOrNull(payload: String, locationNameOverride: String? = null): WeatherSnapshot? {
        val trimmed = payload.trim()
        if (trimmed.isEmpty()) return null
        val root = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() as? JsonObject
            ?: return null
        return runCatching { buildSnapshot(root, locationNameOverride) }.getOrNull()
    }

    /** Builds a request URL for a standard Open-Meteo forecast payload. */
    fun buildRequestUrl(
        latitude: Double,
        longitude: Double,
        temperatureUnitFahrenheit: Boolean = false,
        windSpeedUnitMph: Boolean = false,
    ): String {
        val tempUnit = if (temperatureUnitFahrenheit) "fahrenheit" else "celsius"
        val windUnit = if (windSpeedUnitMph) "mph" else "kmh"
        return "https://api.open-meteo.com/v1/forecast" +
            "?latitude=$latitude&longitude=$longitude" +
            "&current=temperature_2m,apparent_temperature,relative_humidity_2m,wind_speed_10m,weather_code,uv_index,visibility" +
            "&hourly=temperature_2m,weather_code,precipitation_probability,wind_speed_10m" +
            "&daily=sunrise,sunset&timezone=auto" +
            "&temperature_unit=$tempUnit&wind_speed_unit=$windUnit"
    }

    private fun buildSnapshot(root: JsonObject, locationNameOverride: String?): WeatherSnapshot? {
        val current = root["current"] as? JsonObject
        val legacyCurrent = root["current_weather"] as? JsonObject
        val hourly = root["hourly"] as? JsonObject
        if (current == null && legacyCurrent == null && hourly == null) return null

        val utcOffsetSeconds = root.intField("utc_offset_seconds") ?: 0
        val currentTimeMs = parseOpenMeteoTime(
            current?.stringField("time")
                ?: legacyCurrent?.stringField("time")
                ?: root.stringField("current_time"),
            utcOffsetSeconds,
        )

        val hourlyTimes = hourly?.arrayField("time")?.stringValues()
            ?.map { parseOpenMeteoTime(it, utcOffsetSeconds) }
            .orEmpty()
        val hourlyTemps = hourly?.arrayField("temperature_2m")?.doubleValues().orEmpty()
            .ifEmpty { hourly?.arrayField("temperature")?.doubleValues().orEmpty() }
        val hourlyCodes = hourly?.arrayField("weather_code")?.intValues().orEmpty()
            .ifEmpty { hourly?.arrayField("weathercode")?.intValues().orEmpty() }
        val hourlyUv = hourly?.arrayField("uv_index")?.doubleValues().orEmpty()
        val hourlyWind = hourly?.arrayField("wind_speed_10m")?.doubleValues().orEmpty()
            .ifEmpty { hourly?.arrayField("windspeed")?.doubleValues().orEmpty() }
        val hourlyVisibility = hourly?.arrayField("visibility")?.doubleValues().orEmpty()
        val hourlyPrecip = hourly?.arrayField("precipitation_probability")?.doubleValues().orEmpty()

        val referenceIndex = pickHourlyIndex(hourlyTimes, currentTimeMs)
        val primaryCurrent = current ?: legacyCurrent

        val tempC = primaryCurrent?.doubleField("temperature_2m")
            ?: primaryCurrent?.doubleField("temperature")
            ?: primaryCurrent?.doubleField("temp_c")
            ?: hourlyTemps.getOrNull(referenceIndex)
            ?: 0.0
        val feelsLikeC = primaryCurrent?.doubleField("apparent_temperature")
            ?: primaryCurrent?.doubleField("feels_like")
            ?: tempC
        val humidityPct = primaryCurrent?.intField("relative_humidity_2m")
            ?: primaryCurrent?.intField("humidity")
            ?: 0
        val windKph = primaryCurrent?.doubleField("wind_speed_10m")
            ?: primaryCurrent?.doubleField("windspeed")
            ?: hourlyWind.getOrNull(referenceIndex)
            ?: 0.0
        val uvIndex = primaryCurrent?.doubleField("uv_index")
            ?: primaryCurrent?.doubleField("uv")
            ?: hourlyUv.getOrNull(referenceIndex)
            ?: root.doubleField("uv_index")
            ?: 0.0
        val code = primaryCurrent?.intField("weather_code")
            ?: primaryCurrent?.intField("weathercode")
            ?: hourlyCodes.getOrNull(referenceIndex)
            ?: 0
        val condition = WeatherCondition.fromWmoCode(code)
        val visibilityMeters = primaryCurrent?.doubleField("visibility")
            ?: hourlyVisibility.getOrNull(referenceIndex)
            ?: 10_000.0
        val visibilityKm = if (visibilityMeters < 0.0) {
            10.0
        } else {
            (visibilityMeters / 100.0).roundToInt() / 10.0
        }

        val daily = root["daily"] as? JsonObject
        val sunriseRaw = daily?.arrayField("sunrise")?.stringValues()?.firstOrNull()
            ?: root.stringField("sunrise")
        val sunsetRaw = daily?.arrayField("sunset")?.stringValues()?.firstOrNull()
            ?: root.stringField("sunset")
        val sunriseEpochMs = parseOpenMeteoTime(sunriseRaw, utcOffsetSeconds)
        val sunsetEpochMs = parseOpenMeteoTime(sunsetRaw, utcOffsetSeconds)

        val hourlyForecast = buildList {
            for (index in hourlyTimes.indices) {
                val epochMs = hourlyTimes[index]
                if (epochMs <= 0L) continue
                val hourTemp = hourlyTemps.getOrNull(index) ?: tempC
                val hourCondition = hourlyCodes.getOrNull(index)?.let { codeValue ->
                    WeatherCondition.fromWmoCode(codeValue)
                } ?: condition
                add(
                    HourlyForecast(
                        epochMs = epochMs,
                        tempC = hourTemp,
                        condition = hourCondition,
                        precipitationProbabilityPct = (hourlyPrecip.getOrNull(index) ?: 0.0)
                            .roundToInt()
                            .coerceIn(0, 100),
                        windKph = hourlyWind.getOrNull(index) ?: 0.0,
                    ),
                )
            }
        }

        val locationName = locationNameOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: root.stringField("location_name")?.trim()?.takeIf { it.isNotEmpty() }
            ?: root.stringField("name")?.trim()?.takeIf { it.isNotEmpty() }
            ?: root.stringField("city")?.trim()?.takeIf { it.isNotEmpty() }
            ?: timezoneToLocation(root.stringField("timezone"))
            ?: "Current Location"

        return WeatherSnapshot(
            locationName = locationName,
            tempC = tempC,
            feelsLikeC = feelsLikeC,
            humidityPct = humidityPct.coerceIn(0, 100),
            windKph = windKph.coerceAtLeast(0.0),
            uvIndex = uvIndex.coerceAtLeast(0.0),
            condition = condition,
            visibilityKm = visibilityKm,
            sunriseEpochMs = sunriseEpochMs,
            sunsetEpochMs = sunsetEpochMs,
            hourlyForecast = hourlyForecast,
            alerts = parseAlerts(root, utcOffsetSeconds),
        )
    }

    private fun pickHourlyIndex(times: List<Long>, currentTimeMs: Long): Int {
        if (times.isEmpty()) return -1
        if (currentTimeMs <= 0L) return 0
        val exactOrNext = times.indexOfFirst { it >= currentTimeMs }
        return when {
            exactOrNext >= 0 -> exactOrNext
            else -> times.lastIndex
        }
    }

    private fun parseAlerts(root: JsonObject, utcOffsetSeconds: Int): List<WeatherAlert> {
        val raw = root["alerts"] ?: return emptyList()
        val array: JsonArray = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["alerts"] as? JsonArray)
                ?: (raw["alert"] as? JsonArray)
                ?: return emptyList()
            else -> return emptyList()
        }
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val event = obj.stringField("event")
                ?: obj.stringField("title")
                ?: obj.stringField("headline")
                ?: ""
            val headline = obj.stringField("headline") ?: event
            val severity = obj.stringField("severity") ?: "Moderate"
            val description = obj.stringField("description")
                ?: obj.stringField("instruction")
                ?: ""
            val starts = parseOpenMeteoTime(
                obj.stringField("starts") ?: obj.stringField("onset") ?: obj.stringField("start"),
                utcOffsetSeconds,
            )
            val ends = parseOpenMeteoTime(
                obj.stringField("ends") ?: obj.stringField("expires") ?: obj.stringField("end"),
                utcOffsetSeconds,
            )
            if (event.isBlank() && headline.isBlank() && description.isBlank()) {
                null
            } else {
                WeatherAlert(
                    event = event,
                    headline = headline,
                    severity = severity,
                    description = description,
                    startsEpochMs = starts,
                    endsEpochMs = ends,
                )
            }
        }
    }

    private fun timezoneToLocation(timezone: String?): String? {
        val raw = timezone?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("auto", ignoreCase = true) || raw.equals("GMT", ignoreCase = true)) {
            return null
        }
        val tail = raw.substringAfterLast('/').replace('_', ' ').trim()
        return tail.takeIf { it.isNotEmpty() }
    }

    /**
     * Parses Open-Meteo naive local ISO timestamps (`2026-06-21T13:00`) using
     * the response's `utc_offset_seconds`, plus numeric epochs and strings with
     * `Z` or an explicit numeric offset.
     */
    internal fun parseOpenMeteoTime(raw: String?, utcOffsetSeconds: Int): Long {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value.equals("null", ignoreCase = true)) return 0L
        value.toLongOrNull()?.let { numeric ->
            return if (abs(numeric) < 100_000_000_000L) numeric * 1000L else numeric
        }
        val direct = runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
        if (direct != null) return direct
        val offsetParsed = runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()
        if (offsetParsed != null) return offsetParsed
        val localParsed = runCatching {
            val normalized = if (value.length == 16) "$value:00" else value
            LocalDateTime.parse(normalized)
                .toInstant(ZoneOffset.ofTotalSeconds(utcOffsetSeconds))
                .toEpochMilli()
        }.getOrNull()
        if (localParsed != null) return localParsed
        return runCatching {
            LocalDate.parse(value)
                .atStartOfDay()
                .toInstant(ZoneOffset.ofTotalSeconds(utcOffsetSeconds))
                .toEpochMilli()
        }.getOrDefault(0L)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// JSON field helpers
// ─────────────────────────────────────────────────────────────────────────────

private fun JsonObject.arrayField(key: String): JsonArray? = this[key] as? JsonArray

private fun JsonObject.stringField(vararg keys: String): String? {
    for (key in keys) {
        val element = this[key] ?: continue
        if (element is JsonNull) continue
        val primitive = element as? JsonPrimitive ?: continue
        val content = primitive.content
        if (content.isNotEmpty() && !content.equals("null", ignoreCase = true)) return content
    }
    return null
}

private fun JsonObject.doubleField(vararg keys: String): Double? {
    for (key in keys) {
        val element = this[key] ?: continue
        if (element is JsonNull) continue
        val primitive = element as? JsonPrimitive ?: continue
        primitive.content.toDoubleOrNull()?.let { return it }
    }
    return null
}

private fun JsonObject.intField(vararg keys: String): Int? {
    for (key in keys) {
        val value = doubleField(key) ?: continue
        return value.roundToInt()
    }
    return null
}

private fun JsonArray.stringValues(): List<String> = mapNotNull { element ->
    if (element is JsonNull) return@mapNotNull null
    (element as? JsonPrimitive)?.content
}

private fun JsonArray.doubleValues(): List<Double> = mapNotNull { element ->
    if (element is JsonNull) return@mapNotNull null
    val primitive = element as? JsonPrimitive ?: return@mapNotNull null
    primitive.content.toDoubleOrNull()
}

private fun JsonArray.intValues(): List<Int> = mapNotNull { element ->
    if (element is JsonNull) return@mapNotNull null
    val primitive = element as? JsonPrimitive ?: return@mapNotNull null
    primitive.content.toDoubleOrNull()?.roundToInt()
}

// ─────────────────────────────────────────────────────────────────────────────
// Units & formatting
// ─────────────────────────────────────────────────────────────────────────────

@Serializable
enum class TemperatureUnit(val label: String, val symbol: String) {
    CELSIUS("Celsius", "°C"),
    FAHRENHEIT("Fahrenheit", "°F"),
}

@Serializable
enum class WindSpeedUnit(val label: String, val symbol: String) {
    KPH("Kilometers per hour", "km/h"),
    MPH("Miles per hour", "mph"),
}

/** °C/°F and km/h↔mph conversions plus HUD + NeuTTS formatting helpers. */
object WeatherUnits {
    private const val KM_PER_MILE = 1.609344
    private const val KPH_PER_MPH = 1.609344

    fun cToF(celsius: Double): Double = celsius * 9.0 / 5.0 + 32.0

    fun fToC(fahrenheit: Double): Double = (fahrenheit - 32.0) * 5.0 / 9.0

    fun kphToMph(kph: Double): Double = kph / KPH_PER_MPH

    fun mphToKph(mph: Double): Double = mph * KPH_PER_MPH

    fun kmToMiles(km: Double): Double = km / KM_PER_MILE

    fun milesToKm(miles: Double): Double = miles * KM_PER_MILE

    fun formatTemperature(celsius: Double, unit: TemperatureUnit = TemperatureUnit.CELSIUS): String {
        val converted = temperatureIn(celsius, unit)
        val rounded = converted.roundToInt()
        val normalized = if (rounded == 0) 0 else rounded
        return "$normalized${unit.symbol}"
    }

    fun spokenTemperature(celsius: Double, unit: TemperatureUnit = TemperatureUnit.CELSIUS): String {
        val rounded = temperatureIn(celsius, unit).roundToInt()
        val unitWord = if (unit == TemperatureUnit.CELSIUS) "Celsius" else "Fahrenheit"
        return if (rounded < 0) {
            "minus ${abs(rounded)} degrees $unitWord"
        } else {
            "$rounded degrees $unitWord"
        }
    }

    fun formatWind(kph: Double, unit: WindSpeedUnit = WindSpeedUnit.KPH): String {
        val converted = windIn(kph, unit)
        val rounded = converted.roundToInt()
        val normalized = if (rounded == 0) 0 else rounded
        return "$normalized ${unit.symbol}"
    }

    fun spokenWindSpeed(kph: Double, unit: WindSpeedUnit = WindSpeedUnit.KPH): String {
        val rounded = windIn(kph, unit).roundToInt()
        val unitWord = if (unit == WindSpeedUnit.KPH) "kilometers per hour" else "miles per hour"
        return "$rounded $unitWord"
    }

    fun formatVisibility(km: Double, imperial: Boolean = false): String {
        return if (imperial) {
            "${oneDecimal(kmToMiles(km))} mi"
        } else {
            "${oneDecimal(km)} km"
        }
    }

    fun spokenVisibility(km: Double, imperial: Boolean = false): String {
        return if (imperial) {
            val miles = oneDecimal(kmToMiles(km))
            "$miles ${if (miles == "1") "mile" else "miles"}"
        } else {
            val kilometers = oneDecimal(km)
            "$kilometers ${if (kilometers == "1") "kilometer" else "kilometers"}"
        }
    }

    fun formatUvValue(uvIndex: Double): String = oneDecimal(uvIndex.coerceAtLeast(0.0))

    fun uvCategory(uvIndex: Double): String = when {
        uvIndex < 3.0 -> "Low"
        uvIndex < 6.0 -> "Moderate"
        uvIndex < 8.0 -> "High"
        uvIndex < 11.0 -> "Very High"
        else -> "Extreme"
    }

    fun formatUv(uvIndex: Double): String {
        val clamped = uvIndex.coerceAtLeast(0.0)
        return "UV ${formatUvValue(clamped)} (${uvCategory(clamped)})"
    }

    private fun temperatureIn(celsius: Double, unit: TemperatureUnit): Double {
        return if (unit == TemperatureUnit.CELSIUS) celsius else cToF(celsius)
    }

    private fun windIn(kph: Double, unit: WindSpeedUnit): Double {
        return if (unit == WindSpeedUnit.KPH) kph else kphToMph(kph)
    }

    private fun oneDecimal(value: Double): String {
        val finite = if (value.isFinite()) value else 0.0
        val scaled = (finite * 10.0).roundToInt()
        val whole = scaled / 10
        val fraction = abs(scaled % 10)
        return if (fraction == 0) whole.toString() else "$whole.$fraction"
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Optical sun-glare & electrochromic advisor
// ─────────────────────────────────────────────────────────────────────────────

@Serializable
enum class GlareRisk(val label: String, val rank: Int) {
    NONE("None", 0),
    LOW("Low", 1),
    MODERATE("Moderate", 2),
    HIGH("High", 3),
    EXTREME("Extreme", 4),
}

/**
 * Optometry-safe guidance for the electrochromic film and Micro-OLED panel.
 * [dimmingLevel] is always clamped to 0..3 (walking-safe range) so the wearer
 * never loses pedestrian peripheral vision.
 */
@Serializable
data class SunGlareAdvisory(
    val risk: GlareRisk = GlareRisk.NONE,
    val dimmingLevel: Int = 0,
    val microOledNitBoost: Int = 0,
    val recommendedMicroOledNits: Int = SunGlareAdvisor.BASE_MICRO_OLED_NITS,
    val isDaytime: Boolean = true,
    val solarHeightFraction: Double = 0.0,
    val uvIndex: Double = 0.0,
    val summary: String = "",
    val caution: String? = null,
) {
    val walkingSafe: Boolean
        get() = dimmingLevel in 0..SunGlareAdvisor.MAX_WALKING_DIMMING_LEVEL

    val dimmingLabel: String
        get() = when (dimmingLevel) {
            0 -> "Clear Passthrough"
            1 -> "Light Tint"
            2 -> "Medium Tint"
            else -> "Walking-Safe Max Tint"
        }
}

/** Combines condition, UV index and the sunrise/sunset window into HUD advice. */
object SunGlareAdvisor {
    const val MAX_WALKING_DIMMING_LEVEL: Int = 3
    const val BASE_MICRO_OLED_NITS: Int = 800
    const val MAX_MICRO_OLED_NIT_BOOST: Int = 600

    fun evaluate(snapshot: WeatherSnapshot, nowEpochMs: Long): SunGlareAdvisory {
        val daytime = snapshot.isDaytime(nowEpochMs)
        if (!daytime) {
            return SunGlareAdvisory(
                risk = GlareRisk.NONE,
                dimmingLevel = 0,
                microOledNitBoost = 0,
                recommendedMicroOledNits = BASE_MICRO_OLED_NITS,
                isDaytime = false,
                solarHeightFraction = 0.0,
                uvIndex = snapshot.uvIndex,
                summary = "After sunset: keep electrochromic passthrough clear at level 0 and standard " +
                    "$BASE_MICRO_OLED_NITS nit Micro-OLED brightness.",
                caution = nightCaution(snapshot),
            )
        }

        val progress = snapshot.sunlightFraction(nowEpochMs).coerceIn(0.0, 1.0)
        val solarHeight = sin(PI * progress).coerceIn(0.0, 1.0)
        val brightness = snapshot.condition.glareFactor.coerceIn(0.0, 1.0)
        val uvScore = (snapshot.uvIndex.coerceAtLeast(0.0) / 11.0).coerceIn(0.0, 1.0)

        val glareScore = (
            brightness * (0.35 + 0.65 * solarHeight) * 0.65 +
                uvScore * 0.35
            ).coerceIn(0.0, 1.0)

        val risk = when {
            glareScore >= 0.78 -> GlareRisk.EXTREME
            glareScore >= 0.55 -> GlareRisk.HIGH
            glareScore >= 0.32 -> GlareRisk.MODERATE
            glareScore >= 0.12 -> GlareRisk.LOW
            else -> GlareRisk.NONE
        }
        val dimmingLevel = when {
            glareScore < 0.18 -> 0
            glareScore < 0.42 -> 1
            glareScore < 0.68 -> 2
            else -> 3
        }.coerceIn(0, MAX_WALKING_DIMMING_LEVEL)
        val nitBoost = if (glareScore <= 0.0) {
            0
        } else {
            (glareScore * MAX_MICRO_OLED_NIT_BOOST).roundToInt()
                .coerceIn(0, MAX_MICRO_OLED_NIT_BOOST)
        }
        val totalNits = (BASE_MICRO_OLED_NITS + nitBoost)
            .coerceAtMost(BASE_MICRO_OLED_NITS + MAX_MICRO_OLED_NIT_BOOST)

        val caution = when {
            snapshot.visibilityKm < 2.0 ->
                "Low visibility: keep tint light and rely on spatial audio cues."
            snapshot.condition == WeatherCondition.THUNDERSTORM ->
                "Thunderstorm overhead: seek shelter and keep passthrough clear."
            snapshot.condition == WeatherCondition.SNOW && solarHeight > 0.35 ->
                "Snow reflection amplifies glare: keep the walking-safe tint at maximum."
            snapshot.uvIndex >= 8.0 ->
                "Very high UV: shade your eyes and reapply sunscreen."
            else -> null
        }

        val conditionLabel = snapshot.condition.label.lowercase()
        val summary = "Daytime $conditionLabel glare risk is ${risk.label.lowercase()}. " +
            "Set electrochromic dimming to level $dimmingLevel (walking-safe 0-$MAX_WALKING_DIMMING_LEVEL) " +
            "with a $nitBoost nit Micro-OLED boost ($totalNits nits total)."

        return SunGlareAdvisory(
            risk = risk,
            dimmingLevel = dimmingLevel,
            microOledNitBoost = nitBoost,
            recommendedMicroOledNits = totalNits,
            isDaytime = true,
            solarHeightFraction = solarHeight,
            uvIndex = snapshot.uvIndex,
            summary = summary,
            caution = caution,
        )
    }

    private fun nightCaution(snapshot: WeatherSnapshot): String? = when {
        snapshot.visibilityKm < 2.0 ->
            "Low nighttime visibility: keep passthrough clear and watch for traffic."
        snapshot.condition == WeatherCondition.THUNDERSTORM ->
            "Thunderstorm after dark: stay weather aware and keep passthrough clear."
        else -> null
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Live commute transit departure board
// ─────────────────────────────────────────────────────────────────────────────

@Serializable
enum class TransitStatus(val label: String) {
    @SerialName("ON_TIME")
    ON_TIME("On time"),

    @SerialName("DELAYED")
    DELAYED("Delayed"),

    @SerialName("CANCELLED")
    CANCELLED("Cancelled"),

    @SerialName("BOARDING")
    BOARDING("Boarding"),
}

/** One train, subway, bus or ferry departure on the live stop board. */
@Serializable
data class TransitDeparture(
    val line: String = "",
    val headsign: String = "",
    val platform: String = "",
    val scheduledEpochMs: Long = 0L,
    val estimatedEpochMs: Long = 0L,
    val status: TransitStatus = TransitStatus.ON_TIME,
) {
    /** Live estimate when available; otherwise the scheduled time. */
    val effectiveEpochMs: Long
        get() = if (estimatedEpochMs > 0L) estimatedEpochMs else scheduledEpochMs

    val hasLiveEstimate: Boolean
        get() = estimatedEpochMs > 0L

    /** Real-time slip in whole minutes; early or cancelled service reports 0. */
    val delayMinutes: Int
        get() {
            if (status == TransitStatus.CANCELLED) return 0
            if (estimatedEpochMs <= 0L || scheduledEpochMs <= 0L) return 0
            val delta = estimatedEpochMs - scheduledEpochMs
            if (delta <= 0L) return 0
            return (delta.toDouble() / 60_000.0).roundToInt().coerceAtLeast(0)
        }

    val isDelayed: Boolean
        get() = delayMinutes > 0 || status == TransitStatus.DELAYED

    /** Human board status, e.g. `Delayed 4 min` or `Boarding`. */
    val statusLabel: String
        get() = when (status) {
            TransitStatus.CANCELLED -> "Cancelled"
            TransitStatus.BOARDING -> if (delayMinutes > 0) {
                "Boarding +$delayMinutes min"
            } else {
                "Boarding"
            }
            TransitStatus.DELAYED -> if (delayMinutes > 0) "Delayed $delayMinutes min" else "Delayed"
            TransitStatus.ON_TIME -> if (delayMinutes > 0) "Delayed $delayMinutes min" else "On time"
        }

    /** Whole minutes until the effective departure (negative once departed). */
    fun minutesUntil(nowEpochMs: Long): Int {
        return floor((effectiveEpochMs - nowEpochMs).toDouble() / 60_000.0).toInt()
    }

    fun isDeparted(nowEpochMs: Long): Boolean = effectiveEpochMs < nowEpochMs
}

@Serializable
enum class DepartureUrgency(val label: String) {
    RELAXED("Relaxed"),
    PREPARE("Prepare to leave"),
    LEAVE_NOW("Leave now"),
    MISSED("Missed"),
    NO_SERVICE("No service"),
}

/** One rendered row of the floating departure board. */
@Serializable
data class TransitBoardRow(
    val line: String = "",
    val headsign: String = "",
    val platform: String = "",
    val status: TransitStatus = TransitStatus.ON_TIME,
    val statusLabel: String = "",
    val scheduledEpochMs: Long = 0L,
    val effectiveEpochMs: Long = 0L,
    val delayMinutes: Int = 0,
    val minutesUntil: Int = 0,
    val leaveBadge: String = "",
)

/**
 * Live departure board for a single stop, including walking time from the
 * wearer to the platform and a NeuTTS morning briefing.
 */
@Serializable
data class TransitStopBoard(
    val stopName: String = "",
    val walkMinutes: Int = 5,
    val departures: List<TransitDeparture> = emptyList(),
    val walkingRouteNote: String = "",
) {
    /** Non-cancelled departures still ahead of [nowEpochMs], earliest first. */
    fun activeDepartures(nowEpochMs: Long): List<TransitDeparture> {
        return departures
            .filter { it.status != TransitStatus.CANCELLED && it.effectiveEpochMs >= nowEpochMs }
            .sortedWith(compareBy<TransitDeparture>({ it.effectiveEpochMs }, { it.line }))
    }

    /** Next catchable departure, ignoring cancelled service. */
    fun nextDeparture(nowEpochMs: Long): TransitDeparture? = activeDepartures(nowEpochMs).firstOrNull()

    /** Next departure on a specific line. */
    fun nextDepartureForLine(line: String, nowEpochMs: Long): TransitDeparture? {
        val key = line.trim().lowercase()
        return activeDepartures(nowEpochMs).firstOrNull { it.line.trim().lowercase() == key }
    }

    /**
     * Minutes until the wearer must start walking. Positive means there is
     * still time, zero/negative means leave immediately.
     */
    fun leaveInMinutes(
        nowEpochMs: Long,
        departure: TransitDeparture? = nextDeparture(nowEpochMs),
    ): Int? {
        val target = departure ?: return null
        if (target.status == TransitStatus.CANCELLED) return null
        if (target.effectiveEpochMs < nowEpochMs) return null
        val walkMs = walkMinutes.coerceAtLeast(0) * 60_000L
        val leaveAt = target.effectiveEpochMs - walkMs
        return ceil((leaveAt - nowEpochMs).toDouble() / 60_000.0).toInt()
    }

    /** Urgency badge for a specific departure row. */
    fun leaveBadgeFor(nowEpochMs: Long, departure: TransitDeparture): String {
        if (departure.status == TransitStatus.CANCELLED) return "Cancelled"
        if (departure.effectiveEpochMs < nowEpochMs) return "Departed"
        val minutes = leaveInMinutes(nowEpochMs, departure) ?: return "Departed"
        return if (minutes > 0) "Leave in $minutes min" else "Leave now"
    }

    /** Urgency badge for the next departure, e.g. `Leave in 4 min`. */
    fun leaveBadge(nowEpochMs: Long): String {
        val next = nextDeparture(nowEpochMs) ?: return "No upcoming departures"
        return leaveBadgeFor(nowEpochMs, next)
    }

    fun urgency(nowEpochMs: Long): DepartureUrgency {
        val next = nextDeparture(nowEpochMs)
        if (next == null) {
            val hadDepartedService = departures.any {
                it.status != TransitStatus.CANCELLED && it.effectiveEpochMs < nowEpochMs
            }
            return if (hadDepartedService) DepartureUrgency.MISSED else DepartureUrgency.NO_SERVICE
        }
        val minutes = leaveInMinutes(nowEpochMs, next) ?: return DepartureUrgency.NO_SERVICE
        return when {
            minutes <= 0 -> DepartureUrgency.LEAVE_NOW
            minutes <= 10 -> DepartureUrgency.PREPARE
            else -> DepartureUrgency.RELAXED
        }
    }

    /** Rows for the floating board, sorted by effective departure time. */
    fun boardRows(nowEpochMs: Long): List<TransitBoardRow> {
        return departures
            .filter { it.effectiveEpochMs >= nowEpochMs }
            .sortedWith(compareBy<TransitDeparture>({ it.effectiveEpochMs }, { it.line }))
            .map { departure ->
                TransitBoardRow(
                    line = departure.line,
                    headsign = departure.headsign,
                    platform = departure.platform,
                    status = departure.status,
                    statusLabel = departure.statusLabel,
                    scheduledEpochMs = departure.scheduledEpochMs,
                    effectiveEpochMs = departure.effectiveEpochMs,
                    delayMinutes = departure.delayMinutes,
                    minutesUntil = departure.minutesUntil(nowEpochMs),
                    leaveBadge = leaveBadgeFor(nowEpochMs, departure),
                )
            }
    }

    /**
     * NeuTTS-friendly spoken morning briefing. Includes weather + glare
     * guidance when available, then next transit departure + leave badge.
     */
    fun buildMorningBriefing(
        nowEpochMs: Long = 0L,
        weather: WeatherSnapshot? = null,
        advisory: SunGlareAdvisory? = null,
        temperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
        windSpeedUnit: WindSpeedUnit = WindSpeedUnit.KPH,
    ): String = com.bloodaura.workspace.lifestyle.buildMorningBriefing(
        nowEpochMs = nowEpochMs,
        weather = weather,
        transit = this,
        advisory = advisory,
        temperatureUnit = temperatureUnit,
        windSpeedUnit = windSpeedUnit,
    )
}

/**
 * Builds clean spoken text for NeuTTS, combining weather, sun-glare advice
 * and the next transit departure with walk-time urgency.
 */
fun buildMorningBriefing(
    nowEpochMs: Long = 0L,
    weather: WeatherSnapshot? = null,
    transit: TransitStopBoard? = null,
    advisory: SunGlareAdvisory? = null,
    temperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
    windSpeedUnit: WindSpeedUnit = WindSpeedUnit.KPH,
): String {
    val parts = mutableListOf<String>()
    parts += "Good morning."

    if (weather == null && transit == null) {
        parts += "No weather or transit data is available yet."
        return parts.joinToString(" ")
    }

    if (weather != null) {
        val alert = weather.alerts.firstOrNull()
        if (alert != null) {
            val alertTitle = alert.displayTitle.trim().trimEnd('.')
            if (alertTitle.isNotEmpty()) parts += "Weather alert: $alertTitle."
        }
        val place = weather.locationName.trim().ifEmpty { "your location" }
        val temp = WeatherUnits.spokenTemperature(weather.tempC, temperatureUnit)
        val feels = WeatherUnits.spokenTemperature(weather.feelsLikeC, temperatureUnit)
        val condition = weather.condition.label.lowercase()
        parts += "In $place, it is $temp and $condition, feeling like $feels."
        parts += "Humidity is ${weather.humidityPct} percent, wind is " +
            "${WeatherUnits.spokenWindSpeed(weather.windKph, windSpeedUnit)}, " +
            "UV index ${WeatherUnits.formatUvValue(weather.uvIndex)}, " +
            "visibility ${WeatherUnits.spokenVisibility(weather.visibilityKm, windSpeedUnit == WindSpeedUnit.MPH)}."

        val advice = advisory ?: SunGlareAdvisor.evaluate(weather, nowEpochMs)
        if (advice.isDaytime) {
            val boostClause = if (advice.microOledNitBoost > 0) {
                " and boost Micro OLED brightness by ${advice.microOledNitBoost} nits."
            } else {
                "."
            }
            parts += "Sun glare is ${advice.risk.label.lowercase()}. " +
                "Keep electrochromic dimming at level ${advice.dimmingLevel} of " +
                "${SunGlareAdvisor.MAX_WALKING_DIMMING_LEVEL} walking safe$boostClause"
        } else {
            parts += "It is after sunset. Keep electrochromic passthrough clear."
        }
        val caution = advice.caution?.trim().orEmpty()
        if (caution.isNotEmpty()) {
            parts += if (caution.endsWith(".")) caution else "$caution."
        }
    }

    if (transit != null) {
        val stop = transit.stopName.trim().ifEmpty { "your stop" }
        val next = transit.nextDeparture(nowEpochMs)
        if (next == null) {
            parts += "At $stop, there are no upcoming departures."
        } else {
            val platformPart = if (next.platform.isNotBlank()) " from platform ${next.platform.trim()}" else ""
            val statusPart = when {
                next.status == TransitStatus.BOARDING -> "is boarding"
                next.delayMinutes > 0 -> "is delayed ${next.delayMinutes} minutes"
                else -> "is on time"
            }
            val arrivalMinutes = ceil((next.effectiveEpochMs - nowEpochMs).toDouble() / 60_000.0)
                .toInt()
                .coerceAtLeast(0)
            val arrivalPart = when {
                arrivalMinutes <= 0 -> "departing now"
                arrivalMinutes == 1 -> "arriving in 1 minute"
                else -> "arriving in $arrivalMinutes minutes"
            }
            val line = next.line.trim().ifEmpty { "next service" }
            val headsign = next.headsign.trim()
            val destination = if (headsign.isNotEmpty()) " to $headsign" else ""
            parts += "At $stop, the $line$destination $statusPart$platformPart, $arrivalPart."

            val badge = transit.leaveBadge(nowEpochMs)
            val walk = transit.walkMinutes.coerceAtLeast(0)
            val walkPart = if (walk == 1) "1 minute walk" else "$walk minute walk"
            when {
                badge == "Leave now" -> parts += "Leave now for your $walkPart to the stop."
                badge.startsWith("Leave in") -> parts += "$badge for your $walkPart to the stop."
                else -> parts += badge + "."
            }
        }
    }

    return parts.joinToString(" ")
        .replace(Regex("\\s+"), " ")
        .trim()
}

// ─────────────────────────────────────────────────────────────────────────────
// Engine
// ─────────────────────────────────────────────────────────────────────────────

/** Immutable StateFlow snapshot rendered by the floating weather/transit HUD. */
@Serializable
data class WeatherTransitState(
    val weather: WeatherSnapshot? = null,
    val advisory: SunGlareAdvisory? = null,
    val transit: TransitStopBoard? = null,
    val nowEpochMs: Long = 0L,
    val temperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
    val windSpeedUnit: WindSpeedUnit = WindSpeedUnit.KPH,
    val briefing: String = "",
    val loadedWeather: Boolean = false,
    val errorMessage: String? = null,
) {
    val hasWeather: Boolean get() = weather != null
    val hasTransit: Boolean get() = transit != null
    val isReady: Boolean get() = weather != null || transit != null
    val hasError: Boolean get() = errorMessage != null
}

/**
 * Coordinates weather parsing, optical sun-glare advice, the live transit
 * board and NeuTTS morning briefing, exposing everything through a
 * [StateFlow] of [WeatherTransitState].
 */
class SpatialWeatherTransitEngine(
    initialNowEpochMs: Long = System.currentTimeMillis(),
    initialTemperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
    initialWindSpeedUnit: WindSpeedUnit = WindSpeedUnit.KPH,
) {
    private val _state = MutableStateFlow(
        WeatherTransitState(
            nowEpochMs = initialNowEpochMs,
            temperatureUnit = initialTemperatureUnit,
            windSpeedUnit = initialWindSpeedUnit,
        ),
    )
    val state: StateFlow<WeatherTransitState> = _state.asStateFlow()

    /** Parses an Open-Meteo payload and publishes it. Returns null on bad JSON. */
    fun applyWeatherJson(
        payload: String,
        locationName: String? = null,
        nowEpochMs: Long = _state.value.nowEpochMs,
    ): WeatherSnapshot? {
        val parsed = OpenMeteoWeatherParser.parseOrNull(payload, locationName)
        if (parsed == null) {
            _state.value = _state.value.copy(errorMessage = "Unable to parse weather JSON")
            return null
        }
        updateWeather(parsed, nowEpochMs)
        return parsed
    }

    fun updateWeather(
        snapshot: WeatherSnapshot,
        nowEpochMs: Long = _state.value.nowEpochMs,
    ) {
        val current = _state.value
        val advisory = SunGlareAdvisor.evaluate(snapshot, nowEpochMs)
        val briefing = com.bloodaura.workspace.lifestyle.buildMorningBriefing(
            nowEpochMs = nowEpochMs,
            weather = snapshot,
            transit = current.transit,
            advisory = advisory,
            temperatureUnit = current.temperatureUnit,
            windSpeedUnit = current.windSpeedUnit,
        )
        _state.value = current.copy(
            weather = snapshot,
            advisory = advisory,
            nowEpochMs = nowEpochMs,
            briefing = briefing,
            loadedWeather = true,
            errorMessage = null,
        )
    }

    fun updateTransit(
        board: TransitStopBoard?,
        nowEpochMs: Long = _state.value.nowEpochMs,
    ) {
        val current = _state.value
        val advisory = current.weather?.let { SunGlareAdvisor.evaluate(it, nowEpochMs) } ?: current.advisory
        val briefing = com.bloodaura.workspace.lifestyle.buildMorningBriefing(
            nowEpochMs = nowEpochMs,
            weather = current.weather,
            transit = board,
            advisory = advisory,
            temperatureUnit = current.temperatureUnit,
            windSpeedUnit = current.windSpeedUnit,
        )
        _state.value = current.copy(
            transit = board,
            advisory = advisory,
            nowEpochMs = nowEpochMs,
            briefing = briefing,
            errorMessage = null,
        )
    }

    /** Advances the clock and recomputes solar-window advice + briefing. */
    fun refresh(nowEpochMs: Long) {
        val current = _state.value
        val advisory = current.weather?.let { SunGlareAdvisor.evaluate(it, nowEpochMs) } ?: current.advisory
        val briefing = com.bloodaura.workspace.lifestyle.buildMorningBriefing(
            nowEpochMs = nowEpochMs,
            weather = current.weather,
            transit = current.transit,
            advisory = advisory,
            temperatureUnit = current.temperatureUnit,
            windSpeedUnit = current.windSpeedUnit,
        )
        _state.value = current.copy(
            nowEpochMs = nowEpochMs,
            advisory = advisory,
            briefing = briefing,
        )
    }

    fun setTemperatureUnit(unit: TemperatureUnit) {
        val current = _state.value
        val briefing = com.bloodaura.workspace.lifestyle.buildMorningBriefing(
            nowEpochMs = current.nowEpochMs,
            weather = current.weather,
            transit = current.transit,
            advisory = current.advisory,
            temperatureUnit = unit,
            windSpeedUnit = current.windSpeedUnit,
        )
        _state.value = current.copy(temperatureUnit = unit, briefing = briefing)
    }

    fun setWindSpeedUnit(unit: WindSpeedUnit) {
        val current = _state.value
        val briefing = com.bloodaura.workspace.lifestyle.buildMorningBriefing(
            nowEpochMs = current.nowEpochMs,
            weather = current.weather,
            transit = current.transit,
            advisory = current.advisory,
            temperatureUnit = current.temperatureUnit,
            windSpeedUnit = unit,
        )
        _state.value = current.copy(windSpeedUnit = unit, briefing = briefing)
    }

    /** Builds (but does not publish) the current spoken briefing. */
    fun buildMorningBriefing(nowEpochMs: Long = _state.value.nowEpochMs): String {
        val current = _state.value
        val advisory = current.weather?.let { SunGlareAdvisor.evaluate(it, nowEpochMs) } ?: current.advisory
        return com.bloodaura.workspace.lifestyle.buildMorningBriefing(
            nowEpochMs = nowEpochMs,
            weather = current.weather,
            transit = current.transit,
            advisory = advisory,
            temperatureUnit = current.temperatureUnit,
            windSpeedUnit = current.windSpeedUnit,
        )
    }

    fun clearError() {
        val current = _state.value
        if (current.errorMessage != null) {
            _state.value = current.copy(errorMessage = null)
        }
    }
}
