package com.bloodaura.workspace.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowLod
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.tan

/** Where every open window goes. All sizes are in dp. */
data class StagePlan(
    val hero: SpatialWindow?,
    val placed: List<Placed>,
    /** Open windows without room on the stage. They wait in the shelf, one tap away. */
    val shelf: List<SpatialWindow>,
) {
    data class Placed(val window: SpatialWindow, val bounds: Rect, val side: Side)

    enum class Side { LEFT, CENTER, RIGHT }
}

/** What dropping a dragged window means. */
sealed interface StageDrop {
    data object Stay : StageDrop
    data object Focus : StageDrop
    data class Move(val x: Float, val y: Float) : StageDrop
}

/**
 * Turns 3D window poses into a flat arrangement where nothing overlaps.
 *
 * The focused window gets the most room. The others stand to its left or right
 * according to where they are in the room, closest first, two to a side.
 */
object StageLayout {
    const val GAP = 16f
    private const val SIDE_CAPACITY = 2
    private const val MAX_SHARED_ASPECT = 1.4f
    private const val MIN_WIDTH_FOR_SIDES = 760f
    private const val MIN_HERO_WIDTH = 420f
    private const val MIN_HEIGHT_FOR_STACK = 420f

    fun isSolo(mode: AuraMode): Boolean =
        mode == AuraMode.IMAX_CINEMA || mode == AuraMode.HYPER_GAMING || mode == AuraMode.FOCUS_POD

    fun plan(windows: List<SpatialWindow>, focusedId: String?, mode: AuraMode, width: Float, height: Float): StagePlan {
        val (open, parked) = windows.partition { !it.minimized }
        val hero = open.firstOrNull { it.id == focusedId }
            ?: open.firstOrNull { it.lod != WindowLod.HIBERNATED }
            ?: open.firstOrNull()
        if (hero == null || width <= 0f || height <= 0f) return StagePlan(null, emptyList(), windows)

        val others = open.filter { it.id != hero.id }
        val left = mutableListOf<SpatialWindow>()
        val right = mutableListOf<SpatialWindow>()
        val shelf = mutableListOf<SpatialWindow>()
        if (isSolo(mode) || width < MIN_WIDTH_FOR_SIDES) {
            shelf += others
        } else {
            val capacity = if (height >= MIN_HEIGHT_FOR_STACK) SIDE_CAPACITY else 1
            // Sleeping windows still get a free spot, after the ones that are awake.
            others.sortedWith(
                compareBy({ it.lod == WindowLod.HIBERNATED }, { abs(it.pose.azimuthDeg - hero.pose.azimuthDeg) }),
            ).forEach { window ->
                val delta = window.pose.azimuthDeg - hero.pose.azimuthDeg
                val side = when {
                    delta < -1f -> left
                    delta > 1f -> right
                    left.size <= right.size -> left
                    else -> right
                }
                if (side.size < capacity) side += window else shelf += window
            }
        }

        val sideWidth = (width * 0.23f).coerceIn(200f, 320f)
        val sideColumns = listOf(left, right).count { it.isNotEmpty() }
        val heroMaxWidth = width - sideColumns * (sideWidth + GAP)
        // Beside other windows the hero has width to spare and little else, so it may stand taller than its picture.
        val aspect = hero.pose.aspectRatio.coerceIn(1.2f, if (sideColumns > 0) MAX_SHARED_ASPECT else 2.4f)
        // On a short screen, keep the shape loose enough that the title bar still fits its title.
        val heroWidth = min(heroMaxWidth, maxOf(height * aspect, MIN_HERO_WIDTH))
        val heroHeight = min(height, heroWidth / aspect).coerceAtLeast(min(height, 300f))
        val total = heroWidth + sideColumns * (sideWidth + GAP)
        var x = (width - total) / 2f

        val placed = mutableListOf<StagePlan.Placed>()
        fun column(group: List<SpatialWindow>, side: StagePlan.Side) {
            if (group.isEmpty()) return
            val each = min(sideWidth / 1.25f, (height - GAP * (group.size - 1)) / group.size)
            var y = (height - each * group.size - GAP * (group.size - 1)) / 2f
            group.sortedByDescending { it.pose.elevationDeg }.forEach { window ->
                placed += StagePlan.Placed(window, Rect(x, y, x + sideWidth, y + each), side)
                y += each + GAP
            }
            x += sideWidth + GAP
        }
        column(left, StagePlan.Side.LEFT)
        val heroTop = (height - heroHeight) / 2f
        placed += StagePlan.Placed(hero, Rect(x, heroTop, x + heroWidth, heroTop + heroHeight), StagePlan.Side.CENTER)
        x += heroWidth + GAP
        column(right, StagePlan.Side.RIGHT)
        return StagePlan(hero, placed, shelf + parked)
    }

    /** [center] is where the middle of the dragged window ended up, in stage dp. */
    fun drop(plan: StagePlan, windowId: String, center: Offset, width: Float, height: Float): StageDrop {
        val moved = plan.placed.firstOrNull { it.window.id == windowId } ?: return StageDrop.Stay
        val hero = plan.placed.first { it.side == StagePlan.Side.CENTER }
        val isHero = moved === hero
        if (hero.bounds.contains(center) && !isHero) return StageDrop.Focus
        val travelled = center - moved.bounds.center
        if (abs(travelled.x) < 40f && abs(travelled.y) < 40f) return StageDrop.Stay

        val fractionX = (center.x / width - 0.5f).coerceIn(-0.5f, 0.5f)
        val fractionY = (0.5f - center.y / height).coerceIn(-0.5f, 0.5f)
        val depth = moved.window.pose.z.coerceAtLeast(0.5f)
        fun offset(fraction: Float, fov: Float) = depth * tan(Math.toRadians((fraction * fov).toDouble())).toFloat()
        return StageDrop.Move(
            x = offset(fractionX, AuraHardwareProfile.FOV_HORIZONTAL_DEG),
            y = offset(fractionY, AuraHardwareProfile.FOV_VERTICAL_DEG),
        )
    }
}
