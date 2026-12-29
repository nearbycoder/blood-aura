package com.bloodaura.app.xr

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.compose.spatial.Subspace
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.layout.SubspaceModifier
import androidx.xr.compose.subspace.layout.height
import androidx.xr.compose.subspace.layout.movable
import androidx.xr.compose.subspace.layout.resizable
import androidx.xr.compose.subspace.layout.width

/**
 * Puts the app on a movable, resizable 1280×800 dp panel in space, or straight
 * into its window when the device can't show spatial panels right now: a phone or
 * tablet, Android XR's Home Space, or glasses whose XR session didn't start.
 * `Subspace` draws nothing in those cases, so asking first avoids a blank app.
 */
@Composable
fun BloodAuraXrShell(showHandRays: Boolean = false, content: @Composable () -> Unit) {
    if (!LocalSpatialCapabilities.current.isSpatialUiEnabled) {
        OnBlack(content)
        return
    }
    val rays = rememberHandRayPolicy(showHandRays)
    Subspace {
        SpatialPanel(
            SubspaceModifier
                .width(1280.dp)
                .height(800.dp)
                .movable()
                .resizable(),
            interactionPolicy = rays,
        ) {
            OnBlack {
                content()
                rays?.let { HandRayOverlay(it) }
            }
        }
    }
}

@Composable
internal fun rememberHandRayPolicy(showHandRays: Boolean): HandRayPolicy? {
    var rays by remember { mutableStateOf<HandRayPolicy?>(null) }
    if (showHandRays) {
        LifecycleResumeEffect(Unit) {
            rays = HandRayPolicy()
            onPauseOrDispose { rays = null }
        }
    }
    return if (showHandRays) rays else null
}

@Composable
private fun OnBlack(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        content()
    }
}
