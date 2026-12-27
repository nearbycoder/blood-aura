package com.bloodaura.workspace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.ui.Aura
import com.bloodaura.ui.AuraIconButton
import com.bloodaura.ui.AuraIcons
import com.bloodaura.ui.AuraPalette
import com.bloodaura.ui.AuraPanel
import com.bloodaura.ui.AuraSegmented
import com.bloodaura.ui.AuraSlider
import com.bloodaura.ui.auraClickable
import kotlin.math.roundToInt

private val FrameShape = RoundedCornerShape(20.dp)

/** Everything a window frame can ask for. */
interface WindowActions {
    fun focus()
    fun park()
    fun close()
    fun curve(degrees: Float)
    fun scale(factor: Float)
    fun anchor(mode: AnchorMode)

    /** The frame was dragged by [offset] pixels and let go. */
    fun drop(offset: Offset)
}

/**
 * The focused window: title bar to drag, an "Adjust" drawer for size, curve and
 * anchoring, park and close.
 */
@Composable
fun FocusedWindowFrame(
    window: SpatialWindow,
    actions: WindowActions,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var adjusting by remember(window.id) { mutableStateOf(false) }
    Frame(window, actions, rim = Aura.colors.primary, modifier = modifier) { dragModifier ->
        Row(
            modifier = dragModifier.fillMaxWidth().height(56.dp).background(AuraPalette.Raised).padding(start = 18.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(window.kind.icon, contentDescription = null, tint = AuraPalette.TextSecondary, modifier = Modifier.size(20.dp))
            Text(
                window.displayTitle,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
            )
            AuraIconButton(
                AuraIcons.Settings,
                if (adjusting) "Hide size and position" else "Adjust size and position",
                onClick = { adjusting = !adjusting },
                fill = if (adjusting) AuraPalette.High else Color.Transparent,
                tint = if (adjusting) AuraPalette.TextPrimary else AuraPalette.TextSecondary,
            )
            AuraIconButton(AuraIcons.Park, "Park ${window.displayTitle}", actions::park)
            AuraIconButton(AuraIcons.Close, "Close ${window.displayTitle}", actions::close)
        }
        if (adjusting) {
            Column(
                Modifier.fillMaxWidth().background(AuraPalette.Raised).padding(start = 18.dp, end = 18.dp, bottom = 12.dp).testTag("adjust"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    AuraSlider(
                        "Size", window.pose.scale, 0.5f..2.5f, { "${(it * 100).roundToInt()}%" }, actions::scale, Modifier.weight(1f),
                    )
                    AuraSlider("Curve", window.pose.curveDeg, 0f..60f, { "${it.roundToInt()}°" }, actions::curve, Modifier.weight(1f))
                }
                AuraSegmented(
                    options = AnchorMode.entries,
                    selected = window.anchorMode,
                    label = { it.plainLabel },
                    onSelect = actions::anchor,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) { content() }
    }
}

/** A window waiting beside the focused one. The whole face brings it forward. */
@Composable
fun SideWindowFrame(
    window: SpatialWindow,
    actions: WindowActions,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Frame(window, actions, rim = AuraPalette.Line, modifier = modifier) { dragModifier ->
        Box(Modifier.fillMaxSize()) {
            Column(
                dragModifier
                    .fillMaxSize()
                    .auraClickable(FrameShape, label = "Bring forward", onClick = actions::focus)
                    .semantics { contentDescription = window.displayTitle },
            ) {
                Box(Modifier.fillMaxWidth().weight(1f)) { content() }
                Row(
                    Modifier.fillMaxWidth().height(48.dp).background(AuraPalette.Raised).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(window.kind.icon, contentDescription = null, tint = AuraPalette.TextMuted, modifier = Modifier.size(18.dp))
                    Text(window.displayTitle, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            AuraIconButton(
                AuraIcons.Close,
                "Close ${window.displayTitle}",
                actions::close,
                modifier = Modifier.align(Alignment.TopEnd),
                tint = AuraPalette.TextPrimary,
            )
        }
    }
}

@Composable
private fun Frame(
    window: SpatialWindow,
    actions: WindowActions,
    rim: Color,
    modifier: Modifier,
    body: @Composable androidx.compose.foundation.layout.ColumnScope.(Modifier) -> Unit,
) {
    var drag by remember(window.id) { mutableStateOf(Offset.Zero) }
    val latest by rememberUpdatedState(actions)
    val dragModifier = Modifier.pointerInput(window.id) {
        detectDragGestures(
            onDragStart = { drag = Offset.Zero },
            onDragEnd = {
                latest.drop(drag)
                drag = Offset.Zero
            },
            onDragCancel = { drag = Offset.Zero },
            onDrag = { change, amount ->
                change.consume()
                drag += amount
            },
        )
    }
    AuraPanel(
        modifier = modifier
            .testTag("window:${window.id}")
            .graphicsLayer {
                translationX = drag.x
                translationY = drag.y
                if (drag != Offset.Zero) {
                    scaleX = 1.02f
                    scaleY = 1.02f
                }
            },
        shape = FrameShape,
        rim = if (drag != Offset.Zero) Aura.colors.primary else rim,
        rimWidth = 2.dp,
    ) {
        Column(Modifier.fillMaxSize()) { body(dragModifier) }
    }
}
