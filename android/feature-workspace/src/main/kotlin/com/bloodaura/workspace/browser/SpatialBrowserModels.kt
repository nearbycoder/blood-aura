package com.bloodaura.workspace.browser

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.roundToInt

/** Canonical empty page used by fresh tabs and rejected navigations. */
const val BLANK_PAGE_URL: String = "about:blank"

/**
 * A single tab inside the Blood Aura spatial browser.
 *
 * A tab lives either in the shared multi-tab browser strip ([floatingWindowId] == null)
 * or, once torn out, inside an independent floating 3D window ([floatingWindowId] != null).
 * History is stored per tab as an index into [history] so back / forward is O(1) to query.
 */
@Serializable
data class SpatialTab(
    val id: String,
    val title: String = "New Tab",
    val url: String = BLANK_PAGE_URL,
    val faviconGlyph: String = "◎",
    val isLoading: Boolean = false,
    val readerModeEnabled: Boolean = true,
    val floatingWindowId: String? = null,
    val webXrSite: WebXrSiteInfo? = null,
    val history: List<String> = listOf(BLANK_PAGE_URL),
    val historyIndex: Int = 0,
    val createdAtMillis: Long = 0L,
    val lastActiveAtMillis: Long = 0L,
) {
    /** True once this tab has been torn out into its own floating 3D window. */
    val isTornOut: Boolean get() = floatingWindowId != null

    val canGoBack: Boolean get() = historyIndex > 0 && history.isNotEmpty()

    val canGoForward: Boolean get() = historyIndex >= 0 && historyIndex < history.lastIndex

    val hasWebXrSite: Boolean get() = webXrSite != null

    /** URL safe to display in the omnibox (blank tab shows placeholder instead). */
    val displayUrl: String get() = if (url == BLANK_PAGE_URL) "" else url
}

/** A saved bookmark shared across every spatial browser tab / floating window. */
@Serializable
data class SpatialBookmark(
    val id: String,
    val title: String,
    val url: String,
    val faviconGlyph: String = "◎",
    val createdAtMillis: Long = 0L,
)

/**
 * Additive-optics reading configuration for XREAL Aura.
 *
 * XREAL Aura is an additive-light see-through display: pure black (`#000000`)
 * renders as completely transparent clear air, while a white web page fires
 * every pixel at up to 1050 nits and blinds the wearer. The Optical Reader
 * injects pure-black backgrounds, dims text via [textLuminanceScale], enlarges
 * body copy to [fontSizeSp], and paints links in a luminous [linkAccentHex].
 */
@Serializable
data class AdditiveReaderConfig(
    val enabled: Boolean = true,
    val backgroundColorHex: String = PURE_BLACK,
    val textColorHex: String = DEFAULT_TEXT_COLOR,
    val mutedTextColorHex: String = DEFAULT_MUTED_TEXT_COLOR,
    val linkAccentHex: String = DEFAULT_LINK_ACCENT,
    /** Scales text luminance so white pages do not blind the user on 1050-nit Micro-OLEDs. */
    val textLuminanceScale: Float = DEFAULT_TEXT_LUMINANCE_SCALE,
    /** CSS base font size in sp/px; body copy follows this size. */
    val fontSizeSp: Int = DEFAULT_FONT_SIZE_SP,
    val lineHeightMultiplier: Float = DEFAULT_LINE_HEIGHT_MULTIPLIER,
    val contentMaxWidthPx: Int = DEFAULT_CONTENT_WIDTH_PX,
    val flattenBrightMedia: Boolean = true,
) {
    /**
     * Returns a clamped, safe copy. Pure black is always enforced for the
     * background because any non-black backdrop is opaque on additive optics.
     */
    fun sanitized(): AdditiveReaderConfig = copy(
        backgroundColorHex = PURE_BLACK,
        textColorHex = normalizeHexColor(textColorHex, DEFAULT_TEXT_COLOR),
        mutedTextColorHex = normalizeHexColor(mutedTextColorHex, DEFAULT_MUTED_TEXT_COLOR),
        linkAccentHex = normalizeHexColor(linkAccentHex, DEFAULT_LINK_ACCENT),
        textLuminanceScale = if (textLuminanceScale.isNaN()) {
            DEFAULT_TEXT_LUMINANCE_SCALE
        } else {
            textLuminanceScale.coerceIn(MIN_TEXT_LUMINANCE_SCALE, MAX_TEXT_LUMINANCE_SCALE)
        },
        fontSizeSp = fontSizeSp.coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP),
        lineHeightMultiplier = if (lineHeightMultiplier.isNaN()) {
            DEFAULT_LINE_HEIGHT_MULTIPLIER
        } else {
            lineHeightMultiplier.coerceIn(MIN_LINE_HEIGHT_MULTIPLIER, MAX_LINE_HEIGHT_MULTIPLIER)
        },
        contentMaxWidthPx = contentMaxWidthPx.coerceIn(MIN_CONTENT_WIDTH_PX, MAX_CONTENT_WIDTH_PX),
    )

    /** Text color after applying [textLuminanceScale] to [textColorHex]. */
    fun effectiveTextColorHex(): String {
        val clean = sanitized()
        return scaleHexColor(clean.textColorHex, clean.textLuminanceScale)
    }

    /** Muted text color after applying [textLuminanceScale]. */
    fun effectiveMutedTextColorHex(): String {
        val clean = sanitized()
        return scaleHexColor(clean.mutedTextColorHex, clean.textLuminanceScale)
    }

    /** Builds the pure-black additive-optics CSS injected into the page. */
    fun toReaderCss(): String {
        val clean = sanitized()
        val text = scaleHexColor(clean.textColorHex, clean.textLuminanceScale)
        val muted = scaleHexColor(clean.mutedTextColorHex, clean.textLuminanceScale)
        return buildString {
            appendLine("/* Blood Aura Additive Optical Reader — XREAL Aura transparent-optics stylesheet */")
            appendLine(":root {")
            appendLine("  color-scheme: dark !important;")
            appendLine("  --aura-black: ${clean.backgroundColorHex};")
            appendLine("  --aura-text: $text;")
            appendLine("  --aura-muted: $muted;")
            appendLine("  --aura-accent: ${clean.linkAccentHex};")
            appendLine("  --aura-font-size: ${clean.fontSizeSp}px;")
            appendLine("  --aura-line-height: ${clean.lineHeightMultiplier};")
            appendLine("  --aura-max-width: ${clean.contentMaxWidthPx}px;")
            appendLine("}")
            appendLine("html, body, #app, #root, #__next, main, article, section, header, footer, nav, aside, div, p, span, li, ul, ol, blockquote, table, tr, td, th, pre, code {")
            appendLine("  background: #000000 !important;")
            appendLine("  background-color: #000000 !important;")
            appendLine("  background-image: none !important;")
            appendLine("  color: var(--aura-text) !important;")
            appendLine("  box-shadow: none !important;")
            appendLine("  text-shadow: none !important;")
            appendLine("}")
            appendLine("html {")
            appendLine("  background: #000000 !important;")
            appendLine("  min-height: 100%;")
            appendLine("  font-size: var(--aura-font-size) !important;")
            appendLine("  -webkit-text-size-adjust: 100% !important;")
            appendLine("}")
            appendLine("body {")
            appendLine("  background: #000000 !important;")
            appendLine("  color: var(--aura-text) !important;")
            appendLine("  margin: 0 auto !important;")
            appendLine("  padding: 24px 20px 80px !important;")
            appendLine("  max-width: var(--aura-max-width) !important;")
            appendLine("  font-family: -apple-system, BlinkMacSystemFont, \"Segoe UI\", Roboto, sans-serif !important;")
            appendLine("  font-size: 1rem !important;")
            appendLine("  line-height: var(--aura-line-height) !important;")
            appendLine("  letter-spacing: 0.01em !important;")
            appendLine("}")
            appendLine("p, li, dd, dt, blockquote, figcaption, td, th {")
            appendLine("  font-size: 1rem !important;")
            appendLine("  line-height: var(--aura-line-height) !important;")
            appendLine("  color: var(--aura-text) !important;")
            appendLine("  background: transparent !important;")
            appendLine("}")
            appendLine("h1, h2, h3, h4, h5, h6 {")
            appendLine("  color: var(--aura-text) !important;")
            appendLine("  background: transparent !important;")
            appendLine("  line-height: 1.25 !important;")
            appendLine("  letter-spacing: -0.01em !important;")
            appendLine("}")
            appendLine("small, figcaption, time, .muted, .caption {")
            appendLine("  color: var(--aura-muted) !important;")
            appendLine("}")
            appendLine("a, a *, a:visited, a:visited * {")
            appendLine("  color: var(--aura-accent) !important;")
            appendLine("  background: transparent !important;")
            appendLine("  text-decoration: underline !important;")
            appendLine("  text-decoration-color: var(--aura-accent) !important;")
            appendLine("  text-shadow: none !important;")
            appendLine("}")
            appendLine("a:hover, a:hover * {")
            appendLine("  filter: brightness(1.25) !important;")
            appendLine("}")
            appendLine("img, video, canvas, svg, picture, iframe, embed, object {")
            appendLine("  max-width: 100% !important;")
            appendLine("  height: auto !important;")
            if (clean.flattenBrightMedia) {
                appendLine("  filter: brightness(0.72) contrast(1.08) saturate(0.92) !important;")
            }
            appendLine("  border-radius: 6px !important;")
            appendLine("}")
            appendLine("input, textarea, select, button {")
            appendLine("  background: #05080D !important;")
            appendLine("  color: var(--aura-text) !important;")
            appendLine("  border: 1px solid rgba(56, 189, 248, 0.45) !important;")
            appendLine("  border-radius: 8px !important;")
            appendLine("  box-shadow: none !important;")
            appendLine("}")
            appendLine("pre, code, kbd, samp {")
            appendLine("  background: #05080D !important;")
            appendLine("  color: var(--aura-text) !important;")
            appendLine("  border: 1px solid rgba(56, 189, 248, 0.25) !important;")
            appendLine("  border-radius: 6px !important;")
            appendLine("}")
            appendLine("pre { padding: 12px !important; overflow-x: auto !important; }")
            appendLine("code { padding: 1px 4px !important; }")
            appendLine("::selection { background: var(--aura-accent) !important; color: #000000 !important; }")
            appendLine("hr { border: 0 !important; border-top: 1px solid rgba(148, 163, 184, 0.35) !important; }")
            appendLine("/* End Blood Aura Additive Optical Reader */")
        }.trimEnd()
    }

    /**
     * Builds a self-executing JS payload that injects (or refreshes) the Optical
     * Reader stylesheet and re-asserts pure-black backgrounds on SPA navigation.
     */
    fun toInjectionScript(css: String = toReaderCss()): String {
        val clean = sanitized()
        val styleIdLiteral = JsonPrimitive(STYLE_ELEMENT_ID).toString()
        val cssLiteral = JsonPrimitive(css).toString()
        val blackLiteral = JsonPrimitive(clean.backgroundColorHex).toString()
        val textLiteral = JsonPrimitive(scaleHexColor(clean.textColorHex, clean.textLuminanceScale)).toString()
        val accentLiteral = JsonPrimitive(clean.linkAccentHex).toString()
        return """
(function () {
  var STYLE_ID = $styleIdLiteral;
  var READER_CSS = $cssLiteral;
  var CONFIG = {
    background: $blackLiteral,
    textColor: $textLiteral,
    accent: $accentLiteral,
    fontPx: ${clean.fontSizeSp},
    luminanceScale: ${clean.textLuminanceScale}
  };
  function applyAuraReader() {
    if (!document || !document.documentElement) return;
    var style = document.getElementById(STYLE_ID);
    if (!style) {
      style = document.createElement('style');
      style.id = STYLE_ID;
      (document.head || document.documentElement).appendChild(style);
    }
    if (style.textContent !== READER_CSS) style.textContent = READER_CSS;
    document.documentElement.classList.add('blood-aura-reader');
    document.documentElement.style.setProperty('background', CONFIG.background, 'important');
    document.documentElement.style.setProperty('background-color', CONFIG.background, 'important');
    document.documentElement.style.setProperty('color-scheme', 'dark', 'important');
    if (document.body) {
      document.body.style.setProperty('background', CONFIG.background, 'important');
      document.body.style.setProperty('background-color', CONFIG.background, 'important');
      document.body.style.setProperty('color', CONFIG.textColor, 'important');
    }
    if (!window.__bloodAuraReaderObserver && typeof MutationObserver !== 'undefined') {
      try {
        window.__bloodAuraReaderObserver = new MutationObserver(function () {
          if (!document.getElementById(STYLE_ID)) applyAuraReader();
        });
        window.__bloodAuraReaderObserver.observe(document.documentElement, { childList: true });
      } catch (e) {}
    }
  }
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', applyAuraReader, { once: true });
  } else {
    applyAuraReader();
  }
  window.__bloodAuraOpticalReader = { apply: applyAuraReader, config: CONFIG };
})();
        """.trimIndent()
    }

    /** JS payload used when the Optical Reader is toggled off for a tab. */
    fun toRemovalScript(): String {
        val styleIdLiteral = JsonPrimitive(STYLE_ELEMENT_ID).toString()
        return """
(function () {
  var style = document.getElementById($styleIdLiteral);
  if (style && style.parentNode) style.parentNode.removeChild(style);
  if (document.documentElement) {
    document.documentElement.classList.remove('blood-aura-reader');
    document.documentElement.style.removeProperty('background');
    document.documentElement.style.removeProperty('background-color');
    document.documentElement.style.removeProperty('color-scheme');
  }
  if (document.body) {
    document.body.style.removeProperty('background');
    document.body.style.removeProperty('background-color');
    document.body.style.removeProperty('color');
  }
  if (window.__bloodAuraReaderObserver) {
    try { window.__bloodAuraReaderObserver.disconnect(); } catch (e) {}
    window.__bloodAuraReaderObserver = null;
  }
})();
        """.trimIndent()
    }

    companion object {
        const val PURE_BLACK: String = "#000000"
        const val DEFAULT_TEXT_COLOR: String = "#F8FAFC"
        const val DEFAULT_MUTED_TEXT_COLOR: String = "#94A3B8"
        const val DEFAULT_LINK_ACCENT: String = "#38BDF8"
        const val DEFAULT_TEXT_LUMINANCE_SCALE: Float = 0.82f
        const val DEFAULT_FONT_SIZE_SP: Int = 18
        const val DEFAULT_LINE_HEIGHT_MULTIPLIER: Float = 1.65f
        const val DEFAULT_CONTENT_WIDTH_PX: Int = 860

        const val MIN_TEXT_LUMINANCE_SCALE: Float = 0.35f
        const val MAX_TEXT_LUMINANCE_SCALE: Float = 1f
        const val MIN_FONT_SIZE_SP: Int = 12
        const val MAX_FONT_SIZE_SP: Int = 36
        const val MIN_LINE_HEIGHT_MULTIPLIER: Float = 1.2f
        const val MAX_LINE_HEIGHT_MULTIPLIER: Float = 2.4f
        const val MIN_CONTENT_WIDTH_PX: Int = 420
        const val MAX_CONTENT_WIDTH_PX: Int = 1400

        const val STYLE_ELEMENT_ID: String = "blood-aura-additive-reader"

        /** Normalizes `#RGB`, `#RRGGBB` or `RRGGBB`; invalid input returns [fallback]. */
        fun normalizeHexColor(raw: String, fallback: String): String {
            val cleaned = raw.trim().removePrefix("#")
            val expanded = when (cleaned.length) {
                3 -> cleaned.map { "$it$it" }.joinToString("")
                6 -> cleaned
                else -> return fallback
            }
            if (expanded.any { ch -> ch !in '0'..'9' && ch !in 'a'..'f' && ch !in 'A'..'F' }) {
                return fallback
            }
            return "#" + expanded.uppercase()
        }

        /** Multiplies each RGB channel of [hex] by [scale] (`0..1`). */
        fun scaleHexColor(hex: String, scale: Float): String {
            val normalized = normalizeHexColor(hex, PURE_BLACK)
            val safeScale = if (scale.isNaN()) 1f else scale.coerceIn(0f, 1f)
            val red = normalized.substring(1, 3).toInt(16)
            val green = normalized.substring(3, 5).toInt(16)
            val blue = normalized.substring(5, 7).toInt(16)
            fun channel(value: Int): String {
                val scaled = (value * safeScale).roundToInt().coerceIn(0, 255)
                return scaled.toString(16).uppercase().padStart(2, '0')
            }
            return "#${channel(red)}${channel(green)}${channel(blue)}"
        }
    }
}

/** How a page was identified as a Blood XR / WebXR destination. */
@Serializable
enum class WebXrSiteKind(val label: String) {
    BLOOD_XR_HUB("Blood XR Hub"),
    NEARBY_CODER_HUB("Nearby Coder Hub"),
    WEBXR_MANIFEST("WebXR Manifest Page"),
}

/** Result of auto-detecting a WebXR-capable page for one-tap Full Space launch. */
@Serializable
data class WebXrSiteInfo(
    val kind: WebXrSiteKind,
    val url: String,
    val host: String,
    val label: String,
    val launchLabel: String = "Enter Full Space",
    val manifestUrl: String? = null,
    val isOneTapFullSpace: Boolean = true,
) {
    val isBloodXrHost: Boolean get() = kind == WebXrSiteKind.BLOOD_XR_HUB
    val isManifestPage: Boolean get() = kind == WebXrSiteKind.WEBXR_MANIFEST
    val badgeText: String get() = "BLOOD XR · ${launchLabel.uppercase()}"
}

/**
 * Auto-detects WebXR pages for the one-tap "Blood XR · Enter Full Space" badge.
 *
 * Recognizes:
 *  - `bloodxr.com` (and subdomains)
 *  - `nearbycoder.github.io`
 *  - pages linking a WebXR manifest (`.webmanifest` / `webxr` href) or exposing
 *    `navigator.xr.requestSession(...)` / `xr-spatial-tracking` / immersive session hints
 *  - direct `.webmanifest` URLs
 */
object WebXrSiteDetection {
    const val BLOOD_XR_HOST: String = "bloodxr.com"
    const val NEARBY_CODER_HOST: String = "nearbycoder.github.io"

    private val WEBXR_HTML_SIGNAL = Regex(
        "navigator\\.xr|xr-spatial-tracking|immersive-vr|immersive-ar|webxr",
        RegexOption.IGNORE_CASE,
    )
    private val REQUEST_SESSION_REGEX = Regex("requestSession\\s*\\(", RegexOption.IGNORE_CASE)
    private val LINK_TAG_REGEX = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val WHITESPACE_REGEX = Regex("\\s+")

    /** Extracts a lowercase host (without port) from a full or scheme-less URL. */
    fun hostOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        var value = url.trim()
        val schemeIndex = value.indexOf("://")
        if (schemeIndex >= 0) {
            value = value.substring(schemeIndex + 3)
        }
        if (value.startsWith("//")) value = value.drop(2)
        val authority = value.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isBlank() || authority.contains('@')) return null
        val host = if (authority.startsWith("[")) {
            authority.substringBefore("]") + "]"
        } else {
            authority.substringBefore(':')
        }
        return host.trim().trim('.').lowercase().takeIf { it.isNotEmpty() }
    }

    fun isKnownHost(url: String?): Boolean {
        val host = hostOf(url) ?: return false
        return host == BLOOD_XR_HOST ||
            host.endsWith(".$BLOOD_XR_HOST") ||
            host == NEARBY_CODER_HOST ||
            host == "www.$NEARBY_CODER_HOST"
    }

    fun isWebXrSite(url: String, pageHtml: String? = null): Boolean = detect(url, pageHtml) != null

    fun detect(
        url: String,
        pageHtml: String? = null,
        manifestUrl: String? = null,
    ): WebXrSiteInfo? {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("about:", ignoreCase = true)) return null
        val host = hostOf(trimmed) ?: return null
        val canonical = canonicalUrl(trimmed)

        if (host == BLOOD_XR_HOST || host.endsWith(".$BLOOD_XR_HOST")) {
            return WebXrSiteInfo(
                kind = WebXrSiteKind.BLOOD_XR_HUB,
                url = canonical,
                host = host,
                label = "Blood XR",
            )
        }
        if (host == NEARBY_CODER_HOST || host == "www.$NEARBY_CODER_HOST") {
            return WebXrSiteInfo(
                kind = WebXrSiteKind.NEARBY_CODER_HUB,
                url = canonical,
                host = host.removePrefix("www."),
                label = "Nearby Coder × Blood Aura",
            )
        }

        val cleanHtml = pageHtml?.takeIf { it.isNotBlank() }
        val foundManifest = manifestUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: cleanHtml?.let { findManifestHref(it) }
        val htmlHasXrSignal = cleanHtml != null && WEBXR_HTML_SIGNAL.containsMatchIn(cleanHtml)
        val pageUsesWebXrApi = cleanHtml != null && (
            (cleanHtml.contains("navigator.xr", ignoreCase = true) &&
                REQUEST_SESSION_REGEX.containsMatchIn(cleanHtml)) ||
                cleanHtml.contains("xr-spatial-tracking", ignoreCase = true) ||
                cleanHtml.contains("immersive-vr", ignoreCase = true) ||
                cleanHtml.contains("immersive-ar", ignoreCase = true)
            )
        val manifestHasXr = foundManifest != null && (
            foundManifest.contains("xr", ignoreCase = true) ||
                foundManifest.endsWith(".webmanifest", ignoreCase = true)
            )
        val path = pathOf(trimmed).substringBefore('?').substringBefore('#')
        val directManifest = path.endsWith(".webmanifest", ignoreCase = true) ||
            (path.endsWith(".json", ignoreCase = true) && path.contains("webxr", ignoreCase = true))

        val detectedManifestPage = manifestUrl?.isNotBlank() == true ||
            directManifest ||
            (htmlHasXrSignal && (manifestHasXr || pageUsesWebXrApi))

        if (!detectedManifestPage) return null

        return WebXrSiteInfo(
            kind = WebXrSiteKind.WEBXR_MANIFEST,
            url = canonical,
            host = host,
            label = if (directManifest) "WebXR Manifest" else "WebXR Page",
            manifestUrl = foundManifest ?: if (directManifest) canonical else null,
        )
    }

    private fun canonicalUrl(url: String): String = when {
        url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true) -> url
        url.startsWith("//") -> "https:$url"
        else -> "https://$url"
    }

    private fun pathOf(url: String): String {
        val schemeIndex = url.indexOf("://")
        val afterScheme = if (schemeIndex >= 0) url.substring(schemeIndex + 3) else url.removePrefix("//")
        val slash = afterScheme.indexOf('/')
        return if (slash >= 0) afterScheme.substring(slash) else "/"
    }

    private fun findManifestHref(html: String): String? {
        for (match in LINK_TAG_REGEX.findAll(html)) {
            val tag = match.value
            val rel = readAttribute(tag, "rel") ?: continue
            if (rel.split(WHITESPACE_REGEX).any { it.equals("manifest", ignoreCase = true) }) {
                val href = readAttribute(tag, "href")
                if (!href.isNullOrBlank()) return href.trim()
            }
        }
        return null
    }

    private fun readAttribute(tag: String, name: String): String? {
        val regex = Regex(
            "(?:^|\\s)$name\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
            RegexOption.IGNORE_CASE,
        )
        val match = regex.find(tag) ?: return null
        return match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
    }
}

/** Complete browser state published through [SpatialBrowserManager.state]. */
@Serializable
data class SpatialBrowserState(
    val tabs: List<SpatialTab> = emptyList(),
    val activeTabId: String? = null,
    val bookmarks: List<SpatialBookmark> = emptyList(),
    val readerConfig: AdditiveReaderConfig = AdditiveReaderConfig(),
) {
    val activeTab: SpatialTab? get() = tabs.firstOrNull { it.id == activeTabId }

    /** Tabs currently shown in the shared multi-tab browser strip. */
    val dockedTabs: List<SpatialTab> get() = tabs.filter { !it.isTornOut }

    /** Tabs torn out into independent floating 3D windows. */
    val floatingTabs: List<SpatialTab> get() = tabs.filter { it.isTornOut }

    val dockedTabCount: Int get() = dockedTabs.size
    val floatingTabCount: Int get() = floatingTabs.size

    val activeWebXrSite: WebXrSiteInfo? get() = activeTab?.webXrSite
}
