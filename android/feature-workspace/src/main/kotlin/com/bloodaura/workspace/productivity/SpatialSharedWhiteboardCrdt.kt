package com.bloodaura.workspace.productivity

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.TreeMap
import java.util.TreeSet
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// ────────────────────────────────────────────────────────────────────────────
// Hybrid Logical Clock (HLC)
// ────────────────────────────────────────────────────────────────────────────

/**
 * A Hybrid Logical Clock timestamp with a deterministic total order.
 *
 * Ordering is lexicographic over `(physicalMillis, logical, nodeId)`. The
 * [nodeId] tie-breaker guarantees that concurrent events generated at the same
 * physical/logical instant on different XREAL Aura headsets still have a
 * unique, reproducible winner across every replica.
 *
 * [format] and [CrdtHlc.parse] provide a compact wire representation such as
 * `"1766793600000:4:aura-headset-2"`. The node id may itself contain `:`; only
 * the first two separators are significant.
 */
@Serializable
data class CrdtHlc(
    val physicalMillis: Long,
    val logical: Long = 0L,
    val nodeId: String = "",
) : Comparable<CrdtHlc> {
    override fun compareTo(other: CrdtHlc): Int {
        val byPhysical = physicalMillis.compareTo(other.physicalMillis)
        if (byPhysical != 0) return byPhysical
        val byLogical = logical.compareTo(other.logical)
        if (byLogical != 0) return byLogical
        return nodeId.compareTo(other.nodeId)
    }

    fun format(): String = "$physicalMillis:$logical:$nodeId"

    override fun toString(): String = format()

    companion object {
        /** Sentinel strictly below every real HLC (including `physicalMillis == 0`). */
        val ZERO: CrdtHlc = CrdtHlc(physicalMillis = 0L, logical = 0L, nodeId = "")

        fun parse(value: String): CrdtHlc {
            val parts = value.split(':', limit = 3)
            require(parts.size == 3) { "Invalid CRDT HLC: $value" }
            val physical = parts[0].toLongOrNull()
                ?: throw IllegalArgumentException("Invalid CRDT HLC physical millis: $value")
            val logical = parts[1].toLongOrNull()
                ?: throw IllegalArgumentException("Invalid CRDT HLC logical counter: $value")
            return CrdtHlc(physicalMillis = physical, logical = logical, nodeId = parts[2])
        }

        /** Returns the later of [a] and [b], tolerating nulls. */
        fun max(a: CrdtHlc?, b: CrdtHlc?): CrdtHlc? = when {
            a == null -> b
            b == null -> a
            a >= b -> a
            else -> b
        }
    }
}

/**
 * Stateful HLC generator for one whiteboard replica (one Aura headset).
 *
 * [tick] mints a strictly increasing timestamp for a local operation.
 * [observe] folds an already-merged remote timestamp into the clock without
 * producing an event; it intentionally does not read the wall clock so that
 * replicas which have merged the exact same operation set hold bit-identical
 * physical/logical clock components. [receive] implements the classic HLC
 * receive rule and returns a fresh local event timestamp greater than both the
 * local clock and [remote].
 */
class CrdtHybridLogicalClock(
    nodeId: String,
    private val wallClock: () -> Long = { System.currentTimeMillis() },
) {
    val nodeId: String = nodeId.trim().ifEmpty { "local" }

    private var physical: Long = 0L
    private var logical: Long = 0L

    /** Current clock value stamped with this clock's [nodeId]. */
    val last: CrdtHlc
        get() = CrdtHlc(physicalMillis = physical, logical = logical, nodeId = nodeId)

    /** Generates the next strictly greater local event timestamp. */
    fun tick(): CrdtHlc {
        val wall = wallClock().coerceAtLeast(0L)
        if (wall > physical) {
            physical = wall
            logical = 0L
        } else if (logical == Long.MAX_VALUE) {
            physical += 1L
            logical = 0L
        } else {
            logical += 1L
        }
        return last
    }

    /** Advances the clock so future local ticks are greater than [remote]. */
    fun observe(remote: CrdtHlc) {
        if (remote.physicalMillis > physical ||
            (remote.physicalMillis == physical && remote.logical > logical)
        ) {
            physical = remote.physicalMillis
            logical = remote.logical
        }
    }

    /**
     * Classic HLC receive: merges [remote] and the wall clock, then emits a
     * local timestamp strictly greater than the previous local clock and
     * [remote].
     */
    fun receive(remote: CrdtHlc): CrdtHlc {
        val wall = wallClock().coerceAtLeast(0L)
        val nextPhysical = maxOf(physical, wall, remote.physicalMillis)
        when {
            nextPhysical == physical && nextPhysical == remote.physicalMillis -> {
                val base = maxOf(logical, remote.logical)
                if (base == Long.MAX_VALUE) {
                    physical = nextPhysical + 1L
                    logical = 0L
                } else {
                    physical = nextPhysical
                    logical = base + 1L
                }
            }

            nextPhysical == physical -> {
                if (logical == Long.MAX_VALUE) {
                    physical = nextPhysical + 1L
                    logical = 0L
                } else {
                    physical = nextPhysical
                    logical += 1L
                }
            }

            nextPhysical == remote.physicalMillis -> {
                if (remote.logical == Long.MAX_VALUE) {
                    physical = nextPhysical + 1L
                    logical = 0L
                } else {
                    physical = nextPhysical
                    logical = remote.logical + 1L
                }
            }

            else -> {
                physical = nextPhysical
                logical = 0L
            }
        }
        return last
    }
}

// ────────────────────────────────────────────────────────────────────────────
// 3D geometry
// ────────────────────────────────────────────────────────────────────────────

/** Immutable 3D vector / point in the shared whiteboard's metre space. */
@Serializable
data class CrdtVec3(
    val x: Float,
    val y: Float,
    val z: Float = 0f,
) {
    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    operator fun plus(other: CrdtVec3): CrdtVec3 = CrdtVec3(x + other.x, y + other.y, z + other.z)

    operator fun minus(other: CrdtVec3): CrdtVec3 = CrdtVec3(x - other.x, y - other.y, z - other.z)

    fun scaled(factor: Float): CrdtVec3 = CrdtVec3(x * factor, y * factor, z * factor)

    fun distanceTo(other: CrdtVec3): Float {
        val dx = x - other.x
        val dy = y - other.y
        val dz = z - other.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    companion object {
        val ZERO: CrdtVec3 = CrdtVec3(0f, 0f, 0f)
    }
}

/** Axis-aligned 3D bounding box used for spatial hit-testing of strokes. */
@Serializable
data class CrdtBounds(
    val minX: Float,
    val minY: Float,
    val minZ: Float,
    val maxX: Float,
    val maxY: Float,
    val maxZ: Float,
) {
    init {
        require(minX <= maxX && minY <= maxY && minZ <= maxZ) {
            "CrdtBounds minimum coordinates must not exceed maximum coordinates"
        }
    }

    val width: Float get() = maxX - minX
    val height: Float get() = maxY - minY
    val depth: Float get() = maxZ - minZ

    fun contains(point: CrdtVec3, padding: Float = 0f): Boolean {
        val pad = if (padding.isFinite() && padding > 0f) padding else 0f
        return point.isFinite() &&
            point.x >= minX - pad && point.x <= maxX + pad &&
            point.y >= minY - pad && point.y <= maxY + pad &&
            point.z >= minZ - pad && point.z <= maxZ + pad
    }

    companion object {
        /** Tight bounding box of all points, or null when the list is empty / non-finite. */
        fun fromPoints(points: List<CrdtVec3>): CrdtBounds? {
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var minZ = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            var maxZ = Float.NEGATIVE_INFINITY
            var found = false
            for (point in points) {
                if (!point.isFinite()) continue
                minX = min(minX, point.x)
                minY = min(minY, point.y)
                minZ = min(minZ, point.z)
                maxX = max(maxX, point.x)
                maxY = max(maxY, point.y)
                maxZ = max(maxZ, point.z)
                found = true
            }
            if (!found) return null
            return CrdtBounds(minX, minY, minZ, maxX, maxY, maxZ)
        }
    }
}

// ────────────────────────────────────────────────────────────────────────────
// LWW-Element-Set registers & stroke records
// ────────────────────────────────────────────────────────────────────────────

/**
 * One last-writer-wins register. [timestamp] is compared with [CrdtHlc]'s
 * total order, so merging the same two registers in either direction picks the
 * exact same winner.
 */
@Serializable
data class CrdtField<T>(
    val value: T,
    val timestamp: CrdtHlc,
)

/**
 * Per-property LWW slot. A `null` [value] is a per-key property tombstone,
 * which lets concurrent property removals merge cleanly with re-sets without
 * resurrecting stale keys from an older `create` operation.
 */
@Serializable
data class CrdtPropertySlot(
    val value: String? = null,
    val timestamp: CrdtHlc,
) {
    val isRemoved: Boolean get() = value == null
}

/**
 * The complete CRDT state for one whiteboard stroke.
 *
 * Membership follows an LWW-Element-Set: [createdAt] is the latest add
 * timestamp and [deletedAt] is the latest remove/tombstone timestamp. The
 * stroke is visible iff it has been created and its add is newer than its
 * remove. Every mutable attribute (geometry, colour, width, position and each
 * property key) is an independent LWW register, so concurrent moves and
 * property edits made on different headsets both survive a merge.
 *
 * A record may temporarily exist with a null [createdAt] when a move,
 * property edit or delete delta arrives before its create delta. Keeping that
 * partial record is what makes merge order-independent; it becomes visible as
 * soon as the create arrives and is otherwise a tombstone eligible for GC.
 */
@Serializable
data class CrdtStrokeRecord(
    val id: String,
    val createdAt: CrdtHlc? = null,
    val deletedAt: CrdtHlc? = null,
    val points: CrdtField<List<CrdtVec3>>? = null,
    val colorHex: CrdtField<String>? = null,
    val strokeWidth: CrdtField<Float>? = null,
    val position: CrdtField<CrdtVec3>? = null,
    val properties: Map<String, CrdtPropertySlot> = emptyMap(),
) {
    /** LWW-Element-Set membership test. */
    val isAlive: Boolean
        get() {
            val created = createdAt ?: return false
            val deleted = deletedAt ?: return true
            return created > deleted
        }

    /** True when a delete has been observed and the stroke is not currently alive. */
    val isTombstone: Boolean
        get() = deletedAt != null && !isAlive

    /** Materialises the visible stroke snapshot, or null when deleted / never created. */
    fun toStroke(): CrdtStroke? {
        if (!isAlive) return null
        val sortedProperties = LinkedHashMap<String, String>()
        for (key in properties.keys.sorted()) {
            val value = properties.getValue(key).value
            if (value != null) sortedProperties[key] = value
        }
        return CrdtStroke(
            id = id,
            points = points?.value ?: emptyList(),
            colorHex = colorHex?.value ?: CrdtStroke.DEFAULT_STROKE_COLOR,
            strokeWidth = strokeWidth?.value ?: 1f,
            position = position?.value ?: CrdtVec3.ZERO,
            properties = sortedProperties,
        )
    }

    /** Canonical copy with deterministically ordered property keys. */
    fun canonical(): CrdtStrokeRecord = copy(properties = properties.toSortedMap())

    /**
     * Joins two replicas' records for the same stroke id. Field-by-field max
     * over HLC timestamps makes this operation commutative, associative and
     * idempotent.
     */
    fun mergedWith(other: CrdtStrokeRecord): CrdtStrokeRecord {
        require(id == other.id) { "Cannot merge CRDT records for different strokes: $id vs ${other.id}" }
        return CrdtStrokeRecord(
            id = id,
            createdAt = crdtMaxHlc(createdAt, other.createdAt),
            deletedAt = crdtMaxHlc(deletedAt, other.deletedAt),
            points = crdtMergeField(points, other.points),
            colorHex = crdtMergeField(colorHex, other.colorHex),
            strokeWidth = crdtMergeField(strokeWidth, other.strokeWidth),
            position = crdtMergeField(position, other.position),
            properties = crdtMergeProperties(properties, other.properties),
        )
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Operations, version vectors, snapshot and persisted document
// ────────────────────────────────────────────────────────────────────────────

/**
 * A single immutable, serializable whiteboard delta authored by one replica.
 *
 * Every operation carries `(origin, sequence)` for compact version-vector
 * delta sync and an HLC [timestamp] used as its LWW register timestamp.
 */
@Serializable
sealed interface CrdtOperation {
    val origin: String
    val sequence: Long
    val timestamp: CrdtHlc
    val strokeId: String

    @Serializable
    @SerialName("stroke_create")
    data class CreateStroke(
        override val origin: String,
        override val sequence: Long,
        override val timestamp: CrdtHlc,
        override val strokeId: String,
        val points: List<CrdtVec3>,
        val colorHex: String = CrdtStroke.DEFAULT_STROKE_COLOR,
        val strokeWidth: Float = 1f,
        val position: CrdtVec3 = CrdtVec3.ZERO,
        val properties: Map<String, String> = emptyMap(),
    ) : CrdtOperation

    @Serializable
    @SerialName("stroke_move")
    data class MoveStroke(
        override val origin: String,
        override val sequence: Long,
        override val timestamp: CrdtHlc,
        override val strokeId: String,
        val position: CrdtVec3,
    ) : CrdtOperation

    @Serializable
    @SerialName("stroke_set_property")
    data class SetProperty(
        override val origin: String,
        override val sequence: Long,
        override val timestamp: CrdtHlc,
        override val strokeId: String,
        val key: String,
        val value: String,
    ) : CrdtOperation

    @Serializable
    @SerialName("stroke_remove_property")
    data class RemoveProperty(
        override val origin: String,
        override val sequence: Long,
        override val timestamp: CrdtHlc,
        override val strokeId: String,
        val key: String,
    ) : CrdtOperation

    @Serializable
    @SerialName("stroke_delete")
    data class DeleteStroke(
        override val origin: String,
        override val sequence: Long,
        override val timestamp: CrdtHlc,
        override val strokeId: String,
    ) : CrdtOperation
}

/**
 * Version-vector summary of the contiguous operations a replica has applied,
 * keyed by operation origin. Used by [SpatialSharedWhiteboardCrdt.deltasSince]
 * to send only the operations a peer is missing.
 */
@Serializable
data class CrdtVersionVector(
    val entries: Map<String, Long> = emptyMap(),
) {
    operator fun get(origin: String): Long = entries[origin] ?: 0L

    val isEmpty: Boolean get() = entries.values.all { it <= 0L }

    /** Returns a new vector with [origin] advanced to at least [sequence]. */
    fun with(origin: String, sequence: Long): CrdtVersionVector {
        if (sequence <= 0L) return this
        if (sequence <= this[origin]) return this
        val updated = entries.filterValues { it > 0L }.toSortedMap()
        updated[origin] = sequence
        return CrdtVersionVector(updated)
    }

    /** Pointwise max of two vectors. */
    fun merge(other: CrdtVersionVector): CrdtVersionVector {
        if (other.entries.isEmpty()) return this
        val updated = entries.filterValues { it > 0L }.toSortedMap()
        for ((origin, sequence) in other.entries) {
            if (sequence > (updated[origin] ?: 0L)) updated[origin] = sequence
        }
        return CrdtVersionVector(updated)
    }

    /** True when this vector covers every operation covered by [other]. */
    fun dominates(other: CrdtVersionVector): Boolean =
        other.entries.all { (origin, sequence) -> this[origin] >= sequence }

    companion object {
        val EMPTY: CrdtVersionVector = CrdtVersionVector()
    }
}

/**
 * Renderable 3D stroke stored in the shared whiteboard. [position] is an
 * independent translation offset applied to [points]; [worldPoints] exposes
 * the translated geometry used for rendering and hit-testing.
 */
@Serializable
data class CrdtStroke(
    val id: String,
    val points: List<CrdtVec3>,
    val colorHex: String = DEFAULT_STROKE_COLOR,
    val strokeWidth: Float = 1f,
    val position: CrdtVec3 = CrdtVec3.ZERO,
    val properties: Map<String, String> = emptyMap(),
) {
    val worldPoints: List<CrdtVec3>
        get() = if (position == CrdtVec3.ZERO) points else points.map { it + position }

    val bounds: CrdtBounds?
        get() = CrdtBounds.fromPoints(worldPoints)

    fun property(key: String): String? = properties[key]

    companion object {
        const val DEFAULT_STROKE_COLOR: String = "#FF2E58"
    }
}

/**
 * Canonical, JSON-serializable view of the visible board (tombstones excluded,
 * strokes sorted by id, properties sorted by key). Two converged replicas
 * produce byte-for-byte identical snapshot JSON.
 */
@Serializable
data class CrdtBoardSnapshot(
    val strokes: List<CrdtStroke> = emptyList(),
) {
    val strokeCount: Int get() = strokes.size
    val isEmpty: Boolean get() = strokes.isEmpty()

    fun stroke(strokeId: String): CrdtStroke? = strokes.firstOrNull { it.id == strokeId }

    fun toJson(prettyPrint: Boolean = false): String = crdtJson(prettyPrint).encodeToString(this)

    companion object {
        fun fromJson(json: String): CrdtBoardSnapshot =
            crdtJson(pretty = false).decodeFromString<CrdtBoardSnapshot>(json)
    }
}

/**
 * Full persisted CRDT document: visible + tombstoned records with all LWW
 * register timestamps, the operation log, HLC watermark and GC horizon.
 * Everything is stored in canonical sorted order so exporting the same
 * converged state from any replica yields bit-identical JSON.
 */
@Serializable
data class CrdtBoardDocument(
    val schemaVersion: Int = 1,
    val hlc: CrdtHlc = CrdtHlc(0L, 0L, ""),
    val gcHorizon: CrdtHlc? = null,
    val records: List<CrdtStrokeRecord> = emptyList(),
    val operations: List<CrdtOperation> = emptyList(),
) {
    fun toJson(prettyPrint: Boolean = false): String = crdtJson(prettyPrint).encodeToString(this)

    companion object {
        fun fromJson(json: String): CrdtBoardDocument =
            crdtJson(pretty = false).decodeFromString<CrdtBoardDocument>(json)
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Internal merge helpers
// ────────────────────────────────────────────────────────────────────────────

private fun crdtJson(pretty: Boolean): Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
    prettyPrint = pretty
    classDiscriminator = "op"
}

private fun crdtMaxHlc(a: CrdtHlc?, b: CrdtHlc?): CrdtHlc? = when {
    a == null -> b
    b == null -> a
    a >= b -> a
    else -> b
}

private fun <T> crdtMergeField(existing: CrdtField<T>?, incoming: CrdtField<T>?): CrdtField<T>? {
    if (existing == null) return incoming
    if (incoming == null) return existing
    return if (incoming.timestamp > existing.timestamp) incoming else existing
}

private fun crdtMergePropertySlot(
    existing: CrdtPropertySlot?,
    incoming: CrdtPropertySlot?,
): CrdtPropertySlot? {
    if (existing == null) return incoming
    if (incoming == null) return existing
    if (incoming.timestamp > existing.timestamp) return incoming
    if (existing.timestamp > incoming.timestamp) return existing
    // Equal HLCs are not producible by valid replicas (nodeId tie-breaks), but
    // keep the merge total and deterministic even for hand-crafted input.
    val left = existing.value
    val right = incoming.value
    return when {
        left == right -> existing
        left == null -> incoming
        right == null -> existing
        right > left -> incoming
        else -> existing
    }
}

private fun crdtMergeProperties(
    first: Map<String, CrdtPropertySlot>,
    second: Map<String, CrdtPropertySlot>,
): Map<String, CrdtPropertySlot> {
    val result = TreeMap<String, CrdtPropertySlot>(first)
    for ((key, slot) in second) {
        result[key] = crdtMergePropertySlot(result[key], slot)!!
    }
    return result
}

private fun crdtOperationKey(operation: CrdtOperation): String = "${operation.origin}#${operation.sequence}"

private fun CrdtOperation.canonicalForCrdt(): CrdtOperation = when (this) {
    is CrdtOperation.CreateStroke -> copy(properties = properties.toSortedMap())
    else -> this
}

private fun CrdtOperation.isValidForCrdt(): Boolean {
    if (origin.isBlank() || sequence < 1L) return false
    if (timestamp.physicalMillis < 0L || timestamp.logical < 0L || timestamp.nodeId.isBlank()) return false
    if (strokeId.isBlank()) return false
    return when (this) {
        is CrdtOperation.CreateStroke ->
            points.isNotEmpty() &&
                points.all { it.isFinite() } &&
                position.isFinite() &&
                strokeWidth.isFinite() &&
                strokeWidth > 0f &&
                colorHex.isNotBlank() &&
                properties.keys.all { it.isNotBlank() }

        is CrdtOperation.MoveStroke -> position.isFinite()
        is CrdtOperation.SetProperty -> key.isNotBlank()
        is CrdtOperation.RemoveProperty -> key.isNotBlank()
        is CrdtOperation.DeleteStroke -> true
    }
}

// ────────────────────────────────────────────────────────────────────────────
// Shared whiteboard CRDT engine
// ────────────────────────────────────────────────────────────────────────────

/**
 * Collaborative 3D spatial whiteboard CRDT for multiple XREAL Aura headsets
 * sharing a board over LAN.
 *
 * Model:
 *  - **Hybrid Logical Clock** ([CrdtHybridLogicalClock]) timestamps every
 *    local mutation and advances on every observed remote timestamp.
 *  - **LWW-Element-Set membership**: a stroke is visible iff its latest
 *    `CreateStroke` timestamp is newer than its latest `DeleteStroke`
 *    tombstone.
 *  - **Per-field LWW registers**: geometry, colour, width, position (moves)
 *    and each individual property key merge independently. Concurrent move +
 *    property mutation both survive; concurrent edits to the same field are
 *    resolved by the HLC total order.
 *  - **Strong convergence**: [merge] is commutative, associative and
 *    idempotent. Deltas may arrive in any order, be duplicated or replayed;
 *    every replica with the same operation set converges to bit-identical
 *    [snapshot] JSON and [toJson] documents.
 *  - **Compact delta sync**: [deltasSince] with a [CrdtVersionVector] sends
 *    only operations a peer has not applied (or with an HLC watermark via
 *    [deltasSince] overload), tolerating out-of-order delivery with a
 *    conservative contiguous version vector.
 *  - **Tombstone GC**: [garbageCollectTombstones] purges tombstones at or
 *    below a cluster stability horizon while a persisted GC horizon prevents
 *    late stale deltas from resurrecting deleted strokes.
 *  - **JSON serialization**: [toJson] / [fromJson] round-trip the complete
 *    CRDT state (including tombstones and op log) deterministically.
 *
 * Mutating methods are thread-safe. [wallClock] is injected for deterministic
 * tests.
 */
class SpatialSharedWhiteboardCrdt(
    replicaId: String = "local",
    private val wallClock: () -> Long = { System.currentTimeMillis() },
) {
    val replicaId: String = replicaId.trim().ifEmpty { "local" }

    private val hlc: CrdtHybridLogicalClock = CrdtHybridLogicalClock(this.replicaId, wallClock)
    private val records: TreeMap<String, CrdtStrokeRecord> = TreeMap()
    private val opLog: LinkedHashMap<String, CrdtOperation> = LinkedHashMap()
    private val pendingSequences: TreeMap<String, TreeSet<Long>> = TreeMap()
    private val appliedSequences: TreeMap<String, Long> = TreeMap()

    private var localSequence: Long = 0L

    /** Highest GC horizon applied to this replica, persisted across JSON round-trips. */
    var gcHorizon: CrdtHlc? = null
        private set

    /** Current HLC value stamped with this replica's node id. */
    val lastHlc: CrdtHlc get() = hlc.last

    /** Number of local operations minted so far (also the last local sequence). */
    val localSequenceNumber: Long get() = localSequence

    /** Contiguous per-origin sequence watermark used for delta sync. */
    val clock: CrdtVersionVector
        get() = CrdtVersionVector(appliedSequences.filterValues { it > 0L }.toSortedMap())

    val operationCount: Int get() = opLog.size
    val strokeCount: Int get() = records.values.count { it.isAlive }
    val tombstoneCount: Int get() = records.values.count { it.isTombstone }

    // ── Local mutations ───────────────────────────────────────────────────

    /**
     * Creates a new 3D stroke and records the corresponding delta locally.
     * Returns the generated [CrdtOperation.CreateStroke] so the caller can
     * broadcast it to LAN peers.
     *
     * When [strokeId] is omitted a collision-free id derived from the replica
     * id and next sequence is generated. Explicitly reusing the id of a
     * tombstoned stroke is allowed and resurrects it with a newer add
     * timestamp (LWW-Element-Set add).
     */
    fun createStroke(
        points: List<CrdtVec3>,
        colorHex: String = CrdtStroke.DEFAULT_STROKE_COLOR,
        strokeWidth: Float = 1f,
        position: CrdtVec3 = CrdtVec3.ZERO,
        properties: Map<String, String> = emptyMap(),
        strokeId: String? = null,
    ): CrdtOperation.CreateStroke {
        require(points.isNotEmpty()) { "A CRDT stroke requires at least one point" }
        require(points.all { it.isFinite() }) { "Stroke points must be finite" }
        require(position.isFinite()) { "Stroke position must be finite" }
        require(strokeWidth.isFinite() && strokeWidth > 0f) { "Stroke width must be finite and positive" }
        require(colorHex.isNotBlank()) { "Stroke colour must not be blank" }
        require(properties.keys.all { it.isNotBlank() }) { "Property keys must not be blank" }

        val nextSequence = localSequence + 1L
        val id = if (strokeId == null) {
            "$replicaId-stroke-$nextSequence"
        } else {
            require(strokeId.isNotBlank()) { "Stroke id must not be blank" }
            strokeId
        }
        require(records[id]?.isAlive != true) { "Stroke '$id' already exists" }

        val timestamp = hlc.tick()
        val operation = CrdtOperation.CreateStroke(
            origin = replicaId,
            sequence = nextSequence,
            timestamp = timestamp,
            strokeId = id,
            points = points.toList(),
            colorHex = colorHex,
            strokeWidth = strokeWidth,
            position = position,
            properties = properties.toSortedMap(),
        )
        merge(operation)
        return operation
    }

    /**
     * Mutates one property key on an alive stroke. Returns the generated delta,
     * or null when the stroke is unknown / deleted.
     */
    fun setProperty(strokeId: String, key: String, value: String): CrdtOperation.SetProperty? {
        require(key.isNotBlank()) { "Property key must not be blank" }
        val record = records[strokeId]
        if (record == null || !record.isAlive) return null
        val timestamp = hlc.tick()
        val operation = CrdtOperation.SetProperty(
            origin = replicaId,
            sequence = localSequence + 1L,
            timestamp = timestamp,
            strokeId = strokeId,
            key = key,
            value = value,
        )
        merge(operation)
        return operation
    }

    /**
     * Removes a property key from an alive stroke by writing a per-key
     * tombstone. Returns null when the stroke is missing/deleted or the key is
     * not currently set.
     */
    fun removeProperty(strokeId: String, key: String): CrdtOperation.RemoveProperty? {
        require(key.isNotBlank()) { "Property key must not be blank" }
        val record = records[strokeId]
        if (record == null || !record.isAlive) return null
        if (record.properties[key]?.value == null) return null
        val timestamp = hlc.tick()
        val operation = CrdtOperation.RemoveProperty(
            origin = replicaId,
            sequence = localSequence + 1L,
            timestamp = timestamp,
            strokeId = strokeId,
            key = key,
        )
        merge(operation)
        return operation
    }

    /**
     * Moves an alive stroke to an absolute [CrdtVec3] offset in board space.
     * Moves are absolute LWW writes, so reordering or duplicating move deltas
     * is harmless.
     */
    fun moveStroke(strokeId: String, position: CrdtVec3): CrdtOperation.MoveStroke? {
        require(position.isFinite()) { "Stroke position must be finite" }
        val record = records[strokeId]
        if (record == null || !record.isAlive) return null
        val timestamp = hlc.tick()
        val operation = CrdtOperation.MoveStroke(
            origin = replicaId,
            sequence = localSequence + 1L,
            timestamp = timestamp,
            strokeId = strokeId,
            position = position,
        )
        merge(operation)
        return operation
    }

    /** Convenience relative move: translates the stroke by [delta]. */
    fun moveStrokeBy(strokeId: String, delta: CrdtVec3): CrdtOperation.MoveStroke? {
        require(delta.isFinite()) { "Move delta must be finite" }
        val record = records[strokeId]
        if (record == null || !record.isAlive) return null
        val current = record.position?.value ?: CrdtVec3.ZERO
        return moveStroke(strokeId, current + delta)
    }

    /**
     * Tombstones an alive stroke. Returns the generated delta, or null when
     * the stroke is missing or already deleted.
     */
    fun deleteStroke(strokeId: String): CrdtOperation.DeleteStroke? {
        val record = records[strokeId]
        if (record == null || !record.isAlive) return null
        val timestamp = hlc.tick()
        val operation = CrdtOperation.DeleteStroke(
            origin = replicaId,
            sequence = localSequence + 1L,
            timestamp = timestamp,
            strokeId = strokeId,
        )
        merge(operation)
        return operation
    }

    // ── Delta merge ───────────────────────────────────────────────────────

    /**
     * Merges one operation into the board. Returns true when the operation was
     * not previously present in the op log; replayed duplicates are still
     * applied idempotently and return false. Invalid operations are ignored.
     */
    @Synchronized
    fun merge(operation: CrdtOperation): Boolean {
        if (!operation.isValidForCrdt()) return false
        val canonical = operation.canonicalForCrdt()
        val key = crdtOperationKey(canonical)
        val isNew = !opLog.containsKey(key)

        hlc.observe(canonical.timestamp)
        if (isNew) {
            opLog[key] = canonical
            trackSequence(canonical.origin, canonical.sequence)
            if (canonical.origin == replicaId && canonical.sequence > localSequence) {
                localSequence = canonical.sequence
            }
        }
        applyOperationToState(canonical)
        return isNew
    }

    /** Merges a batch of deltas, returning how many were newly applied. */
    fun merge(operations: Iterable<CrdtOperation>): Int {
        var newlyApplied = 0
        for (operation in operations) {
            if (merge(operation)) newlyApplied++
        }
        return newlyApplied
    }

    /**
     * Compact delta sync: returns every stored operation whose per-origin
     * sequence is greater than the corresponding entry in [remoteClock], sorted
     * deterministically by `(origin, sequence)`. Applying the result with
     * [merge] is idempotent and order-independent.
     */
    fun deltasSince(remoteClock: CrdtVersionVector): List<CrdtOperation> =
        opLog.values
            .asSequence()
            .filter { it.sequence > remoteClock[it.origin] }
            .sortedWith(compareBy<CrdtOperation>({ it.origin }, { it.sequence }))
            .toList()

    /**
     * HLC-watermark delta sync variant: returns all stored operations with a
     * timestamp strictly greater than [remoteClock]. Prefer the
     * [CrdtVersionVector] overload when causal completeness matters; this
     * overload is useful when peers exchange a simple max-HLC watermark.
     */
    fun deltasSince(remoteClock: CrdtHlc): List<CrdtOperation> =
        opLog.values
            .asSequence()
            .filter { it.timestamp > remoteClock }
            .sortedWith(compareBy<CrdtOperation>({ it.origin }, { it.sequence }))
            .toList()

    // ── Tombstone garbage collection ──────────────────────────────────────

    /**
     * Purges tombstoned records whose delete timestamp is at or below
     * [horizon], raising the persisted [gcHorizon] to the max of the previous
     * horizon and [horizon]. Returns the number of purged tombstones.
     *
     * [horizon] must be a cluster stability watermark: every replica that may
     * still send deltas has already observed all operations up to it. Stale
     * deltas at or below the horizon for unknown strokes are ignored from then
     * on, so they cannot resurrect a collected tombstone.
     */
    @Synchronized
    fun garbageCollectTombstones(horizon: CrdtHlc): Int {
        val currentHorizon = gcHorizon
        if (currentHorizon == null || horizon > currentHorizon) {
            gcHorizon = horizon
        }
        val toRemove = ArrayList<String>()
        for ((id, record) in records) {
            val deleted = record.deletedAt
            if (record.isTombstone && deleted != null && deleted <= horizon) {
                toRemove.add(id)
            }
        }
        for (id in toRemove) records.remove(id)
        return toRemove.size
    }

    /**
     * Convenience age-based GC: purges tombstones whose delete timestamp is at
     * least [maxAgeMillis] older than [nowMillis] (defaults to the injected
     * wall clock). Uses the same safety precondition as
     * [garbageCollectTombstones] — only call once peers have synced past the
     * resulting horizon.
     */
    fun garbageCollectTombstonesOlderThan(
        maxAgeMillis: Long,
        nowMillis: Long = wallClock(),
    ): Int {
        require(maxAgeMillis >= 0L) { "maxAgeMillis must be non-negative" }
        val cutoff = (nowMillis - maxAgeMillis).coerceAtLeast(0L)
        val horizon = CrdtHlc(physicalMillis = cutoff, logical = Long.MAX_VALUE, nodeId = "\uFFFF")
        return garbageCollectTombstones(horizon)
    }

    // ── Snapshot & JSON serialization ─────────────────────────────────────

    /** Immutable canonical snapshot of every visible stroke, sorted by id. */
    @Synchronized
    fun snapshot(): CrdtBoardSnapshot {
        val visible = ArrayList<CrdtStroke>(records.size)
        for (record in records.values) {
            if (!record.isAlive) continue
            record.toStroke()?.let { visible.add(it) }
        }
        return CrdtBoardSnapshot(strokes = visible)
    }

    /** Looks up one visible stroke by id. */
    @Synchronized
    fun stroke(strokeId: String): CrdtStroke? {
        val record = records[strokeId] ?: return null
        return record.toStroke()
    }

    /** Canonical JSON view of the visible board (deterministic across replicas). */
    fun toSnapshotJson(prettyPrint: Boolean = false): String = snapshot().toJson(prettyPrint)

    /** Full CRDT state (records, op log, HLC, GC horizon) as a serializable document. */
    @Synchronized
    fun exportDocument(): CrdtBoardDocument {
        val documentHlc = CrdtHlc(
            physicalMillis = hlc.last.physicalMillis,
            logical = hlc.last.logical,
            nodeId = "",
        )
        val sortedRecords = records.values.map { it.canonical() }
        val sortedOperations = opLog.values
            .map { it.canonicalForCrdt() }
            .sortedWith(compareBy<CrdtOperation>({ it.origin }, { it.sequence }))
        return CrdtBoardDocument(
            schemaVersion = CRDT_SCHEMA_VERSION,
            hlc = documentHlc,
            gcHorizon = gcHorizon,
            records = sortedRecords,
            operations = sortedOperations,
        )
    }

    /**
     * Serializes the complete CRDT state to deterministic JSON. Restore with
     * [SpatialSharedWhiteboardCrdt.fromJson].
     */
    fun toJson(prettyPrint: Boolean = false): String = exportDocument().toJson(prettyPrint)

    companion object {
        private const val CRDT_SCHEMA_VERSION: Int = 1

        /**
         * Restores (or joins) a board from JSON exported by [toJson]. Pass the
         * local headset's [replicaId] and [wallClock]; restored clocks and
         * local sequences continue monotonically to avoid id/timestamp reuse.
         */
        fun fromJson(
            json: String,
            replicaId: String = "local",
            wallClock: () -> Long = { System.currentTimeMillis() },
        ): SpatialSharedWhiteboardCrdt {
            val document = crdtJson(pretty = false).decodeFromString<CrdtBoardDocument>(json)
            return fromDocument(document, replicaId, wallClock)
        }

        /** Restores a board from an already-decoded [CrdtBoardDocument]. */
        fun fromDocument(
            document: CrdtBoardDocument,
            replicaId: String = "local",
            wallClock: () -> Long = { System.currentTimeMillis() },
        ): SpatialSharedWhiteboardCrdt {
            require(document.schemaVersion == CRDT_SCHEMA_VERSION) {
                "Unsupported CRDT board schema version ${document.schemaVersion}"
            }
            val engine = SpatialSharedWhiteboardCrdt(replicaId, wallClock)
            engine.restore(document)
            return engine
        }
    }

    // ── Internals ─────────────────────────────────────────────────────────

    private fun restore(document: CrdtBoardDocument) {
        if (document.hlc.physicalMillis > 0L || document.hlc.logical > 0L) {
            hlc.observe(document.hlc)
        }
        for (rawRecord in document.records) {
            val record = rawRecord.canonical()
            val existing = records[record.id]
            records[record.id] = if (existing == null) record else existing.mergedWith(record)
        }
        gcHorizon = document.gcHorizon
        for (operation in document.operations) {
            if (!operation.isValidForCrdt()) continue
            val canonical = operation.canonicalForCrdt()
            hlc.observe(canonical.timestamp)
            val key = crdtOperationKey(canonical)
            if (!opLog.containsKey(key)) {
                opLog[key] = canonical
                trackSequence(canonical.origin, canonical.sequence)
            }
            if (canonical.origin == replicaId && canonical.sequence > localSequence) {
                localSequence = canonical.sequence
            }
        }
    }

    private fun trackSequence(origin: String, sequence: Long) {
        if (sequence <= 0L) return
        val current = appliedSequences[origin] ?: 0L
        if (sequence <= current) return
        val pending = pendingSequences.getOrPut(origin) { TreeSet() }
        pending.add(sequence)
        var advanced = current
        while (pending.remove(advanced + 1L)) {
            advanced += 1L
        }
        appliedSequences[origin] = advanced
    }

    private fun applyOperationToState(operation: CrdtOperation) {
        val horizon = gcHorizon
        if (horizon != null && operation.timestamp <= horizon && !records.containsKey(operation.strokeId)) {
            return
        }
        when (operation) {
            is CrdtOperation.CreateStroke -> {
                val initialProperties = TreeMap<String, CrdtPropertySlot>()
                for (key in operation.properties.keys.sorted()) {
                    initialProperties[key] = CrdtPropertySlot(
                        value = operation.properties.getValue(key),
                        timestamp = operation.timestamp,
                    )
                }
                val created = CrdtStrokeRecord(
                    id = operation.strokeId,
                    createdAt = operation.timestamp,
                    points = CrdtField(operation.points.toList(), operation.timestamp),
                    colorHex = CrdtField(operation.colorHex, operation.timestamp),
                    strokeWidth = CrdtField(operation.strokeWidth, operation.timestamp),
                    position = CrdtField(operation.position, operation.timestamp),
                    properties = initialProperties,
                )
                val existing = records[operation.strokeId]
                records[operation.strokeId] = if (existing == null) created else existing.mergedWith(created)
            }

            is CrdtOperation.MoveStroke -> {
                val existing = records[operation.strokeId] ?: CrdtStrokeRecord(id = operation.strokeId)
                records[operation.strokeId] = existing.copy(
                    position = crdtMergeField(
                        existing.position,
                        CrdtField(operation.position, operation.timestamp),
                    ),
                )
            }

            is CrdtOperation.SetProperty -> {
                val existing = records[operation.strokeId] ?: CrdtStrokeRecord(id = operation.strokeId)
                val merged = crdtMergePropertySlot(
                    existing.properties[operation.key],
                    CrdtPropertySlot(value = operation.value, timestamp = operation.timestamp),
                )!!
                val updatedProperties = TreeMap<String, CrdtPropertySlot>(existing.properties)
                updatedProperties[operation.key] = merged
                records[operation.strokeId] = existing.copy(properties = updatedProperties)
            }

            is CrdtOperation.RemoveProperty -> {
                val existing = records[operation.strokeId] ?: CrdtStrokeRecord(id = operation.strokeId)
                val merged = crdtMergePropertySlot(
                    existing.properties[operation.key],
                    CrdtPropertySlot(value = null, timestamp = operation.timestamp),
                )!!
                val updatedProperties = TreeMap<String, CrdtPropertySlot>(existing.properties)
                updatedProperties[operation.key] = merged
                records[operation.strokeId] = existing.copy(properties = updatedProperties)
            }

            is CrdtOperation.DeleteStroke -> {
                val existing = records[operation.strokeId] ?: CrdtStrokeRecord(id = operation.strokeId)
                records[operation.strokeId] = existing.copy(
                    deletedAt = crdtMaxHlc(existing.deletedAt, operation.timestamp),
                )
            }
        }
    }
}
