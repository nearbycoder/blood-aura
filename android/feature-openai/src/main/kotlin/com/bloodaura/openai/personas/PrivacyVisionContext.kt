package com.bloodaura.openai.personas

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Base64
import kotlin.math.roundToInt

/** Thrown when a camera frame is rejected by the privacy-first vision contract. */
class VisionPrivacyException(message: String) : IllegalStateException(message)

/**
 * Explicit per-turn camera consent. Both flags must be true for a frame to be
 * attached to an OpenAI Responses API turn:
 *  - [explicitOptIn]: the user explicitly opted in for THIS turn (never sticky);
 *  - [privacyLedAcknowledged]: XREAL Aura's hardware RGB camera privacy LED is
 *    acknowledged as active/lit for the capture.
 */
data class VisionTurnConsent(
    val explicitOptIn: Boolean = false,
    val privacyLedAcknowledged: Boolean = false,
    val turnId: String? = null,
) {
    val isGranted: Boolean get() = explicitOptIn && privacyLedAcknowledged

    companion object {
        val DENIED: VisionTurnConsent = VisionTurnConsent()

        fun granted(turnId: String? = null): VisionTurnConsent =
            VisionTurnConsent(explicitOptIn = true, privacyLedAcknowledged = true, turnId = turnId)
    }
}

/** Raw frame captured from XREAL Aura's high-resolution RGB AI camera. */
data class CameraFrame(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int,
    val capturedAtEpochMs: Long = 0L,
    val metadata: Map<String, String> = emptyMap(),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CameraFrame) return false
        return width == other.width &&
            height == other.height &&
            capturedAtEpochMs == other.capturedAtEpochMs &&
            metadata == other.metadata &&
            jpegBytes.contentEquals(other.jpegBytes)
    }

    override fun hashCode(): Int {
        var result = jpegBytes.contentHashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + capturedAtEpochMs.hashCode()
        result = 31 * result + metadata.hashCode()
        return result
    }
}

/** Sanitized, downscaled camera frame ready to attach to an OpenAI request. */
data class PreparedVisionFrame(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int,
    val originalWidth: Int,
    val originalHeight: Int,
    val mimeType: String = MIME_TYPE_JPEG,
    val capturedAtEpochMs: Long = 0L,
    /** Only privacy-safe allowlisted metadata survives; GPS/EXIF/device IDs are dropped. */
    val metadata: Map<String, String> = emptyMap(),
    val redactedMetadataKeys: Int = 0,
) {
    val wasResized: Boolean get() = width != originalWidth || height != originalHeight

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PreparedVisionFrame) return false
        return width == other.width &&
            height == other.height &&
            originalWidth == other.originalWidth &&
            originalHeight == other.originalHeight &&
            mimeType == other.mimeType &&
            capturedAtEpochMs == other.capturedAtEpochMs &&
            metadata == other.metadata &&
            redactedMetadataKeys == other.redactedMetadataKeys &&
            jpegBytes.contentEquals(other.jpegBytes)
    }

    override fun hashCode(): Int {
        var result = jpegBytes.contentHashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + originalWidth
        result = 31 * result + originalHeight
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + capturedAtEpochMs.hashCode()
        result = 31 * result + metadata.hashCode()
        result = 31 * result + redactedMetadataKeys
        return result
    }

    companion object {
        const val MIME_TYPE_JPEG: String = "image/jpeg"
    }
}

enum class VisionImageDetail(val wireValue: String) {
    AUTO("auto"),
    LOW("low"),
    HIGH("high"),
}

/** Pluggable JPEG downscaler (e.g. Android BitmapFactory on device; trivial fake in tests). */
fun interface VisionImageResizer {
    fun resize(jpegBytes: ByteArray, targetWidth: Int, targetHeight: Int): ByteArray

    companion object {
        /** Default resizer for JVM/contract tests: returns the original JPEG bytes unchanged. */
        fun passthrough(): VisionImageResizer = VisionImageResizer { bytes, _, _ -> bytes }
    }
}

/**
 * Privacy-first RGB camera frame attachment contract for XREAL Aura's
 * high-res AI camera.
 *
 * Guarantees:
 *  1. Explicit per-turn opt-in: frames are rejected unless
 *     [VisionTurnConsent.explicitOptIn] is true.
 *  2. Hardware privacy LED gating: frames are rejected unless
 *     [VisionTurnConsent.privacyLedAcknowledged] is true.
 *  3. Privacy-safe preprocessing: validates the JPEG, downscales so the long
 *     edge is at most [maxDimension], strips EXIF/GPS/device metadata leaving
 *     only a tiny allowlist, and bounds payload size.
 *  4. Responses API formatting: emits clean `input_text` + `input_image`
 *     content blocks with `data:image/jpeg;base64,...` URLs and a `detail` hint.
 */
class PrivacyVisionContext(
    val maxDimension: Int = DEFAULT_MAX_DIMENSION,
    val maxFrameBytes: Int = DEFAULT_MAX_FRAME_BYTES,
    val defaultDetail: VisionImageDetail = VisionImageDetail.AUTO,
    private val resizer: VisionImageResizer = VisionImageResizer.passthrough(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    /**
     * Enforces consent + privacy LED gating and returns a sanitized, resized frame.
     * @throws VisionPrivacyException when consent or privacy LED acknowledgement is missing.
     */
    fun prepareFrame(frame: CameraFrame, consent: VisionTurnConsent): PreparedVisionFrame {
        enforceConsent(consent)
        require(frame.jpegBytes.isNotEmpty()) { "Camera frame is empty." }
        require(frame.width > 0 && frame.height > 0) { "Camera frame dimensions must be positive." }
        require(frame.jpegBytes.size <= maxFrameBytes) {
            "Camera frame exceeds the ${maxFrameBytes}-byte inline limit."
        }
        require(isJpeg(frame.jpegBytes)) { "Camera frame must be a JPEG (RGB camera capture)." }

        val longEdge = maxOf(frame.width, frame.height)
        val targetWidth: Int
        val targetHeight: Int
        val bytes: ByteArray
        if (longEdge > maxDimension) {
            val scale = maxDimension.toDouble() / longEdge.toDouble()
            targetWidth = (frame.width * scale).roundToInt().coerceAtLeast(1)
            targetHeight = (frame.height * scale).roundToInt().coerceAtLeast(1)
            val resized = resizer.resize(frame.jpegBytes, targetWidth, targetHeight)
            require(resized.isNotEmpty()) { "Image resizer returned an empty frame." }
            require(isJpeg(resized)) { "Resized frame must remain a JPEG." }
            require(resized.size <= maxFrameBytes) {
                "Resized frame exceeds the ${maxFrameBytes}-byte inline limit."
            }
            bytes = resized
        } else {
            targetWidth = frame.width
            targetHeight = frame.height
            bytes = frame.jpegBytes
        }

        val safeMetadata = sanitizeMetadata(frame.metadata)
        val redacted = frame.metadata.size - safeMetadata.size

        return PreparedVisionFrame(
            jpegBytes = bytes,
            width = targetWidth,
            height = targetHeight,
            originalWidth = frame.width,
            originalHeight = frame.height,
            capturedAtEpochMs = frame.capturedAtEpochMs,
            metadata = safeMetadata,
            redactedMetadataKeys = redacted,
        )
    }

    /** Prepares every frame in a turn; empty input returns empty without requiring consent. */
    fun prepareTurn(frames: List<CameraFrame>, consent: VisionTurnConsent): List<PreparedVisionFrame> {
        if (frames.isEmpty()) return emptyList()
        enforceConsent(consent)
        return frames.map { prepareFrame(it, consent) }
    }

    /** Builds one OpenAI Responses API `input_image` content block. */
    fun inputImageBlock(
        frame: PreparedVisionFrame,
        detail: VisionImageDetail = defaultDetail,
    ): JsonObject = buildJsonObject {
        put("type", "input_image")
        put("image_url", dataUri(frame))
        put("detail", detail.wireValue)
    }

    /** Convenience: gate + sanitize a raw frame and immediately build its `input_image` block. */
    fun inputImageBlock(
        frame: CameraFrame,
        consent: VisionTurnConsent,
        detail: VisionImageDetail = defaultDetail,
    ): JsonObject = inputImageBlock(prepareFrame(frame, consent), detail)

    /** Base64 data URI for a prepared frame (`data:image/jpeg;base64,...`). */
    fun dataUri(frame: PreparedVisionFrame): String {
        require(frame.jpegBytes.isNotEmpty()) { "Prepared frame is empty." }
        val encoded = Base64.getEncoder().encodeToString(frame.jpegBytes)
        return "data:${frame.mimeType};base64,$encoded"
    }

    /** Builds the Responses API content array: `input_text` followed by `input_image` blocks. */
    fun visionContentBlocks(
        text: String,
        frames: List<PreparedVisionFrame>,
        detail: VisionImageDetail = defaultDetail,
    ): JsonArray = buildJsonArray {
        addJsonObject {
            put("type", "input_text")
            put("text", text)
        }
        frames.forEach { frame ->
            add(inputImageBlock(frame, detail))
        }
    }

    /** Builds a Responses API user `message` item carrying text + sanitized camera frames. */
    fun visionMessageItem(
        text: String,
        frames: List<PreparedVisionFrame>,
        detail: VisionImageDetail = defaultDetail,
    ): JsonObject = buildJsonObject {
        put("type", "message")
        put("role", "user")
        put("content", visionContentBlocks(text, frames, detail))
    }

    /** Full contract path: raw camera frames + per-turn consent -> Responses API user item. */
    fun buildVisionUserItem(
        text: String,
        frames: List<CameraFrame>,
        consent: VisionTurnConsent,
        detail: VisionImageDetail = defaultDetail,
    ): JsonObject {
        val prepared = prepareTurn(frames, consent)
        return visionMessageItem(text, prepared, detail)
    }

    fun consentAwareAudit(consent: VisionTurnConsent, frameCount: Int): VisionAuditRecord =
        VisionAuditRecord(
            timestampMs = clock(),
            turnId = consent.turnId,
            granted = consent.isGranted,
            frameCount = if (consent.isGranted) frameCount else 0,
        )

    private fun enforceConsent(consent: VisionTurnConsent) {
        if (!consent.explicitOptIn) {
            throw VisionPrivacyException(
                "Camera vision requires explicit per-turn user opt-in; no frame was attached.",
            )
        }
        if (!consent.privacyLedAcknowledged) {
            throw VisionPrivacyException(
                "Camera vision blocked: XREAL Aura hardware privacy LED acknowledgement is not active.",
            )
        }
    }

    private fun sanitizeMetadata(raw: Map<String, String>): Map<String, String> {
        if (raw.isEmpty()) return emptyMap()
        val safe = LinkedHashMap<String, String>()
        raw.forEach { (key, value) ->
            val normalizedKey = key.trim().lowercase()
            if (normalizedKey !in SAFE_METADATA_KEYS) return@forEach
            val cleanedValue = value.trim().lowercase()
            if (cleanedValue.matches(SAFE_VALUE_REGEX)) {
                safe[normalizedKey] = cleanedValue
            }
        }
        return safe
    }

    private fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()

    data class VisionAuditRecord(
        val timestampMs: Long,
        val turnId: String?,
        val granted: Boolean,
        val frameCount: Int,
    )

    companion object {
        const val DEFAULT_MAX_DIMENSION: Int = 1280
        const val DEFAULT_MAX_FRAME_BYTES: Int = 4 * 1024 * 1024

        /** Only non-identifying hints may survive metadata redaction. */
        val SAFE_METADATA_KEYS: Set<String> = setOf("orientation")
        private val SAFE_VALUE_REGEX = Regex("[a-z0-9_]{1,16}")
    }
}
