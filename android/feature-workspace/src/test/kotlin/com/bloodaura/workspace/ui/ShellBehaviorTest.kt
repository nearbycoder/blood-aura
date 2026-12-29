package com.bloodaura.workspace.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.xr.WorldStatus
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.PalmMenuHand
import com.bloodaura.core.protocol.PuckTouchpadMode
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.ThemePresetId
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WorkspaceLayout
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.core.voice.VoiceTelemetry
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** Uses the shell the way a person would and checks what really happened to the workspace. */
class ShellBehaviorTest : ShellHarness() {
    private fun openThree() = run(
        OpenAppCommand("com.android.chrome", WindowKind.ANDROID_APP),
        OpenAppCommand("https://github.com", WindowKind.WEB_PANEL),
        OpenAppCommand("media:cinema", WindowKind.MEDIA_PLAYER),
    )

    private fun tap(label: String) = rule.onNodeWithContentDescription(label).performClick()
    private fun window(title: String) = state.windows.first { it.title == title }
    private fun gone(tag: String) = rule.onAllNodes(hasTestTag(tag)).assertCountEquals(0)
    private fun back() = rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
    private fun settings(page: SettingsPage) {
        tap("Settings")
        rule.onNode(hasText(page.label).and(isSelectable())).performClick()
    }
    private fun slide(label: String, to: Float) = rule.onNodeWithContentDescription(label).performSemanticsAction(SemanticsActions.SetProgress) { it(to) }

    @Test fun openingAnAppFromTheLauncher() {
        show()
        rule.onNodeWithText("Open something").performClick()
        rule.onNodeWithContentDescription("Search apps, sites and worlds").performTextInput("spot")
        rule.onAllNodes(hasText("Spotify").and(hasAnyAncestor(hasTestTag("launcher"))))[0].performClick()
        rule.waitForIdle()
        gone("launcher")
        assertEquals("Spotify", state.focusedWindow?.title)
        // Android reports it could not start here, and that is not hidden.
        rule.onNodeWithTag("toast").assertExists()
    }

    @Test fun reopenASavedSpaceFromTheEmptyRoom() {
        run(
            LaunchBloodXrWorldCommand("aura-solar"),
            SaveWorkspaceSnapshotCommand("Orbit"),
            LaunchBloodXrWorldCommand("aura-beats"),
            SaveWorkspaceSnapshotCommand("Studio"),
            CloseAppCommand(closeAll = true),
        )
        show()
        rule.onNodeWithText("Open something").assertExists()
        rule.onNodeWithText("Open Studio").assertExists()
        auditControls("Recent spaces")
        rule.onNodeWithText("Open Orbit").performClick()
        rule.waitUntil(timeoutMillis = 5_000) { state.lastLoadedSnapshot == "Orbit" }
        rule.waitForIdle()
        assertEquals(listOf("aura-solar"), state.windows.map { it.worldId })
        rule.onNodeWithText("Open Studio").assertDoesNotExist()
    }

    @Test fun modesSwitchFromTheDock() {
        openThree(); show()
        AuraMode.entries.reversed().forEach { mode ->
            tap("${mode.shortLabel}: ${mode.label}")
            rule.waitForIdle()
            assertEquals(mode, state.mode)
            rule.onNodeWithContentDescription("${mode.shortLabel}: ${mode.label}").assertIsSelected()
        }
    }

    @Test fun parkAndBringBack() {
        openThree(); show()
        tap("Park Cinema")
        rule.waitForIdle()
        assertTrue(window("Cinema").minimized)
        rule.onNode(hasText("Cinema").and(hasAnyAncestor(hasTestTag("shelf")))).performClick()
        rule.waitForIdle()
        assertFalse(window("Cinema").minimized)
        assertEquals("Cinema", state.focusedWindow?.title)
    }

    @Test fun aLongShelfOnlyCreatesVisibleEntriesAndCanReachTheLastParkedWindow() {
        run(*Array(48) { OpenAppCommand("media:Panel $it", WindowKind.MEDIA_PLAYER) })
        runBlocking { state.windows.forEach { bus.minimizeWindow(it.id) } }
        assertEquals(48, state.windows.size)
        val last = state.windows.last()
        show()
        val lastItem = hasText(last.title).and(hasAnyAncestor(hasTestTag("shelf")))
        rule.onNode(lastItem).assertDoesNotExist()
        rule.onNodeWithTag("shelf").performScrollToIndex(state.windows.lastIndex)
        rule.onNode(lastItem).performClick()
        rule.waitForIdle()
        assertEquals(last.id, state.focusedWindowId)
        assertFalse(state.focusedWindow!!.minimized)
    }

    @Test fun parkingByWristFlickShowsUpToo() {
        openThree()
        run(SaveWorkspaceSnapshotCommand("Desk"))
        show()
        runBlocking { state.windows.forEach { bus.minimizeWindow(it.id) } }
        assertEquals(emptyList<String>(), state.windows.filter { !it.minimized }.map { it.title })
        assertNull(state.focusedWindowId)
        rule.onNodeWithText("Everything is parked").assertExists()
        rule.onNodeWithText("Open Desk").assertDoesNotExist()
        rule.onNodeWithText("3 open, 3 parked").assertExists()
        rule.onNodeWithTag("shelf").assertExists()
    }

    @Test fun closingAndFocusingWindows() {
        openThree(); show()
        tap("Chrome")
        rule.waitForIdle()
        assertEquals("Chrome", state.focusedWindow?.title)
        tap("Close Chrome")
        rule.waitForIdle()
        assertTrue(state.windows.none { it.title == "Chrome" })
        assertEquals(2, state.windows.size)
    }

    @Test fun draggingMovesTheWindowInTheRoom() {
        openThree(); show()
        val focused = state.focusedWindow!!
        rule.onNodeWithTag("window:${focused.id}").performTouchInput {
            down(Offset(120f, 28f))
            repeat(10) { moveBy(Offset(-40f, 0f)) }
            up()
        }
        rule.waitForIdle()
        assertTrue("moved left: ${focused.pose.x} to ${state.focusedWindow!!.pose.x}", state.focusedWindow!!.pose.x < focused.pose.x - 0.1f)
    }

    @Test fun draggingASideWindowOntoTheMainOneFocusesIt() {
        openThree(); show()
        val chrome = window("Chrome")
        val from = rule.onNodeWithTag("window:${chrome.id}").fetchSemanticsNode().boundsInRoot.center
        val to = rule.onNodeWithTag("window:${state.focusedWindowId}").fetchSemanticsNode().boundsInRoot.center
        rule.onNodeWithTag("window:${chrome.id}").performTouchInput {
            down(center)
            repeat(10) { moveBy((to - from) / 10f) }
            up()
        }
        rule.waitForIdle()
        assertEquals(chrome.id, state.focusedWindowId)
    }

    @Test fun adjustingSizeCurveAndAnchor() {
        openThree(); show()
        tap("Adjust size and position")
        slide("Size", 1.5f); slide("Curve", 40f); tap("Follows me")
        rule.waitForIdle()
        val window = state.focusedWindow!!
        assertEquals(1.5f, window.pose.scale, 0.02f)
        assertEquals(40f, window.pose.curveDeg, 0.5f)
        assertEquals(AnchorMode.BODY_FOLLOW, window.anchorMode)
    }

    @Test fun displaySoundAndControlSettingsTakeEffect() {
        show()
        settings(SettingsPage.DISPLAY)
        slide("Brightness", 40f); tap("Dark"); tap("120 Hz")
        settings2(SettingsPage.SOUND)
        slide("Volume", 25f); rule.onNodeWithText("Mute").performClick(); tap(AudioEqPreset.entries.last().label)
        settings2(SettingsPage.CONTROL)
        rule.onNodeWithText("Show hand rays").performClick(); tap("Either hand"); tap(PuckTouchpadMode.entries.last().label)
        rule.waitForIdle()
        assertEquals(40, state.hardware.brightnessPercent)
        assertEquals(4, state.hardware.dimmingLevel)
        assertEquals(120, state.hardware.refreshRateHz)
        assertEquals(25, state.audio.volumePercent)
        assertTrue(state.audio.muted)
        assertEquals(AudioEqPreset.entries.last(), state.audio.eqPreset)
        assertFalse(state.input.raysVisible)
        assertEquals(PalmMenuHand.BOTH, state.input.palmMenuHand)
        assertEquals(PuckTouchpadMode.entries.last(), state.input.puckTouchpadMode)
    }

    private fun settings2(page: SettingsPage) = rule.onNode(hasText(page.label).and(isSelectable())).performClick()

    @Test fun lookAndSpaceSettingsTakeEffect() {
        openThree(); show()
        settings(SettingsPage.LOOK)
        rule.onNodeWithText(ThemePresetId.PRISM_CYAN.label).performClick()
        slide("Edge glow", 0.2f)
        settings2(SettingsPage.SPACE)
        rule.onNodeWithText(WorkspaceLayout.TIERED_WALL.label).performClick()
        rule.waitForIdle()
        slide("Distance", 3f)
        rule.waitForIdle()
        assertEquals(ThemePresetId.PRISM_CYAN, state.theme.id)
        assertEquals(0.2f, state.theme.borderGlow, 0.02f)
        assertEquals(WorkspaceLayout.TIERED_WALL, state.layout)
        assertEquals(3f, state.layoutRadiusMeters, 0.05f)
    }

    @Test fun savingAndReopeningASpace() {
        openThree(); show()
        settings(SettingsPage.SPACE)
        rule.onNodeWithContentDescription("Name this space").performScrollTo().performTextInput("Desk")
        rule.onNodeWithText("Save").performClick()
        rule.waitUntil(timeoutMillis = 5_000) { state.snapshotNames == listOf("Desk") }
        rule.waitForIdle()
        assertEquals(listOf("Desk"), state.snapshotNames)
        run(com.bloodaura.core.protocol.CloseAppCommand(closeAll = true))
        rule.onNodeWithContentDescription("Open Desk").performScrollTo().performClick()
        rule.waitUntil(timeoutMillis = 5_000) { state.lastLoadedSnapshot == "Desk" }
        rule.waitForIdle()
        assertEquals(3, state.windows.size)
    }

    @Test fun removingASavedSpaceRequiresConfirmationAndKeepsTheLiveWindows() {
        openThree()
        run(SaveWorkspaceSnapshotCommand("Desk"))
        show()
        settings(SettingsPage.SPACE)
        fun remove() = rule.onNodeWithContentDescription("Delete Desk").performScrollTo().performClick()

        remove()
        assertEquals(listOf("Desk"), state.snapshotNames)
        rule.onNodeWithText("Cancel").performScrollTo().performClick()
        assertEquals(listOf("Desk"), state.snapshotNames)
        remove()
        rule.onNodeWithText("Delete").performScrollTo().performClick()
        rule.waitUntil(timeoutMillis = 5_000) { state.snapshotNames.isEmpty() }
        assertEquals(3, state.windows.size)
        rule.onNodeWithContentDescription("Open Desk").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w640dp-h360dp-mdpi")
    fun compactSavedSpaceConfirmationIsVisibleAndBackCancelsIt() {
        run(SaveWorkspaceSnapshotCommand("Sunday studio"))
        show()
        settings(SettingsPage.SPACE)
        rule.onNodeWithContentDescription("Delete Sunday studio").performScrollTo().performClick()
        rule.onNodeWithText("Delete").assertIsDisplayed()
        rule.onNodeWithText("Cancel").assertIsDisplayed()
        auditControls("Delete a saved space")
        back()
        rule.onNodeWithText("Delete").assertDoesNotExist()
        rule.onNodeWithContentDescription("Open Sunday studio").assertExists()
        assertEquals(listOf("Sunday studio"), state.snapshotNames)
    }

    @Test fun reusingASavedSpaceNameAsksBeforeReplacingTheOriginal() {
        openThree()
        run(SaveWorkspaceSnapshotCommand("Desk"), CloseAppCommand(closeAll = true))
        show()
        settings(SettingsPage.SPACE)
        val field = rule.onNodeWithContentDescription("Name this space")
        field.performScrollTo().performTextInput("desk")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Cancel").performScrollTo().performClick()
        assertEquals(3, bus.snapshotStore.load("Desk")!!.state.windows.size)
        rule.onNodeWithText("Save").performScrollTo().performClick()
        rule.onNodeWithText("Replace").performScrollTo().performClick()
        rule.waitUntil(timeoutMillis = 5_000) { state.snapshotNames == listOf("desk") }
        assertTrue(bus.snapshotStore.load("Desk")!!.state.windows.isEmpty())
    }

    @Test fun backClosesWhatIsOpenBeforeLeaving() {
        show()
        listOf("Apps" to "launcher", "Settings" to "settings", "Quick wheel" to "wheel").forEach { (button, tag) ->
            tap(button)
            rule.onNodeWithTag(tag).assertExists()
            back()
            rule.waitForIdle()
            gone(tag)
            assertFalse(rule.activity.isFinishing)
        }
        back()
        assertTrue(rule.activity.isFinishing)
    }

    @Test fun tappingOutsideClosesButInsideDoesNot() {
        show()
        tap("Settings")
        rule.onNodeWithTag("settings").performTouchInput { click(Offset(width - 60f, height - 60f)) }
        rule.onNodeWithTag("settings").assertExists()
        rule.onNodeWithTag("scrim").performTouchInput { click(Offset(20f, 400f)) }
        rule.waitForIdle()
        gone("settings")
    }

    @Test fun theShellIsOutOfReachWhileSomethingIsOpen() {
        openThree(); show()
        tap("Apps")
        rule.onAllNodesWithContentDescription("Park Cinema").assertCountEquals(0)
        rule.onAllNodesWithContentDescription("Quick wheel").assertCountEquals(0)
    }

    @Test fun turningAPalmOpensTheWheelAndTurningAwayClosesIt() {
        val palm = MutableSharedFlow<Boolean>(extraBufferCapacity = 4)
        show(palm = palm)
        rule.waitForIdle()
        palm.tryEmit(true); rule.waitForIdle()
        rule.onNodeWithTag("wheel").assertExists()
        palm.tryEmit(false); rule.waitForIdle()
        gone("wheel")
        // A palm turning away must not close something it did not open.
        tap("Settings"); palm.tryEmit(true); palm.tryEmit(false); rule.waitForIdle()
        rule.onNodeWithTag("settings").assertExists()
    }

    @Test fun theWheelActsOnTheSliceYouPoint() {
        show()
        tap("Quick wheel")
        // Mute sits at nine o'clock.
        rule.onNodeWithTag("wheel").performTouchInput { click(Offset(center.x - 230f * 0.68f, center.y)) }
        rule.waitForIdle()
        assertTrue(state.audio.muted)
        gone("wheel")
        tap("Quick wheel"); tap("Unmute"); rule.waitForIdle()
        assertFalse(state.audio.muted)
    }

    @Test fun oneVoiceButtonDoesTheRightThingInEveryState() {
        val voice = ScriptedVoice()
        show(voice)
        listOf(VoiceState.IDLE to "start", VoiceState.LISTENING to "stop", VoiceState.SPEAKING to "barge", VoiceState.ERROR to "start").forEach { (now, call) ->
            voice.telemetry.value = VoiceTelemetry(now, authConnected = true)
            rule.waitForIdle()
            tap("Voice")
            assertEquals("$now", call, voice.calls.last())
        }
    }

    @Test fun signingInLeadsToTheAccountPage() {
        show(ScriptedVoice(VoiceTelemetry()), voicePanel = { controls -> androidx.compose.material3.Text("ACCOUNT"); controls() })
        rule.onNodeWithText("Connect ChatGPT").performClick()
        rule.onNodeWithText("ACCOUNT").assertExists()
        rule.onNodeWithText("How it talks").assertExists()
    }

    @Test fun captionsCanBeTurnedOffButProblemsStillShow() {
        val voice = ScriptedVoice(VoiceTelemetry(VoiceState.SPEAKING, assistantCaption = "Hello there", authConnected = true))
        show(voice)
        rule.onNodeWithTag("captions").assertExists()
        settings(SettingsPage.VOICE)
        rule.onNodeWithText("Captions").performClick()
        back(); rule.waitForIdle()
        gone("captions")
        voice.telemetry.value = VoiceTelemetry(VoiceState.ERROR, assistantCaption = "The microphone is off", authConnected = true)
        rule.waitForIdle()
        rule.onNodeWithText("The microphone is off").assertExists()
    }

    @Test fun changingSpeedKeepsAVoiceTheEngineSwitchedByItself() {
        val voice = ScriptedVoice(VoiceTelemetry(activeVoiceId = "cloned_me", authConnected = true))
        bus.attachVoiceBridge(voice)
        show(voice)
        settings(SettingsPage.VOICE)
        slide("Speed", 1.25f)
        rule.waitForIdle()
        assertEquals("voice:cloned_me", voice.calls.last())
        assertEquals(1.25f, state.voice.speechRate, 0.02f)
    }

    @Test fun noVoiceEngineMeansNoVoiceButton() {
        show(voice = null)
        rule.onAllNodesWithContentDescription("Voice").assertCountEquals(0)
        rule.onAllNodes(hasText("Connect ChatGPT")).assertCountEquals(0)
    }

    @Test fun watchAndPlayControlsReachTheWorkspace() {
        openThree()
        run(SwitchModeCommand(AuraMode.IMAX_CINEMA))
        show()
        val playing = state.media.isPlaying
        val subtitles = state.media.subtitlesEnabled
        tap(if (playing) "Pause" else "Play"); rule.onNodeWithText("Subtitles").performClick()
        rule.waitForIdle()
        assertEquals(!playing, state.media.isPlaying)
        assertEquals(!subtitles, state.media.subtitlesEnabled)
        tap("Play: ${AuraMode.HYPER_GAMING.label}"); rule.waitForIdle()
        rule.onNodeWithText("No controller").assertExists()
        val crosshair = state.gaming.crosshairHud
        rule.onNodeWithText("Crosshair").performClick(); rule.waitForIdle()
        assertEquals(!crosshair, state.gaming.crosshairHud)
        rule.onAllNodes(hasTestTag("crosshair")).assertCountEquals(if (crosshair) 0 else 1)
    }

    @Test fun worldsRunInTheirWindowsAndOnlyTheOneInFrontTakesTouches() {
        run(LaunchBloodXrWorldCommand("aura-solar"), LaunchBloodXrWorldCommand("aura-zen"))
        show()
        rule.waitForIdle()
        assertEquals(mapOf("aura-solar" to false, "aura-zen" to true), worlds.opened.associate { it.worldId to it.touchable })
        assertEquals(state.windows.associate { it.worldId to it.id }, worlds.opened.associate { it.worldId to it.windowId })
        rule.onAllNodes(hasTestTag("world")).assertCountEquals(2)
        auditControls("world window")
        tap("Back to the start")
        assertEquals(listOf("recenter"), worlds.opened.single { it.touchable }.calls)
    }

    @Test fun overlaysPauseBothWorldsAndDismissWithoutReopeningThem() {
        run(LaunchBloodXrWorldCommand("aura-solar"), LaunchBloodXrWorldCommand("aura-zen"))
        show()
        rule.waitForIdle()
        val original = worlds.opened.toList()
        assertEquals(2, original.size)
        for (label in listOf("Settings", "Apps", "Quick wheel")) {
            assertTrue(original.none { it.pausedByOverlay })
            tap(label)
            rule.waitForIdle()
            assertTrue(label, original.all { it.pausedByOverlay })
            back()
            rule.waitForIdle()
            assertEquals(original, worlds.opened)
            assertTrue(label, original.none { it.pausedByOverlay })
            rule.onAllNodes(hasTestTag("world")).assertCountEquals(2)
        }
    }

    @Test fun steppingIntoAWorldAndBack() {
        run(LaunchBloodXrWorldCommand("aura-zen"))
        show()
        rule.onNodeWithText("Step inside").performClick()
        rule.waitForIdle()
        assertTrue(state.windows.single().immersive)
        rule.onNodeWithTag("entered").assertExists()
        rule.onAllNodes(hasTestTag("dock")).assertCountEquals(0)
        auditControls("inside a world")
        rule.onNodeWithText("Touch things with one finger", substring = true).assertExists()
        shot("14-inside-world")

        val inside = worlds.opened.last()
        tap("Back to the start"); tap("Look around by turning the device")
        rule.waitForIdle()
        assertEquals(listOf("tilt:false", "recenter", "tilt:true"), inside.calls)
        rule.mainClock.advanceTimeBy(7000)
        rule.onAllNodes(hasText("Touch things with one finger", substring = true)).assertCountEquals(0)

        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertFalse(state.windows.single().immersive)
        rule.onNodeWithTag("dock").assertExists()
        rule.onNodeWithText("Step inside").assertExists()
    }

    @Test fun aWorldAroundThePersonLeavesItsWindowWithAWayOut() {
        run(LaunchBloodXrWorldCommand("aura-zen", immersive = true))
        worlds.surrounding.value = state.windows.single().id
        show()
        rule.onAllNodes(hasTestTag("entered")).assertCountEquals(0)
        rule.onAllNodes(hasTestTag("world")).assertCountEquals(0)
        rule.onNodeWithText("You’re inside Aura Zen").assertExists()
        shot("14-around")
        // It couldn't stay on the glasses, so the screen takes over.
        worlds.surrounding.value = null
        rule.waitForIdle()
        rule.onNodeWithTag("entered").assertExists()
        worlds.surrounding.value = state.windows.single().id
        rule.waitForIdle()
        rule.onNodeWithText("Leave").performClick(); rule.waitForIdle()
        assertFalse(state.windows.single().immersive)
    }

    @Test fun particlesAreOfferedOnlyWhereThereAreSome() {
        run(LaunchBloodXrWorldCommand("aura-hub"))
        show()
        val before = state.xrScene.ambientParticles
        rule.onNodeWithText("Particles").performClick(); rule.waitForIdle()
        assertEquals(!before, state.xrScene.ambientParticles)
        run(LaunchBloodXrWorldCommand("aura-earth"))
        rule.waitForIdle()
        rule.onAllNodes(hasText("Particles")).assertCountEquals(0)
    }

    @Test fun aWorldThatStoppedCanBeStartedAgain() {
        run(LaunchBloodXrWorldCommand("aura-beats"))
        show()
        val world = worlds.opened.single()
        world.status.value = WorldStatus.STARTING
        rule.waitForIdle()
        rule.onAllNodes(hasText("stopped working", substring = true)).assertCountEquals(0)
        world.status.value = WorldStatus.FAILED
        rule.waitForIdle()
        rule.onNodeWithText("Aura Beats stopped working").assertExists()
        shot("14-world-stopped")
        rule.onNodeWithText("Start again").performClick()
        assertEquals(listOf("restart"), world.calls)
    }

    @Test fun aWorldTheAppDoesNotHaveSaysSo() {
        run(LaunchBloodXrWorldCommand("blood-hunt", immersive = true))
        show()
        rule.onNodeWithText("Blood Hunt isn’t part of this app").assertExists()
        rule.onAllNodes(hasText("Step inside")).assertCountEquals(0)
        rule.onAllNodes(hasTestTag("entered")).assertCountEquals(0)
        assertTrue(worlds.opened.isEmpty())
        shot("14-world-absent")
    }

    @Test fun worldsAreNotOfferedWhereTheyCannotBeShown() {
        run(LaunchBloodXrWorldCommand("aura-zen"))
        show(worlds = null)
        rule.onNodeWithText("This device can’t show 3D worlds").assertExists()
        rule.onAllNodes(hasText("Step inside")).assertCountEquals(0)
        tap("Apps")
        rule.onAllNodes(hasText("Worlds").and(isSelectable())).assertCountEquals(0)
    }

    @Test fun exitAsksTheApp() {
        var left = false
        show(onExit = { left = true })
        tap("Settings")
        rule.onNodeWithText("Exit Blood Aura").performClick()
        assertTrue(left)
    }

    @Test fun messagesGoAwayByThemselves() {
        openThree(); show()
        tap("Quick wheel"); tap("Recenter")
        rule.waitForIdle()
        rule.onNodeWithTag("toast").assertExists()
        rule.mainClock.advanceTimeBy(4000)
        gone("toast")
        assertNull(state.windows.firstOrNull { it.minimized })
    }
}
