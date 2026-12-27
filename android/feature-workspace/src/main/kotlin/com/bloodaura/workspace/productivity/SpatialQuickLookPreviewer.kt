package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.math.atan
import kotlin.math.tan

/** Supported instant-preview content kinds. */
enum class PreviewKind(val displayName: String) {
    IMAGE("Image"),
    MARKDOWN("Markdown"),
    JSON("JSON"),
    CSV("CSV"),
    CODE("Code"),
    MODEL_3D("3D Model"),
}

/** Supported 3D model container formats for lightweight metadata previews. */
enum class ModelFormat(val extension: String, val displayName: String) {
    GLB("glb", "glTF Binary"),
    GLTF("gltf", "glTF JSON"),
    UNKNOWN("", "3D Model"),
}

/** Ergonomic floating panel bounds computed for a given aspect ratio + distance. */
data class PanelLayout(
    val widthMeters: Float,
    val heightMeters: Float,
    val distanceMeters: Float,
    val aspectRatio: Float,
    val horizontalFovDegrees: Float,
    val verticalFovDegrees: Float,
) {
    /** True when the panel fits within the comfort bounds and the Aura 70° FOV. */
    val withinComfortBounds: Boolean
        get() = horizontalFovDegrees <= SpatialQuickLookPreviewer.COMFORT_MAX_HORIZONTAL_FOV_DEGREES + SpatialQuickLookPreviewer.FOV_TOLERANCE_DEGREES &&
            verticalFovDegrees <= SpatialQuickLookPreviewer.COMFORT_MAX_VERTICAL_FOV_DEGREES + SpatialQuickLookPreviewer.FOV_TOLERANCE_DEGREES &&
            horizontalFovDegrees <= SpatialQuickLookPreviewer.DEVICE_FOV_DEGREES &&
            verticalFovDegrees <= SpatialQuickLookPreviewer.DEVICE_FOV_DEGREES
}

/** A single Markdown heading discovered during preview summarisation. */
data class MarkdownHeading(
    val level: Int,
    val text: String,
    val lineNumber: Int,
)

/** Lightweight Markdown summary used by the spatial QuickLook panel. */
data class MarkdownSummary(
    val headings: List<MarkdownHeading>,
    val wordCount: Int,
    val lineCount: Int,
    val codeBlockCount: Int,
    val linkCount: Int,
)

/** Safe result of pretty-printing a JSON document. */
data class JsonPrettyResult(
    val pretty: String,
    val valid: Boolean,
    val error: String?,
    val keyCount: Int,
    val arrayCount: Int,
    val valueCount: Int,
)

/** Safe CSV preview table (header + bounded data rows). */
data class CsvTable(
    val columns: List<String>,
    val rows: List<List<String>>,
    val delimiter: Char,
    val truncated: Boolean,
    val malformed: Boolean,
)

/** Lightweight metadata extracted from a `.glb` or `.gltf` payload. */
data class Model3DInfo(
    val format: ModelFormat,
    val fileSizeBytes: Long?,
    val metadata: Map<String, String>,
    val valid: Boolean,
    val error: String?,
)

/** Parsed / rendered payload backing a QuickLook entry. */
sealed interface PreviewBody {
    data class Image(
        val widthPx: Int,
        val heightPx: Int,
        val aspectRatio: Float,
        val format: String,
        val dimensionsDetected: Boolean,
    ) : PreviewBody

    data class Markdown(
        val raw: String,
        val summary: MarkdownSummary,
    ) : PreviewBody

    data class Json(
        val pretty: String,
        val valid: Boolean,
        val error: String?,
        val keyCount: Int,
        val arrayCount: Int,
        val valueCount: Int,
    ) : PreviewBody

    data class Csv(val table: CsvTable) : PreviewBody

    data class Code(
        val language: String,
        val lines: List<String>,
        val totalLineCount: Int,
        val truncated: Boolean,
    ) : PreviewBody

    data class Model3D(val info: Model3DInfo) : PreviewBody
}

/** Request passed to [SpatialQuickLookPreviewer.open]. */
data class PreviewRequest(
    val id: String = "",
    val kind: PreviewKind,
    val title: String = "",
    val content: String = "",
    val sourceUri: String? = null,
    val mimeType: String? = null,
    val pixelWidth: Int = 0,
    val pixelHeight: Int = 0,
    val language: String? = null,
    val fileSizeBytes: Long? = null,
    val createdAtMs: Long? = null,
    val distanceMeters: Float? = null,
)

/** One prepared preview held in the QuickLook history stack. */
data class QuickLookEntry(
    val id: String,
    val kind: PreviewKind,
    val title: String,
    val sourceUri: String?,
    val mimeType: String?,
    val createdAtMs: Long,
    val body: PreviewBody,
    val layout: PanelLayout,
    val distanceMeters: Float,
)

/** Immutable snapshot exposed by [SpatialQuickLookPreviewer.state]. */
data class QuickLookState(
    val entries: List<QuickLookEntry> = emptyList(),
    val index: Int = -1,
    val zoom: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f,
) {
    val current: QuickLookEntry? get() = entries.getOrNull(index)
    val isVisible: Boolean get() = current != null
    val historySize: Int get() = entries.size
    val canGoBack: Boolean get() = index > 0
    val canGoForward: Boolean get() = index >= 0 && index < entries.lastIndex

    /** Maximum horizontal pan offset in meters for the current zoom. */
    val maxPanXMeters: Float
        get() {
            val entry = current ?: return 0f
            if (zoom <= 1f) return 0f
            return entry.layout.widthMeters * (zoom - 1f) / 2f
        }

    /** Maximum vertical pan offset in meters for the current zoom. */
    val maxPanYMeters: Float
        get() {
            val entry = current ?: return 0f
            if (zoom <= 1f) return 0f
            return entry.layout.heightMeters * (zoom - 1f) / 2f
        }

    val zoomedWidthMeters: Float get() = (current?.layout?.widthMeters ?: 0f) * zoom
    val zoomedHeightMeters: Float get() = (current?.layout?.heightMeters ?: 0f) * zoom
}

/**
 * Instant floating spatial QuickLook controller (macOS Spacebar QuickLook in 3D).
 *
 * Opens [IMAGE], [MARKDOWN], [JSON], [CSV], [CODE] and [MODEL_3D] previews in an
 * aspect-ratio-preserving floating panel sized inside XREAL Aura's 70° FOV
 * comfort bounds. Supports bounded zoom (`0.5f..4.0f`), pan clamping, safe
 * JSON/CSV parsing and a lightweight preview history stack
 * ([back] / [forward] / [dismiss]).
 *
 * All mutating methods are thread-safe. [clock] and [idGenerator] are
 * injectable for deterministic tests.
 */
class SpatialQuickLookPreviewer(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { "ql-" + UUID.randomUUID().toString().take(8) },
    maxHistory: Int = DEFAULT_MAX_HISTORY,
    private val defaultDistanceMeters: Float = DEFAULT_DISTANCE_METERS,
) {
    private val lock = Any()
    private val historyLimit: Int = maxHistory.coerceAtLeast(1)
    private val preferredDistance: Float = clampDistance(defaultDistanceMeters)

    private val _state = MutableStateFlow(QuickLookState())
    val state: StateFlow<QuickLookState> = _state

    val current: QuickLookEntry? get() = _state.value.current

    // ── Open / history ──────────────────────────────────────────────────────

    /**
     * Opens [request] as the active preview. If a preview with the same non-blank
     * id is currently displayed it is refreshed in place; otherwise forward
     * history is discarded and the new entry is pushed onto the history stack.
     */
    fun open(request: PreviewRequest): QuickLookEntry = synchronized(lock) {
        val currentState = _state.value
        val providedId = request.id.trim()
        val refreshCurrent = providedId.isNotEmpty() && currentState.current?.id == providedId
        val id = providedId.ifEmpty { idGenerator() }
        val entry = buildEntry(request, id)

        if (refreshCurrent) {
            val updatedEntries = currentState.entries.toMutableList()
            updatedEntries[currentState.index] = entry
            _state.value = QuickLookState(entries = updatedEntries, index = currentState.index)
            return entry
        }

        val retained = if (currentState.index in currentState.entries.indices) {
            currentState.entries.take(currentState.index + 1)
        } else {
            emptyList()
        }
        val combined = ArrayList<QuickLookEntry>(retained.size + 1)
        combined.addAll(retained)
        combined.add(entry)
        while (combined.size > historyLimit) {
            combined.removeAt(0)
        }
        _state.value = QuickLookState(entries = combined, index = combined.lastIndex)
        entry
    }

    /** Navigates to the previous preview in history, resetting view transform. */
    fun back(): QuickLookEntry? = synchronized(lock) {
        val snapshot = _state.value
        if (snapshot.index <= 0 || snapshot.index > snapshot.entries.lastIndex) {
            null
        } else {
            val next = snapshot.copy(index = snapshot.index - 1, zoom = 1f, panX = 0f, panY = 0f)
            _state.value = next
            next.current
        }
    }

    /** Navigates to the next preview in history, resetting view transform. */
    fun forward(): QuickLookEntry? = synchronized(lock) {
        val snapshot = _state.value
        if (snapshot.index < 0 || snapshot.index >= snapshot.entries.lastIndex) {
            null
        } else {
            val next = snapshot.copy(index = snapshot.index + 1, zoom = 1f, panX = 0f, panY = 0f)
            _state.value = next
            next.current
        }
    }

    /**
     * Closes the currently displayed preview and removes it from history.
     * The nearest remaining entry becomes current, or the overlay hides when
     * history is empty. Returns the new current entry (or null when hidden).
     */
    fun dismiss(): QuickLookEntry? = synchronized(lock) {
        val snapshot = _state.value
        val idx = snapshot.index
        if (idx !in snapshot.entries.indices) {
            null
        } else {
            val remaining = snapshot.entries.toMutableList()
            remaining.removeAt(idx)
            val newIndex = if (remaining.isEmpty()) -1 else idx.coerceAtMost(remaining.lastIndex)
            val next = QuickLookState(entries = remaining, index = newIndex)
            _state.value = next
            next.current
        }
    }

    /** Clears the entire preview history and hides the overlay. */
    fun closeAll() {
        synchronized(lock) {
            _state.value = QuickLookState()
        }
    }

    // ── Zoom / pan ──────────────────────────────────────────────────────────

    /** Sets zoom clamped to [MIN_ZOOM]..[MAX_ZOOM], re-clamping any existing pan. */
    fun setZoom(value: Float): Float = synchronized(lock) {
        val snapshot = _state.value
        val target = if (value.isNaN()) snapshot.zoom else value.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val entry = snapshot.current
        val panX: Float
        val panY: Float
        if (entry == null || target <= 1f) {
            panX = 0f
            panY = 0f
        } else {
            val maxX = entry.layout.widthMeters * (target - 1f) / 2f
            val maxY = entry.layout.heightMeters * (target - 1f) / 2f
            panX = snapshot.panX.coerceIn(-maxX, maxX)
            panY = snapshot.panY.coerceIn(-maxY, maxY)
        }
        _state.value = snapshot.copy(zoom = target, panX = panX, panY = panY)
        target
    }

    /** Adjusts zoom by [delta], clamped to [MIN_ZOOM]..[MAX_ZOOM]. */
    fun zoomBy(delta: Float): Float = synchronized(lock) {
        val safeDelta = if (delta.isFinite()) delta else 0f
        val snapshot = _state.value
        setZoom(snapshot.zoom + safeDelta)
    }

    /** Sets the pan offset in meters, clamped to the current zoomed overflow. */
    fun setPan(x: Float, y: Float) {
        synchronized(lock) {
            val snapshot = _state.value
            if (snapshot.current == null) return
            val maxX = snapshot.maxPanXMeters
            val maxY = snapshot.maxPanYMeters
            val nx = if (x.isFinite()) x.coerceIn(-maxX, maxX) else 0f
            val ny = if (y.isFinite()) y.coerceIn(-maxY, maxY) else 0f
            _state.value = snapshot.copy(panX = nx, panY = ny)
        }
    }

    /** Pans by [dx], [dy] meters, clamped to the current zoomed overflow. */
    fun panBy(dx: Float, dy: Float) {
        synchronized(lock) {
            val snapshot = _state.value
            if (snapshot.current == null) return
            val safeDx = if (dx.isFinite()) dx else 0f
            val safeDy = if (dy.isFinite()) dy else 0f
            val maxX = snapshot.maxPanXMeters
            val maxY = snapshot.maxPanYMeters
            val nx = (snapshot.panX + safeDx).coerceIn(-maxX, maxX)
            val ny = (snapshot.panY + safeDy).coerceIn(-maxY, maxY)
            _state.value = snapshot.copy(panX = nx, panY = ny)
        }
    }

    /** Resets zoom to 1x and pan to the panel center. */
    fun resetView() {
        synchronized(lock) {
            val snapshot = _state.value
            _state.value = snapshot.copy(zoom = 1f, panX = 0f, panY = 0f)
        }
    }

    /**
     * Repositions the current floating panel at [distanceMeters], recomputing
     * the ergonomic layout while preserving texture aspect ratio and clamping pan.
     */
    fun reposition(distanceMeters: Float): QuickLookEntry? = synchronized(lock) {
        val snapshot = _state.value
        val entry = snapshot.current
        if (entry == null || snapshot.index !in snapshot.entries.indices) {
            null
        } else {
            val layout = computePanelLayout(entry.layout.aspectRatio, distanceMeters)
            val updatedEntry = entry.copy(layout = layout, distanceMeters = layout.distanceMeters)
            val updatedEntries = snapshot.entries.toMutableList()
            updatedEntries[snapshot.index] = updatedEntry
            val maxX = if (snapshot.zoom > 1f) layout.widthMeters * (snapshot.zoom - 1f) / 2f else 0f
            val maxY = if (snapshot.zoom > 1f) layout.heightMeters * (snapshot.zoom - 1f) / 2f else 0f
            _state.value = snapshot.copy(
                entries = updatedEntries,
                panX = snapshot.panX.coerceIn(-maxX, maxX),
                panY = snapshot.panY.coerceIn(-maxY, maxY),
            )
            updatedEntry
        }
    }

    // ── Entry construction ──────────────────────────────────────────────────

    private fun buildEntry(request: PreviewRequest, id: String): QuickLookEntry {
        val body: PreviewBody = when (request.kind) {
            PreviewKind.IMAGE -> buildImageBody(request)
            PreviewKind.MARKDOWN -> {
                val summary = summarizeMarkdown(request.content)
                PreviewBody.Markdown(raw = request.content, summary = summary)
            }
            PreviewKind.JSON -> {
                val parsed = prettyPrintJson(request.content)
                PreviewBody.Json(
                    pretty = parsed.pretty,
                    valid = parsed.valid,
                    error = parsed.error,
                    keyCount = parsed.keyCount,
                    arrayCount = parsed.arrayCount,
                    valueCount = parsed.valueCount,
                )
            }
            PreviewKind.CSV -> PreviewBody.Csv(parseCsv(request.content))
            PreviewKind.CODE -> buildCodeBody(request)
            PreviewKind.MODEL_3D -> {
                val fileName = request.sourceUri ?: request.title
                val info = parseModel3D(
                    fileName = fileName,
                    mimeType = request.mimeType,
                    content = request.content,
                    declaredSizeBytes = request.fileSizeBytes,
                )
                PreviewBody.Model3D(info)
            }
        }

        val aspect = when (body) {
            is PreviewBody.Image -> body.aspectRatio
            else -> defaultAspectFor(request.kind)
        }
        val distance = clampDistance(request.distanceMeters ?: preferredDistance)
        val layout = computePanelLayout(aspect, distance)
        val title = request.title.trim().ifEmpty {
            request.sourceUri?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: request.kind.displayName
        }
        return QuickLookEntry(
            id = id,
            kind = request.kind,
            title = title,
            sourceUri = request.sourceUri,
            mimeType = request.mimeType,
            createdAtMs = request.createdAtMs ?: clock(),
            body = body,
            layout = layout,
            distanceMeters = layout.distanceMeters,
        )
    }

    companion object {
        /** Total horizontal field of view of XREAL Aura optics. */
        const val DEVICE_FOV_DEGREES = 70f

        /** Comfortable horizontal panel bound (well inside the 70° FOV). */
        const val COMFORT_MAX_HORIZONTAL_FOV_DEGREES = 44f

        /** Comfortable vertical panel bound (well inside the 70° FOV). */
        const val COMFORT_MAX_VERTICAL_FOV_DEGREES = 32f

        /** Tolerance for floating-point angle comparisons. */
        const val FOV_TOLERANCE_DEGREES = 0.05f

        const val DEFAULT_DISTANCE_METERS = 1.5f
        const val MIN_DISTANCE_METERS = 0.8f
        const val MAX_DISTANCE_METERS = 3.0f

        const val MIN_ZOOM = 0.5f
        const val MAX_ZOOM = 4.0f

        const val DEFAULT_MAX_HISTORY = 50
        const val DEFAULT_ASPECT_RATIO = 16f / 9f

        const val MAX_CSV_ROWS = 200
        const val MAX_CSV_COLUMNS = 50
        const val MAX_CSV_CELL_LENGTH = 2000

        const val MAX_CODE_LINES = 2000
        const val MAX_CODE_LINE_LENGTH = 1000

        const val MAX_JSON_NODES = 100_000
        const val MAX_MODEL_JSON_CHARS = 4_000_000
        const val MAX_MODEL_BASE64_CHARS = 24_000_000
        const val MAX_IMAGE_HEADER_BASE64_CHARS = 256 * 1024

        private val prettyJson = Json { prettyPrint = true }
        private val headingRegex = Regex("^(#{1,6})\\s+(.+)$")
        private val markdownLinkRegex = Regex("\\[[^\\]]*\\]\\([^)]+\\)")
        private val base64Regex = Regex("^[A-Za-z0-9+/=\\s]+$")

        // ── Ergonomic panel layout ───────────────────────────────────────────

        fun clampDistance(distanceMeters: Float): Float =
            if (distanceMeters.isFinite()) {
                distanceMeters.coerceIn(MIN_DISTANCE_METERS, MAX_DISTANCE_METERS)
            } else {
                DEFAULT_DISTANCE_METERS
            }

        /**
         * Computes an aspect-ratio-preserving floating panel size at
         * [distanceMeters] that fits inside the comfortable FOV bounds.
         */
        fun computePanelLayout(
            aspectRatio: Float,
            distanceMeters: Float = DEFAULT_DISTANCE_METERS,
        ): PanelLayout {
            val aspect = if (aspectRatio.isFinite() && aspectRatio > 0f) {
                aspectRatio
            } else {
                DEFAULT_ASPECT_RATIO
            }
            val distance = clampDistance(distanceMeters)
            val maxWidth = 2.0 * distance * tan(Math.toRadians(COMFORT_MAX_HORIZONTAL_FOV_DEGREES / 2.0))
            val maxHeight = 2.0 * distance * tan(Math.toRadians(COMFORT_MAX_VERTICAL_FOV_DEGREES / 2.0))
            val aspectDouble = aspect.toDouble()

            val width: Double
            val height: Double
            if (aspectDouble >= maxWidth / maxHeight) {
                // Width-limited.
                width = maxWidth
                height = width / aspectDouble
            } else {
                // Height-limited.
                height = maxHeight
                width = height * aspectDouble
            }

            val horizontalFov = Math.toDegrees(2.0 * atan(width / (2.0 * distance)))
            val verticalFov = Math.toDegrees(2.0 * atan(height / (2.0 * distance)))
            return PanelLayout(
                widthMeters = width.toFloat(),
                heightMeters = height.toFloat(),
                distanceMeters = distance,
                aspectRatio = aspect,
                horizontalFovDegrees = horizontalFov.toFloat(),
                verticalFovDegrees = verticalFov.toFloat(),
            )
        }

        // ── Kind detection ───────────────────────────────────────────────────

        /** Infers a [PreviewKind] from a filename / URI extension and MIME type. */
        fun detectKind(fileName: String?, mimeType: String? = null): PreviewKind? {
            val ext = extensionOf(fileName)
            when (ext) {
                "png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif", "avif" -> return PreviewKind.IMAGE
                "md", "markdown", "mdown", "mkd" -> return PreviewKind.MARKDOWN
                "json", "jsonc", "ndjson" -> return PreviewKind.JSON
                "csv", "tsv" -> return PreviewKind.CSV
                "glb", "gltf" -> return PreviewKind.MODEL_3D
                "kt", "kts", "java", "py", "ts", "tsx", "js", "jsx", "rs", "go", "c", "cc",
                "cpp", "h", "hpp", "cs", "swift", "sh", "bash", "zsh", "xml", "yaml", "yml",
                "html", "htm", "css", "scss", "sql", "toml", "ini", "gradle", "lua", "rb", "php",
                "dart", "m", "mm", "scala", "vue", "svelte",
                -> return PreviewKind.CODE
            }
            val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
            return when {
                mime.startsWith("image/") -> PreviewKind.IMAGE
                mime == "text/markdown" || mime == "text/x-markdown" -> PreviewKind.MARKDOWN
                mime == "application/json" || mime.endsWith("+json") -> PreviewKind.JSON
                mime == "text/csv" || mime == "text/tab-separated-values" -> PreviewKind.CSV
                mime == "model/gltf-binary" || mime == "model/gltf+json" -> PreviewKind.MODEL_3D
                mime.startsWith("text/") || mime == "application/javascript" ||
                    mime == "application/x-kotlin" || mime == "application/xml" -> PreviewKind.CODE
                else -> null
            }
        }

        private fun defaultAspectFor(kind: PreviewKind): Float = when (kind) {
            PreviewKind.MARKDOWN -> 4f / 3f
            PreviewKind.MODEL_3D -> 4f / 3f
            else -> DEFAULT_ASPECT_RATIO
        }

        // ── JSON ─────────────────────────────────────────────────────────────

        /** Pretty-prints JSON safely, reporting parse errors instead of throwing. */
        fun prettyPrintJson(raw: String): JsonPrettyResult {
            if (raw.isBlank()) {
                return JsonPrettyResult("", valid = false, error = "Empty JSON content", 0, 0, 0)
            }
            return try {
                val element = Json.parseToJsonElement(raw)
                val pretty = prettyJson.encodeToString(JsonElement.serializer(), element)
                val (keys, arrays, values) = countJsonNodes(element)
                JsonPrettyResult(
                    pretty = pretty,
                    valid = true,
                    error = null,
                    keyCount = keys,
                    arrayCount = arrays,
                    valueCount = values,
                )
            } catch (t: Throwable) {
                JsonPrettyResult(
                    pretty = raw.trim(),
                    valid = false,
                    error = t.message?.takeIf { it.isNotBlank() } ?: "Invalid JSON",
                    keyCount = 0,
                    arrayCount = 0,
                    valueCount = 0,
                )
            }
        }

        private fun countJsonNodes(root: JsonElement): Triple<Int, Int, Int> {
            var keys = 0
            var arrays = 0
            var values = 0
            val stack = ArrayDeque<JsonElement>()
            stack.addLast(root)
            var visited = 0
            while (stack.isNotEmpty() && visited < MAX_JSON_NODES) {
                val element = stack.removeLast()
                visited += 1
                when (element) {
                    is JsonObject -> {
                        keys += element.size
                        element.values.forEach { stack.addLast(it) }
                    }
                    is JsonArray -> {
                        arrays += 1
                        element.forEach { stack.addLast(it) }
                    }
                    is JsonPrimitive -> {
                        // JsonNull is a JsonPrimitive; count it as a leaf value.
                        values += 1
                    }
                }
            }
            return Triple(keys, arrays, values)
        }

        // ── CSV ──────────────────────────────────────────────────────────────

        /** Safely parses CSV/TSV text into a bounded preview table. */
        fun parseCsv(
            raw: String,
            delimiter: Char? = null,
            maxRows: Int = MAX_CSV_ROWS,
            maxColumns: Int = MAX_CSV_COLUMNS,
        ): CsvTable {
            val rowLimit = maxRows.coerceAtLeast(0)
            val columnLimit = maxColumns.coerceAtLeast(1)
            val text = raw.removePrefix("\uFEFF")
            if (text.isEmpty()) {
                return CsvTable(emptyList(), emptyList(), delimiter ?: ',', truncated = false, malformed = false)
            }
            val resolvedDelimiter = delimiter ?: detectCsvDelimiter(text)
            val rows = ArrayList<List<String>>()
            var row = ArrayList<String>()
            val field = StringBuilder()
            var inQuotes = false
            var malformed = false
            var truncated = false
            var fieldWasQuoted = false
            var lastCharWasDelimiter = false
            var stopped = false

            fun appendField() {
                if (row.size < columnLimit) {
                    row.add(field.toString())
                } else {
                    truncated = true
                }
                field.setLength(0)
                fieldWasQuoted = false
            }

            fun endRow() {
                appendField()
                val blankRow = row.size == 1 && row[0].isEmpty()
                if (!blankRow) {
                    if (rows.size >= rowLimit + 1) {
                        truncated = true
                        stopped = true
                    } else {
                        rows.add(ArrayList(row))
                    }
                }
                row = ArrayList()
                lastCharWasDelimiter = false
            }

            var i = 0
            val n = text.length
            while (i < n && !stopped) {
                val c = text[i]
                if (inQuotes) {
                    if (c == '"') {
                        if (i + 1 < n && text[i + 1] == '"') {
                            if (field.length < MAX_CSV_CELL_LENGTH) field.append('"') else truncated = true
                            i += 2
                        } else {
                            inQuotes = false
                            i += 1
                        }
                    } else {
                        if (field.length < MAX_CSV_CELL_LENGTH) field.append(c) else truncated = true
                        i += 1
                    }
                    continue
                }
                when {
                    c == '"' && field.isEmpty() && !fieldWasQuoted -> {
                        inQuotes = true
                        fieldWasQuoted = true
                        i += 1
                    }
                    c == '"' -> {
                        // Stray quote inside an unquoted/closed field: preserve literally.
                        if (field.length < MAX_CSV_CELL_LENGTH) field.append(c) else truncated = true
                        i += 1
                    }
                    c == resolvedDelimiter -> {
                        appendField()
                        lastCharWasDelimiter = true
                        i += 1
                    }
                    c == '\r' || c == '\n' -> {
                        if (c == '\r' && i + 1 < n && text[i + 1] == '\n') i += 1
                        endRow()
                        i += 1
                    }
                    else -> {
                        if (field.length < MAX_CSV_CELL_LENGTH) field.append(c) else truncated = true
                        i += 1
                    }
                }
            }

            if (inQuotes) {
                malformed = true
            }
            if (!stopped) {
                val pendingRow = row.isNotEmpty() || field.isNotEmpty() || fieldWasQuoted ||
                    lastCharWasDelimiter || inQuotes
                if (pendingRow) endRow()
            }

            if (rows.isEmpty()) {
                return CsvTable(emptyList(), emptyList(), resolvedDelimiter, truncated, malformed)
            }
            val columnCount = rows.maxOf { minOf(it.size, columnLimit) }.coerceAtLeast(1)
            val headerRow = rows.first()
            val columns = List(columnCount) { idx ->
                headerRow.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: "Column ${idx + 1}"
            }
            val dataRows = rows.drop(1).map { sourceRow ->
                List(columnCount) { idx -> sourceRow.getOrNull(idx) ?: "" }
            }
            return CsvTable(columns, dataRows, resolvedDelimiter, truncated, malformed)
        }

        private fun detectCsvDelimiter(text: String): Char {
            val sampleLine = text.lineSequence().firstOrNull { it.isNotBlank() } ?: return ','
            val counts = HashMap<Char, Int>(4)
            var inQuotes = false
            var idx = 0
            while (idx < sampleLine.length) {
                val c = sampleLine[idx]
                if (c == '"') {
                    if (inQuotes && idx + 1 < sampleLine.length && sampleLine[idx + 1] == '"') {
                        idx += 2
                        continue
                    }
                    inQuotes = !inQuotes
                } else if (!inQuotes && (c == ',' || c == ';' || c == '\t')) {
                    counts[c] = (counts[c] ?: 0) + 1
                }
                idx += 1
            }
            val candidates = charArrayOf(',', ';', '\t')
            var best = ','
            var bestCount = 0
            for (candidate in candidates) {
                val count = counts[candidate] ?: 0
                if (count > bestCount) {
                    best = candidate
                    bestCount = count
                }
            }
            return best
        }

        // ── Markdown ─────────────────────────────────────────────────────────

        /** Extracts headings / counts for the floating Markdown preview. */
        fun summarizeMarkdown(markdown: String): MarkdownSummary {
            if (markdown.isEmpty()) {
                return MarkdownSummary(emptyList(), 0, 0, 0, 0)
            }
            val lines = markdown.split('\n').map { it.trimEnd('\r') }
            val headings = ArrayList<MarkdownHeading>()
            var fence: String? = null
            var codeBlockCount = 0
            var linkCount = 0
            for ((lineIndex, line) in lines.withIndex()) {
                val trimmedStart = line.trimStart()
                val marker = when {
                    trimmedStart.startsWith("```") -> "```"
                    trimmedStart.startsWith("~~~") -> "~~~"
                    else -> null
                }
                if (marker != null) {
                    if (fence == null) {
                        fence = marker
                        codeBlockCount += 1
                    } else if (fence == marker) {
                        fence = null
                    }
                    continue
                }
                if (fence != null) continue
                val match = headingRegex.matchEntire(trimmedStart)
                if (match != null) {
                    val level = match.groupValues[1].length
                    val headingText = match.groupValues[2].trim().trimEnd('#').trim()
                    if (headingText.isNotEmpty() && headings.size < 500) {
                        headings.add(MarkdownHeading(level, headingText, lineIndex + 1))
                    }
                }
                linkCount += markdownLinkRegex.findAll(line).count()
            }
            val wordCount = markdown.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
            return MarkdownSummary(
                headings = headings,
                wordCount = wordCount,
                lineCount = lines.size,
                codeBlockCount = codeBlockCount,
                linkCount = linkCount,
            )
        }

        // ── Code ─────────────────────────────────────────────────────────────

        private fun buildCodeBody(request: PreviewRequest): PreviewBody.Code {
            val fileName = request.sourceUri ?: request.title
            val language = request.language?.trim()?.takeIf { it.isNotEmpty() } ?: detectLanguage(fileName)
            val allLines = if (request.content.isEmpty()) {
                emptyList()
            } else {
                request.content.split('\n').map { it.trimEnd('\r') }
            }
            val truncated = allLines.size > MAX_CODE_LINES ||
                allLines.any { it.length > MAX_CODE_LINE_LENGTH }
            val kept = allLines.take(MAX_CODE_LINES).map { line ->
                if (line.length > MAX_CODE_LINE_LENGTH) line.take(MAX_CODE_LINE_LENGTH) else line
            }
            return PreviewBody.Code(
                language = language,
                lines = kept,
                totalLineCount = allLines.size,
                truncated = truncated,
            )
        }

        private fun detectLanguage(fileName: String?): String = when (extensionOf(fileName)) {
            "kt", "kts" -> "Kotlin"
            "java" -> "Java"
            "py" -> "Python"
            "ts", "tsx" -> "TypeScript"
            "js", "jsx", "mjs", "cjs" -> "JavaScript"
            "rs" -> "Rust"
            "go" -> "Go"
            "c", "h" -> "C"
            "cc", "cpp", "hpp" -> "C++"
            "cs" -> "C#"
            "swift" -> "Swift"
            "sh", "bash", "zsh" -> "Shell"
            "xml" -> "XML"
            "yaml", "yml" -> "YAML"
            "html", "htm" -> "HTML"
            "css", "scss" -> "CSS"
            "sql" -> "SQL"
            "toml" -> "TOML"
            "json" -> "JSON"
            "md", "markdown" -> "Markdown"
            "dart" -> "Dart"
            "rb" -> "Ruby"
            "php" -> "PHP"
            "lua" -> "Lua"
            "scala" -> "Scala"
            else -> "Plain Text"
        }

        // ── Image ────────────────────────────────────────────────────────────

        private fun buildImageBody(request: PreviewRequest): PreviewBody.Image {
            val fileName = request.sourceUri ?: request.title
            var format = imageFormatFromMime(request.mimeType)
                ?: imageFormatFromExtension(extensionOf(fileName))
                ?: "Image"
            var width = if (request.pixelWidth > 0) request.pixelWidth else 0
            var height = if (request.pixelHeight > 0) request.pixelHeight else 0
            var detected = width > 0 && height > 0
            if (!detected) {
                val header = decodeImageHeader(request)
                if (header != null) {
                    width = header.width
                    height = header.height
                    format = header.format
                    detected = true
                }
            }
            val aspect = if (detected && width > 0 && height > 0) {
                width.toFloat() / height.toFloat()
            } else {
                DEFAULT_ASPECT_RATIO
            }
            return PreviewBody.Image(
                widthPx = if (detected) width else 0,
                heightPx = if (detected) height else 0,
                aspectRatio = aspect,
                format = format,
                dimensionsDetected = detected,
            )
        }

        private fun decodeImageHeader(request: PreviewRequest): DecodedImageHeader? {
            val content = request.content.trim()
            if (content.isEmpty()) return null
            val payload: String
            val dataUri = content.startsWith("data:", ignoreCase = true)
            if (dataUri) {
                if (!content.substringBefore(',').contains(";base64", ignoreCase = true)) return null
                val comma = content.indexOf(',')
                if (comma < 0 || comma == content.lastIndex) return null
                payload = content.substring(comma + 1)
            } else if (request.mimeType?.startsWith("image/", ignoreCase = true) == true) {
                payload = content
            } else {
                return null
            }
            val limited = payload.length.coerceAtMost(MAX_IMAGE_HEADER_BASE64_CHARS).let {
                (it / 4) * 4
            }
            if (limited <= 0) return null
            val bytes = try {
                Base64.getMimeDecoder().decode(payload.substring(0, limited))
            } catch (_: Throwable) {
                return null
            }
            return parseImageHeader(bytes)
        }

        private fun parseImageHeader(bytes: ByteArray): DecodedImageHeader? {
            // PNG signature + IHDR width/height at offsets 16..23.
            if (bytes.size >= 24 &&
                (bytes[0].toInt() and 0xFF) == 0x89 &&
                bytes[1] == 'P'.code.toByte() &&
                bytes[2] == 'N'.code.toByte() &&
                bytes[3] == 'G'.code.toByte() &&
                bytes[4] == 0x0D.toByte() &&
                bytes[5] == 0x0A.toByte() &&
                bytes[6] == 0x1A.toByte() &&
                bytes[7] == 0x0A.toByte()
            ) {
                val width = readIntBigEndian(bytes, 16)
                val height = readIntBigEndian(bytes, 20)
                if (width > 0 && height > 0) return DecodedImageHeader(width, height, "PNG")
            }
            // GIF87a / GIF89a + little-endian logical screen width/height.
            if (bytes.size >= 10 &&
                bytes[0] == 'G'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                (bytes[3] == '8'.code.toByte()) &&
                (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
                bytes[5] == 'a'.code.toByte()
            ) {
                val width = (bytes[6].toInt() and 0xFF) or ((bytes[7].toInt() and 0xFF) shl 8)
                val height = (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8)
                if (width > 0 && height > 0) return DecodedImageHeader(width, height, "GIF")
            }
            // JPEG SOF marker dimensions.
            if (bytes.size >= 4 &&
                (bytes[0].toInt() and 0xFF) == 0xFF &&
                (bytes[1].toInt() and 0xFF) == 0xD8
            ) {
                return parseJpegHeader(bytes)
            }
            return null
        }

        private fun parseJpegHeader(bytes: ByteArray): DecodedImageHeader? {
            var i = 2
            while (i + 1 < bytes.size) {
                if ((bytes[i].toInt() and 0xFF) != 0xFF) {
                    i += 1
                    continue
                }
                var markerPos = i + 1
                while (markerPos < bytes.size && (bytes[markerPos].toInt() and 0xFF) == 0xFF) {
                    markerPos += 1
                }
                if (markerPos >= bytes.size) break
                val marker = bytes[markerPos].toInt() and 0xFF
                i = markerPos + 1
                when {
                    marker == 0xD8 || marker == 0xD9 || marker == 0x01 || marker in 0xD0..0xD7 -> continue
                    marker == 0xDA -> return null
                    else -> {
                        if (i + 1 >= bytes.size) break
                        val segmentLength = readUnsignedShortBigEndian(bytes, i)
                        if (segmentLength < 2) break
                        val isSof = marker in 0xC0..0xC3 || marker in 0xC5..0xC7 ||
                            marker in 0xC9..0xCB || marker in 0xCD..0xCF
                        if (isSof) {
                            if (i + 6 >= bytes.size) break
                            val height = readUnsignedShortBigEndian(bytes, i + 3)
                            val width = readUnsignedShortBigEndian(bytes, i + 5)
                            if (width > 0 && height > 0) return DecodedImageHeader(width, height, "JPEG")
                            return null
                        }
                        i += segmentLength
                    }
                }
            }
            return null
        }

        // ── 3D models (.glb / .gltf metadata) ────────────────────────────────

        /** Parses lightweight metadata from a GLB or glTF payload safely. */
        fun parseModel3D(
            fileName: String?,
            mimeType: String?,
            content: String,
            declaredSizeBytes: Long? = null,
        ): Model3DInfo {
            val format = detectModelFormat(fileName, mimeType)
            val metadata = LinkedHashMap<String, String>()
            metadata["format"] = when (format) {
                ModelFormat.GLB -> "glb"
                ModelFormat.GLTF -> "gltf"
                ModelFormat.UNKNOWN -> "unknown"
            }
            val baseName = fileName?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotBlank() }
            if (baseName != null) metadata["fileName"] = baseName

            var fileSizeBytes = declaredSizeBytes
            val trimmed = content.trim()
            var valid = true
            var error: String? = null

            if (trimmed.isEmpty()) {
                fileSizeBytes?.let { metadata["fileSizeBytes"] = it.toString() }
                return Model3DInfo(format, fileSizeBytes, metadata, valid = true, error = null)
            }

            val looksLikeJson = trimmed.startsWith("{") || trimmed.startsWith("[")
            if (looksLikeJson && trimmed.length > MAX_MODEL_JSON_CHARS) {
                return Model3DInfo(
                    format = format,
                    fileSizeBytes = fileSizeBytes,
                    metadata = metadata,
                    valid = false,
                    error = "Model metadata exceeds size limit",
                )
            }
            if (!looksLikeJson && trimmed.length > MAX_MODEL_BASE64_CHARS) {
                return Model3DInfo(
                    format = format,
                    fileSizeBytes = fileSizeBytes,
                    metadata = metadata,
                    valid = false,
                    error = "Model payload exceeds size limit",
                )
            }

            if (looksLikeJson) {
                if (format == ModelFormat.GLB) {
                    metadata["container"] = "JSON"
                }
                val parsed = parseGltfJsonInto(trimmed, metadata)
                if (!parsed) {
                    valid = false
                    error = "Invalid glTF JSON metadata"
                }
            } else {
                val bytes = decodeModelBytes(trimmed)
                if (bytes == null) {
                    valid = false
                    error = "Unsupported 3D model payload"
                } else {
                    if (fileSizeBytes == null) fileSizeBytes = bytes.size.toLong()
                    if (format == ModelFormat.GLB || hasGlbMagic(bytes)) {
                        val (glbValid, glbError) = parseGlbBytes(bytes, metadata)
                        valid = glbValid
                        error = glbError
                    } else {
                        valid = false
                        error = "Expected GLB binary payload"
                    }
                }
            }

            fileSizeBytes?.let { metadata["fileSizeBytes"] = it.toString() }
            if (error != null) metadata["error"] = error
            return Model3DInfo(
                format = format,
                fileSizeBytes = fileSizeBytes,
                metadata = metadata,
                valid = valid,
                error = error,
            )
        }

        private fun detectModelFormat(fileName: String?, mimeType: String?): ModelFormat {
            val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
            return when {
                mime == "model/gltf-binary" -> ModelFormat.GLB
                mime == "model/gltf+json" -> ModelFormat.GLTF
                extensionOf(fileName) == "glb" -> ModelFormat.GLB
                extensionOf(fileName) == "gltf" -> ModelFormat.GLTF
                else -> ModelFormat.UNKNOWN
            }
        }

        private fun decodeModelBytes(content: String): ByteArray? {
            val payload = if (content.startsWith("data:", ignoreCase = true)) {
                val comma = content.indexOf(',')
                if (comma < 0 || comma == content.lastIndex) return null
                if (!content.substringBefore(',').contains(";base64", ignoreCase = true)) return null
                content.substring(comma + 1)
            } else {
                if (!base64Regex.matches(content)) return null
                content
            }
            return try {
                Base64.getMimeDecoder().decode(payload)
            } catch (_: Throwable) {
                null
            }
        }

        private fun hasGlbMagic(bytes: ByteArray): Boolean =
            bytes.size >= 12 && readIntLittleEndian(bytes, 0) == GLB_MAGIC

        private fun parseGlbBytes(
            bytes: ByteArray,
            metadata: LinkedHashMap<String, String>,
        ): Pair<Boolean, String?> {
            if (bytes.size < 12) return false to "GLB header truncated"
            if (readIntLittleEndian(bytes, 0) != GLB_MAGIC) return false to "Invalid GLB magic"
            val version = readIntLittleEndian(bytes, 4)
            val declaredLength = readUnsignedIntLittleEndian(bytes, 8)
            metadata["container"] = "GLB"
            metadata["glbVersion"] = version.toString()
            metadata["glbDeclaredLength"] = declaredLength.toString()
            var valid = true
            var error: String? = null
            if (version != 2) {
                valid = false
                error = "Unsupported glTF version $version"
            }
            if (declaredLength > bytes.size.toLong()) {
                valid = false
                error = "GLB declared length $declaredLength exceeds ${bytes.size} bytes"
            }
            var offset = 12
            var jsonParsed = false
            while (offset + 8 <= bytes.size) {
                val chunkLength = readUnsignedIntLittleEndian(bytes, offset)
                val chunkType = readIntLittleEndian(bytes, offset + 4)
                val dataStart = offset + 8
                if (chunkLength > (bytes.size - dataStart).toLong()) {
                    if (valid) {
                        valid = false
                        error = "GLB chunk exceeds payload bounds"
                    }
                    break
                }
                val lengthInt = chunkLength.toInt()
                if (chunkType == GLB_CHUNK_JSON && !jsonParsed) {
                    val jsonText = String(bytes, dataStart, lengthInt, Charsets.UTF_8)
                        .trimEnd('\u0000', ' ', '\n', '\r', '\t')
                    if (parseGltfJsonInto(jsonText, metadata)) {
                        jsonParsed = true
                    } else if (valid) {
                        valid = false
                        error = "Invalid glTF JSON chunk"
                    }
                } else if (chunkType == GLB_CHUNK_BIN) {
                    metadata["binChunkBytes"] = lengthInt.toString()
                }
                offset = dataStart + lengthInt
            }
            if (!jsonParsed && valid) {
                valid = false
                error = "GLB missing JSON chunk"
            }
            return valid to error
        }

        private fun parseGltfJsonInto(
            jsonText: String,
            metadata: LinkedHashMap<String, String>,
        ): Boolean {
            if (jsonText.length > MAX_MODEL_JSON_CHARS) return false
            return try {
                val root = Json.parseToJsonElement(jsonText) as? JsonObject ?: return false
                extractGltfMetadata(root, metadata)
                true
            } catch (_: Throwable) {
                false
            }
        }

        private fun extractGltfMetadata(
            root: JsonObject,
            metadata: LinkedHashMap<String, String>,
        ) {
            val asset = root["asset"] as? JsonObject
            asset?.stringOrNull("version")?.let { metadata["gltfVersion"] = it }
            asset?.stringOrNull("minVersion")?.let { metadata["gltfMinVersion"] = it }
            asset?.stringOrNull("generator")?.let { metadata["generator"] = it }
            asset?.stringOrNull("copyright")?.let { metadata["copyright"] = it }

            val countKeys = listOf(
                "scenes" to "sceneCount",
                "nodes" to "nodeCount",
                "meshes" to "meshCount",
                "materials" to "materialCount",
                "textures" to "textureCount",
                "images" to "imageCount",
                "animations" to "animationCount",
                "skins" to "skinCount",
                "cameras" to "cameraCount",
                "buffers" to "bufferCount",
                "bufferViews" to "bufferViewCount",
                "accessors" to "accessorCount",
            )
            for ((key, label) in countKeys) {
                val array = root[key] as? JsonArray ?: continue
                metadata[label] = array.size.toString()
            }
            root.intOrNull("scene")?.let { metadata["defaultScene"] = it.toString() }

            val extensionsUsed = (root["extensionsUsed"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.contentOrNull }
            if (!extensionsUsed.isNullOrEmpty()) {
                metadata["extensionsUsed"] = extensionsUsed.joinToString(",")
            }

            val meshes = root["meshes"] as? JsonArray
            if (meshes != null) {
                var primitiveCount = 0
                for (mesh in meshes) {
                    val primitives = (mesh as? JsonObject)?.get("primitives") as? JsonArray
                    primitiveCount += primitives?.size ?: 0
                }
                metadata["primitiveCount"] = primitiveCount.toString()
            }

            // Sum vertex counts from POSITION accessors when available.
            val accessors = root["accessors"] as? JsonArray
            if (accessors != null) {
                var maxVertexCount = 0
                for (accessor in accessors) {
                    val obj = accessor as? JsonObject ?: continue
                    if (obj.stringOrNull("type") == "VEC3") {
                        val count = obj.intOrNull("count") ?: 0
                        if (count > maxVertexCount) maxVertexCount = count
                    }
                }
                if (maxVertexCount > 0) metadata["vertexCount"] = maxVertexCount.toString()
            }
        }

        // ── Small helpers ────────────────────────────────────────────────────

        private fun extensionOf(path: String?): String {
            val cleaned = path?.trim()?.substringBefore('?')?.substringBefore('#') ?: return ""
            if (cleaned.isEmpty()) return ""
            val name = cleaned.substringAfterLast('/').substringAfterLast('\\')
            val dot = name.lastIndexOf('.')
            if (dot <= 0 || dot == name.lastIndex) return ""
            return name.substring(dot + 1).lowercase(Locale.US)
        }

        private fun imageFormatFromMime(mimeType: String?): String? {
            val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US) ?: return null
            return when (mime) {
                "image/png" -> "PNG"
                "image/jpeg", "image/jpg" -> "JPEG"
                "image/gif" -> "GIF"
                "image/webp" -> "WebP"
                "image/bmp" -> "BMP"
                "image/heic", "image/heif" -> "HEIF"
                "image/avif" -> "AVIF"
                else -> null
            }
        }

        private fun imageFormatFromExtension(ext: String): String? = when (ext) {
            "png" -> "PNG"
            "jpg", "jpeg" -> "JPEG"
            "gif" -> "GIF"
            "webp" -> "WebP"
            "bmp" -> "BMP"
            "heic", "heif" -> "HEIF"
            "avif" -> "AVIF"
            else -> null
        }
    }

}

private data class DecodedImageHeader(val width: Int, val height: Int, val format: String)

private const val GLB_MAGIC = 0x46546C67 // "glTF" little-endian
private const val GLB_CHUNK_JSON = 0x4E4F534A // "JSON" little-endian
private const val GLB_CHUNK_BIN = 0x004E4942 // "BIN\0" little-endian

private fun readIntBigEndian(bytes: ByteArray, offset: Int): Int =
    ((bytes[offset].toInt() and 0xFF) shl 24) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
        (bytes[offset + 3].toInt() and 0xFF)

private fun readUnsignedShortBigEndian(bytes: ByteArray, offset: Int): Int =
    ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

private fun readIntLittleEndian(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 3].toInt() and 0xFF) shl 24)

private fun readUnsignedIntLittleEndian(bytes: ByteArray, offset: Int): Long =
    readIntLittleEndian(bytes, offset).toLong() and 0xFFFFFFFFL

private fun JsonObject.stringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

private fun JsonObject.intOrNull(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.toIntOrNull()
