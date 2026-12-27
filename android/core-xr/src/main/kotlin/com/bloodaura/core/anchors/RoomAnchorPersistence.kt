package com.bloodaura.core.anchors

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileFilter
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A single spatial window anchor persisted for a room.
 *
 * Coordinates are in Blood Aura's canonical room space (+X right, +Y up,
 * +Z forward, metres) and rotations are in degrees around yaw/pitch.
 */
@Serializable
data class PersistedAnchor(
    val anchorId: String,
    val windowId: String,
    val x: Float,
    val y: Float,
    val z: Float,
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val confidence: Float = 1f,
    val lastSeenMs: Long = 0L,
)

/**
 * A named physical space (Desk, Couch, Bed, Kitchen, Studio, ...) holding the
 * anchors of the apps pinned inside it.
 */
@Serializable
data class RoomProfile(
    val id: String,
    val name: String,
    val kind: String,
    val defaultSnapshotName: String,
    val anchors: List<PersistedAnchor> = emptyList(),
)

/** A small 6DoF correction (translation in metres, rotation in degrees). */
@Serializable
data class DriftCorrection(
    val dx: Float = 0f,
    val dy: Float = 0f,
    val dz: Float = 0f,
    val dyawDeg: Float = 0f,
    val dpitchDeg: Float = 0f,
)

/** Result of auto-matching observed anchors against a saved room. */
data class RoomMatch(
    val room: RoomProfile,
    val confidence: Float,
    val matchedAnchorIds: List<String>,
)

/**
 * Persistent 6DoF multi-room spatial anchor graph.
 *
 * Keeps rooms and their pinned-window anchors in memory, with optional JSON
 * file storage (one file per room) under [storageDir]. All storage paths stay
 * inside that directory; file listings use an explicit [FileFilter] so stray
 * non-JSON files never confuse loading.
 */
class RoomAnchorPersistence(
    val storageDir: File? = null,
) {
    private val rooms = linkedMapOf<String, RoomProfile>()

    private val roomsDir: File?
        get() = storageDir?.let { File(it, ROOMS_SUBDIR) }

    init {
        if (storageDir != null) {
            reload()
        }
    }

    // ── JSON serialization ──────────────────────────────────────────────────

    fun serializeRoom(room: RoomProfile): String = json.encodeToString(room)

    fun deserializeRoom(payload: String): RoomProfile = json.decodeFromString<RoomProfile>(payload)

    fun serializeRooms(roomList: List<RoomProfile>): String = json.encodeToString(roomList)

    fun deserializeRooms(payload: String): List<RoomProfile> =
        json.decodeFromString<List<RoomProfile>>(payload)

    // ── In-memory + file storage ────────────────────────────────────────────

    /** Store [room] in memory and, when a storage directory is configured, on disk. */
    fun saveRoom(room: RoomProfile) {
        rooms[room.id] = room
        writeRoomFile(room)
    }

    fun saveRooms(roomList: List<RoomProfile>) {
        roomList.forEach { saveRoom(it) }
    }

    fun getRoom(roomId: String): RoomProfile? = rooms[roomId]

    fun findRoomByName(name: String): RoomProfile? =
        rooms.values.firstOrNull { it.name.equals(name, ignoreCase = true) }

    fun listRooms(): List<RoomProfile> = rooms.values.sortedBy { it.id }

    fun deleteRoom(roomId: String): Boolean {
        val removed = rooms.remove(roomId) != null
        val file = roomFile(roomId)
        val fileRemoved = file?.exists() == true && file.delete()
        return removed || fileRemoved
    }

    /** Clear all rooms from memory (and delete persisted room files if configured). */
    fun clear() {
        rooms.clear()
        roomFiles().forEach { it.delete() }
    }

    /** Reload all rooms from disk, replacing the in-memory cache. */
    fun reload(): List<RoomProfile> {
        rooms.clear()
        for (file in roomFiles()) {
            val payload = runCatching { file.readText() }.getOrNull() ?: continue
            val room = runCatching { deserializeRoom(payload) }.getOrNull() ?: continue
            rooms[room.id] = room
        }
        return listRooms()
    }

    /** Insert or refresh a single observed anchor for an existing room. */
    fun recordAnchor(roomId: String, anchor: PersistedAnchor): RoomProfile? {
        val room = rooms[roomId] ?: return null
        val updatedAnchors = room.anchors.toMutableList()
        val index = updatedAnchors.indexOfFirst { it.anchorId == anchor.anchorId }
        if (index >= 0) {
            updatedAnchors[index] = anchor
        } else {
            updatedAnchors.add(anchor)
        }
        val updated = room.copy(anchors = updatedAnchors.toList())
        saveRoom(updated)
        return updated
    }

    /** Full path of the JSON file backing [roomId], or null for memory-only mode. */
    fun roomFile(roomId: String): File? {
        val dir = roomsDir ?: return null
        return File(dir, sanitizeFileName(roomId) + ROOM_FILE_SUFFIX)
    }

    private fun writeRoomFile(room: RoomProfile) {
        val dir = roomsDir ?: return
        if (!dir.exists() && !dir.mkdirs()) {
            throw java.io.IOException("Unable to create rooms directory: ${dir.absolutePath}")
        }
        val target = roomFile(room.id) ?: return
        val temp = File(dir, target.name + ".tmp")
        temp.writeText(serializeRoom(room))
        if (!temp.renameTo(target)) {
            target.writeText(serializeRoom(room))
            temp.delete()
        }
    }

    private fun roomFiles(): List<File> {
        val dir = roomsDir ?: return emptyList()
        if (!dir.isDirectory) return emptyList()
        val filter = FileFilter { file ->
            file.isFile && file.name.endsWith(ROOM_FILE_SUFFIX, ignoreCase = true)
        }
        return (dir.listFiles(filter) ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(ROOM_FILE_SUFFIX, ignoreCase = true) }
            .sortedBy { it.name }
    }

    private fun sanitizeFileName(roomId: String): String {
        val sanitized = roomId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return sanitized.ifEmpty { "room" }
    }

    // ── Relocalization confidence scoring ───────────────────────────────────

    /**
     * Score how confidently [observed] anchors relocalize against [room].
     *
     * Each observed anchor is matched to a saved anchor by `anchorId` (falling
     * back to `windowId`). Position and orientation errors are linearly
     * penalised against the tolerances, weighted by observed anchor confidence,
     * and divided by total observed confidence so unmatched anchors pull the
     * score down. Result is clamped to `0f..1f`.
     */
    fun scoreRelocalization(
        observed: List<PersistedAnchor>,
        room: RoomProfile,
        positionToleranceMeters: Float = DEFAULT_POSITION_TOLERANCE_METERS,
        angularToleranceDeg: Float = DEFAULT_ANGULAR_TOLERANCE_DEG,
    ): Float {
        if (observed.isEmpty() || room.anchors.isEmpty()) return 0f
        val eval = evaluateMatch(observed, room, positionToleranceMeters, angularToleranceDeg)
        return eval.confidence
    }

    /**
     * Pick the best saved room for a set of observed anchors, or null when no
     * room reaches [minimumConfidence].
     */
    fun matchRoom(
        observed: List<PersistedAnchor>,
        rooms: List<RoomProfile>,
        minimumConfidence: Float = DEFAULT_MIN_MATCH_CONFIDENCE,
        positionToleranceMeters: Float = DEFAULT_POSITION_TOLERANCE_METERS,
        angularToleranceDeg: Float = DEFAULT_ANGULAR_TOLERANCE_DEG,
    ): RoomMatch? {
        if (observed.isEmpty() || rooms.isEmpty()) return null
        var best: RoomMatch? = null
        for (room in rooms) {
            val eval = evaluateMatch(observed, room, positionToleranceMeters, angularToleranceDeg)
            val candidate = RoomMatch(room, eval.confidence, eval.matchedAnchorIds)
            val current = best
            if (current == null ||
                candidate.confidence > current.confidence ||
                (candidate.confidence == current.confidence && candidate.room.id < current.room.id)
            ) {
                best = candidate
            }
        }
        val winner = best ?: return null
        return if (winner.confidence >= minimumConfidence) winner else null
    }

    /** Auto-match [observed] anchors against the rooms currently stored. */
    fun matchRoom(
        observed: List<PersistedAnchor>,
        minimumConfidence: Float = DEFAULT_MIN_MATCH_CONFIDENCE,
        positionToleranceMeters: Float = DEFAULT_POSITION_TOLERANCE_METERS,
        angularToleranceDeg: Float = DEFAULT_ANGULAR_TOLERANCE_DEG,
    ): RoomMatch? = matchRoom(
        observed = observed,
        rooms = listRooms(),
        minimumConfidence = minimumConfidence,
        positionToleranceMeters = positionToleranceMeters,
        angularToleranceDeg = angularToleranceDeg,
    )

    private data class MatchEvaluation(
        val confidence: Float,
        val matchedAnchorIds: List<String>,
    )

    private fun evaluateMatch(
        observed: List<PersistedAnchor>,
        room: RoomProfile,
        positionToleranceMeters: Float,
        angularToleranceDeg: Float,
    ): MatchEvaluation {
        var weightedScore = 0f
        var totalWeight = 0f
        val matchedIds = mutableListOf<String>()
        for (obs in observed) {
            val weight = obs.confidence.coerceIn(0f, 1f)
            totalWeight += weight
            val saved = room.anchors.firstOrNull { it.anchorId == obs.anchorId }
                ?: room.anchors.firstOrNull { it.windowId == obs.windowId }
                ?: continue
            val positionScore = scoreError(
                error = distance(obs.x, obs.y, obs.z, saved.x, saved.y, saved.z),
                tolerance = positionToleranceMeters,
            )
            val yawError = abs(wrapDegrees(obs.yawDeg - saved.yawDeg))
            val pitchError = abs(obs.pitchDeg - saved.pitchDeg)
            val orientationScore = 0.7f * scoreError(yawError, angularToleranceDeg) +
                0.3f * scoreError(pitchError, angularToleranceDeg)
            val quality = (POSITION_WEIGHT * positionScore + ORIENTATION_WEIGHT * orientationScore)
                .coerceIn(0f, 1f)
            weightedScore += weight * quality
            matchedIds.add(saved.anchorId)
        }
        if (totalWeight <= 0f) return MatchEvaluation(0f, matchedIds)
        return MatchEvaluation((weightedScore / totalWeight).coerceIn(0f, 1f), matchedIds)
    }

    private fun scoreError(error: Float, tolerance: Float): Float {
        if (tolerance <= 0f) return if (error <= 1e-4f) 1f else 0f
        return (1f - error / tolerance).coerceIn(0f, 1f)
    }

    private fun distance(
        ax: Float, ay: Float, az: Float,
        bx: Float, by: Float, bz: Float,
    ): Float {
        val dx = ax - bx
        val dy = ay - by
        val dz = az - bz
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun wrapDegrees(deg: Float): Float {
        var wrapped = (deg + 180f) % 360f
        if (wrapped < 0f) wrapped += 360f
        return wrapped - 180f
    }

    // ── Drift smoothing ─────────────────────────────────────────────────────

    /**
     * Smoothly apply a 6DoF drift correction to every anchor.
     *
     * Only `smoothing.coerceIn(0f, 1f)` of the correction is applied per call,
     * which lets callers converge on a large correction over multiple frames
     * instead of snapping anchors. A factor of 1 applies the full correction.
     */
    fun applyDriftCorrection(
        anchors: List<PersistedAnchor>,
        correction: DriftCorrection,
        smoothing: Float = DEFAULT_DRIFT_SMOOTHING,
    ): List<PersistedAnchor> {
        val alpha = smoothing.coerceIn(0f, 1f)
        if (alpha == 0f || anchors.isEmpty()) return anchors
        val sx = correction.dx * alpha
        val sy = correction.dy * alpha
        val sz = correction.dz * alpha
        val syaw = correction.dyawDeg * alpha
        val spitch = correction.dpitchDeg * alpha
        return anchors.map { anchor ->
            anchor.copy(
                x = anchor.x + sx,
                y = anchor.y + sy,
                z = anchor.z + sz,
                yawDeg = anchor.yawDeg + syaw,
                pitchDeg = anchor.pitchDeg + spitch,
            )
        }
    }

    fun applyDriftCorrection(
        room: RoomProfile,
        correction: DriftCorrection,
        smoothing: Float = DEFAULT_DRIFT_SMOOTHING,
    ): RoomProfile = room.copy(anchors = applyDriftCorrection(room.anchors, correction, smoothing))

    /**
     * Convenience overload for callers that don't construct a [DriftCorrection].
     * When [persist] is true the corrected room is also stored (and written to
     * disk when configured).
     */
    fun applyDriftCorrection(
        room: RoomProfile,
        dx: Float,
        dy: Float,
        dz: Float,
        dyawDeg: Float = 0f,
        dpitchDeg: Float = 0f,
        smoothing: Float = DEFAULT_DRIFT_SMOOTHING,
        persist: Boolean = false,
    ): RoomProfile {
        val corrected = applyDriftCorrection(
            room = room,
            correction = DriftCorrection(dx, dy, dz, dyawDeg, dpitchDeg),
            smoothing = smoothing,
        )
        if (persist) saveRoom(corrected)
        return corrected
    }

    // ── Stale anchor pruning ────────────────────────────────────────────────

    /**
     * Remove anchors not seen within [maxAgeMs] of [nowMs] or whose confidence
     * is below [minimumConfidence]. Anchors with a future timestamp are kept.
     */
    fun pruneStaleAnchors(
        anchors: List<PersistedAnchor>,
        nowMs: Long,
        maxAgeMs: Long = DEFAULT_STALE_AFTER_MS,
        minimumConfidence: Float = 0f,
    ): List<PersistedAnchor> = anchors.filter { anchor ->
        val age = nowMs - anchor.lastSeenMs
        val fresh = anchor.lastSeenMs >= nowMs || age <= maxAgeMs
        val confident = anchor.confidence >= minimumConfidence
        fresh && confident
    }

    /** Prune stale anchors from [room] and return the updated copy. */
    fun pruneStaleAnchors(
        room: RoomProfile,
        nowMs: Long,
        maxAgeMs: Long = DEFAULT_STALE_AFTER_MS,
        minimumConfidence: Float = 0f,
    ): RoomProfile = room.copy(
        anchors = pruneStaleAnchors(room.anchors, nowMs, maxAgeMs, minimumConfidence),
    )

    /** Prune stale anchors across every stored room, optionally persisting changes. */
    fun pruneAllRooms(
        nowMs: Long,
        maxAgeMs: Long = DEFAULT_STALE_AFTER_MS,
        minimumConfidence: Float = 0f,
        persist: Boolean = true,
    ): List<RoomProfile> {
        val updated = listRooms().map { room ->
            val pruned = pruneStaleAnchors(room, nowMs, maxAgeMs, minimumConfidence)
            if (persist && pruned != room) saveRoom(pruned)
            pruned
        }
        return updated
    }

    companion object {
        const val ROOMS_SUBDIR = "rooms"
        const val ROOM_FILE_SUFFIX = ".json"

        const val DEFAULT_POSITION_TOLERANCE_METERS = 0.25f
        const val DEFAULT_ANGULAR_TOLERANCE_DEG = 20f
        const val DEFAULT_MIN_MATCH_CONFIDENCE = 0.5f
        const val DEFAULT_DRIFT_SMOOTHING = 0.5f
        const val DEFAULT_STALE_AFTER_MS = 30L * 24L * 60L * 60L * 1000L

        private const val POSITION_WEIGHT = 0.8f
        private const val ORIENTATION_WEIGHT = 0.2f

        val json: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }
    }
}
