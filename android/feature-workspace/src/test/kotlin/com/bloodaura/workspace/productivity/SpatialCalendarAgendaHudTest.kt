package com.bloodaura.workspace.productivity

import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.SpatialPose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class SpatialCalendarAgendaHudTest {

    private val utc: ZoneId = ZoneOffset.UTC
    private val minuteMs: Long = 60_000L

    private fun at(hour: Int, minute: Int = 0, day: Int = 10): Long =
        LocalDate.of(2026, 3, day)
            .atTime(hour, minute)
            .atZone(utc)
            .toInstant()
            .toEpochMilli()

    private fun dayStart(day: Int = 10): Long =
        LocalDate.of(2026, 3, day).atStartOfDay(utc).toInstant().toEpochMilli()

    private fun event(
        id: String = "evt-1",
        title: String = "Design Sync",
        start: Long = at(10),
        durationMinutes: Int = 30,
        end: Long = start + durationMinutes * minuteMs,
        kind: AgendaEventKind = AgendaEventKind.MEETING,
        location: String = "",
        isVideoCall: Boolean = kind == AgendaEventKind.VIDEO_CALL,
        allDay: Boolean = false,
        canceled: Boolean = false,
    ): AgendaEvent = AgendaEvent(
        id = id,
        title = title,
        startMs = start,
        endMs = end,
        kind = kind,
        location = location,
        isVideoCall = isVideoCall,
        allDay = allDay,
        canceled = canceled,
    )

    private fun hud(
        events: List<AgendaEvent> = emptyList(),
        nowMs: Long = at(9),
        zoneId: ZoneId = utc,
        anchor: AgendaHudAnchor = AgendaHudAnchor.TOP_RIGHT,
        minFreeBlockMinutes: Int = 15,
        suggestionLeadMinutes: Int = 10,
    ): SpatialCalendarAgendaHud = SpatialCalendarAgendaHud(
        initialEvents = events,
        clock = { nowMs },
        zoneId = zoneId,
        anchor = anchor,
        minFreeBlockMinutes = minFreeBlockMinutes,
        suggestionLeadMinutes = suggestionLeadMinutes,
    )

    private fun ranges(blocks: List<AgendaFreeBlock>): List<Pair<Long, Long>> =
        blocks.map { it.startMs to it.endMs }

    // -----------------------------------------------------------------------
    // AgendaEvent model
    // -----------------------------------------------------------------------

    @Test
    fun agendaEvent_kindFromWireNormalizesSeparatorsAndCase() {
        assertEquals(AgendaEventKind.DEEP_WORK, AgendaEventKind.fromWire("deep_work"))
        assertEquals(AgendaEventKind.DEEP_WORK, AgendaEventKind.fromWire("deep-work"))
        assertEquals(AgendaEventKind.DEEP_WORK, AgendaEventKind.fromWire("  DEEP WORK  "))
        assertEquals(AgendaEventKind.VIDEO_CALL, AgendaEventKind.fromWire("Video-Call"))
        assertEquals(AgendaEventKind.MEETING, AgendaEventKind.fromWire("meeting"))
        assertEquals(AgendaEventKind.PERSONAL, AgendaEventKind.fromWire("personal"))
        assertEquals(AgendaEventKind.BREAK, AgendaEventKind.fromWire("break"))
        assertEquals(AgendaEventKind.TASK, AgendaEventKind.fromWire("task"))
        assertNull(AgendaEventKind.fromWire("unknown"))
        assertNull(AgendaEventKind.fromWire(""))
        assertNull(AgendaEventKind.fromWire(null))
    }

    @Test
    fun agendaEvent_kindAndAnchorWireMetadata() {
        assertEquals("deep_work", AgendaEventKind.DEEP_WORK.wire)
        assertEquals("Deep work", AgendaEventKind.DEEP_WORK.label)
        assertEquals("video_call", AgendaEventKind.VIDEO_CALL.wire)
        assertEquals(18f, AgendaHudAnchor.TOP_RIGHT.yawDeg, 0.001f)
        assertEquals(11f, AgendaHudAnchor.TOP_RIGHT.elevationDeg, 0.001f)
        assertEquals(-18f, AgendaHudAnchor.TOP_LEFT.yawDeg, 0.001f)
        assertEquals("top_right", AgendaHudAnchor.TOP_RIGHT.wire)
        assertEquals("top_left", AgendaHudAnchor.TOP_LEFT.wire)
    }

    @Test
    fun agendaHudAnchor_fromWireNormalizesSeparatorsAndCase() {
        assertEquals(AgendaHudAnchor.TOP_RIGHT, AgendaHudAnchor.fromWire("top_right"))
        assertEquals(AgendaHudAnchor.TOP_RIGHT, AgendaHudAnchor.fromWire("top-right"))
        assertEquals(AgendaHudAnchor.TOP_RIGHT, AgendaHudAnchor.fromWire(" TOP RIGHT "))
        assertEquals(AgendaHudAnchor.TOP_LEFT, AgendaHudAnchor.fromWire("TOP_LEFT"))
        assertEquals(AgendaHudAnchor.TOP_LEFT, AgendaHudAnchor.fromWire("top left"))
        assertNull(AgendaHudAnchor.fromWire("bottom_center"))
        assertNull(AgendaHudAnchor.fromWire(""))
        assertNull(AgendaHudAnchor.fromWire(null))
    }

    @Test
    fun agendaEvent_durationAndActiveWindowBoundaries() {
        val e = event(start = at(10), durationMinutes = 30)
        assertEquals(30L * minuteMs, e.durationMs)
        assertEquals(30, e.durationMinutes)
        assertTrue(e.isBusy)
        assertFalse(e.isActiveAt(at(9, 59)))
        assertTrue(e.isActiveAt(at(10)))
        assertTrue(e.isActiveAt(at(10, 15)))
        assertFalse(e.isActiveAt(at(10, 30)))
        assertFalse(e.isActiveAt(at(10, 31)))
    }

    @Test
    fun agendaEvent_progressPermilleTracksActiveWindow() {
        val e = event(start = at(10), durationMinutes = 40)
        assertEquals(0, e.progressPermille(at(9, 59)))
        assertEquals(0, e.progressPermille(at(10)))
        assertEquals(250, e.progressPermille(at(10, 10)))
        assertEquals(500, e.progressPermille(at(10, 20)))
        assertEquals(975, e.progressPermille(at(10, 39)))
        assertEquals(0, e.progressPermille(at(10, 40)))
    }

    @Test
    fun agendaEvent_allDayCanceledAndZeroDurationAreNotBusy() {
        val allDay = event(allDay = true, start = dayStart(), durationMinutes = 24 * 60)
        val canceled = event(canceled = true)
        val zero = event(durationMinutes = 0)
        val negative = event(start = at(10), end = at(9))

        assertFalse(allDay.isBusy)
        assertFalse(allDay.isActiveAt(at(10)))
        assertFalse(canceled.isBusy)
        assertFalse(canceled.isActiveAt(at(10, 10)))
        assertFalse(zero.isBusy)
        assertFalse(zero.isActiveAt(at(10)))
        assertFalse(negative.isBusy)
        assertEquals(0L, negative.durationMs)
        assertEquals(0, negative.durationMinutes)
    }

    @Test
    fun agendaEvent_overlapIsHalfOpenAndIgnoresNonBusy() {
        val base = event(id = "base", start = at(10), durationMinutes = 60)
        val touchingBefore = event(id = "before", start = at(9), durationMinutes = 60)
        val touchingAfter = event(id = "after", start = at(11), durationMinutes = 60)
        val overlapping = event(id = "mid", start = at(10, 30), durationMinutes = 60)
        val allDay = event(id = "allday", allDay = true, start = dayStart(), durationMinutes = 10)

        assertFalse(base.overlaps(touchingBefore))
        assertFalse(base.overlaps(touchingAfter))
        assertTrue(base.overlaps(overlapping))
        assertFalse(base.overlaps(allDay))
        assertFalse(allDay.overlaps(base))
    }

    @Test
    fun agendaEvent_displayTitleFallsBackWhenBlank() {
        assertEquals("Design Sync", event(title = "Design Sync").displayTitle)
        assertEquals("Trimmed", event(title = "  Trimmed  ").displayTitle)
        assertEquals("Untitled", event(title = "   ").displayTitle)
        assertEquals("Untitled", event(title = "").displayTitle)
    }

    @Test
    fun agendaEvent_isAllDayOnRespectsDayWindowAndCancellation() {
        val dayStartMs = dayStart(10)
        val dayEndMs = dayStart(11)
        val allDay = event(allDay = true, start = dayStartMs, durationMinutes = 24 * 60)
        val pointAllDay = event(allDay = true, start = dayStartMs + 3 * 60 * minuteMs, durationMinutes = 0)
        val canceled = event(id = "c", allDay = true, start = dayStartMs, durationMinutes = 24 * 60, canceled = true)
        val previous = event(id = "p", allDay = true, start = dayStart(9), durationMinutes = 24 * 60)
        val next = event(id = "n", allDay = true, start = dayStart(11), end = dayStart(11))
        val timed = event(allDay = false, start = dayStartMs, durationMinutes = 30)

        assertTrue(allDay.isAllDayOn(dayStartMs, dayEndMs))
        assertTrue(pointAllDay.isAllDayOn(dayStartMs, dayEndMs))
        assertFalse(canceled.isAllDayOn(dayStartMs, dayEndMs))
        assertFalse(previous.isAllDayOn(dayStartMs, dayEndMs))
        assertFalse(next.isAllDayOn(dayStartMs, dayEndMs))
        assertFalse(timed.isAllDayOn(dayStartMs, dayEndMs))
        assertFalse(allDay.isAllDayOn(dayEndMs, dayStartMs))
    }

    @Test
    fun agendaEvent_videoCallFlagsAndMeetingLikeProperties() {
        val videoKind = event(kind = AgendaEventKind.VIDEO_CALL)
        val meetingFlaggedVideo = event(kind = AgendaEventKind.MEETING, isVideoCall = true)
        val videoKindFlagFalse = event(kind = AgendaEventKind.VIDEO_CALL, isVideoCall = false)
        val meeting = event(kind = AgendaEventKind.MEETING)
        val deep = event(kind = AgendaEventKind.DEEP_WORK, title = "Focus")
        val task = event(kind = AgendaEventKind.TASK)

        assertTrue(videoKind.isVideoCallEntry)
        assertTrue(videoKind.isMeetingLike)
        assertTrue(meetingFlaggedVideo.isVideoCallEntry)
        assertTrue(meetingFlaggedVideo.isMeetingLike)
        assertTrue(videoKindFlagFalse.isVideoCallEntry)
        assertTrue(meeting.isMeetingLike)
        assertFalse(meeting.isVideoCallEntry)
        assertTrue(deep.isDeepWork)
        assertFalse(deep.isMeetingLike)
        assertFalse(task.isMeetingLike)
        assertFalse(task.isDeepWork)
    }

    @Test(expected = IllegalArgumentException::class)
    fun agendaEvent_blankIdThrows() {
        event(id = "   ")
    }

    // -----------------------------------------------------------------------
    // Conflict detection
    // -----------------------------------------------------------------------

    @Test
    fun detectConflicts_noEvents_returnsEmpty() {
        val emptyHud = hud()
        assertTrue(emptyHud.detectConflicts().isEmpty())
        assertTrue(SpatialCalendarAgendaHud.detectConflicts(emptyList()).isEmpty())
    }

    @Test
    fun detectConflicts_nonOverlappingAndTouching_returnsEmpty() {
        val events = listOf(
            event(id = "a", start = at(9), durationMinutes = 60),
            event(id = "b", start = at(10), durationMinutes = 60),
            event(id = "c", start = at(12), durationMinutes = 30, end = at(12, 30)),
            event(id = "d", start = at(13), durationMinutes = 60),
        )
        val hud = hud(events = events)
        assertTrue(hud.detectConflicts().isEmpty())
    }

    @Test
    fun detectConflicts_overlappingPair_reportsOverlapBoundsAndMinutes() {
        val first = event(id = "a", title = "Alpha", start = at(10), durationMinutes = 60)
        val second = event(id = "b", title = "Beta", start = at(10, 30), durationMinutes = 60)
        val conflicts = hud(events = listOf(first, second)).detectConflicts()

        assertEquals(1, conflicts.size)
        val conflict = conflicts.single()
        assertEquals(first, conflict.first)
        assertEquals(second, conflict.second)
        assertEquals("a", conflict.firstEventId)
        assertEquals("b", conflict.secondEventId)
        assertEquals(at(10, 30), conflict.overlapStartMs)
        assertEquals(at(11), conflict.overlapEndMs)
        assertEquals(30L * minuteMs, conflict.overlapMillis)
        assertEquals(30, conflict.overlapMinutes)
        assertTrue(conflict.involves("a"))
        assertTrue(conflict.involves("b"))
        assertFalse(conflict.involves("c"))
    }

    @Test
    fun detectConflicts_nestedEvent_overlapIsInnerDuration() {
        val outer = event(id = "outer", start = at(10), durationMinutes = 120)
        val inner = event(id = "inner", start = at(10, 15), durationMinutes = 30)
        val conflict = hud(events = listOf(outer, inner)).detectConflicts().single()

        assertEquals("outer", conflict.firstEventId)
        assertEquals("inner", conflict.secondEventId)
        assertEquals(at(10, 15), conflict.overlapStartMs)
        assertEquals(at(10, 45), conflict.overlapEndMs)
        assertEquals(30, conflict.overlapMinutes)
    }

    @Test
    fun detectConflicts_identicalIntervals_usesIdTieBreak() {
        val b = event(id = "b", start = at(10), durationMinutes = 60)
        val a = event(id = "a", start = at(10), durationMinutes = 60)
        val conflict = hud(events = listOf(b, a)).detectConflicts().single()

        assertEquals("a", conflict.firstEventId)
        assertEquals("b", conflict.secondEventId)
        assertEquals(60, conflict.overlapMinutes)
    }

    @Test
    fun detectConflicts_threeWayOverlap_reportsAllPairsSorted() {
        val a = event(id = "a", start = at(10), durationMinutes = 180)
        val b = event(id = "b", start = at(10, 30), durationMinutes = 120)
        val c = event(id = "c", start = at(11), durationMinutes = 60)
        val conflicts = hud(events = listOf(c, a, b)).detectConflicts()

        assertEquals(3, conflicts.size)
        assertEquals(listOf("a", "b"), conflicts[0].let { listOf(it.firstEventId, it.secondEventId) })
        assertEquals(120, conflicts[0].overlapMinutes)
        assertEquals(listOf("a", "c"), conflicts[1].let { listOf(it.firstEventId, it.secondEventId) })
        assertEquals(60, conflicts[1].overlapMinutes)
        assertEquals(listOf("b", "c"), conflicts[2].let { listOf(it.firstEventId, it.secondEventId) })
        assertEquals(60, conflicts[2].overlapMinutes)
    }

    @Test
    fun detectConflicts_sortsByOverlapStartThenEventIds() {
        val c = event(id = "c", start = at(14), durationMinutes = 60)
        val d = event(id = "d", start = at(14, 30), durationMinutes = 60)
        val a = event(id = "a", start = at(10), durationMinutes = 60)
        val b = event(id = "b", start = at(10, 30), durationMinutes = 60)
        val conflicts = hud(events = listOf(c, d, b, a)).detectConflicts()

        assertEquals(2, conflicts.size)
        assertEquals(at(10, 30), conflicts[0].overlapStartMs)
        assertEquals(at(14, 30), conflicts[1].overlapStartMs)
    }

    @Test
    fun detectConflicts_ignoresAllDayCanceledAndZeroDurationEvents() {
        val events = listOf(
            event(id = "busy", start = at(10), durationMinutes = 60),
            event(id = "allDay", start = dayStart(), durationMinutes = 24 * 60, allDay = true),
            event(id = "canceled", start = at(10), durationMinutes = 60, canceled = true),
            event(id = "zero", start = at(10), durationMinutes = 0),
            event(id = "bad", start = at(10), end = at(9, 30)),
        )
        assertTrue(hud(events = events).detectConflicts().isEmpty())
    }

    @Test
    fun detectConflicts_companionMatchesHudEvents() {
        val events = listOf(
            event(id = "a", start = at(10), durationMinutes = 60),
            event(id = "b", start = at(10, 30), durationMinutes = 60),
        )
        val hud = hud(events = events)
        assertEquals(hud.detectConflicts(), SpatialCalendarAgendaHud.detectConflicts(events))
    }

    // -----------------------------------------------------------------------
    // Free-block finder
    // -----------------------------------------------------------------------

    @Test
    fun findFreeSlots_noEvents_returnsWholeWindow() {
        val blocks = hud().findFreeSlots(at(9), at(18))
        assertEquals(1, blocks.size)
        assertEquals(at(9), blocks[0].startMs)
        assertEquals(at(18), blocks[0].endMs)
        assertEquals(9 * 60, blocks[0].durationMinutes)
        assertEquals(9 * 60 * minuteMs, blocks[0].durationMs)
        assertTrue(blocks[0].fits(540))
        assertFalse(blocks[0].fits(541))
    }

    @Test
    fun findFreeSlots_returnsGapsAroundBusyBlocks() {
        val events = listOf(
            event(id = "m1", start = at(10), durationMinutes = 60),
            event(id = "m2", start = at(14), durationMinutes = 60),
        )
        val blocks = hud(events = events).findFreeSlots(at(9), at(18))
        assertEquals(
            listOf(at(9) to at(10), at(11) to at(14), at(15) to at(18)),
            ranges(blocks),
        )
        assertEquals(listOf(60, 180, 180), blocks.map { it.durationMinutes })
    }

    @Test
    fun findFreeSlots_mergesOverlappingAndTouchingBusyBlocks() {
        val events = listOf(
            event(id = "a", start = at(10), durationMinutes = 60),
            event(id = "b", start = at(10, 30), durationMinutes = 90),
            event(id = "c", start = at(12), durationMinutes = 60),
            event(id = "d", start = at(13), durationMinutes = 30),
        )
        val blocks = hud(events = events).findFreeSlots(at(9), at(18))
        assertEquals(listOf(at(9) to at(10), at(13, 30) to at(18)), ranges(blocks))
    }

    @Test
    fun findFreeSlots_respectsMinimumDurationInclusive() {
        val events = listOf(
            event(id = "a", start = at(10), durationMinutes = 60),
            event(id = "b", start = at(11, 15), durationMinutes = 45),
        )
        val min15 = hud(events = events).findFreeSlots(at(9), at(18), 15)
        assertEquals(
            listOf(at(9) to at(10), at(11) to at(11, 15), at(12) to at(18)),
            ranges(min15),
        )

        val min16 = hud(events = events).findFreeSlots(at(9), at(18), 16)
        assertEquals(listOf(at(9) to at(10), at(12) to at(18)), ranges(min16))

        val min61 = hud(events = events).findFreeSlots(at(9), at(18), 61)
        assertEquals(listOf(at(12) to at(18)), ranges(min61))
    }

    @Test
    fun findFreeSlots_clipsEventsToWindowAndIgnoresOutsideEvents() {
        val events = listOf(
            event(id = "before", start = at(7), durationMinutes = 60),
            event(id = "after", start = at(18), durationMinutes = 60),
            event(id = "early", start = at(8, 30), durationMinutes = 60),
            event(id = "late", start = at(17, 30), durationMinutes = 60),
        )
        val blocks = hud(events = events).findFreeSlots(at(9), at(18))
        assertEquals(listOf(at(9, 30) to at(17, 30)), ranges(blocks))
    }

    @Test
    fun findFreeSlots_eventSpanningWindow_returnsEmpty() {
        val events = listOf(event(id = "all", start = at(8), durationMinutes = 12 * 60))
        assertTrue(hud(events = events).findFreeSlots(at(9), at(18)).isEmpty())
    }

    @Test
    fun findFreeSlots_ignoresAllDayCanceledAndZeroDurationEvents() {
        val events = listOf(
            event(id = "allDay", start = at(9), durationMinutes = 9 * 60, allDay = true),
            event(id = "canceled", start = at(10), durationMinutes = 60, canceled = true),
            event(id = "zero", start = at(12), durationMinutes = 0),
        )
        val blocks = hud(events = events).findFreeSlots(at(9), at(18), 15)
        assertEquals(listOf(at(9) to at(18)), ranges(blocks))
    }

    @Test
    fun findFreeSlots_invalidWindow_returnsEmpty() {
        val h = hud()
        assertTrue(h.findFreeSlots(at(18), at(9), 15).isEmpty())
        assertTrue(h.findFreeSlots(at(9), at(9), 15).isEmpty())
        assertTrue(SpatialCalendarAgendaHud.findFreeSlots(emptyList(), at(12), at(11), 0).isEmpty())
    }

    @Test
    fun findFreeSlots_zeroOrNegativeMinimumAllowsAnyPositiveGap() {
        val events = listOf(
            event(id = "a", start = at(10), durationMinutes = 30),
            event(id = "b", start = at(10, 30), durationMinutes = 30),
        )
        val zeroMin = hud(events = events).findFreeSlots(at(9), at(18), 0)
        assertEquals(listOf(at(9) to at(10), at(11) to at(18)), ranges(zeroMin))

        val negativeMin = hud(events = events).findFreeSlots(at(9), at(18), -20)
        assertEquals(ranges(zeroMin), ranges(negativeMin))
    }

    @Test
    fun findFreeSlots_instanceUsesConfiguredDefaultMinimum() {
        val events = listOf(
            event(id = "a", start = at(10), durationMinutes = 60),
            event(id = "b", start = at(11, 20), durationMinutes = 40),
        )
        val h = hud(events = events, minFreeBlockMinutes = 30)

        val defaulted = h.findFreeSlots(at(9), at(18))
        assertEquals(listOf(at(9) to at(10), at(12) to at(18)), ranges(defaulted))

        val explicit = h.findFreeSlots(at(9), at(18), 15)
        assertEquals(
            listOf(at(9) to at(10), at(11) to at(11, 20), at(12) to at(18)),
            ranges(explicit),
        )
    }

    @Test
    fun findFreeSlots_companionMatchesInstance() {
        val events = listOf(event(id = "a", start = at(10), durationMinutes = 60))
        val h = hud(events = events)
        assertEquals(
            h.findFreeSlots(at(9), at(18), 20),
            SpatialCalendarAgendaHud.findFreeSlots(events, at(9), at(18), 20),
        )
    }

    // -----------------------------------------------------------------------
    // Current event, next event & snapshot countdown
    // -----------------------------------------------------------------------

    @Test
    fun currentEvent_tracksStartMidAndEndBoundaries() {
        val e = event(id = "e1", start = at(10), durationMinutes = 30)
        val h = hud(events = listOf(e))

        assertNull(h.currentEvent(at(9, 59)))
        assertEquals("e1", h.currentEvent(at(10))?.id)
        assertEquals("e1", h.currentEvent(at(10, 15))?.id)
        assertEquals("e1", h.currentEvent(at(10, 29))?.id)
        assertNull(h.currentEvent(at(10, 30)))
    }

    @Test
    fun currentEvent_prefersEarliestEndingWhenOverlapping() {
        val long = event(id = "long", start = at(10), durationMinutes = 120)
        val short = event(id = "short", start = at(10, 30), durationMinutes = 15)
        val h = hud(events = listOf(long, short))

        assertEquals("long", h.currentEvent(at(10, 15))?.id)
        assertEquals("short", h.currentEvent(at(10, 35))?.id)
        assertEquals("long", h.currentEvent(at(10, 50))?.id)
    }

    @Test
    fun currentEvent_ignoresAllDayCanceledAndZeroDuration() {
        val events = listOf(
            event(id = "allDay", start = dayStart(), durationMinutes = 24 * 60, allDay = true),
            event(id = "canceled", start = at(10), durationMinutes = 60, canceled = true),
            event(id = "zero", start = at(10), durationMinutes = 0),
        )
        assertNull(hud(events = events).currentEvent(at(10, 15)))
    }

    @Test
    fun nextEvent_skipsPastAndActiveEvents() {
        val past = event(id = "past", start = at(8), durationMinutes = 30)
        val active = event(id = "active", start = at(9, 30), durationMinutes = 60)
        val next = event(id = "next", start = at(10, 30), durationMinutes = 30)
        val later = event(id = "later", start = at(12), durationMinutes = 30)
        val h = hud(events = listOf(later, next, active, past))

        assertEquals("next", h.nextEvent(at(10))?.id)
        assertEquals("later", h.nextEvent(at(11))?.id)
        assertNull(h.nextEvent(at(13)))
    }

    @Test
    fun nextEvent_eventStartingExactlyNowIsCurrentNotNext() {
        val e = event(id = "e1", start = at(10), durationMinutes = 30)
        val h = hud(events = listOf(e))

        assertEquals("e1", h.currentEvent(at(10))?.id)
        assertNull(h.nextEvent(at(10)))
        assertEquals("e1", h.nextEvent(at(10) - 1_000L)?.id)
    }

    @Test
    fun nextEvent_tieBreaksByEndTimeThenId() {
        val laterEnd = event(id = "a", start = at(11), durationMinutes = 60)
        val earlierEndB = event(id = "b", start = at(11), durationMinutes = 30)
        val earlierEndA = event(id = "a", start = at(11), durationMinutes = 30)
        val h = hud(events = listOf(laterEnd, earlierEndB))

        assertEquals("b", h.nextEvent(at(10))?.id)

        val h2 = hud(events = listOf(earlierEndB, earlierEndA))
        assertEquals("a", h2.nextEvent(at(10))?.id)
    }

    @Test
    fun snapshot_noEvents_clearLabels() {
        val snapshot = hud(nowMs = at(10)).snapshot()
        assertNull(snapshot.currentEvent)
        assertNull(snapshot.nextEvent)
        assertNull(snapshot.nextEventStartsInMs)
        assertNull(snapshot.nextEventStartsInMinutes)
        assertEquals("No upcoming events", snapshot.nextEventCountdownLabel)
        assertEquals("No upcoming events", snapshot.countdownBadge)
        assertEquals("Agenda clear", snapshot.stripHeadline)
        assertEquals("Free now · until 24:00", snapshot.stripSecondaryLine)
        assertFalse(snapshot.hasCurrentEvent)
        assertFalse(snapshot.hasNextEvent)
        assertFalse(snapshot.hasConflicts)
        assertNull(snapshot.spatialSuggestion)
        assertEquals(at(10), snapshot.generatedAtMs)
    }

    @Test
    fun snapshot_currentEventProgressAndHeadline() {
        val e = event(id = "deep", title = "Deep Work", start = at(10), durationMinutes = 40, kind = AgendaEventKind.DEEP_WORK)
        val snapshot = hud(events = listOf(e), nowMs = at(10, 10)).snapshot()

        assertEquals("deep", snapshot.currentEvent?.id)
        assertEquals(250, snapshot.currentEventProgressPermille)
        assertEquals("Now · Deep Work · until 10:40", snapshot.stripHeadline)
        assertTrue(snapshot.hasCurrentEvent)
        assertNull(snapshot.nextEvent)
        assertNull(snapshot.nextEventStartsInMs)
        assertNull(snapshot.nextEventStartsInMinutes)
        assertEquals("No upcoming events", snapshot.nextEventCountdownLabel)
        assertEquals("", snapshot.stripSecondaryLine)
    }

    @Test
    fun snapshot_nextEventCountdownMinutesRoundsUp() {
        val next = event(id = "standup", title = "Standup", start = at(10), durationMinutes = 30)
        val snapshot = hud(events = listOf(next), nowMs = at(9, 52)).snapshot()

        assertNull(snapshot.currentEvent)
        assertEquals("standup", snapshot.nextEvent?.id)
        assertEquals(8 * minuteMs, snapshot.nextEventStartsInMs)
        assertEquals(8, snapshot.nextEventStartsInMinutes)
        assertEquals("Standup in 8 min", snapshot.nextEventCountdownLabel)
        assertEquals("Next · Standup · 10:00 · in 8 min", snapshot.stripHeadline)
        assertEquals("", snapshot.stripSecondaryLine)
    }

    @Test
    fun snapshot_countdownSubMinuteAndSecondRounding() {
        val next = event(id = "standup", title = "Standup", start = at(10), durationMinutes = 30)

        val halfMinute = hud(events = listOf(next), nowMs = at(10) - 30_000L).snapshot()
        assertEquals(30_000L, halfMinute.nextEventStartsInMs)
        assertEquals(1, halfMinute.nextEventStartsInMinutes)
        assertEquals("Standup in <1 min", halfMinute.nextEventCountdownLabel)

        val sixtyOneSeconds = hud(events = listOf(next), nowMs = at(10) - 61_000L).snapshot()
        assertEquals(2, sixtyOneSeconds.nextEventStartsInMinutes)
        assertEquals("Standup in 2 min", sixtyOneSeconds.nextEventCountdownLabel)

        val exactMinute = hud(events = listOf(next), nowMs = at(10) - minuteMs).snapshot()
        assertEquals(1, exactMinute.nextEventStartsInMinutes)
        assertEquals("Standup in 1 min", exactMinute.nextEventCountdownLabel)
    }

    @Test
    fun snapshot_countdownFormatsHoursAndMinutes() {
        val ninetyMinutesOut = event(id = "e1", title = "Review", start = at(9, 30), durationMinutes = 30)
        val snap1 = hud(events = listOf(ninetyMinutesOut), nowMs = at(8)).snapshot()
        assertEquals(90, snap1.nextEventStartsInMinutes)
        assertEquals("Review in 1h 30m", snap1.nextEventCountdownLabel)

        val twoHoursOut = event(id = "e2", title = "Demo", start = at(10), durationMinutes = 30)
        val snap2 = hud(events = listOf(twoHoursOut), nowMs = at(8)).snapshot()
        assertEquals(120, snap2.nextEventStartsInMinutes)
        assertEquals("Demo in 2h", snap2.nextEventCountdownLabel)
    }

    @Test
    fun snapshot_currentEventEndingAtMidnight_formatsUntil24() {
        val e = event(id = "late", title = "Night Shift", start = at(23), end = dayStart(11), kind = AgendaEventKind.DEEP_WORK)
        val snapshot = hud(events = listOf(e), nowMs = at(23, 30)).snapshot()

        assertEquals("Now · Night Shift · until 24:00", snapshot.stripHeadline)
        assertEquals(500, snapshot.currentEventProgressPermille)
    }

    @Test
    fun snapshot_currentAndNextEventSecondaryLineShowsNext() {
        val current = event(id = "c", title = "Current", start = at(10), durationMinutes = 60)
        val next = event(id = "n", title = "Next Up", start = at(11), durationMinutes = 30)
        val snapshot = hud(events = listOf(current, next), nowMs = at(10, 15)).snapshot()

        assertEquals("c", snapshot.currentEvent?.id)
        assertEquals("n", snapshot.nextEvent?.id)
        assertEquals(45, snapshot.nextEventStartsInMinutes)
        assertEquals("Next Up in 45 min", snapshot.nextEventCountdownLabel)
        assertEquals("Now · Current · until 11:00", snapshot.stripHeadline)
        assertEquals("Next · Next Up · 11:00 · in 45 min", snapshot.stripSecondaryLine)
    }

    @Test
    fun snapshot_freeSlotsStartFromNow() {
        val e = event(id = "m1", start = at(10), durationMinutes = 60)
        val h = hud(events = listOf(e), nowMs = at(10, 30))
        val snapshot = h.snapshot()

        assertEquals(1, snapshot.freeSlots.size)
        assertEquals(at(11), snapshot.freeSlots[0].startMs)
        assertEquals(dayStart(11), snapshot.freeSlots[0].endMs)
        assertEquals(13 * 60, snapshot.freeSlots[0].durationMinutes)

        // Direct finder is independent of "now".
        val wholeDayBlocks = h.findFreeSlots(at(9), dayStart(11), 15)
        assertEquals(listOf(at(9) to at(10), at(11) to dayStart(11)), ranges(wholeDayBlocks))
    }

    @Test
    fun snapshot_eventsAreSortedAndDeduplicatedByConstructorNormalization() {
        val events = listOf(
            event(id = "c", start = at(10), durationMinutes = 30),
            event(id = "a", start = at(9), durationMinutes = 30),
            event(id = "b", start = at(10), durationMinutes = 30),
        )
        val snapshot = hud(events = events).snapshot()
        assertEquals(listOf("a", "b", "c"), snapshot.events.map { it.id })
    }

    @Test
    fun snapshot_allDayEventsAreBanneredButNeverBusy() {
        val allDay = event(
            id = "holiday",
            title = "Holiday",
            start = dayStart(10),
            durationMinutes = 24 * 60,
            kind = AgendaEventKind.PERSONAL,
            allDay = true,
        )
        val nextDay = event(
            id = "tomorrow",
            title = "Tomorrow",
            start = dayStart(11),
            durationMinutes = 24 * 60,
            allDay = true,
        )
        val snapshot = hud(events = listOf(allDay, nextDay), nowMs = at(10)).snapshot()

        assertEquals(listOf("holiday"), snapshot.allDayEvents.map { it.id })
        assertEquals("All day: Holiday", snapshot.allDayBanner)
        assertEquals("All day: Holiday", snapshot.stripSecondaryLine)
        assertNull(snapshot.currentEvent)
        assertNull(snapshot.nextEvent)
        assertEquals(at(10), snapshot.freeSlots.single().startMs)
        assertEquals(dayStart(11), snapshot.freeSlots.single().endMs)
    }

    @Test
    fun snapshot_canceledAllDayEventIsExcluded() {
        val canceledAllDay = event(
            id = "canceled",
            title = "Canceled Holiday",
            start = dayStart(),
            durationMinutes = 24 * 60,
            allDay = true,
            canceled = true,
        )
        val snapshot = hud(events = listOf(canceledAllDay), nowMs = at(10)).snapshot()
        assertTrue(snapshot.allDayEvents.isEmpty())
        assertNull(snapshot.allDayBanner)
    }

    @Test
    fun snapshot_conflictSecondaryLineTakesPriorityOverAllDay() {
        val allDay = event(id = "h", title = "Holiday", start = dayStart(), durationMinutes = 24 * 60, allDay = true)
        val a = event(id = "a", title = "Alpha", start = at(10), durationMinutes = 60)
        val b = event(id = "b", title = "Beta", start = at(10, 30), durationMinutes = 60)
        val snapshot = hud(events = listOf(allDay, a, b), nowMs = at(10, 15)).snapshot()

        assertEquals(1, snapshot.conflicts.size)
        assertEquals("Conflict · Alpha × Beta", snapshot.stripSecondaryLine)
        assertTrue(snapshot.hasConflicts)
        assertEquals("Now · Alpha · until 11:00", snapshot.stripHeadline)
    }

    @Test
    fun snapshot_multipleConflictsPrefixIncludesCount() {
        val events = listOf(
            event(id = "a", title = "A", start = at(10), durationMinutes = 60),
            event(id = "b", title = "B", start = at(10, 15), durationMinutes = 60),
            event(id = "c", title = "C", start = at(10, 30), durationMinutes = 60),
        )
        val snapshot = hud(events = events, nowMs = at(10, 5)).snapshot()
        assertEquals(3, snapshot.conflicts.size)
        assertTrue(snapshot.stripSecondaryLine.startsWith("3 conflicts · "))
    }

    @Test
    fun snapshot_dayBoundsRespectProvidedZoneId() {
        val zone = ZoneOffset.ofHours(-5)
        val now = Instant.parse("2026-03-10T02:00:00Z").toEpochMilli() // Mar 9 21:00 local
        val h = hud(nowMs = now, zoneId = zone)
        val snapshot = h.snapshot()

        assertEquals(Instant.parse("2026-03-09T05:00:00Z").toEpochMilli(), snapshot.dayStartMs)
        assertEquals(Instant.parse("2026-03-10T05:00:00Z").toEpochMilli(), snapshot.dayEndMs)
    }

    @Test
    fun snapshot_atLocalMidnight_hasFullDayFree() {
        val snapshot = hud(nowMs = dayStart(10)).snapshot()
        assertEquals(dayStart(10), snapshot.dayStartMs)
        assertEquals(dayStart(11), snapshot.dayEndMs)
        assertEquals(dayStart(10), snapshot.freeSlots.single().startMs)
        assertEquals(dayStart(11), snapshot.freeSlots.single().endMs)
        assertEquals(24 * 60, snapshot.freeSlots.single().durationMinutes)
    }

    // -----------------------------------------------------------------------
    // Spatial-mode suggestions
    // -----------------------------------------------------------------------

    @Test
    fun suggestSpatialMode_activeDeepWork_suggestsFocusPod() {
        val deep = event(
            id = "deep-1",
            title = "Deep Work",
            start = at(10),
            durationMinutes = 90,
            kind = AgendaEventKind.DEEP_WORK,
        )
        val suggestion = hud(events = listOf(deep), nowMs = at(10, 15)).suggestSpatialMode()

        assertNotNull(suggestion)
        suggestion!!
        assertEquals("deep-1", suggestion.eventId)
        assertEquals("Deep Work", suggestion.eventTitle)
        assertEquals(AuraMode.FOCUS_POD, suggestion.mode)
        assertEquals("focus_pod", suggestion.modeWire)
        assertTrue(suggestion.isFocusPod)
        assertTrue(suggestion.dndEnabled)
        assertEquals(AuraMode.FOCUS_POD.defaultDimming, suggestion.dimLevel)
        assertEquals(3, suggestion.dimLevel)
        assertTrue(suggestion.activeNow)
        assertNull(suggestion.startsInMs)
        assertTrue(suggestion.reason.contains("focus_pod"))
        assertTrue(suggestion.reason.contains("in progress"))
    }

    @Test
    fun suggestSpatialMode_activeMeeting_enablesDnd() {
        val meeting = event(id = "m-1", title = "Standup", start = at(10), durationMinutes = 30, kind = AgendaEventKind.MEETING)
        val suggestion = hud(events = listOf(meeting), nowMs = at(10, 10)).suggestSpatialMode()!!

        assertEquals("m-1", suggestion.eventId)
        assertEquals(AuraMode.COMMAND_CENTER, suggestion.mode)
        assertFalse(suggestion.isFocusPod)
        assertTrue(suggestion.dndEnabled)
        assertEquals(SpatialCalendarAgendaHud.MEETING_DIM_LEVEL, suggestion.dimLevel)
        assertTrue(suggestion.activeNow)
        assertTrue(suggestion.reason.contains("DND"))
    }

    @Test
    fun suggestSpatialMode_activeVideoCall_setsDimLevelTwoAndDnd() {
        val call = event(id = "v-1", title = "Client Call", start = at(10), durationMinutes = 30, kind = AgendaEventKind.VIDEO_CALL)
        val suggestion = hud(events = listOf(call), nowMs = at(10, 15)).suggestSpatialMode()!!

        assertEquals(AuraMode.COMMAND_CENTER, suggestion.mode)
        assertTrue(suggestion.dndEnabled)
        assertEquals(2, suggestion.dimLevel)
        assertEquals(SpatialCalendarAgendaHud.VIDEO_CALL_DIM_LEVEL, suggestion.dimLevel)
        assertTrue(suggestion.activeNow)
        assertTrue(suggestion.reason.contains("Video call"))
        assertTrue(suggestion.reason.contains("dim level 2"))
    }

    @Test
    fun suggestSpatialMode_videoCallFlagOrKindTriggersVideoRules() {
        val meetingWithFlag = event(
            id = "flagged",
            title = "Flagged Call",
            start = at(10),
            durationMinutes = 30,
            kind = AgendaEventKind.MEETING,
            isVideoCall = true,
        )
        val suggestion1 = hud(events = listOf(meetingWithFlag), nowMs = at(10, 10)).suggestSpatialMode()!!
        assertEquals(2, suggestion1.dimLevel)
        assertTrue(suggestion1.dndEnabled)
        assertTrue(suggestion1.reason.contains("Video call"))

        val videoKindWithoutFlag = event(
            id = "kind",
            title = "Kind Call",
            start = at(10),
            durationMinutes = 30,
            kind = AgendaEventKind.VIDEO_CALL,
            isVideoCall = false,
        )
        val suggestion2 = hud(events = listOf(videoKindWithoutFlag), nowMs = at(10, 10)).suggestSpatialMode()!!
        assertEquals(2, suggestion2.dimLevel)
        assertTrue(suggestion2.reason.contains("Video call"))
    }

    @Test
    fun suggestSpatialMode_upcomingDeepWorkWithinLeadWindow_suggestsFocusPod() {
        val deep = event(id = "deep-2", title = "Write Spec", start = at(10), durationMinutes = 60, kind = AgendaEventKind.DEEP_WORK)
        val suggestion = hud(events = listOf(deep), nowMs = at(9, 55)).suggestSpatialMode()!!

        assertEquals("deep-2", suggestion.eventId)
        assertEquals(AuraMode.FOCUS_POD, suggestion.mode)
        assertTrue(suggestion.dndEnabled)
        assertEquals(3, suggestion.dimLevel)
        assertFalse(suggestion.activeNow)
        assertEquals(5 * minuteMs, suggestion.startsInMs)
        assertTrue(suggestion.reason.contains("starts in 5 min"))
        assertTrue(suggestion.reason.contains("focus_pod"))
    }

    @Test
    fun suggestSpatialMode_upcomingMeetingWithinLeadWindow_enablesDnd() {
        val meeting = event(id = "m-2", title = "Sync", start = at(10), durationMinutes = 30, kind = AgendaEventKind.MEETING)
        val suggestion = hud(events = listOf(meeting), nowMs = at(9, 57)).suggestSpatialMode()!!

        assertEquals(AuraMode.COMMAND_CENTER, suggestion.mode)
        assertTrue(suggestion.dndEnabled)
        assertEquals(1, suggestion.dimLevel)
        assertFalse(suggestion.activeNow)
        assertEquals(3 * minuteMs, suggestion.startsInMs)
        assertTrue(suggestion.reason.contains("starts in 3 min"))
    }

    @Test
    fun suggestSpatialMode_upcomingVideoCallWithinLeadWindow_setsDimLevelTwo() {
        val call = event(id = "v-2", title = "Interview", start = at(10), durationMinutes = 45, kind = AgendaEventKind.VIDEO_CALL)
        val suggestion = hud(events = listOf(call), nowMs = at(9, 50)).suggestSpatialMode()!!

        assertEquals(2, suggestion.dimLevel)
        assertTrue(suggestion.dndEnabled)
        assertFalse(suggestion.activeNow)
        assertEquals(10 * minuteMs, suggestion.startsInMs)
        assertTrue(suggestion.reason.contains("starts in 10 min"))
    }

    @Test
    fun suggestSpatialMode_beyondLeadWindow_returnsNull() {
        val deep = event(id = "deep", title = "Deep Work", start = at(10), durationMinutes = 60, kind = AgendaEventKind.DEEP_WORK)
        val h = hud(events = listOf(deep), nowMs = at(9, 49))
        assertNull(h.suggestSpatialMode())

        // Exactly on the 10-minute boundary is included.
        val atBoundary = hud(events = listOf(deep), nowMs = at(9, 50)).suggestSpatialMode()
        assertNotNull(atBoundary)
        assertEquals(10 * minuteMs, atBoundary!!.startsInMs)
    }

    @Test
    fun suggestSpatialMode_customLeadWindowIsHonored() {
        val deep = event(id = "deep", title = "Deep Work", start = at(10), durationMinutes = 60, kind = AgendaEventKind.DEEP_WORK)

        val wide = hud(events = listOf(deep), nowMs = at(9, 30), suggestionLeadMinutes = 30).suggestSpatialMode()
        assertNotNull(wide)
        assertEquals(30 * minuteMs, wide!!.startsInMs)

        val narrow = hud(events = listOf(deep), nowMs = at(9, 30), suggestionLeadMinutes = 29)
        assertNull(narrow.suggestSpatialMode())

        val zeroLeadUpcoming = hud(events = listOf(deep), nowMs = at(9, 59), suggestionLeadMinutes = 0)
        assertNull(zeroLeadUpcoming.suggestSpatialMode())

        val zeroLeadActive = hud(events = listOf(deep), nowMs = at(10, 5), suggestionLeadMinutes = 0)
        assertNotNull(zeroLeadActive.suggestSpatialMode())
    }

    @Test
    fun suggestSpatialMode_ignoresNonActionableAndNonBusyEvents() {
        val events = listOf(
            event(id = "allDay", title = "Holiday", start = dayStart(), durationMinutes = 24 * 60, kind = AgendaEventKind.MEETING, allDay = true),
            event(id = "canceled", title = "Canceled Focus", start = at(10), durationMinutes = 60, kind = AgendaEventKind.DEEP_WORK, canceled = true),
            event(id = "personal", title = "Lunch", start = at(10), durationMinutes = 60, kind = AgendaEventKind.PERSONAL),
            event(id = "break", title = "Break", start = at(10), durationMinutes = 30, kind = AgendaEventKind.BREAK),
            event(id = "task", title = "Errands", start = at(10), durationMinutes = 30, kind = AgendaEventKind.TASK),
            event(id = "zero", title = "Zero Call", start = at(10), durationMinutes = 0, kind = AgendaEventKind.VIDEO_CALL),
        )
        assertNull(hud(events = events, nowMs = at(10, 15)).suggestSpatialMode())
    }

    @Test
    fun suggestSpatialMode_activePriorityPrefersVideoCallThenMeetingThenDeepWork() {
        val video = event(id = "v", title = "Call", start = at(10), durationMinutes = 30, kind = AgendaEventKind.VIDEO_CALL)
        val meeting = event(id = "m", title = "Meeting", start = at(10), durationMinutes = 45, kind = AgendaEventKind.MEETING)
        val deep = event(id = "d", title = "Deep", start = at(10), durationMinutes = 60, kind = AgendaEventKind.DEEP_WORK)

        val allThree = hud(events = listOf(deep, meeting, video), nowMs = at(10, 15)).suggestSpatialMode()!!
        assertEquals("v", allThree.eventId)
        assertEquals(2, allThree.dimLevel)

        val meetingAndDeep = hud(events = listOf(deep, meeting), nowMs = at(10, 15)).suggestSpatialMode()!!
        assertEquals("m", meetingAndDeep.eventId)
        assertTrue(meetingAndDeep.dndEnabled)
        assertEquals(1, meetingAndDeep.dimLevel)

        val deepOnly = hud(events = listOf(deep), nowMs = at(10, 15)).suggestSpatialMode()!!
        assertEquals("d", deepOnly.eventId)
        assertEquals(AuraMode.FOCUS_POD, deepOnly.mode)
    }

    @Test
    fun suggestSpatialMode_activePersonalFallsThroughToUpcomingActionable() {
        val personal = event(id = "lunch", title = "Lunch", start = at(9, 30), durationMinutes = 60, kind = AgendaEventKind.PERSONAL)
        val deep = event(id = "deep", title = "Deep Work", start = at(10, 5), durationMinutes = 60, kind = AgendaEventKind.DEEP_WORK)
        val suggestion = hud(events = listOf(personal, deep), nowMs = at(10)).suggestSpatialMode()!!

        assertEquals("deep", suggestion.eventId)
        assertFalse(suggestion.activeNow)
        assertEquals(5 * minuteMs, suggestion.startsInMs)
        assertEquals(AuraMode.FOCUS_POD, suggestion.mode)
    }

    @Test
    fun suggestSpatialMode_upcomingOrdersByStartThenPriority() {
        val deepLater = event(id = "deep", title = "Deep", start = at(10, 5), durationMinutes = 60, kind = AgendaEventKind.DEEP_WORK)
        val videoLater = event(id = "video", title = "Call", start = at(10, 8), durationMinutes = 30, kind = AgendaEventKind.VIDEO_CALL)

        val soonerWins = hud(events = listOf(videoLater, deepLater), nowMs = at(10)).suggestSpatialMode()!!
        assertEquals("deep", soonerWins.eventId)
        assertEquals(AuraMode.FOCUS_POD, soonerWins.mode)

        val videoSameStart = videoLater.copy(
            id = "video-same",
            startMs = deepLater.startMs,
            endMs = deepLater.startMs + 30 * minuteMs,
        )
        val priorityWins = hud(events = listOf(deepLater, videoSameStart), nowMs = at(10)).suggestSpatialMode()!!
        assertEquals("video-same", priorityWins.eventId)
        assertEquals(2, priorityWins.dimLevel)
    }

    @Test
    fun suggestSpatialMode_afterActiveEnds_usesNextWithinLead() {
        val deep = event(id = "deep", title = "Deep", start = at(9), durationMinutes = 60, kind = AgendaEventKind.DEEP_WORK)
        val call = event(id = "call", title = "Call", start = at(10, 5), durationMinutes = 30, kind = AgendaEventKind.VIDEO_CALL)
        val suggestion = hud(events = listOf(deep, call), nowMs = at(10)).suggestSpatialMode()!!

        assertEquals("call", suggestion.eventId)
        assertFalse(suggestion.activeNow)
        assertEquals(5 * minuteMs, suggestion.startsInMs)
        assertEquals(2, suggestion.dimLevel)
    }

    @Test
    fun snapshot_embedsSpatialSuggestion() {
        val deep = event(id = "d", title = "Deep Work", start = at(10), durationMinutes = 60, kind = AgendaEventKind.DEEP_WORK)
        val snapshot = hud(events = listOf(deep), nowMs = at(10, 15)).snapshot()

        assertNotNull(snapshot.spatialSuggestion)
        assertEquals("d", snapshot.spatialSuggestion!!.eventId)
        assertEquals("focus_pod", snapshot.spatialSuggestion!!.modeWire)
    }

    // -----------------------------------------------------------------------
    // Peripheral anchoring & center-clear optics
    // -----------------------------------------------------------------------

    @Test
    fun optics_topRightAnchor_isPeripheralAndCenterClear() {
        val pose = AgendaHudOptics.pose(AgendaHudAnchor.TOP_RIGHT)
        assertTrue(pose.isInFront)
        assertTrue(pose.x > 0f)
        assertTrue(pose.y > 0f)
        assertTrue(pose.z > 0f)
        assertEquals(18f, pose.azimuthDeg, 0.01f)
        assertEquals(11f, pose.elevationDeg, 0.01f)
        assertEquals(AgendaHudOptics.WIDTH_METERS, pose.widthMeters, 0.0001f)
        assertEquals(AgendaHudOptics.ASPECT_RATIO, pose.aspectRatio, 0.0001f)
        assertEquals(AgendaHudOptics.CURVE_DEG, pose.curveDeg, 0.0001f)
        assertTrue(AgendaHudOptics.isCenterClear(pose))
        assertTrue(AgendaHudOptics.isPeripheral(pose))
        assertTrue(AgendaHudOptics.horizontalHalfAngleDeg(pose) > 0f)
        assertTrue(AgendaHudOptics.verticalHalfAngleDeg(pose) > 0f)
        val leftEdge = pose.azimuthDeg - AgendaHudOptics.horizontalHalfAngleDeg(pose)
        assertTrue(leftEdge > AgendaHudOptics.CENTER_CLEAR_HALF_YAW_DEG)
    }

    @Test
    fun optics_topLeftAnchor_mirrorsYawAndStaysCenterClear() {
        val pose = AgendaHudOptics.pose(AgendaHudAnchor.TOP_LEFT)
        assertTrue(pose.isInFront)
        assertTrue(pose.x < 0f)
        assertTrue(pose.y > 0f)
        assertEquals(-18f, pose.azimuthDeg, 0.01f)
        assertEquals(11f, pose.elevationDeg, 0.01f)
        assertTrue(AgendaHudOptics.isCenterClear(pose))
        assertTrue(AgendaHudOptics.isPeripheral(pose))
    }

    @Test
    fun optics_centerPose_isNotCenterClear() {
        val center = SpatialPose(x = 0f, y = 0f, z = 2f, widthMeters = 0.44f, aspectRatio = 3.6f)
        assertTrue(center.isInFront)
        assertFalse(AgendaHudOptics.isCenterClear(center))
        assertFalse(AgendaHudOptics.isPeripheral(center))
    }

    @Test
    fun optics_separationOnEitherAxisKeepsCenterClear() {
        val levelRight = SpatialPose.fromSpherical(
            yawDeg = 18f,
            elevationDeg = 0f,
            radiusMeters = AgendaHudOptics.DISTANCE_METERS,
            widthMeters = AgendaHudOptics.WIDTH_METERS,
            aspectRatio = AgendaHudOptics.ASPECT_RATIO,
            curveDeg = AgendaHudOptics.CURVE_DEG,
        )
        assertTrue(AgendaHudOptics.isCenterClear(levelRight))
        assertTrue(AgendaHudOptics.isPeripheral(levelRight))

        val overhead = SpatialPose.fromSpherical(
            yawDeg = 0f,
            elevationDeg = 11f,
            radiusMeters = AgendaHudOptics.DISTANCE_METERS,
            widthMeters = AgendaHudOptics.WIDTH_METERS,
            aspectRatio = AgendaHudOptics.ASPECT_RATIO,
            curveDeg = AgendaHudOptics.CURVE_DEG,
        )
        assertTrue(AgendaHudOptics.isCenterClear(overhead))
        assertTrue(AgendaHudOptics.isPeripheral(overhead))

        // A strip this close to center intrudes into both corridors.
        val intruding = SpatialPose.fromSpherical(
            yawDeg = 9f,
            elevationDeg = 2f,
            radiusMeters = AgendaHudOptics.DISTANCE_METERS,
            widthMeters = AgendaHudOptics.WIDTH_METERS,
            aspectRatio = AgendaHudOptics.ASPECT_RATIO,
            curveDeg = AgendaHudOptics.CURVE_DEG,
        )
        assertFalse(AgendaHudOptics.isCenterClear(intruding))
    }

    @Test
    fun optics_poseBehindOrAtOrigin_isNotCenterClear() {
        val behind = SpatialPose(x = 0.5f, y = 0.5f, z = -1f)
        assertFalse(behind.isInFront)
        assertFalse(AgendaHudOptics.isCenterClear(behind))
        assertFalse(AgendaHudOptics.isPeripheral(behind))

        val origin = SpatialPose(x = 0f, y = 0f, z = 0f)
        assertFalse(AgendaHudOptics.isCenterClear(origin))
        assertFalse(AgendaHudOptics.isPeripheral(origin))
        assertEquals(90f, AgendaHudOptics.horizontalHalfAngleDeg(origin), 0.001f)
        assertEquals(90f, AgendaHudOptics.verticalHalfAngleDeg(origin), 0.001f)
    }

    @Test
    fun snapshot_defaultsToTopRightPeripheralAnchor() {
        val snapshot = hud(nowMs = at(10)).snapshot()
        assertEquals(AgendaHudAnchor.TOP_RIGHT, snapshot.anchor)
        assertEquals(AgendaHudOptics.pose(AgendaHudAnchor.TOP_RIGHT), snapshot.pose)
        assertTrue(snapshot.centerClear)
        assertTrue(snapshot.isPeripheralSafe)
        assertEquals(AgendaHudOptics.DEFAULT_ANCHOR, snapshot.anchor)
    }

    @Test
    fun snapshot_customAnchorOverridesAndPerCallAnchorDoesNotMutateHud() {
        val h = hud(nowMs = at(10), anchor = AgendaHudAnchor.TOP_LEFT)
        val defaultSnapshot = h.snapshot()
        assertEquals(AgendaHudAnchor.TOP_LEFT, defaultSnapshot.anchor)
        assertEquals(AgendaHudOptics.pose(AgendaHudAnchor.TOP_LEFT), defaultSnapshot.pose)
        assertTrue(defaultSnapshot.centerClear)

        val override = h.snapshot(anchor = AgendaHudAnchor.TOP_RIGHT)
        assertEquals(AgendaHudAnchor.TOP_RIGHT, override.anchor)
        assertEquals(AgendaHudOptics.pose(AgendaHudAnchor.TOP_RIGHT), override.pose)
        assertTrue(override.centerClear)

        assertEquals(AgendaHudAnchor.TOP_LEFT, h.snapshot().anchor)
    }

    @Test
    fun snapshot_isPeripheralSafeRequiresCenterClearAndFrontFacingPose() {
        assertFalse(AgendaHudSnapshot(centerClear = false).isPeripheralSafe)
        assertFalse(AgendaHudSnapshot(pose = SpatialPose(x = 0f, y = 0f, z = -1f)).isPeripheralSafe)
        assertTrue(AgendaHudSnapshot().isPeripheralSafe)
    }

    @Test
    fun snapshot_defaultPoseMatchesTopRightOptics() {
        val defaults = AgendaHudSnapshot()
        assertEquals(AgendaHudAnchor.TOP_RIGHT, defaults.anchor)
        assertEquals(AgendaHudOptics.pose(AgendaHudAnchor.TOP_RIGHT), defaults.pose)
        assertTrue(defaults.centerClear)
        assertEquals("No upcoming events", defaults.nextEventCountdownLabel)
        assertEquals("Agenda clear", defaults.stripHeadline)
        assertFalse(defaults.hasCurrentEvent)
        assertFalse(defaults.hasNextEvent)
        assertFalse(defaults.hasConflicts)
    }

    // -----------------------------------------------------------------------
    // Snapshot serialization
    // -----------------------------------------------------------------------

    @Test
    fun codec_richSnapshotRoundTripsThroughJson() {
        val allDay = event(
            id = "holiday",
            title = "Holiday",
            start = dayStart(),
            durationMinutes = 24 * 60,
            kind = AgendaEventKind.PERSONAL,
            allDay = true,
        )
        val deep = event(id = "deep", title = "Deep Work", start = at(10), durationMinutes = 60, kind = AgendaEventKind.DEEP_WORK)
        val overlap = event(id = "overlap", title = "Review", start = at(10, 30), durationMinutes = 45, kind = AgendaEventKind.MEETING)
        val next = event(id = "next", title = "Standup", start = at(11, 30), durationMinutes = 30, kind = AgendaEventKind.VIDEO_CALL)
        val snapshot = hud(
            events = listOf(allDay, deep, overlap, next),
            nowMs = at(10, 15),
        ).snapshot()

        assertEquals(1, snapshot.conflicts.size)
        assertNotNull(snapshot.currentEvent)
        assertNotNull(snapshot.nextEvent)
        assertNotNull(snapshot.spatialSuggestion)
        assertEquals("focus_pod", snapshot.spatialSuggestion!!.modeWire)

        val encoded = AgendaHudCodec.encode(snapshot)
        assertTrue(encoded.contains("\"top_right\""))
        assertTrue(encoded.contains("\"focus_pod\""))
        assertTrue(encoded.contains("\"deep_work\""))
        assertTrue(encoded.contains("\"anchor\""))

        val decoded = AgendaHudCodec.decode(encoded)
        assertEquals(snapshot, decoded)
        assertEquals(snapshot.pose, decoded.pose)
        assertEquals(snapshot.spatialSuggestion, decoded.spatialSuggestion)
        assertEquals(snapshot.conflicts, decoded.conflicts)
        assertEquals(snapshot.freeSlots, decoded.freeSlots)
    }

    @Test
    fun codec_prettyEncodingRoundTrips() {
        val snapshot = hud(
            events = listOf(event(id = "a", start = at(10), durationMinutes = 30)),
            nowMs = at(9, 50),
        ).snapshot()
        val pretty = AgendaHudCodec.encode(snapshot, prettyPrint = true)
        assertTrue(pretty.contains("\n"))
        assertEquals(snapshot, AgendaHudCodec.decode(pretty))
    }

    @Test
    fun codec_decodeMinimalJson_usesDefaults() {
        val decoded = AgendaHudCodec.decode("{}")
        assertEquals(AgendaHudSnapshot(), decoded)
        assertEquals(AgendaHudAnchor.TOP_RIGHT, decoded.anchor)
        assertEquals(AgendaHudOptics.pose(AgendaHudAnchor.TOP_RIGHT), decoded.pose)
        assertTrue(decoded.centerClear)
        assertTrue(decoded.isPeripheralSafe)
    }

    @Test
    fun codec_ignoresUnknownKeys() {
        val decoded = AgendaHudCodec.decode(
            """{"unknownField": 42, "anchor": "top_left", "generatedAtMs": 123}""",
        )
        assertEquals(AgendaHudAnchor.TOP_LEFT, decoded.anchor)
        assertEquals(123L, decoded.generatedAtMs)
        assertTrue(decoded.events.isEmpty())
    }

    @Test
    fun codec_usesSerialNamesForEnumFields() {
        val suggestion = AgendaSpatialSuggestion(
            eventId = "e",
            eventTitle = "Write",
            mode = AuraMode.FOCUS_POD,
            dndEnabled = true,
            dimLevel = 3,
            activeNow = true,
            reason = "focus_pod",
        )
        val event = event(
            id = "e",
            title = "Write",
            start = at(10),
            durationMinutes = 60,
            kind = AgendaEventKind.DEEP_WORK,
        )
        val snapshot = AgendaHudSnapshot(
            generatedAtMs = at(10, 10),
            currentEvent = event,
            events = listOf(event),
            spatialSuggestion = suggestion,
            pose = AgendaHudOptics.pose(AgendaHudAnchor.TOP_LEFT),
            anchor = AgendaHudAnchor.TOP_LEFT,
        )
        val encoded = AgendaHudCodec.encode(snapshot)
        assertTrue(encoded.contains("\"focus_pod\""))
        assertTrue(encoded.contains("\"deep_work\""))
        assertTrue(encoded.contains("\"top_left\""))
        assertFalse(encoded.contains("\"FOCUS_POD\""))
        assertEquals(snapshot, AgendaHudCodec.decode(encoded))
    }

    // -----------------------------------------------------------------------
    // State flow, mutations & ICS adapter
    // -----------------------------------------------------------------------

    @Test
    fun hud_initialEventsPopulateSnapshotFlow() {
        val now = at(9, 50)
        val next = event(id = "n1", title = "Standup", start = at(10), durationMinutes = 30)
        val h = SpatialCalendarAgendaHud(
            initialEvents = listOf(next),
            clock = { now },
            zoneId = utc,
        )

        assertEquals(now, h.snapshotFlow.value.generatedAtMs)
        assertEquals("n1", h.snapshotFlow.value.nextEvent?.id)
        assertEquals("Standup in 10 min", h.snapshotFlow.value.nextEventCountdownLabel)
        assertEquals(h.snapshotFlow.value, h.currentSnapshot)
    }

    @Test
    fun hud_upsertEventAddsThenReplacesSameId() {
        var now = at(9, 30)
        val h = SpatialCalendarAgendaHud(clock = { now }, zoneId = utc)

        val first = event(id = "a", title = "First", start = at(10), durationMinutes = 30)
        val afterAdd = h.upsertEvent(first)
        assertEquals(1, h.events.size)
        assertEquals("a", afterAdd.nextEvent?.id)
        assertEquals(afterAdd, h.snapshotFlow.value)

        val renamed = event(id = "a", title = "Renamed", start = at(10), durationMinutes = 30)
        now = at(9, 40)
        val afterReplace = h.upsertEvent(renamed)
        assertEquals(1, h.events.size)
        assertEquals("Renamed", h.events.single().title)
        assertEquals("Renamed", afterReplace.nextEvent?.title)
        assertEquals(at(9, 40), afterReplace.generatedAtMs)
        assertEquals("Renamed in 20 min", afterReplace.nextEventCountdownLabel)
    }

    @Test
    fun hud_removeEventReturnsFalseForUnknownAndTrueWhenRemoved() {
        var now = at(9, 30)
        val h = SpatialCalendarAgendaHud(clock = { now }, zoneId = utc)
        h.upsertEvent(event(id = "a", start = at(10), durationMinutes = 30))
        h.upsertEvent(event(id = "b", start = at(11), durationMinutes = 30))
        assertEquals(2, h.events.size)

        assertFalse(h.removeEvent("missing"))
        assertEquals(2, h.events.size)

        now = at(9, 35)
        assertTrue(h.removeEvent("a"))
        assertEquals(listOf("b"), h.events.map { it.id })
        assertEquals(at(9, 35), h.snapshotFlow.value.generatedAtMs)
        assertEquals("b", h.snapshotFlow.value.nextEvent?.id)

        assertTrue(h.removeEvent("b"))
        assertTrue(h.events.isEmpty())
        assertEquals("Agenda clear", h.snapshotFlow.value.stripHeadline)

        assertFalse(h.removeEvent("b"))
    }

    @Test
    fun hud_setEventsReplacesExistingAndNormalizes() {
        var now = at(9)
        val h = SpatialCalendarAgendaHud(
            initialEvents = listOf(event(id = "old", start = at(9, 30), durationMinutes = 30)),
            clock = { now },
            zoneId = utc,
        )
        val replacement = listOf(
            event(id = "late", start = at(12), durationMinutes = 30),
            event(id = "early", start = at(10), durationMinutes = 30),
        )
        val snapshot = h.setEvents(replacement)

        assertEquals(listOf("early", "late"), h.events.map { it.id })
        assertEquals(listOf("early", "late"), snapshot.events.map { it.id })
        assertEquals("early", snapshot.nextEvent?.id)
        assertEquals(snapshot, h.snapshotFlow.value)
    }

    @Test
    fun hud_setEventsWithDuplicateIds_keepsLastOccurrence() {
        val h = hud()
        val snapshot = h.setEvents(
            listOf(
                event(id = "x", title = "First", start = at(10), durationMinutes = 30),
                event(id = "x", title = "Second", start = at(11), durationMinutes = 30),
            ),
        )
        assertEquals(1, snapshot.events.size)
        assertEquals("Second", snapshot.events.single().title)
        assertEquals(at(11), snapshot.events.single().startMs)
    }

    @Test
    fun hud_clearEmptiesEventsAndRefreshesFlow() {
        val h = hud(events = listOf(event(id = "a", start = at(10), durationMinutes = 30)), nowMs = at(9))
        val cleared = h.clear()
        assertTrue(h.events.isEmpty())
        assertTrue(cleared.events.isEmpty())
        assertEquals("Agenda clear", cleared.stripHeadline)
        assertEquals(cleared, h.snapshotFlow.value)
    }

    @Test
    fun hud_refreshAdvancesCountdownWithClock() {
        var now = at(9, 50)
        val h = SpatialCalendarAgendaHud(
            initialEvents = listOf(event(id = "n", title = "Standup", start = at(10), durationMinutes = 30)),
            clock = { now },
            zoneId = utc,
        )
        assertEquals("Standup in 10 min", h.snapshotFlow.value.nextEventCountdownLabel)

        now = at(9, 57)
        val refreshed = h.refresh()
        assertEquals(at(9, 57), refreshed.generatedAtMs)
        assertEquals("Standup in 3 min", refreshed.nextEventCountdownLabel)
        assertEquals(refreshed, h.snapshotFlow.value)

        // Explicit timestamp overrides the clock for that call only.
        val explicit = h.refresh(nowMs = at(9, 59))
        assertEquals(at(9, 59), explicit.generatedAtMs)
        assertEquals("Standup in 1 min", explicit.nextEventCountdownLabel)
        assertEquals(at(9, 59), h.snapshotFlow.value.generatedAtMs)
        assertEquals(explicit, h.snapshotFlow.value)

        // The injected clock is unchanged, so a plain refresh returns to 9:57.
        val backToClock = h.refresh()
        assertEquals(at(9, 57), backToClock.generatedAtMs)
        assertEquals("Standup in 3 min", backToClock.nextEventCountdownLabel)
        assertEquals(backToClock, h.snapshotFlow.value)
    }

    @Test
    fun hud_snapshotDoesNotMutateClockBackedStateExceptFlow() {
        var now = at(10, 15)
        val deep = event(id = "d", title = "Deep", start = at(10), durationMinutes = 60, kind = AgendaEventKind.DEEP_WORK)
        val h = SpatialCalendarAgendaHud(initialEvents = listOf(deep), clock = { now }, zoneId = utc)

        val atQuarter = h.snapshot()
        assertEquals(at(10, 15), atQuarter.generatedAtMs)
        assertEquals(250, atQuarter.currentEventProgressPermille)
        assertEquals(atQuarter, h.snapshotFlow.value)

        val explicitFuture = h.snapshot(nowMs = at(10, 30))
        assertEquals(500, explicitFuture.currentEventProgressPermille)
        assertEquals(explicitFuture, h.snapshotFlow.value)

        // Clock itself unchanged, so a fresh snapshot returns to 10:15.
        assertEquals(250, h.snapshot().currentEventProgressPermille)
    }

    @Test
    fun calendarEventAdapter_mapsMeetingLinkToVideoCall() {
        val link = MeetingLinkDetector.detect("https://meet.google.com/abc-defg-hij")
        assertNotNull(link)
        val calendarEvent = CalendarEvent(
            uid = "ics-1",
            summary = "Design Sync",
            location = "Room A",
            startMillis = at(10),
            endMillis = at(10, 30),
            meetingLink = link,
            url = link!!.url,
        )
        val agenda = calendarEvent.toAgendaEvent()

        assertEquals("ics-1", agenda.id)
        assertEquals("Design Sync", agenda.title)
        assertEquals("Room A", agenda.location)
        assertEquals(at(10), agenda.startMs)
        assertEquals(at(10, 30), agenda.endMs)
        assertEquals(AgendaEventKind.VIDEO_CALL, agenda.kind)
        assertTrue(agenda.isVideoCall)
        assertTrue(agenda.isVideoCallEntry)
        assertTrue(agenda.isBusy)
        assertFalse(agenda.allDay)
        assertFalse(agenda.canceled)
    }

    @Test
    fun calendarEventAdapter_mapsCanceledAndAllDayAndOverridesKind() {
        val canceled = CalendarEvent(
            uid = "c1",
            summary = "Canceled",
            startMillis = at(10),
            endMillis = at(10, 30),
            status = CalendarEventStatus.CANCELLED,
        )
        val canceledAgenda = canceled.toAgendaEvent()
        assertTrue(canceledAgenda.canceled)
        assertFalse(canceledAgenda.isBusy)
        assertEquals(AgendaEventKind.MEETING, canceledAgenda.kind)
        assertFalse(canceledAgenda.isVideoCallEntry)

        val allDay = CalendarEvent(
            uid = "a1",
            summary = "Holiday",
            startMillis = dayStart(),
            endMillis = dayStart(11),
            allDay = true,
        )
        val allDayAgenda = allDay.toAgendaEvent(kind = AgendaEventKind.PERSONAL)
        assertTrue(allDayAgenda.allDay)
        assertEquals(AgendaEventKind.PERSONAL, allDayAgenda.kind)

        val deep = CalendarEvent(
            uid = "d1",
            summary = "Focus Block",
            startMillis = at(10),
            endMillis = at(11),
        ).toAgendaEvent(kind = AgendaEventKind.DEEP_WORK)
        assertEquals(AgendaEventKind.DEEP_WORK, deep.kind)
        assertTrue(deep.isDeepWork)
    }

    @Test
    fun fromCalendarEvents_buildsHudWithVideoCallSuggestion() {
        val link = MeetingLinkDetector.detect("https://zoom.us/j/123456789")!!
        val calendarEvent = CalendarEvent(
            uid = "zoom-1",
            summary = "Zoom Sync",
            startMillis = at(10),
            endMillis = at(10, 30),
            meetingLink = link,
            url = link.url,
        )
        val now = at(10, 15)
        val h = SpatialCalendarAgendaHud.fromCalendarEvents(
            events = listOf(calendarEvent),
            clock = { now },
            zoneId = utc,
        )
        val snapshot = h.snapshot()

        assertEquals("zoom-1", snapshot.currentEvent?.id)
        assertEquals(AgendaEventKind.VIDEO_CALL, snapshot.currentEvent?.kind)
        assertEquals(500, snapshot.currentEventProgressPermille)
        assertTrue(snapshot.stripHeadline.startsWith("Now · Zoom Sync · until 10:30"))
        val suggestion = snapshot.spatialSuggestion!!
        assertEquals(2, suggestion.dimLevel)
        assertTrue(suggestion.dndEnabled)
        assertEquals(AuraMode.COMMAND_CENTER, suggestion.mode)
    }

    @Test
    fun fromCalendarEvents_passesCustomAnchorAndThresholds() {
        val calendarEvent = CalendarEvent(
            uid = "e1",
            summary = "Focus",
            startMillis = at(10),
            endMillis = at(11),
        )
        val h = SpatialCalendarAgendaHud.fromCalendarEvents(
            events = listOf(calendarEvent),
            clock = { at(9, 30) },
            zoneId = utc,
            anchor = AgendaHudAnchor.TOP_LEFT,
            minFreeBlockMinutes = 45,
            suggestionLeadMinutes = 30,
        )
        val snapshot = h.snapshot()
        assertEquals(AgendaHudAnchor.TOP_LEFT, snapshot.anchor)
        assertTrue(snapshot.centerClear)
        // 9:30-10:00 gap is 30 min, below the 45-min threshold.
        assertEquals(listOf(at(11) to dayStart(11)), ranges(snapshot.freeSlots))
        assertNotNull(snapshot.spatialSuggestion)
        assertEquals(30 * minuteMs, snapshot.spatialSuggestion!!.startsInMs)
    }
}
