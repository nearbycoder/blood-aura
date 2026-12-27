package com.bloodaura.workspace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraTheme
import com.bloodaura.workspace.browser.SpatialBrowserChrome
import com.bloodaura.workspace.browser.SpatialBrowserManager
import com.bloodaura.workspace.cinema.CinemaAspectRatio
import com.bloodaura.workspace.cinema.CinemaControlsSheet
import com.bloodaura.workspace.cinema.SpatialCinemaEngine
import com.bloodaura.workspace.cinema.TheaterEnvironment
import com.bloodaura.workspace.gaming.CrosshairStyle
import com.bloodaura.workspace.gaming.HyperGamingAction
import com.bloodaura.workspace.gaming.HyperGamingEngine
import com.bloodaura.workspace.gaming.HyperGamingPanel
import com.bloodaura.workspace.gaming.dispatch
import com.bloodaura.workspace.widgets.AmbientLuxDimmerWidget
import com.bloodaura.workspace.widgets.BoseNowPlayingWidget
import com.bloodaura.workspace.widgets.DevStatusTickerWidget
import com.bloodaura.workspace.widgets.PuckTelemetrySnapshot
import com.bloodaura.workspace.widgets.PuckTelemetryWidget
import com.bloodaura.workspace.widgets.SmartHomeDevice
import com.bloodaura.workspace.widgets.SmartHomeLightsWidget
import com.bloodaura.workspace.widgets.WorldClockWidget
import com.bloodaura.workspace.widgets.batteryDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import java.time.ZoneId

/** The stand-alone tool panels: rendered whole, checked for usable controls, and driven through their engines. */
class ToolPanelsTest : UiHarness() {
    private fun show(content: @Composable () -> Unit) = rule.setContent {
        AuraTheme { Box(Modifier.fillMaxSize().background(AuraPalette.PureBlack).padding(16.dp)) { content() } }
    }

    private fun check(name: String) { auditControls(name); shot(name) }

    @Test @Config(qualifiers = "w760dp-h1500dp-mdpi")
    fun cinema() {
        val engine = SpatialCinemaEngine()
        show { CinemaControlsSheet(engine) }
        check("60-cinema")
        rule.onNodeWithText(CinemaAspectRatio.IMAX_1_43.shortLabel).performClick()
        rule.onNodeWithText(TheaterEnvironment.STARFIELD_DOME.label).performClick()
        val subtitles = engine.state.value.subtitlesEnabled
        rule.onNodeWithText("Subtitles").performScrollTo().performClick()
        assertEquals(CinemaAspectRatio.IMAX_1_43, engine.state.value.aspectRatio)
        assertEquals(TheaterEnvironment.STARFIELD_DOME, engine.state.value.environment)
        assertEquals(!subtitles, engine.state.value.subtitlesEnabled)
    }

    @Test @Config(qualifiers = "w760dp-h2600dp-mdpi")
    fun gaming() {
        val engine = HyperGamingEngine()
        if (!engine.state.value.crosshair.enabled) engine.dispatch(HyperGamingAction.ToggleCrosshair)
        show { HyperGamingPanel(engine) }
        check("61-gaming")
        rule.onNodeWithContentDescription(CrosshairStyle.CHEVRON.label).performScrollTo().performClick()
        rule.onNodeWithContentDescription("Red").performScrollTo().performClick()
        assertEquals(CrosshairStyle.CHEVRON, engine.state.value.crosshair.style)
        assertEquals("#FF3B5C", engine.state.value.crosshair.colorHex)
    }

    @Test fun browser() {
        val manager = SpatialBrowserManager()
        show { SpatialBrowserChrome(manager) }
        rule.onNodeWithContentDescription("Back").assertIsNotEnabled()
        rule.onNodeWithContentDescription("New tab").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("https://github.com")
        rule.onNode(hasSetTextAction()).performImeAction()
        rule.waitForIdle()
        assertTrue(manager.activeTab!!.url.contains("github.com"))
        manager.openTab("https://bloodxr.com")
        check("62-browser")
        rule.onNodeWithText("Step inside").assertExists()
        val count = manager.state.value.tabs.size
        rule.onNodeWithContentDescription("Close ${manager.activeTab!!.title}").performClick()
        assertEquals(count - 1, manager.state.value.tabs.size)
    }

    @Test fun widgets() {
        val toggled = mutableListOf<String>()
        show {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                WorldClockWidget(1_735_000_000_000L, ZoneId.of("America/Los_Angeles"))
                PuckTelemetryWidget(PuckTelemetrySnapshot(batteryPct = 14, wattsCharging = 0f))
                AmbientLuxDimmerWidget(320f, 2, true)
                BoseNowPlayingWidget("Midnight City", "M83", true, 93.0, 243.0)
                BoseNowPlayingWidget("")
                DevStatusTickerWidget(listOf("Build passed", "3 reviews waiting"))
                SmartHomeLightsWidget(SmartHomeDevice.DEFAULT_ROOM_LIGHTS, { toggled += it.entityId })
                SmartHomeLightsWidget(emptyList())
            }
        }
        check("63-widgets")
        rule.onNodeWithText("No lights yet").assertExists()
        rule.onNodeWithText(SmartHomeDevice.DEFAULT_ROOM_LIGHTS.first().name, substring = true).performClick()
        assertEquals(1, toggled.size)
    }

    @Test fun batteryIsDescribedInHours() {
        assertTrue(batteryDetail(PuckTelemetrySnapshot(batteryPct = 80, wattsCharging = 42f).sanitized(), null).startsWith("Charging at 42 W"))
        assertEquals("About 2 h 30 min left", batteryDetail(PuckTelemetrySnapshot(batteryPct = 80, estimatedHoursLeft = 2.5f).sanitized(), null))
        // With no estimate it says so rather than inventing one.
        assertEquals("On battery", batteryDetail(PuckTelemetrySnapshot(batteryPct = 80).sanitized(), null))
    }
}
