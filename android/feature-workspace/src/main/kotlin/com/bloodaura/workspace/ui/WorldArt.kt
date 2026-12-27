package com.bloodaura.workspace.ui

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bloodaura.core.protocol.AuraThemePreset
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.ui.AuraPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.absoluteValue
import kotlin.math.cos
import kotlin.math.sin

fun worldColor(worldId: String): Color =
    Color(AuraThemePreset.hexToArgb(BloodXrCatalog.byId(worldId)?.accentHex ?: "#FF3B5C"))

/** A small scene per Blood XR world, so they can be told apart at a glance. */
@Composable
fun WorldArt(worldId: String, modifier: Modifier = Modifier) {
    val tint = worldColor(worldId)
    Canvas(modifier.clipToBounds()) {
        drawRect(Brush.verticalGradient(listOf(Color(0xFF0E0709), lerp(Color(0xFF1A0E12), tint, 0.34f))))
        when (worldId) {
            "aura-hub" -> rings(tint)
            "blood-hunt" -> forest(tint)
            "veinshot" -> target(tint)
            "mechanic-vr" -> gears(tint)
            "bloodmart" -> shelves(tint)
            "hold-my-beer" -> tumble(tint)
            else -> rings(tint)
        }
    }
}

private fun DrawScope.rings(tint: Color) {
    val c = Offset(size.width / 2, size.height * 0.52f)
    val r = size.minDimension
    drawCircle(tint, r * 0.15f, c)
    listOf(0.28f to 0.9f, 0.42f to 0.5f, 0.6f to 0.28f).forEachIndexed { i, (k, a) ->
        drawOval(tint.copy(alpha = a), Offset(c.x - r * k * 1.5f, c.y - r * k * 0.5f), Size(r * k * 3f, r * k), style = Stroke(r * 0.018f))
        val t = 0.7f + i * 2.1f
        drawCircle(Color.White, r * 0.03f, Offset(c.x + cos(t) * r * k * 1.5f, c.y + sin(t) * r * k * 0.5f))
    }
}

private fun DrawScope.forest(tint: Color) {
    drawCircle(tint, size.minDimension * 0.2f, Offset(size.width * 0.66f, size.height * 0.36f))
    val ink = Color(0xFF12080B)
    listOf(0.04f, 0.17f, 0.3f, 0.48f, 0.6f, 0.78f, 0.93f).forEachIndexed { i, fx ->
        val h = size.height * (0.44f + (i * 37 % 23) / 100f)
        val w = size.height * 0.3f
        val x = size.width * fx
        drawPath(Path().apply { moveTo(x, size.height - h); lineTo(x + w / 2, size.height); lineTo(x - w / 2, size.height); close() }, ink)
    }
    drawRect(ink, Offset(0f, size.height * 0.92f), Size(size.width, size.height * 0.08f))
}

private fun DrawScope.target(tint: Color) {
    val c = Offset(size.width / 2, size.height / 2)
    val r = size.minDimension
    listOf(0.4f, 0.28f, 0.16f).forEach { drawCircle(tint, r * it, c, style = Stroke(r * 0.035f)) }
    drawCircle(Color.White, r * 0.045f, c)
    val s = Stroke(r * 0.02f).width
    drawLine(Color.White, Offset(c.x - r * 0.62f, c.y), Offset(c.x - r * 0.2f, c.y), s)
    drawLine(Color.White, Offset(c.x + r * 0.2f, c.y), Offset(c.x + r * 0.62f, c.y), s)
}

private fun DrawScope.gears(tint: Color) {
    fun gear(c: Offset, r: Float, teeth: Int, color: Color) {
        val path = Path()
        for (i in 0 until teeth * 4) {
            val a = (i / (teeth * 4f)) * 6.2832f
            val rr = if (i % 4 < 2) r else r * 0.8f
            val p = Offset(c.x + cos(a) * rr, c.y + sin(a) * rr)
            if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
        }
        path.close()
        drawPath(path, color)
        drawCircle(Color(0xFF1B1210), r * 0.36f, c)
    }
    val m = size.minDimension
    gear(Offset(size.width * 0.42f, size.height * 0.56f), m * 0.34f, 10, tint)
    gear(Offset(size.width * 0.42f + m * 0.5f, size.height * 0.34f), m * 0.2f, 8, lerp(tint, Color.White, 0.5f))
}

private fun DrawScope.shelves(tint: Color) {
    val tones = listOf(tint, lerp(tint, Color.White, 0.55f), lerp(tint, Color.Black, 0.35f))
    val base = listOf(0.46f, 0.86f)
    base.forEachIndexed { row, fy ->
        val y = size.height * fy
        var x = size.width * 0.12f
        var i = row
        while (x < size.width * 0.84f) {
            val w = size.width * (0.05f + (i * 29 % 4) / 100f)
            val h = size.height * (0.16f + (i * 41 % 13) / 100f)
            drawRoundRect(tones[i % 3], Offset(x, y - h), Size(w, h), androidx.compose.ui.geometry.CornerRadius(w * 0.18f))
            x += w + size.width * 0.03f
            i++
        }
        drawRect(Color.White.copy(alpha = 0.85f), Offset(size.width * 0.08f, y), Size(size.width * 0.84f, size.height * 0.025f))
    }
}

private fun DrawScope.tumble(tint: Color) {
    val m = size.minDimension
    val spots = listOf(0.2f to 0.62f, 0.38f to 0.34f, 0.56f to 0.66f, 0.72f to 0.3f, 0.86f to 0.6f)
    spots.forEachIndexed { i, (fx, fy) ->
        val c = Offset(size.width * fx, size.height * fy)
        val color = if (i % 2 == 0) tint else lerp(tint, Color.White, 0.6f)
        drawContext.canvas.save()
        drawContext.transform.rotate(-28f + i * 23f, c)
        drawRoundRect(color, Offset(c.x - m * 0.1f, c.y - m * 0.13f), Size(m * 0.2f, m * 0.26f), androidx.compose.ui.geometry.CornerRadius(m * 0.03f))
        drawArc(color, -90f, 180f, false, Offset(c.x + m * 0.04f, c.y - m * 0.08f), Size(m * 0.13f, m * 0.16f), style = Stroke(m * 0.03f))
        drawContext.canvas.restore()
    }
}

/** Whether worlds can really be entered here. When they can’t, nothing offers to. */
val LocalWorldsDrawn = staticCompositionLocalOf { true }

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
        androidx.compose.foundation.Image(loaded, contentDescription = null, modifier = modifier.size(size).clip(shape))
    } else {
        val tint = LetterTints[(label.hashCode().absoluteValue) % LetterTints.size]
        Box(modifier.size(size).clip(shape).background(lerp(AuraPalette.Surface, tint, 0.24f)), contentAlignment = Alignment.Center) {
            Text(
                label.trim().take(1).uppercase().ifEmpty { "?" },
                color = tint,
                style = if (size >= 44.dp) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleSmall,
            )
        }
    }
}
