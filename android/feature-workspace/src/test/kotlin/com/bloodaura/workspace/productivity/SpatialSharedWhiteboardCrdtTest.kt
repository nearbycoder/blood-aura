package com.bloodaura.workspace.productivity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SpatialSharedWhiteboardCrdtTest {

    private fun engine(
        peerId: String = "peer-a",
        clock: () -> Long = { 1_000L },
    ): SpatialSharedWhiteboardCrdt = SpatialSharedWhiteboardCrdt(
        replicaId = peerId,
        wallClock = clock,
    )

    private fun points(vararg coords: Float): List<CrdtVec3> =
        coords.toList().chunked(3).map { CrdtVec3(it[0], it[1], it.getOrElse(2) { 0f }) }

    private fun allOps(engine: SpatialSharedWhiteboardCrdt): List<CrdtOperation> =
        engine.deltasSince(CrdtVersionVector.EMPTY)

    private fun randomVec(rng: Random): CrdtVec3 =
        CrdtVec3(rng.nextFloat() * 10f - 5f, rng.nextFloat() * 10f - 5f, rng.nextFloat() * 10f - 5f)

    private fun randomPoints(rng: Random): List<CrdtVec3> =
        List(2 + rng.nextInt(3)) { randomVec(rng) }

    private fun assertConverged(vararg engines: SpatialSharedWhiteboardCrdt) {
        val first = engines.first()
        val expectedSnapshotJson = first.toSnapshotJson()
        val expectedDocJson = first.toJson()
        for (other in engines.drop(1)) {
            assertEquals(expectedSnapshotJson, other.toSnapshotJson())
            assertEquals(expectedDocJson, other.toJson())
        }
    }

    // ── HLC ────────────────────────────────────────────────────────────────

    @Test
    fun hlc_orders_by_physical_then_logical_then_node_id() {
        val a = CrdtHlc(100L, 1L, "peer-a")
        val b = CrdtHlc(100L, 1L, "peer-b")
        val c = CrdtHlc(100L, 2L, "peer-a")
        val d = CrdtHlc(101L, 0L, "peer-a")

        assertTrue(a < b)
        assertTrue(b < c)
        assertTrue(c < d)
        assertEquals(0, a.compareTo(CrdtHlc(100L, 1L, "peer-a")))
        assertEquals(listOf(a, b, c, d), listOf(d, c, b, a).sorted())
        assertTrue(CrdtHlc.ZERO < a)
        assertTrue(CrdtHlc.ZERO < CrdtHlc(0L, 0L, "a"))
    }

    @Test
    fun hlc_format_parse_roundtrip_including_colons_in_node_id() {
        val original = CrdtHlc(1_766_793_600_123L, 42L, "aura:headset:2")
        val formatted = original.format()
        assertEquals("1766793600123:42:aura:headset:2", formatted)
        assertEquals(original, CrdtHlc.parse(formatted))
        assertEquals(original, CrdtHlc.parse(original.toString()))
        assertThrows(IllegalArgumentException::class.java) { CrdtHlc.parse("bad") }
        assertThrows(IllegalArgumentException::class.java) { CrdtHlc.parse("x:1:a") }
        assertThrows(IllegalArgumentException::class.java) { CrdtHlc.parse("1:y:a") }
    }

    @Test
    fun hlc_tick_is_strictly_monotonic_when_wall_clock_stalls_and_regresses() {
        var wall = 500L
        val clock = CrdtHybridLogicalClock("headset-1") { wall }

        val t1 = clock.tick()
        val t2 = clock.tick()
        wall = 400L
        val t3 = clock.tick()
        wall = 900L
        val t4 = clock.tick()
        val t5 = clock.tick()

        assertEquals(CrdtHlc(500L, 0L, "headset-1"), t1)
        assertEquals(CrdtHlc(500L, 1L, "headset-1"), t2)
        assertEquals(CrdtHlc(500L, 2L, "headset-1"), t3)
        assertEquals(CrdtHlc(900L, 0L, "headset-1"), t4)
        assertEquals(CrdtHlc(900L, 1L, "headset-1"), t5)
        assertTrue(t1 < t2 && t2 < t3 && t3 < t4 && t4 < t5)
    }

    @Test
    fun hlc_observe_and_receive_advance_past_remote() {
        var wall = 1_000L
        val clock = CrdtHybridLogicalClock("local") { wall }
        val remote = CrdtHlc(2_000L, 5L, "remote")

        clock.observe(remote)
        assertEquals(CrdtHlc(2_000L, 5L, "local"), clock.last)

        val observedNext = clock.tick()
        assertEquals(CrdtHlc(2_000L, 6L, "local"), observedNext)
        assertTrue(observedNext > remote)

        val received = clock.receive(CrdtHlc(3_000L, 2L, "remote-2"))
        assertEquals(CrdtHlc(3_000L, 3L, "local"), received)
        assertTrue(received > CrdtHlc(3_000L, 2L, "remote-2"))

        // Observing an older remote timestamp must not move the clock backwards.
        clock.observe(CrdtHlc(500L, 99L, "ancient"))
        assertEquals(received, clock.last)
    }

    @Test
    fun hlc_receive_same_physical_timestamp_uses_max_logical_plus_one() {
        var wall = 1_000L
        val clock = CrdtHybridLogicalClock("local") { wall }
        clock.observe(CrdtHlc(1_000L, 7L, "remote"))
        wall = 1_000L

        val received = clock.receive(CrdtHlc(1_000L, 3L, "other"))
        assertEquals(CrdtHlc(1_000L, 8L, "local"), received)
    }

    @Test
    fun hlc_logical_overflow_bumps_physical_component() {
        val clock = CrdtHybridLogicalClock("local") { 100L }
        clock.observe(CrdtHlc(100L, Long.MAX_VALUE, "remote"))
        val next = clock.tick()
        assertEquals(CrdtHlc(101L, 0L, "local"), next)
        assertTrue(next > CrdtHlc(100L, Long.MAX_VALUE, "remote"))
    }

    // ── Board mutations & snapshots ────────────────────────────────────────

    @Test
    fun createStroke_defaults_snapshot_and_geometry() {
        val board = engine("aura-1") { 1_000L }
        val pts = points(1f, 2f, 3f, 4f, 5f, 6f)

        val op = board.createStroke(
            points = pts,
            properties = mapOf("layer" to "notes", "label" to "arrow"),
        )

        assertEquals("aura-1", op.origin)
        assertEquals(1L, op.sequence)
        assertEquals("aura-1-stroke-1", op.strokeId)
        assertEquals(CrdtHlc(1_000L, 0L, "aura-1"), op.timestamp)
        assertEquals(1, board.strokeCount)
        assertEquals(0, board.tombstoneCount)

        val snapshot = board.snapshot()
        assertEquals(1, snapshot.strokeCount)
        assertFalse(snapshot.isEmpty)
        val stroke = snapshot.stroke(op.strokeId)!!
        assertEquals(op.strokeId, stroke.id)
        assertEquals(pts, stroke.points)
        assertEquals(pts, stroke.worldPoints)
        assertEquals(CrdtStroke.DEFAULT_STROKE_COLOR, stroke.colorHex)
        assertEquals(1f, stroke.strokeWidth)
        assertEquals(CrdtVec3.ZERO, stroke.position)
        assertEquals(mapOf("label" to "arrow", "layer" to "notes"), stroke.properties)
        assertEquals("arrow", stroke.property("label"))
        assertNull(stroke.property("missing"))

        val bounds = stroke.bounds!!
        assertEquals(1f, bounds.minX)
        assertEquals(6f, bounds.maxZ)
        assertTrue(bounds.contains(CrdtVec3(4f, 5f, 6f)))
        assertFalse(bounds.contains(CrdtVec3(100f, 0f, 0f)))

        val moved = board.createStroke(
            points = pts,
            colorHex = "#00FFAA",
            strokeWidth = 3.5f,
            position = CrdtVec3(10f, -2f, 0.5f),
            strokeId = "custom-stroke",
        )
        val movedStroke = board.stroke(moved.strokeId)!!
        assertEquals("#00FFAA", movedStroke.colorHex)
        assertEquals(3.5f, movedStroke.strokeWidth)
        assertEquals(CrdtVec3(11f, 0f, 3.5f), movedStroke.worldPoints.first())
        assertEquals(2, board.strokeCount)
        // Snapshot strokes are sorted by id for deterministic JSON.
        assertEquals(listOf("aura-1-stroke-1", "custom-stroke"), board.snapshot().strokes.map { it.id })
    }

    @Test
    fun setProperty_removeProperty_and_missing_targets() {
        val board = engine("a") { 1_000L }
        val created = board.createStroke(
            points = points(0f, 0f, 0f, 1f, 1f, 1f),
            properties = mapOf("zeta" to "1", "alpha" to "2"),
        )
        val id = created.strokeId
        assertEquals(listOf("alpha", "zeta"), board.stroke(id)!!.properties.keys.toList())

        val setOp = board.setProperty(id, "zeta", "9")!!
        assertEquals("9", board.stroke(id)!!.property("zeta"))
        assertEquals(2L, setOp.sequence)

        val removeOp = board.removeProperty(id, "alpha")!!
        assertNull(board.stroke(id)!!.property("alpha"))
        assertNotNull(removeOp)
        assertNull(board.removeProperty(id, "alpha"))
        assertNull(board.removeProperty("missing", "k"))
        assertNull(board.setProperty("missing", "k", "v"))

        // Add a fresh property after removal and verify the tombstone can be overwritten.
        board.setProperty(id, "alpha", "reborn")
        assertEquals(mapOf("alpha" to "reborn", "zeta" to "9"), board.stroke(id)!!.properties)
        assertThrows(IllegalArgumentException::class.java) { board.setProperty(id, " ", "v") }
    }

    @Test
    fun moveStroke_absolute_and_relative_updates_world_points() {
        val board = engine("a") { 1_000L }
        val id = board.createStroke(points = points(1f, 2f, 3f, 4f, 5f, 6f)).strokeId

        val moved = board.moveStroke(id, CrdtVec3(10f, 0f, -5f))!!
        assertEquals(2L, moved.sequence)
        assertEquals(CrdtVec3(10f, 0f, -5f), board.stroke(id)!!.position)
        assertEquals(CrdtVec3(11f, 2f, -2f), board.stroke(id)!!.worldPoints.first())

        val nudged = board.moveStrokeBy(id, CrdtVec3(1f, 2f, 3f))!!
        assertEquals(3L, nudged.sequence)
        assertEquals(CrdtVec3(11f, 2f, -2f), board.stroke(id)!!.position)
        assertEquals(CrdtVec3(12f, 4f, 1f), board.stroke(id)!!.worldPoints.first())

        assertNull(board.moveStroke("missing", CrdtVec3(1f, 1f, 1f)))
        assertNull(board.moveStrokeBy("missing", CrdtVec3(1f, 1f, 1f)))
        assertThrows(IllegalArgumentException::class.java) {
            board.moveStroke(id, CrdtVec3(Float.NaN, 0f, 0f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            board.moveStrokeBy(id, CrdtVec3(0f, Float.POSITIVE_INFINITY, 0f))
        }
    }

    @Test
    fun deleteStroke_tombstones_and_blocks_mutations() {
        val board = engine("a") { 1_000L }
        val id = board.createStroke(points = points(0f, 0f, 0f, 1f, 1f, 1f)).strokeId

        val deleteOp = board.deleteStroke(id)!!
        assertEquals(2L, deleteOp.sequence)
        assertEquals(0, board.strokeCount)
        assertEquals(1, board.tombstoneCount)
        assertTrue(board.snapshot().isEmpty)
        assertNull(board.stroke(id))
        assertNull(board.deleteStroke(id))
        assertNull(board.setProperty(id, "k", "v"))
        assertNull(board.moveStroke(id, CrdtVec3(1f, 0f, 0f)))
        assertNull(board.deleteStroke("never-existed"))
    }

    @Test
    fun localSequencesIncrement_andExplicitIdRejectsLiveDuplicate() {
        val board = engine("peer-x") { 500L }
        val op1 = board.createStroke(points = points(0f, 0f, 0f), strokeId = "s")
        val op2 = board.createStroke(points = points(1f, 1f, 1f))
        val op3 = board.deleteStroke("s")!!

        assertEquals(1L, op1.sequence)
        assertEquals(2L, op2.sequence)
        assertEquals(3L, op3.sequence)
        assertEquals("peer-x-stroke-2", op2.strokeId)
        assertEquals(3L, board.localSequenceNumber)
        assertTrue(op1.timestamp < op2.timestamp && op2.timestamp < op3.timestamp)
        assertEquals(CrdtVersionVector(mapOf("peer-x" to 3L)), board.clock)

        assertThrows(IllegalArgumentException::class.java) {
            board.createStroke(points = points(0f, 0f, 0f), strokeId = op2.strokeId)
        }
        // Reusing a tombstoned id is allowed (LWW-Element-Set add).
        val resurrect = board.createStroke(points = points(2f, 2f, 2f), strokeId = "s")
        assertEquals(4L, resurrect.sequence)
        assertEquals(2, board.strokeCount) // "s" and the earlier auto-id stroke
        assertEquals(0, board.tombstoneCount) // "s" resurrected, so it is no longer a tombstone
    }

    @Test
    fun invalidLocalInputAndInvalidRemoteOperationsAreRejected() {
        val board = engine("   ") { 1_000L }
        assertEquals("local", board.replicaId)

        assertThrows(IllegalArgumentException::class.java) {
            board.createStroke(points = emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            board.createStroke(points = points(Float.NaN, 0f, 0f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            board.createStroke(points = points(0f, 0f, 0f), strokeWidth = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            board.createStroke(points = points(0f, 0f, 0f), colorHex = " ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            board.createStroke(points = points(0f, 0f, 0f), properties = mapOf(" " to "v"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            board.createStroke(points = points(0f, 0f, 0f), strokeId = " ")
        }

        val validTs = CrdtHlc(1_000L, 0L, "peer")
        val invalidOps = listOf(
            CrdtOperation.CreateStroke("", 1L, validTs, "id", points(0f, 0f, 0f)),
            CrdtOperation.CreateStroke("p", 0L, validTs, "id", points(0f, 0f, 0f)),
            CrdtOperation.CreateStroke("p", 1L, CrdtHlc(1_000L, 0L, " "), "id", points(0f, 0f, 0f)),
            CrdtOperation.CreateStroke("p", 1L, validTs, " ", points(0f, 0f, 0f)),
            CrdtOperation.CreateStroke("p", 1L, validTs, "id", emptyList()),
            CrdtOperation.CreateStroke("p", 1L, validTs, "id", points(Float.NaN, 0f, 0f)),
            CrdtOperation.MoveStroke("p", 2L, validTs, "id", CrdtVec3(Float.NaN, 0f, 0f)),
            CrdtOperation.SetProperty("p", 2L, validTs, "id", " ", "v"),
            CrdtOperation.RemoveProperty("p", 2L, validTs, "id", ""),
            CrdtOperation.DeleteStroke("p", 2L, validTs, ""),
            CrdtOperation.DeleteStroke("p", 2L, CrdtHlc(-1L, 0L, "p"), "id"),
        )
        for (op in invalidOps) {
            assertFalse(board.merge(op))
        }
        assertEquals(0, board.operationCount)
        assertTrue(board.snapshot().isEmpty)
        assertTrue(board.clock.isEmpty)
    }

    // ── State CRDT algebra ─────────────────────────────────────────────────

    @Test
    fun strokeRecordMerge_isCommutativeAssociativeAndIdempotent() {
        val t1 = CrdtHlc(10L, 0L, "a")
        val t2 = CrdtHlc(20L, 0L, "b")
        val t3 = CrdtHlc(30L, 0L, "c")
        val a = CrdtStrokeRecord(
            id = "s",
            createdAt = t1,
            points = CrdtField(points(0f, 0f, 0f), t1),
            properties = mapOf("k" to CrdtPropertySlot("one", t1)),
        )
        val b = CrdtStrokeRecord(
            id = "s",
            position = CrdtField(CrdtVec3(1f, 2f, 3f), t2),
            properties = mapOf("k" to CrdtPropertySlot("two", t2), "x" to CrdtPropertySlot("y", t2)),
        )
        val c = CrdtStrokeRecord(id = "s", deletedAt = t3)

        assertEquals(a.mergedWith(b), b.mergedWith(a))
        assertEquals(a.mergedWith(b).mergedWith(c), a.mergedWith(b.mergedWith(c)))
        assertEquals(a.mergedWith(a), a)
        assertEquals(b.mergedWith(b), b)

        val merged = a.mergedWith(b).mergedWith(c)
        assertFalse(merged.isAlive)
        assertTrue(merged.isTombstone)
        assertEquals("two", merged.properties.getValue("k").value)
        assertEquals(CrdtVec3(1f, 2f, 3f), merged.position!!.value)
        // c has no createdAt; add timestamp remains the max add seen.
        assertEquals(t1, merged.createdAt)
        assertNull(merged.toStroke())
    }

    @Test
    fun versionVector_tracksWithMergeAndDominates() {
        val empty = CrdtVersionVector.EMPTY
        assertTrue(empty.isEmpty)
        assertEquals(0L, empty["a"])

        val v1 = empty.with("a", 2L).with("b", 1L)
        assertEquals(2L, v1["a"])
        assertEquals(1L, v1["b"])
        assertFalse(v1.isEmpty)
        assertEquals(v1, v1.with("a", 1L))
        assertEquals(v1, v1.with("a", 0L))
        assertEquals(v1, v1.merge(empty))
        assertEquals(v1, empty.merge(v1))

        val v2 = CrdtVersionVector(mapOf("a" to 1L, "c" to 4L))
        val merged = v1.merge(v2)
        assertEquals(2L, merged["a"])
        assertEquals(1L, merged["b"])
        assertEquals(4L, merged["c"])
        assertEquals(merged, v2.merge(v1))
        assertTrue(merged.dominates(v1))
        assertTrue(merged.dominates(v2))
        assertFalse(v1.dominates(v2))
    }

    // ── Concurrent merge semantics ─────────────────────────────────────────

    @Test
    fun concurrentMoveAndPropertyMutationBothSurviveMerge() {
        val seed = engine("seed") { 1_000L }
        val create = seed.createStroke(points = points(0f, 0f, 0f, 1f, 0f, 0f), strokeId = "shared")

        val a = engine("peer-a") { 2_000L }
        val b = engine("peer-b") { 2_000L }
        a.merge(create)
        b.merge(create)

        val moved = a.moveStroke("shared", CrdtVec3(5f, 1f, 0f))!!
        val colored = b.setProperty("shared", "color", "crimson")!!
        val labeled = b.setProperty("shared", "label", "review")!!

        a.merge(listOf(colored, labeled))
        b.merge(moved)
        assertConverged(a, b)
        val stroke = a.stroke("shared")!!
        assertEquals(CrdtVec3(5f, 1f, 0f), stroke.position)
        assertEquals("crimson", stroke.property("color"))
        assertEquals("review", stroke.property("label"))

        // Duplicate replay must not change either state or canonical JSON.
        a.merge(listOf(moved, colored, labeled, moved))
        b.merge(listOf(labeled, moved, colored, colored))
        assertConverged(a, b)
    }

    @Test
    fun concurrentConflictingPropertyWritesResolveByHlcTotalOrder() {
        val seed = engine("seed") { 1_000L }
        val create = seed.createStroke(points = points(0f, 0f, 0f), strokeId = "shared")

        var nowA = 2_000L
        var nowB = 2_000L
        val a = engine("peer-a") { nowA }
        val b = engine("peer-b") { nowB }
        a.merge(create)
        b.merge(create)

        // Same physical + logical timestamp => node id breaks the tie ("peer-b" > "peer-a").
        val opA = a.setProperty("shared", "color", "red")!!
        val opB = b.setProperty("shared", "color", "blue")!!
        assertEquals(CrdtHlc(2_000L, 0L, "peer-a"), opA.timestamp)
        assertEquals(CrdtHlc(2_000L, 0L, "peer-b"), opB.timestamp)
        assertTrue(opB.timestamp > opA.timestamp)

        val observer1 = engine("obs-1") { 0L }
        val observer2 = engine("obs-2") { 0L }
        observer1.merge(listOf(create, opA, opB))
        observer2.merge(listOf(opB, create, opA))
        assertEquals("blue", observer1.stroke("shared")!!.property("color"))
        assertEquals("blue", observer2.stroke("shared")!!.property("color"))
        assertConverged(observer1, observer2)

        // Logical counter dominates node id when physical instants are equal.
        val highLogical = CrdtOperation.SetProperty(
            origin = "peer-z",
            sequence = 1L,
            timestamp = CrdtHlc(2_000L, 1L, "peer-a"),
            strokeId = "shared",
            key = "color",
            value = "green",
        )
        val lowLogical = CrdtOperation.SetProperty(
            origin = "peer-a",
            sequence = 2L,
            timestamp = CrdtHlc(2_000L, 0L, "peer-z"),
            strokeId = "shared",
            key = "color",
            value = "yellow",
        )
        val logicalObserver = engine("logical-obs") { 0L }
        logicalObserver.merge(listOf(create, lowLogical, highLogical))
        assertEquals("green", logicalObserver.stroke("shared")!!.property("color"))
    }

    @Test
    fun concurrentDeleteWinsOverFieldUpdatesAndOtherPeersConverge() {
        val seed = engine("seed") { 1_000L }
        val create = seed.createStroke(points = points(0f, 0f, 0f), strokeId = "shared")

        val a = engine("peer-a") { 2_000L }
        val b = engine("peer-b") { 2_000L }
        a.merge(create)
        b.merge(create)

        val colorOp = a.setProperty("shared", "color", "red")!!
        val deleteOp = b.deleteStroke("shared")!!

        val ab = engine("obs-ab") { 0L }
        ab.merge(listOf(create, colorOp, deleteOp))
        val ba = engine("obs-ba") { 0L }
        ba.merge(listOf(deleteOp, colorOp, create))
        assertConverged(ab, ba)
        assertTrue(ab.snapshot().isEmpty)
        assertEquals(1, ab.tombstoneCount)
        assertEquals(1, ba.tombstoneCount)

        // Even a later field edit cannot resurrect a tombstoned element.
        val laterEdit = CrdtOperation.SetProperty(
            origin = "peer-c",
            sequence = 1L,
            timestamp = CrdtHlc(3_000L, 0L, "peer-c"),
            strokeId = "shared",
            key = "color",
            value = "purple",
        )
        ab.merge(laterEdit)
        assertTrue(ab.snapshot().isEmpty)
        assertEquals(1, ab.tombstoneCount)
    }

    @Test
    fun outOfOrderDeltasBeforeCreateConvergeIdentically() {
        var now = 1_000L
        val author = engine("author") { now }
        val createA = author.createStroke(points = points(1f, 2f, 3f), strokeId = "s1")
        now = 2_000L
        val moveA = author.moveStroke("s1", CrdtVec3(4f, 0f, 0f))!!
        now = 3_000L
        val propA = author.setProperty("s1", "tag", "late-create")!!
        now = 4_000L
        val createB = author.createStroke(points = points(0f, 0f, 0f), strokeId = "s2")
        now = 5_000L
        val deleteB = author.deleteStroke("s2")!!

        val receiver = engine("receiver") { 0L }
        // Highest sequence and latest field ops arrive first.
        receiver.merge(listOf(deleteB, propA, moveA, createB, createA))
        assertConverged(author, receiver)
        assertEquals(1, receiver.strokeCount)
        assertEquals(1, receiver.tombstoneCount)
        val s1 = receiver.stroke("s1")!!
        assertEquals(CrdtVec3(5f, 2f, 3f), s1.worldPoints.first())
        assertEquals("late-create", s1.property("tag"))
        assertNull(receiver.stroke("s2"))

        // Reversed delivery order yields the same document.
        val receiver2 = engine("receiver2") { 0L }
        receiver2.merge(listOf(createA, moveA, propA, createB, deleteB).reversed())
        assertConverged(author, receiver, receiver2)
    }

    @Test
    fun allPermutationsOfFiveDeltasConvergeToBitIdenticalState() {
        var now = 1_000L
        val author = engine("author") { now }
        val ops = listOf(
            author.createStroke(points = points(1f, 2f, 3f, 4f, 5f, 6f), strokeId = "s1"),
            run {
                now = 2_000L
                author.moveStroke("s1", CrdtVec3(2f, 3f, 4f))!!
            },
            run {
                now = 2_500L
                author.setProperty("s1", "label", "permuted")!!
            },
            run {
                now = 3_000L
                author.createStroke(points = points(0f, 0f, 0f), strokeId = "s2")
            },
            run {
                now = 4_000L
                author.deleteStroke("s2")!!
            },
        )

        val reference = engine("reference") { 0L }
        reference.merge(ops)
        val expectedSnapshotJson = reference.toSnapshotJson()
        val expectedDocJson = reference.toJson()

        var checked = 0
        for (permutation in permutations(ops)) {
            val replica = engine("replica-$checked") { 0L }
            replica.merge(permutation)
            assertEquals(expectedSnapshotJson, replica.toSnapshotJson())
            assertEquals(expectedDocJson, replica.toJson())
            checked++
        }
        assertEquals(120, checked)
    }

    private fun <T> permutations(items: List<T>): List<List<T>> {
        if (items.size <= 1) return listOf(items)
        val result = ArrayList<List<T>>()
        for (index in items.indices) {
            val chosen = items[index]
            val rest = items.filterIndexed { i, _ -> i != index }
            for (tail in permutations(rest)) {
                result.add(listOf(chosen) + tail)
            }
        }
        return result
    }

    @Test
    fun deltaMergeIsAssociativeAcrossGroupedBatches() {
        val seed = engine("seed") { 1_000L }
        val shared = seed.createStroke(points = points(0f, 0f, 0f, 1f, 1f, 1f), strokeId = "shared")
        val doomed = seed.createStroke(points = points(2f, 2f, 2f), strokeId = "doomed")
        val baseOps = listOf(shared, doomed)

        val a = engine("peer-a") { 2_000L }
        val b = engine("peer-b") { 2_000L }
        val c = engine("peer-c") { 2_000L }
        listOf(a, b, c).forEach { it.merge(baseOps) }
        val baseClockA = a.clock
        val baseClockB = b.clock
        val baseClockC = c.clock

        a.moveStroke("shared", CrdtVec3(2f, 0f, -1f))
        b.setProperty("shared", "color", "teal")
        b.createStroke(points = points(5f, 5f, 5f), strokeId = "b-extra")
        c.setProperty("shared", "label", "C")
        c.deleteStroke("doomed")

        val opsA = a.deltasSince(baseClockA)
        val opsB = b.deltasSince(baseClockB)
        val opsC = c.deltasSince(baseClockC)

        val order1 = engine("order-1") { 0L }.apply {
            merge(baseOps)
            merge(opsA)
            merge(opsB)
            merge(opsC)
        }
        val order2 = engine("order-2") { 0L }.apply {
            merge(opsB + opsC)
            merge(baseOps)
            merge(opsA)
        }
        val order3 = engine("order-3") { 0L }.apply {
            merge(opsC.reversed())
            merge((opsA + opsB).reversed())
            merge(baseOps)
        }
        assertConverged(order1, order2, order3)
        val snapshot = order1.snapshot()
        assertEquals(listOf("b-extra", "shared"), snapshot.strokes.map { it.id })
        val sharedStroke = snapshot.stroke("shared")!!
        assertEquals(CrdtVec3(2f, 0f, -1f), sharedStroke.position)
        assertEquals("teal", sharedStroke.property("color"))
        assertEquals("C", sharedStroke.property("label"))
        assertNull(snapshot.stroke("doomed"))
        assertEquals(1, order1.tombstoneCount)
    }

    // ── Delta sync ─────────────────────────────────────────────────────────

    @Test
    fun deltasSinceVersionVectorReturnsOnlyMissingOperations() {
        val a = engine("peer-a") { 1_000L }
        val b = engine("peer-b") { 1_000L }
        repeat(3) { index ->
            a.createStroke(points = points(index.toFloat(), 0f, 0f), strokeId = "a-$index")
        }
        assertEquals(3, a.deltasSince(CrdtVersionVector.EMPTY).size)

        val firstSync = a.deltasSince(b.clock)
        assertEquals(3, firstSync.size)
        assertEquals(3, b.merge(firstSync))
        assertEquals(CrdtVersionVector(mapOf("peer-a" to 3L)), b.clock)
        assertTrue(a.deltasSince(b.clock).isEmpty())
        assertEquals(0, b.merge(firstSync))

        val bOp = b.setProperty("a-0", "note", "from-b")!!
        val deltaForA = b.deltasSince(a.clock)
        assertEquals(listOf(bOp), deltaForA)
        assertEquals(1, a.merge(deltaForA))
        assertConverged(a, b)
        assertTrue(a.clock.dominates(b.clock) && b.clock.dominates(a.clock))
    }

    @Test
    fun versionVectorClockIsConservativeAcrossSequenceGaps() {
        val a = engine("peer-a") { 1_000L }
        val b = engine("peer-b") { 0L }
        val create = a.createStroke(points = points(0f, 0f, 0f), strokeId = "s")
        val move = a.moveStroke("s", CrdtVec3(1f, 0f, 0f))!!
        val prop = a.setProperty("s", "k", "v")!!
        val all = listOf(create, move, prop)

        // Deliver seq 3 first: the property field is buffered in a partial record,
        // but the stroke stays invisible until its create arrives and the
        // contiguous version-vector clock remains at 0.
        assertTrue(b.merge(prop))
        assertEquals(0L, b.clock["peer-a"])
        assertTrue(b.snapshot().isEmpty)
        assertEquals(0, b.tombstoneCount)
        assertNull(b.stroke("s"))

        // Missing delta query still returns all three operations because clock is conservative.
        val missing = a.deltasSince(b.clock)
        assertEquals(3, missing.size)

        // Deliver seq 1, still gap at seq 2.
        assertTrue(b.merge(create))
        assertEquals(1L, b.clock["peer-a"])
        assertEquals(listOf(move, prop), a.deltasSince(b.clock)) // seq 2 and drained-with seq 3

        // Deliver seq 2 => contiguous watermark advances to 3.
        assertTrue(b.merge(move))
        assertEquals(3L, b.clock["peer-a"])
        assertTrue(a.deltasSince(b.clock).isEmpty())
        assertConverged(a, b)
    }

    @Test
    fun deltasSinceHlcWatermarkFiltersByTimestamp() {
        var now = 1_000L
        val a = engine("peer-a") { now }
        val op1 = a.createStroke(points = points(0f, 0f, 0f), strokeId = "s1")
        now = 2_000L
        val op2 = a.moveStroke("s1", CrdtVec3(3f, 0f, 0f))!!
        now = 2_000L
        val op3 = a.setProperty("s1", "k", "v")!!

        val afterOp1 = a.deltasSince(op1.timestamp)
        assertEquals(listOf(op2, op3), afterOp1)
        assertTrue(a.deltasSince(op3.timestamp).isEmpty())
        assertTrue(a.deltasSince(CrdtHlc(3_000L, 0L, "z")).isEmpty())
        assertEquals(3, a.deltasSince(CrdtHlc(0L, 0L, "")).size)
    }

    @Test
    fun threePeerOnlineDeltaExchangeConverges() {
        val a = engine("peer-a") { 1_000L }
        val b = engine("peer-b") { 1_000L }
        val c = engine("peer-c") { 1_000L }

        val seed = a.createStroke(points = points(0f, 0f, 0f), strokeId = "shared")
        b.merge(a.deltasSince(b.clock))
        c.merge(a.deltasSince(c.clock))

        // Offline edits on all three replicas.
        a.moveStroke("shared", CrdtVec3(1f, 2f, 3f))
        a.createStroke(points = points(9f, 9f, 9f), strokeId = "a-only")
        b.setProperty("shared", "color", "red")
        b.deleteStroke("shared")
        c.setProperty("shared", "note", "kubernetes")
        c.createStroke(points = points(7f, 7f, 7f), strokeId = "c-only")

        // Anti-entropy rounds, some deltas delivered reversed to stress ordering.
        repeat(3) {
            val deltaAB = a.deltasSince(b.clock).reversed()
            val deltaBA = b.deltasSince(a.clock)
            val deltaBC = b.deltasSince(c.clock).reversed()
            val deltaCA = c.deltasSince(a.clock)
            b.merge(deltaAB)
            a.merge(deltaBA)
            c.merge(deltaBC)
            a.merge(deltaCA)
        }
        assertConverged(a, b, c)
        assertEquals(CrdtVersionVector(mapOf("peer-a" to 3L, "peer-b" to 2L, "peer-c" to 2L)), a.clock)
        // "shared" was concurrently deleted, so only the two new strokes remain visible.
        assertEquals(listOf("a-only", "c-only"), a.snapshot().strokes.map { it.id })
        assertEquals(1, a.tombstoneCount)
        assertNotNull(seed)
    }

    @Test
    fun randomizedDeltaSyncRoundsConvergeAcrossThreePeers() {
        val rng = Random(20_261_227)
        val wall = LongArray(3) { 50_000L + it * 17L }
        val peers = List(3) { index ->
            engine("sync-peer-$index") { wall[index] }
        }

        repeat(40) {
            val pIndex = rng.nextInt(3)
            val peer = peers[pIndex]
            val visible = peer.snapshot().strokes
            val operation = when {
                visible.isEmpty() || rng.nextInt(4) == 0 -> {
                    peer.createStroke(
                        points = randomPoints(rng),
                        colorHex = "#${(rng.nextInt(0xFFFFFF) + 1).toString(16).padStart(6, '0')}",
                        properties = mapOf("layer" to "L${rng.nextInt(4)}"),
                    )
                }

                rng.nextInt(5) == 0 -> peer.moveStrokeBy(visible[rng.nextInt(visible.size)].id, randomVec(rng))
                rng.nextInt(6) == 0 -> peer.setProperty(
                    visible[rng.nextInt(visible.size)].id,
                    "note",
                    "value-${rng.nextInt(1000)}",
                )

                rng.nextInt(7) == 0 -> peer.removeProperty(visible[rng.nextInt(visible.size)].id, "layer")
                else -> peer.deleteStroke(visible[rng.nextInt(visible.size)].id)
            }
            assertNotNull(operation)
            wall[pIndex] += rng.nextInt(3).toLong()
        }

        var rounds = 0
        while (rounds < 200 && !(peers[0].clock == peers[1].clock && peers[1].clock == peers[2].clock)) {
            rounds++
            val from = rng.nextInt(3)
            var to = rng.nextInt(3)
            if (from == to) to = (to + 1) % 3
            val delta = peers[from].deltasSince(peers[to].clock)
            if (delta.isNotEmpty()) {
                // Out-of-order + duplicate delivery.
                peers[to].merge(delta.reversed())
                if (rng.nextBoolean()) peers[to].merge(delta.take(1 + rng.nextInt(delta.size)))
            }
        }
        assertTrue("Delta sync did not converge within bound", rounds < 200)
        assertTrue(peers[0].clock == peers[1].clock && peers[1].clock == peers[2].clock)
        assertConverged(peers[0], peers[1], peers[2])
    }

    // ── Tombstone GC ───────────────────────────────────────────────────────

    @Test
    fun garbageCollectTombstonesPurgesOnlyTombstonesAtOrBelowHorizon() {
        var now = 1_000L
        val board = engine("a") { now }
        val liveId = board.createStroke(points = points(0f, 0f, 0f), strokeId = "live").strokeId
        val dead1 = board.createStroke(points = points(0f, 0f, 0f), strokeId = "dead-1").strokeId
        now = 2_000L
        val delete1 = board.deleteStroke(dead1)!!
        val dead2 = board.createStroke(points = points(1f, 1f, 1f), strokeId = "dead-2").strokeId
        now = 3_000L
        val delete2 = board.deleteStroke(dead2)!!

        assertEquals(2, board.tombstoneCount)
        assertEquals(1, board.strokeCount)

        val beforeDelete = CrdtHlc(1_500L, 0L, "a")
        assertEquals(0, board.garbageCollectTombstones(beforeDelete))
        assertEquals(2, board.tombstoneCount)
        assertNotNull(board.stroke(liveId))

        assertEquals(1, board.garbageCollectTombstones(delete1.timestamp))
        assertEquals(1, board.tombstoneCount)
        assertNull(board.stroke(dead1))
        assertNotNull(board.stroke(liveId))

        assertEquals(1, board.garbageCollectTombstones(delete2.timestamp))
        assertEquals(0, board.tombstoneCount)
        assertEquals(1, board.strokeCount)
        assertNotNull(board.stroke(liveId))
        assertEquals(delete2.timestamp, board.gcHorizon)
        assertNull(board.stroke(dead2))
    }

    @Test
    fun gcHorizonSurvivesJsonAndRejectsStaleResurrectionDeltas() {
        var now = 1_000L
        val board = engine("a") { now }
        val create = board.createStroke(points = points(0f, 0f, 0f), strokeId = "doomed")
        now = 2_000L
        val move = board.moveStroke("doomed", CrdtVec3(2f, 0f, 0f))!!
        now = 3_000L
        val delete = board.deleteStroke("doomed")!!

        val horizon = delete.timestamp
        assertEquals(1, board.garbageCollectTombstones(horizon))
        assertEquals(horizon, board.gcHorizon)

        val restored = SpatialSharedWhiteboardCrdt.fromJson(
            json = board.toJson(),
            replicaId = "peer-b",
            wallClock = { 4_000L },
        )
        assertEquals(horizon, restored.gcHorizon)
        assertEquals(0, restored.tombstoneCount)
        assertTrue(restored.snapshot().isEmpty)

        // Stale deltas (even from another origin) at/below the GC horizon are ignored.
        val staleCreate = CrdtOperation.CreateStroke(
            origin = "stale-peer",
            sequence = 1L,
            timestamp = CrdtHlc(2_500L, 0L, "stale-peer"),
            strokeId = "ghost",
            points = points(9f, 9f, 9f),
        )
        val staleMove = CrdtOperation.MoveStroke(
            origin = "stale-peer",
            sequence = 2L,
            timestamp = CrdtHlc(2_500L, 1L, "stale-peer"),
            strokeId = "doomed",
            position = CrdtVec3(99f, 0f, 0f),
        )
        restored.merge(listOf(create, move, delete, staleCreate, staleMove))
        assertTrue(restored.snapshot().isEmpty)
        assertEquals(0, restored.tombstoneCount)

        // Fresh operations above the horizon still apply normally.
        val fresh = restored.createStroke(points = points(1f, 1f, 1f), strokeId = "fresh")
        assertTrue(fresh.timestamp > horizon)
        assertEquals(1, restored.strokeCount)
        assertNotNull(restored.stroke("fresh"))
    }

    @Test
    fun garbageCollectTombstonesOlderThanUsesWallClockAge() {
        val board = engine("a") { 10_000L }
        board.createStroke(points = points(0f, 0f, 0f), strokeId = "dead")
        board.deleteStroke("dead")

        assertEquals(0, board.garbageCollectTombstonesOlderThan(maxAgeMillis = 5_000L, nowMillis = 12_000L))
        assertEquals(1, board.tombstoneCount)
        assertEquals(1, board.garbageCollectTombstonesOlderThan(maxAgeMillis = 5_000L, nowMillis = 20_000L))
        assertEquals(0, board.tombstoneCount)
        assertThrows(IllegalArgumentException::class.java) {
            board.garbageCollectTombstonesOlderThan(maxAgeMillis = -1L, nowMillis = 20_000L)
        }
    }

    // ── JSON serialization ────────────────────────────────────────────────

    @Test
    fun jsonRoundtripRestoresStateClockAndLocalSequence() {
        var now = 1_000L
        val board = engine("peer-a") { now }
        val create = board.createStroke(
            points = points(1f, 2f, 3f, 4f, 5f, 6f),
            colorHex = "#112233",
            strokeWidth = 2f,
            position = CrdtVec3(0.5f, 0f, 0f),
            properties = mapOf("label" to "shared", "layer" to "L1"),
            strokeId = "s1",
        )
        now = 2_000L
        board.moveStroke("s1", CrdtVec3(1f, 2f, 3f))
        board.setProperty("s1", "label", "updated")
        val doomed = board.createStroke(points = points(0f, 0f, 0f), strokeId = "s2").strokeId
        now = 3_000L
        board.deleteStroke(doomed)

        val json = board.toJson()
        val restored = SpatialSharedWhiteboardCrdt.fromJson(
            json = json,
            replicaId = "peer-a",
            wallClock = { now },
        )
        assertEquals(board.toSnapshotJson(), restored.toSnapshotJson())
        assertEquals(board.snapshot(), restored.snapshot())
        assertEquals(board.toJson(), restored.toJson())
        assertEquals(board.gcHorizon, restored.gcHorizon)
        assertEquals(board.tombstoneCount, restored.tombstoneCount)
        assertEquals(board.operationCount, restored.operationCount)
        assertEquals(board.clock, restored.clock)
        assertEquals(board.localSequenceNumber, restored.localSequenceNumber)

        // Next local operation continues sequence and HLC monotonically.
        now = 4_000L
        val hlcBeforeNext = restored.lastHlc
        val next = restored.createStroke(points = points(8f, 8f, 8f))
        assertEquals(6L, next.sequence)
        assertEquals("peer-a-stroke-6", next.strokeId)
        assertTrue(next.timestamp > board.lastHlc)
        assertTrue(next.timestamp > hlcBeforeNext)

        // Original replica learns the new op via delta sync and converges.
        val delta = restored.deltasSince(board.clock)
        assertEquals(listOf(next), delta)
        board.merge(delta)
        assertConverged(board, restored)
        assertNotNull(create)
    }

    @Test
    fun jsonRoundtripAllowsANewReplicaToJoinWithFreshOrigin() {
        val a = engine("peer-a") { 1_000L }
        a.createStroke(points = points(1f, 1f, 1f), strokeId = "s1")
        a.setProperty("s1", "color", "red")

        val joined = SpatialSharedWhiteboardCrdt.fromJson(
            json = a.toJson(),
            replicaId = "peer-joiner",
            wallClock = { 2_000L },
        )
        val newOp = joined.createStroke(points = points(2f, 2f, 2f))
        assertEquals(1L, newOp.sequence)
        assertEquals("peer-joiner-stroke-1", newOp.strokeId)
        assertTrue(newOp.timestamp > a.lastHlc)

        a.merge(joined.deltasSince(a.clock))
        joined.merge(a.deltasSince(joined.clock))
        assertConverged(a, joined)
        assertEquals(2, a.strokeCount)
        assertEquals("red", a.stroke("s1")!!.property("color"))
    }

    @Test
    fun jsonSerializationIsCanonicalPrettyPrintableAndTolerantOfUnknownFields() {
        val seed = engine("seed") { 1_000L }
        val create = seed.createStroke(
            points = points(0f, 0f, 0f, 1f, 1f, 1f),
            properties = mapOf("z" to "last", "a" to "first"),
            strokeId = "s",
        )
        val a = engine("peer-a") { 2_000L }
        val b = engine("peer-b") { 2_000L }
        a.merge(create)
        b.merge(create)
        a.moveStroke("s", CrdtVec3(1f, 0f, 0f))
        b.setProperty("s", "a", "updated")
        a.merge(b.deltasSince(a.clock))
        b.merge(a.deltasSince(b.clock))

        assertConverged(a, b)
        val compact = a.toJson()
        val pretty = a.toJson(prettyPrint = true)
        assertNotEquals(compact, pretty)
        assertTrue(pretty.contains("\n"))
        assertEquals(a.toJson(), SpatialSharedWhiteboardCrdt.fromJson(pretty, "peer-x") { 0L }.toJson())

        val snapshotJson = a.toSnapshotJson()
        val snapshot = CrdtBoardSnapshot.fromJson(snapshotJson)
        assertEquals(a.snapshot(), snapshot)
        assertEquals(snapshotJson, snapshot.toJson(prettyPrint = true).let { CrdtBoardSnapshot.fromJson(it).toJson() })
        assertEquals(listOf("a", "z"), snapshot.strokes.single().properties.keys.toList())

        val doc = CrdtBoardDocument.fromJson(compact)
        assertEquals(doc, a.exportDocument())

        val withUnknownField = compact.dropLast(1) + ",\"futureField\":{\"x\":1}}"
        val tolerant = SpatialSharedWhiteboardCrdt.fromJson(withUnknownField, "peer-y") { 0L }
        assertConverged(a, tolerant)
    }

    @Test
    fun jsonSerializationPreservesUnicodeAndSpecialCharacters() {
        val board = engine("peer-a") { 1_000L }
        val special = "quote=\" slash=\\ newline=\n tab=\t emoji=🩸 kanji=白板"
        board.createStroke(
            points = points(0f, 0f, 0f),
            properties = mapOf("label" to special, "ünïcode" to "值"),
        )
        val restored = SpatialSharedWhiteboardCrdt.fromJson(board.toJson(), "peer-a") { 1_000L }
        assertEquals(board.snapshot(), restored.snapshot())
        assertEquals(special, restored.snapshot().strokes.single().property("label"))
        assertEquals("值", restored.snapshot().strokes.single().property("ünïcode"))
    }

    // ── Randomized convergence ────────────────────────────────────────────

    @Test
    fun randomizedThreePeerOutOfOrderDuplicatedMergeConverges() {
        val seeds = listOf(1L, 7L, 42L, 99L, 123_456L, 987_654_321L, 17L, 20_261_227L)
        var totalDelivered = 0

        for (seed in seeds) {
            val rng = Random(seed)
            val wall = LongArray(3) { 50_000L + it * 101L }
            val peers = List(3) { index ->
                engine("peer-$index") { wall[index] }
            }

            // Phase 1: seed a common board and sync it to all peers.
            val sharedIds = mutableListOf<String>()
            repeat(4) { i ->
                val op = peers[0].createStroke(
                    points = randomPoints(rng),
                    colorHex = "#FF0000",
                    position = randomVec(rng),
                    properties = mapOf(
                        "layer" to "L${i % 2}",
                        "label" to "shared-$i",
                        "tag" to "seed",
                    ),
                    strokeId = "shared-$i",
                )
                sharedIds.add(op.strokeId)
            }
            val seedOps = peers[0].deltasSince(CrdtVersionVector.EMPTY)
            peers.forEach { it.merge(seedOps) }
            assertEquals("shared-0", sharedIds.first())

            // Phase 2: offline concurrent mutations from all three peers.
            val localOps = List(3) { mutableListOf<CrdtOperation>() }
            for (peerIndex in 0..2) {
                val peer = peers[peerIndex]
                repeat(28) {
                    val visible = peer.snapshot().strokes
                    val choice = rng.nextInt(10)
                    val op: CrdtOperation? = when {
                        visible.isEmpty() || choice <= 2 -> peer.createStroke(
                            points = randomPoints(rng),
                            colorHex = "#00AA${(10 + rng.nextInt(200)).toString(16)}",
                            position = randomVec(rng),
                            properties = mapOf(
                                "layer" to "peer-$peerIndex",
                                "label" to "n-${rng.nextInt(10_000)}",
                            ),
                        )

                        choice == 3 -> peer.moveStroke(
                            visible[rng.nextInt(visible.size)].id,
                            randomVec(rng),
                        )

                        choice == 4 -> peer.moveStrokeBy(
                            visible[rng.nextInt(visible.size)].id,
                            randomVec(rng),
                        )

                        choice == 5 || choice == 6 -> peer.setProperty(
                            visible[rng.nextInt(visible.size)].id,
                            listOf("color", "note", "tag", "owner")[rng.nextInt(4)],
                            "v-${rng.nextInt(1_000)}",
                        )

                        choice == 7 -> peer.removeProperty(
                            visible[rng.nextInt(visible.size)].id,
                            listOf("tag", "note", "owner")[rng.nextInt(3)],
                        )

                        else -> peer.deleteStroke(visible[rng.nextInt(visible.size)].id)
                    }
                    if (op != null) localOps[peerIndex].add(op)
                    wall[peerIndex] += rng.nextInt(4).toLong()
                }
            }

            // Phase 3: deliver all operations in a different shuffled, duplicated,
            // chunked order to each peer. Out-of-order creates/moves/deletes and
            // duplicate replays must all converge to identical snapshots and docs.
            val everyOp = peers.flatMap { allOps(it) }
            val expected = engine("oracle-${seed.hashCode()}") { 0L }
            expected.merge(everyOp)
            val expectedClock = CrdtVersionVector(
                everyOp.groupBy { it.origin }
                    .mapValues { (_, ops) -> ops.maxOf { it.sequence } }
                    .toSortedMap(),
            )

            for (peerIndex in 0..2) {
                val peer = peers[peerIndex]
                val delivery = ArrayList<CrdtOperation>(everyOp.size * 3 / 2 + 1)
                delivery.addAll(everyOp)
                repeat(everyOp.size / 2) {
                    delivery.add(everyOp[rng.nextInt(everyOp.size)])
                }
                // Also replay a few local ops twice for explicit idempotency pressure.
                repeat(5) {
                    val own = localOps[peerIndex]
                    if (own.isNotEmpty()) delivery.add(own[rng.nextInt(own.size)])
                }
                delivery.shuffle(rng)

                var cursor = 0
                while (cursor < delivery.size) {
                    val chunkSize = 1 + rng.nextInt(7)
                    val end = minOf(delivery.size, cursor + chunkSize)
                    peer.merge(delivery.subList(cursor, end))
                    totalDelivered += end - cursor
                    cursor = end
                }

                assertEquals(
                    "seed=$seed peer=$peerIndex snapshot mismatch",
                    expected.toSnapshotJson(),
                    peer.toSnapshotJson(),
                )
                assertEquals(
                    "seed=$seed peer=$peerIndex document mismatch",
                    expected.toJson(),
                    peer.toJson(),
                )
                assertEquals(expected.snapshot(), peer.snapshot())
                // Every operation from every origin was delivered, so contiguous clocks match.
                assertEquals(expectedClock, peer.clock)
            }

            // All peers agree with each other as well.
            assertConverged(peers[0], peers[1], peers[2])
            assertFalse(peers[0].snapshot().isEmpty)
            assertEquals(peers[0].clock, peers[1].clock)
            assertEquals(peers[1].clock, peers[2].clock)
        }
        assertTrue(totalDelivered > 0)
    }

    @Test
    fun randomizedThreePeerConvergenceWithRandomJsonRestarts() {
        val rng = Random(4_242L)
        var now = 80_000L
        val peers = MutableList(3) { index ->
            engine("restart-peer-$index") { now + index }
        }

        repeat(20) {
            val peer = peers[rng.nextInt(3)]
            val visible = peer.snapshot().strokes
            if (visible.isEmpty() || rng.nextInt(3) == 0) {
                peer.createStroke(points = randomPoints(rng))
            } else {
                val target = visible[rng.nextInt(visible.size)]
                when (rng.nextInt(4)) {
                    0 -> peer.moveStroke(target.id, randomVec(rng))
                    1 -> peer.setProperty(target.id, "k", "v${rng.nextInt(100)}")
                    2 -> peer.removeProperty(target.id, "k")
                    else -> peer.deleteStroke(target.id)
                }
            }
            now += 1L
        }

        val everyOp = peers.flatMap { allOps(it) }
        // Simulate each peer restarting from JSON after receiving a random subset
        // of remote deltas, then catching up with the remaining deltas.
        for (index in 0..2) {
            val peer = peers[index]
            val remote = everyOp.filter { it.origin != peer.replicaId }.shuffled(rng)
            val split = rng.nextInt(remote.size + 1)
            peer.merge(remote.subList(0, split))
            val restarted = SpatialSharedWhiteboardCrdt.fromJson(
                json = peer.toJson(),
                replicaId = peer.replicaId,
                wallClock = { now + 100L + index },
            )
            restarted.merge(remote.subList(split, remote.size))
            peers[index] = restarted
        }

        val oracle = engine("restart-oracle") { 0L }
        oracle.merge(everyOp)
        for (peer in peers) {
            // Deliver any deltas missed due to random split/restart.
            peer.merge(oracle.deltasSince(peer.clock))
            oracle.merge(peer.deltasSince(oracle.clock))
        }
        assertConverged(oracle, peers[0], peers[1], peers[2])
    }

    @Test
    fun concurrentThreePeersCreatingSameStrokeIdResolveDeterministically() {
        val a = engine("peer-a") { 1_000L }
        val b = engine("peer-b") { 2_000L }
        val c = engine("peer-c") { 2_000L }

        val opA = a.createStroke(
            points = points(0f, 0f, 0f),
            colorHex = "#111111",
            strokeId = "contested",
        )
        val opB = b.createStroke(
            points = points(1f, 1f, 1f),
            colorHex = "#222222",
            strokeId = "contested",
        )
        val opC = c.createStroke(
            points = points(2f, 2f, 2f),
            colorHex = "#333333",
            strokeId = "contested",
        )

        // opB and opC share physical 2_000 and logical 0 => node id breaks tie (peer-c wins).
        assertTrue(opC.timestamp > opB.timestamp)
        assertTrue(opB.timestamp > opA.timestamp)

        val observer1 = engine("obs-1") { 0L }
        val observer2 = engine("obs-2") { 0L }
        observer1.merge(listOf(opA, opB, opC))
        observer2.merge(listOf(opC, opB, opA))
        assertConverged(observer1, observer2)
        val stroke = observer1.stroke("contested")!!
        assertEquals("#333333", stroke.colorHex)
        assertEquals(points(2f, 2f, 2f), stroke.points)
    }

    @Test
    fun largeBatchRandomMergeIsStableAndHandlesEmptyDeltas() {
        val rng = Random(9_001L)
        val producer = engine("producer") { 10_000L }
        val ops = ArrayList<CrdtOperation>()
        repeat(50) { index ->
            ops.add(
                producer.createStroke(
                    points = points(index.toFloat(), rng.nextFloat(), 0f),
                    properties = mapOf("i" to index.toString()),
                    strokeId = "s-$index",
                ),
            )
            if (index % 5 == 0) ops.add(producer.deleteStroke("s-$index")!!)
        }
        assertEquals(60, ops.size)
        assertTrue(engine("empty") { 0L }.deltasSince(CrdtVersionVector.EMPTY).isEmpty())
        assertTrue(engine("empty") { 0L }.deltasSince(CrdtHlc.ZERO).isEmpty())

        val shuffled = ops.shuffled(rng)
        val a = engine("a") { 0L }
        val b = engine("b") { 0L }
        a.merge(ops)
        b.merge(shuffled + shuffled.take(15))
        assertConverged(a, b)
        assertEquals(40, a.strokeCount)
        assertEquals(10, a.tombstoneCount)
        assertEquals(40, a.snapshot().strokeCount)
    }
}
