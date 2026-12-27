package com.bloodaura.workspace.gaming

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class FlightSimInstrumentHudTest {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    // ── Fixtures & helpers ──────────────────────────────────────────────────

    /** Normal cruise: airborne, safe envelope, no caution flags. */
    private fun cruiseInput() = FlightHudInput(
        platform = FlightSimPlatform.MSFS,
        pitchDeg = 2f,
        rollDeg = 0f,
        headingDeg = 270f,
        indicatedAirspeedKts = 140f,
        barometricAltitudeFt = 8500f,
        verticalSpeedFpm = 0f,
        angleOfAttackDeg = 3f,
        gLoad = 1f,
        sideslipDeg = 0f,
        flightPathPitchDeg = null,
        radioAltitudeFt = 5000f,
        onGround = false,
    )

    private fun render(
        input: FlightHudInput = cruiseInput(),
        config: FlightHudConfig = FlightHudConfig(),
        timestampMillis: Long = 42L,
    ): FlightHudFrame =
        FlightSimInstrumentHud.computeFrame(input, config, timestampMillis = timestampMillis)

    private fun assertClose(expected: Float, actual: Float, delta: Float = 1e-3f, message: String = "") {
        assertEquals(message, expected, actual, delta)
    }

    private fun assertFinite(value: Float, name: String = "value") {
        assertTrue("$name must be finite but was $value", value.isFinite())
    }

    private fun assertAllFinite(frame: FlightHudFrame) {
        val topLevel = mapOf(
            "pitchDeg" to frame.pitchDeg,
            "rollDeg" to frame.rollDeg,
            "headingDeg" to frame.headingDeg,
            "indicatedAirspeedKts" to frame.indicatedAirspeedKts,
            "barometricAltitudeFt" to frame.barometricAltitudeFt,
            "radioAltitudeFt" to frame.radioAltitudeFt,
            "verticalSpeedFpm" to frame.verticalSpeedFpm,
            "angleOfAttackDeg" to frame.angleOfAttackDeg,
            "gLoad" to frame.gLoad,
            "sideslipDeg" to frame.sideslipDeg,
            "flightPathPitchDeg" to frame.flightPathPitchDeg,
        )
        topLevel.forEach { (name, value) -> assertFinite(value, name) }

        frame.pitchLadder.forEach { rung ->
            listOf(
                rung.pitchDeg, rung.startXDeg, rung.startYDeg,
                rung.endXDeg, rung.endYDeg, rung.labelXDeg, rung.labelYDeg,
            ).forEach { assertFinite(it, "ladder rung") }
        }
        frame.bankPointer.let { bank ->
            listOf(
                bank.rollDeg, bank.pointerAngleDeg, bank.pointerXDeg, bank.pointerYDeg,
                bank.arcRadiusDeg, bank.bankLimitDeg,
            ).forEach { assertFinite(it, "bank pointer") }
            bank.ticks.forEach { tick ->
                listOf(tick.angleDeg, tick.xDeg, tick.yDeg).forEach { assertFinite(it, "bank tick") }
            }
        }
        listOf(frame.airspeedTape, frame.altitudeTape).forEach { tape ->
            listOf(
                tape.currentValue, tape.minValue, tape.maxValue, tape.halfSpan, tape.halfHeightDeg,
            ).forEach { assertFinite(it, "tape") }
            tape.ticks.forEach { tick ->
                listOf(tick.value, tick.offsetDeg).forEach { assertFinite(it, "tape tick") }
            }
        }
        frame.headingTape.let { tape ->
            listOf(
                tape.headingDeg, tape.halfSpanDeg, tape.halfWidthDeg,
            ).forEach { assertFinite(it, "heading tape") }
            tape.ticks.forEach { tick ->
                listOf(tick.headingDeg, tick.offsetXDeg).forEach { assertFinite(it, "heading tick") }
            }
        }
        frame.flightPathVector.let { fpv ->
            listOf(fpv.xDeg, fpv.yDeg, fpv.rawXDeg, fpv.rawYDeg)
                .forEach { assertFinite(it, "fpv") }
        }
        listOf(frame.gLoadBar, frame.aoaBar).forEach { bar ->
            listOf(
                bar.value, bar.limit, bar.rangeMin, bar.rangeMax, bar.fillFraction, bar.limitFraction,
            ).forEach { assertFinite(it, "bar") }
        }
    }

    private fun assertLadderWithinWindow(frame: FlightHudFrame) {
        val halfW = FlightSimInstrumentHud.LADDER_HALF_WIDTH_DEG
        val halfH = FlightSimInstrumentHud.LADDER_HALF_HEIGHT_DEG
        frame.pitchLadder.forEach { rung ->
            assertTrue(abs(rung.startXDeg) <= halfW + 1e-3f)
            assertTrue(abs(rung.endXDeg) <= halfW + 1e-3f)
            assertTrue(abs(rung.startYDeg) <= halfH + 1e-3f)
            assertTrue(abs(rung.endYDeg) <= halfH + 1e-3f)
            assertTrue(abs(rung.labelXDeg) <= halfW + 1e-3f)
            assertTrue(abs(rung.labelYDeg) <= halfH + 1e-3f)
        }
    }

    // ── Optics, palette & FOV ──────────────────────────────────────────────

    @Test
    fun `void is transparent black and FOV matches aura`() {
        assertEquals(0L, FlightHudOptics.VOID_BACKGROUND_ARGB)
        assertEquals(0x00000000L, FlightSimInstrumentHud.VOID_COLOR_ARGB)
        assertEquals("#000000", FlightHudOptics.VOID_BACKGROUND_HEX)
        assertEquals("#000000", FlightSimInstrumentHud.VOID_COLOR_HEX)
        assertEquals(70f, FlightHudOptics.FOV_DIAGONAL_DEG, 0f)
        assertEquals(61.4f, FlightHudOptics.HORIZONTAL_FOV_DEG, 0f)
        assertEquals(40.7f, FlightHudOptics.VERTICAL_FOV_DEG, 0f)
        assertEquals(70f, FlightSimInstrumentHud.FOV_DIAGONAL_DEG, 0f)
        assertEquals(61.4f, FlightSimInstrumentHud.HORIZONTAL_FOV_DEG, 0f)
        assertEquals(40.7f, FlightSimInstrumentHud.VERTICAL_FOV_DEG, 0f)

        val frame = render()
        assertEquals(0L, frame.backgroundArgb)
        assertEquals("#000000", frame.backgroundHex)
        assertEquals(0L, frame.layout.backgroundArgb)
        assertEquals("#000000", frame.layout.backgroundHex)

        // Additive instrument colors are opaque RGB and never black.
        listOf(
            FlightHudOptics.COLOR_PRIMARY,
            FlightHudOptics.COLOR_CYAN,
            FlightHudOptics.COLOR_AMBER,
            FlightHudOptics.COLOR_CRIMSON,
            FlightHudOptics.COLOR_WHITE,
        ).forEach { argb ->
            assertEquals(0xFF000000L, argb and 0xFF000000L)
            assertTrue((argb and 0xFFFFFFL) != 0L)
        }
    }

    @Test
    fun `peripheral-safe layout fits inside Aura FOV with margin`() {
        val frame = render()
        val layout = frame.layout
        val expectedSafeHalfWidth = 61.4f * 0.5f * 0.88f
        val expectedSafeHalfHeight = 40.7f * 0.5f * 0.88f
        assertClose(expectedSafeHalfWidth, layout.safeHalfWidthDeg)
        assertClose(expectedSafeHalfHeight, layout.safeHalfHeightDeg)
        assertClose(27.016f, layout.safeHalfWidthDeg)
        assertClose(17.908f, layout.safeHalfHeightDeg)
        assertEquals(61.4f, layout.horizontalFovDeg, 0f)
        assertEquals(40.7f, layout.verticalFovDeg, 0f)

        val fullHalfW = layout.horizontalFovDeg * 0.5f
        val fullHalfH = layout.verticalFovDeg * 0.5f
        val safeW = layout.safeHalfWidthDeg
        val safeH = layout.safeHalfHeightDeg
        val tapeHalfW = 2.5f
        val headingHalfH = 1.5f
        val barHalfH = 0.75f
        val cautionHalfH = 1.5f

        // Airspeed & altitude tapes stay laterally peripheral but inside the safe band.
        assertTrue(abs(layout.airspeedTapeCenterXDeg) + tapeHalfW <= safeW)
        assertTrue(abs(layout.altitudeTapeCenterXDeg) + tapeHalfW <= safeW)
        assertTrue(abs(layout.airspeedTapeCenterXDeg) + tapeHalfW < fullHalfW)
        assertTrue(abs(layout.altitudeTapeCenterXDeg) + tapeHalfW < fullHalfW)
        assertTrue(abs(layout.airspeedTapeCenterYDeg) + layout.tapeHalfHeightDeg <= safeH)
        assertTrue(abs(layout.altitudeTapeCenterYDeg) + layout.tapeHalfHeightDeg <= safeH)

        // Heading tape sits at the top edge inside the safe band.
        assertTrue(layout.headingTapeCenterYDeg + headingHalfH <= safeH)
        assertTrue(layout.headingTapeCenterXDeg + layout.headingTapeHalfWidthDeg <= safeW)

        // Pitch ladder sits in the central boresight cone.
        assertEquals(0f, layout.pitchLadderCenterXDeg, 0f)
        assertEquals(0f, layout.pitchLadderCenterYDeg, 0f)
        assertTrue(layout.pitchLadderHalfWidthDeg <= safeW)
        assertTrue(layout.pitchLadderHalfHeightDeg <= safeH)

        // Bank arc is inside the safe band and below the heading tape.
        assertTrue(layout.bankArcRadiusDeg <= safeH)
        assertTrue(layout.bankArcRadiusDeg + headingHalfH <= layout.headingTapeCenterYDeg)
        assertTrue(layout.bankArcRadiusDeg * sin(Math.toRadians(60.0)).toFloat() <= safeW)

        // Bottom bars are stacked below the ladder without overlap and inside safe height.
        val gTop = layout.gLoadBarCenterYDeg + barHalfH
        val gBottom = layout.gLoadBarCenterYDeg - barHalfH
        val aoaTop = layout.aoaBarCenterYDeg + barHalfH
        val aoaBottom = layout.aoaBarCenterYDeg - barHalfH
        assertTrue(gTop < -layout.pitchLadderHalfHeightDeg)
        assertTrue(aoaTop < gBottom)
        assertTrue(aoaBottom >= -safeH)
        assertTrue(abs(layout.gLoadBarCenterXDeg) <= safeW)
        assertTrue(abs(layout.aoaBarCenterXDeg) <= safeW)

        // Caution cluster stays in the safe band.
        assertTrue(abs(layout.cautionCenterYDeg) + cautionHalfH <= safeH)
        assertTrue(abs(layout.cautionCenterXDeg) <= safeW)

        // All instrument placements stay inside the full FOV as well.
        listOf(
            layout.airspeedTapeCenterXDeg to layout.airspeedTapeCenterYDeg,
            layout.altitudeTapeCenterXDeg to layout.altitudeTapeCenterYDeg,
            layout.headingTapeCenterXDeg to layout.headingTapeCenterYDeg,
            layout.gLoadBarCenterXDeg to layout.gLoadBarCenterYDeg,
            layout.aoaBarCenterXDeg to layout.aoaBarCenterYDeg,
            layout.cautionCenterXDeg to layout.cautionCenterYDeg,
        ).forEach { (x, y) ->
            assertTrue(abs(x) < fullHalfW)
            assertTrue(abs(y) < fullHalfH)
        }
    }

    // ── Pitch ladder ────────────────────────────────────────────────────────

    @Test
    fun `level flight draws conformal five degree ladder around horizon`() {
        val frame = render(cruiseInput().copy(pitchDeg = 0f, rollDeg = 0f))
        assertEquals(listOf(-10f, -5f, 0f, 5f, 10f), frame.pitchLadder.map { it.pitchDeg })
        assertEquals(listOf("-10", "-5", "0", "5", "10"), frame.pitchLadder.map { it.label })
        frame.pitchLadder.zipWithNext().forEach { (a, b) ->
            assertEquals(5f, b.pitchDeg - a.pitchDeg, 0f)
        }

        val horizon = frame.pitchLadder.first { it.isHorizon }
        assertEquals(0f, horizon.pitchDeg, 0f)
        assertFalse(horizon.isPositive)
        assertFalse(horizon.isClipped)
        assertClose(-10f, horizon.startXDeg)
        assertClose(0f, horizon.startYDeg)
        assertClose(10f, horizon.endXDeg)
        assertClose(0f, horizon.endYDeg)
        assertClose(0f, horizon.labelXDeg)
        assertClose(0f, horizon.labelYDeg)

        val plusFive = frame.pitchLadder.first { it.pitchDeg == 5f }
        assertTrue(plusFive.isPositive)
        assertFalse(plusFive.isClipped)
        assertClose(-6f, plusFive.startXDeg)
        assertClose(6f, plusFive.endXDeg)
        assertClose(5f, plusFive.startYDeg)
        assertClose(5f, plusFive.endYDeg)
        assertClose(0f, plusFive.labelXDeg)
        assertClose(5f, plusFive.labelYDeg)

        val minusTen = frame.pitchLadder.first { it.pitchDeg == -10f }
        assertFalse(minusTen.isPositive)
        assertClose(-10f, minusTen.startYDeg)
        assertClose(-10f, minusTen.endYDeg)

        frame.pitchLadder.filter { !it.isHorizon }.forEach { rung ->
            assertClose(12f, rung.endXDeg - rung.startXDeg)
        }
        assertLadderWithinWindow(frame)
    }

    @Test
    fun `pitch ladder tracks aircraft pitch conformally`() {
        val tenUp = render(cruiseInput().copy(pitchDeg = 10f, rollDeg = 0f))
        assertEquals(listOf(0f, 5f, 10f, 15f, 20f), tenUp.pitchLadder.map { it.pitchDeg })
        val centerRung = tenUp.pitchLadder.first { it.pitchDeg == 10f }
        assertClose(0f, centerRung.startYDeg)
        assertClose(0f, centerRung.endYDeg)
        assertClose(0f, centerRung.labelYDeg)

        val fractional = render(cruiseInput().copy(pitchDeg = 7.5f, rollDeg = 0f))
        assertEquals(listOf(0f, 5f, 10f, 15f), fractional.pitchLadder.map { it.pitchDeg })
        val rung10 = fractional.pitchLadder.first { it.pitchDeg == 10f }
        assertClose(2.5f, rung10.startYDeg)
        assertClose(2.5f, rung10.labelYDeg)
        val rung5 = fractional.pitchLadder.first { it.pitchDeg == 5f }
        assertClose(-2.5f, rung5.startYDeg)

        val steep = render(cruiseInput().copy(pitchDeg = 45f, rollDeg = 0f))
        assertEquals(listOf(35f, 40f, 45f, 50f, 55f), steep.pitchLadder.map { it.pitchDeg })
        assertClose(0f, steep.pitchLadder.first { it.pitchDeg == 45f }.startYDeg)

        val noseDown = render(cruiseInput().copy(pitchDeg = -20f, rollDeg = 0f))
        assertEquals(listOf(-30f, -25f, -20f, -15f, -10f), noseDown.pitchLadder.map { it.pitchDeg })
        val minus20 = noseDown.pitchLadder.first { it.pitchDeg == -20f }
        assertClose(0f, minus20.startYDeg)
        assertFalse(minus20.isPositive)

        // Pitch clamp keeps extreme values inside the envelope.
        val vertical = render(cruiseInput().copy(pitchDeg = 90f, rollDeg = 0f))
        assertEquals(listOf(80f, 85f, 90f), vertical.pitchLadder.map { it.pitchDeg })
        assertTrue(vertical.pitchLadder.any { it.pitchDeg == 90f && !it.isClipped })
        assertTrue(vertical.inputSanitized.not()) // 90 is the legal boundary
    }

    @Test
    fun `pitch ladder rotates counter-clockwise for right bank`() {
        val rightBank = render(cruiseInput().copy(pitchDeg = 0f, rollDeg = 30f))
        val horizon = rightBank.pitchLadder.first { it.isHorizon }
        val cos30 = cos(Math.toRadians(30.0)).toFloat()
        val sin30 = sin(Math.toRadians(30.0)).toFloat()
        assertClose(-10f * cos30, horizon.startXDeg)
        assertClose(-10f * sin30, horizon.startYDeg)
        assertClose(10f * cos30, horizon.endXDeg)
        assertClose(10f * sin30, horizon.endYDeg)
        assertClose(0f, horizon.labelXDeg)
        assertClose(0f, horizon.labelYDeg)
        // Right side of horizon rises when banking right.
        assertTrue(horizon.endYDeg > horizon.startYDeg)

        val leftBank = render(cruiseInput().copy(pitchDeg = 0f, rollDeg = -30f))
        val leftHorizon = leftBank.pitchLadder.first { it.isHorizon }
        assertClose(-10f * cos30, leftHorizon.startXDeg)
        assertClose(10f * sin30, leftHorizon.startYDeg)
        assertClose(10f * cos30, leftHorizon.endXDeg)
        assertClose(-10f * sin30, leftHorizon.endYDeg)
        assertTrue(leftHorizon.startYDeg > leftHorizon.endYDeg)

        // At 30° bank the +10° rung reaches the window edge and is clipped.
        assertTrue(rightBank.pitchLadder.any { it.isClipped })
        assertLadderWithinWindow(rightBank)
        assertLadderWithinWindow(leftBank)
    }

    @Test
    fun `pitch ladder clips to window across pitch and roll envelope`() {
        var pitch = -90f
        while (pitch <= 90f) {
            var roll = -180f
            while (roll <= 180f) {
                val frame = render(
                    cruiseInput().copy(pitchDeg = pitch, rollDeg = roll)
                )
                assertFalse(
                    "empty ladder at pitch=$pitch roll=$roll",
                    frame.pitchLadder.isEmpty(),
                )
                assertAllFinite(frame)
                assertLadderWithinWindow(frame)
                frame.pitchLadder.forEach { rung ->
                    assertEquals(0f, rung.pitchDeg % 5f, 1e-4f)
                    assertTrue(rung.pitchDeg in -90f..90f)
                    assertEquals(rung.pitchDeg.toInt().toString(), rung.label)
                    assertEquals(rung.pitchDeg == 0f, rung.isHorizon)
                    assertEquals(rung.pitchDeg > 0f, rung.isPositive)
                }
                assertTrue(frame.pitchLadder.size <= 37)
                roll += 37f
            }
            pitch += 13.5f
        }

        // 90° bank turns horizon rung vertical.
        val knifeEdge = render(cruiseInput().copy(pitchDeg = 0f, rollDeg = 90f))
        val horizon = knifeEdge.pitchLadder.first { it.isHorizon }
        assertClose(0f, horizon.startXDeg)
        assertClose(-10f, horizon.startYDeg)
        assertClose(0f, horizon.endXDeg)
        assertClose(10f, horizon.endYDeg)
        assertLadderWithinWindow(knifeEdge)
    }

    // ── Roll / bank pointer ─────────────────────────────────────────────────

    @Test
    fun `bank pointer maps roll to arc with steep and inverted flags`() {
        val level = render(cruiseInput().copy(rollDeg = 0f))
        val pointer = level.bankPointer
        assertEquals(11, pointer.ticks.size)
        assertEquals(
            listOf(-60f, -45f, -30f, -20f, -10f, 0f, 10f, 20f, 30f, 45f, 60f),
            pointer.ticks.map { it.angleDeg },
        )
        assertEquals(13f, pointer.arcRadiusDeg, 0f)
        assertEquals(45f, pointer.bankLimitDeg, 0f)
        assertEquals(0f, pointer.pointerAngleDeg, 0f)
        assertClose(0f, pointer.pointerXDeg)
        assertClose(13f, pointer.pointerYDeg)
        assertFalse(pointer.isSteep)
        assertFalse(pointer.isInverted)

        val topTick = pointer.ticks.first { it.angleDeg == 0f }
        assertClose(0f, topTick.xDeg)
        assertClose(13f, topTick.yDeg)
        assertTrue(topTick.isMajor)

        val thirtyTick = pointer.ticks.first { it.angleDeg == 30f }
        assertClose(13f * 0.5f, thirtyTick.xDeg)
        assertClose(13f * cos(Math.toRadians(30.0)).toFloat(), thirtyTick.yDeg)
        assertTrue(thirtyTick.isMajor)

        val minusSixtyTick = pointer.ticks.first { it.angleDeg == -60f }
        assertClose(-13f * sin(Math.toRadians(60.0)).toFloat(), minusSixtyTick.xDeg)
        assertClose(13f * 0.5f, minusSixtyTick.yDeg)
        assertTrue(minusSixtyTick.isMajor)

        val twentyTick = pointer.ticks.first { it.angleDeg == 20f }
        assertFalse(twentyTick.isMajor)
        val tenTick = pointer.ticks.first { it.angleDeg == -10f }
        assertFalse(tenTick.isMajor)

        val rightBank = render(cruiseInput().copy(rollDeg = 30f)).bankPointer
        assertClose(6.5f, rightBank.pointerXDeg)
        assertClose(13f * cos(Math.toRadians(30.0)).toFloat(), rightBank.pointerYDeg)
        assertFalse(rightBank.isSteep)

        val limit = render(cruiseInput().copy(rollDeg = 45f)).bankPointer
        assertFalse(limit.isSteep)
        val steep = render(cruiseInput().copy(rollDeg = 46f)).bankPointer
        assertTrue(steep.isSteep)
        assertFalse(steep.isInverted)
        val steepLeft = render(cruiseInput().copy(rollDeg = -46f)).bankPointer
        assertTrue(steepLeft.isSteep)

        val ninety = render(cruiseInput().copy(rollDeg = 90f)).bankPointer
        assertTrue(ninety.isSteep)
        assertFalse(ninety.isInverted)
        assertClose(13f, ninety.pointerXDeg)
        assertClose(0f, ninety.pointerYDeg, 1e-3f)

        val inverted = render(cruiseInput().copy(rollDeg = 100f)).bankPointer
        assertTrue(inverted.isSteep)
        assertTrue(inverted.isInverted)
        assertEquals(100f, inverted.pointerAngleDeg, 0f)
        assertClose(13f * sin(Math.toRadians(100.0)).toFloat(), inverted.pointerXDeg)
        assertClose(13f * cos(Math.toRadians(100.0)).toFloat(), inverted.pointerYDeg)

        val invertedLeft = render(cruiseInput().copy(rollDeg = -130f)).bankPointer
        assertTrue(invertedLeft.isInverted)
        assertClose(13f * sin(Math.toRadians(-130.0)).toFloat(), invertedLeft.pointerXDeg)
        assertClose(13f * cos(Math.toRadians(-130.0)).toFloat(), invertedLeft.pointerYDeg)
        assertTrue(invertedLeft.pointerXDeg < 0f)
        assertTrue(invertedLeft.pointerYDeg < 0f)

        val upsideDown = render(cruiseInput().copy(rollDeg = 180f)).bankPointer
        assertTrue(upsideDown.isSteep)
        assertTrue(upsideDown.isInverted)
        assertClose(0f, upsideDown.pointerXDeg, 1e-3f)
        assertClose(-13f, upsideDown.pointerYDeg)
    }

    // ── Airspeed tape ───────────────────────────────────────────────────────

    @Test
    fun `airspeed tape scrolls with major labels every twenty knots`() {
        val frame = render(cruiseInput().copy(indicatedAirspeedKts = 250f))
        val tape = frame.airspeedTape
        assertEquals(TapeKind.AIRSPEED, tape.kind)
        assertEquals(250f, tape.currentValue, 0f)
        assertEquals("250", tape.valueLabel)
        assertEquals("KT", tape.unitLabel)
        assertEquals(0f, tape.minValue, 0f)
        assertEquals(600f, tape.maxValue, 0f)
        assertEquals(40f, tape.halfSpan, 0f)
        assertEquals(8f, tape.halfHeightDeg, 0f)
        assertEquals(FlightHudOptics.COLOR_CYAN, tape.accentArgb)

        assertEquals(
            listOf(210f, 220f, 230f, 240f, 250f, 260f, 270f, 280f, 290f),
            tape.ticks.map { it.value },
        )
        tape.ticks.forEach { tick ->
            assertClose((tick.value - 250f) * 0.2f, tick.offsetDeg)
            assertTrue(abs(tick.offsetDeg) <= 8f + 1e-4f)
            val major = tick.value % 20f == 0f
            assertEquals(major, tick.isMajor)
            assertEquals(if (major) tick.value.toInt().toString() else "", tick.label)
        }
        val center = tape.ticks.first { it.value == 250f }
        assertClose(0f, center.offsetDeg)
        assertFalse(center.isMajor)
        assertEquals("", center.label)

        val tick280 = tape.ticks.first { it.value == 280f }
        assertTrue(tick280.isMajor)
        assertEquals("280", tick280.label)
        assertClose(6f, tick280.offsetDeg)

        // Non-multiple values drop ticks that fall outside the ±40 kt window.
        val fractional = render(cruiseInput().copy(indicatedAirspeedKts = 255f)).airspeedTape
        assertEquals((220..290 step 10).map { it.toFloat() }, fractional.ticks.map { it.value })
        fractional.ticks.forEach { tick ->
            assertClose((tick.value - 255f) * 0.2f, tick.offsetDeg)
            assertTrue(abs(tick.offsetDeg) <= 8f + 1e-4f)
        }
        assertEquals(8, fractional.ticks.size)

        // Increasing airspeed scrolls the same tick downward toward center.
        val faster = render(cruiseInput().copy(indicatedAirspeedKts = 260f)).airspeedTape
        val tick280After = faster.ticks.first { it.value == 280f }
        assertClose(4f, tick280After.offsetDeg)
        assertTrue(tick280After.offsetDeg < tick280.offsetDeg)
    }

    @Test
    fun `airspeed tape clamps at zero and maximum`() {
        val zero = render(cruiseInput().copy(indicatedAirspeedKts = 0f)).airspeedTape
        assertEquals(listOf(0f, 10f, 20f, 30f, 40f), zero.ticks.map { it.value })
        assertTrue(zero.ticks.all { it.value >= 0f && abs(it.offsetDeg) <= 8f + 1e-4f })
        assertEquals("0", zero.valueLabel)

        val max = render(cruiseInput().copy(indicatedAirspeedKts = 600f)).airspeedTape
        assertEquals(listOf(560f, 570f, 580f, 590f, 600f), max.ticks.map { it.value })
        assertTrue(max.ticks.all { it.value <= 600f && abs(it.offsetDeg) <= 8f + 1e-4f })
        assertEquals("600", max.valueLabel)
        assertTrue(max.ticks.first { it.value == 600f }.isMajor)
        assertEquals("600", max.ticks.first { it.value == 600f }.label)

        // Out-of-range values are clamped before tape generation.
        val over = render(cruiseInput().copy(indicatedAirspeedKts = 999f)).airspeedTape
        assertEquals(600f, over.currentValue, 0f)
        assertEquals("600", over.valueLabel)
        val under = render(cruiseInput().copy(indicatedAirspeedKts = -50f)).airspeedTape
        assertEquals(0f, under.currentValue, 0f)
        assertEquals("0", under.valueLabel)
    }

    // ── Altitude tape ───────────────────────────────────────────────────────

    @Test
    fun `altitude tape scrolls with hundred foot ticks and five hundred foot labels`() {
        val frame = render(cruiseInput().copy(barometricAltitudeFt = 10_000f))
        val tape = frame.altitudeTape
        assertEquals(TapeKind.ALTITUDE, tape.kind)
        assertEquals(10_000f, tape.currentValue, 0f)
        assertEquals("10000", tape.valueLabel)
        assertEquals("FT", tape.unitLabel)
        assertEquals(0f, tape.minValue, 0f)
        assertEquals(60_000f, tape.maxValue, 0f)
        assertEquals(1000f, tape.halfSpan, 0f)
        assertEquals(8f, tape.halfHeightDeg, 0f)
        assertEquals(FlightHudOptics.COLOR_WHITE, tape.accentArgb)

        assertEquals((9000..11000 step 100).map { it.toFloat() }, tape.ticks.map { it.value })
        assertEquals(21, tape.ticks.size)
        tape.ticks.forEach { tick ->
            assertClose((tick.value - 10_000f) * 0.008f, tick.offsetDeg, 1e-4f)
            assertTrue(abs(tick.offsetDeg) <= 8f + 1e-4f)
            val major = tick.value % 500f == 0f
            assertEquals(major, tick.isMajor)
            assertEquals(if (major) tick.value.toInt().toString() else "", tick.label)
        }
        val majors = tape.ticks.filter { it.isMajor }
        assertEquals(listOf(9000f, 9500f, 10_000f, 10_500f, 11_000f), majors.map { it.value })
        assertEquals(
            listOf("9000", "9500", "10000", "10500", "11000"),
            majors.map { it.label },
        )
        assertClose(4f, tape.ticks.first { it.value == 10_500f }.offsetDeg)
        assertClose(-8f, tape.ticks.first { it.value == 9000f }.offsetDeg)

        val fractional = render(cruiseInput().copy(barometricAltitudeFt = 1050f)).altitudeTape
        assertEquals((100..2000 step 100).map { it.toFloat() }, fractional.ticks.map { it.value })
        assertEquals(20, fractional.ticks.size)
        fractional.ticks.forEach { tick ->
            assertClose((tick.value - 1050f) * 0.008f, tick.offsetDeg, 1e-4f)
        }
    }

    @Test
    fun `altitude tape clamps at sea level and service ceiling`() {
        val zero = render(cruiseInput().copy(barometricAltitudeFt = 0f)).altitudeTape
        assertEquals((0..1000 step 100).map { it.toFloat() }, zero.ticks.map { it.value })
        assertTrue(zero.ticks.all { it.value >= 0f && abs(it.offsetDeg) <= 8f + 1e-4f })
        assertEquals("0", zero.valueLabel)

        val ceiling = render(cruiseInput().copy(barometricAltitudeFt = 60_000f)).altitudeTape
        assertEquals((59000..60000 step 100).map { it.toFloat() }, ceiling.ticks.map { it.value })
        assertTrue(ceiling.ticks.all { it.value <= 60_000f && abs(it.offsetDeg) <= 8f + 1e-4f })
        assertEquals("60000", ceiling.valueLabel)

        val clampedHigh = render(cruiseInput().copy(barometricAltitudeFt = 999_999f))
        assertEquals(60_000f, clampedHigh.barometricAltitudeFt, 0f)
        assertEquals(60_000f, clampedHigh.altitudeTape.currentValue, 0f)
        assertTrue(clampedHigh.inputSanitized)

        val clampedLow = render(cruiseInput().copy(barometricAltitudeFt = -500f))
        assertEquals(0f, clampedLow.barometricAltitudeFt, 0f)
        assertEquals(0f, clampedLow.altitudeTape.currentValue, 0f)
        assertTrue(clampedLow.inputSanitized)
    }

    // ── Heading tape ────────────────────────────────────────────────────────

    @Test
    fun `heading tape wraps around north and labels cardinals`() {
        val north = render(cruiseInput().copy(headingDeg = 0f)).headingTape
        assertEquals("HDG 000", north.headingLabel)
        assertEquals("N", north.nearestCardinal)
        assertEquals(0f, north.headingDeg, 0f)
        // Window of ±30° wraps from 330..355 through 0 to 5..30.
        assertEquals(
            listOf(330f, 335f, 340f, 345f, 350f, 355f, 0f, 5f, 10f, 15f, 20f, 25f, 30f),
            north.ticks.map { it.headingDeg },
        )
        north.ticks.forEach { tick ->
            val delta = signedDelta(tick.headingDeg, 0f)
            assertClose(delta * (10f / 30f), tick.offsetXDeg, 1e-4f)
            assertTrue(abs(tick.offsetXDeg) <= 10f + 1e-4f)
        }
        val northTick = north.ticks.first { it.headingDeg == 0f }
        assertTrue(northTick.isCardinal)
        assertTrue(northTick.isMajor)
        assertEquals("N", northTick.label)
        assertClose(0f, northTick.offsetXDeg)
        assertClose(-5f * (10f / 30f), north.ticks.first { it.headingDeg == 355f }.offsetXDeg)
        assertClose(5f * (10f / 30f), north.ticks.first { it.headingDeg == 5f }.offsetXDeg)
        val thirty = north.ticks.first { it.headingDeg == 30f }
        assertEquals("030", thirty.label)
        assertTrue(thirty.isMajor)
        assertFalse(thirty.isCardinal)
        val five = north.ticks.first { it.headingDeg == 5f }
        assertEquals("", five.label)
        assertFalse(five.isMajor)
        assertFalse(five.isCardinal)
        assertEquals("330", north.ticks.first { it.headingDeg == 330f }.label)
    }

    @Test
    fun `heading tape labels all four cardinals and pads numeric majors`() {
        val west = render(cruiseInput().copy(headingDeg = 270f)).headingTape
        assertEquals("HDG 270", west.headingLabel)
        assertEquals("W", west.nearestCardinal)
        assertEquals((240..300 step 5).map { it.toFloat() }, west.ticks.map { it.headingDeg })
        val cardinalTicks = west.ticks.filter { it.isCardinal }
        assertEquals(listOf(270f), cardinalTicks.map { it.headingDeg })
        assertEquals("W", cardinalTicks.single().label)
        assertTrue(cardinalTicks.single().isMajor)
        west.ticks.filter { it.isCardinal }.forEach {
            assertTrue(it.headingDeg == 0f || it.headingDeg == 90f || it.headingDeg == 180f || it.headingDeg == 270f)
        }
        assertEquals("240", west.ticks.first { it.headingDeg == 240f }.label)
        assertEquals("", west.ticks.first { it.headingDeg == 245f }.label)
        assertEquals("290", west.ticks.first { it.headingDeg == 290f }.label)
        assertEquals(7, west.ticks.count { it.isMajor })

        val east = render(cruiseInput().copy(headingDeg = 90f)).headingTape
        assertEquals("HDG 090", east.headingLabel)
        assertEquals("E", east.nearestCardinal)
        assertEquals("E", east.ticks.single { it.headingDeg == 90f }.label)

        val south = render(cruiseInput().copy(headingDeg = 180f)).headingTape
        assertEquals("HDG 180", south.headingLabel)
        assertEquals("S", south.nearestCardinal)
        assertEquals("S", south.ticks.single { it.headingDeg == 180f }.label)
        assertEquals("150", south.ticks.first { it.headingDeg == 150f }.label)
        assertEquals("210", south.ticks.first { it.headingDeg == 210f }.label)

        // Non-multiple heading near north still wraps ticks at 360 -> 0.
        val nearlyNorth = render(cruiseInput().copy(headingDeg = 355f)).headingTape
        assertEquals("HDG 355", nearlyNorth.headingLabel)
        assertClose(5f * (10f / 30f), nearlyNorth.ticks.first { it.headingDeg == 0f }.offsetXDeg)
        assertClose(-5f * (10f / 30f), nearlyNorth.ticks.first { it.headingDeg == 350f }.offsetXDeg)
        assertEquals("N", nearlyNorth.ticks.first { it.headingDeg == 0f }.label)

        val roundedNorth = render(cruiseInput().copy(headingDeg = 359.6f)).headingTape
        assertEquals("HDG 000", roundedNorth.headingLabel)
        assertEquals("N", roundedNorth.nearestCardinal)
        val notRounded = render(cruiseInput().copy(headingDeg = 359.2f)).headingTape
        assertEquals("HDG 359", notRounded.headingLabel)
    }

    @Test
    fun `nearest cardinal switches at octant boundaries`() {
        assertEquals("N", render(cruiseInput().copy(headingDeg = 44.9f)).headingTape.nearestCardinal)
        assertEquals("E", render(cruiseInput().copy(headingDeg = 45f)).headingTape.nearestCardinal)
        assertEquals("E", render(cruiseInput().copy(headingDeg = 134.9f)).headingTape.nearestCardinal)
        assertEquals("S", render(cruiseInput().copy(headingDeg = 135f)).headingTape.nearestCardinal)
        assertEquals("S", render(cruiseInput().copy(headingDeg = 224.9f)).headingTape.nearestCardinal)
        assertEquals("W", render(cruiseInput().copy(headingDeg = 225f)).headingTape.nearestCardinal)
        assertEquals("W", render(cruiseInput().copy(headingDeg = 314.9f)).headingTape.nearestCardinal)
        assertEquals("N", render(cruiseInput().copy(headingDeg = 315f)).headingTape.nearestCardinal)
    }

    // ── Flight-path vector ──────────────────────────────────────────────────

    @Test
    fun `flight path vector follows AoA and sideslip`() {
        val derived = render(
            cruiseInput().copy(
                pitchDeg = 10f,
                angleOfAttackDeg = 5f,
                sideslipDeg = 0f,
                rollDeg = 0f,
            )
        )
        val fpv = derived.flightPathVector
        assertEquals(5f, derived.flightPathPitchDeg, 0f) // pitch 10 - AoA 5
        assertClose(0f, fpv.rawXDeg)
        assertClose(-5f, fpv.rawYDeg)
        assertClose(0f, fpv.xDeg)
        assertClose(-5f, fpv.yDeg)
        assertFalse(fpv.isClamped)
        assertTrue(fpv.isWithinFov)
        assertEquals(FlightHudOptics.COLOR_PRIMARY, fpv.accentArgb)

        val slipped = render(
            cruiseInput().copy(
                pitchDeg = 10f,
                angleOfAttackDeg = 5f,
                sideslipDeg = 3f,
                rollDeg = 0f,
            )
        ).flightPathVector
        assertClose(3f, slipped.rawXDeg)
        assertClose(-5f, slipped.rawYDeg)
        assertClose(3f, slipped.xDeg)
        assertClose(-5f, slipped.yDeg)
        assertFalse(slipped.isClamped)

        // Explicit flight-path pitch overrides pitch − AoA.
        val explicit = render(
            cruiseInput().copy(
                pitchDeg = 10f,
                angleOfAttackDeg = 5f,
                flightPathPitchDeg = 12f,
                rollDeg = 0f,
            )
        )
        assertEquals(12f, explicit.flightPathPitchDeg, 0f)
        assertClose(2f, explicit.flightPathVector.rawYDeg)
        assertClose(2f, explicit.flightPathVector.yDeg)

        // Roll rotates the velocity vector with the conformal world.
        val banked = render(
            cruiseInput().copy(
                pitchDeg = 0f,
                angleOfAttackDeg = 5f,
                sideslipDeg = 0f,
                rollDeg = 30f,
            )
        ).flightPathVector
        assertClose(2.5f, banked.rawXDeg)
        assertClose(-5f * cos(Math.toRadians(30.0)).toFloat(), banked.rawYDeg)
        assertFalse(banked.isClamped)
    }

    @Test
    fun `flight path vector clamps outside FOV and handles invalid explicit pitch`() {
        // -20° is inside the 40.7° vertical FOV but outside the ladder window, so it clamps.
        val insideFovButClamped = render(
            cruiseInput().copy(pitchDeg = 0f, angleOfAttackDeg = 20f, sideslipDeg = 0f, rollDeg = 0f)
        ).flightPathVector
        assertClose(-20f, insideFovButClamped.rawYDeg)
        assertClose(-11f, insideFovButClamped.yDeg)
        assertTrue(insideFovButClamped.isClamped)
        assertTrue(insideFovButClamped.isWithinFov)

        // -45° raw is outside the vertical FOV and clamps to the ladder floor.
        val outsideFov = render(
            cruiseInput().copy(pitchDeg = 0f, angleOfAttackDeg = 45f, sideslipDeg = 0f, rollDeg = 0f)
        ).flightPathVector
        assertClose(-45f, outsideFov.rawYDeg)
        assertClose(-11f, outsideFov.yDeg)
        assertTrue(outsideFov.isClamped)
        assertFalse(outsideFov.isWithinFov)

        // Combined sideslip + pitch + roll pushes the raw marker outside both axes.
        val rotatedOutside = render(
            cruiseInput().copy(
                pitchDeg = 0f,
                angleOfAttackDeg = 45f,
                sideslipDeg = 30f,
                rollDeg = 45f,
            )
        ).flightPathVector
        assertClose(53.033f, rotatedOutside.rawXDeg, 1e-2f)
        assertClose(-10.607f, rotatedOutside.rawYDeg, 1e-2f)
        assertClose(10f, rotatedOutside.xDeg)
        assertClose(-10.607f, rotatedOutside.yDeg, 1e-2f)
        assertTrue(rotatedOutside.isClamped)
        assertFalse(rotatedOutside.isWithinFov)

        // Non-finite explicit FPA falls back to derived pitch − AoA and flags sanitization.
        val badFpa = render(
            cruiseInput().copy(
                pitchDeg = 8f,
                angleOfAttackDeg = 3f,
                flightPathPitchDeg = Float.NaN,
                rollDeg = 0f,
            )
        )
        assertTrue(badFpa.inputSanitized)
        assertEquals(5f, badFpa.flightPathPitchDeg, 0f)
        assertClose(-3f, badFpa.flightPathVector.rawYDeg)

        // Explicit out-of-range FPA clamps to ±90°.
        val extremeFpa = render(cruiseInput().copy(flightPathPitchDeg = -200f))
        assertTrue(extremeFpa.inputSanitized)
        assertEquals(-90f, extremeFpa.flightPathPitchDeg, 0f)
    }

    // ── G-load & AoA bars ───────────────────────────────────────────────────

    @Test
    fun `g load bar tracks limit fill and exceedance color`() {
        val normal = render(cruiseInput().copy(gLoad = 1f)).gLoadBar
        assertEquals(1f, normal.value, 0f)
        assertEquals(4.5f, normal.limit, 0f)
        assertEquals(0f, normal.rangeMin, 0f)
        assertEquals(6.75f, normal.rangeMax, 0f)
        assertClose(1f / 6.75f, normal.fillFraction)
        assertClose(4.5f / 6.75f, normal.limitFraction)
        assertFalse(normal.isExceeded)
        assertEquals("1.0", normal.valueLabel)
        assertEquals("G", normal.unitLabel)
        assertEquals(FlightHudOptics.COLOR_PRIMARY, normal.accentArgb)

        val atLimit = render(cruiseInput().copy(gLoad = 4.5f)).gLoadBar
        assertFalse(atLimit.isExceeded)
        assertEquals(FlightHudOptics.COLOR_PRIMARY, atLimit.accentArgb)
        assertClose(4.5f / 6.75f, atLimit.fillFraction)

        val exceeded = render(cruiseInput().copy(gLoad = 5.2f)).gLoadBar
        assertTrue(exceeded.isExceeded)
        assertClose(5.2f, exceeded.value)
        assertClose(5.2f / 6.75f, exceeded.fillFraction)
        assertEquals(FlightHudOptics.COLOR_CRIMSON, exceeded.accentArgb)
        assertEquals("5.2", exceeded.valueLabel)

        val pegged = render(cruiseInput().copy(gLoad = 10f)).gLoadBar
        assertTrue(pegged.isExceeded)
        assertClose(6.75f, pegged.value)
        assertClose(1f, pegged.fillFraction)

        val negative = render(cruiseInput().copy(gLoad = -2f)).gLoadBar
        assertFalse(negative.isExceeded)
        assertClose(0f, negative.value)
        assertClose(0f, negative.fillFraction)
        assertEquals("-2.0", negative.valueLabel)
    }

    @Test
    fun `aoa bar tracks limit and turns crimson at stall angle`() {
        val normal = render(cruiseInput().copy(angleOfAttackDeg = 5f)).aoaBar
        assertEquals(5f, normal.value, 0f)
        assertEquals(14f, normal.limit, 0f)
        assertEquals(21f, normal.rangeMax, 0f)
        assertClose(5f / 21f, normal.fillFraction)
        assertClose(14f / 21f, normal.limitFraction)
        assertFalse(normal.isExceeded)
        assertEquals("5.0", normal.valueLabel)
        assertEquals("AOA", normal.unitLabel)
        assertEquals(FlightHudOptics.COLOR_CYAN, normal.accentArgb)

        val atLimit = render(cruiseInput().copy(angleOfAttackDeg = 14f)).aoaBar
        assertTrue(atLimit.isExceeded)
        assertClose(14f / 21f, atLimit.fillFraction)
        assertEquals(FlightHudOptics.COLOR_CRIMSON, atLimit.accentArgb)

        val pegged = render(cruiseInput().copy(angleOfAttackDeg = 30f)).aoaBar
        assertTrue(pegged.isExceeded)
        assertClose(21f, pegged.value)
        assertClose(1f, pegged.fillFraction)

        val negative = render(cruiseInput().copy(angleOfAttackDeg = -5f)).aoaBar
        assertFalse(negative.isExceeded)
        assertClose(0f, negative.value)
        assertClose(0f, negative.fillFraction)
        assertEquals("-5.0", negative.valueLabel)

        val custom = render(
            cruiseInput().copy(angleOfAttackDeg = 10f),
            FlightHudConfig(maxAoaDeg = 10f),
        ).aoaBar
        assertEquals(10f, custom.limit, 0f)
        assertEquals(15f, custom.rangeMax, 0f)
        assertTrue(custom.isExceeded)
        assertClose(10f / 15f, custom.fillFraction)
        assertClose(10f / 15f, custom.limitFraction)
    }

    // ── Cautionary flags ────────────────────────────────────────────────────

    @Test
    fun `cruise flight is all clear`() {
        val frame = render()
        assertTrue(frame.cautionFlags.isEmpty())
        assertTrue(frame.allClear)
        assertFalse(frame.hasCaution)
        assertNull(frame.primaryCaution)
    }

    @Test
    fun `stall triggers below stall speed or at max angle of attack only airborne`() {
        val atStallSpeed = render(cruiseInput().copy(indicatedAirspeedKts = 55f, angleOfAttackDeg = 3f))
        assertTrue(atStallSpeed.allClear)

        val belowStall = render(cruiseInput().copy(indicatedAirspeedKts = 54.9f, angleOfAttackDeg = 3f))
        assertEquals(listOf(FlightCautionFlag.STALL), belowStall.cautionFlags)
        assertTrue(belowStall.hasCaution)
        assertFalse(belowStall.allClear)
        assertEquals(FlightCautionFlag.STALL, belowStall.primaryCaution)
        assertEquals("STALL", FlightCautionFlag.STALL.label)
        assertEquals(FlightHudOptics.COLOR_CRIMSON, FlightCautionFlag.STALL.accentArgb)
        assertEquals(0, FlightCautionFlag.STALL.priority)

        val atMaxAoa = render(cruiseInput().copy(indicatedAirspeedKts = 140f, angleOfAttackDeg = 14f))
        assertEquals(listOf(FlightCautionFlag.STALL), atMaxAoa.cautionFlags)

        val underMaxAoa = render(cruiseInput().copy(indicatedAirspeedKts = 140f, angleOfAttackDeg = 13.9f))
        assertTrue(underMaxAoa.allClear)

        // Ground roll suppresses stall even at zero airspeed / high AoA.
        val onGroundLowSpeed = render(
            cruiseInput().copy(indicatedAirspeedKts = 0f, angleOfAttackDeg = 0f, onGround = true)
        )
        assertTrue(onGroundLowSpeed.allClear)
        val onGroundHighAoa = render(
            cruiseInput().copy(angleOfAttackDeg = 20f, onGround = true)
        )
        assertTrue(onGroundHighAoa.allClear)

        // Custom stall speed is honored.
        val custom = render(
            cruiseInput().copy(indicatedAirspeedKts = 80f),
            FlightHudConfig(stallSpeedKts = 100f),
        )
        assertEquals(listOf(FlightCautionFlag.STALL), custom.cautionFlags)
    }

    @Test
    fun `overspeed triggers strictly above threshold including on ground`() {
        val atLimit = render(cruiseInput().copy(indicatedAirspeedKts = 340f))
        assertTrue(atLimit.allClear)

        val over = render(cruiseInput().copy(indicatedAirspeedKts = 340.1f))
        assertEquals(listOf(FlightCautionFlag.OVERSPEED), over.cautionFlags)
        assertEquals(FlightCautionFlag.OVERSPEED, over.primaryCaution)
        assertEquals("OVERSPEED", FlightCautionFlag.OVERSPEED.label)
        assertEquals(FlightHudOptics.COLOR_AMBER, FlightCautionFlag.OVERSPEED.accentArgb)
        assertEquals(2, FlightCautionFlag.OVERSPEED.priority)

        val onGround = render(
            cruiseInput().copy(indicatedAirspeedKts = 400f, onGround = true, radioAltitudeFt = 0f)
        )
        assertEquals(listOf(FlightCautionFlag.OVERSPEED), onGround.cautionFlags)

        val custom = render(
            cruiseInput().copy(indicatedAirspeedKts = 150f),
            FlightHudConfig(overspeedSpeedKts = 120f),
        )
        assertEquals(listOf(FlightCautionFlag.OVERSPEED), custom.cautionFlags)
    }

    @Test
    fun `terrain pull-up arms at low radio altitude while descending`() {
        val trigger = render(
            cruiseInput().copy(radioAltitudeFt = 400f, verticalSpeedFpm = -600f)
        )
        assertEquals(listOf(FlightCautionFlag.TERRAIN_PULL_UP), trigger.cautionFlags)
        assertEquals(FlightCautionFlag.TERRAIN_PULL_UP, trigger.primaryCaution)
        assertEquals("PULL UP", FlightCautionFlag.TERRAIN_PULL_UP.label)
        assertEquals(FlightHudOptics.COLOR_CRIMSON, FlightCautionFlag.TERRAIN_PULL_UP.accentArgb)
        assertEquals(1, FlightCautionFlag.TERRAIN_PULL_UP.priority)

        // Inclusive boundaries: RA == 500 ft and VS == -500 fpm both arm the caution.
        val atBoundary = render(
            cruiseInput().copy(radioAltitudeFt = 500f, verticalSpeedFpm = -500f)
        )
        assertEquals(listOf(FlightCautionFlag.TERRAIN_PULL_UP), atBoundary.cautionFlags)

        val aboveRadio = render(
            cruiseInput().copy(radioAltitudeFt = 501f, verticalSpeedFpm = -1000f)
        )
        assertTrue(aboveRadio.allClear)

        val shallowDescent = render(
            cruiseInput().copy(radioAltitudeFt = 500f, verticalSpeedFpm = -499f)
        )
        assertTrue(shallowDescent.allClear)

        val level = render(
            cruiseInput().copy(radioAltitudeFt = 100f, verticalSpeedFpm = 0f)
        )
        assertTrue(level.allClear)

        val climbing = render(
            cruiseInput().copy(radioAltitudeFt = 100f, verticalSpeedFpm = 1000f)
        )
        assertTrue(climbing.allClear)

        // Ground suppresses terrain warning even with negative vertical speed.
        val onGround = render(
            cruiseInput().copy(radioAltitudeFt = 50f, verticalSpeedFpm = -1000f, onGround = true)
        )
        assertTrue(onGround.allClear)

        // Missing radio altitude falls back to barometric altitude; explicit radio altitude wins.
        val fallbackArmed = render(
            cruiseInput().copy(barometricAltitudeFt = 300f, radioAltitudeFt = null, verticalSpeedFpm = -1000f)
        )
        assertEquals(listOf(FlightCautionFlag.TERRAIN_PULL_UP), fallbackArmed.cautionFlags)
        assertEquals(300f, fallbackArmed.radioAltitudeFt, 0f)

        val fallbackSafe = render(
            cruiseInput().copy(barometricAltitudeFt = 800f, radioAltitudeFt = null, verticalSpeedFpm = -1000f)
        )
        assertTrue(fallbackSafe.allClear)

        val radioOverridesBaro = render(
            cruiseInput().copy(barometricAltitudeFt = 300f, radioAltitudeFt = 2000f, verticalSpeedFpm = -1000f)
        )
        assertTrue(radioOverridesBaro.allClear)
        assertEquals(2000f, radioOverridesBaro.radioAltitudeFt, 0f)
    }

    @Test
    fun `simultaneous cautions are ordered by priority`() {
        val frame = render(
            cruiseInput().copy(
                indicatedAirspeedKts = 100f,
                angleOfAttackDeg = 15f,
                radioAltitudeFt = 300f,
                verticalSpeedFpm = -800f,
            ),
            FlightHudConfig(stallSpeedKts = 55f, overspeedSpeedKts = 80f),
        )
        assertEquals(
            listOf(
                FlightCautionFlag.STALL,
                FlightCautionFlag.TERRAIN_PULL_UP,
                FlightCautionFlag.OVERSPEED,
            ),
            frame.cautionFlags,
        )
        assertEquals(FlightCautionFlag.STALL, frame.primaryCaution)
        assertTrue(frame.hasCaution)
        assertFalse(frame.allClear)
        assertEquals(frame.cautionFlags.map { it.priority }.sorted(), frame.cautionFlags.map { it.priority })

        // Overspeed alone still orders after terrain if terrain is absent.
        val stallAndOver = render(
            cruiseInput().copy(indicatedAirspeedKts = 100f, angleOfAttackDeg = 20f, radioAltitudeFt = 5000f),
            FlightHudConfig(stallSpeedKts = 55f, overspeedSpeedKts = 80f),
        )
        assertEquals(
            listOf(FlightCautionFlag.STALL, FlightCautionFlag.OVERSPEED),
            stallAndOver.cautionFlags,
        )
    }

    // ── Sanitization ────────────────────────────────────────────────────────

    @Test
    fun `valid boundary inputs are not flagged as sanitized`() {
        val frame = render(
            FlightHudInput(
                platform = FlightSimPlatform.X_PLANE,
                pitchDeg = 90f,
                rollDeg = -180f,
                headingDeg = 0f,
                indicatedAirspeedKts = 600f,
                barometricAltitudeFt = 60_000f,
                verticalSpeedFpm = -10_000f,
                angleOfAttackDeg = -20f,
                gLoad = -5f,
                sideslipDeg = 30f,
                flightPathPitchDeg = -90f,
                radioAltitudeFt = 60_000f,
                onGround = false,
            )
        )
        assertFalse(frame.inputSanitized)
        assertEquals(90f, frame.pitchDeg, 0f)
        assertEquals(-180f, frame.rollDeg, 0f)
        assertEquals(0f, frame.headingDeg, 0f)
        assertEquals(600f, frame.indicatedAirspeedKts, 0f)
        assertEquals(60_000f, frame.barometricAltitudeFt, 0f)
        assertEquals(-10_000f, frame.verticalSpeedFpm, 0f)
        assertEquals(-20f, frame.angleOfAttackDeg, 0f)
        assertEquals(-5f, frame.gLoad, 0f)
        assertEquals(30f, frame.sideslipDeg, 0f)
        assertEquals(-90f, frame.flightPathPitchDeg, 0f)
        assertEquals(60_000f, frame.radioAltitudeFt, 0f)
        assertTrue(cruiseInput().let { render(it).inputSanitized }.not())
        // Heading 360 is out of the canonical [0, 360) range, so it wraps to 0 and flags.
        assertTrue(render(cruiseInput().copy(headingDeg = 360f)).inputSanitized)
    }

    @Test
    fun `pitch roll heading and channels clamp and wrap out-of-range values`() {
        val frame = render(
            cruiseInput().copy(
                pitchDeg = 200f,
                rollDeg = 270f,
                headingDeg = 725f,
                indicatedAirspeedKts = 999f,
                barometricAltitudeFt = 999_999f,
                verticalSpeedFpm = 99_999f,
                angleOfAttackDeg = 100f,
                gLoad = 99f,
                sideslipDeg = -99f,
                flightPathPitchDeg = -200f,
                radioAltitudeFt = 999_999f,
            )
        )
        assertTrue(frame.inputSanitized)
        assertEquals(90f, frame.pitchDeg, 0f)
        assertEquals(-90f, frame.rollDeg, 0f) // 270° wraps to -90°
        assertEquals(5f, frame.headingDeg, 0f) // 725 mod 360
        assertEquals(600f, frame.indicatedAirspeedKts, 0f)
        assertEquals(60_000f, frame.barometricAltitudeFt, 0f)
        assertEquals(10_000f, frame.verticalSpeedFpm, 0f)
        assertEquals(45f, frame.angleOfAttackDeg, 0f)
        assertEquals(15f, frame.gLoad, 0f)
        assertEquals(-30f, frame.sideslipDeg, 0f)
        assertEquals(-90f, frame.flightPathPitchDeg, 0f)
        assertEquals(60_000f, frame.radioAltitudeFt, 0f)
        assertAllFinite(frame)

        // Roll wraps into [-180, 180); negative headings wrap upward.
        assertEquals(90f, render(cruiseInput().copy(rollDeg = -270f)).rollDeg, 0f)
        assertEquals(0f, render(cruiseInput().copy(rollDeg = 360f)).rollDeg, 0f)
        assertEquals(350f, render(cruiseInput().copy(headingDeg = -10f)).headingDeg, 0f)
        assertEquals(1f, render(cruiseInput().copy(headingDeg = -719f)).headingDeg, 0f)
        assertEquals(-179f, render(cruiseInput().copy(rollDeg = 541f)).rollDeg, 0f)

        val negative = render(
            cruiseInput().copy(
                pitchDeg = -200f,
                indicatedAirspeedKts = -50f,
                barometricAltitudeFt = -500f,
                verticalSpeedFpm = -99_999f,
                angleOfAttackDeg = -100f,
                gLoad = -99f,
            )
        )
        assertEquals(-90f, negative.pitchDeg, 0f)
        assertEquals(0f, negative.indicatedAirspeedKts, 0f)
        assertEquals(0f, negative.barometricAltitudeFt, 0f)
        assertEquals(-10_000f, negative.verticalSpeedFpm, 0f)
        assertEquals(-20f, negative.angleOfAttackDeg, 0f)
        assertEquals(-5f, negative.gLoad, 0f)
        assertTrue(negative.inputSanitized)
    }

    @Test
    fun `all non-finite inputs sanitize to safe fallbacks`() {
        val poisoned = FlightHudInput(
            platform = FlightSimPlatform.DCS,
            pitchDeg = Float.NaN,
            rollDeg = Float.POSITIVE_INFINITY,
            headingDeg = Float.NaN,
            indicatedAirspeedKts = Float.NaN,
            barometricAltitudeFt = Float.NEGATIVE_INFINITY,
            verticalSpeedFpm = Float.NaN,
            angleOfAttackDeg = Float.POSITIVE_INFINITY,
            gLoad = Float.NaN,
            sideslipDeg = Float.NEGATIVE_INFINITY,
            flightPathPitchDeg = Float.NaN,
            radioAltitudeFt = Float.NaN,
            onGround = false,
        )
        val frame = render(poisoned)
        assertTrue(frame.inputSanitized)
        assertEquals(FlightSimPlatform.DCS, frame.platform)
        assertEquals(0f, frame.pitchDeg, 0f)
        assertEquals(0f, frame.rollDeg, 0f)
        assertEquals(0f, frame.headingDeg, 0f)
        assertEquals(0f, frame.indicatedAirspeedKts, 0f)
        assertEquals(0f, frame.barometricAltitudeFt, 0f)
        assertEquals(0f, frame.radioAltitudeFt, 0f)
        assertEquals(0f, frame.verticalSpeedFpm, 0f)
        assertEquals(0f, frame.angleOfAttackDeg, 0f)
        assertEquals(1f, frame.gLoad, 0f)
        assertEquals(0f, frame.sideslipDeg, 0f)
        assertEquals(0f, frame.flightPathPitchDeg, 0f)
        assertAllFinite(frame)
        assertEquals(0L, frame.backgroundArgb)
        // Zero airspeed while airborne trips the stall caution; no terrain pull-up at 0 fpm.
        assertEquals(listOf(FlightCautionFlag.STALL), frame.cautionFlags)
        // Poisoned frame still serializes because all values are finite.
        val encoded = json.encodeToString(FlightHudFrame.serializer(), frame)
        assertEquals(frame, json.decodeFromString(FlightHudFrame.serializer(), encoded))
    }

    @Test
    fun `non-finite radio altitude and flight path pitch fall back cleanly`() {
        val badRadio = render(cruiseInput().copy(radioAltitudeFt = Float.NaN, barometricAltitudeFt = 500f))
        assertTrue(badRadio.inputSanitized)
        assertEquals(500f, badRadio.radioAltitudeFt, 0f)

        val infRadio = render(cruiseInput().copy(radioAltitudeFt = Float.POSITIVE_INFINITY, barometricAltitudeFt = 700f))
        assertTrue(infRadio.inputSanitized)
        assertEquals(700f, infRadio.radioAltitudeFt, 0f)

        val badFpa = render(
            cruiseInput().copy(pitchDeg = 6f, angleOfAttackDeg = 2f, flightPathPitchDeg = Float.NEGATIVE_INFINITY)
        )
        assertTrue(badFpa.inputSanitized)
        assertEquals(4f, badFpa.flightPathPitchDeg, 0f)
        assertAllFinite(badFpa)
    }

    // ── Config ──────────────────────────────────────────────────────────────

    @Test
    fun `config thresholds sanitize invalid values and enforce ordering`() {
        val defaults = FlightHudConfig().sanitized()
        assertEquals(FlightHudConfig(), defaults)

        val broken = FlightHudConfig(
            stallSpeedKts = Float.NaN,
            overspeedSpeedKts = -5f,
            maxAoaDeg = Float.POSITIVE_INFINITY,
            maxGLoad = 0f,
            pullUpRadioAltitudeFt = Float.NaN,
            pullUpDescentFpm = 500f,
        ).sanitized()
        assertEquals(55f, broken.stallSpeedKts, 0f)
        assertEquals(340f, broken.overspeedSpeedKts, 0f)
        assertEquals(14f, broken.maxAoaDeg, 0f)
        assertEquals(4.5f, broken.maxGLoad, 0f)
        assertEquals(500f, broken.pullUpRadioAltitudeFt, 0f)
        assertEquals(-500f, broken.pullUpDescentFpm, 0f)

        val inverted = FlightHudConfig(stallSpeedKts = 100f, overspeedSpeedKts = 80f).sanitized()
        assertEquals(100f, inverted.stallSpeedKts, 0f)
        assertEquals(101f, inverted.overspeedSpeedKts, 0f)

        val custom = FlightHudConfig(
            stallSpeedKts = 70f,
            overspeedSpeedKts = 250f,
            maxAoaDeg = 12f,
            maxGLoad = 6f,
            pullUpRadioAltitudeFt = 800f,
            pullUpDescentFpm = -700f,
        ).sanitized()
        assertEquals(FlightHudConfig(70f, 250f, 12f, 6f, 800f, -700f), custom)
    }

    @Test
    fun `config changes re-render the last input and constructor sanitizes config`() {
        val hud = FlightSimInstrumentHud(
            clock = { 777L },
            initialConfig = FlightHudConfig(maxGLoad = Float.NaN, stallSpeedKts = Float.POSITIVE_INFINITY),
        )
        assertEquals(4.5f, hud.config.maxGLoad, 0f)
        assertEquals(55f, hud.config.stallSpeedKts, 0f)

        val first = hud.updateInput(cruiseInput())
        assertFalse(first.hasCaution)
        assertEquals(777L, first.timestampMillis)

        val updated = hud.updateConfig(FlightHudConfig(stallSpeedKts = 200f))
        assertTrue(updated.cautionFlags.contains(FlightCautionFlag.STALL))
        assertEquals(200f, hud.config.stallSpeedKts, 0f)
        assertEquals(updated, hud.current)
        assertEquals(777L, updated.timestampMillis)
        assertEquals(140f, updated.indicatedAirspeedKts, 0f)

        val tighterG = hud.updateConfig(FlightHudConfig(stallSpeedKts = 200f, maxGLoad = 0.5f))
        // maxGLoad 0.5 is below the supported minimum and falls back to 4.5.
        assertEquals(4.5f, tighterG.gLoadBar.limit, 0f)
        assertEquals(4.5f, hud.config.maxGLoad, 0f)
    }

    // ── State engine ────────────────────────────────────────────────────────

    @Test
    fun `engine publishes frames on state flow and reset clears state`() {
        var now = 1_000L
        val hud = FlightSimInstrumentHud(clock = { now })

        assertTrue(hud.current.pitchLadder.isEmpty())
        assertEquals(FlightHudFrame(), hud.current)
        assertEquals(FlightHudFrame(), hud.state.value)

        val msfs = hud.updateInput(cruiseInput())
        assertEquals(msfs, hud.current)
        assertEquals(msfs, hud.state.value)
        assertEquals(1_000L, msfs.timestampMillis)
        assertEquals(FlightSimPlatform.MSFS, msfs.platform)
        assertFalse(msfs.inputSanitized)
        assertFalse(msfs.pitchLadder.isEmpty())

        now = 2_000L
        val dcs = hud.updateInput(cruiseInput().copy(platform = FlightSimPlatform.DCS, pitchDeg = 15f))
        assertEquals(2_000L, dcs.timestampMillis)
        assertEquals(FlightSimPlatform.DCS, dcs.platform)
        assertEquals(dcs, hud.state.value)

        now = 3_000L
        val xplane = hud.updateInput(cruiseInput().copy(platform = FlightSimPlatform.X_PLANE))
        assertEquals(FlightSimPlatform.X_PLANE, xplane.platform)
        assertEquals(xplane, hud.state.value)
        assertEquals(3_000L, xplane.timestampMillis)

        // Pure computeFrame does not mutate engine state.
        val pure = FlightSimInstrumentHud.computeFrame(
            cruiseInput().copy(pitchDeg = 40f),
            FlightHudConfig(),
            timestampMillis = 9_999L,
        )
        assertEquals(9_999L, pure.timestampMillis)
        assertEquals(xplane, hud.current)

        hud.reset()
        assertEquals(FlightHudFrame(), hud.current)
        assertEquals(FlightHudFrame(), hud.state.value)
        assertEquals(0L, hud.current.timestampMillis)

        // After reset updateConfig updates thresholds without rendering stale input.
        val afterReset = hud.updateConfig(FlightHudConfig(maxGLoad = 3f))
        assertEquals(FlightHudFrame(), afterReset)
        assertEquals(3f, hud.config.maxGLoad, 0f)
    }

    // ── Platform metadata & serialization ───────────────────────────────────

    @Test
    fun `platforms and caution metadata are exposed`() {
        assertEquals(
            listOf(FlightSimPlatform.MSFS, FlightSimPlatform.X_PLANE, FlightSimPlatform.DCS),
            FlightSimPlatform.values().toList(),
        )
        FlightSimPlatform.values().forEach { platform ->
            assertTrue(platform.label.isNotBlank())
            val frame = render(cruiseInput().copy(platform = platform))
            assertEquals(platform, frame.platform)
        }
        assertEquals("STALL", FlightCautionFlag.STALL.label)
        assertEquals("PULL UP", FlightCautionFlag.TERRAIN_PULL_UP.label)
        assertEquals("OVERSPEED", FlightCautionFlag.OVERSPEED.label)
        assertEquals(
            listOf(0, 1, 2),
            FlightCautionFlag.values().map { it.priority },
        )
        assertNotNull(FlightCautionFlag.values().firstOrNull { it.accentArgb == FlightHudOptics.COLOR_AMBER })
    }

    @Test
    fun `flight hud frame serializes and deserializes round trip`() {
        val frame = render(
            cruiseInput().copy(
                platform = FlightSimPlatform.X_PLANE,
                pitchDeg = 12.5f,
                rollDeg = -33f,
                headingDeg = 359.9f,
                indicatedAirspeedKts = 600f,
                barometricAltitudeFt = 1234.5f,
                verticalSpeedFpm = -1000f,
                angleOfAttackDeg = 20f,
                gLoad = 5.2f,
                sideslipDeg = 4f,
                radioAltitudeFt = 200f,
            ),
            timestampMillis = 123_456L,
        )
        assertEquals(3, frame.cautionFlags.size)
        assertTrue(frame.gLoadBar.isExceeded)
        assertTrue(frame.aoaBar.isExceeded)
        assertFalse(frame.pitchLadder.isEmpty())
        assertFalse(frame.airspeedTape.ticks.isEmpty())
        assertFalse(frame.altitudeTape.ticks.isEmpty())
        assertFalse(frame.headingTape.ticks.isEmpty())

        val encoded = json.encodeToString(FlightHudFrame.serializer(), frame)
        assertTrue(encoded.contains("\"backgroundArgb\":0"))
        assertTrue(encoded.contains("\"backgroundHex\":\"#000000\""))
        val decoded = json.decodeFromString(FlightHudFrame.serializer(), encoded)
        assertEquals(frame, decoded)
        assertEquals(123_456L, decoded.timestampMillis)
        assertEquals(FlightSimPlatform.X_PLANE, decoded.platform)
        assertEquals(frame.cautionFlags, decoded.cautionFlags)
        assertEquals(frame.primaryCaution, decoded.primaryCaution)

        val defaultEncoded = json.encodeToString(FlightHudFrame.serializer(), FlightHudFrame())
        assertEquals(FlightHudFrame(), json.decodeFromString(FlightHudFrame.serializer(), defaultEncoded))

        val inputEncoded = json.encodeToString(FlightHudInput.serializer(), cruiseInput())
        assertEquals(cruiseInput(), json.decodeFromString(FlightHudInput.serializer(), inputEncoded))
        val configEncoded = json.encodeToString(FlightHudConfig.serializer(), FlightHudConfig())
        assertEquals(FlightHudConfig(), json.decodeFromString(FlightHudConfig.serializer(), configEncoded))
    }

    @Test
    fun `frame computed properties reflect caution list`() {
        val cleared = FlightHudFrame(cautionFlags = emptyList())
        assertTrue(cleared.allClear)
        assertFalse(cleared.hasCaution)
        assertNull(cleared.primaryCaution)

        val flagged = FlightHudFrame(
            cautionFlags = listOf(FlightCautionFlag.OVERSPEED, FlightCautionFlag.TERRAIN_PULL_UP)
        )
        assertFalse(flagged.allClear)
        assertTrue(flagged.hasCaution)
        assertEquals(FlightCautionFlag.TERRAIN_PULL_UP, flagged.primaryCaution)
    }

    // ── Sweeps ──────────────────────────────────────────────────────────────

    @Test
    fun `tape and heading sweeps always stay in bounds and finite`() {
        val airspeeds = listOf(0f, 0.4f, 17.3f, 55f, 139.7f, 255.2f, 499.9f, 599.6f, 600f)
        airspeeds.forEach { ias ->
            val tape = render(cruiseInput().copy(indicatedAirspeedKts = ias)).airspeedTape
            assertAllFinite(render(cruiseInput().copy(indicatedAirspeedKts = ias)))
            assertFalse("empty airspeed tape at $ias", tape.ticks.isEmpty())
            assertTrue(tape.ticks.all { it.value in 0f..600f })
            assertTrue(tape.ticks.all { abs(it.offsetDeg) <= 8f + 1e-4f })
            assertTrue(tape.ticks.zipWithNext().all { (a, b) -> b.value > a.value })
            assertEquals(ias, tape.currentValue, 0f)
        }

        val altitudes = listOf(0f, 12.5f, 1234.5f, 10_000f, 33_333.3f, 59_999.9f, 60_000f)
        altitudes.forEach { alt ->
            val frame = render(cruiseInput().copy(barometricAltitudeFt = alt))
            val tape = frame.altitudeTape
            assertAllFinite(frame)
            assertFalse("empty altitude tape at $alt", tape.ticks.isEmpty())
            assertTrue(tape.ticks.all { it.value in 0f..60_000f })
            assertTrue(tape.ticks.all { abs(it.offsetDeg) <= 8f + 1e-4f })
            assertTrue(tape.ticks.zipWithNext().all { (a, b) -> b.value > a.value })
            assertEquals(alt, tape.currentValue, 0f)
        }

        val headings = ArrayList<Float>()
        var h = 0f
        while (h < 360f) {
            headings += h
            h += 7.3f
        }
        headings += listOf(0.05f, 44.99f, 90f, 180f, 270f, 315f, 359.4f, 359.6f)
        headings.forEach { heading ->
            val frame = render(cruiseInput().copy(headingDeg = heading))
            val tape = frame.headingTape
            assertAllFinite(frame)
            assertFalse("empty heading tape at $heading", tape.ticks.isEmpty())
            assertTrue(tape.ticks.all { it.headingDeg >= 0f && it.headingDeg < 360f })
            assertTrue(tape.ticks.all { abs(it.offsetXDeg) <= 10f + 1e-4f })
            assertTrue(tape.ticks.all { tick ->
                val delta = signedDelta(tick.headingDeg, heading)
                abs(delta) <= 30f + 1e-3f &&
                    abs(tick.offsetXDeg - delta * (10f / 30f)) <= 1e-3f
            })
            tape.ticks.forEach { tick ->
                if (tick.isCardinal) {
                    assertTrue(tick.headingDeg == 0f || tick.headingDeg == 90f ||
                        tick.headingDeg == 180f || tick.headingDeg == 270f)
                    assertTrue(tick.isMajor)
                    assertTrue(tick.label in setOf("N", "E", "S", "W"))
                } else {
                    val major = tick.headingDeg % 10f == 0f
                    assertEquals(major, tick.isMajor)
                    assertEquals(
                        if (major) tick.headingDeg.toInt().toString().padStart(3, '0') else "",
                        tick.label,
                    )
                }
            }
        }
    }

    @Test
    fun `envelope sweep never produces flags when within limits`() {
        var heading = 0f
        while (heading < 360f) {
            val frame = render(
                cruiseInput().copy(
                    headingDeg = heading,
                    pitchDeg = -30f + (heading % 60f),
                    rollDeg = -40f + (heading % 80f),
                    indicatedAirspeedKts = 60f + (heading % 250f),
                    angleOfAttackDeg = 1f + (heading % 10f),
                    gLoad = 0.5f + (heading % 3f),
                    barometricAltitudeFt = 1000f + heading * 20f,
                    verticalSpeedFpm = -400f + (heading % 300f),
                    radioAltitudeFt = 600f + heading * 10f,
                )
            )
            assertFalse("unexpected sanitization at heading=$heading", frame.inputSanitized)
            assertTrue("unexpected caution at heading=$heading: ${frame.cautionFlags}", frame.allClear)
            assertAllFinite(frame)
            assertLadderWithinWindow(frame)
            // Tape geometry stays inside its window for every heading.
            assertTrue(frame.airspeedTape.ticks.all { abs(it.offsetDeg) <= 8f + 1e-4f })
            assertTrue(frame.altitudeTape.ticks.all { abs(it.offsetDeg) <= 8f + 1e-4f })
            assertTrue(frame.headingTape.ticks.all { abs(it.offsetXDeg) <= 10f + 1e-4f })
            assertFalse(frame.airspeedTape.ticks.isEmpty())
            assertFalse(frame.altitudeTape.ticks.isEmpty())
            assertFalse(frame.headingTape.ticks.isEmpty())
            assertFalse(frame.pitchLadder.isEmpty())
            assertFalse(frame.flightPathVector.isClamped)
            assertTrue(frame.flightPathVector.isWithinFov)
            heading += 23f
        }
    }

    /** Signed shortest angular delta (from - heading) wrapped into [-180, 180). */
    private fun signedDelta(from: Float, heading: Float): Float {
        var delta = (from - heading) % 360f
        if (delta < 0f) delta += 360f
        if (delta >= 180f) delta -= 360f
        return delta
    }
}
