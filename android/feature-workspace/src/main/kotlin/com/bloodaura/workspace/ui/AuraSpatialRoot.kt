package com.bloodaura.workspace.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandBus
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.MoveResizeWindowCommand
import com.bloodaura.core.protocol.PinWindowCommand
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.voice.AuraVoiceBridge
import com.bloodaura.core.voice.AuraVoiceCloning
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.core.voice.VoiceTelemetry
import com.bloodaura.ui.Aura
import com.bloodaura.ui.AuraButton
import com.bloodaura.ui.AuraButtonStyle
import com.bloodaura.ui.AuraIcons
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraPanel
import com.bloodaura.ui.AuraTheme
import com.bloodaura.ui.VoiceOrb
import com.bloodaura.ui.auraClickable
import com.bloodaura.ui.highlightCaption
import com.bloodaura.ui.label
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

private enum class Overlay { LAUNCHER, SETTINGS, WHEEL }

/**
 * The Blood Aura shell: status bar, stage, mode controls, captions and dock,
 * with the launcher, settings and quick wheel opening over it.
 *
 * Everything reads from and writes to one [AuraCommandBus], the same one the
 * voice agent uses.
 *
 * @param palmMenu emits true when a palm turns up and false when it turns away.
 * @param voicePanel account and voice settings, supplied by the app module.
 * @param controllerName a connected game controller, if there is one.
 */
@Composable
fun AuraSpatialRoot(
    bus: AuraCommandBus,
    modifier: Modifier = Modifier,
    voiceBridge: AuraVoiceBridge? = null,
    installedApps: List<InstalledAppInfo> = AuraLauncherDefaults.installedApps,
    palmMenu: Flow<Boolean> = emptyFlow(),
    controllerName: String? = null,
    voicePanel: VoicePanel? = null,
    withMicrophone: (() -> Unit) -> Unit = { it() },
    onExit: () -> Unit = {},
) {
    val state by bus.state.collectAsState()
    val scope = rememberCoroutineScope()
    val silent = remember { MutableStateFlow(VoiceTelemetry()) }
    val telemetry by (voiceBridge?.telemetry ?: silent).collectAsState()

    var overlay by rememberSaveable { mutableStateOf<Overlay?>(null) }
    var page by rememberSaveable { mutableStateOf(SettingsPage.DISPLAY) }
    var feedback by remember { mutableStateOf<Feedback?>(null) }

    LaunchedEffect(feedback) {
        if (feedback != null) {
            delay(if (feedback?.problem == true) 6000 else 3000)
            feedback = null
        }
    }
    LaunchedEffect(palmMenu) {
        palmMenu.collect { open ->
            if (open && overlay == null) overlay = Overlay.WHEEL
            if (!open && overlay == Overlay.WHEEL) overlay = null
        }
    }

    val send: (AuraCommand) -> Unit = { command ->
        scope.launch {
            val result = runCatching { bus.dispatchLocal(command) }
                .getOrElse { AuraCommandResult(false, it.message ?: "That didn’t work") }
            feedbackFor(command, result)?.let { feedback = it }
        }
    }
    val park: (String) -> Unit = { id ->
        scope.launch {
            val result = bus.minimizeWindow(id)
            if (!result.success) feedback = Feedback(result.summary, problem = true)
        }
    }
    val openVoiceSettings = {
        page = SettingsPage.VOICE
        overlay = Overlay.SETTINGS
    }
    val onVoiceTap: () -> Unit = {
        when (telemetry.state) {
            VoiceState.LISTENING -> voiceBridge?.stopListening()
            VoiceState.SPEAKING, VoiceState.THINKING -> withMicrophone { voiceBridge?.bargeIn() }
            VoiceState.CLONING -> (voiceBridge as? AuraVoiceCloning)?.cancelVoiceClone()
            VoiceState.IDLE, VoiceState.ERROR -> withMicrophone { voiceBridge?.startListening() }
        }
    }

    val worldViews = LocalWorldViews.current
    val surrounding by (worldViews?.surrounding ?: remember { MutableStateFlow<String?>(null) }).collectAsState()
    val entered = enteredWorld(state, worldViews, surrounding)

    AuraTheme(state.theme) {
        BoxWithConstraints(modifier.fillMaxSize().background(AuraPalette.PureBlack)) {
            val compact = maxHeight < 560.dp || maxWidth < 900.dp
            if (state.mode == AuraMode.IMAX_CINEMA && state.media.ambientGlowEnabled) RoomGlow()

            // Inside a world there is no room to draw behind it, and other worlds would only cost power.
            if (entered != null) {
                CompositionLocalProvider(LocalWorldsCovered provides (overlay != null)) {
                    EnteredWorld(
                        entered,
                        state,
                        send,
                        Modifier.focusProperties { canFocus = overlay == null }.then(if (overlay != null) Modifier.clearAndSetSemantics {} else Modifier),
                        voice = { if (voiceBridge != null) VoiceOrb(telemetry, onVoiceTap, size = 48.dp) },
                        captions = {
                            if (voiceBridge != null && (state.voice.spatialCaptions || telemetry.state == VoiceState.ERROR)) {
                                CaptionBar(telemetry, onSignIn = openVoiceSettings)
                            }
                        },
                    )
                }
            } else Column(
                Modifier
                    .fillMaxSize()
                    // While something is open on top, the shell is out of reach for focus and screen readers too.
                    .focusProperties { canFocus = overlay == null }
                    .then(if (overlay != null) Modifier.clearAndSetSemantics {} else Modifier)
                    .padding(horizontal = if (compact) 12.dp else 24.dp, vertical = if (compact) 6.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                StatusBar(
                    state,
                    showSignIn = voiceBridge != null && !telemetry.authConnected,
                    onSignIn = openVoiceSettings,
                    onOpenSettings = {
                        page = SettingsPage.DISPLAY
                        overlay = Overlay.SETTINGS
                    },
                    compact = compact,
                )
                CompositionLocalProvider(LocalWorldsCovered provides (overlay != null)) {
                    Stage(
                        state,
                        onSend = send,
                        onPark = park,
                        onOpenLauncher = { overlay = Overlay.LAUNCHER },
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                }
                if (state.windows.isNotEmpty() && !(compact && telemetry.hasCaption())) {
                    when (state.mode) {
                        AuraMode.IMAX_CINEMA -> WatchBar(state, send)
                        AuraMode.HYPER_GAMING -> PlayBar(state, controllerName, send)
                        else -> Unit
                    }
                }
                if (voiceBridge != null && (state.voice.spatialCaptions || telemetry.state == VoiceState.ERROR)) {
                    CaptionBar(telemetry, onSignIn = openVoiceSettings)
                }
                SpatialDock(
                    mode = state.mode,
                    telemetry = telemetry.takeIf { voiceBridge != null },
                    onOpenLauncher = { overlay = Overlay.LAUNCHER },
                    onOpenWheel = { overlay = Overlay.WHEEL },
                    onOpenSettings = { overlay = Overlay.SETTINGS },
                    onVoiceTap = onVoiceTap,
                    onSend = send,
                    compact = compact,
                )
            }

            // After the world's own, so that back closes what is on top first.
            BackHandler(enabled = overlay != null) { overlay = null }
            OverlayHost(overlay, onDismiss = { overlay = null }) { current ->
                when (current) {
                    Overlay.LAUNCHER -> Sheet { AppLauncher(installedApps, { overlay = null }, send) }
                    Overlay.SETTINGS -> Sheet {
                        SettingsSheet(
                            state, page, { page = it }, send, { overlay = null }, onExit,
                            voicePanel = voicePanel,
                            onDeleteSpace = { name ->
                                scope.launch {
                                    val result = bus.deleteSnapshot(name)
                                    feedback = Feedback(result.summary, problem = !result.success)
                                }
                            },
                        )
                    }
                    Overlay.WHEEL -> PalmRadialMenu(state, { overlay = null }, send)
                }
            }

            AnimatedVisibility(
                visible = feedback != null,
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(180)),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = if (compact) 12.dp else 76.dp),
            ) {
                // Keeps the last message on screen while it fades.
                val shown = remember { feedback }
                (feedback ?: shown)?.let { Toast(it) }
            }
        }
    }
}

@Composable
private fun RoomGlow() {
    val primary = Aura.colors.primary
    Canvas(Modifier.fillMaxSize()) {
        drawRect(
            Brush.radialGradient(
                listOf(primary.copy(alpha = 0.24f), Color.Transparent),
                center = Offset(size.width / 2f, size.height * 0.45f),
                radius = size.maxDimension * 0.62f,
            ),
        )
    }
}

@Composable
private fun OverlayHost(overlay: Overlay?, onDismiss: () -> Unit, content: @Composable (Overlay) -> Unit) {
    AnimatedContent(
        overlay,
        transitionSpec = {
            (fadeIn(tween(160)) + scaleIn(tween(200), initialScale = 0.97f)) togetherWith
                (fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.98f))
        },
        label = "overlay",
    ) { current ->
        if (current == null) return@AnimatedContent
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.72f))
                .pointerInput(Unit) { detectTapGestures { onDismiss() } }
                .testTag("scrim"),
            contentAlignment = Alignment.Center,
        ) { content(current) }
    }
}

@Composable
private fun Sheet(content: @Composable () -> Unit) {
    AuraPanel(
        Modifier
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .widthIn(max = 1000.dp)
            .heightIn(max = 680.dp)
            .fillMaxSize()
            // Taps on the sheet itself must not reach the scrim.
            .pointerInput(Unit) { detectTapGestures { } },
        shape = RoundedCornerShape(28.dp),
    ) { content() }
}

@Composable
private fun Stage(
    state: AuraWorkspaceState,
    onSend: (AuraCommand) -> Unit,
    onPark: (String) -> Unit,
    onOpenLauncher: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.testTag("stage"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Decided before measuring, so the shelf and the stage never fight over height.
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val width = maxWidth.value
            val plan = remember(state.windows, state.focusedWindowId, state.mode, width, maxHeight) {
                StageLayout.plan(state.windows, state.focusedWindowId, state.mode, width, maxHeight.value)
            }
            val density = LocalDensity.current.density

            if (plan.hero == null) {
                EmptyStage(
                    hasParked = state.windows.isNotEmpty(),
                    savedSpaces = state.snapshotNames,
                    onOpenSpace = { onSend(LoadWorkspaceSnapshotCommand(it)) },
                    onOpenLauncher = onOpenLauncher,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            plan.placed.forEach { placed ->
                key(placed.window.id) {
                    PlacedWindow(placed, plan, state, density, width, onSend, onPark)
                }
            }
            plan.placed.firstOrNull { it.side == StagePlan.Side.CENTER }?.let { hero ->
                if (state.mode == AuraMode.HYPER_GAMING) {
                    if (state.gaming.crosshairHud) {
                        CrosshairOverlay(
                            Modifier.zIndex(3f).offset(hero.bounds.center.x.dp - 22.dp, hero.bounds.center.y.dp - 22.dp),
                        )
                    }
                    if (state.gaming.fpsOverlay) {
                        FrameRateBadge(Modifier.zIndex(3f).offset(hero.bounds.left.dp + 14.dp, hero.bounds.top.dp + 70.dp))
                    }
                }
            }
            if (plan.shelf.isNotEmpty()) {
                Shelf(plan.shelf, { onSend(FocusWindowCommand(windowId = it)) }, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

@Composable
private fun PlacedWindow(
    placed: StagePlan.Placed,
    plan: StagePlan,
    state: AuraWorkspaceState,
    density: Float,
    stageWidth: Float,
    onSend: (AuraCommand) -> Unit,
    onPark: (String) -> Unit,
) {
    val window = placed.window
    val settle = spring<androidx.compose.ui.unit.Dp>(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)
    val x by animateDpAsState(placed.bounds.left.dp, settle, label = "x")
    val y by animateDpAsState(placed.bounds.top.dp, settle, label = "y")
    val w by animateDpAsState(placed.bounds.width.dp, settle, label = "w")
    val h by animateDpAsState(placed.bounds.height.dp, settle, label = "h")
    val actions = object : WindowActions {
        override fun focus() = onSend(FocusWindowCommand(windowId = window.id))
        override fun park() = onPark(window.id)
        override fun close() = onSend(CloseAppCommand(windowId = window.id))
        override fun curve(degrees: Float) = onSend(MoveResizeWindowCommand(window.id, curveDeg = degrees))
        override fun scale(factor: Float) = onSend(MoveResizeWindowCommand(window.id, scale = factor))
        override fun anchor(mode: AnchorMode) = onSend(PinWindowCommand(window.id, mode))
        override fun drop(offset: Offset) {
            val center = placed.bounds.center + offset / density
            when (val drop = StageLayout.drop(plan, window.id, center, stageWidth, plan.contentHeight)) {
                StageDrop.Stay -> Unit
                StageDrop.Focus -> focus()
                is StageDrop.Move -> onSend(MoveResizeWindowCommand(window.id, x = drop.x, y = drop.y))
            }
        }
    }
    val hero = placed.side == StagePlan.Side.CENTER
    val base = Modifier.offset(x, y).size(w, h).zIndex(if (hero) 2f else 1f)
    if (hero) {
        FocusedWindowFrame(window, actions, base) { FocusedWindowContent(window, state, onSend) }
    } else {
        // Side windows turn toward you by the room's curve.
        val turn = state.layoutCurvatureDeg.coerceIn(0f, 60f) / 4f * if (placed.side == StagePlan.Side.LEFT) 1f else -1f
        SideWindowFrame(
            window, actions,
            base.graphicsLayer {
                rotationY = turn
                cameraDistance = 14f * density
            },
        ) { SideWindowContent(window) }
    }
}

/** Open windows that are not on the stage, one tap from coming back. */
@Composable
private fun Shelf(windows: List<SpatialWindow>, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val scroll = rememberLazyListState()
    LazyRow(
        modifier.testTag("shelf").horizontalFades(scroll),
        state = scroll,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(windows, key = { it.id }) { window ->
            Row(
                Modifier
                    .heightIn(min = Aura.MinTarget)
                    .auraClickable(label = "Bring forward") { onOpen(window.id) }
                    .background(AuraPalette.Raised)
                    .padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(window.kind.icon, contentDescription = null, tint = AuraPalette.TextMuted, modifier = Modifier.size(18.dp))
                Text(window.displayTitle, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
                if (window.minimized) Text("Parked", style = MaterialTheme.typography.labelSmall, color = AuraPalette.TextMuted)
            }
        }
    }
}

@Composable
private fun EmptyStage(
    hasParked: Boolean,
    savedSpaces: List<String>,
    onOpenSpace: (String) -> Unit,
    onOpenLauncher: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Parked windows are still in use. Offer to replace the room only when it is empty.
    val recent = if (hasParked) emptyList() else savedSpaces.take(3)
    Column(
        modifier.widthIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            when {
                hasParked -> "Everything is parked"
                recent.isNotEmpty() -> "Recent spaces"
                else -> "Your room is clear"
            },
            style = MaterialTheme.typography.displaySmall,
            textAlign = TextAlign.Center,
        )
        Text(
            when {
                hasParked -> "Pick something from the shelf below, or open something new."
                savedSpaces.size > recent.size -> "Find all your saved layouts in Settings → Your space."
                recent.isNotEmpty() -> "Reopen a saved layout or start with something new."
                else -> "Open an app, a site or a world. You can also say “Open Solar”."
            },
            style = MaterialTheme.typography.bodyLarge,
            color = AuraPalette.TextSecondary,
            textAlign = TextAlign.Center,
        )
        recent.forEach { name ->
            AuraButton("Open $name", { onOpenSpace(name) }, Modifier.fillMaxWidth(), AuraIcons.Bookmark)
        }
        AuraButton("Open something", onOpenLauncher, Modifier.padding(top = 8.dp), AuraIcons.Apps, AuraButtonStyle.PRIMARY)
    }
}

internal fun VoiceTelemetry.hasCaption(): Boolean =
    state == VoiceState.LISTENING || assistantCaption.isNotBlank() || partialTranscript.isNotBlank()

/** What was heard and what is being said, with the spoken word lit up. */
@Composable
private fun CaptionBar(telemetry: VoiceTelemetry, onSignIn: () -> Unit, modifier: Modifier = Modifier) {
    AnimatedVisibility(telemetry.hasCaption(), modifier, enter = fadeIn(tween(120)), exit = fadeOut(tween(160))) {
        val heard = telemetry.partialTranscript
        val said = telemetry.assistantCaption
        val problem = telemetry.state == VoiceState.ERROR
        AuraPanel(
            Modifier.widthIn(max = 860.dp).testTag("captions").semantics { liveRegion = LiveRegionMode.Polite },
            rim = if (problem) AuraPalette.Amber else Aura.colors.rim,
        ) {
            Row(
                Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (heard.isNotBlank()) {
                        Text(
                            heard,
                            style = if (said.isBlank()) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                            color = if (said.isBlank()) AuraPalette.TextPrimary else AuraPalette.TextMuted,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.StartEllipsis,
                        )
                    }
                    if (said.isNotBlank()) {
                        Text(
                            highlightCaption(said, telemetry.activeWordIndex, Aura.colors.primary),
                            style = MaterialTheme.typography.bodyLarge,
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (heard.isBlank() && said.isBlank()) {
                        Text("${telemetry.state.label()}…", style = MaterialTheme.typography.bodyLarge, color = AuraPalette.TextSecondary)
                    }
                }
                if (problem && !telemetry.authConnected) AuraButton("Sign in", onSignIn, icon = AuraIcons.User)
            }
        }
    }
}

@Composable
private fun Toast(feedback: Feedback) {
    AuraPanel(
        Modifier.widthIn(max = 620.dp).testTag("toast").semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(16.dp),
        rim = if (feedback.problem) AuraPalette.Amber else Aura.colors.rim,
    ) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (feedback.problem) AuraIcons.Alert else AuraIcons.Check, contentDescription = null, modifier = Modifier.size(20.dp),
                tint = if (feedback.problem) AuraPalette.Amber else AuraPalette.Success,
            )
            Text(feedback.message, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}
