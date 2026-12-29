package com.bloodaura.workspace.ui

import androidx.compose.ui.geometry.Offset
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowLod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stage plan geometry, visibility and drop hit-testing at awkward sizes and poses. */
class StageLayoutTest {
    private fun window(
        id: String,
        pose: SpatialPose = SpatialPose(),
        minimized: Boolean = false,
        lod: WindowLod = WindowLod.FULL,
    ) = SpatialWindow(
        id = id,
        title = id,
        kind = WindowKind.ANDROID_APP,
        target = id,
        pose = pose,
        minimized = minimized,
        lod = lod,
    )

    private fun atYaw(id: String, yawDeg: Float, aspect: Float = 16f / 9f) = window(
        id,
        SpatialPose.fromSpherical(
            yawDeg = yawDeg,
            elevationDeg = 0f,
            radiusMeters = 2.1f,
            aspectRatio = aspect,
        ),
    )

    @Test fun offscreenFocusDoesNotForceEveryWindowOntoOneSide() {
        // Behind the user the hero's azimuth is at the ±180° branch cut; both
        // front windows are still 150° away on opposite sides of it.
        val hero = window("hero", SpatialPose(x = 0f, z = -2f))
        val right = atYaw("right", 30f)
        val left = atYaw("left", -30f)
        val plan = StageLayout.plan(listOf(hero, right, left), "hero", AuraMode.COMMAND_CENTER, 1232f, 300f)

        assertEquals("hero", plan.hero?.id)
        assertEquals(emptyList<String>(), plan.shelf.map { it.id })
        val sideSides = plan.placed.filter { it.side != StagePlan.Side.CENTER }.map { it.side }.toSet()
        assertEquals(setOf(StagePlan.Side.LEFT, StagePlan.Side.RIGHT), sideSides)
    }

    @Test fun closestWindowWinsAcrossTheAzimuthWrap() {
        val hero = atYaw("hero", 179f)
        val near = atYaw("near", -178f) // only 3° from the hero across ±180°
        val far = atYaw("far", -140f) // 41° from the hero
        val plan = StageLayout.plan(listOf(hero, near, far), "hero", AuraMode.COMMAND_CENTER, 1232f, 300f)

        assertEquals(setOf("hero", "near"), plan.placed.map { it.window.id }.toSet())
        assertEquals(listOf("far"), plan.shelf.map { it.id })
        assertEquals(StagePlan.Side.RIGHT, plan.placed.first { it.window.id == "near" }.side)
    }

    @Test fun reservingTheShelfChangesStackCapacityOnlyWhenNeeded() {
        val visible = listOf(atYaw("hero", 0f), atYaw("near", -10f), atYaw("far", -30f))
        val withoutShelf = StageLayout.plan(visible, "hero", AuraMode.COMMAND_CENTER, 1232f, 450f)
        assertEquals(3, withoutShelf.placed.size)
        assertTrue(withoutShelf.shelf.isEmpty())

        val windows = visible + window("parked", minimized = true)
        val short = StageLayout.plan(windows, "hero", AuraMode.COMMAND_CENTER, 1232f, 450f)
        assertEquals(listOf("far", "parked"), short.shelf.map { it.id })
        assertTrue(short.placed.all { it.bounds.bottom <= 450f - 58f })

        val tall = StageLayout.plan(windows, "hero", AuraMode.COMMAND_CENTER, 1232f, 478f)
        assertEquals(listOf("parked"), tall.shelf.map { it.id })
        assertTrue(tall.placed.all { it.bounds.bottom <= 420f })
    }

    @Test fun extremeAspectRatiosKeepEveryWindowOnStage() {
        val aspects = listOf(
            0f, 0.01f, 0.5f, 1f, 3.2f, 100f,
            Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
        )
        val sizes = listOf(1232f to 600f, 850f to 140f, 760f to 420f, 400f to 300f)
        for ((width, height) in sizes) for (mode in AuraMode.entries) for (aspect in aspects) {
            val windows = List(6) { index ->
                window("w$index", SpatialPose(x = (index - 2) * 0.7f, z = 2.1f, aspectRatio = aspect))
            }
            val plan = StageLayout.plan(windows, "w2", mode, width, height)
            val where = "$mode ${width}x$height aspect=$aspect"

            assertEquals(where, "w2", plan.hero?.id)
            assertEquals(where, windows.map { it.id }.toSet(), (plan.placed.map { it.window.id } + plan.shelf.map { it.id }).toSet())
            assertEquals(where, windows.size, plan.placed.size + plan.shelf.size)
            plan.placed.forEach { placed ->
                val b = placed.bounds
                assertTrue("$where: $b", listOf(b.left, b.top, b.right, b.bottom).all { it.isFinite() })
                assertTrue("$where: $b", b.right - b.left > 0f && b.bottom - b.top > 0f)
                assertTrue(
                    "$where: $b",
                    b.left >= -0.5f && b.top >= -0.5f && b.right <= width + 0.5f && b.bottom <= height + 0.5f,
                )
            }
            plan.placed.forEachIndexed { index, a ->
                plan.placed.drop(index + 1).forEach { b ->
                    assertFalse("$where: ${a.bounds} and ${b.bounds}", a.bounds.deflate(0.5f).overlaps(b.bounds.deflate(0.5f)))
                }
            }
        }
    }

    @Test fun manyAppsAllRemainPlacedOrOnTheShelf() {
        val windows = List(32) { index ->
            window(
                "app$index",
                SpatialPose(x = ((index % 9) - 4) * 0.4f, z = 2.1f, aspectRatio = listOf(0.6f, 1.6f, 2.39f)[index % 3]),
            )
        }
        val expectedIds = windows.map { it.id }.toSet()
        for (mode in AuraMode.entries) for ((width, height) in listOf(1232f to 600f, 760f to 420f, 850f to 140f)) {
            val plan = StageLayout.plan(windows, "app17", mode, width, height)
            val where = "$mode ${width}x$height"
            assertEquals(where, 32, plan.placed.size + plan.shelf.size)
            assertEquals(where, expectedIds, (plan.placed.map { it.window.id } + plan.shelf.map { it.id }).toSet())
            val sideCapacity = when {
                StageLayout.isSolo(mode) || width < 760f -> 0
                height >= 420f -> 4
                else -> 2
            }
            assertTrue(where, plan.placed.count { it.side != StagePlan.Side.CENTER } <= sideCapacity)
        }
    }

    @Test fun dropRejectsBadGeometryAndKeepsMovesFinite() {
        val plan = StageLayout.plan(
            listOf(window("hero"), window("side", SpatialPose(x = 1f, z = 2.1f))),
            "hero",
            AuraMode.COMMAND_CENTER,
            1232f,
            600f,
        )
        assertEquals(StageDrop.Stay, StageLayout.drop(plan, "hero", Offset(Float.NaN, 300f), 1232f, 600f))
        assertEquals(StageDrop.Stay, StageLayout.drop(plan, "hero", Offset(400f, 300f), 0f, 600f))
        assertEquals(
            StageDrop.Stay,
            StageLayout.drop(plan, "hero", Offset(400f, 300f), Float.POSITIVE_INFINITY, 600f),
        )
        assertEquals(StageDrop.Stay, StageLayout.drop(plan, "missing", Offset(500f, 300f), 1232f, 600f))

        val nanDepth = StageLayout.plan(
            listOf(window("hero", SpatialPose(z = Float.NaN))),
            "hero",
            AuraMode.COMMAND_CENTER,
            1232f,
            600f,
        )
        val move = StageLayout.drop(nanDepth, "hero", Offset(20f, 300f), 1232f, 600f) as StageDrop.Move
        assertTrue("x=${move.x}, y=${move.y}", move.x.isFinite() && move.y.isFinite())
    }
}
