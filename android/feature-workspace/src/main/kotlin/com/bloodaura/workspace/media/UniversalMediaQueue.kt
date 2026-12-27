package com.bloodaura.workspace.media

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.random.Random

/** External app or local library that owns a queued media item. */
@Serializable
enum class MediaSource(val displayName: String, val isVideo: Boolean) {
    PLEX("Plex", true),
    JELLYFIN("Jellyfin", true),
    YOUTUBE("YouTube", true),
    SPOTIFY("Spotify", false),
    LOCAL_VIDEO("Local Videos", true);

    val isAudioOnly: Boolean get() = !isVideo
}

/**
 * A single playable entry in the Universal Cross-App Media Queue.
 *
 * The queue deliberately stores only transport-agnostic metadata plus an optional
 * [streamUrl]; each source adapter (Plex / Jellyfin / YouTube / Spotify / local
 * files) is responsible for resolving a playable stream for its own items.
 */
@Serializable
data class QueuedMediaItem(
    val id: String,
    val title: String,
    val source: MediaSource,
    val mediaId: String = "",
    val durationMillis: Long = 0L,
    val streamUrl: String? = null,
    val artworkUrl: String? = null,
    val subtitle: String? = null,
    val addedAtMillis: Long = 0L,
    val isLive: Boolean = false,
    val tags: List<String> = emptyList(),
) {
    /** Stable cross-source identity used for de-duplication and history matching. */
    val identity: String get() = "${source.name}:$id"

    val hasDuration: Boolean get() = durationMillis > 0L

    /** Returns a normalized copy that is safe to store and persist. */
    fun sanitized(): QueuedMediaItem = copy(
        id = id.trim(),
        title = title.trim().ifBlank { "Untitled" },
        mediaId = mediaId.trim(),
        durationMillis = if (isLive) 0L else durationMillis.coerceAtLeast(0L),
        streamUrl = streamUrl?.trim()?.takeIf { it.isNotEmpty() },
        artworkUrl = artworkUrl?.trim()?.takeIf { it.isNotEmpty() },
        subtitle = subtitle?.trim()?.takeIf { it.isNotEmpty() },
        addedAtMillis = addedAtMillis.coerceAtLeast(0L),
        tags = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
    )
}

/** Playback repeat behaviour at the end of the queue. */
@Serializable
enum class RepeatMode {
    OFF,
    ONE,
    ALL,
}

/** Serializable snapshot of the entire unified queue, including persistence cursors. */
@Serializable
data class UniversalMediaQueueState(
    val schemaVersion: Int = UniversalMediaQueue.SCHEMA_VERSION,
    val items: List<QueuedMediaItem> = emptyList(),
    val currentIndex: Int = 0,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val shuffleEnabled: Boolean = false,
    val history: List<QueuedMediaItem> = emptyList(),
    val positionMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
) {
    val currentItem: QueuedMediaItem? get() = items.getOrNull(currentIndex)
}

/**
 * One playlist spanning Plex, Jellyfin, YouTube, Spotify and local video files.
 *
 * The queue is intentionally synchronous and deterministic so the same primitives
 * can be driven by touch, voice intents, or hand-gesture commands. Its state can be
 * serialized verbatim to JSON via [toJson] and restored with [fromJsonOrNull].
 */
class UniversalMediaQueue(
    initialState: UniversalMediaQueueState = UniversalMediaQueueState(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxHistorySize: Int = DEFAULT_MAX_HISTORY,
) {
    private val itemsInternal = mutableListOf<QueuedMediaItem>()
    private val historyInternal = mutableListOf<QueuedMediaItem>()

    private var currentIndexInternal: Int = 0

    /** Current repeat behaviour. */
    var repeatMode: RepeatMode = initialState.repeatMode
        private set

    /** Whether the queue order was produced by [shuffle] / [setShuffleEnabled]. */
    var shuffleEnabled: Boolean = initialState.shuffleEnabled
        private set

    /** Last known playback position inside [currentItem], in milliseconds. */
    var positionMillis: Long = initialState.positionMillis.coerceAtLeast(0L)
        private set

    /** Monotonic-ish timestamp of the last mutation (supplied by [clock]). */
    var updatedAtMillis: Long = initialState.updatedAtMillis
        private set

    init {
        val seen = HashSet<String>()
        for (raw in initialState.items) {
            val clean = raw.sanitized()
            if (clean.id.isNotEmpty() && seen.add(clean.identity)) {
                itemsInternal += clean
            }
        }
        currentIndexInternal = if (itemsInternal.isEmpty()) {
            0
        } else {
            initialState.currentIndex.coerceIn(0, itemsInternal.lastIndex)
        }

        val historySeen = HashSet<String>()
        for (raw in initialState.history) {
            val clean = raw.sanitized()
            if (clean.id.isNotEmpty() && historySeen.add(clean.identity)) {
                historyInternal += clean
            }
        }
        trimHistory()
        positionMillis = clampPosition(positionMillis)
        if (updatedAtMillis <= 0L) {
            updatedAtMillis = clock()
        }
    }

    /** Immutable view of the queue in play order. */
    val items: List<QueuedMediaItem> get() = itemsInternal.toList()

    val size: Int get() = itemsInternal.size

    val isEmpty: Boolean get() = itemsInternal.isEmpty()

    val isNotEmpty: Boolean get() = itemsInternal.isNotEmpty()

    val currentIndex: Int get() = currentIndexInternal

    val currentItem: QueuedMediaItem? get() = itemsInternal.getOrNull(currentIndexInternal)

    /** Back stack of items that were playing before the current one. */
    val history: List<QueuedMediaItem> get() = historyInternal.toList()

    val canGoPrevious: Boolean get() = historyInternal.isNotEmpty() || currentIndexInternal > 0

    /** True when [advance] would move playback or restart the current item (repeat ONE). */
    val canAdvance: Boolean
        get() = currentItem != null && (
            repeatMode != RepeatMode.OFF ||
                currentIndexInternal < itemsInternal.lastIndex
            )

    /** Snapshot of state suitable for persistence or transport. */
    fun snapshot(): UniversalMediaQueueState = UniversalMediaQueueState(
        schemaVersion = SCHEMA_VERSION,
        items = itemsInternal.toList(),
        currentIndex = currentIndexInternal,
        repeatMode = repeatMode,
        shuffleEnabled = shuffleEnabled,
        history = historyInternal.toList(),
        positionMillis = positionMillis,
        updatedAtMillis = updatedAtMillis,
    )

    /** Serializes the full queue, history, modes and playback position to JSON. */
    fun toJson(): String = queueJson.encodeToString(snapshot())

    /** Appends [item] to the end of the queue. Duplicate identities are ignored. */
    fun enqueue(item: QueuedMediaItem): Boolean {
        val clean = item.sanitized()
        if (clean.id.isEmpty()) return false
        if (itemsInternal.any { it.identity == clean.identity }) return false
        itemsInternal += clean
        if (itemsInternal.size == 1) {
            currentIndexInternal = 0
            positionMillis = 0L
        }
        touch()
        return true
    }

    /** Appends each valid, non-duplicate item in order. Returns the number added. */
    fun enqueue(items: List<QueuedMediaItem>): Int = items.count { enqueue(it) }

    /**
     * Inserts [item] immediately after the current item so it will play next.
     * If the same identity already exists, it is moved to the next slot instead.
     */
    fun playNext(item: QueuedMediaItem): Boolean {
        val clean = item.sanitized()
        if (clean.id.isEmpty()) return false

        val existingIndex = itemsInternal.indexOfFirst { it.identity == clean.identity }
        if (itemsInternal.isEmpty()) {
            itemsInternal += clean
            currentIndexInternal = 0
            positionMillis = 0L
            touch()
            return true
        }

        if (existingIndex == currentIndexInternal) return false

        val targetAfterRemoval: Int
        if (existingIndex >= 0) {
            itemsInternal.removeAt(existingIndex)
            if (existingIndex < currentIndexInternal) {
                currentIndexInternal -= 1
            }
            targetAfterRemoval = currentIndexInternal + 1
        } else {
            targetAfterRemoval = currentIndexInternal + 1
        }

        itemsInternal.add(targetAfterRemoval.coerceAtMost(itemsInternal.size), clean)
        touch()
        return true
    }

    /** Inserts each item after the current one, preserving the given order. */
    fun playNext(items: List<QueuedMediaItem>): Int {
        var added = 0
        // Insert back-to-front so the first supplied item lands immediately next.
        for (item in items.asReversed()) {
            if (playNext(item)) added++
        }
        return added
    }

    /**
     * Moves the item at [fromIndex] so that it ends up at [toIndex].
     * The current item identity is preserved even when it is moved.
     */
    fun moveItem(fromIndex: Int, toIndex: Int): Boolean {
        if (fromIndex !in itemsInternal.indices) return false
        if (toIndex !in itemsInternal.indices) return false
        if (fromIndex == toIndex) return false

        val currentIdentity = currentItem?.identity
        val moved = itemsInternal.removeAt(fromIndex)
        itemsInternal.add(toIndex, moved)
        if (currentIdentity != null) {
            currentIndexInternal = itemsInternal.indexOfFirst { it.identity == currentIdentity }
                .coerceAtLeast(0)
        }
        touch()
        return true
    }

    /** Removes the first item whose [QueuedMediaItem.id] matches [itemId]. */
    fun removeItem(itemId: String): Boolean {
        val index = itemsInternal.indexOfFirst { it.id == itemId }
        if (index < 0) return false
        return removeAt(index)
    }

    /** Removes [item] by cross-source identity. */
    fun removeItem(item: QueuedMediaItem): Boolean {
        val index = itemsInternal.indexOfFirst { it.identity == item.identity }
        if (index < 0) return false
        return removeAt(index)
    }

    /**
     * Removes the item at [index]. If it was current, playback moves to the item
     * that follows it (or the new last item when the tail was removed).
     */
    fun removeAt(index: Int): Boolean {
        if (index !in itemsInternal.indices) return false
        val removed = itemsInternal.removeAt(index)
        historyInternal.removeAll { it.identity == removed.identity }

        if (itemsInternal.isEmpty()) {
            currentIndexInternal = 0
            positionMillis = 0L
        } else if (index < currentIndexInternal) {
            currentIndexInternal -= 1
        } else if (index == currentIndexInternal) {
            currentIndexInternal = currentIndexInternal.coerceAtMost(itemsInternal.lastIndex)
            positionMillis = 0L
        }
        touch()
        return true
    }

    /** Clears the queue and playback history. */
    fun clear() {
        itemsInternal.clear()
        historyInternal.clear()
        currentIndexInternal = 0
        positionMillis = 0L
        shuffleEnabled = false
        repeatMode = RepeatMode.OFF
        touch()
    }

    fun setRepeatMode(mode: RepeatMode): Boolean {
        if (repeatMode == mode) return false
        repeatMode = mode
        touch()
        return true
    }

    fun cycleRepeatMode(): RepeatMode {
        repeatMode = when (repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        touch()
        return repeatMode
    }

    /**
     * Enables or disables shuffle.
     *
     * Enabling uses [seed] for a deterministic Fisher-Yates shuffle when provided,
     * otherwise [Random.Default]. The currently playing item stays pinned at index 0
     * and [currentIndex] resets to 0. Disabling keeps the current order.
     */
    fun setShuffleEnabled(enabled: Boolean, seed: Long? = null): Boolean {
        if (!enabled) {
            if (!shuffleEnabled) return false
            shuffleEnabled = false
            touch()
            return true
        }
        shuffle(if (seed != null) Random(seed) else Random.Default)
        return true
    }

    /** Toggles shuffle using an optional deterministic [seed]. */
    fun toggleShuffle(seed: Long? = null): Boolean {
        return setShuffleEnabled(!shuffleEnabled, seed)
    }

    /**
     * Deterministic Fisher-Yates shuffle of every item except the current one.
     *
     * The current item is pinned at index 0. The remaining items are shuffled
     * with the standard descending Fisher-Yates loop
     * `for (i in last downTo 1) swap(i, random.nextInt(0, i + 1))`.
     */
    fun shuffle(seed: Long): Boolean = shuffle(Random(seed))

    fun shuffle(random: Random): Boolean {
        shuffleEnabled = true
        if (itemsInternal.isNotEmpty()) {
            val current = itemsInternal[currentIndexInternal]
            val rest = itemsInternal.filterIndexed { index, _ -> index != currentIndexInternal }.toMutableList()
            for (i in rest.lastIndex downTo 1) {
                val j = random.nextInt(0, i + 1)
                if (i != j) {
                    val tmp = rest[i]
                    rest[i] = rest[j]
                    rest[j] = tmp
                }
            }
            itemsInternal.clear()
            itemsInternal.add(current)
            itemsInternal.addAll(rest)
            currentIndexInternal = 0
        }
        touch()
        return true
    }

    /**
     * Advances playback.
     *
     * - [RepeatMode.ONE]: restarts the current item (history untouched).
     * - [RepeatMode.OFF]: moves to the next item; returns false at the tail.
     * - [RepeatMode.ALL]: wraps from the tail to index 0.
     */
    fun advance(): Boolean {
        val current = currentItem ?: return false
        when (repeatMode) {
            RepeatMode.ONE -> {
                positionMillis = 0L
                touch()
                return true
            }

            RepeatMode.OFF -> {
                if (currentIndexInternal >= itemsInternal.lastIndex) return false
            }

            RepeatMode.ALL -> Unit
        }

        val nextIndex = if (currentIndexInternal >= itemsInternal.lastIndex) {
            0
        } else {
            currentIndexInternal + 1
        }
        pushHistory(current)
        currentIndexInternal = nextIndex
        positionMillis = 0L
        touch()
        return true
    }

    /**
     * Returns to the most recent still-queued item on the history stack. If the
     * history is empty (or stale), falls back to the previous queue index.
     */
    fun previous(): Boolean {
        if (itemsInternal.isEmpty()) return false
        while (historyInternal.isNotEmpty()) {
            val candidate = historyInternal.removeAt(historyInternal.lastIndex)
            val index = itemsInternal.indexOfFirst { it.identity == candidate.identity }
            if (index >= 0) {
                currentIndexInternal = index
                positionMillis = 0L
                touch()
                return true
            }
        }
        if (currentIndexInternal > 0) {
            currentIndexInternal -= 1
            positionMillis = 0L
            touch()
            return true
        }
        return false
    }

    /** Jumps to [index], pushing the previously playing item onto the history stack. */
    fun playAt(index: Int): Boolean {
        if (index !in itemsInternal.indices) return false
        if (index == currentIndexInternal) return false
        currentItem?.let { pushHistory(it) }
        currentIndexInternal = index
        positionMillis = 0L
        touch()
        return true
    }

    /** Jumps to the first queued item with [itemId]; returns false if absent. */
    fun playItem(itemId: String): Boolean {
        val index = itemsInternal.indexOfFirst { it.id == itemId }
        if (index < 0) return false
        return playAt(index)
    }

    /**
     * Preview of the next items that will play, bounded by [limit].
     *
     * - [RepeatMode.ONE]: the current item repeats.
     * - [RepeatMode.ALL]: wraps around the queue, repeating if [limit] exceeds size.
     * - [RepeatMode.OFF]: stops at the end of the queue.
     */
    fun upNext(limit: Int = DEFAULT_UP_NEXT_LIMIT): List<QueuedMediaItem> {
        val current = currentItem ?: return emptyList()
        if (limit <= 0) return emptyList()
        return when (repeatMode) {
            RepeatMode.ONE -> listOf(current)
            RepeatMode.OFF -> itemsInternal.drop(currentIndexInternal + 1).take(limit)
            RepeatMode.ALL -> {
                val result = ArrayList<QueuedMediaItem>(limit)
                for (step in 1..limit) {
                    val index = (currentIndexInternal + step) % itemsInternal.size
                    result += itemsInternal[index]
                }
                result
            }
        }
    }

    /** Updates the playback position, clamped to the current item's duration when known. */
    fun seekTo(millis: Long): Boolean {
        val clamped = clampPosition(millis.coerceAtLeast(0L))
        if (clamped == positionMillis) return false
        positionMillis = clamped
        touch()
        return true
    }

    private fun clampPosition(millis: Long): Long {
        val safe = millis.coerceAtLeast(0L)
        val item = currentItem ?: return safe
        return if (item.durationMillis > 0L && !item.isLive) {
            safe.coerceAtMost(item.durationMillis)
        } else {
            safe
        }
    }

    private fun pushHistory(item: QueuedMediaItem) {
        historyInternal += item
        trimHistory()
    }

    private fun trimHistory() {
        if (maxHistorySize <= 0) {
            historyInternal.clear()
            return
        }
        while (historyInternal.size > maxHistorySize) {
            historyInternal.removeAt(0)
        }
    }

    private fun touch() {
        updatedAtMillis = clock()
    }

    companion object {
        const val SCHEMA_VERSION: Int = 1
        const val DEFAULT_MAX_HISTORY: Int = 100
        const val DEFAULT_UP_NEXT_LIMIT: Int = 5

        private val queueJson: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            isLenient = true
        }

        /** Decodes JSON into a queue, or returns null when the payload is blank/corrupt. */
        fun fromJsonOrNull(
            jsonText: String?,
            clock: () -> Long = { System.currentTimeMillis() },
            maxHistorySize: Int = DEFAULT_MAX_HISTORY,
        ): UniversalMediaQueue? {
            if (jsonText.isNullOrBlank()) return null
            return runCatching {
                val state = queueJson.decodeFromString<UniversalMediaQueueState>(jsonText)
                UniversalMediaQueue(
                    initialState = state,
                    clock = clock,
                    maxHistorySize = maxHistorySize,
                )
            }.getOrNull()
        }

        /** Decodes JSON into a queue, falling back to an empty queue on corrupt input. */
        fun fromJson(
            jsonText: String?,
            clock: () -> Long = { System.currentTimeMillis() },
            maxHistorySize: Int = DEFAULT_MAX_HISTORY,
        ): UniversalMediaQueue = fromJsonOrNull(jsonText, clock, maxHistorySize)
            ?: UniversalMediaQueue(clock = clock, maxHistorySize = maxHistorySize)
    }
}
