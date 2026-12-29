package com.bloodaura.workspace.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.voice.AuraVoiceBridge
import com.bloodaura.core.voice.VoiceTelemetry
import com.bloodaura.core.xr.WorldStatus
import com.bloodaura.core.xr.WorldView
import com.bloodaura.core.xr.WorldViews
import com.bloodaura.workspace.AuraCommandDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Records what the shell asks of the voice engine and lets a test script its replies. */
class ScriptedVoice(initial: VoiceTelemetry = VoiceTelemetry(authConnected = true)) : AuraVoiceBridge {
    override val telemetry = MutableStateFlow(initial)
    val calls = mutableListOf<String>()
    override fun startListening() { calls += "start" }
    override fun stopListening() { calls += "stop" }
    override fun bargeIn() { calls += "barge" }
    override suspend fun submitTextPrompt(text: String) { calls += "say:$text" }
    override fun launchOpenAiLogin() { calls += "login" }
    override suspend fun setVoicePersona(voiceId: String, language: String, rate: Float) { calls += "voice:$voiceId" }
}

/** Stands in for the renderer, which needs a GPU: says what it was asked for and lets a test decide what happens. */
class StillWorlds : WorldViews {
    class Still(context: Context, val worldId: String, val windowId: String, val touchable: Boolean) : WorldView {
        override val view = View(context).apply { setBackgroundColor(android.graphics.Color.rgb(20, 60, 90)) }
        override val status = MutableStateFlow(WorldStatus.RUNNING)
        var pausedByOverlay = false
        override fun setCovered(covered: Boolean) { pausedByOverlay = covered }
        override val canFollowTilt = true
        val calls = mutableListOf<String>()
        override fun recenter() { calls += "recenter" }
        override fun restart() { calls += "restart" }
        override fun followTilt(on: Boolean) { calls += "tilt:$on" }
    }

    val opened = mutableListOf<Still>()
    override val surrounding = MutableStateFlow<String?>(null)
    override fun canShow(worldId: String) = BloodXrCatalog.included(worldId) != null
    override fun open(context: Context, worldId: String, windowId: String, touchable: Boolean) =
        Still(context, worldId, windowId, touchable).also { opened += it }
}

/** Draws the real UI on the JVM. Screens land in `build/ui-shots` for a person to look at. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-mdpi")
abstract class UiHarness {
    @get:Rule
    val rule: AndroidComposeTestRule<*, ComponentActivity> = createAndroidComposeRule<ComponentActivity>()

    fun shot(name: String) {
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        File("build/ui-shots").apply { mkdirs() }.resolve("$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    /**
     * Every control on screen must be big enough for a pinch ray, say what it
     * is, and sit fully on screen unless it is inside something that scrolls.
     * The 8% allowance is the foreshortening of side windows turned toward you.
     */
    fun auditControls(where: String) {
        rule.waitForIdle()
        val density = rule.density.density
        val root = rule.onAllNodes(SemanticsMatcher("root") { it.isRoot }).fetchSemanticsNodes().first().boundsInRoot
        val nodes = rule.onAllNodes(hasClickAction().or(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))).fetchSemanticsNodes()
        assertTrue("$where: expected controls on screen", nodes.isNotEmpty())
        val problems = nodes.mapNotNull { node ->
            val label = node.spokenLabel()
            val w = node.size.width / density
            val h = node.size.height / density
            val b = node.boundsInRoot
            when {
                label.isBlank() -> "unlabelled control at $b"
                w < 47.5f || h < 47.5f -> "“$label” is ${w.toInt()}×${h.toInt()}dp"
                !node.insideScroller() && (b.width < node.size.width * 0.92f || b.height < node.size.height * 0.92f) ->
                    "“$label” is cut off: $b in $root"
                else -> null
            }
        }
        assertTrue("$where:\n  ${problems.joinToString("\n  ")}", problems.isEmpty())
    }

    private fun SemanticsNode.spokenLabel(): String {
        fun own(node: SemanticsNode): String =
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty() +
                node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ").orEmpty() +
                node.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
        return own(this).ifBlank { children.joinToString(" ") { own(it) } }
    }

    private fun SemanticsNode.insideScroller(): Boolean {
        var at: SemanticsNode? = parent
        while (at != null) {
            if (at.config.contains(SemanticsActions.ScrollBy)) return true
            at = at.parent
        }
        return false
    }
}

abstract class ShellHarness : UiHarness() {
    val bus = AuraCommandDispatcher()
    val worlds = StillWorlds()

    fun run(vararg commands: AuraCommand) = runBlocking {
        commands.forEach { assertTrue(it.name, bus.dispatch(it).success) }
    }

    fun show(
        voice: AuraVoiceBridge? = ScriptedVoice(),
        palm: kotlinx.coroutines.flow.Flow<Boolean> = kotlinx.coroutines.flow.emptyFlow(),
        controller: String? = null,
        voicePanel: VoicePanel? = null,
        worlds: WorldViews? = this.worlds,
        onExit: () -> Unit = {},
    ) = rule.setContent {
        CompositionLocalProvider(LocalWorldViews provides worlds) { AuraSpatialRoot(bus, voiceBridge = voice, palmMenu = palm, controllerName = controller, voicePanel = voicePanel, onExit = onExit) }
    }

    val state get() = bus.state.value
}
