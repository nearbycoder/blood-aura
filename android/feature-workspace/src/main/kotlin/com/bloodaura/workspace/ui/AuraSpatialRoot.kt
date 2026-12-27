package com.bloodaura.workspace.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandBus
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.MoveResizeWindowCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.PinWindowCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowLod
import com.bloodaura.core.voice.AuraVoiceBridge
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.core.voice.VoiceTelemetry
import com.bloodaura.workspace.ui.theme.AuraGlassSurface
import com.bloodaura.workspace.ui.theme.AuraPalette
import com.bloodaura.workspace.ui.theme.AuraPill
import com.bloodaura.workspace.ui.theme.AuraTheme
import com.bloodaura.workspace.ui.theme.accentColor
import com.bloodaura.workspace.ui.theme.primaryColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Complete Blood Aura spatial shell rendered for XREAL Aura's additive optics:
 * pure black transparent canvas, luminous crimson / prism cyan glass borders,
 * zero drop shadows.
 *
 * Hosts the spatial stage, top telemetry bar, voice captions + orb, orbital
 * dock, app launcher drawer, palm radial menu, IMAX Cinema overlay and Hyper
 * Gaming cockpit HUD. Every interaction goes through [AuraCommandBus].
 */
@Composable
fun AuraSpatialRoot(
    bus: AuraCommandBus,
    modifier: Modifier = Modifier,
    voiceBridge: AuraVoiceBridge? = null,
    installedApps: List<InstalledAppInfo> = AuraLauncherDefaults.installedApps,
    onExit: () -> Unit = {},
) {
    val state by bus.state.collectAsState()
    val scope = rememberCoroutineScope()
    val fallbackTelemetry = remember { MutableStateFlow(VoiceTelemetry()) }
    val telemetryFlow = voiceBridge?.telemetry ?: fallbackTelemetry
    val telemetry by telemetryFlow.collectAsState()

    var launcherOpen by remember { mutableStateOf(false) }
    var radialOpen by remember { mutableStateOf(false) }
    var parkedIds by remember { mutableStateOf(setOf<String>()) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackSeq by remember { mutableStateOf(0) }

    LaunchedEffect(feedbackSeq) {
        if (feedback != null) {
            delay(4500)
            feedback = null
        }
    }

    // Drop parked ids for windows that were closed.
    LaunchedEffect(state.windows.size) {
        val liveIds = state.windows.map { it.id }.toSet()
        parkedIds = parkedIds.filter { it in liveIds }.toSet()
    }

    val send: (AuraCommand) -> Unit = { command ->
        scope.launch {
            val result = runCatching { bus.dispatch(command) }.getOrElse { error ->
                AuraCommandResult(false, error.message ?: "Command ${command.name} failed")
            }
            feedback = result.summary
            feedbackSeq += 1
        }
    }

    val onVoiceTap: () -> Unit = {
        val bridge = voiceBridge
        if (bridge == null) {
            feedback = "Voice module not bound. Wire :feature-voice / :feature-openai into BloodAuraRuntime."
            feedbackSeq += 1
        } else {
            when (telemetry.state) {
                VoiceState.LISTENING -> bridge.stopListening()
                VoiceState.SPEAKING, VoiceState.THINKING -> bridge.bargeIn()
                VoiceState.IDLE, VoiceState.ERROR, VoiceState.CLONING -> bridge.startListening()
            }
        }
    }

    AuraTheme(state.theme) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(AuraPalette.PureBlack),
        ) {
            if (state.mode == AuraMode.IMAX_CINEMA && state.media.ambientGlowEnabled) {
                CinemaAmbientGlow(state)
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AuraTopBar(
                    state = state,
                    telemetry = telemetry,
                    voiceBound = voiceBridge != null,
                    onExit = onExit,
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    SpatialStage(
                        state = state,
                        parkedIds = parkedIds,
                        onSend = send,
                        onFocus = { id -> send(FocusWindowCommand(windowId = id)) },
                        onMinimize = { id -> parkedIds = parkedIds + id },
                        onRestore = { id -> parkedIds = parkedIds - id },
                        onOpenLauncher = { launcherOpen = true },
                        modifier = Modifier.fillMaxSize(),
                    )

                    if (state.mode == AuraMode.IMAX_CINEMA) {
                        CinemaTheaterOverlay(
                            state = state,
                            onCommand = send,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }

                    if (state.mode == AuraMode.HYPER_GAMING) {
                        GamingCockpitHud(
                            state = state,
                            onCommand = send,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp),
                            fps = if (state.hardware.refreshRateHz >= 120) 120 else state.hardware.refreshRateHz,
                            x1sLatencyMs = AuraHardwareProfile.X1S_MOTION_TO_PHOTON_MS,
                            gamepadConnected = state.gaming.lowLatencyMode,
                        )
                    }
                }

                if (voiceBridge != null) {
                    AuraCaptionBar(
                        state = state,
                        telemetry = telemetry,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    SpatialDock(
                        state = state,
                        telemetry = if (voiceBridge != null) telemetry else null,
                        onOpenLauncher = { launcherOpen = true },
                        onToggleRadial = { radialOpen = !radialOpen },
                        onVoiceTap = onVoiceTap,
                        onSend = send,
                    )
                }
            }

            if (launcherOpen) {
                AppLauncherDrawer(
                    state = state,
                    installedApps = installedApps,
                    onDismiss = { launcherOpen = false },
                    onCommand = send,
                )
            }
            if (radialOpen) {
                PalmRadialMenu(
                    state = state,
                    onDismiss = { radialOpen = false },
                    onCommand = send,
                )
            }
            feedback?.let { message ->
                FeedbackToast(
                    message = message,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 62.dp),
                )
            }
        }
    }
}

@Composable
private fun CinemaAmbientGlow(state: AuraWorkspaceState) {
    val primary = state.theme.primaryColor()
    val accent = state.theme.accentColor()
    Canvas(Modifier.fillMaxSize()) {
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    accent.copy(alpha = 0.14f),
                    primary.copy(alpha = 0.08f),
                    Color.Transparent,
                ),
                center = Offset(size.width / 2f, size.height * 0.74f),
                radius = size.minDimension * 0.78f,
            ),
        )
    }
}

@Composable
private fun AuraTopBar(
    state: AuraWorkspaceState,
    telemetry: VoiceTelemetry,
    voiceBound: Boolean,
    onExit: () -> Unit,
) {
    val primary = state.theme.primaryColor()
    val accent = state.theme.accentColor()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Column {
            Text(
                text = "BLOOD AURA",
                style = MaterialTheme.typography.labelLarge,
                color = primary,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "XREAL Aura · 70° FOV · 32 PPD · 1050 nits",
                style = MaterialTheme.typography.labelSmall,
                color = AuraPalette.TextMuted,
            )
        }
        Spacer(Modifier.width(4.dp))
        AuraPill(
            text = state.mode.label.uppercase(),
            accent = primary,
            selected = true,
        )
        AuraPill(
            text = "${state.layout.label.uppercase()} · ${state.layoutCurvatureDeg.roundToInt()}°",
            accent = accent,
            selected = false,
        )
        AuraPill(
            text = "${state.windows.size} APPS",
            accent = AuraPalette.TextSecondary,
            selected = false,
        )
        AuraPill(
            text = "${state.residentWindowCount} LIVE · ${state.hibernatedWindowCount} PARKED",
            accent = if (state.hibernatedWindowCount > 0) AuraPalette.Amber else AuraPalette.TextMuted,
            selected = false,
        )
        Spacer(Modifier.width(6.dp))
        AuraPill(
            text = "DIM ${state.hardware.dimmingLevel}/5",
            accent = primary,
            selected = state.hardware.dimmingLevel > 0,
        )
        AuraPill(
            text = "${state.hardware.refreshRateHz}Hz",
            accent = accent,
            selected = state.hardware.refreshRateHz == 120,
        )
        AuraPill(
            text = "${state.hardware.brightnessPercent}% · ${(state.hardware.brightnessPercent * 10.5f).roundToInt()} nit",
            accent = AuraPalette.TextSecondary,
            selected = false,
        )
        AuraPill(
            text = "BOSE ${state.audio.eqPreset.label.uppercase()}",
            accent = accent,
            selected = false,
        )
        state.activeWorldId?.let { worldId ->
            AuraPill(
                text = "XR ${worldId.uppercase()}",
                accent = accent,
                selected = true,
            )
        }
        AuraPill(
            text = if (voiceBound) {
                "VOICE ${telemetry.state.name}${if (telemetry.authConnected) " · LINKED" else ""}"
            } else {
                "VOICE MODULE OFF"
            },
            accent = when (telemetry.state) {
                VoiceState.LISTENING -> primary
                VoiceState.SPEAKING -> AuraPalette.Success
                VoiceState.THINKING -> AuraPalette.Amber
                VoiceState.ERROR -> AuraPalette.Crimson
                else -> AuraPalette.TextMuted
            },
            selected = telemetry.state != VoiceState.IDLE,
            enabled = voiceBound || telemetry.state != VoiceState.IDLE,
        )
        Spacer(Modifier.width(4.dp))
        AuraHudButton("EXIT", AuraPalette.TextSecondary, onClick = onExit)
    }
}

@Composable
private fun SpatialStage(
    state: AuraWorkspaceState,
    parkedIds: Set<String>,
    onSend: (AuraCommand) -> Unit,
    onFocus: (String) -> Unit,
    onMinimize: (String) -> Unit,
    onRestore: (String) -> Unit,
    onOpenLauncher: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusedId = state.focusedWindowId
    val visible = state.windows.filter { it.lod != WindowLod.HIBERNATED && it.id !in parkedIds }
    val parked = state.windows.filter { it.lod == WindowLod.HIBERNATED || it.id in parkedIds }

    BoxWithConstraints(modifier) {
        val stageW = maxWidth
        val stageH = maxHeight

        if (state.windows.isEmpty()) {
            EmptyCanvasHint(
                state = state,
                onOpenLauncher = onOpenLauncher,
                onSend = onSend,
                modifier = Modifier.align(Alignment.Center),
            )
        } else {
            visible.forEach { window ->
                val isFocused = window.id == focusedId
                val angW = AuraHardwareProfile.angularWidthDeg(
                    window.pose.effectiveWidthMeters,
                    window.pose.distanceMeters,
                )
                val fracX = (0.5f + (window.pose.azimuthDeg / AuraHardwareProfile.FOV_HORIZONTAL_DEG) * 0.92f)
                    .coerceIn(0.14f, 0.86f)
                val fracY = (0.5f - (window.pose.elevationDeg / AuraHardwareProfile.FOV_VERTICAL_DEG) * 0.92f)
                    .coerceIn(0.18f, 0.82f)
                val wFrac = if (isFocused) 0.56f else ((angW / AuraHardwareProfile.FOV_HORIZONTAL_DEG) * 1.45f)
                    .coerceIn(0.23f, 0.38f)
                val cardW = stageW * wFrac
                val maxCardH = stageH * if (isFocused) 0.76f else 0.48f
                val cardH = (cardW / window.pose.aspectRatio.coerceAtLeast(0.5f)).coerceAtMost(maxCardH)
                val rawX = stageW * fracX - cardW / 2f
                val rawY = stageH * fracY - cardH / 2f
                val offX = if (isFocused && visible.size == 1) {
                    (stageW - cardW) / 2f
                } else {
                    rawX.coerceIn(0.dp, (stageW - cardW).coerceAtLeast(0.dp))
                }
                val offY = if (isFocused && visible.size == 1) {
                    (stageH - cardH) / 2f
                } else {
                    rawY.coerceIn(0.dp, (stageH - cardH).coerceAtLeast(0.dp))
                }

                SpatialWindowCard(
                    window = window,
                    state = state,
                    isFocused = isFocused,
                    onFocus = { onFocus(window.id) },
                    onMinimize = { onMinimize(window.id) },
                    onSend = onSend,
                    modifier = Modifier
                        .offset(offX, offY)
                        .size(cardW, cardH)
                        .zIndex(if (isFocused) 2f else 1f),
                )
            }

            if (parked.isNotEmpty()) {
                ParkedStrip(
                    parked = parked,
                    parkedIds = parkedIds,
                    onFocus = onFocus,
                    onRestore = onRestore,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp),
                )
            }
        }
    }
}

@Composable
private fun SpatialWindowCard(
    window: SpatialWindow,
    state: AuraWorkspaceState,
    isFocused: Boolean,
    onFocus: () -> Unit,
    onMinimize: () -> Unit,
    onSend: (AuraCommand) -> Unit,
    modifier: Modifier = Modifier,
) {
    SpatialWindowChrome(
        window = window,
        state = state,
        compact = !isFocused,
        onFocus = onFocus,
        onMove = { x, y -> onSend(MoveResizeWindowCommand(windowId = window.id, x = x, y = y)) },
        onCurveChange = { curve -> onSend(MoveResizeWindowCommand(windowId = window.id, curveDeg = curve)) },
        onPinCycle = { onSend(PinWindowCommand(window.id, nextAnchorMode(window.anchorMode))) },
        onMinimize = onMinimize,
        onClose = { onSend(CloseAppCommand(windowId = window.id)) },
        onAudioFocus = onFocus,
        modifier = modifier,
    ) {
        WindowContent(
            window = window,
            state = state,
            isFocused = isFocused,
            onSend = onSend,
        )
    }
}

private fun nextAnchorMode(mode: AnchorMode): AnchorMode = when (mode) {
    AnchorMode.WORLD_6DOF -> AnchorMode.BODY_FOLLOW
    AnchorMode.BODY_FOLLOW -> AnchorMode.HEAD_HUD
    AnchorMode.HEAD_HUD -> AnchorMode.WORLD_6DOF
}

@Composable
private fun WindowContent(
    window: SpatialWindow,
    state: AuraWorkspaceState,
    isFocused: Boolean,
    onSend: (AuraCommand) -> Unit,
) {
    val primary = state.theme.primaryColor()
    val accent = state.theme.accentColor()
    when (window.kind) {
        WindowKind.ANDROID_APP -> AndroidAppContent(window, isFocused, primary)
        WindowKind.WEB_PANEL -> WebPanelContent(window, isFocused, accent)
        WindowKind.DP_IN_STREAM -> DpInContent(window, state, isFocused, onSend)
        WindowKind.BLOOD_XR_WORLD -> BloodXrWorldContent(window, state, isFocused, onSend)
        WindowKind.MEDIA_PLAYER -> MediaPlayerContent(window, state, isFocused, onSend, primary, accent)
    }
}

@Composable
private fun KindBadge(glyph: String, accent: Color, size: Int = 54) {
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(RoundedCornerShape((size / 4).dp))
            .background(accent.copy(alpha = 0.14f))
            .border(1.5.dp, accent.copy(alpha = 0.85f), RoundedCornerShape((size / 4).dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = glyph,
            style = MaterialTheme.typography.headlineSmall,
            color = accent,
        )
    }
}

@Composable
private fun AndroidAppContent(window: SpatialWindow, isFocused: Boolean, primary: Color) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        KindBadge("▣", primary, if (isFocused) 58 else 34)
        Spacer(Modifier.height(if (isFocused) 10.dp else 4.dp))
        Text(
            text = window.title,
            style = if (isFocused) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall,
            color = AuraPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (isFocused) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "NATIVE ANDROID APP · ${window.target}",
                style = MaterialTheme.typography.labelSmall,
                color = primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Running live in a SceneCore panel · ${window.lod.label.uppercase()} LOD · " +
                    "${window.refreshCapHz.coerceAtLeast(60)}Hz cap",
                style = MaterialTheme.typography.bodySmall,
                color = AuraPalette.TextSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Pinch + drag the top bar to move · two-hand pinch to scale & curve · wrist flick to park",
                style = MaterialTheme.typography.labelSmall,
                color = AuraPalette.TextMuted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun WebPanelContent(window: SpatialWindow, isFocused: Boolean, accent: Color) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        KindBadge("◎", accent, if (isFocused) 58 else 34)
        Spacer(Modifier.height(if (isFocused) 10.dp else 4.dp))
        Text(
            text = window.title,
            style = if (isFocused) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall,
            color = AuraPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (isFocused) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = window.target,
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "SPATIAL WEB PANEL · ${window.pose.effectiveWidthMeters.let { "%.2f".format(it) }}m × " +
                    "${window.pose.effectiveHeightMeters.let { "%.2f".format(it) }}m · " +
                    "${window.pose.curveDeg.roundToInt()}° curve",
                style = MaterialTheme.typography.bodySmall,
                color = AuraPalette.TextSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun DpInContent(
    window: SpatialWindow,
    state: AuraWorkspaceState,
    isFocused: Boolean,
    onSend: (AuraCommand) -> Unit,
) {
    val hardware = state.hardware
    val connected = hardware.dpInConnected
    val accent = if (connected) AuraPalette.Success else AuraPalette.Amber
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        KindBadge("⚡", accent, if (isFocused) 58 else 34)
        Spacer(Modifier.height(if (isFocused) 10.dp else 4.dp))
        Text(
            text = window.title,
            style = if (isFocused) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall,
            color = AuraPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (isFocused) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (connected) {
                    "USB-C DP ALT MODE · ${hardware.dpInSourceName ?: "source"} · LIVE"
                } else {
                    "USB-C DP ALT MODE · AWAITING SIGNAL"
                },
                style = MaterialTheme.typography.labelSmall,
                color = accent,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AuraPill(
                    text = "120Hz PASSTHROUGH",
                    accent = AuraPalette.Success,
                    selected = state.hardware.refreshRateHz >= 120,
                )
                AuraPill(
                    text = "LATENCY ${hardware.dpInLatencyMs.roundToInt()}ms",
                    accent = AuraPalette.Success,
                    selected = hardware.dpInLatencyMs <= 10f,
                )
                AuraPill(
                    text = "X1S 3ms",
                    accent = AuraPalette.PrismCyan,
                    selected = true,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!connected) {
                    Text(
                        text = "Plug a Steam Deck, Switch 2, PS5 or laptop into the compute puck's USB-C port.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AuraPalette.TextSecondary,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    AuraHudButton("LOCK 120Hz", AuraPalette.Success) {
                        onSend(SetRefreshRateCommand(120))
                    }
                    AuraHudButton("LOW-LATENCY X1S", AuraPalette.PrismCyan, filled = true) {
                        onSend(GamingProfileCommand(lowLatencyMode = true, dpInEnabled = true))
                    }
                }
            }
        }
    }
}

@Composable
private fun BloodXrWorldContent(
    window: SpatialWindow,
    state: AuraWorkspaceState,
    isFocused: Boolean,
    onSend: (AuraCommand) -> Unit,
) {
    val accent = state.theme.accentColor()
    val world = window.worldId?.let { BloodXrCatalog.byId(it) }
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        KindBadge("◈", accent, if (isFocused) 58 else 34)
        Spacer(Modifier.height(if (isFocused) 10.dp else 4.dp))
        Text(
            text = window.title,
            style = if (isFocused) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall,
            color = AuraPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (isFocused) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = (world?.subtitle ?: "Blood XR spatial stage") +
                    " · ${if (window.immersive) "FULL SPACE" else "SPATIAL CONTAINER"}",
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AuraPill("WORLD ${window.worldId ?: window.target}", accent, selected = true)
                AuraPill("BACKDROP ${state.xrScene.backdrop.label.uppercase()}", accent, selected = false)
                AuraPill("GRID ${(state.xrScene.gridIntensity * 100).roundToInt()}%", accent, selected = false)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AuraHudButton("TOGGLE PARTICLES", accent) {
                    onSend(
                        MutateXrSceneCommand(
                            ambientParticles = !state.xrScene.ambientParticles,
                            gridIntensity = 0.5f,
                        ),
                    )
                }
                AuraHudButton("RECENTER WORLD", accent) {
                    onSend(com.bloodaura.core.protocol.RecenterSpaceCommand(includePinned = false))
                }
            }
        }
    }
}

@Composable
private fun MediaPlayerContent(
    window: SpatialWindow,
    state: AuraWorkspaceState,
    isFocused: Boolean,
    onSend: (AuraCommand) -> Unit,
    primary: Color,
    accent: Color,
) {
    val media = state.media
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        KindBadge(if (media.isPlaying) "▶" else "⏸", primary, if (isFocused) 58 else 34)
        Spacer(Modifier.height(if (isFocused) 10.dp else 4.dp))
        Text(
            text = window.title,
            style = if (isFocused) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall,
            color = AuraPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (isFocused) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "NOW PLAYING · ${media.nowPlayingTitle ?: window.title}",
                style = MaterialTheme.typography.labelSmall,
                color = primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            val progress = ((media.positionSec % 3600.0) / 3600.0).toFloat().coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.8f)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(primary.copy(alpha = 0.18f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress.coerceAtLeast(0.02f))
                        .fillMaxHeight()
                        .background(primary),
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = formatPlaybackClock(media.positionSec),
                    style = MaterialTheme.typography.labelSmall,
                    color = AuraPalette.TextSecondary,
                )
                Text(
                    text = if (media.subtitlesEnabled) "CC ON" else "CC OFF",
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                )
                Text(
                    text = if (media.ambientGlowEnabled) "GLOW ON" else "GLOW OFF",
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AuraHudButton("⏪ 10s", accent) {
                    onSend(MediaControlCommand(MediaAction.SEEK_BACK, seconds = 10f))
                }
                AuraHudButton(if (media.isPlaying) "⏸ PAUSE" else "▶ PLAY", primary, filled = true) {
                    onSend(MediaControlCommand(MediaAction.TOGGLE))
                }
                AuraHudButton("10s ⏩", accent) {
                    onSend(MediaControlCommand(MediaAction.SEEK_FORWARD, seconds = 10f))
                }
                AuraHudButton(if (media.subtitlesEnabled) "CC ON" else "CC OFF", accent) {
                    onSend(MediaControlCommand(MediaAction.TOGGLE_SUBTITLES))
                }
                AuraHudButton("⏭", accent) {
                    onSend(MediaControlCommand(MediaAction.NEXT))
                }
            }
        }
    }
}

@Composable
private fun ParkedStrip(
    parked: List<SpatialWindow>,
    parkedIds: Set<String>,
    onFocus: (String) -> Unit,
    onRestore: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AuraPill(
            text = "${parked.size} PARKED",
            accent = AuraPalette.TextMuted,
            selected = false,
        )
        parked.forEach { window ->
            val locallyParked = window.id in parkedIds
            val label = if (locallyParked) "▸ ${window.title} · DOCKED" else "▸ ${window.title} · HIBERNATED"
            AuraSelectablePill(
                text = label,
                selected = false,
                accent = if (locallyParked) AuraPalette.TextSecondary else AuraPalette.Amber,
                onClick = {
                    if (locallyParked) onRestore(window.id) else onFocus(window.id)
                },
            )
        }
    }
}

@Composable
private fun EmptyCanvasHint(
    state: AuraWorkspaceState,
    onOpenLauncher: () -> Unit,
    onSend: (AuraCommand) -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = state.theme.primaryColor()
    AuraGlassSurface(
        modifier = modifier.widthIn(max = 620.dp).padding(16.dp),
        accent = primary,
        glow = state.theme.borderGlow,
        opacity = state.theme.panelOpacity,
        shape = RoundedCornerShape(24.dp),
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "SPATIAL CANVAS READY",
                style = MaterialTheme.typography.headlineSmall,
                color = primary,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Pure #000000 renders as clear air on XREAL Aura's additive optics. " +
                    "Open unlimited Android apps, web panels, Blood XR worlds and USB-C DP-In feeds.",
                style = MaterialTheme.typography.bodyMedium,
                color = AuraPalette.TextSecondary,
                textAlign = TextAlign.Center,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AuraHudButton("☰ OPEN LAUNCHER", primary, onClick = onOpenLauncher, filled = true)
                AuraHudButton("IMAX CINEMA", state.theme.accentColor()) {
                    onSend(SwitchModeCommand(AuraMode.IMAX_CINEMA))
                }
                AuraHudButton("HYPER GAMING", AuraPalette.Success) {
                    onSend(SwitchModeCommand(AuraMode.HYPER_GAMING))
                }
            }
            Text(
                text = "Try voice: \"Open Chrome on the left, launch Blood Hunt, switch to IMAX Cinema\"",
                style = MaterialTheme.typography.labelSmall,
                color = AuraPalette.TextMuted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun AuraCaptionBar(
    state: AuraWorkspaceState,
    telemetry: VoiceTelemetry,
    modifier: Modifier = Modifier,
) {
    val caption: String? = when {
        telemetry.assistantCaption.isNotBlank() -> telemetry.assistantCaption
        telemetry.partialTranscript.isNotBlank() -> telemetry.partialTranscript
        else -> null
    }
    if (caption != null) {
        val primary = state.theme.primaryColor()
        val accent = state.theme.accentColor()
        val isUser = telemetry.state == VoiceState.LISTENING || telemetry.assistantCaption.isBlank()
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            AuraGlassSurface(
                modifier = Modifier.widthIn(max = 820.dp).fillMaxWidth(0.9f),
                accent = if (isUser) accent else primary,
                glow = state.theme.borderGlow,
                opacity = state.theme.panelOpacity,
                shape = RoundedCornerShape(16.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Canvas(Modifier.size(22.dp)) {
                        val level = 0.2f + telemetry.waveformRms.coerceIn(0f, 1f) * 0.8f
                        for (i in 0 until 4) {
                            val x = size.width * (0.14f + i * 0.24f)
                            val h = size.height * (0.25f + 0.75f * level * (if (i % 2 == 0) 0.7f else 1f))
                            drawLine(
                                color = if (isUser) accent else primary,
                                start = Offset(x, (size.height - h) / 2f),
                                end = Offset(x, (size.height + h) / 2f),
                                strokeWidth = 2.5f,
                            )
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (isUser) "YOU" else "BLOOD AURA · ${telemetry.state.name}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isUser) accent else primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = caption,
                            style = MaterialTheme.typography.bodyMedium,
                            color = AuraPalette.TextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (telemetry.ttfaMs > 0.0) {
                        AuraPill(
                            text = "TTFA ${telemetry.ttfaMs.roundToInt()}ms",
                            accent = AuraPalette.Success,
                            selected = telemetry.ttfaMs <= 120.0,
                        )
                    }
                    AuraPill(
                        text = "${telemetry.activeVoiceId.uppercase()} · ${telemetry.language}",
                        accent = accent,
                        selected = false,
                    )
                    AuraPill(
                        text = if (telemetry.authConnected) "OPENAI LINKED" else "ON-DEVICE",
                        accent = if (telemetry.authConnected) AuraPalette.Success else AuraPalette.TextMuted,
                        selected = telemetry.authConnected,
                    )
                }
            }
        }
    }
}

@Composable
private fun FeedbackToast(message: String, modifier: Modifier = Modifier) {
    AuraGlassSurface(
        modifier = modifier.widthIn(max = 720.dp),
        accent = AuraPalette.PrismCyan,
        glow = 0.8f,
        opacity = 0.9f,
        shape = RoundedCornerShape(14.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = AuraPalette.TextPrimary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}
