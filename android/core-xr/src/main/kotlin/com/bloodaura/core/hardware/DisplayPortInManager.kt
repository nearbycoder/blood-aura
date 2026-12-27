package com.bloodaura.core.hardware

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class DpInSourceKind(val wire: String, val label: String) {
    CONSOLE("console", "Game Console"),
    HANDHELD("handheld", "Handheld PC"),
    PC("pc", "Laptop / Desktop"),
    PHONE("phone", "Phone"),
    UNKNOWN("unknown", "USB-C Source"),
}

/** Description of a USB-C DP Alt Mode source plugged into the compute puck. */
data class DpInSource(
    val name: String,
    val kind: DpInSourceKind = DpInSourceKind.UNKNOWN,
    val maxWidth: Int = 3840,
    val maxHeight: Int = 2160,
    val maxRefreshHz: Int = 120,
    val hdrCapable: Boolean = true,
)

data class DpInStreamProfile(
    val width: Int,
    val height: Int,
    val refreshHz: Int,
    val hdr: Boolean,
    val latencyMs: Float,
) {
    val aspectRatio: Float get() = if (height > 0) width.toFloat() / height.toFloat() else 16f / 9f

    val label: String get() = "${width}×${height} @ ${refreshHz}Hz"
}

data class DpInState(
    val connected: Boolean = false,
    val source: DpInSource? = null,
    val profile: DpInStreamProfile? = null,
    val lowLatencyMode: Boolean = true,
    val activeWindowId: String? = null,
    val lastDetectedAtMillis: Long? = null,
) {
    val refreshHz: Int get() = profile?.refreshHz ?: 0
    val summary: String
        get() = if (connected && source != null && profile != null) {
            "${source.name} · ${profile.label} · ${profile.latencyMs.toInt()}ms"
        } else {
            "No USB-C DP-In signal"
        }
}

/** Geometry + latency spec for the floating passthrough panel created for DP-In. */
data class DpInWindowSpec(
    val title: String,
    val widthMeters: Float,
    val aspectRatio: Float,
    val curveDeg: Float,
    val refreshHz: Int,
    val lowLatency: Boolean,
    val latencyBudgetMs: Float,
    val hdr: Boolean,
    val widthPx: Int,
    val heightPx: Int,
)

/**
 * USB-C DP Alt Mode video input detection and low-latency passthrough window
 * creation. Plug a Steam Deck, Switch 2, PS5 or laptop into XREAL Aura's puck
 * and Blood Aura negotiates up to 1440p120 (or 4K60) with an 8 ms budget.
 */
class DisplayPortInManager(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onChange: (DpInState) -> Unit = {},
) {
    private val _state = MutableStateFlow(DpInState())
    val state: StateFlow<DpInState> = _state

    val isConnected: Boolean get() = _state.value.connected

    /**
     * Handles USB-C hot-plug detection. Negotiates a stream profile and returns
     * the updated state (the caller opens/focuses the passthrough window).
     */
    fun onSourceConnected(
        source: DpInSource,
        requestedRefreshHz: Int = AuraHardwareProfile.MAX_REFRESH_HZ,
        lowLatencyMode: Boolean = _state.value.lowLatencyMode,
    ): DpInState {
        val profile = negotiateProfile(source, requestedRefreshHz, lowLatencyMode)
        val next = _state.value.copy(
            connected = true,
            source = source,
            profile = profile,
            lowLatencyMode = lowLatencyMode,
            lastDetectedAtMillis = clock(),
        )
        publish(next)
        return next
    }

    /** Handles USB-C unplug. */
    fun onSourceDisconnected(): DpInState {
        val next = _state.value.copy(
            connected = false,
            source = null,
            profile = null,
            activeWindowId = null,
        )
        publish(next)
        return next
    }

    fun setLowLatency(enabled: Boolean): DpInState {
        val current = _state.value
        val next = if (current.connected && current.source != null) {
            val profile = negotiateProfile(current.source, AuraHardwareProfile.MAX_REFRESH_HZ, enabled)
            current.copy(lowLatencyMode = enabled, profile = profile)
        } else {
            current.copy(lowLatencyMode = enabled)
        }
        publish(next)
        return next
    }

    fun bindWindow(windowId: String?) {
        publish(_state.value.copy(activeWindowId = windowId))
    }

    /**
     * Builds the spatial panel spec for the live DP-In feed. Returns `null` when
     * no source is connected.
     */
    fun createPassthroughWindowSpec(
        widthMeters: Float = 1.6f,
        curveDeg: Float = 30f,
        displayNameOverride: String? = null,
    ): DpInWindowSpec? {
        val current = _state.value
        val source = current.source ?: return null
        val profile = current.profile ?: return null
        return DpInWindowSpec(
            title = displayNameOverride ?: "DP-In · ${source.name}",
            widthMeters = widthMeters.coerceIn(
                AuraHardwareProfile.MIN_WINDOW_WIDTH_METERS,
                AuraHardwareProfile.MAX_WINDOW_WIDTH_METERS,
            ),
            aspectRatio = profile.aspectRatio.coerceIn(
                AuraHardwareProfile.MIN_ASPECT_RATIO,
                AuraHardwareProfile.MAX_ASPECT_RATIO,
            ),
            curveDeg = curveDeg.coerceIn(
                AuraHardwareProfile.MIN_CURVE_DEG,
                AuraHardwareProfile.MAX_CURVE_DEG,
            ),
            refreshHz = profile.refreshHz,
            lowLatency = current.lowLatencyMode,
            latencyBudgetMs = profile.latencyMs,
            hdr = profile.hdr,
            widthPx = profile.width,
            heightPx = profile.height,
        )
    }

    fun restore(connected: Boolean, source: DpInSource?, profile: DpInStreamProfile?, lowLatencyMode: Boolean, activeWindowId: String?) {
        publish(
            DpInState(
                connected = connected && source != null && profile != null,
                source = if (connected) source else null,
                profile = if (connected) profile else null,
                lowLatencyMode = lowLatencyMode,
                activeWindowId = activeWindowId,
            ),
        )
    }

    private fun publish(next: DpInState) {
        _state.value = next
        onChange(next)
    }

    companion object {
        const val LOW_LATENCY_BUDGET_MS: Float = 8.0f
        const val STANDARD_LATENCY_MS: Float = 22.0f

        fun negotiateProfile(
            source: DpInSource,
            requestedRefreshHz: Int = AuraHardwareProfile.MAX_REFRESH_HZ,
            lowLatencyMode: Boolean = true,
        ): DpInStreamProfile {
            val sourceMaxHz = source.maxRefreshHz.coerceAtLeast(30)
            val clampHz = requestedRefreshHz.coerceIn(30, AuraHardwareProfile.MAX_REFRESH_HZ)
            val targetHz = when {
                sourceMaxHz >= 120 && clampHz >= 120 -> 120
                sourceMaxHz >= 90 && clampHz >= 90 -> 90
                else -> minOf(60, sourceMaxHz)
            }
            val (width, height) = when {
                targetHz >= 120 && source.maxWidth >= 2560 && source.maxHeight >= 1440 -> 2560 to 1440
                targetHz >= 120 -> 1920 to 1080
                source.maxWidth >= 3840 && source.maxHeight >= 2160 -> 3840 to 2160
                source.maxWidth >= 2560 && source.maxHeight >= 1440 -> 2560 to 1440
                else -> 1920 to 1080
            }
            return DpInStreamProfile(
                width = width,
                height = height,
                refreshHz = targetHz,
                hdr = source.hdrCapable && targetHz <= 120,
                latencyMs = if (lowLatencyMode) LOW_LATENCY_BUDGET_MS else STANDARD_LATENCY_MS,
            )
        }
    }
}
