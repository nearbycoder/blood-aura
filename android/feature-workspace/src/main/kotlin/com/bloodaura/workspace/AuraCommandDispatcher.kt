package com.bloodaura.workspace

import com.bloodaura.core.hardware.AuraHandGestureEngine
import com.bloodaura.core.hardware.DpInSource
import com.bloodaura.core.hardware.DisplayPortInManager
import com.bloodaura.core.hardware.ElectrochromicDimmerController
import com.bloodaura.core.hardware.PuckTouchpadController
import com.bloodaura.core.hardware.SpatialAudioRouter
import com.bloodaura.core.protocol.AuraAudioState
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandBus
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.AuraHardwareState
import com.bloodaura.core.protocol.AuraJson
import com.bloodaura.core.protocol.AuraLanguages
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraThemePreset
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.GamingProfileCommand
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
import com.bloodaura.core.protocol.SpatialCapture
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.StartVoiceCloneCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.ToggleHandRaysCommand
import com.bloodaura.core.protocol.VoiceCloneSession
import com.bloodaura.core.protocol.WebAppCatalog
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowLod
import com.bloodaura.core.protocol.WindowSlot
import com.bloodaura.core.protocol.WorkspaceLayout
import com.bloodaura.core.voice.AuraVoiceBridge
import com.bloodaura.core.voice.AuraVoiceCloning
import com.bloodaura.core.xr.AuraModuleSlots
import com.bloodaura.core.xr.AuraPlatformActions
import com.bloodaura.core.xr.NoOpAuraPlatformActions
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

/**
 * Reference implementation of [AuraCommandBus] handling all 24 commands from
 * `shared/protocol/aura_commands.json`.
 *
 * The dispatcher is the single writer of [AuraWorkspaceState]; it coordinates
 * the window manager, layout engine, electrochromic dimmer, spatial audio
 * router, DP-In manager, snapshot store, hand-gesture engine, puck controller
 * and optional voice bridge.
 */
class AuraCommandDispatcher(
    val windowManager: SpatialWindowManager = SpatialWindowManager(),
    val layoutEngine: SpatialLayoutEngine = SpatialLayoutEngine(),
    val dimmer: ElectrochromicDimmerController = ElectrochromicDimmerController(),
    val audioRouter: SpatialAudioRouter = SpatialAudioRouter(),
    val dpIn: DisplayPortInManager = DisplayPortInManager(),
    val snapshotStore: WorkspaceSnapshotStore = WorkspaceSnapshotStore(),
    val handGestures: AuraHandGestureEngine = AuraHandGestureEngine(),
    val puckController: PuckTouchpadController = PuckTouchpadController(),
    voiceBridge: AuraVoiceBridge? = null,
    val platform: AuraPlatformActions = NoOpAuraPlatformActions,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : AuraCommandBus {

    @Volatile
    private var _voiceBridge: AuraVoiceBridge? = voiceBridge

    /** Bound voice loop (may be attached after construction to break the dispatcher ↔ voice cycle). */
    val voiceBridge: AuraVoiceBridge? get() = _voiceBridge

    fun attachVoiceBridge(bridge: AuraVoiceBridge?) {
        _voiceBridge = bridge
    }

    private val _state = MutableStateFlow(
        initialState().syncAll(),
    )
    override val state: StateFlow<AuraWorkspaceState> = _state

    private val mutex = Mutex()

    private fun initialState(): AuraWorkspaceState = AuraWorkspaceState(
        hardware = AuraHardwareState(
            dimmingLevel = dimmer.level,
            autoDimming = dimmer.auto,
            refreshRateHz = AuraMode.COMMAND_CENTER.targetRefreshHz,
        ),
    )

    /** Populate the list after a cold start without restoring windows or blocking the first frame. */
    suspend fun refreshSnapshotNames() {
        mutex.withLock {
            val names = try {
                withContext(Dispatchers.IO) { snapshotStore.list() }
            } catch (_: IOException) {
                return // Keep the last good list. A save or load reports the storage problem.
            }
            _state.value = _state.value.copy(snapshotNames = names)
        }
    }

    override suspend fun dispatch(command: AuraCommand): AuraCommandResult = applyCommand(command, includeState = true)

    override suspend fun dispatchLocal(command: AuraCommand): AuraCommandResult = applyCommand(command, includeState = false)

    private suspend fun applyCommand(command: AuraCommand, includeState: Boolean): AuraCommandResult = mutex.withLock {
        val before = _state.value
        val raw = try {
            handle(command)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            AuraCommandResult(false, "Failed to ${command.name}: ${t.message ?: t::class.simpleName}")
        }
        if (!raw.success) _state.value = before
        if (includeState) raw.copy(stateJson = AuraJson.encodeState(_state.value)) else raw
    }

    // ── Command router ──────────────────────────────────────────────────────

    private suspend fun handle(command: AuraCommand): AuraCommandResult = when (command) {
        is OpenAppCommand -> handleOpenApp(command)
        is CloseAppCommand -> handleCloseApp(command)
        is FocusWindowCommand -> handleFocusWindow(command)
        is ArrangeWorkspaceCommand -> handleArrangeWorkspace(command)
        is MoveResizeWindowCommand -> handleMoveResizeWindow(command)
        is PinWindowCommand -> handlePinWindow(command)
        is SwitchModeCommand -> handleSwitchMode(command)
        is SetElectrochromicDimmingCommand -> handleSetDimming(command)
        is SetRefreshRateCommand -> handleSetRefreshRate(command)
        is SetDisplayBrightnessCommand -> handleSetBrightness(command)
        is MediaControlCommand -> handleMediaControl(command)
        is AudioControlCommand -> handleAudioControl(command)
        is LaunchBloodXrWorldCommand -> handleLaunchBloodXrWorld(command)
        is MutateXrSceneCommand -> handleMutateXrScene(command)
        is GamingProfileCommand -> handleGamingProfile(command)
        is SetVoicePersonaCommand -> handleSetVoicePersona(command)
        is StartVoiceCloneCommand -> handleStartVoiceClone(command)
        is SaveWorkspaceSnapshotCommand -> handleSaveSnapshot(command)
        is LoadWorkspaceSnapshotCommand -> handleLoadSnapshot(command)
        is RecenterSpaceCommand -> handleRecenter(command)
        is ToggleHandRaysCommand -> handleToggleHandRays(command)
        is CustomizeThemeCommand -> handleCustomizeTheme(command)
        is ListOpenWindowsCommand -> handleListOpenWindows()
        is CaptureSpatialMomentCommand -> handleCaptureSpatialMoment(command)
    }

    // ── 1. open_app ──────────────────────────────────────────────────────────

    private fun handleOpenApp(command: OpenAppCommand): AuraCommandResult {
        val target = command.target.trim()
        if (target.isEmpty()) return fail("open_app requires a non-empty target")
        val kind = command.kind ?: inferKind(target)
        val now = clock()

        if (kind == WindowKind.BLOOD_XR_WORLD) {
            val worldId = normalizeWorldId(target)
            if (worldId.isEmpty()) return fail("open_app blood_xr_world requires a world id")
            return launchBloodXr(worldId, immersive = false, now = now, slot = command.slot)
        }
        if (kind == WindowKind.DP_IN_STREAM) {
            return openOrFocusDpIn(now)
        }

        val title = titleFor(kind, target)
        val window = windowManager.openWindow(
            OpenWindowRequest(
                title = title,
                kind = kind,
                target = target,
                slot = command.slot,
                widthMeters = command.widthMeters,
                aspectRatio = command.aspectRatio,
                curveDeg = command.curveDeg,
                worldId = null,
                immersive = false,
            ),
            nowMillis = now,
        )
        var launchedNote = ""
        if (kind == WindowKind.ANDROID_APP || kind == WindowKind.WEB_PANEL || kind == WindowKind.MEDIA_PLAYER) {
            val launchTarget = if (kind == WindowKind.WEB_PANEL) resolveWebUrl(target) else target
            val launched = runCatching { platform.launchAndroidApp(launchTarget, title, window.id) }.getOrDefault(false)
            if (kind == WindowKind.ANDROID_APP && !launched) {
                launchedNote = " (placeholder panel; app launch unavailable)"
            }
        }
        val draft = _state.value.copy(
            activeWorldId = windowManager.state.value.activeWorldId,
        )
        return succeed(draft, "Opened $title (${kind.wire}) as ${window.id} in ${windowManager.state.value.layout.label}$launchedNote")
    }

    // ── 2. close_app ─────────────────────────────────────────────────────────

    private fun handleCloseApp(command: CloseAppCommand): AuraCommandResult {
        val now = clock()
        val closed: List<SpatialWindow> = when {
            command.closeAll -> {
                val result = windowManager.closeAllNonPinned(now)
                if (result.isEmpty()) {
                    return fail("No non-pinned windows to close")
                }
                result
            }
            !command.windowId.isNullOrBlank() -> {
                val windowId = command.windowId!!.trim()
                val closedWindow = windowManager.closeWindow(windowId, now)
                    ?: return fail("Window not found: $windowId")
                listOf(closedWindow)
            }
            !command.titleMatch.isNullOrBlank() -> {
                val matches = windowManager.closeByTitleMatch(command.titleMatch!!, now)
                if (matches.isEmpty()) return fail("No window matches title '${command.titleMatch}'")
                matches
            }
            else -> return fail("close_app requires windowId, titleMatch, or closeAll=true")
        }
        closed.forEach { window ->
            platform.closeWindow(window.id, window.target, window.kind)
            if (window.kind == WindowKind.BLOOD_XR_WORLD) {
                platform.closeBloodXrWorld(window.worldId ?: window.target, window.id)
            }
            if (window.kind == WindowKind.DP_IN_STREAM) {
                dpIn.bindWindow(null)
            }
        }
        val draft = _state.value.copy(activeWorldId = windowManager.state.value.activeWorldId)
        val titles = closed.joinToString(", ") { "'${it.title}'" }
        return succeed(draft, "Closed ${closed.size} window(s): $titles")
    }

    // ── 3. focus_window ──────────────────────────────────────────────────────

    private fun handleFocusWindow(command: FocusWindowCommand): AuraCommandResult {
        if (command.windowId.isNullOrBlank() && command.titleMatch.isNullOrBlank()) {
            return fail("focus_window requires windowId or titleMatch")
        }
        val target = findWindow(command.windowId, command.titleMatch)
            ?: return fail("Window not found: ${command.windowId ?: command.titleMatch}")
        val focused = windowManager.focusWindow(target.id, clock())
            ?: return fail("Window not found: ${target.id}")
        if (focused.kind == WindowKind.BLOOD_XR_WORLD && focused.worldId != null) {
            windowManager.setActiveWorldId(focused.worldId)
        }
        val draft = _state.value.copy(activeWorldId = windowManager.state.value.activeWorldId)
        return succeed(draft, "Focused '${focused.title}' in the 70° center sweet spot (${focused.id})")
    }

    // ── 4. arrange_workspace ────────────────────────────────────────────────

    private fun handleArrangeWorkspace(command: ArrangeWorkspaceCommand): AuraCommandResult {
        val outcome = windowManager.arrangeWorkspace(
            layout = command.layout,
            radiusMeters = command.radiusMeters,
            curvatureDeg = command.curvatureDeg,
            nowMillis = clock(),
        )
        val draft = _state.value
        val skipped = if (outcome.skippedPinnedIds.isEmpty()) "" else
            ", kept ${outcome.skippedPinnedIds.size} pinned world panel(s)"
        return succeed(
            draft,
            "Arranged ${outcome.arrangedCount} window(s) · ${outcome.layout.label} · " +
                "radius ${formatMeters(outcome.radiusMeters)} m · curve ${outcome.curvatureDeg.roundToInt()}°$skipped",
        )
    }

    // ── 5. move_resize_window ───────────────────────────────────────────────

    private fun handleMoveResizeWindow(command: MoveResizeWindowCommand): AuraCommandResult {
        if (command.x == null && command.y == null && command.z == null &&
            command.scale == null && command.curveDeg == null
        ) {
            return fail("move_resize_window requires at least one of x, y, z, scale, curveDeg")
        }
        val id = command.windowId.trim()
        val existing = _state.value.windows.firstOrNull { it.id == id }
            ?: return fail("Window not found: $id")
        val updated = windowManager.moveResizeWindow(
            windowId = id,
            x = command.x,
            y = command.y,
            z = command.z,
            scale = command.scale,
            curveDeg = command.curveDeg,
            nowMillis = clock(),
        ) ?: return fail("Window not found: $id")
        val parts = buildList {
            if (command.x != null || command.y != null || command.z != null) {
                add("position (${formatMeters(updated.pose.x)}, ${formatMeters(updated.pose.y)}, ${formatMeters(updated.pose.z)}) m")
            }
            if (command.scale != null) add("scale ${formatMeters(updated.pose.scale)}x")
            if (command.curveDeg != null) add("curve ${updated.pose.curveDeg.roundToInt()}°")
        }
        return succeed(_state.value, "Moved/resized '${existing.title}': ${parts.joinToString(", ")}")
    }

    // ── 6. pin_window ────────────────────────────────────────────────────────

    private fun handlePinWindow(command: PinWindowCommand): AuraCommandResult {
        val id = command.windowId.trim()
        val existing = _state.value.windows.firstOrNull { it.id == id }
            ?: return fail("Window not found: $id")
        val pinned = windowManager.pinWindow(id, command.anchorMode, clock())
            ?: return fail("Window not found: $id")
        return succeed(
            _state.value,
            "Pinned '${existing.title}' to ${command.anchorMode.wire} (${command.anchorMode.label}) anchor",
        )
    }

    // ── 7. switch_mode ───────────────────────────────────────────────────────

    private fun handleSwitchMode(command: SwitchModeCommand): AuraCommandResult {
        val mode = command.mode
        val now = clock()
        val current = _state.value
        val draft = current.copy(
            mode = mode,
            gaming = current.gaming.copy(lowLatencyMode = mode == AuraMode.HYPER_GAMING),
        )
        val dimLevel = dimmer.applyModePreset(mode)
        val eq = audioRouter.applyModePreset(mode)
        windowManager.arrangeWorkspace(
            layout = mode.defaultLayout,
            radiusMeters = mode.defaultLayout.defaultRadiusMeters,
            curvatureDeg = mode.curvatureDeg,
            nowMillis = now,
        )
        val withRefresh = draft.copy(
            hardware = draft.hardware.copy(
                refreshRateHz = mode.targetRefreshHz,
                dimmingLevel = dimLevel,
                autoDimming = false,
            ),
        )
        platform.applyRefreshRate(mode.targetRefreshHz)
        platform.applyDimming(dimLevel, false)
        platform.onModeChanged(mode)
        return succeed(
            withRefresh,
            "Switched to ${mode.label}: dimming $dimLevel, ${mode.targetRefreshHz}Hz, " +
                "${mode.defaultLayout.label} (${mode.curvatureDeg.roundToInt()}° curve), " +
                "EQ ${eq.label}, ${withRefresh.windows.size} window(s)",
        )
    }

    // ── 8. set_electrochromic_dimming ───────────────────────────────────────

    private fun handleSetDimming(command: SetElectrochromicDimmingCommand): AuraCommandResult {
        val level = command.level
        val auto = command.auto
        if (level == null && auto == null) {
            return fail("set_electrochromic_dimming requires level (0–5) or auto")
        }
        if (level != null && level !in 0..5) {
            return fail("Dimming level must be between 0 and 5 (got $level)")
        }
        val applied: Int
        val autoNow: Boolean
        when {
            level != null && auto != true -> {
                applied = dimmer.setLevel(level)
                autoNow = false
            }
            auto == true -> {
                applied = dimmer.setAuto(true, _state.value.hardware.ambientLux)
                autoNow = true
            }
            auto == false -> {
                dimmer.setAuto(false)
                applied = dimmer.level
                autoNow = false
            }
            else -> return fail("Invalid dimming request")
        }
        val dimState = dimmer.state.value
        platform.applyDimming(applied, autoNow)
        val draft = _state.value.copy(
            hardware = _state.value.hardware.copy(
                dimmingLevel = dimState.level,
                autoDimming = dimState.auto,
            ),
        )
        val modeNote = if (autoNow) " (auto ambient adaptation)" else ""
        return succeed(draft, "Electrochromic dimming level ${dimState.level}/5 — ${dimState.label}$modeNote")
    }

    // ── 9. set_refresh_rate ─────────────────────────────────────────────────

    private fun handleSetRefreshRate(command: SetRefreshRateCommand): AuraCommandResult {
        if (command.hz !in listOf(72, 90, 120)) {
            return fail("Unsupported refresh rate ${command.hz}Hz (expected 72, 90, or 120)")
        }
        platform.applyRefreshRate(command.hz)
        val draft = _state.value.copy(
            hardware = _state.value.hardware.copy(refreshRateHz = command.hz),
        )
        val label = when (command.hz) {
            72 -> "battery saver"
            90 -> "balanced"
            else -> "low-latency gaming"
        }
        return succeed(draft, "Refresh rate locked to ${command.hz}Hz ($label)")
    }

    // ── 10. set_display_brightness ──────────────────────────────────────────

    private fun handleSetBrightness(command: SetDisplayBrightnessCommand): AuraCommandResult {
        val percent = command.percent.coerceIn(5, 100)
        platform.applyBrightness(percent)
        val draft = _state.value.copy(
            hardware = _state.value.hardware.copy(brightnessPercent = percent),
        )
        val nits = (percent / 100f * 1050f).roundToInt()
        return succeed(draft, "Display brightness set to $percent% (~$nits nits of 1050)")
    }

    // ── 11. media_control ───────────────────────────────────────────────────

    private fun handleMediaControl(command: MediaControlCommand): AuraCommandResult {
        val media = _state.value.media
        val seconds = command.seconds?.takeIf { it.isFinite() && it > 0f } ?: 10f
        val updated = when (command.action) {
            MediaAction.PLAY -> media.copy(isPlaying = true)
            MediaAction.PAUSE -> media.copy(isPlaying = false)
            MediaAction.TOGGLE -> media.copy(isPlaying = !media.isPlaying)
            MediaAction.NEXT -> media.copy(queueIndex = media.queueIndex + 1, positionSec = 0.0)
            MediaAction.PREVIOUS -> media.copy(queueIndex = (media.queueIndex - 1).coerceAtLeast(0), positionSec = 0.0)
            MediaAction.SEEK_FORWARD -> media.copy(positionSec = media.positionSec + seconds)
            MediaAction.SEEK_BACK -> media.copy(positionSec = (media.positionSec - seconds).coerceAtLeast(0.0))
            MediaAction.TOGGLE_SUBTITLES -> media.copy(subtitlesEnabled = !media.subtitlesEnabled)
            MediaAction.TOGGLE_AMBIENT_GLOW -> media.copy(ambientGlowEnabled = !media.ambientGlowEnabled)
        }.copy(lastAction = command.action.wire)
        val draft = _state.value.copy(media = updated)
        val summary = when (command.action) {
            MediaAction.PLAY -> "Playing media at ${formatClock(updated.positionSec)}"
            MediaAction.PAUSE -> "Paused media at ${formatClock(updated.positionSec)}"
            MediaAction.TOGGLE -> if (updated.isPlaying) "Media playing" else "Media paused"
            MediaAction.NEXT -> "Skipped to next item (#${updated.queueIndex + 1})"
            MediaAction.PREVIOUS -> "Previous item (#${updated.queueIndex + 1})"
            MediaAction.SEEK_FORWARD -> "Seeked forward ${seconds.roundToInt()}s to ${formatClock(updated.positionSec)}"
            MediaAction.SEEK_BACK -> "Seeked back ${seconds.roundToInt()}s to ${formatClock(updated.positionSec)}"
            MediaAction.TOGGLE_SUBTITLES -> "Spatial subtitles ${if (updated.subtitlesEnabled) "on" else "off"}"
            MediaAction.TOGGLE_AMBIENT_GLOW -> "Cinema ambient glow ${if (updated.ambientGlowEnabled) "on" else "off"}"
        }
        return succeed(draft, summary)
    }

    // ── 12. audio_control ───────────────────────────────────────────────────

    private fun handleAudioControl(command: AudioControlCommand): AuraCommandResult {
        if (command.volumePercent == null && command.mute == null &&
            command.eqPreset == null && command.spatialAnchorAudio == null
        ) {
            return fail("audio_control requires at least one of volumePercent, mute, eqPreset, spatialAnchorAudio")
        }
        val parts = mutableListOf<String>()
        command.volumePercent?.let {
            val vol = audioRouter.setVolumePercent(it)
            parts += "volume $vol%"
        }
        command.mute?.let {
            audioRouter.setMuted(it)
            parts += if (it) "muted" else "unmuted"
        }
        command.eqPreset?.let {
            audioRouter.setEqPreset(it)
            parts += "EQ ${it.label}"
        }
        command.spatialAnchorAudio?.let {
            audioRouter.setSpatialAnchorAudio(it)
            parts += "spatial anchoring ${if (it) "on" else "off"}"
        }
        return succeed(_state.value, "Bose spatial audio: ${parts.joinToString(", ")}")
    }

    // ── 13. launch_blood_xr_world ───────────────────────────────────────────

    private fun handleLaunchBloodXrWorld(command: LaunchBloodXrWorldCommand): AuraCommandResult {
        val worldId = normalizeWorldId(command.worldId)
        if (worldId.isEmpty()) return fail("launch_blood_xr_world requires a worldId")
        return launchBloodXr(worldId, command.immersive, clock(), WindowSlot.AUTO)
    }

    private fun launchBloodXr(
        worldId: String,
        immersive: Boolean,
        now: Long,
        slot: WindowSlot,
    ): AuraCommandResult {
        val existing = _state.value.windows.firstOrNull {
            it.kind == WindowKind.BLOOD_XR_WORLD && it.worldId.equals(worldId, ignoreCase = true)
        }
        if (existing != null) {
            val focused = windowManager.focusWindow(existing.id, now) ?: existing
            windowManager.setImmersive(existing.id, immersive)
            windowManager.setActiveWorldId(worldId)
            platform.launchBloodXrWorld(worldId, immersive, focused.id)
            val draft = _state.value.copy(activeWorldId = worldId)
            val mode = if (immersive) "full immersion" else "spatial container"
            return succeed(draft, "Focused Blood XR world '${focused.title}' ($mode) as ${focused.id}")
        }
        val title = BloodXrCatalog.titleFor(worldId)
        val window = windowManager.openWindow(
            OpenWindowRequest(
                title = title,
                kind = WindowKind.BLOOD_XR_WORLD,
                target = worldId,
                slot = slot,
                worldId = worldId,
                immersive = immersive,
            ),
            nowMillis = now,
        )
        platform.launchBloodXrWorld(worldId, immersive, window.id)
        val draft = _state.value.copy(activeWorldId = worldId)
        val mode = if (immersive) "Full Space immersion" else "bounded spatial container"
        return succeed(draft, "Launched Blood XR world '$title' ($mode) as ${window.id}")
    }

    // ── 14. mutate_xr_scene ─────────────────────────────────────────────────

    private fun handleMutateXrScene(command: MutateXrSceneCommand): AuraCommandResult {
        if (command.accentColorHex == null && command.gridIntensity == null &&
            command.ambientParticles == null && command.backdrop == null
        ) {
            return fail("mutate_xr_scene requires at least one scene field")
        }
        val scene = _state.value.xrScene
        val parts = mutableListOf<String>()
        var accent = scene.accentColorHex
        val rawAccent = command.accentColorHex
        if (rawAccent != null) {
            if (!AuraThemePreset.isValidHex(rawAccent)) {
                return fail("Invalid accentColorHex '$rawAccent' (expected #RRGGBB)")
            }
            accent = "#" + rawAccent.trim().removePrefix("#").uppercase()
            parts += "accent $accent"
        }
        val grid = command.gridIntensity?.let { intensity ->
            val clamped = intensity.coerceIn(0f, 1f)
            parts += "grid ${(clamped * 100).roundToInt()}%"
            clamped
        } ?: scene.gridIntensity
        val particles = command.ambientParticles ?: scene.ambientParticles
        command.ambientParticles?.let { parts += "particles ${if (it) "on" else "off"}" }
        val backdrop = command.backdrop ?: scene.backdrop
        command.backdrop?.let { parts += "backdrop ${it.label}" }
        val updatedScene = scene.copy(
            accentColorHex = accent,
            gridIntensity = grid,
            ambientParticles = particles,
            backdrop = backdrop,
        )
        platform.mutateXrScene(updatedScene)
        val draft = _state.value.copy(xrScene = updatedScene)
        return succeed(draft, "Blood XR scene updated: ${parts.joinToString(", ")}")
    }

    // ── 15. gaming_profile ──────────────────────────────────────────────────

    private fun handleGamingProfile(command: GamingProfileCommand): AuraCommandResult {
        if (command.dpInEnabled == null && command.lowLatencyMode == null &&
            command.fpsOverlay == null && command.crosshairHud == null
        ) {
            return fail("gaming_profile requires at least one field")
        }
        val now = clock()
        val current = _state.value
        val parts = mutableListOf<String>()
        val gaming = current.gaming.copy(
            dpInEnabled = command.dpInEnabled ?: current.gaming.dpInEnabled,
            lowLatencyMode = command.lowLatencyMode ?: current.gaming.lowLatencyMode,
            fpsOverlay = command.fpsOverlay ?: current.gaming.fpsOverlay,
            crosshairHud = command.crosshairHud ?: current.gaming.crosshairHud,
        )
        command.lowLatencyMode?.let {
            dpIn.setLowLatency(it)
            parts += "X1S low-latency ${if (it) "on" else "off"}"
        }
        command.fpsOverlay?.let { parts += "FPS overlay ${if (it) "on" else "off"}" }
        command.crosshairHud?.let { parts += "crosshair HUD ${if (it) "on" else "off"}" }

        if (command.dpInEnabled == true) {
            val result = openOrFocusDpIn(now, current.copy(gaming = gaming))
            parts += "USB-C DP-In ${if (dpIn.isConnected) "stream live" else "window open (awaiting signal)"}"
            return result.copy(summary = "Gaming profile: ${parts.joinToString(", ")}")
        }
        if (command.dpInEnabled == false) {
            val dpWindows = windowManager.windows.filter { it.kind == WindowKind.DP_IN_STREAM }
            dpWindows.forEach { window ->
                windowManager.closeWindow(window.id, now)?.let { closed ->
                    platform.closeWindow(closed.id, closed.target, closed.kind)
                }
            }
            dpIn.bindWindow(null)
            parts += "USB-C DP-In ${if (dpWindows.isEmpty()) "off" else "window closed"}"
        }
        val draft = _state.value.copy(gaming = gaming)
        val summary = "Gaming profile: ${parts.joinToString(", ")}"
        return succeed(draft, summary)
    }

    // ── 16. set_voice_persona ───────────────────────────────────────────────

    private suspend fun handleSetVoicePersona(command: SetVoicePersonaCommand): AuraCommandResult {
        if (command.voiceId == null && command.language == null &&
            command.speechRate == null && command.spatialCaptions == null
        ) {
            return fail("set_voice_persona requires at least one field")
        }
        // The engine knows best which voice is active: cloning switches it without a command.
        val current = _state.value.voice.let { saved ->
            val live = voiceBridge?.telemetry?.value ?: return@let saved
            saved.copy(voiceId = live.activeVoiceId, language = live.language)
        }
        val voiceId = command.voiceId?.trim()?.takeIf { it.isNotEmpty() } ?: current.voiceId
        val language = command.language?.let { raw ->
            AuraLanguages.normalize(raw) ?: return fail(
                "Unsupported language '$raw' (supported: ${AuraLanguages.SUPPORTED.joinToString(", ")})",
            )
        } ?: current.language
        val rate = (command.speechRate ?: current.speechRate).coerceIn(0.75f, 1.5f)
        val settings = current.copy(
            voiceId = voiceId,
            language = language,
            speechRate = rate,
            spatialCaptions = command.spatialCaptions ?: current.spatialCaptions,
        )
        val bridge = voiceBridge
        val note = if (bridge != null) {
            runCatching { bridge.setVoicePersona(voiceId, language, rate) }
                .fold(onSuccess = { "" }, onFailure = { " (voice module: ${it.message ?: "unavailable"})" })
        } else ""
        if (bridge == null) {
            runCatching { AuraModuleSlots.voicePersonaNotifier?.invoke(settings) }
        }
        val draft = _state.value.copy(voice = settings)
        return succeed(
            draft,
            "Voice persona '${settings.voiceId}' · ${settings.language} · ${formatMeters(settings.speechRate)}x · " +
                "spatial captions ${if (settings.spatialCaptions) "on" else "off"}$note",
        )
    }

    // ── 17. start_voice_clone ───────────────────────────────────────────────

    private fun handleStartVoiceClone(command: StartVoiceCloneCommand): AuraCommandResult {
        val voiceName = command.voiceName.trim()
        if (voiceName.isEmpty()) return fail("start_voice_clone requires a voiceName")
        val language = AuraLanguages.normalize(command.language ?: "en")
            ?: return fail("Unsupported language '${command.language}'")
        val now = clock()
        val session = VoiceCloneSession(
            voiceName = voiceName,
            language = language,
            durationSeconds = 6,
            startedAtMillis = now,
        )
        val cloning = voiceBridge as? AuraVoiceCloning
        if (cloning?.supportsVoiceCloning == false) return fail("Voice cloning requires the native NeuTTS library, model and voice encoder.")
        val note = if (cloning != null) {
            runCatching { cloning.startVoiceClone(voiceName, language) }
                .fold(onSuccess = { "" }, onFailure = { " (clone recorder: ${it.message ?: "unavailable"})" })
        } else ""
        val draft = _state.value.copy(voiceClone = session)
        return succeed(
            draft,
            "Recording 6-second voice sample for '$voiceName' ($language) from Aura's 4-mic array — speak naturally$note",
        )
    }

    // ── 18. save_workspace_snapshot ─────────────────────────────────────────

    private suspend fun handleSaveSnapshot(command: SaveWorkspaceSnapshotCommand): AuraCommandResult {
        val name = command.snapshotName.trim()
        if (name.isEmpty()) return fail("save_workspace_snapshot requires a name")
        val now = clock()
        val current = _state.value
        val result = try {
            withContext(Dispatchers.IO) { snapshotStore.saveAndList(name, current, now) }
        } catch (_: IOException) {
            return fail("Couldn’t save “$name”. Check storage and try again. Your previous spaces are unchanged.")
        }
        val saved = result?.snapshot ?: return fail("Unable to save snapshot '$name'")
        val draft = _state.value.copy(snapshotNames = result.names)
        return succeed(
            draft,
            "Saved workspace '${saved.name}' (${saved.state.windows.size} window(s), ${saved.state.mode.label}, " +
                "${saved.state.layout.label})",
        )
    }

    // ── 19. load_workspace_snapshot ────────────────────────────────────────

    private suspend fun handleLoadSnapshot(command: LoadWorkspaceSnapshotCommand): AuraCommandResult {
        val name = command.snapshotName.trim()
        if (name.isEmpty()) return fail("load_workspace_snapshot requires a name")
        val result = try {
            withContext(Dispatchers.IO) { snapshotStore.loadAndList(name) }
        } catch (_: IOException) {
            return fail("Couldn’t read saved spaces. Your current space is unchanged.")
        }
        val snapshot = result.snapshot
            ?: return fail(
                "Snapshot '$name' not found. Available: " +
                    result.names.ifEmpty { listOf("none") }.joinToString(", "),
            )
        val now = clock()
        val saved = snapshot.state
        windowManager.restore(
            WindowManagerState(
                windows = saved.windows,
                focusedWindowId = saved.focusedWindowId,
                layout = saved.layout,
                layoutRadiusMeters = saved.layoutRadiusMeters,
                layoutCurvatureDeg = saved.layoutCurvatureDeg,
                activeWorldId = saved.activeWorldId,
            ),
            nowMillis = now,
        )
        dimmer.restore(saved.hardware.dimmingLevel, saved.hardware.autoDimming, saved.hardware.ambientLux)
        audioRouter.restore(
            saved.audio.volumePercent,
            saved.audio.muted,
            saved.audio.eqPreset,
            saved.audio.spatialAnchorAudio,
        )
        handGestures.setPalmMenuHands(saved.input.palmMenuHand)
        puckController.setMode(saved.input.puckTouchpadMode)

        val restoredWindows = windowManager.state.value.windows
        val restoredHardware = saved.hardware.copy(
            dimmingLevel = dimmer.level,
            autoDimming = dimmer.auto,
            ambientLux = dimmer.state.value.ambientLux,
            dpInConnected = dpIn.isConnected,
            dpInSourceName = dpIn.state.value.source?.name,
            dpInLatencyMs = dpIn.state.value.profile?.latencyMs ?: saved.hardware.dpInLatencyMs,
        )
        val restoredAudio = AuraAudioState(
            volumePercent = audioRouter.volumePercent,
            muted = audioRouter.state.value.muted,
            eqPreset = audioRouter.eqPreset,
            spatialAnchorAudio = audioRouter.state.value.spatialAnchorAudio,
        )
        val next = saved.copy(
            windows = restoredWindows,
            focusedWindowId = windowManager.state.value.focusedWindowId,
            layout = windowManager.state.value.layout,
            layoutRadiusMeters = windowManager.state.value.layoutRadiusMeters,
            layoutCurvatureDeg = windowManager.state.value.layoutCurvatureDeg,
            activeWorldId = windowManager.state.value.activeWorldId,
            hardware = restoredHardware,
            audio = restoredAudio,
            snapshotNames = result.names,
            lastLoadedSnapshot = snapshot.name,
            revision = _state.value.revision,
        ).normalizeFocus()
        platform.onStateReplaced(next)
        platform.applyRefreshRate(next.hardware.refreshRateHz)
        platform.applyBrightness(next.hardware.brightnessPercent)
        platform.applyDimming(next.hardware.dimmingLevel, next.hardware.autoDimming)
        return succeed(
            next,
            "Loaded workspace '${snapshot.name}': ${next.windows.size} window(s), ${next.mode.label}, " +
                "layout ${next.layout.label}",
        )
    }

    // ── 20. recenter_space ──────────────────────────────────────────────────

    private fun handleRecenter(command: RecenterSpaceCommand): AuraCommandResult {
        val now = clock()
        val moved = windowManager.recenter(includePinned = command.includePinned, nowMillis = now)
        val draft = _state.value.copy(lastRecenterAtMillis = now)
        platform.recenterSpace(command.includePinned)
        val pinnedNote = if (command.includePinned) "including pinned panels" else "pinned world panels kept in place"
        return succeed(draft, "Recentered $moved panel(s) to your current head orientation ($pinnedNote)")
    }

    // ── 21. toggle_hand_rays ────────────────────────────────────────────────

    private fun handleToggleHandRays(command: ToggleHandRaysCommand): AuraCommandResult {
        if (command.raysVisible == null && command.palmMenuHand == null &&
            command.puckTouchpadMode == null
        ) {
            return fail("toggle_hand_rays requires at least one input field")
        }
        val current = _state.value.input
        val updated = current.copy(
            raysVisible = command.raysVisible ?: current.raysVisible,
            palmMenuHand = command.palmMenuHand ?: current.palmMenuHand,
            puckTouchpadMode = command.puckTouchpadMode ?: current.puckTouchpadMode,
        )
        handGestures.setPalmMenuHands(updated.palmMenuHand)
        if (updated.puckTouchpadMode != _state.value.input.puckTouchpadMode) {
            puckController.setMode(updated.puckTouchpadMode)
        }
        val draft = _state.value.copy(input = updated)
        val parts = buildList {
            command.raysVisible?.let { add("hand rays ${if (it) "visible" else "hidden"}") }
            command.palmMenuHand?.let { add("palm radial menu ${it.wire} hand") }
            command.puckTouchpadMode?.let { add("puck touchpad ${it.label}") }
        }
        return succeed(draft, "Hand input: ${parts.joinToString(", ")}")
    }

    // ── 22. customize_theme ─────────────────────────────────────────────────

    private fun handleCustomizeTheme(command: CustomizeThemeCommand): AuraCommandResult {
        if (command.preset == null && command.borderGlow == null && command.panelOpacity == null) {
            return fail("customize_theme requires preset, borderGlow, or panelOpacity")
        }
        val current = _state.value.theme
        val presetId = command.preset ?: current.id
        val presetDefaults = AuraThemePreset.forPreset(presetId)
        val glow = (command.borderGlow ?: if (command.preset != null) presetDefaults.borderGlow else current.borderGlow)
            .coerceIn(0f, 1f)
        val opacity = (command.panelOpacity ?: if (command.preset != null) presetDefaults.panelOpacity else current.panelOpacity)
            .coerceIn(0.4f, 1f)
        val theme = current.copy(id = presetId, borderGlow = glow, panelOpacity = opacity)
        val draft = _state.value.copy(theme = theme)
        return succeed(
            draft,
            "Theme '${theme.label}': border glow ${(glow * 100).roundToInt()}%, panel opacity ${(opacity * 100).roundToInt()}%",
        )
    }

    // ── 23. list_open_windows ───────────────────────────────────────────────

    private fun handleListOpenWindows(): AuraCommandResult {
        val current = _state.value
        val focused = current.focusedWindow
        val hibernated = current.windows.count { it.lod == WindowLod.HIBERNATED }
        val resident = current.windows.size - hibernated
        val summary = buildString {
            append("${current.windows.size} open window(s) ($resident live, $hibernated hibernated)")
            append(" · ${current.mode.label}")
            append(" · ${current.layout.label} @ ${formatMeters(current.layoutRadiusMeters)}m")
            append(" · focused: ${focused?.title ?: "none"}")
            append(" · dimming ${current.hardware.dimmingLevel}/5")
            append(" · ${current.hardware.refreshRateHz}Hz")
            if (current.windows.isNotEmpty()) {
                append(" · [")
                append(current.windows.joinToString("; ") { w ->
                    "${w.id}:${w.title}[${w.kind.wire},${w.lod.name.lowercase()}]"
                })
                append("]")
            }
        }
        // A successful query still advances the protocol revision, without changing the room.
        _state.value = current.copy(revision = current.revision + 1)
        return AuraCommandResult(true, summary)
    }

    // ── 24. capture_spatial_moment ──────────────────────────────────────────

    private fun handleCaptureSpatialMoment(command: CaptureSpatialMomentCommand): AuraCommandResult {
        val now = clock()
        val included = _state.value.windows.filter { it.lod != WindowLod.HIBERNATED }.map { it.id }
        val capture = SpatialCapture(
            id = "cap-$now",
            kind = command.kind,
            timestampMillis = now,
            cameraPrivacyLed = true,
            includedWindowIds = included,
            path = null,
        )
        platform.captureSpatialMoment(command.kind, capture)
        val draft = _state.value.copy(lastCapture = capture)
        val label = if (command.kind == CaptureKind.CLIP_15S) "15s spatial clip" else "spatial photo"
        return succeed(draft, "Captured $label with Aura's RGB camera (privacy LED on) · ${included.size} live panels")
    }

    // ── Hand-gesture / UI convenience operations (outside the 24-command wire protocol) ──

    override suspend fun deleteSnapshot(name: String): AuraCommandResult = mutex.withLock {
        val before = _state.value
        val result = try {
            withContext(Dispatchers.IO) { snapshotStore.deleteAndList(name) }
        } catch (_: IOException) {
            return@withLock fail("Couldn’t delete that space. Your saved layouts are unchanged.")
        }
        val removed = result.snapshot ?: return@withLock fail("That space is no longer saved.")
        _state.value = before.copy(
            snapshotNames = result.names,
            lastLoadedSnapshot = before.lastLoadedSnapshot?.takeUnless { it.equals(removed.name, ignoreCase = true) },
            revision = before.revision + 1,
        )
        AuraCommandResult(true, "Deleted “${removed.name}”")
    }

    /** Parks (minimizes) a window into the orbital dock — e.g. from a left wrist flick. */
    override suspend fun minimizeWindow(windowId: String): AuraCommandResult = setParked(windowId, true)

    /** Restores a parked window and focuses it. */
    suspend fun restoreWindow(windowId: String): AuraCommandResult = setParked(windowId, false)

    private suspend fun setParked(windowId: String, parked: Boolean): AuraCommandResult = mutex.withLock {
        val window = windowManager.setMinimized(windowId, parked, clock())
        val result = when {
            window == null -> fail("Window not found: $windowId")
            parked -> succeed(_state.value, "Parked '${window.title}' into the orbital dock")
            else -> succeed(_state.value, "Restored '${window.title}' from the orbital dock")
        }
        result.copy(stateJson = AuraJson.encodeState(_state.value))
    }

    // ── External hardware hooks ─────────────────────────────────────────────

    /**
     * Called by the app's USB-C / DisplayManager receiver when a DP Alt Mode
     * source is plugged in. Updates hardware telemetry and opens the
     * passthrough window when DP-In or Hyper Gaming mode is active.
     */
    suspend fun onDisplayPortSourceConnected(source: DpInSource): Unit = mutex.withLock {
        dpIn.onSourceConnected(source)
        val current = _state.value
        val hardware = current.hardware.copy(
            dpInConnected = true,
            dpInSourceName = source.name,
            dpInLatencyMs = dpIn.state.value.profile?.latencyMs ?: current.hardware.dpInLatencyMs,
        )
        val draft = current.copy(hardware = hardware)
        if (current.gaming.dpInEnabled || current.mode == AuraMode.HYPER_GAMING) {
            openOrFocusDpIn(clock(), draft)
        } else {
            _state.value = draft.syncAll()
        }
    }

    suspend fun onDisplayPortSourceDisconnected() = mutex.withLock {
        dpIn.onSourceDisconnected()
        val current = _state.value
        _state.value = current.copy(
            hardware = current.hardware.copy(dpInConnected = false, dpInSourceName = null),
        ).syncAll()
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun openOrFocusDpIn(now: Long, current: AuraWorkspaceState = _state.value): AuraCommandResult {
        val draft = if (current.gaming.dpInEnabled) current else current.copy(gaming = current.gaming.copy(dpInEnabled = true))
        val existing = current.windows.firstOrNull { it.kind == WindowKind.DP_IN_STREAM }
        if (existing != null) {
            val focused = windowManager.focusWindow(existing.id, now) ?: existing
            dpIn.bindWindow(focused.id)
            return succeed(draft, "Focused USB-C DP-In panel '${focused.title}' (${focused.id})")
        }
        val spec = dpIn.createPassthroughWindowSpec(widthMeters = 1.6f, curveDeg = 30f)
        val title = spec?.title ?: "USB-C DP-In"
        val window = windowManager.openWindow(
            OpenWindowRequest(
                title = title,
                kind = WindowKind.DP_IN_STREAM,
                target = "dp_in",
                slot = WindowSlot.AUTO,
                widthMeters = spec?.widthMeters ?: 1.6f,
                aspectRatio = spec?.aspectRatio ?: (16f / 9f),
                curveDeg = spec?.curveDeg ?: 30f,
            ),
            nowMillis = now,
        )
        dpIn.bindWindow(window.id)
        val summary = if (spec != null) {
            "Opened USB-C DP-In passthrough: ${spec.widthPx}×${spec.heightPx} @ ${spec.refreshHz}Hz " +
                "(${spec.latencyBudgetMs.roundToInt()}ms budget) as ${window.id}"
        } else {
            "Opened USB-C DP-In passthrough panel (${window.id}); plug in a USB-C DP Alt Mode source"
        }
        return succeed(draft, summary)
    }

    private fun fail(summary: String): AuraCommandResult = AuraCommandResult(false, summary)

    private fun succeed(next: AuraWorkspaceState, summary: String): AuraCommandResult {
        val before = _state.value
        // One publication per command keeps the revision and its data inseparable for observers.
        val normalized = next.syncAll(revision = before.revision + 1)
        syncWindowChanges(before, normalized)
        _state.value = normalized
        return AuraCommandResult(true, summary)
    }

    private fun AuraWorkspaceState.syncAll(revision: Long = this.revision): AuraWorkspaceState {
        val wm = windowManager.state.value
        val dim = dimmer.state.value
        val audioState = audioRouter.state.value
        val dp = dpIn.state.value
        return copy(
            revision = revision,
            windows = wm.windows,
            focusedWindowId = wm.focusedWindowId,
            layout = wm.layout,
            layoutRadiusMeters = wm.layoutRadiusMeters,
            layoutCurvatureDeg = wm.layoutCurvatureDeg,
            activeWorldId = wm.activeWorldId,
            hardware = hardware.copy(
                dimmingLevel = dim.level,
                autoDimming = dim.auto,
                ambientLux = dim.ambientLux ?: hardware.ambientLux,
                dpInConnected = dp.connected,
                dpInSourceName = dp.source?.name,
                dpInLatencyMs = dp.profile?.latencyMs ?: hardware.dpInLatencyMs,
            ),
            audio = AuraAudioState(
                volumePercent = audioState.volumePercent,
                muted = audioState.muted,
                eqPreset = audioState.eqPreset,
                spatialAnchorAudio = audioState.spatialAnchorAudio,
            ),
        ).normalizeFocus()
    }

    private fun syncWindowChanges(before: AuraWorkspaceState, after: AuraWorkspaceState) {
        if (before.windows === after.windows) return

        // Removing matched ids leaves just the closed windows. Reuse this one
        // index for native updates and spatial sound instead of scanning per window.
        val remaining = before.windows.associateByTo(HashMap()) { it.id }
        val moved = ArrayList<SpatialWindow>()
        for (window in after.windows) {
            val old = remaining.remove(window.id)
            if (old != window) platform.updateWindow(window)
            if (old?.pose != window.pose) moved.add(window)
        }
        audioRouter.updateWindowAnchors(moved, remaining.keys)
    }

    private fun findWindow(windowId: String?, titleMatch: String?): SpatialWindow? {
        val windows = _state.value.windows
        if (!windowId.isNullOrBlank()) {
            val id = windowId.trim()
            return windows.firstOrNull { it.id.equals(id, ignoreCase = true) }
        }
        if (!titleMatch.isNullOrBlank()) {
            val needle = titleMatch.trim()
            return windows.firstOrNull { it.title.contains(needle, ignoreCase = true) }
                ?: windows.firstOrNull { it.target.contains(needle, ignoreCase = true) }
                ?: windows.firstOrNull { it.id.equals(needle, ignoreCase = true) }
        }
        return null
    }

    private fun inferKind(target: String): WindowKind {
        val lower = target.trim().lowercase()
        return when {
            lower == "dp_in" || lower == "dp-in" || lower == "dpin" ||
                lower.contains("usb-c dp") || lower.contains("usb_c_dp") ||
                lower.contains("dp alt") -> WindowKind.DP_IN_STREAM
            lower.startsWith("bloodxr:") -> WindowKind.BLOOD_XR_WORLD
            lower.startsWith("http://") || lower.startsWith("https://") ||
                lower.startsWith("www.") -> WindowKind.WEB_PANEL
            lower.startsWith("media:") || lower.startsWith("movie:") -> WindowKind.MEDIA_PLAYER
            BloodXrCatalog.isWorld(lower) && !lower.contains('.') -> WindowKind.BLOOD_XR_WORLD
            WebAppCatalog.ENTRIES.any { it.id == lower } -> WindowKind.WEB_PANEL
            lower.contains('.') -> WindowKind.ANDROID_APP
            else -> WindowKind.ANDROID_APP
        }
    }

    private fun normalizeWorldId(raw: String): String =
        BloodXrCatalog.idFor(raw.trim().removePrefix("bloodxr:").trim().trim('/'))

    private fun resolveWebUrl(target: String): String {
        if (target.startsWith("http://", true) || target.startsWith("https://", true)) return target
        if (target.startsWith("www.", true)) return "https://$target"
        val lower = target.lowercase()
        WebAppCatalog.ENTRIES.firstOrNull { it.id == lower || it.label.equals(target, ignoreCase = true) }?.let {
            return it.url
        }
        return "https://$target"
    }

    private fun titleFor(kind: WindowKind, target: String): String = when (kind) {
        WindowKind.ANDROID_APP -> androidAppLabel(target)
        WindowKind.WEB_PANEL -> webTitle(target)
        WindowKind.DP_IN_STREAM -> dpIn.state.value.source?.let { "DP-In · ${it.name}" } ?: "USB-C DP-In"
        WindowKind.BLOOD_XR_WORLD -> BloodXrCatalog.titleFor(normalizeWorldId(target))
        WindowKind.MEDIA_PLAYER -> {
            val raw = target.removePrefix("media:").removePrefix("movie:").trim()
            if (raw.isEmpty() || raw.equals("media", ignoreCase = true)) "Media Player" else raw.replaceFirstChar { it.uppercase() }
        }
    }

    private fun androidAppLabel(target: String): String {
        val known = mapOf(
            "com.android.chrome" to "Chrome",
            "com.google.android.youtube" to "YouTube",
            "com.google.android.apps.youtube.music" to "YouTube Music",
            "com.spotify.music" to "Spotify",
            "com.netflix.mediaclient" to "Netflix",
            "com.google.android.gm" to "Gmail",
            "com.google.android.apps.maps" to "Maps",
            "com.google.android.apps.docs" to "Drive",
            "com.google.android.calendar" to "Calendar",
            "com.google.android.apps.photos" to "Photos",
            "com.google.android.apps.messaging" to "Messages",
            "com.android.settings" to "Settings",
            "com.android.camera" to "Camera",
            "com.android.deskclock" to "Clock",
            "com.android.calculator2" to "Calculator",
            "org.mozilla.firefox" to "Firefox",
            "com.discord" to "Discord",
            "com.slack" to "Slack",
            "com.microsoft.office.officehubrow" to "Office",
            "com.google.android.apps.nexuslauncher" to "Launcher",
        )
        known[target.lowercase()]?.let { return it }
        if (!target.contains('.')) return target.replaceFirstChar { it.uppercase() }
        val segment = target.substringAfterLast('.').let { tail ->
            if (tail.startsWith("app") && tail.length <= 4 && target.count { it == '.' } >= 2) {
                target.split('.').dropLast(1).last()
            } else {
                tail
            }
        }
        val cleaned = segment.removePrefix("mobile").removePrefix("client")
        return cleaned.replaceFirstChar { it.uppercase() }.ifEmpty { target }
    }

    private fun webTitle(target: String): String {
        if (!target.contains("://") && !target.startsWith("www.", true)) {
            WebAppCatalog.ENTRIES.firstOrNull { it.id == target.lowercase() || it.label.equals(target, true) }?.let {
                return it.label
            }
            val byHost = WebAppCatalog.ENTRIES.firstOrNull { entry ->
                entry.url.contains(target.lowercase())
            }
            if (byHost != null) return byHost.label
        }
        val host = target.substringAfter("://").substringBefore('/').removePrefix("www.")
        WebAppCatalog.ENTRIES.firstOrNull { it.url.substringAfter("://").removePrefix("www.").equals(host, ignoreCase = true) }?.let {
            return it.label
        }
        return host.ifEmpty { target }.substringBeforeLast('.').replaceFirstChar { it.uppercase() }
    }

    private fun formatMeters(value: Float): String = String.format(java.util.Locale.US, "%.2f", value)

    private fun formatClock(seconds: Double): String {
        val total = seconds.toInt().coerceAtLeast(0)
        val m = total / 60
        val s = total % 60
        return "%d:%02d".format(m, s)
    }
}
