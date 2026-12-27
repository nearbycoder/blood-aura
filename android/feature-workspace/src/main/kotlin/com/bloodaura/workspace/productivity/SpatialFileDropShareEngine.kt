package com.bloodaura.workspace.productivity

import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

// ────────────────────────────────────────────────────────────────────────────
// LAN file-drop models
// ────────────────────────────────────────────────────────────────────────────

/** Host platform on either end of a LAN spatial file drop. */
@Serializable
enum class FileDropPeerPlatform(val displayName: String) {
    MACOS("Mac"),
    LINUX("Linux"),
    WINDOWS("Windows"),
    PHONE("Phone"),
    AURA_COMPUTE_PUCK("XREAL Aura Compute Puck"),
}

/** Lifecycle of one queued LAN file transfer. */
@Serializable
enum class FileDropTransferStatus {
    QUEUED,
    TRANSFERRING,
    PAUSED,
    VERIFYING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

/** Stable rejection codes returned when a file-drop request is refused. */
@Serializable
enum class FileDropRejectionCode {
    INVALID_PEER,
    INVALID_PATH,
    BLOCKED_EXTENSION,
    INVALID_SIZE,
    FILE_TOO_LARGE,
    SIZE_MISMATCH,
    INVALID_HASH,
    DUPLICATE_ID,
    INVALID_POLICY,
}

/** Security-relevant policy for the LAN-only spatial file drop. */
@Serializable
data class FileDropSharePolicy(
    val maxFileSizeBytes: Long = DEFAULT_MAX_FILE_SIZE_BYTES,
    val chunkSizeBytes: Int = FileDropChunkedSha256.DEFAULT_CHUNK_SIZE_BYTES,
    val allowApkOptIn: Boolean = false,
    val allowLoopback: Boolean = true,
) {
    companion object {
        /** 256 MiB default per-file cap. */
        const val DEFAULT_MAX_FILE_SIZE_BYTES: Long = 256L * 1024L * 1024L
    }
}

/** Incoming drag-and-drop file request from another LAN device. */
@Serializable
data class FileDropTransferRequest(
    val relativePath: String,
    val peerAddress: String,
    val totalBytes: Long,
    val id: String = "",
    val sourcePlatform: FileDropPeerPlatform = FileDropPeerPlatform.AURA_COMPUTE_PUCK,
    val destinationPlatform: FileDropPeerPlatform = FileDropPeerPlatform.AURA_COMPUTE_PUCK,
    val peerHostName: String = "",
    val expectedSha256: String = "",
    val expectedChunkHashes: List<String> = emptyList(),
    val apkOptIn: Boolean = false,
    val createdAtMs: Long = 0L,
)

/** Serializable snapshot of a single queued transfer. */
@Serializable
data class FileDropTransferState(
    val id: String,
    val relativePath: String,
    val fileName: String,
    val sourcePlatform: FileDropPeerPlatform,
    val destinationPlatform: FileDropPeerPlatform,
    val peerAddress: String,
    val peerHostName: String = "",
    val totalBytes: Long,
    val chunkSizeBytes: Int,
    val totalChunks: Int = 0,
    val transferredBytes: Long = 0L,
    val verifiedChunks: Int = 0,
    val sha256: String = "",
    val verifiedSha256: String = "",
    val expectedChunkHashes: List<String> = emptyList(),
    val receivedChunkHashes: List<String> = emptyList(),
    val status: FileDropTransferStatus = FileDropTransferStatus.QUEUED,
    val failureReason: String? = null,
    val bytesPerSecond: Double = 0.0,
    val etaSeconds: Long? = null,
    val createdAtMs: Long = 0L,
    val startedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val completedAtMs: Long = 0L,
) {
    val isTerminal: Boolean
        get() = status == FileDropTransferStatus.COMPLETED ||
            status == FileDropTransferStatus.FAILED ||
            status == FileDropTransferStatus.CANCELLED

    val isPaused: Boolean get() = status == FileDropTransferStatus.PAUSED

    val remainingBytes: Long get() = (totalBytes - transferredBytes).coerceAtLeast(0L)

    val progressFraction: Float
        get() = when {
            status == FileDropTransferStatus.COMPLETED -> 1f
            totalBytes <= 0L -> 0f
            else -> (transferredBytes.toDouble() / totalBytes.toDouble())
                .coerceIn(0.0, 1.0)
                .toFloat()
        }

    val progressPercent: Int
        get() = (progressFraction * 100f).roundToInt().coerceIn(0, 100)
}

/** Outcome of enqueueing a file transfer. */
sealed interface FileDropEnqueueResult {
    val accepted: Boolean

    data class Accepted(val transferId: String) : FileDropEnqueueResult {
        override val accepted: Boolean get() = true
    }

    data class Rejected(
        val code: FileDropRejectionCode,
        val reason: String,
    ) : FileDropEnqueueResult {
        override val accepted: Boolean get() = false
    }
}

/** Simple allow/deny decision used by the pure security validators. */
data class FileDropPolicyDecision(
    val allowed: Boolean,
    val reason: String? = null,
) {
    companion object {
        fun allow(): FileDropPolicyDecision = FileDropPolicyDecision(true)
        fun deny(reason: String): FileDropPolicyDecision = FileDropPolicyDecision(false, reason)
    }
}

/** Result of verifying a full buffer against a chunk manifest and optional full digest. */
data class FileDropChunkVerificationResult(
    val valid: Boolean,
    val chunksVerified: Int,
    val totalChunks: Int,
    val computedSha256: String,
    val failureReason: String? = null,
)

// ────────────────────────────────────────────────────────────────────────────
// Chunked SHA-256 verification
// ────────────────────────────────────────────────────────────────────────────

/** Streaming-friendly SHA-256 helpers for fixed-size transfer chunks. */
object FileDropChunkedSha256 {
    const val DEFAULT_CHUNK_SIZE_BYTES: Int = 64 * 1024

    val HEX_SHA256_REGEX: Regex = Regex("^[0-9a-f]{64}$")

    fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return toHex(digest.digest(data))
    }

    fun chunkDigest(data: ByteArray, offset: Int, length: Int): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(data, offset, length)
        return toHex(digest.digest())
    }

    fun chunkCount(dataSize: Long, chunkSizeBytes: Int): Int {
        require(chunkSizeBytes > 0) { "chunkSizeBytes must be positive" }
        if (dataSize <= 0L) return 0
        return ((dataSize + chunkSizeBytes - 1L) / chunkSizeBytes.toLong()).toInt()
    }

    fun chunkHashes(
        data: ByteArray,
        chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
    ): List<String> {
        require(chunkSizeBytes > 0) { "chunkSizeBytes must be positive" }
        val hashes = mutableListOf<String>()
        var offset = 0
        while (offset < data.size) {
            val length = minOf(chunkSizeBytes, data.size - offset)
            hashes.add(chunkDigest(data, offset, length))
            offset += length
        }
        return hashes
    }

    fun verify(
        data: ByteArray,
        expectedChunkHashes: List<String>,
        expectedSha256: String? = null,
        chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
    ): FileDropChunkVerificationResult {
        if (chunkSizeBytes <= 0) {
            return FileDropChunkVerificationResult(
                valid = false,
                chunksVerified = 0,
                totalChunks = 0,
                computedSha256 = "",
                failureReason = "Chunk size must be positive",
            )
        }
        val computedSha = sha256Hex(data)
        val actualHashes = chunkHashes(data, chunkSizeBytes)
        if (expectedChunkHashes.size != actualHashes.size) {
            return FileDropChunkVerificationResult(
                valid = false,
                chunksVerified = 0,
                totalChunks = actualHashes.size,
                computedSha256 = computedSha,
                failureReason = "Chunk manifest count mismatch: expected " +
                    "${expectedChunkHashes.size} chunks, got ${actualHashes.size}",
            )
        }
        var verified = 0
        actualHashes.forEachIndexed { index, actual ->
            val expected = expectedChunkHashes[index].trim()
            if (!actual.equals(expected, ignoreCase = true)) {
                return FileDropChunkVerificationResult(
                    valid = false,
                    chunksVerified = verified,
                    totalChunks = actualHashes.size,
                    computedSha256 = computedSha,
                    failureReason = "Chunk $index SHA-256 mismatch",
                )
            }
            verified++
        }
        if (!expectedSha256.isNullOrBlank()) {
            val expected = expectedSha256.trim()
            if (!computedSha.equals(expected, ignoreCase = true)) {
                return FileDropChunkVerificationResult(
                    valid = false,
                    chunksVerified = verified,
                    totalChunks = actualHashes.size,
                    computedSha256 = computedSha,
                    failureReason = "Full-file SHA-256 mismatch",
                )
            }
        }
        return FileDropChunkVerificationResult(
            valid = true,
            chunksVerified = verified,
            totalChunks = actualHashes.size,
            computedSha256 = computedSha,
        )
    }

    private fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        bytes.forEachIndexed { index, byte ->
            val value = byte.toInt() and 0xFF
            out[index * 2] = digits[value ushr 4]
            out[index * 2 + 1] = digits[value and 0x0F]
        }
        return String(out)
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Security invariants
// ────────────────────────────────────────────────────────────────────────────

/**
 * Pure, DNS-free validators for the LAN-only file drop.
 *
 * Peers are restricted to RFC-1918 IPv4, IPv4/IPv6 loopback, link-local,
 * IPv6 ULA or mDNS `.local` hostnames. Paths are strict relative POSIX-style
 * paths (Windows separators are normalized) and dangerous executables are
 * blocked.
 */
object FileDropSecurityValidator {

    const val MAX_RELATIVE_PATH_LENGTH: Int = 4096

    /** Extensions that are always blocked, including APK once opt-in is considered separately. */
    val ALWAYS_BLOCKED_EXTENSIONS: Set<String> = setOf(
        "exe",
        "bat",
        "cmd",
        "com",
        "msi",
        "ps1",
        "psm1",
        "vbs",
        "vbe",
        "scr",
        "pif",
        "sh",
        "bash",
        "zsh",
    )

    private val DRIVE_PREFIX_REGEX = Regex("^[A-Za-z]:")
    private val LOCAL_LABEL_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

    fun validatePeerAddress(
        address: String,
        allowLoopback: Boolean = true,
    ): FileDropPolicyDecision {
        if (address.isEmpty()) return FileDropPolicyDecision.deny("Peer address must not be empty")
        if (address != address.trim()) {
            return FileDropPolicyDecision.deny("Peer address must not contain surrounding whitespace")
        }
        if (address.any { it.isISOControl() || it.isWhitespace() }) {
            return FileDropPolicyDecision.deny("Peer address contains invalid characters")
        }
        val lower = address.lowercase()
        if (lower == "localhost") {
            return if (allowLoopback) {
                FileDropPolicyDecision.allow()
            } else {
                FileDropPolicyDecision.deny("Loopback peers are disabled")
            }
        }
        if (lower.endsWith(".local")) {
            if (isValidLocalHostname(lower)) return FileDropPolicyDecision.allow()
            return FileDropPolicyDecision.deny("Invalid .local mDNS hostname")
        }
        val unbracketed = if (lower.startsWith("[") && lower.endsWith("]")) {
            lower.substring(1, lower.length - 1)
        } else {
            lower
        }
        if (unbracketed.contains(':')) {
            return validateIpv6(unbracketed, allowLoopback)
        }
        val octets = parseIpv4(unbracketed)
            ?: return FileDropPolicyDecision.deny(
                "Peer must be an RFC-1918, loopback, link-local, or .local LAN address",
            )
        return validateIpv4Octets(octets, allowLoopback)
    }

    fun isValidLocalHostname(hostname: String): Boolean {
        val host = hostname.lowercase()
        if (!host.endsWith(".local") || host.length <= ".local".length) return false
        if (host.any { it.isISOControl() || it.isWhitespace() }) return false
        if (host.length > 253) return false
        val prefix = host.removeSuffix(".local")
        val labels = prefix.split('.')
        if (labels.any { it.isEmpty() || !LOCAL_LABEL_REGEX.matches(it) }) return false
        return true
    }

    /** Validates a peer-facing relative path and rejects traversal / absolute paths. */
    fun validateRelativePath(path: String): FileDropPolicyDecision {
        if (path.isEmpty()) return FileDropPolicyDecision.deny("Path must not be empty")
        if (path != path.trim()) {
            return FileDropPolicyDecision.deny("Path must not have leading or trailing whitespace")
        }
        if (path.length > MAX_RELATIVE_PATH_LENGTH) {
            return FileDropPolicyDecision.deny("Path exceeds maximum length")
        }
        if (path.any { it == '\u0000' }) {
            return FileDropPolicyDecision.deny("Path must not contain NUL bytes")
        }
        if (path.any { it.isISOControl() }) {
            return FileDropPolicyDecision.deny("Path must not contain control characters")
        }
        if (path.startsWith("/") || path.startsWith("\\")) {
            return FileDropPolicyDecision.deny("Absolute paths are not allowed")
        }
        if (DRIVE_PREFIX_REGEX.containsMatchIn(path)) {
            return FileDropPolicyDecision.deny("Drive-qualified paths are not allowed")
        }
        if (path.contains(':')) {
            return FileDropPolicyDecision.deny("Colon characters are not allowed in transfer paths")
        }
        val normalized = path.replace('\\', '/')
        if (normalized.endsWith("/")) {
            return FileDropPolicyDecision.deny("Path must name a file, not a directory")
        }
        val segments = normalized.split('/')
        if (segments.any { it.isEmpty() }) {
            return FileDropPolicyDecision.deny("Path must not contain empty segments")
        }
        if (segments.any { it.isBlank() }) {
            return FileDropPolicyDecision.deny("Path segments must not be blank")
        }
        if (segments.any { it == ".." }) {
            return FileDropPolicyDecision.deny("Path traversal ('..') is not allowed")
        }
        if (segments.any { it == "." }) {
            return FileDropPolicyDecision.deny("Current-directory ('.') segments are not allowed")
        }
        return FileDropPolicyDecision.allow()
    }

    /** Returns a normalized forward-slash path, or null if the path is unsafe. */
    fun sanitizeRelativePath(path: String): String? =
        if (validateRelativePath(path).allowed) path.replace('\\', '/') else null

    fun validateExtension(
        path: String,
        allowApkOptIn: Boolean = false,
    ): FileDropPolicyDecision {
        val normalizedPath = path.replace('\\', '/')
        val name = normalizedPath.substringAfterLast('/')
        if (name.isEmpty()) return FileDropPolicyDecision.deny("Missing file name")
        // Windows ignores trailing dots/spaces when resolving executables.
        val normalizedName = name.trimEnd('.', ' ').lowercase()
        val dot = normalizedName.lastIndexOf('.')
        if (dot < 0 || dot == normalizedName.lastIndex) return FileDropPolicyDecision.allow()
        val extension = normalizedName.substring(dot + 1)
        if (extension == "apk") {
            return if (allowApkOptIn) {
                FileDropPolicyDecision.allow()
            } else {
                FileDropPolicyDecision.deny("APK transfers require explicit opt-in")
            }
        }
        if (extension in ALWAYS_BLOCKED_EXTENSIONS) {
            return FileDropPolicyDecision.deny(
                "Dangerous executable extension '.$extension' is blocked",
            )
        }
        return FileDropPolicyDecision.allow()
    }

    fun validateFileSize(
        sizeBytes: Long,
        maxFileSizeBytes: Long,
    ): FileDropPolicyDecision {
        if (sizeBytes < 0L) return FileDropPolicyDecision.deny("File size must not be negative")
        if (maxFileSizeBytes <= 0L) {
            return FileDropPolicyDecision.deny("Maximum file size policy must be positive")
        }
        if (sizeBytes > maxFileSizeBytes) {
            return FileDropPolicyDecision.deny(
                "File size $sizeBytes bytes exceeds maximum of $maxFileSizeBytes bytes",
            )
        }
        return FileDropPolicyDecision.allow()
    }

    private fun validateIpv4Octets(
        octets: IntArray,
        allowLoopback: Boolean,
    ): FileDropPolicyDecision {
        val first = octets[0]
        val second = octets[1]
        val loopback = first == 127
        if (loopback) {
            return if (allowLoopback) {
                FileDropPolicyDecision.allow()
            } else {
                FileDropPolicyDecision.deny("Loopback peers are disabled")
            }
        }
        val rfc1918 = first == 10 ||
            (first == 172 && second in 16..31) ||
            (first == 192 && second == 168)
        val linkLocal = first == 169 && second == 254
        if (rfc1918 || linkLocal) return FileDropPolicyDecision.allow()
        return FileDropPolicyDecision.deny(
            "Peer must be an RFC-1918, loopback, link-local, or .local LAN address",
        )
    }

    private fun parseIpv4(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = IntArray(4)
        parts.forEachIndexed { index, part ->
            if (part.isEmpty() || part.length > 3) return null
            if (part.any { it !in '0'..'9' }) return null
            if (part.length > 1 && part[0] == '0') return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            octets[index] = value
        }
        return octets
    }

    private fun validateIpv6(
        host: String,
        allowLoopback: Boolean,
    ): FileDropPolicyDecision {
        if (host.startsWith("::ffff:")) {
            val mapped = host.removePrefix("::ffff:")
            val octets = parseIpv4(mapped)
                ?: return FileDropPolicyDecision.deny("Invalid IPv4-mapped IPv6 address")
            return validateIpv4Octets(octets, allowLoopback)
        }
        val groups = expandIpv6(host)
            ?: return FileDropPolicyDecision.deny("Invalid IPv6 address")
        val isLoopback = groups.take(7).all { it == 0 } && groups[7] == 1
        if (isLoopback) {
            return if (allowLoopback) {
                FileDropPolicyDecision.allow()
            } else {
                FileDropPolicyDecision.deny("Loopback peers are disabled")
            }
        }
        val ula = (groups[0] and 0xFE00) == 0xFC00
        val linkLocal = (groups[0] and 0xFFC0) == 0xFE80
        if (ula || linkLocal) return FileDropPolicyDecision.allow()
        return FileDropPolicyDecision.deny(
            "Peer must be an RFC-1918, loopback, link-local, or .local LAN address",
        )
    }

    private fun expandIpv6(host: String): IntArray? {
        if (!host.contains(':')) return null
        if (host.any { it !in "0123456789abcdef:" }) return null
        val doubleColonSplit = host.split("::")
        if (doubleColonSplit.size > 2) return null
        fun parseGroups(part: String): List<Int>? {
            if (part.isEmpty()) return emptyList()
            val tokens = part.split(':')
            val groups = ArrayList<Int>(tokens.size)
            tokens.forEach { token ->
                if (token.isEmpty() || token.length > 4) return null
                val value = token.toIntOrNull(16) ?: return null
                groups.add(value)
            }
            return groups
        }
        val left = parseGroups(doubleColonSplit[0]) ?: return null
        if (doubleColonSplit.size == 1) {
            if (left.size != 8) return null
            return left.toIntArray()
        }
        val right = parseGroups(doubleColonSplit[1]) ?: return null
        val zeroCount = 8 - left.size - right.size
        if (zeroCount < 1) return null
        val combined = ArrayList<Int>(8)
        combined.addAll(left)
        repeat(zeroCount) { combined.add(0) }
        combined.addAll(right)
        return combined.toIntArray()
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Transfer queue engine
// ────────────────────────────────────────────────────────────────────────────

/**
 * LAN-only spatial file-drop queue between Mac / Linux / Windows / Phone and
 * the XREAL Aura Compute Puck.
 *
 * Transfers are processed chunk-by-chunk via [advanceTransfer] so callers can
 * drive real socket I/O or deterministic tests. Every chunk is checked against
 * the SHA-256 manifest and the completed file is verified against the full
 * digest before transitioning to [FileDropTransferStatus.COMPLETED].
 */
class SpatialFileDropShareEngine(
    private val policy: FileDropSharePolicy = FileDropSharePolicy(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private data class Entry(
        var state: FileDropTransferState,
        var payload: ByteArray,
        var activeElapsedMs: Long = 0L,
        var lastTickMs: Long = 0L,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private var idSequence = 0L

    private val _transfers = MutableStateFlow<List<FileDropTransferState>>(emptyList())
    val transfers: StateFlow<List<FileDropTransferState>> = _transfers.asStateFlow()

    val activeTransfer: FileDropTransferState?
        get() = transfers.value.firstOrNull { it.status == FileDropTransferStatus.TRANSFERRING }

    fun transfer(id: String): FileDropTransferState? = synchronized(lock) {
        entries[id]?.state
    }

    fun enqueueTransfer(
        request: FileDropTransferRequest,
        payload: ByteArray,
    ): FileDropEnqueueResult = synchronized(lock) {
        val peerDecision = FileDropSecurityValidator.validatePeerAddress(
            request.peerAddress,
            policy.allowLoopback,
        )
        if (!peerDecision.allowed) {
            return FileDropEnqueueResult.Rejected(
                FileDropRejectionCode.INVALID_PEER,
                peerDecision.reason ?: "Peer address is not LAN-only",
            )
        }
        val pathDecision = FileDropSecurityValidator.validateRelativePath(request.relativePath)
        if (!pathDecision.allowed) {
            return FileDropEnqueueResult.Rejected(
                FileDropRejectionCode.INVALID_PATH,
                pathDecision.reason ?: "Invalid transfer path",
            )
        }
        val sanitizedPath = request.relativePath.replace('\\', '/')
        val extensionDecision = FileDropSecurityValidator.validateExtension(
            sanitizedPath,
            allowApkOptIn = request.apkOptIn || policy.allowApkOptIn,
        )
        if (!extensionDecision.allowed) {
            return FileDropEnqueueResult.Rejected(
                FileDropRejectionCode.BLOCKED_EXTENSION,
                extensionDecision.reason ?: "Blocked file extension",
            )
        }
        if (request.totalBytes < 0L) {
            return FileDropEnqueueResult.Rejected(
                FileDropRejectionCode.INVALID_SIZE,
                "File size must not be negative",
            )
        }
        val sizeDecision = FileDropSecurityValidator.validateFileSize(
            request.totalBytes,
            policy.maxFileSizeBytes,
        )
        if (!sizeDecision.allowed) {
            return FileDropEnqueueResult.Rejected(
                FileDropRejectionCode.FILE_TOO_LARGE,
                sizeDecision.reason ?: "File exceeds maximum size",
            )
        }
        if (payload.size.toLong() != request.totalBytes) {
            return FileDropEnqueueResult.Rejected(
                FileDropRejectionCode.SIZE_MISMATCH,
                "Declared size ${request.totalBytes} does not match payload size ${payload.size}",
            )
        }
        if (policy.chunkSizeBytes <= 0) {
            return FileDropEnqueueResult.Rejected(
                FileDropRejectionCode.INVALID_POLICY,
                "Chunk size must be positive",
            )
        }
        val explicitId = request.id.trim()
        val resolvedId = if (explicitId.isNotEmpty()) {
            explicitId
        } else {
            var candidate: String
            do {
                idSequence += 1L
                candidate = "drop-$idSequence"
            } while (entries.containsKey(candidate))
            candidate
        }
        if (entries.containsKey(resolvedId)) {
            return FileDropEnqueueResult.Rejected(
                FileDropRejectionCode.DUPLICATE_ID,
                "Transfer '$resolvedId' already exists",
            )
        }
        val computedChunkHashes = FileDropChunkedSha256.chunkHashes(
            payload,
            policy.chunkSizeBytes,
        )
        val expectedChunks = if (request.expectedChunkHashes.isEmpty()) {
            computedChunkHashes
        } else {
            request.expectedChunkHashes.map { it.trim().lowercase() }
        }
        if (expectedChunks.size != computedChunkHashes.size) {
            return FileDropEnqueueResult.Rejected(
                FileDropRejectionCode.INVALID_HASH,
                "Chunk manifest count mismatch: expected ${expectedChunks.size} chunks, " +
                    "payload has ${computedChunkHashes.size}",
            )
        }
        if (expectedChunks.any { !FileDropChunkedSha256.HEX_SHA256_REGEX.matches(it) }) {
            return FileDropEnqueueResult.Rejected(
                FileDropRejectionCode.INVALID_HASH,
                "Chunk hashes must be 64-character lowercase SHA-256 hex",
            )
        }
        val computedSha = FileDropChunkedSha256.sha256Hex(payload)
        val expectedSha = request.expectedSha256.trim().lowercase().ifEmpty { computedSha }
        if (!FileDropChunkedSha256.HEX_SHA256_REGEX.matches(expectedSha)) {
            return FileDropEnqueueResult.Rejected(
                FileDropRejectionCode.INVALID_HASH,
                "Expected SHA-256 must be a 64-character hex digest",
            )
        }
        val now = if (request.createdAtMs > 0L) request.createdAtMs else clock()
        val fileName = sanitizedPath.substringAfterLast('/')
        val state = FileDropTransferState(
            id = resolvedId,
            relativePath = sanitizedPath,
            fileName = fileName,
            sourcePlatform = request.sourcePlatform,
            destinationPlatform = request.destinationPlatform,
            peerAddress = request.peerAddress,
            peerHostName = request.peerHostName.trim(),
            totalBytes = request.totalBytes,
            chunkSizeBytes = policy.chunkSizeBytes,
            totalChunks = computedChunkHashes.size,
            sha256 = expectedSha,
            expectedChunkHashes = expectedChunks,
            status = FileDropTransferStatus.QUEUED,
            createdAtMs = now,
            updatedAtMs = now,
        )
        entries[resolvedId] = Entry(
            state = state,
            payload = payload.copyOf(),
        )
        publishLocked()
        FileDropEnqueueResult.Accepted(resolvedId)
    }

    /**
     * Starts a specific queued transfer. Only one transfer may be actively
     * transferring at a time; pause or finish the active transfer first.
     */
    fun startTransfer(id: String, nowMs: Long = clock()): Boolean = synchronized(lock) {
        val entry = entries[id] ?: return false
        if (entry.state.status != FileDropTransferStatus.QUEUED) return false
        if (hasOtherActiveTransferLocked(id)) return false
        startEntryLocked(entry, nowMs)
        publishLocked()
        true
    }

    /** Starts the oldest queued transfer if no other transfer is active. */
    fun startNextTransfer(nowMs: Long = clock()): FileDropTransferState? = synchronized(lock) {
        if (entries.values.any { it.state.status == FileDropTransferStatus.TRANSFERRING }) {
            return null
        }
        // LinkedHashMap iteration preserves enqueue order (oldest queued first).
        val next = entries.values.firstOrNull {
            it.state.status == FileDropTransferStatus.QUEUED
        } ?: return null
        startEntryLocked(next, nowMs)
        publishLocked()
        next.state
    }

    fun pauseTransfer(id: String): Boolean = synchronized(lock) {
        val entry = entries[id] ?: return false
        if (entry.state.status != FileDropTransferStatus.TRANSFERRING) return false
        entry.state = entry.state.copy(status = FileDropTransferStatus.PAUSED)
        publishLocked()
        true
    }

    fun resumeTransfer(id: String, nowMs: Long = clock()): Boolean = synchronized(lock) {
        val entry = entries[id] ?: return false
        if (entry.state.status != FileDropTransferStatus.PAUSED) return false
        if (hasOtherActiveTransferLocked(id)) return false
        entry.lastTickMs = nowMs
        entry.state = entry.state.copy(
            status = FileDropTransferStatus.TRANSFERRING,
            updatedAtMs = nowMs,
        )
        publishLocked()
        true
    }

    fun cancelTransfer(id: String, nowMs: Long = clock()): Boolean = synchronized(lock) {
        val entry = entries[id] ?: return false
        if (entry.state.isTerminal) return false
        entry.state = entry.state.copy(
            status = FileDropTransferStatus.CANCELLED,
            etaSeconds = null,
            updatedAtMs = nowMs,
        )
        entry.payload = ByteArray(0)
        publishLocked()
        true
    }

    /**
     * Processes and verifies the next chunk of an active transfer, updating
     * throughput and ETA from [nowMs]. On the final chunk this also verifies
     * the full-file SHA-256 and moves the transfer to COMPLETED or FAILED.
     *
     * Returns null for an unknown id, or the unchanged state if the transfer
     * is not currently TRANSFERRING.
     */
    fun advanceTransfer(id: String, nowMs: Long = clock()): FileDropTransferState? =
        synchronized(lock) {
            val entry = entries[id] ?: return null
            val state = entry.state
            if (state.status != FileDropTransferStatus.TRANSFERRING) return state
            val index = state.verifiedChunks
            if (index >= state.totalChunks) {
                verifyAndFinishLocked(entry, nowMs)
                publishLocked()
                return entry.state
            }
            val offset = (index.toLong() * state.chunkSizeBytes.toLong()).toInt()
            val length = minOf(state.chunkSizeBytes, entry.payload.size - offset)
            val actualHash = FileDropChunkedSha256.chunkDigest(entry.payload, offset, length)
            val expectedHash = state.expectedChunkHashes.getOrNull(index)
            if (expectedHash == null || !actualHash.equals(expectedHash, ignoreCase = true)) {
                entry.state = state.copy(
                    status = FileDropTransferStatus.FAILED,
                    failureReason = if (expectedHash == null) {
                        "Missing chunk manifest entry $index"
                    } else {
                        "Chunk $index SHA-256 verification failed"
                    },
                    etaSeconds = null,
                    updatedAtMs = nowMs,
                )
                entry.payload = ByteArray(0)
                publishLocked()
                return entry.state
            }
            val transferred = state.transferredBytes + length
            val verified = state.verifiedChunks + 1
            val delta = (nowMs - entry.lastTickMs).coerceAtLeast(0L)
            entry.activeElapsedMs += delta
            entry.lastTickMs = maxOf(entry.lastTickMs, nowMs)
            val speed = if (entry.activeElapsedMs > 0L) {
                transferred.toDouble() * 1000.0 / entry.activeElapsedMs.toDouble()
            } else {
                0.0
            }
            val remaining = (state.totalBytes - transferred).coerceAtLeast(0L)
            val etaSeconds = when {
                remaining == 0L -> 0L
                speed > 0.0 -> ceil(remaining.toDouble() / speed).toLong()
                else -> null
            }
            entry.state = state.copy(
                transferredBytes = transferred,
                verifiedChunks = verified,
                receivedChunkHashes = state.receivedChunkHashes + actualHash,
                bytesPerSecond = speed,
                etaSeconds = etaSeconds,
                updatedAtMs = nowMs,
            )
            if (verified == state.totalChunks) {
                verifyAndFinishLocked(entry, nowMs)
            }
            publishLocked()
            entry.state
        }

    private fun hasOtherActiveTransferLocked(id: String): Boolean =
        entries.values.any {
            it.state.id != id && it.state.status == FileDropTransferStatus.TRANSFERRING
        }

    private fun startEntryLocked(entry: Entry, nowMs: Long) {
        entry.activeElapsedMs = 0L
        entry.lastTickMs = nowMs
        entry.state = entry.state.copy(
            status = FileDropTransferStatus.TRANSFERRING,
            startedAtMs = nowMs,
            updatedAtMs = nowMs,
        )
        if (entry.state.totalChunks == 0) {
            verifyAndFinishLocked(entry, nowMs)
        }
    }

    private fun verifyAndFinishLocked(entry: Entry, nowMs: Long) {
        entry.state = entry.state.copy(
            status = FileDropTransferStatus.VERIFYING,
            updatedAtMs = nowMs,
        )
        val computed = FileDropChunkedSha256.sha256Hex(entry.payload)
        val matches = computed.equals(entry.state.sha256, ignoreCase = true)
        entry.state = entry.state.copy(
            verifiedSha256 = computed,
            status = if (matches) {
                FileDropTransferStatus.COMPLETED
            } else {
                FileDropTransferStatus.FAILED
            },
            failureReason = if (matches) null else "Full-file SHA-256 verification failed",
            etaSeconds = if (matches) 0L else null,
            completedAtMs = if (matches) nowMs else 0L,
            updatedAtMs = nowMs,
        )
        entry.payload = ByteArray(0)
    }

    private fun publishLocked() {
        _transfers.value = entries.values.map { it.state }
    }
}
