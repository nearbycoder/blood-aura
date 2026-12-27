package com.bloodaura.workspace.media

import com.bloodaura.core.hardware.AuraHardwareProfile
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class SportsMultiviewEngineTest {

    private fun feed(
        id: String,
        title: String = "Game $id",
        league: String = "League",
        score: String = "0-0",
        live: Boolean = true,
        solo: Boolean = false,
        muted: Boolean = true,
        slot: Int = 0,
    ) = LiveFeedTile(
        id = id,
        title = title,
        league = league,
        streamUrl = "https://stream.example/$id",
        scoreline = score,
        isLive = live,
        audioSolo = solo,
        muted = muted,
        slotIndex = slot,
    )

    private fun sixFeeds(): List<LiveFeedTile> = listOf(
        feed("lal-bos", "Lakers vs Celtics", "NBA", "101-99"),
        feed("kc-buf", "Chiefs vs Bills", "NFL", "24-21"),
        feed("nyy-bos", "Yankees vs Red Sox", "MLB", "5-3"),
        feed("ars-che", "Arsenal vs Chelsea", "EPL", "2-1"),
        feed("gsw-den", "Warriors vs Nuggets", "NBA", "88-84"),
        feed("tb-tor", "Lightning vs Maple Leafs", "NHL", "3-2"),
    )

    // ── Model & enum contracts ───────────────────────────────────────────────

    @Test
    fun layoutMetadata_matchesSlotCapacityAndHeroFlags() {
        assertEquals(4, MultiviewLayout.QUAD_2X2.slotCount)
        assertFalse(MultiviewLayout.QUAD_2X2.isHeroLayout)
        assertEquals(4, MultiviewLayout.HERO_PLUS_3.slotCount)
        assertTrue(MultiviewLayout.HERO_PLUS_3.isHeroLayout)
        assertEquals(6, MultiviewLayout.HERO_PLUS_5.slotCount)
        assertTrue(MultiviewLayout.HERO_PLUS_5.isHeroLayout)
        assertEquals(2, MultiviewLayout.SIDE_BY_SIDE_2.slotCount)
        assertFalse(MultiviewLayout.SIDE_BY_SIDE_2.isHeroLayout)
        assertEquals(4, MultiviewLayout.entries.size)
        MultiviewLayout.entries.forEach { layout ->
            assertEquals(layout.slotCount, layout.maxFeeds)
            assertTrue(layout.label.isNotBlank())
            assertTrue(layout.wire.isNotBlank())
            assertEquals(layout, MultiviewLayout.fromWire(layout.wire))
            assertEquals(layout, MultiviewLayout.fromWire(layout.name))
            assertEquals(layout, MultiviewLayout.fromWire(" ${layout.wire.uppercase()} "))
        }
        assertEquals(MultiviewLayout.QUAD_2X2, MultiviewLayout.fromWire("quad"))
        assertEquals(MultiviewLayout.QUAD_2X2, MultiviewLayout.fromWire("2x2"))
        assertEquals(MultiviewLayout.SIDE_BY_SIDE_2, MultiviewLayout.fromWire("side-by-side"))
        assertEquals(MultiviewLayout.SIDE_BY_SIDE_2, MultiviewLayout.fromWire("sbs"))
        assertEquals(MultiviewLayout.HERO_PLUS_3, MultiviewLayout.fromWire("hero plus 3"))
        assertEquals(MultiviewLayout.HERO_PLUS_5, MultiviewLayout.fromWire("hero-plus-5"))
        assertNull(MultiviewLayout.fromWire(null))
        assertNull(MultiviewLayout.fromWire("   "))
        assertNull(MultiviewLayout.fromWire("carousel"))
    }

    @Test
    fun liveFeedTile_derivedFlagsAndDefaults() {
        val tile = feed("a", score = "1-0", solo = true, muted = false, slot = 2)
        assertTrue(tile.isAudible)
        assertTrue(tile.hasScore)
        assertFalse(tile.isBenched)
        assertEquals(2, tile.slotIndex)
        val mutedSolo = tile.copy(muted = true)
        assertFalse(mutedSolo.isAudible)
        assertFalse(tile.copy(scoreline = " ").hasScore)
        assertTrue(tile.copy(slotIndex = -1).isBenched)
        val defaulted = LiveFeedTile(id = "x", title = "X")
        assertTrue(defaulted.isLive)
        assertTrue(defaulted.muted)
        assertFalse(defaulted.audioSolo)
        assertEquals("", defaulted.scoreline)
        assertEquals(0, defaulted.slotIndex)
        assertEquals("https://stream.example/a", tile.streamUrl)
        assertEquals("NBA", tile.copy(league = "NBA").league)
    }

    // ── Initial state ────────────────────────────────────────────────────────

    @Test
    fun initialState_emptyWallHasNoPosesSoloOrTicker() {
        val engine = SportsMultiviewEngine(nowMillis = { 1_234L })
        val state = engine.state.value
        assertEquals(MultiviewLayout.QUAD_2X2, state.layout)
        assertTrue(state.tiles.isEmpty())
        assertTrue(state.benchedTiles.isEmpty())
        assertTrue(state.allTiles.isEmpty())
        assertTrue(state.tilePoses.isEmpty())
        assertNull(state.heroFeedId)
        assertNull(state.heroTile)
        assertNull(state.audioSoloFeedId)
        assertNull(state.audioSoloTile)
        assertNull(state.gazeFocusedFeedId)
        assertFalse(state.hasAudioSolo)
        assertEquals(MultiviewGeometry.DEFAULT_VIEWING_DISTANCE_METERS, state.viewingDistanceMeters, 0.0001f)
        assertEquals(70f, state.canvasFovDeg, 0.0001f)
        assertEquals(0, state.tileCount)
        assertEquals(0, state.liveCount)
        assertEquals(4, state.maxSlots)
        assertFalse(state.allTilesFullyInFov)
        assertFalse(state.allTilesInComfortCone)
        assertNull(state.tileById("missing"))
        assertNull(state.poseFor("missing"))
        assertNull(state.poseAtSlot(0))
        assertFalse(state.scoreTicker.isPinned)
        assertFalse(state.scoreTicker.isVisible)
        assertFalse(state.scoreTicker.hasEntries)
        assertNull(state.scoreTicker.activeEntry)
        assertNull(state.scoreTicker.activeFeedId)
        assertEquals(0, state.scoreTicker.pinnedCount)
        assertTrue(state.scoreTicker.entries.isEmpty())
        assertEquals(0L, state.revision)
        assertEquals(1_234L, state.updatedAtMillis)
        assertEquals(state, engine.current)
    }

    @Test
    fun initialFeeds_assignSlotsEnforceSingleSoloAndBuildTicker() {
        val feeds = listOf(
            feed("a", score = "10-7", solo = true, muted = false),
            feed("b", score = "2-1", solo = true, muted = false),
            feed("c", score = "0-0"),
            feed("d", score = "3-3"),
        )
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = feeds,
            initialViewingDistanceMeters = 2.8f,
            nowMillis = { 500L },
        )
        val state = engine.state.value
        assertEquals(listOf("a", "b", "c", "d"), state.tiles.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), state.tiles.map { it.slotIndex })
        assertEquals("b", state.audioSoloFeedId)
        assertEquals("a", state.heroFeedId)
        assertEquals("a", state.heroTile?.id)
        assertEquals("b", state.audioSoloTile?.id)
        assertTrue(state.tiles[1].audioSolo)
        assertFalse(state.tiles[1].muted)
        state.tiles.filterIndexed { index, _ -> index != 1 }.forEach { tile ->
            assertFalse(tile.audioSolo)
            assertTrue(tile.muted)
            assertFalse(tile.isAudible)
        }
        assertEquals(1, state.allTiles.count { it.isAudible })
        assertEquals(feeds.size, state.tilePoses.size)
        assertEquals(listOf("a", "b", "c", "d"), state.tilePoses.map { it.feedId })
        assertEquals(2.8f, state.viewingDistanceMeters, 0.0001f)
        assertEquals(0L, state.revision)
        assertEquals(500L, state.updatedAtMillis)
        assertEquals(4, state.liveCount)
        assertEquals(listOf("a", "b", "c", "d"), state.scoreTicker.entries.map { it.feedId })
        assertEquals("10-7", state.scoreTicker.entryFor("a")?.scoreline)
        assertEquals("a", state.scoreTicker.activeFeedId)
        assertTrue(state.allTilesFullyInFov)
        assertTrue(state.allTilesInComfortCone)
    }

    @Test
    fun initialFeeds_moreThanSixTruncatedAndDistanceClamped() {
        val feeds = (1..8).map { feed("f$it") }
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.HERO_PLUS_5,
            initialFeeds = feeds,
            initialViewingDistanceMeters = 99f,
        )
        val state = engine.state.value
        assertEquals(6, state.tiles.size)
        assertEquals(listOf("f1", "f2", "f3", "f4", "f5", "f6"), state.tiles.map { it.id })
        assertTrue(state.benchedTiles.isEmpty())
        assertEquals(6, state.scoreTicker.entries.size)
        assertEquals(MultiviewGeometry.MAX_VIEWING_DISTANCE_METERS, state.viewingDistanceMeters, 0.0001f)
        val negative = SportsMultiviewEngine(initialViewingDistanceMeters = -3f)
        assertEquals(MultiviewGeometry.MIN_VIEWING_DISTANCE_METERS, negative.current.viewingDistanceMeters, 0.0001f)
        val nan = SportsMultiviewEngine(initialViewingDistanceMeters = Float.NaN)
        assertEquals(MultiviewGeometry.DEFAULT_VIEWING_DISTANCE_METERS, nan.current.viewingDistanceMeters, 0.0001f)
    }

    // ── Roster, capacity & layout switching ──────────────────────────────────

    @Test
    fun addFeed_fillsActiveSlotsThenBenchAndUpgradesWithLayout() {
        val engine = SportsMultiviewEngine(initialLayout = MultiviewLayout.QUAD_2X2)
        (0 until 4).forEach { index ->
            val next = engine.addFeed(feed("f$index"))
            assertEquals(index + 1, next.tiles.size)
            assertEquals((index + 1).toLong(), next.revision)
        }
        assertEquals("f0", engine.current.heroFeedId)
        assertEquals(listOf(0, 1, 2, 3), engine.current.tiles.map { it.slotIndex })
        assertTrue(engine.current.benchedTiles.isEmpty())

        val five = engine.addFeed(feed("f4", score = "7-2"))
        assertEquals(listOf("f0", "f1", "f2", "f3"), five.tiles.map { it.id })
        assertEquals(listOf("f4"), five.benchedTiles.map { it.id })
        assertEquals(-1, five.benchedTiles.single().slotIndex)
        assertEquals(4, five.tilePoses.size)
        assertEquals(5, five.scoreTicker.entries.size)
        assertEquals(0, five.tiles[0].slotIndex)

        val six = engine.addFeed(feed("f5"))
        assertEquals(2, six.benchedTiles.size)
        assertEquals(6, six.allTiles.size)

        val revisionBefore = engine.current.revision
        val ignored = engine.addFeed(feed("f6"))
        assertEquals(revisionBefore, ignored.revision)
        assertEquals(6, ignored.allTiles.size)

        val wide = engine.setLayout(MultiviewLayout.HERO_PLUS_5)
        assertEquals(listOf("f0", "f1", "f2", "f3", "f4", "f5"), wide.tiles.map { it.id })
        assertEquals(listOf(0, 1, 2, 3, 4, 5), wide.tiles.map { it.slotIndex })
        assertTrue(wide.benchedTiles.isEmpty())
        assertEquals(6, wide.tilePoses.size)
        assertEquals("f4", wide.poseFor("f4")?.feedId)
        assertEquals(5, wide.poseFor("f5")?.slotIndex)
        assertEquals("f0", wide.heroFeedId)

        val quadAgain = engine.setLayout(MultiviewLayout.QUAD_2X2)
        assertEquals(listOf("f0", "f1", "f2", "f3"), quadAgain.tiles.map { it.id })
        assertEquals(listOf("f4", "f5"), quadAgain.benchedTiles.map { it.id })
        assertEquals(4, quadAgain.tilePoses.size)
        assertNull(quadAgain.poseFor("f4"))

        val pair = engine.setLayout(MultiviewLayout.SIDE_BY_SIDE_2)
        assertEquals(listOf("f0", "f1"), pair.tiles.map { it.id })
        assertEquals(listOf("f2", "f3", "f4", "f5"), pair.benchedTiles.map { it.id })
        assertEquals(2, pair.tilePoses.size)
        assertEquals("f0", pair.heroFeedId)
    }

    @Test
    fun setLayout_toSameLayoutOrSameSizeIsNoOpOrPreservesSlots() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        val before = engine.current
        assertEquals(before, engine.setLayout(MultiviewLayout.QUAD_2X2))
        assertEquals(0L, engine.current.revision)

        // QUAD -> HERO_PLUS_3 has the same 4-slot capacity, so active feeds keep slots.
        val hero3 = engine.setLayout(MultiviewLayout.HERO_PLUS_3)
        assertEquals(before.tiles.map { it.id }, hero3.tiles.map { it.id })
        assertEquals(before.benchedTiles.map { it.id }, hero3.benchedTiles.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), hero3.tiles.map { it.slotIndex })
        assertEquals("lal-bos", hero3.heroFeedId)
        assertTrue(hero3.tilePoses.first { it.slotIndex == 0 }.isHero)
        assertTrue(hero3.tilePoses.first { it.slotIndex == 0 }.areaSqMeters > before.tilePoses.first().areaSqMeters)
    }

    @Test
    fun setLayout_benchingSoloFeedClearsSoloAndGazeButKeepsTickerPins() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.HERO_PLUS_5,
            initialFeeds = sixFeeds(),
        )
        engine.gazeSoloAudio("gsw-den")
        engine.pinScoreTicker("tb-tor")
        assertEquals("gsw-den", engine.current.audioSoloFeedId)
        assertEquals("gsw-den", engine.current.gazeFocusedFeedId)

        val quad = engine.setLayout(MultiviewLayout.QUAD_2X2)
        assertEquals(listOf("gsw-den", "tb-tor"), quad.benchedTiles.map { it.id })
        assertNull(quad.audioSoloFeedId)
        assertNull(quad.gazeFocusedFeedId)
        assertTrue(quad.tiles.none { it.audioSolo || !it.muted })
        assertTrue(quad.benchedTiles.none { it.audioSolo || !it.muted })
        assertEquals(0, quad.allTiles.count { it.isAudible })
        assertTrue("tb-tor" in quad.scoreTicker.pinnedFeedIds)
        assertEquals("tb-tor", quad.scoreTicker.activeFeedId)
        assertEquals(-1, quad.scoreTicker.entryFor("tb-tor")?.slotIndex)

        val restored = engine.setLayout(MultiviewLayout.HERO_PLUS_5)
        assertEquals(6, restored.tiles.size)
        assertNull(restored.audioSoloFeedId)
        assertTrue(restored.tiles.all { it.muted && !it.audioSolo })
        assertEquals("tb-tor", restored.scoreTicker.activeFeedId)
    }

    @Test
    fun removeFeed_compactsSlotsPullsBenchAndUpdatesHeroSoloAndPins() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        engine.soloAudio("kc-buf")
        engine.pinScoreTicker("nyy-bos")
        val removedHero = engine.removeFeed("lal-bos")
        assertEquals(listOf("kc-buf", "nyy-bos", "ars-che", "gsw-den"), removedHero.tiles.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), removedHero.tiles.map { it.slotIndex })
        assertEquals(listOf("tb-tor"), removedHero.benchedTiles.map { it.id })
        assertEquals("kc-buf", removedHero.heroFeedId)
        assertEquals("kc-buf", removedHero.audioSoloFeedId)
        assertTrue(removedHero.tiles[0].audioSolo)
        assertFalse(removedHero.tiles[0].muted)

        val removedSolo = engine.removeFeed("kc-buf")
        assertNull(removedSolo.audioSoloFeedId)
        assertEquals("nyy-bos", removedSolo.heroFeedId)
        assertTrue(removedSolo.tiles.all { it.muted && !it.audioSolo })
        assertEquals(listOf("nyy-bos", "ars-che", "gsw-den", "tb-tor"), removedSolo.tiles.map { it.id })

        val removedPinned = engine.removeFeed("nyy-bos")
        assertTrue(removedPinned.scoreTicker.pinnedFeedIds.isEmpty())
        assertNull(removedPinned.scoreTicker.entryFor("nyy-bos"))
        assertEquals(3, removedPinned.allTiles.size)
        assertEquals("ars-che", removedPinned.heroFeedId)

        val revisionBefore = engine.current.revision
        val unknown = engine.removeFeed("nope")
        assertEquals(revisionBefore, unknown.revision)
        assertEquals(engine.current, unknown)
    }

    @Test
    fun addFeed_upsertUpdatesExistingFeedInPlaceWithoutDuplicating() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = listOf(feed("a", score = "0-0"), feed("b")),
        )
        engine.soloAudio("b")
        val updated = engine.addFeed(feed("a", title = "Lakers vs Celtics", league = "NBA", score = "88-80"))
        assertEquals(listOf("a", "b"), updated.tiles.map { it.id })
        val a = updated.tileById("a")
        assertNotNull(a)
        assertEquals("Lakers vs Celtics", a?.title)
        assertEquals("NBA", a?.league)
        assertEquals("88-80", a?.scoreline)
        assertEquals(0, a?.slotIndex)
        assertEquals("b", updated.audioSoloFeedId)
        assertTrue(updated.tiles[1].audioSolo)
        assertEquals("88-80", updated.scoreTicker.entryFor("a")?.scoreline)

        val soloSwitch = engine.addFeed(feed("c", solo = true))
        assertEquals("c", soloSwitch.audioSoloFeedId)
        assertTrue(soloSwitch.tileById("c")?.audioSolo == true)
        assertFalse(soloSwitch.tileById("c")?.muted == true)
        assertTrue(soloSwitch.tileById("b")?.muted == true)
        assertEquals(3, soloSwitch.tiles.size)

        val revisionBefore = engine.current.revision
        assertEquals(revisionBefore, engine.addFeed(feed("   ")).revision)

        // A solo flag on an incoming benched feed cannot steal the audio route.
        val benched = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        benched.soloAudio("lal-bos")
        val overflow = benched.addFeed(feed("extra", solo = true))
        assertEquals(6, overflow.allTiles.size)
        assertEquals("lal-bos", overflow.audioSoloFeedId)
        assertEquals(1, overflow.allTiles.count { it.isAudible })
    }

    @Test
    fun setFeeds_replacesRosterSanitizesDuplicatesAndBlankIds() {
        val engine = SportsMultiviewEngine(initialLayout = MultiviewLayout.QUAD_2X2)
        engine.addFeed(feed("old"))
        engine.soloAudio("old")
        val incoming = listOf(
            feed("a", score = "1-0", solo = true),
            feed("b", score = "2-0"),
            feed("a", title = "Duplicate A", score = "9-9"),
            feed("   ", title = "Blank"),
            feed("c", score = "3-0", solo = true),
            feed("d"),
            feed("e"),
            feed("f"),
            feed("g"),
        )
        val state = engine.setFeeds(incoming)
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), state.allTiles.map { it.id })
        assertEquals(listOf("a", "b", "c", "d"), state.tiles.map { it.id })
        assertEquals(listOf("e", "f"), state.benchedTiles.map { it.id })
        assertEquals("1-0", state.tileById("a")?.scoreline)
        assertEquals("c", state.audioSoloFeedId)
        assertEquals(1, state.allTiles.count { it.isAudible })
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), state.scoreTicker.entries.map { it.feedId })

        val cleared = engine.setFeeds(emptyList())
        assertTrue(cleared.tiles.isEmpty())
        assertTrue(cleared.benchedTiles.isEmpty())
        assertTrue(cleared.tilePoses.isEmpty())
        assertNull(cleared.heroFeedId)
        assertNull(cleared.audioSoloFeedId)
        assertTrue(cleared.scoreTicker.entries.isEmpty())
        assertFalse(cleared.scoreTicker.isVisible)
    }

    @Test
    fun updateScoreAndLiveStatus_reflectInTilesAndTickerForBenchedFeeds() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        val updated = engine.updateScore("gsw-den", "92-90")
        val benched = updated.tileById("gsw-den")
        assertEquals(-1, benched?.slotIndex)
        assertEquals("92-90", benched?.scoreline)
        assertEquals("92-90", updated.scoreTicker.entryFor("gsw-den")?.scoreline)
        assertEquals(4, updated.tiles.count { it.isLive })
        assertEquals(4, updated.liveCount)

        val revisionAfterScore = engine.current.revision
        assertEquals(revisionAfterScore, engine.updateScore("gsw-den", "92-90").revision)
        assertEquals(revisionAfterScore, engine.updateScore("missing", "1-0").revision)
        assertEquals(revisionAfterScore, engine.setFeedLive("missing", false).revision)

        val ended = engine.setFeedLive("ars-che", false)
        assertFalse(ended.tileById("ars-che")?.isLive == true)
        assertFalse(ended.scoreTicker.entryFor("ars-che")?.isLive == true)
        assertEquals(3, ended.liveCount)
        assertEquals(3, ended.tiles.count { it.isLive })
        assertEquals(revisionAfterScore + 1, ended.revision)
        assertEquals(ended.revision, engine.setFeedLive("ars-che", false).revision)
    }

    // ── Audio solo / gaze ────────────────────────────────────────────────────

    @Test
    fun soloAudio_mutesAllOtherFeedsAndIsIdempotent() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        assertTrue(engine.current.allTiles.all { it.muted && !it.audioSolo })

        val bSolo = engine.soloAudio("kc-buf")
        assertEquals("kc-buf", bSolo.audioSoloFeedId)
        assertEquals("kc-buf", bSolo.audioSoloTile?.id)
        assertTrue(bSolo.tiles[1].audioSolo)
        assertFalse(bSolo.tiles[1].muted)
        assertTrue(bSolo.tiles[1].isAudible)
        assertEquals(1, bSolo.allTiles.count { it.isAudible })
        bSolo.allTiles.filter { it.id != "kc-buf" }.forEach { tile ->
            assertFalse(tile.audioSolo)
            assertTrue(tile.muted)
        }
        assertEquals(1L, bSolo.revision)

        val revisionBefore = engine.current.revision
        assertEquals(revisionBefore, engine.soloAudio("kc-buf").revision)
        assertEquals(revisionBefore, engine.soloAudio("missing").revision)
        // Benched feeds cannot own the audio route.
        assertEquals(revisionBefore, engine.soloAudio("gsw-den").revision)
        assertEquals("kc-buf", engine.current.audioSoloFeedId)

        val switched = engine.soloAudio("ars-che")
        assertEquals("ars-che", switched.audioSoloFeedId)
        assertEquals(1, switched.allTiles.count { it.isAudible })
        assertTrue(switched.tileById("ars-che")?.isAudible == true)
        assertTrue(switched.tileById("kc-buf")?.muted == true)
        assertFalse(switched.tileById("kc-buf")?.audioSolo == true)

        val cleared = engine.clearAudioSolo()
        assertNull(cleared.audioSoloFeedId)
        assertNull(cleared.gazeFocusedFeedId)
        assertTrue(cleared.allTiles.all { it.muted && !it.audioSolo })
        assertEquals(0, cleared.allTiles.count { it.isAudible })
        val clearedRevision = cleared.revision
        assertEquals(clearedRevision, engine.clearAudioSolo().revision)

        val toggledOn = engine.toggleAudioSolo("lal-bos")
        assertEquals("lal-bos", toggledOn.audioSoloFeedId)
        val toggledOff = engine.toggleAudioSolo("lal-bos")
        assertNull(toggledOff.audioSoloFeedId)
        assertEquals(0, toggledOff.allTiles.count { it.isAudible })
        assertEquals(toggledOff.revision, engine.toggleAudioSolo("gsw-den").revision)
    }

    @Test
    fun setTileMuted_enforcesSingleAudibleInvariant() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        engine.soloAudio("kc-buf")

        val muteNonSolo = engine.setTileMuted("lal-bos", true)
        assertEquals("kc-buf", muteNonSolo.audioSoloFeedId)
        assertTrue(muteNonSolo.tileById("lal-bos")?.muted == true)

        val muteSolo = engine.setTileMuted("kc-buf", true)
        assertNull(muteSolo.audioSoloFeedId)
        assertEquals(0, muteSolo.allTiles.count { it.isAudible })

        val unmute = engine.setTileMuted("ars-che", false)
        assertEquals("ars-che", unmute.audioSoloFeedId)
        assertTrue(unmute.tileById("ars-che")?.isAudible == true)
        assertEquals(1, unmute.allTiles.count { it.isAudible })
        assertTrue(unmute.tileById("kc-buf")?.muted == true)

        val switchUnmute = engine.setTileMuted("lal-bos", false)
        assertEquals("lal-bos", switchUnmute.audioSoloFeedId)
        assertEquals(1, switchUnmute.allTiles.count { it.isAudible })
        assertFalse(switchUnmute.tileById("ars-che")?.audioSolo == true)

        val revisionBefore = engine.current.revision
        assertEquals(revisionBefore, engine.setTileMuted("missing", false).revision)
        assertEquals(revisionBefore, engine.setTileMuted("gsw-den", false).revision)
        assertEquals(revisionBefore, engine.setTileMuted("lal-bos", false).revision)
    }

    @Test
    fun gazeSoloAudio_switchesInstantlyAndTracksGazeFocus() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        val first = engine.gazeSoloAudio("nyy-bos")
        assertEquals("nyy-bos", first.audioSoloFeedId)
        assertEquals("nyy-bos", first.gazeFocusedFeedId)
        assertTrue(first.tileById("nyy-bos")?.isAudible == true)
        assertEquals(1, first.allTiles.count { it.isAudible })

        val second = engine.gazeSoloAudio("ars-che")
        assertEquals("ars-che", second.audioSoloFeedId)
        assertEquals("ars-che", second.gazeFocusedFeedId)
        assertEquals(1, second.allTiles.count { it.isAudible })
        assertTrue(second.tileById("nyy-bos")?.muted == true)
        assertFalse(second.tileById("nyy-bos")?.audioSolo == true)

        val revision = engine.current.revision
        assertEquals(revision, engine.gazeSoloAudio("ars-che").revision)
        assertEquals(revision, engine.gazeSoloAudio("missing").revision)
        assertEquals(revision, engine.gazeSoloAudio("gsw-den").revision)
        assertEquals(revision, engine.onGazeTarget("tb-tor").revision)

        // One-tap solo switch to a different feed clears the stale gaze focus.
        val oneTap = engine.soloAudio("lal-bos")
        assertEquals("lal-bos", oneTap.audioSoloFeedId)
        assertNull(oneTap.gazeFocusedFeedId)
        // Re-selecting the same solo feed keeps state unchanged.
        val sameRevision = engine.current.revision
        assertEquals(sameRevision, engine.soloAudio("lal-bos").revision)

        // Gaze focus stays when audio solo is re-selected on that same feed.
        val gazeAgain = engine.onGazeTarget("kc-buf")
        assertEquals("kc-buf", gazeAgain.gazeFocusedFeedId)
        assertEquals("kc-buf", gazeAgain.audioSoloFeedId)
        assertEquals("kc-buf", gazeAgain.gazeFocusedFeedId)

        val cleared = engine.clearAudioSolo()
        assertNull(cleared.audioSoloFeedId)
        assertNull(cleared.gazeFocusedFeedId)
    }

    // ── Promote-to-Hero ──────────────────────────────────────────────────────

    @Test
    fun promoteToHero_swapsWithCurrentHeroAndRecomputesPoses() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.HERO_PLUS_3,
            initialFeeds = listOf(
                feed("a", score = "1-0"),
                feed("b", score = "2-0"),
                feed("c", score = "3-0"),
                feed("d", score = "4-0"),
            ),
        )
        engine.soloAudio("b")
        val before = engine.current
        val oldHeroPose = before.poseFor("a")!!
        val targetPose = before.poseFor("d")!!
        assertTrue(oldHeroPose.isHero)
        assertEquals(0, oldHeroPose.slotIndex)
        assertEquals(3, targetPose.slotIndex)

        val promoted = engine.promoteToHero("d")
        assertEquals(listOf("d", "b", "c", "a"), promoted.tiles.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), promoted.tiles.map { it.slotIndex })
        assertEquals("d", promoted.heroFeedId)
        assertEquals("d", promoted.heroTile?.id)
        assertEquals("b", promoted.audioSoloFeedId)
        assertTrue(promoted.tileById("b")?.isAudible == true)
        assertTrue(promoted.tileById("d")?.muted == true)

        val newHeroPose = promoted.poseFor("d")!!
        val displacedHeroPose = promoted.poseFor("a")!!
        assertTrue(newHeroPose.isHero)
        assertEquals(0, newHeroPose.slotIndex)
        assertEquals(oldHeroPose.slotIndex, newHeroPose.slotIndex)
        assertEquals(oldHeroPose.yawDeg, newHeroPose.yawDeg, 0.0001f)
        assertEquals(oldHeroPose.elevationDeg, newHeroPose.elevationDeg, 0.0001f)
        assertEquals(oldHeroPose.angularWidthDeg, newHeroPose.angularWidthDeg, 0.0001f)
        assertEquals(oldHeroPose.areaSqMeters, newHeroPose.areaSqMeters, 0.0001f)
        assertEquals("Hero", newHeroPose.slotLabel)

        assertFalse(displacedHeroPose.isHero)
        assertEquals(3, displacedHeroPose.slotIndex)
        assertEquals(targetPose.slotIndex, displacedHeroPose.slotIndex)
        assertEquals(targetPose.yawDeg, displacedHeroPose.yawDeg, 0.0001f)
        assertEquals(targetPose.elevationDeg, displacedHeroPose.elevationDeg, 0.0001f)
        assertEquals(targetPose.areaSqMeters, displacedHeroPose.areaSqMeters, 0.0001f)
        assertTrue(newHeroPose.areaSqMeters > displacedHeroPose.areaSqMeters)
        // Rail slots 1 and 2 keep their geometry.
        assertEquals(before.poseFor("b")!!.yawDeg, promoted.poseFor("b")!!.yawDeg, 0.0001f)
        assertEquals(before.poseFor("c")!!.elevationDeg, promoted.poseFor("c")!!.elevationDeg, 0.0001f)
        assertEquals(before.revision + 1, promoted.revision)

        val revision = engine.current.revision
        assertEquals(revision, engine.promoteToHero("d").revision)
        assertEquals(revision, engine.promoteToHero("missing").revision)
    }

    @Test
    fun promoteToHero_benchedFeedSwapsWithHeroAndOldHeroBenches() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        engine.soloAudio("lal-bos")
        val promoted = engine.promoteToHero("gsw-den")
        assertEquals(listOf("gsw-den", "kc-buf", "nyy-bos", "ars-che"), promoted.tiles.map { it.id })
        assertEquals(listOf("lal-bos", "tb-tor"), promoted.benchedTiles.map { it.id })
        assertEquals(-1, promoted.benchedTiles.first().slotIndex)
        assertEquals("gsw-den", promoted.heroFeedId)
        assertEquals("gsw-den", promoted.poseFor("gsw-den")?.feedId)
        assertTrue(promoted.poseFor("gsw-den")?.isHero == true)
        assertNull(promoted.poseFor("lal-bos"))
        // The solo feed was benched by the swap, so audio solo clears cleanly.
        assertNull(promoted.audioSoloFeedId)
        assertTrue(promoted.allTiles.none { it.audioSolo || !it.muted })
        assertEquals(4, promoted.scoreTicker.entries.indexOfFirst { it.feedId == "lal-bos" })

        val restored = engine.promoteToHero("lal-bos")
        assertEquals(listOf("lal-bos", "kc-buf", "nyy-bos", "ars-che"), restored.tiles.map { it.id })
        assertEquals(listOf("gsw-den", "tb-tor"), restored.benchedTiles.map { it.id })
        assertEquals("lal-bos", restored.heroFeedId)
        assertTrue(restored.poseFor("lal-bos")?.isHero == true)
    }

    @Test
    fun promoteToHero_worksInQuadAndSideBySideAndSlotHelper() {
        val quad = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        val quadPromoted = quad.promoteToHero("nyy-bos")
        assertEquals(listOf("nyy-bos", "kc-buf", "lal-bos", "ars-che"), quadPromoted.tiles.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), quadPromoted.tiles.map { it.slotIndex })

        val bySlot = quad.promoteSlotToHero(3)
        assertEquals("ars-che", bySlot.heroFeedId)
        assertEquals(listOf("ars-che", "kc-buf", "lal-bos", "nyy-bos"), bySlot.tiles.map { it.id })
        val revision = quad.current.revision
        assertEquals(revision, quad.promoteSlotToHero(99).revision)
        assertEquals(revision, quad.promoteSlotToHero(0).revision)

        val pair = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.SIDE_BY_SIDE_2,
            initialFeeds = sixFeeds(),
        )
        assertEquals(listOf("lal-bos", "kc-buf"), pair.current.tiles.map { it.id })
        val pairPromoted = pair.promoteToHero("kc-buf")
        assertEquals(listOf("kc-buf", "lal-bos"), pairPromoted.tiles.map { it.id })
        assertEquals("kc-buf", pairPromoted.heroFeedId)
        assertTrue(pairPromoted.poseFor("kc-buf")?.yawDeg!! < 0f)
        assertTrue(pairPromoted.poseFor("lal-bos")?.yawDeg!! > 0f)
        assertEquals(listOf(0, 1), pairPromoted.tiles.map { it.slotIndex })
    }

    // ── Curved 70° FOV geometry ──────────────────────────────────────────────

    @Test
    fun quadGeometry_producesSymmetricCurvedPosesFullyInsideFov() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        val state = engine.current
        assertEquals(4, state.tilePoses.size)
        assertEquals(listOf(0, 1, 2, 3), state.tilePoses.map { it.slotIndex })
        assertTrue(state.allTilesFullyInFov)
        assertTrue(state.allTilesInComfortCone)
        assertEquals(MultiviewGeometry.DEFAULT_VIEWING_DISTANCE_METERS, state.viewingDistanceMeters, 0.0001f)

        state.tilePoses.forEach { tilePose ->
            assertTrue(tilePose.inFov)
            assertTrue(tilePose.fullyInFov)
            assertTrue(tilePose.inComfortCone)
            assertTrue(tilePose.horizontalEdgeDeg <= AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f + 0.01f)
            assertTrue(tilePose.verticalEdgeDeg <= AuraHardwareProfile.FOV_VERTICAL_DEG / 2f + 0.01f)
            assertEquals(tilePose.yawDeg, tilePose.pose.azimuthDeg, 0.02f)
            assertEquals(tilePose.elevationDeg, tilePose.pose.elevationDeg, 0.02f)
            assertEquals(tilePose.yawDeg, tilePose.pose.yawDeg, 0.0001f)
            assertEquals(-tilePose.elevationDeg, tilePose.pose.pitchDeg, 0.0001f)
            assertEquals(tilePose.curveDeg, tilePose.pose.curveDeg, 0.0001f)
            assertEquals(tilePose.angularWidthDeg, tilePose.curveDeg, 0.0001f)
            assertEquals(tilePose.widthMeters, tilePose.pose.widthMeters, 0.0001f)
            assertEquals(tilePose.heightMeters, tilePose.pose.heightMeters, 0.0001f)
            assertEquals(16f / 9f, tilePose.widthMeters / tilePose.heightMeters, 0.0005f)
            assertEquals(16f / 9f, tilePose.pose.aspectRatio, 0.0001f)
            assertEquals(1f, tilePose.pose.scale, 0.0001f)
            assertEquals(
                MultiviewGeometry.DEFAULT_VIEWING_DISTANCE_METERS,
                tilePose.pose.distanceMeters,
                0.001f,
            )
            assertEquals(
                MultiviewGeometry.DEFAULT_VIEWING_DISTANCE_METERS * tilePose.angularWidthDeg * (Math.PI / 180.0).toFloat(),
                tilePose.widthMeters,
                0.001f,
            )
            val visual = tilePose.pose
            assertTrue(visual.z > 0f)
            assertTrue(visual.isInFront)
            // Curved tiles lie tangent to the cylindrical canvas and face the viewer.
            assertTrue(tilePose.curveDeg > 0f)
            assertTrue(tilePose.curveDeg <= AuraHardwareProfile.MAX_CURVE_DEG)
        }

        val topLeft = state.poseAtSlot(0)!!
        val topRight = state.poseAtSlot(1)!!
        val bottomLeft = state.poseAtSlot(2)!!
        val bottomRight = state.poseAtSlot(3)!!
        assertTrue(topLeft.isHero)
        assertFalse(topRight.isHero)
        assertTrue(topLeft.yawDeg < 0f)
        assertTrue(topRight.yawDeg > 0f)
        assertTrue(topLeft.elevationDeg > 0f)
        assertTrue(bottomLeft.elevationDeg < 0f)
        assertEquals(-topLeft.yawDeg, topRight.yawDeg, 0.001f)
        assertEquals(-topLeft.elevationDeg, bottomLeft.elevationDeg, 0.001f)
        assertEquals(topLeft.elevationDeg, topRight.elevationDeg, 0.001f)
        assertEquals(topLeft.yawDeg, bottomLeft.yawDeg, 0.001f)
        assertEquals(-bottomRight.yawDeg, topLeft.yawDeg, 0.001f)
        assertEquals(-bottomRight.elevationDeg, topLeft.elevationDeg, 0.001f)
        assertEquals(topLeft.areaSqMeters, topRight.areaSqMeters, 0.0001f)
        assertEquals(topLeft.areaSqMeters, bottomLeft.areaSqMeters, 0.0001f)
        assertEquals(topLeft.areaSqMeters, bottomRight.areaSqMeters, 0.0001f)
        assertEquals(1, state.tilePoses.map { it.areaSqMeters }.distinct().size)
    }

    @Test
    fun sideBySideGeometry_twoEqualPosesAtZeroElevation() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.SIDE_BY_SIDE_2,
            initialFeeds = sixFeeds(),
        )
        val state = engine.current
        assertEquals(2, state.tilePoses.size)
        val left = state.poseAtSlot(0)!!
        val right = state.poseAtSlot(1)!!
        assertTrue(left.isHero)
        assertFalse(right.isHero)
        assertEquals("Hero (Left)", left.slotLabel)
        assertEquals("Right", right.slotLabel)
        assertEquals(0f, left.elevationDeg, 0.0001f)
        assertEquals(0f, right.elevationDeg, 0.0001f)
        assertTrue(left.yawDeg < 0f)
        assertTrue(right.yawDeg > 0f)
        assertEquals(-left.yawDeg, right.yawDeg, 0.0001f)
        assertEquals(left.angularWidthDeg, right.angularWidthDeg, 0.0001f)
        assertEquals(left.areaSqMeters, right.areaSqMeters, 0.0001f)
        assertTrue(left.fullyInFov && right.fullyInFov)
        assertTrue(left.inComfortCone && right.inComfortCone)
        assertEquals(left.angularWidthDeg, 29.1f, 0.01f)
        assertEquals(left.angularHeightDeg, 16.26f, 0.02f)
        assertTrue(state.allTilesFullyInFov)
    }

    @Test
    fun heroPlus3Geometry_heroDominatesAndRailIsStackedOnTheRight() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.HERO_PLUS_3,
            initialFeeds = sixFeeds(),
        )
        val state = engine.current
        assertEquals(4, state.tilePoses.size)
        val hero = state.poseAtSlot(0)!!
        val rail = (1..3).map { state.poseAtSlot(it)!! }
        assertTrue(hero.isHero)
        assertEquals("Hero", hero.slotLabel)
        rail.forEach { pose ->
            assertFalse(pose.isHero)
            assertTrue(pose.yawDeg > hero.yawDeg)
            assertTrue(pose.angularWidthDeg < hero.angularWidthDeg)
            assertTrue(pose.areaSqMeters < hero.areaSqMeters)
            assertTrue(pose.slotLabel.startsWith("Rail"))
            assertTrue(pose.fullyInFov)
            assertTrue(pose.inComfortCone)
        }
        assertTrue(hero.areaSqMeters > rail.first().areaSqMeters * 2f)
        assertEquals(listOf(0, 1, 2, 3), state.tilePoses.map { it.slotIndex })
        assertTrue(rail[0].elevationDeg > rail[1].elevationDeg)
        assertTrue(rail[1].elevationDeg > rail[2].elevationDeg)
        assertEquals(0f, rail[1].elevationDeg, 0.0001f)
        assertEquals(-rail[0].elevationDeg, rail[2].elevationDeg, 0.0001f)
        assertEquals(rail[0].yawDeg, rail[1].yawDeg, 0.0001f)
        assertEquals(rail[1].yawDeg, rail[2].yawDeg, 0.0001f)
        assertEquals(rail[0].areaSqMeters, rail[1].areaSqMeters, 0.0001f)
        assertEquals(rail[1].areaSqMeters, rail[2].areaSqMeters, 0.0001f)
        assertEquals(0f, hero.elevationDeg, 0.0001f)
        assertTrue(hero.horizontalEdgeDeg <= AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f + 0.01f)
        assertTrue(rail[0].verticalEdgeDeg <= AuraHardwareProfile.FOV_VERTICAL_DEG / 2f + 0.01f)
        assertTrue(state.allTilesFullyInFov)
        assertTrue(state.allTilesInComfortCone)
    }

    @Test
    fun heroPlus5Geometry_sixTilesFillFovWithLargeHeroAndFiveRailTiles() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.HERO_PLUS_5,
            initialFeeds = sixFeeds(),
        )
        val state = engine.current
        assertEquals(6, state.tilePoses.size)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), state.tilePoses.map { it.slotIndex })
        val hero = state.poseAtSlot(0)!!
        val rail = (1..5).map { state.poseAtSlot(it)!! }
        assertTrue(hero.isHero)
        assertTrue(hero.elevationDeg == 0f)
        assertTrue(hero.yawDeg < 0f)
        assertTrue(rail.all { it.yawDeg == rail.first().yawDeg })
        assertTrue(rail.all { it.yawDeg > 0f && it.yawDeg > hero.yawDeg })
        assertTrue(rail.all { it.angularWidthDeg < hero.angularWidthDeg })
        assertTrue(hero.areaSqMeters > rail.first().areaSqMeters * 10f)
        rail.forEachIndexed { index, pose ->
            assertFalse(pose.isHero)
            assertEquals("Rail ${index + 1}", pose.slotLabel)
            assertTrue(pose.fullyInFov)
            assertTrue(pose.inComfortCone)
            assertTrue(pose.curveDeg > 0f)
            if (index > 0) {
                assertTrue(previousElevation(rail, index) > pose.elevationDeg)
            }
        }
        assertEquals(0f, rail[2].elevationDeg, 0.0001f)
        assertEquals(-rail[0].elevationDeg, rail[4].elevationDeg, 0.0001f)
        assertEquals(-rail[1].elevationDeg, rail[3].elevationDeg, 0.0001f)
        assertTrue(rail.first().verticalEdgeDeg <= AuraHardwareProfile.FOV_VERTICAL_DEG / 2f + 0.01f)
        assertTrue(rail.first().verticalEdgeDeg > 19.3f)
        assertTrue(hero.horizontalEdgeDeg <= AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f + 0.01f)
        assertTrue(hero.horizontalEdgeDeg > 29.6f)
        rail.forEach { pose ->
            assertEquals(rail.first().areaSqMeters, pose.areaSqMeters, 0.0001f)
        }
        assertTrue(state.allTilesFullyInFov)
        assertTrue(state.allTilesInComfortCone)
    }

    private fun previousElevation(rail: List<MultiviewTilePose>, index: Int): Float = rail[index - 1].elevationDeg

    @Test
    fun geometry_posePositionsFollowSpatialSphericalConvention() {
        val feeds = sixFeeds()
        val layouts = listOf(
            MultiviewLayout.QUAD_2X2,
            MultiviewLayout.HERO_PLUS_3,
            MultiviewLayout.HERO_PLUS_5,
            MultiviewLayout.SIDE_BY_SIDE_2,
        )
        for (layout in layouts) {
            val engine = SportsMultiviewEngine(
                initialLayout = layout,
                initialFeeds = feeds,
                initialViewingDistanceMeters = 3.2f,
            )
            val state = engine.current
            assertEquals(layout.slotCount, state.tilePoses.size)
            state.tilePoses.forEach { tilePose ->
                val radius = 3.2f
                val yawRad = Math.toRadians(tilePose.yawDeg.toDouble())
                val elevRad = Math.toRadians(tilePose.elevationDeg.toDouble())
                val expectedX = (radius * cos(elevRad) * sin(yawRad)).toFloat()
                val expectedY = (radius * sin(elevRad)).toFloat()
                val expectedZ = (radius * cos(elevRad) * cos(yawRad)).toFloat()
                val pose = tilePose.pose
                assertEquals(expectedX, pose.x, 0.0005f)
                assertEquals(expectedY, pose.y, 0.0005f)
                assertEquals(expectedZ, pose.z, 0.0005f)
                assertEquals(radius, pose.distanceMeters, 0.001f)
                assertEquals(tilePose.yawDeg, pose.yawDeg, 0.0001f)
                assertEquals(-tilePose.elevationDeg, pose.pitchDeg, 0.0001f)
                if (tilePose.yawDeg < -0.01f) assertTrue(pose.x < 0f)
                if (tilePose.yawDeg > 0.01f) assertTrue(pose.x > 0f)
                if (tilePose.elevationDeg < -0.01f) assertTrue(pose.y < 0f)
                if (tilePose.elevationDeg > 0.01f) assertTrue(pose.y > 0f)
                assertEquals(tilePose.angularWidthDeg, tilePose.curveDeg, 0.0001f)
                assertTrue(tilePose.fullyInFov)
            }
        }
    }

    @Test
    fun viewingDistance_scalesPhysicalSizeWithoutChangingAnglesAndClampsInputs() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.HERO_PLUS_3,
            initialFeeds = sixFeeds(),
            initialViewingDistanceMeters = 2.4f,
        )
        val near = engine.current
        val nearHero = near.poseFor("lal-bos")!!
        val nearRail = near.poseFor("kc-buf")!!

        val far = engine.setViewingDistanceMeters(3.6f)
        assertEquals(3.6f, far.viewingDistanceMeters, 0.0001f)
        val farHero = far.poseFor("lal-bos")!!
        val farRail = far.poseFor("kc-buf")!!
        assertEquals(1.5f * nearHero.widthMeters, farHero.widthMeters, 0.001f)
        assertEquals(1.5f * nearHero.heightMeters, farHero.heightMeters, 0.001f)
        assertEquals(1.5f * nearRail.widthMeters, farRail.widthMeters, 0.001f)
        assertEquals(nearHero.yawDeg, farHero.yawDeg, 0.0001f)
        assertEquals(nearHero.elevationDeg, farHero.elevationDeg, 0.0001f)
        assertEquals(nearHero.angularWidthDeg, farHero.angularWidthDeg, 0.0001f)
        assertEquals(nearHero.angularHeightDeg, farHero.angularHeightDeg, 0.0001f)
        assertEquals(nearHero.curveDeg, farHero.curveDeg, 0.0001f)
        assertTrue(farHero.fullyInFov)
        assertEquals(3.6f, farHero.pose.distanceMeters, 0.001f)
        assertEquals(nearHero.pose.x * 1.5f, farHero.pose.x, 0.001f)
        assertEquals(nearHero.pose.y * 1.5f, farHero.pose.y, 0.001f)
        assertEquals(nearHero.pose.z * 1.5f, farHero.pose.z, 0.001f)

        val clampedHigh = engine.setViewingDistanceMeters(99f)
        assertEquals(MultiviewGeometry.MAX_VIEWING_DISTANCE_METERS, clampedHigh.viewingDistanceMeters, 0.0001f)
        val clampedLow = engine.setViewingDistance(0.05f)
        assertEquals(MultiviewGeometry.MIN_VIEWING_DISTANCE_METERS, clampedLow.viewingDistanceMeters, 0.0001f)
        val fallback = engine.setViewingDistanceMeters(Float.NaN)
        assertEquals(MultiviewGeometry.DEFAULT_VIEWING_DISTANCE_METERS, fallback.viewingDistanceMeters, 0.0001f)
        val revision = engine.current.revision
        assertEquals(revision, engine.setViewingDistanceMeters(MultiviewGeometry.DEFAULT_VIEWING_DISTANCE_METERS).revision)
    }

    @Test
    fun computePoses_directCallSkipsEmptyOrInvalidSlots() {
        val tiles = listOf(
            feed("a", slot = 0),
            feed("c", slot = 2),
            feed("bogus", slot = 99),
        )
        val poses = MultiviewGeometry.computePoses(MultiviewLayout.QUAD_2X2, tiles, 2.0f)
        assertEquals(listOf("a", "c"), poses.map { it.feedId })
        assertEquals(listOf(0, 2), poses.map { it.slotIndex })
        assertTrue(poses.all { it.fullyInFov })
        assertTrue(MultiviewGeometry.computePoses(MultiviewLayout.QUAD_2X2, emptyList(), 2.0f).isEmpty())
        assertEquals(2.0f, MultiviewGeometry.clampViewingDistance(2.0f), 0.0001f)
        assertEquals(2.4f, MultiviewGeometry.clampViewingDistance(Float.NaN), 0.0001f)
        assertEquals(MultiviewGeometry.MIN_VIEWING_DISTANCE_METERS, MultiviewGeometry.clampViewingDistance(-1f), 0.0001f)
        assertEquals(MultiviewGeometry.MIN_VIEWING_DISTANCE_METERS, MultiviewGeometry.clampViewingDistance(0f), 0.0001f)
        assertEquals(MultiviewGeometry.MAX_VIEWING_DISTANCE_METERS, MultiviewGeometry.clampViewingDistance(100f), 0.0001f)
    }

    // ── Live score ticker ────────────────────────────────────────────────────

    @Test
    fun scoreTicker_mirrorsFeedsAndDefaultsHidden() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        val ticker = engine.current.scoreTicker
        assertFalse(ticker.isPinned)
        assertFalse(ticker.isVisible)
        assertTrue(ticker.hasEntries)
        assertEquals(6, ticker.entries.size)
        assertEquals(sixFeeds().map { it.id }, ticker.entries.map { it.feedId })
        assertEquals(0, ticker.pinnedCount)
        assertTrue(ticker.pinnedEntries.isEmpty())
        assertEquals(6, ticker.unpinnedEntries.size)
        assertEquals("lal-bos", ticker.activeFeedId)
        assertEquals("lal-bos", ticker.activeEntry?.feedId)
        assertEquals("101-99", ticker.entryFor("lal-bos")?.scoreline)
        assertEquals("NBA", ticker.entryFor("lal-bos")?.league)
        assertEquals("Lakers vs Celtics", ticker.entryFor("lal-bos")?.title)
        assertTrue(ticker.entryFor("lal-bos")?.isLive == true)
        assertNull(ticker.entryFor("missing"))
        assertEquals("NBA · Lakers vs Celtics — 101-99", ticker.entryFor("lal-bos")?.displayLabel)
        assertEquals(0, ticker.entryFor("lal-bos")?.slotIndex)
        assertEquals(-1, ticker.entryFor("tb-tor")?.slotIndex)
        assertEquals(-1, ticker.entryFor("gsw-den")?.slotIndex)
        assertEquals(0, ticker.rotationIndex)
    }

    @Test
    fun scoreTicker_pinScorePinsTickerAndPinnedEntriesStayInFront() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        val pinned = engine.pinScoreTicker("nyy-bos")
        assertEquals(setOf("nyy-bos"), pinned.scoreTicker.pinnedFeedIds)
        assertTrue(pinned.scoreTicker.isPinned)
        assertTrue(pinned.scoreTicker.isVisible)
        assertEquals(1, pinned.scoreTicker.pinnedCount)
        assertEquals(listOf("nyy-bos", "lal-bos", "kc-buf", "ars-che", "gsw-den", "tb-tor"), pinned.scoreTicker.entries.map { it.feedId })
        assertTrue(pinned.scoreTicker.entries.first().pinned)
        assertEquals("nyy-bos", pinned.scoreTicker.activeFeedId)
        assertEquals("nyy-bos", pinned.scoreTicker.activeEntry?.feedId)
        assertEquals("5-3", pinned.scoreTicker.activeEntry?.scoreline)
        assertEquals(1, pinned.scoreTicker.entries.count { it.pinned })

        val revision = engine.current.revision
        assertEquals(revision, engine.pinScoreTicker("nyy-bos").revision)
        assertEquals(revision, engine.pinScoreTicker("missing").revision)

        val secondPin = engine.pinScoreTicker("tb-tor")
        assertEquals(setOf("nyy-bos", "tb-tor"), secondPin.scoreTicker.pinnedFeedIds)
        // Pinned entries keep loaded feed order (active then bench), ahead of unpinned.
        assertEquals(
            listOf("nyy-bos", "tb-tor", "lal-bos", "kc-buf", "ars-che", "gsw-den"),
            secondPin.scoreTicker.entries.map { it.feedId },
        )
        assertEquals("nyy-bos", secondPin.scoreTicker.activeFeedId)
        assertEquals(2, secondPin.scoreTicker.pinnedCount)

        val unpinned = engine.unpinScoreTicker("nyy-bos")
        assertEquals(setOf("tb-tor"), unpinned.scoreTicker.pinnedFeedIds)
        assertTrue(unpinned.scoreTicker.isPinned)
        assertEquals("tb-tor", unpinned.scoreTicker.activeFeedId)
        assertEquals(listOf("tb-tor", "lal-bos", "kc-buf", "nyy-bos", "ars-che", "gsw-den"), unpinned.scoreTicker.entries.map { it.feedId })
        val unpinnedRevision = engine.current.revision
        assertEquals(unpinnedRevision, engine.unpinScoreTicker("lal-bos").revision)
        assertEquals(unpinnedRevision, engine.unpinScoreTicker("missing").revision)
    }

    @Test
    fun scoreTicker_toggleTickerPinAndUnpinKeepsFeedPinsRemembered() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        val feedPinned = engine.pinScoreTicker("ars-che")
        assertTrue(feedPinned.scoreTicker.isPinned)
        val hidden = engine.setScoreTickerPinned(false)
        assertFalse(hidden.scoreTicker.isPinned)
        assertFalse(hidden.scoreTicker.isVisible)
        assertEquals(setOf("ars-che"), hidden.scoreTicker.pinnedFeedIds)
        assertEquals("ars-che", hidden.scoreTicker.activeFeedId)
        assertTrue(hidden.scoreTicker.entries.first().pinned)

        val shown = engine.toggleScoreTickerPinned()
        assertTrue(shown.scoreTicker.isPinned)
        assertTrue(shown.scoreTicker.isVisible)
        assertEquals(shown.revision, engine.setScoreTickerPinned(true).revision)

        val toggledOff = engine.toggleScoreTickerPin("ars-che")
        assertFalse("ars-che" in toggledOff.scoreTicker.pinnedFeedIds)
        assertTrue(toggledOff.scoreTicker.entries.none { it.pinned })
        assertTrue(toggledOff.scoreTicker.isPinned)
        val toggledOn = engine.toggleScoreTickerPin("kc-buf")
        assertEquals(setOf("kc-buf"), toggledOn.scoreTicker.pinnedFeedIds)
        assertEquals("kc-buf", toggledOn.scoreTicker.activeFeedId)
        val revision = engine.current.revision
        assertEquals(revision, engine.toggleScoreTickerPin("missing").revision)

        val unpinnedWithoutTicker = engine.unpinScoreTicker("kc-buf")
        assertTrue(unpinnedWithoutTicker.scoreTicker.pinnedFeedIds.isEmpty())
        assertTrue(unpinnedWithoutTicker.scoreTicker.entries.none { it.pinned })
        assertTrue(unpinnedWithoutTicker.scoreTicker.isPinned)
    }

    @Test
    fun scoreTicker_rotationCyclesThroughUnpinnedEntriesButPinnedScoreWins() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        assertEquals("lal-bos", engine.current.scoreTicker.activeFeedId)
        assertEquals(0, engine.current.scoreTicker.rotationIndex)

        val step1 = engine.advanceScoreTicker()
        assertEquals(1, step1.scoreTicker.rotationIndex)
        assertEquals("kc-buf", step1.scoreTicker.activeFeedId)
        val step2 = engine.advanceScoreTicker()
        assertEquals("nyy-bos", step2.scoreTicker.activeFeedId)
        val step3 = engine.advanceScoreTicker()
        assertEquals("ars-che", step3.scoreTicker.activeFeedId)
        val step4 = engine.advanceScoreTicker()
        assertEquals("gsw-den", step4.scoreTicker.activeFeedId)
        val step5 = engine.advanceScoreTicker()
        assertEquals("tb-tor", step5.scoreTicker.activeFeedId)
        val wrapped = engine.advanceScoreTicker()
        assertEquals(0, wrapped.scoreTicker.rotationIndex)
        assertEquals("lal-bos", wrapped.scoreTicker.activeFeedId)

        engine.advanceScoreTicker()
        engine.advanceScoreTicker()
        assertEquals("nyy-bos", engine.current.scoreTicker.activeFeedId)
        val pinned = engine.pinScoreTicker("tb-tor")
        assertEquals(2, pinned.scoreTicker.rotationIndex)
        assertEquals("tb-tor", pinned.scoreTicker.activeFeedId)
        val advancedWhilePinned = engine.advanceScoreTicker()
        assertEquals(3, advancedWhilePinned.scoreTicker.rotationIndex)
        assertEquals("tb-tor", advancedWhilePinned.scoreTicker.activeFeedId)
        val scored = engine.updateScore("tb-tor", "4-2")
        assertEquals("tb-tor", scored.scoreTicker.activeFeedId)
        assertEquals("4-2", scored.scoreTicker.activeEntry?.scoreline)
        assertEquals("4-2", scored.tileById("tb-tor")?.scoreline)

        val single = SportsMultiviewEngine(initialFeeds = listOf(feed("only", score = "1-1")))
        val singleRevision = single.current.revision
        assertEquals(singleRevision, single.advanceScoreTicker().revision)
        val empty = SportsMultiviewEngine()
        assertEquals(0L, empty.advanceScoreTicker().revision)
    }

    // ── Voice commands ───────────────────────────────────────────────────────

    @Test
    fun voiceCommands_switchAllFourLayouts() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        assertEquals(MultiviewLayout.SIDE_BY_SIDE_2, engine.handleVoiceCommand("switch to side by side").layout)
        assertEquals(2, engine.current.tiles.size)
        assertEquals(MultiviewLayout.SIDE_BY_SIDE_2, engine.handleVoiceCommand("Side-By-Side").layout)
        assertEquals(MultiviewLayout.HERO_PLUS_3, engine.handleVoiceCommand("show hero plus three").layout)
        assertEquals(4, engine.current.tiles.size)
        assertEquals(MultiviewLayout.HERO_PLUS_5, engine.handleVoiceCommand("hero + 5").layout)
        assertEquals(6, engine.current.tiles.size)
        assertEquals(MultiviewLayout.HERO_PLUS_5, engine.handleVoiceCommand("hero plus five").layout)
        assertEquals(MultiviewLayout.QUAD_2X2, engine.handleVoiceCommand("switch to quad view").layout)
        assertEquals(MultiviewLayout.QUAD_2X2, engine.handleVoiceCommand("show the 2x2 grid").layout)
        assertEquals(MultiviewLayout.HERO_PLUS_3, engine.handleVoiceCommand("hero layout").layout)
        assertEquals(MultiviewLayout.HERO_PLUS_5, engine.handleVoiceCommand("six way view").layout)
        assertEquals(MultiviewLayout.QUAD_2X2, engine.handleVoiceCommand("make it a four way").layout)

        val revision = engine.current.revision
        assertEquals(revision, engine.handleVoiceCommand("please do something unrelated").revision)
        assertEquals(revision, engine.handleVoiceCommand("   ").revision)
    }

    @Test
    fun voiceCommands_promoteByTeamTitleLeagueAndId() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.HERO_PLUS_3,
            initialFeeds = sixFeeds(),
        )
        val first = engine.handleVoiceCommand("promote Chiefs to hero")
        assertEquals("kc-buf", first.heroFeedId)
        assertEquals(listOf("kc-buf", "lal-bos", "nyy-bos", "ars-che"), first.tiles.map { it.id })

        val second = engine.handleVoiceCommand("make Arsenal the hero")
        assertEquals("ars-che", second.heroFeedId)
        assertEquals(listOf("ars-che", "lal-bos", "nyy-bos", "kc-buf"), second.tiles.map { it.id })

        val third = engine.applyVoiceCommand("swap lal-bos to hero")
        assertEquals("lal-bos", third.heroFeedId)
        assertEquals(listOf("lal-bos", "ars-che", "nyy-bos", "kc-buf"), third.tiles.map { it.id })

        val fourth = engine.handleVoiceCommand("put the NHL game in the hero slot")
        assertEquals("tb-tor", fourth.heroFeedId)
        assertEquals(listOf("tb-tor", "ars-che", "nyy-bos", "kc-buf"), fourth.tiles.map { it.id })

        val revision = engine.current.revision
        assertEquals(revision, engine.handleVoiceCommand("promote nobody to hero").revision)

        engine.gazeSoloAudio("nyy-bos")
        val fallback = engine.handleVoiceCommand("promote to hero")
        assertEquals("nyy-bos", fallback.heroFeedId)
    }

    @Test
    fun voiceCommands_soloAudioMuteAndGaze() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        val solo = engine.handleVoiceCommand("solo audio on Chiefs")
        assertEquals("kc-buf", solo.audioSoloFeedId)
        assertEquals(1, solo.allTiles.count { it.isAudible })
        assertNull(solo.gazeFocusedFeedId)

        val switched = engine.handleVoiceCommand("switch audio to Red Sox")
        assertEquals("nyy-bos", switched.audioSoloFeedId)
        assertTrue(switched.tileById("nyy-bos")?.isAudible == true)
        assertTrue(switched.tileById("kc-buf")?.muted == true)

        val byLeague = engine.handleVoiceCommand("solo audio on MLB")
        assertEquals("nyy-bos", byLeague.audioSoloFeedId)

        val muted = engine.handleVoiceCommand("mute all")
        assertNull(muted.audioSoloFeedId)
        assertEquals(0, muted.allTiles.count { it.isAudible })

        val muteNonSolo = engine.handleVoiceCommand("mute Chiefs")
        assertNull(muteNonSolo.audioSoloFeedId)
        assertEquals(0, muteNonSolo.allTiles.count { it.isAudible })

        val soloAgain = engine.handleVoiceCommand("solo Yankees")
        assertEquals("nyy-bos", soloAgain.audioSoloFeedId)
        val muteSolo = engine.handleVoiceCommand("mute Yankees")
        assertNull(muteSolo.audioSoloFeedId)
        assertEquals(0, muteSolo.allTiles.count { it.isAudible })

        val unmuted = engine.handleVoiceCommand("unmute Chiefs")
        assertEquals("kc-buf", unmuted.audioSoloFeedId)
        val cleared = engine.handleVoiceCommand("audio off")
        assertNull(cleared.audioSoloFeedId)

        val gaze = engine.handleVoiceCommand("gaze at Chiefs")
        assertEquals("kc-buf", gaze.gazeFocusedFeedId)
        assertEquals("kc-buf", gaze.audioSoloFeedId)
        val look = engine.handleVoiceCommand("look at Lakers")
        assertEquals("lal-bos", look.gazeFocusedFeedId)
        assertTrue(look.tileById("lal-bos")?.isAudible == true)
        assertTrue(look.tileById("kc-buf")?.muted == true)

        val revision = engine.current.revision
        assertEquals(revision, engine.handleVoiceCommand("solo audio on Nobody").revision)
        assertEquals(revision, engine.handleVoiceCommand("mute Nobody").revision)
        assertEquals(revision, engine.handleVoiceCommand("gaze at Nobody").revision)
    }

    @Test
    fun voiceCommands_pinAndUnpinScoreTicker() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        val shown = engine.handleVoiceCommand("pin score ticker")
        assertTrue(shown.scoreTicker.isPinned)
        assertTrue(shown.scoreTicker.isVisible)
        assertTrue(shown.scoreTicker.pinnedFeedIds.isEmpty())

        val hidden = engine.handleVoiceCommand("unpin ticker")
        assertFalse(hidden.scoreTicker.isPinned)
        assertFalse(hidden.scoreTicker.isVisible)

        val feedPin = engine.handleVoiceCommand("pin Lakers score")
        assertTrue(feedPin.scoreTicker.isPinned)
        assertEquals(setOf("lal-bos"), feedPin.scoreTicker.pinnedFeedIds)
        assertEquals("lal-bos", feedPin.scoreTicker.activeFeedId)

        val secondPin = engine.handleVoiceCommand("pin Chiefs scoreline to ticker")
        assertEquals(setOf("lal-bos", "kc-buf"), secondPin.scoreTicker.pinnedFeedIds)
        assertEquals("lal-bos", secondPin.scoreTicker.activeFeedId)

        val feedUnpin = engine.handleVoiceCommand("unpin Lakers score")
        assertEquals(setOf("kc-buf"), feedUnpin.scoreTicker.pinnedFeedIds)
        assertEquals("kc-buf", feedUnpin.scoreTicker.activeFeedId)

        val beforeAdvance = engine.current.scoreTicker.rotationIndex
        val advanced = engine.handleVoiceCommand("next ticker")
        assertEquals((beforeAdvance + 1) % 6, advanced.scoreTicker.rotationIndex)
        assertEquals("kc-buf", advanced.scoreTicker.activeFeedId)

        val tickerGone = engine.handleVoiceCommand("hide ticker")
        assertFalse(tickerGone.scoreTicker.isPinned)
        assertEquals(setOf("kc-buf"), tickerGone.scoreTicker.pinnedFeedIds)

        val revision = engine.current.revision
        assertEquals(revision, engine.handleVoiceCommand("pin Nobody score").revision)
        assertEquals(revision, engine.handleVoiceCommand("unpin Nobody score").revision)
    }

    // ── Callbacks, StateFlow & timestamps ────────────────────────────────────

    @Test
    fun callbacksAndRevision_onlyFireForCommittedChanges() {
        var clock = 100L
        val routes = mutableListOf<String?>()
        val heroes = mutableListOf<String?>()
        val emissions = mutableListOf<Long>()
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = listOf(feed("a"), feed("b"), feed("c")),
            nowMillis = { clock },
            onAudioRouteChanged = { routes += it },
            onHeroChanged = { heroes += it },
            onStateChanged = { emissions += it.revision },
        )
        assertTrue(routes.isEmpty())
        assertTrue(heroes.isEmpty())
        assertTrue(emissions.isEmpty())
        assertEquals(0L, engine.current.revision)
        assertEquals(100L, engine.current.updatedAtMillis)
        assertEquals(3, engine.current.tiles.size)

        clock = 200L
        val soloA = engine.soloAudio("a")
        assertEquals(listOf<String?>("a"), routes)
        assertTrue(heroes.isEmpty())
        assertEquals(listOf(1L), emissions)
        assertEquals(1L, soloA.revision)
        assertEquals(200L, soloA.updatedAtMillis)

        clock = 300L
        engine.soloAudio("a")
        assertEquals(1, emissions.size)
        assertEquals(1L, engine.current.revision)
        assertEquals(200L, engine.current.updatedAtMillis)

        clock = 400L
        engine.soloAudio("b")
        assertEquals(listOf<String?>("a", "b"), routes)
        assertEquals(listOf(1L, 2L), emissions)
        assertEquals(400L, engine.current.updatedAtMillis)

        clock = 500L
        engine.clearAudioSolo()
        assertEquals(listOf<String?>("a", "b", null), routes)
        assertEquals(3L, engine.current.revision)
        assertEquals(500L, engine.current.updatedAtMillis)

        clock = 600L
        engine.promoteToHero("c")
        assertEquals(listOf<String?>("c"), heroes)
        assertEquals(listOf(1L, 2L, 3L, 4L), emissions)
        assertEquals(600L, engine.current.updatedAtMillis)
        assertEquals("c", engine.current.heroFeedId)

        clock = 700L
        engine.promoteToHero("c")
        engine.updateScore("missing", "1-1")
        engine.pinScoreTicker("missing")
        engine.setLayout(MultiviewLayout.QUAD_2X2)
        assertEquals(4, emissions.size)
        assertEquals(4L, engine.current.revision)
        assertEquals(600L, engine.current.updatedAtMillis)

        clock = 800L
        engine.updateScore("a", "1-0")
        assertEquals(5L, engine.current.revision)
        assertEquals(800L, engine.current.updatedAtMillis)
        assertEquals(listOf<String?>("c"), heroes)
    }

    @Test
    fun stateFlow_exposesCommittedUpdatesToCollectors() = runTest {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        assertEquals(0L, engine.state.value.revision)
        val update = async { engine.state.first { it.revision == 2L } }
        engine.soloAudio("kc-buf")
        engine.setLayout(MultiviewLayout.HERO_PLUS_5)
        val emitted = update.await()
        assertEquals(2L, emitted.revision)
        assertEquals(MultiviewLayout.HERO_PLUS_5, emitted.layout)
        assertEquals("kc-buf", emitted.audioSoloFeedId)
        assertTrue(emitted.tiles.first { it.id == "kc-buf" }.isAudible)
        assertEquals(emitted, engine.current)
    }

    @Test
    fun stateHelpers_resolveTilesPosesAndFovFlags() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.HERO_PLUS_5,
            initialFeeds = sixFeeds(),
        )
        val state = engine.current
        assertEquals("Lakers vs Celtics", state.tileById("lal-bos")?.title)
        assertNull(state.tileById("nope"))
        assertNull(state.poseFor("nope"))
        assertNull(state.poseAtSlot(6))
        assertEquals("lal-bos", state.poseAtSlot(0)?.feedId)
        assertEquals("tb-tor", state.poseAtSlot(5)?.feedId)
        assertTrue(state.heroTile?.id == "lal-bos")
        assertFalse(state.hasAudioSolo)
        assertNull(state.audioSoloTile)
        assertTrue(state.allTilesFullyInFov)
        assertTrue(state.allTilesInComfortCone)
        state.tilePoses.forEach { pose ->
            assertTrue(pose.areaSqMeters > 0f)
            assertEquals(pose.horizontalEdgeDeg, abs(pose.yawDeg) + pose.angularWidthDeg / 2f, 0.0001f)
            assertEquals(pose.verticalEdgeDeg, abs(pose.elevationDeg) + pose.angularHeightDeg / 2f, 0.0001f)
            assertTrue(pose.slotLabel.isNotBlank())
        }
        val reference = sqrt(
            (AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f) * (AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f) +
                (AuraHardwareProfile.FOV_VERTICAL_DEG / 2f) * (AuraHardwareProfile.FOV_VERTICAL_DEG / 2f),
        )
        state.tilePoses.forEach { pose ->
            assertTrue(pose.horizontalEdgeDeg <= AuraHardwareProfile.FOV_HORIZONTAL_DEG / 2f + 0.01f)
            assertTrue(pose.verticalEdgeDeg <= AuraHardwareProfile.FOV_VERTICAL_DEG / 2f + 0.01f)
            val edgeDiagonal = sqrt(pose.horizontalEdgeDeg * pose.horizontalEdgeDeg + pose.verticalEdgeDeg * pose.verticalEdgeDeg)
            assertTrue(edgeDiagonal <= reference + 0.5f)
        }
    }

    @Test
    fun noOpOperations_neverChangeRevision() {
        val engine = SportsMultiviewEngine(
            initialLayout = MultiviewLayout.QUAD_2X2,
            initialFeeds = sixFeeds(),
        )
        val revision = engine.current.revision
        assertEquals(revision, engine.removeFeed("missing").revision)
        assertEquals(revision, engine.soloAudio("missing").revision)
        assertEquals(revision, engine.gazeSoloAudio("missing").revision)
        assertEquals(revision, engine.promoteToHero("missing").revision)
        assertEquals(revision, engine.pinScoreTicker("missing").revision)
        assertEquals(revision, engine.unpinScoreTicker("missing").revision)
        assertEquals(revision, engine.updateScore("missing", "1-1").revision)
        assertEquals(revision, engine.setFeedLive("missing", false).revision)
        assertEquals(revision, engine.clearAudioSolo().revision)
        assertEquals(revision, engine.setScoreTickerPinned(false).revision)
        assertEquals(revision, engine.handleVoiceCommand("").revision)
        assertEquals(revision, engine.handleVoiceCommand("nonsense command").revision)
        assertEquals(revision, engine.current.revision)
    }
}
