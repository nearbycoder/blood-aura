package com.bloodaura.workspace.media

import com.bloodaura.core.hardware.ElectrochromicDimmerController
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// ────────────────────────────────────────────────────────────────────────────
// RSS / Atom feed models + lightweight parser
// ────────────────────────────────────────────────────────────────────────────

enum class FeedFormat { RSS, ATOM }

/** One playable episode / chapter item extracted from an RSS or Atom feed. */
data class FeedItem(
    val id: String,
    val title: String,
    val description: String = "",
    val audioUrl: String? = null,
    val link: String? = null,
    val author: String? = null,
    val imageUrl: String? = null,
    val publishedAtMs: Long? = null,
    val durationMs: Long = 0L,
    val explicit: Boolean = false,
)

/** Parsed podcast or audiobook feed with normalized metadata. */
data class PodcastFeed(
    val format: FeedFormat = FeedFormat.RSS,
    val title: String = "Untitled Feed",
    val subtitle: String = "",
    val link: String? = null,
    val items: List<FeedItem> = emptyList(),
) {
    val itemCount: Int get() = items.size
}

/**
 * Zero-dependency RSS 2.0 / Atom 1.0 parser focused on audio feeds.
 *
 * Handles the constructs podcast feeds actually use in the wild: CDATA
 * titles/descriptions, XML + numeric entities, HTML-stripped summaries,
 * `itunes:duration` in `HH:MM:SS` / `MM:SS` / seconds form, RFC 822 and
 * ISO-8601 dates, enclosure audio URLs (RSS `<enclosure>`, `media:content`,
 * Atom `<link rel="enclosure">`), authors and artwork.
 */
object RssAtomFeedParser {

    private val FLAGS = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)

    private val RSS_ITEM_REGEX = Regex(
        "<(?:[A-Za-z0-9_-]+:)?item\\b[^>]*>.*?</(?:[A-Za-z0-9_-]+:)?item\\s*>",
        FLAGS,
    )
    private val ATOM_ENTRY_REGEX = Regex(
        "<(?:[A-Za-z0-9_-]+:)?entry\\b[^>]*>.*?</(?:[A-Za-z0-9_-]+:)?entry\\s*>",
        FLAGS,
    )
    private val CHANNEL_REGEX = Regex(
        "<channel\\b[^>]*>(.*?)</channel\\s*>",
        FLAGS,
    )
    private val FEED_REGEX = Regex(
        "<feed\\b[^>]*>(.*?)</feed\\s*>",
        FLAGS,
    )
    private val ENCLOSURE_TAG_REGEX = Regex("<(?:[A-Za-z0-9_-]+:)?enclosure\\b([^>]*)>", RegexOption.IGNORE_CASE)
    private val MEDIA_CONTENT_TAG_REGEX = Regex("<(?:[A-Za-z0-9_-]+:)?media:content\\b([^>]*)>", RegexOption.IGNORE_CASE)
    private val LINK_TAG_REGEX = Regex("<(?:[A-Za-z0-9_-]+:)?link\\b([^>]*?)/?>", RegexOption.IGNORE_CASE)
    private val IMAGE_TAG_REGEX = Regex("<(?:[A-Za-z0-9_-]+:)?image\\b([^>]*?)/?>", RegexOption.IGNORE_CASE)
    private val MEDIA_THUMBNAIL_TAG_REGEX = Regex("<(?:[A-Za-z0-9_-]+:)?media:thumbnail\\b([^>]*)>", RegexOption.IGNORE_CASE)
    private val AUTHOR_BLOCK_REGEX = Regex(
        "<(?:[A-Za-z0-9_-]+:)?author\\b[^>]*>(.*?)</(?:[A-Za-z0-9_-]+:)?author\\s*>",
        FLAGS,
    )
    private val CDATA_REGEX = Regex("<!\\[CDATA\\[(.*?)]]>", FLAGS)
    private val HTML_TAG_REGEX = Regex("<[^>]*>")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val NUMERIC_DECIMAL_REGEX = Regex("&#(\\d+);")
    private val NUMERIC_HEX_REGEX = Regex("&#[xX]([0-9a-fA-F]+);")
    private val NAMED_ENTITY_REGEX = Regex("&(amp|lt|gt|quot|apos|nbsp);", RegexOption.IGNORE_CASE)
    private val ATTR_REGEX_CACHE = HashMap<String, Regex>()

    fun parse(xml: String): PodcastFeed {
        val cleaned = xml.trim().removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return PodcastFeed()

        val rssItems = RSS_ITEM_REGEX.findAll(cleaned).mapIndexed { index, match ->
            parseRssItem(match.value, index)
        }.toList()
        val atomItems = ATOM_ENTRY_REGEX.findAll(cleaned).mapIndexed { index, match ->
            parseAtomEntry(match.value, index)
        }.toList()

        val lower = cleaned.lowercase(Locale.US)
        val looksRss = rssItems.isNotEmpty() || lower.contains("<rss") || lower.contains("<channel")
        val looksAtom = atomItems.isNotEmpty() || lower.contains("<feed")

        val format = if (looksRss || !looksAtom) FeedFormat.RSS else FeedFormat.ATOM
        val items = when (format) {
            FeedFormat.RSS -> rssItems.ifEmpty { atomItems }
            FeedFormat.ATOM -> atomItems.ifEmpty { rssItems }
        }

        return when (format) {
            FeedFormat.RSS -> parseRssChannel(cleaned, items)
            FeedFormat.ATOM -> parseAtomFeed(cleaned, items)
        }
    }

    /** Parses just the feed items; useful when metadata is handled elsewhere. */
    fun parseItems(xml: String): List<FeedItem> = parse(xml).items

    /** Parses durations like `3723`, `62:03`, `1:02:03` or `90.5` into milliseconds. */
    fun parseDurationMs(raw: String?): Long {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return 0L
        val normalized = text.lowercase(Locale.US).removeSuffix("s").trim()
        val parts = normalized.split(':')
        if (parts.size in 2..3) {
            val values = parts.map { it.trim().toDoubleOrNull() ?: return 0L }
            val seconds = if (values.size == 2) {
                values[0] * 60.0 + values[1]
            } else {
                values[0] * 3600.0 + values[1] * 60.0 + values[2]
            }
            if (seconds < 0.0 || seconds.isNaN() || seconds.isInfinite()) return 0L
            return (seconds * 1000.0).roundToLong().coerceAtLeast(0L)
        }
        val seconds = normalized.toDoubleOrNull() ?: return 0L
        if (seconds < 0.0 || seconds.isNaN() || seconds.isInfinite()) return 0L
        return (seconds * 1000.0).roundToLong().coerceAtLeast(0L)
    }

    /** Parses RFC 822 / RFC 1123 / ISO-8601 timestamps into epoch milliseconds. */
    fun parseDateMs(raw: String?): Long? {
        val text = raw?.trim()?.replace(WHITESPACE_REGEX, " ").orEmpty()
        if (text.isEmpty()) return null

        runCatching { OffsetDateTime.parse(text) }.getOrNull()?.let { return it.toInstant().toEpochMilli() }
        runCatching { Instant.parse(text) }.getOrNull()?.let { return it.toEpochMilli() }
        runCatching {
            ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME)
        }.getOrNull()?.let { return it.toInstant().toEpochMilli() }
        runCatching {
            LocalDateTime.parse(text).atOffset(ZoneOffset.UTC)
        }.getOrNull()?.let { return it.toInstant().toEpochMilli() }

        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm zzz",
            "EEE, dd MMM yyyy HH:mm Z",
            "EEEE, dd MMM yyyy HH:mm:ss zzz",
            "dd MMM yyyy HH:mm:ss zzz",
            "dd MMM yyyy HH:mm:ss Z",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd",
        )
        for (pattern in patterns) {
            val format = SimpleDateFormat(pattern, Locale.US)
            format.isLenient = false
            format.timeZone = TimeZone.getTimeZone("UTC")
            val position = ParsePosition(0)
            val date = format.parse(text, position)
            if (date != null && position.index == text.length) return date.time
        }
        return null
    }

    // ── Feed metadata ───────────────────────────────────────────────────────

    private fun parseRssChannel(xml: String, items: List<FeedItem>): PodcastFeed {
        val channel = CHANNEL_REGEX.find(xml)?.groupValues?.get(1) ?: xml
        val title = findTagRaw(channel, "title")?.let(::cleanTitleText)?.ifBlank { "Untitled Feed" } ?: "Untitled Feed"
        val subtitle = findTagRaw(channel, "description")
            ?.let(::cleanBodyText)
            .orEmpty()
        val link = findTagRaw(channel, "link")?.let(::cleanTitleText)?.takeIf { it.isNotBlank() }
        return PodcastFeed(
            format = FeedFormat.RSS,
            title = title,
            subtitle = subtitle,
            link = link,
            items = items,
        )
    }

    private fun parseAtomFeed(xml: String, items: List<FeedItem>): PodcastFeed {
        val header = ATOM_ENTRY_REGEX.replace(xml, "")
        val body = FEED_REGEX.find(header)?.groupValues?.get(1) ?: header
        val title = findTagRaw(body, "title")?.let(::cleanTitleText)?.ifBlank { "Untitled Feed" } ?: "Untitled Feed"
        val subtitle = (findTagRaw(body, "subtitle") ?: findTagRaw(body, "tagline"))
            ?.let(::cleanBodyText)
            .orEmpty()
        val links = LINK_TAG_REGEX.findAll(body).map { it.groupValues[1] }.toList()
        val link = links.firstOrNull { relOf(it) == "alternate" }?.let { attr(it, "href") }
            ?: links.firstOrNull { relOf(it).isNullOrBlank() }?.let { attr(it, "href") }
        return PodcastFeed(
            format = FeedFormat.ATOM,
            title = title,
            subtitle = subtitle,
            link = link,
            items = items,
        )
    }

    // ── Item parsing ────────────────────────────────────────────────────────

    private fun parseRssItem(xml: String, index: Int): FeedItem {
        val title = findTagRaw(xml, "title")
            ?.let(::cleanTitleText)
            ?.ifBlank { "Untitled Episode ${index + 1}" }
            ?: "Untitled Episode ${index + 1}"
        val guid = findTagRaw(xml, "guid")?.let(::cleanTitleText)?.takeIf { it.isNotBlank() }
        val link = findTagRaw(xml, "link")?.let(::cleanTitleText)?.takeIf { it.isNotBlank() }
        val enclosureTag = ENCLOSURE_TAG_REGEX.find(xml)?.value
        val mediaTag = MEDIA_CONTENT_TAG_REGEX.find(xml)?.value
        val enclosureUrl = enclosureTag?.let { attr(it, "url") }?.takeIf { it.isNotBlank() }
        val mediaUrl = mediaTag?.let { attr(it, "url") }?.takeIf { it.isNotBlank() }
        val audioUrl = enclosureUrl ?: mediaUrl
        val description = (findTagRaw(xml, "description") ?: findTagRaw(xml, "encoded"))
            ?.let(::cleanBodyText)
            .orEmpty()
        val authorBlock = AUTHOR_BLOCK_REGEX.find(xml)?.groupValues?.get(1)
        val author = (authorBlock?.let { findTagRaw(it, "name") ?: it } ?: findTagRaw(xml, "author"))
            ?.let(::cleanTitleText)
            ?.takeIf { it.isNotBlank() }
        val image = extractImageUrl(xml)
        val publishedAt = (findTagRaw(xml, "pubDate") ?: findTagRaw(xml, "date") ?: findTagRaw(xml, "published"))
            ?.let(::cleanTitleText)
            ?.let(::parseDateMs)
        val duration = parseDurationMs(findTagRaw(xml, "duration")?.let(::cleanTitleText))
        val explicit = findTagRaw(xml, "explicit")?.let { raw ->
            val value = cleanTitleText(raw).lowercase(Locale.US)
            value == "true" || value == "yes" || value == "1"
        } ?: false
        return FeedItem(
            id = guid ?: link ?: audioUrl ?: "rss-item-${index + 1}",
            title = title,
            description = description,
            audioUrl = audioUrl,
            link = link,
            author = author,
            imageUrl = image,
            publishedAtMs = publishedAt,
            durationMs = duration,
            explicit = explicit,
        )
    }

    private fun parseAtomEntry(xml: String, index: Int): FeedItem {
        val title = findTagRaw(xml, "title")
            ?.let(::cleanTitleText)
            ?.ifBlank { "Untitled Episode ${index + 1}" }
            ?: "Untitled Episode ${index + 1}"
        val id = findTagRaw(xml, "id")?.let(::cleanTitleText)?.takeIf { it.isNotBlank() }
        val links = LINK_TAG_REGEX.findAll(xml).map { it.groupValues[1] }.toList()
        val enclosureLink = links.firstOrNull {
            relOf(it) == "enclosure" || attr(it, "type")?.startsWith("audio/", ignoreCase = true) == true
        }
        val alternateLink = links.firstOrNull { relOf(it) == "alternate" }
            ?: links.firstOrNull { relOf(it).isNullOrBlank() }
            ?: links.firstOrNull()
        val mediaTag = MEDIA_CONTENT_TAG_REGEX.find(xml)?.value
        val audioUrl = enclosureLink?.let { attr(it, "href") }?.takeIf { it.isNotBlank() }
            ?: mediaTag?.let { attr(it, "url") }?.takeIf { it.isNotBlank() }
        val link = alternateLink?.let { attr(it, "href") }?.takeIf { it.isNotBlank() }
        val description = (findTagRaw(xml, "summary")
            ?: findTagRaw(xml, "encoded")
            ?: findTagRaw(xml, "content"))
            ?.let(::cleanBodyText)
            .orEmpty()
        val authorBlock = AUTHOR_BLOCK_REGEX.find(xml)?.groupValues?.get(1)
        val author = authorBlock?.let { block ->
            findTagRaw(block, "name") ?: block
        }?.let(::cleanTitleText)?.takeIf { it.isNotBlank() }
        val image = extractImageUrl(xml)
        val publishedAt = (findTagRaw(xml, "published") ?: findTagRaw(xml, "updated"))
            ?.let(::cleanTitleText)
            ?.let(::parseDateMs)
        val duration = parseDurationMs(findTagRaw(xml, "duration")?.let(::cleanTitleText))
        return FeedItem(
            id = id ?: link ?: audioUrl ?: "atom-entry-${index + 1}",
            title = title,
            description = description,
            audioUrl = audioUrl,
            link = link,
            author = author,
            imageUrl = image,
            publishedAtMs = publishedAt,
            durationMs = duration,
            explicit = false,
        )
    }

    // ── Low-level XML helpers ───────────────────────────────────────────────

    private fun localTagPattern(name: String): String {
        val escaped = Regex.escape(name)
        val prefix = if (name.contains(':')) "" else "(?:[A-Za-z0-9_-]+:)?"
        return "$prefix$escaped"
    }

    private fun findTagRaw(xml: String, name: String): String? {
        val pattern = localTagPattern(name)
        val regex = Regex("<$pattern\\b[^>]*>(.*?)</$pattern\\s*>", FLAGS)
        return regex.find(xml)?.groupValues?.get(1)
    }

    private fun attr(tag: String, name: String): String? {
        val key = name.lowercase(Locale.US)
        val regex = synchronized(ATTR_REGEX_CACHE) {
            ATTR_REGEX_CACHE.getOrPut(key) {
                Regex(
                    "(?:^|\\s)${Regex.escape(name)}\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')",
                    RegexOption.IGNORE_CASE,
                )
            }
        }
        val match = regex.find(tag) ?: return null
        val raw = match.groupValues[1].ifEmpty { match.groupValues[2] }
        return decodeEntities(raw).trim()
    }

    private fun relOf(linkAttributes: String): String? = attr(" $linkAttributes", "rel")

    private fun extractImageUrl(xml: String): String? {
        val imageTag = IMAGE_TAG_REGEX.find(xml)?.let { it.groupValues[1] + (if (it.value.endsWith("/>")) "" else "") }
        val imageHref = IMAGE_TAG_REGEX.find(xml)?.value?.let { attr(it, "href") }?.takeIf { it.isNotBlank() }
            ?: imageTag?.let { attr(it, "href") }?.takeIf { it.isNotBlank() }
        if (imageHref != null) return imageHref
        val thumbnail = MEDIA_THUMBNAIL_TAG_REGEX.find(xml)?.value
        val thumbnailUrl = thumbnail?.let { attr(it, "url") }?.takeIf { it.isNotBlank() }
        if (thumbnailUrl != null) return thumbnailUrl
        val nestedImage = IMAGE_TAG_REGEX.find(xml)?.value
        return nestedImage?.let { findTagRaw(it, "url") }
            ?.let(::cleanTitleText)
            ?.takeIf { it.isNotBlank() }
    }

    private fun cleanTitleText(raw: String): String {
        val text = if (raw.contains("<![CDATA[")) {
            CDATA_REGEX.replace(raw.trim()) { it.groupValues[1] }
        } else {
            decodeEntities(raw)
        }
        val stripped = HTML_TAG_REGEX.replace(text, " ")
        return WHITESPACE_REGEX.replace(stripped, " ").trim()
    }

    private fun cleanBodyText(raw: String): String {
        val hadCdata = raw.contains("<![CDATA[")
        var text = if (hadCdata) {
            CDATA_REGEX.replace(raw.trim()) { it.groupValues[1] }
        } else {
            decodeEntities(raw.trim())
        }
        text = HTML_TAG_REGEX.replace(text, " ")
        // RSS descriptions commonly carry escaped HTML, so decode HTML
        // entities once more after the tags are stripped.
        text = decodeEntities(text)
        return WHITESPACE_REGEX.replace(text, " ").trim()
    }

    private fun decodeEntities(text: String): String {
        if (!text.contains('&')) return text
        var result = NUMERIC_DECIMAL_REGEX.replace(text) { match ->
            codePointToString(match.groupValues[1].toIntOrNull())
        }
        result = NUMERIC_HEX_REGEX.replace(result) { match ->
            codePointToString(match.groupValues[1].toIntOrNull(16))
        }
        result = NAMED_ENTITY_REGEX.replace(result) { match ->
            when (match.groupValues[1].lowercase(Locale.US)) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
                else -> match.value
            }
        }
        return result
    }

    private fun codePointToString(codePoint: Int?): String {
        if (codePoint == null || !Character.isValidCodePoint(codePoint)) return ""
        return String(Character.toChars(codePoint))
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Chapters
// ────────────────────────────────────────────────────────────────────────────

/** Raw chapter marker supplied by a feed, chapters.json or a transcript. */
data class ChapterMarker(val title: String, val startMs: Long)

/** Normalized chapter with resolved index and end boundary. */
data class Chapter(
    val index: Int,
    val title: String,
    val startMs: Long,
    val endMs: Long,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

object ChapterTimeline {
    const val UNKNOWN_END_MS: Long = Long.MAX_VALUE

    /**
     * Sorts markers by start time, removes duplicates/out-of-range markers,
     * fills blank titles, resolves end boundaries from the next marker (or
     * [durationMs] for the final chapter) and reassigns contiguous indices.
     */
    fun normalize(markers: List<ChapterMarker>, durationMs: Long): List<Chapter> {
        if (markers.isEmpty()) return emptyList()
        val sorted = markers
            .map { ChapterMarker(it.title.trim(), it.startMs.coerceAtLeast(0L)) }
            .sortedBy { it.startMs }
            .distinctBy { it.startMs }
        val bounded = if (durationMs > 0L) sorted.filter { it.startMs < durationMs } else sorted
        if (bounded.isEmpty()) return emptyList()
        val result = ArrayList<Chapter>(bounded.size)
        for (i in bounded.indices) {
            val marker = bounded[i]
            val nextStart = if (i + 1 < bounded.size) bounded[i + 1].startMs else UNKNOWN_END_MS
            val resolvedEnd = when {
                nextStart == UNKNOWN_END_MS && durationMs > 0L -> durationMs
                nextStart == UNKNOWN_END_MS -> marker.startMs
                durationMs > 0L -> minOf(nextStart, durationMs)
                else -> nextStart
            }
            val title = marker.title.ifBlank { "Chapter ${i + 1}" }
            result += Chapter(
                index = i,
                title = title,
                startMs = marker.startMs,
                endMs = maxOf(marker.startMs, resolvedEnd),
            )
        }
        return result
    }

    /** Index of the chapter containing [positionMs], or -1 before the first marker. */
    fun indexAt(chapters: List<Chapter>, positionMs: Long): Int {
        if (chapters.isEmpty()) return -1
        var result = -1
        for (chapter in chapters) {
            if (chapter.startMs <= positionMs) result = chapter.index else break
        }
        return result
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Playback speed
// ────────────────────────────────────────────────────────────────────────────

object PlaybackSpeed {
    const val MIN: Float = 0.75f
    const val MAX: Float = 3.0f
    const val DEFAULT: Float = 1.0f
    val PRESETS: List<Float> = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)

    fun clamp(speed: Float): Float = when {
        speed.isNaN() -> DEFAULT
        speed < MIN -> MIN
        speed > MAX -> MAX
        else -> speed
    }

    fun nextPreset(speed: Float): Float {
        val current = clamp(speed)
        return PRESETS.firstOrNull { it > current + EPSILON } ?: MAX
    }

    fun previousPreset(speed: Float): Float {
        val current = clamp(speed)
        return PRESETS.lastOrNull { it < current - EPSILON } ?: MIN
    }

    private const val EPSILON = 0.0001f
}

// ────────────────────────────────────────────────────────────────────────────
// RMS silence-skip trimmer
// ────────────────────────────────────────────────────────────────────────────

/** One detected silent stretch that can be skipped during playback or trimmed. */
data class SilenceRegion(
    val startSample: Int,
    val endSample: Int,
    val startMs: Long,
    val endMs: Long,
    val rms: Float,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

/** One contiguous kept (non-skipped) span of PCM audio. */
data class KeptSegment(
    val startSample: Int,
    val endSample: Int,
    val startMs: Long,
    val endMs: Long,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

/** Result of running [RmsSilenceTrimmer.analyze] over a PCM buffer. */
data class SilenceAnalysis(
    val sampleRateHz: Int,
    val thresholdRms: Float,
    val totalSamples: Int,
    val totalDurationMs: Long,
    val skippedRegions: List<SilenceRegion>,
    val keptSegments: List<KeptSegment>,
) {
    val skippedDurationMs: Long get() = skippedRegions.sumOf { it.durationMs }
    val keptDurationMs: Long
        get() = keptSegments.sumOf { it.durationMs }.coerceAtLeast(0L)
    val trimmedFraction: Float
        get() = if (totalDurationMs <= 0L) 0f else skippedDurationMs.toFloat() / totalDurationMs.toFloat()
    val hasSkippableSilence: Boolean get() = skippedRegions.isNotEmpty()

    /** True when [positionMs] falls inside a silence region that would be skipped. */
    fun isSilentAt(positionMs: Long): Boolean =
        skippedRegions.any { positionMs >= it.startMs && positionMs < it.endMs }

    /**
     * If [positionMs] sits inside a skipped silence region, snaps to the end
     * of that region; otherwise returns [positionMs] unchanged.
     */
    fun skipFrom(positionMs: Long): Long {
        for (region in skippedRegions) {
            if (positionMs < region.startMs) return positionMs
            if (positionMs < region.endMs && positionMs >= region.startMs) return region.endMs
        }
        return positionMs
    }
}

/**
 * RMS-based silence detector + trimmer. Sample amplitudes are normalized to
 * `[-1, 1]` (Short PCM is divided by 32768), windows whose RMS drops below
 * [thresholdRms] are marked silent, neighboring windows are merged, and the
 * `paddingMs` edges around speech are preserved. Silent runs shorter than
 * [minSilenceMs] are left untouched.
 */
class RmsSilenceTrimmer(
    val sampleRateHz: Int = 16_000,
    val windowMs: Int = 20,
    val thresholdRms: Float = 0.02f,
    val minSilenceMs: Long = 250L,
    val paddingMs: Long = 60L,
) {
    init {
        require(sampleRateHz > 0) { "sampleRateHz must be > 0" }
        require(windowMs > 0) { "windowMs must be > 0" }
        require(!thresholdRms.isNaN() && thresholdRms >= 0f) { "thresholdRms must be >= 0" }
        require(minSilenceMs >= 0L) { "minSilenceMs must be >= 0" }
        require(paddingMs >= 0L) { "paddingMs must be >= 0" }
    }

    private val windowSamples: Int = ((sampleRateHz.toLong() * windowMs) / 1000L).coerceAtLeast(1L).toInt()
    private val paddingSamples: Int = ((sampleRateHz.toLong() * paddingMs) / 1000L).coerceAtLeast(0L).toInt()

    fun analyze(samples: ShortArray): SilenceAnalysis {
        if (samples.isEmpty()) return emptyAnalysis(0)
        return analyzeInternal(samples.size) { start, end ->
            var sum = 0.0
            for (i in start until end) {
                val normalized = samples[i] / 32768f
                sum += normalized * normalized
            }
            val count = (end - start).coerceAtLeast(1)
            sqrt(sum / count).toFloat()
        }
    }

    fun analyze(samples: FloatArray): SilenceAnalysis {
        if (samples.isEmpty()) return emptyAnalysis(0)
        return analyzeInternal(samples.size) { start, end ->
            var sum = 0.0
            for (i in start until end) {
                val value = samples[i].toDouble()
                sum += value * value
            }
            val count = (end - start).coerceAtLeast(1)
            sqrt(sum / count).toFloat()
        }
    }

    /** Returns a copy of [samples] with detected silence regions removed. */
    fun trim(samples: ShortArray): ShortArray {
        val analysis = analyze(samples)
        if (analysis.skippedRegions.isEmpty()) return samples.copyOf()
        val outputSize = analysis.keptSegments.sumOf { it.endSample - it.startSample }
        val output = ShortArray(outputSize)
        var cursor = 0
        for (segment in analysis.keptSegments) {
            val length = segment.endSample - segment.startSample
            if (length > 0) {
                System.arraycopy(samples, segment.startSample, output, cursor, length)
                cursor += length
            }
        }
        return output
    }

    /** FloatArray variant of [trim] (useful for decoded audio pipelines). */
    fun trim(samples: FloatArray): FloatArray {
        val analysis = analyze(samples)
        if (analysis.skippedRegions.isEmpty()) return samples.copyOf()
        val outputSize = analysis.keptSegments.sumOf { it.endSample - it.startSample }
        val output = FloatArray(outputSize)
        var cursor = 0
        for (segment in analysis.keptSegments) {
            val length = segment.endSample - segment.startSample
            if (length > 0) {
                System.arraycopy(samples, segment.startSample, output, cursor, length)
                cursor += length
            }
        }
        return output
    }

    private fun emptyAnalysis(totalSamples: Int): SilenceAnalysis {
        val totalMs = samplesToMs(totalSamples)
        val kept = if (totalSamples > 0) {
            listOf(KeptSegment(0, totalSamples, 0L, totalMs))
        } else {
            emptyList()
        }
        return SilenceAnalysis(
            sampleRateHz = sampleRateHz,
            thresholdRms = thresholdRms,
            totalSamples = totalSamples,
            totalDurationMs = totalMs,
            skippedRegions = emptyList(),
            keptSegments = kept,
        )
    }

    private inline fun analyzeInternal(totalSamples: Int, rmsOf: (Int, Int) -> Float): SilenceAnalysis {
        val silentRuns = ArrayList<IntArray>()
        var runStart = -1
        var windowStart = 0
        while (windowStart < totalSamples) {
            val windowEnd = minOf(windowStart + windowSamples, totalSamples)
            val rms = rmsOf(windowStart, windowEnd)
            val silent = rms < thresholdRms
            if (silent) {
                if (runStart < 0) runStart = windowStart
            } else if (runStart >= 0) {
                silentRuns += intArrayOf(runStart, windowStart)
                runStart = -1
            }
            windowStart = windowEnd
        }
        if (runStart >= 0) silentRuns += intArrayOf(runStart, totalSamples)

        val regions = ArrayList<SilenceRegion>(silentRuns.size)
        for (run in silentRuns) {
            val trimmedStart = (run[0] + paddingSamples).coerceAtMost(totalSamples)
            val trimmedEnd = (run[1] - paddingSamples).coerceAtLeast(0)
            if (trimmedEnd <= trimmedStart) continue
            val durationMs = samplesToMsCeil(trimmedEnd - trimmedStart)
            val actualDurationMs = (trimmedEnd - trimmedStart).toLong() * 1000L / sampleRateHz
            if (actualDurationMs < minSilenceMs) continue
            val regionRms = rmsOf(trimmedStart, trimmedEnd)
            val region = SilenceRegion(
                startSample = trimmedStart,
                endSample = trimmedEnd,
                startMs = samplesToMs(trimmedStart),
                endMs = samplesToMsCeil(trimmedEnd),
                rms = regionRms,
            )
            if (regions.isNotEmpty() && region.startSample <= regions.last().endSample) {
                val previous = regions.removeAt(regions.size - 1)
                regions += SilenceRegion(
                    startSample = previous.startSample,
                    endSample = maxOf(previous.endSample, region.endSample),
                    startMs = previous.startMs,
                    endMs = maxOf(previous.endMs, region.endMs),
                    rms = maxOf(previous.rms, region.rms),
                )
            } else {
                regions += region
            }
        }

        val kept = ArrayList<KeptSegment>(regions.size + 1)
        var cursor = 0
        for (region in regions) {
            if (region.startSample > cursor) {
                kept += KeptSegment(
                    startSample = cursor,
                    endSample = region.startSample,
                    startMs = samplesToMs(cursor),
                    endMs = samplesToMsCeil(region.startSample),
                )
            }
            cursor = maxOf(cursor, region.endSample)
        }
        if (cursor < totalSamples) {
            kept += KeptSegment(
                startSample = cursor,
                endSample = totalSamples,
                startMs = samplesToMs(cursor),
                endMs = samplesToMsCeil(totalSamples),
            )
        }
        return SilenceAnalysis(
            sampleRateHz = sampleRateHz,
            thresholdRms = thresholdRms,
            totalSamples = totalSamples,
            totalDurationMs = samplesToMsCeil(totalSamples),
            skippedRegions = regions,
            keptSegments = kept,
        )
    }

    private fun samplesToMs(samples: Int): Long =
        samples.toLong() * 1000L / sampleRateHz.toLong()

    private fun samplesToMsCeil(samples: Int): Long =
        if (samples <= 0) 0L else (samples.toLong() * 1000L + sampleRateHz - 1L) / sampleRateHz.toLong()
}

// ────────────────────────────────────────────────────────────────────────────
// Gentle sleep timer (audio fade + display brightness + electrochromic ramp)
// ────────────────────────────────────────────────────────────────────────────

enum class SleepTimerPhase { IDLE, RUNNING, FADING, COMPLETED }

data class SleepTimerState(
    val phase: SleepTimerPhase = SleepTimerPhase.IDLE,
    val startedAtMs: Long = 0L,
    val endsAtMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val remainingMs: Long = 0L,
    val fadeWindowMs: Long = GentleSleepTimer.DEFAULT_FADE_WINDOW_MS,
    val fadeProgress: Float = 0f,
    val audioVolumeScale: Float = 1f,
    val displayBrightness: Float = 1f,
    val electrochromicValue: Float = 2f,
    val electrochromicLevel: Int = 2,
) {
    val isActive: Boolean get() = phase == SleepTimerPhase.RUNNING || phase == SleepTimerPhase.FADING
    val isFading: Boolean get() = phase == SleepTimerPhase.FADING
    val isCompleted: Boolean get() = phase == SleepTimerPhase.COMPLETED
}

/**
 * Sleep timer that stays at full volume/brightness until the final
 * [fadeWindowMs] (60s by default), then eases audio volume toward zero, lowers
 * display brightness toward [minDisplayBrightness] and ramps the electrochromic
 * dimming film up to cinema blackout (level 5). All curves use smoothstep for a
 * gentle, non-linear wind-down.
 */
class GentleSleepTimer(
    private val clock: () -> Long = { System.currentTimeMillis() },
    val fadeWindowMs: Long = DEFAULT_FADE_WINDOW_MS,
    val minDisplayBrightness: Float = DEFAULT_MIN_BRIGHTNESS,
    val baseDisplayBrightness: Float = 1f,
    private val dimmer: ElectrochromicDimmerController? = null,
) {
    init {
        require(fadeWindowMs > 0L) { "fadeWindowMs must be > 0" }
        require(minDisplayBrightness in 0f..1f) { "minDisplayBrightness must be in 0..1" }
        require(!baseDisplayBrightness.isNaN() && baseDisplayBrightness in 0f..1f) {
            "baseDisplayBrightness must be in 0..1"
        }
    }

    private val lock = Any()
    private var baseLevel: Int = dimmer?.level ?: DEFAULT_DIMMER_LEVEL
    private var activeStartMs: Long = 0L
    private var activeDurationMs: Long = 0L

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<SleepTimerState> = _state

    private fun initialState(): SleepTimerState = SleepTimerState(
        fadeWindowMs = fadeWindowMs,
        audioVolumeScale = 1f,
        displayBrightness = baseDisplayBrightness,
        electrochromicValue = baseLevel.toFloat(),
        electrochromicLevel = baseLevel,
    )

    /**
     * Starts (or restarts) a countdown of [durationMs]. A non-positive
     * duration completes immediately.
     */
    fun start(durationMs: Long, nowMs: Long = clock()): SleepTimerState = synchronized(lock) {
        val currentPhase = _state.value.phase
        if (currentPhase != SleepTimerPhase.IDLE && currentPhase != SleepTimerPhase.COMPLETED) {
            // Restarting mid-countdown keeps the original base dimmer level.
        } else if (currentPhase == SleepTimerPhase.COMPLETED) {
            dimmer?.setLevel(baseLevel)
        } else {
            baseLevel = (dimmer?.level ?: baseLevel).coerceIn(0, ElectrochromicDimmerController.MAX_LEVEL)
        }
        activeStartMs = nowMs
        activeDurationMs = durationMs.coerceAtLeast(0L)
        val next = evaluate(nowMs)
        _state.value = next
        return next
    }

    /** Advances the timer to [nowMs]; call on every frame or 1Hz UI tick. */
    fun tick(nowMs: Long = clock()): SleepTimerState = synchronized(lock) {
        val current = _state.value
        if (!current.isActive) return current
        val next = evaluate(nowMs)
        _state.value = next
        return next
    }

    /** Cancels the timer and restores base brightness, volume and dimmer level. */
    fun cancel(nowMs: Long = clock()): SleepTimerState = synchronized(lock) {
        val current = _state.value
        if (current.phase != SleepTimerPhase.IDLE) {
            restoreDimmer()
        }
        val reset = SleepTimerState(
            phase = SleepTimerPhase.IDLE,
            startedAtMs = nowMs,
            endsAtMs = nowMs,
            totalDurationMs = 0L,
            remainingMs = 0L,
            fadeWindowMs = fadeWindowMs,
            fadeProgress = 0f,
            audioVolumeScale = 1f,
            displayBrightness = baseDisplayBrightness,
            electrochromicValue = baseLevel.toFloat(),
            electrochromicLevel = baseLevel,
        )
        _state.value = reset
        return reset
    }

    private fun evaluate(nowMs: Long): SleepTimerState {
        val total = activeDurationMs
        val elapsed = (nowMs - activeStartMs).coerceIn(0L, total)
        val remaining = total - elapsed
        val endsAt = activeStartMs + total
        val effectiveFadeWindow = minOf(fadeWindowMs, total).coerceAtLeast(0L)

        if (remaining <= 0L) {
            applyDimmer(5)
            return SleepTimerState(
                phase = SleepTimerPhase.COMPLETED,
                startedAtMs = activeStartMs,
                endsAtMs = endsAt,
                totalDurationMs = total,
                remainingMs = 0L,
                fadeWindowMs = fadeWindowMs,
                fadeProgress = 1f,
                audioVolumeScale = 0f,
                displayBrightness = targetBrightness(),
                electrochromicValue = ElectrochromicDimmerController.MAX_LEVEL.toFloat(),
                electrochromicLevel = ElectrochromicDimmerController.MAX_LEVEL,
            )
        }

        val progress = if (effectiveFadeWindow > 0L && remaining <= effectiveFadeWindow) {
            ((effectiveFadeWindow - remaining).toFloat() / effectiveFadeWindow.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        val eased = fadeCurve(progress)
        val audioVolume = (1f - eased).coerceIn(0f, 1f)
        val brightness = baseDisplayBrightness + (targetBrightness() - baseDisplayBrightness) * eased
        val electroValue = baseLevel.toFloat() +
            (ElectrochromicDimmerController.MAX_LEVEL - baseLevel).toFloat() * eased
        val appliedLevel = electroValue.roundToInt().coerceIn(baseLevel, ElectrochromicDimmerController.MAX_LEVEL)
        applyDimmer(appliedLevel)
        val phase = if (remaining <= effectiveFadeWindow) SleepTimerPhase.FADING else SleepTimerPhase.RUNNING
        return SleepTimerState(
            phase = phase,
            startedAtMs = activeStartMs,
            endsAtMs = endsAt,
            totalDurationMs = total,
            remainingMs = remaining,
            fadeWindowMs = fadeWindowMs,
            fadeProgress = progress,
            audioVolumeScale = audioVolume,
            displayBrightness = brightness.coerceIn(0f, 1f),
            electrochromicValue = electroValue,
            electrochromicLevel = appliedLevel,
        )
    }

    private fun targetBrightness(): Float = minOf(baseDisplayBrightness, minDisplayBrightness).coerceIn(0f, 1f)

    private fun applyDimmer(level: Int) {
        val controller = dimmer ?: return
        val clamped = level.coerceIn(ElectrochromicDimmerController.MIN_LEVEL, ElectrochromicDimmerController.MAX_LEVEL)
        if (controller.level != clamped) controller.setLevel(clamped)
    }

    private fun restoreDimmer() {
        val controller = dimmer ?: return
        if (controller.level != baseLevel) controller.setLevel(baseLevel)
    }

    companion object {
        const val DEFAULT_FADE_WINDOW_MS: Long = 60_000L
        const val DEFAULT_MIN_BRIGHTNESS: Float = 0.15f
        const val DEFAULT_DIMMER_LEVEL: Int = 2

        /** Smoothstep ease-in-out over `0..1`. */
        fun fadeCurve(progress: Float): Float {
            val p = progress.coerceIn(0f, 1f)
            return p * p * (3f - 2f * p)
        }
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Voice-note bookmarks + JSON serialization
// ────────────────────────────────────────────────────────────────────────────

@Serializable
data class VoiceNoteBookmark(
    val id: String,
    val itemId: String,
    val itemTitle: String = "",
    val positionMs: Long,
    val chapterIndex: Int? = null,
    val chapterTitle: String? = null,
    val note: String,
    val createdAtMs: Long = 0L,
    val durationMs: Long = 0L,
)

@Serializable
data class VoiceNoteArchive(
    val version: Int = 1,
    val bookmarks: List<VoiceNoteBookmark> = emptyList(),
)

/** JSON codec for timestamped voice-note bookmarks (array or archive envelope). */
object VoiceNoteBookmarkCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = true
        coerceInputValues = true
    }

    private val listSerializer = ListSerializer(VoiceNoteBookmark.serializer())
    private val prettyJson: Json = Json(from = json) { this.prettyPrint = true }

    fun encode(bookmarks: List<VoiceNoteBookmark>, prettyPrint: Boolean = false): String {
        val emitter = if (prettyPrint) prettyJson else json
        return emitter.encodeToString(listSerializer, bookmarks)
    }

    fun encodeArchive(bookmarks: List<VoiceNoteBookmark>, prettyPrint: Boolean = false): String {
        val emitter = if (prettyPrint) prettyJson else json
        return emitter.encodeToString(VoiceNoteArchive.serializer(), VoiceNoteArchive(bookmarks = bookmarks))
    }

    /** Decodes a raw JSON array or a [VoiceNoteArchive]; invalid input yields an empty list. */
    fun decode(text: String): List<VoiceNoteBookmark> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        return runCatching {
            if (trimmed.startsWith("[")) {
                json.decodeFromString(listSerializer, trimmed)
            } else {
                json.decodeFromString(VoiceNoteArchive.serializer(), trimmed).bookmarks
            }
        }.getOrDefault(emptyList())
    }

    fun decodeArchive(text: String): VoiceNoteArchive? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            if (trimmed.startsWith("[")) {
                VoiceNoteArchive(bookmarks = json.decodeFromString(listSerializer, trimmed))
            } else {
                json.decodeFromString(VoiceNoteArchive.serializer(), trimmed)
            }
        }.getOrNull()
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Deck state + controller
// ────────────────────────────────────────────────────────────────────────────

data class DeckState(
    val feed: PodcastFeed? = null,
    val itemIndex: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = PlaybackSpeed.DEFAULT,
    val volume: Float = 1f,
    val chapters: List<Chapter> = emptyList(),
    val currentChapterIndex: Int = -1,
    val silenceAnalysis: SilenceAnalysis? = null,
    val silenceSkipEnabled: Boolean = true,
    val silenceSavedMs: Long = 0L,
    val sleepTimer: SleepTimerState = SleepTimerState(),
    val bookmarks: List<VoiceNoteBookmark> = emptyList(),
) {
    val currentItem: FeedItem? get() = feed?.items?.getOrNull(itemIndex)
    val currentChapter: Chapter? get() = chapters.getOrNull(currentChapterIndex)
    val remainingMs: Long get() = (durationMs - positionMs).coerceAtLeast(0L)
    val effectiveVolume: Float get() = (volume * sleepTimer.audioVolumeScale).coerceIn(0f, 1f)
    val effectiveDisplayBrightness: Float get() = sleepTimer.displayBrightness
    val effectiveElectrochromicLevel: Int get() = sleepTimer.electrochromicLevel
    val currentItemBookmarks: List<VoiceNoteBookmark>
        get() {
            val id = currentItem?.id ?: return emptyList()
            return bookmarks.filter { it.itemId == id }
        }
}

/**
 * Spatial Podcast & Audiobook deck: feed ingestion, chapter navigation,
 * variable speed playback (0.75×–3.0×), RMS silence skipping, gentle sleep
 * timer with audio/brightness/electrochromic dimming, and timestamped
 * voice-note bookmarks with JSON persistence.
 */
class SpatialPodcastAudiobookDeck(
    private val trimmer: RmsSilenceTrimmer = RmsSilenceTrimmer(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val dimmer: ElectrochromicDimmerController? = null,
    sleepTimer: GentleSleepTimer? = null,
) {
    private val lock = Any()
    private val sleepTimer: GentleSleepTimer = sleepTimer ?: GentleSleepTimer(clock = clock, dimmer = dimmer)
    private val _state = MutableStateFlow(DeckState(sleepTimer = this.sleepTimer.state.value))
    val state: StateFlow<DeckState> = _state

    private var chapterMarkers: List<ChapterMarker> = emptyList()
    private var lastTickMs: Long? = null
    private var bookmarkCounter: Long = 0L

    // ── Feed loading + item selection ───────────────────────────────────────

    /** Parses [xml] as RSS or Atom and loads the resulting feed. */
    fun loadFeed(xml: String, nowMs: Long = clock()): PodcastFeed = synchronized(lock) {
        val feed = RssAtomFeedParser.parse(xml)
        applyFeed(feed, nowMs)
        feed
    }

    fun setFeed(feed: PodcastFeed, nowMs: Long = clock()): DeckState = synchronized(lock) {
        applyFeed(feed, nowMs)
    }

    private fun applyFeed(feed: PodcastFeed, nowMs: Long): DeckState {
        val updated = _state.value.copy(
            feed = feed,
            itemIndex = -1,
            isPlaying = false,
            positionMs = 0L,
            durationMs = 0L,
            chapters = emptyList(),
            currentChapterIndex = -1,
            silenceAnalysis = null,
            silenceSavedMs = 0L,
        )
        _state.value = updated
        chapterMarkers = emptyList()
        lastTickMs = null
        if (feed.items.isNotEmpty()) {
            selectItemInternal(0, nowMs)
        } else {
            syncSleepState()
        }
        return _state.value
    }

    fun selectItem(index: Int, nowMs: Long = clock()): Boolean = synchronized(lock) {
        selectItemInternal(index, nowMs)
    }

    fun selectItemById(itemId: String, nowMs: Long = clock()): Boolean = synchronized(lock) {
        val items = _state.value.feed?.items ?: return false
        val index = items.indexOfFirst { it.id == itemId }
        if (index < 0) return false
        selectItemInternal(index, nowMs)
    }

    private fun selectItemInternal(index: Int, nowMs: Long): Boolean {
        val items = _state.value.feed?.items ?: return false
        if (index !in items.indices) return false
        val item = items[index]
        chapterMarkers = emptyList()
        lastTickMs = nowMs.takeIf { _state.value.isPlaying }
        val duration = item.durationMs.coerceAtLeast(0L)
        val base = _state.value.copy(
            itemIndex = index,
            isPlaying = false,
            positionMs = 0L,
            durationMs = duration,
            chapters = emptyList(),
            currentChapterIndex = -1,
            silenceAnalysis = null,
            silenceSavedMs = 0L,
        )
        _state.value = base
        lastTickMs = null
        syncSleepState()
        return true
    }

    fun nextItem(nowMs: Long = clock()): Boolean = synchronized(lock) {
        val items = _state.value.feed?.items ?: return false
        val next = _state.value.itemIndex + 1
        if (next !in items.indices) return false
        selectItemInternal(next, nowMs)
    }

    fun previousItem(nowMs: Long = clock()): Boolean = synchronized(lock) {
        val items = _state.value.feed?.items ?: return false
        val previous = _state.value.itemIndex - 1
        if (_state.value.itemIndex < 0 || previous !in items.indices) return false
        selectItemInternal(previous, nowMs)
    }

    // ── Duration + chapters ─────────────────────────────────────────────────

    fun setDuration(durationMs: Long): DeckState = synchronized(lock) {
        val safeDuration = durationMs.coerceAtLeast(0L)
        val current = _state.value
        val clampedPosition = clampPosition(current.positionMs, safeDuration)
        val chapters = ChapterTimeline.normalize(chapterMarkers, safeDuration)
        val updated = current.copy(
            durationMs = safeDuration,
            positionMs = clampedPosition,
            chapters = chapters,
            currentChapterIndex = ChapterTimeline.indexAt(chapters, clampedPosition),
        )
        _state.value = updated
        updated
    }

    fun setChapters(markers: List<ChapterMarker>): DeckState = synchronized(lock) {
        chapterMarkers = markers.toList()
        val current = _state.value
        val chapters = ChapterTimeline.normalize(chapterMarkers, current.durationMs)
        val updated = current.copy(
            chapters = chapters,
            currentChapterIndex = ChapterTimeline.indexAt(chapters, current.positionMs),
        )
        _state.value = updated
        updated
    }

    fun clearChapters(): DeckState = synchronized(lock) {
        chapterMarkers = emptyList()
        val updated = _state.value.copy(chapters = emptyList(), currentChapterIndex = -1)
        _state.value = updated
        updated
    }

    fun seekToChapter(index: Int): Boolean = synchronized(lock) {
        val chapters = _state.value.chapters
        val chapter = chapters.getOrNull(index) ?: return false
        applySeek(chapter.startMs)
        true
    }

    fun nextChapter(): Boolean = synchronized(lock) {
        val chapters = _state.value.chapters
        if (chapters.isEmpty()) return false
        val current = ChapterTimeline.indexAt(chapters, _state.value.positionMs)
        val targetIndex = if (current < 0) 0 else current + 1
        if (targetIndex !in chapters.indices) return false
        applySeek(chapters[targetIndex].startMs)
        true
    }

    fun previousChapter(restartThresholdMs: Long = DEFAULT_CHAPTER_RESTART_MS): Boolean = synchronized(lock) {
        val current = _state.value
        val chapters = current.chapters
        if (chapters.isEmpty()) {
            if (current.positionMs > 0L) {
                applySeek(0L)
                return true
            }
            return false
        }
        val index = ChapterTimeline.indexAt(chapters, current.positionMs)
        if (index >= 0) {
            val chapter = chapters[index]
            if (current.positionMs - chapter.startMs > restartThresholdMs.coerceAtLeast(0L)) {
                applySeek(chapter.startMs)
                return true
            }
            if (index > 0) {
                applySeek(chapters[index - 1].startMs)
                return true
            }
        }
        if (current.positionMs > 0L) {
            applySeek(0L)
            return true
        }
        return false
    }

    // ── Transport ───────────────────────────────────────────────────────────

    fun play(nowMs: Long = clock()): Boolean = synchronized(lock) {
        val current = _state.value
        if (current.currentItem == null) return false
        var sleepState = current.sleepTimer
        if (sleepState.isCompleted) {
            sleepState = sleepTimer.cancel(nowMs)
        }
        val duration = current.durationMs
        val startPosition = if (duration > 0L && current.positionMs >= duration) 0L else current.positionMs
        val chapters = current.chapters
        _state.value = current.copy(
            isPlaying = true,
            positionMs = startPosition,
            sleepTimer = sleepState,
            currentChapterIndex = ChapterTimeline.indexAt(chapters, startPosition),
        )
        lastTickMs = nowMs
        true
    }

    fun pause(nowMs: Long = clock()): DeckState = synchronized(lock) {
        lastTickMs = null
        val current = _state.value
        if (!current.isPlaying) return current
        val updated = current.copy(isPlaying = false)
        _state.value = updated
        updated
    }

    fun togglePlay(nowMs: Long = clock()): Boolean = synchronized(lock) {
        if (_state.value.isPlaying) {
            pause(nowMs)
            false
        } else {
            play(nowMs)
        }
    }

    fun seekTo(positionMs: Long): DeckState = synchronized(lock) {
        applySeek(positionMs)
        _state.value
    }

    private fun applySeek(positionMs: Long) {
        val current = _state.value
        var target = clampPosition(positionMs.coerceAtLeast(0L), current.durationMs)
        val analysis = current.silenceAnalysis
        if (current.silenceSkipEnabled && analysis != null) {
            val snapped = analysis.skipFrom(target)
            if (snapped > target) target = clampPosition(snapped, current.durationMs)
        }
        val atEnd = current.durationMs > 0L && target >= current.durationMs
        val updated = current.copy(
            positionMs = target,
            isPlaying = if (atEnd) false else current.isPlaying,
            currentChapterIndex = ChapterTimeline.indexAt(current.chapters, target),
        )
        _state.value = updated
        if (atEnd) lastTickMs = null
    }

    fun skipBy(deltaMs: Long): DeckState = synchronized(lock) {
        applySeek(_state.value.positionMs + deltaMs)
        _state.value
    }

    /**
     * Advances playback using wall-clock time: updates the sleep timer and, if
     * playing, moves the playhead by `(nowMs - lastTickMs) × speed` with
     * silence regions skipped for free.
     */
    fun tick(nowMs: Long = clock()): DeckState = synchronized(lock) {
        val before = _state.value
        val timerState = if (before.sleepTimer.isActive) sleepTimer.tick(nowMs) else before.sleepTimer
        var updated = before.copy(sleepTimer = timerState)
        _state.value = updated

        if (before.isPlaying) {
            val previous = lastTickMs
            if (previous != null && nowMs > previous) {
                var delta = nowMs - previous
                if (timerState.isCompleted) {
                    delta = (timerState.endsAtMs - previous).coerceIn(0L, delta)
                }
                updated = advanceInternal(delta, countSilenceSaved = true)
            }
            lastTickMs = nowMs
            if (timerState.isCompleted) {
                lastTickMs = null
                if (updated.isPlaying) {
                    updated = updated.copy(isPlaying = false)
                    _state.value = updated
                }
            }
        } else {
            lastTickMs = null
        }
        updated
    }

    /**
     * Deterministically advances the playhead by [deltaRealMs] of wall-clock
     * time (scaled by the current playback speed) while playing.
     */
    fun advancePlayback(deltaRealMs: Long): DeckState = synchronized(lock) {
        if (deltaRealMs <= 0L) return _state.value
        advanceInternal(deltaRealMs, countSilenceSaved = true)
    }

    private fun advanceInternal(deltaRealMs: Long, countSilenceSaved: Boolean): DeckState {
        val current = _state.value
        if (!current.isPlaying || deltaRealMs <= 0L) return current
        val scaled = deltaRealMs.toDouble() * current.speed.toDouble()
        val advanceMs = scaled.roundToLong().coerceAtLeast(0L)
        if (advanceMs <= 0L) return current
        val analysis = if (current.silenceSkipEnabled) current.silenceAnalysis else null
        val (rawTarget, savedMs) = advanceWithSilence(current.positionMs, advanceMs, analysis)
        val duration = current.durationMs
        var target = rawTarget
        var ended = false
        if (duration > 0L && target >= duration) {
            target = duration
            ended = true
        }
        val newSaved = if (countSilenceSaved) current.silenceSavedMs + savedMs else current.silenceSavedMs
        val updated = current.copy(
            positionMs = target,
            isPlaying = if (ended) false else current.isPlaying,
            silenceSavedMs = newSaved,
            currentChapterIndex = ChapterTimeline.indexAt(current.chapters, target),
        )
        _state.value = updated
        if (ended) lastTickMs = null
        return updated
    }

    private fun advanceWithSilence(
        startPositionMs: Long,
        advanceMs: Long,
        analysis: SilenceAnalysis?,
    ): Pair<Long, Long> {
        if (analysis == null || analysis.skippedRegions.isEmpty()) {
            return (startPositionMs + advanceMs) to 0L
        }
        val regions = analysis.skippedRegions
        var position = startPositionMs
        var remaining = advanceMs
        var saved = 0L
        var guard = 0
        while (guard <= regions.size + 1) {
            guard++
            val containing = regions.firstOrNull { position >= it.startMs && position < it.endMs }
            if (containing != null) {
                val jumpTo = containing.endMs
                if (jumpTo > position) {
                    saved += jumpTo - position
                    position = jumpTo
                }
                continue
            }
            if (remaining <= 0L) break
            val next = regions.firstOrNull { it.startMs > position }
            if (next == null) {
                position += remaining
                remaining = 0L
                break
            }
            val distance = next.startMs - position
            if (remaining < distance) {
                position += remaining
                remaining = 0L
                break
            }
            position = next.startMs
            remaining -= distance
        }
        val containAtEnd = regions.firstOrNull { position >= it.startMs && position < it.endMs }
        if (containAtEnd != null) {
            saved += containAtEnd.endMs - position
            position = containAtEnd.endMs
        }
        return position to saved
    }

    // ── Variable playback speed ────────────────────────────────────────────

    fun setSpeed(speed: Float): Float = synchronized(lock) {
        val clamped = PlaybackSpeed.clamp(speed)
        val current = _state.value
        _state.value = current.copy(speed = clamped)
        clamped
    }

    fun speedUp(): Float = synchronized(lock) {
        setSpeed(PlaybackSpeed.nextPreset(_state.value.speed))
    }

    fun speedDown(): Float = synchronized(lock) {
        setSpeed(PlaybackSpeed.previousPreset(_state.value.speed))
    }

    fun setVolume(volume: Float): Float = synchronized(lock) {
        val clamped = when {
            volume.isNaN() || volume.isInfinite() -> _state.value.volume
            else -> volume.coerceIn(0f, 1f)
        }
        val current = _state.value
        _state.value = current.copy(volume = clamped)
        clamped
    }

    // ── RMS silence skip ────────────────────────────────────────────────────

    /**
     * Analyzes [samples] with the configured [trimmer] and stores the skip map
     * for the current item. If the item has no known duration, the analyzed
     * audio duration is adopted.
     */
    fun analyzeSilence(samples: ShortArray): SilenceAnalysis = synchronized(lock) {
        val analysis = trimmer.analyze(samples)
        val current = _state.value
        val duration = if (current.durationMs <= 0L) analysis.totalDurationMs else current.durationMs
        val chapters = ChapterTimeline.normalize(chapterMarkers, duration)
        var position = clampPosition(current.positionMs, duration)
        if (current.silenceSkipEnabled) {
            position = clampPosition(analysis.skipFrom(position), duration)
        }
        val updated = current.copy(
            durationMs = duration,
            positionMs = position,
            silenceAnalysis = analysis,
            chapters = chapters,
            currentChapterIndex = ChapterTimeline.indexAt(chapters, position),
        )
        _state.value = updated
        analysis
    }

    /** Trims silence from [samples] using the configured trimmer. */
    fun trimSilence(samples: ShortArray): ShortArray = trimmer.trim(samples)

    fun setSilenceSkipEnabled(enabled: Boolean): DeckState = synchronized(lock) {
        val current = _state.value
        var position = current.positionMs
        if (enabled && current.silenceAnalysis != null) {
            position = clampPosition(current.silenceAnalysis.skipFrom(position), current.durationMs)
        }
        val updated = current.copy(
            silenceSkipEnabled = enabled,
            positionMs = position,
            currentChapterIndex = ChapterTimeline.indexAt(current.chapters, position),
        )
        _state.value = updated
        updated
    }

    fun clearSilenceAnalysis(): DeckState = synchronized(lock) {
        val updated = _state.value.copy(silenceAnalysis = null)
        _state.value = updated
        updated
    }

    // ── Gentle sleep timer ──────────────────────────────────────────────────

    fun startSleepTimer(durationMs: Long, nowMs: Long = clock()): SleepTimerState = synchronized(lock) {
        val timerState = sleepTimer.start(durationMs, nowMs)
        val updated = _state.value.copy(sleepTimer = timerState)
        _state.value = updated
        timerState
    }

    fun cancelSleepTimer(nowMs: Long = clock()): SleepTimerState = synchronized(lock) {
        val timerState = sleepTimer.cancel(nowMs)
        val updated = _state.value.copy(sleepTimer = timerState)
        _state.value = updated
        timerState
    }

    // ── Voice-note bookmarks ────────────────────────────────────────────────

    /**
     * Adds a timestamped voice-note bookmark at the current playhead. Returns
     * `null` when no item is loaded or [note] is blank.
     */
    fun addVoiceNote(
        note: String,
        nowMs: Long = clock(),
        positionMs: Long = _state.value.positionMs,
    ): VoiceNoteBookmark? = synchronized(lock) {
        val current = _state.value
        val item = current.currentItem ?: return null
        val text = note.trim()
        if (text.isEmpty()) return null
        val position = clampPosition(positionMs.coerceAtLeast(0L), current.durationMs)
        val chapterIndex = ChapterTimeline.indexAt(current.chapters, position).takeIf { it >= 0 }
        val chapter = chapterIndex?.let { current.chapters.getOrNull(it) }
        val bookmark = VoiceNoteBookmark(
            id = "note-${bookmarkCounter++}-${item.id}-$position",
            itemId = item.id,
            itemTitle = item.title,
            positionMs = position,
            chapterIndex = chapter?.index,
            chapterTitle = chapter?.title,
            note = text,
            createdAtMs = nowMs,
            durationMs = current.durationMs,
        )
        val updated = current.copy(bookmarks = current.bookmarks + bookmark)
        _state.value = updated
        bookmark
    }

    fun deleteBookmark(bookmarkId: String): Boolean = synchronized(lock) {
        val current = _state.value
        val remaining = current.bookmarks.filterNot { it.id == bookmarkId }
        if (remaining.size == current.bookmarks.size) return false
        _state.value = current.copy(bookmarks = remaining)
        true
    }

    fun exportBookmarksJson(prettyPrint: Boolean = false): String = synchronized(lock) {
        VoiceNoteBookmarkCodec.encodeArchive(_state.value.bookmarks, prettyPrint)
    }

    /**
     * Replaces bookmarks with the decoded archive/array; returns imported
     * count. Invalid JSON leaves the existing bookmarks untouched.
     */
    fun importBookmarksJson(json: String): Int = synchronized(lock) {
        val archive = VoiceNoteBookmarkCodec.decodeArchive(json) ?: return 0
        val decoded = archive.bookmarks
            .filter { it.id.isNotBlank() && it.itemId.isNotBlank() && it.note.isNotBlank() }
            .map { bookmark ->
                bookmark.copy(
                    positionMs = bookmark.positionMs.coerceAtLeast(0L),
                    durationMs = bookmark.durationMs.coerceAtLeast(0L),
                    note = bookmark.note.trim(),
                )
            }
            .sortedWith(compareBy<VoiceNoteBookmark> { it.positionMs }.thenBy { it.createdAtMs })
        val updated = _state.value.copy(bookmarks = decoded)
        _state.value = updated
        decoded.size
    }

    /** Loads the bookmark at [bookmarkId] (switching items if required). */
    fun seekToBookmark(bookmarkId: String): Boolean = synchronized(lock) {
        val bookmark = _state.value.bookmarks.firstOrNull { it.id == bookmarkId } ?: return false
        val items = _state.value.feed?.items
        if (items != null && _state.value.currentItem?.id != bookmark.itemId) {
            val index = items.indexOfFirst { it.id == bookmark.itemId }
            if (index >= 0) selectItemInternal(index, clock())
        }
        if (_state.value.currentItem?.id != bookmark.itemId) return false
        applySeek(bookmark.positionMs)
        true
    }

    // ── Internal helpers ────────────────────────────────────────────────────

    private fun clampPosition(positionMs: Long, durationMs: Long): Long =
        if (durationMs > 0L) positionMs.coerceIn(0L, durationMs) else positionMs.coerceAtLeast(0L)

    private fun syncSleepState() {
        _state.value = _state.value.copy(sleepTimer = sleepTimer.state.value)
    }

    companion object {
        const val DEFAULT_CHAPTER_RESTART_MS: Long = 3_000L
    }
}
