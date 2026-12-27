package com.bloodaura.workspace.displays

import com.bloodaura.core.hardware.AuraHardwareProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.tan

class VirtualMonitorOrchestratorTest {

    private fun orchestrator() = VirtualMonitorOrchestrator()

    private fun VirtualMonitorOrchestrator.add(
        preset: MonitorResolutionPreset,
        id: String,
        refreshHz: Int = 72,
        distanceMeters: Float = VirtualMonitorOrchestrator.DEFAULT_DISTANCE_METERS,
        primary: Boolean = false,
    ): MonitorMutationResult = addMonitor(
        preset = preset,
        id = id,
        refreshHz = refreshHz,
        distanceMeters = distanceMeters,
        primary = primary,
    )

    // ── Presets & catalog ──────────────────────────────────────────────────

    @Test
    fun resolutionPresets_coverAllRequiredFormFactors() {
        assertEquals(1920, MonitorResolutionPreset.FHD_1080P.widthPx)
        assertEquals(1080, MonitorResolutionPreset.FHD_1080P.heightPx)
        assertEquals(2560, MonitorResolutionPreset.QHD_1440P.widthPx)
        assertEquals(1440, MonitorResolutionPreset.QHD_1440P.heightPx)
        assertEquals(3840, MonitorResolutionPreset.UHD_4K.widthPx)
        assertEquals(2160, MonitorResolutionPreset.UHD_4K.heightPx)
        assertEquals(3440, MonitorResolutionPreset.ULTRAWIDE_21_9.widthPx)
        assertEquals(1440, MonitorResolutionPreset.ULTRAWIDE_21_9.heightPx)
        assertEquals(5120, MonitorResolutionPreset.SUPERWIDE_32_9.widthPx)
        assertEquals(1440, MonitorResolutionPreset.SUPERWIDE_32_9.heightPx)
        assertEquals(1440, MonitorResolutionPreset.PORTRAIT_CODING.widthPx)
        assertEquals(2560, MonitorResolutionPreset.PORTRAIT_CODING.heightPx)
        val portrait = orchestrator().createMonitor(MonitorResolutionPreset.PORTRAIT_CODING, "portrait")
        assertTrue(portrait.isPortrait)
        assertFalse(orchestrator().createMonitor(MonitorResolutionPreset.FHD_1080P, "fhd").isPortrait)

        MonitorResolutionPreset.entries.forEach { preset ->
            assertEquals(preset.widthPx.toLong() * preset.heightPx.toLong(), preset.pixelCount)
            assertEquals(
                preset.widthPx.toFloat() / preset.heightPx.toFloat(),
                preset.aspectRatio,
                0.0001f,
            )
            assertTrue(preset.displayName.isNotBlank())
            assertTrue(preset.aspectLabel.isNotBlank())
            assertTrue(AuraHardwareProfile.isSupportedRefreshRate(preset.defaultRefreshHz))
            assertTrue(preset.maxAngularWidthDeg > 0f)
        }
    }

    // ── Angular width at 32 PPD / FOV ──────────────────────────────────────

    @Test
    fun optimalAngularWidth_uses32PpdAndRespectsFovAndFormFactorCaps() {
        val o = orchestrator()

        // FHD ideal at 32 PPD is 60°, capped by comfort width 54°.
        assertEquals(54f, o.optimalAngularWidthDeg(MonitorResolutionPreset.FHD_1080P), 0.01f)
        // Higher-res 16:9 panels stay at the same 54° comfort cap.
        assertEquals(54f, o.optimalAngularWidthDeg(MonitorResolutionPreset.QHD_1440P), 0.01f)
        assertEquals(54f, o.optimalAngularWidthDeg(MonitorResolutionPreset.UHD_4K), 0.01f)
        // Wide formats get wider panoramic caps.
        assertEquals(70f, o.optimalAngularWidthDeg(MonitorResolutionPreset.ULTRAWIDE_21_9), 0.01f)
        assertEquals(90f, o.optimalAngularWidthDeg(MonitorResolutionPreset.SUPERWIDE_32_9), 0.01f)

        // Portrait is limited by Aura's 40.7° vertical FOV, not by 32 PPD.
        val portraitMax = o.maxAngularWidthDeg(MonitorResolutionPreset.PORTRAIT_CODING)
        val expectedVerticalCap = Math.toDegrees(
            2.0 * kotlin.math.atan(
                tan(Math.toRadians(AuraHardwareProfile.FOV_VERTICAL_DEG / 2.0)) *
                    MonitorResolutionPreset.PORTRAIT_CODING.aspectRatio,
            ),
        ).toFloat()
        assertEquals(expectedVerticalCap, portraitMax, 0.01f)
        assertTrue(portraitMax < MonitorResolutionPreset.PORTRAIT_CODING.maxAngularWidthDeg)
        assertEquals(portraitMax, o.optimalAngularWidthDeg(MonitorResolutionPreset.PORTRAIT_CODING), 0.01f)

        // Every preset's default panel fits vertically inside Aura's 40.7° FOV.
        MonitorResolutionPreset.entries.forEach { preset ->
            val spec = o.createMonitor(preset, "m-${preset.name}")
            assertTrue(
                "${preset.name} height ${spec.angularHeightDeg} exceeds vertical FOV",
                spec.angularHeightDeg <= AuraHardwareProfile.FOV_VERTICAL_DEG + 0.05f,
            )
            assertTrue(spec.angularWidthDeg <= preset.maxAngularWidthDeg + 0.05f)
            assertTrue(spec.angularWidthDeg <= AuraHardwareProfile.FOV_HORIZONTAL_DEG + 30f)
        }
    }

    @Test
    fun optimalAngularWidth_isCappedBy32PpdForSmallWidthPanels() {
        // One virtual pixel ≈ one Aura pixel at 32 PPD: 1920 px → 60° ideal.
        val fhdIdeal = MonitorResolutionPreset.FHD_1080P.widthPx / AuraHardwareProfile.PPD
        assertEquals(60f, fhdIdeal, 0.001f)
        val o = orchestrator()
        MonitorResolutionPreset.entries.forEach { preset ->
            val ideal = preset.widthPx / AuraHardwareProfile.PPD
            val optimal = o.optimalAngularWidthDeg(preset)
            // Never wider than the 1:1 32 PPD ideal, never collapsed.
            assertTrue(optimal <= ideal + 0.001f)
            assertTrue(optimal >= VirtualMonitorOrchestrator.MIN_ANGULAR_DEG)
        }
    }

    // ── Density & readability ──────────────────────────────────────────────

    @Test
    fun densityDpi_makesReferenceTextAtLeastHalfDegreeOnEveryPreset() {
        val o = orchestrator()
        MonitorResolutionPreset.entries.forEach { preset ->
            val spec = o.createMonitor(preset, "m-${preset.name}")
            assertTrue(spec.densityDpi in 160..640)
            assertTrue(
                "${preset.name} text is only ${o.textAngularHeightDeg(spec)}°",
                o.isTextReadable(spec),
            )
            assertEquals(
                0.5f,
                o.textAngularHeightDeg(spec),
                0.02f,
            )
        }
    }

    @Test
    fun densityDpi_scalesWithPixelDensityAndResolution() {
        val o = orchestrator()

        // Same 54° angular width: 4K needs about twice the dpi of 1080p.
        val fhdDpi = o.optimalDensityDpi(1920, 54f)
        val qhdDpi = o.optimalDensityDpi(2560, 54f)
        val uhdDpi = o.optimalDensityDpi(3840, 54f)
        assertTrue(uhdDpi > qhdDpi)
        assertTrue(qhdDpi > fhdDpi)
        assertEquals(uhdDpi.toFloat() / fhdDpi.toFloat(), 2f, 0.02f)

        // Exact formula: 160 * (0.5° * ppd) / 14sp.
        val expectedFhd = Math.round(160.0 * (0.5 * (1920.0 / 54.0)) / 14.0).toInt()
        assertEquals(expectedFhd, fhdDpi)

        // Shrinking a monitor's angular width raises its pixels-per-degree
        // and raises density so text never becomes tiny.
        assertTrue(o.optimalDensityDpi(2560, 36f) > o.optimalDensityDpi(2560, 54f))

        // Density stays inside Android's sane floor/ceiling.
        assertEquals(160, o.optimalDensityDpi(1920, 400f))
        assertEquals(640, o.optimalDensityDpi(7680, 10f))
    }

    @Test
    fun createMonitor_populatesGeometryDensityAndDefaults() {
        val o = orchestrator()
        val spec = o.createMonitor(
            preset = MonitorResolutionPreset.FHD_1080P,
            id = "main",
            label = "Work",
            distanceMeters = 2f,
            curveDeg = 18f,
        )

        assertEquals("main", spec.id)
        assertEquals("Work", spec.label)
        assertEquals(1920, spec.widthPx)
        assertEquals(1080, spec.heightPx)
        assertEquals(90, spec.refreshHz) // FHD preset default
        assertEquals(2f, spec.distanceMeters, 0.001f)
        assertEquals(18f, spec.curveDeg, 0.001f)
        assertEquals(0f, spec.yawDeg, 0.001f)
        assertFalse(spec.primary)
        assertEquals(2.038f, spec.physicalWidthMeters, 0.01f)
        assertEquals(spec.physicalWidthMeters / (16f / 9f), spec.heightMeters, 0.001f)
        assertTrue(spec.densityDpi in 160..640)
        assertEquals(spec.physicalWidthMeters / Math.toRadians(18.0).toFloat(), spec.curvatureRadiusMeters, 0.001f)
        assertEquals(1920f * 1080f, spec.pixelCount.toFloat(), 0.1f)
    }

    @Test
    fun createMonitor_clampsDistanceCurveAndSupportsCustomDensity() {
        val o = orchestrator()
        val near = o.createMonitor(MonitorResolutionPreset.FHD_1080P, "near", distanceMeters = 0.2f)
        assertEquals(AuraHardwareProfile.MIN_RADIUS_METERS, near.distanceMeters, 0.001f)
        val far = o.createMonitor(MonitorResolutionPreset.FHD_1080P, "far", distanceMeters = 99f)
        assertEquals(AuraHardwareProfile.MAX_RADIUS_METERS, far.distanceMeters, 0.001f)
        val curved = o.createMonitor(MonitorResolutionPreset.FHD_1080P, "curve", curveDeg = 120f)
        assertEquals(AuraHardwareProfile.MAX_CURVE_DEG, curved.curveDeg, 0.001f)
        val flat = o.createMonitor(MonitorResolutionPreset.FHD_1080P, "flat", curveDeg = 0f)
        assertEquals(0f, flat.curvatureRadiusMeters, 0.0001f)
        val custom = o.createMonitor(MonitorResolutionPreset.FHD_1080P, "custom", densityDpi = 240)
        assertEquals(240, custom.densityDpi)
        val clampedDpi = o.createMonitor(MonitorResolutionPreset.FHD_1080P, "clamped", densityDpi = 9999)
        assertEquals(640, clampedDpi.densityDpi)
    }

    @Test
    fun createMonitor_clampsPhysicalWidthAndKeepsTextReadableAtMaxDistance() {
        val o = orchestrator()
        val superwide = o.createMonitor(
            preset = MonitorResolutionPreset.SUPERWIDE_32_9,
            id = "far-wide",
            distanceMeters = AuraHardwareProfile.MAX_RADIUS_METERS,
        )
        assertTrue(superwide.physicalWidthMeters <= AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS + 0.001f)
        assertTrue(o.isTextReadable(superwide))

        val fhd = o.createMonitor(
            preset = MonitorResolutionPreset.FHD_1080P,
            id = "far-fhd",
            distanceMeters = 4.5f,
        )
        assertTrue(fhd.physicalWidthMeters <= AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS + 0.001f)
        assertTrue(o.isTextReadable(fhd))
        assertTrue(fhd.angularWidthDeg < o.optimalAngularWidthDeg(MonitorResolutionPreset.FHD_1080P))
    }

    // ── Arrangement & seamless panorama ────────────────────────────────────

    @Test
    fun arrange_singleMonitorIsCenteredAndSeamless() {
        val o = orchestrator()
        val result = o.add(MonitorResolutionPreset.FHD_1080P, "solo")
        assertTrue(result.accepted)
        val state = o.state.value
        assertEquals(1, state.arrangedMonitors.size)
        val monitor = state.arrangedMonitors.single()
        assertEquals(0f, monitor.centerYawDeg, 0.001f)
        assertTrue(abs(monitor.leftEdgeYawDeg + monitor.rightEdgeYawDeg) <= 0.001f)
        assertEquals(
            monitor.angularWidthDeg,
            monitor.rightEdgeYawDeg - monitor.leftEdgeYawDeg,
            0.001f,
        )
        assertEquals(monitor.angularWidthDeg / 2f, -monitor.leftEdgeYawDeg, 0.001f)
        assertEquals("solo", state.primaryMonitorId)
        assertEquals("solo", state.focusedMonitorId)
        assertTrue(state.validation.valid)
        assertNotNull(state.primaryMonitor)
        assertNotNull(state.focusedMonitor)
    }

    @Test
    fun arrange_threeMonitorsLockSeamsWithZeroGapOrOverlap() {
        val o = orchestrator()
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "left").accepted)
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "center").accepted)
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "right").accepted)
        val arranged = o.arrangedMonitors
        assertEquals(3, arranged.size)

        for (i in 0 until arranged.size - 1) {
            val a = arranged[i]
            val b = arranged[i + 1]
            // Seam match: right edge of one equals left edge of next.
            assertEquals(a.rightEdgeYawDeg, b.leftEdgeYawDeg, 0.001f)
            assertTrue(b.centerYawDeg > a.centerYawDeg)
            // Zero gap and zero overlap.
            assertEquals(0f, b.leftEdgeYawDeg - a.rightEdgeYawDeg, 0.001f)
            assertTrue(b.leftEdgeYawDeg >= a.rightEdgeYawDeg - 0.001f)
        }
        arranged.forEach { m ->
            assertEquals(m.angularWidthDeg, m.rightEdgeYawDeg - m.leftEdgeYawDeg, 0.001f)
            assertEquals(m.centerYawDeg, (m.leftEdgeYawDeg + m.rightEdgeYawDeg) / 2f, 0.001f)
        }
        // Primary (first) is centered at yaw 0; total arc 3 × 54° = 162°.
        assertEquals(0f, arranged.first().centerYawDeg, 0.001f)
        assertEquals(162f, o.state.value.totalAngularArcDeg, 0.05f)
        assertEquals(54f, arranged.first().angularWidthDeg, 0.05f)
        // Identical monitors stay identical in angular size.
        assertEquals(arranged[0].angularWidthDeg, arranged[1].angularWidthDeg, 0.001f)
        assertEquals(arranged[1].angularWidthDeg, arranged[2].angularWidthDeg, 0.001f)
    }

    @Test
    fun arrange_fiveMonitorsCompressIntoAtMost180DegreeArcAndStayReadable() {
        val o = orchestrator()
        repeat(5) { i ->
            val result = o.add(MonitorResolutionPreset.FHD_1080P, "m$i")
            assertTrue(result.accepted)
        }
        val state = o.state.value
        assertEquals(5, state.arrangedMonitors.size)
        assertTrue(state.validation.valid)
        assertTrue(state.totalAngularArcDeg <= VirtualMonitorOrchestrator.MAX_PANORAMA_ARC_DEG + 0.1f)
        assertEquals(180f, state.totalAngularArcDeg, 0.1f)

        val baseWidth = MonitorResolutionPreset.FHD_1080P.widthPx /
            MonitorResolutionPreset.FHD_1080P.maxAngularWidthDeg
        assertTrue(baseWidth > 32f)
        // 5 × 54° = 270° compressed to 180° → each is 36°.
        state.arrangedMonitors.forEach { monitor ->
            assertEquals(36f, monitor.angularWidthDeg, 0.1f)
            assertTrue(o.isTextReadable(monitor.spec))
            assertEquals(
                o.optimalDensityDpi(1920, monitor.angularWidthDeg),
                monitor.spec.densityDpi,
            )
        }
        for (i in 0 until state.arrangedMonitors.size - 1) {
            assertEquals(
                state.arrangedMonitors[i].rightEdgeYawDeg,
                state.arrangedMonitors[i + 1].leftEdgeYawDeg,
                0.001f,
            )
        }
    }

    @Test
    fun arrange_mixedFormFactorsStaySeamlessAndOrderedInArc() {
        val o = orchestrator()
        val specs = listOf(
            o.createMonitor(MonitorResolutionPreset.FHD_1080P, "a"),
            o.createMonitor(MonitorResolutionPreset.ULTRAWIDE_21_9, "b", primary = true),
            o.createMonitor(MonitorResolutionPreset.PORTRAIT_CODING, "c"),
            o.createMonitor(MonitorResolutionPreset.QHD_1440P, "d"),
        )
        val arranged = o.arrangeMonitors(specs)
        assertEquals(4, arranged.size)
        assertEquals(listOf("a", "b", "c", "d"), arranged.map { it.spec.id })
        assertEquals(0f, arranged[1].centerYawDeg, 0.001f)
        assertTrue(arranged[0].centerYawDeg < arranged[1].centerYawDeg)
        assertTrue(arranged[1].centerYawDeg < arranged[2].centerYawDeg)
        assertTrue(arranged[2].centerYawDeg < arranged[3].centerYawDeg)
        for (i in 0 until arranged.size - 1) {
            assertEquals(arranged[i].rightEdgeYawDeg, arranged[i + 1].leftEdgeYawDeg, 0.001f)
        }
        val arc = arranged.maxOf { it.rightEdgeYawDeg } - arranged.minOf { it.leftEdgeYawDeg }
        assertTrue(arc <= VirtualMonitorOrchestrator.MAX_PANORAMA_ARC_DEG + 0.1f)
        // Primary retains its flags after scaling.
        assertEquals(1, arranged.count { it.spec.primary })
        assertNotNull(o.state.value)
    }

    @Test
    fun arrange_scalesThreeSuperwideMonitorsSymmetricallyAroundPrimary() {
        val o = orchestrator()
        val primary = o.createMonitor(MonitorResolutionPreset.SUPERWIDE_32_9, "center", primary = true)
        val left = o.createMonitor(MonitorResolutionPreset.SUPERWIDE_32_9, "left")
        val right = o.createMonitor(MonitorResolutionPreset.SUPERWIDE_32_9, "right")
        val arranged = o.arrangeMonitors(listOf(left, primary, right))

        // 3 × 90° = 270° scaled to 180° → 60° each.
        arranged.forEach { monitor ->
            assertEquals(60f, monitor.angularWidthDeg, 0.2f)
            assertTrue(o.isTextReadable(monitor.spec))
        }
        assertEquals(-60f, arranged[0].centerYawDeg, 0.2f)
        assertEquals(0f, arranged[1].centerYawDeg, 0.001f)
        assertEquals(60f, arranged[2].centerYawDeg, 0.2f)
        assertEquals(arranged[0].rightEdgeYawDeg, arranged[1].leftEdgeYawDeg, 0.001f)
        assertEquals(arranged[1].rightEdgeYawDeg, arranged[2].leftEdgeYawDeg, 0.001f)
        assertEquals(180f, arranged.last().rightEdgeYawDeg - arranged.first().leftEdgeYawDeg, 0.2f)
    }

    @Test
    fun arrange_primaryInMiddleCentersEntireOrder() {
        val o = orchestrator()
        val specs = listOf(
            o.createMonitor(MonitorResolutionPreset.FHD_1080P, "left"),
            o.createMonitor(MonitorResolutionPreset.FHD_1080P, "center", primary = true),
            o.createMonitor(MonitorResolutionPreset.FHD_1080P, "right"),
        )
        val arranged = o.arrangeMonitors(specs)
        assertEquals(0f, arranged[1].centerYawDeg, 0.001f)
        assertEquals(-54f, arranged[0].centerYawDeg, 0.1f)
        assertEquals(54f, arranged[2].centerYawDeg, 0.1f)
        assertEquals(arranged[0].rightEdgeYawDeg, arranged[1].leftEdgeYawDeg, 0.001f)
        assertEquals(arranged[1].rightEdgeYawDeg, arranged[2].leftEdgeYawDeg, 0.001f)
    }

    @Test
    fun arrange_emptyListAndExcessListAreHandledSafely() {
        val o = orchestrator()
        assertTrue(o.arrangeMonitors(emptyList()).isEmpty())
        val seven = (0 until 7).map { o.createMonitor(MonitorResolutionPreset.FHD_1080P, "m$it") }
        val arranged = o.arrangeMonitors(seven)
        assertEquals(VirtualMonitorOrchestrator.MAX_MONITORS, arranged.size)
    }

    @Test
    fun seamInvariant_holdsForEveryMonitorCountOneThroughFive() {
        for (count in 1..5) {
            val o = orchestrator()
            repeat(count) { i ->
                val result = o.add(MonitorResolutionPreset.QHD_1440P, "m$i")
                assertTrue("count=$count index=$i failed: ${result.violations}", result.accepted)
            }
            val state = o.state.value
            assertEquals(count, state.arrangedMonitors.size)
            assertTrue(state.validation.valid)
            assertTrue(state.totalAngularArcDeg <= VirtualMonitorOrchestrator.MAX_PANORAMA_ARC_DEG + 0.1f)
            assertEquals(0f, state.arrangedMonitors.first().centerYawDeg, 0.001f)
            for (i in 0 until count - 1) {
                val a = state.arrangedMonitors[i]
                val b = state.arrangedMonitors[i + 1]
                assertEquals(a.rightEdgeYawDeg, b.leftEdgeYawDeg, 0.001f)
            }
            state.arrangedMonitors.forEach { monitor ->
                assertTrue(o.isTextReadable(monitor.spec))
                assertTrue(monitor.angularHeightDeg > 0f)
            }
        }
    }

    // ── Focus & primary switching ──────────────────────────────────────────

    @Test
    fun setPrimary_recentersThatMonitorAndDemotesPreviousPrimary() {
        val o = orchestrator()
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "a").accepted)
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "b").accepted)
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "c").accepted)

        assertTrue(o.setPrimary("b"))
        val state = o.state.value
        assertEquals("b", state.primaryMonitorId)
        assertEquals("b", state.focusedMonitorId)
        assertEquals(1, state.monitors.count { it.primary })
        assertTrue(state.monitors.first { it.id == "b" }.primary)
        assertEquals(0f, state.arrangedMonitors.first { it.id == "b" }.centerYawDeg, 0.001f)
        assertTrue(state.arrangedMonitors.first { it.id == "a" }.centerYawDeg < 0f)
        assertTrue(state.arrangedMonitors.first { it.id == "c" }.centerYawDeg > 0f)
        assertEquals(
            state.arrangedMonitors.first { it.id == "a" }.rightEdgeYawDeg,
            state.arrangedMonitors.first { it.id == "b" }.leftEdgeYawDeg,
            0.001f,
        )
        assertEquals(
            state.arrangedMonitors.first { it.id == "b" }.rightEdgeYawDeg,
            state.arrangedMonitors.first { it.id == "c" }.leftEdgeYawDeg,
            0.001f,
        )
        assertFalse(o.setPrimary("missing"))
    }

    @Test
    fun setFocus_changesFocusWithoutMovingArrangementOrPrimary() {
        val o = orchestrator()
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "a").accepted)
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "b").accepted)
        val before = o.arrangedMonitors
        val primaryBefore = o.state.value.primaryMonitorId

        assertTrue(o.setFocus("a"))
        assertEquals("a", o.state.value.focusedMonitorId)
        assertEquals("a", o.focusedMonitor?.id)
        assertEquals(before, o.arrangedMonitors)
        assertEquals(primaryBefore, o.state.value.primaryMonitorId)
        assertFalse(o.setFocus("ghost"))
    }

    @Test
    fun cycleFocus_walksSpatialOrderAndWrapsBothDirections() {
        val o = orchestrator()
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "a").accepted)
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "b").accepted)
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "c").accepted)
        // Latest spawn is focused.
        assertEquals("c", o.state.value.focusedMonitorId)

        assertEquals("a", o.cycleFocus(1)) // wrap forward
        assertEquals("b", o.cycleFocus(1))
        assertEquals("c", o.cycleFocus(1))
        assertEquals("b", o.cycleFocus(-1))
        assertEquals("a", o.cycleFocus(-1))
        assertEquals("c", o.cycleFocus(-1)) // wrap backward from a
        assertEquals("a", o.cycleFocus(1)) // wrap forward from c
        assertEquals("a", o.cycleFocus(0))
        assertEquals("a", o.state.value.focusedMonitorId)
    }

    @Test
    fun removeMonitor_promotesNewPrimaryAndFocusWhenNeeded() {
        val o = orchestrator()
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "a").accepted)
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "b").accepted)
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "c").accepted)
        // Focus is on c.
        assertTrue(o.removeMonitor("a"))
        var state = o.state.value
        assertEquals(listOf("b", "c"), state.monitors.map { it.id })
        assertEquals("c", state.primaryMonitorId)
        assertEquals("c", state.focusedMonitorId)
        assertEquals(1, state.monitors.count { it.primary })
        assertEquals(0f, state.arrangedMonitors.first { it.id == "c" }.centerYawDeg, 0.001f)
        assertEquals(state.arrangedMonitors[0].rightEdgeYawDeg, state.arrangedMonitors[1].leftEdgeYawDeg, 0.001f)

        assertTrue(o.removeMonitor("c"))
        state = o.state.value
        assertEquals(listOf("b"), state.monitors.map { it.id })
        assertEquals("b", state.primaryMonitorId)
        assertEquals("b", state.focusedMonitorId)

        assertTrue(o.removeMonitor("b"))
        state = o.state.value
        assertTrue(state.monitors.isEmpty())
        assertTrue(state.arrangedMonitors.isEmpty())
        assertNull(state.focusedMonitorId)
        assertNull(state.primaryMonitorId)
        assertNull(state.focusedMonitor)
        assertTrue(state.validation.valid)
        assertFalse(o.removeMonitor("b"))
    }

    @Test
    fun removeFocusedNonPrimary_preservesPrimaryAndRefocuses() {
        val o = orchestrator()
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "a").accepted)
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "b").accepted)
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "c").accepted)
        assertTrue(o.removeMonitor("c"))
        assertEquals("a", o.state.value.primaryMonitorId)
        // Focus falls back to the surviving primary.
        assertEquals("a", o.state.value.focusedMonitorId)
    }

    // ── Count, refresh & bandwidth validation ──────────────────────────────

    @Test
    fun addMonitor_rejectsSixthMonitorWithTooManyViolation() {
        val o = orchestrator()
        repeat(5) { i ->
            assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "m$i", refreshHz = 72).accepted)
        }
        val rejected = o.add(MonitorResolutionPreset.FHD_1080P, "m5", refreshHz = 72)
        assertFalse(rejected.accepted)
        assertTrue(rejected.violations.contains(MonitorViolation.TOO_MANY_MONITORS))
        assertEquals(5, o.monitors.size)
        assertTrue(o.state.value.validation.valid)
        assertFalse(o.monitors.any { it.id == "m5" })
    }

    @Test
    fun addMonitor_rejectsUnsupportedRefreshRates() {
        val o = orchestrator()
        val rejected60 = o.add(MonitorResolutionPreset.FHD_1080P, "m60", refreshHz = 60)
        assertFalse(rejected60.accepted)
        assertTrue(rejected60.violations.contains(MonitorViolation.UNSUPPORTED_REFRESH_RATE))
        assertTrue(o.monitors.isEmpty())

        val rejected144 = o.add(MonitorResolutionPreset.FHD_1080P, "m144", refreshHz = 144)
        assertFalse(rejected144.accepted)
        assertTrue(rejected144.violations.contains(MonitorViolation.UNSUPPORTED_REFRESH_RATE))

        for (hz in listOf(72, 90, 120)) {
            val accepted = o.add(MonitorResolutionPreset.FHD_1080P, "hz$hz", refreshHz = hz)
            assertTrue("hz=$hz rejected: ${accepted.violations}", accepted.accepted)
        }
        assertEquals(3, o.monitors.size)
    }

    @Test
    fun bandwidthReport_countsWarpOverheadAndMatchesBudget() {
        val o = orchestrator()
        val specs = listOf(
            o.createMonitor(MonitorResolutionPreset.FHD_1080P, "a", refreshHz = 90),
            o.createMonitor(MonitorResolutionPreset.FHD_1080P, "b", refreshHz = 90),
        )
        val report = o.bandwidthReport(specs)
        val expectedPixels = 2L * 1920L * 1080L
        val expectedPerSecond = Math.round(expectedPixels * 90.0 * 1.15)
        assertEquals(expectedPixels, report.totalPixels)
        assertEquals(expectedPerSecond, report.totalPixelsPerSecond)
        assertEquals(VirtualMonitorOrchestrator.SNAPDRAGON_REALITY_ELITE_PIXEL_BUDGET, report.budgetPixelsPerSecond)
        assertEquals(expectedPerSecond.toFloat() / report.budgetPixelsPerSecond, report.utilization, 0.0001f)
        assertTrue(report.withinBudget)
        assertEquals(report.budgetPixelsPerSecond - report.totalPixelsPerSecond, report.remainingPixelsPerSecond)
    }

    @Test
    fun bandwidth_allowsFiveQhdAt90HzButRejectsSecondFourKAt120Hz() {
        val o = orchestrator()
        repeat(5) { i ->
            val result = o.add(MonitorResolutionPreset.QHD_1440P, "q$i", refreshHz = 90)
            assertTrue("q$i rejected: ${result.violations}", result.accepted)
        }
        val state = o.state.value
        assertTrue(state.validation.valid)
        assertTrue(state.validation.bandwidth.withinBudget)
        assertEquals(
            5L * 2560L * 1440L,
            state.validation.bandwidth.totalPixels,
        )
        // 5 × 2560 × 1440 × 90 × 1.15 ≈ 1.907 Gpx/s, just under 2.0 Gpx/s.
        assertEquals(1_907_712_000L, state.validation.bandwidth.totalPixelsPerSecond)
        assertTrue(state.validation.bandwidth.utilization > 0.95f)
        assertTrue(state.validation.bandwidth.utilization < 1f)

        val second = orchestrator()
        val first4k = second.add(MonitorResolutionPreset.UHD_4K, "4k-a", refreshHz = 120)
        assertTrue(first4k.accepted)
        assertTrue(second.state.value.validation.bandwidth.withinBudget)
        assertEquals(1_144_627_200L, second.state.value.validation.bandwidth.totalPixelsPerSecond)

        val rejected = second.add(MonitorResolutionPreset.UHD_4K, "4k-b", refreshHz = 120)
        assertFalse(rejected.accepted)
        assertTrue(rejected.violations.contains(MonitorViolation.BANDWIDTH_BUDGET_EXCEEDED))
        assertEquals(1, second.monitors.size)
        assertEquals("4k-a", second.monitors.single().id)
        assertTrue(second.state.value.validation.valid)
    }

    @Test
    fun bandwidth_fiveFhdAt120HzFitsWithinBudget() {
        val o = orchestrator()
        repeat(5) { i ->
            val result = o.add(MonitorResolutionPreset.FHD_1080P, "f$i", refreshHz = 120)
            assertTrue("f$i rejected: ${result.violations}", result.accepted)
        }
        val report = o.state.value.validation.bandwidth
        assertEquals(5L * 1920L * 1080L, report.totalPixels)
        assertEquals(1_430_784_000L, report.totalPixelsPerSecond)
        assertTrue(report.withinBudget)
    }

    @Test
    fun bandwidthValidationRejectsOversizedConfigurationDirectly() {
        val o = orchestrator()
        val specs = listOf(
            o.createMonitor(MonitorResolutionPreset.UHD_4K, "a", refreshHz = 120),
            o.createMonitor(MonitorResolutionPreset.UHD_4K, "b", refreshHz = 120),
        )
        val validation = o.validate(specs)
        assertFalse(validation.valid)
        assertTrue(validation.violations.contains(MonitorViolation.BANDWIDTH_BUDGET_EXCEEDED))
        assertFalse(validation.bandwidth.withinBudget)
        assertTrue(validation.bandwidth.utilization > 1f)
    }

    @Test
    fun validate_flagsInvalidSpecFields() {
        val o = orchestrator()
        val base = o.createMonitor(MonitorResolutionPreset.FHD_1080P, "ok")

        fun violationsFor(spec: VirtualMonitorSpec): List<MonitorViolation> =
            o.validate(listOf(spec)).violations

        assertTrue(violationsFor(base).isEmpty())
        assertTrue(violationsFor(base.copy(id = "")).contains(MonitorViolation.INVALID_MONITOR_ID))
        assertTrue(
            violationsFor(base.copy(widthPx = 320, heightPx = 240))
                .contains(MonitorViolation.INVALID_RESOLUTION),
        )
        assertTrue(
            violationsFor(base.copy(densityDpi = 100))
                .contains(MonitorViolation.INVALID_DENSITY_DPI),
        )
        assertTrue(
            violationsFor(base.copy(densityDpi = 700))
                .contains(MonitorViolation.INVALID_DENSITY_DPI),
        )
        assertTrue(
            violationsFor(base.copy(distanceMeters = 0.4f))
                .contains(MonitorViolation.INVALID_DISTANCE),
        )
        assertTrue(
            violationsFor(base.copy(physicalWidthMeters = 5f))
                .contains(MonitorViolation.INVALID_PHYSICAL_WIDTH),
        )
        assertTrue(
            violationsFor(base.copy(curveDeg = 75f))
                .contains(MonitorViolation.INVALID_CURVATURE),
        )
        assertTrue(
            violationsFor(base.copy(refreshHz = 60))
                .contains(MonitorViolation.UNSUPPORTED_REFRESH_RATE),
        )
        assertTrue(
            violationsFor(base.copy(widthPx = 0)).contains(MonitorViolation.INVALID_RESOLUTION),
        )
    }

    @Test
    fun addMonitor_rejectsDuplicateIdAndInvalidSpecWithoutMutatingState() {
        val o = orchestrator()
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "main").accepted)
        val duplicate = o.add(MonitorResolutionPreset.QHD_1440P, "main")
        assertFalse(duplicate.accepted)
        assertTrue(duplicate.violations.contains(MonitorViolation.DUPLICATE_MONITOR_ID))
        assertEquals(1, o.monitors.size)
        assertEquals(1920, o.monitors.single().widthPx)

        val invalid = o.createMonitor(MonitorResolutionPreset.FHD_1080P, "bad").copy(
            distanceMeters = 0.25f,
            curveDeg = 90f,
        )
        val result = o.addMonitor(invalid)
        assertFalse(result.accepted)
        assertTrue(result.violations.contains(MonitorViolation.INVALID_DISTANCE))
        assertTrue(result.violations.contains(MonitorViolation.INVALID_CURVATURE))
        assertEquals(1, o.monitors.size)
        assertFalse(o.monitors.any { it.id == "bad" })
        assertTrue(o.state.value.validation.valid)
    }

    @Test
    fun validate_rejectsSixValidSpecs() {
        val o = orchestrator()
        val specs = (0 until 6).map {
            o.createMonitor(MonitorResolutionPreset.FHD_1080P, "m$it", refreshHz = 72)
        }
        val validation = o.validate(specs)
        assertFalse(validation.valid)
        assertTrue(validation.violations.contains(MonitorViolation.TOO_MANY_MONITORS))
        // Bandwidth alone is well within budget, so only the count fails.
        assertTrue(validation.bandwidth.withinBudget)
    }

    // ── Convenience & lifecycle ────────────────────────────────────────────

    @Test
    fun addMonitor_withoutId_autoGeneratesUniqueIdsAndFocusesNewest() {
        val o = orchestrator()
        val first = o.addMonitor(MonitorResolutionPreset.FHD_1080P)
        val second = o.addMonitor(MonitorResolutionPreset.QHD_1440P)
        assertTrue(first.accepted)
        assertTrue(second.accepted)
        assertEquals("monitor-1", first.monitor?.id)
        assertEquals("monitor-2", second.monitor?.id)
        assertEquals(listOf("monitor-1", "monitor-2"), o.monitors.map { it.id })
        assertEquals("monitor-1", o.state.value.primaryMonitorId)
        assertEquals("monitor-2", o.state.value.focusedMonitorId)
        assertEquals("monitor-2", o.focusedMonitor?.id)
    }

    @Test
    fun addMonitor_withPrimaryFlagTransfersPrimaryAndRecenters() {
        val o = orchestrator()
        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "a").accepted)
        assertTrue(o.add(MonitorResolutionPreset.QHD_1440P, "b", primary = true).accepted)
        val state = o.state.value
        assertEquals("b", state.primaryMonitorId)
        assertEquals(1, state.monitors.count { it.primary })
        assertTrue(state.monitors.first { it.id == "b" }.primary)
        assertFalse(state.monitors.first { it.id == "a" }.primary)
        assertEquals(0f, state.arrangedMonitors.first { it.id == "b" }.centerYawDeg, 0.001f)
        assertTrue(state.arrangedMonitors.first { it.id == "a" }.centerYawDeg < 0f)
    }

    @Test
    fun initialState_isEmptyAndValid_clearResetsEverything() {
        val o = orchestrator()
        val initial = o.state.value
        assertTrue(initial.monitors.isEmpty())
        assertTrue(initial.arrangedMonitors.isEmpty())
        assertNull(initial.focusedMonitorId)
        assertNull(initial.primaryMonitorId)
        assertTrue(initial.validation.valid)
        assertEquals(0L, initial.validation.bandwidth.totalPixelsPerSecond)
        assertEquals(0f, initial.totalAngularArcDeg, 0.001f)
        assertNull(o.cycleFocus())

        assertTrue(o.add(MonitorResolutionPreset.FHD_1080P, "a").accepted)
        o.clear()
        val cleared = o.state.value
        assertTrue(cleared.monitors.isEmpty())
        assertTrue(cleared.arrangedMonitors.isEmpty())
        assertTrue(cleared.validation.valid)
        assertNull(cleared.focusedMonitorId)
    }

    @Test
    fun customOrchestratorBudgetAndMaxMonitorsAreHonored() {
        val tight = VirtualMonitorOrchestrator(
            maxMonitors = 2,
            pixelBudgetPerSecond = 500_000_000L,
        )
        assertTrue(tight.add(MonitorResolutionPreset.FHD_1080P, "a", refreshHz = 72).accepted)
        // 1920×1080×72×1.15 ≈ 171.7 Mpx/s, second is ~343.4 Mpx/s total (fits).
        assertTrue(tight.add(MonitorResolutionPreset.FHD_1080P, "b", refreshHz = 72).accepted)
        val third = tight.add(MonitorResolutionPreset.FHD_1080P, "c", refreshHz = 72)
        assertFalse(third.accepted)
        assertTrue(third.violations.contains(MonitorViolation.TOO_MANY_MONITORS))
        // Third QHD at 90 Hz would exceed both limits; count violation is reported.
        assertTrue(tight.validate(listOf(
            tight.createMonitor(MonitorResolutionPreset.FHD_1080P, "x"),
            tight.createMonitor(MonitorResolutionPreset.UHD_4K, "y", refreshHz = 120),
        )).violations.contains(MonitorViolation.BANDWIDTH_BUDGET_EXCEEDED))
    }
}
