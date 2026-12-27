package com.bloodaura.core.connectivity

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraProtocolCodec
import com.bloodaura.core.protocol.MediaAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * LAN-only peer guard for the companion web remote. Delegates to the shared
 * [LanPeerGuard] so phone/laptop pairing accepts only RFC1918 private Wi-Fi
 * subnets (10/8, 172.16/12, 192.168/16) and loopback 127.0.0.1.
 */
object RemoteLanGuard {
    fun isLanAddress(address: String?): Boolean = LanPeerGuard.isLanAddress(address)

    fun requireLanAddress(address: String?): String = LanPeerGuard.requireLanAddress(address)
}

/** Per-device capability granted when a phone/laptop pairs with Aura. */
enum class RemoteDevicePermission {
    /** Trackpad, keyboard, media keys and heartbeats only. */
    INPUT_ONLY,

    /** Everything in [INPUT_ONLY] plus Aura command execution and URL beaming. */
    FULL_CONTROL,
}

typealias RemotePermission = RemoteDevicePermission

/** Trackpad gesture metadata carried alongside a [RemoteControlMessage.TrackpadDelta]. */
enum class RemoteTapKind(val wire: String) {
    NONE("none"),
    TAP("tap"),
    DOUBLE_TAP("double_tap"),
    LONG_PRESS("long_press"),
    RIGHT_CLICK("right_click"),
    TWO_FINGER_TAP("two_finger_tap");

    companion object {
        fun fromWire(raw: String?): RemoteTapKind? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/** Keyboard modifier flags that mirror Android KeyEvent meta-state bits. */
enum class RemoteKeyModifier(val wire: String, val metaBit: Int) {
    SHIFT("shift", 1 shl 0),
    CTRL("ctrl", 1 shl 1),
    ALT("alt", 1 shl 2),
    META("meta", 1 shl 3),
    FN("fn", 1 shl 4);

    companion object {
        fun fromWire(raw: String?): RemoteKeyModifier? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/** A time-limited 6-digit pairing PIN shown on the Aura display. */
data class PairingPin(
    val pin: String,
    val issuedAtMs: Long,
    val expiresAtMs: Long,
) {
    val ttlMs: Long get() = (expiresAtMs - issuedAtMs).coerceAtLeast(0L)

    fun isExpired(nowMs: Long): Boolean = nowMs >= expiresAtMs

    fun remainingMs(nowMs: Long): Long = (expiresAtMs - nowMs).coerceAtLeast(0L)

    fun isValidAt(nowMs: Long): Boolean =
        !isExpired(nowMs) && pin.length == 6 && pin.all { it.isDigit() }
}

/** Read-only pairing state for UI / telemetry. */
data class PairingSnapshot(
    val activePin: PairingPin? = null,
    val failedAttempts: Int = 0,
    val maxFailedAttempts: Int = 5,
    val lockedOutUntilMs: Long? = null,
    val isLockedOut: Boolean = false,
    val activeSessionCount: Int = 0,
)

/** A paired companion phone/laptop session. Secrets are never part of this snapshot. */
data class RemoteSession(
    val sessionId: String,
    val deviceId: String,
    val deviceName: String,
    val peerIp: String,
    val permission: RemoteDevicePermission,
    val issuedAtMs: Long,
    val expiresAtMs: Long,
    val lastSeenAtMs: Long,
) {
    fun isExpired(nowMs: Long): Boolean = nowMs >= expiresAtMs

    fun hasFullControl(): Boolean = permission == RemoteDevicePermission.FULL_CONTROL

    fun remainingMs(nowMs: Long): Long = (expiresAtMs - nowMs).coerceAtLeast(0L)
}

typealias RemoteDevice = RemoteSession

enum class PairingFailureReason {
    INVALID_PIN,
    PIN_EXPIRED,
    PIN_NOT_ACTIVE,
    LOCKED_OUT,
    NON_LAN_PEER,
    MAX_DEVICES_REACHED,
    INVALID_REQUEST,
}

sealed interface PairingOutcome {
    data class Success(
        val session: RemoteSession,
        val sessionToken: String,
    ) : PairingOutcome {
        /** The random 256-bit session token doubles as the HMAC-SHA256 signing key. */
        val signingKey: String get() = sessionToken
        val sessionId: String get() = session.sessionId
    }

    data class Failure(
        val reason: PairingFailureReason,
        val message: String,
    ) : PairingOutcome
}

/** Reasons a signed request or remote control message is rejected. */
enum class RemoteRejectionReason {
    NON_LAN_PEER,
    UNKNOWN_SESSION,
    SESSION_EXPIRED,
    SESSION_REVOKED,
    TIMESTAMP_OUT_OF_WINDOW,
    REPLAY_NONCE,
    INVALID_SIGNATURE,
    INVALID_REQUEST,
    PERMISSION_DENIED,
    RATE_LIMITED,
    INVALID_MESSAGE,
    INVALID_COMMAND,
    INVALID_URL,
}

enum class RemoteSessionState {
    ACTIVE,
    EXPIRED,
    REVOKED,
    UNKNOWN,
}

/** A transport-level request signed with a session's HMAC-SHA256 key. */
data class RemoteSignedRequest(
    val sessionId: String,
    val method: String,
    val path: String,
    val payload: String,
    val timestampMs: Long,
    val nonce: String,
    val signature: String,
)

sealed interface RemoteRequestVerification {
    data class Accepted(val session: RemoteSession) : RemoteRequestVerification

    data class Rejected(
        val reason: RemoteRejectionReason,
        val message: String,
    ) : RemoteRequestVerification
}

/**
 * HMAC-SHA256 request signing helper.
 *
 * Canonical string (newline separated):
 * ```
 * METHOD\n/path\ntimestampMs\nnonce\npayload
 * ```
 * The HMAC key is the 32-byte session token returned once by
 * [RemotePairingManager.pair]. Signatures are lowercase hex (64 chars).
 */
object RemoteRequestSigner {
    const val ALGORITHM: String = "HmacSHA256"
    const val SIGNATURE_HEX_LENGTH: Int = 64

    private val HEX = "0123456789abcdef".toCharArray()

    fun canonicalString(
        method: String,
        path: String,
        timestampMs: Long,
        nonce: String,
        payload: String,
    ): String = buildString {
        append(method.trim().uppercase())
        append('\n')
        append(path)
        append('\n')
        append(timestampMs)
        append('\n')
        append(nonce)
        append('\n')
        append(payload)
    }

    /** Signs the canonical request fields using the Base64URL session token as the HMAC key. */
    fun sign(
        sessionToken: String,
        method: String,
        path: String,
        payload: String,
        timestampMs: Long,
        nonce: String,
    ): String = signWithKey(requireTokenBytes(sessionToken), method, path, payload, timestampMs, nonce)

    fun signWithKey(
        keyBytes: ByteArray,
        method: String,
        path: String,
        payload: String,
        timestampMs: Long,
        nonce: String,
    ): String {
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(SecretKeySpec(keyBytes, ALGORITHM))
        val digest = mac.doFinal(
            canonicalString(method, path, timestampMs, nonce, payload).toByteArray(Charsets.UTF_8),
        )
        return toHex(digest)
    }

    fun verify(
        sessionToken: String,
        method: String,
        path: String,
        payload: String,
        timestampMs: Long,
        nonce: String,
        signature: String,
    ): Boolean {
        val keyBytes = runCatching { requireTokenBytes(sessionToken) }.getOrNull() ?: return false
        return verifyWithKey(keyBytes, method, path, payload, timestampMs, nonce, signature)
    }

    fun verifyWithKey(
        keyBytes: ByteArray,
        method: String,
        path: String,
        payload: String,
        timestampMs: Long,
        nonce: String,
        signature: String,
    ): Boolean {
        val provided = fromHex(signature.trim()) ?: return false
        if (provided.size != 32 || signature.trim().length != SIGNATURE_HEX_LENGTH) return false
        val expected = fromHex(signWithKey(keyBytes, method, path, payload, timestampMs, nonce))
            ?: return false
        return MessageDigest.isEqual(expected, provided)
    }

    /** True when [signature] is constant-time equal to [expected] (hex strings). */
    fun constantTimeEquals(expected: String, actual: String): Boolean =
        MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            actual.toByteArray(Charsets.UTF_8),
        )

    fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        var index = 0
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            out[index++] = HEX[value ushr 4]
            out[index++] = HEX[value and 0x0F]
        }
        return String(out)
    }

    fun fromHex(hex: String): ByteArray? {
        if (hex.isEmpty() || hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun encodeToken(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun requireTokenBytes(token: String): ByteArray {
        val trimmed = token.trim()
        require(trimmed.isNotEmpty()) { "Session token must not be empty" }
        val decoded = try {
            Base64.getUrlDecoder().decode(trimmed)
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException("Session token is not valid Base64URL", error)
        }
        require(decoded.size == RemotePairingManager.SESSION_TOKEN_BYTES) {
            "Session token must decode to ${RemotePairingManager.SESSION_TOKEN_BYTES} bytes"
        }
        return decoded
    }
}

/**
 * 6-digit PIN pairing and HMAC-SHA256 session manager for the companion remote.
 *
 * Security properties:
 * - Pins are 6 digits, single-use and expire after [PIN_TTL_MS] (90s).
 * - Five consecutive wrong PINs trigger a lockout ([LOCKOUT_DURATION_MS]).
 * - Only LAN peer IPs are accepted (RFC1918 private subnets + 127.0.0.1).
 * - Each successful pairing yields a random 256-bit session token.
 * - Requests are HMAC-SHA256 signed over method/path/timestamp/nonce/payload,
 *   must fall within [SIGNATURE_VALIDITY_MS], and carry a one-time nonce.
 * - Up to [MAX_PAIRED_DEVICES] companion devices can be paired at once.
 */
class RemotePairingManager(
    private val now: () -> Long = { System.currentTimeMillis() },
    private val random: SecureRandom = SecureRandom(),
    private val pinTtlMs: Long = PIN_TTL_MS,
    private val lockoutDurationMs: Long = LOCKOUT_DURATION_MS,
    private val maxFailedAttempts: Int = MAX_FAILED_ATTEMPTS,
    val maxSessions: Int = MAX_PAIRED_DEVICES,
    private val sessionTtlMs: Long = DEFAULT_SESSION_TTL_MS,
    private val signatureValidityMs: Long = SIGNATURE_VALIDITY_MS,
    private val nonceRetentionMs: Long = NONCE_RETENTION_MS,
) {
    init {
        require(pinTtlMs > 0L) { "pinTtlMs must be positive" }
        require(lockoutDurationMs > 0L) { "lockoutDurationMs must be positive" }
        require(maxFailedAttempts > 0) { "maxFailedAttempts must be positive" }
        require(maxSessions > 0) { "maxSessions must be positive" }
        require(sessionTtlMs > 0L) { "sessionTtlMs must be positive" }
        require(signatureValidityMs > 0L) { "signatureValidityMs must be positive" }
        require(nonceRetentionMs >= signatureValidityMs) {
            "nonceRetentionMs must be >= signatureValidityMs"
        }
    }

    private class SessionRecord(
        var session: RemoteSession,
        val tokenBytes: ByteArray,
        val nonces: MutableMap<String, Long> = HashMap(),
    )

    private val lock = Any()
    private var activePin: PairingPin? = null
    private var failedAttempts: Int = 0
    private var lockedUntilMs: Long = 0L
    private val sessions = LinkedHashMap<String, SessionRecord>()
    private val revokedSessions = LinkedHashMap<String, Long>()
    private val expiredSessions = LinkedHashMap<String, Long>()

    /** Generates a fresh 6-digit PIN, replacing any previous PIN and clearing lockout state. */
    fun generatePin(nowMs: Long = now()): PairingPin = synchronized(lock) {
        failedAttempts = 0
        lockedUntilMs = 0L
        val digits = random.nextInt(1_000_000).toString().padStart(PIN_LENGTH, '0')
        val pin = PairingPin(
            pin = digits,
            issuedAtMs = nowMs,
            expiresAtMs = nowMs + pinTtlMs,
        )
        activePin = pin
        pin
    }

    /** Returns the current unexpired PIN, or null when none is active or it has expired. */
    fun currentPin(nowMs: Long = now()): PairingPin? = synchronized(lock) {
        activePin?.takeUnless { it.isExpired(nowMs) }
    }

    fun cancelPin() {
        synchronized(lock) {
            activePin = null
        }
    }

    /**
     * Exchanges a valid 6-digit PIN for a random 256-bit session token.
     * Invalid PIN attempts increment the failure counter; the fifth triggers lockout.
     */
    fun pair(
        peerIp: String?,
        pin: String?,
        deviceId: String,
        deviceName: String,
        permission: RemoteDevicePermission = RemoteDevicePermission.INPUT_ONLY,
    ): PairingOutcome = synchronized(lock) {
        val t = now()
        if (!LanPeerGuard.isLanAddress(peerIp)) {
            return@synchronized PairingOutcome.Failure(
                PairingFailureReason.NON_LAN_PEER,
                "Peer address is not on the local LAN: $peerIp",
            )
        }
        val cleanIp = LanPeerGuard.requireLanAddress(peerIp)
        val cleanDeviceId = deviceId.trim()
        val cleanDeviceName = deviceName.trim()
        if (cleanDeviceId.isEmpty() || cleanDeviceId.length > 128) {
            return@synchronized PairingOutcome.Failure(
                PairingFailureReason.INVALID_REQUEST,
                "deviceId must be 1..128 characters",
            )
        }
        if (cleanDeviceName.isEmpty() || cleanDeviceName.length > 128) {
            return@synchronized PairingOutcome.Failure(
                PairingFailureReason.INVALID_REQUEST,
                "deviceName must be 1..128 characters",
            )
        }

        if (lockedUntilMs > 0L) {
            if (t < lockedUntilMs) {
                return@synchronized PairingOutcome.Failure(
                    PairingFailureReason.LOCKED_OUT,
                    "Pairing locked out for ${lockedUntilMs - t}ms after $maxFailedAttempts failed attempts",
                )
            }
            lockedUntilMs = 0L
            failedAttempts = 0
        }

        val pending = activePin ?: return@synchronized PairingOutcome.Failure(
            PairingFailureReason.PIN_NOT_ACTIVE,
            "No pairing PIN is active",
        )
        if (pending.isExpired(t)) {
            return@synchronized PairingOutcome.Failure(
                PairingFailureReason.PIN_EXPIRED,
                "Pairing PIN has expired",
            )
        }

        val provided = pin?.trim().orEmpty()
        val matches = provided.length == pending.pin.length &&
            MessageDigest.isEqual(
                pending.pin.toByteArray(Charsets.UTF_8),
                provided.toByteArray(Charsets.UTF_8),
            )
        if (!matches) {
            failedAttempts++
            if (failedAttempts >= maxFailedAttempts) {
                lockedUntilMs = t + lockoutDurationMs
                return@synchronized PairingOutcome.Failure(
                    PairingFailureReason.LOCKED_OUT,
                    "Too many failed PIN attempts; locked out for ${lockoutDurationMs}ms",
                )
            }
            return@synchronized PairingOutcome.Failure(
                PairingFailureReason.INVALID_PIN,
                "Incorrect pairing PIN (${failedAttempts}/$maxFailedAttempts attempts)",
            )
        }

        // Correct PIN: prune expired sessions before enforcing capacity.
        pruneExpiredLocked(t)
        val sameDevice = sessions.values.filter { it.session.deviceId == cleanDeviceId }
        val otherDevices = sessions.values.count { it.session.deviceId != cleanDeviceId }
        if (sameDevice.isEmpty() && otherDevices >= maxSessions) {
            return@synchronized PairingOutcome.Failure(
                PairingFailureReason.MAX_DEVICES_REACHED,
                "At most $maxSessions companion devices can be paired at once",
            )
        }
        // Re-pairing an existing device replaces (revokes) its old session(s).
        sameDevice.forEach { record ->
            sessions.remove(record.session.sessionId)
            rememberRevokedLocked(record.session.sessionId, t)
        }

        val tokenBytes = ByteArray(SESSION_TOKEN_BYTES).also(random::nextBytes)
        val token = RemoteRequestSigner.encodeToken(tokenBytes)
        val sessionId = newSessionIdLocked()
        val session = RemoteSession(
            sessionId = sessionId,
            deviceId = cleanDeviceId,
            deviceName = cleanDeviceName,
            peerIp = cleanIp,
            permission = permission,
            issuedAtMs = t,
            expiresAtMs = t + sessionTtlMs,
            lastSeenAtMs = t,
        )
        sessions[sessionId] = SessionRecord(session, tokenBytes)
        activePin = null
        failedAttempts = 0
        lockedUntilMs = 0L
        PairingOutcome.Success(session = session, sessionToken = token)
    }

    /** Verifies an HMAC-signed request, enforcing LAN source, clock window and replay nonces. */
    fun verifyRequest(
        request: RemoteSignedRequest,
        peerIp: String?,
        nowMs: Long = now(),
    ): RemoteRequestVerification = synchronized(lock) {
        if (!LanPeerGuard.isLanAddress(peerIp)) {
            return@synchronized RemoteRequestVerification.Rejected(
                RemoteRejectionReason.NON_LAN_PEER,
                "Peer address is not on the local LAN: $peerIp",
            )
        }
        if (request.sessionId.isBlank() ||
            request.method.isBlank() ||
            request.path.isBlank() ||
            request.nonce.isBlank() ||
            request.nonce.length > MAX_NONCE_LENGTH ||
            request.signature.isBlank()
        ) {
            return@synchronized RemoteRequestVerification.Rejected(
                RemoteRejectionReason.INVALID_REQUEST,
                "Signed request is missing required fields or has an invalid nonce",
            )
        }
        if (request.timestampMs <= 0L || abs(nowMs - request.timestampMs) > signatureValidityMs) {
            return@synchronized RemoteRequestVerification.Rejected(
                RemoteRejectionReason.TIMESTAMP_OUT_OF_WINDOW,
                "Request timestamp is outside the allowed ${signatureValidityMs}ms window",
            )
        }
        val record = sessions[request.sessionId]
        if (record == null) {
            if (revokedSessions.containsKey(request.sessionId)) {
                return@synchronized RemoteRequestVerification.Rejected(
                    RemoteRejectionReason.SESSION_REVOKED,
                    "Session has been revoked",
                )
            }
            if (expiredSessions.containsKey(request.sessionId)) {
                return@synchronized RemoteRequestVerification.Rejected(
                    RemoteRejectionReason.SESSION_EXPIRED,
                    "Session has expired",
                )
            }
            return@synchronized RemoteRequestVerification.Rejected(
                RemoteRejectionReason.UNKNOWN_SESSION,
                "Unknown session",
            )
        }
        if (record.session.isExpired(nowMs)) {
            return@synchronized RemoteRequestVerification.Rejected(
                RemoteRejectionReason.SESSION_EXPIRED,
                "Session has expired",
            )
        }
        val signatureValid = RemoteRequestSigner.verifyWithKey(
            keyBytes = record.tokenBytes,
            method = request.method,
            path = request.path,
            payload = request.payload,
            timestampMs = request.timestampMs,
            nonce = request.nonce,
            signature = request.signature,
        )
        if (!signatureValid) {
            return@synchronized RemoteRequestVerification.Rejected(
                RemoteRejectionReason.INVALID_SIGNATURE,
                "HMAC-SHA256 signature verification failed",
            )
        }
        val cutoff = nowMs - nonceRetentionMs
        val iterator = record.nonces.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value <= cutoff) iterator.remove()
        }
        if (record.nonces.containsKey(request.nonce)) {
            return@synchronized RemoteRequestVerification.Rejected(
                RemoteRejectionReason.REPLAY_NONCE,
                "Nonce has already been used for this session",
            )
        }
        record.nonces[request.nonce] = nowMs
        val updated = record.session.copy(lastSeenAtMs = nowMs)
        record.session = updated
        RemoteRequestVerification.Accepted(updated)
    }

    fun session(sessionId: String, nowMs: Long = now()): RemoteSession? = synchronized(lock) {
        val record = sessions[sessionId] ?: return@synchronized null
        if (record.session.isExpired(nowMs)) return@synchronized null
        record.session
    }

    fun sessionStatus(sessionId: String, nowMs: Long = now()): RemoteSessionState = synchronized(lock) {
        val record = sessions[sessionId]
        when {
            record == null -> when {
                revokedSessions.containsKey(sessionId) -> RemoteSessionState.REVOKED
                expiredSessions.containsKey(sessionId) -> RemoteSessionState.EXPIRED
                else -> RemoteSessionState.UNKNOWN
            }
            record.session.isExpired(nowMs) -> RemoteSessionState.EXPIRED
            else -> RemoteSessionState.ACTIVE
        }
    }

    fun sessions(nowMs: Long = now()): List<RemoteSession> = synchronized(lock) {
        sessions.values
            .map { it.session }
            .filter { !it.isExpired(nowMs) }
            .sortedWith(compareBy({ it.issuedAtMs }, { it.sessionId }))
    }

    fun touchSession(sessionId: String, nowMs: Long = now()): RemoteSession? = synchronized(lock) {
        val record = sessions[sessionId] ?: return@synchronized null
        if (record.session.isExpired(nowMs)) return@synchronized null
        val updated = record.session.copy(lastSeenAtMs = maxOf(record.session.lastSeenAtMs, nowMs))
        record.session = updated
        updated
    }

    fun updateSessionPermission(
        sessionId: String,
        permission: RemoteDevicePermission,
        nowMs: Long = now(),
    ): RemoteSession? = synchronized(lock) {
        val record = sessions[sessionId] ?: return@synchronized null
        if (record.session.isExpired(nowMs)) return@synchronized null
        val updated = record.session.copy(permission = permission)
        record.session = updated
        updated
    }

    /** Revokes one session immediately; subsequent signed requests fail with SESSION_REVOKED. */
    fun revokeSession(sessionId: String, nowMs: Long = now()): Boolean = synchronized(lock) {
        val removed = sessions.remove(sessionId) ?: return@synchronized false
        rememberRevokedLocked(removed.session.sessionId, nowMs)
        true
    }

    /** Revokes every active session belonging to [deviceId]; returns the number revoked. */
    fun revokeDevice(deviceId: String, nowMs: Long = now()): Int = synchronized(lock) {
        pruneExpiredLocked(nowMs)
        val matches = sessions.values.filter { it.session.deviceId == deviceId }.map { it.session.sessionId }
        matches.forEach { id ->
            sessions.remove(id)
            rememberRevokedLocked(id, nowMs)
        }
        matches.size
    }

    fun revokeAll(nowMs: Long = now()): Int = synchronized(lock) {
        val ids = sessions.keys.toList()
        ids.forEach { id ->
            sessions.remove(id)
            rememberRevokedLocked(id, nowMs)
        }
        ids.size
    }

    /** Removes expired session records so they free companion slots. Returns number pruned. */
    fun pruneExpired(nowMs: Long = now()): Int = synchronized(lock) {
        pruneExpiredLocked(nowMs)
    }

    fun pairingSnapshot(nowMs: Long = now()): PairingSnapshot = synchronized(lock) {
        val locked = lockedUntilMs > nowMs
        PairingSnapshot(
            activePin = activePin?.takeUnless { it.isExpired(nowMs) },
            failedAttempts = failedAttempts,
            maxFailedAttempts = maxFailedAttempts,
            lockedOutUntilMs = lockedUntilMs.takeIf { locked },
            isLockedOut = locked,
            activeSessionCount = sessions.values.count { !it.session.isExpired(nowMs) },
        )
    }

    fun isLockedOut(nowMs: Long = now()): Boolean = synchronized(lock) { nowMs < lockedUntilMs }

    private fun pruneExpiredLocked(nowMs: Long): Int {
        val expired = sessions.values
            .filter { it.session.isExpired(nowMs) }
            .map { it.session.sessionId }
        expired.forEach { id ->
            sessions.remove(id)
            expiredSessions[id] = nowMs
        }
        while (expiredSessions.size > MAX_REVOKED_HISTORY) {
            expiredSessions.remove(expiredSessions.keys.first())
        }
        return expired.size
    }

    private fun rememberRevokedLocked(sessionId: String, revokedAtMs: Long) {
        expiredSessions.remove(sessionId)
        revokedSessions[sessionId] = revokedAtMs
        while (revokedSessions.size > MAX_REVOKED_HISTORY) {
            val oldest = revokedSessions.keys.first()
            revokedSessions.remove(oldest)
        }
    }

    private fun newSessionIdLocked(): String {
        while (true) {
            val bytes = ByteArray(SESSION_ID_BYTES).also(random::nextBytes)
            val id = "sess-" + RemoteRequestSigner.toHex(bytes)
            if (!sessions.containsKey(id) && !revokedSessions.containsKey(id)) return id
        }
    }

    companion object {
        const val PIN_LENGTH: Int = 6
        const val PIN_TTL_MS: Long = 90_000L
        const val MAX_FAILED_ATTEMPTS: Int = 5
        const val LOCKOUT_DURATION_MS: Long = 60_000L
        const val MAX_PAIRED_DEVICES: Int = 3
        const val SESSION_TOKEN_BYTES: Int = 32
        const val SESSION_TOKEN_BITS: Int = 256
        const val DEFAULT_SESSION_TTL_MS: Long = 24L * 60L * 60L * 1000L
        const val SIGNATURE_VALIDITY_MS: Long = 30_000L
        const val NONCE_RETENTION_MS: Long = 120_000L
        const val MAX_NONCE_LENGTH: Int = 128

        private const val SESSION_ID_BYTES: Int = 16
        private const val MAX_REVOKED_HISTORY: Int = 256

        fun isLanPeer(address: String?): Boolean = LanPeerGuard.isLanAddress(address)
    }
}

/**
 * Sealed protocol for remote control messages sent by companion phones/laptops.
 * Wire encoding lives in [RemoteControlMessageCodec].
 */
sealed interface RemoteControlMessage {
    /** Relative pointer/trackpad motion plus optional scroll and tap metadata. */
    data class TrackpadDelta(
        val dx: Float,
        val dy: Float,
        val scrollDx: Float = 0f,
        val scrollDy: Float = 0f,
        val fingers: Int = 1,
        val tapKind: RemoteTapKind = RemoteTapKind.NONE,
    ) : RemoteControlMessage

    /** Physical keyboard text and/or Android key code with modifier flags. */
    data class KeyboardText(
        val text: String = "",
        val keyCode: Int = 0,
        val modifiers: Set<RemoteKeyModifier> = emptySet(),
    ) : RemoteControlMessage {
        /** Android-compatible KeyEvent meta-state bitmask. */
        val modifierBits: Int
            get() = modifiers.fold(0) { acc, modifier -> acc or modifier.metaBit }
    }

    /** An Aura protocol command envelope validated via [AuraProtocolCodec]. */
    data class ExecuteAuraCommand(
        val commandJson: String,
    ) : RemoteControlMessage {
        fun parseCommandOrNull(): AuraCommand? = AuraProtocolCodec.decodeOrNull(commandJson)

        fun requireCommand(): AuraCommand = AuraProtocolCodec.decode(commandJson)
    }

    /** Sends a web link from the companion device to the Aura browser surface. */
    data class BeamUrl(
        val url: String,
        val title: String = "",
    ) : RemoteControlMessage

    /** Playback/media key action matching the shared protocol vocabulary. */
    data class MediaKey(
        val action: MediaAction,
    ) : RemoteControlMessage {
        constructor(action: String) : this(
            MediaAction.fromWire(action)
                ?: throw IllegalArgumentException("Unknown media action: $action"),
        )
    }

    /** Keep-alive with a client-side monotonic sequence number. */
    data class Heartbeat(
        val clientSeq: Long,
        val sentAtMs: Long,
    ) : RemoteControlMessage

    companion object {
        fun encode(message: RemoteControlMessage): String = RemoteControlMessageCodec.encode(message)

        fun decode(json: String): RemoteControlMessage = RemoteControlMessageCodec.decode(json)

        fun decodeOrNull(json: String): RemoteControlMessage? = RemoteControlMessageCodec.decodeOrNull(json)
    }
}

/** Semantic validation shared by the wire codec and server logic. */
object RemoteMessageValidator {
    const val MAX_TEXT_LENGTH: Int = 4096
    const val MAX_KEY_CODE: Int = 0xFFFF
    const val MAX_FINGERS: Int = 5
    const val MAX_DELTA: Float = 100_000f
    const val MAX_COMMAND_JSON_LENGTH: Int = 16_384
    const val MAX_URL_LENGTH: Int = 2048
    const val MAX_TITLE_LENGTH: Int = 512

    /** Returns a human-readable error, or null when [message] is valid. */
    fun errorFor(message: RemoteControlMessage): String? = when (message) {
        is RemoteControlMessage.TrackpadDelta -> validateTrackpad(message)
        is RemoteControlMessage.KeyboardText -> validateKeyboard(message)
        is RemoteControlMessage.ExecuteAuraCommand -> validateAuraCommand(message)
        is RemoteControlMessage.BeamUrl -> validateBeamUrl(message)
        is RemoteControlMessage.MediaKey -> null
        is RemoteControlMessage.Heartbeat -> when {
            message.clientSeq < 0L -> "clientSeq must be >= 0"
            message.sentAtMs < 0L -> "sentAtMs must be >= 0"
            else -> null
        }
    }

    fun validate(message: RemoteControlMessage): RemoteControlMessage {
        val error = errorFor(message)
        require(error == null) { error ?: "Invalid remote control message" }
        return message
    }

    private fun validateTrackpad(message: RemoteControlMessage.TrackpadDelta): String? = when {
        !message.dx.isFinite() || !message.dy.isFinite() -> "Trackpad deltas must be finite"
        !message.scrollDx.isFinite() || !message.scrollDy.isFinite() -> "Scroll deltas must be finite"
        abs(message.dx) > MAX_DELTA || abs(message.dy) > MAX_DELTA -> "Trackpad delta out of range"
        abs(message.scrollDx) > MAX_DELTA || abs(message.scrollDy) > MAX_DELTA -> "Scroll delta out of range"
        message.fingers !in 1..MAX_FINGERS -> "fingers must be in 1..$MAX_FINGERS"
        else -> null
    }

    private fun validateKeyboard(message: RemoteControlMessage.KeyboardText): String? = when {
        message.text.length > MAX_TEXT_LENGTH -> "Keyboard text exceeds $MAX_TEXT_LENGTH characters"
        message.keyCode !in 0..MAX_KEY_CODE -> "keyCode must be in 0..$MAX_KEY_CODE"
        message.text.isEmpty() && message.keyCode == 0 -> "Keyboard message needs text or a keyCode"
        else -> null
    }

    private fun validateAuraCommand(message: RemoteControlMessage.ExecuteAuraCommand): String? = when {
        message.commandJson.isBlank() -> "commandJson must not be blank"
        message.commandJson.length > MAX_COMMAND_JSON_LENGTH -> "commandJson is too large"
        AuraProtocolCodec.decodeOrNull(message.commandJson) == null ->
            "commandJson is not a valid Aura protocol command"
        else -> null
    }

    private fun validateBeamUrl(message: RemoteControlMessage.BeamUrl): String? = when {
        !isValidBeamUrl(message.url) -> "Beam URL must be a valid http(s) URL"
        message.title.length > MAX_TITLE_LENGTH -> "Title exceeds $MAX_TITLE_LENGTH characters"
        else -> null
    }

    fun isValidBeamUrl(raw: String): Boolean {
        val url = raw.trim()
        if (url.isEmpty() || url.length > MAX_URL_LENGTH) return false
        if (url.any { it.isWhitespace() || it.isISOControl() }) return false
        return try {
            val uri = URI(url)
            val scheme = uri.scheme?.lowercase()
            (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * JSON wire codec for [RemoteControlMessage]. Uses a string `"type"` discriminator:
 * `trackpad`, `keyboard`, `execute_command`, `beam_url`, `media_key`, `heartbeat`.
 */
object RemoteControlMessageCodec {
    private const val TYPE = "type"
    private const val TRACKPAD = "trackpad"
    private const val KEYBOARD = "keyboard"
    private const val EXECUTE_COMMAND = "execute_command"
    private const val BEAM_URL = "beam_url"
    private const val MEDIA_KEY = "media_key"
    private const val HEARTBEAT = "heartbeat"

    fun encode(message: RemoteControlMessage): String {
        RemoteMessageValidator.validate(message)
        val obj: JsonObject = when (message) {
            is RemoteControlMessage.TrackpadDelta -> buildJsonObject {
                put(TYPE, TRACKPAD)
                put("dx", JsonPrimitive(message.dx))
                put("dy", JsonPrimitive(message.dy))
                put("scrollDx", JsonPrimitive(message.scrollDx))
                put("scrollDy", JsonPrimitive(message.scrollDy))
                put("fingers", JsonPrimitive(message.fingers))
                put("tapKind", message.tapKind.wire)
            }
            is RemoteControlMessage.KeyboardText -> buildJsonObject {
                put(TYPE, KEYBOARD)
                put("text", message.text)
                put("keyCode", JsonPrimitive(message.keyCode))
                put(
                    "modifiers",
                    JsonArray(message.modifiers.sortedBy { it.metaBit }.map { JsonPrimitive(it.wire) }),
                )
            }
            is RemoteControlMessage.ExecuteAuraCommand -> buildJsonObject {
                put(TYPE, EXECUTE_COMMAND)
                put("commandJson", message.commandJson)
            }
            is RemoteControlMessage.BeamUrl -> buildJsonObject {
                put(TYPE, BEAM_URL)
                put("url", message.url)
                put("title", message.title)
            }
            is RemoteControlMessage.MediaKey -> buildJsonObject {
                put(TYPE, MEDIA_KEY)
                put("action", message.action.wire)
            }
            is RemoteControlMessage.Heartbeat -> buildJsonObject {
                put(TYPE, HEARTBEAT)
                put("clientSeq", JsonPrimitive(message.clientSeq))
                put("sentAtMs", JsonPrimitive(message.sentAtMs))
            }
        }
        return obj.toString()
    }

    fun decodeOrNull(json: String): RemoteControlMessage? =
        runCatching { decode(json) }.getOrNull()

    fun decode(json: String): RemoteControlMessage {
        val element = try {
            Json.parseToJsonElement(json)
        } catch (error: Exception) {
            throw IllegalArgumentException("Remote control payload is not valid JSON", error)
        }
        val root = element as? JsonObject
            ?: throw IllegalArgumentException("Remote control message must be a JSON object")
        val type = root.requireString(TYPE, allowBlank = false)
        val message: RemoteControlMessage = when (type) {
            TRACKPAD -> decodeTrackpad(root)
            KEYBOARD -> decodeKeyboard(root)
            EXECUTE_COMMAND -> decodeExecuteCommand(root)
            BEAM_URL -> decodeBeamUrl(root)
            MEDIA_KEY -> decodeMediaKey(root)
            HEARTBEAT -> decodeHeartbeat(root)
            else -> throw IllegalArgumentException("Unknown remote control message type: $type")
        }
        return RemoteMessageValidator.validate(message)
    }

    private fun decodeTrackpad(root: JsonObject): RemoteControlMessage.TrackpadDelta {
        val tapRaw = root.optionalString("tapKind")
        val tapKind = if (tapRaw == null) {
            RemoteTapKind.NONE
        } else {
            RemoteTapKind.fromWire(tapRaw)
                ?: throw IllegalArgumentException("Unknown tapKind: $tapRaw")
        }
        return RemoteControlMessage.TrackpadDelta(
            dx = root.requireFloat("dx"),
            dy = root.requireFloat("dy"),
            scrollDx = root.optionalFloat("scrollDx") ?: 0f,
            scrollDy = root.optionalFloat("scrollDy") ?: 0f,
            fingers = root.optionalInt("fingers") ?: 1,
            tapKind = tapKind,
        )
    }

    private fun decodeKeyboard(root: JsonObject): RemoteControlMessage.KeyboardText {
        val modifiers = when (val element = root["modifiers"]) {
            null -> emptySet()
            is JsonArray -> {
                val result = LinkedHashSet<RemoteKeyModifier>()
                for (item in element) {
                    val primitive = item as? JsonPrimitive
                    if (primitive == null || !primitive.isString) {
                        throw IllegalArgumentException("Keyboard modifiers must be strings")
                    }
                    val parsed = RemoteKeyModifier.fromWire(primitive.content)
                        ?: throw IllegalArgumentException("Unknown keyboard modifier: ${primitive.content}")
                    result.add(parsed)
                }
                result
            }
            else -> throw IllegalArgumentException("Keyboard modifiers must be a JSON array")
        }
        return RemoteControlMessage.KeyboardText(
            text = root.optionalString("text") ?: "",
            keyCode = root.optionalInt("keyCode") ?: 0,
            modifiers = modifiers,
        )
    }

    private fun decodeExecuteCommand(root: JsonObject): RemoteControlMessage.ExecuteAuraCommand {
        val commandJson = when {
            root["commandJson"] is JsonPrimitive && (root["commandJson"] as JsonPrimitive).isString ->
                (root["commandJson"] as JsonPrimitive).content
            root["command"] != null -> root["command"].toString()
            else -> throw IllegalArgumentException("Missing string 'commandJson'")
        }
        return RemoteControlMessage.ExecuteAuraCommand(commandJson)
    }

    private fun decodeBeamUrl(root: JsonObject): RemoteControlMessage.BeamUrl =
        RemoteControlMessage.BeamUrl(
            url = root.requireString("url", allowBlank = false),
            title = root.optionalString("title") ?: "",
        )

    private fun decodeMediaKey(root: JsonObject): RemoteControlMessage.MediaKey {
        val raw = root.requireString("action", allowBlank = false)
        val action = MediaAction.fromWire(raw)
            ?: throw IllegalArgumentException("Unknown media action: $raw")
        return RemoteControlMessage.MediaKey(action)
    }

    private fun decodeHeartbeat(root: JsonObject): RemoteControlMessage.Heartbeat =
        RemoteControlMessage.Heartbeat(
            clientSeq = root.requireLong("clientSeq"),
            sentAtMs = root.requireLong("sentAtMs"),
        )

    private fun JsonObject.primitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

    private fun JsonObject.requireString(key: String, allowBlank: Boolean): String {
        val primitive = primitive(key)
        if (primitive == null || !primitive.isString) {
            throw IllegalArgumentException("Missing string '$key'")
        }
        val value = primitive.content
        if (!allowBlank && value.isBlank()) {
            throw IllegalArgumentException("String '$key' must not be blank")
        }
        return value
    }

    private fun JsonObject.optionalString(key: String): String? {
        if (!containsKey(key)) return null
        val primitive = primitive(key)
            ?: throw IllegalArgumentException("Field '$key' must be a string")
        if (!primitive.isString) throw IllegalArgumentException("Field '$key' must be a string")
        return primitive.content
    }

    private fun JsonObject.requireFloat(key: String): Float {
        val primitive = primitive(key)
        if (primitive == null || primitive.isString) {
            throw IllegalArgumentException("Missing number '$key'")
        }
        return primitive.floatOrNull
            ?: throw IllegalArgumentException("Field '$key' must be a number")
    }

    private fun JsonObject.optionalFloat(key: String): Float? {
        if (!containsKey(key)) return null
        val primitive = primitive(key)
        if (primitive == null || primitive.isString) {
            throw IllegalArgumentException("Field '$key' must be a number")
        }
        return primitive.floatOrNull
            ?: throw IllegalArgumentException("Field '$key' must be a number")
    }

    private fun JsonObject.optionalInt(key: String): Int? {
        if (!containsKey(key)) return null
        val primitive = primitive(key)
        if (primitive == null || primitive.isString) {
            throw IllegalArgumentException("Field '$key' must be an integer")
        }
        return primitive.intOrNull
            ?: throw IllegalArgumentException("Field '$key' must be an integer")
    }

    private fun JsonObject.requireLong(key: String): Long {
        val primitive = primitive(key)
        if (primitive == null || primitive.isString) {
            throw IllegalArgumentException("Missing integer '$key'")
        }
        return primitive.longOrNull
            ?: throw IllegalArgumentException("Field '$key' must be an integer")
    }
}

/** Events recorded in the server's bounded history for UI / telemetry. */
sealed interface LanRemoteEvent {
    val timestampMs: Long
    val sessionId: String?
    val deviceId: String?

    data class DevicePaired(
        override val sessionId: String,
        override val deviceId: String,
        val deviceName: String,
        val peerIp: String,
        val permission: RemoteDevicePermission,
        override val timestampMs: Long,
    ) : LanRemoteEvent

    data class DeviceRevoked(
        override val sessionId: String,
        override val deviceId: String,
        override val timestampMs: Long,
    ) : LanRemoteEvent

    data class InputReceived(
        override val sessionId: String,
        override val deviceId: String,
        val message: RemoteControlMessage,
        override val timestampMs: Long,
    ) : LanRemoteEvent

    data class AuraCommandDispatched(
        override val sessionId: String,
        override val deviceId: String,
        val command: AuraCommand,
        val commandJson: String,
        override val timestampMs: Long,
    ) : LanRemoteEvent

    data class UrlBeamed(
        override val sessionId: String,
        override val deviceId: String,
        val url: String,
        val title: String,
        override val timestampMs: Long,
    ) : LanRemoteEvent

    data class HeartbeatReceived(
        override val sessionId: String,
        override val deviceId: String,
        val clientSeq: Long,
        val sentAtMs: Long,
        override val timestampMs: Long,
    ) : LanRemoteEvent

    data class MessageRejected(
        override val sessionId: String?,
        override val deviceId: String?,
        val reason: RemoteRejectionReason,
        val detail: String,
        override val timestampMs: Long,
    ) : LanRemoteEvent
}

/** Observable state published by [LanRemoteControlServerLogic]. */
data class LanRemoteState(
    val localDeviceName: String = "XREAL Aura",
    val devices: List<RemoteSession> = emptyList(),
    val maxDevices: Int = RemotePairingManager.MAX_PAIRED_DEVICES,
    val pairingPin: String? = null,
    val pairingExpiresAtMs: Long? = null,
    val pairingLockedOut: Boolean = false,
    val pairingFailedAttempts: Int = 0,
    val processedMessages: Int = 0,
    val rejectedMessages: Int = 0,
    val rateLimitedMessages: Int = 0,
    val commandsDispatched: Int = 0,
    val heartbeatsReceived: Int = 0,
    val lastHeartbeatAtMs: Long? = null,
    val lastMessageAtMs: Long? = null,
    val lastRejectionReason: RemoteRejectionReason? = null,
    val recentEvents: List<LanRemoteEvent> = emptyList(),
) {
    val pairedDeviceCount: Int get() = devices.size
    val hasCapacity: Boolean get() = devices.size < maxDevices
    val pairingActive: Boolean get() = pairingPin != null
    val lastEvent: LanRemoteEvent? get() = recentEvents.lastOrNull()
}

sealed interface RemoteDispatchResult {
    data class Accepted(
        val session: RemoteSession,
        val message: RemoteControlMessage,
        val auraCommand: AuraCommand? = null,
        val timestampMs: Long,
    ) : RemoteDispatchResult

    data class Rejected(
        val reason: RemoteRejectionReason,
        val detail: String,
        val sessionId: String? = null,
        val deviceId: String? = null,
    ) : RemoteDispatchResult
}

/**
 * Multi-client companion remote server logic for XREAL Aura.
 *
 * Supports up to three paired devices with independent permissions, per-session
 * rate limiting, instant revoke/kick, signed-request replay protection (via
 * [RemotePairingManager]) and Aura command validation/dispatch through
 * [AuraProtocolCodec]. State is exposed as [StateFlow].
 */
class LanRemoteControlServerLogic(
    val localDeviceName: String = "XREAL Aura",
    private val now: () -> Long = { System.currentTimeMillis() },
    val pairingManager: RemotePairingManager = RemotePairingManager(now = now),
    private val maxMessagesPerWindow: Int = DEFAULT_MAX_MESSAGES_PER_WINDOW,
    private val rateLimitWindowMs: Long = DEFAULT_RATE_LIMIT_WINDOW_MS,
    private val onAuraCommand: ((AuraCommand, RemoteSession) -> Unit)? = null,
    private val onBeamUrl: ((String, String, RemoteSession) -> Unit)? = null,
    private val onInput: ((RemoteControlMessage, RemoteSession) -> Unit)? = null,
) {
    init {
        require(maxMessagesPerWindow > 0) { "maxMessagesPerWindow must be positive" }
        require(rateLimitWindowMs > 0L) { "rateLimitWindowMs must be positive" }
    }

    private val lock = Any()
    private val rateBuckets = HashMap<String, ArrayDeque<Long>>()
    private val recentEvents = ArrayDeque<LanRemoteEvent>()

    private var processedMessages: Int = 0
    private var rejectedMessages: Int = 0
    private var rateLimitedMessages: Int = 0
    private var commandsDispatched: Int = 0
    private var heartbeatsReceived: Int = 0
    private var lastHeartbeatAtMs: Long? = null
    private var lastMessageAtMs: Long? = null
    private var lastRejectionReason: RemoteRejectionReason? = null

    private val _state = MutableStateFlow(buildStateLocked(now()))
    val state: StateFlow<LanRemoteState> = _state.asStateFlow()

    val maxDevices: Int get() = pairingManager.maxSessions

    /** Generates and publishes a fresh 90-second 6-digit pairing PIN. */
    fun startPairing(): PairingPin = synchronized(lock) {
        val pin = pairingManager.generatePin()
        emitStateLocked(now())
        pin
    }

    fun cancelPairing() {
        synchronized(lock) {
            pairingManager.cancelPin()
            emitStateLocked(now())
        }
    }

    /** Attempts to pair a companion device using the active PIN. */
    fun pairDevice(
        peerIp: String?,
        pin: String?,
        deviceId: String,
        deviceName: String,
        permission: RemoteDevicePermission = RemoteDevicePermission.INPUT_ONLY,
    ): PairingOutcome = synchronized(lock) {
        val outcome = pairingManager.pair(peerIp, pin, deviceId, deviceName, permission)
        val t = now()
        if (outcome is PairingOutcome.Success) {
            appendEventLocked(
                LanRemoteEvent.DevicePaired(
                    sessionId = outcome.session.sessionId,
                    deviceId = outcome.session.deviceId,
                    deviceName = outcome.session.deviceName,
                    peerIp = outcome.session.peerIp,
                    permission = outcome.session.permission,
                    timestampMs = t,
                ),
            )
        }
        emitStateLocked(t)
        outcome
    }

    /** Alias for [pairDevice] for callers that mirror [RemotePairingManager.pair]. */
    fun pair(
        peerIp: String?,
        pin: String?,
        deviceId: String,
        deviceName: String,
        permission: RemoteDevicePermission = RemoteDevicePermission.INPUT_ONLY,
    ): PairingOutcome = pairDevice(peerIp, pin, deviceId, deviceName, permission)

    /** Handles a decoded message from an already-paired session. */
    fun handleMessage(
        sessionId: String,
        peerIp: String?,
        message: RemoteControlMessage,
    ): RemoteDispatchResult = synchronized(lock) {
        handleMessageLocked(now(), sessionId, peerIp, message)
    }

    /** Decodes and handles a raw JSON message from a session. */
    fun handleEncodedMessage(
        sessionId: String,
        peerIp: String?,
        json: String,
    ): RemoteDispatchResult {
        val message = RemoteControlMessageCodec.decodeOrNull(json)
        if (message == null) {
            return synchronized(lock) {
                val t = now()
                val deviceId = pairingManager.session(sessionId, t)?.deviceId
                rejectLocked(
                    t,
                    sessionId,
                    deviceId,
                    RemoteRejectionReason.INVALID_MESSAGE,
                    "Payload is not a valid remote control message",
                )
            }
        }
        return handleMessage(sessionId, peerIp, message)
    }

    /**
     * Full transport pipeline: verifies the HMAC-SHA256 signature / timestamp /
     * replay nonce and LAN peer, decodes the JSON payload, then dispatches.
     */
    fun handleSignedRequest(
        request: RemoteSignedRequest,
        peerIp: String?,
    ): RemoteDispatchResult {
        val verification = pairingManager.verifyRequest(request, peerIp)
        if (verification is RemoteRequestVerification.Rejected) {
            return synchronized(lock) {
                val t = now()
                val session = pairingManager.session(request.sessionId, t)
                rejectLocked(
                    t,
                    request.sessionId.takeIf { it.isNotBlank() },
                    session?.deviceId,
                    verification.reason,
                    verification.message,
                )
            }
        }
        val accepted = verification as RemoteRequestVerification.Accepted
        val message = RemoteControlMessageCodec.decodeOrNull(request.payload)
        if (message == null) {
            return synchronized(lock) {
                rejectLocked(
                    now(),
                    accepted.session.sessionId,
                    accepted.session.deviceId,
                    RemoteRejectionReason.INVALID_MESSAGE,
                    "Signed request payload is not valid remote control JSON",
                )
            }
        }
        return handleMessage(accepted.session.sessionId, peerIp, message)
    }

    /** Instantly revokes every session for [deviceId]. Returns number of sessions kicked. */
    fun revokeDevice(deviceId: String): Int = synchronized(lock) {
        val t = now()
        val revoked = pairingManager.sessions(t).filter { it.deviceId == deviceId }
        val count = pairingManager.revokeDevice(deviceId, t)
        revoked.forEach { session ->
            rateBuckets.remove(session.sessionId)
            appendEventLocked(LanRemoteEvent.DeviceRevoked(session.sessionId, session.deviceId, t))
        }
        emitStateLocked(t)
        count
    }

    fun kickDevice(deviceId: String): Int = revokeDevice(deviceId)

    fun revokeSession(sessionId: String): Boolean = synchronized(lock) {
        val t = now()
        val session = pairingManager.session(sessionId, t)
        val revoked = pairingManager.revokeSession(sessionId, t)
        if (revoked) {
            rateBuckets.remove(sessionId)
            appendEventLocked(
                LanRemoteEvent.DeviceRevoked(sessionId, session?.deviceId ?: "", t),
            )
        }
        emitStateLocked(t)
        revoked
    }

    fun revokeAll(): Int = synchronized(lock) {
        val t = now()
        val active = pairingManager.sessions(t)
        val count = pairingManager.revokeAll(t)
        active.forEach { session ->
            rateBuckets.remove(session.sessionId)
            appendEventLocked(LanRemoteEvent.DeviceRevoked(session.sessionId, session.deviceId, t))
        }
        rateBuckets.clear()
        emitStateLocked(t)
        count
    }

    fun updatePermission(
        sessionId: String,
        permission: RemoteDevicePermission,
    ): RemoteSession? = synchronized(lock) {
        val updated = pairingManager.updateSessionPermission(sessionId, permission)
        emitStateLocked(now())
        updated
    }

    /** Prunes expired sessions and republishes state (e.g. for a 1-second UI ticker). */
    fun refresh(): LanRemoteState = synchronized(lock) {
        val t = now()
        val expired = pairingManager.sessions(t)
        pairingManager.pruneExpired(t)
        expired.forEach { rateBuckets.remove(it.sessionId) }
        emitStateLocked(t)
        _state.value
    }

    private fun handleMessageLocked(
        t: Long,
        sessionId: String,
        peerIp: String?,
        message: RemoteControlMessage,
    ): RemoteDispatchResult {
        if (!LanPeerGuard.isLanAddress(peerIp)) {
            return rejectLocked(
                t,
                sessionId,
                null,
                RemoteRejectionReason.NON_LAN_PEER,
                "Peer address is not on the local LAN: $peerIp",
            )
        }
        val session = pairingManager.session(sessionId, t)
        if (session == null) {
            val reason = when (pairingManager.sessionStatus(sessionId, t)) {
                RemoteSessionState.REVOKED -> RemoteRejectionReason.SESSION_REVOKED
                RemoteSessionState.EXPIRED -> RemoteRejectionReason.SESSION_EXPIRED
                else -> RemoteRejectionReason.UNKNOWN_SESSION
            }
            return rejectLocked(
                t,
                sessionId,
                null,
                reason,
                when (reason) {
                    RemoteRejectionReason.SESSION_REVOKED -> "Session has been revoked"
                    RemoteRejectionReason.SESSION_EXPIRED -> "Session has expired"
                    else -> "Unknown session"
                },
            )
        }

        // Per-session sliding-window rate limit.
        val bucket = rateBuckets.getOrPut(sessionId) { ArrayDeque() }
        val cutoff = t - rateLimitWindowMs
        while (bucket.isNotEmpty() && bucket.first() <= cutoff) {
            bucket.removeFirst()
        }
        if (bucket.size >= maxMessagesPerWindow) {
            return rejectLocked(
                t,
                sessionId,
                session.deviceId,
                RemoteRejectionReason.RATE_LIMITED,
                "Rate limit exceeded ($maxMessagesPerWindow messages per ${rateLimitWindowMs}ms)",
            )
        }
        bucket.addLast(t)

        if (session.permission == RemoteDevicePermission.INPUT_ONLY) {
            val needsFullControl = message is RemoteControlMessage.ExecuteAuraCommand ||
                message is RemoteControlMessage.BeamUrl
            if (needsFullControl) {
                return rejectLocked(
                    t,
                    sessionId,
                    session.deviceId,
                    RemoteRejectionReason.PERMISSION_DENIED,
                    "Device has INPUT_ONLY permission; FULL_CONTROL is required",
                )
            }
        }

        if (message is RemoteControlMessage.ExecuteAuraCommand) {
            val command = AuraProtocolCodec.decodeOrNull(message.commandJson)
            if (command == null) {
                return rejectLocked(
                    t,
                    sessionId,
                    session.deviceId,
                    RemoteRejectionReason.INVALID_COMMAND,
                    "commandJson is not a valid Aura protocol command",
                )
            }
            val validationError = RemoteMessageValidator.errorFor(message)
            if (validationError != null) {
                return rejectLocked(
                    t,
                    sessionId,
                    session.deviceId,
                    RemoteRejectionReason.INVALID_MESSAGE,
                    validationError,
                )
            }
            val updatedSession = pairingManager.touchSession(sessionId, t) ?: session
            processedMessages++
            lastMessageAtMs = t
            lastRejectionReason = null
            commandsDispatched++
            appendEventLocked(
                LanRemoteEvent.AuraCommandDispatched(
                    sessionId = sessionId,
                    deviceId = session.deviceId,
                    command = command,
                    commandJson = message.commandJson,
                    timestampMs = t,
                ),
            )
            emitStateLocked(t)
            runCatching { onAuraCommand?.invoke(command, updatedSession) }
            return RemoteDispatchResult.Accepted(
                session = updatedSession,
                message = message,
                auraCommand = command,
                timestampMs = t,
            )
        }

        if (message is RemoteControlMessage.BeamUrl) {
            if (!RemoteMessageValidator.isValidBeamUrl(message.url)) {
                return rejectLocked(
                    t,
                    sessionId,
                    session.deviceId,
                    RemoteRejectionReason.INVALID_URL,
                    "Beam URL must be a valid http(s) URL",
                )
            }
        }

        val validationError = RemoteMessageValidator.errorFor(message)
        if (validationError != null) {
            return rejectLocked(
                t,
                sessionId,
                session.deviceId,
                RemoteRejectionReason.INVALID_MESSAGE,
                validationError,
            )
        }

        val updatedSession = pairingManager.touchSession(sessionId, t) ?: session
        processedMessages++
        lastMessageAtMs = t
        lastRejectionReason = null

        when (message) {
            is RemoteControlMessage.Heartbeat -> {
                heartbeatsReceived++
                lastHeartbeatAtMs = t
                appendEventLocked(
                    LanRemoteEvent.HeartbeatReceived(
                        sessionId = sessionId,
                        deviceId = session.deviceId,
                        clientSeq = message.clientSeq,
                        sentAtMs = message.sentAtMs,
                        timestampMs = t,
                    ),
                )
                emitStateLocked(t)
            }
            is RemoteControlMessage.BeamUrl -> {
                appendEventLocked(
                    LanRemoteEvent.UrlBeamed(
                        sessionId = sessionId,
                        deviceId = session.deviceId,
                        url = message.url,
                        title = message.title,
                        timestampMs = t,
                    ),
                )
                emitStateLocked(t)
                runCatching { onBeamUrl?.invoke(message.url, message.title, updatedSession) }
            }
            else -> {
                appendEventLocked(
                    LanRemoteEvent.InputReceived(
                        sessionId = sessionId,
                        deviceId = session.deviceId,
                        message = message,
                        timestampMs = t,
                    ),
                )
                emitStateLocked(t)
                runCatching { onInput?.invoke(message, updatedSession) }
            }
        }

        return RemoteDispatchResult.Accepted(
            session = updatedSession,
            message = message,
            auraCommand = null,
            timestampMs = t,
        )
    }

    private fun rejectLocked(
        t: Long,
        sessionId: String?,
        deviceId: String?,
        reason: RemoteRejectionReason,
        detail: String,
    ): RemoteDispatchResult.Rejected {
        rejectedMessages++
        if (reason == RemoteRejectionReason.RATE_LIMITED) rateLimitedMessages++
        lastRejectionReason = reason
        appendEventLocked(
            LanRemoteEvent.MessageRejected(
                sessionId = sessionId,
                deviceId = deviceId,
                reason = reason,
                detail = detail,
                timestampMs = t,
            ),
        )
        emitStateLocked(t)
        return RemoteDispatchResult.Rejected(
            reason = reason,
            detail = detail,
            sessionId = sessionId,
            deviceId = deviceId,
        )
    }

    private fun appendEventLocked(event: LanRemoteEvent) {
        recentEvents.addLast(event)
        while (recentEvents.size > MAX_EVENT_HISTORY) {
            recentEvents.removeFirst()
        }
    }

    private fun emitStateLocked(t: Long) {
        _state.value = buildStateLocked(t)
    }

    private fun buildStateLocked(t: Long): LanRemoteState {
        val snapshot = pairingManager.pairingSnapshot(t)
        val pin = snapshot.activePin?.takeUnless { it.isExpired(t) }
        return LanRemoteState(
            localDeviceName = localDeviceName,
            devices = pairingManager.sessions(t),
            maxDevices = pairingManager.maxSessions,
            pairingPin = pin?.pin,
            pairingExpiresAtMs = pin?.expiresAtMs,
            pairingLockedOut = snapshot.isLockedOut,
            pairingFailedAttempts = snapshot.failedAttempts,
            processedMessages = processedMessages,
            rejectedMessages = rejectedMessages,
            rateLimitedMessages = rateLimitedMessages,
            commandsDispatched = commandsDispatched,
            heartbeatsReceived = heartbeatsReceived,
            lastHeartbeatAtMs = lastHeartbeatAtMs,
            lastMessageAtMs = lastMessageAtMs,
            lastRejectionReason = lastRejectionReason,
            recentEvents = recentEvents.toList(),
        )
    }

    companion object {
        const val DEFAULT_MAX_MESSAGES_PER_WINDOW: Int = 120
        const val DEFAULT_RATE_LIMIT_WINDOW_MS: Long = 1_000L
        const val MAX_EVENT_HISTORY: Int = 50
        const val DEFAULT_MAX_PAIRED_DEVICES: Int = RemotePairingManager.MAX_PAIRED_DEVICES
    }
}
