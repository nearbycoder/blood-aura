package com.bloodaura.workspace.perf

import com.bloodaura.core.protocol.AuraMediaState
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowLod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalLodGovernorTest {

    // ── Fixtures ────────────────────────────────────────────────────────────

    private fun window(
        id: String,
        yawDeg: Float = 0f,
        elevationDeg: Float = 0f,
        radiusMeters: Float = 2.1f,
        kind: WindowKind = WindowKind.ANDROID_APP,
        focused: Boolean = false,
        audioFocus: Boolean = false,
        pinned: Boolean = false,
        minimized: Boolean = false,
        lod: WindowLod = WindowLod.FULL,
        immersive: Boolean = false,
        createdAtMillis: Long = 0L,
        lastFocusedAtMillis: Long = 0L,
    ): SpatialWindow = SpatialWindow(
        id = id,
        title = "Window $id",
        kind = kind,
        target = "com.example.$id",
        pose = SpatialPose.fromSpherical(
            yawDeg = yawDeg,
            elevationDeg = elevationDeg,
            radiusMeters = radiusMeters,
        ),
        focused = focused,
        audioFocus = audioFocus,
        pinned = pinned,
        minimized = minimized,
        lod = lod,
        immersive = immersive,
        createdAtMillis = createdAtMillis,
        lastFocusedAtMillis = lastFocusedAtMillis,
    )

    /**
     * 30 simultaneous Android apps fanned across -87°..+87° yaw and a mix of
     * elevations. App 15 sits at 3° yaw and owns focus + audio focus.
     */
    private fun thirtyConcurrentApps(focusedIndex: Int = 15): List<SpatialWindow> =
        (0 until 30).map { i ->
            val yaw = -87f + i * 6f
            val elevation = when (i % 3) {
                0 -> 6f
                1 -> -4f
                else -> 0f
            }
            val isFocused = i == focusedIndex
            window(
                id = "app-$i",
                yawDeg = yaw,
                elevationDeg = elevation,
                focused = isFocused,
                audioFocus = isFocused,
                createdAtMillis = 1_000L + i * 10L,
                lastFocusedAtMillis = if (isFocused) 100_000L else 10_000L + i * 10L,
            )
        }

    private fun List<WindowPriorityScore>.byId(): Map<String, WindowPriorityScore> =
        associateBy { it.windowId }

    private fun List<WindowPriorityScore>.countLod(lod: WindowLod): Int =
        count { it.targetLod == lod }

    private fun assertLodCounts(
        result: List<WindowPriorityScore>,
        full: Int,
        reduced: Int,
        hibernated: Int,
    ) {
        assertEquals("FULL count", full, result.countLod(WindowLod.FULL))
        assertEquals("REDUCED count", reduced, result.countLod(WindowLod.REDUCED))
        assertEquals("HIBERNATED count", hibernated, result.countLod(WindowLod.HIBERNATED))
        assertEquals("total windows", full + reduced + hibernated, result.size)
    }

    // ── 30-app nominal behavior + thermal escalation ────────────────────────

    @Test
    fun thirtyConcurrentAppsUnderNominalFillBudgetAndHibernateOverflow() {
        val governor = ThermalLodGovernor()
        val windows = thirtyConcurrentApps()
        val now = 250_000L

        val result = governor.evaluate(windows, ThermalPressure.NOMINAL, now)

        assertEquals(30, result.size)
        assertEquals(windows.map { it.id }.toSet(), result.map { it.windowId }.toSet())
        assertEquals(30, result.map { it.windowId }.toSet().size)
        assertTrue(result.all { it.windowId.isNotBlank() && it.reason.isNotBlank() })

        // 5 FULL + 3 REDUCED + 22 HIBERNATED = 30 simultaneous apps.
        assertLodCounts(result, full = 5, reduced = 3, hibernated = 22)

        // The focused app is always FULL even as part of the budget.
        val focused = result.byId().getValue("app-15")
        assertEquals(WindowLod.FULL, focused.targetLod)
        assertEquals(120, focused.targetFpsCap)
        assertTrue(focused.reason.contains("focused"))

        // Every FULL costs 120 Hz, REDUCED 60 Hz, HIBERNATED 0 Hz.
        result.forEach { score ->
            assertEquals(
                "fps for ${score.windowId} (${score.targetLod})",
                governor.config.fpsCapFor(score.targetLod),
                score.targetFpsCap,
            )
            assertTrue(score.score.isFinite())
            assertTrue(score.reason.isNotBlank())
        }
        assertEquals(120, result.countLod(WindowLod.FULL).let { result.first { s -> s.targetLod == WindowLod.FULL }.targetFpsCap })
        assertTrue(result.filter { it.targetLod == WindowLod.REDUCED }.all { it.targetFpsCap == 60 })
        assertTrue(result.filter { it.targetLod == WindowLod.HIBERNATED }.all { it.targetFpsCap == 0 })

        // Result is sorted by descending priority score.
        assertTrue(result.zipWithNext().all { (a, b) -> a.score >= b.score })

        // Budget introspection mirrors the policy ladder.
        assertEquals(5, governor.fullWindowBudget(ThermalPressure.NOMINAL))
        assertEquals(3, governor.reducedWindowBudget(ThermalPressure.NOMINAL))
        assertEquals(8, governor.activeWindowBudget(ThermalPressure.NOMINAL))
    }

    @Test
    fun thirtyAppsEscalateNominalToCriticalWithAdaptiveBudgets() {
        val governor = ThermalLodGovernor()
        val windows = thirtyConcurrentApps()
        val pressures = listOf(
            ThermalPressure.NOMINAL,
            ThermalPressure.MODERATE,
            ThermalPressure.ELEVATED,
            ThermalPressure.CRITICAL,
        )
        val expectedFull = listOf(5, 4, 2, 1)
        val expectedReduced = listOf(3, 3, 2, 1)
        val expectedResident = listOf(8, 7, 4, 2)
        val expectedHibernated = listOf(22, 23, 26, 28)

        var t = 250_000L
        var previousResident = Int.MAX_VALUE

        pressures.forEachIndexed { index, pressure ->
            t += 1_000L
            val result = governor.evaluate(windows, pressure, t)
            val full = expectedFull[index]
            val reduced = expectedReduced[index]
            val resident = expectedResident[index]
            val hibernated = expectedHibernated[index]

            assertLodCounts(result, full, reduced, hibernated)
            assertEquals(resident, result.count { it.targetLod != WindowLod.HIBERNATED })
            assertTrue("resident must not grow with pressure", resident < previousResident)
            previousResident = resident

            // Dynamic budget shrinks monotonically with thermal pressure.
            assertEquals(full, governor.fullWindowBudget(pressure))
            assertEquals(reduced, governor.reducedWindowBudget(pressure))
            assertEquals(resident, governor.activeWindowBudget(pressure))
            assertTrue(full <= governor.activeWindowBudget(pressure))

            // Focused app keeps FULL + 120 Hz through every thermal tier.
            val focused = result.byId().getValue("app-15")
            assertEquals(WindowLod.FULL, focused.targetLod)
            assertEquals(120, focused.targetFpsCap)

            // Non-focused windows only take FULL-rate slots the budget leaves
            // after the protected focused app consumes one; CRITICAL leaves none.
            result.filter { it.windowId != "app-15" }.forEach { score ->
                if (pressure == ThermalPressure.CRITICAL) {
                    assertTrue(
                        "non-focused window ${score.windowId} must not be FULL at $pressure",
                        score.targetLod != WindowLod.FULL,
                    )
                }
            }
            assertEquals(
                "non-focused FULL count at $pressure",
                full - 1,
                result.count { it.windowId != "app-15" && it.targetLod == WindowLod.FULL },
            )
            assertTrue(result.filter { it.targetLod == WindowLod.REDUCED }.all { it.targetFpsCap == 60 })
            assertTrue(result.filter { it.targetLod == WindowLod.HIBERNATED }.all { it.targetFpsCap == 0 })
        }

        // Direct budget ladder checks for the default policy.
        assertEquals(8, governor.activeWindowBudget(ThermalPressure.NOMINAL))
        assertEquals(7, governor.activeWindowBudget(ThermalPressure.MODERATE))
        assertEquals(4, governor.activeWindowBudget(ThermalPressure.ELEVATED))
        assertEquals(2, governor.activeWindowBudget(ThermalPressure.CRITICAL))
        assertTrue(
            ThermalPressure.entries.zipWithNext().all { (a, b) ->
                governor.activeWindowBudget(a) >= governor.activeWindowBudget(b)
            },
        )
    }

    @Test
    fun recoveryFromCriticalToNominalWaitsForHysteresisThenRestoresBudget() {
        val governor = ThermalLodGovernor(
            LodPolicyConfig(
                promotionHoldMillis = 2_500L,
                promotionConfirmEvaluations = 2,
            ),
        )
        val windows = thirtyConcurrentApps()

        val critical = governor.evaluate(windows, ThermalPressure.CRITICAL, 10_000L)
        assertLodCounts(critical, full = 1, reduced = 1, hibernated = 28)

        // Cooling down does not immediately thrash every frozen app back on.
        val firstNominal = governor.evaluate(windows, ThermalPressure.NOMINAL, 20_000L)
        assertLodCounts(firstNominal, full = 1, reduced = 1, hibernated = 28)

        // Dwell time satisfied (10s elapsed) + 2nd confirmation promotes/revives.
        val secondNominal = governor.evaluate(windows, ThermalPressure.NOMINAL, 20_500L)
        assertLodCounts(secondNominal, full = 5, reduced = 3, hibernated = 22)
        assertEquals(WindowLod.FULL, secondNominal.byId().getValue("app-15").targetLod)
    }

    // ── DP-In / focused immunity ────────────────────────────────────────────

    @Test
    fun dpInRealtimeAndFocusedWindowsStayFullUnderCriticalPressure() {
        val governor = ThermalLodGovernor()
        val windows = buildList {
            // Both are deliberately far outside the 70° FOV center.
            add(window("dp-in", yawDeg = 68f, elevationDeg = -20f, kind = WindowKind.DP_IN_STREAM))
            add(window("focus", yawDeg = -70f, elevationDeg = 25f, focused = true, audioFocus = true))
            // Background apps sit right at the center of the FOV.
            (0 until 20).forEach { i ->
                add(window("bg-$i", yawDeg = -19f + i * 2f, elevationDeg = 0f))
            }
        }

        val result = governor.evaluate(windows, ThermalPressure.CRITICAL, 50_000L)
        val byId = result.byId()

        val dpIn = byId.getValue("dp-in")
        val focused = byId.getValue("focus")
        assertEquals(WindowLod.FULL, dpIn.targetLod)
        assertEquals(WindowLod.FULL, focused.targetLod)
        assertEquals(120, dpIn.targetFpsCap)
        assertEquals(120, focused.targetFpsCap)
        assertTrue(dpIn.reason.contains("dp_in_realtime"))
        assertTrue(dpIn.reason.contains("off_fov"))
        assertTrue(focused.reason.contains("focused"))
        assertTrue(focused.reason.contains("off_fov"))

        // Two protected windows consume the critical budget; center background
        // apps are all shed to hibernation despite their ideal FOV placement.
        assertLodCounts(result, full = 2, reduced = 0, hibernated = 20)
        assertTrue(
            result.filter { it.windowId.startsWith("bg-") }
                .all { it.targetLod == WindowLod.HIBERNATED && it.targetFpsCap == 0 },
        )
    }

    @Test
    fun newlyFocusedHibernatedWindowRevivesImmediately() {
        val governor = ThermalLodGovernor()
        val base = (0 until 12).map { i ->
            window("app-$i", yawDeg = -33f + i * 6f, elevationDeg = 0f)
        }

        val first = governor.evaluate(base, ThermalPressure.CRITICAL, 1_000L)
        assertLodCounts(first, full = 1, reduced = 1, hibernated = 10)
        val frozenId = first.first { it.targetLod == WindowLod.HIBERNATED }.windowId

        // Focus a hibernated window; it bypasses promotion dwell/confirmation.
        val refocused = base.map { w ->
            if (w.id == frozenId) {
                w.copy(focused = true, audioFocus = true)
            } else {
                w.copy(focused = false, audioFocus = false)
            }
        }
        val second = governor.evaluate(refocused, ThermalPressure.CRITICAL, 1_050L)
        val revived = second.byId().getValue(frozenId)
        assertEquals(WindowLod.FULL, revived.targetLod)
        assertEquals(120, revived.targetFpsCap)
        assertTrue(revived.reason.contains("protected_immune"))
        assertTrue(revived.reason.contains("focused"))

        // Hard critical budget still holds for non-protected windows.
        assertEquals(1, second.countLod(WindowLod.FULL))
        assertEquals(1, second.countLod(WindowLod.REDUCED))
        assertEquals(10, second.countLod(WindowLod.HIBERNATED))
    }

    @Test
    fun minimizedWindowHibernatesImmediatelyDespitePinAndAudioFocus() {
        val governor = ThermalLodGovernor()
        val now = 90_000L
        val windows = listOf(
            window("visible", yawDeg = 0f, createdAtMillis = now),
            window(
                id = "minimized",
                yawDeg = 0f,
                pinned = true,
                audioFocus = true,
                minimized = true,
                createdAtMillis = now,
            ),
        )

        val result = governor.evaluate(windows, ThermalPressure.NOMINAL, now).byId()
        assertEquals(WindowLod.FULL, result.getValue("visible").targetLod)
        val minimized = result.getValue("minimized")
        assertEquals(WindowLod.HIBERNATED, minimized.targetLod)
        assertEquals(0, minimized.targetFpsCap)
        assertTrue(minimized.reason.contains("minimized"))
    }

    // ── Scoring factors ─────────────────────────────────────────────────────

    @Test
    fun scoringRewardsFocusAudioMediaDpInPinAndRecency() {
        val governor = ThermalLodGovernor()
        val now = 1_000_000L
        val baseline = window("baseline", yawDeg = 0f, lastFocusedAtMillis = now)
        val focused = window("focused", yawDeg = 0f, focused = true, lastFocusedAtMillis = now - 1_000L)
        val audio = window("audio", yawDeg = 0f, audioFocus = true, lastFocusedAtMillis = now - 1_000L)
        val media = window(
            "media",
            yawDeg = 0f,
            kind = WindowKind.MEDIA_PLAYER,
            lastFocusedAtMillis = now - 1_000L,
        )
        val dpIn = window(
            "dpin",
            yawDeg = 0f,
            kind = WindowKind.DP_IN_STREAM,
            lastFocusedAtMillis = now - 1_000L,
        )
        val pinned = window(
            "pinned",
            yawDeg = 0f,
            pinned = true,
            lastFocusedAtMillis = now - 1_000L,
        )
        val immersive = window(
            "immersive",
            yawDeg = 0f,
            immersive = true,
            lastFocusedAtMillis = now - 1_000L,
        )
        val stale = window("stale", yawDeg = 0f, lastFocusedAtMillis = now - 600_000L)

        val windows = listOf(baseline, focused, audio, media, dpIn, pinned, immersive, stale)
        val result = governor
            .evaluate(windows, ThermalPressure.NOMINAL, now, playingMediaWindowIds = setOf("media"))
            .byId()

        val baselineScore = result.getValue("baseline").score
        assertTrue(result.getValue("focused").score > baselineScore)
        assertTrue(result.getValue("audio").score > baselineScore)
        assertTrue(result.getValue("media").score > baselineScore)
        assertTrue(result.getValue("dpin").score > baselineScore)
        assertTrue(result.getValue("pinned").score > baselineScore)
        assertTrue(result.getValue("immersive").score > baselineScore)
        assertTrue(result.getValue("stale").score < baselineScore)

        assertTrue(result.getValue("focused").reason.contains("focused"))
        assertTrue(result.getValue("audio").reason.contains("audio_focus"))
        assertTrue(result.getValue("media").reason.contains("media_playing"))
        assertTrue(result.getValue("dpin").reason.contains("dp_in_realtime"))
        assertTrue(result.getValue("pinned").reason.contains("pinned"))
        assertTrue(result.getValue("immersive").reason.contains("immersive"))
        assertFalse(result.getValue("stale").reason.contains("recent"))
        assertTrue(result.getValue("baseline").reason.contains("recent"))
    }

    @Test
    fun dpInRealtimeOutranksEvenCenteredOrdinaryAppWhenOffAxis() {
        val now = 500_000L
        val dpInOffAxis = window(
            "dpin-off",
            yawDeg = 60f,
            kind = WindowKind.DP_IN_STREAM,
            lastFocusedAtMillis = now,
        )
        val regularCenter = window("regular-center", yawDeg = 0f, lastFocusedAtMillis = now)

        val result = ThermalLodGovernor()
            .evaluate(listOf(dpInOffAxis, regularCenter), ThermalPressure.NOMINAL, now)
            .byId()

        assertTrue(result.getValue("dpin-off").score > result.getValue("regular-center").score)
        assertEquals(WindowLod.FULL, result.getValue("dpin-off").targetLod)
        assertTrue(result.getValue("dpin-off").reason.contains("off_fov"))
        assertTrue(result.getValue("regular-center").reason.contains("in_fov"))
    }

    @Test
    fun mediaPlayerWithAudioFocusIsTreatedAsPlayingWithoutExplicitIds() {
        val now = 700_000L
        val player = window(
            "media-audio",
            yawDeg = 0f,
            kind = WindowKind.MEDIA_PLAYER,
            audioFocus = true,
            lastFocusedAtMillis = now,
        )
        val plain = window("plain", yawDeg = 0f, lastFocusedAtMillis = now)
        val result = ThermalLodGovernor()
            .evaluate(listOf(player, plain), ThermalPressure.NOMINAL, now)
            .byId()
        assertTrue(result.getValue("media-audio").reason.contains("media_playing"))
        assertFalse(result.getValue("plain").reason.contains("media_playing"))
        assertTrue(result.getValue("media-audio").score > result.getValue("plain").score)
    }

    @Test
    fun pinnedAndFreshWindowsWinBudgetTiesOverStaleUnpinnedWindows() {
        val governor = ThermalLodGovernor(
            LodPolicyConfig(fullWindowBudget = 1, reducedWindowBudget = 1),
        )
        val now = 800_000L
        val pinnedStale = window(
            "pinned",
            yawDeg = 0f,
            pinned = true,
            lastFocusedAtMillis = now - 100_000L,
        )
        val freshUnpinned = window("fresh", yawDeg = 0f, lastFocusedAtMillis = now)
        val staleUnpinned = window("stale", yawDeg = 0f, lastFocusedAtMillis = now - 600_000L)

        val result = governor
            .evaluate(listOf(pinnedStale, freshUnpinned, staleUnpinned), ThermalPressure.NOMINAL, now)
            .byId()

        assertTrue(result.getValue("pinned").score > result.getValue("fresh").score)
        assertTrue(result.getValue("fresh").score > result.getValue("stale").score)
        assertEquals(WindowLod.FULL, result.getValue("pinned").targetLod)
        assertEquals(WindowLod.REDUCED, result.getValue("fresh").targetLod)
        assertEquals(WindowLod.HIBERNATED, result.getValue("stale").targetLod)
    }

    // ── 70° FOV angular geometry ────────────────────────────────────────────

    @Test
    fun angularScoringUsesSeventyDegreeFovCenterAndSphericalGeometry() {
        val governor = ThermalLodGovernor()
        val now = 900_000L
        val poses = listOf(0f, 20f, 34f, 36f, 60f, 90f, 180f)
        val windows = poses.mapIndexed { index, yaw ->
            window("ang-$index", yawDeg = yaw, lastFocusedAtMillis = now)
        }
        val byId = governor.evaluate(windows, ThermalPressure.NOMINAL, now).byId()

        val scores = poses.indices.map { byId.getValue("ang-$it").score }
        assertTrue("higher angular offset must score lower", scores.zipWithNext().all { (a, b) -> a > b })

        // 70° FOV => ±35° half-angle. 0/20/34 are inside, 36+ are outside.
        listOf(0, 1, 2).forEach { index ->
            assertTrue(byId.getValue("ang-$index").reason.contains("in_fov"))
        }
        listOf(3, 4, 5, 6).forEach { index ->
            assertTrue(byId.getValue("ang-$index").reason.contains("off_fov"))
        }

        // Elevation is angular distance too.
        val elevationPair = governor
            .evaluate(
                listOf(
                    window("elev-0", yawDeg = 0f, elevationDeg = 0f, lastFocusedAtMillis = now),
                    window("elev-30", yawDeg = 0f, elevationDeg = 30f, lastFocusedAtMillis = now),
                ),
                ThermalPressure.NOMINAL,
                now,
            )
            .byId()
        assertTrue(
            elevationPair.getValue("elev-0").score > elevationPair.getValue("elev-30").score,
        )

        // Direct geometry checks.
        assertEquals(
            0f,
            ThermalLodGovernor.angularDistanceFromCenterDeg(SpatialPose.fromSpherical(0f, 0f, 2f)),
            0.05f,
        )
        assertEquals(
            35f,
            ThermalLodGovernor.angularDistanceFromCenterDeg(SpatialPose.fromSpherical(0f, 35f, 2f)),
            0.1f,
        )
        assertEquals(
            180f,
            ThermalLodGovernor.angularDistanceFromCenterDeg(SpatialPose(x = 0f, y = 0f, z = -2f)),
            0.1f,
        )
        // Degenerate zero-distance pose is treated as fully off-FOV, not NaN.
        assertEquals(
            180f,
            ThermalLodGovernor.angularDistanceFromCenterDeg(SpatialPose(x = 0f, y = 0f, z = 0f)),
            0.1f,
        )
    }

    // ── Hysteresis stability ────────────────────────────────────────────────

    @Test
    fun hysteresisPreventsFlickerBetweenFullAndReducedNearBoundary() {
        val governor = ThermalLodGovernor(
            LodPolicyConfig(
                fullWindowBudget = 1,
                reducedWindowBudget = 1,
                fullHysteresisBonus = 80f,
                reducedHysteresisBonus = 40f,
                promotionHoldMillis = 2_000L,
                demotionHoldMillis = 500L,
                promotionConfirmEvaluations = 2,
            ),
        )
        fun a(yaw: Float) = window("win-a", yawDeg = yaw, lastFocusedAtMillis = 1_000L)
        fun b(yaw: Float) = window("win-b", yawDeg = yaw, lastFocusedAtMillis = 1_000L)

        val initial = governor.evaluate(listOf(a(0f), b(1.5f)), ThermalPressure.NOMINAL, 1_000L).byId()
        assertEquals(WindowLod.FULL, initial.getValue("win-a").targetLod)
        assertEquals(WindowLod.REDUCED, initial.getValue("win-b").targetLod)

        // B repeatedly nudges slightly ahead (~4.3 raw points), crossing the
        // raw score boundary every tick. The FULL incumbent's hysteresis bonus
        // keeps the assignment stable: zero LOD transitions across 25 ticks.
        val observedLods = mutableSetOf<WindowLod>()
        for (tick in 0 until 25) {
            val now = 2_000L + tick * 100L
            val windows = if (tick % 2 == 0) {
                listOf(a(1f), b(0f))
            } else {
                listOf(a(0f), b(1f))
            }
            val result = governor.evaluate(windows, ThermalPressure.NOMINAL, now).byId()
            val lodA = result.getValue("win-a").targetLod
            val lodB = result.getValue("win-b").targetLod
            observedLods += lodA
            observedLods += lodB
            assertEquals("tick=$tick incumbent must stay FULL", WindowLod.FULL, lodA)
            assertEquals("tick=$tick challenger must stay REDUCED", WindowLod.REDUCED, lodB)
            assertEquals(1, result.values.count { it.targetLod == WindowLod.FULL })
            assertEquals(2, result.values.count { it.targetLod != WindowLod.HIBERNATED })
        }
        assertEquals(setOf(WindowLod.FULL, WindowLod.REDUCED), observedLods)
    }

    @Test
    fun hysteresisPreventsFlickerBetweenReducedAndHibernatedNearBoundary() {
        val governor = ThermalLodGovernor(
            LodPolicyConfig(
                fullWindowBudget = 0,
                reducedWindowBudget = 1,
                promotionHoldMillis = 2_000L,
                demotionHoldMillis = 500L,
                promotionConfirmEvaluations = 2,
            ),
        )
        fun a(yaw: Float) = window("win-a", yawDeg = yaw, lastFocusedAtMillis = 1_000L)
        fun b(yaw: Float) = window("win-b", yawDeg = yaw, lastFocusedAtMillis = 1_000L)

        val initial = governor.evaluate(listOf(a(0f), b(1.5f)), ThermalPressure.NOMINAL, 1_000L).byId()
        assertEquals(WindowLod.REDUCED, initial.getValue("win-a").targetLod)
        assertEquals(WindowLod.HIBERNATED, initial.getValue("win-b").targetLod)

        val observedLods = mutableSetOf<WindowLod>()
        for (tick in 0 until 20) {
            val now = 2_000L + tick * 100L
            val windows = if (tick % 2 == 0) {
                listOf(a(1f), b(0f))
            } else {
                listOf(a(0f), b(1f))
            }
            val result = governor.evaluate(windows, ThermalPressure.NOMINAL, now).byId()
            val lodA = result.getValue("win-a").targetLod
            val lodB = result.getValue("win-b").targetLod
            observedLods += lodA
            observedLods += lodB
            assertEquals("tick=$tick incumbent must stay REDUCED", WindowLod.REDUCED, lodA)
            assertEquals("tick=$tick challenger must stay HIBERNATED", WindowLod.HIBERNATED, lodB)
            assertEquals(1, result.values.count { it.targetLod != WindowLod.HIBERNATED })
        }
        assertEquals(setOf(WindowLod.REDUCED, WindowLod.HIBERNATED), observedLods)
    }

    @Test
    fun promotionRequiresDwellAndConfirmationWhileDemotionHolds() {
        val governor = ThermalLodGovernor(
            LodPolicyConfig(
                fullWindowBudget = 1,
                reducedWindowBudget = 1,
                fullHysteresisBonus = 80f,
                reducedHysteresisBonus = 40f,
                promotionHoldMillis = 1_000L,
                demotionHoldMillis = 500L,
                promotionConfirmEvaluations = 2,
            ),
        )
        val t0 = 10_000L
        fun contested() = listOf(
            // A pushed to 30° (in-FOV, far from center); B at dead center.
            // B's raw score beats A by ~128 points (> 80 hysteresis bonus).
            window("win-a", yawDeg = 30f, lastFocusedAtMillis = t0),
            window("win-b", yawDeg = 0f, lastFocusedAtMillis = t0),
        )
        val initial = governor
            .evaluate(
                listOf(
                    window("win-a", yawDeg = 0f, lastFocusedAtMillis = t0),
                    window("win-b", yawDeg = 1f, lastFocusedAtMillis = t0),
                ),
                ThermalPressure.NOMINAL,
                t0,
            )
            .byId()
        assertEquals(WindowLod.FULL, initial.getValue("win-a").targetLod)
        assertEquals(WindowLod.REDUCED, initial.getValue("win-b").targetLod)

        // t+400: A's demotion hold (500ms) blocks the swap, so B has no FULL slot.
        val at400 = governor.evaluate(contested(), ThermalPressure.NOMINAL, t0 + 400L).byId()
        assertEquals(WindowLod.FULL, at400.getValue("win-a").targetLod)
        assertEquals(WindowLod.REDUCED, at400.getValue("win-b").targetLod)
        assertTrue(at400.getValue("win-b").reason.contains("budget_wait"))

        // t+600: A's demotion hold elapsed -> A reduces. B's promotion dwell
        // (1000ms) is not yet satisfied, so the FULL slot stays safely idle.
        val at600 = governor.evaluate(contested(), ThermalPressure.NOMINAL, t0 + 600L).byId()
        assertEquals(WindowLod.REDUCED, at600.getValue("win-a").targetLod)
        assertEquals(WindowLod.REDUCED, at600.getValue("win-b").targetLod)
        assertTrue(at600.getValue("win-b").reason.contains("promotion_hold"))
        assertEquals(0, at600.values.count { it.targetLod == WindowLod.FULL })

        // t+900: confirmations reached, but dwell still under 1000ms -> hold.
        val at900 = governor.evaluate(contested(), ThermalPressure.NOMINAL, t0 + 900L).byId()
        assertEquals(WindowLod.REDUCED, at900.getValue("win-a").targetLod)
        assertEquals(WindowLod.REDUCED, at900.getValue("win-b").targetLod)
        assertTrue(at900.getValue("win-b").reason.contains("promotion_hold"))

        // t+1100: dwell 1100ms >= 1000ms and confirmed -> B promotes to FULL.
        val at1100 = governor.evaluate(contested(), ThermalPressure.NOMINAL, t0 + 1_100L).byId()
        assertEquals(WindowLod.REDUCED, at1100.getValue("win-a").targetLod)
        val promoted = at1100.getValue("win-b")
        assertEquals(WindowLod.FULL, promoted.targetLod)
        assertEquals(120, promoted.targetFpsCap)
        assertTrue(promoted.reason.contains("promoted"))
        assertEquals(60, at1100.getValue("win-a").targetFpsCap)
        assertEquals(1, at1100.values.count { it.targetLod == WindowLod.FULL })
        assertEquals(2, at1100.values.count { it.targetLod != WindowLod.HIBERNATED })
    }

    @Test
    fun promotionConfirmationResetsWhenDesiredStateInterrupts() {
        val governor = ThermalLodGovernor(
            LodPolicyConfig(
                fullWindowBudget = 1,
                reducedWindowBudget = 1,
                fullHysteresisBonus = 80f,
                reducedHysteresisBonus = 40f,
                promotionHoldMillis = 0L,
                demotionHoldMillis = 0L,
                promotionConfirmEvaluations = 3,
            ),
        )
        val t0 = 20_000L
        fun scene(aYaw: Float, bYaw: Float) = listOf(
            window("win-a", yawDeg = aYaw, lastFocusedAtMillis = t0),
            window("win-b", yawDeg = bYaw, lastFocusedAtMillis = t0),
        )
        val initial = governor.evaluate(scene(0f, 1f), ThermalPressure.NOMINAL, t0).byId()
        assertEquals(WindowLod.FULL, initial.getValue("win-a").targetLod)

        // First promotion tick -> B held by confirmation count.
        val tick1 = governor.evaluate(scene(30f, 0f), ThermalPressure.NOMINAL, t0 + 100L).byId()
        assertEquals(WindowLod.REDUCED, tick1.getValue("win-b").targetLod)
        assertTrue(tick1.getValue("win-b").reason.contains("promotion_confirm"))

        // A interruption returns B to its steady desired REDUCED, clearing pending.
        val interrupted = governor.evaluate(scene(0f, 1f), ThermalPressure.NOMINAL, t0 + 150L).byId()
        assertEquals(WindowLod.REDUCED, interrupted.getValue("win-b").targetLod)

        // Confirmation count restarts at 1.
        val restart1 = governor.evaluate(scene(30f, 0f), ThermalPressure.NOMINAL, t0 + 200L).byId()
        assertEquals(WindowLod.REDUCED, restart1.getValue("win-b").targetLod)
        assertTrue(restart1.getValue("win-b").reason.contains("promotion_confirm"))

        val restart2 = governor.evaluate(scene(30f, 0f), ThermalPressure.NOMINAL, t0 + 300L).byId()
        assertEquals(WindowLod.REDUCED, restart2.getValue("win-b").targetLod)

        val restart3 = governor.evaluate(scene(30f, 0f), ThermalPressure.NOMINAL, t0 + 400L).byId()
        assertEquals(WindowLod.FULL, restart3.getValue("win-b").targetLod)
        assertEquals(WindowLod.REDUCED, restart3.getValue("win-a").targetLod)
    }

    @Test
    fun shortLivedScoreSpikeCannotEvictIncumbentDuringDemotionHold() {
        val governor = ThermalLodGovernor(
            LodPolicyConfig(
                fullWindowBudget = 1,
                reducedWindowBudget = 1,
                fullHysteresisBonus = 80f,
                reducedHysteresisBonus = 40f,
                promotionHoldMillis = 0L,
                demotionHoldMillis = 1_000L,
                promotionConfirmEvaluations = 1,
            ),
        )
        val t0 = 30_000L
        fun a(yaw: Float) = window("win-a", yawDeg = yaw, lastFocusedAtMillis = t0)
        fun b(yaw: Float) = window("win-b", yawDeg = yaw, lastFocusedAtMillis = t0)

        val initial = governor.evaluate(listOf(a(0f), b(1.5f)), ThermalPressure.NOMINAL, t0).byId()
        assertEquals(WindowLod.FULL, initial.getValue("win-a").targetLod)
        assertEquals(WindowLod.REDUCED, initial.getValue("win-b").targetLod)

        // B jumps to center; A is pushed to 30°. Before 1000ms neither can flip.
        val at200 = governor.evaluate(listOf(a(30f), b(0f)), ThermalPressure.NOMINAL, t0 + 200L).byId()
        assertEquals(WindowLod.FULL, at200.getValue("win-a").targetLod)
        assertEquals(WindowLod.REDUCED, at200.getValue("win-b").targetLod)
        assertTrue(at200.getValue("win-a").reason.contains("demotion_hold"))
        assertTrue(at200.getValue("win-b").reason.contains("budget_wait"))

        val at800 = governor.evaluate(listOf(a(30f), b(0f)), ThermalPressure.NOMINAL, t0 + 800L).byId()
        assertEquals(WindowLod.FULL, at800.getValue("win-a").targetLod)
        assertEquals(WindowLod.REDUCED, at800.getValue("win-b").targetLod)

        // After the hold elapses the swap completes atomically within budget.
        val at1200 = governor.evaluate(listOf(a(30f), b(0f)), ThermalPressure.NOMINAL, t0 + 1_200L).byId()
        assertEquals(WindowLod.REDUCED, at1200.getValue("win-a").targetLod)
        assertEquals(WindowLod.FULL, at1200.getValue("win-b").targetLod)
        assertEquals(1, at1200.values.count { it.targetLod == WindowLod.FULL })
        assertEquals(2, at1200.values.count { it.targetLod != WindowLod.HIBERNATED })
    }

    // ── Budget stress + policy/config behavior ──────────────────────────────

    @Test
    fun repeatedEvaluationAcrossPressureCyclesAndWindowMovesEnforcesBudgets() {
        val governor = ThermalLodGovernor()
        val base = thirtyConcurrentApps()
        val pressureCycle = listOf(
            ThermalPressure.NOMINAL,
            ThermalPressure.MODERATE,
            ThermalPressure.ELEVATED,
            ThermalPressure.CRITICAL,
            ThermalPressure.ELEVATED,
            ThermalPressure.MODERATE,
            ThermalPressure.NOMINAL,
            ThermalPressure.CRITICAL,
        )
        var now = 500_000L

        repeat(40) { tick ->
            now += 400L
            val pressure = pressureCycle[tick % pressureCycle.size]
            val windows = base.mapIndexed { index, original ->
                if (index == 15) {
                    // Focused app always owns focus and updates its recency.
                    original.copy(lastFocusedAtMillis = now)
                } else {
                    val yaw = (((tick * 37 + index * 23) % 200) - 100).toFloat()
                    val elevation = (((tick * 13 + index * 7) % 60) - 30).toFloat()
                    original.copy(
                        pose = SpatialPose.fromSpherical(yaw, elevation, 2.1f),
                        lastFocusedAtMillis = if ((tick + index) % 5 == 0) now else original.lastFocusedAtMillis,
                        pinned = index % 7 == 0,
                    )
                }
            }

            val result = governor.evaluate(windows, pressure, now)
            val byId = result.byId()
            assertEquals(30, result.size)
            assertEquals(30, byId.size)
            assertEquals(base.map { it.id }.toSet(), byId.keys)

            val full = result.countLod(WindowLod.FULL)
            val reduced = result.countLod(WindowLod.REDUCED)
            val hibernated = result.countLod(WindowLod.HIBERNATED)
            val resident = full + reduced

            // Exactly one protected window (app-15) is present; budgets hold.
            assertTrue(
                "tick=$tick pressure=$pressure full=$full budget=${governor.fullWindowBudget(pressure)}",
                full <= governor.fullWindowBudget(pressure),
            )
            assertTrue(
                "tick=$tick pressure=$pressure resident=$resident budget=${governor.activeWindowBudget(pressure)}",
                resident <= governor.activeWindowBudget(pressure),
            )
            assertEquals(30, resident + hibernated)
            assertEquals(WindowLod.FULL, byId.getValue("app-15").targetLod)
            assertEquals(120, byId.getValue("app-15").targetFpsCap)

            result.forEach { score ->
                assertTrue(score.score.isFinite())
                assertTrue(score.reason.isNotBlank())
                assertEquals(
                    governor.config.fpsCapFor(score.targetLod),
                    score.targetFpsCap,
                )
            }
            assertEquals(governor.activeWindowBudget(pressure), governor.config.activeBudgetFor(pressure))
        }
    }

    @Test
    fun workspaceStateOverloadAndApplyToUpdateWindowLodFields() {
        val governor = ThermalLodGovernor()
        val windows = thirtyConcurrentApps()
        val now = 250_000L
        val state = AuraWorkspaceState(
            windows = windows,
            focusedWindowId = "app-15",
            media = AuraMediaState(isPlaying = true, nowPlayingTitle = "Demo Reel"),
        )

        val scores = governor.evaluate(state, ThermalPressure.CRITICAL, now)
        assertLodCounts(scores, full = 1, reduced = 1, hibernated = 28)

        val applied = governor.applyTo(windows, scores)
        assertEquals(windows.size, applied.size)
        assertEquals(1, applied.count { it.lod == WindowLod.FULL })
        assertEquals(1, applied.count { it.lod == WindowLod.REDUCED })
        assertEquals(28, applied.count { it.lod == WindowLod.HIBERNATED })
        val byId = applied.associateBy { it.id }
        assertEquals("app-15", applied.first { it.lod == WindowLod.FULL }.id)
        assertTrue(byId.getValue("app-15").focused)

        // applyTo only mutates LOD; geometry and metadata are preserved.
        windows.zip(applied).forEach { (before, after) ->
            assertEquals(before.id, after.id)
            assertEquals(before.title, after.title)
            assertEquals(before.kind, after.kind)
            assertEquals(before.pose, after.pose)
            assertEquals(before.createdAtMillis, after.createdAtMillis)
        }

        // Playing media player inferred from AuraMediaState.isPlaying.
        val mediaPlayer = window(
            "media",
            yawDeg = 0f,
            kind = WindowKind.MEDIA_PLAYER,
            lastFocusedAtMillis = now,
        )
        val mediaState = AuraWorkspaceState(
            windows = listOf(mediaPlayer),
            focusedWindowId = "media",
            media = AuraMediaState(isPlaying = true),
        )
        val mediaScores = ThermalLodGovernor().evaluate(mediaState, ThermalPressure.NOMINAL, now)
        assertTrue(mediaScores.single().reason.contains("media_playing"))
        assertEquals(WindowLod.FULL, mediaScores.single().targetLod)
    }

    @Test
    fun budgetLadderScalesWithConfiguredBudgetsAndNeverIncreasesWithPressure() {
        val default = LodPolicyConfig.DEFAULT
        assertEquals(5, default.fullBudgetFor(ThermalPressure.NOMINAL))
        assertEquals(4, default.fullBudgetFor(ThermalPressure.MODERATE))
        assertEquals(2, default.fullBudgetFor(ThermalPressure.ELEVATED))
        assertEquals(1, default.fullBudgetFor(ThermalPressure.CRITICAL))
        assertEquals(3, default.reducedBudgetFor(ThermalPressure.NOMINAL))
        assertEquals(3, default.reducedBudgetFor(ThermalPressure.MODERATE))
        assertEquals(2, default.reducedBudgetFor(ThermalPressure.ELEVATED))
        assertEquals(1, default.reducedBudgetFor(ThermalPressure.CRITICAL))

        val small = LodPolicyConfig(fullWindowBudget = 2, reducedWindowBudget = 2)
        assertEquals(2, small.fullBudgetFor(ThermalPressure.NOMINAL))
        assertEquals(1, small.fullBudgetFor(ThermalPressure.MODERATE))
        assertEquals(0, small.fullBudgetFor(ThermalPressure.ELEVATED))
        assertEquals(0, small.fullBudgetFor(ThermalPressure.CRITICAL))
        assertEquals(2, small.reducedBudgetFor(ThermalPressure.NOMINAL))
        assertEquals(2, small.reducedBudgetFor(ThermalPressure.MODERATE))
        assertEquals(1, small.reducedBudgetFor(ThermalPressure.ELEVATED))
        assertEquals(0, small.reducedBudgetFor(ThermalPressure.CRITICAL))

        val expectedOrder = ThermalPressure.entries
        for (i in 0 until expectedOrder.lastIndex) {
            val lower = expectedOrder[i]
            val higher = expectedOrder[i + 1]
            assertTrue(small.fullBudgetFor(lower) >= small.fullBudgetFor(higher))
            assertTrue(small.reducedBudgetFor(lower) >= small.reducedBudgetFor(higher))
            assertTrue(small.activeBudgetFor(lower) >= small.activeBudgetFor(higher))
        }

        val custom = LodPolicyConfig(
            fullWindowBudget = 3,
            criticalFullBudget = 1,
            criticalReducedBudget = 1,
        )
        assertEquals(1, custom.fullBudgetFor(ThermalPressure.CRITICAL))
        assertEquals(1, custom.reducedBudgetFor(ThermalPressure.CRITICAL))
        assertEquals(2, custom.activeBudgetFor(ThermalPressure.CRITICAL))

        // Out-of-order overrides are clamped so pressure can never raise a budget.
        val clamped = LodPolicyConfig(
            fullWindowBudget = 2,
            moderateFullBudget = 99,
            elevatedFullBudget = 99,
            criticalFullBudget = 99,
            reducedWindowBudget = 1,
            moderateReducedBudget = 99,
            elevatedReducedBudget = 99,
            criticalReducedBudget = 99,
        )
        assertEquals(2, clamped.fullBudgetFor(ThermalPressure.NOMINAL))
        assertEquals(2, clamped.fullBudgetFor(ThermalPressure.MODERATE))
        assertEquals(2, clamped.fullBudgetFor(ThermalPressure.ELEVATED))
        assertEquals(2, clamped.fullBudgetFor(ThermalPressure.CRITICAL))
        assertEquals(1, clamped.reducedBudgetFor(ThermalPressure.CRITICAL))

        // Invalid policy values fail fast.
        assertIllegalArgument { LodPolicyConfig(fovDegrees = 0f) }
        assertIllegalArgument { LodPolicyConfig(fovDegrees = 200f) }
        assertIllegalArgument { LodPolicyConfig(fovDegrees = Float.NaN) }
        assertIllegalArgument { LodPolicyConfig(fullWindowBudget = -1) }
        assertIllegalArgument { LodPolicyConfig(reducedWindowBudget = -1) }
        assertIllegalArgument { LodPolicyConfig(promotionConfirmEvaluations = 0) }
        assertIllegalArgument { LodPolicyConfig(promotionHoldMillis = -1L) }
        assertIllegalArgument { LodPolicyConfig(demotionHoldMillis = -1L) }
        assertIllegalArgument { LodPolicyConfig(recencyWindowMillis = 0L) }
        assertIllegalArgument { LodPolicyConfig(fullHysteresisBonus = -5f) }
        assertIllegalArgument { LodPolicyConfig(reducedHysteresisBonus = Float.NaN) }
    }

    @Test
    fun thermalPressureMapsTemperatureReadingsToFourTiers() {
        assertEquals(4, ThermalPressure.entries.size)
        assertEquals(
            listOf(
                ThermalPressure.NOMINAL,
                ThermalPressure.MODERATE,
                ThermalPressure.ELEVATED,
                ThermalPressure.CRITICAL,
            ),
            ThermalPressure.entries.toList(),
        )
        assertEquals(ThermalPressure.NOMINAL, ThermalPressure.fromTemperature(30f))
        assertEquals(ThermalPressure.NOMINAL, ThermalPressure.fromTemperature(39.9f))
        assertEquals(ThermalPressure.MODERATE, ThermalPressure.fromTemperature(40f))
        assertEquals(ThermalPressure.MODERATE, ThermalPressure.fromTemperature(43.9f))
        assertEquals(ThermalPressure.ELEVATED, ThermalPressure.fromTemperature(44f))
        assertEquals(ThermalPressure.ELEVATED, ThermalPressure.fromTemperature(46.9f))
        assertEquals(ThermalPressure.CRITICAL, ThermalPressure.fromTemperature(47f))
        assertEquals(ThermalPressure.CRITICAL, ThermalPressure.fromTemperature(60f))
        assertEquals(ThermalPressure.NOMINAL, ThermalPressure.fromTemperature(Float.NaN))
    }

    @Test
    fun resetClearsHysteresisSoFreshEvaluationAssignsImmediately() {
        val governor = ThermalLodGovernor(
            LodPolicyConfig(
                fullWindowBudget = 1,
                reducedWindowBudget = 1,
                promotionHoldMillis = 5_000L,
                promotionConfirmEvaluations = 3,
            ),
        )
        val t0 = 40_000L
        val a = window("win-a", yawDeg = 0f, lastFocusedAtMillis = t0)
        val b = window("win-b", yawDeg = 1f, lastFocusedAtMillis = t0)
        val initial = governor.evaluate(listOf(a, b), ThermalPressure.NOMINAL, t0).byId()
        assertEquals(WindowLod.FULL, initial.getValue("win-a").targetLod)
        assertEquals(WindowLod.REDUCED, initial.getValue("win-b").targetLod)

        // Swap poses; hysteresis keeps incumbent while dwell/confirmation run.
        val aMoved = window("win-a", yawDeg = 30f, lastFocusedAtMillis = t0)
        val bMoved = window("win-b", yawDeg = 0f, lastFocusedAtMillis = t0)
        val held = governor.evaluate(listOf(aMoved, bMoved), ThermalPressure.NOMINAL, t0 + 100L).byId()
        assertEquals(WindowLod.FULL, held.getValue("win-a").targetLod)
        assertEquals(WindowLod.REDUCED, held.getValue("win-b").targetLod)

        // Reset drops history, so the next evaluation ranks from scratch.
        governor.reset()
        val fresh = governor.evaluate(listOf(aMoved, bMoved), ThermalPressure.NOMINAL, t0 + 200L).byId()
        assertEquals(WindowLod.REDUCED, fresh.getValue("win-a").targetLod)
        assertEquals(WindowLod.FULL, fresh.getValue("win-b").targetLod)
    }

    @Test
    fun emptyWindowListReturnsEmptyAndClearsStateSafely() {
        val governor = ThermalLodGovernor()
        val now = 50_000L
        val first = governor.evaluate(
            listOf(window("win-a", yawDeg = 0f, lastFocusedAtMillis = now)),
            ThermalPressure.NOMINAL,
            now,
        )
        assertEquals(1, first.size)

        val empty = governor.evaluate(emptyList(), ThermalPressure.CRITICAL, now + 100L)
        assertTrue(empty.isEmpty())

        // A previously seen window re-evaluated after the empty reset gets a
        // fresh direct assignment rather than stale hysteresis.
        val afterEmpty = governor.evaluate(
            listOf(window("win-a", yawDeg = 0f, lastFocusedAtMillis = now)),
            ThermalPressure.NOMINAL,
            now + 200L,
        )
        assertEquals(1, afterEmpty.size)
        assertEquals(WindowLod.FULL, afterEmpty.single().targetLod)
        assertTrue(afterEmpty.single().reason.contains("initial"))
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun assertIllegalArgument(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected IllegalArgumentException", threw)
    }
}
