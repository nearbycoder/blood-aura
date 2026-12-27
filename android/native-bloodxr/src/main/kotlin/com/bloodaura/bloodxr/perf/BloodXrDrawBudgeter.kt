package com.bloodaura.bloodxr.perf

import com.bloodaura.bloodxr.telemetry.BloodXrProfilerSnapshot
import com.bloodaura.bloodxr.telemetry.BloodXrRefreshTier
import com.bloodaura.bloodxr.telemetry.BloodXrWarningFlags
import com.bloodaura.bloodxr.telemetry.ThermalTier
import kotlin.math.floor

/**
 * Static quality/LOD tiers used by the Blood XR draw budgeter.
 *
 * Tiers are ordered from richest (ULTRA_120) to most conservative
 * (THERMAL_SAFE), so [ordinal] doubles as the escalation index.
 */
enum class BloodXrQualityPreset(
    val refreshHz: Int,
    val drawCallCap: Int,
    val triangleCap: Int,
    val particleDensityMultiplier: Float,
    val shadowsEnabled: Boolean,
    val glowEnabled: Boolean,
    val lodBias: Float,
) {
    /** Full additive glow, shadows and 120 Hz budget. */
    ULTRA_120(
        refreshHz = 120,
        drawCallCap = 280,
        triangleCap = 900_000,
        particleDensityMultiplier = 1.0f,
        shadowsEnabled = true,
        glowEnabled = true,
        lodBias = 0.0f,
    ),

    /** Balanced 90 Hz tier with lighter particle counts and LOD bias. */
    BALANCED_90(
        refreshHz = 90,
        drawCallCap = 180,
        triangleCap = 520_000,
        particleDensityMultiplier = 0.75f,
        shadowsEnabled = true,
        glowEnabled = true,
        lodBias = 0.75f,
    ),

    /** 72 Hz power tier: shadows off, reduced geometry and particles. */
    POWER_72(
        refreshHz = 72,
        drawCallCap = 110,
        triangleCap = 280_000,
        particleDensityMultiplier = 0.5f,
        shadowsEnabled = false,
        glowEnabled = true,
        lodBias = 1.25f,
    ),

    /** Emergency thermal tier: both shadows and glow passes disabled. */
    THERMAL_SAFE(
        refreshHz = 72,
        drawCallCap = 64,
        triangleCap = 140_000,
        particleDensityMultiplier = 0.25f,
        shadowsEnabled = false,
        glowEnabled = false,
        lodBias = 2.0f,
    );

    companion object {
        /** Baseline preset for a supported XREAL Aura refresh rate. */
        fun forRefreshHz(hz: Int): BloodXrQualityPreset = when (BloodXrRefreshTier.nearest(hz)) {
            BloodXrRefreshTier.HZ_120 -> ULTRA_120
            BloodXrRefreshTier.HZ_90 -> BALANCED_90
            BloodXrRefreshTier.HZ_72 -> POWER_72
        }
    }
}

/** Reason flags describing why the budgeter picked the current budget. */
enum class BloodXrBudgetReason {
    THERMAL_WARM,
    THERMAL_HOT,
    P95_OVER_BUDGET,
    P99_OVER_BUDGET,
    X1S_LATENCY,
    SUSTAINED_OVER_BUDGET,
    DRAW_CALL_PRESSURE,
    TRIANGLE_PRESSURE,
    RECOVERY,
}

/** Tuning for [BloodXrDrawBudgeter]; defaults match Aura's 120 Hz pacing policy. */
data class BloodXrDrawBudgetConfig(
    val downgradeConsecutiveOverBudgetFrames: Int = 3,
    val upgradeCooldownFrames: Int = 120,
    val drawPressureFraction: Float = 1.0f,
    val trianglePressureFraction: Float = 1.0f,
    val minParticleDensityMultiplier: Float = 0.05f,
    val maxParticleDensityMultiplier: Float = 1.0f,
) {
    init {
        require(downgradeConsecutiveOverBudgetFrames > 0) {
            "downgradeConsecutiveOverBudgetFrames must be positive"
        }
        require(upgradeCooldownFrames >= 0) { "upgradeCooldownFrames must not be negative" }
        require(drawPressureFraction.isFinite() && drawPressureFraction > 0f) {
            "drawPressureFraction must be finite and positive"
        }
        require(trianglePressureFraction.isFinite() && trianglePressureFraction > 0f) {
            "trianglePressureFraction must be finite and positive"
        }
        require(
            minParticleDensityMultiplier.isFinite() &&
                maxParticleDensityMultiplier.isFinite() &&
                minParticleDensityMultiplier > 0f &&
                maxParticleDensityMultiplier >= minParticleDensityMultiplier &&
                maxParticleDensityMultiplier <= 1f,
        ) {
            "particle density multipliers must satisfy 0 < min <= max <= 1"
        }
    }
}

/** Immutable per-frame draw/LOD budget produced by [BloodXrDrawBudgeter.evaluate]. */
data class BloodXrDrawBudget(
    val preset: BloodXrQualityPreset,
    val drawCallCap: Int,
    val triangleCap: Int,
    val particleDensityMultiplier: Float,
    val shadowsEnabled: Boolean,
    val glowEnabled: Boolean,
    val lodBias: Float,
    val recommendedRefreshHz: Int,
    val targetRefreshHz: Int,
    val frameIndex: Long,
    val transitionCount: Int,
    val reasons: Set<BloodXrBudgetReason>,
) {
    /** Clamps a requested draw-call count to this frame's budget. */
    fun clampDrawCalls(requested: Int): Int = requested.coerceIn(0, drawCallCap)

    /** Clamps a requested triangle count to this frame's budget. */
    fun clampTriangles(requested: Int): Int = requested.coerceIn(0, triangleCap)

    /** Scales a base particle count by the density multiplier, floored and never above base. */
    fun particleCount(baseCount: Int): Int {
        if (baseCount <= 0) {
            return 0
        }
        val scaled = floor(baseCount.toDouble() * particleDensityMultiplier.toDouble()).toInt()
        return scaled.coerceIn(0, baseCount)
    }

    fun hasReason(reason: BloodXrBudgetReason): Boolean = reason in reasons
}

/**
 * Dynamic quality/LOD scaler driven by live [BloodXrProfilerSnapshot] metrics.
 *
 * Escalation is immediate when thermal or pacing pressure appears (one preset
 * step per evaluation, capped by the thermal ceiling), while recovery is
 * deliberately sticky: it waits [BloodXrDrawBudgetConfig.upgradeCooldownFrames]
 * evaluations between each one-step upgrade to avoid quality oscillation.
 */
class BloodXrDrawBudgeter(
    val config: BloodXrDrawBudgetConfig = BloodXrDrawBudgetConfig(),
) {
    private var activePreset: BloodXrQualityPreset? = null
    private var framesSinceTransition: Int = config.upgradeCooldownFrames
    private var transitions: Int = 0
    private var evaluatedFrames: Long = 0L

    /** Preset selected by the most recent evaluation, or null before the first call. */
    val currentPreset: BloodXrQualityPreset? get() = activePreset

    /** Number of preset changes since construction or [reset]. */
    val transitionCount: Int get() = transitions

    /** Number of evaluations since construction or [reset]. */
    val evaluatedFrameCount: Long get() = evaluatedFrames

    /** Clears adaptation state, counters and cooldown back to initial conditions. */
    @Synchronized
    fun reset() {
        activePreset = null
        framesSinceTransition = config.upgradeCooldownFrames
        transitions = 0
        evaluatedFrames = 0L
    }

    /**
     * Computes this frame's draw budget from a profiler snapshot.
     *
     * Uses only primitive checks and, at most, one small reason set per call;
     * call at telemetry cadence (e.g. once per snapshot) rather than per draw.
     */
    @Synchronized
    fun evaluate(snapshot: BloodXrProfilerSnapshot): BloodXrDrawBudget {
        evaluatedFrames += 1L
        if (framesSinceTransition < Int.MAX_VALUE) {
            framesSinceTransition += 1
        }

        val targetPreset = BloodXrQualityPreset.forRefreshHz(snapshot.targetRefreshHz)
        val hasSamples = snapshot.windowSamples > 0
        val reasons = LinkedHashSet<BloodXrBudgetReason>()

        val ceiling = thermalCeiling(snapshot, targetPreset, reasons)
        val previous = activePreset
        var next = previous ?: ceiling
        var forcedByCeiling = false

        // Thermal tier and refresh-rate ceiling always take precedence.
        if (next.ordinal < ceiling.ordinal) {
            next = ceiling
            forcedByCeiling = true
        }

        val pressureReasons = if (hasSamples) {
            collectPressureReasons(snapshot, ceiling, reasons)
        } else {
            false
        }

        if (!forcedByCeiling) {
            if (pressureReasons) {
                val stepped = stepDown(next)
                if (stepped.ordinal > next.ordinal) {
                    next = stepped
                }
            } else if (previous != null && next.ordinal > ceiling.ordinal &&
                framesSinceTransition >= config.upgradeCooldownFrames
            ) {
                val stepped = stepUp(next)
                if (stepped.ordinal < next.ordinal) {
                    next = stepped
                    reasons.add(BloodXrBudgetReason.RECOVERY)
                }
            }
        }

        val referencePreset = previous ?: targetPreset
        val changed = next != referencePreset
        if (changed) {
            transitions += 1
            framesSinceTransition = 0
        }
        activePreset = next

        val particleDensity = next.particleDensityMultiplier.coerceIn(
            config.minParticleDensityMultiplier,
            config.maxParticleDensityMultiplier,
        )
        val snapshotRecommended = if (snapshot.recommendedRefreshHz > 0) {
            BloodXrRefreshTier.nearest(snapshot.recommendedRefreshHz).hz
        } else {
            next.refreshHz
        }

        return BloodXrDrawBudget(
            preset = next,
            drawCallCap = next.drawCallCap,
            triangleCap = next.triangleCap,
            particleDensityMultiplier = particleDensity,
            shadowsEnabled = next.shadowsEnabled,
            glowEnabled = next.glowEnabled,
            lodBias = next.lodBias,
            recommendedRefreshHz = minOf(next.refreshHz, snapshotRecommended),
            targetRefreshHz = snapshot.targetRefreshHz,
            frameIndex = evaluatedFrames,
            transitionCount = transitions,
            reasons = reasons.toSet(),
        )
    }

    private fun thermalCeiling(
        snapshot: BloodXrProfilerSnapshot,
        targetPreset: BloodXrQualityPreset,
        reasons: MutableSet<BloodXrBudgetReason>,
    ): BloodXrQualityPreset {
        if (!snapshot.hasThermalReading) {
            return targetPreset
        }
        val hot = snapshot.thermalThrottling || snapshot.thermalTier == ThermalTier.HOT
        if (hot) {
            reasons.add(BloodXrBudgetReason.THERMAL_HOT)
            return BloodXrQualityPreset.THERMAL_SAFE
        }
        val warm = snapshot.thermalWarning || snapshot.thermalTier == ThermalTier.WARM
        if (warm) {
            reasons.add(BloodXrBudgetReason.THERMAL_WARM)
            return worseOf(targetPreset, BloodXrQualityPreset.POWER_72)
        }
        return targetPreset
    }

    private fun collectPressureReasons(
        snapshot: BloodXrProfilerSnapshot,
        reference: BloodXrQualityPreset,
        reasons: MutableSet<BloodXrBudgetReason>,
    ): Boolean {
        var pressure = false
        if (snapshot.p95OverBudget) {
            reasons.add(BloodXrBudgetReason.P95_OVER_BUDGET)
            pressure = true
        }
        if (snapshot.p99OverBudget) {
            reasons.add(BloodXrBudgetReason.P99_OVER_BUDGET)
            pressure = true
        }
        if (snapshot.x1sLatencyExceeded) {
            reasons.add(BloodXrBudgetReason.X1S_LATENCY)
            pressure = true
        }
        if (snapshot.hasWarning(BloodXrWarningFlags.SUSTAINED_OVER_BUDGET) ||
            snapshot.consecutiveOverBudgetFrames >= config.downgradeConsecutiveOverBudgetFrames
        ) {
            reasons.add(BloodXrBudgetReason.SUSTAINED_OVER_BUDGET)
            pressure = true
        }
        if (snapshot.drawsAvg > reference.drawCallCap.toFloat() * config.drawPressureFraction) {
            reasons.add(BloodXrBudgetReason.DRAW_CALL_PRESSURE)
            pressure = true
        }
        if (snapshot.trianglesAvg > reference.triangleCap.toFloat() * config.trianglePressureFraction) {
            reasons.add(BloodXrBudgetReason.TRIANGLE_PRESSURE)
            pressure = true
        }
        return pressure
    }

    private fun worseOf(
        first: BloodXrQualityPreset,
        second: BloodXrQualityPreset,
    ): BloodXrQualityPreset = if (first.ordinal >= second.ordinal) first else second

    private fun stepDown(preset: BloodXrQualityPreset): BloodXrQualityPreset {
        val entries = BloodXrQualityPreset.entries
        val nextOrdinal = preset.ordinal + 1
        return if (nextOrdinal < entries.size) entries[nextOrdinal] else preset
    }

    private fun stepUp(preset: BloodXrQualityPreset): BloodXrQualityPreset {
        val entries = BloodXrQualityPreset.entries
        val nextOrdinal = preset.ordinal - 1
        return if (nextOrdinal >= 0) entries[nextOrdinal] else preset
    }
}
