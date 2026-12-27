package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.ceil

// ── Meeting links & platforms ───────────────────────────────────────────────

/** Video-conferencing providers recognized in calendar invitations. */
enum class MeetingPlatform(val displayName: String, val glyph: String) {
    GOOGLE_MEET("Google Meet", "▣"),
    ZOOM("Zoom", "◉"),
    MICROSOFT_TEAMS("Microsoft Teams", "▤"),
    DISCORD("Discord", "◈"),
    WEBEX("Webex", "◎"),
}

/** A detected meeting URL together with its normalized provider. */
data class MeetingLink(
    val url: String,
    val platform: MeetingPlatform,
) {
    val label: String get() = platform.displayName
}

/**
 * Detects Google Meet, Zoom, Microsoft Teams, Discord and Webex URLs embedded
 * in calendar descriptions, locations or the ICS `URL` property.
 */
object MeetingLinkDetector {
    private val URL_REGEX: Regex = Regex("(?i)https?://[^\\s<>\"']+")
    private val TRAILING_PUNCTUATION: String = ".,;:!?)]}>'\""

    private fun classifyHost(rawHost: String): MeetingPlatform? {
        val host = rawHost.trim().lowercase(Locale.US).removeSuffix(".")
        if (host.isEmpty()) return null
        return when {
            host == "meet.google.com" || host.endsWith(".meet.google.com") ->
                MeetingPlatform.GOOGLE_MEET
            host == "zoom.us" || host.endsWith(".zoom.us") ||
                host == "zoomgov.com" || host.endsWith(".zoomgov.com") ->
                MeetingPlatform.ZOOM
            host == "teams.microsoft.com" || host.endsWith(".teams.microsoft.com") ||
                host == "teams.live.com" || host.endsWith(".teams.live.com") ||
                host == "teams.cloud.microsoft" || host.endsWith(".teams.cloud.microsoft") ->
                MeetingPlatform.MICROSOFT_TEAMS
            host == "discord.com" || host.endsWith(".discord.com") ||
                host == "discord.gg" || host == "discordapp.com" ||
                host.endsWith(".discordapp.com") ->
                MeetingPlatform.DISCORD
            host == "webex.com" || host.endsWith(".webex.com") ->
                MeetingPlatform.WEBEX
            else -> null
        }
    }

    private fun hostOf(url: String): String {
        val parsed = runCatching { URI(url).host }.getOrNull()
        if (!parsed.isNullOrBlank()) return parsed
        val afterScheme = url.substringAfter("://", url)
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        return authority.substringAfterLast('@').substringBefore(':')
    }

    private fun trimUrl(raw: String): String {
        var end = raw.length
        while (end > 0 && raw[end - 1] in TRAILING_PUNCTUATION) end -= 1
        return raw.substring(0, end)
    }

    /** Classifies a single URL, or returns null when it is not a known meeting provider. */
    fun detect(url: String): MeetingLink? {
        var clean = trimUrl(url.trim())
        if (clean.isEmpty()) return null
        if (!clean.startsWith("http://", ignoreCase = true) &&
            !clean.startsWith("https://", ignoreCase = true)
        ) {
            clean = "https://$clean"
        }
        val platform = classifyHost(hostOf(clean)) ?: return null
        return MeetingLink(url = clean, platform = platform)
    }

    /** Extracts every recognized meeting link in document order, de-duplicated by URL. */
    fun extractLinks(text: String): List<MeetingLink> {
        if (text.isBlank()) return emptyList()
        val links = mutableListOf<MeetingLink>()
        val seen = mutableSetOf<String>()
        for (match in URL_REGEX.findAll(text)) {
            val link = detect(match.value) ?: continue
            if (seen.add(link.url)) links += link
        }
        return links
    }

    /** Returns the first recognized meeting link in [text], if any. */
    fun extractFirst(text: String): MeetingLink? = extractLinks(text).firstOrNull()
}

// ── Calendar event model ────────────────────────────────────────────────────

/** RFC 5545 `STATUS` values (with a safe fallback for unknown tokens). */
enum class CalendarEventStatus(val wire: String, val label: String) {
    CONFIRMED("CONFIRMED", "Confirmed"),
    TENTATIVE("TENTATIVE", "Tentative"),
    CANCELLED("CANCELLED", "Cancelled"),
    NEEDS_ACTION("NEEDS-ACTION", "Needs action"),
    UNKNOWN("UNKNOWN", "Unknown"),
    ;

    val isCancelled: Boolean get() = this == CANCELLED

    companion object {
        fun fromRaw(raw: String?): CalendarEventStatus {
            val token = raw?.trim()?.uppercase(Locale.US)?.replace('_', '-') ?: return CONFIRMED
            if (token.isEmpty()) return CONFIRMED
            return when (token) {
                "CONFIRMED" -> CONFIRMED
                "TENTATIVE" -> TENTATIVE
                "CANCELLED", "CANCELED" -> CANCELLED
                "NEEDS-ACTION", "NEEDSACTION" -> NEEDS_ACTION
                else -> UNKNOWN
            }
        }
    }
}

/** One parsed `ATTENDEE` entry from a VEVENT. */
data class CalendarAttendee(
    val email: String,
    val displayName: String? = null,
    val partStat: String? = null,
) {
    val label: String get() = displayName?.takeIf { it.isNotBlank() } ?: email
}

/** One-tap action that opens a meeting link from the HUD or a voice whisper. */
data class JoinMeetingAction(
    val eventUid: String,
    val eventSummary: String,
    val url: String,
    val platform: MeetingPlatform,
    val label: String = "Join ${platform.displayName}",
    val voicePhrase: String = "join meeting",
) {
    val actionLabel: String get() = label
}

/** A single parsed calendar appointment (all-day or timed). */
data class CalendarEvent(
    val uid: String,
    val summary: String,
    val description: String = "",
    val location: String = "",
    val startMillis: Long,
    val endMillis: Long,
    val allDay: Boolean = false,
    val status: CalendarEventStatus = CalendarEventStatus.CONFIRMED,
    val attendees: List<CalendarAttendee> = emptyList(),
    val meetingLink: MeetingLink? = null,
    val url: String = "",
) {
    val durationMillis: Long get() = (endMillis - startMillis).coerceAtLeast(0L)
    val durationMinutes: Int get() = (durationMillis / 60_000L).toInt()
    val isCancelled: Boolean get() = status.isCancelled || status == CalendarEventStatus.CANCELLED

    /** All-day events and cancelled events do not block focus time. */
    val isBusy: Boolean get() = !allDay && !isCancelled
    val hasMeetingLink: Boolean get() = meetingLink != null

    val joinAction: JoinMeetingAction?
        get() = meetingLink?.let { link ->
            JoinMeetingAction(
                eventUid = uid,
                eventSummary = summary,
                url = link.url,
                platform = link.platform,
            )
        }

    fun isActiveAt(nowMillis: Long): Boolean = nowMillis >= startMillis && nowMillis < endMillis

    fun overlaps(other: CalendarEvent): Boolean =
        startMillis < other.endMillis && other.startMillis < endMillis
}

// ── RFC 5545 iCalendar (.ics) parser ────────────────────────────────────────

/** Output of an `.ics` parse, including non-fatal warnings for malformed entries. */
data class IcsParseResult(
    val events: List<CalendarEvent>,
    val warnings: List<String> = emptyList(),
)

private data class RawIcsProperty(
    val name: String,
    val params: Map<String, String>,
    val value: String,
)

private data class ParsedIcsTime(
    val epochMillis: Long,
    val dateOnly: Boolean,
)

private data class ParsedIcsDate(
    val date: LocalDate,
    val epochMillis: Long,
)

/**
 * Pure-Kotlin RFC 5545 iCalendar reader.
 *
 * Handles RFC line folding (`CRLF` + single space/tab), text escaping,
 * `VEVENT` blocks (ignoring nested `VALARM` properties), UTC `Z` timestamps,
 * local/TZID timestamps, date-only all-day events, `UID`, `SUMMARY`,
 * `DESCRIPTION`, `LOCATION`, `DTSTART`, `DTEND` (plus `DURATION` fallback),
 * `STATUS`, `ATTENDEE`, `URL`, and automatic video-meeting link extraction.
 */
class IcsCalendarParser(
    private val defaultZone: ZoneId = ZoneId.systemDefault(),
) {
    fun parse(ics: String): List<CalendarEvent> = parseResult(ics).events

    fun parseResult(ics: String): IcsParseResult {
        val events = mutableListOf<CalendarEvent>()
        val warnings = mutableListOf<String>()
        val currentProps = mutableListOf<RawIcsProperty>()
        var insideEvent = false
        var alarmDepth = 0

        for (line in unfoldLines(ics)) {
            if (line.isBlank()) continue
            val prop = splitContentLine(line) ?: continue
            val upperValue = prop.value.trim().uppercase(Locale.US)

            if (!insideEvent) {
                if (prop.name == "BEGIN" && upperValue == "VEVENT") {
                    insideEvent = true
                    alarmDepth = 0
                    currentProps.clear()
                }
                continue
            }

            when {
                prop.name == "BEGIN" && upperValue == "VALARM" -> alarmDepth += 1
                prop.name == "END" && upperValue == "VALARM" -> {
                    if (alarmDepth > 0) alarmDepth -= 1
                }
                prop.name == "END" && upperValue == "VEVENT" && alarmDepth == 0 -> {
                    val event = buildEvent(currentProps, warnings)
                    if (event != null) events += event
                    insideEvent = false
                    currentProps.clear()
                }
                alarmDepth == 0 -> currentProps += prop
            }
        }

        if (insideEvent) warnings += "Unterminated VEVENT block ignored"
        return IcsParseResult(events = events, warnings = warnings)
    }

    private fun unfoldLines(raw: String): List<String> {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        val result = mutableListOf<String>()
        var current: StringBuilder? = null
        for (line in normalized.split('\n')) {
            if ((line.startsWith(" ") || line.startsWith("\t")) && current != null) {
                current.append(line.substring(1))
            } else {
                if (current != null) result += current.toString()
                current = StringBuilder(line)
            }
        }
        if (current != null) result += current.toString()
        return result
    }

    private fun splitRespectingQuotes(input: String, delimiter: Char): List<String> {
        val parts = mutableListOf<String>()
        val buffer = StringBuilder()
        var inQuotes = false
        for (ch in input) {
            when {
                ch == '"' -> {
                    inQuotes = !inQuotes
                    buffer.append(ch)
                }
                ch == delimiter && !inQuotes -> {
                    parts += buffer.toString()
                    buffer.setLength(0)
                }
                else -> buffer.append(ch)
            }
        }
        parts += buffer.toString()
        return parts
    }

    private fun splitContentLine(line: String): RawIcsProperty? {
        var colon = -1
        var inQuotes = false
        for (index in line.indices) {
            val ch = line[index]
            if (ch == '"') {
                inQuotes = !inQuotes
            } else if (ch == ':' && !inQuotes) {
                colon = index
                break
            }
        }
        if (colon <= 0) return null

        val left = line.substring(0, colon)
        val value = line.substring(colon + 1)
        val tokens = splitRespectingQuotes(left, ';')
        val name = tokens.firstOrNull()?.trim()?.uppercase(Locale.US)
        if (name.isNullOrEmpty()) return null

        val params = mutableMapOf<String, String>()
        for (index in 1 until tokens.size) {
            val token = tokens[index]
            val eq = token.indexOf('=')
            if (eq <= 0) continue
            val key = token.substring(0, eq).trim().uppercase(Locale.US)
            var paramValue = token.substring(eq + 1).trim()
            if (paramValue.length >= 2 && paramValue.startsWith("\"") && paramValue.endsWith("\"")) {
                paramValue = paramValue.substring(1, paramValue.length - 1)
            }
            if (key.isNotEmpty()) params[key] = paramValue
        }
        return RawIcsProperty(name = name, params = params, value = value)
    }

    private fun buildEvent(props: List<RawIcsProperty>, warnings: MutableList<String>): CalendarEvent? {
        var uidRaw: String? = null
        var summary = ""
        var description = ""
        var location = ""
        var url = ""
        var status = CalendarEventStatus.CONFIRMED
        var startProp: RawIcsProperty? = null
        var endProp: RawIcsProperty? = null
        var durationProp: RawIcsProperty? = null
        val attendees = mutableListOf<CalendarAttendee>()

        for (prop in props) {
            when (prop.name) {
                "UID" -> uidRaw = prop.value.trim()
                "SUMMARY" -> summary = unescapeText(prop.value)
                "DESCRIPTION" -> description = unescapeText(prop.value)
                "LOCATION" -> location = unescapeText(prop.value)
                "URL" -> url = prop.value.trim()
                "STATUS" -> status = CalendarEventStatus.fromRaw(prop.value)
                "DTSTART" -> startProp = prop
                "DTEND" -> endProp = prop
                "DURATION" -> durationProp = prop
                "ATTENDEE" -> parseAttendee(prop)?.let { attendees += it }
            }
        }

        if (startProp == null) {
            warnings += "VEVENT missing DTSTART ignored"
            return null
        }
        val start = parseDateTime(startProp, warnings, "DTSTART") ?: return null
        val endParsed = endProp?.let { parseDateTime(it, warnings, "DTEND") }

        val allDay = start.dateOnly
        val resolvedEndMillis = when {
            endParsed != null -> endParsed.epochMillis
            durationProp != null -> {
                val durationMs = parseDurationMillis(durationProp.value.trim())
                if (durationMs != null && durationMs > 0L) {
                    start.epochMillis + durationMs
                } else {
                    warnings += "Invalid DURATION ignored"
                    defaultEndMillis(start, allDay)
                }
            }
            else -> defaultEndMillis(start, allDay)
        }
        val safeEnd = if (resolvedEndMillis < start.epochMillis) {
            warnings += "DTEND before DTSTART clamped to DTSTART"
            start.epochMillis
        } else {
            resolvedEndMillis
        }

        val cleanSummary = summary.trim().ifEmpty { "Untitled event" }
        val cleanUid = uidRaw?.takeIf { it.isNotEmpty() }
            ?: "generated-${start.epochMillis}-${cleanSummary.hashCode()}"

        val searchableText = buildString {
            if (location.isNotBlank()) append(location).append('\n')
            if (description.isNotBlank()) append(description).append('\n')
            if (url.isNotBlank()) append(url)
        }
        val meetingLink = MeetingLinkDetector.extractFirst(searchableText)

        return CalendarEvent(
            uid = cleanUid,
            summary = cleanSummary,
            description = description.trim(),
            location = location.trim(),
            startMillis = start.epochMillis,
            endMillis = safeEnd,
            allDay = allDay,
            status = status,
            attendees = attendees,
            meetingLink = meetingLink,
            url = url,
        )
    }

    private fun parseAttendee(prop: RawIcsProperty): CalendarAttendee? {
        val raw = prop.value.trim()
        if (raw.isEmpty()) return null
        val email = raw.replaceFirst(Regex("(?i)^mailto:"), "").trim()
        if (email.isEmpty()) return null
        val displayName = prop.params["CN"]?.trim()?.takeIf { it.isNotEmpty() }
        val partStat = prop.params["PARTSTAT"]?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }
        return CalendarAttendee(email = email, displayName = displayName, partStat = partStat)
    }

    private fun parseDateTime(
        prop: RawIcsProperty,
        warnings: MutableList<String>,
        label: String,
    ): ParsedIcsTime? {
        val raw = prop.value.trim()
        if (raw.isEmpty()) {
            warnings += "$label is empty"
            return null
        }
        val valueType = prop.params["VALUE"]?.trim()?.uppercase(Locale.US)
        if (valueType == "DATE" || ICS_DATE_ONLY_REGEX.matches(raw)) {
            return parseDateOnly(raw, warnings, label)
        }

        val isUtc = raw.endsWith("Z", ignoreCase = true)
        val base = if (isUtc) raw.dropLast(1) else raw
        val localDateTime = parseLocalDateTime(base, warnings, label) ?: return null
        val zone: ZoneId = when {
            isUtc -> ZoneOffset.UTC
            prop.params["TZID"] != null -> resolveZone(prop.params["TZID"].orEmpty())
            else -> defaultZone
        }
        return ParsedIcsTime(
            epochMillis = localDateTime.atZone(zone).toInstant().toEpochMilli(),
            dateOnly = false,
        )
    }

    private fun parseDateOnly(raw: String, warnings: MutableList<String>, label: String): ParsedIcsTime? {
        val date = try {
            LocalDate.parse(raw, ICS_DATE_FORMAT)
        } catch (_: Exception) {
            warnings += "Invalid $label date: $raw"
            return null
        }
        return ParsedIcsTime(
            epochMillis = date.atStartOfDay(defaultZone).toInstant().toEpochMilli(),
            dateOnly = true,
        )
    }

    private fun parseLocalDateTime(raw: String, warnings: MutableList<String>, label: String): LocalDateTime? {
        for (formatter in ICS_LOCAL_DATE_TIME_FORMATS) {
            try {
                return LocalDateTime.parse(raw, formatter)
            } catch (_: Exception) {
                // try next supported precision
            }
        }
        warnings += "Invalid $label timestamp: $raw"
        return null
    }

    private fun resolveZone(tzid: String): ZoneId {
        val clean = tzid.trim().trim('"')
        if (clean.isEmpty()) return defaultZone
        return runCatching { ZoneId.of(clean) }.getOrElse { defaultZone }
    }

    private fun defaultEndMillis(start: ParsedIcsTime, allDay: Boolean): Long {
        if (allDay) {
            val date = Instant.ofEpochMilli(start.epochMillis).atZone(defaultZone).toLocalDate()
            return date.plusDays(1).atStartOfDay(defaultZone).toInstant().toEpochMilli()
        }
        return start.epochMillis + 60L * 60_000L
    }

    private fun parseDurationMillis(raw: String): Long? {
        val match = ICS_DURATION_REGEX.matchEntire(raw) ?: return null
        val sign = if (match.groupValues[1] == "-") -1L else 1L
        val weeks = match.groupValues[2].toLongOrNull() ?: 0L
        val days = match.groupValues[3].toLongOrNull() ?: 0L
        val hours = match.groupValues[4].toLongOrNull() ?: 0L
        val minutes = match.groupValues[5].toLongOrNull() ?: 0L
        val seconds = match.groupValues[6].toLongOrNull() ?: 0L
        val totalSeconds = (weeks * 7L * 86_400L) + (days * 86_400L) +
            (hours * 3_600L) + (minutes * 60L) + seconds
        return sign * totalSeconds * 1_000L
    }

    private fun unescapeText(input: String): String {
        if (!input.contains('\\')) return input
        val out = StringBuilder(input.length)
        var index = 0
        while (index < input.length) {
            val ch = input[index]
            if (ch == '\\' && index + 1 < input.length) {
                when (val next = input[index + 1]) {
                    'n', 'N' -> out.append('\n')
                    ',', ';', '\\' -> out.append(next)
                    else -> out.append(next)
                }
                index += 2
            } else {
                out.append(ch)
                index += 1
            }
        }
        return out.toString()
    }

    companion object {
        private val ICS_DATE_ONLY_REGEX: Regex = Regex("^\\d{8}$")
        private val ICS_DURATION_REGEX: Regex =
            Regex("^([+-])?P(?:(\\d+)W)?(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?)?$")
        private val ICS_DATE_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("uuuuMMdd").withResolverStyle(ResolverStyle.STRICT)
        private val ICS_LOCAL_DATE_TIME_FORMATS: List<DateTimeFormatter> = listOf(
            DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss").withResolverStyle(ResolverStyle.STRICT),
            DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmm").withResolverStyle(ResolverStyle.STRICT),
        )
    }
}

// ── Meeting countdown & NeuTTS whisper alerts ───────────────────────────────

/** One NeuTTS whisper reminder produced when a configured threshold is crossed. */
data class MeetingAlert(
    val id: String,
    val event: CalendarEvent,
    val thresholdMinutes: Int,
    val firedAtMillis: Long,
    val whisperText: String,
    val joinAction: JoinMeetingAction? = null,
    val voiceStyle: String = "whisper",
) {
    val eventUid: String get() = event.uid
    val eventSummary: String get() = event.summary
    val startsInMillis: Long get() = (event.startMillis - firedAtMillis).coerceAtLeast(0L)
    val isStartingNow: Boolean get() = thresholdMinutes == 0
    val hasJoinAction: Boolean get() = joinAction != null

    val estimatedDurationMs: Long
        get() {
            val wordCount = whisperText.trim().split(WHITESPACE_REGEX).count { it.isNotEmpty() }
            return (700L + wordCount * 280L).coerceIn(900L, 8_000L)
        }
}

/**
 * Schedules deduplicated countdown whispers for calendar events.
 *
 * Each `(uid, start, threshold)` combination fires at most once. When several
 * thresholds are crossed between polls, only the most imminent one is spoken
 * and the stale larger thresholds are consumed silently.
 */
class MeetingAlertEngine(
    thresholdsMinutes: List<Int> = DEFAULT_THRESHOLDS,
) {
    /** Normalized, descending list of reminder thresholds in minutes. */
    val thresholdsMinutes: List<Int> = thresholdsMinutes
        .filter { it >= 0 }
        .distinct()
        .sortedDescending()

    private val lock = Any()
    private val firedKeys = mutableSetOf<String>()

    val firedAlertCount: Int get() = synchronized(lock) { firedKeys.size }

    fun hasFired(event: CalendarEvent, thresholdMinutes: Int): Boolean =
        synchronized(lock) { firedKey(event, thresholdMinutes) in firedKeys }

    fun evaluate(events: List<CalendarEvent>, nowMillis: Long): List<MeetingAlert> =
        synchronized(lock) {
            val alerts = mutableListOf<MeetingAlert>()
            val ordered = events.sortedWith(
                compareBy<CalendarEvent> { it.startMillis }.thenBy { it.uid },
            )
            for (event in ordered) {
                if (event.isCancelled || event.allDay) continue
                if (nowMillis >= event.endMillis) continue
                val remaining = event.startMillis - nowMillis

                val dueThresholds = thresholdsMinutes.filter { threshold ->
                    val key = firedKey(event, threshold)
                    if (key in firedKeys) {
                        false
                    } else if (threshold == 0) {
                        remaining <= 0L && nowMillis < event.endMillis
                    } else {
                        remaining > 0L && remaining <= threshold * 60_000L
                    }
                }
                if (dueThresholds.isEmpty()) continue

                val chosen = dueThresholds.min()
                for (threshold in dueThresholds) {
                    if (threshold >= chosen) {
                        firedKeys += firedKey(event, threshold)
                    }
                }
                alerts += MeetingAlert(
                    id = firedKey(event, chosen),
                    event = event,
                    thresholdMinutes = chosen,
                    firedAtMillis = nowMillis,
                    whisperText = whisperTextFor(event, chosen),
                    joinAction = event.joinAction,
                    voiceStyle = "whisper",
                )
            }
            alerts
        }

    fun reset() {
        synchronized(lock) { firedKeys.clear() }
    }

    private fun firedKey(event: CalendarEvent, thresholdMinutes: Int): String =
        "${event.uid}|${event.startMillis}|$thresholdMinutes"

    companion object {
        val DEFAULT_THRESHOLDS: List<Int> = listOf(10, 2, 0)

        /** Builds natural NeuTTS whisper copy for the given event + threshold. */
        fun whisperTextFor(event: CalendarEvent, thresholdMinutes: Int): String {
            val title = event.summary.trim().ifEmpty { "Your meeting" }
            val sentence = when {
                thresholdMinutes <= 0 -> "$title is starting now."
                thresholdMinutes == 1 -> "$title starts in 1 minute."
                else -> "$title starts in $thresholdMinutes minutes."
            }
            val platform = event.meetingLink?.platform ?: return sentence
            return "$sentence Say join meeting to open ${platform.displayName}."
        }
    }
}

// ── Conflicts, free focus slots & daily timeline ─────────────────────────────

/** Working-day window expressed as minutes from local midnight. */
data class WorkingHours(
    val startMinutes: Int = 9 * 60,
    val endMinutes: Int = 18 * 60,
) {
    init {
        require(startMinutes in 0 until endMinutes) {
            "startMinutes must be >= 0 and less than endMinutes"
        }
        require(endMinutes <= 24 * 60) { "endMinutes must be <= 1440" }
    }

    val label: String get() = "${formatMinutesOfDay(startMinutes)}–${formatMinutesOfDay(endMinutes)}"

    companion object {
        val STANDARD: WorkingHours = WorkingHours(9 * 60, 18 * 60)

        private fun formatMinutesOfDay(totalMinutes: Int): String {
            val hours = totalMinutes / 60
            val minutes = totalMinutes % 60
            return "${hours.toString().padStart(2, '0')}:${minutes.toString().padStart(2, '0')}"
        }
    }
}

/** Two scheduled events whose time ranges overlap. */
data class CalendarConflict(
    val first: CalendarEvent,
    val second: CalendarEvent,
    val overlapStartMillis: Long,
    val overlapEndMillis: Long,
) {
    val eventA: CalendarEvent get() = first
    val eventB: CalendarEvent get() = second
    val overlapMillis: Long get() = (overlapEndMillis - overlapStartMillis).coerceAtLeast(0L)
    val overlapMinutes: Int get() = (overlapMillis / 60_000L).toInt()
}

/** An uninterrupted free focus block inside the working-hours window. */
data class FreeSlot(
    val startMillis: Long,
    val endMillis: Long,
) {
    val durationMillis: Long get() = (endMillis - startMillis).coerceAtLeast(0L)
    val durationMinutes: Int get() = (durationMillis / 60_000L).toInt()

    fun label(zoneId: ZoneId = ZoneId.systemDefault()): String =
        "${formatClockTime(startMillis, zoneId)}–${formatClockTime(endMillis, zoneId)}"
}

enum class TimelineBlockKind(val label: String) {
    MEETING("Meeting"),
    FREE("Free focus"),
}

/** One visual block in the daily calendar timeline. */
data class TimelineBlock(
    val kind: TimelineBlockKind,
    val startMillis: Long,
    val endMillis: Long,
    val label: String,
    val eventUids: List<String> = emptyList(),
) {
    val durationMillis: Long get() = (endMillis - startMillis).coerceAtLeast(0L)
    val durationMinutes: Int get() = (durationMillis / 60_000L).toInt()
}

/** Daily summary of today's meetings, conflicts, free focus and timeline blocks. */
data class DailyTimelineSummary(
    val dayStartMillis: Long = 0L,
    val workingStartMillis: Long = 0L,
    val workingEndMillis: Long = 0L,
    val workingMinutes: Int = 0,
    val meetingMinutes: Int = 0,
    val freeFocusMinutes: Int = 0,
    val conflictCount: Int = 0,
    val events: List<CalendarEvent> = emptyList(),
    val conflicts: List<CalendarConflict> = emptyList(),
    val freeSlots: List<FreeSlot> = emptyList(),
    val blocks: List<TimelineBlock> = emptyList(),
    val summaryLine: String = "",
) {
    val remainingFreeFocusMinutes: Int get() = freeFocusMinutes
    val hasConflicts: Boolean get() = conflictCount > 0

    fun conflictsFor(eventUid: String): List<CalendarConflict> =
        conflicts.filter { it.first.uid == eventUid || it.second.uid == eventUid }
}

private data class BusySegment(
    var startMillis: Long,
    var endMillis: Long,
    val events: MutableList<CalendarEvent>,
)

/** Pure conflict detector, free-slot finder and daily timeline builder. */
object CalendarConflictFinder {
    fun findConflicts(events: List<CalendarEvent>): List<CalendarConflict> {
        val scheduled = events.filter { it.isBusy }.sortedWith(
            compareBy<CalendarEvent> { it.startMillis }.thenBy { it.endMillis }.thenBy { it.uid },
        )
        val conflicts = mutableListOf<CalendarConflict>()
        for (i in scheduled.indices) {
            val first = scheduled[i]
            for (j in i + 1 until scheduled.size) {
                val second = scheduled[j]
                if (second.startMillis >= first.endMillis) break
                val overlapStart = maxOf(first.startMillis, second.startMillis)
                val overlapEnd = minOf(first.endMillis, second.endMillis)
                if (overlapStart < overlapEnd) {
                    conflicts += CalendarConflict(
                        first = first,
                        second = second,
                        overlapStartMillis = overlapStart,
                        overlapEndMillis = overlapEnd,
                    )
                }
            }
        }
        return conflicts.sortedWith(
            compareBy<CalendarConflict> { it.overlapStartMillis }
                .thenBy { it.first.uid }
                .thenBy { it.second.uid },
        )
    }

    fun findFreeSlots(
        events: List<CalendarEvent>,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        workingHours: WorkingHours = WorkingHours.STANDARD,
        minSlotMinutes: Int = 15,
    ): List<FreeSlot> {
        val date = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val workStart = workingBoundaryMillis(date, zoneId, workingHours.startMinutes)
        val workEnd = workingBoundaryMillis(date, zoneId, workingHours.endMinutes)
        if (nowMillis >= workEnd) return emptyList()

        val cursorStart = maxOf(nowMillis, workStart)
        if (cursorStart >= workEnd) return emptyList()

        val busyIntervals = events.filter { event ->
            event.isBusy && event.endMillis > workStart && event.startMillis < workEnd
        }.map { event ->
            maxOf(event.startMillis, workStart) to minOf(event.endMillis, workEnd)
        }.sortedWith(compareBy({ it.first }, { it.second }))

        val merged = mutableListOf<Pair<Long, Long>>()
        for (interval in busyIntervals) {
            if (interval.second <= interval.first) continue
            val last = merged.lastOrNull()
            if (last == null || interval.first > last.second) {
                merged += interval
            } else if (interval.second > last.second) {
                merged[merged.lastIndex] = last.first to interval.second
            }
        }

        val minSlotMillis = minSlotMinutes.coerceAtLeast(0) * 60_000L
        val slots = mutableListOf<FreeSlot>()
        var cursor = cursorStart
        for (interval in merged) {
            val busyStart = interval.first
            val busyEnd = interval.second
            if (busyEnd <= cursor) continue
            if (busyStart > cursor) {
                val gapEnd = minOf(busyStart, workEnd)
                if (gapEnd > cursor && gapEnd - cursor >= minSlotMillis) {
                    slots += FreeSlot(startMillis = cursor, endMillis = gapEnd)
                }
            }
            if (busyEnd > cursor) cursor = busyEnd
            if (cursor >= workEnd) break
        }
        if (cursor < workEnd && workEnd - cursor >= minSlotMillis) {
            slots += FreeSlot(startMillis = cursor, endMillis = workEnd)
        }
        return slots
    }

    fun buildDailyTimeline(
        events: List<CalendarEvent>,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        workingHours: WorkingHours = WorkingHours.STANDARD,
        minSlotMinutes: Int = 15,
    ): DailyTimelineSummary {
        val date = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val dayStart = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val nextDayStart = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val workStart = workingBoundaryMillis(date, zoneId, workingHours.startMinutes)
        val workEnd = workingBoundaryMillis(date, zoneId, workingHours.endMinutes)

        val todayEvents = events.filter { event ->
            event.isBusy && event.endMillis > dayStart && event.startMillis < nextDayStart
        }.sortedWith(
            compareBy<CalendarEvent> { it.startMillis }.thenBy { it.endMillis }.thenBy { it.uid },
        )
        val conflicts = findConflicts(todayEvents)
        val freeSlots = findFreeSlots(
            events = events,
            nowMillis = nowMillis,
            zoneId = zoneId,
            workingHours = workingHours,
            minSlotMinutes = minSlotMinutes,
        )

        val segments = mutableListOf<BusySegment>()
        for (event in todayEvents) {
            val clippedStart = maxOf(event.startMillis, workStart)
            val clippedEnd = minOf(event.endMillis, workEnd)
            if (clippedStart >= clippedEnd) continue
            val last = segments.lastOrNull()
            if (last == null || clippedStart > last.endMillis) {
                segments += BusySegment(
                    startMillis = clippedStart,
                    endMillis = clippedEnd,
                    events = mutableListOf(event),
                )
            } else {
                if (clippedEnd > last.endMillis) last.endMillis = clippedEnd
                last.events += event
            }
        }

        val blocks = mutableListOf<TimelineBlock>()
        var cursor = workStart
        var bookedMillis = 0L
        for (segment in segments) {
            if (segment.startMillis > cursor) {
                blocks += TimelineBlock(
                    kind = TimelineBlockKind.FREE,
                    startMillis = cursor,
                    endMillis = segment.startMillis,
                    label = TimelineBlockKind.FREE.label,
                )
            }
            val start = maxOf(segment.startMillis, cursor)
            val end = minOf(segment.endMillis, workEnd)
            if (end > start) {
                bookedMillis += end - start
                blocks += TimelineBlock(
                    kind = TimelineBlockKind.MEETING,
                    startMillis = start,
                    endMillis = end,
                    label = segment.events.map { it.summary }.distinct().joinToString(" / "),
                    eventUids = segment.events.map { it.uid }.distinct(),
                )
                cursor = end
            }
        }
        if (cursor < workEnd) {
            blocks += TimelineBlock(
                kind = TimelineBlockKind.FREE,
                startMillis = cursor,
                endMillis = workEnd,
                label = TimelineBlockKind.FREE.label,
            )
        }

        val workingMinutes = ((workEnd - workStart) / 60_000L).toInt().coerceAtLeast(0)
        val meetingMinutes = (bookedMillis / 60_000L).toInt().coerceAtLeast(0)
        val freeFocusMinutes = freeSlots.sumOf { it.durationMinutes }
        val summaryLine = buildSummaryLine(
            meetingCount = todayEvents.size,
            conflictCount = conflicts.size,
            meetingMinutes = meetingMinutes,
            freeFocusMinutes = freeFocusMinutes,
        )

        return DailyTimelineSummary(
            dayStartMillis = dayStart,
            workingStartMillis = workStart,
            workingEndMillis = workEnd,
            workingMinutes = workingMinutes,
            meetingMinutes = meetingMinutes,
            freeFocusMinutes = freeFocusMinutes,
            conflictCount = conflicts.size,
            events = todayEvents,
            conflicts = conflicts,
            freeSlots = freeSlots,
            blocks = blocks,
            summaryLine = summaryLine,
        )
    }

    private fun workingBoundaryMillis(date: LocalDate, zoneId: ZoneId, minutesOfDay: Int): Long =
        date.atStartOfDay(zoneId).plusMinutes(minutesOfDay.toLong()).toInstant().toEpochMilli()

    private fun buildSummaryLine(
        meetingCount: Int,
        conflictCount: Int,
        meetingMinutes: Int,
        freeFocusMinutes: Int,
    ): String {
        val meetingWord = if (meetingCount == 1) "meeting" else "meetings"
        val conflictWord = if (conflictCount == 1) "conflict" else "conflicts"
        val parts = mutableListOf<String>()
        parts += "$meetingCount $meetingWord"
        if (conflictCount > 0) parts += "$conflictCount $conflictWord"
        parts += "${formatDurationMinutes(meetingMinutes)} booked"
        parts += "${formatDurationMinutes(freeFocusMinutes)} free focus"
        return parts.joinToString(" · ")
    }

    private fun formatDurationMinutes(totalMinutes: Int): String {
        val minutes = totalMinutes.coerceAtLeast(0)
        val hours = minutes / 60
        val remainder = minutes % 60
        return when {
            hours > 0 && remainder > 0 -> "${hours}h ${remainder}m"
            hours > 0 -> "${hours}h"
            else -> "${remainder}m"
        }
    }
}

// ── Spatial calendar HUD engine ──────────────────────────────────────────────

/** Complete observable HUD state for the spatial calendar panel. */
data class CalendarHudState(
    val nowMillis: Long = 0L,
    val events: List<CalendarEvent> = emptyList(),
    val todayEvents: List<CalendarEvent> = emptyList(),
    val nextMeeting: CalendarEvent? = null,
    val nextMeetingStartsInMillis: Long? = null,
    val nextMeetingStartsInMinutes: Int? = null,
    val nextMeetingCountdownBadge: String = "No upcoming meetings",
    val allDayEvents: List<CalendarEvent> = emptyList(),
    val allDayBanner: String? = null,
    val alerts: List<MeetingAlert> = emptyList(),
    val activeAlert: MeetingAlert? = null,
    val latestWhisperText: String? = null,
    val activeJoinAction: JoinMeetingAction? = null,
    val conflicts: List<CalendarConflict> = emptyList(),
    val freeSlots: List<FreeSlot> = emptyList(),
    val timeline: DailyTimelineSummary = DailyTimelineSummary(),
    val importedEventCount: Int = 0,
    val quickCreatedCount: Int = 0,
) {
    val pendingAlerts: List<MeetingAlert> get() = alerts
    val countdownBadge: String get() = nextMeetingCountdownBadge
    val hasConflicts: Boolean get() = conflicts.isNotEmpty()
    val hasActiveAlert: Boolean get() = activeAlert != null
}

/**
 * Spatial Calendar HUD controller.
 *
 * Maintains the calendar event list, parses imported `.ics` files, exposes a
 * `StateFlow<CalendarHudState>` with the next-meeting countdown badge, all-day
 * banner, pending NeuTTS whispers, conflicts, free focus slots and daily
 * timeline summary, and supports quick event creation from voice or touch.
 */
class SpatialCalendarHudEngine(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val alertEngine: MeetingAlertEngine = MeetingAlertEngine(),
    private val workingHours: WorkingHours = WorkingHours.STANDARD,
    private val minFreeSlotMinutes: Int = 15,
    private val parser: IcsCalendarParser = IcsCalendarParser(zoneId),
) {
    private val lock = Any()
    private var events: List<CalendarEvent> = emptyList()
    private var pendingAlerts: List<MeetingAlert> = emptyList()
    private var quickSequence: Int = 0
    private var importedEventCount: Int = 0
    private var quickCreatedCount: Int = 0

    private val _state = MutableStateFlow(CalendarHudState())
    val state: StateFlow<CalendarHudState> = _state
    val current: CalendarHudState get() = _state.value

    init {
        refresh(null)
    }

    /** Recomputes countdown, alerts, conflicts, free slots and timeline for [nowMillis]. */
    fun refresh(nowMillis: Long? = null): CalendarHudState = synchronized(lock) {
        val now = nowMillis ?: clock()
        val fired = alertEngine.evaluate(events, now)
        if (fired.isNotEmpty()) {
            pendingAlerts = (pendingAlerts + fired).sortedWith(
                compareBy<MeetingAlert> { it.event.startMillis }
                    .thenBy { it.thresholdMinutes }
                    .thenBy { it.id },
            )
        }
        val nextState = buildState(now)
        _state.value = nextState
        nextState
    }

    /** Parses an `.ics` payload, merges its events and refreshes the HUD. */
    fun importIcs(ics: String, nowMillis: Long? = null): CalendarHudState = synchronized(lock) {
        val parsed = parser.parse(ics)
        events = mergeEvents(events, parsed)
        importedEventCount += parsed.size
        refreshLocked(nowMillis ?: clock())
    }

    /** Adds a single event (replacing an existing event with the same UID + start). */
    fun addEvent(event: CalendarEvent, nowMillis: Long? = null): CalendarHudState =
        synchronized(lock) {
            events = mergeEvents(events, listOf(event))
            refreshLocked(nowMillis ?: clock())
        }

    /** Removes all events carrying [uid]. Returns true when something was removed. */
    fun removeEvent(uid: String, nowMillis: Long? = null): Boolean = synchronized(lock) {
        val remaining = events.filterNot { it.uid == uid }
        val removed = remaining.size != events.size
        if (removed) {
            events = remaining
            pendingAlerts = pendingAlerts.filterNot { it.eventUid == uid }
            refreshLocked(nowMillis ?: clock())
        }
        removed
    }

    /**
     * Creates a quick local event (e.g. from voice "add meeting at 3") and
     * returns it, or null when the title is blank or duration is non-positive.
     */
    fun quickCreateEvent(
        title: String,
        startMillis: Long? = null,
        durationMinutes: Int = 30,
        location: String = "",
        description: String = "",
        meetingUrl: String? = null,
        nowMillis: Long? = null,
    ): CalendarEvent? = synchronized(lock) {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty() || durationMinutes <= 0) return null
        val now = nowMillis ?: clock()
        val start = startMillis ?: (now + 30L * 60_000L)
        val link = meetingUrl
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { raw -> MeetingLinkDetector.extractFirst(raw) ?: MeetingLinkDetector.detect(raw) }
        val uid = "quick-${start}-${quickSequence++}"
        val event = CalendarEvent(
            uid = uid,
            summary = cleanTitle,
            description = description.trim(),
            location = location.trim(),
            startMillis = start,
            endMillis = start + durationMinutes * 60_000L,
            allDay = false,
            status = CalendarEventStatus.CONFIRMED,
            meetingLink = link,
            url = link?.url ?: "",
        )
        events = mergeEvents(events, listOf(event))
        quickCreatedCount += 1
        refreshLocked(now)
        event
    }

    /** Acknowledges / removes one pending whisper alert. */
    fun acknowledgeAlert(alertId: String, nowMillis: Long? = null): CalendarHudState =
        synchronized(lock) {
            pendingAlerts = pendingAlerts.filterNot { it.id == alertId }
            refreshLocked(nowMillis ?: clock())
        }

    /** Dismisses every pending whisper alert. */
    fun clearAlerts(nowMillis: Long? = null): CalendarHudState = synchronized(lock) {
        pendingAlerts = emptyList()
        refreshLocked(nowMillis ?: clock())
    }

    /** Alias for [acknowledgeAlert] matching notification-center vocabulary. */
    fun dismissAlert(alertId: String, nowMillis: Long? = null): CalendarHudState =
        acknowledgeAlert(alertId, nowMillis)

    private fun refreshLocked(now: Long): CalendarHudState {
        val fired = alertEngine.evaluate(events, now)
        if (fired.isNotEmpty()) {
            pendingAlerts = (pendingAlerts + fired).sortedWith(
                compareBy<MeetingAlert> { it.event.startMillis }
                    .thenBy { it.thresholdMinutes }
                    .thenBy { it.id },
            )
        }
        val nextState = buildState(now)
        _state.value = nextState
        return nextState
    }

    private fun buildState(now: Long): CalendarHudState {
        val sortedEvents = events.sortedWith(
            compareBy<CalendarEvent> { it.startMillis }
                .thenBy { it.endMillis }
                .thenBy { it.uid },
        )
        val date = Instant.ofEpochMilli(now).atZone(zoneId).toLocalDate()
        val dayStart = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val dayEnd = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()

        val todayEvents = sortedEvents.filter { event ->
            !event.isCancelled && event.endMillis > dayStart && event.startMillis < dayEnd
        }
        val allDayEvents = todayEvents.filter { event ->
            event.allDay && event.startMillis <= now && now < event.endMillis
        }
        val allDayBanner = if (allDayEvents.isEmpty()) {
            null
        } else {
            "All day: ${allDayEvents.joinToString(" · ") { it.summary }}"
        }

        val nextMeeting = sortedEvents.firstOrNull { event ->
            !event.isCancelled && !event.allDay && event.endMillis > now
        }
        val startsInMillis = nextMeeting?.let { (it.startMillis - now).coerceAtLeast(0L) }
        val startsInMinutes = startsInMillis?.let { ceil(it / 60_000.0).toInt() }
        val countdownBadge = when {
            nextMeeting == null -> "No upcoming meetings"
            nextMeeting.startMillis <= now && nextMeeting.startMillis == now ->
                "Starting now · ${nextMeeting.summary}"
            nextMeeting.startMillis < now -> "In progress · ${nextMeeting.summary}"
            else -> "${nextMeeting.summary} in ${formatCountdown(startsInMillis ?: 0L)}"
        }

        val timeline = CalendarConflictFinder.buildDailyTimeline(
            events = events,
            nowMillis = now,
            zoneId = zoneId,
            workingHours = workingHours,
            minSlotMinutes = minFreeSlotMinutes,
        )
        val activeAlert = pendingAlerts.firstOrNull()

        return CalendarHudState(
            nowMillis = now,
            events = sortedEvents,
            todayEvents = todayEvents,
            nextMeeting = nextMeeting,
            nextMeetingStartsInMillis = startsInMillis,
            nextMeetingStartsInMinutes = startsInMinutes,
            nextMeetingCountdownBadge = countdownBadge,
            allDayEvents = allDayEvents,
            allDayBanner = allDayBanner,
            alerts = pendingAlerts,
            activeAlert = activeAlert,
            latestWhisperText = activeAlert?.whisperText,
            activeJoinAction = activeAlert?.joinAction,
            conflicts = timeline.conflicts,
            freeSlots = timeline.freeSlots,
            timeline = timeline,
            importedEventCount = importedEventCount,
            quickCreatedCount = quickCreatedCount,
        )
    }

    private fun mergeEvents(
        existing: List<CalendarEvent>,
        incoming: List<CalendarEvent>,
    ): List<CalendarEvent> {
        val merged = LinkedHashMap<String, CalendarEvent>()
        for (event in existing) {
            merged[eventIdentity(event)] = event
        }
        for (event in incoming) {
            merged[eventIdentity(event)] = event
        }
        return merged.values.toList()
    }

    private fun eventIdentity(event: CalendarEvent): String = "${event.uid}|${event.startMillis}"

    private fun formatCountdown(remainingMillis: Long): String {
        if (remainingMillis <= 0L) return "now"
        if (remainingMillis < 60_000L) return "<1 min"
        val totalMinutes = ceil(remainingMillis / 60_000.0).toLong()
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
            hours > 0L -> "${hours}h"
            else -> "${minutes} min"
        }
    }
}

// ── Shared formatting helpers ────────────────────────────────────────────────

private val WHITESPACE_REGEX: Regex = Regex("\\s+")
private val CLOCK_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

private fun formatClockTime(epochMillis: Long, zoneId: ZoneId): String =
    Instant.ofEpochMilli(epochMillis).atZone(zoneId).format(CLOCK_FORMATTER)
