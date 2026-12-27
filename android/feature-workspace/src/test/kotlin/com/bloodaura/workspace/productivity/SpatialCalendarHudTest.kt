package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class SpatialCalendarHudTest {

    private val utc: ZoneId = ZoneOffset.UTC

    private fun at(hour: Int, minute: Int = 0, day: Int = 10): Long =
        LocalDate.of(2026, 3, day)
            .atTime(hour, minute)
            .atZone(utc)
            .toInstant()
            .toEpochMilli()

    private fun event(
        uid: String = "evt-1",
        summary: String = "Design Sync",
        start: Long = at(10),
        durationMinutes: Int = 30,
        allDay: Boolean = false,
        status: CalendarEventStatus = CalendarEventStatus.CONFIRMED,
        description: String = "",
        location: String = "",
        meetingUrl: String? = null,
    ): CalendarEvent {
        val link = meetingUrl?.let { raw -> MeetingLinkDetector.detect(raw) }
        return CalendarEvent(
            uid = uid,
            summary = summary,
            description = description,
            location = location,
            startMillis = start,
            endMillis = start + durationMinutes * 60_000L,
            allDay = allDay,
            status = status,
            meetingLink = link,
            url = link?.url ?: "",
        )
    }

    private fun ics(vararg lines: String): String = lines.joinToString("\r\n")

    private fun baseEventLines(
        uid: String = "event-uid-1",
        summary: String = "Design Sync",
        dtStart: String = "DTSTART:20260310T150000Z",
        dtEnd: String = "DTEND:20260310T160000Z",
    ): Array<String> = arrayOf(
        "BEGIN:VCALENDAR",
        "VERSION:2.0",
        "PRODID:-//Blood Aura//Spatial Calendar//EN",
        "BEGIN:VEVENT",
        "UID:$uid",
        "SUMMARY:$summary",
        dtStart,
        dtEnd,
        "END:VEVENT",
        "END:VCALENDAR",
    )

    private class HudHarness(
        startNow: Long,
        zoneId: ZoneId = ZoneOffset.UTC,
    ) {
        var now: Long = startNow
        val engine = SpatialCalendarHudEngine(
            clock = { now },
            zoneId = zoneId,
        )
    }

    // ── ICS parser: line handling & core fields ─────────────────────────────

    @Test
    fun parser_parsesCoreEventFieldsAndAttendees() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "VERSION:2.0",
            "BEGIN:VEVENT",
            "UID:design-sync-42",
            "SUMMARY:Design Sync",
            "DESCRIPTION:Review spatial HUD mocks",
            "LOCATION:Room 4B",
            "DTSTART:20260310T150000Z",
            "DTEND:20260310T160000Z",
            "STATUS:CONFIRMED",
            "ATTENDEE;CN=Alice Example;PARTSTAT=ACCEPTED:mailto:alice@example.com",
            "ATTENDEE;CN=Bob Example;PARTSTAT=TENTATIVE:mailto:bob@example.com",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val events = IcsCalendarParser(utc).parse(raw)

        assertEquals(1, events.size)
        val event = events.single()
        assertEquals("design-sync-42", event.uid)
        assertEquals("Design Sync", event.summary)
        assertEquals("Review spatial HUD mocks", event.description)
        assertEquals("Room 4B", event.location)
        assertEquals(Instant.parse("2026-03-10T15:00:00Z").toEpochMilli(), event.startMillis)
        assertEquals(Instant.parse("2026-03-10T16:00:00Z").toEpochMilli(), event.endMillis)
        assertEquals(CalendarEventStatus.CONFIRMED, event.status)
        assertFalse(event.allDay)
        assertEquals(2, event.attendees.size)
        assertEquals("alice@example.com", event.attendees[0].email)
        assertEquals("Alice Example", event.attendees[0].displayName)
        assertEquals("ACCEPTED", event.attendees[0].partStat)
        assertEquals("Bob Example", event.attendees[1].label)
    }

    @Test
    fun parser_unfoldsCrLfContinuationWithSpace() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:fold-space",
            "SUMMARY:Design",
            "  Sync",
            "DTSTART:20260310T100000Z",
            "DTEND:20260310T110000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertEquals("Design Sync", event.summary)
    }

    @Test
    fun parser_unfoldsCrLfContinuationWithTab() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:fold-tab",
            "SUMMARY:Design",
            "\t Sync",
            "DESCRIPTION:Bring the",
            "\t mockups",
            "DTSTART:20260310T100000Z",
            "DTEND:20260310T110000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertEquals("Design Sync", event.summary)
        assertEquals("Bring the mockups", event.description)
    }

    @Test
    fun parser_acceptsLfOnlyLineEndings() {
        val raw = listOf(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:lf-only",
            "SUMMARY:LF Event",
            "DTSTART:20260310T100000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        ).joinToString("\n")

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertEquals("LF Event", event.summary)
        assertEquals(at(11), event.endMillis)
    }

    @Test
    fun parser_parsesLocalFloatingTimeInDefaultZone() {
        val zone = ZoneId.of("America/Chicago")
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:floating",
            "SUMMARY:Local Standup",
            "DTSTART:20260310T090000",
            "DTEND:20260310T093000",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(zone).parse(raw).single()

        val expectedStart = LocalDateTime.of(2026, 3, 10, 9, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expectedStart, event.startMillis)
        assertFalse(event.allDay)
    }

    @Test
    fun parser_parsesTzidProperty() {
        val zone = ZoneId.of("America/New_York")
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:tzid",
            "SUMMARY:East Coast Review",
            "DTSTART;TZID=America/New_York:20260310T100000",
            "DTEND;TZID=America/New_York:20260310T110000",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        val expectedStart = LocalDateTime.of(2026, 3, 10, 10, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expectedStart, event.startMillis)
        assertEquals(60 * 60_000L, event.durationMillis)
    }

    @Test
    fun parser_parsesQuotedTzidAndQuotedParamsWithColons() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:quoted",
            "SUMMARY:Quoted Params",
            "DTSTART;TZID=\"America/New_York\":20260310T100000",
            "DTEND;TZID=\"America/New_York\":20260310T103000",
            "ATTENDEE;CN=\"Smith: Jane; Ops\":mailto:jane@example.com",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertEquals("Smith: Jane; Ops", event.attendees.single().displayName)
        assertEquals("jane@example.com", event.attendees.single().email)
        val expectedStart = LocalDateTime.of(2026, 3, 10, 10, 0)
            .atZone(ZoneId.of("America/New_York"))
            .toInstant()
            .toEpochMilli()
        assertEquals(expectedStart, event.startMillis)
    }

    @Test
    fun parser_parsesDateOnlyAllDayEventWithExclusiveEnd() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:all-day-1",
            "SUMMARY:Company Offsite",
            "DTSTART;VALUE=DATE:20260310",
            "DTEND;VALUE=DATE:20260311",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertTrue(event.allDay)
        assertEquals(at(0, day = 10), event.startMillis)
        assertEquals(at(0, day = 11), event.endMillis)
        assertTrue(event.isActiveAt(at(12)))
        assertFalse(event.isActiveAt(at(0, day = 11)))
    }

    @Test
    fun parser_recognizesDateOnlyWithoutValueParameter() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:all-day-2",
            "SUMMARY:Release Day",
            "DTSTART:20260310",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertTrue(event.allDay)
        assertEquals(at(0, day = 10), event.startMillis)
        assertEquals(at(0, day = 11), event.endMillis)
    }

    @Test
    fun parser_missingDtEndDefaultsToNextDayForAllDayAndOneHourForTimed() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:all-day-no-end",
            "SUMMARY:A",
            "DTSTART;VALUE=DATE:20260310",
            "END:VEVENT",
            "BEGIN:VEVENT",
            "UID:timed-no-end",
            "SUMMARY:B",
            "DTSTART:20260310T100000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val events = IcsCalendarParser(utc).parse(raw)

        assertEquals(2, events.size)
        assertEquals(at(0, day = 11), events[0].endMillis)
        assertEquals(at(11), events[1].endMillis)
    }

    @Test
    fun parser_usesDurationWhenDtEndMissing() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:duration",
            "SUMMARY:Workshop",
            "DTSTART:20260310T100000Z",
            "DURATION:PT1H30M",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertEquals(90 * 60_000L, event.durationMillis)
        assertEquals(at(11, 30), event.endMillis)
    }

    @Test
    fun parser_handlesStatusVariantsAndUnknown() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT", "UID:s1", "SUMMARY:A", "DTSTART:20260310T100000Z", "STATUS:TENTATIVE", "END:VEVENT",
            "BEGIN:VEVENT", "UID:s2", "SUMMARY:B", "DTSTART:20260310T110000Z", "STATUS:CANCELLED", "END:VEVENT",
            "BEGIN:VEVENT", "UID:s3", "SUMMARY:C", "DTSTART:20260310T120000Z", "STATUS:NEEDS-ACTION", "END:VEVENT",
            "BEGIN:VEVENT", "UID:s4", "SUMMARY:D", "DTSTART:20260310T130000Z", "STATUS:SOMETHING-ELSE", "END:VEVENT",
            "END:VCALENDAR",
        )

        val events = IcsCalendarParser(utc).parse(raw)

        assertEquals(
            listOf(
                CalendarEventStatus.TENTATIVE,
                CalendarEventStatus.CANCELLED,
                CalendarEventStatus.NEEDS_ACTION,
                CalendarEventStatus.UNKNOWN,
            ),
            events.map { it.status },
        )
        assertTrue(events[1].isCancelled)
        assertFalse(events[0].isCancelled)
    }

    @Test
    fun parser_unescapesTextFields() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:escaped",
            "SUMMARY:Q1\\, Q2\\; review",
            "DESCRIPTION:Line one\\nLine two\\\\tail",
            "LOCATION:Building A\\, Floor 2",
            "DTSTART:20260310T100000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertEquals("Q1, Q2; review", event.summary)
        assertEquals("Line one\nLine two\\tail", event.description)
        assertEquals("Building A, Floor 2", event.location)
    }

    @Test
    fun parser_ignoresNestedValarmProperties() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:alarm",
            "SUMMARY:Real Meeting",
            "DTSTART:20260310T100000Z",
            "DTEND:20260310T110000Z",
            "BEGIN:VALARM",
            "ACTION:DISPLAY",
            "DESCRIPTION:Reminder should not overwrite",
            "TRIGGER:-PT10M",
            "END:VALARM",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertEquals("Real Meeting", event.summary)
        assertEquals("", event.description)
        assertEquals(at(11), event.endMillis)
    }

    @Test
    fun parser_parsesMultipleVeventsAndMergesFoldedLines() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:first",
            "SUMMARY:First Event",
            "DTSTART:20260310T090000Z",
            "DTEND:20260310T093000Z",
            "END:VEVENT",
            "BEGIN:VEVENT",
            "UID:second",
            "SUMMARY:Second",
            "  Event",
            "DTSTART:20260310T100000Z",
            "DTEND:20260310T103000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val events = IcsCalendarParser(utc).parse(raw)

        assertEquals(listOf("first", "second"), events.map { it.uid })
        assertEquals("Second Event", events[1].summary)
    }

    @Test
    fun parser_generatesStableUidWhenMissing() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "SUMMARY:No UID",
            "DTSTART:20260310T100000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )
        val parser = IcsCalendarParser(utc)

        val first = parser.parse(raw).single()
        val second = parser.parse(raw).single()

        assertTrue(first.uid.startsWith("generated-"))
        assertEquals(first.uid, second.uid)
    }

    @Test
    fun parser_skipsEventsWithoutDtStartAndReportsWarning() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:broken",
            "SUMMARY:Broken Event",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val result = IcsCalendarParser(utc).parseResult(raw)

        assertTrue(result.events.isEmpty())
        assertTrue(result.warnings.any { it.contains("DTSTART") })
    }

    @Test
    fun parser_skipsInvalidDtStartTimestamp() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:bad-time",
            "SUMMARY:Bad Time",
            "DTSTART:not-a-timestamp",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val result = IcsCalendarParser(utc).parseResult(raw)

        assertTrue(result.events.isEmpty())
        assertTrue(result.warnings.any { it.contains("Invalid DTSTART") })
    }

    @Test
    fun parser_clampsDtEndBeforeDtStartAndWarns() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:inverted",
            "SUMMARY:Inverted",
            "DTSTART:20260310T140000Z",
            "DTEND:20260310T130000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val result = IcsCalendarParser(utc).parseResult(raw)

        val event = result.events.single()
        assertEquals(event.startMillis, event.endMillis)
        assertTrue(result.warnings.any { it.contains("DTEND") })
    }

    @Test
    fun parser_unterminatedEventAddsWarning() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:open",
            "SUMMARY:Open",
            "DTSTART:20260310T140000Z",
        )

        val result = IcsCalendarParser(utc).parseResult(raw)

        assertTrue(result.events.isEmpty())
        assertTrue(result.warnings.any { it.contains("Unterminated") })
    }

    @Test
    fun parser_emptyInputReturnsEmptyList() {
        assertTrue(IcsCalendarParser(utc).parse("").isEmpty())
        assertTrue(IcsCalendarParser(utc).parse("   \r\n\r\n").isEmpty())
    }

    @Test
    fun parser_extractsGoogleMeetLinkFromDescription() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:meet-1",
            "SUMMARY:Design Sync",
            "DESCRIPTION:Join here https://meet.google.com/abc-defg-hij.",
            "DTSTART:20260310T100000Z",
            "DTEND:20260310T110000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertNotNull(event.meetingLink)
        assertEquals(MeetingPlatform.GOOGLE_MEET, event.meetingLink?.platform)
        assertEquals("https://meet.google.com/abc-defg-hij", event.meetingLink?.url)
    }

    @Test
    fun parser_extractsZoomLinkFromLocationWithQuery() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:zoom-1",
            "SUMMARY:Zoom Call",
            "LOCATION:https://us02web.zoom.us/j/1234567890?pwd=abc123",
            "DTSTART:20260310T100000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertEquals(MeetingPlatform.ZOOM, event.meetingLink?.platform)
        assertEquals("https://us02web.zoom.us/j/1234567890?pwd=abc123", event.meetingLink?.url)
    }

    @Test
    fun parser_extractsTeamsLinkFromUrlProperty() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:teams-1",
            "SUMMARY:Teams Call",
            "URL:https://teams.microsoft.com/l/meetup-join/19%3ameeting-abc",
            "DTSTART:20260310T100000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertEquals(MeetingPlatform.MICROSOFT_TEAMS, event.meetingLink?.platform)
        assertEquals("https://teams.microsoft.com/l/meetup-join/19%3ameeting-abc", event.meetingLink?.url)
    }

    @Test
    fun parser_extractsDiscordLink() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:discord-1",
            "SUMMARY:Community Sync",
            "DESCRIPTION:Hangout https://discord.gg/aura-space",
            "DTSTART:20260310T100000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertEquals(MeetingPlatform.DISCORD, event.meetingLink?.platform)
        assertEquals("https://discord.gg/aura-space", event.meetingLink?.url)
    }

    @Test
    fun parser_extractsWebexLink() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:webex-1",
            "SUMMARY:Webex Briefing",
            "DESCRIPTION:https://company.webex.com/company/e.php?MTID=123",
            "DTSTART:20260310T100000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val event = IcsCalendarParser(utc).parse(raw).single()

        assertEquals(MeetingPlatform.WEBEX, event.meetingLink?.platform)
        assertEquals("https://company.webex.com/company/e.php?MTID=123", event.meetingLink?.url)
    }

    @Test
    fun parser_ignoresNonMeetingUrlsAndPrefersFirstKnownLink() {
        val raw = ics(
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            "UID:mixed-links",
            "SUMMARY:Mixed Links",
            "DESCRIPTION:Docs https://example.com/agenda then https://meet.google.com/abc-xyz-123",
            "DTSTART:20260310T100000Z",
            "END:VEVENT",
            "BEGIN:VEVENT",
            "UID:no-link",
            "SUMMARY:Plain",
            "DESCRIPTION:Just https://example.com/agenda",
            "DTSTART:20260310T110000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val events = IcsCalendarParser(utc).parse(raw)

        assertEquals("https://meet.google.com/abc-xyz-123", events[0].meetingLink?.url)
        assertNull(events[1].meetingLink)
    }

    @Test
    fun meetingLinkDetector_extractsAllPlatformsAndDeduplicates() {
        val text = listOf(
            "Meet https://meet.google.com/aaa-bbbb-ccc",
            "Zoom https://acme.zoom.us/j/999",
            "Teams https://teams.live.com/meet/123",
            "Discord https://discord.com/channels/1/2",
            "Webex https://acme.webex.com/meet/alice",
            "Again https://meet.google.com/aaa-bbbb-ccc",
        ).joinToString(" ")

        val links = MeetingLinkDetector.extractLinks(text)

        assertEquals(
            listOf(
                MeetingPlatform.GOOGLE_MEET,
                MeetingPlatform.ZOOM,
                MeetingPlatform.MICROSOFT_TEAMS,
                MeetingPlatform.DISCORD,
                MeetingPlatform.WEBEX,
            ),
            links.map { it.platform },
        )
        assertEquals(5, links.size)
    }

    @Test
    fun meetingLinkDetector_detectsSchemeLessUrl() {
        val link = MeetingLinkDetector.detect("meet.google.com/xyz-abc-def")

        assertNotNull(link)
        assertEquals(MeetingPlatform.GOOGLE_MEET, link?.platform)
        assertEquals("https://meet.google.com/xyz-abc-def", link?.url)
    }

    @Test
    fun meetingLinkDetector_rejectsUnknownHost() {
        assertNull(MeetingLinkDetector.detect("https://example.com/meeting"))
        assertNull(MeetingLinkDetector.detect("   "))
    }

    @Test
    fun event_joinActionReflectsMeetingLink() {
        val linked = event(meetingUrl = "https://meet.google.com/abc-defg-hij")
        val plain = event()

        assertTrue(linked.hasMeetingLink)
        assertEquals("Join Google Meet", linked.joinAction?.label)
        assertEquals("join meeting", linked.joinAction?.voicePhrase)
        assertEquals("https://meet.google.com/abc-defg-hij", linked.joinAction?.url)
        assertNull(plain.joinAction)
    }

    // ── Meeting alert engine ────────────────────────────────────────────────

    @Test
    fun alertEngine_normalizesThresholds() {
        val engine = MeetingAlertEngine(listOf(2, -1, 10, 2, 0))

        assertEquals(listOf(10, 2, 0), engine.thresholdsMinutes)
        assertEquals(listOf(10, 2, 0), MeetingAlertEngine.DEFAULT_THRESHOLDS)
    }

    @Test
    fun alertEngine_noAlertBeforeFirstThreshold() {
        val start = at(10)
        val meeting = event(start = start)
        val engine = MeetingAlertEngine()

        val alerts = engine.evaluate(listOf(meeting), start - 11 * 60_000L)

        assertTrue(alerts.isEmpty())
        assertEquals(0, engine.firedAlertCount)
    }

    @Test
    fun alertEngine_firesTenMinuteWhisperWithPlatformPhrase() {
        val start = at(10)
        val meeting = event(
            summary = "Design Sync",
            start = start,
            meetingUrl = "https://meet.google.com/abc-defg-hij",
        )
        val engine = MeetingAlertEngine()
        val now = start - 10 * 60_000L

        val alerts = engine.evaluate(listOf(meeting), now)

        assertEquals(1, alerts.size)
        val alert = alerts.single()
        assertEquals("Design Sync starts in 10 minutes. Say join meeting to open Google Meet.", alert.whisperText)
        assertEquals(10, alert.thresholdMinutes)
        assertEquals("whisper", alert.voiceStyle)
        assertEquals(now, alert.firedAtMillis)
        assertEquals(10 * 60_000L, alert.startsInMillis)
        assertEquals("Join Google Meet", alert.joinAction?.label)
        assertEquals(MeetingPlatform.GOOGLE_MEET, alert.joinAction?.platform)
        assertTrue(engine.hasFired(meeting, 10))
    }

    @Test
    fun alertEngine_firesTwoMinuteWhisperUsingExactExampleCopy() {
        val start = at(10)
        val meeting = event(
            summary = "Design Sync",
            start = start,
            meetingUrl = "https://meet.google.com/abc-defg-hij",
        )
        val engine = MeetingAlertEngine()

        val alert = engine.evaluate(listOf(meeting), start - 2 * 60_000L).single()

        assertEquals(2, alert.thresholdMinutes)
        assertEquals(
            "Design Sync starts in 2 minutes. Say join meeting to open Google Meet.",
            alert.whisperText,
        )
        assertEquals("https://meet.google.com/abc-defg-hij", alert.joinAction?.url)
        assertEquals(2 * 60_000L, alert.startsInMillis)
        assertFalse(alert.isStartingNow)
    }

    @Test
    fun alertEngine_firesZeroMinuteStartingNowWhisper() {
        val start = at(10)
        val meeting = event(
            summary = "Design Sync",
            start = start,
            meetingUrl = "https://teams.microsoft.com/l/meetup-join/abc",
        )
        val engine = MeetingAlertEngine()

        val alert = engine.evaluate(listOf(meeting), start).single()

        assertEquals(0, alert.thresholdMinutes)
        assertTrue(alert.isStartingNow)
        assertEquals(
            "Design Sync is starting now. Say join meeting to open Microsoft Teams.",
            alert.whisperText,
        )
    }

    @Test
    fun alertEngine_deduplicatesRepeatedEvaluations() {
        val start = at(10)
        val meeting = event(start = start)
        val engine = MeetingAlertEngine()

        val first = engine.evaluate(listOf(meeting), start - 10 * 60_000L)
        val second = engine.evaluate(listOf(meeting), start - 10 * 60_000L)
        val third = engine.evaluate(listOf(meeting), start - 9 * 60_000L)

        assertEquals(1, first.size)
        assertTrue(second.isEmpty())
        assertTrue(third.isEmpty())
        assertEquals(1, engine.firedAlertCount)
    }

    @Test
    fun alertEngine_firesEachThresholdOnceAcrossTimeline() {
        val start = at(10)
        val meeting = event(start = start)
        val engine = MeetingAlertEngine()

        assertTrue(engine.evaluate(listOf(meeting), start - 11 * 60_000L).isEmpty())
        assertEquals(10, engine.evaluate(listOf(meeting), start - 10 * 60_000L).single().thresholdMinutes)
        assertTrue(engine.evaluate(listOf(meeting), start - 9 * 60_000L).isEmpty())
        assertEquals(2, engine.evaluate(listOf(meeting), start - 2 * 60_000L).single().thresholdMinutes)
        assertTrue(engine.evaluate(listOf(meeting), start - 60_000L).isEmpty())
        assertEquals(0, engine.evaluate(listOf(meeting), start).single().thresholdMinutes)
        assertTrue(engine.evaluate(listOf(meeting), start + 60_000L).isEmpty())
    }

    @Test
    fun alertEngine_whisperOmitsJoinPhraseWithoutMeetingLink() {
        val start = at(10)
        val meeting = event(summary = "Lunch", start = start)
        val engine = MeetingAlertEngine()

        val alert = engine.evaluate(listOf(meeting), start - 2 * 60_000L).single()

        assertEquals("Lunch starts in 2 minutes.", alert.whisperText)
        assertNull(alert.joinAction)
        assertFalse(alert.hasJoinAction)
    }

    @Test
    fun alertEngine_singularMinuteGrammar() {
        val start = at(10)
        val meeting = event(summary = "Standup", start = start)
        val engine = MeetingAlertEngine(listOf(1))

        val alert = engine.evaluate(listOf(meeting), start - 60_000L).single()

        assertEquals("Standup starts in 1 minute.", alert.whisperText)
    }

    @Test
    fun alertEngine_skipsCancelledAndAllDayEvents() {
        val start = at(10)
        val cancelled = event(uid = "c", start = start, status = CalendarEventStatus.CANCELLED)
        val allDay = event(uid = "a", start = at(0), durationMinutes = 24 * 60, allDay = true)
        val engine = MeetingAlertEngine()

        val alerts = engine.evaluate(listOf(cancelled, allDay), start)

        assertTrue(alerts.isEmpty())
    }

    @Test
    fun alertEngine_skipsEndedEvent() {
        val start = at(10)
        val meeting = event(start = start, durationMinutes = 30)
        val engine = MeetingAlertEngine()

        val alerts = engine.evaluate(listOf(meeting), start + 30 * 60_000L)

        assertTrue(alerts.isEmpty())
    }

    @Test
    fun alertEngine_multipleDueEventsSortedByStartTime() {
        val start = at(10)
        val later = event(uid = "later", summary = "Later", start = start + 30_000L)
        val earlier = event(uid = "earlier", summary = "Earlier", start = start)
        val engine = MeetingAlertEngine(listOf(2))

        val alerts = engine.evaluate(listOf(later, earlier), start - 60_000L)

        assertEquals(listOf("earlier", "later"), alerts.map { it.eventUid })
    }

    @Test
    fun alertEngine_firstPollAtOneMinuteFiresImminentThresholdNotStaleTenMinute() {
        val start = at(10)
        val meeting = event(start = start)
        val engine = MeetingAlertEngine()

        val first = engine.evaluate(listOf(meeting), start - 60_000L)
        val later = engine.evaluate(listOf(meeting), start)

        assertEquals(1, first.size)
        assertEquals(2, first.single().thresholdMinutes)
        assertEquals(1, later.size)
        assertEquals(0, later.single().thresholdMinutes)
        assertTrue(engine.hasFired(meeting, 10))
        assertTrue(engine.hasFired(meeting, 2))
    }

    @Test
    fun alertEngine_firstPollAtStartFiresStartingNowOnly() {
        val start = at(10)
        val meeting = event(start = start)
        val engine = MeetingAlertEngine()

        val alerts = engine.evaluate(listOf(meeting), start)

        assertEquals(1, alerts.size)
        assertEquals(0, alerts.single().thresholdMinutes)
        assertTrue(engine.evaluate(listOf(meeting), start + 1_000L).isEmpty())
    }

    @Test
    fun alertEngine_customThresholdsWork() {
        val start = at(10)
        val meeting = event(start = start)
        val engine = MeetingAlertEngine(listOf(5, 1))

        assertTrue(engine.evaluate(listOf(meeting), start - 6 * 60_000L).isEmpty())
        assertEquals(5, engine.evaluate(listOf(meeting), start - 5 * 60_000L).single().thresholdMinutes)
        assertEquals(1, engine.evaluate(listOf(meeting), start - 50_000L).single().thresholdMinutes)
    }

    @Test
    fun alertEngine_resetAllowsRefiring() {
        val start = at(10)
        val meeting = event(start = start)
        val engine = MeetingAlertEngine()
        val now = start - 2 * 60_000L

        assertEquals(1, engine.evaluate(listOf(meeting), now).size)
        engine.reset()
        assertEquals(0, engine.firedAlertCount)
        assertFalse(engine.hasFired(meeting, 2))
        assertEquals(1, engine.evaluate(listOf(meeting), now).size)
    }

    @Test
    fun alertEngine_whisperTextForEachPlatform() {
        val start = at(10)
        val platforms = listOf(
            "https://meet.google.com/abc-defg-hij" to "Google Meet",
            "https://acme.zoom.us/j/123" to "Zoom",
            "https://teams.microsoft.com/l/meetup-join/abc" to "Microsoft Teams",
            "https://discord.gg/aura" to "Discord",
            "https://acme.webex.com/meet/alice" to "Webex",
        )
        for ((url, label) in platforms) {
            val meeting = event(start = start, meetingUrl = url)
            val text = MeetingAlertEngine.whisperTextFor(meeting, 0)
            assertEquals("Design Sync is starting now. Say join meeting to open $label.", text)
        }
    }

    @Test
    fun alertEngine_estimatedDurationScalesWithWordsAndIsBounded() {
        val short = event(summary = "A", start = at(10))
        val shortAlert = MeetingAlertEngine().evaluate(listOf(short), at(10) - 2 * 60_000L).single()
        val longMeeting = event(summary = "Quarterly Planning ".repeat(40).trim(), start = at(10))
        val longAlert = MeetingAlertEngine().evaluate(listOf(longMeeting), at(10) - 2 * 60_000L).single()

        assertTrue(shortAlert.estimatedDurationMs >= 900L)
        assertTrue(longAlert.estimatedDurationMs <= 8_000L)
        assertTrue(longAlert.estimatedDurationMs > shortAlert.estimatedDurationMs)
    }

    // ── Conflicts, free slots & daily timeline ──────────────────────────────

    @Test
    fun conflictFinder_detectsOverlapAndDuration() {
        val first = event(uid = "a", summary = "Design", start = at(10), durationMinutes = 60)
        val second = event(uid = "b", summary = "Review", start = at(10, 30), durationMinutes = 60)

        val conflicts = CalendarConflictFinder.findConflicts(listOf(first, second))

        val conflict = conflicts.single()
        assertEquals("a", conflict.first.uid)
        assertEquals("b", conflict.second.uid)
        assertEquals(at(10, 30), conflict.overlapStartMillis)
        assertEquals(at(11), conflict.overlapEndMillis)
        assertEquals(30, conflict.overlapMinutes)
        assertEquals("a", conflict.eventA.uid)
        assertEquals("b", conflict.eventB.uid)
    }

    @Test
    fun conflictFinder_backToBackEventsDoNotConflict() {
        val first = event(uid = "a", start = at(10), durationMinutes = 60)
        val second = event(uid = "b", start = at(11), durationMinutes = 60)

        assertTrue(CalendarConflictFinder.findConflicts(listOf(first, second)).isEmpty())
    }

    @Test
    fun conflictFinder_excludesCancelledAndAllDayEvents() {
        val live = event(uid = "live", start = at(10), durationMinutes = 60)
        val cancelled = event(
            uid = "cancelled",
            start = at(10, 15),
            durationMinutes = 60,
            status = CalendarEventStatus.CANCELLED,
        )
        val allDay = event(uid = "all-day", start = at(0), durationMinutes = 24 * 60, allDay = true)

        assertTrue(CalendarConflictFinder.findConflicts(listOf(live, cancelled, allDay)).isEmpty())
    }

    @Test
    fun conflictFinder_reportsAllOverlappingPairsSortedByOverlapStart() {
        val a = event(uid = "a", start = at(10), durationMinutes = 120)
        val b = event(uid = "b", start = at(10, 30), durationMinutes = 30)
        val c = event(uid = "c", start = at(11, 30), durationMinutes = 60)

        val conflicts = CalendarConflictFinder.findConflicts(listOf(c, a, b))

        assertEquals(2, conflicts.size)
        assertEquals("a" to "b", conflicts[0].first.uid to conflicts[0].second.uid)
        assertEquals("a" to "c", conflicts[1].first.uid to conflicts[1].second.uid)
        assertEquals(at(10, 30), conflicts[0].overlapStartMillis)
        assertEquals(at(11, 30), conflicts[1].overlapStartMillis)
    }

    @Test
    fun freeSlotFinder_computesFocusBlocksAroundMeetings() {
        val events = listOf(
            event(uid = "m1", start = at(10), durationMinutes = 60),
            event(uid = "m2", start = at(14), durationMinutes = 60),
        )

        val slots = CalendarConflictFinder.findFreeSlots(events, at(9), utc)

        assertEquals(3, slots.size)
        assertEquals(at(9), slots[0].startMillis)
        assertEquals(at(10), slots[0].endMillis)
        assertEquals(60, slots[0].durationMinutes)
        assertEquals(at(11), slots[1].startMillis)
        assertEquals(at(14), slots[1].endMillis)
        assertEquals(180, slots[1].durationMinutes)
        assertEquals(at(15), slots[2].startMillis)
        assertEquals(at(18), slots[2].endMillis)
        assertEquals(180, slots[2].durationMinutes)
    }

    @Test
    fun freeSlotFinder_onlyReturnsRemainingTimeFromNow() {
        val events = listOf(
            event(uid = "m1", start = at(10), durationMinutes = 60),
            event(uid = "m2", start = at(14), durationMinutes = 60),
        )

        val slots = CalendarConflictFinder.findFreeSlots(events, at(12), utc)

        assertEquals(2, slots.size)
        assertEquals(at(12), slots[0].startMillis)
        assertEquals(at(14), slots[0].endMillis)
        assertEquals(120, slots[0].durationMinutes)
        assertEquals(at(15), slots[1].startMillis)
        assertEquals(at(18), slots[1].endMillis)
    }

    @Test
    fun freeSlotFinder_whenNowInsideMeetingStartsAfterMeetingEnds() {
        val events = listOf(event(uid = "m1", start = at(10), durationMinutes = 60))

        val slots = CalendarConflictFinder.findFreeSlots(events, at(10, 30), utc)

        assertEquals(1, slots.size)
        assertEquals(at(11), slots[0].startMillis)
        assertEquals(at(18), slots[0].endMillis)
        assertEquals(420, slots[0].durationMinutes)
    }

    @Test
    fun freeSlotFinder_filtersGapsShorterThanMinimum() {
        val events = listOf(
            event(uid = "m1", start = at(10), durationMinutes = 60),
            event(uid = "m2", start = at(11, 10), durationMinutes = 50),
        )

        val slots = CalendarConflictFinder.findFreeSlots(events, at(9), utc, minSlotMinutes = 15)

        assertEquals(2, slots.size)
        assertEquals(at(9), slots[0].startMillis)
        assertEquals(at(10), slots[0].endMillis)
        assertEquals(at(12), slots[1].startMillis)
        assertEquals(at(18), slots[1].endMillis)
    }

    @Test
    fun freeSlotFinder_beforeWorkClampsToWorkdayStartAndAfterWorkIsEmpty() {
        val before = CalendarConflictFinder.findFreeSlots(emptyList(), at(7), utc)
        val after = CalendarConflictFinder.findFreeSlots(emptyList(), at(18), utc)

        assertEquals(1, before.size)
        assertEquals(at(9), before[0].startMillis)
        assertEquals(at(18), before[0].endMillis)
        assertEquals(540, before[0].durationMinutes)
        assertTrue(after.isEmpty())
    }

    @Test
    fun freeSlotFinder_ignoresAllDayAndCancelledEvents() {
        val events = listOf(
            event(uid = "all-day", start = at(0), durationMinutes = 24 * 60, allDay = true),
            event(
                uid = "cancelled",
                start = at(10),
                durationMinutes = 60,
                status = CalendarEventStatus.CANCELLED,
            ),
        )

        val slots = CalendarConflictFinder.findFreeSlots(events, at(9), utc)

        assertEquals(1, slots.size)
        assertEquals(540, slots[0].durationMinutes)
    }

    @Test
    fun freeSlotFinder_mergesOverlappingAndTouchingMeetings() {
        val events = listOf(
            event(uid = "a", start = at(10), durationMinutes = 60),
            event(uid = "b", start = at(10, 30), durationMinutes = 90),
            event(uid = "c", start = at(12), durationMinutes = 60),
        )

        val slots = CalendarConflictFinder.findFreeSlots(events, at(9), utc)

        assertEquals(2, slots.size)
        assertEquals(at(9), slots[0].startMillis)
        assertEquals(at(10), slots[0].endMillis)
        assertEquals(at(13), slots[1].startMillis)
        assertEquals(at(18), slots[1].endMillis)
    }

    @Test
    fun freeSlotFinder_respectsCustomWorkingHours() {
        val hours = WorkingHours(startMinutes = 8 * 60, endMinutes = 12 * 60)
        val slots = CalendarConflictFinder.findFreeSlots(
            events = emptyList(),
            nowMillis = at(8),
            zoneId = utc,
            workingHours = hours,
        )

        assertEquals("08:00–12:00", hours.label)
        assertEquals(1, slots.size)
        assertEquals(at(8), slots[0].startMillis)
        assertEquals(at(12), slots[0].endMillis)
        assertEquals(240, slots[0].durationMinutes)
    }

    @Test
    fun freeSlot_labelFormatsStableLocalClock() {
        val slot = FreeSlot(startMillis = at(9), endMillis = at(10, 30))

        assertEquals("09:00–10:30", slot.label(utc))
    }

    @Test
    fun dailyTimeline_summarizesMeetingsConflictsFreeFocusAndBlocks() {
        val events = listOf(
            event(uid = "s", summary = "Standup", start = at(10), durationMinutes = 60),
            event(uid = "d", summary = "Design Review", start = at(10, 30), durationMinutes = 60),
            event(uid = "r", summary = "Retro", start = at(15), durationMinutes = 60),
        )

        val summary = CalendarConflictFinder.buildDailyTimeline(events, at(9), utc)

        assertEquals(3, summary.events.size)
        assertEquals(1, summary.conflictCount)
        assertEquals(150, summary.meetingMinutes)
        assertEquals(390, summary.freeFocusMinutes)
        assertEquals(540, summary.workingMinutes)
        assertEquals(at(9), summary.workingStartMillis)
        assertEquals(at(18), summary.workingEndMillis)
        assertEquals(5, summary.blocks.size)
        assertEquals(
            listOf(
                TimelineBlockKind.FREE,
                TimelineBlockKind.MEETING,
                TimelineBlockKind.FREE,
                TimelineBlockKind.MEETING,
                TimelineBlockKind.FREE,
            ),
            summary.blocks.map { it.kind },
        )
        assertEquals(at(9), summary.blocks[0].startMillis)
        assertEquals(at(10), summary.blocks[0].endMillis)
        assertEquals("Standup / Design Review", summary.blocks[1].label)
        assertEquals(setOf("s", "d"), summary.blocks[1].eventUids.toSet())
        assertEquals(at(11, 30), summary.blocks[1].endMillis)
        assertEquals(at(15), summary.blocks[3].startMillis)
        assertEquals(at(16), summary.blocks[3].endMillis)
        assertEquals("3 meetings · 1 conflict · 2h 30m booked · 6h 30m free focus", summary.summaryLine)
        assertTrue(summary.hasConflicts)
        assertEquals(1, summary.conflictsFor("s").size)
    }

    @Test
    fun dailyTimeline_excludesOtherDays() {
        val tomorrow = event(
            uid = "tomorrow",
            summary = "Tomorrow Meeting",
            start = at(10, day = 11),
            durationMinutes = 60,
        )

        val summary = CalendarConflictFinder.buildDailyTimeline(listOf(tomorrow), at(9), utc)

        assertTrue(summary.events.isEmpty())
        assertEquals(0, summary.meetingMinutes)
        assertEquals(540, summary.freeFocusMinutes)
        assertEquals(1, summary.blocks.size)
        assertEquals(TimelineBlockKind.FREE, summary.blocks[0].kind)
        assertEquals("0 meetings · 0m booked · 9h free focus", summary.summaryLine)
    }

    @Test
    fun dailyTimeline_emptyDayHasSingleFreeBlockAndNoConflicts() {
        val summary = CalendarConflictFinder.buildDailyTimeline(emptyList(), at(9), utc)

        assertEquals(1, summary.blocks.size)
        assertEquals(TimelineBlockKind.FREE, summary.blocks.single().kind)
        assertEquals(540, summary.blocks.single().durationMinutes)
        assertEquals(0, summary.conflictCount)
        assertFalse(summary.hasConflicts)
    }

    @Test
    fun dailyTimeline_eventsOutsideWorkingHoursDoNotReduceBookedMinutes() {
        val events = listOf(
            event(uid = "early", start = at(7), durationMinutes = 60),
            event(uid = "late", start = at(19), durationMinutes = 60),
        )

        val summary = CalendarConflictFinder.buildDailyTimeline(events, at(9), utc)

        assertEquals(2, summary.events.size)
        assertEquals(0, summary.meetingMinutes)
        assertEquals(540, summary.freeFocusMinutes)
        assertEquals(1, summary.blocks.size)
        assertEquals(TimelineBlockKind.FREE, summary.blocks.single().kind)
    }

    // ── SpatialCalendarHudEngine ────────────────────────────────────────────

    @Test
    fun hudEngine_initialStateHasEmptyBadgeAndTimeline() {
        val harness = HudHarness(at(9))

        val flow: StateFlow<CalendarHudState> = harness.engine.state
        val state = flow.value

        assertEquals(at(9), state.nowMillis)
        assertTrue(state.events.isEmpty())
        assertNull(state.nextMeeting)
        assertEquals("No upcoming meetings", state.nextMeetingCountdownBadge)
        assertEquals("No upcoming meetings", state.countdownBadge)
        assertNull(state.allDayBanner)
        assertNull(state.activeAlert)
        assertFalse(state.hasConflicts)
        assertEquals(540, state.timeline.freeFocusMinutes)
        assertEquals(state, harness.engine.current)
    }

    @Test
    fun hudEngine_importIcsLoadsEventsAndUpdatesStateFlow() {
        val harness = HudHarness(at(9))
        val raw = ics(
            "BEGIN:VCALENDAR",
            "VERSION:2.0",
            "BEGIN:VEVENT",
            "UID:imported",
            "SUMMARY:Design Sync",
            "DTSTART:20260310T150000Z",
            "DTEND:20260310T160000Z",
            "END:VEVENT",
            "BEGIN:VEVENT",
            "UID:imported-2",
            "SUMMARY:Retro",
            "DTSTART:20260310T170000Z",
            "DTEND:20260310T180000Z",
            "END:VEVENT",
            "END:VCALENDAR",
        )

        val state = harness.engine.importIcs(raw)

        assertEquals(2, state.events.size)
        assertEquals(2, state.importedEventCount)
        assertEquals(2, state.todayEvents.size)
        assertEquals("imported", state.nextMeeting?.uid)
        assertEquals(state, harness.engine.state.value)
    }

    @Test
    fun hudEngine_nextMeetingCountdownBadgeUpdatesWithClock() {
        val harness = HudHarness(at(9))
        harness.engine.addEvent(event(uid = "design", summary = "Design Sync", start = at(10)))

        var state = harness.engine.refresh()
        assertEquals("Design Sync in 1h", state.nextMeetingCountdownBadge)
        assertEquals("design", state.nextMeeting?.uid)
        assertEquals(60, state.nextMeetingStartsInMinutes)
        assertEquals(60 * 60_000L, state.nextMeetingStartsInMillis)

        harness.now = at(9, 57) + 30_000L
        state = harness.engine.refresh()
        assertEquals("Design Sync in 3 min", state.nextMeetingCountdownBadge)

        harness.now = at(9, 59) + 40_000L
        state = harness.engine.refresh()
        assertEquals("Design Sync in <1 min", state.nextMeetingCountdownBadge)
    }

    @Test
    fun hudEngine_ongoingMeetingShowsInProgressAndStartingNow() {
        val harness = HudHarness(at(10))
        harness.engine.addEvent(event(uid = "design", summary = "Design Sync", start = at(10), durationMinutes = 30))

        var state = harness.engine.refresh()
        assertEquals("Starting now · Design Sync", state.nextMeetingCountdownBadge)
        assertEquals(0L, state.nextMeetingStartsInMillis)

        harness.now = at(10, 5)
        state = harness.engine.refresh()
        assertEquals("In progress · Design Sync", state.nextMeetingCountdownBadge)
        assertEquals(0L, state.nextMeetingStartsInMillis)

        harness.now = at(10, 30)
        state = harness.engine.refresh()
        assertNull(state.nextMeeting)
        assertEquals("No upcoming meetings", state.nextMeetingCountdownBadge)
    }

    @Test
    fun hudEngine_allDayBannerSurfacesTodaysAllDayEvents() {
        val harness = HudHarness(at(9))
        harness.engine.addEvent(
            event(
                uid = "offsite",
                summary = "Company Offsite",
                start = at(0),
                durationMinutes = 24 * 60,
                allDay = true,
            ),
        )
        harness.engine.addEvent(
            event(
                uid = "release",
                summary = "Release Day",
                start = at(0),
                durationMinutes = 24 * 60,
                allDay = true,
            ),
        )

        val state = harness.engine.refresh()

        assertEquals(listOf("offsite", "release"), state.allDayEvents.map { it.uid })
        assertEquals("All day: Company Offsite · Release Day", state.allDayBanner)
        assertNull(state.nextMeeting)
    }

    @Test
    fun hudEngine_alertsFlowThroughStateAndDismissRemovesWithoutRefiring() {
        val start = at(10)
        val harness = HudHarness(start - 2 * 60_000L)
        harness.engine.addEvent(
            event(
                uid = "design",
                summary = "Design Sync",
                start = start,
                meetingUrl = "https://meet.google.com/abc-defg-hij",
            ),
        )

        var state = harness.engine.refresh()
        assertEquals(1, state.alerts.size)
        val alert = state.activeAlert
        assertNotNull(alert)
        assertEquals(
            "Design Sync starts in 2 minutes. Say join meeting to open Google Meet.",
            state.latestWhisperText,
        )
        assertEquals("Join Google Meet", state.activeJoinAction?.label)
        assertTrue(state.hasActiveAlert)

        state = harness.engine.acknowledgeAlert(alert!!.id)
        assertTrue(state.alerts.isEmpty())
        assertNull(state.activeAlert)
        assertNull(state.latestWhisperText)

        harness.now = start - 60_000L
        state = harness.engine.refresh()
        assertTrue(state.alerts.isEmpty())
    }

    @Test
    fun hudEngine_clearAlertsDismissesAllPendingWhispers() {
        val start = at(10)
        val harness = HudHarness(start - 2 * 60_000L)
        harness.engine.addEvent(event(uid = "a", summary = "A", start = start))
        harness.engine.addEvent(event(uid = "b", summary = "B", start = start + 30_000L))

        var state = harness.engine.refresh()
        assertEquals(2, state.alerts.size)

        state = harness.engine.clearAlerts()
        assertTrue(state.alerts.isEmpty())
        assertNull(state.activeAlert)
    }

    @Test
    fun hudEngine_quickCreateEventAddsEventAndUpdatesTimeline() {
        val harness = HudHarness(at(9))

        val created = harness.engine.quickCreateEvent(
            title = "  Focus Block  ",
            startMillis = at(10),
            durationMinutes = 45,
            location = "Spatial Room",
            description = "Deep work",
        )

        assertNotNull(created)
        assertEquals("Focus Block", created?.summary)
        assertEquals("Spatial Room", created?.location)
        assertEquals(at(10), created?.startMillis)
        assertEquals(at(10, 45), created?.endMillis)
        assertEquals("quick-${at(10)}-0", created?.uid)
        val state = harness.engine.state.value
        assertEquals(1, state.quickCreatedCount)
        assertEquals(1, state.events.size)
        assertEquals(45, state.timeline.meetingMinutes)
        assertEquals("Focus Block in 1h", state.nextMeetingCountdownBadge)
    }

    @Test
    fun hudEngine_quickCreateDefaultsStartToThirtyMinutesFromNow() {
        val harness = HudHarness(at(9))

        val created = harness.engine.quickCreateEvent(title = "Coffee Chat", durationMinutes = 15)

        assertNotNull(created)
        assertEquals(at(9, 30), created?.startMillis)
        assertEquals(at(9, 45), created?.endMillis)
    }

    @Test
    fun hudEngine_quickCreateRejectsBlankTitleAndNonPositiveDuration() {
        val harness = HudHarness(at(9))

        assertNull(harness.engine.quickCreateEvent(title = "   "))
        assertNull(harness.engine.quickCreateEvent(title = "Meeting", durationMinutes = 0))
        assertNull(harness.engine.quickCreateEvent(title = "Meeting", durationMinutes = -5))
        assertTrue(harness.engine.state.value.events.isEmpty())
        assertEquals(0, harness.engine.state.value.quickCreatedCount)
    }

    @Test
    fun hudEngine_quickCreateDetectsMeetingLinkAndJoinAction() {
        val start = at(10)
        val harness = HudHarness(start - 2 * 60_000L)

        val created = harness.engine.quickCreateEvent(
            title = "Design Sync",
            startMillis = start,
            meetingUrl = "https://meet.google.com/abc-defg-hij",
        )

        assertEquals(MeetingPlatform.GOOGLE_MEET, created?.meetingLink?.platform)
        val state = harness.engine.refresh()
        assertEquals(MeetingPlatform.GOOGLE_MEET, state.activeAlert?.joinAction?.platform)
        assertEquals("Join Google Meet", state.activeJoinAction?.label)
    }

    @Test
    fun hudEngine_importIcsMergesAndReplacesSameUidAndStart() {
        val harness = HudHarness(at(9))
        harness.engine.importIcs(ics(*baseEventLines(uid = "design", summary = "Design Sync")))
        harness.engine.importIcs(
            ics(
                "BEGIN:VCALENDAR",
                "BEGIN:VEVENT",
                "UID:design",
                "SUMMARY:Design Sync Updated",
                "DTSTART:20260310T150000Z",
                "DTEND:20260310T160000Z",
                "END:VEVENT",
                "BEGIN:VEVENT",
                "UID:retro",
                "SUMMARY:Retro",
                "DTSTART:20260310T170000Z",
                "DTEND:20260310T180000Z",
                "END:VEVENT",
                "END:VCALENDAR",
            ),
        )

        val state = harness.engine.state.value

        assertEquals(2, state.events.size)
        assertEquals(
            listOf("design", "retro"),
            state.events.map { it.uid },
        )
        assertEquals("Design Sync Updated", state.events.first().summary)
        assertEquals(3, state.importedEventCount)
    }

    @Test
    fun hudEngine_removeEventClearsEventAndItsAlerts() {
        val start = at(10)
        val harness = HudHarness(start - 2 * 60_000L)
        harness.engine.addEvent(event(uid = "design", summary = "Design Sync", start = start))
        harness.engine.refresh()
        assertEquals(1, harness.engine.state.value.alerts.size)

        val removed = harness.engine.removeEvent("design")
        val missing = harness.engine.removeEvent("does-not-exist")

        assertTrue(removed)
        assertFalse(missing)
        val state = harness.engine.state.value
        assertTrue(state.events.isEmpty())
        assertTrue(state.alerts.isEmpty())
        assertNull(state.nextMeeting)
    }

    @Test
    fun hudEngine_stateExposesConflictsAndFreeSlots() {
        val harness = HudHarness(at(9))
        harness.engine.addEvent(event(uid = "a", summary = "A", start = at(10), durationMinutes = 60))
        harness.engine.addEvent(event(uid = "b", summary = "B", start = at(10, 30), durationMinutes = 60))

        val state = harness.engine.refresh()

        assertTrue(state.hasConflicts)
        assertEquals(1, state.conflicts.size)
        assertEquals(30, state.conflicts.single().overlapMinutes)
        assertEquals(2, state.freeSlots.size)
        assertEquals(at(9), state.freeSlots[0].startMillis)
        assertEquals(at(11, 30), state.freeSlots[1].startMillis)
        assertEquals(at(18), state.freeSlots[1].endMillis)
    }

    @Test
    fun hudEngine_invalidIcsImportIsSafeNoOp() {
        val harness = HudHarness(at(9))

        val state = harness.engine.importIcs("not a calendar at all")

        assertTrue(state.events.isEmpty())
        assertEquals(0, state.importedEventCount)
        assertNull(state.activeAlert)
    }

    @Test
    fun hudEngine_eventCancelledIsIgnoredForNextMeetingAndAlerts() {
        val start = at(10)
        val harness = HudHarness(start - 2 * 60_000L)
        harness.engine.addEvent(
            event(
                uid = "cancelled",
                summary = "Cancelled",
                start = start,
                status = CalendarEventStatus.CANCELLED,
            ),
        )
        harness.engine.addEvent(event(uid = "live", summary = "Live", start = at(11)))

        val state = harness.engine.refresh()

        assertEquals("live", state.nextMeeting?.uid)
        assertTrue(state.alerts.isEmpty())
        assertEquals(1, state.todayEvents.size)
    }

    @Test
    fun hudEngine_changesTodayAtMidnightAndResetsAllDayBanner() {
        val harness = HudHarness(at(23, 30))
        harness.engine.addEvent(
            event(
                uid = "offsite",
                summary = "Company Offsite",
                start = at(0),
                durationMinutes = 24 * 60,
                allDay = true,
            ),
        )
        assertNotNull(harness.engine.refresh().allDayBanner)

        harness.now = at(0, 0, day = 11)
        val state = harness.engine.refresh()

        assertNull(state.allDayBanner)
        assertTrue(state.allDayEvents.isEmpty())
    }
}
