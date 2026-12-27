package com.bloodaura.bloodxr.perf

import com.bloodaura.bloodxr.telemetry.BloodXrProfiler
import com.bloodaura.bloodxr.telemetry.BloodXrProfilerConfig
import com.bloodaura.bloodxr.telemetry.BloodXrProfilerSnapshot
import com.bloodaura.bloodxr.telemetry.BloodXrWarningFlags
import com.bloodaura.bloodxr.telemetry.ThermalTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BloodXrDrawBudgeterTest {

    private fun snapshot(
        targetRefreshHz: Int = 120,
        recommendedRefreshHz: Int = targetRefreshHz,
        windowSamples: Int = 12,
        drawsAvg: Float = 40f,
        trianglesAvg: Float = 50_000f,
        p95OverBudget: Boolean = false,
        p99OverBudget: Boolean = false,
        consecutiveOverBudgetFrames: Int = 0,
        x1sLatencyExceeded: Boolean = false,
        thermalTier: ThermalTier = ThermalTier.NOMINAL,
        hasThermalReading: Boolean = false,
        thermalWarning: Boolean = false,
        thermalThrottling: Boolean = false,
        sustainedOverBudget: Boolean = false,
    ): BloodXrProfilerSnapshot = BloodXrProfilerSnapshot(
        targetRefreshHz = targetRefreshHz,
        recommendedRefreshHz = recommendedRefreshHz,
        frameBudgetMs = 1000f / targetRefreshHz,
        totalFrames = windowSamples.toLong(),
        windowSamples = windowSamples,
        frameLastMs = 8f,
        frameP50Ms = 8f,
        frameP95Ms = if (p95OverBudget) 9f else 7f,
        frameP99Ms = if (p99OverBudget) 10f else 8f,
        frameMinMs = 7f,
        frameMaxMs = 10f,
        frameAvgMs = 8f,
        p95Utilization = if (p95OverBudget) 1.08f else 0.84f,
        p99Utilization = if (p99OverBudget) 1.2f else 0.96f,
        p95OverBudget = p95OverBudget,
        p99OverBudget = p99OverBudget,
        missedFrameCount = consecutiveOverBudgetFrames.toLong(),
        missedFrameRatio = 0f,
        consecutiveOverBudgetFrames = consecutiveOverBudgetFrames,
        drawsAvg = drawsAvg,
        drawsMax = drawsAvg.toInt() + 10,
        drawsLast = drawsAvg.toInt(),
        instancesAvg = 500f,
        instancesMax = 600,
        instancesLast = 550,
        trianglesAvg = trianglesAvg,
        trianglesLast = trianglesAvg.toInt(),
        zeroAllocFrameCount = windowSamples.toLong(),
        allocatedFrameCount = 0L,
        totalAllocatedBytes = 0L,
        maxAllocatedBytes = 0L,
        zeroAllocRatio = 1f,
        zeroAllocVerified = windowSamples > 0,
        x1sMotionToPhotonP50Ms = 3f,
        x1sMotionToPhotonP95Ms = if (x1sLatencyExceeded) 4f else 3.2f,
        x1sMotionToPhotonMaxMs = 4f,
        x1sLatencyBudgetMs = 3.5f,
        x1sLatencyExceeded = x1sLatencyExceeded,
        x1sExceededFrameCount = if (x1sLatencyExceeded) 1L else 0L,
        thermalTemperatureC = when (thermalTier) {
            ThermalTier.NOMINAL -> 35f
            ThermalTier.WARM -> 44f
            ThermalTier.HOT -> 50f
        },
        hasThermalReading = hasThermalReading,
        thermalTier = thermalTier,
        thermalWarning = thermalWarning,
        thermalThrottling = thermalThrottling,
        autoStepCount = 0,
        warningFlags = if (sustainedOverBudget) {
            BloodXrWarningFlags.SUSTAINED_OVER_BUDGET
        } else {
            BloodXrWarningFlags.NONE
        },
    )

    @Test
    fun presets_areOrderedFromRichestToMostConservative() {
        val entries = BloodXrQualityPreset.entries
        assertEquals(
            listOf(
                BloodXrQualityPreset.ULTRA_120,
                BloodXrQualityPreset.BALANCED_90,
                BloodXrQualityPreset.POWER_72,
                BloodXrQualityPreset.THERMAL_SAFE,
            ),
            entries,
        )
        for (i in 0 until entries.size - 1) {
            val richer = entries[i]
            val leaner = entries[i + 1]
            assertTrue(richer.drawCallCap > leaner.drawCallCap)
            assertTrue(richer.triangleCap > leaner.triangleCap)
            assertTrue(richer.particleDensityMultiplier > leaner.particleDensityMultiplier)
            assertTrue(richer.lodBias < leaner.lodBias)
        }

        assertTrue(BloodXrQualityPreset.ULTRA_120.shadowsEnabled)
        assertTrue(BloodXrQualityPreset.ULTRA_120.glowEnabled)
        assertTrue(BloodXrQualityPreset.BALANCED_90.shadowsEnabled)
        assertTrue(BloodXrQualityPreset.BALANCED_90.glowEnabled)
        assertFalse(BloodXrQualityPreset.POWER_72.shadowsEnabled)
        assertTrue(BloodXrQualityPreset.POWER_72.glowEnabled)
        assertFalse(BloodXrQualityPreset.THERMAL_SAFE.shadowsEnabled)
        assertFalse(BloodXrQualityPreset.THERMAL_SAFE.glowEnabled)
    }

    @Test
    fun forRefreshHz_mapsLadderAndNearestFallback() {
        assertEquals(BloodXrQualityPreset.ULTRA_120, BloodXrQualityPreset.forRefreshHz(120))
        assertEquals(BloodXrQualityPreset.ULTRA_120, BloodXrQualityPreset.forRefreshHz(115))
        assertEquals(BloodXrQualityPreset.BALANCED_90, BloodXrQualityPreset.forRefreshHz(90))
        assertEquals(BloodXrQualityPreset.BALANCED_90, BloodXrQualityPreset.forRefreshHz(100))
        assertEquals(BloodXrQualityPreset.POWER_72, BloodXrQualityPreset.forRefreshHz(72))
        assertEquals(BloodXrQualityPreset.POWER_72, BloodXrQualityPreset.forRefreshHz(50))
    }

    @Test
    fun config_rejectsInvalidTuning() {
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrDrawBudgetConfig(downgradeConsecutiveOverBudgetFrames = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrDrawBudgetConfig(upgradeCooldownFrames = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrDrawBudgetConfig(drawPressureFraction = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrDrawBudgetConfig(trianglePressureFraction = Float.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrDrawBudgetConfig(
                minParticleDensityMultiplier = 0.5f,
                maxParticleDensityMultiplier = 0.25f,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            BloodXrDrawBudgetConfig(maxParticleDensityMultiplier = 1.5f)
        }
    }

    @Test
    fun initialEvaluation_selectsBaselineForTargetRefreshWithNoPressure() {
        val budgeter = BloodXrDrawBudgeter()
        val budget = budgeter.evaluate(snapshot(targetRefreshHz = 120))
        assertEquals(BloodXrQualityPreset.ULTRA_120, budget.preset)
        assertEquals(BloodXrQualityPreset.ULTRA_120, budgeter.currentPreset)
        assertEquals(280, budget.drawCallCap)
        assertEquals(900_000, budget.triangleCap)
        assertEquals(1.0f, budget.particleDensityMultiplier, 0f)
        assertTrue(budget.shadowsEnabled)
        assertTrue(budget.glowEnabled)
        assertEquals(120, budget.recommendedRefreshHz)
        assertEquals(120, budget.targetRefreshHz)
        assertEquals(1L, budget.frameIndex)
        assertEquals(0, budget.transitionCount)
        assertTrue(budget.reasons.isEmpty())
    }

    @Test
    fun baseline_followsProfilerTargetRefreshRate() {
        val budgeter = BloodXrDrawBudgeter()
        val budget90 = budgeter.evaluate(snapshot(targetRefreshHz = 90))
        assertEquals(BloodXrQualityPreset.BALANCED_90, budget90.preset)
        assertEquals(180, budget90.drawCallCap)
        assertEquals(520_000, budget90.triangleCap)
        assertEquals(0.75f, budget90.particleDensityMultiplier, 0f)
        assertEquals(90, budget90.recommendedRefreshHz)

        val budgeter72 = BloodXrDrawBudgeter()
        val budget72 = budgeter72.evaluate(snapshot(targetRefreshHz = 72))
        assertEquals(BloodXrQualityPreset.POWER_72, budget72.preset)
        assertEquals(110, budget72.drawCallCap)
        assertEquals(280_000, budget72.triangleCap)
        assertEquals(0.5f, budget72.particleDensityMultiplier, 0f)
        assertFalse(budget72.shadowsEnabled)
        assertTrue(budget72.glowEnabled)
        assertEquals(72, budget72.recommendedRefreshHz)
    }

    @Test
    fun emptyWindow_ignoresStaleAveragesAndOverBudgetFlags() {
        val budgeter = BloodXrDrawBudgeter()
        val budget = budgeter.evaluate(
            snapshot(
                windowSamples = 0,
                drawsAvg = 9999f,
                trianglesAvg = 9_000_000f,
                p95OverBudget = true,
                p99OverBudget = true,
                sustainedOverBudget = true,
                x1sLatencyExceeded = true,
                consecutiveOverBudgetFrames = 100,
            ),
        )
        assertEquals(BloodXrQualityPreset.ULTRA_120, budget.preset)
        assertTrue(budget.reasons.isEmpty())
        assertEquals(0, budget.transitionCount)
    }

    @Test
    fun warmThermal_capsAtPower72AndHotCapsAtThermalSafe() {
        val budgeter = BloodXrDrawBudgeter()

        val warmBudget = budgeter.evaluate(
            snapshot(
                targetRefreshHz = 120,
                hasThermalReading = true,
                thermalTier = ThermalTier.WARM,
                thermalWarning = true,
            ),
        )
        assertEquals(BloodXrQualityPreset.POWER_72, warmBudget.preset)
        assertEquals(1, warmBudget.transitionCount)
        assertTrue(warmBudget.hasReason(BloodXrBudgetReason.THERMAL_WARM))
        assertFalse(warmBudget.shadowsEnabled)
        assertTrue(warmBudget.glowEnabled)
        assertEquals(72, warmBudget.recommendedRefreshHz)

        val hotBudget = budgeter.evaluate(
            snapshot(
                targetRefreshHz = 120,
                recommendedRefreshHz = 72,
                hasThermalReading = true,
                thermalTier = ThermalTier.HOT,
                thermalWarning = true,
                thermalThrottling = true,
            ),
        )
        assertEquals(BloodXrQualityPreset.THERMAL_SAFE, hotBudget.preset)
        assertEquals(2, hotBudget.transitionCount)
        assertTrue(hotBudget.hasReason(BloodXrBudgetReason.THERMAL_HOT))
        assertEquals(64, hotBudget.drawCallCap)
        assertEquals(140_000, hotBudget.triangleCap)
        assertEquals(0.25f, hotBudget.particleDensityMultiplier, 0f)
        assertFalse(hotBudget.shadowsEnabled)
        assertFalse(hotBudget.glowEnabled)
        assertEquals(72, hotBudget.recommendedRefreshHz)
    }

    @Test
    fun warmThermal_doesNotLiftBalancedPreset() {
        val budgeter = BloodXrDrawBudgeter()
        val budget = budgeter.evaluate(
            snapshot(
                targetRefreshHz = 90,
                recommendedRefreshHz = 90,
                hasThermalReading = true,
                thermalTier = ThermalTier.WARM,
                thermalWarning = true,
            ),
        )
        assertEquals(BloodXrQualityPreset.POWER_72, budget.preset)
        assertEquals(1, budget.transitionCount)
    }

    @Test
    fun missingThermalReading_ignoresStaleThermalTier() {
        val budgeter = BloodXrDrawBudgeter()
        val budget = budgeter.evaluate(
            snapshot(
                targetRefreshHz = 120,
                hasThermalReading = false,
                thermalTier = ThermalTier.HOT,
                thermalThrottling = true,
                thermalWarning = true,
            ),
        )
        assertEquals(BloodXrQualityPreset.ULTRA_120, budget.preset)
        assertFalse(budget.hasReason(BloodXrBudgetReason.THERMAL_HOT))
    }

    @Test
    fun p95OverBudget_stepsDownOnePresetPerEvaluation() {
        val budgeter = BloodXrDrawBudgeter()
        val overBudget = snapshot(p95OverBudget = true)

        val first = budgeter.evaluate(overBudget)
        assertEquals(BloodXrQualityPreset.BALANCED_90, first.preset)
        assertEquals(1, first.transitionCount)
        assertTrue(first.hasReason(BloodXrBudgetReason.P95_OVER_BUDGET))
        assertEquals(90, first.recommendedRefreshHz)

        val second = budgeter.evaluate(overBudget)
        assertEquals(BloodXrQualityPreset.POWER_72, second.preset)
        assertEquals(2, second.transitionCount)

        val third = budgeter.evaluate(overBudget)
        assertEquals(BloodXrQualityPreset.THERMAL_SAFE, third.preset)
        assertEquals(3, third.transitionCount)

        val floor = budgeter.evaluate(overBudget)
        assertEquals(BloodXrQualityPreset.THERMAL_SAFE, floor.preset)
        assertEquals(3, floor.transitionCount)
    }

    @Test
    fun p99OverBudget_andX1sLatency_downgradeWithReasons() {
        val p99Budgeter = BloodXrDrawBudgeter()
        val p99Budget = p99Budgeter.evaluate(snapshot(p99OverBudget = true))
        assertEquals(BloodXrQualityPreset.BALANCED_90, p99Budget.preset)
        assertTrue(p99Budget.hasReason(BloodXrBudgetReason.P99_OVER_BUDGET))

        val x1sBudgeter = BloodXrDrawBudgeter()
        val x1sBudget = x1sBudgeter.evaluate(snapshot(x1sLatencyExceeded = true))
        assertEquals(BloodXrQualityPreset.BALANCED_90, x1sBudget.preset)
        assertTrue(x1sBudget.hasReason(BloodXrBudgetReason.X1S_LATENCY))
    }

    @Test
    fun consecutiveOverBudget_triggersAtConfiguredThreshold() {
        val config = BloodXrDrawBudgetConfig(downgradeConsecutiveOverBudgetFrames = 4)
        val budgeter = BloodXrDrawBudgeter(config)

        val below = budgeter.evaluate(snapshot(consecutiveOverBudgetFrames = 3))
        assertEquals(BloodXrQualityPreset.ULTRA_120, below.preset)
        assertFalse(below.hasReason(BloodXrBudgetReason.SUSTAINED_OVER_BUDGET))

        val atThreshold = budgeter.evaluate(snapshot(consecutiveOverBudgetFrames = 4))
        assertEquals(BloodXrQualityPreset.BALANCED_90, atThreshold.preset)
        assertTrue(atThreshold.hasReason(BloodXrBudgetReason.SUSTAINED_OVER_BUDGET))
    }

    @Test
    fun sustainedOverBudget_flagDowngradesImmediately() {
        val budgeter = BloodXrDrawBudgeter()
        val budget = budgeter.evaluate(snapshot(sustainedOverBudget = true))
        assertEquals(BloodXrQualityPreset.BALANCED_90, budget.preset)
        assertTrue(budget.hasReason(BloodXrBudgetReason.SUSTAINED_OVER_BUDGET))
    }

    @Test
    fun drawCallPressure_andTrianglePressure_areDetectedAgainstCeilingCaps() {
        val drawBudgeter = BloodXrDrawBudgeter()
        val drawBudget = drawBudgeter.evaluate(snapshot(drawsAvg = 300f))
        assertEquals(BloodXrQualityPreset.BALANCED_90, drawBudget.preset)
        assertTrue(drawBudget.hasReason(BloodXrBudgetReason.DRAW_CALL_PRESSURE))
        assertFalse(drawBudget.hasReason(BloodXrBudgetReason.TRIANGLE_PRESSURE))

        val triBudgeter = BloodXrDrawBudgeter()
        val triBudget = triBudgeter.evaluate(snapshot(trianglesAvg = 1_100_000f))
        assertEquals(BloodXrQualityPreset.BALANCED_90, triBudget.preset)
        assertTrue(triBudget.hasReason(BloodXrBudgetReason.TRIANGLE_PRESSURE))
        assertFalse(triBudget.hasReason(BloodXrBudgetReason.DRAW_CALL_PRESSURE))

        val bothBudgeter = BloodXrDrawBudgeter()
        val bothBudget = bothBudgeter.evaluate(
            snapshot(drawsAvg = 281f, trianglesAvg = 900_001f),
        )
        assertEquals(BloodXrQualityPreset.BALANCED_90, bothBudget.preset)
        assertTrue(bothBudget.hasReason(BloodXrBudgetReason.DRAW_CALL_PRESSURE))
        assertTrue(bothBudget.hasReason(BloodXrBudgetReason.TRIANGLE_PRESSURE))
    }

    @Test
    fun drawPressure_respectsConfiguredFraction() {
        val config = BloodXrDrawBudgetConfig(drawPressureFraction = 0.5f)
        val budgeter = BloodXrDrawBudgeter(config)
        val budget = budgeter.evaluate(snapshot(drawsAvg = 150f))
        assertEquals(BloodXrQualityPreset.BALANCED_90, budget.preset)
        assertTrue(budget.hasReason(BloodXrBudgetReason.DRAW_CALL_PRESSURE))
    }

    @Test
    fun recovery_waitsForCooldownAndUpgradesOneStepAtATime() {
        val config = BloodXrDrawBudgetConfig(upgradeCooldownFrames = 3)
        val budgeter = BloodXrDrawBudgeter(config)
        val healthy = snapshot(targetRefreshHz = 120)

        val downgraded = budgeter.evaluate(snapshot(targetRefreshHz = 120, p95OverBudget = true))
        assertEquals(BloodXrQualityPreset.BALANCED_90, downgraded.preset)
        assertEquals(1, downgraded.transitionCount)

        // Frames since transition after downgrade: 1, 2, 3. Upgrade only on the third.
        val hold1 = budgeter.evaluate(healthy)
        assertEquals(BloodXrQualityPreset.BALANCED_90, hold1.preset)
        assertEquals(1, hold1.transitionCount)
        assertFalse(hold1.hasReason(BloodXrBudgetReason.RECOVERY))

        val hold2 = budgeter.evaluate(healthy)
        assertEquals(BloodXrQualityPreset.BALANCED_90, hold2.preset)
        assertEquals(1, hold2.transitionCount)

        val upgrade = budgeter.evaluate(healthy)
        assertEquals(BloodXrQualityPreset.ULTRA_120, upgrade.preset)
        assertEquals(2, upgrade.transitionCount)
        assertTrue(upgrade.hasReason(BloodXrBudgetReason.RECOVERY))

        // Cooldown reset by the upgrade; healthy frames stay at ULTRA.
        val steady = budgeter.evaluate(healthy)
        assertEquals(BloodXrQualityPreset.ULTRA_120, steady.preset)
        assertEquals(2, steady.transitionCount)
    }

    @Test
    fun recovery_stepsThroughIntermediaryPresetsWithCooldown() {
        val config = BloodXrDrawBudgetConfig(upgradeCooldownFrames = 1)
        val budgeter = BloodXrDrawBudgeter(config)
        val healthy = snapshot(targetRefreshHz = 120)

        // Pressure across two evaluations pushes ULTRA -> BALANCED -> POWER_72.
        budgeter.evaluate(snapshot(p95OverBudget = true))
        val atPower = budgeter.evaluate(snapshot(p95OverBudget = true))
        assertEquals(BloodXrQualityPreset.POWER_72, atPower.preset)

        val toBalanced = budgeter.evaluate(healthy)
        assertEquals(BloodXrQualityPreset.BALANCED_90, toBalanced.preset)
        assertTrue(toBalanced.hasReason(BloodXrBudgetReason.RECOVERY))

        val toUltra = budgeter.evaluate(healthy)
        assertEquals(BloodXrQualityPreset.ULTRA_120, toUltra.preset)
        assertTrue(toUltra.hasReason(BloodXrBudgetReason.RECOVERY))
        assertEquals(4, toUltra.transitionCount)
    }

    @Test
    fun thermalRelease_recoversGraduallyAfterCooldown() {
        val config = BloodXrDrawBudgetConfig(upgradeCooldownFrames = 2)
        val budgeter = BloodXrDrawBudgeter(config)
        val hot = snapshot(
            targetRefreshHz = 120,
            hasThermalReading = true,
            thermalTier = ThermalTier.HOT,
            thermalWarning = true,
            thermalThrottling = true,
        )
        assertEquals(BloodXrQualityPreset.THERMAL_SAFE, budgeter.evaluate(hot).preset)

        val healthy = snapshot(targetRefreshHz = 120, hasThermalReading = true)
        assertEquals(BloodXrQualityPreset.THERMAL_SAFE, budgeter.evaluate(healthy).preset)
        assertEquals(BloodXrQualityPreset.POWER_72, budgeter.evaluate(healthy).preset)
        assertEquals(BloodXrQualityPreset.POWER_72, budgeter.evaluate(healthy).preset)
        assertEquals(BloodXrQualityPreset.BALANCED_90, budgeter.evaluate(healthy).preset)
    }

    @Test
    fun targetRefreshStepDown_clampsCurrentPresetImmediately() {
        val budgeter = BloodXrDrawBudgeter()
        assertEquals(BloodXrQualityPreset.ULTRA_120, budgeter.evaluate(snapshot(targetRefreshHz = 120)).preset)

        val stepped = budgeter.evaluate(snapshot(targetRefreshHz = 90, recommendedRefreshHz = 90))
        assertEquals(BloodXrQualityPreset.BALANCED_90, stepped.preset)
        assertEquals(1, stepped.transitionCount)
        assertEquals(90, stepped.recommendedRefreshHz)

        val steppedAgain = budgeter.evaluate(snapshot(targetRefreshHz = 72, recommendedRefreshHz = 72))
        assertEquals(BloodXrQualityPreset.POWER_72, steppedAgain.preset)
        assertEquals(2, steppedAgain.transitionCount)
        assertEquals(72, steppedAgain.recommendedRefreshHz)
    }

    @Test
    fun recommendedRefreshHz_isCappedByProfilerRecommendation() {
        val budgeter = BloodXrDrawBudgeter()
        val budget = budgeter.evaluate(
            snapshot(
                targetRefreshHz = 120,
                recommendedRefreshHz = 72,
            ),
        )
        assertEquals(BloodXrQualityPreset.ULTRA_120, budget.preset)
        assertEquals(72, budget.recommendedRefreshHz)
    }

    @Test
    fun particleDensity_isClampedToConfiguredRange() {
        val config = BloodXrDrawBudgetConfig(
            minParticleDensityMultiplier = 0.1f,
            maxParticleDensityMultiplier = 0.8f,
        )
        val budgeter = BloodXrDrawBudgeter(config)

        val ultra = budgeter.evaluate(snapshot(targetRefreshHz = 120))
        assertEquals(0.8f, ultra.particleDensityMultiplier, 1e-6f)

        val hot = budgeter.evaluate(
            snapshot(
                targetRefreshHz = 120,
                hasThermalReading = true,
                thermalTier = ThermalTier.HOT,
                thermalThrottling = true,
            ),
        )
        assertEquals(0.25f, hot.particleDensityMultiplier, 1e-6f)
        assertEquals(BloodXrQualityPreset.THERMAL_SAFE, hot.preset)
    }

    @Test
    fun budgetHelpers_clampDrawsTrianglesAndParticles() {
        val budget = BloodXrDrawBudgeter().evaluate(snapshot(targetRefreshHz = 90))
        assertEquals(BloodXrQualityPreset.BALANCED_90, budget.preset)
        assertEquals(0, budget.clampDrawCalls(-5))
        assertEquals(120, budget.clampDrawCalls(120))
        assertEquals(180, budget.clampDrawCalls(400))
        assertEquals(0, budget.clampTriangles(-1))
        assertEquals(300_000, budget.clampTriangles(300_000))
        assertEquals(520_000, budget.clampTriangles(1_000_000))

        // Density 0.75 applied to particle counts, floored.
        assertEquals(0, budget.particleCount(0))
        assertEquals(0, budget.particleCount(-10))
        assertEquals(7, budget.particleCount(10))
        assertEquals(75, budget.particleCount(100))
        assertEquals(0, budget.particleCount(1))
        assertEquals(1, budget.particleCount(2))
    }

    @Test
    fun reset_clearsAdaptationStateCountersAndCooldown() {
        val config = BloodXrDrawBudgetConfig(upgradeCooldownFrames = 2)
        val budgeter = BloodXrDrawBudgeter(config)
        budgeter.evaluate(snapshot(p95OverBudget = true))
        assertEquals(BloodXrQualityPreset.BALANCED_90, budgeter.currentPreset)
        assertEquals(1, budgeter.transitionCount)
        assertEquals(1L, budgeter.evaluatedFrameCount)

        budgeter.reset()
        assertNull(budgeter.currentPreset)
        assertEquals(0, budgeter.transitionCount)
        assertEquals(0L, budgeter.evaluatedFrameCount)

        val fresh = budgeter.evaluate(snapshot(targetRefreshHz = 120))
        assertEquals(BloodXrQualityPreset.ULTRA_120, fresh.preset)
        assertEquals(1L, fresh.frameIndex)
        assertEquals(0, fresh.transitionCount)
    }

    @Test
    fun integration_withLiveProfilerRespondsToThermalAndPacingMetrics() {
        val profiler = BloodXrProfiler(BloodXrProfilerConfig(targetRefreshHz = 120))
        val budgeter = BloodXrDrawBudgeter()

        // Healthy 120 Hz frames.
        repeat(10) {
            profiler.recordFrame(
                frameTimeMs = 7f,
                draws = 60,
                instances = 500,
                triangles = 60_000,
                temperatureC = 35f,
            )
        }
        val healthyBudget = budgeter.evaluate(profiler.snapshot())
        assertEquals(BloodXrQualityPreset.ULTRA_120, healthyBudget.preset)
        assertTrue(healthyBudget.shadowsEnabled)
        assertTrue(healthyBudget.glowEnabled)

        // Hot puck pushes to THERMAL_SAFE immediately.
        profiler.updateThermalTemperature(48f)
        val hotBudget = budgeter.evaluate(profiler.snapshot())
        assertEquals(BloodXrQualityPreset.THERMAL_SAFE, hotBudget.preset)
        assertTrue(hotBudget.hasReason(BloodXrBudgetReason.THERMAL_HOT))
        assertFalse(hotBudget.shadowsEnabled)
        assertFalse(hotBudget.glowEnabled)

        // Cool back down; profiler target may have auto-stepped to 72 Hz.
        val warmProfiler = BloodXrProfiler(BloodXrProfilerConfig(targetRefreshHz = 120))
        repeat(20) {
            warmProfiler.recordFrame(
                frameTimeMs = 14f,
                draws = 120,
                instances = 800,
                triangles = 200_000,
                temperatureC = 35f,
            )
        }
        val freshBudgeter = BloodXrDrawBudgeter()
        val pressuredBudget = freshBudgeter.evaluate(warmProfiler.snapshot())
        assertTrue(
            pressuredBudget.preset == BloodXrQualityPreset.POWER_72 ||
                pressuredBudget.preset == BloodXrQualityPreset.THERMAL_SAFE,
        )
        assertFalse(pressuredBudget.reasons.isEmpty())
    }
}
