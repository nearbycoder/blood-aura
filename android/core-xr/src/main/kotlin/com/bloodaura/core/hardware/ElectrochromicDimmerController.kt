package com.bloodaura.core.hardware

import com.bloodaura.core.protocol.AuraMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What last drove the electrochromic film tint. */
enum class DimmerSource { MANUAL, AUTO, MODE_PRESET }

data class DimmerState(
    val level: Int = 2,
    val auto: Boolean = false,
    val ambientLux: Float? = null,
    val recommendedAutoLevel: Int = 2,
    val source: DimmerSource = DimmerSource.MANUAL,
) {
    val minLevel: Int get() = ElectrochromicDimmerController.MIN_LEVEL
    val maxLevel: Int get() = ElectrochromicDimmerController.MAX_LEVEL
    val canIncrease: Boolean get() = level < maxLevel
    val canDecrease: Boolean get() = level > minLevel

    val label: String
        get() = when (level) {
            0 -> "Clear Passthrough"
            1 -> "Light Tint"
            2 -> "Command Center"
            3 -> "Focus"
            4 -> "Gaming"
            else -> "Cinema Blackout"
        }
}

/**
 * Controls XREAL Aura's 5-level electrochromic dimming film (0 = full clear
 * passthrough, 5 = cinema blackout) in manual, ambient-auto and mode-preset
 * modes.
 *
 * Level map from the hardware spec:
 *  - 0–1: Passthrough / Spatial Sandbox
 *  - 2:   Command Center
 *  - 3:   Focus Pod
 *  - 4:   Hyper Gaming
 *  - 5:   IMAX Cinema blackout
 */
class ElectrochromicDimmerController(
    initialLevel: Int = 2,
    initialAuto: Boolean = false,
    private val onLevelApplied: (Int) -> Unit = {},
) {
    private val _state = MutableStateFlow(
        DimmerState(
            level = initialLevel.coerceIn(MIN_LEVEL, MAX_LEVEL),
            auto = initialAuto,
            recommendedAutoLevel = initialLevel.coerceIn(MIN_LEVEL, MAX_LEVEL),
            source = if (initialAuto) DimmerSource.AUTO else DimmerSource.MANUAL,
        ),
    )
    val state: StateFlow<DimmerState> = _state

    val level: Int get() = _state.value.level

    val auto: Boolean get() = _state.value.auto

    /** Manually applies [level] (clamped to 0..5) and leaves auto mode. */
    fun setLevel(level: Int): Int {
        val clamped = level.coerceIn(MIN_LEVEL, MAX_LEVEL)
        _state.value = _state.value.copy(
            level = clamped,
            auto = false,
            source = DimmerSource.MANUAL,
        )
        onLevelApplied(clamped)
        return clamped
    }

    /**
     * Enables/disables ambient auto dimming. When enabling, immediately applies
     * the auto level derived from [ambientLux] (or the last known value).
     */
    fun setAuto(enabled: Boolean, ambientLux: Float? = _state.value.ambientLux): Int {
        val current = _state.value
        if (!enabled) {
            _state.value = current.copy(auto = false, source = DimmerSource.MANUAL, ambientLux = ambientLux ?: current.ambientLux)
            return current.level
        }
        val lux = ambientLux ?: current.ambientLux
        val recommended = if (lux != null) levelForLux(lux) else current.recommendedAutoLevel
        _state.value = current.copy(
            auto = true,
            ambientLux = lux,
            recommendedAutoLevel = recommended,
            level = recommended,
            source = DimmerSource.AUTO,
        )
        onLevelApplied(recommended)
        return recommended
    }

    /**
     * Feeds a new ambient light sensor reading (lux). Always updates the
     * recommendation; applies it only while auto mode is active.
     */
    fun onAmbientLuxChanged(lux: Float): Int {
        val current = _state.value
        val recommended = levelForLux(lux)
        return if (current.auto) {
            _state.value = current.copy(
                ambientLux = lux,
                recommendedAutoLevel = recommended,
                level = recommended,
                source = DimmerSource.AUTO,
            )
            onLevelApplied(recommended)
            recommended
        } else {
            _state.value = current.copy(ambientLux = lux, recommendedAutoLevel = recommended)
            current.level
        }
    }

    /** Applies the mode's default dimming preset (leaves auto mode). */
    fun applyModePreset(mode: AuraMode): Int {
        val level = mode.defaultDimming.coerceIn(MIN_LEVEL, MAX_LEVEL)
        _state.value = _state.value.copy(
            level = level,
            auto = false,
            source = DimmerSource.MODE_PRESET,
            recommendedAutoLevel = level,
        )
        onLevelApplied(level)
        return level
    }

    /** Restores the default Command Center dimming (level 2, manual). */
    fun reset() {
        setLevel(AuraMode.COMMAND_CENTER.defaultDimming)
    }

    /** Restores state from a workspace snapshot. */
    fun restore(level: Int, auto: Boolean, ambientLux: Float? = null) {
        val clamped = level.coerceIn(MIN_LEVEL, MAX_LEVEL)
        _state.value = DimmerState(
            level = clamped,
            auto = auto,
            ambientLux = ambientLux,
            recommendedAutoLevel = if (auto && ambientLux != null) levelForLux(ambientLux) else clamped,
            source = if (auto) DimmerSource.AUTO else DimmerSource.MANUAL,
        )
        onLevelApplied(_state.value.level)
    }

    companion object {
        const val MIN_LEVEL: Int = 0
        const val MAX_LEVEL: Int = 5

        val LEVEL_LABELS: List<String> = listOf(
            "Clear Passthrough",
            "Light Tint",
            "Command Center",
            "Focus",
            "Gaming",
            "Cinema Blackout",
        )

        /** Ambient-lux → auto dimming level curve (dark room clear → bright sun blackout). */
        fun levelForLux(lux: Float): Int = when {
            lux.isNaN() || lux <= 0f -> 0
            lux < 25f -> 0
            lux < 150f -> 1
            lux < 800f -> 2
            lux < 4_000f -> 3
            lux < 15_000f -> 4
            else -> 5
        }
    }
}
