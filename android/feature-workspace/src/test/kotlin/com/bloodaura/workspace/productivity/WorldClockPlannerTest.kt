package com.bloodaura.workspace.productivity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class WorldClockPlannerTest {

    // 2026-07-14 is a Tuesday; 06:30 UTC -> Tokyo 15:30 (+9), Austin 01:30 (-5).
    private val summerMillis: Long = Instant.parse("2026-07-14T06:30:00Z").toEpochMilli()
    private val winterMillis: Long = Instant.parse("2026-01-15T17:00:00Z").toEpochMilli()

    private fun hub(id: String): WorldClockCity =
        requireNotNull(BuiltInWorldClockCities.byId(id)) { "Missing built-in hub $id" }

    private fun defaultTeam(): List<WorldClockCity> =
        BuiltInWorldClockCities.DEFAULT_TEAM_CITY_IDS.map { id -> hub(id) }

    // -----------------------------------------------------------------------
    // Built-in catalog
    // -----------------------------------------------------------------------

    @Test
    fun builtInCities_hasTwelveDistinctGlobalHubs() {
        val cities = BuiltInWorldClockCities.ALL
        assertEquals(12, cities.size)
        assertEquals(12, cities.map { it.id }.distinct().size)
        assertEquals(
            listOf(
                "san_francisco",
                "new_york",
                "austin",
                "london",
                "berlin",
                "zurich",
                "dubai",
                "bengaluru",
                "singapore",
                "tokyo",
                "seoul",
                "sydney",
            ),
            cities.map { it.id },
        )
        assertEquals(
            listOf(
                "San Francisco",
                "New York",
                "Austin",
                "London",
                "Berlin",
                "Zurich",
                "Dubai",
                "Bengaluru",
                "Singapore",
                "Tokyo",
                "Seoul",
                "Sydney",
            ),
            cities.map { it.label },
        )
    }

    @Test
    fun builtInCities_zonesResolveAndWorkHoursDefault() {
        val cities = BuiltInWorldClockCities.ALL
        assertTrue(cities.all { city -> city.workStartHour == 9 && city.workEndHour == 18 })
        assertTrue(cities.all { city -> BuiltInWorldClockCities.isValidZoneId(city.zoneId) })
        assertTrue(cities.all { city -> city.resolvedZone().id == city.zoneId })
        assertEquals("America/Los_Angeles", hub("san_francisco").zoneId)
        assertEquals("America/Chicago", hub("austin").zoneId)
        assertEquals("Asia/Kolkata", hub("bengaluru").zoneId)
        assertEquals("Asia/Tokyo", hub("tokyo").zoneId)
        assertEquals("Australia/Sydney", hub("sydney").zoneId)
    }

    @Test
    fun builtInCities_defaultPinnedHudAndTeamConfiguration() {
        assertEquals(
            listOf("san_francisco", "austin", "london", "tokyo"),
            BuiltInWorldClockCities.DEFAULT_PINNED_HUD_IDS,
        )
        assertEquals(
            listOf("san_francisco", "austin", "new_york", "london"),
            BuiltInWorldClockCities.DEFAULT_TEAM_CITY_IDS,
        )
        assertEquals("austin", BuiltInWorldClockCities.DEFAULT_REFERENCE_CITY_ID)
    }

    @Test
    fun builtInCities_byIdLooksUpTokyo() {
        val tokyo = BuiltInWorldClockCities.byId("tokyo")
        assertNotNull(tokyo)
        assertEquals("Tokyo", tokyo!!.label)
        assertEquals("Asia/Tokyo", tokyo.zoneId)
        assertTrue(tokyo.pinnedToHud)
        assertNull(BuiltInWorldClockCities.byId("atlantis"))
    }

    // -----------------------------------------------------------------------
    // Solar terminator + work-hour classification
    // -----------------------------------------------------------------------

    @Test
    fun solarPhase_boundariesClassifyDawnDayDuskNight() {
        assertEquals(SolarPhase.NIGHT, classifySolarPhase(0))
        assertEquals(SolarPhase.NIGHT, classifySolarPhase(4))
        assertEquals(SolarPhase.DAWN, classifySolarPhase(5))
        assertEquals(SolarPhase.DAWN, classifySolarPhase(6))
        assertEquals(SolarPhase.DAY, classifySolarPhase(7))
        assertEquals(SolarPhase.DAY, classifySolarPhase(12))
        assertEquals(SolarPhase.DAY, classifySolarPhase(17))
        assertEquals(SolarPhase.DUSK, classifySolarPhase(18))
        assertEquals(SolarPhase.DUSK, classifySolarPhase(19))
        assertEquals(SolarPhase.NIGHT, classifySolarPhase(20))
        assertEquals(SolarPhase.NIGHT, classifySolarPhase(23))
        assertEquals(SolarPhase.NIGHT, classifySolarPhase(-1))
        assertEquals(SolarPhase.DAWN, classifySolarPhase(29))
    }

    @Test
    fun solarPhase_eachPhaseHasDistinctAdditiveGlow() {
        val phases = SolarPhase.entries
        assertEquals(4, phases.size)
        assertEquals(4, phases.map { phase -> phase.additiveGlowArgb }.distinct().size)
        assertTrue(phases.all { phase -> phase.iconName.isNotBlank() && phase.label.isNotBlank() })
        assertEquals(SolarPhase.DAWN, SolarPhase.fromWire("dawn"))
        assertEquals(SolarPhase.DAY, SolarPhase.fromWire("DAY"))
        assertEquals(SolarPhase.DUSK, SolarPhase.fromWire("Dusk"))
        assertNull(SolarPhase.fromWire("midnight-snack"))
        assertNull(SolarPhase.fromWire(null))
    }

    @Test
    fun workStatus_workingWindowBoundariesGreenAmberRed() {
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, classifyWorkStatus(9 * 60, 9, 18))
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, classifyWorkStatus(17 * 60 + 59, 9, 18))
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, classifyWorkStatus(13 * 60, 9, 18))
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, classifyWorkStatus(8 * 60, 9, 18))
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, classifyWorkStatus(7 * 60 + 30, 9, 18))
        assertEquals(WorkHourStatus.RED_OFF_HOURS, classifyWorkStatus(7 * 60, 9, 18))
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, classifyWorkStatus(18 * 60, 9, 18))
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, classifyWorkStatus(19 * 60 + 59, 9, 18))
        assertEquals(WorkHourStatus.RED_OFF_HOURS, classifyWorkStatus(20 * 60, 9, 18))
        assertEquals(WorkHourStatus.RED_OFF_HOURS, classifyWorkStatus(0, 9, 18))
    }

    @Test
    fun workStatus_wraparoundNightShiftHandlesStretch() {
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, classifyWorkStatus(23 * 60, 22, 6))
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, classifyWorkStatus(5 * 60 + 59, 22, 6))
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, classifyWorkStatus(6 * 60, 22, 6))
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, classifyWorkStatus(21 * 60, 22, 6))
        assertEquals(WorkHourStatus.RED_OFF_HOURS, classifyWorkStatus(20 * 60, 22, 6))
        assertEquals(WorkHourStatus.RED_OFF_HOURS, classifyWorkStatus(12 * 60, 22, 6))
    }

    @Test
    fun workStatus_fullDayWindowWhenStartEqualsEnd() {
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, classifyWorkStatus(0, 0, 24))
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, classifyWorkStatus(12 * 60, 0, 24))
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, classifyWorkStatus(23 * 60 + 59, 8, 8))
    }

    @Test
    fun workStatus_enumMetadataAndFromWire() {
        assertTrue(WorkHourStatus.GREEN_ALL_WORKING.isWorking)
        assertTrue(WorkHourStatus.GREEN_ALL_WORKING.isAvailable)
        assertTrue(WorkHourStatus.AMBER_STRETCH_HOURS.isAvailable)
        assertFalse(WorkHourStatus.AMBER_STRETCH_HOURS.isWorking)
        assertFalse(WorkHourStatus.RED_OFF_HOURS.isAvailable)
        assertTrue(
            WorkHourStatus.GREEN_ALL_WORKING.rank < WorkHourStatus.AMBER_STRETCH_HOURS.rank &&
                WorkHourStatus.AMBER_STRETCH_HOURS.rank < WorkHourStatus.RED_OFF_HOURS.rank,
        )
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, WorkHourStatus.fromWire("green_all_working"))
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, WorkHourStatus.fromWire("AMBER_STRETCH_HOURS"))
        assertEquals(WorkHourStatus.RED_OFF_HOURS, WorkHourStatus.fromWire("Red_Off_Hours"))
        assertNull(WorkHourStatus.fromWire("purple"))
        assertNull(WorkHourStatus.fromWire(null))
    }

    // -----------------------------------------------------------------------
    // Formatting helpers
    // -----------------------------------------------------------------------

    @Test
    fun formatLocalTime12h_midnightNoonAndAfternoon() {
        assertEquals("12:00 AM", formatLocalTime12h(0, 0))
        assertEquals("12:05 AM", formatLocalTime12h(0, 5))
        assertEquals("11:59 AM", formatLocalTime12h(11, 59))
        assertEquals("12:00 PM", formatLocalTime12h(12, 0))
        assertEquals("12:30 PM", formatLocalTime12h(12, 30))
        assertEquals("3:30 PM", formatLocalTime12h(15, 30))
        assertEquals("11:05 PM", formatLocalTime12h(23, 5))
        assertEquals("12:00 AM", formatLocalTime12h(24, 0))
    }

    @Test
    fun formatLocalTime24h_andMinuteOfDayFormatting() {
        assertEquals("00:00", formatLocalTime24h(0, 0))
        assertEquals("09:05", formatLocalTime24h(9, 5))
        assertEquals("15:30", formatLocalTime24h(15, 30))
        assertEquals("23:59", formatLocalTime24h(23, 59))
        assertEquals("00:00", formatMinuteOfDayUtc(0))
        assertEquals("17:00", formatMinuteOfDayUtc(17 * 60))
        assertEquals("24:00", formatMinuteOfDayUtc(24 * 60))
        assertEquals("00:00", formatMinuteOfDayUtc(-30))
    }

    @Test
    fun formatUtcOffset_positiveNegativeAndHalfHour() {
        assertEquals("UTC+00:00", formatUtcOffset(0))
        assertEquals("UTC+09:00", formatUtcOffset(540))
        assertEquals("UTC+05:30", formatUtcOffset(330))
        assertEquals("UTC-05:00", formatUtcOffset(-300))
        assertEquals("UTC-08:00", formatUtcOffset(-480))
        assertEquals("UTC-03:30", formatUtcOffset(-210))
    }

    @Test
    fun formatDayRolloverBadge_formatsSignAndDay() {
        assertEquals("", formatDayRolloverBadge(0))
        assertEquals("+1d", formatDayRolloverBadge(1))
        assertEquals("+2d", formatDayRolloverBadge(2))
        assertEquals("-1d", formatDayRolloverBadge(-1))
        assertEquals("-2d", formatDayRolloverBadge(-2))
    }

    // -----------------------------------------------------------------------
    // Snapshot / DST behavior
    // -----------------------------------------------------------------------

    @Test
    fun snapshot_tokyoAtSummerInstant_matchesVoiceExampleLocaleValues() {
        val austin = hub("austin")
        val tokyo = hub("tokyo")
        val snapshot = buildCityClockSnapshot(tokyo, Instant.ofEpochMilli(summerMillis), austin)
        assertEquals("Tokyo", snapshot.label)
        assertEquals("2026-07-14", snapshot.localDateIso)
        assertEquals("Tuesday", snapshot.dayOfWeek)
        assertEquals(15, snapshot.localHour)
        assertEquals(30, snapshot.localMinute)
        assertEquals("3:30 PM", snapshot.formattedTime12h)
        assertEquals("15:30", snapshot.formattedTime24h)
        assertEquals(540, snapshot.utcOffsetMinutes)
        assertEquals("UTC+09:00", snapshot.utcOffsetLabel)
        assertEquals(0, snapshot.dayRollover)
        assertEquals("", snapshot.dayRolloverBadge)
        assertEquals(SolarPhase.DAY, snapshot.solarPhase)
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, snapshot.workStatus)
        assertEquals(840, snapshot.offsetDeltaMinutesVsReference)
        assertFalse(snapshot.isReference)
        assertTrue(snapshot.isPinnedToHud)
    }

    @Test
    fun snapshot_austinAtSummerInstant_isReferenceNightOffHours() {
        val austin = hub("austin")
        val snapshot = buildCityClockSnapshot(austin, Instant.ofEpochMilli(summerMillis), austin)
        assertEquals(1, snapshot.localHour)
        assertEquals(30, snapshot.localMinute)
        assertEquals("1:30 AM", snapshot.formattedTime12h)
        assertEquals("Tuesday", snapshot.dayOfWeek)
        assertEquals(-300, snapshot.utcOffsetMinutes)
        assertEquals("UTC-05:00", snapshot.utcOffsetLabel)
        assertEquals(SolarPhase.NIGHT, snapshot.solarPhase)
        assertEquals(WorkHourStatus.RED_OFF_HOURS, snapshot.workStatus)
        assertEquals(0, snapshot.offsetDeltaMinutesVsReference)
        assertTrue(snapshot.isReference)
    }

    @Test
    fun snapshot_bengaluru_halfHourOffsetAndNoDst() {
        val austin = hub("austin")
        val bengaluru = hub("bengaluru")
        val summer = buildCityClockSnapshot(bengaluru, Instant.ofEpochMilli(summerMillis), austin)
        assertEquals("12:00 PM", summer.formattedTime12h)
        assertEquals("12:00", summer.formattedTime24h)
        assertEquals(330, summer.utcOffsetMinutes)
        assertEquals("UTC+05:30", summer.utcOffsetLabel)
        assertEquals(SolarPhase.DAY, summer.solarPhase)
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, summer.workStatus)
        assertEquals(630, summer.offsetDeltaMinutesVsReference)

        val winterInstant = Instant.parse("2026-01-15T17:00:00Z")
        val winter = buildCityClockSnapshot(bengaluru, winterInstant, austin)
        assertEquals(330, winter.utcOffsetMinutes)
        assertEquals("22:30", winter.formattedTime24h)
        assertEquals("10:30 PM", winter.formattedTime12h)
        assertEquals(SolarPhase.NIGHT, winter.solarPhase)
    }

    @Test
    fun snapshot_sanFrancisco_summerEveningPreviousDayRolloverBadge() {
        val snapshot = buildCityClockSnapshot(
            hub("san_francisco"),
            Instant.ofEpochMilli(summerMillis),
            hub("austin"),
        )
        assertEquals("2026-07-13", snapshot.localDateIso)
        assertEquals("Monday", snapshot.dayOfWeek)
        assertEquals(23, snapshot.localHour)
        assertEquals(30, snapshot.localMinute)
        assertEquals("11:30 PM", snapshot.formattedTime12h)
        assertEquals(-420, snapshot.utcOffsetMinutes)
        assertEquals("UTC-07:00", snapshot.utcOffsetLabel)
        assertEquals(-1, snapshot.dayRollover)
        assertEquals("-1d", snapshot.dayRolloverBadge)
        assertEquals(SolarPhase.NIGHT, snapshot.solarPhase)
        assertEquals(WorkHourStatus.RED_OFF_HOURS, snapshot.workStatus)
        assertEquals(-120, snapshot.offsetDeltaMinutesVsReference)
    }

    @Test
    fun snapshot_dayRolloverPositiveAndNegativeBadges() {
        val instant = Instant.parse("2026-07-14T02:00:00Z")
        val sf = buildCityClockSnapshot(hub("san_francisco"), instant, hub("tokyo"))
        assertEquals("2026-07-13", sf.localDateIso)
        assertEquals(-1, sf.dayRollover)
        assertEquals("-1d", sf.dayRolloverBadge)

        val tokyo = buildCityClockSnapshot(hub("tokyo"), instant, hub("san_francisco"))
        assertEquals("2026-07-14", tokyo.localDateIso)
        assertEquals(1, tokyo.dayRollover)
        assertEquals("+1d", tokyo.dayRolloverBadge)

        val sfRelativeToAustin = buildCityClockSnapshot(
            hub("san_francisco"),
            Instant.parse("2026-07-14T06:30:00Z"),
            hub("austin"),
        )
        assertEquals("-1d", sfRelativeToAustin.dayRolloverBadge)
    }

    @Test
    fun snapshot_winterOffsetsMatchStandardTime() {
        val instant = Instant.parse("2026-01-15T17:00:00Z")
        val austin = hub("austin")
        assertEquals(-480, buildCityClockSnapshot(hub("san_francisco"), instant, austin).utcOffsetMinutes)
        assertEquals(-360, buildCityClockSnapshot(austin, instant, austin).utcOffsetMinutes)
        assertEquals(-300, buildCityClockSnapshot(hub("new_york"), instant, austin).utcOffsetMinutes)
        assertEquals(0, buildCityClockSnapshot(hub("london"), instant, austin).utcOffsetMinutes)
        assertEquals(60, buildCityClockSnapshot(hub("berlin"), instant, austin).utcOffsetMinutes)
        assertEquals(60, buildCityClockSnapshot(hub("zurich"), instant, austin).utcOffsetMinutes)
        assertEquals(240, buildCityClockSnapshot(hub("dubai"), instant, austin).utcOffsetMinutes)
        assertEquals(540, buildCityClockSnapshot(hub("tokyo"), instant, austin).utcOffsetMinutes)
        assertEquals(540, buildCityClockSnapshot(hub("seoul"), instant, austin).utcOffsetMinutes)
        assertEquals(660, buildCityClockSnapshot(hub("sydney"), instant, austin).utcOffsetMinutes)
        // Austin CST (-6) vs Tokyo JST (+9) = 15 hours ahead in winter.
        val tokyo = buildCityClockSnapshot(hub("tokyo"), instant, austin)
        assertEquals(900, tokyo.offsetDeltaMinutesVsReference)
        assertEquals(1, tokyo.dayRollover)
        assertEquals("+1d", tokyo.dayRolloverBadge)
        assertEquals("02:00", tokyo.formattedTime24h)
    }

    @Test
    fun snapshot_dstSpringForward_skipsMissingHour() {
        val ny = hub("new_york")
        val before = buildCityClockSnapshot(ny, Instant.parse("2026-03-08T06:30:00Z"))
        val after = buildCityClockSnapshot(ny, Instant.parse("2026-03-08T07:00:00Z"))
        assertEquals(1, before.localHour)
        assertEquals(30, before.localMinute)
        assertEquals(-300, before.utcOffsetMinutes)
        assertEquals(3, after.localHour)
        assertEquals(0, after.localMinute)
        assertEquals(-240, after.utcOffsetMinutes)
        assertEquals("03:00", after.formattedTime24h)
    }

    @Test
    fun snapshot_dstFallBack_repeatsHourWithDifferentOffsets() {
        val ny = hub("new_york")
        val first = buildCityClockSnapshot(ny, Instant.parse("2026-11-01T05:30:00Z"))
        val second = buildCityClockSnapshot(ny, Instant.parse("2026-11-01T06:30:00Z"))
        assertEquals(1, first.localHour)
        assertEquals(30, first.localMinute)
        assertEquals(1, second.localHour)
        assertEquals(30, second.localMinute)
        assertEquals(-240, first.utcOffsetMinutes)
        assertEquals(-300, second.utcOffsetMinutes)
        assertTrue(first.utcOffsetMinutes != second.utcOffsetMinutes)
        assertTrue(second.epochMillis > first.epochMillis)
    }

    @Test
    fun snapshot_sydneyAndLondon_observeOppositeDstSeasons() {
        val january = Instant.parse("2026-01-15T17:00:00Z")
        val july = Instant.parse("2026-07-15T17:00:00Z")
        val londonJan = buildCityClockSnapshot(hub("london"), january)
        val londonJul = buildCityClockSnapshot(hub("london"), july)
        assertEquals(0, londonJan.utcOffsetMinutes)
        assertEquals("17:00", londonJan.formattedTime24h)
        assertEquals(60, londonJul.utcOffsetMinutes)
        assertEquals("18:00", londonJul.formattedTime24h)

        val sydneyJan = buildCityClockSnapshot(hub("sydney"), january)
        val sydneyJul = buildCityClockSnapshot(hub("sydney"), july)
        assertEquals(660, sydneyJan.utcOffsetMinutes)
        assertEquals("2026-01-16", sydneyJan.localDateIso)
        assertEquals("04:00", sydneyJan.formattedTime24h)
        assertEquals(600, sydneyJul.utcOffsetMinutes)
        assertEquals("2026-07-16", sydneyJul.localDateIso)
        assertEquals("03:00", sydneyJul.formattedTime24h)
    }

    // -----------------------------------------------------------------------
    // 24-hour overlap solver
    // -----------------------------------------------------------------------

    @Test
    fun evaluateDaySlots_returns48HalfHourSlotsCovering24Hours() {
        val date = LocalDate.of(2026, 1, 15)
        val slots = evaluateDaySlots(defaultTeam(), date, hub("austin"))
        assertEquals(48, slots.size)
        assertEquals(Instant.parse("2026-01-15T00:00:00Z").toEpochMilli(), slots.first().startEpochMillis)
        assertEquals(Instant.parse("2026-01-16T00:00:00Z").toEpochMilli(), slots.last().endEpochMillis)
        assertEquals(0, slots.first().utcMinuteOfDay)
        assertEquals(1410, slots.last().utcMinuteOfDay)
        for (index in slots.indices) {
            val slot = slots[index]
            assertEquals(index, slot.slotIndex)
            assertEquals(index * 30, slot.utcMinuteOfDay)
            assertEquals(1_800_000L, slot.endEpochMillis - slot.startEpochMillis)
            if (index > 0) {
                assertEquals(1_800_000L, slot.startEpochMillis - slots[index - 1].startEpochMillis)
            }
        }
    }

    @Test
    fun evaluateDaySlots_emptyTeamReturnsEmptyList() {
        assertTrue(evaluateDaySlots(emptyList(), LocalDate.of(2026, 1, 15)).isEmpty())
        assertTrue(findGoldenOverlapWindows(emptyList(), LocalDate.of(2026, 1, 15)).isEmpty())
    }

    @Test
    fun findGoldenOverlapWindows_defaultTeamWinter_returnsRankedWindows() {
        val windows = findGoldenOverlapWindows(
            defaultTeam(),
            LocalDate.of(2026, 1, 15),
            hub("austin"),
        )
        assertEquals(3, windows.size)
        val green = windows.first()
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, green.tier)
        assertEquals(17 * 60, green.startUtcMinuteOfDay)
        assertEquals(18 * 60, green.endUtcMinuteOfDay)
        assertEquals(60, green.durationMinutes)
        assertEquals(2, green.slotCount)
        assertEquals(4, green.workingCount)
        assertEquals(0, green.stretchCount)
        assertEquals(0, green.offCount)
        assertEquals(4, green.totalCities)
        assertEquals(100, green.score)
        assertEquals(4, green.cityTimes.size)
        assertEquals(Instant.parse("2026-01-15T17:00:00Z").toEpochMilli(), green.startEpochMillis)
        assertEquals(Instant.parse("2026-01-15T18:00:00Z").toEpochMilli(), green.endEpochMillis)
        assertTrue(green.summaryLabel.contains("17:00-18:00"))
        assertTrue(green.summaryLabel.contains("4/4 working"))

        val afterLondon = windows[1]
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, afterLondon.tier)
        assertEquals(18 * 60, afterLondon.startUtcMinuteOfDay)
        assertEquals(20 * 60, afterLondon.endUtcMinuteOfDay)
        assertEquals(120, afterLondon.durationMinutes)
        assertEquals(4, afterLondon.slotCount)
        assertEquals(3, afterLondon.workingCount)
        assertEquals(1, afterLondon.stretchCount)
        assertEquals(0, afterLondon.offCount)
        assertEquals(88, afterLondon.score)

        val beforeLondon = windows[2]
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, beforeLondon.tier)
        assertEquals(15 * 60 + 30, beforeLondon.startUtcMinuteOfDay)
        assertEquals(17 * 60, beforeLondon.endUtcMinuteOfDay)
        assertEquals(90, beforeLondon.durationMinutes)
        assertEquals(3, beforeLondon.slotCount)
        assertEquals(3, beforeLondon.workingCount)
        assertEquals(1, beforeLondon.stretchCount)
    }

    @Test
    fun findGoldenOverlapWindows_includeStretchFalse_returnsOnlyGreen() {
        val windows = findGoldenOverlapWindows(
            team = defaultTeam(),
            date = LocalDate.of(2026, 1, 15),
            referenceCity = hub("austin"),
            includeStretch = false,
        )
        assertEquals(1, windows.size)
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, windows.first().tier)
        assertEquals(17 * 60, windows.first().startUtcMinuteOfDay)
        assertEquals(18 * 60, windows.first().endUtcMinuteOfDay)
    }

    @Test
    fun findGoldenOverlapWindows_maxResultsLimitsOutput() {
        val team = defaultTeam()
        val date = LocalDate.of(2026, 1, 15)
        val all = findGoldenOverlapWindows(team, date)
        val limited = findGoldenOverlapWindows(team, date, maxResults = 1)
        val zero = findGoldenOverlapWindows(team, date, maxResults = 0)
        val unlimited = findGoldenOverlapWindows(team, date, maxResults = -1)
        assertEquals(3, all.size)
        assertEquals(1, limited.size)
        assertEquals(all.first(), limited.first())
        assertTrue(zero.isEmpty())
        assertEquals(all, unlimited)
    }

    @Test
    fun findGoldenOverlapWindows_defaultTeamSummer_shiftsGreenWindowByDst() {
        val summer = findGoldenOverlapWindows(defaultTeam(), LocalDate.of(2026, 7, 15), hub("austin"))
        val winter = findGoldenOverlapWindows(defaultTeam(), LocalDate.of(2026, 1, 15), hub("austin"))
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, summer.first().tier)
        assertEquals(16 * 60, summer.first().startUtcMinuteOfDay)
        assertEquals(17 * 60, summer.first().endUtcMinuteOfDay)
        assertEquals(60, summer.first().durationMinutes)
        assertEquals(2, summer.first().slotCount)

        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, winter.first().tier)
        assertEquals(17 * 60, winter.first().startUtcMinuteOfDay)
        assertEquals(18 * 60, winter.first().endUtcMinuteOfDay)
        assertTrue(summer.first().startEpochMillis != winter.first().startEpochMillis)
    }

    @Test
    fun findGoldenOverlapWindows_singleUtcCity_mergesFullWorkday() {
        val city = WorldClockCity(id = "utc", label = "UTC", zoneId = "UTC")
        val windows = findGoldenOverlapWindows(listOf(city), LocalDate.of(2026, 1, 15))
        assertEquals(3, windows.size)
        val green = windows.first()
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, green.tier)
        assertEquals(9 * 60, green.startUtcMinuteOfDay)
        assertEquals(18 * 60, green.endUtcMinuteOfDay)
        assertEquals(540, green.durationMinutes)
        assertEquals(18, green.slotCount)
        assertEquals(1, green.workingCount)
        assertEquals(100, green.score)

        val afterWork = windows[1]
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, afterWork.tier)
        assertEquals(18 * 60, afterWork.startUtcMinuteOfDay)
        assertEquals(20 * 60, afterWork.endUtcMinuteOfDay)
        assertEquals(120, afterWork.durationMinutes)

        val beforeWork = windows[2]
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, beforeWork.tier)
        assertEquals(7 * 60 + 30, beforeWork.startUtcMinuteOfDay)
        assertEquals(9 * 60, beforeWork.endUtcMinuteOfDay)
        assertEquals(90, beforeWork.durationMinutes)
    }

    @Test
    fun findGoldenOverlapWindows_fallbackUsesMaxWorkingCountWhenNoCoverage() {
        val early = WorldClockCity(
            id = "early",
            label = "Early",
            zoneId = "UTC",
            workStartHour = 1,
            workEndHour = 5,
        )
        val late = WorldClockCity(
            id = "late",
            label = "Late",
            zoneId = "UTC",
            workStartHour = 13,
            workEndHour = 17,
        )
        val windows = findGoldenOverlapWindows(listOf(early, late), LocalDate.of(2026, 1, 15))
        assertEquals(2, windows.size)
        val first = windows[0]
        assertEquals(WorkHourStatus.RED_OFF_HOURS, first.tier)
        assertEquals(1 * 60, first.startUtcMinuteOfDay)
        assertEquals(5 * 60, first.endUtcMinuteOfDay)
        assertEquals(240, first.durationMinutes)
        assertEquals(1, first.workingCount)
        assertEquals(0, first.stretchCount)
        assertEquals(1, first.offCount)
        assertEquals(2, first.totalCities)
        assertEquals(50, first.score)
        assertTrue(first.summaryLabel.contains("best available"))

        val second = windows[1]
        assertEquals(WorkHourStatus.RED_OFF_HOURS, second.tier)
        assertEquals(13 * 60, second.startUtcMinuteOfDay)
        assertEquals(17 * 60, second.endUtcMinuteOfDay)
        assertEquals(240, second.durationMinutes)
        assertEquals(1, second.workingCount)
    }

    @Test
    fun findGoldenOverlapWindows_fallbackDisabledReturnsEmpty() {
        val early = WorldClockCity(
            id = "early",
            label = "Early",
            zoneId = "UTC",
            workStartHour = 1,
            workEndHour = 5,
        )
        val late = WorldClockCity(
            id = "late",
            label = "Late",
            zoneId = "UTC",
            workStartHour = 13,
            workEndHour = 17,
        )
        val windows = findGoldenOverlapWindows(
            team = listOf(early, late),
            date = LocalDate.of(2026, 1, 15),
            includeFallback = false,
        )
        assertTrue(windows.isEmpty())
    }

    @Test
    fun findGoldenOverlapWindows_referenceCityPropagatesDayRolloverBadges() {
        val windows = findGoldenOverlapWindows(
            team = defaultTeam() + hub("tokyo"),
            date = LocalDate.of(2026, 1, 15),
            referenceCity = hub("tokyo"),
        )
        val best = windows.first()
        assertEquals(17 * 60, best.startUtcMinuteOfDay)
        val sanFrancisco = best.cityTimes.first { city -> city.cityId == "san_francisco" }
        assertEquals("09:00", sanFrancisco.localTime24h)
        assertEquals(-1, sanFrancisco.dayRollover)
        assertEquals("-1d", sanFrancisco.dayRolloverBadge)
        val tokyo = best.cityTimes.first { city -> city.cityId == "tokyo" }
        assertEquals("02:00", tokyo.localTime24h)
        assertEquals(0, tokyo.dayRollover)
        assertEquals("", tokyo.dayRolloverBadge)
    }

    @Test
    fun findGoldenOverlapWindows_windowMetadataMatchesSlots() {
        val windows = findGoldenOverlapWindows(defaultTeam(), LocalDate.of(2026, 1, 15))
        assertTrue(windows.size >= 1)
        for (window in windows) {
            assertEquals(window.durationMinutes * 60_000L, window.endEpochMillis - window.startEpochMillis)
            assertEquals(window.slotCount * OVERLAP_SLOT_MINUTES, window.durationMinutes)
            assertEquals(window.startUtcMinuteOfDay + window.durationMinutes, window.endUtcMinuteOfDay)
            assertEquals(window.totalCities, window.cityTimes.size)
            assertEquals(
                window.workingCount + window.stretchCount + window.offCount,
                window.totalCities,
            )
            assertTrue(window.score in 0..100)
            assertTrue(window.summaryLabel.isNotBlank())
        }
    }

    @Test
    fun overlapSlot_hasThirtyMinuteGranularityAroundGoldenWindow() {
        val slots = evaluateDaySlots(defaultTeam(), LocalDate.of(2026, 7, 15))
        val byMinute = slots.associateBy { slot -> slot.utcMinuteOfDay }
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, byMinute.getValue(16 * 60).tier)
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, byMinute.getValue(16 * 60 + 30).tier)
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, byMinute.getValue(15 * 60 + 30).tier)
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, byMinute.getValue(17 * 60).tier)
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, byMinute.getValue(17 * 60 + 30).tier)
        assertEquals(WorkHourStatus.RED_OFF_HOURS, byMinute.getValue(19 * 60).tier)
    }

    @Test
    fun overlapSlot_tierClassificationAndCountsForDefaultTeam() {
        val slots = evaluateDaySlots(defaultTeam(), LocalDate.of(2026, 1, 15))
        val byMinute = slots.associateBy { slot -> slot.utcMinuteOfDay }

        val redBefore = byMinute.getValue(15 * 60)
        assertEquals(WorkHourStatus.RED_OFF_HOURS, redBefore.tier)
        assertEquals(3, redBefore.workingCount)
        assertEquals(0, redBefore.stretchCount)
        assertEquals(1, redBefore.offCount)
        assertEquals(4, redBefore.totalCities)
        assertEquals(75, redBefore.score)
        val sanFranciscoEarly = redBefore.cities.first { city -> city.cityId == "san_francisco" }
        assertEquals("07:00", sanFranciscoEarly.localTime24h)
        assertEquals(WorkHourStatus.RED_OFF_HOURS, sanFranciscoEarly.workStatus)

        val amber = byMinute.getValue(15 * 60 + 30)
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, amber.tier)
        assertEquals(3, amber.workingCount)
        assertEquals(1, amber.stretchCount)
        assertEquals(0, amber.offCount)
        assertEquals(88, amber.score)
        val sanFranciscoStretch = amber.cities.first { city -> city.cityId == "san_francisco" }
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, sanFranciscoStretch.workStatus)

        val green = byMinute.getValue(17 * 60)
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, green.tier)
        assertEquals(4, green.workingCount)
        assertEquals(0, green.stretchCount)
        assertEquals(0, green.offCount)
        assertEquals(100, green.score)
        assertTrue(green.cities.all { city -> city.workStatus == WorkHourStatus.GREEN_ALL_WORKING })

        val londonStretch = byMinute.getValue(18 * 60)
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, londonStretch.tier)
        assertEquals(3, londonStretch.workingCount)
        assertEquals(1, londonStretch.stretchCount)
        val london = londonStretch.cities.first { city -> city.cityId == "london" }
        assertEquals("18:00", london.localTime24h)
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, london.workStatus)
    }

    @Test
    fun overlapSolver_slotEpochMillisAlignWithTargetDate() {
        val slots = evaluateDaySlots(
            team = listOf(hub("tokyo")),
            date = LocalDate.of(2026, 7, 15),
            referenceCity = hub("tokyo"),
        )
        val nineJst = slots.first { slot -> slot.utcMinuteOfDay == 0 }
        assertEquals(Instant.parse("2026-07-15T00:00:00Z").toEpochMilli(), nineJst.startEpochMillis)
        assertEquals("09:00", nineJst.cities.first().localTime24h)
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, nineJst.cities.first().workStatus)
        val closeJst = slots.first { slot -> slot.utcMinuteOfDay == 9 * 60 }
        assertEquals("18:00", closeJst.cities.first().localTime24h)
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, closeJst.tier)
    }

    // -----------------------------------------------------------------------
    // Engine state, scrubber, planner, voice
    // -----------------------------------------------------------------------

    @Test
    fun engine_initialStateExposesSnapshotsPinnedAndOverlapWindows() {
        val engine = WorldClockPlannerEngine(clock = { winterMillis })
        val state = engine.state.value
        assertEquals(winterMillis, state.baseEpochMillis)
        assertEquals(0, state.scrubOffsetMinutes)
        assertEquals(winterMillis, state.effectiveEpochMillis)
        assertEquals("2026-01-15", state.planningDateIso)
        assertEquals(LocalDate.of(2026, 1, 15), state.planningDate)
        assertEquals(12, state.clockSnapshots.size)
        assertEquals(4, state.pinnedClocks.size)
        assertEquals(
            listOf("san_francisco", "austin", "london", "tokyo"),
            state.pinnedClocks.map { snapshot -> snapshot.cityId },
        )
        assertEquals(
            listOf("san_francisco", "austin", "new_york", "london"),
            state.teamCityIds,
        )
        assertEquals(4, state.teamCities.size)
        assertEquals("austin", state.referenceCityId)
        assertEquals("Austin", state.referenceCity?.label)
        val best = state.bestOverlapWindow
        assertNotNull(best)
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, best!!.tier)
        assertEquals(17 * 60, best.startUtcMinuteOfDay)
        assertEquals(18 * 60, best.endUtcMinuteOfDay)
        assertEquals(3, state.overlapWindows.size)
        assertTrue(state.isPinned("tokyo"))
        assertFalse(state.isPinned("berlin"))
        assertNotNull(state.snapshot("tokyo"))
        assertNull(state.snapshot("atlantis"))
    }

    @Test
    fun engine_initialVoiceAnswerTargetsFirstPinnedCity() {
        val engine = WorldClockPlannerEngine(clock = { winterMillis })
        val state = engine.state.value
        assertEquals(
            "In San Francisco it's 9:00 AM Thursday, 2 hours behind Austin.",
            state.voiceAnswer,
        )
        assertEquals(state.voiceAnswer, engine.voiceAnswerForPinnedCity())
    }

    @Test
    fun engine_scrubByMinutes_shiftsSnapshotsWithoutMovingBaseOrPlanningDate() {
        val engine = WorldClockPlannerEngine(clock = { summerMillis })
        val before = engine.state.value
        assertEquals("11:30 PM", before.snapshot("san_francisco")!!.formattedTime12h)
        assertEquals("3:30 PM", before.snapshot("tokyo")!!.formattedTime12h)
        val windowsBefore = before.overlapWindows

        val after = engine.scrubByMinutes(90)
        assertEquals(90, after.scrubOffsetMinutes)
        assertEquals(summerMillis, after.baseEpochMillis)
        assertEquals(summerMillis + 90 * 60_000L, after.effectiveEpochMillis)
        assertEquals("1:00 AM", after.snapshot("san_francisco")!!.formattedTime12h)
        assertEquals("5:00 PM", after.snapshot("tokyo")!!.formattedTime12h)
        assertEquals("2026-07-14", after.planningDateIso)
        assertEquals(windowsBefore, after.overlapWindows)
        assertEquals(
            "In San Francisco it's 1:00 AM Tuesday, 2 hours behind Austin.",
            after.voiceAnswer,
        )
        assertTrue(after.snapshot("san_francisco")!!.dayRollover == 0)
    }

    @Test
    fun engine_scrubByHours_forwardAndBackwardMovesDayRollover() {
        val engine = WorldClockPlannerEngine(clock = { summerMillis })
        assertEquals("", engine.state.value.snapshot("tokyo")!!.dayRolloverBadge)
        assertEquals("-1d", engine.state.value.snapshot("san_francisco")!!.dayRolloverBadge)

        val back = engine.scrubByHours(-5)
        assertEquals(-300, back.scrubOffsetMinutes)
        assertEquals("+1d", back.snapshot("tokyo")!!.dayRolloverBadge)
        assertEquals("10:30 AM", back.snapshot("tokyo")!!.formattedTime12h)
        assertEquals("8:30 PM", back.snapshot("austin")!!.formattedTime12h)
        assertEquals("Monday", back.snapshot("austin")!!.dayOfWeek)

        val forward = engine.scrubByHours(5)
        assertEquals(0, forward.scrubOffsetMinutes)
        assertEquals("", forward.snapshot("tokyo")!!.dayRolloverBadge)
        assertEquals("3:30 PM", forward.snapshot("tokyo")!!.formattedTime12h)
    }

    @Test
    fun engine_scrubClampsToSevenDayRangeAndReset() {
        val engine = WorldClockPlannerEngine(clock = { winterMillis })
        val maxForward = engine.scrubByHours(500)
        assertEquals(MAX_SCRUB_OFFSET_MINUTES, maxForward.scrubOffsetMinutes)
        assertEquals(
            winterMillis + MAX_SCRUB_OFFSET_MINUTES.toLong() * 60_000L,
            maxForward.effectiveEpochMillis,
        )
        val maxBackward = engine.scrubByHours(-500)
        assertEquals(-MAX_SCRUB_OFFSET_MINUTES, maxBackward.scrubOffsetMinutes)
        val clampedDirect = engine.setScrubOffsetMinutes(999_999)
        assertEquals(MAX_SCRUB_OFFSET_MINUTES, clampedDirect.scrubOffsetMinutes)
        val reset = engine.resetScrub()
        assertEquals(0, reset.scrubOffsetMinutes)
        assertEquals(winterMillis, reset.effectiveEpochMillis)
    }

    @Test
    fun engine_voiceAnswerFor_tokyoMatchesExactNeuTtsSample() {
        val engine = WorldClockPlannerEngine(clock = { summerMillis })
        val expected = "In Tokyo it's 3:30 PM Tuesday, 14 hours ahead of Austin."
        assertEquals(expected, engine.voiceAnswerFor("tokyo"))
        assertEquals(expected, engine.neuTtsVoiceAnswer("tokyo"))

        engine.scrubByMinutes(-300)
        assertEquals(
            "In Tokyo it's 10:30 AM Tuesday, 14 hours ahead of Austin.",
            engine.voiceAnswerFor("tokyo"),
        )
    }

    @Test
    fun engine_voiceAnswerFor_behindAndSameTimeRelations() {
        val engine = WorldClockPlannerEngine(clock = { summerMillis })
        assertEquals(
            "In Austin it's 1:30 AM Tuesday, 14 hours behind Tokyo.",
            engine.voiceAnswerFor("austin", "tokyo"),
        )
        assertEquals(
            "In Tokyo it's 3:30 PM Tuesday, the same time as Seoul.",
            engine.voiceAnswerFor("tokyo", "seoul"),
        )
    }

    @Test
    fun engine_voiceAnswerFor_halfHourAndSingularHourRelations() {
        val engine = WorldClockPlannerEngine(clock = { summerMillis })
        assertEquals(
            "In Bengaluru it's 12:00 PM Tuesday, 10 hours 30 minutes ahead of Austin.",
            engine.voiceAnswerFor("bengaluru"),
        )
        assertEquals(
            "In Berlin it's 8:30 AM Tuesday, 1 hour ahead of London.",
            engine.voiceAnswerFor("berlin", "london"),
        )
    }

    @Test
    fun engine_voiceAnswerFor_unknownCityReturnsFriendlyMessage() {
        val engine = WorldClockPlannerEngine(clock = { summerMillis })
        val answer = engine.voiceAnswerFor("atlantis")
        assertTrue(answer.contains("couldn't find"))
        assertTrue(answer.contains("atlantis"))
    }

    @Test
    fun engine_voiceAnswerFor_invalidReferenceFallsBackToConfiguredReference() {
        val engine = WorldClockPlannerEngine(clock = { summerMillis })
        assertEquals(
            "In Tokyo it's 3:30 PM Tuesday, 14 hours ahead of Austin.",
            engine.voiceAnswerFor("tokyo", "atlantis"),
        )
    }

    @Test
    fun engine_setPlanningDate_updatesOverlapWindows() {
        val engine = WorldClockPlannerEngine(clock = { summerMillis })
        assertEquals("2026-07-14", engine.state.value.planningDateIso)
        assertEquals(16 * 60, engine.state.value.bestOverlapWindow!!.startUtcMinuteOfDay)

        val changed = engine.setPlanningDate(LocalDate.of(2026, 1, 15))
        assertEquals("2026-01-15", changed.planningDateIso)
        assertEquals(17 * 60, changed.bestOverlapWindow!!.startUtcMinuteOfDay)
        assertEquals(LocalDate.of(2026, 1, 15), changed.planningDate)
    }

    @Test
    fun engine_setPlanningDateIso_validatesInput() {
        val engine = WorldClockPlannerEngine(clock = { summerMillis })
        assertFalse(engine.setPlanningDateIso("not-a-date"))
        assertEquals("2026-07-14", engine.state.value.planningDateIso)
        assertTrue(engine.setPlanningDateIso("2026-01-15"))
        assertEquals("2026-01-15", engine.state.value.planningDateIso)
        assertTrue(engine.setPlanningDateIso(" 2026-07-15 "))
        assertEquals("2026-07-15", engine.state.value.planningDateIso)
    }

    @Test
    fun engine_clearManualPlanningDate_tracksBaseClockDate() {
        val engine = WorldClockPlannerEngine(clock = { summerMillis })
        engine.setPlanningDate(LocalDate.of(2026, 1, 15))
        assertEquals("2026-01-15", engine.state.value.planningDateIso)
        val cleared = engine.clearManualPlanningDate()
        assertEquals("2026-07-14", cleared.planningDateIso)
    }

    @Test
    fun engine_changeReferenceCity_updatesSnapshotsAndVoice() {
        val engine = WorldClockPlannerEngine(clock = { summerMillis })
        assertTrue(engine.setReferenceCity("tokyo"))
        val state = engine.state.value
        assertEquals("tokyo", state.referenceCityId)
        val tokyo = state.snapshot("tokyo")!!
        assertTrue(tokyo.isReference)
        val sanFrancisco = state.snapshot("san_francisco")!!
        assertEquals(-1, sanFrancisco.dayRollover)
        assertEquals("-1d", sanFrancisco.dayRolloverBadge)
        assertFalse(sanFrancisco.isReference)
        assertEquals(-960, sanFrancisco.offsetDeltaMinutesVsReference)
        assertEquals(
            "In San Francisco it's 11:30 PM Monday, 16 hours behind Tokyo.",
            engine.voiceAnswerFor("san_francisco"),
        )
        assertFalse(engine.setReferenceCity("atlantis"))
        assertEquals("tokyo", engine.state.value.referenceCityId)
    }

    @Test
    fun engine_togglePinnedToHud_updatesPinnedClocks() {
        val engine = WorldClockPlannerEngine(clock = { winterMillis })
        assertEquals(4, engine.state.value.pinnedClocks.size)
        assertTrue(engine.togglePinnedToHud("tokyo"))
        assertFalse(engine.state.value.isPinned("tokyo"))
        assertEquals(3, engine.state.value.pinnedClocks.size)
        assertFalse(engine.state.value.snapshot("tokyo")!!.isPinnedToHud)

        assertTrue(engine.togglePinned("tokyo"))
        assertTrue(engine.state.value.isPinned("tokyo"))
        assertEquals(4, engine.state.value.pinnedClocks.size)

        assertTrue(engine.setPinnedToHud("berlin", true))
        assertTrue(engine.findCity("berlin")!!.pinnedToHud)
        assertEquals(5, engine.state.value.pinnedClocks.size)
        assertFalse(engine.setPinnedToHud("atlantis", true))
        assertFalse(engine.togglePinnedToHud("atlantis"))
    }

    @Test
    fun engine_teamMembershipMutations_updateOverlapWindows() {
        val engine = WorldClockPlannerEngine(clock = { winterMillis })
        assertEquals(4, engine.state.value.teamCityIds.size)
        assertEquals(17 * 60, engine.state.value.bestOverlapWindow!!.startUtcMinuteOfDay)

        assertTrue(engine.addTeamCity("tokyo"))
        assertEquals(5, engine.state.value.teamCityIds.size)
        assertTrue("tokyo" in engine.state.value.teamCityIds)
        assertFalse(engine.addTeamCity("tokyo"))
        assertFalse(engine.addTeamCity("atlantis"))
        assertNotNull(engine.state.value.bestOverlapWindow)
        val fiveCityWindow = engine.state.value.bestOverlapWindow!!
        assertEquals(5, fiveCityWindow.totalCities)
        assertEquals(4, fiveCityWindow.workingCount)
        assertEquals(WorkHourStatus.RED_OFF_HOURS, fiveCityWindow.tier)

        assertTrue(engine.removeTeamCity("tokyo"))
        assertEquals(4, engine.state.value.teamCityIds.size)
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, engine.state.value.bestOverlapWindow!!.tier)

        assertTrue(engine.setTeamCities(listOf("san_francisco", "tokyo")))
        val green = engine.state.value.bestOverlapWindow!!
        assertEquals(WorkHourStatus.GREEN_ALL_WORKING, green.tier)
        assertEquals(0, green.startUtcMinuteOfDay)
        assertEquals(120, green.durationMinutes)
        assertEquals(2, green.totalCities)

        assertFalse(engine.removeTeamCity("berlin"))
        assertEquals(listOf("san_francisco", "tokyo"), engine.state.value.teamCityIds)
    }

    @Test
    fun engine_setTeamCities_rejectsEmptyOrUnknownOnlyInput() {
        val engine = WorldClockPlannerEngine(clock = { winterMillis })
        val before = engine.state.value.teamCityIds
        assertFalse(engine.setTeamCities(emptyList()))
        assertFalse(engine.setTeamCities(listOf("atlantis", "nowhere")))
        assertEquals(before, engine.state.value.teamCityIds)
        assertTrue(engine.setTeamCities(listOf("london", "london", "atlantis")))
        assertEquals(listOf("london"), engine.state.value.teamCityIds)
        assertFalse(engine.removeTeamCity("london"))
        assertEquals(listOf("london"), engine.state.value.teamCityIds)
    }

    @Test
    fun engine_addUpdateRemoveCustomCity_managesCatalog() {
        val engine = WorldClockPlannerEngine(clock = { winterMillis })
        val custom = WorldClockCity(
            id = "reykjavik",
            label = "Reykjavik",
            zoneId = "Atlantic/Reykjavik",
            workStartHour = 10,
            workEndHour = 17,
            pinnedToHud = false,
        )
        assertTrue(engine.addCity(custom))
        assertEquals(13, engine.state.value.cities.size)
        val snapshot = engine.snapshotFor("reykjavik")
        assertNotNull(snapshot)
        assertEquals("Reykjavik", snapshot!!.label)
        assertEquals("UTC+00:00", snapshot.utcOffsetLabel)
        assertEquals("17:00", snapshot.formattedTime24h)
        assertFalse(snapshot.isPinnedToHud)

        assertFalse(engine.addCity(custom))
        assertFalse(
            engine.addCity(
                WorldClockCity(id = "bad", label = "Bad", zoneId = "Mars/Olympus"),
            ),
        )
        assertTrue(engine.updateCity(custom.copy(label = "Reykjavik HQ", workStartHour = 8)))
        val updated = engine.snapshotFor("reykjavik")
        assertEquals("Reykjavik HQ", updated!!.label)
        assertEquals(WorkHourStatus.AMBER_STRETCH_HOURS, updated.workStatus)
        assertFalse(
            engine.updateCity(
                WorldClockCity(id = "missing", label = "Missing", zoneId = "UTC"),
            ),
        )
        assertFalse(
            engine.updateCity(
                WorldClockCity(id = "reykjavik", label = "Broken", zoneId = "Mars/Olympus"),
            ),
        )
        assertTrue(engine.removeCity("reykjavik"))
        assertNull(engine.findCity("reykjavik"))
        assertFalse(engine.removeCity("reykjavik"))
    }

    @Test
    fun engine_removeCity_cleansTeamAndFallsBackReference() {
        val engine = WorldClockPlannerEngine(clock = { winterMillis })
        assertTrue(engine.setTeamCities(listOf("san_francisco", "tokyo")))
        assertTrue(engine.removeCity("tokyo"))
        assertEquals(listOf("san_francisco"), engine.state.value.teamCityIds)
        assertTrue(engine.setReferenceCity("london"))
        assertTrue(engine.removeCity("london"))
        assertEquals("san_francisco", engine.state.value.referenceCityId)
        assertTrue(engine.state.value.snapshot("san_francisco")!!.isReference)
    }

    @Test
    fun engine_removeCity_doesNotAllowEmptyCatalog() {
        val single = WorldClockCity(id = "utc", label = "UTC", zoneId = "UTC")
        val engine = WorldClockPlannerEngine(
            clock = { winterMillis },
            initialCities = listOf(single),
            initialTeamCityIds = listOf("utc"),
            initialReferenceCityId = "utc",
        )
        assertEquals(1, engine.state.value.cities.size)
        assertEquals(listOf("utc"), engine.state.value.teamCityIds)
        assertFalse(engine.removeCity("utc"))
        assertEquals(1, engine.state.value.cities.size)
    }

    @Test
    fun engine_refresh_readsInjectedClockPreservingScrubAndManualDate() {
        var now = summerMillis
        val engine = WorldClockPlannerEngine(clock = { now })
        engine.setPlanningDate(LocalDate.of(2026, 1, 15))
        engine.scrubByMinutes(30)
        now += 3_600_000L
        val state = engine.refresh()
        assertEquals(summerMillis + 3_600_000L, state.baseEpochMillis)
        assertEquals(summerMillis + 3_600_000L + 30 * 60_000L, state.effectiveEpochMillis)
        assertEquals(30, state.scrubOffsetMinutes)
        assertEquals("2026-01-15", state.planningDateIso)
    }

    @Test
    fun engine_setBaseEpochMillis_updatesEffectiveInstantAndDefaultDate() {
        val engine = WorldClockPlannerEngine(clock = { winterMillis })
        assertEquals("2026-01-15", engine.state.value.planningDateIso)
        val summerState = engine.setBaseEpochMillis(summerMillis)
        assertEquals(summerMillis, summerState.baseEpochMillis)
        assertEquals(summerMillis, summerState.effectiveEpochMillis)
        assertEquals("2026-07-14", summerState.planningDateIso)
        assertEquals("3:30 PM", summerState.snapshot("tokyo")!!.formattedTime12h)
        assertTrue(summerState.snapshot("tokyo")!!.dayRolloverBadge.isEmpty())
    }

    @Test
    fun engine_findGoldenOverlapWindows_topLevelAndMemberAgree() {
        val engine = WorldClockPlannerEngine(clock = { winterMillis })
        val memberWindows = engine.findGoldenOverlapWindows()
        val topLevelWindows = findGoldenOverlapWindows(
            defaultTeam(),
            LocalDate.of(2026, 1, 15),
            engine.state.value.referenceCity,
        )
        assertEquals(topLevelWindows, memberWindows)
        assertEquals(48, engine.evaluateDaySlots().size)
        assertEquals(
            memberWindows,
            engine.findGoldenOverlapWindows(
                team = defaultTeam(),
                date = LocalDate.of(2026, 1, 15),
            ),
        )
    }

    // -----------------------------------------------------------------------
    // Voice helper + serialization codec
    // -----------------------------------------------------------------------

    @Test
    fun worldClockVoice_formatDurationWords_cases() {
        assertEquals("0 minutes", WorldClockVoice.formatDurationWords(0))
        assertEquals("1 minute", WorldClockVoice.formatDurationWords(1))
        assertEquals("59 minutes", WorldClockVoice.formatDurationWords(59))
        assertEquals("1 hour", WorldClockVoice.formatDurationWords(60))
        assertEquals("1 hour 1 minute", WorldClockVoice.formatDurationWords(61))
        assertEquals("1 hour 30 minutes", WorldClockVoice.formatDurationWords(90))
        assertEquals("2 hours", WorldClockVoice.formatDurationWords(120))
        assertEquals("10 hours 30 minutes", WorldClockVoice.formatDurationWords(630))
        assertEquals("14 hours", WorldClockVoice.formatDurationWords(840))
    }

    @Test
    fun worldClockVoice_answerForNullReferenceOmitsRelation() {
        val instant = Instant.ofEpochMilli(summerMillis)
        val tokyo = buildCityClockSnapshot(hub("tokyo"), instant)
        assertEquals("In Tokyo it's 3:30 PM Tuesday.", WorldClockVoice.answerFor(tokyo, null))
        assertEquals(
            "In Tokyo it's 3:30 PM Tuesday.",
            WorldClockVoice.answerFor(tokyo, tokyo),
        )
    }

    @Test
    fun codec_stateRoundTripsThroughJson() {
        val engine = WorldClockPlannerEngine(clock = { summerMillis })
        engine.setPlanningDate(LocalDate.of(2026, 1, 15))
        val state = engine.state.value
        val encoded = WorldClockPlannerCodec.encodeState(state)
        assertTrue(encoded.contains("san_francisco"))
        val decoded = WorldClockPlannerCodec.decodeState(encoded)
        assertNotNull(decoded)
        assertEquals(state, decoded)
        assertNull(WorldClockPlannerCodec.decodeState("not-json"))
    }

    @Test
    fun codec_citiesRoundTripAndRejectInvalidJson() {
        val cities = BuiltInWorldClockCities.ALL
        val encoded = WorldClockPlannerCodec.encodeCities(cities)
        val decoded = WorldClockPlannerCodec.decodeCities(encoded)
        assertEquals(cities, decoded)
        assertNull(WorldClockPlannerCodec.decodeCities("{not valid json"))
        val custom = listOf(
            WorldClockCity(
                id = "custom",
                label = "Custom",
                zoneId = "UTC",
                workStartHour = 8,
                workEndHour = 16,
                pinnedToHud = true,
            ),
        )
        assertEquals(custom, WorldClockPlannerCodec.decodeCities(WorldClockPlannerCodec.encodeCities(custom)))
    }

    @Test
    fun codec_decodeState_ignoresUnknownKeysAndUsesDefaults() {
        val decoded = WorldClockPlannerCodec.decodeState(
            """{"unknownFutureField":42,"scrubOffsetMinutes":15}""",
        )
        assertNotNull(decoded)
        assertEquals(15, decoded!!.scrubOffsetMinutes)
        assertEquals(12, decoded.cities.size)
        assertEquals(BuiltInWorldClockCities.DEFAULT_TEAM_CITY_IDS, decoded.teamCityIds)
    }
}
