package com.bloodaura.workspace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowLod
import com.bloodaura.workspace.ui.theme.AuraGlassSurface
import com.bloodaura.workspace.ui.theme.AuraPalette
import com.bloodaura.workspace.ui.theme.accentColor
import com.bloodaura.workspace.ui.theme.primaryColor
import kotlin.math.roundToInt

/** Meters of world movement per pixel dragged on a window's chrome bar. */
private const val METERS_PER_DRAG_PX = 0.0028f

fun WindowKind.glyph(): String = when (this) {
    WindowKind.ANDROID_APP -> "▣"
    WindowKind.WEB_PANEL -> "◎"
    WindowKind.DP_IN_STREAM -> "⚡"
    WindowKind.BLOOD_XR_WORLD -> "◈"
    WindowKind.MEDIA_PLAYER -> "▶"
}

fun AnchorMode.glyph(): String = when (this) {
    AnchorMode.WORLD_6DOF -> "⬡"
    AnchorMode.BODY_FOLLOW -> "◉"
    AnchorMode.HEAD_HUD -> "▤"
}

fun anchorLabel(mode: AnchorMode): String = when (mode) {
    AnchorMode.WORLD_6DOF -> "WORLD 6DoF"
    AnchorMode.BODY_FOLLOW -> "BODY FOLLOW"
    AnchorMode.HEAD_HUD -> "HEAD HUD"
}

/**
 * Luminous additive-glass window frame:
 *  - drag bar: pinch + drag to reposition panel in 6DoF space
 *  - curve slider: two-hand twist / drag to bend screen curvature live
 *  - 6DoF pin toggle: cycles WORLD_6DOF → BODY_FOLLOW → HEAD_HUD
 *  - audio-focus button, minimize-to-dock and close
 */
@Composable
fun SpatialWindowChrome(
    window: SpatialWindow,
    state: AuraWorkspaceState,
    compact: Boolean,
    onFocus: () -> Unit,
    onMove: (xMeters: Float, yMeters: Float) -> Unit,
    onCurveChange: (curveDeg: Float) -> Unit,
    onPinCycle: () -> Unit,
    onMinimize: () -> Unit,
    onClose: () -> Unit,
    onAudioFocus: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val theme = state.theme
    val accent = theme.primaryColor()
    val accentSecondary = theme.accentColor()
    val focused = window.id == state.focusedWindowId
    var dragOffset by remember(window.id) { mutableStateOf(Offset.Zero) }
    val latestOnMove by rememberUpdatedState(onMove)
    val latestOnFocus by rememberUpdatedState(onFocus)
    val latestPose by rememberUpdatedState(window.pose)
    var curveDraft by remember(window.id) { mutableStateOf(window.pose.curveDeg) }
    LaunchedEffect(window.pose.curveDeg) { curveDraft = window.pose.curveDeg }

    AuraGlassSurface(
        modifier = modifier
            .graphicsLayer {
                translationX = dragOffset.x
                translationY = dragOffset.y
            },
        accent = if (focused) accent else accent.copy(alpha = 0.75f),
        glow = if (focused) theme.borderGlow else theme.borderGlow * 0.55f,
        opacity = theme.panelOpacity,
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .background(
                        accent.copy(alpha = if (focused) 0.16f else 0.08f),
                        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
                    )
                    .pointerInput(window.id) {
                        detectDragGestures(
                            onDragStart = {
                                dragOffset = Offset.Zero
                                latestOnFocus()
                            },
                            onDragEnd = {
                                if (dragOffset != Offset.Zero) {
                                    latestOnMove(
                                        latestPose.x + dragOffset.x * METERS_PER_DRAG_PX,
                                        latestPose.y - dragOffset.y * METERS_PER_DRAG_PX,
                                    )
                                    dragOffset = Offset.Zero
                                }
                            },
                            onDragCancel = { dragOffset = Offset.Zero },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffset += amount
                            },
                        )
                    }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = window.kind.glyph(),
                    color = accent,
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = window.title,
                    color = AuraPalette.TextPrimary,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (window.anchorMode != AnchorMode.WORLD_6DOF && !compact) {
                    WindowChromeTag(
                        text = "${window.anchorMode.glyph()} ${window.anchorMode.name.replace('_', ' ')}",
                        color = accentSecondary,
                    )
                    Spacer(Modifier.width(4.dp))
                }
                if (window.lod == WindowLod.REDUCED) {
                    WindowChromeTag(text = "LOD 60", color = AuraPalette.Amber)
                    Spacer(Modifier.width(4.dp))
                }
                if (window.lod == WindowLod.HIBERNATED) {
                    WindowChromeTag(text = "PARKED", color = AuraPalette.TextMuted)
                    Spacer(Modifier.width(4.dp))
                }
                ChromeGlyphButton(
                    glyph = "♪",
                    active = window.audioFocus,
                    accent = accentSecondary,
                    onClick = onAudioFocus,
                )
                Spacer(Modifier.width(2.dp))
                ChromeGlyphButton(
                    glyph = window.anchorMode.glyph(),
                    active = window.pinned,
                    accent = accentSecondary,
                    onClick = onPinCycle,
                )
                Spacer(Modifier.width(2.dp))
                ChromeGlyphButton(glyph = "–", active = false, accent = accentSecondary, onClick = onMinimize)
                Spacer(Modifier.width(2.dp))
                ChromeGlyphButton(glyph = "✕", active = false, accent = accent, onClick = onClose)
            }

            if (!compact) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "CURVE ${curveDraft.roundToInt()}°",
                        style = MaterialTheme.typography.labelSmall,
                        color = AuraPalette.TextSecondary,
                    )
                    Slider(
                        value = curveDraft,
                        onValueChange = { curveDraft = it },
                        onValueChangeFinished = { onCurveChange(curveDraft) },
                        valueRange = 0f..60f,
                        colors = SliderDefaults.colors(
                            thumbColor = accent,
                            activeTrackColor = accent,
                            inactiveTrackColor = accent.copy(alpha = 0.22f),
                        ),
                        modifier = Modifier.weight(1f).height(26.dp),
                    )
                    Text(
                        text = "${anchorLabel(window.anchorMode)} · ${window.pose.distanceMeters.let { "%.1f".format(it) }}m",
                        style = MaterialTheme.typography.labelSmall,
                        color = AuraPalette.TextMuted,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(if (compact) 8.dp else 12.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
fun WindowChromeTag(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 5.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
fun ChromeGlyphButton(
    glyph: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tint = if (active) accent else AuraPalette.TextSecondary
    Box(
        modifier = modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(if (active) accent.copy(alpha = 0.18f) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = glyph,
            style = MaterialTheme.typography.labelMedium,
            color = tint,
        )
    }
}
