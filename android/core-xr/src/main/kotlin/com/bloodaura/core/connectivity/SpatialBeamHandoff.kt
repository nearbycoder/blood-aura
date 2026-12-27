package com.bloodaura.core.connectivity

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowSlot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URLDecoder

// ── Payload taxonomy ─────────────────────────────────────────────────────────

/** High-level classifier for an inbound QR / deep-link beam payload. */
enum class BeamPayloadKind {
    WEB_URL,
    WIFI,
    BLOOD_AURA_DEEPLINK,
    SSH,
    MOONLIGHT,
    TEL,
    MAILTO,
    GEO,
    CONTACT,
    CALENDAR,
    UNKNOWN,
}

/** Recognised web destinations that get tailored spatial panel routing. */
enum class WebProvider {
    YOUTUBE,
    PLEX,
    JELLYFIN,
    GITHUB_PR,
    BLOODXR_WORLD,
    GENERIC,
}

/** Wi-Fi security mode decoded from a `WIFI:` QR code. */
enum class WifiSecurity {
    WPA,
    WEP,
    OPEN,
    OTHER,
}

/** Routes supported by the internal `bloodaura://` scheme. */
enum class DeepLinkRoute {
    MODE,
    WORLD,
    PRESET,
    WATCHPARTY,
    UNKNOWN,
}

/**
 * A parsed, typed QR / URI payload. [raw] preserves the trimmed source text
 * (which never contains secret literals except for the Wi-Fi password, whose
 * [WifiPayload.toString] is redacted).
 */
sealed interface SpatialPayload {
    val raw: String
    val kind: BeamPayloadKind
}

/** 1. HTTP / HTTPS web URL with provider-specific metadata. */
data class WebUrlPayload(
    val url: String,
    val scheme: String,
    val host: String,
    val normalizedHost: String,
    val port: Int? = null,
    val path: String = "",
    val query: Map<String, String> = emptyMap(),
    val fragment: String = "",
    val provider: WebProvider = WebProvider.GENERIC,
    val timestampSeconds: Int? = null,
    val videoId: String? = null,
    val owner: String? = null,
    val repo: String? = null,
    val prNumber: Int? = null,
    val worldId: String? = null,
    val hasCredentials: Boolean = false,
) : SpatialPayload {
    override val raw: String get() = url
    override val kind: BeamPayloadKind get() = BeamPayloadKind.WEB_URL
}

/**
 * 2. Standard `WIFI:T:WPA;S:<ssid>;P:<pass>;H:<hidden>;;` payload.
 *
 * [toString] always redacts the passphrase so diagnostics, logs, and history
 * previews never leak Wi-Fi credentials.
 */
data class WifiPayload(
    val ssid: String,
    val password: String = "",
    val security: WifiSecurity = WifiSecurity.WPA,
    val rawSecurityType: String = "",
    val hidden: Boolean = false,
    val eapIdentity: String? = null,
    val eapAnonymousIdentity: String? = null,
    override val raw: String,
) : SpatialPayload {
    override val kind: BeamPayloadKind get() = BeamPayloadKind.WIFI

    val isOpen: Boolean get() = security == WifiSecurity.OPEN

    override fun toString(): String =
        "WifiPayload(ssid=$ssid, password=***, security=$security, " +
            "hidden=$hidden, kind=$kind)"
}

/** 3. Internal `bloodaura://` deep link. */
data class DeepLinkPayload(
    val route: DeepLinkRoute,
    val host: String,
    val pathSegments: List<String>,
    val parameters: Map<String, String>,
    override val raw: String,
) : SpatialPayload {
    override val kind: BeamPayloadKind get() = BeamPayloadKind.BLOOD_AURA_DEEPLINK

    val mode: AuraMode? get() = if (route == DeepLinkRoute.MODE) AuraMode.fromWire(pathSegments.firstOrNull()) else null

    val worldId: String? get() = if (route == DeepLinkRoute.WORLD) pathSegments.firstOrNull() else null

    val presetName: String? get() = if (route == DeepLinkRoute.PRESET) parameters["name"]?.trim()?.takeIf { it.isNotEmpty() } else null

    val room: String? get() = if (route == DeepLinkRoute.WATCHPARTY) parameters["room"]?.trim()?.takeIf { it.isNotEmpty() } else null
}

/** 4. `ssh://user@host:port` → Spatial SSH Terminal. */
data class SshPayload(
    val user: String,
    val host: String,
    val port: Int = 22,
    val hasEmbeddedPassword: Boolean = false,
    override val raw: String,
) : SpatialPayload {
    override val kind: BeamPayloadKind get() = BeamPayloadKind.SSH

    override fun toString(): String =
        "SshPayload(user=$user, host=$host, port=$port, " +
            "hasEmbeddedPassword=$hasEmbeddedPassword, raw=${if (hasEmbeddedPassword) "<redacted>" else raw})"
}

/** 5. `moonlight://host/app` → Moonlight 120 Hz client. */
data class MoonlightPayload(
    val host: String,
    val port: Int = 47989,
    val app: String? = null,
    override val raw: String,
) : SpatialPayload {
    override val kind: BeamPayloadKind get() = BeamPayloadKind.MOONLIGHT
}

/** 6a. `tel:` dialer snippet. */
data class TelPayload(
    val phoneNumber: String,
    override val raw: String,
) : SpatialPayload {
    override val kind: BeamPayloadKind get() = BeamPayloadKind.TEL
}

/** 6b. `mailto:` compose snippet. */
data class MailtoPayload(
    val address: String,
    val subject: String? = null,
    val body: String? = null,
    val cc: String? = null,
    val bcc: String? = null,
    override val raw: String,
) : SpatialPayload {
    override val kind: BeamPayloadKind get() = BeamPayloadKind.MAILTO
}

/** 6c. `geo:` map pin snippet. */
data class GeoPayload(
    val latitude: Double,
    val longitude: Double,
    val label: String? = null,
    override val raw: String,
) : SpatialPayload {
    override val kind: BeamPayloadKind get() = BeamPayloadKind.GEO
}

/** 6d. `BEGIN:VCARD` contact card snippet. */
data class ContactPayload(
    val name: String,
    val phone: String? = null,
    val email: String? = null,
    val org: String? = null,
    val title: String? = null,
    val address: String? = null,
    val note: String? = null,
    override val raw: String,
) : SpatialPayload {
    override val kind: BeamPayloadKind get() = BeamPayloadKind.CONTACT
}

/** 6e. `BEGIN:VEVENT` calendar invite snippet. */
data class CalendarPayload(
    val title: String,
    val start: String? = null,
    val end: String? = null,
    val location: String? = null,
    val description: String? = null,
    override val raw: String,
) : SpatialPayload {
    override val kind: BeamPayloadKind get() = BeamPayloadKind.CALENDAR
}

/** Anything that does not match a known beam format. */
data class UnknownPayload(
    override val raw: String,
) : SpatialPayload {
    override val kind: BeamPayloadKind get() = BeamPayloadKind.UNKNOWN
}

// ── Multi-format QR / URI classifier ─────────────────────────────────────────

/**
 * Parses QR code contents and inbound links into typed [SpatialPayload] values.
 * Parsing is pure and total: malformed input yields [UnknownPayload], never an
 * exception. Security policy lives in [BeamSecurityValidator].
 */
class SpatialPayloadParser {

    fun parse(rawInput: String): SpatialPayload {
        val raw = rawInput.trim().trim('\uFEFF')
        if (raw.isEmpty()) return UnknownPayload("")
        val lower = raw.lowercase()
        return when {
            lower.startsWith("wifi:") -> parseWifi(raw)
            lower.startsWith("bloodaura://") -> parseDeepLink(raw)
            lower.startsWith("http://") || lower.startsWith("https://") ->
                parseHttpUrl(raw) ?: UnknownPayload(raw)
            lower.startsWith("ssh://") -> parseSsh(raw) ?: UnknownPayload(raw)
            lower.startsWith("moonlight://") -> parseMoonlight(raw) ?: UnknownPayload(raw)
            lower.startsWith("tel:") -> parseTel(raw) ?: UnknownPayload(raw)
            lower.startsWith("mailto:") -> parseMailto(raw) ?: UnknownPayload(raw)
            lower.startsWith("geo:") -> parseGeo(raw) ?: UnknownPayload(raw)
            lower.startsWith("begin:vcard") -> parseVCard(raw) ?: UnknownPayload(raw)
            lower.startsWith("begin:vevent") || lower.startsWith("begin:vcalendar") ->
                parseCalendar(raw) ?: UnknownPayload(raw)
            else -> UnknownPayload(raw)
        }
    }

    // ── Wi-Fi ────────────────────────────────────────────────────────────

    private fun parseWifi(raw: String): SpatialPayload {
        val body = raw.substringAfter(':')
        val records = splitUnescaped(body, ';')
        val fields = LinkedHashMap<String, String>()
        for (record in records) {
            if (record.isEmpty()) continue
            val colon = record.indexOf(':')
            if (colon <= 0) continue
            val key = record.substring(0, colon).trim().uppercase()
            val value = unescapeWifi(record.substring(colon + 1))
            if (key.isNotEmpty()) fields[key] = value
        }
        val securityType = fields["T"].orEmpty()
        val hiddenRaw = fields["H"].orEmpty().trim().lowercase()
        return WifiPayload(
            ssid = fields["S"].orEmpty(),
            password = fields["P"].orEmpty(),
            security = classifyWifiSecurity(securityType),
            rawSecurityType = securityType,
            hidden = hiddenRaw == "true" || hiddenRaw == "1" || hiddenRaw == "yes",
            eapIdentity = fields["I"]?.takeIf { it.isNotEmpty() },
            eapAnonymousIdentity = fields["A"]?.takeIf { it.isNotEmpty() },
            raw = raw,
        )
    }

    private fun classifyWifiSecurity(rawType: String): WifiSecurity {
        val type = rawType.trim().uppercase()
        return when {
            type.isEmpty() || type == "NOPASS" || type == "OPEN" -> WifiSecurity.OPEN
            type.contains("WEP") -> WifiSecurity.WEP
            type.contains("WPA") || type.contains("SAE") || type.contains("PSK") || type.contains("EAP") ->
                WifiSecurity.WPA
            else -> WifiSecurity.OTHER
        }
    }

    private fun unescapeWifi(value: String): String {
        if ('\\' !in value) return value
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                sb.append(value[i + 1])
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    // ── bloodaura:// deep links ─────────────────────────────────────────

    private fun parseDeepLink(raw: String): SpatialPayload {
        val body = raw.substring("bloodaura://".length)
        val withoutFragment = body.substringBefore('#')
        val queryIndex = withoutFragment.indexOf('?')
        val pathPart = if (queryIndex >= 0) withoutFragment.substring(0, queryIndex) else withoutFragment
        val queryPart = if (queryIndex >= 0) withoutFragment.substring(queryIndex + 1) else ""
        val segments = pathPart.split('/')
            .filter { it.isNotEmpty() }
            .map { percentDecode(it, plusAsSpace = false) }
        val host = segments.firstOrNull()?.lowercase().orEmpty()
        val rest = segments.drop(1)
        val params = parseQuery(queryPart)
        val route = when {
            host == "mode" && rest.size == 1 -> DeepLinkRoute.MODE
            host == "world" && rest.size == 1 -> DeepLinkRoute.WORLD
            host == "preset" && rest.size == 1 && rest[0].equals("load", ignoreCase = true) ->
                DeepLinkRoute.PRESET
            host == "watchparty" && rest.size == 1 && rest[0].equals("join", ignoreCase = true) ->
                DeepLinkRoute.WATCHPARTY
            else -> DeepLinkRoute.UNKNOWN
        }
        return DeepLinkPayload(
            route = route,
            host = host,
            pathSegments = rest,
            parameters = params,
            raw = raw,
        )
    }

    // ── HTTP / HTTPS ────────────────────────────────────────────────────

    private fun parseHttpUrl(raw: String): WebUrlPayload? {
        val schemeEnd = raw.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = raw.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return null
        val rest = raw.substring(schemeEnd + 3)
        if (rest.isEmpty()) return null
        if (rest.any { it.isWhitespace() || it.isISOControl() }) return null

        val hashIndex = rest.indexOf('#')
        val beforeFragment = if (hashIndex >= 0) rest.substring(0, hashIndex) else rest
        val fragment = if (hashIndex >= 0) rest.substring(hashIndex + 1) else ""
        val queryIndex = beforeFragment.indexOf('?')
        val authorityAndPath = if (queryIndex >= 0) beforeFragment.substring(0, queryIndex) else beforeFragment
        val queryPart = if (queryIndex >= 0) beforeFragment.substring(queryIndex + 1) else ""
        val slashIndex = authorityAndPath.indexOf('/')
        val authority = if (slashIndex >= 0) authorityAndPath.substring(0, slashIndex) else authorityAndPath
        val path = if (slashIndex >= 0) authorityAndPath.substring(slashIndex) else ""
        if (authority.isEmpty()) return null

        val hasCredentials = authority.contains('@')
        val hostPort = authority.substringAfterLast('@')
        val (host, port) = splitHostPort(hostPort) ?: return null
        val normalizedHost = stripWww(host)
        val query = parseQuery(queryPart)
        val segments = path.split('/')
            .filter { it.isNotEmpty() }
            .map { percentDecode(it, plusAsSpace = false) }

        var provider = WebProvider.GENERIC
        var timestampSeconds: Int? = null
        var videoId: String? = null
        var owner: String? = null
        var repo: String? = null
        var prNumber: Int? = null
        var worldId: String? = null

        when {
            isYouTubeHost(normalizedHost) -> {
                provider = WebProvider.YOUTUBE
                videoId = extractYouTubeVideoId(normalizedHost, segments, query)
                timestampSeconds = extractYouTubeTimestamp(query, fragment)
            }

            isPlexHost(normalizedHost) || (path.startsWith("/web/index.html") && raw.contains("#!/server")) -> {
                provider = WebProvider.PLEX
            }

            normalizedHost.contains("jellyfin") || path.contains("/jellyfin", ignoreCase = true) -> {
                provider = WebProvider.JELLYFIN
            }

            normalizedHost == "github.com" && segments.size >= 4 &&
                segments[2].equals("pull", ignoreCase = true) -> {
                val number = segments[3].toIntOrNull()
                if (number != null && number > 0) {
                    provider = WebProvider.GITHUB_PR
                    owner = segments[0]
                    repo = segments[1]
                    prNumber = number
                }
            }

            isBloodXrHost(normalizedHost) -> {
                provider = WebProvider.BLOODXR_WORLD
                worldId = extractBloodXrWorldId(segments, query)
            }
        }

        return WebUrlPayload(
            url = raw,
            scheme = scheme,
            host = host,
            normalizedHost = normalizedHost,
            port = port,
            path = path,
            query = query,
            fragment = fragment,
            provider = provider,
            timestampSeconds = timestampSeconds,
            videoId = videoId,
            owner = owner,
            repo = repo,
            prNumber = prNumber,
            worldId = worldId,
            hasCredentials = hasCredentials,
        )
    }

    private fun isYouTubeHost(normalizedHost: String): Boolean =
        normalizedHost == "youtube.com" ||
            normalizedHost == "m.youtube.com" ||
            normalizedHost == "music.youtube.com" ||
            normalizedHost == "youtube-nocookie.com" ||
            normalizedHost == "youtu.be"

    private fun extractYouTubeVideoId(
        normalizedHost: String,
        segments: List<String>,
        query: Map<String, String>,
    ): String? {
        if (normalizedHost == "youtu.be") {
            return segments.firstOrNull()?.takeIf { it.isNotBlank() }
        }
        query["v"]?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        if (segments.size >= 2 && segments[0].lowercase() in setOf("shorts", "embed", "live", "v")) {
            return segments[1].takeIf { it.isNotBlank() }
        }
        return null
    }

    private fun extractYouTubeTimestamp(query: Map<String, String>, fragment: String): Int? {
        for (key in listOf("t", "start", "time_continue")) {
            parseTimeToken(query[key])?.let { return it }
        }
        if (fragment.isNotBlank()) {
            val fragmentParams = parseQuery(fragment)
            for (key in listOf("t", "start")) {
                parseTimeToken(fragmentParams[key])?.let { return it }
            }
            if (!fragment.contains('=')) parseTimeToken(fragment)?.let { return it }
        }
        return null
    }

    private fun parseTimeToken(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val token = raw.trim().lowercase()
        if (token.all { it.isDigit() }) {
            return token.toLongOrNull()?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
        }
        if (token.contains(':') && !token.any { it.isLetter() }) {
            val parts = token.split(':')
            if (parts.size !in 2..3) return null
            if (parts.any { it.isEmpty() || !it.all(Char::isDigit) }) return null
            val nums = parts.map { it.toLongOrNull() ?: return null }
            val total = when (nums.size) {
                2 -> nums[0] * 60 + nums[1]
                else -> nums[0] * 3600 + nums[1] * 60 + nums[2]
            }
            return total.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
        }
        val match = UNIT_TIME_PATTERN.matchEntire(token) ?: return null
        val groups = match.groupValues
        if (groups.drop(1).all { it.isEmpty() }) return null
        val hours = groups[1].ifEmpty { "0" }.toLongOrNull() ?: return null
        val minutes = groups[2].ifEmpty { "0" }.toLongOrNull() ?: return null
        val seconds = groups[3].ifEmpty { "0" }.toLongOrNull() ?: return null
        val total = hours * 3600 + minutes * 60 + seconds
        return total.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
    }

    private fun isPlexHost(normalizedHost: String): Boolean =
        normalizedHost == "plex.tv" ||
            normalizedHost.endsWith(".plex.tv") ||
            normalizedHost.endsWith(".plex.direct")

    private fun isBloodXrHost(normalizedHost: String): Boolean =
        normalizedHost == "bloodxr.com" || normalizedHost.endsWith(".bloodxr.com")

    private fun extractBloodXrWorldId(segments: List<String>, query: Map<String, String>): String? {
        val markers = setOf("world", "worlds", "w")
        val markerIndex = segments.indexOfFirst { it.lowercase() in markers }
        if (markerIndex >= 0 && markerIndex + 1 < segments.size) {
            return segments[markerIndex + 1].takeIf { it.isNotBlank() }
        }
        if (segments.size == 1) {
            val only = segments[0]
            if (only.lowercase() !in setOf("play", "explore", "docs", "worlds", "world")) {
                return only.takeIf { it.isNotBlank() }
            }
        }
        return (query["world"] ?: query["id"])?.trim()?.takeIf { it.isNotBlank() }
    }

    // ── SSH / Moonlight ─────────────────────────────────────────────────

    private fun parseSsh(raw: String): SshPayload? {
        val rest = raw.substring("ssh://".length)
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) return null
        val userInfo = if (authority.contains('@')) authority.substringBeforeLast('@') else null
        val hostPort = authority.substringAfterLast('@')
        val user = userInfo?.substringBefore(':')?.let { percentDecode(it, false) }.orEmpty()
        val passwordPart = userInfo?.substringAfter(':', "")
        val hasEmbeddedPassword = userInfo != null && userInfo.contains(':') && !passwordPart.isNullOrEmpty()
        val (host, port) = splitHostPort(hostPort) ?: return null
        if (host.isEmpty()) return null
        return SshPayload(
            user = user,
            host = host,
            port = port ?: 22,
            hasEmbeddedPassword = hasEmbeddedPassword,
            raw = raw,
        )
    }

    private fun parseMoonlight(raw: String): MoonlightPayload? {
        val rest = raw.substring("moonlight://".length)
        val authorityAndPath = rest.substringBefore('?').substringBefore('#')
        val slashIndex = authorityAndPath.indexOf('/')
        val authority = if (slashIndex >= 0) authorityAndPath.substring(0, slashIndex) else authorityAndPath
        val path = if (slashIndex >= 0) authorityAndPath.substring(slashIndex + 1) else ""
        if (authority.isEmpty()) return null
        val (host, port) = splitHostPort(authority) ?: return null
        if (host.isEmpty()) return null
        val app = path.split('/')
            .firstOrNull { it.isNotBlank() }
            ?.let { percentDecode(it, false) }
        return MoonlightPayload(
            host = host,
            port = port ?: 47989,
            app = app,
            raw = raw,
        )
    }

    // ── tel / mailto / geo ──────────────────────────────────────────────

    private fun parseTel(raw: String): TelPayload? {
        val value = percentDecode(
            raw.substring("tel:".length).substringBefore('?').substringBefore('#').trim(),
            plusAsSpace = false,
        )
        if (value.isEmpty()) return null
        if (!TEL_PATTERN.matches(value)) return null
        if (value.count { it.isDigit() } < 1) return null
        return TelPayload(phoneNumber = value, raw = raw)
    }

    private fun parseMailto(raw: String): MailtoPayload? {
        val rest = raw.substring("mailto:".length)
        val queryIndex = rest.indexOf('?')
        val addressPart = if (queryIndex >= 0) rest.substring(0, queryIndex) else rest
        val queryPart = if (queryIndex >= 0) rest.substring(queryIndex + 1).substringBefore('#') else ""
        val address = percentDecode(addressPart.trim(), plusAsSpace = false)
        if (address.isEmpty() || !address.contains('@')) return null
        val params = parseQuery(queryPart)
        return MailtoPayload(
            address = address,
            subject = params["subject"],
            body = params["body"],
            cc = params["cc"],
            bcc = params["bcc"],
            raw = raw,
        )
    }

    private fun parseGeo(raw: String): GeoPayload? {
        val rest = raw.substring("geo:".length)
        val queryIndex = rest.indexOf('?')
        val coordsPart = if (queryIndex >= 0) rest.substring(0, queryIndex) else rest
        val queryPart = if (queryIndex >= 0) rest.substring(queryIndex + 1).substringBefore('#') else ""
        val coords = coordsPart.split(',')
        if (coords.size !in 2..3) return null
        val lat = coords[0].trim().toDoubleOrNull() ?: return null
        val lng = coords[1].trim().toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        val params = parseQuery(queryPart)
        val label = (params["q"] ?: params["label"])?.trim()?.takeIf { it.isNotEmpty() }
        return GeoPayload(latitude = lat, longitude = lng, label = label, raw = raw)
    }

    // ── vCard / iCalendar ───────────────────────────────────────────────

    private fun parseVCard(raw: String): ContactPayload? {
        val lines = unfoldLines(raw)
        if (lines.none { it.trim().equals("BEGIN:VCARD", ignoreCase = true) }) return null
        if (lines.none { it.trim().equals("END:VCARD", ignoreCase = true) }) return null

        var fn: String? = null
        var structuredName: String? = null
        var phone: String? = null
        var email: String? = null
        var org: String? = null
        var title: String? = null
        var address: String? = null
        var note: String? = null

        for (line in lines) {
            if (line.isBlank()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val left = line.substring(0, colon)
            val rawValue = line.substring(colon + 1)
            val prop = left.substringBefore(';').substringAfterLast('.').trim().uppercase()
            when (prop) {
                "FN" -> if (fn == null) fn = unescapeText(rawValue).trim()
                "N" -> if (structuredName == null) structuredName = formatStructuredName(rawValue)
                "TEL" -> if (phone == null) phone = unescapeText(rawValue).trim()
                "EMAIL" -> if (email == null) email = unescapeText(rawValue).trim()
                "ORG" -> if (org == null) org = splitUnescaped(rawValue, ';').joinToString(" ") { unescapeText(it).trim() }.trim()
                "TITLE" -> if (title == null) title = unescapeText(rawValue).trim()
                "ADR" -> if (address == null) address = splitUnescaped(rawValue, ';').joinToString(" ") { unescapeText(it).trim() }.trim()
                "NOTE" -> if (note == null) note = unescapeText(rawValue).trim()
            }
        }

        val name = fn?.takeIf { it.isNotEmpty() }
            ?: structuredName?.takeIf { it.isNotEmpty() }
            ?: email?.takeIf { it.isNotEmpty() }
            ?: phone?.takeIf { it.isNotEmpty() }
            ?: org?.takeIf { it.isNotEmpty() }
            ?: "Unnamed Contact"

        return ContactPayload(
            name = name,
            phone = phone?.takeIf { it.isNotEmpty() },
            email = email?.takeIf { it.isNotEmpty() },
            org = org?.takeIf { it.isNotEmpty() },
            title = title?.takeIf { it.isNotEmpty() },
            address = address?.takeIf { it.isNotEmpty() },
            note = note?.takeIf { it.isNotEmpty() },
            raw = raw,
        )
    }

    private fun formatStructuredName(rawValue: String): String? {
        val parts = splitUnescaped(rawValue, ';').map { unescapeText(it).trim() }
        val family = parts.getOrNull(0).orEmpty()
        val given = parts.getOrNull(1).orEmpty()
        return listOf(given, family).filter { it.isNotEmpty() }.joinToString(" ").takeIf { it.isNotEmpty() }
    }

    private fun parseCalendar(raw: String): CalendarPayload? {
        val lines = unfoldLines(raw)
        if (lines.none { it.trim().equals("BEGIN:VEVENT", ignoreCase = true) }) return null

        var inEvent = false
        var title: String? = null
        var start: String? = null
        var end: String? = null
        var location: String? = null
        var description: String? = null
        var sawEvent = false

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.equals("BEGIN:VEVENT", ignoreCase = true)) {
                inEvent = true
                sawEvent = true
                continue
            }
            if (trimmed.equals("END:VEVENT", ignoreCase = true)) {
                inEvent = false
                continue
            }
            if (!inEvent || trimmed.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val left = line.substring(0, colon)
            val rawValue = line.substring(colon + 1)
            val prop = left.substringBefore(';').substringAfterLast('.').trim().uppercase()
            when (prop) {
                "SUMMARY" -> if (title == null) title = unescapeText(rawValue).trim()
                "DTSTART" -> if (start == null) start = unescapeText(rawValue).trim()
                "DTEND" -> if (end == null) end = unescapeText(rawValue).trim()
                "LOCATION" -> if (location == null) location = unescapeText(rawValue).trim()
                "DESCRIPTION" -> if (description == null) description = unescapeText(rawValue).trim()
            }
        }
        if (!sawEvent) return null

        return CalendarPayload(
            title = title?.takeIf { it.isNotEmpty() } ?: "Untitled Event",
            start = start?.takeIf { it.isNotEmpty() },
            end = end?.takeIf { it.isNotEmpty() },
            location = location?.takeIf { it.isNotEmpty() },
            description = description?.takeIf { it.isNotEmpty() },
            raw = raw,
        )
    }

    // ── Shared parsing helpers ──────────────────────────────────────────

    private fun splitHostPort(rawHostPort: String): Pair<String, Int?>? {
        if (rawHostPort.isEmpty()) return null
        if (rawHostPort.startsWith("[")) {
            val close = rawHostPort.indexOf(']')
            if (close <= 1) return null
            val host = normalizeHost(rawHostPort.substring(1, close)) ?: return null
            val rest = rawHostPort.substring(close + 1)
            val port = when {
                rest.isEmpty() -> null
                rest.startsWith(":") -> parsePort(rest.substring(1)) ?: return null
                else -> return null
            }
            return host to port
        }
        val firstColon = rawHostPort.indexOf(':')
        if (firstColon >= 0) {
            if (rawHostPort.indexOf(':', firstColon + 1) >= 0) return null
            val host = normalizeHost(rawHostPort.substring(0, firstColon)) ?: return null
            val port = parsePort(rawHostPort.substring(firstColon + 1)) ?: return null
            return host to port
        }
        val host = normalizeHost(rawHostPort) ?: return null
        return host to null
    }

    private fun parsePort(text: String): Int? {
        if (text.isEmpty() || text.length > 5 || !text.all { it.isDigit() }) return null
        val port = text.toIntOrNull() ?: return null
        return port.takeIf { it in 1..65535 }
    }

    private fun normalizeHost(rawHost: String): String? {
        var host = rawHost.trim().lowercase()
        if (host.endsWith(".")) host = host.dropLast(1)
        if (host.isEmpty() || host.length > 253) return null
        if (host.startsWith('.') || host.endsWith('.') || host.contains("..")) return null
        if (host.any { it.isWhitespace() || it.isISOControl() || it in "/?#@\\" }) return null
        val allowed = host.all {
            it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' || it == ':'
        }
        return host.takeIf { allowed }
    }

    private fun stripWww(host: String): String =
        if (host.startsWith("www.") && host.length > 4) host.substring(4) else host

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val equals = part.indexOf('=')
            val rawKey = if (equals >= 0) part.substring(0, equals) else part
            val rawValue = if (equals >= 0) part.substring(equals + 1) else ""
            val key = percentDecode(rawKey, plusAsSpace = true).lowercase()
            if (key.isNotEmpty() && key !in result) {
                result[key] = percentDecode(rawValue, plusAsSpace = true)
            }
        }
        return result
    }

    private fun percentDecode(value: String, plusAsSpace: Boolean): String {
        if ('%' !in value && !(plusAsSpace && '+' in value)) return value
        val normalized = if (plusAsSpace) value else value.replace("+", "%2B")
        return try {
            URLDecoder.decode(normalized, "UTF-8")
        } catch (_: Exception) {
            value
        }
    }

    private fun splitUnescaped(value: String, delimiter: Char): List<String> {
        val parts = ArrayList<String>()
        val current = StringBuilder()
        var escaped = false
        for (c in value) {
            when {
                escaped -> {
                    current.append(c)
                    escaped = false
                }
                c == '\\' -> {
                    current.append(c)
                    escaped = true
                }
                c == delimiter -> {
                    parts.add(current.toString())
                    current.clear()
                }
                else -> current.append(c)
            }
        }
        parts.add(current.toString())
        return parts
    }

    private fun unfoldLines(raw: String): List<String> {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        val result = ArrayList<String>()
        for (line in normalized.split('\n')) {
            if ((line.startsWith(" ") || line.startsWith("\t")) && result.isNotEmpty()) {
                result[result.size - 1] = result[result.size - 1] + line.substring(1)
            } else {
                result.add(line)
            }
        }
        return result
    }

    private fun unescapeText(value: String): String {
        if ('\\' !in value) return value
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                when (val next = value[i + 1]) {
                    'n', 'N' -> sb.append('\n')
                    else -> sb.append(next)
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private companion object {
        val UNIT_TIME_PATTERN = Regex("""^(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?$""")
        val TEL_PATTERN = Regex("""^[+0-9().*#;\- ]+$""")
    }
}

// ── Security & phishing guard ────────────────────────────────────────────────

enum class BeamRiskLevel {
    SAFE,
    WARNING,
    BLOCKED,
}

/**
 * Result of inspecting one [SpatialPayload]. [allowed] is false only for hard
 * blocks; [requiresConfirmation] demands an explicit user tap before executing
 * Wi-Fi joins, external deep links, or suspicious destinations.
 */
data class BeamSecurityAssessment(
    val allowed: Boolean,
    val riskLevel: BeamRiskLevel,
    val requiresConfirmation: Boolean,
    val blocks: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
) {
    val isBlocked: Boolean get() = !allowed
    val isSafe: Boolean get() = allowed && riskLevel == BeamRiskLevel.SAFE && !requiresConfirmation
    val reasons: List<String> get() = blocks + warnings
}

/**
 * Blocks script/data/file injection, oversized or malformed payloads, and
 * embedded-credential SSH links; flags IDN/punycode and lookalike domains; and
 * enforces explicit confirmation for Wi-Fi and external deep links.
 */
class BeamSecurityValidator(
    private val parser: SpatialPayloadParser = SpatialPayloadParser(),
) {

    fun validate(raw: String): BeamSecurityAssessment {
        val trimmed = raw.trim().trim('\uFEFF')
        return validate(trimmed, parser.parse(trimmed))
    }

    fun validate(payload: SpatialPayload): BeamSecurityAssessment = validate(payload.raw, payload)

    fun isBlocked(raw: String): Boolean = !validate(raw).allowed

    fun validate(raw: String, payload: SpatialPayload): BeamSecurityAssessment {
        val blocks = ArrayList<String>()
        val warnings = ArrayList<String>()
        var requiresConfirmation = false
        val trimmed = raw.trim().trim('\uFEFF')

        if (trimmed.isEmpty()) {
            blocks.add("Empty payload")
        }
        if (raw.length > MAX_URI_LENGTH) {
            blocks.add("Payload length ${raw.length} exceeds maximum of $MAX_URI_LENGTH characters")
        }
        if (raw.indexOf('\u0000') >= 0) {
            blocks.add("Payload contains null bytes")
        }

        val compact = trimmed.filterNot { it.isWhitespace() || it.isISOControl() }.lowercase()
        for ((prefix, reason) in DANGEROUS_SCHEMES) {
            if (compact.startsWith(prefix)) {
                blocks.add(reason)
            }
        }

        val multiline = payload is ContactPayload || payload is CalendarPayload
        if (trimmed.any { it.isISOControl() && it != '\n' && it != '\r' && it != '\t' }) {
            blocks.add("Payload contains control characters")
        } else if (!multiline && trimmed.any { it == '\n' || it == '\r' || it == '\t' }) {
            blocks.add("Single-line URI payload contains line breaks")
        }

        when (payload) {
            is WifiPayload -> {
                requiresConfirmation = true
                if (payload.ssid.isBlank()) blocks.add("Wi-Fi SSID is missing")
                if (payload.ssid.any { it.isISOControl() }) blocks.add("Wi-Fi SSID contains control characters")
                when (payload.security) {
                    WifiSecurity.OPEN -> warnings.add("Open Wi-Fi network has no encryption")
                    WifiSecurity.WEP -> warnings.add("Legacy WEP encryption is insecure")
                    WifiSecurity.OTHER -> warnings.add("Unrecognized Wi-Fi security type; verify before joining")
                    WifiSecurity.WPA -> Unit
                }
                if (payload.hidden) warnings.add("Hidden Wi-Fi network")
                if (!payload.isOpen && payload.password.isEmpty()) {
                    warnings.add("Secured Wi-Fi network has no password in the QR code")
                }
            }

            is WebUrlPayload -> {
                val (webBlocks, webWarnings, confirm) = inspectWebUrl(payload)
                blocks.addAll(webBlocks)
                warnings.addAll(webWarnings)
                if (confirm) requiresConfirmation = true
            }

            is DeepLinkPayload -> {
                when (payload.route) {
                    DeepLinkRoute.MODE -> {
                        if (payload.mode == null) {
                            blocks.add("Unknown Aura mode: ${payload.pathSegments.firstOrNull().orEmpty()}")
                        }
                    }

                    DeepLinkRoute.WORLD -> {
                        val id = payload.worldId.orEmpty()
                        if (id.isBlank()) blocks.add("Missing Blood XR world id")
                        else if (!ID_PATTERN.matches(id)) blocks.add("Invalid Blood XR world id")
                    }

                    DeepLinkRoute.PRESET -> {
                        val name = payload.presetName.orEmpty()
                        if (name.isBlank()) blocks.add("Missing workspace preset name")
                        else if (name.length > 64) blocks.add("Workspace preset name is too long")
                    }

                    DeepLinkRoute.WATCHPARTY -> {
                        val room = payload.room.orEmpty()
                        if (room.isBlank()) blocks.add("Missing watch party room code")
                        else if (!ROOM_PATTERN.matches(room)) blocks.add("Invalid watch party room code")
                    }

                    DeepLinkRoute.UNKNOWN -> {
                        if (payload.host.equals("auth", ignoreCase = true)) {
                            blocks.add("Authentication deep links cannot be opened from a beam")
                        } else {
                            blocks.add("Unsupported bloodaura:// route")
                        }
                    }
                }
            }

            is SshPayload -> {
                requiresConfirmation = true
                if (payload.hasEmbeddedPassword) {
                    blocks.add("SSH URL must not contain embedded passwords")
                }
                if (payload.host.isBlank()) blocks.add("SSH host is missing")
            }

            is MoonlightPayload -> {
                requiresConfirmation = true
                if (payload.host.isBlank()) blocks.add("Moonlight host is missing")
            }

            is TelPayload -> {
                requiresConfirmation = true
            }

            is MailtoPayload -> {
                requiresConfirmation = true
            }

            is GeoPayload -> {
                requiresConfirmation = true
            }

            is ContactPayload -> {
                requiresConfirmation = true
            }

            is CalendarPayload -> {
                requiresConfirmation = true
            }

            is UnknownPayload -> {
                blocks.add("Unrecognized or unsupported payload")
            }
        }

        val distinctBlocks = blocks.distinct()
        val distinctWarnings = warnings.distinct()
        val riskLevel = when {
            distinctBlocks.isNotEmpty() -> BeamRiskLevel.BLOCKED
            distinctWarnings.isNotEmpty() || requiresConfirmation -> BeamRiskLevel.WARNING
            else -> BeamRiskLevel.SAFE
        }
        return BeamSecurityAssessment(
            allowed = distinctBlocks.isEmpty(),
            riskLevel = riskLevel,
            requiresConfirmation = distinctBlocks.isEmpty() && requiresConfirmation,
            blocks = distinctBlocks,
            warnings = distinctWarnings,
        )
    }

    private fun inspectWebUrl(payload: WebUrlPayload): Triple<List<String>, List<String>, Boolean> {
        val blocks = ArrayList<String>()
        val warnings = ArrayList<String>()
        var confirm = false

        if (payload.hasCredentials) {
            warnings.add("URL embeds credentials; verify the destination before opening")
            confirm = true
        }
        if (payload.scheme == "http") {
            warnings.add("Insecure HTTP connection (no TLS)")
        }

        val host = payload.normalizedHost
        val rawHost = payload.host
        if (host.isBlank()) blocks.add("URL host is missing")

        val hasNonAscii = rawHost.any { it.code > 127 }
        val hasPunycode = rawHost.contains("xn--")
        if (hasNonAscii || hasPunycode) {
            warnings.add("Internationalized or punycode domain; verify it is not a lookalike")
            confirm = true
        }

        val trusted = TRUSTED_DOMAINS.firstOrNull { host == it || host.endsWith(".$it") }
        if (trusted == null) {
            val skeleton = homographSkeleton(host)
            val leet = leetNormalize(host)
            val skeletonMatchesTrusted = hasNonAscii && TRUSTED_DOMAINS.any { it == skeleton || it == leet }
            val lookalike = TRUSTED_DOMAINS.firstOrNull { domain ->
                domain == skeleton ||
                    domain == leet ||
                    editDistanceAtMostOne(host, domain) ||
                    editDistanceAtMostOne(leet, domain)
            }
            if (skeletonMatchesTrusted || lookalike != null) {
                val brand = lookalike ?: TRUSTED_DOMAINS.first { it == skeleton || it == leet }
                warnings.add("Domain \"$host\" resembles trusted domain \"$brand\" — possible lookalike")
                confirm = true
            } else {
                val embeddedBrand = TRUSTED_DOMAINS.firstOrNull { domain ->
                    host.contains(domain) && !host.endsWith(domain)
                }
                if (embeddedBrand != null) {
                    warnings.add("Trusted brand \"$embeddedBrand\" appears inside another domain — verify destination")
                    confirm = true
                }
            }
        }
        return Triple(blocks, warnings, confirm)
    }

    companion object {
        const val MAX_URI_LENGTH: Int = 4096

        val TRUSTED_DOMAINS: List<String> = listOf(
            "bloodxr.com",
            "youtube.com",
            "youtu.be",
            "github.com",
            "plex.tv",
            "jellyfin.org",
            "google.com",
            "netflix.com",
            "spotify.com",
            "apple.com",
            "microsoft.com",
            "paypal.com",
            "amazon.com",
            "twitch.tv",
            "discord.com",
        )

        private val DANGEROUS_SCHEMES: List<Pair<String, String>> = listOf(
            "javascript:" to "Blocked dangerous scheme: javascript:",
            "data:" to "Blocked dangerous scheme: data: (including data:text/html)",
            "file:" to "Blocked local file access: file:///",
            "vbscript:" to "Blocked dangerous scheme: vbscript:",
            "blob:" to "Blocked dangerous scheme: blob:",
            "intent:" to "Blocked implicit Android intent URI",
            "content:" to "Blocked local content provider URI",
            "jar:" to "Blocked dangerous scheme: jar:",
            "view-source:" to "Blocked dangerous scheme: view-source:",
            "about:" to "Blocked dangerous scheme: about:",
        )

        private val CONFUSABLES: Map<Char, Char> = mapOf(
            'а' to 'a', 'е' to 'e', 'о' to 'o', 'р' to 'p', 'с' to 'c', 'у' to 'y', 'х' to 'x',
            'і' to 'i', 'ј' to 'j', 'ѕ' to 's', 'ԁ' to 'd', 'ԛ' to 'q', 'ԝ' to 'w',
            'α' to 'a', 'β' to 'b', 'ε' to 'e', 'ι' to 'i', 'κ' to 'k', 'ν' to 'v', 'ο' to 'o',
            'ρ' to 'p', 'τ' to 't', 'υ' to 'u', 'χ' to 'x',
            'ı' to 'i', 'ł' to 'l', 'ƅ' to 'b', 'ʏ' to 'y',
        )

        private val LEET_MAP: Map<Char, Char> = mapOf(
            '0' to 'o',
            '1' to 'l',
            '3' to 'e',
            '4' to 'a',
            '5' to 's',
            '7' to 't',
            '8' to 'b',
            '9' to 'g',
        )

        private val ID_PATTERN = Regex("""^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$""")
        private val ROOM_PATTERN = Regex("""^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$""")

        internal fun homographSkeleton(host: String): String = buildString(host.length) {
            for (c in host.lowercase()) append(CONFUSABLES[c] ?: c)
        }

        internal fun leetNormalize(host: String): String = buildString(host.length) {
            for (c in host.lowercase()) append(LEET_MAP[c] ?: c)
        }

        internal fun editDistanceAtMostOne(a: String, b: String): Boolean {
            if (a == b) return true
            if (kotlin.math.abs(a.length - b.length) > 1) return false
            return if (a.length == b.length) {
                var mismatches = 0
                for (i in a.indices) {
                    if (a[i] != b[i] && ++mismatches > 1) return false
                }
                mismatches == 1
            } else {
                val shorter = if (a.length < b.length) a else b
                val longer = if (a.length < b.length) b else a
                var i = 0
                var j = 0
                var skipped = false
                while (i < shorter.length && j < longer.length) {
                    if (shorter[i] == longer[j]) {
                        i++
                        j++
                    } else {
                        if (skipped) return false
                        skipped = true
                        j++
                    }
                }
                true
            }
        }
    }
}

// ── Payload → AuraCommand routing ────────────────────────────────────────────

/** Maps safe, parsed beam payloads to spatial workspace protocol commands. */
object SpatialBeamCommandMapper {
    fun map(payload: SpatialPayload): List<AuraCommand> = when (payload) {
        is WebUrlPayload -> when (payload.provider) {
            WebProvider.YOUTUBE -> listOf(
                SwitchModeCommand(AuraMode.IMAX_CINEMA),
                OpenAppCommand(
                    target = payload.url,
                    kind = WindowKind.MEDIA_PLAYER,
                    slot = WindowSlot.CENTER,
                    aspectRatio = 16f / 9f,
                ),
            )

            WebProvider.PLEX, WebProvider.JELLYFIN -> listOf(
                OpenAppCommand(
                    target = payload.url,
                    kind = WindowKind.MEDIA_PLAYER,
                    slot = WindowSlot.CENTER,
                    aspectRatio = 16f / 9f,
                ),
            )

            WebProvider.GITHUB_PR -> listOf(
                OpenAppCommand(
                    target = payload.url,
                    kind = WindowKind.WEB_PANEL,
                    slot = WindowSlot.LEFT,
                ),
            )

            WebProvider.BLOODXR_WORLD -> listOf(
                LaunchBloodXrWorldCommand(
                    worldId = payload.worldId?.takeIf { it.isNotBlank() } ?: "aura-hub",
                    immersive = true,
                ),
            )

            WebProvider.GENERIC -> listOf(
                OpenAppCommand(
                    target = payload.url,
                    kind = WindowKind.WEB_PANEL,
                    slot = WindowSlot.AUTO,
                ),
            )
        }

        is DeepLinkPayload -> when (payload.route) {
            DeepLinkRoute.MODE -> payload.mode?.let { listOf(SwitchModeCommand(it)) } ?: emptyList()

            DeepLinkRoute.WORLD -> payload.worldId?.takeIf { it.isNotBlank() }?.let {
                listOf(LaunchBloodXrWorldCommand(worldId = it, immersive = true))
            } ?: emptyList()

            DeepLinkRoute.PRESET -> payload.presetName?.takeIf { it.isNotBlank() }?.let {
                listOf(LoadWorkspaceSnapshotCommand(snapshotName = it))
            } ?: emptyList()

            DeepLinkRoute.WATCHPARTY -> payload.room?.takeIf { it.isNotBlank() }?.let { room ->
                listOf(
                    SwitchModeCommand(AuraMode.SPATIAL_PARTY),
                    OpenAppCommand(
                        target = "bloodaura://watchparty/join?room=$room",
                        kind = WindowKind.ANDROID_APP,
                        slot = WindowSlot.CENTER,
                    ),
                )
            } ?: emptyList()

            DeepLinkRoute.UNKNOWN -> emptyList()
        }

        is SshPayload -> listOf(
            SwitchModeCommand(AuraMode.COMMAND_CENTER),
            OpenAppCommand(
                target = "spatial_ssh",
                kind = WindowKind.ANDROID_APP,
                slot = WindowSlot.CENTER,
            ),
        )

        is MoonlightPayload -> listOf(
            SwitchModeCommand(AuraMode.HYPER_GAMING),
            SetRefreshRateCommand(hz = 120),
            OpenAppCommand(
                target = "com.limelight",
                kind = WindowKind.ANDROID_APP,
                slot = WindowSlot.CENTER,
            ),
        )

        is WifiPayload -> emptyList()

        is TelPayload -> listOf(
            OpenAppCommand(
                target = "tel:${payload.phoneNumber}",
                kind = WindowKind.ANDROID_APP,
                slot = WindowSlot.CENTER,
            ),
        )

        is MailtoPayload -> listOf(
            OpenAppCommand(
                target = payload.raw,
                kind = WindowKind.ANDROID_APP,
                slot = WindowSlot.CENTER,
            ),
        )

        is GeoPayload -> listOf(
            OpenAppCommand(
                target = payload.raw,
                kind = WindowKind.ANDROID_APP,
                slot = WindowSlot.CENTER,
            ),
        )

        is ContactPayload -> listOf(
            OpenAppCommand(
                target = "contacts",
                kind = WindowKind.ANDROID_APP,
                slot = WindowSlot.RIGHT,
            ),
        )

        is CalendarPayload -> listOf(
            OpenAppCommand(
                target = "calendar",
                kind = WindowKind.ANDROID_APP,
                slot = WindowSlot.RIGHT,
            ),
        )

        is UnknownPayload -> emptyList()
    }
}

// ── Handoff queue, history & engine ──────────────────────────────────────────

/** Where an inbound payload came from. */
enum class BeamSource {
    QR_SCAN,
    PHONE_BEAM,
    CLIPBOARD,
    DEEP_LINK,
    MANUAL,
}

/** Lifecycle of one handoff entry. */
enum class BeamHandoffStatus {
    READY,
    PENDING_CONFIRMATION,
    BLOCKED,
    CONSUMED,
    DISMISSED,
}

/** One classified handoff with its security assessment and routed commands. */
data class BeamHandoffEntry(
    val id: String,
    val payload: SpatialPayload,
    val assessment: BeamSecurityAssessment,
    val commands: List<AuraCommand>,
    val status: BeamHandoffStatus,
    val source: BeamSource = BeamSource.QR_SCAN,
    val receivedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
) {
    val requiresConfirmation: Boolean get() = status == BeamHandoffStatus.PENDING_CONFIRMATION
    val isRoutable: Boolean get() = status == BeamHandoffStatus.READY
}

/** Observable engine snapshot. [queue] is oldest-first; [history] newest-first. */
data class BeamHandoffState(
    val queue: List<BeamHandoffEntry> = emptyList(),
    val history: List<BeamHandoffEntry> = emptyList(),
    val lastEntry: BeamHandoffEntry? = null,
    val duplicateCount: Int = 0,
    val blockedCount: Int = 0,
    val consumedCount: Int = 0,
    val dismissedCount: Int = 0,
)

/**
 * Accepts QR scans / phone beams, applies the 3 s duplicate cooldown per
 * identical payload, parks confirmation-gated handoffs in [BeamHandoffState.queue],
 * records bounded [BeamHandoffState.history], and hands out routed
 * [AuraCommand]s once the user confirms / consumes an entry.
 */
class SpatialBeamHandoffEngine(
    private val parser: SpatialPayloadParser = SpatialPayloadParser(),
    private val validator: BeamSecurityValidator = BeamSecurityValidator(parser),
    private val now: () -> Long = { System.currentTimeMillis() },
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val historyLimit: Int = DEFAULT_HISTORY_LIMIT,
) {
    init {
        require(cooldownMs >= 0L) { "cooldownMs must be non-negative" }
        require(historyLimit > 0) { "historyLimit must be positive" }
    }

    private val lock = Any()
    private val _state = MutableStateFlow(BeamHandoffState())
    val state: StateFlow<BeamHandoffState> get() = _state.asStateFlow()

    private val lastSubmittedAtMs = LinkedHashMap<String, Long>()
    private val lastEntryByKey = LinkedHashMap<String, BeamHandoffEntry>()
    private var sequence = 0L

    /**
     * Submits raw QR / deep-link text.
     *
     * Returns the created entry, or the prior entry when the exact same payload
     * is re-submitted inside the [cooldownMs] window (deduplicated; state history
     * is not grown and `duplicateCount` increments).
     */
    fun submit(raw: String, source: BeamSource = BeamSource.QR_SCAN): BeamHandoffEntry =
        synchronized(lock) {
            val nowMs = now()
            val key = raw.trim().trim('\uFEFF')
            val lastAt = lastSubmittedAtMs[key]
            if (lastAt != null) {
                val elapsed = nowMs - lastAt
                if (elapsed in 0 until cooldownMs) {
                    val existing = lastEntryByKey[key]
                    if (existing != null) {
                        val current = _state.value
                        _state.value = current.copy(duplicateCount = current.duplicateCount + 1)
                        return existing
                    }
                }
            }

            val payload = parser.parse(key)
            val assessment = validator.validate(key, payload)
            val status = when {
                !assessment.allowed -> BeamHandoffStatus.BLOCKED
                assessment.requiresConfirmation -> BeamHandoffStatus.PENDING_CONFIRMATION
                else -> BeamHandoffStatus.READY
            }
            val commands = if (status == BeamHandoffStatus.BLOCKED) {
                emptyList()
            } else {
                SpatialBeamCommandMapper.map(payload)
            }
            val entry = BeamHandoffEntry(
                id = "beam-${nowMs}-${++sequence}",
                payload = payload,
                assessment = assessment,
                commands = commands,
                status = status,
                source = source,
                receivedAtMs = nowMs,
                updatedAtMs = nowMs,
            )

            lastSubmittedAtMs[key] = nowMs
            lastEntryByKey[key] = entry
            while (lastSubmittedAtMs.size > MAX_DEDUP_KEYS) {
                val oldestKey = lastSubmittedAtMs.keys.first()
                lastSubmittedAtMs.remove(oldestKey)
                lastEntryByKey.remove(oldestKey)
            }

            val current = _state.value
            val history = (listOf(entry) + current.history).take(historyLimit)
            val queue = if (status == BeamHandoffStatus.READY || status == BeamHandoffStatus.PENDING_CONFIRMATION) {
                current.queue + entry
            } else {
                current.queue
            }
            _state.value = current.copy(
                queue = queue,
                history = history,
                lastEntry = entry,
                blockedCount = if (status == BeamHandoffStatus.BLOCKED) current.blockedCount + 1 else current.blockedCount,
            )
            entry
        }

    /**
     * Confirms a handoff parked in [BeamHandoffStatus.PENDING_CONFIRMATION],
     * moving it to [BeamHandoffStatus.READY]. Idempotent for already-ready entries.
     */
    fun confirm(entryId: String): BeamHandoffEntry? = synchronized(lock) {
        val entry = findEntry(entryId) ?: return null
        when (entry.status) {
            BeamHandoffStatus.PENDING_CONFIRMATION -> {
                val updated = entry.copy(
                    status = BeamHandoffStatus.READY,
                    updatedAtMs = now(),
                )
                applyUpdated(updated)
                updated
            }

            BeamHandoffStatus.READY -> entry
            else -> null
        }
    }

    /** Dismisses a queued handoff without executing it. */
    fun dismiss(entryId: String): BeamHandoffEntry? = synchronized(lock) {
        val entry = findEntry(entryId) ?: return null
        if (entry.status != BeamHandoffStatus.READY &&
            entry.status != BeamHandoffStatus.PENDING_CONFIRMATION
        ) {
            return null
        }
        val updated = entry.copy(
            status = BeamHandoffStatus.DISMISSED,
            updatedAtMs = now(),
        )
        applyUpdated(updated)
        val current = _state.value
        _state.value = current.copy(dismissedCount = current.dismissedCount + 1)
        updated
    }

    /**
     * Consumes a [BeamHandoffStatus.READY] entry and returns its routed commands.
     * Returns an empty list when the entry is unknown, still awaiting
     * confirmation, blocked, or already consumed/dismissed.
     */
    fun consumeCommands(entryId: String): List<AuraCommand> = synchronized(lock) {
        val entry = findEntry(entryId) ?: return emptyList()
        if (entry.status != BeamHandoffStatus.READY) return emptyList()
        val updated = entry.copy(
            status = BeamHandoffStatus.CONSUMED,
            updatedAtMs = now(),
        )
        applyUpdated(updated)
        val current = _state.value
        _state.value = current.copy(consumedCount = current.consumedCount + 1)
        updated.commands
    }

    /**
     * Confirms (if needed) and immediately consumes an entry, returning its
     * routed commands. Blocked or unknown entries yield an empty list.
     */
    fun confirmAndConsume(entryId: String): List<AuraCommand> = synchronized(lock) {
        val entry = findEntry(entryId) ?: return emptyList()
        val ready = when (entry.status) {
            BeamHandoffStatus.PENDING_CONFIRMATION -> {
                val updated = entry.copy(
                    status = BeamHandoffStatus.READY,
                    updatedAtMs = now(),
                )
                applyUpdated(updated)
                updated
            }

            BeamHandoffStatus.READY -> entry
            else -> return emptyList()
        }
        val consumed = ready.copy(
            status = BeamHandoffStatus.CONSUMED,
            updatedAtMs = now(),
        )
        applyUpdated(consumed)
        val current = _state.value
        _state.value = current.copy(consumedCount = current.consumedCount + 1)
        consumed.commands
    }

    private fun findEntry(entryId: String): BeamHandoffEntry? =
        _state.value.history.firstOrNull { it.id == entryId }
            ?: _state.value.queue.firstOrNull { it.id == entryId }

    private fun applyUpdated(updated: BeamHandoffEntry) {
        val current = _state.value
        val history = current.history.map { if (it.id == updated.id) updated else it }
        val keepInQueue = updated.status == BeamHandoffStatus.READY ||
            updated.status == BeamHandoffStatus.PENDING_CONFIRMATION
        val queue = if (keepInQueue) {
            current.queue.map { if (it.id == updated.id) updated else it }
        } else {
            current.queue.filterNot { it.id == updated.id }
        }
        _state.value = current.copy(
            queue = queue,
            history = history,
            lastEntry = if (current.lastEntry?.id == updated.id) updated else current.lastEntry,
        )
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS: Long = 3_000L
        const val DEFAULT_HISTORY_LIMIT: Int = 50
        private const val MAX_DEDUP_KEYS: Int = 256
    }
}
