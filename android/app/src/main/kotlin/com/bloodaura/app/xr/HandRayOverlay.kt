package com.bloodaura.app.xr

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.xr.compose.subspace.layout.InteractionPolicy
import androidx.xr.compose.subspace.layout.SpatialInputEvent
import androidx.xr.scenecore.InputEvent.Action
import androidx.xr.scenecore.InputEvent.Pointer
import androidx.xr.scenecore.InputEvent.Source
import com.bloodaura.ui.AuraPalette

/** Observe hand-ray hits without taking over the panel's ordinary click and drag events. */
internal class HandRayPolicy : InteractionPolicy {
    override val isEnabled = true
    data class Hit(val offset: Offset, val pressed: Boolean)

    private val pointers = mutableStateMapOf<Pointer, Hit>()
    val hits: Map<Pointer, Hit> get() = pointers

    override fun onInputEvent(event: SpatialInputEvent) {
        if (event.source != Source.HANDS) return
        val pointer = event.pointerType
        val position = event.hitPosition
        val pressed = when (event.action) {
            Action.DOWN, Action.MOVE -> true
            Action.HOVER_ENTER, Action.HOVER_MOVE -> false
            else -> null
        }
        if (pressed == null || position == null || !position.x.isFinite() || !position.y.isFinite()) {
            pointers.remove(pointer)
            return
        }
        // Jetpack XR already localized the hit to this movable panel, in pixels.
        // Its origin is at the center and Y points up. Compose canvas Y points down.
        pointers[pointer] = Hit(Offset(position.x, -position.y), pressed)
    }
}

/** Read the moving points during drawing so hand motion never recomposes the workspace. */
@Composable
internal fun HandRayOverlay(policy: HandRayPolicy) {
    Canvas(Modifier.fillMaxSize()) {
        policy.hits.forEach { (pointer, hit) ->
            val point = center + hit.offset
            if (point.x !in 0f..size.width || point.y !in 0f..size.height) return@forEach
            val tint = if (pointer == Pointer.LEFT) AuraPalette.PrismCyan else AuraPalette.Crimson
            val radius = if (hit.pressed) 9.dp.toPx() else 14.dp.toPx()
            drawCircle(Color.Black.copy(alpha = .65f), radius, point, style = Stroke(4.dp.toPx()))
            drawCircle(tint, radius, point, style = Stroke(2.dp.toPx()))
            drawCircle(Color.White, if (hit.pressed) 4.dp.toPx() else 2.dp.toPx(), point)
        }
    }
}
