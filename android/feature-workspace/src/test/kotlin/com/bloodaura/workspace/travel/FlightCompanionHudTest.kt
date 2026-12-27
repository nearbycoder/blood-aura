package com.bloodaura.workspace.travel

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlightCompanionHudTest {

    private fun pass(
        name: String = "DESMARAIS/LUC",
        pnr: String = "ABC123",
        origin: String = "YUL",
        destination: String = "FRA",
        carrier: String = "AC",
        flight: String = " 0834",
        julian: String = "326",
        cabin: String = "J",
        seat: String = "001A",
        sequence: String = "0025",
    ): String {
        val nameField = name.padEnd(20).take(20)
        return buildString {
            append("M1")
            append(nameField)
            append("E")
            append(pnr.padEnd(7).take(7))
            append(origin.padEnd(3).take(3))
            append(destination.padEnd(3).take(3))
            append(carrier.padEnd(2).take(2))
            append(flight.padEnd(5).take(5))
            append(julian.padEnd(3).take(3))
            append(cabin.padEnd(1).take(1))
            append(seat.padEnd(4).take(4))
            append(sequence.padEnd(4).take(4))
            append("1")
            append("00")
            append("100")
        }
    }

    private val canonicalPass =
        "M1DESMARAIS/LUC       EABC123 YULFRAAC 0834326J001A0025100100"

    // ── BCBP parser: happy path ─────────────────────────────────────────────

    @Test
    fun parser_parsesCanonicalBoardingPassFields() {
        val parsed = BcbpBoardingPassParser.parse(canonicalPass)
        assertNotNull(parsed)
        parsed!!
        assertEquals("M1", parsed.format)
        assertEquals("DESMARAIS", parsed.lastName)
        assertEquals("LUC", parsed.firstName)
        assertEquals("LUC DESMARAIS", parsed.passengerName)
        assertEquals("ABC123", parsed.bookingRef)
        assertEquals("YUL", parsed.origin)
        assertEquals("FRA", parsed.destination)
        assertEquals("YUL \u2192 FRA", parsed.route)
        assertEquals("AC", parsed.carrier)
        assertEquals(834, parsed.flightNumber)
        assertEquals("AC 834", parsed.flightLabel)
        assertEquals(326, parsed.julianDay)
        assertEquals(CabinClass.BUSINESS, parsed.cabinClass)
        assertEquals("1A", parsed.seat)
        assertEquals(25, parsed.checkInSequence)
        assertTrue(parsed.isComplete)
    }

    @Test
    fun parser_helperMatchesCanonicalStringByteForByte() {
        assertEquals(canonicalPass, pass())
    }

    @Test
    fun parser_decodesEconomyCabinAndNormalizesSeat() {
        val parsed = BcbpBoardingPassParser.parse(pass(cabin = "Y", seat = "012A"))
        assertNotNull(parsed)
        assertEquals(CabinClass.ECONOMY, parsed!!.cabinClass)
        assertEquals("12A", parsed.seat)
    }

    @Test
    fun parser_decodesFirstAndPremiumEconomyCabins() {
        assertEquals(CabinClass.FIRST, BcbpBoardingPassParser.parse(pass(cabin = "F"))?.cabinClass)
        assertEquals(CabinClass.FIRST, BcbpBoardingPassParser.parse(pass(cabin = "A"))?.cabinClass)
        assertEquals(CabinClass.BUSINESS, BcbpBoardingPassParser.parse(pass(cabin = "C"))?.cabinClass)
        assertEquals(CabinClass.PREMIUM_ECONOMY, BcbpBoardingPassParser.parse(pass(cabin = "W"))?.cabinClass)
        assertEquals(CabinClass.ECONOMY, BcbpBoardingPassParser.parse(pass(cabin = "M"))?.cabinClass)
    }

    @Test
    fun parser_handlesSingleNameHolderWithoutSlash() {
        val parsed = BcbpBoardingPassParser.parse(pass(name = "PLATO"))
        assertNotNull(parsed)
        assertEquals("PLATO", parsed!!.lastName)
        assertNull(parsed.firstName)
        assertEquals("PLATO", parsed.passengerName)
    }

    @Test
    fun parser_preservesHyphenatedAndApostropheNames() {
        val parsed = BcbpBoardingPassParser.parse(pass(name = "O'BRIEN/ANNA-MARIE"))
        assertNotNull(parsed)
        assertEquals("O'BRIEN", parsed!!.lastName)
        assertEquals("ANNA-MARIE", parsed.firstName)
        assertEquals("ANNA-MARIE O'BRIEN", parsed.passengerName)
    }

    @Test
    fun parser_trimsTrailingWhitespaceAndNewlines() {
        val parsed = BcbpBoardingPassParser.parse("  $canonicalPass\n")
        assertNotNull(parsed)
        assertEquals("LUC DESMARAIS", parsed!!.passengerName)
        assertEquals("1A", parsed.seat)
    }

    @Test
    fun parser_flightNumberWithLeadingZeroParsedAsInt() {
        val parsed = BcbpBoardingPassParser.parse(pass(flight = " 0042"))
        assertNotNull(parsed)
        assertEquals(42, parsed!!.flightNumber)
        assertEquals("AC 42", parsed.flightLabel)
    }

    @Test
    fun parser_julianDayBoundaries() {
        assertEquals(1, BcbpBoardingPassParser.parse(pass(julian = "001"))?.julianDay)
        assertEquals(366, BcbpBoardingPassParser.parse(pass(julian = "366"))?.julianDay)
    }

    // ── BCBP parser: malformed / partial input ──────────────────────────────

    @Test
    fun parser_blankAndNullReturnNull() {
        assertNull(BcbpBoardingPassParser.parse(null))
        assertNull(BcbpBoardingPassParser.parse(""))
        assertNull(BcbpBoardingPassParser.parse("     "))
        assertNull(BcbpBoardingPassParser.parse("\n\t"))
    }

    @Test
    fun parser_nonM1HeadersReturnNull() {
        assertNull(BcbpBoardingPassParser.parse("X1DESMARAIS/LUC"))
        assertNull(BcbpBoardingPassParser.parse("M2DESMARAIS/LUC"))
        assertNull(BcbpBoardingPassParser.parse("NOTAPASS"))
        assertNull(BcbpBoardingPassParser.parse("M"))
    }

    @Test
    fun parser_partialHeaderReturnsEmptyFieldsWithoutThrowing() {
        val parsed = BcbpBoardingPassParser.parse("M1")
        assertNotNull(parsed)
        parsed!!
        assertEquals("M1", parsed.format)
        assertNull(parsed.lastName)
        assertNull(parsed.firstName)
        assertNull(parsed.passengerName)
        assertNull(parsed.bookingRef)
        assertNull(parsed.origin)
        assertNull(parsed.destination)
        assertNull(parsed.carrier)
        assertNull(parsed.flightNumber)
        assertNull(parsed.julianDay)
        assertNull(parsed.cabinClass)
        assertNull(parsed.seat)
        assertFalse(parsed.isComplete)
    }

    @Test
    fun parser_truncatedMidNameStillExtractsName() {
        val parsed = BcbpBoardingPassParser.parse("M1DOE/JOHN")
        assertNotNull(parsed)
        assertEquals("DOE", parsed!!.lastName)
        assertEquals("JOHN", parsed.firstName)
        assertEquals("JOHN DOE", parsed.passengerName)
        assertNull(parsed.bookingRef)
        assertNull(parsed.origin)
        assertNull(parsed.seat)
        assertNull(parsed.route)
        assertNull(parsed.flightLabel)
    }

    @Test
    fun parser_malformedPnrIsDropped() {
        assertNull(BcbpBoardingPassParser.parse(pass(pnr = "AB"))?.bookingRef)
        assertNull(BcbpBoardingPassParser.parse(pass(pnr = "AB-123"))?.bookingRef)
        assertNull(BcbpBoardingPassParser.parse(pass(pnr = "AB C12"))?.bookingRef)
    }

    @Test
    fun parser_malformedAirportsAreDropped() {
        val badOrigin = BcbpBoardingPassParser.parse(pass(origin = "12A"))
        assertNotNull(badOrigin)
        assertNull(badOrigin!!.origin)
        assertEquals("FRA", badOrigin.destination)
        assertEquals("??? \u2192 FRA", badOrigin.route)

        val shortDest = BcbpBoardingPassParser.parse(pass(destination = "F"))
        assertNotNull(shortDest)
        assertNull(shortDest!!.destination)
        assertEquals("YUL", shortDest.origin)
        assertEquals("YUL \u2192 ???", shortDest.route)
    }

    @Test
    fun parser_malformedCarrierFlightAndJulianAreDropped() {
        assertNull(BcbpBoardingPassParser.parse(pass(carrier = "A!"))?.carrier)
        assertNull(BcbpBoardingPassParser.parse(pass(flight = "ABCDE"))?.flightNumber)
        assertNull(BcbpBoardingPassParser.parse(pass(flight = "0000"))?.flightNumber)
        assertNull(BcbpBoardingPassParser.parse(pass(julian = "000"))?.julianDay)
        assertNull(BcbpBoardingPassParser.parse(pass(julian = "367"))?.julianDay)
        assertNull(BcbpBoardingPassParser.parse(pass(julian = "12X"))?.julianDay)
    }

    @Test
    fun parser_unknownCabinAndMalformedSeatAreDropped() {
        val parsed = BcbpBoardingPassParser.parse(pass(cabin = "Z", seat = "12"))
        assertNotNull(parsed)
        assertNull(parsed!!.cabinClass)
        assertNull(parsed.seat)
        assertEquals(326, parsed.julianDay)
    }

    @Test
    fun parser_spacedSeatIsNormalized() {
        val parsed = BcbpBoardingPassParser.parse(pass(seat = " 4C "))
        assertNotNull(parsed)
        assertEquals("4C", parsed!!.seat)
    }

    @Test
    fun parser_zeroOrMissingSequenceIsNull() {
        assertNull(BcbpBoardingPassParser.parse(pass(sequence = "0000"))?.checkInSequence)
        assertNull(BcbpBoardingPassParser.parse("M1DOE/JOHN")?.checkInSequence)
    }

    // ── Flight phases & spatial automation ──────────────────────────────────

    @Test
    fun boardingPhase_isClearPassthroughWithFloatingGatePill() {
        val phase = FlightPhase.BOARDING
        assertEquals(0, phase.dimming)
        assertTrue(phase.passthroughEnabled)
        assertTrue(phase.floatingGateSeatPill)
        assertFalse(phase.compactHud)
        assertFalse(phase.stabilizer3Dof)
        assertFalse(phase.flightSaverBatteryProfile)
        val automation = phase.automation()
        assertEquals(0, automation.dimmingLevel)
        assertTrue(automation.passthrough)
        assertTrue(automation.floatingGateSeatPill)
        assertNull(automation.panelCorner)
        assertTrue(automation.summary.isNotBlank())
    }

    @Test
    fun taxiTakeoffPhase_isDimOneCompactWithAisleAwareness() {
        val phase = FlightPhase.TAXI_TAKEOFF
        assertEquals(1, phase.dimming)
        assertTrue(phase.compactHud)
        assertTrue(phase.clearAisleAwareness)
        assertTrue(phase.passthroughEnabled)
        assertFalse(phase.stabilizer3Dof)
        assertFalse(phase.floatingGateSeatPill)
        assertEquals(1, phase.automation().dimmingLevel)
        assertTrue(phase.automation().clearAisleAwareness)
    }

    @Test
    fun cruiseCinemaPhase_isBlackoutImax72hzFlightSaverWithBose() {
        val phase = FlightPhase.CRUISE_CINEMA
        assertEquals(5, phase.dimming)
        assertFalse(phase.passthroughEnabled)
        assertTrue(phase.stabilizer3Dof)
        assertEquals(72, phase.refreshRateHz)
        assertTrue(phase.flightSaverBatteryProfile)
        assertTrue(phase.imaxCinemaMode)
        assertTrue(phase.boseSpatialAudio)
        assertFalse(phase.compactHud)
        assertNull(phase.automation().panelCorner)
        assertTrue(phase.automation().summary.contains("72Hz"))
        assertTrue(phase.automation().summary.contains("IMAX"))
    }

    @Test
    fun mealServicePhase_isClearDimZeroPausesMovieAndDocksUpperRight() {
        val phase = FlightPhase.MEAL_SERVICE
        assertEquals(0, phase.dimming)
        assertTrue(phase.passthroughEnabled)
        assertTrue(phase.pauseMovieOnEntry)
        assertTrue(phase.shrinkPanelToCorner)
        val automation = phase.automation()
        assertEquals(PanelCorner.UPPER_RIGHT, automation.panelCorner)
        assertTrue(automation.pauseMovieRequested)
        assertEquals(0, automation.dimmingLevel)
        assertTrue(automation.passthrough)
    }

    @Test
    fun descentLandingPhase_isClearSwitchesTimezoneAndShowsArrivalGateCard() {
        val phase = FlightPhase.DESCENT_LANDING
        assertEquals(0, phase.dimming)
        assertTrue(phase.passthroughEnabled)
        assertTrue(phase.switchToDestinationTimezone)
        assertTrue(phase.showArrivalGateCard)
        assertFalse(phase.stabilizer3Dof)
        val automation = phase.automation()
        assertTrue(automation.switchToDestinationTimezone)
        assertTrue(automation.arrivalGateCard)
        assertEquals(0, automation.dimmingLevel)
    }

    @Test
    fun phaseFromWire_acceptsWireAndEnumNamesAndRejectsUnknown() {
        assertEquals(5, FlightPhase.entries.size)
        assertEquals(5, FlightPhase.entries.map { it.wire }.distinct().size)
        FlightPhase.entries.forEach { phase ->
            assertEquals(phase, FlightPhase.fromWire(phase.wire))
            assertEquals(phase, FlightPhase.fromWire(phase.name))
            assertEquals(phase, FlightPhase.fromWire(" ${phase.wire.uppercase()} "))
            assertTrue(phase.automation().summary.isNotBlank())
            assertTrue(phase.accentArgb != 0L)
        }
        assertNull(FlightPhase.fromWire(null))
        assertNull(FlightPhase.fromWire("   "))
        assertNull(FlightPhase.fromWire("hypersonic"))
    }

    @Test
    fun automation_hasExpectedRefreshProfilesPerPhase() {
        assertEquals(90, FlightPhase.BOARDING.automation().refreshRateHz)
        assertEquals(90, FlightPhase.TAXI_TAKEOFF.automation().refreshRateHz)
        assertEquals(72, FlightPhase.CRUISE_CINEMA.automation().refreshRateHz)
        assertEquals(72, FlightPhase.MEAL_SERVICE.automation().refreshRateHz)
        assertEquals(90, FlightPhase.DESCENT_LANDING.automation().refreshRateHz)
    }

    // ── Long-haul battery & movie marathon planner ──────────────────────────

    @Test
    fun durationParser_parsesCommonFormats() {
        assertEquals(690, LongHaulBatteryPlanner.parseDurationMinutes("11h 30m"))
        assertEquals(690, LongHaulBatteryPlanner.parseDurationMinutes("11h30m"))
        assertEquals(120, LongHaulBatteryPlanner.parseDurationMinutes("2h"))
        assertEquals(45, LongHaulBatteryPlanner.parseDurationMinutes("45m"))
        assertEquals(90, LongHaulBatteryPlanner.parseDurationMinutes("1:30"))
        assertEquals(665, LongHaulBatteryPlanner.parseDurationMinutes("11 hours 5 minutes"))
        assertEquals(690, LongHaulBatteryPlanner.parseDurationMinutes(" 11 HR 30 MIN "))
    }

    @Test
    fun durationParser_rejectsInvalidInputs() {
        assertNull(LongHaulBatteryPlanner.parseDurationMinutes(null))
        assertNull(LongHaulBatteryPlanner.parseDurationMinutes(""))
        assertNull(LongHaulBatteryPlanner.parseDurationMinutes("   "))
        assertNull(LongHaulBatteryPlanner.parseDurationMinutes("abc"))
        assertNull(LongHaulBatteryPlanner.parseDurationMinutes("0h 0m"))
        assertNull(LongHaulBatteryPlanner.parseDurationMinutes("0:00"))
        assertNull(LongHaulBatteryPlanner.parseDurationMinutes("1:75"))
        assertNull(LongHaulBatteryPlanner.parseDurationMinutes("-2h"))
    }

    @Test
    fun planner_seatPowerRecommends90hzAndCountsMovies() {
        val plan = LongHaulBatteryPlanner.plan(690, 40, hasSeatPower = true)
        assertNotNull(plan)
        plan!!
        assertEquals(90, plan.recommendedRefreshRateHz)
        assertEquals(70, plan.recommendedBrightnessPercent)
        assertFalse(plan.flightSaverRecommended)
        assertEquals(0, plan.estimatedDrainPercent)
        assertEquals(40, plan.projectedLandingBatteryPercent)
        assertTrue(plan.batterySafeWithReserve)
        assertFalse(plan.chargingRecommended)
        assertEquals(690, plan.sustainableMinutes)
        assertEquals(5, plan.moviesThatFit)
        assertEquals("11h 30m", plan.flightDurationLabel)
        assertTrue(plan.summary.startsWith("Seat power: 90Hz"))
    }

    @Test
    fun planner_longHaulBatteryOnlyDropsToUltraSaverAndRecommendsCharging() {
        val plan = LongHaulBatteryPlanner.plan(690, 90)
        assertNotNull(plan)
        plan!!
        assertEquals(72, plan.recommendedRefreshRateHz)
        assertEquals(35, plan.recommendedBrightnessPercent)
        assertTrue(plan.flightSaverRecommended)
        assertEquals(115, plan.estimatedDrainPercent)
        assertEquals(0, plan.projectedLandingBatteryPercent)
        assertFalse(plan.batterySafeWithReserve)
        assertTrue(plan.chargingRecommended)
        assertEquals(450, plan.sustainableMinutes)
        assertEquals(5, plan.moviesThatFit)
        assertTrue(plan.summary.contains("charge"))
    }

    @Test
    fun planner_powerbankEnables72hzFlightSaverForLongHaul() {
        val plan = LongHaulBatteryPlanner.plan(690, 90, hasSeatPower = false, powerbankWh = 60)
        assertNotNull(plan)
        plan!!
        assertEquals(133, plan.powerbankEquivalentPercent)
        assertEquals(72, plan.recommendedRefreshRateHz)
        assertEquals(55, plan.recommendedBrightnessPercent)
        assertTrue(plan.flightSaverRecommended)
        assertEquals(161, plan.estimatedDrainPercent)
        assertEquals(62, plan.projectedLandingBatteryPercent)
        assertTrue(plan.batterySafeWithReserve)
        assertFalse(plan.chargingRecommended)
        assertEquals(690, plan.sustainableMinutes)
        assertEquals(5, plan.moviesThatFit)
    }

    @Test
    fun planner_shortFlightWithHealthyBatteryRecommends90hz() {
        val plan = LongHaulBatteryPlanner.plan(120, 80)
        assertNotNull(plan)
        plan!!
        assertEquals(90, plan.recommendedRefreshRateHz)
        assertEquals(70, plan.recommendedBrightnessPercent)
        assertFalse(plan.flightSaverRecommended)
        assertEquals(40, plan.estimatedDrainPercent)
        assertEquals(40, plan.projectedLandingBatteryPercent)
        assertTrue(plan.batterySafeWithReserve)
        assertFalse(plan.chargingRecommended)
        assertEquals(120, plan.sustainableMinutes)
        assertEquals(1, plan.moviesThatFit)
    }

    @Test
    fun planner_lowBatteryMediumHaulFallsBackToEcoProfile() {
        val plan = LongHaulBatteryPlanner.plan(240, 30)
        assertNotNull(plan)
        plan!!
        assertEquals(72, plan.recommendedRefreshRateHz)
        assertEquals(35, plan.recommendedBrightnessPercent)
        assertTrue(plan.flightSaverRecommended)
        assertEquals(40, plan.estimatedDrainPercent)
        assertEquals(0, plan.projectedLandingBatteryPercent)
        assertFalse(plan.batterySafeWithReserve)
        assertTrue(plan.chargingRecommended)
        assertEquals(90, plan.sustainableMinutes)
        assertEquals(2, plan.moviesThatFit)
    }

    @Test
    fun planner_smallPowerbankUpgradesMediumHaulTo72hz55() {
        val plan = LongHaulBatteryPlanner.plan(240, 30, powerbankWh = 20)
        assertNotNull(plan)
        plan!!
        assertEquals(44, plan.powerbankEquivalentPercent)
        assertEquals(72, plan.recommendedRefreshRateHz)
        assertEquals(55, plan.recommendedBrightnessPercent)
        assertEquals(56, plan.estimatedDrainPercent)
        assertEquals(18, plan.projectedLandingBatteryPercent)
        assertTrue(plan.batterySafeWithReserve)
        assertFalse(plan.chargingRecommended)
        assertEquals(240, plan.sustainableMinutes)
        assertEquals(2, plan.moviesThatFit)
    }

    @Test
    fun planner_threeHourMediumBatteryPicks72hz55() {
        val plan = LongHaulBatteryPlanner.plan(180, 70)
        assertNotNull(plan)
        plan!!
        assertEquals(72, plan.recommendedRefreshRateHz)
        assertEquals(55, plan.recommendedBrightnessPercent)
        assertTrue(plan.flightSaverRecommended)
        assertEquals(42, plan.estimatedDrainPercent)
        assertEquals(28, plan.projectedLandingBatteryPercent)
        assertEquals(180, plan.sustainableMinutes)
        assertEquals(1, plan.moviesThatFit)
    }

    @Test
    fun planner_clampsBatteryPercentToZeroThroughHundred() {
        val low = LongHaulBatteryPlanner.plan(120, -40)
        assertNotNull(low)
        assertEquals(0, low!!.puckBatteryPercent)
        assertFalse(low.batterySafeWithReserve)
        assertTrue(low.chargingRecommended)

        val high = LongHaulBatteryPlanner.plan(120, 250)
        assertNotNull(high)
        assertEquals(100, high!!.puckBatteryPercent)
        assertTrue(high.batterySafeWithReserve)
    }

    @Test
    fun planner_convertsPowerbankWhToPercent() {
        assertEquals(0, LongHaulBatteryPlanner.powerbankToPercent(null))
        assertEquals(0, LongHaulBatteryPlanner.powerbankToPercent(0))
        assertEquals(0, LongHaulBatteryPlanner.powerbankToPercent(-10))
        assertEquals(100, LongHaulBatteryPlanner.powerbankToPercent(45))
        assertEquals(49, LongHaulBatteryPlanner.powerbankToPercent(22))
        assertEquals(20, LongHaulBatteryPlanner.powerbankToPercent(9))
    }

    @Test
    fun planner_rejectsInvalidDurationsAndMovieRuntimes() {
        assertNull(LongHaulBatteryPlanner.plan(0, 80))
        assertNull(LongHaulBatteryPlanner.plan(-10, 80))
        assertNull(LongHaulBatteryPlanner.plan(120, 80, movieRuntimeMinutes = 0))
    }

    @Test
    fun planner_shortFlightCanFitZeroMovies() {
        val plan = LongHaulBatteryPlanner.plan(90, 100)
        assertNotNull(plan)
        assertEquals(0, plan!!.moviesThatFit)
        assertTrue(plan.summary.contains("0 movies"))
    }

    @Test
    fun planner_customMovieRuntimeChangesCount() {
        val plan = LongHaulBatteryPlanner.plan(690, 80, movieRuntimeMinutes = 150)
        assertNotNull(plan)
        assertEquals(4, plan!!.moviesThatFit)
        assertEquals(150, plan.movieRuntimeMinutes)
    }

    // ── Jet-lag sleep & light-exposure pacer ────────────────────────────────

    @Test
    fun utcOffsetParser_handlesSignedAndPrefixedValues() {
        assertEquals(540, JetLagPacer.parseUtcOffsetMinutes("+9"))
        assertEquals(-300, JetLagPacer.parseUtcOffsetMinutes("-5"))
        assertEquals(330, JetLagPacer.parseUtcOffsetMinutes("+05:30"))
        assertEquals(-330, JetLagPacer.parseUtcOffsetMinutes("-0530"))
        assertEquals(-240, JetLagPacer.parseUtcOffsetMinutes("UTC-4"))
        assertEquals(120, JetLagPacer.parseUtcOffsetMinutes("GMT+2"))
        assertEquals(0, JetLagPacer.parseUtcOffsetMinutes("Z"))
        assertEquals(0, JetLagPacer.parseUtcOffsetMinutes("UTC"))
        assertEquals(300, JetLagPacer.parseUtcOffsetMinutes("5"))
    }

    @Test
    fun utcOffsetParser_rejectsMalformedOrOutOfRange() {
        assertNull(JetLagPacer.parseUtcOffsetMinutes(null))
        assertNull(JetLagPacer.parseUtcOffsetMinutes(""))
        assertNull(JetLagPacer.parseUtcOffsetMinutes("abc"))
        assertNull(JetLagPacer.parseUtcOffsetMinutes("+15"))
        assertNull(JetLagPacer.parseUtcOffsetMinutes("-13"))
        assertNull(JetLagPacer.parseUtcOffsetMinutes("+14:30"))
        assertNull(JetLagPacer.parseUtcOffsetMinutes("+5:60"))
    }

    @Test
    fun clockFormatter_wrapsAndPads() {
        assertEquals("00:00", JetLagPacer.formatClockMinutes(0))
        assertEquals("01:30", JetLagPacer.formatClockMinutes(90))
        assertEquals("23:45", JetLagPacer.formatClockMinutes(1425))
        assertEquals("23:30", JetLagPacer.formatClockMinutes(-30))
        assertEquals("00:00", JetLagPacer.formatClockMinutes(1440))
    }

    @Test
    fun defaultBedtime_dependsOnDirection() {
        assertEquals(22 * 60, JetLagPacer.defaultBedtimeLocalMinutes(JetLagDirection.EASTBOUND))
        assertEquals(23 * 60 + 30, JetLagPacer.defaultBedtimeLocalMinutes(JetLagDirection.WESTBOUND))
        assertEquals(23 * 60, JetLagPacer.defaultBedtimeLocalMinutes(JetLagDirection.NONE))
        assertEquals(JetLagDirection.EASTBOUND, JetLagDirection.fromWire("eastbound"))
        assertEquals(JetLagDirection.WESTBOUND, JetLagDirection.fromWire("WESTBOUND"))
        assertNull(JetLagDirection.fromWire("sideways"))
    }

    @Test
    fun jetLag_eastboundOvernightFlightSchedulesSleepAndAmberWindDown() {
        val plan = JetLagPacer.plan(
            originUtcOffsetMinutes = 0,
            destinationUtcOffsetMinutes = 300,
            flightDurationMinutes = 420,
            departureLocalMinutesOfDay = 19 * 60,
        )
        assertNotNull(plan)
        plan!!
        assertEquals(JetLagDirection.EASTBOUND, plan.direction)
        assertEquals(300, plan.offsetShiftMinutes)
        assertEquals(5.0, plan.jetLagHours, 0.0001)
        assertEquals("00:00", plan.destinationLocalAtDepartureLabel)
        assertEquals("07:00", plan.destinationLocalAtArrivalLabel)
        assertEquals("22:00", plan.targetBedtimeLabel)
        assertEquals(RelativeTimeWindow(30, 390), plan.sleepWindow)
        assertEquals(RelativeTimeWindow(0, 30), plan.amberScreenWindow)
        assertEquals(RelativeTimeWindow(390, 420), plan.wakeLightWindow)
        assertEquals(3, plan.lightSegments.size)
        assertEquals(LightExposureMode.WIND_DOWN_AMBER, plan.lightSegments[0].mode)
        assertEquals(LightExposureMode.SLEEP_BLACKOUT, plan.lightSegments[1].mode)
        assertEquals(LightExposureMode.WAKE_BRIGHT, plan.lightSegments[2].mode)
        assertEquals(1850, LightExposureMode.WIND_DOWN_AMBER.colorTempKelvin)
        assertTrue(plan.advice.contains("Eastbound"))
        assertTrue(plan.summary.contains("Eastbound"))
    }

    @Test
    fun jetLag_daytimeWestboundFlightHasNoSleepWindow() {
        val plan = JetLagPacer.plan(
            originUtcOffsetMinutes = 0,
            destinationUtcOffsetMinutes = -300,
            flightDurationMinutes = 480,
            departureLocalMinutesOfDay = 11 * 60,
        )
        assertNotNull(plan)
        plan!!
        assertEquals(JetLagDirection.WESTBOUND, plan.direction)
        assertEquals(-300, plan.offsetShiftMinutes)
        assertEquals("06:00", plan.destinationLocalAtDepartureLabel)
        assertEquals("14:00", plan.destinationLocalAtArrivalLabel)
        assertNull(plan.sleepWindow)
        assertNull(plan.amberScreenWindow)
        assertNull(plan.wakeLightWindow)
        assertEquals(1, plan.lightSegments.size)
        assertEquals(LightExposureMode.DAY_NEUTRAL, plan.lightSegments[0].mode)
        assertEquals(0, plan.lightSegments[0].startMinute)
        assertEquals(480, plan.lightSegments[0].endMinute)
        assertTrue(plan.advice.contains("Westbound"))
    }

    @Test
    fun jetLag_westboundLateArrivalDelaysBedtime() {
        val plan = JetLagPacer.plan(
            originUtcOffsetMinutes = 300,
            destinationUtcOffsetMinutes = 0,
            flightDurationMinutes = 480,
            departureLocalMinutesOfDay = 2 * 60,
        )
        assertNotNull(plan)
        plan!!
        assertEquals(JetLagDirection.WESTBOUND, plan.direction)
        assertEquals("21:00", plan.destinationLocalAtDepartureLabel)
        assertEquals("05:00", plan.destinationLocalAtArrivalLabel)
        assertEquals("23:30", plan.targetBedtimeLabel)
        assertEquals(RelativeTimeWindow(150, 450), plan.sleepWindow)
        assertEquals(RelativeTimeWindow(30, 150), plan.amberScreenWindow)
        assertEquals(RelativeTimeWindow(450, 480), plan.wakeLightWindow)
        assertTrue(plan.summary.contains("sleep 2h30m-7h30m"))
    }

    @Test
    fun jetLag_sameOffsetDirectionIsNone() {
        val plan = JetLagPacer.plan(
            originUtcOffsetMinutes = -300,
            destinationUtcOffsetMinutes = -300,
            flightDurationMinutes = 300,
            departureLocalMinutesOfDay = 10 * 60,
        )
        assertNotNull(plan)
        plan!!
        assertEquals(JetLagDirection.NONE, plan.direction)
        assertEquals(0.0, plan.jetLagHours, 0.0001)
        assertNull(plan.sleepWindow)
        assertTrue(plan.advice.contains("Minimal"))
        assertEquals("10:00", plan.destinationLocalAtDepartureLabel)
        assertEquals("15:00", plan.destinationLocalAtArrivalLabel)
    }

    @Test
    fun jetLag_predawnDestinationCapsSleepAtDestinationWakeTime() {
        val plan = JetLagPacer.plan(
            originUtcOffsetMinutes = -480,
            destinationUtcOffsetMinutes = 0,
            flightDurationMinutes = 600,
            departureLocalMinutesOfDay = 18 * 60,
        )
        assertNotNull(plan)
        plan!!
        assertEquals(JetLagDirection.EASTBOUND, plan.direction)
        assertEquals("02:00", plan.destinationLocalAtDepartureLabel)
        assertEquals("12:00", plan.destinationLocalAtArrivalLabel)
        assertEquals(RelativeTimeWindow(30, 300), plan.sleepWindow)
        assertEquals(RelativeTimeWindow(0, 30), plan.amberScreenWindow)
        assertEquals(RelativeTimeWindow(300, 360), plan.wakeLightWindow)
        assertEquals(4, plan.lightSegments.size)
        assertEquals(LightExposureMode.DAY_NEUTRAL, plan.lightSegments[3].mode)
        assertEquals(360, plan.lightSegments[3].startMinute)
        assertEquals(600, plan.lightSegments[3].endMinute)
    }

    @Test
    fun jetLag_lateEveningFlightCapsSleepBeforeLandingBuffer() {
        val plan = JetLagPacer.plan(
            originUtcOffsetMinutes = 0,
            destinationUtcOffsetMinutes = 0,
            flightDurationMinutes = 300,
            departureLocalMinutesOfDay = 22 * 60 + 30,
        )
        assertNotNull(plan)
        plan!!
        assertEquals(JetLagDirection.NONE, plan.direction)
        assertEquals("22:30", plan.destinationLocalAtDepartureLabel)
        assertEquals("03:30", plan.destinationLocalAtArrivalLabel)
        assertEquals("23:00", plan.targetBedtimeLabel)
        assertEquals(RelativeTimeWindow(30, 270), plan.sleepWindow)
        assertEquals(RelativeTimeWindow(0, 30), plan.amberScreenWindow)
        assertEquals(RelativeTimeWindow(270, 300), plan.wakeLightWindow)
    }

    @Test
    fun jetLag_explicitBedtimeOverrideIsRespected() {
        val plan = JetLagPacer.plan(
            originUtcOffsetMinutes = 0,
            destinationUtcOffsetMinutes = 0,
            flightDurationMinutes = 480,
            departureLocalMinutesOfDay = 20 * 60,
            targetBedtimeLocalMinutes = 20 * 60,
        )
        assertNotNull(plan)
        plan!!
        assertEquals("20:00", plan.targetBedtimeLabel)
        assertEquals(RelativeTimeWindow(30, 450), plan.sleepWindow)
        assertEquals(RelativeTimeWindow(0, 30), plan.amberScreenWindow)
    }

    @Test
    fun jetLag_lightSegmentsCoverFlightContiguously() {
        val plan = JetLagPacer.plan(0, 300, 420, 19 * 60)
        assertNotNull(plan)
        val segments = plan!!.lightSegments
        assertEquals(0, segments.first().startMinute)
        assertEquals(420, segments.last().endMinute)
        for (index in 0 until segments.size - 1) {
            assertEquals(segments[index].endMinute, segments[index + 1].startMinute)
        }
        segments.forEach { assertTrue(it.endMinute > it.startMinute) }
        assertTrue(segments.any { it.mode == LightExposureMode.SLEEP_BLACKOUT && it.mode.maxBrightnessPercent == 0 })
    }

    @Test
    fun jetLag_rejectsInvalidInputs() {
        assertNull(JetLagPacer.plan(0, 300, 0, 19 * 60))
        assertNull(JetLagPacer.plan(0, 300, -10, 19 * 60))
        assertNull(JetLagPacer.plan(-800, 300, 420, 19 * 60))
        assertNull(JetLagPacer.plan(0, 900, 420, 19 * 60))
        assertNull(JetLagPacer.plan(0, 300, 420, 19 * 60, targetBedtimeLocalMinutes = 1440))
        assertNull(JetLagPacer.plan(0, 300, 420, 19 * 60, wakeLocalMinutes = -1))
    }

    @Test
    fun lightModes_haveExpectedMetadata() {
        assertEquals(1850, LightExposureMode.WIND_DOWN_AMBER.colorTempKelvin)
        assertEquals(0, LightExposureMode.SLEEP_BLACKOUT.maxBrightnessPercent)
        assertEquals(5600, LightExposureMode.WAKE_BRIGHT.colorTempKelvin)
        assertEquals(LightExposureMode.SLEEP_BLACKOUT, LightExposureMode.fromWire("sleep_blackout"))
        assertNull(LightExposureMode.fromWire("neon"))
    }

    // ── FlightCompanionHudEngine ────────────────────────────────────────────

    @Test
    fun engine_initialStateIsBoarding() {
        val engine = FlightCompanionHudEngine()
        val state = engine.state.value
        assertEquals(FlightPhase.BOARDING, state.phase)
        assertEquals(0, state.automation.dimmingLevel)
        assertTrue(state.automation.passthrough)
        assertNull(state.boardingPass)
        assertFalse(state.timezoneSwitched)
        assertFalse(state.arrivalGateCardVisible)
        assertEquals("Gate -- \u00b7 Seat --", state.floatingPillText)
        assertNull(state.arrivalGateCard)
    }

    @Test
    fun engine_scanBoardingPassUpdatesStateAndPill() {
        val engine = FlightCompanionHudEngine()
        val parsed = engine.scanBoardingPass(canonicalPass)
        assertNotNull(parsed)
        val state = engine.state.value
        assertEquals("LUC DESMARAIS", state.passengerName)
        assertEquals("1A", state.seatLabel)
        assertEquals("boarding_pass_scanned", state.lastEvent)
        assertEquals("Gate -- \u00b7 Seat 1A", state.floatingPillText)
    }

    @Test
    fun engine_invalidBoardingPassLeavesStateUntouched() {
        val engine = FlightCompanionHudEngine()
        engine.scanBoardingPass(canonicalPass)
        val before = engine.state.value
        assertNull(engine.scanBoardingPass("garbage"))
        assertEquals(before, engine.state.value)
    }

    @Test
    fun engine_setGateUpdatesPillAndNormalizes() {
        val engine = FlightCompanionHudEngine()
        engine.scanBoardingPass(canonicalPass)
        engine.setGate("  b12 ")
        assertEquals("B12", engine.state.value.gate)
        assertEquals("Gate B12 \u00b7 Seat 1A", engine.state.value.floatingPillText)
        engine.setGate("   ")
        assertNull(engine.state.value.gate)
        assertEquals("Gate -- \u00b7 Seat 1A", engine.state.value.floatingPillText)
    }

    @Test
    fun engine_setPhaseCruiseAppliesCinemaAutomation() {
        val engine = FlightCompanionHudEngine()
        val state = engine.setPhase(FlightPhase.CRUISE_CINEMA)
        assertEquals(FlightPhase.CRUISE_CINEMA, state.phase)
        val automation = state.automation
        assertEquals(5, automation.dimmingLevel)
        assertFalse(automation.passthrough)
        assertTrue(automation.stabilizer3Dof)
        assertEquals(72, automation.refreshRateHz)
        assertTrue(automation.flightSaverBatteryProfile)
        assertTrue(automation.imaxCinemaMode)
        assertTrue(automation.boseSpatialAudio)
        assertNull(state.panelCorner)
        assertEquals("phase_cruise_cinema", state.lastEvent)
    }

    @Test
    fun engine_taxiAndDescentTransitionsUpdateSpatialFlags() {
        val engine = FlightCompanionHudEngine()
        engine.scanBoardingPass(canonicalPass)

        val taxi = engine.setPhase(FlightPhase.TAXI_TAKEOFF)
        assertEquals(1, taxi.automation.dimmingLevel)
        assertTrue(taxi.automation.compactHud)
        assertTrue(taxi.automation.clearAisleAwareness)
        assertEquals("Seat 1A \u00b7 Aisle clear for crew", taxi.floatingPillText)

        engine.setArrivalGate(" c42 ")
        val descent = engine.setPhase(FlightPhase.DESCENT_LANDING)
        assertEquals(0, descent.automation.dimmingLevel)
        assertTrue(descent.timezoneSwitched)
        assertTrue(descent.arrivalGateCardVisible)
        val card = descent.arrivalGateCard
        assertNotNull(card)
        assertEquals("FRA", card!!.destinationIata)
        assertEquals("C42", card.gate)
        assertEquals("FRA \u00b7 Gate C42", card.headline)
        assertEquals("Welcome to FRA", card.title)
    }

    @Test
    fun engine_leavingDescentHidesArrivalCardButKeepsTimezoneSwitch() {
        val engine = FlightCompanionHudEngine()
        engine.scanBoardingPass(canonicalPass)
        engine.setPhase(FlightPhase.DESCENT_LANDING)
        assertNotNull(engine.state.value.arrivalGateCard)
        val cruise = engine.setPhase(FlightPhase.CRUISE_CINEMA)
        assertFalse(cruise.arrivalGateCardVisible)
        assertNull(cruise.arrivalGateCard)
        assertTrue(cruise.timezoneSwitched)
    }

    @Test
    fun engine_pinchMealServicePausesMovieClearsLensAndDocksPanel() {
        val engine = FlightCompanionHudEngine()
        engine.scanBoardingPass(canonicalPass)
        engine.setPhase(FlightPhase.CRUISE_CINEMA)
        engine.startMovie("Dune")
        engine.advanceMovie(20)

        val meal = engine.enterMealServiceByPinch()
        assertEquals(FlightPhase.MEAL_SERVICE, meal.phase)
        assertEquals(0, meal.automation.dimmingLevel)
        assertTrue(meal.automation.passthrough)
        assertTrue(meal.moviePaused)
        assertEquals(PanelCorner.UPPER_RIGHT, meal.panelCorner)
        assertEquals(20, meal.movieElapsedMinutes)
        assertEquals("Meal service \u00b7 Movie paused", meal.floatingPillText)

        engine.advanceMovie(10)
        assertEquals(20, engine.state.value.movieElapsedMinutes)

        val restored = engine.restoreCruiseAfterMeal()
        assertEquals(FlightPhase.CRUISE_CINEMA, restored.phase)
        assertFalse(restored.moviePaused)
        assertNull(restored.panelCorner)
        assertEquals(5, restored.automation.dimmingLevel)
        engine.advanceMovie(10)
        assertEquals(30, engine.state.value.movieElapsedMinutes)
    }

    @Test
    fun engine_manualPauseSurvivesCruisePhaseReapply() {
        val engine = FlightCompanionHudEngine()
        engine.startMovie("Interstellar")
        engine.pauseMovie()
        val state = engine.setPhase(FlightPhase.CRUISE_CINEMA)
        assertTrue(state.moviePaused)
    }

    @Test
    fun engine_configureFlightStoresMarathonPlanAndDuration() {
        val engine = FlightCompanionHudEngine()
        val plan = engine.configureFlight("11h 30m", 90)
        assertNotNull(plan)
        assertEquals(72, plan!!.recommendedRefreshRateHz)
        val state = engine.state.value
        assertEquals(690, state.flightDurationMinutes)
        assertEquals(90, state.puckBatteryPercent)
        assertFalse(state.seatPowerAvailable)
        assertEquals(plan, state.marathonPlan)
        assertEquals("marathon_planned", state.lastEvent)
    }

    @Test
    fun engine_configureFlightWithPowerbankStoresPowerFields() {
        val engine = FlightCompanionHudEngine()
        val plan = engine.configureFlight("4h", 30, hasSeatPower = true, powerbankWh = 30)
        assertNotNull(plan)
        assertTrue(plan!!.hasSeatPower)
        assertEquals(30, plan.powerbankWh)
        assertEquals(90, plan.recommendedRefreshRateHz)
        assertTrue(engine.state.value.seatPowerAvailable)
        assertEquals(30, engine.state.value.powerbankWh)
        assertEquals(240, engine.state.value.flightDurationMinutes)
    }

    @Test
    fun engine_configureFlightRejectsInvalidDurationWithoutMutation() {
        val engine = FlightCompanionHudEngine()
        engine.configureFlight("2h", 80)
        val before = engine.state.value
        assertNull(engine.configureFlight("not-a-duration", 50))
        assertEquals(before, engine.state.value)
    }

    @Test
    fun engine_planJetLagRequiresConfiguredFlightOrExplicitDuration() {
        val engine = FlightCompanionHudEngine()
        assertNull(engine.planJetLag(0, 300))

        val plan = engine.planJetLag(0, 300, departureLocalMinutesOfDay = 19 * 60, flightDurationMinutes = 420)
        assertNotNull(plan)
        assertEquals(JetLagDirection.EASTBOUND, plan!!.direction)
        assertEquals(plan, engine.state.value.jetLagPlan)
        assertEquals(420, engine.state.value.flightDurationMinutes)
        assertEquals("jetlag_planned", engine.state.value.lastEvent)
        assertNull(engine.state.value.arrivalGateCard)
    }

    @Test
    fun engine_planJetLagStringOverloadUsesConfiguredDuration() {
        val engine = FlightCompanionHudEngine()
        engine.configureFlight("7h", 80)
        val plan = engine.planJetLag("UTC+0", "UTC+5", departureLocalMinutesOfDay = 19 * 60)
        assertNotNull(plan)
        assertEquals(300, plan!!.offsetShiftMinutes)
        assertEquals("07:00", plan.destinationLocalAtArrivalLabel)
        assertNull(engine.planJetLag("bad", "+5"))
    }

    @Test
    fun engine_arrivalGateCardShowsDestinationLocalTimeWhenJetLagIsPlanned() {
        val engine = FlightCompanionHudEngine()
        engine.scanBoardingPass(canonicalPass)
        engine.configureFlight("7h", 80)
        engine.planJetLag("UTC+0", "UTC+5", departureLocalMinutesOfDay = 19 * 60)
        engine.setArrivalGate("D12")
        val state = engine.setPhase(FlightPhase.DESCENT_LANDING)
        val card = state.arrivalGateCard
        assertNotNull(card)
        assertEquals("FRA \u00b7 Gate D12 \u00b7 07:00 local", card!!.headline)
    }

    @Test
    fun engine_arrivalGateFallsBackToTbd() {
        val engine = FlightCompanionHudEngine()
        engine.scanBoardingPass(canonicalPass)
        val state = engine.setPhase(FlightPhase.DESCENT_LANDING)
        assertEquals("FRA \u00b7 Gate TBD", state.arrivalGateCard?.headline)
    }

    @Test
    fun engine_moviePlaybackLifecycle() {
        val engine = FlightCompanionHudEngine()
        assertFalse(engine.startMovie("   "))
        assertNull(engine.state.value.movieTitle)

        assertTrue(engine.startMovie("  Arrival ", elapsedMinutes = 10))
        assertEquals("Arrival", engine.state.value.movieTitle)
        assertFalse(engine.state.value.moviePaused)
        assertEquals(10, engine.state.value.movieElapsedMinutes)

        engine.advanceMovie(5)
        assertEquals(15, engine.state.value.movieElapsedMinutes)
        engine.advanceMovie(-3)
        assertEquals(15, engine.state.value.movieElapsedMinutes)

        engine.pauseMovie()
        assertTrue(engine.state.value.moviePaused)
        engine.advanceMovie(5)
        assertEquals(15, engine.state.value.movieElapsedMinutes)

        engine.resumeMovie()
        assertFalse(engine.state.value.moviePaused)
        engine.advanceMovie(5)
        assertEquals(20, engine.state.value.movieElapsedMinutes)

        engine.endMovie()
        assertNull(engine.state.value.movieTitle)
        assertFalse(engine.state.value.moviePaused)
        assertEquals(0, engine.state.value.movieElapsedMinutes)
    }

    @Test
    fun engine_pauseAndResumeWithoutMovieAreNoOps() {
        val engine = FlightCompanionHudEngine()
        val before = engine.state.value
        engine.pauseMovie()
        engine.resumeMovie()
        assertEquals(before, engine.state.value)
    }

    @Test
    fun engine_resetClearsAllState() {
        val engine = FlightCompanionHudEngine()
        engine.scanBoardingPass(canonicalPass)
        engine.setGate("A1")
        engine.configureFlight("4h", 50, hasSeatPower = true)
        engine.planJetLag(0, 300, 19 * 60)
        engine.startMovie("Heat")
        engine.setPhase(FlightPhase.DESCENT_LANDING)
        engine.reset()
        assertEquals(FlightCompanionState(), engine.state.value)
        assertEquals(FlightPhase.BOARDING, engine.state.value.phase)
    }

    @Test
    fun engine_loadDemoBoardingPassReturnsScannedState() {
        val engine = FlightCompanionHudEngine()
        val state = engine.loadDemoBoardingPass(canonicalPass)
        assertEquals("LUC DESMARAIS", state.passengerName)
        assertEquals("1A", state.seatLabel)
    }

    @Test
    fun engine_exposesStateFlowWithCurrentValue() = runTest {
        val engine = FlightCompanionHudEngine()
        assertEquals(FlightPhase.BOARDING, engine.state.first().phase)
        engine.setPhase(FlightPhase.TAXI_TAKEOFF)
        assertEquals(FlightPhase.TAXI_TAKEOFF, engine.state.first().phase)
        engine.setPhase(FlightPhase.CRUISE_CINEMA)
        assertEquals(FlightPhase.CRUISE_CINEMA, engine.state.first().phase)
    }

    @Test
    fun engine_initialPhaseConstructorAppliesPhaseFlags() {
        val engine = FlightCompanionHudEngine(FlightPhase.DESCENT_LANDING)
        val state = engine.state.value
        assertEquals(FlightPhase.DESCENT_LANDING, state.phase)
        assertTrue(state.timezoneSwitched)
        assertTrue(state.arrivalGateCardVisible)
        assertNotNull(state.arrivalGateCard)
    }
}
