package com.bloodaura.core.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * Parsed and validated contents of a `bloodaura://pair?...` QR pairing URI.
 *
 * The [pin] is short-lived and single-use; callers must feed it straight into
 * the LAN pairing handshake and must never log it.
 */
data class QrPairingPayload(
    val host: String,
    val port: Int,
    val pin: String,
    val fingerprint: String,
    val expiresAtMs: Long,
    val nonce: String,
) {
    /** Convenience alias matching the `fp` query parameter. */
    val fp: String get() = fingerprint

    /** Convenience alias matching the `exp` query parameter. */
    val exp: Long get() = expiresAtMs

    override fun toString(): String =
        "QrPairingPayload(host=$host, port=$port, pin=***, fingerprint=$fingerprint, " +
            "expiresAtMs=$expiresAtMs, nonce=$nonce)"
}

/** Reasons a QR pairing URI is rejected. */
enum class QrPairingRejectionReason {
    EMPTY_PAYLOAD,
    PAYLOAD_TOO_LARGE,
    CONTROL_CHARACTER,
    INVALID_CHARACTER,
    INVALID_SCHEME,
    INVALID_ROUTE,
    INVALID_QUERY,
    MISSING_PARAMETER,
    DUPLICATE_PARAMETER,
    UNKNOWN_PARAMETER,
    INVALID_HOST,
    NON_LAN_HOST,
    INVALID_PORT,
    INVALID_PIN,
    INVALID_FINGERPRINT,
    INVALID_EXPIRY,
    EXPIRED_URI,
    FUTURE_SKEW,
    INVALID_NONCE,
    REPLAYED_NONCE,
}

/** Outcome of scanning or validating a QR pairing URI. */
sealed interface QrPairingResult {
    data class Accepted(val pairing: QrPairingPayload) : QrPairingResult

    data class Rejected(
        val reason: QrPairingRejectionReason,
        val message: String,
    ) : QrPairingResult
}

/**
 * Generates and strictly validates one-glance QR pairing URIs for pairing a
 * phone/laptop with the XREAL Aura Compute Puck:
 *
 * ```
 * bloodaura://pair?host=<lan-host>&port=<1..65535>&pin=<6 digits>&fp=<64 hex>&exp=<epoch ms>&nonce=<opaque>
 * ```
 *
 * Security properties:
 *  - Only the exact `bloodaura` scheme and `pair` route are accepted.
 *  - `host` must be an RFC-1918 IPv4 address (`10/8`, `172.16/12`, `192.168/16`),
 *    a loopback address (`127/8`), `localhost`, or a valid `.local` mDNS name.
 *    Public IPs, link-local/CGNAT ranges, and public hostnames are rejected.
 *  - `port` must be an unsigned decimal integer in `1..65535` with no leading zeros.
 *  - `pin` must be exactly six ASCII digits.
 *  - `fp` must be exactly 64 hexadecimal characters (SHA-256 certificate
 *    fingerprint); uppercase input is normalized to lowercase.
 *  - `exp` is an epoch-millisecond deadline. Expired URIs (`now >= exp`) and
 *    deadlines further than [maxFutureSkewMs] in the future are rejected.
 *  - Every accepted URI consumes its nonce. Replaying an already-consumed
 *    nonce is rejected with [QrPairingRejectionReason.REPLAYED_NONCE]. URIs
 *    that omit `nonce` use a deterministic nonce derived from the remaining
 *    fields so they are still replay-protected.
 *  - Payloads larger than [maxPayloadLength] characters or containing control
 *    / non-printable characters are rejected before parsing.
 *
 * All validation entry points ([scan], [validate], [validateAndConsume]) are
 * single-use: they atomically consume the nonce on success. Use [preview] for
 * a non-consuming check in UI code (for example, showing pairing details).
 */
class SpatialQrCodePairingScanner(
    private val now: () -> Long = { System.currentTimeMillis() },
    private val random: SecureRandom = SecureRandom(),
    private val defaultTtlMs: Long = DEFAULT_TTL_MS,
    private val maxFutureSkewMs: Long = MAX_FUTURE_SKEW_MS,
    private val maxPayloadLength: Int = MAX_PAYLOAD_LENGTH,
    private val nonceRetentionMs: Long = NONCE_RETENTION_MS,
    private val maxRememberedNonces: Int = MAX_REMEMBERED_NONCES,
) {
    init {
        require(defaultTtlMs > 0L && defaultTtlMs <= maxFutureSkewMs) {
            "defaultTtlMs must be positive and <= maxFutureSkewMs"
        }
        require(maxFutureSkewMs > 0L) { "maxFutureSkewMs must be positive" }
        require(maxPayloadLength > 0) { "maxPayloadLength must be positive" }
        require(nonceRetentionMs >= maxFutureSkewMs) {
            "nonceRetentionMs must be >= maxFutureSkewMs"
        }
        require(maxRememberedNonces > 0) { "maxRememberedNonces must be positive" }
    }

    private val lock = Any()

    /** Maps consumed nonce -> timestamp (ms) after which the replay entry may be pruned. */
    private val consumedNonces = LinkedHashMap<String, Long>()

    /** Number of nonces currently retained in the replay cache. */
    val consumedNonceCount: Int get() = synchronized(lock) { consumedNonces.size }

    /**
     * Builds a canonical pairing URI. All inputs are validated with the same
     * strict rules used by [scan]; invalid values throw [IllegalArgumentException].
     *
     * When [nonce] is null a fresh 128-bit random nonce (32 lowercase hex chars)
     * is generated.
     */
    fun generatePairingUri(
        host: String,
        pin: String,
        fingerprint: String,
        port: Int = DEFAULT_PORT,
        ttlMs: Long = defaultTtlMs,
        nonce: String? = null,
        nowMs: Long = now(),
    ): String {
        val hostCheck = classifyHost(host)
        require(hostCheck is HostCheck.Allowed) {
            "Host must be an RFC-1918/loopback/.local address: $host"
        }
        val cleanHost = hostCheck.normalized
        require(port in 1..65535) { "Port must be in 1..65535: $port" }
        require(isValidPin(pin)) { "PIN must be exactly $PIN_LENGTH ASCII digits" }
        require(isValidFingerprint(fingerprint)) {
            "Fingerprint must be exactly $FINGERPRINT_HEX_LENGTH hex characters"
        }
        require(ttlMs > 0L && ttlMs <= maxFutureSkewMs) {
            "ttlMs must be in 1..$maxFutureSkewMs"
        }
        val cleanNonce = if (nonce == null) {
            generateNonce()
        } else {
            require(isValidNonce(nonce)) {
                "Nonce must be 1..$MAX_NONCE_LENGTH URL-safe characters"
            }
            nonce
        }
        require(nowMs <= Long.MAX_VALUE - ttlMs) { "Expiry timestamp overflow" }
        val expiresAtMs = nowMs + ttlMs
        val cleanFingerprint = fingerprint.lowercase(Locale.ROOT)
        return buildString {
            append(SCHEME).append("://").append(ROUTE)
            append("?host=").append(cleanHost)
            append("&port=").append(port)
            append("&pin=").append(pin)
            append("&fp=").append(cleanFingerprint)
            append("&exp=").append(expiresAtMs)
            append("&nonce=").append(cleanNonce)
        }
    }

    /**
     * Validates [payload] and atomically consumes its pairing nonce.
     * A second call with the same URI (or nonce) is rejected as a replay.
     */
    fun scan(payload: String, nowMs: Long = now()): QrPairingResult =
        evaluate(payload, nowMs, shouldConsumeNonce = true)

    /** Alias for [scan]: validates and consumes the pairing nonce. */
    fun validate(payload: String, nowMs: Long = now()): QrPairingResult =
        evaluate(payload, nowMs, shouldConsumeNonce = true)

    /** Alias for [scan]: validates and consumes the pairing nonce. */
    fun validateAndConsume(payload: String, nowMs: Long = now()): QrPairingResult =
        evaluate(payload, nowMs, shouldConsumeNonce = true)

    /**
     * Validates [payload] without consuming its nonce. Already-consumed nonces
     * are still reported as [QrPairingRejectionReason.REPLAYED_NONCE].
     */
    fun preview(payload: String, nowMs: Long = now()): QrPairingResult =
        evaluate(payload, nowMs, shouldConsumeNonce = false)

    private fun evaluate(payload: String, nowMs: Long, shouldConsumeNonce: Boolean): QrPairingResult {
        val parsedOrError = parseAndValidate(payload, nowMs)
        if (parsedOrError is ParseOutcome.Failed) {
            return QrPairingResult.Rejected(parsedOrError.reason, parsedOrError.message)
        }
        val pairing = (parsedOrError as ParseOutcome.Parsed).pairing

        if (shouldConsumeNonce) {
            if (!consumeNonce(pairing.nonce, nowMs)) {
                return QrPairingResult.Rejected(
                    QrPairingRejectionReason.REPLAYED_NONCE,
                    "Pairing nonce has already been consumed",
                )
            }
        } else if (isNonceConsumed(pairing.nonce, nowMs)) {
            return QrPairingResult.Rejected(
                QrPairingRejectionReason.REPLAYED_NONCE,
                "Pairing nonce has already been consumed",
            )
        }
        return QrPairingResult.Accepted(pairing)
    }

    private fun parseAndValidate(payload: String, nowMs: Long): ParseOutcome {
        if (payload.isEmpty()) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.EMPTY_PAYLOAD,
                "QR payload is empty",
            )
        }
        if (payload.length > maxPayloadLength) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.PAYLOAD_TOO_LARGE,
                "QR payload exceeds $maxPayloadLength characters",
            )
        }
        if (payload.any { it.code < 0x20 || it.code == 0x7F }) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.CONTROL_CHARACTER,
                "QR payload contains control characters",
            )
        }
        if (payload.any { it.code !in 0x21..0x7E }) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_CHARACTER,
                "QR payload contains non-printable or non-ASCII characters",
            )
        }

        val schemeSeparator = payload.indexOf("://")
        if (schemeSeparator <= 0) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_SCHEME,
                "Missing URI scheme",
            )
        }
        val scheme = payload.substring(0, schemeSeparator)
        if (scheme != SCHEME) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_SCHEME,
                "Unsupported URI scheme: $scheme",
            )
        }
        val remainder = payload.substring(schemeSeparator + 3)
        if (remainder.indexOf('#') >= 0) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_QUERY,
                "URI fragments are not allowed",
            )
        }
        val queryStart = remainder.indexOf('?')
        if (queryStart < 0) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_QUERY,
                "Pairing URI is missing its query string",
            )
        }
        val route = remainder.substring(0, queryStart)
        if (route != ROUTE) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_ROUTE,
                "Unsupported pairing route: $route",
            )
        }
        val query = remainder.substring(queryStart + 1)
        if (query.isEmpty()) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.MISSING_PARAMETER,
                "Pairing URI has no parameters",
            )
        }

        val params = LinkedHashMap<String, String>()
        for (segment in query.split('&')) {
            if (segment.isEmpty()) {
                return ParseOutcome.Failed(
                    QrPairingRejectionReason.INVALID_QUERY,
                    "Empty query segment",
                )
            }
            val eq = segment.indexOf('=')
            if (eq <= 0) {
                return ParseOutcome.Failed(
                    QrPairingRejectionReason.INVALID_QUERY,
                    "Malformed query parameter",
                )
            }
            val key = segment.substring(0, eq)
            val value = segment.substring(eq + 1)
            if (value.isEmpty()) {
                return ParseOutcome.Failed(
                    QrPairingRejectionReason.MISSING_PARAMETER,
                    "Parameter '$key' is empty",
                )
            }
            if (value.indexOf('=') >= 0) {
                return ParseOutcome.Failed(
                    QrPairingRejectionReason.INVALID_QUERY,
                    "Malformed value for parameter '$key'",
                )
            }
            val canonicalKey = when (key) {
                "host", "port", "pin", "fp", "exp", "nonce" -> key
                "n" -> "nonce"
                else -> return ParseOutcome.Failed(
                    QrPairingRejectionReason.UNKNOWN_PARAMETER,
                    "Unknown pairing parameter: $key",
                )
            }
            if (params.containsKey(canonicalKey)) {
                return ParseOutcome.Failed(
                    QrPairingRejectionReason.DUPLICATE_PARAMETER,
                    "Duplicate pairing parameter: $canonicalKey",
                )
            }
            params[canonicalKey] = value
        }

        for (required in REQUIRED_PARAMETERS) {
            if (!params.containsKey(required)) {
                return ParseOutcome.Failed(
                    QrPairingRejectionReason.MISSING_PARAMETER,
                    "Missing required parameter: $required",
                )
            }
        }

        val hostResult = classifyHost(params.getValue("host"))
        val host = when (hostResult) {
            is HostCheck.Allowed -> hostResult.normalized
            is HostCheck.Rejected -> return ParseOutcome.Failed(hostResult.reason, hostResult.message)
        }

        val portRaw = params.getValue("port")
        if (portRaw.length > 5 || !portRaw.all { it in '0'..'9' }) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_PORT,
                "Port must be a decimal integer in 1..65535",
            )
        }
        if (portRaw.length > 1 && portRaw[0] == '0') {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_PORT,
                "Port must not contain leading zeros",
            )
        }
        val port = portRaw.toIntOrNull()
        if (port == null || port !in 1..65535) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_PORT,
                "Port must be a decimal integer in 1..65535",
            )
        }

        val pin = params.getValue("pin")
        if (!isValidPin(pin)) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_PIN,
                "PIN must be exactly $PIN_LENGTH ASCII digits",
            )
        }

        val fpRaw = params.getValue("fp")
        if (!isValidFingerprint(fpRaw)) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_FINGERPRINT,
                "Fingerprint must be exactly $FINGERPRINT_HEX_LENGTH hex characters",
            )
        }
        val fingerprint = fpRaw.lowercase(Locale.ROOT)

        val expRaw = params.getValue("exp")
        if (expRaw.length > 19 || !expRaw.all { it in '0'..'9' }) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_EXPIRY,
                "Expiry must be a positive epoch-millisecond timestamp",
            )
        }
        if (expRaw.length > 1 && expRaw[0] == '0') {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_EXPIRY,
                "Expiry must not contain leading zeros",
            )
        }
        val expiresAtMs = expRaw.toLongOrNull()
        if (expiresAtMs == null || expiresAtMs <= 0L) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.INVALID_EXPIRY,
                "Expiry must be a positive epoch-millisecond timestamp",
            )
        }
        if (nowMs >= expiresAtMs) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.EXPIRED_URI,
                "Pairing URI has expired",
            )
        }
        val remainingMs = try {
            Math.subtractExact(expiresAtMs, nowMs)
        } catch (_: ArithmeticException) {
            Long.MAX_VALUE
        }
        if (remainingMs > maxFutureSkewMs) {
            return ParseOutcome.Failed(
                QrPairingRejectionReason.FUTURE_SKEW,
                "Pairing URI expires too far in the future",
            )
        }

        val explicitNonce = params["nonce"]
        val nonce = if (explicitNonce == null) {
            deriveNonce(host, port, pin, fingerprint, expiresAtMs)
        } else {
            if (!isValidNonce(explicitNonce)) {
                return ParseOutcome.Failed(
                    QrPairingRejectionReason.INVALID_NONCE,
                    "Nonce must be 1..$MAX_NONCE_LENGTH URL-safe characters",
                )
            }
            explicitNonce
        }

        return ParseOutcome.Parsed(
            QrPairingPayload(
                host = host,
                port = port,
                pin = pin,
                fingerprint = fingerprint,
                expiresAtMs = expiresAtMs,
                nonce = nonce,
            ),
        )
    }

    private fun isNonceConsumed(nonce: String, nowMs: Long): Boolean = synchronized(lock) {
        pruneConsumedLocked(nowMs)
        consumedNonces.containsKey(nonce)
    }

    private fun consumeNonce(nonce: String, nowMs: Long): Boolean = synchronized(lock) {
        pruneConsumedLocked(nowMs)
        if (consumedNonces.containsKey(nonce)) return@synchronized false
        while (consumedNonces.size >= maxRememberedNonces) {
            val iterator = consumedNonces.entries.iterator()
            if (!iterator.hasNext()) break
            iterator.next()
            iterator.remove()
        }
        val retainUntilMs = if (nowMs > Long.MAX_VALUE - nonceRetentionMs) {
            Long.MAX_VALUE
        } else {
            nowMs + nonceRetentionMs
        }
        consumedNonces[nonce] = retainUntilMs
        true
    }

    private fun pruneConsumedLocked(nowMs: Long) {
        val iterator = consumedNonces.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value <= nowMs) {
                iterator.remove()
            }
        }
    }

    private fun generateNonce(): String {
        val bytes = ByteArray(NONCE_BYTES)
        random.nextBytes(bytes)
        return bytes.toHex()
    }

    private fun deriveNonce(
        host: String,
        port: Int,
        pin: String,
        fingerprint: String,
        expiresAtMs: Long,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$host|$port|$pin|$fingerprint|$expiresAtMs".toByteArray(Charsets.UTF_8))
        return digest.toHex().substring(0, DERIVED_NONCE_HEX_LENGTH)
    }

    private sealed interface ParseOutcome {
        data class Parsed(val pairing: QrPairingPayload) : ParseOutcome
        data class Failed(val reason: QrPairingRejectionReason, val message: String) : ParseOutcome
    }

    private sealed interface HostCheck {
        data class Allowed(val normalized: String) : HostCheck
        data class Rejected(val reason: QrPairingRejectionReason, val message: String) : HostCheck
    }

    companion object {
        const val SCHEME: String = "bloodaura"
        const val ROUTE: String = "pair"
        const val DEFAULT_PORT: Int = 8443
        const val DEFAULT_TTL_MS: Long = 120_000L
        const val MAX_FUTURE_SKEW_MS: Long = 5 * 60_000L
        const val NONCE_RETENTION_MS: Long = 10 * 60_000L
        const val MAX_PAYLOAD_LENGTH: Int = 1024
        const val MAX_REMEMBERED_NONCES: Int = 4096
        const val PIN_LENGTH: Int = 6
        const val FINGERPRINT_HEX_LENGTH: Int = 64
        const val NONCE_BYTES: Int = 16
        const val MAX_NONCE_LENGTH: Int = 128

        private const val DERIVED_NONCE_HEX_LENGTH: Int = 32

        private val REQUIRED_PARAMETERS = listOf("host", "port", "pin", "fp", "exp")

        /** Returns true when [host] is an allowed RFC-1918, loopback or `.local` host. */
        fun isAllowedHost(host: String?): Boolean =
            host != null && classifyHost(host) is HostCheck.Allowed

        /** Returns true when [pin] is exactly six ASCII digits. */
        fun isValidPin(pin: String?): Boolean =
            pin != null && pin.length == PIN_LENGTH && pin.all { it in '0'..'9' }

        /** Returns true when [fingerprint] is exactly 64 hexadecimal characters. */
        fun isValidFingerprint(fingerprint: String?): Boolean =
            fingerprint != null &&
                fingerprint.length == FINGERPRINT_HEX_LENGTH &&
                fingerprint.all { it.isHexDigit() }

        /** Returns true when [nonce] is a non-empty URL-safe token of bounded length. */
        fun isValidNonce(nonce: String?): Boolean {
            if (nonce.isNullOrEmpty() || nonce.length > MAX_NONCE_LENGTH) return false
            return nonce.all { c ->
                c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' ||
                    c == '-' || c == '_' || c == '.' || c == '~'
            }
        }

        private fun Char.isHexDigit(): Boolean =
            this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

        private fun ByteArray.toHex(): String {
            val digits = "0123456789abcdef"
            return buildString(size * 2) {
                for (byte in this@toHex) {
                    val value = byte.toInt() and 0xFF
                    append(digits[value ushr 4])
                    append(digits[value and 0x0F])
                }
            }
        }

        private fun classifyHost(rawHost: String): HostCheck {
            if (rawHost.isEmpty() || rawHost.length > 253) {
                return HostCheck.Rejected(
                    QrPairingRejectionReason.INVALID_HOST,
                    "Host is empty or too long",
                )
            }
            val asciiHost = rawHost.all { c ->
                c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '.' || c == '-'
            }
            if (!asciiHost) {
                return HostCheck.Rejected(
                    QrPairingRejectionReason.INVALID_HOST,
                    "Host contains invalid characters",
                )
            }

            val labels = rawHost.split('.')
            if (labels.any { it.isEmpty() }) {
                return HostCheck.Rejected(
                    QrPairingRejectionReason.INVALID_HOST,
                    "Host contains an empty label",
                )
            }

            val allNumeric = labels.all { label -> label.all { it in '0'..'9' } }
            if (allNumeric) {
                val ipv4 = parseIpv4(labels)
                if (ipv4 == null) {
                    return HostCheck.Rejected(
                        QrPairingRejectionReason.INVALID_HOST,
                        "Invalid IPv4 address: $rawHost",
                    )
                }
                return if (isPrivateOrLoopbackIpv4(ipv4)) {
                    HostCheck.Allowed(ipv4.joinToString("."))
                } else {
                    HostCheck.Rejected(
                        QrPairingRejectionReason.NON_LAN_HOST,
                        "Host is not an RFC-1918 or loopback address: $rawHost",
                    )
                }
            }

            if (labels.any { !isValidDnsLabel(it) }) {
                return HostCheck.Rejected(
                    QrPairingRejectionReason.INVALID_HOST,
                    "Invalid hostname: $rawHost",
                )
            }

            val lower = rawHost.lowercase(Locale.ROOT)
            if (lower == "localhost") {
                return HostCheck.Allowed("localhost")
            }
            if (lower.endsWith(".local") && lower != ".local") {
                return HostCheck.Allowed(lower)
            }
            return HostCheck.Rejected(
                QrPairingRejectionReason.NON_LAN_HOST,
                "Host must be on the local .local domain: $rawHost",
            )
        }

        private fun isValidDnsLabel(label: String): Boolean {
            if (label.isEmpty() || label.length > 63) return false
            if (label.first() == '-' || label.last() == '-') return false
            return label.all { c ->
                c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-'
            }
        }

        private fun parseIpv4(labels: List<String>): IntArray? {
            if (labels.size != 4) return null
            val octets = IntArray(4)
            for (index in 0 until 4) {
                val label = labels[index]
                if (label.isEmpty() || label.length > 3) return null
                if (!label.all { it in '0'..'9' }) return null
                if (label.length > 1 && label[0] == '0') return null
                val value = label.toIntOrNull() ?: return null
                if (value !in 0..255) return null
                octets[index] = value
            }
            return octets
        }

        private fun isPrivateOrLoopbackIpv4(octets: IntArray): Boolean {
            val first = octets[0]
            val second = octets[1]
            return when (first) {
                10 -> true
                127 -> true
                192 -> second == 168
                172 -> second in 16..31
                else -> false
            }
        }
    }
}
