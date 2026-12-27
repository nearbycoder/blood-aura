package com.bloodaura.workspace.search

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WebAppCatalog
import com.bloodaura.core.protocol.WindowKind
import kotlin.math.ln
import kotlin.math.pow

/** Filter buckets surfaced as pill chips above the spotlight results. */
enum class SpotlightCategory(val label: String, val glyph: String, val accentHex: String) {
    OPEN_WINDOW("Windows", "▣", "#38BDF8"),
    ANDROID_APP("Apps", "▤", "#A78BFA"),
    BLOOD_XR_WORLD("Worlds", "◈", "#FF3B5C"),
    MODE("Modes", "✦", "#F5B942"),
    TEMPLATE("Templates", "▦", "#22D3EE"),
    MACRO("Routines", "⚡", "#FF7A45"),
    WEB_URL("Web", "◎", "#34D399"),
}

/**
 * One searchable item surfaced by the spatial spotlight.
 *
 * [command] is the [AuraCommand] dispatched when the entry is accepted;
 * [keywords] lets hidden aliases, package names, voice phrases and URLs match
 * without cluttering the visible [title] / [subtitle].
 */
data class SpotlightEntry(
    val id: String,
    val title: String,
    val category: SpotlightCategory,
    val subtitle: String = "",
    val keywords: List<String> = emptyList(),
    val glyph: String = category.glyph,
    val command: AuraCommand? = null,
)

/**
 * A scored search result. [matchedIndices] are ascending character offsets into
 * [SpotlightEntry.title] suitable for highlighting, and [suggestedCommand] is
 * the command to run if the match is accepted.
 */
data class SpotlightMatch(
    val entry: SpotlightEntry,
    val score: Double,
    val matchedIndices: List<Int>,
    val suggestedCommand: AuraCommand?,
) {
    val category: SpotlightCategory get() = entry.category
}

/** A render-ready category pill with the number of matches it would show. */
data class SpotlightFilterPill(
    val category: SpotlightCategory?,
    val label: String,
    val glyph: String,
    val count: Int,
    val selected: Boolean,
)

/**
 * Instant, zero-dependency fuzzy spotlight search across installed Android
 * apps, open spatial windows, Blood XR worlds, Aura modes, workspace templates,
 * voice-routine macros and web URLs.
 *
 * Ranking blends field-weighted fuzzy matching (exact, prefix, word, acronym,
 * subsequence) with a decaying per-entry frecency boost built from
 * [recordSelection] calls. Queries that look like URLs or domains produce a
 * synthetic [SpotlightCategory.WEB_URL] result whose suggested command is an
 * [OpenAppCommand] with `kind = WindowKind.WEB_PANEL`.
 */
class SpatialSpotlightSearch(
    entries: List<SpotlightEntry> = defaultCatalog(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val entries: List<SpotlightEntry> = entries.toList()

    private data class FrecencyState(
        var decayedScore: Double,
        var lastSelectedAtMillis: Long,
        var selections: Int,
    )

    private data class FieldMatch(
        val score: Double,
        val indices: List<Int>,
        val fromTitle: Boolean = true,
    )

    private data class Candidate(
        val entry: SpotlightEntry,
        val score: Double,
        val matchedIndices: List<Int>,
        val order: Int,
    )

    private val lock = Any()
    private val frecency = mutableMapOf<String, FrecencyState>()

    /**
     * Runs a spotlight query.
     *
     * @param query raw user text; blank queries return all entries in the
     *   selected category ordered by frecency.
     * @param category optional pill filter; `null` searches every category.
     * @param limit maximum results returned.
     * @param nowMillis timestamp used for frecency decay (defaults to [clock]).
     */
    fun search(
        query: String,
        category: SpotlightCategory? = null,
        limit: Int = DEFAULT_LIMIT,
        nowMillis: Long = clock(),
    ): List<SpotlightMatch> {
        if (limit <= 0) return emptyList()
        val raw = query.trim()
        val normalizedQuery = raw.lowercase().replace(WHITESPACE_REGEX, " ")
        val directUrl = detectDirectUrl(raw)

        return synchronized(lock) {
            val candidates = ArrayList<Candidate>(entries.size + 1)

            if (directUrl != null && (category == null || category == SpotlightCategory.WEB_URL)) {
                val urlEntry = directUrlEntry(raw, directUrl)
                val urlScore = DIRECT_URL_SCORE + frecencyBoost(urlEntry.id, nowMillis)
                candidates += Candidate(
                    entry = urlEntry,
                    score = urlScore,
                    matchedIndices = raw.indices.toList(),
                    order = -1,
                )
            }

            if (raw.isEmpty()) {
                entries.forEachIndexed { index, entry ->
                    if (category != null && entry.category != category) return@forEachIndexed
                    val boost = frecencyBoost(entry.id, nowMillis)
                    candidates += Candidate(
                        entry = entry,
                        score = boost,
                        matchedIndices = emptyList(),
                        order = index,
                    )
                }
                return@synchronized candidates
                    .sortedWith(
                        compareByDescending<Candidate> { it.score }
                            .thenBy { it.entry.category.ordinal }
                            .thenBy { it.order },
                    )
                    .take(limit)
                    .map { it.toMatch() }
            }

            entries.forEachIndexed { index, entry ->
                if (category != null && entry.category != category) return@forEachIndexed
                val best = bestFieldMatch(normalizedQuery, entry) ?: return@forEachIndexed
                val titleIndices = if (best.fromTitle) {
                    best.indices
                } else {
                    scoreText(normalizedQuery, entry.title)?.indices ?: emptyList()
                }
                val boost = frecencyBoost(entry.id, nowMillis)
                candidates += Candidate(
                    entry = entry,
                    score = best.score + boost,
                    matchedIndices = titleIndices,
                    order = index,
                )
            }

            return@synchronized candidates
                .sortedWith(
                    compareByDescending<Candidate> { it.score }
                        .thenBy { it.entry.category.ordinal }
                        .thenBy { it.order },
                )
                .take(limit)
                .map { it.toMatch() }
        }
    }

    /**
     * Records that [entryId] was accepted, increasing its frecency score.
     * Repeated selections accumulate and older selections decay with a
     * seven-day half-life.
     */
    fun recordSelection(entryId: String, nowMillis: Long = clock()) {
        val id = entryId.trim()
        if (id.isEmpty()) return
        synchronized(lock) {
            val existing = frecency[id]
            if (existing == null) {
                frecency[id] = FrecencyState(
                    decayedScore = 1.0,
                    lastSelectedAtMillis = nowMillis,
                    selections = 1,
                )
            } else {
                val age = (nowMillis - existing.lastSelectedAtMillis).coerceAtLeast(0L)
                existing.decayedScore = existing.decayedScore * decayFactor(age) + 1.0
                existing.lastSelectedAtMillis = maxOf(existing.lastSelectedAtMillis, nowMillis)
                existing.selections += 1
            }
        }
    }

    /** Convenience overload accepting a [SpotlightEntry]. */
    fun recordSelection(entry: SpotlightEntry, nowMillis: Long = clock()) {
        recordSelection(entry.id, nowMillis)
    }

    /** Current decayed frecency weight for [entryId], 0 when never selected. */
    fun frecencyScore(entryId: String, nowMillis: Long = clock()): Double {
        synchronized(lock) {
            return frecency[entryId]?.let { state ->
                val age = (nowMillis - state.lastSelectedAtMillis).coerceAtLeast(0L)
                state.decayedScore * decayFactor(age)
            } ?: 0.0
        }
    }

    /** Number of times [entryId] has been selected since creation or [clearHistory]. */
    fun selectionCount(entryId: String): Int = synchronized(lock) {
        frecency[entryId]?.selections ?: 0
    }

    /** Forgets all recorded selection history. */
    fun clearHistory() {
        synchronized(lock) { frecency.clear() }
    }

    /**
     * Builds the category filter pills for the pill bar. The first pill is the
     * "All" bucket (`category = null`) followed by every [SpotlightCategory]
     * with its live match count for [query].
     */
    fun categoryFilterPills(
        query: String = "",
        selected: SpotlightCategory? = null,
        nowMillis: Long = clock(),
    ): List<SpotlightFilterPill> {
        val pills = ArrayList<SpotlightFilterPill>(SpotlightCategory.entries.size + 1)
        val total = search(query, category = null, limit = Int.MAX_VALUE, nowMillis = nowMillis).size
        pills += SpotlightFilterPill(
            category = null,
            label = "All",
            glyph = "✳",
            count = total,
            selected = selected == null,
        )
        for (category in SpotlightCategory.entries) {
            val count = search(query, category = category, limit = Int.MAX_VALUE, nowMillis = nowMillis).size
            pills += SpotlightFilterPill(
                category = category,
                label = category.label,
                glyph = category.glyph,
                count = count,
                selected = selected == category,
            )
        }
        return pills
    }

    /**
     * Returns the normalized URL when [query] should be treated as a direct
     * web destination (explicit scheme, `www.` host, domain-like host with a
     * path/port, or localhost), otherwise `null`.
     */
    fun detectDirectUrl(query: String): String? {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        val lower = trimmed.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            if (lower.length <= lower.indexOf("://") + 3) return null
            return trimmed
        }
        if (lower.startsWith("www.")) {
            val rest = lower.removePrefix("www.")
            if (rest.isEmpty() || rest.startsWith('.')) return null
            return "https://${lowercaseAuthority(trimmed)}"
        }
        if (LOCALHOST_REGEX.matches(lower)) {
            return "http://${lowercaseAuthority(trimmed)}"
        }
        if (IPV4_REGEX.matches(lower)) {
            return "http://${lowercaseAuthority(trimmed)}"
        }
        if (DOMAIN_REGEX.matches(lower)) {
            return "https://${lowercaseAuthority(trimmed)}"
        }
        return null
    }

    private fun lowercaseAuthority(urlWithoutScheme: String): String {
        val authorityEnd = urlWithoutScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) urlWithoutScheme.length else it }
        return urlWithoutScheme.substring(0, authorityEnd).lowercase() + urlWithoutScheme.substring(authorityEnd)
    }

    /** True when [detectDirectUrl] recognizes [query] as a URL / domain. */
    fun isDirectUrl(query: String): Boolean = detectDirectUrl(query) != null

    private fun Candidate.toMatch(): SpotlightMatch = SpotlightMatch(
        entry = entry,
        score = score,
        matchedIndices = matchedIndices,
        suggestedCommand = entry.command,
    )

    private fun directUrlEntry(raw: String, normalizedUrl: String): SpotlightEntry = SpotlightEntry(
        id = "url:$normalizedUrl",
        title = raw,
        category = SpotlightCategory.WEB_URL,
        subtitle = "Open in Web Panel · $normalizedUrl",
        keywords = listOf(normalizedUrl, "url", "web", "browser"),
        glyph = "↗",
        command = OpenAppCommand(
            target = normalizedUrl,
            kind = WindowKind.WEB_PANEL,
        ),
    )

    private fun bestFieldMatch(query: String, entry: SpotlightEntry): FieldMatch? {
        var best: FieldMatch? = null

        fun consider(match: FieldMatch?, weight: Double, fromTitle: Boolean) {
            if (match == null) return
            val weighted = FieldMatch(match.score * weight, match.indices, fromTitle)
            val current = best
            if (current == null || weighted.score > current.score) best = weighted
        }

        consider(scoreText(query, entry.title), TITLE_WEIGHT, fromTitle = true)
        if (entry.subtitle.isNotBlank()) {
            consider(scoreText(query, entry.subtitle, allowFuzzy = false), SUBTITLE_WEIGHT, fromTitle = false)
        }
        for (keyword in entry.keywords) {
            if (keyword.isNotBlank()) {
                consider(scoreText(query, keyword, allowFuzzy = false), KEYWORD_WEIGHT, fromTitle = false)
            }
        }
        if (entry.id.isNotBlank()) {
            consider(scoreText(query, entry.id, allowFuzzy = false), ID_WEIGHT, fromTitle = false)
        }
        return best
    }

    /**
     * Scores [query] against a single [text] field. Returns null when there is
     * no match, otherwise a score plus ascending match offsets into [text].
     */
    private fun scoreText(query: String, text: String, allowFuzzy: Boolean = true): FieldMatch? {
        if (query.isEmpty() || text.isEmpty()) return null
        val q = query.lowercase()
        val t = text.lowercase()

        if (t == q) {
            return FieldMatch(1000.0, text.indices.toList())
        }

        if (t.startsWith(q)) {
            val ratio = q.length.toDouble() / t.length
            val wordBoundaryBonus = if (q.length == t.length || !t[q.length].isLetterOrDigit()) 25.0 else 0.0
            return FieldMatch(860.0 + 70.0 * ratio + wordBoundaryBonus, (0 until q.length).toList())
        }

        val words = wordSpans(t)

        // Full-word token match ("docs" → "Google Docs").
        var bestWordScore = Double.NEGATIVE_INFINITY
        var bestWordIndices: List<Int>? = null
        for (span in words) {
            val word = t.substring(span.first, span.last + 1)
            if (word == q) {
                val positionBonus = 30.0 * (1.0 - span.first.toDouble() / t.length)
                val score = 900.0 + positionBonus
                if (score > bestWordScore) {
                    bestWordScore = score
                    bestWordIndices = span.toList()
                }
            }
        }
        if (bestWordIndices != null) {
            return FieldMatch(bestWordScore, bestWordIndices)
        }

        // Token prefix match ("ytm" style handled below; this covers "cine" → "Cinema").
        var bestPrefixScore = Double.NEGATIVE_INFINITY
        var bestPrefixIndices: List<Int>? = null
        for (span in words) {
            val word = t.substring(span.first, span.last + 1)
            if (word.startsWith(q)) {
                val ratio = q.length.toDouble() / word.length
                val positionBonus = 20.0 * (1.0 - span.first.toDouble() / t.length)
                val score = 790.0 + 80.0 * ratio + positionBonus
                if (score > bestPrefixScore) {
                    bestPrefixScore = score
                    bestPrefixIndices = (span.first until span.first + q.length).toList()
                }
            }
        }
        if (bestPrefixIndices != null) {
            return FieldMatch(bestPrefixScore, bestPrefixIndices)
        }

        if (!allowFuzzy) return null

        // Acronym match across multiple words ("bh" → Blood Hunt, "ic" → IMAX Cinema).
        if (words.size >= 2 && q.length >= 2 && !q.contains(' ')) {
            val initials = CharArray(words.size) { t[words[it].first] }
            val initialsString = String(initials)
            if (initialsString == q) {
                val boundaryBonus = if (words.first().first == 0) 15.0 else 0.0
                val score = (800.0 + 60.0 * (q.length.toDouble() / initialsString.length) + boundaryBonus)
                return FieldMatch(score, words.map { it.first })
            }
            if (initialsString.startsWith(q)) {
                val score = 735.0 + 50.0 * (q.length.toDouble() / initialsString.length)
                return FieldMatch(score, words.take(q.length).map { it.first })
            }
        }

        // Fuzzy subsequence ("yt" → YouTube, "spfy" → Spotify).
        val indices = subsequenceIndices(q, t) ?: return null
        val first = indices.first()
        val last = indices.last()
        val span = (last - first + 1).toDouble()
        val coverage = q.length.toDouble() / t.length
        val density = q.length.toDouble() / span
        var consecutive = 0
        var boundaryHits = 0
        for (i in indices.indices) {
            val index = indices[i]
            if (index == 0 || !t[index - 1].isLetterOrDigit()) boundaryHits++
            if (i > 0 && index == indices[i - 1] + 1) consecutive++
        }
        val startBonus = 25.0 * (1.0 - first.toDouble() / t.length)
        val rawScore = 250.0 +
            220.0 * coverage +
            110.0 * density +
            12.0 * consecutive +
            14.0 * boundaryHits +
            startBonus
        return FieldMatch(rawScore.coerceAtMost(750.0), indices.toList())
    }

    private fun subsequenceIndices(query: String, text: String): IntArray? {
        if (query.length > text.length) return null
        val result = IntArray(query.length)
        var searchFrom = 0
        for (i in query.indices) {
            val target = query[i]
            var found = -1
            for (j in searchFrom until text.length) {
                if (text[j] == target) {
                    found = j
                    break
                }
            }
            if (found < 0) return null
            result[i] = found
            searchFrom = found + 1
        }
        return result
    }

    private fun wordSpans(text: String): List<IntRange> {
        val spans = ArrayList<IntRange>()
        var start = -1
        for (index in text.indices) {
            val boundary = text[index].isLetterOrDigit()
            if (boundary && start < 0) start = index
            if (!boundary && start >= 0) {
                spans += start until index
                start = -1
            }
        }
        if (start >= 0) spans += start until text.length
        return spans
    }

    private fun decayFactor(ageMillis: Long): Double =
        if (ageMillis <= 0L) 1.0 else 0.5.pow(ageMillis.toDouble() / HALF_LIFE_MILLIS)

    private fun frecencyBoost(entryId: String, nowMillis: Long): Double {
        val state = frecency[entryId] ?: return 0.0
        val age = (nowMillis - state.lastSelectedAtMillis).coerceAtLeast(0L)
        val decayed = state.decayedScore * decayFactor(age)
        if (decayed <= 0.0) return 0.0
        return (ln(1.0 + decayed) * FRECENCY_MULTIPLIER).coerceAtMost(MAX_FRECENCY_BOOST)
    }

    companion object {
        const val DEFAULT_LIMIT: Int = 20
        const val HALF_LIFE_MILLIS: Long = 7L * 24L * 60L * 60L * 1000L
        const val MAX_FRECENCY_BOOST: Double = 180.0
        private const val DIRECT_URL_SCORE: Double = 1400.0
        private const val TITLE_WEIGHT: Double = 1.0
        private const val SUBTITLE_WEIGHT: Double = 0.68
        private const val KEYWORD_WEIGHT: Double = 0.62
        private const val ID_WEIGHT: Double = 0.52
        private const val FRECENCY_MULTIPLIER: Double = 48.0

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val DOMAIN_REGEX = Regex(
            "^(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,}(?::\\d{1,5})?(?:[/?#].*)?$",
        )
        private val LOCALHOST_REGEX = Regex("^localhost(?::\\d{1,5})?(?:[/?#].*)?$")
        private val IPV4_REGEX = Regex("^(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?(?:[/?#].*)?$")

        /** Builds a spotlight entry for an already-open spatial window. */
        fun openWindowEntry(window: SpatialWindow): SpotlightEntry = SpotlightEntry(
            id = "window:${window.id}",
            title = window.title,
            category = SpotlightCategory.OPEN_WINDOW,
            subtitle = "${window.kind.label} · ${window.target}",
            keywords = listOf(window.id, window.kind.label, window.target, window.slotLabel),
            glyph = "▣",
            command = FocusWindowCommand(windowId = window.id),
        )

        /** Builds a spotlight entry for an installed Android app. */
        fun androidAppEntry(
            packageName: String,
            label: String,
            category: String = "Android Apps",
            glyph: String = "▤",
        ): SpotlightEntry = SpotlightEntry(
            id = "app:$packageName",
            title = label,
            category = SpotlightCategory.ANDROID_APP,
            subtitle = category,
            keywords = listOf(packageName, category),
            glyph = glyph,
            command = OpenAppCommand(target = packageName, kind = WindowKind.ANDROID_APP),
        )

        /**
         * Curated default catalogue combining installed apps, Blood XR worlds,
         * Aura modes, workspace templates, voice-routine macros and web apps.
         * Pass [openWindows] to splice live open windows in at the top of the
         * result set (Windows bucket).
         */
        fun defaultCatalog(openWindows: List<SpatialWindow> = emptyList()): List<SpotlightEntry> {
            val result = ArrayList<SpotlightEntry>()

            openWindows.forEach { result += openWindowEntry(it) }

            // Installed Android apps (fallback catalogue matching the launcher).
            val apps = listOf(
                Triple("com.android.chrome", "Chrome", "Browser"),
                Triple("com.google.android.youtube", "YouTube", "Media"),
                Triple("com.google.android.apps.youtube.music", "YouTube Music", "Media"),
                Triple("com.spotify.music", "Spotify", "Media"),
                Triple("com.netflix.mediaclient", "Netflix", "Cinema"),
                Triple("com.google.android.gm", "Gmail", "Productivity"),
                Triple("com.google.android.apps.docs", "Drive", "Productivity"),
                Triple("com.google.android.calendar", "Calendar", "Productivity"),
                Triple("com.google.android.apps.maps", "Maps", "Productivity"),
                Triple("com.google.android.apps.photos", "Photos", "Media"),
                Triple("com.google.android.apps.messaging", "Messages", "Social"),
                Triple("com.discord", "Discord", "Social"),
                Triple("com.slack", "Slack", "Productivity"),
                Triple("com.android.camera", "Camera", "Utility"),
                Triple("com.android.settings", "Settings", "System"),
                Triple("com.android.deskclock", "Clock", "Utility"),
            )
            apps.forEach { (pkg, label, category) ->
                result += androidAppEntry(pkg, label, category)
            }

            // Blood XR worlds.
            BloodXrCatalog.WORLDS.forEach { world ->
                result += SpotlightEntry(
                    id = "world:${world.id}",
                    title = world.title,
                    category = SpotlightCategory.BLOOD_XR_WORLD,
                    subtitle = world.subtitle,
                    keywords = listOf(world.id, world.category, "world", "xr", "3d"),
                    glyph = "◈",
                    command = LaunchBloodXrWorldCommand(worldId = world.id),
                )
            }

            // Aura experience modes.
            AuraMode.entries.forEach { mode ->
                result += SpotlightEntry(
                    id = "mode:${mode.wire}",
                    title = mode.label,
                    category = SpotlightCategory.MODE,
                    subtitle = mode.description,
                    keywords = listOf(mode.wire, "mode", "experience", "preset"),
                    glyph = "✦",
                    command = SwitchModeCommand(mode = mode),
                )
            }

            // Workspace layout / template presets.
            val templates = listOf(
                TemplateSeed(
                    "IMAX Movie Night",
                    "Theater layout, max dimming and Bose cinema audio",
                    listOf("template", "movie", "cinema", "film", "theater", "night"),
                ),
                TemplateSeed(
                    "Deep Focus Pod",
                    "Single pinned workspace with distraction dimming",
                    listOf("template", "focus", "work", "study", "deep"),
                ),
                TemplateSeed(
                    "Gaming Cockpit",
                    "120Hz cockpit with USB-C DP-In and crosshair HUD",
                    listOf("template", "game", "gaming", "cockpit", "120hz", "console"),
                ),
                TemplateSeed(
                    "Productivity Arc",
                    "Curved panoramic work arc with docs and calendar",
                    listOf("template", "work", "office", "productivity", "panoramic"),
                ),
                TemplateSeed(
                    "Spatial Party Mix",
                    "Carousel ring blending worlds, music and social panels",
                    listOf("template", "party", "social", "sandbox", "friends"),
                ),
            )
            templates.forEach { seed ->
                result += SpotlightEntry(
                    id = "template:${seed.name.lowercase().replace(' ', '-')}",
                    title = seed.name,
                    category = SpotlightCategory.TEMPLATE,
                    subtitle = seed.subtitle,
                    keywords = seed.keywords,
                    glyph = "▦",
                    command = LoadWorkspaceSnapshotCommand(snapshotName = seed.name),
                )
            }

            // Voice-routine macros.
            val macros = listOf(
                MacroSeed(
                    "Movie Night Routine",
                    "Voice routine · dim lights, enter cinema mode, cue media",
                    listOf("voice", "routine", "macro", "cinema", "movie", "lights"),
                    AuraMode.IMAX_CINEMA,
                ),
                MacroSeed(
                    "Morning Briefing",
                    "Voice routine · command center, calendar and news panels",
                    listOf("voice", "routine", "macro", "morning", "briefing", "calendar"),
                    AuraMode.COMMAND_CENTER,
                ),
                MacroSeed(
                    "Enter Gaming Rig",
                    "Voice routine · high refresh gaming cockpit and DP-In",
                    listOf("voice", "routine", "macro", "gaming", "rig", "low latency"),
                    AuraMode.HYPER_GAMING,
                ),
                MacroSeed(
                    "Focus Deep Work",
                    "Voice routine · silence notifications and pin primary app",
                    listOf("voice", "routine", "macro", "focus", "work", "silence"),
                    AuraMode.FOCUS_POD,
                ),
                MacroSeed(
                    "Party Sandbox",
                    "Voice routine · spatial party worlds, music and social",
                    listOf("voice", "routine", "macro", "party", "sandbox", "social"),
                    AuraMode.SPATIAL_PARTY,
                ),
            )
            macros.forEach { seed ->
                result += SpotlightEntry(
                    id = "macro:${seed.title.lowercase().replace(' ', '-')}",
                    title = seed.title,
                    category = SpotlightCategory.MACRO,
                    subtitle = seed.subtitle,
                    keywords = seed.keywords,
                    glyph = "⚡",
                    command = SwitchModeCommand(mode = seed.mode),
                )
            }

            // Curated web apps open as web panels.
            WebAppCatalog.ENTRIES.forEach { web ->
                val bareHost = web.url
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .removePrefix("www.")
                result += SpotlightEntry(
                    id = "web:${web.id}",
                    title = web.label,
                    category = SpotlightCategory.WEB_URL,
                    subtitle = web.url,
                    keywords = listOf(web.id, web.category, web.url, bareHost, "web", "site"),
                    glyph = "◎",
                    command = OpenAppCommand(target = web.url, kind = WindowKind.WEB_PANEL),
                )
            }

            return result
        }

        private data class TemplateSeed(
            val name: String,
            val subtitle: String,
            val keywords: List<String>,
        )

        private data class MacroSeed(
            val title: String,
            val subtitle: String,
            val keywords: List<String>,
            val mode: AuraMode,
        )
    }
}
