package com.bloodaura.workspace.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.ui.Aura
import com.bloodaura.ui.AuraIcons
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.auraClickable
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Geometry of the wheel, kept apart from drawing so it can be tested. */
object WheelGeometry {
    const val SLICES = 8
    const val HUB = 0.34f
    const val LABEL_RADIUS = 0.68f

    sealed interface Hit {
        data class Slice(val index: Int) : Hit
        data object Hub : Hit
        data object Outside : Hit
    }

    /** Slice 0 is centered on 12 o'clock; indexes run clockwise. */
    fun hit(x: Float, y: Float, diameter: Float): Hit {
        val r = diameter / 2f
        val dx = x - r
        val dy = y - r
        val distance = hypot(dx, dy) / r
        if (distance > 1f) return Hit.Outside
        if (distance < HUB) return Hit.Hub
        val clockwise = (Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())) + 90 + 180.0 / SLICES + 720) % 360
        return Hit.Slice((clockwise / (360.0 / SLICES)).toInt().coerceIn(0, SLICES - 1))
    }

    /** Offset of a slice's label from the center, as a fraction of the radius. */
    fun labelOffset(index: Int): Offset {
        val angle = Math.toRadians(-90 + index * 360.0 / SLICES)
        return Offset(cos(angle).toFloat() * LABEL_RADIUS, sin(angle).toFloat() * LABEL_RADIUS)
    }
}

internal data class WheelSlice(val label: String, val icon: ImageVector, val selected: Boolean, val command: AuraCommand)

internal fun wheelSlices(state: AuraWorkspaceState): List<WheelSlice> {
    val nextTint = (state.hardware.dimmingLevel + 1) % 6
    return AuraMode.entries.map { WheelSlice(it.shortLabel, it.icon, state.mode == it, SwitchModeCommand(it)) } + listOf(
        WheelSlice("Tint: ${dimmingName(nextTint)}", AuraIcons.Lens, false, SetElectrochromicDimmingCommand(level = nextTint)),
        if (state.audio.muted) {
            WheelSlice("Unmute", AuraIcons.Volume, false, AudioControlCommand(mute = false))
        } else {
            WheelSlice("Mute", AuraIcons.VolumeOff, false, AudioControlCommand(mute = true))
        },
        WheelSlice("Recenter", AuraIcons.Recenter, false, RecenterSpaceCommand(includePinned = false)),
    )
}

/** Quick wheel. Opens from the dock or by turning a palm up; every action is one pinch away. */
@Composable
fun PalmRadialMenu(
    state: AuraWorkspaceState,
    onDismiss: () -> Unit,
    onCommand: (AuraCommand) -> Unit,
    modifier: Modifier = Modifier,
) {
    val slices = wheelSlices(state)
    val latestSlices by rememberUpdatedState(slices)
    var hovered by remember { mutableStateOf<Int?>(null) }
    val colors = Aura.colors
    fun choose(index: Int) {
        onCommand(latestSlices[index].command)
        onDismiss()
    }

    BoxWithConstraints(modifier.fillMaxSize().testTag("wheel"), contentAlignment = Alignment.Center) {
        val diameter = min(min(maxWidth, maxHeight) - 24.dp, 460.dp)
        val radius = diameter / 2
        Box(
            Modifier
                .size(diameter)
                .pointerInput(Unit) {
                    detectTapGestures { tap ->
                        when (val hit = WheelGeometry.hit(tap.x, tap.y, size.width.toFloat())) {
                            is WheelGeometry.Hit.Slice -> choose(hit.index)
                            else -> onDismiss()
                        }
                    }
                }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            val at = event.changes.first().position
                            hovered = if (event.type == PointerEventType.Exit) null
                            else (WheelGeometry.hit(at.x, at.y, size.width.toFloat()) as? WheelGeometry.Hit.Slice)?.index
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val ring = size.width * (1f - WheelGeometry.HUB) / 2f
                val inset = ring / 2f
                // Solid backing, so nothing behind shows through the gaps.
                drawCircle(AuraPalette.PureBlack)
                slices.forEachIndexed { index, slice ->
                    drawArc(
                        color = when {
                            slice.selected -> colors.primary
                            hovered == index -> AuraPalette.Line
                            else -> AuraPalette.Raised
                        },
                        startAngle = -90f + index * 45f - 21.6f,
                        sweepAngle = 43.2f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = Size(size.width - ring, size.height - ring),
                        style = Stroke(ring),
                    )
                }
                drawCircle(colors.rim, size.width / 2 - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
            }
            slices.forEachIndexed { index, slice ->
                val at = WheelGeometry.labelOffset(index)
                val ink = if (slice.selected) Color.Black else AuraPalette.TextPrimary
                Column(
                    Modifier
                        .offset(radius * at.x, radius * at.y)
                        .size(radius * 0.46f)
                        .semantics(mergeDescendants = true) {
                            contentDescription = slice.label
                            role = Role.Button
                            selected = slice.selected
                            onClick { choose(index); true }
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                ) {
                    Icon(slice.icon, contentDescription = null, tint = ink, modifier = Modifier.size(28.dp))
                    Text(slice.label, style = MaterialTheme.typography.labelMedium, color = ink, textAlign = TextAlign.Center, maxLines = 2)
                }
            }
            Box(
                Modifier
                    .size(diameter * (WheelGeometry.HUB - 0.03f))
                    .auraClickable(CircleShape, onClick = onDismiss)
                    .background(colors.surface)
                    .semantics { contentDescription = "Close wheel" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(AuraIcons.Close, contentDescription = null, tint = AuraPalette.TextPrimary, modifier = Modifier.size(30.dp))
            }
        }
    }
}
