package com.bloodaura.workspace.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID

/** Result of tearing a browser tab out into its own floating 3D window. */
data class TearOutResult(
    val tab: SpatialTab,
    val floatingWindowId: String,
) {
    val title: String get() = tab.title
    val url: String get() = tab.url
    val webXrSite: WebXrSiteInfo? get() = tab.webXrSite
}

/** CSS + JS payload injected into a WebView for Additive Optical Reader Mode. */
data class ReaderInjectionPayload(
    val enabled: Boolean,
    val styleElementId: String,
    val backgroundColorHex: String,
    val css: String,
    val javascript: String,
    val config: AdditiveReaderConfig,
) {
    val hasCss: Boolean get() = css.isNotBlank()
}

/**
 * Multi-tab / multi-window spatial browser state engine.
 *
 * Supports unlimited tabs, tearing any tab out into an independent floating
 * 3D window (and reattaching it), per-tab back/forward history, bookmarks,
 * URL normalization with search fallback, and generation of the Additive
 * Optical Reader CSS/JS payload that turns blinding white web pages into
 * transparent pure-black additive-optics reading surfaces.
 */
class SpatialBrowserManager(
    private val searchUrlTemplate: String = DEFAULT_SEARCH_URL_TEMPLATE,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { "tab-" + UUID.randomUUID().toString().take(8) },
    private val floatingWindowIdGenerator: () -> String = { "float-tab-" + UUID.randomUUID().toString().take(8) },
    private val bookmarkIdGenerator: () -> String = { "bm-" + UUID.randomUUID().toString().take(8) },
) {
    private val _state = MutableStateFlow(SpatialBrowserState())
    val state: StateFlow<SpatialBrowserState> = _state

    val tabs: List<SpatialTab> get() = _state.value.tabs
    val activeTab: SpatialTab? get() = _state.value.activeTab
    val bookmarks: List<SpatialBookmark> get() = _state.value.bookmarks
    val readerConfig: AdditiveReaderConfig get() = _state.value.readerConfig

    // ── Tab lifecycle ────────────────────────────────────────────────────────

    /**
     * Opens a new tab (no fixed tab cap). The initial URL is normalized with
     * search fallback and scanned for WebXR / Blood XR one-tap launch.
     */
    fun openTab(
        url: String = BLANK_URL,
        title: String? = null,
        select: Boolean = true,
        readerModeEnabled: Boolean? = null,
        nowMillis: Long? = null,
    ): SpatialTab {
        val current = _state.value
        val now = nowMillis ?: clock()
        val normalized = normalizeUrl(url, searchUrlTemplate)
        val shouldSelect = select || current.activeTabId == null
        val tab = SpatialTab(
            id = idGenerator(),
            title = title?.takeIf { it.isNotBlank() } ?: titleForUrl(normalized),
            url = normalized,
            faviconGlyph = faviconGlyphForUrl(normalized),
            isLoading = false,
            readerModeEnabled = readerModeEnabled ?: current.readerConfig.enabled,
            webXrSite = WebXrSiteDetection.detect(normalized),
            history = listOf(normalized),
            historyIndex = 0,
            createdAtMillis = now,
            lastActiveAtMillis = if (shouldSelect) now else 0L,
        )
        _state.value = current.copy(
            tabs = current.tabs + tab,
            activeTabId = if (shouldSelect) tab.id else current.activeTabId,
        )
        return tab
    }

    fun selectTab(tabId: String): SpatialTab? {
        val current = _state.value
        val target = current.tabs.firstOrNull { it.id == tabId } ?: return null
        if (target.isTornOut) return null
        val now = clock()
        val updated = current.copy(
            tabs = current.tabs.map { if (it.id == tabId) it.copy(lastActiveAtMillis = now) else it },
            activeTabId = tabId,
        )
        _state.value = updated
        return updated.tabs.firstOrNull { it.id == tabId }
    }

    fun closeTab(tabId: String): SpatialTab? {
        val current = _state.value
        val target = current.tabs.firstOrNull { it.id == tabId } ?: return null
        val dockedBefore = current.dockedTabs
        val closedDockIndex = dockedBefore.indexOfFirst { it.id == tabId }
        val remaining = current.tabs.filterNot { it.id == tabId }
        val dockedRemaining = remaining.filter { !it.isTornOut }
        val activeStillValid = current.activeTabId != null &&
            current.activeTabId != tabId &&
            dockedRemaining.any { it.id == current.activeTabId }
        val nextActiveId = when {
            activeStillValid -> current.activeTabId
            current.activeTabId == tabId && closedDockIndex >= 0 ->
                dockedRemaining.getOrNull(closedDockIndex)?.id ?: dockedRemaining.lastOrNull()?.id
            else -> dockedRemaining.firstOrNull()?.id
        }
        _state.value = current.copy(tabs = remaining, activeTabId = nextActiveId)
        return target
    }

    // ── Navigation & history ─────────────────────────────────────────────────

    /**
     * Navigates [tabId] to [rawInput] (URL or search query). Any forward
     * history is truncated, just like a desktop browser. [pageHtml] lets the
     * manager sniff WebXR manifest pages once a page has loaded.
     */
    fun navigate(
        tabId: String,
        rawInput: String,
        title: String? = null,
        pageHtml: String? = null,
        nowMillis: Long? = null,
    ): SpatialTab? {
        val current = _state.value
        val target = current.tabs.firstOrNull { it.id == tabId } ?: return null
        val now = nowMillis ?: clock()
        val normalized = normalizeUrl(rawInput, searchUrlTemplate)
        val baseHistory = target.history
            .take((target.historyIndex + 1).coerceAtLeast(0))
            .ifEmpty { listOf(target.url) }
            .filterNot { it == BLANK_URL && normalized != BLANK_URL }
        val history = if (baseHistory.lastOrNull() == normalized) baseHistory else baseHistory + normalized
        val updatedTab = target.copy(
            title = title?.takeIf { it.isNotBlank() } ?: titleForUrl(normalized),
            url = normalized,
            faviconGlyph = faviconGlyphForUrl(normalized),
            isLoading = false,
            webXrSite = WebXrSiteDetection.detect(normalized, pageHtml),
            history = history,
            historyIndex = history.lastIndex,
            lastActiveAtMillis = if (current.activeTabId == tabId) now else target.lastActiveAtMillis,
        )
        _state.value = current.copy(
            tabs = current.tabs.map { if (it.id == tabId) updatedTab else it },
        )
        return updatedTab
    }

    fun navigateActive(
        rawInput: String,
        title: String? = null,
        pageHtml: String? = null,
    ): SpatialTab? {
        val id = _state.value.activeTabId ?: return null
        return navigate(id, rawInput, title, pageHtml)
    }

    fun navigateBack(tabId: String? = null): SpatialTab? = travelHistory(tabId, -1)

    fun navigateForward(tabId: String? = null): SpatialTab? = travelHistory(tabId, +1)

    private fun travelHistory(tabId: String?, delta: Int): SpatialTab? {
        val current = _state.value
        val id = tabId ?: current.activeTabId ?: return null
        val target = current.tabs.firstOrNull { it.id == id } ?: return null
        val newIndex = target.historyIndex + delta
        if (newIndex < 0 || newIndex >= target.history.size) return null
        val newUrl = target.history[newIndex]
        val updated = target.copy(
            url = newUrl,
            title = titleForUrl(newUrl),
            faviconGlyph = faviconGlyphForUrl(newUrl),
            webXrSite = WebXrSiteDetection.detect(newUrl),
            historyIndex = newIndex,
            lastActiveAtMillis = if (current.activeTabId == id) clock() else target.lastActiveAtMillis,
        )
        _state.value = current.copy(
            tabs = current.tabs.map { if (it.id == id) updated else it },
        )
        return updated
    }

    // ── Floating 3D window tear-out ──────────────────────────────────────────

    /**
     * Tears [tabId] out of the shared browser strip into an independent
     * floating 3D window. Idempotent: tearing out the same tab again returns
     * its existing floating window id. The active tab advances to the next
     * docked tab when the torn tab was active.
     */
    fun tearOutTab(
        tabId: String,
        windowId: String? = null,
        nowMillis: Long? = null,
    ): TearOutResult? {
        val current = _state.value
        val target = current.tabs.firstOrNull { it.id == tabId } ?: return null
        target.floatingWindowId?.let { existing ->
            return TearOutResult(tab = target, floatingWindowId = existing)
        }
        val floatingId = windowId?.takeIf { it.isNotBlank() } ?: floatingWindowIdGenerator()
        val dockedBefore = current.dockedTabs
        val dockIndex = dockedBefore.indexOfFirst { it.id == tabId }
        val now = nowMillis ?: clock()
        val torn = target.copy(
            floatingWindowId = floatingId,
            lastActiveAtMillis = if (current.activeTabId == tabId) now else target.lastActiveAtMillis,
        )
        val updatedTabs = current.tabs.map { if (it.id == tabId) torn else it }
        val remainingDocked = updatedTabs.filter { !it.isTornOut }
        val nextActiveId = if (current.activeTabId == tabId) {
            remainingDocked.getOrNull(dockIndex)?.id ?: remainingDocked.lastOrNull()?.id
        } else {
            current.activeTabId?.takeIf { id -> remainingDocked.any { it.id == id } }
                ?: remainingDocked.firstOrNull()?.id
        }
        _state.value = current.copy(tabs = updatedTabs, activeTabId = nextActiveId)
        return TearOutResult(tab = torn, floatingWindowId = floatingId)
    }

    /** Brings a torn-out tab back into the shared tab strip and focuses it if needed. */
    fun reattachTab(tabId: String): SpatialTab? {
        val current = _state.value
        val target = current.tabs.firstOrNull { it.id == tabId } ?: return null
        if (!target.isTornOut) return target
        val now = clock()
        val reattached = target.copy(floatingWindowId = null, lastActiveAtMillis = now)
        val updatedTabs = current.tabs.map { if (it.id == tabId) reattached else it }
        val activeStillDocked = current.activeTabId?.let { id ->
            updatedTabs.any { it.id == id && !it.isTornOut }
        } == true
        _state.value = current.copy(
            tabs = updatedTabs,
            activeTabId = if (activeStillDocked) current.activeTabId else tabId,
        )
        return reattached
    }

    // ── Bookmarks ────────────────────────────────────────────────────────────

    fun bookmarkFor(url: String): SpatialBookmark? {
        val normalized = normalizeUrl(url, searchUrlTemplate)
        return _state.value.bookmarks.firstOrNull { it.url == normalized }
    }

    fun isBookmarked(url: String): Boolean = bookmarkFor(url) != null

    fun addBookmark(url: String, title: String? = null): SpatialBookmark? {
        val current = _state.value
        val normalized = normalizeUrl(url, searchUrlTemplate)
        if (normalized == BLANK_URL) return null
        current.bookmarks.firstOrNull { it.url == normalized }?.let { return it }
        val bookmark = SpatialBookmark(
            id = bookmarkIdGenerator(),
            title = title?.takeIf { it.isNotBlank() } ?: titleForUrl(normalized),
            url = normalized,
            faviconGlyph = faviconGlyphForUrl(normalized),
            createdAtMillis = clock(),
        )
        _state.value = current.copy(bookmarks = current.bookmarks + bookmark)
        return bookmark
    }

    fun bookmarkTab(tabId: String? = null): SpatialBookmark? {
        val current = _state.value
        val id = tabId ?: current.activeTabId ?: return null
        val tab = current.tabs.firstOrNull { it.id == id } ?: return null
        if (tab.url == BLANK_URL) return null
        return addBookmark(tab.url, tab.title)
    }

    /** Adds or removes the bookmark for [tabId] (active tab by default). Returns new bookmarked state. */
    fun toggleBookmark(tabId: String? = null): Boolean {
        val current = _state.value
        val id = tabId ?: current.activeTabId ?: return false
        val tab = current.tabs.firstOrNull { it.id == id } ?: return false
        if (tab.url == BLANK_URL) return false
        val existing = current.bookmarks.firstOrNull { it.url == tab.url }
        if (existing != null) {
            removeBookmark(existing.id)
            return false
        }
        return addBookmark(tab.url, tab.title) != null
    }

    fun removeBookmark(bookmarkId: String): SpatialBookmark? {
        val current = _state.value
        val target = current.bookmarks.firstOrNull { it.id == bookmarkId } ?: return null
        _state.value = current.copy(bookmarks = current.bookmarks.filterNot { it.id == bookmarkId })
        return target
    }

    fun removeBookmarkByUrl(url: String): Boolean {
        val current = _state.value
        val normalized = normalizeUrl(url, searchUrlTemplate)
        val remaining = current.bookmarks.filterNot { it.url == normalized }
        if (remaining.size == current.bookmarks.size) return false
        _state.value = current.copy(bookmarks = remaining)
        return true
    }

    // ── Additive Optical Reader ──────────────────────────────────────────────

    fun setReaderMode(tabId: String, enabled: Boolean): SpatialTab? {
        val current = _state.value
        val target = current.tabs.firstOrNull { it.id == tabId } ?: return null
        if (target.readerModeEnabled == enabled) return target
        val updated = target.copy(readerModeEnabled = enabled)
        _state.value = current.copy(
            tabs = current.tabs.map { if (it.id == tabId) updated else it },
        )
        return updated
    }

    fun toggleReaderMode(tabId: String? = null): SpatialTab? {
        val current = _state.value
        val id = tabId ?: current.activeTabId ?: return null
        val target = current.tabs.firstOrNull { it.id == id } ?: return null
        return setReaderMode(id, !target.readerModeEnabled)
    }

    fun updateReaderConfig(config: AdditiveReaderConfig): AdditiveReaderConfig {
        val sanitized = config.sanitized()
        _state.value = _state.value.copy(readerConfig = sanitized)
        return sanitized
    }

    fun buildReaderCss(config: AdditiveReaderConfig = _state.value.readerConfig): String =
        config.sanitized().toReaderCss()

    fun buildReaderScript(
        enabled: Boolean = true,
        config: AdditiveReaderConfig = _state.value.readerConfig,
    ): String {
        val sanitized = config.sanitized()
        return if (enabled && sanitized.enabled) {
            sanitized.toInjectionScript(sanitized.toReaderCss())
        } else {
            sanitized.toRemovalScript()
        }
    }

    fun buildReaderPayload(
        enabled: Boolean = true,
        config: AdditiveReaderConfig = _state.value.readerConfig,
    ): ReaderInjectionPayload {
        val sanitized = config.sanitized()
        val active = enabled && sanitized.enabled
        val css = sanitized.toReaderCss()
        return ReaderInjectionPayload(
            enabled = active,
            styleElementId = AdditiveReaderConfig.STYLE_ELEMENT_ID,
            backgroundColorHex = sanitized.backgroundColorHex,
            css = css,
            javascript = if (active) sanitized.toInjectionScript(css) else sanitized.toRemovalScript(),
            config = sanitized,
        )
    }

    fun readerPayloadForTab(tab: SpatialTab): ReaderInjectionPayload =
        buildReaderPayload(enabled = tab.readerModeEnabled, config = _state.value.readerConfig)

    fun readerPayloadForActiveTab(): ReaderInjectionPayload? =
        _state.value.activeTab?.let { readerPayloadForTab(it) }

    // ── Snapshot support ─────────────────────────────────────────────────────

    fun snapshotState(): SpatialBrowserState = _state.value

    fun restore(state: SpatialBrowserState) {
        val sanitizedConfig = state.readerConfig.sanitized()
        val tabs = state.tabs.map { tab ->
            val history = tab.history.ifEmpty { listOf(tab.url) }
            val index = tab.historyIndex.coerceIn(0, history.lastIndex)
            val url = history[index]
            tab.copy(
                history = history,
                historyIndex = index,
                url = url,
                webXrSite = WebXrSiteDetection.detect(url)
                    ?: tab.webXrSite?.takeIf { it.url == url },
            )
        }
        val docked = tabs.filter { !it.isTornOut }
        val validActive = state.activeTabId?.takeIf { id -> docked.any { it.id == id } }
            ?: docked.firstOrNull()?.id
        _state.value = state.copy(
            tabs = tabs,
            activeTabId = validActive,
            readerConfig = sanitizedConfig,
        )
    }

    companion object {
        const val BLANK_URL: String = BLANK_PAGE_URL
        const val DEFAULT_SEARCH_URL_TEMPLATE: String = "https://www.google.com/search?q=%s"

        private val SCHEME_REGEX = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*)://(.*)$")
        private val OPAQUE_SCHEME_REGEX = Regex("^(about|data|blob):", RegexOption.IGNORE_CASE)
        private val LOCALHOST_OR_IP_REGEX = Regex(
            "^(localhost|\\d{1,3}(\\.\\d{1,3}){3})(:\\d{1,5})?$",
            RegexOption.IGNORE_CASE,
        )
        private val HOST_LABEL_REGEX = Regex("^[a-zA-Z0-9]([a-zA-Z0-9-]*[a-zA-Z0-9])?$")
        private val TLD_REGEX = Regex("^(?:[a-zA-Z]{2,}|xn--[a-zA-Z0-9-]+)$")

        /**
         * Normalizes raw omnibox input:
         *  - blank -> `about:blank`
         *  - existing schemes (`https://`, `http://`, `file://`, `about:`, `data:`) kept
         *  - `localhost` / IPv4 -> `http://`
         *  - domain-like input -> `https://`
         *  - anything else (spaces, single words, version numbers, emails) -> search URL
         */
        fun normalizeUrl(raw: String, searchUrlTemplate: String = DEFAULT_SEARCH_URL_TEMPLATE): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return BLANK_URL
            if (trimmed.equals("about:blank", ignoreCase = true)) return BLANK_URL

            SCHEME_REGEX.matchEntire(trimmed)?.let { match ->
                val scheme = match.groupValues[1].lowercase()
                val rest = match.groupValues[2]
                if (rest.isBlank()) return BLANK_URL
                return "$scheme://$rest"
            }
            if (OPAQUE_SCHEME_REGEX.containsMatchIn(trimmed)) {
                if (trimmed.startsWith("about:", ignoreCase = true)) {
                    return "about:" + trimmed.substringAfter(':')
                }
                return trimmed
            }
            if (trimmed.startsWith("//")) {
                val rest = trimmed.drop(2)
                if (rest.isEmpty()) return BLANK_URL
                return normalizeUrl("https://$rest", searchUrlTemplate)
            }
            if (trimmed.any { it.isWhitespace() }) {
                return searchUrl(trimmed, searchUrlTemplate)
            }
            val authority = trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
            val host = authority.substringBefore(':')
            return when {
                LOCALHOST_OR_IP_REGEX.matches(authority) -> "http://$trimmed"
                authority.startsWith("[") && authority.contains("]") -> "http://$trimmed"
                isLikelyDomain(host) -> "https://$trimmed"
                else -> searchUrl(trimmed, searchUrlTemplate)
            }
        }

        fun searchUrl(
            query: String,
            searchUrlTemplate: String = DEFAULT_SEARCH_URL_TEMPLATE,
        ): String {
            val cleaned = query.trim()
            val encoded = URLEncoder.encode(cleaned, Charsets.UTF_8.name()).replace("+", "%20")
            return if (searchUrlTemplate.contains("%s")) {
                searchUrlTemplate.replace("%s", encoded)
            } else {
                searchUrlTemplate + encoded
            }
        }

        /** Derives a human-friendly tab title from a normalized URL. */
        fun titleForUrl(url: String): String {
            val trimmed = url.trim()
            if (trimmed.isEmpty() || trimmed.equals(BLANK_URL, ignoreCase = true)) return "New Tab"
            val host = WebXrSiteDetection.hostOf(trimmed)
            if (host != null) {
                if (host == WebXrSiteDetection.BLOOD_XR_HOST ||
                    host.endsWith("." + WebXrSiteDetection.BLOOD_XR_HOST)
                ) {
                    return "Blood XR"
                }
                if (host == WebXrSiteDetection.NEARBY_CODER_HOST ||
                    host == "www.${WebXrSiteDetection.NEARBY_CODER_HOST}"
                ) {
                    return "Nearby Coder × Blood Aura"
                }
                if (host == "google.com" || host == "www.google.com" ||
                    host.startsWith("google.") || host.startsWith("www.google.")
                ) {
                    val query = queryParameter(trimmed, "q")
                    if (!query.isNullOrBlank()) {
                        val short = if (query.length > 40) query.take(39).trimEnd() + "…" else query
                        return "Search · $short"
                    }
                }
                return host.removePrefix("www.")
            }
            return trimmed.take(48)
        }

        fun faviconGlyphForUrl(url: String): String {
            if (url == BLANK_URL) return "＋"
            if (WebXrSiteDetection.detect(url) != null) return "◈"
            val host = WebXrSiteDetection.hostOf(url)
            return when {
                host != null && (host.contains("google.") || host.contains("bing.") || host.contains("duckduckgo.")) &&
                    (url.contains("/search") || url.contains("?q=")) -> "⌕"
                host == "github.com" || host == "www.github.com" -> "⌘"
                host?.startsWith("mail.") == true -> "✉"
                host?.startsWith("docs.") == true -> "▤"
                host == "youtube.com" || host == "www.youtube.com" -> "▶"
                else -> "◎"
            }
        }

        private fun isLikelyDomain(host: String): Boolean {
            if (host.isEmpty() || host.length > 253 || host.contains('@')) return false
            val labels = host.split('.')
            if (labels.size < 2) return false
            if (labels.any { it.isEmpty() || it.length > 63 || !HOST_LABEL_REGEX.matches(it) }) return false
            return TLD_REGEX.matches(labels.last())
        }

        private fun queryParameter(url: String, name: String): String? {
            val query = url.substringAfter('?', "").substringBefore('#')
            if (query.isEmpty()) return null
            return query.split('&').firstNotNullOfOrNull { pair ->
                val key = pair.substringBefore('=')
                if (key == name) {
                    val value = pair.substringAfter('=', "")
                    try {
                        URLDecoder.decode(value, Charsets.UTF_8.name())
                    } catch (e: IllegalArgumentException) {
                        value
                    }
                } else {
                    null
                }
            }
        }
    }
}
