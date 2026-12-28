package com.bloodaura.voice.nlu

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.ListOpenWindowsCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.MoveResizeWindowCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.PalmMenuHand
import com.bloodaura.core.protocol.PinWindowCommand
import com.bloodaura.core.protocol.PuckTouchpadMode
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SetDisplayBrightnessCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.StartVoiceCloneCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.ThemePresetId
import com.bloodaura.core.protocol.ToggleHandRaysCommand
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowSlot
import com.bloodaura.core.protocol.WorkspaceLayout
import com.bloodaura.core.protocol.XrBackdrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineSpatialNluEngineTest {

    private val engine = OfflineSpatialNluEngine()

    private fun parse(text: String): OfflineNluResult = engine.parse(text)

    private fun single(text: String): AuraCommand {
        val result = parse(text)
        assertFalse(
            "Expected offline spatial parse for '$text' but got fallback: ${result.matchedIntent}",
            result.needsCloudFallback,
        )
        assertEquals("Expected exactly one command for '$text'", 1, result.commands.size)
        return result.commands.first()
    }

    private inline fun <reified T : AuraCommand> parseAs(text: String): T {
        val command = single(text)
        assertTrue(
            "Expected ${T::class.simpleName} for '$text' but got ${command::class.simpleName}",
            command is T,
        )
        return command as T
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 1. open_app
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun openAppResolvesYouTubeAliasAndMediaKind() {
        val cmd = parseAs<OpenAppCommand>("open yt")
        assertEquals("youtube", cmd.target)
        assertEquals(WindowKind.MEDIA_PLAYER, cmd.kind)
        assertEquals(WindowSlot.AUTO, cmd.slot)
    }

    @Test
    fun openAppResolvesPlexAlias() {
        val cmd = parseAs<OpenAppCommand>("launch plex")
        assertEquals("plex", cmd.target)
        assertEquals(WindowKind.MEDIA_PLAYER, cmd.kind)
    }

    @Test
    fun openAppResolvesSpotifyAlias() {
        val cmd = parseAs<OpenAppCommand>("open spotify")
        assertEquals("spotify", cmd.target)
        assertEquals(WindowKind.MEDIA_PLAYER, cmd.kind)
    }

    @Test
    fun openAppExtractsWindowSlot() {
        val cmd = parseAs<OpenAppCommand>("open youtube on the left")
        assertEquals("youtube", cmd.target)
        assertEquals(WindowSlot.LEFT, cmd.slot)
    }

    @Test
    fun openAppExtractsWidthAndCurve() {
        val cmd = parseAs<OpenAppCommand>("open netflix 2 meters wide curved 30 degrees")
        assertEquals("netflix", cmd.target)
        assertEquals(2f, cmd.widthMeters!!, 0.001f)
        assertEquals(30f, cmd.curveDeg!!, 0.001f)
    }

    @Test
    fun openAppResolvesUnknownTargetAndStripsStopWords() {
        val cmd = parseAs<OpenAppCommand>("open my fitness app")
        assertEquals("fitness", cmd.target)
        assertEquals(WindowKind.ANDROID_APP, cmd.kind)
    }

    @Test
    fun openAppResolvesProductivityWebApps() {
        val cmd = parseAs<OpenAppCommand>("open google docs")
        assertEquals("docs", cmd.target)
        assertEquals(WindowKind.WEB_PANEL, cmd.kind)
    }

    @Test
    fun openAppResolvesPlayStoreAndChrome() {
        val store = parseAs<OpenAppCommand>("launch play store")
        assertEquals("play-store", store.target)
        assertEquals(WindowKind.WEB_PANEL, store.kind)
        val chrome = parseAs<OpenAppCommand>("open chrome")
        assertEquals("chrome", chrome.target)
        assertEquals(WindowKind.ANDROID_APP, chrome.kind)
    }

    @Test
    fun openAppResolvesDpInStream() {
        val cmd = parseAs<OpenAppCommand>("open usb c")
        assertEquals("dp_in", cmd.target)
        assertEquals(WindowKind.DP_IN_STREAM, cmd.kind)
    }

    @Test
    fun openAppResolvesUrlAsWebPanel() {
        val cmd = parseAs<OpenAppCommand>("open example.com")
        assertEquals("example.com", cmd.target)
        assertEquals(WindowKind.WEB_PANEL, cmd.kind)
    }

    @Test
    fun openAppSupportsMultipleTargetsInOneClause() {
        val result = parse("open youtube and spotify")
        assertFalse(result.needsCloudFallback)
        val opens = result.commands.filterIsInstance<OpenAppCommand>()
        assertEquals(listOf("youtube", "spotify"), opens.map { it.target })
    }

    @Test
    fun playKnownAppOpensItInsteadOfTransportPlay() {
        val cmd = parseAs<OpenAppCommand>("play youtube")
        assertEquals("youtube", cmd.target)
        assertEquals(WindowKind.MEDIA_PLAYER, cmd.kind)
    }

    @Test
    fun openAppSpanishVerbWorks() {
        val cmd = parseAs<OpenAppCommand>("abre plex")
        assertEquals("plex", cmd.target)
    }

    @Test
    fun openAppGermanVerbWorks() {
        val cmd = parseAs<OpenAppCommand>("öffne youtube")
        assertEquals("youtube", cmd.target)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 2. close_app
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun closeAppByAliasUsesTitleMatch() {
        val cmd = parseAs<CloseAppCommand>("close youtube")
        assertEquals("YouTube", cmd.titleMatch)
        assertFalse(cmd.closeAll)
    }

    @Test
    fun closeAllWindowsSetsCloseAll() {
        val cmd = parseAs<CloseAppCommand>("close all windows")
        assertTrue(cmd.closeAll)
        assertNull(cmd.titleMatch)
    }

    @Test
    fun closeEverythingSetsCloseAll() {
        val cmd = parseAs<CloseAppCommand>("dismiss everything")
        assertTrue(cmd.closeAll)
    }

    @Test
    fun closeSpecificWindowNumber() {
        val cmd = parseAs<CloseAppCommand>("close window 3")
        assertEquals("3", cmd.windowId)
    }

    @Test
    fun closeAppClosingActiveWindow() {
        val cmd = parseAs<CloseAppCommand>("close this window")
        assertEquals("active", cmd.windowId)
    }

    @Test
    fun closeAppFrenchVerbWorks() {
        val cmd = parseAs<CloseAppCommand>("ferme spotify")
        assertEquals("Spotify", cmd.titleMatch)
    }

    @Test
    fun closeMultipleAppsInOneClause() {
        val result = parse("close youtube and netflix")
        val closes = result.commands.filterIsInstance<CloseAppCommand>()
        assertEquals(listOf("YouTube", "Netflix"), closes.map { it.titleMatch })
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 3. focus_window
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun focusWindowByAlias() {
        val cmd = parseAs<FocusWindowCommand>("focus on youtube")
        assertEquals("YouTube", cmd.titleMatch)
    }

    @Test
    fun focusWindowByNumber() {
        val cmd = parseAs<FocusWindowCommand>("focus window 2")
        assertEquals("2", cmd.windowId)
    }

    @Test
    fun focusActiveWindow() {
        val cmd = parseAs<FocusWindowCommand>("focus this window")
        assertEquals("active", cmd.windowId)
    }

    @Test
    fun focusWindowBringToFront() {
        val cmd = parseAs<FocusWindowCommand>("bring plex to the front")
        assertEquals("Plex", cmd.titleMatch)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 4. arrange_workspace
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun arrangeWorkspaceDefaultsToPanoramicArc() {
        val cmd = parseAs<ArrangeWorkspaceCommand>("arrange windows")
        assertEquals(WorkspaceLayout.PANORAMIC_ARC, cmd.layout)
        assertNull(cmd.radiusMeters)
        assertNull(cmd.curvatureDeg)
    }

    @Test
    fun arrangeWorkspaceGridWithRadiusAndCurvature() {
        val cmd = parseAs<ArrangeWorkspaceCommand>("arrange my windows in a grid at radius 2.5 with 30 degree curve")
        assertEquals(WorkspaceLayout.TIERED_WALL, cmd.layout)
        assertEquals(2.5f, cmd.radiusMeters!!, 0.001f)
        assertEquals(30f, cmd.curvatureDeg!!, 0.001f)
    }

    @Test
    fun arrangeWorkspaceCarouselRing() {
        val cmd = parseAs<ArrangeWorkspaceCommand>("tile windows into a carousel ring")
        assertEquals(WorkspaceLayout.CAROUSEL_RING, cmd.layout)
    }

    @Test
    fun arrangeWorkspaceGamingCockpit() {
        val cmd = parseAs<ArrangeWorkspaceCommand>("set layout to gaming cockpit")
        assertEquals(WorkspaceLayout.GAMING_COCKPIT, cmd.layout)
    }

    @Test
    fun arrangeWorkspaceStackedFocus() {
        val cmd = parseAs<ArrangeWorkspaceCommand>("change layout to stacked focus")
        assertEquals(WorkspaceLayout.STACKED_FOCUS, cmd.layout)
    }

    @Test
    fun arrangeWorkspaceCinemaHero() {
        val cmd = parseAs<ArrangeWorkspaceCommand>("arrange workspace in cinema hero layout")
        assertEquals(WorkspaceLayout.CINEMA_HERO, cmd.layout)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 5. move_resize_window
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun moveWindowLeftUsesActiveWindow() {
        val cmd = parseAs<MoveResizeWindowCommand>("move it left")
        assertEquals("active", cmd.windowId)
        assertEquals(-0.3f, cmd.x!!, 0.001f)
        assertNull(cmd.y)
        assertNull(cmd.z)
    }

    @Test
    fun moveNamedAppRightWithMeters() {
        val cmd = parseAs<MoveResizeWindowCommand>("move netflix 0.5 meters right")
        assertEquals("netflix", cmd.windowId)
        assertEquals(0.5f, cmd.x!!, 0.001f)
    }

    @Test
    fun moveCloserAdjustsDepth() {
        val cmd = parseAs<MoveResizeWindowCommand>("bring it closer")
        assertNotNull(cmd.z)
        assertTrue(cmd.z!! < 0f)
        assertNull(cmd.x)
    }

    @Test
    fun moveUpAndLeftInOneClause() {
        val cmd = parseAs<MoveResizeWindowCommand>("nudge it up and left")
        assertEquals(-0.3f, cmd.x!!, 0.001f)
        assertEquals(0.3f, cmd.y!!, 0.001f)
    }

    @Test
    fun makeBiggerScalesUp() {
        val cmd = parseAs<MoveResizeWindowCommand>("make it bigger")
        assertEquals(1.25f, cmd.scale!!, 0.001f)
    }

    @Test
    fun shrinkScalesDown() {
        val cmd = parseAs<MoveResizeWindowCommand>("shrink the window")
        assertEquals(0.8f, cmd.scale!!, 0.001f)
    }

    @Test
    fun resizePercentSetsScale() {
        val cmd = parseAs<MoveResizeWindowCommand>("resize it to 150%")
        assertEquals(1.5f, cmd.scale!!, 0.001f)
    }

    @Test
    fun curveWindowSetsCurveDegrees() {
        val cmd = parseAs<MoveResizeWindowCommand>("curve it 25")
        assertEquals(25f, cmd.curveDeg!!, 0.001f)
    }

    @Test
    fun moveSpecificWindowNumber() {
        val cmd = parseAs<MoveResizeWindowCommand>("move window 3 left")
        assertEquals("3", cmd.windowId)
        assertEquals(-0.3f, cmd.x!!, 0.001f)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 6. pin_window
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun pinWindowToWorld6Dof() {
        val cmd = parseAs<PinWindowCommand>("pin youtube to the world anchor")
        assertEquals("youtube", cmd.windowId)
        assertEquals(AnchorMode.WORLD_6DOF, cmd.anchorMode)
    }

    @Test
    fun pinWindowToHeadHud() {
        val cmd = parseAs<PinWindowCommand>("pin this window to the head hud")
        assertEquals("active", cmd.windowId)
        assertEquals(AnchorMode.HEAD_HUD, cmd.anchorMode)
    }

    @Test
    fun pinWindowToBodyFollow() {
        val cmd = parseAs<PinWindowCommand>("pin plex to body follow")
        assertEquals("plex", cmd.windowId)
        assertEquals(AnchorMode.BODY_FOLLOW, cmd.anchorMode)
    }

    @Test
    fun unpinProducesPinCommand() {
        val cmd = parseAs<PinWindowCommand>("unpin youtube")
        assertEquals("youtube", cmd.windowId)
        assertEquals(AnchorMode.WORLD_6DOF, cmd.anchorMode)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 7. switch_mode
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun switchToImaxCinema() {
        val cmd = parseAs<SwitchModeCommand>("switch to cinema mode")
        assertEquals(AuraMode.IMAX_CINEMA, cmd.mode)
    }

    @Test
    fun switchToHyperGaming() {
        val cmd = parseAs<SwitchModeCommand>("switch to gaming mode")
        assertEquals(AuraMode.HYPER_GAMING, cmd.mode)
    }

    @Test
    fun switchToFocusPod() {
        val cmd = parseAs<SwitchModeCommand>("turn on focus mode")
        assertEquals(AuraMode.FOCUS_POD, cmd.mode)
    }

    @Test
    fun switchToCommandCenter() {
        val cmd = parseAs<SwitchModeCommand>("go to command center")
        assertEquals(AuraMode.COMMAND_CENTER, cmd.mode)
    }

    @Test
    fun switchToSpatialParty() {
        val cmd = parseAs<SwitchModeCommand>("switch to spatial sandbox")
        assertEquals(AuraMode.SPATIAL_PARTY, cmd.mode)
    }

    @Test
    fun switchModeSpanishPhrase() {
        val cmd = parseAs<SwitchModeCommand>("cambia a modo cine")
        assertEquals(AuraMode.IMAX_CINEMA, cmd.mode)
    }

    @Test
    fun switchModeJapanesePhrase() {
        val cmd = parseAs<SwitchModeCommand>("シネマモードに切り替えて")
        assertEquals(AuraMode.IMAX_CINEMA, cmd.mode)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 8. set_electrochromic_dimming
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun maxDimmingMapsToFive() {
        val cmd = parseAs<SetElectrochromicDimmingCommand>("max dimming")
        assertEquals(5, cmd.level)
        assertNull(cmd.auto)
    }

    @Test
    fun clearMapsToZero() {
        val cmd = parseAs<SetElectrochromicDimmingCommand>("clear")
        assertEquals(0, cmd.level)
    }

    @Test
    fun clearLensesMapsToZero() {
        val cmd = parseAs<SetElectrochromicDimmingCommand>("clear lenses")
        assertEquals(0, cmd.level)
    }

    @Test
    fun explicitDimmingLevel() {
        val cmd = parseAs<SetElectrochromicDimmingCommand>("dim to 4")
        assertEquals(4, cmd.level)
    }

    @Test
    fun standaloneLevelSlot() {
        val cmd = parseAs<SetElectrochromicDimmingCommand>("level 3")
        assertEquals(3, cmd.level)
    }

    @Test
    fun relativeDarkerProducesLevelFourWithConfidence() {
        val result = parse("make it darker")
        assertFalse(result.needsCloudFallback)
        val cmd = result.commands.single() as SetElectrochromicDimmingCommand
        assertEquals(4, cmd.level)
        assertTrue(result.confidence >= 0.7f)
    }

    @Test
    fun relativeBrighterProducesLevelOne() {
        val cmd = parseAs<SetElectrochromicDimmingCommand>("brighter")
        assertEquals(1, cmd.level)
    }

    @Test
    fun autoDimmingSetsAutoFlag() {
        val cmd = parseAs<SetElectrochromicDimmingCommand>("auto dimming")
        assertTrue(cmd.auto == true)
        assertNull(cmd.level)
    }

    @Test
    fun dimmingPercentMapsToLevels() {
        val cmd = parseAs<SetElectrochromicDimmingCommand>("dim to 50%")
        assertEquals(3, cmd.level)
    }

    @Test
    fun dimmingSpanishVerbWorks() {
        val cmd = parseAs<SetElectrochromicDimmingCommand>("oscurecer max")
        assertEquals(5, cmd.level)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 9. set_refresh_rate
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun refreshRate120Hz() {
        val cmd = parseAs<SetRefreshRateCommand>("set refresh rate to 120 hz")
        assertEquals(120, cmd.hz)
    }

    @Test
    fun refreshRate90Hz() {
        val cmd = parseAs<SetRefreshRateCommand>("change refresh rate to 90")
        assertEquals(90, cmd.hz)
    }

    @Test
    fun refreshRate72HzAttachedUnit() {
        val cmd = parseAs<SetRefreshRateCommand>("switch to 72hz")
        assertEquals(72, cmd.hz)
    }

    @Test
    fun refreshRateHighPreset() {
        val cmd = parseAs<SetRefreshRateCommand>("enable high refresh")
        assertEquals(120, cmd.hz)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 10. set_display_brightness
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun brightnessPercent() {
        val cmd = parseAs<SetDisplayBrightnessCommand>("set brightness to 70")
        assertEquals(70, cmd.percent)
    }

    @Test
    fun brightnessMax() {
        val cmd = parseAs<SetDisplayBrightnessCommand>("max brightness")
        assertEquals(100, cmd.percent)
    }

    @Test
    fun brightnessRelativeIncreaseByDelta() {
        val cmd = parseAs<SetDisplayBrightnessCommand>("increase brightness by 10")
        assertEquals(60, cmd.percent)
    }

    @Test
    fun dimScreenAdjustsDisplayBrightness() {
        val cmd = parseAs<SetDisplayBrightnessCommand>("dim the screen to 20")
        assertEquals(20, cmd.percent)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 11. media_control
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun mediaPlay() {
        val cmd = parseAs<MediaControlCommand>("play")
        assertEquals(MediaAction.PLAY, cmd.action)
    }

    @Test
    fun mediaPause() {
        val cmd = parseAs<MediaControlCommand>("pause the music")
        assertEquals(MediaAction.PAUSE, cmd.action)
    }

    @Test
    fun mediaNextTrack() {
        val cmd = parseAs<MediaControlCommand>("next track")
        assertEquals(MediaAction.NEXT, cmd.action)
    }

    @Test
    fun mediaPreviousTrack() {
        val cmd = parseAs<MediaControlCommand>("previous track")
        assertEquals(MediaAction.PREVIOUS, cmd.action)
    }

    @Test
    fun mediaSeekForwardSeconds() {
        val cmd = parseAs<MediaControlCommand>("seek forward 30 seconds")
        assertEquals(MediaAction.SEEK_FORWARD, cmd.action)
        assertEquals(30f, cmd.seconds!!, 0.001f)
    }

    @Test
    fun mediaSeekBackSeconds() {
        val cmd = parseAs<MediaControlCommand>("rewind 15 seconds")
        assertEquals(MediaAction.SEEK_BACK, cmd.action)
        assertEquals(15f, cmd.seconds!!, 0.001f)
    }

    @Test
    fun mediaGoBackSeconds() {
        val cmd = parseAs<MediaControlCommand>("go back 15 seconds")
        assertEquals(MediaAction.SEEK_BACK, cmd.action)
        assertEquals(15f, cmd.seconds!!, 0.001f)
    }

    @Test
    fun mediaToggleSubtitles() {
        val cmd = parseAs<MediaControlCommand>("turn on subtitles")
        assertEquals(MediaAction.TOGGLE_SUBTITLES, cmd.action)
    }

    @Test
    fun mediaToggleAmbientGlow() {
        val cmd = parseAs<MediaControlCommand>("toggle ambient glow")
        assertEquals(MediaAction.TOGGLE_AMBIENT_GLOW, cmd.action)
    }

    @Test
    fun mediaTogglePlayback() {
        val cmd = parseAs<MediaControlCommand>("toggle playback")
        assertEquals(MediaAction.TOGGLE, cmd.action)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 12. audio_control
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun audioVolumePercent() {
        val cmd = parseAs<AudioControlCommand>("set volume to 65%")
        assertEquals(65, cmd.volumePercent)
        assertNull(cmd.mute)
    }

    @Test
    fun audioMute() {
        val cmd = parseAs<AudioControlCommand>("mute")
        assertEquals(true, cmd.mute)
    }

    @Test
    fun audioUnmute() {
        val cmd = parseAs<AudioControlCommand>("unmute")
        assertEquals(false, cmd.mute)
    }

    @Test
    fun audioLouderPreset() {
        val cmd = parseAs<AudioControlCommand>("turn it up")
        assertEquals(80, cmd.volumePercent)
    }

    @Test
    fun audioEqCinemaBass() {
        val cmd = parseAs<AudioControlCommand>("cinema bass")
        assertEquals(AudioEqPreset.CINEMA_BASS, cmd.eqPreset)
    }

    @Test
    fun audioEqGamingFootsteps() {
        val cmd = parseAs<AudioControlCommand>("gaming footsteps")
        assertEquals(AudioEqPreset.GAMING_FOOTSTEPS, cmd.eqPreset)
    }

    @Test
    fun audioEqVoiceClarity() {
        val cmd = parseAs<AudioControlCommand>("voice clarity")
        assertEquals(AudioEqPreset.VOICE_CLARITY, cmd.eqPreset)
    }

    @Test
    fun audioSpatialAnchorToggle() {
        val cmd = parseAs<AudioControlCommand>("spatial audio anchor on")
        assertEquals(true, cmd.spatialAnchorAudio)
        assertNull(cmd.eqPreset)
    }

    @Test
    fun audioFrenchVolumeIncrease() {
        val cmd = parseAs<AudioControlCommand>("augmente le volume")
        assertEquals(80, cmd.volumePercent)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 13. launch_blood_xr_world
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun launchBloodHuntWorld() {
        val cmd = parseAs<LaunchBloodXrWorldCommand>("launch blood hunt")
        assertEquals("blood-hunt", cmd.worldId)
        assertFalse(cmd.immersive)
    }

    @Test
    fun launchAuraPulseImmersive() {
        val cmd = parseAs<LaunchBloodXrWorldCommand>("launch aura pulse world immersive")
        assertEquals("aura-pulse", cmd.worldId)
        assertTrue(cmd.immersive)
    }

    @Test
    fun launchSolarWorld() {
        val cmd = parseAs<LaunchBloodXrWorldCommand>("start solar world")
        assertEquals("aura-solar", cmd.worldId)
    }

    @Test
    fun launchCinemaWorldImmersive() {
        val cmd = parseAs<LaunchBloodXrWorldCommand>("enter the cinema world in immersive mode")
        assertEquals("aura-cinema", cmd.worldId)
        assertTrue(cmd.immersive)
    }

    @Test
    fun launchEveryWorldFromItsDisplayedNameOrCommonShortName() {
        for (world in BloodXrCatalog.WORLDS) {
            val cmd = parseAs<LaunchBloodXrWorldCommand>("step inside ${world.title}")
            assertEquals(world.title, world.id, cmd.worldId)
            assertTrue(world.title, cmd.immersive)
            val short = world.title.removePrefix("Aura ")
            assertEquals(short, world.id, parseAs<LaunchBloodXrWorldCommand>("open $short").worldId)
        }
        parseAs<OpenAppCommand>("open Google Earth")
        for ((said, id) in mapOf("globe" to "aura-earth", "studio 3d" to "aura-studio3d", "synth" to "aura-synth")) {
            assertEquals(said, id, parseAs<LaunchBloodXrWorldCommand>("open $said").worldId)
        }
    }

    @Test
    fun steppingInsideAWorldSurroundsYouWithIt() {
        for (said in listOf("step inside aura zen", "step into aura zen", "take me to aura zen")) {
            val cmd = parseAs<LaunchBloodXrWorldCommand>(said)
            assertEquals(said, "aura-zen", cmd.worldId)
            assertTrue(said, cmd.immersive)
        }
        assertFalse(parseAs<LaunchBloodXrWorldCommand>("open aura zen").immersive)
    }

    @Test
    fun launchWorldObeysNonImmersiveKeyword() {
        val cmd = parseAs<LaunchBloodXrWorldCommand>("launch blood hunt non immersive")
        assertEquals("blood-hunt", cmd.worldId)
        assertFalse(cmd.immersive)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 14. mutate_xr_scene
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun mutateBackdropCyberDeck() {
        val cmd = parseAs<MutateXrSceneCommand>("set backdrop to cyber deck")
        assertEquals(XrBackdrop.CYBER_DECK, cmd.backdrop)
    }

    @Test
    fun mutateAccentHex() {
        val cmd = parseAs<MutateXrSceneCommand>("set xr accent color to #ff0000")
        assertEquals("#FF0000", cmd.accentColorHex)
    }

    @Test
    fun mutateAccentNamedColor() {
        val cmd = parseAs<MutateXrSceneCommand>("change accent color to cyan")
        assertEquals("#38BDF8", cmd.accentColorHex)
    }

    @Test
    fun mutateGridAndParticlesTogether() {
        val cmd = parseAs<MutateXrSceneCommand>("set grid intensity 0.8 with ambient particles off")
        assertEquals(0.8f, cmd.gridIntensity!!, 0.001f)
        assertEquals(false, cmd.ambientParticles)
    }

    @Test
    fun enablePassthroughSelectsBackdrop() {
        val cmd = parseAs<MutateXrSceneCommand>("enable passthrough")
        assertEquals(XrBackdrop.PASSTHROUGH_CLEAR, cmd.backdrop)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 15. gaming_profile
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun enableGamingProfileSetsAllFlagsTrue() {
        val cmd = parseAs<GamingProfileCommand>("enable gaming profile")
        assertEquals(true, cmd.dpInEnabled)
        assertEquals(true, cmd.lowLatencyMode)
        assertEquals(true, cmd.fpsOverlay)
        assertEquals(true, cmd.crosshairHud)
    }

    @Test
    fun disableGamingProfileSetsAllFlagsFalse() {
        val cmd = parseAs<GamingProfileCommand>("disable gaming profile")
        assertEquals(false, cmd.dpInEnabled)
        assertEquals(false, cmd.lowLatencyMode)
        assertEquals(false, cmd.fpsOverlay)
        assertEquals(false, cmd.crosshairHud)
    }

    @Test
    fun gamingCrosshairHudOnly() {
        val cmd = parseAs<GamingProfileCommand>("turn on crosshair hud")
        assertEquals(true, cmd.crosshairHud)
        assertNull(cmd.fpsOverlay)
        assertNull(cmd.lowLatencyMode)
    }

    @Test
    fun gamingFpsCounterOff() {
        val cmd = parseAs<GamingProfileCommand>("hide fps counter")
        assertEquals(false, cmd.fpsOverlay)
        assertNull(cmd.crosshairHud)
    }

    @Test
    fun gamingLowLatencyOnly() {
        val cmd = parseAs<GamingProfileCommand>("enable low latency mode")
        assertEquals(true, cmd.lowLatencyMode)
        assertNull(cmd.crosshairHud)
    }

    @Test
    fun gamingDpInOnly() {
        val cmd = parseAs<GamingProfileCommand>("enable dp in")
        assertEquals(true, cmd.dpInEnabled)
        assertNull(cmd.lowLatencyMode)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 16. set_voice_persona
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun voicePersonaAmelia() {
        val cmd = parseAs<SetVoicePersonaCommand>("switch voice to amelia")
        assertEquals("amelia", cmd.voiceId)
        assertNull(cmd.language)
        assertNull(cmd.speechRate)
    }

    @Test
    fun voicePersonaHaruka() {
        val cmd = parseAs<SetVoicePersonaCommand>("use haruka voice")
        assertEquals("haruka", cmd.voiceId)
    }

    @Test
    fun voicePersonaLanguageFrench() {
        val cmd = parseAs<SetVoicePersonaCommand>("speak french")
        assertEquals("fr", cmd.language)
        assertNull(cmd.voiceId)
    }

    @Test
    fun voicePersonaFasterRate() {
        val cmd = parseAs<SetVoicePersonaCommand>("speak faster")
        assertEquals(1.25f, cmd.speechRate!!, 0.001f)
    }

    @Test
    fun voicePersonaSlowerRate() {
        val cmd = parseAs<SetVoicePersonaCommand>("slow down your voice")
        assertEquals(0.8f, cmd.speechRate!!, 0.001f)
    }

    @Test
    fun voicePersonaSpatialCaptionsOff() {
        val cmd = parseAs<SetVoicePersonaCommand>("turn off spatial captions")
        assertEquals(false, cmd.spatialCaptions)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 17. start_voice_clone
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun voiceCloneNamed() {
        val cmd = parseAs<StartVoiceCloneCommand>("clone my voice as robin")
        assertEquals("robin", cmd.voiceName)
        assertNull(cmd.language)
    }

    @Test
    fun voiceCloneDefaultName() {
        val cmd = parseAs<StartVoiceCloneCommand>("start voice clone")
        assertEquals("my-voice", cmd.voiceName)
    }

    @Test
    fun voiceCloneWithLanguage() {
        val cmd = parseAs<StartVoiceCloneCommand>("clone my voice in japanese as hana")
        assertEquals("hana", cmd.voiceName)
        assertEquals("ja", cmd.language)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 18/19. save/load_workspace_snapshot
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun saveSnapshotNamedWithAs() {
        val cmd = parseAs<SaveWorkspaceSnapshotCommand>("save workspace as work mode")
        assertEquals("work mode", cmd.snapshotName)
    }

    @Test
    fun saveSnapshotDefaultName() {
        val cmd = parseAs<SaveWorkspaceSnapshotCommand>("save workspace")
        assertEquals("default", cmd.snapshotName)
    }

    @Test
    fun loadSnapshotNamed() {
        val cmd = parseAs<LoadWorkspaceSnapshotCommand>("load workspace work")
        assertEquals("work", cmd.snapshotName)
    }

    @Test
    fun saveAndLoadPresetRoundTripName() {
        val save = parseAs<SaveWorkspaceSnapshotCommand>("save preset gaming")
        val load = parseAs<LoadWorkspaceSnapshotCommand>("load preset gaming")
        assertEquals("gaming", save.snapshotName)
        assertEquals(save.snapshotName, load.snapshotName)
    }

    @Test
    fun loadSnapshotWithAs() {
        val cmd = parseAs<LoadWorkspaceSnapshotCommand>("load workspace as movie night")
        assertEquals("movie night", cmd.snapshotName)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 20. recenter_space
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun recenterSpaceDefaultsExcludePinned() {
        val cmd = parseAs<RecenterSpaceCommand>("recenter space")
        assertFalse(cmd.includePinned)
    }

    @Test
    fun recenterEverythingIncludesPinned() {
        val cmd = parseAs<RecenterSpaceCommand>("recenter everything including pinned")
        assertTrue(cmd.includePinned)
    }

    @Test
    fun resetViewRecenters() {
        val cmd = parseAs<RecenterSpaceCommand>("reset my view")
        assertFalse(cmd.includePinned)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 21. toggle_hand_rays
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun handRaysOn() {
        val cmd = parseAs<ToggleHandRaysCommand>("turn on hand rays")
        assertEquals(true, cmd.raysVisible)
        assertNull(cmd.palmMenuHand)
        assertNull(cmd.puckTouchpadMode)
    }

    @Test
    fun handRaysOff() {
        val cmd = parseAs<ToggleHandRaysCommand>("hide hand rays")
        assertEquals(false, cmd.raysVisible)
    }

    @Test
    fun palmMenuLeftHand() {
        val cmd = parseAs<ToggleHandRaysCommand>("set palm menu to left hand")
        assertEquals(PalmMenuHand.LEFT, cmd.palmMenuHand)
        assertNull(cmd.raysVisible)
    }

    @Test
    fun puckScrollWheelMode() {
        val cmd = parseAs<ToggleHandRaysCommand>("set puck to scroll wheel")
        assertEquals(PuckTouchpadMode.SCROLL_WHEEL, cmd.puckTouchpadMode)
    }

    @Test
    fun puckTrackpadMode() {
        val cmd = parseAs<ToggleHandRaysCommand>("puck touchpad mode trackpad")
        assertEquals(PuckTouchpadMode.TRACKPAD, cmd.puckTouchpadMode)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 22. customize_theme
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun themeBloodCrimson() {
        val cmd = parseAs<CustomizeThemeCommand>("change theme to blood crimson")
        assertEquals(ThemePresetId.BLOOD_CRIMSON, cmd.preset)
    }

    @Test
    fun themeNeonArcade() {
        val cmd = parseAs<CustomizeThemeCommand>("set theme to neon arcade")
        assertEquals(ThemePresetId.NEON_ARCADE, cmd.preset)
    }

    @Test
    fun themeBorderGlowAndPanelOpacity() {
        val cmd = parseAs<CustomizeThemeCommand>("set border glow to 0.8 and panel opacity to 50%")
        assertNull(cmd.preset)
        assertEquals(0.8f, cmd.borderGlow!!, 0.001f)
        assertEquals(0.5f, cmd.panelOpacity!!, 0.001f)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 23. list_open_windows
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun listOpenWindows() {
        val cmd = single("list open windows")
        assertTrue(cmd is ListOpenWindowsCommand)
    }

    @Test
    fun whatsOpenListsWindows() {
        val cmd = single("what's open")
        assertTrue(cmd is ListOpenWindowsCommand)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 24. capture_spatial_moment
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun capturePhoto() {
        val cmd = parseAs<CaptureSpatialMomentCommand>("take a photo")
        assertEquals(CaptureKind.PHOTO, cmd.kind)
    }

    @Test
    fun captureScreenshot() {
        val cmd = parseAs<CaptureSpatialMomentCommand>("take a screenshot")
        assertEquals(CaptureKind.PHOTO, cmd.kind)
    }

    @Test
    fun captureClip() {
        val cmd = parseAs<CaptureSpatialMomentCommand>("record a 15 second clip")
        assertEquals(CaptureKind.CLIP_15S, cmd.kind)
    }

    @Test
    fun captureSpatialMomentDefaultsToPhoto() {
        val cmd = parseAs<CaptureSpatialMomentCommand>("capture spatial moment")
        assertEquals(CaptureKind.PHOTO, cmd.kind)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Compound multi-intent utterances
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun compoundExampleEmitsThreeCommandsInOrder() {
        val result = parse("Switch to cinema mode, dim to 5, and open Plex")
        assertFalse(result.needsCloudFallback)
        assertEquals(3, result.commands.size)
        assertTrue(result.commands[0] is SwitchModeCommand)
        assertEquals(AuraMode.IMAX_CINEMA, (result.commands[0] as SwitchModeCommand).mode)
        assertTrue(result.commands[1] is SetElectrochromicDimmingCommand)
        assertEquals(5, (result.commands[1] as SetElectrochromicDimmingCommand).level)
        assertTrue(result.commands[2] is OpenAppCommand)
        val plex = result.commands[2] as OpenAppCommand
        assertEquals("plex", plex.target)
        assertEquals(WindowKind.MEDIA_PLAYER, plex.kind)
        assertEquals("switch_mode+set_electrochromic_dimming+open_app", result.matchedIntent)
        assertTrue(result.confidence >= 0.9f)
        assertTrue(result.spokenConfirmation.contains("IMAX Cinema"))
        assertTrue(result.spokenConfirmation.contains("Plex"))
    }

    @Test
    fun compoundWithThenSplitsTwoCommands() {
        val result = parse("Open YouTube then increase volume to 70")
        assertFalse(result.needsCloudFallback)
        assertEquals(2, result.commands.size)
        assertEquals("youtube", (result.commands[0] as OpenAppCommand).target)
        assertEquals(70, (result.commands[1] as AudioControlCommand).volumePercent)
    }

    @Test
    fun compoundFourCommands() {
        val result = parse("Dim to 5, open plex, play next track, and mute")
        assertFalse(result.needsCloudFallback)
        assertEquals(4, result.commands.size)
        assertEquals(5, (result.commands[0] as SetElectrochromicDimmingCommand).level)
        assertEquals("plex", (result.commands[1] as OpenAppCommand).target)
        assertEquals(MediaAction.NEXT, (result.commands[2] as MediaControlCommand).action)
        assertEquals(true, (result.commands[3] as AudioControlCommand).mute)
    }

    @Test
    fun compoundWithAndClippedWithoutComma() {
        val result = parse("dim to 5 and open youtube")
        assertFalse(result.needsCloudFallback)
        assertEquals(2, result.commands.size)
        assertTrue(result.commands[0] is SetElectrochromicDimmingCommand)
        assertEquals("youtube", (result.commands[1] as OpenAppCommand).target)
    }

    @Test
    fun compoundFrenchUtterance() {
        val result = parse("ouvre spotify, augmente le volume")
        assertFalse(result.needsCloudFallback)
        assertEquals(2, result.commands.size)
        assertEquals("spotify", (result.commands[0] as OpenAppCommand).target)
        assertEquals(80, (result.commands[1] as AudioControlCommand).volumePercent)
    }

    @Test
    fun compoundCapturesAllFourCommandsWithRecenterLast() {
        val result = parse("close all windows, set refresh rate to 120 hz, turn on hand rays, and recenter")
        assertFalse(result.needsCloudFallback)
        assertEquals(4, result.commands.size)
        assertTrue((result.commands[0] as CloseAppCommand).closeAll)
        assertEquals(120, (result.commands[1] as SetRefreshRateCommand).hz)
        assertEquals(true, (result.commands[2] as ToggleHandRaysCommand).raysVisible)
        assertFalse((result.commands[3] as RecenterSpaceCommand).includePinned)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Cloud fallback detection (offline spatial control vs general knowledge)
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun capitalOfJapanNeedsCloudFallback() {
        val result = parse("What's the capital of Japan?")
        assertTrue(result.needsCloudFallback)
        assertTrue(result.commands.isEmpty())
        assertEquals("general_knowledge_query", result.matchedIntent)
        assertTrue(result.confidence < 0.62f)
        assertTrue(result.spokenConfirmation.isNotBlank())
    }

    @Test
    fun weatherQuestionNeedsCloudFallback() {
        val result = parse("Will it rain tomorrow?")
        assertTrue(result.needsCloudFallback)
        assertTrue(result.commands.isEmpty())
        assertEquals("general_knowledge_query", result.matchedIntent)
    }

    @Test
    fun jokeRequestNeedsCloudFallback() {
        val result = parse("tell me a joke")
        assertTrue(result.needsCloudFallback)
        assertTrue(result.commands.isEmpty())
    }

    @Test
    fun translationRequestNeedsCloudFallback() {
        val result = parse("translate hello into French")
        assertTrue(result.needsCloudFallback)
        assertTrue(result.commands.isEmpty())
    }

    @Test
    fun openEndedQuestionWithoutQuestionMarkStillFallsBack() {
        val result = parse("what is the capital of japan")
        assertTrue(result.needsCloudFallback)
        assertEquals("general_knowledge_query", result.matchedIntent)
    }

    @Test
    fun mixedSpatialAndQuestionEmitsSpatialAndRequestsFallback() {
        val result = parse("dim to 5 and what's the capital of Japan")
        assertTrue(result.needsCloudFallback)
        assertEquals(1, result.commands.size)
        assertEquals(5, (result.commands[0] as SetElectrochromicDimmingCommand).level)
        assertEquals("set_electrochromic_dimming+general_knowledge_query", result.matchedIntent)
        assertTrue(result.confidence < 0.62f)
    }

    @Test
    fun unknownUtteranceFallsBackWithLowConfidence() {
        val result = parse("blorp flim flam")
        assertTrue(result.needsCloudFallback)
        assertTrue(result.commands.isEmpty())
        assertEquals("unknown", result.matchedIntent)
        assertEquals(0.12f, result.confidence, 0.001f)
    }

    @Test
    fun emptyUtteranceReturnsFallbackResult() {
        val result = parse("   ")
        assertTrue(result.needsCloudFallback)
        assertTrue(result.commands.isEmpty())
        assertEquals("empty", result.matchedIntent)
        assertTrue(result.spokenConfirmation.isNotBlank())
    }

    @Test
    fun ordinarySpatialCommandDoesNotNeedCloudFallback() {
        val result = parse("open youtube")
        assertFalse(result.needsCloudFallback)
        assertEquals("open_app", result.matchedIntent)
        assertTrue(result.confidence >= 0.9f)
        assertTrue(result.spokenConfirmation.contains("YouTube"))
    }

    @Test
    fun engineIsFullyOfflineAndReusableAcrossCalls() {
        assertTrue(engine.isFullyOffline)
        val first = parse("What's the capital of Japan?")
        assertTrue(first.needsCloudFallback)
        val second = parse("dim to 5")
        assertFalse(second.needsCloudFallback)
        assertEquals(5, (second.commands.single() as SetElectrochromicDimmingCommand).level)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Capabilities + static helpers + wake word
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun explainCapabilitiesHandledOfflineWithoutCommand() {
        val result = parse("what can you do")
        assertFalse(result.needsCloudFallback)
        assertTrue(result.commands.isEmpty())
        assertEquals("explain_capabilities", result.matchedIntent)
        assertEquals(0.94f, result.confidence, 0.001f)
        assertTrue(result.spokenConfirmation.contains("offline"))
    }

    @Test
    fun helpWithTargetStillExecutesSpatialCommand() {
        val result = parse("help me open youtube")
        assertFalse(result.needsCloudFallback)
        assertEquals("open_app", result.matchedIntent)
        assertEquals("youtube", (result.commands.single() as OpenAppCommand).target)
    }

    @Test
    fun wakeWordIsStripped() {
        val result = parse("Hey Aura, open YouTube")
        assertFalse(result.needsCloudFallback)
        assertEquals("youtube", (result.commands.single() as OpenAppCommand).target)
    }

    @Test
    fun wakeWordDoesNotBreakAuraPulseWorld() {
        val cmd = parseAs<LaunchBloodXrWorldCommand>("launch aura pulse")
        assertEquals("aura-pulse", cmd.worldId)
    }

    @Test
    fun companionParseAndInterpretWork() {
        val direct = OfflineSpatialNluEngine.parse("set brightness to 40")
        assertFalse(direct.needsCloudFallback)
        assertEquals(40, (direct.commands.single() as SetDisplayBrightnessCommand).percent)
        val interpreted = OfflineSpatialNluEngine().interpret("mute")
        assertEquals(true, (interpreted.commands.single() as AudioControlCommand).mute)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Full 24-command coverage map
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun everySingleOneOfThe24ProtocolCommandsIsReachableOffline() {
        val utterances = mapOf(
            OpenAppCommand::class to "open youtube",
            CloseAppCommand::class to "close youtube",
            FocusWindowCommand::class to "focus on youtube",
            ArrangeWorkspaceCommand::class to "arrange windows",
            MoveResizeWindowCommand::class to "move it left",
            PinWindowCommand::class to "pin youtube to head hud",
            SwitchModeCommand::class to "switch to cinema mode",
            SetElectrochromicDimmingCommand::class to "max dimming",
            SetRefreshRateCommand::class to "set refresh rate to 120 hz",
            SetDisplayBrightnessCommand::class to "set brightness to 70",
            MediaControlCommand::class to "next track",
            AudioControlCommand::class to "mute",
            LaunchBloodXrWorldCommand::class to "launch blood hunt",
            MutateXrSceneCommand::class to "set backdrop to cyber deck",
            GamingProfileCommand::class to "enable crosshair",
            SetVoicePersonaCommand::class to "use amelia voice",
            StartVoiceCloneCommand::class to "clone my voice as robin",
            SaveWorkspaceSnapshotCommand::class to "save workspace as work",
            LoadWorkspaceSnapshotCommand::class to "load workspace work",
            RecenterSpaceCommand::class to "recenter space",
            ToggleHandRaysCommand::class to "turn on hand rays",
            CustomizeThemeCommand::class to "change theme to blood crimson",
            ListOpenWindowsCommand::class to "list open windows",
            CaptureSpatialMomentCommand::class to "take a photo",
        )
        assertEquals(24, utterances.size)
        val reached = LinkedHashSet<Any>()
        for ((expected, utterance) in utterances) {
            val result = parse(utterance)
            assertFalse("'$utterance' unexpectedly needed cloud fallback", result.needsCloudFallback)
            val command = result.commands.firstOrNull()
            assertNotNull("'$utterance' produced no command", command)
            assertEquals("'$utterance' matched wrong command", expected, command!!::class)
            reached.add(command::class)
        }
        assertEquals(24, reached.size)
    }
}
