package com.bloodaura.core.anchors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RoomAnchorPersistenceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun anchor(
        id: String,
        windowId: String = "win-$id",
        x: Float = 0f,
        y: Float = 1.2f,
        z: Float = 1.5f,
        yawDeg: Float = 0f,
        pitchDeg: Float = 0f,
        confidence: Float = 0.95f,
        lastSeenMs: Long = 1_000L,
    ) = PersistedAnchor(id, windowId, x, y, z, yawDeg, pitchDeg, confidence, lastSeenMs)

    private fun room(
        id: String,
        name: String = id.replaceFirstChar { it.uppercase() },
        kind: String = "ROOM",
        snapshot: String = "${id}_snapshot",
        anchors: List<PersistedAnchor> = emptyList(),
    ) = RoomProfile(id, name, kind, snapshot, anchors)

    // ── Serialization ───────────────────────────────────────────────────────

    @Test
    fun roomAndAnchor_serializeDeserializeRoundTrip() {
        val persistence = RoomAnchorPersistence()
        val desk = room(
            id = "desk",
            name = "Desk",
            kind = "WORKSPACE",
            snapshot = "desk_default",
            anchors = listOf(
                anchor("a1", windowId = "spotify", x = 0.5f, y = 1.1f, z = 1.8f, yawDeg = -12f, pitchDeg = 4f),
                anchor("a2", windowId = "code", x = -0.4f, y = 1.3f, z = 2.0f, yawDeg = 8f),
            ),
        )

        val single = persistence.serializeRoom(desk)
        assertEquals(desk, persistence.deserializeRoom(single))

        val all = persistence.serializeRooms(listOf(desk, room("couch")))
        assertEquals(listOf(desk, room("couch")), persistence.deserializeRooms(all))
    }

    @Test
    fun deserialize_ignoresUnknownKeys() {
        val persistence = RoomAnchorPersistence()
        val payload = """
            {
              "id": "bed",
              "name": "Bed",
              "kind": "SLEEP",
              "defaultSnapshotName": "bed_snapshot",
              "futureField": true,
              "anchors": []
            }
        """.trimIndent()
        val decoded = persistence.deserializeRoom(payload)
        assertEquals("bed", decoded.id)
        assertEquals("Bed", decoded.name)
        assertTrue(decoded.anchors.isEmpty())
    }

    // ── In-memory storage ───────────────────────────────────────────────────

    @Test
    fun inMemoryStorage_saveGetListDelete() {
        val persistence = RoomAnchorPersistence()
        val desk = room("desk", anchors = listOf(anchor("a1")))
        val couch = room("couch", anchors = listOf(anchor("a2")))

        persistence.saveRoom(desk)
        persistence.saveRoom(couch)

        assertEquals(desk, persistence.getRoom("desk"))
        assertEquals(listOf(couch, desk), persistence.listRooms())
        assertEquals(couch, persistence.findRoomByName("COUCH"))
        assertNull(persistence.findRoomByName("Kitchen"))

        assertTrue(persistence.deleteRoom("couch"))
        assertFalse(persistence.deleteRoom("couch"))
        assertNull(persistence.getRoom("couch"))
        assertEquals(listOf(desk), persistence.listRooms())
    }

    @Test
    fun recordAnchor_updatesExistingAndAddsNew() {
        val persistence = RoomAnchorPersistence()
        persistence.saveRoom(room("studio", anchors = listOf(anchor("a1", x = 0f))))

        val updated1 = persistence.recordAnchor("studio", anchor("a1", x = 0.3f))
        assertNotNull(updated1)
        assertEquals(1, updated1!!.anchors.size)
        assertEquals(0.3f, updated1.anchors.first().x, 1e-5f)

        val updated2 = persistence.recordAnchor("studio", anchor("a2", windowId = "maps"))
        assertEquals(2, updated2!!.anchors.size)
        assertEquals(listOf("a1", "a2"), updated2.anchors.map { it.anchorId })

        assertNull(persistence.recordAnchor("missing", anchor("a3")))
    }

    // ── File storage ────────────────────────────────────────────────────────

    @Test
    fun fileStorage_persistsAndReloadsRoomsAcrossInstances() {
        val dir = tempFolder.newFolder("anchor-store")
        val writer = RoomAnchorPersistence(dir)
        val desk = room(
            id = "desk",
            name = "Desk",
            anchors = listOf(anchor("a1", windowId = "spotify", confidence = 0.8f)),
        )
        val kitchen = room("kitchen", name = "Kitchen")
        writer.saveRoom(desk)
        writer.saveRoom(kitchen)

        // One JSON file per room under rooms/.
        val roomsDir = File(dir, RoomAnchorPersistence.ROOMS_SUBDIR)
        assertTrue(roomsDir.isDirectory)
        val files = roomsDir.listFiles()!!.filter { it.isFile }
        assertEquals(2, files.size)
        assertTrue(files.all { it.name.endsWith(".json") })

        val reader = RoomAnchorPersistence(dir)
        assertEquals(listOf(desk, kitchen), reader.listRooms())
        assertEquals(desk, reader.getRoom("desk"))
    }

    @Test
    fun fileStorage_ignoresNonJsonFilesWhenListing() {
        val dir = tempFolder.newFolder("filter-store")
        val persistence = RoomAnchorPersistence(dir)
        persistence.saveRoom(room("desk"))

        val roomsDir = File(dir, RoomAnchorPersistence.ROOMS_SUBDIR)
        File(roomsDir, "notes.txt").writeText("ignore me")
        File(roomsDir, "room.json.bak").writeText("{not json")
        File(roomsDir, ".DS_Store").writeText("junk")
        assertTrue(File(roomsDir, "subdir.json").mkdir())

        val reloaded = RoomAnchorPersistence(dir)
        assertEquals(listOf(room("desk")), reloaded.listRooms())
    }

    @Test
    fun fileStorage_skipsCorruptJsonAndSanitizesFileNames() {
        val dir = tempFolder.newFolder("corrupt-store")
        val persistence = RoomAnchorPersistence(dir)
        persistence.saveRoom(room("../escape", name = "Suspicious"))

        val roomsDir = File(dir, RoomAnchorPersistence.ROOMS_SUBDIR)
        File(roomsDir, "broken.json").writeText("{ definitely not valid json")

        // The stored file must stay inside rooms/ and not escape the parent.
        val stored = persistence.roomFile("../escape")!!
        assertEquals(roomsDir.canonicalFile, stored.parentFile?.canonicalFile)
        assertFalse(File(dir, "escape.json").exists())

        val reloaded = RoomAnchorPersistence(dir)
        assertEquals(1, reloaded.listRooms().size)
        assertEquals("../escape", reloaded.listRooms().first().id)
    }

    @Test
    fun fileStorage_deleteAndClearRemoveFiles() {
        val dir = tempFolder.newFolder("delete-store")
        val persistence = RoomAnchorPersistence(dir)
        persistence.saveRoom(room("desk"))
        persistence.saveRoom(room("couch"))

        assertTrue(persistence.deleteRoom("couch"))
        assertFalse(persistence.roomFile("couch")!!.exists())

        persistence.clear()
        assertTrue(persistence.listRooms().isEmpty())
        assertFalse(persistence.roomFile("desk")!!.exists())

        val reloaded = RoomAnchorPersistence(dir)
        assertTrue(reloaded.listRooms().isEmpty())
    }

    // ── Relocalization confidence scoring ───────────────────────────────────

    @Test
    fun relocalizationConfidence_exactMatchIsOne() {
        val persistence = RoomAnchorPersistence()
        val room = room(
            "desk",
            anchors = listOf(
                anchor("a1", x = 0.5f, y = 1.0f, z = 2.0f, yawDeg = 15f, pitchDeg = -5f),
                anchor("a2", x = -0.5f, y = 1.1f, z = 1.8f, yawDeg = -20f, pitchDeg = 2f),
            ),
        )
        val observed = room.anchors

        assertEquals(1f, persistence.scoreRelocalization(observed, room), 1e-4f)
    }

    @Test
    fun relocalizationConfidence_degradesWithDistanceAndOrientationError() {
        val persistence = RoomAnchorPersistence()
        val room = room("desk", anchors = listOf(anchor("a1", x = 0f, y = 1f, z = 2f, yawDeg = 0f)))
        val exact = persistence.scoreRelocalization(room.anchors, room)

        val shifted = persistence.scoreRelocalization(
            listOf(anchor("a1", x = 0.1f, y = 1f, z = 2f, yawDeg = 0f)),
            room,
            positionToleranceMeters = 0.25f,
        )
        assertTrue(shifted < exact)
        assertTrue(shifted > 0.5f)

        val far = persistence.scoreRelocalization(
            listOf(anchor("a1", x = 2f, y = 1f, z = 2f)),
            room,
        )
        assertTrue(far < shifted)

        val rotated = persistence.scoreRelocalization(
            listOf(anchor("a1", x = 0f, y = 1f, z = 2f, yawDeg = 60f)),
            room,
        )
        assertTrue(rotated < exact)
        assertTrue(rotated > 0.6f)
    }

    @Test
    fun relocalizationConfidence_unmatchedAnchorsReduceScore() {
        val persistence = RoomAnchorPersistence()
        val room = room(
            "desk",
            anchors = listOf(
                anchor("a1", x = 0f, y = 1f, z = 2f),
                anchor("a2", x = 1f, y = 1f, z = 2f),
            ),
        )
        val partial = listOf(
            room.anchors[0],
            anchor("unknown", windowId = "unknown-win", x = 3f, y = 3f, z = 3f),
        )
        val score = persistence.scoreRelocalization(partial, room)
        assertTrue(score > 0f)
        assertTrue(score < 0.75f)
    }

    @Test
    fun relocalizationConfidence_handlesEmptyInputsAndYawWraparound() {
        val persistence = RoomAnchorPersistence()
        val room = room("desk", anchors = listOf(anchor("a1", yawDeg = 179f)))
        assertEquals(0f, persistence.scoreRelocalization(emptyList(), room), 0f)
        assertEquals(0f, persistence.scoreRelocalization(room.anchors, room("empty")), 0f)

        val wrapped = persistence.scoreRelocalization(
            listOf(anchor("a1", yawDeg = -181f)),
            room,
            angularToleranceDeg = 10f,
        )
        assertEquals(1f, wrapped, 1e-4f)

        // A 2-degree wraparound error is scored as a small error, not ~360 degrees.
        val nearWrap = persistence.scoreRelocalization(
            listOf(anchor("a1", yawDeg = -179f)),
            room,
            angularToleranceDeg = 10f,
        )
        assertTrue(nearWrap > 0.95f)
    }

    @Test
    fun relocalizationConfidence_matchesByWindowIdFallback() {
        val persistence = RoomAnchorPersistence()
        val saved = anchor("saved-id", windowId = "spotify")
        val observed = anchor("runtime-id", windowId = "spotify", confidence = 0.8f)
        val room = room("desk", anchors = listOf(saved))

        val score = persistence.scoreRelocalization(listOf(observed), room, angularToleranceDeg = 5f)
        assertEquals(1f, score, 1e-4f)
    }

    // ── Auto-match room ─────────────────────────────────────────────────────

    @Test
    fun matchRoom_selectsRoomWithClosestAnchorSet() {
        val persistence = RoomAnchorPersistence()
        val desk = room("desk", anchors = listOf(anchor("a1", x = 0f, y = 1f, z = 2f)))
        val couch = room("couch", anchors = listOf(anchor("a1", x = 3f, y = 0.5f, z = 4f)))
        val bed = room("bed", anchors = listOf(anchor("a1", x = -3f, y = 0.5f, z = 1f)))

        val observed = listOf(anchor("a1", x = 0.05f, y = 1f, z = 2.02f))
        val match = persistence.matchRoom(observed, listOf(desk, couch, bed))
        assertNotNull(match)
        assertEquals("desk", match!!.room.id)
        assertEquals(listOf("a1"), match.matchedAnchorIds)
        assertTrue(match.confidence > 0.8f)
    }

    @Test
    fun matchRoom_returnsNullBelowMinimumConfidence() {
        val persistence = RoomAnchorPersistence()
        val desk = room("desk", anchors = listOf(anchor("a1", x = 0f, y = 1f, z = 2f)))
        val observed = listOf(anchor("a1", x = 10f, y = 10f, z = 10f))

        assertNull(persistence.matchRoom(observed, listOf(desk), minimumConfidence = 0.5f))
        assertNull(persistence.matchRoom(emptyList(), listOf(desk)))
        assertNull(persistence.matchRoom(listOf(anchor("a1")), emptyList()))
    }

    @Test
    fun matchRoom_instanceOverloadUsesStoredRooms() {
        val persistence = RoomAnchorPersistence()
        persistence.saveRoom(room("desk", anchors = listOf(anchor("desk-1", x = 0f, y = 1f, z = 2f))))
        persistence.saveRoom(room("bed", anchors = listOf(anchor("bed-1", x = 0f, y = 0.5f, z = 1f))))

        val observed = listOf(
            anchor("bed-1", x = 0f, y = 0.5f, z = 1f),
            anchor("bed-2", windowId = "lamp", x = 1f, y = 0.5f, z = 1f),
        )
        val match = persistence.matchRoom(observed)
        assertNotNull(match)
        assertEquals("bed", match!!.room.id)
    }

    @Test
    fun matchRoom_tiesPreferLowerRoomIdDeterministically() {
        val persistence = RoomAnchorPersistence()
        val roomB = room("room-b", anchors = listOf(anchor("a1")))
        val roomA = room("room-a", anchors = listOf(anchor("a1")))

        val match = persistence.matchRoom(listOf(anchor("a1")), listOf(roomB, roomA))
        assertEquals("room-a", match!!.room.id)
    }

    // ── Drift smoothing ─────────────────────────────────────────────────────

    @Test
    fun driftCorrection_smoothsLinearlyAndConverges() {
        val persistence = RoomAnchorPersistence()
        val anchors = listOf(
            anchor("a1", x = 1f, y = 1f, z = 1f, yawDeg = 10f, pitchDeg = 5f),
        )
        val correction = DriftCorrection(dx = 0.4f, dy = -0.2f, dz = 0.1f, dyawDeg = 4f, dpitchDeg = -2f)

        val half = persistence.applyDriftCorrection(anchors, correction, smoothing = 0.5f).single()
        assertEquals(1.2f, half.x, 1e-5f)
        assertEquals(0.9f, half.y, 1e-5f)
        assertEquals(1.05f, half.z, 1e-5f)
        assertEquals(12f, half.yawDeg, 1e-5f)
        assertEquals(4f, half.pitchDeg, 1e-5f)

        val full = persistence.applyDriftCorrection(anchors, correction, smoothing = 1f).single()
        assertEquals(1.4f, full.x, 1e-5f)
        assertEquals(0.8f, full.y, 1e-5f)
        assertEquals(1.1f, full.z, 1e-5f)
        assertEquals(14f, full.yawDeg, 1e-5f)
        assertEquals(3f, full.pitchDeg, 1e-5f)

        // Smoothing clamps out-of-range factors.
        val clampedLow = persistence.applyDriftCorrection(anchors, correction, smoothing = -1f).single()
        assertEquals(1f, clampedLow.x, 1e-5f)
        val clampedHigh = persistence.applyDriftCorrection(anchors, correction, smoothing = 2f).single()
        assertEquals(full.x, clampedHigh.x, 1e-5f)
        assertEquals(full.yawDeg, clampedHigh.yawDeg, 1e-5f)
    }

    @Test
    fun driftCorrection_zeroSmoothingIsNoOpAndRoomOverloadPersists() {
        val persistence = RoomAnchorPersistence()
        val room = room("desk", anchors = listOf(anchor("a1", x = 0f)))
        val correction = DriftCorrection(dx = 1f)

        assertEquals(room.anchors, persistence.applyDriftCorrection(room.anchors, correction, smoothing = 0f))
        assertEquals(room, persistence.applyDriftCorrection(room, correction, smoothing = 0f))

        val corrected = persistence.applyDriftCorrection(
            room = room,
            dx = 0.2f,
            dy = 0f,
            dz = 0f,
            smoothing = 0.5f,
            persist = true,
        )
        assertEquals(0.1f, corrected.anchors.single().x, 1e-5f)
        assertEquals(corrected, persistence.getRoom("desk"))
    }

    // ── Stale anchor pruning ────────────────────────────────────────────────

    @Test
    fun pruneStaleAnchors_removesOldAndLowConfidenceAnchors() {
        val persistence = RoomAnchorPersistence()
        val now = 10_000_000L
        val fresh = anchor("fresh", lastSeenMs = now - 100L, confidence = 0.9f)
        val future = anchor("future", lastSeenMs = now + 500L, confidence = 0.9f)
        val stale = anchor("stale", lastSeenMs = now - 5_000L, confidence = 0.9f)
        val shaky = anchor("shaky", lastSeenMs = now, confidence = 0.1f)

        val kept = persistence.pruneStaleAnchors(
            anchors = listOf(fresh, future, stale, shaky),
            nowMs = now,
            maxAgeMs = 1_000L,
            minimumConfidence = 0.25f,
        )
        assertEquals(listOf("fresh", "future"), kept.map { it.anchorId })
    }

    @Test
    fun pruneStaleAnchors_roomAndAllRoomsPersist() {
        val dir = tempFolder.newFolder("prune-store")
        val persistence = RoomAnchorPersistence(dir)
        val now = 2_000_000_000L
        val keep = anchor("keep", lastSeenMs = now)
        val drop = anchor("drop", lastSeenMs = now - RoomAnchorPersistence.DEFAULT_STALE_AFTER_MS - 1L)
        persistence.saveRoom(room("desk", anchors = listOf(keep, drop)))
        persistence.saveRoom(room("bed", anchors = listOf(keep.copy(anchorId = "keep2"))))

        val prunedRoom = persistence.pruneStaleAnchors(room("desk", anchors = listOf(keep, drop)), now)
        assertEquals(listOf("keep"), prunedRoom.anchors.map { it.anchorId })

        val updated = persistence.pruneAllRooms(now, persist = true)
        assertEquals(listOf("keep"), updated.first { it.id == "desk" }.anchors.map { it.anchorId })
        assertEquals(listOf("keep"), persistence.getRoom("desk")!!.anchors.map { it.anchorId })

        val reloaded = RoomAnchorPersistence(dir)
        assertEquals(listOf("keep"), reloaded.getRoom("desk")!!.anchors.map { it.anchorId })
    }
}
