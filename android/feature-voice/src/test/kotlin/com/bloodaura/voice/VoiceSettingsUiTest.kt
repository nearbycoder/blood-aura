package com.bloodaura.voice

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.AuraThemePreset
import com.bloodaura.core.protocol.NeuVoiceCatalog
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.neutts.NeuTtsCatalog
import com.bloodaura.neutts.NeuTtsInstallState
import com.bloodaura.neutts.NeuTtsDownloadOptions
import com.bloodaura.neutts.NeuTtsVoice
import com.bloodaura.openai.OpenAiAuthMode
import com.bloodaura.openai.OpenAiAuthSession
import com.bloodaura.openai.OpenAiAuthState
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraTheme
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w760dp-h1100dp-mdpi")
class VoiceSettingsUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private var downloadOptions: NeuTtsDownloadOptions? = null
    private val actions = object : VoiceSettingsActions {
        override fun signIn() { calls += "sign-in" }
        override fun cancelSignIn() { calls += "cancel-sign-in" }
        override fun signOut() { calls += "sign-out" }
        override fun useApiKey(key: String) { calls += "key:$key" }
        override fun selectVoice(voice: NeuTtsVoice) { calls += "voice:${voice.id}" }
        override fun deleteVoice(voice: NeuTtsVoice) { calls += "delete:${voice.id}" }
        override fun downloadModel(token: String, options: NeuTtsDownloadOptions) {
            downloadOptions = options
            calls += "download:$token"
        }
        override fun downloadVoices(ids: List<String>) { calls += "voices:" + ids.joinToString(",") }
        override fun startClone(name: String, language: String) { calls += "clone:$name:$language" }
        override fun cancelDownload() { calls += "cancel-download" }
        override fun cancelClone() { calls += "cancel-clone" }
    }
    private val mine = NeuTtsVoice("cloned_me", "Morning me", "en", "", "words", "cloned_me.mtv", "", isCloned = true)
    private val missing = NeuTtsInstallState.NotInstalled(listOf("a.gguf"), true, 0)

    private fun show(content: @Composable () -> Unit) = rule.setContent {
        AuraTheme(AuraThemePreset()) {
            Column(
                Modifier.fillMaxSize().background(AuraPalette.Surface).verticalScroll(rememberScrollState()).padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(28.dp),
            ) { content() }
        }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach {
            val label = it.config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString() +
                it.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString()
            assertTrue("$name: “$label” is ${it.size}", it.size.width >= 47 && it.size.height >= 47)
        }
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        File("build/ui-shots").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun tap(text: String) = rule.onNode(hasText(text).and(hasClickAction())).performScrollTo().performClick()

    @Test fun wholePageSignedOut() {
        show {
            AccountSection(OpenAiAuthState.SignedOut, false, actions)
            VoicePicker(NeuTtsCatalog.voices + mine, "amelia", "en", actions)
            NaturalVoiceSection(missing, actions)
            CloneSection("Blood Aura on XREAL Aura, this is my voice.", false, "", null, "en", actions)
        }
        shot("voice-1-signed-out")
    }

    @Test fun keyboardAndButtonRunLocalShortcutsWithVisibleFeedback() {
        show {
            WorkspaceShortcuts { command ->
                calls += command
                AuraCommandResult(true, "Ran $command")
            }
        }
        val field = rule.onNodeWithContentDescription("Type a shortcut")
        val button = rule.onNodeWithText("Run")
        button.assertIsNotEnabled()
        field.performTextInput("  Open Solar  ")
        field.performImeAction()
        rule.onNodeWithText("Ran Open Solar").assertExists()
        button.assertIsNotEnabled()
        field.performTextInput("Recenter")
        button.performClick()
        rule.onNodeWithText("Ran Recenter").assertExists()
        assertEquals(listOf("Open Solar", "Recenter"), calls)
    }

    @Test fun unavailableDeviceSpeechCanBeRetriedAndLanguageSelectionClearsFeedback() {
        show {
            DeviceVoiceSection("en", VoiceState.IDLE, actions) {
                calls += "sample"
                false
            }
        }
        tap("Play sample")
        rule.onNodeWithText("No sample played", substring = true).assertExists()
        tap("Play sample")
        rule.waitForIdle()
        assertEquals(listOf("sample", "sample"), calls)
        tap("French")
        rule.onNodeWithText("No sample played", substring = true).assertDoesNotExist()
        assertTrue(calls.last().startsWith("voice:"))
    }

    @Test fun holdingASampleOpenAndStoppingItCancelsPlayback() {
        show {
            DeviceVoiceSection("en", VoiceState.IDLE, actions) {
                try {
                    awaitCancellation()
                } finally {
                    calls += "cancelled"
                }
            }
        }
        tap("Play sample")
        tap("Stop sample")
        rule.onNodeWithText("Play sample").assertIsEnabled()
        assertEquals(listOf("cancelled"), calls)
    }

    @Test fun sampleCannotInterruptAnActiveVoiceTurn() {
        show { DeviceVoiceSection("en", VoiceState.SPEAKING, actions) { error("should not play") } }
        rule.onNodeWithText("Play sample").assertIsNotEnabled()
    }

    @Test fun wholePageBusy() {
        show {
            AccountSection(OpenAiAuthState.SignedIn(OpenAiAuthSession(accessToken = "t", email = "someone@example.com", planType = "plus")), true, actions)
            VoicePicker(NeuTtsCatalog.voices + mine, "cloned_me", "en", actions)
            NaturalVoiceSection(NeuTtsInstallState.Downloading("a", 1, 5, 10, 20, 0.42f), actions)
            CloneSection("Blood Aura on XREAL Aura, this is my voice.", true, "Recording voice sample… 40%", null, "en", actions)
        }
        rule.onNodeWithText("ChatGPT Plus").assertExists()
        rule.onNodeWithText("42%").assertExists()
        shot("voice-2-busy")
        tap("Cancel"); tap("Sign out")
        assertEquals(listOf("cancel-clone", "sign-out"), calls)
    }

    @Test fun localStartupInspectionDoesNotOfferANetworkDownloadOrCancelAction() {
        show { NaturalVoiceSection(NeuTtsInstallState.Checking, actions) }
        rule.onNodeWithText("Cancel download").assertDoesNotExist()
        rule.onNodeWithContentDescription("Hugging Face read token").assertDoesNotExist()
    }

    @Test fun cancelDownloadIsAvailableWhileWaitingForTheServer() {
        show { NaturalVoiceSection(NeuTtsInstallState.Preparing("Checking access"), actions) }
        tap("Cancel download")
        assertEquals(listOf("cancel-download"), calls)
    }

    @Test fun problemsAreSaidPlainly() {
        show {
            AccountSection(OpenAiAuthState.Error("The browser was closed before sign-in finished."), false, actions)
            NaturalVoiceSection(NeuTtsInstallState.Error("That token was refused."), actions)
            CloneSection("Say this.", false, "", "Recording failed. Check microphone permission and try again.", "en", actions)
        }
        rule.onNodeWithText("The browser was closed before sign-in finished.").assertExists()
        rule.onNodeWithText("That token was refused.").assertExists()
        rule.onNodeWithText("Recording failed. Check microphone permission and try again.").assertExists()
        shot("voice-3-problems")
        tap("Sign in with ChatGPT")
        assertEquals(listOf("sign-in"), calls)
    }

    @Test fun waitingForTheBrowserCanBeCancelled() {
        show { AccountSection(OpenAiAuthState.SigningIn("https://example.com"), false, actions) }
        tap("Cancel")
        assertEquals(listOf("cancel-sign-in"), calls)
    }

    @Test fun apiKeyIsMaskedAndClearedAfterUse() {
        show { AccountSection(OpenAiAuthState.SignedOut, false, actions) }
        tap("Use an API key instead")
        rule.onNodeWithText("Connect").assertIsNotEnabled()
        val field = rule.onNodeWithContentDescription("OpenAI API key")
        field.performTextInput("  sk-test  ")
        assertFalse(field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text.contains("sk-test"))
        rule.onNodeWithText("Connect").assertIsEnabled().performClick()
        assertEquals(listOf("key:sk-test"), calls)
        assertEquals("", field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    @Test fun pickingALanguageThenAVoice() {
        show { VoicePicker(NeuTtsCatalog.voices, "amelia", "en", actions) }
        rule.onNode(hasText("Amelia").and(hasClickAction())).assertIsSelected()
        rule.onNodeWithText("Your voices").assertDoesNotExist()
        tap("Japanese"); tap("Kenji")
        assertEquals(listOf("voice:kenji"), calls)
    }

    @Test fun deletingAVoiceAsksFirst() {
        show { VoicePicker(NeuTtsCatalog.voices + mine, "cloned_me", "en", actions) }
        val bin = { rule.onNodeWithContentDescription("Delete Morning me").performClick() }
        bin(); tap("Keep")
        assertTrue(calls.isEmpty())
        bin(); tap("Delete")
        assertEquals(listOf("delete:cloned_me"), calls)
    }

    @Test fun recordingNeedsAName() {
        show { CloneSection("Say this.", false, "", null, "en-GB", actions) }
        rule.onNodeWithText("Record").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Name this voice").performTextInput("Desk")
        tap("Record")
        assertEquals(listOf("clone:Desk:en"), calls)
    }

    @Test fun downloadNeedsAToken() {
        show { NaturalVoiceSection(missing, actions) }
        rule.onNodeWithText("Download").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Hugging Face read token").performTextInput("hf_x")
        tap("Download")
        assertEquals(listOf("download:hf_x"), calls)
        assertEquals(false, downloadOptions?.includeVoiceEncoder)
        assertEquals(false, downloadOptions?.includeJapaneseDictionary)
        assertEquals(22, downloadOptions?.voiceIds?.size)
    }

    @Test fun submittingATokenDismissesTheKeyboardAndClearsTheValue() {
        show { NaturalVoiceSection(missing, actions) }
        val field = rule.onNodeWithContentDescription("Hugging Face read token")
        field.performTextInput("hf_test")
        field.performImeAction()
        field.assertIsNotFocused()
        rule.onNodeWithText("Download").assertIsNotEnabled()
        assertEquals(listOf("download:hf_test"), calls)
    }

    @Test fun optionalVoiceFilesAdjustDownloadEstimateAndRequest() {
        show { NaturalVoiceSection(missing, actions) }
        rule.onNodeWithText("About 81 MB", substring = true).assertExists()
        tap("Voice cloning")
        rule.onNodeWithText("About 130 MB", substring = true).assertExists()
        tap("Japanese dictionary")
        rule.onNodeWithText("About 238 MB", substring = true).assertExists()
        rule.onNodeWithContentDescription("Hugging Face read token").performTextInput("hf_test")
        tap("Download")
        assertEquals(true, downloadOptions?.includeVoiceEncoder)
        assertEquals(true, downloadOptions?.includeJapaneseDictionary)
    }

    @Test fun japaneseSpeechRequestsTheDictionaryWithoutTheCloningModel() {
        show { NaturalVoiceSection(missing, actions, "ja") }
        rule.onNodeWithText("About 189 MB", substring = true).assertExists()
        rule.onNodeWithContentDescription("Hugging Face read token").performTextInput("hf_test")
        tap("Download")
        assertEquals(false, downloadOptions?.includeVoiceEncoder)
        assertEquals(true, downloadOptions?.includeJapaneseDictionary)
    }

    @Test fun extraFilesCanBeAddedWithoutReinstallingOrReselectingTheCoreModel() {
        val ready = NeuTtsInstallState.Ready(File("."), true, NeuTtsCatalog.voiceById.keys, false, true, false, "2.0.1")
        show { NaturalVoiceSection(ready, actions) }
        rule.onNodeWithText("Japanese dictionary").assertDoesNotExist()
        rule.onNodeWithContentDescription("Hugging Face read token").assertDoesNotExist()
        tap("Voice cloning")
        rule.onNodeWithText("About 49 MB", substring = true).assertExists()
        rule.onNodeWithContentDescription("Hugging Face read token").performTextInput("hf_test")
        tap("Download")
        assertEquals(true, downloadOptions?.includeVoiceEncoder)
        assertEquals(false, downloadOptions?.includeJapaneseDictionary)
        assertTrue(downloadOptions!!.voiceIds.isEmpty())
    }

    @Test fun voiceFilesMissingFromAnOtherwiseInstalledModelCanBeRepaired() {
        val ready = NeuTtsInstallState.Ready(File("."), true, emptySet(), true, true, false, "2.0.1")
        show { NaturalVoiceSection(ready, actions) }
        rule.onNodeWithContentDescription("Hugging Face read token").assertDoesNotExist()
        tap("Download 22 voices")
        assertEquals(listOf("voices:" + NeuTtsCatalog.voices.joinToString(",") { it.id }), calls)
    }

    @Test fun interruptedInstallRepairsOnlyMissingPublicVoices() {
        val available = NeuTtsCatalog.voiceById.keys - "oscar"
        val ready = NeuTtsInstallState.Ready(File("."), true, available, true, true, false, "2.0.1")
        show { NaturalVoiceSection(NeuTtsInstallState.Error("Network unavailable", ready), actions) }
        rule.onNodeWithContentDescription("Hugging Face read token").assertDoesNotExist()
        tap("Download 1 voice")
        assertEquals(listOf("voices:oscar"), calls)
    }

    @Test fun partialPickerStartsOnAnInstalledLanguageAndHidesMissingVoices() {
        show { VoicePicker(listOf(NeuTtsCatalog.voiceById.getValue("jonas")), "amelia", "en", actions) }
        rule.onNodeWithText("English").assertDoesNotExist()
        rule.onNodeWithText("Amelia").assertDoesNotExist()
        tap("Jonas")
        assertEquals(listOf("voice:jonas"), calls)
    }

    @Test fun apiKeyAccountsAreNotCalledSubscriptions() {
        assertEquals("Connected with an API key", accountTitle(OpenAiAuthSession(mode = OpenAiAuthMode.API_KEY, apiKey = "k")))
        assertEquals("ChatGPT Pro", accountTitle(OpenAiAuthSession(planType = "pro")))
    }

    @Test fun everyLanguageHasVoicesAndBothCatalogsAgree() {
        NeuTtsCatalog.baseLanguageCodes.forEach { assertTrue(it, voicesFor(NeuTtsCatalog.voices, it).isNotEmpty()) }
        // Offline voice commands use the shared list; a name missing from the engine could never be switched to.
        assertEquals(NeuTtsCatalog.voices.map { it.id to it.language }.toSet(), NeuVoiceCatalog.BUILT_IN.map { it.id to it.language }.toSet())
    }
}
