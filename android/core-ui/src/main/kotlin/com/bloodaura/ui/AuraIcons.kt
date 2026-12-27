package com.bloodaura.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** One stroke weight, one 24-unit grid. Drawn for Blood Aura. */
object AuraIcons {
    val Apps by icon(rect(4f, 4f, 6f, 6f), rect(14f, 4f, 6f, 6f), rect(4f, 14f, 6f, 6f), rect(14f, 14f, 6f, 6f))
    val Work by icon(rect(8f, 6f, 8f, 12f), "M5.5 8L3 7.2v9.6l2.5-.8", "M18.5 8L21 7.2v9.6l-2.5-.8")
    val Cinema by icon("M3 7c6-1.6 12-1.6 18 0v10c-6 1.6-12 1.6-18 0z", fill = "M10.2 9.2v5.6l4.8-2.8z")
    val Game by icon(
        "M7.5 7.5h9a4.5 4.5 0 0 1 4.4 5.4l-.7 3.3a2.2 2.2 0 0 1-3.9.9L14.7 15H9.3l-1.6 2.1a2.2 2.2 0 0 1-3.9-.9l-.7-3.3a4.5 4.5 0 0 1 4.4-5.4z",
        "M8.3 10v3M6.8 11.5h3",
        "M15.3 12.7h.01M17.3 10.7h.01",
    )
    val Focus by icon(circle(12f, 12f, 8.5f), circle(12f, 12f, 4.5f), fill = circle(12f, 12f, 1.5f))
    val Mix by icon("M12 3l8 4.5v9L12 21l-8-4.5v-9z", "M4 7.5l8 4.5 8-4.5", "M12 12v9")
    val Settings by icon("M4 7h7M17 7h3M4 17h3M13 17h7", circle(14f, 7f, 2.5f), circle(10f, 17f, 2.5f))
    val Wheel by icon(circle(12f, 12f, 9f), circle(12f, 12f, 3.2f), "M12 3v5.8M12 15.2V21M3 12h5.8M15.2 12H21")
    val Search by icon(circle(11f, 11f, 6.5f), "M16 16l4.5 4.5")
    val Close by icon("M6 6l12 12M18 6L6 18")
    val Park by icon("M6 17.5h12")
    val Pin by icon("M12 21v-6", "M8.5 3.5h7l-1 6.5 3 3V15h-11v-2l3-3z")
    val Play by icon(fill = "M8 5v14l11-7z")
    val Pause by icon(fill = "M7 5h3.5v14H7zM13.5 5H17v14h-3.5z")
    val Next by icon("M18 6v12", fill = "M6 6v12l9-6z")
    val Previous by icon("M6 6v12", fill = "M18 6v12l-9-6z")
    val Back10 by icon("M4.5 5v4.5H9", "M5 9.3A8 8 0 1 1 4 13", "M10 10.5v5", "M14 10.5a1.4 1.4 0 0 1 1.4 1.4v2.2a1.4 1.4 0 0 1-2.8 0v-2.2a1.4 1.4 0 0 1 1.4-1.4z")
    val Forward10 by icon("M19.5 5v4.5H15", "M19 9.3A8 8 0 1 0 20 13", "M9.5 10.5v5", "M13.5 10.5a1.4 1.4 0 0 1 1.4 1.4v2.2a1.4 1.4 0 0 1-2.8 0v-2.2a1.4 1.4 0 0 1 1.4-1.4z")
    val Captions by icon(rect(3f, 5.5f, 18f, 13f, 2.5f), "M10.5 10.6a2 2 0 1 0 0 2.8M17 10.6a2 2 0 1 0 0 2.8")
    val Sun by icon(circle(12f, 12f, 4f), "M12 2.5v2M12 19.5v2M2.5 12h2M19.5 12h2M5.3 5.3l1.4 1.4M17.3 17.3l1.4 1.4M18.7 5.3l-1.4 1.4M6.7 17.3l-1.4 1.4")
    val Lens by icon(circle(12f, 12f, 8.5f), fill = "M12 3.5a8.5 8.5 0 0 1 0 17z")
    val Volume by icon("M4 9.5v5h3.5L12 18.5v-13L7.5 9.5z", "M15.5 9a4 4 0 0 1 0 6M18 6.5a7.5 7.5 0 0 1 0 11")
    val VolumeOff by icon("M4 9.5v5h3.5L12 18.5v-13L7.5 9.5z", "M16 9.5l5 5M21 9.5l-5 5")
    val Pulse by icon("M3 12h4l2.5-6.5 5 13L17 12h4")
    val Globe by icon(circle(12f, 12f, 8.5f), "M3.5 12h17M12 3.5c5 5 5 12 0 17M12 3.5c-5 5-5 12 0 17")
    val Cable by icon("M9 3v5M15 3v5", "M6 8h12v4a6 6 0 0 1-12 0z", "M12 18v3")
    val AppWindow by icon(rect(3.5f, 5f, 17f, 14f, 2.5f), "M3.5 9.5h17", "M6.5 7.3h.01M9 7.3h.01")
    val World by icon(circle(12f, 12f, 5f), "M7.3 14C4.5 15.9 2.9 17.7 3.5 18.6c.9 1.3 5.6-.6 10.5-4.1s8.2-7.4 7.3-8.7c-.6-.9-2.9-.3-5.8 1.2")
    val Mic by icon(rect(9f, 3f, 6f, 11f, 3f), "M5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v3")
    val Check by icon("M5 12.5l4.5 4.5L19 7.5")
    val Chevron by icon("M9 5.5l6.5 6.5L9 18.5")
    val Back by icon("M19 12H5M11 6l-6 6 6 6")
    val Forward by icon("M5 12h14M13 6l6 6-6 6")
    val Recenter by icon("M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5", circle(12f, 12f, 2.5f))
    val Layout by icon(rect(3.5f, 4.5f, 17f, 15f, 2.5f), "M9 4.5v15M9 12h11.5")
    val Palette by icon("M12 3.5a8.5 8.5 0 1 0 0 17c1.6 0 2-1.1 1.4-2.2-.7-1.3.1-2.8 1.7-2.8h2.2a3.2 3.2 0 0 0 3.2-3.3c0-4.9-3.8-8.7-8.5-8.7z", "M8 10.5h.01M12 7.8h.01M16 10.5h.01")
    val Hand by icon("M8 12V6.2a1.5 1.5 0 0 1 3 0V11V4.7a1.5 1.5 0 0 1 3 0V11V6.2a1.5 1.5 0 0 1 3 0V14.5a6.5 6.5 0 0 1-6.5 6.5c-2.6 0-4.2-1.2-5.4-3.3L3.5 14.4c-.9-1.6 1-2.9 2.2-1.6L8 15z")
    val User by icon(circle(12f, 8f, 4f), "M4.5 20.5a7.5 7.5 0 0 1 15 0")
    val Exit by icon("M14 4H6.5A1.5 1.5 0 0 0 5 5.5v13A1.5 1.5 0 0 0 6.5 20H14", "M10 12h11M17 8l4 4-4 4")
    val Bookmark by icon("M6.5 4h11v16.5L12 16l-5.5 4.5z")
    val Download by icon("M12 4v11M7.5 11l4.5 4.5 4.5-4.5", "M5 20h14")
    val Trash by icon("M4.5 7h15M9.5 7V4.5h5V7", "M6.5 7l1 13h9l1-13", "M10.5 11v5M13.5 11v5")
    val Plus by icon("M12 5v14M5 12h14")
    val Book by icon("M12 6.5C10 5 7 4.5 3.5 5v13c3.5-.5 6.5 0 8.5 1.5 2-1.5 5-2 8.5-1.5V5C17 4.5 14 5 12 6.5zM12 6.5v13")
    val Alert by icon("M12 4L2.8 19.5h18.4z", "M12 10v4.5M12 17h.01")
    val Crosshair by icon("M12 3v6M12 15v6M3 12h6M15 12h6", fill = circle(12f, 12f, 1.2f))
    val Gauge by icon("M4.5 17.5a9 9 0 1 1 15 0", "M12 13.5l4-4.5", fill = circle(12f, 13.5f, 1.6f))
    val Bolt by icon("M13 3L5 13.5h6L10 21l9-11h-6.5z")
    val Expand by icon("M4 9.5V4h5.5M20 14.5V20h-5.5M4 4l6 6M20 20l-6-6")
    val Collapse by icon("M10 4.5V10H4.5M14 19.5V14h5.5M10 10L4 4M14 14l6 6")
    val Tilt by icon(rect(7.5f, 5f, 9f, 14f, 2f), "M4.5 9a10 10 0 0 0 0 6M19.5 9a10 10 0 0 1 0 6")
    val Stage by icon("M3 6c6 2 12 2 18 0v12c-6-2-12-2-18 0z")
    val Speaker by icon(rect(6f, 3f, 12f, 18f, 2.5f), circle(12f, 14f, 3.5f), "M12 7h.01")
    val Clock by icon(circle(12f, 12f, 8.5f), "M12 7v5l3.5 2")
    val Battery by icon(rect(2.5f, 7.5f, 16f, 9f, 2.5f), "M21.5 10.5v3", fill = "M5 10h6v4H5z")
    val Lightbulb by icon("M9 17.5h6M10 20.5h4", "M8.5 14.5a6 6 0 1 1 7 0c-.6.5-1 1.2-1 2v1h-5v-1c0-.8-.4-1.5-1-2z")
    val Code by icon("M8 7l-5 5 5 5M16 7l5 5-5 5M13.5 5l-3 14")

    /** Every icon by name, so tests can render the whole set. */
    val all: Map<String, ImageVector> by lazy {
        AuraIcons::class.java.declaredMethods
            .filter { it.returnType == ImageVector::class.java && it.parameterCount == 0 && it.name.startsWith("get") }
            .associate { it.name.removePrefix("get") to it.invoke(this) as ImageVector }
            .toSortedMap()
    }
}

private fun circle(cx: Float, cy: Float, r: Float) =
    "M${cx - r} ${cy}a$r $r 0 1 0 ${r * 2} 0a$r $r 0 1 0 ${-r * 2} 0z"

private fun rect(x: Float, y: Float, w: Float, h: Float, r: Float = 1.5f) =
    "M${x + r} ${y}h${w - 2 * r}a$r $r 0 0 1 $r ${r}v${h - 2 * r}a$r $r 0 0 1 ${-r} ${r}h${-(w - 2 * r)}" +
        "a$r $r 0 0 1 ${-r} ${-r}v${-(h - 2 * r)}a$r $r 0 0 1 $r ${-r}z"

private fun icon(vararg strokes: String, fill: String? = null): Lazy<ImageVector> = lazy {
    ImageVector.Builder("aura", 24.dp, 24.dp, 24f, 24f).apply {
        fill?.let { addPath(addPathNodes(it), fill = SolidColor(Color.White)) }
        strokes.forEach {
            addPath(
                addPathNodes(it),
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()
}
