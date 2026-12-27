package com.bloodaura.core.hardware

import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassesThermalTelemetryLoggerTest {

    private val eps = 1e-4f
    private val epsDouble = 1e-6

    private fun assertEqualsDouble(expected: Double, actual: Double?, tolerance: Double = epsDouble) {
        assertNotNull("Expected non-null Double but was null", actual)
        assertEquals(expected, actual!!, tolerance)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Constants & validation
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun defaultsAndComfortLimitsMatchSpec() {
        val logger = GlassesThermalTelemetryLogger()
        assertEquals(300, GlassesThermalTelemetryLogger.DEFAULT_CAPACITY)
        assertEquals(300, logger.capacity)
        assertEquals(60_000L, logger.slopeWindowMillis)
        assertEquals(1_000L, logger.minSlopeSpanMillis)
        assertEquals(120.0, logger.predictionHorizonSeconds, epsDouble)

        assertEquals(41.0f, GlassesThermalTelemetryLogger.WARN_THRESHOLD_C, eps)
        assertEquals(43.0f, GlassesThermalTelemetryLogger.THROTTLE_THRESHOLD_C, eps)
        assertEquals(45.0f, GlassesThermalTelemetryLogger.EMERGENCY_THRESHOLD_C, eps)
        assertEquals(-40.0f, GlassesThermalTelemetryLogger.MIN_VALID_C, eps)
        assertEquals(125.0f, GlassesThermalTelemetryLogger.MAX_VALID_C, eps)
        assertEquals(4, ThermalZone.entries.size)
    }

    @Test
    fun constructorRejectsInvalidConfiguration() {
        assertThrows(IllegalArgumentException::class.java) {
            GlassesThermalTelemetryLogger(capacity = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlassesThermalTelemetryLogger(capacity = -5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlassesThermalTelemetryLogger(slopeWindowMillis = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlassesThermalTelemetryLogger(minSlopeSpanMillis = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlassesThermalTelemetryLogger(
                slopeWindowMillis = 1_000L,
                minSlopeSpanMillis = 2_000L,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlassesThermalTelemetryLogger(predictionHorizonSeconds = 0.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlassesThermalTelemetryLogger(predictionHorizonSeconds = Double.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlassesThermalTelemetryLogger(predictionHorizonSeconds = Double.POSITIVE_INFINITY)
        }
    }

    @Test
    fun rejectsInvalidReadingsWithoutMutatingBuffer() {
        val logger = GlassesThermalTelemetryLogger()
        val zone = ThermalZone.LEFT_TEMPLE_C

        assertEquals(
            ReadingDisposition.REJECTED_NON_FINITE,
            logger.record(1_000L, zone, Float.NaN),
        )
        assertEquals(
            ReadingDisposition.REJECTED_NON_FINITE,
            logger.record(1_000L, zone, Float.POSITIVE_INFINITY),
        )
        assertEquals(
            ReadingDisposition.REJECTED_NON_FINITE,
            logger.record(1_000L, zone, Float.NEGATIVE_INFINITY),
        )
        assertEquals(
            ReadingDisposition.REJECTED_OUT_OF_RANGE,
            logger.record(1_000L, zone, -40.01f),
        )
        assertEquals(
            ReadingDisposition.REJECTED_OUT_OF_RANGE,
            logger.record(1_000L, zone, 125.01f),
        )
        assertEquals(
            ReadingDisposition.REJECTED_NEGATIVE_TIMESTAMP,
            logger.record(-1L, zone, 40.0f),
        )

        assertEquals(0, logger.sampleCount(zone))
        assertNull(logger.latestTimestampMillis())

        // Exact physical boundaries are valid.
        assertEquals(
            ReadingDisposition.ACCEPTED,
            logger.record(0L, zone, -40.0f),
        )
        assertEquals(
            ReadingDisposition.ACCEPTED,
            logger.record(1L, zone, 125.0f),
        )
        assertEquals(2, logger.sampleCount(zone))
        assertEquals(1L, logger.latestTimestampMillis())
    }

    @Test
    fun recordAllValidatesZonesIndependently() {
        val logger = GlassesThermalTelemetryLogger()
        val results = logger.recordAll(
            5_000L,
            mapOf(
                ThermalZone.LEFT_TEMPLE_C to 40.0f,
                ThermalZone.RIGHT_TEMPLE_C to Float.NaN,
                ThermalZone.NOSE_BRIDGE_C to 42.0f,
                ThermalZone.PUCK_SOC_C to 200.0f,
            ),
        )
        assertEquals(ReadingDisposition.ACCEPTED, results[ThermalZone.LEFT_TEMPLE_C])
        assertEquals(ReadingDisposition.REJECTED_NON_FINITE, results[ThermalZone.RIGHT_TEMPLE_C])
        assertEquals(ReadingDisposition.ACCEPTED, results[ThermalZone.NOSE_BRIDGE_C])
        assertEquals(ReadingDisposition.REJECTED_OUT_OF_RANGE, results[ThermalZone.PUCK_SOC_C])

        assertEquals(1, logger.sampleCount(ThermalZone.LEFT_TEMPLE_C))
        assertEquals(0, logger.sampleCount(ThermalZone.RIGHT_TEMPLE_C))
        assertEquals(1, logger.sampleCount(ThermalZone.NOSE_BRIDGE_C))
        assertEquals(0, logger.sampleCount(ThermalZone.PUCK_SOC_C))

        val negativeResults = logger.recordAll(
            -10L,
            mapOf(
                ThermalZone.LEFT_TEMPLE_C to 40.0f,
                ThermalZone.NOSE_BRIDGE_C to 42.0f,
            ),
        )
        assertTrue(
            negativeResults.values.all {
                it == ReadingDisposition.REJECTED_NEGATIVE_TIMESTAMP
            },
        )
        assertEquals(1, logger.sampleCount(ThermalZone.LEFT_TEMPLE_C))
    }

    @Test
    fun recordFrameReturnsAcceptedCountAndSkipsInvalidZones() {
        val logger = GlassesThermalTelemetryLogger()

        val allValid = logger.recordFrame(
            timestampMillis = 1_000L,
            leftTempleC = 39.0f,
            rightTempleC = 39.5f,
            noseBridgeC = 38.5f,
            puckSocC = 44.0f,
        )
        assertEquals(4, allValid)

        val partial = logger.recordFrame(
            timestampMillis = 2_000L,
            leftTempleC = 40.0f,
            rightTempleC = Float.NaN,
            noseBridgeC = 130.0f,
            puckSocC = 44.5f,
        )
        assertEquals(2, partial)

        assertEquals(2, logger.sampleCount(ThermalZone.LEFT_TEMPLE_C))
        assertEquals(1, logger.sampleCount(ThermalZone.RIGHT_TEMPLE_C))
        assertEquals(1, logger.sampleCount(ThermalZone.NOSE_BRIDGE_C))
        assertEquals(2, logger.sampleCount(ThermalZone.PUCK_SOC_C))

        val negative = logger.recordFrame(-1L, 40f, 40f, 40f, 40f)
        assertEquals(0, negative)
    }

    // ───────────────────────────────────────────────────────────────────────
    // Ring buffer
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun ringBufferRetainsMostRecentDefaultCapacitySamples() {
        val logger = GlassesThermalTelemetryLogger()
        val zone = ThermalZone.RIGHT_TEMPLE_C
        for (i in 0 until 305) {
            assertEquals(
                ReadingDisposition.ACCEPTED,
                logger.record(i * 100L, zone, 30.0f + i * 0.01f),
            )
        }

        assertEquals(300, logger.sampleCount(zone))
        val samples = logger.samples(zone)
        assertEquals(300, samples.size)
        assertEquals(500L, samples.first().timestampMillis)
        assertEquals(30.0f + 5 * 0.01f, samples.first().temperatureC, eps)
        assertEquals(304_00L, samples.last().timestampMillis)
        assertEquals(30.0f + 304 * 0.01f, samples.last().temperatureC, eps)
        assertEquals(zone, samples.first().zone)
        assertEquals(0, logger.sampleCount(ThermalZone.LEFT_TEMPLE_C))
    }

    @Test
    fun customSmallCapacityWrapsCorrectly() {
        val logger = GlassesThermalTelemetryLogger(capacity = 2)
        val zone = ThermalZone.NOSE_BRIDGE_C
        logger.record(1_000L, zone, 40.0f)
        logger.record(2_000L, zone, 41.0f)
        logger.record(3_000L, zone, 42.0f)

        assertEquals(2, logger.sampleCount(zone))
        val samples = logger.samples(zone)
        assertEquals(listOf(2_000L, 3_000L), samples.map { it.timestampMillis })
        assertEquals(listOf(41.0f, 42.0f), samples.map { it.temperatureC })
        assertNull(logger.samples(ThermalZone.LEFT_TEMPLE_C).firstOrNull())
    }

    @Test
    fun clearResetsAllZones() {
        val logger = GlassesThermalTelemetryLogger(capacity = 4)
        logger.recordFrame(1_000L, 38f, 39f, 40f, 41f)
        logger.recordFrame(2_000L, 38.5f, 39.5f, 40.5f, 41.5f)
        assertEquals(2, logger.sampleCount(ThermalZone.LEFT_TEMPLE_C))
        assertEquals(2_000L, logger.latestTimestampMillis())

        logger.clear()

        for (zone in ThermalZone.entries) {
            assertEquals(0, logger.sampleCount(zone))
            assertTrue(logger.samples(zone).isEmpty())
        }
        assertNull(logger.latestTimestampMillis())
        val snap = logger.snapshot()
        assertEquals(0L, snap.generatedAtMillis)
        assertEquals(ThermalSeverity.NOMINAL, snap.overallSeverity)
        assertNull(snap.hottestZone)
        assertEquals(
            "timestamp_ms,zone,temperature_c,severity\n",
            logger.exportCsv(),
        )
    }

    // ───────────────────────────────────────────────────────────────────────
    // Severity thresholds and mitigation
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun severityThresholdsAtExactBoundaries() {
        assertEquals(ThermalSeverity.NOMINAL, GlassesThermalTelemetryLogger.severityFor(-40.0f))
        assertEquals(ThermalSeverity.NOMINAL, GlassesThermalTelemetryLogger.severityFor(0.0f))
        assertEquals(ThermalSeverity.NOMINAL, GlassesThermalTelemetryLogger.severityFor(40.999f))
        assertEquals(ThermalSeverity.WARN, GlassesThermalTelemetryLogger.severityFor(41.0f))
        assertEquals(ThermalSeverity.WARN, GlassesThermalTelemetryLogger.severityFor(42.999f))
        assertEquals(ThermalSeverity.THROTTLE, GlassesThermalTelemetryLogger.severityFor(43.0f))
        assertEquals(ThermalSeverity.THROTTLE, GlassesThermalTelemetryLogger.severityFor(44.999f))
        assertEquals(ThermalSeverity.EMERGENCY, GlassesThermalTelemetryLogger.severityFor(45.0f))
        assertEquals(ThermalSeverity.EMERGENCY, GlassesThermalTelemetryLogger.severityFor(125.0f))
    }

    @Test
    fun mitigationRecommendationsStepDownRefreshAndBrightness() {
        val nominal = GlassesThermalTelemetryLogger.mitigationFor(ThermalSeverity.NOMINAL)
        val warn = GlassesThermalTelemetryLogger.mitigationFor(ThermalSeverity.WARN)
        val throttle = GlassesThermalTelemetryLogger.mitigationFor(ThermalSeverity.THROTTLE)
        val emergency = GlassesThermalTelemetryLogger.mitigationFor(ThermalSeverity.EMERGENCY)

        assertEquals(120, nominal.maxRefreshHz)
        assertEquals(1.0f, nominal.maxBrightnessFraction, eps)
        assertFalse(nominal.coolingRequired)

        assertEquals(90, warn.maxRefreshHz)
        assertEquals(0.85f, warn.maxBrightnessFraction, eps)
        assertFalse(warn.coolingRequired)

        assertEquals(72, throttle.maxRefreshHz)
        assertEquals(0.70f, throttle.maxBrightnessFraction, eps)
        assertFalse(throttle.coolingRequired)

        assertEquals(60, emergency.maxRefreshHz)
        assertEquals(0.40f, emergency.maxBrightnessFraction, eps)
        assertTrue(emergency.coolingRequired)

        assertTrue(nominal.maxRefreshHz > warn.maxRefreshHz)
        assertTrue(warn.maxRefreshHz > throttle.maxRefreshHz)
        assertTrue(throttle.maxRefreshHz > emergency.maxRefreshHz)
        assertTrue(nominal.maxBrightnessFraction > warn.maxBrightnessFraction)
        assertTrue(warn.maxBrightnessFraction > throttle.maxBrightnessFraction)
        assertTrue(throttle.maxBrightnessFraction > emergency.maxBrightnessFraction)
        assertTrue(nominal.summary.isNotBlank())
        assertTrue(warn.summary.isNotBlank())
        assertTrue(throttle.summary.isNotBlank())
        assertTrue(emergency.summary.isNotBlank())
    }

    // ───────────────────────────────────────────────────────────────────────
    // Snapshot statistics
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun emptySnapshotIsNominalWithNullMeasurements() {
        val logger = GlassesThermalTelemetryLogger()
        val snap = logger.snapshot(12_345L)

        assertEquals(12_345L, snap.generatedAtMillis)
        assertEquals(4, snap.zones.size)
        assertEquals(ThermalZone.entries.toSet(), snap.zones.keys)
        assertNull(snap.hottestZone)
        assertNull(snap.maxTemperatureC)
        assertEquals(ThermalSeverity.NOMINAL, snap.overallSeverity)
        assertEquals(
            GlassesThermalTelemetryLogger.mitigationFor(ThermalSeverity.NOMINAL),
            snap.recommendedMitigation,
        )
        assertFalse(snap.preemptiveThrottleRecommended)

        for (zone in ThermalZone.entries) {
            val zoneSnap = snap.zones.getValue(zone)
            assertEquals(zone, zoneSnap.zone)
            assertEquals(0, zoneSnap.sampleCount)
            assertNull(zoneSnap.currentC)
            assertNull(zoneSnap.minC)
            assertNull(zoneSnap.maxC)
            assertNull(zoneSnap.meanC)
            assertNull(zoneSnap.heatingSlopeCPerMin)
            assertNull(zoneSnap.timeToThrottleSeconds)
            assertEquals(ThermalSeverity.NOMINAL, zoneSnap.severity)
            assertEquals(120, zoneSnap.mitigation.maxRefreshHz)
        }
    }

    @Test
    fun snapshotComputesMinMaxMeanCurrentAndHottestZone() {
        val logger = GlassesThermalTelemetryLogger()
        logger.record(1_000L, ThermalZone.LEFT_TEMPLE_C, 39.0f)
        logger.record(2_000L, ThermalZone.LEFT_TEMPLE_C, 41.0f)
        logger.record(3_000L, ThermalZone.LEFT_TEMPLE_C, 40.0f)
        logger.record(1_000L, ThermalZone.RIGHT_TEMPLE_C, 38.0f)
        logger.record(1_000L, ThermalZone.NOSE_BRIDGE_C, 42.5f)
        logger.record(1_000L, ThermalZone.PUCK_SOC_C, 44.5f)

        val snap = logger.snapshot(50_000L)
        val left = snap.zones.getValue(ThermalZone.LEFT_TEMPLE_C)
        assertEquals(3, left.sampleCount)
        assertEquals(40.0f, left.currentC!!, eps)
        assertEquals(39.0f, left.minC!!, eps)
        assertEquals(41.0f, left.maxC!!, eps)
        assertEquals(40.0, left.meanC!!, epsDouble)
        assertEquals(ThermalSeverity.NOMINAL, left.severity)
        assertEquals(120, left.mitigation.maxRefreshHz)

        val nose = snap.zones.getValue(ThermalZone.NOSE_BRIDGE_C)
        assertEquals(ThermalSeverity.WARN, nose.severity)
        assertEquals(90, nose.mitigation.maxRefreshHz)

        val puck = snap.zones.getValue(ThermalZone.PUCK_SOC_C)
        assertEquals(ThermalSeverity.THROTTLE, puck.severity)
        assertEquals(72, puck.mitigation.maxRefreshHz)

        assertEquals(ThermalZone.PUCK_SOC_C, snap.hottestZone)
        assertEquals(44.5f, snap.maxTemperatureC!!, eps)
        assertEquals(ThermalSeverity.THROTTLE, snap.overallSeverity)
        assertEquals(72, snap.recommendedMitigation.maxRefreshHz)
        assertEquals(0.70f, snap.recommendedMitigation.maxBrightnessFraction, eps)
        assertFalse(snap.recommendedMitigation.coolingRequired)
    }

    @Test
    fun emergencyZoneDrivesOverallSeverityAndCoolingRecommendation() {
        val logger = GlassesThermalTelemetryLogger()
        logger.recordFrame(1_000L, 41.5f, 43.0f, 44.0f, 45.1f)
        val snap = logger.snapshot()

        assertEquals(ThermalSeverity.WARN, snap.zones.getValue(ThermalZone.LEFT_TEMPLE_C).severity)
        assertEquals(ThermalSeverity.THROTTLE, snap.zones.getValue(ThermalZone.RIGHT_TEMPLE_C).severity)
        assertEquals(ThermalSeverity.THROTTLE, snap.zones.getValue(ThermalZone.NOSE_BRIDGE_C).severity)
        assertEquals(ThermalSeverity.EMERGENCY, snap.zones.getValue(ThermalZone.PUCK_SOC_C).severity)
        assertEquals(ThermalZone.PUCK_SOC_C, snap.hottestZone)
        assertEquals(ThermalSeverity.EMERGENCY, snap.overallSeverity)
        assertEquals(60, snap.recommendedMitigation.maxRefreshHz)
        assertEquals(0.40f, snap.recommendedMitigation.maxBrightnessFraction, eps)
        assertTrue(snap.recommendedMitigation.coolingRequired)
        assertEquals(
            ThermalZone.PUCK_SOC_C,
            snap.zones.getValue(ThermalZone.PUCK_SOC_C).zone,
        )
    }

    // ───────────────────────────────────────────────────────────────────────
    // Slope & time-to-throttle prediction
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun computesHeatingSlopeAndTimeToThrottle() {
        val logger = GlassesThermalTelemetryLogger()
        val zone = ThermalZone.LEFT_TEMPLE_C
        logger.record(0L, zone, 40.0f)
        logger.record(30_000L, zone, 40.5f)
        logger.record(60_000L, zone, 41.0f)

        val snap = logger.snapshot(60_000L)
        val left = snap.zones.getValue(zone)
        assertEqualsDouble(1.0, left.heatingSlopeCPerMin)
        // From 41.0°C to 43.0°C at 1°C/min = 120 seconds.
        assertEqualsDouble(120.0, left.timeToThrottleSeconds, 1e-3)
        assertEquals(ThermalSeverity.WARN, left.severity)
        assertEquals(ThermalSeverity.WARN, snap.overallSeverity)
        assertTrue(snap.preemptiveThrottleRecommended)
        assertEquals(90, snap.recommendedMitigation.maxRefreshHz)
    }

    @Test
    fun slopeUsesLeastSquaresOverMultipleSamples() {
        val logger = GlassesThermalTelemetryLogger()
        val zone = ThermalZone.NOSE_BRIDGE_C
        logger.record(0L, zone, 40.0f)
        logger.record(10_000L, zone, 40.5f)
        logger.record(20_000L, zone, 41.0f)
        logger.record(30_000L, zone, 41.5f)

        val nose = logger.snapshot(30_000L).zones.getValue(zone)
        assertEqualsDouble(3.0, nose.heatingSlopeCPerMin)
        assertEquals(41.5f, nose.currentC!!, eps)
        // (43 - 41.5) / 3 °C/min * 60 = 30 seconds.
        assertEqualsDouble(30.0, nose.timeToThrottleSeconds, 1e-3)
    }

    @Test
    fun slopeWindowIgnoresSamplesOutsideRecentWindow() {
        val logger = GlassesThermalTelemetryLogger(
            slopeWindowMillis = 30_000L,
            minSlopeSpanMillis = 1_000L,
        )
        val zone = ThermalZone.RIGHT_TEMPLE_C
        logger.record(0L, zone, 30.0f)
        logger.record(20_000L, zone, 40.0f)
        logger.record(40_000L, zone, 42.0f)

        val right = logger.snapshot(40_000L).zones.getValue(zone)
        assertEquals(42.0f, right.maxC!!, eps)
        assertEquals(30.0f, right.minC!!, eps)
        // Only 20s -> 40k samples are in the 30s window: +2°C over 20s = 6°C/min.
        assertEqualsDouble(6.0, right.heatingSlopeCPerMin)
        assertEqualsDouble(10.0, right.timeToThrottleSeconds, 1e-3)
    }

    @Test
    fun slopeRequiresTwoSamplesAndMinimumTimeSpan() {
        val logger = GlassesThermalTelemetryLogger(
            slopeWindowMillis = 60_000L,
            minSlopeSpanMillis = 1_000L,
        )
        val zone = ThermalZone.PUCK_SOC_C
        logger.record(10_000L, zone, 42.0f)
        var puck = logger.snapshot(10_000L).zones.getValue(zone)
        assertNull(puck.heatingSlopeCPerMin)
        assertNull(puck.timeToThrottleSeconds)

        // Only 500 ms elapsed, below minSlopeSpanMillis.
        logger.record(10_500L, zone, 42.5f)
        puck = logger.snapshot(10_500L).zones.getValue(zone)
        assertNull(puck.heatingSlopeCPerMin)
        assertNull(puck.timeToThrottleSeconds)

        // 1000 ms span is accepted: +0.125°C over 1s = 7.5°C/min.
        val logger2 = GlassesThermalTelemetryLogger(
            slopeWindowMillis = 60_000L,
            minSlopeSpanMillis = 1_000L,
        )
        logger2.record(0L, zone, 42.0f)
        logger2.record(1_000L, zone, 42.125f)
        val puck2 = logger2.snapshot(1_000L).zones.getValue(zone)
        assertEqualsDouble(7.5, puck2.heatingSlopeCPerMin)
        // From 42.125°C to 43°C at 7.5°C/min = 7 seconds.
        assertEqualsDouble(7.0, puck2.timeToThrottleSeconds, 1e-3)
    }

    @Test
    fun duplicateTimestampsYieldNoSlope() {
        val logger = GlassesThermalTelemetryLogger()
        val zone = ThermalZone.LEFT_TEMPLE_C
        logger.record(5_000L, zone, 40.0f)
        logger.record(5_000L, zone, 41.0f)

        val left = logger.snapshot(5_000L).zones.getValue(zone)
        assertNull(left.heatingSlopeCPerMin)
        assertNull(left.timeToThrottleSeconds)
        assertEquals(41.0f, left.currentC!!, eps)
    }

    @Test
    fun stableOrCoolingTrendsDoNotPredictThrottle() {
        val stableLogger = GlassesThermalTelemetryLogger()
        val stableZone = ThermalZone.LEFT_TEMPLE_C
        stableLogger.record(0L, stableZone, 41.0f)
        stableLogger.record(10_000L, stableZone, 41.0f)
        stableLogger.record(20_000L, stableZone, 41.0f)
        val stable = stableLogger.snapshot(20_000L)
        val stableLeft = stable.zones.getValue(stableZone)
        assertEqualsDouble(0.0, stableLeft.heatingSlopeCPerMin, 1e-9)
        assertNull(stableLeft.timeToThrottleSeconds)
        assertFalse(stable.preemptiveThrottleRecommended)

        val coolingLogger = GlassesThermalTelemetryLogger()
        coolingLogger.record(0L, stableZone, 42.0f)
        coolingLogger.record(10_000L, stableZone, 41.5f)
        coolingLogger.record(20_000L, stableZone, 41.0f)
        val cooling = coolingLogger.snapshot(20_000L)
        val coolingLeft = cooling.zones.getValue(stableZone)
        assertTrue(coolingLeft.heatingSlopeCPerMin!! < 0.0)
        assertNull(coolingLeft.timeToThrottleSeconds)
        assertFalse(cooling.preemptiveThrottleRecommended)
        assertEquals(ThermalSeverity.WARN, coolingLeft.severity)
    }

    @Test
    fun timeToThrottleIsZeroAtOrAboveThrottleThreshold() {
        val logger = GlassesThermalTelemetryLogger()
        val zone = ThermalZone.RIGHT_TEMPLE_C
        logger.record(0L, zone, 43.0f)
        logger.record(10_000L, zone, 44.0f)

        val snap = logger.snapshot(10_000L)
        val right = snap.zones.getValue(zone)
        assertEquals(ThermalSeverity.THROTTLE, right.severity)
        assertEqualsDouble(0.0, right.timeToThrottleSeconds)
        // Already in THROTTLE band, so this is not a preemptive prediction.
        assertFalse(snap.preemptiveThrottleRecommended)

        val logger2 = GlassesThermalTelemetryLogger()
        logger2.record(0L, zone, 45.0f)
        val emergency = logger2.snapshot(0L)
        assertEquals(ThermalSeverity.EMERGENCY, emergency.zones.getValue(zone).severity)
        assertEqualsDouble(0.0, emergency.zones.getValue(zone).timeToThrottleSeconds)
    }

    @Test
    fun preemptiveThrottleRespectsPredictionHorizon() {
        fun snapshotForHorizon(horizon: Double): ThermalTelemetrySnapshot {
            val logger = GlassesThermalTelemetryLogger(predictionHorizonSeconds = horizon)
            val zone = ThermalZone.NOSE_BRIDGE_C
            logger.record(0L, zone, 41.0f)
            logger.record(10_000L, zone, 41.5f)
            // Slope = 3°C/min; from 41.5 to 43 = 1.5 / 3 * 60 = 30 s.
            return logger.snapshot(10_000L)
        }

        val within = snapshotForHorizon(30.1)
        assertEquals(ThermalSeverity.WARN, within.overallSeverity)
        assertTrue(within.preemptiveThrottleRecommended)

        val wider = snapshotForHorizon(31.0)
        assertTrue(wider.preemptiveThrottleRecommended)

        val tooShort = snapshotForHorizon(29.9)
        assertFalse(tooShort.preemptiveThrottleRecommended)
    }

    @Test
    fun outOfOrderTimestampsUseNewestTimestampAsCurrent() {
        val logger = GlassesThermalTelemetryLogger()
        val zone = ThermalZone.LEFT_TEMPLE_C
        logger.record(10_000L, zone, 42.0f)
        logger.record(0L, zone, 40.0f)

        val left = logger.snapshot(10_000L).zones.getValue(zone)
        assertEquals(42.0f, left.currentC!!, eps)
        assertEquals(10_000L, logger.latestTimestampMillis())
        // +2°C over 10s = 12°C/min; time to 43 = (1/12)*60 = 5s.
        assertEqualsDouble(12.0, left.heatingSlopeCPerMin)
        assertEqualsDouble(5.0, left.timeToThrottleSeconds, 1e-3)
    }

    // ───────────────────────────────────────────────────────────────────────
    // CSV export
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun csvExportIsSortedCleanAndIncludesSeverity() {
        val logger = GlassesThermalTelemetryLogger()
        logger.record(2_000L, ThermalZone.LEFT_TEMPLE_C, 43.0f)
        logger.record(1_000L, ThermalZone.RIGHT_TEMPLE_C, 40.0f)
        logger.record(1_000L, ThermalZone.LEFT_TEMPLE_C, 41.25f)
        logger.record(2_000L, ThermalZone.NOSE_BRIDGE_C, 45.0f)
        logger.record(3_000L, ThermalZone.PUCK_SOC_C, Float.NaN)
        logger.record(3_000L, ThermalZone.PUCK_SOC_C, 130.0f)

        val expected = "timestamp_ms,zone,temperature_c,severity\n" +
            "1000,LEFT_TEMPLE_C,41.25,WARN\n" +
            "1000,RIGHT_TEMPLE_C,40.00,NOMINAL\n" +
            "2000,LEFT_TEMPLE_C,43.00,THROTTLE\n" +
            "2000,NOSE_BRIDGE_C,45.00,EMERGENCY\n"
        assertEquals(expected, logger.exportCsv())
        assertFalse(logger.exportCsv().contains("NaN"))
    }

    @Test
    fun csvExportOnlyIncludesSamplesStillInRingBuffer() {
        val logger = GlassesThermalTelemetryLogger(capacity = 2)
        val zone = ThermalZone.LEFT_TEMPLE_C
        logger.record(0L, zone, 39.0f)
        logger.record(1_000L, zone, 40.0f)
        logger.record(2_000L, zone, 41.0f)
        logger.record(3_000L, zone, 41.5f)

        val lines = logger.exportCsv().trimEnd('\n').lines()
        assertEquals(3, lines.size)
        assertEquals("timestamp_ms,zone,temperature_c,severity", lines[0])
        assertTrue(lines[1].startsWith("2000,LEFT_TEMPLE_C,41.00,WARN"))
        assertTrue(lines[2].startsWith("3000,LEFT_TEMPLE_C,41.50,WARN"))
        assertFalse(logger.exportCsv().contains("39.00"))
    }

    // ───────────────────────────────────────────────────────────────────────
    // JSON export
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun jsonExportContainsThresholdsSummariesAndSamples() {
        val logger = GlassesThermalTelemetryLogger(
            capacity = 10,
            predictionHorizonSeconds = 180.0,
        )
        logger.record(0L, ThermalZone.LEFT_TEMPLE_C, 40.0f)
        logger.record(60_000L, ThermalZone.LEFT_TEMPLE_C, 42.0f)
        logger.record(1_000L, ThermalZone.RIGHT_TEMPLE_C, 43.5f)
        logger.record(2_000L, ThermalZone.RIGHT_TEMPLE_C, Float.NaN)

        val raw = logger.exportJson(generatedAtMillis = 999_999L)
        assertFalse(raw.contains("NaN"))

        val root = Json.parseToJsonElement(raw).jsonObject
        assertEquals(1, root.getValue("schemaVersion").jsonPrimitive.int)
        assertEquals(999_999L, root.getValue("generatedAtMillis").jsonPrimitive.long)
        assertEquals(10, root.getValue("capacity").jsonPrimitive.int)
        assertEquals(60_000L, root.getValue("slopeWindowMillis").jsonPrimitive.long)
        assertEquals(180.0, root.getValue("predictionHorizonSeconds").jsonPrimitive.double, epsDouble)
        assertEquals(3, root.getValue("totalSamples").jsonPrimitive.int)
        assertEquals("THROTTLE", root.getValue("overallSeverity").jsonPrimitive.content)
        assertEquals("RIGHT_TEMPLE_C", root.getValue("hottestZone").jsonPrimitive.content)
        assertEquals(43.5f, root.getValue("maxTemperatureC").jsonPrimitive.float, eps)
        assertTrue(root.getValue("preemptiveThrottleRecommended").jsonPrimitive.boolean)

        val thresholds = root.getValue("thresholds").jsonObject
        assertEquals(41.0f, thresholds.getValue("warnC").jsonPrimitive.float, eps)
        assertEquals(43.0f, thresholds.getValue("throttleC").jsonPrimitive.float, eps)
        assertEquals(45.0f, thresholds.getValue("emergencyC").jsonPrimitive.float, eps)
        assertEquals(-40.0f, thresholds.getValue("minValidC").jsonPrimitive.float, eps)
        assertEquals(125.0f, thresholds.getValue("maxValidC").jsonPrimitive.float, eps)

        val mitigation = root.getValue("recommendedMitigation").jsonObject
        assertEquals(72, mitigation.getValue("maxRefreshHz").jsonPrimitive.int)
        assertEquals(0.70f, mitigation.getValue("maxBrightnessFraction").jsonPrimitive.float, eps)
        assertFalse(mitigation.getValue("coolingRequired").jsonPrimitive.boolean)
        assertTrue(mitigation.getValue("summary").jsonPrimitive.content.contains("72"))

        val zones = root.getValue("zones").jsonArray
        assertEquals(4, zones.size)
        val zonesByKey = zones.associate {
            val obj = it.jsonObject
            obj.getValue("zone").jsonPrimitive.content to obj
        }
        assertEquals(
            ThermalZone.entries.map { it.name },
            zones.map { it.jsonObject.getValue("zone").jsonPrimitive.content },
        )

        val left = zonesByKey.getValue("LEFT_TEMPLE_C")
        assertEquals(2, left.getValue("sampleCount").jsonPrimitive.int)
        assertEquals(42.0f, left.getValue("currentC").jsonPrimitive.float, eps)
        assertEquals(40.0f, left.getValue("minC").jsonPrimitive.float, eps)
        assertEquals(42.0f, left.getValue("maxC").jsonPrimitive.float, eps)
        assertEquals(41.0, left.getValue("meanC").jsonPrimitive.double, epsDouble)
        assertEquals(2.0, left.getValue("heatingSlopeCPerMin").jsonPrimitive.double, epsDouble)
        assertEquals(30.0, left.getValue("timeToThrottleSeconds").jsonPrimitive.double, 1e-3)
        assertEquals("WARN", left.getValue("severity").jsonPrimitive.content)
        assertEquals(
            90,
            left.getValue("mitigation").jsonObject.getValue("maxRefreshHz").jsonPrimitive.int,
        )

        val right = zonesByKey.getValue("RIGHT_TEMPLE_C")
        assertEquals(1, right.getValue("sampleCount").jsonPrimitive.int)
        assertEquals(43.5f, right.getValue("currentC").jsonPrimitive.float, eps)
        assertTrue(right.getValue("heatingSlopeCPerMin") is JsonNull)
        assertEquals("THROTTLE", right.getValue("severity").jsonPrimitive.content)
        assertEquals(0.0, right.getValue("timeToThrottleSeconds").jsonPrimitive.double, epsDouble)

        val nose = zonesByKey.getValue("NOSE_BRIDGE_C")
        assertEquals(0, nose.getValue("sampleCount").jsonPrimitive.int)
        assertTrue(nose.getValue("currentC") is JsonNull)
        assertTrue(nose.getValue("meanC") is JsonNull)
        assertEquals("NOMINAL", nose.getValue("severity").jsonPrimitive.content)

        val samples = root.getValue("samples").jsonArray
        assertEquals(3, samples.size)
        assertEquals(0L, samples[0].jsonObject.getValue("timestampMillis").jsonPrimitive.long)
        assertEquals("LEFT_TEMPLE_C", samples[0].jsonObject.getValue("zone").jsonPrimitive.content)
        assertEquals(40.0f, samples[0].jsonObject.getValue("temperatureC").jsonPrimitive.float, eps)
        assertEquals("NOMINAL", samples[0].jsonObject.getValue("severity").jsonPrimitive.content)

        assertEquals(1_000L, samples[1].jsonObject.getValue("timestampMillis").jsonPrimitive.long)
        assertEquals("RIGHT_TEMPLE_C", samples[1].jsonObject.getValue("zone").jsonPrimitive.content)
        assertEquals("THROTTLE", samples[1].jsonObject.getValue("severity").jsonPrimitive.content)

        assertEquals(60_000L, samples[2].jsonObject.getValue("timestampMillis").jsonPrimitive.long)
        assertEquals("LEFT_TEMPLE_C", samples[2].jsonObject.getValue("zone").jsonPrimitive.content)
        assertEquals(42.0f, samples[2].jsonObject.getValue("temperatureC").jsonPrimitive.float, eps)
        assertEquals("WARN", samples[2].jsonObject.getValue("severity").jsonPrimitive.content)
    }

    @Test
    fun jsonExportForEmptyLoggerIsValidAndNominal() {
        val logger = GlassesThermalTelemetryLogger()
        val raw = logger.exportJson()
        val root = Json.parseToJsonElement(raw).jsonObject

        assertEquals(0L, root.getValue("generatedAtMillis").jsonPrimitive.long)
        assertEquals(0, root.getValue("totalSamples").jsonPrimitive.int)
        assertEquals("NOMINAL", root.getValue("overallSeverity").jsonPrimitive.content)
        assertTrue(root.getValue("hottestZone") is JsonNull)
        assertTrue(root.getValue("maxTemperatureC") is JsonNull)
        assertFalse(root.getValue("preemptiveThrottleRecommended").jsonPrimitive.boolean)
        assertEquals(
            120,
            root.getValue("recommendedMitigation").jsonObject
                .getValue("maxRefreshHz").jsonPrimitive.int,
        )
        assertTrue(root.getValue("samples") is JsonArray)
        assertTrue((root.getValue("samples") as JsonArray).isEmpty())
        assertEquals(4, root.getValue("zones").jsonArray.size)
        for (zoneJson in root.getValue("zones").jsonArray) {
            val zone = zoneJson.jsonObject
            assertEquals(0, zone.getValue("sampleCount").jsonPrimitive.int)
            assertTrue(zone.getValue("currentC") is JsonNull)
            assertEquals("NOMINAL", zone.getValue("severity").jsonPrimitive.content)
        }
    }

    @Test
    fun jsonExportDefaultsGeneratedAtToLatestObservedTimestamp() {
        val logger = GlassesThermalTelemetryLogger()
        logger.record(12_345L, ThermalZone.LEFT_TEMPLE_C, 40.0f)
        logger.record(67_890L, ThermalZone.PUCK_SOC_C, 41.0f)
        logger.record(50_000L, ThermalZone.NOSE_BRIDGE_C, 39.0f)

        val first = Json.parseToJsonElement(logger.exportJson()).jsonObject
        assertEquals(67_890L, first.getValue("generatedAtMillis").jsonPrimitive.long)
        assertEquals(logger.exportJson(), logger.exportJson())
    }

    // ───────────────────────────────────────────────────────────────────────
    // Concurrency
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun concurrentRecordingKeepsPerZoneCountsConsistent() {
        val logger = GlassesThermalTelemetryLogger(capacity = 150)
        val start = CountDownLatch(1)
        val threads = ThermalZone.entries.map { zone ->
            thread {
                start.await()
                for (i in 0 until 200) {
                    logger.record(i.toLong(), zone, 35.0f + (i % 10) * 0.5f)
                }
            }
        }
        start.countDown()
        threads.forEach { it.join() }

        for (zone in ThermalZone.entries) {
            assertEquals(150, logger.sampleCount(zone))
        }
        val snap = logger.snapshot(1_000L)
        assertEquals(4, snap.zones.size)
        assertTrue(snap.maxTemperatureC!! <= 40.0f)
        val csvLines = logger.exportCsv().trimEnd('\n').lines()
        assertEquals(1 + 4 * 150, csvLines.size)
    }
}
