package com.bloodaura.openai.agent

import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.AuraHardwareState
import com.bloodaura.core.protocol.AuraMediaState
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraThemePreset
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.InMemoryAuraCommandBus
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
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.StartVoiceCloneCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.ThemePresetId
import com.bloodaura.core.protocol.ToggleHandRaysCommand
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowSlot
import com.bloodaura.core.protocol.WorkspaceLayout
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AgenticWorkflowPlannerTest {

    private fun window(
        id: String,
        title: String = id,
        target: String = "com.example.$id",
        kind: WindowKind = WindowKind.ANDROID_APP,
        focused: Boolean = false,
        slot: String = "auto",
        worldId: String? = null,
    ): SpatialWindow = SpatialWindow(
        id = id,
        title = title,
        kind = kind,
        target = target,
        pose = SpatialPose(),
        focused = focused,
        audioFocus = focused,
        slotLabel = slot,
        worldId = worldId,
    )

    private fun okExecutor(
        recorded: MutableList<AuraCommand>? = null,
        failWhen: (AuraCommand) -> Boolean = { false },
    ): suspend (AuraCommand) -> AuraCommandResult = { command ->
        recorded?.add(command)
        if (failWhen(command)) {
            AuraCommandResult(success = false, summary = "simulated failure for ${command.name}")
        } else {
            AuraCommandResult(success = true, summary = "ok ${command.name}")
        }
    }

    // ── Planning, caps and metadata ──────────────────────────────────────────

    @Test
    fun createPlan_populatesMetadataAndSequentialIndices() {
        val planner = AgenticWorkflowPlanner(clock = { 42_000L }, idGenerator = { "abc" })
        val plan = planner.createPlan(
            goal = "Focus up",
            commands = listOf(
                OpenAppCommand("com.spotify.music"),
                SwitchModeCommand(AuraMode.FOCUS_POD),
                SetRefreshRateCommand(90),
            ),
            createdAtMs = 42_000L,
        )
        assertEquals("plan-abc", plan.planId)
        assertEquals("Focus up", plan.goal)
        assertEquals(3, plan.steps.size)
        assertEquals(listOf(0, 1, 2), plan.steps.map { it.index })
        assertEquals(RiskLevel.MEDIUM, plan.riskLevel)
        assertEquals(900L + 1_100L + 300L, plan.estimatedDurationMs)
        assertEquals(42_000L, plan.createdAtMs)
        assertFalse(plan.requiresConfirmation)
        assertEquals(WorkflowPlanStatus.DRAFT, planner.state.value.currentStatus)
        assertEquals(plan, planner.state.value.currentPlan)
        assertNotNull(planner.state.value.lastPreview)
    }

    @Test
    fun createPlan_rejectsEmptyChain() {
        val planner = AgenticWorkflowPlanner()
        try {
            planner.createPlan("empty", emptyList())
            fail("Expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("between 1 and 10"))
        }
        assertNull(planner.state.value.currentPlan)
    }

    @Test
    fun createPlan_rejectsElevenStepRunawayChain() {
        val planner = AgenticWorkflowPlanner()
        val commands = List(11) { SwitchModeCommand(AuraMode.FOCUS_POD) }
        try {
            planner.createPlan("runaway", commands)
            fail("Expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("10"))
        }
        assertTrue(planner.state.value.plans.isEmpty())
    }

    @Test
    fun createPlan_acceptsTenStepChain() {
        val planner = AgenticWorkflowPlanner()
        val commands = List(10) { index ->
            if (index % 2 == 0) SwitchModeCommand(AuraMode.FOCUS_POD) else SetElectrochromicDimmingCommand(level = index % 6)
        }
        val plan = planner.createPlan("ten steps", commands)
        assertEquals(10, plan.steps.size)
        assertEquals(9, plan.steps.last().index)
        assertNotNull(plan.steps.last().inverseCommand)
    }

    @Test
    fun singleStepPlanIsAllowed() {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("one", listOf(SetRefreshRateCommand(120)))
        assertEquals(1, plan.steps.size)
        assertEquals(SetRefreshRateCommand(90), plan.steps.single().inverseCommand)
    }

    // ── Risk classification & confirmation gate metadata ─────────────────────

    @Test
    fun classifyRisk_lowRiskCommands() {
        val planner = AgenticWorkflowPlanner()
        assertEquals(RiskLevel.LOW, planner.classifyRisk(OpenAppCommand("com.android.chrome")))
        assertEquals(RiskLevel.LOW, planner.classifyRisk(FocusWindowCommand(windowId = "win-1")))
        assertEquals(RiskLevel.LOW, planner.classifyRisk(MediaControlCommand(MediaAction.PLAY)))
        assertEquals(RiskLevel.LOW, planner.classifyRisk(ListOpenWindowsCommand))
        assertEquals(RiskLevel.LOW, planner.classifyRisk(RecenterSpaceCommand()))
    }

    @Test
    fun classifyRisk_mediumRiskCommands() {
        val planner = AgenticWorkflowPlanner()
        assertEquals(RiskLevel.MEDIUM, planner.classifyRisk(SwitchModeCommand(AuraMode.HYPER_GAMING)))
        assertEquals(RiskLevel.MEDIUM, planner.classifyRisk(SetRefreshRateCommand(120)))
        assertEquals(RiskLevel.MEDIUM, planner.classifyRisk(SetElectrochromicDimmingCommand(level = 4)))
        assertEquals(RiskLevel.MEDIUM, planner.classifyRisk(ArrangeWorkspaceCommand(WorkspaceLayout.CINEMA_HERO)))
        assertEquals(RiskLevel.MEDIUM, planner.classifyRisk(CloseAppCommand(windowId = "win-1")))
        assertEquals(RiskLevel.MEDIUM, planner.classifyRisk(CustomizeThemeCommand(preset = ThemePresetId.NEON_ARCADE)))
    }

    @Test
    fun classifyRisk_highRiskCloseAll() {
        val planner = AgenticWorkflowPlanner()
        assertEquals(RiskLevel.HIGH, planner.classifyRisk(CloseAppCommand(closeAll = true)))
        assertTrue(planner.commandRequiresConfirmation(CloseAppCommand(closeAll = true)))
    }

    @Test
    fun classifyRisk_highRiskCapture() {
        val planner = AgenticWorkflowPlanner()
        assertEquals(RiskLevel.HIGH, planner.classifyRisk(CaptureSpatialMomentCommand(CaptureKind.PHOTO)))
        assertEquals(RiskLevel.HIGH, planner.classifyRisk(CaptureSpatialMomentCommand(CaptureKind.CLIP_15S)))
    }

    @Test
    fun classifyRisk_highRiskThemeReset() {
        val planner = AgenticWorkflowPlanner()
        assertEquals(RiskLevel.HIGH, planner.classifyRisk(CustomizeThemeCommand()))
        assertEquals(
            RiskLevel.HIGH,
            planner.classifyRisk(CustomizeThemeCommand(preset = ThemePresetId.BLOOD_CRIMSON)),
        )
    }

    @Test
    fun classifyRisk_highRiskLoadSnapshotAndVoiceClone() {
        val planner = AgenticWorkflowPlanner()
        assertEquals(RiskLevel.HIGH, planner.classifyRisk(LoadWorkspaceSnapshotCommand("work")))
        assertEquals(RiskLevel.HIGH, planner.classifyRisk(StartVoiceCloneCommand("My Voice")))
    }

    @Test
    fun planRiskIsMaximumStepRisk() {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan(
            "mixed",
            listOf(
                OpenAppCommand("com.android.chrome"),
                SetRefreshRateCommand(120),
                CaptureSpatialMomentCommand(CaptureKind.PHOTO),
            ),
        )
        assertEquals(RiskLevel.HIGH, plan.riskLevel)
        assertTrue(plan.requiresConfirmation)
    }

    @Test
    fun lowAndMediumRiskPlansDoNotRequireConfirmation() {
        val planner = AgenticWorkflowPlanner()
        val low = planner.createPlan("low", listOf(OpenAppCommand("com.android.chrome")))
        val medium = planner.createPlan("medium", listOf(SwitchModeCommand(AuraMode.FOCUS_POD)))
        assertFalse(low.requiresConfirmation)
        assertFalse(medium.requiresConfirmation)
    }

    @Test
    fun forceConfirmationMarksLowRiskPlanAsGated() {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan(
            goal = "safe but gated",
            commands = listOf(OpenAppCommand("com.android.chrome")),
            forceConfirmation = true,
        )
        assertTrue(plan.requiresConfirmation)
        assertEquals(RiskLevel.LOW, plan.riskLevel)
        assertEquals("confirmation explicitly requested for this workflow", planner.previewPlan(plan.planId)?.confirmationReason)
    }

    // ── Automatic inverse generation ─────────────────────────────────────────

    @Test
    fun inverseOfSwitchModeRemembersPreviousMode() {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan(
            "cinema",
            listOf(SwitchModeCommand(AuraMode.IMAX_CINEMA)),
            snapshot = AuraWorkspaceState(mode = AuraMode.COMMAND_CENTER),
        )
        val step = plan.steps.single()
        assertTrue(step.reversible)
        assertEquals(SwitchModeCommand(AuraMode.COMMAND_CENTER), step.inverseCommand)
    }

    @Test
    fun inverseOfSetDimmingRemembersPreviousLevel() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(hardware = AuraHardwareState(dimmingLevel = 2, autoDimming = false))
        val plan = planner.createPlan("dim", listOf(SetElectrochromicDimmingCommand(level = 5)), snapshot = state)
        assertEquals(SetElectrochromicDimmingCommand(level = 2), plan.steps.single().inverseCommand)
    }

    @Test
    fun inverseOfSetDimmingRemembersAutoMode() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(hardware = AuraHardwareState(dimmingLevel = 3, autoDimming = true))
        val plan = planner.createPlan("dim off", listOf(SetElectrochromicDimmingCommand(level = 1)), snapshot = state)
        val inverse = plan.steps.single().inverseCommand as SetElectrochromicDimmingCommand
        assertEquals(3, inverse.level)
        assertEquals(true, inverse.auto)
    }

    @Test
    fun inverseOfRefreshRateRemembersPreviousHz() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(hardware = AuraHardwareState(refreshRateHz = 72))
        val plan = planner.createPlan("fast", listOf(SetRefreshRateCommand(120)), snapshot = state)
        assertEquals(SetRefreshRateCommand(72), plan.steps.single().inverseCommand)
    }

    @Test
    fun inverseOfBrightnessRemembersPreviousPercent() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(hardware = AuraHardwareState(brightnessPercent = 45))
        val plan = planner.createPlan("bright", listOf(SetDisplayBrightnessCommand(100)), snapshot = state)
        assertEquals(SetDisplayBrightnessCommand(45), plan.steps.single().inverseCommand)
    }

    @Test
    fun inverseOfOpenAppPairsWithCloseApp() {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("music", listOf(OpenAppCommand("com.spotify.music")))
        val step = plan.steps.single()
        assertTrue(step.reversible)
        assertEquals(CloseAppCommand(titleMatch = "com.spotify.music"), step.inverseCommand)
    }

    @Test
    fun inverseOfOpenAppExistingWorldRestoresPreviousFocus() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(
            windows = listOf(
                window("win-world", title = "Aura Hub", target = "aura-hub", kind = WindowKind.BLOOD_XR_WORLD, worldId = "aura-hub"),
                window("win-chat", focused = true),
            ),
            focusedWindowId = "win-chat",
        )
        val plan = planner.createPlan(
            "hub",
            listOf(OpenAppCommand("aura-hub", kind = WindowKind.BLOOD_XR_WORLD)),
            snapshot = state,
        )
        assertEquals(FocusWindowCommand(windowId = "win-chat"), plan.steps.single().inverseCommand)
    }

    @Test
    fun inverseOfCloseAppSingleWindowReopensIt() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(
            windows = listOf(window("win-1", title = "Spotify", target = "com.spotify.music", focused = true, slot = "left")),
            focusedWindowId = "win-1",
        )
        val plan = planner.createPlan("close", listOf(CloseAppCommand(windowId = "win-1")), snapshot = state)
        val step = plan.steps.single()
        assertTrue(step.reversible)
        val inverse = step.inverseCommand as OpenAppCommand
        assertEquals("com.spotify.music", inverse.target)
        assertEquals(WindowKind.ANDROID_APP, inverse.kind)
        assertEquals(WindowSlot.LEFT, inverse.slot)
    }

    @Test
    fun inverseOfCloseAllIsMarkedIrreversible() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(windows = listOf(window("win-1"), window("win-2")))
        val plan = planner.createPlan("close all", listOf(CloseAppCommand(closeAll = true)), snapshot = state)
        val step = plan.steps.single()
        assertFalse(step.reversible)
        assertNull(step.inverseCommand)
    }

    @Test
    fun inverseOfFocusWindowRestoresPreviousFocus() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(
            windows = listOf(window("win-a", focused = true), window("win-b")),
            focusedWindowId = "win-a",
        )
        val plan = planner.createPlan("focus b", listOf(FocusWindowCommand(windowId = "win-b")), snapshot = state)
        assertEquals(FocusWindowCommand(windowId = "win-a"), plan.steps.single().inverseCommand)
    }

    @Test
    fun inverseOfArrangeWorkspaceRestoresLayout() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(
            layout = WorkspaceLayout.TIERED_WALL,
            layoutRadiusMeters = 2.4f,
            layoutCurvatureDeg = 18f,
        )
        val plan = planner.createPlan(
            "cinema",
            listOf(ArrangeWorkspaceCommand(WorkspaceLayout.CINEMA_HERO, radiusMeters = 3.0f)),
            snapshot = state,
        )
        assertEquals(
            ArrangeWorkspaceCommand(WorkspaceLayout.TIERED_WALL, radiusMeters = 2.4f, curvatureDeg = 18f),
            plan.steps.single().inverseCommand,
        )
    }

    @Test
    fun inverseOfMoveResizeRestoresPose() {
        val planner = AgenticWorkflowPlanner()
        val pose = SpatialPose(x = 0.5f, y = 0.1f, z = 2.2f, scale = 1.25f, curveDeg = 15f)
        val state = AuraWorkspaceState(windows = listOf(window("win-1").copy(pose = pose)))
        val plan = planner.createPlan(
            "move",
            listOf(MoveResizeWindowCommand("win-1", x = 1f, scale = 2f)),
            snapshot = state,
        )
        val inverse = plan.steps.single().inverseCommand as MoveResizeWindowCommand
        assertEquals("win-1", inverse.windowId)
        assertEquals(0.5f, inverse.x!!, 0.001f)
        assertEquals(2.2f, inverse.z!!, 0.001f)
        assertEquals(1.25f, inverse.scale!!, 0.001f)
    }

    @Test
    fun inverseOfPinWindowRestoresAnchorMode() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(
            windows = listOf(window("win-1").copy(pinned = true, anchorMode = AnchorMode.BODY_FOLLOW)),
        )
        val plan = planner.createPlan(
            "pin",
            listOf(PinWindowCommand("win-1", AnchorMode.HEAD_HUD)),
            snapshot = state,
        )
        assertEquals(PinWindowCommand("win-1", AnchorMode.BODY_FOLLOW), plan.steps.single().inverseCommand)
    }

    @Test
    fun inverseOfAudioControlOnlyRestoresTouchedFields() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(
            audio = AuraWorkspaceState().audio.copy(volumePercent = 70, muted = false),
        )
        val plan = planner.createPlan("volume", listOf(AudioControlCommand(volumePercent = 20)), snapshot = state)
        assertEquals(AudioControlCommand(volumePercent = 70), plan.steps.single().inverseCommand)
    }

    @Test
    fun inverseOfMutateXrSceneOnlyRestoresTouchedFields() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(
            xrScene = AuraWorkspaceState().xrScene.copy(accentColorHex = "#FF3B5C", gridIntensity = 0.35f),
        )
        val plan = planner.createPlan(
            "scene",
            listOf(MutateXrSceneCommand(gridIntensity = 0.9f)),
            snapshot = state,
        )
        assertEquals(MutateXrSceneCommand(gridIntensity = 0.35f), plan.steps.single().inverseCommand)
    }

    @Test
    fun inverseOfGamingProfileRestoresFields() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(
            gaming = AuraWorkspaceState().gaming.copy(fpsOverlay = true, crosshairHud = false),
        )
        val plan = planner.createPlan(
            "gaming",
            listOf(GamingProfileCommand(fpsOverlay = false, crosshairHud = true)),
            snapshot = state,
        )
        assertEquals(
            GamingProfileCommand(fpsOverlay = true, crosshairHud = false),
            plan.steps.single().inverseCommand,
        )
    }

    @Test
    fun inverseOfVoicePersonaRestoresFields() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(
            voice = AuraWorkspaceState().voice.copy(voiceId = "amelia", speechRate = 1.0f),
        )
        val plan = planner.createPlan(
            "voice",
            listOf(SetVoicePersonaCommand(voiceId = "oscar", speechRate = 1.2f)),
            snapshot = state,
        )
        assertEquals(
            SetVoicePersonaCommand(voiceId = "amelia", speechRate = 1.0f),
            plan.steps.single().inverseCommand,
        )
    }

    @Test
    fun inverseOfToggleHandRaysRestoresFields() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(
            input = AuraWorkspaceState().input.copy(raysVisible = true),
        )
        val plan = planner.createPlan(
            "rays",
            listOf(ToggleHandRaysCommand(raysVisible = false)),
            snapshot = state,
        )
        assertEquals(ToggleHandRaysCommand(raysVisible = true), plan.steps.single().inverseCommand)
    }

    @Test
    fun inverseOfCustomizeThemeRestoresTouchedFields() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(
            theme = AuraThemePreset.forPreset(ThemePresetId.PRISM_CYAN, borderGlow = 0.5f, panelOpacity = 0.6f),
        )
        val plan = planner.createPlan(
            "glow",
            listOf(CustomizeThemeCommand(borderGlow = 0.95f)),
            snapshot = state,
        )
        assertEquals(CustomizeThemeCommand(borderGlow = 0.5f), plan.steps.single().inverseCommand)
    }

    @Test
    fun inverseOfMediaPlayPauseAndSkipAndSeek() {
        val planner = AgenticWorkflowPlanner()
        val playPlan = planner.createPlan("play", listOf(MediaControlCommand(MediaAction.PLAY)))
        assertEquals(MediaControlCommand(MediaAction.PAUSE), playPlan.steps.single().inverseCommand)

        val playingState = AuraWorkspaceState(media = AuraMediaState(isPlaying = true))
        val pausePlan = planner.createPlan(
            "pause",
            listOf(MediaControlCommand(MediaAction.PAUSE)),
            snapshot = playingState,
        )
        assertEquals(MediaControlCommand(MediaAction.PLAY), pausePlan.steps.single().inverseCommand)

        val nextPlan = planner.createPlan("next", listOf(MediaControlCommand(MediaAction.NEXT)))
        assertEquals(MediaControlCommand(MediaAction.PREVIOUS), nextPlan.steps.single().inverseCommand)

        val seekPlan = planner.createPlan(
            "seek",
            listOf(MediaControlCommand(MediaAction.SEEK_FORWARD, seconds = 5f)),
        )
        assertEquals(
            MediaControlCommand(MediaAction.SEEK_BACK, seconds = 5f),
            seekPlan.steps.single().inverseCommand,
        )
    }

    @Test
    fun inverseOfListWindowsIsNoOpReversible() {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("list", listOf(ListOpenWindowsCommand))
        val step = plan.steps.single()
        assertTrue(step.reversible)
        assertNull(step.inverseCommand)
    }

    @Test
    fun inverseOfIrreversibleCommandsIsNull() {
        val planner = AgenticWorkflowPlanner()
        assertFalse(planner.isCommandReversible(CaptureSpatialMomentCommand(CaptureKind.PHOTO), AuraWorkspaceState()))
        assertFalse(planner.isCommandReversible(StartVoiceCloneCommand("Me"), AuraWorkspaceState()))
        assertFalse(planner.isCommandReversible(SaveWorkspaceSnapshotCommand("snap"), AuraWorkspaceState()))
        assertFalse(planner.isCommandReversible(RecenterSpaceCommand(), AuraWorkspaceState()))
    }

    @Test
    fun inverseOfChainedSwitchModeUsesWorkingStateBeforeEachStep() {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan(
            "two modes",
            listOf(
                SwitchModeCommand(AuraMode.FOCUS_POD),
                SwitchModeCommand(AuraMode.HYPER_GAMING),
            ),
            snapshot = AuraWorkspaceState(mode = AuraMode.COMMAND_CENTER),
        )
        assertEquals(SwitchModeCommand(AuraMode.COMMAND_CENTER), plan.steps[0].inverseCommand)
        assertEquals(SwitchModeCommand(AuraMode.FOCUS_POD), plan.steps[1].inverseCommand)
        assertEquals(
            listOf(
                SwitchModeCommand(AuraMode.FOCUS_POD),
                SwitchModeCommand(AuraMode.COMMAND_CENTER),
            ),
            plan.compensatingCommands,
        )
    }

    @Test
    fun inverseOfChainedDimmingUsesWorkingStateBeforeEachStep() {
        val planner = AgenticWorkflowPlanner()
        val state = AuraWorkspaceState(hardware = AuraHardwareState(dimmingLevel = 2))
        val plan = planner.createPlan(
            "two dimming",
            listOf(
                SetElectrochromicDimmingCommand(level = 4),
                SetElectrochromicDimmingCommand(level = 5),
            ),
            snapshot = state,
        )
        assertEquals(SetElectrochromicDimmingCommand(level = 2), plan.steps[0].inverseCommand)
        assertEquals(SetElectrochromicDimmingCommand(level = 4), plan.steps[1].inverseCommand)
    }

    // ── Dependencies & rationales ────────────────────────────────────────────

    @Test
    fun validDependenciesAreRecordedOnSteps() {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan(
            "deps",
            listOf(OpenAppCommand("com.android.chrome"), FocusWindowCommand(titleMatch = "chrome")),
            dependencies = mapOf(1 to listOf(0)),
        )
        assertEquals(emptyList<Int>(), plan.steps[0].dependsOnStepIndices)
        assertEquals(listOf(0), plan.steps[1].dependsOnStepIndices)
    }

    @Test
    fun dependencies_rejectsSelfReference() {
        val planner = AgenticWorkflowPlanner()
        try {
            planner.createPlan(
                "self",
                listOf(OpenAppCommand("com.android.chrome"), FocusWindowCommand(titleMatch = "chrome")),
                dependsOn = mapOf(1 to listOf(1)),
            )
            fail("Expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("earlier steps"))
        }
    }

    @Test
    fun dependencies_rejectsForwardReference() {
        val planner = AgenticWorkflowPlanner()
        try {
            planner.createPlan(
                "forward",
                listOf(OpenAppCommand("com.android.chrome"), FocusWindowCommand(titleMatch = "chrome")),
                dependencies = mapOf(0 to listOf(1)),
            )
            fail("Expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("earlier steps"))
        }
    }

    @Test
    fun customRationalesOverrideDefaults() {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan(
            goal = "rationale",
            commands = listOf(OpenAppCommand("com.android.chrome"), SetRefreshRateCommand(120)),
            rationales = listOf("Open Chrome first", "Then lock 120Hz"),
        )
        assertEquals("Open Chrome first", plan.steps[0].rationale)
        assertEquals("Then lock 120Hz", plan.steps[1].rationale)
    }

    @Test
    fun blankRationaleFallsBackToDefault() {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan(
            goal = "rationale fallback",
            commands = listOf(OpenAppCommand("com.android.chrome")),
            rationales = listOf("   "),
        )
        assertTrue(plan.steps.single().rationale.contains("com.android.chrome"))
    }

    // ── Dry-run preview ──────────────────────────────────────────────────────

    @Test
    fun dryRunProjectsStateWithoutRegisteringPlan() {
        val planner = AgenticWorkflowPlanner(initialState = AuraWorkspaceState(hardware = AuraHardwareState(refreshRateHz = 90)))
        val preview = planner.dryRun(
            commands = listOf(SetRefreshRateCommand(120), SetDisplayBrightnessCommand(30)),
        )
        assertEquals(120, preview.projectedAfter.hardware.refreshRateHz)
        assertEquals(30, preview.projectedAfter.hardware.brightnessPercent)
        assertEquals(90, preview.before.hardware.refreshRateHz)
        assertEquals(2, preview.stepCount)
        assertEquals(2, preview.reversibleStepCount)
        assertTrue(preview.warnings.isEmpty())
        assertTrue(planner.state.value.plans.isEmpty())
    }

    @Test
    fun dryRunHighRiskPreviewContainsWarningsAndConfirmationReason() {
        val planner = AgenticWorkflowPlanner()
        val preview = planner.dryRun(
            commands = listOf(
                CaptureSpatialMomentCommand(CaptureKind.PHOTO),
                CloseAppCommand(closeAll = true),
            ),
        )
        assertTrue(preview.requiresConfirmation)
        assertEquals(RiskLevel.HIGH, preview.riskLevel)
        assertNotNull(preview.confirmationReason)
        assertTrue(preview.confirmationReason!!.contains("capturing a spatial camera moment"))
        assertTrue(preview.confirmationReason!!.contains("closing all non-pinned windows"))
        assertTrue(preview.warnings.any { it.contains("camera privacy LED") })
        assertTrue(preview.warnings.any { it.contains("Closing all non-pinned windows") })
        assertEquals(listOf(0, 1), preview.nonReversibleStepIndices)
        assertTrue(preview.requiresRollbackAcknowledgement)
    }

    @Test
    fun dryRunReportsNonReversibleSteps() {
        val planner = AgenticWorkflowPlanner()
        val preview = planner.dryRun(
            commands = listOf(
                OpenAppCommand("com.android.chrome"),
                RecenterSpaceCommand(),
            ),
        )
        assertEquals(listOf(1), preview.nonReversibleStepIndices)
        assertEquals(1, preview.reversibleStepCount)
        assertTrue(preview.warnings.any { it.contains("Step 1") && it.contains("irreversible") })
    }

    @Test
    fun previewPlanRecomputesAgainstProvidedSnapshot() {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("dim", listOf(SetElectrochromicDimmingCommand(level = 5)))
        val preview = planner.previewPlan(plan, AuraWorkspaceState(hardware = AuraHardwareState(dimmingLevel = 1)))
        assertEquals(SetElectrochromicDimmingCommand(level = 1), preview.inverseCommands.single())
        assertEquals(5, preview.projectedAfter.hardware.dimmingLevel)
    }

    // ── Execution lifecycle & confirmation gate ──────────────────────────────

    @Test
    fun executeLowRiskPlanCompletesInOrder() = runTest {
        val planner = AgenticWorkflowPlanner(initialState = AuraWorkspaceState())
        val recorded = mutableListOf<AuraCommand>()
        val plan = planner.createPlan(
            "open and focus",
            listOf(OpenAppCommand("com.android.chrome"), SetRefreshRateCommand(120)),
        )
        val result = planner.executePlan(plan.planId, okExecutor(recorded))
        assertTrue(result.success)
        assertEquals(WorkflowPlanStatus.COMPLETED, result.status)
        assertEquals(listOf(0, 1), result.executedStepIndices)
        assertEquals(plan.steps.map { it.command }, recorded)
        assertEquals(WorkflowPlanStatus.COMPLETED, planner.state.value.currentStatus)
        assertTrue(result.undoEntryAdded)
        assertTrue(planner.state.value.canUndo)
        assertFalse(planner.state.value.canRedo)
    }

    @Test
    fun executePlanWithBusCompletes() = runTest {
        val planner = AgenticWorkflowPlanner()
        val bus = InMemoryAuraCommandBus()
        val recorded = mutableListOf<AuraCommand>()
        bus.addHandler { command ->
            recorded += command
            AuraCommandResult(true, "bus ok ${command.name}")
        }
        val plan = planner.createPlan("bus", listOf(SetRefreshRateCommand(72)))
        val result = planner.executePlan(plan.planId, bus)
        assertEquals(WorkflowPlanStatus.COMPLETED, result.status)
        assertEquals(listOf(SetRefreshRateCommand(72)), recorded)
    }

    @Test
    fun highRiskPlanWithoutConfirmationStaysAwaitingAndDispatchesNothing() = runTest {
        val planner = AgenticWorkflowPlanner()
        val recorded = mutableListOf<AuraCommand>()
        val plan = planner.createPlan(
            "capture",
            listOf(OpenAppCommand("com.android.chrome"), CaptureSpatialMomentCommand(CaptureKind.PHOTO)),
        )
        val result = planner.executePlan(plan.planId, okExecutor(recorded))
        assertFalse(result.success)
        assertTrue(result.awaitingConfirmation)
        assertEquals(WorkflowPlanStatus.AWAITING_CONFIRMATION, result.status)
        assertTrue(recorded.isEmpty())
        assertEquals(WorkflowPlanStatus.AWAITING_CONFIRMATION, planner.state.value.currentStatus)
        assertTrue(planner.state.value.isAwaitingConfirmation)
        assertFalse(planner.state.value.isConfirmed)
    }

    @Test
    fun confirmPlanVoiceAllowsExecution() = runTest {
        val planner = AgenticWorkflowPlanner()
        val recorded = mutableListOf<AuraCommand>()
        val plan = planner.createPlan("capture", listOf(CaptureSpatialMomentCommand(CaptureKind.PHOTO)))

        val blocked = planner.executePlan(plan.planId, okExecutor(recorded))
        assertTrue(blocked.awaitingConfirmation)
        assertTrue(recorded.isEmpty())

        assertTrue(planner.confirmPlan(plan.planId, ConfirmationMethod.VOICE))
        assertTrue(planner.state.value.isConfirmed)
        assertEquals(ConfirmationMethod.VOICE, planner.state.value.currentConfirmation?.method)
        val result = planner.executePlan(plan.planId, okExecutor(recorded))
        assertEquals(WorkflowPlanStatus.COMPLETED, result.status)
        assertTrue(result.success)
        assertEquals(listOf(CaptureSpatialMomentCommand(CaptureKind.PHOTO)), recorded)
    }

    @Test
    fun confirmPlanPinchAllowsExecutionAndRecordsMethod() = runTest {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("close all", listOf(CloseAppCommand(closeAll = true)))
        assertTrue(planner.confirmPlan(plan.planId, ConfirmationMethod.PINCH))
        assertEquals(ConfirmationMethod.PINCH, planner.state.value.currentConfirmation?.method)
        val result = planner.executePlan(plan.planId, okExecutor())
        assertEquals(WorkflowPlanStatus.COMPLETED, result.status)
    }

    @Test
    fun confirmPlanByStringAcceptsPinch() {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("voice clone", listOf(StartVoiceCloneCommand("My Voice")))
        assertTrue(planner.confirmPlan(plan.planId, "PINCH"))
        assertEquals(ConfirmationMethod.PINCH, planner.state.value.currentConfirmation?.method)
    }

    @Test
    fun confirmPlanMovesDraftToAwaitingConfirmation() {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("capture", listOf(CaptureSpatialMomentCommand(CaptureKind.CLIP_15S)))
        assertEquals(WorkflowPlanStatus.DRAFT, planner.state.value.currentStatus)
        assertTrue(planner.confirmPlan(plan.planId))
        assertEquals(WorkflowPlanStatus.AWAITING_CONFIRMATION, planner.state.value.currentStatus)
        assertTrue(planner.state.value.isConfirmed)
    }

    @Test
    fun confirmAndExecuteHighRiskPlanRunsAfterConfirmation() = runTest {
        val planner = AgenticWorkflowPlanner()
        val recorded = mutableListOf<AuraCommand>()
        val plan = planner.createPlan("snapshot", listOf(LoadWorkspaceSnapshotCommand("work")))
        val result = planner.confirmAndExecute(plan.planId, okExecutor(recorded), ConfirmationMethod.PINCH)
        assertEquals(WorkflowPlanStatus.COMPLETED, result.status)
        assertEquals(listOf(LoadWorkspaceSnapshotCommand("work")), recorded)
    }

    @Test
    fun rejectPlanCancelsAndBlocksExecution() = runTest {
        val planner = AgenticWorkflowPlanner()
        val recorded = mutableListOf<AuraCommand>()
        val plan = planner.createPlan("capture", listOf(CaptureSpatialMomentCommand(CaptureKind.PHOTO)))
        assertTrue(planner.rejectPlan(plan.planId))
        assertEquals(WorkflowPlanStatus.CANCELLED, planner.state.value.currentStatus)
        assertFalse(planner.state.value.isConfirmed)
        val result = planner.executePlan(plan.planId, okExecutor(recorded))
        assertEquals(WorkflowPlanStatus.CANCELLED, result.status)
        assertFalse(result.success)
        assertTrue(recorded.isEmpty())
    }

    @Test
    fun cancelPlanCancelsDraft() = runTest {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("low", listOf(OpenAppCommand("com.android.chrome")))
        assertTrue(planner.cancelPlan(plan.planId))
        assertEquals(WorkflowPlanStatus.CANCELLED, planner.state.value.currentStatus)
        val result = planner.executePlan(plan.planId, okExecutor())
        assertEquals(WorkflowPlanStatus.CANCELLED, result.status)
        assertFalse(result.success)
    }

    @Test
    fun cancelPlanReturnsFalseForCompletedPlan() = runTest {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("low", listOf(OpenAppCommand("com.android.chrome")))
        planner.executePlan(plan.planId, okExecutor())
        assertFalse(planner.cancelPlan(plan.planId))
        assertEquals(WorkflowPlanStatus.COMPLETED, planner.state.value.currentStatus)
    }

    @Test
    fun executingStatusVisibleInsideExecutorCallback() = runTest {
        val planner = AgenticWorkflowPlanner()
        val observedStatuses = mutableListOf<WorkflowPlanStatus?>()
        val plan = planner.createPlan("status", listOf(OpenAppCommand("com.android.chrome")))
        planner.executePlan(plan.planId, { command ->
            observedStatuses += planner.state.value.currentStatus
            AuraCommandResult(true, "ok ${command.name}")
        })
        assertEquals(listOf(WorkflowPlanStatus.EXECUTING), observedStatuses)
    }

    // ── Mid-chain rollback ───────────────────────────────────────────────────

    @Test
    fun midChainFailureRollsBackInverseCommandsInReverseOrder() = runTest {
        val planner = AgenticWorkflowPlanner(
            initialState = AuraWorkspaceState(
                mode = AuraMode.COMMAND_CENTER,
                hardware = AuraHardwareState(dimmingLevel = 2, refreshRateHz = 90),
            ),
        )
        val recorded = mutableListOf<AuraCommand>()
        val plan = planner.createPlan(
            "rollback",
            listOf(
                SwitchModeCommand(AuraMode.FOCUS_POD),
                SetElectrochromicDimmingCommand(level = 4),
                SetRefreshRateCommand(120),
                OpenAppCommand("com.spotify.music"),
            ),
        )
        var calls = 0
        val result = planner.executePlan(plan.planId, { command ->
            calls++
            recorded += command
            if (calls == 4) {
                AuraCommandResult(false, "spotify unavailable")
            } else {
                AuraCommandResult(true, "ok")
            }
        })
        assertFalse(result.success)
        assertEquals(WorkflowPlanStatus.PARTIAL_ROLLED_BACK, result.status)
        assertEquals(3, result.failedStepIndex)
        assertEquals(listOf(0, 1, 2), result.executedStepIndices)
        assertEquals(listOf(2, 1, 0), result.rolledBackStepIndices)
        assertEquals(3, result.rollbackResults.size)
        assertTrue(result.rollbackResults.all { it.success })
        // Forward commands then inverses of the executed steps in reverse order.
        // SwitchMode(FOCUS_POD) changed dimming to 3 and refresh to 90, so the
        // chained inverses restore 3/90 first and then the original mode.
        assertEquals(
            listOf(
                SwitchModeCommand(AuraMode.FOCUS_POD),
                SetElectrochromicDimmingCommand(level = 4),
                SetRefreshRateCommand(120),
                OpenAppCommand("com.spotify.music"),
                SetRefreshRateCommand(90),
                SetElectrochromicDimmingCommand(level = 3),
                SwitchModeCommand(AuraMode.COMMAND_CENTER),
            ),
            recorded,
        )
        assertEquals(WorkflowPlanStatus.PARTIAL_ROLLED_BACK, planner.state.value.currentStatus)
        assertFalse(planner.state.value.canUndo)
    }

    @Test
    fun midChainFailureWithRollbackDisabledDoesNotRunInverses() = runTest {
        val planner = AgenticWorkflowPlanner()
        val recorded = mutableListOf<AuraCommand>()
        val plan = planner.createPlan(
            "no rollback",
            listOf(SetRefreshRateCommand(120), OpenAppCommand("com.spotify.music")),
        )
        val result = planner.executePlan(
            plan.planId,
            { command ->
                recorded += command
                if (command is OpenAppCommand) AuraCommandResult(false, "no app") else AuraCommandResult(true, "ok")
            },
            rollbackOnFailure = false,
        )
        assertEquals(WorkflowPlanStatus.FAILED, result.status)
        assertTrue(result.rollbackResults.isEmpty())
        assertEquals(listOf(SetRefreshRateCommand(120), OpenAppCommand("com.spotify.music")), recorded)
    }

    @Test
    fun firstStepFailureEndsFailedWithoutRollback() = runTest {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("first fails", listOf(SetRefreshRateCommand(120)))
        val result = planner.executePlan(plan.planId, { AuraCommandResult(false, "nope") })
        assertEquals(WorkflowPlanStatus.FAILED, result.status)
        assertEquals(0, result.failedStepIndex)
        assertTrue(result.executedStepIndices.isEmpty())
        assertTrue(result.rollbackResults.isEmpty())
    }

    @Test
    fun executorExceptionIsCaughtAndRolledBack() = runTest {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan(
            "exception",
            listOf(SetRefreshRateCommand(120), OpenAppCommand("com.spotify.music")),
        )
        var count = 0
        val result = planner.executePlan(plan.planId, { command ->
            count++
            if (count == 2) throw IllegalStateException("boom")
            AuraCommandResult(true, "ok ${command.name}")
        })
        assertEquals(WorkflowPlanStatus.PARTIAL_ROLLED_BACK, result.status)
        assertEquals(1, result.failedStepIndex)
        assertEquals(listOf(0), result.rolledBackStepIndices)
        assertTrue(result.rollbackResults.single().success)
    }

    @Test
    fun rollbackSkipsIrreversibleStepAndStillReportsPartial() = runTest {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan(
            "partial",
            listOf(
                SetRefreshRateCommand(120),
                RecenterSpaceCommand(),
                OpenAppCommand("com.spotify.music"),
            ),
        )
        var count = 0
        val result = planner.executePlan(plan.planId, {
            count++
            if (count == 3) AuraCommandResult(false, "fail") else AuraCommandResult(true, "ok")
        })
        assertEquals(WorkflowPlanStatus.PARTIAL_ROLLED_BACK, result.status)
        assertEquals(listOf(0), result.rolledBackStepIndices)
        assertEquals(1, result.rollbackResults.size)
    }

    @Test
    fun partialRollbackRestoresSimulatedWorkspaceState() = runTest {
        val initialState = AuraWorkspaceState(
            mode = AuraMode.COMMAND_CENTER,
            hardware = AuraHardwareState(refreshRateHz = 90, dimmingLevel = 2),
        )
        val planner = AgenticWorkflowPlanner(initialState = initialState)
        val plan = planner.createPlan(
            "restore",
            listOf(
                SwitchModeCommand(AuraMode.HYPER_GAMING),
                SetRefreshRateCommand(120),
                OpenAppCommand("com.spotify.music"),
            ),
        )
        val stateBefore = planner.state.value.workspaceState
        planner.executePlan(plan.planId, { command ->
            if (command is OpenAppCommand) AuraCommandResult(false, "fail") else AuraCommandResult(true, "ok")
        })
        assertEquals(AuraMode.COMMAND_CENTER, planner.state.value.workspaceState.mode)
        assertEquals(90, planner.state.value.workspaceState.hardware.refreshRateHz)
        assertEquals(2, planner.state.value.workspaceState.hardware.dimmingLevel)
        assertEquals(stateBefore.windows.size, planner.state.value.workspaceState.windows.size)
    }

    // ── Undo / redo stack ────────────────────────────────────────────────────

    @Test
    fun undoRevertsWholeWorkflowInReverseOrder() = runTest {
        val planner = AgenticWorkflowPlanner(
            initialState = AuraWorkspaceState(
                mode = AuraMode.COMMAND_CENTER,
                hardware = AuraHardwareState(dimmingLevel = 2, refreshRateHz = 90),
            ),
        )
        val plan = planner.createPlan(
            "morning",
            listOf(
                OpenAppCommand("com.android.chrome"),
                SwitchModeCommand(AuraMode.FOCUS_POD),
                SetRefreshRateCommand(120),
            ),
        )
        planner.executePlan(plan.planId, okExecutor())
        assertTrue(planner.state.value.canUndo)
        assertEquals(1, planner.state.value.undoDepth)

        val undoCommands = mutableListOf<AuraCommand>()
        val undoResult = planner.undo(okExecutor(undoCommands))
        assertTrue(undoResult.success)
        assertEquals(HistoryAction.UNDO, undoResult.action)
        assertEquals(plan.planId, undoResult.planId)
        assertEquals(
            listOf(
                SetRefreshRateCommand(90),
                SwitchModeCommand(AuraMode.COMMAND_CENTER),
                CloseAppCommand(titleMatch = "com.android.chrome"),
            ),
            undoCommands,
        )
        assertFalse(planner.state.value.canUndo)
        assertTrue(planner.state.value.canRedo)
        assertEquals(1, planner.state.value.redoDepth)
        assertEquals(90, planner.state.value.workspaceState.hardware.refreshRateHz)
        assertEquals(AuraMode.COMMAND_CENTER, planner.state.value.workspaceState.mode)
    }

    @Test
    fun redoReappliesWorkflowAndRestoresUndoStack() = runTest {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan(
            "redo me",
            listOf(SetRefreshRateCommand(120), SetDisplayBrightnessCommand(35)),
        )
        planner.executePlan(plan.planId, okExecutor())
        planner.undo(okExecutor())
        assertTrue(planner.state.value.canRedo)
        assertFalse(planner.state.value.canUndo)

        val redoCommands = mutableListOf<AuraCommand>()
        val redoResult = planner.redo(okExecutor(redoCommands))
        assertTrue(redoResult.success)
        assertEquals(HistoryAction.REDO, redoResult.action)
        assertEquals(listOf(SetRefreshRateCommand(120), SetDisplayBrightnessCommand(35)), redoCommands)
        assertTrue(planner.state.value.canUndo)
        assertFalse(planner.state.value.canRedo)
        assertEquals(120, planner.state.value.workspaceState.hardware.refreshRateHz)
        assertEquals(35, planner.state.value.workspaceState.hardware.brightnessPercent)
    }

    @Test
    fun newWorkflowClearsRedoStack() = runTest {
        val planner = AgenticWorkflowPlanner()
        val first = planner.createPlan("first", listOf(SetRefreshRateCommand(120)))
        planner.executePlan(first.planId, okExecutor())
        planner.undo(okExecutor())
        assertTrue(planner.state.value.canRedo)

        val second = planner.createPlan("second", listOf(SetDisplayBrightnessCommand(40)))
        planner.executePlan(second.planId, okExecutor())
        assertTrue(planner.state.value.canUndo)
        assertFalse(planner.state.value.canRedo)
    }

    @Test
    fun undoWithEmptyStackFailsGracefully() = runTest {
        val planner = AgenticWorkflowPlanner()
        val result = planner.undo(okExecutor())
        assertFalse(result.success)
        assertEquals(HistoryAction.UNDO, result.action)
        assertTrue(result.message.contains("Nothing to undo"))
        assertTrue(result.executedCommands.isEmpty())
    }

    @Test
    fun redoWithEmptyStackFailsGracefully() = runTest {
        val planner = AgenticWorkflowPlanner()
        val result = planner.redo(okExecutor())
        assertFalse(result.success)
        assertEquals(HistoryAction.REDO, result.action)
        assertTrue(result.message.contains("Nothing to redo"))
    }

    @Test
    fun multipleWorkflowsUndoInLifoOrder() = runTest {
        val planner = AgenticWorkflowPlanner()
        val first = planner.createPlan("first", listOf(SetRefreshRateCommand(120)))
        val second = planner.createPlan("second", listOf(SetRefreshRateCommand(72)))
        planner.executePlan(first.planId, okExecutor())
        planner.executePlan(second.planId, okExecutor())
        assertEquals(2, planner.state.value.undoDepth)

        val undoOne = mutableListOf<AuraCommand>()
        val r1 = planner.undo(okExecutor(undoOne))
        assertEquals(second.planId, r1.planId)
        assertEquals(listOf(SetRefreshRateCommand(90)), undoOne)
        assertEquals(1, planner.state.value.undoDepth)

        val undoTwo = mutableListOf<AuraCommand>()
        val r2 = planner.undo(okExecutor(undoTwo))
        assertEquals(first.planId, r2.planId)
        assertEquals(listOf(SetRefreshRateCommand(90)), undoTwo)
        assertFalse(planner.state.value.canUndo)
        assertEquals(2, planner.state.value.redoDepth)
    }

    @Test
    fun undoStackIsBoundedToTwentyEntries() = runTest {
        val planner = AgenticWorkflowPlanner()
        repeat(25) { index ->
            val plan = planner.createPlan("p$index", listOf(SetRefreshRateCommand(if (index % 2 == 0) 120 else 72)))
            planner.executePlan(plan.planId, okExecutor())
        }
        assertEquals(20, planner.state.value.undoStack.size)
        assertEquals(20, planner.state.value.undoDepth)
        assertEquals(WorkflowPlanStatus.COMPLETED, planner.state.value.currentStatus)
    }

    @Test
    fun redoStackIsBoundedToTwentyEntries() = runTest {
        val planner = AgenticWorkflowPlanner(historyDepth = 20)
        repeat(22) { index ->
            val plan = planner.createPlan("p$index", listOf(SetRefreshRateCommand(if (index % 2 == 0) 120 else 72)))
            planner.executePlan(plan.planId, okExecutor())
        }
        repeat(20) { planner.undo(okExecutor()) }
        assertEquals(20, planner.state.value.redoStack.size)
        val extraUndo = planner.undo(okExecutor())
        assertFalse(extraUndo.success)
        assertEquals(20, planner.state.value.redoStack.size)
    }

    @Test
    fun customHistoryDepthIsRespected() = runTest {
        val planner = AgenticWorkflowPlanner(historyDepth = 3)
        repeat(5) { index ->
            val plan = planner.createPlan("p$index", listOf(SetRefreshRateCommand(120)))
            planner.executePlan(plan.planId, okExecutor())
        }
        assertEquals(3, planner.state.value.undoDepth)
    }

    @Test
    fun undoFailureKeepsEntryOnStackAndReportsFailure() = runTest {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("fail undo", listOf(SetRefreshRateCommand(120)))
        planner.executePlan(plan.planId, okExecutor())
        val failed = planner.undo { AuraCommandResult(false, "hardware busy") }
        assertFalse(failed.success)
        assertTrue(failed.message.contains("hardware busy"))
        assertEquals(1, planner.state.value.undoDepth)
        assertEquals(0, planner.state.value.redoDepth)
        assertFalse(planner.state.value.canRedo)
    }

    @Test
    fun irreversibleOnlyPlanDoesNotPushUndoEntry() = runTest {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("capture", listOf(CaptureSpatialMomentCommand(CaptureKind.PHOTO)))
        planner.confirmPlan(plan.planId)
        val result = planner.executePlan(plan.planId, okExecutor())
        assertTrue(result.success)
        assertFalse(result.undoEntryAdded)
        assertFalse(planner.state.value.canUndo)
        assertEquals(0, planner.state.value.undoDepth)
    }

    @Test
    fun handleVoiceCommandUndoThatTriggersUndo() = runTest {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("undo phrase", listOf(SetRefreshRateCommand(120)))
        planner.executePlan(plan.planId, okExecutor())
        val undoCommands = mutableListOf<AuraCommand>()
        val result = planner.handleVoiceCommand("Undo that!", okExecutor(undoCommands))
        assertNotNull(result)
        assertTrue(result!!.success)
        assertEquals(HistoryAction.UNDO, result.action)
        assertEquals(listOf(SetRefreshRateCommand(90)), undoCommands)
        assertTrue(planner.state.value.canRedo)
    }

    @Test
    fun handleVoiceCommandRedoThatTriggersRedo() = runTest {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("redo phrase", listOf(SetRefreshRateCommand(120)))
        planner.executePlan(plan.planId, okExecutor())
        planner.handleVoiceCommand("Undo that", okExecutor())
        val redoCommands = mutableListOf<AuraCommand>()
        val result = planner.handleVoiceCommand("Redo that.", okExecutor(redoCommands))
        assertNotNull(result)
        assertTrue(result!!.success)
        assertEquals(HistoryAction.REDO, result.action)
        assertEquals(listOf(SetRefreshRateCommand(120)), redoCommands)
    }

    @Test
    fun handleVoiceCommandUnrelatedPhraseReturnsNull() = runTest {
        val planner = AgenticWorkflowPlanner()
        val result = planner.handleVoiceCommand("Open Chrome", okExecutor())
        assertNull(result)
    }

    @Test
    fun handleVoiceCommandBusOverloadWorks() = runTest {
        val planner = AgenticWorkflowPlanner()
        val bus = InMemoryAuraCommandBus()
        val recorded = mutableListOf<AuraCommand>()
        bus.addHandler { command ->
            recorded += command
            AuraCommandResult(true, "ok")
        }
        val plan = planner.createPlan("bus undo", listOf(SetRefreshRateCommand(120)))
        planner.executePlan(plan.planId, bus)
        val result = planner.handleVoiceCommand("undo that", bus)
        assertNotNull(result)
        assertTrue(result!!.success)
        assertEquals(SetRefreshRateCommand(90), recorded.last())
    }

    @Test
    fun clearHistoryEmptiesStacks() = runTest {
        val planner = AgenticWorkflowPlanner()
        val plan = planner.createPlan("clear", listOf(SetRefreshRateCommand(120)))
        planner.executePlan(plan.planId, okExecutor())
        planner.clearHistory()
        assertFalse(planner.state.value.canUndo)
        assertFalse(planner.state.value.canRedo)
        assertNull(planner.state.value.lastHistoryResult)
    }

    // ── Workspace state / simulator / constructor helpers ────────────────────

    @Test
    fun plannerInitialWorkspaceStateUsedByDefault() {
        val state = AuraWorkspaceState(hardware = AuraHardwareState(refreshRateHz = 72))
        val planner = AgenticWorkflowPlanner(state)
        assertEquals(state, planner.snapshotWorkspaceState())

        val plan = planner.createPlan("hz", listOf(SetRefreshRateCommand(120)))
        assertEquals(SetRefreshRateCommand(72), plan.steps.single().inverseCommand)
    }

    @Test
    fun setWorkspaceStateUpdatesSnapshot() {
        val planner = AgenticWorkflowPlanner()
        val updated = AuraWorkspaceState(hardware = AuraHardwareState(dimmingLevel = 4))
        planner.setWorkspaceState(updated)
        assertEquals(updated, planner.snapshotWorkspaceState())
        assertEquals(updated, planner.state.value.workspaceState)
        planner.updateWorkspaceState(AuraWorkspaceState(hardware = AuraHardwareState(dimmingLevel = 1)))
        assertEquals(1, planner.state.value.workspaceState.hardware.dimmingLevel)
    }

    @Test
    fun busConstructorSeedsWorkspaceState() {
        val bus = InMemoryAuraCommandBus(AuraWorkspaceState(hardware = AuraHardwareState(brightnessPercent = 33)))
        val planner = AgenticWorkflowPlanner(bus)
        assertEquals(33, planner.snapshotWorkspaceState().hardware.brightnessPercent)
    }

    @Test
    fun simulateCommandUpdatesRevisionAndState() {
        val planner = AgenticWorkflowPlanner()
        val start = AuraWorkspaceState(revision = 5)
        val next = planner.simulateCommand(start, SwitchModeCommand(AuraMode.IMAX_CINEMA))
        assertEquals(6L, next.revision)
        assertEquals(AuraMode.IMAX_CINEMA, next.mode)
        assertEquals(WorkspaceLayout.CINEMA_HERO, next.layout)
        assertEquals(5, next.hardware.dimmingLevel)
        assertEquals(90, next.hardware.refreshRateHz)
    }

    @Test
    fun simulateCommandTracksWindowLifecycle() {
        val planner = AgenticWorkflowPlanner()
        val start = AuraWorkspaceState()
        val opened = planner.simulateCommand(start, OpenAppCommand("com.android.chrome"))
        assertEquals(1, opened.windows.size)
        assertEquals(1, opened.windows.count { it.focused })
        val closed = planner.simulateCommand(opened, CloseAppCommand(titleMatch = "com.android.chrome"))
        assertTrue(closed.windows.isEmpty())
        assertNull(closed.focusedWindowId)
    }

    @Test
    fun unknownPlanExecutionFailsGracefully() = runTest {
        val planner = AgenticWorkflowPlanner()
        val result = planner.executePlan("does-not-exist", okExecutor())
        assertEquals(WorkflowPlanStatus.FAILED, result.status)
        assertFalse(result.success)
        assertTrue(result.message.contains("Unknown workflow plan"))
    }

    @Test
    fun completedPlanCannotBeExecutedTwice() = runTest {
        val planner = AgenticWorkflowPlanner()
        val recorded = mutableListOf<AuraCommand>()
        val plan = planner.createPlan("once", listOf(SetRefreshRateCommand(120)))
        planner.executePlan(plan.planId, okExecutor(recorded))
        val second = planner.executePlan(plan.planId, okExecutor(recorded))
        assertFalse(second.success)
        assertEquals(WorkflowPlanStatus.COMPLETED, second.status)
        assertEquals(1, recorded.size)
        assertEquals(1, planner.state.value.undoDepth)
    }

    @Test
    fun themeResetHighRiskFlowRequiresConfirmation() = runTest {
        val planner = AgenticWorkflowPlanner()
        val straightTest = okExecutor()
        var executed = false
        val plan = planner.createPlan("reset theme", listOf(CustomizeThemeCommand()))
        val blocked = planner.executePlan(plan.planId) { command ->
            executed = true
            straightTest(command)
        }
        assertTrue(blocked.awaitingConfirmation)
        assertFalse(executed)
        planner.confirmPlan(plan.planId, ConfirmationMethod.PINCH)
        val done = planner.executePlan(plan.planId) { command -> straightTest(command) }
        assertTrue(done.success)
    }

    @Test
    fun toolchainTenStepPlanProducesAllInversesAndUndoRedo() = runTest {
        val planner = AgenticWorkflowPlanner(
            initialState = AuraWorkspaceState(
                mode = AuraMode.COMMAND_CENTER,
                hardware = AuraHardwareState(dimmingLevel = 2, refreshRateHz = 90, brightnessPercent = 80),
            ),
        )
        val commands = listOf(
            OpenAppCommand("com.android.chrome"),
            OpenAppCommand("com.spotify.music"),
            FocusWindowCommand(titleMatch = "chrome"),
            MoveResizeWindowCommand("sim-win-1-1", x = 0.4f),
            SwitchModeCommand(AuraMode.FOCUS_POD),
            SetElectrochromicDimmingCommand(level = 3),
            SetRefreshRateCommand(120),
            SetDisplayBrightnessCommand(65),
            ArrangeWorkspaceCommand(WorkspaceLayout.STACKED_FOCUS, curvatureDeg = 14f),
            ListOpenWindowsCommand,
        )
        val plan = planner.createPlan("full day", commands)
        assertEquals(10, plan.steps.size)
        assertTrue(plan.steps.dropLast(1).all { it.reversible && it.inverseCommand != null })
        assertTrue(plan.steps.last().reversible)
        assertEquals(9, plan.steps.mapNotNull { it.inverseCommand }.size)
        val executed = mutableListOf<AuraCommand>()
        val result = planner.executePlan(plan.planId, okExecutor(executed))
        assertTrue(result.success)
        assertEquals(plan.steps.map { it.command }, executed)
        assertTrue(planner.state.value.canUndo)

        val undone = mutableListOf<AuraCommand>()
        val undoResult = planner.undo(okExecutor(undone))
        assertTrue(undoResult.success)
        assertEquals(9, undone.size)
        assertTrue(planner.state.value.canRedo)
    }
}
