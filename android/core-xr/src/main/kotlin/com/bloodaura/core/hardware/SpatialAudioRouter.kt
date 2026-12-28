package com.bloodaura.core.hardware

import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.SpatialWindow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.atan2
import kotlin.math.hypot

/** Per-band boost/cut (dB) for the open-ear Bose EQ DSP. */
data class EqProfile(
    val preset: AudioEqPreset,
    val bassDb: Float,
    val lowMidDb: Float,
    val midDb: Float,
    val presenceDb: Float,
    val trebleDb: Float,
    val widenerMix: Float,
    val description: String,
)

/** 3D anchoring of one window's audio relative to the user's head. */
data class SpatialAudioAnchor(
    val windowId: String,
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val distanceMeters: Float,
    val gainDb: Float,
) {
    /** 0 = straight ahead, 1 = directly behind. */
    val frontBackFactor: Float
        get() = ((1f - kotlin.math.cos(Math.toRadians(azimuthDeg.toDouble())).toFloat()) / 2f).coerceIn(0f, 1f)

    /** Interaural time difference in microseconds (approximate Woodworth). */
    val itdMicroseconds: Float
        get() = (Math.toRadians(azimuthDeg.toDouble()).let { kotlin.math.sin(it) } * 0.0875 / 343.0 * 1_000_000.0).toFloat()
}

data class AudioRoutingState(
    val volumePercent: Int = 70,
    val muted: Boolean = false,
    val eqPreset: AudioEqPreset = AudioEqPreset.BOSE_SPATIAL,
    val spatialAnchorAudio: Boolean = true,
    val anchors: Map<String, SpatialAudioAnchor> = emptyMap(),
)

/**
 * Routes per-window audio through the Bose open-ear spatial speakers with
 * EQ presets tuned for film, gaming, and voice, and maintains a 3D anchor for
 * every spatial panel so its sound stays pinned in space.
 */
class SpatialAudioRouter(
    initialVolumePercent: Int = 70,
    initialEqPreset: AudioEqPreset = AudioEqPreset.BOSE_SPATIAL,
    private val onStateChanged: (AudioRoutingState) -> Unit = {},
) {
    private val _state = MutableStateFlow(
        AudioRoutingState(volumePercent = initialVolumePercent.coerceIn(0, 100), eqPreset = initialEqPreset),
    )
    val state: StateFlow<AudioRoutingState> = _state

    val volumePercent: Int get() = _state.value.volumePercent

    val eqPreset: AudioEqPreset get() = _state.value.eqPreset

    fun setVolumePercent(percent: Int): Int {
        val clamped = percent.coerceIn(0, 100)
        update { it.copy(volumePercent = clamped) }
        return clamped
    }

    fun setMuted(muted: Boolean) {
        // Unmuting restores the previous volume; volume 0 stays silent until raised.
        update { it.copy(muted = muted) }
    }

    fun setEqPreset(preset: AudioEqPreset) {
        update { it.copy(eqPreset = preset) }
    }

    fun setSpatialAnchorAudio(enabled: Boolean) {
        update { it.copy(spatialAnchorAudio = enabled) }
    }

    /** Applies the audio preset that matches a workspace mode. */
    fun applyModePreset(mode: AuraMode): AudioEqPreset {
        setEqPreset(mode.defaultEq)
        return mode.defaultEq
    }

    /** Re-anchors a window's audio at its current spatial pose. */
    fun anchorWindow(windowId: String, pose: SpatialPose): SpatialAudioAnchor {
        val anchor = createAnchor(windowId, pose)
        update { it.copy(anchors = it.anchors + (windowId to anchor)) }
        return anchor
    }

    /** Publish a whole layout change with one map copy and one notification. */
    fun updateWindowAnchors(changed: List<SpatialWindow>, removed: Set<String>) {
        if (changed.isEmpty() && removed.isEmpty()) return
        update { current ->
            val anchors = current.anchors.toMutableMap()
            removed.forEach { anchors.remove(it) }
            changed.forEach { anchors[it.id] = createAnchor(it.id, it.pose) }
            current.copy(anchors = anchors)
        }
    }

    private fun createAnchor(windowId: String, pose: SpatialPose): SpatialAudioAnchor {
        val distance = pose.distanceMeters.coerceAtLeast(0.2f)
        val azimuth = pose.azimuthDeg
        val elevation = pose.elevationDeg
        // Inverse-distance attenuation, normalized so 1.5 m == 0 dB.
        val gainDb = (20f * kotlin.math.log10(1.5f / distance)).coerceIn(-24f, 6f)
        return SpatialAudioAnchor(windowId, azimuth, elevation, distance, gainDb)
    }

    fun removeWindow(windowId: String) {
        update { it.copy(anchors = it.anchors - windowId) }
    }

    fun anchorFor(windowId: String): SpatialAudioAnchor? = _state.value.anchors[windowId]

    /** Drops all per-window anchors (used when restoring a workspace snapshot). */
    fun resetAnchors() {
        update { it.copy(anchors = emptyMap()) }
    }

    /** Effective linear gain (0..1) for a window's audio after mute + distance. */
    fun effectiveGain(windowId: String): Float {
        val current = _state.value
        if (current.muted || current.volumePercent <= 0) return 0f
        val base = current.volumePercent / 100f
        val anchor = current.anchors[windowId] ?: return base
        if (!current.spatialAnchorAudio) return base
        val linear = Math.pow(10.0, (anchor.gainDb / 20f).toDouble()).toFloat()
        return (base * linear).coerceIn(0f, 1.5f)
    }

    fun restore(volumePercent: Int, muted: Boolean, eqPreset: AudioEqPreset, spatialAnchorAudio: Boolean) {
        update {
            it.copy(
                volumePercent = volumePercent.coerceIn(0, 100),
                muted = muted,
                eqPreset = eqPreset,
                spatialAnchorAudio = spatialAnchorAudio,
            )
        }
    }

    private fun update(transform: (AudioRoutingState) -> AudioRoutingState) {
        val next = transform(_state.value)
        _state.value = next
        onStateChanged(next)
    }

    companion object {
        val PROFILES: Map<AudioEqPreset, EqProfile> = mapOf(
            AudioEqPreset.BOSE_SPATIAL to EqProfile(
                preset = AudioEqPreset.BOSE_SPATIAL,
                bassDb = 2.0f,
                lowMidDb = 0.5f,
                midDb = 0.0f,
                presenceDb = 1.0f,
                trebleDb = 2.5f,
                widenerMix = 0.55f,
                description = "Balanced open-ear spatial stage with wide Bose imaging.",
            ),
            AudioEqPreset.CINEMA_BASS to EqProfile(
                preset = AudioEqPreset.CINEMA_BASS,
                bassDb = 6.0f,
                lowMidDb = 2.5f,
                midDb = 0.0f,
                presenceDb = -0.5f,
                trebleDb = 1.0f,
                widenerMix = 0.70f,
                description = "Deep LFE shelf and dialog-preserving IMAX theater curve.",
            ),
            AudioEqPreset.GAMING_FOOTSTEPS to EqProfile(
                preset = AudioEqPreset.GAMING_FOOTSTEPS,
                bassDb = 1.0f,
                lowMidDb = -2.5f,
                midDb = 0.0f,
                presenceDb = 4.0f,
                trebleDb = 3.5f,
                widenerMix = 0.85f,
                description = "Low-mid scoop and 2–5 kHz lift for pinpoint footsteps.",
            ),
            AudioEqPreset.VOICE_CLARITY to EqProfile(
                preset = AudioEqPreset.VOICE_CLARITY,
                bassDb = -2.0f,
                lowMidDb = -1.0f,
                midDb = 2.0f,
                presenceDb = 3.0f,
                trebleDb = 1.5f,
                widenerMix = 0.25f,
                description = "Centered speech-forward curve for assistant and calls.",
            ),
        )

        fun profileFor(preset: AudioEqPreset): EqProfile = PROFILES.getValue(preset)

        /** Computes the horizontal angle (deg) between two window poses for panning. */
        fun panAngleBetween(from: SpatialPose, to: SpatialPose): Float {
            val dx = to.x - from.x
            val dz = to.z - from.z
            return Math.toDegrees(atan2(dx.toDouble(), dz.toDouble())).toFloat()
        }

        /** Horizontal distance in meters between two audio anchors. */
        fun planarDistance(a: SpatialPose, b: SpatialPose): Float = hypot(a.x - b.x, a.z - b.z)
    }
}
