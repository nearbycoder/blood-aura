package com.bloodaura.workspace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.XrBackdrop
import com.bloodaura.ui.Aura
import com.bloodaura.ui.AuraButton
import com.bloodaura.ui.AuraButtonStyle
import com.bloodaura.ui.AuraIconButton
import com.bloodaura.ui.AuraIconTile
import com.bloodaura.ui.AuraIcons
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraSelectablePill
import com.bloodaura.ui.AuraToggle
import kotlin.math.roundToInt

/** The picture shown on a window that is not in focus. */
@Composable
fun SideWindowContent(window: SpatialWindow) {
    val world = window.worldId
    if (window.kind == WindowKind.BLOOD_XR_WORLD && world != null) {
        WorldArt(world, Modifier.fillMaxSize())
        return
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { WindowMark(window, 56) }
}

@Composable
fun FocusedWindowContent(window: SpatialWindow, state: AuraWorkspaceState, onSend: (AuraCommand) -> Unit) {
    when (window.kind) {
        WindowKind.ANDROID_APP -> Centered {
            WindowMark(window, 88)
            Heading(window.displayTitle, "Runs in its own window. This spot keeps its place in your room.")
        }
        WindowKind.WEB_PANEL -> Centered {
            WindowMark(window, 88)
            Heading(window.displayTitle, siteName(window.target))
        }
        WindowKind.DP_IN_STREAM -> CableContent(state, onSend)
        WindowKind.BLOOD_XR_WORLD -> WorldContent(window, state, onSend)
        WindowKind.MEDIA_PLAYER -> PlayerContent(window, state, onSend)
    }
}

@Composable
private fun WindowMark(window: SpatialWindow, size: Int) {
    if (LocalTight.current) return
    when (window.kind) {
        WindowKind.ANDROID_APP, WindowKind.WEB_PANEL -> AppIcon(window.target, window.displayTitle, size.dp)
        else -> AuraIconTile(window.kind.icon, Aura.colors.primary, size.dp)
    }
}

/** True inside a window too short for artwork, such as a phone held sideways. */
private val LocalTight = compositionLocalOf { false }
private val TightHeight = 220.dp

@Composable
private fun Centered(content: @Composable ColumnScope.() -> Unit) {
    // Scrolls only when a short window or large text leaves no room.
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val tight = maxHeight < TightHeight
        CompositionLocalProvider(LocalTight provides tight) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(if (tight) 8.dp else 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (tight) 8.dp else 20.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun Heading(title: String, detail: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (LocalTight.current) 0.dp else 6.dp)) {
        Text(
            title,
            style = if (LocalTight.current) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            maxLines = if (LocalTight.current) 1 else 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            detail,
            style = MaterialTheme.typography.bodyMedium,
            color = AuraPalette.TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 440.dp),
        )
    }
}

@Composable
private fun CableContent(state: AuraWorkspaceState, onSend: (AuraCommand) -> Unit) {
    val hardware = state.hardware
    Centered {
        if (!LocalTight.current) AuraIconTile(AuraIcons.Cable, if (hardware.dpInConnected) AuraPalette.Success else Aura.colors.primary, 88.dp)
        if (!hardware.dpInConnected) {
            Heading("Plug something in", "Connect a Steam Deck, Switch 2, PS5 or laptop to the puck’s USB-C port and its picture appears here.")
        } else {
            Heading(
                hardware.dpInSourceName ?: "Connected",
                "${hardware.refreshRateHz} Hz, about ${hardware.dpInLatencyMs.roundToInt()} ms behind the source",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (hardware.refreshRateHz != 120) {
                    AuraButton("Switch to 120 Hz", { onSend(SetRefreshRateCommand(120)) }, icon = AuraIcons.Pulse)
                }
                AuraToggle(
                    "Low latency", state.gaming.lowLatencyMode,
                    { onSend(GamingProfileCommand(lowLatencyMode = it)) }, icon = AuraIcons.Bolt,
                )
            }
        }
    }
}

@Composable
private fun WorldContent(window: SpatialWindow, state: AuraWorkspaceState, onSend: (AuraCommand) -> Unit) {
    val id = window.worldId ?: window.target
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tight = maxHeight < TightHeight
        val drawn = LocalWorldsDrawn.current
        WorldArt(id, Modifier.fillMaxSize())
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(0f to Color.Transparent, 0.35f to Color(0xD9100A0C), 1f to Color(0xFF100A0C)))
                .padding(start = if (tight) 16.dp else 24.dp, end = if (tight) 16.dp else 24.dp, top = if (tight) 24.dp else 56.dp, bottom = if (tight) 10.dp else 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                // The title bar already names it when there is no room to say it twice.
                if (tight) { if (drawn) Spacer(Modifier.weight(1f)) } else Column(Modifier.weight(1f)) {
                    Text(window.displayTitle, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        BloodXrCatalog.byId(id)?.subtitle ?: "A Blood XR world",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AuraPalette.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (drawn) AuraButton(
                    "Step inside",
                    { onSend(LaunchBloodXrWorldCommand(id, immersive = true)) },
                    icon = AuraIcons.Expand,
                    style = AuraButtonStyle.PRIMARY,
                )
            }
            if (!drawn) Text(
                "This is a picture of the world. Showing it in 3D isn’t ready in this version.",
                style = MaterialTheme.typography.bodyMedium,
                color = AuraPalette.TextSecondary,
            )
            if (drawn && !tight) Row(
                Modifier.fillMaxWidth().horizontalScrollable(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Backdrop", style = MaterialTheme.typography.titleSmall)
                XrBackdrop.entries.forEach { backdrop ->
                    AuraSelectablePill(
                        backdrop.label, state.xrScene.backdrop == backdrop, Aura.colors.primary,
                    ) { onSend(MutateXrSceneCommand(backdrop = backdrop)) }
                }
                AuraToggle("Particles", state.xrScene.ambientParticles, { onSend(MutateXrSceneCommand(ambientParticles = it)) })
            }
        }
    }
}

@Composable
private fun PlayerContent(window: SpatialWindow, state: AuraWorkspaceState, onSend: (AuraCommand) -> Unit) {
    val media = state.media
    Centered {
        WindowMark(window, 88)
        Heading(
            media.nowPlayingTitle ?: window.displayTitle,
            when {
                media.positionSec > 0 -> "${if (media.isPlaying) "Playing" else "Paused"} at ${formatPlaybackClock(media.positionSec)}"
                media.isPlaying -> "Playing"
                else -> "Paused"
            },
        )
        if (state.mode != com.bloodaura.core.protocol.AuraMode.IMAX_CINEMA) TransportControls(state, onSend)
    }
}

/** Previous, back, play, forward, next. Shared by the player and the Watch bar. */
@Composable
fun TransportControls(state: AuraWorkspaceState, onSend: (AuraCommand) -> Unit, modifier: Modifier = Modifier) {
    fun media(action: MediaAction, seconds: Float? = null) = onSend(MediaControlCommand(action, seconds))
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        AuraIconButton(AuraIcons.Previous, "Previous", { media(MediaAction.PREVIOUS) })
        AuraIconButton(AuraIcons.Back10, "Back 10 seconds", { media(MediaAction.SEEK_BACK, 10f) })
        AuraIconButton(
            if (state.media.isPlaying) AuraIcons.Pause else AuraIcons.Play,
            if (state.media.isPlaying) "Pause" else "Play",
            { media(MediaAction.TOGGLE) },
            tint = Color.Black,
            fill = Aura.colors.primary,
            size = 56.dp,
        )
        AuraIconButton(AuraIcons.Forward10, "Forward 10 seconds", { media(MediaAction.SEEK_FORWARD, 10f) })
        AuraIconButton(AuraIcons.Next, "Next", { media(MediaAction.NEXT) })
    }
}

fun formatPlaybackClock(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    val hours = total / 3600
    val minutes = total % 3600 / 60
    val secs = (total % 60).toString().padStart(2, '0')
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$secs" else "$minutes:$secs"
}
