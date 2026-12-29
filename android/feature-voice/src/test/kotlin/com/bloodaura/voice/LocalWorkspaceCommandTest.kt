package com.bloodaura.voice

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.protocol.InMemoryAuraCommandBus
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.openai.InMemoryOpenAiTokenStore
import com.bloodaura.openai.OpenAiStreamEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalWorkspaceCommandTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val commands = mutableListOf<AuraCommand>()
    private var result = AuraCommandResult(true, "Ready.")
    private val bus = InMemoryAuraCommandBus().apply {
        addHandler { command ->
            commands += command
            result
        }
    }
    private val tts = FakeVoiceTtsEngine()
    private val cloud = ScriptedSpatialClient { flowOf(OpenAiStreamEvent.TextDelta("Cloud reply.")) }
    private val voice = buildTestOrchestrator(scope, tts, cloud, bus, InMemoryOpenAiTokenStore())

    @After
    fun close() {
        voice.close()
        scope.cancel()
    }

    @Test fun signedOutWorldLaunchIsLocalAndNeverBecomesCloudHistory() = runBlocking {
        voice.submitTextPrompt("Hey Aura, open Solar.")
        assertEquals(listOf(LaunchBloodXrWorldCommand("aura-solar")), commands)
        assertTrue(cloud.prompts.isEmpty())
        assertTrue(voice.conversationHistory.value.isEmpty())
        assertEquals("Opened Aura Solar.", voice.telemetry.value.assistantCaption)
        assertEquals(listOf("Opened Aura Solar."), tts.spoken)

        voice.signInWithApiKey("sk-test")
        voice.submitTextPrompt("Open Solar")
        assertEquals(listOf("Open Solar"), cloud.prompts)
        assertTrue(cloud.lastHistory.isEmpty())
        assertEquals(1, commands.size)
        assertEquals("Cloud reply.", voice.telemetry.value.assistantCaption)
    }

    @Test fun allBundledWorldsAndModesCanBeSelectedByName() = runBlocking {
        for (world in BloodXrCatalog.WORLDS) {
            voice.submitTextPrompt("Open ${world.title}")
            assertEquals(world.title, LaunchBloodXrWorldCommand(world.id), commands.lastOrNull())
        }
        for (mode in AuraMode.entries) {
            voice.submitTextPrompt("Switch to ${mode.label}")
            assertEquals(mode.label, SwitchModeCommand(mode), commands.lastOrNull())
        }
        voice.submitTextPrompt("Focus mode")
        assertEquals(SwitchModeCommand(AuraMode.FOCUS_POD), commands.last())
        assertEquals("Switched to Focus Pod.", voice.telemetry.value.assistantCaption)
        voice.submitTextPrompt("Recenter")
        assertEquals(RecenterSpaceCommand(), commands.last())
        assertEquals("Recentered your space.", voice.telemetry.value.assistantCaption)
        assertEquals(BloodXrCatalog.WORLDS.size + AuraMode.entries.size + 2, commands.size)
        assertTrue(cloud.prompts.isEmpty())
    }

    @Test fun rejectPartialUnknownNegatedAndSensitiveRequestsWithoutDispatch() = runBlocking {
        for (text in listOf(
            "Don't open Solar", "Open Google Earth", "Open https://example.org", "Open Solar then take a photo",
            "Are you in focus mode?", "Recenter and close all", "Take a picture", "Clone my voice",
            "open chrome", "close everything", "capture the room", "save my workspace", "Open Bloodmart",
            "open solar; open zen", "How are you?", "not focus mode", "zen",
        )) {
            voice.submitTextPrompt(text)
            assertEquals(text, VoiceState.ERROR, voice.telemetry.value.state)
            assertTrue(text, voice.telemetry.value.assistantCaption.contains("Open Solar"))
        }
        assertTrue(commands.isEmpty())
        assertTrue(cloud.prompts.isEmpty())
        assertTrue(tts.spoken.isEmpty())
        assertTrue(voice.conversationHistory.value.isEmpty())
    }

    @Test fun keyboardShortcutStaysLocalEvenWithAnAccount() = runBlocking {
        voice.signInWithApiKey("sk-test")
        val result = voice.runLocalShortcut("Open Earth")
        assertEquals("Opened Aura Earth.", result.summary)
        assertEquals(listOf(LaunchBloodXrWorldCommand("aura-earth")), commands)
        assertTrue(cloud.prompts.isEmpty())
        assertTrue(tts.spoken.isEmpty())
        assertTrue(voice.conversationHistory.value.isEmpty())
    }

    @Test fun openSavedSpaceByFullNameUsesTheStoredSpellingAndStaysLocal() = runBlocking {
        bus.setState(bus.state.value.copy(snapshotNames = listOf("Studio", "Night Studio")))
        voice.submitTextPrompt("Hey Aura, open space night studio.")
        assertEquals(listOf(LoadWorkspaceSnapshotCommand("Night Studio")), commands)
        assertEquals("Opened Night Studio.", voice.telemetry.value.assistantCaption)
        assertTrue(cloud.prompts.isEmpty())
        assertTrue(voice.conversationHistory.value.isEmpty())
    }

    @Test fun partialOrAmbiguousSpaceNamesNeverReplaceTheRoom() = runBlocking {
        bus.setState(bus.state.value.copy(snapshotNames = listOf("Night Studio", "Desk", "Desk!")))
        voice.signInWithApiKey("sk-test")
        for (text in listOf("Open space Night", "Open space Desk!", "Open space Unknown", "Don't open space Desk",
            "Open space Desk then open Solar", "Save space Desk")) {
            assertTrue(text, !voice.runLocalShortcut(text).success)
        }
        assertTrue(commands.isEmpty())
        assertTrue(voice.runLocalShortcut("Open space Desk").success)
        assertEquals(listOf(LoadWorkspaceSnapshotCommand("Desk")), commands)
        assertTrue(cloud.prompts.isEmpty())
        assertTrue(voice.conversationHistory.value.isEmpty())
    }

    @Test fun localFailureUsesTheDispatcherMessageAndDoesNotClaimSuccess() = runBlocking {
        result = AuraCommandResult(false, "Unable to start Solar")
        voice.submitTextPrompt("Open Solar")
        assertEquals(VoiceState.ERROR, voice.telemetry.value.state)
        assertEquals(result.summary, voice.telemetry.value.assistantCaption)
        assertTrue(tts.spoken.isEmpty())
        assertTrue(cloud.prompts.isEmpty())
    }
}
