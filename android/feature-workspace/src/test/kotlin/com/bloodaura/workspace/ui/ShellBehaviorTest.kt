package com.bloodaura.workspace.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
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

    @Test fun parkingByWristFlickShowsUpToo() {
        openThree(); show()
        runBlocking { state.windows.forEach { bus.minimizeWindow(it.id) } }
        assertEquals(emptyList<String>(), state.windows.filter { !it.minimized }.map { it.title })
        assertNull(state.focusedWindowId)
        rule.onNodeWithText("Everything is parked").assertExists()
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
        rule.waitForIdle()
        assertEquals(listOf("Desk"), state.snapshotNames)
        run(com.bloodaura.core.protocol.CloseAppCommand(closeAll = true))
        rule.onNodeWithContentDescription("Open Desk").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(3, state.windows.size)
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
        rule.onNodeWithText("Sign in for voice").performClick()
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
        rule.onAllNodes(hasText("Sign in for voice")).assertCountEquals(0)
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

    @Test fun steppingIntoAWorld() {
        run(LaunchBloodXrWorldCommand("blood-hunt"))
        show()
        rule.onNodeWithText("Step inside").performClick()
        rule.waitForIdle()
        assertTrue(state.windows.single().immersive)
    }

    @Test fun worldsAreNotOfferedAsRoomsWhenTheyCannotBeDrawn() {
        run(LaunchBloodXrWorldCommand("blood-hunt"))
        show(worldsDrawn = false)
        rule.onAllNodes(hasText("Step inside")).assertCountEquals(0)
        rule.onAllNodes(hasText("Particles")).assertCountEquals(0)
        rule.onNodeWithText("Showing it in 3D isn’t ready", substring = true).assertExists()
        shot("14-world-preview")
        tap("Apps")
        rule.onNode(hasText("Worlds").and(isSelectable())).performClick()
        rule.onAllNodes(hasContentDescription("Step inside", substring = true)).assertCountEquals(0)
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
