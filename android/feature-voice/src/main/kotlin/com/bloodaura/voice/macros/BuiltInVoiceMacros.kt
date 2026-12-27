package com.bloodaura.voice.macros

import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.SetDisplayBrightnessCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowSlot
import com.bloodaura.core.protocol.WorkspaceLayout
import com.bloodaura.core.protocol.XrBackdrop

/**
 * Eight flagship, ready-to-run Blood Aura spatial routines shipped with the
 * voice module. Every step uses one of the 24 canonical [com.bloodaura.core.protocol.AuraCommand]s
 * so the routines run identically on device and in the web simulator.
 */
object BuiltInVoiceMacros {
    const val MOVIE_NIGHT_ID = "movie-night"
    const val CODE_MODE_ID = "code-mode"
    const val BOSS_FIGHT_ID = "boss-fight"
    const val BLOOD_XR_ARCADE_ID = "blood-xr-arcade"
    const val ZEN_FOCUS_ID = "zen-focus"
    const val CLEAR_EYES_ID = "clear-eyes"
    const val PARTY_HUB_ID = "party-hub"
    const val BATTERY_SAVER_ID = "battery-saver"

    const val STEAM_DECK_RULE_ID = "dp-in-steam-deck-boss-fight"
    const val BATTERY_LOW_RULE_ID = "battery-low-saver"

    /** Short spoken aliases resolved by [VoiceMacroEngine]'s fuzzy matcher. */
    val ALIASES: Map<String, List<String>> = mapOf(
        MOVIE_NIGHT_ID to listOf(
            "movie", "cinema", "movie time", "theater mode", "theatre mode",
            "film night", "plex night", "watch a movie",
        ),
        CODE_MODE_ID to listOf(
            "code", "coding", "coding time", "programming mode", "hacker mode",
            "programmer mode", "build mode", "ide mode",
        ),
        BOSS_FIGHT_ID to listOf(
            "boss", "gaming", "game", "games", "gaming time", "game time",
            "fps mode", "console mode", "play games", "play a game",
        ),
        BLOOD_XR_ARCADE_ID to listOf(
            "arcade", "blood hunt", "blood arcade", "xr arcade", "blood xr",
            "play blood hunt",
        ),
        ZEN_FOCUS_ID to listOf(
            "zen", "focus", "deep focus", "do not disturb", "concentrate",
            "study mode", "quiet mode", "work focus",
        ),
        CLEAR_EYES_ID to listOf(
            "clear", "clear view", "clear sight", "see through", "real world",
            "transparent mode", "clear passthrough", "passthrough",
        ),
        PARTY_HUB_ID to listOf(
            "party", "party time", "social hub", "friends mode", "friends",
            "hangout mode", "music night",
        ),
        BATTERY_SAVER_ID to listOf(
            "battery", "power saver", "power save", "low power", "low battery",
            "eco mode", "power saving", "save battery", "extend battery",
        ),
    )

    val ALL: List<VoiceMacro> = listOf(
        VoiceMacro(
            id = MOVIE_NIGHT_ID,
            name = "Movie Night",
            triggerPhrases = listOf(
                "movie night",
                "movie mode",
                "cinema mode",
                "movie night mode",
            ),
            steps = listOf(
                SwitchModeCommand(AuraMode.IMAX_CINEMA),
                SetElectrochromicDimmingCommand(level = 5),
                OpenAppCommand(
                    target = "plex",
                    kind = WindowKind.MEDIA_PLAYER,
                    slot = WindowSlot.CENTER,
                ),
                AudioControlCommand(eqPreset = AudioEqPreset.CINEMA_BASS),
                SetVoicePersonaCommand(voiceId = "oscar", language = "en"),
            ),
            spokenConfirmation = "Movie Night is on. IMAX Cinema engaged, dimming set to five, Plex open, Cinema Bass tuned, and Oscar is speaking.",
            iconGlyph = "🎬",
            builtIn = true,
        ),
        VoiceMacro(
            id = CODE_MODE_ID,
            name = "Code Mode",
            triggerPhrases = listOf(
                "code mode",
                "coding mode",
                "developer mode",
                "dev mode",
                "work mode",
            ),
            steps = listOf(
                SwitchModeCommand(AuraMode.COMMAND_CENTER),
                SetElectrochromicDimmingCommand(level = 2),
                OpenAppCommand(target = "github", kind = WindowKind.WEB_PANEL, slot = WindowSlot.LEFT),
                OpenAppCommand(target = "terminal", kind = WindowKind.ANDROID_APP, slot = WindowSlot.RIGHT),
                OpenAppCommand(target = "docs", kind = WindowKind.WEB_PANEL, slot = WindowSlot.UPPER),
                ArrangeWorkspaceCommand(WorkspaceLayout.PANORAMIC_ARC),
            ),
            spokenConfirmation = "Code Mode ready. GitHub, Terminal and Docs are arranged on a Panoramic Arc at dimming two.",
            iconGlyph = "💻",
            builtIn = true,
        ),
        VoiceMacro(
            id = BOSS_FIGHT_ID,
            name = "Boss Fight",
            triggerPhrases = listOf(
                "boss fight",
                "boss fight mode",
                "boss mode",
                "gaming mode",
                "game mode",
            ),
            steps = listOf(
                SwitchModeCommand(AuraMode.HYPER_GAMING),
                SetRefreshRateCommand(hz = 120),
                OpenAppCommand(target = "dp_in", kind = WindowKind.DP_IN_STREAM, slot = WindowSlot.CENTER),
                GamingProfileCommand(
                    dpInEnabled = true,
                    lowLatencyMode = true,
                    fpsOverlay = true,
                    crosshairHud = true,
                ),
                AudioControlCommand(eqPreset = AudioEqPreset.GAMING_FOOTSTEPS),
            ),
            spokenConfirmation = "Boss Fight engaged. Hyper Gaming at one twenty hertz, DP-In live, FPS HUD and crosshair on, Gaming Footsteps audio locked in.",
            iconGlyph = "🎮",
            builtIn = true,
        ),
        VoiceMacro(
            id = BLOOD_XR_ARCADE_ID,
            name = "Blood XR Arcade",
            triggerPhrases = listOf(
                "blood xr arcade",
                "xr arcade",
                "arcade mode",
                "blood hunt",
                "blood hunt mode",
            ),
            steps = listOf(
                SwitchModeCommand(AuraMode.SPATIAL_PARTY),
                SetElectrochromicDimmingCommand(level = 1),
                LaunchBloodXrWorldCommand(worldId = "blood-hunt", immersive = true),
                MutateXrSceneCommand(backdrop = XrBackdrop.CRIMSON_NEBULA),
            ),
            spokenConfirmation = "Blood XR Arcade launched. Spatial Sandbox at dimming one with Blood Hunt in a Crimson Nebula.",
            iconGlyph = "🩸",
            builtIn = true,
        ),
        VoiceMacro(
            id = ZEN_FOCUS_ID,
            name = "Zen Focus",
            triggerPhrases = listOf(
                "zen focus",
                "zen mode",
                "focus mode",
                "deep focus",
            ),
            steps = listOf(
                SwitchModeCommand(AuraMode.FOCUS_POD),
                SetElectrochromicDimmingCommand(level = 3),
                AudioControlCommand(eqPreset = AudioEqPreset.VOICE_CLARITY),
                SetVoicePersonaCommand(voiceId = "haruka", language = "ja"),
            ),
            spokenConfirmation = "Zen Focus activated. Focus Pod at dimming three, Voice Clarity EQ, and Haruka is your voice.",
            iconGlyph = "🧘",
            builtIn = true,
        ),
        VoiceMacro(
            id = CLEAR_EYES_ID,
            name = "Clear Eyes",
            triggerPhrases = listOf(
                "clear eyes",
                "clear view",
                "clear passthrough",
                "passthrough mode",
            ),
            steps = listOf(
                SetElectrochromicDimmingCommand(level = 0),
                CloseAppCommand(closeAll = true),
                AudioControlCommand(mute = true),
            ),
            spokenConfirmation = "Clear Eyes. Dimming cleared for full passthrough, non-pinned panels parked, and audio muted.",
            iconGlyph = "👁",
            builtIn = true,
        ),
        VoiceMacro(
            id = PARTY_HUB_ID,
            name = "Party Hub",
            triggerPhrases = listOf(
                "party hub",
                "party mode",
                "party time",
                "social mode",
            ),
            steps = listOf(
                SwitchModeCommand(AuraMode.SPATIAL_PARTY),
                OpenAppCommand(target = "spotify", kind = WindowKind.MEDIA_PLAYER, slot = WindowSlot.LEFT),
                OpenAppCommand(target = "discord", kind = WindowKind.ANDROID_APP, slot = WindowSlot.RIGHT),
                OpenAppCommand(target = "youtube", kind = WindowKind.WEB_PANEL, slot = WindowSlot.CENTER),
                ArrangeWorkspaceCommand(WorkspaceLayout.CAROUSEL_RING),
            ),
            spokenConfirmation = "Party Hub is live. Spotify, Discord and YouTube are floating around a Carousel Ring in Spatial Sandbox.",
            iconGlyph = "🎉",
            builtIn = true,
        ),
        VoiceMacro(
            id = BATTERY_SAVER_ID,
            name = "Battery Saver",
            triggerPhrases = listOf(
                "battery saver",
                "battery saver mode",
                "power saver",
                "low power mode",
                "save battery",
            ),
            steps = listOf(
                SetRefreshRateCommand(hz = 72),
                SetDisplayBrightnessCommand(percent = 45),
                SetElectrochromicDimmingCommand(level = 2),
                CloseAppCommand(closeAll = true),
            ),
            spokenConfirmation = "Battery Saver on. Refresh rate lowered to seventy-two hertz, brightness at forty-five percent, dimming two, and background panels hibernated.",
            iconGlyph = "🔋",
            builtIn = true,
        ),
    )

    /**
     * Default event automations:
     *  - Plugging a Steam Deck (or generic USB-C DP-In source) into DP-In auto-runs Boss Fight.
     *  - A low-battery event at or below 15% auto-runs Battery Saver.
     */
    val DEFAULT_AUTOMATIONS: List<MacroAutomationRule> = listOf(
        MacroAutomationRule(
            id = STEAM_DECK_RULE_ID,
            macroId = BOSS_FIGHT_ID,
            event = MacroTriggerEvent.DP_IN_CONNECTED,
            sourceContains = "steam deck",
        ),
        MacroAutomationRule(
            id = BATTERY_LOW_RULE_ID,
            macroId = BATTERY_SAVER_ID,
            event = MacroTriggerEvent.BATTERY_LOW,
            maxBatteryPercent = 15,
        ),
    )

    fun byId(id: String): VoiceMacro? = ALL.firstOrNull { it.id == id }

    fun ids(): List<String> = ALL.map { it.id }
}
