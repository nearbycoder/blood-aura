package com.bloodaura.workspace.perf

import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WorkspaceLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.floor

class LayoutMemoCacheTest {

    // ── LayoutCacheKey ───────────────────────────────────────────────────────

    private fun window(
        id: String = "w1",
        aspect: Float = 1.6f,
        width: Float = 0.68f,
        pinned: Boolean = false,
        pinnedPose: SpatialPose? = null,
    ) = LayoutWindowKey(
        id = id,
        aspectRatio = aspect,
        widthMeters = width,
        pinned = pinned,
        pinnedPose = pinnedPose,
    )

    private fun key(
        layout: WorkspaceLayout = WorkspaceLayout.PANORAMIC_ARC,
        windows: List<LayoutWindowKey> = listOf(window("w1"), window("w2")),
        radius: Float = layout.defaultRadiusMeters,
        curve: Float = layout.defaultCurvatureDeg,
        focused: String? = "w1",
    ) = LayoutCacheKey(
        layout = layout,
        windows = windows,
        radiusMeters = radius,
        curvatureDeg = curve,
        focusedWindowId = focused,
    )

    @Test
    fun cacheKey_defaultsMatchLayoutPreset() {
        val panoramic = LayoutCacheKey(layout = WorkspaceLayout.PANORAMIC_ARC)
        assertEquals(2.1f, panoramic.radiusMeters, 0f)
        assertEquals(24f, panoramic.curvatureDeg, 0f)
        assertTrue(panoramic.windows.isEmpty())

        val cinema = LayoutCacheKey(layout = WorkspaceLayout.CINEMA_HERO)
        assertEquals(3.2f, cinema.radiusMeters, 0f)
        assertEquals(42f, cinema.curvatureDeg, 0f)
    }

    @Test
    fun cacheKey_isSensitiveToEveryLayoutInput() {
        val base = key()
        assertEquals(base, key())

        assertNotEquals("layout mode must key the cache", base, key(layout = WorkspaceLayout.TIERED_WALL))
        assertNotEquals("window ids must key the cache", base, key(windows = listOf(window("w1"), window("w9"))))
        assertNotEquals(
            "window order must key the cache",
            base,
            key(windows = listOf(window("w2"), window("w1"))),
        )
        assertNotEquals("aspect ratio must key the cache", base, key(windows = listOf(window("w1", aspect = 16f / 9f), window("w2"))))
        assertNotEquals("window width must key the cache", base, key(windows = listOf(window("w1", width = 1.1f), window("w2"))))
        assertNotEquals(
            "pinned state must key the cache",
            base,
            key(windows = listOf(window("w1", pinned = true), window("w2"))),
        )
        assertNotEquals(
            "pinned pose must key the cache",
            key(windows = listOf(window("w1", pinned = true, pinnedPose = SpatialPose(x = 1f)), window("w2"))),
            key(windows = listOf(window("w1", pinned = true, pinnedPose = SpatialPose(x = 2f)), window("w2"))),
        )
        assertNotEquals("radius must key the cache", base, key(radius = 2.9f))
        assertNotEquals("curvature must key the cache", base, key(curve = 30f))
        assertNotEquals("focused window must key the cache", base, key(focused = "w2"))

        assertTrue(base.dependsOnWindow("w1"))
        assertFalse(base.dependsOnWindow("w3"))
        assertEquals(setOf("w1", "w2"), base.windowIds)
    }

    @Test
    fun cacheKey_fromStateTracksFocusAndPinnedPose() {
        val pinnedPose = SpatialPose(x = -1.2f, y = 0.3f, z = 2.0f, yawDeg = -30f)
        val state = AuraWorkspaceState(
            layout = WorkspaceLayout.GAMING_COCKPIT,
            layoutRadiusMeters = 1.9f,
            layoutCurvatureDeg = 26f,
            focusedWindowId = "b",
            windows = listOf(
                SpatialWindow(
                    id = "a",
                    title = "Pinned",
                    kind = WindowKind.WEB_PANEL,
                    target = "https://example.com",
                    pose = pinnedPose,
                    pinned = true,
                ),
                SpatialWindow(
                    id = "b",
                    title = "Focused",
                    kind = WindowKind.ANDROID_APP,
                    target = "app",
                    pose = SpatialPose(x = 0.4f, aspectRatio = 16f / 9f),
                    focused = true,
                ),
            ),
        )
        val built = LayoutCacheKey.fromState(state)
        assertEquals(WorkspaceLayout.GAMING_COCKPIT, built.layout)
        assertEquals(1.9f, built.radiusMeters, 0f)
        assertEquals(26f, built.curvatureDeg, 0f)
        assertEquals("b", built.focusedWindowId)
        assertEquals(listOf("a", "b"), built.windows.map { it.id })
        assertEquals(pinnedPose, built.windows[0].pinnedPose)
        assertTrue(built.windows[0].pinned)
        assertNull("unpinned windows should not include a pinned pose in the key", built.windows[1].pinnedPose)
        assertEquals(16f / 9f, built.windows[1].aspectRatio, 0f)

        // Un-pinning the first window changes the key even if its pose is unchanged.
        val unpinnedState = state.copy(windows = state.windows.map { it.copy(pinned = false) })
        assertNotEquals(built, LayoutCacheKey.fromState(unpinnedState))
    }

    // ── LayoutMemoCache ──────────────────────────────────────────────────────

    @Test
    fun getOrCompute_memoizesAndTracksHitMissRatio() {
        val cache = LayoutMemoCache(maxEntries = 8)
        val k = key()
        var computeCalls = 0
        val expected = mapOf(
            "w1" to SpatialPose(x = -0.4f),
            "w2" to SpatialPose(x = 0.4f),
        )

        val first = cache.getOrCompute(k) {
            computeCalls++
            expected
        }
        val second = cache.getOrCompute(k) {
            computeCalls++
            mapOf("bogus" to SpatialPose())
        }

        assertEquals("compute should run once on a miss", 1, computeCalls)
        assertEquals(expected, first)
        assertEquals(expected, second)
        assertEquals(1L, cache.hits)
        assertEquals(1L, cache.misses)
        assertEquals(2L, cache.lookups)
        assertEquals(0.5f, cache.hitRatio, 1e-6f)
        assertEquals(0.5f, cache.missRatio, 1e-6f)
        assertEquals(1, cache.size)

        assertNotNull(cache.get(k))
        assertEquals(2L, cache.hits)
        assertEquals(3L, cache.lookups)
        assertEquals(2f / 3f, cache.hitRatio, 1e-5f)
        assertNull(cache.get(key(radius = 3.0f)))
        assertEquals(2L, cache.misses)
        assertEquals(0.5f, cache.missRatio, 1e-6f)

        val stats = cache.stats()
        assertEquals(2L, stats.hits)
        assertEquals(2L, stats.misses)
        assertEquals(0L, stats.evictions)
        assertEquals(1, stats.size)
        assertEquals(8, stats.capacity)
        assertEquals(4L, stats.lookups)
    }

    @Test
    fun cache_hitRatioIsZeroBeforeAnyLookup() {
        val cache = LayoutMemoCache()
        assertEquals(0f, cache.hitRatio, 0f)
        assertEquals(0f, cache.missRatio, 0f)
        assertEquals(0L, cache.lookups)
        assertEquals(LayoutMemoCache.DEFAULT_MAX_ENTRIES, cache.capacity)
    }

    @Test
    fun lruEvictsLeastRecentlyUsedEntry() {
        val cache = LayoutMemoCache(maxEntries = 2)
        val a = key(focused = "w1")
        val b = key(focused = "w2")
        val c = key(focused = "w3", layout = WorkspaceLayout.CAROUSEL_RING)

        cache.put(a, mapOf("w1" to SpatialPose()))
        cache.put(b, mapOf("w2" to SpatialPose()))
        assertEquals(listOf(a, b), cache.keysByRecency())

        // Touching A makes B the least-recently-used entry.
        assertNotNull(cache.get(a))
        assertEquals(listOf(b, a), cache.keysByRecency())

        cache.put(c, mapOf("w3" to SpatialPose()))
        assertEquals(1L, cache.evictions)
        assertEquals(2, cache.size)
        assertTrue(cache.containsKey(a))
        assertTrue(cache.containsKey(c))
        assertFalse("B should have been evicted as LRU", cache.containsKey(b))
        assertEquals(listOf(a, c), cache.keysByRecency())

        // Looking up the evicted key records a miss, not a hit.
        assertNull(cache.get(b))
        assertEquals(1L, cache.misses)
        assertEquals(1L, cache.hits)
        assertEquals(2, cache.size)
    }

    @Test
    fun getOrCompute_evictsOnMissOverflow() {
        val cache = LayoutMemoCache(maxEntries = 2)
        val keys = listOf(
            key(focused = "w1"),
            key(focused = "w2"),
            key(focused = "w3"),
        )
        keys.forEachIndexed { index, k ->
            cache.getOrCompute(k) {
                mapOf("w${index + 1}" to SpatialPose(x = index.toFloat()))
            }
        }
        assertEquals(3L, cache.misses)
        assertEquals(0L, cache.hits)
        assertEquals(1L, cache.evictions)
        assertEquals(2, cache.size)
        assertFalse(cache.containsKey(keys[0]))
        assertTrue(cache.containsKey(keys[1]))
        assertTrue(cache.containsKey(keys[2]))
    }

    @Test
    fun putExistingKeyUpdatesValueWithoutEviction() {
        val cache = LayoutMemoCache(maxEntries = 1)
        val a = key()
        cache.put(a, mapOf("w1" to SpatialPose(x = 1f)))
        cache.put(a, mapOf("w1" to SpatialPose(x = 2f)))
        assertEquals(1, cache.size)
        assertEquals(0L, cache.evictions)
        assertEquals(2f, cache.peek(a)!!.getValue("w1").x, 0f)
        // put/peek do not count as lookups.
        assertEquals(0L, cache.lookups)
    }

    @Test
    fun invalidation_isIncrementalPerWindow() {
        val cache = LayoutMemoCache(maxEntries = 8)
        val a = key(windows = listOf(window("w1"), window("w2")))
        val b = key(windows = listOf(window("w1"), window("w3")))
        val c = key(windows = listOf(window("w2"), window("w4")))
        cache.put(a, mapOf("w1" to SpatialPose()))
        cache.put(b, mapOf("w1" to SpatialPose()))
        cache.put(c, mapOf("w2" to SpatialPose()))

        val removed = cache.invalidateWindow("w2")
        assertEquals(2, removed)
        assertEquals(1, cache.size)
        assertFalse(cache.containsKey(a))
        assertFalse(cache.containsKey(c))
        assertTrue("unrelated layout must stay cached", cache.containsKey(b))

        // B is still a hit and no recomputation happens.
        var recomputes = 0
        val cached = cache.getOrCompute(b) {
            recomputes++
            emptyMap()
        }
        assertEquals(0, recomputes)
        assertEquals(mapOf("w1" to SpatialPose()), cached)
        assertEquals(1L, cache.hits)
        assertEquals(0L, cache.misses)

        // Invalidating a missing window is a no-op.
        assertEquals(0, cache.invalidateWindow("nope"))
        assertEquals(1, cache.size)
    }

    @Test
    fun invalidationByWindowSetLayoutAndPredicate() {
        val cache = LayoutMemoCache(maxEntries = 16)
        val arcA = key(layout = WorkspaceLayout.PANORAMIC_ARC, radius = 2.1f, windows = listOf(window("w1"), window("w2")))
        val arcB = key(layout = WorkspaceLayout.PANORAMIC_ARC, radius = 3.0f, windows = listOf(window("w3"), window("w4")))
        val cinema = key(layout = WorkspaceLayout.CINEMA_HERO, radius = 3.2f, windows = listOf(window("w5"), window("w6")))
        val ring = key(layout = WorkspaceLayout.CAROUSEL_RING, radius = 2.0f, windows = listOf(window("w1"), window("w7")))
        listOf(arcA, arcB, cinema, ring).forEach { cache.put(it, mapOf("w" to SpatialPose())) }

        assertEquals(2, cache.invalidateWindows(listOf("w3", "w7")))
        assertEquals(2, cache.size)
        assertTrue(cache.containsKey(arcA))
        assertTrue(cache.containsKey(cinema))
        assertEquals(0, cache.invalidateWindows(emptyList()))

        assertEquals(1, cache.invalidateLayout(WorkspaceLayout.PANORAMIC_ARC))
        assertFalse(cache.containsKey(arcA))
        assertTrue(cache.containsKey(cinema))
        assertEquals(0, cache.invalidateLayout(WorkspaceLayout.PANORAMIC_ARC))

        // Predicate-based incremental invalidation (e.g. curvature changed).
        val tilted = key(layout = WorkspaceLayout.STACKED_FOCUS, curve = 22f)
        cache.put(tilted, mapOf("w" to SpatialPose()))
        assertEquals(1, cache.invalidateWhere { it.curvatureDeg > 30f })
        assertFalse("cinema layout had curvature 42 and should be invalidated", cache.containsKey(cinema))
        assertTrue("tilted layout had curvature 22 and should remain warm", cache.containsKey(tilted))
    }

    @Test
    fun invalidateAllKeepsCountersWhileClearResetsEverything() {
        val cache = LayoutMemoCache(maxEntries = 4)
        val a = key()
        cache.getOrCompute(a) { emptyMap() }
        cache.get(a)

        assertEquals(1L, cache.hits)
        assertEquals(1L, cache.misses)
        assertEquals(1, cache.size)

        cache.invalidateAll()
        assertEquals(0, cache.size)
        assertEquals(1L, cache.hits)
        assertEquals(1L, cache.misses)
        assertFalse(cache.containsKey(a))

        cache.getOrCompute(a) { emptyMap() }
        cache.clear()
        assertEquals(0, cache.size)
        assertEquals(0L, cache.hits)
        assertEquals(0L, cache.misses)
        assertEquals(0L, cache.evictions)
        assertEquals(0f, cache.hitRatio, 0f)
    }

    // ── SpringPoseInterpolator ───────────────────────────────────────────────

    private val startPose = SpatialPose(
        x = 0f,
        y = 0f,
        z = 2.1f,
        yawDeg = 0f,
        pitchDeg = 0f,
        scale = 1f,
        widthMeters = 0.68f,
        aspectRatio = 1.6f,
        curveDeg = 24f,
    )

    private val targetPose = SpatialPose(
        x = 0.9f,
        y = 0.4f,
        z = 3.1f,
        yawDeg = -42f,
        pitchDeg = 18f,
        scale = 1.35f,
        widthMeters = 1.1f,
        aspectRatio = 16f / 9f,
        curveDeg = 40f,
    )

    @Test
    fun spring_convergesWithin300msAt72_90_120Hz() {
        for (hz in listOf(72, 90, 120)) {
            val interpolator = SpringPoseInterpolator(initialPose = startPose)
            interpolator.setTarget(targetPose)
            assertFalse("should not be settled before stepping at ${hz}Hz", interpolator.isSettled)

            val dt = 1f / hz
            val maxFrames = floor(0.3f * hz).toInt()
            var settledAtMs = -1f
            for (frame in 1..maxFrames) {
                val pose = interpolator.step(dt)
                assertNoOvershoot(startPose, targetPose, pose, "hz=$hz frame=$frame")
                if (interpolator.isSettled && settledAtMs < 0f) {
                    settledAtMs = frame * 1000f / hz
                }
            }

            assertTrue(
                "expected convergence within 300ms at ${hz}Hz, took ${settledAtMs}ms",
                interpolator.isSettled,
            )
            assertTrue("settled too late at ${hz}Hz: ${settledAtMs}ms", settledAtMs in 0f..300f)
            val finalPose = interpolator.current
            assertEquals(targetPose, finalPose)
            assertEquals(0f, interpolator.peakVelocity, 0f)
        }
    }

    @Test
    fun spring_analyticSingleStepAt300msSettlesExactly() {
        val interpolator = SpringPoseInterpolator(initialPose = startPose)
        interpolator.setTarget(targetPose)
        val pose = interpolator.step(0.3f)
        assertTrue(interpolator.isSettled)
        assertEquals(targetPose, pose)
    }

    @Test
    fun spring_zeroOvershootAndMonotonicForAllChannels() {
        // Mixed directions: some channels rise, others fall.
        val oppositeTarget = SpatialPose(
            x = -1.5f,
            y = -0.6f,
            z = 0.4f,
            yawDeg = 120f,
            pitchDeg = -55f,
            scale = 0.5f,
            widthMeters = 1.9f,
            aspectRatio = 1.2f,
            curveDeg = 0f,
        )
        for (hz in listOf(72, 90, 120)) {
            val interpolator = SpringPoseInterpolator(initialPose = startPose)
            interpolator.setTarget(oppositeTarget)
            var previous = startPose
            val dt = 1f / hz
            repeat(hz) { // one full second
                val pose = interpolator.step(dt)
                assertNoOvershoot(startPose, oppositeTarget, pose, "hz=$hz")
                assertMonotonic(previous, oppositeTarget, pose, "hz=$hz")
                previous = pose
            }
            assertTrue("expected settled at ${hz}Hz", interpolator.isSettled)
            assertEquals(oppositeTarget, interpolator.current)
        }
    }

    @Test
    fun spring_analyticSolverMatchesClosedForm() {
        // x(t) = (A + (v0 + ωA)t)e^(-ωt), A = x0 - T, from rest.
        val sample = SpringPoseInterpolator.solveCriticallyDamped(
            current = 1f,
            velocity = 0f,
            target = 0f,
            omega = 10f,
            deltaSeconds = 0.2f,
        )
        val expectedValue = (1f + 10f * 0.2f) * exp(-2.0).toFloat()
        val expectedVelocity = (-10f * 10f * 0.2f) * exp(-2.0).toFloat()
        assertEquals(expectedValue, sample.value, 1e-5f)
        assertEquals(expectedVelocity, sample.velocity, 1e-4f)
    }

    @Test
    fun spring_clampsExcessiveVelocityToPreventOvershoot() {
        // A huge velocity toward the target would cross it in an unconstrained
        // critically-damped spring; the solver must keep the channel >= target.
        var value = 1f
        var velocity = -1000f
        val target = 0f
        repeat(200) {
            val sample = SpringPoseInterpolator.solveCriticallyDamped(
                current = value,
                velocity = velocity,
                target = target,
                omega = 12f,
                deltaSeconds = 1f / 120f,
            )
            assertTrue("overshot target: ${sample.value}", sample.value >= -1e-5f)
            value = sample.value
            velocity = sample.velocity
        }
        assertEquals(0f, value, 1e-3f)
    }

    @Test
    fun spring_isFrameRateIndependentForSameElapsedTime() {
        // 60/360 = 1/6 s is an integer number of frames at 72, 90, and 120 Hz.
        val results = listOf(72, 90, 120).map { hz ->
            val interpolator = SpringPoseInterpolator(initialPose = startPose)
            interpolator.setTarget(targetPose)
            val frames = hz / 6
            repeat(frames) { interpolator.step(1f / hz) }
            assertFalse("should still be in flight after 1/6s at ${hz}Hz", interpolator.isSettled)
            interpolator.current
        }
        for (pose in results) {
            assertEquals(results.first().x, pose.x, 1e-4f)
            assertEquals(results.first().y, pose.y, 1e-4f)
            assertEquals(results.first().z, pose.z, 1e-4f)
            assertEquals(results.first().yawDeg, pose.yawDeg, 1e-3f)
            assertEquals(results.first().pitchDeg, pose.pitchDeg, 1e-3f)
            assertEquals(results.first().scale, pose.scale, 1e-4f)
            assertEquals(results.first().widthMeters, pose.widthMeters, 1e-4f)
            assertEquals(results.first().curveDeg, pose.curveDeg, 1e-3f)
        }
    }

    @Test
    fun spring_snapToTargetEpsilonAndAspectFollowsTarget() {
        val interpolator = SpringPoseInterpolator(
            initialPose = startPose,
            positionEpsilonMeters = 0.01f,
            angleEpsilonDeg = 0.5f,
            scaleEpsilon = 0.01f,
        )
        // Within epsilon: snaps immediately on setTarget.
        interpolator.setTarget(startPose.copy(x = 0.005f))
        assertEquals(0.005f, interpolator.current.x, 0f)
        assertTrue(interpolator.isSettled)

        // Beyond epsilon: animates, and converges to exact equality via snapping.
        interpolator.setTarget(targetPose)
        assertFalse(interpolator.isSettled)
        assertEquals("aspect ratio follows target", targetPose.aspectRatio, interpolator.current.aspectRatio, 0f)
        repeat(60) { interpolator.stepForRefreshRate(120) }
        assertTrue(interpolator.isSettled)
        assertEquals(targetPose, interpolator.current)
        assertEquals(0f, interpolator.peakVelocity, 0f)
    }

    @Test
    fun spring_nonPositiveDeltaDoesNotAdvance() {
        val interpolator = SpringPoseInterpolator(initialPose = startPose)
        interpolator.setTarget(targetPose)
        val before = interpolator.current
        assertEquals(before, interpolator.step(0f))
        assertEquals(before, interpolator.step(-1f))
        assertEquals(before, interpolator.step(Float.NaN))
        assertEquals(before, interpolator.step(Float.POSITIVE_INFINITY))
        assertFalse(interpolator.isSettled)
    }

    @Test
    fun reducedMotion_snapsInstantlyWithZeroVelocity() {
        val interpolator = SpringPoseInterpolator(
            initialPose = startPose,
            reducedMotion = true,
        )
        val afterSet = interpolator.setTarget(targetPose)
        assertEquals(targetPose, afterSet)
        assertEquals(targetPose, interpolator.current)
        assertTrue(interpolator.isSettled)
        assertEquals(0f, interpolator.peakVelocity, 0f)

        val secondTarget = targetPose.copy(x = -0.7f, yawDeg = 33f, curveDeg = 8f)
        val afterStep = interpolator.step(1f / 120f, secondTarget)
        assertEquals(secondTarget, afterStep)
        assertTrue(interpolator.isSettled)

        // Even with immediate=false, reduced-motion mode teleports.
        val thirdTarget = secondTarget.copy(z = 1.4f, scale = 0.8f)
        assertEquals(thirdTarget, interpolator.setTarget(thirdTarget, immediate = false))
        assertTrue(interpolator.isSettled)
    }

    @Test
    fun teleportAndImmediateTarget_cancelInFlightAnimation() {
        val interpolator = SpringPoseInterpolator(initialPose = startPose)
        interpolator.setTarget(targetPose)
        repeat(10) { interpolator.stepForRefreshRate(120) }
        assertFalse(interpolator.isSettled)

        val teleported = targetPose.copy(x = 1.4f, y = -0.2f, z = 2.6f, yawDeg = 25f, scale = 0.7f, curveDeg = 12f)
        val afterTeleport = interpolator.teleport(teleported)
        assertEquals(teleported, afterTeleport)
        assertTrue(interpolator.isSettled)
        assertEquals(0f, interpolator.peakVelocity, 0f)
        assertEquals(teleported, interpolator.target)

        // Animation restarts from the teleported pose, not the old trajectory.
        val nextTarget = teleported.copy(x = 0.2f)
        interpolator.setTarget(nextTarget)
        val firstFrame = interpolator.stepForRefreshRate(120)
        assertTrue("should start near teleported x", firstFrame.x > 1.0f && firstFrame.x < 1.4f)
        assertEquals(teleported.x, firstFrame.x, 0.2f)

        // Explicit immediate jump also works when reduced-motion is off.
        val immediateTarget = nextTarget.copy(yawDeg = -15f)
        assertEquals(immediateTarget, interpolator.setTarget(immediateTarget, immediate = true))
        assertTrue(interpolator.isSettled)

        // snapTo is an alias for teleport.
        val snappedTarget = immediateTarget.copy(curveDeg = 5f)
        assertEquals(snappedTarget, interpolator.snapTo(snappedTarget))
        assertEquals(snappedTarget, interpolator.current)
        assertTrue(interpolator.isSettled)
    }

    @Test
    fun spring_movesSmoothlyOnFirstFrameRatherThanTeleporting() {
        val interpolator = SpringPoseInterpolator(initialPose = startPose)
        val first = interpolator.step(1f / 120f, targetPose)
        assertFalse(interpolator.isSettled)
        // Moving from 0 toward 0.9: small but non-zero displacement in one frame.
        assertTrue("x should have started moving", first.x > 0f)
        assertTrue("x should not teleport in one frame", first.x < 0.2f)
        assertTrue("yaw should have started moving", first.yawDeg < 0f && first.yawDeg > -10f)
        assertTrue("z should have started moving", first.z > 2.1f && first.z < 2.2f)
        assertTrue("scale should have started moving", first.scale > 1f && first.scale < 1.05f)
        assertTrue("width should have started moving", first.widthMeters > 0.68f && first.widthMeters < 0.75f)
        assertTrue("curve should have started moving", first.curveDeg > 24f && first.curveDeg < 26f)
    }

    private fun assertNoOvershoot(
        from: SpatialPose,
        to: SpatialPose,
        actual: SpatialPose,
        context: String,
    ) {
        assertBetween("x", from.x, to.x, actual.x, context)
        assertBetween("y", from.y, to.y, actual.y, context)
        assertBetween("z", from.z, to.z, actual.z, context)
        assertBetween("yawDeg", from.yawDeg, to.yawDeg, actual.yawDeg, context)
        assertBetween("pitchDeg", from.pitchDeg, to.pitchDeg, actual.pitchDeg, context)
        assertBetween("scale", from.scale, to.scale, actual.scale, context)
        assertBetween("widthMeters", from.widthMeters, to.widthMeters, actual.widthMeters, context)
        assertBetween("curveDeg", from.curveDeg, to.curveDeg, actual.curveDeg, context)
    }

    private fun assertBetween(
        name: String,
        from: Float,
        to: Float,
        actual: Float,
        context: String,
    ) {
        val lo = minOf(from, to) - 1e-4f
        val hi = maxOf(from, to) + 1e-4f
        assertTrue(
            "$context: $name=$actual overshot interval [$lo, $hi]",
            actual in lo..hi,
        )
    }

    private fun assertMonotonic(
        previous: SpatialPose,
        target: SpatialPose,
        current: SpatialPose,
        context: String,
    ) {
        assertToward("x", previous.x, target.x, current.x, context)
        assertToward("y", previous.y, target.y, current.y, context)
        assertToward("z", previous.z, target.z, current.z, context)
        assertToward("yawDeg", previous.yawDeg, target.yawDeg, current.yawDeg, context)
        assertToward("pitchDeg", previous.pitchDeg, target.pitchDeg, current.pitchDeg, context)
        assertToward("scale", previous.scale, target.scale, current.scale, context)
        assertToward("widthMeters", previous.widthMeters, target.widthMeters, current.widthMeters, context)
        assertToward("curveDeg", previous.curveDeg, target.curveDeg, current.curveDeg, context)
    }

    private fun assertToward(
        name: String,
        previous: Float,
        target: Float,
        current: Float,
        context: String,
    ) {
        if (target >= previous) {
            assertTrue(
                "$context: $name moved away from target (prev=$previous cur=$current target=$target)",
                current >= previous - 1e-4f,
            )
        } else {
            assertTrue(
                "$context: $name moved away from target (prev=$previous cur=$current target=$target)",
                current <= previous + 1e-4f,
            )
        }
    }
}
