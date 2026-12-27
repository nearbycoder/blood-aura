package com.bloodaura.workspace.gaming

import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraJson
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WorkspaceLayout
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerGameProfileStoreTest {

    private fun customProfile(
        id: String = "custom-racer",
        title: String = "Custom Racer",
        aliases: List<String> = listOf("com.example.customracer"),
        genre: GameGenre = GameGenre.RACING,
    ) = GameSpatialProfile(
        gameId = id,
        title = title,
        packageOrExecutableNames = aliases,
        genre = genre,
        refreshHz = 120,
        dimmingLevel = 2,
        screenDiagonalInches = 180f,
        curvatureDeg = 28f,
        distanceMeters = 2.1f,
        boseEqPreset = AudioEqPreset.BOSE_SPATIAL,
        crosshairEnabled = false,
        crosshairColorHex = "#ABCDEF",
        trackIrPreset = TrackIrPresets.SMOOTH,
        dndShieldEnabled = false,
        thermalCapTier = ThermalCapTiers.BALANCED,
        customNotes = "my custom game",
    )

    // ── Built-in catalog ────────────────────────────────────────────────────

    @Test
    fun builtInCatalog_hasTenUniqueProfiles() {
        assertEquals(10, BUILT_IN_GAME_PROFILES.size)
        assertEquals(10, BUILT_IN_GAME_PROFILES.map { it.gameId }.toSet().size)
        assertEquals(BUILT_IN_GAME_PROFILES, BuiltInGameProfiles.ALL)
        assertEquals(BUILT_IN_GAME_PROFILES, PerGameProfileStore.BUILT_IN_PROFILES)
        assertEquals(10, PerGameProfileStore.builtInProfiles.size)
        assertTrue(BUILT_IN_GAME_PROFILES.none { it.gameId.isBlank() || it.title.isBlank() })
        assertTrue(BUILT_IN_GAME_PROFILES.all { it.packageOrExecutableNames.isNotEmpty() })
    }

    @Test
    fun builtInCatalog_coversEveryGenre() {
        assertEquals(GameGenre.entries.toSet(), BUILT_IN_GAME_PROFILES.map { it.genre }.toSet())
        assertEquals(8, GameGenre.entries.size)
        for (genre in GameGenre.entries) {
            assertTrue("Missing genre $genre", BuiltInGameProfiles.forGenre(genre).isNotEmpty())
        }
    }

    @Test
    fun builtInProfiles_areAlreadyNormalizedWithinRanges() {
        for (profile in BUILT_IN_GAME_PROFILES) {
            assertEquals(profile, profile.normalized())
            assertTrue(profile.refreshHz in listOf(72, 90, 120))
            assertTrue(profile.dimmingLevel in 0..5)
            assertTrue(profile.screenDiagonalInches in 90f..260f)
            assertTrue(profile.curvatureDeg in 0f..45f)
            assertTrue(profile.distanceMeters in 1.2f..3.5f)
            assertTrue(Regex("^#[0-9A-F]{6}$").matches(profile.crosshairColorHex))
            assertTrue(profile.trackIrPreset.isNotBlank())
            assertTrue(profile.thermalCapTier.isNotBlank())
        }
    }

    @Test
    fun builtInCatalog_containsFlagshipTitles() {
        val titles = BUILT_IN_GAME_PROFILES.map { it.title }
        fun has(fragment: String) = titles.any { it.contains(fragment, ignoreCase = true) }
        assertTrue(has("Cyberpunk 2077"))
        assertTrue(has("Counter-Strike 2"))
        assertTrue(has("Valorant"))
        assertTrue(has("Assetto Corsa Competizione"))
        assertTrue(has("iRacing"))
        assertTrue(has("Street Fighter 6"))
        assertTrue(has("Tekken 8"))
        assertTrue(has("Microsoft Flight Simulator 2024"))
        assertTrue(has("Elden Ring"))
        assertTrue(has("Dark Souls"))
        assertTrue(has("Hades II"))
        assertTrue(has("Retro SNES/PS1 CRT"))
        assertTrue(has("Blood Hunt XR"))
        assertTrue(has("Aura Pulse 120Hz"))
    }

    @Test
    fun builtInProfiles_lookupHelpersWork() {
        assertEquals("tactical-fps", BuiltInGameProfiles.byId("tactical-fps")?.gameId)
        assertEquals("tactical-fps", BuiltInGameProfiles.byId("  TACTICAL-FPS ")?.gameId)
        assertNull(BuiltInGameProfiles.byId("nope"))
        assertEquals("blood-hunt-xr", PerGameProfileStore.builtInProfile("blood-hunt-xr")?.gameId)
        val fps = BUILT_IN_GAME_PROFILES.first { it.gameId == "tactical-fps" }
        assertTrue(fps.crosshairEnabled)
        assertEquals(AudioEqPreset.GAMING_FOOTSTEPS, fps.boseEqPreset)
        assertEquals(120, fps.refreshHz)
    }

    @Test
    fun genre_fromWireParsesAllAliases() {
        for (genre in GameGenre.entries) {
            assertEquals(genre, GameGenre.fromWire(genre.wire))
            assertEquals(genre, GameGenre.fromWire(genre.name))
            assertEquals(genre, GameGenre.fromWire(" ${genre.wire.replace('_', '-')} "))
        }
        assertEquals(GameGenre.FLIGHT_SIM, GameGenre.fromWire("flight sim"))
        assertNull(GameGenre.fromWire("sports"))
        assertNull(GameGenre.fromWire(null))
    }

    // ── Normalization ───────────────────────────────────────────────────────

    @Test
    fun normalizeProfile_clampsEveryNumericField() {
        val clamped = GameSpatialProfile(
            gameId = " clamped ",
            title = "  Clamped  ",
            refreshHz = 144,
            dimmingLevel = 99,
            screenDiagonalInches = 999f,
            curvatureDeg = 120f,
            distanceMeters = 9f,
            trackIrPreset = " OFF ",
            thermalCapTier = " Balanced ",
            customNotes = "  note  ",
        ).normalized()
        assertEquals("clamped", clamped.gameId)
        assertEquals("Clamped", clamped.title)
        assertEquals(120, clamped.refreshHz)
        assertEquals(5, clamped.dimmingLevel)
        assertEquals(260f, clamped.screenDiagonalInches, 0.001f)
        assertEquals(45f, clamped.curvatureDeg, 0.001f)
        assertEquals(3.5f, clamped.distanceMeters, 0.001f)
        assertEquals("off", clamped.trackIrPreset)
        assertEquals("balanced", clamped.thermalCapTier)
        assertEquals("note", clamped.customNotes)

        val low = GameSpatialProfile(
            gameId = "low",
            title = "Low",
            refreshHz = 10,
            dimmingLevel = -4,
            screenDiagonalInches = 10f,
            curvatureDeg = -10f,
            distanceMeters = 0.1f,
        ).normalized()
        assertEquals(72, low.refreshHz)
        assertEquals(0, low.dimmingLevel)
        assertEquals(90f, low.screenDiagonalInches, 0.001f)
        assertEquals(0f, low.curvatureDeg, 0.001f)
        assertEquals(1.2f, low.distanceMeters, 0.001f)
    }

    @Test
    fun normalizeProfile_replacesNonFiniteFloatsWithFallbacks() {
        val nan = GameSpatialProfile(
            gameId = "nan",
            title = "NaN",
            screenDiagonalInches = Float.NaN,
            curvatureDeg = Float.POSITIVE_INFINITY,
            distanceMeters = Float.NEGATIVE_INFINITY,
        ).normalized()
        assertEquals(150f, nan.screenDiagonalInches, 0.001f)
        assertEquals(30f, nan.curvatureDeg, 0.001f)
        assertEquals(2f, nan.distanceMeters, 0.001f)
    }

    @Test
    fun normalizeProfile_mapsRefreshToNearestSupportedMode() {
        assertEquals(72, GameSpatialProfile.normalizeRefreshFrequency(72))
        assertEquals(90, GameSpatialProfile.normalizeRefreshFrequency(90))
        assertEquals(120, GameSpatialProfile.normalizeRefreshFrequency(120))
        assertEquals(72, GameSpatialProfile.normalizeRefreshFrequency(60))
        assertEquals(90, GameSpatialProfile.normalizeRefreshFrequency(90))
        assertEquals(90, GameSpatialProfile.normalizeRefreshFrequency(99))
        assertEquals(120, GameSpatialProfile.normalizeRefreshFrequency(165))
        assertEquals(72, GameSpatialProfile.normalizeRefreshFrequency(-5))
    }

    @Test
    fun normalizeCrosshairHex_acceptsCommonFormats() {
        assertEquals("#34D399", GameSpatialProfile.normalizeCrosshairColorHex("#34d399"))
        assertEquals("#34D399", GameSpatialProfile.normalizeCrosshairColorHex("34D399"))
        assertEquals("#FF3355", GameSpatialProfile.normalizeCrosshairColorHex("#f35"))
        assertEquals("#ABCDEF", GameSpatialProfile.normalizeCrosshairColorHex("#80ABCDEF"))
        assertEquals("#ABCDEF", GameSpatialProfile.normalizeCrosshairColorHex("0xABCDEF"))
        assertEquals("#FFFFFF", GameSpatialProfile.normalizeCrosshairColorHex(" #FFF "))
    }

    @Test
    fun normalizeCrosshairHex_rejectsInvalidValues() {
        assertEquals("#34D399", GameSpatialProfile.normalizeCrosshairColorHex(""))
        assertEquals("#34D399", GameSpatialProfile.normalizeCrosshairColorHex("neon-green"))
        assertEquals("#34D399", GameSpatialProfile.normalizeCrosshairColorHex("#GGGGGG"))
        assertEquals("#34D399", GameSpatialProfile.normalizeCrosshairColorHex("12345"))
        assertEquals("#34D399", GameSpatialProfile.normalizeCrosshairColorHex("#1234567"))
    }

    @Test
    fun normalizeProfile_trimsAliasesAndRemovesDuplicates() {
        val normalized = GameSpatialProfile(
            gameId = "dup",
            title = "Dup",
            packageOrExecutableNames = listOf("  cs2.exe ", "CS2.EXE", "", "val.exe", "VAL.EXE", "  "),
        ).normalized()
        assertEquals(listOf("cs2.exe", "val.exe"), normalized.packageOrExecutableNames)
    }

    @Test
    fun normalizeProfile_derivesMissingIdFromTitleOrFallback() {
        assertEquals("my-cool-game", GameSpatialProfile("", "My Cool Game!!").normalized().gameId)
        assertEquals("custom-game", GameSpatialProfile("", "   ").normalized().gameId)
        assertEquals("custom-game", GameSpatialProfile("", "   ").normalized().title)
        assertEquals("custom-game", GameSpatialProfile.slugify("!!!"))
    }

    @Test
    fun normalizeProfile_normalizesPresetTokens() {
        val normalized = GameSpatialProfile(
            gameId = "presets",
            title = "Presets",
            trackIrPreset = "Full 6DoF",
            thermalCapTier = "  MAX  ",
        ).normalized()
        assertEquals("full_6dof", normalized.trackIrPreset)
        assertEquals("max", normalized.thermalCapTier)

        val blank = GameSpatialProfile("b", "B", trackIrPreset = " ", thermalCapTier = "").normalized()
        assertEquals(TrackIrPresets.OFF, blank.trackIrPreset)
        assertEquals(ThermalCapTiers.BALANCED, blank.thermalCapTier)
    }

    // ── Auto-matching ───────────────────────────────────────────────────────

    @Test
    fun match_exactPackageScoresHighest() {
        val store = PerGameProfileStore()
        val match = store.matchGameDetailed("com.cdprojektred.cyberpunk2077", null, null)
        assertNotNull(match)
        assertEquals("cyberpunk-2077", match!!.profile.gameId)
        assertEquals(GameMatchKind.EXACT_PACKAGE, match.kind)
        assertEquals(1000, match.score)
        assertEquals("cyberpunk-2077", store.matchGame("com.cdprojektred.cyberpunk", null, null)?.gameId)
        assertEquals("blood-hunt-xr", store.matchGame("com.bloodaura.bloodhunt", null, null)?.gameId)
        assertEquals("retro-crt", store.matchGame("org.retroarch", null, null)?.gameId)
    }

    @Test
    fun match_exactExecutableAliasIsCaseInsensitive() {
        val store = PerGameProfileStore()
        assertEquals("sim-racing", store.matchGame("iracingsim64dx11.exe", null, null)?.gameId)
        assertEquals("sim-racing", store.matchGame("IRACINGSIM64DX11.EXE", null, null)?.gameId)
        assertEquals("tactical-fps", store.matchGame("CS2.EXE", null, null)?.gameId)
        assertEquals("fighting-arena", store.matchGame("StreetFighter6.exe", null, null)?.gameId)
    }

    @Test
    fun match_caseInsensitiveWindowTitle() {
        val store = PerGameProfileStore()
        val match = store.matchGameDetailed(null, "COUNTER-STRIKE 2", null)
        assertNotNull(match)
        assertEquals("tactical-fps", match!!.profile.gameId)
        assertEquals(GameMatchKind.EXACT_TITLE, match.kind)
        assertEquals("elden-ring", store.matchGame(null, "ELDEN RING", null)?.gameId)
        assertEquals("hades-indie-120", store.matchGame(null, "Hades II", null)?.gameId)
        assertEquals("aura-pulse-120", store.matchGame(null, "Aura Pulse 120Hz", null)?.gameId)
    }

    @Test
    fun match_windowTitleWithSuffixStillHitsAlias() {
        val store = PerGameProfileStore()
        val cyberpunk = store.matchGame(null, "Cyberpunk 2077 — Ultimate Edition (Steam)", null)
        assertEquals("cyberpunk-2077", cyberpunk?.gameId)
        val moon = store.matchGame(null, "Moonlight · Elden Ring", null)
        assertEquals("elden-ring", moon?.gameId)
        val retro = store.matchGame(null, "RetroArch - snes9x core", null)
        assertEquals("retro-crt", retro?.gameId)
    }

    @Test
    fun match_reverseDnsPackageSegmentAndSubstring() {
        val store = PerGameProfileStore()
        assertEquals("fighting-arena", store.matchGame("com.capcom.streetfighter6.intl", null, null)?.gameId)
        assertEquals("cyberpunk-2077", store.matchGame("com.cdprojektred.cyberpunk2077.android", null, null)?.gameId)
        assertEquals("hades-indie-120", store.matchGame("com.supergiantgames.hades2", null, null)?.gameId)
    }

    @Test
    fun match_consoleSourceEdidAlias() {
        val store = PerGameProfileStore()
        assertEquals("fighting-arena", store.matchGame(null, null, "PlayStation 5")?.gameId)
        assertEquals("fighting-arena", store.matchGame(null, null, "Sony PS5")?.gameId)
        assertEquals("retro-crt", store.matchGame(null, null, "Nintendo Switch")?.gameId)
        assertEquals("hades-indie-120", store.matchGame(null, null, "Steam Deck")?.gameId)
        assertEquals("blood-hunt-xr", store.matchGame(null, null, "Blood XR Native")?.gameId)
    }

    @Test
    fun match_genreFallbackCoversFpsRacingFightingRpg() {
        val store = PerGameProfileStore()
        val fps = store.matchGameDetailed(null, "Mystery Squad Shooter", null)
        assertEquals("tactical-fps", fps?.profile?.gameId)
        assertEquals(GameMatchKind.GENRE_FALLBACK, fps?.kind)

        assertEquals("sim-racing", store.matchGame(null, "Midnight Racing League", null)?.gameId)
        assertEquals("fighting-arena", store.matchGame(null, "Neo Fighting Championship", null)?.gameId)
        assertEquals("cyberpunk-2077", store.matchGame(null, "Generic Fantasy RPG", null)?.gameId)
    }

    @Test
    fun match_genreFallbackCoversFlightRetroStrategyBloodXr() {
        val store = PerGameProfileStore()
        assertEquals("flight-sim-2024", store.matchGame(null, "Ultimate Flight Simulator", null)?.gameId)
        assertEquals("retro-crt", store.matchGame(null, "Retro Arcade Collection", null)?.gameId)
        assertEquals("aura-pulse-120", store.matchGame(null, "Galactic Strategy Command", null)?.gameId)
        assertEquals("blood-hunt-xr", store.matchGame(null, "Blood XR Arena", null)?.gameId)
    }

    @Test
    fun match_detectGenreAndUnknownHandling() {
        assertEquals(GameGenre.FPS, GameProfileMatcher.detectGenre("tactical fps lobby"))
        assertEquals(GameGenre.RETRO, GameProfileMatcher.detectGenre("SNES emulator"))
        assertEquals(GameGenre.FLIGHT_SIM, GameProfileMatcher.detectGenre("X-Plane 12"))
        assertNull(GameProfileMatcher.detectGenre(""))
        assertNull(GameProfileMatcher.detectGenre("Minesweeper Deluxe"))

        val store = PerGameProfileStore()
        assertNull(store.matchGame(null, "Minesweeper Deluxe", null))
        assertNull(store.matchGame(null, "   ", null))
        assertNull(store.matchGame())
        assertNull(store.matchGame(null, null, null))
        assertNull(store.matchGameDetailed(null, "Minesweeper Deluxe", null))
    }

    @Test
    fun match_exactPackageBeatsConflictingGenreTitle() {
        val store = PerGameProfileStore()
        val match = store.matchGameDetailed("com.cdprojektred.cyberpunk2077", "Retro Racing League", null)
        assertNotNull(match)
        assertEquals("cyberpunk-2077", match!!.profile.gameId)
        assertEquals(GameMatchKind.EXACT_PACKAGE, match.kind)
        assertTrue(match.score >= 1000)
    }

    @Test
    fun match_customProfileAliasWinsOverGenreFallback() {
        val store = PerGameProfileStore()
        store.upsertProfile(customProfile(aliases = listOf("com.example.customracer")))
        val match = store.matchGameDetailed("com.example.customracer", "Custom Racer Window", null)
        assertNotNull(match)
        assertEquals("custom-racer", match!!.profile.gameId)
        assertEquals(GameMatchKind.EXACT_PACKAGE, match.kind)
    }

    @Test
    fun match_usesOverrideProfileFromState() {
        val store = PerGameProfileStore()
        val modified = BUILT_IN_GAME_PROFILES.first { it.gameId == "tactical-fps" }
            .copy(dimmingLevel = 1, crosshairColorHex = "#FFFFFF")
        store.upsertProfile(modified)
        val matched = store.matchGame("cs2.exe", null, null)
        assertEquals(modified, matched)
        assertEquals(1, matched?.dimmingLevel)
    }

    @Test
    fun matchGame_updatesStateLastMatchAndActiveProfile() {
        val store = PerGameProfileStore()
        assertNull(store.current.lastMatch)
        assertNull(store.current.activeProfile)
        val matched = store.matchGame(null, "Cyberpunk 2077", null)
        assertEquals("cyberpunk-2077", matched?.gameId)
        assertEquals("cyberpunk-2077", store.current.lastMatch?.profile?.gameId)
        assertEquals("cyberpunk-2077", store.current.activeProfile?.gameId)
        assertEquals("cyberpunk-2077", store.current.activeProfileId)

        val again = store.matchGame(null, "Valorant", null)
        assertEquals("tactical-fps", again?.gameId)
        assertEquals("tactical-fps", store.current.activeProfile?.gameId)

        assertNull(store.matchGame(null, "Minesweeper Deluxe", null))
        assertNull(store.current.lastMatch)
        // Failed match keeps the previous active profile.
        assertEquals("tactical-fps", store.current.activeProfile?.gameId)
    }

    @Test
    fun matcher_companionHelpersReturnBuiltIns() {
        assertEquals("tactical-fps", PerGameProfileStore.matchGame("cs2.exe")?.gameId)
        assertEquals("sim-racing", GameProfileMatcher.matchProfile(null, "Assetto Corsa", null)?.gameId)
        val result = GameProfileMatcher.match("valorant.exe", null, null)
        assertNotNull(result)
        assertEquals(GameMatchKind.EXACT_PACKAGE, result!!.kind)
        assertNull(GameProfileMatcher.match(null, null, null))
        assertNull(GameProfileMatcher.match(null, "anything", null, profiles = emptyList()))
    }

    // ── Command compiler ────────────────────────────────────────────────────

    @Test
    fun toAuraCommands_emitsOrderedProtocolCommands() {
        val profile = BUILT_IN_GAME_PROFILES.first { it.gameId == "tactical-fps" }
        val commands = toAuraCommands(profile)
        assertEquals(6, commands.size)
        assertEquals(
            listOf(
                "switch_mode",
                "set_refresh_rate",
                "set_electrochromic_dimming",
                "audio_control",
                "gaming_profile",
                "arrange_workspace",
            ),
            commands.map { it.name },
        )

        val switch = commands[0] as SwitchModeCommand
        assertEquals(AuraMode.HYPER_GAMING, switch.mode)

        val refresh = commands[1] as SetRefreshRateCommand
        assertEquals(120, refresh.hz)

        val dimming = commands[2] as SetElectrochromicDimmingCommand
        assertEquals(4, dimming.level)
        assertEquals(false, dimming.auto)

        val audio = commands[3] as AudioControlCommand
        assertEquals(AudioEqPreset.GAMING_FOOTSTEPS, audio.eqPreset)
        assertEquals(true, audio.spatialAnchorAudio)

        val gaming = commands[4] as GamingProfileCommand
        assertEquals(true, gaming.crosshairHud)
        assertEquals(true, gaming.lowLatencyMode)
        assertEquals(true, gaming.dpInEnabled)
        assertEquals(true, gaming.fpsOverlay)

        val arrange = commands[5] as ArrangeWorkspaceCommand
        assertEquals(WorkspaceLayout.GAMING_COCKPIT, arrange.layout)
        assertEquals(1.8f, arrange.radiusMeters!!, 0.001f)
        assertEquals(24f, arrange.curvatureDeg!!, 0.001f)
    }

    @Test
    fun toAuraCommands_normalizesOutOfRangeProfileBeforeCompiling() {
        val wild = GameSpatialProfile(
            gameId = "wild",
            title = "Wild",
            refreshHz = 240,
            dimmingLevel = -3,
            curvatureDeg = 90f,
            distanceMeters = 10f,
            boseEqPreset = AudioEqPreset.VOICE_CLARITY,
            crosshairEnabled = false,
        )
        val commands = toAuraCommands(wild)
        assertEquals(120, (commands[1] as SetRefreshRateCommand).hz)
        assertEquals(0, (commands[2] as SetElectrochromicDimmingCommand).level)
        assertEquals(AudioEqPreset.VOICE_CLARITY, (commands[3] as AudioControlCommand).eqPreset)
        assertEquals(false, (commands[4] as GamingProfileCommand).crosshairHud)
        val arrange = commands[5] as ArrangeWorkspaceCommand
        assertEquals(3.5f, arrange.radiusMeters!!, 0.001f)
        assertEquals(45f, arrange.curvatureDeg!!, 0.001f)
    }

    @Test
    fun commandCompiler_availableAsStoreMemberCompanionAndExtension() {
        val store = PerGameProfileStore()
        val profile = BUILT_IN_GAME_PROFILES.first { it.gameId == "flight-sim-2024" }
        val expected = toAuraCommands(profile)
        assertEquals(expected, profile.toAuraCommands())
        assertEquals(expected, PerGameProfileStore.toAuraCommands(profile))
        assertEquals(expected, store.toAuraCommands(profile))
        assertEquals(expected, store.commandsFor("flight-sim-2024"))
        assertNull(store.commandsFor("does-not-exist"))
        val audio = expected[3] as AudioControlCommand
        assertEquals(AudioEqPreset.VOICE_CLARITY, audio.eqPreset)
    }

    @Test
    fun commandCompiler_usesOverrideWhenCompiledFromStore() {
        val store = PerGameProfileStore()
        store.updateProfile("cyberpunk-2077") { it.copy(refreshHz = 120, dimmingLevel = 1) }
        val commands = store.commandsFor("cyberpunk-2077")!!
        assertEquals(120, (commands[1] as SetRefreshRateCommand).hz)
        assertEquals(1, (commands[2] as SetElectrochromicDimmingCommand).level)
    }

    // ── Store CRUD + override layering ──────────────────────────────────────

    @Test
    fun initialState_containsBuiltInsWithoutOverridesOrCustoms() {
        val store = PerGameProfileStore()
        val state = store.current
        assertEquals(10, state.builtInProfiles.size)
        assertEquals(0, state.overrideCount)
        assertEquals(0, state.customProfileCount)
        assertFalse(state.hasOverrides)
        assertNull(state.activeProfile)
        assertNull(state.lastMatch)
        assertEquals(BUILT_IN_GAME_PROFILES, state.profiles)
        assertEquals(state.profiles, store.listProfiles())
        assertEquals(state.profiles, store.profiles)
        assertEquals(10, store.profiles.size)
        assertEquals("cyberpunk-2077", store.getProfile("CYBERPUNK-2077")?.gameId)
        assertNull(store.getProfile("missing"))
        assertNull(store.getProfile("  "))
    }

    @Test
    fun upsertBuiltIn_storesOverrideAndLeavesBuiltInsPristine() {
        val store = PerGameProfileStore()
        val original = store.getProfile("tactical-fps")!!
        val modified = original.copy(
            dimmingLevel = 1,
            crosshairColorHex = "#FFFFFF",
            customNotes = "user tuned",
        )
        val saved = store.upsertProfile(modified)
        assertEquals("#FFFFFF", saved.crosshairColorHex)
        assertTrue(store.isOverridden("tactical-fps"))
        assertTrue(store.current.hasOverrides)
        assertEquals(1, store.current.overrideCount)
        assertEquals(1, store.current.profileById("tactical-fps")?.dimmingLevel)
        // Built-in catalog and stored builtInProfiles remain unchanged.
        assertEquals(original, store.builtInProfiles.first { it.gameId == "tactical-fps" })
        assertEquals(original, BuiltInGameProfiles.byId("tactical-fps"))
        // Resolved list preserves catalog order.
        val resolved = store.profiles
        assertEquals(10, resolved.size)
        assertEquals("tactical-fps", resolved[1].gameId)
        assertEquals(1, resolved[1].dimmingLevel)
        // Saving the exact built-in again clears the override.
        store.upsertProfile(original)
        assertFalse(store.isOverridden("tactical-fps"))
        assertEquals(0, store.current.overrideCount)
    }

    @Test
    fun upsertBuiltIn_matchesIdCaseInsensitivelyAndCanonicalizesKey() {
        val store = PerGameProfileStore()
        val custom = customProfile(id = "Tactical-FPS", aliases = listOf("com.alias.fps"))
        val saved = store.upsertProfile(custom)
        assertEquals("tactical-fps", saved.gameId)
        assertTrue(store.isOverridden("tactical-fps"))
        assertEquals(0, store.current.customProfileCount)
        assertEquals(10, store.profiles.size)
        assertEquals("com.alias.fps", store.getProfile("tactical-fps")?.packageOrExecutableNames?.single())
    }

    @Test
    fun resetToBuiltIn_clearsOverrideAndRestoresDefault() {
        val store = PerGameProfileStore()
        val original = BUILT_IN_GAME_PROFILES.first { it.gameId == "elden-ring" }
        store.upsertProfile(original.copy(dimmingLevel = 0, refreshHz = 120))
        assertEquals(0, store.getProfile("elden-ring")?.dimmingLevel)
        store.setActiveProfile("elden-ring")
        val restored = store.resetToBuiltIn("ELDEN-RING")
        assertEquals(original, restored)
        assertFalse(store.isOverridden("elden-ring"))
        assertEquals(original, store.getProfile("elden-ring"))
        assertEquals(original, store.current.activeProfile)
        // No override left: reset is still idempotent and returns built-in.
        assertEquals(original, store.resetToBuiltIn("elden-ring"))
        assertNull(store.resetToBuiltIn("custom-missing"))
    }

    @Test
    fun deleteProfile_clearsOverrideButRejectsUntouchedBuiltIn() {
        val store = PerGameProfileStore()
        assertFalse(store.deleteProfile("ederen-ring"))
        assertFalse(store.deleteProfile("elden-ring"))
        assertFalse(store.deleteProfile("  "))
        val original = BUILT_IN_GAME_PROFILES.first { it.gameId == "elden-ring" }
        store.upsertProfile(original.copy(dimmingLevel = 1))
        assertTrue(store.deleteProfile("elden-ring"))
        assertFalse(store.isOverridden("elden-ring"))
        assertEquals(original, store.getProfile("elden-ring"))
        assertFalse(store.deleteProfile("elden-ring"))
    }

    @Test
    fun upsertCustom_addsUpdatesAndDeletes() {
        val store = PerGameProfileStore()
        val profile = customProfile()
        val saved = store.upsertProfile(profile)
        assertEquals(profile, saved)
        assertEquals(11, store.profiles.size)
        assertEquals(1, store.current.customProfileCount)
        assertEquals(profile, store.getProfile("custom-racer"))
        assertEquals(profile, store.current.userProfiles.single())

        val updated = store.upsertProfile(profile.copy(dimmingLevel = 4, title = "Custom Racer v2"))
        assertEquals(4, updated.dimmingLevel)
        assertEquals("Custom Racer v2", updated.title)
        assertEquals(1, store.current.customProfileCount)
        assertEquals(11, store.profiles.size)

        assertTrue(store.deleteProfile("CUSTOM-RACER"))
        assertNull(store.getProfile("custom-racer"))
        assertEquals(10, store.profiles.size)
        assertFalse(store.deleteProfile("custom-racer"))
    }

    @Test
    fun updateProfile_appliesTransformToBuiltInAndCustom() {
        val store = PerGameProfileStore()
        val builtIn = store.updateProfile("blood-hunt-xr") {
            it.copy(crosshairColorHex = "#00ff00", dndShieldEnabled = false)
        }
        assertEquals("#00FF00", builtIn?.crosshairColorHex)
        assertFalse(builtIn?.dndShieldEnabled ?: true)
        assertTrue(store.isOverridden("blood-hunt-xr"))

        store.upsertProfile(customProfile())
        val custom = store.updateProfile("custom-racer") { it.copy(refreshHz = 90) }
        assertEquals(90, custom?.refreshHz)
        assertNull(store.updateProfile("missing") { it })
    }

    @Test
    fun resetAllToBuiltIn_preservesCustomProfilesAndRefreshesActive() {
        val store = PerGameProfileStore()
        val defaultCyber = store.getProfile("cyberpunk-2077")!!
        store.updateProfile("cyberpunk-2077") { it.copy(dimmingLevel = 0) }
        store.updateProfile("tactical-fps") { it.copy(dimmingLevel = 0) }
        store.upsertProfile(customProfile())
        store.setActiveProfile("cyberpunk-2077")
        val state = store.resetAllToBuiltIn()
        assertEquals(0, state.overrideCount)
        assertEquals(1, state.customProfileCount)
        assertEquals(defaultCyber, state.profileById("cyberpunk-2077"))
        assertEquals(defaultCyber, state.activeProfile)
        assertEquals(11, state.profiles.size)

        val cleared = store.clearCustomProfiles()
        assertEquals(0, cleared.customProfileCount)
        assertEquals(10, cleared.profiles.size)
        assertEquals(defaultCyber, cleared.activeProfile)
    }

    @Test
    fun clearCustomProfiles_clearsActiveWhenPointingAtCustom() {
        val store = PerGameProfileStore()
        store.upsertProfile(customProfile())
        store.setActiveProfile("custom-racer")
        val state = store.clearCustomProfiles()
        assertNull(state.activeProfile)
        assertEquals(0, state.customProfileCount)
    }

    @Test
    fun setActiveProfile_setsKnownAndIgnoresUnknown() {
        val store = PerGameProfileStore()
        assertNull(store.setActiveProfile("missing"))
        val profile = store.setActiveProfile("retro-crt")
        assertEquals("retro-crt", profile?.gameId)
        assertEquals("retro-crt", store.current.activeProfile?.gameId)
        assertEquals("retro-crt", store.current.activeProfileId)
        assertNull(store.setActiveProfile(" "))
    }

    @Test
    fun constructor_appliesInitialOverridesAndCustomProfiles() {
        val modified = BUILT_IN_GAME_PROFILES.first { it.gameId == "retro-crt" }.copy(dimmingLevel = 0)
        val custom = customProfile()
        val store = PerGameProfileStore(
            initialOverrides = listOf(modified, customProfile(id = "custom-two", title = "Custom Two")),
            initialCustomProfiles = listOf(custom),
        )
        assertTrue(store.isOverridden("retro-crt"))
        assertEquals(0, store.getProfile("retro-crt")?.dimmingLevel)
        assertNotNull(store.getProfile("custom-racer"))
        assertNotNull(store.getProfile("custom-two"))
        assertEquals(2, store.current.customProfileCount)
    }

    @Test
    fun stateFlow_emitsEveryMutation() {
        val store = PerGameProfileStore()
        val emissions = mutableListOf<GameProfileStoreState>()
        emissions += store.state.value
        store.upsertProfile(customProfile())
        emissions += store.state.value
        store.setActiveProfile("custom-racer")
        emissions += store.state.value
        store.matchGame("cs2.exe")
        emissions += store.state.value
        val matchedId = store.current.activeProfileId
        assertEquals("tactical-fps", matchedId)
        assertEquals(4, emissions.size)
        assertEquals(1, emissions[1].customProfileCount)
        assertEquals("custom-racer", emissions[2].activeProfileId)
        assertEquals("tactical-fps", emissions[3].activeProfileId)
        assertNotNull(emissions[3].lastMatch)
        assertTrue(store.state.value === store.current)
    }

    // ── JSON archive import / export ────────────────────────────────────────

    @Test
    fun exportArchiveJson_includesAllResolvedProfiles() {
        val store = PerGameProfileStore(clock = { 42_000L })
        val json = store.exportArchiveJson()
        assertTrue(json.contains("\"schemaVersion\": 1"))
        assertTrue(json.contains("\"exportedAtMillis\": 42000"))
        assertTrue(json.contains("cyberpunk-2077"))
        assertTrue(json.contains("aura-pulse-120"))
        assertTrue(json.contains("\"bose_spatial\"") || json.contains("BOSE_SPATIAL"))
        assertEquals(json, store.exportArchive())
        assertEquals(json, store.exportJson())

        val compact = store.exportArchiveJson(pretty = false)
        assertFalse(compact.contains("\n"))
        assertTrue(compact.contains("\"schemaVersion\""))
    }

    @Test
    fun archive_roundTripsOverridesAndCustomProfiles() {
        val source = PerGameProfileStore(clock = { 100L })
        source.updateProfile("tactical-fps") { it.copy(dimmingLevel = 2, crosshairColorHex = "#00ff00") }
        source.upsertProfile(customProfile())
        source.setActiveProfile("custom-racer")
        val json = source.exportArchiveJson()

        val target = PerGameProfileStore()
        assertTrue(target.importArchiveJson(json))
        assertEquals(source.profiles, target.profiles)
        assertEquals(1, target.current.overrideCount)
        assertEquals(1, target.current.customProfileCount)
        assertEquals("#00FF00", target.getProfile("tactical-fps")?.crosshairColorHex)
        assertEquals("custom-racer", target.getProfile("custom-racer")?.gameId)
        // Active profile restored from archive profiles.
        assertEquals("custom-racer", target.current.activeProfile?.gameId)
        assertNull(target.current.lastMatch)

        assertTrue(target.importArchive(json))
        assertTrue(target.importJson(json))
    }

    @Test
    fun archive_importReplacesExistingStateAndHandlesDefaults() {
        val source = PerGameProfileStore()
        val json = source.exportArchiveJson()
        val target = PerGameProfileStore()
        target.updateProfile("elden-ring") { it.copy(dimmingLevel = 0) }
        target.upsertProfile(customProfile())
        target.matchGame("cs2.exe")
        assertTrue(target.importArchiveJson(json))
        assertEquals(BUILT_IN_GAME_PROFILES, target.profiles)
        assertEquals(0, target.current.overrideCount)
        assertEquals(0, target.current.customProfileCount)
        assertNull(target.current.lastMatch)
        assertNull(target.current.activeProfile)
    }

    @Test
    fun archive_importAcceptsRawProfileArray() {
        val profiles = listOf(
            BUILT_IN_GAME_PROFILES.first { it.gameId == "retro-crt" }.copy(dimmingLevel = 1),
            customProfile(),
        )
        val json = PerGameProfileStore().exportProfilesJson(profiles)
        val target = PerGameProfileStore()
        assertTrue(target.importArchiveJson(json))
        assertEquals(1, target.current.overrideCount)
        assertEquals(1, target.current.customProfileCount)
        assertEquals(1, target.getProfile("retro-crt")?.dimmingLevel)
        assertEquals("Custom Racer", target.getProfile("custom-racer")?.title)
    }

    @Test
    fun archive_rejectsMalformedAndFutureDocumentsWithoutMutatingState() {
        val store = PerGameProfileStore()
        store.updateProfile("cyberpunk-2077") { it.copy(dimmingLevel = 1) }
        store.upsertProfile(customProfile())
        val before = store.current
        assertFalse(store.importArchiveJson(""))
        assertFalse(store.importArchiveJson("   "))
        assertFalse(store.importArchiveJson("{not valid json"))
        assertFalse(store.importArchiveJson("""{"schemaVersion":99,"profiles":[]}"""))
        assertFalse(store.importArchiveJson("""{"schemaVersion":0,"profiles":[]}"""))
        assertFalse(store.importArchiveJson("""{"schemaVersion":1,"profiles":"nope"}"""))
        assertEquals(before, store.current)
        assertEquals(before.profiles, store.profiles)
    }

    @Test
    fun importProfilesJson_mergesArraysArchivesAndSingleProfiles() {
        val store = PerGameProfileStore()
        val array = store.exportProfilesJson(listOf(customProfile(id = "c1", title = "C1")))
        val imported = store.importProfilesJson(array)
        assertEquals(1, imported?.size)
        assertEquals("c1", imported?.single()?.gameId)
        assertNotNull(store.getProfile("c1"))

        val modified = BUILT_IN_GAME_PROFILES.first { it.gameId == "hades-indie-120" }.copy(dimmingLevel = 5)
        val archiveJson = store.exportArchiveJson()
        assertNotNull(archiveJson)
        val archive = AuraJson.state.encodeToString(
            GameProfileArchive.serializer(),
            GameProfileArchive(profiles = listOf(modified)),
        )
        val merged = store.importProfilesJson(archive)
        assertEquals(1, merged?.size)
        assertEquals(5, store.getProfile("hades-indie-120")?.dimmingLevel)
        assertNotNull(store.getProfile("c1"))

        val single = AuraJson.state.encodeToString(
            GameSpatialProfile.serializer(),
            customProfile(id = "c2", title = "C2"),
        )
        val singleImport = store.importProfilesJson(single)
        assertEquals("c2", singleImport?.single()?.gameId)
        assertNull(store.importProfilesJson("   "))
        assertNull(store.importProfilesJson("[] broken"))
        assertNull(store.importProfilesJson("""{"schemaVersion":99,"profiles":[]}"""))
    }

    @Test
    fun exportProfilesJson_canLimitListAndRoundTrip() {
        val store = PerGameProfileStore()
        val subset = listOf(store.getProfile("retro-crt")!!, store.getProfile("blood-hunt-xr")!!)
        val json = store.exportProfilesJson(subset, pretty = false)
        assertFalse(json.contains("\n"))
        val target = PerGameProfileStore()
        assertNotNull(target.importProfilesJson(json))
        assertEquals(subset[0], target.getProfile("retro-crt"))
        assertEquals(subset[1], target.getProfile("blood-hunt-xr"))
    }

    @Test
    fun profile_hasAliasNamedChecksIdTitleAndAliases() {
        val profile = customProfile(aliases = listOf("custom.exe"))
        assertTrue(profile.hasAliasNamed("custom-racer"))
        assertTrue(profile.hasAliasNamed("CUSTOM RACER"))
        assertTrue(profile.hasAliasNamed("CUSTOM.EXE"))
        assertFalse(profile.hasAliasNamed("other"))
        assertFalse(profile.hasAliasNamed("  "))
    }
}
