package com.bloodaura.workspace.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.ui.AuraIcons
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraPanel
import com.bloodaura.ui.AuraSlider
import com.bloodaura.ui.AuraToggle
import kotlin.math.roundToInt

/** Scrolls sideways and fades out whichever edge has more behind it. */
internal fun Modifier.horizontalScrollable(): Modifier = composed {
    val scroll = rememberScrollState()
    horizontalFades(scroll).horizontalScroll(scroll)
}

internal fun Modifier.horizontalFades(scroll: ScrollableState): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val fade = 40.dp.toPx().coerceAtMost(size.width / 4)
            val left = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), 0f, fade)
            val right = Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - fade, size.width)
            onDrawWithContent {
                drawContent()
                if (scroll.canScrollBackward) drawRect(left, blendMode = BlendMode.DstIn)
                if (scroll.canScrollForward) drawRect(right, blendMode = BlendMode.DstIn)
            }
        }

@Composable
private fun Bar(tag: String, modifier: Modifier, content: @Composable () -> Unit) {
    AuraPanel(modifier.testTag(tag)) {
        Row(
            Modifier.horizontalScrollable().padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { content() }
    }
}

@Composable
private fun Divider() = Box(Modifier.width(1.dp).height(28.dp).background(AuraPalette.Line))

/** Playback and screen controls while watching. */
@Composable
fun WatchBar(state: AuraWorkspaceState, onSend: (AuraCommand) -> Unit, modifier: Modifier = Modifier) = Bar("watch-bar", modifier) {
    TransportControls(state, onSend)
    Divider()
    AuraSlider(
        label = "Screen curve",
        value = state.layoutCurvatureDeg,
        range = 0f..60f,
        format = { "${it.roundToInt()}°" },
        onCommit = { onSend(ArrangeWorkspaceCommand(layout = state.layout, curvatureDeg = it)) },
        modifier = Modifier.width(340.dp),
    )
    Divider()
    AuraToggle(
        "Subtitles", state.media.subtitlesEnabled,
        { onSend(MediaControlCommand(MediaAction.TOGGLE_SUBTITLES)) }, icon = AuraIcons.Captions,
    )
    AuraToggle(
        "Room glow", state.media.ambientGlowEnabled,
        { onSend(MediaControlCommand(MediaAction.TOGGLE_AMBIENT_GLOW)) }, icon = AuraIcons.Sun,
    )
}

/**
 * Gaming controls. Only shows what the app actually knows: the controller name
 * comes from Android and the frame rate is measured, never assumed.
 */
@Composable
fun PlayBar(
    state: AuraWorkspaceState,
    controllerName: String?,
    onSend: (AuraCommand) -> Unit,
    modifier: Modifier = Modifier,
) = Bar("play-bar", modifier) {
    val gaming = state.gaming
    AuraToggle(
        "120 Hz", state.hardware.refreshRateHz == 120,
        { onSend(SetRefreshRateCommand(if (it) 120 else 90)) }, icon = AuraIcons.Pulse,
    )
    AuraToggle("Low latency", gaming.lowLatencyMode, { onSend(GamingProfileCommand(lowLatencyMode = it)) }, icon = AuraIcons.Bolt)
    AuraToggle("USB-C input", gaming.dpInEnabled, { onSend(GamingProfileCommand(dpInEnabled = it)) }, icon = AuraIcons.Cable)
    Divider()
    AuraToggle("Crosshair", gaming.crosshairHud, { onSend(GamingProfileCommand(crosshairHud = it)) }, icon = AuraIcons.Crosshair)
    AuraToggle("Frame rate", gaming.fpsOverlay, { onSend(GamingProfileCommand(fpsOverlay = it)) }, icon = AuraIcons.Gauge)
    Divider()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            AuraIcons.Game, contentDescription = null, modifier = Modifier.size(22.dp),
            tint = if (controllerName != null) AuraPalette.Success else AuraPalette.TextMuted,
        )
        Text(controllerName ?: "No controller", style = MaterialTheme.typography.labelMedium, color = AuraPalette.TextSecondary, maxLines = 1)
    }
}

/** Frames actually drawn over the last half second. */
@Composable
fun rememberFrameRate(): State<Int> {
    val fps = remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        var windowStart = 0L
        var frames = 0
        while (true) {
            withInfiniteAnimationFrameNanos { now ->
                if (windowStart == 0L) windowStart = now
                frames++
                val elapsed = now - windowStart
                if (elapsed >= 500_000_000L) {
                    fps.intValue = ((frames - 1) * 1_000_000_000L / elapsed).toInt()
                    windowStart = now
                    frames = 1
                }
            }
        }
    }
    return fps
}

@Composable
fun FrameRateBadge(modifier: Modifier = Modifier) {
    val fps = rememberFrameRate()
    AuraPanel(modifier.testTag("frame-rate"), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
        Text(
            if (fps.value > 0) "${fps.value} fps" else "Measuring",
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
fun CrosshairOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier.size(44.dp).testTag("crosshair")) {
        val c = Offset(size.width / 2, size.height / 2)
        val gap = size.width * 0.16f
        val reach = size.width * 0.5f
        for ((dx, dy) in listOf(1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f)) {
            drawLine(AuraPalette.TextPrimary, Offset(c.x + dx * gap, c.y + dy * gap), Offset(c.x + dx * reach, c.y + dy * reach), 2.dp.toPx())
        }
        drawCircle(AuraPalette.TextPrimary, 1.5.dp.toPx(), c)
    }
}
