package com.bloodaura.workspace.media

import kotlinx.serialization.json.Json
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalMediaQueueTest {

    private var now = 10_000L

    private fun queue(): UniversalMediaQueue = UniversalMediaQueue(clock = { now })

    private fun item(
        id: String,
        source: MediaSource = MediaSource.LOCAL_VIDEO,
        title: String = "Title $id",
        durationMillis: Long = 120_000L,
        mediaId: String = "media-$id",
        isLive: Boolean = false,
        streamUrl: String? = null,
    ): QueuedMediaItem = QueuedMediaItem(
        id = id,
        title = title,
        source = source,
        mediaId = mediaId,
        durationMillis = durationMillis,
        isLive = isLive,
        streamUrl = streamUrl,
    )

    private fun queueWith(count: Int, source: MediaSource = MediaSource.LOCAL_VIDEO): UniversalMediaQueue {
        val q = queue()
        for (i in 1..count) {
            assertTrue(q.enqueue(item("$i", source = source)))
        }
        return q
    }

    @Test
    fun initialState_isEmptyWithSaneDefaults() {
        val q = queue()
        assertTrue(q.isEmpty)
        assertFalse(q.isNotEmpty)
        assertEquals(0, q.size)
        assertEquals(0, q.currentIndex)
        assertNull(q.currentItem)
        assertTrue(q.items.isEmpty())
        assertTrue(q.history.isEmpty())
        assertEquals(RepeatMode.OFF, q.repeatMode)
        assertFalse(q.shuffleEnabled)
        assertEquals(0L, q.positionMillis)
        assertFalse(q.canGoPrevious)
        assertFalse(q.canAdvance)
        assertFalse(q.advance())
        assertFalse(q.previous())
        assertTrue(q.upNext().isEmpty())
    }

    @Test
    fun enqueue_unifiesAllFiveSourcesInOrder() {
        val q = queue()
        val sources = listOf(
            MediaSource.PLEX,
            MediaSource.JELLYFIN,
            MediaSource.YOUTUBE,
            MediaSource.SPOTIFY,
            MediaSource.LOCAL_VIDEO,
        )
        sources.forEachIndexed { index, source ->
            assertTrue(q.enqueue(item("id$index", source = source)))
        }

        assertEquals(5, q.size)
        assertEquals(sources, q.items.map { it.source })
        assertEquals(sources.map { "id${sources.indexOf(it)}" }, q.items.map { it.id })
        assertEquals(q.items.first(), q.currentItem)
        assertEquals(0, q.currentIndex)
        assertEquals(now, q.updatedAtMillis)
    }

    @Test
    fun enqueue_rejectsDuplicatesByIdentityButAllowsSameIdAcrossSources() {
        val q = queue()
        assertTrue(q.enqueue(item("same", source = MediaSource.PLEX)))
        assertFalse(q.enqueue(item("same", source = MediaSource.PLEX)))
        assertTrue(q.enqueue(item("same", source = MediaSource.YOUTUBE)))
        assertTrue(q.enqueue(item("same", source = MediaSource.SPOTIFY)))
        assertEquals(3, q.size)
        assertEquals(MediaSource.PLEX, q.items[0].source)
        assertEquals(MediaSource.YOUTUBE, q.items[1].source)
        assertEquals(MediaSource.SPOTIFY, q.items[2].source)
    }

    @Test
    fun enqueue_sanitizesItemsAndIgnoresBlankIds() {
        val q = queue()
        assertFalse(q.enqueue(item("   ")))
        assertFalse(q.enqueue(item("")))
        assertTrue(
            q.enqueue(
                QueuedMediaItem(
                    id = " ok ",
                    title = "   ",
                    source = MediaSource.PLEX,
                    durationMillis = -50L,
                    streamUrl = "  ",
                    artworkUrl = " https://img ",
                    subtitle = "",
                    addedAtMillis = -1L,
                    tags = listOf(" 4k ", "", "4k", "hdr"),
                ),
            ),
        )
        val stored = q.currentItem!!
        assertEquals("ok", stored.id)
        assertEquals("Untitled", stored.title)
        assertEquals(0L, stored.durationMillis)
        assertNull(stored.streamUrl)
        assertEquals("https://img", stored.artworkUrl)
        assertNull(stored.subtitle)
        assertEquals(0L, stored.addedAtMillis)
        assertEquals(listOf("4k", "hdr"), stored.tags)
    }

    @Test
    fun enqueue_bulkCountsOnlyNewValidItems() {
        val q = queue()
        val added = q.enqueue(
            listOf(
                item("1"),
                item("2"),
                item("1"),
                item("   "),
                item("3"),
            ),
        )
        assertEquals(3, added)
        assertEquals(listOf("1", "2", "3"), q.items.map { it.id })
    }

    @Test
    fun playNext_insertsImmediatelyAfterCurrentAndKeepsCurrent() {
        val q = queueWith(3) // [1,2,3], current 1
        assertTrue(q.playNext(item("9")))
        assertEquals(listOf("1", "9", "2", "3"), q.items.map { it.id })
        assertEquals(0, q.currentIndex)
        assertEquals("1", q.currentItem!!.id)
    }

    @Test
    fun playNext_movesExistingItemFromAfterCurrent() {
        val q = queueWith(4) // [1,2,3,4], current 1
        assertTrue(q.playNext(item("4")))
        assertEquals(listOf("1", "4", "2", "3"), q.items.map { it.id })
        assertEquals(0, q.currentIndex)
        assertEquals("1", q.currentItem!!.id)
    }

    @Test
    fun playNext_movesExistingItemFromBeforeCurrentAndKeepsCurrent() {
        val q = queueWith(4)
        assertTrue(q.advance()) // current 2, items [1,2,3,4]
        assertTrue(q.playNext(item("1")))
        assertEquals(listOf("2", "1", "3", "4"), q.items.map { it.id })
        assertEquals(0, q.currentIndex)
        assertEquals("2", q.currentItem!!.id)
    }

    @Test
    fun playNext_onCurrentReturnsFalse() {
        val q = queueWith(2)
        assertFalse(q.playNext(item("1")))
        assertEquals(listOf("1", "2"), q.items.map { it.id })
        assertEquals(0, q.currentIndex)
    }

    @Test
    fun playNext_onEmptyStartsQueueAndBulkPreservesOrder() {
        val empty = queue()
        assertTrue(empty.playNext(item("a")))
        assertEquals(listOf("a"), empty.items.map { it.id })
        assertEquals(0, empty.currentIndex)

        val q = queueWith(2) // [1,2], current 1
        assertEquals(2, q.playNext(listOf(item("a"), item("b"))))
        assertEquals(listOf("1", "a", "b", "2"), q.items.map { it.id })
        assertEquals(0, q.currentIndex)
        assertEquals("1", q.currentItem!!.id)
    }

    @Test
    fun moveItem_reordersAndPreservesCurrentIdentity() {
        val q = queueWith(4) // current 1 at 0
        assertTrue(q.moveItem(3, 1))
        assertEquals(listOf("1", "4", "2", "3"), q.items.map { it.id })
        assertEquals(0, q.currentIndex)
        assertEquals("1", q.currentItem!!.id)

        assertTrue(q.moveItem(0, 2))
        assertEquals(listOf("4", "2", "1", "3"), q.items.map { it.id })
        assertEquals(2, q.currentIndex)
        assertEquals("1", q.currentItem!!.id)

        assertFalse(q.moveItem(0, 0))
        assertFalse(q.moveItem(-1, 1))
        assertFalse(q.moveItem(1, 99))
        assertFalse(q.moveItem(5, 0))
    }

    @Test
    fun removeItem_adjustsCurrentForRemovalBeforeAndAfter() {
        val q = queueWith(4)
        assertTrue(q.advance()) // current 2 at index 1
        assertTrue(q.advance()) // current 3 at index 2, history [1,2]

        assertTrue(q.removeItem("1")) // before current
        assertEquals(listOf("2", "3", "4"), q.items.map { it.id })
        assertEquals(1, q.currentIndex)
        assertEquals("3", q.currentItem!!.id)
        assertEquals(listOf("2"), q.history.map { it.id })

        assertTrue(q.removeItem("4")) // after current
        assertEquals(listOf("2", "3"), q.items.map { it.id })
        assertEquals(1, q.currentIndex)
        assertEquals("3", q.currentItem!!.id)
    }

    @Test
    fun removeCurrent_advancesToNextOrClampsToTailAndClearsPosition() {
        val q = queueWith(3)
        assertTrue(q.advance()) // current 2
        assertTrue(q.seekTo(30_000L))
        assertEquals(30_000L, q.positionMillis)

        assertTrue(q.removeAt(1)) // remove current 2 -> 3 takes its slot
        assertEquals(listOf("1", "3"), q.items.map { it.id })
        assertEquals(1, q.currentIndex)
        assertEquals("3", q.currentItem!!.id)
        assertEquals(0L, q.positionMillis)

        assertTrue(q.removeAt(1)) // remove tail current 3 -> clamps to 1
        assertEquals(listOf("1"), q.items.map { it.id })
        assertEquals(0, q.currentIndex)
        assertEquals("1", q.currentItem!!.id)

        assertTrue(q.removeItem("1"))
        assertTrue(q.isEmpty)
        assertEquals(0, q.currentIndex)
        assertNull(q.currentItem)
        assertFalse(q.removeAt(0))
        assertFalse(q.removeItem("missing"))
    }

    @Test
    fun removeItem_byItemObjectUsesSourceIdentity() {
        val q = queue()
        q.enqueue(item("same", source = MediaSource.PLEX))
        q.enqueue(item("same", source = MediaSource.SPOTIFY))
        assertTrue(q.removeItem(item("same", source = MediaSource.SPOTIFY)))
        assertEquals(1, q.size)
        assertEquals(MediaSource.PLEX, q.items.single().source)
    }

    @Test
    fun clear_resetsQueueHistoryModesAndPosition() {
        val q = queueWith(3)
        q.setRepeatMode(RepeatMode.ALL)
        q.setShuffleEnabled(true, seed = 7L)
        q.advance()
        q.seekTo(5_000L)
        q.clear()
        assertTrue(q.isEmpty)
        assertTrue(q.history.isEmpty())
        assertEquals(0, q.currentIndex)
        assertEquals(0L, q.positionMillis)
        assertEquals(RepeatMode.OFF, q.repeatMode)
        assertFalse(q.shuffleEnabled)
    }

    @Test
    fun advance_repeatOffStopsAtTail() {
        val q = queueWith(3)
        assertTrue(q.canAdvance)
        assertTrue(q.advance())
        assertEquals("2", q.currentItem!!.id)
        assertTrue(q.advance())
        assertEquals("3", q.currentItem!!.id)
        assertEquals(listOf("1", "2"), q.history.map { it.id })
        assertFalse(q.canAdvance)
        assertFalse(q.advance())
        assertEquals("3", q.currentItem!!.id)
        assertEquals(2, q.currentIndex)
        assertEquals(listOf("1", "2"), q.history.map { it.id })
    }

    @Test
    fun advance_repeatAllWrapsAndRecordsHistory() {
        val q = queueWith(2)
        q.setRepeatMode(RepeatMode.ALL)
        assertTrue(q.advance())
        assertEquals("2", q.currentItem!!.id)
        assertTrue(q.advance())
        assertEquals("1", q.currentItem!!.id)
        assertEquals(0, q.currentIndex)
        assertEquals(listOf("1", "2"), q.history.map { it.id })
        assertTrue(q.canAdvance)
    }

    @Test
    fun advance_repeatOneRestartsCurrentWithoutHistory() {
        val q = queueWith(2)
        q.setRepeatMode(RepeatMode.ONE)
        q.seekTo(25_000L)
        assertTrue(q.advance())
        assertEquals("1", q.currentItem!!.id)
        assertEquals(0, q.currentIndex)
        assertEquals(0L, q.positionMillis)
        assertTrue(q.history.isEmpty())
        assertTrue(q.advance())
        assertTrue(q.history.isEmpty())
    }

    @Test
    fun advance_emptyQueueReturnsFalse() {
        val q = queue()
        assertFalse(q.advance())
        assertFalse(q.previous())
    }

    @Test
    fun previous_popsHistoryStackAndFallsBackToPreviousIndex() {
        val q = queueWith(4)
        q.advance() // 2, history [1]
        q.advance() // 3, history [1, 2]

        assertTrue(q.previous())
        assertEquals("2", q.currentItem!!.id)
        assertEquals(listOf("1"), q.history.map { it.id })

        assertTrue(q.previous())
        assertEquals("1", q.currentItem!!.id)
        assertTrue(q.history.isEmpty())
        assertEquals(0L, q.positionMillis)

        assertFalse(q.previous())
        assertEquals("1", q.currentItem!!.id)

        // No history fallback: stepping back by index still works.
        val fallback = UniversalMediaQueue(
            initialState = UniversalMediaQueueState(
                items = listOf(item("1"), item("2"), item("3")),
                currentIndex = 2,
            ),
            clock = { now },
        )
        assertTrue(fallback.previous())
        assertEquals("2", fallback.currentItem!!.id)
        assertTrue(fallback.previous())
        assertEquals("1", fallback.currentItem!!.id)
        assertFalse(fallback.previous())
    }

    @Test
    fun previous_skipsHistoryEntriesRemovedFromQueue() {
        val q = queueWith(3)
        q.advance() // 2, history [1]
        q.advance() // 3, history [1, 2]
        assertTrue(q.removeItem("2"))
        assertTrue(q.previous())
        assertEquals("1", q.currentItem!!.id)
        assertTrue(q.history.isEmpty())
    }

    @Test
    fun previous_respectsMaxHistorySize() {
        val q = UniversalMediaQueue(clock = { now }, maxHistorySize = 2)
        for (i in 1..5) q.enqueue(item("$i"))
        repeat(5) { q.advance() }
        assertEquals(listOf("3", "4"), q.history.map { it.id })
    }

    @Test
    fun shuffle_pinsCurrentAtZeroAndIsDeterministicForSeed() {
        val first = queueWith(6)
        first.advance()
        first.advance() // current = 3
        val currentBefore = first.currentItem!!
        first.seekTo(42_000L)

        val second = queueWith(6)
        second.advance()
        second.advance()
        second.seekTo(42_000L)

        first.setShuffleEnabled(true, seed = 1234L)
        second.setShuffleEnabled(true, seed = 1234L)

        assertTrue(first.shuffleEnabled)
        assertEquals(0, first.currentIndex)
        assertEquals(currentBefore.identity, first.currentItem!!.identity)
        assertEquals(42_000L, first.positionMillis)
        assertEquals(first.items, second.items)
        assertEquals(first.items.first(), currentBefore)
        assertEquals(first.items.map { it.id }.toSet(), setOf("1", "2", "3", "4", "5", "6"))
    }

    @Test
    fun shuffle_matchesReferenceFisherYatesOnRemainingItems() {
        val q = queueWith(7)
        q.advance() // current = 2
        val pinned = q.currentItem!!
        val restBefore = q.items.filter { it.identity != pinned.identity }

        val seed = 9_876_543L
        q.shuffle(seed)

        val expectedRest = restBefore.toMutableList()
        val rng = Random(seed)
        for (i in expectedRest.lastIndex downTo 1) {
            val j = rng.nextInt(0, i + 1)
            val tmp = expectedRest[i]
            expectedRest[i] = expectedRest[j]
            expectedRest[j] = tmp
        }

        assertEquals(pinned, q.items.first())
        assertEquals(expectedRest, q.items.drop(1))
        assertEquals(0, q.currentIndex)
        assertTrue(q.shuffleEnabled)
    }

    @Test
    fun shuffle_differentSeedsCanProduceDifferentOrders() {
        val orders = (1L..20L).map { seed ->
            val q = queueWith(10)
            q.shuffle(seed)
            q.items.map { it.id }
        }.toSet()
        assertTrue(orders.size > 1)
    }

    @Test
    fun shuffle_emptyAndSingleItemQueuesAreSafe() {
        val empty = queue()
        empty.shuffle(5L)
        assertTrue(empty.shuffleEnabled)
        assertTrue(empty.isEmpty)

        val single = queueWith(1)
        single.shuffle(5L)
        assertEquals(listOf("1"), single.items.map { it.id })
        assertEquals(0, single.currentIndex)
        assertTrue(single.shuffleEnabled)
    }

    @Test
    fun shuffle_currentAlwaysPinnedAtZeroEvenAtTail() {
        val q = queueWith(4)
        repeat(3) { q.advance() } // current = 4 at tail
        q.shuffle(77L)
        assertEquals("4", q.currentItem!!.id)
        assertEquals(0, q.currentIndex)
        assertEquals(listOf("1", "2", "3"), q.items.drop(1).map { it.id }.sorted())
    }

    @Test
    fun setShuffleEnabled_disableKeepsCurrentOrderAndToggleWorks() {
        val q = queueWith(5)
        q.shuffle(11L)
        val shuffled = q.items
        assertTrue(q.setShuffleEnabled(false))
        assertFalse(q.shuffleEnabled)
        assertEquals(shuffled, q.items)
        assertFalse(q.setShuffleEnabled(false))
        assertTrue(q.toggleShuffle(22L))
        assertTrue(q.shuffleEnabled)
        assertTrue(q.toggleShuffle())
        assertFalse(q.shuffleEnabled)
    }

    @Test
    fun upNext_repeatOffReturnsSliceAfterCurrent() {
        val q = queueWith(5)
        assertEquals(listOf("2", "3", "4"), q.upNext(3).map { it.id })
        assertEquals(listOf("2", "3", "4", "5"), q.upNext().map { it.id })
        assertTrue(q.upNext(0).isEmpty())
        assertTrue(q.upNext(-2).isEmpty())

        q.advance()
        q.advance()
        q.advance() // current 4
        assertEquals(listOf("5"), q.upNext(3).map { it.id })
        q.advance() // current 5 at tail
        assertTrue(q.upNext(3).isEmpty())
    }

    @Test
    fun upNext_repeatAllWrapsAroundAndCanRepeatForLongLimits() {
        val q = queueWith(3)
        q.setRepeatMode(RepeatMode.ALL)
        q.advance() // current 2
        assertEquals(listOf("3", "1", "2", "3"), q.upNext(4).map { it.id })
    }

    @Test
    fun upNext_repeatOneShowsCurrentAndEmptyQueueReturnsEmpty() {
        val q = queueWith(3)
        q.setRepeatMode(RepeatMode.ONE)
        assertEquals(listOf("1"), q.upNext(4).map { it.id })
        assertTrue(queue().upNext(4).isEmpty())
    }

    @Test
    fun playAt_andPlayItem_jumpAndPushHistory() {
        val q = queueWith(4)
        q.seekTo(15_000L)
        assertTrue(q.playAt(2))
        assertEquals("3", q.currentItem!!.id)
        assertEquals(2, q.currentIndex)
        assertEquals(0L, q.positionMillis)
        assertEquals(listOf("1"), q.history.map { it.id })

        assertTrue(q.playItem("4"))
        assertEquals("4", q.currentItem!!.id)
        assertEquals(listOf("1", "3"), q.history.map { it.id })
        assertFalse(q.playItem("4"))
        assertFalse(q.playItem("missing"))
        assertFalse(q.playAt(99))
        assertFalse(q.playAt(-1))
        assertFalse(q.playAt(3)) // current index
    }

    @Test
    fun seekTo_clampsToDurationAndIgnoresLiveDurations() {
        val q = queue()
        q.enqueue(item("vod", durationMillis = 60_000L))
        assertFalse(q.seekTo(-500L)) // already 0
        assertTrue(q.seekTo(30_000L))
        assertEquals(30_000L, q.positionMillis)
        assertTrue(q.seekTo(90_000L))
        assertEquals(60_000L, q.positionMillis)
        assertFalse(q.seekTo(60_000L))

        val live = queue()
        live.enqueue(item("live", durationMillis = 0L, isLive = true))
        assertTrue(live.seekTo(999_000L))
        assertEquals(999_000L, live.positionMillis)
    }

    @Test
    fun repeatMode_cycleAndSetReturnValue() {
        val q = queue()
        assertFalse(q.setRepeatMode(RepeatMode.OFF))
        assertTrue(q.setRepeatMode(RepeatMode.ONE))
        assertEquals(RepeatMode.ONE, q.repeatMode)
        assertFalse(q.setRepeatMode(RepeatMode.ONE))
        assertEquals(RepeatMode.OFF, q.cycleRepeatMode())
        assertEquals(RepeatMode.ALL, q.cycleRepeatMode())
        assertEquals(RepeatMode.ONE, q.cycleRepeatMode())
    }

    @Test
    fun jsonPersistence_roundTripsEverything() {
        val q = queue()
        q.enqueue(
            QueuedMediaItem(
                id = "plex-1",
                title = " Dune ",
                source = MediaSource.PLEX,
                mediaId = "42",
                durationMillis = 9_000_000L,
                streamUrl = "https://plex.local/stream/42",
                artworkUrl = "https://plex.local/art/42",
                subtitle = "Part One",
                addedAtMillis = 1_234L,
                tags = listOf("4k", "hdr"),
            ),
        )
        q.enqueue(item("yt-1", source = MediaSource.YOUTUBE))
        q.enqueue(item("sp-1", source = MediaSource.SPOTIFY))
        q.enqueue(item("jf-1", source = MediaSource.JELLYFIN))
        q.advance()
        q.setRepeatMode(RepeatMode.ALL)
        q.shuffle(555L)
        q.seekTo(12_345L)
        val expected = q.snapshot()
        val jsonText = q.toJson()

        var restoredClock = 0L
        val restored = UniversalMediaQueue.fromJsonOrNull(jsonText, clock = { restoredClock })
        assertNotNull(restored)
        restored!!
        assertEquals(expected, restored.snapshot())
        assertEquals(4, restored.size)
        assertEquals("yt-1", restored.items.first().id)
        val plexItem = restored.items.first { it.id == "plex-1" }
        assertEquals("Dune", plexItem.title)
        assertEquals(MediaSource.PLEX, plexItem.source)
        assertEquals(RepeatMode.ALL, restored.repeatMode)
        assertTrue(restored.shuffleEnabled)
        assertEquals(12_345L, restored.positionMillis)
        assertEquals(expected.history, restored.history)

        // Restored queue remains fully functional.
        restoredClock = now
        val beforeIds = restored.items.map { it.id }
        assertTrue(restored.advance())
        assertEquals(expected.history.size + 1, restored.history.size)
        assertEquals(beforeIds.size, restored.size)
        assertEquals(now, restored.updatedAtMillis)
    }

    @Test
    fun jsonPersistence_serializesRepeatModeAndSchemaVersion() {
        val q = queue()
        q.enqueue(item("1", source = MediaSource.SPOTIFY))
        q.setRepeatMode(RepeatMode.ONE)
        q.shuffle(1L)
        val raw = Json.parseToJsonElement(q.toJson())
        val obj = raw as kotlinx.serialization.json.JsonObject
        assertEquals("1", obj["schemaVersion"].toString())
        assertEquals("\"ONE\"", obj["repeatMode"].toString())
        assertEquals("true", obj["shuffleEnabled"].toString())
    }

    @Test
    fun jsonPersistence_corruptOrBlankReturnsNullAndFromJsonFallsBackToEmpty() {
        assertNull(UniversalMediaQueue.fromJsonOrNull(null))
        assertNull(UniversalMediaQueue.fromJsonOrNull(""))
        assertNull(UniversalMediaQueue.fromJsonOrNull("   "))
        assertNull(UniversalMediaQueue.fromJsonOrNull("{not valid json"))
        assertNull(UniversalMediaQueue.fromJsonOrNull("{\"items\":\"wrong\"}"))

        val fallback = UniversalMediaQueue.fromJson("nonsense", clock = { 77L })
        assertTrue(fallback.isEmpty)
        assertEquals(0, fallback.size)
        assertEquals(77L, fallback.updatedAtMillis)
        assertNull(fallback.currentItem)
    }

    @Test
    fun jsonPersistence_ignoresUnknownKeysAndSanitizesLoadedState() {
        val raw = """
            {
              "schemaVersion": 1,
              "items": [
                {"id": "a", "title": " A ", "source": "PLEX", "durationMillis": -10},
                {"id": "a", "title": "Duplicate", "source": "PLEX"},
                {"id": " ", "title": "Blank", "source": "SPOTIFY"},
                {"id": "b", "title": " B ", "source": "SPOTIFY", "futureField": true}
              ],
              "currentIndex": 99,
              "repeatMode": "ALL",
              "shuffleEnabled": false,
              "history": [
                {"id": "a", "title": "A", "source": "PLEX"},
                {"id": "a", "title": "A", "source": "PLEX"}
              ],
              "positionMillis": -5,
              "updatedAtMillis": 500,
              "unknownRoot": "ignored"
            }
        """.trimIndent()

        val q = UniversalMediaQueue.fromJsonOrNull(raw)
        assertNotNull(q)
        q!!
        assertEquals(listOf("a", "b"), q.items.map { it.id })
        assertEquals("A", q.items[0].title)
        assertEquals(1, q.currentIndex)
        assertEquals("b", q.currentItem!!.id)
        assertEquals(RepeatMode.ALL, q.repeatMode)
        assertEquals(listOf("a"), q.history.map { it.id })
        assertEquals(0L, q.positionMillis)
        assertEquals(500L, q.updatedAtMillis)
    }

    @Test
    fun constructor_sanitizesInvalidInitialState() {
        val initial = UniversalMediaQueueState(
            items = listOf(
                item("1"),
                item("1"),
                item("2"),
            ),
            currentIndex = -4,
            history = listOf(item("1"), item("1"), item("2")),
            positionMillis = -100L,
            updatedAtMillis = 99L,
        )
        val q = UniversalMediaQueue(initialState = initial, clock = { 123L })
        assertEquals(listOf("1", "2"), q.items.map { it.id })
        assertEquals(0, q.currentIndex)
        assertEquals(listOf("1", "2"), q.history.map { it.id })
        assertEquals(0L, q.positionMillis)
        assertEquals(99L, q.updatedAtMillis)
        assertEquals(UniversalMediaQueue.SCHEMA_VERSION, q.snapshot().schemaVersion)
    }

    @Test
    fun mediaSource_metadataReflectsVideoAndAudioCapabilities() {
        assertTrue(MediaSource.PLEX.isVideo)
        assertTrue(MediaSource.JELLYFIN.isVideo)
        assertTrue(MediaSource.YOUTUBE.isVideo)
        assertTrue(MediaSource.LOCAL_VIDEO.isVideo)
        assertFalse(MediaSource.SPOTIFY.isVideo)
        assertTrue(MediaSource.SPOTIFY.isAudioOnly)
        assertEquals("Plex", MediaSource.PLEX.displayName)
        assertEquals("Jellyfin", MediaSource.JELLYFIN.displayName)
        assertEquals("YouTube", MediaSource.YOUTUBE.displayName)
        assertEquals("Spotify", MediaSource.SPOTIFY.displayName)
        assertEquals("Local Videos", MediaSource.LOCAL_VIDEO.displayName)
    }
}
