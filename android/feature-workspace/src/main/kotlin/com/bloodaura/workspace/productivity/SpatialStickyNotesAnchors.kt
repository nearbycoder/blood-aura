package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

// ── 6DoF geometry ────────────────────────────────────────────────────────────

/** A 3D point/vector in physical room space (meters, right-handed Y-up). */
@Serializable
data class StickyNoteVec3(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
) {
    /** Euclidean distance to [other]. */
    fun distanceTo(other: StickyNoteVec3): Float {
        val dx = x - other.x
        val dy = y - other.y
        val dz = z - other.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    fun magnitude(): Float = sqrt(x * x + y * y + z * z)

    /** Returns a unit-length copy, or the original when the vector is degenerate. */
    fun normalized(): StickyNoteVec3 {
        val length = magnitude()
        if (length <= 1e-6f) return this
        return StickyNoteVec3(x / length, y / length, z / length)
    }

    fun dot(other: StickyNoteVec3): Float = x * other.x + y * other.y + z * other.z

    operator fun minus(other: StickyNoteVec3): StickyNoteVec3 =
        StickyNoteVec3(x - other.x, y - other.y, z - other.z)

    operator fun plus(other: StickyNoteVec3): StickyNoteVec3 =
        StickyNoteVec3(x + other.x, y + other.y, z + other.z)

    operator fun times(scale: Float): StickyNoteVec3 =
        StickyNoteVec3(x * scale, y * scale, z * scale)
}

// ── Color presets ────────────────────────────────────────────────────────────

/** Curated sticky-note color presets, each defined by an `#RRGGBB` swatch. */
@Serializable
enum class StickyNoteColorTheme(val hex: String, val label: String) {
    SUNFLOWER("#FFD54F", "Sunflower"),
    MINT("#69F0AE", "Mint"),
    PEACH("#FFAB91", "Peach"),
    LAVENDER("#B388FF", "Lavender"),
    SKY("#40C4FF", "Sky"),
    ROSE("#FF80AB", "Rose"),
    ;

    companion object {
        val DEFAULT: StickyNoteColorTheme = SUNFLOWER

        /** Resolves a preset by enum name or display label; falls back to [DEFAULT]. */
        fun fromKey(key: String?): StickyNoteColorTheme {
            val trimmed = key?.trim().orEmpty()
            if (trimmed.isEmpty()) return DEFAULT
            return entries.firstOrNull {
                it.name.equals(trimmed, ignoreCase = true) ||
                    it.label.equals(trimmed, ignoreCase = true)
            } ?: DEFAULT
        }
    }
}

// ── Note model ───────────────────────────────────────────────────────────────

/** A single to-do entry attached to an anchored sticky note. */
@Serializable
data class StickyChecklistItem(
    val id: String,
    val text: String,
    val checked: Boolean = false,
)

/**
 * A physical-room-anchored sticky note positioned in 6DoF space.
 *
 * [surfaceNormal] describes the outward orientation of the surface the note is
 * attached to (e.g. `(0, 0, 1)` for a wall facing the viewer), while [pinned]
 * notes are hoisted to the top of the spatial HUD ordering.
 */
@Serializable
data class AnchoredStickyNote(
    val id: String,
    val roomId: String,
    val text: String = "",
    val colorTheme: StickyNoteColorTheme = StickyNoteColorTheme.DEFAULT,
    val worldPos: StickyNoteVec3 = StickyNoteVec3(),
    val surfaceNormal: StickyNoteVec3 = StickyNoteVec3(0f, 0f, 1f),
    val checklistItems: List<StickyChecklistItem> = emptyList(),
    val pinned: Boolean = false,
) {
    val completedChecklistCount: Int
        get() = checklistItems.count { it.checked }

    val checklistProgress: Float
        get() = if (checklistItems.isEmpty()) {
            0f
        } else {
            completedChecklistCount.toFloat() / checklistItems.size.toFloat()
        }

    val isChecklistComplete: Boolean
        get() = checklistItems.isNotEmpty() && checklistItems.all { it.checked }

    /** Normalized copy of [surfaceNormal] for lighting/billboard math. */
    val normalizedSurfaceNormal: StickyNoteVec3
        get() = surfaceNormal.normalized()

    fun checklistItem(itemId: String): StickyChecklistItem? =
        checklistItems.firstOrNull { it.id == itemId }
}

/** A sticky note projected for rendering at a given viewer position. */
@Serializable
data class VisibleStickyNote(
    val note: AnchoredStickyNote,
    val distanceMeters: Float,
    val opacity: Float,
    val renderedColorHex: String,
) {
    val isFullyOpaque: Boolean get() = opacity >= 1f
    val isTransparent: Boolean get() = opacity <= 0f
    val isPinned: Boolean get() = note.pinned
}

/** Serializable per-room payload used for persistence round-trips. */
@Serializable
data class StickyNoteRoomSnapshot(
    val schemaVersion: Int = SCHEMA_VERSION,
    val roomId: String,
    val notes: List<AnchoredStickyNote> = emptyList(),
) {
    companion object {
        const val SCHEMA_VERSION: Int = 1
    }
}

// ── Engine ───────────────────────────────────────────────────────────────────

/**
 * Manages 6DoF physical-room-anchored sticky notes: CRUD, room filtering,
 * checklist toggling, color presets, proximity-driven opacity fading and JSON
 * room persistence.
 */
class SpatialStickyNotesAnchors(
    initialNotes: List<AnchoredStickyNote> = emptyList(),
) {
    constructor(vararg notes: AnchoredStickyNote) : this(notes.toList())

    private val _notes = MutableStateFlow(sanitize(initialNotes))
    val notes: StateFlow<List<AnchoredStickyNote>> = _notes.asStateFlow()

    /** Current snapshot of all notes. */
    val currentNotes: List<AnchoredStickyNote> get() = _notes.value

    // ── CRUD ────────────────────────────────────────────────────────────────

    /**
     * Adds a note, replacing any existing note with the same [AnchoredStickyNote.id].
     */
    fun addNote(note: AnchoredStickyNote): AnchoredStickyNote {
        require(note.id.isNotBlank()) { "Sticky note id must not be blank" }
        require(note.roomId.isNotBlank()) { "Sticky note roomId must not be blank" }
        val normalized = note.copy(id = note.id.trim(), roomId = note.roomId.trim())
        _notes.value = _notes.value.filterNot { it.id == normalized.id } + normalized
        return normalized
    }

    /** Returns the note with [id], or null when absent. */
    fun note(id: String): AnchoredStickyNote? = _notes.value.firstOrNull { it.id == id }

    /** Updates a note in place; returns the updated note or null when [id] is missing. */
    fun updateNote(id: String, transform: (AnchoredStickyNote) -> AnchoredStickyNote): AnchoredStickyNote? {
        val existing = note(id) ?: return null
        val updated = transform(existing).copy(id = existing.id)
        require(updated.roomId.isNotBlank()) { "Sticky note roomId must not be blank" }
        _notes.value = _notes.value.map { if (it.id == id) updated.copy(roomId = updated.roomId.trim()) else it }
        return note(id)
    }

    /** Removes the note with [id]; returns the removed note or null when absent. */
    fun removeNote(id: String): AnchoredStickyNote? {
        val existing = note(id) ?: return null
        _notes.value = _notes.value.filterNot { it.id == id }
        return existing
    }

    // ── Room filtering ──────────────────────────────────────────────────────

    /** All notes in [roomId]; blank/null returns every note. */
    fun notesInRoom(roomId: String?): List<AnchoredStickyNote> {
        val target = roomId?.trim().orEmpty()
        if (target.isEmpty()) return _notes.value
        return _notes.value.filter { it.roomId.trim() == target }
    }

    /** Distinct room ids that currently contain at least one note, sorted. */
    fun roomIds(): List<String> = _notes.value.map { it.roomId }.distinct().sorted()

    /** Removes every note in [roomId]; returns the removed notes. */
    fun clearRoom(roomId: String): List<AnchoredStickyNote> {
        val target = roomId.trim()
        if (target.isEmpty()) return emptyList()
        val removed = _notes.value.filter { it.roomId == target }
        _notes.value = _notes.value.filterNot { it.roomId == target }
        return removed
    }

    // ── Note mutations ──────────────────────────────────────────────────────

    /** Moves a note to a new room. */
    fun moveToRoom(noteId: String, roomId: String): AnchoredStickyNote? {
        if (roomId.isBlank()) return null
        return updateNote(noteId) { it.copy(roomId = roomId.trim()) }
    }

    /** Sets the note color theme. */
    fun setColorTheme(noteId: String, theme: StickyNoteColorTheme): AnchoredStickyNote? =
        updateNote(noteId) { it.copy(colorTheme = theme) }

    /** Sets the note color theme by preset key/label; unknown keys fall back to default. */
    fun setColorTheme(noteId: String, themeKey: String): AnchoredStickyNote? =
        setColorTheme(noteId, StickyNoteColorTheme.fromKey(themeKey))

    /** Pins or unpins a note. */
    fun setPinned(noteId: String, pinned: Boolean): AnchoredStickyNote? =
        updateNote(noteId) { it.copy(pinned = pinned) }

    /** Flips a note's pinned state. */
    fun togglePinned(noteId: String): AnchoredStickyNote? =
        updateNote(noteId) { it.copy(pinned = !it.pinned) }

    // ── Checklist ───────────────────────────────────────────────────────────

    /** Adds a checklist item to a note. */
    fun addChecklistItem(
        noteId: String,
        text: String,
        itemId: String? = null,
    ): AnchoredStickyNote? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return updateNote(noteId) { note ->
            val resolvedId = itemId?.trim()?.takeIf { it.isNotEmpty() }
                ?: nextChecklistItemId(note)
            val newItem = StickyChecklistItem(id = resolvedId, text = trimmed, checked = false)
            val existing = note.checklistItems.filterNot { it.id == resolvedId }
            note.copy(checklistItems = existing + newItem)
        }
    }

    /** Flips the checked state of [itemId] on [noteId]. */
    fun toggleChecklistItem(noteId: String, itemId: String): AnchoredStickyNote? =
        updateChecklistItem(noteId, itemId) { it.copy(checked = !it.checked) }

    /** Explicitly sets the checked state of [itemId] on [noteId]. */
    fun setChecklistItemChecked(
        noteId: String,
        itemId: String,
        checked: Boolean,
    ): AnchoredStickyNote? = updateChecklistItem(noteId, itemId) { it.copy(checked = checked) }

    /** Removes a checklist item from a note. */
    fun removeChecklistItem(noteId: String, itemId: String): AnchoredStickyNote? {
        val existing = note(noteId) ?: return null
        if (existing.checklistItems.none { it.id == itemId }) return existing
        return updateNote(noteId) { note ->
            note.copy(checklistItems = note.checklistItems.filterNot { it.id == itemId })
        }
    }

    /** Marks every checklist item on [noteId] as checked or unchecked. */
    fun setAllChecklistItemsChecked(noteId: String, checked: Boolean): AnchoredStickyNote? =
        updateNote(noteId) { note ->
            note.copy(checklistItems = note.checklistItems.map { it.copy(checked = checked) })
        }

    private fun updateChecklistItem(
        noteId: String,
        itemId: String,
        transform: (StickyChecklistItem) -> StickyChecklistItem,
    ): AnchoredStickyNote? {
        val existing = note(noteId) ?: return null
        if (existing.checklistItems.none { it.id == itemId }) return null
        return updateNote(noteId) { note ->
            note.copy(
                checklistItems = note.checklistItems.map { item ->
                    if (item.id == itemId) transform(item) else item
                },
            )
        }
    }

    private fun nextChecklistItemId(note: AnchoredStickyNote): String {
        val used = note.checklistItems.mapTo(mutableSetOf()) { it.id }
        var index = note.checklistItems.size + 1
        var candidate = "${note.id}-item-$index"
        while (!used.add(candidate)) {
            index += 1
            candidate = "${note.id}-item-$index"
        }
        return candidate
    }

    // ── Proximity fade ──────────────────────────────────────────────────────

    /**
     * Computes notes visible from the viewer position, sorted pinned-first then
     * nearest-first.
     *
     * Opacity follows a smoothstep proximity falloff: notes right in front of
     * the viewer render fully opaque, fade in smoothly as the viewer walks up,
     * and reach zero opacity (fading to [TRANSPARENT_HEX]) at
     * [maxDistanceMeters]. Notes at or beyond that distance are omitted.
     */
    fun computeVisibleNotes(
        viewerX: Float,
        viewerY: Float,
        viewerZ: Float,
        maxDistanceMeters: Float = DEFAULT_MAX_DISTANCE_METERS,
    ): List<VisibleStickyNote> {
        if (maxDistanceMeters <= 0f || !maxDistanceMeters.isFinite()) return emptyList()
        val viewer = StickyNoteVec3(viewerX, viewerY, viewerZ)
        val visible = ArrayList<VisibleStickyNote>()
        for (note in _notes.value) {
            val distance = clampDistance(note.worldPos.distanceTo(viewer))
            val opacity = computeOpacity(distance, maxDistanceMeters)
            if (opacity <= 0f) continue
            visible += VisibleStickyNote(
                note = note,
                distanceMeters = distance,
                opacity = opacity,
                renderedColorHex = fadeHexToBlack(note.colorTheme.hex, opacity),
            )
        }
        visible.sortWith(
            compareByDescending<VisibleStickyNote> { it.note.pinned }
                .thenBy { it.distanceMeters }
                .thenBy { it.note.id },
        )
        return visible
    }

    /** Opacity of a single note from the given viewer position (0 when out of range). */
    fun opacityForNote(
        noteId: String,
        viewerX: Float,
        viewerY: Float,
        viewerZ: Float,
        maxDistanceMeters: Float = DEFAULT_MAX_DISTANCE_METERS,
    ): Float {
        val target = note(noteId) ?: return 0f
        if (maxDistanceMeters <= 0f || !maxDistanceMeters.isFinite()) return 0f
        val distance = clampDistance(
            target.worldPos.distanceTo(StickyNoteVec3(viewerX, viewerY, viewerZ)),
        )
        return computeOpacity(distance, maxDistanceMeters)
    }

    // ── Persistence ─────────────────────────────────────────────────────────

    /** Serializes all notes in [roomId] into a versioned JSON payload. */
    fun exportRoomJson(roomId: String): String {
        val target = roomId.trim()
        require(target.isNotEmpty()) { "roomId must not be blank" }
        return json.encodeToString(
            StickyNoteRoomSnapshot(
                roomId = target,
                notes = notesInRoom(target),
            ),
        )
    }

    /**
     * Replaces notes in the snapshot's room with the JSON payload.
     * Returns false when the payload is blank, malformed, or has a blank roomId.
     */
    fun importRoomJson(raw: String): Boolean {
        val snapshot = parseRoomJson(raw) ?: return false
        replaceRoomNotes(snapshot.roomId, snapshot.notes)
        return true
    }

    /** Replaces the notes in [roomId] while leaving other rooms untouched. */
    fun replaceRoomNotes(roomId: String, newNotes: List<AnchoredStickyNote>): List<AnchoredStickyNote> {
        val target = roomId.trim()
        require(target.isNotEmpty()) { "roomId must not be blank" }
        val others = _notes.value.filterNot { it.roomId == target }
        val assigned = sanitize(
            newNotes.map { it.copy(roomId = target) },
        )
        _notes.value = others + assigned
        return assigned
    }

    companion object {
        /** Fallback swatch used when a note fades fully out. */
        const val TRANSPARENT_HEX: String = "#000000"

        /** Default proximity range over which notes fade out completely. */
        const val DEFAULT_MAX_DISTANCE_METERS: Float = 6f

        private val json: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /**
         * Smoothstep proximity falloff. Returns 1 at distance 0, 0 at
         * [maxDistanceMeters] or beyond, and a smooth S-curve in between.
         */
        fun computeOpacity(distanceMeters: Float, maxDistanceMeters: Float): Float {
            if (maxDistanceMeters <= 0f || !maxDistanceMeters.isFinite()) return 0f
            val distance = clampDistance(distanceMeters)
            if (distance >= maxDistanceMeters) return 0f
            val t = (1f - distance / maxDistanceMeters).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        /**
         * Premultiplies an `#RRGGBB` color by [opacity] over black, yielding
         * [TRANSPARENT_HEX] at zero opacity.
         */
        fun fadeHexToBlack(hex: String, opacity: Float): String {
            val alpha = if (opacity.isNaN()) 0f else opacity.coerceIn(0f, 1f)
            if (alpha <= 0f) return TRANSPARENT_HEX
            val r = ((hexChannel(hex, 0) * alpha).roundToInt()).coerceIn(0, 255)
            val g = ((hexChannel(hex, 1) * alpha).roundToInt()).coerceIn(0, 255)
            val b = ((hexChannel(hex, 2) * alpha).roundToInt()).coerceIn(0, 255)
            return String.format(Locale.US, "#%02X%02X%02X", r, g, b)
        }

        /** Encodes a room snapshot without needing an engine instance. */
        fun encodeRoomSnapshot(roomId: String, notes: List<AnchoredStickyNote>): String {
            val target = roomId.trim()
            require(target.isNotEmpty()) { "roomId must not be blank" }
            return json.encodeToString(
                StickyNoteRoomSnapshot(
                    roomId = target,
                    notes = notes.map { it.copy(roomId = target) },
                ),
            )
        }

        /** Decodes a room snapshot, returning null for blank or malformed JSON. */
        fun decodeRoomSnapshot(raw: String): StickyNoteRoomSnapshot? {
            if (raw.isBlank()) return null
            val parsed = try {
                json.decodeFromString<StickyNoteRoomSnapshot>(raw)
            } catch (_: Exception) {
                return null
            }
            val roomId = parsed.roomId.trim()
            if (roomId.isEmpty()) return null
            val notes = sanitize(parsed.notes.map { it.copy(roomId = roomId) })
            return parsed.copy(roomId = roomId, notes = notes)
        }

        private fun parseRoomJson(raw: String): StickyNoteRoomSnapshot? = decodeRoomSnapshot(raw)

        private fun clampDistance(distance: Float): Float =
            if (distance.isNaN() || distance < 0f) 0f else distance

        private fun sanitize(notes: List<AnchoredStickyNote>): List<AnchoredStickyNote> {
            val byId = LinkedHashMap<String, AnchoredStickyNote>()
            for (note in notes) {
                val id = note.id.trim()
                val roomId = note.roomId.trim()
                if (id.isEmpty() || roomId.isEmpty()) continue
                byId.remove(id)
                byId[id] = note.copy(id = id, roomId = roomId)
            }
            return byId.values.toList()
        }

        private fun hexChannel(hex: String, channel: Int): Int {
            val digits = parseHexDigits(hex) ?: return 0
            return when (channel) {
                0 -> (digits shr 16) and 0xFF
                1 -> (digits shr 8) and 0xFF
                else -> digits and 0xFF
            }
        }

        private fun parseHexDigits(raw: String): Int? {
            var value = raw.trim().removePrefix("#")
            if (value.length == 3) {
                value = buildString {
                    for (c in value) {
                        append(c)
                        append(c)
                    }
                }
            }
            if (value.length != 6) return null
            return value.toIntOrNull(16)
        }
    }
}
