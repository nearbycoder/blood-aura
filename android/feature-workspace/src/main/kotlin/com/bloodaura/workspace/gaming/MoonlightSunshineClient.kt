package com.bloodaura.workspace.gaming

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.net.URLEncoder
import kotlin.math.roundToInt
import kotlin.random.Random

// ── Serialized models ───────────────────────────────────────────────────────

/**
 * A paired / discoverable Sunshine host on the local network.
 *
 * Default ports match the Sunshine / Moonlight GameStream protocol:
 * HTTP 47989 and HTTPS 47984.
 */
@Serializable
data class SunshineHost(
    val id: String = "",
    val name: String = "",
    val address: String = "",
    val httpPort: Int = 47989,
    val httpsPort: Int = 47984,
    val macAddress: String = "",
    val paired: Boolean = false,
    val uniqueId: String = "",
    val gpuType: String = "",
    val supportsHevc10Bit: Boolean = false,
    val supportsAv1: Boolean = false,
) {
    val httpBaseUrl: String get() = MoonlightSunshineClient.buildBaseUrl(this, useHttps = false)
    val httpsBaseUrl: String get() = MoonlightSunshineClient.buildBaseUrl(this, useHttps = true)
}

/** Video codecs supported by Moonlight / Sunshine streaming sessions. */
@Serializable
enum class StreamVideoCodec(val wire: String, val label: String) {
    H264("h264", "H.264"),
    HEVC("hevc", "HEVC"),
    HEVC_HDR10("hevc_hdr10", "HEVC HDR10"),
    AV1("av1", "AV1"),
    ;
}

/** Curated Aura streaming presets for the 120 Hz Micro-OLED spatial display. */
@Serializable
enum class StreamPreset(
    val label: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrateKbps: Int,
    val hdr: Boolean,
    val codec: StreamVideoCodec,
) {
    AURA_120HZ_COMPETITIVE(
        label = "Aura 120Hz Competitive",
        width = 1920,
        height = 1200,
        fps = 120,
        bitrateKbps = 65_000,
        hdr = false,
        codec = StreamVideoCodec.HEVC,
    ),
    AURA_90HZ_HDR_CINEMA(
        label = "Aura 90Hz HDR Cinema",
        width = 1920,
        height = 1200,
        fps = 90,
        bitrateKbps = 85_000,
        hdr = true,
        codec = StreamVideoCodec.HEVC_HDR10,
    ),
    AURA_72HZ_BATTERY(
        label = "Aura 72Hz Battery",
        width = 1920,
        height = 1200,
        fps = 72,
        bitrateKbps = 30_000,
        hdr = false,
        codec = StreamVideoCodec.H264,
    ),
    ULTRAWIDE_VIRTUAL_120HZ(
        label = "Ultrawide Virtual 120Hz",
        width = 2560,
        height = 1080,
        fps = 120,
        bitrateKbps = 80_000,
        hdr = false,
        codec = StreamVideoCodec.HEVC,
    ),
    ;

    val refreshHz: Int get() = fps
    val widthPx: Int get() = width
    val heightPx: Int get() = height
    val bitrateMbps: Int get() = bitrateKbps / 1000
    val resolutionLabel: String get() = "${width}×${height}"
    val targetLabel: String get() = "${width}×${height} @ ${fps}Hz · ${bitrateMbps} Mbps"
}

/** An application advertised by Sunshine's `/applist` endpoint. */
@Serializable
data class SunshineApp(
    val id: String = "",
    val title: String = "",
    val isHdrSupported: Boolean = false,
    val isRunning: Boolean = false,
)

/** Resolved stream configuration sent to Sunshine's `/launch` endpoint. */
@Serializable
data class StreamLaunchConfig(
    val hostId: String = "",
    val appId: String = "",
    val width: Int = 1920,
    val height: Int = 1200,
    val fps: Int = 120,
    val bitrateKbps: Int = 65_000,
    val codec: StreamVideoCodec = StreamVideoCodec.HEVC,
    val hdr: Boolean = false,
    val surround51: Boolean = false,
    val gameOptimization: Boolean = true,
    val playAudioOnHost: Boolean = false,
)

// ── Pure Sunshine XML parsing ───────────────────────────────────────────────

/** Parsed payload of Sunshine's `/serverinfo` XML response. */
data class SunshineServerInfo(
    val hostname: String = "",
    val appVersion: String = "",
    val gfeVersion: String = "",
    val uniqueId: String = "",
    val httpPort: Int = 47989,
    val httpsPort: Int = 47984,
    val macAddress: String = "",
    val localIp: String = "",
    val state: String = "",
    val gpuType: String = "",
    val maxLumaPixelsHevc: Long = 0L,
    val serverCodecModeSupport: Int = 0,
    val supportsHevc10Bit: Boolean = false,
    val supportsAv1: Boolean = false,
)

/**
 * Pure Kotlin/JDK-safe parsers for Sunshine's XML endpoints. Deliberately
 * avoids Android's `XmlPullParser` / `org.w3c.dom` so it runs in plain JVM
 * unit tests and on every Android API level.
 */
object SunshineXmlParser {
    private fun blockRegex(tag: String): Regex = Regex(
        "<$tag(?:\\s[^>]*)?>(.*?)</$tag>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    private fun tagValue(xml: String, vararg names: String): String? {
        for (name in names) {
            val match = blockRegex(name).find(xml) ?: continue
            val value = decodeXmlEntities(stripCdata(match.groupValues[1])).trim()
            if (value.isNotEmpty()) return value
        }
        return null
    }

    private fun stripCdata(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("<![CDATA[") && trimmed.endsWith("]]>")) {
            trimmed.removePrefix("<![CDATA[").removeSuffix("]]>")
        } else {
            raw
        }
    }

    private fun decodeXmlEntities(raw: String): String {
        var out = raw
        out = Regex("&#x([0-9a-fA-F]+);").replace(out) { match ->
            val code = match.groupValues[1].toIntOrNull(16)
            if (code != null && code in 0..0x10FFFF) StringBuilder().appendCodePoint(code).toString() else match.value
        }
        out = Regex("&#([0-9]+);").replace(out) { match ->
            val code = match.groupValues[1].toIntOrNull()
            if (code != null && code in 0..0x10FFFF) StringBuilder().appendCodePoint(code).toString() else match.value
        }
        return out
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
    }

    private fun parseStatusOk(xml: String): Boolean {
        val match = Regex("status_code\\s*=\\s*[\"'](\\d+)[\"']").find(xml) ?: return true
        return match.groupValues[1].toIntOrNull() == 200
    }

    private fun parseBoolean(raw: String?): Boolean? {
        if (raw == null) return null
        return when (raw.trim().lowercase()) {
            "1", "true", "yes", "on" -> true
            "0", "false", "no", "off" -> false
            else -> null
        }
    }

    private fun parsePort(raw: String?, fallback: Int): Int {
        val port = raw?.trim()?.toIntOrNull() ?: return fallback
        return if (port in 1..65535) port else fallback
    }

    private fun parseLong(raw: String?): Long = raw?.trim()?.toLongOrNull() ?: 0L

    private fun parseInt(raw: String?): Int = raw?.trim()?.toIntOrNull() ?: 0

    /** Parses `/serverinfo` XML. Returns null when malformed or status != 200. */
    fun parseServerInfo(xml: String): SunshineServerInfo? {
        val trimmed = xml.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.contains("<root", ignoreCase = true) || !parseStatusOk(trimmed)) return null
        val hostname = tagValue(trimmed, "hostname", "Hostname")
        val uniqueId = tagValue(trimmed, "uniqueid", "uniqueId", "UniqueId", "UniqueID")
        val mac = tagValue(trimmed, "mac", "Mac", "macAddress", "MacAddress")
        val localIp = tagValue(trimmed, "LocalIP", "localIp", "localip", "LocalIp")
        if (hostname == null && uniqueId == null && mac == null && localIp == null) return null
        val appVersion = tagValue(trimmed, "appversion", "appVersion", "AppVersion") ?: ""
        val gfeVersion = tagValue(trimmed, "GfeVersion", "gfeVersion", "GFEVersion") ?: ""
        val httpPort = parsePort(
            tagValue(trimmed, "ExternalPort", "HttpPort", "httpPort", "externalPort"),
            47989,
        )
        val httpsPort = parsePort(tagValue(trimmed, "HttpsPort", "httpsPort"), 47984)
        val state = tagValue(trimmed, "state", "State") ?: ""
        val gpuType = tagValue(trimmed, "GPUType", "gpuType", "GpuType") ?: ""
        val maxLuma = parseLong(tagValue(trimmed, "MaxLumaPixelsHEVC", "maxLumaPixelsHevc", "MaxLumaPixelsHevc"))
        val codecMode = parseInt(tagValue(trimmed, "ServerCodecModeSupport", "serverCodecModeSupport"))
        val explicitHevc10 = parseBoolean(
            tagValue(trimmed, "SupportsHevc10Bit", "supportsHevc10Bit", "HEVC10Bit"),
        )
        val explicitAv1 = parseBoolean(tagValue(trimmed, "SupportsAv1", "supportsAv1", "AV1"))
        val supportsHevc10Bit = explicitHevc10
            ?: ((codecMode and CODEC_MODE_HEVC_10BIT) != 0 || maxLuma > 0L)
        val supportsAv1 = explicitAv1 ?: ((codecMode and CODEC_MODE_AV1) != 0)
        return SunshineServerInfo(
            hostname = hostname ?: "",
            appVersion = appVersion,
            gfeVersion = gfeVersion,
            uniqueId = uniqueId ?: "",
            httpPort = httpPort,
            httpsPort = httpsPort,
            macAddress = mac ?: "",
            localIp = localIp ?: "",
            state = state,
            gpuType = gpuType,
            maxLumaPixelsHevc = maxLuma,
            serverCodecModeSupport = codecMode,
            supportsHevc10Bit = supportsHevc10Bit,
            supportsAv1 = supportsAv1,
        )
    }

    /** Parses `/applist` XML into sanitized [SunshineApp] entries. */
    fun parseAppList(xml: String): List<SunshineApp> {
        val trimmed = xml.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (!trimmed.contains("<root", ignoreCase = true) || !parseStatusOk(trimmed)) return emptyList()
        val apps = ArrayList<SunshineApp>()
        val seen = HashSet<String>()
        for (match in blockRegex("App").findAll(trimmed)) {
            val block = match.groupValues[1]
            val id = tagValue(block, "ID", "Id", "AppID", "AppId") ?: continue
            if (!seen.add(id)) continue
            val title = tagValue(block, "AppTitle", "Title", "appTitle") ?: "App $id"
            val hdr = parseBoolean(tagValue(block, "IsHdrSupported", "isHdrSupported")) ?: false
            val running = parseBoolean(tagValue(block, "IsRunning", "isRunning")) ?: false
            apps += SunshineApp(
                id = id,
                title = title,
                isHdrSupported = hdr,
                isRunning = running,
            )
        }
        return apps
    }

    private const val CODEC_MODE_HEVC_10BIT = 0x200
    private const val CODEC_MODE_AV1 = 0x4
}

/** Convenience alias for [SunshineXmlParser.parseServerInfo]. */
fun parseSunshineServerInfo(xml: String): SunshineServerInfo? =
    SunshineXmlParser.parseServerInfo(xml)

/** Convenience alias for [SunshineXmlParser.parseAppList]. */
fun parseSunshineAppList(xml: String): List<SunshineApp> =
    SunshineXmlParser.parseAppList(xml)

// ── 4-digit PIN pairing state machine ───────────────────────────────────────

enum class PairingState {
    UNPAIRED,
    PIN_GENERATED,
    CHALLENGE_SENT,
    PAIRED,
    FAILED,
}

/** Immutable snapshot of a Sunshine pairing handshake. */
data class PairingStatus(
    val state: PairingState = PairingState.UNPAIRED,
    val hostId: String? = null,
    val pin: String? = null,
    val challengeId: String? = null,
    val attempts: Int = 0,
    val failureReason: String? = null,
    val pinGeneratedAtMillis: Long? = null,
    val challengeSentAtMillis: Long? = null,
    val pairedAtMillis: Long? = null,
    val expiresAtMillis: Long? = null,
) {
    val isPaired: Boolean get() = state == PairingState.PAIRED
    val isTerminal: Boolean get() = state == PairingState.PAIRED || state == PairingState.FAILED
    val isActive: Boolean get() = state == PairingState.PIN_GENERATED || state == PairingState.CHALLENGE_SENT
}

/**
 * Deterministic 4-digit PIN pairing state machine:
 * `UNPAIRED -> PIN_GENERATED -> CHALLENGE_SENT -> PAIRED | FAILED`.
 *
 * The clock, PIN provider and TTL are injected so tests never depend on wall
 * time or randomness. The client shows the generated 4-digit PIN to the user,
 * who enters it on the Sunshine host; [complete] (or [submitChallengeResult])
 * records the host's accept/reject response.
 */
class SunshinePairingStateMachine(
    private val hostId: String? = null,
    private val clock: () -> Long = { 0L },
    private val pinProvider: () -> String = { "0000" },
    private val pinTtlMillis: Long = DEFAULT_PIN_TTL_MILLIS,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
) {
    var status: PairingStatus = PairingStatus(hostId = hostId)
        private set

    private var attemptCounter: Int = 0

    /** Starts (or restarts from FAILED/UNPAIRED) pairing by generating a PIN. */
    fun start(): PairingStatus = generatePin()

    /** Generates a fresh 4-digit PIN and transitions to [PairingState.PIN_GENERATED]. */
    fun generatePin(): PairingStatus {
        if (status.state == PairingState.PAIRED) return status
        val now = clock()
        val pin = pinProvider().trim()
        if (!PIN_REGEX.matches(pin)) {
            status = status.copy(
                state = PairingState.FAILED,
                pin = null,
                challengeId = null,
                failureReason = "PIN provider must return exactly 4 digits",
                pinGeneratedAtMillis = null,
                challengeSentAtMillis = null,
                pairedAtMillis = null,
                expiresAtMillis = null,
            )
            return status
        }
        status = PairingStatus(
            state = PairingState.PIN_GENERATED,
            hostId = hostId,
            pin = pin,
            challengeId = null,
            attempts = attemptCounter,
            failureReason = null,
            pinGeneratedAtMillis = now,
            challengeSentAtMillis = null,
            pairedAtMillis = null,
            expiresAtMillis = now + pinTtlMillis,
        )
        return status
    }

    /** True when the generated PIN has outlived its configured TTL. */
    fun isExpired(): Boolean {
        val expires = status.expiresAtMillis ?: return false
        return status.state != PairingState.PAIRED && clock() > expires
    }

    /**
     * Sends the pairing challenge after the PIN was generated. Expired PINs
     * transition to FAILED; calls from the wrong state leave status unchanged.
     */
    fun sendChallenge(challengeId: String? = null): PairingStatus {
        if (status.state != PairingState.PIN_GENERATED) return status
        if (isExpired()) {
            status = status.copy(
                state = PairingState.FAILED,
                failureReason = "PIN expired before challenge was sent",
            )
            return status
        }
        val now = clock()
        val resolvedId = challengeId?.trim()?.takeIf { it.isNotEmpty() }
            ?: "challenge-${hostId ?: "host"}-$now"
        status = status.copy(
            state = PairingState.CHALLENGE_SENT,
            challengeId = resolvedId,
            challengeSentAtMillis = now,
            failureReason = null,
        )
        return status
    }

    /**
     * Records the host's response to the challenge. Acceptance transitions to
     * PAIRED (unless the PIN has expired); rejection transitions to FAILED.
     */
    fun complete(accepted: Boolean, reason: String? = null): PairingStatus {
        if (status.state != PairingState.CHALLENGE_SENT) return status
        val now = clock()
        if (accepted) {
            if (isExpired()) {
                status = status.copy(
                    state = PairingState.FAILED,
                    failureReason = "PIN expired before pairing completed",
                )
                return status
            }
            status = status.copy(
                state = PairingState.PAIRED,
                pairedAtMillis = now,
                failureReason = null,
                expiresAtMillis = null,
            )
        } else {
            attemptCounter += 1
            status = status.copy(
                state = PairingState.FAILED,
                attempts = attemptCounter,
                failureReason = reason?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "Pairing rejected by host",
                pairedAtMillis = null,
            )
        }
        return status
    }

    /** Alias for [complete] using a host accept/reject boolean. */
    fun submitChallengeResult(accepted: Boolean, reason: String? = null): PairingStatus =
        complete(accepted, reason)

    /** Forces the machine into FAILED from any non-paired state. */
    fun fail(reason: String): PairingStatus {
        if (status.state == PairingState.PAIRED) return status
        if (status.state == PairingState.FAILED && status.failureReason == reason) return status
        attemptCounter += 1
        status = status.copy(
            state = PairingState.FAILED,
            attempts = attemptCounter,
            failureReason = reason.trim().ifEmpty { "Pairing failed" },
        )
        return status
    }

    /** Resets back to UNPAIRED. */
    fun reset(): PairingStatus {
        attemptCounter = 0
        status = PairingStatus(hostId = hostId)
        return status
    }

    /** True when attempts have reached the configured retry ceiling. */
    fun hasExhaustedAttempts(): Boolean = status.attempts >= maxAttempts

    companion object {
        const val DEFAULT_PIN_TTL_MILLIS: Long = 120_000L
        const val DEFAULT_MAX_ATTEMPTS: Int = 3
        private val PIN_REGEX = Regex("^\\d{4}$")
        fun isValidPin(pin: String): Boolean = PIN_REGEX.matches(pin.trim())
    }
}

typealias PairingStateMachine = SunshinePairingStateMachine

// ── Wake-on-LAN magic packet ────────────────────────────────────────────────

/**
 * Wake-on-LAN magic packet builder: 6 × 0xFF followed by 16 repetitions of the
 * 6-byte target MAC address (102 bytes total).
 */
object WakeOnLan {
    const val MAGIC_PACKET_SIZE: Int = 102
    private val COLON_MAC_REGEX = Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$")
    private val HYPHEN_MAC_REGEX = Regex("^[0-9A-Fa-f]{2}(-[0-9A-Fa-f]{2}){5}$")

    /** Accepts only `AA:BB:CC:DD:EE:FF` or `AA-BB-CC-DD-EE-FF` (case-insensitive). */
    fun isValidMacAddress(mac: String): Boolean {
        val trimmed = mac.trim()
        return COLON_MAC_REGEX.matches(trimmed) || HYPHEN_MAC_REGEX.matches(trimmed)
    }

    /** Returns the canonical colon-separated uppercase MAC, or null if invalid. */
    fun normalizeMacAddress(mac: String): String? {
        val bytes = parseMacAddress(mac) ?: return null
        return bytes.joinToString(":") { b -> (b.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0') }
    }

    /** Parses a validated MAC address into its 6 raw bytes, or null if invalid. */
    fun parseMacAddress(mac: String): ByteArray? {
        if (!isValidMacAddress(mac)) return null
        val parts = mac.trim().split(':', '-')
        val bytes = ByteArray(6)
        for (i in 0 until 6) {
            val value = parts[i].toIntOrNull(16) ?: return null
            bytes[i] = value.toByte()
        }
        return bytes
    }

    /** Builds the 102-byte magic packet, or null when [mac] is malformed. */
    fun buildMagicPacket(mac: String): ByteArray? {
        val macBytes = parseMacAddress(mac) ?: return null
        val packet = ByteArray(MAGIC_PACKET_SIZE)
        for (i in 0 until 6) packet[i] = 0xFF.toByte()
        for (rep in 0 until 16) {
            val offset = 6 + rep * 6
            macBytes.copyInto(packet, destinationOffset = offset, startIndex = 0, endIndex = 6)
        }
        return packet
    }

    /** Builds the 102-byte magic packet or throws [IllegalArgumentException]. */
    fun buildMagicPacketOrThrow(mac: String): ByteArray =
        buildMagicPacket(mac) ?: throw IllegalArgumentException("Invalid MAC address: $mac")
}

fun isValidMacAddress(mac: String): Boolean = WakeOnLan.isValidMacAddress(mac)

fun buildWakeOnLanMagicPacket(mac: String): ByteArray? = WakeOnLan.buildMagicPacket(mac)

// ── Adaptive bitrate governor ───────────────────────────────────────────────

/** Live transport + decoder + thermal telemetry fed to the bitrate governor. */
data class StreamNetworkStats(
    val packetLossPercent: Float = 0f,
    val decodeMs: Float = 0f,
    val rttMs: Float = 0f,
    val thermalPressure: Float = 0f,
) {
    fun sanitized(): StreamNetworkStats = StreamNetworkStats(
        packetLossPercent = packetLossPercent.finiteOr(0f).coerceIn(0f, 100f),
        decodeMs = decodeMs.finiteOr(0f).coerceIn(0f, 1000f),
        rttMs = rttMs.finiteOr(0f).coerceIn(0f, 5000f),
        thermalPressure = thermalPressure.finiteOr(0f).coerceIn(0f, 1f),
    )

    private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback
}

enum class BitrateAdjustment { INCREASE, HOLD, DECREASE }

data class BitrateDecision(
    val previousBitrateKbps: Int,
    val bitrateKbps: Int,
    val adjustment: BitrateAdjustment,
    val reason: String,
)

/**
 * Aura 120 Hz adaptive bitrate governor.
 *
 * Reacts to packet loss %, decode latency, RTT and thermal pressure. Degrades
 * in smooth 10% / 20% steps with asymmetric hysteresis:
 *  - decrement thresholds are low (2.5% loss / 9 ms decode / 35 ms RTT / 0.65 thermal)
 *  - increment requires 3 consecutive samples below stricter thresholds
 *    (0.75% loss / 5.5 ms decode / 20 ms RTT / 0.35 thermal)
 *  - after a decrease a sample cooldown suppresses immediate oscillation
 *  - bitrate is clamped to 8–150 Mbps (8_000–150_000 kbps)
 */
class AdaptiveBitrateGovernor(
    initialBitrateKbps: Int = StreamPreset.AURA_120HZ_COMPETITIVE.bitrateKbps,
    minBitrateKbps: Int = MIN_BITRATE_KBPS,
    maxBitrateKbps: Int = MAX_BITRATE_KBPS,
) {
    val minKbps: Int = minBitrateKbps.coerceIn(MIN_BITRATE_KBPS, MAX_BITRATE_KBPS)
    val maxKbps: Int = maxBitrateKbps.coerceIn(minKbps, MAX_BITRATE_KBPS)

    var currentBitrateKbps: Int = initialBitrateKbps.coerceIn(minKbps, maxKbps)
        private set

    var consecutiveHealthySamples: Int = 0
        private set

    var cooldownSamples: Int = 0
        private set

    fun reset(bitrateKbps: Int = currentBitrateKbps) {
        currentBitrateKbps = bitrateKbps.coerceIn(minKbps, maxKbps)
        consecutiveHealthySamples = 0
        cooldownSamples = 0
    }

    fun observe(rawStats: StreamNetworkStats): BitrateDecision {
        val stats = rawStats.sanitized()
        val previous = currentBitrateKbps
        val coolingDown = cooldownSamples > 0
        if (cooldownSamples > 0) cooldownSamples -= 1
        val severe = stats.packetLossPercent >= SEVERE_LOSS_PERCENT ||
            stats.decodeMs >= SEVERE_DECODE_MS ||
            stats.rttMs >= SEVERE_RTT_MS ||
            stats.thermalPressure >= SEVERE_THERMAL
        val moderate = !severe && (
            stats.packetLossPercent >= MODERATE_LOSS_PERCENT ||
                stats.decodeMs >= MODERATE_DECODE_MS ||
                stats.rttMs >= MODERATE_RTT_MS ||
                stats.thermalPressure >= MODERATE_THERMAL
            )
        if (severe) {
            return decrease(
                previous = previous,
                fraction = SEVERE_DECREASE_FRACTION,
                minStep = SEVERE_MIN_STEP_KBPS,
                cooldown = SEVERE_COOLDOWN_SAMPLES,
                reason = severeReason(stats),
            )
        }
        if (moderate) {
            return decrease(
                previous = previous,
                fraction = MODERATE_DECREASE_FRACTION,
                minStep = MODERATE_MIN_STEP_KBPS,
                cooldown = MODERATE_COOLDOWN_SAMPLES,
                reason = moderateReason(stats),
            )
        }
        val healthy = stats.packetLossPercent <= HEALTHY_LOSS_PERCENT &&
            stats.decodeMs <= HEALTHY_DECODE_MS &&
            stats.rttMs <= HEALTHY_RTT_MS &&
            stats.thermalPressure <= HEALTHY_THERMAL
        if (!healthy) {
            consecutiveHealthySamples = 0
            return BitrateDecision(previous, previous, BitrateAdjustment.HOLD, "within hysteresis band")
        }
        if (coolingDown) {
            consecutiveHealthySamples = 0
            return BitrateDecision(previous, previous, BitrateAdjustment.HOLD, "post-decrease cooldown")
        }
        consecutiveHealthySamples += 1
        if (consecutiveHealthySamples < REQUIRED_HEALTHY_SAMPLES) {
            return BitrateDecision(
                previous,
                previous,
                BitrateAdjustment.HOLD,
                "healthy streak $consecutiveHealthySamples/$REQUIRED_HEALTHY_SAMPLES",
            )
        }
        consecutiveHealthySamples = 0
        val step = (previous * INCREASE_FRACTION).roundToInt().coerceAtLeast(INCREASE_MIN_STEP_KBPS)
        val next = (previous + step).coerceAtMost(maxKbps)
        if (next == previous) {
            return BitrateDecision(previous, previous, BitrateAdjustment.HOLD, "at maximum bitrate")
        }
        currentBitrateKbps = next
        cooldownSamples = INCREASE_COOLDOWN_SAMPLES
        return BitrateDecision(previous, next, BitrateAdjustment.INCREASE, "link healthy — probing higher bitrate")
    }

    private fun decrease(
        previous: Int,
        fraction: Float,
        minStep: Int,
        cooldown: Int,
        reason: String,
    ): BitrateDecision {
        consecutiveHealthySamples = 0
        cooldownSamples = cooldown
        val step = (previous * fraction).roundToInt().coerceAtLeast(minStep)
        val next = (previous - step).coerceAtLeast(minKbps)
        if (next == previous) {
            return BitrateDecision(previous, previous, BitrateAdjustment.HOLD, "at minimum bitrate ($reason)")
        }
        currentBitrateKbps = next
        return BitrateDecision(previous, next, BitrateAdjustment.DECREASE, reason)
    }

    private fun severeReason(stats: StreamNetworkStats): String = buildString {
        append("severe pressure (")
        append("loss=${stats.packetLossPercent}%, ")
        append("decode=${stats.decodeMs}ms, ")
        append("rtt=${stats.rttMs}ms, ")
        append("thermal=${stats.thermalPressure})")
    }

    private fun moderateReason(stats: StreamNetworkStats): String = buildString {
        append("moderate pressure (")
        append("loss=${stats.packetLossPercent}%, ")
        append("decode=${stats.decodeMs}ms, ")
        append("rtt=${stats.rttMs}ms, ")
        append("thermal=${stats.thermalPressure})")
    }

    companion object {
        const val MIN_BITRATE_KBPS: Int = 8_000
        const val MAX_BITRATE_KBPS: Int = 150_000

        const val MODERATE_LOSS_PERCENT: Float = 2.5f
        const val SEVERE_LOSS_PERCENT: Float = 8.0f
        const val HEALTHY_LOSS_PERCENT: Float = 0.75f

        const val MODERATE_DECODE_MS: Float = 9.0f
        const val SEVERE_DECODE_MS: Float = 16.0f
        const val HEALTHY_DECODE_MS: Float = 5.5f

        const val MODERATE_RTT_MS: Float = 35.0f
        const val SEVERE_RTT_MS: Float = 55.0f
        const val HEALTHY_RTT_MS: Float = 20.0f

        const val MODERATE_THERMAL: Float = 0.65f
        const val SEVERE_THERMAL: Float = 0.85f
        const val HEALTHY_THERMAL: Float = 0.35f

        const val MODERATE_DECREASE_FRACTION: Float = 0.10f
        const val SEVERE_DECREASE_FRACTION: Float = 0.20f
        const val INCREASE_FRACTION: Float = 0.05f
        const val MODERATE_MIN_STEP_KBPS: Int = 1_000
        const val SEVERE_MIN_STEP_KBPS: Int = 2_000
        const val INCREASE_MIN_STEP_KBPS: Int = 500
        const val REQUIRED_HEALTHY_SAMPLES: Int = 3
        const val MODERATE_COOLDOWN_SAMPLES: Int = 2
        const val SEVERE_COOLDOWN_SAMPLES: Int = 4
        const val INCREASE_COOLDOWN_SAMPLES: Int = 2
    }
}

// ── Stream session state ────────────────────────────────────────────────────

enum class StreamSessionState {
    IDLE,
    WAKING,
    CONNECTING,
    STREAMING,
    RECONNECTING,
    STOPPED,
}

data class StreamSession(
    val id: String = "",
    val hostId: String? = null,
    val appId: String? = null,
    val phase: StreamSessionState = StreamSessionState.IDLE,
    val config: StreamLaunchConfig? = null,
    val currentBitrateKbps: Int = 0,
    val startedAtMillis: Long? = null,
    val wakeAtMillis: Long? = null,
    val connectingAtMillis: Long? = null,
    val connectedAtMillis: Long? = null,
    val stoppedAtMillis: Long? = null,
    val reconnectAttempts: Int = 0,
    val lastTransitionReason: String? = null,
) {
    val state: StreamSessionState get() = phase
    val isActive: Boolean
        get() = phase == StreamSessionState.WAKING ||
            phase == StreamSessionState.CONNECTING ||
            phase == StreamSessionState.STREAMING ||
            phase == StreamSessionState.RECONNECTING
}

/** Full observable state exposed by [MoonlightSunshineClient]. */
data class SunshineClientState(
    val hosts: List<SunshineHost> = emptyList(),
    val activeHostId: String? = null,
    val appsByHost: Map<String, List<SunshineApp>> = emptyMap(),
    val apps: List<SunshineApp> = emptyList(),
    val selectedAppId: String? = null,
    val preset: StreamPreset = StreamPreset.AURA_120HZ_COMPETITIVE,
    val session: StreamSession = StreamSession(),
    val pairing: PairingStatus = PairingStatus(),
    val pairingHostId: String? = null,
    val lastServerInfo: SunshineServerInfo? = null,
    val lastStats: StreamNetworkStats? = null,
    val lastBitrateDecision: BitrateDecision? = null,
    val adaptiveBitrateKbps: Int = StreamPreset.AURA_120HZ_COMPETITIVE.bitrateKbps,
    val lastLaunchConfig: StreamLaunchConfig? = null,
    val lastWakePacketSent: Boolean = false,
    val lastError: String? = null,
) {
    val activeHost: SunshineHost? get() = hosts.firstOrNull { it.id == activeHostId }
    val activeApp: SunshineApp? get() = apps.firstOrNull { it.id == selectedAppId }
    val sessionState: StreamSessionState get() = session.phase
    val sessionPhase: StreamSessionState get() = session.phase
    val isStreaming: Boolean get() = session.phase == StreamSessionState.STREAMING
    val canStartSession: Boolean
        get() = activeHost != null &&
            selectedAppId != null &&
            (session.phase == StreamSessionState.IDLE || session.phase == StreamSessionState.STOPPED)
}

// ── Client / protocol + session manager ─────────────────────────────────────

/**
 * Moonlight / Sunshine 120 Hz PC game streaming protocol and session manager.
 *
 * Owns host CRUD, Sunshine app-list management, pure `/serverinfo` + `/applist`
 * parsing, 4-digit PIN pairing orchestration, Wake-on-LAN packet generation,
 * URL building, the streaming session lifecycle
 * (`IDLE -> WAKING -> CONNECTING -> STREAMING -> RECONNECTING -> STOPPED`) and
 * adaptive bitrate ingestion for the Aura 120 Hz display.
 */
class MoonlightSunshineClient(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val pinProvider: () -> String = {
        Random.nextInt(0, 10_000).toString().padStart(4, '0')
    },
    private val wakePacketSender: ((ByteArray) -> Unit)? = null,
    initialPreset: StreamPreset = StreamPreset.AURA_120HZ_COMPETITIVE,
    val governor: AdaptiveBitrateGovernor = AdaptiveBitrateGovernor(initialPreset.bitrateKbps),
) {
    private val _state = MutableStateFlow(
        SunshineClientState(
            preset = initialPreset,
            adaptiveBitrateKbps = governor.currentBitrateKbps,
        ),
    )
    val state: StateFlow<SunshineClientState> = _state

    val current: SunshineClientState get() = _state.value

    private var pairingMachine: SunshinePairingStateMachine? = null

    private fun update(transform: (SunshineClientState) -> SunshineClientState): SunshineClientState {
        val next = transform(_state.value)
        _state.value = next
        return next
    }

    private fun fail(message: String): Boolean {
        update { it.copy(lastError = message) }
        return false
    }

    private fun normalizeHost(host: SunshineHost): SunshineHost {
        val id = host.id.trim()
        val address = host.address.trim()
        val name = host.name.trim().ifEmpty { address.ifEmpty { id } }
        val mac = WakeOnLan.normalizeMacAddress(host.macAddress) ?: host.macAddress.trim()
        return host.copy(
            id = id,
            name = name,
            address = address,
            httpPort = host.httpPort.takeIf { it in 1..65535 } ?: DEFAULT_HTTP_PORT,
            httpsPort = host.httpsPort.takeIf { it in 1..65535 } ?: DEFAULT_HTTPS_PORT,
            macAddress = mac,
            uniqueId = host.uniqueId.trim(),
            gpuType = host.gpuType.trim(),
        )
    }

    private fun SunshineClientState.syncActiveApps(): SunshineClientState = syncActiveApps(activeHostId)

    private fun SunshineClientState.syncActiveApps(activeId: String?): SunshineClientState {
        val resolvedApps = activeId?.let { appsByHost[it] } ?: emptyList()
        val resolvedSelected = selectedAppId?.takeIf { id -> resolvedApps.any { it.id == id } }
        return copy(activeHostId = activeId, apps = resolvedApps, selectedAppId = resolvedSelected)
    }

    private fun sanitizeApps(apps: List<SunshineApp>): List<SunshineApp> {
        val seen = HashSet<String>()
        val out = ArrayList<SunshineApp>(apps.size)
        for (app in apps) {
            val id = app.id.trim()
            if (id.isEmpty() || !seen.add(id)) continue
            val title = app.title.trim().ifEmpty { "App $id" }
            out += app.copy(id = id, title = title)
        }
        return out
    }

    // ── Host CRUD ───────────────────────────────────────────────────────────

    /** Adds a host. Returns false for blank id/address or a duplicate id. */
    fun addHost(host: SunshineHost): Boolean {
        val normalized = normalizeHost(host)
        if (normalized.id.isEmpty() || normalized.address.isEmpty()) {
            return fail("Host id and address are required")
        }
        val currentState = _state.value
        if (currentState.hosts.any { it.id == normalized.id }) {
            return fail("Host '${normalized.id}' already exists")
        }
        val nextHosts = currentState.hosts + normalized
        val nextActive = currentState.activeHostId ?: normalized.id
        val nextMap = currentState.appsByHost
        update {
            it.copy(
                hosts = nextHosts,
                activeHostId = nextActive,
                appsByHost = nextMap,
                lastError = null,
            ).syncActiveApps(nextActive)
        }
        return true
    }

    /** Replaces an existing host (matched by id). Returns false if unknown. */
    fun updateHost(host: SunshineHost): Boolean {
        val normalized = normalizeHost(host)
        if (normalized.id.isEmpty() || normalized.address.isEmpty()) {
            return fail("Host id and address are required")
        }
        val currentState = _state.value
        if (currentState.hosts.none { it.id == normalized.id }) {
            return fail("Host '${normalized.id}' was not found")
        }
        val nextHosts = currentState.hosts.map { if (it.id == normalized.id) normalized else it }
        update {
            it.copy(hosts = nextHosts, lastError = null).syncActiveApps()
        }
        return true
    }

    /** Removes a host and its app list; stops any session / pairing using it. */
    fun removeHost(hostId: String): Boolean {
        val id = hostId.trim()
        val currentState = _state.value
        if (currentState.hosts.none { it.id == id }) {
            return fail("Host '$id' was not found")
        }
        val nextHosts = currentState.hosts.filterNot { it.id == id }
        val nextMap = currentState.appsByHost - id
        val removingActive = currentState.activeHostId == id
        val nextActive = if (removingActive) null else currentState.activeHostId
        val now = clock()
        val stopSession = currentState.session.isActive && currentState.session.hostId == id
        val nextSession = if (stopSession) {
            currentState.session.copy(
                phase = StreamSessionState.STOPPED,
                stoppedAtMillis = now,
                lastTransitionReason = "Host removed",
            )
        } else {
            currentState.session
        }
        val pairingWasForHost = currentState.pairingHostId == id
        if (pairingWasForHost) pairingMachine = null
        update {
            it.copy(
                hosts = nextHosts,
                appsByHost = nextMap,
                activeHostId = nextActive,
                selectedAppId = if (removingActive) null else it.selectedAppId,
                session = nextSession,
                pairing = if (pairingWasForHost) PairingStatus() else it.pairing,
                pairingHostId = if (pairingWasForHost) null else it.pairingHostId,
                lastServerInfo = if (removingActive) null else it.lastServerInfo,
                lastError = null,
            ).syncActiveApps(nextActive)
        }
        return true
    }

    fun getHost(hostId: String): SunshineHost? =
        _state.value.hosts.firstOrNull { it.id == hostId.trim() }

    /** Selects the active host and swaps the visible app list. */
    fun selectHost(hostId: String): Boolean {
        val id = hostId.trim()
        val currentState = _state.value
        if (currentState.hosts.none { it.id == id }) {
            return fail("Host '$id' was not found")
        }
        if (currentState.pairingHostId != null && currentState.pairingHostId != id) {
            pairingMachine = null
        }
        update {
            val keepPairing = it.pairingHostId == id
            it.copy(
                activeHostId = id,
                selectedAppId = null,
                lastServerInfo = null,
                pairing = if (keepPairing) it.pairing else PairingStatus(),
                pairingHostId = if (keepPairing) it.pairingHostId else null,
                lastError = null,
            ).syncActiveApps(id)
        }
        return true
    }

    fun selectApp(appId: String): Boolean {
        val id = appId.trim()
        val currentState = _state.value
        if (id.isEmpty()) return fail("App id is required")
        if (currentState.apps.isNotEmpty() && currentState.apps.none { it.id == id }) {
            return fail("App '$id' is not in the host app list")
        }
        update { it.copy(selectedAppId = id, lastError = null) }
        return true
    }

    // ── App list + serverinfo management ────────────────────────────────────

    /** Replaces the app list for [hostId] (deduped by id). */
    fun setApps(hostId: String, apps: List<SunshineApp>): Boolean {
        val id = hostId.trim()
        val currentState = _state.value
        if (currentState.hosts.none { it.id == id }) return fail("Host '$id' was not found")
        val sanitized = sanitizeApps(apps)
        val nextMap = currentState.appsByHost + (id to sanitized)
        update {
            it.copy(appsByHost = nextMap, lastError = null).syncActiveApps()
        }
        return true
    }

    fun clearApps(hostId: String? = null): Boolean {
        val id = hostId ?: _state.value.activeHostId ?: return false
        return setApps(id, emptyList())
    }

    fun getApps(hostId: String? = null): List<SunshineApp> {
        val id = hostId?.trim() ?: _state.value.activeHostId ?: return emptyList()
        return _state.value.appsByHost[id] ?: emptyList()
    }

    fun getApp(appId: String, hostId: String? = null): SunshineApp? {
        val id = appId.trim()
        val resolvedHost = hostId?.trim()
        val apps = if (resolvedHost != null) {
            _state.value.appsByHost[resolvedHost] ?: emptyList()
        } else {
            _state.value.apps
        }
        return apps.firstOrNull { it.id == id }
    }

    /** Parses `/applist` XML and stores it for [hostId]. */
    fun applyAppListXml(hostId: String, xml: String): List<SunshineApp> {
        val id = hostId.trim()
        if (_state.value.hosts.none { it.id == id }) {
            fail("Host '$id' was not found")
            return emptyList()
        }
        val parsed = sanitizeApps(SunshineXmlParser.parseAppList(xml))
        if (!setApps(id, parsed)) return emptyList()
        return parsed
    }

    /** Parses `/serverinfo` XML and merges the advertised capabilities into the host. */
    fun applyServerInfoXml(hostId: String, xml: String): Boolean {
        val id = hostId.trim()
        val currentState = _state.value
        val host = currentState.hosts.firstOrNull { it.id == id }
            ?: return fail("Host '$id' was not found")
        val info = SunshineXmlParser.parseServerInfo(xml)
            ?: return fail("Invalid /serverinfo XML for host '$id'")
        val updatedHost = host.copy(
            name = info.hostname.ifBlank { host.name },
            address = host.address.ifBlank { info.localIp },
            httpPort = if (info.httpPort in 1..65535) info.httpPort else host.httpPort,
            httpsPort = if (info.httpsPort in 1..65535) info.httpsPort else host.httpsPort,
            macAddress = WakeOnLan.normalizeMacAddress(info.macAddress)
                ?: info.macAddress.trim().ifBlank { host.macAddress },
            uniqueId = info.uniqueId.ifBlank { host.uniqueId },
            gpuType = info.gpuType.ifBlank { host.gpuType },
            supportsHevc10Bit = host.supportsHevc10Bit || info.supportsHevc10Bit,
            supportsAv1 = host.supportsAv1 || info.supportsAv1,
        )
        val nextHosts = currentState.hosts.map { if (it.id == id) updatedHost else it }
        update {
            it.copy(hosts = nextHosts, lastServerInfo = info, lastError = null)
        }
        return true
    }

    fun markAppRunning(appId: String, running: Boolean, hostId: String? = null): Boolean {
        val id = appId.trim()
        val targetHost = hostId?.trim() ?: _state.value.activeHostId ?: return false
        val apps = _state.value.appsByHost[targetHost] ?: return false
        if (apps.none { it.id == id }) return false
        val updated = apps.map { if (it.id == id) it.copy(isRunning = running) else it }
        val nextMap = _state.value.appsByHost + (targetHost to updated)
        update {
            it.copy(appsByHost = nextMap).syncActiveApps()
        }
        return true
    }

    // ── Pairing orchestration ───────────────────────────────────────────────

    /** Starts PIN pairing against [hostId], generating a fresh 4-digit PIN. */
    fun beginPairing(hostId: String? = _state.value.activeHostId): PairingStatus? {
        val id = hostId?.trim() ?: _state.value.activeHostId ?: return null
        if (_state.value.hosts.none { it.id == id }) {
            fail("Host '$id' was not found")
            return null
        }
        val machine = SunshinePairingStateMachine(
            hostId = id,
            clock = clock,
            pinProvider = pinProvider,
        )
        val status = machine.start()
        pairingMachine = machine
        update {
            it.copy(
                pairing = status,
                pairingHostId = id,
                lastError = status.failureReason,
            )
        }
        return status
    }

    /** Sends the pairing challenge for the current PIN. */
    fun sendPairingChallenge(challengeId: String? = null): PairingStatus? {
        val machine = pairingMachine ?: return null
        val status = machine.sendChallenge(challengeId)
        update {
            it.copy(pairing = status, lastError = status.failureReason)
        }
        return status
    }

    /** Records the host response; PAIRED flips the host's paired flag. */
    fun completePairing(accepted: Boolean, reason: String? = null): PairingStatus? {
        val machine = pairingMachine ?: return null
        val status = machine.complete(accepted, reason)
        val currentState = _state.value
        val hostId = status.hostId ?: currentState.pairingHostId
        val nextHosts = if (accepted && status.state == PairingState.PAIRED && hostId != null) {
            currentState.hosts.map { if (it.id == hostId) it.copy(paired = true) else it }
        } else {
            currentState.hosts
        }
        update {
            it.copy(
                hosts = nextHosts,
                pairing = status,
                lastError = if (status.state == PairingState.FAILED) status.failureReason else null,
            )
        }
        return status
    }

    fun failPairing(reason: String): PairingStatus? {
        val machine = pairingMachine ?: return null
        val status = machine.fail(reason)
        update {
            it.copy(pairing = status, lastError = status.failureReason)
        }
        return status
    }

    fun resetPairing(): PairingStatus {
        pairingMachine?.reset()
        pairingMachine = null
        val reset = PairingStatus()
        update {
            it.copy(pairing = reset, pairingHostId = null, lastError = null)
        }
        return reset
    }

    // ── Preset + launch config ──────────────────────────────────────────────

    /** Selects the active preset, resetting the adaptive governor baseline. */
    fun setPreset(preset: StreamPreset): SunshineClientState {
        governor.reset(preset.bitrateKbps)
        val next = update { state ->
            val host = state.activeHost
            val resolvedAppId = state.session.appId ?: state.selectedAppId
            val app = state.apps.firstOrNull { it.id == resolvedAppId }
            val config = if (host != null && resolvedAppId != null) {
                buildLaunchConfig(host, app, preset, resolvedAppId)
            } else {
                state.lastLaunchConfig
            }
            val session = if (state.session.isActive && config != null) {
                state.session.copy(
                    config = config,
                    currentBitrateKbps = governor.currentBitrateKbps,
                )
            } else {
                state.session
            }
            state.copy(
                preset = preset,
                adaptiveBitrateKbps = governor.currentBitrateKbps,
                lastLaunchConfig = config,
                session = session,
                lastStats = null,
                lastBitrateDecision = null,
            )
        }
        return next
    }

    /**
     * Resolves a [StreamPreset] against host capability and app HDR support:
     * HDR10 requires both a 10-bit HEVC host and an HDR-capable app; otherwise
     * the config falls back to SDR HEVC. AV1 falls back to HEVC when absent.
     */
    fun buildLaunchConfig(
        host: SunshineHost,
        app: SunshineApp?,
        preset: StreamPreset,
        appId: String = app?.id ?: "",
    ): StreamLaunchConfig {
        val appAllowsHdr = app?.isHdrSupported != false
        val hdrAllowed = preset.hdr && appAllowsHdr && host.supportsHevc10Bit
        val codec = when (preset.codec) {
            StreamVideoCodec.H264 -> StreamVideoCodec.H264
            StreamVideoCodec.HEVC -> if (hdrAllowed) StreamVideoCodec.HEVC_HDR10 else StreamVideoCodec.HEVC
            StreamVideoCodec.HEVC_HDR10 -> if (hdrAllowed) StreamVideoCodec.HEVC_HDR10 else StreamVideoCodec.HEVC
            StreamVideoCodec.AV1 -> if (host.supportsAv1) StreamVideoCodec.AV1 else StreamVideoCodec.HEVC
        }
        val hdr = hdrAllowed && (codec == StreamVideoCodec.HEVC_HDR10 || preset.hdr)
        return StreamLaunchConfig(
            hostId = host.id,
            appId = appId.trim(),
            width = preset.width,
            height = preset.height,
            fps = preset.fps,
            bitrateKbps = preset.bitrateKbps.coerceIn(
                AdaptiveBitrateGovernor.MIN_BITRATE_KBPS,
                AdaptiveBitrateGovernor.MAX_BITRATE_KBPS,
            ),
            codec = codec,
            hdr = hdr,
            surround51 = false,
            gameOptimization = true,
            playAudioOnHost = false,
        )
    }

    // ── Wake-on-LAN ─────────────────────────────────────────────────────────

    /** Builds the WoL magic packet for a host without sending it. */
    fun buildWakeOnLanPacket(hostId: String? = _state.value.activeHostId): ByteArray? {
        val id = hostId?.trim() ?: _state.value.activeHostId ?: return null
        val host = _state.value.hosts.firstOrNull { it.id == id } ?: return null
        return WakeOnLan.buildMagicPacket(host.macAddress)
    }

    /** Builds and sends (via [wakePacketSender]) the WoL packet for a host. */
    fun wakeHost(hostId: String? = _state.value.activeHostId): ByteArray? {
        val id = hostId?.trim() ?: _state.value.activeHostId ?: return null
        val host = _state.value.hosts.firstOrNull { it.id == id }
        if (host == null) {
            fail("Host '$id' was not found")
            return null
        }
        val packet = WakeOnLan.buildMagicPacket(host.macAddress)
        if (packet == null) {
            fail("Host '${host.id}' has an invalid MAC address: '${host.macAddress}'")
            return null
        }
        wakePacketSender?.invoke(packet)
        update { it.copy(lastWakePacketSent = true, lastError = null) }
        return packet
    }

    // ── Session lifecycle ───────────────────────────────────────────────────

    /**
     * Starts a streaming session: `IDLE/STOPPED -> WAKING`. Sends a WoL magic
     * packet when the host MAC is valid, builds the launch config and resets
     * the adaptive bitrate governor to the preset baseline.
     */
    fun startSession(
        hostId: String? = _state.value.activeHostId,
        appId: String? = _state.value.selectedAppId,
        preset: StreamPreset = _state.value.preset,
        wakeIfNeeded: Boolean = true,
    ): Boolean {
        val currentState = _state.value
        val resolvedHostId = hostId?.trim() ?: currentState.activeHostId
        val host = resolvedHostId?.let { id -> currentState.hosts.firstOrNull { it.id == id } }
        if (host == null) return fail("No valid host selected")
        val resolvedAppId = appId?.trim()?.takeIf { it.isNotEmpty() }
            ?: return fail("No app selected")
        val phase = currentState.session.phase
        if (phase != StreamSessionState.IDLE && phase != StreamSessionState.STOPPED) {
            return fail("A session is already active in state $phase")
        }
        val app = (currentState.appsByHost[host.id] ?: emptyList()).firstOrNull { it.id == resolvedAppId }
        val config = buildLaunchConfig(host, app, preset, resolvedAppId)
        val now = clock()
        val wakePacket = if (wakeIfNeeded) WakeOnLan.buildMagicPacket(host.macAddress) else null
        if (wakePacket != null) wakePacketSender?.invoke(wakePacket)
        governor.reset(config.bitrateKbps)
        val session = StreamSession(
            id = "session-${host.id}-$now",
            hostId = host.id,
            appId = resolvedAppId,
            phase = StreamSessionState.WAKING,
            config = config,
            currentBitrateKbps = governor.currentBitrateKbps,
            startedAtMillis = now,
            wakeAtMillis = now,
            lastTransitionReason = "Waking host '${host.name}' for app '$resolvedAppId'",
        )
        update { state ->
            state.copy(
                activeHostId = host.id,
                selectedAppId = resolvedAppId,
                preset = preset,
                session = session,
                adaptiveBitrateKbps = governor.currentBitrateKbps,
                lastLaunchConfig = config,
                lastStats = null,
                lastBitrateDecision = null,
                lastWakePacketSent = wakePacket != null,
                lastError = null,
            ).syncActiveApps(host.id)
        }
        return true
    }

    /** `WAKING -> CONNECTING` once the host responds on the LAN. */
    fun markHostAwake(): Boolean {
        val currentState = _state.value
        if (currentState.session.phase != StreamSessionState.WAKING) return false
        val now = clock()
        update {
            it.copy(
                session = it.session.copy(
                    phase = StreamSessionState.CONNECTING,
                    connectingAtMillis = now,
                    lastTransitionReason = "Host awake — opening Moonlight stream session",
                ),
                lastError = null,
            )
        }
        return true
    }

    /** `CONNECTING -> STREAMING` (also marks the launched app as running). */
    fun markStreamConnected(): Boolean {
        val currentState = _state.value
        if (currentState.session.phase != StreamSessionState.CONNECTING) return false
        val now = clock()
        val appId = currentState.session.appId
        val hostId = currentState.session.hostId
        var nextAppsMap = currentState.appsByHost
        if (appId != null && hostId != null) {
            val apps = currentState.appsByHost[hostId]
            if (apps != null && apps.any { it.id == appId }) {
                nextAppsMap = currentState.appsByHost + (hostId to
                    apps.map { if (it.id == appId) it.copy(isRunning = true) else it })
            }
        }
        update {
            it.copy(
                appsByHost = nextAppsMap,
                session = it.session.copy(
                    phase = StreamSessionState.STREAMING,
                    connectedAtMillis = now,
                    currentBitrateKbps = governor.currentBitrateKbps,
                    lastTransitionReason = "Streaming at ${it.session.config?.width ?: 1920}×" +
                        "${it.session.config?.height ?: 1200}@${it.session.config?.fps ?: 120}Hz",
                ),
                lastError = null,
            ).syncActiveApps()
        }
        return true
    }

    /** `STREAMING/CONNECTING -> RECONNECTING` on link drop or decode stall. */
    fun beginReconnect(reason: String? = null): Boolean {
        val currentState = _state.value
        if (!currentState.session.isActive) return false
        update {
            it.copy(
                session = it.session.copy(
                    phase = StreamSessionState.RECONNECTING,
                    connectedAtMillis = null,
                    reconnectAttempts = it.session.reconnectAttempts + 1,
                    lastTransitionReason = reason?.trim()?.takeIf { r -> r.isNotEmpty() }
                        ?: "Connection dropped — attempting recovery",
                ),
                lastError = reason,
            )
        }
        return true
    }

    /** `RECONNECTING -> CONNECTING`, re-issuing the handshake. */
    fun retryConnection(): Boolean {
        val currentState = _state.value
        if (currentState.session.phase != StreamSessionState.RECONNECTING) return false
        val now = clock()
        update {
            it.copy(
                session = it.session.copy(
                    phase = StreamSessionState.CONNECTING,
                    connectingAtMillis = now,
                    lastTransitionReason = "Retrying connection (attempt ${it.session.reconnectAttempts})",
                ),
                lastError = null,
            )
        }
        return true
    }

    /** Any active phase `-> STOPPED`; marks the running app as stopped. */
    fun stopSession(reason: String? = null): Boolean {
        val currentState = _state.value
        if (!currentState.session.isActive) return false
        val now = clock()
        val appId = currentState.session.appId
        val hostId = currentState.session.hostId
        var nextAppsMap = currentState.appsByHost
        if (appId != null && hostId != null) {
            val apps = currentState.appsByHost[hostId]
            if (apps != null && apps.any { it.id == appId }) {
                nextAppsMap = currentState.appsByHost + (hostId to
                    apps.map { if (it.id == appId) it.copy(isRunning = false) else it })
            }
        }
        update {
            it.copy(
                appsByHost = nextAppsMap,
                session = it.session.copy(
                    phase = StreamSessionState.STOPPED,
                    stoppedAtMillis = now,
                    lastTransitionReason = reason?.trim()?.takeIf { r -> r.isNotEmpty() }
                        ?: "Session stopped",
                ),
            ).syncActiveApps()
        }
        return true
    }

    /** `STOPPED/IDLE -> IDLE`, clearing the finished session descriptor. */
    fun resetSession(): Boolean {
        val currentState = _state.value
        if (currentState.session.phase != StreamSessionState.STOPPED &&
            currentState.session.phase != StreamSessionState.IDLE
        ) {
            return false
        }
        update { it.copy(session = StreamSession()) }
        return true
    }

    // ── Stats ingestion + adaptive bitrate ──────────────────────────────────

    /** Feeds live stream telemetry into the adaptive bitrate governor. */
    fun ingestStats(stats: StreamNetworkStats): BitrateDecision {
        val sanitized = stats.sanitized()
        val decision = governor.observe(sanitized)
        update {
            it.copy(
                lastStats = sanitized,
                lastBitrateDecision = decision,
                adaptiveBitrateKbps = decision.bitrateKbps,
                session = if (it.session.isActive) {
                    it.session.copy(currentBitrateKbps = decision.bitrateKbps)
                } else {
                    it.session
                },
            )
        }
        return decision
    }

    fun ingestStats(
        packetLossPercent: Float,
        decodeMs: Float,
        rttMs: Float,
        thermalPressure: Float = 0f,
    ): BitrateDecision = ingestStats(
        StreamNetworkStats(
            packetLossPercent = packetLossPercent,
            decodeMs = decodeMs,
            rttMs = rttMs,
            thermalPressure = thermalPressure,
        ),
    )

    // ── URL builders (instance helpers) ─────────────────────────────────────

    private fun resolveHost(hostId: String?): SunshineHost? {
        val id = hostId?.trim() ?: _state.value.activeHostId ?: return null
        return _state.value.hosts.firstOrNull { it.id == id }
    }

    fun serverInfoUrl(hostId: String? = null, useHttps: Boolean = false): String? =
        resolveHost(hostId)?.let { buildServerInfoUrl(it, useHttps) }

    fun appListUrl(hostId: String? = null, useHttps: Boolean = false): String? =
        resolveHost(hostId)?.let { buildAppListUrl(it, useHttps) }

    fun launchUrl(
        hostId: String? = null,
        config: StreamLaunchConfig? = _state.value.lastLaunchConfig,
        useHttps: Boolean = false,
    ): String? {
        val host = resolveHost(hostId) ?: return null
        val resolved = config ?: return null
        return buildLaunchUrl(host, resolved, useHttps)
    }

    fun resumeUrl(
        hostId: String? = null,
        config: StreamLaunchConfig? = _state.value.lastLaunchConfig,
        useHttps: Boolean = false,
    ): String? {
        val host = resolveHost(hostId) ?: return null
        return buildResumeUrl(host, config, useHttps)
    }

    fun cancelUrl(
        hostId: String? = null,
        appId: String? = _state.value.selectedAppId,
        useHttps: Boolean = false,
    ): String? {
        val host = resolveHost(hostId) ?: return null
        return buildCancelUrl(host, appId, useHttps)
    }

    companion object {
        const val DEFAULT_HTTP_PORT: Int = 47989
        const val DEFAULT_HTTPS_PORT: Int = 47984
        const val PATH_SERVERINFO: String = "/serverinfo"
        const val PATH_APPLIST: String = "/applist"
        const val PATH_LAUNCH: String = "/launch"
        const val PATH_RESUME: String = "/resume"
        const val PATH_CANCEL: String = "/cancel"

        /** Builds `scheme://host:port` from a [SunshineHost]. */
        fun buildBaseUrl(host: SunshineHost, useHttps: Boolean = false): String {
            val scheme = if (useHttps) "https" else "http"
            val port = if (useHttps) {
                host.httpsPort.takeIf { it in 1..65535 } ?: DEFAULT_HTTPS_PORT
            } else {
                host.httpPort.takeIf { it in 1..65535 } ?: DEFAULT_HTTP_PORT
            }
            val rawAddress = host.address.trim().trimEnd('/')
            val stripped = rawAddress.substringAfter("://", rawAddress)
            val hostPart = if (stripped.contains(':') && !stripped.startsWith("[")) "[$stripped]" else stripped
            return "$scheme://$hostPart:$port"
        }

        private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

        private fun configQuery(config: StreamLaunchConfig): String {
            val pairs = listOf(
                "appid" to config.appId,
                "width" to config.width.toString(),
                "height" to config.height.toString(),
                "fps" to config.fps.toString(),
                "bitrate" to config.bitrateKbps.toString(),
                "codec" to config.codec.wire,
                "hdr" to if (config.hdr) "1" else "0",
                "surround51" to if (config.surround51) "1" else "0",
                "gameoptimization" to if (config.gameOptimization) "1" else "0",
                "playaudioonhost" to if (config.playAudioOnHost) "1" else "0",
            )
            return pairs.joinToString("&") { (key, value) -> "$key=${encode(value)}" }
        }

        /** `GET /serverinfo` URL. */
        fun buildServerInfoUrl(host: SunshineHost, useHttps: Boolean = false): String =
            "${buildBaseUrl(host, useHttps)}$PATH_SERVERINFO"

        /** `GET /applist` URL. */
        fun buildAppListUrl(host: SunshineHost, useHttps: Boolean = false): String =
            "${buildBaseUrl(host, useHttps)}$PATH_APPLIST"

        /** `GET /launch?appid=...&width=...` URL. */
        fun buildLaunchUrl(
            host: SunshineHost,
            config: StreamLaunchConfig,
            useHttps: Boolean = false,
        ): String = "${buildBaseUrl(host, useHttps)}$PATH_LAUNCH?${configQuery(config)}"

        /** `GET /resume` URL (with full config query when provided). */
        fun buildResumeUrl(
            host: SunshineHost,
            config: StreamLaunchConfig? = null,
            useHttps: Boolean = false,
            appId: String? = null,
        ): String {
            val query = when {
                config != null -> configQuery(config)
                !appId.isNullOrBlank() -> "appid=${encode(appId.trim())}"
                else -> null
            }
            val base = "${buildBaseUrl(host, useHttps)}$PATH_RESUME"
            return if (query != null) "$base?$query" else base
        }

        /** `GET /cancel` URL, optionally scoped to [appId]. */
        fun buildCancelUrl(
            host: SunshineHost,
            appId: String? = null,
            useHttps: Boolean = false,
        ): String {
            val base = "${buildBaseUrl(host, useHttps)}$PATH_CANCEL"
            return if (appId.isNullOrBlank()) base else "$base?appid=${encode(appId.trim())}"
        }
    }
}
