package com.bloodaura.core.hardening

import com.bloodaura.core.hardware.Vec3
import com.bloodaura.core.optics.AmbientLuxDimmerEngine
import com.bloodaura.core.optics.AmbientLuxMode
import com.bloodaura.core.optics.AmbientLuxState
import com.bloodaura.core.optics.ChromaticFringeCorrectionRgb
import com.bloodaura.core.optics.LuxDimmingPolicy
import com.bloodaura.core.optics.OpticalCalibrationMetrics
import com.bloodaura.core.optics.OpticalCalibrationProfile
import com.bloodaura.core.optics.OpticalCalibrationWizard
import com.bloodaura.core.perf.Aabb3D
import com.bloodaura.core.perf.Ray3D
import com.bloodaura.core.perf.RaycastHit
import com.bloodaura.core.perf.SpatialBvhIndex
import com.bloodaura.core.perf.SpatialEntry
import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandCatalog
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraJson
import com.bloodaura.core.protocol.AuraProtocolCodec
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.ListOpenWindowsCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.MoveResizeWindowCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.PalmMenuHand
import com.bloodaura.core.protocol.PinWindowCommand
import com.bloodaura.core.protocol.PuckTouchpadMode
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SetDisplayBrightnessCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.StartVoiceCloneCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.ThemePresetId
import com.bloodaura.core.protocol.ToggleHandRaysCommand
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowSlot
import com.bloodaura.core.protocol.WorkspaceLayout
import com.bloodaura.core.protocol.XrBackdrop
import com.bloodaura.core.travel.TravelHorizonStabilizer
import com.bloodaura.core.travel.TravelStabilizedPose
import com.bloodaura.core.travel.TravelVehicleMode
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CoreXrProtocolFuzzTest {

    // ── 1. Protocol codec fuzzing ────────────────────────────────────────────

    private fun allProtocolCommands(): List<AuraCommand> = listOf(
        OpenAppCommand(
            target = "com.android.chrome",
            kind = WindowKind.ANDROID_APP,
            slot = WindowSlot.LEFT,
            widthMeters = 0.9f,
            aspectRatio = 1.5f,
            curveDeg = 18f,
        ),
        CloseAppCommand(windowId = "win-1", titleMatch = "Docs", closeAll = true),
        FocusWindowCommand(windowId = "win-2", titleMatch = "Build"),
        ArrangeWorkspaceCommand(
            layout = WorkspaceLayout.CINEMA_HERO,
            radiusMeters = 3.1f,
            curvatureDeg = 40f,
        ),
        MoveResizeWindowCommand(
            windowId = "win-3",
            x = 1.25f,
            y = -0.5f,
            z = 2.0f,
            scale = 1.2f,
            curveDeg = 22f,
        ),
        PinWindowCommand(windowId = "win-4", anchorMode = AnchorMode.WORLD_6DOF),
        SwitchModeCommand(mode = AuraMode.HYPER_GAMING),
        SetElectrochromicDimmingCommand(level = 3, auto = false),
        SetRefreshRateCommand(hz = 120),
        SetDisplayBrightnessCommand(percent = 77),
        MediaControlCommand(action = MediaAction.SEEK_FORWARD, seconds = 15f),
        AudioControlCommand(
            volumePercent = 60,
            mute = false,
            eqPreset = AudioEqPreset.CINEMA_BASS,
            spatialAnchorAudio = true,
        ),
        LaunchBloodXrWorldCommand(worldId = "blood-hunt", immersive = true),
        MutateXrSceneCommand(
            accentColorHex = "#FF3B5C",
            gridIntensity = 0.7f,
            ambientParticles = true,
            backdrop = XrBackdrop.CRIMSON_NEBULA,
        ),
        GamingProfileCommand(
            dpInEnabled = true,
            lowLatencyMode = true,
            fpsOverlay = false,
            crosshairHud = true,
        ),
        SetVoicePersonaCommand(
            voiceId = "amelia",
            language = "en-GB",
            speechRate = 1.25f,
            spatialCaptions = true,
        ),
        StartVoiceCloneCommand(voiceName = "Custom Voice", language = "ja"),
        SaveWorkspaceSnapshotCommand(snapshotName = "desk"),
        LoadWorkspaceSnapshotCommand(snapshotName = "desk"),
        RecenterSpaceCommand(includePinned = true),
        ToggleHandRaysCommand(
            raysVisible = true,
            palmMenuHand = PalmMenuHand.LEFT,
            puckTouchpadMode = PuckTouchpadMode.SCROLL_WHEEL,
        ),
        CustomizeThemeCommand(
            preset = ThemePresetId.NEON_ARCADE,
            borderGlow = 0.8f,
            panelOpacity = 0.65f,
        ),
        ListOpenWindowsCommand,
        CaptureSpatialMomentCommand(kind = CaptureKind.CLIP_15S),
    )

    private fun buildMalformedPayloads(validJson: List<String>, seed: Long): List<String> {
        val rnd = Random(seed)
        val payloads = ArrayList<String>(360)
        val alphabet = "{}[]\":,0123456789truefalsnul\\/ abcXYZ_-\t\n" +
            "éΩ日本語😀\u0000"
        val unicodeBits = listOf("日本語", "😀", "\u0000", "\\u0000", "é", "Ω", "🩸", "\"", "\\")
        val names = AuraCommandCatalog.NAMES

        payloads.addAll(
            listOf(
                "",
                " ",
                "null",
                "true",
                "false",
                "0",
                "[]",
                "{}",
                "{\"name\": null}",
                "{\"name\": 123}",
                "{\"name\": []}",
                "{\"name\": {}}",
                "{\"name\": \"open_app\"}",
                "{\"name\": \"open_app\", \"parameters\": null}",
                "{\"name\": \"open_app\", \"parameters\": []}",
                "{\"name\": \"open_app\", \"parameters\": {\"target\": null}}",
                "{\"name\": \"open_app\", \"parameters\": {\"target\": 123}}",
                "{\"name\": \"set_refresh_rate\", \"parameters\": {\"hz\": \"abc\"}}",
                "{\"name\": \"set_refresh_rate\", \"parameters\": {\"hz\": {}}}",
                "{\"name\": \"pin_window\", \"parameters\": {\"anchorMode\": \"bogus\"}}",
                "{\"name\": \"unknown_command\", \"parameters\": {}}",
                "{\"command\": {\"name\": \"open_app\", \"arguments\": \"{not-json\"}}",
                "{\"function\": {\"name\": \"open_app\", \"arguments\": \"{\\\"target\\\":123}\"}}",
                "{\"function\": null}",
            ),
        )

        for (i in 0 until 330) {
            val payload: String = when (i % 11) {
                0 -> {
                    val len = 1 + rnd.nextInt(90)
                    buildString(len) {
                        repeat(len) { append(alphabet[rnd.nextInt(alphabet.length)]) }
                    }
                }
                1 -> {
                    val src = validJson[rnd.nextInt(validJson.size)]
                    val cut = rnd.nextInt(src.length + 1)
                    src.substring(0, cut)
                }
                2 -> {
                    val src = validJson[rnd.nextInt(validJson.size)].toCharArray()
                    if (src.isNotEmpty()) {
                        val pos = rnd.nextInt(src.size)
                        src[pos] = alphabet[rnd.nextInt(alphabet.length)]
                    }
                    String(src)
                }
                3 -> {
                    val depth = 1 + rnd.nextInt(36)
                    val open = if (rnd.nextBoolean()) "[" else "{\"x\":"
                    val close = if (open.startsWith("[")) "]" else "}"
                    open.repeat(depth) + "\"leaf\"" + close.repeat(depth)
                }
                4 -> {
                    val raw = unicodeBits[rnd.nextInt(unicodeBits.size)] +
                        unicodeBits[rnd.nextInt(unicodeBits.size)]
                    "{\"name\":\"" + raw + "\",\"parameters\":{\"target\":\"" + raw + "\"}}"
                }
                5 -> {
                    val n = names[rnd.nextInt(names.size)]
                    val arg = when (rnd.nextInt(4)) {
                        0 -> "null"
                        1 -> "[]"
                        2 -> "\"wrong-type\""
                        else -> "{\"nested\":{\"a\":[1,2,{\"b\":null}]}}"
                    }
                    "{\"name\":\"$n\",\"parameters\":$arg}"
                }
                6 -> {
                    val n = names[rnd.nextInt(names.size)]
                    "{\"function\":{\"name\":\"$n\",\"arguments\":\"{broken:" +
                        rnd.nextInt(1000) + "\"}}"
                }
                7 -> {
                    val depth = 4 + rnd.nextInt(24)
                    val prefix = "{\"command\":".repeat(depth)
                    val suffix = "{\"name\":\"recenter_space\",\"parameters\":{}}" +
                        "}".repeat(depth)
                    prefix + suffix
                }
                8 -> {
                    val type = rnd.nextInt(5)
                    when (type) {
                        0 -> "null".repeat(1 + rnd.nextInt(5))
                        1 -> "-".repeat(1 + rnd.nextInt(4)) + rnd.nextInt(1_000_000)
                        2 -> "\"".repeat(rnd.nextInt(8))
                        3 -> "{\"\":[}".repeat(1 + rnd.nextInt(8))
                        else -> "{\"name\":\"" + "😀".repeat(rnd.nextInt(6)) + "\"}"
                    }
                }
                9 -> {
                    val n = names[rnd.nextInt(names.size)]
                    val keys = listOf("args", "arguments", "parameters", "name", "command")
                    val key = keys[rnd.nextInt(keys.size)]
                    "{\"name\":\"$n\",\"$key\":\"{\\\"bad\\\":" + rnd.nextInt(50) + "}}"
                }
                else -> {
                    val n = names[rnd.nextInt(names.size)]
                    val value = when (rnd.nextInt(5)) {
                        0 -> "1e9999"
                        1 -> "-0"
                        2 -> "\"\\uD83D\\uDE00\""
                        3 -> "[1,2,3]"
                        else -> "{\"name\":\"$n\"}"
                    }
                    "{\"name\":\"$n\",\"parameters\":{\"hz\":$value,\"target\":$value}}"
                }
            }
            payloads.add(payload)
        }

        // Pad so the corpus is always at least 340 payloads.
        while (payloads.size < 340) {
            payloads.add("{\"name\":\"" + names[payloads.size % names.size] + "\",\"parameters\":{\"x\":")
        }
        return payloads
    }

    @Test
    fun auraProtocolCodecFuzzNeverCrashesOrCorruptsValidCommands() {
        val valid = allProtocolCommands()
        assertEquals(24, valid.size)
        assertEquals(24, AuraCommandCatalog.NAMES.size)
        assertEquals(AuraCommandCatalog.NAMES.toSet(), valid.map { it.name }.toSet())

        val validJson = valid.map { cmd ->
            val encoded = AuraProtocolCodec.encode(cmd)
            val envelope = AuraProtocolCodec.encodeToElement(cmd)
            assertEquals(AuraJson.protocol.parseToJsonElement(encoded), envelope)
            assertEquals(encoded, envelope.toString())
            assertEquals(cmd, AuraProtocolCodec.decodeFromElement(envelope))
            val decoded = AuraProtocolCodec.decode(encoded)
            assertEquals(cmd, decoded)
            assertEquals(cmd.name, decoded.name)
            assertTrue(AuraProtocolCodec.isKnownCommand(cmd.name))
            encoded
        }

        // Explicitly exercise every envelope form accepted by decodeFromElement.
        val open = OpenAppCommand(target = "com.example.app", kind = WindowKind.WEB_PANEL)
        assertEquals(
            open,
            AuraProtocolCodec.decode("{\"name\":\"open_app\",\"parameters\":{\"target\":\"com.example.app\",\"kind\":\"web_panel\"}}"),
        )
        assertEquals(
            open,
            AuraProtocolCodec.decode("{\"command\":{\"name\":\"open_app\",\"parameters\":{\"target\":\"com.example.app\",\"kind\":\"web_panel\"}}}"),
        )
        assertEquals(
            open,
            AuraProtocolCodec.decode("{\"function\":{\"name\":\"open_app\",\"arguments\":\"{\\\"target\\\":\\\"com.example.app\\\",\\\"kind\\\":\\\"web_panel\\\"}\"}}"),
        )
        assertNull(AuraProtocolCodec.decodeOrNull("{\"name\":\"not_a_real_command\"}"))
        assertNull(AuraProtocolCodec.decodeOrNull("{"))

        val payloads = buildMalformedPayloads(validJson, seed = 0x5EED_1101L)
        assertTrue(payloads.size >= 340)

        for (payload in payloads) {
            val parsed = try {
                AuraProtocolCodec.decodeOrNull(payload)
            } catch (t: Throwable) {
                fail("decodeOrNull threw ${t.javaClass.name} for payload: ${payload.take(120)}")
                null
            }
            if (parsed != null) {
                assertTrue(
                    "decodeOrNull returned unknown command ${parsed.name}",
                    AuraCommandCatalog.NAMES.contains(parsed.name),
                )
            }

            try {
                val decoded = AuraProtocolCodec.decode(payload)
                assertTrue(
                    "decode returned unknown command ${decoded.name}",
                    AuraCommandCatalog.NAMES.contains(decoded.name),
                )
            } catch (expected: Exception) {
                // Parse / validation failures are expected for malformed input.
            } catch (fatal: Error) {
                fail("decode threw Error ${fatal.javaClass.name} for payload: ${payload.take(120)}")
            }
        }

        // State must not be corrupted: every valid command still round-trips exactly.
        for (cmd in valid) {
            val encoded = AuraProtocolCodec.encode(cmd)
            val decoded = AuraProtocolCodec.decode(encoded)
            assertEquals(cmd, decoded)
            assertEquals(cmd.name, decoded.name)
            assertTrue(AuraProtocolCodec.isKnownCommand(decoded.name))
        }
    }

    // ── 2. Spatial BVH fuzzing ───────────────────────────────────────────────

    private data class BruteHit(
        val id: String,
        val distance: Float,
        val priority: Int,
    )

    private fun bruteAabbDistance(
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
        maxDist: Float,
    ): Float {
        var tmin = 0f
        var tmax = maxDist
        val axes = arrayOf(
            floatArrayOf(ox, dx, minX, maxX),
            floatArrayOf(oy, dy, minY, maxY),
            floatArrayOf(oz, dz, minZ, maxZ),
        )
        for (axis in axes) {
            val o = axis[0]
            val d = axis[1]
            val mn = axis[2]
            val mx = axis[3]
            if (d == 0f) {
                if (o < mn || o > mx) return -1f
            } else {
                val inv = 1f / d
                var t1 = (mn - o) * inv
                var t2 = (mx - o) * inv
                if (t1 > t2) {
                    val tmp = t1
                    t1 = t2
                    t2 = tmp
                }
                if (t1 > tmin) tmin = t1
                if (t2 < tmax) tmax = t2
                if (tmin > tmax) return -1f
            }
        }
        return tmin
    }

    private fun bruteSphereDistance(
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        cx: Float, cy: Float, cz: Float,
        r: Float, maxDist: Float,
    ): Float {
        val ocx = ox - cx
        val ocy = oy - cy
        val ocz = oz - cz
        val b = ocx * dx + ocy * dy + ocz * dz
        val c = ocx * ocx + ocy * ocy + ocz * ocz - r * r
        val disc = b * b - c
        if (disc < 0f) return -1f
        val s = sqrt(disc)
        var t = -b - s
        if (t < 0f) t = -b + s
        if (t < 0f || t > maxDist) return -1f
        return t
    }

    private fun bruteHitDistance(
        entry: SpatialEntry,
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        maxDist: Float,
    ): Float {
        val boxT = bruteAabbDistance(
            ox, oy, oz, dx, dy, dz,
            entry.bounds.minX, entry.bounds.minY, entry.bounds.minZ,
            entry.bounds.maxX, entry.bounds.maxY, entry.bounds.maxZ,
            maxDist,
        )
        val sphereT = bruteSphereDistance(
            ox, oy, oz, dx, dy, dz,
            entry.center.x, entry.center.y, entry.center.z,
            entry.radius, maxDist,
        )
        return when {
            boxT < 0f -> sphereT
            sphereT < 0f -> boxT
            else -> min(boxT, sphereT)
        }
    }

    private fun bruteRaycastNearest(entries: List<SpatialEntry>, ray: Ray3D, maxDist: Float): BruteHit? {
        val len = sqrt(
            ray.direction.x * ray.direction.x +
                ray.direction.y * ray.direction.y +
                ray.direction.z * ray.direction.z,
        )
        if (len <= 1e-9f || !len.isFinite()) return null
        val dx = ray.direction.x / len
        val dy = ray.direction.y / len
        val dz = ray.direction.z / len
        var best: BruteHit? = null
        for (entry in entries) {
            val d = bruteHitDistance(
                entry,
                ray.origin.x, ray.origin.y, ray.origin.z,
                dx, dy, dz, maxDist,
            )
            if (d < 0f) continue
            val prior = best
            val better = prior == null || d < prior.distance ||
                (d == prior.distance && (entry.priority > prior.priority ||
                    (entry.priority == prior.priority && entry.id < prior.id)))
            if (better) {
                best = BruteHit(entry.id, d, entry.priority)
            }
        }
        return best
    }

    private fun bruteRaycastAll(entries: List<SpatialEntry>, ray: Ray3D, maxDist: Float): List<BruteHit> {
        val len = sqrt(
            ray.direction.x * ray.direction.x +
                ray.direction.y * ray.direction.y +
                ray.direction.z * ray.direction.z,
        )
        if (len <= 1e-9f || !len.isFinite()) return emptyList()
        val dx = ray.direction.x / len
        val dy = ray.direction.y / len
        val dz = ray.direction.z / len
        val hits = ArrayList<BruteHit>()
        for (entry in entries) {
            val d = bruteHitDistance(
                entry,
                ray.origin.x, ray.origin.y, ray.origin.z,
                dx, dy, dz, maxDist,
            )
            if (d >= 0f) hits.add(BruteHit(entry.id, d, entry.priority))
        }
        hits.sortWith(
            compareBy<BruteHit> { it.distance }
                .thenByDescending { it.priority }
                .thenBy { it.id },
        )
        return hits
    }

    @Test
    fun spatialBvhIndexFuzzMatchesBruteForceAndHandlesDegenerateInputs() {
        val rnd = Random(0x5EED_2202L)
        val index = SpatialBvhIndex()

        // Explicit zero-size boxes are legal geometry.
        val pointBox = Aabb3D.fromCenterSize(Vec3(0f, 0f, 2f), 0f, 0f, 0f)
        assertEquals(0f, pointBox.boundingRadius, 0f)
        val zeroEntry = SpatialEntry(id = "point", bounds = pointBox, priority = 3)
        index.rebuild(listOf(zeroEntry))
        val pointHit = index.raycastNearest(Ray3D(Vec3(0f, 0f, 0f), Vec3(0f, 0f, 1f)), 5f)
        assertNotNull(pointHit)
        assertEquals("point", pointHit!!.id)
        assertEquals(2f, pointHit.distanceMeters, 1e-4f)

        // NaN / Inf / negative box dimensions must be rejected (or if accepted, never crash).
        val invalidSizes = listOf(
            Float.NaN to 1f,
            1f to Float.NaN,
            Float.NEGATIVE_INFINITY to 1f,
            -1f to 1f,
        )
        for ((sx, sy) in invalidSizes) {
            var rejected = false
            try {
                Aabb3D.fromCenterSize(Vec3.ZERO, sx, sy, 1f)
            } catch (expected: IllegalArgumentException) {
                rejected = true
            }
            assertTrue("Invalid AABB size ($sx, $sy) should be rejected", rejected)
        }
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            var rejected = false
            try {
                Aabb3D(bad, 0f, 0f, 1f, 1f, 1f)
            } catch (expected: IllegalArgumentException) {
                rejected = true
            }
            assertTrue("Invalid AABB bound $bad should be rejected", rejected)
        }

        for (iter in 0 until 220) {
            val count = 1 + rnd.nextInt(8)
            val entries = ArrayList<SpatialEntry>(count)
            for (i in 0 until count) {
                val center = Vec3(
                    (rnd.nextFloat() - 0.5f) * 6f,
                    (rnd.nextFloat() - 0.5f) * 4f,
                    -1f + rnd.nextFloat() * 6f,
                )
                val allZero = rnd.nextInt(13) == 0
                val sx = if (allZero || rnd.nextInt(7) == 0) 0f else rnd.nextFloat() * 1.6f
                val sy = if (allZero || rnd.nextInt(7) == 0) 0f else rnd.nextFloat() * 1.2f
                val sz = if (allZero || rnd.nextInt(7) == 0) 0f else rnd.nextFloat() * 1.6f
                val bounds = Aabb3D.fromCenterSize(center, sx, sy, sz)
                val radius = if (rnd.nextInt(6) == 0) 0f else bounds.boundingRadius * (0.25f + rnd.nextFloat() * 1.4f)
                entries.add(
                    SpatialEntry(
                        id = "e$i",
                        bounds = bounds,
                        center = center,
                        radius = radius,
                        priority = rnd.nextInt(4),
                    ),
                )
            }
            index.rebuild(entries)
            assertEquals(count, index.size)
            assertFalse(index.isEmpty)

            for (rayIdx in 0 until 2) {
                val origin = Vec3(
                    (rnd.nextFloat() - 0.5f) * 3f,
                    (rnd.nextFloat() - 0.5f) * 3f,
                    (rnd.nextFloat() - 0.5f) * 3f,
                )
                val dir = if (rnd.nextInt(3) != 0) {
                    val target = entries[rnd.nextInt(entries.size)].center + Vec3(
                        (rnd.nextFloat() - 0.5f) * 1.5f,
                        (rnd.nextFloat() - 0.5f) * 1.5f,
                        (rnd.nextFloat() - 0.5f) * 1.5f,
                    )
                    target - origin
                } else {
                    Vec3(
                        (rnd.nextFloat() - 0.5f) * 4f,
                        (rnd.nextFloat() - 0.5f) * 4f,
                        (rnd.nextFloat() - 0.5f) * 4f,
                    )
                }
                val safeDir = if (dir.length() <= 1e-5f) Vec3(0f, 0f, 1f) else dir
                val ray = Ray3D(origin, safeDir)
                val maxDist = if (rnd.nextInt(8) == 0) 0f else 0.25f + rnd.nextFloat() * 10f

                val actual = index.raycastNearest(ray, maxDist)
                val expected = bruteRaycastNearest(entries, ray, maxDist)
                if (expected == null) {
                    assertNull("iter=$iter ray=$rayIdx expected no hit", actual)
                } else {
                    assertNotNull("iter=$iter ray=$rayIdx expected hit ${expected.id}", actual)
                    assertEquals("iter=$iter ray=$rayIdx hit id", expected.id, actual!!.id)
                    assertEquals(
                        "iter=$iter ray=$rayIdx distance",
                        expected.distance.toDouble(),
                        actual.distanceMeters.toDouble(),
                        1e-4,
                    )
                    assertTrue(actual.hitPoint.x.isFinite())
                    assertTrue(actual.hitPoint.y.isFinite())
                    assertTrue(actual.hitPoint.z.isFinite())
                }

                val actualAll = ArrayList<RaycastHit>()
                val written = index.raycastAll(ray, maxDist, actualAll)
                val expectedAll = bruteRaycastAll(entries, ray, maxDist)
                assertEquals("iter=$iter ray=$rayIdx all count", expectedAll.size, written)
                assertEquals("iter=$iter ray=$rayIdx all list size", expectedAll.size, actualAll.size)
                for (k in expectedAll.indices) {
                    assertEquals("iter=$iter ray=$rayIdx hit[$k] id", expectedAll[k].id, actualAll[k].id)
                    assertEquals(
                        "iter=$iter ray=$rayIdx hit[$k] dist",
                        expectedAll[k].distance.toDouble(),
                        actualAll[k].distanceMeters.toDouble(),
                        1e-4,
                    )
                }
            }
        }

        // Invalid rays must return empty results without throwing.
        val safeEntries = listOf(
            SpatialEntry(
                id = "safe",
                bounds = Aabb3D.fromCenterSize(Vec3(0f, 0f, 2f), 0.5f, 0.5f, 0.5f),
                priority = 1,
            ),
        )
        index.rebuild(safeEntries)
        val badDirs = listOf(
            Vec3(0f, 0f, 0f),
            Vec3(Float.NaN, 0f, 1f),
            Vec3(Float.POSITIVE_INFINITY, 0f, 0f),
            Vec3(0f, Float.NEGATIVE_INFINITY, 1f),
        )
        for (dir in badDirs) {
            val ray = Ray3D(Vec3(0f, 0f, 0f), dir)
            assertNull(index.raycastNearest(ray, 10f))
            val out = ArrayList<RaycastHit>()
            assertEquals(0, index.raycastAll(ray, 10f, out))
            assertTrue(out.isEmpty())
        }
        // NaN / infinite origins must at minimum never throw.
        for (origin in listOf(
            Vec3(Float.NaN, 0f, 0f),
            Vec3(Float.POSITIVE_INFINITY, 0f, 0f),
            Vec3(0f, Float.NEGATIVE_INFINITY, 0f),
        )) {
            val ray = Ray3D(origin, Vec3(0f, 0f, 1f))
            index.raycastNearest(ray, 10f)
            val out = ArrayList<RaycastHit>()
            index.raycastAll(ray, 10f, out)
        }
        // NaN maxDistance must also be handled without throwing.
        index.raycastNearest(Ray3D(Vec3(0f, 0f, 0f), Vec3(0f, 0f, 1f)), Float.NaN)
        val nanOut = ArrayList<RaycastHit>()
        index.raycastAll(Ray3D(Vec3(0f, 0f, 0f), Vec3(0f, 0f, 1f)), Float.NaN, nanOut)
        // Infinite-bound AABB: construction may be allowed or rejected, but never crash.
        try {
            val infBox = Aabb3D(
                Float.NEGATIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
                Float.POSITIVE_INFINITY,
                Float.POSITIVE_INFINITY,
                Float.POSITIVE_INFINITY,
            )
            val infEntry = SpatialEntry(id = "inf", bounds = infBox, center = Vec3.ZERO, radius = 1f, priority = 0)
            index.rebuild(listOf(infEntry))
            val hit = index.raycastNearest(Ray3D(Vec3(0f, 0f, -1f), Vec3(0f, 0f, 1f)), 10f)
            if (hit != null) {
                assertTrue(hit.distanceMeters.isFinite())
                assertEquals("inf", hit.id)
            }
            val all = ArrayList<RaycastHit>()
            index.raycastAll(Ray3D(Vec3(0f, 0f, -1f), Vec3(0f, 0f, 1f)), 10f, all)
        } catch (expected: IllegalArgumentException) {
            // Rejecting infinite bounds is also a safe outcome.
        }
    }

    // ── 3. Optical calibration profile fuzzing ──────────────────────────────

    private fun fuzzedFloat(rnd: Random, min: Float, max: Float): Float = when (rnd.nextInt(10)) {
        0 -> Float.NaN
        1 -> Float.POSITIVE_INFINITY
        2 -> Float.NEGATIVE_INFINITY
        3 -> min
        4 -> max
        else -> min + rnd.nextFloat() * (max - min)
    }

    private fun fuzzedDouble(rnd: Random, min: Double, max: Double): Double = when (rnd.nextInt(12)) {
        0 -> Double.NaN
        1 -> Double.POSITIVE_INFINITY
        2 -> Double.NEGATIVE_INFINITY
        3 -> min
        4 -> max
        5 -> 0.0
        6 -> -0.0
        else -> min + rnd.nextDouble() * (max - min)
    }

    private fun assertSafeProfile(profile: OpticalCalibrationProfile, context: String) {
        assertTrue("$context ipd finite", profile.ipdMm.isFinite())
        assertTrue("$context ipd in range", profile.ipdMm in 52f..78f)
        assertTrue("$context eyeRelief finite", profile.eyeReliefMm.isFinite())
        assertTrue("$context eyeRelief in range", profile.eyeReliefMm in 12f..24f)
        assertTrue("$context leftSphere", profile.leftSphereDiopters.isFinite() && profile.leftSphereDiopters in -10f..6f)
        assertTrue("$context rightSphere", profile.rightSphereDiopters.isFinite() && profile.rightSphereDiopters in -10f..6f)
        assertTrue("$context leftCylinder", profile.leftCylinderDiopters.isFinite() && profile.leftCylinderDiopters in -6f..6f)
        assertTrue("$context rightCylinder", profile.rightCylinderDiopters.isFinite() && profile.rightCylinderDiopters in -6f..6f)
        assertTrue("$context leftAxis", profile.leftAxisDeg.isFinite() && profile.leftAxisDeg >= 0f && profile.leftAxisDeg <= 180f)
        assertTrue("$context rightAxis", profile.rightAxisDeg.isFinite() && profile.rightAxisDeg >= 0f && profile.rightAxisDeg <= 180f)
        assertTrue("$context leftOffset", profile.verticalOffsetPxLeft.isFinite() && profile.verticalOffsetPxLeft in -40f..40f)
        assertTrue("$context rightOffset", profile.verticalOffsetPxRight.isFinite() && profile.verticalOffsetPxRight in -40f..40f)
        assertTrue(
            "$context vergence",
            profile.horizontalVergenceTrimDeg.isFinite() && profile.horizontalVergenceTrimDeg in -1.5f..1.5f,
        )
        val chroma = profile.chromaticFringeCorrectionRgb
        assertTrue("$context redScale", chroma.redScale.isFinite() && chroma.redScale in 0.90f..1.10f)
        assertTrue("$context greenScale", chroma.greenScale.isFinite() && chroma.greenScale in 0.90f..1.10f)
        assertTrue("$context blueScale", chroma.blueScale.isFinite() && chroma.blueScale in 0.90f..1.10f)

        val metrics = OpticalCalibrationMetrics.from(profile)
        assertTrue("$context totalEyeBox", metrics.eyeBox.totalShiftPx.isFinite())
        assertTrue("$context leftEyeBox", metrics.eyeBox.leftEyeShiftPx.isFinite())
        assertTrue("$context rightEyeBox", metrics.eyeBox.rightEyeShiftPx.isFinite())
        assertTrue("$context effectiveEyeRelief", metrics.effectiveEyeReliefMm.isFinite())
        assertTrue("$context viewport valid", metrics.safeViewport.isValid)
        assertTrue("$context viewport finite", metrics.safeViewport.left.isFinite() &&
            metrics.safeViewport.top.isFinite() &&
            metrics.safeViewport.right.isFinite() &&
            metrics.safeViewport.bottom.isFinite())
        assertTrue("$context vertical delta", metrics.verticalAlignmentDeltaPx.isFinite())
        assertTrue("$context vergence px", metrics.vergenceTrimPx.isFinite())
        val frusta = listOf(metrics.stereoFrustum.leftEye, metrics.stereoFrustum.rightEye)
        for (frustum in frusta) {
            assertTrue(
                "$context frustum finite",
                frustum.left.isFinite() && frustum.right.isFinite() &&
                    frustum.top.isFinite() && frustum.bottom.isFinite(),
            )
        }
    }

    @Test
    fun opticalCalibrationWizardFuzzAlwaysClampsToOpticalBounds() {
        val rnd = Random(0x5EED_3303L)

        for (i in 0 until 240) {
            val raw = OpticalCalibrationProfile(
                ipdMm = fuzzedFloat(rnd, -100f, 500f),
                prescriptionInsertEnabled = rnd.nextBoolean(),
                leftSphereDiopters = fuzzedFloat(rnd, -100f, 100f),
                rightSphereDiopters = fuzzedFloat(rnd, -100f, 100f),
                leftCylinderDiopters = fuzzedFloat(rnd, -100f, 100f),
                rightCylinderDiopters = fuzzedFloat(rnd, -100f, 100f),
                leftAxisDeg = fuzzedFloat(rnd, -2000f, 2000f),
                rightAxisDeg = fuzzedFloat(rnd, -2000f, 2000f),
                verticalOffsetPxLeft = fuzzedFloat(rnd, -500f, 500f),
                verticalOffsetPxRight = fuzzedFloat(rnd, -500f, 500f),
                horizontalVergenceTrimDeg = fuzzedFloat(rnd, -100f, 100f),
                chromaticFringeCorrectionRgb = ChromaticFringeCorrectionRgb(
                    redScale = fuzzedFloat(rnd, -10f, 10f),
                    greenScale = fuzzedFloat(rnd, -10f, 10f),
                    blueScale = fuzzedFloat(rnd, -10f, 10f),
                ),
                eyeReliefMm = fuzzedFloat(rnd, -100f, 500f),
            )
            val sanitized = raw.sanitized()
            assertSafeProfile(sanitized, "profile#$i")
            assertEquals(sanitized, raw.sanitized())
            assertSafeProfile(OpticalCalibrationProfile.sanitize(raw), "static#$i")

            val wizard = OpticalCalibrationWizard()
            wizard.updateProfile(raw)
            assertSafeProfile(wizard.state.value.profile, "wizard#$i")

            // Random extreme mutations through the wizard API.
            repeat(4) { step ->
                when ((i + step) % 8) {
                    0 -> wizard.setIpdMm(fuzzedFloat(rnd, -100f, 500f))
                    1 -> wizard.adjustIpdMm(fuzzedFloat(rnd, -1000f, 1000f))
                    2 -> wizard.setEyeReliefMm(fuzzedFloat(rnd, -100f, 500f))
                    3 -> wizard.setLeftAxisDeg(fuzzedFloat(rnd, -2000f, 2000f))
                    4 -> wizard.setRightCylinderDiopters(fuzzedFloat(rnd, -100f, 100f))
                    5 -> wizard.setVerticalOffsetsPx(
                        fuzzedFloat(rnd, -500f, 500f),
                        fuzzedFloat(rnd, -500f, 500f),
                    )
                    6 -> wizard.setChromaticFringeCorrection(
                        ChromaticFringeCorrectionRgb(
                            redScale = fuzzedFloat(rnd, -10f, 10f),
                            greenScale = fuzzedFloat(rnd, -10f, 10f),
                            blueScale = fuzzedFloat(rnd, -10f, 10f),
                        ),
                    )
                    else -> wizard.setHorizontalVergenceTrimDeg(fuzzedFloat(rnd, -100f, 100f))
                }
                assertSafeProfile(wizard.state.value.profile, "wizard#$i-step$step")
                assertTrue(wizard.currentMetrics().safeViewport.isValid)
            }
        }
    }

    // ── 4. Ambient lux dimmer fuzzing ───────────────────────────────────────

    private fun assertSafeLuxState(state: AmbientLuxState, context: String) {
        assertTrue("$context ambient finite", state.ambientLux.isFinite())
        assertTrue("$context ambient range", state.ambientLux in LuxDimmingPolicy.MIN_AMBIENT_LUX..LuxDimmingPolicy.MAX_AMBIENT_LUX)
        assertTrue("$context level range", state.electrochromicLevel in 0..5)
        assertTrue("$context target level range", state.targetElectrochromicLevel in 0..5)
        assertTrue(
            "$context oled finite/range",
            state.oledBrightnessNits.isFinite() &&
                state.oledBrightnessNits in LuxDimmingPolicy.MIN_OLED_NITS..LuxDimmingPolicy.MAX_OLED_NITS,
        )
        assertTrue(
            "$context target oled finite/range",
            state.targetOledBrightnessNits.isFinite() &&
                state.targetOledBrightnessNits in LuxDimmingPolicy.MIN_OLED_NITS..LuxDimmingPolicy.MAX_OLED_NITS,
        )
        state.pendingElectrochromicLevel?.let { assertTrue("$context pending level", it in 0..5) }
        assertTrue("$context pending dwell", state.pendingDwellMs >= 0L)
        assertTrue("$context normalized log lux", state.normalizedLogLux.isFinite() && state.normalizedLogLux in 0.0..1.0)
        assertTrue("$context contrast finite", state.estimatedContrastRatio.isFinite() && state.estimatedContrastRatio > 0.0)
    }

    @Test
    fun ambientLuxDimmerEngineFuzzAlwaysProducesValidDimmingAndNits() {
        val rnd = Random(0x5EED_4404L)
        val modes = AmbientLuxMode.entries

        for (mode in modes) {
            for (i in 0 until 240) {
                val lux = fuzzedDouble(rnd, -50.0, 1e9)
                val target = LuxDimmingPolicy.rawTarget(mode, lux)
                assertEquals(target, LuxDimmingPolicy.targetFor(mode, lux))
                assertTrue("${mode.name} raw level", target.electrochromicLevel in mode.minLevel..mode.maxLevel)
                assertTrue("${mode.name} raw level 0..5", target.electrochromicLevel in 0..5)
                assertTrue("${mode.name} raw nits finite", target.oledBrightnessNits.isFinite())
                assertTrue(
                    "${mode.name} raw nits range",
                    target.oledBrightnessNits in LuxDimmingPolicy.MIN_OLED_NITS..LuxDimmingPolicy.MAX_OLED_NITS,
                )
            }

            var now = 0L
            val engine = AmbientLuxDimmerEngine(
                initialMode = mode,
                initialLux = fuzzedDouble(rnd, -50.0, 1e9),
                clockMillis = { now },
            )
            assertSafeLuxState(engine.currentState, "${mode.name}-initial")

            for (i in 0 until 240) {
                now += rnd.nextLong(0L, 5_000L)
                val lux = fuzzedDouble(rnd, -50.0, 1e9)
                val state = if (rnd.nextBoolean()) {
                    engine.onAmbientLuxSample(lux, now)
                } else {
                    engine.updateAmbientLux(lux, now)
                }
                assertSafeLuxState(state, "${mode.name}-sample-$i")

                if (i % 19 == 0) {
                    val overrideNits = if (rnd.nextBoolean()) {
                        null
                    } else {
                        fuzzedFloat(rnd, -100f, 2000f)
                    }
                    val override = engine.manualOverride(
                        electrochromicLevel = rnd.nextInt(-10, 16),
                        oledBrightnessNits = overrideNits,
                        timestampMillis = now,
                    )
                    assertSafeLuxState(override, "${mode.name}-manual-$i")
                    assertTrue(override.isManualOverride)
                }
                if (i % 29 == 0) {
                    val resumed = engine.resumeAuto(now)
                    assertSafeLuxState(resumed, "${mode.name}-resume-$i")
                    assertFalse(resumed.isManualOverride)
                }
                if (i % 37 == 0) {
                    val newMode = modes[rnd.nextInt(modes.size)]
                    now += rnd.nextLong(0L, 2_000L)
                    val switched = engine.setMode(newMode, now)
                    assertSafeLuxState(switched, "${mode.name}-mode-$i-${newMode.name}")
                    assertEquals(newMode, switched.mode)
                }
                if (i % 23 == 0) {
                    val ticked = engine.tick(now)
                    assertSafeLuxState(ticked, "${mode.name}-tick-$i")
                }
            }
        }
    }

    // ── 5. Travel horizon stabilizer fuzzing ─────────────────────────────────

    private data class PoseSnapshot(
        val yawDeg: Double,
        val pitchDeg: Double,
        val rollDeg: Double,
        val rawYawDeg: Double,
        val rawPitchDeg: Double,
        val rawRollDeg: Double,
        val vehicleHeadingDeg: Double,
        val vehicleRollDeg: Double,
        val vehiclePitchDeg: Double,
        val vehicleYawRateDegPerSec: Double,
        val lateralAccelG: Double,
        val turnConfidence: Double,
        val seatRelativeYawDeg: Double,
        val recenterCorrectionDeg: Double,
        val vibrationFilterIntent: Double,
        val vibrationRmsDeg: Double,
        val cabinJerkRmsGPerSec: Double,
        val comfortScore: Double,
        val turbulenceLevel: Double,
        val recommendedFovTightenDeg: Double,
        val windowMotionScale: Double,
        val horizonDotsEnabled: Boolean,
        val reduceWindowMotion: Boolean,
        val vehicleTurnActive: Boolean,
        val intentionalHeadTurn: Boolean,
        val horizonLockActive: Boolean,
        val initialized: Boolean,
    )

    private fun snapshotPose(pose: TravelStabilizedPose): PoseSnapshot = PoseSnapshot(
        yawDeg = pose.yawDeg,
        pitchDeg = pose.pitchDeg,
        rollDeg = pose.rollDeg,
        rawYawDeg = pose.rawYawDeg,
        rawPitchDeg = pose.rawPitchDeg,
        rawRollDeg = pose.rawRollDeg,
        vehicleHeadingDeg = pose.vehicleHeadingDeg,
        vehicleRollDeg = pose.vehicleRollDeg,
        vehiclePitchDeg = pose.vehiclePitchDeg,
        vehicleYawRateDegPerSec = pose.vehicleYawRateDegPerSec,
        lateralAccelG = pose.lateralAccelG,
        turnConfidence = pose.turnConfidence,
        seatRelativeYawDeg = pose.seatRelativeYawDeg,
        recenterCorrectionDeg = pose.recenterCorrectionDeg,
        vibrationFilterIntent = pose.vibrationFilterIntent,
        vibrationRmsDeg = pose.vibrationRmsDeg,
        cabinJerkRmsGPerSec = pose.cabinJerkRmsGPerSec,
        comfortScore = pose.comfortScore,
        turbulenceLevel = pose.turbulenceLevel,
        recommendedFovTightenDeg = pose.recommendedFovTightenDeg,
        windowMotionScale = pose.windowMotionScale,
        horizonDotsEnabled = pose.horizonDotsEnabled,
        reduceWindowMotion = pose.reduceWindowMotion,
        vehicleTurnActive = pose.vehicleTurnActive,
        intentionalHeadTurn = pose.intentionalHeadTurn,
        horizonLockActive = pose.horizonLockActive,
        initialized = pose.initialized,
    )

    private fun assertPoseFinite(pose: TravelStabilizedPose, context: String) {
        assertTrue("$context yaw", pose.yawDeg.isFinite())
        assertTrue("$context pitch", pose.pitchDeg.isFinite())
        assertTrue("$context roll", pose.rollDeg.isFinite())
        assertTrue("$context rawYaw", pose.rawYawDeg.isFinite())
        assertTrue("$context rawPitch", pose.rawPitchDeg.isFinite())
        assertTrue("$context rawRoll", pose.rawRollDeg.isFinite())
        assertTrue("$context vehicleHeading", pose.vehicleHeadingDeg.isFinite())
        assertTrue("$context vehicleRoll", pose.vehicleRollDeg.isFinite())
        assertTrue("$context vehiclePitch", pose.vehiclePitchDeg.isFinite())
        assertTrue("$context vehicleYawRate", pose.vehicleYawRateDegPerSec.isFinite())
        assertTrue("$context lateralAccel", pose.lateralAccelG.isFinite())
        assertTrue("$context turnConfidence", pose.turnConfidence.isFinite())
        assertTrue("$context seatRelativeYaw", pose.seatRelativeYawDeg.isFinite())
        assertTrue("$context recenterCorrection", pose.recenterCorrectionDeg.isFinite())
        assertTrue("$context vibrationFilterIntent", pose.vibrationFilterIntent.isFinite())
        assertTrue("$context vibrationRms", pose.vibrationRmsDeg.isFinite())
        assertTrue("$context cabinJerk", pose.cabinJerkRmsGPerSec.isFinite())
        assertTrue("$context comfortScore", pose.comfortScore.isFinite())
        assertTrue("$context turbulenceLevel", pose.turbulenceLevel.isFinite())
        assertTrue("$context recommendedFovTighten", pose.recommendedFovTightenDeg.isFinite())
        assertTrue("$context windowMotionScale", pose.windowMotionScale.isFinite())
        assertTrue("$context turnConfidence range", pose.turnConfidence in 0.0..1.0)
        assertTrue("$context turbulence range", pose.turbulenceLevel in 0.0..1.0)
        assertTrue("$context comfort range", pose.comfortScore in 0.0..1.0)
    }

    private fun chaoticFiniteDouble(rnd: Random): Double = when (rnd.nextInt(14)) {
        0 -> 1e9
        1 -> -1e9
        2 -> 1e12
        3 -> -1e12
        4 -> 0.0
        5 -> -0.0
        6 -> 180.0
        7 -> -180.0
        8 -> 360.0
        9 -> 1e-9
        10 -> -1e-9
        else -> (rnd.nextDouble() - 0.5) * 720.0
    }

    private fun chaoticNonFinite(rnd: Random): Double = when (rnd.nextInt(6)) {
        0 -> Double.NaN
        1 -> Double.POSITIVE_INFINITY
        2 -> Double.NEGATIVE_INFINITY
        3 -> Double.NaN
        4 -> Double.POSITIVE_INFINITY
        else -> Double.NEGATIVE_INFINITY
    }

    @Test
    fun travelHorizonStabilizerFuzzNeverEmitsNonFinitePoses() {
        val rnd = Random(0x5EED_5505L)
        val modes = TravelVehicleMode.entries
        var totalSamples = 0
        var processed = 0

        for ((modeIndex, mode) in modes.withIndex()) {
            val stabilizer = TravelHorizonStabilizer(initialMode = mode)
            val pose = TravelStabilizedPose()

            for (i in 0 until 80) {
                totalSamples++
                val injectBad = i % 7 == 0
                val badChannel = if (injectBad) rnd.nextInt(6) else -1
                val yaw = if (badChannel == 0) chaoticNonFinite(rnd) else chaoticFiniteDouble(rnd)
                val pitch = if (badChannel == 1) chaoticNonFinite(rnd) else chaoticFiniteDouble(rnd)
                val roll = if (badChannel == 2) chaoticNonFinite(rnd) else chaoticFiniteDouble(rnd)
                val ax = if (badChannel == 3) chaoticNonFinite(rnd) else chaoticFiniteDouble(rnd)
                val ay = if (badChannel == 4) chaoticNonFinite(rnd) else chaoticFiniteDouble(rnd)
                val az = if (badChannel == 5) chaoticNonFinite(rnd) else chaoticFiniteDouble(rnd)
                val accel = if (i % 13 == 0) {
                    doubleArrayOf(ax, ay)
                } else {
                    doubleArrayOf(ax, ay, az)
                }
                val dt = when (i % 11) {
                    0 -> 0.0
                    1 -> -1.0
                    2 -> 10.0
                    3 -> Double.NaN
                    4 -> Double.POSITIVE_INFINITY
                    5 -> Double.NEGATIVE_INFINITY
                    6 -> 1.0 / 90.0
                    7 -> 0.0001
                    8 -> 1.0 / 60.0
                    else -> 0.001 + rnd.nextDouble() * 0.25
                }

                val before = snapshotPose(pose)
                val accepted = try {
                    stabilizer.step(
                        headYawDeg = yaw,
                        headPitchDeg = pitch,
                        headRollDeg = roll,
                        linearAccelG = accel,
                        dtSec = dt,
                        outPose = pose,
                    )
                } catch (fatal: Error) {
                    fail("step threw Error for mode=$mode i=$i: $fatal")
                    false
                }

                val validInput = accel.size >= 3 &&
                    yaw.isFinite() && pitch.isFinite() && roll.isFinite() &&
                    ax.isFinite() && ay.isFinite() && az.isFinite() &&
                    dt.isFinite() && dt > 0.0

                if (validInput) {
                    assertTrue("mode=$mode i=$i should accept valid input", accepted)
                    processed++
                    assertPoseFinite(pose, "mode=$mode i=$i")
                } else {
                    assertFalse("mode=$mode i=$i should reject invalid input", accepted)
                    assertEquals(
                        "mode=$mode i=$i rejected input mutated pose",
                        before,
                        snapshotPose(pose),
                    )
                }

                // Reusable Triple overload should behave similarly on valid finite inputs.
                if (i % 17 == 0 && yaw.isFinite() && pitch.isFinite() && roll.isFinite() &&
                    ax.isFinite() && ay.isFinite() && az.isFinite() && dt.isFinite() && dt > 0.0
                ) {
                    val triplePose = TravelStabilizedPose()
                    val ok = stabilizer.step(
                        yaw + 0.5,
                        pitch - 0.25,
                        roll + 0.1,
                        Triple(ax, ay, az),
                        dt,
                        triplePose,
                    )
                    assertTrue("mode=$mode i=$i triple step should accept", ok)
                    assertPoseFinite(triplePose, "mode=$mode i=$i triple")
                }

                val snapshot = stabilizer.state.value
                assertTrue("mode=$mode i=$i state yaw", snapshot.yawDeg.isFinite())
                assertTrue("mode=$mode i=$i state pitch", snapshot.pitchDeg.isFinite())
                assertTrue("mode=$mode i=$i state roll", snapshot.rollDeg.isFinite())
                assertTrue("mode=$mode i=$i state vehicleHeading", snapshot.vehicleHeadingDeg.isFinite())
                assertTrue("mode=$mode i=$i state vehicleRoll", snapshot.vehicleRollDeg.isFinite())
                assertTrue("mode=$mode i=$i state vehiclePitch", snapshot.vehiclePitchDeg.isFinite())
                assertTrue("mode=$mode i=$i state vehicleYawRate", snapshot.vehicleYawRateDegPerSec.isFinite())
                assertTrue("mode=$mode i=$i state lateralAccel", snapshot.lateralAccelG.isFinite())
                assertTrue("mode=$mode i=$i state turnConfidence", snapshot.turnConfidence.isFinite())
                assertTrue("mode=$mode i=$i state seatYaw", snapshot.seatRelativeYawDeg.isFinite())
                assertTrue("mode=$mode i=$i state recenter", snapshot.recenterCorrectionDeg.isFinite())
                assertTrue("mode=$mode i=$i comfort score", snapshot.comfort.comfortScore.isFinite())
                assertTrue("mode=$mode i=$i comfort vibration", snapshot.comfort.rmsVibrationDeg.isFinite())
                assertTrue("mode=$mode i=$i comfort jerk", snapshot.comfort.rmsCabinJerkGPerSec.isFinite())
                assertTrue("mode=$mode i=$i comfort turbulence", snapshot.comfort.turbulenceLevel.isFinite())

                if (i == 40) {
                    val nextMode = modes[(modeIndex + 1) % modes.size]
                    stabilizer.setMode(nextMode)
                    pose.reset()
                    assertEquals(nextMode, stabilizer.mode)
                }
            }
        }

        assertTrue("expected at least 300 chaotic samples, got $totalSamples", totalSamples >= 300)
        assertTrue("expected some processed samples, got $processed", processed > 50)
    }
}
