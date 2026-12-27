package com.bloodaura.voice.macros

import com.bloodaura.core.protocol.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class VoiceMacroEngineTest {

    // ── Built-in catalogue ───────────────────────────────────────────────────

    @Test
    fun builtInCatalogExposesEightFlagshipRoutines() {
        assertEquals(8, BuiltInVoiceMacros.ALL.size)
        assertEquals(
            listOf(
                "Movie Night",
                "Code Mode",
                "Boss Fight",
                "Blood XR Arcade",
                "Zen Focus",
                "Clear Eyes",
                "Party Hub",
                "Battery Saver",
            ),
            BuiltInVoiceMacros.ALL.map { it.name },
        )
        assertEquals(8, BuiltInVoiceMacros.ALL.map { it.id }.toSet().size)
        BuiltInVoiceMacros.ALL.forEach { macro ->
            assertTrue(macro.builtIn)
            assertTrue("${macro.name} should have trigger phrases", macro.triggerPhrases.isNotEmpty())
            assertTrue("${macro.name} should have steps", macro.steps.isNotEmpty())
            assertTrue(macro.spokenConfirmation.isNotBlank())
            assertTrue(macro.iconGlyph.isNotBlank())
        }
        BuiltInVoiceMacros.ALL.forEach { macro ->
            assertTrue(BuiltInVoiceMacros.byId(macro.id) === macro)
        }
    }

    // ── All eight built-in routines ──────────────────────────────────────────

    @Test
    fun movieNightRunsImaxPlexCinemaBassAndOscarVoice() = runTest {
        val bus = MacroTestBus()
        val engine = VoiceMacroEngine(bus)
        val report = engine.executeMacroById(BuiltInVoiceMacros.MOVIE_NIGHT_ID)

        assertTrue(report.succeeded)
        assertEquals(5, report.stepResults.size)
        assertTrue(report.stepResults.all { it.success && !it.skipped && !it.rolledBack })
        assertEquals(
            BuiltInVoiceMacros.byId(BuiltInVoiceMacros.MOVIE_NIGHT_ID)!!.spokenConfirmation,
            report.spokenSummary,
        )
        assertTrue(report.elapsedMs >= 0L)
        assertEquals(bus.dispatched.map { it.name }, report.stepResults.map { it.commandName })

        val commands = bus.dispatched
        assertTrue(commands.any { it is SwitchModeCommand && it.mode == AuraMode.IMAX_CINEMA })
        assertTrue(commands.any { it is SetElectrochromicDimmingCommand && it.level == 5 })
        val plex = commands.filterIsInstance<OpenAppCommand>().single { it.target.contains("plex", ignoreCase = true) }
        assertEquals(WindowKind.MEDIA_PLAYER, plex.kind)
        assertTrue(commands.any { it is AudioControlCommand && it.eqPreset == AudioEqPreset.CINEMA_BASS })
        assertTrue(commands.any { it is SetVoicePersonaCommand && it.voiceId == "oscar" })

        val state = bus.state.value
        assertEquals(AuraMode.IMAX_CINEMA, state.mode)
        assertEquals(5, state.hardware.dimmingLevel)
        assertEquals(AudioEqPreset.CINEMA_BASS, state.audio.eqPreset)
        assertEquals("oscar", state.voice.voiceId)
    }

    @Test
    fun codeModeRunsCommandCenterGithubTerminalDocsAndPanoramicArc() = runTest {
        val bus = MacroTestBus()
        val engine = VoiceMacroEngine(bus)
        val report = engine.executeMacroById(BuiltInVoiceMacros.CODE_MODE_ID)

        assertTrue(report.succeeded)
        assertEquals(6, report.stepResults.size)
        val commands = bus.dispatched
        assertTrue(commands.any { it is SwitchModeCommand && it.mode == AuraMode.COMMAND_CENTER })
        assertTrue(commands.any { it is SetElectrochromicDimmingCommand && it.level == 2 })

        val openTargets = commands.filterIsInstance<OpenAppCommand>().map { it.target.lowercase() }
        assertTrue(openTargets.any { it.contains("github") })
        assertTrue(openTargets.any { it.contains("terminal") })
        assertTrue(openTargets.any { it.contains("docs") })

        val arrange = commands.filterIsInstance<ArrangeWorkspaceCommand>().single()
        assertEquals(WorkspaceLayout.PANORAMIC_ARC, arrange.layout)
        assertEquals(WorkspaceLayout.PANORAMIC_ARC, bus.state.value.layout)
        assertEquals(AuraMode.COMMAND_CENTER, bus.state.value.mode)
        assertEquals(2, bus.state.value.hardware.dimmingLevel)
    }

    @Test
    fun bossFightRunsHyperGaming120HzDpInHudCrosshairAndGamingEq() = runTest {
        val bus = MacroTestBus()
        val engine = VoiceMacroEngine(bus)
        val report = engine.executeMacroById(BuiltInVoiceMacros.BOSS_FIGHT_ID)

        assertTrue(report.succeeded)
        assertEquals(5, report.stepResults.size)
        val commands = bus.dispatched
        assertTrue(commands.any { it is SwitchModeCommand && it.mode == AuraMode.HYPER_GAMING })
        assertTrue(commands.any { it is SetRefreshRateCommand && it.hz == 120 })
        val dpIn = commands.filterIsInstance<OpenAppCommand>().single()
        assertEquals(WindowKind.DP_IN_STREAM, dpIn.kind)
        assertTrue(dpIn.target.contains("dp", ignoreCase = true))

        val gaming = commands.filterIsInstance<GamingProfileCommand>().single()
        assertTrue(gaming.dpInEnabled == true)
        assertTrue(gaming.lowLatencyMode == true)
        assertTrue(gaming.fpsOverlay == true)
        assertTrue(gaming.crosshairHud == true)
        assertTrue(commands.any { it is AudioControlCommand && it.eqPreset == AudioEqPreset.GAMING_FOOTSTEPS })

        val state = bus.state.value
        assertEquals(AuraMode.HYPER_GAMING, state.mode)
        assertEquals(120, state.hardware.refreshRateHz)
        assertTrue(state.gaming.dpInEnabled)
        assertTrue(state.gaming.fpsOverlay)
        assertTrue(state.gaming.crosshairHud)
        assertEquals(AudioEqPreset.GAMING_FOOTSTEPS, state.audio.eqPreset)
    }

    @Test
    fun bloodXrArcadeRunsSpatialSandboxAuraPulseAndCrimsonNebula() = runTest {
        val bus = MacroTestBus()
        val engine = VoiceMacroEngine(bus)
        val report = engine.executeMacroById(BuiltInVoiceMacros.BLOOD_XR_ARCADE_ID)

        assertTrue(report.succeeded)
        assertEquals(4, report.stepResults.size)
        val commands = bus.dispatched
        assertTrue(commands.any { it is SwitchModeCommand && it.mode == AuraMode.SPATIAL_PARTY })
        assertTrue(commands.any { it is SetElectrochromicDimmingCommand && it.level == 1 })
        val launch = commands.filterIsInstance<LaunchBloodXrWorldCommand>().single()
        assertEquals("aura-pulse", launch.worldId)
        assertTrue(launch.immersive)
        val mutate = commands.filterIsInstance<MutateXrSceneCommand>().single()
        assertEquals(XrBackdrop.CRIMSON_NEBULA, mutate.backdrop)

        val state = bus.state.value
        assertEquals(AuraMode.SPATIAL_PARTY, state.mode)
        assertEquals(1, state.hardware.dimmingLevel)
        assertEquals(XrBackdrop.CRIMSON_NEBULA, state.xrScene.backdrop)
    }

    @Test
    fun zenFocusRunsFocusPodVoiceClarityAndHarukaVoice() = runTest {
        val bus = MacroTestBus()
        val engine = VoiceMacroEngine(bus)
        val report = engine.executeMacroById(BuiltInVoiceMacros.ZEN_FOCUS_ID)

        assertTrue(report.succeeded)
        assertEquals(4, report.stepResults.size)
        val commands = bus.dispatched
        assertTrue(commands.any { it is SwitchModeCommand && it.mode == AuraMode.FOCUS_POD })
        assertTrue(commands.any { it is SetElectrochromicDimmingCommand && it.level == 3 })
        assertTrue(commands.any { it is AudioControlCommand && it.eqPreset == AudioEqPreset.VOICE_CLARITY })
        assertTrue(commands.any { it is SetVoicePersonaCommand && it.voiceId == "haruka" })

        val state = bus.state.value
        assertEquals(AuraMode.FOCUS_POD, state.mode)
        assertEquals(3, state.hardware.dimmingLevel)
        assertEquals(AudioEqPreset.VOICE_CLARITY, state.audio.eqPreset)
        assertEquals("haruka", state.voice.voiceId)
    }

    @Test
    fun clearEyesClearsDimmingParksNonPinnedWindowsAndMutes() = runTest {
        val bus = MacroTestBus(
            AuraWorkspaceState(
                windows = listOf(
                    SpatialWindow(
                        id = "win-chrome",
                        title = "Chrome",
                        kind = WindowKind.WEB_PANEL,
                        target = "chrome",
                        pinned = false,
                    ),
                    SpatialWindow(
                        id = "win-pinned",
                        title = "Pinned HUD",
                        kind = WindowKind.ANDROID_APP,
                        target = "com.example.hud",
                        pinned = true,
                    ),
                ),
                focusedWindowId = "win-chrome",
            ),
        )
        val engine = VoiceMacroEngine(bus)
        val report = engine.executeMacroById(BuiltInVoiceMacros.CLEAR_EYES_ID)

        assertTrue(report.succeeded)
        assertEquals(3, report.stepResults.size)
        val commands = bus.dispatched
        assertTrue(commands.any { it is SetElectrochromicDimmingCommand && it.level == 0 })
        val close = commands.filterIsInstance<CloseAppCommand>().single()
        assertTrue(close.closeAll)
        assertTrue(commands.any { it is AudioControlCommand && it.mute == true })

        val state = bus.state.value
        assertEquals(0, state.hardware.dimmingLevel)
        assertTrue(state.audio.muted)
        assertEquals(listOf("win-pinned"), state.windows.map { it.id })
    }

    @Test
    fun partyHubRunsSpatialSandboxSpotifyDiscordYouTubeAndCarouselRing() = runTest {
        val bus = MacroTestBus()
        val engine = VoiceMacroEngine(bus)
        val report = engine.executeMacroById(BuiltInVoiceMacros.PARTY_HUB_ID)

        assertTrue(report.succeeded)
        assertEquals(5, report.stepResults.size)
        val commands = bus.dispatched
        assertTrue(commands.any { it is SwitchModeCommand && it.mode == AuraMode.SPATIAL_PARTY })
        val openTargets = commands.filterIsInstance<OpenAppCommand>().map { it.target.lowercase() }
        assertTrue(openTargets.any { it.contains("spotify") })
        assertTrue(openTargets.any { it.contains("discord") })
        assertTrue(openTargets.any { it.contains("youtube") })
        val arrange = commands.filterIsInstance<ArrangeWorkspaceCommand>().single()
        assertEquals(WorkspaceLayout.CAROUSEL_RING, arrange.layout)
        assertEquals(WorkspaceLayout.CAROUSEL_RING, bus.state.value.layout)
    }

    @Test
    fun batterySaverRuns72Hz45PercentDim2AndHibernatesPanels() = runTest {
        val bus = MacroTestBus()
        val engine = VoiceMacroEngine(bus)
        val report = engine.executeMacroById(BuiltInVoiceMacros.BATTERY_SAVER_ID)

        assertTrue(report.succeeded)
        assertEquals(4, report.stepResults.size)
        val commands = bus.dispatched
        assertTrue(commands.any { it is SetRefreshRateCommand && it.hz == 72 })
        assertTrue(commands.any { it is SetDisplayBrightnessCommand && it.percent == 45 })
        assertTrue(commands.any { it is SetElectrochromicDimmingCommand && it.level == 2 })
        val close = commands.filterIsInstance<CloseAppCommand>().single()
        assertTrue(close.closeAll)

        val state = bus.state.value
        assertEquals(72, state.hardware.refreshRateHz)
        assertEquals(45, state.hardware.brightnessPercent)
        assertEquals(2, state.hardware.dimmingLevel)
    }

    @Test
    fun unknownMacroIdReturnsFailureReport() = runTest {
        val engine = VoiceMacroEngine(MacroTestBus())
        val report = engine.executeMacroById("does-not-exist")
        assertFalse(report.succeeded)
        assertEquals(0, report.stepResults.size)
        assertNotNull(report.error)
        assertTrue(report.spokenSummary.contains("does-not-exist"))
    }

    // ── Custom macro CRUD, JSON export/import and persistence ────────────────

    @Test
    fun customMacroCrudAndJsonExportImportRoundTrip() = runTest {
        val bus = MacroTestBus()
        val engine = VoiceMacroEngine(bus)
        val created = engine.createCustomMacro(
            name = "Debug Session",
            triggerPhrases = listOf("debug session", "debug mode"),
            steps = listOf(
                SwitchModeCommand(AuraMode.COMMAND_CENTER),
                OpenAppCommand(target = "terminal"),
                SetElectrochromicDimmingCommand(level = 3),
            ),
            spokenConfirmation = "Debug session ready.",
            iconGlyph = "🐞",
            id = "custom-debug-session",
        )

        assertFalse(created.builtIn)
        assertEquals("custom-debug-session", created.id)
        assertEquals(created, engine.getMacro("custom-debug-session"))
        assertEquals(listOf(created), engine.customMacros.value)
        assertTrue(engine.listMacros().any { it.id == "custom-debug-session" })
        assertTrue(engine.listMacros().any { it.id == BuiltInVoiceMacros.MOVIE_NIGHT_ID })
        assertTrue(engine.isBuiltIn(BuiltInVoiceMacros.MOVIE_NIGHT_ID))
        assertFalse(engine.isBuiltIn(created.id))

        // Auto-generated ids are unique even for same-name macros.
        val auto1 = engine.createCustomMacro(
            name = "Quick Note",
            triggerPhrases = listOf("quick note"),
            steps = listOf(OpenAppCommand("docs")),
        )
        val auto2 = engine.createCustomMacro(
            name = "Quick Note",
            triggerPhrases = listOf("quick note"),
            steps = listOf(OpenAppCommand("docs")),
        )
        assertTrue(auto1.id.startsWith("custom-quick-note"))
        assertTrue(auto2.id.startsWith("custom-quick-note"))
        assertTrue(auto1.id != auto2.id)
        assertEquals(3, engine.customMacros.value.size)
        engine.deleteCustomMacro(auto1.id)
        engine.deleteCustomMacro(auto2.id)
        assertEquals(1, engine.customMacros.value.size)

        // Voice matching + execution of custom macro.
        assertEquals(created.id, engine.match("Hey Aura, start debug session")?.macro?.id)
        assertEquals(created.id, engine.match("debug mode")?.macro?.id)
        val execution = engine.handleVoicePhrase("run debug mode")
        assertNotNull(execution)
        assertEquals(created.id, execution!!.report.macroId)
        assertTrue(execution.report.succeeded)
        assertTrue(bus.dispatched.any { it is OpenAppCommand && it.target == "terminal" })
        val dispatchedBeforeUpdate = bus.dispatched.size

        // Update existing macro in place.
        val updated = engine.saveCustomMacro(
            created.copy(
                name = "Debug Session v2",
                triggerPhrases = listOf("debug v2"),
                steps = listOf(SetElectrochromicDimmingCommand(level = 4)),
            ),
        )
        assertEquals(created.id, updated.id)
        assertEquals(1, engine.customMacros.value.size)
        assertEquals("Debug Session v2", engine.getMacro(created.id)?.name)
        assertEquals(listOf("debug v2"), engine.getMacro(created.id)?.triggerPhrases)
        assertTrue(engine.executeMacro(updated).succeeded)
        assertEquals(dispatchedBeforeUpdate + 1, bus.dispatched.size)

        // Export custom macros only.
        val exported = engine.exportCustomMacrosJson()
        assertTrue(exported.contains("Debug Session v2"))
        assertFalse(exported.contains("Movie Night"))
        assertTrue(exported.contains("set_electrochromic_dimming"))

        // Import into a fresh engine.
        val freshBus = MacroTestBus()
        val freshEngine = VoiceMacroEngine(freshBus)
        val imported = freshEngine.importMacrosJson(exported)
        assertTrue(imported.success)
        assertEquals(1, imported.importedCount)
        assertEquals(0, imported.rejectedCount)
        assertEquals(1, freshEngine.customMacros.value.size)
        val roundTripped = freshEngine.getMacro(created.id)!!
        assertEquals(updated.steps, roundTripped.steps)
        assertEquals(updated.spokenConfirmation, roundTripped.spokenConfirmation)
        assertEquals(updated.iconGlyph, roundTripped.iconGlyph)
        val importedExecution = freshEngine.handleVoicePhrase("debug v2")
        assertNotNull(importedExecution)
        assertTrue(importedExecution!!.report.succeeded)
        assertTrue(freshBus.dispatched.any { it is SetElectrochromicDimmingCommand && it.level == 4 })

        // Importing an "all macros" export skips built-ins but keeps custom macros.
        val allExported = engine.exportMacrosJson(includeBuiltIns = true, pretty = true)
        val freshEngine2 = VoiceMacroEngine(MacroTestBus())
        val allResult = freshEngine2.importMacrosJson(allExported)
        assertTrue(allResult.success)
        assertEquals(1, allResult.importedCount)
        assertEquals(8, allResult.rejectedCount)

        // Wrapper object format is accepted too.
        val wrapped = """{"macros": ${engine.exportCustomMacrosJson()}}"""
        val freshEngine3 = VoiceMacroEngine(MacroTestBus())
        val wrappedResult = freshEngine3.importMacrosJson(wrapped, replaceExisting = true)
        assertTrue(wrappedResult.success)
        assertEquals(1, wrappedResult.importedCount)

        // Malformed JSON fails gracefully without clobbering existing macros.
        val malformed = freshEngine3.importMacrosJson("{ not valid json", replaceExisting = true)
        assertFalse(malformed.success)
        assertNotNull(malformed.error)
        assertEquals(1, freshEngine3.customMacros.value.size)

        val invalidCommandJson = """[{"id":"bad","name":"Bad","triggerPhrases":["bad"],"steps":[{"name":"not_a_command","parameters":{}}],"spokenConfirmation":"x"}]"""
        val invalidCommand = freshEngine3.importMacrosJson(invalidCommandJson)
        assertFalse(invalidCommand.success)
        assertNotNull(invalidCommand.error)
        assertEquals(1, freshEngine3.customMacros.value.size)

        // Delete and guard rails.
        assertTrue(engine.deleteCustomMacro(created.id))
        assertFalse(engine.deleteCustomMacro(created.id))
        assertFalse(engine.deleteCustomMacro(BuiltInVoiceMacros.MOVIE_NIGHT_ID))
        assertNull(engine.getMacro(created.id))

        assertRejected {
            engine.saveCustomMacro(
                VoiceMacro(
                    id = BuiltInVoiceMacros.MOVIE_NIGHT_ID,
                    name = "Hijack",
                    triggerPhrases = listOf("hijack"),
                    steps = listOf(SetRefreshRateCommand(90)),
                    spokenConfirmation = "Nope.",
                ),
            )
        }
        assertRejected {
            engine.saveCustomMacro(
                VoiceMacro(
                    id = "custom-empty",
                    name = "Empty",
                    triggerPhrases = listOf("empty"),
                    steps = emptyList(),
                    spokenConfirmation = "Nothing.",
                ),
            )
        }
        assertRejected {
            engine.createCustomMacro(
                name = "No triggers",
                triggerPhrases = emptyList(),
                steps = listOf(SetRefreshRateCommand(90)),
            )
        }
    }

    @Test
    fun customMacroPersistenceRoundTripsAll24CommandTypes() = runTest {
        val allCommands: List<AuraCommand> = listOf(
            OpenAppCommand(
                target = "com.android.chrome",
                kind = WindowKind.ANDROID_APP,
                slot = WindowSlot.LEFT,
                widthMeters = 0.75f,
                aspectRatio = 1.5f,
                curveDeg = 12f,
            ),
            CloseAppCommand(windowId = "win-1", titleMatch = "Chrome"),
            FocusWindowCommand(windowId = "win-2"),
            ArrangeWorkspaceCommand(WorkspaceLayout.CINEMA_HERO, radiusMeters = 3.2f, curvatureDeg = 42f),
            MoveResizeWindowCommand("win-3", x = 0.1f, y = 0.2f, z = 2.5f, scale = 1.1f, curveDeg = 15f),
            PinWindowCommand("win-4", AnchorMode.HEAD_HUD),
            SwitchModeCommand(AuraMode.HYPER_GAMING),
            SetElectrochromicDimmingCommand(level = 4, auto = false),
            SetRefreshRateCommand(120),
            SetDisplayBrightnessCommand(65),
            MediaControlCommand(MediaAction.SEEK_FORWARD, seconds = 15f),
            AudioControlCommand(
                volumePercent = 80,
                mute = false,
                eqPreset = AudioEqPreset.CINEMA_BASS,
                spatialAnchorAudio = true,
            ),
            LaunchBloodXrWorldCommand("blood-hunt", immersive = true),
            MutateXrSceneCommand(
                accentColorHex = "#FF3B5C",
                gridIntensity = 0.5f,
                ambientParticles = true,
                backdrop = XrBackdrop.CRIMSON_NEBULA,
            ),
            GamingProfileCommand(
                dpInEnabled = true,
                lowLatencyMode = true,
                fpsOverlay = true,
                crosshairHud = true,
            ),
            SetVoicePersonaCommand(
                voiceId = "oscar",
                language = "en",
                speechRate = 1.1f,
                spatialCaptions = true,
            ),
            StartVoiceCloneCommand("My Voice", language = "en"),
            SaveWorkspaceSnapshotCommand(snapshotName = "snap-1"),
            LoadWorkspaceSnapshotCommand(snapshotName = "snap-1"),
            RecenterSpaceCommand(includePinned = true),
            ToggleHandRaysCommand(
                raysVisible = true,
                palmMenuHand = PalmMenuHand.RIGHT,
                puckTouchpadMode = PuckTouchpadMode.SCROLL_WHEEL,
            ),
            CustomizeThemeCommand(
                preset = ThemePresetId.NEON_ARCADE,
                borderGlow = 0.9f,
                panelOpacity = 0.8f,
            ),
            ListOpenWindowsCommand,
            CaptureSpatialMomentCommand(CaptureKind.CLIP_15S),
        )
        assertEquals(24, allCommands.size)
        assertEquals(AuraCommandCatalog.NAMES, allCommands.map { it.name })

        val engine = VoiceMacroEngine(MacroTestBus())
        engine.createCustomMacro(
            name = "Everything",
            triggerPhrases = listOf("everything"),
            steps = allCommands,
            spokenConfirmation = "All commands ready.",
            iconGlyph = "🌐",
            id = "custom-everything",
        )
        val json = engine.exportMacrosJson(pretty = true)
        val fresh = VoiceMacroEngine(MacroTestBus())
        val result = fresh.importMacrosJson(json)
        assertTrue(result.success)
        assertEquals(1, result.importedCount)
        assertEquals(allCommands, fresh.getMacro("custom-everything")!!.steps)

        // Importing the same JSON again without replace upserts by id.
        val again = fresh.importMacrosJson(json)
        assertTrue(again.success)
        assertEquals(1, fresh.customMacros.value.size)
    }

    @Test
    fun customMacrosPersistThroughInMemoryAndFileStores() = runTest {
        val inMemoryStore = InMemoryVoiceMacroStore()
        val engine1 = VoiceMacroEngine(MacroTestBus(), store = inMemoryStore)
        val macro = engine1.createCustomMacro(
            name = "Gaming Chat",
            triggerPhrases = listOf("gaming chat"),
            steps = listOf(OpenAppCommand("discord", kind = WindowKind.ANDROID_APP)),
            spokenConfirmation = "Chat open.",
            iconGlyph = "💬",
            id = "custom-gaming-chat",
        )
        assertNotNull(inMemoryStore.json)
        assertTrue(inMemoryStore.json!!.contains("Gaming Chat"))

        val engine2 = VoiceMacroEngine(MacroTestBus(), store = inMemoryStore)
        assertEquals(listOf(macro), engine2.customMacros.value)
        assertNotNull(engine2.getMacro("custom-gaming-chat"))
        assertEquals("custom-gaming-chat", engine2.match("gaming chat")?.macro?.id)
        assertTrue(engine2.executeMacroById("custom-gaming-chat").succeeded)

        // Update persists across restart.
        engine2.saveCustomMacro(macro.copy(triggerPhrases = listOf("chat open")))
        val engine3 = VoiceMacroEngine(MacroTestBus(), store = inMemoryStore)
        assertEquals(listOf("chat open"), engine3.getMacro("custom-gaming-chat")?.triggerPhrases)

        // Delete persists across restart.
        assertTrue(engine3.deleteCustomMacro("custom-gaming-chat"))
        val engine4 = VoiceMacroEngine(MacroTestBus(), store = inMemoryStore)
        assertTrue(engine4.customMacros.value.isEmpty())

        // File-backed store.
        val tempDir = Files.createTempDirectory("voice-macro-store").toFile()
        try {
            val file = File(tempDir, "voice/macros.json")
            val fileStore = JsonFileVoiceMacroStore(file)
            val fileEngine = VoiceMacroEngine(MacroTestBus(), store = fileStore)
            fileEngine.createCustomMacro(
                name = "File Macro",
                triggerPhrases = listOf("file macro"),
                steps = listOf(SetDisplayBrightnessCommand(30)),
                spokenConfirmation = "File macro done.",
                iconGlyph = "📄",
                id = "custom-file",
            )
            assertTrue(file.isFile)
            val reloaded = VoiceMacroEngine(MacroTestBus(), store = JsonFileVoiceMacroStore(file))
            assertEquals("File Macro", reloaded.getMacro("custom-file")?.name)
            assertEquals(listOf(SetDisplayBrightnessCommand(30)), reloaded.getMacro("custom-file")?.steps)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // ── Fuzzy trigger phrase matching ────────────────────────────────────────

    @Test
    fun fuzzyMatcherHandlesExactNormalizedSubstringAliasAndTypoVariants() {
        val engine = VoiceMacroEngine(MacroTestBus())

        // Exact trigger phrases and macro names.
        val exact = engine.match("movie night")!!
        assertEquals(BuiltInVoiceMacros.MOVIE_NIGHT_ID, exact.macro.id)
        assertEquals(MacroMatchKind.EXACT, exact.kind)
        assertEquals(BuiltInVoiceMacros.CODE_MODE_ID, engine.match("Code Mode")?.macro?.id)
        assertEquals(BuiltInVoiceMacros.BOSS_FIGHT_ID, engine.match("boss fight mode")?.macro?.id)
        assertEquals(BuiltInVoiceMacros.BLOOD_XR_ARCADE_ID, engine.match("Blood XR Arcade")?.macro?.id)

        // Normalized punctuation/case + wake words and filler stripping.
        val normalized = engine.match("Hey Aura, please start Movie Night!")!!
        assertEquals(BuiltInVoiceMacros.MOVIE_NIGHT_ID, normalized.macro.id)
        assertEquals(MacroMatchKind.EXACT, normalized.kind)
        assertEquals(BuiltInVoiceMacros.CODE_MODE_ID, engine.match("run CODE MODE now")?.macro?.id)
        assertEquals(BuiltInVoiceMacros.PARTY_HUB_ID, engine.match("turn on the party hub please")?.macro?.id)
        assertEquals(BuiltInVoiceMacros.ZEN_FOCUS_ID, engine.match("switch to focus mode")?.macro?.id)
        assertEquals(
            BuiltInVoiceMacros.BATTERY_SAVER_ID,
            engine.match("Could you please enable battery saver mode for me")?.macro?.id,
        )

        // Normalized substring (phrase inside utterance, or utterance fragment of phrase).
        val substring = engine.match("aura pulse session now")!!
        assertEquals(BuiltInVoiceMacros.BLOOD_XR_ARCADE_ID, substring.macro.id)
        assertEquals(MacroMatchKind.NORMALIZED_SUBSTRING, substring.kind)
        val fragment = engine.match("night")!!
        assertEquals(BuiltInVoiceMacros.MOVIE_NIGHT_ID, fragment.macro.id)
        assertEquals(MacroMatchKind.NORMALIZED_SUBSTRING, fragment.kind)

        // Alias matching.
        val alias = engine.match("cinema")!!
        assertEquals(BuiltInVoiceMacros.MOVIE_NIGHT_ID, alias.macro.id)
        assertEquals(MacroMatchKind.ALIAS, alias.kind)
        assertEquals(BuiltInVoiceMacros.BOSS_FIGHT_ID, engine.match("do some gaming")?.macro?.id)
        assertEquals(BuiltInVoiceMacros.ZEN_FOCUS_ID, engine.match("do not disturb")?.macro?.id)
        assertEquals(BuiltInVoiceMacros.BATTERY_SAVER_ID, engine.match("battery")?.macro?.id)
        assertEquals(BuiltInVoiceMacros.BLOOD_XR_ARCADE_ID, engine.match("play the arcade")?.macro?.id)
        assertEquals(BuiltInVoiceMacros.PARTY_HUB_ID, engine.match("social hub")?.macro?.id)

        // Word-order-insensitive matching.
        assertEquals(BuiltInVoiceMacros.MOVIE_NIGHT_ID, engine.match("night movie")?.macro?.id)
        assertEquals(BuiltInVoiceMacros.PARTY_HUB_ID, engine.match("hub party")?.macro?.id)

        // Typo tolerance.
        val typo = engine.match("movi night")!!
        assertEquals(BuiltInVoiceMacros.MOVIE_NIGHT_ID, typo.macro.id)
        assertEquals(MacroMatchKind.FUZZY, typo.kind)
        val saverTypo = engine.match("battry saver")!!
        assertEquals(BuiltInVoiceMacros.BATTERY_SAVER_ID, saverTypo.macro.id)
        assertEquals(MacroMatchKind.FUZZY, saverTypo.kind)

        // matchAll returns ranked matches for ambiguous prefixes.
        val matches = engine.matchAll("party mode")
        assertTrue(matches.isNotEmpty())
        assertEquals(BuiltInVoiceMacros.PARTY_HUB_ID, matches.first().macro.id)

        // Unrelated / weak inputs do not match.
        assertNull(engine.match(""))
        assertNull(engine.match("   "))
        assertNull(engine.match("make me a sandwich"))
        assertNull(engine.match("mode"))
        assertNull(engine.match("hey aura"))
        assertNull(engine.match("a"))
    }

    @Test
    fun customMacroTriggerPhrasesAndNamesAreMatchable() {
        val engine = VoiceMacroEngine(MacroTestBus())
        engine.createCustomMacro(
            name = "Deep Work",
            triggerPhrases = listOf("deep work", "flow state"),
            steps = listOf(SetElectrochromicDimmingCommand(3)),
            spokenConfirmation = "Deep work engaged.",
            id = "custom-deep-work",
        )

        val exact = engine.match("flux state")!!
        assertEquals("custom-deep-work", exact.macro.id)
        assertEquals(MacroMatchKind.FUZZY, exact.kind)
        assertEquals("custom-deep-work", engine.match("Deep Work")?.macro?.id)
        assertEquals("custom-deep-work", engine.match("flow state")?.macro?.id)
    }

    // ── Voice phrase execution ───────────────────────────────────────────────

    @Test
    fun voicePhraseEntryPointsMatchAndExecuteMacros() = runTest {
        val bus = MacroTestBus()
        val engine = VoiceMacroEngine(bus)

        val execution = engine.handleVoicePhrase("Hey Aura, activate Zen Focus")
        assertNotNull(execution)
        assertEquals(BuiltInVoiceMacros.ZEN_FOCUS_ID, execution!!.match.macro.id)
        assertEquals(BuiltInVoiceMacros.ZEN_FOCUS_ID, execution.report.macroId)
        assertTrue(execution.report.succeeded)
        assertEquals(MacroTriggerEvent.VOICE_PHRASE, execution.report.trigger?.event)
        assertEquals("Hey Aura, activate Zen Focus", execution.report.trigger?.text)
        assertEquals(AuraMode.FOCUS_POD, bus.state.value.mode)
        assertEquals(AudioEqPreset.VOICE_CLARITY, bus.state.value.audio.eqPreset)
        assertEquals("haruka", bus.state.value.voice.voiceId)

        val eventReports = engine.handleEvent(MacroTriggerEvent.VOICE_PHRASE, "run clear eyes")
        assertEquals(1, eventReports.size)
        assertEquals(BuiltInVoiceMacros.CLEAR_EYES_ID, eventReports.single().macroId)
        assertTrue(bus.state.value.audio.muted)

        assertNull(engine.handleVoicePhrase("make me a sandwich"))
        assertNull(engine.executeVoicePhrase("totally unknown phrase"))
        assertTrue(engine.handleEvent(MacroTriggerEvent.VOICE_PHRASE, "   ").isEmpty())
    }

    // ── Hardware / schedule event automations ────────────────────────────────

    @Test
    fun steamDeckDpInEventAutoRunsBossFight() = runTest {
        val bus = MacroTestBus()
        val engine = VoiceMacroEngine(bus)
        assertTrue(engine.automationRules.value.any { it.id == BuiltInVoiceMacros.STEAM_DECK_RULE_ID })

        val reports = engine.handleEvent(
            MacroTrigger(event = MacroTriggerEvent.DP_IN_CONNECTED, sourceName = "Steam Deck"),
        )
        assertEquals(1, reports.size)
        assertEquals(BuiltInVoiceMacros.BOSS_FIGHT_ID, reports.single().macroId)
        assertTrue(reports.single().succeeded)
        assertEquals(MacroTriggerEvent.DP_IN_CONNECTED, reports.single().trigger?.event)
        assertTrue(bus.dispatched.any { it is SwitchModeCommand && it.mode == AuraMode.HYPER_GAMING })
        assertTrue(bus.dispatched.any { it is SetRefreshRateCommand && it.hz == 120 })
        assertTrue(
            bus.dispatched.any {
                it is GamingProfileCommand && it.dpInEnabled == true && it.crosshairHud == true
            },
        )

        // Variant naming ("Valve SteamDeck OLED") still matches.
        val bus2 = MacroTestBus()
        val engine2 = VoiceMacroEngine(bus2)
        val reports2 = engine2.onDpInConnected("Valve SteamDeck OLED")
        assertEquals(1, reports2.size)
        assertEquals(BuiltInVoiceMacros.BOSS_FIGHT_ID, reports2.single().macroId)

        // Payload-less DP-In event is treated as the generic source and auto-runs Boss Fight.
        val bus3 = MacroTestBus()
        val engine3 = VoiceMacroEngine(bus3)
        assertEquals(1, engine3.handleEvent(MacroTriggerEvent.DP_IN_CONNECTED).size)

        // Unrelated consoles do not fire the Steam Deck rule.
        val bus4 = MacroTestBus()
        val engine4 = VoiceMacroEngine(bus4)
        assertTrue(engine4.onDpInConnected("Nintendo Switch").isEmpty())
        assertTrue(bus4.dispatched.isEmpty())
    }

    @Test
    fun lowBatteryEventAutoRunsBatterySaverWithinThreshold() = runTest {
        val bus = MacroTestBus()
        val engine = VoiceMacroEngine(bus)
        assertTrue(engine.automationRules.value.any { it.id == BuiltInVoiceMacros.BATTERY_LOW_RULE_ID })

        val reports = engine.onBatteryLow(10)
        assertEquals(1, reports.size)
        assertEquals(BuiltInVoiceMacros.BATTERY_SAVER_ID, reports.single().macroId)
        assertTrue(reports.single().succeeded)
        assertTrue(bus.dispatched.any { it is SetRefreshRateCommand && it.hz == 72 })
        assertTrue(bus.dispatched.any { it is SetDisplayBrightnessCommand && it.percent == 45 })

        // Above threshold does not trigger.
        assertTrue(engine.onBatteryLow(40).isEmpty())
        assertTrue(engine.onBatteryLow(16).isEmpty())

        // Payload-less battery event and event enum overload both trigger.
        assertEquals(1, engine.onBatteryLow().size)
        assertEquals(1, engine.handleEvent(MacroTriggerEvent.BATTERY_LOW, batteryPercent = 12).size)
    }

    @Test
    fun eventAutomationsSupportPalmGestureScheduleEnableDisableRemoveAndCooldown() = runTest {
        var now = 1_000L
        val bus = MacroTestBus()
        val engine = VoiceMacroEngine(bus, clock = { now })

        engine.addAutomationRule(
            MacroAutomationRule(
                id = "palm-clear",
                macroId = BuiltInVoiceMacros.CLEAR_EYES_ID,
                event = MacroTriggerEvent.PALM_GESTURE,
                gesture = "palm down",
            ),
        )
        val palmReports = engine.onPalmGesture("right palm down")
        assertEquals(1, palmReports.size)
        assertEquals(BuiltInVoiceMacros.CLEAR_EYES_ID, palmReports.single().macroId)
        assertTrue(bus.dispatched.any { it is SetElectrochromicDimmingCommand && it.level == 0 })
        assertTrue(engine.onPalmGesture("pinch").isEmpty())

        // Time schedule rule with cooldown.
        val scheduleRule = engine.addAutomationRule(
            MacroAutomationRule(
                id = "movie-at-eight",
                macroId = BuiltInVoiceMacros.MOVIE_NIGHT_ID,
                event = MacroTriggerEvent.TIME_SCHEDULE,
                schedule = "20:00",
                cooldownMillis = 5_000L,
            ),
        )
        val first = engine.onTimeSchedule("20:00")
        assertEquals(1, first.size)
        assertEquals(BuiltInVoiceMacros.MOVIE_NIGHT_ID, first.single().macroId)

        now += 1_000L
        assertTrue(engine.onTimeSchedule("20:00").isEmpty())
        assertTrue(engine.onTimeSchedule("20:30").isEmpty())
        now += 5_000L
        assertEquals(1, engine.onTimeSchedule("20:00").size)

        // Disabled rules do not fire.
        engine.saveAutomationRule(scheduleRule.copy(enabled = false))
        now += 10_000L
        assertTrue(engine.onTimeSchedule("20:00").isEmpty())

        // Removing rules works and unknown ids return false.
        assertTrue(engine.removeAutomationRule("palm-clear"))
        assertFalse(engine.removeAutomationRule("palm-clear"))
        // Two built-in rules (Steam Deck + low battery) plus the disabled schedule rule remain.
        assertEquals(3, engine.automationRules.value.size)
    }

    @Test
    fun engineCanBeConstructedWithoutDefaultAutomations() = runTest {
        val bus = MacroTestBus()
        val engine = VoiceMacroEngine(bus, registerDefaultAutomations = false)
        assertTrue(engine.automationRules.value.isEmpty())
        assertTrue(engine.onDpInConnected("Steam Deck").isEmpty())
        assertTrue(bus.dispatched.isEmpty())

        // Custom rule can still be registered against a custom macro.
        engine.createCustomMacro(
            name = "Dock Welcome",
            triggerPhrases = listOf("dock welcome"),
            steps = listOf(SetElectrochromicDimmingCommand(2)),
            spokenConfirmation = "Docked.",
            id = "custom-dock",
        )
        engine.addAutomationRule(
            MacroAutomationRule(
                id = "any-dp-in",
                macroId = "custom-dock",
                event = MacroTriggerEvent.DP_IN_CONNECTED,
            ),
        )
        val reports = engine.onDpInConnected("Generic Laptop")
        assertEquals(1, reports.size)
        assertEquals("custom-dock", reports.single().macroId)
        assertTrue(bus.dispatched.any { it is SetElectrochromicDimmingCommand && it.level == 2 })
    }

    // ── Execution policies (sequential/parallel, continue/stop/rollback) ─────

    private fun policyMacro(): VoiceMacro = VoiceMacro(
        id = "custom-policy",
        name = "Policy Test",
        triggerPhrases = listOf("policy test"),
        steps = listOf(
            SetElectrochromicDimmingCommand(level = 4),
            SetRefreshRateCommand(hz = 120),
            SetDisplayBrightnessCommand(percent = 50),
        ),
        spokenConfirmation = "Policy done.",
    )

    @Test
    fun failurePoliciesContinueStopAndPerStepOverrides() = runTest {
        val macro = policyMacro()

        // CONTINUE: failure recorded, later steps still run.
        val continueBus = MacroTestBus()
        continueBus.failOn = { it is SetRefreshRateCommand }
        val continueEngine = VoiceMacroEngine(continueBus, registerDefaultAutomations = false)
        val continueReport = continueEngine.executeMacro(macro, failurePolicy = MacroFailurePolicy.CONTINUE)
        assertEquals(3, continueReport.stepResults.size)
        assertEquals(listOf(true, false, true), continueReport.stepResults.map { it.success })
        assertEquals(0, continueReport.skippedStepCount)
        assertEquals(1, continueReport.failedStepCount)
        assertFalse(continueReport.succeeded)
        assertFalse(continueReport.rolledBack)
        assertTrue(continueReport.spokenSummary.startsWith("Policy done."))
        assertTrue(continueReport.spokenSummary.contains("1 step failed"))
        assertEquals(4, continueBus.state.value.hardware.dimmingLevel)
        assertEquals(90, continueBus.state.value.hardware.refreshRateHz)
        assertEquals(50, continueBus.state.value.hardware.brightnessPercent)

        // STOP: later steps skipped without dispatch.
        val stopBus = MacroTestBus()
        stopBus.failOn = { it is SetRefreshRateCommand }
        val stopEngine = VoiceMacroEngine(stopBus, registerDefaultAutomations = false)
        val stopReport = stopEngine.executeMacro(macro, failurePolicy = MacroFailurePolicy.STOP)
        assertFalse(stopReport.succeeded)
        assertEquals(listOf(true, false, false), stopReport.stepResults.map { it.success })
        assertTrue(stopReport.stepResults[2].skipped)
        assertEquals(1, stopReport.skippedStepCount)
        assertFalse(stopBus.dispatched.any { it is SetDisplayBrightnessCommand })
        assertEquals(80, stopBus.state.value.hardware.brightnessPercent)

        // Per-step override: engine default CONTINUE, step 1 forces ROLLBACK.
        val overrideBus = MacroTestBus()
        overrideBus.failOn = { it is SetRefreshRateCommand }
        val overrideEngine = VoiceMacroEngine(overrideBus, registerDefaultAutomations = false)
        val overrideReport = overrideEngine.executeMacro(
            macro,
            failurePolicy = MacroFailurePolicy.CONTINUE,
            stepFailurePolicies = mapOf(1 to MacroFailurePolicy.ROLLBACK),
        )
        assertFalse(overrideReport.succeeded)
        assertTrue(overrideReport.rolledBack)
        assertTrue(overrideReport.stepResults[0].rolledBack)
        assertFalse(overrideReport.stepResults[1].success)
        assertTrue(overrideReport.stepResults[2].skipped)
        assertEquals(2, overrideBus.state.value.hardware.dimmingLevel)
        assertEquals(90, overrideBus.state.value.hardware.refreshRateHz)
        assertEquals(80, overrideBus.state.value.hardware.brightnessPercent)
    }

    @Test
    fun rollbackPolicyRestoresReversibleStepsAndThrownErrorsBecomeFailures() = runTest {
        val bus = MacroTestBus()
        bus.failOn = { it is SetDisplayBrightnessCommand }
        val engine = VoiceMacroEngine(bus, registerDefaultAutomations = false)
        val macro = VoiceMacro(
            id = "custom-rollback",
            name = "Rollback Test",
            triggerPhrases = listOf("rollback test"),
            steps = listOf(
                SetElectrochromicDimmingCommand(level = 5),
                SetRefreshRateCommand(hz = 120),
                SetDisplayBrightnessCommand(percent = 50),
                OpenAppCommand(target = "chrome"),
            ),
            spokenConfirmation = "Rollback done.",
        )
        val report = engine.executeMacro(macro, failurePolicy = MacroFailurePolicy.ROLLBACK)
        assertFalse(report.succeeded)
        assertTrue(report.rolledBack)
        assertEquals(2, bus.state.value.hardware.dimmingLevel)
        assertEquals(90, bus.state.value.hardware.refreshRateHz)
        assertEquals(80, bus.state.value.hardware.brightnessPercent)
        assertTrue(report.stepResults[0].rolledBack)
        assertTrue(report.stepResults[1].rolledBack)
        assertFalse(report.stepResults[2].success)
        assertTrue(report.stepResults[3].skipped)
        assertTrue(report.spokenSummary.contains("rolled everything back"))
        assertEquals(4, report.stepResults.size)

        // Dispatch exception is converted into a failed step instead of crashing.
        val throwingBus = MacroTestBus()
        throwingBus.onDispatch = { throw IllegalStateException("boom") }
        val throwingEngine = VoiceMacroEngine(throwingBus, registerDefaultAutomations = false)
        val throwingReport = throwingEngine.executeMacro(
            VoiceMacro(
                id = "custom-throw",
                name = "Throw",
                triggerPhrases = listOf("throw macro"),
                steps = listOf(SetRefreshRateCommand(72)),
                spokenConfirmation = "Throw done.",
            ),
        )
        assertFalse(throwingReport.succeeded)
        assertEquals(1, throwingReport.stepResults.size)
        assertFalse(throwingReport.stepResults.single().success)
        assertTrue(throwingReport.stepResults.single().summary.contains("boom"))
    }

    @Test
    fun parallelExecutionDispatchesStepsConcurrentlyAndKeepsIndexedResults() = runTest {
        val bus = MacroTestBus()
        val twoStarted = CompletableDeferred<Unit>()
        var startedCount = 0
        var firstAwaitSucceeded = false
        bus.onDispatch = {
            val invocation = ++startedCount
            if (startedCount >= 2) twoStarted.complete(Unit)
            val completed = withTimeoutOrNull(2_000L) { twoStarted.await() } != null
            if (invocation == 1) firstAwaitSucceeded = completed
        }
        val engine = VoiceMacroEngine(bus, registerDefaultAutomations = false)
        val macro = VoiceMacro(
            id = "custom-parallel",
            name = "Parallel",
            triggerPhrases = listOf("parallel"),
            steps = listOf(
                SetElectrochromicDimmingCommand(level = 3),
                SetRefreshRateCommand(hz = 120),
                SetDisplayBrightnessCommand(percent = 60),
            ),
            spokenConfirmation = "Parallel done.",
        )
        val report = engine.executeMacro(macro, mode = MacroExecutionMode.PARALLEL)
        assertTrue(report.succeeded)
        assertEquals(MacroExecutionMode.PARALLEL, report.mode)
        assertEquals(3, report.stepResults.size)
        assertEquals(listOf(0, 1, 2), report.stepResults.map { it.index })
        assertEquals(
            listOf(
                "set_electrochromic_dimming",
                "set_refresh_rate",
                "set_display_brightness",
            ),
            report.stepResults.map { it.commandName },
        )
        assertTrue("Parallel dispatch should start all steps concurrently", firstAwaitSucceeded)
        assertTrue(twoStarted.isCompleted)
        assertEquals(3, bus.dispatched.size)

        // Sequential comparison keeps strict dispatch order.
        val seqBus = MacroTestBus()
        val seqEngine = VoiceMacroEngine(seqBus, registerDefaultAutomations = false)
        val seqReport = seqEngine.executeMacro(macro, mode = MacroExecutionMode.SEQUENTIAL)
        assertTrue(seqReport.succeeded)
        assertEquals(MacroExecutionMode.SEQUENTIAL, seqReport.mode)
        assertEquals(
            listOf(
                "set_electrochromic_dimming",
                "set_refresh_rate",
                "set_display_brightness",
            ),
            seqBus.dispatched.map { it.name },
        )
    }

    @Test
    fun executionReportSerializesAndDeserializes() = runTest {
        val engine = VoiceMacroEngine(MacroTestBus())
        val report = engine.executeMacroById(BuiltInVoiceMacros.ZEN_FOCUS_ID)
        val json = Json.encodeToString(MacroExecutionReport.serializer(), report)
        val decoded = Json.decodeFromString(MacroExecutionReport.serializer(), json)
        assertEquals(report, decoded)
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private inline fun assertRejected(crossinline block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected IllegalArgumentException", threw)
    }

    private class MacroTestBus(
        initialState: AuraWorkspaceState = AuraWorkspaceState(),
    ) : AuraCommandBus {
        private val _state = MutableStateFlow(initialState)
        override val state: StateFlow<AuraWorkspaceState> = _state

        val dispatched = CopyOnWriteArrayList<AuraCommand>()

        @Volatile
        var failOn: (AuraCommand) -> Boolean = { false }

        @Volatile
        var onDispatch: (suspend (AuraCommand) -> Unit)? = null

        override suspend fun dispatch(command: AuraCommand): AuraCommandResult {
            dispatched += command
            val callback = onDispatch
            if (callback != null) callback(command)
            if (failOn(command)) {
                return AuraCommandResult(
                    success = false,
                    summary = "Simulated failure for ${command.name}",
                )
            }
            _state.value = applyCommand(_state.value, command)
            return AuraCommandResult(
                success = true,
                summary = "Applied ${command.name}",
                stateJson = "{\"applied\":\"${command.name}\"}",
            )
        }

        private fun applyCommand(state: AuraWorkspaceState, command: AuraCommand): AuraWorkspaceState =
            when (command) {
                is SwitchModeCommand -> state.copy(
                    mode = command.mode,
                    layout = command.mode.defaultLayout,
                    hardware = state.hardware.copy(
                        dimmingLevel = command.mode.defaultDimming,
                        refreshRateHz = command.mode.targetRefreshHz,
                    ),
                    audio = state.audio.copy(eqPreset = command.mode.defaultEq),
                )
                is ArrangeWorkspaceCommand -> state.copy(layout = command.layout)
                is SetElectrochromicDimmingCommand -> {
                    val level = (command.level ?: state.hardware.dimmingLevel).coerceIn(0, 5)
                    state.copy(
                        hardware = state.hardware.copy(
                            dimmingLevel = level,
                            autoDimming = command.auto ?: state.hardware.autoDimming,
                        ),
                    )
                }
                is SetRefreshRateCommand -> state.copy(
                    hardware = state.hardware.copy(refreshRateHz = command.hz),
                )
                is SetDisplayBrightnessCommand -> state.copy(
                    hardware = state.hardware.copy(brightnessPercent = command.percent.coerceIn(5, 100)),
                )
                is AudioControlCommand -> state.copy(
                    audio = state.audio.copy(
                        volumePercent = command.volumePercent ?: state.audio.volumePercent,
                        muted = command.mute ?: state.audio.muted,
                        eqPreset = command.eqPreset ?: state.audio.eqPreset,
                        spatialAnchorAudio = command.spatialAnchorAudio ?: state.audio.spatialAnchorAudio,
                    ),
                )
                is GamingProfileCommand -> state.copy(
                    gaming = state.gaming.copy(
                        dpInEnabled = command.dpInEnabled ?: state.gaming.dpInEnabled,
                        lowLatencyMode = command.lowLatencyMode ?: state.gaming.lowLatencyMode,
                        fpsOverlay = command.fpsOverlay ?: state.gaming.fpsOverlay,
                        crosshairHud = command.crosshairHud ?: state.gaming.crosshairHud,
                    ),
                )
                is MutateXrSceneCommand -> state.copy(
                    xrScene = state.xrScene.copy(
                        accentColorHex = command.accentColorHex ?: state.xrScene.accentColorHex,
                        gridIntensity = command.gridIntensity ?: state.xrScene.gridIntensity,
                        ambientParticles = command.ambientParticles ?: state.xrScene.ambientParticles,
                        backdrop = command.backdrop ?: state.xrScene.backdrop,
                    ),
                )
                is SetVoicePersonaCommand -> state.copy(
                    voice = state.voice.copy(
                        voiceId = command.voiceId ?: state.voice.voiceId,
                        language = command.language ?: state.voice.language,
                        speechRate = command.speechRate ?: state.voice.speechRate,
                        spatialCaptions = command.spatialCaptions ?: state.voice.spatialCaptions,
                    ),
                )
                is CloseAppCommand -> if (command.closeAll) {
                    state.copy(windows = state.windows.filter { it.pinned })
                } else {
                    state
                }
                is OpenAppCommand -> state.copy(
                    windows = state.windows + SpatialWindow(
                        id = "win-${state.windows.size + 1}",
                        title = command.target,
                        kind = command.kind ?: WindowKind.ANDROID_APP,
                        target = command.target,
                    ),
                )
                else -> state
            }
    }
}
