package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.sqrt

/** Priority lane used for filtering and badges on a spatial sticky card. */
@Serializable
enum class KanbanPriority(val label: String) {
    LOW("Low"),
    MEDIUM("Medium"),
    HIGH("High"),
    URGENT("Urgent"),
    ;

    companion object {
        fun fromName(raw: String): KanbanPriority? =
            KanbanPriority.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
    }
}

/** One checklist row attached to a [SpatialStickyCard]. */
@Serializable
data class ChecklistItem(
    val text: String,
    val done: Boolean = false,
    val id: String = "",
)

/**
 * One vertical lane of the wall-pinned Kanban board.
 *
 * A [wipLimit] of `0` (or less) means the lane is unlimited. Otherwise moving
 * a card into the lane is blocked or warned when the lane already holds
 * [wipLimit] cards.
 */
@Serializable
data class KanbanColumn(
    val id: String,
    val title: String,
    val wipLimit: Int = 0,
    val accentHex: String = "#5B8DEF",
    val cardIds: List<String> = emptyList(),
) {
    val isWipUnlimited: Boolean get() = wipLimit <= 0

    val isAtWipLimit: Boolean get() = wipLimit > 0 && cardIds.size >= wipLimit

    val wipRemaining: Int? get() = if (wipLimit > 0) max(0, wipLimit - cardIds.size) else null
}

/**
 * A sticky note that can live either inside a Kanban column or pinned to a
 * freeform 6DoF spatial wall at ([wallAnchorX], [wallAnchorY], [wallAnchorZ])
 * measured in meters.
 *
 * Timestamps capture the full flow: [createdAtMs] starts lead time,
 * [startedAtMs] starts cycle time the first time the card leaves Backlog,
 * [enteredColumnAtMs] tracks the current lane entry and [completedAtMs] is set
 * when the card lands in Done.
 */
@Serializable
data class SpatialStickyCard(
    val id: String,
    val title: String,
    val body: String = "",
    val colorTag: String = "#FFB300",
    val priority: KanbanPriority = KanbanPriority.MEDIUM,
    val assignee: String = "",
    val tags: List<String> = emptyList(),
    val wallAnchorX: Float = 0f,
    val wallAnchorY: Float = 0f,
    val wallAnchorZ: Float = 0f,
    val createdAtMs: Long = 0L,
    val dueAtMs: Long? = null,
    val checklist: List<ChecklistItem> = emptyList(),
    val onWall: Boolean = false,
    val startedAtMs: Long? = null,
    val enteredColumnAtMs: Long = 0L,
    val completedAtMs: Long? = null,
    val lastMovedAtMs: Long = 0L,
    val peeledFromColumnId: String? = null,
) {
    val isCompleted: Boolean get() = completedAtMs != null

    val isPinnedToWall: Boolean get() = onWall
}

/** A group of nearby wall stickies discovered by proximity or K-Means. */
@Serializable
data class StickyCluster(
    val id: String,
    val cardIds: List<String>,
    val centroidX: Float,
    val centroidY: Float,
    val centroidZ: Float,
    val label: String = "",
    val colorTag: String = "#7C4DFF",
) {
    val size: Int get() = cardIds.size
}

/** Outcome of a [SpatialKanbanEngine.moveCard] attempt. */
data class MoveCardResult(
    val moved: Boolean,
    val card: SpatialStickyCard? = null,
    val fromColumnId: String? = null,
    val toColumnId: String? = null,
    val wipExceeded: Boolean = false,
    val warning: String? = null,
    val error: String? = null,
) {
    val blocked: Boolean get() = !moved
}

/** Aggregate flow metrics for the board. */
data class KanbanBoardMetrics(
    val totalCards: Int,
    val wallCards: Int,
    val completedCards: Int,
    val overdueCards: Int,
    val wipByColumn: Map<String, Int>,
    val averageCycleTimeMs: Long,
    val averageLeadTimeMs: Long,
)

/** JSON persistence envelope for the whole board. */
@Serializable
data class KanbanBoardSnapshot(
    val schemaVersion: Int = 1,
    val columns: List<KanbanColumn> = emptyList(),
    val cards: List<SpatialStickyCard> = emptyList(),
    val lastClusters: List<StickyCluster> = emptyList(),
)

/** Observable state owned by [SpatialKanbanEngine]. */
data class KanbanBoardState(
    val columns: List<KanbanColumn> = emptyList(),
    val cards: List<SpatialStickyCard> = emptyList(),
    val lastClusters: List<StickyCluster> = emptyList(),
    val lastWarning: String? = null,
    val lastAction: String = "",
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val undoDepth: Int = 0,
    val redoDepth: Int = 0,
) {
    fun cardById(cardId: String?): SpatialStickyCard? = cards.firstOrNull { it.id == cardId }

    fun columnById(columnId: String?): KanbanColumn? = columns.firstOrNull { it.id == columnId }

    fun columnIdOf(cardId: String): String? = columns.firstOrNull { cardId in it.cardIds }?.id

    fun cardsInColumn(columnId: String): List<SpatialStickyCard> {
        val column = columnById(columnId) ?: return emptyList()
        return column.cardIds.mapNotNull { id -> cards.firstOrNull { it.id == id } }
    }

    val wallCards: List<SpatialStickyCard> get() = cards.filter { it.onWall }

    val allTags: List<String> get() = cards.flatMap { it.tags }.distinct().sorted()

    val allAssignees: List<String>
        get() = cards.map { it.assignee }.filter { it.isNotBlank() }.distinct().sorted()
}

/**
 * 6DoF wall-pinned Spatial Kanban Board and sticky-note clustering engine.
 *
 * Features:
 *  - Default columns (Backlog, In Progress, Review, Done) plus custom column CRUD.
 *  - WIP-limit enforcement: moves can be blocked or warned when a lane is full.
 *  - Card movement with cycle-time / lead-time timestamp tracking.
 *  - Freeform 6DoF sticky wall: peel cards off the board, reposition in meters,
 *    and auto-group related notes via proximity clustering or deterministic K-Means.
 *  - Search and filters by tag, priority, assignee and overdue state.
 *  - 30-step undo/redo history.
 *  - Full JSON persistence and Markdown checklist board export.
 */
class SpatialKanbanEngine(
    initialColumns: List<KanbanColumn> = defaultColumns(),
    initialCards: List<SpatialStickyCard> = emptyList(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val cardIdGenerator: () -> String = { "card-" + UUID.randomUUID().toString().take(8) },
    val blockOnWipExceeded: Boolean = true,
    initialJson: String? = null,
) {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private data class BoardSnapshot(
        val columns: List<KanbanColumn>,
        val cards: List<SpatialStickyCard>,
    )

    private val _state: MutableStateFlow<KanbanBoardState>
    val state: StateFlow<KanbanBoardState> get() = _state

    private val undoStack = ArrayDeque<BoardSnapshot>()
    private val redoStack = ArrayDeque<BoardSnapshot>()
    private var checklistSeq = 0

    init {
        var columns = initialColumns
        var cards = initialCards
        var clusters: List<StickyCluster> = emptyList()
        val restored = initialJson?.let { raw ->
            runCatching { json.decodeFromString<KanbanBoardSnapshot>(raw) }.getOrNull()
        }
        if (restored != null && restored.columns.isNotEmpty()) {
            columns = restored.columns
            cards = restored.cards
            clusters = restored.lastClusters
        }
        val (sanitizedColumns, sanitizedCards) = sanitizeBoard(columns, cards)
        _state = MutableStateFlow(
            KanbanBoardState(
                columns = sanitizedColumns,
                cards = sanitizedCards,
                lastClusters = clusters,
                lastAction = "init",
            ),
        )
    }

    // ---------------------------------------------------------------------
    // State plumbing / history
    // ---------------------------------------------------------------------

    private fun publish(newState: KanbanBoardState) {
        _state.value = newState.copy(
            canUndo = undoStack.isNotEmpty(),
            canRedo = redoStack.isNotEmpty(),
            undoDepth = undoStack.size,
            redoDepth = redoStack.size,
        )
    }

    private fun pushUndo() {
        val current = _state.value
        undoStack.addLast(BoardSnapshot(current.columns, current.cards))
        while (undoStack.size > MAX_HISTORY) {
            undoStack.removeFirst()
        }
        redoStack.clear()
    }

    /** Reverts the last board/card mutation. Returns false when history is empty. */
    @Synchronized
    fun undo(): Boolean {
        val snapshot = undoStack.removeLastOrNull() ?: return false
        val current = _state.value
        redoStack.addLast(BoardSnapshot(current.columns, current.cards))
        publish(
            current.copy(
                columns = snapshot.columns,
                cards = snapshot.cards,
                lastClusters = emptyList(),
                lastWarning = null,
                lastAction = "undo",
            ),
        )
        return true
    }

    /** Re-applies the most recently undone mutation. Returns false when empty. */
    @Synchronized
    fun redo(): Boolean {
        val snapshot = redoStack.removeLastOrNull() ?: return false
        val current = _state.value
        undoStack.addLast(BoardSnapshot(current.columns, current.cards))
        while (undoStack.size > MAX_HISTORY) {
            undoStack.removeFirst()
        }
        publish(
            current.copy(
                columns = snapshot.columns,
                cards = snapshot.cards,
                lastClusters = emptyList(),
                lastWarning = null,
                lastAction = "redo",
            ),
        )
        return true
    }

    // ---------------------------------------------------------------------
    // Column CRUD
    // ---------------------------------------------------------------------

    /** Creates a custom column. Returns null for a blank title or duplicate explicit id. */
    @Synchronized
    fun addColumn(
        title: String,
        wipLimit: Int = 0,
        accentHex: String = "#5B8DEF",
        columnId: String? = null,
    ): KanbanColumn? {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return null
        val current = _state.value
        val id = if (columnId != null) {
            val explicit = columnId.trim()
            if (explicit.isEmpty() || current.columns.any { it.id == explicit }) return null
            explicit
        } else {
            val base = "col-" + slug(cleanTitle)
            var candidate = base
            var suffix = 2
            while (current.columns.any { it.id == candidate }) {
                candidate = "$base-${suffix++}"
            }
            candidate
        }
        val column = KanbanColumn(
            id = id,
            title = cleanTitle,
            wipLimit = wipLimit.coerceAtLeast(0),
            accentHex = accentHex.trim().ifEmpty { "#5B8DEF" },
        )
        pushUndo()
        publish(
            current.copy(
                columns = current.columns + column,
                lastWarning = null,
                lastAction = "addColumn:$id",
            ),
        )
        return column
    }

    /** Updates any subset of a column's title, WIP limit or accent colour. */
    @Synchronized
    fun updateColumn(
        columnId: String,
        title: String? = null,
        wipLimit: Int? = null,
        accentHex: String? = null,
    ): Boolean {
        val current = _state.value
        val existing = current.columnById(columnId) ?: return false
        if (title != null && title.trim().isEmpty()) return false
        val updated = existing.copy(
            title = title?.trim() ?: existing.title,
            wipLimit = (wipLimit ?: existing.wipLimit).coerceAtLeast(0),
            accentHex = accentHex?.trim()?.takeIf { it.isNotEmpty() } ?: existing.accentHex,
        )
        if (updated == existing) return true
        pushUndo()
        publish(
            current.copy(
                columns = current.columns.map { if (it.id == columnId) updated else it },
                lastAction = "updateColumn:$columnId",
            ),
        )
        return true
    }

    /**
     * Removes a column. Refuses to remove the last remaining column and
     * refuses to remove a non-empty column unless [deleteCards] is true.
     */
    @Synchronized
    fun removeColumn(columnId: String, deleteCards: Boolean = false): Boolean {
        val current = _state.value
        val existing = current.columnById(columnId) ?: return false
        if (current.columns.size <= 1) return false
        if (existing.cardIds.isNotEmpty() && !deleteCards) return false
        val removedIds = existing.cardIds.toSet()
        val newColumns = current.columns.filter { it.id != columnId }
        val newCards = if (deleteCards) {
            current.cards.filter { it.id !in removedIds }
        } else {
            current.cards
        }
        pushUndo()
        publish(
            current.copy(
                columns = newColumns,
                cards = newCards,
                lastClusters = emptyList(),
                lastWarning = null,
                lastAction = "removeColumn:$columnId",
            ),
        )
        return true
    }

    // ---------------------------------------------------------------------
    // Card CRUD
    // ---------------------------------------------------------------------

    /**
     * Appends a new sticky card to [columnId] (defaults to the first column).
     * Returns null when the title is blank or the requested column is unknown.
     */
    @Synchronized
    fun addCard(
        title: String,
        columnId: String? = null,
        body: String = "",
        colorTag: String = DEFAULT_CARD_COLOR,
        priority: KanbanPriority = KanbanPriority.MEDIUM,
        assignee: String = "",
        tags: List<String> = emptyList(),
        dueAtMs: Long? = null,
        checklist: List<ChecklistItem> = emptyList(),
        cardId: String? = null,
        wallAnchorX: Float = 0f,
        wallAnchorY: Float = 0f,
        wallAnchorZ: Float = 0f,
        onWall: Boolean = false,
    ): SpatialStickyCard? {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return null
        val current = _state.value
        val targetColumn = (if (columnId == null) {
            current.columns.firstOrNull()
        } else {
            current.columnById(columnId)
        }) ?: return null

        val id = resolveCardId(cardId, current)
        val now = clock()
        val card = SpatialStickyCard(
            id = id,
            title = cleanTitle,
            body = body,
            colorTag = colorTag.trim().ifEmpty { DEFAULT_CARD_COLOR },
            priority = priority,
            assignee = assignee.trim(),
            tags = normalizeTags(tags),
            wallAnchorX = wallAnchorX,
            wallAnchorY = wallAnchorY,
            wallAnchorZ = wallAnchorZ,
            createdAtMs = now,
            dueAtMs = dueAtMs,
            checklist = checklist.map { it.copy(text = it.text.trim()) }.filter { it.text.isNotEmpty() },
            onWall = onWall,
            startedAtMs = if (!onWall && targetColumn.id != BACKLOG_COLUMN_ID && targetColumn.id != DONE_COLUMN_ID) now else null,
            enteredColumnAtMs = now,
            completedAtMs = if (!onWall && targetColumn.id == DONE_COLUMN_ID) now else null,
            lastMovedAtMs = now,
            peeledFromColumnId = if (onWall) targetColumn.id else null,
        )
        val newColumns = if (onWall) {
            current.columns
        } else {
            current.columns.map { col ->
                if (col.id == targetColumn.id) col.copy(cardIds = col.cardIds + id) else col
            }
        }
        pushUndo()
        publish(
            current.copy(
                columns = newColumns,
                cards = current.cards + card,
                lastWarning = null,
                lastAction = "addCard:$id",
            ),
        )
        return card
    }

    /** Replaces editable fields of an existing card by id. */
    @Synchronized
    fun updateCard(card: SpatialStickyCard): Boolean {
        val current = _state.value
        val existing = current.cardById(card.id) ?: return false
        if (card.title.trim().isEmpty()) return false
        val updated = card.copy(
            title = card.title.trim(),
            colorTag = card.colorTag.trim().ifEmpty { DEFAULT_CARD_COLOR },
            assignee = card.assignee.trim(),
            tags = normalizeTags(card.tags),
        )
        if (updated == existing) return true
        pushUndo()
        publish(
            current.copy(
                cards = current.cards.map { if (it.id == updated.id) updated else it },
                lastAction = "updateCard:${updated.id}",
            ),
        )
        return true
    }

    /** Deletes a card and detaches it from every column. */
    @Synchronized
    fun deleteCard(cardId: String): Boolean {
        val current = _state.value
        if (current.cardById(cardId) == null) return false
        val newColumns = current.columns.map { col ->
            if (cardId in col.cardIds) col.copy(cardIds = col.cardIds.filter { it != cardId }) else col
        }
        pushUndo()
        publish(
            current.copy(
                columns = newColumns,
                cards = current.cards.filter { it.id != cardId },
                lastClusters = emptyList(),
                lastAction = "deleteCard:$cardId",
            ),
        )
        return true
    }

    // ---------------------------------------------------------------------
    // Checklist operations
    // ---------------------------------------------------------------------

    @Synchronized
    fun addChecklistItem(cardId: String, text: String): Boolean {
        val current = _state.value
        val card = current.cardById(cardId) ?: return false
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val item = ChecklistItem(text = clean, done = false, id = "chk-${checklistSeq++}")
        return replaceCard(current, card.copy(checklist = card.checklist + item), "addChecklistItem:$cardId")
    }

    @Synchronized
    fun toggleChecklistItem(cardId: String, itemIndex: Int): Boolean {
        val current = _state.value
        val card = current.cardById(cardId) ?: return false
        if (itemIndex !in card.checklist.indices) return false
        val items = card.checklist.toMutableList()
        items[itemIndex] = items[itemIndex].copy(done = !items[itemIndex].done)
        return replaceCard(current, card.copy(checklist = items.toList()), "toggleChecklistItem:$cardId:$itemIndex")
    }

    @Synchronized
    fun removeChecklistItem(cardId: String, itemIndex: Int): Boolean {
        val current = _state.value
        val card = current.cardById(cardId) ?: return false
        if (itemIndex !in card.checklist.indices) return false
        val items = card.checklist.toMutableList().apply { removeAt(itemIndex) }
        return replaceCard(current, card.copy(checklist = items.toList()), "removeChecklistItem:$cardId:$itemIndex")
    }

    private fun replaceCard(current: KanbanBoardState, updated: SpatialStickyCard, action: String): Boolean {
        pushUndo()
        publish(
            current.copy(
                cards = current.cards.map { if (it.id == updated.id) updated else it },
                lastAction = action,
            ),
        )
        return true
    }

    // ---------------------------------------------------------------------
    // Card movement & WIP enforcement
    // ---------------------------------------------------------------------

    /**
     * Moves [cardId] into [targetColumnId] at [targetIndex] (coerced into the
     * column bounds). Enforces the target column's WIP limit according to
     * [blockOnWipExceeded]: when blocking, the board is left untouched and a
     * warning/error is returned; when only warning, the card still moves and
     * the result carries [MoveCardResult.wipExceeded] and a warning string.
     *
     * Records lane-entry, cycle-start, completion and last-move timestamps.
     */
    @Synchronized
    fun moveCard(cardId: String, targetColumnId: String, targetIndex: Int = Int.MAX_VALUE): MoveCardResult {
        val current = _state.value
        val card = current.cardById(cardId)
            ?: return MoveCardResult(moved = false, error = "Card not found: $cardId")
        val target = current.columnById(targetColumnId)
            ?: return MoveCardResult(moved = false, card = card, error = "Column not found: $targetColumnId")
        val sourceId = current.columnIdOf(cardId)
        val isNewPlacement = sourceId != target.id || card.onWall

        var warningText: String? = null
        if (isNewPlacement && target.wipLimit > 0) {
            val targetCount = target.cardIds.count { it != cardId }
            if (targetCount >= target.wipLimit) {
                val warning = "WIP limit reached for ${target.title} (${target.wipLimit})"
                if (blockOnWipExceeded) {
                    publish(current.copy(lastWarning = warning, lastAction = "moveCard:blocked:$cardId"))
                    return MoveCardResult(
                        moved = false,
                        card = card,
                        fromColumnId = sourceId,
                        toColumnId = target.id,
                        wipExceeded = true,
                        warning = warning,
                        error = warning,
                    )
                }
                warningText = warning
            }
        }

        val now = clock()
        val newColumns = current.columns.map { col ->
            when {
                col.id == sourceId && col.id == target.id -> {
                    val ids = col.cardIds.filter { it != cardId }.toMutableList()
                    ids.add(targetIndex.coerceIn(0, ids.size), cardId)
                    col.copy(cardIds = ids.toList())
                }
                col.id == sourceId -> col.copy(cardIds = col.cardIds.filter { it != cardId })
                col.id == target.id -> {
                    val ids = col.cardIds.filter { it != cardId }.toMutableList()
                    ids.add(targetIndex.coerceIn(0, ids.size), cardId)
                    col.copy(cardIds = ids.toList())
                }
                else -> col
            }
        }

        val updatedCard = card.copy(
            onWall = false,
            peeledFromColumnId = null,
            enteredColumnAtMs = if (isNewPlacement) now else card.enteredColumnAtMs,
            lastMovedAtMs = now,
            startedAtMs = when {
                card.startedAtMs != null -> card.startedAtMs
                target.id != BACKLOG_COLUMN_ID && target.id != DONE_COLUMN_ID -> now
                else -> null
            },
            completedAtMs = when {
                target.id == DONE_COLUMN_ID -> card.completedAtMs ?: now
                sourceId == DONE_COLUMN_ID -> null
                else -> card.completedAtMs
            },
        )
        val newCards = current.cards.map { if (it.id == cardId) updatedCard else it }

        pushUndo()
        publish(
            current.copy(
                columns = newColumns,
                cards = newCards,
                lastWarning = warningText,
                lastAction = "moveCard:$cardId->${target.id}",
            ),
        )
        return MoveCardResult(
            moved = true,
            card = updatedCard,
            fromColumnId = sourceId,
            toColumnId = target.id,
            wipExceeded = warningText != null,
            warning = warningText,
            error = null,
        )
    }

    // ---------------------------------------------------------------------
    // 6DoF sticky wall
    // ---------------------------------------------------------------------

    /**
     * Peels a card off the board and pins it to the freeform spatial wall at
     * ([x], [y], [z]) in meters. The card is detached from its column so lane
     * WIP counts release immediately.
     */
    @Synchronized
    fun peelCardToWall(cardId: String, x: Float, y: Float, z: Float): Boolean {
        val current = _state.value
        val card = current.cardById(cardId) ?: return false
        val now = clock()
        val origin = current.columnIdOf(cardId) ?: card.peeledFromColumnId
        val newColumns = current.columns.map { col ->
            if (cardId in col.cardIds) col.copy(cardIds = col.cardIds.filter { it != cardId }) else col
        }
        val updated = card.copy(
            onWall = true,
            wallAnchorX = x,
            wallAnchorY = y,
            wallAnchorZ = z,
            lastMovedAtMs = now,
            peeledFromColumnId = origin,
        )
        pushUndo()
        publish(
            current.copy(
                columns = newColumns,
                cards = current.cards.map { if (it.id == cardId) updated else it },
                lastClusters = emptyList(),
                lastWarning = null,
                lastAction = "peelCardToWall:$cardId",
            ),
        )
        return true
    }

    /**
     * Returns a wall-pinned card back to a column (defaults to its original
     * column, then the first column). Goes through [moveCard] so WIP limits and
     * flow timestamps stay consistent.
     */
    @Synchronized
    fun returnCardToBoard(
        cardId: String,
        targetColumnId: String? = null,
        targetIndex: Int = Int.MAX_VALUE,
    ): MoveCardResult {
        val current = _state.value
        val card = current.cardById(cardId)
            ?: return MoveCardResult(moved = false, error = "Card not found: $cardId")
        if (!card.onWall) {
            return MoveCardResult(moved = false, card = card, error = "Card is not pinned to wall: $cardId")
        }
        val target = targetColumnId?.let { current.columnById(it) }
            ?: card.peeledFromColumnId?.let { current.columnById(it) }
            ?: current.columns.firstOrNull()
            ?: return MoveCardResult(moved = false, card = card, error = "No columns available")
        return moveCard(cardId, target.id, targetIndex)
    }

    /** Repositions a wall-pinned card in 6DoF space (meters). */
    @Synchronized
    fun moveCardOnWall(cardId: String, x: Float, y: Float, z: Float): Boolean {
        val current = _state.value
        val card = current.cardById(cardId) ?: return false
        if (!card.onWall) return false
        val updated = card.copy(
            wallAnchorX = x,
            wallAnchorY = y,
            wallAnchorZ = z,
            lastMovedAtMs = clock(),
        )
        pushUndo()
        publish(
            current.copy(
                cards = current.cards.map { if (it.id == cardId) updated else it },
                lastClusters = emptyList(),
                lastAction = "moveCardOnWall:$cardId",
            ),
        )
        return true
    }

    // ---------------------------------------------------------------------
    // Proximity & K-Means clustering
    // ---------------------------------------------------------------------

    /**
     * Groups wall-pinned stickies whose 3D anchors are within [radiusMeters]
     * (transitively, union-find / connected components). Returns clusters
     * largest-first with deterministic tie-breaking and stores them in state.
     */
    @Synchronized
    fun clusterNearbyStickies(radiusMeters: Float = DEFAULT_CLUSTER_RADIUS): List<StickyCluster> {
        val current = _state.value
        val wall = current.cards.filter { it.onWall }.sortedWith(wallComparator())
        if (wall.isEmpty() || radiusMeters <= 0f) {
            _state.value = current.copy(
                lastClusters = emptyList(),
                lastAction = "clusterNearbyStickies:empty",
            )
            return emptyList()
        }

        val parent = IntArray(wall.size) { it }
        fun find(start: Int): Int {
            var node = start
            while (parent[node] != node) {
                parent[node] = parent[parent[node]]
                node = parent[node]
            }
            return node
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[max(ra, rb)] = minOf(ra, rb)
        }

        val radiusSq = radiusMeters.toDouble() * radiusMeters.toDouble()
        for (i in wall.indices) {
            for (j in i + 1 until wall.size) {
                val dx = (wall[i].wallAnchorX - wall[j].wallAnchorX).toDouble()
                val dy = (wall[i].wallAnchorY - wall[j].wallAnchorY).toDouble()
                val dz = (wall[i].wallAnchorZ - wall[j].wallAnchorZ).toDouble()
                if (dx * dx + dy * dy + dz * dz <= radiusSq) {
                    union(i, j)
                }
            }
        }

        val groups = LinkedHashMap<Int, MutableList<Int>>()
        for (i in wall.indices) {
            groups.getOrPut(find(i)) { mutableListOf() }.add(i)
        }
        val raw = groups.values.map { indices -> buildCluster(indices.map { wall[it] }) }
        val clusters = finalizeClusters(raw, current.cards)
        _state.value = current.copy(
            lastClusters = clusters,
            lastAction = "clusterNearbyStickies:${clusters.size}",
        )
        return clusters
    }

    /**
     * Deterministic K-Means clustering (farthest-first seeding) over the
     * wall-pinned stickies' 3D anchors. [k] is clamped to the wall card count.
     */
    @Synchronized
    fun kMeansCluster(k: Int, iterations: Int = 20): List<StickyCluster> {
        val current = _state.value
        val wall = current.cards.filter { it.onWall }.sortedWith(wallComparator())
        if (wall.isEmpty() || k <= 0) {
            _state.value = current.copy(
                lastClusters = emptyList(),
                lastAction = "kMeansCluster:empty",
            )
            return emptyList()
        }

        val kEff = k.coerceAtMost(wall.size)
        val points = wall.map {
            doubleArrayOf(it.wallAnchorX.toDouble(), it.wallAnchorY.toDouble(), it.wallAnchorZ.toDouble())
        }

        val seedIndices = mutableListOf(0)
        while (seedIndices.size < kEff) {
            var bestIndex = -1
            var bestDistance = -1.0
            for (i in points.indices) {
                if (i in seedIndices) continue
                var nearest = Double.MAX_VALUE
                for (seed in seedIndices) {
                    val d = squaredDistance(points[i], points[seed])
                    if (d < nearest) nearest = d
                }
                if (nearest > bestDistance) {
                    bestDistance = nearest
                    bestIndex = i
                }
            }
            if (bestIndex < 0) break
            seedIndices.add(bestIndex)
        }

        val centroids = seedIndices.map { points[it].copyOf() }.toMutableList()
        val assignment = IntArray(points.size) { -1 }
        val maxIterations = iterations.coerceAtLeast(1)
        var iteration = 0
        while (iteration < maxIterations) {
            var changed = false
            for (i in points.indices) {
                var bestCluster = 0
                var bestDistance = Double.MAX_VALUE
                for (c in centroids.indices) {
                    val d = squaredDistance(points[i], centroids[c])
                    if (d < bestDistance) {
                        bestDistance = d
                        bestCluster = c
                    }
                }
                if (assignment[i] != bestCluster) {
                    assignment[i] = bestCluster
                    changed = true
                }
            }
            val sums = Array(centroids.size) { DoubleArray(3) }
            val counts = IntArray(centroids.size)
            for (i in points.indices) {
                val a = assignment[i]
                sums[a][0] += points[i][0]
                sums[a][1] += points[i][1]
                sums[a][2] += points[i][2]
                counts[a]++
            }
            for (c in centroids.indices) {
                if (counts[c] > 0) {
                    centroids[c][0] = sums[c][0] / counts[c]
                    centroids[c][1] = sums[c][1] / counts[c]
                    centroids[c][2] = sums[c][2] / counts[c]
                }
            }
            iteration++
            if (!changed) break
        }

        val groups = LinkedHashMap<Int, MutableList<Int>>()
        for (i in points.indices) {
            groups.getOrPut(assignment[i]) { mutableListOf() }.add(i)
        }
        val raw = groups.values.map { indices -> buildCluster(indices.map { wall[it] }) }
        val clusters = finalizeClusters(raw, current.cards)
        _state.value = current.copy(
            lastClusters = clusters,
            lastAction = "kMeansCluster:${clusters.size}",
        )
        return clusters
    }

    private fun buildCluster(cards: List<SpatialStickyCard>): StickyCluster {
        val count = cards.size.toDouble().coerceAtLeast(1.0)
        val cx = (cards.sumOf { it.wallAnchorX.toDouble() } / count).toFloat()
        val cy = (cards.sumOf { it.wallAnchorY.toDouble() } / count).toFloat()
        val cz = (cards.sumOf { it.wallAnchorZ.toDouble() } / count).toFloat()
        val color = cards.groupingBy { it.colorTag }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .firstOrNull()?.key ?: DEFAULT_CARD_COLOR
        return StickyCluster(
            id = "",
            cardIds = cards.map { it.id },
            centroidX = cx,
            centroidY = cy,
            centroidZ = cz,
            label = "",
            colorTag = color,
        )
    }

    private fun finalizeClusters(raw: List<StickyCluster>, allCards: List<SpatialStickyCard>): List<StickyCluster> {
        val sorted = raw.sortedWith(
            compareByDescending<StickyCluster> { it.cardIds.size }
                .thenBy { it.centroidX }
                .thenBy { it.centroidY }
                .thenBy { it.centroidZ }
                .thenBy { it.cardIds.firstOrNull() ?: "" },
        )
        return sorted.mapIndexed { index, cluster ->
            cluster.copy(
                id = "cluster-${index + 1}",
                label = clusterLabel(index + 1, cluster.cardIds, allCards),
            )
        }
    }

    private fun clusterLabel(index: Int, cardIds: List<String>, allCards: List<SpatialStickyCard>): String {
        val idSet = cardIds.toSet()
        val tagCounts = mutableMapOf<String, Int>()
        allCards.forEach { card ->
            if (card.id in idSet) {
                card.tags.forEach { tag -> tagCounts[tag] = (tagCounts[tag] ?: 0) + 1 }
            }
        }
        val dominant = tagCounts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .firstOrNull()
        return if (dominant != null) "#${dominant.key}" else "Cluster $index"
    }

    // ---------------------------------------------------------------------
    // Search & filtering
    // ---------------------------------------------------------------------

    /**
     * Filters cards by free-text [query] (title, body, assignee, tags and
     * checklist text), required [tags], [priority], [assignee] and
     * [overdueOnly]. Matches are returned in card creation order.
     */
    @Synchronized
    fun filterCards(
        query: String = "",
        tags: Set<String> = emptySet(),
        priority: KanbanPriority? = null,
        assignee: String? = null,
        overdueOnly: Boolean = false,
        nowMs: Long = clock(),
    ): List<SpatialStickyCard> {
        val current = _state.value
        val q = query.trim().lowercase(Locale.US)
        val requiredTags = normalizeTags(tags.toList()).toSet()
        val assigneeFilter = assignee?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.US)
        return current.cards.filter { card ->
            if (q.isNotEmpty()) {
                val haystack = buildString {
                    append(card.title).append(' ')
                    append(card.body).append(' ')
                    append(card.assignee).append(' ')
                    append(card.tags.joinToString(" ")).append(' ')
                    append(card.checklist.joinToString(" ") { it.text })
                }.lowercase(Locale.US)
                if (!haystack.contains(q)) return@filter false
            }
            if (requiredTags.isNotEmpty() && !card.tags.containsAll(requiredTags)) return@filter false
            if (priority != null && card.priority != priority) return@filter false
            if (assigneeFilter != null && card.assignee.lowercase(Locale.US) != assigneeFilter) return@filter false
            if (overdueOnly && !isOverdue(card, nowMs)) return@filter false
            true
        }
    }

    /** True when the card has a due timestamp in the past and is not completed. */
    @Synchronized
    fun isOverdue(card: SpatialStickyCard, nowMs: Long = clock()): Boolean {
        if (card.completedAtMs != null) return false
        val due = card.dueAtMs ?: return false
        if (due <= 0L || due >= nowMs) return false
        val columnId = _state.value.columnIdOf(card.id)
        return columnId != DONE_COLUMN_ID
    }

    /** Time from cycle start ([SpatialStickyCard.startedAtMs]) to completion/now. */
    @Synchronized
    fun cycleTimeMs(cardId: String, nowMs: Long = clock()): Long? {
        val card = _state.value.cardById(cardId) ?: return null
        val end = card.completedAtMs ?: nowMs
        val start = card.startedAtMs ?: card.createdAtMs
        return max(0L, end - start)
    }

    /** Time from card creation to completion/now. */
    @Synchronized
    fun leadTimeMs(cardId: String, nowMs: Long = clock()): Long? {
        val card = _state.value.cardById(cardId) ?: return null
        val end = card.completedAtMs ?: nowMs
        return max(0L, end - card.createdAtMs)
    }

    /** Aggregate WIP, overdue and cycle/lead-time metrics for the board. */
    @Synchronized
    fun boardMetrics(nowMs: Long = clock()): KanbanBoardMetrics {
        val current = _state.value
        val completed = current.cards.filter { it.completedAtMs != null }
        val cycleSum = completed.sumOf { card ->
            val end = card.completedAtMs ?: 0L
            val start = card.startedAtMs ?: card.createdAtMs
            max(0L, end - start)
        }
        val leadSum = completed.sumOf { card ->
            max(0L, (card.completedAtMs ?: 0L) - card.createdAtMs)
        }
        return KanbanBoardMetrics(
            totalCards = current.cards.size,
            wallCards = current.cards.count { it.onWall },
            completedCards = completed.size,
            overdueCards = current.cards.count { isOverdue(it, nowMs) },
            wipByColumn = current.columns.associate { it.id to it.cardIds.size },
            averageCycleTimeMs = if (completed.isEmpty()) 0L else cycleSum / completed.size,
            averageLeadTimeMs = if (completed.isEmpty()) 0L else leadSum / completed.size,
        )
    }

    // ---------------------------------------------------------------------
    // Persistence & Markdown export
    // ---------------------------------------------------------------------

    /** Serializes the full board (columns, cards, clusters) to pretty JSON. */
    @Synchronized
    fun exportJson(): String {
        val current = _state.value
        return json.encodeToString(
            KanbanBoardSnapshot(
                schemaVersion = SCHEMA_VERSION,
                columns = current.columns,
                cards = current.cards,
                lastClusters = current.lastClusters,
            ),
        )
    }

    /**
     * Replaces the board from a JSON snapshot. Returns false (leaving state
     * untouched) on malformed JSON or a snapshot with no columns. On success
     * the undo/redo history is cleared.
     */
    @Synchronized
    fun importJson(raw: String): Boolean {
        if (raw.isBlank()) return false
        val decoded = runCatching { json.decodeFromString<KanbanBoardSnapshot>(raw) }.getOrNull() ?: return false
        if (decoded.columns.isEmpty()) return false
        val (columns, cards) = sanitizeBoard(decoded.columns, decoded.cards)
        undoStack.clear()
        redoStack.clear()
        publish(
            KanbanBoardState(
                columns = columns,
                cards = cards,
                lastClusters = decoded.lastClusters,
                lastAction = "importJson",
            ),
        )
        return true
    }

    /**
     * Renders a clean Markdown checklist board: one section per column with
     * WIP usage, task checkboxes, metadata, body lines and nested checklists,
     * followed by a section for wall-pinned stickies.
     */
    @Synchronized
    fun exportMarkdownBoard(): String {
        val current = _state.value
        val sb = StringBuilder()
        sb.append("# Spatial Kanban Board\n")
        current.columns.forEach { column ->
            val cards = current.cardsInColumn(column.id)
            val wipLabel = if (column.wipLimit > 0) {
                "${cards.size}/${column.wipLimit}"
            } else {
                "${cards.size}/unlimited"
            }
            sb.append("\n## ${column.title} ($wipLabel)\n")
            if (cards.isEmpty()) {
                sb.append("_No cards_\n")
            } else {
                cards.forEach { card -> appendCardMarkdown(sb, card) }
            }
        }
        val wall = current.cards.filter { it.onWall }
        if (wall.isNotEmpty()) {
            sb.append("\n## Wall Stickies (${wall.size})\n")
            wall.forEach { card ->
                val box = if (card.completedAtMs != null) "x" else " "
                sb.append("\n- [$box] **${card.title}**")
                sb.append(" · (${card.wallAnchorX}, ${card.wallAnchorY}, ${card.wallAnchorZ})m")
                if (card.tags.isNotEmpty()) {
                    sb.append(" · ").append(card.tags.joinToString(" ") { "#$it" })
                }
                sb.append("\n")
                appendCardDetails(sb, card)
            }
        }
        return sb.toString()
    }

    private fun appendCardMarkdown(sb: StringBuilder, card: SpatialStickyCard) {
        val box = if (card.completedAtMs != null) "x" else " "
        sb.append("- [$box] **${card.title}**")
        val meta = mutableListOf<String>()
        meta.add("priority: ${card.priority.name}")
        if (card.assignee.isNotBlank()) meta.add("@${card.assignee}")
        if (card.tags.isNotEmpty()) meta.add(card.tags.joinToString(" ") { "#$it" })
        sb.append(" · ").append(meta.joinToString(" · ")).append("\n")
        appendCardDetails(sb, card)
    }

    private fun appendCardDetails(sb: StringBuilder, card: SpatialStickyCard) {
        card.body.trim().lines().filter { it.isNotBlank() }.forEach { line ->
            sb.append("  ${line.trim()}\n")
        }
        card.checklist.forEach { item ->
            sb.append("  - [${if (item.done) "x" else " "}] ${item.text}\n")
        }
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private fun resolveCardId(requested: String?, current: KanbanBoardState): String {
        val explicit = requested?.trim()
        if (!explicit.isNullOrEmpty() && current.cards.none { it.id == explicit }) return explicit
        var candidate = cardIdGenerator()
        var guard = 0
        while (candidate.isBlank() || current.cards.any { it.id == candidate }) {
            candidate = cardIdGenerator()
            if (++guard > 64) {
                candidate = "card-" + UUID.randomUUID().toString().take(8)
            }
        }
        return candidate
    }

    private fun sanitizeBoard(
        columns: List<KanbanColumn>,
        cards: List<SpatialStickyCard>,
    ): Pair<List<KanbanColumn>, List<SpatialStickyCard>> {
        val seenColumnIds = mutableSetOf<String>()
        val baseColumns = columns
            .filter { it.id.isNotBlank() && seenColumnIds.add(it.id) }
            .ifEmpty { defaultColumns() }

        val cardById = LinkedHashMap<String, SpatialStickyCard>()
        cards.forEach { card ->
            if (card.id.isNotBlank() && card.id !in cardById) {
                cardById[card.id] = card.copy(
                    title = card.title.trim(),
                    colorTag = card.colorTag.trim().ifEmpty { DEFAULT_CARD_COLOR },
                    assignee = card.assignee.trim(),
                    tags = normalizeTags(card.tags),
                )
            }
        }
        val wallIds = cardById.values.filter { it.onWall }.map { it.id }.toSet()
        val placed = mutableSetOf<String>()
        val sanitizedColumns = baseColumns.map { column ->
            val ids = column.cardIds
                .filter { it in cardById && it !in placed && it !in wallIds }
                .distinct()
            placed.addAll(ids)
            column.copy(cardIds = ids)
        }.toMutableList()

        val orphans = cardById.values.filter { !it.onWall && it.id !in placed }
        if (orphans.isNotEmpty()) {
            val first = sanitizedColumns.first()
            sanitizedColumns[0] = first.copy(cardIds = first.cardIds + orphans.map { it.id })
        }
        return sanitizedColumns.toList() to cardById.values.toList()
    }

    private fun normalizeTags(rawTags: List<String>): List<String> =
        rawTags.map { it.trim().trimStart('#').lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .distinct()

    private fun slug(value: String): String {
        val slugged = value.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
        return slugged.ifEmpty { "column" }
    }

    private fun squaredDistance(a: DoubleArray, b: DoubleArray): Double {
        val dx = a[0] - b[0]
        val dy = a[1] - b[1]
        val dz = a[2] - b[2]
        return dx * dx + dy * dy + dz * dz
    }

    private fun wallComparator(): Comparator<SpatialStickyCard> =
        compareBy<SpatialStickyCard> { it.wallAnchorX }
            .thenBy { it.wallAnchorY }
            .thenBy { it.wallAnchorZ }
            .thenBy { it.id }

    companion object {
        const val DEFAULT_CLUSTER_RADIUS = 0.45f
        const val MAX_HISTORY = 30
        const val BACKLOG_COLUMN_ID = "backlog"
        const val IN_PROGRESS_COLUMN_ID = "in-progress"
        const val REVIEW_COLUMN_ID = "review"
        const val DONE_COLUMN_ID = "done"
        const val BACKLOG_WIP_LIMIT = 0
        const val IN_PROGRESS_WIP_LIMIT = 3
        const val REVIEW_WIP_LIMIT = 5
        const val DONE_WIP_LIMIT = 0
        const val DEFAULT_CARD_COLOR = "#FFB300"
        const val SCHEMA_VERSION = 1

        fun defaultColumns(): List<KanbanColumn> = listOf(
            KanbanColumn(
                id = BACKLOG_COLUMN_ID,
                title = "Backlog",
                wipLimit = BACKLOG_WIP_LIMIT,
                accentHex = "#5B8DEF",
            ),
            KanbanColumn(
                id = IN_PROGRESS_COLUMN_ID,
                title = "In Progress",
                wipLimit = IN_PROGRESS_WIP_LIMIT,
                accentHex = "#FFB300",
            ),
            KanbanColumn(
                id = REVIEW_COLUMN_ID,
                title = "Review",
                wipLimit = REVIEW_WIP_LIMIT,
                accentHex = "#7C4DFF",
            ),
            KanbanColumn(
                id = DONE_COLUMN_ID,
                title = "Done",
                wipLimit = DONE_WIP_LIMIT,
                accentHex = "#2ECC71",
            ),
        )

        /** Distance in meters between two anchor triples. */
        fun distanceMeters(
            ax: Float,
            ay: Float,
            az: Float,
            bx: Float,
            by: Float,
            bz: Float,
        ): Float {
            val dx = (ax - bx).toDouble()
            val dy = (ay - by).toDouble()
            val dz = (az - bz).toDouble()
            return sqrt(dx * dx + dy * dy + dz * dz).toFloat()
        }
    }
}
