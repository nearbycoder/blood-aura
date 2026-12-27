package com.bloodaura.workspace.lifestyle

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SpatialWeatherTransitHudTest {

    private val sunriseMs = Instant.parse("2026-06-21T06:00:00Z").toEpochMilli()
    private val sunsetMs = Instant.parse("2026-06-21T20:00:00Z").toEpochMilli()
    private val noonMs = Instant.parse("2026-06-21T13:00:00Z").toEpochMilli()
    private val nightMs = Instant.parse("2026-06-21T22:00:00Z").toEpochMilli()
    private val baseMs = Instant.parse("2026-06-21T13:00:00Z").toEpochMilli()
    private val minuteMs = 60_000L

    private fun snapshot(
        locationName: String = "San Francisco",
        tempC: Double = 18.0,
        feelsLikeC: Double = 17.0,
        humidityPct: Int = 65,
        windKph: Double = 12.0,
        uvIndex: Double = 5.0,
        condition: WeatherCondition = WeatherCondition.PARTLY_CLOUDY,
        visibilityKm: Double = 16.0,
        sunrise: Long = sunriseMs,
        sunset: Long = sunsetMs,
        hourly: List<HourlyForecast> = emptyList(),
        alerts: List<WeatherAlert> = emptyList(),
    ): WeatherSnapshot = WeatherSnapshot(
        locationName = locationName,
        tempC = tempC,
        feelsLikeC = feelsLikeC,
        humidityPct = humidityPct,
        windKph = windKph,
        uvIndex = uvIndex,
        condition = condition,
        visibilityKm = visibilityKm,
        sunriseEpochMs = sunrise,
        sunsetEpochMs = sunset,
        hourlyForecast = hourly,
        alerts = alerts,
    )

    private fun departure(
        line: String = "N Judah",
        headsign: String = "Ocean Beach",
        platform: String = "2",
        scheduledOffsetMinutes: Int = 10,
        estimatedOffsetMinutes: Int? = null,
        status: TransitStatus = TransitStatus.ON_TIME,
    ): TransitDeparture {
        val scheduled = baseMs + scheduledOffsetMinutes * minuteMs
        val estimated = if (estimatedOffsetMinutes == null) {
            scheduled
        } else {
            baseMs + estimatedOffsetMinutes * minuteMs
        }
        return TransitDeparture(
            line = line,
            headsign = headsign,
            platform = platform,
            scheduledEpochMs = scheduled,
            estimatedEpochMs = estimated,
            status = status,
        )
    }

    private val openMeteoJson = """
        {
          "latitude": 37.7749,
          "longitude": -122.4194,
          "timezone": "America/Los_Angeles",
          "utc_offset_seconds": -25200,
          "future_unknown_field": {"nested": [1, 2, 3]},
          "current": {
            "time": "2026-06-21T13:00",
            "interval": 900,
            "temperature_2m": 18.4,
            "apparent_temperature": 17.9,
            "relative_humidity_2m": 64,
            "wind_speed_10m": 14.4,
            "weather_code": 2,
            "uv_index": 6.2,
            "visibility": 16000
          },
          "hourly": {
            "time": ["2026-06-21T13:00", "2026-06-21T14:00"],
            "temperature_2m": [18.4, 19.1],
            "weather_code": [2, 3],
            "precipitation_probability": [10, 20],
            "wind_speed_10m": [14.4, 15.0],
            "unknown_hourly_series": [99, 99]
          },
          "daily": {
            "time": ["2026-06-21"],
            "sunrise": ["2026-06-21T05:48"],
            "sunset": ["2026-06-21T20:35"]
          },
          "alerts": [
            {
              "event": "Heat Advisory",
              "headline": "Heat Advisory in effect",
              "severity": "Moderate",
              "description": "Stay hydrated",
              "starts": "2026-06-21T12:00",
              "ends": "2026-06-21T21:00"
            }
          ]
        }
    """.trimIndent()

    // ── Open-Meteo parser ───────────────────────────────────────────────────

    @Test
    fun parseOpenMeteo_readsCurrentHourlyDailyAndAlerts() {
        val parsed = OpenMeteoWeatherParser.parse(openMeteoJson)
        assertEquals("Los Angeles", parsed.locationName)
        assertEquals(18.4, parsed.tempC, 0.001)
        assertEquals(17.9, parsed.feelsLikeC, 0.001)
        assertEquals(64, parsed.humidityPct)
        assertEquals(14.4, parsed.windKph, 0.001)
        assertEquals(6.2, parsed.uvIndex, 0.001)
        assertEquals(WeatherCondition.PARTLY_CLOUDY, parsed.condition)
        assertEquals(16.0, parsed.visibilityKm, 0.001)
        assertEquals(Instant.parse("2026-06-21T12:48:00Z").toEpochMilli(), parsed.sunriseEpochMs)
        assertEquals(Instant.parse("2026-06-22T03:35:00Z").toEpochMilli(), parsed.sunsetEpochMs)
        assertEquals(2, parsed.hourlyForecast.size)
        assertEquals(Instant.parse("2026-06-21T20:00:00Z").toEpochMilli(), parsed.hourlyForecast[0].epochMs)
        assertEquals(18.4, parsed.hourlyForecast[0].tempC, 0.001)
        assertEquals(WeatherCondition.PARTLY_CLOUDY, parsed.hourlyForecast[0].condition)
        assertEquals(10, parsed.hourlyForecast[0].precipitationProbabilityPct)
        assertEquals(14.4, parsed.hourlyForecast[0].windKph, 0.001)
        assertEquals(WeatherCondition.OVERCAST, parsed.hourlyForecast[1].condition)
        assertEquals(20, parsed.hourlyForecast[1].precipitationProbabilityPct)
        assertEquals(1, parsed.alerts.size)
        assertEquals("Heat Advisory", parsed.alerts[0].event)
        assertEquals("Heat Advisory in effect", parsed.alerts[0].headline)
        assertEquals("Moderate", parsed.alerts[0].severity)
        assertEquals("Stay hydrated", parsed.alerts[0].description)
        assertEquals(Instant.parse("2026-06-21T19:00:00Z").toEpochMilli(), parsed.alerts[0].startsEpochMs)
        assertEquals(Instant.parse("2026-06-22T04:00:00Z").toEpochMilli(), parsed.alerts[0].endsEpochMs)
    }

    @Test
    fun parseOpenMeteo_locationOverrideWins() {
        val parsed = OpenMeteoWeatherParser.parse(openMeteoJson, "Mission Dolores")
        assertEquals("Mission Dolores", parsed.locationName)
    }

    @Test
    fun parseOpenMeteo_legacyCurrentWeatherPayload() {
        val payload = """
            {
              "latitude": 40.71,
              "longitude": -74.01,
              "timezone": "America/New_York",
              "utc_offset_seconds": -14400,
              "current_weather": {
                "temperature": 22.5,
                "windspeed": 9.0,
                "weathercode": 61,
                "is_day": 1,
                "time": "2026-06-21T14:00"
              },
              "hourly": {
                "time": ["2026-06-21T14:00"],
                "temperature_2m": [22.5],
                "weather_code": [61]
              }
            }
        """.trimIndent()
        val parsed = OpenMeteoWeatherParser.parse(payload)
        assertEquals("New York", parsed.locationName)
        assertEquals(22.5, parsed.tempC, 0.001)
        assertEquals(22.5, parsed.feelsLikeC, 0.001)
        assertEquals(9.0, parsed.windKph, 0.001)
        assertEquals(0, parsed.humidityPct)
        assertEquals(0.0, parsed.uvIndex, 0.001)
        assertEquals(WeatherCondition.RAIN, parsed.condition)
        assertEquals(10.0, parsed.visibilityKm, 0.001)
        assertEquals(0L, parsed.sunriseEpochMs)
        assertEquals(0L, parsed.sunsetEpochMs)
        assertEquals(1, parsed.hourlyForecast.size)
        assertEquals(WeatherCondition.RAIN, parsed.hourlyForecast[0].condition)
    }

    @Test
    fun parseOpenMeteo_fallsBackToHourlyWhenCurrentMissing() {
        val payload = """
            {
              "timezone": "Europe/London",
              "utc_offset_seconds": 3600,
              "hourly": {
                "time": ["2026-06-21T13:00"],
                "temperature_2m": [21.0],
                "weather_code": [3],
                "wind_speed_10m": [5.0],
                "uv_index": [2.0],
                "visibility": [4000]
              }
            }
        """.trimIndent()
        val parsed = OpenMeteoWeatherParser.parse(payload)
        assertEquals("London", parsed.locationName)
        assertEquals(21.0, parsed.tempC, 0.001)
        assertEquals(21.0, parsed.feelsLikeC, 0.001)
        assertEquals(5.0, parsed.windKph, 0.001)
        assertEquals(2.0, parsed.uvIndex, 0.001)
        assertEquals(4.0, parsed.visibilityKm, 0.001)
        assertEquals(WeatherCondition.OVERCAST, parsed.condition)
    }

    @Test
    fun parseOpenMeteo_missingOptionalFieldsDefaultsCleanly() {
        val payload = """{"current":{"temperature_2m":10.5}}"""
        val parsed = OpenMeteoWeatherParser.parse(payload)
        assertEquals("Current Location", parsed.locationName)
        assertEquals(10.5, parsed.tempC, 0.001)
        assertEquals(10.5, parsed.feelsLikeC, 0.001)
        assertEquals(WeatherCondition.CLEAR, parsed.condition)
        assertEquals(10.0, parsed.visibilityKm, 0.001)
        assertTrue(parsed.hourlyForecast.isEmpty())
        assertTrue(parsed.alerts.isEmpty())
    }

    @Test
    fun parseOrNull_rejectsMalformedAndEmptyInputs() {
        assertNull(OpenMeteoWeatherParser.parseOrNull(""))
        assertNull(OpenMeteoWeatherParser.parseOrNull("   "))
        assertNull(OpenMeteoWeatherParser.parseOrNull("not json at all"))
        assertNull(OpenMeteoWeatherParser.parseOrNull("[1,2,3]"))
        assertNull(OpenMeteoWeatherParser.parseOrNull("{}"))
    }

    @Test
    fun parseOpenMeteo_ignoresUnknownKeysAndCoercesLimits() {
        val payload = """
            {
              "current": {
                "temperature_2m": 30.0,
                "relative_humidity_2m": 140,
                "wind_speed_10m": -4.0,
                "uv_index": -1.0,
                "weather_code": 2
              },
              "mystery": 123
            }
        """.trimIndent()
        val parsed = OpenMeteoWeatherParser.parse(payload)
        assertEquals(100, parsed.humidityPct)
        assertEquals(0.0, parsed.windKph, 0.001)
        assertEquals(0.0, parsed.uvIndex, 0.001)
        assertEquals(WeatherCondition.PARTLY_CLOUDY, parsed.condition)
    }

    @Test
    fun parseOpenMeteo_nestedAlertsObjectIsSupported() {
        val payload = """
            {
              "current": {"temperature_2m": 5.0, "weather_code": 0},
              "alerts": {
                "alerts": [
                  {"title": "High Wind Warning", "severity": "Severe", "onset": "2026-06-21T10:00Z"}
                ]
              }
            }
        """.trimIndent()
        val parsed = OpenMeteoWeatherParser.parse(payload)
        assertEquals(1, parsed.alerts.size)
        assertEquals("High Wind Warning", parsed.alerts[0].event)
        assertEquals("Severe", parsed.alerts[0].severity)
        assertTrue(parsed.alerts[0].isSevere)
        assertEquals(Instant.parse("2026-06-21T10:00:00Z").toEpochMilli(), parsed.alerts[0].startsEpochMs)
    }

    @Test
    fun parseOpenMeteo_badHourlyTimestampsAreSkipped() {
        val payload = """
            {
              "current": {"temperature_2m": 12.0, "weather_code": 0},
              "hourly": {
                "time": ["not-a-date", "2026-06-21T15:00"],
                "temperature_2m": [11.0, 13.0],
                "weather_code": [1, 3]
              }
            }
        """.trimIndent()
        val parsed = OpenMeteoWeatherParser.parse(payload)
        assertEquals(1, parsed.hourlyForecast.size)
        assertEquals(13.0, parsed.hourlyForecast[0].tempC, 0.001)
        assertEquals(WeatherCondition.OVERCAST, parsed.hourlyForecast[0].condition)
    }

    @Test
    fun parseOpenMeteo_timeParserHandlesAllFormats() {
        assertEquals(
            Instant.parse("2026-06-21T12:00:00Z").toEpochMilli(),
            OpenMeteoWeatherParser.parseOpenMeteoTime("2026-06-21T13:00", 3600),
        )
        assertEquals(
            Instant.parse("2026-06-21T13:00:00Z").toEpochMilli(),
            OpenMeteoWeatherParser.parseOpenMeteoTime("2026-06-21T13:00:00Z", 3600),
        )
        assertEquals(
            Instant.parse("2026-06-21T11:00:00Z").toEpochMilli(),
            OpenMeteoWeatherParser.parseOpenMeteoTime("2026-06-21T13:00:00+02:00", 0),
        )
        assertEquals(1_700_000_000_000L, OpenMeteoWeatherParser.parseOpenMeteoTime("1700000000", 0))
        assertEquals(1_700_000_000_000L, OpenMeteoWeatherParser.parseOpenMeteoTime("1700000000000", 0))
        assertEquals(0L, OpenMeteoWeatherParser.parseOpenMeteoTime("", 0))
        assertEquals(0L, OpenMeteoWeatherParser.parseOpenMeteoTime("null", 0))
    }

    @Test
    fun buildRequestUrl_requestsForecastFieldsAndUnits() {
        val url = OpenMeteoWeatherParser.buildRequestUrl(
            latitude = 37.77,
            longitude = -122.42,
            temperatureUnitFahrenheit = true,
            windSpeedUnitMph = true,
        )
        assertTrue(url.startsWith("https://api.open-meteo.com/v1/forecast?"))
        assertTrue(url.contains("latitude=37.77"))
        assertTrue(url.contains("longitude=-122.42"))
        assertTrue(url.contains("temperature_unit=fahrenheit"))
        assertTrue(url.contains("wind_speed_unit=mph"))
        assertTrue(url.contains("daily=sunrise,sunset"))
        assertTrue(url.contains("uv_index"))
    }

    @Test
    fun weatherCondition_mapsWmoCodeGroups() {
        assertEquals(WeatherCondition.CLEAR, WeatherCondition.fromWmoCode(0))
        assertEquals(WeatherCondition.PARTLY_CLOUDY, WeatherCondition.fromWmoCode(1))
        assertEquals(WeatherCondition.PARTLY_CLOUDY, WeatherCondition.fromWmoCode(2))
        assertEquals(WeatherCondition.OVERCAST, WeatherCondition.fromWmoCode(3))
        assertEquals(WeatherCondition.FOG, WeatherCondition.fromWmoCode(45))
        assertEquals(WeatherCondition.FOG, WeatherCondition.fromWmoCode(48))
        assertEquals(WeatherCondition.DRIZZLE, WeatherCondition.fromWmoCode(51))
        assertEquals(WeatherCondition.DRIZZLE, WeatherCondition.fromWmoCode(57))
        assertEquals(WeatherCondition.RAIN, WeatherCondition.fromWmoCode(63))
        assertEquals(WeatherCondition.RAIN, WeatherCondition.fromWmoCode(82))
        assertEquals(WeatherCondition.SNOW, WeatherCondition.fromWmoCode(75))
        assertEquals(WeatherCondition.SNOW, WeatherCondition.fromWmoCode(86))
        assertEquals(WeatherCondition.THUNDERSTORM, WeatherCondition.fromWmoCode(95))
        assertEquals(WeatherCondition.THUNDERSTORM, WeatherCondition.fromWmoCode(99))
        assertEquals(WeatherCondition.OVERCAST, WeatherCondition.fromWmoCode(999))
        assertEquals(WeatherCondition.RAIN, WeatherCondition.fromWire("rain"))
        assertEquals(WeatherCondition.PARTLY_CLOUDY, WeatherCondition.fromWire("partly cloudy"))
        assertNull(WeatherCondition.fromWire("tornado"))
    }

    // ── Units & formatting ──────────────────────────────────────────────────

    @Test
    fun temperatureConversions_roundTripKeyPoints() {
        assertEquals(32.0, WeatherUnits.cToF(0.0), 0.0001)
        assertEquals(212.0, WeatherUnits.cToF(100.0), 0.0001)
        assertEquals(-40.0, WeatherUnits.cToF(-40.0), 0.0001)
        assertEquals(0.0, WeatherUnits.fToC(32.0), 0.0001)
        assertEquals(100.0, WeatherUnits.fToC(212.0), 0.0001)
        assertEquals(24.0, WeatherUnits.fToC(WeatherUnits.cToF(24.0)), 0.0001)
    }

    @Test
    fun windAndDistanceConversions_matchImperialFactors() {
        assertEquals(10.0, WeatherUnits.kphToMph(16.09344), 0.001)
        assertEquals(96.56064, WeatherUnits.mphToKph(60.0), 0.001)
        assertEquals(16.09344, WeatherUnits.mphToKph(WeatherUnits.kphToMph(16.09344)), 0.001)
        assertEquals(10.0, WeatherUnits.kmToMiles(16.09344), 0.001)
        assertEquals(16.09344, WeatherUnits.milesToKm(10.0), 0.001)
    }

    @Test
    fun formatTemperature_formatsCelsiusAndFahrenheit() {
        assertEquals("21°C", WeatherUnits.formatTemperature(21.4, TemperatureUnit.CELSIUS))
        assertEquals("70°F", WeatherUnits.formatTemperature(21.0, TemperatureUnit.FAHRENHEIT))
        assertEquals("0°C", WeatherUnits.formatTemperature(-0.2, TemperatureUnit.CELSIUS))
        assertEquals("-5°C", WeatherUnits.formatTemperature(-5.2, TemperatureUnit.CELSIUS))
        assertEquals("minus 5 degrees Celsius", WeatherUnits.spokenTemperature(-5.2, TemperatureUnit.CELSIUS))
        assertEquals("32 degrees Fahrenheit", WeatherUnits.spokenTemperature(0.0, TemperatureUnit.FAHRENHEIT))
    }

    @Test
    fun formatWind_formatsKphAndMph() {
        assertEquals("18 km/h", WeatherUnits.formatWind(18.0, WindSpeedUnit.KPH))
        assertEquals("11 mph", WeatherUnits.formatWind(18.0, WindSpeedUnit.MPH))
        assertEquals("0 km/h", WeatherUnits.formatWind(-0.2, WindSpeedUnit.KPH))
        assertEquals("11 kilometers per hour", WeatherUnits.spokenWindSpeed(18.0, WindSpeedUnit.KPH))
        assertEquals("11 miles per hour", WeatherUnits.spokenWindSpeed(18.0, WindSpeedUnit.MPH))
    }

    @Test
    fun formatVisibilityAndUv_useCompactDisplayStrings() {
        assertEquals("16 km", WeatherUnits.formatVisibility(16.0, imperial = false))
        assertEquals("10 mi", WeatherUnits.formatVisibility(16.09344, imperial = true))
        assertEquals("5.2 km", WeatherUnits.formatVisibility(5.24, imperial = false))
        assertEquals("16 kilometers", WeatherUnits.spokenVisibility(16.0, imperial = false))
        assertEquals("10 miles", WeatherUnits.spokenVisibility(16.09344, imperial = true))
        assertEquals("1 kilometer", WeatherUnits.spokenVisibility(1.0, imperial = false))
        assertEquals("1.2", WeatherUnits.formatUvValue(1.2))
        assertEquals("Low", WeatherUnits.uvCategory(1.2))
        assertEquals("Moderate", WeatherUnits.uvCategory(5.6))
        assertEquals("High", WeatherUnits.uvCategory(7.0))
        assertEquals("Very High", WeatherUnits.uvCategory(9.2))
        assertEquals("Extreme", WeatherUnits.uvCategory(11.5))
        assertEquals("UV 5.6 (Moderate)", WeatherUnits.formatUv(5.6))
    }

    // ── Sun-glare & electrochromic advisor ──────────────────────────────────

    @Test
    fun glareAdvisor_clearHighUvMidday_maxesWalkingSafeTintAndBoost() {
        val advice = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.CLEAR, uvIndex = 10.0),
            noonMs,
        )
        assertTrue(advice.isDaytime)
        assertEquals(GlareRisk.EXTREME, advice.risk)
        assertEquals(3, advice.dimmingLevel)
        assertEquals(1.0, advice.solarHeightFraction, 0.0001)
        assertTrue(advice.microOledNitBoost > 500)
        assertEquals(800 + advice.microOledNitBoost, advice.recommendedMicroOledNits)
        assertTrue(advice.recommendedMicroOledNits <= 1400)
        assertTrue(advice.walkingSafe)
    }

    @Test
    fun glareAdvisor_clearNoUvMidday_levelTwoHighRisk() {
        val advice = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.CLEAR, uvIndex = 0.0),
            noonMs,
        )
        assertEquals(GlareRisk.HIGH, advice.risk)
        assertEquals(2, advice.dimmingLevel)
        assertEquals(390, advice.microOledNitBoost)
        assertEquals(1190, advice.recommendedMicroOledNits)
        assertTrue(advice.summary.contains("level 2"))
        assertTrue(advice.summary.contains("1190 nits total"))
    }

    @Test
    fun glareAdvisor_higherUvRaisesTintLevel() {
        val lowUv = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.CLEAR, uvIndex = 0.0),
            noonMs,
        )
        val highUv = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.CLEAR, uvIndex = 9.0),
            noonMs,
        )
        assertTrue(highUv.dimmingLevel > lowUv.dimmingLevel)
        assertTrue(highUv.microOledNitBoost > lowUv.microOledNitBoost)
        assertTrue(highUv.risk.rank > lowUv.risk.rank)
    }

    @Test
    fun glareAdvisor_overcastAndFogReduceTintVersusClear() {
        val clear = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.CLEAR, uvIndex = 3.0),
            noonMs,
        )
        val overcast = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.OVERCAST, uvIndex = 3.0),
            noonMs,
        )
        val fog = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.FOG, uvIndex = 3.0, visibilityKm = 0.5),
            noonMs,
        )
        assertTrue(overcast.dimmingLevel < clear.dimmingLevel)
        assertTrue(fog.dimmingLevel <= overcast.dimmingLevel)
        assertTrue(overcast.microOledNitBoost < clear.microOledNitBoost)
        assertTrue(fog.summary.contains("fog"))
    }

    @Test
    fun glareAdvisor_nighttime_keepsClearPassthrough() {
        val advice = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.CLEAR, uvIndex = 0.0),
            nightMs,
        )
        assertFalse(advice.isDaytime)
        assertEquals(GlareRisk.NONE, advice.risk)
        assertEquals(0, advice.dimmingLevel)
        assertEquals(0, advice.microOledNitBoost)
        assertEquals(800, advice.recommendedMicroOledNits)
        assertEquals(0.0, advice.solarHeightFraction, 0.0001)
        assertTrue(advice.summary.contains("level 0"))
        assertTrue(advice.summary.contains("After sunset"))
        assertNull(advice.caution)
    }

    @Test
    fun glareAdvisor_sunriseAndSunsetBoundaries() {
        val atSunrise = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.CLEAR, uvIndex = 0.0),
            sunriseMs,
        )
        val atSunset = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.CLEAR, uvIndex = 0.0),
            sunsetMs,
        )
        assertTrue(atSunrise.isDaytime)
        assertEquals(0.0, atSunrise.solarHeightFraction, 0.0001)
        assertFalse(atSunset.isDaytime)
        assertEquals(0, atSunset.dimmingLevel)
        assertFalse(snapshot().isDaytime(sunsetMs))
        assertTrue(snapshot().isDaytime(sunriseMs))
    }

    @Test
    fun glareAdvisor_missingSolarWindow_fallsBackToMidday() {
        val noWindow = snapshot(sunrise = 0L, sunset = 0L, condition = WeatherCondition.CLEAR, uvIndex = 0.0)
        assertTrue(noWindow.isDaytime(nightMs))
        assertEquals(0.5, noWindow.sunlightFraction(nightMs), 0.0001)
        val advice = SunGlareAdvisor.evaluate(noWindow, nightMs)
        assertTrue(advice.isDaytime)
        assertEquals(1.0, advice.solarHeightFraction, 0.0001)
        assertEquals(2, advice.dimmingLevel)
    }

    @Test
    fun glareAdvisor_walkingSafeClampHoldsForAllConditionsAtExtremeUv() {
        for (condition in WeatherCondition.entries) {
            val advice = SunGlareAdvisor.evaluate(
                snapshot(condition = condition, uvIndex = 15.0, visibilityKm = 20.0),
                noonMs,
            )
            assertTrue(advice.dimmingLevel in 0..3)
            assertTrue(advice.walkingSafe)
            assertTrue(advice.microOledNitBoost in 0..600)
            assertTrue(advice.recommendedMicroOledNits in 800..1400)
        }
    }

    @Test
    fun glareAdvisor_thunderstormAddsShelterCautionAndStaysLight() {
        val storm = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.THUNDERSTORM, uvIndex = 1.0),
            noonMs,
        )
        val clear = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.CLEAR, uvIndex = 1.0),
            noonMs,
        )
        assertNotNull(storm.caution)
        assertTrue(storm.caution!!.contains("shelter"))
        assertTrue(storm.dimmingLevel < clear.dimmingLevel)
        assertTrue(storm.dimmingLevel in 0..1)
    }

    @Test
    fun glareAdvisor_lowVisibilityRainShowsLowVisibilityCaution() {
        val advice = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.RAIN, uvIndex = 0.0, visibilityKm = 1.2),
            noonMs,
        )
        assertNotNull(advice.caution)
        assertTrue(advice.caution!!.contains("Low visibility"))
    }

    @Test
    fun glareAdvisor_highUvAddsSunburnCaution() {
        val advice = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.CLEAR, uvIndex = 9.0),
            noonMs,
        )
        assertNotNull(advice.caution)
        assertTrue(advice.caution!!.contains("Very high UV"))
    }

    @Test
    fun glareAdvisor_snowReflectionAddsCaution() {
        val advice = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.SNOW, uvIndex = 9.0),
            noonMs,
        )
        assertNotNull(advice.caution)
        assertTrue(advice.caution!!.contains("Snow reflection"))
        assertEquals(3, advice.dimmingLevel)
    }

    @Test
    fun glareAdvisor_nightLowVisibilityAddsNightCaution() {
        val advice = SunGlareAdvisor.evaluate(
            snapshot(condition = WeatherCondition.FOG, uvIndex = 0.0, visibilityKm = 0.8),
            nightMs,
        )
        assertNotNull(advice.caution)
        assertTrue(advice.caution!!.contains("nighttime visibility"))
        assertTrue(advice.dimmingLabel.contains("Clear"))
    }

    // ── Transit departure board ─────────────────────────────────────────────

    @Test
    fun transitDeparture_effectiveTimePrefersLiveEstimate() {
        val live = departure(scheduledOffsetMinutes = 10, estimatedOffsetMinutes = 14)
        assertEquals(baseMs + 14 * minuteMs, live.effectiveEpochMs)
        assertTrue(live.hasLiveEstimate)
        val noEstimate = departure(scheduledOffsetMinutes = 10).copy(estimatedEpochMs = 0L)
        assertEquals(baseMs + 10 * minuteMs, noEstimate.effectiveEpochMs)
        assertFalse(noEstimate.hasLiveEstimate)
    }

    @Test
    fun transitDeparture_delayMinutesRoundsAndClamps() {
        val delayed = departure(scheduledOffsetMinutes = 10, estimatedOffsetMinutes = 14, status = TransitStatus.DELAYED)
        assertEquals(4, delayed.delayMinutes)
        assertTrue(delayed.isDelayed)
        val early = departure(scheduledOffsetMinutes = 10, estimatedOffsetMinutes = 8)
        assertEquals(0, early.delayMinutes)
        val unknownEstimate = departure(scheduledOffsetMinutes = 10).copy(estimatedEpochMs = 0L)
        assertEquals(0, unknownEstimate.delayMinutes)
        val cancelled = departure(
            scheduledOffsetMinutes = 10,
            estimatedOffsetMinutes = 20,
            status = TransitStatus.CANCELLED,
        )
        assertEquals(0, cancelled.delayMinutes)
    }

    @Test
    fun transitDeparture_statusLabelsReflectState() {
        assertEquals("On time", departure().statusLabel)
        assertEquals(
            "Delayed 4 min",
            departure(scheduledOffsetMinutes = 10, estimatedOffsetMinutes = 14, status = TransitStatus.DELAYED).statusLabel,
        )
        assertEquals(
            "Delayed 4 min",
            departure(scheduledOffsetMinutes = 10, estimatedOffsetMinutes = 14, status = TransitStatus.ON_TIME).statusLabel,
        )
        assertEquals("Delayed", departure(status = TransitStatus.DELAYED).statusLabel)
        assertEquals("Boarding", departure(status = TransitStatus.BOARDING).statusLabel)
        assertEquals(
            "Boarding +4 min",
            departure(scheduledOffsetMinutes = 10, estimatedOffsetMinutes = 14, status = TransitStatus.BOARDING).statusLabel,
        )
        assertEquals("Cancelled", departure(status = TransitStatus.CANCELLED).statusLabel)
    }

    @Test
    fun transitDeparture_minutesUntilTracksLiveClock() {
        val live = departure(scheduledOffsetMinutes = 10, estimatedOffsetMinutes = 14)
        assertEquals(14, live.minutesUntil(baseMs))
        assertEquals(4, live.minutesUntil(baseMs + 10 * minuteMs))
        assertEquals(-1, live.minutesUntil(baseMs + 15 * minuteMs))
        assertFalse(live.isDeparted(baseMs))
        assertTrue(live.isDeparted(baseMs + 15 * minuteMs))
    }

    @Test
    fun transitStopBoard_nextDepartureSkipsCancelledAndDeparted() {
        val cancelled = departure(line = "L", scheduledOffsetMinutes = 2, status = TransitStatus.CANCELLED)
        val departed = departure(line = "K", scheduledOffsetMinutes = -3)
        val soon = departure(line = "N", scheduledOffsetMinutes = 8)
        val later = departure(line = "M", scheduledOffsetMinutes = 15)
        val board = TransitStopBoard(
            stopName = "Market St",
            walkMinutes = 5,
            departures = listOf(later, cancelled, departed, soon),
        )
        val next = board.nextDeparture(baseMs)
        assertNotNull(next)
        assertEquals("N", next!!.line)
        assertEquals(2, board.activeDepartures(baseMs).size)
        assertEquals(listOf("N", "M"), board.activeDepartures(baseMs).map { it.line })
        assertEquals("M", board.nextDepartureForLine("m", baseMs)!!.line)
        assertNull(board.nextDepartureForLine("Z", baseMs))
    }

    @Test
    fun transitStopBoard_leaveInMinutesComputesWalkBuffer() {
        val onTime = departure(scheduledOffsetMinutes = 10)
        val board = TransitStopBoard(stopName = "Market St", walkMinutes = 6, departures = listOf(onTime))
        assertEquals(4, board.leaveInMinutes(baseMs))
        assertEquals("Leave in 4 min", board.leaveBadge(baseMs))

        val tight = TransitStopBoard(
            stopName = "Market St",
            walkMinutes = 10,
            departures = listOf(departure(scheduledOffsetMinutes = 5)),
        )
        assertEquals(-5, tight.leaveInMinutes(baseMs))
        assertEquals("Leave now", tight.leaveBadge(baseMs))

        val lateWalk = TransitStopBoard(
            stopName = "Market St",
            walkMinutes = 10,
            departures = listOf(departure(scheduledOffsetMinutes = 15)),
        )
        assertEquals(5, lateWalk.leaveInMinutes(baseMs))
        assertEquals("Leave in 5 min", lateWalk.leaveBadge(baseMs))
    }

    @Test
    fun transitStopBoard_leaveBadgeUsesLiveEstimateDelay() {
        val delayed = departure(
            scheduledOffsetMinutes = 10,
            estimatedOffsetMinutes = 14,
            status = TransitStatus.DELAYED,
        )
        val board = TransitStopBoard(stopName = "Market St", walkMinutes = 6, departures = listOf(delayed))
        // Delayed to +14 min, 6 min walk -> leave in 8 min.
        assertEquals(8, board.leaveInMinutes(baseMs))
        assertEquals("Leave in 8 min", board.leaveBadge(baseMs))
        assertEquals("Leave in 4 min", board.leaveBadge(baseMs + 4 * minuteMs))
    }

    @Test
    fun transitStopBoard_noUpcomingDeparturesState() {
        val empty = TransitStopBoard(stopName = "Market St")
        assertNull(empty.nextDeparture(baseMs))
        assertEquals("No upcoming departures", empty.leaveBadge(baseMs))
        assertEquals(DepartureUrgency.NO_SERVICE, empty.urgency(baseMs))

        val cancelledOnly = TransitStopBoard(
            stopName = "Market St",
            departures = listOf(departure(status = TransitStatus.CANCELLED)),
        )
        assertNull(cancelledOnly.nextDeparture(baseMs))
        assertEquals("No upcoming departures", cancelledOnly.leaveBadge(baseMs))
        assertEquals(DepartureUrgency.NO_SERVICE, cancelledOnly.urgency(baseMs))

        val departedOnly = TransitStopBoard(
            stopName = "Market St",
            departures = listOf(departure(scheduledOffsetMinutes = -2)),
        )
        assertNull(departedOnly.nextDeparture(baseMs))
        assertEquals("No upcoming departures", departedOnly.leaveBadge(baseMs))
        assertEquals(DepartureUrgency.MISSED, departedOnly.urgency(baseMs))
    }

    @Test
    fun transitStopBoard_urgencyBuckets() {
        val relaxed = TransitStopBoard(walkMinutes = 5, departures = listOf(departure(scheduledOffsetMinutes = 20)))
        assertEquals(DepartureUrgency.RELAXED, relaxed.urgency(baseMs))
        assertEquals("Leave in 15 min", relaxed.leaveBadge(baseMs))

        val prepare = TransitStopBoard(walkMinutes = 5, departures = listOf(departure(scheduledOffsetMinutes = 12)))
        assertEquals(DepartureUrgency.PREPARE, prepare.urgency(baseMs))

        val boundary = TransitStopBoard(walkMinutes = 5, departures = listOf(departure(scheduledOffsetMinutes = 15)))
        assertEquals(DepartureUrgency.PREPARE, boundary.urgency(baseMs))

        val leaveNow = TransitStopBoard(walkMinutes = 5, departures = listOf(departure(scheduledOffsetMinutes = 5)))
        assertEquals(DepartureUrgency.LEAVE_NOW, leaveNow.urgency(baseMs))

        val missed = TransitStopBoard(walkMinutes = 5, departures = listOf(departure(scheduledOffsetMinutes = 3)))
        assertEquals(DepartureUrgency.LEAVE_NOW, missed.urgency(baseMs))
        assertEquals(DepartureUrgency.MISSED, missed.urgency(baseMs + 4 * minuteMs))
    }

    @Test
    fun transitStopBoard_leaveBadgeForRowStates() {
        val board = TransitStopBoard(stopName = "Market St", walkMinutes = 6)
        assertEquals(
            "Cancelled",
            board.leaveBadgeFor(baseMs, departure(status = TransitStatus.CANCELLED)),
        )
        assertEquals(
            "Departed",
            board.leaveBadgeFor(baseMs, departure(scheduledOffsetMinutes = -1)),
        )
        assertEquals(
            "Leave in 4 min",
            board.leaveBadgeFor(baseMs, departure(scheduledOffsetMinutes = 10)),
        )
        assertEquals(
            "Leave now",
            board.leaveBadgeFor(baseMs + 5 * minuteMs, departure(scheduledOffsetMinutes = 10)),
        )
    }

    @Test
    fun transitStopBoard_boardRowsAreSortedAndEnriched() {
        val board = TransitStopBoard(
            stopName = "Market St",
            walkMinutes = 6,
            departures = listOf(
                departure(line = "M", headsign = "Civic", platform = "1", scheduledOffsetMinutes = 20),
                departure(
                    line = "N",
                    headsign = "Ocean Beach",
                    platform = "2",
                    scheduledOffsetMinutes = 10,
                    estimatedOffsetMinutes = 14,
                    status = TransitStatus.DELAYED,
                ),
                departure(line = "T", headsign = "Chinatown", platform = "3", scheduledOffsetMinutes = 5, status = TransitStatus.CANCELLED),
                departure(line = "K", headsign = "Balboa", platform = "4", scheduledOffsetMinutes = -2),
            ),
        )
        val rows = board.boardRows(baseMs)
        assertEquals(listOf("T", "N", "M"), rows.map { it.line })
        val cancelledRow = rows[0]
        assertEquals(TransitStatus.CANCELLED, cancelledRow.status)
        assertEquals("Cancelled", cancelledRow.statusLabel)
        assertEquals("Cancelled", cancelledRow.leaveBadge)
        val delayedRow = rows[1]
        assertEquals(4, delayedRow.delayMinutes)
        assertEquals("Delayed 4 min", delayedRow.statusLabel)
        assertEquals(14, delayedRow.minutesUntil)
        assertEquals("Leave in 8 min", delayedRow.leaveBadge)
        assertEquals("2", delayedRow.platform)
        assertEquals("Ocean Beach", delayedRow.headsign)
        val onTimeRow = rows[2]
        assertEquals(20, onTimeRow.minutesUntil)
        assertEquals("Leave in 14 min", onTimeRow.leaveBadge)
    }

    // ── NeuTTS morning briefing ─────────────────────────────────────────────

    @Test
    fun buildMorningBriefing_combinesWeatherGlareAndTransit() {
        val weather = snapshot(
            tempC = 18.0,
            feelsLikeC = 17.0,
            windKph = 18.0,
            uvIndex = 10.0,
            condition = WeatherCondition.CLEAR,
        )
        val board = TransitStopBoard(
            stopName = "Market St",
            walkMinutes = 6,
            departures = listOf(departure(scheduledOffsetMinutes = 10)),
        )
        val text = buildMorningBriefing(
            nowEpochMs = baseMs,
            weather = weather,
            transit = board,
            temperatureUnit = TemperatureUnit.FAHRENHEIT,
            windSpeedUnit = WindSpeedUnit.MPH,
        )
        assertTrue(text.startsWith("Good morning."))
        assertTrue(text.contains("In San Francisco, it is 64 degrees Fahrenheit and clear"))
        assertTrue(text.contains("feeling like 63 degrees Fahrenheit"))
        assertTrue(text.contains("11 miles per hour"))
        assertTrue(text.contains("level 3 of 3 walking safe"))
        assertTrue(text.contains("nits."))
        assertTrue(text.contains("At Market St, the N Judah to Ocean Beach is on time from platform 2"))
        assertTrue(text.contains("arriving in 10 minutes"))
        assertTrue(text.contains("Leave in 4 min for your 6 minute walk to the stop."))
        assertFalse(text.contains("°"))
        assertFalse(text.contains("km/h"))
    }

    @Test
    fun buildMorningBriefing_mentionsAlertFirst() {
        val weather = snapshot(
            alerts = listOf(
                WeatherAlert(
                    event = "Heat Advisory",
                    headline = "Heat Advisory in effect",
                    severity = "Moderate",
                ),
            ),
        )
        val text = buildMorningBriefing(nowEpochMs = noonMs, weather = weather)
        assertTrue(text.contains("Weather alert: Heat Advisory in effect."))
    }

    @Test
    fun buildMorningBriefing_nightAdviceSkipsNitBoost() {
        val weather = snapshot(condition = WeatherCondition.CLEAR, uvIndex = 0.0)
        val text = buildMorningBriefing(nowEpochMs = nightMs, weather = weather)
        assertTrue(text.contains("It is after sunset."))
        assertTrue(text.contains("Keep electrochromic passthrough clear."))
        assertFalse(text.contains("brightness by"))
        assertFalse(text.contains("Leave in"))
    }

    @Test
    fun buildMorningBriefing_delayedDepartureAndBoardingStatus() {
        val delayedBoard = TransitStopBoard(
            stopName = "Ferry Terminal",
            walkMinutes = 4,
            departures = listOf(
                departure(
                    line = "F",
                    headsign = "Fisherman's Wharf",
                    platform = "A",
                    scheduledOffsetMinutes = 12,
                    estimatedOffsetMinutes = 16,
                    status = TransitStatus.DELAYED,
                ),
            ),
        )
        val delayedText = delayedBoard.buildMorningBriefing(
            nowEpochMs = baseMs,
            weather = snapshot(),
        )
        assertTrue(delayedText.contains("the F to Fisherman's Wharf is delayed 4 minutes"))
        assertTrue(delayedText.contains("from platform A"))
        assertTrue(delayedText.contains("arriving in 16 minutes"))
        assertTrue(delayedText.contains("Leave in 12 min"))

        val boardingBoard = TransitStopBoard(
            stopName = "Ferry Terminal",
            walkMinutes = 1,
            departures = listOf(
                departure(
                    line = "L",
                    headsign = "Embarcadero",
                    scheduledOffsetMinutes = 2,
                    status = TransitStatus.BOARDING,
                ),
            ),
        )
        val boardingText = boardingBoard.buildMorningBriefing(nowEpochMs = baseMs)
        assertTrue(boardingText.contains("the L to Embarcadero is boarding"))
        assertTrue(boardingText.contains("arriving in 2 minutes"))
        assertTrue(boardingText.contains("Leave in 1 min"))
    }

    @Test
    fun buildMorningBriefing_handlesMissingTransitAndMissingWeather() {
        val noData = buildMorningBriefing(nowEpochMs = baseMs)
        assertEquals("Good morning. No weather or transit data is available yet.", noData)

        val weatherOnly = buildMorningBriefing(nowEpochMs = noonMs, weather = snapshot())
        assertTrue(weatherOnly.contains("In San Francisco"))
        assertFalse(weatherOnly.contains("At "))

        val transitOnly = buildMorningBriefing(
            nowEpochMs = baseMs,
            transit = TransitStopBoard(
                stopName = "Caltrain",
                walkMinutes = 3,
                departures = listOf(departure(line = "Bullet", headsign = "San Jose", scheduledOffsetMinutes = 9)),
            ),
        )
        assertTrue(transitOnly.contains("At Caltrain, the Bullet to San Jose"))
        assertTrue(transitOnly.contains("Leave in 6 min"))
    }

    @Test
    fun buildMorningBriefing_cancelledOrDepartedOnlySaysNoDepartures() {
        val cancelledBoard = TransitStopBoard(
            stopName = "Market St",
            departures = listOf(departure(status = TransitStatus.CANCELLED)),
        )
        val text = cancelledBoard.buildMorningBriefing(nowEpochMs = baseMs)
        assertTrue(text.contains("At Market St, there are no upcoming departures."))
    }

    @Test
    fun buildMorningBriefing_boardMemberDelegatesToTopLevel() {
        val board = TransitStopBoard(
            stopName = "Market St",
            walkMinutes = 6,
            departures = listOf(departure(scheduledOffsetMinutes = 10)),
        )
        val weather = snapshot()
        val memberText = board.buildMorningBriefing(nowEpochMs = baseMs, weather = weather)
        val topLevelText = buildMorningBriefing(nowEpochMs = baseMs, weather = weather, transit = board)
        assertEquals(topLevelText, memberText)
    }

    // ── Engine StateFlow ────────────────────────────────────────────────────

    @Test
    fun engine_initialStateIsCleanAndUnloaded() {
        val engine = SpatialWeatherTransitEngine(
            initialNowEpochMs = noonMs,
            initialTemperatureUnit = TemperatureUnit.FAHRENHEIT,
            initialWindSpeedUnit = WindSpeedUnit.MPH,
        )
        val state = engine.state.value
        assertEquals(noonMs, state.nowEpochMs)
        assertEquals(TemperatureUnit.FAHRENHEIT, state.temperatureUnit)
        assertEquals(WindSpeedUnit.MPH, state.windSpeedUnit)
        assertNull(state.weather)
        assertNull(state.advisory)
        assertNull(state.transit)
        assertFalse(state.loadedWeather)
        assertFalse(state.hasError)
        assertFalse(state.isReady)
        assertEquals("", state.briefing)
    }

    @Test
    fun engine_applyWeatherJsonPublishesParsedWeatherAndAdvisory() {
        val engine = SpatialWeatherTransitEngine(initialNowEpochMs = Instant.parse("2026-06-21T20:00:00Z").toEpochMilli())
        val parsed = engine.applyWeatherJson(openMeteoJson, "Mission Dolores")
        assertNotNull(parsed)
        val state = engine.state.value
        assertTrue(state.loadedWeather)
        assertTrue(state.hasWeather)
        assertEquals("Mission Dolores", state.weather!!.locationName)
        assertEquals(WeatherCondition.PARTLY_CLOUDY, state.weather!!.condition)
        assertNotNull(state.advisory)
        assertTrue(state.advisory!!.walkingSafe)
        assertTrue(state.briefing.contains("Mission Dolores"))
        assertNull(state.errorMessage)
    }

    @Test
    fun engine_invalidJsonSetsErrorAndKeepsPreviousData() {
        val engine = SpatialWeatherTransitEngine(initialNowEpochMs = noonMs)
        engine.updateWeather(snapshot())
        val before = engine.state.value.weather
        val result = engine.applyWeatherJson("{broken json")
        assertNull(result)
        val state = engine.state.value
        assertTrue(state.hasError)
        assertEquals("Unable to parse weather JSON", state.errorMessage)
        assertEquals(before, state.weather)
        assertTrue(state.loadedWeather)

        engine.clearError()
        assertFalse(engine.state.value.hasError)
        assertNull(engine.state.value.errorMessage)
    }

    @Test
    fun engine_updateTransitPublishesBoardAndBriefing() {
        val engine = SpatialWeatherTransitEngine(initialNowEpochMs = baseMs)
        engine.updateWeather(snapshot(tempC = 18.0, uvIndex = 10.0, condition = WeatherCondition.CLEAR), baseMs)
        val board = TransitStopBoard(
            stopName = "Market St",
            walkMinutes = 6,
            departures = listOf(departure(scheduledOffsetMinutes = 10)),
        )
        engine.updateTransit(board, baseMs)
        val state = engine.state.value
        assertTrue(state.hasTransit)
        assertEquals(board, state.transit)
        assertTrue(state.briefing.contains("At Market St"))
        assertTrue(state.briefing.contains("Leave in 4 min"))
        assertTrue(state.briefing.contains("In San Francisco"))
        assertEquals("Leave in 4 min", state.transit!!.leaveBadge(baseMs))
    }

    @Test
    fun engine_refreshAcrossSunsetFlipsAdvisorAndBriefing() {
        val engine = SpatialWeatherTransitEngine(initialNowEpochMs = noonMs)
        engine.updateWeather(snapshot(condition = WeatherCondition.CLEAR, uvIndex = 10.0), noonMs)
        assertEquals(3, engine.state.value.advisory!!.dimmingLevel)
        assertTrue(engine.state.value.briefing.contains("Sun glare"))

        engine.refresh(nightMs)
        val state = engine.state.value
        assertEquals(nightMs, state.nowEpochMs)
        assertFalse(state.advisory!!.isDaytime)
        assertEquals(0, state.advisory!!.dimmingLevel)
        assertTrue(state.briefing.contains("It is after sunset."))
    }

    @Test
    fun engine_unitChangesReformatBriefing() {
        val engine = SpatialWeatherTransitEngine(initialNowEpochMs = noonMs)
        engine.updateWeather(snapshot(tempC = 18.0, windKph = 18.0), noonMs)
        assertTrue(engine.state.value.briefing.contains("18 degrees Celsius"))
        assertTrue(engine.state.value.briefing.contains("18 kilometers per hour"))

        engine.setTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        assertEquals(TemperatureUnit.FAHRENHEIT, engine.state.value.temperatureUnit)
        assertTrue(engine.state.value.briefing.contains("64 degrees Fahrenheit"))
        assertFalse(engine.state.value.briefing.contains("Celsius"))

        engine.setWindSpeedUnit(WindSpeedUnit.MPH)
        assertEquals(WindSpeedUnit.MPH, engine.state.value.windSpeedUnit)
        assertTrue(engine.state.value.briefing.contains("11 miles per hour"))
    }

    @Test
    fun engine_buildMorningBriefingUsesProvidedClock() {
        val engine = SpatialWeatherTransitEngine(initialNowEpochMs = noonMs)
        engine.updateWeather(snapshot(condition = WeatherCondition.CLEAR, uvIndex = 10.0), noonMs)
        val noonBriefing = engine.buildMorningBriefing(noonMs)
        val nightBriefing = engine.buildMorningBriefing(nightMs)
        assertTrue(noonBriefing.contains("level 3 of 3"))
        assertTrue(nightBriefing.contains("after sunset"))
        // Building a preview must not mutate the published state clock.
        assertEquals(noonMs, engine.state.value.nowEpochMs)
    }

    @Test
    fun serialization_roundTripsSnapshotBoardAndState() {
        val json = Json { ignoreUnknownKeys = true }
        val weather = snapshot(
            hourly = listOf(HourlyForecast(epochMs = noonMs, tempC = 18.0, condition = WeatherCondition.CLEAR)),
            alerts = listOf(WeatherAlert(event = "Fog Advisory", headline = "Dense fog", severity = "Moderate")),
        )
        assertEquals(weather, json.decodeFromString<WeatherSnapshot>(json.encodeToString(weather)))

        val board = TransitStopBoard(
            stopName = "Market St",
            walkMinutes = 6,
            departures = listOf(
                departure(scheduledOffsetMinutes = 10, estimatedOffsetMinutes = 14, status = TransitStatus.DELAYED),
            ),
        )
        assertEquals(board, json.decodeFromString<TransitStopBoard>(json.encodeToString(board)))

        val advisory = SunGlareAdvisor.evaluate(weather, noonMs)
        val state = WeatherTransitState(
            weather = weather,
            advisory = advisory,
            transit = board,
            nowEpochMs = noonMs,
            briefing = "Good morning.",
            loadedWeather = true,
        )
        val restored = json.decodeFromString<WeatherTransitState>(json.encodeToString(state))
        assertEquals(state, restored)
        assertTrue(restored.isReady)
    }
}
