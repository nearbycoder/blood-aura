package com.bloodaura.workspace.search

import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialSpotlightSearchTest {

    private val search = SpatialSpotlightSearch()

    // ── Acronym + fuzzy matching ─────────────────────────────────────────────

    @Test
    fun acronym_yt_ranksYouTubeFirst() {
        val results = search.search("yt")
        assertTrue(results.isNotEmpty())
        val top = results.first()
        assertEquals("YouTube", top.entry.title)
        assertEquals(SpotlightCategory.ANDROID_APP, top.entry.category)
        assertEquals(listOf(0, 3), top.matchedIndices)
    }

    @Test
    fun acronym_az_ranksAuraZenFirst() {
        val results = search.search("az")
        assertTrue(results.isNotEmpty())
        val top = results.first()
        assertEquals("Aura Zen", top.entry.title)
        assertEquals(SpotlightCategory.BLOOD_XR_WORLD, top.entry.category)
        assertEquals(listOf(0, 5), top.matchedIndices)
    }

    @Test
    fun acronym_ic_ranksImaxCinemaFirst() {
        val results = search.search("ic")
        assertTrue(results.isNotEmpty())
        val top = results.first()
        assertEquals("IMAX Cinema", top.entry.title)
        assertEquals(SpotlightCategory.MODE, top.entry.category)
        assertEquals(listOf(0, 5), top.matchedIndices)
        val command = top.suggestedCommand
        assertTrue(command is SwitchModeCommand)
        assertEquals(AuraMode.IMAX_CINEMA, (command as SwitchModeCommand).mode)
    }

    @Test
    fun subsequence_fuzzy_matchesSpotifyAndYouTubeMusic() {
        val spotify = search.search("spfy", SpotlightCategory.ANDROID_APP)
        assertTrue(spotify.isNotEmpty())
        assertEquals("Spotify", spotify.first().entry.title)
        assertEquals(listOf(0, 1, 5, 6), spotify.first().matchedIndices)

        val ytm = search.search("ytm")
        assertTrue(ytm.isNotEmpty())
        assertEquals("YouTube Music", ytm.first().entry.title)
    }

    @Test
    fun prefix_and_word_matching_areCaseInsensitiveAndTrimmed() {
        val prefixed = search.search("  YOU  ")
        assertTrue(prefixed.isNotEmpty())
        assertEquals("YouTube", prefixed.first().entry.title)

        val word = search.search("docs", SpotlightCategory.WEB_URL)
        assertTrue(word.isNotEmpty())
        assertEquals("Google Docs", word.first().entry.title)

        val fullWord = search.search("cinema", SpotlightCategory.MODE)
        assertTrue(fullWord.isNotEmpty())
        assertEquals("IMAX Cinema", fullWord.first().entry.title)
    }

    @Test
    fun exactTitleOutranksWeakerMatches() {
        val under = search.search("dc", SpotlightCategory.ANDROID_APP).firstOrNull { it.entry.title == "Discord" }
        assertNotNull(under)
        assertEquals(SpotlightCategory.ANDROID_APP, under!!.entry.category)

        val exact = search.search("Discord", SpotlightCategory.ANDROID_APP).first()
        assertEquals("Discord", exact.entry.title)
        assertTrue(exact.score >= 1000.0)
        assertTrue(exact.matchedIndices == (0 until "Discord".length).toList())
    }

    @Test
    fun matchedIndices_areValidSortedTitleOffsets() {
        val queries = listOf("yt", "az", "ic", "spfy", "docs", "g", "imax", "party")
        for (query in queries) {
            for (match in search.search(query, limit = 15)) {
                val indices = match.matchedIndices
                assertTrue("indices must be sorted: $indices", indices == indices.sorted())
                assertTrue("indices must be distinct: $indices", indices == indices.distinct())
                indices.forEach { index ->
                    assertTrue(index >= 0 && index < match.entry.title.length)
                }
            }
        }
    }

    @Test
    fun noMatch_returnsEmptyList() {
        assertTrue(search.search("zzqqxx").isEmpty())
    }

    // ── Category filter pills ────────────────────────────────────────────────

    @Test
    fun categoryFilter_restrictsResultsToSelectedPill() {
        val apps = search.search("yt", SpotlightCategory.ANDROID_APP)
        assertTrue(apps.isNotEmpty())
        assertTrue(apps.all { it.entry.category == SpotlightCategory.ANDROID_APP })

        val web = search.search("yt", SpotlightCategory.WEB_URL)
        assertTrue(web.isNotEmpty())
        assertTrue(web.all { it.entry.category == SpotlightCategory.WEB_URL })
        assertEquals("YouTube", web.first().entry.title)

        val worlds = search.search("synth", SpotlightCategory.BLOOD_XR_WORLD)
        assertTrue(worlds.isNotEmpty())
        assertTrue(worlds.all { it.entry.category == SpotlightCategory.BLOOD_XR_WORLD })
        assertEquals("Aura Synth", worlds.first().entry.title)

        val modes = search.search("blood", SpotlightCategory.MODE)
        assertFalse(modes.any { it.entry.category == SpotlightCategory.BLOOD_XR_WORLD })
    }

    @Test
    fun categoryFilterPills_includeAllCategoriesWithLiveCounts() {
        val pills = search.categoryFilterPills()
        assertEquals(SpotlightCategory.entries.size + 1, pills.size)
        val all = pills.first()
        assertNull(all.category)
        assertEquals("All", all.label)
        assertTrue(all.selected)
        assertEquals(SpotlightCategory.entries.size, pills.count { it.category != null })
        assertEquals(54, all.count)
        assertEquals(all.count, pills.filter { it.category != null }.sumOf { it.count })

        val ytPills = search.categoryFilterPills(query = "yt", selected = SpotlightCategory.WEB_URL)
        val webPill = ytPills.first { it.category == SpotlightCategory.WEB_URL }
        assertTrue(webPill.selected)
        assertTrue(webPill.count >= 1)
        val appPill = ytPills.first { it.category == SpotlightCategory.ANDROID_APP }
        assertFalse(appPill.selected)
        assertTrue(appPill.count >= 2)
        assertTrue(ytPills.first { it.category == SpotlightCategory.MODE }.count == 0)
        // "yt" matches only the YouTube web app plus two Android apps.
        assertEquals(2, appPill.count)
        assertEquals(1, webPill.count)
        // Aura S-y-n-t-h, letter by letter.
        assertEquals(1, ytPills.first { it.category == SpotlightCategory.BLOOD_XR_WORLD }.count)
    }

    // ── Direct URL detection ─────────────────────────────────────────────────

    @Test
    fun directUrl_domainProducesWebPanelOpenCommand() {
        val results = search.search("github.com")
        assertTrue(results.isNotEmpty())
        val top = results.first()
        assertEquals(SpotlightCategory.WEB_URL, top.entry.category)
        assertTrue(top.entry.id.startsWith("url:"))
        assertEquals("github.com", top.entry.title)
        assertEquals((0 until "github.com".length).toList(), top.matchedIndices)

        val command = top.suggestedCommand
        assertTrue(command is OpenAppCommand)
        command as OpenAppCommand
        assertEquals(WindowKind.WEB_PANEL, command.kind)
        assertEquals("https://github.com", command.target)
        assertEquals(WindowKind.WEB_PANEL, command.kind)
        // Outranks the curated GitHub web-app catalogue entry.
        assertEquals(1400.0, top.score, 0.001)
        val catalog = results.firstOrNull { it.entry.id == "web:github" }
        assertNotNull(catalog)
        assertTrue(top.score > catalog!!.score)
    }

    @Test
    fun directUrl_variantsAreNormalized() {
        assertEquals("https://github.com", search.detectDirectUrl("github.com"))
        assertEquals("https://github.com", search.detectDirectUrl("  GitHub.com  "))
        assertEquals("https://www.example.com/path?q=1", search.detectDirectUrl("www.example.com/path?q=1"))
        assertEquals("https://example.com/a?b=1", search.detectDirectUrl("https://example.com/a?b=1"))
        assertEquals("http://localhost:8080", search.detectDirectUrl("localhost:8080"))
        assertEquals("http://192.168.4.2", search.detectDirectUrl("192.168.4.2"))
        assertNull(search.detectDirectUrl("youtube"))
        assertNull(search.detectDirectUrl("blood hunt"))
        assertNull(search.detectDirectUrl("github.com extra"))
        assertNull(search.detectDirectUrl(""))
        assertNull(search.detectDirectUrl("http://"))
        assertFalse(search.isDirectUrl("just a query"))
        assertTrue(search.isDirectUrl("github.com"))
    }

    @Test
    fun directUrl_respectsCategoryFilter() {
        val webOnly = search.search("github.com", SpotlightCategory.WEB_URL)
        assertTrue(webOnly.isNotEmpty())
        assertEquals(SpotlightCategory.WEB_URL, webOnly.first().entry.category)

        val modes = search.search("github.com", SpotlightCategory.MODE)
        assertTrue(modes.none { it.entry.id.startsWith("url:") })
        assertTrue(modes.none { it.entry.category == SpotlightCategory.WEB_URL })

        val apps = search.search("github.com", SpotlightCategory.ANDROID_APP)
        assertTrue(apps.none { it.suggestedCommand is OpenAppCommand && it.suggestedCommand?.kind == WindowKind.WEB_PANEL })
    }

    // ── Frecency ranking ─────────────────────────────────────────────────────

    private fun frecencySearch(clockRef: LongArray): SpatialSpotlightSearch {
        val a = SpotlightEntry(
            id = "a",
            title = "Alpha Beta",
            category = SpotlightCategory.MODE,
            command = SwitchModeCommand(AuraMode.COMMAND_CENTER),
        )
        val b = SpotlightEntry(
            id = "b",
            title = "Alpha Gamma",
            category = SpotlightCategory.MODE,
            command = SwitchModeCommand(AuraMode.FOCUS_POD),
        )
        return SpatialSpotlightSearch(listOf(a, b)) { clockRef[0] }
    }

    @Test
    fun frecency_recordSelectionPromotesEntry() {
        val now = LongArray(1) { 1_000_000L }
        val engine = frecencySearch(now)

        assertEquals("Alpha Beta", engine.search("alpha").first().entry.title)
        assertEquals(0, engine.selectionCount("b"))
        assertEquals(0.0, engine.frecencyScore("b"), 0.0001)

        repeat(10) { engine.recordSelection("b") }

        assertEquals(10, engine.selectionCount("b"))
        assertTrue(engine.frecencyScore("b") > 9.9)
        val results = engine.search("alpha")
        assertEquals("Alpha Gamma", results.first().entry.title)
        assertEquals("b", results.first().entry.id)
        assertTrue(results.first().score > results[1].score)
    }

    @Test
    fun frecency_decaysOverTimeAndIsBounded() {
        val now = LongArray(1) { 5_000_000L }
        val engine = frecencySearch(now)
        repeat(8) { engine.recordSelection("a") }
        val fresh = engine.frecencyScore("a")
        assertTrue(fresh > 7.9)

        now[0] += SpatialSpotlightSearch.HALF_LIFE_MILLIS
        val halfLife = engine.frecencyScore("a")
        assertEquals(fresh / 2.0, halfLife, 0.0001)

        now[0] += SpatialSpotlightSearch.HALF_LIFE_MILLIS * 10
        val stale = engine.frecencyScore("a")
        assertTrue(stale < 0.05)

        // Huge selection counts still respect the boost cap.
        val capNow = LongArray(1) { 9_000_000L }
        val single = SpotlightEntry("b", "Alpha Gamma", SpotlightCategory.MODE)
        val capped = SpatialSpotlightSearch(listOf(single)) { capNow[0] }
        repeat(500) { capped.recordSelection("b", capNow[0]) }
        val boostedScore = capped.search("alpha").single().score
        val baseScore = capped.search(
            "alpha",
            nowMillis = capNow[0] + SpatialSpotlightSearch.HALF_LIFE_MILLIS * 1_000,
        ).single().score
        assertEquals(SpatialSpotlightSearch.MAX_FRECENCY_BOOST, boostedScore - baseScore, 0.01)
    }

    @Test
    fun frecency_oldSelectionDoesNotBeatFreshSelection() {
        val now = LongArray(1) { 10_000_000L }
        val engine = frecencySearch(now)
        repeat(3) { engine.recordSelection("a", now[0]) }
        now[0] += SpatialSpotlightSearch.HALF_LIFE_MILLIS * 4
        repeat(3) { engine.recordSelection("b", now[0]) }
        assertEquals("Alpha Gamma", engine.search("alpha").first().entry.title)
        assertTrue(engine.frecencyScore("b") > engine.frecencyScore("a"))
    }

    @Test
    fun frecency_clearHistoryResetsRankingAndCounts() {
        val now = LongArray(1) { 42_000L }
        val engine = frecencySearch(now)
        repeat(5) { engine.recordSelection("b") }
        assertEquals("Alpha Gamma", engine.search("alpha").first().entry.title)
        engine.clearHistory()
        assertEquals(0, engine.selectionCount("b"))
        assertEquals(0.0, engine.frecencyScore("b"), 0.0001)
        assertEquals("Alpha Beta", engine.search("alpha").first().entry.title)
    }

    @Test
    fun blankQuery_returnsEntriesOrderedByFrecencyThenCategory() {
        val now = LongArray(1) { 100L }
        val engine = frecencySearch(now)
        val blank = engine.search("   ")
        assertEquals(2, blank.size)
        assertEquals("Alpha Beta", blank.first().entry.title)

        engine.recordSelection("b")
        val promoted = engine.search("")
        assertEquals("Alpha Gamma", promoted.first().entry.title)
        assertTrue(promoted.first().matchedIndices.isEmpty())

        val catalogBlank = search.search("", limit = 100)
        assertEquals(54, catalogBlank.size)
        assertEquals(
            SpotlightCategory.entries.toSet() - SpotlightCategory.OPEN_WINDOW,
            catalogBlank.map { it.entry.category }.toSet(),
        )

        val limited = search.search("", limit = 20)
        assertEquals(20, limited.size)
    }

    // ── Entry kinds, suggestions and limits ──────────────────────────────────

    @Test
    fun suggestedCommands_matchEachEntryCategory() {
        val world = search.search("aura solar", SpotlightCategory.BLOOD_XR_WORLD).first()
        val launch = world.suggestedCommand as LaunchBloodXrWorldCommand
        assertEquals("aura-solar", launch.worldId)

        val template = search.search("IMAX Movie Night", SpotlightCategory.TEMPLATE).first()
        val load = template.suggestedCommand as LoadWorkspaceSnapshotCommand
        assertEquals("IMAX Movie Night", load.snapshotName)

        val macro = search.search("Movie Night Routine", SpotlightCategory.MACRO).first()
        val switchMacro = macro.suggestedCommand as SwitchModeCommand
        assertEquals(AuraMode.IMAX_CINEMA, switchMacro.mode)

        val app = search.search("youtube", SpotlightCategory.ANDROID_APP).first()
        val openApp = app.suggestedCommand as OpenAppCommand
        assertEquals("com.google.android.youtube", openApp.target)
        assertEquals(WindowKind.ANDROID_APP, openApp.kind)

        val web = search.search("github", SpotlightCategory.WEB_URL).first()
        val openWeb = web.suggestedCommand as OpenAppCommand
        assertEquals("https://github.com", openWeb.target)
        assertEquals(WindowKind.WEB_PANEL, openWeb.kind)
    }

    @Test
    fun openWindows_areSearchableWithFocusCommand() {
        val window = SpatialWindow(
            id = "win-42",
            title = "Docs — Project Plan",
            kind = WindowKind.WEB_PANEL,
            target = "https://docs.google.com/document/d/42",
            focused = true,
        )
        val engine = SpatialSpotlightSearch(SpatialSpotlightSearch.defaultCatalog(listOf(window)))
        val results = engine.search("project plan", SpotlightCategory.OPEN_WINDOW)
        assertTrue(results.isNotEmpty())
        val top = results.first()
        assertEquals("window:win-42", top.entry.id)
        assertEquals("Docs — Project Plan", top.entry.title)
        assertEquals(SpotlightCategory.OPEN_WINDOW, top.entry.category)
        val focus = top.suggestedCommand as FocusWindowCommand
        assertEquals("win-42", focus.windowId)
        // The newly spliced window should also be found by its window id.
        assertTrue(engine.search("win-42", SpotlightCategory.OPEN_WINDOW).any { it.entry.id == "window:win-42" })
        assertEquals(55, engine.search("", limit = 200).size)
    }

    @Test
    fun subtitleAndKeywordFields_produceMatchesWithoutTitleHighlight() {
        val byKeyword = search.search("friends", SpotlightCategory.TEMPLATE)
        assertTrue(byKeyword.isNotEmpty())
        assertEquals("Spatial Party Mix", byKeyword.first().entry.title)
        assertTrue(byKeyword.first().matchedIndices.isEmpty())

        val bySubtitle = search.search("chessboard", SpotlightCategory.BLOOD_XR_WORLD)
        assertTrue(bySubtitle.isNotEmpty())
        assertEquals("Aura Tabletop", bySubtitle.first().entry.title)
    }

    @Test
    fun limitAndCategoryFiltersAreHonored() {
        assertEquals(3, search.search("a", limit = 3).size)
        assertTrue(search.search("a", limit = 0).isEmpty())
        assertTrue(search.search("a", limit = -1).isEmpty())
        assertTrue(search.search("a", SpotlightCategory.OPEN_WINDOW).isEmpty())
    }

    @Test
    fun customEntries_allowNullCommandAndMultipleKeywords() {
        val entry = SpotlightEntry(
            id = "custom",
            title = "Custom Widget",
            category = SpotlightCategory.MACRO,
            subtitle = "Demo",
            keywords = listOf("alias", "warp speed"),
        )
        val engine = SpatialSpotlightSearch(listOf(entry))
        val result = engine.search("warp speed").single()
        assertEquals("custom", result.entry.id)
        assertNull(result.suggestedCommand)
        assertTrue(result.matchedIndices.isEmpty())
        assertTrue(result.score > 0.0)
    }
}
