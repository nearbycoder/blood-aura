package com.bloodaura.core.connectivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** MIME types carried by spatial clipboard snippets across the LAN. */
object ClipboardMimeTypes {
    const val TEXT_PLAIN = "text/plain"
    const val TEXT_URI_LIST = "text/uri-list"
    const val TEXT_CODE = "text/code"

    val ALL: Set<String> = setOf(TEXT_PLAIN, TEXT_URI_LIST, TEXT_CODE)

    fun isSupported(mimeType: String?): Boolean = mimeType != null && mimeType in ALL

    fun requireSupported(mimeType: String): String {
        require(isSupported(mimeType)) { "Unsupported clipboard mime type: $mimeType" }
        return mimeType
    }
}

/** Raised when an encrypted clipboard envelope fails authentication or integrity checks. */
class ClipboardAuthenticationException(
    message: String,
    cause: Throwable? = null,
) : SecurityException(message, cause)

/**
 * Detects secrets, passwords, OTPs and opaque tokens that must receive the
 * short auto-wipe TTL and must never be persisted to disk.
 */
object ClipboardSensitivity {
    /** Sensitive snippets are wiped 30 seconds after capture/receipt. */
    const val SENSITIVE_TTL_MS: Long = 30_000L

    private val KEYWORD_PATTERN = Regex(
        pattern = """(?i)\b(password|passwd|passcode|passphrase|pwd|secret|api[\s_-]?key|access[\s_-]?key|private[\s_-]?key|auth[\s_-]?token|access[\s_-]?token|refresh[\s_-]?token|token|otp|one[\s_-]?time(?:\s+(?:code|password|pin))?|2fa|mfa|verification[\s_-]?code|verify[\s_-]?code|authentication[\s_-]?code|auth[\s_-]?code|recovery[\s_-]?code|bearer|credit[\s_-]?card|cvv|cvc|pin[\s_-]?code|seed[\s_-]?phrase|mnemonic)\b""",
    )

    private val AUTHORIZATION_HEADER = Regex("""(?i)\bauthorization\s*:""")
    private val BEARER_TOKEN = Regex("""(?i)\bbearer\s+\S+""")

    /** Standalone 6-digit codes are treated as one-time passcodes. */
    private val SIX_DIGIT_OTP = Regex("""(?<!\d)\d{6}(?!\d)""")

    /** A keyword followed shortly by a 4–8 digit PIN/OTP, including spaced forms. */
    private val CODE_WITH_DIGITS = Regex(
        """(?i)\b(pin|code|otp|passcode|verification|verify|2fa|mfa|auth)\b[^\n]{0,16}?(?:(?<!\d)\d{4,8}(?!\d)|(?<!\d)\d{3}[\s-]\d{3,4}(?!\d))""",
    )

    private val TOKEN_CANDIDATE = Regex("""[A-Za-z0-9+/=_-]{24,}""")
    private val UUID_PATTERN = Regex(
        """(?i)^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$""",
    )

    /** Returns true when [content] looks like a password, OTP, token or secret. */
    fun isSensitive(content: String): Boolean {
        val text = content.trim()
        if (text.isEmpty()) return false
        if (KEYWORD_PATTERN.containsMatchIn(text)) return true
        if (AUTHORIZATION_HEADER.containsMatchIn(text)) return true
        if (BEARER_TOKEN.containsMatchIn(text)) return true
        if (SIX_DIGIT_OTP.containsMatchIn(text)) return true
        if (CODE_WITH_DIGITS.containsMatchIn(text)) return true
        return hasOpaqueToken(text)
    }

    private fun hasOpaqueToken(text: String): Boolean {
        for (raw in text.split(Regex("""\s+"""))) {
            val candidate = raw.trim(',', '.', ';', '"', '\'', '(', ')', '[', ']', '<', '>')
            if (candidate.length < 24) continue
            if (candidate.startsWith("http://", ignoreCase = true) ||
                candidate.startsWith("https://", ignoreCase = true)
            ) {
                continue
            }
            if (UUID_PATTERN.matches(candidate)) continue
            if (!TOKEN_CANDIDATE.matches(candidate)) continue
            val hasLetter = candidate.any { it.isLetter() }
            val hasDigit = candidate.any { it.isDigit() }
            if (hasLetter && hasDigit) return true
            if (candidate.length >= 32 && candidate.any { it.isUpperCase() } && candidate.any { it.isLowerCase() }) {
                return true
            }
        }
        return false
    }
}

/**
 * A single clipboard snippet exchanged between laptop, phone and XREAL Aura.
 *
 * [sha256] is the lowercase hex SHA-256 of [content] and is used for
 * deduplication / loop prevention. [isSensitive] is auto-derived from
 * [content] by default and never persists to disk.
 */
@Serializable
data class ClipboardPacket(
    val deviceId: String,
    val deviceName: String,
    val sequenceNum: Long,
    val timestampMs: Long,
    val mimeType: String = ClipboardMimeTypes.TEXT_PLAIN,
    val content: String,
    val sha256: String = ClipboardCrypto.sha256Hex(content),
    val isSensitive: Boolean = ClipboardSensitivity.isSensitive(content),
) {
    fun hasValidHash(): Boolean =
        sha256.equals(ClipboardCrypto.sha256Hex(content), ignoreCase = true)

    /** Returns a copy whose sensitivity flag accounts for auto-detection. */
    fun normalized(): ClipboardPacket {
        val sensitive = isSensitive || ClipboardSensitivity.isSensitive(content)
        val hash = ClipboardCrypto.sha256Hex(content)
        return if (sensitive == isSensitive && hash == sha256) {
            this
        } else {
            copy(isSensitive = sensitive, sha256 = hash)
        }
    }

    companion object {
        fun create(
            deviceId: String,
            deviceName: String,
            sequenceNum: Long,
            timestampMs: Long,
            content: String,
            mimeType: String = ClipboardMimeTypes.TEXT_PLAIN,
            isSensitive: Boolean = ClipboardSensitivity.isSensitive(content),
        ): ClipboardPacket = ClipboardPacket(
            deviceId = deviceId,
            deviceName = deviceName,
            sequenceNum = sequenceNum,
            timestampMs = timestampMs,
            mimeType = mimeType,
            content = content,
            sha256 = ClipboardCrypto.sha256Hex(content),
            isSensitive = isSensitive || ClipboardSensitivity.isSensitive(content),
        )

        fun isSensitiveContent(content: String): Boolean = ClipboardSensitivity.isSensitive(content)
    }
}

/** Raw AES-256-GCM output: ciphertext body, 16-byte auth tag and 12-byte IV. */
class AesGcmBox(
    val ciphertext: ByteArray,
    val iv: ByteArray,
    val tag: ByteArray,
) {
    /** Combined ciphertext + tag layout understood by JCE AES/GCM. */
    fun combined(): ByteArray {
        val out = ByteArray(ciphertext.size + tag.size)
        System.arraycopy(ciphertext, 0, out, 0, ciphertext.size)
        System.arraycopy(tag, 0, out, ciphertext.size, tag.size)
        return out
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AesGcmBox) return false
        return ciphertext.contentEquals(other.ciphertext) &&
            iv.contentEquals(other.iv) &&
            tag.contentEquals(other.tag)
    }

    override fun hashCode(): Int {
        var result = ciphertext.contentHashCode()
        result = 31 * result + iv.contentHashCode()
        result = 31 * result + tag.contentHashCode()
        return result
    }

    override fun toString(): String =
        "AesGcmBox(iv=${iv.size}B, ciphertext=${ciphertext.size}B, tag=${tag.size}B)"
}

/**
 * AES-256-GCM authenticated encryption for LAN clipboard envelopes.
 *
 * The 32-byte room key is derived with SHA-256 over the 6-digit pairing code
 * concatenated with a pairing salt. Every envelope uses a 12-byte IV and a
 * 128-bit authentication tag; ciphertext, tag, IV and AAD are all verified
 * before any plaintext is returned.
 */
object ClipboardCrypto {
    const val KEY_BYTES: Int = 32
    const val IV_BYTES: Int = 12
    const val TAG_BYTES: Int = 16
    const val TAG_BITS: Int = 128
    const val PAIRING_CODE_LENGTH: Int = 6
    const val ENVELOPE_VERSION: Int = 1
    const val ALGORITHM: String = "AES"
    const val TRANSFORMATION: String = "AES/GCM/NoPadding"
    const val SHA256_HEX_LENGTH: Int = 64

    private const val HEX = "0123456789abcdef"
    private val secureRandom = SecureRandom()

    private val clipboardJson = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        isLenient = false
    }

    /** Derives the 32-byte pre-shared room key from a 6-digit pairing code + salt. */
    fun deriveRoomKey(pairingCode: String, salt: ByteArray): ByteArray {
        require(
            pairingCode.length == PAIRING_CODE_LENGTH && pairingCode.all { it in '0'..'9' },
        ) { "Pairing code must be exactly $PAIRING_CODE_LENGTH decimal digits" }
        require(salt.isNotEmpty()) { "Pairing salt must not be empty" }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(pairingCode.toByteArray(Charsets.UTF_8))
        digest.update(salt)
        return digest.digest()
    }

    /** Generates a random salt suitable for [deriveRoomKey]. */
    fun generateSalt(size: Int = 16): ByteArray {
        require(size > 0) { "Salt size must be positive" }
        val salt = ByteArray(size)
        synchronized(secureRandom) { secureRandom.nextBytes(salt) }
        return salt
    }

    /** Generates a fresh 12-byte GCM initialization vector. */
    fun generateIv(): ByteArray {
        val iv = ByteArray(IV_BYTES)
        synchronized(secureRandom) { secureRandom.nextBytes(iv) }
        return iv
    }

    /** Lowercase hex SHA-256 of UTF-8 [text]. */
    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    /** Lowercase hex SHA-256 of [bytes]. */
    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val out = CharArray(digest.size * 2)
        var i = 0
        for (b in digest) {
            val v = b.toInt() and 0xFF
            out[i++] = HEX[v ushr 4]
            out[i++] = HEX[v and 0x0F]
        }
        return String(out)
    }

    /** Encrypts [plaintext] with AES-256-GCM and optional associated data. */
    fun encrypt(
        plaintext: ByteArray,
        key: ByteArray,
        iv: ByteArray = generateIv(),
        associatedData: ByteArray = ByteArray(0),
    ): AesGcmBox {
        require(key.size == KEY_BYTES) { "AES-256 room key must be $KEY_BYTES bytes" }
        require(iv.size == IV_BYTES) { "AES-GCM IV must be $IV_BYTES bytes" }
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, ALGORITHM), GCMParameterSpec(TAG_BITS, iv))
            if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
            val out = cipher.doFinal(plaintext)
            require(out.size >= TAG_BYTES) { "Unexpected AES-GCM output size" }
            val split = out.size - TAG_BYTES
            AesGcmBox(
                ciphertext = out.copyOfRange(0, split),
                iv = iv.copyOf(),
                tag = out.copyOfRange(split, out.size),
            )
        } catch (e: GeneralSecurityException) {
            throw IllegalStateException("AES-GCM encryption failed", e)
        }
    }

    /** Decrypts [box], verifying ciphertext, tag, IV and AAD. */
    fun decrypt(
        box: AesGcmBox,
        key: ByteArray,
        associatedData: ByteArray = ByteArray(0),
    ): ByteArray {
        require(key.size == KEY_BYTES) { "AES-256 room key must be $KEY_BYTES bytes" }
        if (box.iv.size != IV_BYTES) {
            throw ClipboardAuthenticationException("Malformed AES-GCM IV size: ${box.iv.size}")
        }
        if (box.tag.size != TAG_BYTES) {
            throw ClipboardAuthenticationException("Malformed AES-GCM auth tag size: ${box.tag.size}")
        }
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, ALGORITHM),
                GCMParameterSpec(TAG_BITS, box.iv),
            )
            if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
            cipher.doFinal(box.combined())
        } catch (e: AEADBadTagException) {
            throw ClipboardAuthenticationException("AES-GCM authentication failed", e)
        } catch (e: GeneralSecurityException) {
            throw ClipboardAuthenticationException("AES-GCM decryption failed", e)
        }
    }

    private fun associatedData(version: Int, senderDeviceId: String, sentAtMs: Long): ByteArray =
        "$version|$senderDeviceId|$sentAtMs".toByteArray(Charsets.UTF_8)

    private fun encodeBase64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun decodeBase64(raw: String, field: String): ByteArray =
        try {
            Base64.getDecoder().decode(raw)
        } catch (e: IllegalArgumentException) {
            throw ClipboardAuthenticationException("Malformed base64 in envelope $field", e)
        }

    /** Serializes and encrypts [packet] into an authenticated LAN envelope. */
    fun encryptPacket(
        packet: ClipboardPacket,
        key: ByteArray,
        iv: ByteArray = generateIv(),
        sentAtMs: Long = packet.timestampMs,
    ): EncryptedClipboardEnvelope {
        require(key.size == KEY_BYTES) { "AES-256 room key must be $KEY_BYTES bytes" }
        require(iv.size == IV_BYTES) { "AES-GCM IV must be $IV_BYTES bytes" }
        val normalized = packet.normalized()
        val plaintext = clipboardJson
            .encodeToString(ClipboardPacket.serializer(), normalized)
            .toByteArray(Charsets.UTF_8)
        val aad = associatedData(ENVELOPE_VERSION, normalized.deviceId, sentAtMs)
        val box = encrypt(plaintext, key, iv, aad)
        return EncryptedClipboardEnvelope(
            version = ENVELOPE_VERSION,
            senderDeviceId = normalized.deviceId,
            ivBase64 = encodeBase64(box.iv),
            ciphertextBase64 = encodeBase64(box.ciphertext),
            tagBase64 = encodeBase64(box.tag),
            sentAtMs = sentAtMs,
        )
    }

    /** Authenticates and decrypts [envelope]; any tamper or wrong key throws. */
    fun decryptPacket(
        envelope: EncryptedClipboardEnvelope,
        key: ByteArray,
    ): ClipboardPacket {
        require(key.size == KEY_BYTES) { "AES-256 room key must be $KEY_BYTES bytes" }
        if (envelope.version != ENVELOPE_VERSION) {
            throw ClipboardAuthenticationException("Unsupported clipboard envelope version: ${envelope.version}")
        }
        if (envelope.senderDeviceId.isBlank()) {
            throw ClipboardAuthenticationException("Envelope sender device id is blank")
        }
        val iv = decodeBase64(envelope.ivBase64, "iv")
        val ciphertext = decodeBase64(envelope.ciphertextBase64, "ciphertext")
        val tag = decodeBase64(envelope.tagBase64, "tag")
        if (iv.size != IV_BYTES) throw ClipboardAuthenticationException("Envelope IV must be $IV_BYTES bytes")
        if (tag.size != TAG_BYTES) throw ClipboardAuthenticationException("Envelope tag must be $TAG_BYTES bytes")
        val aad = associatedData(envelope.version, envelope.senderDeviceId, envelope.sentAtMs)
        val plaintext = decrypt(AesGcmBox(ciphertext, iv, tag), key, aad)
        val packet = try {
            clipboardJson.decodeFromString(
                ClipboardPacket.serializer(),
                plaintext.toString(Charsets.UTF_8),
            )
        } catch (e: Exception) {
            throw ClipboardAuthenticationException("Malformed decrypted clipboard packet", e)
        }
        if (packet.deviceId != envelope.senderDeviceId) {
            throw ClipboardAuthenticationException("Envelope sender does not match packet device id")
        }
        if (!packet.hasValidHash()) {
            throw ClipboardAuthenticationException("Decrypted clipboard packet failed SHA-256 integrity check")
        }
        return packet.normalized()
    }

    internal fun encodeEnvelope(envelope: EncryptedClipboardEnvelope): String =
        clipboardJson.encodeToString(EncryptedClipboardEnvelope.serializer(), envelope)

    internal fun decodeEnvelope(raw: String): EncryptedClipboardEnvelope =
        clipboardJson.decodeFromString(EncryptedClipboardEnvelope.serializer(), raw)
}

/** Wire envelope carrying an AES-256-GCM encrypted [ClipboardPacket]. */
@Serializable
data class EncryptedClipboardEnvelope(
    val version: Int = ClipboardCrypto.ENVELOPE_VERSION,
    val senderDeviceId: String,
    val ivBase64: String,
    val ciphertextBase64: String,
    val tagBase64: String,
    val sentAtMs: Long,
)

/**
 * LAN-only peer address guard. Accepts RFC1918 private Wi-Fi subnets
 * (10/8, 172.16/12, 192.168/16) plus loopback 127.0.0.1 and rejects
 * malformed, ambiguous or public addresses.
 */
object LanPeerGuard {
    fun isLanAddress(address: String?): Boolean {
        if (address == null) return false
        val host = address.trim()
        if (host.isEmpty()) return false
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3) return false
            if (!part.all { it in '0'..'9' }) return false
            if (part.length > 1 && part[0] == '0') return false
            val value = part.toIntOrNull() ?: return false
            if (value !in 0..255) return false
            octets[i] = value
        }
        val first = octets[0]
        val second = octets[1]
        return when (first) {
            10 -> true
            127 -> octets[1] == 0 && octets[2] == 0 && octets[3] == 1
            192 -> second == 168
            172 -> second in 16..31
            else -> false
        }
    }

    fun requireLanAddress(address: String?): String {
        val host = address?.trim().orEmpty()
        require(isLanAddress(host)) { "Peer address is not on the local LAN: $address" }
        return host
    }
}

/** One clipboard history entry with pin state and optional sensitive TTL. */
@Serializable
data class ClipboardHistoryEntry(
    val packet: ClipboardPacket,
    val addedAtMs: Long,
    val pinned: Boolean = false,
    val expiresAtMs: Long? = if (packet.isSensitive) {
        addedAtMs + ClipboardSensitivity.SENSITIVE_TTL_MS
    } else {
        null
    },
) {
    val receivedAtMs: Long get() = addedAtMs
    val sha256: String get() = packet.sha256
    val isSensitive: Boolean get() = packet.isSensitive

    fun isExpired(nowMs: Long): Boolean = expiresAtMs != null && nowMs >= expiresAtMs

    fun remainingTtlMs(nowMs: Long): Long? =
        expiresAtMs?.let { (it - nowMs).coerceAtLeast(0L) }
}

/**
 * Bounded, in-memory clipboard history ring (default 50 items).
 *
 * Newest entries are returned first. Pinned favorites are evicted only if the
 * ring is full of pinned entries; expired sensitive snippets are always purged.
 */
class ClipboardHistoryRing(
    val capacity: Int = DEFAULT_CAPACITY,
) {
    init {
        require(capacity in 1..MAX_CAPACITY) { "Clipboard history capacity must be in 1..$MAX_CAPACITY" }
    }

    // Oldest first, newest last.
    private val items = ArrayList<ClipboardHistoryEntry>()

    val size: Int get() = items.size
    val isEmpty: Boolean get() = items.isEmpty()

    /** Snapshot of history ordered newest first. */
    val entries: List<ClipboardHistoryEntry> get() = items.asReversed().toList()

    val pinnedEntries: List<ClipboardHistoryEntry> get() = entries.filter { it.pinned }

    fun containsHash(hash: String): Boolean = indexOfHash(hash) >= 0

    fun findByHash(hash: String): ClipboardHistoryEntry? {
        val index = indexOfHash(hash)
        return if (index >= 0) items[index] else null
    }

    fun get(index: Int): ClipboardHistoryEntry? = entries.getOrNull(index)

    /**
     * Adds [packet] unless an entry with the same SHA-256 already exists or
     * the snippet is already expired at [nowMs]. Sensitive snippets receive a
     * 30-second TTL starting at [nowMs].
     */
    fun add(
        packet: ClipboardPacket,
        nowMs: Long = packet.timestampMs,
        pinned: Boolean = false,
    ): Boolean {
        pruneExpired(nowMs)
        val normalized = packet.normalized()
        if (indexOfHash(normalized.sha256) >= 0) return false
        val entry = ClipboardHistoryEntry(
            packet = normalized,
            addedAtMs = nowMs,
            pinned = pinned,
            expiresAtMs = if (normalized.isSensitive) {
                nowMs + ClipboardSensitivity.SENSITIVE_TTL_MS
            } else {
                null
            },
        )
        items.add(entry)
        trimToCapacity()
        return true
    }

    /** Removes expired sensitive entries and returns how many were purged. */
    fun pruneExpired(nowMs: Long): Int {
        var removed = 0
        val iterator = items.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().isExpired(nowMs)) {
                iterator.remove()
                removed++
            }
        }
        return removed
    }

    /** Pins or unpins the entry with [hash]. Returns false when not found. */
    fun setPinned(hash: String, pinned: Boolean): Boolean {
        val index = indexOfHash(hash)
        if (index < 0) return false
        val entry = items[index]
        if (entry.pinned != pinned) {
            items[index] = entry.copy(pinned = pinned)
        }
        return true
    }

    /** Toggles pin state and returns the new state, or null when not found. */
    fun togglePin(hash: String): Boolean? {
        val index = indexOfHash(hash)
        if (index < 0) return null
        val toggled = items[index].copy(pinned = !items[index].pinned)
        items[index] = toggled
        return toggled.pinned
    }

    /** Case-insensitive search over content, device name, device id and MIME type. */
    fun search(query: String): List<ClipboardHistoryEntry> {
        val needle = query.trim()
        if (needle.isEmpty()) return entries
        return entries.filter { entry ->
            val packet = entry.packet
            packet.content.contains(needle, ignoreCase = true) ||
                packet.deviceName.contains(needle, ignoreCase = true) ||
                packet.deviceId.contains(needle, ignoreCase = true) ||
                packet.mimeType.contains(needle, ignoreCase = true) ||
                packet.sha256.contains(needle, ignoreCase = true)
        }
    }

    /** Removes the entry with [hash]. */
    fun remove(hash: String): Boolean {
        val index = indexOfHash(hash)
        if (index < 0) return false
        items.removeAt(index)
        return true
    }

    /** Clears history; when [keepPinned] is true favorites stay. Returns removed count. */
    fun clear(keepPinned: Boolean = false): Int {
        val before = items.size
        if (keepPinned) {
            items.removeAll { !it.pinned }
        } else {
            items.clear()
        }
        return before - items.size
    }

    /**
     * Packets safe to write to disk: sensitive snippets are never included.
     * When [nowMs] is provided expired entries are filtered out as well.
     */
    fun persistableEntries(nowMs: Long? = null): List<ClipboardHistoryEntry> =
        entries.filter { entry ->
            !entry.packet.isSensitive && (nowMs == null || !entry.isExpired(nowMs))
        }

    fun persistablePackets(nowMs: Long? = null): List<ClipboardPacket> =
        persistableEntries(nowMs).map { it.packet }

    private fun indexOfHash(hash: String): Int =
        items.indexOfFirst { it.packet.sha256.equals(hash, ignoreCase = true) }

    private fun trimToCapacity() {
        while (items.size > capacity) {
            val unpinnedIndex = items.indexOfFirst { !it.pinned }
            if (unpinnedIndex >= 0) {
                items.removeAt(unpinnedIndex)
            } else {
                items.removeAt(0)
            }
        }
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 50
        const val MAX_CAPACITY: Int = 50
    }
}

/** A synced LAN peer device. */
@Serializable
data class ClipboardPeer(
    val deviceId: String,
    val deviceName: String,
    val ipAddress: String,
    val lastSeenMs: Long,
    val lastSequenceNum: Long = -1L,
)

/** Snapshot of [LanClipboardSyncEngine] state. */
data class ClipboardSyncState(
    val localDeviceId: String = "",
    val localDeviceName: String = "",
    val history: List<ClipboardHistoryEntry> = emptyList(),
    val peers: List<ClipboardPeer> = emptyList(),
    val localSequenceNum: Long = 0L,
    val acceptedCount: Int = 0,
    val rejectedCount: Int = 0,
    val duplicateDropCount: Int = 0,
    val echoDropCount: Int = 0,
    val expiredPurgedCount: Int = 0,
    val lastSyncedAtMs: Long? = null,
) {
    val pinnedCount: Int get() = history.count { it.pinned }
    val sensitiveCount: Int get() = history.count { it.packet.isSensitive }
    val peerCount: Int get() = peers.size

    // Readable aliases used by UI / telemetry surfaces.
    val syncedPackets: Int get() = acceptedCount
    val rejectedPackets: Int get() = rejectedCount
    val duplicateDrops: Int get() = duplicateDropCount
    val echoDrops: Int get() = echoDropCount
    val expiredPurged: Int get() = expiredPurgedCount
}

/** Sink abstraction for the on-disk clipboard archive; never called for sensitive snippets. */
fun interface ClipboardPersistence {
    fun save(packet: ClipboardPacket)
}

/** Convenience alias for callers that omit the LAN prefix. */
typealias ClipboardSyncEngine = LanClipboardSyncEngine

/**
 * End-to-end encrypted LAN clipboard sync engine for Laptop ↔ Phone ↔ XREAL Aura.
 *
 * Incoming snippets must arrive from a private LAN / loopback IP, pass
 * AES-256-GCM authentication and SHA-256 content integrity checks, and come
 * from a device other than [localDeviceId]. Duplicate SHA-256 hashes and own
 * echoes are dropped so two synced devices never ping-pong a snippet forever.
 * Sensitive snippets receive a 30-second auto-wipe TTL and are never persisted.
 */
class LanClipboardSyncEngine(
    val localDeviceId: String,
    val localDeviceName: String = "XREAL Aura",
    roomKey: ByteArray,
    val maxHistory: Int = ClipboardHistoryRing.DEFAULT_CAPACITY,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val persistence: ClipboardPersistence? = null,
) {
    init {
        require(localDeviceId.isNotBlank()) { "localDeviceId must not be blank" }
        require(roomKey.size == ClipboardCrypto.KEY_BYTES) {
            "roomKey must be ${ClipboardCrypto.KEY_BYTES} bytes (AES-256)"
        }
    }

    private val lock = Any()
    private val key: ByteArray = roomKey.copyOf()
    private val ring = ClipboardHistoryRing(maxHistory)
    private val peers = LinkedHashMap<String, ClipboardPeer>()

    private var localSequence = 0L
    private var acceptedCount = 0
    private var rejectedCount = 0
    private var duplicateDropCount = 0
    private var echoDropCount = 0
    private var expiredPurgedCount = 0
    private var lastSyncedAtMs: Long? = null

    private val _state = MutableStateFlow(buildState())

    /** Observable sync state for UI / telemetry. */
    val state: StateFlow<ClipboardSyncState> = _state

    val historyRing: ClipboardHistoryRing get() = ring

    /** Current local clipboard sequence number. */
    val currentSequenceNum: Long
        get() = synchronized(lock) { localSequence }

    /**
     * Captures a local clipboard snippet. Returns null for blank content or a
     * duplicate SHA-256 already in history. Sensitive snippets are flagged
     * automatically with a 30-second TTL and skipped by [persistence].
     */
    fun captureLocalCopy(
        content: String,
        mimeType: String = ClipboardMimeTypes.TEXT_PLAIN,
        nowMs: Long = now(),
    ): ClipboardPacket? = synchronized(lock) {
        ClipboardMimeTypes.requireSupported(mimeType)
        if (content.isEmpty()) return@synchronized null
        pruneExpiredInternal(nowMs)
        val hash = ClipboardCrypto.sha256Hex(content)
        if (ring.containsHash(hash)) {
            duplicateDropCount++
            emitState()
            return@synchronized null
        }
        localSequence++
        val packet = ClipboardPacket(
            deviceId = localDeviceId,
            deviceName = localDeviceName,
            sequenceNum = localSequence,
            timestampMs = nowMs,
            mimeType = mimeType,
            content = content,
            sha256 = hash,
            isSensitive = ClipboardSensitivity.isSensitive(content),
        )
        val added = ring.add(packet, nowMs)
        if (!added) {
            duplicateDropCount++
            emitState()
            return@synchronized null
        }
        if (!packet.isSensitive) persistence?.save(packet)
        emitState()
        packet
    }

    /** Encrypts [packet] into an authenticated AES-256-GCM room-key envelope. */
    fun encryptOutgoing(
        packet: ClipboardPacket,
        iv: ByteArray = ClipboardCrypto.generateIv(),
        sentAtMs: Long = packet.timestampMs,
    ): EncryptedClipboardEnvelope =
        ClipboardCrypto.encryptPacket(packet, key, iv, sentAtMs)

    fun encrypt(
        packet: ClipboardPacket,
        iv: ByteArray = ClipboardCrypto.generateIv(),
        sentAtMs: Long = packet.timestampMs,
    ): EncryptedClipboardEnvelope = encryptOutgoing(packet, iv, sentAtMs)

    /**
     * LAN guard + AES-GCM decrypt + protocol handling. Returns the stored
     * packet or null when rejected/duplicate/echo (with state counters bumped).
     */
    fun receiveEnvelope(
        envelope: EncryptedClipboardEnvelope,
        senderIp: String,
        nowMs: Long = now(),
    ): ClipboardPacket? {
        if (!LanPeerGuard.isLanAddress(senderIp)) {
            synchronized(lock) {
                rejectedCount++
                emitState()
            }
            return null
        }
        val packet = try {
            ClipboardCrypto.decryptPacket(envelope, key)
        } catch (e: ClipboardAuthenticationException) {
            synchronized(lock) {
                rejectedCount++
                emitState()
            }
            return null
        } catch (e: IllegalArgumentException) {
            synchronized(lock) {
                rejectedCount++
                emitState()
            }
            return null
        }
        return receivePacket(packet, senderIp, nowMs)
    }

    /**
     * Handles an already-decrypted protocol packet from [senderIp].
     * Enforces LAN-only source, echo suppression, integrity, MIME allow-list,
     * dedup and sensitive auto-wipe storage rules.
     */
    fun receivePacket(
        packet: ClipboardPacket,
        senderIp: String,
        nowMs: Long = now(),
    ): ClipboardPacket? = synchronized(lock) {
        if (!LanPeerGuard.isLanAddress(senderIp)) {
            rejectedCount++
            emitState()
            return@synchronized null
        }
        pruneExpiredInternal(nowMs)
        if (packet.deviceId == localDeviceId) {
            echoDropCount++
            emitState()
            return@synchronized null
        }
        val expectedHash = ClipboardCrypto.sha256Hex(packet.content)
        val valid = packet.deviceId.isNotBlank() &&
            packet.content.isNotEmpty() &&
            ClipboardMimeTypes.isSupported(packet.mimeType) &&
            packet.sha256.equals(expectedHash, ignoreCase = true)
        if (!valid) {
            rejectedCount++
            emitState()
            return@synchronized null
        }
        val normalized = packet.copy(
            deviceName = packet.deviceName.ifBlank { packet.deviceId },
            sha256 = expectedHash,
            isSensitive = packet.isSensitive || ClipboardSensitivity.isSensitive(packet.content),
        )
        if (ring.containsHash(expectedHash)) {
            duplicateDropCount++
            emitState()
            return@synchronized null
        }
        if (!ring.add(normalized, nowMs)) {
            duplicateDropCount++
            emitState()
            return@synchronized null
        }
        acceptPeer(normalized, senderIp.trim(), nowMs)
        acceptedCount++
        lastSyncedAtMs = nowMs
        if (!normalized.isSensitive) persistence?.save(normalized)
        emitState()
        normalized
    }

    /**
     * Registers or refreshes a known LAN peer. Rejects non-LAN addresses,
     * blank ids and the local device itself.
     */
    fun registerPeer(
        deviceId: String,
        deviceName: String,
        ipAddress: String,
        nowMs: Long = now(),
    ): Boolean = synchronized(lock) {
        if (deviceId.isBlank() || deviceId == localDeviceId) return@synchronized false
        if (!LanPeerGuard.isLanAddress(ipAddress)) return@synchronized false
        val existing = peers[deviceId]
        peers[deviceId] = ClipboardPeer(
            deviceId = deviceId,
            deviceName = deviceName.ifBlank { existing?.deviceName ?: deviceId },
            ipAddress = ipAddress.trim(),
            lastSeenMs = nowMs,
            lastSequenceNum = existing?.lastSequenceNum ?: -1L,
        )
        emitState()
        true
    }

    fun removePeer(deviceId: String): Boolean = synchronized(lock) {
        val removed = peers.remove(deviceId) != null
        if (removed) emitState()
        removed
    }

    fun peer(deviceId: String): ClipboardPeer? = synchronized(lock) { peers[deviceId] }

    /** Purges expired sensitive snippets; returns the number removed. */
    fun pruneExpired(nowMs: Long = now()): Int = synchronized(lock) {
        val removed = pruneExpiredInternal(nowMs)
        if (removed > 0) emitState()
        removed
    }

    fun setPinned(hash: String, pinned: Boolean): Boolean = synchronized(lock) {
        val found = ring.setPinned(hash, pinned)
        if (found) emitState()
        found
    }

    fun togglePin(hash: String): Boolean? = synchronized(lock) {
        val result = ring.togglePin(hash)
        if (result != null) emitState()
        result
    }

    fun search(query: String, nowMs: Long = now()): List<ClipboardHistoryEntry> = synchronized(lock) {
        val removed = pruneExpiredInternal(nowMs)
        val results = ring.search(query)
        if (removed > 0) emitState()
        results
    }

    /** Non-sensitive history snapshot that is safe to persist to disk. */
    fun persistableHistory(nowMs: Long = now()): List<ClipboardHistoryEntry> = synchronized(lock) {
        val removed = pruneExpiredInternal(nowMs)
        val results = ring.persistableEntries(nowMs)
        if (removed > 0) emitState()
        results
    }

    fun clearHistory(keepPinned: Boolean = false): Int = synchronized(lock) {
        val removed = ring.clear(keepPinned)
        emitState()
        removed
    }

    private fun acceptPeer(packet: ClipboardPacket, ipAddress: String, nowMs: Long) {
        val existing = peers[packet.deviceId]
        val lastSeq = existing?.lastSequenceNum?.let { maxOf(it, packet.sequenceNum) } ?: packet.sequenceNum
        peers[packet.deviceId] = ClipboardPeer(
            deviceId = packet.deviceId,
            deviceName = packet.deviceName,
            ipAddress = ipAddress,
            lastSeenMs = nowMs,
            lastSequenceNum = lastSeq,
        )
    }

    private fun pruneExpiredInternal(nowMs: Long): Int {
        val removed = ring.pruneExpired(nowMs)
        if (removed > 0) expiredPurgedCount += removed
        return removed
    }

    private fun emitState() {
        _state.value = buildState()
    }

    private fun buildState(): ClipboardSyncState = ClipboardSyncState(
        localDeviceId = localDeviceId,
        localDeviceName = localDeviceName,
        history = ring.entries,
        peers = peers.values.sortedBy { it.deviceId },
        localSequenceNum = localSequence,
        acceptedCount = acceptedCount,
        rejectedCount = rejectedCount,
        duplicateDropCount = duplicateDropCount,
        echoDropCount = echoDropCount,
        expiredPurgedCount = expiredPurgedCount,
        lastSyncedAtMs = lastSyncedAtMs,
    )

    companion object {
        /** Builds an engine whose 32-byte AES-256 key is derived from a pairing code + salt. */
        fun fromPairingCode(
            localDeviceId: String,
            localDeviceName: String = "XREAL Aura",
            pairingCode: String,
            salt: ByteArray,
            maxHistory: Int = ClipboardHistoryRing.DEFAULT_CAPACITY,
            now: () -> Long = { System.currentTimeMillis() },
            persistence: ClipboardPersistence? = null,
        ): LanClipboardSyncEngine = LanClipboardSyncEngine(
            localDeviceId = localDeviceId,
            localDeviceName = localDeviceName,
            roomKey = ClipboardCrypto.deriveRoomKey(pairingCode, salt),
            maxHistory = maxHistory,
            now = now,
            persistence = persistence,
        )
    }
}
