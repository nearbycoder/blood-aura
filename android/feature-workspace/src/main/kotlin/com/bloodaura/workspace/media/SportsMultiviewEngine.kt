package com.bloodaura.workspace.media

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.SpatialPose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan

/**
 * Multiview wall compositions for the Aura sports engine.
 *
 * Slot `0` is always the Hero (or primary) tile. Hero layouts give slot `0` a
 * large tile and arrange the remaining feeds on a rail; [QUAD_2X2] and
 * [SIDE_BY_SIDE_2] keep slot `0` as the swap target for promote-to-Hero.
 *
 * | Layout | Slots | Composition |
 * | --- | --- | --- |
 * | [QUAD_2X2] | 4 | 2 × 2 equal grid, row-major from top-left |
 * | [HERO_PLUS_3] | 4 | Large Hero on the left + 3-tile rail on the right |
 * | [HERO_PLUS_5] | 6 | Large Hero on the left + 5-tile rail on the right |
 * | [SIDE_BY_SIDE_2] | 2 | Two equal tiles left / right |
 */
enum class MultiviewLayout(
    val wire: String,
    val label: String,
    val slotCount: Int,
    val isHeroLayout: Boolean,
) {
    QUAD_2X2(wire = "quad_2x2", label = "Quad 2×2", slotCount = 4, isHeroLayout = false),
    HERO_PLUS_3(wire = "hero_plus_3", label = "Hero + 3", slotCount = 4, isHeroLayout = true),
    HERO_PLUS_5(wire = "hero_plus_5", label = "Hero + 5", slotCount = 6, isHeroLayout = true),
    SIDE_BY_SIDE_2(wire = "side_by_side_2", label = "Side by Side", slotCount = 2, isHeroLayout = false),
    ;

    val maxFeeds: Int get() = slotCount

    companion object {
        /** Resolves a wire value (or common alias) to a layout, or null if unknown. */
        fun fromWire(raw: String?): MultiviewLayout? {
            if (raw == null) return null
            val key = raw.trim().lowercase(Locale.US).replace('-', '_').replace(' ', '_')
            if (key.isEmpty()) return null
            return when (key) {
                "quad", "2x2", "quad2x2", "quad_2x2", "4way", "4_up" -> QUAD_2X2
                "hero_plus_3", "hero_3", "hero3", "hero_plus_three" -> HERO_PLUS_3
                "hero_plus_5", "hero_5", "hero5", "hero_plus_five" -> HERO_PLUS_5
                "side_by_side", "side_by_side_2", "sidebyside", "sbs", "two_up" -> SIDE_BY_SIDE_2
                else -> entries.firstOrNull { it.wire == key || it.name.lowercase(Locale.US) == key }
            }
        }
    }
}

/**
 * One live sports feed tile in the multiview wall.
 *
 * [audioSolo] and [muted] are normalized by [SportsMultiviewEngine]: at most
 * one active tile is audible, and it is the only tile with
 * `audioSolo == true && muted == false`. All other tiles are muted.
 *
 * [slotIndex] is the render slot in the active [MultiviewLayout]; benched
 * tiles (overflow when the layout has fewer slots than loaded feeds) carry
 * `-1`.
 */
data class LiveFeedTile(
    val id: String,
    val title: String = "",
    val league: String = "",
    val streamUrl: String = "",
    val scoreline: String = "",
    val isLive: Boolean = true,
    val audioSolo: Boolean = false,
    val muted: Boolean = true,
    val slotIndex: Int = 0,
) {
    /** True only for the tile currently carrying the solo audio stream. */
    val isAudible: Boolean get() = audioSolo && !muted

    /** True when the tile currently has a non-blank scoreline to ticker. */
    val hasScore: Boolean get() = scoreline.isNotBlank()

    /** True when the feed is loaded but parked outside the active wall. */
    val isBenched: Boolean get() = slotIndex < 0
}

/** One score line in the pinned live ticker. */
data class ScoreTickerEntry(
    val feedId: String,
    val title: String = "",
    val league: String = "",
    val scoreline: String = "",
    val isLive: Boolean = true,
    val pinned: Boolean = false,
    val slotIndex: Int = 0,
) {
    val hasScore: Boolean get() = scoreline.isNotBlank()

    val displayLabel: String
        get() = buildString {
            if (league.isNotBlank()) {
                append(league)
                append(" · ")
            }
            append(title)
            if (hasScore) {
                append(" — ")
                append(scoreline)
            }
        }
}

/**
 * Live score ticker state.
 *
 * [isPinned] pins the ticker HUD open. [pinnedFeedIds] locks individual
 * scorelines to the front of the ticker; pinned entries stay ahead of the
 * rotating unpinned entries so a pinned game is never scrolled away.
 */
data class ScoreTickerState(
    val isPinned: Boolean = false,
    val pinnedFeedIds: Set<String> = emptySet(),
    val entries: List<ScoreTickerEntry> = emptyList(),
    val rotationIndex: Int = 0,
) {
    val pinnedEntries: List<ScoreTickerEntry> get() = entries.filter { it.pinned }

    val unpinnedEntries: List<ScoreTickerEntry> get() = entries.filterNot { it.pinned }

    /** Pinned scorelines always win; otherwise the rotating entry is active. */
    val activeEntry: ScoreTickerEntry?
        get() = pinnedEntries.firstOrNull() ?: entries.getOrNull(rotationIndex)

    val activeFeedId: String? get() = activeEntry?.feedId

    val pinnedCount: Int get() = pinnedEntries.size

    val hasEntries: Boolean get() = entries.isNotEmpty()

    /** The ticker is only shown when it is pinned open and has feeds to show. */
    val isVisible: Boolean get() = isPinned && entries.isNotEmpty()

    fun entryFor(feedId: String): ScoreTickerEntry? = entries.firstOrNull { it.feedId == feedId }
}

/** Curved-canvas placement and FOV diagnostics for one active tile. */
data class MultiviewTilePose(
    val feedId: String,
    val slotIndex: Int,
    val isHero: Boolean,
    val slotLabel: String,
    val pose: SpatialPose,
    val yawDeg: Float,
    val elevationDeg: Float,
    val angularWidthDeg: Float,
    val angularHeightDeg: Float,
    val widthMeters: Float,
    val heightMeters: Float,
    val curveDeg: Float,
    val inFov: Boolean,
    val fullyInFov: Boolean,
    val inComfortCone: Boolean,
    val fullyInComfortCone: Boolean,
) {
    val areaSqMeters: Float get() = widthMeters * heightMeters

    /** Worst-case horizontal angle from forward to the tile edge. */
    val horizontalEdgeDeg: Float get() = abs(yawDeg) + angularWidthDeg / 2f

    /** Worst-case vertical angle from forward to the tile edge. */
    val verticalEdgeDeg: Float get() = abs(elevationDeg) + angularHeightDeg / 2f
}

/**
 * Pure geometry for the 4-Box / 6-Box Sports Multiview Wall.
 *
 * All tile poses live on a cylindrical canvas centered on the viewer
 * (`+X` right, `+Y` up, `+Z` forward, meters) and are constrained to XREAL
 * Aura's 70° diagonal FOV (61.4° horizontal × 40.7° vertical) with a 1° edge
 * safety margin. Tiles are 16:9 feeds curved to hug the cylinder; each pose's
 * `curveDeg` equals its angular width.
 */
object MultiviewGeometry {
    const val CANVAS_FOV_DEG: Float = AuraHardwareProfile.FOV_DIAGONAL_DEG
    const val HORIZONTAL_FOV_DEG: Float = AuraHardwareProfile.FOV_HORIZONTAL_DEG
    const val VERTICAL_FOV_DEG: Float = AuraHardwareProfile.FOV_VERTICAL_DEG
    const val COMFORT_CONE_H_DEG: Float = AuraHardwareProfile.COMFORT_CONE_H_DEG
    const val COMFORT_CONE_V_DEG: Float = AuraHardwareProfile.COMFORT_CONE_V_DEG

    const val TILE_ASPECT_RATIO: Float = 16f / 9f
    const val DEFAULT_VIEWING_DISTANCE_METERS: Float = 2.4f
    const val MIN_VIEWING_DISTANCE_METERS: Float = 1.2f
    const val MAX_VIEWING_DISTANCE_METERS: Float = 4.0f

    /** Angular safety margin kept between tile edges and the FOV boundary. */
    const val EDGE_MARGIN_DEG: Float = 1f

    /** Angular gap between neighboring tiles on the curved canvas. */
    const val TILE_GAP_DEG: Float = 1.2f

    /** Usable half-width of the canvas inside the 61.4° horizontal FOV. */
    const val CANVAS_HALF_WIDTH_DEG: Float = HORIZONTAL_FOV_DEG / 2f - EDGE_MARGIN_DEG

    /** Usable half-height of the canvas inside the 40.7° vertical FOV. */
    const val CANVAS_HALF_HEIGHT_DEG: Float = VERTICAL_FOV_DEG / 2f - EDGE_MARGIN_DEG

    private const val EPSILON_DEG: Float = 0.01f
    private const val HERO_PLUS_5_HERO_WIDTH_DEG: Float = 33f

    /** One tile rectangle in angular canvas coordinates. */
    data class SlotRect(
        val slotIndex: Int,
        val yawDeg: Float,
        val elevationDeg: Float,
        val widthDeg: Float,
        val heightDeg: Float,
    )

    /** Clamps viewing distance to the supported range; NaN falls back to default. */
    fun clampViewingDistance(meters: Float): Float =
        if (meters.isNaN()) {
            DEFAULT_VIEWING_DISTANCE_METERS
        } else {
            meters.coerceIn(MIN_VIEWING_DISTANCE_METERS, MAX_VIEWING_DISTANCE_METERS)
        }

    /** Angular grid for each slot of [layout]; indices match `slotIndex`. */
    fun slotRects(layout: MultiviewLayout): List<SlotRect> = when (layout) {
        MultiviewLayout.QUAD_2X2 -> {
            val tileWidth = (CANVAS_HALF_WIDTH_DEG * 2f - TILE_GAP_DEG) / 2f
            val tileHeight = tileWidth / TILE_ASPECT_RATIO
            val colX = CANVAS_HALF_WIDTH_DEG - tileWidth / 2f
            val rowY = (tileHeight + TILE_GAP_DEG) / 2f
            listOf(
                SlotRect(0, -colX, rowY, tileWidth, tileHeight),
                SlotRect(1, colX, rowY, tileWidth, tileHeight),
                SlotRect(2, -colX, -rowY, tileWidth, tileHeight),
                SlotRect(3, colX, -rowY, tileWidth, tileHeight),
            )
        }

        MultiviewLayout.SIDE_BY_SIDE_2 -> {
            val tileWidth = (CANVAS_HALF_WIDTH_DEG * 2f - TILE_GAP_DEG) / 2f
            val tileHeight = tileWidth / TILE_ASPECT_RATIO
            val colX = CANVAS_HALF_WIDTH_DEG - tileWidth / 2f
            listOf(
                SlotRect(0, -colX, 0f, tileWidth, tileHeight),
                SlotRect(1, colX, 0f, tileWidth, tileHeight),
            )
        }

        MultiviewLayout.HERO_PLUS_3 -> {
            val sideHeight = (CANVAS_HALF_HEIGHT_DEG * 2f - TILE_GAP_DEG * 2f) / 3f
            val sideWidth = sideHeight * TILE_ASPECT_RATIO
            val sideX = CANVAS_HALF_WIDTH_DEG - sideWidth / 2f
            val heroWidth = CANVAS_HALF_WIDTH_DEG * 2f - TILE_GAP_DEG - sideWidth
            val heroHeight = heroWidth / TILE_ASPECT_RATIO
            val heroX = -CANVAS_HALF_WIDTH_DEG + heroWidth / 2f
            val rowStep = sideHeight + TILE_GAP_DEG
            listOf(
                SlotRect(0, heroX, 0f, heroWidth, heroHeight),
                SlotRect(1, sideX, rowStep, sideWidth, sideHeight),
                SlotRect(2, sideX, 0f, sideWidth, sideHeight),
                SlotRect(3, sideX, -rowStep, sideWidth, sideHeight),
            )
        }

        MultiviewLayout.HERO_PLUS_5 -> {
            val sideHeight = (CANVAS_HALF_HEIGHT_DEG * 2f - TILE_GAP_DEG * 4f) / 5f
            val sideWidth = sideHeight * TILE_ASPECT_RATIO
            val sideX = CANVAS_HALF_WIDTH_DEG - sideWidth / 2f
            val heroWidth = CANVAS_HALF_WIDTH_DEG * 2f - TILE_GAP_DEG - sideWidth
            val heroHeight = heroWidth / TILE_ASPECT_RATIO
            val heroX = -CANVAS_HALF_WIDTH_DEG + heroWidth / 2f
            val rowStep = sideHeight + TILE_GAP_DEG
            val topRowY = CANVAS_HALF_HEIGHT_DEG - sideHeight / 2f
            listOf(
                SlotRect(0, heroX, 0f, heroWidth, heroHeight),
                SlotRect(1, sideX, topRowY, sideWidth, sideHeight),
                SlotRect(2, sideX, topRowY - rowStep, sideWidth, sideHeight),
                SlotRect(3, sideX, topRowY - rowStep * 2f, sideWidth, sideHeight),
                SlotRect(4, sideX, topRowY - rowStep * 3f, sideWidth, sideHeight),
                SlotRect(5, sideX, topRowY - rowStep * 4f, sideWidth, sideHeight),
            )
        }
    }

    /** Human-readable slot label for HUD overlays and accessibility. */
    fun slotLabel(layout: MultiviewLayout, slotIndex: Int): String = when (layout) {
        MultiviewLayout.QUAD_2X2 -> when (slotIndex) {
            0 -> "Hero (Top Left)"
            1 -> "Top Right"
            2 -> "Bottom Left"
            3 -> "Bottom Right"
            else -> "Bench"
        }

        MultiviewLayout.SIDE_BY_SIDE_2 -> when (slotIndex) {
            0 -> "Hero (Left)"
            1 -> "Right"
            else -> "Bench"
        }

        MultiviewLayout.HERO_PLUS_3 -> when (slotIndex) {
            0 -> "Hero"
            in 1..3 -> "Rail $slotIndex"
            else -> "Bench"
        }

        MultiviewLayout.HERO_PLUS_5 -> when (slotIndex) {
            0 -> "Hero"
            in 1..5 -> "Rail $slotIndex"
            else -> "Bench"
        }
    }

    /**
     * Computes curved tile poses for every active tile in [tiles].
     * Tiles are matched by `slotIndex`; invalid slots are skipped.
     */
    fun computePoses(
        layout: MultiviewLayout,
        tiles: List<LiveFeedTile>,
        viewingDistanceMeters: Float = DEFAULT_VIEWING_DISTANCE_METERS,
    ): List<MultiviewTilePose> {
        if (tiles.isEmpty()) return emptyList()
        val radius = clampViewingDistance(viewingDistanceMeters)
        val bySlot = tiles.associateBy { it.slotIndex }
        val halfFovH = HORIZONTAL_FOV_DEG / 2f
        val halfFovV = VERTICAL_FOV_DEG / 2f
        val halfComfortH = COMFORT_CONE_H_DEG / 2f
        val halfComfortV = COMFORT_CONE_V_DEG / 2f
        val poses = ArrayList<MultiviewTilePose>(layout.slotCount)
        for (rect in slotRects(layout)) {
            val tile = bySlot[rect.slotIndex] ?: continue
            val widthMeters = radius * Math.toRadians(rect.widthDeg.toDouble()).toFloat()
            val heightMeters = widthMeters / TILE_ASPECT_RATIO
            val angularHeightDeg = Math.toDegrees(
                2.0 * atan((heightMeters / 2f / radius).toDouble()),
            ).toFloat()
            val curveDeg = rect.widthDeg.coerceIn(0f, AuraHardwareProfile.MAX_CURVE_DEG)
            val pose = SpatialPose.fromSpherical(
                yawDeg = rect.yawDeg,
                elevationDeg = rect.elevationDeg,
                radiusMeters = radius,
                widthMeters = widthMeters,
                aspectRatio = TILE_ASPECT_RATIO,
                curveDeg = curveDeg,
            )
            val absYaw = abs(rect.yawDeg)
            val absElevation = abs(rect.elevationDeg)
            val halfWidth = rect.widthDeg / 2f
            val halfHeight = angularHeightDeg / 2f
            val inFov = absYaw <= halfFovH + EPSILON_DEG && absElevation <= halfFovV + EPSILON_DEG
            val fullyInFov = absYaw + halfWidth <= halfFovH + EPSILON_DEG &&
                absElevation + halfHeight <= halfFovV + EPSILON_DEG
            val inComfort = absYaw <= halfComfortH + EPSILON_DEG &&
                absElevation <= halfComfortV + EPSILON_DEG
            val fullyInComfort = absYaw + halfWidth <= halfComfortH + EPSILON_DEG &&
                absElevation + halfHeight <= halfComfortV + EPSILON_DEG
            poses += MultiviewTilePose(
                feedId = tile.id,
                slotIndex = rect.slotIndex,
                isHero = rect.slotIndex == 0,
                slotLabel = slotLabel(layout, rect.slotIndex),
                pose = pose,
                yawDeg = rect.yawDeg,
                elevationDeg = rect.elevationDeg,
                angularWidthDeg = rect.widthDeg,
                angularHeightDeg = angularHeightDeg,
                widthMeters = widthMeters,
                heightMeters = heightMeters,
                curveDeg = curveDeg,
                inFov = inFov,
                fullyInFov = fullyInFov,
                inComfortCone = inComfort,
                fullyInComfortCone = fullyInComfort,
            )
        }
        return poses
    }
}

/**
 * Immutable snapshot of the 4-Box / 6-Box Sports Multiview Wall.
 *
 * [tiles] are the active feeds occupying slots `0 until layout.slotCount`
 * (sorted by slot); [benchedTiles] are loaded feeds waiting for a larger
 * layout. [heroFeedId] is always the slot-0 tile. [audioSoloFeedId] is the one
 * audible feed (or null when every feed is muted).
 */
data class MultiviewState(
    val layout: MultiviewLayout = MultiviewLayout.QUAD_2X2,
    val tiles: List<LiveFeedTile> = emptyList(),
    val benchedTiles: List<LiveFeedTile> = emptyList(),
    val tilePoses: List<MultiviewTilePose> = emptyList(),
    val heroFeedId: String? = null,
    val audioSoloFeedId: String? = null,
    val gazeFocusedFeedId: String? = null,
    val scoreTicker: ScoreTickerState = ScoreTickerState(),
    val viewingDistanceMeters: Float = MultiviewGeometry.DEFAULT_VIEWING_DISTANCE_METERS,
    val revision: Long = 0L,
    val updatedAtMillis: Long = 0L,
) {
    /** All loaded feeds (active wall followed by bench). */
    val allTiles: List<LiveFeedTile> get() = tiles + benchedTiles

    val maxSlots: Int get() = layout.slotCount

    val tileCount: Int get() = tiles.size

    val liveCount: Int get() = tiles.count { it.isLive }

    val heroTile: LiveFeedTile? get() = tiles.firstOrNull { it.slotIndex == 0 }

    val audioSoloTile: LiveFeedTile? get() = tiles.firstOrNull { it.id == audioSoloFeedId }

    val hasAudioSolo: Boolean get() = audioSoloFeedId != null

    val canvasFovDeg: Float get() = MultiviewGeometry.CANVAS_FOV_DEG

    val allTilesFullyInFov: Boolean
        get() = tilePoses.isNotEmpty() && tilePoses.all { it.fullyInFov }

    val allTilesInComfortCone: Boolean
        get() = tilePoses.isNotEmpty() && tilePoses.all { it.inComfortCone }

    fun tileById(feedId: String): LiveFeedTile? = allTiles.firstOrNull { it.id == feedId }

    fun poseFor(feedId: String): MultiviewTilePose? = tilePoses.firstOrNull { it.feedId == feedId }

    fun poseAtSlot(slotIndex: Int): MultiviewTilePose? = tilePoses.firstOrNull { it.slotIndex == slotIndex }
}

/**
 * Stateful engine for the 4-Box / 6-Box Sports Multiview Wall on XREAL Aura.
 *
 * Owns:
 *  - the active [MultiviewLayout] and slot assignment (with a 6-feed bench),
 *  - one-tap / voice promote-to-Hero swaps,
 *  - instant gaze / voice audio-solo switching that mutes every other feed,
 *  - curved 70° FOV tile poses derived from [MultiviewGeometry],
 *  - the live score ticker with per-feed pinning and rotation.
 *
 * Every mutation emits a new normalized [MultiviewState] through [state];
 * no-op mutations leave the state and [MultiviewState.revision] unchanged.
 */
class SportsMultiviewEngine(
    initialLayout: MultiviewLayout = MultiviewLayout.QUAD_2X2,
    initialFeeds: List<LiveFeedTile> = emptyList(),
    initialViewingDistanceMeters: Float = MultiviewGeometry.DEFAULT_VIEWING_DISTANCE_METERS,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val onAudioRouteChanged: (String?) -> Unit = {},
    private val onHeroChanged: (String?) -> Unit = {},
    private val onStateChanged: (MultiviewState) -> Unit = {},
) {
    private val _state: MutableStateFlow<MultiviewState>
    val state: StateFlow<MultiviewState> get() = _state

    val current: MultiviewState get() = _state.value

    init {
        val timestamp = nowMillis()
        val seedFeeds = initialFeeds.take(MAX_FEEDS).mapIndexed { index, tile ->
            tile.copy(slotIndex = index)
        }
        val seedSolo = seedFeeds.lastOrNull { it.audioSolo }?.id
        val seed = MultiviewState(
            layout = initialLayout,
            tiles = seedFeeds,
            audioSoloFeedId = seedSolo,
            viewingDistanceMeters = initialViewingDistanceMeters,
            updatedAtMillis = timestamp,
        )
        _state = MutableStateFlow(normalize(seed, revision = 0L, updatedAtMillis = timestamp))
    }

    // ── Layout & canvas ──────────────────────────────────────────────────────

    /**
     * Switches the wall composition. Feeds beyond the new capacity are benched
     * in order and return when a larger layout is selected. If the audio-solo
     * feed is benched, audio solo is cleared and every remaining feed is muted.
     */
    fun setLayout(layout: MultiviewLayout): MultiviewState = commit { state ->
        if (state.layout == layout) {
            state
        } else {
            withOrderedFeeds(state.copy(layout = layout), state.orderedFeeds())
        }
    }

    /** Moves the curved canvas closer / farther; clamped to 1.2–4.0 m. */
    fun setViewingDistanceMeters(meters: Float): MultiviewState = commit { state ->
        if (state.viewingDistanceMeters == meters) state else state.copy(viewingDistanceMeters = meters)
    }

    /** Convenience alias for [setViewingDistanceMeters]. */
    fun setViewingDistance(meters: Float): MultiviewState = setViewingDistanceMeters(meters)

    // ── Feeds ───────────────────────────────────────────────────────────────

    /**
     * Replaces the loaded roster with [feeds] (up to 6). The last feed flagged
     * `audioSolo` becomes the solo feed; otherwise the existing solo feed is
     * retained when it is still in the roster.
     */
    fun setFeeds(feeds: List<LiveFeedTile>): MultiviewState = commit { state ->
        val sanitized = feeds.filter { it.id.isNotBlank() }.distinctBy { it.id }.take(MAX_FEEDS)
        val flaggedSolo = sanitized.lastOrNull { it.audioSolo }?.id
        val retainedSolo = state.audioSoloFeedId?.takeIf { id -> sanitized.any { it.id == id } }
        val ordered = sanitized.mapIndexed { index, tile -> tile.copy(slotIndex = index) }
        withOrderedFeeds(state, ordered, soloId = flaggedSolo ?: retainedSolo)
    }

    /**
     * Adds a feed to the wall (or updates an existing feed with the same id).
     * New feeds fill the active slots first, then the bench; up to 6 total.
     * A tile added with `audioSolo = true` becomes the one audible feed.
     */
    fun addFeed(tile: LiveFeedTile): MultiviewState = commit { state ->
        if (tile.id.isBlank()) return@commit state
        val ordered = state.orderedFeeds().toMutableList()
        val existingIndex = ordered.indexOfFirst { it.id == tile.id }
        val existing = ordered.getOrNull(existingIndex)
        if (existing != null) {
            ordered[existingIndex] = tile.copy(slotIndex = existing.slotIndex)
        } else {
            if (ordered.size >= MAX_FEEDS) return@commit state
            ordered.add(tile.copy(slotIndex = ordered.size))
        }
        val targetIndex = ordered.indexOfFirst { it.id == tile.id }
        val willBeActive = targetIndex in 0 until state.layout.slotCount
        val soloId = when {
            tile.audioSolo && willBeActive -> tile.id
            existing != null && state.audioSoloFeedId == existing.id && willBeActive -> tile.id
            else -> state.audioSoloFeedId
        }
        withOrderedFeeds(state, ordered, soloId = soloId)
    }

    /** Removes a feed, compacts slots and promotes the first benched feed if needed. */
    fun removeFeed(feedId: String): MultiviewState = commit { state ->
        val ordered = state.orderedFeeds()
        if (ordered.none { it.id == feedId }) return@commit state
        val remaining = ordered.filterNot { it.id == feedId }
        val soloId = state.audioSoloFeedId?.takeIf { it != feedId }
        withOrderedFeeds(state, remaining, soloId = soloId)
    }

    /** Updates a feed's live scoreline; also refreshes any ticker entry. */
    fun updateScore(feedId: String, scoreline: String): MultiviewState = commit { state ->
        val ordered = state.orderedFeeds()
        if (ordered.none { it.id == feedId }) return@commit state
        val updated = ordered.map { tile ->
            if (tile.id == feedId) tile.copy(scoreline = scoreline) else tile
        }
        withOrderedFeeds(state, updated)
    }

    /** Marks a feed live or ended; the score ticker reflects the new status. */
    fun setFeedLive(feedId: String, isLive: Boolean): MultiviewState = commit { state ->
        val ordered = state.orderedFeeds()
        if (ordered.none { it.id == feedId }) return@commit state
        val updated = ordered.map { tile ->
            if (tile.id == feedId) tile.copy(isLive = isLive) else tile
        }
        withOrderedFeeds(state, updated)
    }

    // ── Audio solo (one-tap / gaze / voice) ────────────────────────────────

    /**
     * Makes [feedId] the sole audible feed: it is unmuted with `audioSolo = true`
     * while every other active feed (and every benched feed) is muted.
     */
    fun soloAudio(feedId: String): MultiviewState = commit { state ->
        if (state.tiles.none { it.id == feedId }) return@commit state
        if (state.audioSoloFeedId == feedId) {
            state
        } else {
            state.copy(audioSoloFeedId = feedId, gazeFocusedFeedId = null)
        }
    }

    /** Alias for [soloAudio] for voice / route-switch call sites. */
    fun switchAudioSolo(feedId: String): MultiviewState = soloAudio(feedId)

    /** Mutes every feed and clears the solo audio route. */
    fun clearAudioSolo(): MultiviewState = commit { state ->
        if (state.audioSoloFeedId == null && state.gazeFocusedFeedId == null) {
            state
        } else {
            state.copy(audioSoloFeedId = null, gazeFocusedFeedId = null)
        }
    }

    /** One-tap toggle: selects solo audio, or clears it when already solo. */
    fun toggleAudioSolo(feedId: String): MultiviewState {
        val snapshot = _state.value
        if (snapshot.tiles.none { it.id == feedId }) return snapshot
        return if (snapshot.audioSoloFeedId == feedId) clearAudioSolo() else soloAudio(feedId)
    }

    /**
     * Explicit mute control. Unmuting a feed solos it (all others mute);
     * muting the solo feed clears the solo route; muting a muted feed is a no-op.
     */
    fun setTileMuted(feedId: String, muted: Boolean): MultiviewState {
        val snapshot = _state.value
        if (snapshot.tiles.none { it.id == feedId }) return snapshot
        return if (muted) {
            if (snapshot.audioSoloFeedId == feedId) clearAudioSolo() else snapshot
        } else {
            soloAudio(feedId)
        }
    }

    /**
     * Instant gaze audio-solo: focusing an active tile immediately routes audio
     * to it and mutes every other feed. Gaze switches are O(1) state swaps.
     */
    fun gazeSoloAudio(feedId: String): MultiviewState = commit { state ->
        if (state.tiles.none { it.id == feedId }) return@commit state
        if (state.audioSoloFeedId == feedId && state.gazeFocusedFeedId == feedId) {
            state
        } else {
            state.copy(audioSoloFeedId = feedId, gazeFocusedFeedId = feedId)
        }
    }

    /** Alias for [gazeSoloAudio]. */
    fun onGazeTarget(feedId: String): MultiviewState = gazeSoloAudio(feedId)

    // ── Promote-to-Hero ────────────────────────────────────────────────────

    /**
     * Swaps [feedId] into slot 0 (the Hero tile), sending the current slot-0
     * tile to the promoted feed's old slot. A benched feed swaps with the Hero
     * and sends the old Hero to the bench. Poses recompute for the swap.
     */
    fun promoteToHero(feedId: String): MultiviewState = commit { state ->
        val ordered = state.orderedFeeds().toMutableList()
        val targetIndex = ordered.indexOfFirst { it.id == feedId }
        if (targetIndex <= 0) return@commit state
        val hero = ordered[0]
        val target = ordered[targetIndex]
        ordered[0] = target
        ordered[targetIndex] = hero
        withOrderedFeeds(state, ordered)
    }

    /** Promotes the active tile at [slotIndex] to the Hero slot. */
    fun promoteSlotToHero(slotIndex: Int): MultiviewState {
        val tile = current.tiles.firstOrNull { it.slotIndex == slotIndex } ?: return current
        return promoteToHero(tile.id)
    }

    /** Alias for [promoteToHero]. */
    fun swapToHero(feedId: String): MultiviewState = promoteToHero(feedId)

    // ── Live score ticker ──────────────────────────────────────────────────

    /**
     * Pins [feedId]'s live scoreline to the front of the ticker and pins the
     * ticker HUD open. Works for active and benched feeds.
     */
    fun pinScoreTicker(feedId: String): MultiviewState = commit { state ->
        if (state.allTiles.none { it.id == feedId }) return@commit state
        val pins = state.scoreTicker.pinnedFeedIds + feedId
        if (state.scoreTicker.isPinned && pins == state.scoreTicker.pinnedFeedIds) {
            state
        } else {
            state.copy(scoreTicker = state.scoreTicker.copy(isPinned = true, pinnedFeedIds = pins))
        }
    }

    /** Removes [feedId]'s pinned scoreline; the ticker stays pinned open. */
    fun unpinScoreTicker(feedId: String): MultiviewState = commit { state ->
        if (feedId !in state.scoreTicker.pinnedFeedIds) return@commit state
        val pins = LinkedHashSet(state.scoreTicker.pinnedFeedIds).apply { remove(feedId) }
        state.copy(scoreTicker = state.scoreTicker.copy(pinnedFeedIds = pins))
    }

    /** Toggles a single feed's scoreline pin. */
    fun toggleScoreTickerPin(feedId: String): MultiviewState {
        val snapshot = _state.value
        if (snapshot.allTiles.none { it.id == feedId }) return snapshot
        return if (feedId in snapshot.scoreTicker.pinnedFeedIds) {
            unpinScoreTicker(feedId)
        } else {
            pinScoreTicker(feedId)
        }
    }

    /** Pins or unpins the whole ticker HUD; per-feed score pins are remembered. */
    fun setScoreTickerPinned(pinned: Boolean): MultiviewState = commit { state ->
        if (state.scoreTicker.isPinned == pinned) {
            state
        } else {
            state.copy(scoreTicker = state.scoreTicker.copy(isPinned = pinned))
        }
    }

    /** Toggles whether the score ticker is pinned open. */
    fun toggleScoreTickerPinned(): MultiviewState =
        setScoreTickerPinned(!current.scoreTicker.isPinned)

    /**
     * Advances the rotating ticker position. Pinned entries stay at the front,
     * so the active pinned scoreline never scrolls away.
     */
    fun advanceScoreTicker(): MultiviewState = commit { state ->
        val size = state.scoreTicker.entries.size
        if (size <= 1) return@commit state
        val nextIndex = (state.scoreTicker.rotationIndex + 1) % size
        state.copy(scoreTicker = state.scoreTicker.copy(rotationIndex = nextIndex))
    }

    // ── Voice commands ─────────────────────────────────────────────────────

    /**
     * Applies a natural-language multiview voice command and returns the
     * resulting state. Supported intents include:
     *  - "switch to quad view" / "side by side" / "hero plus three" / "hero plus five",
     *  - "promote Lakers to hero" / "make Chiefs the hero",
     *  - "solo audio on ESPN" / "solo Lakers" / "mute all" / "mute Chiefs",
     *  - "pin score ticker" / "unpin ticker" / "pin Lakers score" / "unpin Lakers score",
     *  - "next ticker", "gaze Lakers" / "look at Lakers".
     *
     * Unrecognized phrases (or unmatched feed names) are no-ops.
     */
    fun handleVoiceCommand(phrase: String): MultiviewState {
        val raw = phrase.trim()
        if (raw.isEmpty()) return current
        val normalized = normalizePhrase(raw)

        parseLayoutCommand(normalized)?.let { layout ->
            return setLayout(layout)
        }

        val wantsUnpin = normalized.contains("unpin") ||
            normalized.contains("unlock") ||
            normalized.contains("hide") ||
            normalized.contains("remove pin")
        val wantsPin = !wantsUnpin && (
            normalized.contains("pin") ||
                normalized.contains("lock") ||
                normalized.contains("show")
            )

        if (normalized.contains("ticker")) {
            if (wantsUnpin) return setScoreTickerPinned(false)
            if (wantsPin) {
                val feed = resolveFeed(normalized, activeOnly = false)
                return if (feed != null) pinScoreTicker(feed.id) else setScoreTickerPinned(true)
            }
            if (normalized.contains("next") || normalized.contains("rotate") || normalized.contains("scroll")) {
                return advanceScoreTicker()
            }
        }

        if (normalized.contains("unmute all")) return current
        if (normalized.contains("mute all") ||
            normalized.contains("mute everything") ||
            normalized.contains("silence") ||
            normalized.contains("clear audio") ||
            normalized.contains("unsolo") ||
            normalized.contains("solo off") ||
            normalized.contains("audio off")
        ) {
            return clearAudioSolo()
        }

        if (wantsPin) {
            val feed = resolveFeed(normalized, activeOnly = false)
            if (feed != null && (normalized.contains("score") || normalized.contains("scoreline"))) {
                return pinScoreTicker(feed.id)
            }
            if (normalized.contains("ticker")) return setScoreTickerPinned(true)
        }

        if (wantsUnpin) {
            val feed = resolveFeed(normalized, activeOnly = false)
            if (feed != null && (normalized.contains("score") || normalized.contains("scoreline"))) {
                return unpinScoreTicker(feed.id)
            }
            if (normalized.contains("ticker")) return setScoreTickerPinned(false)
        }

        val audioIntent = normalized.contains("solo") ||
            normalized.contains("audio") ||
            normalized.contains("listen") ||
            normalized.contains("hear") ||
            normalized.contains("unmute") ||
            normalized.contains("mute")
        if (audioIntent) {
            val feed = resolveFeed(normalized, activeOnly = true)
            if (feed != null) {
                val isMuteOnly = normalized.contains("mute") &&
                    !normalized.contains("unmute") &&
                    !normalized.contains("solo")
                return if (isMuteOnly) setTileMuted(feed.id, true) else soloAudio(feed.id)
            }
        }

        val heroIntent = normalized.contains("promote") ||
            normalized.contains("to hero") ||
            normalized.startsWith("hero ") ||
            (normalized.contains("hero") && (
                normalized.contains("make") ||
                    normalized.contains("swap") ||
                    normalized.contains("switch") ||
                    normalized.contains("move") ||
                    normalized.contains("put") ||
                    normalized.contains("send") ||
                    normalized.contains("slot")
                ))
        if (heroIntent) {
            val feed = resolveFeed(normalized, activeOnly = false)
                ?: current.tiles.firstOrNull { it.id == current.gazeFocusedFeedId }
                ?: current.audioSoloTile
            if (feed != null) return promoteToHero(feed.id)
        }

        if (normalized.contains("gaze") || normalized.contains("look at") || normalized.contains("focus on")) {
            val feed = resolveFeed(normalized, activeOnly = true)
            if (feed != null) return gazeSoloAudio(feed.id)
        }

        return current
    }

    /** Alias for [handleVoiceCommand]. */
    fun applyVoiceCommand(phrase: String): MultiviewState = handleVoiceCommand(phrase)

    // ── Internal plumbing ──────────────────────────────────────────────────

    private fun commit(transform: (MultiviewState) -> MultiviewState): MultiviewState {
        val before = _state.value
        val normalized = normalize(transform(before), before.revision, before.updatedAtMillis)
        if (normalized == before) return before
        val next = normalized.copy(
            revision = before.revision + 1L,
            updatedAtMillis = nowMillis(),
        )
        _state.value = next
        if (next.audioSoloFeedId != before.audioSoloFeedId) {
            onAudioRouteChanged(next.audioSoloFeedId)
        }
        if (next.heroFeedId != before.heroFeedId) {
            onHeroChanged(next.heroFeedId)
        }
        onStateChanged(next)
        return next
    }

    private fun MultiviewState.orderedFeeds(): List<LiveFeedTile> =
        tiles.sortedBy { it.slotIndex } + benchedTiles

    private fun withOrderedFeeds(
        state: MultiviewState,
        ordered: List<LiveFeedTile>,
        soloId: String? = state.audioSoloFeedId,
    ): MultiviewState {
        val capacity = state.layout.slotCount
        val limited = ordered.take(MAX_FEEDS)
        val active = limited.take(capacity).mapIndexed { index, tile ->
            tile.copy(slotIndex = index)
        }
        val bench = limited.drop(capacity).map { tile ->
            tile.copy(slotIndex = -1)
        }
        return state.copy(
            tiles = active,
            benchedTiles = bench,
            audioSoloFeedId = soloId,
        )
    }

    private fun normalize(
        draft: MultiviewState,
        revision: Long,
        updatedAtMillis: Long,
    ): MultiviewState {
        val layout = draft.layout
        val ordered = (draft.tiles.sortedBy { it.slotIndex } + draft.benchedTiles)
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
            .take(MAX_FEEDS)
        val capacity = layout.slotCount
        val activeBase = ordered.take(capacity)
        val benchBase = ordered.drop(capacity)

        val soloId = draft.audioSoloFeedId?.takeIf { id -> activeBase.any { it.id == id } }
        val active = activeBase.mapIndexed { index, tile ->
            tile.copy(
                slotIndex = index,
                audioSolo = tile.id == soloId,
                muted = tile.id != soloId,
            )
        }
        val benched = benchBase.map { tile ->
            tile.copy(slotIndex = -1, audioSolo = false, muted = true)
        }
        val gazeId = draft.gazeFocusedFeedId?.takeIf { it == soloId }

        val distance = MultiviewGeometry.clampViewingDistance(draft.viewingDistanceMeters)
        val poses = MultiviewGeometry.computePoses(layout, active, distance)

        val allOrdered = active + benched
        val validIds = allOrdered.mapTo(HashSet()) { it.id }
        val pinnedIds = LinkedHashSet<String>()
        for (id in draft.scoreTicker.pinnedFeedIds) {
            if (id in validIds) pinnedIds += id
        }
        val rawEntries = allOrdered.map { tile ->
            ScoreTickerEntry(
                feedId = tile.id,
                title = tile.title,
                league = tile.league,
                scoreline = tile.scoreline,
                isLive = tile.isLive,
                pinned = tile.id in pinnedIds,
                slotIndex = tile.slotIndex,
            )
        }
        val entries = rawEntries.filter { it.pinned } + rawEntries.filterNot { it.pinned }
        val rotationIndex = if (entries.isEmpty()) {
            0
        } else {
            ((draft.scoreTicker.rotationIndex % entries.size) + entries.size) % entries.size
        }
        val ticker = draft.scoreTicker.copy(
            pinnedFeedIds = pinnedIds,
            entries = entries,
            rotationIndex = rotationIndex,
        )

        return draft.copy(
            layout = layout,
            tiles = active,
            benchedTiles = benched,
            tilePoses = poses,
            heroFeedId = active.firstOrNull()?.id,
            audioSoloFeedId = soloId,
            gazeFocusedFeedId = gazeId,
            scoreTicker = ticker,
            viewingDistanceMeters = distance,
            revision = revision,
            updatedAtMillis = updatedAtMillis,
        )
    }

    private fun normalizePhrase(phrase: String): String =
        phrase.lowercase(Locale.US)
            .replace('+', ' ')
            .replace('-', ' ')
            .replace('_', ' ')
            .replace(WHITESPACE_REGEX, " ")
            .trim()

    private fun parseLayoutCommand(normalized: String): MultiviewLayout? {
        if (normalized.contains("side by side") ||
            normalized.contains("sidebyside") ||
            normalized.contains("split screen")
        ) {
            return MultiviewLayout.SIDE_BY_SIDE_2
        }
        if (HERO_PLUS_5_REGEX.containsMatchIn(normalized) ||
            normalized.contains("six way") ||
            normalized.contains("6 way")
        ) {
            return MultiviewLayout.HERO_PLUS_5
        }
        if (HERO_PLUS_3_REGEX.containsMatchIn(normalized) ||
            normalized.contains("hero layout") ||
            normalized.contains("hero view")
        ) {
            return MultiviewLayout.HERO_PLUS_3
        }
        if (normalized.contains("quad") ||
            normalized.contains("2x2") ||
            normalized.contains("2 by 2") ||
            normalized.contains("four way") ||
            normalized.contains("4 way")
        ) {
            return MultiviewLayout.QUAD_2X2
        }
        return null
    }

    private fun tokenize(text: String): List<String> =
        text.lowercase(Locale.US)
            .split(TOKEN_SPLIT_REGEX)
            .filter { it.isNotEmpty() }

    private fun resolveFeed(phrase: String, activeOnly: Boolean): LiveFeedTile? {
        val phraseTokens = tokenize(phrase).filterNot { it in VOICE_STOP_WORDS }.toSet()
        if (phraseTokens.isEmpty()) return null
        val candidates = if (activeOnly) current.tiles else current.allTiles
        var best: LiveFeedTile? = null
        var bestScore = 0
        for (feed in candidates) {
            val fieldTokens = tokenize(feed.id) + tokenize(feed.title) + tokenize(feed.league)
            if (fieldTokens.isEmpty()) continue
            val fieldSet = fieldTokens.toSet()
            var score = phraseTokens.count { it in fieldSet }
            if (score == 0) continue
            val idWords = tokenize(feed.id)
            if (idWords.isNotEmpty() && idWords.all { it in phraseTokens || it in VOICE_STOP_WORDS }) {
                score += 5
            }
            val titleWords = tokenize(feed.title).filterNot { it in VOICE_STOP_WORDS }
            if (titleWords.isNotEmpty() && titleWords.all { it in phraseTokens }) {
                score += 3
            }
            if (score > bestScore) {
                bestScore = score
                best = feed
            }
        }
        return best
    }

    companion object {
        const val MAX_FEEDS: Int = 6

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val TOKEN_SPLIT_REGEX = Regex("[^a-z0-9]+")
        private val HERO_PLUS_5_REGEX = Regex("\\bhero\\s*(?:plus|and|with)?\\s*(?:5|five)\\b")
        private val HERO_PLUS_3_REGEX = Regex("\\bhero\\s*(?:plus|and|with)?\\s*(?:3|three)\\b")

        private val VOICE_STOP_WORDS: Set<String> = setOf(
            "the", "a", "an", "to", "on", "of", "in", "for", "and", "with", "at", "it", "this", "that",
            "please", "feed", "game", "audio", "solo", "mute", "unmute", "unmuted", "switch", "swap",
            "promote", "make", "hero", "pin", "unpin", "ticker", "score", "scoreline", "layout", "view",
            "quad", "side", "by", "plus", "show", "hide", "listen", "hear", "all", "clear", "mode",
            "next", "rotate", "scroll", "gaze", "look", "focus", "vs", "versus", "lock", "unlock",
            "silence", "unsolo", "off", "split", "screen", "move", "change", "put",
        )
    }
}
