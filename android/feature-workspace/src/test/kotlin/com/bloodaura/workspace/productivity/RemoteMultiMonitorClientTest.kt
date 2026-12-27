package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RemoteMultiMonitorClientTest {

    private fun panel(
        id: String,
        index: Int,
        widthPx: Int = 1920,
        heightPx: Int = 1080,
        refreshHz: Int = 120,
        azimuthDeg: Float = 0f,
        elevationDeg: Float = 0f,
        orientation: MonitorOrientation = MonitorOrientation.LANDSCAPE,
        physicalWidthMeters: Float = 0.8f,
        curvatureDeg: Float = 16f,
    ): RemoteMonitorPanel = RemoteMonitorPanel(
        id = id,
        index = index,
        widthPx = widthPx,
        heightPx = heightPx,
        refreshHz = refreshHz,
        dpiScale = 1f,
        physicalWidthMeters = physicalWidthMeters,
        azimuthDeg = azimuthDeg,
        elevationDeg = elevationDeg,
        distanceMeters = 2f,
        curvatureDeg = curvatureDeg,
        orientation = orientation,
        label = "Panel $id",
    )

    private fun clientWith(preset: RemoteDeskPreset): RemoteMultiMonitorClient {
        val client = RemoteMultiMonitorClient()
        assertTrue(client.spawnPreset(preset).accepted)
        return client
    }

    // ── Protocol / host enums & presets ─────────────────────────────────────

    @Test
    fun protocolEnum_coversAllRequiredTransports() {
        assertEquals(
            listOf("SUNSHINE_MULTI_STREAM", "RDP_MULTIMON", "VNC_RFB", "WEBRTC_DESK"),
            RemoteProtocol.entries.map { it.name },
        )
        assertEquals(47989, RemoteProtocol.SUNSHINE_MULTI_STREAM.defaultPort)
        assertEquals(3389, RemoteProtocol.RDP_MULTIMON.defaultPort)
        assertEquals(5900, RemoteProtocol.VNC_RFB.defaultPort)
        assertEquals(443, RemoteProtocol.WEBRTC_DESK.defaultPort)
        assertEquals(120, RemoteProtocol.SUNSHINE_MULTI_STREAM.maxRefreshHz)
        assertEquals(120, RemoteProtocol.WEBRTC_DESK.maxRefreshHz)
        assertEquals(90, RemoteProtocol.RDP_MULTIMON.maxRefreshHz)
        assertEquals(90, RemoteProtocol.VNC_RFB.maxRefreshHz)
        assertTrue(RemoteProtocol.SUNSHINE_MULTI_STREAM.supportsAv1)
        assertTrue(RemoteProtocol.WEBRTC_DESK.supportsAv1)
        assertFalse(RemoteProtocol.RDP_MULTIMON.supportsAv1)
        assertFalse(RemoteProtocol.VNC_RFB.supportsAv1)
        RemoteProtocol.entries.forEach {
            assertTrue(it.displayName.isNotBlank())
            assertTrue(it.wireScheme.isNotBlank())
        }
    }

    @Test
    fun hostOsKind_coversMacLinuxWindows() {
        assertEquals(listOf("MACOS", "LINUX", "WINDOWS"), HostOsKind.entries.map { it.name })
        assertEquals("macOS", HostOsKind.MACOS.displayName)
        assertEquals("Linux", HostOsKind.LINUX.displayName)
        assertEquals("Windows", HostOsKind.WINDOWS.displayName)
        HostOsKind.entries.forEach {
            assertTrue(it.virtualDisplayDriver.isNotBlank())
        }
    }

    @Test
    fun presetCatalog_hasFourCuratedDesksWithExpectedCounts() {
        assertEquals(
            listOf(
                "DUAL_4K_STUDIO",
                "TRIPLE_DEV_PANORAMA",
                "QUAD_TRADER_WALL",
                "PENTA_COMMAND_BRIDGE",
            ),
            RemoteDeskPreset.entries.map { it.name },
        )
        assertEquals(2, RemoteDeskPreset.DUAL_4K_STUDIO.monitorCount)
        assertEquals(3, RemoteDeskPreset.TRIPLE_DEV_PANORAMA.monitorCount)
        assertEquals(4, RemoteDeskPreset.QUAD_TRADER_WALL.monitorCount)
        assertEquals(5, RemoteDeskPreset.PENTA_COMMAND_BRIDGE.monitorCount)
        RemoteDeskPreset.entries.forEach { preset ->
            assertTrue(preset.displayName.isNotBlank())
            assertTrue(preset.description.isNotBlank())
            assertEquals(preset.monitorCount, preset.createPanels().size)
            assertTrue(preset.primaryIndex in 1..preset.monitorCount)
        }
    }

    @Test
    fun dualPreset_spawnsTwoCurvedQhdLandscapePanels() {
        val panels = RemoteDeskPreset.DUAL_4K_STUDIO.createPanels()
        assertEquals(2, panels.size)
        panels.forEach { panel ->
            assertEquals(2560, panel.widthPx)
            assertEquals(1440, panel.heightPx)
            assertEquals(MonitorOrientation.LANDSCAPE, panel.orientation)
            assertFalse(panel.isPortrait)
            assertTrue(panel.curvatureDeg > 0f)
            assertEquals(120, panel.refreshHz)
            assertTrue(panel.azimuthDeg.isFinite())
        }
        assertEquals(-panels[0].azimuthDeg, panels[1].azimuthDeg, 0.01f)
        assertEquals(panels[0].azimuthDeg + panels[0].angularWidthDeg / 2f, 0f, 0.1f)
        assertEquals(panels[1].azimuthDeg - panels[1].angularWidthDeg / 2f, 0f, 0.1f)
    }

    @Test
    fun triplePreset_hasUltrawideCenterPortraitDocsAndTerminal() {
        val panels = RemoteDeskPreset.TRIPLE_DEV_PANORAMA.createPanels()
        assertEquals(3, panels.size)
        val left = panels[0]
        val center = panels[1]
        val right = panels[2]
        assertEquals(MonitorOrientation.PORTRAIT, left.orientation)
        assertTrue(left.isPortrait)
        assertEquals(1440, left.widthPx)
        assertEquals(2560, left.heightPx)
        assertEquals(3440, center.widthPx)
        assertEquals(1440, center.heightPx)
        assertTrue(center.aspectRatio > 2.3f)
        assertEquals(MonitorOrientation.LANDSCAPE, right.orientation)
        assertFalse(right.isPortrait)
        assertEquals(0f, center.azimuthDeg, 0.001f)
        assertTrue(left.azimuthDeg < center.azimuthDeg)
        assertTrue(right.azimuthDeg > center.azimuthDeg)
        assertEquals(left.azimuthDeg + left.angularWidthDeg / 2f, center.azimuthDeg - center.angularWidthDeg / 2f, 0.1f)
        assertEquals(center.azimuthDeg + center.angularWidthDeg / 2f, right.azimuthDeg - right.angularWidthDeg / 2f, 0.1f)
        assertEquals(2, RemoteDeskPreset.TRIPLE_DEV_PANORAMA.primaryIndex)
    }

    @Test
    fun quadPreset_formsTwoByTwoStackedCurvedWall() {
        val panels = RemoteDeskPreset.QUAD_TRADER_WALL.createPanels()
        assertEquals(4, panels.size)
        panels.forEach {
            assertEquals(2560, it.widthPx)
            assertEquals(1440, it.heightPx)
            assertTrue(it.curvatureDeg > 0f)
            assertTrue(it.isFiniteGeometry())
        }
        val top = panels.filter { it.elevationDeg > 0f }
        val bottom = panels.filter { it.elevationDeg < 0f }
        assertEquals(2, top.size)
        assertEquals(2, bottom.size)
        assertEquals(-top[0].azimuthDeg, top[1].azimuthDeg, 0.01f)
        assertEquals(-bottom[0].azimuthDeg, bottom[1].azimuthDeg, 0.01f)
        assertEquals(top[0].elevationDeg, -bottom[0].elevationDeg, 0.01f)
        assertEquals(top[0].angularHeightDeg / 2f, top[0].elevationDeg, 0.05f)
        val placements = RemoteDeskLayoutEngine.placements(panels)
        assertEquals(4, placements.size)
        assertEquals(2, placements.count { it.row == 0 })
        assertEquals(2, placements.count { it.row == 1 })
        assertEquals(2, placements.map { it.column }.distinct().size)
    }

    @Test
    fun pentaPreset_spans150DegreePanoramicCommandArc() {
        val panels = RemoteDeskPreset.PENTA_COMMAND_BRIDGE.createPanels()
        assertEquals(5, panels.size)
        val leftEdge = panels.minOf { it.azimuthDeg - it.angularWidthDeg / 2f }
        val rightEdge = panels.maxOf { it.azimuthDeg + it.angularWidthDeg / 2f }
        assertEquals(150f, rightEdge - leftEdge, 0.2f)
        assertEquals(0f, panels[2].azimuthDeg, 0.001f)
        assertEquals(3440, panels[2].widthPx)
        assertEquals(120, panels[2].refreshHz)
        assertEquals(90, panels[0].refreshHz)
        assertEquals(90, panels[4].refreshHz)
        assertEquals(3, RemoteDeskPreset.PENTA_COMMAND_BRIDGE.primaryIndex)
        assertTrue(panels[0].curvatureDeg > 0f)
        assertTrue(panels[4].curvatureDeg > 0f)
        for (i in 0 until panels.size - 1) {
            val a = panels[i]
            val b = panels[i + 1]
            assertEquals(a.azimuthDeg + a.angularWidthDeg / 2f, b.azimuthDeg - b.angularWidthDeg / 2f, 0.15f)
        }
    }

    @Test
    fun presetPanels_allPassValidationAndHaveUniqueIndices() {
        RemoteDeskPreset.entries.forEach { preset ->
            val panels = preset.createPanels()
            val validation = RemoteMultiMonitorClient.validatePanels(panels)
            assertTrue("${preset.name}: ${validation.violations}", validation.valid)
            assertEquals(panels.size, validation.monitorCount)
            assertEquals(panels.size, panels.map { it.index }.distinct().size)
            assertEquals(panels.size, panels.map { it.id }.distinct().size)
            panels.forEach { assertTrue(it.title.isNotBlank()) }
        }
    }

    // ── Spawning 1–5 monitors & lifecycle ───────────────────────────────────

    @Test
    fun spawnPanels_supportsOneThroughFiveSimultaneousDisplays() {
        for (count in 1..5) {
            val client = RemoteMultiMonitorClient()
            val panels = (1..count).map { i ->
                panel(
                    id = "m$i",
                    index = i,
                    azimuthDeg = (i - 1) * 24f - (count - 1) * 12f,
                    widthPx = 1920,
                    heightPx = 1080,
                )
            }
            val result = client.spawnPanels(panels)
            assertTrue("count=$count rejected: ${result.validation.violations}", result.accepted)
            assertEquals(count, client.state.value.panels.size)
            assertEquals(count, client.state.value.placements.size)
            assertEquals(count, client.state.value.spawnPlan?.virtualDisplays?.size)
            assertEquals(count, client.state.value.allocations.size)
            assertTrue(client.state.value.validation.valid)
            assertEquals(
                client.state.value.totalBitrateKbps,
                client.state.value.totalAllocatedBitrateKbps,
            )
        }
    }

    @Test
    fun spawnPanels_rejectsZeroMonitors() {
        val client = RemoteMultiMonitorClient()
        val result = client.spawnPanels(emptyList())
        assertFalse(result.accepted)
        assertTrue(result.validation.violations.contains(RemoteDeskViolation.NO_MONITORS))
        assertNull(result.plan)
        assertFalse(client.state.value.isSpawned)
        assertEquals(0, client.state.value.monitorCount)
    }

    @Test
    fun spawnPanels_rejectsSixOrMoreMonitors() {
        val client = RemoteMultiMonitorClient()
        val six = (1..6).map { i -> panel(id = "m$i", index = i, azimuthDeg = i * 20f) }
        val result = client.spawnPanels(six)
        assertFalse(result.accepted)
        assertTrue(result.validation.violations.contains(RemoteDeskViolation.TOO_MANY_MONITORS))
        assertFalse(client.state.value.isSpawned)
        assertEquals(0, client.current.panels.size)
    }

    @Test
    fun spawnPanels_rejectsDuplicateIdsAndIndices() {
        val duplicateId = RemoteMultiMonitorClient().spawnPanels(
            listOf(panel("same", 1), panel("same", 2, azimuthDeg = 25f)),
        )
        assertFalse(duplicateId.accepted)
        assertTrue(duplicateId.validation.violations.contains(RemoteDeskViolation.DUPLICATE_MONITOR_ID))

        val duplicateIndex = RemoteMultiMonitorClient().spawnPanels(
            listOf(panel("a", 1), panel("b", 1, azimuthDeg = 25f)),
        )
        assertFalse(duplicateIndex.accepted)
        assertTrue(duplicateIndex.validation.violations.contains(RemoteDeskViolation.DUPLICATE_MONITOR_INDEX))

        val blankId = RemoteMultiMonitorClient().spawnPanels(listOf(panel("  ", 1)))
        assertFalse(blankId.accepted)
        assertTrue(blankId.validation.violations.contains(RemoteDeskViolation.INVALID_MONITOR_ID))
    }

    @Test
    fun spawnPanels_rejectsInvalidGeometryAndResolution() {
        val base = panel("ok", 1)
        val cases = listOf(
            base.copy(widthPx = 100) to RemoteDeskViolation.INVALID_RESOLUTION,
            base.copy(heightPx = 10_000) to RemoteDeskViolation.INVALID_RESOLUTION,
            base.copy(refreshHz = 144) to RemoteDeskViolation.INVALID_REFRESH_RATE,
            base.copy(refreshHz = 15) to RemoteDeskViolation.INVALID_REFRESH_RATE,
            base.copy(dpiScale = 0.1f) to RemoteDeskViolation.INVALID_DPI_SCALE,
            base.copy(dpiScale = Float.NaN) to RemoteDeskViolation.INVALID_DPI_SCALE,
            base.copy(physicalWidthMeters = 0.1f) to RemoteDeskViolation.INVALID_PHYSICAL_WIDTH,
            base.copy(physicalWidthMeters = 9f) to RemoteDeskViolation.INVALID_PHYSICAL_WIDTH,
            base.copy(distanceMeters = 0.4f) to RemoteDeskViolation.INVALID_DISTANCE,
            base.copy(distanceMeters = 8f) to RemoteDeskViolation.INVALID_DISTANCE,
            base.copy(curvatureDeg = -1f) to RemoteDeskViolation.INVALID_CURVATURE,
            base.copy(curvatureDeg = 80f) to RemoteDeskViolation.INVALID_CURVATURE,
            base.copy(azimuthDeg = 400f) to RemoteDeskViolation.INVALID_AZIMUTH,
            base.copy(elevationDeg = -120f) to RemoteDeskViolation.INVALID_ELEVATION,
            base.copy(index = -1) to RemoteDeskViolation.INVALID_MONITOR_INDEX,
        )
        cases.forEach { (badPanel, expectedViolation) ->
            val validation = RemoteMultiMonitorClient.validatePanels(listOf(badPanel))
            assertFalse("Expected invalid for $expectedViolation", validation.valid)
            assertTrue(
                "Expected $expectedViolation in ${validation.violations}",
                validation.violations.contains(expectedViolation),
            )
        }
        val ok = RemoteMultiMonitorClient.validatePanels(listOf(base.copy(index = 0)))
        assertTrue(ok.valid)
    }

    @Test
    fun spawnPreset_populatesStateCursorGazeAllocationsAndPlan() {
        val client = RemoteMultiMonitorClient()
        val result = client.spawnPreset(RemoteDeskPreset.PENTA_COMMAND_BRIDGE)
        assertTrue(result.accepted)
        assertEquals(RemoteDeskPreset.PENTA_COMMAND_BRIDGE, result.preset)
        assertEquals(5, result.panels.size)
        assertNotNull(result.plan)
        val state = client.state.value
        assertTrue(state.isSpawned)
        assertEquals(5, state.monitorCount)
        assertEquals("penta-3", state.gazedMonitorId)
        assertEquals("penta-3", state.gazedMonitor?.id)
        assertEquals(0.5f, state.cursor?.xNormalized ?: 0f, 0.0001f)
        assertEquals(0.5f, state.cursor?.yNormalized ?: 0f, 0.0001f)
        assertEquals("penta-3", state.cursor?.monitorId)
        assertEquals(5, state.allocations.size)
        assertNotNull(state.gazedAllocation)
        assertEquals(5, state.spawnPlan?.virtualDisplays?.size)
        assertEquals(1, state.generation)
        assertNull(state.lastError)
    }

    @Test
    fun spawnPreset_focusesEachPresetsPrimaryMonitor() {
        val expectedPrimary = mapOf(
            RemoteDeskPreset.DUAL_4K_STUDIO to 1,
            RemoteDeskPreset.TRIPLE_DEV_PANORAMA to 2,
            RemoteDeskPreset.QUAD_TRADER_WALL to 1,
            RemoteDeskPreset.PENTA_COMMAND_BRIDGE to 3,
        )
        expectedPrimary.forEach { (preset, primaryIndex) ->
            val client = clientWith(preset)
            val primary = client.state.value.panelByIndex(primaryIndex)
            assertNotNull(primary)
            assertEquals(primary?.id, client.state.value.gazedMonitorId)
            assertEquals(primary?.widthPx?.div(2f), client.state.value.cursor?.xPx)
            assertEquals(primary?.heightPx?.div(2f), client.state.value.cursor?.yPx)
        }
    }

    @Test
    fun addPanel_respectsFiveMonitorCapAndRemoveWorks() {
        val client = clientWith(RemoteDeskPreset.QUAD_TRADER_WALL)
        val fifth = panel("extra-5", 5, azimuthDeg = 60f)
        val added = client.addPanel(fifth)
        assertTrue(added.accepted)
        assertEquals(5, client.state.value.monitorCount)
        assertNull(client.state.value.preset)
        assertTrue(client.state.value.panels.any { it.id == "extra-5" })

        val sixth = client.addPanel(panel("extra-6", 6, azimuthDeg = 85f))
        assertFalse(sixth.accepted)
        assertTrue(sixth.validation.violations.contains(RemoteDeskViolation.TOO_MANY_MONITORS))
        assertEquals(5, client.state.value.monitorCount)

        assertTrue(client.removePanel("extra-5"))
        assertEquals(4, client.state.value.monitorCount)
        assertFalse(client.state.value.panels.any { it.id == "extra-5" })
        assertFalse(client.removePanel("missing"))
        assertTrue(client.state.value.lastError?.contains("missing") == true)
    }

    @Test
    fun addPanel_toEmptyClientSpawnsDeskAndFocusesFirstPanel() {
        val client = RemoteMultiMonitorClient()
        val added = client.addPanel(panel("solo", 1))
        assertTrue(added.accepted)
        assertEquals(1, client.state.value.monitorCount)
        assertEquals("solo", client.state.value.gazedMonitorId)
        assertNotNull(client.state.value.cursor)
        assertNotNull(client.state.value.spawnPlan)
        assertEquals(240_000, client.state.value.allocations.single().bitrateKbps)
    }

    @Test
    fun removePanel_refocusesGazeAndCursorWhenRemovedMonitorWasFocused() {
        val client = clientWith(RemoteDeskPreset.TRIPLE_DEV_PANORAMA)
        client.moveCursorTo("triple-3", 0.2f, 0.2f)
        assertTrue(client.removePanel("triple-2"))
        val state = client.state.value
        assertEquals(listOf("triple-1", "triple-3"), state.panels.map { it.id })
        assertEquals("triple-1", state.gazedMonitorId)
        assertEquals("triple-3", state.cursor?.monitorId)
        assertTrue(state.validation.valid)
        assertNotNull(state.spawnPlan)

        assertTrue(client.removePanel("triple-3"))
        assertEquals("triple-1", client.state.value.gazedMonitorId)
        assertEquals("triple-1", client.state.value.cursor?.monitorId)
    }

    @Test
    fun removePanel_lastPanelClearsDeskIntoIdleState() {
        val client = clientWith(RemoteDeskPreset.DUAL_4K_STUDIO)
        assertTrue(client.removePanel("dual-1"))
        assertTrue(client.removePanel("dual-2"))
        val state = client.state.value
        assertFalse(state.isSpawned)
        assertTrue(state.panels.isEmpty())
        assertTrue(state.allocations.isEmpty())
        assertNull(state.cursor)
        assertNull(state.gazedMonitorId)
        assertNull(state.spawnPlan)
        assertTrue(state.validation.valid)
        assertTrue(state.lastError == null)
    }

    @Test
    fun clearDesk_preservesHostConfigAndResetsDeskFields() {
        val client = RemoteMultiMonitorClient(
            RemoteHostConfig(
                hostName = "studio",
                address = "desk.local",
                os = HostOsKind.WINDOWS,
                protocol = RemoteProtocol.RDP_MULTIMON,
                totalBitrateKbps = 300_000,
                gazeJumpEnabled = false,
            ),
        )
        assertTrue(client.spawnPreset(RemoteDeskPreset.QUAD_TRADER_WALL).accepted)
        client.gazeJump()
        client.clearDesk()
        val state = client.state.value
        assertFalse(state.isSpawned)
        assertNull(state.preset)
        assertNull(state.cursor)
        assertNull(state.lastTeleport)
        assertEquals(0, state.gazeJumpCount)
        assertEquals(HostOsKind.WINDOWS, state.hostOs)
        assertEquals(RemoteProtocol.RDP_MULTIMON, state.protocol)
        assertEquals(300_000, state.totalBitrateKbps)
        assertFalse(state.gazeJumpEnabled)
        assertEquals(0, state.placements.size)
        assertEquals(0, state.allocations.size)
    }

    @Test
    fun spawnRejection_preservesPreviousDeskAndRecordsError() {
        val client = clientWith(RemoteDeskPreset.DUAL_4K_STUDIO)
        val before = client.state.value
        val result = client.spawnPanels(listOf(panel("bad", 1, widthPx = 10)))
        assertFalse(result.accepted)
        val after = client.state.value
        assertEquals(before.panels, after.panels)
        assertEquals(before.gazedMonitorId, after.gazedMonitorId)
        assertEquals(before.cursor, after.cursor)
        assertEquals(before.generation, after.generation)
        assertNotNull(after.lastError)
        assertTrue(after.lastError?.contains("INVALID_RESOLUTION") == true)
        assertEquals(before.panels, client.current.panels)
    }

    @Test
    fun configureHost_updatesProtocolOsBitrateAndRecomputesPlan() {
        val client = clientWith(RemoteDeskPreset.PENTA_COMMAND_BRIDGE)
        val initialPlan = client.state.value.spawnPlan
        assertNotNull(initialPlan)

        client.setProtocol(RemoteProtocol.RDP_MULTIMON)
        var state = client.state.value
        assertEquals(RemoteProtocol.RDP_MULTIMON, state.protocol)
        assertEquals(RemoteVideoCodec.HEVC, state.gazedAllocation?.codec)
        assertEquals(90, state.gazedAllocation?.refreshHz)
        assertTrue(state.spawnPlan?.protocolCommands?.first()?.startsWith("xfreerdp") == true)
        assertTrue(state.placements == client.current.placements)

        client.setHostOs(HostOsKind.WINDOWS)
        state = client.state.value
        assertEquals(HostOsKind.WINDOWS, state.hostOs)
        assertTrue(state.spawnPlan?.virtualDisplays?.all { it.hostCommand.startsWith("iddcx-virtual-display") } == true)
        assertTrue(state.spawnPlan?.virtualDisplays?.all { it.hostCommand.contains("--dpi 125%") || it.hostCommand.contains("--dpi 100%") } == true)

        client.setTotalBitrateKbps(500_000)
        state = client.state.value
        assertEquals(500_000, state.totalBitrateKbps)
        assertEquals(500_000, state.totalAllocatedBitrateKbps)
        assertEquals(300_000, state.gazedAllocation?.bitrateKbps)
        assertEquals(50_000, state.allocationFor("penta-1")?.bitrateKbps)
        assertEquals(500_000, state.spawnPlan?.totalBitrateKbps)
    }

    @Test
    fun setGazeJumpEnabled_togglesHostConfigFlag() {
        val client = clientWith(RemoteDeskPreset.DUAL_4K_STUDIO)
        assertTrue(client.state.value.gazeJumpEnabled)
        client.setGazeJumpEnabled(false)
        assertFalse(client.state.value.gazeJumpEnabled)
        assertFalse(client.current.hostConfig.gazeJumpEnabled)
        client.setGazeJumpEnabled(true)
        assertTrue(client.state.value.gazeJumpEnabled)
    }

    // ── Layout engine & cursor teleport ─────────────────────────────────────

    @Test
    fun layoutEngine_buildsContinuousRectanglesForMixedRowDesk() {
        val panels = RemoteDeskPreset.TRIPLE_DEV_PANORAMA.createPanels()
        val placements = RemoteDeskLayoutEngine.placements(panels)
        assertEquals(3, placements.size)
        assertEquals(1, placements.map { it.row }.distinct().size)
        assertEquals(listOf(0, 1, 2), placements.map { it.column })
        assertEquals(0, placements[0].originXPx)
        assertEquals(1440, placements[1].originXPx)
        assertEquals(1440 + 3440, placements[2].originXPx)
        assertEquals(1440 + 3440 + 1920, placements.maxOf { it.rightPx })
        assertEquals(2560, placements.maxOf { it.bottomPx })
        assertEquals(0, placements[0].originYPx)
        assertEquals(560, placements[1].originYPx)
        assertEquals(740, placements[2].originYPx)
        assertEquals(placements[0].rightPx, placements[1].originXPx)
        assertEquals(placements[1].rightPx, placements[2].originXPx)
    }

    @Test
    fun layoutEngine_quadPlacementsFormTwoStackedRows() {
        val panels = RemoteDeskPreset.QUAD_TRADER_WALL.createPanels()
        val placements = RemoteDeskLayoutEngine.placements(panels)
        assertEquals(5120, placements.maxOf { it.rightPx })
        assertEquals(2880, placements.maxOf { it.bottomPx })
        val byId = placements.associateBy { it.monitorId }
        assertEquals(0, byId.getValue("quad-1").originXPx)
        assertEquals(0, byId.getValue("quad-1").originYPx)
        assertEquals(2560, byId.getValue("quad-2").originXPx)
        assertEquals(0, byId.getValue("quad-2").originYPx)
        assertEquals(0, byId.getValue("quad-3").originXPx)
        assertEquals(1440, byId.getValue("quad-3").originYPx)
        assertEquals(2560, byId.getValue("quad-4").originXPx)
        assertEquals(1440, byId.getValue("quad-4").originYPx)
        assertEquals(0, byId.getValue("quad-1").row)
        assertEquals(1, byId.getValue("quad-4").row)
    }

    @Test
    fun moveCursor_crossesRightEdgeIntoNextMonitorLeftEdgePreservingYRatio() {
        val client = clientWith(RemoteDeskPreset.DUAL_4K_STUDIO)
        val result = client.moveCursorTo("dual-1", 1.0f, 0.25f)
        assertNotNull(result)
        val teleport = result!!
        assertTrue(teleport.teleported)
        assertEquals("dual-1", teleport.fromMonitorId)
        assertEquals("dual-2", teleport.toMonitorId)
        assertEquals(TeleportAxis.HORIZONTAL, teleport.axis)
        assertEquals(0.25f, teleport.preservedRatio, 0.0001f)
        assertEquals("dual-2", teleport.cursor.monitorId)
        assertEquals(0f, teleport.cursor.xPx, 0.001f)
        assertEquals(0f, teleport.cursor.xNormalized, 0.0001f)
        assertEquals(0.25f * 1440f, teleport.cursor.yPx, 0.01f)
        assertEquals(0.25f, teleport.cursor.yNormalized, 0.0001f)
        assertEquals(listOf("dual-1", "dual-2"), teleport.visitedMonitorIds)
        assertEquals(teleport.cursor, client.state.value.cursor)
        assertEquals(teleport, client.state.value.lastTeleport)
    }

    @Test
    fun moveCursor_overshootCarriesPixelsAcrossDifferentWidthMonitors() {
        val client = clientWith(RemoteDeskPreset.TRIPLE_DEV_PANORAMA)
        val result = client.moveCursorTo("triple-2", 1.1f, 0.75f)
        assertNotNull(result)
        val cursor = result!!.cursor
        assertEquals("triple-3", cursor.monitorId)
        assertEquals(TeleportAxis.HORIZONTAL, result.axis)
        assertEquals(0.1f * 3440f / 1920f, cursor.xNormalized, 0.0001f)
        assertEquals(0.1f * 3440f, cursor.xPx, 0.01f)
        assertEquals(0.75f * 1080f, cursor.yPx, 0.01f)
        assertEquals(0.75f, cursor.yNormalized, 0.0001f)
        assertEquals(0.75f, result.preservedRatio, 0.0001f)
    }

    @Test
    fun moveCursor_leftAcrossSeamEntersPreviousMonitorAtRightEdgeWithYRatio() {
        val client = clientWith(RemoteDeskPreset.DUAL_4K_STUDIO)
        val result = client.moveCursorTo("dual-2", -0.25f, 0.3f)
        assertNotNull(result)
        val teleport = result!!
        assertEquals("dual-1", teleport.cursor.monitorId)
        assertEquals(TeleportAxis.HORIZONTAL, teleport.axis)
        assertTrue(teleport.teleported)
        assertEquals(0.75f, teleport.cursor.xNormalized, 0.0001f)
        assertEquals(0.75f * 2560f, teleport.cursor.xPx, 0.01f)
        assertEquals(0.3f * 1440f, teleport.cursor.yPx, 0.01f)
        assertEquals(0.3f, teleport.cursor.yNormalized, 0.0001f)
        assertEquals(listOf("dual-2", "dual-1"), teleport.visitedMonitorIds)
    }

    @Test
    fun moveCursor_portraitToLandscapeNormalizesVerticalRatio() {
        val client = clientWith(RemoteDeskPreset.TRIPLE_DEV_PANORAMA)
        val source = client.state.value.panelById("triple-1")!!
        assertEquals(2560, source.heightPx)
        val result = client.moveCursorTo("triple-1", 1.0f, 0.25f)
        assertNotNull(result)
        val cursor = result!!.cursor
        assertEquals("triple-2", cursor.monitorId)
        assertEquals(0f, cursor.xPx, 0.001f)
        assertEquals(0.25f * 1440f, cursor.yPx, 0.01f)
        assertEquals(0.25f, cursor.yNormalized, 0.0001f)
        assertEquals(0.25f, result.preservedRatio, 0.0001f)
        // The physical ratio was preserved even though pixel Y changed from 640 to 360.
        assertEquals(0.25f * 2560f, 640f, 0.01f)
        assertTrue(cursor.yPx < source.heightPx * 0.25f)
    }

    @Test
    fun moveCursor_landscapeToPortraitNormalizesVerticalRatio() {
        val client = clientWith(RemoteDeskPreset.TRIPLE_DEV_PANORAMA)
        val result = client.moveCursorTo("triple-2", -0.001f, 0.8f)
        assertNotNull(result)
        // Moving left past 0 enters the portrait docs monitor near its right edge.
        val cursor = result!!.cursor
        assertEquals("triple-1", cursor.monitorId)
        assertEquals(TeleportAxis.HORIZONTAL, result.axis)
        assertEquals(0.8f * 2560f, cursor.yPx, 0.01f)
        assertEquals(0.8f, cursor.yNormalized, 0.0001f)
        assertEquals(0.8f, result.preservedRatio, 0.0001f)
    }

    @Test
    fun moveCursor_atFarRightEdgeOfLastMonitorClampsWithoutWrapping() {
        val client = clientWith(RemoteDeskPreset.DUAL_4K_STUDIO)
        val result = client.moveCursorTo("dual-2", 1.5f, 0.5f)
        assertNotNull(result)
        val teleport = result!!
        assertFalse(teleport.teleported)
        assertEquals("dual-2", teleport.fromMonitorId)
        assertEquals("dual-2", teleport.toMonitorId)
        assertEquals(TeleportAxis.NONE, teleport.axis)
        assertEquals(1f, teleport.cursor.xNormalized, 0.0001f)
        assertEquals(2560f, teleport.cursor.xPx, 0.01f)
        assertEquals(0.5f, teleport.cursor.yNormalized, 0.0001f)
        assertEquals(listOf("dual-2"), teleport.visitedMonitorIds)
    }

    @Test
    fun moveCursor_carriesOvershootAcrossMultipleMonitorsInOneMove() {
        val client = RemoteMultiMonitorClient()
        val panels = listOf(
            panel("a", 1, azimuthDeg = -30f),
            panel("b", 2, azimuthDeg = 0f),
            panel("c", 3, azimuthDeg = 30f),
        )
        assertTrue(client.spawnPanels(panels).accepted)
        val result = client.moveCursorTo("a", 2.5f, 0.25f)
        assertNotNull(result)
        val teleport = result!!
        assertEquals("a", teleport.fromMonitorId)
        assertEquals("c", teleport.toMonitorId)
        assertEquals("c", teleport.cursor.monitorId)
        assertEquals(TeleportAxis.HORIZONTAL, teleport.axis)
        assertEquals(0.5f, teleport.cursor.xNormalized, 0.0001f)
        assertEquals(0.25f, teleport.cursor.yNormalized, 0.0001f)
        assertEquals(listOf("a", "b", "c"), teleport.visitedMonitorIds)
        assertTrue(teleport.teleported)
    }

    @Test
    fun moveCursor_verticalCrossInQuadWallPreservesXRatio() {
        val client = clientWith(RemoteDeskPreset.QUAD_TRADER_WALL)
        val result = client.moveCursorTo("quad-1", 0.25f, 1.0f)
        assertNotNull(result)
        val teleport = result!!
        assertEquals("quad-3", teleport.cursor.monitorId)
        assertEquals("quad-1", teleport.fromMonitorId)
        assertEquals(TeleportAxis.VERTICAL, teleport.axis)
        assertTrue(teleport.teleported)
        assertEquals(0.25f, teleport.cursor.xNormalized, 0.0001f)
        assertEquals(0.25f * 2560f, teleport.cursor.xPx, 0.01f)
        assertEquals(0f, teleport.cursor.yPx, 0.001f)
        assertEquals(0f, teleport.cursor.yNormalized, 0.0001f)
        assertEquals(0.25f, teleport.preservedRatio, 0.0001f)
        assertEquals(listOf("quad-1", "quad-3"), teleport.visitedMonitorIds)
    }

    @Test
    fun moveCursor_upwardCrossInQuadWallEntersUpperRowNearBottom() {
        val client = clientWith(RemoteDeskPreset.QUAD_TRADER_WALL)
        val result = client.moveCursorTo("quad-4", 0.6f, -0.25f)
        assertNotNull(result)
        val teleport = result!!
        assertEquals("quad-2", teleport.cursor.monitorId)
        assertEquals(TeleportAxis.VERTICAL, teleport.axis)
        assertEquals(0.6f, teleport.cursor.xNormalized, 0.0001f)
        assertEquals(0.6f * 2560f, teleport.cursor.xPx, 0.01f)
        assertEquals(0.75f, teleport.cursor.yNormalized, 0.0001f)
        assertEquals(0.75f * 1440f, teleport.cursor.yPx, 0.01f)
        assertEquals(0.6f, teleport.preservedRatio, 0.0001f)
    }

    @Test
    fun engineRouteCursor_withTeleportDisabledClampsAtSourceEdge() {
        val panels = RemoteDeskPreset.DUAL_4K_STUDIO.createPanels()
        val result = RemoteDeskLayoutEngine.routeCursor(
            panels = panels,
            monitorId = "dual-1",
            xNormalized = 1.5f,
            yNormalized = 0.4f,
            teleportEnabled = false,
        )
        assertNotNull(result)
        assertFalse(result!!.teleported)
        assertEquals("dual-1", result.cursor.monitorId)
        assertEquals(1f, result.cursor.xNormalized, 0.0001f)
        assertEquals(0.4f, result.cursor.yNormalized, 0.0001f)
        assertEquals(TeleportAxis.NONE, result.axis)
    }

    @Test
    fun moveCursor_invalidMonitorOrEmptyDeskReturnsNullAndSetsError() {
        val empty = RemoteMultiMonitorClient()
        assertNull(empty.moveCursorTo("none", 0.5f, 0.5f))
        assertNotNull(empty.state.value.lastError)

        val client = clientWith(RemoteDeskPreset.DUAL_4K_STUDIO)
        assertNull(client.moveCursorTo("ghost", 0.5f, 0.5f))
        assertTrue(client.state.value.lastError?.contains("ghost") == true)
        assertNotNull(client.state.value.cursor)
    }

    @Test
    fun moveCursor_sanitizesNonFiniteCoordinates() {
        val client = clientWith(RemoteDeskPreset.DUAL_4K_STUDIO)
        val result = client.moveCursorTo("dual-1", Float.NaN, Float.NaN)
        assertNotNull(result)
        val cursor = result!!.cursor
        assertTrue(cursor.xPx.isFinite())
        assertTrue(cursor.yPx.isFinite())
        assertEquals(0.5f, cursor.xNormalized, 0.0001f)
        assertEquals(0.5f, cursor.yNormalized, 0.0001f)
        assertFalse(result.teleported)
    }

    @Test
    fun moveCursorBy_navigatesAcrossSeamAndWrapsDirectionalDelta() {
        val client = clientWith(RemoteDeskPreset.DUAL_4K_STUDIO)
        client.moveCursorTo("dual-1", 0.75f, 0.5f)
        val result = client.moveCursorBy(0.5f, 0.25f)
        assertNotNull(result)
        val teleport = result!!
        assertEquals("dual-2", teleport.cursor.monitorId)
        assertEquals(0.25f, teleport.cursor.xNormalized, 0.0001f)
        assertEquals(0.75f, teleport.cursor.yNormalized, 0.0001f)
        assertTrue(teleport.teleported)
    }

    @Test
    fun teleportCursorToMonitor_placesExplicitNormalizedPositionWithDirectAxis() {
        val client = clientWith(RemoteDeskPreset.PENTA_COMMAND_BRIDGE)
        val result = client.teleportCursorToMonitor("penta-4", 0.25f, 0.75f)
        assertNotNull(result)
        val teleport = result!!
        assertEquals("penta-3", teleport.fromMonitorId)
        assertEquals("penta-4", teleport.toMonitorId)
        assertEquals("penta-4", teleport.cursor.monitorId)
        assertEquals(TeleportAxis.DIRECT, teleport.axis)
        assertTrue(teleport.teleported)
        assertEquals(0.25f * 2560f, teleport.cursor.xPx, 0.01f)
        assertEquals(0.75f * 1440f, teleport.cursor.yPx, 0.01f)
        assertEquals(0.25f, teleport.cursor.xNormalized, 0.0001f)
        assertEquals(0.75f, teleport.cursor.yNormalized, 0.0001f)
        assertFalse(teleport.viaGazeJump)
        assertNull(client.teleportCursorToMonitor("ghost"))
    }

    // ── Gaze tracking & gaze-jump cursor ────────────────────────────────────

    @Test
    fun gazeAt_updatesFocusAndAllocationsWithoutMovingCursor() {
        val client = clientWith(RemoteDeskPreset.PENTA_COMMAND_BRIDGE)
        val originalCursor = client.state.value.cursor
        assertTrue(client.gazeAt("penta-4"))
        val state = client.state.value
        assertEquals("penta-4", state.gazedMonitorId)
        assertEquals(originalCursor, state.cursor)
        assertEquals("penta-4", state.gazedAllocation?.monitorId)
        assertEquals(120, state.gazedAllocation?.refreshHz)
        assertEquals(144_000, state.gazedAllocation?.bitrateKbps)
        // Neighbours on both sides are near peripherals at 60 Hz.
        assertEquals(RemoteStreamTier.NEAR_PERIPHERAL, state.allocationFor("penta-3")?.tier)
        assertEquals(RemoteStreamTier.NEAR_PERIPHERAL, state.allocationFor("penta-5")?.tier)
        assertEquals(RemoteStreamTier.FAR_PERIPHERAL, state.allocationFor("penta-2")?.tier)
        assertEquals(RemoteStreamTier.FAR_PERIPHERAL, state.allocationFor("penta-1")?.tier)
    }

    @Test
    fun gazeAt_invalidMonitorReturnsFalseAndKeepsGaze() {
        val client = clientWith(RemoteDeskPreset.DUAL_4K_STUDIO)
        assertFalse(client.gazeAt("ghost"))
        assertEquals("dual-1", client.state.value.gazedMonitorId)
        assertTrue(client.state.value.lastError?.contains("ghost") == true)
    }

    @Test
    fun gazeAtAngles_selectsPanelUnderLookDirection() {
        val penta = clientWith(RemoteDeskPreset.PENTA_COMMAND_BRIDGE)
        val panel4 = penta.state.value.panelById("penta-4")!!
        val selected = penta.gazeAtAngles(panel4.azimuthDeg, panel4.elevationDeg)
        assertNotNull(selected)
        assertEquals("penta-4", selected?.id)
        assertEquals("penta-4", penta.state.value.gazedMonitorId)

        val quad = clientWith(RemoteDeskPreset.QUAD_TRADER_WALL)
        val bottomRight = quad.state.value.panelById("quad-4")!!
        val quadSelected = quad.gazeAtAngles(bottomRight.azimuthDeg, bottomRight.elevationDeg)
        assertNotNull(quadSelected)
        assertEquals("quad-4", quadSelected?.id)
        assertEquals("quad-4", quad.state.value.gazedMonitorId)
    }

    @Test
    fun gazeAtAngles_outsideAllPanelsSelectsNearestPanel() {
        val client = clientWith(RemoteDeskPreset.PENTA_COMMAND_BRIDGE)
        val farRight = client.gazeAtAngles(170f, 0f)
        assertNotNull(farRight)
        assertEquals("penta-5", farRight?.id)
        assertEquals("penta-5", client.state.value.gazedMonitorId)

        val farTop = client.gazeAtAngles(-170f, 80f)
        assertNotNull(farTop)
        assertEquals("penta-1", farTop?.id)
    }

    @Test
    fun gazeAtAngles_emptyDeskReturnsNull() {
        val client = RemoteMultiMonitorClient()
        assertNull(client.gazeAtAngles(0f, 0f))
    }

    @Test
    fun gazeJump_movesPointerToCenterOfGazedMonitorAndCountsTap() {
        val client = clientWith(RemoteDeskPreset.PENTA_COMMAND_BRIDGE)
        client.teleportCursorToMonitor("penta-1", 0.2f, 0.2f)
        assertTrue(client.gazeAt("penta-4"))
        val result = client.onModifierTap(true)
        assertNotNull(result)
        val jump = result!!
        assertTrue(jump.viaGazeJump)
        assertTrue(jump.teleported)
        assertEquals("penta-1", jump.fromMonitorId)
        assertEquals("penta-4", jump.toMonitorId)
        assertEquals(TeleportAxis.NONE, jump.axis)
        assertEquals("penta-4", jump.cursor.monitorId)
        assertEquals(0.5f, jump.cursor.xNormalized, 0.0001f)
        assertEquals(0.5f, jump.cursor.yNormalized, 0.0001f)
        assertEquals(1280f, jump.cursor.xPx, 0.01f)
        assertEquals(720f, jump.cursor.yPx, 0.01f)
        assertEquals(1, client.state.value.gazeJumpCount)
        assertEquals(jump.cursor, client.state.value.cursor)
        assertEquals(jump, client.state.value.lastTeleport)
        assertEquals(listOf("penta-1", "penta-4"), jump.visitedMonitorIds)
    }

    @Test
    fun gazeJump_releaseAndDisabledConfigReturnNull() {
        val enabled = clientWith(RemoteDeskPreset.DUAL_4K_STUDIO)
        assertNull(enabled.onModifierTap(false))
        assertEquals(0, enabled.state.value.gazeJumpCount)

        enabled.setGazeJumpEnabled(false)
        assertNull(enabled.onModifierTap(true))
        assertEquals(0, enabled.state.value.gazeJumpCount)
        assertTrue(enabled.state.value.lastError?.contains("disabled") == true)
    }

    @Test
    fun gazeJump_recentersSameMonitorAndReportsWhetherPointerMoved() {
        val client = clientWith(RemoteDeskPreset.DUAL_4K_STUDIO)
        // Initial cursor is already centered on dual-1.
        val unchanged = client.gazeJump()
        assertNotNull(unchanged)
        assertFalse(unchanged!!.teleported)
        assertTrue(unchanged.viaGazeJump)
        assertEquals("dual-1", unchanged.fromMonitorId)
        assertEquals("dual-1", unchanged.toMonitorId)
        assertEquals(listOf("dual-1"), unchanged.visitedMonitorIds)
        assertEquals(1, client.state.value.gazeJumpCount)

        client.moveCursorTo("dual-1", 0.1f, 0.1f)
        val recentered = client.gazeJump()
        assertNotNull(recentered)
        assertTrue(recentered!!.teleported)
        assertEquals(0.5f, recentered.cursor.xNormalized, 0.0001f)
        assertEquals(2, client.state.value.gazeJumpCount)
    }

    @Test
    fun routeGazeAndMaybeJump_selectsPanelAndOptionallyWarpsCursor() {
        val client = clientWith(RemoteDeskPreset.QUAD_TRADER_WALL)
        val monitor4 = client.state.value.panelById("quad-4")!!
        val noTap = client.routeGazeAndMaybeJump(monitor4.azimuthDeg, monitor4.elevationDeg, false)
        assertNull(noTap)
        assertEquals("quad-4", client.state.value.gazedMonitorId)
        assertEquals("quad-1", client.state.value.cursor?.monitorId)

        val tap = client.routeGazeAndMaybeJump(monitor4.azimuthDeg, monitor4.elevationDeg, true)
        assertNotNull(tap)
        assertTrue(tap!!.viaGazeJump)
        assertEquals("quad-4", tap.cursor.monitorId)
        assertEquals(1280f, tap.cursor.xPx, 0.01f)
        assertEquals(720f, tap.cursor.yPx, 0.01f)
        assertEquals(1, client.state.value.gazeJumpCount)
    }

    @Test
    fun cycleGaze_walksSpatialGridOrderAndWraps() {
        val client = clientWith(RemoteDeskPreset.QUAD_TRADER_WALL)
        assertEquals("quad-2", client.cycleGaze(1))
        assertEquals("quad-3", client.cycleGaze(1))
        assertEquals("quad-4", client.cycleGaze(1))
        assertEquals("quad-1", client.cycleGaze(1))
        assertEquals("quad-4", client.cycleGaze(-1))
        assertEquals("quad-4", client.cycleGaze(0))
        assertNull(RemoteMultiMonitorClient().cycleGaze(1))
    }

    // ── Bandwidth & codec allocator ─────────────────────────────────────────

    @Test
    fun allocator_givesGazedMonitor60PercentHighRefreshAndPeripherals30Or60Hz() {
        val client = clientWith(RemoteDeskPreset.PENTA_COMMAND_BRIDGE)
        val state = client.state.value
        val hero = state.allocationFor("penta-3")!!
        assertTrue(hero.isGazed)
        assertEquals(RemoteStreamTier.GAZE_HERO, hero.tier)
        assertEquals(144_000, hero.bitrateKbps)
        assertEquals(0.6f, hero.bitrateShare, 0.0001f)
        assertEquals(120, hero.refreshHz)
        assertEquals(RemoteVideoCodec.AV1, hero.codec)
        assertFalse(hero.staticTextOptimized)

        val nearLeft = state.allocationFor("penta-2")!!
        val nearRight = state.allocationFor("penta-4")!!
        val farLeft = state.allocationFor("penta-1")!!
        val farRight = state.allocationFor("penta-5")!!
        assertEquals(RemoteStreamTier.NEAR_PERIPHERAL, nearLeft.tier)
        assertEquals(RemoteStreamTier.NEAR_PERIPHERAL, nearRight.tier)
        assertEquals(RemoteStreamTier.FAR_PERIPHERAL, farLeft.tier)
        assertEquals(RemoteStreamTier.FAR_PERIPHERAL, farRight.tier)
        assertEquals(60, nearLeft.refreshHz)
        assertEquals(60, nearRight.refreshHz)
        assertEquals(30, farLeft.refreshHz)
        assertEquals(30, farRight.refreshHz)
        assertEquals(24_000, nearLeft.bitrateKbps)
        assertEquals(24_000, nearRight.bitrateKbps)
        assertEquals(24_000, farLeft.bitrateKbps)
        assertEquals(24_000, farRight.bitrateKbps)
        assertTrue(nearLeft.staticTextOptimized)
        assertTrue(farRight.staticTextOptimized)
        assertEquals(RemoteVideoCodec.HEVC, nearLeft.codec)
        assertEquals(240_000, state.totalAllocatedBitrateKbps)
        assertEquals(240_000, state.totalBitrateKbps)
    }

    @Test
    fun allocator_singleMonitorGetsFullBitrateAndHeroRefresh() {
        val client = RemoteMultiMonitorClient()
        assertTrue(client.spawnPanels(listOf(panel("solo", 1, refreshHz = 120))).accepted)
        val allocation = client.state.value.allocations.single()
        assertEquals(240_000, allocation.bitrateKbps)
        assertEquals(1f, allocation.bitrateShare, 0.0001f)
        assertEquals(120, allocation.refreshHz)
        assertEquals(RemoteStreamTier.GAZE_HERO, allocation.tier)
        assertFalse(allocation.staticTextOptimized)
        assertEquals(client.state.value.totalBitrateKbps, client.state.value.totalAllocatedBitrateKbps)
    }

    @Test
    fun allocator_followsGazeToOuter90HzPanelAndReclassifiesTiers() {
        val client = clientWith(RemoteDeskPreset.PENTA_COMMAND_BRIDGE)
        assertTrue(client.gazeAt("penta-5"))
        val state = client.state.value
        val hero = state.allocationFor("penta-5")!!
        assertTrue(hero.isGazed)
        assertEquals(90, hero.refreshHz)
        assertEquals(144_000, hero.bitrateKbps)
        assertEquals(0.6f, hero.bitrateShare, 0.0001f)
        assertEquals(RemoteStreamTier.NEAR_PERIPHERAL, state.allocationFor("penta-4")?.tier)
        assertEquals(60, state.allocationFor("penta-4")?.refreshHz)
        assertEquals(RemoteStreamTier.FAR_PERIPHERAL, state.allocationFor("penta-3")?.tier)
        assertEquals(30, state.allocationFor("penta-3")?.refreshHz)
        assertEquals(RemoteStreamTier.FAR_PERIPHERAL, state.allocationFor("penta-1")?.tier)
        assertEquals(30, state.allocationFor("penta-1")?.refreshHz)
        assertEquals(24_000, state.allocationFor("penta-1")?.bitrateKbps)
        assertEquals(240_000, state.totalAllocatedBitrateKbps)
    }

    @Test
    fun allocator_quadWallUsesGridDistanceForDiagonalFarTier() {
        val client = clientWith(RemoteDeskPreset.QUAD_TRADER_WALL)
        val state = client.state.value
        assertEquals(RemoteStreamTier.GAZE_HERO, state.allocationFor("quad-1")?.tier)
        assertEquals(RemoteStreamTier.NEAR_PERIPHERAL, state.allocationFor("quad-2")?.tier)
        assertEquals(RemoteStreamTier.NEAR_PERIPHERAL, state.allocationFor("quad-3")?.tier)
        assertEquals(RemoteStreamTier.FAR_PERIPHERAL, state.allocationFor("quad-4")?.tier)
        assertEquals(120, state.allocationFor("quad-1")?.refreshHz)
        assertEquals(60, state.allocationFor("quad-2")?.refreshHz)
        assertEquals(60, state.allocationFor("quad-3")?.refreshHz)
        assertEquals(30, state.allocationFor("quad-4")?.refreshHz)
        // 60% to hero, remaining 40% split over 3 peripherals (32000 each).
        assertEquals(144_000, state.allocationFor("quad-1")?.bitrateKbps)
        assertEquals(32_000, state.allocationFor("quad-2")?.bitrateKbps)
        assertEquals(32_000, state.allocationFor("quad-3")?.bitrateKbps)
        assertEquals(32_000, state.allocationFor("quad-4")?.bitrateKbps)
        assertEquals(240_000, state.totalAllocatedBitrateKbps)
    }

    @Test
    fun allocator_protocolCapsRefreshAndSelectsTierCodecs() {
        val rdp = RemoteMultiMonitorClient(HostOsKind.WINDOWS, RemoteProtocol.RDP_MULTIMON)
        assertTrue(rdp.spawnPreset(RemoteDeskPreset.PENTA_COMMAND_BRIDGE).accepted)
        val rdpState = rdp.state.value
        assertEquals(90, rdpState.allocationFor("penta-3")?.refreshHz)
        assertEquals(RemoteVideoCodec.HEVC, rdpState.allocationFor("penta-3")?.codec)
        assertEquals(RemoteVideoCodec.H264, rdpState.allocationFor("penta-2")?.codec)
        assertEquals(60, rdpState.allocationFor("penta-2")?.refreshHz)

        val vnc = RemoteMultiMonitorClient(HostOsKind.LINUX, RemoteProtocol.VNC_RFB)
        assertTrue(vnc.spawnPreset(RemoteDeskPreset.DUAL_4K_STUDIO).accepted)
        val vncState = vnc.state.value
        assertEquals(90, vncState.allocationFor("dual-1")?.refreshHz)
        assertEquals(RemoteVideoCodec.H264, vncState.allocationFor("dual-1")?.codec)
        assertEquals(RemoteVideoCodec.H264, vncState.allocationFor("dual-2")?.codec)
        assertEquals(RemoteVideoCodec.H264, RemoteMultiMonitorClient.suggestedCodecFor(RemoteProtocol.VNC_RFB))

        val webRtc = RemoteMultiMonitorClient(HostOsKind.MACOS, RemoteProtocol.WEBRTC_DESK)
        assertTrue(webRtc.spawnPreset(RemoteDeskPreset.PENTA_COMMAND_BRIDGE).accepted)
        val webState = webRtc.state.value
        assertEquals(120, webState.allocationFor("penta-3")?.refreshHz)
        assertEquals(RemoteVideoCodec.AV1, webState.allocationFor("penta-3")?.codec)
        assertEquals(RemoteVideoCodec.HEVC, webState.allocationFor("penta-2")?.codec)
        assertEquals(RemoteVideoCodec.H264, webState.allocationFor("penta-1")?.codec)
        assertEquals(RemoteVideoCodec.AV1, RemoteMultiMonitorClient.suggestedCodecFor(RemoteProtocol.WEBRTC_DESK))
    }

    @Test
    fun allocator_conservesOddTotalBitrateAndExactSixtyPercentFloor() {
        val client = RemoteMultiMonitorClient()
        client.setTotalBitrateKbps(240_001)
        assertTrue(client.spawnPreset(RemoteDeskPreset.PENTA_COMMAND_BRIDGE).accepted)
        val state = client.state.value
        assertEquals(240_001, state.totalAllocatedBitrateKbps)
        val hero = state.gazedAllocation!!
        assertEquals(144_000, hero.bitrateKbps)
        assertEquals(0.6f, hero.bitrateShare, 0.001f)
        val peripheralTotal = state.allocations.filter { !it.isGazed }.sumOf { it.bitrateKbps }
        assertEquals(96_001, peripheralTotal)
        assertEquals(24_001, state.allocationFor("penta-1")?.bitrateKbps)
        assertEquals(24_000, state.allocationFor("penta-2")?.bitrateKbps)
        assertEquals(24_000, state.allocationFor("penta-4")?.bitrateKbps)
        assertEquals(24_000, state.allocationFor("penta-5")?.bitrateKbps)
    }

    @Test
    fun allocator_clampsAggregateBitrateToSupportedWifi7Budget() {
        val client = clientWith(RemoteDeskPreset.DUAL_4K_STUDIO)
        client.setTotalBitrateKbps(1)
        assertEquals(RemoteMultiMonitorClient.MIN_TOTAL_BITRATE_KBPS, client.state.value.totalBitrateKbps)
        assertEquals(20_000, client.state.value.totalAllocatedBitrateKbps)
        client.setTotalBitrateKbps(99_999_999)
        assertEquals(RemoteMultiMonitorClient.MAX_TOTAL_BITRATE_KBPS, client.state.value.totalBitrateKbps)
        assertEquals(2_000_000, client.state.value.totalAllocatedBitrateKbps)

        val configured = RemoteMultiMonitorClient(
            RemoteHostConfig(totalBitrateKbps = 5_000),
        )
        assertEquals(RemoteMultiMonitorClient.MIN_TOTAL_BITRATE_KBPS, configured.state.value.totalBitrateKbps)
    }

    @Test
    fun allocator_emptyPanelsAndUnknownGazeFallbackAreHandled() {
        assertTrue(RemoteMultiMonitorClient.allocateBandwidth(emptyList(), null).isEmpty())
        val panels = RemoteDeskPreset.DUAL_4K_STUDIO.createPanels()
        val allocations = RemoteMultiMonitorClient.allocateBandwidth(panels, "missing", 240_000)
        assertEquals(2, allocations.size)
        assertEquals("dual-1", allocations.first { it.isGazed }.monitorId)
        assertEquals(144_000, allocations.first { it.isGazed }.bitrateKbps)
        assertEquals(96_000, allocations.first { !it.isGazed }.bitrateKbps)
    }

    @Test
    fun allocator_handlesPanelWithoutRefreshCapabilityGracefully() {
        val panels = listOf(
            panel("low", 1, refreshHz = 60),
            panel("mid", 2, refreshHz = 75, azimuthDeg = 25f),
            panel("high", 3, refreshHz = 120, azimuthDeg = 50f),
        )
        val allocations = RemoteMultiMonitorClient.allocateBandwidth(panels, "low", 240_000)
        assertEquals(60, allocations.first { it.monitorId == "low" }.refreshHz)
        assertEquals(144_000, allocations.first { it.monitorId == "low" }.bitrateKbps)
        assertEquals(60, allocations.first { it.monitorId == "mid" }.refreshHz)
        assertEquals(48_000, allocations.first { it.monitorId == "high" }.bitrateKbps)
        assertEquals(30, allocations.first { it.monitorId == "high" }.refreshHz)
        // Hero cap below 90 falls back to 60 Hz instead of overdriving the panel.
        assertEquals(60, RemoteMultiMonitorClient.allocateBandwidth(panels, "mid", 240_000).first { it.isGazed }.refreshHz)
    }

    // ── Spawn plans per host OS / protocol ──────────────────────────────────

    @Test
    fun spawnPlan_buildsHostCommandsForMacLinuxWindows() {
        val mac = RemoteMultiMonitorClient(
            RemoteHostConfig(hostName = "studio", address = "desk.local", os = HostOsKind.MACOS),
        )
        val macPlan = mac.spawnPreset(RemoteDeskPreset.TRIPLE_DEV_PANORAMA).plan!!
        assertEquals(HostOsKind.MACOS, macPlan.hostOs)
        assertEquals(3, macPlan.virtualDisplays.size)
        assertTrue(macPlan.virtualDisplays.all { it.hostCommand.startsWith("betterdisplaycli virtual --name ") })
        assertTrue(macPlan.virtualDisplays.any { it.hostCommand.contains("--resolution 3440x1440@120") })
        assertTrue(macPlan.transportSummary.contains("Wi-Fi 7 LAN"))

        val linux = RemoteMultiMonitorClient(
            RemoteHostConfig(address = "desk.local", os = HostOsKind.LINUX),
        )
        val linuxPlan = linux.spawnPreset(RemoteDeskPreset.DUAL_4K_STUDIO).plan!!
        assertEquals(HostOsKind.LINUX, linuxPlan.hostOs)
        assertTrue(linuxPlan.virtualDisplays.all { it.hostCommand.startsWith("xrandr --setmonitor ") })
        assertTrue(linuxPlan.virtualDisplays.all { it.hostCommand.contains("+0+0") || it.hostCommand.contains("+2560+0") })

        val windows = RemoteMultiMonitorClient(
            RemoteHostConfig(address = "desk.local", os = HostOsKind.WINDOWS),
        )
        val windowsPlan = windows.spawnPreset(RemoteDeskPreset.QUAD_TRADER_WALL).plan!!
        assertEquals(HostOsKind.WINDOWS, windowsPlan.hostOs)
        assertEquals(4, windowsPlan.virtualDisplays.size)
        assertTrue(windowsPlan.virtualDisplays.all { it.hostCommand.startsWith("iddcx-virtual-display ") })
        assertTrue(windowsPlan.virtualDisplays.any { it.hostCommand.contains("--x 2560 --y 1440") })
    }

    @Test
    fun spawnPlan_protocolCommandsCoverAllFourTransports() {
        val address = "desk.local"

        val sunshine = RemoteMultiMonitorClient(RemoteHostConfig(address = address))
        val sunshinePlan = sunshine.spawnPreset(RemoteDeskPreset.DUAL_4K_STUDIO).plan!!
        assertEquals(2, sunshinePlan.protocolCommands.size)
        assertTrue(sunshinePlan.protocolCommands.all { it.startsWith("sunshine --host desk.local:47989") })
        assertTrue(sunshinePlan.protocolCommands.first().contains("--codec av1"))
        assertTrue(sunshinePlan.protocolCommands[1].contains("--codec hevc"))
        assertTrue(sunshinePlan.protocolCommands[1].contains("--bitrate 96000"))
        assertEquals(RemoteVideoCodec.AV1, sunshinePlan.suggestedCodec)

        val rdp = RemoteMultiMonitorClient(
            RemoteHostConfig(address = address, protocol = RemoteProtocol.RDP_MULTIMON),
        )
        val rdpPlan = rdp.spawnPreset(RemoteDeskPreset.TRIPLE_DEV_PANORAMA).plan!!
        assertEquals(3, rdpPlan.protocolCommands.size)
        assertTrue(rdpPlan.protocolCommands.all { it.startsWith("xfreerdp /v:desk.local /multimon ") })
        assertTrue(rdpPlan.protocolCommands[1].contains("/monitor:triple-2:3440x1440@1440,560"))
        assertEquals(RemoteVideoCodec.HEVC, rdpPlan.suggestedCodec)

        val vnc = RemoteMultiMonitorClient(
            RemoteHostConfig(address = address, protocol = RemoteProtocol.VNC_RFB),
        )
        val vncPlan = vnc.spawnPreset(RemoteDeskPreset.DUAL_4K_STUDIO).plan!!
        assertEquals(2, vncPlan.protocolCommands.size)
        assertTrue(vncPlan.protocolCommands[0].contains("-rfbport 5900"))
        assertTrue(vncPlan.protocolCommands[1].contains("-rfbport 5901"))
        assertTrue(vncPlan.protocolCommands.all { it.startsWith("vncserver -geometry 2560x1440") })
        assertEquals(RemoteVideoCodec.H264, vncPlan.suggestedCodec)

        val webRtc = RemoteMultiMonitorClient(
            RemoteHostConfig(address = address, protocol = RemoteProtocol.WEBRTC_DESK),
        )
        val webPlan = webRtc.spawnPreset(RemoteDeskPreset.DUAL_4K_STUDIO).plan!!
        assertEquals(2, webPlan.protocolCommands.size)
        assertTrue(webPlan.protocolCommands.all { it.startsWith("webrtc-desk --signal https://desk.local:443/desk") })
        assertTrue(webPlan.protocolCommands.first().contains("--codec av1"))
        assertEquals(RemoteVideoCodec.AV1, webPlan.suggestedCodec)
    }

    @Test
    fun spawnPlan_specsMirrorPlacementsOrientationAndDesktopBounds() {
        val client = RemoteMultiMonitorClient(
            RemoteHostConfig(hostName = "studio", address = "desk.local", os = HostOsKind.LINUX),
        )
        val plan = client.spawnPreset(RemoteDeskPreset.TRIPLE_DEV_PANORAMA).plan!!
        assertEquals(RemoteDeskPreset.TRIPLE_DEV_PANORAMA, plan.preset)
        assertEquals("studio", plan.hostName)
        assertEquals("desk.local", plan.address)
        assertEquals(6800, plan.desktopWidthPx)
        assertEquals(2560, plan.desktopHeightPx)
        assertEquals(3, plan.virtualDisplays.size)
        val byId = plan.virtualDisplays.associateBy { it.monitorId }
        val docs = byId.getValue("triple-1")
        assertEquals(0, docs.originXPx)
        assertEquals(0, docs.originYPx)
        assertEquals(MonitorOrientation.PORTRAIT, docs.orientation)
        assertEquals(1440, docs.widthPx)
        assertEquals(2560, docs.heightPx)
        val center = byId.getValue("triple-2")
        assertEquals(1440, center.originXPx)
        assertEquals(560, center.originYPx)
        assertEquals(3440, center.widthPx)
        assertEquals(120, center.refreshHz)
        val terminal = byId.getValue("triple-3")
        assertEquals(4880, terminal.originXPx)
        assertEquals(740, terminal.originYPx)
        assertEquals(MonitorOrientation.LANDSCAPE, terminal.orientation)
        assertTrue(plan.virtualDisplays.all { it.hostCommand.isNotBlank() })
    }

    @Test
    fun spawnPlan_transportSummaryReflectsGazeReallocation() {
        val client = clientWith(RemoteDeskPreset.PENTA_COMMAND_BRIDGE)
        val initialSummary = client.state.value.spawnPlan?.transportSummary ?: ""
        assertTrue(initialSummary.contains("Wi-Fi 7 LAN"))
        assertTrue(initialSummary.contains("240 Mbps aggregate"))
        assertTrue(initialSummary.contains("5 virtual displays"))
        assertTrue(initialSummary.contains("gazed 120 Hz @ 60%"))
        assertTrue(initialSummary.contains("2× 60 Hz near"))
        assertTrue(initialSummary.contains("2× 30 Hz far"))

        assertTrue(client.gazeAt("penta-5"))
        val updatedSummary = client.state.value.spawnPlan?.transportSummary ?: ""
        assertTrue(updatedSummary.contains("gazed 90 Hz @ 60%"))
        assertTrue(updatedSummary.contains("1× 60 Hz near"))
        assertTrue(updatedSummary.contains("3× 30 Hz far"))
    }

    @Test
    fun hostConfig_changesBeforeSpawnAreAppliedToPlanAndProps() {
        val client = RemoteMultiMonitorClient()
        client.setHostOs(HostOsKind.MACOS)
        client.setProtocol(RemoteProtocol.WEBRTC_DESK)
        client.setTotalBitrateKbps(160_000)
        val state = client.state.value
        assertEquals(HostOsKind.MACOS, state.hostOs)
        assertEquals(RemoteProtocol.WEBRTC_DESK, state.protocol)
        assertEquals(160_000, state.totalBitrateKbps)
        assertNull(state.spawnPlan)
        val result = client.spawnPreset(RemoteDeskPreset.DUAL_4K_STUDIO)
        assertTrue(result.accepted)
        val plan = client.state.value.spawnPlan!!
        assertEquals(HostOsKind.MACOS, plan.hostOs)
        assertEquals(RemoteProtocol.WEBRTC_DESK, plan.protocol)
        assertEquals(160_000, plan.totalBitrateKbps)
        assertEquals(96_000, client.state.value.gazedAllocation?.bitrateKbps)
        assertEquals(64_000, client.state.value.allocationFor("dual-2")?.bitrateKbps)
    }

    // ── Serialization, state flow & model conveniences ──────────────────────

    @Test
    fun serializableModels_roundTripProtocolHostOsPanelAndConfig() {
        val json = Json
        assertEquals(
            "\"SUNSHINE_MULTI_STREAM\"",
            json.encodeToString(RemoteProtocol.SUNSHINE_MULTI_STREAM),
        )
        assertEquals(
            RemoteProtocol.WEBRTC_DESK,
            json.decodeFromString<RemoteProtocol>("\"WEBRTC_DESK\""),
        )
        assertEquals("\"WINDOWS\"", json.encodeToString(HostOsKind.WINDOWS))
        assertEquals(HostOsKind.MACOS, json.decodeFromString<HostOsKind>("\"MACOS\""))

        val panel = RemoteMonitorPanel(
            id = "panel-4",
            index = 4,
            widthPx = 1440,
            heightPx = 2560,
            refreshHz = 90,
            dpiScale = 1.25f,
            physicalWidthMeters = 0.55f,
            azimuthDeg = 35f,
            elevationDeg = -8f,
            distanceMeters = 2.1f,
            curvatureDeg = 18f,
            orientation = MonitorOrientation.PORTRAIT,
            label = "Docs",
        )
        val panelJson = json.encodeToString(panel)
        assertEquals(panel, json.decodeFromString<RemoteMonitorPanel>(panelJson))
        assertTrue(panelJson.contains("PORTRAIT"))

        val config = RemoteHostConfig(
            hostName = "studio",
            address = "desk.local",
            os = HostOsKind.LINUX,
            protocol = RemoteProtocol.RDP_MULTIMON,
            totalBitrateKbps = 300_000,
            gazeJumpEnabled = false,
        )
        assertEquals(config, json.decodeFromString<RemoteHostConfig>(json.encodeToString(config)))
        assertEquals(
            RemoteDeskPreset.PENTA_COMMAND_BRIDGE,
            json.decodeFromString<RemoteDeskPreset>("\"PENTA_COMMAND_BRIDGE\""),
        )
    }

    @Test
    fun panelModel_computesAspectPixelsHeightAndAngularSpan() {
        val portrait = panel(
            id = "docs",
            index = 1,
            widthPx = 1440,
            heightPx = 2560,
            orientation = MonitorOrientation.PORTRAIT,
            physicalWidthMeters = 0.5f,
        )
        assertEquals(1440f / 2560f, portrait.aspectRatio, 0.0001f)
        assertEquals(1440L * 2560L, portrait.pixelCount)
        assertTrue(portrait.isPortrait)
        assertEquals(0.5f / (1440f / 2560f), portrait.heightMeters, 0.0001f)
        assertTrue(portrait.angularWidthDeg > 0f)
        assertTrue(portrait.angularHeightDeg > portrait.angularWidthDeg)
        assertEquals("Panel docs", portrait.title)
        val bare = RemoteMonitorPanel(id = "bare", index = 9)
        assertEquals("Monitor 9", bare.title)
        assertEquals(MonitorOrientation.LANDSCAPE, bare.orientation)
    }

    @Test
    fun stateFlow_exposesStateAndCurrentSnapshot() = runTest {
        val client = RemoteMultiMonitorClient()
        val flow: StateFlow<RemoteDeskState> = client.state
        assertEquals(0, flow.value.monitorCount)
        assertEquals(0, flow.first().monitorCount)
        assertTrue(flow.value.validation.valid)

        client.spawnPreset(RemoteDeskPreset.QUAD_TRADER_WALL)
        assertEquals(4, flow.value.monitorCount)
        assertEquals(flow.value, client.current)
        assertEquals(flow.value, flow.first())

        client.gazeAt("quad-4")
        assertEquals("quad-4", flow.value.gazedMonitorId)
        assertEquals(client.current, flow.first())
    }

    @Test
    fun defaultClientState_isIdleValidAndUsesDefaults() {
        val client = RemoteMultiMonitorClient()
        val state = client.state.value
        assertFalse(state.isSpawned)
        assertTrue(state.panels.isEmpty())
        assertTrue(state.placements.isEmpty())
        assertTrue(state.allocations.isEmpty())
        assertNull(state.cursor)
        assertNull(state.gazedMonitorId)
        assertNull(state.spawnPlan)
        assertNull(state.lastTeleport)
        assertNull(state.lastError)
        assertEquals(0, state.gazeJumpCount)
        assertEquals(0, state.generation)
        assertEquals(RemoteDeskValidation(valid = true, violations = emptyList(), monitorCount = 0), state.validation)
        assertEquals(RemoteProtocol.SUNSHINE_MULTI_STREAM, state.protocol)
        assertEquals(HostOsKind.LINUX, state.hostOs)
        assertEquals(240_000, state.totalBitrateKbps)
        assertTrue(state.gazeJumpEnabled)
        assertEquals(0, state.desktopWidthPx)
        assertEquals(0, state.desktopHeightPx)
        assertNull(state.panelById("nope"))
        assertNull(state.panelByIndex(3))
        assertNull(state.allocationFor("nope"))
        assertNull(state.placementFor("nope"))
    }

    @Test
    fun generationIncrementsOnlyForStructuralDeskMutations() {
        val client = RemoteMultiMonitorClient()
        assertEquals(0, client.state.value.generation)
        client.spawnPreset(RemoteDeskPreset.DUAL_4K_STUDIO)
        assertEquals(1, client.state.value.generation)
        client.gazeAt("dual-2")
        client.moveCursorTo("dual-2", 0.5f, 0.5f)
        client.setProtocol(RemoteProtocol.RDP_MULTIMON)
        assertEquals(1, client.state.value.generation)
        assertTrue(client.addPanel(panel("dual-3", 3, azimuthDeg = 45f)).accepted)
        assertEquals(2, client.state.value.generation)
        assertTrue(client.removePanel("dual-3"))
        assertEquals(3, client.state.value.generation)
        client.clearDesk()
        assertEquals(4, client.state.value.generation)
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun RemoteMonitorPanel.isFiniteGeometry(): Boolean =
        azimuthDeg.isFinite() &&
            elevationDeg.isFinite() &&
            physicalWidthMeters.isFinite() &&
            distanceMeters.isFinite() &&
            curvatureDeg.isFinite() &&
            dpiScale.isFinite() &&
            abs(azimuthDeg) <= 180f &&
            abs(elevationDeg) <= 90f
}
