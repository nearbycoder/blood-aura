package com.bloodaura.workspace

import com.bloodaura.core.hardware.DpInSource
import com.bloodaura.core.hardware.DpInSourceKind
import com.bloodaura.core.hardware.SpatialAudioRouter
import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandCatalog
import com.bloodaura.core.protocol.AuraJson
import com.bloodaura.core.protocol.AuraLanguages
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.AuraProtocolCodec
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.ListOpenWindowsCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.MoveResizeWindowCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.PinWindowCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SetDisplayBrightnessCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.SpatialCapture
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.StartVoiceCloneCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.ThemePresetId
import com.bloodaura.core.protocol.ToggleHandRaysCommand
import com.bloodaura.core.protocol.WebAppCatalog
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowLod
import com.bloodaura.core.protocol.WindowSlot
import com.bloodaura.core.protocol.WorkspaceLayout
import com.bloodaura.core.protocol.XrBackdrop
import com.bloodaura.core.protocol.NeuVoiceCatalog
import com.bloodaura.core.protocol.AuraThemePreset
import com.bloodaura.core.voice.AuraVoiceBridge
import com.bloodaura.core.voice.AuraVoiceCloning
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.core.voice.VoiceTelemetry
import com.bloodaura.core.xr.AuraPlatformActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

private class RecordingPlatformActions : AuraPlatformActions {
    val launchedApps = mutableListOf<Triple<String, String, String>>()
    val closedWindows = mutableListOf<String>()
    val refreshRates = mutableListOf<Int>()
    val brightnessValues = mutableListOf<Int>()
    val dimmingValues = mutableListOf<Pair<Int, Boolean>>()
    val launchedWorlds = mutableListOf<Triple<String, Boolean, String>>()
    val closedWorlds = mutableListOf<Pair<String, String?>>()
    val mutatedScenes = mutableListOf<com.bloodaura.core.protocol.AuraXrSceneState>()
    val captures = mutableListOf<SpatialCapture>()
    val recenterCalls = mutableListOf<Boolean>()
    val updatedWindows = mutableListOf<SpatialWindow>()
    val modes = mutableListOf<AuraMode>()
    val stateReplacements = mutableListOf<com.bloodaura.core.protocol.AuraWorkspaceState>()

    override fun launchAndroidApp(target: String, title: String, windowId: String): Boolean {
        launchedApps += Triple(target, title, windowId)
        return true
    }

    override fun closeWindow(windowId: String, target: String, kind: WindowKind) {
        closedWindows += windowId
    }

    override fun applyRefreshRate(hz: Int) {
        refreshRates += hz
    }

    override fun applyBrightness(percent: Int) {
        brightnessValues += percent
    }

    override fun applyDimming(level: Int, auto: Boolean) {
        dimmingValues += level to auto
    }

    override fun launchBloodXrWorld(worldId: String, immersive: Boolean, windowId: String) {
        launchedWorlds += Triple(worldId, immersive, windowId)
    }

    override fun closeBloodXrWorld(worldId: String, windowId: String?) {
        closedWorlds += worldId to windowId
    }

    override fun mutateXrScene(scene: com.bloodaura.core.protocol.AuraXrSceneState) {
        mutatedScenes += scene
    }

    override fun captureSpatialMoment(kind: CaptureKind, capture: SpatialCapture) {
        captures += capture
    }

    override fun recenterSpace(includePinned: Boolean) {
        recenterCalls += includePinned
    }

    override fun updateWindow(window: SpatialWindow) {
        updatedWindows += window
    }

    override fun onModeChanged(mode: AuraMode) {
        modes += mode
    }

    override fun onStateReplaced(state: com.bloodaura.core.protocol.AuraWorkspaceState) {
        stateReplacements += state
    }
}

private class RecordingVoiceBridge : AuraVoiceBridge, AuraVoiceCloning {
    override var supportsVoiceCloning = true
    private val _telemetry = MutableStateFlow(VoiceTelemetry())
    override val telemetry: StateFlow<VoiceTelemetry> = _telemetry
    val personaCalls = mutableListOf<Triple<String, String, Float>>()
    val cloneCalls = mutableListOf<Pair<String, String>>()
    var listeningStarted = 0
    var stopped = 0
    var bargeIns = 0
    var logins = 0
    var cancelClones = 0

    override fun startListening() {
        listeningStarted++
    }

    override fun stopListening() {
        stopped++
    }

    override fun bargeIn() {
        bargeIns++
    }

    override suspend fun submitTextPrompt(text: String) = Unit

    override fun launchOpenAiLogin() {
        logins++
    }

    override suspend fun setVoicePersona(voiceId: String, language: String, rate: Float) {
        personaCalls += Triple(voiceId, language, rate)
    }

    override fun startVoiceClone(voiceName: String, language: String) {
        cloneCalls += voiceName to language
    }

    override fun cancelVoiceClone() {
        cancelClones++
    }
}

class AuraCommandDispatcherTest {

    private class Harness(val voice: RecordingVoiceBridge? = null) {
        var now: Long = 1_000L
        val platform = RecordingPlatformActions()
        val dispatcher = AuraCommandDispatcher(
            voiceBridge = voice,
            platform = platform,
            clock = { now },
        )

        suspend fun send(command: AuraCommand) = dispatcher.dispatch(command)

        fun state() = dispatcher.state.value

        fun tick(ms: Long = 10L): Long {
            now += ms
            return now
        }
    }

    @Test
    fun observersOnlySeeOneCompleteRevisionPerSuccessfulCommand() = runTest {
        val h = Harness()
        val states = mutableListOf<AuraWorkspaceState>()
        // An immediate observer also sees intermediate writes that a frame clock can conflate.
        backgroundScope.launch(Dispatchers.Unconfined) {
            h.dispatcher.state.collect { states += it }
        }
        val first = h.state().revision
        assertTrue(h.dispatcher.dispatchLocal(OpenAppCommand("test.app", WindowKind.ANDROID_APP)).success)
        val id = h.state().windows.single().id
        assertTrue(h.dispatcher.minimizeWindow(id).success)
        assertTrue(h.dispatcher.restoreWindow(id).success)
        assertTrue(h.dispatcher.dispatchLocal(GamingProfileCommand(dpInEnabled = true, fpsOverlay = true)).success)
        assertFalse(h.dispatcher.dispatchLocal(FocusWindowCommand(windowId = "missing")).success)
        val listed = h.send(ListOpenWindowsCommand)
        assertEquals(AuraJson.encodeState(h.state()), listed.stateJson)

        assertEquals((first..first + 5).toList(), states.map { it.revision })
        assertTrue(states[2].windows.single().minimized)
        assertFalse(states[3].windows.single().minimized)
        assertTrue(states[4].gaming.fpsOverlay)
        assertEquals(WindowKind.DP_IN_STREAM, states[4].focusedWindow?.kind)
    }

    @Test
    fun localListNeverSerializesTheFullWorkspace() = runTest {
        val h = Harness()
        h.send(OpenAppCommand("test.app", WindowKind.ANDROID_APP))
        val local = h.dispatcher.dispatchLocal(ListOpenWindowsCommand)
        assertTrue(local.success)
        assertTrue(local.summary.contains(h.state().windows.single().title))
        assertEquals("{}", local.stateJson)
    }

    @Test
    fun compactAdaptersCaptureTheExactRevisionWithoutSerializingWindows() = runTest {
        val h = Harness()
        val (result, first) = h.dispatcher.dispatchWithSnapshot(
            OpenAppCommand("https://reader:private@example.org/?code=hidden", WindowKind.WEB_PANEL),
        )
        assertTrue(result.success)
        assertEquals("{}", result.stateJson)
        assertEquals("Example", first.focusedWindow?.title)
        h.dispatcher.dispatchLocal(OpenAppCommand("com.example.app"))
        assertEquals(1, first.windows.size)
        assertEquals(first.revision + 1, h.state().revision)
        assertEquals(2, h.state().windows.size)
    }

    @Test
    fun localControlsShareUnchangedWindowsWhileProtocolResponsesKeepFullState() = runTest {
        val h = Harness()
        repeat(32) { index ->
            val opened = h.dispatcher.dispatchLocal(OpenAppCommand("test.app$index", WindowKind.ANDROID_APP))
            assertTrue(opened.success)
            assertEquals("{}", opened.stateJson)
        }
        val before = h.state()
        assertSame(before, before.normalizeFocus())
        h.platform.updatedWindows.clear()
        val local = h.dispatcher.dispatchLocal(SetDisplayBrightnessCommand(60))
        assertTrue(local.success)
        assertEquals("{}", local.stateJson)
        assertEquals(before.revision + 1, h.state().revision)
        assertSame(before.windows, h.state().windows)
        assertTrue(h.platform.updatedWindows.isEmpty())
        val unchanged = h.state()
        val failure = h.dispatcher.dispatchLocal(FocusWindowCommand(windowId = "missing"))
        assertFalse(failure.success)
        assertSame(unchanged, h.state())
        val full = h.send(ListOpenWindowsCommand)
        assertEquals(AuraJson.encodeState(h.state()), full.stateJson)
        assertEquals(32, AuraJson.decodeState(full.stateJson).windows.size)
        val fullFailure = h.send(FocusWindowCommand(windowId = "missing"))
        assertFalse(fullFailure.success)
        assertEquals(full.stateJson, fullFailure.stateJson)
    }

    @Test
    fun layoutRestoreAndClosePublishCompleteAnchorSetsWithoutIntermediatePositions() = runTest {
        val updates = mutableListOf<Set<String>>()
        val router = SpatialAudioRouter(onStateChanged = { updates += it.anchors.keys.toSet() })
        val bus = AuraCommandDispatcher(audioRouter = router)
        repeat(8) { index ->
            assertTrue(bus.dispatchLocal(OpenAppCommand("test.app$index", WindowKind.ANDROID_APP)).success)
        }
        val ids = bus.state.value.windows.map { it.id }.toSet()
        assertEquals(8, ids.size)
        val original = router.state.value.anchors
        assertTrue(bus.dispatchLocal(SaveWorkspaceSnapshotCommand("panels")).success)
        updates.clear()
        assertTrue(bus.dispatchLocal(ArrangeWorkspaceCommand(WorkspaceLayout.TIERED_WALL)).success)
        assertEquals(listOf(ids), updates)
        for (window in bus.state.value.windows) {
            val anchor = requireNotNull(router.anchorFor(window.id))
            assertEquals(window.pose.azimuthDeg, anchor.azimuthDeg, 0.001f)
            assertEquals(window.pose.distanceMeters, anchor.distanceMeters, 0.001f)
        }
        updates.clear()
        assertTrue(bus.dispatchLocal(CloseAppCommand(closeAll = true)).success)
        assertEquals(listOf(emptySet<String>()), updates)
        assertTrue(router.state.value.anchors.isEmpty())
        updates.clear()
        assertTrue(bus.dispatchLocal(LoadWorkspaceSnapshotCommand("panels")).success)
        assertEquals(original, router.state.value.anchors)
        assertEquals(listOf(ids), updates.filter { it.isNotEmpty() })
    }

    // ── 1. open_app ─────────────────────────────────────────────────────────

    @Test
    fun openApp_androidWebMediaAndBloodXr() = runTest {
        val h = Harness()
        val android = h.send(OpenAppCommand(target = "com.android.chrome"))
        assertTrue(android.success)
        var state = h.state()
        assertEquals(1, state.windows.size)
        val chrome = state.windows.single()
        assertEquals(WindowKind.ANDROID_APP, chrome.kind)
        assertEquals("Chrome", chrome.title)
        assertEquals(chrome.id, state.focusedWindowId)
        assertEquals(0f, chrome.pose.azimuthDeg, 0.01f)
        assertEquals(WindowLod.FULL, chrome.lod)
        assertEquals("com.android.chrome", h.platform.launchedApps.single().first)
        assertNotNull(h.dispatcher.audioRouter.anchorFor(chrome.id))

        val web = h.send(
            OpenAppCommand(
                target = "https://github.com",
                kind = WindowKind.WEB_PANEL,
                slot = WindowSlot.RIGHT,
                widthMeters = 0.9f,
                aspectRatio = 1.8f,
                curveDeg = 35f,
            ),
        )
        assertTrue(web.success)
        state = h.state()
        val github = state.windows.first { it.kind == WindowKind.WEB_PANEL }
        assertEquals("GitHub", github.title)
        assertEquals(0.9f, github.pose.widthMeters, 0.001f)
        assertEquals(1.8f, github.pose.aspectRatio, 0.001f)
        assertEquals(35f, github.pose.curveDeg, 0.001f)
        assertEquals(20f, github.pose.azimuthDeg, 0.05f)
        assertEquals(github.id, state.focusedWindowId)

        val media = h.send(OpenAppCommand(target = "media:Blade Runner"))
        assertTrue(media.success)
        val mediaWindow = h.state().windows.first { it.kind == WindowKind.MEDIA_PLAYER }
        assertEquals("Blade Runner", mediaWindow.title)
        assertEquals(mediaWindow.id, h.state().focusedWindowId)

        val world = h.send(OpenAppCommand(target = "bloodxr:blood-hunt", kind = WindowKind.BLOOD_XR_WORLD))
        assertTrue(world.success)
        state = h.state()
        val worldWindow = state.windows.first { it.kind == WindowKind.BLOOD_XR_WORLD }
        assertEquals("Blood Hunt", worldWindow.title)
        assertEquals("blood-hunt", worldWindow.worldId)
        assertEquals("blood-hunt", state.activeWorldId)
        assertEquals(worldWindow.id, state.focusedWindowId)
        assertTrue(h.platform.launchedWorlds.any { it.first == "blood-hunt" && it.third == worldWindow.id })
        assertEquals(4, state.windows.size)
        assertTrue(h.send(OpenAppCommand(target = "   ")).success.not())
    }

    @Test
    fun openApp_clampsProtocolRangesAndReusesDpInPanel() = runTest {
        val h = Harness()
        assertTrue(
            h.send(
                OpenAppCommand(
                    target = "com.example.big",
                    kind = WindowKind.ANDROID_APP,
                    widthMeters = 99f,
                    aspectRatio = 0.01f,
                    curveDeg = 999f,
                ),
            ).success,
        )
        val big = h.state().windows.single()
        assertEquals(4.0f, big.pose.widthMeters, 0.001f)
        assertEquals(0.5f, big.pose.aspectRatio, 0.001f)
        assertEquals(60f, big.pose.curveDeg, 0.001f)

        // "dp_in" is inferred as a DP-In stream even without an explicit kind.
        val dp = h.send(OpenAppCommand(target = "dp_in"))
        assertTrue(dp.success)
        val dpWindow = h.state().windows.first { it.kind == WindowKind.DP_IN_STREAM }
        assertEquals("USB-C DP-In", dpWindow.title)
        assertEquals(1.6f, dpWindow.pose.widthMeters, 0.001f)
        assertEquals(16f / 9f, dpWindow.pose.aspectRatio, 0.001f)
        assertTrue(h.state().gaming.dpInEnabled)

        // A second DP-In request focuses the existing feed rather than duplicating.
        val again = h.send(OpenAppCommand(target = "dp_in"))
        assertTrue(again.success)
        assertEquals(2, h.state().windows.size)
        assertEquals(dpWindow.id, h.state().focusedWindowId)

        // Web-app shorthand resolves through the catalog.
        assertTrue(h.send(OpenAppCommand(target = "youtube")).success)
        val yt = h.state().windows.last()
        assertEquals(WindowKind.WEB_PANEL, yt.kind)
        assertEquals("YouTube", yt.title)
        assertEquals("youtube", yt.target)
        assertEquals("https://www.youtube.com", h.platform.launchedApps.last().first)
    }

    // ── 2. close_app ────────────────────────────────────────────────────────

    @Test
    fun closeApp_byTitleByIdAndCloseAllNonPinned() = runTest {
        val h = Harness()
        h.send(OpenAppCommand("com.android.chrome"))
        h.send(OpenAppCommand("com.google.android.youtube"))
        h.send(OpenAppCommand("com.google.android.apps.maps"))
        val yt = h.state().windows.first { it.title == "YouTube" }
        val chromeId = h.state().windows.first { it.title == "Chrome" }.id
        assertNotNull(h.dispatcher.audioRouter.anchorFor(chromeId))

        val byTitle = h.send(CloseAppCommand(titleMatch = "chrome"))
        assertTrue(byTitle.success)
        assertEquals(2, h.state().windows.size)
        assertTrue(h.state().windows.none { it.title == "Chrome" })
        assertTrue(h.platform.closedWindows.contains(chromeId))
        assertNull(h.dispatcher.audioRouter.anchorFor(chromeId))

        assertTrue(h.send(PinWindowCommand(yt.id, AnchorMode.WORLD_6DOF)).success)
        val closeAll = h.send(CloseAppCommand(closeAll = true))
        assertTrue(closeAll.success)
        assertEquals(listOf(yt.id), h.state().windows.map { it.id })
        assertEquals(yt.id, h.state().focusedWindowId)

        // Nothing non-pinned remains.
        val noneLeft = h.send(CloseAppCommand(closeAll = true))
        assertFalse(noneLeft.success)

        assertTrue(h.send(CloseAppCommand(windowId = yt.id)).success)
        assertTrue(h.state().windows.isEmpty())
        assertFalse(h.send(CloseAppCommand(windowId = "missing")).success)
        assertFalse(h.send(CloseAppCommand(titleMatch = "nothing")).success)
        assertFalse(h.send(CloseAppCommand()).success)
    }

    // ── 3. focus_window ─────────────────────────────────────────────────────

    @Test
    fun focusWindow_byIdAndTitleMovesPanelToCenter() = runTest {
        val h = Harness()
        h.send(OpenAppCommand("com.android.chrome"))
        h.send(OpenAppCommand("com.google.android.youtube"))
        h.send(OpenAppCommand("com.google.android.apps.maps"))
        val chrome = h.state().windows.first { it.title == "Chrome" }
        h.send(MoveResizeWindowCommand(chrome.id, x = 1.4f, y = 0.4f, z = 2.2f))

        val byTitle = h.send(FocusWindowCommand(titleMatch = "you"))
        assertTrue(byTitle.success)
        val focused = h.state().focusedWindow!!
        assertEquals("YouTube", focused.title)
        assertEquals(0f, focused.pose.x, 0.001f)
        assertEquals(0f, focused.pose.y, 0.001f)
        assertEquals(0f, focused.pose.yawDeg, 0.001f)
        assertEquals(0f, focused.pose.pitchDeg, 0.001f)
        assertEquals(1, h.state().windows.count { it.focused })

        val byId = h.send(FocusWindowCommand(windowId = chrome.id))
        assertTrue(byId.success)
        assertEquals(chrome.id, h.state().focusedWindowId)
        assertEquals(0f, h.state().focusedWindow!!.pose.azimuthDeg, 0.01f)
        assertTrue(h.state().focusedWindow!!.audioFocus)

        assertFalse(h.send(FocusWindowCommand(titleMatch = "zzz")).success)
        assertFalse(h.send(FocusWindowCommand()).success)
    }

    // ── 4. arrange_workspace ────────────────────────────────────────────────

    @Test
    fun arrangeWorkspace_allSixLayoutsAndClamping() = runTest {
        val h = Harness()
        for (pkg in listOf("com.android.chrome", "com.google.android.youtube", "com.google.android.gm", "com.google.android.calendar")) {
            h.send(OpenAppCommand(pkg))
        }
        val focusedBefore = h.state().focusedWindowId
        for (layout in WorkspaceLayout.entries) {
            val result = h.send(ArrangeWorkspaceCommand(layout, radiusMeters = 2.4f, curvatureDeg = 30f))
            assertTrue("$layout failed: ${result.summary}", result.success)
            val state = h.state()
            assertEquals(layout, state.layout)
            assertEquals(2.4f, state.layoutRadiusMeters, 0.001f)
            assertEquals(30f, state.layoutCurvatureDeg, 0.001f)
            assertEquals(4, state.windows.size)
            val focused = state.windows.first { it.id == focusedBefore }
            assertTrue(
                "$layout curve exceeded requested 30°: ${focused.pose.curveDeg}",
                focused.pose.curveDeg <= 30.001f,
            )
            assertTrue(state.windows.all { it.pose.curveDeg <= 30.001f })
            assertEquals(0f, focused.pose.azimuthDeg, 0.02f)
            assertTrue(result.summary.contains(layout.label))
            assertTrue(h.platform.updatedWindows.isNotEmpty())
        }
        val clamped = h.send(ArrangeWorkspaceCommand(WorkspaceLayout.PANORAMIC_ARC, radiusMeters = 0.1f, curvatureDeg = 120f))
        assertTrue(clamped.success)
        assertEquals(1.0f, h.state().layoutRadiusMeters, 0.001f)
        assertEquals(60f, h.state().layoutCurvatureDeg, 0.001f)
    }

    // ── 5. move_resize_window ───────────────────────────────────────────────

    @Test
    fun moveResizeWindow_updatesPoseAndValidatesInput() = runTest {
        val h = Harness()
        h.send(OpenAppCommand("com.android.chrome"))
        val id = h.state().windows.single().id
        val moved = h.send(
            MoveResizeWindowCommand(
                windowId = id,
                x = 1.2f,
                y = 0.3f,
                z = 2.4f,
                scale = 1.5f,
                curveDeg = 40f,
            ),
        )
        assertTrue(moved.success)
        val pose = h.state().windows.single().pose
        assertEquals(1.2f, pose.x, 0.001f)
        assertEquals(0.3f, pose.y, 0.001f)
        assertEquals(2.4f, pose.z, 0.001f)
        assertEquals(1.5f, pose.scale, 0.001f)
        assertEquals(40f, pose.curveDeg, 0.001f)
        assertEquals(Math.toDegrees(kotlin.math.atan2(1.2, 2.4)).toFloat(), pose.yawDeg, 0.05f)
        assertNotNull(h.dispatcher.audioRouter.anchorFor(id))
        assertEquals(
            kotlin.math.sqrt(1.44f + 0.09f + 5.76f),
            h.dispatcher.audioRouter.anchorFor(id)!!.distanceMeters,
            0.05f,
        )
        assertEquals(Math.toDegrees(kotlin.math.atan2(1.2, 2.4)).toFloat(), h.dispatcher.audioRouter.anchorFor(id)!!.azimuthDeg, 0.1f)

        // Scale and curvature clamp into protocol ranges.
        assertTrue(h.send(MoveResizeWindowCommand(id, scale = 9f, curveDeg = 200f)).success)
        assertEquals(3.0f, h.state().windows.single().pose.scale, 0.001f)
        assertEquals(60f, h.state().windows.single().pose.curveDeg, 0.001f)

        assertFalse(h.send(MoveResizeWindowCommand(id)).success)
        assertFalse(h.send(MoveResizeWindowCommand("missing", x = 1f)).success)
    }

    // ── 6. pin_window ───────────────────────────────────────────────────────

    @Test
    fun pinWindow_anchorsPanelAndRejectsUnknownIds() = runTest {
        val h = Harness()
        h.send(OpenAppCommand("com.android.chrome"))
        val id = h.state().windows.single().id
        val result = h.send(PinWindowCommand(id, AnchorMode.BODY_FOLLOW))
        assertTrue(result.success)
        val pinned = h.state().windows.single()
        assertTrue(pinned.pinned)
        assertEquals(AnchorMode.BODY_FOLLOW, pinned.anchorMode)
        assertTrue(result.summary.contains("body_follow"))

        assertTrue(h.send(PinWindowCommand(id, AnchorMode.HEAD_HUD)).success)
        assertEquals(AnchorMode.HEAD_HUD, h.state().windows.single().anchorMode)
        // Pinned panels survive closeAll.
        assertFalse(h.send(CloseAppCommand(closeAll = true)).success)
        assertEquals(1, h.state().windows.size)

        assertFalse(h.send(PinWindowCommand("missing", AnchorMode.WORLD_6DOF)).success)
    }

    // ── 7. switch_mode ──────────────────────────────────────────────────────

    @Test
    fun switchMode_appliesDimmingRefreshLayoutEqAndLowLatency() = runTest {
        val h = Harness()
        for (mode in AuraMode.entries) {
            val result = h.send(SwitchModeCommand(mode))
            assertTrue(result.success)
            val state = h.state()
            assertEquals(mode, state.mode)
            assertEquals(mode.defaultDimming, state.hardware.dimmingLevel)
            assertFalse(state.hardware.autoDimming)
            assertEquals(mode.targetRefreshHz, state.hardware.refreshRateHz)
            assertEquals(mode.defaultLayout, state.layout)
            assertEquals(mode.curvatureDeg, state.layoutCurvatureDeg, 0.001f)
            assertEquals(mode.defaultEq, state.audio.eqPreset)
            assertEquals(mode.defaultDimming, h.dispatcher.dimmer.level)
            assertEquals(mode == AuraMode.HYPER_GAMING, state.gaming.lowLatencyMode)
            assertEquals(mode.defaultEq, h.dispatcher.audioRouter.eqPreset)
        }
        assertTrue(h.platform.modes.containsAll(AuraMode.entries))
        assertTrue(h.platform.refreshRates.contains(120))
        assertTrue(h.platform.dimmingValues.any { it.first == 5 && !it.second })

        // Switching with open windows rearranges them for the new experience.
        h.send(OpenAppCommand("com.google.android.youtube"))
        h.send(OpenAppCommand("com.netflix.mediaclient"))
        h.send(OpenAppCommand("media:Interstellar"))
        assertTrue(h.send(SwitchModeCommand(AuraMode.IMAX_CINEMA)).success)
        val state = h.state()
        assertEquals(WorkspaceLayout.CINEMA_HERO, state.layout)
        assertEquals(3, state.windows.size)
        val hero = state.focusedWindow!!
        assertTrue(hero.pose.widthMeters >= 2.4f)
        assertEquals(42f, hero.pose.curveDeg, 0.01f)
        assertEquals(0f, hero.pose.azimuthDeg, 0.01f)
        assertEquals(AudioEqPreset.CINEMA_BASS, state.audio.eqPreset)
        assertEquals(5, state.hardware.dimmingLevel)
    }

    // ── 8. set_electrochromic_dimming ───────────────────────────────────────

    @Test
    fun electrochromicDimming_manualAutoAndValidation() = runTest {
        val h = Harness()
        assertTrue(h.send(SetElectrochromicDimmingCommand(level = 4)).success)
        assertEquals(4, h.state().hardware.dimmingLevel)
        assertFalse(h.state().hardware.autoDimming)
        assertEquals(4, h.dispatcher.dimmer.level)
        assertEquals(4, h.platform.dimmingValues.last().first)

        assertTrue(h.send(SetElectrochromicDimmingCommand(level = 0)).success)
        assertEquals(0, h.state().hardware.dimmingLevel)

        val invalid = h.send(SetElectrochromicDimmingCommand(level = 9))
        assertFalse(invalid.success)
        assertEquals(0, h.state().hardware.dimmingLevel)

        // Ambient sensor updates feed auto mode when enabled (10,000 lux -> level 4).
        h.dispatcher.dimmer.onAmbientLuxChanged(10_000f)
        val auto = h.send(SetElectrochromicDimmingCommand(auto = true))
        assertTrue(auto.success)
        assertEquals(4, h.state().hardware.dimmingLevel)
        assertTrue(h.state().hardware.autoDimming)
        assertTrue(h.platform.dimmingValues.last().second)

        // Manual level exits auto mode.
        assertTrue(h.send(SetElectrochromicDimmingCommand(level = 1)).success)
        assertEquals(1, h.state().hardware.dimmingLevel)
        assertFalse(h.state().hardware.autoDimming)

        assertTrue(h.send(SetElectrochromicDimmingCommand(auto = false)).success)
        assertEquals(1, h.state().hardware.dimmingLevel)

        val empty = h.send(SetElectrochromicDimmingCommand())
        assertFalse(empty.success)
    }

    // ── 9 & 10. set_refresh_rate / set_display_brightness ──────────────────

    @Test
    fun refreshRateAndBrightness_validateAndClamp() = runTest {
        val h = Harness()
        for (hz in listOf(120, 90, 72)) {
            assertTrue(h.send(SetRefreshRateCommand(hz)).success)
            assertEquals(hz, h.state().hardware.refreshRateHz)
        }
        assertEquals(listOf(120, 90, 72), h.platform.refreshRates)
        val badHz = h.send(SetRefreshRateCommand(144))
        assertFalse(badHz.success)
        assertEquals(72, h.state().hardware.refreshRateHz)

        assertTrue(h.send(SetDisplayBrightnessCommand(percent = 150)).success)
        assertEquals(100, h.state().hardware.brightnessPercent)
        assertTrue(h.send(SetDisplayBrightnessCommand(percent = 1)).success)
        assertEquals(5, h.state().hardware.brightnessPercent)
        assertTrue(h.send(SetDisplayBrightnessCommand(percent = 55)).success)
        assertEquals(55, h.state().hardware.brightnessPercent)
        assertEquals(listOf(100, 5, 55), h.platform.brightnessValues)
    }

    // ── 11. media_control ───────────────────────────────────────────────────

    @Test
    fun mediaControl_allActions() = runTest {
        val h = Harness()
        assertTrue(h.send(MediaControlCommand(MediaAction.TOGGLE)).success)
        assertTrue(h.state().media.isPlaying)
        assertEquals("toggle", h.state().media.lastAction)
        assertTrue(h.send(MediaControlCommand(MediaAction.PAUSE)).success)
        assertFalse(h.state().media.isPlaying)
        assertTrue(h.send(MediaControlCommand(MediaAction.PLAY)).success)
        assertTrue(h.state().media.isPlaying)

        assertTrue(h.send(MediaControlCommand(MediaAction.NEXT)).success)
        assertEquals(1, h.state().media.queueIndex)
        assertTrue(h.send(MediaControlCommand(MediaAction.SEEK_FORWARD, seconds = 30f)).success)
        assertEquals(30.0, h.state().media.positionSec, 0.001)
        assertTrue(h.send(MediaControlCommand(MediaAction.SEEK_BACK, seconds = 10f)).success)
        assertEquals(20.0, h.state().media.positionSec, 0.001)
        assertTrue(h.send(MediaControlCommand(MediaAction.SEEK_BACK, seconds = 999f)).success)
        assertEquals(0.0, h.state().media.positionSec, 0.001)
        assertTrue(h.send(MediaControlCommand(MediaAction.SEEK_FORWARD)).success)
        assertEquals(10.0, h.state().media.positionSec, 0.001)

        assertTrue(h.state().media.subtitlesEnabled)
        assertTrue(h.send(MediaControlCommand(MediaAction.TOGGLE_SUBTITLES)).success)
        assertFalse(h.state().media.subtitlesEnabled)
        assertTrue(h.state().media.ambientGlowEnabled)
        assertTrue(h.send(MediaControlCommand(MediaAction.TOGGLE_AMBIENT_GLOW)).success)
        assertFalse(h.state().media.ambientGlowEnabled)

        assertTrue(h.send(MediaControlCommand(MediaAction.TOGGLE)).success)
        assertFalse(h.state().media.isPlaying)
        assertTrue(h.send(MediaControlCommand(MediaAction.PREVIOUS)).success)
        assertEquals(0, h.state().media.queueIndex)
        assertEquals(0.0, h.state().media.positionSec, 0.001)
        assertEquals("previous", h.state().media.lastAction)
    }

    // ── 12. audio_control ───────────────────────────────────────────────────

    @Test
    fun audioControl_volumeMuteEqAndSpatialAnchoring() = runTest {
        val h = Harness()
        assertEquals(70, h.state().audio.volumePercent)
        assertEquals(AudioEqPreset.BOSE_SPATIAL, h.state().audio.eqPreset)

        assertTrue(h.send(AudioControlCommand(volumePercent = 85)).success)
        assertEquals(85, h.state().audio.volumePercent)
        assertEquals(85, h.dispatcher.audioRouter.volumePercent)
        assertTrue(h.send(AudioControlCommand(mute = true)).success)
        assertTrue(h.state().audio.muted)
        assertTrue(h.send(AudioControlCommand(eqPreset = AudioEqPreset.CINEMA_BASS)).success)
        assertEquals(AudioEqPreset.CINEMA_BASS, h.state().audio.eqPreset)
        assertEquals(AudioEqPreset.CINEMA_BASS, h.dispatcher.audioRouter.eqPreset)
        assertTrue(h.send(AudioControlCommand(spatialAnchorAudio = false)).success)
        assertFalse(h.state().audio.spatialAnchorAudio)
        assertTrue(h.send(AudioControlCommand(volumePercent = 200, mute = false)).success)
        assertEquals(100, h.state().audio.volumePercent)
        assertFalse(h.state().audio.muted)

        val empty = h.send(AudioControlCommand())
        assertFalse(empty.success)
        // All four Bose EQ profiles exist.
        for (preset in AudioEqPreset.entries) {
            assertTrue(h.send(AudioControlCommand(eqPreset = preset)).success)
            assertEquals(preset, h.state().audio.eqPreset)
            assertNotNull(h.dispatcher.audioRouter.let { com.bloodaura.workspace.BuiltinAudioProfiles.profile(preset) })
        }
    }

    // ── 13. launch_blood_xr_world ───────────────────────────────────────────

    @Test
    fun launchBloodXrWorld_dedupesAndTracksActiveWorld() = runTest {
        val h = Harness()
        val first = h.send(LaunchBloodXrWorldCommand(worldId = "blood-hunt", immersive = false))
        assertTrue(first.success)
        var state = h.state()
        val window = state.windows.single()
        assertEquals(WindowKind.BLOOD_XR_WORLD, window.kind)
        assertEquals("Blood Hunt", window.title)
        assertEquals("blood-hunt", window.worldId)
        assertFalse(window.immersive)
        assertEquals("blood-hunt", state.activeWorldId)
        assertEquals(Triple("blood-hunt", false, window.id), h.platform.launchedWorlds.last())

        // Relaunching focuses the same window with the new immersion mode.
        val second = h.send(LaunchBloodXrWorldCommand(worldId = "blood-hunt", immersive = true))
        assertTrue(second.success)
        state = h.state()
        assertEquals(1, state.windows.size)
        assertEquals(window.id, state.focusedWindowId)
        assertTrue(state.windows.single().immersive)
        assertEquals(Triple("blood-hunt", true, window.id), h.platform.launchedWorlds.last())

        val third = h.send(LaunchBloodXrWorldCommand(worldId = "veinshot", immersive = true))
        assertTrue(third.success)
        state = h.state()
        assertEquals(2, state.windows.size)
        val veinshot = state.windows.first { it.worldId == "veinshot" }
        assertTrue(veinshot.immersive)
        assertEquals("veinshot", state.activeWorldId)
        assertEquals(veinshot.id, state.focusedWindowId)

        // Unknown slugs are still launchable with a humanized title.
        assertTrue(h.send(LaunchBloodXrWorldCommand(worldId = "my-world")).success)
        assertEquals("My World", h.state().windows.last().title)

        assertFalse(h.send(LaunchBloodXrWorldCommand(worldId = "   ")).success)

        // Closing a world window hands active world back to the remaining world.
        h.send(CloseAppCommand(windowId = veinshot.id))
        assertEquals("my-world", h.state().activeWorldId)
        assertTrue(h.platform.closedWorlds.any { it.first == "veinshot" })
    }

    // ── 14. mutate_xr_scene ─────────────────────────────────────────────────

    @Test
    fun mutateXrScene_updatesAccentGridParticlesBackdrop() = runTest {
        val h = Harness()
        val result = h.send(
            MutateXrSceneCommand(
                accentColorHex = "ff00aa",
                gridIntensity = 0.7f,
                ambientParticles = false,
                backdrop = XrBackdrop.CRIMSON_NEBULA,
            ),
        )
        assertTrue(result.success)
        val scene = h.state().xrScene
        assertEquals("#FF00AA", scene.accentColorHex)
        assertEquals(0.7f, scene.gridIntensity, 0.001f)
        assertFalse(scene.ambientParticles)
        assertEquals(XrBackdrop.CRIMSON_NEBULA, scene.backdrop)
        assertEquals(scene, h.platform.mutatedScenes.last())
        assertTrue(result.summary.contains("#FF00AA"))

        val clamped = h.send(MutateXrSceneCommand(gridIntensity = 5f, backdrop = XrBackdrop.ORBITAL_RING))
        assertTrue(clamped.success)
        assertEquals(1f, h.state().xrScene.gridIntensity, 0.001f)
        assertEquals(XrBackdrop.ORBITAL_RING, h.state().xrScene.backdrop)
        assertEquals("#FF00AA", h.state().xrScene.accentColorHex)
        assertFalse(h.state().xrScene.ambientParticles)

        assertFalse(h.send(MutateXrSceneCommand(accentColorHex = "zzz")).success)
        assertEquals("#FF00AA", h.state().xrScene.accentColorHex)
        assertFalse(h.send(MutateXrSceneCommand()).success)
    }

    // ── 15. gaming_profile ──────────────────────────────────────────────────

    @Test
    fun gamingProfile_dpInPassthroughLowLatencyAndToggles() = runTest {
        val h = Harness()
        h.dispatcher.onDisplayPortSourceConnected(DpInSource("Steam Deck", DpInSourceKind.HANDHELD))
        assertTrue(h.state().hardware.dpInConnected)
        assertEquals("Steam Deck", h.state().hardware.dpInSourceName)
        assertEquals(8f, h.state().hardware.dpInLatencyMs, 0.01f)
        assertTrue(h.state().windows.isEmpty())

        val profile = h.send(
            GamingProfileCommand(
                dpInEnabled = true,
                lowLatencyMode = true,
                fpsOverlay = false,
                crosshairHud = true,
            ),
        )
        assertTrue(profile.success)
        var state = h.state()
        assertTrue(state.gaming.dpInEnabled)
        assertTrue(state.gaming.lowLatencyMode)
        assertFalse(state.gaming.fpsOverlay)
        assertTrue(state.gaming.crosshairHud)
        assertTrue(h.dispatcher.dpIn.state.value.lowLatencyMode)
        val dpWindow = state.windows.single()
        assertEquals(WindowKind.DP_IN_STREAM, dpWindow.kind)
        assertEquals("DP-In · Steam Deck", dpWindow.title)
        assertEquals(1.6f, dpWindow.pose.widthMeters, 0.001f)
        assertEquals(16f / 9f, dpWindow.pose.aspectRatio, 0.01f)
        assertEquals(dpWindow.id, h.dispatcher.dpIn.state.value.activeWindowId)
        assertEquals(120, h.dispatcher.dpIn.state.value.profile!!.refreshHz)
        assertEquals(2560, h.dispatcher.dpIn.state.value.profile!!.width)

        // Toggling other flags keeps the DP-In window alive.
        assertTrue(h.send(GamingProfileCommand(fpsOverlay = true)).success)
        assertEquals(1, h.state().windows.size)
        assertTrue(h.state().gaming.fpsOverlay)

        val disabled = h.send(GamingProfileCommand(dpInEnabled = false))
        assertTrue(disabled.success)
        state = h.state()
        assertFalse(state.gaming.dpInEnabled)
        assertTrue(state.windows.isEmpty())
        assertNull(h.dispatcher.dpIn.state.value.activeWindowId)
        assertFalse(h.send(GamingProfileCommand()).success)

        h.dispatcher.onDisplayPortSourceDisconnected()
        assertFalse(h.state().hardware.dpInConnected)
        assertNull(h.state().hardware.dpInSourceName)
    }

    // ── 16 & 17. set_voice_persona / start_voice_clone ─────────────────────

    @Test
    fun voicePersona_andCloneSessionBridgeToVoiceModule() = runTest {
        val voice = RecordingVoiceBridge()
        val h = Harness(voice)
        assertEquals(10, AuraLanguages.SUPPORTED.size)
        assertTrue(AuraLanguages.SUPPORTED.contains("en-GB"))

        val persona = h.send(
            SetVoicePersonaCommand(
                voiceId = "oscar",
                language = "fr",
                speechRate = 1.25f,
                spatialCaptions = false,
            ),
        )
        assertTrue(persona.success)
        val settings = h.state().voice
        assertEquals("oscar", settings.voiceId)
        assertEquals("fr", settings.language)
        assertEquals(1.25f, settings.speechRate, 0.001f)
        assertFalse(settings.spatialCaptions)
        assertEquals(Triple("oscar", "fr", 1.25f), voice.personaCalls.last())

        val invalidLanguage = h.send(SetVoicePersonaCommand(language = "xx"))
        assertFalse(invalidLanguage.success)
        assertEquals("fr", h.state().voice.language)

        val clampedRate = h.send(SetVoicePersonaCommand(voiceId = "amelia", speechRate = 5f))
        assertTrue(clampedRate.success)
        assertEquals(1.5f, h.state().voice.speechRate, 0.001f)
        assertEquals(1.5f, voice.personaCalls.last().third, 0.001f)

        assertFalse(h.send(SetVoicePersonaCommand()).success)

        voice.supportsVoiceCloning = false
        assertFalse(h.send(StartVoiceCloneCommand("Unavailable", "en")).success)
        assertNull(h.state().voiceClone)
        assertTrue(voice.cloneCalls.isEmpty())
        voice.supportsVoiceCloning = true

        h.tick(250)
        val clone = h.send(StartVoiceCloneCommand(voiceName = "My Custom Voice", language = "ja"))
        assertTrue(clone.success)
        val session = h.state().voiceClone!!
        assertEquals("My Custom Voice", session.voiceName)
        assertEquals("ja", session.language)
        assertEquals(6, session.durationSeconds)
        assertEquals(h.now, session.startedAtMillis)
        assertEquals("My Custom Voice" to "ja", voice.cloneCalls.last())
        assertTrue(clone.summary.contains("6-second"))

        assertFalse(h.send(StartVoiceCloneCommand(voiceName = "  ")).success)
        assertFalse(h.send(StartVoiceCloneCommand(voiceName = "X", language = "klingon")).success)
        assertEquals(listOf("My Custom Voice" to "ja"), voice.cloneCalls)
        assertNotNull(NeuVoiceCatalog.labelFor("amelia"))
        assertTrue(NeuVoiceCatalog.BUILT_IN.any { it.id == "haruka" })
    }

    // ── 18 & 19. snapshots ──────────────────────────────────────────────────

    @Test
    fun workspaceSnapshots_saveLoadAndRestoreEverything() = runTest {
        val h = Harness()
        h.send(OpenAppCommand("com.android.chrome"))
        h.send(OpenAppCommand("com.google.android.youtube"))
        h.send(SwitchModeCommand(AuraMode.IMAX_CINEMA))
        h.send(SetElectrochromicDimmingCommand(level = 4))
        h.send(SetRefreshRateCommand(120))
        h.send(CustomizeThemeCommand(preset = ThemePresetId.NEON_ARCADE, borderGlow = 0.5f, panelOpacity = 0.9f))
        h.send(AudioControlCommand(eqPreset = AudioEqPreset.CINEMA_BASS, volumePercent = 60))
        val chrome = h.state().windows.first { it.title == "Chrome" }
        h.send(MoveResizeWindowCommand(chrome.id, x = 1.2f, scale = 1.3f, curveDeg = 33f))

        h.tick(500)
        val save = h.send(SaveWorkspaceSnapshotCommand("  Writing Desk  "))
        assertTrue(save.success)
        assertEquals(listOf("Writing Desk"), h.state().snapshotNames)
        val savedWindows = h.state().windows
        val savedRevision = h.state().revision

        // Destroy the workspace.
        h.send(CloseAppCommand(closeAll = true))
        h.send(SwitchModeCommand(AuraMode.FOCUS_POD))
        h.send(SetElectrochromicDimmingCommand(level = 0))
        h.send(AudioControlCommand(eqPreset = AudioEqPreset.GAMING_FOOTSTEPS))
        h.send(CustomizeThemeCommand(preset = ThemePresetId.PURE_MINIMAL))
        assertTrue(h.state().windows.isEmpty())
        assertEquals(AuraMode.FOCUS_POD, h.state().mode)

        val load = h.send(LoadWorkspaceSnapshotCommand("writing desk"))
        assertTrue("load failed: ${load.summary}", load.success)
        val restored = h.state()
        assertEquals(AuraMode.IMAX_CINEMA, restored.mode)
        assertEquals(WorkspaceLayout.CINEMA_HERO, restored.layout)
        assertEquals(42f, restored.layoutCurvatureDeg, 0.001f)
        assertEquals(4, restored.hardware.dimmingLevel)
        assertEquals(120, restored.hardware.refreshRateHz)
        assertEquals(60, restored.audio.volumePercent)
        assertEquals(AudioEqPreset.CINEMA_BASS, restored.audio.eqPreset)
        assertEquals(ThemePresetId.NEON_ARCADE, restored.theme.id)
        assertEquals(0.5f, restored.theme.borderGlow, 0.001f)
        assertEquals(0.9f, restored.theme.panelOpacity, 0.001f)
        assertEquals("Writing Desk", restored.lastLoadedSnapshot)
        assertEquals(listOf("Writing Desk"), restored.snapshotNames)
        assertEquals(2, restored.windows.size)
        assertEquals(savedWindows.map { it.id }.toSet(), restored.windows.map { it.id }.toSet())
        val restoredChrome = restored.windows.first { it.id == chrome.id }
        assertEquals(1.2f, restoredChrome.pose.x, 0.001f)
        assertEquals(1.3f, restoredChrome.pose.scale, 0.001f)
        assertEquals(33f, restoredChrome.pose.curveDeg, 0.001f)
        // Five mutating commands after saving, plus the load itself.
        assertEquals(savedRevision + 6, restored.revision)
        assertEquals(4, h.dispatcher.dimmer.level)
        assertEquals(60, h.dispatcher.audioRouter.volumePercent)
        assertTrue(h.platform.stateReplacements.isNotEmpty())
        // JSON archive is standalone-exportable and re-importable.
        val json = h.dispatcher.snapshotStore.exportJson("Writing Desk")
        assertNotNull(json)
        assertTrue(json!!.contains("Writing Desk"))
        assertNotNull(AuraJson.decodeState(load.stateJson).windows.firstOrNull { it.id == chrome.id })

        assertFalse(h.send(LoadWorkspaceSnapshotCommand("missing")).success)
        assertFalse(h.send(SaveWorkspaceSnapshotCommand("   ")).success)
        assertFalse(h.send(LoadWorkspaceSnapshotCommand(" ")).success)
    }

    // ── 20. recenter_space ──────────────────────────────────────────────────

    @Test
    fun recenterSpace_preservesPinnedByDefault() = runTest {
        val h = Harness()
        for (pkg in listOf("com.android.chrome", "com.google.android.youtube", "com.google.android.gm", "com.android.calendar")) {
            h.send(OpenAppCommand(pkg))
        }
        val pinnedId = h.state().windows.first().id
        h.send(PinWindowCommand(pinnedId, AnchorMode.WORLD_6DOF))
        h.send(MoveResizeWindowCommand(pinnedId, x = 2.0f, y = 0f, z = 2.0f))
        val pinnedPose = h.state().windows.first { it.id == pinnedId }.pose
        assertEquals(2.0f, pinnedPose.x, 0.001f)

        h.tick(100)
        val withoutPinned = h.send(RecenterSpaceCommand(includePinned = false))
        assertTrue(withoutPinned.success)
        assertEquals(h.now, h.state().lastRecenterAtMillis)
        assertEquals(pinnedPose, h.state().windows.first { it.id == pinnedId }.pose)
        assertEquals(listOf(false), h.platform.recenterCalls)

        h.tick(100)
        val withPinned = h.send(RecenterSpaceCommand(includePinned = true))
        assertTrue(withPinned.success)
        assertEquals(listOf(false, true), h.platform.recenterCalls)
        val movedPinned = h.state().windows.first { it.id == pinnedId }.pose
        assertTrue("pinned panel should be re-seated", movedPinned != pinnedPose)
        assertTrue(h.state().windows.first { it.id == pinnedId }.pinned)
    }

    // ── 21. toggle_hand_rays ────────────────────────────────────────────────

    @Test
    fun toggleHandRays_updatesEngineAndPuckController() = runTest {
        val h = Harness()
        assertTrue(h.state().input.raysVisible)
        assertTrue(h.state().input.palmMenuHand == com.bloodaura.core.protocol.PalmMenuHand.LEFT)
        assertTrue(h.state().input.puckTouchpadMode == com.bloodaura.core.protocol.PuckTouchpadMode.TRACKPAD)

        val result = h.send(
            ToggleHandRaysCommand(
                raysVisible = false,
                palmMenuHand = com.bloodaura.core.protocol.PalmMenuHand.BOTH,
                puckTouchpadMode = com.bloodaura.core.protocol.PuckTouchpadMode.SCROLL_WHEEL,
            ),
        )
        assertTrue(result.success)
        val input = h.state().input
        assertFalse(input.raysVisible)
        assertEquals(com.bloodaura.core.protocol.PalmMenuHand.BOTH, input.palmMenuHand)
        assertEquals(com.bloodaura.core.protocol.PuckTouchpadMode.SCROLL_WHEEL, input.puckTouchpadMode)
        assertEquals(com.bloodaura.core.protocol.PalmMenuHand.BOTH, h.dispatcher.handGestures.config.palmMenuHand)
        assertEquals(
            com.bloodaura.core.protocol.PuckTouchpadMode.SCROLL_WHEEL,
            h.dispatcher.puckController.state.value.mode,
        )
        assertFalse(h.send(ToggleHandRaysCommand()).success)
    }

    // ── 22. customize_theme ─────────────────────────────────────────────────

    @Test
    fun customizeTheme_presetsGlowAndOpacity() = runTest {
        val h = Harness()
        assertEquals(ThemePresetId.BLOOD_CRIMSON, h.state().theme.id)
        assertEquals(0xFF3B5C, h.state().theme.primaryArgb.let { (it and 0xFFFFFFL).toInt() })

        val cyan = h.send(CustomizeThemeCommand(preset = ThemePresetId.PRISM_CYAN))
        assertTrue(cyan.success)
        assertEquals(ThemePresetId.PRISM_CYAN, h.state().theme.id)
        assertEquals("#38BDF8", h.state().theme.primaryHex)
        assertEquals("#A78BFA", h.state().theme.accentHex)
        assertEquals(0.85f, h.state().theme.borderGlow, 0.001f)
        assertEquals(0.72f, h.state().theme.panelOpacity, 0.001f)

        val tuned = h.send(CustomizeThemeCommand(borderGlow = 1.7f, panelOpacity = 0.05f))
        assertTrue(tuned.success)
        assertEquals(ThemePresetId.PRISM_CYAN, h.state().theme.id)
        assertEquals(1f, h.state().theme.borderGlow, 0.001f)
        assertEquals(0.4f, h.state().theme.panelOpacity, 0.001f)

        for (preset in ThemePresetId.entries) {
            assertTrue(h.send(CustomizeThemeCommand(preset = preset, borderGlow = 0.2f, panelOpacity = 0.5f)).success)
            assertEquals(preset, h.state().theme.id)
            assertEquals(0.2f, h.state().theme.borderGlow, 0.001f)
            assertEquals(0.5f, h.state().theme.panelOpacity, 0.001f)
            assertTrue(AuraThemePreset.isValidHex(h.state().theme.primaryHex))
        }
        assertFalse(h.send(CustomizeThemeCommand()).success)
    }

    // ── 23. list_open_windows ───────────────────────────────────────────────

    @Test
    fun listOpenWindows_reportsInventoryAndStateJson() = runTest {
        val h = Harness()
        h.send(OpenAppCommand("com.android.chrome"))
        h.send(OpenAppCommand("com.google.android.youtube"))
        val result = h.send(ListOpenWindowsCommand)
        assertTrue(result.success)
        assertTrue(result.summary.startsWith("2 open window(s)"))
        assertTrue(result.summary.contains("Chrome"))
        assertTrue(result.summary.contains("YouTube"))
        val decoded = AuraJson.decodeState(result.stateJson)
        assertEquals(2, decoded.windows.size)
        assertEquals(h.state().focusedWindowId, decoded.focusedWindowId)
        assertEquals(h.state().revision, decoded.revision)
        assertEquals(h.state(), decoded)
    }

    // ── 24. capture_spatial_moment ──────────────────────────────────────────

    @Test
    fun captureSpatialMoment_photoAndClip() = runTest {
        val h = Harness()
        h.send(OpenAppCommand("com.android.chrome"))
        h.send(OpenAppCommand("com.google.android.youtube"))
        val photo = h.send(CaptureSpatialMomentCommand(CaptureKind.PHOTO))
        assertTrue(photo.success)
        val capture = h.state().lastCapture!!
        assertEquals(CaptureKind.PHOTO, capture.kind)
        assertTrue(capture.cameraPrivacyLed)
        assertEquals(2, capture.includedWindowIds.size)
        assertEquals(2, h.state().windows.map { it.id }.toSet().intersect(capture.includedWindowIds.toSet()).size)
        assertTrue(photo.summary.contains("privacy LED on"))
        assertEquals(capture, h.platform.captures.last())

        h.tick(1_000)
        val clip = h.send(CaptureSpatialMomentCommand(CaptureKind.CLIP_15S))
        assertTrue(clip.success)
        assertEquals(CaptureKind.CLIP_15S, h.state().lastCapture!!.kind)
        assertTrue(clip.summary.contains("15s"))
        assertEquals(2, h.platform.captures.size)
    }

    // ── Failures are atomic ─────────────────────────────────────────────────

    @Test
    fun failedCommands_doNotMutateStateOrRevision() = runTest {
        val h = Harness()
        h.send(OpenAppCommand("com.android.chrome"))
        val before = h.state()
        val failures = listOf(
            SetElectrochromicDimmingCommand(level = 9),
            SetRefreshRateCommand(99),
            LaunchBloodXrWorldCommand("   "),
            MoveResizeWindowCommand("missing", x = 1f),
            PinWindowCommand("missing", AnchorMode.HEAD_HUD),
            CloseAppCommand(windowId = "missing"),
            FocusWindowCommand(titleMatch = "missing"),
            SetVoicePersonaCommand(language = "xx"),
            StartVoiceCloneCommand(voiceName = ""),
            LoadWorkspaceSnapshotCommand("missing"),
            MutateXrSceneCommand(accentColorHex = "#12"),
            SaveWorkspaceSnapshotCommand(""),
            CustomizeThemeCommand(),
            ToggleHandRaysCommand(),
            GamingProfileCommand(),
            AudioControlCommand(),
            OpenAppCommand(" "),
        )
        for (command in failures) {
            val result = h.send(command)
            assertFalse("${command.name} should fail", result.success)
            assertEquals(before, h.state())
            assertEquals(before.revision, h.state().revision)
        }
    }

    // ── Protocol codec ──────────────────────────────────────────────────────

    private fun sampleCommands(): List<AuraCommand> = listOf(
        OpenAppCommand("com.android.chrome", WindowKind.ANDROID_APP, WindowSlot.LEFT, 0.8f, 1.6f, 20f),
        CloseAppCommand("win-1", "Chrome", false),
        FocusWindowCommand("win-2", null),
        ArrangeWorkspaceCommand(WorkspaceLayout.PANORAMIC_ARC, 2.4f, 30f),
        MoveResizeWindowCommand("win-1", 0.5f, 0.1f, 2.2f, 1.1f, 25f),
        PinWindowCommand("win-1", AnchorMode.WORLD_6DOF),
        SwitchModeCommand(AuraMode.IMAX_CINEMA),
        SetElectrochromicDimmingCommand(level = 4),
        SetRefreshRateCommand(120),
        SetDisplayBrightnessCommand(75),
        MediaControlCommand(MediaAction.SEEK_FORWARD, 15f),
        AudioControlCommand(80, false, AudioEqPreset.CINEMA_BASS, true),
        LaunchBloodXrWorldCommand("aura-hub", true),
        MutateXrSceneCommand("#38BDF8", 0.5f, true, XrBackdrop.CYBER_DECK),
        GamingProfileCommand(true, true, false, true),
        SetVoicePersonaCommand("oscar", "en-GB", 1.1f, true),
        StartVoiceCloneCommand("Nova", "de"),
        SaveWorkspaceSnapshotCommand("Desk"),
        LoadWorkspaceSnapshotCommand("Desk"),
        RecenterSpaceCommand(includePinned = true),
        ToggleHandRaysCommand(false, com.bloodaura.core.protocol.PalmMenuHand.RIGHT, com.bloodaura.core.protocol.PuckTouchpadMode.LASER_POINTER),
        CustomizeThemeCommand(ThemePresetId.OBSIDIAN_GOLD, 0.6f, 0.8f),
        ListOpenWindowsCommand,
        CaptureSpatialMomentCommand(CaptureKind.CLIP_15S),
    )

    @Test
    fun codec_roundTripsAllTwentyFourCommands() {
        val commands = sampleCommands()
        assertEquals(24, commands.size)
        assertEquals(24, AuraCommandCatalog.NAMES.size)
        assertEquals(AuraCommandCatalog.NAMES.toSet(), commands.map { it.name }.toSet())
        assertEquals(AuraCommandCatalog.NAMES.size, AuraCommandCatalog.NAMES.toSet().size)
        assertEquals(5, AuraCommandCatalog.MODES.size)
        assertEquals(6, AuraCommandCatalog.LAYOUTS.size)

        for (command in commands) {
            val encoded = AuraProtocolCodec.encode(command)
            val decoded = AuraProtocolCodec.decode(encoded)
            assertEquals("codec mismatch for ${command.name}: $encoded", command, decoded)
            assertTrue(AuraProtocolCodec.isKnownCommand(command.name))
            val params = AuraProtocolCodec.parametersOf(command)
            assertNotNull(params)
        }
    }

    @Test
    fun codec_parsesWireEnvelopesAndOpenAiFunctionCalls() {
        val pin = AuraProtocolCodec.decode(
            """{"name":"pin_window","parameters":{"windowId":"w1","anchorMode":"body_follow"}}""",
        )
        assertEquals(PinWindowCommand("w1", AnchorMode.BODY_FOLLOW), pin)

        val arrange = AuraProtocolCodec.decode(
            """{"name":"arrange_workspace","parameters":{"layout":"cinema_hero","radiusMeters":3.0,"curvatureDeg":42}}""",
        )
        assertEquals(ArrangeWorkspaceCommand(WorkspaceLayout.CINEMA_HERO, 3.0f, 42f), arrange)

        val dimming = AuraProtocolCodec.decode(
            """{"name":"set_electrochromic_dimming","parameters":{"auto":true}}""",
        )
        assertEquals(SetElectrochromicDimmingCommand(auto = true), dimming)

        val open = AuraProtocolCodec.decode(
            """{"name":"open_app","parameters":{"target":"dp_in","kind":"dp_in_stream","slot":"right","widthMeters":1.8}}""",
        )
        assertEquals(
            OpenAppCommand("dp_in", WindowKind.DP_IN_STREAM, WindowSlot.RIGHT, 1.8f, null, null),
            open,
        )

        val list = AuraProtocolCodec.decode("""{"name":"list_open_windows","parameters":{}}""")
        assertEquals(ListOpenWindowsCommand, list)

        // OpenAI tool-call style envelope with stringified arguments.
        val fnCall = AuraProtocolCodec.decode(
            """{"function":{"name":"switch_mode","arguments":"{\"mode\":\"imax_cinema\"}"}}""",
        )
        assertEquals(SwitchModeCommand(AuraMode.IMAX_CINEMA), fnCall)

        // Wrapped command envelope and plain parameters.
        val wrapped = AuraProtocolCodec.decode(
            """{"command":{"name":"set_refresh_rate","parameters":{"hz":120}}}""",
        )
        assertEquals(SetRefreshRateCommand(120), wrapped)

        // Unknown or malformed payloads fail softly.
        assertNull(AuraProtocolCodec.decodeOrNull("""{"name":"does_not_exist","parameters":{}}"""))
        assertNull(AuraProtocolCodec.decodeOrNull("not json at all"))
        assertNull(AuraProtocolCodec.decodeOrNull("""{"name":"open_app","parameters":{}}"""))
        // Defaults omitted on encode.
        val encoded = AuraProtocolCodec.parametersOf(CloseAppCommand(windowId = "w2"))
        assertTrue(encoded.containsKey("windowId"))
        assertFalse(encoded.containsKey("closeAll"))
    }

    @Test
    fun catalog_exposesAllFiveModesAndWebApps() {
        assertEquals(
            listOf("command_center", "imax_cinema", "hyper_gaming", "focus_pod", "spatial_party"),
            AuraCommandCatalog.MODES.map { it.wire },
        )
        assertEquals(
            listOf("panoramic_arc", "cinema_hero", "tiered_wall", "carousel_ring", "gaming_cockpit", "stacked_focus"),
            AuraCommandCatalog.LAYOUTS.map { it.wire },
        )
        assertEquals(12, com.bloodaura.core.protocol.BloodXrCatalog.WORLDS.size)
        assertTrue(WebAppCatalog.ENTRIES.any { it.label == "YouTube" })
        assertEquals("Aura Hub", com.bloodaura.core.protocol.BloodXrCatalog.titleFor("aura-hub"))
        assertEquals("Hold My Beer", com.bloodaura.core.protocol.BloodXrCatalog.titleFor("hold-my-beer"))
    }
}

/** Small helper so tests can verify the four Bose EQ profiles exist. */
object BuiltinAudioProfiles {
    fun profile(preset: AudioEqPreset) = com.bloodaura.core.hardware.SpatialAudioRouter.profileFor(preset)
}
