package com.bloodaura.app

import com.bloodaura.bloodxr.catalog.BloodXrWorldCatalog
import com.bloodaura.bloodxr.catalog.BloodXrWorldCategory
import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.hardware.PuckPowerModel
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraProtocolCodec
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.neutts.lexicon.NeuTtsPronunciationLexicon
import com.bloodaura.neutts.prosody.NEUTTS_PROSODY_SAMPLE_RATE_HZ
import com.bloodaura.neutts.prosody.NeuTtsProsodyProcessor
import com.bloodaura.neutts.prosody.PauseSegment
import com.bloodaura.neutts.prosody.SpeakSegment
import com.bloodaura.voice.nlu.OfflineSpatialNluEngine
import com.bloodaura.workspace.productivity.SpatialTilingWindowManager
import com.bloodaura.workspace.productivity.TilingAlgorithm
import com.bloodaura.workspace.templates.WorkspaceTemplateLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cross-module `:app` integration suite exercising the six library modules
 * wired into the Android application:
 *
 *  - `:core-xr` (hardware spec, protocol codec)
 *  - `:feature-workspace` (workspace templates, spatial tiling)
 *  - `:feature-openai` (OAuth callback deep-link contract)
 *  - `:feature-voice` (offline spatial NLU)
 *  - `:native-neutts` (pronunciation lexicon + 24 kHz prosody)
 *  - `:native-bloodxr` (Blood 0.0.25 WASM world catalog)
 *
 * All assertions are pure JVM (no Android framework or native library needed).
 */
class EndToEndAppIntegrationTest {

    // ── 1. XREAL Aura hardware constants ────────────────────────────────────

    @Test
    fun hardwareSpec_matchesXrealAuraCanonicalSpecs() {
        assertEquals(70f, AuraHardwareProfile.FOV_DIAGONAL_DEG, 0f)
        assertEquals(61.4f, AuraHardwareProfile.FOV_HORIZONTAL_DEG, 0f)
        assertEquals(40.7f, AuraHardwareProfile.FOV_VERTICAL_DEG, 0f)

        assertEquals(1920, AuraHardwareProfile.RESOLUTION_PER_EYE_W)
        assertEquals(1200, AuraHardwareProfile.RESOLUTION_PER_EYE_H)
        assertEquals(1920 * 1200, AuraHardwareProfile.PIXELS_PER_EYE)
        assertEquals(1920 * 1200 * 2, AuraHardwareProfile.PIXELS_TOTAL)

        assertEquals(120, AuraHardwareProfile.MAX_REFRESH_HZ)
        assertEquals(listOf(72, 90, 120), AuraHardwareProfile.REFRESH_RATES)
        assertTrue(AuraHardwareProfile.isSupportedRefreshRate(72))
        assertTrue(AuraHardwareProfile.isSupportedRefreshRate(90))
        assertTrue(AuraHardwareProfile.isSupportedRefreshRate(120))
        assertFalse(AuraHardwareProfile.isSupportedRefreshRate(144))

        assertEquals(1050, AuraHardwareProfile.PEAK_NITS)
        assertEquals(48, AuraHardwareProfile.SNAPDRAGON_TOPS)
        assertEquals(4455, PuckPowerModel.BATTERY_MAH)
        assertEquals(34.84f, PuckPowerModel.BATTERY_WH, 0.001f)

        assertEquals(0..5, AuraHardwareProfile.DIMMING_LEVELS)
        assertEquals(5, AuraHardwareProfile.DIMMING_MAX_LEVEL)
        assertEquals(26, AuraHardwareProfile.HAND_JOINT_COUNT)
    }

    // ── 2. OAuth PKCE deep-link callback parser ─────────────────────────────

    @Test
    fun oauthCallback_parsesValidDeepLinkAndRejectsMalformedInput() {
        val valid = "bloodaura://auth/callback?code=abc123&state=st%2F42"
        assertTrue(OAuthCallbackParser.isCallbackUri(valid))

        val callback = OAuthCallbackParser.parse(valid)!!
        assertEquals("abc123", callback.code)
        assertEquals("st/42", callback.state)
        assertNull(callback.error)
        assertNull(callback.errorDescription)
        assertTrue(callback.isSuccess)
        assertEquals(valid, callback.raw)

        // Missing authorization code is parsed but is not a successful callback.
        val missingCode = OAuthCallbackParser.parse("bloodaura://auth/callback?state=only-state")!!
        assertNull(missingCode.code)
        assertFalse(missingCode.isSuccess)

        // Malformed percent-encoding collapses to a missing code, never a crash.
        val malformedCode = OAuthCallbackParser.parse("bloodaura://auth/callback?code=%ZZ&state=st")!!
        assertNull(malformedCode.code)
        assertFalse(malformedCode.isSuccess)

        // Error callbacks are recognized and reported as failures.
        val denied = OAuthCallbackParser.parse(
            "bloodaura://auth/callback?error=access_denied&error_description=User+denied",
        )!!
        assertEquals("access_denied", denied.error)
        assertEquals("User denied", denied.errorDescription)
        assertFalse(denied.isSuccess)

        // Wrong scheme/host/path and blank inputs are rejected outright.
        assertNull(OAuthCallbackParser.parse("https://example.com/callback?code=abc"))
        assertNull(OAuthCallbackParser.parse("bloodaura://other/callback?code=abc"))
        assertNull(OAuthCallbackParser.parse("bloodaura://auth/elsewhere?code=abc"))
        assertNull(OAuthCallbackParser.parse("not-a-uri"))
        assertNull(OAuthCallbackParser.parse(""))
        assertNull(OAuthCallbackParser.parse("   "))
        assertNull(OAuthCallbackParser.parse(null))
    }

    // ── 3. Voice utterance -> offline NLU -> protocol JSON round-trip ───────

    @Test
    fun voiceCommandFlow_utteranceToProtocolRoundTrip() {
        val engine = OfflineSpatialNluEngine()
        assertTrue(engine.isFullyOffline)

        val result = engine.parse("Switch to IMAX Cinema and dim lenses to 5")
        assertFalse("Compound spatial command should be fully offline: ${result.matchedIntent}", result.needsCloudFallback)
        assertEquals(2, result.commands.size)
        assertEquals("switch_mode+set_electrochromic_dimming", result.matchedIntent)

        val modeCommand = result.commands[0]
        assertTrue(modeCommand is SwitchModeCommand)
        assertEquals(AuraMode.IMAX_CINEMA, (modeCommand as SwitchModeCommand).mode)

        val dimmingCommand = result.commands[1]
        assertTrue(dimmingCommand is SetElectrochromicDimmingCommand)
        assertEquals(5, (dimmingCommand as SetElectrochromicDimmingCommand).level)

        // Every emitted canonical command must survive the wire codec round-trip.
        for (command in result.commands) {
            assertTrue(AuraProtocolCodec.isKnownCommand(command.name))
            val encoded = AuraProtocolCodec.encode(command)
            val decoded = AuraProtocolCodec.decodeOrNull(encoded)
            assertNotNull("Failed to decode ${command.name}: $encoded", decoded)
            assertEquals(command, decoded)
            assertEquals(command.name, decoded!!.name)
        }

        // Sanity check the wire envelope shape for the mode command.
        val modeJson = AuraProtocolCodec.encode(modeCommand)
        assertTrue(modeJson.contains("\"name\":\"switch_mode\""))
        assertTrue(modeJson.contains("\"imax_cinema\""))
    }

    // ── 4. NeuTTS acronym lexicon -> 24 kHz prosody plan ─────────────────────

    @Test
    fun neuTtsFlow_expandsXrAcronymsAndBuilds24kHzProsodyPlan() {
        val lexicon = NeuTtsPronunciationLexicon()
        val spoken = lexicon.normalize("XREAL 6DoF NeuTTS")
        assertEquals("ex-real six dof new T T S", spoken)

        val processor = NeuTtsProsodyProcessor()
        val plan = processor.compile("""$spoken. <break time="350ms"/> Next: 120Hz display.""")
        assertFalse(plan.isEmpty())

        val speakSegments = plan.segments.filterIsInstance<SpeakSegment>()
        val pauseSegments = plan.segments.filterIsInstance<PauseSegment>()
        assertEquals(2, speakSegments.size)
        val pause = pauseSegments.single()
        assertEquals(350, pause.durationMs)
        assertEquals(8_400, pause.sampleCountAt24kHz)

        assertEquals(NEUTTS_PROSODY_SAMPLE_RATE_HZ, NeuTtsProsodyProcessor.SAMPLE_RATE_HZ)
        assertEquals(24_000, NeuTtsProsodyProcessor.SAMPLE_RATE_HZ)
        assertEquals(8_400, NeuTtsProsodyProcessor.samplesForDurationMs(350))

        val pcm = plan.renderPausePcm24kHz(pause.durationMs)
        assertEquals(8_400, pcm.size)
        assertTrue(pcm.all { it == 0f })

        assertTrue(speakSegments[0].text.contains("ex-real six dof new T T S"))
        assertTrue(speakSegments[1].text.contains("120 hertz"))
        assertTrue(speakSegments.all { it.speechRate in NeuTtsProsodyProcessor.MIN_SPEECH_RATE..NeuTtsProsodyProcessor.MAX_SPEECH_RATE })
        assertTrue(plan.estimateDurationMs() >= 350L)
    }

    // ── 5. Blood XR catalog: 12 built-in Blood 0.0.25 WASM worlds ────────────

    @Test
    fun bloodXrCatalog_listsTwelveValidBuiltInWasmWorlds() {
        assertEquals(12, BloodXrWorldCatalog.BUILT_IN_WORLD_COUNT)
        assertEquals(12, BloodXrWorldCatalog.builtInWorlds.size)
        assertEquals(12, BloodXrWorldCatalog.builtInCatalog().size)

        val catalog = BloodXrWorldCatalog()
        val worlds = catalog.builtIns()
        assertEquals(12, worlds.size)
        assertEquals(12, catalog.all().size)
        assertTrue(catalog.communityWorlds().isEmpty())

        val expectedIds = listOf(
            "blood_aura_stage",
            "aura_pulse",
            "aura_cinema",
            "aura_zen",
            "aura_solar",
            "aura_beats",
            "aura_whiteboard",
            "aura_tabletop",
            "aura_cyberdeck",
            "aura_earth",
            "aura_synth",
            "aura_studio3d",
        )
        assertEquals(expectedIds, worlds.map { it.id })

        for (entry in worlds) {
            assertTrue("Built-in flag missing on ${entry.id}", entry.isBuiltIn)
            assertTrue("Title blank on ${entry.id}", entry.title.isNotBlank())
            assertTrue("Tagline blank on ${entry.id}", entry.tagline.isNotBlank())
            assertTrue("Expected .wasm file for ${entry.id}", entry.wasmFileName.endsWith(".wasm"))
            assertEquals(BloodXrWorldCatalog.ABI_VERSION, entry.abiVersion)
            assertTrue(entry.targetHz in AuraHardwareProfile.REFRESH_RATES)
            assertTrue(entry.recommendedDimming in 0f..1f)
            assertTrue(entry.estimatedMemoryPages in 1..4096)
            assertTrue(entry.voiceAliases.isNotEmpty())
            assertTrue(entry.voiceAliases.all { it.isNotBlank() })
            assertTrue(catalog.isBuiltIn(entry.id))
            assertEquals(entry, catalog.byId(entry.id))
            assertEquals(entry, catalog.byWasmFileName(entry.wasmFileName))
        }

        // Ids and files are unique. More than one world can share a category.
        assertEquals(12, worlds.map { it.id }.toSet().size)
        assertEquals(12, worlds.map { it.wasmFileName }.toSet().size)
        assertEquals(
            BloodXrWorldCategory.entries.filterNot { it == BloodXrWorldCategory.COMMUNITY }.toSet(),
            worlds.map { it.category }.toSet(),
        )

        val cinema = catalog.resolveWorld("IMAX cinema")
        assertNotNull(cinema)
        val resolvedCinema = cinema!!
        assertEquals("aura_cinema", resolvedCinema.id)
        assertEquals(BloodXrWorldCategory.CINEMA, resolvedCinema.category)
        assertEquals(90, resolvedCinema.targetHz)

        val schema = catalog.exportManifestJson()
        assertTrue(schema.contains("\"catalog\": \"blood-aura-xr\""))
        for (id in expectedIds) {
            assertTrue("Manifest missing $id", schema.contains("\"id\": \"$id\""))
        }
    }

    // ── 6. Workspace template -> spatial tiling with zero angular overlap ───

    @Test
    fun workspaceTemplateAndTilingFlow_tilesFourPanelsWithoutAngularOverlap() {
        val library = WorkspaceTemplateLibrary()
        assertEquals(12, library.builtInTemplates().size)

        val template = library.templateById("sports_quad_box")
        assertNotNull(template)
        val quadTemplate = template!!
        assertTrue(library.isValid(quadTemplate))
        assertEquals(4, quadTemplate.windows.size)
        assertEquals(AuraMode.COMMAND_CENTER, quadTemplate.mode)
        assertEquals(90, quadTemplate.refreshHz)

        // Template compiles into a deterministic executable command batch that
        // survives the shared Aura protocol codec.
        val commands = library.toCommands(quadTemplate.id)
        assertEquals(5 + quadTemplate.windows.size, commands.size)
        assertTrue(commands[0] is SwitchModeCommand)
        assertTrue(commands[2] is SetElectrochromicDimmingCommand)
        assertTrue(commands[3] is SetRefreshRateCommand)
        assertEquals(3, (commands[2] as SetElectrochromicDimmingCommand).level)
        assertEquals(90, (commands[3] as SetRefreshRateCommand).hz)
        assertTrue(commands[4] is CustomizeThemeCommand)
        assertTrue(commands.drop(5).all { it is OpenAppCommand })

        for (command in commands) {
            val encoded = AuraProtocolCodec.encode(command)
            val decoded = AuraProtocolCodec.decodeOrNull(encoded)
            assertNotNull("Template command failed codec round-trip: ${command.name}", decoded)
            assertEquals(command.name, decoded!!.name)
        }

        // Feed the template's four panels into every tiling algorithm.
        for (algorithm in TilingAlgorithm.entries) {
            val manager = SpatialTilingWindowManager(initialAlgorithm = algorithm)
            quadTemplate.windows.forEachIndexed { index, spec ->
                val id = "panel_${index + 1}_${spec.kind?.wire ?: "panel"}"
                assertTrue("Insert failed for $id", manager.insertWindow(id, spec.title ?: id))
            }

            val state = manager.state.value
            assertEquals(4, state.windows.size)
            assertEquals(4, state.tiledPoses.size)
            assertEquals(4, state.panelPoses.size)
            assertEquals(4, state.layoutPoses.size)
            assertNotNull(state.focusedWindowId)
            assertEquals(1, state.layoutPoses.count { it.isFocused })
            assertEquals(state.focusedWindowId, state.layoutPoses.first { it.isFocused }.windowId)

            val poses = state.panelPoses
            for (pose in poses) {
                assertTrue("${algorithm.name}: panel ${pose.windowId} not in front", pose.isInFront)
                assertTrue("${algorithm.name}: panel ${pose.windowId} faces viewer", pose.inwardFacing)
                assertTrue("${algorithm.name}: panel ${pose.windowId} fits FOV", pose.fitsFov)
                assertTrue("${algorithm.name}: panel ${pose.windowId} width > 0", pose.angularWidthDeg > 0f)
                assertTrue("${algorithm.name}: panel ${pose.windowId} height > 0", pose.angularHeightDeg > 0f)
                assertTrue(pose.rect.w > 0f && pose.rect.h > 0f)
            }

            for (i in poses.indices) {
                for (j in i + 1 until poses.size) {
                    val a = poses[i]
                    val b = poses[j]
                    assertFalse(
                        "${algorithm.name}: rect overlap ${a.windowId}/${b.windowId}",
                        a.rect.overlaps(b.rect, 1e-5f),
                    )
                    assertFalse(
                        "${algorithm.name}: angular overlap ${a.windowId}/${b.windowId}",
                        a.angularlyOverlaps(b, 1e-4f),
                    )
                }
            }
        }
    }
}
