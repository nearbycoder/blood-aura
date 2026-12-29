package com.bloodaura.workspace.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.xr.WorldStatus
import com.bloodaura.core.xr.WorldView
import com.bloodaura.core.xr.WorldViews
import com.bloodaura.ui.Aura
import com.bloodaura.ui.AuraButton
import com.bloodaura.ui.AuraButtonStyle
import com.bloodaura.ui.AuraIconButton
import com.bloodaura.ui.AuraIcons
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraPanel
import com.bloodaura.ui.AuraToggle
import kotlinx.coroutines.delay

/** Shows Blood XR worlds. Null where they can't be shown, and then nothing offers to. */
val LocalWorldViews = staticCompositionLocalOf<WorldViews?> { null }
internal val LocalWorldsCovered = compositionLocalOf { false }

private val SpatialWindow.world: String get() = worldId ?: target

/** The main stage is the only world whose particles can be switched off. */
private fun hasParticles(worldId: String) = BloodXrCatalog.included(worldId)?.id == "blood-aura"

/** The world to show on the whole display: stepped into, in front, and not already around the person on their glasses. */
fun enteredWorld(state: AuraWorkspaceState, views: WorldViews?, surrounding: String? = null): SpatialWindow? = state.windows.firstOrNull {
    it.id != surrounding && it.kind == WindowKind.BLOOD_XR_WORLD && it.immersive && !it.minimized && it.id == state.focusedWindowId &&
        views?.canShow(it.world) == true
}

/** True while the world in [window] is around the person on their glasses. */
@Composable
private fun surrounds(window: SpatialWindow): Boolean {
    val around = LocalWorldViews.current?.surrounding ?: return false
    val current by around.collectAsState()
    return current == window.id
}

/** One view of the world in [window], or null when this device or this app can't show it. */
@Composable
private fun rememberWorldView(window: SpatialWindow, touchable: Boolean): WorldView? {
    val views = LocalWorldViews.current
    val context = LocalContext.current
    return remember(views, window.id, window.world, touchable) {
        views?.takeIf { it.canShow(window.world) }?.open(context, window.world, window.id, touchable)
    }
}

/** The moving world, with its picture over it until the first frame is there. */
@Composable
private fun LiveWorld(world: WorldView, worldId: String, modifier: Modifier = Modifier, whenStopped: @Composable BoxScope.() -> Unit) {
    val status by world.status.collectAsState()
    Box(modifier) {
        key(world) {
            val covered = LocalWorldsCovered.current
            AndroidView(
                factory = { world.view },
                modifier = Modifier.fillMaxSize().testTag("world"),
                update = { world.setCovered(covered) },
            )
        }
        AnimatedVisibility(status == WorldStatus.STARTING, enter = EnterTransition.None, exit = fadeOut(tween(260))) {
            WorldArt(worldId, Modifier.fillMaxSize())
        }
        if (status == WorldStatus.FAILED) {
            WorldArt(worldId, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Color(0xCC0B0608)), contentAlignment = Alignment.Center) { whenStopped() }
        }
    }
}

@Composable
private fun StoppedMessage(world: WorldView, title: String) {
    Column(
        Modifier.widthIn(max = 420.dp).padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("$title stopped working", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        AuraButton("Start again", world::restart, style = AuraButtonStyle.PRIMARY)
    }
}

/** A world in a window beside the focused one: it moves, but touching it brings the window forward. */
@Composable
internal fun SideWorld(window: SpatialWindow) {
    val world = if (surrounds(window)) null else rememberWorldView(window, touchable = false)
    if (world == null) WorldArt(window.world, Modifier.fillMaxSize())
    else LiveWorld(world, window.world, Modifier.fillMaxSize()) { }
}

/** A world in the focused window, with what can be done with it underneath. */
@Composable
internal fun FocusedWorld(window: SpatialWindow, state: AuraWorkspaceState, onSend: (AuraCommand) -> Unit) {
    val id = window.world
    if (surrounds(window)) {
        SurroundingWorld(window) { onSend(LaunchBloodXrWorldCommand(id, immersive = false)) }
        return
    }
    val world = rememberWorldView(window, touchable = true)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tight = maxHeight < 220.dp
        val roomy = maxWidth >= 560.dp
        if (world == null) {
            AbsentWorld(window, canShowOthers = LocalWorldViews.current != null, tight)
            return@BoxWithConstraints
        }
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                LiveWorld(world, id, Modifier.fillMaxSize()) { StoppedMessage(world, window.displayTitle) }
                if (tight) Row(Modifier.align(Alignment.BottomEnd).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AuraIconButton(AuraIcons.Recenter, "Back to the start", world::recenter, fill = AuraPalette.High)
                    AuraIconButton(AuraIcons.Expand, "Step inside", { onSend(enter(id)) }, fill = AuraPalette.High)
                }
            }
            if (!tight) Row(
                Modifier.fillMaxWidth().background(AuraPalette.Raised).padding(horizontal = 18.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    BloodXrCatalog.included(id)?.subtitle.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = AuraPalette.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (roomy && hasParticles(id)) Particles(state, onSend)
                AuraIconButton(AuraIcons.Recenter, "Back to the start", world::recenter)
                AuraButton("Step inside", { onSend(enter(id)) }, icon = AuraIcons.Expand, style = AuraButtonStyle.PRIMARY)
            }
        }
    }
}

/** What the window says while its world is all around. */
@Composable
private fun SurroundingWorld(window: SpatialWindow, onLeave: () -> Unit) {
    WorldArt(window.world, Modifier.fillMaxSize())
    Column(
        Modifier.fillMaxSize().background(Color(0xCC0B0608)).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Text("You’re inside ${window.displayTitle}", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        AuraButton("Leave", onLeave, icon = AuraIcons.Collapse, style = AuraButtonStyle.PRIMARY)
    }
}

private fun enter(worldId: String) = LaunchBloodXrWorldCommand(worldId, immersive = true)

@Composable
private fun Particles(state: AuraWorkspaceState, onSend: (AuraCommand) -> Unit) {
    AuraToggle("Particles", state.xrScene.ambientParticles, { onSend(MutateXrSceneCommand(ambientParticles = it)) })
}

@Composable
private fun AbsentWorld(window: SpatialWindow, canShowOthers: Boolean, tight: Boolean) {
    WorldArt(window.world, Modifier.fillMaxSize())
    Column(
        Modifier.fillMaxSize().background(Color(0xB30B0608)).padding(if (tight) 12.dp else 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Text(
            if (canShowOthers) "${window.displayTitle} isn’t part of this app" else "This device can’t show 3D worlds",
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        if (canShowOthers) Text(
            "The worlds you can open are in Apps, under Worlds.",
            style = MaterialTheme.typography.bodyMedium,
            color = AuraPalette.TextSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

/** The world on the whole display. Leaving puts it back in its window, still running. */
@Composable
internal fun EnteredWorld(
    window: SpatialWindow,
    state: AuraWorkspaceState,
    onSend: (AuraCommand) -> Unit,
    modifier: Modifier = Modifier,
    voice: @Composable () -> Unit = {},
    captions: @Composable () -> Unit = {},
) {
    val id = window.world
    val world = rememberWorldView(window, touchable = true) ?: return
    val leave = { onSend(LaunchBloodXrWorldCommand(id, immersive = false)) }
    var tilt by rememberSaveable(window.id) { mutableStateOf(false) }
    var hint by rememberSaveable(window.id) { mutableStateOf(true) }
    LaunchedEffect(world, tilt) { world.followTilt(tilt) }
    LaunchedEffect(window.id) {
        delay(HINT_MS)
        hint = false
    }
    BackHandler(onBack = leave)
    BoxWithConstraints(
        modifier.fillMaxSize().background(Color.Black)
            // Nothing in here may reach the shell behind.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .testTag("entered"),
    ) {
        val roomy = maxWidth >= 640.dp
        LiveWorld(world, id, Modifier.fillMaxSize()) { StoppedMessage(world, window.displayTitle) }
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (roomy) AuraButton("Leave", leave, icon = AuraIcons.Collapse)
            else AuraIconButton(AuraIcons.Collapse, "Leave", leave, fill = AuraPalette.High)
            Spacer(Modifier.weight(1f))
            voice()
            if (roomy && hasParticles(id)) AuraPanel { Box(Modifier.padding(horizontal = 14.dp)) { Particles(state, onSend) } }
            if (world.canFollowTilt) AuraIconButton(
                AuraIcons.Tilt, if (tilt) "Stop looking around by turning the device" else "Look around by turning the device", { tilt = !tilt },
                tint = if (tilt) Color.Black else AuraPalette.TextPrimary, fill = if (tilt) Aura.colors.primary else AuraPalette.High,
            )
            AuraIconButton(AuraIcons.Recenter, "Back to the start", world::recenter, fill = AuraPalette.High)
        }
        Column(
            Modifier.align(Alignment.BottomCenter).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AnimatedVisibility(hint, enter = fadeIn(), exit = fadeOut(tween(400))) {
                AuraPanel(Modifier.widthIn(max = 520.dp)) {
                    Text(
                        "Touch things with one finger. Drag with two to look around, pinch to walk.",
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
            captions()
        }
    }
}

private const val HINT_MS = 6000L
