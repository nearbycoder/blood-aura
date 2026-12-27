package com.bloodaura.workspace.media

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import java.net.URI
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.roundToInt

// ─────────────────────────────────────────────────────────────────────────────
// Share configuration
// ─────────────────────────────────────────────────────────────────────────────

/** Transport used to reach a local media source from the Aura compute puck. */
@Serializable
enum class NetworkShareProtocol(val family: String) {
    SMB("smb"),
    WEBDAV("webdav"),
    LOCAL_STORAGE("local"),
}

/**
 * Connection descriptor for one local-network or USB media share.
 *
 * SMB shares target `smb://host[:port]/shareName/basePath`; WebDAV shares
 * target an HTTP(S) collection URL; LOCAL_STORAGE points at a mounted path
 * (for example a USB-C flash drive under `/storage/...` or app files dir).
 */
@Serializable
data class NetworkShareConfig(
    val id: String,
    val displayName: String = id,
    val protocol: NetworkShareProtocol,
    val host: String = "",
    val port: Int? = null,
    val shareName: String = "",
    val basePath: String = "",
    val baseUrl: String = "",
    val username: String = "",
    val password: String = "",
    val domain: String = "",
    val encrypted: Boolean = true,
    val readOnly: Boolean = true,
) {
    val effectivePort: Int?
        get() = port ?: when (protocol) {
            NetworkShareProtocol.SMB -> 445
            NetworkShareProtocol.WEBDAV -> if (encrypted) 443 else 80
            NetworkShareProtocol.LOCAL_STORAGE -> null
        }

    /** Returns the list of human-readable configuration problems (empty = valid). */
    fun validate(): List<String> {
        val problems = mutableListOf<String>()
        if (id.isBlank()) problems += "Share id must not be blank"
        if (displayName.isBlank()) problems += "Share display name must not be blank"
        val explicitPort = port
        if (explicitPort != null && explicitPort !in 1..65535) {
            problems += "Port must be between 1 and 65535"
        }
        when (protocol) {
            NetworkShareProtocol.SMB -> {
                if (host.isBlank()) problems += "SMB shares require a host"
                if (shareName.isBlank()) problems += "SMB shares require a shareName"
            }
            NetworkShareProtocol.WEBDAV -> {
                if (baseUrl.isBlank() && host.isBlank()) {
                    problems += "WebDAV shares require a baseUrl or host"
                }
                if (baseUrl.isNotBlank() && !looksLikeHttpUrl(baseUrl)) {
                    problems += "WebDAV baseUrl must be an http:// or https:// URL"
                }
            }
            NetworkShareProtocol.LOCAL_STORAGE -> {
                if (basePath.isBlank()) problems += "Local storage shares require a basePath"
            }
        }
        return problems
    }

    fun isValid(): Boolean = validate().isEmpty()

    /** Canonical base URL for a WebDAV collection (no trailing slash), or null for other protocols. */
    fun webDavBaseUrl(): String? {
        if (protocol != NetworkShareProtocol.WEBDAV) return null
        val raw = baseUrl.trim()
        val base = if (raw.isNotEmpty()) {
            val withScheme = if (looksLikeHttpUrl(raw)) {
                raw
            } else {
                "${if (encrypted) "https" else "http"}://$raw"
            }
            if (port != null) {
                runCatching {
                    val uri = URI(withScheme)
                    val scheme = uri.scheme ?: if (encrypted) "https" else "http"
                    val hostPart = uri.host ?: host.trim()
                    val pathPart = uri.rawPath.orEmpty().trimEnd('/')
                    "$scheme://$hostPart:$port$pathPart"
                }.getOrDefault(withScheme)
            } else {
                withScheme
            }
        } else {
            val scheme = if (encrypted) "https" else "http"
            val authority = buildAuthority(host.trim(), effectivePort, scheme)
            "$scheme://$authority"
        }
        val basePathSegment = encodePathSegments(basePath)
        return when {
            base.endsWith("/") && basePathSegment.isEmpty() -> base.trimEnd('/')
            basePathSegment.isEmpty() -> base.trimEnd('/')
            else -> "${base.trimEnd('/')}/$basePathSegment"
        }
    }

    /** Resolves a share-relative path into the protocol-native URI. */
    fun uriFor(relativePath: String = ""): String {
        val encodedRelative = encodePathSegments(relativePath)
        return when (protocol) {
            NetworkShareProtocol.SMB -> {
                val scheme = "smb"
                val authority = buildAuthority(host.trim(), effectivePort, scheme)
                val sharePart = encodePathSegment(shareName.trim())
                val basePart = encodePathSegments(basePath)
                val parts = listOfNotNull(
                    authority.takeIf { it.isNotEmpty() },
                    sharePart.takeIf { it.isNotEmpty() },
                    basePart.takeIf { it.isNotEmpty() },
                    encodedRelative.takeIf { it.isNotEmpty() },
                )
                if (parts.isEmpty()) "$scheme://" else "$scheme://${parts.joinToString("/")}"
            }
            NetworkShareProtocol.WEBDAV -> {
                val root = webDavBaseUrl().orEmpty()
                if (encodedRelative.isEmpty()) root else "${root.trimEnd('/')}/$encodedRelative"
            }
            NetworkShareProtocol.LOCAL_STORAGE -> {
                val root = localRootPath().orEmpty()
                val relative = relativePath.trim().trimStart('/', '\\').replace('\\', '/')
                when {
                    relative.isEmpty() -> root
                    root.isEmpty() -> relative
                    root == "/" -> "/$relative"
                    root.endsWith("/") -> "$root$relative"
                    else -> "$root/$relative"
                }
            }
        }
    }

    /** WebDAV URL for [relativePath] (alias used by request builders). */
    fun webDavUrl(relativePath: String = ""): String? {
        if (protocol != NetworkShareProtocol.WEBDAV) return null
        return uriFor(relativePath)
    }

    /** Local root path for USB / LOCAL_STORAGE shares, or null for network protocols. */
    fun localRootPath(): String? {
        if (protocol != NetworkShareProtocol.LOCAL_STORAGE) return null
        val raw = basePath.trim()
        if (raw.isEmpty()) return null
        val trimmed = raw.trimEnd('/', '\\')
        return trimmed.ifEmpty { if (raw.startsWith("/")) "/" else trimmed }
    }

    /** Safe representation that never exposes the stored password. */
    override fun toString(): String =
        "NetworkShareConfig(id=$id, displayName=$displayName, protocol=$protocol, " +
            "host=$host, port=$port, shareName=$shareName, basePath=$basePath, " +
            "baseUrl=$baseUrl, username=$username, encrypted=$encrypted, readOnly=$readOnly)"

    private fun buildAuthority(hostValue: String, effectivePort: Int?, scheme: String): String {
        val cleanHost = hostValue.trim().removePrefix("[").removeSuffix("]")
        if (cleanHost.isEmpty()) return ""
        val needsBrackets = cleanHost.contains(':') && !cleanHost.startsWith("[")
        val hostText = if (needsBrackets) "[$cleanHost]" else cleanHost
        return if (effectivePort == null || effectivePort == defaultPortFor(scheme)) {
            hostText
        } else {
            "$hostText:$effectivePort"
        }
    }

    private fun defaultPortFor(scheme: String): Int? = when (scheme.lowercase(Locale.ROOT)) {
        "smb" -> 445
        "http" -> 80
        "https" -> 443
        else -> null
    }

    private fun looksLikeHttpUrl(value: String): Boolean {
        val lower = value.trim().lowercase(Locale.ROOT)
        return lower.startsWith("http://") || lower.startsWith("https://")
    }
}

private fun encodePathSegment(segment: String): String {
    if (segment.isEmpty()) return ""
    return URLEncoder.encode(segment, Charsets.UTF_8.name()).replace("+", "%20")
}

private fun encodePathSegments(path: String): String {
    val trimmed = path.trim().replace('\\', '/').trim('/')
    if (trimmed.isEmpty()) return ""
    return trimmed.split('/').filter { it.isNotEmpty() }.joinToString("/") { encodePathSegment(it) }
}

// ─────────────────────────────────────────────────────────────────────────────
// WebDAV PROPFIND parser
// ─────────────────────────────────────────────────────────────────────────────

/** One resource returned inside a WebDAV `multistatus` response. */
data class WebDavEntry(
    val href: String,
    val name: String,
    val isCollection: Boolean,
    val contentLength: Long? = null,
    val contentType: String? = null,
    val lastModifiedEpochMillis: Long? = null,
    val etag: String? = null,
) {
    val isDirectory: Boolean get() = isCollection

    val extension: String
        get() = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    val parentHref: String
        get() {
            val trimmed = href.trimEnd('/')
            val index = trimmed.lastIndexOf('/')
            return if (index <= 0) "/" else trimmed.substring(0, index)
        }

    fun toMediaFile(): MediaFile = MediaFile(
        name = name,
        path = href,
        sizeBytes = contentLength ?: 0L,
        lastModifiedEpochMillis = lastModifiedEpochMillis,
        isDirectory = isCollection,
    )
}

/**
 * Dependency-free WebDAV PROPFIND XML parser.
 *
 * Handles namespaced responses (`D:response`, `d:propstat`, default
 * namespaces), multiple propstat blocks, percent-encoded hrefs, RFC 1123
 * `getlastmodified` timestamps and collection detection. Malformed or blank
 * documents yield an empty list rather than crashing a browser refresh.
 */
object WebDavPropfindParser {

    fun parse(xml: String, baseUrl: String = ""): List<WebDavEntry> {
        if (xml.isBlank()) return emptyList()
        val document = runCatching { parseDocument(xml) }.getOrNull() ?: return emptyList()
        val responseNodes = document.getElementsByTagNameNS("*", "response")
        val responses: List<Node> = if (responseNodes.length > 0) {
            (0 until responseNodes.length).map { responseNodes.item(it) }
        } else {
            val fallback = document.getElementsByTagName("response")
            (0 until fallback.length).map { fallback.item(it) }
        }
        return responses.mapNotNull { node -> parseResponse(node, baseUrl) }
    }

    /** Parses only direct children of the collection described by [requestUrl]. */
    fun parseChildren(xml: String, requestUrl: String = ""): List<WebDavEntry> {
        val entries = parse(xml, requestUrl)
        val normalizedRequest = normalizeComparableHref(requestUrl)
        return entries.filterNot { entry ->
            if (normalizedRequest.isEmpty()) {
                false
            } else {
                normalizeComparableHref(entry.href) == normalizedRequest && entry.isCollection
            }
        }
    }

    private fun parseDocument(xml: String): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isValidating = false
        runCatching { factory.isExpandEntityReferences = false }
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        val builder = factory.newDocumentBuilder()
        return builder.parse(InputSource(StringReader(xml)))
    }

    private fun parseResponse(responseNode: Node, baseUrl: String): WebDavEntry? {
        val responseChildren = childElements(responseNode)
        val hrefElement = responseChildren.firstOrNull { localName(it) == "href" }
            ?: firstDescendant(responseNode, "href")
            ?: return null
        val rawHref = hrefElement.textContent?.trim().orEmpty()
        if (rawHref.isEmpty()) return null

        val propstats = responseChildren.filter { localName(it) == "propstat" }
        val propstatNodes = if (propstats.isNotEmpty()) {
            propstats
        } else {
            descendantElements(responseNode, "propstat")
        }
        val propNodes = propstatNodes
            .sortedByDescending { node -> if (isSuccessfulPropstat(node)) 1 else 0 }
            .mapNotNull { node -> childElements(node).firstOrNull { localName(it) == "prop" } }
        val prop = propNodes.firstOrNull() ?: firstDescendant(responseNode, "prop")

        val displayName = prop?.let { firstDescendant(it, "displayname")?.textContent?.trim() }.orEmpty()
        val contentLength = prop?.let { firstDescendant(it, "getcontentlength")?.textContent?.trim() }
            ?.toLongOrNull()
            ?.takeIf { it >= 0L }
        val contentType = prop?.let { firstDescendant(it, "getcontenttype")?.textContent?.trim() }
            ?.takeIf { it.isNotEmpty() }
        val lastModified = prop?.let { firstDescendant(it, "getlastmodified")?.textContent?.trim() }
            ?.takeIf { it.isNotEmpty() }
            ?.let { parseHttpDate(it) }
        val etag = prop?.let { firstDescendant(it, "getetag")?.textContent?.trim() }
            ?.takeIf { it.isNotEmpty() }
        val resourceType = prop?.let { firstDescendant(it, "resourcetype") }
        val isCollection = resourceType != null && childElements(resourceType).any {
            localName(it).equals("collection", ignoreCase = true)
        }

        val resolvedHref = resolveHref(rawHref, baseUrl)
        val decodedPath = percentDecode(rawHref.substringBefore('?').substringBefore('#'))
        val pathName = decodedPath.trimEnd('/').substringAfterLast('/')
        val name = displayName.ifEmpty {
            pathName.ifEmpty { if (isCollection) "/" else rawHref }
        }

        return WebDavEntry(
            href = resolvedHref,
            name = name,
            isCollection = isCollection,
            contentLength = if (isCollection) null else contentLength,
            contentType = contentType,
            lastModifiedEpochMillis = lastModified,
            etag = etag,
        )
    }

    private fun isSuccessfulPropstat(propstat: Node): Boolean {
        val status = childElements(propstat).firstOrNull { localName(it) == "status" }
            ?.textContent
            ?.trim()
            .orEmpty()
        return status.contains(" 200") || status.endsWith("200 OK")
    }

    private fun resolveHref(href: String, baseUrl: String): String {
        if (baseUrl.isBlank()) return href
        val normalizedBase = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        return runCatching {
            val resolved = URI(normalizedBase).resolve(href).toString()
            if (resolved.isNotEmpty()) resolved else href
        }.getOrElse { href }
    }

    private fun normalizeComparableHref(href: String): String {
        if (href.isBlank()) return ""
        val withoutQuery = href.substringBefore('?').substringBefore('#')
        val decoded = percentDecode(withoutQuery).trimEnd('/')
        return runCatching {
            val uri = URI(withoutQuery)
            val path = uri.path?.trimEnd('/').orEmpty()
            val host = uri.host
            if (host != null) "${uri.scheme?.lowercase(Locale.ROOT)}://${host.lowercase(Locale.ROOT)}${uri.port.takeIf { it > 0 }?.let { ":$it" }.orEmpty()}$path" else decoded
        }.getOrDefault(decoded)
    }

    private fun parseHttpDate(value: String): Long? {
        return try {
            OffsetDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            runCatching {
                java.time.ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant()
                    .toEpochMilli()
            }.getOrNull()
        }
    }

    private fun localName(node: Node): String {
        val local = node.localName
        if (!local.isNullOrEmpty()) return local
        val name = node.nodeName ?: ""
        return name.substringAfterLast(':')
    }

    private fun childElements(node: Node): List<Element> {
        val children = node.childNodes
        val result = ArrayList<Element>(children.length)
        for (index in 0 until children.length) {
            val child = children.item(index)
            if (child is Element) result += child
        }
        return result
    }

    private fun firstDescendant(node: Node, wantedLocalName: String): Element? {
        val descendants = node.getChildNodes()
        for (index in 0 until descendants.length) {
            val child = descendants.item(index)
            if (child is Element) {
                if (localName(child).equals(wantedLocalName, ignoreCase = true)) return child
                val nested = firstDescendant(child, wantedLocalName)
                if (nested != null) return nested
            }
        }
        return null
    }

    private fun descendantElements(node: Node, wantedLocalName: String): List<Element> {
        val result = mutableListOf<Element>()
        fun walk(current: Node) {
            val children = current.childNodes
            for (index in 0 until children.length) {
                val child = children.item(index)
                if (child is Element) {
                    if (localName(child).equals(wantedLocalName, ignoreCase = true)) result += child
                    walk(child)
                }
            }
        }
        walk(node)
        return result
    }

    private fun percentDecode(input: String): String {
        if ('%' !in input) return input
        val bytes = ArrayList<Byte>(input.length)
        var index = 0
        while (index < input.length) {
            val char = input[index]
            if (char == '%' && index + 2 < input.length) {
                val hex = input.substring(index + 1, index + 3)
                val decoded = hex.toIntOrNull(16)
                if (decoded != null) {
                    bytes += decoded.toByte()
                    index += 3
                    continue
                }
            }
            val encoded = char.toString().toByteArray(Charsets.UTF_8)
            bytes.addAll(encoded.toList())
            index++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Media inventory + subtitle sidecar matcher
// ─────────────────────────────────────────────────────────────────────────────

enum class MediaFileKind { DIRECTORY, VIDEO, AUDIO, SUBTITLE, OTHER }

enum class SubtitleFormat { SRT, VTT, ASS, SSA, UNKNOWN }

enum class SubtitleMatchType { EXACT, LANGUAGE_VARIANT, FLAG_VARIANT }

data class MediaFile(
    val name: String,
    val path: String = name,
    val sizeBytes: Long = 0L,
    val lastModifiedEpochMillis: Long? = null,
    val isDirectory: Boolean = false,
) {
    val extension: String
        get() = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    val baseName: String
        get() = if ('.' in name) name.substringBeforeLast('.') else name

    val kind: MediaFileKind
        get() = when {
            isDirectory -> MediaFileKind.DIRECTORY
            extension in VIDEO_EXTENSIONS -> MediaFileKind.VIDEO
            extension in AUDIO_EXTENSIONS -> MediaFileKind.AUDIO
            extension in SUBTITLE_EXTENSIONS -> MediaFileKind.SUBTITLE
            else -> MediaFileKind.OTHER
        }

    val isVideo: Boolean get() = kind == MediaFileKind.VIDEO
    val isAudio: Boolean get() = kind == MediaFileKind.AUDIO
    val isSubtitle: Boolean get() = kind == MediaFileKind.SUBTITLE

    companion object {
        val VIDEO_EXTENSIONS: Set<String> = setOf("mkv", "mp4", "m4v", "mov", "webm", "avi", "ts", "m2ts", "mts", "wmv", "flv", "ogv")
        val AUDIO_EXTENSIONS: Set<String> = setOf("mp3", "flac", "opus", "ogg", "m4a", "aac", "wav", "mka", "alac", "wma", "dsf")
        val SUBTITLE_EXTENSIONS: Set<String> = setOf("srt", "vtt", "ass", "ssa", "sub", "idx")
    }
}

data class SubtitleSidecar(
    val file: MediaFile,
    val format: SubtitleFormat,
    val languageTag: String? = null,
    val isForced: Boolean = false,
    val isDefault: Boolean = false,
    val isHearingImpaired: Boolean = false,
    val matchType: SubtitleMatchType = SubtitleMatchType.EXACT,
) {
    val isEnglish: Boolean get() = languageTag == "en"
}

data class MediaBundle(
    val video: MediaFile,
    val subtitles: List<SubtitleSidecar> = emptyList(),
    val externalAudioTracks: List<MediaFile> = emptyList(),
) {
    val hasSubtitles: Boolean get() = subtitles.isNotEmpty()

    /** Deterministic best subtitle: default flag, then exact match, then English, then filename. */
    val preferredSubtitle: SubtitleSidecar?
        get() = subtitles.sortedWith(
            compareByDescending<SubtitleSidecar> { it.isDefault }
                .thenByDescending { it.matchType == SubtitleMatchType.EXACT }
                .thenByDescending { it.isEnglish }
                .thenBy { it.file.name.lowercase(Locale.ROOT) },
        ).firstOrNull()

    fun subtitlesForLanguage(languageTag: String): List<SubtitleSidecar> {
        val wanted = languageTag.trim().lowercase(Locale.ROOT)
        return subtitles.filter { it.languageTag == wanted }
    }
}

data class MediaLibraryIndex(
    val bundles: List<MediaBundle> = emptyList(),
    val audioFiles: List<MediaFile> = emptyList(),
    val unmatchedSubtitles: List<MediaFile> = emptyList(),
    val otherFiles: List<MediaFile> = emptyList(),
) {
    val videos: List<MediaFile> get() = bundles.map { it.video }
    val totalVideoCount: Int get() = bundles.size
    val totalSubtitleCount: Int get() = bundles.sumOf { it.subtitles.size } + unmatchedSubtitles.size
}

/**
 * Pairs video containers (`.mkv`, `.mp4`, …) with sidecar subtitles
 * (`.srt`, `.vtt`, `.ass`, `.ssa`) using stem matching, language tags and
 * forced/default/SDH flags. Also links external audio tracks sharing a video
 * stem (for example `Movie.mka` next to `Movie.mkv`).
 */
object MediaSidecarMatcher {

    private val FLAG_TOKENS = setOf("forced", "default", "sdh", "cc", "hi", "hearingimpaired", "foreign", "commentary", "signs", "songs")
    private val LANGUAGE_ALIASES: Map<String, String> = mapOf(
        "eng" to "en", "english" to "en",
        "jpn" to "ja", "japanese" to "ja",
        "spa" to "es", "spanish" to "es",
        "fre" to "fr", "fra" to "fr", "french" to "fr",
        "ger" to "de", "deu" to "de", "german" to "de",
        "ita" to "it", "italian" to "it",
        "por" to "pt", "portuguese" to "pt",
        "rus" to "ru", "russian" to "ru",
        "ara" to "ar", "arabic" to "ar",
        "hin" to "hi", "hindi" to "hi",
        "kor" to "ko", "korean" to "ko",
        "chi" to "zh", "zho" to "zh", "chinese" to "zh",
        "tam" to "ta", "tamil" to "ta",
        "tel" to "te", "telugu" to "te",
        "tha" to "th", "thai" to "th",
        "vie" to "vi", "vietnamese" to "vi",
        "tur" to "tr", "turkish" to "tr",
        "pol" to "pl", "polish" to "pl",
        "dut" to "nl", "nld" to "nl", "dutch" to "nl",
        "swe" to "sv", "swedish" to "sv",
        "nor" to "no", "norwegian" to "no",
        "dan" to "da", "danish" to "da",
        "fin" to "fi", "finnish" to "fi",
        "heb" to "he", "hebrew" to "he",
        "ind" to "id", "indonesian" to "id",
        "ukr" to "uk", "ukrainian" to "uk",
        "ces" to "cs", "cze" to "cs", "czech" to "cs",
        "ell" to "el", "gre" to "el", "greek" to "el",
    )

    fun index(files: List<MediaFile>): MediaLibraryIndex {
        val usable = files.filterNot { it.isDirectory }
        return MediaLibraryIndex(
            bundles = match(usable),
            audioFiles = usable.filter { it.kind == MediaFileKind.AUDIO }
                .filter { audio -> usable.none { it.isVideo && sameOrVariantStem(audioStem = audio.baseName, videoStem = it.baseName).matched } }
                .sortedWith(compareBy { it.name.lowercase(Locale.ROOT) }),
            unmatchedSubtitles = emptyList(),
            otherFiles = usable.filter { it.kind == MediaFileKind.OTHER }
                .sortedWith(compareBy { it.name.lowercase(Locale.ROOT) }),
        ).let { base ->
            val matchedSubtitlePaths = base.bundles.flatMap { bundle -> bundle.subtitles.map { it.file.path } }.toSet()
            val unmatched = usable.filter { it.kind == MediaFileKind.SUBTITLE && it.path !in matchedSubtitlePaths }
                .sortedWith(compareBy { it.name.lowercase(Locale.ROOT) })
            base.copy(unmatchedSubtitles = unmatched)
        }
    }

    fun match(files: List<MediaFile>): List<MediaBundle> {
        val videos = files.filter { it.kind == MediaFileKind.VIDEO }
            .sortedWith(compareBy { it.name.lowercase(Locale.ROOT) })
        if (videos.isEmpty()) return emptyList()

        val subtitles = files.filter { it.kind == MediaFileKind.SUBTITLE }
        val audioFiles = files.filter { it.kind == MediaFileKind.AUDIO }

        return videos.map { video ->
            val videoStem = video.baseName.lowercase(Locale.ROOT)
            val matchedSubtitles = subtitles.mapNotNull { subtitle ->
                matchSubtitle(videoStem = videoStem, subtitle = subtitle, allVideos = videos)
            }.sortedWith(compareBy<SubtitleSidecar> { it.file.name.lowercase(Locale.ROOT) })
            val audioSidecars = audioFiles.filter { audio ->
                val audioStem = audio.baseName.lowercase(Locale.ROOT)
                audioStem == videoStem || audioStem.startsWith("$videoStem.")
            }.sortedWith(compareBy { it.name.lowercase(Locale.ROOT) })
            MediaBundle(video = video, subtitles = matchedSubtitles, externalAudioTracks = audioSidecars)
        }
    }

    fun subtitlesFor(video: MediaFile, files: List<MediaFile>): List<SubtitleSidecar> {
        if (!video.isVideo) return emptyList()
        val videos = files.filter { it.kind == MediaFileKind.VIDEO }
        val videoStem = video.baseName.lowercase(Locale.ROOT)
        return files.filter { it.kind == MediaFileKind.SUBTITLE }
            .mapNotNull { subtitle -> matchSubtitle(videoStem, subtitle, videos) }
            .sortedWith(compareBy { it.file.name.lowercase(Locale.ROOT) })
    }

    private fun matchSubtitle(
        videoStem: String,
        subtitle: MediaFile,
        allVideos: List<MediaFile>,
    ): SubtitleSidecar? {
        val subStem = subtitle.baseName.lowercase(Locale.ROOT)
        if (subStem.equals(videoStem, ignoreCase = true)) {
            return SubtitleSidecar(
                file = subtitle,
                format = formatFor(subtitle.extension),
                matchType = SubtitleMatchType.EXACT,
            )
        }
        val prefix = "$videoStem."
        if (!subStem.startsWith(prefix)) return null
        val suffix = subStem.removePrefix(prefix)
        if (suffix.isEmpty()) return null
        val tokens = suffix.split('.').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null

        // If a longer video stem exists that matches this subtitle exactly, defer to it.
        val betterMatch = allVideos.any { other ->
            val otherStem = other.baseName.lowercase(Locale.ROOT)
            otherStem.length > videoStem.length && (
                subStem == otherStem || subStem.startsWith("$otherStem.")
                ) && otherStem.startsWith(prefix)
        }
        if (betterMatch) return null

        var language: String? = null
        var forced = false
        var defaultFlag = false
        var hearingImpaired = false
        var flagCount = 0
        for (token in tokens) {
            when {
                token == "forced" -> {
                    forced = true
                    flagCount++
                }
                token == "default" -> {
                    defaultFlag = true
                    flagCount++
                }
                token == "sdh" || token == "cc" || token == "hearingimpaired" -> {
                    hearingImpaired = true
                    flagCount++
                }
                token == "hi" && language != null -> {
                    hearingImpaired = true
                    flagCount++
                }
                token == "hi" -> {
                    language = "hi"
                }
                token in FLAG_TOKENS -> {
                    flagCount++
                }
                else -> {
                    val normalized = normalizeLanguage(token)
                    if (normalized != null && language == null) {
                        language = normalized
                    } else {
                        return null
                    }
                }
            }
        }
        if (flagCount == 0 && language == null) return null

        val matchType = if (flagsOnly(forced = forced, defaultFlag = defaultFlag, hearingImpaired = hearingImpaired, tokenCount = tokens.size)) {
            SubtitleMatchType.FLAG_VARIANT
        } else if (language != null) {
            SubtitleMatchType.LANGUAGE_VARIANT
        } else {
            SubtitleMatchType.FLAG_VARIANT
        }
        return SubtitleSidecar(
            file = subtitle,
            format = formatFor(subtitle.extension),
            languageTag = language,
            isForced = forced,
            isDefault = defaultFlag,
            isHearingImpaired = hearingImpaired,
            matchType = matchType,
        )
    }

    private fun flagsOnly(forced: Boolean, defaultFlag: Boolean, hearingImpaired: Boolean, tokenCount: Int): Boolean =
        tokenCount == 1 && (forced || defaultFlag || hearingImpaired)

    private fun normalizeLanguage(token: String): String? {
        val lower = token.lowercase(Locale.ROOT)
        LANGUAGE_ALIASES[lower]?.let { return it }
        if (lower.length in 2..3 && lower.all { it in 'a'..'z' }) return lower
        return null
    }

    private fun formatFor(extension: String): SubtitleFormat = when (extension.lowercase(Locale.ROOT)) {
        "srt" -> SubtitleFormat.SRT
        "vtt" -> SubtitleFormat.VTT
        "ass" -> SubtitleFormat.ASS
        "ssa" -> SubtitleFormat.SSA
        else -> SubtitleFormat.UNKNOWN
    }

    private fun audioStemMatch(audioStem: String, videoStem: String): Boolean =
        audioStem.equals(videoStem, ignoreCase = true) || audioStem.lowercase(Locale.ROOT).startsWith("${videoStem.lowercase(Locale.ROOT)}.")

    private data class StemMatch(val matched: Boolean)

    private fun sameOrVariantStem(audioStem: String, videoStem: String): StemMatch =
        StemMatch(audioStemMatch(audioStem, videoStem))
}

// ─────────────────────────────────────────────────────────────────────────────
// Snapdragon Reality Elite hardware codec capability scorer
// ─────────────────────────────────────────────────────────────────────────────

enum class VideoCodec(val label: String) {
    AV1("AV1"),
    HEVC("HEVC"),
    VP9("VP9"),
    H264("H.264"),
    UNKNOWN("Unknown"),
}

enum class AudioCodec(val label: String) {
    OPUS("Opus"),
    AAC("AAC"),
    EAC3("Dolby Digital Plus (E-AC-3)"),
    AC3("Dolby Digital (AC-3)"),
    DOLBY_TRUEHD("Dolby TrueHD / Atmos"),
    FLAC("FLAC"),
    VORBIS("Vorbis"),
    MP3("MP3"),
    UNKNOWN("Unknown"),
}

enum class ColorProfile { SDR, HDR10, HDR10_PLUS, HLG, DOLBY_VISION }

enum class PlaybackSupport { HARDWARE, HARDWARE_LIMITED, SOFTWARE_FALLBACK, UNSUPPORTED }

data class VideoStreamInfo(
    val codec: VideoCodec,
    val profile: String = "",
    val width: Int = 1920,
    val height: Int = 1080,
    val frameRate: Double = 30.0,
    val bitDepth: Int = 8,
    val bitrateKbps: Int = 0,
    val colorProfile: ColorProfile = ColorProfile.SDR,
)

data class AudioStreamInfo(
    val codec: AudioCodec,
    val channels: Int = 2,
    val sampleRateHz: Int = 48_000,
    val bitrateKbps: Int = 0,
    val objectAudio: Boolean = false,
    val isDefault: Boolean = true,
)

data class MediaProbe(
    val video: VideoStreamInfo? = null,
    val audioTracks: List<AudioStreamInfo> = emptyList(),
    val container: String = "matroska",
    val durationMs: Long = 0L,
) {
    val hasVideo: Boolean get() = video != null
    val hasAudio: Boolean get() = audioTracks.isNotEmpty()
}

data class CodecScore(
    val codecLabel: String,
    val score: Int,
    val support: PlaybackSupport,
    val hardwareAccelerated: Boolean,
    val notes: List<String> = emptyList(),
)

data class CodecCapabilityReport(
    val videoScore: CodecScore?,
    val audioScore: CodecScore?,
    val audioScores: List<CodecScore>,
    val overallScore: Int,
    val support: PlaybackSupport,
    val hardwareDecode: Boolean,
    val recommendedRefreshHz: Int,
    val notes: List<String> = emptyList(),
)

data class VideoCodecCapability(
    val codec: VideoCodec,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxFrameRate: Double,
    val maxBitDepth: Int,
    val maxBitrateKbps: Int,
    val hardwareDecode: Boolean,
    val supportedProfiles: Set<String>,
    val supportedColorProfiles: Set<ColorProfile>,
    val baselineScore: Int,
)

data class AudioCodecCapability(
    val codec: AudioCodec,
    val maxChannels: Int,
    val maxSampleRateHz: Int,
    val maxBitrateKbps: Int,
    val hardwareDecode: Boolean,
    val supportsObjectAudio: Boolean,
    val baselineScore: Int,
)

/**
 * Scores a media probe against the XREAL Aura Snapdragon Reality Elite decode
 * pipeline: AV1, HEVC Main10 (including Dolby Vision), VP9, H.264 and the
 * Dolby / AC-3 / Opus audio offload paths.
 */
object SnapdragonRealityEliteCodecScorer {

    val PANEL_REFRESH_RATES_HZ: List<Int> = listOf(72, 90, 120)

    val VIDEO_CAPABILITIES: Map<VideoCodec, VideoCodecCapability> = mapOf(
        VideoCodec.AV1 to VideoCodecCapability(
            codec = VideoCodec.AV1,
            maxWidth = 7680,
            maxHeight = 4320,
            maxFrameRate = 60.0,
            maxBitDepth = 10,
            maxBitrateKbps = 120_000,
            hardwareDecode = true,
            supportedProfiles = setOf("main", "main10", "main 10"),
            supportedColorProfiles = setOf(ColorProfile.SDR, ColorProfile.HDR10, ColorProfile.HDR10_PLUS, ColorProfile.HLG),
            baselineScore = 100,
        ),
        VideoCodec.HEVC to VideoCodecCapability(
            codec = VideoCodec.HEVC,
            maxWidth = 7680,
            maxHeight = 4320,
            maxFrameRate = 60.0,
            maxBitDepth = 10,
            maxBitrateKbps = 120_000,
            hardwareDecode = true,
            supportedProfiles = setOf("main", "main10", "main 10", "main10 hdr", "main10 hdr10", "dolby vision", "dv"),
            supportedColorProfiles = setOf(ColorProfile.SDR, ColorProfile.HDR10, ColorProfile.HDR10_PLUS, ColorProfile.HLG, ColorProfile.DOLBY_VISION),
            baselineScore = 95,
        ),
        VideoCodec.VP9 to VideoCodecCapability(
            codec = VideoCodec.VP9,
            maxWidth = 7680,
            maxHeight = 4320,
            maxFrameRate = 60.0,
            maxBitDepth = 10,
            maxBitrateKbps = 100_000,
            hardwareDecode = true,
            supportedProfiles = setOf("0", "profile0", "2", "profile2", "3", "profile3"),
            supportedColorProfiles = setOf(ColorProfile.SDR, ColorProfile.HDR10, ColorProfile.HLG),
            baselineScore = 88,
        ),
        VideoCodec.H264 to VideoCodecCapability(
            codec = VideoCodec.H264,
            maxWidth = 4096,
            maxHeight = 2160,
            maxFrameRate = 60.0,
            maxBitDepth = 8,
            maxBitrateKbps = 60_000,
            hardwareDecode = true,
            supportedProfiles = setOf("baseline", "main", "high", "constrained baseline"),
            supportedColorProfiles = setOf(ColorProfile.SDR),
            baselineScore = 76,
        ),
    )

    val AUDIO_CAPABILITIES: Map<AudioCodec, AudioCodecCapability> = mapOf(
        AudioCodec.OPUS to AudioCodecCapability(
            codec = AudioCodec.OPUS,
            maxChannels = 8,
            maxSampleRateHz = 48_000,
            maxBitrateKbps = 512,
            hardwareDecode = true,
            supportsObjectAudio = false,
            baselineScore = 98,
        ),
        AudioCodec.AAC to AudioCodecCapability(
            codec = AudioCodec.AAC,
            maxChannels = 8,
            maxSampleRateHz = 48_000,
            maxBitrateKbps = 320,
            hardwareDecode = true,
            supportsObjectAudio = false,
            baselineScore = 95,
        ),
        AudioCodec.EAC3 to AudioCodecCapability(
            codec = AudioCodec.EAC3,
            maxChannels = 8,
            maxSampleRateHz = 48_000,
            maxBitrateKbps = 768,
            hardwareDecode = true,
            supportsObjectAudio = true,
            baselineScore = 93,
        ),
        AudioCodec.AC3 to AudioCodecCapability(
            codec = AudioCodec.AC3,
            maxChannels = 6,
            maxSampleRateHz = 48_000,
            maxBitrateKbps = 640,
            hardwareDecode = true,
            supportsObjectAudio = false,
            baselineScore = 90,
        ),
        AudioCodec.FLAC to AudioCodecCapability(
            codec = AudioCodec.FLAC,
            maxChannels = 8,
            maxSampleRateHz = 192_000,
            maxBitrateKbps = 6_000,
            hardwareDecode = true,
            supportsObjectAudio = false,
            baselineScore = 88,
        ),
        AudioCodec.VORBIS to AudioCodecCapability(
            codec = AudioCodec.VORBIS,
            maxChannels = 8,
            maxSampleRateHz = 48_000,
            maxBitrateKbps = 512,
            hardwareDecode = true,
            supportsObjectAudio = false,
            baselineScore = 84,
        ),
        AudioCodec.MP3 to AudioCodecCapability(
            codec = AudioCodec.MP3,
            maxChannels = 2,
            maxSampleRateHz = 48_000,
            maxBitrateKbps = 320,
            hardwareDecode = true,
            supportsObjectAudio = false,
            baselineScore = 82,
        ),
        AudioCodec.DOLBY_TRUEHD to AudioCodecCapability(
            codec = AudioCodec.DOLBY_TRUEHD,
            maxChannels = 8,
            maxSampleRateHz = 192_000,
            maxBitrateKbps = 18_000,
            hardwareDecode = false,
            supportsObjectAudio = true,
            baselineScore = 68,
        ),
    )

    fun videoCapability(codec: VideoCodec): VideoCodecCapability? = VIDEO_CAPABILITIES[codec]

    fun audioCapability(codec: AudioCodec): AudioCodecCapability? = AUDIO_CAPABILITIES[codec]

    fun scoreVideo(stream: VideoStreamInfo): CodecScore {
        val capability = VIDEO_CAPABILITIES[stream.codec]
            ?: return CodecScore(
                codecLabel = stream.codec.label,
                score = 0,
                support = PlaybackSupport.UNSUPPORTED,
                hardwareAccelerated = false,
                notes = listOf("Unknown video codec cannot be decoded"),
            )
        if (stream.width <= 0 || stream.height <= 0 || stream.frameRate <= 0.0 || stream.frameRate.isNaN()) {
            return CodecScore(
                codecLabel = capability.codec.label,
                score = 0,
                support = PlaybackSupport.UNSUPPORTED,
                hardwareAccelerated = false,
                notes = listOf("Invalid video stream dimensions or frame rate"),
            )
        }

        val notes = mutableListOf<String>()
        val longEdge = maxOf(stream.width, stream.height)
        val shortEdge = minOf(stream.width, stream.height)
        val capLongEdge = maxOf(capability.maxWidth, capability.maxHeight)
        val capShortEdge = minOf(capability.maxWidth, capability.maxHeight)

        var eligible = capability.hardwareDecode
        if (longEdge > capLongEdge || shortEdge > capShortEdge) {
            eligible = false
            notes += "Resolution ${stream.width}x${stream.height} exceeds ${capability.maxWidth}x${capability.maxHeight} hardware limit"
        }
        if (stream.frameRate > capability.maxFrameRate + 0.01) {
            eligible = false
            notes += "Frame rate ${formatFrameRate(stream.frameRate)} fps exceeds ${formatFrameRate(capability.maxFrameRate)} fps hardware limit"
        }
        if (stream.bitDepth > capability.maxBitDepth) {
            eligible = false
            notes += "${stream.bitDepth}-bit depth exceeds ${capability.maxBitDepth}-bit hardware limit"
        }

        val profile = stream.profile.trim().lowercase(Locale.ROOT)
        if (profile.isNotEmpty() && capability.supportedProfiles.isNotEmpty() && profile !in capability.supportedProfiles) {
            // Allow spacing/case variants (for example "Main 10" == "Main10").
            val normalizedProfile = profile.replace(" ", "")
            val knownProfile = capability.supportedProfiles.any {
                it.replace(" ", "") == normalizedProfile
            }
            if (!knownProfile) {
                eligible = false
                notes += "Profile '${stream.profile}' is not hardware supported for ${capability.codec.label}"
            }
        }
        if (stream.colorProfile !in capability.supportedColorProfiles) {
            eligible = false
            notes += "${stream.colorProfile} is not supported by ${capability.codec.label} hardware decode"
        }
        if (stream.bitrateKbps > 0 && stream.bitrateKbps > capability.maxBitrateKbps) {
            eligible = false
            notes += "Bitrate ${stream.bitrateKbps} kbps exceeds ${capability.maxBitrateKbps} kbps hardware budget"
        }

        val farBeyondHardware = longEdge >= capLongEdge * 2 ||
            shortEdge >= capShortEdge * 2 ||
            stream.frameRate > capability.maxFrameRate * 4.0 ||
            stream.bitDepth > 12
        if (farBeyondHardware) {
            return CodecScore(
                codecLabel = capability.codec.label,
                score = 0,
                support = PlaybackSupport.UNSUPPORTED,
                hardwareAccelerated = false,
                notes = notes + "Stream is far beyond software decode feasibility",
            )
        }

        if (eligible) {
            var score = capability.baselineScore
            val pixelCount = stream.width.toLong() * stream.height.toLong()
            val fourK = 3840L * 2160L
            val eightK = 7680L * 4320L
            when {
                pixelCount > fourK * 2 -> {
                    score -= 8
                    notes += "8K decode uses peak decoder throughput"
                }
                pixelCount > 1920L * 1080L -> {
                    score -= 2
                    notes += "4K decode within hardware envelope"
                }
            }
            when (stream.colorProfile) {
                ColorProfile.HDR10 -> {
                    score -= 2
                    notes += "HDR10 static metadata passthrough"
                }
                ColorProfile.HDR10_PLUS -> {
                    score -= 4
                    notes += "HDR10+ dynamic metadata fallback to HDR10"
                }
                ColorProfile.HLG -> {
                    score -= 1
                    notes += "HLG supported"
                }
                ColorProfile.DOLBY_VISION -> {
                    score -= 4
                    notes += "Dolby Vision supported on HEVC hardware path"
                }
                ColorProfile.SDR -> Unit
            }
            if (stream.bitDepth > 8) notes += "${stream.bitDepth}-bit Main10 hardware path"
            if (stream.frameRate > 60.0) notes += "High frame rate stream"
            val finalScore = score.coerceIn(1, 100)
            return CodecScore(
                codecLabel = capability.codec.label,
                score = finalScore,
                support = PlaybackSupport.HARDWARE,
                hardwareAccelerated = true,
                notes = notes,
            )
        }

        val softwareScore = (capability.baselineScore * 0.35).roundToInt().coerceAtLeast(1)
        notes += "No hardware decode path; software fallback will increase thermals and latency"
        return CodecScore(
            codecLabel = capability.codec.label,
            score = softwareScore,
            support = PlaybackSupport.SOFTWARE_FALLBACK,
            hardwareAccelerated = false,
            notes = notes,
        )
    }

    fun scoreAudio(stream: AudioStreamInfo): CodecScore {
        val capability = AUDIO_CAPABILITIES[stream.codec]
            ?: return CodecScore(
                codecLabel = stream.codec.label,
                score = 0,
                support = PlaybackSupport.UNSUPPORTED,
                hardwareAccelerated = false,
                notes = listOf("Unknown audio codec"),
            )
        if (stream.channels <= 0 || stream.sampleRateHz <= 0 || stream.bitrateKbps < 0) {
            return CodecScore(
                codecLabel = capability.codec.label,
                score = 0,
                support = PlaybackSupport.UNSUPPORTED,
                hardwareAccelerated = false,
                notes = listOf("Invalid audio stream parameters"),
            )
        }

        val notes = mutableListOf<String>()
        var withinBounds = true
        if (stream.channels > capability.maxChannels) {
            withinBounds = false
            notes += "${stream.channels} channels exceed ${capability.maxChannels}-channel limit"
        }
        if (stream.sampleRateHz > capability.maxSampleRateHz) {
            withinBounds = false
            notes += "${stream.sampleRateHz} Hz exceeds ${capability.maxSampleRateHz} Hz limit"
        }
        if (stream.bitrateKbps > capability.maxBitrateKbps) {
            withinBounds = false
            notes += "Bitrate ${stream.bitrateKbps} kbps exceeds ${capability.maxBitrateKbps} kbps limit"
        }
        if (stream.objectAudio && !capability.supportsObjectAudio) {
            notes += "Object audio metadata not supported; downmixing to channel bed"
        }

        if (!withinBounds) {
            val fallbackScore = (capability.baselineScore * 0.45).roundToInt().coerceAtLeast(1)
            return CodecScore(
                codecLabel = capability.codec.label,
                score = fallbackScore,
                support = PlaybackSupport.SOFTWARE_FALLBACK,
                hardwareAccelerated = false,
                notes = notes + "Audio will be decoded in software",
            )
        }

        var score = capability.baselineScore
        if (stream.channels > 6) {
            score -= 2
            notes += "${stream.channels}-channel spatial bed"
        } else if (stream.channels > 2) {
            notes += "Surround ${stream.channels}.1 bed"
        }
        if (stream.codec == AudioCodec.EAC3 && stream.objectAudio) {
            notes += "Dolby Atmos object audio via E-AC-3 JOC supported"
        }
        if (stream.codec == AudioCodec.DOLBY_TRUEHD) {
            notes += "TrueHD requires software/passthrough decode path"
        }
        val finalScore = score.coerceIn(1, 100)
        return if (capability.hardwareDecode) {
            CodecScore(
                codecLabel = capability.codec.label,
                score = finalScore,
                support = PlaybackSupport.HARDWARE,
                hardwareAccelerated = true,
                notes = notes,
            )
        } else {
            CodecScore(
                codecLabel = capability.codec.label,
                score = finalScore,
                support = PlaybackSupport.HARDWARE_LIMITED,
                hardwareAccelerated = false,
                notes = notes,
            )
        }
    }

    fun score(probe: MediaProbe): CodecCapabilityReport {
        val videoScore = probe.video?.let { scoreVideo(it) }
        val audioScores = probe.audioTracks.map { scoreAudio(it) }
        val bestAudio = audioScores.maxWithOrNull(
            compareBy<CodecScore> { audioPriority(it.support) }
                .thenBy { it.score },
        )
        val support = when {
            videoScore == null -> bestAudio?.support ?: PlaybackSupport.UNSUPPORTED
            videoScore.support == PlaybackSupport.UNSUPPORTED -> PlaybackSupport.UNSUPPORTED
            videoScore.support == PlaybackSupport.SOFTWARE_FALLBACK -> PlaybackSupport.SOFTWARE_FALLBACK
            videoScore.support == PlaybackSupport.HARDWARE_LIMITED -> PlaybackSupport.HARDWARE_LIMITED
            bestAudio == null -> PlaybackSupport.HARDWARE
            bestAudio.support == PlaybackSupport.UNSUPPORTED -> PlaybackSupport.HARDWARE_LIMITED
            bestAudio.support == PlaybackSupport.SOFTWARE_FALLBACK -> PlaybackSupport.SOFTWARE_FALLBACK
            bestAudio.support == PlaybackSupport.HARDWARE_LIMITED -> PlaybackSupport.HARDWARE_LIMITED
            else -> PlaybackSupport.HARDWARE
        }
        val overallScore = if (support == PlaybackSupport.UNSUPPORTED) {
            0
        } else {
            when {
                videoScore != null && bestAudio != null -> (videoScore.score * 0.75 + bestAudio.score * 0.25).roundToInt()
                videoScore != null -> videoScore.score
                bestAudio != null -> bestAudio.score
                else -> 0
            }.coerceIn(0, 100)
        }
        val hardwareDecode = support == PlaybackSupport.HARDWARE &&
            (videoScore == null || videoScore.hardwareAccelerated) &&
            (bestAudio == null || bestAudio.hardwareAccelerated)
        val notes = buildList {
            videoScore?.notes?.let { addAll(it) }
            bestAudio?.notes?.let { addAll(it) }
            if (probe.video == null && probe.audioTracks.isEmpty()) add("No decodable streams in media probe")
        }
        val recommendedRefreshHz = recommendedRefreshHzFor(probe.video?.frameRate)
        return CodecCapabilityReport(
            videoScore = videoScore,
            audioScore = bestAudio,
            audioScores = audioScores,
            overallScore = overallScore,
            support = support,
            hardwareDecode = hardwareDecode,
            recommendedRefreshHz = recommendedRefreshHz,
            notes = notes,
        )
    }

    /** Picks the best stream from several candidates using [score] and support priority. */
    fun bestVideoStream(streams: List<VideoStreamInfo>): VideoStreamInfo? = streams.maxByOrNull { stream ->
        val scored = scoreVideo(stream)
        audioPriority(scored.support) * 10_000 + scored.score * 100 + stream.width.toLong() * stream.height
    }

    /**
     * Picks the panel refresh mode (72 / 90 / 120 Hz) that gives an integer
     * cadence for common film (24 fps), live (30 fps) and high-frame (60/120 fps) content.
     */
    fun recommendedRefreshHzFor(frameRate: Double?): Int = when {
        frameRate == null || frameRate.isNaN() || frameRate <= 0.0 -> 72
        frameRate <= 24.5 -> 72
        frameRate <= 30.5 -> 90
        else -> 120
    }

    private fun audioPriority(support: PlaybackSupport): Int = when (support) {
        PlaybackSupport.HARDWARE -> 4
        PlaybackSupport.HARDWARE_LIMITED -> 3
        PlaybackSupport.SOFTWARE_FALLBACK -> 2
        PlaybackSupport.UNSUPPORTED -> 1
    }

    private fun formatFrameRate(value: Double): String =
        if (abs(value - value.roundToInt()) < 0.01) value.roundToInt().toString() else String.format(Locale.US, "%.2f", value)
}

// ─────────────────────────────────────────────────────────────────────────────
// HTTP byte-range prefetch planner
// ─────────────────────────────────────────────────────────────────────────────

data class HttpByteRange(
    val startInclusive: Long,
    val endInclusive: Long,
) {
    init {
        require(startInclusive >= 0L) { "startInclusive must be >= 0" }
        require(endInclusive >= startInclusive) { "endInclusive must be >= startInclusive" }
    }

    val length: Long get() = endInclusive - startInclusive + 1L

    fun headerValue(): String = "bytes=$startInclusive-$endInclusive"

    fun contentRangeHeader(totalSize: Long): String = "bytes $startInclusive-$endInclusive/$totalSize"
}

data class PrefetchConfig(
    val chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
    val readAheadChunks: Int = DEFAULT_READ_AHEAD_CHUNKS,
    val maxPrefetchBytes: Long = DEFAULT_MAX_PREFETCH_BYTES,
) {
    init {
        require(chunkSizeBytes > 0) { "chunkSizeBytes must be > 0" }
        require(readAheadChunks > 0) { "readAheadChunks must be > 0" }
        require(maxPrefetchBytes > 0L) { "maxPrefetchBytes must be > 0" }
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE_BYTES: Int = 1_048_576
        const val DEFAULT_READ_AHEAD_CHUNKS: Int = 4
        const val DEFAULT_MAX_PREFETCH_BYTES: Long = 16L * 1024L * 1024L
    }
}

data class PrefetchPlan(
    val ranges: List<HttpByteRange>,
    val fileSizeBytes: Long,
    val startOffsetBytes: Long,
) {
    val totalBytesToFetch: Long get() = ranges.sumOf { it.length }

    val isEmpty: Boolean get() = ranges.isEmpty()

    fun rangeHeaders(): List<Map<String, String>> = ranges.map { mapOf("Range" to it.headerValue()) }
}

data class ContentRangeInfo(
    val startInclusive: Long,
    val endInclusive: Long,
    val totalSize: Long?,
) {
    val length: Long get() = endInclusive - startInclusive + 1L
    val isPartial: Boolean get() = totalSize != null && endInclusive < totalSize - 1L
}

/**
 * Plans sequential HTTP `Range` requests for streaming a remote/local-network
 * media file with instant seek resume. All ranges are inclusive and never
 * exceed the known file size.
 */
object HttpByteRangePrefetchPlanner {

    private val CONTENT_RANGE_REGEX = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

    fun timeToByteOffset(positionMs: Long, durationMs: Long, fileSizeBytes: Long): Long {
        if (fileSizeBytes <= 0L || durationMs <= 0L || positionMs <= 0L) return 0L
        val clamped = positionMs.coerceAtMost(durationMs)
        val offset = ((clamped.toDouble() / durationMs.toDouble()) * fileSizeBytes.toDouble()).toLong()
        return offset.coerceIn(0L, fileSizeBytes)
    }

    fun byteOffsetToTimeMs(offsetBytes: Long, fileSizeBytes: Long, durationMs: Long): Long {
        if (fileSizeBytes <= 0L || durationMs <= 0L || offsetBytes <= 0L) return 0L
        val clamped = offsetBytes.coerceAtMost(fileSizeBytes)
        return ((clamped.toDouble() / fileSizeBytes.toDouble()) * durationMs.toDouble()).toLong()
            .coerceIn(0L, durationMs)
    }

    fun planAtTime(
        fileSizeBytes: Long,
        positionMs: Long,
        durationMs: Long,
        config: PrefetchConfig = PrefetchConfig(),
    ): PrefetchPlan {
        if (fileSizeBytes <= 0L) {
            return PrefetchPlan(ranges = emptyList(), fileSizeBytes = 0L, startOffsetBytes = 0L)
        }
        val offset = timeToByteOffset(positionMs, durationMs, fileSizeBytes)
        return planFromOffset(offset, fileSizeBytes, config)
    }

    fun planFromOffset(
        startOffsetBytes: Long,
        fileSizeBytes: Long,
        config: PrefetchConfig = PrefetchConfig(),
    ): PrefetchPlan {
        if (fileSizeBytes <= 0L) {
            return PrefetchPlan(ranges = emptyList(), fileSizeBytes = 0L, startOffsetBytes = 0L)
        }
        if (startOffsetBytes >= fileSizeBytes) {
            return PrefetchPlan(ranges = emptyList(), fileSizeBytes = fileSizeBytes, startOffsetBytes = fileSizeBytes)
        }
        val start = startOffsetBytes.coerceAtLeast(0L)
        val maxRequestedByChunks = config.chunkSizeBytes.toLong() * config.readAheadChunks.toLong()
        val desired = minOf(maxRequestedByChunks, config.maxPrefetchBytes, fileSizeBytes - start)
        if (desired <= 0L) {
            return PrefetchPlan(ranges = emptyList(), fileSizeBytes = fileSizeBytes, startOffsetBytes = start)
        }
        val ranges = mutableListOf<HttpByteRange>()
        var cursor = start
        var remaining = desired
        while (remaining > 0L) {
            val length = minOf(config.chunkSizeBytes.toLong(), remaining)
            ranges += HttpByteRange(startInclusive = cursor, endInclusive = cursor + length - 1L)
            cursor += length
            remaining -= length
        }
        return PrefetchPlan(ranges = ranges, fileSizeBytes = fileSizeBytes, startOffsetBytes = start)
    }

    /** Parses a `Content-Range: bytes start-end/total` header, including unknown total length. */
    fun parseContentRange(header: String?): ContentRangeInfo? {
        if (header.isNullOrBlank()) return null
        val match = CONTENT_RANGE_REGEX.find(header.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        if (start < 0L || end < start) return null
        val total = match.groupValues[3].let { raw ->
            if (raw == "*") null else raw.toLongOrNull() ?: return null
        }
        if (total != null && end >= total) return null
        return ContentRangeInfo(startInclusive = start, endInclusive = end, totalSize = total)
    }

    /** Coalesces adjacent/overlapping ranges for HTTP/2 connection reuse. */
    fun mergeRanges(ranges: List<HttpByteRange>, gapToleranceBytes: Long = 0L): List<HttpByteRange> {
        if (ranges.isEmpty()) return emptyList()
        val sorted = ranges.sortedBy { it.startInclusive }
        val merged = mutableListOf<HttpByteRange>()
        var currentStart = sorted.first().startInclusive
        var currentEnd = sorted.first().endInclusive
        for (range in sorted.drop(1)) {
            val gap = range.startInclusive - currentEnd - 1L
            if (gap <= gapToleranceBytes && range.startInclusive <= currentEnd + 1L + gapToleranceBytes) {
                currentEnd = maxOf(currentEnd, range.endInclusive)
            } else {
                merged += HttpByteRange(currentStart, currentEnd)
                currentStart = range.startInclusive
                currentEnd = range.endInclusive
            }
        }
        merged += HttpByteRange(currentStart, currentEnd)
        return merged
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Persistent JSON resume-position store
// ─────────────────────────────────────────────────────────────────────────────

@Serializable
data class MediaResumePosition(
    val mediaKey: String,
    val positionMs: Long,
    val durationMs: Long = 0L,
    val completed: Boolean = false,
    val updatedAtMillis: Long = 0L,
) {
    val progress: Float
        get() = if (durationMs > 0L) {
            (positionMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.0).toFloat()
        } else {
            0f
        }

    val remainingMs: Long
        get() = if (durationMs > 0L) (durationMs - positionMs).coerceAtLeast(0L) else 0L

    val isInProgress: Boolean
        get() = !completed && positionMs > 0L
}

interface ResumePositionStorage {
    fun read(): String?

    fun write(json: String)
}

class InMemoryResumePositionStorage(initialJson: String? = null) : ResumePositionStorage {
    private var content: String? = initialJson

    override fun read(): String? = content

    override fun write(json: String) {
        content = json
    }
}

/** File-backed atomic JSON storage, defaulting to app files dir on device. */
class FileResumePositionStorage(private val file: File) : ResumePositionStorage {
    override fun read(): String? {
        if (!file.exists()) return null
        return runCatching { file.readText() }.getOrNull()
    }

    override fun write(json: String) {
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(json)
            try {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                runCatching {
                    Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }.getOrElse {
                    temp.delete()
                    file.writeText(json)
                }
            }
        }.onFailure {
            runCatching {
                file.parentFile?.mkdirs()
                file.writeText(json)
            }
        }
    }
}

@Serializable
private data class ResumeArchive(
    val schemaVersion: Int = RESUME_SCHEMA_VERSION,
    val entries: List<MediaResumePosition> = emptyList(),
) {
    companion object {
        const val RESUME_SCHEMA_VERSION: Int = 1
    }
}

/**
 * Persistent resume-position store for local network / USB / WebDAV media.
 *
 * Positions are stored as a versioned JSON archive keyed by a stable media key
 * (share URI or content hash). Near-end playback is auto-marked completed and
 * then resumes from zero. Corrupt JSON is tolerated and never crashes browsing.
 */
class ResumePositionStore(
    private val storage: ResumePositionStorage = InMemoryResumePositionStorage(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = true
        coerceInputValues = true
    },
    private val completionRemainingMs: Long = DEFAULT_COMPLETION_REMAINING_MS,
    private val completionProgress: Float = DEFAULT_COMPLETION_PROGRESS,
) {
    private val lock = Any()
    private val entries = linkedMapOf<String, MediaResumePosition>()
    private var loaded = false

    init {
        require(completionRemainingMs >= 0L) { "completionRemainingMs must be >= 0" }
        require(completionProgress in 0f..1f) { "completionProgress must be between 0 and 1" }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val raw = storage.read() ?: return
        decodeArchive(raw)?.entries?.forEach { entry ->
            val key = canonicalKey(entry.mediaKey)
            if (key != null) entries[key] = sanitize(entry.copy(mediaKey = key))
        }
    }

    fun positionFor(mediaKey: String): MediaResumePosition? = synchronized(lock) {
        ensureLoadedLocked()
        val key = canonicalKey(mediaKey) ?: return null
        entries[key]?.copy()
    }

    /** Returns the resume offset in ms; completed or unknown media resumes from 0. */
    fun resumePositionMs(mediaKey: String): Long {
        val stored = positionFor(mediaKey) ?: return 0L
        return if (stored.completed) 0L else stored.positionMs
    }

    fun savePosition(
        mediaKey: String,
        positionMs: Long,
        durationMs: Long = 0L,
        completed: Boolean? = null,
        updatedAtMillis: Long = clock(),
    ): MediaResumePosition? = synchronized(lock) {
        ensureLoadedLocked()
        val key = canonicalKey(mediaKey) ?: return null
        val safeDuration = durationMs.coerceAtLeast(0L)
        val safePosition = if (safeDuration > 0L) {
            positionMs.coerceIn(0L, safeDuration)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        val autoCompleted = isCompletedByPosition(safePosition, safeDuration)
        val entry = MediaResumePosition(
            mediaKey = key,
            positionMs = safePosition,
            durationMs = safeDuration,
            completed = completed ?: autoCompleted,
            updatedAtMillis = updatedAtMillis.coerceAtLeast(0L),
        )
        entries.remove(key)
        entries[key] = entry
        persistLocked()
        entry.copy()
    }

    fun markCompleted(mediaKey: String, updatedAtMillis: Long = clock()): MediaResumePosition? {
        val existing = positionFor(mediaKey) ?: return null
        return savePosition(
            mediaKey = mediaKey,
            positionMs = existing.durationMs.takeIf { it > 0L } ?: existing.positionMs,
            durationMs = existing.durationMs,
            completed = true,
            updatedAtMillis = updatedAtMillis,
        )
    }

    fun markInProgress(
        mediaKey: String,
        positionMs: Long,
        durationMs: Long = 0L,
        updatedAtMillis: Long = clock(),
    ): MediaResumePosition? = savePosition(
        mediaKey = mediaKey,
        positionMs = positionMs,
        durationMs = durationMs,
        completed = false,
        updatedAtMillis = updatedAtMillis,
    )

    fun remove(mediaKey: String): Boolean = synchronized(lock) {
        ensureLoadedLocked()
        val key = canonicalKey(mediaKey) ?: return false
        val removed = entries.remove(key) != null
        if (removed) persistLocked()
        removed
    }

    fun clear() = synchronized(lock) {
        ensureLoadedLocked()
        entries.clear()
        persistLocked()
    }

    fun allPositions(): List<MediaResumePosition> = synchronized(lock) {
        ensureLoadedLocked()
        entries.values.map { it.copy() }.sortedByDescending { it.updatedAtMillis }
    }

    fun inProgress(): List<MediaResumePosition> = allPositions().filter { it.isInProgress }

    fun exportJson(): String = synchronized(lock) {
        ensureLoadedLocked()
        encodeArchive(entries.values.toList())
    }

    /** Replaces the store contents from a JSON archive. Returns false on corrupt input. */
    fun importJson(raw: String): Boolean = synchronized(lock) {
        val archive = decodeArchive(raw) ?: return false
        entries.clear()
        archive.entries.forEach { entry ->
            val key = canonicalKey(entry.mediaKey) ?: return@forEach
            entries[key] = sanitize(entry.copy(mediaKey = key))
        }
        loaded = true
        persistLocked()
        true
    }

    /** Drops the in-memory cache so the next read reloads from [storage]. */
    fun reload() = synchronized(lock) {
        entries.clear()
        loaded = false
    }

    private fun isCompletedByPosition(positionMs: Long, durationMs: Long): Boolean {
        if (durationMs <= 0L || positionMs <= 0L) return false
        if (positionMs >= durationMs) return true
        val ratio = positionMs.toDouble() / durationMs.toDouble()
        if (ratio >= completionProgress.toDouble() - COMPLETION_RATIO_EPSILON) return true
        if (durationMs > completionRemainingMs && durationMs - positionMs <= completionRemainingMs) return true
        return false
    }

    private fun sanitize(entry: MediaResumePosition): MediaResumePosition {
        val duration = entry.durationMs.coerceAtLeast(0L)
        val position = if (duration > 0L) entry.positionMs.coerceIn(0L, duration) else entry.positionMs.coerceAtLeast(0L)
        return entry.copy(
            positionMs = position,
            durationMs = duration,
            updatedAtMillis = entry.updatedAtMillis.coerceAtLeast(0L),
        )
    }

    private fun persistLocked() {
        val payload = encodeArchive(entries.values.toList())
        runCatching { storage.write(payload) }
    }

    private fun encodeArchive(list: List<MediaResumePosition>): String =
        json.encodeToString(ResumeArchive(entries = list))

    private fun decodeArchive(raw: String): ResumeArchive? {
        if (raw.isBlank()) return null
        return runCatching { json.decodeFromString<ResumeArchive>(raw) }.getOrNull()
    }

    private fun canonicalKey(mediaKey: String): String? = mediaKey.trim().takeIf { it.isNotEmpty() }

    companion object {
        const val DEFAULT_COMPLETION_REMAINING_MS: Long = 15_000L
        const val DEFAULT_COMPLETION_PROGRESS: Float = 0.98f
        private const val COMPLETION_RATIO_EPSILON: Double = 1e-4
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Client facade: request builders + browser pipeline
// ─────────────────────────────────────────────────────────────────────────────

data class HttpRequestSpec(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
)

/**
 * Local-network media browser facade for SMB, WebDAV and USB/LOCAL_STORAGE
 * shares. Produces protocol requests (PROPFIND / ranged GET), parses WebDAV
 * listings, indexes video/subtitle sidecars, evaluates Snapdragon Reality
 * Elite codec compatibility, plans byte-range prefetches and persists resume
 * positions.
 */
class LocalNetworkMediaClient(
    val resumeStore: ResumePositionStore = ResumePositionStore(),
    val prefetchConfig: PrefetchConfig = PrefetchConfig(),
) {
    fun resolveUri(share: NetworkShareConfig, relativePath: String = ""): String = share.uriFor(relativePath)

    fun propfindRequest(
        share: NetworkShareConfig,
        relativePath: String = "",
        depth: Int = 1,
    ): HttpRequestSpec {
        require(share.protocol == NetworkShareProtocol.WEBDAV) { "PROPFIND is only valid for WebDAV shares" }
        require(depth in 0..1) { "PROPFIND depth must be 0 or 1" }
        val url = share.webDavUrl(relativePath)
            ?: error("Unable to resolve WebDAV URL")
        val headers = linkedMapOf(
            "Depth" to depth.toString(),
            "Content-Type" to "application/xml; charset=utf-8",
            "Accept" to "application/xml, text/xml",
        )
        basicAuthHeader(share)?.let { headers["Authorization"] = it }
        return HttpRequestSpec(
            method = "PROPFIND",
            url = url,
            headers = headers,
            body = PROPFIND_BODY,
        )
    }

    fun rangeRequest(
        url: String,
        range: HttpByteRange,
        ifRangeEtag: String? = null,
    ): HttpRequestSpec {
        require(url.isNotBlank()) { "Request URL must not be blank" }
        val headers = linkedMapOf(
            "Range" to range.headerValue(),
            "Accept" to "*/*",
            "Accept-Encoding" to "identity",
        )
        if (!ifRangeEtag.isNullOrBlank()) headers["If-Range"] = ifRangeEtag
        return HttpRequestSpec(method = "GET", url = url, headers = headers, body = null)
    }

    fun parseWebDavListing(
        share: NetworkShareConfig,
        xml: String,
        relativePath: String = "",
        includeSelf: Boolean = false,
    ): List<WebDavEntry> {
        val baseUrl = share.webDavUrl(relativePath).orEmpty()
        return if (includeSelf) {
            WebDavPropfindParser.parse(xml, baseUrl)
        } else {
            WebDavPropfindParser.parseChildren(xml, baseUrl)
        }
    }

    fun mediaFilesFrom(entries: List<WebDavEntry>): List<MediaFile> =
        entries.map { it.toMediaFile() }

    fun index(files: List<MediaFile>): MediaLibraryIndex = MediaSidecarMatcher.index(files)

    fun scoreProbe(probe: MediaProbe): CodecCapabilityReport = SnapdragonRealityEliteCodecScorer.score(probe)

    fun prefetchPlan(
        fileSizeBytes: Long,
        positionMs: Long,
        durationMs: Long,
        config: PrefetchConfig = prefetchConfig,
    ): PrefetchPlan = HttpByteRangePrefetchPlanner.planAtTime(
        fileSizeBytes = fileSizeBytes,
        positionMs = positionMs,
        durationMs = durationMs,
        config = config,
    )

    fun prefetchPlanFromOffset(
        startOffsetBytes: Long,
        fileSizeBytes: Long,
        config: PrefetchConfig = prefetchConfig,
    ): PrefetchPlan = HttpByteRangePrefetchPlanner.planFromOffset(
        startOffsetBytes = startOffsetBytes,
        fileSizeBytes = fileSizeBytes,
        config = config,
    )

    fun rememberPosition(
        mediaKey: String,
        positionMs: Long,
        durationMs: Long = 0L,
        completed: Boolean? = null,
    ): MediaResumePosition? = resumeStore.savePosition(
        mediaKey = mediaKey,
        positionMs = positionMs,
        durationMs = durationMs,
        completed = completed,
    )

    fun resumePositionMs(mediaKey: String): Long = resumeStore.resumePositionMs(mediaKey)

    fun buildPlaybackPlan(
        share: NetworkShareConfig,
        media: MediaFile,
        probe: MediaProbe,
        positionMs: Long = 0L,
        durationMs: Long? = null,
        etag: String? = null,
    ): LocalPlaybackPlan {
        val streamUrl = resolveMediaLocation(share, media)
        val mediaKey = streamUrl
        val resumeMs = if (positionMs > 0L) positionMs else resumeStore.resumePositionMs(mediaKey)
        val totalDuration = durationMs ?: probe.durationMs
        val report = SnapdragonRealityEliteCodecScorer.score(probe)
        val prefetch = HttpByteRangePrefetchPlanner.planAtTime(
            fileSizeBytes = media.sizeBytes,
            positionMs = resumeMs,
            durationMs = totalDuration,
            config = prefetchConfig,
        )
        val requests = prefetch.ranges.map { rangeRequest(streamUrl, it, etag) }
        return LocalPlaybackPlan(
            mediaKey = mediaKey,
            streamUrl = streamUrl,
            resumePositionMs = resumeMs,
            codecReport = report,
            prefetchPlan = prefetch,
            rangeRequests = requests,
        )
    }

    private fun resolveMediaLocation(share: NetworkShareConfig, media: MediaFile): String {
        val path = media.path.trim()
        if (path.startsWith("http://", ignoreCase = true) ||
            path.startsWith("https://", ignoreCase = true) ||
            path.startsWith("smb://", ignoreCase = true) ||
            path.startsWith("file://", ignoreCase = true)
        ) {
            return path
        }
        return share.uriFor(path)
    }

    private fun basicAuthHeader(share: NetworkShareConfig): String? {
        if (share.username.isBlank()) return null
        val credential = "${share.username}:${share.password}".toByteArray(Charsets.UTF_8)
        return "Basic " + java.util.Base64.getEncoder().encodeToString(credential)
    }

    companion object {
        val PROPFIND_BODY: String = """
            <?xml version="1.0" encoding="utf-8" ?>
            <d:propfind xmlns:d="DAV:">
              <d:prop>
                <d:displayname/>
                <d:resourcetype/>
                <d:getcontentlength/>
                <d:getcontenttype/>
                <d:getlastmodified/>
                <d:getetag/>
              </d:prop>
            </d:propfind>
        """.trimIndent()
    }
}

data class LocalPlaybackPlan(
    val mediaKey: String,
    val streamUrl: String,
    val resumePositionMs: Long,
    val codecReport: CodecCapabilityReport,
    val prefetchPlan: PrefetchPlan,
    val rangeRequests: List<HttpRequestSpec>,
)
