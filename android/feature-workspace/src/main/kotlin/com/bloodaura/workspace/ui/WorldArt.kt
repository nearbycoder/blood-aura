package com.bloodaura.workspace.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AuraThemePreset
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.ui.AuraPalette
import com.bloodaura.workspace.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.absoluteValue

private val Pictures = mapOf(
    "blood-aura" to R.drawable.world_blood_aura,
    "aura-solar" to R.drawable.world_aura_solar,
    "aura-zen" to R.drawable.world_aura_zen,
    "aura-pulse" to R.drawable.world_aura_pulse,
    "aura-beats" to R.drawable.world_aura_beats,
    "aura-synth" to R.drawable.world_aura_synth,
    "aura-tabletop" to R.drawable.world_aura_tabletop,
    "aura-whiteboard" to R.drawable.world_aura_whiteboard,
    "aura-studio3d" to R.drawable.world_aura_studio3d,
    "aura-earth" to R.drawable.world_aura_earth,
    "aura-cinema" to R.drawable.world_aura_cinema,
    "aura-cyberdeck" to R.drawable.world_aura_cyberdeck,
)

/**
 * A picture taken inside the world by the app's own renderer (`tools/android-world-pictures.mjs`), or a
 * plain glow for a world the app doesn't have.
 */
@Composable
fun WorldArt(worldId: String, modifier: Modifier = Modifier) {
    val picture = Pictures[BloodXrCatalog.included(worldId)?.id]
    if (picture != null) {
        Image(painterResource(picture), contentDescription = null, modifier = modifier.background(Color.Black), contentScale = ContentScale.Crop)
        return
    }
    val tint = Color(AuraThemePreset.hexToArgb(BloodXrCatalog.byId(worldId)?.accentHex ?: "#FF3B5C"))
    Canvas(modifier.clipToBounds()) {
        drawRect(Brush.verticalGradient(listOf(Color(0xFF0E0709), lerp(Color(0xFF1A0E12), tint, 0.34f))))
        val centre = Offset(size.width / 2, size.height * 0.4f)
        drawCircle(tint.copy(alpha = 0.5f), size.minDimension * 0.24f, centre, style = Stroke(size.minDimension * 0.018f))
        drawCircle(tint, size.minDimension * 0.1f, centre)
    }
}

/** Resolves a package name to its launcher icon. The app module provides the real one. */
val LocalAppIcons = staticCompositionLocalOf<(String) -> ImageBitmap?> { { null } }

private val LetterTints = listOf(
    Color(0xFFFF8A9C), Color(0xFF7CD4FD), Color(0xFFFFD27A), Color(0xFF8CE8C3), Color(0xFFC9B8FF), Color(0xFFFFB08A),
)

/** The app's own icon, or its initial while loading or when there is none. */
@Composable
fun AppIcon(target: String, label: String, size: Dp, modifier: Modifier = Modifier) {
    val source = LocalAppIcons.current
    val bitmap by produceState<ImageBitmap?>(null, target, source) {
        value = withContext(Dispatchers.IO) { runCatching { source(target) }.getOrNull() }
    }
    val shape = RoundedCornerShape(size * 0.26f)
    val loaded = bitmap
    if (loaded != null) {
        Image(loaded, contentDescription = null, modifier = modifier.size(size).clip(shape))
    } else {
        val tint = LetterTints[(label.hashCode() % LetterTints.size).absoluteValue]
        Box(modifier.size(size).clip(shape).background(lerp(AuraPalette.Surface, tint, 0.24f)), contentAlignment = Alignment.Center) {
            Text(
                label.trim().take(1).uppercase().ifEmpty { "?" },
                color = tint,
                style = if (size >= 44.dp) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleSmall,
            )
        }
    }
}
