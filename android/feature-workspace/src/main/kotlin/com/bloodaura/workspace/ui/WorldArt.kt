package com.bloodaura.workspace.ui

import android.content.res.Resources
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AuraThemePreset
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.ui.AuraPalette
import com.bloodaura.workspace.R
import kotlinx.coroutines.CancellationException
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
 * Decoded world pictures shared by the launcher and every world window. These are fixed nodpi
 * assets, so cache them by resource and cap the retained decoded pixels instead of decoding on the
 * UI thread for every new composition or retaining all twelve forever.
 */
internal object WorldPictureCache {
    const val MaxBytes = 6 * 1024 * 1024

    private val cache = object : LruCache<Int, ImageBitmap>(MaxBytes) {
        override fun sizeOf(key: Int, value: ImageBitmap): Int = value.width * value.height * 4
    }

    fun get(picture: Int): ImageBitmap? = cache.get(picture)

    fun put(picture: Int, bitmap: ImageBitmap) {
        cache.put(picture, bitmap)
    }

    fun clear() {
        cache.evictAll()
    }
}

// A single lane keeps concurrent launcher cards from decoding the same image
// and prevents a page of thumbnails from competing with every render thread.
private val pictureDecoder = Dispatchers.IO.limitedParallelism(1)

internal suspend fun loadWorldPicture(
    resources: Resources,
    @DrawableRes picture: Int,
    decode: (Resources, Int) -> ImageBitmap? = ::decodeWorldPicture,
): ImageBitmap? {
    WorldPictureCache.get(picture)?.let { return it }
    return withContext(pictureDecoder) {
        WorldPictureCache.get(picture) ?: decodeSafely(resources, picture, decode)?.also {
            WorldPictureCache.put(picture, it)
        }
    }
}

private fun decodeSafely(
    resources: Resources,
    @DrawableRes picture: Int,
    decode: (Resources, Int) -> ImageBitmap?,
): ImageBitmap? = try {
    decode(resources, picture)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

private fun decodeWorldPicture(resources: Resources, @DrawableRes picture: Int): ImageBitmap? =
    (resources.getDrawable(picture, null) as? BitmapDrawable)?.bitmap?.asImageBitmap()

/**
 * A picture taken inside the world by the app's own renderer (`tools/android-world-pictures.mjs`), or a
 * plain glow for a world the app doesn't have.
 */
@Composable
fun WorldArt(worldId: String, modifier: Modifier = Modifier) {
    val picture = Pictures[BloodXrCatalog.included(worldId)?.id]
    if (picture != null) {
        WorldPicture(worldId, picture, modifier)
        return
    }
    WorldGlow(worldId, modifier)
}

@Composable
private fun WorldPicture(worldId: String, @DrawableRes picture: Int, modifier: Modifier) {
    val resources = LocalContext.current.resources
    var image by remember(picture, resources) { mutableStateOf(WorldPictureCache.get(picture)) }
    var failed by remember(picture, resources) { mutableStateOf(false) }
    LaunchedEffect(picture, resources) {
        if (image != null) return@LaunchedEffect
        val loaded = loadWorldPicture(resources, picture)
        if (loaded != null) image = loaded else failed = true
    }
    val loaded = image
    when {
        loaded != null -> Image(
            loaded,
            contentDescription = null,
            modifier = modifier.background(Color.Black),
            contentScale = ContentScale.Crop,
        )
        failed -> WorldGlow(worldId, modifier)
        else -> Box(modifier.background(Color.Black))
    }
}

@Composable
private fun WorldGlow(worldId: String, modifier: Modifier) {
    val tint = remember(worldId) {
        Color(AuraThemePreset.hexToArgb(BloodXrCatalog.byId(worldId)?.accentHex ?: "#FF3B5C"))
    }
    val backdrop = remember(tint) {
        Brush.verticalGradient(listOf(Color(0xFF0E0709), lerp(Color(0xFF1A0E12), tint, 0.34f)))
    }
    Canvas(modifier.clipToBounds()) {
        drawRect(backdrop)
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
    var bitmap by remember(target, source) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(target, source) {
        bitmap = withContext(Dispatchers.IO) {
            try {
                source(target)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
    val shape = remember(size) { RoundedCornerShape(size * 0.26f) }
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
