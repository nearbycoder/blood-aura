package com.bloodaura.workspace.gaming

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.hardware.DisplayPortInManager
import com.bloodaura.core.hardware.DpInSource
import com.bloodaura.core.hardware.DpInStreamProfile
import com.bloodaura.core.hardware.DpInWindowSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.ceil

/**
 * 120 Hz Hyper Gaming & Console Deck engine for XREAL Aura.
 *
 * Owns:
 *  - the 120 Hz Micro-OLED refresh lock,
 *  - USB-C DP Alt Mode auto-profile negotiation for consoles / handhelds / laptops,
 *  - rolling 120-sample FPS + p95/p99 frametime sparkline telemetry,
 *  - Bluetooth 5.3 gamepad vendor profiles, remapping, deadzone and trigger tuning,
 *  - additive crosshair HUD overlay state,
 *  - Discord voice-squad and walkthrough-guide companion HUDs,
 *  - Blood XR native and cloud gaming quick-launch descriptors.
 */
class HyperGamingEngine(
    private val clock: () -> Long = { System.currentTimeMillis() },
    val dpInManager: DisplayPortInManager = DisplayPortInManager(),
    private val onRefreshRateChange: (Int) -> Unit = {},
    private val onDpInProfileChanged: (ConsoleDeviceProfile, DpInStreamProfile?) -> Unit = { _, _ -> },
    private val onQuickLaunch: (QuickLaunchRequest) -> Unit = {},
    initialRefreshRateHz: Int = AuraHardwareProfile.MAX_REFRESH_HZ,
    initialRefreshRateLocked: Boolean = true,
) {
    private val _state = MutableStateFlow(
        HyperGamingState(
            refreshRateHz = when {
                initialRefreshRateLocked -> AuraHardwareProfile.MAX_REFRESH_HZ
                AuraHardwareProfile.isSupportedRefreshRate(initialRefreshRateHz) -> initialRefreshRateHz
                else -> AuraHardwareProfile.MAX_REFRESH_HZ
            },
            refreshRateLocked = initialRefreshRateLocked,
        ),
    )
    val state: StateFlow<HyperGamingState> = _state

    val current: HyperGamingState get() = _state.value

    private fun update(transform: (HyperGamingState) -> HyperGamingState): HyperGamingState {
        val next = transform(_state.value)
        _state.value = next
        return next
    }

    // ── 120 Hz refresh lock ─────────────────────────────────────────────────

    /** Pins the dual Sony Micro-OLED panels to 120 Hz and enables the lock. */
    fun lock120Hz(): HyperGamingState {
        val next = update { it.copy(refreshRateHz = AuraHardwareProfile.MAX_REFRESH_HZ, refreshRateLocked = true) }
        onRefreshRateChange(AuraHardwareProfile.MAX_REFRESH_HZ)
        return next
    }

    /**
     * Enables the 120 Hz lock or releases it. Releasing keeps the current rate
     * so 90/72 Hz can be selected afterwards via [setRefreshRate].
     */
    fun setRefreshRateLock(locked: Boolean): HyperGamingState {
        if (locked) return lock120Hz()
        return update { it.copy(refreshRateLocked = false) }
    }

    /**
     * Selects 72 / 90 / 120 Hz. Returns false for unsupported rates and while
     * the 120 Hz lock rejects a non-120 rate.
     */
    fun setRefreshRate(hz: Int): Boolean {
        if (!AuraHardwareProfile.isSupportedRefreshRate(hz)) return false
        val currentState = _state.value
        if (currentState.refreshRateLocked && hz != AuraHardwareProfile.MAX_REFRESH_HZ) return false
        _state.value = currentState.copy(refreshRateHz = hz)
        onRefreshRateChange(hz)
        return true
    }

    // ── USB-C DP-In auto-profile negotiation ────────────────────────────────

    fun onDpInSourceConnected(
        source: DpInSource,
        requestedRefreshHz: Int = AuraHardwareProfile.MAX_REFRESH_HZ,
        lowLatencyMode: Boolean = _state.value.dpInLowLatency,
        activeWindowId: String? = _state.value.activeWindowId,
    ): HyperGamingState {
        val currentState = _state.value
        val auto = currentState.autoProfileNegotiation
        val console = if (auto) ConsoleDeviceProfile.detect(source) else currentState.consoleProfile
        val profile = negotiateProfile(source, console, requestedRefreshHz, lowLatencyMode)
        return applyConnectedSource(
            source = source,
            console = console,
            profile = profile,
            lowLatencyMode = lowLatencyMode,
            activeWindowId = activeWindowId,
            detectedAtMillis = clock(),
            auto = auto,
        )
    }

    fun onDpInConnected(
        source: DpInSource,
        requestedRefreshHz: Int = AuraHardwareProfile.MAX_REFRESH_HZ,
        lowLatencyMode: Boolean = _state.value.dpInLowLatency,
    ): HyperGamingState = onDpInSourceConnected(source, requestedRefreshHz, lowLatencyMode)

    fun onDpInSourceDisconnected(): HyperGamingState {
        dpInManager.onSourceDisconnected()
        val next = update { state ->
            val keepManual = !state.autoProfileNegotiation
            state.copy(
                dpInConnected = false,
                dpInSource = null,
                dpInProfile = null,
                dpInConnectedAtMillis = null,
                activeWindowId = null,
                consoleProfile = if (keepManual) state.consoleProfile else ConsoleDeviceProfile.NATIVE_BLOOD_XR,
                lastNegotiationSummary = if (keepManual) {
                    "No USB-C DP-In signal · ${previewSummary(state.consoleProfile)}"
                } else {
                    "No USB-C DP-In signal · Blood XR native 1920×1200 @ 120Hz"
                },
            )
        }
        onDpInProfileChanged(next.consoleProfile, null)
        return next
    }

    fun onDpInDisconnected(): HyperGamingState = onDpInSourceDisconnected()

    /**
     * Manually overrides the active console profile. While a DP-In source is
     * connected, the stream is immediately renegotiated for the new profile.
     */
    fun selectConsoleProfile(profile: ConsoleDeviceProfile): HyperGamingState {
        val currentState = _state.value
        val source = currentState.dpInSource
        if (currentState.dpInConnected && source != null) {
            val profileStream = negotiateProfile(
                source = source,
                console = profile,
                requestedRefreshHz = AuraHardwareProfile.MAX_REFRESH_HZ,
                lowLatencyMode = currentState.dpInLowLatency,
            )
            return applyConnectedSource(
                source = source,
                console = profile,
                profile = profileStream,
                lowLatencyMode = currentState.dpInLowLatency,
                activeWindowId = currentState.activeWindowId,
                detectedAtMillis = currentState.dpInConnectedAtMillis ?: clock(),
                auto = false,
            )
        }
        val next = update {
            it.copy(
                consoleProfile = profile,
                autoProfileNegotiation = false,
                lastNegotiationSummary = previewSummary(profile),
            )
        }
        onDpInProfileChanged(profile, null)
        return next
    }

    /**
     * Re-enables automatic USB-C DP-In profile detection and immediately
     * re-detects the currently connected source, if any.
     */
    fun setAutoProfileNegotiation(enabled: Boolean): HyperGamingState {
        val currentState = _state.value
        if (!enabled) return update { it.copy(autoProfileNegotiation = false) }
        val source = currentState.dpInSource
        if (currentState.dpInConnected && source != null) {
            val console = ConsoleDeviceProfile.detect(source)
            val profile = negotiateProfile(
                source = source,
                console = console,
                requestedRefreshHz = AuraHardwareProfile.MAX_REFRESH_HZ,
                lowLatencyMode = currentState.dpInLowLatency,
            )
            return applyConnectedSource(
                source = source,
                console = console,
                profile = profile,
                lowLatencyMode = currentState.dpInLowLatency,
                activeWindowId = currentState.activeWindowId,
                detectedAtMillis = currentState.dpInConnectedAtMillis ?: clock(),
                auto = true,
            )
        }
        return update { it.copy(autoProfileNegotiation = true) }
    }

    fun setDpInLowLatency(enabled: Boolean): HyperGamingState {
        val currentState = _state.value
        val source = currentState.dpInSource
        val profile = currentState.dpInProfile
        if (currentState.dpInConnected && source != null && profile != null) {
            val adjusted = profile.copy(
                latencyMs = if (enabled) {
                    DisplayPortInManager.LOW_LATENCY_BUDGET_MS
                } else {
                    DisplayPortInManager.STANDARD_LATENCY_MS
                },
            )
            return applyConnectedSource(
                source = source,
                console = currentState.consoleProfile,
                profile = adjusted,
                lowLatencyMode = enabled,
                activeWindowId = currentState.activeWindowId,
                detectedAtMillis = currentState.dpInConnectedAtMillis ?: clock(),
                auto = currentState.autoProfileNegotiation,
            )
        }
        return update { it.copy(dpInLowLatency = enabled) }
    }

    fun bindDpInWindow(windowId: String?): HyperGamingState {
        dpInManager.bindWindow(windowId)
        return update { it.copy(activeWindowId = windowId) }
    }

    fun createDpInWindowSpec(
        widthMeters: Float = 1.6f,
        curveDeg: Float = 30f,
        displayNameOverride: String? = null,
    ): DpInWindowSpec? = dpInManager.createPassthroughWindowSpec(widthMeters, curveDeg, displayNameOverride)

    private fun applyConnectedSource(
        source: DpInSource,
        console: ConsoleDeviceProfile,
        profile: DpInStreamProfile,
        lowLatencyMode: Boolean,
        activeWindowId: String?,
        detectedAtMillis: Long,
        auto: Boolean,
    ): HyperGamingState {
        // Keep the shared DP-In manager in sync with the refined console profile.
        dpInManager.restore(
            connected = true,
            source = source,
            profile = profile,
            lowLatencyMode = lowLatencyMode,
            activeWindowId = activeWindowId,
        )
        val next = update {
            it.copy(
                dpInConnected = true,
                dpInSource = source,
                dpInProfile = profile,
                dpInLowLatency = lowLatencyMode,
                dpInConnectedAtMillis = detectedAtMillis,
                activeWindowId = activeWindowId,
                consoleProfile = console,
                autoProfileNegotiation = auto,
                lastNegotiationSummary = negotiationSummary(console, profile),
            )
        }
        onDpInProfileChanged(console, profile)
        return next
    }

    private fun negotiationSummary(console: ConsoleDeviceProfile, profile: DpInStreamProfile): String = buildString {
        append(console.label)
        append(" · ")
        append(profile.width).append("×").append(profile.height).append(" @ ").append(profile.refreshHz).append("Hz")
        if (profile.hdr) append(" · HDR")
        append(" · ").append(profile.latencyMs.toInt()).append("ms budget")
        append(" · X1S 3ms MTP")
    }

    private fun previewSummary(profile: ConsoleDeviceProfile): String = when (profile) {
        ConsoleDeviceProfile.CLOUD_STREAMING -> "Cloud Streaming · 1920×1080 @ 120Hz adaptive stream"
        ConsoleDeviceProfile.NATIVE_BLOOD_XR -> "Blood XR native · 1920×1200 @ 120Hz"
        else -> "${profile.label} · ${profile.targetWidth}×${profile.targetHeight} @ ${profile.targetRefreshHz}Hz"
    }

    // ── Frame pacing telemetry ──────────────────────────────────────────────

    /** Appends one frame sample and recomputes the rolling 120-sample stats. */
    fun recordSample(sample: FramePacingSample): FramePacingStats {
        val sanitized = FramePacingSample(
            fps = sample.fps.coerceAtLeast(0),
            frametimeMs = sample.frametimeMs.clampFinite(0f, 0f, 10_000f),
            x1sMtpMs = sample.x1sMtpMs.clampFinite(0f, 0f, 1_000f),
            droppedFrames = sample.droppedFrames.coerceAtLeast(0),
            thermalHeadroom = sample.thermalHeadroom.clampFinite(0f, 0f, 1f),
        )
        val currentState = _state.value
        val window = (currentState.frameSamples + sanitized).takeLast(WINDOW_SIZE)
        val stats = computeStats(window)
        _state.value = currentState.copy(frameSamples = window, frameStats = stats)
        return stats
    }

    /** Convenience overload for live renderers that only know FPS + frametime. */
    fun recordFrame(
        fps: Int,
        frametimeMs: Float = 1000f / fps.coerceAtLeast(1),
        x1sMtpMs: Float = AuraHardwareProfile.X1S_MOTION_TO_PHOTON_MS,
        droppedFrames: Int = 0,
        thermalHeadroom: Float = 1f,
    ): FramePacingStats = recordSample(
        FramePacingSample(
            fps = fps,
            frametimeMs = frametimeMs,
            x1sMtpMs = x1sMtpMs,
            droppedFrames = droppedFrames,
            thermalHeadroom = thermalHeadroom,
        ),
    )

    fun resetFrameStats(): HyperGamingState = update {
        it.copy(frameSamples = emptyList(), frameStats = FramePacingStats())
    }

    // ── Gamepad ─────────────────────────────────────────────────────────────

    fun connectGamepad(
        deviceName: String,
        vendor: GamepadVendor? = null,
        batteryPercent: Int? = null,
    ): GamepadState {
        val name = deviceName.trim().ifEmpty { "Bluetooth Gamepad" }
        val resolved = vendor ?: GamepadVendor.detect(name)
        val previous = _state.value.gamepad.mapping
        val mapping = GamepadButtonMapping(
            vendor = resolved,
            bindings = GamepadButtonMapping.defaultsFor(resolved),
            deadzone = previous.deadzone,
            triggerThreshold = previous.triggerThreshold,
            triggerExponent = previous.triggerExponent,
            invertY = previous.invertY,
        ).normalized()
        val gamepad = GamepadState(
            connected = true,
            vendor = resolved,
            deviceName = name,
            batteryPercent = batteryPercent?.coerceIn(0, 100),
            mapping = mapping,
            activeAction = null,
            lastInputAtMillis = null,
        )
        update { it.copy(gamepad = gamepad) }
        return _state.value.gamepad
    }

    fun disconnectGamepad(): GamepadState {
        val next = update {
            it.copy(
                gamepad = it.gamepad.copy(
                    connected = false,
                    deviceName = "",
                    batteryPercent = null,
                    activeAction = null,
                    lastInputAtMillis = null,
                ),
            )
        }
        return next.gamepad
    }

    private fun updateMapping(transform: (GamepadButtonMapping) -> GamepadButtonMapping): GamepadState {
        val next = update { state ->
            state.copy(
                gamepad = state.gamepad.copy(mapping = transform(state.gamepad.mapping).normalized()),
            )
        }
        return next.gamepad
    }

    fun setGamepadDeadzone(deadzone: Float): GamepadState =
        updateMapping { it.withDeadzone(deadzone) }

    fun setTriggerThreshold(threshold: Float): GamepadState =
        updateMapping { it.withTriggerThreshold(threshold) }

    fun setTriggerExponent(exponent: Float): GamepadState =
        updateMapping { it.withTriggerExponent(exponent) }

    fun setGamepadInvertY(invert: Boolean): GamepadState =
        updateMapping { it.copy(invertY = invert) }

    /** Remaps [action] to [control], swapping with any action already using it. */
    fun remapButton(action: GamepadAction, control: GamepadControl): GamepadState =
        updateMapping { it.rebind(action, control) }

    fun resetGamepadMapping(): GamepadState = updateMapping { mapping ->
        mapping.copy(bindings = GamepadButtonMapping.defaultsFor(mapping.vendor))
    }

    /**
     * Records a physical button press and resolves the mapped logical action.
     * Returns null when no gamepad is connected or the control is unbound.
     */
    fun pressGamepadButton(control: GamepadControl): GamepadAction? {
        val gamepad = _state.value.gamepad
        if (!gamepad.connected) return null
        val action = gamepad.mapping.actionFor(control) ?: return null
        val now = clock()
        update {
            it.copy(
                gamepad = it.gamepad.copy(activeAction = action, lastInputAtMillis = now),
            )
        }
        return action
    }

    fun releaseGamepadButton(): GamepadState {
        val next = update { it.copy(gamepad = it.gamepad.copy(activeAction = null)) }
        return next.gamepad
    }

    // ── Crosshair HUD ───────────────────────────────────────────────────────

    fun updateCrosshair(config: CrosshairConfig): HyperGamingState =
        update { it.copy(crosshair = config.normalized()) }

    fun setCrosshairEnabled(enabled: Boolean): HyperGamingState =
        update { it.copy(crosshair = it.crosshair.copy(enabled = enabled).normalized()) }

    fun toggleCrosshair(): HyperGamingState =
        update { it.copy(crosshair = it.crosshair.copy(enabled = !it.crosshair.enabled).normalized()) }

    fun setCrosshairStyle(style: CrosshairStyle): HyperGamingState =
        update { it.copy(crosshair = it.crosshair.copy(style = style).normalized()) }

    fun cycleCrosshairStyle(): HyperGamingState = update { state ->
        val styles = CrosshairStyle.entries
        val nextStyle = styles[(state.crosshair.style.ordinal + 1) % styles.size]
        state.copy(crosshair = state.crosshair.copy(style = nextStyle).normalized())
    }

    fun setCrosshairColor(argb: Long): HyperGamingState =
        update { it.copy(crosshair = it.crosshair.copy(colorArgb = argb).normalized()) }

    fun setCrosshairThickness(thickness: Float): HyperGamingState =
        update { it.copy(crosshair = it.crosshair.copy(thickness = thickness).normalized()) }

    fun setCrosshairOpacity(opacity: Float): HyperGamingState =
        update { it.copy(crosshair = it.crosshair.copy(opacity = opacity).normalized()) }

    fun setCrosshairSize(size: Float): HyperGamingState =
        update { it.copy(crosshair = it.crosshair.copy(size = size).normalized()) }

    fun setCrosshairGap(gap: Float): HyperGamingState =
        update { it.copy(crosshair = it.crosshair.copy(gap = gap).normalized()) }

    fun nudgeCrosshair(dx: Float, dy: Float): HyperGamingState = update { state ->
        val config = state.crosshair
        state.copy(
            crosshair = config.copy(
                offsetX = config.offsetX + dx,
                offsetY = config.offsetY + dy,
            ).normalized(),
        )
    }

    fun resetCrosshair(): HyperGamingState =
        update { it.copy(crosshair = CrosshairConfig(enabled = it.crosshair.enabled)) }

    // ── Companion HUDs ──────────────────────────────────────────────────────

    fun setDiscordOverlayVisible(visible: Boolean): HyperGamingState =
        update { it.copy(companion = it.companion.copy(discordOverlayVisible = visible)) }

    fun toggleDiscordOverlay(): HyperGamingState = update { state ->
        state.copy(companion = state.companion.copy(discordOverlayVisible = !state.companion.discordOverlayVisible))
    }

    fun setWalkthroughVisible(visible: Boolean): HyperGamingState =
        update { it.copy(companion = it.companion.copy(walkthroughVisible = visible)) }

    fun toggleWalkthroughGuide(): HyperGamingState = update { state ->
        state.copy(companion = state.companion.copy(walkthroughVisible = !state.companion.walkthroughVisible))
    }

    fun setSquad(channel: String, members: List<VoiceSquadMember>): HyperGamingState = update { state ->
        state.copy(
            companion = state.companion.copy(
                discordChannel = channel.trim().ifEmpty { state.companion.discordChannel },
                squad = members,
            ),
        )
    }

    fun setSquadMemberSpeaking(memberId: String, speaking: Boolean): HyperGamingState = update { state ->
        val updated = state.companion.squad.map { member ->
            if (member.id == memberId && !member.muted) member.copy(speaking = speaking) else member
        }
        state.copy(companion = state.companion.copy(squad = updated))
    }

    fun toggleSquadMute(memberId: String): HyperGamingState = update { state ->
        val updated = state.companion.squad.map { member ->
            if (member.id == memberId) member.copy(muted = !member.muted, speaking = false) else member
        }
        state.copy(companion = state.companion.copy(squad = updated))
    }

    fun setWalkthrough(title: String, steps: List<WalkthroughStep>): HyperGamingState = update { state ->
        val cleanSteps = steps.ifEmpty { defaultWalkthroughSteps() }
        state.copy(
            companion = state.companion.copy(
                walkthroughTitle = title.trim().ifEmpty { "Walkthrough" },
                walkthroughSteps = cleanSteps,
                walkthroughStepIndex = 0,
            ),
        )
    }

    fun advanceWalkthroughStep(): HyperGamingState = update { state ->
        val companion = state.companion
        val steps = companion.walkthroughSteps
        if (steps.isEmpty()) return@update state
        val currentIndex = companion.activeStepIndex
        val atEnd = currentIndex == steps.lastIndex
        val nextIndex = if (atEnd) currentIndex else currentIndex + 1
        val updatedSteps = steps.mapIndexed { index, step ->
            step.copy(completed = if (atEnd) true else index < nextIndex)
        }
        state.copy(
            companion = companion.copy(
                walkthroughSteps = updatedSteps,
                walkthroughStepIndex = nextIndex,
            ),
        )
    }

    fun previousWalkthroughStep(): HyperGamingState = update { state ->
        val companion = state.companion
        val steps = companion.walkthroughSteps
        if (steps.isEmpty()) return@update state
        val targetIndex = (companion.activeStepIndex - 1).coerceAtLeast(0)
        val updatedSteps = steps.mapIndexed { index, step -> step.copy(completed = index < targetIndex) }
        state.copy(
            companion = companion.copy(
                walkthroughSteps = updatedSteps,
                walkthroughStepIndex = targetIndex,
            ),
        )
    }

    fun resetWalkthroughProgress(): HyperGamingState = update { state ->
        val companion = state.companion
        state.copy(
            companion = companion.copy(
                walkthroughSteps = companion.walkthroughSteps.map { it.copy(completed = false) },
                walkthroughStepIndex = 0,
            ),
        )
    }

    // ── Quick launch: Blood XR native + cloud gaming ────────────────────────

    fun quickLaunchCloud(service: CloudGamingService): HyperGamingState {
        val request = QuickLaunchRequest(
            kind = QuickLaunchKind.CLOUD,
            id = service.wire,
            label = service.label,
            streamProfile = service.streamProfile,
        )
        val next = update { state ->
            val adoptProfile = !state.dpInConnected
            state.copy(
                activeCloudService = service,
                activeBloodXrGameId = null,
                lastQuickLaunch = request,
                consoleProfile = if (adoptProfile) ConsoleDeviceProfile.CLOUD_STREAMING else state.consoleProfile,
                lastNegotiationSummary = if (adoptProfile) {
                    "${service.label} · ${service.streamWidth}×${service.streamHeight} @ ${service.streamRefreshHz}Hz · " +
                        "${service.recommendedBitrateMbps} Mbps · ≤${service.latencyBudgetMs}ms"
                } else {
                    state.lastNegotiationSummary
                },
            )
        }
        onQuickLaunch(request)
        return next
    }

    /** Launches a Blood XR native game from the quick-launch catalog. */
    fun quickLaunchBloodXr(worldId: String): HyperGamingState? {
        val key = worldId.trim().lowercase()
        if (key.isEmpty()) return null
        val game = BLOOD_XR_QUICK_GAMES.firstOrNull {
            it.worldId == key || it.title.equals(worldId.trim(), ignoreCase = true)
        } ?: return null
        val request = QuickLaunchRequest(
            kind = QuickLaunchKind.BLOOD_XR,
            id = game.worldId,
            label = game.title,
            streamProfile = DpInStreamProfile(
                width = game.targetWidth,
                height = game.targetHeight,
                refreshHz = game.targetRefreshHz.coerceAtMost(AuraHardwareProfile.MAX_REFRESH_HZ),
                hdr = false,
                latencyMs = AuraHardwareProfile.X1S_MOTION_TO_PHOTON_MS,
            ),
            worldId = game.worldId,
            immersive = true,
        )
        val next = update { state ->
            val adoptProfile = !state.dpInConnected
            state.copy(
                activeBloodXrGameId = game.worldId,
                activeCloudService = null,
                lastQuickLaunch = request,
                consoleProfile = if (adoptProfile) ConsoleDeviceProfile.NATIVE_BLOOD_XR else state.consoleProfile,
                lastNegotiationSummary = if (adoptProfile) {
                    "${game.title} · Blood XR native · ${game.targetWidth}×${game.targetHeight} @ ${game.targetRefreshHz}Hz · " +
                        "${game.targetFps} FPS target"
                } else {
                    state.lastNegotiationSummary
                },
            )
        }
        onQuickLaunch(request)
        return next
    }

    companion object {
        /** Rolling window length for FPS + frametime sparkline telemetry. */
        const val WINDOW_SIZE: Int = 120

        /**
         * Nearest-rank percentile. For 100 sorted samples 1..100 this yields
         * p95 = 95 and p99 = 99; empty input yields 0.
         */
        fun percentile(values: List<Float>, percentile: Float): Float {
            if (values.isEmpty()) return 0f
            val sorted = values.sorted()
            val p = percentile.clampFinite(0f, 0f, 100f)
            if (p <= 0f) return sorted.first()
            val rank = ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
            return sorted[rank - 1]
        }

        /** Computes rolling frame-pacing statistics and sparkline series. */
        fun computeStats(samples: List<FramePacingSample>): FramePacingStats {
            if (samples.isEmpty()) return FramePacingStats()
            val fpsList = samples.map { it.fps }
            val frametimes = samples.map { it.frametimeMs }
            val totalDropped = samples.sumOf { it.droppedFrames }
            val totalFrames = samples.size + totalDropped
            val latest = samples.last()
            return FramePacingStats(
                sampleCount = samples.size,
                currentFps = latest.fps,
                avgFps = fpsList.average().toFloat(),
                minFps = fpsList.min(),
                maxFps = fpsList.max(),
                avgFrametimeMs = frametimes.average().toFloat(),
                p95FrametimeMs = percentile(frametimes, 95f),
                p99FrametimeMs = percentile(frametimes, 99f),
                droppedFrames = totalDropped,
                dropRatePercent = if (totalFrames > 0) totalDropped.toFloat() / totalFrames * 100f else 0f,
                x1sMtpMs = latest.x1sMtpMs,
                thermalHeadroom = latest.thermalHeadroom,
                sparklineFps = fpsList.map { it.toFloat() },
                sparklineFrametimeMs = frametimes,
            )
        }

        /**
         * Negotiates a DP-In stream profile for [console] against the source's
         * EDID limits and the 120 Hz panel ceiling. Clean fallbacks keep
         * unsupported resolutions from being requested.
         */
        fun negotiateProfile(
            source: DpInSource,
            console: ConsoleDeviceProfile = ConsoleDeviceProfile.detect(source),
            requestedRefreshHz: Int = AuraHardwareProfile.MAX_REFRESH_HZ,
            lowLatencyMode: Boolean = true,
        ): DpInStreamProfile {
            val requested = requestedRefreshHz.coerceIn(30, AuraHardwareProfile.MAX_REFRESH_HZ)
            val sourceMaxHz = source.maxRefreshHz.coerceAtLeast(30)
            val ceiling = minOf(console.targetRefreshHz.coerceAtLeast(30), requested, sourceMaxHz)
            val refreshHz = when {
                ceiling >= 120 -> 120
                ceiling >= 90 -> 90
                ceiling >= 60 -> 60
                else -> ceiling
            }
            val (width, height) = selectResolution(source, console)
            return DpInStreamProfile(
                width = width,
                height = height,
                refreshHz = refreshHz,
                hdr = source.hdrCapable && console.hdrPreferred,
                latencyMs = if (lowLatencyMode) {
                    DisplayPortInManager.LOW_LATENCY_BUDGET_MS
                } else {
                    DisplayPortInManager.STANDARD_LATENCY_MS
                },
            )
        }

        private fun selectResolution(source: DpInSource, console: ConsoleDeviceProfile): Pair<Int, Int> {
            val maxWidth = source.maxWidth.coerceAtLeast(1)
            val maxHeight = source.maxHeight.coerceAtLeast(1)
            val fit = console.fallbackResolutions.firstOrNull { (width, height) ->
                width <= maxWidth && height <= maxHeight
            }
            if (fit != null) return fit
            return minOf(console.targetWidth, maxWidth).coerceAtLeast(1) to
                minOf(console.targetHeight, maxHeight).coerceAtLeast(1)
        }
    }
}

/** Dispatches a UI intent to the engine and returns the resulting state. */
fun HyperGamingEngine.dispatch(action: HyperGamingAction): HyperGamingState = when (action) {
    HyperGamingAction.Lock120Hz -> lock120Hz()
    is HyperGamingAction.SetRefreshRate -> {
        setRefreshRate(action.hz)
        state.value
    }
    is HyperGamingAction.SetRefreshRateLock -> setRefreshRateLock(action.locked)
    is HyperGamingAction.SelectConsoleProfile -> selectConsoleProfile(action.profile)
    is HyperGamingAction.SetAutoProfileNegotiation -> setAutoProfileNegotiation(action.enabled)
    is HyperGamingAction.SetDpInLowLatency -> setDpInLowLatency(action.enabled)
    is HyperGamingAction.ConnectGamepad -> {
        connectGamepad(action.deviceName, action.vendor, action.batteryPercent)
        state.value
    }
    HyperGamingAction.DisconnectGamepad -> {
        disconnectGamepad()
        state.value
    }
    is HyperGamingAction.SetGamepadDeadzone -> {
        setGamepadDeadzone(action.deadzone)
        state.value
    }
    is HyperGamingAction.SetTriggerThreshold -> {
        setTriggerThreshold(action.threshold)
        state.value
    }
    is HyperGamingAction.RemapButton -> {
        remapButton(action.action, action.control)
        state.value
    }
    HyperGamingAction.ResetGamepadMapping -> {
        resetGamepadMapping()
        state.value
    }
    HyperGamingAction.ToggleCrosshair -> toggleCrosshair()
    is HyperGamingAction.SetCrosshairStyle -> setCrosshairStyle(action.style)
    is HyperGamingAction.SetCrosshairColor -> setCrosshairColor(action.argb)
    is HyperGamingAction.SetCrosshairThickness -> setCrosshairThickness(action.thickness)
    is HyperGamingAction.SetCrosshairOpacity -> setCrosshairOpacity(action.opacity)
    is HyperGamingAction.SetCrosshairSize -> setCrosshairSize(action.size)
    is HyperGamingAction.SetCrosshairGap -> setCrosshairGap(action.gap)
    is HyperGamingAction.NudgeCrosshair -> nudgeCrosshair(action.dx, action.dy)
    HyperGamingAction.ResetCrosshair -> resetCrosshair()
    is HyperGamingAction.QuickLaunchCloud -> quickLaunchCloud(action.service)
    is HyperGamingAction.QuickLaunchBloodXr -> quickLaunchBloodXr(action.worldId) ?: state.value
    HyperGamingAction.ToggleDiscordOverlay -> toggleDiscordOverlay()
    HyperGamingAction.ToggleWalkthroughGuide -> toggleWalkthroughGuide()
    is HyperGamingAction.ToggleSquadMute -> toggleSquadMute(action.memberId)
    HyperGamingAction.AdvanceWalkthrough -> advanceWalkthroughStep()
    HyperGamingAction.PreviousWalkthrough -> previousWalkthroughStep()
    HyperGamingAction.ResetWalkthrough -> resetWalkthroughProgress()
}
