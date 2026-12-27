package com.bloodaura.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AuraThemePreset
import com.bloodaura.core.protocol.ThemePresetId
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.core.voice.VoiceTelemetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w800dp-h600dp-mdpi")
class AuraUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun contrast(a: Color, b: Color): Float =
        (max(a.luminance(), b.luminance()) + 0.05f) / (min(a.luminance(), b.luminance()) + 0.05f)

    private fun draw(): Bitmap {
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        return bitmap
    }

    @Test fun textIsReadableInEveryThemeAndTint() {
        for (id in ThemePresetId.entries) for (opacity in listOf(0.4f, 0.72f, 1f)) {
            val colors = auraColors(AuraThemePreset(id, panelOpacity = opacity))
            val fills = listOf(colors.surface, AuraPalette.Raised, AuraPalette.Surface)
            for (fill in fills) for (ink in listOf(AuraPalette.TextPrimary, AuraPalette.TextSecondary, AuraPalette.TextMuted, AuraPalette.Amber)) {
                assertTrue("$id at $opacity: $ink on $fill is ${contrast(ink, fill)}", contrast(ink, fill) >= 4.5f)
            }
            assertTrue("$id: black on primary", contrast(Color.Black, colors.primary) >= 4.5f)
            assertTrue("$id: primary icon on a raised tile", contrast(colors.primary, AuraPalette.Raised) >= 3f)
        }
        assertTrue(contrast(AuraPalette.TextPrimary, AuraPalette.High) >= 4.5f)
    }

    @Test fun nothingIsSmallerThanThirteen() {
        val t = AuraTypography
        listOf(t.displaySmall, t.headlineSmall, t.titleLarge, t.titleMedium, t.titleSmall, t.bodyLarge, t.bodyMedium, t.bodySmall, t.labelLarge, t.labelMedium, t.labelSmall)
            .forEach { assertTrue("${it.fontSize}", it.fontSize.value >= 13f) }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Test fun everyIconDrawsSomething() {
        assertTrue(AuraIcons.all.size > 40)
        var current by mutableStateOf(AuraIcons.all.values.first())
        rule.setContent { Icon(current, null, Modifier.size(96.dp), tint = Color.White) }
        AuraIcons.all.forEach { (name, icon) ->
            current = icon
            val bitmap = draw()
            var lit = 0
            for (x in 0 until 96 step 2) for (y in 0 until 96 step 2) {
                val pixel = bitmap.getPixel(x, y)
                if (pixel ushr 24 != 0 && (pixel and 0xFF) > 200) lit++
            }
            assertTrue("$name is blank", lit > 12)
        }
    }

    @Test fun controlsReportAndChangeTheirState() {
        var on by mutableStateOf(false)
        var pick by mutableStateOf("b")
        rule.setContent {
            AuraTheme {
                Column {
                    AuraToggle("Glow", on, { on = it })
                    AuraSwitchRow("Room", on, { on = it })
                    AuraSegmented(listOf("a", "b"), pick, { it }, { pick = it }, Modifier.fillMaxWidth())
                    AuraButton("Go", {}, enabled = false)
                }
            }
        }
        rule.onNodeWithText("Glow").assertIsOff().assertHeightIsAtLeast(48.dp).performClick().assertIsOn()
        rule.onNodeWithText("Room").assertIsOn()
        rule.onNodeWithContentDescription("a").performClick().assertIsSelected()
        rule.onNodeWithText("Go").assertIsNotEnabled().assertHeightIsAtLeast(48.dp)
    }

    @Test fun sliderReportsOnceOnRelease() {
        val sent = mutableListOf<Float>()
        rule.setContent { AuraTheme { AuraSlider("Volume", 20f, 0f..100f, { "${it.toInt()}%" }, { sent += it }, Modifier.fillMaxWidth()) } }
        val slider = rule.onNodeWithContentDescription("Volume")
        slider.performTouchInput {
            down(center)
            repeat(8) { moveBy(androidx.compose.ui.geometry.Offset(10f, 0f)) }
        }
        assertTrue("dragging must not flood the bus: $sent", sent.isEmpty())
        slider.performTouchInput { up() }
        assertEquals(1, sent.size)
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(75f) }
        assertEquals("75%", slider.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertEquals(75f, sent.last(), 0.01f)
    }

    @Test fun captionLightsUpExactlyOneWord() {
        val caption = highlightCaption("Done.  Chrome is left", 1, Color.Red)
        assertEquals("Done.  Chrome is left", caption.text)
        assertEquals("Chrome", caption.spanStyles.single().let { caption.text.substring(it.start, it.end) })
        assertTrue(highlightCaption("Done", -1, Color.Red).spanStyles.isEmpty())
        assertTrue(highlightCaption("Done", 9, Color.Red).spanStyles.isEmpty())
    }

    @Test fun voiceButtonSaysWhatItIsDoing() {
        var state by mutableStateOf(VoiceState.IDLE)
        rule.setContent { AuraTheme { VoiceOrb(VoiceTelemetry(state, waveformRms = 0.5f), {}) } }
        // Thinking spins forever, so the test clock has to be moved by hand.
        rule.mainClock.autoAdvance = false
        VoiceState.entries.forEach {
            state = it
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            rule.mainClock.advanceTimeBy(300)
            assertEquals(it.label(), rule.onNodeWithContentDescription("Voice").fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Test fun gallery() {
        rule.setContent {
            AuraTheme {
                Column(Modifier.fillMaxSize().background(AuraPalette.PureBlack).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        AuraIcons.all.values.forEach { Icon(it, null, Modifier.size(40.dp)) }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        AuraButton("Primary", {}, style = AuraButtonStyle.PRIMARY, icon = AuraIcons.Plus)
                        AuraButton("Secondary", {}); AuraButton("Quiet", {}, style = AuraButtonStyle.QUIET); AuraButton("Off", {}, enabled = false)
                        AuraToggle("On", true, {}); AuraToggle("Off", false, {}, icon = AuraIcons.Sun)
                    }
                }
            }
        }
        val bitmap = draw()
        File("build/ui-shots").apply { mkdirs() }.resolve("gallery.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
