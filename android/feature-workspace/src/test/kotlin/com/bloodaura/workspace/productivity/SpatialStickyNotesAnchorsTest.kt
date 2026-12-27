package com.bloodaura.workspace.productivity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialStickyNotesAnchorsTest {

    private fun note(
        id: String = "note-1",
        roomId: String = "office",
        text: String = "Buy milk",
        theme: StickyNoteColorTheme = StickyNoteColorTheme.SUNFLOWER,
        x: Float = 0f,
        y: Float = 0f,
        z: Float = 0f,
        normal: StickyNoteVec3 = StickyNoteVec3(0f, 0f, 1f),
        checklist: List<StickyChecklistItem> = emptyList(),
        pinned: Boolean = false,
    ): AnchoredStickyNote = AnchoredStickyNote(
        id = id,
        roomId = roomId,
        text = text,
        colorTheme = theme,
        worldPos = StickyNoteVec3(x, y, z),
        surfaceNormal = normal,
        checklistItems = checklist,
        pinned = pinned,
    )

    // ── CRUD & state flow ───────────────────────────────────────────────────

    @Test
    fun addNoteStoresAndPublishesNote() {
        val engine = SpatialStickyNotesAnchors()
        val added = engine.addNote(note(id = "  n1  ", roomId = " office "))

        assertEquals("n1", added.id)
        assertEquals("office", added.roomId)
        assertEquals(listOf(added), engine.currentNotes)
        assertEquals(listOf(added), engine.notes.value)
        assertEquals(added, engine.note("n1"))
    }

    @Test
    fun addNoteWithSameIdReplacesExisting() {
        val engine = SpatialStickyNotesAnchors()
        engine.addNote(note(id = "n1", text = "old"))
        engine.addNote(note(id = "n1", text = "new"))

        assertEquals(1, engine.currentNotes.size)
        assertEquals("new", engine.note("n1")?.text)
    }

    @Test(expected = IllegalArgumentException::class)
    fun addNoteRejectsBlankId() {
        SpatialStickyNotesAnchors().addNote(note(id = "   "))
    }

    @Test(expected = IllegalArgumentException::class)
    fun addNoteRejectsBlankRoomId() {
        SpatialStickyNotesAnchors().addNote(note(roomId = ""))
    }

    @Test
    fun constructorAcceptsInitialNotesAndSanitizesThem() {
        val engine = SpatialStickyNotesAnchors(
            note(id = "a", roomId = "office"),
            note(id = " ", roomId = "office"),
            note(id = "b", roomId = ""),
            note(id = "c", roomId = "kitchen"),
        )

        assertEquals(listOf("a", "c"), engine.currentNotes.map { it.id })
    }

    @Test
    fun updateAndRemoveNote() {
        val engine = SpatialStickyNotesAnchors(note(id = "n1", text = "old"))

        val updated = engine.updateNote("n1") { it.copy(text = "new") }
        assertEquals("new", updated?.text)
        assertEquals("new", engine.note("n1")?.text)
        assertNull(engine.updateNote("missing") { it })

        val removed = engine.removeNote("n1")
        assertEquals("n1", removed?.id)
        assertTrue(engine.currentNotes.isEmpty())
        assertNull(engine.removeNote("n1"))
    }

    // ── Room filtering ──────────────────────────────────────────────────────

    @Test
    fun roomFilteringAndRoomIds() {
        val engine = SpatialStickyNotesAnchors()
        engine.addNote(note(id = "o1", roomId = "office"))
        engine.addNote(note(id = "k1", roomId = "kitchen"))
        engine.addNote(note(id = "o2", roomId = "office"))
        engine.addNote(note(id = "b1", roomId = "bedroom"))

        assertEquals(listOf("o1", "o2"), engine.notesInRoom("office").map { it.id })
        assertEquals(listOf("k1"), engine.notesInRoom(" kitchen ").map { it.id })
        assertTrue(engine.notesInRoom("garage").isEmpty())
        assertEquals(4, engine.notesInRoom(null).size)
        assertEquals(4, engine.notesInRoom("  ").size)
        assertEquals(listOf("bedroom", "kitchen", "office"), engine.roomIds())
    }

    @Test
    fun moveToRoomAndClearRoom() {
        val engine = SpatialStickyNotesAnchors(
            note(id = "a", roomId = "office"),
            note(id = "b", roomId = "office"),
            note(id = "c", roomId = "kitchen"),
        )

        val moved = engine.moveToRoom("a", "kitchen")
        assertEquals("kitchen", moved?.roomId)
        assertEquals(listOf("a", "c"), engine.notesInRoom("kitchen").map { it.id })
        assertNull(engine.moveToRoom("a", "  "))

        val cleared = engine.clearRoom("office")
        assertEquals(listOf("b"), cleared.map { it.id })
        assertTrue(engine.notesInRoom("office").isEmpty())
        assertEquals(listOf("a", "c"), engine.notesInRoom("kitchen").map { it.id })
        assertTrue(engine.clearRoom("missing").isEmpty())
    }

    // ── Checklist ───────────────────────────────────────────────────────────

    @Test
    fun addToggleAndCheckChecklistItems() {
        val engine = SpatialStickyNotesAnchors(note(id = "n1"))
        val withFirst = engine.addChecklistItem("n1", "  Eggs ")
        assertNotNull(withFirst)
        assertEquals(1, withFirst!!.checklistItems.size)
        assertEquals("Eggs", withFirst.checklistItems[0].text)
        assertFalse(withFirst.checklistItems[0].checked)
        val firstId = withFirst.checklistItems[0].id

        val withSecond = engine.addChecklistItem("n1", "Bread", itemId = "bread")
        assertEquals(listOf(firstId, "bread"), withSecond!!.checklistItems.map { it.id })
        assertEquals(0f, withSecond.checklistProgress, 0f)
        assertFalse(withSecond.isChecklistComplete)

        val toggled = engine.toggleChecklistItem("n1", firstId)
        assertTrue(toggled!!.checklistItem(firstId)!!.checked)
        assertEquals(1, toggled.completedChecklistCount)
        assertEquals(0.5f, toggled.checklistProgress, 0.0001f)
        assertFalse(toggled.isChecklistComplete)

        val toggledBack = engine.toggleChecklistItem("n1", firstId)
        assertFalse(toggledBack!!.checklistItem(firstId)!!.checked)

        val checked = engine.setChecklistItemChecked("n1", "bread", true)
        assertTrue(checked!!.checklistItem("bread")!!.checked)

        val allChecked = engine.setAllChecklistItemsChecked("n1", true)
        assertTrue(allChecked!!.isChecklistComplete)
        assertEquals(1f, allChecked.checklistProgress, 0f)

        val removed = engine.removeChecklistItem("n1", "bread")
        assertEquals(listOf(firstId), removed!!.checklistItems.map { it.id })
        assertFalse(removed.isChecklistComplete)
    }

    @Test
    fun checklistEdgeCasesReturnNullOrUnchanged() {
        val engine = SpatialStickyNotesAnchors(note(id = "n1"))

        assertNull(engine.addChecklistItem("missing", "Item"))
        assertNull(engine.addChecklistItem("n1", "   "))
        assertNull(engine.toggleChecklistItem("n1", "missing"))
        assertNull(engine.toggleChecklistItem("missing", "missing"))
        assertNull(engine.setChecklistItemChecked("n1", "missing", true))
        assertNull(engine.removeChecklistItem("missing", "x"))
        assertNull(engine.setAllChecklistItemsChecked("missing", true))

        val unchanged = engine.removeChecklistItem("n1", "missing")
        assertEquals(emptyList<StickyChecklistItem>(), unchanged!!.checklistItems)

        // Duplicate item ids replace the prior entry.
        engine.addChecklistItem("n1", "First", itemId = "dup")
        val replaced = engine.addChecklistItem("n1", "Second", itemId = "dup")
        assertEquals(1, replaced!!.checklistItems.size)
        assertEquals("Second", replaced.checklistItems[0].text)
    }

    @Test
    fun autoGeneratedChecklistIdsAreUniqueAfterRemoval() {
        val engine = SpatialStickyNotesAnchors(note(id = "n1"))
        engine.addChecklistItem("n1", "One")
        engine.addChecklistItem("n1", "Two")
        val secondId = engine.note("n1")!!.checklistItems[1].id
        engine.removeChecklistItem("n1", secondId)
        val added = engine.addChecklistItem("n1", "Three")
        val ids = added!!.checklistItems.map { it.id }
        assertEquals(2, ids.size)
        assertEquals(ids.size, ids.toSet().size)
    }

    // ── Pinned & colors ─────────────────────────────────────────────────────

    @Test
    fun pinningToggles() {
        val engine = SpatialStickyNotesAnchors(note(id = "n1", pinned = false))

        assertTrue(engine.setPinned("n1", true)!!.pinned)
        assertFalse(engine.togglePinned("n1")!!.pinned)
        assertTrue(engine.togglePinned("n1")!!.pinned)
        assertNull(engine.setPinned("missing", true))
        assertNull(engine.togglePinned("missing"))
    }

    @Test
    fun colorPresetsResolveAndApply() {
        val themes = StickyNoteColorTheme.entries
        assertTrue(themes.size >= 4)
        assertEquals(themes.size, themes.map { it.hex }.toSet().size)
        themes.forEach { theme ->
            assertTrue(Regex("^#[0-9A-F]{6}$").matches(theme.hex))
            assertTrue(theme.label.isNotBlank())
        }

        assertEquals(StickyNoteColorTheme.MINT, StickyNoteColorTheme.fromKey("mint"))
        assertEquals(StickyNoteColorTheme.MINT, StickyNoteColorTheme.fromKey("  MINT "))
        assertEquals(StickyNoteColorTheme.ROSE, StickyNoteColorTheme.fromKey("Rose"))
        assertEquals(StickyNoteColorTheme.DEFAULT, StickyNoteColorTheme.fromKey("unknown"))
        assertEquals(StickyNoteColorTheme.DEFAULT, StickyNoteColorTheme.fromKey(null))
        assertEquals(StickyNoteColorTheme.DEFAULT, StickyNoteColorTheme.fromKey(""))

        val engine = SpatialStickyNotesAnchors(note(id = "n1"))
        assertEquals(
            StickyNoteColorTheme.SKY,
            engine.setColorTheme("n1", StickyNoteColorTheme.SKY)!!.colorTheme,
        )
        assertEquals(
            StickyNoteColorTheme.LAVENDER,
            engine.setColorTheme("n1", "lavender")!!.colorTheme,
        )
        assertEquals(
            StickyNoteColorTheme.DEFAULT,
            engine.setColorTheme("n1", "not-a-theme")!!.colorTheme,
        )
        assertNull(engine.setColorTheme("missing", StickyNoteColorTheme.MINT))
    }

    // ── Geometry ────────────────────────────────────────────────────────────

    @Test
    fun vec3Math() {
        val a = StickyNoteVec3(0f, 0f, 0f)
        val b = StickyNoteVec3(3f, 4f, 0f)

        assertEquals(5f, a.distanceTo(b), 0.0001f)
        assertEquals(5f, b.magnitude(), 0.0001f)
        assertEquals(1f, b.normalized().magnitude(), 0.0001f)
        assertEquals(0.6f, b.normalized().x, 0.0001f)
        assertEquals(0.8f, b.normalized().y, 0.0001f)
        assertEquals(StickyNoteVec3(0f, 0f, 0f), a.normalized())

        assertEquals(11f, b.dot(StickyNoteVec3(1f, 2f, 0f)), 0.0001f)
        assertEquals(StickyNoteVec3(3f, 4f, 0f), (a - StickyNoteVec3(-3f, -4f, 0f)).times(1f))
        assertEquals(StickyNoteVec3(2f, 3f, 4f), StickyNoteVec3(1f, 1f, 1f) + StickyNoteVec3(1f, 2f, 3f))
    }

    // ── Proximity fade ──────────────────────────────────────────────────────

    @Test
    fun opacityCurveIsSmoothstepAndZeroBeyondRange() {
        assertEquals(1f, SpatialStickyNotesAnchors.computeOpacity(0f, 6f), 0f)
        assertEquals(0.5f, SpatialStickyNotesAnchors.computeOpacity(3f, 6f), 0.0001f)
        assertEquals(0f, SpatialStickyNotesAnchors.computeOpacity(6f, 6f), 0f)
        assertEquals(0f, SpatialStickyNotesAnchors.computeOpacity(20f, 6f), 0f)
        assertEquals(0f, SpatialStickyNotesAnchors.computeOpacity(1f, 0f), 0f)
        assertEquals(0f, SpatialStickyNotesAnchors.computeOpacity(1f, -3f), 0f)
        assertEquals(0f, SpatialStickyNotesAnchors.computeOpacity(1f, Float.NaN), 0f)
        assertEquals(1f, SpatialStickyNotesAnchors.computeOpacity(-2f, 6f), 0f)

        // Monotonically decreasing as the viewer backs away.
        var previous = 1f
        var distance = 0f
        while (distance <= 6f) {
            val opacity = SpatialStickyNotesAnchors.computeOpacity(distance, 6f)
            assertTrue("expected monotonic fade at d=$distance", opacity <= previous + 1e-6f)
            assertTrue(opacity in 0f..1f)
            previous = opacity
            distance += 0.25f
        }
    }

    @Test
    fun fadeHexToBlackApproachesTransparentBlack() {
        val theme = StickyNoteColorTheme.SUNFLOWER
        assertEquals(theme.hex, SpatialStickyNotesAnchors.fadeHexToBlack(theme.hex, 1f))
        assertEquals("#000000", SpatialStickyNotesAnchors.fadeHexToBlack(theme.hex, 0f))
        assertEquals("#000000", SpatialStickyNotesAnchors.fadeHexToBlack(theme.hex, -1f))
        assertEquals("#806B28", SpatialStickyNotesAnchors.fadeHexToBlack(theme.hex, 0.5f))

        // Opacity above 1 clamps to the full swatch; malformed hex is black.
        assertEquals(theme.hex, SpatialStickyNotesAnchors.fadeHexToBlack(theme.hex, 4f))
        assertEquals("#000000", SpatialStickyNotesAnchors.fadeHexToBlack("bogus", 1f))
        assertEquals("#FFFFFF", SpatialStickyNotesAnchors.fadeHexToBlack("#fff", 1f))
    }

    @Test
    fun computeVisibleNotesFadesWithProximity() {
        val engine = SpatialStickyNotesAnchors(
            note(id = "desk", roomId = "office", x = 0f, y = 1f, z = 0f),
        )

        // Standing at the desk: fully/nearly opaque.
        val close = engine.computeVisibleNotes(0.4f, 1f, 0f, maxDistanceMeters = 6f)
        assertEquals(1, close.size)
        val desk = close.single()
        assertEquals(0.4f, desk.distanceMeters, 0.0001f)
        assertTrue(desk.opacity > 0.95f)
        assertFalse(desk.isTransparent)
        assertEquals(
            SpatialStickyNotesAnchors.fadeHexToBlack(
                StickyNoteColorTheme.SUNFLOWER.hex,
                desk.opacity,
            ),
            desk.renderedColorHex,
        )

        // Halfway across the room: partially faded, strictly between the extremes.
        val mid = engine.computeVisibleNotes(0f, 1f, -3f, maxDistanceMeters = 6f).single()
        assertEquals(0.5f, mid.opacity, 0.0001f)
        assertTrue(mid.renderedColorHex != StickyNoteColorTheme.SUNFLOWER.hex)
        assertTrue(mid.renderedColorHex != "#000000")

        // Across the house: fully transparent, dropped from visible list.
        assertTrue(engine.computeVisibleNotes(12f, 1f, 0f, maxDistanceMeters = 6f).isEmpty())
        assertEquals(
            0f,
            engine.opacityForNote("desk", 12f, 1f, 0f, maxDistanceMeters = 6f),
            0f,
        )
        assertTrue(engine.computeVisibleNotes(0f, 1f, 6f, maxDistanceMeters = 6f).isEmpty())
        assertEquals(0f, engine.opacityForNote("missing", 0f, 0f, 0f), 0f)
    }

    @Test
    fun computeVisibleNotesSortsPinnedThenNearest() {
        val engine = SpatialStickyNotesAnchors(
            note(id = "far", x = 4f),
            note(id = "near", x = 1f),
            note(id = "mid", x = 2f),
            note(id = "pinned-far", x = 5f, pinned = true),
        )

        val visible = engine.computeVisibleNotes(0f, 0f, 0f, maxDistanceMeters = 6f)
        assertEquals(listOf("pinned-far", "near", "mid", "far"), visible.map { it.note.id })
        assertTrue(visible.first().isPinned)
        assertEquals(listOf(5f, 1f, 2f, 4f), visible.map { it.distanceMeters })
    }

    @Test
    fun computeVisibleNotesHonorsMaxDistanceAndInvalidRange() {
        val engine = SpatialStickyNotesAnchors(
            note(id = "near", x = 1f),
            note(id = "far", x = 4f),
        )

        assertEquals(listOf("near"), engine.computeVisibleNotes(0f, 0f, 0f, 2f).map { it.note.id })
        assertTrue(engine.computeVisibleNotes(0f, 0f, 0f, 0f).isEmpty())
        assertTrue(engine.computeVisibleNotes(0f, 0f, 0f, -1f).isEmpty())
        assertTrue(engine.computeVisibleNotes(0f, 0f, 0f, Float.POSITIVE_INFINITY).isEmpty())
    }

    @Test
    fun visibleNoteOpacityUsesCustomNoteTheme() {
        val engine = SpatialStickyNotesAnchors(
            note(id = "mint", theme = StickyNoteColorTheme.MINT, x = 0f),
        )
        val visible = engine.computeVisibleNotes(0f, 0f, 0f).single()
        assertEquals(1f, visible.opacity, 0f)
        assertTrue(visible.isFullyOpaque)
        assertEquals(StickyNoteColorTheme.MINT.hex, visible.renderedColorHex)
    }

    // ── Serialization & persistence ─────────────────────────────────────────

    @Test
    fun anchoredNoteSerializesAllFields() {
        val original = note(
            id = "n1",
            roomId = "office",
            text = "Ship it",
            theme = StickyNoteColorTheme.PEACH,
            x = 1.5f,
            y = 2.25f,
            z = -0.5f,
            normal = StickyNoteVec3(0f, 0f, -1f),
            checklist = listOf(
                StickyChecklistItem(id = "c1", text = "Review", checked = true),
                StickyChecklistItem(id = "c2", text = "Merge", checked = false),
            ),
            pinned = true,
        )

        val raw = SpatialStickyNotesAnchors.encodeRoomSnapshot("office", listOf(original))
        val snapshot = SpatialStickyNotesAnchors.decodeRoomSnapshot(raw)
        assertNotNull(snapshot)
        assertEquals(StickyNoteRoomSnapshot.SCHEMA_VERSION, snapshot!!.schemaVersion)
        assertEquals("office", snapshot.roomId)
        assertEquals(listOf(original), snapshot.notes)

        val visible = VisibleStickyNote(
            note = original,
            distanceMeters = 1.5f,
            opacity = 0.75f,
            renderedColorHex = "#123456",
        )
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val visibleRaw = json.encodeToString(VisibleStickyNote.serializer(), visible)
        assertEquals(visible, json.decodeFromString(VisibleStickyNote.serializer(), visibleRaw))
    }

    @Test
    fun roomJsonRoundTripRestoresOnlyThatRoom() {
        val officeNotes = listOf(
            note(
                id = "o1",
                roomId = "office",
                text = "Standup at 9",
                theme = StickyNoteColorTheme.SKY,
                x = 0.5f,
                y = 1.2f,
                z = -0.3f,
                checklist = listOf(StickyChecklistItem("c1", "Notes", checked = true)),
                pinned = true,
            ),
            note(id = "o2", roomId = "office", text = "Call Alex"),
        )
        val source = SpatialStickyNotesAnchors(
            officeNotes +
                note(id = "k1", roomId = "kitchen", text = "Groceries"),
        )

        val exported = source.exportRoomJson("office")
        val decoded = SpatialStickyNotesAnchors.decodeRoomSnapshot(exported)
        assertEquals(officeNotes, decoded?.notes)

        // Import into an engine that already has data in other rooms.
        val target = SpatialStickyNotesAnchors(note(id = "k1", roomId = "kitchen", text = "Keep me"))
        assertTrue(target.importRoomJson(exported))

        assertEquals(officeNotes, target.notesInRoom("office"))
        assertEquals(listOf("Keep me"), target.notesInRoom("kitchen").map { it.text })
        assertEquals(officeNotes, source.notesInRoom("office"))

        // Re-export produces identical notes and structure.
        val reExported = target.exportRoomJson("office")
        assertEquals(decoded, SpatialStickyNotesAnchors.decodeRoomSnapshot(reExported))
    }

    @Test
    fun importRoomJsonReplacesExistingRoomNotes() {
        val engine = SpatialStickyNotesAnchors(
            note(id = "old", roomId = "office", text = "Old"),
            note(id = "k1", roomId = "kitchen", text = "Kitchen"),
        )
        val payload = SpatialStickyNotesAnchors.encodeRoomSnapshot(
            "office",
            listOf(note(id = "new", roomId = "office", text = "New")),
        )

        assertTrue(engine.importRoomJson(payload))
        assertEquals(listOf("new"), engine.notesInRoom("office").map { it.id })
        assertEquals(listOf("k1"), engine.notesInRoom("kitchen").map { it.id })
    }

    @Test
    fun malformedRoomJsonIsRejectedWithoutMutatingState() {
        val engine = SpatialStickyNotesAnchors(note(id = "keep", roomId = "office"))
        val before = engine.currentNotes

        assertFalse(engine.importRoomJson(""))
        assertFalse(engine.importRoomJson("   "))
        assertFalse(engine.importRoomJson("not json"))
        assertFalse(engine.importRoomJson("{}"))
        assertFalse(engine.importRoomJson("""{"roomId":"office","notes":"oops"}"""))
        assertNull(SpatialStickyNotesAnchors.decodeRoomSnapshot("{\"roomId\":\" \"}"))
        assertNull(SpatialStickyNotesAnchors.decodeRoomSnapshot(""))
        assertEquals(before, engine.currentNotes)
    }

    @Test
    fun decodeIgnoresUnknownKeysAndDeduplicatesNoteIds() {
        val raw = """
            {
              "schemaVersion": 1,
              "roomId": "study",
              "futureField": true,
              "notes": [
                {"id": "dup", "roomId": "study", "text": "first"},
                {"id": "dup", "roomId": "study", "text": "second"},
                {"id": " ", "roomId": "study", "text": "invalid"}
              ]
            }
        """.trimIndent()

        val snapshot = SpatialStickyNotesAnchors.decodeRoomSnapshot(raw)
        assertNotNull(snapshot)
        assertEquals(1, snapshot!!.notes.size)
        assertEquals("second", snapshot.notes[0].text)
    }

    @Test(expected = IllegalArgumentException::class)
    fun exportRoomJsonRejectsBlankRoomId() {
        SpatialStickyNotesAnchors().exportRoomJson("  ")
    }
}
