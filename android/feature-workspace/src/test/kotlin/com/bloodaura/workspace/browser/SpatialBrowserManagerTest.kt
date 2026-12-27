package com.bloodaura.workspace.browser

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SpatialBrowserManagerTest {

    private class Harness(
        searchTemplate: String = SpatialBrowserManager.DEFAULT_SEARCH_URL_TEMPLATE,
    ) {
        private val tabCounter = AtomicInteger(0)
        private val windowCounter = AtomicInteger(0)
        private val bookmarkCounter = AtomicInteger(0)

        var now: Long = 10_000L

        val manager = SpatialBrowserManager(
            searchUrlTemplate = searchTemplate,
            clock = { now },
            idGenerator = { "tab-${tabCounter.incrementAndGet()}" },
            floatingWindowIdGenerator = { "float-${windowCounter.incrementAndGet()}" },
            bookmarkIdGenerator = { "bm-${bookmarkCounter.incrementAndGet()}" },
        )

        val floatingWindowCount: Int get() = windowCounter.get()
    }

    private fun harness(searchTemplate: String = SpatialBrowserManager.DEFAULT_SEARCH_URL_TEMPLATE) =
        Harness(searchTemplate)

    // ── Tab lifecycle ────────────────────────────────────────────────────────

    @Test
    fun openTab_createsBlankAdditiveReaderTabByDefault() {
        val h = harness()
        val tab = h.manager.openTab()

        assertEquals("tab-1", tab.id)
        assertEquals("New Tab", tab.title)
        assertEquals(SpatialBrowserManager.BLANK_URL, tab.url)
        assertEquals("＋", tab.faviconGlyph)
        assertTrue(tab.readerModeEnabled)
        assertNull(tab.webXrSite)
        assertFalse(tab.hasWebXrSite)
        assertFalse(tab.isTornOut)
        assertNull(tab.floatingWindowId)
        assertFalse(tab.canGoBack)
        assertFalse(tab.canGoForward)
        assertEquals(listOf(BLANK_PAGE_URL), tab.history)
        assertEquals(0, tab.historyIndex)
        assertEquals(tab.id, h.manager.state.value.activeTabId)
        assertEquals(tab.id, h.manager.activeTab?.id)
        assertEquals("", tab.displayUrl)
        assertEquals(10_000L, tab.createdAtMillis)
        assertEquals(10_000L, tab.lastActiveAtMillis)
    }

    @Test
    fun openTab_supportsUnlimitedTabsWithIndependentIds() {
        val h = harness()
        repeat(30) { index ->
            h.now = 20_000L + index
            h.manager.openTab("https://example.com/page$index", title = "Tab $index")
        }
        val state = h.manager.state.value
        assertEquals(30, state.tabs.size)
        assertEquals(30, state.tabs.map { it.id }.toSet().size)
        assertEquals(30, state.dockedTabCount)
        assertEquals(0, state.floatingTabCount)
        assertEquals("tab-30", state.activeTabId)
        assertEquals("Tab 29", state.activeTab?.title)
        assertEquals("https://example.com/page29", state.activeTab?.url)
    }

    @Test
    fun openTab_backgroundTabDoesNotStealFocus() {
        val h = harness()
        val first = h.manager.openTab("https://one.example")
        val background = h.manager.openTab("https://two.example", select = false)

        assertEquals(first.id, h.manager.state.value.activeTabId)
        assertEquals(listOf(first.id, background.id), h.manager.tabs.map { it.id })
        assertEquals(0L, background.lastActiveAtMillis)
    }

    @Test
    fun openTab_selectFalseStillActivatesFirstEverTab() {
        val h = harness()
        val first = h.manager.openTab(select = false)
        assertEquals(first.id, h.manager.state.value.activeTabId)
    }

    @Test
    fun openTab_withKnownWebXrUrlDetectsSiteImmediately() {
        val h = harness()
        val tab = h.manager.openTab("bloodxr.com/hub")

        assertEquals("https://bloodxr.com/hub", tab.url)
        assertEquals("Blood XR", tab.title)
        assertEquals(WebXrSiteKind.BLOOD_XR_HUB, tab.webXrSite?.kind)
        assertEquals("◈", tab.faviconGlyph)
        assertTrue(tab.hasWebXrSite)
    }

    @Test
    fun selectTab_switchesActiveDockedTabAndRejectsUnknown() {
        val h = harness()
        val first = h.manager.openTab("https://one.example")
        val second = h.manager.openTab("https://two.example")
        assertEquals(second.id, h.manager.state.value.activeTabId)

        h.now = 50_000L
        val selected = h.manager.selectTab(first.id)
        assertEquals(first.id, selected?.id)
        assertEquals(first.id, h.manager.state.value.activeTabId)
        assertEquals(50_000L, h.manager.activeTab?.lastActiveAtMillis)
        assertEquals(second.id, h.manager.tabs.last().id)

        assertNull(h.manager.selectTab("missing"))
        assertEquals(first.id, h.manager.state.value.activeTabId)
    }

    @Test
    fun closeTab_activeTabAdvancesToRightNeighborThenLeftNeighbor() {
        val h = harness()
        val t1 = h.manager.openTab("https://a.example")
        val t2 = h.manager.openTab("https://b.example")
        val t3 = h.manager.openTab("https://c.example")

        h.manager.selectTab(t2.id)
        val closed = h.manager.closeTab(t2.id)
        assertEquals(t2.id, closed?.id)
        assertEquals(listOf(t1.id, t3.id), h.manager.tabs.map { it.id })
        assertEquals(t3.id, h.manager.state.value.activeTabId)

        // Closing an inactive tab leaves active focus untouched.
        h.manager.closeTab(t1.id)
        assertEquals(t3.id, h.manager.state.value.activeTabId)

        // Closing the active last tab falls back to the left neighbor.
        val t4 = h.manager.openTab("https://d.example")
        assertEquals(t4.id, h.manager.state.value.activeTabId)
        h.manager.closeTab(t4.id)
        assertEquals(t3.id, h.manager.state.value.activeTabId)

        // Closing the final tab clears focus.
        h.manager.closeTab(t3.id)
        assertNull(h.manager.state.value.activeTabId)
        assertTrue(h.manager.tabs.isEmpty())
        assertNull(h.manager.closeTab(t3.id))
    }

    // ── Navigation & history ─────────────────────────────────────────────────

    @Test
    fun navigate_normalizesAndMaintainsPerTabHistory() {
        val h = harness()
        val tab = h.manager.openTab()

        val nav1 = h.manager.navigate(tab.id, "example.com")!!
        assertEquals("https://example.com", nav1.url)
        assertEquals(1, nav1.history.size)
        assertEquals(0, nav1.historyIndex)
        assertFalse(nav1.canGoBack)
        assertFalse(nav1.canGoForward)

        val nav2 = h.manager.navigate(tab.id, "example.org/docs")!!
        assertEquals("https://example.org/docs", nav2.url)
        assertEquals(2, nav2.history.size)
        assertEquals(1, nav2.historyIndex)
        assertTrue(nav2.canGoBack)
        assertFalse(nav2.canGoForward)

        // Navigating to the same URL does not duplicate a history entry.
        val same = h.manager.navigate(tab.id, "https://example.org/docs")!!
        assertEquals(2, same.history.size)
        assertEquals(1, same.historyIndex)

        val back = h.manager.navigateBack(tab.id)!!
        assertEquals("https://example.com", back.url)
        assertEquals("example.com", back.title)
        assertEquals(0, back.historyIndex)
        assertTrue(back.canGoForward)
        assertNull(h.manager.navigateBack(tab.id))

        val forward = h.manager.navigateForward(tab.id)!!
        assertEquals("https://example.org/docs", forward.url)
        assertFalse(forward.canGoForward)
        assertNull(h.manager.navigateForward(tab.id))

        // Branching from the middle truncates forward history.
        h.manager.navigateBack(tab.id)
        val branched = h.manager.navigate(tab.id, "https://new.example")!!
        assertEquals(listOf("https://example.com", "https://new.example"), branched.history)
        assertEquals(1, branched.historyIndex)
        assertFalse(branched.canGoForward)
        assertNull(h.manager.navigateForward(tab.id))
    }

    @Test
    fun navigate_usesSearchFallbackAndDerivesTitles() {
        val h = harness()
        val tab = h.manager.openTab()

        val searched = h.manager.navigate(tab.id, "kotlin coroutines")!!
        assertEquals("https://www.google.com/search?q=kotlin%20coroutines", searched.url)
        assertEquals("Search · kotlin coroutines", searched.title)
        assertEquals("⌕", searched.faviconGlyph)

        val custom = h.manager.navigate(tab.id, "https://docs.example/guide", title = "Field Manual")!!
        assertEquals("Field Manual", custom.title)
        assertEquals("docs.example", h.manager.navigate(tab.id, "https://docs.example")!!.title)
        assertNull(h.manager.navigate("missing-tab", "example.com"))
    }

    @Test
    fun navigateActive_targetsFocusedTabAndNoopsWhenNoTabs() {
        val h = harness()
        assertNull(h.manager.navigateActive("example.com"))

        val t1 = h.manager.openTab("https://one.example")
        val t2 = h.manager.openTab("https://two.example")
        h.manager.navigateActive("three.example")

        assertEquals("https://one.example", h.manager.tabs.first { it.id == t1.id }.url)
        assertEquals("https://three.example", h.manager.tabs.first { it.id == t2.id }.url)
    }

    @Test
    fun history_isIsolatedPerTab() {
        val h = harness()
        val first = h.manager.openTab("https://one.example")
        val second = h.manager.openTab("https://two.example")

        h.manager.navigate(first.id, "https://one.example/next")
        h.manager.navigate(second.id, "https://two.example/next")

        assertEquals("https://one.example/next", h.manager.navigateBack(first.id)?.url)
        val secondTab = h.manager.tabs.first { it.id == second.id }
        assertEquals("https://two.example/next", secondTab.url)
        assertEquals(1, secondTab.historyIndex)
        assertTrue(secondTab.canGoBack)
    }

    @Test
    fun navigate_customSearchTemplateIsUsedForQueries() {
        val h = harness(searchTemplate = "https://duckduckgo.com/?q=%s")
        val tab = h.manager.openTab("blood aura")
        assertEquals("https://duckduckgo.com/?q=blood%20aura", tab.url)
        assertEquals("duckduckgo.com", tab.title)
        val nav = h.manager.navigate(tab.id, "xreal aura")!!
        assertEquals("https://duckduckgo.com/?q=xreal%20aura", nav.url)
    }

    // ── URL normalization & search fallback ──────────────────────────────────

    @Test
    fun normalizeUrl_blanksBecomeAboutBlank() {
        assertEquals("about:blank", SpatialBrowserManager.normalizeUrl(""))
        assertEquals("about:blank", SpatialBrowserManager.normalizeUrl("   "))
        assertEquals("about:blank", SpatialBrowserManager.normalizeUrl("about:blank"))
        assertEquals("about:blank", SpatialBrowserManager.normalizeUrl("ABOUT:BLANK"))
        assertEquals("about:version", SpatialBrowserManager.normalizeUrl("about:version"))
    }

    @Test
    fun normalizeUrl_addsHttpsToDomainLikeInput() {
        assertEquals("https://bloodxr.com", SpatialBrowserManager.normalizeUrl("bloodxr.com"))
        assertEquals(
            "https://nearbycoder.github.io/blood-aura",
            SpatialBrowserManager.normalizeUrl("  nearbycoder.github.io/blood-aura  "),
        )
        assertEquals(
            "https://example.com/path?q=1#frag",
            SpatialBrowserManager.normalizeUrl("example.com/path?q=1#frag"),
        )
        assertEquals(
            "https://Example.com/Path",
            SpatialBrowserManager.normalizeUrl("Example.com/Path"),
        )
        assertEquals(
            "https://sub.domain.co.uk:8443/x",
            SpatialBrowserManager.normalizeUrl("sub.domain.co.uk:8443/x"),
        )
    }

    @Test
    fun normalizeUrl_keepsExplicitSchemesAndNormalizesSchemeCase() {
        assertEquals(
            "https://example.com/a",
            SpatialBrowserManager.normalizeUrl("https://example.com/a"),
        )
        assertEquals(
            "http://example.com/a",
            SpatialBrowserManager.normalizeUrl("http://example.com/a"),
        )
        assertEquals(
            "https://Example.com/Path",
            SpatialBrowserManager.normalizeUrl("HTTPS://Example.com/Path"),
        )
        assertEquals(
            "file:///sdcard/page.html",
            SpatialBrowserManager.normalizeUrl("file:///sdcard/page.html"),
        )
        assertEquals(
            "https://example.com/proto-relative",
            SpatialBrowserManager.normalizeUrl("//example.com/proto-relative"),
        )
        assertEquals(
            "data:text/plain,hello",
            SpatialBrowserManager.normalizeUrl("data:text/plain,hello"),
        )
    }

    @Test
    fun normalizeUrl_localhostAndIpAddressesUseHttp() {
        assertEquals("http://localhost", SpatialBrowserManager.normalizeUrl("localhost"))
        assertEquals(
            "http://localhost:3000/api",
            SpatialBrowserManager.normalizeUrl("localhost:3000/api"),
        )
        assertEquals("http://127.0.0.1:8080", SpatialBrowserManager.normalizeUrl("127.0.0.1:8080"))
        assertEquals("http://192.168.1.20", SpatialBrowserManager.normalizeUrl("192.168.1.20"))
    }

    @Test
    fun normalizeUrl_fallsBackToEncodedSearchForQueries() {
        assertEquals(
            "https://www.google.com/search?q=kotlin%20coroutines",
            SpatialBrowserManager.normalizeUrl("kotlin coroutines"),
        )
        assertEquals(
            "https://www.google.com/search?q=hello",
            SpatialBrowserManager.normalizeUrl("hello"),
        )
        assertEquals(
            "https://www.google.com/search?q=3.14",
            SpatialBrowserManager.normalizeUrl("3.14"),
        )
        assertEquals(
            "https://www.google.com/search?q=caf%C3%A9",
            SpatialBrowserManager.normalizeUrl("café"),
        )
        assertTrue(
            SpatialBrowserManager.normalizeUrl("user@example.com")
                .startsWith("https://www.google.com/search?q=user%40example.com"),
        )
    }

    @Test
    fun searchUrl_encodesSpacesAndUnicode() {
        assertEquals(
            "https://www.google.com/search?q=blood%20aura%20%E2%9C%A8",
            SpatialBrowserManager.searchUrl("blood aura ✨"),
        )
        assertEquals(
            "https://search.example/?q=a%20b",
            SpatialBrowserManager.searchUrl("a b", "https://search.example/?q=%s"),
        )
    }

    @Test
    fun titleForUrl_derivesFriendlyTitles() {
        assertEquals("New Tab", SpatialBrowserManager.titleForUrl(""))
        assertEquals("New Tab", SpatialBrowserManager.titleForUrl("about:blank"))
        assertEquals("Blood XR", SpatialBrowserManager.titleForUrl("https://bloodxr.com"))
        assertEquals(
            "Nearby Coder × Blood Aura",
            SpatialBrowserManager.titleForUrl("https://nearbycoder.github.io/blood-aura"),
        )
        assertEquals(
            "Search · spatial web",
            SpatialBrowserManager.titleForUrl("https://www.google.com/search?q=spatial%20web"),
        )
        assertEquals(
            "example.com",
            SpatialBrowserManager.titleForUrl("https://www.example.com/path"),
        )
    }

    // ── WebXR site detection ─────────────────────────────────────────────────

    @Test
    fun webXrDetection_detectsBloodXrAndNearbyCoderHosts() {
        val blood = WebXrSiteDetection.detect("https://bloodxr.com/worlds/aura-hub?src=xr")!!
        assertEquals(WebXrSiteKind.BLOOD_XR_HUB, blood.kind)
        assertTrue(blood.isBloodXrHost)
        assertFalse(blood.isManifestPage)
        assertEquals("bloodxr.com", blood.host)
        assertEquals("Blood XR", blood.label)
        assertEquals("Enter Full Space", blood.launchLabel)
        assertTrue(blood.isOneTapFullSpace)
        assertEquals("BLOOD XR · ENTER FULL SPACE", blood.badgeText)

        val www = WebXrSiteDetection.detect("http://www.bloodxr.com")!!
        assertEquals(WebXrSiteKind.BLOOD_XR_HUB, www.kind)
        assertEquals("www.bloodxr.com", www.host)
        assertEquals("http://www.bloodxr.com", www.url)

        val schemeless = WebXrSiteDetection.detect("bloodxr.com/demo")!!
        assertEquals(WebXrSiteKind.BLOOD_XR_HUB, schemeless.kind)
        assertEquals("https://bloodxr.com/demo", schemeless.url)

        val nearby = WebXrSiteDetection.detect("https://nearbycoder.github.io/blood-aura/")!!
        assertEquals(WebXrSiteKind.NEARBY_CODER_HUB, nearby.kind)
        assertFalse(nearby.isBloodXrHost)
        assertEquals("nearbycoder.github.io", nearby.host)
        assertTrue(WebXrSiteDetection.isKnownHost("https://nearbycoder.github.io/blood-aura/"))

        assertNull(WebXrSiteDetection.detect("https://evilbloodxr.com"))
        assertNull(WebXrSiteDetection.detect("https://github.com/nearbycoder/blood-aura"))
        assertNull(WebXrSiteDetection.detect("https://example.com"))
        assertNull(WebXrSiteDetection.detect("about:blank"))
        assertNull(WebXrSiteDetection.detect(""))
        assertFalse(WebXrSiteDetection.isKnownHost("https://example.com"))
    }

    @Test
    fun webXrDetection_detectsManifestPagesAndHtmlSignals() {
        val manifestHtml = """
            <html><head>
              <link rel="manifest" href="/webxr.webmanifest">
              <meta name="xr-spatial-tracking" content="true">
            </head><body>World</body></html>
        """.trimIndent()
        val info = WebXrSiteDetection.detect("https://avatar.example/world", pageHtml = manifestHtml)!!
        assertEquals(WebXrSiteKind.WEBXR_MANIFEST, info.kind)
        assertTrue(info.isManifestPage)
        assertEquals("https://avatar.example/world", info.url)
        assertEquals("avatar.example", info.host)
        assertEquals("/webxr.webmanifest", info.manifestUrl)
        assertTrue(info.isOneTapFullSpace)
        assertTrue(WebXrSiteDetection.isWebXrSite("https://avatar.example/world", manifestHtml))

        val apiHtml = """
            <html><body><script>navigator.xr.requestSession('immersive-vr');</script></body></html>
        """.trimIndent()
        val apiInfo = WebXrSiteDetection.detect("https://immersive.example/demo", pageHtml = apiHtml)!!
        assertEquals(WebXrSiteKind.WEBXR_MANIFEST, apiInfo.kind)
        assertNull(apiInfo.manifestUrl)

        // A regular PWA manifest without any WebXR hint is not a Blood XR page.
        val plainHtml = """
            <html><head><link rel="manifest" href="/manifest.json"></head><body>Hello</body></html>
        """.trimIndent()
        assertNull(WebXrSiteDetection.detect("https://blog.example/post", pageHtml = plainHtml))

        // Direct .webmanifest URL.
        val direct = WebXrSiteDetection.detect("https://worlds.example/manifest.webmanifest")!!
        assertEquals(WebXrSiteKind.WEBXR_MANIFEST, direct.kind)
        assertEquals("https://worlds.example/manifest.webmanifest", direct.manifestUrl)

        // Explicit manifest hint.
        val explicit = WebXrSiteDetection.detect(
            "https://worlds.example/experience",
            manifestUrl = "/xr-scene.webmanifest",
        )!!
        assertEquals(WebXrSiteKind.WEBXR_MANIFEST, explicit.kind)
        assertEquals("/xr-scene.webmanifest", explicit.manifestUrl)

        // Single-quoted attributes and uppercase REL.
        val singleQuoted = "<LINK HREF='/webxr.json' REL='manifest xr'>"
        val single = WebXrSiteDetection.detect("https://single.example/app", pageHtml = singleQuoted)!!
        assertEquals("/webxr.json", single.manifestUrl)
    }

    @Test
    fun navigate_sniffsWebXrFromLoadedPageAndClearsWhenLeaving() {
        val h = harness()
        val tab = h.manager.openTab()
        assertNull(tab.webXrSite)

        val manifestHtml = """<link rel="manifest" href="/webxr.webmanifest">"""
        val detected = h.manager.navigate(tab.id, "worlds.example/experience", pageHtml = manifestHtml)!!
        assertNotNull(detected.webXrSite)
        assertEquals(WebXrSiteKind.WEBXR_MANIFEST, detected.webXrSite?.kind)
        assertEquals(detected.webXrSite, h.manager.state.value.activeWebXrSite)

        val away = h.manager.navigate(tab.id, "example.com")!!
        assertNull(away.webXrSite)
        assertNull(h.manager.state.value.activeWebXrSite)

        val blood = h.manager.navigate(tab.id, "bloodxr.com")!!
        assertEquals(WebXrSiteKind.BLOOD_XR_HUB, blood.webXrSite?.kind)
    }

    // ── Floating 3D window tear-out ──────────────────────────────────────────

    @Test
    fun tearOutTab_movesActiveTabIntoIndependentFloatingWindow() {
        val h = harness()
        val t1 = h.manager.openTab("https://one.example")
        val t2 = h.manager.openTab("https://two.example")
        val t3 = h.manager.openTab("https://three.example")

        h.manager.selectTab(t2.id)
        val result = h.manager.tearOutTab(t2.id)!!
        assertEquals("float-1", result.floatingWindowId)
        assertEquals(t2.id, result.tab.id)
        assertEquals("https://two.example", result.url)
        assertEquals("two.example", result.title)
        assertTrue(result.tab.isTornOut)
        assertEquals("float-1", result.tab.floatingWindowId)

        val state = h.manager.state.value
        assertEquals(listOf(t1.id, t3.id), state.dockedTabs.map { it.id })
        assertEquals(listOf(t2.id), state.floatingTabs.map { it.id })
        assertEquals(2, state.dockedTabCount)
        assertEquals(1, state.floatingTabCount)
        assertEquals(t3.id, state.activeTabId)
        assertEquals("float-1", state.floatingTabs.single().floatingWindowId)

        // Torn-out tabs are no longer selectable in the shared strip.
        assertNull(h.manager.selectTab(t2.id))

        // Tearing out the same tab again is idempotent and reuses its window id.
        val again = h.manager.tearOutTab(t2.id)!!
        assertEquals("float-1", again.floatingWindowId)
        assertEquals(1, h.floatingWindowCount)

        assertNull(h.manager.tearOutTab("missing"))
    }

    @Test
    fun tearOutTab_inactiveTabKeepsActiveFocus() {
        val h = harness()
        val t1 = h.manager.openTab("https://one.example")
        val t2 = h.manager.openTab("https://two.example")

        val result = h.manager.tearOutTab(t1.id)!!
        assertEquals("float-1", result.floatingWindowId)
        assertEquals(t2.id, h.manager.state.value.activeTabId)
        assertEquals(listOf(t2.id), h.manager.state.value.dockedTabs.map { it.id })
        assertEquals(listOf(t1.id), h.manager.state.value.floatingTabs.map { it.id })
    }

    @Test
    fun tearOutTab_onlyTabClearsActiveAndReattachRestoresIt() {
        val h = harness()
        val solo = h.manager.openTab("https://solo.example")

        val result = h.manager.tearOutTab(solo.id, windowId = "floating-solo")!!
        assertEquals("floating-solo", result.floatingWindowId)
        assertNull(h.manager.state.value.activeTabId)
        assertEquals(0, h.manager.state.value.dockedTabCount)
        assertEquals(1, h.manager.state.value.floatingTabCount)

        // A torn-out tab keeps working independently.
        val navigated = h.manager.navigate(solo.id, "solo.example/next")!!
        assertEquals("https://solo.example/next", navigated.url)
        assertTrue(navigated.isTornOut)
        assertEquals("floating-solo", h.manager.tabs.single().floatingWindowId)

        val reattached = h.manager.reattachTab(solo.id)!!
        assertNull(reattached.floatingWindowId)
        assertFalse(reattached.isTornOut)
        assertEquals(solo.id, h.manager.state.value.activeTabId)
        assertEquals(1, h.manager.state.value.dockedTabCount)
        assertEquals(0, h.manager.state.value.floatingTabCount)
        assertNull(h.manager.reattachTab("missing"))

        // Reattaching an already-docked tab is a no-op.
        assertNull(h.manager.reattachTab(solo.id)?.floatingWindowId)
    }

    @Test
    fun reattachTab_keepsExistingDockedActiveTab() {
        val h = harness()
        val t1 = h.manager.openTab("https://one.example")
        val t2 = h.manager.openTab("https://two.example")

        h.manager.tearOutTab(t2.id)
        assertEquals(t1.id, h.manager.state.value.activeTabId)
        h.manager.reattachTab(t2.id)

        assertEquals(t1.id, h.manager.state.value.activeTabId)
        assertEquals(listOf(t1.id, t2.id), h.manager.state.value.dockedTabs.map { it.id })
    }

    @Test
    fun closeTab_tornOutTabDoesNotDisturbActiveDockedTab() {
        val h = harness()
        val t1 = h.manager.openTab("https://one.example")
        val t2 = h.manager.openTab("https://two.example")

        h.manager.tearOutTab(t2.id)
        h.manager.selectTab(t1.id)
        val closed = h.manager.closeTab(t2.id)
        assertEquals(t2.id, closed?.id)
        assertTrue(h.manager.state.value.floatingTabs.isEmpty())
        assertEquals(t1.id, h.manager.state.value.activeTabId)
    }

    // ── Bookmarks ────────────────────────────────────────────────────────────

    @Test
    fun bookmarks_addToggleRemoveAndNormalizeUrls() {
        val h = harness()
        val tab = h.manager.openTab()

        assertNull(h.manager.bookmarkTab(tab.id))
        assertFalse(h.manager.toggleBookmark(tab.id))
        assertNull(h.manager.addBookmark("about:blank"))
        assertNull(h.manager.bookmarkTab("missing"))

        h.manager.navigate(tab.id, "bloodxr.com")
        val added = h.manager.bookmarkTab()!!
        assertEquals("bm-1", added.id)
        assertEquals("https://bloodxr.com", added.url)
        assertEquals("Blood XR", added.title)
        assertEquals("◈", added.faviconGlyph)
        assertEquals(10_000L, added.createdAtMillis)

        assertTrue(h.manager.isBookmarked("bloodxr.com"))
        assertTrue(h.manager.isBookmarked("  https://bloodxr.com  "))
        assertEquals(added, h.manager.bookmarkFor("bloodxr.com"))

        // Adding the same URL again returns the existing bookmark.
        val again = h.manager.addBookmark("https://bloodxr.com", "Ignored")
        assertEquals("bm-1", again?.id)
        assertEquals(1, h.manager.bookmarks.size)

        // Toggle removes the bookmark and reports the new state.
        assertFalse(h.manager.toggleBookmark(tab.id))
        assertFalse(h.manager.isBookmarked("bloodxr.com"))
        assertTrue(h.manager.bookmarks.isEmpty())

        val docs = h.manager.addBookmark("example.com/docs", "Docs")!!
        assertEquals("bm-2", docs.id)
        assertEquals("https://example.com/docs", docs.url)
        assertEquals("Docs", docs.title)
        assertEquals("◎", docs.faviconGlyph)

        val removed = h.manager.removeBookmark(docs.id)
        assertEquals(docs.id, removed?.id)
        assertNull(h.manager.removeBookmark("missing"))
        assertTrue(h.manager.bookmarks.isEmpty())

        val nearby = h.manager.addBookmark("nearbycoder.github.io")!!
        assertEquals("Nearby Coder × Blood Aura", nearby.title)
        assertTrue(h.manager.removeBookmarkByUrl("https://nearbycoder.github.io"))
        assertFalse(h.manager.removeBookmarkByUrl("https://nearbycoder.github.io"))
        assertTrue(h.manager.bookmarks.isEmpty())

        // Toggle on an unbookmarked page adds it.
        h.manager.navigate(tab.id, "news.example")
        assertTrue(h.manager.toggleBookmark(tab.id))
        assertTrue(h.manager.isBookmarked("https://news.example"))
    }

    // ── Additive Optical Reader ──────────────────────────────────────────────

    @Test
    fun additiveReader_defaultCssInjectsPureBlackAndOptics() {
        val config = AdditiveReaderConfig()
        val css = config.toReaderCss()

        assertTrue(css.contains("background: #000000 !important"))
        assertTrue(css.contains("background-color: #000000 !important"))
        assertTrue(css.contains("--aura-black: #000000"))
        assertTrue(css.contains("--aura-text: ${config.effectiveTextColorHex()}"))
        assertTrue(css.contains("--aura-accent: #38BDF8"))
        assertTrue(css.contains("--aura-font-size: 18px"))
        assertTrue(css.contains("color-scheme: dark !important"))
        assertTrue(css.contains("box-shadow: none !important"))
        assertTrue(css.contains("text-shadow: none !important"))
        assertTrue(css.contains("a, a *"))
        assertTrue(css.contains("::selection"))
        assertTrue(css.contains("filter: brightness(0.72)"))
    }

    @Test
    fun additiveReader_customConfigFlowsIntoGeneratedCss() {
        val config = AdditiveReaderConfig(
            textColorHex = "#FFFFFF",
            linkAccentHex = "#ff00aa",
            textLuminanceScale = 0.5f,
            fontSizeSp = 24,
            lineHeightMultiplier = 1.8f,
            contentMaxWidthPx = 720,
            flattenBrightMedia = false,
        ).sanitized()

        assertEquals("#FFFFFF", config.textColorHex)
        assertEquals("#FF00AA", config.linkAccentHex)
        assertEquals("#808080", config.effectiveTextColorHex())

        val css = config.toReaderCss()
        assertTrue(css.contains("--aura-text: #808080"))
        assertTrue(css.contains("--aura-accent: #FF00AA"))
        assertTrue(css.contains("--aura-font-size: 24px"))
        assertTrue(css.contains("--aura-line-height: 1.8"))
        assertTrue(css.contains("--aura-max-width: 720px"))
        assertFalse(css.contains("filter: brightness(0.72)"))
        assertTrue(css.contains("background: #000000 !important"))
    }

    @Test
    fun additiveReader_sanitizesUnsafeAndInvalidValues() {
        val clamped = AdditiveReaderConfig(
            backgroundColorHex = "#FFFFFF",
            textColorHex = "not-a-color",
            linkAccentHex = "#12",
            textLuminanceScale = 5f,
            fontSizeSp = 200,
            lineHeightMultiplier = 0.1f,
            contentMaxWidthPx = 10,
        ).sanitized()

        assertEquals("#000000", clamped.backgroundColorHex)
        assertEquals(AdditiveReaderConfig.DEFAULT_TEXT_COLOR, clamped.textColorHex)
        assertEquals(AdditiveReaderConfig.DEFAULT_LINK_ACCENT, clamped.linkAccentHex)
        assertEquals(
            AdditiveReaderConfig.MAX_TEXT_LUMINANCE_SCALE,
            clamped.textLuminanceScale,
            0.0001f,
        )
        assertEquals(AdditiveReaderConfig.MAX_FONT_SIZE_SP, clamped.fontSizeSp)
        assertEquals(
            AdditiveReaderConfig.MIN_LINE_HEIGHT_MULTIPLIER,
            clamped.lineHeightMultiplier,
            0.0001f,
        )
        assertEquals(AdditiveReaderConfig.MIN_CONTENT_WIDTH_PX, clamped.contentMaxWidthPx)

        val low = AdditiveReaderConfig(
            textLuminanceScale = 0.01f,
            fontSizeSp = 1,
        ).sanitized()
        assertEquals(
            AdditiveReaderConfig.MIN_TEXT_LUMINANCE_SCALE,
            low.textLuminanceScale,
            0.0001f,
        )
        assertEquals(AdditiveReaderConfig.MIN_FONT_SIZE_SP, low.fontSizeSp)

        val nan = AdditiveReaderConfig(
            textLuminanceScale = Float.NaN,
            lineHeightMultiplier = Float.NaN,
        ).sanitized()
        assertEquals(
            AdditiveReaderConfig.DEFAULT_TEXT_LUMINANCE_SCALE,
            nan.textLuminanceScale,
            0.0001f,
        )
        assertEquals(
            AdditiveReaderConfig.DEFAULT_LINE_HEIGHT_MULTIPLIER,
            nan.lineHeightMultiplier,
            0.0001f,
        )

        assertEquals(
            "#AABBCC",
            AdditiveReaderConfig.normalizeHexColor("#abc", "#000000"),
        )
        assertEquals(
            "#112233",
            AdditiveReaderConfig.normalizeHexColor("112233", "#000000"),
        )
        assertEquals("#808080", AdditiveReaderConfig.scaleHexColor("#FFFFFF", 0.5f))
    }

    @Test
    fun additiveReader_jsPayloadInjectsAndRemovesStylesheet() {
        val h = harness()
        val payload = h.manager.buildReaderPayload()

        assertTrue(payload.enabled)
        assertEquals(AdditiveReaderConfig.STYLE_ELEMENT_ID, payload.styleElementId)
        assertEquals("#000000", payload.backgroundColorHex)
        assertTrue(payload.hasCss)
        assertTrue(payload.css.contains("#000000"))
        assertTrue(payload.javascript.contains("blood-aura-additive-reader"))
        assertTrue(payload.javascript.contains("applyAuraReader"))
        assertTrue(payload.javascript.contains("#000000"))
        assertTrue(payload.javascript.contains("MutationObserver"))
        assertTrue(payload.javascript.contains("createElement('style')"))
        assertTrue(payload.javascript.contains("Segoe UI"))
        assertFalse(payload.javascript.contains("\$READER_CSS"))

        val disabled = h.manager.buildReaderPayload(enabled = false)
        assertFalse(disabled.enabled)
        assertTrue(disabled.javascript.contains("removeChild"))
        assertTrue(disabled.javascript.contains("blood-aura-additive-reader"))
        assertFalse(disabled.javascript.contains("applyAuraReader"))
    }

    @Test
    fun manager_wiresReaderToggleAndConfig() {
        val h = harness()
        assertNull(h.manager.readerPayloadForActiveTab())

        val tab = h.manager.openTab("https://example.com")
        assertTrue(tab.readerModeEnabled)
        assertTrue(h.manager.readerPayloadForActiveTab()?.enabled == true)

        val off = h.manager.toggleReaderMode()!!
        assertFalse(off.readerModeEnabled)
        val offPayload = h.manager.readerPayloadForTab(off)
        assertFalse(offPayload.enabled)
        assertTrue(offPayload.javascript.contains("removeChild"))

        val on = h.manager.toggleReaderMode(tab.id)!!
        assertTrue(on.readerModeEnabled)
        assertTrue(h.manager.readerPayloadForTab(on).enabled)
        assertNull(h.manager.toggleReaderMode("missing"))
        assertNull(h.manager.setReaderMode("missing", false))

        val updated = h.manager.updateReaderConfig(
            AdditiveReaderConfig(fontSizeSp = 22, linkAccentHex = "#ff7a45"),
        )
        assertEquals(22, updated.fontSizeSp)
        assertEquals("#FF7A45", updated.linkAccentHex)
        assertEquals(22, h.manager.readerConfig.fontSizeSp)
        assertEquals("#000000", h.manager.readerConfig.backgroundColorHex)

        val css = h.manager.buildReaderCss()
        assertTrue(css.contains("--aura-font-size: 22px"))
        assertTrue(css.contains("--aura-accent: #FF7A45"))
        val script = h.manager.buildReaderScript()
        assertTrue(script.contains("fontPx: 22"))
        assertTrue(script.contains("#FF7A45"))

        h.manager.updateReaderConfig(AdditiveReaderConfig(enabled = false))
        assertFalse(h.manager.buildReaderPayload().enabled)
        assertFalse(h.manager.readerPayloadForTab(on).enabled)
    }

    // ── StateFlow / snapshot ─────────────────────────────────────────────────

    @Test
    fun stateFlow_publishesUpdatedState() = runTest {
        val h = harness()
        assertEquals(0, h.manager.state.first().tabs.size)

        h.manager.openTab("https://example.com")
        val state = h.manager.state.first()
        assertEquals(1, state.tabs.size)
        assertEquals("tab-1", state.activeTabId)
        assertEquals("example.com", state.activeTab?.title)
    }

    @Test
    fun snapshotAndRestoreRoundTripsState() {
        val h = harness()
        val t1 = h.manager.openTab("https://one.example")
        val t2 = h.manager.openTab("https://two.example")
        h.manager.navigate(t1.id, "https://one.example/next")
        h.manager.tearOutTab(t2.id)
        h.manager.addBookmark("https://one.example", "One")
        h.manager.updateReaderConfig(AdditiveReaderConfig(fontSizeSp = 20))

        val snapshot = h.manager.snapshotState()
        val restored = harness()
        restored.manager.restore(snapshot)

        val state = restored.manager.state.value
        assertEquals(2, state.tabs.size)
        assertEquals(t1.id, state.activeTabId)
        assertEquals(1, state.floatingTabCount)
        assertEquals(1, state.bookmarks.size)
        assertEquals(20, state.readerConfig.fontSizeSp)
        assertEquals("https://one.example/next", state.activeTab?.url)
        assertTrue(state.activeTab?.canGoBack == true)
        assertEquals("float-1", state.floatingTabs.single().floatingWindowId)
    }
}
