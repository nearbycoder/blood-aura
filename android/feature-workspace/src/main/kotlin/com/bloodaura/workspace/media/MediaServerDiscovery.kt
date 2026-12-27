package com.bloodaura.workspace.media

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/** LAN media server families discoverable on the local network. */
@Serializable
enum class MediaServerKind(val label: String, val defaultPort: Int) {
    PLEX("Plex", 32400),
    JELLYFIN("Jellyfin", 8096),
    EMBY("Emby", 8096),
    DLNA("DLNA", 0);

    companion object {
        /** Best-effort kind detection from an SSDP/GDM descriptor or a server URL. */
        fun fromText(text: String): MediaServerKind? {
            val normalized = text.trim().lowercase(Locale.ROOT)
            if (normalized.isEmpty()) return null
            return entries.firstOrNull { kind ->
                normalized.contains(kind.name.lowercase(Locale.ROOT)) ||
                    normalized.contains(kind.label.lowercase(Locale.ROOT)) ||
                    (kind == DLNA && (
                        normalized.contains("mediaserver") ||
                            normalized.contains("media server") ||
                            normalized.contains("upnp") ||
                            normalized.contains("dlna")
                        ))
            }
        }
    }
}

@Serializable
enum class DiscoveryProtocol { SSDP, GDM, MANUAL }

/** A media server found via SSDP, Plex GDM, or manual entry. */
@Serializable
data class DiscoveredMediaServer(
    val id: String,
    val name: String,
    val kind: MediaServerKind,
    val host: String,
    val port: Int,
    val scheme: String = "http",
    val path: String = "",
    val location: String? = null,
    val modelName: String? = null,
    val manufacturer: String? = null,
    val udn: String? = null,
    val discoveryProtocol: DiscoveryProtocol = DiscoveryProtocol.SSDP,
    val lastSeenAtMillis: Long = 0L,
    val metadata: Map<String, String> = emptyMap(),
) {
    val isPlex: Boolean get() = kind == MediaServerKind.PLEX
    val isJellyfin: Boolean get() = kind == MediaServerKind.JELLYFIN
    val isEmby: Boolean get() = kind == MediaServerKind.EMBY
    val isDlna: Boolean get() = kind == MediaServerKind.DLNA

    val isSecure: Boolean get() = scheme.equals("https", ignoreCase = true)

    /** Authority with IPv6 bracketing and default-port elision. */
    val authority: String
        get() {
            val cleanHost = normalizeHost(host)
            val hostPart = if (cleanHost.contains(':')) "[$cleanHost]" else cleanHost
            val defaultPort = if (isSecure) 443 else 80
            return if (port <= 0 || port == defaultPort) hostPart else "$hostPart:$port"
        }

    val baseUrl: String
        get() {
            val normalizedScheme = scheme.trim().lowercase(Locale.ROOT).ifEmpty { "http" }
            val cleanPath = path.trim().trim('/')
            val suffix = if (cleanPath.isEmpty()) "" else "/$cleanPath"
            return "$normalizedScheme://$authority$suffix"
        }
}

/** Parsed SSDP (UPnP M-SEARCH) response headers. */
@Serializable
data class SsdpResponse(
    val statusLine: String = "HTTP/1.1 200 OK",
    val headers: Map<String, String> = emptyMap(),
) {
    fun header(name: String): String? =
        headers[name.trim().lowercase(Locale.ROOT)]?.takeIf { it.isNotBlank() }

    val location: String? get() = header("location")
    val server: String? get() = header("server")
    val st: String? get() = header("st")
    val nt: String? get() = header("nt")
    val usn: String? get() = header("usn")
    val cacheControl: String? get() = header("cache-control")

    val maxAgeSeconds: Int?
        get() = cacheControl?.let { value ->
            MAX_AGE_REGEX.find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }
}

/** Parses SSDP response blocks and maps them to discovered media servers. */
object SsdpParser {
    fun parse(raw: String): List<SsdpResponse> {
        if (raw.isBlank()) return emptyList()
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val responses = mutableListOf<SsdpResponse>()
        var statusLine: String? = null
        var headers = LinkedHashMap<String, String>()
        var currentKey: String? = null

        fun flush() {
            if (headers.isNotEmpty()) {
                responses += SsdpResponse(
                    statusLine = statusLine ?: "HTTP/1.1 200 OK",
                    headers = LinkedHashMap(headers),
                )
            }
            statusLine = null
            headers = LinkedHashMap()
            currentKey = null
        }

        for (rawLine in lines) {
            val line = rawLine.trimEnd('\r')
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                flush()
                continue
            }
            if (trimmed.startsWith("HTTP/", ignoreCase = true)) {
                flush()
                statusLine = trimmed
                continue
            }
            if (trimmed.startsWith("<")) {
                // An XML body belongs to GDM/UPnP descriptions, not SSDP headers.
                flush()
                continue
            }
            val activeKey = currentKey
            if ((line.startsWith(" ") || line.startsWith("\t")) && activeKey != null) {
                headers[activeKey] = (headers[activeKey].orEmpty() + " " + trimmed).trim()
                continue
            }
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                val value = line.substring(colon + 1).trim()
                if (key.isNotEmpty()) {
                    val existing = headers[key]
                    headers[key] = if (existing == null) value else "$existing, $value"
                    currentKey = key
                }
            }
        }
        flush()
        return responses
    }

    fun parseSingle(raw: String): SsdpResponse? = parse(raw).firstOrNull()

    fun toMediaServer(response: SsdpResponse, nowMillis: Long = 0L): DiscoveredMediaServer? {
        val location = response.location ?: return null
        val endpoint = parseEndpoint(location) ?: return null

        val descriptor = listOfNotNull(
            response.server,
            response.st,
            response.nt,
            response.usn,
            response.header("friendly-name"),
            response.header("x-friendly-name"),
            response.header("model-name"),
            response.header("x-device-type"),
            location,
        ).joinToString(" ")
        val kind = MediaServerKind.fromText(descriptor) ?: MediaServerKind.DLNA

        val friendlyName = response.header("friendly-name") ?: response.header("x-friendly-name")
        val modelName = response.header("model-name") ?: response.header("model")
        val name = firstNonBlank(friendlyName, modelName, defaultServerName(kind)) ?: defaultServerName(kind)
        val metadata = LinkedHashMap<String, String>()
        for ((key, value) in response.headers) {
            metadata[key] = value
        }

        return DiscoveredMediaServer(
            id = buildServerId(kind, endpoint.host, endpoint.port),
            name = name,
            kind = kind,
            host = endpoint.host,
            port = endpoint.port,
            scheme = endpoint.scheme,
            path = endpoint.path,
            location = location,
            modelName = modelName,
            manufacturer = response.header("manufacturer"),
            udn = extractUdn(response.usn),
            discoveryProtocol = DiscoveryProtocol.SSDP,
            lastSeenAtMillis = nowMillis,
            metadata = metadata,
        )
    }

    fun parseServers(raw: String, nowMillis: Long = 0L): List<DiscoveredMediaServer> =
        parse(raw).mapNotNull { response -> toMediaServer(response, nowMillis) }
}

/** Parses Plex GDM (Good Day Mate) XML discovery responses. */
object GdmParser {
    fun parse(
        raw: String,
        fallbackHost: String? = null,
        fallbackPort: Int = MediaServerKind.PLEX.defaultPort,
        nowMillis: Long = 0L,
    ): List<DiscoveredMediaServer> {
        if (raw.isBlank()) return emptyList()
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        val headerLines = mutableListOf<String>()
        val bodyLines = mutableListOf<String>()
        var inBody = false
        for (line in normalized.split('\n')) {
            if (!inBody) {
                val leading = line.trimStart()
                if (leading.startsWith("<")) {
                    inBody = true
                    bodyLines += line
                } else if (leading.isEmpty()) {
                    inBody = true
                } else {
                    headerLines += line
                }
            } else {
                bodyLines += line
            }
        }

        val headers = parseHeaderLines(headerLines)
        val body = bodyLines.joinToString("\n")
        val tags = parseXmlTags(body)
        val container = tags.firstOrNull { it.isNamed("MediaContainer") }?.attributes ?: emptyMap()
        val deviceTags = tags.filter { it.isNamed("Device") }.map { it.attributes }

        val headerHost = headers["location"]?.let { parseEndpoint(it)?.host }
            ?: headers["x-plex-address"]?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedFallbackHost = fallbackHost?.trim()?.takeIf { it.isNotEmpty() } ?: headerHost

        val rawDevices = when {
            deviceTags.isNotEmpty() -> deviceTags
            container.isNotEmpty() -> listOf(container)
            else -> emptyList()
        }
        if (rawDevices.isEmpty()) return emptyList()

        val safeFallbackPort = if (fallbackPort in 1..65535) fallbackPort else MediaServerKind.PLEX.defaultPort
        val servers = mutableListOf<DiscoveredMediaServer>()
        for (attrs in rawDevices) {
            val rawHost = firstNonBlank(
                attrs["address"],
                attrs["host"],
                attrs["ip"],
                attrs["hostname"],
                resolvedFallbackHost,
            ) ?: continue
            val host = normalizeHost(rawHost)
            if (host.isEmpty()) continue

            val port = attrs["port"]?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 } ?: safeFallbackPort
            val scheme = attrs["scheme"]?.trim()?.lowercase(Locale.ROOT)
                ?.takeIf { it == "http" || it == "https" } ?: "http"
            val product = firstNonBlank(attrs["product"], "Plex Media Server") ?: "Plex Media Server"
            val name = firstNonBlank(
                attrs["name"],
                attrs["friendlyName"],
                container["friendlyName"],
                product,
            ) ?: "Plex Media Server"
            val machineIdentifier = firstNonBlank(attrs["machineIdentifier"], container["machineIdentifier"])
            val metadata = LinkedHashMap<String, String>()
            for ((key, value) in attrs) metadata[key] = value
            for ((key, value) in container) {
                if (!metadata.containsKey(key)) metadata[key] = value
            }
            if (machineIdentifier != null && !metadata.containsKey("machineIdentifier")) {
                metadata["machineIdentifier"] = machineIdentifier
            }
            val udn = machineIdentifier?.let { id ->
                if (id.startsWith("uuid:", ignoreCase = true)) id else "uuid:$id"
            }
            val location = headers["location"]?.trim()?.takeIf { it.isNotEmpty() }

            servers += DiscoveredMediaServer(
                id = buildServerId(MediaServerKind.PLEX, host, port),
                name = name,
                kind = MediaServerKind.PLEX,
                host = host,
                port = port,
                scheme = scheme,
                path = "",
                location = location,
                modelName = product,
                manufacturer = firstNonBlank(attrs["manufacturer"], container["manufacturer"], "Plex"),
                udn = udn,
                discoveryProtocol = DiscoveryProtocol.GDM,
                lastSeenAtMillis = nowMillis,
                metadata = metadata,
            )
        }
        return servers
    }
}

/**
 * Builds authenticated request headers for each server family.
 *
 * Tokens are always supplied by the caller (from secure storage); no token is
 * ever embedded in this library. Blank tokens simply omit auth headers.
 */
object MediaServerAuthHeaders {
    const val CLIENT_NAME: String = "Blood Aura"
    const val CLIENT_VERSION: String = "1.0.0"
    const val DEFAULT_CLIENT_ID: String = "blood-aura-xr"
    const val DEFAULT_DEVICE_NAME: String = "XREAL Aura"

    fun build(
        kind: MediaServerKind,
        token: String? = null,
        clientId: String = DEFAULT_CLIENT_ID,
        deviceName: String = DEFAULT_DEVICE_NAME,
    ): Map<String, String> {
        val cleanToken = sanitizeToken(token)
        val cleanClientId = escapeQuoted(sanitizeClientText(clientId, DEFAULT_CLIENT_ID))
        val cleanDeviceName = escapeQuoted(sanitizeClientText(deviceName, DEFAULT_DEVICE_NAME))
        val headers = LinkedHashMap<String, String>()

        when (kind) {
            MediaServerKind.PLEX -> {
                headers["Accept"] = "application/json"
                headers["X-Plex-Product"] = CLIENT_NAME
                headers["X-Plex-Version"] = CLIENT_VERSION
                headers["X-Plex-Client-Identifier"] = cleanClientId
                headers["X-Plex-Platform"] = "Android"
                if (cleanToken != null) {
                    headers["X-Plex-Token"] = cleanToken
                }
            }

            MediaServerKind.JELLYFIN, MediaServerKind.EMBY -> {
                headers["Accept"] = "application/json"
                val authorization = buildString {
                    append("MediaBrowser Client=\"").append(escapeQuoted(CLIENT_NAME)).append("\"")
                    append(", Device=\"").append(cleanDeviceName).append("\"")
                    append(", DeviceId=\"").append(cleanClientId).append("\"")
                    append(", Version=\"").append(CLIENT_VERSION).append("\"")
                    if (cleanToken != null) {
                        append(", Token=\"").append(escapeQuoted(cleanToken)).append("\"")
                    }
                }
                headers["Authorization"] = authorization
                headers["X-Emby-Authorization"] = authorization
                if (cleanToken != null) {
                    headers["X-Emby-Token"] = cleanToken
                }
                if (kind == MediaServerKind.JELLYFIN) {
                    headers["X-Emby-Client"] = CLIENT_NAME
                }
            }

            MediaServerKind.DLNA -> {
                headers["Accept"] = "text/xml, application/xml;q=0.9, */*;q=0.8"
                headers["User-Agent"] = "$CLIENT_NAME/$CLIENT_VERSION UPnP/1.0 DLNADOC/1.50"
            }
        }
        return headers
    }

    fun forServer(
        server: DiscoveredMediaServer,
        token: String? = null,
        clientId: String = DEFAULT_CLIENT_ID,
        deviceName: String = DEFAULT_DEVICE_NAME,
    ): Map<String, String> = build(server.kind, token, clientId, deviceName)

    private fun sanitizeToken(token: String?): String? {
        val trimmed = token?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        require(!trimmed.contains('\r') && !trimmed.contains('\n')) {
            "Media server token must not contain line breaks"
        }
        return trimmed
    }

    private fun sanitizeClientText(value: String, fallback: String): String {
        val cleaned = value.replace('\r', ' ').replace('\n', ' ').trim()
        return if (cleaned.isEmpty()) fallback else cleaned
    }

    private fun escapeQuoted(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}

@Serializable
enum class MediaItemType { MOVIE, SHOW, EPISODE, TRACK, VIDEO, OTHER }

@Serializable
enum class Stereo3dLayout { NONE, SBS, OU, MVC, OTHER }

/** A playable media entry from a LAN library. */
@Serializable
data class MediaLibraryItem(
    val id: String,
    val title: String,
    val mediaType: MediaItemType = MediaItemType.MOVIE,
    val serverId: String = "",
    val serverKind: MediaServerKind? = null,
    val genres: List<String> = emptyList(),
    val year: Int? = null,
    val durationMillis: Long = 0L,
    val playbackPositionMillis: Long = 0L,
    val lastPlayedAtMillis: Long? = null,
    val addedAtMillis: Long = 0L,
    val is4k: Boolean = false,
    val is3d: Boolean = false,
    val isHdr: Boolean = false,
    val stereoLayout: Stereo3dLayout = Stereo3dLayout.NONE,
    val resolution: String? = null,
    val hdrFormat: String? = null,
    val videoCodec: String? = null,
    val container: String? = null,
    val rating: Double? = null,
    val artworkUrl: String? = null,
    val streamUrl: String? = null,
    val seriesName: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val metadata: Map<String, String> = emptyMap(),
) {
    /** True when 4K metadata is declared or implied by the resolution text. */
    val has4k: Boolean get() = is4k || MediaTraits.isResolution4k(resolution)

    /** True when 3D metadata is declared or a stereoscopic layout is set. */
    val has3d: Boolean get() = is3d || stereoLayout != Stereo3dLayout.NONE

    /** True when HDR metadata is declared or implied by format/resolution text. */
    val hasHdr: Boolean get() =
        isHdr || !hdrFormat.isNullOrBlank() || MediaTraits.isHdrText(resolution)

    val playbackProgress: Float
        get() = if (durationMillis <= 0L) {
            0f
        } else {
            (playbackPositionMillis.toDouble() / durationMillis.toDouble())
                .toFloat()
                .coerceIn(0f, 1f)
        }

    val isInProgress: Boolean
        get() = playbackPositionMillis > 0L && durationMillis > 0L && playbackPositionMillis < durationMillis

    val remainingMillis: Long get() = (durationMillis - playbackPositionMillis).coerceAtLeast(0L)

    val displaySubtitle: String?
        get() {
            val series = seriesName?.takeIf { it.isNotBlank() } ?: return null
            val season = seasonNumber
            val episode = episodeNumber
            return if (season != null && episode != null) {
                "$series S${season}E${episode.toString().padStart(2, '0')}"
            } else {
                series
            }
        }
}

object MediaTraits {
    fun isResolution4k(resolution: String?): Boolean {
        val normalized = resolution?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (normalized.isEmpty()) return false
        return normalized.contains("4k") ||
            normalized.contains("uhd") ||
            normalized.contains("2160") ||
            normalized.contains("4320")
    }

    fun isHdrText(value: String?): Boolean {
        val normalized = value?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (normalized.isEmpty()) return false
        return normalized.contains("hdr") ||
            normalized.contains("dolby vision") ||
            normalized.contains("dovi") ||
            normalized.contains("hlg")
    }

    fun normalizeGenre(genre: String): String = genre.trim().lowercase(Locale.ROOT)
}

@Serializable
enum class MediaShelfKind {
    CONTINUE_WATCHING,
    RECENTLY_ADDED,
    MOVIES,
    SHOWS,
    GENRE,
    FAVORITES,
    SEARCH,
    CUSTOM,
}

/** A named row of library items, e.g. Continue Watching or Recently Added. */
@Serializable
data class MediaShelf(
    val id: String,
    val title: String,
    val kind: MediaShelfKind = MediaShelfKind.CUSTOM,
    val items: List<MediaLibraryItem> = emptyList(),
    val serverId: String? = null,
    val serverKind: MediaServerKind? = null,
    val genre: String? = null,
    val priority: Int = 0,
    val updatedAtMillis: Long = 0L,
) {
    val size: Int get() = items.size
    val isEmpty: Boolean get() = items.isEmpty()
    val totalDurationMillis: Long get() = items.sumOf { it.durationMillis.coerceAtLeast(0L) }

    fun contains(itemId: String): Boolean = items.any { it.id == itemId }
}

/** Merges in-progress items from one or more servers into a single shelf. */
object ContinueWatchingMerger {
    const val DEFAULT_MAX_ITEMS: Int = 20
    const val DEFAULT_MIN_PROGRESS: Float = 0.01f
    const val DEFAULT_MAX_PROGRESS: Float = 0.98f

    fun merge(
        shelves: List<MediaShelf>,
        maxItems: Int = DEFAULT_MAX_ITEMS,
        minProgress: Float = DEFAULT_MIN_PROGRESS,
        maxProgress: Float = DEFAULT_MAX_PROGRESS,
        nowMillis: Long? = null,
    ): MediaShelf {
        val items = shelves
            .flatMap { shelf -> shelf.items }
        return mergeItems(
            items = items,
            maxItems = maxItems,
            minProgress = minProgress,
            maxProgress = maxProgress,
            nowMillis = nowMillis,
        )
    }

    fun mergeItems(
        items: List<MediaLibraryItem>,
        maxItems: Int = DEFAULT_MAX_ITEMS,
        minProgress: Float = DEFAULT_MIN_PROGRESS,
        maxProgress: Float = DEFAULT_MAX_PROGRESS,
        nowMillis: Long? = null,
    ): MediaShelf {
        val lower = minProgress.coerceIn(0f, 1f)
        val upper = maxProgress.coerceIn(lower, 1f)
        val eligible = items.filter { item ->
            if (!item.isInProgress) {
                false
            } else {
                val progress = item.playbackProgress
                progress >= lower && progress <= upper
            }
        }

        val winners = LinkedHashMap<String, MediaLibraryItem>()
        for (item in eligible) {
            val key = dedupeKey(item)
            val existing = winners[key]
            if (existing == null || isBetterCandidate(item, existing)) {
                winners[key] = item
            }
        }

        val sorted = winners.values.sortedWith(
            compareByDescending<MediaLibraryItem> { it.lastPlayedAtMillis ?: Long.MIN_VALUE }
                .thenBy { it.title.lowercase(Locale.ROOT) }
                .thenBy { it.id },
        )
        val limited = if (maxItems <= 0) emptyList() else sorted.take(maxItems)
        val serverIds = limited.map { it.serverId.trim() }.filter { it.isNotEmpty() }.distinct()
        val serverKinds = limited.mapNotNull { it.serverKind }.distinct()
        val latestPlayed = limited.mapNotNull { it.lastPlayedAtMillis }.maxOrNull()

        return MediaShelf(
            id = "continue-watching",
            title = "Continue Watching",
            kind = MediaShelfKind.CONTINUE_WATCHING,
            items = limited,
            serverId = serverIds.singleOrNull(),
            serverKind = serverKinds.singleOrNull(),
            updatedAtMillis = nowMillis ?: latestPlayed ?: 0L,
        )
    }

    fun dedupeKey(item: MediaLibraryItem): String {
        val title = item.title.trim().lowercase(Locale.ROOT).replace(WHITESPACE_REGEX, " ")
        val series = item.seriesName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val season = item.seasonNumber?.toString().orEmpty()
        val episode = item.episodeNumber?.toString().orEmpty()
        val year = item.year?.toString().orEmpty()
        return if (series.isNotEmpty() || season.isNotEmpty() || episode.isNotEmpty()) {
            listOf(title, series, season, episode).joinToString("|")
        } else {
            listOf(title, year).joinToString("|")
        }
    }

    private fun isBetterCandidate(candidate: MediaLibraryItem, incumbent: MediaLibraryItem): Boolean {
        val candidatePlayed = candidate.lastPlayedAtMillis ?: Long.MIN_VALUE
        val incumbentPlayed = incumbent.lastPlayedAtMillis ?: Long.MIN_VALUE
        if (candidatePlayed != incumbentPlayed) return candidatePlayed > incumbentPlayed
        if (candidate.playbackPositionMillis != incumbent.playbackPositionMillis) {
            return candidate.playbackPositionMillis > incumbent.playbackPositionMillis
        }
        return candidate.id < incumbent.id
    }
}

@Serializable
enum class MediaSortOrder {
    RELEVANCE,
    TITLE,
    YEAR_DESC,
    RATING_DESC,
    RECENTLY_ADDED,
    LAST_PLAYED,
}

@Serializable
data class MediaLibraryFilter(
    val query: String = "",
    val genre: String? = null,
    val only4k: Boolean = false,
    val only3d: Boolean = false,
    val onlyHdr: Boolean = false,
    val type: MediaItemType? = null,
    val serverId: String? = null,
    val minYear: Int? = null,
    val maxYear: Int? = null,
    val minRating: Double? = null,
    val sortBy: MediaSortOrder = MediaSortOrder.RELEVANCE,
    val limit: Int? = null,
)

/** Search and facet filtering across a parsed media library. */
object MediaLibrarySearch {
    fun filter(items: List<MediaLibraryItem>, filter: MediaLibraryFilter): List<MediaLibraryItem> {
        val normalizedQuery = filter.query.trim().lowercase(Locale.ROOT)
        val tokens = if (normalizedQuery.isEmpty()) {
            emptyList()
        } else {
            normalizedQuery.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        }
        val genreFilter = filter.genre?.trim()?.takeIf { it.isNotEmpty() }?.let(MediaTraits::normalizeGenre)
        val serverFilter = filter.serverId?.trim()?.takeIf { it.isNotEmpty() }

        val scored = items.mapNotNull { item ->
            if (!matchesFacets(item, filter, genreFilter, serverFilter)) {
                null
            } else if (tokens.isEmpty()) {
                item to 0.0
            } else {
                val score = scoreItem(item, normalizedQuery, tokens)
                if (score <= 0.0) null else item to score
            }
        }

        val sorted = when (filter.sortBy) {
            MediaSortOrder.RELEVANCE -> {
                if (tokens.isEmpty()) {
                    scored.sortedWith(
                        compareBy<Pair<MediaLibraryItem, Double>> { it.first.title.lowercase(Locale.ROOT) }
                            .thenBy { it.first.id },
                    )
                } else {
                    scored.sortedWith(
                        compareByDescending<Pair<MediaLibraryItem, Double>> { it.second }
                            .thenBy { it.first.title.lowercase(Locale.ROOT) }
                            .thenBy { it.first.id },
                    )
                }
            }

            MediaSortOrder.TITLE -> scored.sortedWith(
                compareBy<Pair<MediaLibraryItem, Double>> { it.first.title.lowercase(Locale.ROOT) }
                    .thenBy { it.first.id },
            )

            MediaSortOrder.YEAR_DESC -> scored.sortedWith(
                compareByDescending<Pair<MediaLibraryItem, Double>> { it.first.year ?: Int.MIN_VALUE }
                    .thenBy { it.first.title.lowercase(Locale.ROOT) }
                    .thenBy { it.first.id },
            )

            MediaSortOrder.RATING_DESC -> scored.sortedWith(
                compareByDescending<Pair<MediaLibraryItem, Double>> {
                    it.first.rating ?: Double.NEGATIVE_INFINITY
                }
                    .thenBy { it.first.title.lowercase(Locale.ROOT) }
                    .thenBy { it.first.id },
            )

            MediaSortOrder.RECENTLY_ADDED -> scored.sortedWith(
                compareByDescending<Pair<MediaLibraryItem, Double>> { it.first.addedAtMillis }
                    .thenBy { it.first.title.lowercase(Locale.ROOT) }
                    .thenBy { it.first.id },
            )

            MediaSortOrder.LAST_PLAYED -> scored.sortedWith(
                compareByDescending<Pair<MediaLibraryItem, Double>> {
                    it.first.lastPlayedAtMillis ?: Long.MIN_VALUE
                }
                    .thenBy { it.first.title.lowercase(Locale.ROOT) }
                    .thenBy { it.first.id },
            )
        }

        val limit = filter.limit
        val limited = when {
            limit == null -> sorted
            limit <= 0 -> emptyList()
            else -> sorted.take(limit)
        }
        return limited.map { it.first }
    }

    fun search(
        items: List<MediaLibraryItem>,
        query: String,
        genre: String? = null,
        only4k: Boolean = false,
        only3d: Boolean = false,
        onlyHdr: Boolean = false,
        type: MediaItemType? = null,
        limit: Int? = null,
    ): List<MediaLibraryItem> = filter(
        items,
        MediaLibraryFilter(
            query = query,
            genre = genre,
            only4k = only4k,
            only3d = only3d,
            onlyHdr = onlyHdr,
            type = type,
            limit = limit,
        ),
    )

    private fun matchesFacets(
        item: MediaLibraryItem,
        filter: MediaLibraryFilter,
        genreFilter: String?,
        serverFilter: String?,
    ): Boolean {
        if (filter.only4k && !item.has4k) return false
        if (filter.only3d && !item.has3d) return false
        if (filter.onlyHdr && !item.hasHdr) return false
        if (filter.type != null && item.mediaType != filter.type) return false
        if (serverFilter != null && item.serverId != serverFilter) return false
        if (genreFilter != null && item.genres.none { MediaTraits.normalizeGenre(it) == genreFilter }) {
            return false
        }
        val year = item.year
        val minYear = filter.minYear
        val maxYear = filter.maxYear
        val minRating = filter.minRating
        if (minYear != null && (year == null || year < minYear)) return false
        if (maxYear != null && (year == null || year > maxYear)) return false
        if (minRating != null && (item.rating == null || item.rating < minRating)) return false
        return true
    }

    private fun scoreItem(item: MediaLibraryItem, query: String, tokens: List<String>): Double {
        val title = item.title.trim().lowercase(Locale.ROOT)
        val series = item.seriesName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val genres = item.genres.map { MediaTraits.normalizeGenre(it) }
        val yearText = item.year?.toString().orEmpty()
        val metadataText = item.metadata.values
            .joinToString(" ") { it.trim().lowercase(Locale.ROOT) }
        val haystack = listOf(title, series, genres.joinToString(" "), yearText, metadataText)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        if (tokens.any { token -> !haystack.contains(token) }) return 0.0

        var score = 1.0
        if (title == query) {
            score += 100.0
        } else if (title.startsWith(query)) {
            score += 70.0
        } else if (title.split(WHITESPACE_REGEX).any { it.startsWith(query) }) {
            score += 60.0
        } else if (title.contains(query)) {
            score += 50.0
        }
        if (series.isNotEmpty()) {
            if (series == query) score += 30.0 else if (series.contains(query)) score += 20.0
        }
        if (genres.any { it == query }) {
            score += 15.0
        } else if (genres.any { it.contains(query) }) {
            score += 10.0
        }
        if (yearText.isNotEmpty() && yearText == query) score += 8.0
        if (metadataText.contains(query)) score += 5.0
        for (token in tokens) {
            if (title.contains(token)) score += 4.0
            if (series.contains(token)) score += 2.0
        }
        return score
    }
}

/** In-memory, observable directory that merges repeated discovery passes by id. */
class MediaServerDiscoveryStore(initial: List<DiscoveredMediaServer> = emptyList()) {
    private val _servers = MutableStateFlow<List<DiscoveredMediaServer>>(emptyList())
    val servers: StateFlow<List<DiscoveredMediaServer>> = _servers.asStateFlow()

    init {
        if (initial.isNotEmpty()) {
            upsert(initial)
        }
    }

    fun upsert(discovered: List<DiscoveredMediaServer>): List<DiscoveredMediaServer> {
        if (discovered.isNotEmpty()) {
            _servers.update { current ->
                val merged = LinkedHashMap<String, DiscoveredMediaServer>()
                for (existing in current) merged[existing.id] = existing
                for (incoming in discovered) {
                    val existing = merged[incoming.id]
                    merged[incoming.id] = if (existing == null) incoming else merge(existing, incoming)
                }
                merged.values.sortedWith(
                    compareBy<DiscoveredMediaServer> { it.kind.ordinal }
                        .thenBy { it.name.lowercase(Locale.ROOT) }
                        .thenBy { it.id },
                )
            }
        }
        return _servers.value
    }

    fun remove(id: String): Boolean {
        var removed = false
        _servers.update { current ->
            val next = current.filterNot { it.id == id }
            removed = next.size != current.size
            next
        }
        return removed
    }

    fun clear() {
        _servers.value = emptyList()
    }

    private fun merge(existing: DiscoveredMediaServer, incoming: DiscoveredMediaServer): DiscoveredMediaServer =
        incoming.copy(
            name = incoming.name.takeIf { it.isNotBlank() } ?: existing.name,
            host = incoming.host.takeIf { it.isNotBlank() } ?: existing.host,
            port = if (incoming.port > 0) incoming.port else existing.port,
            scheme = incoming.scheme.takeIf { it.isNotBlank() } ?: existing.scheme,
            path = incoming.path.takeIf { it.isNotBlank() } ?: existing.path,
            location = incoming.location?.takeIf { it.isNotBlank() } ?: existing.location,
            modelName = incoming.modelName?.takeIf { it.isNotBlank() } ?: existing.modelName,
            manufacturer = incoming.manufacturer?.takeIf { it.isNotBlank() } ?: existing.manufacturer,
            udn = incoming.udn?.takeIf { it.isNotBlank() } ?: existing.udn,
            lastSeenAtMillis = maxOf(existing.lastSeenAtMillis, incoming.lastSeenAtMillis),
            metadata = existing.metadata + incoming.metadata,
        )
}

// ── Parsing internals ───────────────────────────────────────────────────────

private data class HttpEndpoint(
    val scheme: String,
    val host: String,
    val port: Int,
    val path: String,
)

private data class XmlTag(
    val name: String,
    val attributes: Map<String, String>,
) {
    fun isNamed(expected: String): Boolean =
        name.substringAfterLast(':').equals(expected, ignoreCase = true)
}

private val MAX_AGE_REGEX = Regex("""max-age\s*=\s*(\d+)""", RegexOption.IGNORE_CASE)
private val WHITESPACE_REGEX = Regex("""\s+""")
private val TAG_REGEX = Regex("""<([A-Za-z_][A-Za-z0-9_:.\-]*)((?:\s+[^<>]*?)?)\s*/?>""")
private val ATTR_REGEX = Regex("""([A-Za-z_][A-Za-z0-9_:.\-]*)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
private val NUMERIC_ENTITY_REGEX = Regex("""&#(x?[0-9A-Fa-f]+);""")

private fun normalizeHost(host: String): String =
    host.trim().removePrefix("[").removeSuffix("]").trim()

private fun firstNonBlank(vararg values: String?): String? =
    values.firstOrNull { !it.isNullOrBlank() }?.trim()

private fun defaultServerName(kind: MediaServerKind): String = when (kind) {
    MediaServerKind.PLEX -> "Plex Media Server"
    MediaServerKind.JELLYFIN -> "Jellyfin Server"
    MediaServerKind.EMBY -> "Emby Server"
    MediaServerKind.DLNA -> "DLNA Media Server"
}

private fun buildServerId(kind: MediaServerKind, host: String, port: Int): String =
    "${kind.name.lowercase(Locale.ROOT)}:${normalizeHost(host).lowercase(Locale.ROOT)}:$port"

private fun extractUdn(usn: String?): String? {
    val value = usn?.trim().orEmpty()
    if (value.isEmpty()) return null
    val uuidIndex = value.indexOf("uuid:", ignoreCase = true)
    if (uuidIndex >= 0) {
        val rest = value.substring(uuidIndex)
        val end = rest.indexOf("::").let { if (it >= 0) it else rest.length }
        return rest.substring(0, end).trim().takeIf { it.isNotEmpty() }
    }
    return value.substringBefore("::").trim().takeIf { it.isNotEmpty() }
}

private fun parseHeaderLines(lines: List<String>): Map<String, String> {
    val headers = LinkedHashMap<String, String>()
    var currentKey: String? = null
    for (rawLine in lines) {
        val line = rawLine.trimEnd('\r')
        if (line.isEmpty()) {
            currentKey = null
            continue
        }
        if ((line.startsWith(" ") || line.startsWith("\t")) && currentKey != null) {
            headers[currentKey] = (headers[currentKey].orEmpty() + " " + line.trim()).trim()
            continue
        }
        val colon = line.indexOf(':')
        if (colon <= 0) continue
        val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) continue
        val value = line.substring(colon + 1).trim()
        val existing = headers[key]
        headers[key] = if (existing == null) value else "$existing, $value"
        currentKey = key
    }
    return headers
}

private fun parseEndpoint(rawLocation: String): HttpEndpoint? {
    val trimmed = rawLocation.trim()
    if (trimmed.isEmpty()) return null
    val normalized = if (trimmed.contains("://")) trimmed else "http://$trimmed"
    return try {
        val uri = URI(normalized)
        val scheme = uri.scheme?.trim()?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        val host = normalizeHost(uri.host.orEmpty())
        if (host.isEmpty()) return null
        val port = when {
            uri.port > 0 -> uri.port
            scheme == "https" -> 443
            else -> 80
        }
        HttpEndpoint(
            scheme = scheme,
            host = host,
            port = port,
            path = uri.rawPath?.trim().orEmpty(),
        )
    } catch (_: URISyntaxException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun parseXmlTags(body: String): List<XmlTag> {
    if (body.isBlank()) return emptyList()
    val tags = mutableListOf<XmlTag>()
    for (tagMatch in TAG_REGEX.findAll(body)) {
        val name = tagMatch.groupValues[1]
        val attrText = tagMatch.groups[2]?.value.orEmpty()
        val attributes = LinkedHashMap<String, String>()
        for (attrMatch in ATTR_REGEX.findAll(attrText)) {
            val key = attrMatch.groupValues[1]
            val rawValue = attrMatch.groups[2]?.value ?: attrMatch.groups[3]?.value ?: ""
            attributes[key] = decodeXmlEntities(rawValue)
        }
        tags += XmlTag(name, attributes)
    }
    return tags
}

private fun decodeXmlEntities(value: String): String {
    if (!value.contains('&')) return value
    val named = value
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
    if (!named.contains("&#")) return named
    return NUMERIC_ENTITY_REGEX.replace(named) { match ->
        val token = match.groupValues[1]
        val codePoint = if (token.startsWith("x", ignoreCase = true)) {
            token.substring(1).toIntOrNull(16)
        } else {
            token.toIntOrNull()
        }
        if (codePoint != null && Character.isValidCodePoint(codePoint)) {
            String(Character.toChars(codePoint))
        } else {
            match.value
        }
    }
}
