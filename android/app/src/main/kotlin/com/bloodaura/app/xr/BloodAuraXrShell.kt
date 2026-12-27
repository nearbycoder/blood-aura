package com.bloodaura.app.xr

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.xr.compose.spatial.Subspace
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.layout.SubspaceModifier
import androidx.xr.compose.subspace.layout.height
import androidx.xr.compose.subspace.layout.movable
import androidx.xr.compose.subspace.layout.resizable
import androidx.xr.compose.subspace.layout.width

/**
 * Hosts the Blood Aura composable inside a Jetpack Compose for XR spatial panel:
 * a movable, resizable 1280×800 dp additive-optics surface floating in space.
 *
 * When running on a non-XR device (emulator / preview) the same content renders
 * as a full-screen 2D canvas so the workspace remains testable.
 */
@Composable
fun BloodAuraXrShell(
    useXr: Boolean,
    content: @Composable () -> Unit,
) {
    if (!useXr) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            content()
        }
        return
    }
    Subspace {
        SpatialPanel(
            SubspaceModifier
                .width(1280.dp)
                .height(800.dp)
                .movable()
                .resizable(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
            ) {
                content()
            }
        }
    }
}
