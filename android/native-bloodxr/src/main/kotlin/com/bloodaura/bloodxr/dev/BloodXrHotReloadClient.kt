package com.bloodaura.bloodxr.dev

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.security.MessageDigest
import kotlin.math.pow

/** Constants for the Blood XR LAN hot-reload dev protocol. */
object HotReloadProtocol {
    const val PROTOCOL_VERSION: Int = 1
    const val ABI_VERSION: Int = 1
    const val DEFAULT_PORT: Int = 8765
    const val MAX_WASM_BYTES: Int = 16 * 1024 * 1024
    const val MAX_FRAME_BYTES: Int = MAX_WASM_BYTES + 64 * 1024
    const val RELOAD_TARGET_MS: Int = 200
}

/** Error codes carried in [HotReloadErrorReport.code] for developer CLI diagnostics. */
object HotReloadErrorCodes {
    const val INVALID_ENDPOINT = "INVALID_ENDPOINT"
    const val UNSUPPORTED_SCHEME = "UNSUPPORTED_SCHEME"
    const val CREDENTIALS_NOT_ALLOWED = "CREDENTIALS_NOT_ALLOWED"
    const val IPV6_NOT_ALLOWED = "IPV6_NOT_ALLOWED"
    const val INVALID_PORT = "INVALID_PORT"
    const val HOST_NOT_LAN = "HOST_NOT_LAN"

    const val NOT_CONNECTED = "NOT_CONNECTED"
    const val NOT_RECEIVING = "NOT_RECEIVING"
    const val UNEXPECTED_MESSAGE = "UNEXPECTED_MESSAGE"
    const val WORLD_ID_MISMATCH = "WORLD_ID_MISMATCH"
    const val ABI_VERSION_MISMATCH = "ABI_VERSION_MISMATCH"
    const val PROTOCOL_VERSION_MISMATCH = "PROTOCOL_VERSION_MISMATCH"
    const val PROTOCOL_DECODE_ERROR = "PROTOCOL_DECODE_ERROR"
    const val CONNECTION_FAILED = "CONNECTION_FAILED"
    const val COMPILE_ERROR = "COMPILE_ERROR"
    const val INVALID_BUILD_SEQ = "INVALID_BUILD_SEQ"
    const val STALE_BUILD_SEQ = "STALE_BUILD_SEQ"

    const val BOOT_FAILED = "BOOT_FAILED"
    const val BOOT_RETURNED_NULL_HANDLE = "BOOT_RETURNED_NULL_HANDLE"
    const val BINARY_TOO_LARGE = "BINARY_TOO_LARGE"
    const val INVALID_WORLD_ID = "INVALID_WORLD_ID"
    const val INVALID_WASM_MAGIC = "INVALID_WASM_MAGIC"
}

/** Thrown when a hot-reload wire frame is malformed or exceeds protocol limits. */
class HotReloadProtocolException(message: String) : Exception(message)

/**
 * Wire messages for the Blood XR LAN live hot-reload dev protocol.
 *
 * Frames are length-prefixed binary frames encoded/decoded by [HotReloadWire] so the
 * protocol can run over a plain LAN TCP/WebSocket bridge without serialization plugins.
 */
sealed interface HotReloadMessage {
    data class Hello(
        val worldId: String,
        val abiVersion: Int = HotReloadProtocol.ABI_VERSION,
        val protocolVersion: Int = HotReloadProtocol.PROTOCOL_VERSION,
    ) : HotReloadMessage

    data class BuildStarted(
        val worldId: String,
        val buildSeq: Long,
    ) : HotReloadMessage

    data class BinaryReady(
        val worldId: String,
        val buildSeq: Long,
        val sha256Hex: String,
        val byteSize: Int,
        val chunkCount: Int,
    ) : HotReloadMessage

    data class BinaryChunk(
        val buildSeq: Long,
        val chunkIndex: Int,
        val payload: ByteArray,
    ) : HotReloadMessage {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is BinaryChunk) return false
            return buildSeq == other.buildSeq &&
                chunkIndex == other.chunkIndex &&
                payload.contentEquals(other.payload)
        }

        override fun hashCode(): Int {
            var result = buildSeq.hashCode()
            result = 31 * result + chunkIndex
            result = 31 * result + payload.contentHashCode()
            return result
        }
    }

    data class BuildError(
        val worldId: String,
        val compilerOutput: String,
    ) : HotReloadMessage

    data class Ack(
        val buildSeq: Long,
        val reloadMs: Int,
    ) : HotReloadMessage

    data object Ping : HotReloadMessage
    data object Pong : HotReloadMessage
}

/**
 * Binary wire codec for [HotReloadMessage].
 *
 * Frame layout: 4-byte magic `"BXRH"`, 1-byte message type, 4-byte big-endian payload length,
 * then the type-specific payload. Strings are length-prefixed UTF-8.
 */
object HotReloadWire {
    const val TYPE_HELLO: Int = 1
    const val TYPE_BUILD_STARTED: Int = 2
    const val TYPE_BINARY_READY: Int = 3
    const val TYPE_BINARY_CHUNK: Int = 4
    const val TYPE_BUILD_ERROR: Int = 5
    const val TYPE_ACK: Int = 6
    const val TYPE_PING: Int = 7
    const val TYPE_PONG: Int = 8

    const val HEADER_BYTES: Int = 9
    const val MAX_FRAME_BYTES: Int = HotReloadProtocol.MAX_FRAME_BYTES

    private val MAGIC: ByteArray = byteArrayOf(0x42, 0x58, 0x52, 0x48)

    fun encode(message: HotReloadMessage): ByteArray {
        val payloadBuffer = ByteArrayOutputStream()
        val out = DataOutputStream(payloadBuffer)
        val type: Int
        when (message) {
            is HotReloadMessage.Hello -> {
                type = TYPE_HELLO
                writeString(out, message.worldId)
                out.writeInt(message.abiVersion)
                out.writeInt(message.protocolVersion)
            }
            is HotReloadMessage.BuildStarted -> {
                type = TYPE_BUILD_STARTED
                writeString(out, message.worldId)
                out.writeLong(message.buildSeq)
            }
            is HotReloadMessage.BinaryReady -> {
                type = TYPE_BINARY_READY
                writeString(out, message.worldId)
                out.writeLong(message.buildSeq)
                writeString(out, message.sha256Hex)
                out.writeInt(message.byteSize)
                out.writeInt(message.chunkCount)
            }
            is HotReloadMessage.BinaryChunk -> {
                type = TYPE_BINARY_CHUNK
                out.writeLong(message.buildSeq)
                out.writeInt(message.chunkIndex)
                out.writeInt(message.payload.size)
                out.write(message.payload)
            }
            is HotReloadMessage.BuildError -> {
                type = TYPE_BUILD_ERROR
                writeString(out, message.worldId)
                writeString(out, message.compilerOutput)
            }
            is HotReloadMessage.Ack -> {
                type = TYPE_ACK
                out.writeLong(message.buildSeq)
                out.writeInt(message.reloadMs)
            }
            HotReloadMessage.Ping -> type = TYPE_PING
            HotReloadMessage.Pong -> type = TYPE_PONG
        }
        out.flush()
        val body = payloadBuffer.toByteArray()
        val totalBytes = HEADER_BYTES + body.size
        if (totalBytes > MAX_FRAME_BYTES) {
            throw HotReloadProtocolException(
                "Hot-reload frame is $totalBytes bytes, exceeding the $MAX_FRAME_BYTES byte limit",
            )
        }
        val frame = ByteArray(totalBytes)
        MAGIC.copyInto(frame, 0)
        frame[4] = type.toByte()
        writeInt(frame, 5, body.size)
        body.copyInto(frame, HEADER_BYTES)
        return frame
    }

    fun decode(frame: ByteArray): HotReloadMessage {
        if (frame.size < HEADER_BYTES) {
            throw HotReloadProtocolException(
                "Hot-reload frame is ${frame.size} bytes; minimum header is $HEADER_BYTES bytes",
            )
        }
        for (index in MAGIC.indices) {
            if (frame[index] != MAGIC[index]) {
                throw HotReloadProtocolException("Hot-reload frame has an invalid magic header")
            }
        }
        val type = frame[4].toInt() and 0xFF
        val payloadLength = readInt(frame, 5)
        val maxPayload = MAX_FRAME_BYTES - HEADER_BYTES
        if (payloadLength < 0 || payloadLength > maxPayload) {
            throw HotReloadProtocolException(
                "Hot-reload payload length $payloadLength is outside 0..$maxPayload",
            )
        }
        val actualPayload = frame.size - HEADER_BYTES
        if (payloadLength != actualPayload) {
            throw HotReloadProtocolException(
                "Hot-reload frame declares $payloadLength payload bytes but carries $actualPayload",
            )
        }
        val reader = PayloadReader(frame, HEADER_BYTES, frame.size)
        val message = when (type) {
            TYPE_HELLO -> HotReloadMessage.Hello(
                worldId = reader.readString(),
                abiVersion = reader.readInt(),
                protocolVersion = reader.readInt(),
            )
            TYPE_BUILD_STARTED -> HotReloadMessage.BuildStarted(
                worldId = reader.readString(),
                buildSeq = reader.readLong(),
            )
            TYPE_BINARY_READY -> HotReloadMessage.BinaryReady(
                worldId = reader.readString(),
                buildSeq = reader.readLong(),
                sha256Hex = reader.readString(),
                byteSize = reader.readInt(),
                chunkCount = reader.readInt(),
            )
            TYPE_BINARY_CHUNK -> HotReloadMessage.BinaryChunk(
                buildSeq = reader.readLong(),
                chunkIndex = reader.readInt(),
                payload = reader.readBytes(reader.readInt()),
            )
            TYPE_BUILD_ERROR -> HotReloadMessage.BuildError(
                worldId = reader.readString(),
                compilerOutput = reader.readString(),
            )
            TYPE_ACK -> HotReloadMessage.Ack(
                buildSeq = reader.readLong(),
                reloadMs = reader.readInt(),
            )
            TYPE_PING -> HotReloadMessage.Ping
            TYPE_PONG -> HotReloadMessage.Pong
            else -> throw HotReloadProtocolException("Unknown hot-reload message type $type")
        }
        if (reader.remaining != 0) {
            throw HotReloadProtocolException(
                "Hot-reload message type $type has ${reader.remaining} trailing payload bytes",
            )
        }
        return message
    }

    private fun writeString(out: DataOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FRAME_BYTES) {
            throw HotReloadProtocolException(
                "Hot-reload string field is ${bytes.size} bytes, exceeding $MAX_FRAME_BYTES bytes",
            )
        }
        out.writeInt(bytes.size)
        out.write(bytes)
    }

    private fun writeInt(buffer: ByteArray, offset: Int, value: Int) {
        buffer[offset] = (value ushr 24).toByte()
        buffer[offset + 1] = (value ushr 16).toByte()
        buffer[offset + 2] = (value ushr 8).toByte()
        buffer[offset + 3] = value.toByte()
    }

    private fun readInt(buffer: ByteArray, offset: Int): Int {
        return ((buffer[offset].toInt() and 0xFF) shl 24) or
            ((buffer[offset + 1].toInt() and 0xFF) shl 16) or
            ((buffer[offset + 2].toInt() and 0xFF) shl 8) or
            (buffer[offset + 3].toInt() and 0xFF)
    }

    private class PayloadReader(
        private val bytes: ByteArray,
        private var position: Int,
        private val end: Int,
    ) {
        val remaining: Int get() = end - position

        fun readInt(): Int {
            requireBytes(4)
            val value = ((bytes[position].toInt() and 0xFF) shl 24) or
                ((bytes[position + 1].toInt() and 0xFF) shl 16) or
                ((bytes[position + 2].toInt() and 0xFF) shl 8) or
                (bytes[position + 3].toInt() and 0xFF)
            position += 4
            return value
        }

        fun readLong(): Long {
            requireBytes(8)
            var value = 0L
            repeat(8) {
                value = (value shl 8) or (bytes[position].toLong() and 0xFFL)
                position++
            }
            return value
        }

        fun readString(): String {
            val length = readInt()
            if (length < 0 || length > remaining) {
                throw HotReloadProtocolException(
                    "Hot-reload string length $length exceeds remaining payload ($remaining bytes)",
                )
            }
            val text = String(bytes, position, length, Charsets.UTF_8)
            position += length
            return text
        }

        fun readBytes(length: Int): ByteArray {
            if (length < 0 || length > remaining) {
                throw HotReloadProtocolException(
                    "Hot-reload byte field length $length exceeds remaining payload ($remaining bytes)",
                )
            }
            val result = bytes.copyOfRange(position, position + length)
            position += length
            return result
        }

        private fun requireBytes(count: Int) {
            if (remaining < count) {
                throw HotReloadProtocolException(
                    "Hot-reload payload truncated: needed $count bytes but $remaining remain",
                )
            }
        }
    }
}

/** SHA-256 helper used to verify reassembled WASM before it can be swapped in. */
object HotReloadCrypto {
    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = CharArray(digest.size * 2)
        val alphabet = "0123456789abcdef"
        for (index in digest.indices) {
            val value = digest[index].toInt() and 0xFF
            hex[index * 2] = alphabet[value ushr 4]
            hex[index * 2 + 1] = alphabet[value and 0x0F]
        }
        return String(hex)
    }

    fun isValidSha256Hex(value: String): Boolean {
        if (value.length != 64) return false
        return value.all { char ->
            (char in '0'..'9') || (char in 'a'..'f') || (char in 'A'..'F')
        }
    }
}

/** WASM binary header checks. */
object WasmBinary {
    val MAGIC: ByteArray = byteArrayOf(0x00, 0x61, 0x73, 0x6D) // "\0asm"

    fun hasValidMagic(bytes: ByteArray): Boolean {
        if (bytes.size < MAGIC.size) return false
        for (index in MAGIC.indices) {
            if (bytes[index] != MAGIC[index]) return false
        }
        return true
    }
}

/** Result of validating a resolved LAN endpoint. */
sealed interface LanEndpointResult {
    data class Allowed(val endpoint: LanEndpoint) : LanEndpointResult
    data class Rejected(
        val code: String,
        val reason: String,
        val input: String,
    ) : LanEndpointResult
}

/** A validated private-network hot-reload endpoint. */
data class LanEndpoint(
    val host: String,
    val port: Int,
    val scheme: String? = null,
) {
    val authority: String get() = "$host:$port"

    fun toUri(): String = "${scheme ?: "ws"}://$host:$port"
}

/**
 * Security guard that refuses public-internet hot-reload endpoints.
 *
 * Only `192.168.*`, `10.*`, `172.16-31.*`, `127.0.0.1` and `localhost` are accepted.
 */
object LanEndpointGuard {
    private val ALLOWED_SCHEMES = setOf("ws", "wss", "http", "https")

    fun isLanHost(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase()
        if (host == "localhost") return true
        val octets = parseIpv4(host) ?: return false
        val a = octets[0]
        val b = octets[1]
        val c = octets[2]
        val d = octets[3]
        if (a == 10) return true
        if (a == 192 && b == 168) return true
        if (a == 172 && b in 16..31) return true
        return a == 127 && b == 0 && c == 0 && d == 1
    }

    fun validate(rawEndpoint: String): LanEndpointResult {
        val input = rawEndpoint.trim()
        if (input.isEmpty()) {
            return LanEndpointResult.Rejected(
                HotReloadErrorCodes.INVALID_ENDPOINT,
                "Hot-reload endpoint must not be empty",
                rawEndpoint,
            )
        }
        var rest = input
        var scheme: String? = null
        val schemeIndex = rest.indexOf("://")
        if (schemeIndex >= 0) {
            val candidate = rest.substring(0, schemeIndex).lowercase()
            if (candidate !in ALLOWED_SCHEMES) {
                return LanEndpointResult.Rejected(
                    HotReloadErrorCodes.UNSUPPORTED_SCHEME,
                    "Hot-reload endpoint scheme '$candidate' is not allowed; use ws, wss, http or https",
                    rawEndpoint,
                )
            }
            scheme = candidate
            rest = rest.substring(schemeIndex + 3)
        }
        if (rest.contains('@')) {
            return LanEndpointResult.Rejected(
                HotReloadErrorCodes.CREDENTIALS_NOT_ALLOWED,
                "Hot-reload endpoints must not contain credentials",
                rawEndpoint,
            )
        }
        val authorityEnd = rest.indexOfAny(charArrayOf('/', '?', '#'))
        val authority = if (authorityEnd >= 0) rest.substring(0, authorityEnd) else rest
        if (authority.isEmpty()) {
            return LanEndpointResult.Rejected(
                HotReloadErrorCodes.INVALID_ENDPOINT,
                "Hot-reload endpoint is missing a host",
                rawEndpoint,
            )
        }
        if (authority.startsWith('[') || authority.count { it == ':' } > 1) {
            return LanEndpointResult.Rejected(
                HotReloadErrorCodes.IPV6_NOT_ALLOWED,
                "IPv6 hot-reload endpoints are not supported; use a LAN IPv4 address or localhost",
                rawEndpoint,
            )
        }
        val colonIndex = authority.indexOf(':')
        val host: String
        val port: Int
        if (colonIndex >= 0) {
            host = authority.substring(0, colonIndex)
            val portText = authority.substring(colonIndex + 1)
            if (portText.isEmpty() || portText.length > 5 || !portText.all { it in '0'..'9' }) {
                return LanEndpointResult.Rejected(
                    HotReloadErrorCodes.INVALID_PORT,
                    "Hot-reload endpoint port '$portText' is invalid",
                    rawEndpoint,
                )
            }
            port = portText.toIntOrNull() ?: return LanEndpointResult.Rejected(
                HotReloadErrorCodes.INVALID_PORT,
                "Hot-reload endpoint port '$portText' is invalid",
                rawEndpoint,
            )
            if (port !in 1..65535) {
                return LanEndpointResult.Rejected(
                    HotReloadErrorCodes.INVALID_PORT,
                    "Hot-reload endpoint port $port is outside 1..65535",
                    rawEndpoint,
                )
            }
        } else {
            host = authority
            port = HotReloadProtocol.DEFAULT_PORT
        }
        val normalizedHost = host.trim().lowercase()
        if (normalizedHost.isEmpty()) {
            return LanEndpointResult.Rejected(
                HotReloadErrorCodes.INVALID_ENDPOINT,
                "Hot-reload endpoint is missing a host",
                rawEndpoint,
            )
        }
        if (!isLanHost(normalizedHost)) {
            return LanEndpointResult.Rejected(
                HotReloadErrorCodes.HOST_NOT_LAN,
                "Hot-reload endpoint host '$host' is not a private LAN address or localhost",
                rawEndpoint,
            )
        }
        return LanEndpointResult.Allowed(LanEndpoint(normalizedHost, port, scheme))
    }

    fun parseOrNull(rawEndpoint: String): LanEndpoint? =
        (validate(rawEndpoint) as? LanEndpointResult.Allowed)?.endpoint

    private fun parseIpv4(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = IntArray(4)
        for (index in parts.indices) {
            val part = parts[index]
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
            if (part.length > 1 && part.startsWith('0')) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            octets[index] = value
        }
        return octets
    }
}

/** Why a chunked WASM transfer was rejected. */
enum class ReassemblyErrorCode {
    UNKNOWN_BUILD,
    INVALID_BUILD_SEQ,
    INVALID_METADATA,
    SIZE_LIMIT_EXCEEDED,
    SIZE_MISMATCH,
    INVALID_CHUNK_INDEX,
    EMPTY_CHUNK,
    CONFLICTING_DUPLICATE,
    INVALID_WASM_MAGIC,
    SHA256_MISMATCH,
}

/** Result of feeding metadata or a chunk to [WasmChunkReassembler]. */
sealed interface ReassemblyResult {
    data class Ready(
        val buildSeq: Long,
        val chunkCount: Int,
        val byteSize: Int,
    ) : ReassemblyResult

    data class Progress(
        val buildSeq: Long,
        val chunksReceived: Int,
        val chunkCount: Int,
        val bytesReceived: Int,
    ) : ReassemblyResult

    data class Duplicate(
        val buildSeq: Long,
        val chunkIndex: Int,
        val chunksReceived: Int,
        val chunkCount: Int,
        val bytesReceived: Int,
    ) : ReassemblyResult

    data class Complete(val wasm: ReassembledWasm) : ReassemblyResult

    data class Rejected(
        val code: ReassemblyErrorCode,
        val message: String,
        val buildSeq: Long? = null,
    ) : ReassemblyResult
}

/** A verified, fully reassembled WASM payload handed to the swap stage. */
data class ReassembledWasm(
    val worldId: String,
    val buildSeq: Long,
    val bytes: ByteArray,
    val sha256Hex: String,
) {
    val byteSize: Int get() = bytes.size

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ReassembledWasm) return false
        return worldId == other.worldId &&
            buildSeq == other.buildSeq &&
            sha256Hex == other.sha256Hex &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = worldId.hashCode()
        result = 31 * result + buildSeq.hashCode()
        result = 31 * result + sha256Hex.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

/**
 * Chunked WASM reassembler tolerant of out-of-order and duplicate chunks.
 *
 * Safety properties:
 * - hard 16 MB default binary-size guard (checked at metadata and while accumulating chunks),
 * - duplicate identical chunks are ignored without double-counting,
 * - conflicting duplicate chunks, invalid indices and size overruns abort the build,
 * - WASM `\0asm` magic and SHA-256 digest are verified before [Complete] / [onVerified] fires.
 */
class WasmChunkReassembler(
    private val maxBinaryBytes: Int = HotReloadProtocol.MAX_WASM_BYTES,
    private val digest: (ByteArray) -> String = { HotReloadCrypto.sha256Hex(it) },
) {
    var onVerified: ((ReassembledWasm) -> Unit)? = null

    private class Session(
        val worldId: String,
        val buildSeq: Long,
        val sha256Hex: String,
        val byteSize: Int,
        val chunkCount: Int,
    ) {
        val chunks: MutableMap<Int, ByteArray> = HashMap()
        var bytesReceived: Int = 0
    }

    private var active: Session? = null

    init {
        require(maxBinaryBytes > 0) { "maxBinaryBytes must be positive" }
    }

    val activeBuildSeq: Long?
        @Synchronized get() = active?.buildSeq

    val isActive: Boolean
        @Synchronized get() = active != null

    @Synchronized
    fun begin(ready: HotReloadMessage.BinaryReady): ReassemblyResult {
        active = null
        val buildSeq = ready.buildSeq
        if (buildSeq < 0L) {
            return ReassemblyResult.Rejected(
                ReassemblyErrorCode.INVALID_BUILD_SEQ,
                "Build sequence $buildSeq must not be negative",
                buildSeq,
            )
        }
        if (ready.worldId.isBlank()) {
            return ReassemblyResult.Rejected(
                ReassemblyErrorCode.INVALID_METADATA,
                "BINARY_READY worldId must not be blank",
                buildSeq,
            )
        }
        if (ready.byteSize <= 0) {
            return ReassemblyResult.Rejected(
                ReassemblyErrorCode.INVALID_METADATA,
                "BINARY_READY byteSize must be positive (got ${ready.byteSize})",
                buildSeq,
            )
        }
        if (ready.byteSize > maxBinaryBytes) {
            return ReassemblyResult.Rejected(
                ReassemblyErrorCode.SIZE_LIMIT_EXCEEDED,
                "Declared WASM size ${ready.byteSize} exceeds the $maxBinaryBytes byte limit",
                buildSeq,
            )
        }
        if (ready.chunkCount <= 0) {
            return ReassemblyResult.Rejected(
                ReassemblyErrorCode.INVALID_METADATA,
                "BINARY_READY chunkCount must be positive (got ${ready.chunkCount})",
                buildSeq,
            )
        }
        if (ready.chunkCount > ready.byteSize) {
            return ReassemblyResult.Rejected(
                ReassemblyErrorCode.INVALID_METADATA,
                "chunkCount ${ready.chunkCount} exceeds byteSize ${ready.byteSize}",
                buildSeq,
            )
        }
        if (!HotReloadCrypto.isValidSha256Hex(ready.sha256Hex)) {
            return ReassemblyResult.Rejected(
                ReassemblyErrorCode.INVALID_METADATA,
                "BINARY_READY sha256Hex must be a 64-character hex digest",
                buildSeq,
            )
        }
        active = Session(
            worldId = ready.worldId,
            buildSeq = buildSeq,
            sha256Hex = ready.sha256Hex.lowercase(),
            byteSize = ready.byteSize,
            chunkCount = ready.chunkCount,
        )
        return ReassemblyResult.Ready(buildSeq, ready.chunkCount, ready.byteSize)
    }

    @Synchronized
    fun accept(chunk: HotReloadMessage.BinaryChunk): ReassemblyResult {
        val session = active ?: return ReassemblyResult.Rejected(
            ReassemblyErrorCode.UNKNOWN_BUILD,
            "No active build for chunk buildSeq=${chunk.buildSeq}",
            chunk.buildSeq,
        )
        if (chunk.buildSeq != session.buildSeq) {
            return ReassemblyResult.Rejected(
                ReassemblyErrorCode.UNKNOWN_BUILD,
                "Chunk buildSeq ${chunk.buildSeq} does not match active build ${session.buildSeq}",
                chunk.buildSeq,
            )
        }
        fun abort(code: ReassemblyErrorCode, message: String): ReassemblyResult.Rejected {
            active = null
            return ReassemblyResult.Rejected(code, message, session.buildSeq)
        }

        if (chunk.chunkIndex < 0 || chunk.chunkIndex >= session.chunkCount) {
            return abort(
                ReassemblyErrorCode.INVALID_CHUNK_INDEX,
                "Chunk index ${chunk.chunkIndex} is outside 0 until ${session.chunkCount}",
            )
        }
        if (chunk.payload.isEmpty()) {
            return abort(
                ReassemblyErrorCode.EMPTY_CHUNK,
                "Chunk ${chunk.chunkIndex} has an empty payload",
            )
        }
        val existing = session.chunks[chunk.chunkIndex]
        if (existing != null) {
            if (existing.contentEquals(chunk.payload)) {
                return ReassemblyResult.Duplicate(
                    buildSeq = session.buildSeq,
                    chunkIndex = chunk.chunkIndex,
                    chunksReceived = session.chunks.size,
                    chunkCount = session.chunkCount,
                    bytesReceived = session.bytesReceived,
                )
            }
            return abort(
                ReassemblyErrorCode.CONFLICTING_DUPLICATE,
                "Duplicate chunk ${chunk.chunkIndex} for build ${session.buildSeq} differs from the first copy",
            )
        }
        val newTotal = session.bytesReceived.toLong() + chunk.payload.size.toLong()
        if (newTotal > maxBinaryBytes.toLong()) {
            return abort(
                ReassemblyErrorCode.SIZE_LIMIT_EXCEEDED,
                "Reassembled binary would reach $newTotal bytes, exceeding the $maxBinaryBytes byte limit",
            )
        }
        if (newTotal > session.byteSize.toLong()) {
            return abort(
                ReassemblyErrorCode.SIZE_MISMATCH,
                "Received bytes $newTotal exceed declared byteSize ${session.byteSize}",
            )
        }
        session.chunks[chunk.chunkIndex] = chunk.payload.copyOf()
        session.bytesReceived = newTotal.toInt()
        if (session.chunks.size < session.chunkCount) {
            return ReassemblyResult.Progress(
                buildSeq = session.buildSeq,
                chunksReceived = session.chunks.size,
                chunkCount = session.chunkCount,
                bytesReceived = session.bytesReceived,
            )
        }
        if (session.bytesReceived != session.byteSize) {
            return abort(
                ReassemblyErrorCode.SIZE_MISMATCH,
                "Expected ${session.byteSize} bytes but chunks carried ${session.bytesReceived}",
            )
        }
        val assembled = ByteArray(session.byteSize)
        var offset = 0
        for (index in 0 until session.chunkCount) {
            val part = session.chunks[index] ?: return abort(
                ReassemblyErrorCode.INVALID_CHUNK_INDEX,
                "Chunk $index is missing after all chunks were reported received",
            )
            part.copyInto(assembled, offset)
            offset += part.size
        }
        if (offset != session.byteSize) {
            return abort(
                ReassemblyErrorCode.SIZE_MISMATCH,
                "Assembled $offset bytes but declared byteSize was ${session.byteSize}",
            )
        }
        if (!WasmBinary.hasValidMagic(assembled)) {
            return abort(
                ReassemblyErrorCode.INVALID_WASM_MAGIC,
                "Reassembled binary does not start with the \\0asm WASM magic header",
            )
        }
        val computed = digest(assembled)
        if (!computed.equals(session.sha256Hex, ignoreCase = true)) {
            return abort(
                ReassemblyErrorCode.SHA256_MISMATCH,
                "SHA-256 mismatch for build ${session.buildSeq}: expected ${session.sha256Hex} but computed $computed",
            )
        }
        val wasm = ReassembledWasm(
            worldId = session.worldId,
            buildSeq = session.buildSeq,
            bytes = assembled,
            sha256Hex = session.sha256Hex,
        )
        active = null
        onVerified?.invoke(wasm)
        return ReassemblyResult.Complete(wasm)
    }

    @Synchronized
    fun cancel(buildSeq: Long? = null): Boolean {
        val session = active ?: return false
        if (buildSeq != null && session.buildSeq != buildSeq) return false
        active = null
        return true
    }

    @Synchronized
    fun reset() {
        active = null
    }
}

/** Outcome of booting a pushed WASM through a [BloodXrWorldLoader]. */
sealed interface WorldBootOutcome {
    data class Booted(
        val handle: Long,
        val abiVersion: Int = HotReloadProtocol.ABI_VERSION,
        val detail: String = "",
    ) : WorldBootOutcome

    data class Failed(val reason: String) : WorldBootOutcome
}

/**
 * Native bridge contract used by the atomic swapper to boot `bxr_boot` on a pushed WASM
 * without disturbing the currently running world. [destroy] closes a handle once it is safe.
 */
fun interface BloodXrWorldLoader {
    fun boot(worldId: String, buildSeq: Long, wasm: ByteArray): WorldBootOutcome
    fun destroy(handle: Long) {}
}

/** A currently active, booted world build. */
data class LoadedWorld(
    val worldId: String,
    val buildSeq: Long,
    val handle: Long,
    val abiVersion: Int,
    val sha256Hex: String,
    val byteSize: Int,
    val loadedAtMs: Long,
)

/** Result of the ABI v1 validation step. */
sealed interface AbiValidation {
    data object Valid : AbiValidation
    data class Invalid(val code: String, val message: String) : AbiValidation
}

/** Validates `bxr_boot` output against the bxr.abi v1 contract. */
object AbiV1Validator {
    const val REQUIRED_ABI_VERSION: Int = HotReloadProtocol.ABI_VERSION

    fun validate(booted: WorldBootOutcome.Booted): AbiValidation {
        if (booted.handle == 0L) {
            return AbiValidation.Invalid(
                HotReloadErrorCodes.BOOT_RETURNED_NULL_HANDLE,
                "bxr_boot returned a zero handle",
            )
        }
        if (booted.abiVersion != REQUIRED_ABI_VERSION) {
            return AbiValidation.Invalid(
                HotReloadErrorCodes.ABI_VERSION_MISMATCH,
                "Expected bxr.abi v$REQUIRED_ABI_VERSION but WASM reported v${booted.abiVersion}",
            )
        }
        return AbiValidation.Valid
    }
}

/** Structured error report returned to the developer CLI and surfaced in [HotReloadState.Error]. */
data class HotReloadErrorReport(
    val worldId: String,
    val buildSeq: Long?,
    val stage: HotReloadErrorStage,
    val code: String,
    val message: String,
    val compilerOutput: String? = null,
    val rollbackPerformed: Boolean = false,
    val preservedBuildSeq: Long? = null,
    val failedBuildSeq: Long? = null,
    val reloadMs: Long? = null,
    val timestampMs: Long = 0L,
) {
    /** Deterministic, escaped JSON payload suitable for sending back to the developer CLI. */
    fun toCliJson(): String = buildString {
        append('{')
        append("\"worldId\":\"").append(escapeJson(worldId)).append("\",")
        append("\"stage\":\"").append(stage.name).append("\",")
        append("\"code\":\"").append(escapeJson(code)).append("\",")
        append("\"message\":\"").append(escapeJson(message)).append('"')
        if (buildSeq != null) append(",\"buildSeq\":").append(buildSeq)
        if (compilerOutput != null) {
            append(",\"compilerOutput\":\"").append(escapeJson(compilerOutput)).append('"')
        }
        append(",\"rollbackPerformed\":").append(rollbackPerformed)
        if (preservedBuildSeq != null) append(",\"preservedBuildSeq\":").append(preservedBuildSeq)
        if (failedBuildSeq != null) append(",\"failedBuildSeq\":").append(failedBuildSeq)
        if (reloadMs != null) append(",\"reloadMs\":").append(reloadMs)
        append(",\"timestampMs\":").append(timestampMs)
        append('}')
    }

    /** Wraps this structured report in a `BUILD_ERROR` wire message for the CLI. */
    fun toBuildErrorMessage(): HotReloadMessage.BuildError =
        HotReloadMessage.BuildError(worldId = worldId, compilerOutput = toCliJson())

    private fun escapeJson(value: String): String = buildString(value.length + 8) {
        for (char in value) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (char < ' ') {
                    append("\\u")
                    append(char.code.toString(16).padStart(4, '0'))
                } else {
                    append(char)
                }
            }
        }
    }
}

enum class HotReloadErrorStage {
    ENDPOINT,
    CONNECTION,
    PROTOCOL,
    REASSEMBLY,
    VALIDATION,
    BOOT,
    COMPILE,
    SWAP,
}

/** Atomic swap result: either the new world is active or the previous good world stays running. */
sealed interface HotReloadSwapResult {
    data class Swapped(
        val world: LoadedWorld,
        val previousBuildSeq: Long?,
        val reloadMs: Int,
    ) : HotReloadSwapResult

    data class RolledBack(
        val report: HotReloadErrorReport,
        val preservedWorld: LoadedWorld?,
    ) : HotReloadSwapResult
}

/**
 * Boots a candidate WASM into a fresh handle first, validates bxr.abi v1, and only then
 * activates it and destroys the previous handle. Any failure leaves the previous good world
 * untouched and returns a structured [HotReloadErrorReport].
 */
class AtomicWorldSwapper(
    private val maxBinaryBytes: Int = HotReloadProtocol.MAX_WASM_BYTES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    @Volatile
    var activeWorld: LoadedWorld? = null
        private set

    private val lock = Any()

    init {
        require(maxBinaryBytes > 0) { "maxBinaryBytes must be positive" }
    }

    fun swap(
        worldId: String,
        buildSeq: Long,
        wasm: ByteArray,
        sha256Hex: String,
        loader: BloodXrWorldLoader,
    ): HotReloadSwapResult = synchronized(lock) {
        swapLocked(worldId, buildSeq, wasm, sha256Hex, loader)
    }

    private fun swapLocked(
        worldId: String,
        buildSeq: Long,
        wasm: ByteArray,
        sha256Hex: String,
        loader: BloodXrWorldLoader,
    ): HotReloadSwapResult {
        val startedAt = clockMs()
        val previous = activeWorld

        fun rollback(
            stage: HotReloadErrorStage,
            code: String,
            message: String,
            failedHandle: Long = 0L,
        ): HotReloadSwapResult.RolledBack {
            if (failedHandle != 0L && failedHandle != previous?.handle) {
                runCatching { loader.destroy(failedHandle) }
            }
            val finishedAt = clockMs()
            val elapsedMs = (finishedAt - startedAt).coerceAtLeast(0L)
            val report = HotReloadErrorReport(
                worldId = worldId,
                buildSeq = buildSeq,
                stage = stage,
                code = code,
                message = message,
                compilerOutput = null,
                rollbackPerformed = previous != null,
                preservedBuildSeq = previous?.buildSeq,
                failedBuildSeq = buildSeq,
                reloadMs = elapsedMs,
                timestampMs = finishedAt,
            )
            activeWorld = previous
            return HotReloadSwapResult.RolledBack(report, previous)
        }

        if (worldId.isBlank()) {
            return rollback(
                HotReloadErrorStage.VALIDATION,
                HotReloadErrorCodes.INVALID_WORLD_ID,
                "World id must not be blank before booting a hot-reloaded binary",
            )
        }
        if (wasm.size > maxBinaryBytes) {
            return rollback(
                HotReloadErrorStage.VALIDATION,
                HotReloadErrorCodes.BINARY_TOO_LARGE,
                "WASM binary is ${wasm.size} bytes, exceeding the $maxBinaryBytes byte limit",
            )
        }
        if (!WasmBinary.hasValidMagic(wasm)) {
            return rollback(
                HotReloadErrorStage.VALIDATION,
                HotReloadErrorCodes.INVALID_WASM_MAGIC,
                "WASM binary is missing the \\0asm magic header",
            )
        }
        val outcome = try {
            loader.boot(worldId, buildSeq, wasm)
        } catch (error: Exception) {
            return rollback(
                HotReloadErrorStage.BOOT,
                HotReloadErrorCodes.BOOT_FAILED,
                "bxr_boot failed: ${error.message ?: error::class.java.simpleName}",
            )
        }
        return when (outcome) {
            is WorldBootOutcome.Failed -> rollback(
                HotReloadErrorStage.BOOT,
                HotReloadErrorCodes.BOOT_FAILED,
                outcome.reason.ifBlank { "bxr_boot failed for build $buildSeq" },
            )
            is WorldBootOutcome.Booted -> when (val validation = AbiV1Validator.validate(outcome)) {
                is AbiValidation.Invalid -> rollback(
                    HotReloadErrorStage.VALIDATION,
                    validation.code,
                    validation.message,
                    failedHandle = outcome.handle,
                )
                AbiValidation.Valid -> {
                    val finishedAt = clockMs()
                    val elapsedMs = (finishedAt - startedAt)
                        .coerceAtLeast(0L)
                        .coerceAtMost(Int.MAX_VALUE.toLong())
                        .toInt()
                    val world = LoadedWorld(
                        worldId = worldId,
                        buildSeq = buildSeq,
                        handle = outcome.handle,
                        abiVersion = outcome.abiVersion,
                        sha256Hex = sha256Hex,
                        byteSize = wasm.size,
                        loadedAtMs = finishedAt,
                    )
                    activeWorld = world
                    if (previous != null && previous.handle != world.handle) {
                        runCatching { loader.destroy(previous.handle) }
                    }
                    HotReloadSwapResult.Swapped(
                        world = world,
                        previousBuildSeq = previous?.buildSeq,
                        reloadMs = elapsedMs,
                    )
                }
            }
        }
    }
}

/** Exponential reconnect policy: 500ms -> 1000ms -> 2000ms -> 4000ms -> 8000ms (capped). */
data class ReconnectBackoffPolicy(
    val initialDelayMs: Long = 500L,
    val maxDelayMs: Long = 8000L,
    val multiplier: Double = 2.0,
) {
    init {
        require(initialDelayMs > 0L) { "initialDelayMs must be positive" }
        require(maxDelayMs >= initialDelayMs) { "maxDelayMs must be >= initialDelayMs" }
        require(multiplier.isFinite() && multiplier >= 1.0) { "multiplier must be finite and >= 1.0" }
    }

    fun delayForAttempt(attempt: Int): Long {
        require(attempt >= 0) { "attempt must not be negative" }
        if (multiplier == 1.0) return initialDelayMs
        val raw = initialDelayMs.toDouble() * multiplier.pow(attempt.toDouble())
        if (!raw.isFinite() || raw >= maxDelayMs.toDouble()) return maxDelayMs
        return raw.toLong().coerceIn(initialDelayMs, maxDelayMs)
    }
}

/** Stateful backoff controller used by [BloodXrHotReloadClient]. */
class ExponentialBackoff(
    private val policy: ReconnectBackoffPolicy = ReconnectBackoffPolicy(),
) {
    var attempt: Int = 0
        private set

    val nextDelayMs: Long get() = policy.delayForAttempt(attempt)

    fun nextDelay(): Long {
        val delay = policy.delayForAttempt(attempt)
        if (attempt < Int.MAX_VALUE) attempt++
        return delay
    }

    fun reset() {
        attempt = 0
    }
}

enum class HotReloadPhase {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECEIVING,
    SWAPPING,
    ERROR,
}

/** Observable connection/swapper state exposed by [BloodXrHotReloadClient.state]. */
sealed interface HotReloadState {
    val phase: HotReloadPhase

    data object Disconnected : HotReloadState {
        override val phase: HotReloadPhase get() = HotReloadPhase.DISCONNECTED
    }

    data class Connecting(
        val endpoint: LanEndpoint,
        val attempt: Int,
        val requestedAtMs: Long,
    ) : HotReloadState {
        override val phase: HotReloadPhase get() = HotReloadPhase.CONNECTING
    }

    data class Connected(
        val endpoint: LanEndpoint,
        val worldId: String,
        val abiVersion: Int,
        val protocolVersion: Int,
        val connectedAtMs: Long,
    ) : HotReloadState {
        override val phase: HotReloadPhase get() = HotReloadPhase.CONNECTED
    }

    data class Receiving(
        val endpoint: LanEndpoint,
        val worldId: String,
        val buildSeq: Long,
        val chunksReceived: Int,
        val chunkCount: Int,
        val bytesReceived: Int,
        val byteSize: Int,
    ) : HotReloadState {
        override val phase: HotReloadPhase get() = HotReloadPhase.RECEIVING
    }

    data class Swapping(
        val endpoint: LanEndpoint,
        val worldId: String,
        val buildSeq: Long,
        val byteSize: Int,
    ) : HotReloadState {
        override val phase: HotReloadPhase get() = HotReloadPhase.SWAPPING
    }

    data class Error(
        val report: HotReloadErrorReport,
        val retryScheduled: Boolean,
        val retryDelayMs: Long?,
        val attempt: Int,
    ) : HotReloadState {
        override val phase: HotReloadPhase get() = HotReloadPhase.ERROR
    }
}

/** Outbound frame sink; production transports write frames to a LAN socket/WebSocket bridge. */
fun interface HotReloadFrameSink {
    fun send(frame: ByteArray)
}

/** Static configuration for [BloodXrHotReloadClient]. */
data class HotReloadClientConfig(
    val worldId: String = "aura-hub",
    val abiVersion: Int = HotReloadProtocol.ABI_VERSION,
    val protocolVersion: Int = HotReloadProtocol.PROTOCOL_VERSION,
    val maxBinaryBytes: Int = HotReloadProtocol.MAX_WASM_BYTES,
    val reconnect: ReconnectBackoffPolicy = ReconnectBackoffPolicy(),
) {
    init {
        require(worldId.isNotBlank()) { "worldId must not be blank" }
        require(abiVersion > 0) { "abiVersion must be positive" }
        require(protocolVersion > 0) { "protocolVersion must be positive" }
        require(maxBinaryBytes > 0) { "maxBinaryBytes must be positive" }
    }
}

/**
 * Blood XR LAN live hot-reload client.
 *
 * Drives the connection state machine
 * `DISCONNECTED -> CONNECTING -> CONNECTED -> RECEIVING -> SWAPPING -> ERROR`,
 * rejects non-LAN endpoints, reassembles chunked WASM safely, atomically swaps worlds with
 * rollback on bad `bxr_boot`/ABI v1, and emits `ACK(buildSeq, reloadMs)` or structured
 * [HotReloadErrorReport]s for the developer CLI.
 */
class BloodXrHotReloadClient(
    private val config: HotReloadClientConfig = HotReloadClientConfig(),
    private val worldLoader: BloodXrWorldLoader = BloodXrWorldLoader { _, _, _ ->
        WorldBootOutcome.Failed("No Blood XR world loader configured")
    },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sink: HotReloadFrameSink = HotReloadFrameSink { },
    private val reassembler: WasmChunkReassembler = WasmChunkReassembler(config.maxBinaryBytes),
    private val swapper: AtomicWorldSwapper = AtomicWorldSwapper(config.maxBinaryBytes, clockMs),
    private val backoff: ExponentialBackoff = ExponentialBackoff(config.reconnect),
) : Closeable {

    private val _state = MutableStateFlow<HotReloadState>(HotReloadState.Disconnected)

    /** Observable connection and swap state. */
    val state: StateFlow<HotReloadState> = _state.asStateFlow()

    private val _lastError = MutableStateFlow<HotReloadErrorReport?>(null)

    /** Most recent structured error report, cleared when a new build succeeds. */
    val lastError: StateFlow<HotReloadErrorReport?> = _lastError.asStateFlow()

    /** Invoked on every structured error for forwarding to the developer CLI. */
    @Volatile
    var onErrorReport: ((HotReloadErrorReport) -> Unit)? = null

    /** Last validated endpoint, retained for reconnect retries until [disconnect]. */
    @Volatile
    var lastEndpoint: LanEndpoint? = null
        private set

    /** Timestamp of the most recent PONG, or null if none received since construction. */
    @Volatile
    var lastPongAtMs: Long? = null
        private set

    /** Currently running good world; unchanged across failed reloads. */
    val activeWorld: LoadedWorld? get() = swapper.activeWorld

    /** Number of consecutive failed connection attempts tracked by the backoff controller. */
    val reconnectAttempt: Int get() = backoff.attempt

    private var connectedAtMs: Long? = null
    private var currentBuildSeq: Long? = null
    private var buildStartedAtMs: Long? = null

    /**
     * Validates the endpoint with [LanEndpointGuard] and enters `CONNECTING`.
     * Public-internet endpoints are refused and produce an `ENDPOINT` error report.
     */
    @Synchronized
    fun connect(endpointInput: String, nowMs: Long = clockMs()): Boolean {
        return when (val result = LanEndpointGuard.validate(endpointInput)) {
            is LanEndpointResult.Rejected -> {
                val report = createReport(
                    stage = HotReloadErrorStage.ENDPOINT,
                    code = result.code,
                    message = result.reason,
                    buildSeq = null,
                    rollbackPerformed = swapper.activeWorld != null,
                    failedBuildSeq = null,
                    nowMs = nowMs,
                )
                transitionToError(report, retryScheduled = false, retryDelayMs = null)
                false
            }
            is LanEndpointResult.Allowed -> {
                if (_state.value.phase == HotReloadPhase.DISCONNECTED) {
                    backoff.reset()
                }
                lastEndpoint = result.endpoint
                connectedAtMs = null
                reassembler.cancel()
                resetBuildTracking()
                _lastError.value = null
                _state.value = HotReloadState.Connecting(
                    endpoint = result.endpoint,
                    attempt = backoff.attempt,
                    requestedAtMs = nowMs,
                )
                true
            }
        }
    }

    /** Completes the transport handshake and emits `HELLO(worldId, abiVersion, protocolVersion)`. */
    @Synchronized
    fun onTransportConnected(nowMs: Long = clockMs()): Boolean {
        val current = _state.value
        if (current !is HotReloadState.Connecting) return false
        backoff.reset()
        connectedAtMs = nowMs
        _state.value = HotReloadState.Connected(
            endpoint = current.endpoint,
            worldId = config.worldId,
            abiVersion = config.abiVersion,
            protocolVersion = config.protocolVersion,
            connectedAtMs = nowMs,
        )
        sendMessage(
            HotReloadMessage.Hello(
                worldId = config.worldId,
                abiVersion = config.abiVersion,
                protocolVersion = config.protocolVersion,
            ),
        )
        return true
    }

    /** Records a connection failure, schedules the next exponential backoff delay and returns it. */
    @Synchronized
    fun onConnectionFailed(reason: String, nowMs: Long = clockMs()): Long {
        val delayMs = backoff.nextDelay()
        connectedAtMs = null
        reassembler.cancel()
        resetBuildTracking()
        val report = createReport(
            stage = HotReloadErrorStage.CONNECTION,
            code = HotReloadErrorCodes.CONNECTION_FAILED,
            message = reason.ifBlank { "Hot-reload connection failed" },
            buildSeq = null,
            rollbackPerformed = swapper.activeWorld != null,
            failedBuildSeq = null,
            nowMs = nowMs,
        )
        transitionToError(report, retryScheduled = true, retryDelayMs = delayMs)
        return delayMs
    }

    /** Handles an unexpected transport drop by scheduling a backoff reconnect. */
    @Synchronized
    fun onConnectionLost(reason: String = "Hot-reload transport closed", nowMs: Long = clockMs()): Long {
        return onConnectionFailed(reason, nowMs)
    }

    /** Re-enters `CONNECTING` from `ERROR` using the retained LAN endpoint. */
    @Synchronized
    fun retry(nowMs: Long = clockMs()): Boolean {
        if (_state.value.phase != HotReloadPhase.ERROR) return false
        val endpoint = lastEndpoint ?: return false
        reassembler.cancel()
        resetBuildTracking()
        _state.value = HotReloadState.Connecting(
            endpoint = endpoint,
            attempt = backoff.attempt,
            requestedAtMs = nowMs,
        )
        return true
    }

    /** Closes the logical session and returns to `DISCONNECTED` without touching the active world. */
    @Synchronized
    fun disconnect() {
        reassembler.cancel()
        resetBuildTracking()
        lastEndpoint = null
        connectedAtMs = null
        backoff.reset()
        _state.value = HotReloadState.Disconnected
    }

    /** Decodes one wire frame and processes it; malformed frames yield a protocol error report. */
    fun onFrameReceived(frame: ByteArray): HotReloadErrorReport? {
        return try {
            handleMessage(HotReloadWire.decode(frame))
        } catch (error: HotReloadProtocolException) {
            synchronized(this) {
                val report = createReport(
                    stage = HotReloadErrorStage.PROTOCOL,
                    code = HotReloadErrorCodes.PROTOCOL_DECODE_ERROR,
                    message = error.message ?: "Malformed hot-reload frame",
                    buildSeq = currentBuildSeq,
                    nowMs = clockMs(),
                )
                transitionToError(report, retryScheduled = false, retryDelayMs = null)
                report
            }
        }
    }

    /**
     * Processes one inbound wire message.
     *
     * Returns null on success (including swap success, where `ACK` is emitted), or a structured
     * [HotReloadErrorReport] when the message caused an error/rollback.
     */
    @Synchronized
    fun handleMessage(
        message: HotReloadMessage,
        nowMs: Long = clockMs(),
    ): HotReloadErrorReport? {
        return when (message) {
            is HotReloadMessage.Hello -> handleHello(message, nowMs)
            is HotReloadMessage.BuildStarted -> handleBuildStarted(message, nowMs)
            is HotReloadMessage.BinaryReady -> handleBinaryReady(message, nowMs)
            is HotReloadMessage.BinaryChunk -> handleBinaryChunk(message, nowMs)
            is HotReloadMessage.BuildError -> handleBuildError(message, nowMs)
            is HotReloadMessage.Ack -> null
            HotReloadMessage.Ping -> {
                sendMessage(HotReloadMessage.Pong)
                null
            }
            HotReloadMessage.Pong -> {
                lastPongAtMs = nowMs
                null
            }
        }
    }

    override fun close() {
        disconnect()
    }

    private fun handleHello(message: HotReloadMessage.Hello, nowMs: Long): HotReloadErrorReport? {
        if (message.worldId != config.worldId) {
            return protocolFailure(
                code = HotReloadErrorCodes.WORLD_ID_MISMATCH,
                message = "HELLO worldId '${message.worldId}' does not match '${config.worldId}'",
                nowMs = nowMs,
            )
        }
        if (message.abiVersion != config.abiVersion) {
            return protocolFailure(
                code = HotReloadErrorCodes.ABI_VERSION_MISMATCH,
                message = "Remote ABI v${message.abiVersion} does not match required v${config.abiVersion}",
                nowMs = nowMs,
            )
        }
        if (message.protocolVersion != config.protocolVersion) {
            return protocolFailure(
                code = HotReloadErrorCodes.PROTOCOL_VERSION_MISMATCH,
                message = "Remote protocol v${message.protocolVersion} does not match v${config.protocolVersion}",
                nowMs = nowMs,
            )
        }
        return null
    }

    private fun handleBuildStarted(message: HotReloadMessage.BuildStarted, nowMs: Long): HotReloadErrorReport? {
        val endpoint = sessionEndpointForBuild(nowMs) ?: return lastError.value
        if (message.worldId != config.worldId) {
            return protocolFailure(
                code = HotReloadErrorCodes.WORLD_ID_MISMATCH,
                message = "BUILD_STARTED worldId '${message.worldId}' does not match '${config.worldId}'",
                buildSeq = message.buildSeq,
                nowMs = nowMs,
            )
        }
        if (message.buildSeq < 0L) {
            return protocolFailure(
                code = HotReloadErrorCodes.INVALID_BUILD_SEQ,
                message = "BUILD_STARTED buildSeq ${message.buildSeq} must not be negative",
                buildSeq = message.buildSeq,
                nowMs = nowMs,
            )
        }
        val previousSeq = currentBuildSeq
        if (previousSeq != null && message.buildSeq < previousSeq) {
            return protocolFailure(
                code = HotReloadErrorCodes.STALE_BUILD_SEQ,
                message = "BUILD_STARTED buildSeq ${message.buildSeq} is older than already seen build $previousSeq",
                buildSeq = message.buildSeq,
                nowMs = nowMs,
            )
        }
        reassembler.cancel()
        currentBuildSeq = message.buildSeq
        buildStartedAtMs = nowMs
        _lastError.value = null
        connectedAtMs = connectedAtMs ?: nowMs
        _state.value = HotReloadState.Connected(
            endpoint = endpoint,
            worldId = config.worldId,
            abiVersion = config.abiVersion,
            protocolVersion = config.protocolVersion,
            connectedAtMs = connectedAtMs ?: nowMs,
        )
        return null
    }

    private fun handleBinaryReady(message: HotReloadMessage.BinaryReady, nowMs: Long): HotReloadErrorReport? {
        val endpoint = sessionEndpointForBuild(nowMs) ?: return lastError.value
        if (message.worldId != config.worldId) {
            return protocolFailure(
                code = HotReloadErrorCodes.WORLD_ID_MISMATCH,
                message = "BINARY_READY worldId '${message.worldId}' does not match '${config.worldId}'",
                buildSeq = message.buildSeq,
                nowMs = nowMs,
            )
        }
        if (message.buildSeq < 0L) {
            return protocolFailure(
                code = HotReloadErrorCodes.INVALID_BUILD_SEQ,
                message = "BINARY_READY buildSeq ${message.buildSeq} must not be negative",
                buildSeq = message.buildSeq,
                nowMs = nowMs,
            )
        }
        val lastSeq = currentBuildSeq
        if (lastSeq != null && message.buildSeq < lastSeq) {
            return protocolFailure(
                code = HotReloadErrorCodes.STALE_BUILD_SEQ,
                message = "BINARY_READY buildSeq ${message.buildSeq} is older than already seen build $lastSeq",
                buildSeq = message.buildSeq,
                nowMs = nowMs,
            )
        }
        val started = reassembler.begin(message)
        if (started is ReassemblyResult.Rejected) {
            val report = createReport(
                stage = HotReloadErrorStage.REASSEMBLY,
                code = started.code.name,
                message = started.message,
                buildSeq = message.buildSeq,
                failedBuildSeq = message.buildSeq,
                nowMs = nowMs,
            )
            transitionToError(report, retryScheduled = false, retryDelayMs = null)
            return report
        }
        currentBuildSeq = message.buildSeq
        if (buildStartedAtMs == null) buildStartedAtMs = nowMs
        _state.value = HotReloadState.Receiving(
            endpoint = endpoint,
            worldId = config.worldId,
            buildSeq = message.buildSeq,
            chunksReceived = 0,
            chunkCount = message.chunkCount,
            bytesReceived = 0,
            byteSize = message.byteSize,
        )
        return null
    }

    private fun handleBinaryChunk(message: HotReloadMessage.BinaryChunk, nowMs: Long): HotReloadErrorReport? {
        val current = _state.value
        if (current !is HotReloadState.Receiving) {
            return protocolFailure(
                code = HotReloadErrorCodes.NOT_RECEIVING,
                message = "BINARY_CHUNK arrived while state was ${current.phase}",
                buildSeq = message.buildSeq,
                nowMs = nowMs,
            )
        }
        return when (val result = reassembler.accept(message)) {
            is ReassemblyResult.Progress -> {
                _state.value = current.copy(
                    chunksReceived = result.chunksReceived,
                    bytesReceived = result.bytesReceived,
                )
                null
            }
            is ReassemblyResult.Duplicate -> null
            is ReassemblyResult.Complete -> completeSwap(current, result.wasm)
            is ReassemblyResult.Rejected -> {
                val report = createReport(
                    stage = HotReloadErrorStage.REASSEMBLY,
                    code = result.code.name,
                    message = result.message,
                    buildSeq = message.buildSeq,
                    failedBuildSeq = message.buildSeq,
                    nowMs = nowMs,
                )
                transitionToError(report, retryScheduled = false, retryDelayMs = null)
                report
            }
            is ReassemblyResult.Ready -> null
        }
    }

    private fun completeSwap(receiving: HotReloadState.Receiving, wasm: ReassembledWasm): HotReloadErrorReport? {
        _state.value = HotReloadState.Swapping(
            endpoint = receiving.endpoint,
            worldId = receiving.worldId,
            buildSeq = wasm.buildSeq,
            byteSize = wasm.byteSize,
        )
        return when (
            val result = swapper.swap(
                worldId = config.worldId,
                buildSeq = wasm.buildSeq,
                wasm = wasm.bytes,
                sha256Hex = wasm.sha256Hex,
                loader = worldLoader,
            )
        ) {
            is HotReloadSwapResult.Swapped -> {
                val finishedAt = clockMs()
                val startedAt = buildStartedAtMs ?: finishedAt
                val totalReloadMs = (finishedAt - startedAt)
                    .coerceAtLeast(0L)
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
                val connectedAt = connectedAtMs ?: finishedAt
                currentBuildSeq = wasm.buildSeq
                buildStartedAtMs = null
                _lastError.value = null
                _state.value = HotReloadState.Connected(
                    endpoint = receiving.endpoint,
                    worldId = config.worldId,
                    abiVersion = config.abiVersion,
                    protocolVersion = config.protocolVersion,
                    connectedAtMs = connectedAt,
                )
                sendMessage(HotReloadMessage.Ack(buildSeq = wasm.buildSeq, reloadMs = totalReloadMs))
                null
            }
            is HotReloadSwapResult.RolledBack -> {
                val report = result.report
                buildStartedAtMs = null
                transitionToError(report, retryScheduled = false, retryDelayMs = null)
                report
            }
        }
    }

    private fun handleBuildError(message: HotReloadMessage.BuildError, nowMs: Long): HotReloadErrorReport? {
        if (message.worldId != config.worldId) {
            return protocolFailure(
                code = HotReloadErrorCodes.WORLD_ID_MISMATCH,
                message = "BUILD_ERROR worldId '${message.worldId}' does not match '${config.worldId}'",
                nowMs = nowMs,
            )
        }
        val failedSeq = currentBuildSeq
        reassembler.cancel()
        buildStartedAtMs = null
        val report = HotReloadErrorReport(
            worldId = config.worldId,
            buildSeq = failedSeq,
            stage = HotReloadErrorStage.COMPILE,
            code = HotReloadErrorCodes.COMPILE_ERROR,
            message = "Blood compiler reported an error for world '${config.worldId}'",
            compilerOutput = message.compilerOutput,
            rollbackPerformed = swapper.activeWorld != null,
            preservedBuildSeq = swapper.activeWorld?.buildSeq,
            failedBuildSeq = failedSeq,
            reloadMs = null,
            timestampMs = nowMs,
        )
        transitionToError(report, retryScheduled = false, retryDelayMs = null)
        return report
    }

    /** Returns the active LAN endpoint if the client can accept build messages, else records an error. */
    private fun sessionEndpointForBuild(nowMs: Long): LanEndpoint? {
        val endpoint = lastEndpoint
        val phase = _state.value.phase
        if (endpoint == null || phase == HotReloadPhase.DISCONNECTED || phase == HotReloadPhase.CONNECTING) {
            protocolFailure(
                code = HotReloadErrorCodes.NOT_CONNECTED,
                message = "Received build message while state was $phase",
                buildSeq = null,
                nowMs = nowMs,
            )
            return null
        }
        if (phase == HotReloadPhase.SWAPPING) {
            protocolFailure(
                code = HotReloadErrorCodes.UNEXPECTED_MESSAGE,
                message = "Received build message while an atomic swap was in progress",
                buildSeq = null,
                nowMs = nowMs,
            )
            return null
        }
        return endpoint
    }

    private fun protocolFailure(
        code: String,
        message: String,
        buildSeq: Long? = currentBuildSeq,
        nowMs: Long = clockMs(),
    ): HotReloadErrorReport {
        val report = createReport(
            stage = HotReloadErrorStage.PROTOCOL,
            code = code,
            message = message,
            buildSeq = buildSeq,
            nowMs = nowMs,
        )
        transitionToError(report, retryScheduled = false, retryDelayMs = null)
        return report
    }

    private fun createReport(
        stage: HotReloadErrorStage,
        code: String,
        message: String,
        buildSeq: Long?,
        nowMs: Long,
        rollbackPerformed: Boolean? = null,
        failedBuildSeq: Long? = buildSeq,
    ): HotReloadErrorReport {
        val active = swapper.activeWorld
        val rolledBack = rollbackPerformed ?: (active != null && failedBuildSeq != null)
        return HotReloadErrorReport(
            worldId = config.worldId,
            buildSeq = buildSeq,
            stage = stage,
            code = code,
            message = message,
            compilerOutput = null,
            rollbackPerformed = rolledBack,
            preservedBuildSeq = active?.buildSeq,
            failedBuildSeq = failedBuildSeq,
            reloadMs = null,
            timestampMs = nowMs,
        )
    }

    private fun transitionToError(
        report: HotReloadErrorReport,
        retryScheduled: Boolean,
        retryDelayMs: Long?,
    ) {
        _state.value = HotReloadState.Error(
            report = report,
            retryScheduled = retryScheduled,
            retryDelayMs = retryDelayMs,
            attempt = backoff.attempt,
        )
        _lastError.value = report
        onErrorReport?.let { callback -> runCatching { callback(report) } }
    }

    private fun resetBuildTracking() {
        currentBuildSeq = null
        buildStartedAtMs = null
    }

    private fun sendMessage(message: HotReloadMessage) {
        sink.send(HotReloadWire.encode(message))
    }
}
