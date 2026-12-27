package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialKanbanBoardTest {

    private class FakeClock(var now: Long = 10_000L)

    private class TestRig(blockWip: Boolean = true) {
        val clock = FakeClock()
        private var seq = 0
        val engine = SpatialKanbanEngine(
            clock = { clock.now },
            cardIdGenerator = { "card-${++seq}" },
            blockOnWipExceeded = blockWip,
        )
    }

    private fun addWallCard(
        engine: SpatialKanbanEngine,
        title: String,
        x: Float,
        y: Float,
        z: Float,
        tags: List<String> = emptyList(),
    ): SpatialStickyCard = engine.addCard(
        title = title,
        onWall = true,
        wallAnchorX = x,
        wallAnchorY = y,
        wallAnchorZ = z,
        tags = tags,
    )!!

    // -----------------------------------------------------------------
    // Defaults & column CRUD
    // -----------------------------------------------------------------

    @Test
    fun `default board seeds backlog in progress review and done`() {
        val e = SpatialKanbanEngine()
        val columns = e.state.value.columns
        assertEquals(listOf("backlog", "in-progress", "review", "done"), columns.map { it.id })
        assertEquals(listOf("Backlog", "In Progress", "Review", "Done"), columns.map { it.title })
        assertEquals(listOf(0, 3, 5, 0), columns.map { it.wipLimit })
        assertTrue(e.state.value.cards.isEmpty())
        assertEquals("init", e.state.value.lastAction)
        assertFalse(e.state.value.canUndo)
        assertFalse(e.state.value.canRedo)
    }

    @Test
    fun `default columns factory returns fresh independent lists`() {
        val first = SpatialKanbanEngine.defaultColumns()
        val second = SpatialKanbanEngine.defaultColumns()
        assertEquals(first, second)
        assertNotEquals(System.identityHashCode(first), System.identityHashCode(second))
        assertEquals(4, first.size)
    }

    @Test
    fun `two engines do not share mutable board state`() {
        val e1 = SpatialKanbanEngine()
        val e2 = SpatialKanbanEngine()
        e1.addCard("Only in first")
        assertEquals(1, e1.state.value.cards.size)
        assertTrue(e2.state.value.cards.isEmpty())
    }

    @Test
    fun `addColumn creates custom column with slug id and pushes history`() {
        val rig = TestRig()
        val e = rig.engine
        val column = e.addColumn("Blocked Items", wipLimit = 2, accentHex = "#FF0000")
        assertNotNull(column)
        assertEquals("col-blocked-items", column!!.id)
        assertEquals("Blocked Items", column.title)
        assertEquals(2, column.wipLimit)
        assertEquals("#FF0000", column.accentHex)
        assertEquals(5, e.state.value.columns.size)
        assertTrue(e.state.value.canUndo)
        assertEquals(1, e.state.value.undoDepth)
    }

    @Test
    fun `addColumn rejects blank title and leaves state untouched`() {
        val e = SpatialKanbanEngine()
        assertNull(e.addColumn("   "))
        assertEquals(4, e.state.value.columns.size)
        assertFalse(e.state.value.canUndo)
    }

    @Test
    fun `addColumn rejects duplicate explicit id`() {
        val e = SpatialKanbanEngine()
        assertNull(e.addColumn("Duplicate", columnId = "backlog"))
        assertEquals(4, e.state.value.columns.size)
        val custom = e.addColumn("QA", columnId = "qa")
        assertEquals("qa", custom!!.id)
        assertNull(e.addColumn("Another QA", columnId = "qa"))
    }

    @Test
    fun `addColumn generates unique ids for repeated titles`() {
        val e = SpatialKanbanEngine()
        val first = e.addColumn("QA")!!
        val second = e.addColumn("QA")!!
        assertEquals("col-qa", first.id)
        assertEquals("col-qa-2", second.id)
        assertNotEquals(first.id, second.id)
    }

    @Test
    fun `addColumn coerces negative wip limit to unlimited`() {
        val e = SpatialKanbanEngine()
        val column = e.addColumn("Notes", wipLimit = -4)!!
        assertEquals(0, column.wipLimit)
        assertTrue(column.isWipUnlimited)
    }

    @Test
    fun `updateColumn edits title wip and accent`() {
        val e = SpatialKanbanEngine()
        val column = e.addColumn("Review Queue", wipLimit = 2)!!
        assertTrue(e.updateColumn(column.id, title = "QA Review", wipLimit = 4, accentHex = "#00FFAA"))
        val updated = e.state.value.columnById(column.id)!!
        assertEquals("QA Review", updated.title)
        assertEquals(4, updated.wipLimit)
        assertEquals("#00FFAA", updated.accentHex)
    }

    @Test
    fun `updateColumn rejects blank title unknown column and reports no-op truthy`() {
        val e = SpatialKanbanEngine()
        assertFalse(e.updateColumn("backlog", title = "  "))
        assertEquals("Backlog", e.state.value.columnById("backlog")!!.title)
        assertFalse(e.updateColumn("missing", title = "Nope"))
        assertTrue(e.updateColumn("backlog", title = "Backlog"))
        assertFalse(e.state.value.canUndo)
    }

    @Test
    fun `removeColumn removes empty custom column`() {
        val e = SpatialKanbanEngine()
        val column = e.addColumn("Scratch")!!
        assertTrue(e.removeColumn(column.id))
        assertEquals(4, e.state.value.columns.size)
        assertNull(e.state.value.columnById(column.id))
    }

    @Test
    fun `removeColumn refuses non-empty column unless deleteCards is set`() {
        val e = SpatialKanbanEngine()
        e.addCard("Stays put")
        assertFalse(e.removeColumn("backlog"))
        assertEquals(4, e.state.value.columns.size)
        assertEquals(1, e.state.value.cards.size)

        assertTrue(e.removeColumn("backlog", deleteCards = true))
        assertEquals(3, e.state.value.columns.size)
        assertTrue(e.state.value.cards.isEmpty())
    }

    @Test
    fun `removeColumn refuses to remove the last remaining column`() {
        val e = SpatialKanbanEngine()
        assertTrue(e.removeColumn("in-progress"))
        assertTrue(e.removeColumn("review"))
        assertTrue(e.removeColumn("backlog"))
        assertEquals(1, e.state.value.columns.size)
        assertFalse(e.removeColumn("done"))
        assertEquals(1, e.state.value.columns.size)
    }

    @Test
    fun `removeColumn returns false for unknown id`() {
        val e = SpatialKanbanEngine()
        assertFalse(e.removeColumn("does-not-exist"))
    }

    // -----------------------------------------------------------------
    // Cards & checklists
    // -----------------------------------------------------------------

    @Test
    fun `addCard appends to backlog with normalized tags and timestamps`() {
        val rig = TestRig()
        rig.clock.now = 25_000L
        val e = rig.engine
        val card = e.addCard(
            title = "  Design tokens  ",
            body = "Define palette",
            priority = KanbanPriority.HIGH,
            assignee = " Maya ",
            tags = listOf("Design", "#UI", "design"),
            dueAtMs = 40_000L,
        )!!
        assertEquals("card-1", card.id)
        assertEquals("Design tokens", card.title)
        assertEquals("Define palette", card.body)
        assertEquals(KanbanPriority.HIGH, card.priority)
        assertEquals("Maya", card.assignee)
        assertEquals(listOf("design", "ui"), card.tags)
        assertEquals(25_000L, card.createdAtMs)
        assertEquals(25_000L, card.enteredColumnAtMs)
        assertEquals(25_000L, card.lastMovedAtMs)
        assertNull(card.startedAtMs)
        assertNull(card.completedAtMs)
        assertFalse(card.onWall)
        assertEquals(40_000L, card.dueAtMs)
        val backlog = e.state.value.columnById("backlog")!!
        assertEquals(listOf("card-1"), backlog.cardIds)
        assertEquals(1, e.state.value.undoDepth)
    }

    @Test
    fun `addCard into in progress starts cycle timer immediately`() {
        val rig = TestRig()
        val card = rig.engine.addCard("Start now", columnId = "in-progress")!!
        assertEquals(10_000L, card.startedAtMs)
        assertNull(card.completedAtMs)
        assertEquals(listOf(card.id), rig.engine.state.value.columnById("in-progress")!!.cardIds)
    }

    @Test
    fun `addCard into done marks completed immediately`() {
        val e = SpatialKanbanEngine(clock = { 777L })
        val card = e.addCard("Already shipped", columnId = "done")!!
        assertEquals(777L, card.completedAtMs)
        assertNull(card.startedAtMs)
        assertTrue(card.isCompleted)
    }

    @Test
    fun `addCard rejects blank title and unknown column`() {
        val e = SpatialKanbanEngine()
        assertNull(e.addCard("   "))
        assertNull(e.addCard("Valid", columnId = "ghost-lane"))
        assertTrue(e.state.value.cards.isEmpty())
        assertFalse(e.state.value.canUndo)
    }

    @Test
    fun `addCard explicit id is honored and duplicates fall back to generator`() {
        val rig = TestRig()
        val e = rig.engine
        val first = e.addCard("First", cardId = "explicit-1")!!
        val second = e.addCard("Second", cardId = "explicit-1")!!
        assertEquals("explicit-1", first.id)
        assertNotEquals("explicit-1", second.id)
        assertEquals(2, e.state.value.cards.size)
    }

    @Test
    fun `addCard filters blank checklist items`() {
        val e = SpatialKanbanEngine()
        val card = e.addCard(
            title = "Checklist card",
            checklist = listOf(
                ChecklistItem(text = "  Draft  "),
                ChecklistItem(text = "   "),
                ChecklistItem(text = "Review", done = true),
            ),
        )!!
        assertEquals(listOf("Draft", "Review"), card.checklist.map { it.text })
        assertFalse(card.checklist[0].done)
        assertTrue(card.checklist[1].done)
    }

    @Test
    fun `updateCard edits fields while preserving placement and timestamps`() {
        val rig = TestRig()
        val e = rig.engine
        val added = e.addCard("Old title", body = "Old body")!!
        rig.clock.now = 15_000L
        val edited = added.copy(
            title = "  New title ",
            body = "New body",
            priority = KanbanPriority.URGENT,
            assignee = "  Leo ",
            tags = listOf("#Ops", "ops", "P1"),
            colorTag = "  ",
        )
        assertTrue(e.updateCard(edited))
        val stored = e.state.value.cardById(added.id)!!
        assertEquals("New title", stored.title)
        assertEquals("New body", stored.body)
        assertEquals(KanbanPriority.URGENT, stored.priority)
        assertEquals("Leo", stored.assignee)
        assertEquals(listOf("ops", "p1"), stored.tags)
        assertEquals(SpatialKanbanEngine.DEFAULT_CARD_COLOR, stored.colorTag)
        assertEquals(10_000L, stored.createdAtMs)
        assertEquals(listOf(added.id), e.state.value.columnById("backlog")!!.cardIds)
    }

    @Test
    fun `updateCard rejects unknown card and blank title`() {
        val e = SpatialKanbanEngine()
        val card = e.addCard("Real")!!
        assertFalse(e.updateCard(card.copy(id = "missing")))
        assertFalse(e.updateCard(card.copy(title = "  ")))
        assertEquals("Real", e.state.value.cardById(card.id)!!.title)
    }

    @Test
    fun `deleteCard detaches card from column and undo restores it`() {
        val e = SpatialKanbanEngine()
        val card = e.addCard("Temporary")!!
        assertTrue(e.deleteCard(card.id))
        assertTrue(e.state.value.cards.isEmpty())
        assertTrue(e.state.value.columnById("backlog")!!.cardIds.isEmpty())

        assertTrue(e.undo())
        assertEquals(1, e.state.value.cards.size)
        assertEquals(listOf(card.id), e.state.value.columnById("backlog")!!.cardIds)
        assertFalse(e.deleteCard("missing"))
    }

    @Test
    fun `checklist items can be added toggled and removed`() {
        val e = SpatialKanbanEngine()
        val card = e.addCard("Tasks")!!
        assertTrue(e.addChecklistItem(card.id, "First"))
        assertTrue(e.addChecklistItem(card.id, " Second "))
        assertFalse(e.addChecklistItem(card.id, "   "))
        assertFalse(e.addChecklistItem("missing", "Nope"))
        assertEquals(listOf("First", "Second"), e.state.value.cardById(card.id)!!.checklist.map { it.text })
        assertNotEquals(
            e.state.value.cardById(card.id)!!.checklist[0].id,
            e.state.value.cardById(card.id)!!.checklist[1].id,
        )

        assertTrue(e.toggleChecklistItem(card.id, 0))
        assertTrue(e.state.value.cardById(card.id)!!.checklist[0].done)
        assertFalse(e.state.value.cardById(card.id)!!.checklist[1].done)
        assertFalse(e.toggleChecklistItem(card.id, 9))
        assertTrue(e.toggleChecklistItem(card.id, 0))
        assertFalse(e.state.value.cardById(card.id)!!.checklist[0].done)

        assertTrue(e.removeChecklistItem(card.id, 1))
        assertEquals(listOf("First"), e.state.value.cardById(card.id)!!.checklist.map { it.text })
        assertFalse(e.removeChecklistItem(card.id, 5))
    }

    // -----------------------------------------------------------------
    // Movement & WIP limits
    // -----------------------------------------------------------------

    @Test
    fun `moveCard between columns updates both lanes and result metadata`() {
        val rig = TestRig()
        val e = rig.engine
        val card = e.addCard("Move me")!!
        rig.clock.now = 12_000L
        val result = e.moveCard(card.id, "in-progress", 0)
        assertTrue(result.moved)
        assertFalse(result.wipExceeded)
        assertNull(result.warning)
        assertNull(result.error)
        assertEquals("backlog", result.fromColumnId)
        assertEquals("in-progress", result.toColumnId)
        assertEquals(card.id, result.card!!.id)
        assertTrue(e.state.value.columnById("backlog")!!.cardIds.isEmpty())
        assertEquals(listOf(card.id), e.state.value.columnById("in-progress")!!.cardIds)
        assertEquals(12_000L, e.state.value.cardById(card.id)!!.enteredColumnAtMs)
    }

    @Test
    fun `moveCard respects target index ordering`() {
        val e = SpatialKanbanEngine()
        val c1 = e.addCard("One")!!
        val c2 = e.addCard("Two")!!
        val c3 = e.addCard("Three")!!

        assertTrue(e.moveCard(c3.id, "review").moved)
        assertTrue(e.moveCard(c1.id, "review", 0).moved)
        assertTrue(e.moveCard(c2.id, "review", 1).moved)
        assertEquals(listOf(c1.id, c2.id, c3.id), e.state.value.columnById("review")!!.cardIds)
        assertTrue(e.state.value.columnById("backlog")!!.cardIds.isEmpty())
    }

    @Test
    fun `moveCard coerces out of bounds indexes`() {
        val e = SpatialKanbanEngine()
        val c1 = e.addCard("One")!!
        val c2 = e.addCard("Two")!!
        val c3 = e.addCard("Three")!!

        assertTrue(e.moveCard(c1.id, "review", -5).moved)
        assertTrue(e.moveCard(c3.id, "review", 99).moved)
        assertTrue(e.moveCard(c2.id, "review", 50).moved)
        assertEquals(listOf(c1.id, c3.id, c2.id), e.state.value.columnById("review")!!.cardIds)
    }

    @Test
    fun `moveCard reorders within same column without changing entry timestamp`() {
        val rig = TestRig()
        val e = rig.engine
        val c1 = e.addCard("One")!!
        val c2 = e.addCard("Two")!!
        val c3 = e.addCard("Three")!!
        rig.clock.now = 11_000L
        assertTrue(e.moveCard(c1.id, "in-progress").moved)
        rig.clock.now = 20_000L
        val result = e.moveCard(c1.id, "in-progress", 0)
        assertTrue(result.moved)
        assertEquals("in-progress", result.fromColumnId)
        assertEquals("in-progress", result.toColumnId)
        assertEquals(11_000L, e.state.value.cardById(c1.id)!!.enteredColumnAtMs)
        assertEquals(20_000L, e.state.value.cardById(c1.id)!!.lastMovedAtMs)
        assertEquals(listOf(c1.id), e.state.value.columnById("in-progress")!!.cardIds)

        assertTrue(e.moveCard(c3.id, "backlog", 0).moved)
        assertEquals(listOf(c3.id, c2.id), e.state.value.columnById("backlog")!!.cardIds)
    }

    @Test
    fun `moveCard blocks when in progress WIP limit is reached`() {
        val e = SpatialKanbanEngine()
        val backlogCards = (1..4).map { e.addCard("Task $it")!! }
        backlogCards.take(3).forEach { assertTrue(e.moveCard(it.id, "in-progress").moved) }
        val inProgress = e.state.value.columnById("in-progress")!!
        assertTrue(inProgress.isAtWipLimit)
        assertEquals(0, inProgress.wipRemaining)

        val depthBefore = e.state.value.undoDepth
        val result = e.moveCard(backlogCards[3].id, "in-progress")
        assertFalse(result.moved)
        assertTrue(result.blocked)
        assertTrue(result.wipExceeded)
        assertNotNull(result.warning)
        assertNotNull(result.error)
        assertTrue(result.warning!!.contains("WIP limit"))
        assertEquals("in-progress", result.toColumnId)
        assertEquals("backlog", result.fromColumnId)
        assertEquals(3, e.state.value.columnById("in-progress")!!.cardIds.size)
        assertEquals(listOf(backlogCards[3].id), e.state.value.columnById("backlog")!!.cardIds)
        assertEquals(result.warning, e.state.value.lastWarning)
        assertEquals(depthBefore, e.state.value.undoDepth)
    }

    @Test
    fun `moveCard warns but allows overflow when blocking is disabled`() {
        val rig = TestRig(blockWip = false)
        val e = rig.engine
        val cards = (1..4).map { e.addCard("Task $it")!! }
        cards.take(3).forEach { assertTrue(e.moveCard(it.id, "in-progress").moved) }
        assertTrue(e.state.value.cardById(cards[3].id)!!.onWall.not())

        val result = e.moveCard(cards[3].id, "in-progress")
        assertTrue(result.moved)
        assertTrue(result.wipExceeded)
        assertNotNull(result.warning)
        assertNull(result.error)
        assertEquals(4, e.state.value.columnById("in-progress")!!.cardIds.size)
        assertEquals(result.warning, e.state.value.lastWarning)
    }

    @Test
    fun `reordering inside a full column is not treated as new WIP`() {
        val e = SpatialKanbanEngine()
        val column = e.addColumn("Doing", wipLimit = 2)!!
        val c1 = e.addCard("One", columnId = column.id)!!
        val c2 = e.addCard("Two", columnId = column.id)!!
        val result = e.moveCard(c1.id, column.id, 1)
        assertTrue(result.moved)
        assertFalse(result.wipExceeded)
        assertNull(result.warning)
        assertEquals(listOf(c2.id, c1.id), e.state.value.columnById(column.id)!!.cardIds)
    }

    @Test
    fun `columns without WIP limit accept unlimited cards`() {
        val e = SpatialKanbanEngine()
        val cards = (1..8).map { e.addCard("Done $it", columnId = "done")!! }
        assertEquals(8, e.state.value.columnById("done")!!.cardIds.size)
        assertEquals(cards.map { it.id }, e.state.value.columnById("done")!!.cardIds)
        assertTrue(e.state.value.columnById("done")!!.isWipUnlimited)
    }

    @Test
    fun `moveCard reports errors for missing card or column`() {
        val e = SpatialKanbanEngine()
        val card = e.addCard("Valid")!!
        val missingCard = e.moveCard("nope", "in-progress")
        assertFalse(missingCard.moved)
        assertNotNull(missingCard.error)
        assertFalse(missingCard.wipExceeded)

        val missingColumn = e.moveCard(card.id, "ghost")
        assertFalse(missingColumn.moved)
        assertNotNull(missingColumn.error)
        assertEquals(listOf(card.id), e.state.value.columnById("backlog")!!.cardIds)
    }

    @Test
    fun `moveCard records start completion cycle and lead timestamps`() {
        val rig = TestRig()
        val e = rig.engine
        rig.clock.now = 1_000L
        val card = e.addCard("Flow")!!
        rig.clock.now = 2_000L
        assertTrue(e.moveCard(card.id, "in-progress").moved)
        val started = e.state.value.cardById(card.id)!!
        assertEquals(2_000L, started.startedAtMs)
        assertEquals(2_000L, started.enteredColumnAtMs)
        assertNull(started.completedAtMs)

        rig.clock.now = 5_000L
        assertTrue(e.moveCard(card.id, "done").moved)
        val done = e.state.value.cardById(card.id)!!
        assertEquals(5_000L, done.completedAtMs)
        assertEquals(2_000L, done.startedAtMs)
        assertEquals(5_000L, done.enteredColumnAtMs)
        assertEquals(3_000L, e.cycleTimeMs(card.id))
        assertEquals(4_000L, e.leadTimeMs(card.id))
        assertFalse(e.isOverdue(done, 50_000L))
    }

    @Test
    fun `moveCard out of done clears completion timestamp`() {
        val rig = TestRig()
        val e = rig.engine
        val card = e.addCard("Reopened")!!
        rig.clock.now = 12_000L
        e.moveCard(card.id, "in-progress")
        rig.clock.now = 13_000L
        e.moveCard(card.id, "done")
        assertNotNull(e.state.value.cardById(card.id)!!.completedAtMs)

        rig.clock.now = 14_000L
        val reopened = e.moveCard(card.id, "review")
        assertTrue(reopened.moved)
        val stored = e.state.value.cardById(card.id)!!
        assertNull(stored.completedAtMs)
        assertFalse(stored.isCompleted)
        assertEquals(12_000L, stored.startedAtMs)
    }

    @Test
    fun `moving directly from backlog to done falls back to created time for cycle`() {
        val rig = TestRig()
        val e = rig.engine
        rig.clock.now = 3_000L
        val card = e.addCard("Quick win")!!
        rig.clock.now = 8_000L
        e.moveCard(card.id, "done")
        val stored = e.state.value.cardById(card.id)!!
        assertNull(stored.startedAtMs)
        assertEquals(8_000L, stored.completedAtMs)
        assertEquals(5_000L, e.cycleTimeMs(card.id))
        assertEquals(5_000L, e.leadTimeMs(card.id))
    }

    @Test
    fun `cycle and lead time return null for missing card and project to now when open`() {
        val rig = TestRig()
        val e = rig.engine
        assertNull(e.cycleTimeMs("missing"))
        assertNull(e.leadTimeMs("missing"))
        rig.clock.now = 1_000L
        val card = e.addCard("Open")!!
        rig.clock.now = 4_000L
        assertEquals(3_000L, e.cycleTimeMs(card.id))
        assertEquals(3_000L, e.leadTimeMs(card.id))
        assertTrue(e.cycleTimeMs(card.id, nowMs = 2_000L)!! >= 0L)
    }

    // -----------------------------------------------------------------
    // Overdue & filters
    // -----------------------------------------------------------------

    @Test
    fun `isOverdue tracks due time and completion`() {
        val rig = TestRig()
        val e = rig.engine
        rig.clock.now = 1_000L
        val overdueCard = e.addCard("Due soon", dueAtMs = 2_000L)!!
        val noDue = e.addCard("No due")!!
        assertFalse(e.isOverdue(overdueCard, 1_999L))
        assertFalse(e.isOverdue(overdueCard, 2_000L))
        assertTrue(e.isOverdue(overdueCard, 2_001L))
        assertFalse(e.isOverdue(noDue, 99_000L))

        e.moveCard(overdueCard.id, "in-progress")
        e.moveCard(overdueCard.id, "done")
        assertFalse(e.isOverdue(e.state.value.cardById(overdueCard.id)!!, 99_000L))
        val wallOverdue = e.addCard("Wall overdue", dueAtMs = 500L, onWall = true)!!
        assertTrue(e.isOverdue(wallOverdue, 1_000L))
    }

    @Test
    fun `filterCards matches title body checklist and assignee text`() {
        val rig = TestRig()
        val e = rig.engine
        e.addCard("Aura dashboard", body = "Holographic widgets", assignee = "Maya", checklist = listOf(ChecklistItem("Wireframe")))
        e.addCard("Render pipeline", body = "Shader tuning", assignee = "Leo")
        e.addCard("Unrelated", body = "Nothing here")

        assertEquals(listOf("Aura dashboard"), e.filterCards(query = "AURA").map { it.title })
        assertEquals(listOf("Aura dashboard"), e.filterCards(query = "holographic").map { it.title })
        assertEquals(listOf("Aura dashboard"), e.filterCards(query = "wireframe").map { it.title })
        assertEquals(listOf("Render pipeline"), e.filterCards(query = "leo").map { it.title })
        assertTrue(e.filterCards(query = "zzz-no-match").isEmpty())
    }

    @Test
    fun `filterCards by tags requires all requested tags`() {
        val e = SpatialKanbanEngine()
        e.addCard("Both", tags = listOf("Design", "UI"))
        e.addCard("Only design", tags = listOf("design"))
        e.addCard("Other", tags = listOf("ops"))

        assertEquals(listOf("Both", "Only design"), e.filterCards(tags = setOf("DESIGN")).map { it.title })
        assertEquals(listOf("Both"), e.filterCards(tags = setOf("#design", "ui")).map { it.title })
        assertTrue(e.filterCards(tags = setOf("design", "missing")).isEmpty())
        assertEquals(
            listOf("Both", "Only design", "Other"),
            e.filterCards(tags = emptySet()).map { it.title },
        )
    }

    @Test
    fun `filterCards filters by priority and assignee case insensitively`() {
        val e = SpatialKanbanEngine()
        e.addCard("Low work", priority = KanbanPriority.LOW, assignee = "Maya")
        e.addCard("Urgent work", priority = KanbanPriority.URGENT, assignee = "Leo")
        e.addCard("Unassigned", priority = KanbanPriority.URGENT)

        assertEquals(listOf("Urgent work"), e.filterCards(priority = KanbanPriority.URGENT, assignee = "leo").map { it.title })
        assertEquals(listOf("Urgent work", "Unassigned"), e.filterCards(priority = KanbanPriority.URGENT).map { it.title })
        assertEquals(listOf("Low work"), e.filterCards(assignee = "maya").map { it.title })
        assertEquals(
            listOf("Low work", "Urgent work", "Unassigned"),
            e.filterCards(assignee = "   ").map { it.title },
        )
    }

    @Test
    fun `filterCards overdueOnly ignores completed cards`() {
        val rig = TestRig()
        val e = rig.engine
        rig.clock.now = 1_000L
        e.addCard("Late open", dueAtMs = 2_000L)
        val finished = e.addCard("Late but done", dueAtMs = 2_000L)!!
        e.moveCard(finished.id, "done")
        e.addCard("Late wall", dueAtMs = 2_000L, onWall = true)
        rig.clock.now = 5_000L

        assertEquals(listOf("Late open", "Late wall"), e.filterCards(overdueOnly = true).map { it.title })
        assertEquals(listOf("Late open"), e.filterCards(overdueOnly = true, query = "open").map { it.title })
    }

    @Test
    fun `filterCards combines tag priority assignee and query`() {
        val e = SpatialKanbanEngine()
        e.addCard("Aura spec", priority = KanbanPriority.HIGH, assignee = "Maya", tags = listOf("spec", "xr"))
        e.addCard("Aura bug", priority = KanbanPriority.HIGH, assignee = "Maya", tags = listOf("bug", "xr"))
        e.addCard("Aura spec low", priority = KanbanPriority.LOW, assignee = "Maya", tags = listOf("spec", "xr"))

        val result = e.filterCards(
            query = "aura",
            tags = setOf("spec", "xr"),
            priority = KanbanPriority.HIGH,
            assignee = "maya",
        )
        assertEquals(listOf("Aura spec"), result.map { it.title })
    }

    // -----------------------------------------------------------------
    // 6DoF wall & clustering
    // -----------------------------------------------------------------

    @Test
    fun `peelCardToWall detaches from lane and pins anchor in meters`() {
        val rig = TestRig()
        val e = rig.engine
        val card = e.addCard("Wall idea", columnId = "in-progress")!!
        rig.clock.now = 15_000L
        assertTrue(e.peelCardToWall(card.id, 1.0f, 1.5f, -0.5f))
        val walled = e.state.value.cardById(card.id)!!
        assertTrue(walled.onWall)
        assertTrue(walled.isPinnedToWall)
        assertEquals(1.0f, walled.wallAnchorX, 0.0001f)
        assertEquals(1.5f, walled.wallAnchorY, 0.0001f)
        assertEquals(-0.5f, walled.wallAnchorZ, 0.0001f)
        assertEquals("in-progress", walled.peeledFromColumnId)
        assertEquals(15_000L, walled.lastMovedAtMs)
        assertTrue(e.state.value.columnById("in-progress")!!.cardIds.isEmpty())
        assertEquals(listOf(card.id), e.state.value.wallCards.map { it.id })
        assertFalse(e.peelCardToWall("missing", 0f, 0f, 0f))
    }

    @Test
    fun `addCard can land directly on wall without entering a column`() {
        val rig = TestRig()
        val e = rig.engine
        val card = e.addCard("Brainstorm", onWall = true, wallAnchorX = 0.3f, wallAnchorY = 1.2f, wallAnchorZ = -0.4f)!!
        assertTrue(card.onWall)
        assertEquals("backlog", card.peeledFromColumnId)
        assertTrue(e.state.value.columnById("backlog")!!.cardIds.isEmpty())
        assertEquals(1, e.state.value.wallCards.size)
    }

    @Test
    fun `moveCardOnWall updates anchor only for wall cards`() {
        val rig = TestRig()
        val e = rig.engine
        val walled = addWallCard(e, "Wall", 0f, 0f, 0f)
        val boardCard = e.addCard("Board")!!

        rig.clock.now = 13_000L
        assertTrue(e.moveCardOnWall(walled.id, 2.5f, 0.25f, -1.5f))
        val moved = e.state.value.cardById(walled.id)!!
        assertEquals(2.5f, moved.wallAnchorX, 0.0001f)
        assertEquals(0.25f, moved.wallAnchorY, 0.0001f)
        assertEquals(-1.5f, moved.wallAnchorZ, 0.0001f)
        assertEquals(13_000L, moved.lastMovedAtMs)
        assertNull(e.state.value.columnIdOf(walled.id))

        assertFalse(e.moveCardOnWall(boardCard.id, 1f, 1f, 1f))
        assertFalse(e.moveCardOnWall("missing", 1f, 1f, 1f))
    }

    @Test
    fun `returnCardToBoard restores original column and clears wall flag`() {
        val rig = TestRig()
        val e = rig.engine
        val card = e.addCard("Return me", columnId = "review")!!
        e.peelCardToWall(card.id, 0.4f, 0.2f, 0.1f)
        assertTrue(e.state.value.columnById("review")!!.cardIds.isEmpty())

        val result = e.returnCardToBoard(card.id)
        assertTrue(result.moved)
        assertEquals("review", result.toColumnId)
        assertNull(result.fromColumnId)
        val restored = e.state.value.cardById(card.id)!!
        assertFalse(restored.onWall)
        assertNull(restored.peeledFromColumnId)
        assertEquals(0.4f, restored.wallAnchorX, 0.0001f)
        assertEquals(listOf(card.id), e.state.value.columnById("review")!!.cardIds)
        assertTrue(e.state.value.wallCards.isEmpty())
    }

    @Test
    fun `returnCardToBoard enforces WIP limit and respects disabled blocking`() {
        val blockedRig = TestRig()
        val blockedEngine = blockedRig.engine
        val peeled = blockedEngine.addCard("Peeled", columnId = "in-progress")!!
        blockedEngine.peelCardToWall(peeled.id, 1f, 0f, 0f)
        val fillers = (1..3).map { blockedEngine.addCard("Filler $it")!! }
        fillers.forEach { assertTrue(blockedEngine.moveCard(it.id, "in-progress").moved) }
        val blockedResult = blockedEngine.returnCardToBoard(peeled.id)
        assertFalse(blockedResult.moved)
        assertTrue(blockedResult.wipExceeded)
        assertTrue(blockedEngine.state.value.cardById(peeled.id)!!.onWall)

        val warnRig = TestRig(blockWip = false)
        val warnEngine = warnRig.engine
        val warnCard = warnEngine.addCard("Overflow", columnId = "in-progress")!!
        warnEngine.peelCardToWall(warnCard.id, 1f, 0f, 0f)
        (1..3).forEach { val c = warnEngine.addCard("Fill $it")!!; warnEngine.moveCard(c.id, "in-progress") }
        val warnResult = warnEngine.returnCardToBoard(warnCard.id)
        assertTrue(warnResult.moved)
        assertTrue(warnResult.wipExceeded)
        assertFalse(warnEngine.state.value.cardById(warnCard.id)!!.onWall)
    }

    @Test
    fun `returnCardToBoard rejects board cards and missing cards`() {
        val e = SpatialKanbanEngine()
        val boardCard = e.addCard("On board")!!
        val result = e.returnCardToBoard(boardCard.id)
        assertFalse(result.moved)
        assertNotNull(result.error)
        assertNotNull(e.returnCardToBoard("missing").error)
    }

    @Test
    fun `clusterNearbyStickies groups cards within radius transitively`() {
        val e = SpatialKanbanEngine()
        val a = addWallCard(e, "A", 0f, 0f, 0f, tags = listOf("brainstorm"))
        val b = addWallCard(e, "B", 0.2f, 0f, 0f, tags = listOf("brainstorm"))
        val c = addWallCard(e, "C", 0f, 0.3f, 0.1f, tags = listOf("brainstorm"))
        val d = addWallCard(e, "D", 2f, 0f, 0f, tags = listOf("launch"))
        val f = addWallCard(e, "F", 2.1f, 0f, 0f, tags = listOf("launch"))

        val clusters = e.clusterNearbyStickies()
        assertEquals(2, clusters.size)
        assertEquals(listOf(3, 2), clusters.map { it.size })
        assertEquals(setOf(a.id, b.id, c.id), clusters[0].cardIds.toSet())
        assertEquals(setOf(d.id, f.id), clusters[1].cardIds.toSet())
        assertEquals("cluster-1", clusters[0].id)
        assertEquals("cluster-2", clusters[1].id)
        assertEquals("#brainstorm", clusters[0].label)
        assertEquals("#launch", clusters[1].label)
        assertEquals(0.2f / 3f, clusters[0].centroidX, 0.0005f)
        assertEquals(0.1f, clusters[0].centroidY, 0.0005f)
        assertEquals(0.1f / 3f, clusters[0].centroidZ, 0.0005f)
        assertEquals(2.05f, clusters[1].centroidX, 0.0005f)
        assertEquals(clusters, e.state.value.lastClusters)
        assertEquals(SpatialKanbanEngine.DEFAULT_CARD_COLOR, clusters[0].colorTag)
    }

    @Test
    fun `clusterNearbyStickies respects radius boundary`() {
        val e = SpatialKanbanEngine()
        val a = addWallCard(e, "A", 0f, 0f, 0f)
        val b = addWallCard(e, "B", 0.44f, 0f, 0f)
        val grouped = e.clusterNearbyStickies(radiusMeters = 0.45f)
        assertEquals(1, grouped.size)
        assertEquals(setOf(a.id, b.id), grouped[0].cardIds.toSet())

        val split = e.clusterNearbyStickies(radiusMeters = 0.40f)
        assertEquals(2, split.size)
        assertEquals(listOf(1, 1), split.map { it.size })
    }

    @Test
    fun `clusterNearbyStickies ignores board cards and handles empty wall`() {
        val e = SpatialKanbanEngine()
        e.addCard("Board card")
        assertTrue(e.clusterNearbyStickies().isEmpty())
        assertTrue(e.state.value.lastClusters.isEmpty())

        val wall = addWallCard(e, "Wall", 0f, 0f, 0f)
        val clusters = e.clusterNearbyStickies()
        assertEquals(1, clusters.size)
        assertEquals(listOf(wall.id), clusters[0].cardIds)
        assertEquals("Cluster 1", clusters[0].label)
    }

    @Test
    fun `clusterNearbyStickies treats non-positive radius as empty`() {
        val e = SpatialKanbanEngine()
        addWallCard(e, "A", 0f, 0f, 0f)
        addWallCard(e, "B", 0.1f, 0f, 0f)
        assertTrue(e.clusterNearbyStickies(radiusMeters = 0f).isEmpty())
        assertTrue(e.clusterNearbyStickies(radiusMeters = -1f).isEmpty())
        assertTrue(e.state.value.lastClusters.isEmpty())
    }

    @Test
    fun `clustering is cleared when wall layout changes`() {
        val e = SpatialKanbanEngine()
        val a = addWallCard(e, "A", 0f, 0f, 0f)
        val b = addWallCard(e, "B", 0.1f, 0f, 0f)
        assertEquals(1, e.clusterNearbyStickies().size)
        assertTrue(e.moveCardOnWall(b.id, 3f, 0f, 0f))
        assertTrue(e.state.value.lastClusters.isEmpty())
        assertEquals(2, e.clusterNearbyStickies().size)
        assertNotNull(a.id)
    }

    @Test
    fun `kMeansCluster splits two well separated groups deterministically`() {
        val e = SpatialKanbanEngine()
        val a1 = addWallCard(e, "A1", 0f, 0f, 0f)
        val a2 = addWallCard(e, "A2", 0.2f, 0f, 0f)
        val a3 = addWallCard(e, "A3", 0.1f, 0f, 0f)
        val b1 = addWallCard(e, "B1", 5f, 0f, 0f)
        val b2 = addWallCard(e, "B2", 5.2f, 0f, 0f)
        val b3 = addWallCard(e, "B3", 5.1f, 0f, 0f)

        val first = e.kMeansCluster(k = 2)
        val second = e.kMeansCluster(k = 2)
        assertEquals(first, second)
        assertEquals(2, first.size)
        assertEquals(listOf(3, 3), first.map { it.size })
        assertEquals(setOf(a1.id, a2.id, a3.id), first[0].cardIds.toSet())
        assertEquals(setOf(b1.id, b2.id, b3.id), first[1].cardIds.toSet())
        assertEquals(0.1f, first[0].centroidX, 0.0005f)
        assertEquals(5.1f, first[1].centroidX, 0.0005f)
        assertEquals("cluster-1", first[0].id)
        assertEquals("Cluster 1", first[0].label)
        assertEquals("Cluster 2", first[1].label)
        assertEquals(first, e.state.value.lastClusters)
    }

    @Test
    fun `kMeansCluster clamps k and handles empty wall or non-positive k`() {
        val e = SpatialKanbanEngine()
        assertTrue(e.kMeansCluster(k = 3).isEmpty())
        val cards = (1..3).map { addWallCard(e, "P$it", it.toFloat(), 0f, 0f) }
        val clusters = e.kMeansCluster(k = 10)
        assertEquals(cards.size, clusters.size)
        assertTrue(clusters.all { it.size == 1 })
        assertTrue(e.kMeansCluster(k = 0).isEmpty())
        assertTrue(e.kMeansCluster(k = -2).isEmpty())
        assertEquals(3, e.state.value.cards.size)
    }

    @Test
    fun `kMeansCluster only uses wall cards`() {
        val e = SpatialKanbanEngine()
        e.addCard("Board")
        val wall1 = addWallCard(e, "Wall 1", 0f, 0f, 0f)
        val wall2 = addWallCard(e, "Wall 2", 4f, 0f, 0f)
        val clusters = e.kMeansCluster(k = 2)
        assertEquals(setOf(wall1.id, wall2.id), clusters.flatMap { it.cardIds }.toSet())
        assertEquals(2, clusters.size)
    }

    @Test
    fun `distanceMeters helper computes euclidean distance`() {
        assertEquals(0.5f, SpatialKanbanEngine.distanceMeters(0f, 0f, 0f, 0.3f, 0.4f, 0f), 0.0001f)
        assertEquals(0f, SpatialKanbanEngine.distanceMeters(1f, 2f, 3f, 1f, 2f, 3f), 0.0001f)
        assertEquals(SpatialKanbanEngine.DEFAULT_CLUSTER_RADIUS, 0.45f, 0.0001f)
    }

    // -----------------------------------------------------------------
    // Undo / redo
    // -----------------------------------------------------------------

    @Test
    fun `undo and redo restore card creation`() {
        val e = SpatialKanbanEngine()
        val card = e.addCard("Undo me")!!
        assertEquals(1, e.state.value.undoDepth)
        assertTrue(e.state.value.canUndo)
        assertFalse(e.state.value.canRedo)

        assertTrue(e.undo())
        assertTrue(e.state.value.cards.isEmpty())
        assertTrue(e.state.value.columnById("backlog")!!.cardIds.isEmpty())
        assertEquals(0, e.state.value.undoDepth)
        assertEquals(1, e.state.value.redoDepth)
        assertFalse(e.state.value.canUndo)
        assertTrue(e.state.value.canRedo)

        assertTrue(e.redo())
        assertEquals(listOf(card.id), e.state.value.cards.map { it.id })
        assertEquals(listOf(card.id), e.state.value.columnById("backlog")!!.cardIds)
        assertTrue(e.state.value.canUndo)
        assertFalse(e.state.value.canRedo)
    }

    @Test
    fun `undo and redo restore card move positions and timestamps`() {
        val rig = TestRig()
        val e = rig.engine
        rig.clock.now = 1_000L
        val card = e.addCard("Movable")!!
        rig.clock.now = 2_000L
        e.moveCard(card.id, "done")

        assertTrue(e.undo())
        val undone = e.state.value.cardById(card.id)!!
        assertEquals(listOf(card.id), e.state.value.columnById("backlog")!!.cardIds)
        assertTrue(e.state.value.columnById("done")!!.cardIds.isEmpty())
        assertNull(undone.completedAtMs)
        assertEquals(1_000L, undone.enteredColumnAtMs)

        assertTrue(e.redo())
        val redone = e.state.value.cardById(card.id)!!
        assertEquals(listOf(card.id), e.state.value.columnById("done")!!.cardIds)
        assertEquals(2_000L, redone.completedAtMs)
        assertEquals(2_000L, redone.enteredColumnAtMs)
    }

    @Test
    fun `undo on empty history and redo on empty history return false`() {
        val e = SpatialKanbanEngine()
        assertFalse(e.undo())
        assertFalse(e.redo())
        e.addCard("One")
        assertFalse(e.redo())
        assertTrue(e.undo())
        assertFalse(e.undo())
    }

    @Test
    fun `new mutation clears redo stack`() {
        val e = SpatialKanbanEngine()
        e.addCard("First")
        e.addCard("Second")
        assertTrue(e.undo())
        assertTrue(e.state.value.canRedo)
        assertEquals(1, e.state.value.redoDepth)

        val third = e.addCard("Third")!!
        assertFalse(e.state.value.canRedo)
        assertEquals(0, e.state.value.redoDepth)
        assertFalse(e.redo())
        assertEquals(listOf("First", third.title), e.state.value.cards.map { it.title })
    }

    @Test
    fun `undo history is capped at thirty steps`() {
        val e = SpatialKanbanEngine()
        repeat(35) { index -> e.addCard("Card ${index + 1}") }
        assertEquals(35, e.state.value.cards.size)
        assertEquals(SpatialKanbanEngine.MAX_HISTORY, e.state.value.undoDepth)
        assertEquals(30, e.state.value.undoDepth)

        repeat(30) { assertTrue(e.undo()) }
        assertEquals(5, e.state.value.cards.size)
        assertEquals(30, e.state.value.redoDepth)
        assertFalse(e.undo())

        repeat(30) { assertTrue(e.redo()) }
        assertEquals(35, e.state.value.cards.size)
        assertFalse(e.redo())
    }

    @Test
    fun `blocked WIP move does not add an undo entry`() {
        val e = SpatialKanbanEngine()
        val cards = (1..4).map { e.addCard("Task $it")!! }
        cards.take(3).forEach { e.moveCard(it.id, "in-progress") }
        val depth = e.state.value.undoDepth
        assertFalse(e.moveCard(cards[3].id, "in-progress").moved)
        assertEquals(depth, e.state.value.undoDepth)
    }

    // -----------------------------------------------------------------
    // JSON persistence
    // -----------------------------------------------------------------

    @Test
    fun `exportJson and importJson round trip full board with wall and clusters`() {
        val rig = TestRig()
        val e = rig.engine
        rig.clock.now = 1_000L
        e.addCard(
            title = "Alpha",
            body = "Body",
            priority = KanbanPriority.HIGH,
            assignee = "Maya",
            tags = listOf("Spec"),
            dueAtMs = 5_000L,
            checklist = listOf(ChecklistItem("One", done = true, id = "k1")),
        )
        addWallCard(e, "Beta", 1f, 2f, -0.5f, tags = listOf("idea"))
        e.addColumn("Custom", wipLimit = 2, accentHex = "#123456")
        val clusters = e.clusterNearbyStickies()
        assertEquals(1, clusters.size)

        val raw = e.exportJson()
        assertTrue(raw.contains("\"columns\""))
        assertTrue(raw.contains("\"cards\""))
        assertTrue(raw.contains("Alpha"))

        val restored = SpatialKanbanEngine(initialJson = raw)
        assertEquals(e.state.value.columns, restored.state.value.columns)
        assertEquals(e.state.value.cards, restored.state.value.cards)
        assertEquals(e.state.value.lastClusters, restored.state.value.lastClusters)
        assertFalse(restored.state.value.canUndo)
        assertFalse(restored.state.value.canRedo)
    }

    @Test
    fun `importJson replaces state clears history and round trips via second engine`() {
        val rig = TestRig()
        val e = rig.engine
        rig.clock.now = 3_000L
        e.addCard("Imported card", dueAtMs = 9_000L)
        e.addColumn("Ops", wipLimit = 1)
        val raw = e.exportJson()

        val target = SpatialKanbanEngine()
        target.addCard("Old card")
        assertTrue(target.state.value.canUndo)
        assertTrue(target.importJson(raw))
        assertEquals(1, target.state.value.cards.size)
        assertEquals("Imported card", target.state.value.cards[0].title)
        assertEquals(5, target.state.value.columns.size)
        assertFalse(target.state.value.canUndo)
        assertFalse(target.state.value.canRedo)
        assertFalse(target.undo())
    }

    @Test
    fun `importJson rejects malformed blank and column-less payloads without changing state`() {
        val e = SpatialKanbanEngine()
        e.addCard("Keep me")
        val before = e.state.value

        assertFalse(e.importJson(""))
        assertFalse(e.importJson("   "))
        assertFalse(e.importJson("not-json"))
        assertFalse(e.importJson("{}"))

        val emptySnapshot = Json { encodeDefaults = true }
            .encodeToString(KanbanBoardSnapshot.serializer(), KanbanBoardSnapshot())
        assertFalse(e.importJson(emptySnapshot))

        assertEquals(before.columns, e.state.value.columns)
        assertEquals(before.cards, e.state.value.cards)
    }

    @Test
    fun `importJson sanitizes duplicates orphans and wall cards`() {
        val snapshot = KanbanBoardSnapshot(
            schemaVersion = 1,
            columns = listOf(
                KanbanColumn(id = "backlog", title = "Backlog", cardIds = listOf("c1", "c1", "ghost")),
            ),
            cards = listOf(
                SpatialStickyCard(id = "c1", title = " Orphan ", tags = listOf("#Spec")),
                SpatialStickyCard(id = "w1", title = "Wall", onWall = true, wallAnchorX = 1f),
                SpatialStickyCard(id = "c2", title = "Unplaced"),
            ),
        )
        val raw = Json { encodeDefaults = true }.encodeToString(KanbanBoardSnapshot.serializer(), snapshot)
        val e = SpatialKanbanEngine()
        assertTrue(e.importJson(raw))
        val backlog = e.state.value.columnById("backlog")!!
        assertEquals(listOf("c1", "c2"), backlog.cardIds)
        assertEquals(listOf("spec"), e.state.value.cardById("c1")!!.tags)
        assertEquals("Orphan", e.state.value.cardById("c1")!!.title)
        assertFalse("w1" in backlog.cardIds)
        assertEquals(3, e.state.value.cards.size)
    }

    // -----------------------------------------------------------------
    // Markdown export
    // -----------------------------------------------------------------

    @Test
    fun `exportMarkdownBoard renders columns wip labels cards checklists and wall`() {
        val rig = TestRig()
        val e = rig.engine
        rig.clock.now = 5_000L
        e.addCard(
            title = "Write spec",
            body = "Line one\n\nLine two",
            priority = KanbanPriority.HIGH,
            assignee = "Maya",
            tags = listOf("Spec"),
            checklist = listOf(
                ChecklistItem("draft", done = true),
                ChecklistItem("review"),
            ),
        )
        e.addCard("Ship it", columnId = "done")
        addWallCard(e, "Idea", 1f, 2f, 0.5f, tags = listOf("brainstorm"))

        val markdown = e.exportMarkdownBoard()
        assertTrue(markdown.startsWith("# Spatial Kanban Board\n"))
        assertTrue(markdown.contains("## Backlog (1/unlimited)"))
        assertTrue(markdown.contains("## In Progress (0/3)"))
        assertTrue(markdown.contains("## Review (0/5)"))
        assertTrue(markdown.contains("## Done (1/unlimited)"))
        assertTrue(markdown.contains("- [ ] **Write spec** · priority: HIGH · @Maya · #spec"))
        assertTrue(markdown.contains("  Line one\n"))
        assertTrue(markdown.contains("  Line two\n"))
        assertTrue(markdown.contains("  - [x] draft\n"))
        assertTrue(markdown.contains("  - [ ] review\n"))
        assertTrue(markdown.contains("- [x] **Ship it** · priority: MEDIUM"))
        assertTrue(markdown.contains("## Wall Stickies (1)"))
        assertTrue(markdown.contains("- [ ] **Idea** · (1.0, 2.0, 0.5)m · #brainstorm"))
        assertTrue(markdown.contains("_No cards_"))

        assertTrue(markdown.indexOf("## Backlog") < markdown.indexOf("## In Progress"))
        assertTrue(markdown.indexOf("## Done") < markdown.indexOf("## Wall Stickies"))
    }

    @Test
    fun `exportMarkdownBoard on empty board renders placeholders for all columns`() {
        val e = SpatialKanbanEngine()
        val markdown = e.exportMarkdownBoard()
        assertTrue(markdown.contains("## Backlog (0/unlimited)"))
        assertTrue(markdown.contains("## In Progress (0/3)"))
        assertTrue(markdown.contains("## Review (0/5)"))
        assertTrue(markdown.contains("## Done (0/unlimited)"))
        assertFalse(markdown.contains("Wall Stickies"))
        assertEquals(4, markdown.split("_No cards_").size - 1)
    }

    @Test
    fun `exportMarkdownBoard shows wip count against custom limit`() {
        val e = SpatialKanbanEngine()
        val doing = e.addColumn("Doing", wipLimit = 2)!!
        e.addCard("A", columnId = doing.id)
        e.addCard("B", columnId = doing.id)
        val markdown = e.exportMarkdownBoard()
        assertTrue(markdown.contains("## Doing (2/2)"))
        assertTrue(markdown.contains("- [ ] **A**"))
    }

    // -----------------------------------------------------------------
    // Metrics & state flow
    // -----------------------------------------------------------------

    @Test
    fun `boardMetrics aggregates wip completion overdue and flow averages`() {
        val rig = TestRig()
        val e = rig.engine
        rig.clock.now = 1_000L
        e.addCard("Backlog item")
        val flow = e.addCard("Work item", dueAtMs = 6_000L)!!
        rig.clock.now = 2_000L
        e.moveCard(flow.id, "in-progress")
        rig.clock.now = 5_000L
        e.moveCard(flow.id, "done")
        rig.clock.now = 5_000L
        e.addCard("Late overdue", dueAtMs = 6_000L)
        addWallCard(e, "Wall note", 0f, 0f, 0f)
        rig.clock.now = 7_000L

        val metrics = e.boardMetrics()
        assertEquals(4, metrics.totalCards)
        assertEquals(1, metrics.wallCards)
        assertEquals(1, metrics.completedCards)
        assertEquals(1, metrics.overdueCards)
        assertEquals(2, metrics.wipByColumn["backlog"])
        assertEquals(0, metrics.wipByColumn["in-progress"])
        assertEquals(0, metrics.wipByColumn["review"])
        assertEquals(1, metrics.wipByColumn["done"])
        assertEquals(3_000L, metrics.averageCycleTimeMs)
        assertEquals(4_000L, metrics.averageLeadTimeMs)
    }

    @Test
    fun `empty board metrics are all zero`() {
        val e = SpatialKanbanEngine()
        val metrics = e.boardMetrics()
        assertEquals(0, metrics.totalCards)
        assertEquals(0, metrics.wallCards)
        assertEquals(0, metrics.completedCards)
        assertEquals(0, metrics.overdueCards)
        assertEquals(0L, metrics.averageCycleTimeMs)
        assertEquals(0L, metrics.averageLeadTimeMs)
        assertEquals(setOf("backlog", "in-progress", "review", "done"), metrics.wipByColumn.keys)
    }

    @Test
    fun `state flow emits each mutation through StateFlow reference`() {
        val e = SpatialKanbanEngine()
        val flow: StateFlow<KanbanBoardState> = e.state
        assertEquals(0, flow.value.cards.size)
        val card = e.addCard("Observed")!!
        assertEquals(1, flow.value.cards.size)
        e.moveCard(card.id, "in-progress")
        assertEquals("in-progress", flow.value.columnIdOf(card.id))
        e.peelCardToWall(card.id, 1f, 1f, 1f)
        assertEquals(1, flow.value.wallCards.size)
        e.undo()
        assertEquals("in-progress", flow.value.columnIdOf(card.id))
    }

    @Test
    fun `state helpers expose tags assignees and column lookups`() {
        val e = SpatialKanbanEngine()
        val first = e.addCard("One", assignee = "Maya", tags = listOf("Zeta", "alpha"))!!
        val second = e.addCard("Two", assignee = "Leo", tags = listOf("alpha", "beta"))!!
        val state = e.state.value
        assertEquals(listOf("alpha", "beta", "zeta"), state.allTags)
        assertEquals(listOf("Leo", "Maya"), state.allAssignees)
        assertEquals("backlog", state.columnIdOf(first.id))
        assertNotNull(state.cardById(second.id))
        assertNull(state.cardById("missing"))
        assertNull(state.columnById("missing"))
        assertTrue(state.cardsInColumn("missing").isEmpty())
        assertTrue(state.columnById("in-progress")!!.wipRemaining == 3)
    }

    @Test
    fun `priority helper parses names case insensitively`() {
        assertEquals(KanbanPriority.HIGH, KanbanPriority.fromName(" high "))
        assertEquals(KanbanPriority.URGENT, KanbanPriority.fromName("URGENT"))
        assertNull(KanbanPriority.fromName("someday"))
        assertEquals("High", KanbanPriority.HIGH.label)
    }

    @Test
    fun `exportJson preserves custom column updates`() {
        val e = SpatialKanbanEngine()
        val column = e.addColumn("Triage", wipLimit = 1)!!
        assertTrue(e.updateColumn(column.id, title = "Inbox", accentHex = "#ABCDEF"))
        val restored = SpatialKanbanEngine(initialJson = e.exportJson())
        val inbox = restored.state.value.columnById(column.id)!!
        assertEquals("Inbox", inbox.title)
        assertEquals(1, inbox.wipLimit)
        assertEquals("#ABCDEF", inbox.accentHex)
    }
}
