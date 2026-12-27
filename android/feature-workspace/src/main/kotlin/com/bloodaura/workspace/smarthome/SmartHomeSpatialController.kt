package com.bloodaura.workspace.smarthome

import com.bloodaura.core.protocol.AuraMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.net.URI
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

// ─────────────────────────────────────────────────────────────────────────────
// Models
// ─────────────────────────────────────────────────────────────────────────────

/** Home Assistant entity domains surfaced as floating spatial wall widgets. */
@Serializable
enum class SmartEntityDomain(val wire: String, val displayName: String) {
    LIGHT("light", "Light"),
    CLIMATE("climate", "Thermostat"),
    COVER_BLINDS("cover", "Blinds"),
    LOCK("lock", "Lock"),
    SWITCH("switch", "Switch"),
    MEDIA_PLAYER("media_player", "Media"),
    SCENE("scene", "Scene"),
    SENSOR("sensor", "Sensor");

    companion object {
        fun fromWire(raw: String?): SmartEntityDomain? {
            val key = raw?.trim()?.lowercase(Locale.US) ?: return null
            if (key.isEmpty()) return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase(Locale.US) == key }
        }

        /** Resolves `domain.object_id` entity ids into a [SmartEntityDomain]. */
        fun fromEntityId(entityId: String): SmartEntityDomain? {
            val prefix = entityId.substringBefore('.', "").trim().lowercase(Locale.US)
            if (prefix.isEmpty()) return null
            if (prefix == "binary_sensor") return SENSOR
            return fromWire(prefix)
        }
    }
}

/**
 * One Home Assistant / Matter entity pinned onto a real-world room wall in
 * XREAL Aura. [anchorX], [anchorY] and [anchorZ] are the 6DoF world-space
 * wall anchor in metres; [pinnedToRoom] marks entities currently mounted as
 * spatial wall widgets.
 */
@Serializable
data class SpatialSmartEntity(
    val entityId: String,
    val friendlyName: String = entityId,
    val domain: SmartEntityDomain,
    val roomId: String = "",
    val state: String = "unknown",
    val brightnessPct: Int? = null,
    val colorTempKelvin: Int? = null,
    val rgbHex: String? = null,
    val targetTempC: Double? = null,
    val currentTempC: Double? = null,
    val coverPositionPct: Int? = null,
    val locked: Boolean? = null,
    val anchorX: Float = 0f,
    val anchorY: Float = 0f,
    val anchorZ: Float = 0f,
    val pinnedToRoom: Boolean = false,
) {
    val isOn: Boolean
        get() = when (domain) {
            SmartEntityDomain.LIGHT, SmartEntityDomain.SWITCH -> state.equals("on", ignoreCase = true)
            SmartEntityDomain.LOCK -> locked ?: state.equals("locked", ignoreCase = true)
            SmartEntityDomain.COVER_BLINDS -> (coverPositionPct ?: 0) > 0
            SmartEntityDomain.MEDIA_PLAYER ->
                state.equals("playing", ignoreCase = true) || state.equals("on", ignoreCase = true)
            SmartEntityDomain.SCENE -> state.equals("on", ignoreCase = true) || state.equals("scening", ignoreCase = true)
            SmartEntityDomain.CLIMATE -> state.isNotBlank() && !state.equals("off", ignoreCase = true)
            SmartEntityDomain.SENSOR -> false
        }

    fun withWallAnchor(
        x: Float,
        y: Float,
        z: Float,
        roomId: String = this.roomId,
    ): SpatialSmartEntity = copy(
        anchorX = x.finiteOrZero(),
        anchorY = y.finiteOrZero(),
        anchorZ = z.finiteOrZero(),
        roomId = roomId,
        pinnedToRoom = true,
    )
}

/** Cinema / gaming / sleep smart-home scenes that act on real room hardware. */
enum class SmartHomeScene(
    val wire: String,
    val displayName: String,
    val description: String,
) {
    IMAX_CINEMA(
        wire = "cinema",
        displayName = "IMAX Cinema",
        description = "Dims room lights to 5%, closes smart blinds, sets ambient strip crimson/indigo, cools to 21°C.",
    ),
    HYPER_GAMING(
        wire = "gaming",
        displayName = "Hyper Gaming",
        description = "Sets room lights to 35%, half-closes blinds, lights ambient strip crimson/cyan, cools to 20°C.",
    ),
    SLEEP(
        wire = "sleep",
        displayName = "Sleep",
        description = "Turns room lights off, closes smart blinds and drops thermostat to 18°C.",
    ),
    FOCUS_POD(
        wire = "focus",
        displayName = "Focus Pod",
        description = "Brings lights to 70% at 4000K, half-opens blinds and holds thermostat at 21.5°C.",
    );

    companion object {
        /** Friendly aliases used in voice phrasing and UI copy. */
        val CINEMA: SmartHomeScene get() = IMAX_CINEMA
        val GAMING: SmartHomeScene get() = HYPER_GAMING
        val FOCUS: SmartHomeScene get() = FOCUS_POD

        fun fromWire(raw: String?): SmartHomeScene? {
            val key = raw?.trim()?.lowercase(Locale.US) ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase(Locale.US) == key }
        }

        fun fromAuraMode(mode: AuraMode): SmartHomeScene? = when (mode) {
            AuraMode.IMAX_CINEMA -> IMAX_CINEMA
            AuraMode.HYPER_GAMING -> HYPER_GAMING
            AuraMode.FOCUS_POD -> FOCUS_POD
            AuraMode.COMMAND_CENTER, AuraMode.SPATIAL_PARTY -> null
        }

        fun fromVoicePhrase(text: String): SmartHomeScene? {
            val compact = text.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), " ").trim()
            if (compact.isEmpty()) return null
            val padded = " $compact "
            return when {
                padded.contains(" cinema mode ") ||
                    padded.contains(" cinema scene ") ||
                    padded.contains(" activate cinema ") ||
                    padded.contains(" start cinema ") ||
                    padded.contains(" imax ") ||
                    padded.contains(" movie mode ") ||
                    padded.contains(" movie night ") ||
                    padded.contains(" movie scene ") ||
                    compact == "cinema" -> IMAX_CINEMA

                padded.contains(" gaming mode ") ||
                    padded.contains(" gaming scene ") ||
                    padded.contains(" game mode ") ||
                    padded.contains(" game scene ") ||
                    padded.contains(" activate gaming ") ||
                    padded.contains(" start gaming ") ||
                    compact == "gaming" -> HYPER_GAMING

                padded.contains(" sleep mode ") ||
                    padded.contains(" sleep scene ") ||
                    padded.contains(" activate sleep ") ||
                    padded.contains(" good night ") ||
                    padded.contains(" bedtime ") ||
                    padded.contains(" night mode ") ||
                    compact == "sleep" -> SLEEP

                padded.contains(" focus mode ") ||
                    padded.contains(" focus scene ") ||
                    padded.contains(" activate focus ") ||
                    padded.contains(" work mode ") ||
                    compact == "focus" -> FOCUS_POD

                else -> null
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Home Assistant codec: LAN-only validation, token redaction, JSON + service calls
// ─────────────────────────────────────────────────────────────────────────────

class SmartHomeCodecException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** Result of strict LAN-only endpoint validation. */
data class LanEndpointValidation(
    val allowed: Boolean,
    val reason: String,
    val normalizedBaseUrl: String? = null,
) {
    val isLan: Boolean get() = allowed

    companion object {
        fun allow(normalizedBaseUrl: String, reason: String = "LAN endpoint allowed") =
            LanEndpointValidation(allowed = true, reason = reason, normalizedBaseUrl = normalizedBaseUrl)

        fun deny(reason: String) = LanEndpointValidation(allowed = false, reason = reason, normalizedBaseUrl = null)
    }
}

class LanEndpointDeniedException(
    val validation: LanEndpointValidation,
    message: String = "Blocked non-LAN Home Assistant endpoint: ${validation.reason}",
) : IllegalArgumentException(message)

/** A Home Assistant service call (`POST /api/services/<domain>/<service>`). */
@Serializable
data class HomeAssistantServiceCall(
    val domain: String,
    val service: String,
    val entityId: String,
    val bodyJson: String,
) {
    val path: String get() = "/api/services/$domain/$service"
    val relativeUrl: String get() = path
}

/**
 * Home Assistant REST/WebSocket codec.
 *
 * Parses `/api/states` JSON payloads, builds service-call payloads and
 * enforces that every endpoint stays on the local LAN (private IPv4/IPv6,
 * loopback or `*.local` / `*.lan` mDNS hosts). Bearer tokens are always
 * redacted before they reach logs or `toString()`.
 */
object HomeAssistantCodec {
    const val REDACTED = "[REDACTED]"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val BEARER_REGEX = Regex("(?i)\\bbearer\\s+[^\\s,;\"']+")
    private val ACCESS_TOKEN_REGEX = Regex("(?i)(access_token=)[^&\\s\"']+")
    private val SINGLE_LABEL_HOST_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

    // ── /api/states parsing ──────────────────────────────────────────────────

    /**
     * Parses a standard Home Assistant `/api/states` JSON array into spatial
     * entities. Entries with an unknown domain or missing `entity_id` are
     * skipped; malformed/non-array payloads throw [SmartHomeCodecException].
     */
    fun parseStates(payloadJson: String): List<SpatialSmartEntity> {
        if (payloadJson.isBlank()) throw SmartHomeCodecException("Home Assistant states payload is blank")
        val root = try {
            json.parseToJsonElement(payloadJson)
        } catch (e: Exception) {
            throw SmartHomeCodecException("Invalid Home Assistant states JSON", e)
        }
        val array = root as? JsonArray
            ?: throw SmartHomeCodecException("Home Assistant /api/states payload must be a JSON array")
        val entities = ArrayList<SpatialSmartEntity>(array.size)
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            parseStateObject(obj)?.let { entities += it }
        }
        return entities
    }

    /** Parses one `/api/states` array element. */
    fun parseStateObject(obj: JsonObject): SpatialSmartEntity? {
        val entityId = obj.stringValue("entity_id")?.trim().orEmpty()
        if (entityId.isEmpty() || !entityId.contains('.')) return null
        val domain = SmartEntityDomain.fromEntityId(entityId) ?: return null
        val rawState = obj.stringValue("state") ?: "unknown"
        val attributes = obj["attributes"] as? JsonObject ?: JsonObject(emptyMap<String, JsonElement>())

        val friendlyName = attributes.stringValue("friendly_name")?.takeIf { it.isNotBlank() } ?: entityId
        val roomId = attributes.stringValue("room")
            ?: attributes.stringValue("area")
            ?: attributes.stringValue("room_id")
            ?: attributes.stringValue("area_id")
            ?: ""

        val brightnessAttr = attributes.intValue("brightness")
        val brightnessPct = when {
            domain == SmartEntityDomain.LIGHT && brightnessAttr != null ->
                ((brightnessAttr.coerceIn(0, 255) * 100.0) / 255.0).roundToInt().coerceIn(0, 100)

            domain == SmartEntityDomain.LIGHT ->
                if (rawState.equals("on", ignoreCase = true)) 100 else 0

            else -> null
        }

        val kelvinAttr = attributes.intValue("color_temp_kelvin")
        val miredAttr = attributes.intValue("color_temp")
        val colorTempKelvin = when {
            kelvinAttr != null && kelvinAttr > 0 -> kelvinAttr.coerceIn(1000, 10000)
            miredAttr != null && miredAttr > 0 -> (1_000_000.0 / miredAttr).roundToInt().coerceIn(1000, 10000)
            else -> null
        }

        val tempUnit = attributes.stringValue("temperature_unit")
            ?: attributes.stringValue("unit_of_measurement")
        val usesFahrenheit = tempUnit != null &&
            (tempUnit.contains('F', ignoreCase = true) || tempUnit.contains("fahrenheit", ignoreCase = true))
        val targetTempC = attributes.doubleValue("temperature")?.let {
            roundToTwoDecimals(if (usesFahrenheit) fahrenheitToCelsius(it) else it)
        }
        val currentTempC = attributes.doubleValue("current_temperature")?.let {
            roundToTwoDecimals(if (usesFahrenheit) fahrenheitToCelsius(it) else it)
        }

        val coverPositionPct = if (domain == SmartEntityDomain.COVER_BLINDS) {
            (attributes.intValue("current_position") ?: attributes.intValue("current_cover_position"))?.coerceIn(0, 100)
        } else {
            null
        }

        val locked = when {
            domain == SmartEntityDomain.LOCK -> rawState.equals("locked", ignoreCase = true)
            else -> attributes.boolValue("locked")
        }

        return SpatialSmartEntity(
            entityId = entityId,
            friendlyName = friendlyName,
            domain = domain,
            roomId = roomId,
            state = rawState,
            brightnessPct = brightnessPct,
            colorTempKelvin = colorTempKelvin,
            rgbHex = parseRgbAttribute(attributes),
            targetTempC = targetTempC,
            currentTempC = currentTempC,
            coverPositionPct = coverPositionPct,
            locked = locked,
        )
    }

    private fun parseRgbAttribute(attributes: JsonObject): String? {
        val arr = attributes["rgb_color"] as? JsonArray
        if (arr != null && arr.size >= 3) {
            val r = (arr[0] as? JsonPrimitive)?.intOrNull
            val g = (arr[1] as? JsonPrimitive)?.intOrNull
            val b = (arr[2] as? JsonPrimitive)?.intOrNull
            if (r != null && g != null && b != null) return rgbToHex(r, g, b)
        }
        val hex = attributes.stringValue("rgb_hex") ?: attributes.stringValue("hex_color")
        return hex?.let { normalizeHex(it) }
    }

    // ── Service-call payloads ────────────────────────────────────────────────

    fun buildServiceCall(
        domain: String,
        service: String,
        entityId: String,
        data: Map<String, JsonElement> = emptyMap(),
    ): HomeAssistantServiceCall {
        val body = buildJsonObject {
            put("entity_id", entityId)
            data.forEach { (key, value) ->
                if (key != "entity_id" && value !is JsonNull) put(key, value)
            }
        }
        return HomeAssistantServiceCall(
            domain = domain.trim().lowercase(Locale.US),
            service = service.trim().lowercase(Locale.US),
            entityId = entityId,
            bodyJson = body.toString(),
        )
    }

    fun lightTurnOn(
        entityId: String,
        brightnessPct: Int? = null,
        colorTempKelvin: Int? = null,
        rgbHex: String? = null,
        transitionSeconds: Double? = null,
    ): HomeAssistantServiceCall {
        val data = LinkedHashMap<String, JsonElement>()
        if (brightnessPct != null) {
            val brightness = ((brightnessPct.coerceIn(0, 100) * 255.0) / 100.0).roundToInt().coerceIn(0, 255)
            data["brightness"] = JsonPrimitive(brightness)
        }
        if (colorTempKelvin != null) {
            data["color_temp_kelvin"] = JsonPrimitive(colorTempKelvin.coerceIn(1000, 10000))
        }
        if (rgbHex != null) {
            val rgb = rgbHexToRgb(rgbHex) ?: throw SmartHomeCodecException("Invalid RGB hex color: $rgbHex")
            data["rgb_color"] = buildJsonArray {
                add(JsonPrimitive(rgb.first))
                add(JsonPrimitive(rgb.second))
                add(JsonPrimitive(rgb.third))
            }
        }
        if (transitionSeconds != null && transitionSeconds.isFinite() && transitionSeconds >= 0.0) {
            data["transition"] = JsonPrimitive(transitionSeconds)
        }
        return buildServiceCall("light", "turn_on", entityId, data)
    }

    fun lightTurnOff(entityId: String): HomeAssistantServiceCall =
        buildServiceCall("light", "turn_off", entityId)

    fun climateSetTemperature(entityId: String, targetTempC: Double): HomeAssistantServiceCall {
        val clamped = targetTempC.coerceIn(SmartHomeConstants.MIN_TEMP_C, SmartHomeConstants.MAX_TEMP_C)
        return buildServiceCall(
            domain = "climate",
            service = "set_temperature",
            entityId = entityId,
            data = mapOf("temperature" to JsonPrimitive(roundToTwoDecimals(clamped))),
        )
    }

    fun coverSetPosition(entityId: String, positionPct: Int): HomeAssistantServiceCall =
        buildServiceCall(
            domain = "cover",
            service = "set_cover_position",
            entityId = entityId,
            data = mapOf("position" to JsonPrimitive(positionPct.coerceIn(0, 100))),
        )

    fun lock(entityId: String, locked: Boolean = true): HomeAssistantServiceCall =
        buildServiceCall(
            domain = "lock",
            service = if (locked) "lock" else "unlock",
            entityId = entityId,
        )

    fun lockLock(entityId: String): HomeAssistantServiceCall = lock(entityId, locked = true)

    fun lockUnlock(entityId: String): HomeAssistantServiceCall = lock(entityId, locked = false)

    fun sceneTurnOn(entityId: String): HomeAssistantServiceCall =
        buildServiceCall("scene", "turn_on", entityId)

    fun switchTurnOn(entityId: String): HomeAssistantServiceCall =
        buildServiceCall("switch", "turn_on", entityId)

    fun switchTurnOff(entityId: String): HomeAssistantServiceCall =
        buildServiceCall("switch", "turn_off", entityId)

    fun mediaPlayPause(entityId: String): HomeAssistantServiceCall =
        buildServiceCall("media_player", "media_play_pause", entityId)

    // ── Strict LAN-only endpoint validation ──────────────────────────────────

    /**
     * Validates that [rawUrl] is a plain `http(s)` URL pointing at a LAN host:
     * loopback, RFC1918 private IPv4, link-local, ULA/link-local IPv6,
     * `localhost`, single-label LAN hostnames, or `*.local` / `*.lan` /
     * `*.home.arpa` mDNS names. Public hostnames/IPs, embedded credentials,
     * query strings and fragments are rejected.
     */
    fun validateEndpoint(rawUrl: String): LanEndpointValidation {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return LanEndpointValidation.deny("Endpoint URL must not be blank")
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return LanEndpointValidation.deny("Malformed endpoint URL")
        }
        val scheme = uri.scheme?.lowercase(Locale.US)
            ?: return LanEndpointValidation.deny("Endpoint URL must include http:// or https://")
        if (scheme != "http" && scheme != "https") {
            return LanEndpointValidation.deny("Only http:// and https:// endpoints are allowed")
        }
        if (!uri.userInfo.isNullOrEmpty()) {
            return LanEndpointValidation.deny("Credentials embedded in the endpoint URL are not allowed")
        }
        if (!uri.rawQuery.isNullOrEmpty()) {
            return LanEndpointValidation.deny("Query strings in the endpoint URL are not allowed")
        }
        if (!uri.rawFragment.isNullOrEmpty()) {
            return LanEndpointValidation.deny("Fragments in the endpoint URL are not allowed")
        }
        val port = uri.port
        if (port == 0 || port > 65535) {
            return LanEndpointValidation.deny("Port must be between 1 and 65535")
        }
        val host = uri.host ?: return LanEndpointValidation.deny("Endpoint URL must include a valid host")
        validateHost(host)?.let { return LanEndpointValidation.deny(it) }

        val hostForUrl = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val portPart = if (port > 0) ":$port" else ""
        val pathPart = uri.rawPath.orEmpty().trimEnd('/')
        return LanEndpointValidation.allow("$scheme://${hostForUrl.lowercase(Locale.US)}$portPart$pathPart")
    }

    fun isLanEndpoint(rawUrl: String): Boolean = validateEndpoint(rawUrl).allowed

    /** Returns the normalized LAN base URL or throws [LanEndpointDeniedException]. */
    fun requireLanEndpoint(rawUrl: String): String {
        val validation = validateEndpoint(rawUrl)
        if (!validation.allowed || validation.normalizedBaseUrl == null) {
            throw LanEndpointDeniedException(validation)
        }
        return validation.normalizedBaseUrl
    }

    private fun validateHost(rawHost: String): String? {
        val host = rawHost.trim().trim('[', ']').trimEnd('.').lowercase(Locale.US)
        if (host.isEmpty()) return "Host must not be empty"
        if (host == "localhost" || host.endsWith(".localhost")) return null
        if (host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home.arpa")) return null
        if (host.contains(':')) return validateIpv6Host(host)

        if (host.all { it.isDigit() || it == '.' }) {
            val octets = host.split('.')
            if (octets.size != 4) return "Malformed IPv4 address"
            val nums = octets.map { it.toIntOrNull() ?: return "Malformed IPv4 address" }
            if (nums.any { it !in 0..255 }) return "Malformed IPv4 address"
            val first = nums[0]
            val second = nums[1]
            val isPrivate = first == 127 ||
                first == 10 ||
                (first == 192 && second == 168) ||
                (first == 172 && second in 16..31) ||
                (first == 169 && second == 254)
            if (first == 169 && second == 254 && nums[2] == 169 && nums[3] == 254) {
                return "Cloud metadata endpoints are not allowed"
            }
            return if (isPrivate) null else "Public IPv4 addresses are not allowed; use a LAN address"
        }

        if (host.contains('.')) return "Only LAN hostnames (*.local, *.lan, *.home.arpa) are allowed"
        if (!SINGLE_LABEL_HOST_REGEX.matches(host)) return "Malformed hostname"
        return null
    }

    private fun validateIpv6Host(host: String): String? {
        if (host == "::1") return null
        if (host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")) return null
        if (host.startsWith("::ffff:")) {
            val mapped = host.removePrefix("::ffff:")
            if (mapped.contains('.')) return validateHost(mapped)
        }
        return "Public IPv6 addresses are not allowed; use a LAN address"
    }

    // ── Token redaction ──────────────────────────────────────────────────────

    fun redactToken(token: String?): String = if (token.isNullOrBlank()) "" else REDACTED

    fun redactAuthorizationHeader(header: String?): String =
        if (header.isNullOrBlank()) "" else "Bearer $REDACTED"

    /** Replaces any known token plus generic Bearer / access_token secrets. */
    fun redactSensitive(text: String, token: String? = null): String {
        var out = text
        if (!token.isNullOrBlank()) out = out.replace(token, REDACTED)
        out = BEARER_REGEX.replace(out) { "Bearer $REDACTED" }
        out = ACCESS_TOKEN_REGEX.replace(out) { match -> match.groupValues[1] + REDACTED }
        return out
    }

    // ── Numeric / color helpers ──────────────────────────────────────────────

    fun fahrenheitToCelsius(fahrenheit: Double): Double = (fahrenheit - 32.0) * 5.0 / 9.0

    fun celsiusToFahrenheit(celsius: Double): Double = celsius * 9.0 / 5.0 + 32.0

    fun rgbToHex(r: Int, g: Int, b: Int): String = String.format(
        Locale.US,
        "#%02X%02X%02X",
        r.coerceIn(0, 255),
        g.coerceIn(0, 255),
        b.coerceIn(0, 255),
    )

    fun rgbHexToRgb(hex: String): Triple<Int, Int, Int>? {
        val normalized = normalizeHex(hex) ?: return null
        val value = normalized.substring(1)
        return Triple(
            value.substring(0, 2).toInt(16),
            value.substring(2, 4).toInt(16),
            value.substring(4, 6).toInt(16),
        )
    }

    fun normalizeHex(raw: String): String? {
        val stripped = raw.trim().removePrefix("#")
        return when {
            stripped.length == 6 && stripped.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' } ->
                "#" + stripped.uppercase(Locale.US)

            stripped.length == 3 && stripped.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' } ->
                "#" + stripped.map { c -> "${c}${c}" }.joinToString("").uppercase(Locale.US)

            else -> null
        }
    }

    private fun JsonObject.stringValue(key: String): String? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        return primitive.contentOrNull
    }

    private fun JsonObject.intValue(key: String): Int? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        return primitive.intOrNull ?: primitive.contentOrNull?.trim()?.toIntOrNull()
    }

    private fun JsonObject.doubleValue(key: String): Double? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        return primitive.doubleOrNull ?: primitive.contentOrNull?.trim()?.toDoubleOrNull()
    }

    private fun JsonObject.boolValue(key: String): Boolean? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        return primitive.booleanOrNull ?: primitive.contentOrNull?.trim()?.toBooleanStrictOrNull()
    }
}

/**
 * Connection descriptor for a local Home Assistant instance. Validates the
 * endpoint as LAN-only before building REST/WebSocket URLs and never exposes
 * its [accessToken] through `toString()`.
 */
data class HomeAssistantConnection(
    val endpointUrl: String,
    val accessToken: String = "",
    val requestTimeoutSeconds: Int = 8,
    val webSocketUpdatesEnabled: Boolean = true,
) {
    val hasToken: Boolean get() = accessToken.isNotBlank()

    fun validate(): LanEndpointValidation = HomeAssistantCodec.validateEndpoint(endpointUrl)

    fun requireBaseUrl(): String = HomeAssistantCodec.requireLanEndpoint(endpointUrl)

    fun statesUrl(): String = requireBaseUrl().trimEnd('/') + "/api/states"

    fun serviceUrl(domain: String, service: String): String =
        requireBaseUrl().trimEnd('/') +
            "/api/services/${domain.trim().lowercase(Locale.US)}/${service.trim().lowercase(Locale.US)}"

    fun webSocketUrl(): String {
        val validation = validate()
        if (!validation.allowed || validation.normalizedBaseUrl == null) {
            throw LanEndpointDeniedException(validation)
        }
        val base = validation.normalizedBaseUrl
        val wsBase = when {
            base.startsWith("https://") -> "wss://" + base.removePrefix("https://")
            base.startsWith("http://") -> "ws://" + base.removePrefix("http://")
            else -> throw LanEndpointDeniedException(validation)
        }
        return "$wsBase/api/websocket"
    }

    fun authorizationHeader(): String =
        if (accessToken.isBlank()) "" else "Bearer $accessToken"

    override fun toString(): String =
        "HomeAssistantConnection(endpointUrl=" +
            "${HomeAssistantCodec.redactSensitive(endpointUrl, accessToken)}, " +
            "accessToken=${HomeAssistantCodec.redactToken(accessToken)}, " +
            "requestTimeoutSeconds=$requestTimeoutSeconds, " +
            "webSocketUpdatesEnabled=$webSocketUpdatesEnabled)"
}

// ─────────────────────────────────────────────────────────────────────────────
// Controller state + commands
// ─────────────────────────────────────────────────────────────────────────────

object SmartHomeConstants {
    const val MIN_TEMP_C = 7.0
    const val MAX_TEMP_C = 35.0
    const val CINEMA_LIGHT_PCT = 5
    const val CINEMA_BLIND_POSITION_PCT = 0
    const val CINEMA_TARGET_TEMP_C = 21.0
    const val GAMING_LIGHT_PCT = 35
    const val GAMING_BLIND_POSITION_PCT = 50
    const val GAMING_TARGET_TEMP_C = 20.0
    const val SLEEP_TARGET_TEMP_C = 18.0
    const val FOCUS_LIGHT_PCT = 70
    const val FOCUS_BLIND_POSITION_PCT = 50
    const val FOCUS_COLOR_TEMP_KELVIN = 4000
    const val FOCUS_TARGET_TEMP_C = 21.5
    val AMBIENT_CINEMA_PALETTE = listOf("#DC143C", "#4B0082")
    val AMBIENT_GAMING_PALETTE = listOf("#FF3B5C", "#22D3EE")
}

enum class SmartHomeInputSource { VOICE, GAZE_PINCH, WALL_PANEL, SCENE, API }

enum class ConfirmationChannel { VOICE, GAZE_PINCH, WALL_PANEL }

/** Typed commands executed by [SmartHomeSpatialController]. */
sealed interface SmartHomeCommand {
    data class SetLight(
        val entityIds: List<String>,
        val brightnessPct: Int,
        val colorTempKelvin: Int? = null,
        val rgbHex: String? = null,
    ) : SmartHomeCommand

    data class SetThermostat(val entityIds: List<String>, val targetTempC: Double) : SmartHomeCommand

    data class SetCover(val entityIds: List<String>, val positionPct: Int) : SmartHomeCommand

    data class SetLock(val entityIds: List<String>, val locked: Boolean) : SmartHomeCommand

    data class SetSwitch(val entityIds: List<String>, val on: Boolean) : SmartHomeCommand

    data class ActivateScene(val scene: SmartHomeScene) : SmartHomeCommand
}

/** A LOCK/UNLOCK action waiting for explicit voice or gaze-pinch confirmation. */
data class PendingSecurityConfirmation(
    val id: String,
    val command: SmartHomeCommand.SetLock,
    val prompt: String,
    val source: SmartHomeInputSource,
    val createdAtMillis: Long,
) {
    val entityIds: List<String> get() = command.entityIds
    val locked: Boolean get() = command.locked
}

/** Observable state owned by [SmartHomeSpatialController]. */
data class SmartHomeState(
    val entities: List<SpatialSmartEntity> = emptyList(),
    val activeScene: SmartHomeScene? = null,
    val pendingConfirmation: PendingSecurityConfirmation? = null,
    val lastMessage: String = "",
    val lastActionAtMillis: Long? = null,
    val totalCalls: Int = 0,
    val failedCalls: Int = 0,
    val recentServiceCalls: List<HomeAssistantServiceCall> = emptyList(),
) {
    fun entityById(entityId: String): SpatialSmartEntity? = entities.firstOrNull { it.entityId == entityId }

    fun entitiesInRoom(roomId: String): List<SpatialSmartEntity> =
        entities.filter { normalizeTextKey(it.roomId) == normalizeTextKey(roomId) }

    fun pinnedEntities(): List<SpatialSmartEntity> = entities.filter { it.pinnedToRoom }

    fun pinnedEntitiesInRoom(roomId: String): List<SpatialSmartEntity> =
        entities.filter { it.pinnedToRoom && normalizeTextKey(it.roomId) == normalizeTextKey(roomId) }

    val pinnedCount: Int get() = entities.count { it.pinnedToRoom }
    val lights: List<SpatialSmartEntity> get() = entities.filter { it.domain == SmartEntityDomain.LIGHT }
    val hasPendingConfirmation: Boolean get() = pendingConfirmation != null
}

/** Parsed voice/gaze intent produced by [SmartHomeSpatialController.resolveVoiceIntent]. */
sealed interface SmartHomeIntent {
    data class SetLights(
        val entityIds: List<String>,
        val brightnessPct: Int,
        val colorTempKelvin: Int? = null,
        val rgbHex: String? = null,
    ) : SmartHomeIntent

    data class SetThermostat(val entityIds: List<String>, val targetTempC: Double) : SmartHomeIntent

    data class SetCovers(val entityIds: List<String>, val positionPct: Int) : SmartHomeIntent

    data class SetLockState(val entityIds: List<String>, val locked: Boolean) : SmartHomeIntent

    data class SetSwitches(val entityIds: List<String>, val on: Boolean) : SmartHomeIntent

    data class ActivateScene(val scene: SmartHomeScene) : SmartHomeIntent

    data object ConfirmPending : SmartHomeIntent

    data object CancelPending : SmartHomeIntent

    data class Unrecognized(val reason: String = "No matching smart home command") : SmartHomeIntent
}

/** Result of a wall-widget / voice / scene action. */
data class SmartHomeActionResult(
    val success: Boolean,
    val message: String = "",
    val calls: List<HomeAssistantServiceCall> = emptyList(),
    val updatedEntities: List<SpatialSmartEntity> = emptyList(),
    val confirmationRequired: Boolean = false,
    val pendingConfirmation: PendingSecurityConfirmation? = null,
    val scene: SmartHomeScene? = null,
    val failedCalls: Int = 0,
)

data class SmartHomeDelivery(
    val delivered: Boolean,
    val statusCode: Int? = null,
    val error: String? = null,
)

/** Pluggable sink that delivers Home Assistant service calls to the LAN. */
fun interface SmartHomeTransport {
    fun send(call: HomeAssistantServiceCall): SmartHomeDelivery
}

object NoOpSmartHomeTransport : SmartHomeTransport {
    override fun send(call: HomeAssistantServiceCall): SmartHomeDelivery = SmartHomeDelivery(delivered = true)
}

// ─────────────────────────────────────────────────────────────────────────────
// Controller
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Home Assistant & Matter 6DoF wall-pinned smart-home controller for XREAL
 * Aura. Owns the spatial smart-entity list (including per-wall 6DoF anchors),
 * cinema/gaming/sleep scenes, a voice + gaze-pinch resolver and a pluggable
 * [SmartHomeTransport] sink for service calls.
 *
 * Security: LOCK / UNLOCK service calls are never dispatched until the user
 * explicitly confirms them via voice ("confirm") or a second gaze-pinch
 * confirmation gesture.
 */
class SmartHomeSpatialController(
    initialEntities: List<SpatialSmartEntity> = emptyList(),
    transport: SmartHomeTransport = NoOpSmartHomeTransport,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { "confirm-" + UUID.randomUUID().toString().take(8) },
) {
    private val lock = Any()
    private var transportSink: SmartHomeTransport = transport

    private val _state = MutableStateFlow(
        SmartHomeState(entities = sanitizeEntities(initialEntities)),
    )
    val state: StateFlow<SmartHomeState> = _state.asStateFlow()

    fun setTransport(newTransport: SmartHomeTransport) {
        synchronized(lock) {
            transportSink = newTransport
        }
    }

    // ── Entity ingestion + 6DoF wall pinning ─────────────────────────────────

    fun registerEntities(
        entities: List<SpatialSmartEntity>,
        replace: Boolean = false,
    ): List<SpatialSmartEntity> = synchronized(lock) {
        val incoming = sanitizeEntities(entities)
        val existing = _state.value.entities.associateBy { it.entityId }
        val merged = if (replace) {
            incoming.map { fresh ->
                val previous = existing[fresh.entityId]
                if (previous != null) mergeSpatialMetadata(fresh, previous) else fresh
            }.distinctBy { it.entityId }
        } else {
            val map = LinkedHashMap<String, SpatialSmartEntity>()
            _state.value.entities.forEach { map[it.entityId] = it }
            incoming.forEach { fresh ->
                val previous = map[fresh.entityId]
                map[fresh.entityId] = if (previous != null) mergeSpatialMetadata(fresh, previous) else fresh
            }
            map.values.toList()
        }
        _state.value = _state.value.copy(entities = merged)
        merged
    }

    /**
     * Parses a Home Assistant `/api/states` payload and replaces the entity
     * list, preserving existing wall anchors/pins for matching entity ids.
     */
    fun loadFromHomeAssistant(payloadJson: String): List<SpatialSmartEntity> = synchronized(lock) {
        val parsed = HomeAssistantCodec.parseStates(payloadJson)
        val existing = _state.value.entities.associateBy { it.entityId }
        val merged = parsed.map { fresh ->
            val previous = existing[fresh.entityId]
            if (previous != null) {
                mergeSpatialMetadata(fresh, previous).let { preserved ->
                    preserved.copy(roomId = fresh.roomId.ifBlank { previous.roomId })
                }
            } else {
                fresh
            }
        }
        _state.value = _state.value.copy(
            entities = merged,
            lastMessage = "Loaded ${merged.size} Home Assistant entities",
        )
        merged
    }

    fun ingestHomeAssistantStates(payloadJson: String): List<SpatialSmartEntity> =
        loadFromHomeAssistant(payloadJson)

    /**
     * Pins [entityId] as a floating wall widget at the given 6DoF world-space
     * anchor (metres). Returns the updated entity, or `null` if unknown.
     */
    fun pinEntityToWall(
        entityId: String,
        anchorX: Float,
        anchorY: Float,
        anchorZ: Float,
        roomId: String? = null,
    ): SpatialSmartEntity? = synchronized(lock) {
        val entities = _state.value.entities
        val index = entities.indexOfFirst { it.entityId == entityId }
        if (index < 0) return@synchronized null
        val previous = entities[index]
        val updated = previous.withWallAnchor(
            x = anchorX,
            y = anchorY,
            z = anchorZ,
            roomId = roomId?.takeIf { it.isNotBlank() } ?: previous.roomId,
        )
        val copy = entities.toMutableList()
        copy[index] = updated
        _state.value = _state.value.copy(
            entities = copy,
            lastMessage = "Pinned ${updated.friendlyName} to room wall",
            lastActionAtMillis = clock(),
        )
        updated
    }

    fun unpinEntity(entityId: String): Boolean = synchronized(lock) {
        val entities = _state.value.entities
        val index = entities.indexOfFirst { it.entityId == entityId }
        if (index < 0) return@synchronized false
        val updated = entities[index].copy(pinnedToRoom = false)
        val copy = entities.toMutableList()
        copy[index] = updated
        _state.value = _state.value.copy(
            entities = copy,
            lastMessage = "Unpinned ${updated.friendlyName}",
            lastActionAtMillis = clock(),
        )
        true
    }

    fun unpinRoom(roomId: String): Int = synchronized(lock) {
        val key = normalizeTextKey(roomId)
        var changed = 0
        val updated = _state.value.entities.map { entity ->
            if (entity.pinnedToRoom && normalizeTextKey(entity.roomId) == key) {
                changed++
                entity.copy(pinnedToRoom = false)
            } else {
                entity
            }
        }
        if (changed > 0) {
            _state.value = _state.value.copy(
                entities = updated,
                lastMessage = "Unpinned $changed wall widgets in $roomId",
                lastActionAtMillis = clock(),
            )
        }
        changed
    }

    // ── Direct wall-widget controls ─────────────────────────────────────────

    fun setLightBrightness(
        entityId: String,
        brightnessPct: Int,
        colorTempKelvin: Int? = null,
        rgbHex: String? = null,
    ): SmartHomeActionResult = synchronized(lock) {
        val entity = _state.value.entityById(entityId)
            ?: return@synchronized failure("Unknown light $entityId")
        if (entity.domain != SmartEntityDomain.LIGHT) {
            return@synchronized failure("${entity.friendlyName} is not a light")
        }
        val normalizedHex = rgbHex?.let {
            HomeAssistantCodec.normalizeHex(it)
                ?: return@synchronized failure("Invalid RGB color $rgbHex")
        }
        if (brightnessPct <= 0) {
            val updated = entity.copy(state = "off", brightnessPct = 0)
            return@synchronized commit(
                updatedEntities = listOf(updated),
                calls = listOf(HomeAssistantCodec.lightTurnOff(entityId)),
                message = "Turned off ${entity.friendlyName}",
            )
        }
        val pct = brightnessPct.coerceIn(1, 100)
        val kelvin = colorTempKelvin?.coerceIn(1000, 10000)
        val call = HomeAssistantCodec.lightTurnOn(
            entityId = entityId,
            brightnessPct = pct,
            colorTempKelvin = kelvin,
            rgbHex = normalizedHex,
        )
        val updated = entity.copy(
            state = "on",
            brightnessPct = pct,
            colorTempKelvin = kelvin ?: if (normalizedHex != null) null else entity.colorTempKelvin,
            rgbHex = normalizedHex ?: if (kelvin != null) null else entity.rgbHex,
        )
        commit(
            updatedEntities = listOf(updated),
            calls = listOf(call),
            message = "Set ${entity.friendlyName} to $pct%",
        )
    }

    fun setThermostat(entityId: String, targetTempC: Double): SmartHomeActionResult =
        synchronized(lock) {
            val entity = _state.value.entityById(entityId)
                ?: return@synchronized failure("Unknown thermostat $entityId")
            if (entity.domain != SmartEntityDomain.CLIMATE) {
                return@synchronized failure("${entity.friendlyName} is not a thermostat")
            }
            if (!targetTempC.isFinite()) {
                return@synchronized failure("Target temperature must be finite")
            }
            val clamped = roundToTwoDecimals(
                targetTempC.coerceIn(SmartHomeConstants.MIN_TEMP_C, SmartHomeConstants.MAX_TEMP_C),
            )
            val call = HomeAssistantCodec.climateSetTemperature(entityId, clamped)
            val updated = entity.copy(
                targetTempC = clamped,
                state = if (entity.state.isBlank() ||
                    entity.state.equals("unknown", ignoreCase = true) ||
                    entity.state.equals("off", ignoreCase = true)
                ) {
                    "heat"
                } else {
                    entity.state
                },
            )
            commit(
                updatedEntities = listOf(updated),
                calls = listOf(call),
                message = "Set ${entity.friendlyName} to ${formatCelsius(clamped)}",
            )
        }

    fun setCoverPosition(entityId: String, positionPct: Int): SmartHomeActionResult =
        synchronized(lock) {
            val entity = _state.value.entityById(entityId)
                ?: return@synchronized failure("Unknown blinds $entityId")
            if (entity.domain != SmartEntityDomain.COVER_BLINDS) {
                return@synchronized failure("${entity.friendlyName} is not a cover/blind")
            }
            val pct = positionPct.coerceIn(0, 100)
            val call = HomeAssistantCodec.coverSetPosition(entityId, pct)
            val updated = entity.copy(
                coverPositionPct = pct,
                state = if (pct == 0) "closed" else "open",
            )
            commit(
                updatedEntities = listOf(updated),
                calls = listOf(call),
                message = "Set ${entity.friendlyName} to $pct%",
            )
        }

    fun setSwitch(entityId: String, on: Boolean): SmartHomeActionResult = synchronized(lock) {
        val entity = _state.value.entityById(entityId)
            ?: return@synchronized failure("Unknown switch $entityId")
        if (entity.domain != SmartEntityDomain.SWITCH) {
            return@synchronized failure("${entity.friendlyName} is not a switch")
        }
        val call = if (on) {
            HomeAssistantCodec.switchTurnOn(entityId)
        } else {
            HomeAssistantCodec.switchTurnOff(entityId)
        }
        val updated = entity.copy(state = if (on) "on" else "off")
        commit(
            updatedEntities = listOf(updated),
            calls = listOf(call),
            message = if (on) "Turned on ${entity.friendlyName}" else "Turned off ${entity.friendlyName}",
        )
    }

    /**
     * Locks or unlocks [entityId]. Without [confirmed] = true this stages a
     * [PendingSecurityConfirmation] and emits no transport call.
     */
    fun setLock(entityId: String, locked: Boolean, confirmed: Boolean = false): SmartHomeActionResult =
        synchronized(lock) {
            val entity = _state.value.entityById(entityId)
                ?: return@synchronized failure("Unknown lock $entityId")
            if (entity.domain != SmartEntityDomain.LOCK) {
                return@synchronized failure("${entity.friendlyName} is not a lock")
            }
            if (!confirmed) {
                return@synchronized stageLockConfirmation(
                    entityIds = listOf(entity.entityId),
                    locked = locked,
                    source = SmartHomeInputSource.API,
                )
            }
            executeLock(entity, locked)
        }

    fun lockEntity(entityId: String, confirmed: Boolean = false): SmartHomeActionResult =
        setLock(entityId, locked = true, confirmed = confirmed)

    fun unlockEntity(entityId: String, confirmed: Boolean = false): SmartHomeActionResult =
        setLock(entityId, locked = false, confirmed = confirmed)

    /** Executes a previously staged LOCK/UNLOCK after explicit confirmation. */
    fun confirmPendingAction(
        confirmationId: String? = null,
        channel: ConfirmationChannel = ConfirmationChannel.VOICE,
    ): SmartHomeActionResult = synchronized(lock) {
        val pending = _state.value.pendingConfirmation
            ?: return@synchronized failure("No pending smart home action to confirm")
        if (confirmationId != null && confirmationId != pending.id) {
            return@synchronized failure("Confirmation id does not match the pending secure action")
        }
        val command = pending.command
        val updated = ArrayList<SpatialSmartEntity>()
        val calls = ArrayList<HomeAssistantServiceCall>()
        for (entityId in command.entityIds) {
            val entity = _state.value.entityById(entityId) ?: continue
            if (entity.domain != SmartEntityDomain.LOCK) continue
            updated += entity.copy(
                locked = command.locked,
                state = if (command.locked) "locked" else "unlocked",
            )
            calls += HomeAssistantCodec.lock(entityId, command.locked)
        }
        if (calls.isEmpty()) {
            _state.value = _state.value.copy(
                pendingConfirmation = null,
                lastMessage = "Pending lock target is no longer available",
            )
            return@synchronized failure("Pending lock target is no longer available")
        }
        val names = updated.joinToString(", ") { it.friendlyName }
        val verb = if (command.locked) "Locked" else "Unlocked"
        val channelLabel = channel.name.lowercase(Locale.US).replace('_', ' ')
        commit(
            updatedEntities = updated,
            calls = calls,
            message = "$verb $names (confirmed via $channelLabel)",
            clearPending = true,
        )
    }

    fun cancelPendingAction(confirmationId: String? = null): Boolean = synchronized(lock) {
        val pending = _state.value.pendingConfirmation ?: return@synchronized false
        if (confirmationId != null && confirmationId != pending.id) return@synchronized false
        _state.value = _state.value.copy(
            pendingConfirmation = null,
            lastMessage = "Cancelled pending lock confirmation",
            lastActionAtMillis = clock(),
        )
        true
    }

    // ── Scenes ───────────────────────────────────────────────────────────────

    /** Applies the cinema / gaming / sleep / focus scene across room hardware. */
    fun activateScene(
        scene: SmartHomeScene,
        source: SmartHomeInputSource = SmartHomeInputSource.API,
    ): SmartHomeActionResult = synchronized(lock) {
        val entities = _state.value.entities
        val updated = ArrayList<SpatialSmartEntity>()
        val calls = ArrayList<HomeAssistantServiceCall>()

        var ambientCounter = 0
        fun nextAmbientHex(palette: List<String>): String {
            val hex = palette[ambientCounter % palette.size]
            ambientCounter++
            return hex
        }

        when (scene) {
            SmartHomeScene.IMAX_CINEMA -> {
                for (entity in entities) {
                    when (entity.domain) {
                        SmartEntityDomain.LIGHT -> {
                            val ambientHex = if (isAmbientLight(entity)) {
                                nextAmbientHex(SmartHomeConstants.AMBIENT_CINEMA_PALETTE)
                            } else {
                                null
                            }
                            val pct = SmartHomeConstants.CINEMA_LIGHT_PCT
                            calls += HomeAssistantCodec.lightTurnOn(
                                entityId = entity.entityId,
                                brightnessPct = pct,
                                rgbHex = ambientHex,
                            )
                            updated += entity.copy(
                                state = "on",
                                brightnessPct = pct,
                                colorTempKelvin = if (ambientHex != null) null else entity.colorTempKelvin,
                                rgbHex = ambientHex ?: entity.rgbHex,
                            )
                        }

                        SmartEntityDomain.COVER_BLINDS -> {
                            val pct = SmartHomeConstants.CINEMA_BLIND_POSITION_PCT
                            calls += HomeAssistantCodec.coverSetPosition(entity.entityId, pct)
                            updated += entity.copy(coverPositionPct = pct, state = "closed")
                        }

                        SmartEntityDomain.CLIMATE -> {
                            val temp = SmartHomeConstants.CINEMA_TARGET_TEMP_C
                            calls += HomeAssistantCodec.climateSetTemperature(entity.entityId, temp)
                            updated += entity.copy(targetTempC = temp, state = "cool")
                        }

                        else -> Unit
                    }
                }
            }

            SmartHomeScene.HYPER_GAMING -> {
                for (entity in entities) {
                    when (entity.domain) {
                        SmartEntityDomain.LIGHT -> {
                            val ambientHex = if (isAmbientLight(entity)) {
                                nextAmbientHex(SmartHomeConstants.AMBIENT_GAMING_PALETTE)
                            } else {
                                null
                            }
                            val pct = SmartHomeConstants.GAMING_LIGHT_PCT
                            calls += HomeAssistantCodec.lightTurnOn(
                                entityId = entity.entityId,
                                brightnessPct = pct,
                                rgbHex = ambientHex,
                            )
                            updated += entity.copy(
                                state = "on",
                                brightnessPct = pct,
                                colorTempKelvin = if (ambientHex != null) null else entity.colorTempKelvin,
                                rgbHex = ambientHex ?: entity.rgbHex,
                            )
                        }

                        SmartEntityDomain.COVER_BLINDS -> {
                            val pct = SmartHomeConstants.GAMING_BLIND_POSITION_PCT
                            calls += HomeAssistantCodec.coverSetPosition(entity.entityId, pct)
                            updated += entity.copy(
                                coverPositionPct = pct,
                                state = if (pct == 0) "closed" else "open",
                            )
                        }

                        SmartEntityDomain.CLIMATE -> {
                            val temp = SmartHomeConstants.GAMING_TARGET_TEMP_C
                            calls += HomeAssistantCodec.climateSetTemperature(entity.entityId, temp)
                            updated += entity.copy(targetTempC = temp, state = "cool")
                        }

                        else -> Unit
                    }
                }
            }

            SmartHomeScene.SLEEP -> {
                for (entity in entities) {
                    when (entity.domain) {
                        SmartEntityDomain.LIGHT -> {
                            calls += HomeAssistantCodec.lightTurnOff(entity.entityId)
                            updated += entity.copy(state = "off", brightnessPct = 0)
                        }

                        SmartEntityDomain.COVER_BLINDS -> {
                            calls += HomeAssistantCodec.coverSetPosition(entity.entityId, 0)
                            updated += entity.copy(coverPositionPct = 0, state = "closed")
                        }

                        SmartEntityDomain.CLIMATE -> {
                            val temp = SmartHomeConstants.SLEEP_TARGET_TEMP_C
                            calls += HomeAssistantCodec.climateSetTemperature(entity.entityId, temp)
                            updated += entity.copy(targetTempC = temp, state = "heat")
                        }

                        else -> Unit
                    }
                }
            }

            SmartHomeScene.FOCUS_POD -> {
                for (entity in entities) {
                    when (entity.domain) {
                        SmartEntityDomain.LIGHT -> {
                            val pct = SmartHomeConstants.FOCUS_LIGHT_PCT
                            val kelvin = SmartHomeConstants.FOCUS_COLOR_TEMP_KELVIN
                            calls += HomeAssistantCodec.lightTurnOn(
                                entityId = entity.entityId,
                                brightnessPct = pct,
                                colorTempKelvin = kelvin,
                            )
                            updated += entity.copy(
                                state = "on",
                                brightnessPct = pct,
                                colorTempKelvin = kelvin,
                                rgbHex = null,
                            )
                        }

                        SmartEntityDomain.COVER_BLINDS -> {
                            val pct = SmartHomeConstants.FOCUS_BLIND_POSITION_PCT
                            calls += HomeAssistantCodec.coverSetPosition(entity.entityId, pct)
                            updated += entity.copy(coverPositionPct = pct, state = "open")
                        }

                        SmartEntityDomain.CLIMATE -> {
                            val temp = SmartHomeConstants.FOCUS_TARGET_TEMP_C
                            calls += HomeAssistantCodec.climateSetTemperature(entity.entityId, temp)
                            updated += entity.copy(targetTempC = temp, state = "heat")
                        }

                        else -> Unit
                    }
                }
            }
        }

        val result = commit(
            updatedEntities = updated,
            calls = calls,
            message = "Activated ${scene.displayName} scene (${calls.size} service calls)",
            scene = scene,
            activeSceneUpdate = true,
            clearPending = true,
        )
        result.copy(scene = scene)
    }

    /**
     * Hook for Blood Aura mode changes. Entering `IMAX_CINEMA` automatically
     * activates the cinema smart-home scene, `HYPER_GAMING` activates gaming
     * and `FOCUS_POD` activates focus. Other modes leave the room untouched.
     */
    fun applyAuraMode(mode: AuraMode): SmartHomeActionResult? {
        val scene = SmartHomeScene.fromAuraMode(mode) ?: return null
        return activateScene(scene, SmartHomeInputSource.SCENE)
    }

    fun onAuraModeChanged(mode: AuraMode): SmartHomeActionResult? = applyAuraMode(mode)

    // ── Voice + gaze-pinch resolution ────────────────────────────────────────

    /** Pure parser for a voice utterance against the currently loaded entities. */
    fun resolveVoiceIntent(utterance: String): SmartHomeIntent = synchronized(lock) {
        val raw = utterance.trim()
        if (raw.isEmpty()) return@synchronized SmartHomeIntent.Unrecognized("Voice command was empty")
        val normalized = normalizeUtterance(raw)
        val tokens = normalized.split(' ').filter { it.isNotEmpty() }

        if (_state.value.pendingConfirmation != null) {
            if (normalized in CONFIRM_PHRASES || normalized.startsWith("confirm ")) {
                return@synchronized SmartHomeIntent.ConfirmPending
            }
            if (normalized in CANCEL_PHRASES || normalized.startsWith("cancel ")) {
                return@synchronized SmartHomeIntent.CancelPending
            }
        }

        SmartHomeScene.fromVoicePhrase(normalized)?.let { scene ->
            return@synchronized SmartHomeIntent.ActivateScene(scene)
        }

        val entities = _state.value.entities

        // Lock / unlock (security: staging confirmation happens in handler).
        val wantsUnlock = tokens.any { it == "unlock" || it == "unsecure" }
        val wantsLock = !wantsUnlock && tokens.any { it == "lock" || it == "secure" }
        if (wantsLock || wantsUnlock) {
            val lockCandidates = entities.filter { it.domain == SmartEntityDomain.LOCK }
            if (lockCandidates.isNotEmpty()) {
                val targets = selectTargets(lockCandidates, normalized, SmartEntityDomain.LOCK)
                if (targets.isNotEmpty()) {
                    return@synchronized SmartHomeIntent.SetLockState(
                        entityIds = targets.map { it.entityId },
                        locked = wantsLock,
                    )
                }
            }
            return@synchronized SmartHomeIntent.Unrecognized("No matching lock for \"$raw\"")
        }

        // Lights.
        val mentionsLight = tokens.any {
            it == "light" || it == "lights" || it == "lamp" || it == "lamps" ||
                it == "dim" || it == "dimmer" || it == "brighten" || it == "brightness"
        }
        if (mentionsLight) {
            val lightCandidates = entities.filter { it.domain == SmartEntityDomain.LIGHT }
            if (lightCandidates.isNotEmpty()) {
                val parsedPct = parsePercentage(normalized)
                val rgbHex = parseColorHex(normalized)
                val kelvin = if (rgbHex == null) parseColorTemperature(normalized) else null
                val off = tokens.any { it == "off" } && !tokens.any { it == "on" }
                val on = tokens.any { it == "on" } && !tokens.any { it == "off" }
                val brightness = when {
                    parsedPct != null -> parsedPct
                    off -> 0
                    on -> 100
                    tokens.any { it == "brighten" || it == "brighter" || it == "max" || it == "full" } -> 100
                    tokens.any { it == "dim" || it == "dimmer" } -> 20
                    rgbHex != null || kelvin != null -> 100
                    else -> null
                }
                if (brightness != null) {
                    val targets = selectTargets(lightCandidates, normalized, SmartEntityDomain.LIGHT)
                    if (targets.isNotEmpty()) {
                        return@synchronized SmartHomeIntent.SetLights(
                            entityIds = targets.map { it.entityId },
                            brightnessPct = brightness.coerceIn(0, 100),
                            colorTempKelvin = kelvin,
                            rgbHex = rgbHex,
                        )
                    }
                    return@synchronized SmartHomeIntent.Unrecognized("No matching lights for \"$raw\"")
                }
            }
        }

        // Thermostat / climate.
        val mentionsClimate = tokens.any {
            it == "thermostat" || it == "temperature" || it == "climate" ||
                it == "heating" || it == "cooling"
        } || (tokens.any { it == "heat" || it == "cool" } && tokens.any { it == "to" })
        if (mentionsClimate) {
            val climateCandidates = entities.filter { it.domain == SmartEntityDomain.CLIMATE }
            val targetTemp = parseTemperatureTarget(normalized)
            if (climateCandidates.isNotEmpty() && targetTemp != null) {
                val targets = selectTargets(climateCandidates, normalized, SmartEntityDomain.CLIMATE)
                if (targets.isNotEmpty()) {
                    return@synchronized SmartHomeIntent.SetThermostat(
                        entityIds = targets.map { it.entityId },
                        targetTempC = targetTemp,
                    )
                }
                return@synchronized SmartHomeIntent.Unrecognized("No matching thermostat for \"$raw\"")
            }
        }

        // Blinds / covers.
        val mentionsCover = tokens.any {
            it == "blind" || it == "blinds" || it == "shade" || it == "shades" ||
                it == "curtain" || it == "curtains" || it == "cover" || it == "covers"
        }
        if (mentionsCover) {
            val coverCandidates = entities.filter { it.domain == SmartEntityDomain.COVER_BLINDS }
            if (coverCandidates.isNotEmpty()) {
                val parsedPct = parsePercentage(normalized)
                val opening = tokens.any { it == "open" || it == "raise" || it == "up" || it == "opening" }
                val closing = tokens.any { it == "close" || it == "shut" || it == "lower" || it == "down" || it == "closing" }
                val position = when {
                    parsedPct != null -> parsedPct
                    opening && !closing -> 100
                    closing && !opening -> 0
                    tokens.any { it == "half" || it == "halfway" } -> 50
                    else -> null
                }
                if (position != null) {
                    val targets = selectTargets(coverCandidates, normalized, SmartEntityDomain.COVER_BLINDS)
                    if (targets.isNotEmpty()) {
                        return@synchronized SmartHomeIntent.SetCovers(
                            entityIds = targets.map { it.entityId },
                            positionPct = position.coerceIn(0, 100),
                        )
                    }
                    return@synchronized SmartHomeIntent.Unrecognized("No matching blinds for \"$raw\"")
                }
            }
        }

        // Switches.
        val mentionsSwitch = tokens.any {
            it == "switch" || it == "switches" || it == "fan" || it == "plug" ||
                it == "outlet" || it == "outlets"
        }
        if (mentionsSwitch) {
            val switchCandidates = entities.filter { it.domain == SmartEntityDomain.SWITCH }
            val on = tokens.any { it == "on" } && !tokens.any { it == "off" }
            val off = tokens.any { it == "off" } && !tokens.any { it == "on" }
            if (switchCandidates.isNotEmpty() && (on || off)) {
                val targets = selectTargets(switchCandidates, normalized, SmartEntityDomain.SWITCH)
                if (targets.isNotEmpty()) {
                    return@synchronized SmartHomeIntent.SetSwitches(
                        entityIds = targets.map { it.entityId },
                        on = on,
                    )
                }
                return@synchronized SmartHomeIntent.Unrecognized("No matching switch for \"$raw\"")
            }
        }

        SmartHomeIntent.Unrecognized("No matching smart home command for \"$raw\"")
    }

    /**
     * Resolves and executes a voice utterance. LOCK/UNLOCK intents are staged
     * as a [PendingSecurityConfirmation] unless [confirmed] = true.
     */
    fun handleVoiceCommand(
        utterance: String,
        confirmed: Boolean = false,
    ): SmartHomeActionResult = synchronized(lock) {
        when (val intent = resolveVoiceIntent(utterance)) {
            is SmartHomeIntent.Unrecognized -> failure(intent.reason)

            SmartHomeIntent.ConfirmPending -> confirmPendingAction(channel = ConfirmationChannel.VOICE)

            SmartHomeIntent.CancelPending -> {
                if (cancelPendingAction()) {
                    SmartHomeActionResult(success = true, message = "Cancelled pending secure action")
                } else {
                    failure("No pending secure action to cancel")
                }
            }

            is SmartHomeIntent.ActivateScene -> activateScene(intent.scene, SmartHomeInputSource.VOICE)

            is SmartHomeIntent.SetLights -> executeVoiceLights(intent)

            is SmartHomeIntent.SetThermostat -> executeVoiceThermostat(intent)

            is SmartHomeIntent.SetCovers -> executeVoiceCovers(intent)

            is SmartHomeIntent.SetSwitches -> executeVoiceSwitches(intent)

            is SmartHomeIntent.SetLockState -> {
                val locks = intent.entityIds
                    .mapNotNull { _state.value.entityById(it) }
                    .filter { it.domain == SmartEntityDomain.LOCK }
                if (locks.isEmpty()) {
                    return@synchronized failure("No matching lock")
                }
                if (!confirmed) {
                    stageLockConfirmation(
                        entityIds = locks.map { it.entityId },
                        locked = intent.locked,
                        source = SmartHomeInputSource.VOICE,
                    )
                } else {
                    val updated = locks.map {
                        it.copy(
                            locked = intent.locked,
                            state = if (intent.locked) "locked" else "unlocked",
                        )
                    }
                    val calls = locks.map { HomeAssistantCodec.lock(it.entityId, intent.locked) }
                    val verb = if (intent.locked) "Locked" else "Unlocked"
                    commit(
                        updatedEntities = updated,
                        calls = calls,
                        message = "$verb ${locks.joinToString(", ") { it.friendlyName }}",
                        clearPending = true,
                    )
                }
            }
        }
    }

    /**
     * Handles a gaze + pinch gesture on a floating wall widget. LOCK widgets
     * require explicit second confirmation: first pinch stages the prompt,
     * then [confirmPendingAction] or a pinch with `confirmed = true` commits.
     */
    fun handleGazePinch(
        entityId: String,
        confirmed: Boolean = false,
    ): SmartHomeActionResult = synchronized(lock) {
        val entity = _state.value.entityById(entityId)
            ?: return@synchronized failure("Unknown smart entity $entityId")
        when (entity.domain) {
            SmartEntityDomain.LIGHT -> {
                if (entity.state.equals("on", ignoreCase = true)) {
                    val updated = entity.copy(state = "off", brightnessPct = 0)
                    commit(
                        updatedEntities = listOf(updated),
                        calls = listOf(HomeAssistantCodec.lightTurnOff(entityId)),
                        message = "Turned off ${entity.friendlyName}",
                    )
                } else {
                    val pct = entity.brightnessPct?.takeIf { it > 0 } ?: 100
                    val call = HomeAssistantCodec.lightTurnOn(
                        entityId = entityId,
                        brightnessPct = pct,
                        colorTempKelvin = entity.colorTempKelvin,
                        rgbHex = entity.rgbHex,
                    )
                    val updated = entity.copy(state = "on", brightnessPct = pct)
                    commit(
                        updatedEntities = listOf(updated),
                        calls = listOf(call),
                        message = "Turned on ${entity.friendlyName} to $pct%",
                    )
                }
            }

            SmartEntityDomain.SWITCH -> {
                val turningOn = !entity.state.equals("on", ignoreCase = true)
                val call = if (turningOn) {
                    HomeAssistantCodec.switchTurnOn(entityId)
                } else {
                    HomeAssistantCodec.switchTurnOff(entityId)
                }
                val updated = entity.copy(state = if (turningOn) "on" else "off")
                commit(
                    updatedEntities = listOf(updated),
                    calls = listOf(call),
                    message = if (turningOn) "Turned on ${entity.friendlyName}" else "Turned off ${entity.friendlyName}",
                )
            }

            SmartEntityDomain.COVER_BLINDS -> {
                val current = entity.coverPositionPct ?: 0
                val target = if (current <= 0) 100 else 0
                val updated = entity.copy(
                    coverPositionPct = target,
                    state = if (target == 0) "closed" else "open",
                )
                commit(
                    updatedEntities = listOf(updated),
                    calls = listOf(HomeAssistantCodec.coverSetPosition(entityId, target)),
                    message = "Set ${entity.friendlyName} to $target%",
                )
            }

            SmartEntityDomain.MEDIA_PLAYER -> {
                val playing = entity.state.equals("playing", ignoreCase = true)
                val updated = entity.copy(state = if (playing) "paused" else "playing")
                commit(
                    updatedEntities = listOf(updated),
                    calls = listOf(HomeAssistantCodec.mediaPlayPause(entityId)),
                    message = if (playing) "Paused ${entity.friendlyName}" else "Playing ${entity.friendlyName}",
                )
            }

            SmartEntityDomain.SCENE -> {
                val updated = entity.copy(state = "on")
                commit(
                    updatedEntities = listOf(updated),
                    calls = listOf(HomeAssistantCodec.sceneTurnOn(entityId)),
                    message = "Activated scene ${entity.friendlyName}",
                )
            }

            SmartEntityDomain.LOCK -> {
                val targetLocked = !(entity.locked ?: entity.state.equals("locked", ignoreCase = true))
                if (!confirmed) {
                    stageLockConfirmation(
                        entityIds = listOf(entity.entityId),
                        locked = targetLocked,
                        source = SmartHomeInputSource.GAZE_PINCH,
                    )
                } else {
                    executeLock(entity, targetLocked)
                }
            }

            SmartEntityDomain.CLIMATE, SmartEntityDomain.SENSOR ->
                failure("${entity.friendlyName} does not support a gaze-pinch toggle")
        }
    }

    // ── Internal execution helpers ───────────────────────────────────────────

    private fun executeVoiceLights(intent: SmartHomeIntent.SetLights): SmartHomeActionResult {
        val updated = ArrayList<SpatialSmartEntity>()
        val calls = ArrayList<HomeAssistantServiceCall>()
        for (entityId in intent.entityIds) {
            val entity = _state.value.entityById(entityId) ?: continue
            if (entity.domain != SmartEntityDomain.LIGHT) continue
            if (intent.brightnessPct <= 0) {
                calls += HomeAssistantCodec.lightTurnOff(entityId)
                updated += entity.copy(state = "off", brightnessPct = 0)
            } else {
                val call = try {
                    HomeAssistantCodec.lightTurnOn(
                        entityId = entityId,
                        brightnessPct = intent.brightnessPct,
                        colorTempKelvin = intent.colorTempKelvin,
                        rgbHex = intent.rgbHex,
                    )
                } catch (e: SmartHomeCodecException) {
                    continue
                }
                calls += call
                updated += entity.copy(
                    state = "on",
                    brightnessPct = intent.brightnessPct,
                    colorTempKelvin = intent.colorTempKelvin
                        ?: if (intent.rgbHex != null) null else entity.colorTempKelvin,
                    rgbHex = intent.rgbHex
                        ?: if (intent.colorTempKelvin != null) null else entity.rgbHex,
                )
            }
        }
        if (updated.isEmpty()) return failure("No matching lights")
        val names = updated.joinToString(", ") { it.friendlyName }
        val message = buildString {
            if (intent.brightnessPct <= 0) {
                append("Turned off $names")
            } else {
                append("Set $names to ${intent.brightnessPct}%")
                if (intent.rgbHex != null) append(" (${intent.rgbHex})")
                if (intent.colorTempKelvin != null) append(" (${intent.colorTempKelvin}K)")
            }
        }
        return commit(updatedEntities = updated, calls = calls, message = message)
    }

    private fun executeVoiceThermostat(intent: SmartHomeIntent.SetThermostat): SmartHomeActionResult {
        val updated = ArrayList<SpatialSmartEntity>()
        val calls = ArrayList<HomeAssistantServiceCall>()
        val clamped = roundToTwoDecimals(
            intent.targetTempC.coerceIn(SmartHomeConstants.MIN_TEMP_C, SmartHomeConstants.MAX_TEMP_C),
        )
        for (entityId in intent.entityIds) {
            val entity = _state.value.entityById(entityId) ?: continue
            if (entity.domain != SmartEntityDomain.CLIMATE) continue
            calls += HomeAssistantCodec.climateSetTemperature(entityId, clamped)
            updated += entity.copy(
                targetTempC = clamped,
                state = if (entity.state.isBlank() ||
                    entity.state.equals("unknown", ignoreCase = true) ||
                    entity.state.equals("off", ignoreCase = true)
                ) {
                    "heat"
                } else {
                    entity.state
                },
            )
        }
        if (updated.isEmpty()) return failure("No matching thermostat")
        val names = updated.joinToString(", ") { it.friendlyName }
        return commit(
            updatedEntities = updated,
            calls = calls,
            message = "Set $names to ${formatCelsius(clamped)}",
        )
    }

    private fun executeVoiceCovers(intent: SmartHomeIntent.SetCovers): SmartHomeActionResult {
        val updated = ArrayList<SpatialSmartEntity>()
        val calls = ArrayList<HomeAssistantServiceCall>()
        val pct = intent.positionPct.coerceIn(0, 100)
        for (entityId in intent.entityIds) {
            val entity = _state.value.entityById(entityId) ?: continue
            if (entity.domain != SmartEntityDomain.COVER_BLINDS) continue
            calls += HomeAssistantCodec.coverSetPosition(entityId, pct)
            updated += entity.copy(
                coverPositionPct = pct,
                state = if (pct == 0) "closed" else "open",
            )
        }
        if (updated.isEmpty()) return failure("No matching blinds")
        val names = updated.joinToString(", ") { it.friendlyName }
        return commit(
            updatedEntities = updated,
            calls = calls,
            message = "Set $names to $pct%",
        )
    }

    private fun executeVoiceSwitches(intent: SmartHomeIntent.SetSwitches): SmartHomeActionResult {
        val updated = ArrayList<SpatialSmartEntity>()
        val calls = ArrayList<HomeAssistantServiceCall>()
        for (entityId in intent.entityIds) {
            val entity = _state.value.entityById(entityId) ?: continue
            if (entity.domain != SmartEntityDomain.SWITCH) continue
            calls += if (intent.on) {
                HomeAssistantCodec.switchTurnOn(entityId)
            } else {
                HomeAssistantCodec.switchTurnOff(entityId)
            }
            updated += entity.copy(state = if (intent.on) "on" else "off")
        }
        if (updated.isEmpty()) return failure("No matching switch")
        val names = updated.joinToString(", ") { it.friendlyName }
        val verb = if (intent.on) "Turned on" else "Turned off"
        return commit(updatedEntities = updated, calls = calls, message = "$verb $names")
    }

    private fun executeLock(
        entity: SpatialSmartEntity,
        locked: Boolean,
    ): SmartHomeActionResult {
        val call = HomeAssistantCodec.lock(entity.entityId, locked)
        val updated = entity.copy(
            locked = locked,
            state = if (locked) "locked" else "unlocked",
        )
        val verb = if (locked) "Locked" else "Unlocked"
        return commit(
            updatedEntities = listOf(updated),
            calls = listOf(call),
            message = "$verb ${entity.friendlyName}",
            clearPending = true,
        )
    }

    private fun stageLockConfirmation(
        entityIds: List<String>,
        locked: Boolean,
        source: SmartHomeInputSource,
    ): SmartHomeActionResult {
        val names = entityIds.mapNotNull { _state.value.entityById(it)?.friendlyName }
        val label = if (names.isEmpty()) "smart lock" else names.joinToString(", ")
        val verb = if (locked) "Lock" else "Unlock"
        val pending = PendingSecurityConfirmation(
            id = idGenerator(),
            command = SmartHomeCommand.SetLock(entityIds = entityIds, locked = locked),
            prompt = "Confirm: $verb $label? Voice confirmation or pinch confirm required.",
            source = source,
            createdAtMillis = clock(),
        )
        _state.value = _state.value.copy(
            pendingConfirmation = pending,
            lastMessage = pending.prompt,
            lastActionAtMillis = clock(),
        )
        return SmartHomeActionResult(
            success = false,
            message = pending.prompt,
            confirmationRequired = true,
            pendingConfirmation = pending,
        )
    }

    private data class DispatchOutcome(
        val failedCount: Int,
        val firstError: String?,
    )

    private fun dispatch(calls: List<HomeAssistantServiceCall>): DispatchOutcome {
        var failed = 0
        var firstError: String? = null
        for (call in calls) {
            val delivery = try {
                transportSink.send(call)
            } catch (e: Exception) {
                SmartHomeDelivery(
                    delivered = false,
                    error = e.message ?: e.javaClass.simpleName,
                )
            }
            if (!delivery.delivered) {
                failed++
                if (firstError == null) {
                    firstError = HomeAssistantCodec.redactSensitive(
                        delivery.error?.takeIf { it.isNotBlank() } ?: "Transport delivery failed",
                    )
                }
            }
        }
        return DispatchOutcome(failedCount = failed, firstError = firstError)
    }

    private fun commit(
        updatedEntities: List<SpatialSmartEntity>,
        calls: List<HomeAssistantServiceCall>,
        message: String,
        scene: SmartHomeScene? = null,
        activeSceneUpdate: Boolean = false,
        clearPending: Boolean = false,
    ): SmartHomeActionResult {
        val outcome = dispatch(calls)
        val finalMessage = if (outcome.failedCount == 0) {
            message
        } else {
            "$message (${outcome.failedCount} service call(s) failed: ${outcome.firstError})"
        }
        val updated = sanitizeEntities(updatedEntities)

        synchronized(lock) {
            val current = _state.value
            val byId = LinkedHashMap<String, SpatialSmartEntity>()
            current.entities.forEach { byId[it.entityId] = it }
            updated.forEach { byId[it.entityId] = it }
            _state.value = current.copy(
                entities = byId.values.toList(),
                activeScene = if (activeSceneUpdate) scene else current.activeScene,
                pendingConfirmation = if (clearPending) null else current.pendingConfirmation,
                lastMessage = finalMessage,
                lastActionAtMillis = clock(),
                totalCalls = current.totalCalls + calls.size,
                failedCalls = current.failedCalls + outcome.failedCount,
                recentServiceCalls = (current.recentServiceCalls + calls).takeLast(MAX_RECENT_CALLS),
            )
        }

        return SmartHomeActionResult(
            success = outcome.failedCount == 0,
            message = finalMessage,
            calls = calls,
            updatedEntities = updated,
            scene = scene,
            failedCalls = outcome.failedCount,
        )
    }

    private fun failure(message: String): SmartHomeActionResult {
        val safeMessage = HomeAssistantCodec.redactSensitive(message)
        synchronized(lock) {
            _state.value = _state.value.copy(
                lastMessage = safeMessage,
                lastActionAtMillis = clock(),
            )
        }
        return SmartHomeActionResult(success = false, message = safeMessage)
    }

    // ── Target + utterance parsing helpers ───────────────────────────────────

    private fun selectTargets(
        candidates: List<SpatialSmartEntity>,
        normalizedText: String,
        domain: SmartEntityDomain,
    ): List<SpatialSmartEntity> {
        if (candidates.isEmpty()) return emptyList()
        val textTokens = normalizedText.split(' ').filter { it.isNotEmpty() }.toSet()
        val paddedText = " $normalizedText "

        // 1. Explicit room mention: "living room lights", "bedroom blinds".
        val roomMatched = candidates.filter { entity ->
            val roomKey = normalizeTextKey(entity.roomId)
            roomKey.isNotEmpty() && paddedText.contains(" $roomKey ")
        }
        if (roomMatched.isNotEmpty()) {
            val roomTokens = roomMatched
                .flatMap { normalizeTextKey(it.roomId).split(' ') }
                .filter { it.isNotEmpty() }
                .toSet()
            return narrowByEntityName(roomMatched, textTokens - roomTokens) ?: roomMatched
        }

        // 2. Entity name match: "desk lamp", "front door lock".
        val nameMatched = narrowByEntityName(candidates, textTokens)
        if (nameMatched != null) return nameMatched

        // 3. Reject explicit unknown qualifiers ("kitchen lights" when no kitchen exists).
        if (hasUnmatchedQualifier(candidates, normalizedText, domain)) return emptyList()

        return candidates
    }

    private fun narrowByEntityName(
        candidates: List<SpatialSmartEntity>,
        textTokens: Set<String>,
    ): List<SpatialSmartEntity>? {
        val scored = candidates.map { entity ->
            val tokens = entityMatchTokens(entity)
            entity to tokens.count { it in textTokens }
        }
        val max = scored.maxOf { it.second }
        if (max <= 0) return null
        return scored.filter { it.second == max }.map { it.first }
    }

    private fun hasUnmatchedQualifier(
        candidates: List<SpatialSmartEntity>,
        normalizedText: String,
        domain: SmartEntityDomain,
    ): Boolean {
        val domainNouns = when (domain) {
            SmartEntityDomain.LIGHT -> setOf("light", "lights", "lamp", "lamps")
            SmartEntityDomain.CLIMATE -> setOf("thermostat", "temperature", "climate")
            SmartEntityDomain.COVER_BLINDS ->
                setOf("blind", "blinds", "shade", "shades", "curtain", "curtains", "cover", "covers")
            SmartEntityDomain.LOCK -> setOf("lock", "locks")
            SmartEntityDomain.SWITCH -> setOf("switch", "switches", "fan", "plug", "outlet", "outlets")
            else -> emptySet()
        }
        if (domainNouns.isEmpty()) return false
        val tokens = normalizedText.split(' ').filter { it.isNotEmpty() }
        val nounIndex = tokens.indexOfFirst { it in domainNouns }
        if (nounIndex <= 0) return false
        val qualifiers = tokens.take(nounIndex).filter { token ->
            token !in UTTERANCE_FILLER_WORDS &&
                token !in DOMAIN_STOP_WORDS &&
                token.toIntOrNull() == null
        }
        if (qualifiers.isEmpty()) return false
        val known = candidates.flatMap { entityMatchTokens(it) + normalizeTextKey(it.roomId).split(' ') }.toSet()
        return qualifiers.none { it in known }
    }

    private fun entityMatchTokens(entity: SpatialSmartEntity): Set<String> {
        val nameTokens = normalizeUtterance(entity.friendlyName).split(' ')
        val idTokens = normalizeUtterance(entity.entityId.substringAfter('.', "").replace('_', ' ')).split(' ')
        return (nameTokens + idTokens)
            .filter { it.length >= 2 && it.toIntOrNull() == null && it !in DOMAIN_STOP_WORDS && it !in UTTERANCE_FILLER_WORDS }
            .toSet()
    }

    private fun parsePercentage(normalized: String): Int? {
        Regex("""(\d{1,3})\s*(?:%|percent)""").find(normalized)?.let { match ->
            return match.groupValues[1].toIntOrNull()?.coerceIn(0, 100)
        }
        Regex("""\b(?:to|at)\s+(\d{1,3})\b""").find(normalized)?.let { match ->
            return match.groupValues[1].toIntOrNull()?.coerceIn(0, 100)
        }
        return null
    }

    private fun parseTemperatureTarget(normalized: String): Double? {
        val unitRegex = Regex("""(-?\d+(?:\.\d+)?)\s*(°\s*[cf]|degrees?\s*(?:fahrenheit|celsius|[cf])|[cf]\b)""")
        val match = unitRegex.find(normalized)
        val numberMatch = match ?: Regex("""(-?\d+(?:\.\d+)?)""").find(normalized)
        val value = numberMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        val unitText = match?.groupValues?.getOrNull(2).orEmpty().lowercase(Locale.US)
        val fahrenheit = unitText.contains('f') ||
            Regex("""\bfahrenheit\b""").containsMatchIn(normalized)
        val celsius = if (fahrenheit) HomeAssistantCodec.fahrenheitToCelsius(value) else value
        return roundToTwoDecimals(celsius.coerceIn(SmartHomeConstants.MIN_TEMP_C, SmartHomeConstants.MAX_TEMP_C))
    }

    private fun parseColorHex(normalized: String): String? {
        for ((name, hex) in NAMED_COLORS) {
            if (Regex("\\b${Regex.escape(name)}\\b").containsMatchIn(normalized)) return hex
        }
        Regex("""(#[0-9a-f]{6})\b""").find(normalized)?.let { return it.groupValues[1].uppercase(Locale.US) }
        return null
    }

    private fun parseColorTemperature(normalized: String): Int? {
        Regex("""\b(\d{4})\s*k\b""").find(normalized)?.let { match ->
            return match.groupValues[1].toIntOrNull()?.coerceIn(1000, 10000)
        }
        if (Regex("""\bwarm\b""").containsMatchIn(normalized)) return 2700
        if (Regex("""\b(?:cool|daylight)\b""").containsMatchIn(normalized)) return 5000
        if (Regex("""\bsoft\b""").containsMatchIn(normalized)) return 3000
        return null
    }

    private fun sanitizeEntities(entities: List<SpatialSmartEntity>): List<SpatialSmartEntity> {
        val seen = LinkedHashMap<String, SpatialSmartEntity>()
        for (entity in entities) {
            if (entity.entityId.isBlank()) continue
            seen[entity.entityId] = entity.copy(
                friendlyName = entity.friendlyName.ifBlank { entity.entityId },
                brightnessPct = entity.brightnessPct?.coerceIn(0, 100),
                colorTempKelvin = entity.colorTempKelvin?.coerceIn(1000, 10000),
                rgbHex = entity.rgbHex?.let { HomeAssistantCodec.normalizeHex(it) },
                targetTempC = entity.targetTempC?.takeIf { it.isFinite() }?.coerceIn(
                    SmartHomeConstants.MIN_TEMP_C,
                    SmartHomeConstants.MAX_TEMP_C,
                ),
                currentTempC = entity.currentTempC?.takeIf { it.isFinite() },
                coverPositionPct = entity.coverPositionPct?.coerceIn(0, 100),
                anchorX = entity.anchorX.finiteOrZero(),
                anchorY = entity.anchorY.finiteOrZero(),
                anchorZ = entity.anchorZ.finiteOrZero(),
                state = entity.state.ifBlank { "unknown" },
            )
        }
        return seen.values.toList()
    }

    private fun mergeSpatialMetadata(
        fresh: SpatialSmartEntity,
        previous: SpatialSmartEntity,
    ): SpatialSmartEntity {
        val keepPreviousAnchor = previous.pinnedToRoom && !fresh.pinnedToRoom
        return fresh.copy(
            roomId = fresh.roomId.ifBlank { previous.roomId },
            anchorX = if (keepPreviousAnchor) previous.anchorX else fresh.anchorX,
            anchorY = if (keepPreviousAnchor) previous.anchorY else fresh.anchorY,
            anchorZ = if (keepPreviousAnchor) previous.anchorZ else fresh.anchorZ,
            pinnedToRoom = fresh.pinnedToRoom || previous.pinnedToRoom,
        )
    }

    private fun isAmbientLight(entity: SpatialSmartEntity): Boolean {
        val haystack = "${entity.entityId} ${entity.friendlyName} ${entity.roomId}".lowercase(Locale.US)
        return AMBIENT_KEYWORDS.any { keyword -> haystack.contains(keyword) }
    }

    companion object {
        private const val MAX_RECENT_CALLS = 32

        private val CONFIRM_PHRASES = setOf(
            "confirm",
            "yes",
            "yes confirm",
            "confirm lock",
            "confirm unlock",
            "yes lock it",
            "yes unlock it",
            "do it",
            "lock it",
            "unlock it",
            "i confirm",
        )
        private val CANCEL_PHRASES = setOf(
            "cancel",
            "no",
            "never mind",
            "nevermind",
            "stop",
            "abort",
            "cancel lock",
            "cancel unlock",
        )
        private val DOMAIN_STOP_WORDS = setOf(
            "the", "a", "an", "please", "smart", "all", "my", "our", "turn", "set",
            "to", "on", "off", "up", "down", "in", "of", "and", "at", "for", "with",
            "scene", "mode", "light", "lights", "lamp", "lamps", "blind", "blinds",
            "shade", "shades", "curtain", "curtains", "cover", "covers", "thermostat",
            "temperature", "climate", "switch", "switches", "lock", "locks", "unlock",
            "secure", "device", "devices", "room", "this", "that", "it", "them",
        )
        private val UTTERANCE_FILLER_WORDS = setOf(
            "dim", "dimmer", "brighten", "brighter", "brightness", "max", "full",
            "open", "opening", "close", "closing", "shut", "raise", "lower", "half",
            "halfway", "heat", "cool", "heating", "cooling", "increase", "decrease",
            "percent", "degrees", "fahrenheit", "celsius", "activate", "start", "run",
            "engage", "good", "night", "movie", "bedtime", "work", "game", "gaming",
            "sleep", "cinema", "focus", "warm", "cool", "daylight", "soft",
            "crimson", "red", "indigo", "purple", "violet", "cyan", "blue", "green",
            "pink", "amber", "orange", "white",
        )
        private val NAMED_COLORS = listOf(
            "crimson" to "#DC143C",
            "red" to "#DC143C",
            "indigo" to "#4B0082",
            "purple" to "#8B5CF6",
            "violet" to "#8B5CF6",
            "cyan" to "#22D3EE",
            "blue" to "#2563EB",
            "green" to "#22C55E",
            "pink" to "#FF3B5C",
            "amber" to "#F59E0B",
            "orange" to "#F97316",
            "white" to "#FFFFFF",
        )
        private val AMBIENT_KEYWORDS = listOf("ambient", "strip", "hue", "backlight", "accent", "led")
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Shared helpers
// ─────────────────────────────────────────────────────────────────────────────

private fun normalizeUtterance(text: String): String = text
    .lowercase(Locale.US)
    .replace(Regex("[^a-z0-9%.°\\-]+"), " ")
    .replace(Regex("\\s+"), " ")
    .trim()

private fun normalizeTextKey(text: String): String = text
    .lowercase(Locale.US)
    .replace(Regex("[^a-z0-9]+"), " ")
    .replace(Regex("\\s+"), " ")
    .trim()

private fun Float.finiteOrZero(): Float = if (isFinite()) this else 0f

private fun roundToTwoDecimals(value: Double): Double =
    kotlin.math.round(value * 100.0) / 100.0

private fun formatCelsius(value: Double): String =
    String.format(Locale.US, "%.1f°C", value)
