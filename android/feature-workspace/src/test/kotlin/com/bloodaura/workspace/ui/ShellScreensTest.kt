package com.bloodaura.workspace.ui

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.core.voice.VoiceTelemetry
import org.junit.Test
import org.robolectric.annotation.Config

/** Renders every screen of the shell and checks that each control on it is usable. */
class ShellScreensTest : ShellHarness() {
    private fun openThree() = run(
        OpenAppCommand("com.android.chrome", WindowKind.ANDROID_APP),
        OpenAppCommand("https://github.com", WindowKind.WEB_PANEL),
        LaunchBloodXrWorldCommand("aura-zen"),
        OpenAppCommand("media:cinema", WindowKind.MEDIA_PLAYER),
    )

    private fun screen(name: String, setUp: () -> Unit = {}) {
        rule.waitForIdle()
        setUp()
        auditControls(name)
        shot(name)
    }

    @Test fun empty() { show(); screen("01-empty") }

    @Test fun signedOut() { show(ScriptedVoice(VoiceTelemetry())); screen("02-signed-out") }

    @Test fun work() { openThree(); show(); screen("03-work") }

    @Test fun watch() { openThree(); run(SwitchModeCommand(AuraMode.IMAX_CINEMA)); show(); screen("04-watch") }

    @Test fun play() {
        openThree()
        run(SwitchModeCommand(AuraMode.HYPER_GAMING), GamingProfileCommand(crosshairHud = true, fpsOverlay = true))
        show(controller = "8BitDo Ultimate")
        screen("05-play")
    }

    @Test fun world() { openThree(); run(LaunchBloodXrWorldCommand("aura-solar")); show(); screen("06-world") }

    @Test fun cable() { run(OpenAppCommand("dp_in", WindowKind.DP_IN_STREAM)); show(); screen("07-cable") }

    @Test fun adjusting() {
        openThree(); show()
        screen("08-adjust") { rule.onNodeWithContentDescription("Adjust size and position").performClick() }
    }

    @Test fun captions() {
        openThree()
        show(ScriptedVoice(VoiceTelemetry(VoiceState.SPEAKING, "Put the browser on my left", "Done. Chrome is on your left now.", 2, 90.0, "amelia", "en", true, 0.6f)))
        screen("09-captions")
    }

    @Test fun voiceProblem() {
        openThree()
        show(ScriptedVoice(VoiceTelemetry(VoiceState.ERROR, "", "Sign in with ChatGPT to use voice.")))
        screen("10-voice-problem")
    }

    @Test fun launcherTabs() {
        show()
        screen("11-launcher") { rule.onNodeWithContentDescription("Apps").performClick() }
        screen("12-launcher-worlds") { rule.onNode(hasContentDescription("Worlds")).performClick() }
        screen("13-launcher-inputs") { rule.onNode(hasContentDescription("Players and inputs")).performClick() }
    }

    @Test fun settingsPages() {
        openThree()
        run(SaveWorkspaceSnapshotCommand("Morning desk"), SaveWorkspaceSnapshotCommand("Movie night"))
        show()
        rule.onNodeWithContentDescription("Settings").performClick()
        SettingsPage.entries.forEachIndexed { index, page ->
            screen("${20 + index}-settings-${page.name.lowercase()}") {
                rule.onNode(androidx.compose.ui.test.hasText(page.label).and(androidx.compose.ui.test.isSelectable())).performClick()
            }
        }
    }

    @Test fun wheel() { openThree(); show(); screen("30-wheel") { rule.onNodeWithContentDescription("Quick wheel").performClick() } }

    @Test @Config(qualifiers = "w880dp-h400dp-xhdpi")
    fun phoneLandscape() {
        openThree(); show()
        screen("40-phone")
        screen("41-phone-launcher") { rule.onNodeWithContentDescription("Apps").performClick() }
    }

    @Test @Config(qualifiers = "w880dp-h400dp-xhdpi")
    fun phoneWorld() { openThree(); run(LaunchBloodXrWorldCommand("aura-solar")); show(); screen("44-phone-world") }

    @Test @Config(qualifiers = "w880dp-h400dp-xhdpi")
    fun phoneWatch() { openThree(); run(SwitchModeCommand(AuraMode.IMAX_CINEMA)); show(); screen("45-phone-watch") }

    @Test @Config(qualifiers = "w880dp-h400dp-xhdpi")
    fun phoneWheelAndSettings() {
        openThree(); show()
        screen("42-phone-wheel") { rule.onNodeWithContentDescription("Quick wheel").performClick() }
        rule.onNodeWithContentDescription("Close wheel").performClick()
        screen("43-phone-settings") { rule.onNodeWithContentDescription("Settings").performClick() }
    }

    @Test @Config(fontScale = 1.5f)
    fun largeText() {
        openThree(); show()
        screen("50-large-text")
        screen("51-large-text-settings") { rule.onNodeWithContentDescription("Settings").performClick() }
    }
}
